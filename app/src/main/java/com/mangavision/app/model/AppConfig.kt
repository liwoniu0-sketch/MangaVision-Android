package com.mangavision.app.model

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class AppConfig(
    var service: String = "gemini", // "gemini" | "ocr_llm" | "ocr_google" | "ocr_microsoft"
    var geminiKeys: String = "",
    var geminiModel: String = "gemini-2.0-flash-lite", // 基础默认模型
    var geminiModelList: MutableList<String> = mutableListOf(
        "gemini-2.0-flash-lite",
        "gemini-2.5-flash-lite",
        "gemini-2.5-flash",
        "gemini-2.0-flash",
        "gemini-2.5-pro",
        "gemini-1.5-flash"
    ),
    var ocrApiKeyList: MutableList<String> = mutableListOf(
        "K88888888888957",
        "K87878787888957",
        "helloworld",
        "K81234567888957"
    ),
    var sourceLang: String = "jpn", // "jpn" | "eng" | "kor" | "chs"
    var targetLang: String = "zh-CN", // "zh-CN" | "zh-TW"
    var deepseekKey: String = "",
    var customOpenaiUrl: String = "https://api.openai.com/v1",
    var customOpenaiKey: String = "",
    var customOpenaiModel: String = "gpt-4o-mini",
    var deeplxUrl: String = "https://api.deeplx.org/translate",
    var floatBubbleSizeDp: Int = 48,
    var autoHideTimeoutSec: Int = 0 // 0 为手动点击切换/关闭
) {
    companion object {
        private const val PREFS_NAME = "manga_vision_prefs"
        private const val KEY_CONFIG = "config_json"

        fun load(context: Context): AppConfig {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val json = prefs.getString(KEY_CONFIG, null)
            return if (json != null) {
                try {
                    Gson().fromJson(json, AppConfig::class.java)
                } catch (e: Exception) {
                    AppConfig()
                }
            } else {
                AppConfig()
            }
        }

        fun save(context: Context, config: AppConfig) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val json = Gson().toJson(config)
            prefs.edit().putString(KEY_CONFIG, json).apply()
        }
    }
}
