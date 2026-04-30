package com.simonbrs.autoscreenshot.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.simonbrs.autoscreenshot.R
import com.simonbrs.autoscreenshot.util.SettingsManager
import android.media.MediaScannerConnection
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 【胶水代码】截屏服务 - 核心后台服务
 * 职责：定时截屏、即时截屏、张数限制、通知更新
 * 修改点：截屏逻辑、间隔配置、张数限制 — 通过SettingsManager胶水层读取配置
 */
class ScreenshotService : Service() {
    companion object {
        private const val TAG = "ScreenshotService"
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "ScreenshotServiceChannel"

        const val EXTRA_RESULT_DATA = "extra_result_data"

        /** 【胶水代码】广播Action：即时截屏请求 */
        const val ACTION_TAKE_INSTANT_SCREENSHOT = "com.simonbrs.autoscreenshot.TAKE_INSTANT_SCREENSHOT"

        /** 【胶水代码】广播Action：停止服务 */
        const val ACTION_STOP_SERVICE = "com.simonbrs.autoscreenshot.STOP_SERVICE"

        /** 【胶水代码】广播Action：截屏完成通知 */
        const val ACTION_SCREENSHOT_TAKEN = "com.simonbrs.autoscreenshot.SCREENSHOT_TAKEN"
        const val EXTRA_SCREENSHOT_COUNT = "extra_screenshot_count"
        const val EXTRA_REACHED_LIMIT = "extra_reached_limit"

        private val isRunning = AtomicBoolean(false)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var scheduler: ScheduledExecutorService

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var screenDensity = 0
    private var screenWidth = 0
    private var screenHeight = 0
    private var isServiceRunning = false
    private var previousScreenshotPath: String? = null
    private var screenshotCount = AtomicInteger(0)
    private var notificationManager: NotificationManager? = null
    private var isCapturingImage = AtomicBoolean(false)
    private var wakeLock: PowerManager.WakeLock? = null

    /** 【胶水代码】截屏间隔（毫秒），从SettingsManager读取 */
    private var screenshotIntervalMs: Long = SettingsManager.DEFAULT_INTERVAL_SECONDS * 1000L

    /** 【胶水代码】截屏张数限制，0=无限，从SettingsManager读取 */
    private var screenshotCountLimit: Int = SettingsManager.DEFAULT_COUNT_LIMIT

    private var imageListener: ImageReader.OnImageAvailableListener? = null

    /** 【胶水代码】广播接收器：接收即时截屏和停止服务指令 */
    private val commandReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_TAKE_INSTANT_SCREENSHOT -> {
                    Log.d(TAG, "收到即时截屏广播")
                    takeScreenshot()
                }
                ACTION_STOP_SERVICE -> {
                    Log.d(TAG, "收到停止服务广播")
                    stopSelf()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "AutoScreenshot::ScreenshotServiceWakeLock"
        )
        wakeLock?.setReferenceCounted(false)

        /** 【胶水代码】注册广播接收器，监听即时截屏和停止指令 */
        val filter = IntentFilter().apply {
            addAction(ACTION_TAKE_INSTANT_SCREENSHOT)
            addAction(ACTION_STOP_SERVICE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(commandReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(commandReceiver, filter)
        }

        /** 【胶水代码】从SettingsManager读取用户配置 */
        screenshotIntervalMs = SettingsManager.getIntervalMs(this)
        screenshotCountLimit = SettingsManager.getCountLimit(this)
        Log.d(TAG, "配置加载：间隔=${screenshotIntervalMs}ms, 张数限制=${if (screenshotCountLimit == 0) "无限" else screenshotCountLimit}")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (isRunning.getAndSet(true)) {
            Log.d(TAG, "服务已在运行，跳过重复启动")
            return START_STICKY
        }

        try {
            if (intent != null && intent.hasExtra(EXTRA_RESULT_DATA)) {
                val notification = createNotification()

                try {
                    startForeground(NOTIFICATION_ID, notification)

                    val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(EXTRA_RESULT_DATA)
                    }

                    if (resultData != null) {
                        try {
                            wakeLock?.acquire(10 * 60 * 1000L)
                        } catch (e: Exception) {
                            Log.e(TAG, "获取WakeLock失败，继续运行", e)
                        }

                        if (!setupMediaProjection(resultData)) {
                            Log.e(TAG, "MediaProjection设置失败")
                            stopSelf()
                            return START_NOT_STICKY
                        }

                        isServiceRunning = true
                        screenshotCount.set(0)

                        /** 【胶水代码】使用从SettingsManager读取的间隔，而非硬编码 */
                        scheduler = Executors.newSingleThreadScheduledExecutor()

                        mainHandler.post {
                            Log.d(TAG, "立即执行首次截屏")
                            takeScreenshot()

                            /** 【胶水代码】使用可配置间隔调度后续截屏 */
                            scheduler.scheduleAtFixedRate({
                                if (isServiceRunning) {
                                    /** 【胶水代码】检查张数限制 */
                                    if (screenshotCountLimit > 0 && screenshotCount.get() >= screenshotCountLimit) {
                                        Log.d(TAG, "已达到截屏张数限制: $screenshotCountLimit，停止调度")
                                        notifyLimitReached()
                                        stopSelf()
                                        return@scheduleAtFixedRate
                                    }
                                    takeScreenshot()
                                }
                            }, screenshotIntervalMs, screenshotIntervalMs, TimeUnit.MILLISECONDS)

                            Log.d(TAG, "截屏调度器启动，间隔: ${screenshotIntervalMs}ms, 张数限制: ${if (screenshotCountLimit == 0) "无限" else "$screenshotCountLimit"}")
                        }
                    } else {
                        Log.e(TAG, "无MediaProjection数据")
                        stopSelf()
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "前台服务启动失败", e)
                    isRunning.set(false)
                    stopSelf()
                }
            } else {
                Log.d(TAG, "服务启动缺少权限数据，停止")
                isRunning.set(false)
                stopSelf()
                return START_NOT_STICKY
            }
        } catch (e: Exception) {
            Log.e(TAG, "onStartCommand异常", e)
            isRunning.set(false)
            stopSelf()
        }

        return START_STICKY
    }

    override fun onDestroy() {
        Log.d(TAG, "onDestroy，关闭服务")
        isServiceRunning = false

        try {
            if (::scheduler.isInitialized) {
                scheduler.shutdownNow()
            }
        } catch (e: Exception) {
            Log.e(TAG, "调度器关闭失败", e)
        }

        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (e: Exception) {
            Log.e(TAG, "WakeLock释放失败", e)
        }

        /** 【胶水代码】注销广播接收器 */
        try {
            unregisterReceiver(commandReceiver)
        } catch (e: Exception) {
            Log.e(TAG, "注销广播接收器失败", e)
        }

        tearDownMediaProjection()

        /** 【胶水代码】通过SettingsManager更新服务状态 */
        SettingsManager.setServiceRunning(this, false)
        isRunning.set(false)

        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val serviceChannel = NotificationChannel(
                CHANNEL_ID,
                "截屏服务",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "后台定时截屏服务运行中"
                setShowBadge(false)
            }

            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(serviceChannel)
        }
    }

