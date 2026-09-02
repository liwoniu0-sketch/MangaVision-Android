package com.mangavision.app.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.AttributeSet
import android.view.View
import com.mangavision.app.model.AppConfig
import com.mangavision.app.model.MangaBubble
import kotlin.math.max

class MangaOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var bubbles: List<MangaBubble> = emptyList()
    private var isShowingTranslation: Boolean = false

    // 自定义外观参数
    private var fontSizeScale: Float = 1.0f
    private var textColor: Int = Color.parseColor("#0F172A")
    private var bgOpacityPercent: Int = 92

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFDF7") // 漫画纸质米白
        style = Paint.Style.FILL
        setShadowLayer(6f, 0f, 2f, Color.parseColor("#40000000"))
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    fun applyStyleConfig(config: AppConfig) {
        this.fontSizeScale = config.fontSizeScale.coerceIn(0.5f, 2.0f)
        this.bgOpacityPercent = config.bgOpacityPercent.coerceIn(0, 100)

        try {
            this.textColor = Color.parseColor(config.textColorHex)
        } catch (_: Exception) {
            this.textColor = Color.parseColor("#0F172A")
        }

        // 应用颜色与透明度
        textPaint.color = this.textColor
        val baseAlpha = (this.bgOpacityPercent / 100f * 255).toInt()
        bgPaint.alpha = baseAlpha
        borderPaint.alpha = minOf(255, (baseAlpha * 1.1f).toInt())

        invalidate()
    }

    fun setBubbles(list: List<MangaBubble>, config: AppConfig? = null) {
        if (config != null) {
            applyStyleConfig(config)
        }
        this.bubbles = list
        this.isShowingTranslation = list.isNotEmpty()
        visibility = if (isShowingTranslation) View.VISIBLE else View.GONE
        invalidate()
    }

    fun hasBubbles(): Boolean {
        return bubbles.isNotEmpty() && isShowingTranslation
    }

    fun toggleVisibility(): Boolean {
        if (bubbles.isEmpty()) return false
        isShowingTranslation = !isShowingTranslation
        visibility = if (isShowingTranslation) View.VISIBLE else View.GONE
        invalidate()
        return isShowingTranslation
    }

    fun clear() {
        this.bubbles = emptyList()
        this.isShowingTranslation = false
        visibility = View.GONE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isShowingTranslation || bubbles.isEmpty()) return

        val screenW = width.toFloat()
        val screenH = height.toFloat()

        for (bubble in bubbles) {
            if (bubble.box2d.size < 4) continue
            val ymin = bubble.box2d[0]
            val xmin = bubble.box2d[1]
            val ymax = bubble.box2d[2]
            val xmax = bubble.box2d[3]

            // 0~1000 归一化坐标转换为绝对像素
            val top = (ymin / 1000f) * screenH
            val left = (xmin / 1000f) * screenW
            val bottom = (ymax / 1000f) * screenH
            val right = (xmax / 1000f) * screenW

            val rectW = max(20f, right - left)
            val rectH = max(20f, bottom - top)

            // 安全防护：单个框绝不能超出屏幕 85% 宽高
            if (rectW > screenW * 0.88f && rectH > screenH * 0.75f) continue

            val rectF = RectF(left, top, right, bottom)
            val cornerRadius = minOf(16f, rectW / 4f, rectH / 4f)

            // 1. 绘制气泡背景遮罩（如果透明度 > 0）
            if (bgOpacityPercent > 0) {
                canvas.drawRoundRect(rectF, cornerRadius, cornerRadius, bgPaint)
                canvas.drawRoundRect(rectF, cornerRadius, cornerRadius, borderPaint)
            }

            // 2. 绘制自适应折行文字
            val text = bubble.translation
            if (text.isNotBlank()) {
                drawFittedText(canvas, text, rectF)
            }
        }
    }

    private fun drawFittedText(canvas: Canvas, text: String, rect: RectF) {
        val padding = 6f
        val availW = max(10f, rect.width() - padding * 2)
        val availH = max(10f, rect.height() - padding * 2)

        // 依据用户设置的 fontSizeScale 动态调整基础字号
        var targetTextSize = 28f * fontSizeScale
        var layout: StaticLayout? = null

        while (targetTextSize >= 10f) {
            textPaint.textSize = targetTextSize
            layout = StaticLayout.Builder.obtain(text, 0, text.length, textPaint, availW.toInt())
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1.1f)
                .setIncludePad(false)
                .build()

            if (layout.height <= availH) {
                break
            }
            targetTextSize -= 1.5f
        }

        if (layout != null) {
            val drawX = rect.left + padding
            val drawY = rect.top + (rect.height() - layout.height) / 2f

            canvas.save()
            canvas.translate(drawX, max(rect.top + padding, drawY))
            layout.draw(canvas)
            canvas.restore()
        }
    }
}
