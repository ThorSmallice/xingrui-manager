package com.xingrui.manager.ui

import android.app.Activity
import android.app.Application
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xingrui.manager.*
import com.xingrui.manager.DiagnosticTerminal
import com.xingrui.manager.LocalDebugBridge
import com.xingrui.manager.R
import com.xingrui.manager.BuildConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class SystemState(
    val adbSetting: Boolean = false, val adbEffective: Boolean = false, val adbDetail: String = "", val adbBusy: Boolean = false,
    val canWriteAdb: Boolean = false, val adbPlatformSigned: Boolean = false,
    val targets: List<File> = emptyList(), val selected: Int = 0, val full: Boolean = true,
    val collecting: Boolean = false, val progress: Float = 0f, val status: String = "尚未采集", val zip: File? = null,
    val message: String = "", val check: String? = null,
    val terminalOutput: String = "", val bridge: LocalDebugBridge.Session? = null,
    val wheelGuide: WheelGuideState? = null, val dvrGuide: Boolean = false, val dvrLaunchMessage: String = "",
)

internal object AdbPermissionGuidance {
    fun forDevice(manufacturer: String, brand: String, model: String, granted: Boolean, platformSigned: Boolean): String {
        if (granted && platformSigned) return "此 APK 与设备平台签名匹配，WRITE_SECURE_SETTINGS 已由系统授权。"
        if (granted) return "WRITE_SECURE_SETTINGS 已授予，可请求修改系统设置；授权来源与 USB 连通性需分别核实。"
        val maker = "$manufacturer $brand".lowercase(java.util.Locale.ROOT)
        val device = model.ifBlank { "当前设备" }
        return if (maker.contains("xiaomi") || maker.contains("redmi") || maker.contains("poco")) {
            "$device 未授予安全设置权限。小米不会因为使用车机签名而自动授权；用电脑连接手机后执行下方复制的 ADB 命令，再点“权限自检”。"
        } else {
            "$device 未授予 WRITE_SECURE_SETTINGS。若 APK 不是该设备平台签名版本，请用电脑 ADB 执行授权命令，再点“权限自检”。"
        }
    }
}

class SystemViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(SystemState())
    internal val state = _state.asStateFlow()
    private var foreground = false
    private var wheelSession: WheelCaptureSession? = null
    private var wheelResult: CompletableDeferred<String>? = null
    private var dvrResult: CompletableDeferred<String>? = null
    private val debugBridge = LocalDebugBridge {
        val snapshot = AdbControl.snapshot(getApplication())
        JSONObject().put("setting", snapshot.setting).put("effective", snapshot.effective)
            .put("adbdRunning", snapshot.adbdRunning).put("usbConfig", snapshot.usbConfig)
    }
    init { refresh() }
    fun refresh() = viewModelScope.launch {
        val app = getApplication<Application>()
        val targets = withContext(Dispatchers.IO) {
            (listOf(File(Environment.getExternalStorageDirectory(), "Download")) + Storage.volumes(app).filter { it.removable }.map { it.root } +
                listOfNotNull(app.getExternalFilesDir(null), app.filesDir)).distinctBy { it.absolutePath }
        }
        val adb = withContext(Dispatchers.IO) { AdbControl.snapshot(app) }
        _state.update { it.copy(
            targets = targets, selected = it.selected.coerceAtMost((targets.size - 1).coerceAtLeast(0)),
            adbSetting = adb.setting, adbEffective = adb.effective, adbDetail = AdbControl.describe(adb),
            canWriteAdb = app.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED,
            adbPlatformSigned = runCatching {
                app.packageManager.checkSignatures(app.packageName, "android") == PackageManager.SIGNATURE_MATCH
            }.getOrDefault(false),
        ) }
    }
    fun cycleTarget() { _state.update { if (it.collecting || it.targets.isEmpty()) it else it.copy(selected = (it.selected + 1) % it.targets.size) } }
    fun profile() { _state.update { if (it.collecting) it else it.copy(full = !it.full) } }
    fun setAdb(enabled: Boolean) = viewModelScope.launch {
        val app = getApplication<Application>()
        if (!_state.value.canWriteAdb) { _state.update { it.copy(message = "缺少 WRITE_SECURE_SETTINGS，请从开发者选项手动调整") }; return@launch }
        if (_state.value.adbBusy) return@launch
        _state.update { it.copy(adbBusy = true) }
        try {
            val outcome = withContext(Dispatchers.IO) { AdbControl.apply(app, enabled) }
            _state.update { it.copy(adbSetting = outcome.snapshot.setting, adbEffective = outcome.snapshot.effective,
                adbDetail = AdbControl.describe(outcome.snapshot), message = outcome.message) }
        } finally {
            _state.update { it.copy(adbBusy = false) }
        }
    }
    fun collect() = viewModelScope.launch {
        val selected = _state.value
        if (selected.collecting) return@launch
        val target = selected.targets.getOrNull(selected.selected) ?: return@launch
        _state.update { it.copy(collecting = true, progress = 0f, status = "准备采集…", zip = null) }
        try {
            val result = Collector.collect(getApplication(), target,
                if (selected.full) Collector.PROFILE_FULL else Collector.PROFILE_QUICK,
                object : Collector.Listener {
                    override fun onStage(index: Int, total: Int, label: String, detail: String) {
                        _state.update { it.copy(progress = (index + 1f) / total.coerceAtLeast(1), status = "[${index + 1}/$total] $label\n$detail") }
                    }
                    override fun onDone(ok: Boolean, dir: File?, zip: File?, message: String) { }
                }, wheelGuide = { awaitWheelGuide() }, dvrGuide = { awaitDvrGuide() })
            _state.update { it.copy(status = result.message + "\n" + (result.zip?.path ?: result.dir?.path.orEmpty()), zip = result.zip,
                progress = if (result.ok) 1f else 0f) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (e: Exception) { _state.update { it.copy(status = "采集失败：${e.message}") } }
        finally { _state.update { it.copy(collecting = false) } }
    }
    internal fun setForeground(visible: Boolean) {
        foreground = visible
        if (!visible) finishWheelGuide(WheelFinishReason.LEFT_FOREGROUND)
    }
    private suspend fun awaitWheelGuide(): String {
        if (!foreground) return WheelCaptureSession.unavailable(WheelFinishReason.NO_UI)
        val session = WheelCaptureSession(System.currentTimeMillis())
        val pending = CompletableDeferred<String>()
        wheelSession = session
        wheelResult = pending
        _state.update { it.copy(wheelGuide = session.state) }
        return try { pending.await() }
        finally {
            if (wheelSession === session) {
                wheelSession = null
                wheelResult = null
                _state.update { it.copy(wheelGuide = null) }
            }
            pending.cancel()
        }
    }
    private suspend fun awaitDvrGuide(): String {
        if (!foreground) return "采集到达时应用不在前台，未显示播放引导"
        val pending = CompletableDeferred<String>()
        dvrResult = pending
        _state.update { it.copy(dvrGuide = true, dvrLaunchMessage = "") }
        return try { pending.await() }
        finally {
            if (dvrResult === pending) dvrResult = null
            _state.update { it.copy(dvrGuide = false, dvrLaunchMessage = "") }
            pending.cancel()
        }
    }
    internal fun openDvrRecorder() {
        val app = getApplication<Application>()
        val launch = app.packageManager.getLaunchIntentForPackage("com.longhorn.dvr")
        if (launch == null) {
            _state.update { it.copy(dvrLaunchMessage = "未找到“行车记录仪”应用，请在车机上手动打开后返回。") }
            return
        }
        runCatching { app.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { _state.update { it.copy(dvrLaunchMessage = "无法启动记录仪应用：${it.message}") } }
    }
    internal fun finishDvrGuide(viewed: Boolean) {
        val note = if (viewed) "用户确认已打开行车记录仪并播放了一段已录制视频" else "用户跳过了打开记录仪和播放视频步骤"
        dvrResult?.complete(note)
    }
    internal fun wheelGuideReady() {
        wheelSession?.start(SystemClock.uptimeMillis())
        publishWheelGuide()
    }
    internal fun wheelGuideTick() {
        wheelSession?.tick(SystemClock.uptimeMillis())
        publishWheelGuide()
    }
    internal fun wheelSample(sample: WheelInputSample) {
        if (!foreground) return
        wheelSession?.accept(sample, SystemClock.uptimeMillis())
        publishWheelGuide()
    }
    internal fun wheelVehicleChannel(status: String) { wheelSession?.vehicleChannel(status); publishWheelGuide() }
    internal fun retryWheel() { wheelSession?.retry(SystemClock.uptimeMillis()); publishWheelGuide() }
    internal fun confirmWheel() { wheelSession?.confirm(SystemClock.uptimeMillis()); publishWheelGuide() }
    internal fun skipWheel() { wheelSession?.skip(SystemClock.uptimeMillis()); publishWheelGuide() }
    internal fun finishWheelGuide(reason: WheelFinishReason = WheelFinishReason.USER_ENDED) {
        wheelSession?.finish(reason)
        publishWheelGuide()
    }
    private fun publishWheelGuide() {
        val session = wheelSession ?: return
        if (session.state.finished) {
            val report = session.report()
            wheelSession = null
            _state.update { it.copy(wheelGuide = null) }
            wheelResult?.complete(report)
            wheelResult = null
        } else _state.update { it.copy(wheelGuide = session.state) }
    }
    fun check() = viewModelScope.launch {
        _state.update { it.copy(message = "正在只读自检…") }
        val report = withContext(Dispatchers.IO) {
            val app = getApplication<Application>()
            val permissions = listOf("android.permission.WRITE_SECURE_SETTINGS", "android.permission.INSTALL_PACKAGES", "android.permission.DUMP", "android.permission.READ_LOGS",
                "android.car.permission.CAR_SPEED", "android.car.permission.CAR_MILEAGE", "android.car.permission.CAR_ENERGY",
                "android.car.permission.CAR_TIRES", "android.car.permission.CAR_INFO", "android.car.permission.CAR_VENDOR_EXTENSION")
            "UID ${android.os.Process.myUid()}\n" + permissions.joinToString("\n") { permission ->
                "$permission：${if (Collector.granted(app, permission)) "已授予" else "未授予"}"
            } + "\n\n" + CarData.probe(app)
        }
        _state.update { it.copy(check = report, message = "自检完成") }
    }
    fun dismissCheck() { _state.update { it.copy(check = null) } }
    fun runTerminal(command: String) = viewModelScope.launch {
        _state.update { it.copy(terminalOutput = "执行：$command\n…") }
        val output = withContext(Dispatchers.IO) { runCatching { DiagnosticTerminal.run(command) }.fold({ it }, { "错误：${it.message}" }) }
        _state.update { it.copy(terminalOutput = "执行：$command\n$output") }
    }
    fun startBridge() { runCatching { debugBridge.start() }.onSuccess { session -> _state.update { it.copy(bridge = session) } }
        .onFailure { _state.update { it.copy(message = "调试通道启动失败：${it.message}") } } }
    fun stopBridge() { debugBridge.stop(); _state.update { it.copy(bridge = null) } }
    fun message(text: String) { _state.update { it.copy(message = text) } }
    override fun onCleared() { debugBridge.stop(); super.onCleared() }
}

@Composable
fun SystemScreen(onApps: () -> Unit, vm: SystemViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var adbTarget by remember { mutableStateOf<Boolean?>(null) }
    var collectConfirm by remember { mutableStateOf(false) }
    var license by remember { mutableStateOf(false) }
    var updateDialog by remember { mutableStateOf(false) }
    var releaseCandidate by remember { mutableStateOf<GithubRelease?>(null) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var updateBusy by remember { mutableStateOf(false) }
    var updateMessage by remember { mutableStateOf("") }
    var terminalOpen by remember { mutableStateOf(false) }
    var terminalCommand by remember { mutableStateOf("getprop") }
    var terminalAdbTarget by remember { mutableStateOf<Boolean?>(null) }
    val permissionGrantRevision = LocalStoragePermissionsVersion.current
    val requestRuntimePermission = LocalRequestRuntimePermission.current
    LifecycleStartEffect(vm) {
        vm.setForeground(true)
        vm.refresh()
        onStopOrDispose { vm.setForeground(false) }
    }
    fun checkForUpdate(forceRefresh: Boolean = false) {
        if (checkingUpdate || updateBusy) return
        checkingUpdate = true
        updateMessage = "正在检查 GitHub Releases…"
        scope.launch {
            try {
                val candidate = withContext(Dispatchers.IO) { findGithubUpdate(context.applicationContext, forceRefresh) }
                releaseCandidate = candidate
                if (candidate == null) updateMessage = "当前已是最新版本（${BuildConfig.VERSION_NAME}）"
                else {
                    updateMessage = "发现新版本 ${candidate.versionName}"
                    updateDialog = true
                }
            } catch (error: Exception) {
                updateMessage = "检查更新失败：${error.message ?: "网络不可用"}"
            } finally { checkingUpdate = false }
        }
    }
    LaunchedEffect(Unit) { checkForUpdate() }
    fun launch(kind: String) {
        scope.launch { if (!openSystem(context, kind)) { if (kind == "apps") onApps() else vm.message("本车型没有可用的设置入口") } }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            SystemCard("设备信息", Modifier.weight(1f), body = {
                KeyValue("整机型号", Build.MODEL)
                KeyValue("品牌 / 厂商", "${Build.BRAND} / ${Build.MANUFACTURER}")
                KeyValue("Android / API", "${Build.VERSION.RELEASE} / ${Build.VERSION.SDK_INT}")
                KeyValue("芯片 / ABI", "${Build.HARDWARE} / ${Build.SUPPORTED_ABIS.firstOrNull().orEmpty()}")
                KeyValue("系统版本", Build.DISPLAY)
                KeyValue("安装方式", Apks.modeText(context))
            }) { ActionButton("存储访问设置", {
                val intent = if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
                    else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                runCatching { context.startActivity(intent) }.onFailure { vm.message("系统未提供此权限页面") }
            }, Modifier.fillMaxWidth()) }
            SystemCard("关于", Modifier.weight(1f), body = {
                KeyValue("版本", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                KeyValue("技术栈", "Kotlin · Jetpack · Compose")
                KeyValue("适配平台", "亿咖通 E02 · Flyme Auto 2.3.2")
                KeyValue("包名", context.packageName)
                KeyValue("License", "GNU AGPL v3.0")
                AppearanceButton(Modifier.fillMaxWidth())
            }) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ActionButton("系统设置", { launch("settings") }, Modifier.weight(1f))
                        ActionButton("应用管理", { launch("apps") }, Modifier.weight(1f))
                        ActionButton("开源许可", { license = true }, Modifier.weight(1f))
                    }
                    ActionButton(when { updateBusy -> "正在更新…"; checkingUpdate -> "检查中…"; else -> "检查更新" },
                        { checkForUpdate(true) }, Modifier.fillMaxWidth(), enabled = !updateBusy && !checkingUpdate)
                    if (updateBusy || checkingUpdate) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Alive.Blue)
                    if (updateMessage.isNotBlank()) Text(updateMessage, style = MaterialTheme.typography.bodySmall, color = Alive.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            SystemCard("ADB 调试", Modifier.weight(1f), headerAction = {
                TextButton(onClick = { terminalOpen = true }) { Text("终端") }
            }, body = {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("ADB 请求 · ${if (state.adbBusy) "切换中…" else if (state.adbSetting) "开启" else "关闭"} · 系统功能${if (state.adbEffective) "就绪" else "未确认就绪"}")
                    Switch(state.adbSetting, { adbTarget = it }, enabled = state.canWriteAdb && !state.adbBusy)
                }
                StatusNote(AdbPermissionGuidance.forDevice(Build.MANUFACTURER, Build.BRAND, Build.MODEL,
                    state.canWriteAdb, state.adbPlatformSigned), !state.canWriteAdb)
                StatusNote(state.adbDetail)
                StatusNote(state.message)
            }) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton("权限自检", { vm.check() }, Modifier.weight(1f))
                    ActionButton("开发者选项", { launch("developer") }, Modifier.weight(1f))
                    if (!state.canWriteAdb) ActionButton(
                        if ("${Build.MANUFACTURER} ${Build.BRAND}".contains("xiaomi", true) || "${Build.MANUFACTURER} ${Build.BRAND}".contains("redmi", true)) "复制小米授权命令" else "复制授权命令", {
                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("adb", "adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS"))
                        vm.message("授权命令已复制")
                    }, Modifier.weight(1f))
                }
            }
            SystemCard("数据采集 · 只读", Modifier.weight(1f), body = {
                StatusNote(if (state.full) "只读导出系统、音频路由、媒体按键和显示能力；途中会引导播放一段行车记录仪录像" else "只读导出系统属性、应用清单、硬件/存储、显示输入与网络")
                ActionButton("位置：${state.targets.getOrNull(state.selected)?.path ?: "未选择"}", vm::cycleTarget, Modifier.fillMaxWidth(), enabled = !state.collecting)
                ActionButton(if (state.full) "完整：音频 / 按键 / 窗口" else "快速：属性 / 应用清单", vm::profile, Modifier.fillMaxWidth(), enabled = !state.collecting)
                LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth(), color = Alive.Blue)
                Text(state.status, style = MaterialTheme.typography.bodySmall, color = Alive.Muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton(if (state.collecting) "采集中…" else "开始采集", { collectConfirm = true }, Modifier.weight(1f), primary = true, enabled = !state.collecting)
                    state.zip?.let { file -> ActionButton("分享结果", {
                        runCatching {
                            val uri = FileProviderLite.uriFor(context, file)
                            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                type = "application/zip"; putExtra(Intent.EXTRA_STREAM, uri); clipData = ClipData.newRawUri("诊断", uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }, "分享采集结果"))
                        }.onFailure { vm.message(it.message.orEmpty()) }
                    }) }
                }
            }
        }
    }
    adbTarget?.let { target -> ConfirmDialog("${if (target) "开启" else "关闭"} USB 调试",
        if (target) "写入系统设置 adb_enabled=1，并校验 adbd 与 USB 功能是否随之开启。部分车机由厂商策略控制，可能拒绝或忽略该设置。" else "写入 adb_enabled=0 并校验 adbd 是否停止。车机厂商模式可能持续保持 ADB 开启；连接会立即断开。", { adbTarget = null }) { vm.setAdb(target) } }
    if (collectConfirm) ConfirmDialog("导出只读诊断", "只读采集并保存到：\n${state.targets.getOrNull(state.selected)?.path}\n${if (state.full) "完整档另含音频路由/焦点/流类型、静态按键映射、编解码器、屏幕刷新和 PiP 能力；中途会提示打开原厂行车记录仪、播放一段已录制视频并返回，以便记录播放后的连接状态与日志。方向盘步骤会引导上一曲、下一曲、播放/暂停、音量加减，并读取 Flyme/Geely 输入服务及相关日志。请驻车操作；系统仍可能切歌、播放或调节音量。" else "快速档采集系统、应用、硬件/存储、显示输入与网络，不监听或保存按键事件。"}\n不录音录像、不读取录像文件。导出可能包含设备和网络地址、活动应用状态及系统日志中的敏感信息；分享前请检查。", { collectConfirm = false }) { vm.collect() }
    state.wheelGuide?.let { guide ->
        WheelCaptureDialog(guide, onReady = vm::wheelGuideReady, onTick = vm::wheelGuideTick,
            onSample = vm::wheelSample, onVehicleChannel = vm::wheelVehicleChannel,
            onConfirm = vm::confirmWheel, onRetry = vm::retryWheel,
            onSkip = vm::skipWheel, onFinish = vm::finishWheelGuide)
    }
    if (state.dvrGuide) AlertDialog(
        onDismissRequest = { },
        title = { Text("查看一段行车记录仪录像") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("请先确认车辆已停稳。打开原厂“行车记录仪”，按应用提示连接记录仪 Wi-Fi，再任意播放一条已录制视频；看到视频开始播放后，返回星瑞管家并继续采集。")
                Text("采集只记录连接状态、系统日志和候选存储目录名称，不读取录像文件。")
                if (state.dvrLaunchMessage.isNotBlank()) Text(state.dvrLaunchMessage, color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { vm.openDvrRecorder() }) { Text("打开行车记录仪") }
                TextButton(onClick = { vm.finishDvrGuide(false) }) { Text("跳过") }
            }
        },
        confirmButton = { TextButton(onClick = { vm.finishDvrGuide(true) }) { Text("已播放，继续采集") } },
    )
    state.check?.let { report -> AlertDialog(onDismissRequest = vm::dismissCheck, title = { Text("只读权限自检") }, text = {
        Column(Modifier.heightIn(max = 430.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            key(permissionGrantRevision) { permissionRows(context, requestRuntimePermission) }
            HorizontalDivider(color = Alive.Stroke)
            Text("诊断详情", style = MaterialTheme.typography.titleSmall)
            Text(report, style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(onClick = vm::dismissCheck) { Text("关闭") } }) }
    if (terminalOpen) AlertDialog(
        onDismissRequest = { terminalOpen = false },
        title = { Text("只读诊断终端") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("只运行只读白名单命令；普通应用不能提权执行任意 shell。开启/关闭 ADB 请使用系统页的 USB 调试开关。", style = MaterialTheme.typography.bodySmall, color = Alive.Muted)
                OutlinedTextField(terminalCommand, { terminalCommand = it }, Modifier.fillMaxWidth(), label = { Text("命令") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("getprop", "dumpsys audio", "dumpsys input").forEach { command ->
                        TextButton(onClick = { terminalCommand = command }) { Text(command) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ActionButton("执行命令", {
                        val adbCommand = Regex("^settings\\s+put\\s+global\\s+adb_enabled\\s+([01])$").matchEntire(terminalCommand.trim())
                        if (adbCommand != null) terminalAdbTarget = adbCommand.groupValues[1] == "1"
                        else vm.runTerminal(terminalCommand)
                    }, Modifier.weight(1f), primary = true)
                    ActionButton(if (state.bridge == null) "开启局域网调试" else "关闭调试", {
                        if (state.bridge == null) vm.startBridge() else vm.stopBridge()
                    })
                }
                state.bridge?.let { bridge ->
                    Text("服务已开启：http://${bridge.address}:${bridge.port}\n访问令牌（仅本次有效）：${bridge.token}\nGET /status 查看设备与 ADB 状态；POST /command 执行上述只读白名单命令。仅在可信 Wi-Fi 下开启，关闭页面后请手动关闭。", style = MaterialTheme.typography.bodySmall)
                    ActionButton("复制访问令牌", {
                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("debug token", bridge.token))
                        vm.message("访问令牌已复制")
                    }, Modifier.fillMaxWidth())
                }
                if (state.terminalOutput.isNotBlank()) Text(state.terminalOutput, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { terminalOpen = false }) { Text("关闭") } },
    )
    terminalAdbTarget?.let { target -> ConfirmDialog("执行 ADB 设置命令",
        "将通过 Android 系统设置接口修改 adb_enabled=${if (target) 1 else 0}，随后检查 adbd 实际状态。该操作需要 WRITE_SECURE_SETTINGS；厂商策略可能忽略设置。",
        { terminalAdbTarget = null }) {
        terminalAdbTarget = null
        if (state.canWriteAdb && !state.adbBusy) vm.setAdb(target)
        else vm.message("缺少 WRITE_SECURE_SETTINGS；请用电脑 ADB 授权或在开发者选项中调整")
    } }
    if (updateDialog) AlertDialog(
        onDismissRequest = { if (!updateBusy) updateDialog = false },
        title = { Text("发现 GitHub 新版本") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val candidate = releaseCandidate
                Text(candidate?.let { "${BuildConfig.VERSION_NAME} → ${it.versionName}" } ?: "没有可安装的新版本")
                candidate?.notes?.takeIf { it.isNotBlank() }?.let {
                    Text(it.take(700), Modifier.heightIn(max = 170.dp).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall)
                }
                Text("APK 下载后会校验包名、版本和签名，并由 Android 系统显示安装确认。", style = MaterialTheme.typography.bodySmall, color = Alive.Muted)
                if (updateBusy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Alive.Blue)
                if (updateMessage.isNotBlank()) Text(updateMessage, style = MaterialTheme.typography.bodySmall, color = Alive.Muted)
            }
        },
        confirmButton = {
            TextButton(enabled = !updateBusy && releaseCandidate != null, onClick = {
                updateBusy = true
                updateMessage = "正在从 GitHub 下载 APK…"
                scope.launch {
                    try {
                        val candidate = releaseCandidate ?: throw IOException("更新版本信息已失效，请重新检查")
                        val file = withContext(Dispatchers.IO) { downloadGithubReleaseApk(context.applicationContext, candidate.downloadUrl) }
                        updateMessage = "已下载，正在校验包名、版本和签名…"
                        val error = withContext(Dispatchers.IO) {
                            try { Apks.install(context, file) } finally { FileOps.delete(file) }
                        }
                        if (error != null) throw IOException(error)
                        updateMessage = Apks.lastMessage.ifBlank { "已提交系统安装器，请完成确认" }
                        updateDialog = false
                    } catch (error: Exception) {
                        updateMessage = error.message ?: "在线更新失败"
                    } finally { updateBusy = false }
                }
            }) { Text("立即更新") }
        },
        dismissButton = { TextButton(enabled = !updateBusy, onClick = { updateDialog = false }) { Text("稍后") } },
    )
    if (license) AlertDialog(onDismissRequest = { license = false }, title = { Text("GNU AGPL v3.0") }, text = {
        Text(context.resources.openRawResource(R.raw.license).bufferedReader().use { it.readText() }, Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall)
    }, confirmButton = { TextButton(onClick = { license = false }) { Text("关闭") } }, dismissButton = {
        TextButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/ThorSmallice/xingrui-manager"))) } }) { Text("源代码") }
    })
}

private data class GithubRelease(val versionName: String, val downloadUrl: String, val notes: String)

private suspend fun findGithubUpdate(context: Context, forceRefresh: Boolean): GithubRelease? {
    val app = context.applicationContext
    val preferences = app.getSharedPreferences("github_update_check", Context.MODE_PRIVATE)
    val checkedAt = preferences.getLong("checked_at", 0L)
    if (!forceRefresh && System.currentTimeMillis() - checkedAt < 6 * 60 * 60 * 1000L) {
        val cachedVersion = preferences.getString("version", null)
        val cachedUrl = preferences.getString("url", null)
        val cachedNotes = preferences.getString("notes", "").orEmpty()
        if (cachedVersion != null && cachedUrl != null && compareVersionNames(cachedVersion, BuildConfig.VERSION_NAME) > 0)
            return GithubRelease(cachedVersion, cachedUrl, cachedNotes)
        if (cachedVersion == "") return null
    }
    val connection = URL("https://api.github.com/repos/ThorSmallice/xingrui-manager/releases?per_page=30")
        .openConnection() as HttpURLConnection
    connection.connectTimeout = 12_000
    connection.readTimeout = 15_000
    connection.requestMethod = "GET"
    connection.setRequestProperty("Accept", "application/vnd.github+json")
    connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
    connection.setRequestProperty("User-Agent", "XingRui-Manager/${BuildConfig.VERSION_NAME}")
    try {
        if (connection.responseCode != HttpURLConnection.HTTP_OK)
            throw IOException("GitHub API HTTP ${connection.responseCode}")
        val bytes = connection.inputStream.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > 1_048_576) throw IOException("GitHub 更新列表响应过大")
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        val releases = JSONArray(String(bytes, Charsets.UTF_8))
        var newest: GithubRelease? = null
        for (index in 0 until releases.length()) {
            val release = releases.optJSONObject(index) ?: continue
            if (release.optBoolean("draft", false)) continue
            val assets = release.optJSONArray("assets") ?: continue
            for (assetIndex in 0 until assets.length()) {
                val asset = assets.optJSONObject(assetIndex) ?: continue
                val name = asset.optString("name")
                val match = Regex("^xingrui-manager-(.+)\\.apk$", RegexOption.IGNORE_CASE).matchEntire(name) ?: continue
                val version = match.groupValues[1]
                val url = asset.optString("browser_download_url")
                if (compareVersionNames(version, BuildConfig.VERSION_NAME) <= 0 || !isGithubReleaseApkUrl(url)) continue
                val found = GithubRelease(version, url, release.optString("body", ""))
                if (newest == null || compareVersionNames(found.versionName, newest!!.versionName) > 0) newest = found
            }
        }
        preferences.edit().putLong("checked_at", System.currentTimeMillis())
            .putString("version", newest?.versionName ?: "")
            .putString("url", newest?.downloadUrl).putString("notes", newest?.notes).apply()
        return newest
    } finally { connection.disconnect() }
}

private fun isGithubReleaseApkUrl(value: String): Boolean = try {
    val uri = URI(value)
    uri.scheme == "https" && uri.host?.equals("github.com", true) == true && uri.userInfo == null && uri.port == -1 &&
        uri.query == null && uri.fragment == null && Regex("^/ThorSmallice/xingrui-manager/releases/download/[^/]+/xingrui-manager-[^/]+\\.apk$", RegexOption.IGNORE_CASE).matches(uri.rawPath.orEmpty())
} catch (_: Exception) { false }

private fun compareVersionNames(left: String, right: String): Int {
    val pattern = Regex("^([0-9]+(?:\\.[0-9]+)*)(?:-([A-Za-z0-9.-]+))?$")
    val leftMatch = pattern.matchEntire(left) ?: return left.compareTo(right, ignoreCase = true)
    val rightMatch = pattern.matchEntire(right) ?: return left.compareTo(right, ignoreCase = true)
    val leftParts = leftMatch.groupValues[1].split('.').map { it.toLongOrNull() ?: Long.MAX_VALUE }
    val rightParts = rightMatch.groupValues[1].split('.').map { it.toLongOrNull() ?: Long.MAX_VALUE }
    for (index in 0 until maxOf(leftParts.size, rightParts.size)) {
        val a = leftParts.getOrElse(index) { 0L }; val b = rightParts.getOrElse(index) { 0L }
        if (a != b) return a.compareTo(b)
    }
    val leftPre = leftMatch.groupValues[2]; val rightPre = rightMatch.groupValues[2]
    return when { leftPre.isEmpty() && rightPre.isNotEmpty() -> 1; leftPre.isNotEmpty() && rightPre.isEmpty() -> -1
        else -> leftPre.compareTo(rightPre, ignoreCase = true) }
}

private suspend fun downloadGithubReleaseApk(context: Context, link: String): File {
    val uri = try { URI(link) } catch (_: Exception) { throw IOException("下载链接格式无效") }
    val releasePath = Regex("^/[^/]+/[^/]+/releases/download/[^/]+/[^/]+\\.apk$", RegexOption.IGNORE_CASE)
    if (uri.scheme != "https" || uri.host?.equals("github.com", true) != true || uri.userInfo != null || uri.port != -1 ||
        uri.query != null || uri.fragment != null || !releasePath.matches(uri.rawPath.orEmpty())) {
        throw IOException("只支持 HTTPS GitHub Releases APK 下载直链")
    }
    Storage.volumes(context)
    val dir = FileOps.ensureDirectory(File(context.cacheDir, "github-updates"))
    val target = FileOps.safeChild(dir, "release-${UUID.randomUUID()}.apk")
    var current = uri.toURL()
    var connection: HttpURLConnection? = null
    try {
        repeat(7) { redirectCount ->
            val host = current.host.lowercase(java.util.Locale.ROOT)
            if (current.protocol != "https" || host !in setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com", "github-releases.githubusercontent.com"))
                throw IOException("GitHub 下载跳转到了不受支持的主机")
            connection = (current.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 30_000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/vnd.android.package-archive, application/octet-stream")
                setRequestProperty("User-Agent", "XingRui-Manager/${BuildConfig.VERSION_NAME}")
            }
            val response = connection!!.responseCode
            if (response in 300..399) {
                if (redirectCount == 6) throw IOException("GitHub 下载重定向次数过多")
                val location = connection!!.getHeaderField("Location") ?: throw IOException("GitHub 下载响应缺少跳转地址")
                current = URL(current, location)
                connection!!.disconnect(); connection = null
                return@repeat
            }
            if (response != HttpURLConnection.HTTP_OK) throw IOException("GitHub 下载失败：HTTP $response")
            val declaredSize = connection!!.contentLengthLong
            val maxSize = 1024L * 1024L * 1024L
            if (declaredSize > maxSize) throw IOException("APK 大小超过 1 GB 限制")
            val coroutineContext = currentCoroutineContext()
            FileOps.atomicWrite(target) { output ->
                connection!!.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > maxSize) throw IOException("APK 大小超过 1 GB 限制")
                        output.write(buffer, 0, count)
                    }
                    if (declaredSize >= 0 && total != declaredSize) throw IOException("APK 下载不完整")
                    if (total == 0L) throw IOException("下载文件为空")
                }
            }
            val info = Apks.parse(context, target)
            if (!info.valid) throw IOException("下载文件不是有效的、带签名的 APK")
            if (info.pkg != context.packageName) throw IOException("下载 APK 的包名与星瑞管家不一致")
            if (info.versionCode <= Apks.currentVersionCode(context)) throw IOException("下载版本未高于当前安装版本")
            return target
        }
        throw IOException("无法完成 GitHub 下载")
    } catch (error: CancellationException) {
        FileOps.delete(target)
        throw error
    } catch (error: Exception) {
        FileOps.delete(target)
        throw error
    } finally { connection?.disconnect() }
}

