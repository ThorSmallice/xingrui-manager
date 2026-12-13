package com.xingrui.manager

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.channels.Channels
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Local-network HTTP/UDP transfer service. The wire protocol remains compatible with raw/web.html.
 * Blocking operations belong on Dispatchers.IO. Listener calls arrive on service/IO threads.
 * stop() owns and closes every socket/stream; start() creates a fresh, restartable session.
 */
class WifiTransfer(context: Context) : Closeable {
    interface Listener {
        fun onPeers(peers: List<Peer>)
        fun onReceive(name: String, size: Long)
        fun onProgress(name: String, done: Long, total: Long, incoming: Boolean)
        fun onDone(name: String, ok: Boolean, msg: String, incoming: Boolean)
        fun onError(message: String) {}
        fun onServiceState(running: Boolean) {}
        fun onFilesChanged() {}
    }

    data class Peer @JvmOverloads constructor(
        @JvmField var name: String,
        @JvmField var ip: String,
        @JvmField var port: Int,
        @JvmField var browser: Boolean = false,
    )

    data class SharedFile(
        val name: String,
        val path: String,
        val size: Long,
        val time: Long,
        val from: String,
        val dev: String,
        val devName: String,
        val uploading: Boolean = false,
        val upTotal: Long = 0,
        val upDone: Long = 0,
        /** True only for an explicitly recorded copy made by publish(), never an unknown file. */
        val localCopy: Boolean = false,
    )

    private val app = context.applicationContext
    private val engine: TransferEngine
    private val serviceLock = Any()
    private var closed = false

    init {
        Storage.configure(app)
        val prefs = app.getSharedPreferences("xingrui", Context.MODE_PRIVATE)
        val deviceId = prefs.getString("wifi_device_id", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("wifi_device_id", it).apply()
        }
        engine = TransferEngine(
            TransferConfiguration(
                root = recvDir(),
                cacheDir = File(app.cacheDir, "transfer-outgoing"),
                name = "星瑞-${Build.MODEL ?: "Android"}",
                model = Build.MODEL ?: "Android",
                deviceId = deviceId,
                web = { app.resources.openRawResource(R.raw.web).use { it.readBytes() } },
                icon = { app.resources.openRawResource(R.raw.web_icon).use { it.readBytes() } },
                source = { app.resources.openRawResource(R.raw.source).use { it.readBytes() } },
                license = { app.resources.openRawResource(R.raw.license).use { it.readBytes() } },
                scanMedia = { file ->
                    if (TransferProtocol.mimeOf(file.name).let { it.startsWith("image/") || it.startsWith("video/") }) {
                        MediaScannerConnection.scanFile(app, arrayOf(file.absolutePath),
                            arrayOf(TransferProtocol.mimeOf(file.name)), null)
                    }
                },
            ),
        )
    }

    fun deviceName(): String = engine.config.name
    fun deviceId(): String = engine.config.deviceId
    fun setListener(listener: Listener?) = engine.setListener(listener)
    fun peers(): List<Peer> = engine.peers()
    fun start() = synchronized(serviceLock) { if (!closed) engine.start() }
    fun stop() = engine.stop()
    fun isRunning(): Boolean = engine.isRunning()
    override fun close() = synchronized(serviceLock) { closed = true; engine.stop() }
    fun publish(src: File): File? = engine.publish { TransferSource.fromFile(src) }
    fun publish(uri: Uri): File? = engine.publish { uriSource(uri) }
    fun publishedCount(): Int = engine.publishedCount()
    fun clearPublished(): Int = engine.clearPublished()
    fun sharedFiles(): List<SharedFile> = engine.sharedFiles()
    fun broadcastList() = engine.broadcastList()
    fun send(file: File, peer: Peer) = engine.send({ TransferSource.fromFile(file) }, peer)
    fun send(uri: Uri, peer: Peer) = engine.send({ uriSource(uri) }, peer)
    /** Synchronous variant for a sequential coroutine queue. Never invoke on the main thread. */
    fun sendBlocking(uri: Uri, peer: Peer): Boolean = engine.sendBlocking({ uriSource(uri) }, peer)

    private fun uriSource(uri: Uri): TransferSource {
        require(uri.scheme == "content") { "请选择系统文件选择器提供的文件" }
        var name: String? = null
        var length: Long? = null
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameColumn >= 0 && !cursor.isNull(nameColumn)) name = cursor.getString(nameColumn)
                if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) {
                    length = cursor.getLong(sizeColumn).takeIf { it >= 0 }
                }
            }
        }
        val safeName = TransferProtocol.safeName(name ?: "shared_${System.currentTimeMillis()}")
        return TransferSource(safeName, length) {
            app.contentResolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")
        }
    }

    companion object {
        const val HTTP_PORT = 8899
        const val DISCOVER_PORT = 8900
        @JvmStatic fun recvDir(): File = File(Environment.getExternalStorageDirectory().canonicalFile, "Download/XingRui")
        @JvmStatic fun localIp(): String = TransferProtocol.localAddresses().firstOrNull() ?: "0.0.0.0"
    }
}

internal data class TransferConfiguration(
    val root: File,
    val cacheDir: File,
    val name: String,
    val model: String,
    val deviceId: String,
    val httpPort: Int = WifiTransfer.HTTP_PORT,
    val discoverPort: Int = WifiTransfer.DISCOVER_PORT,
    val web: () -> ByteArray,
    val icon: () -> ByteArray,
    val scanMedia: (File) -> Unit = {},
    val source: (() -> ByteArray)? = null,
    val license: (() -> ByteArray)? = null,
)

internal data class TransferSource(val name: String, val length: Long?, val open: () -> InputStream) {
    companion object {
        fun fromFile(file: File): TransferSource {
            require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && !Files.isSymbolicLink(file.toPath())) {
                "文件不存在或是符号链接"
            }
            return TransferSource(TransferProtocol.safeName(file.name), file.length()) {
                Channels.newInputStream(Files.newByteChannel(file.toPath(), setOf(READ, NOFOLLOW_LINKS)))
            }
        }
    }
}

internal class TransferHttpException(val status: Int, message: String) : IOException(message)

/** Pure JVM protocol helpers, shared by the server and the regression tests. */
internal object TransferProtocol {
    data class ByteRange(val start: Long, val end: Long) { val count: Long get() = end - start + 1 }

