package com.xingrui.manager

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Exact read-only argv allowlist. User text is never passed through a shell. */
internal object DiagnosticCommands {
    private val fixed = setOf(
        "getprop", "getprop -T", "getprop ro.build.version.incremental", "getprop ro.product.name", "getprop ro.board.platform",
        "pm list packages -f -U", "pm list packages -3", "pm list features", "pm list libraries", "pm list users",
        "settings list global", "settings list secure", "settings list system", "df -k", "mount",
        "ls -al /storage", "ls -l /dev/block/by-name", "sm list-volumes all", "wm size", "wm density", "getevent -pl",
        "ip addr", "ip route", "ip neigh", "ss -tunap", "service list", "dumpsys -l", "cmd -l", "dumpsys car_service", "dumpsys sensorservice",
        "dumpsys activity services", "dumpsys activity", "dumpsys GeelyInputDispatcherService",
        "dumpsys package com.flyme.auto.keyserver", "dumpsys package com.geely.inputservice",
        "dumpsys package com.longhorn.dvr",
        "logcat -d -v threadtime", "dmesg",
        "dumpsys audio", "dumpsys media.audio_flinger", "dumpsys media.audio_policy", "dumpsys media_session", "dumpsys input",
        "ls -la /storage", "ls -la /mnt/media_rw", "ls -la /mnt/runtime/write"
    )
    private val property = Regex("cmd car_service property get (291504647|291504648|291504644|291504903|291504388|291504904|392168201|557872225|557872226|557872227|557872228|557872229|557872230|557872231|557872232|557872440|557872532|557872805|557872815|557938215) (0|1|2|4|8)")
    fun arguments(command: String): List<String>? =
        if (command in fixed || property.matches(command)) command.split(' ') else null
}

/** Read-only device diagnostics; all exports use registered user storage or this application's own directory. */
object Collector {
    const val PROFILE_QUICK = 0
    const val PROFILE_FULL = 1
    private const val CAP_8M = 8 * 1024 * 1024
    private const val CAP_24M = 24 * 1024 * 1024

    interface Listener {
        fun onStage(index: Int, total: Int, label: String, detail: String)
        fun onDone(ok: Boolean, dir: File?, zip: File?, message: String)
    }
    class Cmd {
        @JvmField var out = ""
        @JvmField var code = -1
        @JvmField var timeout = false
        @JvmField var truncated = false
    }
    class Result {
        @JvmField var ok = false
        @JvmField var dir: File? = null
        @JvmField var zip: File? = null
        @JvmField var message = ""
    }

    @JvmStatic fun pickTarget(context: Context): File {
        val volumes = Storage.volumes(context)
        val candidates = volumes.filter { it.removable }.map { it.root } +
            listOfNotNull(File(Environment.getExternalStorageDirectory(), "Download"), context.getExternalFilesDir(null), context.filesDir)
        return candidates.firstOrNull { canWrite(it) } ?: context.filesDir
    }

    @JvmStatic fun canWrite(dir: File?): Boolean {
        if (dir == null) return false
        var probe: File? = null
        return try {
            val safe = FileOps.ensureDirectory(dir)
            probe = FileOps.safeChild(safe, ".xr-probe-${java.util.UUID.randomUUID()}")
            FileOps.newOutput(probe).use { it.write(0); it.flush() }
            true
        } catch (_: Exception) { false }
        finally { probe?.let { FileOps.delete(it) } }
    }

    @JvmStatic fun targetLabel(context: Context, root: File?): String {
        if (root == null) return "未选择"
        val kind = when {
            FileOps.isInside(context.filesDir, root) -> "应用内部"
            FileOps.isInside(Environment.getExternalStorageDirectory(), root) -> "内部存储"
            else -> "外置卷"
        }
        val available = try { Storage.size(context, android.os.StatFs(root.path).availableBytes) + " 可用" }
            catch (_: Exception) { "空间未知" }
        return "$kind · ${root.name}（$available）"
    }

    /** Callbacks run on the named worker, not on the UI thread. */
    @JvmStatic fun start(context: Context, root: File?, profile: Int, listener: Listener?) {
        val app = context.applicationContext ?: context
        Thread({
            val result = collectSync(app, root, profile, listener)
            try { listener?.onDone(result.ok, result.dir, result.zip, result.message) } catch (_: Exception) { }
        }, "xingrui-collect").apply { isDaemon = true; start() }
    }

    private data class Stage(val name: String, val label: String, val detail: String, val content: () -> String)

    @JvmStatic fun collectSync(context: Context, root: File?, profile: Int, listener: Listener?): Result =
        runBlocking { collect(context, root, profile, listener) }

