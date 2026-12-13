package com.xingrui.manager.ui

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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

internal data class FileEntry(val file: File, val directory: Boolean, val bytes: Long, val modified: Long)
internal data class FilesState(
    val volumes: List<Storage.Vol> = emptyList(), val dvr: List<File> = emptyList(), val current: File? = null,
    val entries: List<FileEntry> = emptyList(), val selected: Set<File> = emptySet(), val selecting: Boolean = false,
    val loading: Boolean = false, val busy: Boolean = false, val message: String = "",
)

class FilesViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(FilesState())
    internal val state = _state.asStateFlow()
    private var loadJob: Job? = null
    init { refresh() }
    fun refresh() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            try {
                val result = withContext(Dispatchers.IO) {
                    val app = getApplication<Application>()
                    Triple(Storage.volumes(app), Storage.dvrDirs(app), File(Environment.getExternalStorageDirectory(), "Download"))
                }
                _state.update { it.copy(volumes = result.first, dvr = result.second) }
                val dir = _state.value.current ?: result.first.firstOrNull()?.root ?: result.third
                load(dir)
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) { _state.update { it.copy(loading = false, message = e.message.orEmpty()) } }
        }
    }
    private fun withinStorage(dir: File): Boolean = _state.value.volumes.any { FileOps.isInside(it.root, dir) }
    private suspend fun load(dir: File) {
        val entries = withContext(Dispatchers.IO) {
            require(withinStorage(dir.canonicalFile)) { "只能浏览已检测到的用户存储卷" }
            val files = dir.listFiles() ?: error("无法读取目录；请检查存储权限或挂载状态")
            files.map { FileEntry(it, it.isDirectory, if (it.isFile) it.length() else 0L, it.lastModified()) }
                .sortedWith(compareByDescending<FileEntry> { it.directory }.thenBy { it.file.name.lowercase() })
        }
        _state.update { it.copy(current = dir, entries = entries, selected = emptySet(), selecting = false, loading = false, message = "") }
    }
    fun navigate(dir: File) {
        if (_state.value.busy) return
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            try { load(dir) }
            catch (c: CancellationException) { throw c }
            catch (e: Exception) { _state.update { it.copy(loading = false, message = e.message.orEmpty()) } }
        }
    }
    fun up() { _state.value.current?.parentFile?.takeIf(::withinStorage)?.let(::navigate) }
    fun canUp() = _state.value.current?.parentFile?.let(::withinStorage) == true
    fun selectionMode() { _state.update { it.copy(selecting = !it.selecting, selected = emptySet()) } }
    fun toggle(file: File) { _state.update { it.copy(selecting = true, selected = if (file in it.selected) it.selected - file else it.selected + file) } }
    fun selectAll() { _state.update { it.copy(selected = if (it.selected.size == it.entries.size) emptySet() else it.entries.map { entry -> entry.file }.toSet()) } }
    fun operate(operation: String, files: List<File>, destination: File? = null) = viewModelScope.launch {
        if (_state.value.busy || files.isEmpty()) return@launch
        _state.update { it.copy(busy = true, message = "正在处理 ${files.size} 项…") }
        var completed = 0
        val failures = mutableListOf<String>()
        try {
            withContext(Dispatchers.IO) {
                for (file in files) {
                    ensureActive()
                    try {
                        when (operation) {
                            "delete" -> check(FileOps.delete(file)) { "删除失败" }
                            "copy" -> FileOps.copy(file, requireNotNull(destination))
                            "move" -> check(FileOps.move(file, requireNotNull(destination))) { "移动未完整完成" }
                        }
                        completed++
                    } catch (e: Exception) { failures += "${file.name}：${e.message}" }
                }
            }
            _state.value.current?.let { load(it) }
            _state.update { it.copy(message = "完成 $completed / ${files.size} 项" + if (failures.isEmpty()) "" else "\n${failures.take(2).joinToString("\n")}") }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            _state.update { it.copy(loading = false, message = "已处理 $completed 项；刷新失败：${error.message}") }
        } finally { _state.update { it.copy(busy = false) } }
    }
    fun open(file: File, share: Boolean = false) {
        try {
            val app = getApplication<Application>()
            val uri = FileProviderLite.uriFor(app, file)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "application/octet-stream"
            val intent = if (share) Intent(Intent.ACTION_SEND).apply { type = mime; putExtra(Intent.EXTRA_STREAM, uri) }
                else Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
            intent.clipData = ClipData.newRawUri(file.name, uri)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(Intent.createChooser(intent, if (share) "分享文件" else "打开文件").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) { _state.update { it.copy(message = e.message ?: "没有可打开此文件的应用") } }
    }
    fun install(file: File) = viewModelScope.launch {
        val error = withContext(Dispatchers.IO) { Apks.install(getApplication(), file) }
        _state.update { it.copy(message = error ?: Apks.lastMessage) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FilesScreen(vm: FilesViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var delete by remember { mutableStateOf<List<File>>(emptyList()) }
    var destinationMode by remember { mutableStateOf<String?>(null) }
    var apk by remember { mutableStateOf<File?>(null) }
    var openSwipe by remember { mutableStateOf<String?>(null) }
    var fileMenu by remember { mutableStateOf<File?>(null) }
    LifecycleStartEffect(vm, LocalStoragePermissionsVersion.current) { vm.refresh(); onStopOrDispose { } }
    BackHandler(state.selecting || vm.canUp()) { if (state.selecting) vm.selectionMode() else vm.up() }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        GlassCard(Modifier.width(225.dp).fillMaxHeight(), "存储位置") {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                state.volumes.forEach { volume ->
                    ActionButton(volume.label, { vm.navigate(volume.root) }, Modifier.fillMaxWidth(), enabled = volume.readable && !state.busy)
                    StatusNote(if (volume.readable) "${Storage.size(ctx, volume.free())} 可用" else "不可读 · 未挂载给 Android")
                }
                HorizontalDivider(color = Alive.Stroke)
                ActionButton("下载", { vm.navigate(File(Environment.getExternalStorageDirectory(), "Download")) }, Modifier.fillMaxWidth())
                Text("行车记录仪", style = MaterialTheme.typography.titleMedium)
                if (state.dvr.isEmpty()) StatusNote("未检测到可读取的录像目录")
                state.dvr.forEach { directory -> ActionButton(directory.name, { vm.navigate(directory) }, Modifier.fillMaxWidth()) }
            }
            ActionButton("刷新存储卷", vm::refresh, Modifier.fillMaxWidth(), enabled = !state.busy)
        }
        GlassCard(Modifier.weight(1f).fillMaxHeight()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton("返回", vm::up, enabled = vm.canUp() && !state.busy)
                Text(state.current?.path ?: "正在读取…", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${state.entries.size} 项", color = Alive.Muted)
                ActionButton(if (state.selecting) "取消多选" else "多选", vm::selectionMode, enabled = !state.busy)
            }
            if (state.loading || state.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Alive.Blue)
            HorizontalDivider(color = Alive.Stroke)
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(state.entries, key = { it.file.path }) { entry ->
                    val file = entry.file
                    val content: @Composable () -> Unit = {
                        Row(Modifier.fillMaxWidth().combinedClickable(onClick = {
                            if (state.selecting) vm.toggle(file) else if (entry.directory) vm.navigate(file)
                            else if (file.extension.equals("apk", true)) apk = file else vm.open(file)
                        }, onLongClick = { vm.toggle(file) }).padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (state.selecting) Checkbox(file in state.selected, onCheckedChange = { vm.toggle(file) })
                            LineIcon(Storage.iconOf(file), tint = if (entry.directory) Alive.Cyan else Alive.Muted)
                            Column(Modifier.weight(1f)) {
                                Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${if (entry.directory) "文件夹" else Storage.size(ctx, entry.bytes)} · ${Storage.time(entry.modified)}", color = Alive.Muted, style = MaterialTheme.typography.bodySmall)
                            }
                            if (!state.selecting && !entry.directory) ActionButton("更多", { fileMenu = file }, enabled = !state.busy)
                        }
                    }
                    if (state.selecting || state.busy) content()
                    else SwipeDeleteRow(file.path, openSwipe, { openSwipe = it }, { delete = listOf(file) }, content = content)
                }
                if (state.entries.isEmpty() && !state.loading) item { StatusNote("目录为空，或当前目录没有可列出的文件。") }
            }
            HorizontalDivider(color = Alive.Stroke)
            if (state.selecting) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("已选 ${state.selected.size}", color = Alive.Muted)
                ActionButton("全选", vm::selectAll, enabled = !state.busy)
                ActionButton("复制", { destinationMode = "copy" }, enabled = state.selected.isNotEmpty() && !state.busy)
                ActionButton("移动", { destinationMode = "move" }, enabled = state.selected.isNotEmpty() && !state.busy)
                ActionButton("删除", { delete = state.selected.toList() }, enabled = state.selected.isNotEmpty() && !state.busy, danger = true)
            }
            StatusNote(state.message, state.message.contains("失败") || state.message.contains("禁止"))
        }
    }
    if (delete.isNotEmpty()) {
        val files = delete
        ConfirmDialog("删除 ${files.size} 项", "${files.take(4).joinToString("\n") { it.name }}\n文件夹将连同其内容删除，此操作无法撤销。系统路径、符号链接及记录仪数据会被保护。", { delete = emptyList() }) { vm.operate("delete", files) }
    }
    destinationMode?.let { operation ->
        FolderChooser(state.volumes.map { it.root }, state.current, { destinationMode = null }) { target ->
            destinationMode = null; vm.operate(operation, state.selected.toList(), target)
        }
    }
    apk?.let { file -> ConfirmDialog("安装 APK", "安装 ${file.name}？将按当前权限使用系统安装器或安装会话。", { apk = null }) { vm.install(file) } }
    fileMenu?.let { file -> AlertDialog(onDismissRequest = { fileMenu = null }, title = { Text(file.name) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("打开", { fileMenu = null; vm.open(file) }, Modifier.fillMaxWidth())
            ActionButton("分享", { fileMenu = null; vm.open(file, true) }, Modifier.fillMaxWidth())
            ActionButton("选择以复制或移动", { fileMenu = null; vm.toggle(file) }, Modifier.fillMaxWidth())
        }
    }, confirmButton = { TextButton(onClick = { fileMenu = null }) { Text("关闭") } }) }
}

