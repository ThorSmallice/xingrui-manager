package com.xingrui.manager.ui

import android.app.Application
import android.content.*
import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xingrui.manager.*
import com.xingrui.manager.R
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File

internal data class AppRow(
    val pkg: String, val label: String, val icon: Drawable?, val installed: Apps.Item?,
    val candidate: Apks.Info? = null, val source: String = "已安装",
) {
    val installable get() = candidate != null && (installed == null || candidate.versionCode > installed.versionCode)
}
internal data class AppsState(
    val rows: List<AppRow> = emptyList(), val loading: Boolean = false, val busy: Set<String> = emptySet(),
    val message: String = "", val ram: LongArray = longArrayOf(0, 0),
)

class AppsViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(AppsState())
    internal val state = _state.asStateFlow()
    private val imported = java.util.concurrent.CopyOnWriteArrayList<File>()
    private var scanJob: Job? = null
    private val resultListener = InstallReceiver.Listener { _, text ->
        _state.update { it.copy(busy = emptySet(), message = text) }; refresh()
    }
    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { refresh() }
    }
    init {
        InstallReceiver.listener = resultListener
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addAction(Intent.ACTION_PACKAGE_REPLACED); addDataScheme("package")
        }
        ContextCompat.registerReceiver(app, packageReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        refresh()
    }
    fun refresh() {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            try {
                val rows = runInterruptible(Dispatchers.IO) {
                    val ctx = getApplication<Application>()
                    val map = linkedMapOf<String, AppRow>()
                    Apps.installed(ctx).filter { !it.system }.forEach { map[it.pkg] = AppRow(it.pkg, it.label, it.icon, it) }
                    val candidates = mutableListOf<Pair<File, String>>()
                    Storage.volumes(ctx).forEach { volume ->
                        ensureActive()
                        if (volume.readable) Storage.scanApks(volume.root, 4).forEach { candidates += it to volume.label }
                    }
                    candidates += imported.map { it to "手动选择" }
                    val seen = mutableSetOf<String>()
                    for ((file, source) in candidates) {
                        ensureActive()
                        if (!seen.add(file.canonicalPath)) continue
                        val info = Apks.parse(ctx, file)
                        if (!info.valid) continue
                        val existing = map[info.pkg]
                        if (existing?.candidate != null && existing.candidate.versionCode >= info.versionCode) continue
                        map[info.pkg] = AppRow(info.pkg, info.label, info.icon ?: existing?.icon, existing?.installed, info, source)
                    }
                    map.values.sortedWith(compareByDescending<AppRow> { it.installable }.thenBy { it.label.lowercase() })
                }
                val ram = withContext(Dispatchers.IO) { Apps.ram(getApplication()) }
                _state.update { it.copy(rows = rows, loading = false, ram = ram) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { _state.update { it.copy(loading = false, message = error.message ?: "扫描失败") } }
        }
    }
    fun import(uri: Uri) = viewModelScope.launch {
        val app = getApplication<Application>()
        val target = File(app.cacheDir, "picked-${System.nanoTime()}.apk")
        var retained = false
        try {
            runInterruptible(Dispatchers.IO) {
                FileOps.atomicWrite(target) { output ->
                    app.contentResolver.openInputStream(uri)?.use { FileOps.copyBytes(it, output) } ?: error("无法读取安装包")
                }
            }
            ensureActive()
            imported += target
            retained = true
            refresh()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { _state.update { it.copy(message = error.message.orEmpty()) } }
        finally { if (!retained) withContext(NonCancellable + Dispatchers.IO) { FileOps.delete(target) } }
    }
    internal fun install(row: AppRow) = viewModelScope.launch {
        val file = row.candidate?.file ?: return@launch
        if (_state.value.busy.isNotEmpty()) return@launch
        _state.update { it.copy(busy = it.busy + row.pkg, message = "正在提交安装…") }
        val error = withContext(Dispatchers.IO) { Apks.install(getApplication(), file) }
        _state.update { it.copy(message = error ?: Apks.lastMessage, busy = if (error != null || !Apks.hasInstallPackages(getApplication())) it.busy - row.pkg else it.busy) }
    }
    fun cleanBackground() = viewModelScope.launch {
        val result = withContext(Dispatchers.IO) {
            val app = getApplication<Application>()
            Apps.running(app).filter { !it.system }.count { Apps.kill(app, it.pkg) == 0 }
        }
        _state.update { it.copy(message = "已向 $result 个用户应用提交后台清理请求；实际回收由系统决定") }; refresh()
    }
    fun open(pkg: String) { Apps.open(getApplication(), pkg); _state.update { it.copy(message = Apps.lastError) } }
    fun uninstall(pkg: String) { Apps.uninstall(getApplication(), pkg); _state.update { it.copy(message = Apps.lastError) } }
    override fun onCleared() {
        if (InstallReceiver.listener === resultListener) InstallReceiver.listener = null
        getApplication<Application>().unregisterReceiver(packageReceiver)
        imported.forEach { it.delete() }
        super.onCleared()
    }
}

@Composable
fun AppsScreen(vm: AppsViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::import) }
    var details by remember { mutableStateOf<AppRow?>(null) }
    var install by remember { mutableStateOf<AppRow?>(null) }
    var uninstall by remember { mutableStateOf<AppRow?>(null) }
    var cleanup by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    LifecycleStartEffect(vm, LocalStoragePermissionsVersion.current) { vm.refresh(); onStopOrDispose { } }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("应用管理", style = MaterialTheme.typography.headlineSmall)
            Text("${state.rows.size} 个 · ${state.rows.count { it.installable }} 个可安装 / 升级", color = Alive.Muted, modifier = Modifier.weight(1f))
            ActionButton("选择 APK", { picker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) })
            ActionButton(if (state.loading) "扫描中…" else "重新扫描", vm::refresh, enabled = !state.loading)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            OutlinedTextField(value = query, onValueChange = { query = it }, modifier = Modifier.weight(1f), label = { Text("搜索应用名或包名") }, singleLine = true)
            Text("内存可用 ${Storage.size(context, state.ram[1])} / ${Storage.size(context, state.ram[0])}", color = Alive.Muted)
            ActionButton("清理用户应用后台", { cleanup = true })
        }
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Alive.Blue)
        StatusNote(state.message)
        val filtered = state.rows.filter { query.isBlank() || it.label.contains(query, true) || it.pkg.contains(query, true) }
        if (filtered.isEmpty() && !state.loading) StatusNote("未找到应用或可读取的 APK。可手动选择安装包，或在系统设置中授予存储访问。")
        LazyVerticalGrid(GridCells.Adaptive(300.dp), Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(filtered, key = { it.pkg }) { row ->
                GlassCard(Modifier.fillMaxWidth().clickable { details = row }) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        val bitmap = remember(row.icon) { runCatching { row.icon?.toBitmap(64, 64)?.asImageBitmap() }.getOrNull() }
                        if (bitmap != null) Image(bitmap, null, Modifier.size(40.dp)) else LineIcon(R.drawable.ic_apk, Modifier.size(40.dp))
                        Column(Modifier.weight(1f)) {
                            Text(row.label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(row.pkg, style = MaterialTheme.typography.bodySmall, color = Alive.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Text("${row.candidate?.versionName ?: row.installed?.versionName.orEmpty()} · ${row.source}", color = Alive.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (row.installable) ActionButton(if (row.pkg in state.busy) "安装中…" else if (row.installed == null) "安装" else "升级",
                            { install = row }, Modifier.weight(1f), primary = true, enabled = row.pkg !in state.busy)
                        else ActionButton("打开", { vm.open(row.pkg) }, Modifier.weight(1f), enabled = row.installed != null)
                        ActionButton("详情", { details = row })
                        if (row.installed != null && Apps.canUninstall(context, row.pkg)) ActionButton("卸载", { uninstall = row }, danger = true)
                    }
                }
            }
        }
    }
    install?.let { row -> ConfirmDialog("${if (row.installed == null) "安装" else "升级"} ${row.label}", "来源：${row.source}\n${row.candidate?.file?.name}\n仅安装所选 APK；自更新会校验版本和完整签名并备份当前版本。", { install = null }) { vm.install(row) } }
    uninstall?.let { row -> ConfirmDialog("卸载 ${row.label}", "将由系统卸载此用户应用，应用数据可能随之删除。", { uninstall = null }) { vm.uninstall(row.pkg) } }
    if (cleanup) ConfirmDialog("清理用户应用后台", "向可管理的用户应用提交后台清理请求？系统和车机核心应用会被排除。", { cleanup = false }, vm::cleanBackground)
    details?.let { row ->
        AlertDialog(onDismissRequest = { details = null }, title = { Text(row.label) }, text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                KeyValue("包名", row.pkg)
                KeyValue("已安装版本", row.installed?.let { "${it.versionName} (${it.versionCode})" } ?: "未安装")
                row.candidate?.let { apk ->
                    KeyValue("APK 版本", "${apk.versionName} (${apk.versionCode})")
                    KeyValue("最低 / 目标 SDK", "${apk.minSdk} / ${apk.targetSdk}")
                    KeyValue("文件大小", Storage.size(context, apk.size))
                    Text("签名 SHA-256", color = Alive.Muted); Text(apk.signer, style = MaterialTheme.typography.bodySmall)
                    Text("声明权限", color = Alive.Muted); Text(apk.perms.joinToString("\n").ifEmpty { "无" }, style = MaterialTheme.typography.bodySmall)
                }
            }
        }, confirmButton = { TextButton(onClick = { details = null }) { Text("关闭") } }, dismissButton = {
            val file = row.candidate?.file ?: row.installed?.apkPath?.let(::File)
            if (file != null) TextButton(onClick = {
                runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "application/vnd.android.package-archive"; val uri = FileProviderLite.uriFor(context, file)
                    putExtra(Intent.EXTRA_STREAM, uri); clipData = ClipData.newRawUri("APK", uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, "分享安装包")) }
            }) { Text("分享 APK") }
        })
    }
}
