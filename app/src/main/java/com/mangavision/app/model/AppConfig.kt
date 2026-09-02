package com.mangavision.app.model

import android.content.Context
import com.google.gson.Gson

data class AppConfig(
    // 翻译模式: "ocr_then_translate" (第三方免费OCR+模型翻译) | "gemini_vision" (Gemini多模态视觉)
    var pipelineMode: String = "ocr_then_translate",
    
    // 翻译引擎类型: "gemini" | "google_free" | "microsoft_free" | "deepseek" | "custom_openai"
    var translateEngine: String = "gemini",
    
    // Gemini 配置 (默认翻译模型: gemini-3.5-flash-lite)
    var geminiKeys: String = "",
    var geminiModel: String = "gemini-3.5-flash-lite", // 默认基础翻译模型
    var customGeminiModel: String = "", // 自定义输入模型名称
    var geminiModelList: MutableList<String> = mutableListOf(
        "gemini-3.5-flash-lite",
        "gemini-2.5-flash",
        "gemini-2.0-flash",
        "gemini-2.5-pro",
        "gemini-1.5-flash"
    ),

    // 第三方免费 OCR 服务配置
    var ocrService: String = "ocr_space_free",
    var ocrCustomUrl: String = "",
    var ocrApiKeyList: MutableList<String> = mutableListOf(
        "K88888888888957",
        "K87878787888957",
        "helloworld",
        "K81234567888957",
        "K85555555555957"
    ),
    var sourceLang: String = "jpn", // "jpn" | "eng" | "kor" | "chs"
    var targetLang: String = "zh-CN", // "zh-CN" | "zh-TW"

    // 备用引擎
    var deepseekKey: String = "",
    var customOpenaiUrl: String = "https://api.openai.com/v1",
    var customOpenaiKey: String = "",
    var customOpenaiModel: String = "",

    // 视觉与外观个性化调节
    var fontSizeScale: Float = 1.0f, // 0.6x ~ 1.6x 字体大小倍率
    var textColorHex: String = "#0F172A", // 字体颜色 (默认深墨黑)
    var bgOpacityPercent: Int = 92, // 背景框不透明度 (0% 完全透明 ~ 100% 纯白)

    var floatBubbleSizeDp: Int = 48
) {
    fun getEffectiveGeminiModel(): String {
        return if (customGeminiModel.isNotBlank()) {
            customGeminiModel.trim()
        } else if (geminiModel.isNotBlank()) {
            geminiModel.trim()
        } else {
            "gemini-3.5-flash-lite"
        }
    }

    companion object {
        private const val PREFS_NAME = "manga_vision_prefs"
        private const val KEY_CONFIG = "config_json"

        fun load(context: Context): AppConfig {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val json = prefs.getString(KEY_CONFIG, null)
            return if (json != null) {
                try {
                    val cfg = Gson().fromJson(json, AppConfig::class.java)
                    if (cfg.geminiModel.isBlank()) cfg.geminiModel = "gemini-3.5-flash-lite"
                    if (cfg.textColorHex.isBlank()) cfg.textColorHex = "#0F172A"
                    if (cfg.fontSizeScale <= 0.1f) cfg.fontSizeScale = 1.0f
                    cfg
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
