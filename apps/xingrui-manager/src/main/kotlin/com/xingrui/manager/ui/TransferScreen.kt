package com.xingrui.manager.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xingrui.manager.R
import com.xingrui.manager.TransferProtocol
import com.xingrui.manager.WifiTransfer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal data class TransferRecord(
    val id: String,
    val name: String,
    val incoming: Boolean,
    val detail: String,
    val done: Long = 0,
    val total: Long = -1,
    val active: Boolean = false,
    val failed: Boolean = false,
    val path: String? = null,
    val localCopy: Boolean = false,
) {
    val ratio: Float get() = when {
        total > 0 -> (done.toDouble() / total).toFloat().coerceIn(0f, if (active && !incoming) .99f else 1f)
        !active && !failed -> 1f
        else -> 0f
    }
}

internal data class TransferUiState(
    val enabled: Boolean = false,
    val running: Boolean = false,
    val changing: Boolean = true,
    val deviceName: String = "星瑞管家",
    val address: String = "服务启动中…",
    val peers: List<WifiTransfer.Peer> = emptyList(),
    val selectedPeer: WifiTransfer.Peer? = null,
    val records: List<TransferRecord> = emptyList(),
    val published: Int = 0,
    val sending: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

/** A missing native destination must never mean permission to publish to every web client. */
internal sealed interface TransferDestination {
    data object WebShare : TransferDestination
    data class NativePeer(val name: String, val ip: String, val port: Int) : TransferDestination {
        fun peer() = WifiTransfer.Peer(name, ip, port)
    }

    fun savedValue(): ArrayList<String> = when (this) {
        WebShare -> arrayListOf("web")
        is NativePeer -> arrayListOf("peer", name, ip, port.toString())
    }

    companion object {
        fun restore(value: List<String>?): TransferDestination? = when {
            value == listOf("web") -> WebShare
            value?.size == 4 && value[0] == "peer" && value[2].isNotBlank() ->
                value[3].toIntOrNull()?.takeIf { it in 1..65535 }?.let { NativePeer(value[1], value[2], it) }
            else -> null
        }
    }
}

/** Save the selection and, separately, the immutable destination of the outstanding picker. */
internal class TransferPickerState(private val savedState: SavedStateHandle) {
    val selected: TransferDestination? get() = TransferDestination.restore(savedState[SELECTED])

    fun select(peer: WifiTransfer.Peer?) {
        val destination = if (peer == null || peer.browser) TransferDestination.WebShare
            else TransferDestination.NativePeer(peer.name, peer.ip, peer.port)
        savedState[SELECTED] = destination.savedValue()
    }

    fun begin(): Boolean {
        cancel()
        val destination = selected ?: return false
        savedState[PENDING] = destination.savedValue()
        return true
    }

    fun consume(): TransferDestination? = TransferDestination.restore(savedState.remove<ArrayList<String>>(PENDING))
    fun cancel() { savedState.remove<ArrayList<String>>(PENDING) }

    private companion object {
        const val SELECTED = "transfer.picker.selected"
        const val PENDING = "transfer.picker.pending"
    }
}

/** Owns the transfer lifetime across activity recreation and stops all transports when cleared. */
class TransferViewModel(application: Application, savedStateHandle: SavedStateHandle) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("xingrui", Application.MODE_PRIVATE)
    private val pickerState = TransferPickerState(savedStateHandle)
    private val mutable = MutableStateFlow(TransferUiState(
        enabled = prefs.getBoolean("wifi_serve", false),
        selectedPeer = (pickerState.selected as? TransferDestination.NativePeer)?.peer(),
    ))
    private val operationLock = Mutex()
    private val serviceLock = Any()
    private val closed = AtomicBoolean(false)
    @Volatile private var wifi: WifiTransfer? = null
    private val refreshRequested = AtomicBoolean(false)
    private val hiddenPaths = mutableSetOf<String>()
    internal val state: StateFlow<TransferUiState> = mutable.asStateFlow()

    private val listener = object : WifiTransfer.Listener {
        override fun onPeers(peers: List<WifiTransfer.Peer>) {
            mutable.update { it.copy(peers = peers) }
        }
        override fun onReceive(name: String, size: Long) {
            upsert(name, true) { record -> record.copy(done = size, total = size, active = false, failed = false,
                detail = "已保存 · Download/XingRui/$name") }
        }
        override fun onProgress(name: String, done: Long, total: Long, incoming: Boolean) {
            val percent = if (total > 0) "${(done.toDouble() / total * 100).toInt()}% · " else ""
            upsert(name, incoming) { record -> record.copy(done = done, total = total, active = true, failed = false,
                detail = "${if (incoming) "接收中" else "发送中"} $percent${TransferProtocol.size(done)} / ${TransferProtocol.size(total)}") }
        }
        override fun onDone(name: String, ok: Boolean, msg: String, incoming: Boolean) {
            upsert(name, incoming) { record -> record.copy(active = false, failed = !ok,
                done = if (ok && record.total > 0) record.total else record.done,
                detail = if (ok) msg else "失败 · $msg") }
            mutable.update { it.copy(notice = msg, error = if (!ok) msg else it.error) }
            scheduleRefresh()
        }
        override fun onError(message: String) { mutable.update { it.copy(error = message) } }
        override fun onServiceState(running: Boolean) {
            mutable.update { it.copy(running = running, address = if (running)
                "http://${WifiTransfer.localIp()}:${WifiTransfer.HTTP_PORT}" else "服务已关闭", peers = if (running) it.peers else emptyList()) }
        }
        override fun onFilesChanged() { scheduleRefresh() }
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            operationLock.withLock {
                if (closed.get()) return@withLock
                try {
                    val service = createService() ?: return@withLock
                    mutable.update { it.copy(deviceName = service.deviceName()) }
                    if (mutable.value.enabled) service.start()
                    refresh(service)
                } catch (failure: Exception) {
                    mutable.update { it.copy(error = "互传初始化失败：${failure.message}", running = false) }
                } finally { mutable.update { it.copy(changing = false) } }
            }
        }
    }

    private fun createService(): WifiTransfer? {
        val created = WifiTransfer(getApplication())
        synchronized(serviceLock) {
            if (closed.get()) { created.close(); return null }
            wifi = created
            created.setListener(listener)
            return created
        }
    }

    private fun upsert(name: String, incoming: Boolean, transform: (TransferRecord) -> TransferRecord) {
        if (closed.get()) return
        mutable.update { current ->
            val records = current.records.toMutableList()
            val index = records.indexOfFirst { it.name == name && it.incoming == incoming && it.active }
                .takeIf { it >= 0 } ?: records.indexOfFirst { it.name == name && it.incoming == incoming }
            val old = records.getOrNull(index) ?: TransferRecord(UUID.randomUUID().toString(), name, incoming, "准备传输…")
            val updated = transform(old)
            if (index >= 0) records[index] = updated else records.add(0, updated)
            current.copy(records = records.take(200))
        }
    }

    fun setEnabled(enabled: Boolean) {
        if (mutable.value.changing) return
        prefs.edit().putBoolean("wifi_serve", enabled).apply()
        mutable.update { it.copy(enabled = enabled, changing = true, error = null, notice = null) }
        viewModelScope.launch(Dispatchers.IO) {
            operationLock.withLock {
                try {
                    val service = wifi ?: createService() ?: return@withLock
                    if (closed.get()) { service.close(); return@withLock }
                    if (enabled) service.start() else service.stop()
                    refresh(service)
                } catch (failure: Exception) {
                    mutable.update { it.copy(error = "服务切换失败：${failure.message}") }
                } finally { mutable.update { it.copy(changing = false) } }
            }
        }
    }

    fun selectTarget(peer: WifiTransfer.Peer?) {
        pickerState.select(peer)
        mutable.update { it.copy(selectedPeer = peer?.takeUnless { target -> target.browser }?.copy()) }
    }

    fun beginPicker(): Boolean {
        if (mutable.value.changing || !mutable.value.running) {
            report("互传服务尚未就绪，请开启服务后重新选择文件")
            return false
        }
        if (mutable.value.sending) { report("正在发送上一批文件，请等待完成"); return false }
        if (!pickerState.begin()) { report("接收方式未保存，请重新选择接收设备或共享到网页"); return false }
        return true
    }

    fun cancelPicker() { pickerState.cancel() }

    fun sendSelected(uris: List<Uri>) {
        // Consume once, including cancellation. Never use the current UI selection as a fallback.
        val destination = pickerState.consume()
        if (uris.isEmpty()) return
        if (destination == null) { report("无法恢复本次接收方式，请重新选择设备和文件"); return }
        send(uris, destination)
    }

    private fun send(uris: List<Uri>, destination: TransferDestination) {
        if (mutable.value.changing) { report("互传服务仍在初始化，请稍后重新选择文件"); return }
        val service = wifi
        if (!mutable.value.running || service == null || !service.isRunning()) {
            report("互传服务未运行，本次文件未发送；请开启服务后重新选择文件")
            return
        }
        if (mutable.value.sending) { report("正在发送上一批文件，请等待完成"); return }
        mutable.update { it.copy(sending = true, error = null, notice = "已选择 ${uris.size} 个文件") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                for (uri in uris.distinct()) {
                    check(!closed.get() && service.isRunning()) { "互传服务已停止，请重新选择文件" }
                    when (destination) {
                        TransferDestination.WebShare -> service.publish(uri)
                        is TransferDestination.NativePeer -> service.sendBlocking(uri, destination.peer())
                    }
                }
                refresh(service)
            } catch (failure: Exception) {
                report("无法发送所选文件：${failure.message}")
            } finally { mutable.update { it.copy(sending = false) } }
        }
    }

    fun retainPermissions(uris: List<Uri>) {
        val resolver = getApplication<Application>().contentResolver
        uris.forEach { uri -> runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
    }

    fun report(message: String) { mutable.update { it.copy(error = message) } }
    fun dismissMessage() { mutable.update { it.copy(error = null, notice = null) } }

    internal fun deleteRecord(id: String) {
        val record = mutable.value.records.firstOrNull { it.id == id } ?: return
        if (record.active) { report("传输中的记录不能删除，请先停止服务"); return }
        synchronized(hiddenPaths) { record.path?.let { hiddenPaths.add(it) } }
        mutable.update { it.copy(records = it.records.filterNot { row -> row.id == id }, notice = "已删除记录，文件保留") }
    }

    fun clearPublished() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val service = wifi ?: return@launch
                val localPaths = service.sharedFiles().filter { it.localCopy }.map { it.path }.toSet()
                val count = service.clearPublished()
                mutable.update { it.copy(records = it.records.filterNot { row -> row.path in localPaths && row.localCopy }, notice = "已清理 $count 个本机共享副本") }
                refresh(service)
            } catch (failure: Exception) { report("清理失败：${failure.message}") }
        }
    }

    fun refresh() { scheduleRefresh() }

    private fun scheduleRefresh() {
        if (closed.get()) return
        refreshRequested.set(true)
        viewModelScope.launch(Dispatchers.IO) {
            operationLock.withLock {
                while (refreshRequested.getAndSet(false) && !closed.get()) wifi?.let { refresh(it) }
            }
        }
    }

    private fun refresh(service: WifiTransfer) {
        if (closed.get()) return
        val files = service.sharedFiles()
        val hidden = synchronized(hiddenPaths) { hiddenPaths.toSet() }
        mutable.update { current ->
            val rows = current.records.toMutableList()
            files.filterNot { it.path in hidden }.forEach { file ->
                val incoming = file.from == "iphone"
                val index = rows.indexOfFirst { it.path == file.path || (it.name == file.name && it.incoming == incoming) }
                val old = rows.getOrNull(index)
                val detail = when {
                    file.uploading -> "${if (incoming) "接收中" else "共享中"} · ${TransferProtocol.size(file.upDone)} / ${TransferProtocol.size(file.upTotal)}"
                    file.localCopy -> "已共享 · Download/XingRui/${file.name}"
                    incoming -> "已保存 · Download/XingRui/${file.name}"
                    else -> "共享文件 · ${TransferProtocol.size(file.size)}"
                }
                val row = TransferRecord(old?.id ?: "file:${file.path}", file.name, incoming, detail,
                    if (file.uploading) file.upDone else file.size,
                    if (file.uploading) file.upTotal else file.size, file.uploading, false, file.path, file.localCopy)
                if (index >= 0) rows[index] = row else rows.add(row)
            }
            val publishedCount = files.count { it.localCopy && !it.uploading }
            current.copy(records = rows.take(200), published = publishedCount,
                peers = service.peers(), running = service.isRunning(),
                address = if (service.isRunning()) "http://${WifiTransfer.localIp()}:${WifiTransfer.HTTP_PORT}" else "服务已关闭")
        }
    }

    override fun onCleared() {
        closed.set(true)
        synchronized(serviceLock) {
            wifi?.let { service -> service.setListener(null); service.close() }
            wifi = null
        }
        super.onCleared()
    }
}

