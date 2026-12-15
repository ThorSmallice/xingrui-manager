package com.xingrui.manager

import java.util.Locale

/** Only metadata from an explicitly opened foreground guide; no text or device names. */
internal data class WheelInputSample(
    val kind: String,
    val keyCode: Int = -1,
    val scanCode: Int = 0,
    val deviceId: Int = -1,
    val source: Int = 0,
    val action: Int = 0,
    val repeatCount: Int = 0,
    val axisScroll: Float = 0f,
    val axisVertical: Float = 0f,
    val axisHorizontal: Float = 0f,
    val eventTimeMs: Long = 0L,
    val propertyId: Int = 0,
    val propertyValue: Int = 0,
    val propertyTimestampNanos: Long = 0L,
) {
    fun reportLine(): String = when (kind) {
        "vehicle-property" -> "kind=vehicle-property,propertyId=$propertyId,areaId=0,value=$propertyValue," +
            "propertyTimestampNanos=$propertyTimestampNanos,eventTimeMs=$eventTimeMs"
        "key" -> "kind=key,keyCode=$keyCode,scanCode=$scanCode,deviceId=$deviceId," +
            "source=0x${source.toString(16)},action=${if (action == 0) "DOWN" else "UP"}," +
            "repeat=$repeatCount,eventTimeMs=$eventTimeMs"
        else -> "kind=rotary,deviceId=$deviceId,source=0x${source.toString(16)},action=$action," +
            "axisScroll=${decimal(axisScroll)},axisVScroll=${decimal(axisVertical)}," +
            "axisHScroll=${decimal(axisHorizontal)},eventTimeMs=$eventTimeMs"
    }

    private fun decimal(value: Float): String = String.format(Locale.US, "%.3f", value)
}

internal enum class WheelControl(val id: String, val label: String, val instruction: String) {
    PREVIOUS("previous", "上一曲", "请按下并松开「上一曲」键一次"),
    NEXT("next", "下一曲", "请按下并松开「下一曲」键一次"),
    PLAY_PAUSE("play-pause", "播放 / 暂停", "请按下并松开「播放 / 暂停」键一次"),
    VOLUME_UP("volume-up", "滚轮音量 +", "请向音量增大的方向拨动滚轮一格，然后停下"),
    VOLUME_DOWN("volume-down", "滚轮音量 −", "请向音量减小的方向拨动滚轮一格，然后停下"),
}

internal enum class WheelGuidePhase { PREPARING, WAITING, RECORDING, RECEIVED, TIMEOUT }
internal enum class WheelFinishReason(val value: String) {
    USER_ENDED("user-ended"), LEFT_FOREGROUND("left-foreground"), NO_UI("no-foreground-ui"),
}
internal data class WheelControlResult(
    val control: WheelControl,
    val status: String,
    val samples: List<WheelInputSample> = emptyList(),
    val dropped: Int = 0,
)
internal data class WheelGuideState(
    val index: Int = 0,
    val phase: WheelGuidePhase = WheelGuidePhase.PREPARING,
    val samples: List<WheelInputSample> = emptyList(),
    val dropped: Int = 0,
    val results: List<WheelControlResult> = emptyList(),
    val finished: Boolean = false,
    val keyHeld: Boolean = false,
    val vehicleChannel: String = "车辆通道连接中…",
) {
    val control: WheelControl get() = WheelControl.entries[index]
    val canConfirm: Boolean get() = phase == WheelGuidePhase.RECEIVED && samples.isNotEmpty() && !keyHeld && !finished
}

/** Main-thread state machine. A quiet interval and explicit confirmation separate the five gestures. */
internal class WheelCaptureSession(private val startedAtMs: Long) {
    companion object {
        const val REPORT_NAME = "20-wheel-input.txt"
        const val MAX_SAMPLES = 32
        const val PREPARE_MS = 500L
        const val WAIT_MS = 15_000L
        const val QUIET_MS = 700L
        const val MAX_GESTURE_MS = 3_000L

        fun unavailable(reason: WheelFinishReason): String = header() +
            "status=skipped\nreason=${reason.value}\n" + WheelControl.entries.joinToString("") {
                "\n[${it.id}]\nlabel=${it.label}\nstatus=skipped\nsampleCount=0\n"
            }

        private fun header() = "方向盘按键 · 前台引导采集（只读）\n" +
            "scope=foreground-dialog-only\n" +
            "仅记录用户确认的五项有限事件元数据；不记录文字、设备名称或音视频。\n" +
            "不拦截系统正常处理、不注入或重放事件、不调用车辆写接口。\n" +
            "关联依据是用户按提示操作并确认；收到信号不代表已验证方向盘硬件来源。\n" +
            "未收到事件可能是系统拦截或私有通道，不代表按键不存在。\n" +
            "eventTimeMs 为设备启动后的单调时间；startedAtEpochMs 为采集开始时间。\n"
    }

    var state = WheelGuideState()
        private set
    private var started = false
    private var readyAt = Long.MAX_VALUE
    private var firstSampleAt = 0L
    private var lastSampleAt = 0L
    private var held = false
    private var finishReason = "all-steps-visited"

    fun start(nowMs: Long) {
        if (started || state.finished) return
        started = true
        prepare(nowMs)
    }

    fun vehicleChannel(status: String) { if (!state.finished) state = state.copy(vehicleChannel = status) }

