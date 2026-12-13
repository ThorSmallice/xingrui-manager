package com.xingrui.manager

import org.junit.Assert.*
import org.junit.Test

class WheelCaptureSessionTest {
    private fun key(time: Long, code: Int = 88, action: Int = 0, repeat: Int = 0, device: Int = 2) =
        WheelInputSample("key", keyCode = code, scanCode = 165, deviceId = device,
            source = 0x101, action = action, repeatCount = repeat, eventTimeMs = time)

    private fun ready(): WheelCaptureSession = WheelCaptureSession(123456L).apply {
        start(1000)
        tick(1500)
    }

    @Test fun walksAllFiveStepsAndExportsOnlyConfirmedGestures() {
        val session = ready()
        var time = 1600L
        assertEquals(listOf("previous", "next", "play-pause", "volume-up", "volume-down"), WheelControl.entries.map { it.id })
        WheelControl.entries.forEachIndexed { index, control ->
            assertEquals(control, session.state.control)
            session.accept(key(time, code = 88 + index), time)
            session.accept(key(time + 40, code = 88 + index, action = 1), time + 40)
            assertFalse(session.state.canConfirm)
            session.tick(time + 800)
            assertTrue(session.state.canConfirm)
            session.confirm(time + 800)
            time += 1400
        }
        assertTrue(session.state.finished)
        val report = session.report()
        assertTrue(report.contains("status=complete\n"))
        assertTrue(report.contains("confirmed=5/5"))
        assertEquals(5, Regex("status=user-confirmed").findAll(report).count())
        assertEquals(5, Regex("keyUpObserved=true").findAll(report).count())
        assertTrue(report.contains("startedAtEpochMs=123456"))
    }

    @Test fun ignoresOldEventsOrOrphanReleaseAndRepeatAtNewStep() {
        val session = ready()
        for (sample in listOf(key(1400), key(1600, action = 1), key(1600, repeat = 1))) session.accept(sample, 1600)
        assertTrue(session.state.samples.isEmpty())
        session.accept(key(1700), 1700)
        session.accept(key(1710, action = 1), 1710)
        session.accept(key(1800, code = 87), 1800)
        session.accept(key(1800, device = 3), 1800)
        assertEquals(2, session.state.samples.size)
        session.tick(2500)
        session.confirm(2500)
        session.accept(key(2600, action = 1), 2600)
        session.accept(key(3400, repeat = 5), 3400)
        assertTrue(session.state.samples.isEmpty())
        assertEquals(WheelControl.NEXT, session.state.control)
    }

    @Test fun retryAndFinishDiscardUnconfirmedSamplesButRetainEarlierConfirmations() {
        val session = ready()
        session.accept(key(1600), 1600)
        session.retry(1700)
        assertTrue(session.state.samples.isEmpty())
        session.accept(key(2300, code = 87), 2300)
        session.accept(key(2340, code = 87, action = 1), 2340)
        session.tick(3100)
        session.confirm(3100)
        session.accept(key(3700, code = 85), 3700)
        session.finish(WheelFinishReason.LEFT_FOREGROUND)
        val report = session.report()
        assertTrue(report.contains("status=partial\n"))
        assertTrue(report.contains("reason=left-foreground"))
        assertTrue(report.contains("keyCode=87,"))
        assertFalse(report.contains("keyCode=88,"))
        assertFalse(report.contains("keyCode=85,"))
        assertEquals(5, session.state.results.size)
        val state = session.state
        session.accept(key(4000), 4000)
        session.confirm(5000)
        assertEquals(state, session.state)
    }

    @Test fun timeoutDoesNotInventSignalAndSkipAllowsRemainingDiagnostics() {
        val session = ready()
        session.tick(16_500)
        assertEquals(WheelGuidePhase.TIMEOUT, session.state.phase)
        session.accept(key(17_000), 17_000)
        assertTrue(session.state.samples.isEmpty())
        session.skip(17_000)
        session.finish(WheelFinishReason.USER_ENDED)
        val report = session.report()
        assertTrue(report.contains("status=not-received"))
        assertTrue(report.contains("status=skipped\n"))
        assertFalse(report.contains("kind=key"))
        assertTrue(report.contains("reason=user-ended"))
    }

