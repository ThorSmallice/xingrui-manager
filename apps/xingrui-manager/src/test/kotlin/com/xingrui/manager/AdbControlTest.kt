package com.xingrui.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbControlTest {
    private fun snap(setting: Boolean, adbd: Boolean, usb: String = "", persist: String = "") =
        AdbSnapshot(setting = setting, adbdRunning = adbd, usbConfig = usb, persistUsbConfig = persist,
            usbState = usb, usbConnected = true, usbConfigured = true)

    @Test fun usbFunctionParsingAcceptsCompositeAndRejectsLookalikes() {
        assertTrue(AdbSnapshot.containsAdb("adb"))
        assertTrue(AdbSnapshot.containsAdb("mtp,adb"))
        assertTrue(AdbSnapshot.containsAdb(" mtp , adb "))
        assertFalse(AdbSnapshot.containsAdb("mtp"))
        assertFalse(AdbSnapshot.containsAdb(""))
        assertFalse(AdbSnapshot.containsAdb("adb_extra"))
    }

    @Test fun effectiveRequiresAdbdAndAdbUsbFunction() {
        assertTrue(snap(true, true, "adb", "adb").effective)
        assertFalse("persistent configuration is not runtime state", snap(true, true, "", "mtp,adb").effective)
        assertFalse("adbd stopped but function configured", snap(true, false, "adb", "adb").effective)
        assertFalse("adbd running but no adb function", snap(true, true, "mtp", "mtp").effective)
    }

    @Test fun persistedAdbRequestIsNotEvidenceOfAnAttachedHostOrWorkingUsbConnection() {
        val before = AdbSnapshot(false, false, "mtp", "adb", usbState = "mtp", usbConnected = false)
        val after = AdbSnapshot(true, true, "mtp,adb", "adb", usbState = "mtp,adb", usbConnected = false)
        assertEquals(AdbResult.APPLIED, AdbControl.evaluate(true, true, before, after).result)
        assertFalse(after.usbConnected == true)
    }

    @Test fun acceptedWriteThatOnlyChangedTheSettingIsNotApplied() {
        val outcome = AdbControl.evaluate(true, true, snap(false, false, "mtp", "mtp"), snap(true, false, "mtp", "mtp"))
        assertEquals(AdbResult.ACCEPTED_NOT_APPLIED, outcome.result)
        assertTrue(outcome.message.contains("厂商策略"))
        assertTrue(outcome.snapshot.setting)
        assertFalse(outcome.snapshot.effective)
    }

    @Test fun vendorKeepingAdbdRunningMakesDisableExplicitlyNotApplied() {
        // Shape seen in the E02 dump: adbd runs and the USB function stays adb.
        val outcome = AdbControl.evaluate(false, true, snap(true, true, "adb", "adb"), snap(false, true, "adb", "adb"))
        assertEquals(AdbResult.ACCEPTED_NOT_APPLIED, outcome.result)
        assertTrue(outcome.message.contains("厂商模式"))
    }

    @Test fun writeAcceptedButSettingNotPersistedIsReportedSeparately() {
        val outcome = AdbControl.evaluate(true, true, snap(false, false, "mtp", "mtp"), snap(false, false, "mtp", "mtp"))
        assertEquals(AdbResult.ACCEPTED_NOT_APPLIED, outcome.result)
        assertTrue(outcome.message.contains("未保存"))
        assertFalse(outcome.message.contains("已开启（"))
    }

    @Test fun missingRuntimeReadbackCannotBeReportedAsSuccessfullyApplied() {
        val before = AdbSnapshot(false, false, "mtp", "adb")
        val after = AdbSnapshot(true, true, "adb", "adb")
        val outcome = AdbControl.evaluate(true, true, before, after)
        assertEquals(AdbResult.ACCEPTED_NOT_APPLIED, outcome.result)
        assertTrue(outcome.message.contains("无法读取完整"))
    }

    @Test fun rejectedWriteReportsPermissionInsteadOfSuccess() {
        val outcome = AdbControl.evaluate(true, false, snap(false, false, "mtp", "mtp"), snap(false, false, "mtp", "mtp"))
        assertEquals(AdbResult.REJECTED, outcome.result)
        assertTrue(outcome.message.contains("WRITE_SECURE_SETTINGS"))
        assertFalse(outcome.message.contains("已开启（"))
    }

    @Test fun normalEnableAndDisableAreApplied() {
        val enabled = AdbControl.evaluate(true, true, snap(false, false, "mtp", "mtp"), snap(true, true, "adb", "adb"))
        assertEquals(AdbResult.APPLIED, enabled.result)
        assertTrue(enabled.message.contains("系统 ADB 功能已就绪"))
        assertTrue(enabled.message.contains("连通性尚未验证"))
        val disabled = AdbControl.evaluate(false, true, snap(true, true, "adb", "adb"), snap(false, false, "mtp", "mtp"))
        assertEquals(AdbResult.APPLIED, disabled.result)
        assertTrue(disabled.message.contains("USB 调试已关闭"))
    }

    @Test fun alreadyInRequestedStateIsReportedWithoutClaimingAFreshChange() {
        val outcome = AdbControl.evaluate(true, true, snap(true, true, "adb", "adb"), snap(true, true, "adb", "adb"))
        assertEquals(AdbResult.APPLIED, outcome.result)
        assertTrue(outcome.message.contains("操作前已是该状态"))
    }

    @Test fun describeExposesSettingAndRuntimeFields() {
        val text = AdbControl.describe(snap(true, true, "mtp,adb", "adb"))
        assertTrue(text.contains("adb_enabled=1"))
        assertTrue(text.contains("adbd=running"))
        assertTrue(text.contains("usb=mtp,adb"))
        assertTrue(text.contains("persist=adb"))
    }
}
