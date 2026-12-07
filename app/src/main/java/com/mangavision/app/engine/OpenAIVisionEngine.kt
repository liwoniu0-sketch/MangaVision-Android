package com.mangavision.app.engine

import android.graphics.Bitmap
import android.util.Base64
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.mangavision.app.model.MangaBubble
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * OpenAI 兼容格式的整屏视觉汉化引擎。
 * 适用于任意提供视觉模型的 OpenAI 兼容中转（GPT-4o / Qwen-VL / GLM-4V 等）。
 * 与 GeminiVisionEngine 使用完全相同的 box_2d 归一化坐标协议，可直接复用覆盖层。
 */
class OpenAIVisionEngine {

    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val gson = Gson()

    suspend fun translateScreenImage(
        bitmap: Bitmap,
        baseUrl: String,
        apiKey: String,
        model: String,
        targetLang: String = "zh-CN"
    ): List<MangaBubble> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            throw IllegalArgumentException("未配置自定义 API Key，请在主界面填入！")
        }
        if (model.isBlank()) {
            throw IllegalArgumentException("未配置自定义视觉模型名，请在主界面填入！")
        }

        val base64Data = bitmapToBase64Jpeg(bitmap)
        val targetLabel = if (targetLang == "zh-TW") "繁体中文" else "简体中文"

        val prompt = """
你是一位顶级日本漫画汉化组视觉翻译专家。
请仔细观察并深度分析这页漫画生肉图片，找出画面中的【所有】对话气泡、旁白框和文字区域，精确定位其坐标并将所有对白翻译为地道流利的【$targetLabel】。

【输出规范】
1. 必须找出画面中的【每一个气泡】，严禁遗漏！
2. 每一个气泡给出归一化 2D 边界框 [ymin, xmin, ymax, xmax]，坐标范围为 0 到 1000（图像左上角为 [0, 0]，右下角为 [1000, 1000]）；
3. 边界框必须完整包裹该气泡的文字区域；
4. 译文必须为纯正地道的【$targetLabel】，严禁包含任何日文原词、假名或英文单词！
5. 严格返回纯 JSON 数组格式，不要输出任何多余解释：
```json
[
  {
    "id": 1,
    "box_2d": [ymin, xmin, ymax, xmax],
    "original": "日文原文",
    "translation": "纯中文译文"
  }
]
```
        """.trimIndent()

        val payload = JSONObject().apply {
            put("model", model.trim())
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", JSONArray().apply {
                        put(JSONObject().apply {
                            put("type", "text")
                            put("text", prompt)
                        })
                        put(JSONObject().apply {
                            put("type", "image_url")
                            put("image_url", JSONObject().apply {
                                put("url", "data:image/jpeg;base64,$base64Data")
                                put("detail", "high")
                            })
                        })
                    })
                })
            })
            put("temperature", 0.1)
            put("max_tokens", 4096)
        }

        val endpoint = baseUrl.trim().trimEnd('/') + "/chat/completions"
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val request = Request.Builder()
            .url(endpoint)
            .addHeader("Authorization", "Bearer ${apiKey.trim()}")
            .addHeader("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(mediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val respString = response.body?.string() ?: ""
            if (!response.isSuccessful) {
                throw RuntimeException("自定义视觉 API HTTP ${response.code}: ${respString.take(160)}")
            }
            val jsonRoot = JSONObject(respString)
            val content = jsonRoot.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content", "") ?: ""

            val bubbles = parseVisionJson(content)
            if (bubbles.isEmpty()) {
                throw RuntimeException("自定义视觉 API 未返回有效气泡（模型可能不支持视觉或输出格式异常）")
            }
            return@withContext bubbles
        }
    }

    private fun parseVisionJson(rawText: String): List<MangaBubble> {
        var clean = rawText.trim()
        val m = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```").matcher(clean)
        if (m.find()) clean = m.group(1)?.trim() ?: clean

        try {
            val listType = object : TypeToken<List<MangaBubble>>() {}.type
            val list: List<MangaBubble> = gson.fromJson(clean, listType)
            return list.filter { it.box2d.size == 4 && !it.translation.isNullOrBlank() }
        } catch (_: Exception) {
            val items = mutableListOf<MangaBubble>()
            val regex = Pattern.compile("\"box_2d\"\\s*:\\s*\\[\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*\\][\\s\\S]*?\"translation\"\\s*:\\s*\"([^\"]+)\"")
            val matcher = regex.matcher(rawText)
            var id = 1
            while (matcher.find()) {
                val ymin = matcher.group(1)?.toIntOrNull() ?: 0
                val xmin = matcher.group(2)?.toIntOrNull() ?: 0
                val ymax = matcher.group(3)?.toIntOrNull() ?: 0
                val xmax = matcher.group(4)?.toIntOrNull() ?: 0
                val translation = matcher.group(5) ?: ""
                items.add(MangaBubble(id++, listOf(ymin, xmin, ymax, xmax), null, translation))
            }
            return items
        }
    }

    private fun bitmapToBase64Jpeg(bitmap: Bitmap): String {
        val outputStream = ByteArrayOutputStream()
        val maxDim = 1600
        val scale = if (bitmap.width > maxDim || bitmap.height > maxDim) {
            maxDim.toFloat() / maxOf(bitmap.width, bitmap.height)
        } else 1.0f

        val targetBmp = if (scale < 1.0f) {
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true)
        } else bitmap

        targetBmp.compress(Bitmap.CompressFormat.JPEG, 88, outputStream)
        return Base64.encodeToString(outputStream.toByteArray(), Base64.NO_WRAP)
    }
}
