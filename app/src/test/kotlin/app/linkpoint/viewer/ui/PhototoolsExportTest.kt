package app.linkpoint.viewer.ui

import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotResolution
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PhototoolsExportTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File(relativePath),
            File("app/$relativePath"),
        )
        return candidates.first { it.isFile }.readText()
    }

    @Test
    fun save2dSnapshotForwardsSelectedFormatAndResolution() = runBlocking {
        val forwarded = mutableListOf<Pair<SnapshotFormat, SnapshotResolution>>()
        val capturingStates = mutableListOf<Boolean>()
        val haptics = mutableListOf<HapticEffect>()
        val statuses = mutableListOf<String>()

        runPhototools2dSnapshot(
            format = SnapshotFormat.PNG,
            resolution = SnapshotResolution.HI_RES_2K,
            saveSnapshot = { fmt, res ->
                forwarded += fmt to res
                "Linkpoint_20261211_120000.png"
            },
            onCapturingChanged = { capturingStates += it },
            onHaptic = { haptics += it },
            onStatus = { statuses += it },
            statusCapturing = "Capturing 2D snapshot…",
            statusSaved = { "Saved $it to Pictures/Linkpoint" },
            statusFailed = "Snapshot failed",
        )

        assertEquals(listOf(SnapshotFormat.PNG to SnapshotResolution.HI_RES_2K), forwarded)
        assertEquals(listOf(true, false), capturingStates)
        assertEquals(listOf(HapticEffect.CONFIRM), haptics)
        assertEquals(
            listOf("Capturing 2D snapshot…", "Saved Linkpoint_20261211_120000.png to Pictures/Linkpoint"),
            statuses,
        )
    }

    @Test
    fun save2dSnapshotHandlesFailureAndClearsCapturingState() = runBlocking {
        val capturingStates = mutableListOf<Boolean>()
        val haptics = mutableListOf<HapticEffect>()
        val statuses = mutableListOf<String>()

        runPhototools2dSnapshot(
            format = SnapshotFormat.JPEG,
            resolution = SnapshotResolution.HD_1080P,
            saveSnapshot = { _, _ -> null },
            onCapturingChanged = { capturingStates += it },
            onHaptic = { haptics += it },
            onStatus = { statuses += it },
            statusCapturing = "Capturing 2D snapshot…",
            statusSaved = { "Saved $it to Pictures/Linkpoint" },
            statusFailed = "Snapshot failed",
        )

        assertEquals(listOf(true, false), capturingStates)
        assertEquals(listOf(HapticEffect.REJECT), haptics)
        assertEquals(listOf("Capturing 2D snapshot…", "Snapshot failed"), statuses)
    }

    @Test
    fun save2dSnapshotRethrowsCancellationAndClearsCapturingState() = runBlocking {
        val capturingStates = mutableListOf<Boolean>()

        try {
            runPhototools2dSnapshot(
                format = SnapshotFormat.PNG,
                resolution = SnapshotResolution.SQUARE_1080,
                saveSnapshot = { _, _ -> throw CancellationException("cancelled") },
                onCapturingChanged = { capturingStates += it },
                onHaptic = {},
                onStatus = {},
                statusCapturing = "Capturing…",
                statusSaved = { it },
                statusFailed = "Failed",
            )
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }

        assertEquals(listOf(true, false), capturingStates)
    }

    @Test
    fun uploadSnapshotToSlCapturesAndUploadsSelectedFormatAndResolution() = runBlocking {
        val expectedBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A)
        val expectedId = UUID.fromString("12345678-1234-1234-1234-123456789abc")
        val captureCalls = mutableListOf<Pair<SnapshotFormat, SnapshotResolution>>()
        var uploadedName: String? = null
        var uploadedBytes: ByteArray? = null
        val capturingStates = mutableListOf<Boolean>()
        val haptics = mutableListOf<HapticEffect>()
        val statuses = mutableListOf<String>()

        runPhototoolsUploadSnapshot(
            format = SnapshotFormat.PNG,
            resolution = SnapshotResolution.HI_RES_2K,
            captureBytes = { fmt, res ->
                captureCalls += fmt to res
                expectedBytes
            },
            uploadTexture = { name, bytes ->
                uploadedName = name
                uploadedBytes = bytes
                expectedId
            },
            assetNameFactory = { "Linkpoint Snapshot 20261211_120000" },
            onCapturingChanged = { capturingStates += it },
            onHaptic = { haptics += it },
            onStatus = { statuses += it },
            statusUploading = "Uploading snapshot to SL Inventory…",
            statusCaptureFailed = "Snapshot failed",
            statusUploaded = { id -> "Uploaded snapshot to SL Inventory (${id.toString().take(8)})" },
            statusUploadFailed = { reason -> "Upload failed: $reason" },
            unknownError = "Unknown error",
        )

        assertEquals(listOf(SnapshotFormat.PNG to SnapshotResolution.HI_RES_2K), captureCalls)
        assertEquals("Linkpoint Snapshot 20261211_120000", uploadedName)
        assertArrayEquals(expectedBytes, uploadedBytes)
        assertEquals(listOf(true, false), capturingStates)
        assertEquals(listOf(HapticEffect.CONFIRM), haptics)
        assertEquals(
            listOf(
                "Uploading snapshot to SL Inventory…",
                "Uploaded snapshot to SL Inventory (12345678)",
            ),
            statuses,
        )
    }

    @Test
    fun uploadSnapshotToSlReportsNewFileAgentInventoryRejectionErrors() = runBlocking {
        val capturingStates = mutableListOf<Boolean>()
        val haptics = mutableListOf<HapticEffect>()
        val statuses = mutableListOf<String>()

        runPhototoolsUploadSnapshot(
            format = SnapshotFormat.JPEG,
            resolution = SnapshotResolution.NATIVE,
            captureBytes = { _, _ -> byteArrayOf(1, 2, 3) },
            uploadTexture = { _, _ ->
                throw IOException("Insufficient funds for L$10 upload fee")
            },
            assetNameFactory = { "Linkpoint Snapshot" },
            onCapturingChanged = { capturingStates += it },
            onHaptic = { haptics += it },
            onStatus = { statuses += it },
            statusUploading = "Uploading snapshot to SL Inventory…",
            statusCaptureFailed = "Snapshot failed",
            statusUploaded = { "Uploaded $it" },
            statusUploadFailed = { reason -> "Upload failed: $reason" },
            unknownError = "Unknown error",
        )

        assertEquals(listOf(true, false), capturingStates)
        assertEquals(listOf(HapticEffect.REJECT), haptics)
        assertEquals(
            listOf(
                "Uploading snapshot to SL Inventory…",
                "Upload failed: Insufficient funds for L$10 upload fee",
            ),
            statuses,
        )
    }

    @Test
    fun uploadSnapshotToSlSkipsUploadWhenCaptureReturnsNull() = runBlocking {
        var uploadCalled = false
        val capturingStates = mutableListOf<Boolean>()
        val haptics = mutableListOf<HapticEffect>()
        val statuses = mutableListOf<String>()

        runPhototoolsUploadSnapshot(
            format = SnapshotFormat.JPEG,
            resolution = SnapshotResolution.NATIVE,
            captureBytes = { _, _ -> null },
            uploadTexture = { _, _ ->
                uploadCalled = true
                UUID.randomUUID()
            },
            assetNameFactory = { "Linkpoint Snapshot" },
            onCapturingChanged = { capturingStates += it },
            onHaptic = { haptics += it },
            onStatus = { statuses += it },
            statusUploading = "Uploading snapshot to SL Inventory…",
            statusCaptureFailed = "Snapshot failed",
            statusUploaded = { "Uploaded $it" },
            statusUploadFailed = { reason -> "Upload failed: $reason" },
            unknownError = "Unknown error",
        )

        assertFalse("uploadTexture must not be called when captureBytes returns null", uploadCalled)
        assertEquals(listOf(true, false), capturingStates)
        assertEquals(listOf(HapticEffect.REJECT), haptics)
        assertEquals(listOf("Uploading snapshot to SL Inventory…", "Snapshot failed"), statuses)
    }

    @Test
    fun uploadSnapshotToSlRethrowsCancellationException() = runBlocking {
        val capturingStates = mutableListOf<Boolean>()

        try {
            runPhototoolsUploadSnapshot(
                format = SnapshotFormat.JPEG,
                resolution = SnapshotResolution.NATIVE,
                captureBytes = { _, _ -> byteArrayOf(1, 2, 3) },
                uploadTexture = { _, _ -> throw CancellationException("upload cancelled") },
                assetNameFactory = { "Linkpoint Snapshot" },
                onCapturingChanged = { capturingStates += it },
                onHaptic = {},
                onStatus = {},
                statusUploading = "Uploading…",
                statusCaptureFailed = "Failed",
                statusUploaded = { "$it" },
                statusUploadFailed = { it },
                unknownError = "Unknown",
            )
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }

        assertEquals(listOf(true, false), capturingStates)
    }

    @Test
    fun eepEditorGuardRespectsRlvaEnvironmentLock() {
        assertTrue(canOpenEepEditor(rlvaEnabled = false, canSetEnvironment = false))
        assertTrue(canOpenEepEditor(rlvaEnabled = false, canSetEnvironment = true))
        assertTrue(canOpenEepEditor(rlvaEnabled = true, canSetEnvironment = true))
        assertFalse(canOpenEepEditor(rlvaEnabled = true, canSetEnvironment = false))
    }

    @Test
    fun worldScreenWiresAllPhototoolsCallbacksEepDialogAndFullResSnapshots() {
        val worldSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val drawerSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/PhototoolsDrawer.kt")

        // All six previously-omitted PhototoolsDrawer arguments are wired
        assertTrue(worldSrc.contains("selectedFormat = selectedSnapshotFormat"))
        assertTrue(worldSrc.contains("selectedResolution = selectedSnapshotResolution"))
        assertTrue(worldSrc.contains("onSelectFormat = { selectedSnapshotFormat = it }"))
        assertTrue(worldSrc.contains("onSelectResolution = { selectedSnapshotResolution = it }"))
        assertTrue(worldSrc.contains("onUploadSnapshotToSl = { triggerUploadSnapshotToSl() }"))
        assertTrue(worldSrc.contains("onOpenEepEditor = {"))

        // EepEditorDialog is rendered via ActiveWorldTool.EEP_EDITOR, counted in anyOverlayOpen, and reset on zen/disconnect/logout
        assertTrue(worldSrc.contains("ActiveWorldTool.EEP_EDITOR -> EepEditorDialog("))
        assertTrue(worldSrc.contains("activeTool = ActiveWorldTool.EEP_EDITOR"))
        assertTrue(worldSrc.contains("activeTool != ActiveWorldTool.NONE ||"))
        assertTrue(worldSrc.contains("ConnectionState.DISCONNECTED || connectionState == ConnectionState.LOGGING_OUT"))

        // 2D snapshot routes through save2dSnapshot instead of captureBugReportSnapshot
        val trigger2dStart = worldSrc.indexOf("fun trigger2dSnapshot()")
        val triggerUploadStart = worldSrc.indexOf("fun triggerUploadSnapshotToSl()")
        assertTrue("trigger2dSnapshot must exist", trigger2dStart >= 0)
        assertTrue("triggerUploadSnapshotToSl must exist", triggerUploadStart > trigger2dStart)
        val trigger2dBody = worldSrc.substring(trigger2dStart, triggerUploadStart)
        assertTrue("trigger2dSnapshot must use SnapshotCapture.save2dSnapshot", trigger2dBody.contains("SnapshotCapture.save2dSnapshot"))
        assertFalse("trigger2dSnapshot must not use captureBugReportSnapshot", trigger2dBody.contains("captureBugReportSnapshot"))

        // Bug-report snapshot callers stay intact
        val bugReportCalls = Regex("""SnapshotCapture\.captureBugReportSnapshot\(""").findAll(worldSrc).count()
        assertEquals("Existing 3 bug-report snapshot callers must remain unchanged", 3, bugReportCalls)

        // PhototoolsDrawer keeps format/resolution chips, upload/EEP tags, and no CircularProgressIndicator
        assertTrue(drawerSrc.contains("phototools_fmt_"))
        assertTrue(drawerSrc.contains("phototools_res_"))
        assertTrue(drawerSrc.contains("phototools_upload_sl"))
        assertTrue(drawerSrc.contains("phototools_open_eep_studio"))
        assertFalse(drawerSrc.contains("CircularProgressIndicator"))
    }
}
