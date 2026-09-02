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

    /**
     * 模式一：纯文本对白翻译（配合第三方免费 OCR 提取的气泡使用）
     * 默认模型：gemini-3.5-flash-lite 或用户自定义模型
     */
    suspend fun translateBubbleTexts(
        bubbles: List<MangaBubble>,
        rawKeys: String,
        model: String = "gemini-3.5-flash-lite",
        targetLang: String = "zh-CN",
        sourceLang: String = "jpn"
    ): List<MangaBubble> = withContext(Dispatchers.IO) {
        if (bubbles.isEmpty()) return@withContext bubbles
        val keys = parseApiKeys(rawKeys)
        if (keys.isEmpty()) {
            throw IllegalArgumentException("未配置 Gemini API Key，请在主界面填入有效 Key！")
        }

        val targetLabel = if (targetLang == "zh-TW") "繁体中文" else "简体中文"
        val inputListJson = JSONArray().apply {
            bubbles.forEach { b ->
                put(JSONObject().apply {
                    put("id", b.id)
                    put("original", b.original ?: b.translation)
                })
            }
        }.toString()

        val prompt = """
你是一位顶级日本漫画汉化组翻译专家。
请将下面第三方 OCR 提取出的生肉漫画（源语言：$sourceLang）对话气泡翻译为地道流利的【$targetLabel】。

【绝对禁令】
1. 必须翻译列表中的【每一个气泡】，严禁遗漏！
2. 译文中【严禁包含任何日文假名、外文原词】，只输出纯正地道的【$targetLabel】！
3. 语言符合漫画口语风格，生动流畅、精炼传神！

【输入列表】
$inputListJson

请严格返回纯 JSON 数组格式：
```json
[
  { "id": 1, "translation": "纯中文译文" }
]
```
        """.trimIndent()

        var lastError: Exception? = null
        val totalKeys = keys.size

        for (i in 0 until totalKeys) {
            val keyIndex = (currentKeyIndex + i) % totalKeys
            val apiKey = keys[keyIndex]
            try {
                val translationMap = doTextRequest(apiKey, model, prompt)
                currentKeyIndex = (keyIndex + 1) % totalKeys
                if (translationMap.isNotEmpty()) {
                    return@withContext bubbles.map { b ->
                        val trans = translationMap[b.id]
                        b.copy(translation = if (!trans.isNullOrBlank()) trans else b.translation)
                    }
                }
            } catch (e: Exception) {
                lastError = e
            }
        }

        throw lastError ?: RuntimeException("所有 Gemini API Key 请求均失败！")
    }

    /**
     * 模式二：Gemini 视觉多模态直连汉化（单次请求完成气泡定位与汉化）
     */
    suspend fun translateScreenImage(
        bitmap: Bitmap,
        rawKeys: String,
        model: String = "gemini-3.5-flash-lite",
        targetLang: String = "zh-CN"
    ): List<MangaBubble> = withContext(Dispatchers.IO) {
        val keys = parseApiKeys(rawKeys)
        if (keys.isEmpty()) {
            throw IllegalArgumentException("未配置 Gemini API Key，请在主界面填入有效 Key！")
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
                val bubbles = doVisionRequest(apiKey, model, prompt, base64Data)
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

    private fun doTextRequest(apiKey: String, model: String, prompt: String): Map<Int, String> {
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
        val payload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply { put("text", prompt) })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.1)
                put("maxOutputTokens", 3500)
            })
        }

        val mediaType = "application/json; charset=utf-8".toMediaType()
        val body = payload.toString().toRequestBody(mediaType)
        val request = Request.Builder().url(endpoint).post(body).build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val errorBody = response.body?.string() ?: ""
                throw RuntimeException("Gemini HTTP ${response.code}: ${errorBody.take(120)}")
            }
            val respString = response.body?.string() ?: ""
            val jsonRoot = JSONObject(respString)
            val rawText = jsonRoot.optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)
                ?.optString("text", "") ?: ""

            return parseTranslationMap(rawText)
        }
    }

    private fun doVisionRequest(apiKey: String, model: String, prompt: String, base64Data: String): List<MangaBubble> {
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
        val request = Request.Builder().url(endpoint).post(body).build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val errorBody = response.body?.string() ?: ""
                throw RuntimeException("Gemini Vision HTTP ${response.code}: ${errorBody.take(120)}")
            }

            val respString = response.body?.string() ?: ""
            val jsonRoot = JSONObject(respString)
            val rawText = jsonRoot.optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)
                ?.optString("text", "") ?: ""

            return parseVisionJson(rawText)
        }
    }

    private fun parseTranslationMap(rawText: String): Map<Int, String> {
        val map = mutableMapOf<Int, String>()
        var clean = rawText.trim()
        val m = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```").matcher(clean)
        if (m.find()) clean = m.group(1)?.trim() ?: clean

        try {
            val arr = JSONArray(clean)
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optInt("id", 0)
                val trans = item.optString("translation", "").trim()
                if (id > 0 && trans.isNotEmpty()) map[id] = trans
            }
        } catch (_: Exception) {
            val regex = Pattern.compile("\"id\"\\s*:\\s*(\\d+)[\\s\\S]*?\"translation\"\\s*:\\s*\"([^\"]+)\"")
            val matcher = regex.matcher(rawText)
            while (matcher.find()) {
                val id = matcher.group(1)?.toIntOrNull() ?: 0
                val trans = matcher.group(2)?.trim() ?: ""
                if (id > 0 && trans.isNotEmpty()) map[id] = trans
            }
        }
        return map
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

    private fun parseApiKeys(raw: String): List<String> {
        return raw.split(Regex("[\\r\\n,，;；]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
    }
}