    @Test fun rotaryKeepsSignedAxesAndBoundsContinuousEvents() {
        val session = ready()
        session.accept(WheelInputSample("rotary", action = 8, axisScroll = Float.NaN, eventTimeMs = 1600), 1600)
        assertTrue(session.state.samples.isEmpty())
        repeat(100) { index ->
            session.accept(WheelInputSample("rotary", action = 8, deviceId = 4, source = 0x400000,
                axisScroll = -1f, axisVertical = .25f, eventTimeMs = 1600L + index), 1600L + index)
        }
        assertEquals(WheelCaptureSession.MAX_SAMPLES, session.state.samples.size)
        assertEquals(100 - WheelCaptureSession.MAX_SAMPLES, session.state.dropped)
        session.tick(2400)
        session.confirm(2400)
        session.finish(WheelFinishReason.USER_ENDED)
        val report = session.report()
        assertTrue(report.contains("axisScroll=-1.000,axisVScroll=0.250"))
        assertTrue(report.length < 20_000)
    }

    @Test fun longPressRetainsReleaseAtLimitAndCannotPopulateNextStepWithRepeats() {
        val session = ready()
        session.accept(key(1600), 1600)
        repeat(80) { session.accept(key(1610L + it, repeat = it + 1), 1610L + it) }
        session.accept(key(1800, action = 1), 1800)
        session.tick(2600)
        assertEquals(32, session.state.samples.size)
        assertEquals(1, session.state.samples.last().action)
        session.confirm(2600)
        session.accept(key(3200, repeat = 81), 3200)
        assertTrue(session.state.samples.isEmpty())
    }

    @Test fun delayedReleaseAfterQuietPeriodIsObservedBeforeConfirming() {
        val session = ready()
        session.accept(key(1600), 1600)
        session.tick(2600)
        assertTrue(session.state.keyHeld)
        assertFalse(session.state.canConfirm)
        session.confirm(2600)
        assertEquals(WheelControl.PREVIOUS, session.state.control)
        session.accept(key(4000, action = 1), 4000)
        session.tick(4800)
        assertTrue(session.state.canConfirm)
        session.confirm(4800)
        assertEquals(WheelControl.NEXT, session.state.control)
        assertEquals(1, session.state.results.first().samples.last().action)
    }

    @Test fun trailingRotaryEventsDelayArmingTheNextStep() {
        val session = ready()
        fun scroll(time: Long) = WheelInputSample("rotary", action = 8, axisScroll = 1f, eventTimeMs = time)
        session.accept(scroll(1600), 1600)
        session.tick(2400)
        session.confirm(2400)
        session.accept(scroll(2800), 2800)
        session.accept(scroll(3300), 3300)
        assertEquals(WheelGuidePhase.PREPARING, session.state.phase)
        assertTrue(session.state.samples.isEmpty())
        session.tick(4000)
        assertEquals(WheelGuidePhase.WAITING, session.state.phase)
    }

    @Test fun secondPressBeforeQuietBlocksConfirmUntilItsOwnRelease() {
        val session = ready()
        session.accept(key(1600), 1600)
        session.accept(key(1650, action = 1), 1650)
        session.accept(key(1700), 1700)
        session.tick(2500)
        assertEquals(WheelGuidePhase.RECEIVED, session.state.phase)
        assertTrue(session.state.keyHeld)
        assertFalse(session.state.canConfirm)
        session.confirm(2500)
        assertEquals(WheelControl.PREVIOUS, session.state.control)
        session.accept(key(3000, action = 1), 3000)
        session.tick(3800)
        assertFalse(session.state.keyHeld)
        assertTrue(session.state.canConfirm)
        session.confirm(3800)
        assertEquals(WheelControl.NEXT, session.state.control)
        assertEquals(4, session.state.results.first().samples.size)
    }

    @Test fun headlessReportIsExplicitAndHasNoSamples() {
        val report = WheelCaptureSession.unavailable(WheelFinishReason.NO_UI)
        assertTrue(report.contains("reason=no-foreground-ui"))
        assertEquals(5, Regex("sampleCount=0").findAll(report).count())
        assertFalse(report.contains("kind=key"))
        assertEquals("20-wheel-input.txt", WheelCaptureSession.REPORT_NAME)
    }
}
