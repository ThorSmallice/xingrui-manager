package com.xingrui.manager

import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class CoreStorageTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var root: File

    @Before fun configure() {
        root = temporary.newFolder("user")
        FileOps.configureRoots(listOf(root))
    }

    @Test fun writesFailClosedWithoutAnExplicitUserRoot() {
        FileOps.configureRoots(emptyList())
        assertThrows(IOException::class.java) { FileOps.newOutput(File(root, "denied.txt")) }
    }

    @Test fun canonicalTraversalAndSiblingPrefixCannotEscape() {
        val policy = UserStoragePolicy(listOf(root))
        assertThrows(IOException::class.java) { policy.require(File(root, "../outside.txt")) }
        assertThrows(IOException::class.java) { policy.require(File(root.parentFile, "user-other/file.txt")) }
        assertEquals(File(root, "ok.txt").canonicalFile, policy.require(File(root, "child/../ok.txt")))
    }

    @Test fun storageRootCannotBeDeletedOrMoved() {
        File(root, "keep.txt").writeText("keep")
        assertFalse(FileOps.delete(root))
        assertTrue(File(root, "keep.txt").exists())
        assertThrows(IOException::class.java) { FileOps.move(root, temporary.root) }
    }

    @Test fun incomingNamesCannotExpressPaths() {
        for (name in listOf("", ".", "..", "../bad", "a/b", "a\\b", "/tmp/a", "bad\u0000name"))
            assertThrows("name=$name", IOException::class.java) { FileOps.safeChild(root, name) }
    }

    @Test fun newOutputNeverOverwritesAnExistingFile() {
        val file = File(root, "same.txt").apply { writeText("original") }
        assertThrows(IOException::class.java) { FileOps.newOutput(file).close() }
        assertEquals("original", file.readText())
    }

    @Test fun atomicFailureKeepsExistingContentAndRemovesPartialFile() {
        val file = File(root, "settings.json").apply { writeText("old") }
        assertThrows(IOException::class.java) {
            FileOps.atomicWrite(file) { output -> output.write("new".toByteArray()); throw IOException("injected failure") }
        }
        assertEquals("old", file.readText())
        assertEquals(listOf("settings.json"), root.list()!!.toList())
    }

    @Test fun atomicSuccessReplacesExactlyTheRequestedUserFile() {
        val file = File(root, "settings.json").apply { writeText("old") }
        FileOps.atomicWrite(file) { it.write("new".toByteArray()) }
        assertEquals("new", file.readText())
        assertEquals(1, root.list()!!.size)
    }

    @Test fun copyRetainsDirectoryContentsAndUsesCollisionNames() {
        val source = File(root, "source").apply { mkdir() }
        File(source, "a.txt").writeText("A")
        File(source, "nested").mkdir()
        File(source, "nested/b.bin").writeBytes(byteArrayOf(0, 1, -1))
        val destination = File(root, "dest").apply { mkdir() }
        File(destination, "source").mkdir()
        assertEquals(2, FileOps.copy(source, destination))
        assertEquals("A", File(destination, "source(1)/a.txt").readText())
        assertArrayEquals(byteArrayOf(0, 1, -1), File(destination, "source(1)/nested/b.bin").readBytes())
        assertTrue(source.exists())
    }

    @Test fun copyingOrMovingIntoOwnCanonicalDescendantIsRejected() {
        val source = File(root, "source").apply { mkdir() }
        val nested = File(source, "nested").apply { mkdir() }
        val disguised = File(nested, "../nested")
        assertThrows(IOException::class.java) { FileOps.copy(source, disguised) }
        assertThrows(IOException::class.java) { FileOps.move(source, disguised) }
        assertTrue(source.exists())
    }

    @Test fun successfulMoveAndRecursiveDeleteReportActualResult() {
        val source = File(root, "src.txt").apply { writeText("payload") }
        val destination = File(root, "target").apply { mkdir() }
        assertTrue(FileOps.move(source, destination))
        assertFalse(source.exists())
        assertEquals("payload", File(destination, "src.txt").readText())
        assertTrue(FileOps.delete(destination))
        assertFalse(destination.exists())
        assertFalse(FileOps.delete(destination))
    }

    @Test fun symbolicLinkCannotEscapeOrBeFollowedForWrites() {
        val outside = temporary.newFolder("outside")
        val secret = File(outside, "secret.txt").apply { writeText("untouched") }
        val link = File(root, "link").toPath()
        try { Files.createSymbolicLink(link, outside.toPath()) }
        catch (error: Exception) { assumeNoException("Host does not permit symlinks", error) }
        assertThrows(IOException::class.java) { FileOps.newOutput(File(root, "link/secret.txt")).close() }
        assertFalse(FileOps.delete(link.toFile()))
        assertEquals("untouched", secret.readText())
    }

    @Test fun symlinksWithinUserStorageAreAlsoRejected() {
        val actual = File(root, "actual").apply { mkdir() }
        val link = File(root, "alias").toPath()
        try { Files.createSymbolicLink(link, actual.toPath()) }
        catch (error: Exception) { assumeNoException("Host does not permit symlinks", error) }
        assertThrows(IOException::class.java) { FileOps.safeChild(link.toFile(), "new.txt") }
    }

    @Test fun recursiveDeletePreflightsLinksBeforeDeletingAnySibling() {
        val outside = temporary.newFolder("outside")
        val folder = File(root, "folder").apply { mkdir() }
        val keep = File(folder, "a-keep.txt").apply { writeText("keep") }
        try { Files.createSymbolicLink(File(folder, "z-link").toPath(), outside.toPath()) }
        catch (error: Exception) { assumeNoException("Host does not permit symlinks", error) }
        assertFalse(FileOps.delete(folder))
        assertTrue(keep.exists())
    }

    @Test fun recorderDirectoriesCanBeExportedButNeverModified() {
        val recorder = File(root, "DVR").apply { mkdir() }
        File(recorder, "drive.mp4").writeText("recording")
        val export = File(root, "export").apply { mkdir() }
        assertFalse(FileOps.delete(recorder))
        assertThrows(IOException::class.java) { FileOps.move(recorder, export) }
        assertThrows(IOException::class.java) { FileOps.newOutput(File(recorder, "other.mp4")) }
        assertEquals(1, FileOps.copy(recorder, export))
        assertEquals("recording", File(export, "DVR/drive.mp4").readText())
    }

    @Test fun everyDiscoveredRecorderNameIsProtectedFromWriteMoveAndRecursiveDelete() {
        val target = File(root, "export").apply { mkdir() }
        for (name in listOf("DCIM", "Movies", "Record", "Camera", "VIDEO", "DVR")) {
            val parent = File(root, "capture-$name").apply { mkdir() }
            val keep = File(parent, "keep.txt").apply { writeText("keep") }
            val recording = File(parent, "$name/drive.mp4").apply { parentFile!!.mkdir(); writeText("recording") }
            assertThrows(IOException::class.java) { FileOps.newOutput(File(recording.parentFile, "new.mp4")) }
            assertThrows(IOException::class.java) { FileOps.move(recording, target) }
            assertFalse(FileOps.delete(recording))
            assertFalse(FileOps.delete(parent))
            assertTrue(keep.exists())
            assertEquals(1, FileOps.copy(recording, target))
            assertEquals("recording", recording.readText())
        }
    }

    @Test fun parentOfRecorderCannotBeMovedOrPartiallyDeleted() {
        val parent = File(root, "capture").apply { mkdir() }
        val keep = File(parent, "keep.txt").apply { writeText("keep") }
        File(parent, "DashCam").mkdir()
        File(parent, "DashCam/record.ts").writeText("video")
        val destination = File(root, "target").apply { mkdir() }
        assertFalse(FileOps.delete(parent))
        assertThrows(IOException::class.java) { FileOps.move(parent, destination) }
        assertTrue(keep.exists())
    }

    @Test fun apkScanHonorsDepthHiddenAndPrivateDataBoundaries() {
        File(root, "top.APK").writeText("apk")
        File(root, ".hidden.apk").writeText("hidden")
        File(root, "one").mkdir()
        File(root, "one/first.apk").writeText("apk")
        File(root, "one/two").mkdir()
        File(root, "one/two/second.apk").writeText("apk")
        File(root, "Android").mkdir()
        File(root, "Android/private.apk").writeText("skip")
        assertEquals(setOf("top.APK"), Storage.scanApks(root, 0).map { it.name }.toSet())
        assertEquals(setOf("top.APK", "first.apk"), Storage.scanApks(root, 1).map { it.name }.toSet())
        assertEquals(setOf("top.APK", "first.apk", "second.apk"), Storage.scanApks(root, 6).map { it.name }.toSet())
    }

    @Test fun apkScanNeverExceedsThreeHundredResults() {
        for (index in 0..305) File(root, "file-$index.apk").writeText("apk")
        assertEquals(300, Storage.scanApks(root, 4).size)
    }
}

