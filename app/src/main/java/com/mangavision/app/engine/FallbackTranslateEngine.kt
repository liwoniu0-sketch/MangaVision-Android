package com.mangavision.app.engine

import com.mangavision.app.model.MangaBubble
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class FallbackTranslateEngine {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun translateWithGoogleFree(
        bubbles: List<MangaBubble>,
        targetLang: String = "zh-CN"
    ): List<MangaBubble> = withContext(Dispatchers.IO) {
        if (bubbles.isEmpty()) return@withContext bubbles

        val texts = bubbles.map { it.original ?: it.translation }
        val combinedText = texts.joinToString("\n")
        val tl = if (targetLang == "zh-TW") "zh-TW" else "zh-CN"
        val encoded = URLEncoder.encode(combinedText, "UTF-8")
        val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$tl&dt=t&q=$encoded"

        val request = Request.Builder().url(url).build()
        try {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext bubbles
                val jsonStr = resp.body?.string() ?: return@withContext bubbles
                val rootArray = JSONArray(jsonStr)
                val sentences = rootArray.optJSONArray(0) ?: return@withContext bubbles

                val sb = StringBuilder()
                for (i in 0 until sentences.length()) {
                    val s = sentences.optJSONArray(i)
                    sb.append(s?.optString(0, "") ?: "")
                }
                val translatedLines = sb.toString().split("\n")

                return@withContext bubbles.mapIndexed { idx, bubble ->
                    val trans = translatedLines.getOrNull(idx)?.trim()
                    bubble.copy(translation = if (!trans.isNullOrBlank()) trans else bubble.translation)
                }
            }
        } catch (e: Exception) {
            return@withContext bubbles
        }
    }

    suspend fun translateWithMicrosoftFree(
        bubbles: List<MangaBubble>,
        targetLang: String = "zh-CN"
    ): List<MangaBubble> = withContext(Dispatchers.IO) {
        if (bubbles.isEmpty()) return@withContext bubbles

        val to = if (targetLang == "zh-TW") "zh-Hant" else "zh-Hans"
        val endpoint = "https://api-edge.cognitive.microsofttranslator.com/translate?from=&to=$to&api-version=3.0&includeSentenceLength=true"

        val array = JSONArray()
        for (b in bubbles) {
            array.put(JSONObject().apply { put("Text", b.original ?: b.translation) })
        }

        val mediaType = "application/json; charset=utf-8".toMediaType()
        val request = Request.Builder()
            .url(endpoint)
            .post(array.toString().toRequestBody(mediaType))
            .build()

        try {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext bubbles
                val jsonStr = resp.body?.string() ?: return@withContext bubbles
                val resArray = JSONArray(jsonStr)

                return@withContext bubbles.mapIndexed { idx, bubble ->
                    val transObj = resArray.optJSONObject(idx)
                        ?.optJSONArray("translations")
                        ?.optJSONObject(0)
                    val trans = transObj?.optString("text", "")?.trim()
                    bubble.copy(translation = if (!trans.isNullOrBlank()) trans else bubble.translation)
                }
            }
        } catch (e: Exception) {
            return@withContext bubbles
        }
    }

    suspend fun translateWithDeepSeek(
        bubbles: List<MangaBubble>,
        apiKey: String,
        targetLang: String = "zh-CN"
    ): List<MangaBubble> = withContext(Dispatchers.IO) {
        if (bubbles.isEmpty() || apiKey.isBlank()) return@withContext bubbles
        return@withContext translateWithOpenAIStyle(
            bubbles = bubbles,
            baseUrl = "https://api.deepseek.com/v1",
            apiKey = apiKey,
            model = "deepseek-chat",
            targetLang = targetLang
        )
    }

    suspend fun translateWithOpenAIStyle(
        bubbles: List<MangaBubble>,
        baseUrl: String,
        apiKey: String,
        model: String,
        targetLang: String = "zh-CN"
    ): List<MangaBubble> = withContext(Dispatchers.IO) {
        if (bubbles.isEmpty() || apiKey.isBlank()) return@withContext bubbles

        val targetLabel = if (targetLang == "zh-TW") "繁体中文" else "简体中文"
        val inputList = JSONArray()
        for (b in bubbles) {
            inputList.put(JSONObject().apply {
                put("id", b.id)
                put("original", b.original ?: b.translation)
            })
        }

        val prompt = "你是一位顶级日本漫画汉化组翻译专家。请将下面列表中所有对话气泡翻译为纯正地道的【$targetLabel】对白。严禁输出任何外文原词，必须翻译每一个气泡！\n输入：" + inputList.toString() + "\n严格返回 JSON 数组格式：[{\"id\": 1, \"translation\": \"中文译文\"}]"

        val payload = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", "You are a professional comic translator. Translate dialogue into natural $targetLabel only.")
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", prompt)
                })
            })
            put("temperature", 0.1)
        }

        val cleanUrl = baseUrl.trimEnd('/') + "/chat/completions"
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val request = Request.Builder()
            .url(cleanUrl)
            .addHeader("Authorization", "Bearer $apiKey")
            .post(payload.toString().toRequestBody(mediaType))
            .build()

        try {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext bubbles
                val jsonStr = resp.body?.string() ?: return@withContext bubbles
                val resObj = JSONObject(jsonStr)
                val content = resObj.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content", "") ?: ""

                val map = parseTranslationMap(content)
                return@withContext bubbles.map { b ->
                    val trans = map[b.id]
                    b.copy(translation = if (!trans.isNullOrBlank()) trans else b.translation)
                }
            }
        } catch (e: Exception) {
            return@withContext bubbles
        }
    }

    private fun parseTranslationMap(content: String): Map<Int, String> {
        val map = mutableMapOf<Int, String>()
        val clean = content.replace("```json", "").replace("```", "").trim()
        try {
            val arr = JSONArray(clean)
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optInt("id", 0)
                val trans = item.optString("translation", "").trim()
                if (id > 0 && trans.isNotEmpty()) {
                    map[id] = trans
                }
            }
        } catch (e: Exception) {
            val regex = Regex("\"id\"\\s*:\\s*(\\d+)[\\s\\S]*?\"translation\"\\s*:\\s*\"([^\"]+)\"")
            for (m in regex.findAll(content)) {
                val id = m.groupValues[1].toIntOrNull() ?: 0
                val trans = m.groupValues[2].trim()
                if (id > 0 && trans.isNotEmpty()) {
                    map[id] = trans
                }
            }
        }
        return map
    }
}
