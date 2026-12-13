package com.xingrui.manager

import android.os.SystemClock
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Device-side check that the collector writes exactly the guided wheel report and nothing in quick mode. */
@RunWith(AndroidJUnit4::class)
class CollectorWheelIntegrationTest {
    @Test fun fullCollectionWritesConfirmedWheelReportAndQuickDoesNot() { runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val full = Collector.collect(context, context.filesDir, Collector.PROFILE_FULL, null) {
            val now = SystemClock.uptimeMillis()
            val session = WheelCaptureSession(System.currentTimeMillis())
            session.start(now)
            session.tick(now + 600)
            val down = WheelInputSample("key", keyCode = KeyEvent.KEYCODE_MEDIA_NEXT, scanCode = 163,
                deviceId = 3, source = 0x101, action = 0, eventTimeMs = now + 700)
            session.accept(down, now + 700)
            session.accept(down.copy(action = 1, eventTimeMs = now + 800), now + 800)
            session.tick(now + 1700)
            session.confirm(now + 1700)
            session.finish(WheelFinishReason.USER_ENDED)
            session.report()
        }
        try {
            assertTrue(full.message, full.ok)
            val report = File(full.dir, WheelCaptureSession.REPORT_NAME).readText()
            assertTrue(report, report.contains("reason=user-ended"))
            assertTrue(report, report.contains("status=partial"))
            assertTrue(report, report.contains("keyCode=${KeyEvent.KEYCODE_MEDIA_NEXT}"))
            assertTrue(report, report.contains("status=user-confirmed"))
            assertTrue(File(full.dir, "manifest.txt").readText().contains(WheelCaptureSession.REPORT_NAME))

            val quick = Collector.collect(context, context.filesDir, Collector.PROFILE_QUICK, null)
            assertTrue(quick.message, quick.ok)
            assertFalse("Quick mode must not listen for keys",
                File(quick.dir, WheelCaptureSession.REPORT_NAME).exists())
            quick.zip?.delete()
            quick.dir?.deleteRecursively()
        } finally {
            full.zip?.delete()
            full.dir?.deleteRecursively()
        }
    } }
}
