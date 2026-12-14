package com.xingrui.manager

import android.os.Build
import com.xingrui.manager.BuildConfig
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Explicitly started, bearer-token protected, read-only LAN diagnostic endpoint. */
class LocalDebugBridge(private val status: () -> JSONObject) {
    data class Session(val token: String, val address: String, val port: Int = 8765)
    private val alive = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "xingrui-debug-bridge").apply { isDaemon = true } }
    @Volatile private var server: ServerSocket? = null
    @Volatile private var secret: String? = null

    @Synchronized fun start(): Session {
        if (alive.get()) return Session(secret.orEmpty(), localAddress())
        val random = ByteArray(24).also(SecureRandom()::nextBytes)
        val token = random.joinToString("") { "%02x".format(it) }
        val socket = ServerSocket(8765, 8).apply { soTimeout = 1000 }
        secret = token
        server = socket
        alive.set(true)
        worker.execute { serve(socket) }
        return Session(token, localAddress())
    }

    @Synchronized fun stop() {
        alive.set(false)
        secret = null
        runCatching { server?.close() }
        server = null
    }

    private fun serve(listener: ServerSocket) {
        while (alive.get()) {
            val client = try { listener.accept() } catch (_: java.net.SocketTimeoutException) { continue }
                catch (_: Exception) { break }
            client.use { handle(it) }
        }
    }

    private fun handle(socket: Socket) {
        runCatching {
            socket.soTimeout = 5000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val request = reader.readLine()?.split(' ') ?: return
            if (request.size < 2) return
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val at = line.indexOf(':')
                if (at > 0) headers[line.substring(0, at).trim().lowercase()] = line.substring(at + 1).trim()
            }
            if (headers["authorization"] != "Bearer ${secret.orEmpty()}") return respond(socket, 401, JSONObject().put("error", "unauthorized"))
            val result = when {
                request[0] == "GET" && request[1] == "/status" -> JSONObject().put("version", BuildConfig.VERSION_NAME)
                    .put("model", Build.MODEL).put("manufacturer", Build.MANUFACTURER).put("android", Build.VERSION.RELEASE).put("adb", status())
                request[0] == "POST" && request[1] == "/command" -> {
                    val size = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 8192) ?: 0
                    if (size <= 0) JSONObject().put("error", "provide JSON {\"command\":...} with Content-Length")
                    else {
                        val chars = CharArray(size)
                        var offset = 0
                        while (offset < size) { val count = reader.read(chars, offset, size - offset); if (count < 0) break; offset += count }
                        try { JSONObject(String(chars, 0, offset)).let { body -> JSONObject().put("output", DiagnosticTerminal.run(body.getString("command"))) } }
                        catch (e: Exception) { JSONObject().put("error", e.message ?: "command failed") }
                    }
                }
                else -> JSONObject().put("error", "use GET /status or POST /command")
            }
            respond(socket, if (result.has("error")) 400 else 200, result)
        }
    }

    private fun respond(socket: Socket, status: Int, body: JSONObject) {
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        val reason = when (status) { 200 -> "OK"; 400 -> "Bad Request"; else -> "Unauthorized" }
        val output = socket.getOutputStream()
        output.write("HTTP/1.1 $status $reason\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    private fun localAddress(): String = try {
        Collections.list(NetworkInterface.getNetworkInterfaces()).asSequence()
            .filter { it.isUp && !it.isLoopback }.flatMap { Collections.list(it.inetAddresses).asSequence() }
            .filterIsInstance<Inet4Address>().firstOrNull { !it.isLoopbackAddress }?.hostAddress ?: "请确认已连接 Wi-Fi"
    } catch (_: Exception) { "请确认已连接 Wi-Fi" }
}
