package app.linkpoint.viewer.world

import android.content.ActivityNotFoundException
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import android.os.Environment
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.VideoPolicyBlockReason
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ui.resolveVideoRecordingErrorReason
import com.google.android.filament.Camera
import com.google.android.filament.Renderer
import com.google.android.filament.SwapChain
import com.google.android.filament.View
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.time.Instant
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
    fun launchVideoShareIntentReturnsTrueOnSuccessAndAddsNewTaskFlagForNonActivityContext() {
        val appContext = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var launchedIntent: Intent? = null
        val recordingContext = object : ContextWrapper(appContext) {
            override fun startActivity(intent: Intent?) {
                launchedIntent = intent
            }
        }
        val clip = SavedVideoClip(
            uri = Uri.parse("content://media/external/video/media/101"),
            displayName = "Linkpoint_Ahern.mp4",
            durationMs = 3_500L,
            resolution = VideoResolution.HD_720P,
            shareCaption = "Ahern (128, 128, 25)",
        )

        val launched = ViewportVideoMediaStore.launchVideoShareIntent(
            context = recordingContext,
            clip = clip,
            chooserTitle = "Share Video Clip",
        )

        assertTrue(launched)
        val captured = launchedIntent
        assertNotNull(captured)
        assertEquals(Intent.ACTION_CHOOSER, captured!!.action)
        assertTrue((captured.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
    }

    @Test
    fun launchVideoShareIntentReturnsFalseOnActivityNotFoundAndSecurityException() {
        val appContext = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val clip = SavedVideoClip(
            uri = Uri.parse("content://media/external/video/media/102"),
            displayName = "Linkpoint_Ahern.mp4",
            durationMs = 2_000L,
            resolution = VideoResolution.HD_720P,
            shareCaption = null,
        )

        val notFoundContext = object : ContextWrapper(appContext) {
            override fun startActivity(intent: Intent?): Unit = throw ActivityNotFoundException("No share target")
        }
        assertFalse(
            ViewportVideoMediaStore.launchVideoShareIntent(
                context = notFoundContext,
                clip = clip,
                chooserTitle = "Share Video Clip",
            ),
        )

        val securityContext = object : ContextWrapper(appContext) {
            override fun startActivity(intent: Intent?): Unit = throw SecurityException("Permission denied")
        }
        assertFalse(
            ViewportVideoMediaStore.launchVideoShareIntent(
                context = securityContext,
                clip = clip,
                chooserTitle = "Share Video Clip",
            ),
        )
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
        private val onStop: () -> Unit = {},
        private val onRelease: () -> Unit = {},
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
            onStop()
        }

        override fun release() {
            val _ = releaseCalls.incrementAndGet()
            onRelease()
        }
    }

    private class FakeSurfaceHandle(
        private val onRelease: () -> Unit = {},
    ) : VideoSurfaceHandle {
        val releaseCalls = AtomicInteger(0)

        override fun release() {
            val _ = releaseCalls.incrementAndGet()
            onRelease()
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
        private val onDestroy: (Boolean) -> Unit = {},
    ) : VideoSwapChainHandle {
        val destroyCalls = AtomicInteger(0)
        val lastDestroyThread = AtomicReference<Thread?>(null)
        val lastDestroyFlushAfter = AtomicReference<Boolean?>(null)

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
            lastDestroyFlushAfter.set(flushAfter)
            onDestroy(flushAfter)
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
            assertEquals("SwapChain must not be destroyed on worker thread", 0, swapChain.destroyCalls.get())
            assertEquals("Codec must not be stopped before SwapChain detaches", 0, codec.stopCalls.get())
            assertEquals("Codec must not be released before SwapChain detaches", 0, codec.releaseCalls.get())
            assertEquals("Surface must not be released before SwapChain detaches", 0, surface.releaseCalls.get())
            assertEquals("Muxer must not be stopped before SwapChain detaches", 0, muxer.stopCalls.get())
            assertEquals("Muxer must not be released before SwapChain detaches", 0, muxer.releaseCalls.get())

            // Calling stop() on the Filament thread while already in ERROR must destroy the SwapChain first,
            // then release codec, surface, muxer, and delete the temp file.
            recorder.stop(VideoStopReason.USER_STOPPED)
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(1, swapChain.destroyCalls.get())
            assertEquals(Thread.currentThread(), swapChain.lastDestroyThread.get())
            assertEquals(true, swapChain.lastDestroyFlushAfter.get())
            assertEquals(1, codec.stopCalls.get())
            assertEquals(1, codec.releaseCalls.get())
            assertEquals(1, surface.releaseCalls.get())
            assertEquals(1, muxer.stopCalls.get())
            assertEquals(1, muxer.releaseCalls.get())
            assertFalse("Temp file must be deleted after deferred fault cleanup", tempFile.exists())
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
    fun cleanupOrphanClipsSweepsOrphanWebpAndLegacyWebpTempFilesWhilePreservingActiveFiles() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "linkpoint_webp_orphan_test_${System.nanoTime()}")
        assertTrue(tempDir.mkdirs())
        val orphanWebp = File(tempDir, "${AnimatedWebpEncoder.TEMP_DECODE_PREFIX}stale1.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val orphanLegacyWebp = File(tempDir, "${ViewportVideoRecorder.LEGACY_WEBP_TEMP_PREFIX}legacy1.mp4").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val activeTrackedWebp = File(tempDir, "${AnimatedWebpEncoder.TEMP_DECODE_PREFIX}active_tracked.mp4").apply { writeBytes(byteArrayOf(7, 8, 9)) }
        val activeExplicitLegacy = File(tempDir, "${ViewportVideoRecorder.LEGACY_WEBP_TEMP_PREFIX}active_explicit.mp4").apply { writeBytes(byteArrayOf(10, 11)) }
        val unrelatedSuffix = File(tempDir, "${ViewportVideoRecorder.LEGACY_WEBP_TEMP_PREFIX}notes.txt").apply { writeText("keep") }
        val unrelatedMp4 = File(tempDir, "other_video.mp4").apply { writeBytes(byteArrayOf(12, 13)) }

        ViewportVideoRecorder.registerActiveTempFile(activeTrackedWebp)
        try {
            val deleted = ViewportVideoRecorder.cleanupOrphanClips(
                cacheDir = tempDir,
                activeFilePath = activeExplicitLegacy.absolutePath,
            )
            assertEquals(2, deleted)
            assertFalse("Orphaned linkpoint_clip_webp_*.mp4 must be deleted", orphanWebp.exists())
            assertFalse("Orphaned legacy linkpoint_webp_src_*.mp4 must be deleted", orphanLegacyWebp.exists())
            assertTrue("Active tracked WebP temp file must not be deleted", activeTrackedWebp.exists())
            assertTrue("Explicitly active legacy temp file must not be deleted", activeExplicitLegacy.exists())
            assertTrue("Non-.mp4 file must not be deleted", unrelatedSuffix.exists())
            assertTrue("Unrelated MP4 must not be deleted", unrelatedMp4.exists())
        } finally {
            ViewportVideoRecorder.unregisterActiveTempFile(activeTrackedWebp)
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

    // ---- Instant Replay GOP ring buffer lifecycle ----

    @Test
    fun stateMachineEnforcesArmedReplayLifecycleTransitions() {
        val sm = VideoRecorderStateMachine()
        assertEquals(VideoRecordingState.IDLE, sm.state)

        // Cannot markReplayArmed or stop while IDLE
        assertFalse(sm.markReplayArmed())
        assertFalse(sm.beginStop(VideoStopReason.USER_STOPPED))

        // IDLE -> STARTING -> ARMED_REPLAY
        assertTrue(sm.beginArmReplay())
        assertEquals(VideoRecordingState.STARTING, sm.state)
        assertFalse("Cannot start normal recording while arming replay", sm.beginStart())
        assertFalse("Cannot double-arm replay", sm.beginArmReplay())

        assertTrue(sm.markReplayArmed())
        assertEquals(VideoRecordingState.ARMED_REPLAY, sm.state)
        assertFalse("Cannot start normal recording while ARMED_REPLAY", sm.beginStart())

        // ARMED_REPLAY -> STOPPING -> IDLE
        assertTrue(sm.beginStop(VideoStopReason.POWER_OR_THERMAL_POLICY))
        assertEquals(VideoRecordingState.STOPPING, sm.state)
        assertEquals(VideoStopReason.POWER_OR_THERMAL_POLICY, sm.activeStopReason)
        assertTrue(sm.markStopped())
        assertEquals(VideoRecordingState.IDLE, sm.state)
    }

    @Test
    fun armedReplayBuffersInMemoryWithZeroDiskWritesAndSavesAsyncWhileStayingArmed() = runBlocking {
        val (context, provider) = setupFakeMediaStore()
        val destFile = File.createTempFile("linkpoint_replay_dst_", ".mp4")
        val keyframePayload = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x65, 0x11, 0x22, 0x33)
        val deltaPayload = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x41, 0x44, 0x55, 0x66)
        provider.openFileBehavior = {
            ParcelFileDescriptor.open(destFile, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
        }

        val createSessionCalls = AtomicInteger(0)
        val createReplaySessionCalls = AtomicInteger(0)
        val step = AtomicInteger(0)
        val replayCacheDir = File(context.cacheDir, "linkpoint_replay_zero_disk_${System.nanoTime()}").apply {
            val _ = mkdirs()
        }

        val recorder = ViewportVideoRecorder(
            context = context,
            deviceTier = DeviceTier.STANDARD,
            minFreeDiskBytes = 1L,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession {
                    createSessionCalls.incrementAndGet()
                    error("createSession must not be called when arming in-memory replay")
                }

                override fun createReplaySession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    bitrateBps: Int,
                    includeAudio: Boolean,
                ): VideoEncoderSession {
                    createReplaySessionCalls.incrementAndGet()
                    val codec = FakeCodecHandle(
                        onGetOutputBuffer = { idx ->
                            if (idx == 0) ByteBuffer.wrap(keyframePayload.copyOf()) else ByteBuffer.wrap(deltaPayload.copyOf())
                        },
                        onDequeue = { info ->
                            when (step.getAndIncrement()) {
                                0 -> MediaCodec.INFO_OUTPUT_FORMAT_CHANGED

                                1 -> {
                                    info.set(0, keyframePayload.size, 5_000_000L, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                                    0
                                }

                                2 -> {
                                    info.set(0, deltaPayload.size, 5_033_333L, 0)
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
                        muxer = null,
                        tempFile = null,
                    )
                }

                override fun createMuxerForFile(file: File): VideoMuxerHandle = FakeMuxerHandle(file)
            },
        )

        try {
            val tempClipsBefore = context.cacheDir.listFiles { file ->
                file.name.startsWith(ViewportVideoRecorder.TEMP_CLIP_PREFIX)
            }?.size ?: 0

            assertTrue(
                recorder.armReplayBuffer(
                    resolution = VideoResolution.HD_720P,
                    audioMode = VideoAudioMode.MUTE,
                    windowSeconds = 15,
                    maxBufferBytes = 16L * 1024L * 1024L,
                ),
            )
            assertEquals(VideoRecordingState.ARMED_REPLAY, recorder.state.value.state)
            assertEquals(0, createSessionCalls.get())
            assertEquals(1, createReplaySessionCalls.get())

            // Drive a couple of frames so drain loop populates the ring buffer.
            assertTrue(
                recorder.renderFrameIfDue(null, null, null, 60f, 1280, 720, 16.0 / 9.0, 0.1f, 500f, 5_000_000_000L),
            )
            // writeOrQueueSample publishes replayBufferedBytes per sample
            // (keyframe first, then delta), so wait for the full total the
            // assertion below requires instead of the first nonzero update.
            val armedWithSamples = withTimeout(5_000L) {
                recorder.state.first {
                    it.state == VideoRecordingState.ARMED_REPLAY &&
                        it.replayBufferedBytes >= (keyframePayload.size + deltaPayload.size).toLong()
                }
            }
            assertTrue(armedWithSamples.replayBufferedBytes >= (keyframePayload.size + deltaPayload.size).toLong())

            // Zero temp clip files created on disk while armed and idle.
            val tempClipsWhileArmed = context.cacheDir.listFiles { file ->
                file.name.startsWith(ViewportVideoRecorder.TEMP_CLIP_PREFIX)
            }?.size ?: 0
            assertEquals(tempClipsBefore, tempClipsWhileArmed)
            assertTrue(provider.insertedValues.isEmpty())

            // Save replay clip asynchronously without stopping the live armed encoder.
            assertTrue(
                recorder.saveReplayClip(
                    metadata = SnapshotMetadata(regionName = "Ahern", x = 128, y = 128, z = 25),
                ),
            )
            val afterSave = withTimeout(5_000L) {
                recorder.state.first { it.lastSavedClip != null && !it.isSavingReplay }
            }
            assertEquals(
                "Live encoder must remain ARMED_REPLAY while and after saving a replay clip",
                VideoRecordingState.ARMED_REPLAY,
                afterSave.state,
            )
            assertNotNull(afterSave.lastSavedClip)
            assertEquals(1, provider.insertedValues.size)
            assertEquals(0, provider.updatedValues.single().second.getAsInteger(MediaStore.Video.Media.IS_PENDING))
            assertArrayEquals(keyframePayload + deltaPayload, destFile.readBytes())

            // Disarm cleanly back to IDLE.
            recorder.disarmReplayBuffer(VideoStopReason.USER_STOPPED)
            val disarmed = withTimeout(5_000L) {
                recorder.state.first { it.state == VideoRecordingState.IDLE }
            }
            assertEquals(0L, disarmed.replayBufferedBytes)
        } finally {
            recorder.destroy()
            val _ = destFile.delete()
            val _ = replayCacheDir.deleteRecursively()
        }
    }

    @Test
    fun workerFaultDuringRenderFrameDestroysSwapChainBeforeReleasingSurfaceAndCodec() {
        val (context, _) = setupFakeMediaStore()
        val tempFile = File.createTempFile("linkpoint_video_render_fault_", ".mp4")
        tempFile.writeBytes(byteArrayOf(0x01, 0x02, 0x03))
        val events = Collections.synchronizedList(mutableListOf<String>())
        val renderEntered = CountDownLatch(1)
        val faultEnteredError = CountDownLatch(1)
        val scheduledCleanups = Collections.synchronizedList(mutableListOf<() -> Unit>())
        val renderCount = AtomicInteger(0)

        val surface = FakeSurfaceHandle(
            onRelease = { val _ = events.add("surface:release") },
        )
        val codec = FakeCodecHandle(
            onDequeue = {
                assertTrue(renderEntered.await(5, TimeUnit.SECONDS))
                throw IllegalStateException("Mid-frame encoder fault")
            },
            onRelease = { val _ = events.add("codec:release") },
        )
        val swapChain = FakeSwapChainHandle(
            onRenderFrame = {
                val _ = renderCount.incrementAndGet()
                val _ = events.add("renderFrame:start")
                renderEntered.countDown()
                // Wait until the worker fault has transitioned to ERROR and scheduled Filament cleanup.
                assertTrue(faultEnteredError.await(5, TimeUnit.SECONDS))
                assertEquals("Surface must remain alive while renderFrame executes", 0, surface.releaseCalls.get())
                assertEquals("Codec must remain alive while renderFrame executes", 0, codec.releaseCalls.get())
                val _ = events.add("renderFrame:end")
                true
            },
            onDestroy = { flushAfter ->
                assertTrue("SwapChain destruction must flush Filament queue", flushAfter)
                assertEquals("Surface must not be released before SwapChain.destroy", 0, surface.releaseCalls.get())
                assertEquals("Codec must not be released before SwapChain.destroy", 0, codec.releaseCalls.get())
                val _ = events.add("swapChain:destroy")
            },
        )
        val muxer = FakeMuxerHandle(tempFile)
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
            dispatchAutoStop = { action ->
                val _ = scheduledCleanups.add(action)
                faultEnteredError.countDown()
            },
        )

        try {
            assertTrue(recorder.start(VideoResolution.HD_720P))
            assertTrue(
                recorder.renderFrameIfDue(null, null, null, 60f, 1280, 720, 16.0 / 9.0, 0.1f, 500f, 1_000_000_000L),
            )
            assertEquals(VideoRecordingState.ERROR, recorder.state.value.state)
            assertEquals(1, scheduledCleanups.size)

            // Execute the scheduled Filament-thread cleanup callback.
            scheduledCleanups.single().invoke()
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)

            assertEquals(1, swapChain.destroyCalls.get())
            assertEquals(Thread.currentThread(), swapChain.lastDestroyThread.get())
            assertEquals(true, swapChain.lastDestroyFlushAfter.get())
            assertEquals(1, codec.releaseCalls.get())
            assertEquals(1, surface.releaseCalls.get())
            assertFalse("Temp file must be deleted after cleanup", tempFile.exists())

            val destroyIdx = events.indexOf("swapChain:destroy")
            val renderEndIdx = events.indexOf("renderFrame:end")
            val surfaceIdx = events.indexOf("surface:release")
            val codecIdx = events.indexOf("codec:release")
            assertTrue("renderFrame must finish before SwapChain.destroy: $events", renderEndIdx in 0 until destroyIdx)
            assertTrue("SwapChain.destroy must complete before Surface.release: $events", destroyIdx in 0 until surfaceIdx)
            assertTrue("SwapChain.destroy must complete before MediaCodec.release: $events", destroyIdx in 0 until codecIdx)

            // Subsequent renderFrameIfDue calls in ERROR state must not render.
            assertFalse(
                recorder.renderFrameIfDue(null, null, null, 60f, 1280, 720, 16.0 / 9.0, 0.1f, 500f, 2_000_000_000L),
            )
            assertEquals(1, renderCount.get())
        } finally {
            renderEntered.countDown()
            faultEnteredError.countDown()
            recorder.destroy()
            val _ = tempFile.delete()
        }
    }

    @Test
    fun workerFaultCleanupDestroysSwapChainAndDeletesTempFileWithoutStartOrDestroy() {
        val (context, _) = setupFakeMediaStore()
        val tempFile = File.createTempFile("linkpoint_video_auto_cleanup_", ".mp4")
        tempFile.writeBytes(byteArrayOf(0x0A, 0x0B))
        val surface = FakeSurfaceHandle()
        val swapChain = FakeSwapChainHandle()
        val muxer = FakeMuxerHandle(tempFile)
        val codec = FakeCodecHandle(
            onDequeue = { throw IllegalStateException("Hardware codec lost") },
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

            assertEquals(VideoRecordingState.ERROR, recorder.state.value.state)
            assertEquals("SwapChain must await Filament thread", 0, swapChain.destroyCalls.get())
            assertEquals("Surface must await SwapChain detach", 0, surface.releaseCalls.get())

            // Pump the main/Filament looper: the posted fault-cleanup callback must destroy activeSwapChain
            // and schedule media release + temp file deletion without needing start() or destroy().
            shadowOf(Looper.getMainLooper()).idle()
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)

            assertEquals(1, swapChain.destroyCalls.get())
            assertEquals(Thread.currentThread(), swapChain.lastDestroyThread.get())
            assertEquals(true, swapChain.lastDestroyFlushAfter.get())
            assertEquals(1, codec.stopCalls.get())
            assertEquals(1, codec.releaseCalls.get())
            assertEquals(1, surface.releaseCalls.get())
            assertEquals(1, muxer.releaseCalls.get())
            assertFalse("Temp file must be deleted by fault cleanup", tempFile.exists())

            // Calling cleanupPendingFaultOnFilamentThread() again (as WorldRenderer does on subsequent ERROR frames) is a safe no-op.
            recorder.cleanupPendingFaultOnFilamentThread()
            assertEquals(1, swapChain.destroyCalls.get())
            assertEquals(1, surface.releaseCalls.get())
        } finally {
            recorder.destroy()
            val _ = tempFile.delete()
        }
    }

    @Test
    fun immediateStartAndDestroyAfterWorkerFaultDrainPendingCleanupWithoutDeadlock() {
        val (context, _) = setupFakeMediaStore()
        val firstTempFile = File.createTempFile("linkpoint_video_immediate_1_", ".mp4").apply {
            writeBytes(byteArrayOf(0x11))
        }
        val secondTempFile = File.createTempFile("linkpoint_video_immediate_2_", ".mp4").apply {
            writeBytes(byteArrayOf(0x22))
        }
        val firstCodec = FakeCodecHandle(onDequeue = { throw IllegalStateException("Session 1 fault") })
        val firstSurface = FakeSurfaceHandle()
        val firstSwapChain = FakeSwapChainHandle()
        val firstMuxer = FakeMuxerHandle(firstTempFile)

        val secondCodec = FakeCodecHandle(onDequeue = { throw IllegalStateException("Session 2 fault") })
        val secondSurface = FakeSurfaceHandle()
        val secondSwapChain = FakeSwapChainHandle()
        val secondMuxer = FakeMuxerHandle(secondTempFile)

        val sessionIndex = AtomicInteger(0)
        val deferredCallbacks = Collections.synchronizedList(mutableListOf<() -> Unit>())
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
                    VideoEncoderSession(firstCodec, firstSurface, firstSwapChain, firstMuxer, firstTempFile)
                } else {
                    VideoEncoderSession(secondCodec, secondSurface, secondSwapChain, secondMuxer, secondTempFile)
                }
            },
            worker = worker,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
            dispatchAutoStop = { action -> val _ = deferredCallbacks.add(action) },
        )

        try {
            assertTrue(recorder.start(VideoResolution.HD_720P))
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(VideoRecordingState.ERROR, recorder.state.value.state)
            assertEquals(0, firstSwapChain.destroyCalls.get())
            assertEquals(0, firstSurface.releaseCalls.get())

            // Call start() immediately before the deferred cleanup callback runs.
            assertTrue(recorder.start(VideoResolution.HD_720P))
            assertEquals(1, firstSwapChain.destroyCalls.get())
            assertEquals(true, firstSwapChain.lastDestroyFlushAfter.get())
            assertEquals(1, firstCodec.releaseCalls.get())
            assertEquals(1, firstSurface.releaseCalls.get())
            assertEquals(1, firstMuxer.releaseCalls.get())
            assertFalse("First temp file must be deleted before second session starts", firstTempFile.exists())

            // Running the stale callback from Session 1 while Session 2 is active must NOT touch Session 2.
            val staleCallback = deferredCallbacks.first()
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(VideoRecordingState.ERROR, recorder.state.value.state)

            // Call destroy() immediately after Session 2 faults without running its deferred callback.
            recorder.destroy()
            assertTrue(worker.isTerminated)
            assertEquals(1, secondSwapChain.destroyCalls.get())
            assertEquals(true, secondSwapChain.lastDestroyFlushAfter.get())
            assertEquals(1, secondCodec.releaseCalls.get())
            assertEquals(1, secondSurface.releaseCalls.get())
            assertEquals(1, secondMuxer.releaseCalls.get())
            assertFalse("Second temp file must be deleted on destroy()", secondTempFile.exists())

            // Invoking any delayed callbacks after destroy() must be a safe no-op.
            staleCallback.invoke()
            for (cb in deferredCallbacks) {
                cb.invoke()
            }
            assertEquals(1, firstSwapChain.destroyCalls.get())
            assertEquals(1, secondSwapChain.destroyCalls.get())
        } finally {
            val _ = firstTempFile.delete()
            val _ = secondTempFile.delete()
        }
    }

    @Test
    fun armReplayBufferAfterWorkerFaultDrainsPendingCleanupAndIgnoresStaleCallback() {
        val (context, _) = setupFakeMediaStore()
        val firstTempFile = File.createTempFile("linkpoint_video_replay_recovery_", ".mp4").apply {
            writeBytes(byteArrayOf(0x33, 0x44))
        }
        val firstCodec = FakeCodecHandle(onDequeue = { throw IllegalStateException("Manual recording fault") })
        val firstSurface = FakeSurfaceHandle()
        val firstSwapChain = FakeSwapChainHandle()
        val firstMuxer = FakeMuxerHandle(firstTempFile)

        val replayCodec = FakeCodecHandle(onDequeue = { MediaCodec.INFO_TRY_AGAIN_LATER })
        val replaySurface = FakeSurfaceHandle()
        val replaySwapChain = FakeSwapChainHandle()

        val deferredCallbacks = Collections.synchronizedList(mutableListOf<() -> Unit>())
        val worker = newTestWorker()
        val recorder = ViewportVideoRecorder(
            context = context,
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = VideoEncoderSession(firstCodec, firstSurface, firstSwapChain, firstMuxer, firstTempFile)

                override fun createReplaySession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    bitrateBps: Int,
                    includeAudio: Boolean,
                ): VideoEncoderSession = VideoEncoderSession(
                    codec = replayCodec,
                    surface = replaySurface,
                    swapChain = replaySwapChain,
                    muxer = null,
                    tempFile = null,
                )
            },
            worker = worker,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
            dispatchAutoStop = { action -> val _ = deferredCallbacks.add(action) },
        )

        try {
            assertTrue(recorder.start(VideoResolution.HD_720P))
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(VideoRecordingState.ERROR, recorder.state.value.state)
            assertEquals(1, deferredCallbacks.size)
            assertEquals(0, firstSwapChain.destroyCalls.get())
            assertEquals(0, firstSurface.releaseCalls.get())

            // Arm replay immediately before the deferred cleanup callback runs.
            assertTrue(
                recorder.armReplayBuffer(
                    resolution = VideoResolution.HD_720P,
                    audioMode = VideoAudioMode.MUTE,
                ),
            )
            assertEquals(VideoRecordingState.ARMED_REPLAY, recorder.state.value.state)
            assertEquals(1, firstSwapChain.destroyCalls.get())
            assertEquals(true, firstSwapChain.lastDestroyFlushAfter.get())
            assertEquals(1, firstCodec.releaseCalls.get())
            assertEquals(1, firstSurface.releaseCalls.get())
            assertEquals(1, firstMuxer.releaseCalls.get())
            assertFalse("First temp file must be deleted before arming replay", firstTempFile.exists())

            // Stale cleanup callback from the prior faulted session must NOT destroy the newly armed replay SwapChain.
            deferredCallbacks.single().invoke()
            assertEquals(VideoRecordingState.ARMED_REPLAY, recorder.state.value.state)
            assertEquals(0, replaySwapChain.destroyCalls.get())
            assertEquals(0, replaySurface.releaseCalls.get())
        } finally {
            recorder.destroy()
            val _ = firstTempFile.delete()
        }
    }

    @Test
    fun errorStateCleanupHookDetachesPendingSwapChainBeforePostedCallbackRuns() {
        val (context, _) = setupFakeMediaStore()
        val tempFile = File.createTempFile("linkpoint_video_error_hook_", ".mp4").apply {
            writeBytes(byteArrayOf(0x55, 0x66))
        }
        val surface = FakeSurfaceHandle()
        val swapChain = FakeSwapChainHandle()
        val muxer = FakeMuxerHandle(tempFile)
        val codec = FakeCodecHandle(onDequeue = { throw IllegalStateException("Encoder surface lost") })
        val deferredCallbacks = Collections.synchronizedList(mutableListOf<() -> Unit>())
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
            dispatchAutoStop = { action -> val _ = deferredCallbacks.add(action) },
        )

        try {
            assertTrue(recorder.start(VideoResolution.HD_720P))
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(VideoRecordingState.ERROR, recorder.state.value.state)
            assertEquals(1, deferredCallbacks.size)
            assertEquals(0, swapChain.destroyCalls.get())
            assertEquals(0, surface.releaseCalls.get())

            // Simulate WorldRenderer's next frame hitting the ERROR-state hook before the posted callback runs.
            recorder.cleanupPendingFaultOnFilamentThread()
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(1, swapChain.destroyCalls.get())
            assertEquals(true, swapChain.lastDestroyFlushAfter.get())
            assertEquals(1, codec.releaseCalls.get())
            assertEquals(1, surface.releaseCalls.get())
            assertEquals(1, muxer.releaseCalls.get())
            assertFalse("Temp file must be deleted by ERROR-state cleanup hook", tempFile.exists())

            // When the delayed callback subsequently runs, it must be an idempotent no-op.
            deferredCallbacks.single().invoke()
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(1, swapChain.destroyCalls.get())
            assertEquals(1, codec.releaseCalls.get())
            assertEquals(1, surface.releaseCalls.get())
        } finally {
            recorder.destroy()
            val _ = tempFile.delete()
        }
    }

    @Test
    fun concurrentReplayMetricsSaveAndStopNeverLoseStateTransitions() = runBlocking {
        val (context, provider) = setupFakeMediaStore()
        val destFile = File.createTempFile("linkpoint_replay_stress_dst_", ".mp4")
        val keyframePayload = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x65, 0x11, 0x22, 0x33)
        val deltaPayload = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x41, 0x44, 0x55, 0x66)

        val saveStartedLatch = CountDownLatch(1)
        val releaseFirstSaveLatch = CountDownLatch(1)
        val saveAttemptCount = AtomicInteger(0)
        provider.openFileBehavior = {
            if (saveAttemptCount.incrementAndGet() == 1) {
                saveStartedLatch.countDown()
                assertTrue(
                    "Timed out waiting to release first replay save",
                    releaseFirstSaveLatch.await(5, TimeUnit.SECONDS),
                )
            }
            ParcelFileDescriptor.open(destFile, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
        }

        val sampleStep = AtomicInteger(0)
        val samplesEmitted = AtomicInteger(0)
        val eosSignaled = AtomicBoolean(false)
        val stateRegressedAfterStopping = AtomicBoolean(false)
        val sawStoppingOrIdle = AtomicBoolean(false)

        val sharedState = MutableStateFlow(VideoRecordingSnapshot(resolution = VideoResolution.HD_720P))
        val recorder = ViewportVideoRecorder(
            context = context,
            deviceTier = DeviceTier.STANDARD,
            _state = sharedState,
            minFreeDiskBytes = 1L,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = error("createSession must not be called in replay stress test")

                override fun createReplaySession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    bitrateBps: Int,
                    includeAudio: Boolean,
                ): VideoEncoderSession {
                    val codec = FakeCodecHandle(
                        onSignalEos = { eosSignaled.set(true) },
                        onGetOutputBuffer = { idx ->
                            val base = if (idx == 0) keyframePayload else deltaPayload
                            ByteBuffer.wrap(base.copyOf())
                        },
                        onDequeue = { info ->
                            val step = sampleStep.getAndIncrement()
                            if (step == 0) {
                                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
                            } else if (eosSignaled.get()) {
                                info.set(0, 0, step * 33_333L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                1
                            } else {
                                val isKeyFrame = (step % 15) == 1
                                val payloadSize = if (isKeyFrame) keyframePayload.size else deltaPayload.size
                                val flags = if (isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                                info.set(0, payloadSize, 5_000_000L + step * 33_333L, flags)
                                val _ = samplesEmitted.incrementAndGet()
                                if (step % 16 == 0) {
                                    Thread.yield()
                                }
                                if (isKeyFrame) 0 else 1
                            }
                        },
                    )
                    return VideoEncoderSession(
                        codec = codec,
                        surface = FakeSurfaceHandle(),
                        swapChain = FakeSwapChainHandle(onRenderFrame = { true }),
                        muxer = null,
                        tempFile = null,
                    )
                }

                override fun createMuxerForFile(file: File): VideoMuxerHandle = FakeMuxerHandle(file)
            },
        )

        val renderLoopActive = AtomicBoolean(true)
        val renderExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "LinkpointReplayRenderStress").apply { isDaemon = true }
        }
        val stateCollectorJob = launch(Dispatchers.Default) {
            recorder.state.collect { snapshot ->
                if (snapshot.state == VideoRecordingState.STOPPING ||
                    (sawStoppingOrIdle.get() && snapshot.state == VideoRecordingState.IDLE)
                ) {
                    sawStoppingOrIdle.set(true)
                } else if (sawStoppingOrIdle.get() &&
                    (snapshot.state == VideoRecordingState.ARMED_REPLAY || snapshot.state == VideoRecordingState.RECORDING)
                ) {
                    stateRegressedAfterStopping.set(true)
                }
            }
        }

        try {
            assertTrue(
                recorder.armReplayBuffer(
                    resolution = VideoResolution.HD_720P,
                    audioMode = VideoAudioMode.MUTE,
                    windowSeconds = 15,
                    maxBufferBytes = 16L * 1024L * 1024L,
                ),
            )

            // Drive continuous frame/elapsed updates concurrently with encoder replay sample metrics.
            val renderFuture = renderExecutor.submit {
                var frameTimeNs = 5_000_000_000L
                while (renderLoopActive.get()) {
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
                        frameTimeNs,
                    )
                    frameTimeNs += 40_000_000L
                    Thread.yield()
                }
            }

            // Wait until the ring buffer has accumulated initial replay samples.
            val _ = withTimeout(5_000L) {
                recorder.state.first { it.state == VideoRecordingState.ARMED_REPLAY && it.replayBufferedBytes > 0L }
            }

            // Round 1: hold flushReplaySnapshotOnWorker open while encoder worker hammers replay metrics.
            assertTrue(
                recorder.saveReplayClip(
                    metadata = SnapshotMetadata(regionName = "Ahern", x = 128, y = 128, z = 25),
                ),
            )
            assertTrue("Expected flushReplaySnapshotOnWorker to start", saveStartedLatch.await(5, TimeUnit.SECONDS))

            val samplesAtSaveStart = samplesEmitted.get()
            val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (samplesEmitted.get() < samplesAtSaveStart + 50 && System.nanoTime() < deadlineNs) {
                Thread.yield()
            }
            assertTrue(
                "Expected encoder worker to emit >= 50 samples while replay save is in flight",
                samplesEmitted.get() >= samplesAtSaveStart + 50,
            )
            assertTrue(
                "Concurrent replay metric updates must not clobber isSavingReplay=true",
                recorder.state.value.isSavingReplay,
            )
            assertEquals(VideoRecordingState.ARMED_REPLAY, recorder.state.value.state)

            // Release the first save and verify lastSavedClip is written and survives further metric churn.
            releaseFirstSaveLatch.countDown()
            val afterFirstSave = withTimeout(5_000L) {
                recorder.state.first { !it.isSavingReplay && it.lastSavedClip != null }
            }
            val firstClip = afterFirstSave.lastSavedClip
            assertNotNull(firstClip)

            val samplesAfterFirstSave = samplesEmitted.get()
            val postSaveDeadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (samplesEmitted.get() < samplesAfterFirstSave + 50 && System.nanoTime() < postSaveDeadlineNs) {
                Thread.yield()
            }
            assertEquals(
                "Concurrent replay metric updates must not clobber lastSavedClip",
                firstClip,
                recorder.state.value.lastSavedClip,
            )
            assertFalse(recorder.state.value.isSavingReplay)

            // Additional rapid back-to-back saves under continuous concurrent metric churn.
            var lastClip = firstClip
            repeat(4) { round ->
                assertTrue(
                    "Save round $round should start while ARMED_REPLAY",
                    recorder.saveReplayClip(
                        metadata = SnapshotMetadata(regionName = "Stress_$round", x = 100 + round, y = 128, z = 25),
                    ),
                )
                val savedSnapshot = withTimeout(5_000L) {
                    recorder.state.first { !it.isSavingReplay && it.lastSavedClip != null && it.lastSavedClip != lastClip }
                }
                assertEquals(VideoRecordingState.ARMED_REPLAY, savedSnapshot.state)
                lastClip = savedSnapshot.lastSavedClip
                assertNotNull(lastClip)
            }

            // Stop while encoder worker and render loop are still actively updating metrics.
            recorder.stop(VideoStopReason.USER_STOPPED)
            val finalState = withTimeout(10_000L) {
                recorder.state.first { it.state == VideoRecordingState.IDLE }
            }
            renderLoopActive.set(false)
            val _ = renderFuture.get(5, TimeUnit.SECONDS)

            assertFalse(
                "State must never revert to ARMED_REPLAY or RECORDING after STOPPING",
                stateRegressedAfterStopping.get(),
            )
            assertEquals(VideoRecordingState.IDLE, finalState.state)
            assertEquals(VideoStopReason.USER_STOPPED, finalState.lastStopReason)
            assertEquals(
                "Stopping replay must preserve lastSavedClip",
                lastClip,
                finalState.lastSavedClip,
            )
            assertEquals(0L, finalState.replayBufferedBytes)
            assertNull(finalState.errorMessage)
        } finally {
            releaseFirstSaveLatch.countDown()
            renderLoopActive.set(false)
            stateCollectorJob.cancel()
            renderExecutor.shutdownNow()
            recorder.destroy()
            val _ = destFile.delete()
        }
    }

    @Test
    fun lifecycleStopDisarmsArmedReplayReleasesResourcesAndSynchronizesIdleUiState() = runBlocking {
        val (context, provider) = setupFakeMediaStore()
        val keyframePayload = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x65, 0x10, 0x20, 0x30)
        val eosSignaled = AtomicBoolean(false)
        val sampleStep = AtomicInteger(0)
        val codecRef = AtomicReference<FakeCodecHandle?>()
        val surfaceRef = AtomicReference<FakeSurfaceHandle?>()
        val swapChainRef = AtomicReference<FakeSwapChainHandle?>()
        val sharedState = MutableStateFlow(VideoRecordingSnapshot(resolution = VideoResolution.HD_720P))
        val recorder = ViewportVideoRecorder(
            context = context,
            deviceTier = DeviceTier.STANDARD,
            _state = sharedState,
            minFreeDiskBytes = 1L,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = error("createSession must not be called in replay lifecycle test")

                override fun createReplaySession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    bitrateBps: Int,
                    includeAudio: Boolean,
                ): VideoEncoderSession {
                    val codec = FakeCodecHandle(
                        onSignalEos = { eosSignaled.set(true) },
                        onGetOutputBuffer = { ByteBuffer.wrap(keyframePayload.copyOf()) },
                        onDequeue = { info ->
                            val step = sampleStep.getAndIncrement()
                            if (step == 0) {
                                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
                            } else if (eosSignaled.get()) {
                                info.set(0, 0, step * 33_333L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                0
                            } else if (step <= 4) {
                                info.set(0, keyframePayload.size, step * 33_333L, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                                0
                            } else {
                                MediaCodec.INFO_TRY_AGAIN_LATER
                            }
                        },
                    )
                    val surface = FakeSurfaceHandle()
                    val swapChain = FakeSwapChainHandle(onRenderFrame = { true })
                    codecRef.set(codec)
                    surfaceRef.set(surface)
                    swapChainRef.set(swapChain)
                    return VideoEncoderSession(
                        codec = codec,
                        surface = surface,
                        swapChain = swapChain,
                        muxer = null,
                        tempFile = null,
                    )
                }
            },
        )

        try {
            assertTrue(
                recorder.armReplayBuffer(
                    resolution = VideoResolution.HD_720P,
                    audioMode = VideoAudioMode.MUTE,
                    windowSeconds = 15,
                    maxBufferBytes = 16L * 1024L * 1024L,
                ),
            )
            val armedState = withTimeout(5_000L) {
                sharedState.first { it.state == VideoRecordingState.ARMED_REPLAY && it.replayBufferedBytes > 0L }
            }
            assertTrue(armedState.replayBufferedBytes > 0L)

            handleVideoRecorderLifecycleStop(
                currentState = recorder.state.value.state,
                stopRecording = { reason -> recorder.stop(reason) },
                disarmReplay = { reason -> recorder.disarmReplayBuffer(reason) },
                cleanupPendingFault = { recorder.cleanupPendingFaultOnFilamentThread() },
            )

            val idleState = withTimeout(5_000L) {
                sharedState.first { it.state == VideoRecordingState.IDLE }
            }
            assertEquals(VideoStopReason.BACKGROUNDED, idleState.lastStopReason)
            assertEquals(0L, idleState.replayBufferedMs)
            assertEquals(0L, idleState.replayBufferedBytes)
            assertNull(idleState.lastSavedClip)
            assertNull(idleState.errorMessage)
            assertTrue("Disarming replay on background must not save a clip", provider.insertedValues.isEmpty())
            assertEquals(1, swapChainRef.get()?.destroyCalls?.get())
            assertEquals(1, codecRef.get()?.releaseCalls?.get())
            assertEquals(1, surfaceRef.get()?.releaseCalls?.get())
        } finally {
            recorder.destroy()
        }
    }

    @Test
    fun aggressiveTrimAndConstrainedTierDisarmArmedReplayWithoutAffectingModerateNormalOrRecording() = runBlocking {
        val (context, provider) = setupFakeMediaStore()
        val keyframePayload = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x65, 0x21, 0x22, 0x23)
        val sharedState = MutableStateFlow(VideoRecordingSnapshot(resolution = VideoResolution.HD_720P))
        val eosFlags = Collections.synchronizedList(mutableListOf<AtomicBoolean>())
        val swapChains = Collections.synchronizedList(mutableListOf<FakeSwapChainHandle>())
        val codecs = Collections.synchronizedList(mutableListOf<FakeCodecHandle>())
        val tempRecordingFile = File.createTempFile("linkpoint_recording_noninterference_", ".mp4")

        val recorder = ViewportVideoRecorder(
            context = context,
            deviceTier = DeviceTier.STANDARD,
            _state = sharedState,
            minFreeDiskBytes = 1L,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession {
                    val eos = AtomicBoolean(false)
                    eosFlags += eos
                    val step = AtomicInteger(0)
                    val codec = FakeCodecHandle(
                        onSignalEos = { eos.set(true) },
                        onGetOutputBuffer = { ByteBuffer.wrap(keyframePayload.copyOf()) },
                        onDequeue = { info ->
                            val idx = step.getAndIncrement()
                            if (idx == 0) {
                                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
                            } else if (eos.get()) {
                                info.set(0, 0, idx * 33_333L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                0
                            } else {
                                MediaCodec.INFO_TRY_AGAIN_LATER
                            }
                        },
                    )
                    val swapChain = FakeSwapChainHandle(onRenderFrame = { true })
                    codecs += codec
                    swapChains += swapChain
                    return VideoEncoderSession(
                        codec = codec,
                        surface = FakeSurfaceHandle(),
                        swapChain = swapChain,
                        muxer = FakeMuxerHandle(tempRecordingFile),
                        tempFile = tempRecordingFile,
                    )
                }

                override fun createReplaySession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    bitrateBps: Int,
                    includeAudio: Boolean,
                ): VideoEncoderSession {
                    val eos = AtomicBoolean(false)
                    eosFlags += eos
                    val step = AtomicInteger(0)
                    val codec = FakeCodecHandle(
                        onSignalEos = { eos.set(true) },
                        onGetOutputBuffer = { ByteBuffer.wrap(keyframePayload.copyOf()) },
                        onDequeue = { info ->
                            val idx = step.getAndIncrement()
                            if (idx == 0) {
                                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
                            } else if (eos.get()) {
                                info.set(0, 0, idx * 33_333L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                0
                            } else if (idx <= 3) {
                                info.set(0, keyframePayload.size, idx * 33_333L, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                                0
                            } else {
                                MediaCodec.INFO_TRY_AGAIN_LATER
                            }
                        },
                    )
                    val swapChain = FakeSwapChainHandle(onRenderFrame = { true })
                    codecs += codec
                    swapChains += swapChain
                    return VideoEncoderSession(
                        codec = codec,
                        surface = FakeSurfaceHandle(),
                        swapChain = swapChain,
                        muxer = null,
                        tempFile = null,
                    )
                }
            },
        )

        try {
            // 1. Arm replay; MODERATE and NORMAL trims keep replay armed, AGGRESSIVE disarms it.
            assertTrue(
                recorder.armReplayBuffer(
                    resolution = VideoResolution.HD_720P,
                    audioMode = VideoAudioMode.MUTE,
                    windowSeconds = 15,
                    maxBufferBytes = 16L * 1024L * 1024L,
                ),
            )
            val _ = withTimeout(5_000L) {
                sharedState.first { it.state == VideoRecordingState.ARMED_REPLAY && it.replayBufferedBytes > 0L }
            }

            disarmArmedReplayOnMemoryTrim(
                tier = MemoryTrimTier.MODERATE,
                currentState = recorder.state.value.state,
                disarmReplay = { reason -> recorder.disarmReplayBuffer(reason) },
            )
            disarmArmedReplayOnMemoryTrim(
                tier = MemoryTrimTier.NORMAL,
                currentState = recorder.state.value.state,
                disarmReplay = { reason -> recorder.disarmReplayBuffer(reason) },
            )
            assertEquals(VideoRecordingState.ARMED_REPLAY, sharedState.value.state)
            assertEquals(0, swapChains[0].destroyCalls.get())

            disarmArmedReplayOnMemoryTrim(
                tier = MemoryTrimTier.AGGRESSIVE,
                currentState = recorder.state.value.state,
                disarmReplay = { reason -> recorder.disarmReplayBuffer(reason) },
            )
            val afterAggressiveTrim = withTimeout(5_000L) {
                sharedState.first { it.state == VideoRecordingState.IDLE }
            }
            assertEquals(VideoStopReason.POWER_OR_THERMAL_POLICY, afterAggressiveTrim.lastStopReason)
            assertEquals(0L, afterAggressiveTrim.replayBufferedBytes)
            assertEquals(0L, afterAggressiveTrim.replayBufferedMs)
            assertEquals(1, swapChains[0].destroyCalls.get())
            assertEquals(1, codecs[0].releaseCalls.get())

            // 2. Re-arm replay; downgrade to CONSTRAINED records CONSTRAINED_DEVICE and disarms cleanly.
            assertTrue(
                recorder.armReplayBuffer(
                    resolution = VideoResolution.HD_720P,
                    audioMode = VideoAudioMode.MUTE,
                    windowSeconds = 15,
                    maxBufferBytes = 16L * 1024L * 1024L,
                ),
            )
            val _ = withTimeout(5_000L) {
                sharedState.first { it.state == VideoRecordingState.ARMED_REPLAY && it.replayBufferedBytes > 0L }
            }

            disarmArmedReplayOnDeviceTierChange(
                nextTier = DeviceTier.CONSTRAINED,
                currentState = recorder.state.value.state,
                recordBlockReason = { blockReason ->
                    sharedState.update { it.copy(lastBlockReason = blockReason) }
                },
                disarmReplay = { reason -> recorder.disarmReplayBuffer(reason) },
            )
            val afterTierDowngrade = withTimeout(5_000L) {
                sharedState.first { it.state == VideoRecordingState.IDLE }
            }
            assertEquals(VideoPolicyBlockReason.CONSTRAINED_DEVICE, afterTierDowngrade.lastBlockReason)
            assertEquals(VideoStopReason.POWER_OR_THERMAL_POLICY, afterTierDowngrade.lastStopReason)
            assertEquals(0L, afterTierDowngrade.replayBufferedBytes)
            assertEquals(0L, afterTierDowngrade.replayBufferedMs)
            assertEquals(1, swapChains[1].destroyCalls.get())
            assertEquals(1, codecs[1].releaseCalls.get())
            assertTrue("Replay disarms must not save clips to MediaStore", provider.insertedValues.isEmpty())

            // 3. Active manual RECORDING is unaffected by AGGRESSIVE trim and CONSTRAINED tier replay guards.
            assertTrue(recorder.start(VideoResolution.HD_720P))
            assertEquals(VideoRecordingState.RECORDING, sharedState.value.state)

            disarmArmedReplayOnMemoryTrim(
                tier = MemoryTrimTier.AGGRESSIVE,
                currentState = recorder.state.value.state,
                disarmReplay = { reason -> recorder.disarmReplayBuffer(reason) },
            )
            disarmArmedReplayOnDeviceTierChange(
                nextTier = DeviceTier.CONSTRAINED,
                currentState = recorder.state.value.state,
                recordBlockReason = { blockReason ->
                    sharedState.update { it.copy(lastBlockReason = blockReason) }
                },
                disarmReplay = { reason -> recorder.disarmReplayBuffer(reason) },
            )
            assertEquals(VideoRecordingState.RECORDING, sharedState.value.state)
            assertEquals(0, swapChains[2].destroyCalls.get())

            recorder.stop(VideoStopReason.USER_STOPPED)
            val _ = withTimeout(5_000L) {
                sharedState.first { it.state == VideoRecordingState.IDLE }
            }
        } finally {
            recorder.destroy()
            val _ = tempRecordingFile.delete()
        }
    }
}
