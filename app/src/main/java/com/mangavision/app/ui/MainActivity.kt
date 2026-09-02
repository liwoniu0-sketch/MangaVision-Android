package com.mangavision.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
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

    private lateinit var binding: ActivityMainBinding
    private lateinit var appConfig: AppConfig

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (checkOverlayPermission()) {
            Toast.makeText(this, "悬浮窗权限已获取！", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "需要悬浮窗权限方可展示汉化气泡与悬浮球", Toast.LENGTH_LONG).show()
        }
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            startFloatingService(result.resultCode, result.data!!)
        } else {
            Toast.makeText(this, "需要屏幕捕获权限以获取漫画画面", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        appConfig = AppConfig.load(this)
        initViews()
        checkNotificationPermission()
    }

    override fun onResume() {
        super.onResume()
        updateServiceButtonState()
    }

    private fun initViews() {
        // 填充模型下拉列表（默认选中 gemini-3.5-flash-lite）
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
            Toast.makeText(this, "配置已保存！生效模型: $effectiveModel", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveUserConfig() {
        appConfig.customGeminiModel = binding.etCustomModel.text.toString().trim()
        appConfig.geminiKeys = binding.etGeminiKeys.text.toString().trim()
        appConfig.ocrCustomUrl = binding.etCustomOcrUrl.text.toString().trim()
        appConfig.deepseekKey = binding.etDeepseekKey.text.toString().trim()
        AppConfig.save(this, appConfig)
    }

    private fun updateServiceButtonState() {
        if (FloatingService.isRunning) {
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                overlayPermissionLauncher.launch(intent)
            }
            return
        }

        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun startFloatingService(resultCode: Int, data: Intent) {
        val serviceIntent = Intent(this, FloatingService::class.java).apply {
            putExtra(FloatingService.EXTRA_RESULT_CODE, resultCode)
            putExtra(FloatingService.EXTRA_RESULT_DATA, data)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        Toast.makeText(this, "悬浮球已就绪，点击即可汉化当前屏幕！", Toast.LENGTH_LONG).show()
        updateServiceButtonState()
    }

    private fun stopFloatingService() {
        val serviceIntent = Intent(this, FloatingService::class.java)
        stopService(serviceIntent)
        Toast.makeText(this, "悬浮服务已停止", Toast.LENGTH_SHORT).show()
        updateServiceButtonState()
    }

    private fun checkNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
    }
}
