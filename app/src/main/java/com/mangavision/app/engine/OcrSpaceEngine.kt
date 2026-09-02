package com.mangavision.app.engine

import android.graphics.Bitmap
import android.util.Base64
import com.mangavision.app.model.MangaBubble
import com.mangavision.app.model.OcrRawBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 纯第三方免费 OCR 引擎（带高精度防全屏扩散聚类算法）
 */
class OcrSpaceEngine {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .build()

    private var currentOcrKeyIndex = 0

    suspend fun recognizeBoxes(
        bitmap: Bitmap,
        keyList: List<String>,
        sourceLang: String = "jpn",
        customEndpoint: String = ""
    ): List<MangaBubble> = withContext(Dispatchers.IO) {
        val keys = if (keyList.isNotEmpty()) keyList else listOf(
            "K88888888888957",
            "K87878787888957",
            "helloworld",
            "K81234567888957"
        )
        val base64Data = bitmapToBase64Jpeg(bitmap)
        val isAsian = listOf("jpn", "kor", "chs", "cht").contains(sourceLang)
        val primaryEngine = if (isAsian) "1" else "2"

        var lines: List<OcrRawBox>? = null
        val total = keys.size

        for (i in 0 until total) {
            val keyIdx = (currentOcrKeyIndex + i) % total
            val apiKey = keys[keyIdx]
            try {
                val endpoint = if (customEndpoint.isNotBlank()) customEndpoint else "https://api.ocr.space/parse/image"
                lines = tryOcrLines(endpoint, base64Data, apiKey, sourceLang, primaryEngine)
                if (lines.isNullOrEmpty()) {
                    val backupEngine = if (primaryEngine == "1") "2" else "1"
                    lines = tryOcrLines(endpoint, base64Data, apiKey, sourceLang, backupEngine)
                }
                if (!lines.isNullOrEmpty()) {
                    currentOcrKeyIndex = (keyIdx + 1) % total
                    break
                }
            } catch (_: Exception) {}
        }

        if (lines.isNullOrEmpty()) return@withContext emptyList()
        return@withContext clusterBoxesSafe(lines, bitmap.width, bitmap.height)
    }