@Composable
private fun FolderChooser(roots: List<File>, initial: File?, onDismiss: () -> Unit, onChoose: (File) -> Unit) {
    var current by remember { mutableStateOf(initial ?: roots.firstOrNull()) }
    var error by remember { mutableStateOf("") }
    var directories by remember { mutableStateOf<List<File>>(emptyList()) }
    LaunchedEffect(current) {
        val result = withContext(Dispatchers.IO) {
            runCatching { current?.listFiles()?.filter { child -> child.isDirectory && runCatching { FileOps.requireWritable(child, true) }.isSuccess }?.sortedBy { it.name.lowercase() }.orEmpty() }
        }
        error = result.exceptionOrNull()?.message.orEmpty()
        directories = result.getOrDefault(emptyList())
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("选择目标文件夹") }, text = {
        Column(Modifier.heightIn(max = 350.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { roots.forEach { root -> ActionButton(root.name.ifBlank { "存储" }, { current = root }) } }
            Text(current?.path.orEmpty(), style = MaterialTheme.typography.bodySmall, maxLines = 2)
            current?.parentFile?.takeIf { parent -> roots.any { FileOps.isInside(it, parent) } }?.let { parent -> ActionButton("上一级", { current = parent }) }
            LazyColumn(Modifier.weight(1f, fill = false)) { items(directories, key = { it.path }) { folder -> ActionButton("▸ ${folder.name}", { current = folder }, Modifier.fillMaxWidth()) } }
            StatusNote(error, true)
        }
    }, confirmButton = { TextButton(onClick = { current?.let(onChoose) }, enabled = current != null) { Text("选择此目录") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}
