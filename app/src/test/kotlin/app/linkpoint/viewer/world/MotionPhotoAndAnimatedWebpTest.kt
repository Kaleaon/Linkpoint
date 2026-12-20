package app.linkpoint.viewer.world

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.SnapshotPreviewSheet
import com.google.android.filament.SwapChain
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class, qualifiers = "w480dp-h1400dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MotionPhotoAndAnimatedWebpTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    @After
    fun clearFileProviderPathCache() {
        val _ = runCatching {
            val field = FileProvider::class.java.getDeclaredField("sCache")
            field.isAccessible = true
            (field.get(null) as? MutableMap<*, *>)?.clear()
        }
    }

    // ---- Motion Photo 1.0 Container Packager Tests ----

    @Test
    fun packageMotionPhotoJpegWritesValidGCameraXmpContainerDirectoryAndAppendsMp4AfterEoi() {
        val primaryJpeg = buildMinimalSdrJpeg()
        val fakeMp4 = buildFakeMp4Payload(1_536)
        val metadata = SnapshotMetadata(
            regionName = "Ahern",
            parcelName = "Welcome Hub",
            x = 128,
            y = 128,
            z = 25,
            photographerName = "Aria Resident",
            includeLocation = true,
            includePhotographer = true,
        )

        val packaged = SnapshotCapture.packageMotionPhotoJpeg(
            jpegBytes = primaryJpeg,
            mp4Bytes = fakeMp4,
            presentationTimestampUs = 2_450_000L,
            metadata = metadata,
        )

        val text = String(packaged, Charsets.ISO_8859_1)
        assertTrue("GCamera:MotionPhoto must be 1", text.contains("""GCamera:MotionPhoto="1""""))
        assertTrue("GCamera:MotionPhotoVersion must be 1", text.contains("""GCamera:MotionPhotoVersion="1""""))
        assertTrue(
            "GCamera:MotionPhotoPresentationTimestampUs must match",
            text.contains("""GCamera:MotionPhotoPresentationTimestampUs="2450000""""),
        )
        assertTrue("Container:Directory must exist", text.contains("<Container:Directory>"))
        assertTrue("Primary item must exist", text.contains("""Item:Mime="image/jpeg" Item:Semantic="Primary""""))
        assertTrue(
            "MotionPhoto item must record exact MP4 length",
            text.contains("""Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="${fakeMp4.size}" Item:Padding="0""""),
        )
        assertTrue("SLURL must remain intact in XMP", text.contains("https://maps.secondlife.com/secondlife/Ahern/128/128/25"))
        assertTrue("Photographer must be included when opted in", text.contains("Aria Resident"))

        // Verify exact trailing MP4 byte offset matches Container:Directory Item:Length and follows JPEG EOI (FF D9).
        val parsedLength = Regex("""Item:Semantic="MotionPhoto"\s+Item:Length="(\d+)"""")
            .find(text)
            ?.groupValues
            ?.get(1)
            ?.toInt()
        assertEquals(fakeMp4.size, parsedLength)

        val mp4Start = packaged.size - parsedLength!!
        assertEquals("Byte before MP4 must be JPEG EOI high byte (0xFF)", 0xFF.toByte(), packaged[mp4Start - 2])
        assertEquals("Byte before MP4 must be JPEG EOI low byte (0xD9)", 0xD9.toByte(), packaged[mp4Start - 1])
        assertArrayEquals(fakeMp4, packaged.copyOfRange(mp4Start, packaged.size))
    }

    @Test
    fun packageMotionPhotoJpegCoexistsWithUltraHdrGainmapDirectoryAndPreservesMpfOffsets() {
        val secondaryGainmap = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xE0.toByte(), 0x00, 0x04, 0x01, 0x02,
            0xFF.toByte(), 0xD9.toByte(),
        )
        val fakeMp4 = buildFakeMp4Payload(2_048)

        for (littleEndian in listOf(false, true)) {
            val ultraHdrJpeg = buildSyntheticUltraHdrJpeg(
                secondaryImage = secondaryGainmap,
                littleEndianMpf = littleEndian,
            )
            val packaged = SnapshotCapture.packageMotionPhotoJpeg(
                jpegBytes = ultraHdrJpeg,
                mp4Bytes = fakeMp4,
                presentationTimestampUs = 1_900_000L,
                metadata = SnapshotMetadata(regionName = "Neon Bay", x = 64, y = 64, z = 30),
            )

            val text = String(packaged, Charsets.ISO_8859_1)

            // Single XMP APP1 packet and single Container:Directory containing Primary + GainMap + MotionPhoto.
            assertEquals(
                "Must merge into a single XMP APP1 packet",
                1,
                Regex("""http://ns\.adobe\.com/xap/1\.0/\u0000""").findAll(text).count(),
            )
            assertEquals(
                "Must emit exactly one Container:Directory for Ultra HDR + Motion Photo",
                1,
                Regex("""<Container:Directory>""").findAll(text).count(),
            )
            assertTrue("GainMap item must be preserved", text.contains("""Item:Semantic="GainMap""""))
            assertTrue("hdrgm Version must be preserved", text.contains("""hdrgm:Version="1.0""""))
            assertTrue("GCamera MotionPhoto flag must be present", text.contains("""GCamera:MotionPhoto="1""""))
            assertTrue(
                "MotionPhoto item must be merged inside Container:Directory",
                text.contains("""Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="${fakeMp4.size}" Item:Padding="0""""),
            )
            assertTrue(
                "MotionPhoto item must appear after GainMap item",
                text.indexOf("""Item:Semantic="GainMap"""") < text.indexOf("""Item:Semantic="MotionPhoto""""),
            )

            // Trailing MP4 must sit immediately after secondary GainMap JPEG EOI.
            val mp4Start = packaged.size - fakeMp4.size
            assertEquals(0xFF.toByte(), packaged[mp4Start - 2])
            assertEquals(0xD9.toByte(), packaged[mp4Start - 1])
            assertArrayEquals(fakeMp4, packaged.copyOfRange(mp4Start, packaged.size))

            // MPF primary size and secondary GainMap offset must still resolve to GainMap SOI (FF D8).
            val jpegOnlySize = packaged.size - fakeMp4.size
            val expectedPrimarySize = jpegOnlySize - secondaryGainmap.size
            val mpfMarkerPos = findMpfSegmentStart(packaged)
            assertTrue("MPF APP2 segment must remain present", mpfMarkerPos >= 2)
            val mpHeaderOffset = mpfMarkerPos + 8
            val (primarySize, secondaryOffset) = readMpfPrimarySizeAndSecondaryOffset(packaged, mpHeaderOffset, littleEndian)
            assertEquals("MPF primary image size mismatch (le=$littleEndian)", expectedPrimarySize.toLong(), primarySize)
            val resolvedSecondaryStart = (mpHeaderOffset + secondaryOffset).toInt()
            assertEquals("MPF secondary offset mismatch (le=$littleEndian)", expectedPrimarySize, resolvedSecondaryStart)
            assertEquals(0xFF.toByte(), packaged[resolvedSecondaryStart])
            assertEquals(0xD8.toByte(), packaged[resolvedSecondaryStart + 1])
        }
    }

    @Test
    fun packageMotionPhotoJpegRespectsPrivacyFlags() {
        val primaryJpeg = buildMinimalSdrJpeg()
        val fakeMp4 = buildFakeMp4Payload(512)
        val privateMetadata = SnapshotMetadata(
            regionName = "Private Estate",
            parcelName = "Secret Garden",
            x = 100,
            y = 100,
            z = 50,
            photographerName = "Secret Resident",
            includeLocation = false,
            includePhotographer = false,
        )

        val packaged = SnapshotCapture.packageMotionPhotoJpeg(
            jpegBytes = primaryJpeg,
            mp4Bytes = fakeMp4,
            presentationTimestampUs = 1_000_000L,
            metadata = privateMetadata,
        )

        val text = String(packaged, Charsets.ISO_8859_1)
        assertTrue(text.contains("""GCamera:MotionPhoto="1""""))
        assertFalse("Private region must not leak when includeLocation=false", text.contains("Private Estate"))
        assertFalse("Private parcel must not leak when includeLocation=false", text.contains("Secret Garden"))
        assertFalse("SLURL must not leak when includeLocation=false", text.contains("maps.secondlife.com"))
        assertFalse("Photographer must not leak when includePhotographer=false", text.contains("Secret Resident"))
        assertNull(SnapshotCapture.buildShareCaption(privateMetadata))
    }

    @Test
    fun motionExportPolicyDisables360PanoramaConstrainedTierBatterySaverAndSevereThermal() {
        assertTrue(SnapshotCapture.isMotionExportSupported())
        assertTrue(SnapshotCapture.isMotionExportSupported(deviceTier = DeviceTier.HIGH_END))
        assertFalse(SnapshotCapture.isMotionExportSupported(is360Panorama = true))
        assertFalse(SnapshotCapture.isMotionExportSupported(deviceTier = DeviceTier.CONSTRAINED))
        assertFalse(SnapshotCapture.isMotionExportSupported(batterySaverEnabled = true))
        assertFalse(SnapshotCapture.isMotionExportSupported(severeThermalActive = true))
    }

    // ---- Animated WebP Encoder Tests ----

    @Test
    fun animatedWebpMuxerWritesValidRiffVp8xAnimAnmfContainerAndEnforcesDurationFpsAndSizeCeilings() {
        // 1. Dimension cap: 4K landscape -> 1280x720, 4K portrait -> 720x1280, smaller stays even.
        assertEquals(1280 to 720, AnimatedWebpEncoder.computeBoundedDimensions(3840, 2160))
        assertEquals(720 to 1280, AnimatedWebpEncoder.computeBoundedDimensions(2160, 3840))
        assertEquals(720 to 720, AnimatedWebpEncoder.computeBoundedDimensions(1440, 1440))
        assertEquals(640 to 360, AnimatedWebpEncoder.computeBoundedDimensions(640, 360))

        // 2. Frame-rate & duration selection: 150 frames at 30 fps (33ms) -> <= 15 fps (>= 67ms), <= 3s (<= 45 frames).
        val (selectedIndices, effectiveDurMs) = AnimatedWebpEncoder.selectBoundedFrameIndices(
            totalFrames = 150,
            sourceFrameDurationMs = 33,
            maxDurationMs = 5_000L, // deliberately above 3s ceiling
            maxFps = 60, // deliberately above 15 fps ceiling
        )
        assertTrue("Frame duration must enforce <= 15 fps (was $effectiveDurMs)", effectiveDurMs >= AnimatedWebpEncoder.MIN_FRAME_DURATION_MS)
        assertTrue("Frame count must be <= 45 (was ${selectedIndices.size})", selectedIndices.size <= AnimatedWebpEncoder.MAX_FRAME_COUNT)
        assertTrue(
            "Total duration must be <= 3000ms (was ${selectedIndices.size * effectiveDurMs})",
            selectedIndices.size * effectiveDurMs.toLong() <= AnimatedWebpEncoder.MAX_DURATION_MS,
        )

        // 3. Valid RIFF/WEBP/VP8X/ANIM/ANMF binary layout with 60 input frames (exceeding 3s) clamped to <= 3s.
        val sampleFrame = buildSyntheticSingleFrameWebp(payloadBytes = 128)
        val sixtyFrames = List(60) { AnimatedWebpEncoder.EncodedWebpFrame(sampleFrame, durationMs = 100) }
        val muxed = AnimatedWebpEncoder.muxAnimatedWebp(
            canvasWidth = 640,
            canvasHeight = 360,
            frames = sixtyFrames,
            loopCount = 0,
        )
        assertNotNull(muxed)
        val bytes = muxed!!
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals(bytes.size - 8, readU32Le(bytes, 4))
        assertEquals("WEBP", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("VP8X", String(bytes, 12, 4, Charsets.US_ASCII))
        assertEquals(10, readU32Le(bytes, 16))
        assertTrue("VP8X animation flag (0x02) must be set", (readU32Le(bytes, 20) and 0x02) != 0)
        assertEquals(640 - 1, readU24Le(bytes, 24))
        assertEquals(360 - 1, readU24Le(bytes, 27))
        assertEquals("ANIM", String(bytes, 30, 4, Charsets.US_ASCII))
        assertEquals(6, readU32Le(bytes, 34))
        assertEquals(0, readU16Le(bytes, 42)) // infinite loop count

        // Count ANMF chunks and verify total duration <= 3000 ms.
        var cursor = 44
        var anmfCount = 0
        var totalDurationMs = 0L
        while (cursor + 8 <= bytes.size) {
            val tag = String(bytes, cursor, 4, Charsets.US_ASCII)
            val chunkSize = readU32Le(bytes, cursor + 4)
            if (tag == "ANMF") {
                anmfCount++
                totalDurationMs += readU24Le(bytes, cursor + 8 + 12).toLong()
            }
            cursor += 8 + chunkSize + (chunkSize and 1)
        }
        assertEquals("30 frames * 100ms = 3000ms ceiling", 30, anmfCount)
        assertTrue("Total duration must be <= 3000ms (was $totalDurationMs)", totalDurationMs <= AnimatedWebpEncoder.MAX_DURATION_MS)
        assertEquals("RIFF chunks must align cleanly to EOF", bytes.size, cursor)
    }

    @Test
    fun animatedWebpMuxerEnforcesFiveMibSizeCeilingViaFrameThinning() {
        // 20 frames * 350 KB = ~7 MiB raw -> must thin down to <= 5 MiB.
        val largeFrame = buildSyntheticSingleFrameWebp(payloadBytes = 350 * 1024)
        val oversizedFrames = List(20) { AnimatedWebpEncoder.EncodedWebpFrame(largeFrame, durationMs = 100) }
        val muxed = AnimatedWebpEncoder.muxAnimatedWebp(
            canvasWidth = 1280,
            canvasHeight = 720,
            frames = oversizedFrames,
            maxOutputBytes = AnimatedWebpEncoder.MAX_OUTPUT_BYTES,
        )
        assertNotNull("Oversized frame set must thin down to fit within 5 MiB", muxed)
        assertTrue(
            "Output (${muxed!!.size} bytes) must stay <= 5 MiB",
            muxed.size <= AnimatedWebpEncoder.MAX_OUTPUT_BYTES,
        )
    }

    @Test
    fun encodeBitmapsToAnimatedWebpStreamsScalingAndRecyclesTempBitmapsWithoutRecyclingInputs() {
        val inputs = List(4) { createBitmap(1600, 900, Bitmap.Config.ARGB_8888) }
        var previousEncoded: Bitmap? = null
        var encodedCount = 0
        try {
            val webp = AnimatedWebpEncoder.encodeBitmapsToAnimatedWebp(
                frames = inputs,
                sourceFrameDurationMs = 100,
                frameEncoder = { bmp, _ ->
                    previousEncoded?.let { prev ->
                        assertTrue("Previous temporary scaled bitmap must be recycled before encoding next frame", prev.isRecycled)
                    }
                    assertEquals(1280, bmp.width)
                    assertEquals(720, bmp.height)
                    assertFalse("Active bitmap passed to frameEncoder must not be recycled", bmp.isRecycled)
                    previousEncoded = bmp
                    encodedCount++
                    buildSyntheticSingleFrameWebp(payloadBytes = 128)
                },
            )
            assertNotNull(webp)
            assertEquals(4, encodedCount)
            assertTrue("Final temporary scaled bitmap must be recycled", previousEncoded!!.isRecycled)
            for (input in inputs) {
                assertFalse("Caller-owned input bitmap must not be recycled", input.isRecycled)
            }
        } finally {
            for (input in inputs) {
                if (!input.isRecycled) input.recycle()
            }
        }
    }

    @Test
    fun encodeSnapshotBurstRecyclesEachCapturedBitmapBeforeRequestingNextFrame() = runBlocking {
        val capturedBitmaps = mutableListOf<Bitmap>()
        var previousScaled: Bitmap? = null
        val webp = AnimatedWebpEncoder.encodeSnapshotBurstInternal(
            frameCount = 4,
            targetFps = 10,
            frameEncoder = { bmp, _ ->
                previousScaled?.let { prev ->
                    assertTrue("Previous temporary scaled bitmap must be recycled before next frame", prev.isRecycled)
                }
                assertEquals(1280, bmp.width)
                assertEquals(720, bmp.height)
                previousScaled = bmp
                buildSyntheticSingleFrameWebp(payloadBytes = 96)
            },
            captureFrame = { index ->
                if (index > 0) {
                    assertTrue(
                        "Captured bitmap ${index - 1} must be recycled before requesting frame $index",
                        capturedBitmaps[index - 1].isRecycled,
                    )
                }
                val next = createBitmap(1600, 900, Bitmap.Config.ARGB_8888)
                val _ = capturedBitmaps.add(next)
                next
            },
        )
        assertNotNull(webp)
        assertEquals(4, capturedBitmaps.size)
        for (bmp in capturedBitmaps) {
            assertTrue("All captured burst bitmaps must be recycled", bmp.isRecycled)
        }
        assertTrue("Final scaled bitmap must be recycled", previousScaled!!.isRecycled)
        assertEquals("RIFF", String(webp!!, 0, 4, Charsets.US_ASCII))
        assertEquals(webp.size - 8, readU32Le(webp, 4))
    }

    @Test
    fun writeAnimatedWebpContainerWritesExactRiffLayoutWithOddAnmfPadding() {
        // 1. Odd single-frame VP8 payload through muxAnimatedWebp.
        val oddVp8Frame = buildSyntheticSingleFrameWebp(payloadBytes = 127)
        val muxed = AnimatedWebpEncoder.muxAnimatedWebp(
            canvasWidth = 320,
            canvasHeight = 180,
            frames = listOf(
                AnimatedWebpEncoder.EncodedWebpFrame(oddVp8Frame, durationMs = 100),
                AnimatedWebpEncoder.EncodedWebpFrame(oddVp8Frame, durationMs = 100),
            ),
        )
        assertNotNull(muxed)
        val muxedBytes = muxed!!
        assertEquals("RIFF", String(muxedBytes, 0, 4, Charsets.US_ASCII))
        assertEquals(muxedBytes.size - 8, readU32Le(muxedBytes, 4))
        var cursor = 44
        var count = 0
        while (cursor + 8 <= muxedBytes.size) {
            assertEquals("ANMF", String(muxedBytes, cursor, 4, Charsets.US_ASCII))
            val chunkSize = readU32Le(muxedBytes, cursor + 4)
            cursor += 8 + chunkSize + (chunkSize and 1)
            count++
        }
        assertEquals(2, count)
        assertEquals(muxedBytes.size, cursor)

        // 2. Direct writeAnimatedWebpContainer with an odd-length ANMF payload (16 + 17 = 33 -> +1 pad byte 0x00)
        // followed by an even-length ANMF payload (16 + 18 = 34 -> 0 pad bytes).
        val oddChunks = ByteArray(17) { (0x41 + it).toByte() }
        val evenChunks = ByteArray(18) { (0x61 + it).toByte() }
        val container = AnimatedWebpEncoder.writeAnimatedWebpContainer(
            canvasWidth = 640,
            canvasHeight = 360,
            frames = listOf(oddChunks to 100, evenChunks to 120),
            hasAlpha = true,
            loopCount = 3,
        )

        val expectedAnmf0Payload = 16 + oddChunks.size // 33 (odd)
        val expectedAnmf1Payload = 16 + evenChunks.size // 34 (even)
        val expectedTotalBytes = 44 + (8 + expectedAnmf0Payload + 1) + (8 + expectedAnmf1Payload)
        assertEquals(expectedTotalBytes, container.size)
        assertEquals("RIFF", String(container, 0, 4, Charsets.US_ASCII))
        assertEquals(expectedTotalBytes - 8, readU32Le(container, 4))
        assertEquals("WEBP", String(container, 8, 4, Charsets.US_ASCII))
        assertEquals("VP8X", String(container, 12, 4, Charsets.US_ASCII))
        assertEquals(0x12, readU32Le(container, 20)) // animation (0x02) | alpha (0x10)
        assertEquals("ANIM", String(container, 30, 4, Charsets.US_ASCII))
        assertEquals(3, readU16Le(container, 42))

        // Verify ANMF #0 header, payload, and odd pad byte (0x00).
        val anmf0Start = 44
        assertEquals("ANMF", String(container, anmf0Start, 4, Charsets.US_ASCII))
        assertEquals(expectedAnmf0Payload, readU32Le(container, anmf0Start + 4))
        assertEquals(100, readU24Le(container, anmf0Start + 8 + 12))
        assertArrayEquals(
            oddChunks,
            container.copyOfRange(anmf0Start + 8 + 16, anmf0Start + 8 + 16 + oddChunks.size),
        )
        assertEquals(0.toByte(), container[anmf0Start + 8 + expectedAnmf0Payload])

        // Verify ANMF #1 header and payload aligned immediately after pad byte.
        val anmf1Start = anmf0Start + 8 + expectedAnmf0Payload + 1
        assertEquals("ANMF", String(container, anmf1Start, 4, Charsets.US_ASCII))
        assertEquals(expectedAnmf1Payload, readU32Le(container, anmf1Start + 4))
        assertEquals(120, readU24Le(container, anmf1Start + 8 + 12))
        assertArrayEquals(
            evenChunks,
            container.copyOfRange(anmf1Start + 8 + 16, anmf1Start + 8 + 16 + evenChunks.size),
        )
        assertEquals(container.size, anmf1Start + 8 + expectedAnmf1Payload)
    }

    @Test
    fun exportFromReplayMp4StreamsFramesReStreamsLowerQualityAndFallsBackWithoutRecyclingFallback() = runBlocking {
        val appContext = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val cacheDir = File(appContext.cacheDir, "webp_stream_test_${System.nanoTime()}").apply { mkdirs() }
        val fallbackBitmap = createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        var lastDecoded: Bitmap? = null
        var observedTempFileName: String? = null
        var sweepDuringDecodeCount = -1
        var sourceClosed = false
        val qualitiesAttempted = mutableListOf<Int>()

        try {
            val webp = AnimatedWebpEncoder.exportFromReplayMp4Internal(
                mp4Bytes = buildFakeMp4Payload(256),
                cacheDir = cacheDir,
                fallbackBitmap = fallbackBitmap,
                targetFps = 10,
                maxDurationMs = 250L,
                maxOutputBytes = 2_000,
                openFrameSource = { file ->
                    observedTempFileName = file.name
                    // Active temp file must be protected from orphan cleanup while decoding.
                    sweepDuringDecodeCount = ViewportVideoRecorder.cleanupOrphanClips(cacheDir)
                    object : AnimatedWebpEncoder.ReplayFrameSource {
                        override val durationMs: Long = 200L
                        override val videoWidth: Int = 1280
                        override val videoHeight: Int = 720

                        override fun getScaledFrameAtTime(timeUs: Long, targetWidth: Int, targetHeight: Int): Bitmap {
                            lastDecoded?.let { prev ->
                                assertTrue("Previous decoded frame must be recycled before decoding next frame", prev.isRecycled)
                            }
                            val next = createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                            lastDecoded = next
                            return next
                        }

                        override fun close() {
                            sourceClosed = true
                        }
                    }
                },
                frameEncoder = { _, quality ->
                    if (qualitiesAttempted.lastOrNull() != quality) {
                        val _ = qualitiesAttempted.add(quality)
                    }
                    // Exceed 2000-byte ceiling at quality 80 so export re-streams at quality 68.
                    val payloadSize = if (quality >= 80) 1_500 else 128
                    buildSyntheticSingleFrameWebp(payloadBytes = payloadSize)
                },
            )

            assertNotNull(webp)
            assertTrue("Output (${webp!!.size}) must fit <= 2000 bytes", webp.size <= 2_000)
            assertEquals(listOf(80, 68), qualitiesAttempted)
            assertTrue(
                "Temp file must use ${AnimatedWebpEncoder.TEMP_DECODE_PREFIX} prefix (was $observedTempFileName)",
                observedTempFileName!!.startsWith(AnimatedWebpEncoder.TEMP_DECODE_PREFIX),
            )
            assertEquals("Active temp decode file must not be deleted by concurrent orphan cleanup", 0, sweepDuringDecodeCount)
            assertTrue("Final decoded frame bitmap must be recycled", lastDecoded!!.isRecycled)
            assertTrue("Frame source must be closed", sourceClosed)
            assertFalse("Fallback bitmap must not be recycled", fallbackBitmap.isRecycled)
            assertEquals("Temp decode file must be deleted on completion", 0, cacheDir.listFiles().orEmpty().size)

            // Non-cancellation error must fall back to fallbackBitmap without recycling it and still clean up temp file.
            val fallbackWebp = AnimatedWebpEncoder.exportFromReplayMp4Internal(
                mp4Bytes = buildFakeMp4Payload(128),
                cacheDir = cacheDir,
                fallbackBitmap = fallbackBitmap,
                openFrameSource = { throw IllegalStateException("Simulated corrupt MP4") },
                frameEncoder = { _, _ -> buildSyntheticSingleFrameWebp(payloadBytes = 64) },
            )
            assertNotNull("Non-cancellation failure must encode fallbackBitmap", fallbackWebp)
            assertFalse("Fallback bitmap must not be recycled after fallback encode", fallbackBitmap.isRecycled)
            assertEquals("Temp decode file must be deleted after failure", 0, cacheDir.listFiles().orEmpty().size)
        } finally {
            if (!fallbackBitmap.isRecycled) fallbackBitmap.recycle()
            val _ = cacheDir.deleteRecursively()
        }
    }

    @Test
    fun exportFromReplayMp4PropagatesCancellationAndCleansUpTempFile() = runBlocking {
        val appContext = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val cacheDir = File(appContext.cacheDir, "webp_cancel_test_${System.nanoTime()}").apply { mkdirs() }
        val fallbackBitmap = createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        var capturedTempFile: File? = null
        var firstDecoded: Bitmap? = null
        var sourceClosed = false
        var callCount = 0

        try {
            var caughtCancellation: CancellationException? = null
            try {
                val _ = AnimatedWebpEncoder.exportFromReplayMp4Internal(
                    mp4Bytes = buildFakeMp4Payload(256),
                    cacheDir = cacheDir,
                    fallbackBitmap = fallbackBitmap,
                    targetFps = 10,
                    maxDurationMs = 500L,
                    openFrameSource = { file ->
                        capturedTempFile = file
                        object : AnimatedWebpEncoder.ReplayFrameSource {
                            override val durationMs: Long = 500L
                            override val videoWidth: Int = 640
                            override val videoHeight: Int = 360

                            override fun getScaledFrameAtTime(timeUs: Long, targetWidth: Int, targetHeight: Int): Bitmap {
                                callCount++
                                if (callCount == 1) {
                                    val bmp = createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                                    firstDecoded = bmp
                                    return bmp
                                }
                                throw CancellationException("Cancelled mid-decode")
                            }

                            override fun close() {
                                sourceClosed = true
                            }
                        }
                    },
                    frameEncoder = { _, _ -> buildSyntheticSingleFrameWebp(payloadBytes = 64) },
                )
            } catch (e: CancellationException) {
                caughtCancellation = e
            }

            assertNotNull("CancellationException must be rethrown instead of falling back", caughtCancellation)
            assertTrue("First decoded frame must be recycled before cancellation", firstDecoded!!.isRecycled)
            assertTrue("Frame source must be closed on cancellation", sourceClosed)
            assertNotNull(capturedTempFile)
            assertFalse("Temp decode file must be deleted on cancellation", capturedTempFile!!.exists())
            assertFalse("Fallback bitmap must not be recycled", fallbackBitmap.isRecycled)

            // Verify temp file path was unregistered from ViewportVideoRecorder active set.
            capturedTempFile.writeBytes(byteArrayOf(1, 2, 3))
            assertEquals(
                "Unregistered temp file path must be eligible for orphan cleanup",
                1,
                ViewportVideoRecorder.cleanupOrphanClips(cacheDir),
            )
        } finally {
            if (!fallbackBitmap.isRecycled) fallbackBitmap.recycle()
            val _ = cacheDir.deleteRecursively()
        }
    }

    // ---- ViewportVideoRecorder Trailing MP4 Extraction Test ----

    @Test
    fun extractTrailingReplayMp4ReturnsTrailingBytesWithoutStoppingArmedEncoder() = runBlocking {
        val appContext = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val cacheDir = File(appContext.cacheDir, "motion_extract_test_${System.nanoTime()}").apply { mkdirs() }
        val testContext = object : ContextWrapper(appContext) {
            override fun getCacheDir(): File = cacheDir
        }
        val stateFlow = MutableStateFlow(VideoRecordingSnapshot())

        // Feed 4 GOPs (1s each, 0s..3.5s) into the armed replay buffer.
        val gopPayloads = List(4) { sec ->
            byteArrayOf(sec.toByte(), 0xAA.toByte(), 0xBB.toByte()) to byteArrayOf(sec.toByte(), 0xCC.toByte())
        }
        val emittedStep = AtomicInteger(0)

        val recorder = ViewportVideoRecorder(
            context = testContext,
            deviceTier = DeviceTier.STANDARD,
            _state = stateFlow,
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = throw UnsupportedOperationException()

                override fun createReplaySession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    bitrateBps: Int,
                    includeAudio: Boolean,
                ): VideoEncoderSession {
                    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, resolution.width, resolution.height)
                    val codec = object : VideoCodecHandle {
                        override val outputFormat: MediaFormat = format
                        private var currentBuf: ByteBuffer? = null

                        override fun dequeueOutputBuffer(bufferInfo: MediaCodec.BufferInfo, timeoutUs: Long): Int {
                            val step = emittedStep.getAndIncrement()
                            if (step == 0) return MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
                            val sampleIdx = step - 1
                            if (sampleIdx >= gopPayloads.size * 2) return MediaCodec.INFO_TRY_AGAIN_LATER
                            val gop = sampleIdx / 2
                            val isKey = (sampleIdx % 2) == 0
                            val bytes = if (isKey) gopPayloads[gop].first else gopPayloads[gop].second
                            val ptsUs = gop * 1_000_000L + if (isKey) 0L else 500_000L
                            currentBuf = ByteBuffer.wrap(bytes)
                            bufferInfo.set(0, bytes.size, ptsUs, if (isKey) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                            return sampleIdx
                        }

                        override fun getOutputBuffer(index: Int): ByteBuffer? = currentBuf
                        override fun releaseOutputBuffer(index: Int, render: Boolean) = Unit
                        override fun signalEndOfInputStream() = Unit
                        override fun stop() = Unit
                        override fun release() = Unit
                    }
                    return VideoEncoderSession(
                        codec = codec,
                        surface = object : VideoSurfaceHandle {
                            override fun release() = Unit
                        },
                        swapChain = object : VideoSwapChainHandle {
                            override val filamentSwapChain: SwapChain? = null
                            override fun destroy(flushAfter: Boolean) = Unit
                        },
                        muxer = null,
                        tempFile = null,
                    )
                }

                override fun createMuxerForFile(file: File): VideoMuxerHandle = object : VideoMuxerHandle {
                    private val out = ByteArrayOutputStream()
                    override fun addTrack(format: MediaFormat): Int = 0
                    override fun start() = Unit
                    override fun writeSampleData(trackIndex: Int, byteBuf: ByteBuffer, bufferInfo: MediaCodec.BufferInfo) {
                        val copy = ByteArray(bufferInfo.size)
                        byteBuf.position(bufferInfo.offset)
                        val _ = byteBuf.get(copy)
                        out.write(copy)
                    }
                    override fun stop() {
                        file.writeBytes(out.toByteArray())
                    }
                    override fun release() = Unit
                }
            },
        )

        try {
            assertTrue(recorder.armReplayBuffer(resolution = VideoResolution.HD_720P, audioMode = VideoAudioMode.MUTE))
            val expectedTotalBytes = gopPayloads.sumOf { (k, d) -> (k.size + d.size).toLong() }
            val _ = withTimeout(5_000L) {
                recorder.state.first { it.state == VideoRecordingState.ARMED_REPLAY && it.replayBufferedBytes >= expectedTotalBytes }
            }

            // Extract trailing 2 seconds (newest PTS = 3.5s -> cutoff = 1.5s -> GOP 1, 2, 3).
            val clip = recorder.extractTrailingReplayMp4(trailingDurationMs = 2_000L)
            assertNotNull("Trailing replay MP4 clip must be extracted", clip)
            assertEquals("Armed encoder must remain ARMED_REPLAY", VideoRecordingState.ARMED_REPLAY, recorder.state.value.state)
            assertEquals(1280, clip!!.width)
            assertEquals(720, clip.height)
            assertEquals(2_500_000L, clip.presentationTimestampUs)
            val expectedTrailingBytes = gopPayloads.drop(1).fold(ByteArray(0)) { acc, (k, d) -> acc + k + d }
            assertArrayEquals(expectedTrailingBytes, clip.mp4Bytes)

            // Temp motion file must be deleted after extraction.
            val remainingTempFiles = cacheDir.listFiles { f -> f.name.startsWith(ViewportVideoRecorder.TEMP_MOTION_PREFIX) }.orEmpty()
            assertEquals("Temporary motion MP4 file must be cleaned up", 0, remainingTempFiles.size)
        } finally {
            recorder.destroy()
            val _ = cacheDir.deleteRecursively()
        }
    }

    // ---- FileProvider Shared Cache Retention Test ----

    @Test
    fun prepareShareAnimatedWebpFileUsesImageWebpMimeAndPrunesSharedCache() = runBlocking {
        val appContext = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val sharedDir = File(appContext.cacheDir, SnapshotCapture.SHARED_SNAPSHOT_DIR_NAME).apply { mkdirs() }
        // Seed 12 stale share files to verify retention pruning triggers.
        for (i in 0 until 12) {
            val f = File(sharedDir, "${SnapshotCapture.SHARED_SNAPSHOT_FILE_PREFIX}old_$i.webp")
            f.writeBytes(byteArrayOf(1, 2, 3))
            val _ = f.setLastModified(System.currentTimeMillis() - (i + 1) * 1_000L)
        }

        val webpBytes = AnimatedWebpEncoder.muxAnimatedWebp(
            canvasWidth = 320,
            canvasHeight = 180,
            frames = listOf(AnimatedWebpEncoder.EncodedWebpFrame(buildSyntheticSingleFrameWebp(64), 100)),
        )!!
        val prepared = SnapshotCapture.prepareShareAnimatedWebpFile(
            context = appContext,
            webpBytes = webpBytes,
            fileNamePrefix = "dance_loop",
            metadata = SnapshotMetadata(regionName = "Ahern", x = 128, y = 128, z = 25, includeLocation = true),
        )
        assertNotNull(prepared)
        assertEquals(AnimatedWebpEncoder.MIME_WEBP, prepared!!.mimeType)
        assertTrue(prepared.file.name.startsWith(SnapshotCapture.SHARED_SNAPSHOT_FILE_PREFIX))
        assertTrue(prepared.file.name.endsWith(".webp"))
        assertTrue(prepared.caption!!.contains("https://maps.secondlife.com/secondlife/Ahern/128/128/25"))

        val remaining = sharedDir.listFiles { f -> f.name.startsWith(SnapshotCapture.SHARED_SNAPSHOT_FILE_PREFIX) }.orEmpty()
        assertTrue(
            "Shared snapshot cache must be capped at ${SnapshotCapture.DEFAULT_MAX_SHARED_SNAPSHOT_FILES} (was ${remaining.size})",
            remaining.size <= SnapshotCapture.DEFAULT_MAX_SHARED_SNAPSHOT_FILES,
        )
    }

    // ---- SnapshotPreviewSheet Compose UI Tests ----

    @Test
    fun snapshotPreviewSheetHidesMotionControlsWhenReplayUnavailableOr360OrConstrainedOrThermal() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val previousTier = host._deviceTier.value
        val bitmap = createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val clip = ReplayMicroVideoClip(
            mp4Bytes = buildFakeMp4Payload(512),
            durationMs = 2_500L,
            presentationTimestampUs = 2_400_000L,
            width = 1280,
            height = 720,
        )
        host._deviceTier.value = DeviceTier.STANDARD
        try {
            var activeClip: ReplayMicroVideoClip? = null
            var is360 = false
            var severeThermal = false
            val recomposer = androidx.compose.runtime.mutableIntStateOf(0)

            composeRule.setContent {
                val _ = recomposer.intValue
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    SnapshotPreviewSheet(
                        host = host,
                        rawBitmap = bitmap,
                        selectedFormat = SnapshotFormat.JPEG,
                        selectedResolution = SnapshotResolution.NATIVE,
                        hideHudBeforeCapture = false,
                        retaking = false,
                        onSelectFormat = {},
                        onSelectResolution = {},
                        onHideHudBeforeCaptureChange = {},
                        onRetake = {},
                        onDismiss = {},
                        is360Panorama = is360,
                        motionReplayClip = activeClip,
                        severeThermalActive = severeThermal,
                    )
                }
            }
            composeRule.waitForIdle()
            // 1. No replay clip -> hidden.
            composeRule.onNodeWithTag("snapshot_preview_motion_badge").assertDoesNotExist()
            composeRule.onNodeWithTag("snapshot_preview_motion_photo_toggle").assertDoesNotExist()
            composeRule.onNodeWithTag("snapshot_preview_animated_webp_toggle").assertDoesNotExist()

            // 2. Replay clip present on 360 panorama -> hidden.
            activeClip = clip
            is360 = true
            recomposer.intValue++
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("snapshot_preview_motion_photo_toggle").assertDoesNotExist()
            composeRule.onNodeWithTag("snapshot_preview_animated_webp_toggle").assertDoesNotExist()

            // 3. Replay clip present under severe thermal -> hidden.
            is360 = false
            severeThermal = true
            recomposer.intValue++
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("snapshot_preview_motion_photo_toggle").assertDoesNotExist()
            composeRule.onNodeWithTag("snapshot_preview_animated_webp_toggle").assertDoesNotExist()

            // 4. Replay clip present on CONSTRAINED device tier -> hidden.
            severeThermal = false
            host._deviceTier.value = DeviceTier.CONSTRAINED
            recomposer.intValue++
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("snapshot_preview_motion_photo_toggle").assertDoesNotExist()
            composeRule.onNodeWithTag("snapshot_preview_animated_webp_toggle").assertDoesNotExist()
        } finally {
            host._deviceTier.value = previousTier
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    @Test
    fun snapshotPreviewSheetSavesAndSharesMotionPhotoJpegAndAnimatedWebpWithExpectedMimeTypes() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val previousTier = host._deviceTier.value
        host._deviceTier.value = DeviceTier.STANDARD

        val provider = setupFakeImageMediaStore()
        val savedFiles = mutableListOf<File>()
        provider.openFileBehavior = { _ ->
            val f = File.createTempFile("motion_saved_", ".bin", app.cacheDir)
            val _ = savedFiles.add(f)
            ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
        }

        val bitmap = createBitmap(160, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val fakeMp4 = buildFakeMp4Payload(768)
        val clip = ReplayMicroVideoClip(
            mp4Bytes = fakeMp4,
            durationMs = 2_500L,
            presentationTimestampUs = 2_400_000L,
            width = 1280,
            height = 720,
        )
        val syntheticWebp = AnimatedWebpEncoder.muxAnimatedWebp(
            canvasWidth = 160,
            canvasHeight = 90,
            frames = listOf(
                AnimatedWebpEncoder.EncodedWebpFrame(buildSyntheticSingleFrameWebp(64), 100),
                AnimatedWebpEncoder.EncodedWebpFrame(buildSyntheticSingleFrameWebp(64), 100),
            ),
        )!!

        val statusMessages = mutableListOf<String>()
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    SnapshotPreviewSheet(
                        host = host,
                        rawBitmap = bitmap,
                        selectedFormat = SnapshotFormat.JPEG,
                        selectedResolution = SnapshotResolution.NATIVE,
                        hideHudBeforeCapture = false,
                        retaking = false,
                        onSelectFormat = {},
                        onSelectResolution = {},
                        onHideHudBeforeCaptureChange = {},
                        onRetake = {},
                        onDismiss = {},
                        onStatusMessage = { statusMessages.add(it) },
                        motionReplayClip = clip,
                        animatedWebpExporter = { _, _ -> syntheticWebp },
                    )
                }
            }
            composeRule.waitForIdle()

            // Motion badge and toggles are displayed when replay clip is available.
            composeRule.onNodeWithTag("snapshot_preview_motion_badge").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("snapshot_preview_motion_photo_toggle").performScrollTo()
            composeRule.onNodeWithTag("snapshot_preview_motion_photo_toggle").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("snapshot_preview_animated_webp_toggle").performScrollTo()
            composeRule.onNodeWithTag("snapshot_preview_animated_webp_toggle").assertIsDisplayed()

            // 1. Save Motion Photo JPEG -> MediaStore MIME must be image/jpeg with GCamera XMP + trailing MP4.
            val _ = composeRule.onNodeWithTag("snapshot_preview_save_device").performScrollTo()
            val _ = composeRule.onNodeWithTag("snapshot_preview_save_device").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                provider.completedUpdates.get() >= 1 &&
                    savedFiles.size >= 1 &&
                    runCatching {
                        val _ = composeRule.onNodeWithTag("snapshot_preview_share").assertIsEnabled()
                        true
                    }.getOrDefault(false)
            }
            assertEquals("image/jpeg", provider.insertedValues[0].getAsString(MediaStore.Images.Media.MIME_TYPE))
            val motionBytes = savedFiles[0].readBytes()
            val motionText = String(motionBytes, Charsets.ISO_8859_1)
            assertTrue("Saved Motion Photo must contain GCamera:MotionPhoto", motionText.contains("""GCamera:MotionPhoto="1""""))
            assertArrayEquals(fakeMp4, motionBytes.copyOfRange(motionBytes.size - fakeMp4.size, motionBytes.size))

            // 2. Share Motion Photo JPEG -> chooser wraps ACTION_SEND with MIME image/jpeg.
            val statusCountBeforeShare = statusMessages.size
            val _ = composeRule.onNodeWithTag("snapshot_preview_share").performScrollTo()
            val _ = composeRule.onNodeWithTag("snapshot_preview_share").performClick()
            var motionShareIntent: Intent? = null
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                if (statusMessages.size > statusCountBeforeShare) {
                    throw AssertionError("Share failed with statusMessages=$statusMessages")
                }
                motionShareIntent = shadowOf(composeRule.activity).nextStartedActivity
                    ?: shadowOf(app).nextStartedActivity
                motionShareIntent != null
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                runCatching {
                    val _ = composeRule.onNodeWithTag("snapshot_preview_save_device").assertIsEnabled()
                    true
                }.getOrDefault(false)
            }
            val motionInner = IntentCompat.getParcelableExtra(motionShareIntent!!, Intent.EXTRA_INTENT, Intent::class.java)
            assertNotNull("Expected share intent (statusMessages=$statusMessages)", motionInner)
            assertEquals(Intent.ACTION_SEND, motionInner!!.action)
            assertEquals("image/jpeg", motionInner.type)

            // 3. Toggle Animated WebP loop ON -> Save & Share emit image/webp.
            val _ = composeRule.onNodeWithTag("snapshot_preview_animated_webp_toggle").performScrollTo()
            val _ = composeRule.onNodeWithTag("snapshot_preview_animated_webp_toggle").performClick()
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("snapshot_preview_save_device").performScrollTo()
            val _ = composeRule.onNodeWithTag("snapshot_preview_save_device").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                provider.completedUpdates.get() >= 2 &&
                    savedFiles.size >= 2 &&
                    runCatching {
                        val _ = composeRule.onNodeWithTag("snapshot_preview_share").assertIsEnabled()
                        true
                    }.getOrDefault(false)
            }
            assertEquals("image/webp", provider.insertedValues[1].getAsString(MediaStore.Images.Media.MIME_TYPE))
            assertArrayEquals(syntheticWebp, savedFiles[1].readBytes())

            val _ = composeRule.onNodeWithTag("snapshot_preview_share").performScrollTo()
            val _ = composeRule.onNodeWithTag("snapshot_preview_share").performClick()
            var webpShareIntent: Intent? = null
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                webpShareIntent = shadowOf(composeRule.activity).nextStartedActivity
                    ?: shadowOf(app).nextStartedActivity
                webpShareIntent != null
            }
            val webpInner = IntentCompat.getParcelableExtra(webpShareIntent!!, Intent.EXTRA_INTENT, Intent::class.java)
            assertNotNull(webpInner)
            assertEquals(Intent.ACTION_SEND, webpInner!!.action)
            assertEquals("image/webp", webpInner.type)
        } finally {
            host._deviceTier.value = previousTier
            if (!bitmap.isRecycled) bitmap.recycle()
            for (f in savedFiles) {
                val _ = f.delete()
            }
        }
    }

    // ---- Test Helpers ----

    private class FakeImageMediaStoreProvider : ContentProvider() {
        val insertedValues = mutableListOf<ContentValues>()
        val completedUpdates = AtomicInteger(0)
        var nextId: Long = 1L
        var openFileBehavior: (Uri) -> ParcelFileDescriptor? = { null }

        override fun onCreate(): Boolean = true
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            values?.let { val _ = insertedValues.add(ContentValues(it)) }
            return Uri.withAppendedPath(uri, (nextId++).toString())
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
            val _ = completedUpdates.incrementAndGet()
            return 1
        }
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 1
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? = openFileBehavior(uri)
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null
        override fun getType(uri: Uri): String? = null
    }

    private fun setupFakeImageMediaStore(): FakeImageMediaStoreProvider {
        val info = ProviderInfo().apply { authority = MediaStore.AUTHORITY }
        return Robolectric.buildContentProvider(FakeImageMediaStoreProvider::class.java)
            .create(info)
            .get()
    }

    private fun buildMinimalSdrJpeg(): ByteArray = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(),
        0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
        'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0,
        1, 1, 0, 0, 1, 0, 1, 0, 0,
        0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00,
        0x11, 0x22, 0x33, 0x44,
        0xFF.toByte(), 0xD9.toByte(),
    )

    private fun buildFakeMp4Payload(size: Int): ByteArray = ByteArray(size) { i ->
        when (i) {
            4 -> 'f'.code.toByte()
            5 -> 't'.code.toByte()
            6 -> 'y'.code.toByte()
            7 -> 'p'.code.toByte()
            else -> ((i * 31) and 0xFF).toByte()
        }
    }

    private fun buildSyntheticSingleFrameWebp(payloadBytes: Int): ByteArray {
        val vp8Payload = ByteArray(payloadBytes) { (it and 0xFF).toByte() }
        val paddedPayload = vp8Payload.size + (vp8Payload.size and 1)
        val riffSize = 4 + 8 + paddedPayload
        val out = ByteArrayOutputStream(8 + riffSize)
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeU32Le(out, riffSize)
        out.write("WEBP".toByteArray(Charsets.US_ASCII))
        out.write("VP8 ".toByteArray(Charsets.US_ASCII))
        writeU32Le(out, vp8Payload.size)
        out.write(vp8Payload)
        if ((vp8Payload.size and 1) != 0) out.write(0)
        return out.toByteArray()
    }

    private fun buildSyntheticUltraHdrJpeg(
        secondaryImage: ByteArray,
        littleEndianMpf: Boolean,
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
        val primaryScanTail = byteArrayOf(
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00,
            0x12, 0x34, 0x56, 0x78,
            0xFF.toByte(), 0xD9.toByte(),
        )
        val mpfSegSize = 2 + 2 + 4 + 8 + 2 + 12 + 4 + 32
        val primarySize = 2 + app0.size + xmpSeg.size + mpfSegSize + primaryScanTail.size
        val mpHeaderOffset = 2 + app0.size + xmpSeg.size + 8
        val secondaryRelativeOffset = primarySize - mpHeaderOffset

        val mpfOut = ByteArrayOutputStream()
        mpfOut.write(0xFF)
        mpfOut.write(0xE2)
        val mpfLen = mpfSegSize - 2
        mpfOut.write((mpfLen ushr 8) and 0xFF)
        mpfOut.write(mpfLen and 0xFF)
        mpfOut.write("MPF\u0000".toByteArray(Charsets.US_ASCII))
        fun writeU16(v: Int) {
            if (littleEndianMpf) {
                mpfOut.write(v and 0xFF)
                mpfOut.write((v ushr 8) and 0xFF)
            } else {
                mpfOut.write((v ushr 8) and 0xFF)
                mpfOut.write(v and 0xFF)
            }
        }
        fun writeU32(v: Int) {
            if (littleEndianMpf) {
                mpfOut.write(v and 0xFF)
                mpfOut.write((v ushr 8) and 0xFF)
                mpfOut.write((v ushr 16) and 0xFF)
                mpfOut.write((v ushr 24) and 0xFF)
            } else {
                mpfOut.write((v ushr 24) and 0xFF)
                mpfOut.write((v ushr 16) and 0xFF)
                mpfOut.write((v ushr 8) and 0xFF)
                mpfOut.write(v and 0xFF)
            }
        }
        if (littleEndianMpf) {
            mpfOut.write('I'.code)
            mpfOut.write('I'.code)
        } else {
            mpfOut.write('M'.code)
            mpfOut.write('M'.code)
        }
        writeU16(42)
        writeU32(8) // IFD0 offset
        writeU16(1) // 1 entry (MPEntry)
        writeU16(0xB002)
        writeU16(7) // UNDEFINED
        writeU32(32) // 2 entries * 16 bytes
        writeU32(26) // value offset = 8 + 2 + 12 + 4
        writeU32(0) // next IFD
        // Entry 0 (Primary)
        writeU32(0x030000)
        writeU32(primarySize)
        writeU32(0)
        writeU32(0)
        // Entry 1 (Secondary GainMap)
        writeU32(0x000000)
        writeU32(secondaryImage.size)
        writeU32(secondaryRelativeOffset)
        writeU32(0)

        val out = ByteArrayOutputStream()
        out.write(0xFF)
        out.write(0xD8)
        out.write(app0)
        out.write(xmpSeg)
        out.write(mpfOut.toByteArray())
        out.write(primaryScanTail)
        out.write(secondaryImage)
        return out.toByteArray()
    }

    private fun findMpfSegmentStart(bytes: ByteArray): Int {
        for (i in 2 until bytes.size - 8) {
            if (bytes[i] == 0xFF.toByte() &&
                bytes[i + 1] == 0xE2.toByte() &&
                bytes[i + 4] == 'M'.code.toByte() &&
                bytes[i + 5] == 'P'.code.toByte() &&
                bytes[i + 6] == 'F'.code.toByte() &&
                bytes[i + 7] == 0.toByte()
            ) {
                return i
            }
        }
        return -1
    }

    private fun readMpfPrimarySizeAndSecondaryOffset(
        jpeg: ByteArray,
        mpHeaderOffset: Int,
        littleEndian: Boolean,
    ): Pair<Long, Long> {
        fun readU32(pos: Int): Long = if (littleEndian) {
            (jpeg[pos].toLong() and 0xFF) or
                ((jpeg[pos + 1].toLong() and 0xFF) shl 8) or
                ((jpeg[pos + 2].toLong() and 0xFF) shl 16) or
                ((jpeg[pos + 3].toLong() and 0xFF) shl 24)
        } else {
            ((jpeg[pos].toLong() and 0xFF) shl 24) or
                ((jpeg[pos + 1].toLong() and 0xFF) shl 16) or
                ((jpeg[pos + 2].toLong() and 0xFF) shl 8) or
                (jpeg[pos + 3].toLong() and 0xFF)
        }
        val tablePos = mpHeaderOffset + 26
        val primarySize = readU32(tablePos + 4)
        val secondaryOffset = readU32(tablePos + 16 + 8)
        return primarySize to secondaryOffset
    }

    private fun writeU32Le(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 24) and 0xFF)
    }

    private fun readU16Le(bytes: ByteArray, offset: Int): Int = (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readU24Le(bytes: ByteArray, offset: Int): Int = (bytes[offset].toInt() and 0xFF) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
        ((bytes[offset + 2].toInt() and 0xFF) shl 16)

    private fun readU32Le(bytes: ByteArray, offset: Int): Int = (bytes[offset].toInt() and 0xFF) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
        ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
        ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
