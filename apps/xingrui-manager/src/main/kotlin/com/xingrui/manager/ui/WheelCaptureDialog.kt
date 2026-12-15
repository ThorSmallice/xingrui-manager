package com.xingrui.manager.ui

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.xingrui.manager.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** Observe the actual Dialog window, including events which do not pass through Activity.dispatch. */
internal class WheelDialogInputBinding(window: Window, private val capture: WheelInputCapture) : AutoCloseable {
    private val host = window
    private val previous = window.callback
    private val wrapper = object : Window.Callback by previous {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            capture.observeKeyEvent(event)
            return previous.dispatchKeyEvent(event)
        }
        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
            capture.observeGenericMotionEvent(event)
            return previous.dispatchGenericMotionEvent(event)
        }
    }
    init { host.callback = wrapper }
    override fun close() {
        capture.active = false
        if (host.callback === wrapper) host.callback = previous
    }
}

@Composable
internal fun WheelDialogInputHost(
    capture: WheelInputCapture,
    onBound: (Window) -> Unit,
    onUnavailable: () -> Unit,
    onStopped: () -> Unit,
    onDetached: () -> Unit,
) {
    val view = LocalView.current
    val owner = LocalLifecycleOwner.current
    val bound = rememberUpdatedState(onBound)
    val unavailable = rememberUpdatedState(onUnavailable)
    val stopped = rememberUpdatedState(onStopped)
    val detached = rememberUpdatedState(onDetached)
    DisposableEffect(view, owner, capture) {
        val window = (view.parent as? DialogWindowProvider)?.window
        val binding = window?.let { WheelDialogInputBinding(it, capture) }
        fun refresh() { capture.active = binding != null && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        val observer = LifecycleEventObserver { _, event ->
            refresh()
            if (event == Lifecycle.Event.ON_STOP) stopped.value()
        }
        owner.lifecycle.addObserver(observer)
        refresh()
        if (window == null || binding == null) unavailable.value() else bound.value(window)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            capture.active = false
            binding?.close()
            detached.value()
        }
    }
}

@Composable
internal fun WheelCaptureDialog(
    state: WheelGuideState,
    onReady: () -> Unit,
    onTick: () -> Unit,
    onSample: (WheelInputSample) -> Unit,
    onVehicleChannel: (String) -> Unit = {},
    onConfirm: () -> Unit,
    onRetry: () -> Unit,
    onSkip: () -> Unit,
    onFinish: (WheelFinishReason) -> Unit,
) {
    Dialog(onDismissRequest = { onFinish(WheelFinishReason.USER_ENDED) },
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        val currentSample = rememberUpdatedState(onSample)
        val currentFinish = rememberUpdatedState(onFinish)
        val currentReady = rememberUpdatedState(onReady)
        val currentTick = rememberUpdatedState(onTick)
        val capture = remember { WheelInputCapture { currentSample.value(it) } }
        val app = LocalContext.current.applicationContext
        val currentChannel = rememberUpdatedState(onVehicleChannel)
        LaunchedEffect(capture, app) {
            val vehicle = WheelVehicleInput(app)
            try {
                val status = runInterruptible(Dispatchers.IO) {
                    vehicle.open { sample -> if (capture.active) currentSample.value(sample) }
                }
                currentChannel.value(status)
                kotlinx.coroutines.awaitCancellation()
            } finally { vehicle.close() }
        }
        WheelDialogInputHost(capture,
            onBound = { currentReady.value() },
            onUnavailable = { currentFinish.value(WheelFinishReason.NO_UI) },
            onStopped = { currentFinish.value(WheelFinishReason.LEFT_FOREGROUND) },
            onDetached = { currentFinish.value(WheelFinishReason.LEFT_FOREGROUND) })
        LaunchedEffect(capture) {
            while (true) {
                delay(100)
                if (capture.active) currentTick.value()
            }
        }
        Surface(Modifier.widthIn(max = 740.dp).fillMaxWidth(.88f).heightIn(max = 570.dp).testTag("wheel-guide"),
            shape = RoundedCornerShape(14.dp), color = Alive.Card, contentColor = Alive.Text,
            border = BorderStroke(1.dp, Alive.Stroke)) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("方向盘按键采集", style = MaterialTheme.typography.titleLarge)
                    Text("${state.index + 1} / ${WheelControl.entries.size}", color = Alive.Blue)
                }
                HorizontalDivider(color = Alive.Stroke)
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(state.control.instruction, style = MaterialTheme.typography.headlineSmall)
                    Text("请保持驻车，每次只操作提示的按键。系统仍可能切歌、播放或调节音量。",
                        style = MaterialTheme.typography.bodyMedium, color = Alive.Muted)
                    val status = when (state.phase) {
                        WheelGuidePhase.PREPARING -> "请先松开按键、停下滚轮，准备监听…"
                        WheelGuidePhase.WAITING -> "正在监听，请操作一次（15 秒内）"
                        WheelGuidePhase.RECORDING -> "已收到信号，请松开按键或停下滚轮…"
                        WheelGuidePhase.RECEIVED -> if (state.keyHeld) "尚未收到松开事件，请松开按键；也可重试或跳过" else
                            "已收到 ${state.samples.size} 条事件，请确认刚才操作的是「${state.control.label}」"
                        WheelGuidePhase.TIMEOUT -> "未收到应用可见的信号，可重试或跳过此项"
                    }
                    Text(status, color = if (state.phase == WheelGuidePhase.TIMEOUT) Alive.Amber else Alive.Blue,
                        style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("wheel-status"))
                    Text(state.vehicleChannel, style = MaterialTheme.typography.bodySmall, color = Alive.Muted)
                    state.samples.firstOrNull()?.let { first ->
                        val detail = if (first.kind == "key") {
                            "${KeyEvent.keyCodeToString(first.keyCode)} · keyCode ${first.keyCode} · scanCode ${first.scanCode}\n" +
                                "按下 ${state.samples.count { it.action == KeyEvent.ACTION_DOWN }} / 松开 ${state.samples.count { it.action == KeyEvent.ACTION_UP }}"
                        } else if (first.kind == "vehicle-property") "车辆属性 ${first.propertyId} · 值 ${first.propertyValue} · 仅为用户操作时的变化候选"
                        else "滚轮轴 scroll ${first.axisScroll} / vertical ${first.axisVertical} / horizontal ${first.axisHorizontal}"
                        Text("$detail\n设备 ${first.deviceId} · 输入来源 0x${first.source.toString(16)}",
                            style = MaterialTheme.typography.bodySmall, color = Alive.Muted, modifier = Modifier.testTag("wheel-sample"))
                    }
                    if (state.dropped > 0) Text("事件已达上限，另有 ${state.dropped} 条未保留", style = MaterialTheme.typography.bodySmall, color = Alive.Muted)
                    Text("收到的事件需要你确认对应关系。未收到信号可能是系统拦截或使用私有通道；结束后立即停止监听。",
                        style = MaterialTheme.typography.bodySmall, color = Alive.Muted)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton("结束引导", { onFinish(WheelFinishReason.USER_ENDED) }, Modifier.weight(1f).testTag("wheel-end"))
                    ActionButton("跳过此项", onSkip, Modifier.weight(1f).testTag("wheel-skip"))
                    ActionButton("重试", onRetry, Modifier.weight(.8f), enabled = state.phase != WheelGuidePhase.PREPARING)
                    ActionButton(if (state.index == WheelControl.entries.lastIndex) "确认并完成" else "确认并继续", onConfirm,
                        Modifier.weight(1.4f).testTag("wheel-confirm"), primary = true, enabled = state.canConfirm)
                }
            }
        }
    }
}