    internal suspend fun collect(context: Context, root: File?, profile: Int, listener: Listener?,
                                 wheelGuide: (suspend () -> String)? = null,
                                 dvrGuide: (suspend () -> String)? = null): Result {
        val result = Result()
        try {
            val full = profile == PROFILE_FULL
            val (dir, stamp) = runInterruptible(Dispatchers.IO) {
                Storage.configure(context)
                val selected = if (root != null && canWrite(root)) root else pickTarget(context)
                val parent = FileOps.ensureDirectory(selected)
                val time = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val directory = FileOps.unique(parent, "xingrui-dump-$time")
                FileOps.ensureDirectory(directory)
                directory to time
            }
            result.dir = dir
            val stages = mutableListOf(
                Stage("00-summary.txt", "读取设备身份", "Build / 权限状态 / 目标目录") { summary(context, dir, full) },
                Stage("01-getprop.txt", "抓取系统属性", "getprop") { record("getprop") },
                Stage("02-packages.txt", "枚举已安装应用", "包名 / features / libraries") {
                    records("pm list packages -f -U", "pm list packages -3", "pm list features", "pm list libraries", "pm list users")
                },
                Stage("03-package-details.csv", "导出应用清单", "PackageManager 元数据；不读取应用私有数据") { packageCsv(context) },
                Stage("04-permissions-xml.txt", "收集权限声明", "系统公开权限 XML；只读") { permissionsXml() },
                Stage("05-settings.txt", "导出系统设置", "settings list；无 put/delete") {
                    records("settings list global", "settings list secure", "settings list system")
                },
                Stage("06-storage.txt", "读取存储与分区", "df / mount（仅列出） / sm list-volumes") {
                    records("df -k", "mount", "ls -al /storage", "sm list-volumes all", "ls -l /dev/block/by-name")
                },
                Stage("07-hardware.txt", "读取硬件信息", "/proc 元数据 / SoC 型号") {
                    listOf("/proc/cpuinfo", "/proc/meminfo", "/proc/version", "/proc/cmdline", "/sys/devices/soc0/machine")
                        .joinToString("\n") { "### $it\n${readFile(File(it), CAP_8M)}" }
                },
                Stage("08-display-input.txt", "读取显示与输入", "wm size / density / getevent -pl") {
                    records("wm size", "wm density", "getevent -pl")
                },
                Stage("09-network.txt", "读取网络状态", "ip addr / ip route") { records("ip addr", "ip route") }
            )
            if (full) stages += listOf(
                Stage("10-services.txt", "枚举系统服务", "service list / dumpsys -l / cmd -l") {
                    records("service list", "dumpsys -l", "cmd -l")
                },
                Stage("11-car-service.txt", "读取车辆接口声明", "dumpsys car_service / sensorservice；行驶数据只读") {
                    records("dumpsys car_service", "dumpsys sensorservice")
                },
                Stage("12-activities.txt", "导出运行服务", "dumpsys activity services / activity") {
                    records("dumpsys activity services", "dumpsys activity")
                },
                Stage("13-props-typed.txt", "导出属性类型", "getprop -T") { record("getprop -T") },
                Stage("14-logcat.txt", "抓取系统日志", "logcat -d；权限不足会保留错误证据") { record("logcat -d -v threadtime", 25_000, CAP_24M) },
                Stage("15-dmesg.txt", "读取内核日志", "dmesg；不请求 root") { record("dmesg") },
                Stage("16-volumes.txt", "枚举可移动卷", "挂载列表 / 存储卷元数据") {
                    records("sm list-volumes all", "ls -la /storage", "ls -la /mnt/media_rw", "ls -la /mnt/runtime/write") +
                        "\n### /proc/mounts (storage/vold/mmc)\n" + readFile(File("/proc/mounts"), CAP_8M).lineSequence()
                            .filter { line -> listOf("media_rw", "/storage", "vold", "mmcblk").any { it in line } }.joinToString("\n") +
                        "\n### Android StorageVolume\n" + Storage.volumes(context).joinToString("\n") {
                            "${it.label}: ${it.root.path}, removable=${it.removable}, readable=${it.readable}"
                        }
                },
                Stage("17-dvr.txt", "连接并查看行车记录仪录像", "用户查看一段已录制视频后，记录网络 / 连接 / DVR 日志和候选目录；不读取录像内容") { "" },
                Stage("18-display-capabilities.txt", "盘点车机显示与硬件能力", "屏幕模式 / 编解码器 / Wi-Fi、USB / PiP、多窗口") { HeadUnitDiagnostics.capabilities(context) },
                Stage("19-audio-input.txt", "诊断车机音频路由与媒体按键", "音频焦点 / 活动流分类 / 输入设备映射；不录制音频或按键事件") { HeadUnitDiagnostics.audioAndInput(context) }
            )
            val wheelFiles = if (full) listOf(WheelCaptureSession.REPORT_NAME) else emptyList()
            val postGuide = if (full) listOf(
                "21-headunit-wheel-state.txt" to { HeadUnitDiagnostics.flymeWheelState() },
                "22-audio-input-after-guide.txt" to { HeadUnitDiagnostics.audioAndInput(context) },
            ) else emptyList()
            val total = stages.size + wheelFiles.size + postGuide.size + 1
            for ((index, stage) in stages.withIndex()) {
                val dvrGuideNote = if (full && stage.name == "17-dvr.txt") {
                    try { listener?.onStage(index, total, stage.label, stage.detail) } catch (_: Exception) { }
                    dvrGuide?.invoke() ?: "未提供前台交互引导（后台采集）"
                } else null
                runInterruptible(Dispatchers.IO) {
                    if (dvrGuideNote == null) try { listener?.onStage(index, total, stage.label, stage.detail) } catch (_: Exception) { }
                    val content = if (dvrGuideNote != null) dvrReport(context, dvrGuideNote) else stage.content()
                    write(dir, stage.name, content)
                }
            }
            if (full) {
                try { listener?.onStage(stages.size, total, "引导采集方向盘按键", "请在驻车时按弹窗依次操作；可重试、跳过或结束") } catch (_: Exception) { }
                val report = wheelGuide?.invoke() ?: WheelCaptureSession.unavailable(WheelFinishReason.NO_UI)
                runInterruptible(Dispatchers.IO) { write(dir, WheelCaptureSession.REPORT_NAME, report) }
            }
            for ((offset, file) in postGuide.withIndex()) {
                try { listener?.onStage(stages.size + 1 + offset, stages.size + wheelFiles.size + postGuide.size + 1,
                    if (offset == 0) "读取Flyme方向盘服务" else "复查音频通话状态", file.first) } catch (_: Exception) { }
                runInterruptible(Dispatchers.IO) { write(dir, file.first, file.second()) }
            }
            val names = stages.map { it.name } + wheelFiles + postGuide.map { it.first }
            val manifest = "采集时间: $stamp\n档位: ${if (full) "FULL" else "QUICK"}\n" +
                "目标目录: ${dir.path}\n文件数: ${names.size}\n" +
                "只读边界: 不改系统设置、不写分区、不读应用私有数据、不录制音视频、不读签名私钥、不写车辆属性。\n" +
                "按键采集: ${if (full) "前台引导只保存用户确认的五项有限元数据，并在引导后读取Flyme方向盘服务状态、车辆属性和筛选后的相关日志；不注入按键" else "快速档不监听或保存按键事件"}。\n" +
                names.joinToString("\n")
            runInterruptible(Dispatchers.IO) {
                write(dir, "manifest.txt", manifest)
                try { listener?.onStage(names.size, total, "打包诊断文件", dir.name) } catch (_: Exception) { }
                result.zip = zip(dir)
            }
            result.ok = true
            result.message = "采集完成：${names.size + 1} 个文件，已打包"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            result.message = "采集失败：${error.message ?: error.javaClass.simpleName}；已生成的明细保留在 ${result.dir?.path.orEmpty()}"
        }
        return result
    }