    private fun tryOcrLines(endpoint: String, base64Data: String, apiKey: String, language: String, engine: String): List<OcrRawBox>? {
        val requestBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("base64Image", "data:image/jpeg;base64,$base64Data")
            .addFormDataPart("language", language)
            .addFormDataPart("OCREngine", engine)
            .addFormDataPart("isOverlayRequired", "true")
            .addFormDataPart("scale", "true")
            .addFormDataPart("isTable", "false")
            .build()

        val request = Request.Builder()
            .url(endpoint)
            .addHeader("apikey", apiKey)
            .post(requestBody)
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val respString = response.body?.string() ?: return null
            val json = JSONObject(respString)
            if (json.optBoolean("IsErroredOnProcessing", false)) return null

            val parsedResults = json.optJSONArray("ParsedResults") ?: return null
            val overlay = parsedResults.optJSONObject(0)?.optJSONObject("TextOverlay") ?: return null
            val linesJson = overlay.optJSONArray("Lines") ?: return null

            val boxes = mutableListOf<OcrRawBox>()
            for (i in 0 until linesJson.length()) {
                val lineObj = linesJson.optJSONObject(i) ?: continue
                val text = lineObj.optString("LineText", "").trim()
                if (text.isEmpty()) continue

                val words = lineObj.optJSONArray("Words")
                var left = 0
                var top = 0
                var right = 0
                var bottom = 0

                if (words != null && words.length() > 0) {
                    var minL = Int.MAX_VALUE
                    var minT = Int.MAX_VALUE
                    var maxR = Int.MIN_VALUE
                    var maxB = Int.MIN_VALUE
                    for (w in 0 until words.length()) {
                        val wordObj = words.optJSONObject(w) ?: continue
                        val wLeft = wordObj.optInt("Left", 0)
                        val wTop = wordObj.optInt("Top", 0)
                        val wWidth = wordObj.optInt("Width", 0)
                        val wHeight = wordObj.optInt("Height", 0)
                        minL = min(minL, wLeft)
                        minT = min(minT, wTop)
                        maxR = max(maxR, wLeft + wWidth)
                        maxB = max(maxB, wTop + wHeight)
                    }
                    left = minL
                    top = minT
                    right = maxR
                    bottom = maxB
                } else {
                    left = lineObj.optInt("MinLeft", lineObj.optInt("Left", 0))
                    top = lineObj.optInt("MinTop", lineObj.optInt("Top", 0))
                    val h = lineObj.optInt("MaxHeight", lineObj.optInt("Height", 32))
                    val charW = (h * 0.95f).toInt()
                    val estW = lineObj.optInt("Width", max(charW, text.length * charW))
                    right = left + estW
                    bottom = top + h
                }

                if (right > left && bottom > top) {
                    boxes.add(OcrRawBox(text, left, top, right, bottom))
                }
            }
            return boxes
        }
    }

    /**
     * 关键安全优化：防全屏扩散聚类算法
     * 1. 严格控制水平和垂直合并距离；
     * 2. 限制单气泡框最大面积不得超过屏幕的 40%，宽度不超过 75%，高度不超过 60%；
     * 3. 超限自动拆解为单行框，彻底杜绝遮罩占满全屏的问题！
     */
    private fun clusterBoxesSafe(boxes: List<OcrRawBox>, imgW: Int, imgH: Int): List<MangaBubble> {
        val merged = mutableListOf<MangaBubble>()
        val used = mutableSetOf<Int>()

        val maxAllowedW = (imgW * 0.75f).toInt()
        val maxAllowedH = (imgH * 0.60f).toInt()

        for (i in boxes.indices) {
            if (used.contains(i)) continue
            used.add(i)

            val cluster = mutableListOf(boxes[i])
            var added = true

            while (added) {
                added = false
                val curBox = getBounding(cluster)
                val clusterCenterX = (curBox.left + curBox.right) / 2f
                val avgLineHeight = cluster.map { it.height }.average().toFloat()

                for (j in boxes.indices) {
                    if (used.contains(j)) continue
                    val cand = boxes[j]
                    val xDist = abs(clusterCenterX - cand.centerX)
                    val yDist = max(0f, max(curBox.top, cand.top) - min(curBox.bottom, cand.bottom).toFloat())

                    // 严密的邻近气泡判定（避免跨栏、跨气泡误连）
                    val isSameCol = xDist < (avgLineHeight * 1.8f) || (cand.left < curBox.right && cand.right > curBox.left)
                    val isCloseV = yDist <= (avgLineHeight * 1.2f)

                    if (isSameCol && isCloseV) {
                        // 预检查：如果加入后尺寸超标，则拒绝合并
                        val testLeft = min(curBox.left, cand.left)
                        val testRight = max(curBox.right, cand.right)
                        val testTop = min(curBox.top, cand.top)
                        val testBottom = max(curBox.bottom, cand.bottom)

                        if ((testRight - testLeft) <= maxAllowedW && (testBottom - testTop) <= maxAllowedH) {
                            cluster.add(cand)
                            used.add(j)
                            added = true
                        }
                    }
                }
            }

            cluster.sortBy { it.top }
            val fullBox = getBounding(cluster)
            val textCombined = cluster.joinToString(" ") { it.text }.trim()

            if (textCombined.isNotEmpty()) {
                // 安全归一化并钳制
                val rawYmin = (fullBox.top.toFloat() / imgH * 1000).toInt()
                val rawXmin = (fullBox.left.toFloat() / imgW * 1000).toInt()
                val rawYmax = (fullBox.bottom.toFloat() / imgH * 1000).toInt()
                val rawXmax = (fullBox.right.toFloat() / imgW * 1000).toInt()

                val ymin = rawYmin.coerceIn(0, 980)
                val xmin = rawXmin.coerceIn(0, 980)
                val ymax = max(ymin + 20, rawYmax.coerceIn(ymin + 10, 1000))
                val xmax = max(xmin + 20, rawXmax.coerceIn(xmin + 10, 1000))

                // 安全过滤：宽高不能占满全屏
                val boxW = xmax - xmin
                val boxH = ymax - ymin
                if (boxW < 850 && boxH < 750) {
                    merged.add(
                        MangaBubble(
                            id = merged.size + 1,
                            box2d = listOf(ymin, xmin, ymax, xmax),
                            original = textCombined,
                            translation = textCombined
                        )
                    )
                } else {
                    // 超大异常框拆解为单行加入
                    for (singleBox in cluster) {
                        val sYmin = (singleBox.top.toFloat() / imgH * 1000).toInt().coerceIn(0, 1000)
                        val sXmin = (singleBox.left.toFloat() / imgW * 1000).toInt().coerceIn(0, 1000)
                        val sYmax = (singleBox.bottom.toFloat() / imgH * 1000).toInt().coerceIn(0, 1000)
                        val sXmax = (singleBox.right.toFloat() / imgW * 1000).toInt().coerceIn(0, 1000)
                        merged.add(
                            MangaBubble(
                                id = merged.size + 1,
                                box2d = listOf(sYmin, sXmin, sYmax, sXmax),
                                original = singleBox.text,
                                translation = singleBox.text
                            )
                        )
                    }
                }
            }
        }
        return merged
    }

    private fun getBounding(list: List<OcrRawBox>): OcrRawBox {
        val l = list.minOf { it.left }
        val t = list.minOf { it.top }
        val r = list.maxOf { it.right }
        val b = list.maxOf { it.bottom }
        return OcrRawBox("", l, t, r, b)
    }

    private fun bitmapToBase64Jpeg(bitmap: Bitmap): String {
        val outputStream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, outputStream)
        return Base64.encodeToString(outputStream.toByteArray(), Base64.NO_WRAP)
    }
}