    private fun createNotification(): Notification {
        /** 【胶水代码】通知文案汉化 + 显示配置信息 */
        val countInfo = if (screenshotCountLimit > 0) {
            " (${screenshotCount.get()}/${screenshotCountLimit})"
        } else {
            " (共${screenshotCount.get()}张)"
        }
        val intervalSec = screenshotIntervalMs / 1000

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("自动截屏运行中")
            .setContentText("每${intervalSec}秒截屏$countInfo")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .build()
    }

    private fun updateNotification() {
        notificationManager?.notify(NOTIFICATION_ID, createNotification())
    }

    /** 【胶水代码】通知UI层已达到张数限制 */
    private fun notifyLimitReached() {
        val intent = Intent(ACTION_SCREENSHOT_TAKEN)
        intent.putExtra(EXTRA_SCREENSHOT_COUNT, screenshotCount.get())
        intent.putExtra(EXTRA_REACHED_LIMIT, true)
        intent.setPackage(packageName)
        sendBroadcast(intent)
    }

    /** 【胶水代码】通知UI层截屏计数更新 */
    private fun notifyScreenshotCount() {
        val intent = Intent(ACTION_SCREENSHOT_TAKEN)
        intent.putExtra(EXTRA_SCREENSHOT_COUNT, screenshotCount.get())
        intent.putExtra(EXTRA_REACHED_LIMIT, false)
        intent.setPackage(packageName)
        sendBroadcast(intent)
    }