    fun safeName(name: String): String {
        if (name.isBlank() || name == "." || name == ".." || name.toByteArray(Charsets.UTF_8).size > 240 ||
            name.any { it <= '\u001f' || it == '\u007f' || it == '/' || it == '\\' || it == ':' } ||
            name.startsWith(".xr-") || name in setOf("_origin.txt", "_origin.json", "_origin.txt.tmp") ||
            Regex("(?i)%(?:2f|5c|00|2e)").containsMatchIn(name)) {
            throw TransferHttpException(400, "文件名无效：不能包含路径、控制字符或保留名称")
        }
        return name
    }

    /** Decode exactly once. A literal + in a filename must arrive as %2B, as in the old client. */
    fun query(target: String, key: String): String? {
        val raw = target.substringAfter('?', "")
        for (part in raw.split('&')) {
            val split = part.indexOf('=')
            if (split > 0 && decode(part.substring(0, split)) == key) return decode(part.substring(split + 1))
        }
        return null
    }

    fun decode(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (_: IllegalArgumentException) {
        throw TransferHttpException(400, "URL 编码无效")
    }

    fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    fun byteRange(header: String?, length: Long): ByteRange? {
        if (header == null) return null
        if (!header.startsWith("bytes=") || ',' in header || length <= 0) {
            throw TransferHttpException(416, "请求的字节范围无效")
        }
        val spec = header.removePrefix("bytes=").trim()
        if (!Regex("[0-9]*-[0-9]*").matches(spec)) throw TransferHttpException(416, "请求的字节范围无效")
        val (a, b) = spec.split('-', limit = 2)
        val start: Long
        val end: Long
        if (a.isEmpty()) {
            val suffix = b.toLongOrNull()?.takeIf { it > 0 } ?: throw TransferHttpException(416, "范围长度无效")
            start = (length - suffix).coerceAtLeast(0)
            end = length - 1
        } else {
            start = a.toLongOrNull() ?: throw TransferHttpException(416, "范围起点无效")
            end = if (b.isEmpty()) length - 1 else
                (b.toLongOrNull() ?: throw TransferHttpException(416, "范围终点无效")).coerceAtMost(length - 1)
        }
        if (start >= length || start > end) throw TransferHttpException(416, "范围超出文件长度")
        return ByteRange(start, end)
    }

    fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "heic", "heif" -> "image/heic"
        "mp4", "m4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        "webm" -> "video/webm"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "wav" -> "audio/wav"
        "ogg" -> "audio/ogg"
        "pdf" -> "application/pdf"
        "txt", "log" -> "text/plain; charset=utf-8"
        "apk" -> "application/vnd.android.package-archive"
        "zip" -> "application/zip"
        else -> "application/octet-stream"
    }

    fun asciiName(name: String): String = name.map { if (it in ' '..'~' && it != '"' && it != '\\') it else '_' }
        .joinToString("").ifEmpty { "file" }

    fun json(value: String): String = buildString {
        append('"')
        value.forEach { ch ->
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch < ' ') append("\\u%04x".format(Locale.ROOT, ch.code)) else append(ch)
            }
        }
        append('"')
    }

    fun html(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

    fun size(value: Long): String = when {
        value < 0 -> "未知大小"
        value < 1024 -> "$value B"
        value < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KB", value / 1024.0)
        value < 1024L * 1024 * 1024 -> String.format(Locale.ROOT, "%.1f MB", value / (1024.0 * 1024))
        else -> String.format(Locale.ROOT, "%.2f GB", value / (1024.0 * 1024 * 1024))
    }

    fun friendly(ua: String?): String {
        val value = ua?.lowercase(Locale.ROOT).orEmpty()
        return when {
            "xingrui-manager" in value -> "星瑞管家 · Android"
            "iphone" in value -> "iPhone · Safari"
            "ipad" in value -> "iPad · Safari"
            "android" in value -> "Android · 浏览器"
            "macintosh" in value || "mac os" in value -> "Mac · 浏览器"
            "windows" in value -> "Windows · 浏览器"
            else -> "浏览器"
        }
    }

    fun localAddresses(): List<String> = try {
        Collections.list(NetworkInterface.getNetworkInterfaces()).filter { it.isUp && !it.isLoopback }
            .flatMap { Collections.list(it.inetAddresses) }
            .filter { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
            .mapNotNull { it.hostAddress }
    } catch (_: SocketException) { emptyList() }

    fun readLine(input: InputStream, limit: Int = 8192): String? {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next < 0) {
                if (bytes.size() == 0) return null
                throw EOFException("HTTP 行被截断")
            }
            if (next == 10) break
            if (bytes.size() >= limit) throw TransferHttpException(431, "HTTP 请求头过长")
            bytes.write(next)
        }
        val raw = bytes.toByteArray()
        val length = if (raw.lastOrNull() == 13.toByte()) raw.size - 1 else raw.size
        if (raw.take(length).any { it == 13.toByte() || it == 0.toByte() }) {
            throw TransferHttpException(400, "HTTP 请求头无效")
        }
        return String(raw, 0, length, Charsets.ISO_8859_1)
    }
}

internal data class TransferOrigin(val from: String, val dev: String = "", val devName: String = "")

/**
 * A single flat, canonical share directory. Temporary uploads are never downloadable.
 * Directory ancestry and NOFOLLOW_LINKS checks also prevent symlink and prefix-sibling escapes.
 */
internal class TransferStore(root: File) {
    private val originalRoot = root.absoluteFile
    val root: File = originalRoot.canonicalFile
    private val origins = linkedMapOf<String, TransferOrigin>()
    private val pending = linkedMapOf<String, Pending>()
    private var loaded = false

    class Pending internal constructor(
        val file: File,
        val temporary: File,
        val output: OutputStream,
        val total: Long,
        val origin: TransferOrigin,
    ) {
        val done = AtomicLong(0)
        val started = System.currentTimeMillis()
    }

