package com.xingrui.manager.ui

import android.app.Application
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Environment
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xingrui.manager.FileOps
import com.xingrui.manager.Storage
import com.xingrui.manager.VideoWallpaperPrefs
import com.xingrui.manager.VideoWallpaperService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.util.ArrayDeque
import java.util.Locale

private val wallpaperExtensions = setOf("png", "jpg", "jpeg", "mp4")
private fun File.isWallpaperMedia(): Boolean = isFile && extension.lowercase(Locale.ROOT) in wallpaperExtensions

internal data class MediaChoice(val file: File, val location: String)
internal data class WallpaperState(
    val folder: File? = null,
    val wallpapers: List<File> = emptyList(),
    val candidates: List<MediaChoice> = emptyList(),
    val selected: File? = null,
    val selectedWallpapers: Set<String> = emptySet(),
    val selectionMode: Boolean = false,
    val preview: File? = null,
    val chooserOpen: Boolean = false,
    val scanning: Boolean = false,
    val busy: Boolean = false,
    val message: String = "",
)

class WallpaperViewModel(app: Application) : AndroidViewModel(app) {
    private val mutable = MutableStateFlow(WallpaperState())
    internal val state = mutable.asStateFlow()
    private var job: Job? = null
    fun message(text: String) { mutable.update { it.copy(message = text) } }

    init { refresh() }

