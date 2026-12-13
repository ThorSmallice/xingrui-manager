package com.xingrui.manager

import android.app.ActivityManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.usb.UsbManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaCodecList
import android.media.MediaRecorder
import android.net.wifi.WifiManager
import android.os.Build
import android.util.DisplayMetrics
import java.io.File
import java.nio.file.Files
import java.util.Locale

/** Bounded, read-only head-unit diagnostics. No media/input payloads are read. */
internal object HeadUnitDiagnostics {
    private const val DUMP_CAP = 1024 * 1024
    private const val MAX_CODEC_ENTRIES = 160
    private const val MAX_REPORT_CHARS = 4 * 1024 * 1024
    private const val MAX_KEY_LAYOUT_CHARS = 256 * 1024

    private val mediaMetadataLine = Regex(
        "(?i)(metadata|android\\.media\\.metadata|\\btitle\\b|\\bartist\\b|\\balbum\\b|media.?uri|\\bqueue\\b|artwork|bitmap|display.?description|\\bextras\\b)"
    )
    private val relevantKeys = listOf(
        "MEDIA_PLAY_PAUSE", "MEDIA_PLAY", "MEDIA_PAUSE", "MEDIA_NEXT", "MEDIA_PREVIOUS",
        "VOLUME_UP", "VOLUME_DOWN", "VOLUME_MUTE", "HEADSETHOOK", "VOICE_ASSIST"
    )
    private val keyLayoutRoots = listOf(
        "/system/usr/keylayout", "/system_ext/usr/keylayout", "/vendor/usr/keylayout",
        "/odm/usr/keylayout", "/product/usr/keylayout"
    )

    fun capabilities(context: Context): String {
        val report = buildString {
            append("车机显示与硬件能力盘点（只读）\n")
            append("不代表实际连接速度、端到端延迟或持续帧率；不启动连接或解码压力测试。\n\n")
            append(section("system-features-and-transport") { featureReport(context) })
            append(section("display-modes") { displayReport(context) })
            append(section("media-codecs") { codecReport() })
            append(section("pip-multi-window") { windowReport(context) })
            append(section("memory") { memoryReport(context) })
        }
        return bounded(report, MAX_REPORT_CHARS)
    }

    fun audioAndInput(context: Context): String {
        val report = buildString {
            append("车机音频流与方向盘输入诊断（只读）\n")
            append("仅采集采集时点的路由/焦点/格式/按键映射元数据；比较不同音频场景需分别手动采集。\n")
            append("本静态报告不录制音频、不读取音频缓冲、不监听或保存按键事件；前台五键引导另见 20-wheel-input.txt。\n\n")
            append(section("audio-manager") { audioManagerReport(context) })
            append(section("audio-services") { audioServiceReports() })
            append(section("input-devices-and-key-layout") { inputReport() })
        }
        return bounded(report, MAX_REPORT_CHARS)
    }

    /** Post-guide evidence for Flyme/Geely's vendor input path; contains no injected keys or PCM. */
    fun flymeWheelState(): String = buildString {
        append("Flyme/Geely 方向盘输入路径 · 引导后只读快照\n")
        append("重点判断方向盘事件是否经过 CarService、GeelyInputDispatcherService 或 Flyme AutoKeyServer。\n")
        append("静态车辆属性可能只是按键映射；请结合引导时的用户操作、服务状态和日志判断，不把属性配置当作按键事件。\n\n")
        for (command in listOf(
            "dumpsys GeelyInputDispatcherService",
            "dumpsys package com.flyme.auto.keyserver",
            "dumpsys package com.geely.inputservice",
        )) append(commandRecord(command))
        append("### car-service-wheel-properties\n")
        val properties = listOf(
            557872225, 557872226, 557872227, 557872228, 557872229, 557872230, 557872231, 557872232,
            557872440, 557872532, 557872805, 557872815, 557938215,
        )
        for (property in properties) append(commandRecord("cmd car_service property get $property 0"))
        append(filteredLogcat())
    }.let { bounded(it, MAX_REPORT_CHARS) }

    private fun filteredLogcat(): String {
        val command = "logcat -d -v threadtime"
        val result = Collector.run(command, 15_000, 8 * 1024 * 1024)
        val signal = Regex("(?i)(GeelyInputDispatcher|AutoKey(Server|Service)|FlymeAutoKey|WHEEL_HARD_KEY|media.?button|dispatch.*key|key.*dispatch)")
        val lines = result.out.lineSequence().filter(signal::containsMatchIn)
            .map { sanitizeSystemLine(command, it) }.toList().takeLast(1600)
        return buildString {
            append("### filtered-key-logcat\nexit=${result.code},timeout=${result.timeout},truncated=${result.truncated}\n")
            append(lines.joinToString("\n").ifEmpty { "[引导期间没有匹配到方向盘服务日志]" }).append('\n')
        }
    }

