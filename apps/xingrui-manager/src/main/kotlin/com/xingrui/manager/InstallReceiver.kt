package com.xingrui.manager

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast

/** Receives the explicit, package-scoped PackageInstaller callback. */
class InstallReceiver : BroadcastReceiver() {
    fun interface Listener { fun onInstallResult(ok: Boolean, text: String) }
    companion object { @JvmField @Volatile var listener: Listener? = null }

    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Apks.ACTION_RESULT || !intent.hasExtra(PackageInstaller.EXTRA_STATUS)) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            try {
                val confirm = if (Build.VERSION.SDK_INT >= 33)
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm == null) { publish(context, false, "安装失败：系统未提供确认界面"); return }
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                Apks.lastMessage = "等待系统确认"
            } catch (error: Exception) { publish(context, false, "无法打开安装确认界面：${error.message.orEmpty()}") }
            return
        }
        val success = status == PackageInstaller.STATUS_SUCCESS
        val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.takeIf { it.isNotBlank() } ?: "code $status"
        publish(context, success, if (success) "安装成功" else "安装失败：$detail")
    }

    private fun publish(context: Context, success: Boolean, message: String) {
        Apks.lastMessage = message
        try { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() } catch (_: Exception) { }
        try { listener?.onInstallResult(success, message) } catch (error: Exception) {
            android.util.Log.w("XingRuiInstall", "Install result listener failed", error)
        }
    }
}
