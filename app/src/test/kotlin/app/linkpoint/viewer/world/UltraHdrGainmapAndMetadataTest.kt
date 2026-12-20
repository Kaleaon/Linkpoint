package app.linkpoint.viewer.world

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ColorSpace
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.PhototoolsCaptureMode
import app.linkpoint.viewer.ui.PhototoolsDrawer
import app.linkpoint.viewer.ui.SnapshotPreviewSheet
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UltraHdrGainmapAndMetadataTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun packRgba16f(width: Int, height: Int, pixelColor: (x: Int, y: Int) -> Triple<Float, Float, Float>): ByteArray {
        val out = ByteArray(width * height * 8)
        var dst = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val (r, g, b) = pixelColor(x, y)
                val rh = UltraHdrGainmapMath.floatToHalf(r)
                val gh = UltraHdrGainmapMath.floatToHalf(g)
                val bh = UltraHdrGainmapMath.floatToHalf(b)
                val ah = UltraHdrGainmapMath.floatToHalf(1.0f)
                out[dst++] = (rh and 0xFF).toByte()
                out[dst++] = ((rh ushr 8) and 0xFF).toByte()
                out[dst++] = (gh and 0xFF).toByte()
                out[dst++] = ((gh ushr 8) and 0xFF).toByte()
                out[dst++] = (bh and 0xFF).toByte()
                out[dst++] = ((bh ushr 8) and 0xFF).toByte()
                out[dst++] = (ah and 0xFF).toByte()
                out[dst++] = ((ah ushr 8) and 0xFF).toByte()
            }
        }
        return out
    }

    @Test
    fun halfFloatConversionRoundTripsKeyHdrValuesAndClampsNonFinite() {
        val values = floatArrayOf(0f, 0.25f, 0.5f, 1.0f, 2.0f, 4.0f, 8.0f, 16.0f, -1.5f)
        for (v in values) {
            val bits = UltraHdrGainmapMath.floatToHalf(v)
            val decoded = UltraHdrGainmapMath.halfToFloat(bits)
            assertEquals("Half-float round-trip mismatch for $v", v, decoded, 1e-3f)
        }
        assertEquals(0f, UltraHdrGainmapMath.halfToFloat(0x7E00), 0f) // NaN -> 0
        assertEquals(65504f, UltraHdrGainmapMath.halfToFloat(0x7C00), 0f) // +Inf -> max finite
        assertEquals(-65504f, UltraHdrGainmapMath.halfToFloat(0xFC00), 0f) // -Inf -> -max finite
    }

    @Test
    fun computeLuminanceGainmapMeasuresExactLog2HeadroomAndOrientation() {
        val w = 4
        val h = 4
        // SDR bitmap: uniform mid-high white (200/255 ~= 0.577 linear)
        val sdrPixels = IntArray(w * h) { Color.rgb(200, 200, 200) }
        val sdrLin = UltraHdrGainmapMath.srgbToLinear(200)

        // HDR buffer (bottom-up): bottom row in buffer (hdrY = 3 -> top image row y = 0) has 4.0x emissive highlight.
        val hdrBytes = packRgba16f(w, h) { _, hdrY ->
            if (hdrY == h - 1) {
                Triple(4.0f, 4.0f, 4.0f)
            } else {
                Triple(sdrLin, sdrLin, sdrLin)
            }
        }
        val hdrFrame = HdrLinearFrame(
            halfFloatRgba = hdrBytes,
            width = w,
            height = h,
            exposureEv = 0f,
            isBottomUp = true,
        )

        val computed = UltraHdrGainmapMath.computeLuminanceGainmap(
            sdrArgbPixels = sdrPixels,
            sdrWidth = w,
            sdrHeight = h,
            sdrIsDisplayP3 = true,
            hdrFrame = hdrFrame,
        )

        val eps = UltraHdrGainmapMath.DEFAULT_EPSILON
        val expectedRatio = (4.0f + eps) / (sdrLin + eps)
        assertTrue("Scene with 4.0 linear highlight must report HDR headroom", computed.hasHdrHeadroom)
        assertEquals(expectedRatio, computed.ratioMax, 0.05f)
        assertEquals(1.0f, computed.ratioMin, 0.02f)
        assertEquals(1.0f, computed.gamma, 1e-4f)
        assertEquals(computed.ratioMax, computed.displayRatioForFullHdr, 1e-4f)

        // Top row (y = 0) received the bright HDR row due to isBottomUp = true.
        val topPixelGain = computed.alphaBytes[0].toInt() and 0xFF
        val bottomPixelGain = computed.alphaBytes[(h - 1) * w].toInt() and 0xFF
        assertTrue("Top highlight pixel should quantize near 255 (was $topPixelGain)", topPixelGain >= 250)
        assertTrue("Non-highlight SDR pixel should quantize near 0 (was $bottomPixelGain)", bottomPixelGain <= 5)

        // Exposure EV +1.0 doubles linear HDR luminance.
        val exposed = UltraHdrGainmapMath.computeLuminanceGainmap(
            sdrArgbPixels = sdrPixels,
            sdrWidth = w,
            sdrHeight = h,
            sdrIsDisplayP3 = true,
            hdrFrame = HdrLinearFrame(hdrBytes, w, h, exposureEv = 1.0f, isBottomUp = true),
        )
        val expectedDoubled = (8.0f + eps) / (sdrLin + eps)
        assertEquals(expectedDoubled, exposed.ratioMax, 0.1f)
    }

    @Test
    fun computeLuminanceGainmapReportsNoHeadroomForPureSdrScene() {
        val w = 2
        val h = 2
        val sdrPixels = IntArray(w * h) { Color.rgb(180, 180, 180) }
        val sdrLin = UltraHdrGainmapMath.srgbToLinear(180)
        val hdrBytes = packRgba16f(w, h) { _, _ -> Triple(sdrLin, sdrLin, sdrLin) }

        val computed = UltraHdrGainmapMath.computeLuminanceGainmap(
            sdrArgbPixels = sdrPixels,
            sdrWidth = w,
            sdrHeight = h,
            sdrIsDisplayP3 = false,
            hdrFrame = HdrLinearFrame(hdrBytes, w, h, isBottomUp = false),
        )
        assertFalse(computed.hasHdrHeadroom)
        assertEquals(1.0f, computed.ratioMax, 1e-3f)
        assertEquals(1.0f, computed.displayRatioForFullHdr, 1e-3f)
    }

    @Test
    fun attachGainmapFramingAndPostcardBadgePreserveDisplayP3AndClampFooterToSdr() = runBlocking {
        val p3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        val w = 160
        val h = 100
        val sdrBitmap = createBitmap(w, h, Bitmap.Config.ARGB_8888, hasAlpha = true, colorSpace = p3)
        sdrBitmap.eraseColor(Color.rgb(210, 210, 210))
        // Uniform 4.0 linear HDR across whole frame so upper sky AND bottom area start bright HDR.
        val hdrBytes = packRgba16f(w, h) { _, _ -> Triple(4.0f, 4.0f, 4.0f) }
        val hdrFrame = HdrLinearFrame(hdrBytes, w, h, isBottomUp = false)

        try {
            assertTrue(SnapshotCapture.attachUltraHdrGainmap(sdrBitmap, hdrFrame))
            assertTrue("SDR bitmap must now carry a Gainmap", sdrBitmap.hasGainmap())
            val origGm = sdrBitmap.gainmap!!
            assertTrue("Gainmap ratioMax must exceed 1.0x SDR white", origGm.ratioMax[0] > 3.0f)
            assertEquals(origGm.ratioMax[0], origGm.displayRatioForFullHdr, 1e-4f)

            // CROP framing to 1:1 square preserves Display P3 and synchronizes Gainmap dimensions.
            val cropped = SnapshotCapture.frameBitmapToDimensions(
                source = sdrBitmap,
                targetWidth = 80,
                targetHeight = 80,
                framingMode = SnapshotFramingMode.CROP,
            )
            try {
                assertEquals(p3, cropped.colorSpace)
                assertTrue("Cropped bitmap must retain Gainmap", cropped.hasGainmap())
                assertEquals(80, cropped.gainmap!!.gainmapContents.width)
                assertEquals(80, cropped.gainmap!!.gainmapContents.height)
                assertEquals(origGm.ratioMax[0], cropped.gainmap!!.ratioMax[0], 1e-4f)
            } finally {
                if (cropped !== sdrBitmap && !cropped.isRecycled) cropped.recycle()
            }

            // FIT framing to 1:1 square preserves Display P3 and synchronizes Gainmap with letterbox neutral bars.
            val fitted = SnapshotCapture.frameBitmapToDimensions(
                source = sdrBitmap,
                targetWidth = 80,
                targetHeight = 80,
                framingMode = SnapshotFramingMode.FIT,
            )
            try {
                assertEquals(p3, fitted.colorSpace)
                assertTrue("Fitted bitmap must retain Gainmap", fitted.hasGainmap())
                val fitGm = fitted.gainmap!!.gainmapContents
                assertEquals(80, fitGm.width)
                assertEquals(80, fitGm.height)
            } finally {
                if (fitted !== sdrBitmap && !fitted.isRecycled) fitted.recycle()
            }

            // Postcard badge preserves Display P3 and neutralizes footer gainmap to 1.0x SDR while keeping top HDR.
            val badged = SnapshotCapture.applyPostcardBadge(
                source = sdrBitmap,
                metadata = SnapshotMetadata(
                    regionName = "Neon Club",
                    parcelName = "Sky Lounge",
                    x = 128,
                    y = 128,
                    z = 30,
                ),
            )
            try {
                assertEquals(p3, badged.colorSpace)
                assertTrue("Badged bitmap must retain Gainmap", badged.hasGainmap())
                val badgedGm = badged.gainmap!!
                val gmBmp = badgedGm.gainmapContents
                val buf = ByteBuffer.allocate(gmBmp.width * gmBmp.height)
                gmBmp.copyPixelsToBuffer(buf)
                val bytes = buf.array()
                val neutral = UltraHdrGainmapMath.neutralGainByte(
                    badgedGm.ratioMin[0],
                    badgedGm.ratioMax[0],
                    badgedGm.gamma[0],
                )
                val topGain = bytes[5 * gmBmp.width + (gmBmp.width / 2)].toInt() and 0xFF
                val footerGain = bytes[(gmBmp.height - 2) * gmBmp.width + (gmBmp.width / 2)].toInt() and 0xFF
                assertTrue("Upper scene must preserve HDR gain ($topGain)", topGain >= 240)
                assertEquals("Postcard footer must be clamped to neutral 1.0x SDR gain", neutral, footerGain)
            } finally {
                if (badged !== sdrBitmap && !badged.isRecycled) badged.recycle()
            }

            // Render Ultra HDR bytes and confirm metadata + decodability.
            val ultraHdrBytes = SnapshotCapture.renderSnapshotBytes(
                bitmap = sdrBitmap,
                format = SnapshotFormat.ULTRA_HDR,
                resolution = SnapshotResolution.NATIVE,
                metadata = SnapshotMetadata(regionName = "Ahern", x = 128, y = 128, z = 25),
            )
            assertNotNull(ultraHdrBytes)
            val decoded = BitmapFactory.decodeByteArray(ultraHdrBytes!!, 0, ultraHdrBytes.size)
            assertNotNull("Encoded Ultra HDR JPEG must decode cleanly", decoded)
            decoded.recycle()
        } finally {
            if (!sdrBitmap.isRecycled) sdrBitmap.recycle()
        }
    }

    @Test
    fun injectJpegMetadataMergesGContainerXmpAndRecalculatesMpfOffsetsInBothEndiansAndOrders() {
        for (littleEndian in listOf(false, true)) {
            for (xmpBeforeMpf in listOf(true, false)) {
                val secondaryJpeg = byteArrayOf(
                    0xFF.toByte(), 0xD8.toByte(),
                    0xFF.toByte(), 0xE0.toByte(), 0x00, 0x04, 0x01, 0x02,
                    0xFF.toByte(), 0xD9.toByte(),
                )
                val syntheticUltraHdr = buildSyntheticUltraHdrJpeg(
                    secondaryImage = secondaryJpeg,
                    littleEndianMpf = littleEndian,
                    xmpBeforeMpf = xmpBeforeMpf,
                )

                val metadata = SnapshotMetadata(
                    regionName = "Sunset Bay",
                    parcelName = "Boardwalk",
                    x = 120,
                    y = 90,
                    z = 26,
                    photographerName = "Nova Resident",
                    includeLocation = true,
                    includePhotographer = true,
                )
                val tagged = SnapshotCapture.injectJpegMetadata(
                    jpegBytes = syntheticUltraHdr,
                    metadata = metadata,
                    gpanoWidth = 2048,
                    gpanoHeight = 1024,
                )

                // 1. Existing GContainer & hdrgm XMP must be preserved alongside merged Linkpoint & GPano tags.
                val text = String(tagged, Charsets.UTF_8)
                assertTrue("GContainer Directory must be preserved", text.contains("Container:Directory"))
                assertTrue("GainMap semantic item must be preserved", text.contains("""Item:Semantic="GainMap""""))
                assertTrue("hdrgm Version must be preserved", text.contains("""hdrgm:Version="1.0""""))
                assertTrue("SLURL must be merged into XMP", text.contains("<sl:Slurl>https://maps.secondlife.com/secondlife/Sunset%20Bay/120/90/26</sl:Slurl>"))
                assertTrue("GPano width must be merged into XMP", text.contains("<GPano:FullPanoWidthPixels>2048</GPano:FullPanoWidthPixels>"))

                // Only a single XMP APP1 packet should exist (merged in place).
                val xmpHeaderCount = Regex("""http://ns\.adobe\.com/xap/1\.0/\u0000""").findAll(text).count()
                assertEquals("XMP must be merged into a single APP1 packet", 1, xmpHeaderCount)

                // 2. Verify MPF primary image size and secondary image offset point to exact secondary SOI (FF D8).
                val mpfMarkerPos = findMpfSegmentStart(tagged)
                assertTrue("MPF APP2 segment must remain present", mpfMarkerPos >= 2)
                val mpHeaderOffset = mpfMarkerPos + 8
                val (primarySize, secondaryOffset) = readMpfPrimarySizeAndSecondaryOffset(tagged, mpHeaderOffset, littleEndian)

                val expectedPrimarySize = tagged.size - secondaryJpeg.size
                assertEquals(
                    "MPF primary imageSize must match updated primary JPEG byte length (le=$littleEndian, xmpBeforeMpf=$xmpBeforeMpf)",
                    expectedPrimarySize.toLong(),
                    primarySize,
                )
                val resolvedSecondaryStart = (mpHeaderOffset + secondaryOffset).toInt()
                assertEquals(
                    "MPF secondary offset must point to exact secondary image start (le=$littleEndian, xmpBeforeMpf=$xmpBeforeMpf)",
                    expectedPrimarySize,
                    resolvedSecondaryStart,
                )
                assertEquals(0xFF.toByte(), tagged[resolvedSecondaryStart])
                assertEquals(0xD8.toByte(), tagged[resolvedSecondaryStart + 1])
                assertEquals(0xFF.toByte(), tagged[tagged.size - 2])
                assertEquals(0xD9.toByte(), tagged[tagged.size - 1])
            }
        }
    }

    @Test
    fun ultraHdrPolicyFallsBackCleanlyOnConstrainedBatterySaverAndPreApi34() {
        // Eligible: API 34+ on STANDARD/HIGH_END without Battery Saver
        assertTrue(SnapshotCapture.isUltraHdrSupported(DeviceTier.STANDARD, batterySaverEnabled = false, sdkInt = 34))
        assertTrue(SnapshotCapture.isUltraHdrSupported(DeviceTier.HIGH_END, batterySaverEnabled = false, sdkInt = 35))
        assertTrue(SnapshotCapture.allowedFormats(DeviceTier.STANDARD, false, 34).contains(SnapshotFormat.ULTRA_HDR))
        assertEquals(
            SnapshotFormat.ULTRA_HDR,
            SnapshotCapture.clampFormatForDevice(SnapshotFormat.ULTRA_HDR, DeviceTier.STANDARD, false, 34),
        )

        // Ineligible: pre-Android 14 (API 29..33)
        for (api in 29..33) {
            assertFalse(SnapshotCapture.isUltraHdrSupported(DeviceTier.HIGH_END, batterySaverEnabled = false, sdkInt = api))
            assertFalse(SnapshotCapture.allowedFormats(DeviceTier.HIGH_END, false, api).contains(SnapshotFormat.ULTRA_HDR))
            assertEquals(
                SnapshotFormat.JPEG,
                SnapshotCapture.clampFormatForDevice(SnapshotFormat.ULTRA_HDR, DeviceTier.HIGH_END, false, api),
            )
        }

        // Ineligible: CONSTRAINED tier or Battery Saver
        assertFalse(SnapshotCapture.isUltraHdrSupported(DeviceTier.CONSTRAINED, batterySaverEnabled = false, sdkInt = 35))
        assertFalse(SnapshotCapture.isUltraHdrSupported(DeviceTier.HIGH_END, batterySaverEnabled = true, sdkInt = 35))
        assertEquals(
            SnapshotFormat.JPEG,
            SnapshotCapture.clampFormatForDevice(SnapshotFormat.ULTRA_HDR, DeviceTier.CONSTRAINED, false, 35),
        )
        assertEquals(
            SnapshotFormat.JPEG,
            SnapshotCapture.clampFormatForDevice(SnapshotFormat.ULTRA_HDR, DeviceTier.STANDARD, true, 35),
        )
    }

    @Test
    fun phototoolsAndPreviewSheetExposeUltraHdrOnStandardAndHideOnConstrainedTier() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val previousTier = host._deviceTier.value
        val bitmap = createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        host._deviceTier.value = DeviceTier.STANDARD
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    PhototoolsDrawer(
                        host = host,
                        cameraRig = null,
                        captureMode = PhototoolsCaptureMode.PHOTO,
                        selectedFormat = SnapshotFormat.ULTRA_HDR,
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("phototools_fmt_jpeg").assertIsDisplayed()
            composeRule.onNodeWithTag("phototools_fmt_ultra_hdr").assertIsDisplayed()
            composeRule.onNodeWithTag("phototools_fmt_png").assertIsDisplayed()

            host._deviceTier.value = DeviceTier.CONSTRAINED
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("phototools_fmt_ultra_hdr").assertDoesNotExist()
        } finally {
            host._deviceTier.value = previousTier
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    @Test
    fun snapshotPreviewSheetExposesUltraHdrOnStandardAndHidesOnConstrainedTier() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val previousTier = host._deviceTier.value
        val bitmap = createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        host._deviceTier.value = DeviceTier.STANDARD
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    SnapshotPreviewSheet(
                        host = host,
                        rawBitmap = bitmap,
                        selectedFormat = SnapshotFormat.ULTRA_HDR,
                        selectedResolution = SnapshotResolution.NATIVE,
                        hideHudBeforeCapture = false,
                        retaking = false,
                        onSelectFormat = {},
                        onSelectResolution = {},
                        onHideHudBeforeCaptureChange = {},
                        onRetake = {},
                        onDismiss = {},
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("snapshot_preview_fmt_jpeg").assertIsDisplayed()
            composeRule.onNodeWithTag("snapshot_preview_fmt_ultra_hdr").assertIsDisplayed()
            composeRule.onNodeWithTag("snapshot_preview_fmt_png").assertIsDisplayed()

            host._deviceTier.value = DeviceTier.CONSTRAINED
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("snapshot_preview_fmt_ultra_hdr").assertDoesNotExist()
        } finally {
            host._deviceTier.value = previousTier
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private fun buildSyntheticUltraHdrJpeg(
        secondaryImage: ByteArray,
        littleEndianMpf: Boolean,
        xmpBeforeMpf: Boolean,
    ): ByteArray {
        val app0 = byteArrayOf(
            0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
            'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0,
            1, 1, 0, 0, 1, 0, 1, 0, 0,
        )
        val gcontainerXml = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description rdf:about="" xmlns:hdrgm="http://ns.google.com/photos/1.0/hdrgm/" xmlns:Container="http://ns.google.com/photos/1.0/container/" xmlns:Item="http://ns.google.com/photos/1.0/container/item/" hdrgm:Version="1.0">
                  <Container:Directory>
                    <rdf:Seq>
                      <rdf:li rdf:parseType="Resource"><Container:Item Item:Semantic="Primary" Item:Mime="image/jpeg"/></rdf:li>
                      <rdf:li rdf:parseType="Resource"><Container:Item Item:Semantic="GainMap" Item:Mime="image/jpeg" Item:Length="${secondaryImage.size}"/></rdf:li>
                    </rdf:Seq>
                  </Container:Directory>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()
        val xmpHeader = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.US_ASCII)
        val xmpPayload = gcontainerXml.toByteArray(Charsets.UTF_8)
        val xmpLen = 2 + xmpHeader.size + xmpPayload.size
        val xmpSeg = ByteArray(2 + xmpLen).apply {
            this[0] = 0xFF.toByte()
            this[1] = 0xE1.toByte()
            this[2] = ((xmpLen ushr 8) and 0xFF).toByte()
            this[3] = (xmpLen and 0xFF).toByte()
            xmpHeader.copyInto(this, 4)
            xmpPayload.copyInto(this, 4 + xmpHeader.size)
        }

        // Minimal SOS + compressed scan + EOI primary body
        val primaryScanTail = byteArrayOf(
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00,
            0x12, 0x34, 0x56, 0x78,
            0xFF.toByte(), 0xD9.toByte(),
        )

        // Build placeholder MPF segment (68 bytes total: 2 marker + 2 len + 4 "MPF\0" + 8 TIFF hdr + 2 count + 12 entry + 4 nextIFD + 32 MPEntry)
        val mpfSegSize = 2 + 2 + 4 + 8 + 2 + 12 + 4 + 32
        val primarySize = 2 + app0.size + xmpSeg.size + mpfSegSize + primaryScanTail.size
        val mpfStartOffset = if (xmpBeforeMpf) 2 + app0.size + xmpSeg.size else 2 + app0.size
        val mpHeaderOffset = mpfStartOffset + 8
        val secondaryRelativeOffset = primarySize - mpHeaderOffset

        val mpfSeg = buildMpfApp2Segment(
            primarySize = primarySize,
            secondarySize = secondaryImage.size,
            secondaryOffset = secondaryRelativeOffset,
            littleEndian = littleEndianMpf,
        )

        val out = ByteArrayOutputStream()
        out.write(0xFF)
        out.write(0xD8)
        out.write(app0)
        if (xmpBeforeMpf) {
            out.write(xmpSeg)
            out.write(mpfSeg)
        } else {
            out.write(mpfSeg)
            out.write(xmpSeg)
        }
        out.write(primaryScanTail)
        out.write(secondaryImage)
        return out.toByteArray()
    }

    private fun buildMpfApp2Segment(
        primarySize: Int,
        secondarySize: Int,
        secondaryOffset: Int,
        littleEndian: Boolean,
    ): ByteArray {
        val body = ByteArrayOutputStream()
        fun writeU16(v: Int) {
            if (littleEndian) {
                body.write(v and 0xFF)
                body.write((v ushr 8) and 0xFF)
            } else {
                body.write((v ushr 8) and 0xFF)
                body.write(v and 0xFF)
            }
        }
        fun writeU32(v: Int) {
            if (littleEndian) {
                body.write(v and 0xFF)
                body.write((v ushr 8) and 0xFF)
                body.write((v ushr 16) and 0xFF)
                body.write((v ushr 24) and 0xFF)
            } else {
                body.write((v ushr 24) and 0xFF)
                body.write((v ushr 16) and 0xFF)
                body.write((v ushr 8) and 0xFF)
                body.write(v and 0xFF)
            }
        }
        // MPF identifier
        body.write('M'.code)
        body.write('P'.code)
        body.write('F'.code)
        body.write(0)
        // TIFF header (8 bytes)
        val endianByte = if (littleEndian) 'I'.code else 'M'.code
        body.write(endianByte)
        body.write(endianByte)
        writeU16(42)
        writeU32(8) // IFD0 offset = 8
        // IFD0: 1 entry (0xB002 MPEntry, count = 32 bytes, offset = 8 + 2 + 12 + 4 = 26)
        writeU16(1)
        writeU16(0xB002)
        writeU16(7) // UNDEFINED
        writeU32(32)
        writeU32(26)
        writeU32(0) // next IFD = 0
        // Entry 0 (Primary)
        writeU32(0x030000)
        writeU32(primarySize)
        writeU32(0)
        writeU32(0)
        // Entry 1 (Secondary Gainmap)
        writeU32(0x000000)
        writeU32(secondarySize)
        writeU32(secondaryOffset)
        writeU32(0)

        val payload = body.toByteArray()
        val segLen = 2 + payload.size
        return ByteArray(2 + segLen).apply {
            this[0] = 0xFF.toByte()
            this[1] = 0xE2.toByte()
            this[2] = ((segLen ushr 8) and 0xFF).toByte()
            this[3] = (segLen and 0xFF).toByte()
            payload.copyInto(this, 4)
        }
    }

    private fun findMpfSegmentStart(jpeg: ByteArray): Int {
        var pos = 2
        while (pos + 4 < jpeg.size && jpeg[pos] == 0xFF.toByte()) {
            val marker = jpeg[pos + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break
            val segLen = ((jpeg[pos + 2].toInt() and 0xFF) shl 8) or (jpeg[pos + 3].toInt() and 0xFF)
            if (marker == 0xE2 && pos + 8 <= jpeg.size &&
                jpeg[pos + 4] == 'M'.code.toByte() &&
                jpeg[pos + 5] == 'P'.code.toByte() &&
                jpeg[pos + 6] == 'F'.code.toByte() &&
                jpeg[pos + 7] == 0.toByte()
            ) {
                return pos
            }
            pos += 2 + segLen
        }
        return -1
    }

    private fun readMpfPrimarySizeAndSecondaryOffset(
        jpeg: ByteArray,
        mpHeaderOffset: Int,
        littleEndian: Boolean,
    ): Pair<Long, Long> {
        fun readU32(p: Int): Long = if (littleEndian) {
            (jpeg[p].toLong() and 0xFF) or
                ((jpeg[p + 1].toLong() and 0xFF) shl 8) or
                ((jpeg[p + 2].toLong() and 0xFF) shl 16) or
                ((jpeg[p + 3].toLong() and 0xFF) shl 24)
        } else {
            ((jpeg[p].toLong() and 0xFF) shl 24) or
                ((jpeg[p + 1].toLong() and 0xFF) shl 16) or
                ((jpeg[p + 2].toLong() and 0xFF) shl 8) or
                (jpeg[p + 3].toLong() and 0xFF)
        }
        val entryTablePos = mpHeaderOffset + 26
        val primarySize = readU32(entryTablePos + 4)
        val secondaryOffset = readU32(entryTablePos + 16 + 8)
        return primarySize to secondaryOffset
    }

    @Test
    fun extractSdrArgbPixelsPreservesRawDisplayP3ChannelsAndUnpremultipliesAlpha() {
        val p3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        val p3Bitmap = createBitmap(2, 1, Bitmap.Config.ARGB_8888, hasAlpha = true, colorSpace = p3)
        val rawRgba = byteArrayOf(
            // Pixel 0: opaque raw Display P3 (R=200, G=40, B=20, A=255)
            200.toByte(),
            40.toByte(),
            20.toByte(),
            255.toByte(),
            // Pixel 1: premultiplied semi-transparent (R=100, G=50, B=25, A=128)
            100.toByte(),
            50.toByte(),
            25.toByte(),
            128.toByte(),
        )
        p3Bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(rawRgba))

        val srgbBitmap = createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        srgbBitmap.eraseColor(Color.rgb(120, 140, 160))

        val p3F16Bitmap = createBitmap(1, 1, Bitmap.Config.RGBA_F16, hasAlpha = true, colorSpace = p3)

        try {
            val (p3Pixels, p3Flag) = SnapshotCapture.extractSdrArgbPixelsForGainmap(p3Bitmap)
            assertTrue("Display P3 ARGB_8888 must report sdrIsDisplayP3 = true", p3Flag)
            assertEquals(Color.argb(255, 200, 40, 20), p3Pixels[0])
            assertEquals(Color.argb(128, 199, 100, 50), p3Pixels[1])

            val (_, srgbFlag) = SnapshotCapture.extractSdrArgbPixelsForGainmap(srgbBitmap)
            assertFalse("sRGB bitmap must report sdrIsDisplayP3 = false", srgbFlag)

            val (_, f16Flag) = SnapshotCapture.extractSdrArgbPixelsForGainmap(p3F16Bitmap)
            assertFalse("Non-ARGB_8888 fallback using getPixels() must report sdrIsDisplayP3 = false", f16Flag)
        } finally {
            p3Bitmap.recycle()
            srgbBitmap.recycle()
            p3F16Bitmap.recycle()
        }
    }

    @Test
    fun attachUltraHdrGainmapReturnsFalseWithoutAttachingWhenNoHdrHeadroom() {
        val w = 4
        val h = 4
        val sdrBitmap = createBitmap(w, h, Bitmap.Config.ARGB_8888)
        sdrBitmap.eraseColor(Color.rgb(180, 180, 180))
        val sdrLin = UltraHdrGainmapMath.srgbToLinear(180)
        val hdrBytes = packRgba16f(w, h) { _, _ -> Triple(sdrLin, sdrLin, sdrLin) }
        val hdrFrame = HdrLinearFrame(hdrBytes, w, h, isBottomUp = false)

        try {
            val attached = SnapshotCapture.attachUltraHdrGainmap(sdrBitmap, hdrFrame)
            assertFalse("Pure-SDR scene without HDR headroom must not attach a Gainmap", attached)
            assertFalse("Bitmap must not carry a Gainmap when attachUltraHdrGainmap returns false", sdrBitmap.hasGainmap())
        } finally {
            sdrBitmap.recycle()
        }
    }

    @Test
    fun compressSnapshotBitmapFallsBackToSdrCopyWhenUltraHdrEncodeFailsAndReturnsNullOnTotalFailure() {
        val p3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        val bitmap = createBitmap(16, 16, Bitmap.Config.ARGB_8888, hasAlpha = true, colorSpace = p3)
        bitmap.eraseColor(Color.rgb(200, 200, 200))
        val hdrBytes = packRgba16f(16, 16) { _, _ -> Triple(4.0f, 4.0f, 4.0f) }
        val hdrFrame = HdrLinearFrame(hdrBytes, 16, 16, isBottomUp = false)

        try {
            assertTrue(SnapshotCapture.attachUltraHdrGainmap(bitmap, hdrFrame))
            assertTrue(bitmap.hasGainmap())

            // Case 1: Ultra HDR compress returns false -> falls back to gainmap-stripped SDR copy.
            var sawFallbackWithoutGainmap = false
            val recoveredOnFalse = SnapshotCapture.compressSnapshotBitmap(
                encodeBitmap = bitmap,
                effectiveFormat = SnapshotFormat.ULTRA_HDR,
                quality = 95,
            ) { bmp, fmt, q, out ->
                if (bmp.hasGainmap()) {
                    false
                } else {
                    sawFallbackWithoutGainmap = true
                    bmp.compress(fmt, q, out)
                }
            }
            assertTrue("Fallback must compress a gainmap-stripped SDR copy", sawFallbackWithoutGainmap)
            assertNotNull("SDR fallback must return non-null JPEG bytes", recoveredOnFalse)
            assertTrue("SDR fallback must return non-empty JPEG bytes", recoveredOnFalse!!.size > 2)
            assertEquals(0xFF.toByte(), recoveredOnFalse[0])
            assertEquals(0xD8.toByte(), recoveredOnFalse[1])

            // Case 2: Ultra HDR compress returns true with 0 bytes -> falls back to gainmap-stripped SDR copy.
            sawFallbackWithoutGainmap = false
            val recoveredOnEmpty = SnapshotCapture.compressSnapshotBitmap(
                encodeBitmap = bitmap,
                effectiveFormat = SnapshotFormat.ULTRA_HDR,
                quality = 95,
            ) { bmp, fmt, q, out ->
                if (bmp.hasGainmap()) {
                    true // Simulates encoder returning true while writing 0 bytes
                } else {
                    sawFallbackWithoutGainmap = true
                    bmp.compress(fmt, q, out)
                }
            }
            assertTrue("Empty buffer must trigger SDR fallback", sawFallbackWithoutGainmap)
            assertNotNull("SDR fallback after empty buffer must succeed", recoveredOnEmpty)
            assertTrue(recoveredOnEmpty!!.isNotEmpty())

            // Case 3: Both Ultra HDR and SDR fallback fail -> returns null (never 0-byte JPEG).
            val failed = SnapshotCapture.compressSnapshotBitmap(
                encodeBitmap = bitmap,
                effectiveFormat = SnapshotFormat.ULTRA_HDR,
                quality = 95,
            ) { _, _, _, _ -> false }
            assertNull("Must return null when compression fails completely", failed)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun isHdrSnapshotRenderStateEligibleAllowsExternalDisplayOnlyWithValidDimensionsAndRejectsStereoAndCubemap() {
        assertTrue(
            isHdrSnapshotRenderStateEligible(
                deviceTier = DeviceTier.STANDARD,
                batterySaverActive = false,
                started = true,
                destroyed = false,
                viewportWidth = 1080,
                viewportHeight = 1920,
                stereoPreviewEnabled = false,
                cubemapCaptureActive = false,
                externalDisplayOnlyMode = false,
                sdkInt = 35,
            ),
        )
        assertFalse(
            isHdrSnapshotRenderStateEligible(
                deviceTier = DeviceTier.STANDARD,
                batterySaverActive = false,
                started = true,
                destroyed = false,
                viewportWidth = 1080,
                viewportHeight = 1920,
                stereoPreviewEnabled = true,
                cubemapCaptureActive = false,
                externalDisplayOnlyMode = false,
                sdkInt = 35,
            ),
        )
        assertFalse(
            isHdrSnapshotRenderStateEligible(
                deviceTier = DeviceTier.STANDARD,
                batterySaverActive = false,
                started = true,
                destroyed = false,
                viewportWidth = 1080,
                viewportHeight = 1920,
                stereoPreviewEnabled = false,
                cubemapCaptureActive = true,
                externalDisplayOnlyMode = false,
                sdkInt = 35,
            ),
        )
        assertTrue(
            isHdrSnapshotRenderStateEligible(
                deviceTier = DeviceTier.STANDARD,
                batterySaverActive = false,
                started = true,
                destroyed = false,
                viewportWidth = 0,
                viewportHeight = 0,
                stereoPreviewEnabled = false,
                cubemapCaptureActive = false,
                externalDisplayOnlyMode = true,
                externalViewportWidth = 1920,
                externalViewportHeight = 1080,
                sdkInt = 35,
            ),
        )
        assertFalse(
            isHdrSnapshotRenderStateEligible(
                deviceTier = DeviceTier.STANDARD,
                batterySaverActive = false,
                started = true,
                destroyed = false,
                viewportWidth = 1080,
                viewportHeight = 1920,
                stereoPreviewEnabled = false,
                cubemapCaptureActive = false,
                externalDisplayOnlyMode = true,
                externalViewportWidth = 0,
                externalViewportHeight = 0,
                sdkInt = 35,
            ),
        )
        assertFalse(
            isHdrSnapshotRenderStateEligible(
                deviceTier = DeviceTier.STANDARD,
                batterySaverActive = false,
                started = true,
                destroyed = false,
                viewportWidth = 1080,
                viewportHeight = 1920,
                stereoPreviewEnabled = true,
                cubemapCaptureActive = false,
                externalDisplayOnlyMode = true,
                externalViewportWidth = 1920,
                externalViewportHeight = 1080,
                sdkInt = 35,
            ),
        )
        assertFalse(
            isHdrSnapshotRenderStateEligible(
                deviceTier = DeviceTier.STANDARD,
                batterySaverActive = false,
                started = true,
                destroyed = false,
                viewportWidth = 1080,
                viewportHeight = 1920,
                stereoPreviewEnabled = false,
                cubemapCaptureActive = true,
                externalDisplayOnlyMode = true,
                externalViewportWidth = 1920,
                externalViewportHeight = 1080,
                sdkInt = 35,
            ),
        )
    }
}