    private fun featureReport(context: Context): String = buildString {
        val pm = context.packageManager
        val features = linkedMapOf(
            "automotive" to "android.hardware.type.automotive",
            "wifi" to "android.hardware.wifi",
            "wifi-direct" to "android.hardware.wifi.direct",
            "bluetooth" to "android.hardware.bluetooth",
            "bluetooth-le" to "android.hardware.bluetooth_le",
            "usb-host" to "android.hardware.usb.host",
            "usb-accessory" to "android.hardware.usb.accessory",
            "picture-in-picture" to "android.software.picture_in_picture",
            "freeform-window" to "android.software.freeform_window_management",
            "secondary-displays" to "android.software.activities_on_secondary_displays",
            "touchscreen" to "android.hardware.touchscreen"
        )
        for ((label, feature) in features) {
            append("feature.$label=${runCatching { pm.hasSystemFeature(feature) }.getOrDefault(false)}\n")
        }

        val wifi = context.getSystemService(WifiManager::class.java)
        append("wifi.5GHzSupported=${runCatching { wifi?.is5GHzBandSupported?.toString() ?: "unavailable" }.getOrElse { errorLabel(it) }}\n")
        append("wifi.6GHzSupported=${if (Build.VERSION.SDK_INT >= 31) runCatching {
            wifi?.is6GHzBandSupported?.toString() ?: "unavailable"
        }.getOrElse { errorLabel(it) } else "unsupported-api"}\n")
        append("wifi.enabled=${runCatching { wifi?.isWifiEnabled?.toString() ?: "unavailable" }.getOrElse { errorLabel(it) }}\n")
        val link = runCatching { wifi?.connectionInfo }.getOrElse { null }
        if (link != null) append("wifi.currentLink=frequencyMHz:${link.frequency},linkSpeedMbps:${link.linkSpeed},rssiDbm:${link.rssi}\n")
        else append("wifi.currentLink=unavailable\n")
        append("wifi.privacy=不导出 SSID/BSSID/MAC；不扫描或建立连接\n")

