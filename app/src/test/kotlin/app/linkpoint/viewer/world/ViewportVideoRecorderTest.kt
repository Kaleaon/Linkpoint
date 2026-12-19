package app.linkpoint.viewer.world

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.VideoPolicyBlockReason
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ui.resolveVideoRecordingErrorReason
import com.google.android.filament.Camera
import com.google.android.filament.Renderer
import com.google.android.filament.SwapChain
import com.google.android.filament.View
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ViewportVideoRecorderTest {

    private class FakeVideoMediaStoreProvider : ContentProvider() {
        val insertedValues = mutableListOf<ContentValues>()
        val updatedValues = mutableListOf<Pair<Uri, ContentValues>>()
        val deletedUris = mutableListOf<Uri>()
        var nextId: Long = 100L
        var openFileBehavior: (Uri) -> ParcelFileDescriptor? = { null }
        var updateBehavior: ((Uri, ContentValues?) -> Int)? = null

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            values?.let { insertedValues.add(ContentValues(it)) }
            return Uri.withAppendedPath(uri, (nextId++).toString())
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            updateBehavior?.let { return it(uri, values) }
            values?.let { updatedValues.add(uri to ContentValues(it)) }
            return 1
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            deletedUris.add(uri)
            return 1
        }

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor? = openFileBehavior(uri)

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = null
    }

    private fun setupFakeMediaStore(): Pair<Context, FakeVideoMediaStoreProvider> {
        val info = ProviderInfo().apply { authority = MediaStore.AUTHORITY }
        val provider = Robolectric.buildContentProvider(FakeVideoMediaStoreProvider::class.java)
            .create(info)
            .get()
        val appContext = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        return appContext to provider
    }

    // ---- State machine transitions ----

    @Test
    fun stateMachineEnforcesValidLifecycleTransitions() {
        val sm = VideoRecorderStateMachine()
        assertEquals(VideoRecordingState.IDLE, sm.state)

        // Cannot stop or markStarted while IDLE
        assertFalse(sm.beginStop(VideoStopReason.USER_STOPPED))
        assertFalse(sm.markStarted())
        assertFalse(sm.markStopped())

        // IDLE -> STARTING -> RECORDING
        assertTrue(sm.beginStart())
        assertEquals(VideoRecordingState.STARTING, sm.state)
        assertFalse("Double start while STARTING must be rejected", sm.beginStart())

        assertTrue(sm.markStarted())
        assertEquals(VideoRecordingState.RECORDING, sm.state)
        assertFalse("Double start while RECORDING must be rejected", sm.beginStart())

        // RECORDING -> STOPPING -> IDLE
        assertTrue(sm.beginStop(VideoStopReason.USER_STOPPED))
        assertEquals(VideoRecordingState.STOPPING, sm.state)
        assertEquals(VideoStopReason.USER_STOPPED, sm.activeStopReason)
        assertFalse("Double stop while STOPPING must be rejected", sm.beginStop(VideoStopReason.BACKGROUNDED))

        assertTrue(sm.markStopped())
        assertEquals(VideoRecordingState.IDLE, sm.state)
    }

    @Test
    fun stateMachineAllowsBackgroundAndThermalStopAndErrorRecovery() {
        val sm = VideoRecorderStateMachine()
        assertTrue(sm.beginStart())
        assertTrue(sm.markStarted())
        assertTrue(sm.beginStop(VideoStopReason.SEVERE_THERMAL))
        assertEquals(VideoStopReason.SEVERE_THERMAL, sm.activeStopReason)
        assertTrue(sm.markStopped())

        assertTrue(sm.beginStart())
        sm.markFailed("Encoder busy", VideoStopReason.ENCODER_ERROR)
        assertEquals(VideoRecordingState.ERROR, sm.state)
        assertEquals("Encoder busy", sm.lastError)

        // Restarting from ERROR clears previous error and stop reason
        assertTrue(sm.beginStart())
        assertEquals(VideoRecordingState.STARTING, sm.state)
        assertNull(sm.lastError)
        assertNull(sm.activeStopReason)

        // Stopping while still STARTING (e.g. backgrounded mid-init) is allowed
        assertTrue(sm.beginStop(VideoStopReason.BACKGROUNDED))
        assertEquals(VideoStopReason.BACKGROUNDED, sm.activeStopReason)
    }

    // ---- Frame pacing math ----

    @Test
    fun framePacerCaps60HzDisplayTo30Fps() {
        val pacer = VideoFramePacer(targetFps = 30)
        val step60HzNs = 16_666_667L // ~60 Hz
        var nowNs = 1_000_000_000L
        var encoded = 0
        for (i in 0 until 60) {
            if (pacer.shouldEncodeFrame(nowNs)) {
                pacer.recordEncodedFrame(nowNs)
                encoded++
            }
            nowNs += step60HzNs
        }
        assertEquals(30, encoded)
        assertEquals(30, pacer.encodedFrameCount)
    }

    @Test
    fun framePacerCaps90HzAnd120HzDisplaysTo30Fps() {
        val pacer90 = VideoFramePacer(targetFps = 30)
        var now90 = 1_000_000_000L
        for (i in 0 until 90) {
            if (pacer90.shouldEncodeFrame(now90)) {
                pacer90.recordEncodedFrame(now90)
            }
            now90 += 11_111_111L // ~90 Hz
        }
        assertEquals(30, pacer90.encodedFrameCount)

        val pacer120 = VideoFramePacer(targetFps = 30)
        var now120 = 1_000_000_000L
        for (i in 0 until 120) {
            if (pacer120.shouldEncodeFrame(now120)) {
                pacer120.recordEncodedFrame(now120)
            }
            now120 += 8_333_333L // ~120 Hz
        }
        assertEquals(30, pacer120.encodedFrameCount)
    }

    @Test
    fun framePacerRejectsInvalidTimestampsAndComputesDuration() {
        val pacer = VideoFramePacer(targetFps = 30)
        assertFalse(pacer.shouldEncodeFrame(0L))
        assertFalse(pacer.shouldEncodeFrame(-100L))
        assertEquals(0L, pacer.elapsedMs(1_000_000_000L))
        assertEquals(0L, pacer.recordedDurationMs())

        val startNs = 10_000_000_000L
        assertTrue(pacer.shouldEncodeFrame(startNs))
        pacer.recordEncodedFrame(startNs)
        assertFalse("Duplicate timestamp must be skipped", pacer.shouldEncodeFrame(startNs))
        assertFalse("Out-of-order timestamp must be skipped", pacer.shouldEncodeFrame(startNs - 1L))
        assertTrue("Single-frame clip reports at least one frame interval", pacer.recordedDurationMs() >= 33L)

        val secondNs = startNs + 1_500_000_000L
        assertTrue(pacer.shouldEncodeFrame(secondNs))
        pacer.recordEncodedFrame(secondNs)
        assertEquals(1_500L, pacer.elapsedMs(secondNs))
        assertEquals(1_500L, pacer.recordedDurationMs())

        pacer.reset()
        assertEquals(0, pacer.encodedFrameCount)
        assertEquals(0L, pacer.recordedDurationMs())
    }

    // ---- MediaStore metadata formatting & share intent ----

    @Test
    fun formatClipDisplayNameAndDurationLabel() {
        val fixedTime = Instant.parse("2026-12-15T18:30:45Z")
        val withLocation = SnapshotMetadata(
            regionName = "Ahern Plaza / Main",
            x = 128,
            y = 64,
            z = 25,
            includeLocation = true,
            capturedAt = fixedTime,
        )
        val nameWithRegion = ViewportVideoMediaStore.formatClipDisplayName(withLocation, fixedTime)
        assertTrue(nameWithRegion.startsWith("Linkpoint_Ahern_Plaza"))
        assertTrue(nameWithRegion.contains("Main"))
        assertFalse(nameWithRegion.contains("/"))
        assertFalse(nameWithRegion.contains(" "))
        assertTrue(nameWithRegion.endsWith(".mp4"))

        val withoutLocation = withLocation.copy(includeLocation = false)
        val namePrivate = ViewportVideoMediaStore.formatClipDisplayName(withoutLocation, fixedTime)
        assertFalse(namePrivate.contains("Ahern"))
        assertTrue(namePrivate.startsWith("Linkpoint_"))
        assertTrue(namePrivate.endsWith(".mp4"))

        assertEquals("00:00", ViewportVideoMediaStore.formatDurationLabel(0L))
        assertEquals("00:00", ViewportVideoMediaStore.formatDurationLabel(-500L))
        assertEquals("00:05", ViewportVideoMediaStore.formatDurationLabel(5_400L))
        assertEquals("01:05", ViewportVideoMediaStore.formatDurationLabel(65_000L))
        assertEquals("61:01", ViewportVideoMediaStore.formatDurationLabel(3_661_000L))
    }

    @Test
    fun buildVideoContentValuesPopulatesMoviesLinkpointAndRespectsPrivacyFlags() {
        val metadata = SnapshotMetadata(
            regionName = "Sandbox Island",
            parcelName = "Builder Skybox",
            x = 100,
            y = 200,
            z = 500,
            photographerName = "Creator Resident",
            includeLocation = true,
            includePhotographer = true,
            capturedAt = Instant.parse("2026-12-15T18:30:45Z"),
        )
        val values = ViewportVideoMediaStore.buildVideoContentValues(
            displayName = "Linkpoint_Sandbox_Island_20261215_183045.mp4",
            metadata = metadata,
            durationMs = 12_500L,
            resolution = VideoResolution.FHD_1080P,
            sizeBytes = 4_096L,
        )

        assertEquals("Linkpoint_Sandbox_Island_20261215_183045.mp4", values.getAsString(MediaStore.Video.Media.DISPLAY_NAME))
        assertEquals("Linkpoint_Sandbox_Island_20261215_183045", values.getAsString(MediaStore.Video.Media.TITLE))
        assertEquals("video/mp4", values.getAsString(MediaStore.Video.Media.MIME_TYPE))
        assertEquals("${Environment.DIRECTORY_MOVIES}/Linkpoint", values.getAsString(MediaStore.Video.Media.RELATIVE_PATH))
        assertEquals(1, values.getAsInteger(MediaStore.Video.Media.IS_PENDING))
        assertEquals(1920, values.getAsInteger(MediaStore.Video.Media.WIDTH))
        assertEquals(1080, values.getAsInteger(MediaStore.Video.Media.HEIGHT))
        assertEquals(12_500L, values.getAsLong(MediaStore.Video.Media.DURATION))
        assertEquals(4_096L, values.getAsLong(MediaStore.Video.Media.SIZE))
        val desc = values.getAsString(MediaStore.Video.Media.DESCRIPTION)
        assertNotNull(desc)
        assertTrue(desc!!.contains("Builder Skybox — Sandbox Island"))
        assertTrue(desc.contains("https://maps.secondlife.com/secondlife/Sandbox%20Island/100/200/500"))
        assertTrue(desc.contains("Filmed by Creator Resident"))
        assertEquals(
            "https://maps.secondlife.com/secondlife/Sandbox%20Island/100/200/500",
            values.getAsString(MediaStore.Video.Media.TAGS),
        )

        // Private metadata must omit region, parcel, SLURL, and photographer
        val privateValues = ViewportVideoMediaStore.buildVideoContentValues(
            displayName = "Linkpoint_20261215_183045.mp4",
            metadata = metadata.copy(includeLocation = false, includePhotographer = false),
            durationMs = 3_000L,
            resolution = VideoResolution.HD_720P,
        )
        assertNull(privateValues.getAsString(MediaStore.Video.Media.DESCRIPTION))
        assertNull(privateValues.getAsString(MediaStore.Video.Media.TAGS))
        assertEquals(1280, privateValues.getAsInteger(MediaStore.Video.Media.WIDTH))
        assertEquals(720, privateValues.getAsInteger(MediaStore.Video.Media.HEIGHT))
    }

    @Test
    fun buildVideoShareIntentIncludesMp4MimeAndOptionalSlurlCaption() {
        val uri = Uri.parse("content://media/external/video/media/100")
        val metadata = SnapshotMetadata(
            regionName = "Ahern",
            parcelName = "Welcome Hub",
            x = 128,
            y = 128,
            z = 25,
            includeLocation = true,
        )
        val chooser = ViewportVideoMediaStore.buildVideoShareIntent(
            uri = uri,
            metadata = metadata,
            chooserTitle = "Share Video Clip",
        )
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val inner = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)
        assertNotNull(inner)
        assertEquals(Intent.ACTION_SEND, inner!!.action)
        assertEquals("video/mp4", inner.type)
        assertEquals(uri, IntentCompat.getParcelableExtra(inner, Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals(
            SnapshotCapture.buildShareCaption(metadata),
            inner.getStringExtra(Intent.EXTRA_TEXT),
        )
        assertTrue((inner.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
    }

    @Test
    fun saveVideoFileToMediaStoreWritesBytesAndClearsIsPendingOnSuccess() {
        val (context, provider) = setupFakeMediaStore()
        val sourceFile = File.createTempFile("linkpoint_video_src_", ".mp4")
        val destFile = File.createTempFile("linkpoint_video_dst_", ".mp4")
        try {
            val payload = byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
            sourceFile.writeBytes(payload)
            provider.openFileBehavior = {
                ParcelFileDescriptor.open(destFile, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
            }

            val savedUri = ViewportVideoMediaStore.saveVideoFileToMediaStore(
                context = context,
                sourceFile = sourceFile,
                displayName = "Linkpoint_Ahern_20261215.mp4",
                metadata = SnapshotMetadata(regionName = "Ahern", x = 128, y = 128, z = 25),
                durationMs = 4_200L,
                resolution = VideoResolution.HD_720P,
            )

            assertNotNull(savedUri)
            assertArrayEquals(payload, destFile.readBytes())
            assertEquals(1, provider.insertedValues.size)
            assertEquals(1, provider.insertedValues.single().getAsInteger(MediaStore.Video.Media.IS_PENDING))
            assertEquals(1, provider.updatedValues.size)
            assertEquals(0, provider.updatedValues.single().second.getAsInteger(MediaStore.Video.Media.IS_PENDING))
            assertTrue(provider.deletedUris.isEmpty())
        } finally {
            val _ = sourceFile.delete()
            val _ = destFile.delete()
        }
    }

    @Test
    fun saveVideoFileToMediaStoreDeletesPendingRowWhenOutputStreamIsNull() {
        val (context, provider) = setupFakeMediaStore()
        val sourceFile = File.createTempFile("linkpoint_video_null_stream_", ".mp4")
        try {
            sourceFile.writeBytes(byteArrayOf(1, 2, 3, 4))
            provider.openFileBehavior = { null }

            val savedUri = ViewportVideoMediaStore.saveVideoFileToMediaStore(
                context = context,
                sourceFile = sourceFile,
                displayName = "Linkpoint_fail.mp4",
                metadata = null,
                durationMs = 1_000L,
                resolution = VideoResolution.HD_720P,
            )

            assertNull(savedUri)
            assertEquals(1, provider.insertedValues.size)
            assertEquals(1, provider.deletedUris.size)
            assertTrue(provider.updatedValues.isEmpty())
        } finally {
            val _ = sourceFile.delete()
        }
    }

    @Test
    fun stateMachineSupportsDurationStorageAndPolicyStopReasons() {
        val sm = VideoRecorderStateMachine()
        for (reason in listOf(
            VideoStopReason.DURATION_LIMIT,
            VideoStopReason.LOW_STORAGE,
            VideoStopReason.POWER_OR_THERMAL_POLICY,
        )) {
            assertTrue(sm.beginStart())
            assertTrue(sm.markStarted())
            assertTrue(sm.beginStop(reason))
            assertEquals(reason, sm.activeStopReason)
            assertTrue(sm.markStopped())
            assertEquals(VideoRecordingState.IDLE, sm.state)
        }
    }

    @Test
    fun policyEnumMappingsPreserveResolutionThermalBudgetAndStopReasons() {
        assertEquals(VideoResolution.HD_720P, VideoResolution.HD_720P.toPolicyCap().toVideoResolution())
        assertEquals(VideoResolution.FHD_1080P, VideoResolution.FHD_1080P.toPolicyCap().toVideoResolution())
        assertEquals(
            VideoStopReason.DURATION_LIMIT,
            app.linkpoint.core.scene.VideoPolicyStopTrigger.DURATION_LIMIT.toVideoStopReason(),
        )
        assertEquals(
            VideoStopReason.LOW_STORAGE,
            app.linkpoint.core.scene.VideoPolicyStopTrigger.LOW_STORAGE.toVideoStopReason(),
        )
        assertEquals(
            VideoStopReason.POWER_OR_THERMAL_POLICY,
            app.linkpoint.core.scene.VideoPolicyStopTrigger.POWER_OR_THERMAL_POLICY.toVideoStopReason(),
        )
        assertEquals(
            VideoStopReason.LOW_STORAGE,
            app.linkpoint.core.scene.VideoPolicyBlockReason.INSUFFICIENT_STORAGE.toVideoStopReason(),
        )
        assertEquals(
            VideoStopReason.POWER_OR_THERMAL_POLICY,
            app.linkpoint.core.scene.VideoPolicyBlockReason.BATTERY_SAVER.toVideoStopReason(),
        )
        assertEquals(
            app.linkpoint.core.scene.VideoThermalLevel.ELEVATED,
            ThermalPressure.ELEVATED.toVideoThermalLevel(),
        )
        assertEquals(
            app.linkpoint.core.scene.VideoBudgetTier.BALANCED,
            app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor.BudgetTier.BALANCED.toVideoBudgetTier(),
        )
    }

    // ---- EOS drain, teardown timeout, and worker fault recovery ----

    private class FakeCodecHandle(
        private val onDequeue: (MediaCodec.BufferInfo) -> Int,
        private val onGetOutputBuffer: (Int) -> ByteBuffer? = { ByteBuffer.wrap(byteArrayOf(0x01, 0x02, 0x03, 0x04)) },
        private val onSignalEos: () -> Unit = {},
    ) : VideoCodecHandle {
        val dequeueCalls = AtomicInteger(0)
        val signalEosCalls = AtomicInteger(0)
        val stopCalls = AtomicInteger(0)
        val releaseCalls = AtomicInteger(0)

        override val outputFormat: MediaFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1280, 720)

        override fun dequeueOutputBuffer(
            bufferInfo: MediaCodec.BufferInfo,
            timeoutUs: Long,
        ): Int {
            val _ = dequeueCalls.incrementAndGet()
            return onDequeue(bufferInfo)
        }

        override fun getOutputBuffer(index: Int): ByteBuffer? = onGetOutputBuffer(index)

        override fun releaseOutputBuffer(
            index: Int,
            render: Boolean,
        ) = Unit

        override fun signalEndOfInputStream() {
            val _ = signalEosCalls.incrementAndGet()
            onSignalEos()
        }

        override fun stop() {
            val _ = stopCalls.incrementAndGet()
        }

        override fun release() {
            val _ = releaseCalls.incrementAndGet()
        }
    }

    private class FakeSurfaceHandle : VideoSurfaceHandle {
        val releaseCalls = AtomicInteger(0)

        override fun release() {
            val _ = releaseCalls.incrementAndGet()
        }
    }

    private class FakeMuxerHandle(
        private val tempFile: File,
        private val onAddTrack: (MediaFormat) -> Int = { 0 },
        private val onStart: () -> Unit = {},
        private val onWriteSample: (Int, ByteBuffer, MediaCodec.BufferInfo) -> Unit = { _, buf, _ ->
            val bytes = ByteArray(buf.remaining())
            buf.get(bytes)
            tempFile.appendBytes(bytes)
        },
    ) : VideoMuxerHandle {
        val startCalls = AtomicInteger(0)
        val writeCalls = AtomicInteger(0)
        val stopCalls = AtomicInteger(0)
        val releaseCalls = AtomicInteger(0)

        override fun addTrack(format: MediaFormat): Int = onAddTrack(format)

        override fun start() {
            val _ = startCalls.incrementAndGet()
            onStart()
        }

        override fun writeSampleData(
            trackIndex: Int,
            byteBuf: ByteBuffer,
            bufferInfo: MediaCodec.BufferInfo,
        ) {
            val _ = writeCalls.incrementAndGet()
            onWriteSample(trackIndex, byteBuf, bufferInfo)
        }

        override fun stop() {
            val _ = stopCalls.incrementAndGet()
        }

        override fun release() {
            val _ = releaseCalls.incrementAndGet()
        }
    }

    private class FakeSwapChainHandle(
        private val onRenderFrame: (() -> Boolean)? = null,
    ) : VideoSwapChainHandle {
        val destroyCalls = AtomicInteger(0)
        val lastDestroyThread = AtomicReference<Thread?>(null)

        override val filamentSwapChain: SwapChain? = null

        override fun renderFrame(
            renderer: Renderer?,
            view: View?,
            camera: Camera?,
            fovDegrees: Float,
            displayWidth: Int,
            displayHeight: Int,
            displayAspect: Double,
            near: Float,
            far: Float,
            frameTimeNanos: Long,
            resolution: VideoResolution,
        ): Boolean = onRenderFrame?.invoke() ?: false

        override fun destroy(flushAfter: Boolean) {
            val _ = destroyCalls.incrementAndGet()
            lastDestroyThread.set(Thread.currentThread())
        }
    }

    private fun newTestWorker() = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "LinkpointVideoEncoderTest").apply { isDaemon = true }
    }

    @Test
    fun destroyWaitTimeoutExceedsEosDrainTimeout() {
        assertTrue(
            "DESTROY_WAIT_TIMEOUT_MS (${ViewportVideoRecorder.DESTROY_WAIT_TIMEOUT_MS}) must exceed " +
                "EOS_DRAIN_TIMEOUT_MS (${ViewportVideoRecorder.EOS_DRAIN_TIMEOUT_MS})",
            ViewportVideoRecorder.DESTROY_WAIT_TIMEOUT_MS > ViewportVideoRecorder.EOS_DRAIN_TIMEOUT_MS,
        )
    }

    @Test
    fun stopSkipsSecondEosDrainWhenDrainLoopAlreadyObservedEos() {
        val (context, provider) = setupFakeMediaStore()
        val destFile = File.createTempFile("linkpoint_video_eos_skip_dst_", ".mp4")
        provider.openFileBehavior = {
            ParcelFileDescriptor.open(destFile, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
        }

        val eosSignaled = CountDownLatch(1)
        val step = AtomicInteger(0)
        val tempFile = File.createTempFile("linkpoint_video_eos_skip_src_", ".mp4")
        val surface = FakeSurfaceHandle()
        val swapChain = FakeSwapChainHandle()
        val muxer = FakeMuxerHandle(tempFile)
        val codec = FakeCodecHandle(
            onSignalEos = { eosSignaled.countDown() },
            onDequeue = { info ->
                when (step.getAndIncrement()) {
                    0 -> MediaCodec.INFO_OUTPUT_FORMAT_CHANGED

                    1 -> {
                        info.set(0, 4, 1_000L, 0)
                        0
                    }

                    2 -> {
                        assertTrue("Expected stop() to signal EOS", eosSignaled.await(5, TimeUnit.SECONDS))
                        info.set(0, 0, 2_000L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        1
                    }

                    else -> throw AssertionError("finalizeRecordingOnWorker must not invoke second EOS drain")
                }
            },
        )
        val worker = newTestWorker()
        val recorder = ViewportVideoRecorder(
            context = context,
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = VideoEncoderSession(codec, surface, swapChain, muxer, tempFile)
            },
            worker = worker,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
        )

        try {
            assertTrue(recorder.start(VideoResolution.HD_720P))
            recorder.recordEncodedFrameForTest(1_000_000_000L)
            recorder.stop(VideoStopReason.USER_STOPPED)
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)

            assertEquals(3, codec.dequeueCalls.get())
            assertEquals(1, codec.stopCalls.get())
            assertEquals(1, codec.releaseCalls.get())
            assertEquals(1, surface.releaseCalls.get())
            assertEquals(1, muxer.stopCalls.get())
            assertEquals(1, muxer.releaseCalls.get())
            assertEquals(1, swapChain.destroyCalls.get())
            assertEquals(Thread.currentThread(), swapChain.lastDestroyThread.get())
            assertFalse(tempFile.exists())

            val snapshot = recorder.state.value
            assertEquals(VideoRecordingState.IDLE, snapshot.state)
            assertEquals(VideoStopReason.USER_STOPPED, snapshot.lastStopReason)
            assertNotNull(snapshot.lastSavedClip)
            assertNull(snapshot.errorMessage)
            assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03, 0x04), destFile.readBytes())
        } finally {
            recorder.destroy()
            val _ = tempFile.delete()
            val _ = destFile.delete()
        }
    }

    @Test
    fun stopRunsRemainingEosDrainWhenDrainLoopExitsOnTryAgainLater() {
        val (context, provider) = setupFakeMediaStore()
        val destFile = File.createTempFile("linkpoint_video_remaining_eos_dst_", ".mp4")
        provider.openFileBehavior = {
            ParcelFileDescriptor.open(destFile, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
        }

        val eosSignaled = CountDownLatch(1)
        val step = AtomicInteger(0)
        val tempFile = File.createTempFile("linkpoint_video_remaining_eos_src_", ".mp4")
        val surface = FakeSurfaceHandle()
        val swapChain = FakeSwapChainHandle()
        val muxer = FakeMuxerHandle(tempFile)
        val codec = FakeCodecHandle(
            onSignalEos = { eosSignaled.countDown() },
            onDequeue = { info ->
                when (step.getAndIncrement()) {
                    0 -> MediaCodec.INFO_OUTPUT_FORMAT_CHANGED

                    1 -> {
                        // Wait until stop() sets drainShouldStop so drainEncoderLoop exits on INFO_TRY_AGAIN_LATER.
                        assertTrue(eosSignaled.await(5, TimeUnit.SECONDS))
                        MediaCodec.INFO_TRY_AGAIN_LATER
                    }

                    2 -> {
                        // Returned during drainRemainingUntilEos: deliver final sample + EOS.
                        info.set(0, 4, 2_000L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        0
                    }

                    else -> MediaCodec.INFO_TRY_AGAIN_LATER
                }
            },
        )
        val worker = newTestWorker()
        val recorder = ViewportVideoRecorder(
            context = context,
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = VideoEncoderSession(codec, surface, swapChain, muxer, tempFile)
            },
            worker = worker,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
        )

        try {
            assertTrue(recorder.start(VideoResolution.HD_720P))
            recorder.recordEncodedFrameForTest(1_000_000_000L)
            recorder.stop(VideoStopReason.USER_STOPPED)
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)

            assertEquals(3, codec.dequeueCalls.get())
            assertEquals(1, muxer.writeCalls.get())
            assertEquals(VideoRecordingState.IDLE, recorder.state.value.state)
            assertNotNull(recorder.state.value.lastSavedClip)
            assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03, 0x04), destFile.readBytes())
        } finally {
            recorder.destroy()
            val _ = tempFile.delete()
            val _ = destFile.delete()
        }
    }

    @Test
    fun destroyCompletesClipFinalizationAndReturnsWhenWorkerTerminates() {
        val (context, provider) = setupFakeMediaStore()
        val destFile = File.createTempFile("linkpoint_video_destroy_dst_", ".mp4")
        provider.openFileBehavior = {
            ParcelFileDescriptor.open(destFile, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
        }

        val eosSignaled = CountDownLatch(1)
        val step = AtomicInteger(0)
        val tempFile = File.createTempFile("linkpoint_video_destroy_src_", ".mp4")
        val surface = FakeSurfaceHandle()
        val swapChain = FakeSwapChainHandle()
        val muxer = FakeMuxerHandle(tempFile)
        val codec = FakeCodecHandle(
            onSignalEos = { eosSignaled.countDown() },
            onDequeue = { info ->
                when (step.getAndIncrement()) {
                    0 -> MediaCodec.INFO_OUTPUT_FORMAT_CHANGED

                    1 -> {
                        info.set(0, 4, 1_000L, 0)
                        0
                    }

                    2 -> {
                        assertTrue(eosSignaled.await(5, TimeUnit.SECONDS))
                        info.set(0, 0, 2_000L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        1
                    }

                    else -> MediaCodec.INFO_TRY_AGAIN_LATER
                }
            },
        )
        val worker = newTestWorker()
        val recorder = ViewportVideoRecorder(
            context = context,
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = VideoEncoderSession(codec, surface, swapChain, muxer, tempFile)
            },
            worker = worker,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
        )

        try {
            assertTrue(recorder.start(VideoResolution.HD_720P))
            recorder.recordEncodedFrameForTest(1_000_000_000L)
            recorder.destroy()

            assertTrue(worker.isTerminated)
            assertEquals(VideoRecordingState.IDLE, recorder.state.value.state)
            assertEquals(VideoStopReason.RENDERER_DESTROYED, recorder.state.value.lastStopReason)
            assertNotNull(recorder.state.value.lastSavedClip)
            assertEquals(1, swapChain.destroyCalls.get())
            assertEquals(Thread.currentThread(), swapChain.lastDestroyThread.get())
        } finally {
            val _ = tempFile.delete()
            val _ = destFile.delete()
        }
    }

    @Test
    fun workerExceptionTransitionsToErrorReleasesWorkerHandlesOnceAndCleansSwapChainOnFilamentThread() {
        val (context, _) = setupFakeMediaStore()
        val tempFile = File.createTempFile("linkpoint_video_fault_src_", ".mp4")
        tempFile.writeBytes(byteArrayOf(0x01, 0x02))
        val surface = FakeSurfaceHandle()
        val swapChain = FakeSwapChainHandle()
        val muxer = FakeMuxerHandle(
            tempFile = tempFile,
            onWriteSample = { _, _, _ -> throw IllegalStateException("Simulated muxer write failure") },
        )
        val step = AtomicInteger(0)
        val codec = FakeCodecHandle(
            onDequeue = { info ->
                when (step.getAndIncrement()) {
                    0 -> MediaCodec.INFO_OUTPUT_FORMAT_CHANGED

                    else -> {
                        info.set(0, 4, 1_000L, 0)
                        0
                    }
                }
            },
        )
        val worker = newTestWorker()
        val recorder = ViewportVideoRecorder(
            context = context,
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = VideoEncoderSession(codec, surface, swapChain, muxer, tempFile)
            },
            worker = worker,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
        )

        try {
            assertTrue(recorder.start(VideoResolution.HD_720P))
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)

            val faultState = recorder.state.value
            assertEquals(VideoRecordingState.ERROR, faultState.state)
            assertEquals(VideoStopReason.ENCODER_ERROR, faultState.lastStopReason)
            assertEquals("Simulated muxer write failure", faultState.errorMessage)
            assertEquals(1, codec.stopCalls.get())
            assertEquals(1, codec.releaseCalls.get())
            assertEquals(1, surface.releaseCalls.get())
            assertEquals(1, muxer.stopCalls.get())
            assertEquals(1, muxer.releaseCalls.get())
            assertFalse("Temp file must be deleted after worker fault", tempFile.exists())
            assertEquals("SwapChain must not be destroyed on worker thread", 0, swapChain.destroyCalls.get())

            // Calling stop() on the Filament thread while already in ERROR must still destroy the lingering SwapChain.
            recorder.stop(VideoStopReason.USER_STOPPED)
            assertEquals(1, swapChain.destroyCalls.get())
            assertEquals(Thread.currentThread(), swapChain.lastDestroyThread.get())
            assertEquals(1, codec.releaseCalls.get())
            assertEquals(1, surface.releaseCalls.get())
            assertEquals(1, muxer.releaseCalls.get())
            assertEquals(VideoRecordingState.ERROR, recorder.state.value.state)
        } finally {
            recorder.destroy()
            val _ = tempFile.delete()
        }
    }

    @Test
    fun startAndDestroyCleanLingeringSwapChainAfterWorkerFault() {
        val (context, _) = setupFakeMediaStore()
        val firstTempFile = File.createTempFile("linkpoint_video_fault_restart_1_", ".mp4")
        val secondTempFile = File.createTempFile("linkpoint_video_fault_restart_2_", ".mp4")
        val firstSwapChain = FakeSwapChainHandle()
        val secondSwapChain = FakeSwapChainHandle()
        val sessionIndex = AtomicInteger(0)

        val worker = newTestWorker()
        val recorder = ViewportVideoRecorder(
            context = context,
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = if (sessionIndex.getAndIncrement() == 0) {
                    VideoEncoderSession(
                        codec = FakeCodecHandle(
                            onDequeue = { throw IllegalStateException("Session 1 codec fault") },
                        ),
                        surface = FakeSurfaceHandle(),
                        swapChain = firstSwapChain,
                        muxer = FakeMuxerHandle(firstTempFile),
                        tempFile = firstTempFile,
                    )
                } else {
                    VideoEncoderSession(
                        codec = FakeCodecHandle(
                            onDequeue = { throw IllegalStateException("Session 2 codec fault") },
                        ),
                        surface = FakeSurfaceHandle(),
                        swapChain = secondSwapChain,
                        muxer = FakeMuxerHandle(secondTempFile),
                        tempFile = secondTempFile,
                    )
                }
            },
            worker = worker,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
        )

        try {
            assertTrue(recorder.start(VideoResolution.HD_720P))
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(VideoRecordingState.ERROR, recorder.state.value.state)
            assertEquals(0, firstSwapChain.destroyCalls.get())

            // Starting a new session from ERROR must destroy the lingering SwapChain on the Filament thread.
            assertTrue(recorder.start(VideoResolution.HD_720P))
            assertEquals(1, firstSwapChain.destroyCalls.get())
            assertEquals(Thread.currentThread(), firstSwapChain.lastDestroyThread.get())

            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(VideoRecordingState.ERROR, recorder.state.value.state)
            assertEquals(0, secondSwapChain.destroyCalls.get())

            // Calling destroy() from ERROR must destroy the lingering SwapChain on the Filament thread.
            recorder.destroy()
            assertEquals(1, secondSwapChain.destroyCalls.get())
            assertEquals(Thread.currentThread(), secondSwapChain.lastDestroyThread.get())
        } finally {
            val _ = firstTempFile.delete()
            val _ = secondTempFile.delete()
        }
    }

    @Test
    fun workerFaultRacingWithStopReleasesHandlesOnceAndEndsInError() {
        val (context, _) = setupFakeMediaStore()
        val tempFile = File.createTempFile("linkpoint_video_race_src_", ".mp4")
        val surface = FakeSurfaceHandle()
        val swapChain = FakeSwapChainHandle()
        val muxer = FakeMuxerHandle(tempFile)

        val workerEnteredDequeue = CountDownLatch(1)
        val allowWorkerFault = CountDownLatch(1)
        val codec = FakeCodecHandle(
            onDequeue = {
                workerEnteredDequeue.countDown()
                assertTrue(allowWorkerFault.await(5, TimeUnit.SECONDS))
                throw IllegalStateException("Race fault during stop")
            },
        )
        val worker = newTestWorker()
        val recorder = ViewportVideoRecorder(
            context = context,
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = VideoEncoderSession(codec, surface, swapChain, muxer, tempFile)
            },
            worker = worker,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
        )

        try {
            assertTrue(recorder.start(VideoResolution.HD_720P))
            assertTrue(workerEnteredDequeue.await(5, TimeUnit.SECONDS))

            // Filament thread calls stop() while drainEncoderLoop is blocked in dequeueOutputBuffer.
            recorder.stop(VideoStopReason.USER_STOPPED)
            assertEquals(1, swapChain.destroyCalls.get())
            assertEquals(Thread.currentThread(), swapChain.lastDestroyThread.get())

            // Now let drainEncoderLoop throw; finalizeRecordingOnWorker runs immediately after on the same worker.
            allowWorkerFault.countDown()
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)

            assertEquals(1, codec.stopCalls.get())
            assertEquals(1, codec.releaseCalls.get())
            assertEquals(1, surface.releaseCalls.get())
            assertEquals(1, muxer.releaseCalls.get())
            assertFalse(tempFile.exists())
            assertEquals(VideoRecordingState.ERROR, recorder.state.value.state)
            assertEquals(VideoStopReason.ENCODER_ERROR, recorder.state.value.lastStopReason)
            assertEquals("Race fault during stop", recorder.state.value.errorMessage)
        } finally {
            recorder.destroy()
            val _ = tempFile.delete()
        }
    }

    @Test
    fun workerExceptionInDrainRemainingUntilEosTransitionsToError() {
        val (context, _) = setupFakeMediaStore()
        val tempFile = File.createTempFile("linkpoint_video_remaining_fault_src_", ".mp4")
        val surface = FakeSurfaceHandle()
        val swapChain = FakeSwapChainHandle()
        val eosSignaled = CountDownLatch(1)
        val step = AtomicInteger(0)
        val muxer = FakeMuxerHandle(
            tempFile = tempFile,
            onWriteSample = { _, _, _ -> throw IllegalStateException("Muxer failed during final EOS drain") },
        )
        val codec = FakeCodecHandle(
            onSignalEos = { eosSignaled.countDown() },
            onDequeue = { info ->
                when (step.getAndIncrement()) {
                    0 -> MediaCodec.INFO_OUTPUT_FORMAT_CHANGED

                    1 -> {
                        assertTrue(eosSignaled.await(5, TimeUnit.SECONDS))
                        MediaCodec.INFO_TRY_AGAIN_LATER
                    }

                    else -> {
                        info.set(0, 4, 2_000L, 0)
                        0
                    }
                }
            },
        )
        val worker = newTestWorker()
        val recorder = ViewportVideoRecorder(
            context = context,
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = VideoEncoderSession(codec, surface, swapChain, muxer, tempFile)
            },
            worker = worker,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
        )

        try {
            assertTrue(recorder.start(VideoResolution.HD_720P))
            recorder.recordEncodedFrameForTest(1_000_000_000L)
            recorder.stop(VideoStopReason.USER_STOPPED)
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)

            assertEquals(1, codec.stopCalls.get())
            assertEquals(1, codec.releaseCalls.get())
            assertEquals(1, surface.releaseCalls.get())
            assertEquals(1, muxer.stopCalls.get())
            assertEquals(1, muxer.releaseCalls.get())
            assertFalse(tempFile.exists())
            assertEquals(VideoRecordingState.ERROR, recorder.state.value.state)
            assertEquals(VideoStopReason.ENCODER_ERROR, recorder.state.value.lastStopReason)
            assertEquals("Muxer failed during final EOS drain", recorder.state.value.errorMessage)
        } finally {
            recorder.destroy()
            val _ = tempFile.delete()
        }
    }

    // ---- Tier caps, storage preflight, duration/size auto-stop, and orphan cleanup ----

    @Test
    fun videoResolutionTierHelpersClampConstrainedAndPreserveStandardAndHighEnd() {
        assertEquals(listOf(VideoResolution.SD_480P), VideoResolution.allowedForTier(DeviceTier.CONSTRAINED))
        assertEquals(VideoResolution.SD_480P, VideoResolution.clampForTier(VideoResolution.FHD_1080P, DeviceTier.CONSTRAINED))
        assertEquals(VideoResolution.SD_480P, VideoResolution.clampForTier(VideoResolution.HD_720P, DeviceTier.CONSTRAINED))
        assertEquals(VideoResolution.SD_480P, VideoResolution.defaultForTier(DeviceTier.CONSTRAINED))

        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            assertTrue(VideoResolution.allowedForTier(tier).contains(VideoResolution.FHD_1080P))
            assertEquals(VideoResolution.FHD_1080P, VideoResolution.clampForTier(VideoResolution.FHD_1080P, tier))
            assertEquals(VideoResolution.HD_720P, VideoResolution.defaultForTier(tier))
        }
    }

    @Test
    fun startRejectsWhenFreeDiskSpaceIsBelowReserveWithoutCreatingTempFile() {
        val (context, _) = setupFakeMediaStore()
        val _ = ViewportVideoRecorder.cleanupOrphanClips(context.cacheDir)
        var sessionCreated = false
        val recorder = ViewportVideoRecorder(
            context = context,
            deviceTier = DeviceTier.CONSTRAINED,
            minFreeDiskBytes = 256L * 1024L * 1024L,
            freeDiskBytesProvider = { 32L * 1024L * 1024L },
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession {
                    sessionCreated = true
                    error("Session must not be created when storage is below reserve")
                }
            },
        )
        try {
            val started = recorder.start(VideoResolution.FHD_1080P)
            assertFalse(started)
            assertFalse(sessionCreated)
            val snap = recorder.state.value
            assertEquals(VideoRecordingState.ERROR, snap.state)
            assertEquals(VideoStopReason.LOW_STORAGE, snap.lastStopReason)
            assertEquals(VideoResolution.SD_480P, snap.resolution)
            assertNotNull(snap.errorMessage)
            assertTrue(snap.errorMessage!!.contains("256 MB"))
            val leftover = context.cacheDir.listFiles().orEmpty()
                .filter { it.name.startsWith(ViewportVideoRecorder.TEMP_CLIP_PREFIX) }
            assertTrue("No temp clip file may be created on preflight failure", leftover.isEmpty())
        } finally {
            recorder.destroy()
        }
    }

    @Test
    fun durationCapTriggersCleanAutoStopFinalizesMp4AndClampsConstrainedResolution() = runBlocking {
        val (context, provider) = setupFakeMediaStore()
        val destFile = File.createTempFile("linkpoint_video_dur_dst_", ".mp4")
        val payload = byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        provider.openFileBehavior = {
            ParcelFileDescriptor.open(destFile, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
        }

        val capturedResolution = AtomicReference<VideoResolution?>(null)
        val capturedFps = AtomicReference<Int?>(null)
        val createdTempFile = AtomicReference<File?>(null)
        val eosSignaled = CountDownLatch(1)
        val step = AtomicInteger(0)

        val recorder = ViewportVideoRecorder(
            context = context,
            deviceTier = DeviceTier.CONSTRAINED,
            maxDurationMs = 1_000L,
            minFreeDiskBytes = 1L,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession {
                    capturedResolution.set(resolution)
                    capturedFps.set(targetFps)
                    val tempFile = File.createTempFile(
                        ViewportVideoRecorder.TEMP_CLIP_PREFIX,
                        ViewportVideoRecorder.TEMP_CLIP_SUFFIX,
                        cacheDir,
                    )
                    createdTempFile.set(tempFile)
                    val codec = FakeCodecHandle(
                        onSignalEos = { eosSignaled.countDown() },
                        onGetOutputBuffer = { ByteBuffer.wrap(payload.copyOf()) },
                        onDequeue = { info ->
                            when (step.getAndIncrement()) {
                                0 -> MediaCodec.INFO_OUTPUT_FORMAT_CHANGED

                                1 -> {
                                    info.set(0, payload.size, 1_000L, 0)
                                    0
                                }

                                2 -> {
                                    assertTrue(eosSignaled.await(5, TimeUnit.SECONDS))
                                    info.set(0, 0, 2_000L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    1
                                }

                                else -> MediaCodec.INFO_TRY_AGAIN_LATER
                            }
                        },
                    )
                    return VideoEncoderSession(
                        codec = codec,
                        surface = FakeSurfaceHandle(),
                        swapChain = FakeSwapChainHandle(onRenderFrame = { true }),
                        muxer = FakeMuxerHandle(tempFile),
                        tempFile = tempFile,
                    )
                }
            },
        )
        try {
            assertTrue(recorder.start(VideoResolution.FHD_1080P))
            assertEquals(VideoResolution.SD_480P, capturedResolution.get())
            assertEquals(24, capturedFps.get())

            val t0 = 10_000_000_000L
            assertTrue(
                recorder.renderFrameIfDue(null, null, null, 60f, 1280, 720, 16.0 / 9.0, 0.1f, 500f, t0),
            )
            // Advance past maxDurationMs (1000 ms) -> triggers clean auto-stop
            val _ = recorder.renderFrameIfDue(
                null,
                null,
                null,
                60f,
                1280,
                720,
                16.0 / 9.0,
                0.1f,
                500f,
                t0 + 1_200_000_000L,
            )

            val finalState = withTimeout(5_000L) {
                recorder.state.first { it.state == VideoRecordingState.IDLE && it.lastStopReason == VideoStopReason.MAX_DURATION_REACHED }
            }
            assertNotNull(finalState.lastSavedClip)
            assertEquals(VideoResolution.SD_480P, finalState.lastSavedClip!!.resolution)
            assertArrayEquals(payload, destFile.readBytes())
            assertFalse("Temp clip file must be deleted after finalization", createdTempFile.get()!!.exists())
        } finally {
            eosSignaled.countDown()
            recorder.destroy()
            val _ = destFile.delete()
        }
    }

    @Test
    fun fileSizeCapTriggersCleanAutoStopAndFinalizesMp4() = runBlocking {
        val (context, provider) = setupFakeMediaStore()
        val destFile = File.createTempFile("linkpoint_video_size_dst_", ".mp4")
        val payload = ByteArray(1024) { idx -> (idx and 0xFF).toByte() }
        provider.openFileBehavior = {
            ParcelFileDescriptor.open(destFile, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
        }

        val frameEncodedLatch = CountDownLatch(1)
        val createdTempFile = AtomicReference<File?>(null)
        val step = AtomicInteger(0)
        val recorder = ViewportVideoRecorder(
            context = context,
            deviceTier = DeviceTier.STANDARD,
            maxDurationMs = 60_000L,
            maxTempFileBytes = 512L,
            minFreeDiskBytes = 1L,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
            dispatchAutoStop = { action -> action() },
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession {
                    val tempFile = File.createTempFile(
                        ViewportVideoRecorder.TEMP_CLIP_PREFIX,
                        ViewportVideoRecorder.TEMP_CLIP_SUFFIX,
                        cacheDir,
                    )
                    createdTempFile.set(tempFile)
                    val codec = FakeCodecHandle(
                        onGetOutputBuffer = { ByteBuffer.wrap(payload.copyOf()) },
                        onDequeue = { info ->
                            when (step.getAndIncrement()) {
                                0 -> {
                                    assertTrue(frameEncodedLatch.await(5, TimeUnit.SECONDS))
                                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
                                }

                                1 -> {
                                    info.set(0, payload.size, 1_000L, 0)
                                    0
                                }

                                2 -> MediaCodec.INFO_TRY_AGAIN_LATER

                                else -> {
                                    info.set(0, 0, 2_000L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    1
                                }
                            }
                        },
                    )
                    return VideoEncoderSession(
                        codec = codec,
                        surface = FakeSurfaceHandle(),
                        swapChain = FakeSwapChainHandle(onRenderFrame = { true }),
                        muxer = FakeMuxerHandle(tempFile),
                        tempFile = tempFile,
                    )
                }
            },
        )
        try {
            assertTrue(recorder.start(VideoResolution.HD_720P))
            assertTrue(
                recorder.renderFrameIfDue(null, null, null, 60f, 1280, 720, 16.0 / 9.0, 0.1f, 500f, 5_000_000_000L),
            )
            frameEncodedLatch.countDown()

            val finalState = withTimeout(5_000L) {
                recorder.state.first { it.state == VideoRecordingState.IDLE && it.lastStopReason == VideoStopReason.MAX_FILE_SIZE_REACHED }
            }
            assertNotNull(finalState.lastSavedClip)
            assertArrayEquals(payload, destFile.readBytes())
            assertFalse("Temp clip file must be deleted after finalization", createdTempFile.get()!!.exists())
        } finally {
            frameEncodedLatch.countDown()
            recorder.destroy()
            val _ = destFile.delete()
        }
    }

    @Test
    fun cleanupOrphanClipsDeletesStaleTempClipsWhilePreservingActiveAndUnrelatedFiles() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "linkpoint_orphan_test_${System.nanoTime()}")
        assertTrue(tempDir.mkdirs())
        val stale1 = File(tempDir, "linkpoint_clip_old1.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val stale2 = File(tempDir, "linkpoint_clip_old2.mp4").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val activeTracked = File(tempDir, "linkpoint_clip_active_tracked.mp4").apply { writeBytes(byteArrayOf(7, 8, 9)) }
        val activeExplicit = File(tempDir, "linkpoint_clip_active_explicit.mp4").apply { writeBytes(byteArrayOf(10, 11)) }
        val unrelatedMp4 = File(tempDir, "other_video.mp4").apply { writeBytes(byteArrayOf(12, 13)) }
        val unrelatedFile = File(tempDir, "linkpoint_clip_notes.txt").apply { writeText("keep") }

        ViewportVideoRecorder.registerActiveTempFile(activeTracked)
        try {
            val deleted = ViewportVideoRecorder.cleanupOrphanClips(
                cacheDir = tempDir,
                activeFilePath = activeExplicit.absolutePath,
            )
            assertEquals(2, deleted)
            assertFalse(stale1.exists())
            assertFalse(stale2.exists())
            assertTrue("Actively recording tracked file must not be deleted", activeTracked.exists())
            assertTrue("Explicitly active file must not be deleted", activeExplicit.exists())
            assertTrue("Unrelated MP4 must not be deleted", unrelatedMp4.exists())
            assertTrue("Unrelated cache file must not be deleted", unrelatedFile.exists())
        } finally {
            ViewportVideoRecorder.unregisterActiveTempFile(activeTracked)
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test
    fun startTracksActiveResolutionAndBitrateAndClearsPreviousBlockReason() {
        val (context, _) = setupFakeMediaStore()
        val tempFile = File.createTempFile("linkpoint_video_active_caps_", ".mp4")
        val sharedState = MutableStateFlow(
            VideoRecordingSnapshot(
                state = VideoRecordingState.ERROR,
                resolution = VideoResolution.HD_720P,
                lastStopReason = VideoStopReason.POWER_OR_THERMAL_POLICY,
                lastBlockReason = VideoPolicyBlockReason.BATTERY_SAVER,
                errorMessage = VideoPolicyBlockReason.BATTERY_SAVER.statusMessage,
            ),
        )
        val worker = newTestWorker()
        val recorder = ViewportVideoRecorder(
            context = context,
            deviceTier = DeviceTier.STANDARD,
            _state = sharedState,
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = VideoEncoderSession(
                    codec = FakeCodecHandle(onDequeue = { MediaCodec.INFO_TRY_AGAIN_LATER }),
                    surface = FakeSurfaceHandle(),
                    swapChain = FakeSwapChainHandle(),
                    muxer = FakeMuxerHandle(tempFile),
                    tempFile = tempFile,
                )
            },
            worker = worker,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
        )

        try {
            assertEquals(VideoPolicyBlockReason.BATTERY_SAVER, recorder.state.value.lastBlockReason)

            assertTrue(
                recorder.start(
                    resolution = VideoResolution.FHD_1080P,
                    bitrateBps = 4_000_000,
                ),
            )
            assertEquals(VideoResolution.FHD_1080P, recorder.activeResolution)
            assertEquals(4_000_000, recorder.activeBitrateBps)
            assertEquals(VideoRecordingState.RECORDING, recorder.state.value.state)
            assertNull(
                "Starting a recording must clear any prior policy block reason",
                recorder.state.value.lastBlockReason,
            )
            assertNull(recorder.state.value.lastStopReason)
            assertNull(recorder.state.value.errorMessage)
        } finally {
            recorder.destroy()
            val _ = tempFile.delete()
        }
    }

    @Test
    fun resolveVideoRecordingErrorReasonLocalizesBlockReasonsAndFallsBackCleanly() {
        val context = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val expectedBlockStrings = mapOf(
            VideoPolicyBlockReason.CONSTRAINED_DEVICE to R.string.phototools_video_block_constrained_device,
            VideoPolicyBlockReason.LOW_GRAPHICS_PRESET to R.string.phototools_video_block_low_graphics_preset,
            VideoPolicyBlockReason.BATTERY_SAVER to R.string.phototools_video_block_battery_saver,
            VideoPolicyBlockReason.THERMAL_THROTTLING to R.string.phototools_video_block_thermal_throttling,
            VideoPolicyBlockReason.CONSERVE_BUDGET to R.string.phototools_video_block_conserve_budget,
            VideoPolicyBlockReason.GPU_OVERLOADED to R.string.phototools_video_block_gpu_overloaded,
            VideoPolicyBlockReason.INSUFFICIENT_STORAGE to R.string.phototools_video_block_insufficient_storage,
        )
        assertEquals(VideoPolicyBlockReason.entries.size, expectedBlockStrings.size)
        for ((blockReason, resId) in expectedBlockStrings) {
            val snapshot = VideoRecordingSnapshot(
                state = VideoRecordingState.ERROR,
                lastStopReason = blockReason.toVideoStopReason(),
                lastBlockReason = blockReason,
                errorMessage = "raw fallback should not override localized resource",
            )
            assertEquals(context.getString(resId), resolveVideoRecordingErrorReason(context, snapshot))
        }

        // Fallback to localized stop reason when lastBlockReason is null.
        val policyStopSnapshot = VideoRecordingSnapshot(
            state = VideoRecordingState.ERROR,
            lastStopReason = VideoStopReason.POWER_OR_THERMAL_POLICY,
            lastBlockReason = null,
            errorMessage = "raw policy fallback",
        )
        assertEquals(
            context.getString(R.string.phototools_video_status_stopped_policy),
            resolveVideoRecordingErrorReason(context, policyStopSnapshot),
        )

        // Encoder failure with null lastBlockReason keeps raw errorMessage.
        val encoderErrorSnapshot = VideoRecordingSnapshot(
            state = VideoRecordingState.ERROR,
            lastStopReason = VideoStopReason.ENCODER_ERROR,
            lastBlockReason = null,
            errorMessage = "Codec init failed",
        )
        assertEquals("Codec init failed", resolveVideoRecordingErrorReason(context, encoderErrorSnapshot))

        // Blank errorMessage with null lastBlockReason falls back to unknown error resource.
        val unknownErrorSnapshot = VideoRecordingSnapshot(
            state = VideoRecordingState.ERROR,
            lastStopReason = VideoStopReason.ENCODER_ERROR,
            lastBlockReason = null,
            errorMessage = "   ",
        )
        assertEquals(
            context.getString(R.string.phototools_error_unknown),
            resolveVideoRecordingErrorReason(context, unknownErrorSnapshot),
        )
    }
}
