package com.xingrui.manager.ui

import org.junit.Assert.*
import org.junit.Test

class ThemeModeTest {
    @Test fun missingAndUnrecognizedValuesFollowSystem() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromPreference(null))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromPreference("obsolete"))
        ThemeMode.entries.forEach { assertEquals(it, ThemeMode.fromPreference(it.value)) }
    }

    @Test fun manualModesOverrideSystemAndSystemModeTracksBothStates() {
        assertFalse(ThemeMode.DAY.isDark(false))
        assertFalse(ThemeMode.DAY.isDark(true))
        assertTrue(ThemeMode.NIGHT.isDark(false))
        assertTrue(ThemeMode.NIGHT.isDark(true))
        assertFalse(ThemeMode.SYSTEM.isDark(false))
        assertTrue(ThemeMode.SYSTEM.isDark(true))
    }
}
