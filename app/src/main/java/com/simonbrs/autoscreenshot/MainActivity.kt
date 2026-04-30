package com.simonbrs.autoscreenshot

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.simonbrs.autoscreenshot.service.ScreenshotService
import com.simonbrs.autoscreenshot.ui.theme.AutoScreenshotTheme
import com.simonbrs.autoscreenshot.util.SettingsManager

/**
 * 【胶水代码】主界面Activity
 * 职责：权限管理、UI展示、设置配置、服务控制
 * 修改点：UI布局、设置项 — 通过SettingsManager胶水层读写配置
 */
class MainActivity : ComponentActivity() {
    companion object {
        private const val STORAGE_PERMISSION_CODE = 100
        private const val OVERLAY_PERMISSION_CODE = 101
        private const val AUTO_START_SERVICE = "AUTO_START_SERVICE"
    }

    private lateinit var mediaProjectionManager: MediaProjectionManager
    private lateinit var permissionLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var mediaProjectionLauncher: ActivityResultLauncher<Intent>

    /** 【胶水代码】服务运行状态，从SettingsManager读取 */
    private var isServiceRunning = mutableStateOf(false)

    /** 【胶水代码】截屏计数，从Service广播更新 */
    private var screenshotCount = mutableStateOf(0)

    /** 【胶水代码】是否达到张数限制 */
    private var reachedLimit = mutableStateOf(false)

    private var shouldAutoStart = false

