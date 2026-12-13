package com.xingrui.manager

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Real archive parsing: local APKs must remain visible before their package is installed. */
@RunWith(AndroidJUnit4::class)
class ApkArchiveTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun signedUninstalledArchiveIsValidWithCompleteFingerprint() {
        val context = instrumentation.targetContext
        val file = File.createTempFile("uninstalled-archive-", ".apk", context.cacheDir)
        try {
            instrumentation.context.assets.open("uninstalled-demo.apk").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val apk = Apks.parse(context, file)
            assertTrue("Signed uninstalled APK was discarded: ${apk.pkg}", apk.valid)
            assertEquals("com.xingrui.demoapp", apk.pkg)
            assertEquals(1L, apk.versionCode)
            assertFalse(apk.installed)
            assertEquals("deb06bf01c2f3a71b756e6043f34cfe8068076689742a160446e6917d79cd4aa", apk.signer)
        } finally {
            file.delete()
        }
    }

    @Suppress("DEPRECATION")
    @Test fun vendorArchiveFlagsRequestLegacyAndModernSigningData() {
        assertTrue(Apks.signatureFlags() and PackageManager.GET_SIGNATURES != 0)
        if (android.os.Build.VERSION.SDK_INT >= 28)
            assertTrue(Apks.signatureFlags() and PackageManager.GET_SIGNING_CERTIFICATES != 0)
    }

    @Suppress("DEPRECATION")
    @Test fun modernActiveSignersAreUnaffectedByLegacyHistory() {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 28)
        val context = instrumentation.targetContext
        val pkg = context.packageManager.getPackageInfo(context.packageName, Apks.signatureFlags())
        val expected = Apks.signers(pkg)
        assertTrue("Installed target has no active signing certificates", expected.isNotEmpty())
        pkg.signatures = arrayOf(Signature(byteArrayOf(9, 8, 7)))
        assertEquals(expected, Apks.signers(pkg))
    }

    @Suppress("DEPRECATION")
    @Test fun legacySignersCannotReplaceMissingActiveSignersOnModernAndroid() {
        val first = Signature(byteArrayOf(0, 1, 2))
        val second = Signature(byteArrayOf(3, 4, 5))
        val pkg = PackageInfo().apply { signatures = arrayOf(first, second) }
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            assertTrue("Modern Android requires the active signer set", Apks.signers(pkg).isEmpty())
        } else {
            assertEquals(setOf(ApkValidation.digest(first.toByteArray()), ApkValidation.digest(second.toByteArray())), Apks.signers(pkg))
        }
        pkg.signatures = emptyArray()
        assertTrue(Apks.signers(pkg).isEmpty())
    }
}
