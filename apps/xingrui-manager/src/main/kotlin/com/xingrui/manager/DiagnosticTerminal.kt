package com.xingrui.manager

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Deliberately small read-only shell surface for the on-device terminal and authenticated LAN bridge. */
object DiagnosticTerminal {
    fun run(command: String): String {
        val parts = command.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) throw IOException("请输入只读诊断命令")
        val argv = when {
            parts[0] == "getprop" && parts.size <= 2 && (parts.size == 1 || parts[1].matches(Regex("[A-Za-z0-9_.-]{1,128}"))) -> parts
            parts[0] == "settings" && parts.size == 4 && parts[1] == "get" && parts[2] in setOf("global", "secure", "system") && parts[3].matches(Regex("[A-Za-z0-9_.-]{1,128}")) -> parts
            parts[0] == "dumpsys" && parts.size == 2 && parts[1] in setOf("audio", "media_session", "input", "window", "activity") -> parts
            parts == listOf("pm", "list", "packages") -> parts
            parts == listOf("ip", "addr") -> parts
            parts == listOf("df", "-h") -> parts
            else -> throw IOException("仅支持只读白名单：getprop、settings get、dumpsys audio/media_session/input/window/activity、pm list packages、ip addr、df -h")
        }
        val process = try { ProcessBuilder(argv).redirectErrorStream(true).start() }
            catch (error: Exception) { throw IOException("命令不可用：${error.message}") }
        val captured = ByteArrayOutputStream()
        val drain = Thread {
            process.inputStream.use { input ->
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    synchronized(captured) {
                        val remaining = 32769 - captured.size()
                        if (remaining > 0) captured.write(buffer, 0, minOf(count, remaining))
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            drain.join(500)
            throw IOException("命令执行超时（5 秒）")
        }
        drain.join(500)
        val output = synchronized(captured) { captured.toByteArray().toString(Charsets.UTF_8) }
        return output.take(32768) + if (output.length > 32768) "\n…输出已截断" else ""
    }
}
