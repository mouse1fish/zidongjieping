package com.simonbrs.autoscreenshot.util

import android.content.Context
import android.content.SharedPreferences

/**
 * 【胶水代码】设置管理器 - 统一管理所有用户配置项
 * 职责：读取/保存截屏间隔、截屏张数等设置
 * 如需修改配置逻辑，只需修改此文件
 */
object SettingsManager {

    private const val PREFS_NAME = "AutoScreenshotPrefs"
    private const val KEY_SCREENSHOT_INTERVAL = "screenshot_interval_seconds"
    private const val KEY_SCREENSHOT_COUNT_LIMIT = "screenshot_count_limit"
    private const val KEY_SERVICE_RUNNING = "service_running"

    /** 默认截屏间隔：10秒 */
    const val DEFAULT_INTERVAL_SECONDS = 10L

    /** 默认截屏张数限制：0表示无限 */
    const val DEFAULT_COUNT_LIMIT = 0

    /** 胶水代码：获取SharedPreferences实例 */
    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /**
     * 获取截屏间隔（毫秒）
     * @param context 上下文，用于获取SharedPreferences — 来自MainActivity/ScreenshotService
     * @return 截屏间隔毫秒数
     */
    fun getIntervalMs(context: Context): Long {
        val seconds = getPrefs(context).getLong(KEY_SCREENSHOT_INTERVAL, DEFAULT_INTERVAL_SECONDS)
        return seconds * 1000L
    }

    /**
     * 获取截屏间隔（秒）
     * @param context 上下文 — 来自MainActivity
     * @return 截屏间隔秒数
     */
    fun getIntervalSeconds(context: Context): Long {
        return getPrefs(context).getLong(KEY_SCREENSHOT_INTERVAL, DEFAULT_INTERVAL_SECONDS)
    }

    /**
     * 保存截屏间隔
     * @param context 上下文 — 来自MainActivity
     * @param seconds 间隔秒数
     */
    fun setIntervalSeconds(context: Context, seconds: Long) {
        getPrefs(context).edit().putLong(KEY_SCREENSHOT_INTERVAL, seconds).apply()
    }

    /**
     * 获取截屏张数限制
     * @param context 上下文 — 来自MainActivity/ScreenshotService
     * @return 张数限制，0表示无限
     */
    fun getCountLimit(context: Context): Int {
        return getPrefs(context).getInt(KEY_SCREENSHOT_COUNT_LIMIT, DEFAULT_COUNT_LIMIT)
    }

    /**
     * 保存截屏张数限制
     * @param context 上下文 — 来自MainActivity
     * @param limit 张数限制，0表示无限
     */
    fun setCountLimit(context: Context, limit: Int) {
        getPrefs(context).edit().putInt(KEY_SCREENSHOT_COUNT_LIMIT, limit).apply()
    }

    /**
     * 获取服务运行状态
     * @param context 上下文 — 来自BootReceiver/MainActivity
     * @return 服务是否正在运行
     */
    fun isServiceRunning(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_SERVICE_RUNNING, false)
    }

    /**
     * 保存服务运行状态
     * @param context 上下文 — 来自MainActivity
     * @param running 是否运行
     */
    fun setServiceRunning(context: Context, running: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_SERVICE_RUNNING, running).apply()
    }
}
