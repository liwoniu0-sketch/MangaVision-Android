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
import kotlin.math.min

class MangaOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var bubbles: List<MangaBubble> = emptyList()
    private var isShowingTranslation: Boolean = false

    // 视觉参数
    private var fontSizeScale: Float = 1.0f
    private var textColor: Int = Color.parseColor("#0F172A")
    private var bgOpacityPercent: Int = 85

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFDF7") // 漫画纸质米白色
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
        this.fontSizeScale = config.getEffectiveFontSizeScale()
        this.bgOpacityPercent = config.getEffectiveBgOpacityPercent()

        try {
            this.textColor = Color.parseColor(config.textColorHex)
        } catch (_: Exception) {
            this.textColor = Color.parseColor("#0F172A")
        }

        textPaint.color = this.textColor
        val baseAlpha = (this.bgOpacityPercent / 100f * 255).toInt()
        bgPaint.alpha = baseAlpha
        borderPaint.alpha = minOf(255, (baseAlpha * 1.1f).toInt())

        invalidate()
    }

    /**
     * 接收气泡并执行【密集与重叠区域智能融合】
     * 彻底解决：密集对白处多个白底遮罩互相叠层盖字的问题！
     */
    fun setBubbles(rawList: List<MangaBubble>, config: AppConfig? = null) {
        if (config != null) {
            applyStyleConfig(config)
        }

        val fusedList = fuseDenseAndOverlappingBubbles(rawList)
        this.bubbles = fusedList
        this.isShowingTranslation = fusedList.isNotEmpty()
        visibility = if (isShowingTranslation) View.VISIBLE else View.GONE
        invalidate()
    }

    /**
     * 核心算法：重叠与高密度相邻气泡融合
     */
    private fun fuseDenseAndOverlappingBubbles(list: List<MangaBubble>): List<MangaBubble> {
        if (list.size <= 1) return list

        val result = mutableListOf<MangaBubble>()
        val used = BooleanArray(list.size)

        for (i in list.indices) {
            if (used[i]) continue
            used[i] = true

            val cluster = mutableListOf(list[i])
            var changed = true

            while (changed) {
                changed = false
                var curYmin = cluster.minOf { it.box2d[0] }
                var curXmin = cluster.minOf { it.box2d[1] }
                var curYmax = cluster.maxOf { it.box2d[2] }
                var curXmax = cluster.maxOf { it.box2d[3] }

                for (j in list.indices) {
                    if (used[j]) continue
                    val cand = list[j]
                    val cYmin = cand.box2d[0]
                    val cXmin = cand.box2d[1]
                    val cYmax = cand.box2d[2]
                    val cXmax = cand.box2d[3]

                    // 计算水平与垂直重叠/距离
                    val xOverlap = max(0, min(curXmax, cXmax) - max(curXmin, cXmin))
                    val yOverlap = max(0, min(curYmax, cYmax) - max(curYmin, cYmin))

                    val xDist = if (xOverlap > 0) 0 else max(0, max(curXmin, cXmin) - min(curXmax, cXmax))
                    val yDist = if (yOverlap > 0) 0 else max(0, max(curYmin, cYmin) - min(curYmax, cYmax))

                    // 判定为同一密集对话框的条件：有几何重叠，或紧密相邻 (xDist < 25 && yDist < 35)
                    val isOverlapping = (xOverlap > 0 && yOverlap > 0) || (xDist < 25 && yDist < 35)

                    if (isOverlapping) {
                        // 安全检查：合并后不能成为全屏异常框
                        val unionW = max(curXmax, cXmax) - min(curXmin, cXmin)
                        val unionH = max(curYmax, cYmax) - min(curYmin, cYmin)

                        if (unionW < 850 && unionH < 750) {
                            cluster.add(cand)
                            used[j] = true
                            changed = true
                        }
                    }
                }
            }

            if (cluster.size == 1) {
                result.add(cluster[0])
            } else {
                // 将密集多段气泡按从上到下顺序排序
                cluster.sortBy { it.box2d[0] }

                val unionYmin = cluster.minOf { it.box2d[0] }
                val unionXmin = cluster.minOf { it.box2d[1] }
                val unionYmax = cluster.maxOf { it.box2d[2] }
                val unionXmax = cluster.maxOf { it.box2d[3] }

                // 智能拼接多段落对白，过滤完全重复的文本，段落间用明确分行隔开
                val textSet = mutableSetOf<String>()
                val combinedTextList = mutableListOf<String>()
                for (b in cluster) {
                    val t = b.translation.trim()
                    if (t.isNotEmpty() && !textSet.contains(t)) {
                        textSet.add(t)
                        combinedTextList.add(t)
                    }
                }

                val finalText = combinedTextList.joinToString("\n")

                result.add(
                    MangaBubble(
                        id = result.size + 1,
                        box2d = listOf(unionYmin, unionXmin, unionYmax, unionXmax),
                        original = cluster.joinToString(" ") { it.original ?: "" },
                        translation = finalText
                    )
                )
            }
        }

        return result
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

            val top = (ymin / 1000f) * screenH
            val left = (xmin / 1000f) * screenW
            val bottom = (ymax / 1000f) * screenH
            val right = (xmax / 1000f) * screenW

            val rectW = max(20f, right - left)
            val rectH = max(20f, bottom - top)

            if (rectW > screenW * 0.88f && rectH > screenH * 0.75f) continue

            val rectF = RectF(left, top, right, bottom)
            val cornerRadius = minOf(16f, rectW / 4f, rectH / 4f)

            // 1. 绘制统一的无重叠背景框
            if (bgOpacityPercent > 0) {
                canvas.drawRoundRect(rectF, cornerRadius, cornerRadius, bgPaint)
                canvas.drawRoundRect(rectF, cornerRadius, cornerRadius, borderPaint)
            }

            // 2. 绘制多段落自适应折行文字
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

        var targetTextSize = 28f * fontSizeScale
        var layout: StaticLayout? = null

        while (targetTextSize >= 9f) {
            textPaint.textSize = targetTextSize
            layout = StaticLayout.Builder.obtain(text, 0, text.length, textPaint, availW.toInt())
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(2f, 1.15f)
                .setIncludePad(false)
                .build()

            if (layout.height <= availH) {
                break
            }
            targetTextSize -= 1.2f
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
