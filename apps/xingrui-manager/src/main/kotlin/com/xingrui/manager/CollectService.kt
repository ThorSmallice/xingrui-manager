package com.xingrui.manager

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Finite foreground export task; never starts unless the user supplied a collection marker. */
class CollectService : Service() {
    private val collecting = AtomicBoolean(false)
    @Volatile private var worker: Thread? = null
    @Volatile private var destroyed = false

    companion object {
        const val CHANNEL_ID = "xingrui_collect"
        const val NOTIFY_ID = 7301

        @JvmStatic fun findTrigger(context: Context): String? {
            for (volume in Storage.volumes(context)) {
                if (!volume.readable) continue
                for (name in listOf("collect.flag", "xingrui-auto-collect.flag")) {
                    try {
                        val marker = FileOps.requireReadable(File(volume.root, name), false)
                        if (marker.isFile && marker.canRead()) return marker.path
                    } catch (_: Exception) { }
                }
            }
            return null
        }

        @JvmStatic fun startIfTriggered(context: Context) {
            if (findTrigger(context) == null) return
            try { context.startForegroundService(Intent(context, CollectService::class.java)) }
            catch (error: Exception) { android.util.Log.w("XingRuiCollect", "Cannot start foreground collection", error) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!collecting.compareAndSet(false, true)) return START_NOT_STICKY
        try { startForegroundCollection() }
        catch (error: Exception) {
            collecting.set(false)
            android.util.Log.w("XingRuiCollect", "Cannot show collection notification", error)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        worker = Thread({
            var wake: PowerManager.WakeLock? = null
            try {
                if (destroyed || findTrigger(this) == null) return@Thread
                var wakeWarning = ""
                try {
                    val power = getSystemService(Context.POWER_SERVICE) as? PowerManager
                    wake = power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "xingrui:collect")
                    wake?.acquire(10 * 60 * 1000L)
                } catch (error: Exception) {
                    wakeWarning = "唤醒锁不可用：${error.message ?: error.javaClass.simpleName}；采集继续，休眠可能中断任务。"
                    android.util.Log.w("XingRuiCollect", wakeWarning, error)
                }
                val result = Collector.collectSync(this, Collector.pickTarget(this), Collector.PROFILE_FULL, null)
                getSharedPreferences("collector", Context.MODE_PRIVATE).edit()
                    .putBoolean("last_ok", result.ok).putString("last_message", result.message)
                    .putString("last_wake_warning", wakeWarning)
                    .putString("last_dir", result.dir?.path).putString("last_zip", result.zip?.path)
                    .putLong("last_time", System.currentTimeMillis()).apply()
            } catch (error: Exception) {
                android.util.Log.w("XingRuiCollect", "Collection stopped", error)
            } finally {
                try { if (wake?.isHeld == true) wake.release() } catch (_: Exception) { }
                collecting.set(false)
                worker = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }, "xingrui-auto-collect").apply { isDaemon = true; start() }
        return START_NOT_STICKY
    }

    private fun startForegroundCollection() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
        manager?.createNotificationChannel(NotificationChannel(CHANNEL_ID, "车机信息采集", NotificationManager.IMPORTANCE_LOW)
            .apply { setShowBadge(false) })
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("星瑞管家").setContentText("正在导出只读车机诊断…")
            .setSmallIcon(R.drawable.ic_download).setOngoing(true).build()
        startForeground(NOTIFY_ID, notification)
    }

    override fun onDestroy() {
        destroyed = true
        worker?.interrupt()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
