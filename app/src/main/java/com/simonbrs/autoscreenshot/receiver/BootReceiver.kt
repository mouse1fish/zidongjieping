package com.simonbrs.autoscreenshot.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.simonbrs.autoscreenshot.util.SettingsManager

/**
 * 【胶水代码】开机自启广播接收器
 * 职责：设备启动后，检查服务是否之前在运行，如果是则自动启动
 * 修改点：服务状态判断 — 通过SettingsManager胶水层读取
 */
class BootReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "BootReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            Log.d(TAG, "开机完成")

            /** 【胶水代码】通过SettingsManager读取服务运行状态 */
            val wasRunning = SettingsManager.isServiceRunning(context)

            if (wasRunning) {
                Log.d(TAG, "关机前服务在运行，启动MainActivity")

                val launchIntent = Intent(context, Class.forName("com.simonbrs.autoscreenshot.MainActivity"))
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                launchIntent.putExtra("AUTO_START_SERVICE", true)
                context.startActivity(launchIntent)
            } else {
                Log.d(TAG, "关机前服务未运行")
            }
        }
    }
}
