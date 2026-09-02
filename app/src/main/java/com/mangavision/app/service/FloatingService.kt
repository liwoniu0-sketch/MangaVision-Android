package com.mangavision.app.service

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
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
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.ProgressBar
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class FloatingService : Service() {

    private val TAG = "MangaVisionService"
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
        const val CHANNEL_ID = "MangaVisionForegroundServiceChannel_v3"
        const val NOTIFICATION_ID = 3003

        const val ACTION_SERVICE_STARTED = "com.mangavision.app.ACTION_SERVICE_STARTED"
        const val ACTION_SERVICE_STOPPED = "com.mangavision.app.ACTION_SERVICE_STOPPED"

        var isRunning = false

        fun isServiceRunningInSystem(context: Context): Boolean {
            return isRunning
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        Log.i(TAG, "FloatingService onCreate...")
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        updateScreenMetrics()
        createNotificationChannel()

        // 核心修复：Android 14 (API 34) / Android 15 / Android 16 严格前台服务声明
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (Build.VERSION.SDK_INT >= 34) {
                    startForeground(
                        NOTIFICATION_ID,
                        createNotification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    )
                } else {
                    startForeground(
                        NOTIFICATION_ID,
                        createNotification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE
                    )
                }
            } else {
                startForeground(NOTIFICATION_ID, createNotification())
            }
        } catch (e: Exception) {
            Log.e(TAG, "startForeground error", e)
        }

        // 初始化悬浮层与悬浮球
        initOverlayView()
        initFloatingBubble()

        // 广播服务启动通知
        sendBroadcast(Intent(ACTION_SERVICE_STARTED).setPackage(packageName))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val resultData = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)

        if (resultCode != 0 && resultData != null) {
            try {
                val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjection?.stop()
                mediaProjection = projectionManager.getMediaProjection(resultCode, resultData)

                // 注册 MediaProjection 生命周期回调
                mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        Log.w(TAG, "MediaProjection onStop triggered")
                        mediaProjection = null
                    }
                }, Handler(Looper.getMainLooper()))

                setupVirtualDisplay()
                Log.i(TAG, "MediaProjection initialized successfully!")
            } catch (e: Exception) {
                Log.e(TAG, "MediaProjection initialization failed", e)
                showToast("录屏绑定失败: ${e.message}")
            }
        }

        return START_STICKY
    }

    private fun updateScreenMetrics() {
        try {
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
        } catch (e: Exception) {
            Log.w(TAG, "updateScreenMetrics error", e)
        }
        if (screenWidth <= 0) screenWidth = 1080
        if (screenHeight <= 0) screenHeight = 2400
    }

    @SuppressLint("WrongConstant")
    private fun setupVirtualDisplay() {
        try {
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
        } catch (e: Exception) {
            Log.e(TAG, "setupVirtualDisplay error", e)
        }
    }

    private fun initFloatingBubble() {
        try {
            val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val density = resources.displayMetrics.density
            val bubbleSizePx = (58 * density).toInt()

            val params = WindowManager.LayoutParams(
                bubbleSizePx,
                bubbleSizePx,
                layoutType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = screenWidth - bubbleSizePx - (16 * density).toInt()
                y = screenHeight / 3
            }

            floatView = LayoutInflater.from(this).inflate(R.layout.layout_floating_bubble, null)
            windowManager.addView(floatView, params)

            val bubbleRoot = floatView?.findViewById<View>(R.id.bubble_root)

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
                        try {
                            windowManager.updateViewLayout(floatView, params)
                        } catch (_: Exception) {}
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        val dx = abs(event.rawX - initialTouchX)
                        val dy = abs(event.rawY - initialTouchY)
                        if (dx < 12 && dy < 12) {
                            val now = System.currentTimeMillis()
                            if (now - lastClickTime < 350) {
                                toggleTranslationView()
                            } else {
                                triggerScreenTranslation()
                            }
                            lastClickTime = now
                        } else {
                            val halfScreen = screenWidth / 2
                            params.x = if (params.x < halfScreen) (12 * density).toInt() else screenWidth - bubbleSizePx - (12 * density).toInt()
                            try {
                                windowManager.updateViewLayout(floatView, params)
                            } catch (_: Exception) {}
                        }
                        true
                    }
                    else -> false
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "initFloatingBubble error", e)
            showToast("添加悬浮球失败: ${e.message}\n请检查红米【后台弹出界面】和【悬浮窗】权限")
        }
    }

    private fun initOverlayView() {
        try {
            val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                layoutType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )

            overlayView = MangaOverlayView(this).apply {
                onOverlayClickListener = {
                    val isShown = toggleVisibility()
                    showToast(if (isShown) "已显示汉化" else "已切换回原图")
                }
            }
            windowManager.addView(overlayView, params)
        } catch (e: Exception) {
            Log.e(TAG, "initOverlayView error", e)
        }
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
            showToast("正在汉化中，请稍候...")
            return
        }

        vibrateShort()
        setBubbleLoading(true)
        isTranslating = true

        serviceScope.launch {
            try {
                // 1. 无感截取屏幕像素（带多帧重试缓冲）
                val bitmap = captureScreenBitmap()
                if (bitmap == null) {
                    showToast("屏幕捕获中，请在主界面点击【重新授权启动】")
                    setBubbleLoading(false)
                    isTranslating = false
                    return@launch
                }

                val config = AppConfig.load(applicationContext)
                val bubbles = processTranslationPipeline(bitmap, config)

                if (bubbles.isNotEmpty()) {
                    lastBubbles = bubbles
                    overlayView?.setBubbles(bubbles)
                    vibrateShort()
                    val usedModel = config.getEffectiveGeminiModel()
                    showToast("✨ 汉化完成 (共 ${bubbles.size} 处气泡 | 模型: $usedModel)")
                } else {
                    showToast("未检测到有效对白文字 (可调整OCR设置重试)")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Translation error", e)
                showToast("翻译异常: ${e.message}")
            } finally {
                setBubbleLoading(false)
                isTranslating = false
            }
        }
    }

    private suspend fun processTranslationPipeline(bitmap: Bitmap, config: AppConfig): List<MangaBubble> = withContext(Dispatchers.IO) {
        val targetModel = config.getEffectiveGeminiModel()

        // 步骤 1：纯第三方免费 OCR 服务提取气泡与原文
        val ocrBoxes = ocrEngine.recognizeBoxes(
            bitmap = bitmap,
            keyList = config.ocrApiKeyList,
            sourceLang = config.sourceLang,
            customEndpoint = config.ocrCustomUrl
        )

        // 步骤 2：对白汉化流转
        if (ocrBoxes.isNotEmpty()) {
            if (config.geminiKeys.isNotBlank()) {
                try {
                    val translated = geminiEngine.translateBubbleTexts(
                        bubbles = ocrBoxes,
                        rawKeys = config.geminiKeys,
                        model = targetModel,
                        targetLang = config.targetLang,
                        sourceLang = config.sourceLang
                    )
                    if (translated.isNotEmpty()) return@withContext translated
                } catch (_: Exception) {}
            }

            if (config.deepseekKey.isNotBlank()) {
                try {
                    val dsTranslated = fallbackEngine.translateWithDeepSeek(ocrBoxes, config.deepseekKey, config.targetLang)
                    if (dsTranslated.isNotEmpty()) return@withContext dsTranslated
                } catch (_: Exception) {}
            }

            // 保底：谷歌/微软免费机器翻译
            return@withContext fallbackEngine.translateWithGoogleFree(ocrBoxes, config.targetLang)
        }

        // 兜底模式：如果第三方 OCR 未能检测到文字，尝试使用 Gemini 视觉多模态直连全页扫描
        if (config.geminiKeys.isNotBlank()) {
            try {
                return@withContext geminiEngine.translateScreenImage(
                    bitmap = bitmap,
                    rawKeys = config.geminiKeys,
                    model = targetModel,
                    targetLang = config.targetLang
                )
            } catch (_: Exception) {}
        }

        return@withContext emptyList()
    }

    /**
     * 核心修复：Android 14/15/16 + 高通骁龙平台多帧重试截屏
     */
    private suspend fun captureScreenBitmap(): Bitmap? = withContext(Dispatchers.Default) {
        val reader = imageReader ?: return@withContext null

        var image: android.media.Image? = null
        // 循环等待渲染帧（最多尝试 8 次，每次间隔 50ms）
        for (attempt in 0 until 8) {
            image = reader.acquireLatestImage() ?: reader.acquireNextImage()
            if (image != null) break
            delay(50)
        }

        if (image == null) {
            // 主动重置 virtual display 尝试唤醒
            withContext(Dispatchers.Main) {
                setupVirtualDisplay()
            }
            delay(80)
            image = reader.acquireLatestImage() ?: reader.acquireNextImage()
        }

        if (image == null) {
            Log.w(TAG, "ImageReader still returned null after retries")
            return@withContext null
        }

        try {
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

            return@withContext Bitmap.createBitmap(bitmap, 0, 0, screenWidth, screenHeight)
        } catch (e: Exception) {
            Log.e(TAG, "Buffer to Bitmap conversion failed", e)
            return@withContext null
        } finally {
            image.close()
        }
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
                "MangaVision 屏幕汉化常驻服务",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "保证悬浮球在各应用上层常驻运行"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(serviceChannel)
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
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        sendBroadcast(Intent(ACTION_SERVICE_STOPPED).setPackage(packageName))
        try {
            if (floatView != null) windowManager.removeView(floatView)
            if (overlayView != null) windowManager.removeView(overlayView)
            virtualDisplay?.release()
            imageReader?.close()
            mediaProjection?.stop()
        } catch (e: Exception) {
            Log.e(TAG, "onDestroy error", e)
        }
    }
}