    fun tick(nowMs: Long) {
        if (!started || state.finished) return
        val phase = when {
            state.phase == WheelGuidePhase.PREPARING && nowMs >= readyAt -> WheelGuidePhase.WAITING
            else -> state.phase
        }
        state = state.copy(phase = when {
            phase == WheelGuidePhase.WAITING && nowMs >= readyAt + WAIT_MS -> WheelGuidePhase.TIMEOUT
            phase == WheelGuidePhase.RECORDING &&
                (nowMs - lastSampleAt >= QUIET_MS || nowMs - firstSampleAt >= MAX_GESTURE_MS) -> WheelGuidePhase.RECEIVED
            else -> phase
        })
    }

    fun accept(sample: WheelInputSample, nowMs: Long) {
        tick(nowMs)
        if (!started || state.finished) return
        if (state.phase == WheelGuidePhase.PREPARING) {
            readyAt = nowMs + QUIET_MS
            return
        }
        val awaitingRelease = state.phase == WheelGuidePhase.RECEIVED && state.keyHeld && sample.kind == "key" && sample.action == 1
        if (state.phase !in setOf(WheelGuidePhase.WAITING, WheelGuidePhase.RECORDING) && !awaitingRelease) return
        if (sample.eventTimeMs < readyAt) return
        val first = state.samples.firstOrNull()
        when (sample.kind) {
            "key" -> {
                if (sample.action !in 0..1) return
                if (first == null && (sample.action != 0 || sample.repeatCount != 0)) return
                if (first != null && (first.kind != sample.kind || first.deviceId != sample.deviceId ||
                    first.keyCode != sample.keyCode || first.scanCode != sample.scanCode || first.source != sample.source)) return
            }
            "rotary" -> {
                val axes = listOf(sample.axisScroll, sample.axisVertical, sample.axisHorizontal)
                if (sample.action != 8 || axes.any { !it.isFinite() } || axes.all { it == 0f }) return
                if (first != null && (first.kind != sample.kind || first.deviceId != sample.deviceId || first.source != sample.source)) return
            }
            "vehicle-property" -> {
                if (sample.propertyId !in setOf(557872225, 557872226, 557872227, 557872228, 557872232, 557872532, 557872805, 557872815)) return
                if (sample.propertyTimestampNanos <= 0) return
                if (first != null && (first.kind != sample.kind || first.propertyId != sample.propertyId)) return
            }
            else -> return
        }
        if (first == null || awaitingRelease) firstSampleAt = nowMs
        lastSampleAt = nowMs
        val capped = state.samples.size >= MAX_SAMPLES
        // Reserve the final slot for the release when a long press reaches the event limit.
        val samples = when {
            !capped -> state.samples + sample
            sample.kind == "key" && sample.action == 1 -> state.samples.dropLast(1) + sample
            else -> state.samples
        }
        if (sample.kind == "key") held = sample.action == 0
        state = state.copy(phase = WheelGuidePhase.RECORDING, samples = samples, keyHeld = held,
            dropped = state.dropped + if (capped) 1 else 0)
    }

    fun retry(nowMs: Long) {
        if (started && !state.finished) prepare(nowMs)
    }

    fun confirm(nowMs: Long) {
        tick(nowMs)
        if (!state.canConfirm) return
        advance(WheelControlResult(state.control, "user-confirmed", state.samples, state.dropped), nowMs)
    }

    fun skip(nowMs: Long) {
        if (state.finished) return
        val status = if (state.phase == WheelGuidePhase.TIMEOUT && state.samples.isEmpty()) "not-received" else "skipped"
        // Unconfirmed candidates and retries never enter the exported report.
        advance(WheelControlResult(state.control, status), nowMs)
    }

    fun finish(reason: WheelFinishReason) {
        if (state.finished) return
        finishReason = reason.value
        val remaining = WheelControl.entries.drop(state.results.size).map { WheelControlResult(it, "skipped") }
        state = state.copy(results = state.results + remaining, samples = emptyList(), dropped = 0, finished = true, keyHeld = false)
        held = false
        started = false
    }

    fun report(): String {
        check(state.finished) { "引导尚未结束" }
        val confirmed = state.results.count { it.status == "user-confirmed" }
        return buildString {
            append(header())
            append("startedAtEpochMs=$startedAtMs\n")
            append("vehicleChannel=${state.vehicleChannel}\n")
            append("status=${if (confirmed == WheelControl.entries.size) "complete" else if (confirmed > 0) "partial" else "skipped"}\n")
            append("reason=$finishReason\nconfirmed=$confirmed/${WheelControl.entries.size}\n")
            state.results.forEach { result ->
                append("\n[${result.control.id}]\nlabel=${result.control.label}\nstatus=${result.status}\n")
                append("sampleCount=${result.samples.size}\ndropped=${result.dropped}\n")
                if (result.samples.firstOrNull()?.kind == "key") {
                    append("keyUpObserved=${result.samples.any { it.action == 1 }}\n")
                }
                result.samples.forEach { append(it.reportLine()).append('\n') }
            }
        }
    }

    private fun advance(result: WheelControlResult, nowMs: Long) {
        val results = state.results + result
        if (results.size == WheelControl.entries.size) {
            state = state.copy(results = results, samples = emptyList(), dropped = 0, finished = true, keyHeld = false)
            held = false
            started = false
        } else {
            state = WheelGuideState(index = state.index + 1, results = results, vehicleChannel = state.vehicleChannel)
            prepare(nowMs)
        }
    }

    private fun prepare(nowMs: Long) {
        readyAt = nowMs + PREPARE_MS
        firstSampleAt = 0L
        lastSampleAt = 0L
        held = false
        state = state.copy(phase = WheelGuidePhase.PREPARING, samples = emptyList(), dropped = 0, keyHeld = false)
    }
}
