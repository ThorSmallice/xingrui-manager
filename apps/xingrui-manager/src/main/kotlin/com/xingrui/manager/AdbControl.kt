package com.xingrui.manager

import android.content.Context
import android.content.IntentFilter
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
    val usbState: String = "",
    val usbConnected: Boolean? = null,
    val usbConfigured: Boolean? = null,
    val adbdState: String = if (adbdRunning) "running" else "stopped",
) {
    val runtimeKnown: Boolean get() = adbdState in setOf("running", "stopped") && usbState.isNotBlank()
    val usbAdbConfigured: Boolean get() = containsAdb(usbState)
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
    private const val USB_STATE = "sys.usb.state"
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
    ): AdbSnapshot {
        val usb = runCatching { context.registerReceiver(null, IntentFilter("android.hardware.usb.action.USB_STATE")) }.getOrNull()
        val adbd = property(ADBD).trim().lowercase(java.util.Locale.ROOT)
        return AdbSnapshot(
            setting = readSetting(context), adbdRunning = adbd == "running", adbdState = adbd,
            usbConfig = property(USB_CONFIG).trim(), persistUsbConfig = property(PERSIST_USB_CONFIG).trim(),
            usbState = property(USB_STATE).trim(),
            usbConnected = usb?.takeIf { it.hasExtra("connected") }?.getBooleanExtra("connected", false),
            usbConfigured = usb?.takeIf { it.hasExtra("configured") }?.getBooleanExtra("configured", false),
        )
    }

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
        snapshot.runtimeKnown && snapshot.setting == enable && (if (enable) snapshot.effective
        else !snapshot.adbdRunning && !snapshot.usbAdbConfigured && !AdbSnapshot.containsAdb(snapshot.usbConfig))

    internal fun evaluate(enable: Boolean, writeAccepted: Boolean, before: AdbSnapshot, after: AdbSnapshot): AdbOutcome {
        val action = if (enable) "开启" else "关闭"
        val result = when {
            settled(enable, after) -> AdbResult.APPLIED
            !writeAccepted && after.setting != enable -> AdbResult.REJECTED
            else -> AdbResult.ACCEPTED_NOT_APPLIED
        }
        val message = when (result) {
            AdbResult.APPLIED -> (if (enable) "系统 ADB 功能已就绪；电脑 USB 连通性尚未验证，请以电脑 adb devices 的 device 状态为准"
                else "USB 调试已${action}（adbd 已停止，USB 运行态已移除 adb）") +
                if (settled(enable, before)) "；操作前已是该状态" else ""
            AdbResult.REJECTED -> "系统拒绝修改 USB 调试：缺少 WRITE_SECURE_SETTINGS 或被厂商策略拦截，请用开发者选项"
            AdbResult.ACCEPTED_NOT_APPLIED -> when {
                after.setting != enable -> "系统未保存 adb_enabled 设置（厂商策略拦截），开关未生效"
                !after.runtimeKnown -> "设置已写入，无法读取完整的 adbd / sys.usb.state 运行态，尚不能确认生效"
                enable -> "设置已写入，但 adbd 未运行或 USB 未启用 adb：该机型可能由厂商策略控制，请用开发者选项"
                else -> "设置已写入，但 adbd 仍在运行或 USB 仍为 adb：厂商模式可能持续开启 ADB，需在开发者选项或工程模式关闭"
            }
        }
        return AdbOutcome(result, after, message)
    }

    fun describe(snapshot: AdbSnapshot): String =
        "adb_enabled=${if (snapshot.setting) 1 else 0} · adbd=${snapshot.adbdState.ifBlank { "?" }} · " +
            "usb=${snapshot.usbConfig.ifBlank { "?" }} · state=${snapshot.usbState.ifBlank { "?" }} · persist=${snapshot.persistUsbConfig.ifBlank { "?" }}\n" +
            "USB 线连接=${snapshot.usbConnected?.toString() ?: "未知"} · 主机配置=${snapshot.usbConfigured?.toString() ?: "未知"}；电脑授权与通信需在电脑验证"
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