    private fun setupMediaProjection(resultData: Intent): Boolean {
        try {
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = projectionManager.getMediaProjection(Activity.RESULT_OK, resultData)

            if (mediaProjection == null) {
                Log.e(TAG, "获取MediaProjection失败")
                return false
            }

            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.d(TAG, "MediaProjection已停止")
                    stopSelf()
                }
            }, mainHandler)

            val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = windowManager.currentWindowMetrics.bounds
                screenWidth = bounds.width()
                screenHeight = bounds.height()
            } else {
                val displayMetrics = DisplayMetrics()
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.getMetrics(displayMetrics)
                screenWidth = displayMetrics.widthPixels
                screenHeight = displayMetrics.heightPixels
            }
            screenDensity = resources.displayMetrics.densityDpi

            imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)

            imageListener = ImageReader.OnImageAvailableListener { reader ->
                if (!isCapturingImage.get()) {
                    Log.d(TAG, "图片可用但未请求截屏，忽略")
                    try {
                        val image = reader.acquireLatestImage()
                        image?.close()
                    } catch (e: Exception) {
                        // 忽略
                    }
                }
            }

            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "ScreenCapture",
                screenWidth,
                screenHeight,
                screenDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface,
                null,
                mainHandler
            )

            if (virtualDisplay == null) {
                Log.e(TAG, "创建VirtualDisplay失败")
                return false
            }

            Log.d(TAG, "MediaProjection设置成功，分辨率: ${screenWidth}x${screenHeight}")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "MediaProjection设置异常", e)
            return false
        }
    }

    private fun tearDownMediaProjection() {
        try {
            virtualDisplay?.release()
            imageReader?.close()
            mediaProjection?.stop()

            virtualDisplay = null
            imageReader = null
            mediaProjection = null
            imageListener = null
        } catch (e: Exception) {
            Log.e(TAG, "MediaProjection清理异常", e)
        }
    }

    private fun takeScreenshot() {
        if (isCapturingImage.getAndSet(true)) {
            Log.d(TAG, "正在截屏中，跳过本次请求")
            return
        }

        if (imageReader == null || virtualDisplay == null) {
            Log.e(TAG, "截屏资源为空，无法截屏")
            isCapturingImage.set(false)
            return
        }

        Log.d(TAG, "执行截屏: ${System.currentTimeMillis()}")

        try {
            try {
                if (wakeLock?.isHeld == true) {
                    wakeLock?.release()
                }
                wakeLock?.acquire(10 * 60 * 1000L)
            } catch (e: Exception) {
                Log.e(TAG, "刷新WakeLock失败", e)
            }

            var image: Image? = null

            try {
                image = imageReader?.acquireLatestImage()

                if (image == null) {
                    Log.e(TAG, "获取图像失败")
                    isCapturingImage.set(false)
                    return
                }

                val bitmap = imageToBitmap(image)
                val bitmapCopy = bitmap.copy(Bitmap.Config.ARGB_8888, false)

                image.close()
                image = null
                bitmap.recycle()

                executor.execute {
                    try {
                        saveBitmapToFile(bitmapCopy)
                    } finally {
                        bitmapCopy.recycle()
                        mainHandler.post {
                            isCapturingImage.set(false)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "截屏处理异常", e)
                image?.close()
                isCapturingImage.set(false)
            }
        } catch (e: Exception) {
            Log.e(TAG, "截屏异常", e)
            isCapturingImage.set(false)
        }
    }

    private fun imageToBitmap(image: Image): Bitmap {
        val planes = image.planes
        val buffer = planes[0].buffer
        val pixelStride = planes[0].pixelStride
        val rowStride = planes[0].rowStride
        val rowPadding = rowStride - pixelStride * screenWidth

        val bitmap = Bitmap.createBitmap(
            screenWidth + rowPadding / pixelStride,
            screenHeight,
            Bitmap.Config.ARGB_8888
        )
        bitmap.copyPixelsFromBuffer(buffer)
        return bitmap
    }

    private fun saveBitmapToFile(bitmap: Bitmap) {
        try {
            val calendar = Calendar.getInstance()
            val year = calendar.get(Calendar.YEAR).toString()
            val month = String.format(Locale.US, "%02d", calendar.get(Calendar.MONTH) + 1)
            val day = String.format(Locale.US, "%02d", calendar.get(Calendar.DAY_OF_MONTH))
            val hour = String.format(Locale.US, "%02d", calendar.get(Calendar.HOUR_OF_DAY))
            val minute = String.format(Locale.US, "%02d", calendar.get(Calendar.MINUTE))
            val second = String.format(Locale.US, "%02d", calendar.get(Calendar.SECOND))

            val dirPath = "${Environment.getExternalStorageDirectory().absolutePath}/Pictures/AutoScreenshot/$year-$month-$day"
            val filename = "Screenshot_${hour}${minute}${second}.png"
            val fullPath = "$dirPath/$filename"

            Log.d(TAG, "保存路径: $fullPath")

            val dirFile = File(dirPath)
            if (!dirFile.exists()) {
                val dirsCreated = dirFile.mkdirs()
                Log.d(TAG, "创建目录: $dirsCreated 路径: $dirPath")
            }

            val file = File(fullPath)
            var isNewScreenshot = true

            try {
                FileOutputStream(file).use { out ->
                    val success = bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    if (success) {
                        Log.d(TAG, "截屏已保存: $fullPath")

                        if (previousScreenshotPath != null) {
                            val previousFile = File(previousScreenshotPath!!)
                            if (previousFile.exists() && areFilesIdentical(previousFile, file)) {
                                file.delete()
                                Log.d(TAG, "删除重复截屏: $fullPath")
                                isNewScreenshot = false
                            }
                        }

                        if (isNewScreenshot) {
                            previousScreenshotPath = fullPath
                            screenshotCount.incrementAndGet()
                            mainHandler.post {
                                updateNotification()
                                notifyScreenshotCount()
                            }
                            MediaScannerConnection.scanFile(
                                this@ScreenshotService, arrayOf(fullPath), arrayOf("image/png"), null
                            )
                            Log.d(TAG, "已通知相册扫描: $fullPath")
                        }
                    } else {
                        Log.e(TAG, "Bitmap压缩失败")
                    }
                }
            } catch (e: IOException) {
                Log.e(TAG, "截屏保存失败: ${e.message}", e)
            }
        } catch (e: Exception) {
            Log.e(TAG, "saveBitmapToFile异常", e)
        }
    }

    private fun areFilesIdentical(file1: File, file2: File): Boolean {
        if (!file1.exists() || !file2.exists() || file1.length() != file2.length()) {
            return false
        }

        try {
            file1.inputStream().use { is1 ->
                file2.inputStream().use { is2 ->
                    val buf1 = ByteArray(8192)
                    val buf2 = ByteArray(8192)
                    var read1: Int
                    var read2: Int

                    do {
                        read1 = is1.read(buf1)
                        read2 = is2.read(buf2)

                        if (read1 != read2) {
                            return false
                        }

                        if (read1 > 0 && !buf1.contentEquals(buf2)) {
                            return false
                        }
                    } while (read1 > 0)

                    return true
                }
            }
        } catch (e: IOException) {
            Log.e(TAG, "文件比较异常", e)
            return false
        }
    }
}
