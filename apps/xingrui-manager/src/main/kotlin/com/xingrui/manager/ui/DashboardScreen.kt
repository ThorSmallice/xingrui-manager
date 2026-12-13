package com.xingrui.manager.ui

import android.app.Application
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xingrui.manager.CarData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.*

/** Only app-owned counters change. Vehicle odometer and properties are always read-only. */
internal class TripAccumulator {
    private var last = Float.NaN
    var distance = 0f
        private set
    fun accept(odometer: Float): Float {
        if (!odometer.isFinite() || odometer < 0) return 0f
        val delta = if (last.isFinite() && odometer >= last) odometer - last else 0f
        last = odometer
        distance += delta
        return delta
    }
}

internal data class DashboardState(
    val snapshot: CarData.Snapshot = CarData.Snapshot(), val trip: Float = Float.NaN,
    val aName: String = "A 表里程", val bName: String = "B 表里程", val aKm: Float = 0f, val bKm: Float = 0f,
)

class DashboardViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("dashboard", 0)
    private val counter = TripAccumulator()
    private val _state = MutableStateFlow(DashboardState(
        aName = prefs.getString("a_name", "A 表里程").orEmpty(), bName = prefs.getString("b_name", "B 表里程").orEmpty(),
        aKm = prefs.getFloat("a_km", 0f), bKm = prefs.getFloat("b_km", 0f),
    ))
    internal val state = _state.asStateFlow()
    private var generation = 0L
    fun start() {
        val token = ++generation
        _state.update { it.copy(snapshot = CarData.Snapshot(), trip = Float.NaN) }
        CarData.start(getApplication(), object : CarData.Listener {
            override fun onSnapshot(s: CarData.Snapshot) {
                viewModelScope.launch {
                    if (token != generation) return@launch
                    val delta = counter.accept(s.odometer)
                    val old = _state.value
                    val next = old.copy(snapshot = s, trip = if (s.odometer.isFinite()) counter.distance else Float.NaN,
                        aKm = old.aKm + delta, bKm = old.bKm + delta)
                    _state.value = next
                    if (delta > 0) prefs.edit().putFloat("a_km", next.aKm).putFloat("b_km", next.bKm).apply()
                }
            }
        })
    }
    fun stop() {
        generation++
        CarData.stop()
        _state.update { it.copy(snapshot = CarData.Snapshot(), trip = Float.NaN) }
    }
    fun edit(key: String, name: String, reset: Boolean) {
        val old = _state.value
        val label = name.trim().take(24).ifBlank { if (key == "a") "A 表里程" else "B 表里程" }
        val km = if (reset) 0f else if (key == "a") old.aKm else old.bKm
        prefs.edit().putString("${key}_name", label).putFloat("${key}_km", km).apply()
        _state.value = if (key == "a") old.copy(aName = label, aKm = km) else old.copy(bName = label, bKm = km)
    }
    override fun onCleared() { stop(); super.onCleared() }
}