    private fun summary(context: Context, dir: File, full: Boolean): String = buildString {
        append("星瑞管家 · 只读车机信息采集\n====================\n")
        append("时间: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.CHINA).format(Date())}\n")
        append("档位: ${if (full) "FULL" else "QUICK"}\n目录: ${dir.path}\n")
        append("型号: ${Build.MODEL}\n品牌/厂商: ${Build.BRAND} / ${Build.MANUFACTURER}\n")
        append("设备: ${Build.DEVICE} / ${Build.PRODUCT}\n硬件: ${Build.HARDWARE} / ${Build.BOARD}\n")
        append("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
        append("Build 指纹: ${Build.FINGERPRINT}\n系统版本: ${Build.DISPLAY}\nABI: ${Build.SUPPORTED_ABIS.contentToString()}\n")
        append("应用 UID: ${android.os.Process.myUid()}\n应用版本: ${Apks.currentVersionCode(context)}\n")
        for (permission in listOf("WRITE_SECURE_SETTINGS", "DUMP", "READ_LOGS", "INSTALL_PACKAGES", "WRITE_MEDIA_STORAGE",
            "android.car.permission.CAR_SPEED", "android.car.permission.CAR_MILEAGE", "android.car.permission.CAR_ENERGY",
            "android.car.permission.CAR_TIRES", "android.car.permission.CAR_INFO", "android.car.permission.CAR_VENDOR_EXTENSION")) {
            val name = if (permission.startsWith("android.car.")) permission else "android.permission.$permission"
            append("$permission: ${if (granted(context, name)) "已授予" else "未授予"}\n")
        }
        if (Build.VERSION.SDK_INT >= 30) append("全部文件访问: ${Environment.isExternalStorageManager()}\n")
        append("安装方式: ${Apks.modeText(context)}\n")
        append("权限是否授予不用于推断平台签名。签名证书仅导出公开证书 SHA-256。\n")
        for (key in listOf("ro.build.version.incremental", "ro.product.name", "ro.board.platform"))
            append("$key = ${run("getprop $key", 4000, 4096).out.trim()}\n")
    }

    @Suppress("DEPRECATION")
    private fun packageCsv(context: Context): String = buildString {
        append("package,versionName,versionCode,uid,system,sharedUserId,targetSdk,signatureSha256,requestedPermissions\n")
        val packages = try {
            context.packageManager.getInstalledPackages(PackageManager.GET_PERMISSIONS or Apks.signatureFlags() or PackageManager.GET_META_DATA)
        } catch (error: Exception) { append("error,${csv(error.toString())}\n"); return@buildString }
        for (pkg in packages.sortedBy { it.packageName }) {
            val app = pkg.applicationInfo
            append(listOf(pkg.packageName, pkg.versionName.orEmpty(), packageVersionCode(pkg).toString(),
                (app?.uid ?: -1).toString(), if (app != null && AppSafetyPolicy.isSystem(app.flags)) "1" else "0",
                pkg.sharedUserId.orEmpty(), (app?.targetSdkVersion ?: -1).toString(),
                Apks.signers(pkg).joinToString(" "), pkg.requestedPermissions?.joinToString(" ").orEmpty())
                .joinToString(",") { csv(it) })
            append('\n')
        }
    }

    private fun permissionsXml(): String = buildString {
        for (root in listOf("/system/etc/permissions", "/vendor/etc/permissions", "/product/etc/permissions", "/odm/etc/permissions")) {
            val files = try { File(root).listFiles() } catch (_: SecurityException) { null } ?: continue
            for (file in files.sortedBy { it.name }) {
                if (length >= CAP_24M) { append("\n[权限 XML 总输出已达上限]\n"); return@buildString }
                if (!file.isFile || !file.name.endsWith(".xml", true)) continue
                append("\n===== ${file.path} =====\n${readFile(file, 2 * 1024 * 1024)}\n")
            }
        }
        if (isEmpty()) append("（无可读的公开权限 XML）\n")
    }

    private fun dvrReport(context: Context, guideNote: String): String = buildString {
        append("### 用户操作\n$guideNote\n")
        append("说明: 以下只读采集网络连接状态、应用元数据、日志及候选目录名称；不读取录像文件内容。\n")
        append(records("ip addr", "ip route", "ip neigh", "ss -tunap"))
        append(record("dumpsys package com.longhorn.dvr", 15_000, CAP_8M))
        append("\n### 播放后的卷和挂载状态\n")
        append(records("sm list-volumes all", "mount", "ls -la /storage"))
        fun filtered(command: String, terms: List<String>, last: Int = 1000): String {
            val cmd = run(command, 15_000, CAP_8M)
            return "### $command (exit=${cmd.code}, timeout=${cmd.timeout})\n" +
                cmd.out.lineSequence().filter { line -> terms.any { line.contains(it, true) } }.toList().takeLast(last).joinToString("\n") + "\n"
        }
        append(filtered("dumpsys car_service", listOf("dvr", "record")))
        append(filtered("pm list packages -f -U", listOf("dvr", "dash", "record", "camera", "tcam", "jica", "avm", "video")))
        append("\n### 疑似录像目录（只列目录项，不读取录像）\n")
        for (dir in Storage.dvrDirs(context)) {
            append("## ${dir.path}\n")
            val children = dir.listFiles()
            if (children == null) { append("（不可读）\n"); continue }
            append("共 ${children.size} 项\n")
            for (file in children.sortedBy { it.name }.take(50))
                append("${file.name}\t${if (file.isDirectory) "<DIR>" else Storage.size(context, file.length())}\t${Storage.time(file.lastModified())}\n")
            if (children.size > 50) append("…\n")
        }
        append(filtered("logcat -d -v threadtime", listOf(
            "dvr", "dashcam", "record", "longhorn", "wifimanager", "wificlientmodeimpl", "connectivityservice", "networkagent", "wlan"
        ), 500))
    }

    @JvmStatic fun granted(context: Context, permission: String): Boolean = try {
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) { false }

    /** Only commands accepted by DiagnosticCommands can execute; no shell, operators or interpolation. */
    @JvmStatic fun run(command: String, timeoutMs: Int, cap: Int): Cmd {
        val result = Cmd()
        val arguments = DiagnosticCommands.arguments(command)
        if (arguments == null) { result.out = "[已拒绝：不在只读诊断命令白名单]\n"; return result }
        val limit = cap.coerceIn(1, CAP_24M)
        val timeout = timeoutMs.coerceIn(1, 60_000)
        var process: Process? = null
        var reader: Thread? = null
        val output = ByteArrayOutputStream()
        try {
            val child = ProcessBuilder(arguments).redirectErrorStream(true).start()
            process = child
            val readWorker = Thread({
                val buffer = ByteArray(16_384)
                try {
                    child.inputStream.use { input ->
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            synchronized(output) {
                                val room = limit - output.size()
                                if (room < count) result.truncated = true
                                if (room > 0) output.write(buffer, 0, minOf(count, room))
                            }
                        }
                    }
                } catch (_: IOException) { }
            }, "xingrui-diagnostic-read").apply { isDaemon = true; start() }
            reader = readWorker
            val done = child.waitFor(timeout.toLong(), TimeUnit.MILLISECONDS)
            result.timeout = !done
            if (!done) child.destroyForcibly()
            readWorker.join(2_000)
            result.code = if (done) child.exitValue() else -1
            synchronized(output) { result.out = output.toString("UTF-8") }
            if (result.timeout) result.out += "\n[超时 ${timeout}ms]\n"
            if (result.truncated) result.out += "\n[输出超过 $limit 字节，已截断]\n"
            if (result.code != 0 && result.out.isBlank()) result.out = "[exit ${result.code}，无输出]\n"
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            result.out = "[诊断已取消]\n"
        } catch (error: Exception) { result.out = "[执行失败] $error\n" }
        finally {
            process?.destroy()
            try { process?.inputStream?.close() } catch (_: IOException) { }
            if (reader?.isAlive == true) reader.interrupt()
        }
        return result
    }

