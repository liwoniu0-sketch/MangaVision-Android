package com.mangavision.app.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import com.mangavision.app.engine.OpenAIVisionEngine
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
    private val openAIVisionEngine = OpenAIVisionEngine()
    private val ocrEngine = OcrSpaceEngine()
    private val fallbackEngine = FallbackTranslateEngine()

    private var isTranslating = false

    private val screenLockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                overlayView?.clear()
            }
        }
    }

    companion object {
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val CHANNEL_ID = "MangaVisionForegroundServiceChannel_v5"
        const val NOTIFICATION_ID = 5005

        const val ACTION_SERVICE_STARTED = "com.mangavision.app.ACTION_SERVICE_STARTED"
        const val ACTION_SERVICE_STOPPED = "com.mangavision.app.ACTION_SERVICE_STOPPED"

        var isRunning = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        Log.i(TAG, "FloatingService onCreate...")
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        updateScreenMetrics()
        createNotificationChannel()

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

        initOverlayView()
        initFloatingBubble()

        registerReceiver(screenLockReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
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

                mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        Log.w(TAG, "MediaProjection onStop")
                        mediaProjection = null
                    }
                }, Handler(Looper.getMainLooper()))

                setupVirtualDisplay()
            } catch (e: Exception) {
                Log.e(TAG, "MediaProjection failed", e)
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
            var touchDownTime = 0L
            var lastClickTime = 0L

            bubbleRoot?.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        touchDownTime = System.currentTimeMillis()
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
                        val pressDuration = System.currentTimeMillis() - touchDownTime

                        if (dx < 12 && dy < 12) {
                            if (pressDuration > 600) {
                                // 长按强制清屏
                                overlayView?.clear()
                                vibrateShort()
                                showToast("🧹 已清除屏幕汉化")
                            } else {
                                val now = System.currentTimeMillis()
                                if (now - lastClickTime < 350) {
                                    // 双击强制重译
                                    triggerScreenTranslation(forceRefresh = true)
                                } else {
                                    // 单击：有文字则隐藏，无文字则翻译
                                    if (overlayView?.hasBubbles() == true) {
                                        overlayView?.clear()
                                        vibrateShort()
                                        showToast("已隐藏汉化 (点悬浮球可翻译新画面)")
                                    } else {
                                        triggerScreenTranslation(forceRefresh = false)
                                    }
                                }
                                lastClickTime = now
                            }
                        } else {
                            // 吸附屏幕边缘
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
            showToast("悬浮球初始化失败: ${e.message}")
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

            overlayView = MangaOverlayView(this)
            windowManager.addView(overlayView, params)
        } catch (e: Exception) {
            Log.e(TAG, "initOverlayView error", e)
        }
    }

    private fun triggerScreenTranslation(forceRefresh: Boolean = false) {
        if (isTranslating) {
            showToast("正在汉化中，请稍候...")
            return
        }

        vibrateShort()
        setBubbleLoading(true)
        isTranslating = true

        // 0ms 清除旧图层防自截与重叠
        overlayView?.clear()

        serviceScope.launch {
            try {
                delay(40)
                val bitmap = captureScreenBitmap()
                if (bitmap == null) {
                    showToast("截屏中，请在主界面重新点击【启动服务】授权")
                    setBubbleLoading(false)
                    isTranslating = false
                    return@launch
                }

                val config = AppConfig.load(applicationContext)
                val bubbles = processTranslationPipeline(bitmap, config)

                if (bubbles.isNotEmpty()) {
                    // 应用用户自定义视觉外观 (文字大小/颜色/透明度)
                    overlayView?.setBubbles(bubbles, config)
                    vibrateShort()
                    val modeLabel = if (config.pipelineMode == "vision_direct") "视觉直连" else "OCR 翻译"
                    val apiLabel = if (config.apiProvider == "custom_openai") config.customOpenaiModel else "Gemini"
                    showToast("✨ 汉化完成 (共 ${bubbles.size} 处气泡 | $modeLabel·$apiLabel)")
                } else {
                    showToast("未检测到有效对白文字")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Translation error", e)
                showToast("翻译出错: ${e.message}")
            } finally {
                setBubbleLoading(false)
                isTranslating = false
            }
        }
    }

    /**
     * 增强型流水线：支持「视觉直连」与「OCR 翻译」双模式，带漏译自动二次补漏机制
     */
    private suspend fun processTranslationPipeline(bitmap: Bitmap, config: AppConfig): List<MangaBubble> = withContext(Dispatchers.IO) {

        // ===== 模式一：整屏视觉直连（Gemini 官方 或 任意 OpenAI 兼容视觉模型）=====
        if (config.pipelineMode == "vision_direct") {
            val direct = tryVisionDirect(bitmap, config)
            if (direct.isNotEmpty()) return@withContext direct
            // 视觉直连失败 → 自动降级到 OCR 模式，不让用户白等
            Log.w(TAG, "视觉直连失败，自动降级为 OCR 翻译模式")
        }

        // ===== 模式二：先 OCR 再翻译 =====
        val ocrBoxes = ocrEngine.recognizeBoxes(
            bitmap = bitmap,
            keyList = config.ocrApiKeyList,
            sourceLang = config.sourceLang,
            customEndpoint = config.ocrCustomUrl
        )

        if (ocrBoxes.isNotEmpty()) {
            var translatedList: List<MangaBubble> = emptyList()

            // 按用户选择的 API 来源执行翻译
            if (config.apiProvider == "custom_openai" && config.customOpenaiKey.isNotBlank() && config.customOpenaiModel.isNotBlank()) {
                try {
                    translatedList = fallbackEngine.translateWithOpenAIStyle(
                        bubbles = ocrBoxes,
                        baseUrl = config.getEffectiveCustomOpenaiUrl(),
                        apiKey = config.customOpenaiKey,
                        model = config.customOpenaiModel,
                        targetLang = config.targetLang
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "自定义中转翻译失败: ${e.message}")
                }
            } else if (config.geminiKeys.isNotBlank()) {
                try {
                    translatedList = geminiEngine.translateBubbleTexts(
                        bubbles = ocrBoxes,
                        rawKeys = config.geminiKeys,
                        model = config.getEffectiveGeminiModel(),
                        targetLang = config.targetLang,
                        sourceLang = config.sourceLang
                    )
                } catch (_: Exception) {}
            }

            if (translatedList.isEmpty() && config.deepseekKey.isNotBlank()) {
                try {
                    translatedList = fallbackEngine.translateWithDeepSeek(ocrBoxes, config.deepseekKey, config.targetLang)
                } catch (_: Exception) {}
            }

            if (translatedList.isEmpty()) {
                translatedList = fallbackEngine.translateWithGoogleFree(ocrBoxes, config.targetLang)
            }

            // 关键补漏逻辑：扫描是否有单项遗漏未翻译，自动调用机器翻译逐一补全
            val missingItems = translatedList.filter { it.translation.isNullOrBlank() || it.translation == it.original }
            if (missingItems.isNotEmpty()) {
                try {
                    val patchedItems = fallbackEngine.translateWithGoogleFree(missingItems, config.targetLang)
                    val patchMap = patchedItems.associate { it.id to it.translation }
                    translatedList = translatedList.map { b ->
                        if (patchMap.containsKey(b.id) && !patchMap[b.id].isNullOrBlank()) {
                            b.copy(translation = patchMap[b.id]!!)
                        } else b
                    }
                } catch (_: Exception) {}
            }

            if (translatedList.isNotEmpty()) return@withContext translatedList
        }

        // OCR 也没拿到结果：最后再尝试一次视觉直连（覆盖纯视觉漫画无文字框的场景）
        return@withContext tryVisionDirect(bitmap, config)
    }

    /**
     * 按当前 API 来源执行一次整屏视觉直连；失败返回空列表，由调用方降级
     */
    private suspend fun tryVisionDirect(bitmap: Bitmap, config: AppConfig): List<MangaBubble> {
        if (config.apiProvider == "custom_openai") {
            if (config.customOpenaiKey.isBlank() || config.customOpenaiModel.isBlank()) return emptyList()
            try {
                return openAIVisionEngine.translateScreenImage(
                    bitmap = bitmap,
                    baseUrl = config.getEffectiveCustomOpenaiUrl(),
                    apiKey = config.customOpenaiKey,
                    model = config.customOpenaiModel,
                    targetLang = config.targetLang
                )
            } catch (e: Exception) {
                Log.w(TAG, "自定义视觉直连失败: ${e.message}")
                return emptyList()
            }
        }

        if (config.geminiKeys.isBlank()) return emptyList()
        try {
            return geminiEngine.translateScreenImage(
                bitmap = bitmap,
                rawKeys = config.geminiKeys,
                model = config.getEffectiveGeminiModel(),
                targetLang = config.targetLang
            )
        } catch (e: Exception) {
            Log.w(TAG, "Gemini 视觉直连失败: ${e.message}")
            return emptyList()
        }
    }

    private suspend fun captureScreenBitmap(): Bitmap? = withContext(Dispatchers.Default) {
        val reader = imageReader ?: return@withContext null

        var image: android.media.Image? = null
        for (attempt in 0 until 8) {
            image = reader.acquireLatestImage() ?: reader.acquireNextImage()
            if (image != null) break
            delay(50)
        }

        if (image == null) {
            withContext(Dispatchers.Main) {
                setupVirtualDisplay()
            }
            delay(80)
            image = reader.acquireLatestImage() ?: reader.acquireNextImage()
        }

        if (image == null) return@withContext null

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
            Log.e(TAG, "Bitmap conversion failed", e)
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
        try {
            unregisterReceiver(screenLockReceiver)
        } catch (_: Exception) {}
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