    @Synchronized fun prepare() {
        verifyRoot()
        Files.createDirectories(root.toPath())
        if (!Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) throw IOException("共享目录不可用")
        if (!loaded) {
            loadOrigins()
            // Only this service's uncommitted temporary files may be removed after an interrupted process.
            root.listFiles()?.filter { it.name.startsWith(".xr-upload-") &&
                Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) }?.forEach { Files.deleteIfExists(it.toPath()) }
            loaded = true
        }
    }

    private fun verifyRoot() {
        // The platform's trusted external-storage alias may be canonicalized, but the share itself
        // must never be a symlink, and an alias/ancestor cannot be retargeted after construction.
        var ancestor: File? = originalRoot
        while (ancestor != null) {
            if (Files.isSymbolicLink(ancestor.toPath())) throw TransferHttpException(403, "共享目录不能包含符号链接")
            ancestor = ancestor.parentFile
        }
        if (originalRoot.canonicalFile != root || Files.isSymbolicLink(root.toPath())) {
            throw TransferHttpException(403, "共享目录已被替换")
        }
    }

    @Synchronized fun resolve(path: String): File {
        prepare()
        val checkedPath = if (File.separatorChar == '\\') path.replace('\\', '/') else path
        if (checkedPath.any { it <= '\u001f' || it == '\\' } ||
            checkedPath.split('/').any { it == "." || it == ".." } ||
            Regex("(?i)%(?:2f|5c|00|2e)").containsMatchIn(checkedPath)) {
            throw TransferHttpException(403, "禁止访问包含路径跳转的文件")
        }
        val supplied = File(path)
        if (!supplied.isAbsolute) throw TransferHttpException(403, "必须使用共享目录中的完整路径")
        val parent = supplied.parentFile ?: throw TransferHttpException(403, "文件路径无效")
        if (parent.canonicalFile != root || parent.absoluteFile.toPath().normalize() !in
            setOf(root.toPath(), originalRoot.toPath().normalize())) {
            throw TransferHttpException(403, "只能访问共享目录中的文件")
        }
        val name = TransferProtocol.safeName(supplied.name)
        val file = File(root, name)
        if (Files.isSymbolicLink(supplied.toPath()) || Files.isSymbolicLink(file.toPath()) ||
            file.canonicalFile.parentFile != root) throw TransferHttpException(403, "禁止访问符号链接")
        return file
    }

    @Synchronized fun readable(path: String): File {
        val file = resolve(path)
        if (pending.containsKey(file.name)) throw TransferHttpException(409, "文件仍在传输中")
        if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) throw TransferHttpException(404, "文件不存在")
        return file
    }

    @Synchronized fun begin(name: String, total: Long, origin: TransferOrigin): Pending {
        prepare()
        TransferProtocol.safeName(name)
        if (total >= 0 && root.usableSpace > 0 && total > root.usableSpace) {
            throw TransferHttpException(507, "存储空间不足")
        }
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val base = name.substring(0, dot)
        val ext = name.substring(dot)
        var target = File(root, name)
        var index = 1
        while (Files.exists(target.toPath(), NOFOLLOW_LINKS) || pending.containsKey(target.name)) {
            target = File(root, "$base(${index++})$ext")
        }
        val temporary = File(root, ".xr-upload-${UUID.randomUUID()}")
        val output = Channels.newOutputStream(Files.newByteChannel(temporary.toPath(), setOf(CREATE_NEW, WRITE, NOFOLLOW_LINKS)))
        return Pending(target, temporary, output, total, origin).also { pending[target.name] = it }
    }

    @Synchronized fun commit(item: Pending, checkActive: () -> Unit = {}): File {
        verifyRoot()
        checkActive()
        check(pending[item.file.name] === item) { "传输已取消" }
        item.output.close()
        if (item.total >= 0 && item.done.get() != item.total) throw IOException("文件传输不完整")
        // Without REPLACE_EXISTING, an externally created destination is never overwritten.
        Files.move(item.temporary.toPath(), item.file.toPath())
        origins[item.file.name] = item.origin
        pending.remove(item.file.name)
        try {
            saveOrigins()
        } catch (error: Exception) {
            origins.remove(item.file.name)
            Files.deleteIfExists(item.file.toPath())
            throw error
        }
        return item.file
    }

    @Synchronized fun abort(item: Pending) {
        runCatching { item.output.close() }
        pending.remove(item.file.name, item)
        verifyRoot()
        Files.deleteIfExists(item.temporary.toPath())
    }

    @Synchronized fun cancelPending() {
        pending.values.toList().forEach { abort(it) }
    }

    @Synchronized fun entries(): List<WifiTransfer.SharedFile> {
        prepare()
        val completed = root.listFiles().orEmpty().filter { file ->
            !file.name.startsWith(".xr-") && file.name !in setOf("_origin.txt", "_origin.json", "_origin.txt.tmp") &&
                Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && !Files.isSymbolicLink(file.toPath())
        }.map { file ->
            val origin = origins[file.name]
            WifiTransfer.SharedFile(file.name, file.absolutePath, file.length(), file.lastModified(),
                origin?.from ?: "device", origin?.dev.orEmpty(), origin?.devName.orEmpty(),
                localCopy = origin?.from == "device")
        }
        val active = pending.values.map { item ->
            WifiTransfer.SharedFile(item.file.name, item.file.absolutePath, item.done.get(), item.started,
                item.origin.from, item.origin.dev, item.origin.devName, true, item.total, item.done.get())
        }
        return (completed + active).sortedByDescending { it.time }.take(200)
    }

    @Synchronized fun delete(path: String): Boolean {
        val file = readable(path)
        Files.delete(file.toPath())
        origins.remove(file.name)
        saveOrigins()
        return true
    }

    @Synchronized fun publishedCount(): Int {
        prepare()
        return origins.count { (name, origin) -> origin.from == "device" && !pending.containsKey(name) &&
            Files.isRegularFile(File(root, name).toPath(), NOFOLLOW_LINKS) }
    }

    @Synchronized fun clearPublished(): Int {
        prepare()
        var count = 0
        origins.filterValues { it.from == "device" }.keys.toList().forEach { name ->
            val file = resolve(File(root, name).absolutePath)
            if (Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && !pending.containsKey(name)) {
                Files.delete(file.toPath())
                origins.remove(name)
                count++
            }
        }
        saveOrigins()
        return count
    }

    private fun loadOrigins() {
        val file = File(root, "_origin.txt")
        if (Files.isSymbolicLink(file.toPath())) throw IOException("来源记录不能是符号链接")
        if (file.isFile) {
            if (file.length() > 4 * 1024 * 1024) throw IOException("来源记录异常过大")
            Files.newBufferedReader(file.toPath(), Charsets.UTF_8).useLines { lines ->
                lines.forEach { line ->
                    val parts = line.split('\t')
                    if (parts.size >= 2) {
                        val name = TransferProtocol.safeName(TransferProtocol.decode(parts[0]))
                        if (parts[1] == "device" || parts[1] == "iphone") {
                            origins[name] = TransferOrigin(parts[1], parts.getOrNull(2)?.let(TransferProtocol::decode).orEmpty(),
                                parts.getOrNull(3)?.let(TransferProtocol::decode).orEmpty())
                        }
                    }
                }
            }
        }
        val legacy = File(root, "_origin.json")
        if (Files.isSymbolicLink(legacy.toPath())) throw IOException("旧来源记录不能是符号链接")
        if (legacy.isFile && legacy.length() <= 4 * 1024 * 1024) {
            val old = legacy.readText()
            val item = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"\\s*:\\s*\"(iphone|device)\"")
            item.findAll(old).forEach { match ->
                val name = unescapeLegacyJson(match.groupValues[1])
                TransferProtocol.safeName(name)
                origins.putIfAbsent(name, TransferOrigin(match.groupValues[2]))
            }
        }
        origins.keys.removeAll { !Files.isRegularFile(File(root, it).toPath(), NOFOLLOW_LINKS) }
        if (file.exists() || legacy.exists()) saveOrigins()
    }

    private fun unescapeLegacyJson(value: String): String = Regex("\\\\(?:[\"\\\\/bfnrt]|u[0-9a-fA-F]{4})").replace(value) {
        when (val escape = it.value.substring(1)) {
            "b" -> "\b"; "f" -> "\u000c"; "n" -> "\n"; "r" -> "\r"; "t" -> "\t"
            else -> if (escape.startsWith('u')) escape.substring(1).toInt(16).toChar().toString() else escape
        }
    }

    private fun saveOrigins() {
        verifyRoot()
        val target = File(root, "_origin.txt")
        if (Files.isSymbolicLink(target.toPath())) throw IOException("来源记录不能是符号链接")
        val temporary = File(root, ".xr-meta-${UUID.randomUUID()}")
        try {
            Files.newBufferedWriter(temporary.toPath(), Charsets.UTF_8, CREATE_NEW, WRITE).use { writer ->
                origins.forEach { (name, origin) ->
                    writer.append(TransferProtocol.encode(name)).append('\t').append(origin.from).append('\t')
                        .append(TransferProtocol.encode(origin.dev)).append('\t')
                        .append(TransferProtocol.encode(origin.devName)).append('\n')
                }
            }
            try {
                Files.move(temporary.toPath(), target.toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), target.toPath(), REPLACE_EXISTING)
            }
            Files.deleteIfExists(File(root, "_origin.json").toPath())
        } finally {
            Files.deleteIfExists(temporary.toPath())
        }
    }
}