class CorePackageValidationTest {
    private val signerA = "a".repeat(64)
    private val signerB = "a".repeat(16) + "b".repeat(48)

    @Test fun sha256FingerprintContainsEveryByte() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", ApkValidation.digest("abc".toByteArray()))
    }

    @Test fun matchingFirstEightBytesIsInsufficient() {
        assertFalse(ApkValidation.sameSigners(setOf(signerA), setOf(signerB)))
    }

    @Test fun everyActiveSignerMustMatchAndEmptySignaturesFailClosed() {
        assertTrue(ApkValidation.sameSigners(setOf(signerA, signerB), setOf(signerB, signerA)))
        assertFalse(ApkValidation.sameSigners(setOf(signerA, signerB), setOf(signerA)))
        assertFalse(ApkValidation.sameSigners(emptySet(), emptySet()))
        assertFalse(ApkValidation.sameSigners(setOf("a"), setOf("a")))
    }

    @Test fun selfUpdatesRequireIncreasingVersionAndEveryUpdateRefusesDowngrade() {
        assertNotNull(ApkValidation.updateError(31, 30, setOf(signerA), setOf(signerA), false))
        assertNotNull(ApkValidation.updateError(31, 31, setOf(signerA), setOf(signerA), true))
        assertNull(ApkValidation.updateError(31, 32, setOf(signerA), setOf(signerA), true))
        assertNull(ApkValidation.updateError(31, 31, setOf(signerA), setOf(signerA), false))
    }

    @Test fun updatesCannotSkipSignatureValidationWhenVersionIncreases() {
        assertNotNull(ApkValidation.updateError(31, 32, emptySet(), setOf(signerA), true))
        assertNotNull(ApkValidation.updateError(31, 32, setOf(signerA), setOf(signerB), true))
    }

    @Test fun api26DoesNotInvokeLongVersionCodeApi() {
        assertEquals(31L, ApiCompatibility.versionCode(26, 31) { error("API 28 invoked on API 26") })
        assertEquals(31L, ApiCompatibility.versionCode(27, 31) { error("API 28 invoked on API 27") })
    }

    @Test fun api28RetainsUpperVersionCodeBits() {
        assertEquals(0x1_0000_001fL, ApiCompatibility.versionCode(28, 31) { 0x1_0000_001fL })
    }

    @Test fun systemUpdatedSystemCoreUidAndSelfAppsCannotBeManaged() {
        assertFalse(AppSafetyPolicy.canManage(1, 10001, "system", "self"))
        assertFalse(AppSafetyPolicy.canManage(128, 10001, "updated-system", "self"))
        assertFalse(AppSafetyPolicy.canManage(0, 1000, "core", "self"))
        assertFalse(AppSafetyPolicy.canManage(0, 10001, "self", "self"))
        assertTrue(AppSafetyPolicy.canManage(0, 10001, "user.app", "self"))
    }

    @Test fun sessionCommitAlwaysPrecedesClose() {
        val calls = mutableListOf<String>()
        InstallSessionLifecycle.submit({ calls += "write+fsync" }, { calls += "commit" }, { calls += "close" }, { calls += "abandon" })
        assertEquals(listOf("write+fsync", "commit", "close"), calls)
    }

    @Test fun failedSessionWriteClosesAndAbandonsWithoutCommit() {
        val calls = mutableListOf<String>()
        assertThrows(IOException::class.java) {
            InstallSessionLifecycle.submit({ calls += "write"; throw IOException("disk full") },
                { calls += "commit" }, { calls += "close" }, { calls += "abandon" })
        }
        assertEquals(listOf("write", "close", "abandon"), calls)
    }

    @Test fun failedCommitIsClosedAndAbandoned() {
        val calls = mutableListOf<String>()
        assertThrows(IOException::class.java) {
            InstallSessionLifecycle.submit({ calls += "write" }, { calls += "commit"; throw IOException("rejected") },
                { calls += "close" }, { calls += "abandon" })
        }
        assertEquals(listOf("write", "commit", "close", "abandon"), calls)
    }
}