private fun number(value: Float, decimals: Int = 0): String = if (value.isFinite()) String.format(Locale.CHINA, "%.${decimals}f", value) else "—"

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DashboardScreen(vm: DashboardViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    LifecycleStartEffect(vm) { vm.start(); onStopOrDispose { vm.stop() } }
    val s = state.snapshot
    var editing by remember { mutableStateOf<String?>(null) }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Gauge("转速", Float.NaN, 8f, "1/min ×1000", Modifier.weight(1f))
            GlassCard {
                listOf(Triple("a", state.aName, state.aKm), Triple("b", state.bName, state.bKm)).forEach { (key, name, value) ->
                    Row(Modifier.fillMaxWidth().combinedClickable(onClick = {}, onDoubleClick = { editing = key }, onLongClick = { editing = key }).padding(6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(name, color = Alive.Muted); Text("${number(value, 1)} km", fontWeight = FontWeight.Bold)
                    }
                }
                StatusNote("双击或长按编辑应用内 A / B 计数器")
            }
        }
        Column(Modifier.weight(.9f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            GlassCard(Modifier.weight(1f), title = "胎压监测") {
                Text(if (s.tires.any { it.isFinite() }) "只读 · 已接入" else "未接入", color = if (s.tires.any { it.isFinite() }) Alive.Green else Alive.Muted)
                listOf(0 to 1, 2 to 3).forEach { (left, right) ->
                    Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        listOf(left, right).forEach { index ->
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(listOf("左前", "右前", "左后", "右后")[index], color = Alive.Muted)
                                Text("${number(s.tires[index], 2)} bar", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                StatusNote(if (s.hasAny()) "来源：${s.source}" else s.error.ifBlank { "等待车机只读数据" }, !s.hasAny())
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Gauge("水温", Float.NaN, 120f, "℃", Modifier.weight(1f), compact = true)
                Gauge("油量", s.fuel, 100f, "%", Modifier.weight(1f), compact = true)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Gauge("时速", s.speed, 300f, "km/h", Modifier.weight(1f))
            GlassCard {
                KeyValue("本次应用运行", "${number(state.trip, 1)} km")
                KeyValue("车辆总里程", "${number(s.odometer, 1)} km")
                KeyValue("剩余续航", "${number(s.range)} km")
                StatusNote("车辆数据只读；缺失值显示 —")
            }
        }
    }
    editing?.let { key ->
        var name by remember(key) { mutableStateOf(if (key == "a") state.aName else state.bName) }
        var reset by remember(key) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { editing = null }, title = { Text("应用内计数器") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it.take(24) }, label = { Text("名称") }, singleLine = true)
                Text("仅修改本应用的累计显示，不改动车辆里程。", color = Alive.Muted)
            }
        }, confirmButton = { TextButton(onClick = { vm.edit(key, name, false); editing = null }) { Text("保存") } },
            dismissButton = { Row { TextButton(onClick = { reset = true }) { Text("重置", color = Alive.Red) }; TextButton(onClick = { editing = null }) { Text("取消") } } })
        if (reset) ConfirmDialog("重置应用内计数器", "将该计数器从零重新累计？车辆总里程保持只读。", { reset = false }) { vm.edit(key, name, true); editing = null }
    }
}

@Composable
private fun Gauge(title: String, value: Float, maximum: Float, unit: String, modifier: Modifier = Modifier, compact: Boolean = false) {
    val colors = Alive.colors
    GlassCard(modifier, title) {
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val radius = min(size.width, size.height) * .45f
                val center = Offset(size.width / 2, size.height / 2)
                val origin = Offset(center.x - radius, center.y - radius)
                val diameter = Size(radius * 2, radius * 2)
                drawArc(colors.stroke, 150f, 240f, false, origin, diameter, style = Stroke(radius * .038f, cap = StrokeCap.Round))
                if (value.isFinite()) drawArc(colors.blue, 150f, 240f * (value / maximum).coerceIn(0f, 1f), false,
                    origin, diameter, style = Stroke(radius * .04f, cap = StrokeCap.Round))
                for (i in 0..40) {
                    val angle = (150f + i * 6f) * PI.toFloat() / 180
                    val major = i % 5 == 0
                    val outer = radius * .91f
                    val inner = radius * if (major) .81f else .86f
                    drawLine(if (major) colors.muted else colors.dim,
                        center + Offset(cos(angle) * inner, sin(angle) * inner), center + Offset(cos(angle) * outer, sin(angle) * outer),
                        strokeWidth = if (major) 2.5f else 1.2f)
                    if (major && !compact) drawContext.canvas.nativeCanvas.drawText(
                        number(maximum * i / 40), center.x + cos(angle) * radius * .69f,
                        center.y + sin(angle) * radius * .69f + radius * .035f,
                        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                            color = colors.muted.toArgb(); textSize = radius * .105f; textAlign = android.graphics.Paint.Align.CENTER
                        })
                }
                if (value.isFinite()) {
                    val angle = (150f + 240f * (value / maximum).coerceIn(0f, 1f)) * PI.toFloat() / 180
                    val direction = Offset(cos(angle), sin(angle))
                    val side = Offset(-sin(angle), cos(angle))
                    val path = Path().apply {
                        moveTo(center.x + direction.x * radius * .73f, center.y + direction.y * radius * .73f)
                        lineTo(center.x + side.x * radius * .035f, center.y + side.y * radius * .035f)
                        lineTo(center.x - side.x * radius * .035f, center.y - side.y * radius * .035f); close()
                    }
                    drawPath(path, colors.blue); drawCircle(colors.blue, radius * .055f, center)
                }
            }
            Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(number(value), fontSize = if (compact) 27.sp else 45.sp, fontWeight = FontWeight.Bold)
                Text(if (value.isFinite()) unit else "未接入", color = Alive.Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