    private fun records(vararg commands: String): String = commands.joinToString("\n") { record(it) }
    private fun record(command: String, timeout: Int = 15_000, cap: Int = CAP_8M): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())
        val cmd = run(command, timeout, cap)
        return "### $command\n时间: $time\nexit=${cmd.code}, timeout=${cmd.timeout}, truncated=${cmd.truncated}\n${cmd.out}\n"
    }

    private fun readFile(file: File, cap: Int): String {
        if (!file.exists()) return "（不存在）\n"
        if (!file.canRead()) return "（不可读）\n"
        return try {
            file.inputStream().use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(16_384)
                while (output.size() < cap) {
                    val count = input.read(buffer, 0, minOf(buffer.size, cap - output.size()))
                    if (count < 0) break
                    if (count > 0) output.write(buffer, 0, count)
                }
                output.toString("UTF-8") + if (input.read() >= 0) "\n[文件已截断]\n" else ""
            }
        } catch (error: Exception) { "（读取失败：$error）\n" }
    }

    private fun write(dir: File, name: String, content: String) {
        FileOps.atomicWrite(FileOps.safeChild(dir, name)) { it.write(content.toByteArray(Charsets.UTF_8)) }
    }

    private fun zip(dir: File): File {
        val parent = dir.parentFile ?: throw IOException("诊断目录没有父目录")
        val destination = FileOps.safeChild(parent, dir.name + ".zip")
        FileOps.atomicWrite(destination) { output ->
            val nonClosing = object : java.io.FilterOutputStream(output) {
                override fun close() { flush() }
            }
            ZipOutputStream(nonClosing).use { zip ->
                zip.setLevel(6)
                for (file in (dir.listFiles() ?: throw IOException("无法读取诊断目录")).sortedBy { it.name }) {
                    val safe = FileOps.requireReadable(file, false)
                    if (!safe.isFile) continue
                    zip.putNextEntry(ZipEntry(safe.name))
                    safe.inputStream().use { FileOps.copyBytes(it, zip) }
                    zip.closeEntry()
                }
                zip.finish()
            }
        }
        return destination
    }

    private fun csv(value: String): String = if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' })
        "\"${value.replace("\"", "\"\"")}\"" else value

    @JvmStatic fun sizeOf(dir: File?): Long = try {
        dir?.listFiles()?.filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) }?.sumOf { it.length() } ?: 0L
    } catch (_: Exception) { 0L }
}