class CoreCarDataTest {
    @Test fun missingSnapshotValuesAreNaNWhileRealZeroIsPresent() {
        val snapshot = CarData.Snapshot()
        assertFalse(snapshot.hasAny())
        assertTrue(snapshot.speed.isNaN())
        assertTrue(snapshot.tires.all { it.isNaN() })
        snapshot.speed = 0f
        assertTrue(snapshot.hasAny())
    }

    @Test fun parsesExplicitFiniteNumbersAndValues() {
        assertEquals(0f, CarValueParser.parse("0"), 0f)
        assertEquals(12.5f, CarValueParser.parse("value=12.5"), 0f)
        assertEquals(12.5f, CarValueParser.parse("CarPropertyValue{mPropertyId=291504647, mAreaId=0, mStatus=0, mTimestamp=12345, mValue=12.5}"), 0f)
        assertEquals(120f, CarValueParser.parse("{\"status\":0,\"value\":1.2e2}"), 0f)
    }

    @Test fun ignoresPropertyIdsAreasTimestampsAndErrorNumbers() {
        for (text in listOf("propertyId=291504647 areaId=0 timestamp=12345", "status=0", "Error reading property 291504647: -2",
            "Unknown command. usage: property get 291504647 0", "[exit 1， no output]", "property 291504647 area 0"))
            assertTrue("Must not infer a value from: $text", CarValueParser.parse(text).isNaN())
    }

