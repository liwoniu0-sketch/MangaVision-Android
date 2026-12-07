package com.mangavision.app.model

import android.content.Context
import com.google.gson.Gson

data class AppConfig(
    // 工作模式: "ocr_then_translate" (先OCR再翻译) | "vision_direct" (整屏视觉直连)
    var pipelineMode: String = "ocr_then_translate",

    // API 来源: "gemini" (Gemini 官方) | "custom_openai" (任意 OpenAI 兼容中转)
    var apiProvider: String = "gemini",

    // 翻译引擎类型（保留兼容旧配置）: "gemini" | "google_free" | "microsoft_free" | "deepseek" | "custom_openai"
    var translateEngine: String = "gemini",

    // Gemini 配置 (默认翻译模型: gemini-3.5-flash-lite)
    var geminiKeys: String = "",
    var geminiModel: String = "gemini-3.5-flash-lite",
    var customGeminiModel: String = "",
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

    // 自定义 OpenAI 兼容中转 API（视觉直连与纯文字翻译共用同一套地址/Key/模型）
    var customOpenaiUrl: String = "https://api.openai.com/v1",
    var customOpenaiKey: String = "",
    var customOpenaiModel: String = "",

    // 视觉与外观个性化调节 (以 50% 为基准标准值)
    var fontSizeProgress: Int = 50, // 0..100 (50 为 1.0x 标准基准值)
    var bgOpacityProgress: Int = 50, // 0..100 (50 为 85% 推荐基准值)
    var textColorHex: String = "#0F172A", // 字体颜色 (默认深墨黑)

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

    /** 是否走整屏视觉直连模式 */
    fun isVisionDirect(): Boolean = pipelineMode == "vision_direct"

    /** 是否使用自定义 OpenAI 兼容中转 */
    fun isCustomOpenAi(): Boolean = apiProvider == "custom_openai"

    /** 自定义中转地址：自动去掉尾部斜杠，避免拼出 //chat/completions */
    fun getEffectiveCustomOpenaiUrl(): String {
        return customOpenaiUrl.trim().trimEnd('/').ifBlank { "https://api.openai.com/v1" }
    }

    /**
     * 字体缩放比例：50% 对应 1.0x 基准值
     * 0% 对应 0.4x (紧凑小字)
     * 100% 对应 1.8x (清晰大字)
     */
    fun getEffectiveFontSizeScale(): Float {
        val p = fontSizeProgress.coerceIn(0, 100)
        return if (p <= 50) {
            0.4f + (p / 50f) * 0.6f // 0 -> 0.4x, 50 -> 1.0x
        } else {
            1.0f + ((p - 50) / 50f) * 0.8f // 50 -> 1.0x, 100 -> 1.8x
        }
    }

    /**
     * 背景不透明度百分比：50% 对应 85% 推荐纸质基准值
     * 0% 对应 0% (完全透明，无底色)
     * 100% 对应 100% (纯白不透)
     */
    fun getEffectiveBgOpacityPercent(): Int {
        val p = bgOpacityProgress.coerceIn(0, 100)
        return if (p <= 50) {
            ((p / 50f) * 85f).toInt() // 0 -> 0%, 50 -> 85%
        } else {
            (85f + ((p - 50) / 50f) * 15f).toInt() // 50 -> 85%, 100 -> 100%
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
                    // 旧配置兼容：老版本把视觉模式叫 gemini_vision
                    if (cfg.pipelineMode == "gemini_vision") cfg.pipelineMode = "vision_direct"
                    if (cfg.pipelineMode.isBlank()) cfg.pipelineMode = "ocr_then_translate"
                    if (cfg.apiProvider.isBlank()) cfg.apiProvider = "gemini"
                    if (cfg.customOpenaiUrl.isBlank()) cfg.customOpenaiUrl = "https://api.openai.com/v1"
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
