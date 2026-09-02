package com.mangavision.app.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.mangavision.app.R
import com.mangavision.app.engine.FallbackTranslateEngine
import com.mangavision.app.engine.GeminiVisionEngine
import com.mangavision.app.engine.OcrSpaceEngine
import com.mangavision.app.model.AppConfig
import com.mangavision.app.model.MangaBubble
import com.mangavision.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class FloatingService : Service() {

    private lateinit var windowManager: WindowManager
    private var floatView: View? = null
    private var overlayView: MangaOverlayView? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var screenDensity = 420

    private val serviceScope = CoroutineScope(Dispatchers.Main + Job())
    private val geminiEngine = GeminiVisionEngine()
    private val ocrEngine = OcrSpaceEngine()
    private val fallbackEngine = FallbackTranslateEngine()

    private var isTranslating = false
    private var lastBubbles: List<MangaBubble> = emptyList()

    companion object {
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val CHANNEL_ID = "MangaVisionForegroundServiceChannel"
        const val NOTIFICATION_ID = 1001

        var isRunning = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        updateScreenMetrics()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, createNotification())

        initFloatingBubble()
        initOverlayView()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val resultData = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)

        if (resultCode != 0 && resultData != null && mediaProjection == null) {
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = projectionManager.getMediaProjection(resultCode, resultData)
            setupVirtualDisplay()
        }

        return START_STICKY
    }

    private fun updateScreenMetrics() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val windowMetrics = windowManager.currentWindowMetrics
            val bounds = windowMetrics.bounds
            screenWidth = bounds.width()
            screenHeight = bounds.height()
            screenDensity = resources.configuration.densityDpi
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            screenWidth = dm.widthPixels
            screenHeight = dm.heightPixels
            screenDensity = dm.densityDpi
        }
    }

    @SuppressLint("WrongConstant")
    private fun setupVirtualDisplay() {
        imageReader?.close()
        virtualDisplay?.release()

        imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "MangaVisionCapture",
            screenWidth,
            screenHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            null
        )
    }

    private fun initFloatingBubble() {
        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth - 180
            y = screenHeight / 3
        }

        floatView = LayoutInflater.from(this).inflate(R.layout.layout_floating_bubble, null)
        windowManager.addView(floatView, params)

        val bubbleRoot = floatView?.findViewById<View>(R.id.bubble_root)
        val progressBar = floatView?.findViewById<ProgressBar>(R.id.bubble_progress)
        val icon = floatView?.findViewById<ImageView>(R.id.bubble_icon)

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var lastClickTime = 0L

        bubbleRoot?.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(floatView, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = abs(event.rawX - initialTouchX)
                    val dy = abs(event.rawY - initialTouchY)
                    if (dx < 10 && dy < 10) {
                        val now = System.currentTimeMillis()
                        if (now - lastClickTime < 300) {
                            // 双击：切换【原图/译图】
                            toggleTranslationView()
                        } else {
                            // 单击：触发全屏瞬时汉化
                            triggerScreenTranslation()
                        }
                        lastClickTime = now
                    } else {
                        // 吸附到最近边缘
                        params.x = if (params.x < screenWidth / 2) 20 else screenWidth - 180
                        windowManager.updateViewLayout(floatView, params)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun initOverlayView() {
        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // 默认让覆盖层能够接收点击以切换原图，也可穿透
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )

        overlayView = MangaOverlayView(this).apply {
            onOverlayClickListener = {
                val isShown = toggleVisibility()
                showToast(if (isShown) "已显示汉化" else "已切换回原图")
            }
        }
        windowManager.addView(overlayView, params)
    }

    private fun toggleTranslationView() {
        overlayView?.let {
            val shown = it.toggleVisibility()
            vibrateShort()
            showToast(if (shown) "👁️ 译图模式" else "🖼️ 原图模式")
        }
    }

    private fun triggerScreenTranslation() {
        if (isTranslating) {
            showToast("正在翻译中，请稍候...")
            return
        }

        vibrateShort()
        setBubbleLoading(true)
        isTranslating = true

        serviceScope.launch {
            try {
                // 1. 无感截取屏幕 Bitmap
                val bitmap = captureScreenBitmap()
                if (bitmap == null) {
                    showToast("截屏失败，请检查截屏授权")
                    setBubbleLoading(false)
                    isTranslating = false
                    return@launch
                }

                val config = AppConfig.load(applicationContext)

                // 2. 执行双轨容灾翻译流水线
                val bubbles = processTranslationPipeline(bitmap, config)

                if (bubbles.isNotEmpty()) {
                    lastBubbles = bubbles
                    overlayView?.setBubbles(bubbles)
                    vibrateShort()
                    showToast("✨ 汉化完成 (共 ${bubbles.size} 处气泡)")
                } else {
                    showToast("未检测到有效气泡文字")
                }
            } catch (e: Exception) {
                showToast("翻译出错: ${e.message}")
            } finally {
                setBubbleLoading(false)
                isTranslating = false
            }
        }
    }

    private suspend fun processTranslationPipeline(bitmap: Bitmap, config: AppConfig): List<MangaBubble> = withContext(Dispatchers.IO) {
        // 首选：Gemini 原生多模态视觉直连（单次请求完成气泡定位与汉化）
        if (config.geminiKeys.isNotBlank()) {
            try {
                val results = geminiEngine.translateScreenImage(
                    bitmap = bitmap,
                    rawKeys = config.geminiKeys,
                    model = config.geminiModel,
                    targetLang = config.targetLang
                )
                if (results.isNotEmpty()) return@withContext results
            } catch (e: Exception) {
                // Gemini 失败，平滑降级至备用 OCR 轨道
            }
        }

        // 备选保底：OCR.space 免费多引擎提取 + 混合翻译
        val ocrBoxes = ocrEngine.recognizeBoxes(bitmap, config.ocrApiKeyList, config.sourceLang)
        if (ocrBoxes.isEmpty()) return@withContext emptyList()

        // 翻译文本
        var translated = when (config.service) {
            "ocr_google" -> fallbackEngine.translateWithGoogleFree(ocrBoxes, config.targetLang)
            "ocr_microsoft" -> fallbackEngine.translateWithMicrosoftFree(ocrBoxes, config.targetLang)
            else -> {
                if (config.deepseekKey.isNotBlank()) {
                    fallbackEngine.translateWithDeepSeek(ocrBoxes, config.deepseekKey, config.targetLang)
                } else {
                    fallbackEngine.translateWithGoogleFree(ocrBoxes, config.targetLang)
                }
            }
        }

        if (translated.isEmpty() || translated.all { it.translation == it.original }) {
            translated = fallbackEngine.translateWithGoogleFree(ocrBoxes, config.targetLang)
        }

        return@withContext translated
    }

    private fun captureScreenBitmap(): Bitmap? {
        val reader = imageReader ?: return null
        val image = reader.acquireLatestImage() ?: reader.acquireNextImage() ?: return null

        val planes = image.planes
        val buffer = planes[0].buffer
        val pixelStride = planes[0].pixelStride
        val rowStride = planes[0].rowStride
        val rowPadding = rowStride - pixelStride * image.width

        val bitmap = Bitmap.createBitmap(
            image.width + rowPadding / pixelStride,
            image.height,
            Bitmap.Config.ARGB_8888
        )
        bitmap.copyPixelsFromBuffer(buffer)
        image.close()

        return Bitmap.createBitmap(bitmap, 0, 0, screenWidth, screenHeight)
    }

    private fun setBubbleLoading(loading: Boolean) {
        floatView?.findViewById<ProgressBar>(R.id.bubble_progress)?.visibility =
            if (loading) View.VISIBLE else View.GONE
        floatView?.findViewById<ImageView>(R.id.bubble_icon)?.alpha =
            if (loading) 0.3f else 1.0f
    }

    private fun vibrateShort() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vibratorManager.defaultVibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            } else {
                @Suppress("DEPRECATION")
                val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                vibrator.vibrate(50)
            }
        } catch (_: Exception) {}
    }

    private fun showToast(msg: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val serviceChannel = NotificationChannel(
                CHANNEL_ID,
                "MangaVision 悬浮服务通道",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(serviceChannel)
        }
    }

    private fun createNotification(): Notification {
        val notificationIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, notificationIntent,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.service_notification_title))
            .setContentText(getString(R.string.service_notification_desc))
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(pendingIntent)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        if (floatView != null) windowManager.removeView(floatView)
        if (overlayView != null) windowManager.removeView(overlayView)
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
    }
}