    fun refresh() {
        job?.cancel()
        job = viewModelScope.launch {
            mutable.update { it.copy(busy = true) }
            try {
                val dir = withContext(Dispatchers.IO) {
                    val app = getApplication<Application>()
                    Storage.volumes(app)
                    FileOps.ensureDirectory(File(Environment.getExternalStorageDirectory(), "Wallpaper"))
                }
                val videoError = getApplication<Application>()
                    .getSharedPreferences(VideoWallpaperPrefs.FILE, 0)
                    .getString(VideoWallpaperPrefs.LAST_ERROR, "").orEmpty()
                val files = withContext(Dispatchers.IO) {
                    dir.listFiles()?.filter { it.isWallpaperMedia() && !Files.isSymbolicLink(it.toPath()) }
                        ?.sortedByDescending { it.lastModified() }.orEmpty()
                }
                mutable.update { it.copy(folder = dir, wallpapers = files, busy = false, message = videoError) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                mutable.update { it.copy(busy = false, message = error.message ?: "无法打开 Wallpaper 文件夹") }
            }
        }
    }

    fun openChooser() {
        if (mutable.value.busy || mutable.value.scanning) return
        mutable.update { it.copy(chooserOpen = true, scanning = true, selected = null, candidates = emptyList(), message = "正在扫描 DCIM 和外置存储…") }
        job?.cancel()
        job = viewModelScope.launch {
            try {
                val choices = withContext(Dispatchers.IO) { scanSources() }
                mutable.update { it.copy(candidates = choices, scanning = false, message = if (choices.isEmpty()) "没有找到 PNG、JPG、JPEG 或 MP4 文件" else "找到 ${choices.size} 个媒体文件") }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                mutable.update { it.copy(scanning = false, message = error.message ?: "扫描媒体文件失败") }
            }
        }
    }

    private suspend fun scanSources(): List<MediaChoice> {
        val app = getApplication<Application>()
        val volumes = Storage.volumes(app)
        val found = linkedMapOf<String, MediaChoice>()
        for (volume in volumes) {
            currentCoroutineContext().ensureActive()
            if (!volume.readable) continue
            val root = if (volume.removable) volume.root else File(volume.root, "DCIM")
            if (!root.isDirectory || !root.canRead()) continue
            val canonicalRoot = try { root.canonicalFile } catch (_: IOException) { continue }
            val pending = ArrayDeque<File>()
            pending.add(canonicalRoot)
            while (pending.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                val dir = pending.removeLast()
                val children = try { dir.listFiles()?.sortedBy { it.name.lowercase(Locale.ROOT) } } catch (_: SecurityException) { null } ?: continue
                for (child in children) {
                    if (Files.isSymbolicLink(child.toPath())) continue
                    val canonical = try { child.canonicalFile } catch (_: IOException) { continue }
                    if (!FileOps.isInside(canonicalRoot, canonical)) continue
                    if (child.isDirectory) {
                        if (!child.name.startsWith(".") && child.name != "Android") pending.add(child)
                    } else if (child.isWallpaperMedia() && child.canRead()) {
                        found.putIfAbsent(canonical.path, MediaChoice(canonical, volume.label))
                    }
                }
            }
        }
        return found.values.sortedByDescending { it.file.lastModified() }
    }

    fun select(file: File) { mutable.update { it.copy(selected = file) } }
    fun dismissChooser() { mutable.update { it.copy(chooserOpen = false, selected = null) } }
    fun dismissPreview() { mutable.update { it.copy(preview = null) } }
    fun toggleSelectionMode() = mutable.update { it.copy(selectionMode = !it.selectionMode, selectedWallpapers = emptySet()) }
    fun toggleWallpaperSelection(file: File) = mutable.update {
        val path = file.absolutePath
        val selected = if (path in it.selectedWallpapers) it.selectedWallpapers - path else it.selectedWallpapers + path
        it.copy(selectedWallpapers = selected)
    }
    fun deleteSelected() {
        val paths = mutable.value.selectedWallpapers.toList()
        if (paths.isEmpty() || mutable.value.busy) return
        mutable.update { it.copy(busy = true, message = "正在删除壁纸…") }
        job?.cancel()
        job = viewModelScope.launch {
            val deleted = withContext(Dispatchers.IO) {
                paths.count { path ->
                    val file = File(path)
                    val folder = mutable.value.folder?.canonicalFile ?: return@count false
                    runCatching { file.canonicalFile.parentFile == folder && FileOps.delete(file) }.getOrDefault(false)
                }
            }
            mutable.update { it.copy(
                busy = false,
                selectionMode = false,
                selectedWallpapers = emptySet(),
                wallpapers = it.wallpapers.filterNot { file -> paths.contains(file.absolutePath) },
                message = "已删除 $deleted / ${paths.size} 张壁纸",
            ) }
        }
    }
    fun selectAllWallpapers() = mutable.update { it.copy(selectedWallpapers = it.wallpapers.map(File::getAbsolutePath).toSet()) }
    fun preview(file: File) {
        mutable.update { it.copy(preview = file, message = "") }
    }

    fun importAndSet() {
        val source = mutable.value.selected ?: return
        val folder = mutable.value.folder ?: return
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true, message = "正在复制壁纸…") }
        job?.cancel()
        job = viewModelScope.launch {
            try {
                val copied = withContext(Dispatchers.IO) {
                    Storage.volumes(getApplication())
                    val target = FileOps.unique(folder, source.name)
                    FileOps.atomicWrite(target) { output ->
                        Files.newInputStream(source.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { input ->
                            input.copyTo(output, 64 * 1024)
                        }
                    }
                    target
                }
                mutable.update { it.copy(chooserOpen = false, selected = null) }
                val applied = setAsWallpaper(copied)
                mutable.update { it.copy(busy = false, wallpapers = (it.wallpapers + copied).distinctBy(File::getAbsolutePath), message = applied) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { mutable.update { it.copy(busy = false, message = error.message ?: "壁纸复制或设置失败") } }
        }
    }

    fun setExisting(file: File) {
        if (mutable.value.busy) return
        mutable.update { it.copy(preview = null, busy = true, message = "正在设置壁纸…") }
        job?.cancel()
        job = viewModelScope.launch {
            val message = try { setAsWallpaper(file) }
            catch (error: Exception) { error.message ?: "设置壁纸失败" }
            mutable.update { it.copy(busy = false, message = message) }
        }
    }

    private suspend fun setAsWallpaper(file: File): String {
        if (!file.isFile) throw IOException("壁纸文件不存在")
        val app = getApplication<Application>()
        if (file.extension.equals("mp4", true)) {
            app.getSharedPreferences(VideoWallpaperPrefs.FILE, 0).edit()
                .putString(VideoWallpaperPrefs.VIDEO_PATH, file.absolutePath)
                .remove(VideoWallpaperPrefs.LAST_ERROR).apply()
            val active = WallpaperManager.getInstance(app).wallpaperInfo?.component ==
                ComponentName(app, VideoWallpaperService::class.java)
            if (active) return "已切换动态壁纸，返回桌面后播放；播放错误会在壁纸页显示"
            withContext(Dispatchers.Main) { openVideoWallpaperPreview(file) }
            return "已打开动态壁纸系统预览，请在系统界面确认设为桌面壁纸"
        }
        withContext(Dispatchers.IO) {
            Files.newInputStream(file.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { input ->
                WallpaperManager.getInstance(app).setStream(input, null, true, WallpaperManager.FLAG_SYSTEM)
            }
        }
        return "已设为桌面壁纸"
    }

    private fun openVideoWallpaperPreview(file: File) {
        val app = getApplication<Application>()
        app.getSharedPreferences(VideoWallpaperPrefs.FILE, 0).edit()
            .putString(VideoWallpaperPrefs.VIDEO_PATH, file.absolutePath)
            .remove(VideoWallpaperPrefs.LAST_ERROR).apply()
        val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, ComponentName(app, VideoWallpaperService::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { app.startActivity(intent) }
        catch (error: Exception) { throw IOException("无法打开动态壁纸预览：${error.message.orEmpty()}", error) }
    }
}

@Composable
private fun MediaThumbnail(file: File, modifier: Modifier = Modifier, showVideoMark: Boolean = true) {
    var bitmap by remember(file.absolutePath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(file.absolutePath, file.lastModified()) {
        bitmap = withContext(Dispatchers.IO) { decodeThumbnail(file) }
    }
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(Alive.Control), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it.asImageBitmap(), contentDescription = file.name, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (bitmap == null) Text("壁纸", color = Alive.Muted)
        if (showVideoMark && file.extension.equals("mp4", true)) {
            Text("MP4", Modifier.align(Alignment.BottomEnd).padding(7.dp)
                .background(Color.Black.copy(alpha = .72f), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
                color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
        }
    }
}

private fun decodeThumbnail(file: File): Bitmap? = try {
    if (file.extension.equals("mp4", true)) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            retriever.getFrameAtTime(500_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } finally { runCatching { retriever.release() } }
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val width = bounds.outWidth.coerceAtLeast(1)
        val height = bounds.outHeight.coerceAtLeast(1)
        var sample = 1
        while (width / sample > 640 || height / sample > 420) sample *= 2
        BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    }
} catch (_: Exception) { null }

@Composable
fun WallpaperScreen(vm: WallpaperViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf(false) }
    LifecycleStartEffect(vm, LocalStoragePermissionsVersion.current) { vm.refresh(); onStopOrDispose { } }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("壁纸", style = MaterialTheme.typography.headlineSmall)
            Text("${state.wallpapers.size} 张 · Wallpaper", color = Alive.Muted, modifier = Modifier.weight(1f))
            if (state.selectionMode) {
                ActionButton("全选", vm::selectAllWallpapers, enabled = !state.busy && state.wallpapers.isNotEmpty())
                ActionButton("删除 (${state.selectedWallpapers.size})", { confirmDelete = true }, danger = true,
                    enabled = !state.busy && state.selectedWallpapers.isNotEmpty())
                ActionButton("取消", vm::toggleSelectionMode, enabled = !state.busy)
            } else ActionButton("选择", vm::toggleSelectionMode, enabled = !state.busy && state.wallpapers.isNotEmpty())
            ActionButton("新增", vm::openChooser, primary = true, enabled = !state.busy && !state.scanning)
            ActionButton("刷新", vm::refresh, enabled = !state.busy)
        }
        StatusNote(state.message)
        if (state.busy || state.scanning) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Alive.Blue)
        if (state.wallpapers.isEmpty() && !state.busy) StatusNote("壁纸会保存在内部存储根目录的 Wallpaper 文件夹中。点击新增，从 DCIM 或外置存储选择图片、视频。")
        LazyVerticalGrid(GridCells.Adaptive(190.dp), Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(state.wallpapers, key = { it.absolutePath }) { file ->
                val selected = file.absolutePath in state.selectedWallpapers
                Card(Modifier.fillMaxWidth().clickable {
                    if (state.selectionMode) vm.toggleWallpaperSelection(file) else vm.preview(file)
                }.then(if (selected) Modifier.border(2.dp, Alive.Blue, RoundedCornerShape(16.dp)) else Modifier),
                    colors = CardDefaults.cardColors(containerColor = if (selected) Alive.Selection else Alive.Card)) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box {
                            MediaThumbnail(file, Modifier.fillMaxWidth().aspectRatio(1.58f))
                            if (state.selectionMode) Checkbox(checked = selected, onCheckedChange = { vm.toggleWallpaperSelection(file) },
                                modifier = Modifier.align(Alignment.TopEnd).background(Alive.Background.copy(alpha = .78f), RoundedCornerShape(bottomStart = 12.dp)))
                        }
                        Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Text(if (file.extension.equals("mp4", true)) "动态壁纸 · ${formatBytes(file.length())}" else "图片壁纸 · ${formatBytes(file.length())}",
                            style = MaterialTheme.typography.bodySmall, color = Alive.Muted)
                    }
                }
            }
        }
    }

    if (confirmDelete) ConfirmDialog("删除所选壁纸", "将从 Wallpaper 文件夹中永久删除 ${state.selectedWallpapers.size} 个文件。此操作不会恢复桌面之前使用的壁纸。", { confirmDelete = false }) {
        confirmDelete = false
        vm.deleteSelected()
    }

    if (state.chooserOpen) {
        Dialog(onDismissRequest = vm::dismissChooser, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Card(Modifier.fillMaxWidth(.99f).fillMaxHeight(.98f), colors = CardDefaults.cardColors(containerColor = Alive.Background)) {
                Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("选择壁纸", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("DCIM / 外置存储 · PNG / JPG / JPEG / MP4", color = Alive.Muted, style = MaterialTheme.typography.labelSmall)
                        }
                        TextButton(onClick = vm::dismissChooser, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) { Text("取消") }
                    }
                    StatusNote(state.message)
                    if (state.scanning) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Alive.Blue)
                    LazyVerticalGrid(GridCells.Adaptive(128.dp), Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        items(state.candidates, key = { it.file.absolutePath }) { choice ->
                            val chosen = choice.file == state.selected
                            Card(Modifier.fillMaxWidth().clickable { vm.select(choice.file) },
                                colors = CardDefaults.cardColors(containerColor = if (chosen) Alive.Selection else Alive.Card)) {
                                Column(Modifier.padding(3.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    MediaThumbnail(choice.file, Modifier.fillMaxWidth().height(36.dp))
                                    Text(choice.file.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        val chosen = state.candidates.firstOrNull { it.file == state.selected }
                        Text(chosen?.let { "${it.location} · ${formatBytes(it.file.length())}" } ?: "选择后复制到 Wallpaper 并设置",
                            color = Alive.Muted, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        ActionButton("确定", vm::importAndSet, primary = true, enabled = state.selected != null && !state.busy && !state.scanning)
                    }
                }
            }
        }
    }

    state.preview?.let { file ->
        Dialog(onDismissRequest = vm::dismissPreview, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                if (file.extension.equals("mp4", true)) {
                    AndroidView(factory = { context ->
                        VideoView(context).apply {
                            setVideoPath(file.absolutePath)
                            setOnPreparedListener { media -> media.isLooping = true; media.setVolume(0f, 0f); start() }
                            setOnErrorListener { _, _, _ -> vm.message("此视频无法预览，请检查 MP4 编码"); true }
                        }
                    }, modifier = Modifier.fillMaxSize(), onReset = null, onRelease = { it.stopPlayback() })
                } else MediaThumbnail(file, Modifier.fillMaxSize(), showVideoMark = false)
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = .72f)).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("桌面壁纸预览 · ${file.name}", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = vm::dismissPreview) { Text("关闭") }
                        Spacer(Modifier.weight(1f))
                        ActionButton("设置为壁纸", { vm.setExisting(file) }, primary = true, enabled = !state.busy)
                    }
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "%.1f MB".format(Locale.ROOT, bytes / (1024f * 1024f))
    bytes >= 1024L -> "%.0f KB".format(Locale.ROOT, bytes / 1024f)
    else -> "$bytes B"
}