/** Uses the application's existing dark theme and an Activity-scoped ViewModel. */
@Composable
fun TransferScreen() {
    val model: TransferViewModel = viewModel()
    val state by model.state.collectAsStateWithLifecycle()
    var targetDialog by remember { mutableStateOf(false) }
    var pickerDialog by remember { mutableStateOf(false) }
    val selectedTarget = state.selectedPeer
    var deleteRecord by remember { mutableStateOf<TransferRecord?>(null) }
    var cleanupDialog by remember { mutableStateOf(false) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        model.retainPermissions(uris)
        model.sendSelected(uris)
    }
    val media = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        model.sendSelected(uris)
    }
    fun launchFiles() {
        pickerDialog = false
        if (!model.beginPicker()) return
        try { files.launch(arrayOf("*/*")) } catch (failure: Exception) {
            model.cancelPicker()
            model.report("无法打开文件选择器：${failure.message}")
        }
    }
    fun launchMedia(type: String) {
        pickerDialog = false
        if (!model.beginPicker()) return
        try { media.launch(type) } catch (failure: Exception) {
            model.cancelPicker()
            model.report("无法打开媒体选择器：${failure.message}")
        }
    }

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        TransferGlass(Modifier.weight(.9f).fillMaxHeight()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TransferIcon(R.drawable.ic_transfer, Alive.Cyan)
                Text("局域网互传", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (state.changing) "切换中" else if (state.running) "运行中" else "已停止",
                    color = if (state.running) Alive.Green else Alive.Muted, style = MaterialTheme.typography.bodySmall)
                Switch(checked = state.enabled, onCheckedChange = model::setEnabled, enabled = !state.changing,
                    colors = SwitchDefaults.colors())
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("本机名称", color = Alive.Muted, style = MaterialTheme.typography.bodySmall)
                Text(state.deviceName, color = Alive.Text, style = MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("服务地址", color = Alive.Muted, style = MaterialTheme.typography.bodySmall)
                SelectionContainer {
                    Text(state.address, color = if (state.running) Alive.Cyan else Alive.Muted,
                        style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Surface(color = Alive.Card, shape = RoundedCornerShape(11.dp), border = BorderStroke(1.dp, Alive.Stroke)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("连接步骤", color = Alive.Text, fontWeight = FontWeight.Medium)
                        TransferStep("1", "手机与车机连接同一个 Wi-Fi 或热点")
                        TransferStep("2", "浏览器打开服务地址，即可上传和下载")
                        TransferStep("3", "原生设备自动发现后，可直接选择设备发送")
                    }
                }
                Text("文件保存到 Download/XingRui", color = Alive.Muted, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (state.error != null || state.notice != null) {
                    Surface(color = Alive.Card, shape = RoundedCornerShape(11.dp)) {
                        Column(Modifier.padding(12.dp)) {
                            Text(state.error ?: state.notice.orEmpty(), color = if (state.error != null) Alive.Red else Alive.Cyan,
                                style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                            TextButton(onClick = model::dismissMessage) { Text("知道了", color = Alive.Muted) }
                        }
                    }
                }
                if (state.changing) CircularProgressIndicator(Modifier.size(24.dp), color = Alive.Cyan, strokeWidth = 2.dp)
            }
            TransferButton(if (state.sending) "正在发送…" else "发送文件 / 图片 / 视频", modifier = Modifier.fillMaxWidth(),
                enabled = state.running && !state.sending && !state.changing, primary = true,
                onClick = { targetDialog = true })
            if (!state.running && !state.changing) {
                TransferButton("重试启动服务", modifier = Modifier.fillMaxWidth(), onClick = { model.setEnabled(true) })
            }
            Spacer(Modifier.height(4.dp))
        }
        TransferGlass(Modifier.weight(1.1f).fillMaxHeight()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TransferIcon(R.drawable.ic_phone, Alive.Cyan)
                Text("已连接设备", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                Text("${state.peers.size}", color = Alive.Muted)
                TextButton(onClick = model::refresh) { Text("刷新", color = Alive.Cyan) }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(.36f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.peers.isEmpty()) item {
                    TransferEmpty(if (state.running) "等待设备连接…" else "服务已关闭",
                        if (state.running) "同一网络的浏览器打开左侧地址即可连接" else "打开左侧开关即可重新启动")
                }
                items(state.peers, key = { "${it.browser}:${it.ip}:${it.port}" }) { peer ->
                    Surface(color = Alive.Card, shape = RoundedCornerShape(11.dp), border = BorderStroke(1.dp, Alive.Stroke)) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            TransferIcon(R.drawable.ic_phone, Alive.Muted)
                            Column(Modifier.weight(1f)) {
                                Text(peer.name, color = Alive.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(if (peer.browser) "${peer.ip} · 网页端" else "${peer.ip}:${peer.port}",
                                    color = Alive.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                            }
                            TransferButton(if (peer.browser) "共享" else "发送", enabled = state.running && !state.sending,
                                onClick = { model.selectTarget(peer.takeUnless { it.browser }); pickerDialog = true })
                        }
                    }
                }
            }
            HorizontalDivider(color = Alive.Stroke)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TransferIcon(R.drawable.ic_download, Alive.Cyan)
                Text("传输记录", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                Text("${state.records.size}", color = Alive.Muted)
            }
            LazyColumn(Modifier.fillMaxWidth().weight(.64f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.records.isEmpty()) item { TransferEmpty("暂无传输任务", "发送或接收文件后，进度会显示在这里") }
                items(state.records, key = { it.id }) { record ->
                    TransferHistoryRow(record, onDelete = { deleteRecord = record })
                }
            }
            TransferButton("清理本机共享副本（${state.published}）", modifier = Modifier.fillMaxWidth(),
                enabled = state.published > 0 && !state.sending, onClick = { cleanupDialog = true })
            Spacer(Modifier.height(4.dp))
        }
    }

    if (targetDialog) AlertDialog(onDismissRequest = { targetDialog = false },
        title = { Text("选择接收方式") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("浏览器通过共享目录下载；原生设备可直接接收文件。", color = Alive.Muted)
                TransferButton("共享到网页", modifier = Modifier.fillMaxWidth(), primary = true,
                    onClick = { model.selectTarget(null); targetDialog = false; pickerDialog = true })
                state.peers.filterNot { it.browser }.forEach { peer ->
                    TransferButton("发送到 ${peer.name}", modifier = Modifier.fillMaxWidth(),
                        onClick = { model.selectTarget(peer); targetDialog = false; pickerDialog = true })
                }
            }
        }, confirmButton = {}, dismissButton = { TextButton(onClick = { targetDialog = false }) { Text("取消") } })

    if (pickerDialog) AlertDialog(onDismissRequest = { pickerDialog = false },
        title = { Text(if (selectedTarget == null) "共享到网页" else "发送到 ${selectedTarget?.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TransferButton("文件存储（可多选）", modifier = Modifier.fillMaxWidth(), primary = true, onClick = ::launchFiles)
                TransferButton("图片（可多选）", modifier = Modifier.fillMaxWidth(), onClick = { launchMedia("image/*") })
                TransferButton("视频（可多选）", modifier = Modifier.fillMaxWidth(), onClick = { launchMedia("video/*") })
            }
        }, confirmButton = {}, dismissButton = { TextButton(onClick = { pickerDialog = false }) { Text("取消") } })

    deleteRecord?.let { record ->
        AlertDialog(onDismissRequest = { deleteRecord = null }, title = { Text("删除传输记录") },
            text = { Text("删除“${record.name}”的记录？已保存的文件会保留。") },
            confirmButton = { TextButton(onClick = { model.deleteRecord(record.id); deleteRecord = null }) { Text("删除记录", color = Alive.Red) } },
            dismissButton = { TextButton(onClick = { deleteRecord = null }) { Text("取消") } })
    }
    if (cleanupDialog) AlertDialog(onDismissRequest = { cleanupDialog = false }, title = { Text("清理本机共享副本") },
        text = { Text("删除本机发送时复制到 Download/XingRui 的 ${state.published} 个共享副本？手机上传的文件和原文件都会保留。") },
        confirmButton = { TextButton(onClick = { cleanupDialog = false; model.clearPublished() }) { Text("清理", color = Alive.Red) } },
        dismissButton = { TextButton(onClick = { cleanupDialog = false }) { Text("取消") } })
}