@Composable
private fun SystemCard(title: String, modifier: Modifier, headerAction: (@Composable () -> Unit)? = null,
                       body: @Composable ColumnScope.() -> Unit, actions: @Composable () -> Unit) {
    GlassCard(modifier.fillMaxHeight(), if (headerAction == null) title else null) {
        if (headerAction != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                headerAction()
            }
        }
        HorizontalDivider(color = Alive.Stroke)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp), content = body)
        Box(Modifier.padding(bottom = 10.dp)) { actions() }
    }
}

@Composable
private fun permissionRows(context: Context, requestRuntime: (String) -> Unit) {
    val permissions = listOf(
        (if (Build.VERSION.SDK_INT >= 33 && context.applicationInfo.targetSdkVersion >= 33) "android.permission.READ_MEDIA_IMAGES" else "android.permission.READ_EXTERNAL_STORAGE") to "读取图片 / 文件",
        (if (Build.VERSION.SDK_INT >= 33 && context.applicationInfo.targetSdkVersion >= 33) "android.permission.READ_MEDIA_VIDEO" else "android.permission.WRITE_EXTERNAL_STORAGE") to "读取视频 / 文件",
        "android.permission.MANAGE_EXTERNAL_STORAGE" to "管理所有文件",
        "android.permission.REQUEST_INSTALL_PACKAGES" to "允许安装更新",
        "android.permission.WRITE_SECURE_SETTINGS" to "安全设置（ADB 开关）",
        "android.permission.INSTALL_PACKAGES" to "静默安装应用",
        "android.permission.DUMP" to "系统诊断",
        "android.permission.READ_LOGS" to "读取系统日志",
        "android.car.permission.CAR_SPEED" to "车速数据",
        "android.car.permission.CAR_MILEAGE" to "里程数据",
        "android.car.permission.CAR_ENERGY" to "能耗数据",
        "android.car.permission.CAR_TIRES" to "胎压数据",
        "android.car.permission.CAR_INFO" to "车辆基本信息",
        "android.car.permission.CAR_VENDOR_EXTENSION" to "车机扩展属性（方向盘输入）",
    )
    permissions.forEach { (permission, label) ->
        val granted = (permission == "android.permission.MANAGE_EXTERNAL_STORAGE" && Build.VERSION.SDK_INT < 30) || Collector.granted(context, permission)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyMedium)
                Text(if (granted) "已授权" else "未授权", style = MaterialTheme.typography.bodySmall, color = if (granted) Alive.Blue else Alive.Amber)
            }
            if (granted) Text("已完成", style = MaterialTheme.typography.labelMedium, color = Alive.Muted)
            else TextButton(onClick = {
                val runtime = permission in setOf("android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE",
                    "android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO", "android.permission.POST_NOTIFICATIONS")
                when {
                    runtime -> requestRuntime(permission)
                    permission == "android.permission.MANAGE_EXTERNAL_STORAGE" && Build.VERSION.SDK_INT >= 30 -> runCatching {
                        context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")))
                    }
                    permission == "android.permission.PACKAGE_USAGE_STATS" -> runCatching {
                        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    }
                    permission == "android.permission.REQUEST_INSTALL_PACKAGES" && Build.VERSION.SDK_INT >= 26 -> runCatching {
                        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                    }
                    else -> {
                        val command = "adb shell pm grant ${context.packageName} $permission"
                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("permission", command))
                        android.widget.Toast.makeText(context, "已复制授权命令；签名级/车厂权限通常必须由系统签名或车厂策略授予", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }) { Text("获取授权") }
        }
    }
}

private suspend fun openSystem(context: Context, kind: String): Boolean {
    val actions = when (kind) {
        "developer" -> listOf(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, Settings.ACTION_SETTINGS)
        "apps" -> listOf(Settings.ACTION_APPLICATION_SETTINGS, Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)
        else -> listOf(Settings.ACTION_SETTINGS)
    }
    val intents = actions.map(::Intent) + Intent().setComponent(ComponentName("com.flyme.auto.settings", "com.flyme.auto.settings.SettingsActivity"))
    for (intent in intents) {
        if (context.packageManager.resolveActivity(intent, 0) == null) continue
        try {
            context.startActivity(intent)
            delay(1500)
            if ((context as? Activity)?.hasWindowFocus() != true) return true
        } catch (_: Exception) { }
    }
    return false
}