/** The transport is Android-independent so real loopback HTTP/UDP can be regression-tested. */
internal class TransferEngine(val config: TransferConfiguration) : Closeable {
    private val store = TransferStore(config.root)
    @Volatile private var listener: WifiTransfer.Listener? = null
    @Volatile private var current: Session? = null
    @Volatile var lastError: String? = null
        private set
    private val lifecycle = Any()
    private val peerLock = Any()
    private data class Seen(val peer: WifiTransfer.Peer, var time: Long)
    private val knownPeers = linkedMapOf<String, Seen>()

    internal val boundHttpPort: Int get() = current?.server?.localPort ?: -1
    internal val boundDiscoverPort: Int get() = current?.udp?.localPort ?: -1

    private class Session(val server: ServerSocket, val udp: DatagramSocket) {
        val alive = AtomicBoolean(true)
        val sockets = ConcurrentHashMap.newKeySet<Socket>()
        val streams = ConcurrentHashMap.newKeySet<Closeable>()
        val sse = ConcurrentHashMap.newKeySet<SseClient>()
        val workers = ThreadPoolExecutor(0, 24, 20, TimeUnit.SECONDS, SynchronousQueue(), threadFactory("xr-transfer"))
        val ticker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor(threadFactory("xr-beacon"))
        lateinit var acceptThread: Thread
        lateinit var discoverThread: Thread

        fun <T : Closeable> track(value: T): T {
            streams.add(value)
            if (!alive.get()) { streams.remove(value); value.close(); throw IOException("互传服务已停止") }
            return value
        }
        fun untrack(value: Closeable) { streams.remove(value) }
        fun active() { if (!alive.get() || Thread.currentThread().isInterrupted) throw IOException("互传服务已停止") }
    }

    private class SseClient(val socket: Socket) {
        val messages = ArrayBlockingQueue<String>(1)
    }

    fun setListener(value: WifiTransfer.Listener?) {
        listener = value
        notify { onServiceState(isRunning()) }
        if (lastError != null) notify { onError(lastError!!) }
    }

    private inline fun notify(block: WifiTransfer.Listener.() -> Unit) {
        try { listener?.block() } catch (_: Exception) { /* A UI listener cannot kill a transport worker. */ }
    }

    private fun error(message: String) {
        lastError = message
        notify { onError(message) }
    }

    fun isRunning(): Boolean = current?.alive?.get() == true

