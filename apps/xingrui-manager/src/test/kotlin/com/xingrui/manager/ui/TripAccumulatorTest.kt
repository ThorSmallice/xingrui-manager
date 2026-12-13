package com.xingrui.manager.ui

import org.junit.Assert.*
import org.junit.Test

class TripAccumulatorTest {
    @Test fun missingReadingsDoNotAccumulateOrBecomeZeroReadings() {
        val trip = TripAccumulator()
        assertEquals(0f, trip.accept(Float.NaN), 0f)
        assertEquals(0f, trip.accept(100f), 0f)
        assertEquals(2f, trip.accept(102f), 0f)
        assertEquals(0f, trip.accept(Float.NaN), 0f)
        assertEquals(3f, trip.accept(105f), 0f)
        assertEquals(5f, trip.distance, 0f)
    }
    @Test fun decreasedOdometerResetsBaselineWithoutSubtractingMileage() {
        val trip = TripAccumulator()
        trip.accept(100f); trip.accept(102f)
        assertEquals(0f, trip.accept(50f), 0f)
        assertEquals(1f, trip.accept(51f), 0f)
        assertEquals(3f, trip.distance, 0f)
    }
}
