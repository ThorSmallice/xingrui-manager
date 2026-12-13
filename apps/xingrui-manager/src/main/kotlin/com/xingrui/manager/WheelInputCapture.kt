package com.xingrui.manager

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent

/** Observer owned by the guide's Window; never consumes, synthesizes or replays an event. */
internal class WheelInputCapture(private val onSample: (WheelInputSample) -> Unit) {
    var active: Boolean = false

    private val mediaKeys = setOf(
        KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_NEXT,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
        KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_MUTE,
    )

    fun observeKeyEvent(event: KeyEvent) {
        if (!active || event.action !in setOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) return
        // Unknown vendor scan codes are useful; text, navigation and safety controls are excluded.
        if (event.keyCode !in mediaKeys && !(event.keyCode == KeyEvent.KEYCODE_UNKNOWN && event.scanCode > 0)) return
        onSample(WheelInputSample(
            kind = "key", keyCode = event.keyCode, scanCode = event.scanCode, deviceId = event.deviceId,
            source = event.source, action = event.action, repeatCount = event.repeatCount,
            eventTimeMs = event.eventTime,
        ))
    }

    fun observeGenericMotionEvent(event: MotionEvent) {
        if (!active || event.action != MotionEvent.ACTION_SCROLL) return
        // Scrolling the dialog with a mouse/touchpad must not become a steering-wheel candidate.
        if (event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) return
        val scroll = event.getAxisValue(MotionEvent.AXIS_SCROLL)
        val vertical = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        val horizontal = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
        if (listOf(scroll, vertical, horizontal).any { !it.isFinite() }) return
        if (scroll == 0f && vertical == 0f && horizontal == 0f) return
        onSample(WheelInputSample(
            kind = "rotary", deviceId = event.deviceId, source = event.source, action = event.action,
            axisScroll = scroll, axisVertical = vertical, axisHorizontal = horizontal, eventTimeMs = event.eventTime,
        ))
    }
}