    fun start() = synchronized(lifecycle) {
        if (isRunning()) return@synchronized
        var server: ServerSocket? = null
        var udp: DatagramSocket? = null
        try {
            store.prepare()
            server = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(config.httpPort), 32) }
            udp = DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(config.discoverPort))
            }
            val session = Session(server, udp)
            current = session
            lastError = null
            session.acceptThread = Thread({ acceptLoop(session) }, "xr-http").apply { isDaemon = true }
            session.discoverThread = Thread({ discoverLoop(session) }, "xr-udp").apply { isDaemon = true }
            session.acceptThread.start()
            session.discoverThread.start()
            session.ticker.scheduleWithFixedDelay({ beacon(session) }, 0, 4, TimeUnit.SECONDS)
            notify { onServiceState(true) }
            changed()
        } catch (failure: Exception) {
            runCatching { server?.close() }
            udp?.close()
            current = null
            error("互传服务启动失败：${failure.message ?: failure.javaClass.simpleName}")
            notify { onServiceState(false) }
        }
    }

    fun stop() = synchronized(lifecycle) {
        val session = current
        current = null
        if (session != null) {
            session.alive.set(false)
            runCatching { session.server.close() }
            session.udp.close()
            session.ticker.shutdownNow()
            session.sockets.forEach { runCatching { it.close() } }
            session.streams.forEach { runCatching { it.close() } }
            session.workers.shutdownNow()
            session.acceptThread.interrupt()
            session.discoverThread.interrupt()
            for (thread in listOf(session.acceptThread, session.discoverThread)) {
                if (thread !== Thread.currentThread()) runCatching { thread.join(300) }
            }
            if (!Thread.currentThread().name.startsWith("xr-transfer")) {
                runCatching { session.workers.awaitTermination(700, TimeUnit.MILLISECONDS) }
            }
            session.sse.clear()
            runCatching { store.cancelPending() }.onFailure { error("无法清理已取消的传输：${it.message}") }
        }
        synchronized(peerLock) { knownPeers.clear() }
        notify { onPeers(emptyList()); onServiceState(false) }
    }

    override fun close() = stop()

    fun peers(): List<WifiTransfer.Peer> = synchronized(peerLock) { knownPeers.values.map { it.peer.copy() } }

    fun sharedFiles(): List<WifiTransfer.SharedFile> = try { store.entries() } catch (failure: Exception) {
        error("无法读取共享目录：${failure.message}"); emptyList()
    }
    fun publishedCount(): Int = try { store.publishedCount() } catch (failure: Exception) {
        error("无法读取待清理文件：${failure.message}"); 0
    }
    fun clearPublished(): Int = try { store.clearPublished().also { changed() } } catch (failure: Exception) {
        error("清理失败：${failure.message}"); 0
    }

    fun broadcastList() { current?.sse?.forEach { it.messages.offer("data: {\"type\":\"list\"}\n\n") } }
    private fun changed() { broadcastList(); notify { onFilesChanged() } }

    private fun acceptLoop(session: Session) {
        try {
            while (session.alive.get()) {
                val socket = session.server.accept()
                if (!session.alive.get()) { socket.close(); break }
                socket.soTimeout = 30_000
                socket.tcpNoDelay = true
                session.sockets.add(socket)
                try { session.workers.execute { handle(session, socket) } }
                catch (_: RejectedExecutionException) {
                    runCatching { socket.getOutputStream().write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()) }
                    session.sockets.remove(socket)
                    socket.close()
                }
            }
        } catch (failure: Exception) {
            if (session.alive.get()) { error("HTTP 服务意外停止：${failure.message}"); stop() }
        }
    }

    private class Response(private val output: OutputStream) {
        var committed = false
            private set
        fun head(status: Int, type: String, length: Long?, extra: Map<String, String> = emptyMap()) {
            committed = true
            val reason = when (status) {
                200 -> "OK"; 206 -> "Partial Content"; 400 -> "Bad Request"; 403 -> "Forbidden"
                404 -> "Not Found"; 405 -> "Method Not Allowed"; 409 -> "Conflict"; 411 -> "Length Required"
                413 -> "Content Too Large"; 416 -> "Range Not Satisfiable"; 431 -> "Request Header Fields Too Large"
                503 -> "Service Unavailable"; 507 -> "Insufficient Storage"; else -> "Internal Server Error"
            }
            output.write(buildString {
                append("HTTP/1.1 $status $reason\r\nContent-Type: $type\r\n")
                if (length != null) append("Content-Length: $length\r\n")
                append("Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n")
                append("Connection: ${if (type.startsWith("text/event-stream")) "keep-alive" else "close"}\r\n")
                extra.forEach { (name, value) -> append("$name: $value\r\n") }
                append("\r\n")
            }.toByteArray(Charsets.UTF_8))
        }
        fun bytes(body: ByteArray, type: String, status: Int = 200, headOnly: Boolean = false,
                  extra: Map<String, String> = emptyMap()) {
            head(status, type, body.size.toLong(), extra)
            if (!headOnly) output.write(body)
            output.flush()
        }
        fun text(body: String, status: Int = 200, extra: Map<String, String> = emptyMap()) =
            bytes(body.toByteArray(Charsets.UTF_8), "text/plain; charset=utf-8", status, extra = extra)
        fun json(body: String, headOnly: Boolean = false) =
            bytes(body.toByteArray(Charsets.UTF_8), "application/json; charset=utf-8", headOnly = headOnly)
    }

    private fun handle(session: Session, socket: Socket) {
        val output = BufferedOutputStream(socket.getOutputStream())
        val response = Response(output)
        try {
            val input = BufferedInputStream(socket.getInputStream())
            val request = TransferProtocol.readLine(input) ?: return
            val parts = request.split(' ')
            if (parts.size != 3 || parts[2] !in setOf("HTTP/1.1", "HTTP/1.0") ||
                !parts[1].startsWith('/') || parts[1].contains('#')) throw TransferHttpException(400, "HTTP 请求无效")
            val method = parts[0]
            val target = parts[1]
            val endpoint = target.substringBefore('?')
            val headers = linkedMapOf<String, String>()
            var headerSize = request.length
            while (true) {
                val line = TransferProtocol.readLine(input) ?: throw EOFException("HTTP 请求头被截断")
                if (line.isEmpty()) break
                headerSize += line.length
                if (headerSize > 32 * 1024 || headers.size >= 100) throw TransferHttpException(431, "HTTP 请求头过长")
                val colon = line.indexOf(':')
                if (colon <= 0 || line.first().isWhitespace()) throw TransferHttpException(400, "HTTP 请求头无效")
                val key = line.substring(0, colon).lowercase(Locale.ROOT)
                if (!Regex("[a-z0-9!#$%&'*+.^_`|~-]+").matches(key)) throw TransferHttpException(400, "HTTP 请求头无效")
                if (headers.containsKey(key)) throw TransferHttpException(400, "不接受重复的 HTTP 请求头")
                headers[key] = line.substring(colon + 1).trim()
            }
            if (headers.containsKey("transfer-encoding")) throw TransferHttpException(400, "请使用 Content-Length 上传")
            // The product exposes IP URLs on a trusted LAN. Do not accept attacker-controlled DNS names.
            val host = headers["host"] ?: throw TransferHttpException(400, "缺少 Host")
            val local = socket.localAddress.hostAddress.orEmpty()
            val literal = if (local.contains(':')) "[$local]" else local
            val allowedHosts = setOf(literal, "$literal:${socket.localPort}") +
                if (socket.localAddress.isLoopbackAddress) setOf("localhost", "localhost:${socket.localPort}") else emptySet()
            if (host !in allowedHosts) throw TransferHttpException(403, "请使用本机局域网 IP 地址访问")
            if (endpoint == "/upload" || endpoint == "/delete") {
                val origin = headers["origin"]
                if (origin != null && origin != "http://$host")
                    throw TransferHttpException(403, "禁止其他网站发起文件修改")
            }
            noteClient(socket.inetAddress.hostAddress.orEmpty(), headers["user-agent"])
            val headOnly = method == "HEAD"
            if (endpoint == "/upload") {
                if (method != "POST") throw TransferHttpException(405, "上传接口需要 POST")
                upload(session, target, headers, input, output, response)
            } else if (endpoint == "/delete") {
                if (method != "DELETE") throw TransferHttpException(405, "删除接口需要 DELETE")
                val path = TransferProtocol.query(target, "path") ?: throw TransferHttpException(400, "缺少 path")
                store.delete(path)
                changed()
                response.text("OK")
            } else {
                if (method != "GET" && !headOnly) throw TransferHttpException(405, "此接口只接受 GET 或 HEAD")
                when (endpoint) {
                    "/", "/index", "/index.html" -> {
                        val page = String(config.web(), Charsets.UTF_8)
                            .replace("{{NAME}}", TransferProtocol.html(config.name))
                            .replace("{{IP}}", WifiTransfer.localIp())
                            .replace("{{PORT}}", session.server.localPort.toString())
                        response.bytes(page.toByteArray(), "text/html; charset=utf-8", headOnly = headOnly)
                    }
                    "/info" -> response.json("{\"name\":${TransferProtocol.json(config.name)},\"model\":${TransferProtocol.json(config.model)},\"port\":${session.server.localPort},\"deviceId\":${TransferProtocol.json(config.deviceId)}}", headOnly)
                    "/list" -> response.json(listJson(), headOnly)
                    "/manifest.json" -> response.json(manifestJson(), headOnly)
                    "/icon.png" -> response.bytes(config.icon(), "image/png", headOnly = headOnly)
                    "/source.zip" -> response.bytes(config.source?.invoke() ?: throw TransferHttpException(404, "此构建未附带源码归档"),
                        "application/zip", headOnly = headOnly, extra = mapOf("Content-Disposition" to "attachment; filename=\"xingrui-manager-source.zip\""))
                    "/license" -> response.bytes(config.license?.invoke() ?: throw TransferHttpException(404, "此构建未附带许可证"),
                        "text/plain; charset=utf-8", headOnly = headOnly)
                    "/file" -> download(session, target, headers, output, response, headOnly)
                    "/events" -> {
                        if (headOnly) response.bytes(byteArrayOf(), "text/event-stream; charset=utf-8", headOnly = true)
                        else events(session, socket, output, response)
                    }
                    else -> response.text("接口不存在", 404)
                }
            }
        } catch (failure: Exception) {
            if (session.alive.get()) {
                val status = (failure as? TransferHttpException)?.status ?: 500
                if (!response.committed) runCatching { response.text(failure.message ?: "传输失败", status) }
                if (failure !is SocketException && failure !is EOFException && failure !is SocketTimeoutException) {
                    error("互传请求失败：${failure.message ?: failure.javaClass.simpleName}")
                }
            }
        } finally {
            session.sockets.remove(socket)
            runCatching { socket.close() }
        }
    }

    private fun upload(session: Session, target: String, headers: Map<String, String>, input: InputStream,
                       output: OutputStream, response: Response) {
        val name = TransferProtocol.safeName(TransferProtocol.query(target, "name")
            ?: headers["x-file-name"]?.let(TransferProtocol::decode) ?: "received_${System.currentTimeMillis()}")
        val declared = headers["content-length"] ?: throw TransferHttpException(411, "上传需要 Content-Length")
        val total = declared.takeIf { Regex("[0-9]+").matches(it) }?.toLongOrNull()
            ?: throw TransferHttpException(400, "文件长度无效")
        val device = headers["x-device"].orEmpty().take(256).filter { it >= ' ' && it != '\u007f' }
        val origin = TransferOrigin("iphone", device, TransferProtocol.friendly(headers["user-agent"]))
        val item = store.begin(name, total, origin)
        var committed = false
        try {
            session.track(item.output)
            changed()
            if (headers["expect"].equals("100-continue", ignoreCase = true)) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); output.flush()
            }
            copy(session, input, item.output, total, item.file.name, true) { item.done.set(it) }
            session.active()
            val file = store.commit(item) { session.active() }
            committed = true
            notify { onReceive(file.name, item.done.get()); onDone(file.name, true, "已保存 · Download/XingRui/${file.name}", true) }
            scan(file)
            response.text("OK")
        } catch (failure: Exception) {
            notify { onDone(item.file.name, false, if (session.alive.get()) "接收失败：${failure.message}" else "服务已停止，接收已取消", true) }
            throw failure
        } finally {
            session.untrack(item.output)
            if (!committed) runCatching { store.abort(item) }.onFailure { error("无法清理中断的上传：${it.message}") }
            changed()
        }
    }

    private fun download(session: Session, target: String, headers: Map<String, String>, output: OutputStream,
                         response: Response, headOnly: Boolean) {
        val path = TransferProtocol.query(target, "path") ?: throw TransferHttpException(400, "缺少 path")
        val file = store.readable(path)
        Files.newByteChannel(file.toPath(), setOf(READ, NOFOLLOW_LINKS)).use { channel ->
            session.track(channel)
            try {
                val length = channel.size()
                val range = try { TransferProtocol.byteRange(headers["range"], length) }
                catch (failure: TransferHttpException) {
                    response.text(failure.message.orEmpty(), 416, mapOf("Content-Range" to "bytes */$length"))
                    return
                }
                val mime = TransferProtocol.mimeOf(file.name)
                val inline = (mime.startsWith("image/") || mime.startsWith("video/")) && TransferProtocol.query(target, "dl") != "1"
                val extras = linkedMapOf("Accept-Ranges" to "bytes", "Content-Disposition" to
                    "${if (inline) "inline" else "attachment"}; filename=\"${TransferProtocol.asciiName(file.name)}\"; filename*=UTF-8''${TransferProtocol.encode(file.name)}")
                if (range != null) extras["Content-Range"] = "bytes ${range.start}-${range.end}/$length"
                response.head(if (range == null) 200 else 206, mime, range?.count ?: length, extras)
                if (!headOnly) {
                    channel.position(range?.start ?: 0)
                    val input = Channels.newInputStream(channel)
                    copy(session, input, output, range?.count ?: length, file.name, incoming = false, report = false)
                }
                output.flush()
            } finally { session.untrack(channel) }
        }
    }

    private fun events(session: Session, socket: Socket, output: OutputStream, response: Response) {
        if (session.sse.size >= 8) throw TransferHttpException(503, "实时连接数量已满")
        val client = SseClient(socket)
        session.sse.add(client)
        try {
            response.head(200, "text/event-stream; charset=utf-8", null, mapOf("X-Accel-Buffering" to "no"))
            output.write("retry: 2000\n\ndata: {\"type\":\"list\"}\n\n".toByteArray()); output.flush()
            while (session.alive.get()) {
                val message = client.messages.poll(15, TimeUnit.SECONDS) ?: ": ping\n\n"
                session.active()
                output.write(message.toByteArray()); output.flush()
            }
        } finally { session.sse.remove(client) }
    }

    private fun copy(session: Session, input: InputStream, output: OutputStream, total: Long,
                     name: String, incoming: Boolean, report: Boolean = true, onBytes: (Long) -> Unit = {}): Long {
        var done = 0L
        var lastPercent = -1
        var lastReport = 0L
        val buffer = ByteArray(64 * 1024)
        if (report) notify { onProgress(name, 0, total, incoming) }
        while (total < 0 || done < total) {
            session.active()
            val want = if (total >= 0) minOf(buffer.size.toLong(), total - done).toInt() else buffer.size
            val count = input.read(buffer, 0, want)
            if (count < 0) {
                if (total >= 0 && done != total) throw EOFException("传输中断 $done/$total")
                break
            }
            if (count == 0) continue
            output.write(buffer, 0, count)
            done += count
            onBytes(done)
            val percent = if (total > 0) (done.toDouble() / total * 100).toInt() else 0
            val now = System.nanoTime()
            if (report && (percent != lastPercent || now - lastReport >= 150_000_000)) {
                lastPercent = percent; lastReport = now
                notify { onProgress(name, done, total, incoming) }
            }
        }
        output.flush()
        session.active()
        return done
    }

    fun publish(factory: () -> TransferSource): File? {
        val session = current
        if (session == null || !session.alive.get()) { error("互传服务已关闭，请先开启服务"); return null }
        var name = "所选文件"
        var item: TransferStore.Pending? = null
        var committed = false
        return try {
            val source = factory()
            name = source.name
            item = store.begin(source.name, source.length ?: -1, TransferOrigin("device", config.deviceId, config.name))
            val pending = item
            name = pending.file.name
            session.track(pending.output)
            changed()
            val input = session.track(source.open())
            try { copy(session, input, pending.output, source.length ?: -1, name, false) { pending.done.set(it) } }
            finally { session.untrack(input); input.close() }
            session.active()
            val result = store.commit(pending) { session.active() }
            committed = true
            scan(result)
            notify { onDone(result.name, true, "已共享 · Download/XingRui/${result.name}", false) }
            result
        } catch (failure: Exception) {
            val message = if (session.alive.get()) "共享失败：${failure.message}" else "服务已停止，共享已取消"
            notify { onDone(name, false, message, false) }
            error(message)
            null
        } finally {
            item?.let { pending ->
                session.untrack(pending.output)
                if (!committed) runCatching { store.abort(pending) }.onFailure { error("无法清理中断的共享：${it.message}") }
            }
            changed()
        }
    }

    fun send(factory: () -> TransferSource, peer: WifiTransfer.Peer) {
        val session = current
        if (session == null || !session.alive.get()) { error("互传服务已关闭，请先开启服务"); return }
        try { session.workers.execute { sendBlocking(factory, peer, session) } }
        catch (_: RejectedExecutionException) { error("传输任务过多，请稍后重试") }
    }

    fun sendBlocking(factory: () -> TransferSource, peer: WifiTransfer.Peer): Boolean {
        val session = current
        if (session == null || !session.alive.get()) { error("互传服务已关闭，请先开启服务"); return false }
        return sendBlocking(factory, peer, session)
    }

    private fun sendBlocking(factory: () -> TransferSource, peer: WifiTransfer.Peer, session: Session): Boolean {
        var name = "所选文件"
        var staged: File? = null
        var socket: Socket? = null
        try {
            require(!peer.browser && peer.port in 1..65535) { "浏览器通过网页下载文件，请使用共享方式" }
            var source = factory()
            name = source.name
            session.active()
            if (source.length == null) {
                Files.createDirectories(config.cacheDir.toPath())
                if (Files.isSymbolicLink(config.cacheDir.toPath())) throw IOException("缓存目录不能是符号链接")
                val stagingFile = File(config.cacheDir, ".xr-outgoing-${UUID.randomUUID()}")
                staged = stagingFile
                val input = session.track(source.open())
                val output = session.track(Channels.newOutputStream(Files.newByteChannel(stagingFile.toPath(), setOf(CREATE_NEW, WRITE, NOFOLLOW_LINKS))))
                try { copy(session, input, output, -1, name, false) }
                finally { session.untrack(input); session.untrack(output); input.close(); output.close() }
                source = TransferSource(name, stagingFile.length()) {
                    Channels.newInputStream(Files.newByteChannel(stagingFile.toPath(), setOf(READ, NOFOLLOW_LINKS)))
                }
            }
            val length = source.length ?: throw IOException("无法确定文件长度")
            val address = InetAddress.getByName(peer.ip)
            socket = Socket()
            session.sockets.add(socket)
            session.active()
            socket.connect(InetSocketAddress(address, peer.port), 5000)
            socket.soTimeout = 15_000
            socket.tcpNoDelay = true
            val output = BufferedOutputStream(socket.getOutputStream())
            val head = "POST /upload?name=${TransferProtocol.encode(name)} HTTP/1.1\r\n" +
                "Host: ${address.hostAddress}:${peer.port}\r\nContent-Length: $length\r\n" +
                "Content-Type: application/octet-stream\r\nUser-Agent: XingRui-Manager/2\r\n" +
                "X-Device: ${config.deviceId}\r\nConnection: close\r\n\r\n"
            output.write(head.toByteArray())
            val input = session.track(source.open())
            try { copy(session, input, output, length, name, false) }
            finally { session.untrack(input); input.close() }
            val responseInput = BufferedInputStream(socket.getInputStream())
            val status = TransferProtocol.readLine(responseInput) ?: throw IOException("对端未回执")
            val code = status.split(' ').getOrNull(1)?.toIntOrNull()
            if (code != 200) throw IOException("对端拒绝接收：$status")
            // Read the response headers and body as well: a status line alone is not a receipt.
            var responseLength: Long? = null
            var headerBytes = 0
            while (true) {
                val line = TransferProtocol.readLine(responseInput) ?: throw IOException("对端回执被截断")
                if (line.isEmpty()) break
                headerBytes += line.length
                if (headerBytes > 32 * 1024) throw IOException("对端回执过长")
                if (line.startsWith("Content-Length:", true)) responseLength = line.substringAfter(':').trim().toLongOrNull()
            }
            if (responseLength != null) {
                if (responseLength !in 0..8192) throw IOException("对端回执长度无效")
                var remaining = responseLength
                val buffer = ByteArray(1024)
                while (remaining > 0) {
                    val count = responseInput.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                    if (count < 0) throw IOException("对端回执被截断")
                    remaining -= count
                }
            }
            session.active()
            notify { onDone(name, true, "已送达 ${peer.name}", false) }
            return true
        } catch (failure: Exception) {
            val message = if (session.alive.get()) "发送失败：${failure.message}" else "服务已停止，发送已取消"
            notify { onDone(name, false, message, false) }
            error(message)
            return false
        } finally {
            socket?.let { session.sockets.remove(it); runCatching { it.close() } }
            staged?.let { runCatching { Files.deleteIfExists(it.toPath()) }.onFailure { error("无法清理发送缓存：${it.message}") } }
        }
    }

    private fun scan(file: File) { runCatching { config.scanMedia(file) }.onFailure { error("文件已保存，媒体索引失败：${it.message}") } }

    private fun noteClient(ip: String, ua: String?) {
        if (ua.isNullOrBlank() || ua.contains("XingRui-Manager", true)) return
        val key = "browser:$ip"
        val now = System.currentTimeMillis()
        var changed = false
        synchronized(peerLock) {
            val old = knownPeers[key]
            if (old == null) { knownPeers[key] = Seen(WifiTransfer.Peer(TransferProtocol.friendly(ua), ip, 0, true), now); changed = true }
            else old.time = now
        }
        if (changed) notify { onPeers(peers()) }
    }

    private fun rememberNative(name: String, ip: String, port: Int) {
        val key = "native:$ip:$port"
        var changed = false
        synchronized(peerLock) {
            val old = knownPeers[key]
            if (old == null || old.peer.name != name) {
                knownPeers[key] = Seen(WifiTransfer.Peer(name, ip, port), System.currentTimeMillis()); changed = true
            } else old.time = System.currentTimeMillis()
        }
        if (changed) notify { onPeers(peers()) }
    }

    private fun beacon(session: Session) {
        if (!session.alive.get()) return
        try {
            val safeName = config.name.replace(':', '-').replace('\n', ' ').take(100)
            val bytes = "XINGRUI_DISCOVER:$safeName:${session.server.localPort}".toByteArray()
            session.udp.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName("255.255.255.255"),
                if (config.discoverPort == 0) session.udp.localPort else config.discoverPort))
        } catch (failure: Exception) {
            if (session.alive.get()) error("设备广播失败：${failure.message}")
        }
        val now = System.currentTimeMillis()
        val expired = synchronized(peerLock) {
            val size = knownPeers.size
            knownPeers.entries.removeAll { now - it.value.time > if (it.value.peer.browser) 180_000L else 30_000L }
            size != knownPeers.size
        }
        if (expired) notify { onPeers(peers()) }
    }

    private fun discoverLoop(session: Session) {
        try {
            val buffer = ByteArray(2048)
            while (session.alive.get()) {
                val packet = DatagramPacket(buffer, buffer.size)
                session.udp.receive(packet)
                val message = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                val prefix = when {
                    message.startsWith("XINGRUI_DISCOVER:") -> "XINGRUI_DISCOVER:"
                    message.startsWith("XINGRUI_HERE:") -> "XINGRUI_HERE:"
                    else -> continue
                }
                val body = message.removePrefix(prefix)
                val split = body.lastIndexOf(':')
                if (split <= 0) continue
                val name = body.substring(0, split).take(100).filter { it >= ' ' }
                val port = body.substring(split + 1).trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: continue
                val ip = packet.address.hostAddress ?: continue
                val ours = ip in TransferProtocol.localAddresses() || packet.address.isLoopbackAddress
                if (ours && port == session.server.localPort) continue
                rememberNative(name, ip, port)
                if (prefix == "XINGRUI_DISCOVER:") {
                    val bytes = "XINGRUI_HERE:${config.name.replace(':', '-').take(100)}:${session.server.localPort}".toByteArray()
                    session.udp.send(DatagramPacket(bytes, bytes.size, packet.address, packet.port))
                }
            }
        } catch (failure: Exception) {
            if (session.alive.get()) { error("设备发现服务意外停止：${failure.message}"); stop() }
        }
    }

    private fun listJson(): String = store.entries().joinToString(prefix = "[", postfix = "]") { file ->
        buildString {
            append("{\"name\":${TransferProtocol.json(file.name)},\"size\":${file.size},\"sizeText\":${TransferProtocol.json(TransferProtocol.size(file.size))},")
            append("\"time\":${file.time},\"from\":${TransferProtocol.json(file.from)},\"dev\":${TransferProtocol.json(file.dev)},\"devName\":${TransferProtocol.json(file.devName)},\"path\":${TransferProtocol.json(file.path)}")
            if (file.uploading) append(",\"uploading\":true,\"upTotal\":${file.upTotal},\"upTotalText\":${TransferProtocol.json(TransferProtocol.size(file.upTotal))},\"upDone\":${file.upDone}")
            append('}')
        }
    }

    private fun manifestJson(): String = "{\"name\":${TransferProtocol.json("星瑞管家互传 · ${config.name}")}," +
        "\"short_name\":\"星瑞互传\",\"start_url\":\"/\",\"scope\":\"/\",\"display\":\"standalone\",\"background_color\":\"#05070c\"," +
        "\"theme_color\":\"#05070c\",\"icons\":[{\"src\":\"/icon.png\",\"sizes\":\"512x512\",\"type\":\"image/png\"}]}"

    companion object {
        private val threadIds = AtomicInteger()
        private fun threadFactory(prefix: String): ThreadFactory = ThreadFactory { runnable ->
            Thread(runnable, "$prefix-${threadIds.incrementAndGet()}").apply { isDaemon = true }
        }
    }
}
