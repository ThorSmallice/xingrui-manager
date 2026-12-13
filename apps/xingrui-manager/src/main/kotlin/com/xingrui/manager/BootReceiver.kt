package com.xingrui.manager

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Boot collection is opt-in via an existing, readable marker on user storage. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action !in setOf(Intent.ACTION_BOOT_COMPLETED, "android.intent.action.QUICKBOOT_POWERON")) return
        val pending = goAsync()
        val app = context.applicationContext ?: context
        Thread({
            try { CollectService.startIfTriggered(app) }
            finally { pending.finish() }
        }, "xingrui-boot-trigger").apply { isDaemon = true; start() }
    }
}