        val usb = context.getSystemService(UsbManager::class.java)
        val devices = runCatching { usb?.deviceList?.values?.toList().orEmpty() }
            .getOrElse { append("usb.devices=unavailable:${errorLabel(it)}\n"); emptyList() }
        append("usb.attachedDeviceCount=${devices.size}\n")
        devices.take(32).forEachIndexed { index, device ->
            val interfaces = (0 until device.interfaceCount).mapNotNull { slot ->
                runCatching { device.getInterface(slot) }.getOrNull()?.let { intf ->
                    "${intf.interfaceClass}/${intf.interfaceSubclass}/${intf.interfaceProtocol}"
                }
            }.distinct().joinToString(";")
            append("usb.device[$index]=vendor:${device.vendorId},product:${device.productId},")
            append("class:${device.deviceClass}/${device.deviceSubclass}/${device.deviceProtocol},interfaces:$interfaces\n")
        }
        append("usb.note=不导出设备路径、序列号、厂商名或产品名\n")
    }

    private fun displayReport(context: Context): String = buildString {
        val manager = context.getSystemService(DisplayManager::class.java)
        val displays = runCatching { manager?.displays.orEmpty() }
            .getOrElse { append("display enumeration failed: ${errorLabel(it)}\n"); return@buildString }
        append("displayCount=${displays.size}\n")
        for (display in displays.take(8)) {
            val metrics = DisplayMetrics()
            runCatching { display.getMetrics(metrics) }
            val mode = display.mode
            append("display id=${display.displayId},state=${display.state},flags=0x${display.flags.toString(16)},")
            append("logical=${metrics.widthPixels}x${metrics.heightPixels},densityDpi=${metrics.densityDpi},")
            append("current=${mode.physicalWidth}x${mode.physicalHeight}@${decimal(mode.refreshRate)}Hz,modeId=${mode.modeId}\n")
            val modes = runCatching { display.supportedModes.orEmpty().toList() }.getOrDefault(emptyList())
                .sortedWith(compareBy({ it.physicalWidth }, { it.physicalHeight }, { it.refreshRate }))
            append("supportedModes=")
            append(modes.take(32).joinToString("; ") {
                "${it.physicalWidth}x${it.physicalHeight}@${decimal(it.refreshRate)}Hz"
            }.ifEmpty { "unavailable" })
            append('\n')
        }
    }

    private fun codecReport(): String = buildString {
        val infos = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.toList().sortedBy { it.name } }
            .getOrElse { append("codec enumeration failed: ${errorLabel(it)}\n"); return@buildString }
        val relevantInfos = infos.filter { info ->
            info.supportedTypes.any { type ->
                type.startsWith("audio/", true) || (type.startsWith("video/", true) && !info.isEncoder)
            }
        }
        val entries = relevantInfos.flatMap { info ->
            info.supportedTypes.filter {
                it.startsWith("audio/", true) || (it.startsWith("video/", true) && !info.isEncoder)
            }.sorted().map { type -> info to type }
        }
        append("codecCount=${relevantInfos.size},reportedTypes=${minOf(entries.size, MAX_CODEC_ENTRIES)}\n")
        for ((info, type) in entries.take(MAX_CODEC_ENTRIES)) {
            val caps = try { info.getCapabilitiesForType(type) }
            catch (error: Exception) {
                append("codec=${info.name},type=$type,capabilities=${errorLabel(error)}\n")
                continue
            }
            append("codec=${info.name},type=$type,direction=${if (info.isEncoder) "encoder" else "decoder"}")
            if (Build.VERSION.SDK_INT >= 29) {
                append(",hardware=${info.isHardwareAccelerated},software=${info.isSoftwareOnly},vendor=${info.isVendor}")
            } else append(",hardwareClassification=unsupported-api")
            append(",maxInstances=${runCatching { caps.maxSupportedInstances }.getOrDefault(-1)}")
            val profiles = caps.profileLevels.orEmpty().take(24)
                .joinToString(";") { "${it.profile}:${it.level}" }
            if (profiles.isNotEmpty()) append(",profiles(level:profile)=$profiles")

            caps.videoCapabilities?.let { video ->
                val p1080 = runCatching { video.areSizeAndRateSupported(1920, 1080, 60.0) }.getOrDefault(false)
                val p720 = runCatching { video.areSizeAndRateSupported(1280, 720, 60.0) }.getOrDefault(false)
                append(",widths=${video.supportedWidths},heights=${video.supportedHeights}")
                append(",1080p60Advertised=$p1080,720p60Advertised=$p720")
                append(",1080pFrameRateRange=${runCatching { video.getSupportedFrameRatesFor(1920, 1080).toString() }.getOrDefault("unavailable")}")
                if (Build.VERSION.SDK_INT >= 29) {
                    val pointCount = runCatching { video.getSupportedPerformancePoints()?.size ?: 0 }.getOrDefault(0)
                    append(",performancePointCount=$pointCount")
                } else append(",performancePoints=unsupported-api")
            }
            caps.audioCapabilities?.let { audio ->
                append(",sampleRates=${audio.supportedSampleRates?.toList().orEmpty().sorted().joinToString("/")}")
                append(",maxChannels=${audio.maxInputChannelCount}")
            }
            append('\n')
        }
        append("note=codec declarations are capability claims, not a live decode/frame-pacing benchmark\n")
    }

    @Suppress("DEPRECATION")
    private fun windowReport(context: Context): String = buildString {
        val pm = context.packageManager
        append("system.pictureInPicture=${pm.hasSystemFeature("android.software.picture_in_picture")}\n")
        append("system.freeformWindow=${pm.hasSystemFeature("android.software.freeform_window_management")}\n")
        append("system.activitiesOnSecondaryDisplays=${pm.hasSystemFeature("android.software.activities_on_secondary_displays")}\n")
    }

    private fun memoryReport(context: Context): String = buildString {
        val manager = context.getSystemService(ActivityManager::class.java)
            ?: run { append("activityManager=unavailable\n"); return@buildString }
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        append("totalMemBytes=${info.totalMem},availableMemBytes=${info.availMem},")
        append("thresholdBytes=${info.threshold},lowMemory=${info.lowMemory}\n")
        append("appMemoryClassMB=${manager.memoryClass},largeMemoryClassMB=${manager.largeMemoryClass}\n")
    }

    private fun audioManagerReport(context: Context): String = buildString {
        val audio = context.getSystemService(AudioManager::class.java)
            ?: run { append("audioManager=unavailable\n"); return@buildString }
        val mode = runCatching { audio.mode }.getOrDefault(-1)
        append("mode=${modeName(mode)}($mode),musicActive=${runCatching { audio.isMusicActive }.getOrDefault(false)}\n")
        for ((label, property) in listOf(
            "outputSampleRate" to AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE,
            "outputFramesPerBuffer" to AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER,
            "unprocessedAudioSource" to AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED
        )) {
            val value = runCatching { audio.getProperty(property) ?: "unavailable" }.getOrElse { errorLabel(it) }
            append("property.$label=$value\n")
        }
        val nominalRate = runCatching { audio.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() }.getOrNull()
        val nominalFrames = runCatching { audio.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() }.getOrNull()
        if (nominalRate != null && nominalRate > 0 && nominalFrames != null && nominalFrames > 0) {
            append("property.nominalOutputBufferMs=${String.format(Locale.US, "%.3f", nominalFrames * 1000.0 / nominalRate)} (system-reported, not route-specific)\n")
        }
        val streams = listOf(
            "MUSIC" to AudioManager.STREAM_MUSIC,
            "VOICE_CALL" to AudioManager.STREAM_VOICE_CALL,
            "RING" to AudioManager.STREAM_RING,
            "ALARM" to AudioManager.STREAM_ALARM,
            "NOTIFICATION" to AudioManager.STREAM_NOTIFICATION,
            "SYSTEM" to AudioManager.STREAM_SYSTEM,
            "DTMF" to AudioManager.STREAM_DTMF,
            "ACCESSIBILITY" to AudioManager.STREAM_ACCESSIBILITY
        )
        for ((name, stream) in streams) {
            val current = runCatching { audio.getStreamVolume(stream) }.getOrDefault(-1)
            val maximum = runCatching { audio.getStreamMaxVolume(stream) }.getOrDefault(-1)
            val minimum = if (Build.VERSION.SDK_INT >= 28) {
                runCatching { audio.getStreamMinVolume(stream).toString() }.getOrElse { errorLabel(it) }
            } else "unsupported-api"
            val muted = runCatching { audio.isStreamMute(stream) }.getOrDefault(false)
            append("stream.$name=$minimum..$maximum,current=$current,muted=$muted\n")
        }

        append("usageIds=media:${AudioAttributes.USAGE_MEDIA},navigation:${AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE},")
        append("voiceCommunication:${AudioAttributes.USAGE_VOICE_COMMUNICATION},assistant:${AudioAttributes.USAGE_ASSISTANT}\n")
        val active = try { audio.activePlaybackConfigurations }
        catch (error: Exception) {
            append("activePlaybackConfigurations=unavailable:${errorLabel(error)}\n")
            null
        }
        if (active != null) {
            append("activePlaybackCount=${active.size}\n")
            active.take(64).forEachIndexed { index, config ->
                val attrs = runCatching { config.audioAttributes }.getOrNull()
                if (attrs == null) append("active[$index]=attributes-unavailable\n")
                else append("active[$index]=usage:${usageName(attrs.usage)}(${attrs.usage}),")
                    .append("contentType:${attrs.contentType},flags:0x${attrs.flags.toString(16)}\n")
            }
        }

        val recordings = try { audio.activeRecordingConfigurations }
        catch (error: Exception) {
            append("activeRecordingConfigurations=unavailable:${errorLabel(error)}\n")
            null
        }
        if (recordings != null) {
            append("activeRecordingCount=${recordings.size}\n")
            recordings.take(32).forEachIndexed { index, config ->
                val client = runCatching { config.clientFormat }.getOrNull()
                val deviceFormat = runCatching { config.format }.getOrNull()
                append("recording[$index]=source:${recordingSourceName(config.clientAudioSource)}(${config.clientAudioSource}),")
                append("clientFormat:${formatSummary(client)},deviceFormat:${formatSummary(deviceFormat)}")
                if (Build.VERSION.SDK_INT >= 29) append(",clientSilenced:${runCatching { config.isClientSilenced }.getOrDefault(false)}")
                append('\n')
            }
        }

        val devices = runCatching { audio.getDevices(AudioManager.GET_DEVICES_INPUTS or AudioManager.GET_DEVICES_OUTPUTS).toList() }
            .getOrElse { append("audioDevices=unavailable:${errorLabel(it)}\n"); emptyList() }
        append("audioDeviceCount=${devices.size}\n")
        devices.take(64).forEachIndexed { index, device ->
            append("device[$index]=type:${audioDeviceTypeName(device.type)}(${device.type}),source:${device.isSource},sink:${device.isSink},")
            append("sampleRates:${device.sampleRates.toList().distinct().sorted().joinToString("/")},")
            append("channels:${device.channelCounts.toList().distinct().sorted().joinToString("/")},")
            append("encodings:${device.encodings.toList().distinct().sorted().joinToString("/")}\n")
        }
        append("privacy=不导出音频设备名称、蓝牙地址或音频采样内容\n")
    }

    private fun audioServiceReports(): String = buildString {
        append("系统 dump 仅保留音频路由/焦点/格式字段；媒体会话中的曲名、艺人、专辑和封面字段会过滤。\n")
        for (command in listOf(
            "dumpsys audio", "dumpsys media.audio_flinger", "dumpsys media.audio_policy", "dumpsys media_session"
        )) append(commandRecord(command))
    }

    private fun inputReport(): String = buildString {
        append(commandRecord("dumpsys input"))
        append(keyLayoutMappings())
        append("note=结合已有 08-display-input.txt 的 getevent -pl；本报告只采设备能力和静态映射，不采集按键事件。\n")
    }

    private fun commandRecord(command: String): String {
        val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(java.util.Date())
        val result = Collector.run(command, 5_000, DUMP_CAP)
        val signal = when (command) {
            "dumpsys audio" -> Regex("(?i)(audio.?focus|focus stack|stream|volume|mode|route|device|strategy|usage|content.?type|sample.?rate|format|channel|latency|output|input|active|muted|ringer|sco|a2dp|port|mix|policy|communication|force.use)")
            "dumpsys media.audio_flinger" -> Regex("(?i)(thread|output|input|sample.?rate|frame.?count|latency|channel|format|device|track|active|standby|underrun|flag|stream|presentation|buffer|port|write)")
            "dumpsys media.audio_policy" -> Regex("(?i)(strategy|volume|usage|device|port|mix|output|input|sample.?rate|format|channel|route|profile|attribute|flag|zone|stream|supported)")
            "dumpsys media_session" -> Regex("(?i)(session|package|active|state|playback|controller|actions|flag|transport|receiver|dispatch|stack|owner)")
            "dumpsys input" -> Regex("(?i)(input reader state|device\\s+\\d|sources:|classes:|keyboardtype|keylayoutfile|keycharactermapfile|keykeys|motionranges|supportedkeys|controller number|external:)")
            else -> Regex(".*")
        }
        val selected = result.out.lineSequence()
            .filter { signal.containsMatchIn(it) }
            .filterNot { command == "dumpsys media_session" && mediaMetadataLine.containsMatchIn(it) }
            .map { sanitizeSystemLine(command, it) }
            .take(4000)
            .toList()
        val output = when {
            selected.isNotEmpty() -> selected.joinToString("\n")
            result.code != 0 || result.timeout -> result.out.lineSequence().map { sanitizeSystemLine(command, it) }.take(80).joinToString("\n")
            else -> "[没有匹配到诊断字段；服务可能未提供或输出格式不同]"
        }
        return buildString {
            append("### $command\n时间: $time\nexit=${result.code},timeout=${result.timeout},truncated=${result.truncated}\n")
            append(output).append('\n')
        }
    }

    private val hardwareAddress = Regex("(?i)(?:[0-9a-f]{2}:){5}[0-9a-f]{2}")
    private val identifyingField = Regex("(?i)\\b(bssid|ssid|mac(?:address)?|serial(?:number)?|unique.?id|descriptor|device.?name|name|address|uid|pid)(\\s*[:=]\\s*)([^,\\s}]+)")
    private val inputDeviceHeader = Regex("(?i)^\\s*device\\s+\\d+:")
    private val packageToken = Regex("\\b(?:com|org|net|io|dev|app|me|cn|tv|uk|jp)\\.[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*\\b")
    private val audioDiagnosticCommands = setOf(
        "dumpsys audio", "dumpsys media.audio_flinger", "dumpsys media.audio_policy", "dumpsys media_session"
    )
    private fun sanitizeSystemLine(command: String, line: String): String {
        if (command == "dumpsys input") inputDeviceHeader.find(line)?.let { return it.value.trim() }
        val redacted = redactSystemIdentifiers(line)
        if (command !in audioDiagnosticCommands) return redacted
        return packageToken.replace(redacted) { match ->
            val value = match.value
            if (value == "com.flyme.auto.keyserver" || value == "com.geely.inputservice") value else "[other-package]"
        }
    }
    private val packageField = Regex("(?i)\\b(package(?:name)?)\\s*[:=]\\s*([^,\\s}]+)")
    private fun redactSystemIdentifiers(line: String): String = line
        .replace(hardwareAddress, "[redacted-address]")
        .replace(identifyingField) { "${it.groupValues[1]}=[redacted]" }
        .replace(packageField) { match ->
            val packageName = match.groupValues[2]
            val kept = packageName == "com.flyme.auto.keyserver" || packageName == "com.geely.inputservice"
            "${match.groupValues[1]}=${if (kept) packageName else "[other-package]"}"
        }

    private fun keyLayoutMappings(): String = buildString {
        append("### static-keylayout-mappings\n")
        var hits = 0
        var filesRead = 0
        for (rootPath in keyLayoutRoots) {
            if (filesRead >= 128) break
            val root = File(rootPath)
            val files = try {
                root.listFiles().orEmpty().filter {
                    it.isFile && it.extension.equals("kl", true) && !Files.isSymbolicLink(it.toPath()) && it.length() <= 64 * 1024
                }.sortedBy { it.name }
            } catch (_: Exception) { emptyList() }
            for (file in files) {
                if (filesRead >= 128 || length >= MAX_KEY_LAYOUT_CHARS) break
                filesRead++
                val matches = try {
                    file.readLines().asSequence().take(1024)
                        .filter { line -> relevantKeys.any { line.contains(it, ignoreCase = true) } }
                        .take(32).toList()
                } catch (_: Exception) { emptyList() }
                if (matches.isNotEmpty()) {
                    append("file=${file.path}\n")
                    matches.forEach { append("  ").append(it.trim()).append('\n') }
                    hits += matches.size
                }
            }
        }
        append("keyLayoutFilesRead=$filesRead,matches=$hits\n")
        if (hits == 0) append("No matching readable keylayout entries.\n")
    }.let { bounded(it, MAX_KEY_LAYOUT_CHARS) }

    private fun formatSummary(format: AudioFormat?): String = if (format == null) "unknown" else
        "${format.sampleRate}Hz/${format.channelCount}ch/encoding${format.encoding}"

    private fun recordingSourceName(source: Int): String = when (source) {
        MediaRecorder.AudioSource.MIC -> "mic"
        MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "voice-communication"
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> "voice-recognition"
        MediaRecorder.AudioSource.CAMCORDER -> "camcorder"
        MediaRecorder.AudioSource.UNPROCESSED -> "unprocessed"
        else -> "other"
    }

    private fun audioDeviceTypeName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "built-in-earpiece"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "built-in-speaker"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "built-in-mic"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired-headset"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired-headphones"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bluetooth-sco"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "bluetooth-a2dp"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "usb-device"
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "usb-accessory"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "usb-headset"
        AudioDeviceInfo.TYPE_BUS -> "bus"
        AudioDeviceInfo.TYPE_IP -> "ip"
        AudioDeviceInfo.TYPE_TELEPHONY -> "telephony"
        else -> "other"
    }

    private fun usageName(usage: Int): String = when (usage) {
        AudioAttributes.USAGE_MEDIA -> "MEDIA"
        AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE -> "NAVIGATION_GUIDANCE"
        AudioAttributes.USAGE_VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
        AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING -> "VOICE_COMMUNICATION_SIGNALLING"
        AudioAttributes.USAGE_ASSISTANT -> "ASSISTANT"
        AudioAttributes.USAGE_ALARM -> "ALARM"
        AudioAttributes.USAGE_NOTIFICATION -> "NOTIFICATION"
        AudioAttributes.USAGE_ASSISTANCE_SONIFICATION -> "SONIFICATION"
        else -> "OTHER"
    }

    private fun modeName(mode: Int): String = when (mode) {
        AudioManager.MODE_NORMAL -> "normal"
        AudioManager.MODE_RINGTONE -> "ringtone"
        AudioManager.MODE_IN_CALL -> "in-call"
        AudioManager.MODE_IN_COMMUNICATION -> "in-communication"
        else -> "unknown"
    }

    private fun decimal(value: Float): String = String.format(Locale.US, "%.3f", value)
    private fun errorLabel(error: Throwable): String = error.javaClass.simpleName

    private fun section(title: String, block: () -> String): String =
        "### $title\n" + try { block() } catch (error: Exception) { "unavailable:${errorLabel(error)}\n" } + "\n"

    private fun bounded(value: String, maxChars: Int): String =
        if (value.length <= maxChars) value else value.take(maxChars) + "\n[report truncated at $maxChars characters]\n"
}
