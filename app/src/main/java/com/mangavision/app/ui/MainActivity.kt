package com.mangavision.app.ui

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.mangavision.app.R
import com.mangavision.app.databinding.ActivityMainBinding
import com.mangavision.app.model.AppConfig
import com.mangavision.app.service.FloatingService

class MainActivity : AppCompatActivity() {

    private val TAG = "MangaVisionMain"
    private lateinit var binding: ActivityMainBinding
    private lateinit var appConfig: AppConfig

    private val serviceStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                FloatingService.ACTION_SERVICE_STARTED -> updateServiceButtonUI(true)
                FloatingService.ACTION_SERVICE_STOPPED -> updateServiceButtonUI(false)
            }
        }
    }

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (checkOverlayPermission()) {
            Toast.makeText(this, "悬浮窗权限已成功获取！", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "提示：红米手机请务必在权限管理中开启【显示悬浮窗】与【后台弹出界面】！", Toast.LENGTH_LONG).show()
        }
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            Log.i(TAG, "MediaProjection permission granted, starting FloatingService...")
            startFloatingService(result.resultCode, result.data!!)
        } else {
            Toast.makeText(this, "需要授予屏幕截取权限方可识别漫画画面！", Toast.LENGTH_SHORT).show()
            updateServiceButtonUI(false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        appConfig = AppConfig.load(this)
        initViews()
        checkNotificationPermission()

        val filter = IntentFilter().apply {
            addAction(FloatingService.ACTION_SERVICE_STARTED)
            addAction(FloatingService.ACTION_SERVICE_STOPPED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(serviceStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(serviceStateReceiver, filter)
        }
    }

    override fun onResume() {
        super.onResume()
        updateServiceButtonUI(FloatingService.isRunning)
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(serviceStateReceiver)
        } catch (_: Exception) {}
    }

    private fun initViews() {
        // ===== 新增：工作模式与 API 来源切换 =====
        val modeItems = arrayOf("视觉直连（整屏扫描，需视觉模型）", "OCR 翻译（先识别文字再翻译）")
        binding.spinnerPipelineMode.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, modeItems)
        binding.spinnerPipelineMode.setSelection(if (appConfig.pipelineMode == "vision_direct") 0 else 1)
        binding.spinnerPipelineMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                appConfig.pipelineMode = if (position == 0) "vision_direct" else "ocr_then_translate"
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val providerItems = arrayOf("Gemini 官方", "自定义 OpenAI 兼容中转")
        binding.spinnerApiProvider.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, providerItems)
        binding.spinnerApiProvider.setSelection(if (appConfig.apiProvider == "custom_openai") 1 else 0)
        binding.spinnerApiProvider.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                appConfig.apiProvider = if (position == 1) "custom_openai" else "gemini"
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        binding.etCustomOpenaiUrl.setText(appConfig.customOpenaiUrl)
        binding.etCustomOpenaiKey.setText(appConfig.customOpenaiKey)
        binding.etCustomOpenaiModel.setText(appConfig.customOpenaiModel)

        // ===== 原有：Gemini 模型选择 =====
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, appConfig.geminiModelList)
        binding.spinnerGeminiModel.adapter = adapter
        val selectedIdx = appConfig.geminiModelList.indexOf(appConfig.geminiModel)
        if (selectedIdx >= 0) {
            binding.spinnerGeminiModel.setSelection(selectedIdx)
        }

        binding.spinnerGeminiModel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                appConfig.geminiModel = appConfig.geminiModelList[position]
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        binding.etCustomModel.setText(appConfig.customGeminiModel)
        binding.etGeminiKeys.setText(appConfig.geminiKeys)
        binding.etCustomOcrUrl.setText(appConfig.ocrCustomUrl)
        binding.etDeepseekKey.setText(appConfig.deepseekKey)

        // 1. 字体大小调节 (50% 为 1.0x 标准基准值)
        binding.seekbarFontSize.progress = appConfig.fontSizeProgress.coerceIn(0, 100)
        updateFontSizeLabel(appConfig.fontSizeProgress)
        binding.seekbarFontSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                appConfig.fontSizeProgress = progress
                updateFontSizeLabel(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 2. 背景不透明度调节 (50% 为 85% 推荐纸质基准值)
        binding.seekbarBgOpacity.progress = appConfig.bgOpacityProgress.coerceIn(0, 100)
        updateBgOpacityLabel(appConfig.bgOpacityProgress)
        binding.seekbarBgOpacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                appConfig.bgOpacityProgress = progress
                updateBgOpacityLabel(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 3. 字体颜色快速选择
        binding.etTextColor.setText(appConfig.textColorHex)
        binding.btnColorBlack.setOnClickListener { binding.etTextColor.setText("#0F172A") }
        binding.btnColorWhite.setOnClickListener { binding.etTextColor.setText("#FFFFFF") }
        binding.btnColorYellow.setOnClickListener { binding.etTextColor.setText("#FACC15") }
        binding.btnColorRed.setOnClickListener { binding.etTextColor.setText("#EF4444") }

        binding.btnToggleService.setOnClickListener {
            if (FloatingService.isRunning) {
                stopFloatingService()
            } else {
                requestStartService()
            }
        }

        binding.btnSaveConfig.setOnClickListener {
            saveUserConfig()
            val modeLabel = if (appConfig.pipelineMode == "vision_direct") "视觉直连" else "OCR 翻译"
            val apiLabel = if (appConfig.apiProvider == "custom_openai") "自定义中转" else "Gemini 官方"
            Toast.makeText(this, "已保存：$modeLabel + $apiLabel", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateFontSizeLabel(progress: Int) {
        val scale = if (progress <= 50) {
            0.4f + (progress / 50f) * 0.6f
        } else {
            1.0f + ((progress - 50) / 50f) * 0.8f
        }
        val pct = (scale * 100).toInt()
        binding.tvFontSizeVal.text = if (progress == 50) "50% (标准 $pct%)" else "$progress% (缩放 $pct%)"
    }

    private fun updateBgOpacityLabel(progress: Int) {
        val op = if (progress <= 50) {
            ((progress / 50f) * 85f).toInt()
        } else {
            (85f + ((progress - 50) / 50f) * 15f).toInt()
        }
        binding.tvBgOpacityVal.text = if (progress == 50) "50% (标准 $op%)" else "$progress% (透明度 $op%)"
    }

    private fun saveUserConfig() {
        appConfig.customGeminiModel = binding.etCustomModel.text.toString().trim()
        appConfig.geminiKeys = binding.etGeminiKeys.text.toString().trim()
        appConfig.ocrCustomUrl = binding.etCustomOcrUrl.text.toString().trim()
        appConfig.deepseekKey = binding.etDeepseekKey.text.toString().trim()
        appConfig.customOpenaiUrl = binding.etCustomOpenaiUrl.text.toString().trim().ifBlank { "https://api.openai.com/v1" }
        appConfig.customOpenaiKey = binding.etCustomOpenaiKey.text.toString().trim()
        appConfig.customOpenaiModel = binding.etCustomOpenaiModel.text.toString().trim()
        appConfig.textColorHex = binding.etTextColor.text.toString().trim().ifBlank { "#0F172A" }
        AppConfig.save(this, appConfig)
    }

    private fun updateServiceButtonUI(isRunning: Boolean) {
        if (isRunning) {
            binding.btnToggleService.text = "🛑 停止悬浮汉化服务"
            binding.btnToggleService.setBackgroundColor(ContextCompat.getColor(this, R.color.accent))
        } else {
            binding.btnToggleService.text = "🚀 启动悬浮汉化服务"
            binding.btnToggleService.setBackgroundColor(ContextCompat.getColor(this, R.color.primary))
        }
    }

    private fun checkOverlayPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else {
            true
        }
    }

    private fun requestStartService() {
        saveUserConfig()

        if (!checkOverlayPermission()) {
            Toast.makeText(this, "请先授予 MangaVision 悬浮窗显示权限", Toast.LENGTH_LONG).show()
            openOverlayPermissionSetting()
            return
        }

        try {
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
        } catch (e: Exception) {
            Log.e(TAG, "createScreenCaptureIntent failed", e)
            Toast.makeText(this, "启动截屏授权失败: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun openOverlayPermissionSetting() {
        try {
            val miuiIntent = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                putExtra("extra_pkgname", packageName)
            }
            overlayPermissionLauncher.launch(miuiIntent)
            return
        } catch (_: Exception) {}

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermissionLauncher.launch(intent)
        } else {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            }
            overlayPermissionLauncher.launch(intent)
        }
    }

    private fun startFloatingService(resultCode: Int, data: Intent) {
        val serviceIntent = Intent(this, FloatingService::class.java).apply {
            putExtra(FloatingService.EXTRA_RESULT_CODE, resultCode)
            putExtra(FloatingService.EXTRA_RESULT_DATA, data)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            updateServiceButtonUI(true)
            Toast.makeText(this, "🎉 悬浮汉化球已就绪！", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Log.e(TAG, "startFloatingService failed", e)
            Toast.makeText(this, "服务启动失败: ${e.message}", Toast.LENGTH_LONG).show()
            updateServiceButtonUI(false)
        }
    }

    private fun stopFloatingService() {
        val serviceIntent = Intent(this, FloatingService::class.java)
        stopService(serviceIntent)
        updateServiceButtonUI(false)
        Toast.makeText(this, "悬浮服务已停止", Toast.LENGTH_SHORT).show()
    }

    private fun checkNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
    }
}
