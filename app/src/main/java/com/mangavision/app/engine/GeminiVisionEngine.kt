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

class GeminiVisionEngine {

    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val gson = Gson()
    private var currentKeyIndex = 0

    suspend fun translateScreenImage(
        bitmap: Bitmap,
        rawKeys: String,
        model: String,
        targetLang: String = "zh-CN"
    ): List<MangaBubble> = withContext(Dispatchers.IO) {
        val keys = parseApiKeys(rawKeys)
        if (keys.isEmpty()) {
            throw IllegalArgumentException("未配置 Gemini API Key，请在主界面填入有效 Key！")
        }

        // 压缩为适合网络传输的高清 JPEG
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
5. 严格返回纯 JSON 数组格式：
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

        var lastError: Exception? = null
        val totalKeys = keys.size

        for (i in 0 until totalKeys) {
            val keyIndex = (currentKeyIndex + i) % totalKeys
            val apiKey = keys[keyIndex]
            try {
                val bubbles = doRequest(apiKey, model, prompt, base64Data)
                currentKeyIndex = (keyIndex + 1) % totalKeys
                if (bubbles.isNotEmpty()) {
                    return@withContext bubbles
                }
            } catch (e: Exception) {
                lastError = e
            }
        }

        throw lastError ?: RuntimeException("所有 Gemini API Key 均请求失败！")
    }

    private fun doRequest(apiKey: String, model: String, prompt: String, base64Data: String): List<MangaBubble> {
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"

        val payload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply { put("text", prompt) })
                        put(JSONObject().apply {
                            put("inline_data", JSONObject().apply {
                                put("mime_type", "image/jpeg")
                                put("data", base64Data)
                            })
                        })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.1)
                put("maxOutputTokens", 4096)
            })
        }

        val mediaType = "application/json; charset=utf-8".toMediaType()
        val body = payload.toString().toRequestBody(mediaType)
        val request = Request.Builder()
            .url(endpoint)
            .post(body)
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val errorBody = response.body?.string() ?: ""
                throw RuntimeException("Gemini HTTP ${response.code}: ${errorBody.take(120)}")
            }

            val respString = response.body?.string() ?: ""
            val jsonRoot = JSONObject(respString)
            val candidates = jsonRoot.optJSONArray("candidates")
            val rawText = candidates?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.optJSONObject(0)
                ?.optString("text", "") ?: ""

            return parseJsonOutput(rawText)
        }
    }

    private fun parseJsonOutput(rawText: String): List<MangaBubble> {
        var clean = rawText.trim()
        val codeBlockPattern = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```", Pattern.CASE_INSENSITIVE)
        val matcher = codeBlockPattern.matcher(clean)
        if (matcher.find()) {
            clean = matcher.group(1)?.trim() ?: clean
        }

        try {
            val listType = object : TypeToken<List<MangaBubble>>() {}.type
            val list: List<MangaBubble> = gson.fromJson(clean, listType)
            return list.filter { it.box2d.size == 4 && !it.translation.isNullOrBlank() }
        } catch (e: Exception) {
            // 正则兜底解析
            val items = mutableListOf<MangaBubble>()
            val regex = Pattern.compile("\"box_2d\"\\s*:\\s*\\[\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*\\][\\s\\S]*?\"translation\"\\s*:\\s*\"([^\"]+)\"")
            val m = regex.matcher(rawText)
            var id = 1
            while (m.find()) {
                val ymin = m.group(1)?.toIntOrNull() ?: 0
                val xmin = m.group(2)?.toIntOrNull() ?: 0
                val ymax = m.group(3)?.toIntOrNull() ?: 0
                val xmax = m.group(4)?.toIntOrNull() ?: 0
                val translation = m.group(5) ?: ""
                items.add(MangaBubble(id++, listOf(ymin, xmin, ymax, xmax), null, translation))
            }
            return items
        }
    }

    private fun bitmapToBase64Jpeg(bitmap: Bitmap): String {
        val outputStream = ByteArrayOutputStream()
        // 限制最大边在 1600px 保证清晰度的同时极速上传
        val maxDim = 1600
        val scale = if (bitmap.width > maxDim || bitmap.height > maxDim) {
            maxDim.toFloat() / maxOf(bitmap.width, bitmap.height)
        } else {
            1.0f
        }

        val targetBmp = if (scale < 1.0f) {
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true)
        } else {
            bitmap
        }

        targetBmp.compress(Bitmap.CompressFormat.JPEG, 88, outputStream)
        val byteArray = outputStream.toByteArray()
        return Base64.encodeToString(byteArray, Base64.NO_WRAP)
    }

    private fun parseApiKeys(raw: String): List<String> {
        return raw.split(Regex("[\\r\\n,，;；]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
    }
}