    /** 【胶水代码】广播接收器：监听Service截屏计数更新 */
    private val screenshotCountReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ScreenshotService.ACTION_SCREENSHOT_TAKEN) {
                screenshotCount.value = intent.getIntExtra(ScreenshotService.EXTRA_SCREENSHOT_COUNT, 0)
                val limitReached = intent.getBooleanExtra(ScreenshotService.EXTRA_REACHED_LIMIT, false)
                if (limitReached) {
                    reachedLimit.value = true
                    isServiceRunning.value = false
                    Toast.makeText(this@MainActivity, "已达到截屏张数限制，服务已停止", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        /** 【胶水代码】从SettingsManager读取服务运行状态 */
        isServiceRunning.value = SettingsManager.isServiceRunning(this)
        shouldAutoStart = intent?.getBooleanExtra(AUTO_START_SERVICE, false) ?: false

        mediaProjectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        permissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { permissions ->
            val allGranted = permissions.entries.all { it.value }
            if (allGranted) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (!Environment.isExternalStorageManager()) {
                        requestManageExternalStoragePermission()
                    } else if (!Settings.canDrawOverlays(this)) {
                        requestOverlayPermission()
                    } else {
                        requestMediaProjection()
                    }
                } else {
                    if (!Settings.canDrawOverlays(this)) {
                        requestOverlayPermission()
                    } else {
                        requestMediaProjection()
                    }
                }
            } else {
                Toast.makeText(this, "需要权限才能截屏", Toast.LENGTH_SHORT).show()
            }
        }

        mediaProjectionLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                val serviceIntent = Intent(this, ScreenshotService::class.java)
                serviceIntent.putExtra(ScreenshotService.EXTRA_RESULT_DATA, result.data)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(serviceIntent)
                } else {
                    startService(serviceIntent)
                }

                isServiceRunning.value = true
                reachedLimit.value = false
                screenshotCount.value = 0
                /** 【胶水代码】通过SettingsManager保存服务状态 */
                SettingsManager.setServiceRunning(this, true)

                Toast.makeText(this, "截屏服务已启动 - 保存至 Pictures/AutoScreenshot/", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "权限被拒绝，无法截屏", Toast.LENGTH_SHORT).show()
            }
        }

        /** 【胶水代码】注册截屏计数广播接收器 */
        val filter = IntentFilter(ScreenshotService.ACTION_SCREENSHOT_TAKEN)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenshotCountReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenshotCountReceiver, filter)
        }

        setContent {
            AutoScreenshotTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    ScreenshotScreen(
                        isServiceRunning = isServiceRunning.value,
                        screenshotCount = screenshotCount.value,
                        reachedLimit = reachedLimit.value,
                        onStartService = { startScreenshotCapture() },
                        onStopService = { stopScreenshotService() },
                        onInstantScreenshot = { sendInstantScreenshotCommand() },
                        onIntervalChange = { sec -> SettingsManager.setIntervalSeconds(this, sec) },
                        onCountLimitChange = { limit -> SettingsManager.setCountLimit(this, limit) }
                    )
                }
            }
        }

        if (shouldAutoStart) {
            startScreenshotCapture()
        }
    }

    override fun onResume() {
        super.onResume()

        if (shouldAutoStart) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
                return
            }

            if (!Settings.canDrawOverlays(this)) {
                return
            }

            requestMediaProjection()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(screenshotCountReceiver)
        } catch (e: Exception) {
            // 忽略
        }
    }

    private fun startScreenshotCapture() {
        if (checkAndRequestPermissions()) {
            requestMediaProjection()
        }
    }

    private fun stopScreenshotService() {
        stopService(Intent(this, ScreenshotService::class.java))
        isServiceRunning.value = false
        reachedLimit.value = false
        /** 【胶水代码】通过SettingsManager更新服务状态 */
        SettingsManager.setServiceRunning(this, false)
        Toast.makeText(this, "截屏服务已停止", Toast.LENGTH_SHORT).show()
    }

    /** 【胶水代码】发送即时截屏广播给Service */
    private fun sendInstantScreenshotCommand() {
        val intent = Intent(ScreenshotService.ACTION_TAKE_INSTANT_SCREENSHOT)
        intent.setPackage(packageName)
        sendBroadcast(intent)
        Toast.makeText(this, "已发送即时截屏指令", Toast.LENGTH_SHORT).show()
    }

    private fun requestMediaProjection() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            requestManageExternalStoragePermission()
            return
        }

        if (!Settings.canDrawOverlays(this)) {
            requestOverlayPermission()
            return
        }

        val intent = mediaProjectionManager.createScreenCaptureIntent()
        mediaProjectionLauncher.launch(intent)
    }

    private fun requestOverlayPermission() {
        Toast.makeText(this, "请授予悬浮窗权限以保证服务稳定", Toast.LENGTH_SHORT).show()
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivityForResult(intent, OVERLAY_PERMISSION_CODE)
    }

    private fun checkAndRequestPermissions(): Boolean {
        val permissionsToRequest = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                    PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) !=
                    PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }

        if (permissionsToRequest.isNotEmpty()) {
            permissionLauncher.launch(permissionsToRequest.toTypedArray())
            return false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                requestManageExternalStoragePermission()
                return false
            }
        }

        if (!Settings.canDrawOverlays(this)) {
            requestOverlayPermission()
            return false
        }

        return true
    }

    private fun requestManageExternalStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                intent.data = Uri.parse("package:$packageName")
                startActivity(intent)
                Toast.makeText(this, "请授予存储权限", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                val intent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                startActivity(intent)
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == OVERLAY_PERMISSION_CODE) {
            if (Settings.canDrawOverlays(this)) {
                if (shouldAutoStart) {
                    requestMediaProjection()
                }
            } else {
                Toast.makeText(this, "悬浮窗权限被拒绝", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

/**
 * 【胶水代码】主界面Composable
 * 职责：展示设置面板、服务控制按钮、即时截屏按钮
 * 修改点：UI布局、设置项 — 所有配置通过SettingsManager胶水层
 */
@Composable
fun ScreenshotScreen(
    isServiceRunning: Boolean,
    screenshotCount: Int,
    reachedLimit: Boolean,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onInstantScreenshot: () -> Unit,
    onIntervalChange: (Long) -> Unit,
    onCountLimitChange: (Int) -> Unit
) {
    val context = LocalContext.current

    /** 【胶水代码】从SettingsManager读取当前配置 */
    var intervalSeconds by remember { mutableStateOf(SettingsManager.getIntervalSeconds(context)) }
    var countLimit by remember { mutableStateOf(SettingsManager.getCountLimit(context).toString()) }
    var isUnlimited by remember { mutableStateOf(SettingsManager.getCountLimit(context) == 0) }

    /** 【胶水代码】当配置变更时，通过胶水层回调保存 */
    LaunchedEffect(intervalSeconds) {
        onIntervalChange(intervalSeconds)
    }

    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "自动截屏",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "后台定时截屏 · 连续截屏 · 即时截屏",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(16.dp))

            /** 【胶水代码】服务状态卡片 */
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (isServiceRunning)
                        Color(0xFFE8F5E9)
                    else if (reachedLimit)
                        Color(0xFFFFF3E0)
                    else
                        Color(0xFFFFEBEE)
                )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = when {
                            isServiceRunning -> "服务运行中"
                            reachedLimit -> "已达到张数限制"
                            else -> "服务未运行"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (isServiceRunning) "已截屏 ${screenshotCount} 张" else "点击下方按钮启动",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            /** 【胶水代码】设置面板卡片 */
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp)
                ) {
                    Text(
                        text = "截屏设置",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    /** 【胶水代码】截屏间隔滑块 - 按秒精细拖动 */
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "截屏间隔",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "${intervalSeconds} 秒",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = intervalSeconds.toFloat(),
                        onValueChange = {
                            intervalSeconds = it.toLong()
                            onIntervalChange(intervalSeconds)
                        },
                        valueRange = 1f..300f,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isServiceRunning
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("1秒", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("300秒", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Divider()
                    Spacer(modifier = Modifier.height(12.dp))

                    /** 【胶水代码】张数限制设置 - 无限开关 + 输入框 */
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "无限截屏",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Switch(
                            checked = isUnlimited,
                            onCheckedChange = { checked ->
                                isUnlimited = checked
                                if (checked) {
                                    countLimit = "0"
                                    onCountLimitChange(0)
                                } else {
                                    val currentVal = countLimit.toIntOrNull() ?: 0
                                    if (currentVal <= 0) {
                                        countLimit = "10"
                                        onCountLimitChange(10)
                                    }
                                }
                            },
                            enabled = !isServiceRunning
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = if (isUnlimited) "∞ 无限" else countLimit,
                        onValueChange = { value ->
                            if (!isUnlimited) {
                                val filtered = value.filter { it.isDigit() }
                                countLimit = filtered
                                val limit = filtered.toIntOrNull() ?: 0
                                onCountLimitChange(limit)
                            }
                        },
                        label = { Text("截屏张数") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isServiceRunning && !isUnlimited,
                        singleLine = true,
                        supportingText = {
                            Text(
                                if (isUnlimited) "不限制截屏张数，持续运行"
                                else "达到设定张数后自动停止服务"
                            )
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            /** 【胶水代码】操作按钮区域 */
            if (isServiceRunning) {
                Button(
                    onClick = onStopService,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFE53935)
                    )
                ) {
                    Text("停止截屏服务", fontSize = 16.sp)
                }

                Spacer(modifier = Modifier.height(12.dp))

                /** 【胶水代码】即时截屏按钮 - 给当前软件截屏 */
                Button(
                    onClick = onInstantScreenshot,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF1565C0)
                    )
                ) {
                    Text("即时截屏（截取当前屏幕）", fontSize = 16.sp)
                }
            } else {
                Button(
                    onClick = onStartService,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF2E7D32)
                    )
                ) {
                    Text("启动截屏服务", fontSize = 16.sp)
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            /** 【胶水代码】说明文字 */
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )
            ) {
                Column(
                    modifier = Modifier.padding(12.dp)
                ) {
                    Text(
                        text = "使用说明",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "• 启动服务后自动在后台定时截屏\n" +
                                "• 截屏保存至 相册/Pictures/AutoScreenshot/ 目录\n" +
                                "• 可在系统相册中直接查看截图\n" +
                                "• 相同截图自动去重\n" +
                                "• 「即时截屏」可截取当前屏幕\n" +
                                "• 设置张数限制后，达到数量自动停止\n" +
                                "• 开机自动恢复上次运行状态",
                        style = MaterialTheme.typography.bodySmall,
                        lineHeight = 20.sp
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
fun ScreenshotScreenPreview() {
    AutoScreenshotTheme {
        ScreenshotScreen(
            isServiceRunning = false,
            screenshotCount = 0,
            reachedLimit = false,
            onStartService = {},
            onStopService = {},
            onInstantScreenshot = {},
            onIntervalChange = {},
            onCountLimitChange = {}
        )
    }
}