@Composable
private fun TransferGlass(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    GlassCard(modifier = modifier, content = content)
}

@Composable
private fun TransferButton(text: String, modifier: Modifier = Modifier, primary: Boolean = false,
                           enabled: Boolean = true, onClick: () -> Unit) {
    ActionButton(text, onClick, modifier, primary = primary, enabled = enabled)
}

@Composable
private fun TransferIcon(resource: Int, color: androidx.compose.ui.graphics.Color) {
    LineIcon(resource, tint = color)
}

@Composable
private fun TransferStep(number: String, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        Text(number, color = Alive.Cyan, fontWeight = FontWeight.Bold)
        Text(text, color = Alive.Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun TransferEmpty(title: String, detail: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, color = Alive.Muted, maxLines = 1)
        Text(detail, color = Alive.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 2)
    }
}

@Composable
private fun TransferHistoryRow(record: TransferRecord, onDelete: () -> Unit) {
    Surface(color = Alive.Card, shape = RoundedCornerShape(11.dp), border = BorderStroke(1.dp, Alive.Stroke)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TransferIcon(if (record.incoming) R.drawable.ic_download else R.drawable.ic_upload,
                    if (record.failed) Alive.Red else if (record.incoming) Alive.Green else Alive.Cyan)
                Text(record.name, color = Alive.Text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (record.failed) "失败" else if (record.active && record.total <= 0) "传输中" else "${(record.ratio * 100).toInt()}%",
                    color = if (record.failed) Alive.Red else Alive.Muted, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onDelete, enabled = !record.active,
                    colors = ButtonDefaults.textButtonColors(contentColor = Alive.Muted, disabledContentColor = Alive.Dim)) { Text("删除") }
            }
            if (record.active && record.total < 0) LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp),
                color = Alive.Cyan, trackColor = Alive.Stroke)
            else LinearProgressIndicator(progress = { record.ratio }, modifier = Modifier.fillMaxWidth().height(6.dp),
                color = if (record.failed) Alive.Red else if (record.incoming) Alive.Green else Alive.Cyan, trackColor = Alive.Stroke)
            Text(record.detail, color = if (record.failed) Alive.Red else Alive.Muted,
                style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
