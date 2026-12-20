package app.linkpoint.core

import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.MediaEntry
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class MediaFrameQueueBudgetTest {
    private fun dummyHttp(): Http = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))
    }

    private fun frameWithTag(
        size: Int,
        tagByte: Byte,
    ): ObjectMediaPlayback.MediaFrame = ObjectMediaPlayback.MediaFrame(
        textureWidth = size,
        textureHeight = size,
        dirtyX = 0,
        dirtyY = 0,
        dirtyWidth = size,
        dirtyHeight = size,
        rgba = ByteArray(size * size * 4) { tagByte },
    )

    private fun seedMediaObject(
        session: ViewerSession,
        objectId: UUID,
        widthPx: Int = 1024,
        heightPx: Int = 512,
    ) {
        val obj = SimObject(
            localId = 42L,
            fullId = objectId,
            position = Vec3(128f, 128f, 25f),
            mediaTextureIds = listOf(UUID.randomUUID()),
        )
        session.scene.putForTest(obj)
        val entry = MediaEntry(
            homeUrl = "https://example.invalid/",
            currentUrl = "https://example.invalid/video",
            autoPlay = true,
            autoLoop = true,
            widthPx = widthPx,
            heightPx = heightPx,
        )
        session.startObjectMedia(objectId, listOf(entry))
        session.playObjectMedia(objectId, 0)
    }

    @Test
    fun submitMediaFrameEnforcesQueuedByteCeilingAndDropsOldestDeterministically() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            // Each 16x16 RGBA8 frame is 1024 bytes. Budget of 2500 bytes holds at most 2 frames.
            val frameBytes = 16L * 16L * 4L
            val session = createTestViewerSession(
                http = dummyHttp(),
                scope = scope,
                deviceTier = DeviceTier.CONSTRAINED,
                maxMediaFrameQueueBytes = frameBytes * 2L + 100L,
            )
            val objectId = UUID.randomUUID()
            seedMediaObject(session, objectId, widthPx = 1024, heightPx = 512)

            // Verify CONSTRAINED tier capped the impl's resolved media texture dimensions to 256x256.
            val impl = session.mediaImplFor(objectId, 0)
            assertNotNull(impl)
            assertEquals(256, impl!!.textureWidth)
            assertEquals(256, impl.textureHeight)

            assertTrue(session.submitMediaFrame(objectId, 0, frameWithTag(16, 1)))
            assertEquals(frameBytes, session.mediaFrameQueueBytesUsed)

            assertTrue(session.submitMediaFrame(objectId, 0, frameWithTag(16, 2)))
            assertEquals(frameBytes * 2L, session.mediaFrameQueueBytesUsed)

            // Submitting a third frame must drop frame 1 (oldest) so total stays <= budget.
            assertTrue(session.submitMediaFrame(objectId, 0, frameWithTag(16, 3)))
            assertEquals(frameBytes * 2L, session.mediaFrameQueueBytesUsed)
            assertTrue(session.mediaFrameQueueBytesUsed <= session.mediaFrameQueueByteBudget)

            // Submitting a fourth frame must drop frame 2, leaving frames 3 and 4 in FIFO order.
            assertTrue(session.submitMediaFrame(objectId, 0, frameWithTag(16, 4)))
            assertEquals(frameBytes * 2L, session.mediaFrameQueueBytesUsed)

            // A single frame larger than the entire queue budget must be rejected without disturbing queued frames.
            val oversized = frameWithTag(32, 99) // 4096 bytes > 2148 bytes
            assertFalse(session.submitMediaFrame(objectId, 0, oversized))
            assertEquals(frameBytes * 2L, session.mediaFrameQueueBytesUsed)

            val drained = session.drainMediaFrames()
            assertEquals(2, drained.size)
            assertEquals(3.toByte(), drained[0].frame.rgba[0])
            assertEquals(4.toByte(), drained[1].frame.rgba[0])
            assertEquals(0L, session.mediaFrameQueueBytesUsed)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun deviceTierDefaultsAssignBoundedMediaQueueBudgetsAndPreserveHighEndResolution() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val constrained = createTestViewerSession(http = dummyHttp(), scope = scope, deviceTier = DeviceTier.CONSTRAINED)
            val standard = createTestViewerSession(http = dummyHttp(), scope = scope, deviceTier = DeviceTier.STANDARD)
            val highEnd = createTestViewerSession(http = dummyHttp(), scope = scope, deviceTier = DeviceTier.HIGH_END)

            assertEquals(DeviceTierDefaults.CONSTRAINED_MEDIA_FRAME_QUEUE_MAX_BYTES, constrained.mediaFrameQueueByteBudget)
            assertEquals(DeviceTierDefaults.STANDARD_MEDIA_FRAME_QUEUE_MAX_BYTES, standard.mediaFrameQueueByteBudget)
            assertEquals(DeviceTierDefaults.HIGH_END_MEDIA_FRAME_QUEUE_MAX_BYTES, highEnd.mediaFrameQueueByteBudget)
            assertTrue(constrained.mediaFrameQueueByteBudget < standard.mediaFrameQueueByteBudget)
            assertTrue(standard.mediaFrameQueueByteBudget < highEnd.mediaFrameQueueByteBudget)

            val objId = UUID.randomUUID()
            seedMediaObject(highEnd, objId, widthPx = 2048, heightPx = 1024)
            val impl = highEnd.mediaImplFor(objId, 0)
            assertNotNull(impl)
            assertEquals(2048, impl!!.textureWidth)
            assertEquals(1024, impl.textureHeight)
        } finally {
            scope.cancel()
        }
    }
}
