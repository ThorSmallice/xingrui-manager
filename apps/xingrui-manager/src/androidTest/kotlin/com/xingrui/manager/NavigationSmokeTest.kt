package com.xingrui.manager

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Emulator smoke checks: real navigation, no legacy View pages, and read-only polling lifetime. */
@RunWith(AndroidJUnit4::class)
class NavigationSmokeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun allFiveDestinationsRenderAndVehiclePollingStopsOffDashboard() {
        compose.waitForIdle()
        compose.onAllNodesWithText("仪表盘").onLast().performClick()
        compose.onNodeWithText("车辆总里程").assertExists()
        compose.onAllNodesWithText("应用").onLast().performClick()
        compose.onNodeWithText("搜索应用名或包名").assertExists()
        compose.waitForIdle()
        assertFalse(CarData.isRunning())
        compose.onAllNodesWithText("传输").onLast().performClick()
        compose.onNodeWithText("局域网互传").assertExists()
        compose.onAllNodesWithText("文件").onLast().performClick()
        compose.onNodeWithText("存储位置").assertExists()
        compose.onAllNodesWithText("系统").onLast().performClick()
        compose.onNodeWithText("设备信息").assertExists()
        compose.onNodeWithText("GNU AGPL v3.0").assertExists()
    }
}