    @Test fun unavailablePropertyWithZeroPayloadStaysMissing() {
        for (text in listOf("status=1 value=0", "mStatus=2 mValue=0", "status=UNAVAILABLE value=0", "value=NaN", "value=Infinity", "value=1e999", "Permission denied value=0"))
            assertTrue("Must remain missing: $text", CarValueParser.parse(text).isNaN())
    }

    @Test fun conversionsDoNotInventUnavailableValues() {
        assertTrue(CarReadingConversions.speed(Float.NaN, Float.NaN).isNaN())
        assertEquals(36f, CarReadingConversions.speed(Float.NaN, 10f), 0.001f)
        assertEquals(36f, CarReadingConversions.speed(10f, 10f), 0.001f)
        assertEquals(36f, CarReadingConversions.speed(Float.NaN, -10f), 0.001f)
        assertTrue(CarReadingConversions.tireBar(-1f).isNaN())
        assertEquals(2.4f, CarReadingConversions.tireBar(240f), 0.001f)
        assertEquals(0.024f, CarReadingConversions.tireBar(2.4f), 0.0001f)
        assertEquals(123.5f, CarReadingConversions.rangeKm(123_500f), 0.001f)
        assertEquals(50f, CarReadingConversions.fuelPercent(25_000f, 50_000f), 0.001f)
        assertTrue(CarReadingConversions.fuelPercent(50f, Float.NaN).isNaN())
        assertTrue(CarReadingConversions.fuelPercent(50f, 0f).isNaN())
        assertTrue(CarReadingConversions.fuelPercent(60_000f, 50_000f).isNaN())
        assertTrue(CarReadingConversions.nonnegative(Float.POSITIVE_INFINITY).isNaN())
    }

    @Test fun stopAndRapidRestartCannotReactivateOldWorkerOrFinishNewWorker() {
        val gate = PollingSessionGate()
        val old = gate.begin()
        assertTrue(gate.active(old))
        gate.stop()
        assertFalse(gate.active(old))
        val fresh = gate.begin()
        assertTrue(gate.active(fresh))
        assertFalse(gate.active(old))
        gate.finish(old)
        assertTrue(gate.active(fresh))
        gate.finish(fresh)
        assertFalse(gate.isRunning())
    }
}

class CoreDiagnosticCommandTest {
    @Test fun permitsOnlyKnownReadOperationsAndKnownVehicleProperties() {
        assertEquals(listOf("getprop"), DiagnosticCommands.arguments("getprop"))
        assertEquals(listOf("cmd", "car_service", "property", "get", "291504647", "0"),
            DiagnosticCommands.arguments("cmd car_service property get 291504647 0"))
        assertNotNull(DiagnosticCommands.arguments("dumpsys car_service"))
    }

    @Test fun rejectsShellOperatorsRootFirmwareWritesAndVehicleSetters() {
        for (command in listOf("getprop; rm -rf /", "getprop | cat", "su -c id", "mount -o rw,remount /system",
            "pm install -r -d /sdcard/a.apk", "pm uninstall com.system", "settings put global adb_enabled 1",
            "cmd car_service property set 291504647 0 0", "cmd car_service property get 123456789 0", "getprop $(id)",
            "cat /data/data/other.app/files/private.key", "logcat -c"))
            assertNull("Unexpected permitted command: $command", DiagnosticCommands.arguments(command))
    }
}
