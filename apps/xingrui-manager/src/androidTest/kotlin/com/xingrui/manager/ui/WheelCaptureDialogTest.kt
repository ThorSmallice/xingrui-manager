package com.xingrui.manager.ui

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xingrui.manager.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real-device checks. Events are constructed in-process and dispatched to a window callback, never injected globally. */
@RunWith(AndroidJUnit4::class)
class WheelCaptureDialogTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun windowObserverPreservesDelegationAndDetachesOnClose() {
        compose.runOnIdle {
            val samples = mutableListOf<WheelInputSample>()
            val capture = WheelInputCapture { samples += it }.apply { active = true }
            val window = compose.activity.window
            val original = window.callback
            var delegated = 0
            val base = object : Window.Callback by original {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean { delegated++; return false }
                override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean { delegated++; return true }
            }
            window.callback = base
            val binding = WheelDialogInputBinding(window, capture)
            val observed = window.callback
            try {
                assertFalse(observed.dispatchKeyEvent(KeyEvent(1000, 1000, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS, 0)))
                assertFalse(observed.dispatchKeyEvent(KeyEvent(1000, 1040, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS, 0)))
                observed.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
                observed.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
                assertEquals(2, samples.size)
                val axes = MotionEvent.PointerCoords().apply { setAxisValue(MotionEvent.AXIS_SCROLL, -1f) }
                val properties = MotionEvent.PointerProperties().apply { id = 0 }
                val scroll = MotionEvent.obtain(2000, 2000, MotionEvent.ACTION_SCROLL, 1, arrayOf(properties), arrayOf(axes),
                    0, 0, 1f, 1f, 4, 0, InputDevice.SOURCE_ROTARY_ENCODER, 0)
                try {
                    assertTrue(observed.dispatchGenericMotionEvent(scroll))
                    scroll.source = InputDevice.SOURCE_MOUSE
                    observed.dispatchGenericMotionEvent(scroll)
                } finally { scroll.recycle() }
                assertEquals(3, samples.size)
                assertEquals(-1f, samples.last().axisScroll)
                assertEquals(6, delegated)
                binding.close()
                assertSame(base, window.callback)
                assertFalse(capture.active)
                observed.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT))
                assertEquals(3, samples.size)
                assertEquals(7, delegated)
            } finally {
                binding.close()
                window.callback = original
            }
        }
    }

    @Test fun productionHostBindsDialogWindowReceivesMediaKeyAndDetaches() {
        val samples = mutableListOf<WheelInputSample>()
        val capture = WheelInputCapture { samples += it }
        val visible = mutableStateOf(true)
        var dialogWindow: Window? = null
        compose.setContent {
            ManagerTheme(ThemeMode.DAY) {
                if (visible.value) Dialog(onDismissRequest = {},
                    properties = DialogProperties(dismissOnClickOutside = false)) {
                    WheelDialogInputHost(capture, onBound = { dialogWindow = it },
                        onUnavailable = {}, onStopped = {}, onDetached = {})
                    Box(Modifier.size(120.dp))
                }
            }
        }
        compose.waitForIdle()
        val window = requireNotNull(dialogWindow) { "Dialog window was not discovered" }
        assertNotSame(compose.activity.window, window)
        assertTrue(capture.active)
        compose.runOnUiThread {
            window.callback.dispatchKeyEvent(KeyEvent(100, 100, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, 0))
            window.callback.dispatchKeyEvent(KeyEvent(100, 160, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_NEXT, 0))
        }
        compose.waitForIdle()
        assertEquals(2, samples.size)
        assertEquals(KeyEvent.KEYCODE_MEDIA_NEXT, samples.first().keyCode)
        compose.runOnUiThread { visible.value = false }
        compose.waitForIdle()
        assertFalse(capture.active)
        compose.runOnUiThread {
            window.callback.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS))
        }
        compose.waitForIdle()
        assertEquals("A detached guide must not observe further events", 2, samples.size)
    }

    @Test fun dialogRendersFivePromptsAndEndsWithoutAnInputSignal() {
        val guide = mutableStateOf(WheelGuideState(phase = WheelGuidePhase.WAITING))
        val visible = mutableStateOf(true)
        var ready = 0
        var finish: WheelFinishReason? = null
        compose.setContent {
            ManagerTheme(ThemeMode.DAY) {
                if (visible.value) WheelCaptureDialog(guide.value,
                    onReady = { ready++ }, onTick = {}, onSample = {}, onConfirm = {}, onRetry = {},
                    onSkip = { guide.value = guide.value.copy(index = guide.value.index + 1) },
                    onFinish = { reason -> if (visible.value) { finish = reason; visible.value = false } })
            }
        }
        compose.waitForIdle()
        assertEquals(1, ready)
        WheelControl.entries.forEachIndexed { index, control ->
            compose.onNodeWithText(control.instruction).assertIsDisplayed()
            compose.onNodeWithTag("wheel-confirm").assertIsNotEnabled()
            compose.onNodeWithTag("wheel-end").assertIsDisplayed()
            if (index < WheelControl.entries.lastIndex) compose.onNodeWithTag("wheel-skip").performClick()
        }
        compose.onNodeWithTag("wheel-end").performClick()
        compose.onNodeWithTag("wheel-guide").assertDoesNotExist()
        assertEquals(WheelFinishReason.USER_ENDED, finish)
    }
}
