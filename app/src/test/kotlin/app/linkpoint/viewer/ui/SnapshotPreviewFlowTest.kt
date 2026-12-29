package app.linkpoint.viewer.ui

import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.model.AssetUploadResult
import app.linkpoint.viewer.world.SnapshotCapture
import app.linkpoint.viewer.world.SnapshotJ2kPayload
import app.linkpoint.viewer.world.SnapshotResolution
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class SnapshotPreviewFlowTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File(relativePath),
            File("app/$relativePath"),
        )
        return candidates.first { it.isFile }.readText()
    }

    @Test
    fun centerCropPreservesAspectRatioWithoutStretchingAcrossPresets() {
        // Landscape 16:9 viewport cropped to 1:1 Square -> centered 1080x1080 slice
        val squareFromLandscape = SnapshotCapture.computeCenterCropRect(
            srcWidth = 1920,
            srcHeight = 1080,
            targetWidth = SnapshotResolution.SQUARE_1080.width,
            targetHeight = SnapshotResolution.SQUARE_1080.height,
        )
        assertEquals(420, squareFromLandscape.left)
        assertEquals(0, squareFromLandscape.top)
        assertEquals(1080, squareFromLandscape.width)
        assertEquals(1080, squareFromLandscape.height)

        // Portrait 9:20 phone viewport cropped to 16:9 1080p -> centered 1080x608 slice
        val hdFromPortrait = SnapshotCapture.computeCenterCropRect(
            srcWidth = 1080,
            srcHeight = 2400,
            targetWidth = SnapshotResolution.HD_1080P.width,
            targetHeight = SnapshotResolution.HD_1080P.height,
        )
        assertEquals(0, hdFromPortrait.left)
        assertEquals(1080, hdFromPortrait.width)
        assertEquals(608, hdFromPortrait.height)
        assertEquals((2400 - 608) / 2, hdFromPortrait.top)
        val croppedRatio = hdFromPortrait.width.toDouble() / hdFromPortrait.height.toDouble()
        assertEquals(16.0 / 9.0, croppedRatio, 0.01)

        // Ultra-wide 2400x1080 cropped to Hi-Res 2K (1:1) -> centered 1080x1080
        val hiResFromWide = SnapshotCapture.computeCenterCropRect(
            srcWidth = 2400,
            srcHeight = 1080,
            targetWidth = SnapshotResolution.HI_RES_2K.width,
            targetHeight = SnapshotResolution.HI_RES_2K.height,
        )
        assertEquals(660, hiResFromWide.left)
        assertEquals(0, hiResFromWide.top)
        assertEquals(1080, hiResFromWide.width)
        assertEquals(1080, hiResFromWide.height)
    }

    @Test
    fun fitPlacementPreservesAspectRatioWithCenteredLetterboxing() {
        // Portrait 1080x2400 fitted inside 1920x1080 -> pillarboxed 486x1080
        val fit = SnapshotCapture.computeFitPlacement(
            srcWidth = 1080,
            srcHeight = 2400,
            targetWidth = 1920,
            targetHeight = 1080,
        )
        assertEquals(486, fit.width)
        assertEquals(1080, fit.height)
        assertEquals((1920 - 486) / 2, fit.left)
        assertEquals(0, fit.top)
        assertEquals(1080.0 / 2400.0, fit.width.toDouble() / fit.height.toDouble(), 0.005)
    }

    @Test
    fun j2kUploadDimensionsClampToPowerOfTwoWithin1024() {
        assertEquals(1024 to 512, SnapshotCapture.computeJ2kUploadDimensions(1920, 1080, SnapshotResolution.HD_1080P))
        assertEquals(1024 to 1024, SnapshotCapture.computeJ2kUploadDimensions(1920, 1080, SnapshotResolution.SQUARE_1080))
        assertEquals(1024 to 1024, SnapshotCapture.computeJ2kUploadDimensions(1920, 1080, SnapshotResolution.PORTRAIT_4_5))
        assertEquals(512 to 1024, SnapshotCapture.computeJ2kUploadDimensions(1920, 1080, SnapshotResolution.VERTICAL_9_16))
        assertEquals(1024 to 1024, SnapshotCapture.computeJ2kUploadDimensions(1920, 1080, SnapshotResolution.HI_RES_2K))
        assertEquals(512 to 1024, SnapshotCapture.computeJ2kUploadDimensions(1080, 2400, SnapshotResolution.NATIVE))
    }

    @Test
    fun encodeArgbPixelsToJ2cProducesValidJpeg2000CodestreamHeaderNotJpegOrPng() {
        // Non-power-of-two rectangular test frame (30x20)
        val width = 30
        val height = 20
        val pixels = IntArray(width * height) { idx ->
            val x = idx % width
            val y = idx / width
            val r = (x * 8) and 0xFF
            val g = (y * 12) and 0xFF
            val b = ((x + y) * 5) and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        val payload = SnapshotCapture.encodeArgbPixelsToJ2c(pixels, width, height)
        val bytes = payload.bytes

        assertTrue("Encoded J2K payload must be non-empty", bytes.size >= 4)
        // JPEG2000 SOC marker: 0xFF 0x4F, followed by SIZ marker: 0xFF 0x51
        assertEquals("Byte 0 must be 0xFF (SOC)", 0xFF.toByte(), bytes[0])
        assertEquals("Byte 1 must be 0x4F (SOC)", 0x4F.toByte(), bytes[1])
        assertEquals("Byte 2 must be 0xFF (SIZ)", 0xFF.toByte(), bytes[2])
        assertEquals("Byte 3 must be 0x51 (SIZ)", 0x51.toByte(), bytes[3])

        // Must NOT be JPEG (FF D8) or PNG (89 50 4E 47)
        assertFalse(
            "Payload must not be JPEG",
            bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte(),
        )
        assertFalse(
            "Payload must not be PNG",
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte(),
        )

        // Power-of-two dimensions <= 1024
        assertTrue("Width must be power of two: ${payload.width}", (payload.width and (payload.width - 1)) == 0)
        assertTrue("Height must be power of two: ${payload.height}", (payload.height and (payload.height - 1)) == 0)
        assertTrue(payload.width in 4..1024)
        assertTrue(payload.height in 4..1024)
        assertTrue(payload.wasResizedForPot)
    }

    @Test
    fun twoStepSnapshotFlowDoesNotChargeUntilExplicitConfirmAndSendsJ2cPayload() = runBlocking {
        val photoAlbumId = UUID.randomUUID()
        val mintedAssetId = UUID.randomUUID()
        val mintedItemId = UUID.randomUUID()
        val confirmCalls = AtomicInteger(0)
        var confirmedPayload: ByteArray? = null

        val pixels = IntArray(16 * 16) { 0xFF336699.toInt() }
        val encoded = SnapshotCapture.encodeArgbPixelsToJ2c(pixels, 16, 16)

        val quote = AssetUploadQuote(
            assetType = "texture",
            inventoryType = "snapshot",
            assetTypeCode = 0,
            invTypeCode = 15,
            folderId = photoAlbumId,
            name = "Sunset Harbor",
            description = "Golden hour",
            nextOwnerMask = 581632,
            uploaderUrl = "https://sim.example/uploader/snap",
            uploadPrice = 10,
            state = "upload",
        )

        // Step 1: Request quote — must NOT call confirmUpload
        val quotedState = requestSnapshotQuoteAndEncode(
            name = "Sunset Harbor",
            description = "Golden hour",
            encodeJ2k = { encoded },
            requestQuote = { name, desc ->
                assertEquals("Sunset Harbor", name)
                assertEquals("Golden hour", desc)
                quote
            },
            unknownError = "Unknown error",
        )

        assertTrue("Expected Quoted state, got $quotedState", quotedState is SnapshotUploadState.Quoted)
        assertEquals("Confirm must NOT be called during quote step", 0, confirmCalls.get())
        val quoted = quotedState as SnapshotUploadState.Quoted
        assertEquals(10, quoted.quote.uploadPrice)
        assertEquals(0xFF.toByte(), quoted.payload.bytes[0])
        assertEquals(0x4F.toByte(), quoted.payload.bytes[1])

        // Step 2: Explicit confirm — transmits J2K bytes once
        val uploadedState = confirmSnapshotUpload(
            quoted = quoted,
            confirmUpload = { q, bytes ->
                confirmCalls.incrementAndGet()
                confirmedPayload = bytes
                AssetUploadResult(
                    assetId = mintedAssetId,
                    inventoryItemId = mintedItemId,
                    folderId = q.folderId,
                    uploadPrice = q.uploadPrice,
                )
            },
            unknownError = "Unknown error",
        )

        assertEquals(1, confirmCalls.get())
        assertArrayEquals(encoded.bytes, confirmedPayload)
        assertTrue(uploadedState is SnapshotUploadState.Uploaded)
        assertEquals(mintedAssetId, (uploadedState as SnapshotUploadState.Uploaded).result.assetId)
    }

    @Test
    fun quoteFailureAndCancellationNeverConfirmUpload() = runBlocking {
        val confirmCalls = AtomicInteger(0)

        val failed = requestSnapshotQuoteAndEncode(
            name = "Test",
            description = "",
            encodeJ2k = { SnapshotJ2kPayload(byteArrayOf(0xFF.toByte(), 0x4F), 16, 16, false) },
            requestQuote = { _, _ -> throw IOException("Insufficient funds") },
            unknownError = "Unknown error",
        )
        assertTrue(failed is SnapshotUploadState.Failed)
        assertEquals("Insufficient funds", (failed as SnapshotUploadState.Failed).message)
        assertEquals(0, confirmCalls.get())

        try {
            requestSnapshotQuoteAndEncode(
                name = "Test",
                description = "",
                encodeJ2k = { throw CancellationException("User dismissed preview sheet") },
                requestQuote = { _, _ -> error("Should not reach quote") },
                unknownError = "Unknown error",
            )
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }
        assertEquals(0, confirmCalls.get())
    }

    @Test
    fun snapshotNameAndDescriptionEnforceSecondLifeLengthLimitsAndTimestampDefault() {
        val defaultName = SnapshotCapture.defaultSnapshotName(Instant.EPOCH)
        assertTrue(
            "Default snapshot name must match Linkpoint Snapshot yyyyMMdd_HHmmss, got: $defaultName",
            Regex("""^Linkpoint Snapshot \d{8}_\d{6}$""").matches(defaultName),
        )
        assertEquals(63, sanitizeSnapshotName("A".repeat(100)).length)
        assertEquals(127, sanitizeSnapshotDescription("B".repeat(200)).length)
    }

    @Test
    fun snapshotPreviewSheetAndWorldScreenFollowRepoGuardrails() {
        val sheetSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/SnapshotPreviewSheet.kt")
        val worldSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val stringsSrc = readAppSource("src/main/res/values/strings.xml")

        // Accessibility & Compose guardrails
        assertTrue("SnapshotPreviewSheet must use worldTextInputFocus", sheetSrc.contains(".worldTextInputFocus(host.worldInput)"))
        assertTrue("SnapshotPreviewSheet must use LinkpointLoadingState", sheetSrc.contains("LinkpointLoadingState("))
        assertFalse("SnapshotPreviewSheet must not use CircularProgressIndicator", sheetSrc.contains("CircularProgressIndicator"))
        assertFalse(
            "SnapshotPreviewSheet must not use raw Material Switch",
            Regex("""(?<![A-Za-z0-9_])Switch\s*\(""").containsMatchIn(sheetSrc),
        )
        assertTrue("SnapshotPreviewSheet must call requestSnapshotUploadQuote", sheetSrc.contains("requestSnapshotUploadQuote("))
        assertTrue("SnapshotPreviewSheet must call confirmAssetUpload", sheetSrc.contains("confirmAssetUpload("))
        assertTrue("SnapshotPreviewSheet must recycle framed bitmaps in DisposableEffect", sheetSrc.contains("current.recycle()"))
        assertFalse("User-facing strings must not expose raw NewFileAgentInventory token", stringsSrc.contains("NewFileAgentInventory"))

        // WorldScreen wiring: triggerUploadSnapshotToSl opens preview sheet instead of immediate uploadTexture
        val triggerUploadStart = worldSrc.indexOf("fun triggerUploadSnapshotToSl()")
        val retakeStart = worldSrc.indexOf("fun retakeSnapshotPreview()")
        assertTrue(triggerUploadStart >= 0 && retakeStart > triggerUploadStart)
        val triggerUploadBody = worldSrc.substring(triggerUploadStart, retakeStart)
        assertFalse(
            "triggerUploadSnapshotToSl must not call host.session.uploadTexture directly",
            triggerUploadBody.contains("uploadTexture"),
        )
        assertTrue(
            "triggerUploadSnapshotToSl must open SnapshotPreviewSheet",
            triggerUploadBody.contains("showSnapshotPreview = true"),
        )
        assertTrue(
            "triggerUploadSnapshotToSl must dismiss activeTool when opening SnapshotPreviewSheet",
            triggerUploadBody.contains("activeTool = ActiveWorldTool.NONE"),
        )
        val modalGate =
            "if (!showSnapshotPreview && activeTool.presentationMode == WorldToolPresentationMode.MODAL_SHEET)"
        assertTrue(
            "WorldScreen must gate tool ModalBottomSheet on !showSnapshotPreview",
            worldSrc.contains(modalGate),
        )
        val dockedGate = worldSrc
            .substringAfter("val dockedToolActive =")
            .substringBefore("if (!zenMode")
        assertTrue(
            "WorldScreen must gate docked tool host on !showSnapshotPreview",
            dockedGate.contains("!showSnapshotPreview"),
        )
        assertTrue(
            "WorldScreen must not restore tool trigger focus while SnapshotPreviewSheet is open",
            worldSrc.contains("else if (prevActiveTool != ActiveWorldTool.NONE && !showSnapshotPreview)"),
        )
        assertTrue("WorldScreen must render SnapshotPreviewSheet", worldSrc.contains("SnapshotPreviewSheet("))
        assertTrue("WorldScreen must include showSnapshotPreview in anyOverlayOpen", worldSrc.contains("showSnapshotPreview ||"))
    }
}
