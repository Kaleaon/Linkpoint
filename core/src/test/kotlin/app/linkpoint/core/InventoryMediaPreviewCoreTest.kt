package app.linkpoint.core

import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class InventoryMediaPreviewCoreTest {
    private val tone: ByteArray = javaClass.getResourceAsStream("/mock/tone.ogg")!!.readBytes()
    private val cap = "http://sim.test/ViewerAsset"

    @Test
    fun soundFetcherFetchReturnsDurationAndForceRetryBypassesCooldown() = runBlocking {
        val attempts = AtomicInteger(0)
        val http = FakeHttp { _, _ ->
            if (attempts.incrementAndGet() == 1) {
                HttpResponse(503, ByteArray(0))
            } else {
                HttpResponse(200, tone)
            }
        }
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = SoundFetcher(http, sc, { cap }, retryAfterMs = 60_000L)
            val soundId = UUID.randomUUID()

            val first = fetcher.fetch(soundId)
            assertTrue("first fetch should fail on HTTP 503", first.isFailure)
            assertEquals(1, attempts.get())

            // Without forceRetry, cooldown returns cached failure without hitting network again.
            val cooled = fetcher.fetch(soundId, forceRetry = false)
            assertTrue("non-forced retry during cooldown should still fail", cooled.isFailure)
            assertEquals(1, attempts.get())

            // With forceRetry = true, cooldown is bypassed and succeeds with parsed OggInfo duration.
            val retried = fetcher.fetch(soundId, forceRetry = true)
            assertTrue("forced retry should succeed", retried.isSuccess)
            assertEquals(2, attempts.get())
            val sound = retried.getOrThrow()
            assertTrue("expected ~500ms duration, got ${sound.info.durationMs}", sound.info.durationMs in 470L..530L)
            assertTrue(fetcher.isReady(soundId))
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun soundFetcherFetchFailsCleanlyWithoutCapability() = runBlocking {
        val http = FakeHttp { _, _ -> HttpResponse(200, tone) }
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = SoundFetcher(http, sc, { null })
            val result = fetcher.fetch(UUID.randomUUID())
            assertTrue(result.isFailure)
            assertEquals(0, http.requests.size)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun sceneStoreLocalPreviewAnimationOverlaysServerAnimationsAndRestoresCleanly() {
        val store = SceneStore()
        val avatarId = UUID.randomUUID()
        val standAnim = UUID.randomUUID()
        val blinkAnim = UUID.randomUUID()
        val previewAnim = UUID.randomUUID()
        val sourceObj = UUID.randomUUID()

        store.applyAvatarAnimation(
            avatarId = avatarId,
            animations = listOf(standAnim),
            animationSources = listOf(sourceObj),
            animationSequences = listOf(standAnim to 10),
        )

        val before = store.avatarAppearance(avatarId)
        assertNotNull(before)
        assertEquals(listOf(standAnim), before!!.animations)
        assertNull(store.localPreviewAnimation(avatarId))

        // Starting local preview overlays previewAnim with a monotonic high-range sequence number.
        store.setLocalPreviewAnimation(avatarId, previewAnim)
        assertEquals(previewAnim, store.localPreviewAnimation(avatarId))
        val during = store.avatarAppearance(avatarId)!!
        val firstPreviewSeq = SceneStore.LOCAL_PREVIEW_SEQ_BASE
        assertEquals(listOf(standAnim, previewAnim), during.animations)
        assertEquals(listOf(standAnim to 10, previewAnim to firstPreviewSeq), during.animationSequences)
        assertEquals(listOf(sourceObj), during.animationSources)

        // Incoming server AvatarAnimation updates keep the local preview overlay active on top
        // with the exact same preview sequence ID so playback does not restart.
        store.applyAvatarAnimation(
            avatarId = avatarId,
            animations = listOf(standAnim, blinkAnim),
            animationSources = listOf(sourceObj),
            animationSequences = listOf(standAnim to 10, blinkAnim to 12),
        )
        val afterServerUpdate = store.avatarAppearance(avatarId)!!
        assertEquals(listOf(standAnim, blinkAnim, previewAnim), afterServerUpdate.animations)
        assertEquals(
            listOf(standAnim to 10, blinkAnim to 12, previewAnim to firstPreviewSeq),
            afterServerUpdate.animationSequences,
        )

        // Explicitly re-triggering setLocalPreviewAnimation advances the preview sequence ID.
        store.setLocalPreviewAnimation(avatarId, previewAnim)
        val afterRetrigger = store.avatarAppearance(avatarId)!!
        assertEquals(listOf(standAnim, blinkAnim, previewAnim), afterRetrigger.animations)
        assertEquals(
            listOf(standAnim to 10, blinkAnim to 12, previewAnim to (firstPreviewSeq + 1)),
            afterRetrigger.animationSequences,
        )

        // Clearing local preview restores exact server animations and sequences.
        store.clearLocalPreviewAnimation(avatarId)
        assertNull(store.localPreviewAnimation(avatarId))
        val restored = store.avatarAppearance(avatarId)!!
        assertEquals(listOf(standAnim, blinkAnim), restored.animations)
        assertEquals(listOf(standAnim to 10, blinkAnim to 12), restored.animationSequences)

        // SceneStore.clear() (region change / disconnect) clears any active local preview.
        store.setLocalPreviewAnimation(avatarId, previewAnim)
        assertEquals(previewAnim, store.localPreviewAnimation(avatarId))
        store.clear()
        assertNull(store.localPreviewAnimation(avatarId))
        assertNull(store.avatarAppearance(avatarId))
    }

    @Test
    fun playSoundInWorldReturnsFalseWhenDisconnectedAndEmitsSoundTriggerWhenConnected() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(http, sc)
            try {
                val soundId = UUID.randomUUID()
                assertFalse("disconnected session must not send SoundTrigger", session.playSoundInWorld(soundId))
                assertFalse("null UUID must not send SoundTrigger", session.playSoundInWorld(Messages.NULL_UUID))
                assertFalse("no SoundTrigger should arrive while disconnected", Msg.SoundTrigger in grid.packetsReceived)

                val loginResult = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Preview Tester", "pw", deviceId = "preview-test"),
                )
                session.connect(loginResult)
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                val sent = session.playSoundInWorld(soundId, gain = 0.85f)
                assertTrue("connected session should send SoundTrigger", sent)
                assertFalse("null UUID must still be rejected when connected", session.playSoundInWorld(Messages.NULL_UUID))

                grid.awaitCondition(timeoutMs = 3_000L, what = "Msg.SoundTrigger packet") {
                    Msg.SoundTrigger in it.packetsReceived
                }
                assertTrue("MockGrid should receive Msg.SoundTrigger", Msg.SoundTrigger in grid.packetsReceived)

                // Also verify Messages.soundTrigger wire format round-trip for the exact payload fields.
                val selfId = session.selfId!!
                val handle = session.region.value!!.handle
                val pos = session.agentPosition.value ?: Vec3(128f, 128f, 30f)
                val out = Messages.soundTrigger(soundId, selfId, selfId, Messages.NULL_UUID, handle, pos, 0.85f)
                val parsed = Messages.parse(Msg.SoundTrigger, out.body) as Incoming.SoundTrigger
                assertEquals(soundId, parsed.soundId)
                assertEquals(selfId, parsed.ownerId)
                assertEquals(selfId, parsed.objectId)
                assertEquals(handle, parsed.regionHandle)
                assertEquals(pos.x, parsed.position[0], 0.01f)
                assertEquals(pos.y, parsed.position[1], 0.01f)
                assertEquals(pos.z, parsed.position[2], 0.01f)
                assertEquals(0.85f, parsed.gain, 0.001f)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }
}
