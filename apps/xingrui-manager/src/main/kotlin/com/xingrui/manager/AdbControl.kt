package com.xingrui.manager

import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.delay

/**
 * USB debugging has two layers: the secure setting the app may write, and init's adbd + USB
 * function. Writing the setting is only a request; vendor images may keep adbd running or pin
 * the USB function, so the outcome must be read back from the runtime instead of the setting.
 */
internal data class AdbSnapshot(
    val setting: Boolean,
    val adbdRunning: Boolean,
    val usbConfig: String,
    val persistUsbConfig: String,
) {
    val usbAdbConfigured: Boolean get() = containsAdb(usbConfig) || containsAdb(persistUsbConfig)
    val effective: Boolean get() = adbdRunning && usbAdbConfigured

    companion object {
        internal fun containsAdb(value: String): Boolean =
            value.split(',', ':', ';').any { it.trim().equals("adb", ignoreCase = true) }
    }
}

internal enum class AdbResult { APPLIED, ACCEPTED_NOT_APPLIED, REJECTED }

internal data class AdbOutcome(val result: AdbResult, val snapshot: AdbSnapshot, val message: String)

internal object AdbControl {
    private const val SETTLE_MS = 3_000L
    private const val POLL_MS = 200L
    private const val ADBD = "init.svc.adbd"
    private const val USB_CONFIG = "sys.usb.config"
    private const val PERSIST_USB_CONFIG = "persist.sys.usb.config"

    fun readSetting(context: Context): Boolean = try {
        Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
    } catch (_: Exception) { false }

    /** Returns whether the settings provider accepted the write; acceptance is not effect. */
    fun writeSetting(context: Context, enabled: Boolean): Boolean = try {
        Settings.Global.putInt(context.contentResolver, Settings.Global.ADB_ENABLED, if (enabled) 1 else 0)
    } catch (_: Exception) { false }

    fun snapshot(
        context: Context,
        property: (String) -> String = SystemPropertiesReader::read,
    ): AdbSnapshot = AdbSnapshot(
        setting = readSetting(context),
        adbdRunning = property(ADBD).trim().equals("running", ignoreCase = true),
        usbConfig = property(USB_CONFIG).trim(),
        persistUsbConfig = property(PERSIST_USB_CONFIG).trim(),
    )

    /** Writes the standard setting, then polls until the runtime matches or the settle time ends. */
    suspend fun apply(
        context: Context,
        enable: Boolean,
        property: (String) -> String = SystemPropertiesReader::read,
        settleMs: Long = SETTLE_MS,
        pollMs: Long = POLL_MS,
    ): AdbOutcome {
        val before = snapshot(context, property)
        val accepted = writeSetting(context, enable)
        var after = snapshot(context, property)
        var waited = 0L
        while (!settled(enable, after) && waited < settleMs) {
            delay(pollMs)
            waited += pollMs
            after = snapshot(context, property)
        }
        return evaluate(enable, accepted, before, after)
    }

    private fun settled(enable: Boolean, snapshot: AdbSnapshot) =
        snapshot.setting == enable && snapshot.effective == enable

    internal fun evaluate(enable: Boolean, writeAccepted: Boolean, before: AdbSnapshot, after: AdbSnapshot): AdbOutcome {
        val action = if (enable) "开启" else "关闭"
        val result = when {
            after.setting == enable && after.effective == enable -> AdbResult.APPLIED
            !writeAccepted && after.setting != enable -> AdbResult.REJECTED
            else -> AdbResult.ACCEPTED_NOT_APPLIED
        }
        val message = when (result) {
            AdbResult.APPLIED -> "USB 调试已${action}（设置与 adbd / USB 状态一致）" +
                if (before.effective == enable) "；操作前已是该状态" else ""
            AdbResult.REJECTED -> "系统拒绝修改 USB 调试：缺少 WRITE_SECURE_SETTINGS 或被厂商策略拦截，请用开发者选项"
            AdbResult.ACCEPTED_NOT_APPLIED -> when {
                after.setting != enable -> "系统未保存 adb_enabled 设置（厂商策略拦截），开关未生效"
                enable -> "设置已写入，但 adbd 未运行或 USB 未启用 adb：该机型可能由厂商策略控制，请用开发者选项"
                else -> "设置已写入，但 adbd 仍在运行或 USB 仍为 adb：厂商模式可能持续开启 ADB，需在开发者选项或工程模式关闭"
            }
        }
        return AdbOutcome(result, after, message)
    }

    fun describe(snapshot: AdbSnapshot): String =
        "adb_enabled=${if (snapshot.setting) 1 else 0} · adbd=${if (snapshot.adbdRunning) "running" else "stopped"} · " +
            "usb=${snapshot.usbConfig.ifBlank { "?" }} · persist=${snapshot.persistUsbConfig.ifBlank { "?" }}"
}

/** Hidden framework property reader with a read-only getprop fallback; never writes properties. */
internal object SystemPropertiesReader {
    private val getMethod: java.lang.reflect.Method? = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java, String::class.java)
    }.getOrNull()

    fun read(key: String): String {
        getMethod?.let { method ->
            runCatching { method.invoke(null, key, "") as? String }.getOrNull()?.let { return it }
        }
        return runCatching {
            val process = ProcessBuilder("getprop", key).redirectErrorStream(true).start()
            val text = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor()
            text.trim()
        }.getOrDefault("")
    }
}
