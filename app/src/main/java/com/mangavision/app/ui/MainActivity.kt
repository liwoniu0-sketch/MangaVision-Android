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

        binding.btnToggleService.setOnClickListener {
            if (FloatingService.isRunning) {
                stopFloatingService()
            } else {
                requestStartService()
            }
        }

        binding.btnSaveConfig.setOnClickListener {
            saveUserConfig()
            val effectiveModel = appConfig.getEffectiveGeminiModel()
            Toast.makeText(this, "配置已保存！当前生效翻译模型: $effectiveModel", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveUserConfig() {
        appConfig.customGeminiModel = binding.etCustomModel.text.toString().trim()
        appConfig.geminiKeys = binding.etGeminiKeys.text.toString().trim()
        appConfig.ocrCustomUrl = binding.etCustomOcrUrl.text.toString().trim()
        appConfig.deepseekKey = binding.etDeepseekKey.text.toString().trim()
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

        // 申请录屏与屏幕捕获授权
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
            Toast.makeText(this, "🎉 悬浮汉化球已就绪！\n（请确认红米手机已开启【后台弹出界面】）", Toast.LENGTH_LONG).show()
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
