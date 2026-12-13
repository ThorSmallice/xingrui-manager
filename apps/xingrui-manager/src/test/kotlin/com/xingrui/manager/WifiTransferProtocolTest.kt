package com.xingrui.manager

import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real loopback protocol tests: no Android device, external network, or head-unit writes. */
class WifiTransferProtocolTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun engine(root: File = temporary.newFolder()): TransferEngine = TransferEngine(
        TransferConfiguration(root, temporary.newFolder(), "星瑞-Test", "JVM", "native-test-id",
            httpPort = 0, discoverPort = 0,
            web = { "<html>{{NAME}} {{IP}}:{{PORT}}</html>".toByteArray() },
            icon = { byteArrayOf(1, 2, 3) }, source = { "zip-source".toByteArray() },
            license = { "GNU AFFERO GENERAL PUBLIC LICENSE".toByteArray() }),
    )

    private data class Reply(val code: Int, val headers: Map<String, String>, val body: ByteArray) {
        val text: String get() = body.toString(Charsets.UTF_8)
    }

    private fun response(socket: Socket, headOnly: Boolean = false): Reply {
        val input = socket.getInputStream().buffered()
        val status = TransferProtocol.readLine(input) ?: error("No HTTP response")
        val headers = linkedMapOf<String, String>()
        while (true) {
            val line = TransferProtocol.readLine(input) ?: error("Truncated headers")
            if (line.isEmpty()) break
            headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
        }
        val length = if (headOnly) 0 else headers["content-length"]?.toInt() ?: 0
        val body = ByteArrayOutputStream()
        repeat(length) { body.write(input.read().also { assertTrue("Truncated body", it >= 0) }) }
        return Reply(status.split(' ')[1].toInt(), headers, body.toByteArray())
    }

    private fun request(engine: TransferEngine, method: String, path: String,
                        headers: Map<String, String> = emptyMap(), body: ByteArray = byteArrayOf()): Reply =
        Socket("127.0.0.1", engine.boundHttpPort).use { socket ->
            socket.soTimeout = 3000
            val head = buildString {
                append("$method $path HTTP/1.1\r\n")
                if (headers.keys.none { it.equals("Host", true) }) append("Host: localhost\r\n")
                headers.forEach { (name, value) -> append("$name: $value\r\n") }
                append("Connection: close\r\n\r\n")
            }
            socket.getOutputStream().apply { write(head.toByteArray()); write(body); flush() }
            response(socket, method == "HEAD")
        }

    private fun upload(engine: TransferEngine, name: String, bytes: ByteArray, dev: String = "phone-1"): Reply =
        request(engine, "POST", "/upload?name=${TransferProtocol.encode(name)}",
            mapOf("Content-Length" to bytes.size.toString(), "X-Device" to dev,
                "User-Agent" to "Mozilla iPhone Safari"), bytes)

    private fun commit(store: TransferStore, name: String, origin: TransferOrigin, bytes: ByteArray = "data".toByteArray()): File {
        val pending = store.begin(name, bytes.size.toLong(), origin)
        pending.output.write(bytes)
        pending.done.set(bytes.size.toLong())
        return store.commit(pending)
    }

    @Test fun queryDecodesOnceAndPreservesLiteralPlusPercentAndUnicode() {
        val name = "图 片+100%.jpg"
        assertEquals(name, TransferProtocol.query("/upload?name=${TransferProtocol.encode(name)}", "name"))
        assertEquals("%2e%2e%2fsecret", TransferProtocol.query("/upload?name=%252e%252e%252fsecret", "name"))
        assertEquals("a+b", TransferProtocol.query("/upload?name=a%2Bb", "name"))
        assertThrows(TransferHttpException::class.java) { TransferProtocol.query("/upload?name=%ZZ", "name") }
        assertTrue(TransferProtocol.json("quote\"\n\t\\").contains("\\\"\\n\\t\\\\"))
        assertFalse(TransferProtocol.asciiName("bad\r\n中文.jpg").contains('\n'))
    }

    @Test fun invalidUploadNamesCannotEscapeOrOverwriteMetadata() {
        listOf("../secret", "..\\secret", "/absolute", "x/y", "x\\y", ".", "..", "a\u0000b",
            "bad\r\nname", "_origin.txt", "_origin.json", ".xr-upload-x", "a:b", "%2e%2e%2fsecret").forEach { name ->
            assertThrows("must reject $name", TransferHttpException::class.java) { TransferProtocol.safeName(name) }
        }
    }

    @Test fun rangeSupportsClosedOpenSuffixAndRejectsInvalidRequests() {
        assertEquals(TransferProtocol.ByteRange(2, 5), TransferProtocol.byteRange("bytes=2-5", 10))
        assertEquals(TransferProtocol.ByteRange(2, 9), TransferProtocol.byteRange("bytes=2-", 10))
        assertEquals(TransferProtocol.ByteRange(7, 9), TransferProtocol.byteRange("bytes=-3", 10))
        assertEquals(TransferProtocol.ByteRange(0, 9), TransferProtocol.byteRange("bytes=-100", 10))
        assertEquals(TransferProtocol.ByteRange(0, 9), TransferProtocol.byteRange("bytes=0-999", 10))
        assertNull(TransferProtocol.byteRange(null, 0))
        listOf("bytes=", "bytes=-0", "bytes=10-", "bytes=5-2", "bytes=1-2,4-5", "bytes=+1-3",
            "items=1-2", "bytes=999999999999999999999-", "bytes=-").forEach { range ->
            assertEquals(416, assertThrows(TransferHttpException::class.java) {
                TransferProtocol.byteRange(range, 10)
            }.status)
        }
        assertThrows(TransferHttpException::class.java) { TransferProtocol.byteRange("bytes=0-", 0) }
    }

    @Test fun knownMediaAndApkMimeTypesRemainCompatible() {
        assertEquals("image/jpeg", TransferProtocol.mimeOf("FILE.JPEG"))
        assertEquals("image/heic", TransferProtocol.mimeOf("x.heif"))
        assertEquals("video/quicktime", TransferProtocol.mimeOf("x.mov"))
        assertEquals("video/mp4", TransferProtocol.mimeOf("x.m4v"))
        assertEquals("application/vnd.android.package-archive", TransferProtocol.mimeOf("x.apk"))
        assertEquals("application/octet-stream", TransferProtocol.mimeOf("x.unknown"))
    }

    @Test fun storeRestrictsCanonicalPathsAndSiblingPrefixes() {
        val root = temporary.newFolder("share")
        val sibling = temporary.newFolder("share-extra")
        val store = TransferStore(root)
        val file = commit(store, "ok.txt", TransferOrigin("iphone", "phone-1", "iPhone"))
        File(sibling, "secret.txt").writeText("secret")
        assertEquals(file.canonicalFile, store.readable(file.absolutePath))
        listOf(File(sibling, "secret.txt").absolutePath,
            root.absolutePath + "/../share-extra/secret.txt", "ok.txt",
            root.absolutePath + "/sub/../ok.txt", File(root, "_origin.txt").absolutePath).forEach { path ->
            assertThrows("must reject $path", TransferHttpException::class.java) { store.readable(path) }
        }
        assertTrue(File(sibling, "secret.txt").exists())
    }

    @Test fun symlinkFilesAndSymlinkShareRootAreRejected() {
        val root = temporary.newFolder()
        val outside = temporary.newFile()
        outside.writeText("outside")
        val link = File(root, "link.txt")
        try { Files.createSymbolicLink(link.toPath(), outside.toPath()) }
        catch (error: Exception) { assumeNoException("Host cannot create symlinks", error) }
        val store = TransferStore(root)
        assertThrows(TransferHttpException::class.java) { store.readable(link.absolutePath) }
        assertThrows(TransferHttpException::class.java) { store.delete(link.absolutePath) }
        assertTrue(store.entries().isEmpty())
        val rootLink = File(temporary.root, "root-link")
        Files.createSymbolicLink(rootLink.toPath(), root.toPath())
        assertThrows(TransferHttpException::class.java) { TransferStore(rootLink).prepare() }
        assertEquals("outside", outside.readText())
    }

    @Test fun originsPersistAtomicCopiesAndCleanupPreservesUploadsAndUnknownFiles() {
        val root = temporary.newFolder()
        val store = TransferStore(root)
        val received = commit(store, "同名+图.jpg", TransferOrigin("iphone", "d-one", "iPhone · Safari"))
        val copied = commit(store, "copy.bin", TransferOrigin("device", "local-device", "星瑞"))
        File(root, "unknown.bin").writeText("external")
        val reloaded = TransferStore(root)
        val files = reloaded.entries()
        val entry = files.single { it.name == received.name }
        assertEquals("iphone", entry.from)
        assertEquals("d-one", entry.dev)
        assertEquals("iPhone · Safari", entry.devName)
        assertEquals(1, reloaded.publishedCount())
        assertEquals(1, reloaded.clearPublished())
        assertFalse(copied.exists())
        assertTrue(received.exists())
        assertTrue(File(root, "unknown.bin").exists())
        assertTrue(File(root, "_origin.txt").exists())
        assertFalse(root.listFiles().orEmpty().any { it.name.startsWith(".xr-") })
    }

    @Test fun legacyOriginJsonMigratesWithoutLosingBrowserSources() {
        val root = temporary.newFolder()
        File(root, "photo.jpg").writeText("photo")
        File(root, "copy.txt").writeText("copy")
        File(root, "_origin.json").writeText("{\"photo.jpg\":\"iphone\",\"copy.txt\":\"device\"}")
        val store = TransferStore(root)
        assertEquals("iphone", store.entries().single { it.name == "photo.jpg" }.from)
        assertEquals(1, store.publishedCount())
        assertTrue(File(root, "_origin.txt").exists())
        assertFalse(File(root, "_origin.json").exists())
    }

    @Test fun reservedUniqueNamesAndAbortNeverLeavePartials() {
        val root = temporary.newFolder()
        val store = TransferStore(root)
        val a = store.begin("same.mp4", 10, TransferOrigin("iphone"))
        val b = store.begin("same.mp4", 10, TransferOrigin("iphone"))
        assertEquals("same.mp4", a.file.name)
        assertEquals("same(1).mp4", b.file.name)
        a.output.write(byteArrayOf(1, 2, 3)); a.done.set(3)
        val entry = store.entries().single { it.name == a.file.name }
        assertTrue(entry.uploading)
        assertEquals(3L, entry.upDone)
        assertEquals(409, assertThrows(TransferHttpException::class.java) { store.readable(a.file.absolutePath) }.status)
        assertThrows(IOException::class.java) { store.commit(a) }
        store.abort(a)
        store.cancelPending()
        assertTrue(store.entries().isEmpty())
        assertFalse(root.listFiles().orEmpty().any { it.name.startsWith(".xr-upload-") })
    }

    @Test fun browserUploadListRangeHeadDownloadDeleteAndAssetsWork() {
        val root = temporary.newFolder()
        engine(root).use { service ->
            service.start(); assertTrue(service.isRunning())
            assertEquals(200, request(service, "GET", "/").code)
            assertTrue(request(service, "GET", "/").text.contains("星瑞-Test"))
            assertTrue(request(service, "GET", "/info").text.contains("native-test-id"))
            assertEquals("image/png", request(service, "GET", "/icon.png").headers["content-type"])
            assertTrue(request(service, "GET", "/manifest.json").text.contains("standalone"))
            assertEquals("zip-source", request(service, "GET", "/source.zip").text)
            assertEquals("application/zip", request(service, "GET", "/source.zip").headers["content-type"])
            assertTrue(request(service, "GET", "/source.zip").headers["content-disposition"]!!.contains("xingrui-manager-source.zip"))
            assertTrue(request(service, "GET", "/license").text.contains("AFFERO"))
            val content = "0123456789".toByteArray()
            val name = "图+片 100%.mp4"
            assertEquals(200, upload(service, name, content).code)
            assertEquals(200, upload(service, name, content, "phone-2").code)
            val list = request(service, "GET", "/list").text
            assertTrue(list.contains("\"dev\":\"phone-1\""))
            assertTrue(list.contains("\"dev\":\"phone-2\""))
            assertTrue(list.contains("\"devName\":\"iPhone · Safari\""))
            assertTrue(File(root, "图+片 100%(1).mp4").exists())
            val path = "/file?path=${TransferProtocol.encode(File(root, name).absolutePath)}"
            val download = request(service, "GET", path)
            assertArrayEquals(content, download.body)
            assertTrue(download.headers["content-disposition"]!!.startsWith("inline;"))
            assertEquals("video/mp4", download.headers["content-type"])
            assertTrue(request(service, "GET", "$path&dl=1").headers["content-disposition"]!!.startsWith("attachment;"))
            val range = request(service, "GET", path, mapOf("Range" to "bytes=2-5"))
            assertEquals(206, range.code)
            assertEquals("2345", range.text)
            assertEquals("bytes 2-5/10", range.headers["content-range"])
            assertEquals("789", request(service, "GET", path, mapOf("Range" to "bytes=-3")).text)
            val invalid = request(service, "GET", path, mapOf("Range" to "bytes=100-200"))
            assertEquals(416, invalid.code)
            assertEquals("bytes */10", invalid.headers["content-range"])
            val head = request(service, "HEAD", path)
            assertEquals("10", head.headers["content-length"])
            assertTrue(head.body.isEmpty())
            val delete = "/delete?path=${TransferProtocol.encode(File(root, name).absolutePath)}"
            assertEquals(405, request(service, "GET", delete).code)
            assertEquals(403, request(service, "DELETE", delete, mapOf("Origin" to "https://untrusted.example")).code)
            assertTrue(File(root, name).exists())
            assertEquals("OK", request(service, "DELETE", delete, mapOf("Origin" to "http://localhost")).text)
            assertEquals(404, request(service, "GET", path).code)
        }
    }

    @Test fun traversalDoubleEncodingMissingLengthAndWrongMethodsFailHttp() {
        engine().use { service ->
            service.start()
            assertEquals(400, request(service, "POST", "/upload?name=..%2Fsecret", mapOf("Content-Length" to "0")).code)
            assertEquals(400, request(service, "POST", "/upload?name=%252e%252e%252fsecret", mapOf("Content-Length" to "0")).code)
            assertEquals(411, request(service, "POST", "/upload?name=test").code)
            assertEquals(400, request(service, "POST", "/upload?name=test", mapOf("Content-Length" to "-1")).code)
            assertEquals(400, request(service, "POST", "/upload?name=test", mapOf("Transfer-Encoding" to "chunked")).code)
            assertEquals(405, request(service, "POST", "/list").code)
            assertEquals(405, request(service, "GET", "/upload").code)
            assertEquals(403, request(service, "GET", "/file?path=${TransferProtocol.encode(File(temporary.root, "outside").absolutePath)}").code)
            assertEquals(403, request(service, "DELETE", "/delete?path=${TransferProtocol.encode(File(temporary.root, "outside").absolutePath)}").code)
            assertEquals(404, request(service, "GET", "/list-accidental-prefix").code)
        }
    }

    @Test fun crossSiteUploadAndDnsRebindingDoNotWriteSharedFiles() {
        val root = temporary.newFolder()
        engine(root).use { service ->
            service.start()
            assertEquals(403, request(service, "POST", "/upload?name=blocked.bin",
                mapOf("Content-Length" to "3", "Origin" to "https://other.example"), "bad".toByteArray()).code)
            assertEquals(403, request(service, "GET", "/list", mapOf("Host" to "attacker.example")).code)
            assertEquals(403, request(service, "POST", "/upload?name=blocked.bin",
                mapOf("Host" to "attacker.example", "Origin" to "http://attacker.example", "Content-Length" to "0")).code)
            assertFalse(File(root, "blocked.bin").exists())
            assertEquals(200, upload(service, "native.txt", "ok".toByteArray()).code)
        }
    }

    @Test fun interruptedAndZeroByteUploadsHaveCorrectCommitBehavior() {
        val root = temporary.newFolder()
        engine(root).use { service ->
            service.start()
            Socket("127.0.0.1", service.boundHttpPort).use { socket ->
                socket.soTimeout = 3000
                socket.getOutputStream().write(("POST /upload?name=partial.bin HTTP/1.1\r\nHost: localhost\r\n" +
                    "Content-Length: 100\r\n\r\nabc").toByteArray())
                socket.shutdownOutput()
                assertEquals(500, response(socket).code)
            }
            assertFalse(File(root, "partial.bin").exists())
            assertFalse(root.listFiles().orEmpty().any { it.name.startsWith(".xr-upload-") })
            assertEquals("[]", request(service, "GET", "/list").text)
            assertEquals(200, upload(service, "empty.bin", byteArrayOf()).code)
            assertTrue(File(root, "empty.bin").isFile)
            assertEquals(0L, File(root, "empty.bin").length())
        }
    }

    @Test fun nativeSendRequiresReceiptAndPreservesIdentityAndUnknownLengthStreams() {
        val source = temporary.newFile()
        val payload = ByteArray(180_000) { (it % 251).toByte() }
        source.writeBytes(payload)
        val receiveRoot = temporary.newFolder()
        engine().use { sender ->
            engine(receiveRoot).use { receiver ->
                sender.start(); receiver.start()
                val peer = WifiTransfer.Peer("receiver", "127.0.0.1", receiver.boundHttpPort)
                assertTrue(sender.sendBlocking({ TransferSource.fromFile(source) }, peer))
                assertArrayEquals(payload, File(receiveRoot, source.name).readBytes())
                assertTrue(request(receiver, "GET", "/list").text.contains("native-test-id"))
                assertTrue(sender.sendBlocking({ TransferSource("unknown.bin", null) { ByteArrayInputStream(payload) } }, peer))
                assertArrayEquals(payload, File(receiveRoot, "unknown.bin").readBytes())
                assertTrue(sender.config.cacheDir.listFiles().orEmpty().isEmpty())
                assertFalse(sender.sendBlocking({ TransferSource.fromFile(source) }, WifiTransfer.Peer("browser", "127.0.0.1", 0, true)))
            }
        }
    }

    @Test fun sendDoesNotTreatTimeoutOrTruncatedReceiptAsSuccess() {
        engine().use { sender ->
            sender.start()
            ServerSocket(0).use { fake ->
                val task = Executors.newSingleThreadExecutor()
                try {
                    val peerTask = task.submit {
                        fake.accept().use { socket ->
                            socket.soTimeout = 3000
                            val input = socket.getInputStream().buffered()
                            var length = 0
                            while (true) {
                                val line = TransferProtocol.readLine(input) ?: break
                                if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toInt()
                                if (line.isEmpty()) break
                            }
                            repeat(length) { input.read() }
                            socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nno".toByteArray())
                        }
                    }
                    assertFalse(sender.sendBlocking({ TransferSource("one.bin", 3) { ByteArrayInputStream(byteArrayOf(1, 2, 3)) } },
                        WifiTransfer.Peer("bad-receipt", "127.0.0.1", fake.localPort)))
                    peerTask.get(3, TimeUnit.SECONDS)
                } finally { task.shutdownNow() }
            }
        }
    }

    @Test fun udpDiscoveryKeepsNativeAndBrowserPeersDistinct() {
        engine().use { service ->
            val discovered = CountDownLatch(1)
            service.setListener(object : EmptyListener() {
                override fun onPeers(peers: List<WifiTransfer.Peer>) {
                    if (peers.any { !it.browser && it.name == "Native-phone" }) discovered.countDown()
                }
            })
            service.start()
            DatagramSocket().use { udp ->
                udp.soTimeout = 3000
                val bytes = "XINGRUI_DISCOVER:Native-phone:44555".toByteArray()
                udp.send(DatagramPacket(bytes, bytes.size, InetAddress.getLoopbackAddress(), service.boundDiscoverPort))
                val packet = DatagramPacket(ByteArray(1024), 1024)
                udp.receive(packet)
                assertTrue(String(packet.data, 0, packet.length).startsWith("XINGRUI_HERE:星瑞-Test:"))
                assertTrue(discovered.await(3, TimeUnit.SECONDS))
            }
            request(service, "GET", "/info", mapOf("User-Agent" to "Mozilla iPhone Safari"))
            assertEquals(2, service.peers().size)
            assertTrue(service.peers().any { it.browser })
            assertTrue(service.peers().any { !it.browser && it.port == 44555 })
        }
    }

    @Test fun stopClosesSseAndActiveUploadsThenRestartServesAgain() {
        val root = temporary.newFolder()
        engine(root).use { service ->
            val progress = CountDownLatch(1)
            service.setListener(object : EmptyListener() {
                override fun onProgress(name: String, done: Long, total: Long, incoming: Boolean) {
                    if (incoming && name == "blocked.bin") progress.countDown()
                }
            })
            service.start()
            val oldHttpPort = service.boundHttpPort
            val oldUdpPort = service.boundDiscoverPort
            Socket("127.0.0.1", oldHttpPort).use { events ->
                events.soTimeout = 3000
                events.getOutputStream().write("GET /events HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray())
                val sseInput = events.getInputStream().buffered()
                assertTrue(TransferProtocol.readLine(sseInput)!!.contains("200"))
                while (!TransferProtocol.readLine(sseInput).isNullOrEmpty()) { /* SSE headers */ }
                assertEquals("retry: 2000", TransferProtocol.readLine(sseInput))
                assertEquals("", TransferProtocol.readLine(sseInput))
                assertEquals("data: {\"type\":\"list\"}", TransferProtocol.readLine(sseInput))
                assertEquals("", TransferProtocol.readLine(sseInput))
                Socket("127.0.0.1", oldHttpPort).use { upload ->
                    upload.soTimeout = 3000
                    upload.getOutputStream().write("POST /upload?name=blocked.bin HTTP/1.1\r\nHost: localhost\r\nContent-Length: 100000\r\n\r\nabc".toByteArray())
                    assertTrue(progress.await(3, TimeUnit.SECONDS))
                    service.stop()
                    assertFalse(service.isRunning())
                    assertTrue(service.peers().isEmpty())
                    // Pending list notifications may be buffered, but EOF must follow without a heartbeat wait.
                    try { while (sseInput.read() >= 0) { } } catch (_: SocketException) { }
                    try { assertEquals(-1, upload.getInputStream().read()) } catch (_: SocketException) { }
                }
            }
            assertFalse(File(root, "blocked.bin").exists())
            assertFalse(root.listFiles().orEmpty().any { it.name.startsWith(".xr-upload-") })
            ServerSocket(oldHttpPort).use { assertTrue(it.isBound) }
            DatagramSocket(oldUdpPort).use { assertTrue(it.isBound) }
            service.start()
            assertTrue(service.isRunning())
            assertEquals(200, request(service, "GET", "/info").code)
            assertEquals(200, upload(service, "after-restart.txt", "ok".toByteArray()).code)
            assertEquals("ok", File(root, "after-restart.txt").readText())
        }
    }

    @Test fun bindFailuresAreVisibleAndDoNotPretendServiceIsRunning() {
        ServerSocket(0).use { reserved ->
            val root = temporary.newFolder()
            val service = TransferEngine(TransferConfiguration(root, temporary.newFolder(), "test", "jvm", "id",
                reserved.localPort, 0, web = { byteArrayOf() }, icon = { byteArrayOf() }))
            service.use {
                val failed = CountDownLatch(1)
                it.setListener(object : EmptyListener() { override fun onError(message: String) { failed.countDown() } })
                it.start()
                assertFalse(it.isRunning())
                assertNotNull(it.lastError)
                assertTrue(failed.await(1, TimeUnit.SECONDS))
            }
        }
    }

    private open class EmptyListener : WifiTransfer.Listener {
        override fun onPeers(peers: List<WifiTransfer.Peer>) {}
        override fun onReceive(name: String, size: Long) {}
        override fun onProgress(name: String, done: Long, total: Long, incoming: Boolean) {}
        override fun onDone(name: String, ok: Boolean, msg: String, incoming: Boolean) {}
    }
}
