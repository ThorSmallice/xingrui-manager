package com.xingrui.manager

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WheelVehicleInputTest {
    private val top = 557872225
    private val wheelProperties = setOf(top, 557872226, 557872227, 557872228, 557872232, 557872532, 557872805, 557872815)

    @Test fun rejectsUnrelatedProperties() {
        assertFalse(WheelPropertyChanges(wheelProperties).accept(291504648, 0, 0, 30, 200, 100))
    }

    @Test fun ignoresInitialValueAndOnlyAcceptsFreshAvailableWheelChanges() {
        val changes = WheelPropertyChanges(wheelProperties)
        assertFalse(changes.accept(top, 0, 0, 1, 200, 100))
        assertTrue(changes.accept(top, 0, 0, 2, 300, 100))
        assertFalse(changes.accept(top, 0, 0, 3, 250, 100))
        assertFalse(changes.accept(top, 0, 1, 3, 400, 100))
        assertFalse(changes.accept(557872229, 0, 0, 3, 500, 100))
        assertFalse(changes.accept(557872805, 0, 0, 1, 600, 100))
        assertTrue(changes.accept(557872805, 0, 0, 2, 700, 100))
        assertFalse(changes.accept(557872805, 0, 0, 2, 800, 100))
    }

    @Test fun confirmedVehicleGestureKeepsItsPropertySource() {
        val session = WheelCaptureSession(2000).apply {
            start(1000)
            tick(1500)
            accept(WheelInputSample("vehicle-property", eventTimeMs = 1600, propertyId = top,
                propertyValue = 2, propertyTimestampNanos = 300), 1600)
            tick(2400)
            confirm(2400)
            finish(WheelFinishReason.USER_ENDED)
        }
        assertTrue(session.report().contains("kind=vehicle-property,propertyId=$top,areaId=0,value=2"))
        assertTrue(session.report().contains("confirmed=1/5"))
    }
}
