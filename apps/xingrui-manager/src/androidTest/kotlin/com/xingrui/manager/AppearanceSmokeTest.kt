package com.xingrui.manager

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xingrui.manager.ui.ThemeMode
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real UI selection, durable preference restore and configuration-driven system mode. */
@RunWith(AndroidJUnit4::class)
class AppearanceSmokeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun choose(mode: ThemeMode) {
        compose.onAllNodesWithTag("appearance-button").onFirst().performClick()
        compose.onNodeWithTag("theme-mode-${mode.value}").performClick().assertIsSelected()
        compose.onNodeWithTag("appearance-done").performClick()
        compose.waitForIdle()
    }

    private fun assertTheme(dark: Boolean) {
        compose.onNodeWithTag(if (dark) "manager-night" else "manager-day").assertExists()
        compose.onNodeWithTag(if (dark) "manager-day" else "manager-night").assertDoesNotExist()
    }

    private fun shell(command: String): String = InstrumentationRegistry.getInstrumentation().uiAutomation
        .executeShellCommand(command).use { descriptor ->
            java.io.FileInputStream(descriptor.fileDescriptor).bufferedReader().use { it.readText() }
        }

    @Test fun selectedModeUpdatesEveryPageAndSurvivesActivityRecreation() {
        val preferences = compose.activity.getSharedPreferences("xingrui", 0)
        val original = preferences.getString(ThemeMode.PREFERENCE_KEY, null)
        val originalTab = preferences.getInt("tab", 0)
        try {
            choose(ThemeMode.DAY)
            assertTheme(false)
            assertEquals("day", preferences.getString(ThemeMode.PREFERENCE_KEY, null))
            compose.activityRule.scenario.recreate()
            compose.waitForIdle()
            assertTheme(false)
            compose.onNodeWithTag("nav-files").performClick()
            compose.onNodeWithText("存储位置").assertExists()
            choose(ThemeMode.NIGHT)
            assertTheme(true)
            compose.onNodeWithTag("nav-system").performClick()
            compose.onNodeWithText("设备信息").assertExists()
            assertTheme(true)
            compose.activityRule.scenario.recreate()
            compose.waitForIdle()
            assertTheme(true)
            choose(ThemeMode.SYSTEM)
            assertEquals("system", preferences.getString(ThemeMode.PREFERENCE_KEY, null))
        } finally {
            compose.runOnIdle {
                preferences.edit().putInt("tab", originalTab).apply {
                    if (original == null) remove(ThemeMode.PREFERENCE_KEY) else putString(ThemeMode.PREFERENCE_KEY, original)
                }.commit()
            }
        }
    }

    @Test fun systemModeRespondsLiveAndManualModesStayFixed() {
        val preferences = compose.activity.getSharedPreferences("xingrui", 0)
        val original = preferences.getString(ThemeMode.PREFERENCE_KEY, null)
        val originalTab = preferences.getInt("tab", 0)
        val originalSystem = shell("cmd uimode night").substringAfter("Night mode: ").trim()
        require(originalSystem in setOf("yes", "no", "auto")) { "Unknown original UI mode: $originalSystem" }
        try {
            choose(ThemeMode.SYSTEM)
            shell("cmd uimode night yes")
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("manager-night").fetchSemanticsNodes().isNotEmpty() }
            assertTheme(true)
            choose(ThemeMode.DAY)
            assertTheme(false)
            shell("cmd uimode night no")
            compose.waitForIdle()
            assertTheme(false)
            choose(ThemeMode.NIGHT)
            assertTheme(true)
            choose(ThemeMode.SYSTEM)
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("manager-day").fetchSemanticsNodes().isNotEmpty() }
            assertTheme(false)
        } finally {
            shell("cmd uimode night $originalSystem")
            compose.runOnIdle {
                preferences.edit().putInt("tab", originalTab).apply {
                    if (original == null) remove(ThemeMode.PREFERENCE_KEY) else putString(ThemeMode.PREFERENCE_KEY, original)
                }.commit()
            }
        }
    }
}
