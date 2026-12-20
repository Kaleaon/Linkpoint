package app.linkpoint.core

import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.MediaEntry
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaPlaybackState
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaPlugin
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class MediaPlaybackTest {
    private val objectId = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val textureId = UUID.fromString("22222222-3333-4444-5555-666666666666")
    private val entry = MediaEntry(
        homeUrl = "https://example.com/",
        currentUrl = "https://example.com/page",
        autoPlay = true,
        autoLoop = true,
        widthPx = 512,
        heightPx = 256,
    )
    private val noAutoEntry = entry.copy(autoPlay = false)

    private fun impl() = ObjectMediaPlayback.newImpl(objectId, 0, textureId, entry)

    @Test fun autoPlayableNeedsAllThree() {
        assertTrue(ObjectMediaPlayback.isAutoPlayable(entry, true, true))
        assertFalse(ObjectMediaPlayback.isAutoPlayable(noAutoEntry, true, true))
        assertFalse(ObjectMediaPlayback.isAutoPlayable(entry, false, true))
        assertFalse(ObjectMediaPlayback.isAutoPlayable(entry, true, false))
    }

    @Test fun newImplNavigatesOnlyWhenAutoPlayable() {
        assertTrue(ObjectMediaPlayback.shouldNavigateOnEntry(entry, "", wasLoaded = false, updateFromSelf = false, true, true))
        assertFalse(ObjectMediaPlayback.shouldNavigateOnEntry(noAutoEntry, "", wasLoaded = false, updateFromSelf = false, true, true))
        assertFalse(ObjectMediaPlayback.shouldNavigateOnEntry(entry, "", wasLoaded = false, updateFromSelf = true, true, true))
    }

    @Test fun loadedImplNavigatesOnUrlChangeOnly() {
        assertTrue(ObjectMediaPlayback.shouldNavigateOnEntry(entry, "https://example.com/other", wasLoaded = true, updateFromSelf = false, true, true))
        assertFalse(ObjectMediaPlayback.shouldNavigateOnEntry(entry, "https://example.com/page", wasLoaded = true, updateFromSelf = false, true, true))
        assertFalse(ObjectMediaPlayback.shouldNavigateOnEntry(entry, "https://example.com/other", wasLoaded = true, updateFromSelf = true, true, true))
        assertFalse(ObjectMediaPlayback.shouldNavigateOnEntry(entry.copy(currentUrl = "", homeUrl = ""), "", wasLoaded = true, updateFromSelf = false, true, true))
    }

    @Test fun effectiveUrlFallsBackToHome() {
        assertEquals("https://example.com/page", ObjectMediaPlayback.effectiveUrl(entry))
        assertEquals("https://example.com/", ObjectMediaPlayback.effectiveUrl(entry.copy(currentUrl = "")))
    }

    @Test fun textureSizeUsesEntryThenNaturalThenDefault() {
        assertEquals(512 to 256, ObjectMediaPlayback.resolveTextureSize(512, 256, 0, 0, lowPriority = false))
        assertEquals(512 to 256, ObjectMediaPlayback.resolveTextureSize(0, 0, 512, 256, lowPriority = false))
        assertEquals(1024 to 1024, ObjectMediaPlayback.resolveTextureSize(0, 0, 0, 0, lowPriority = false))
    }

    @Test fun textureSizeIsAlwaysPowerOfTwoAndClamped() {
        assertEquals(512 to 512, ObjectMediaPlayback.resolveTextureSize(300, 300, 0, 0, lowPriority = false))
        assertEquals(2048 to 2048, ObjectMediaPlayback.resolveTextureSize(3000, 3000, 0, 0, lowPriority = false))
        assertEquals(2048 to 1024, ObjectMediaPlayback.resolveTextureSize(2048, 1000, 0, 0, lowPriority = false))
    }

    @Test fun lowPriorityHalvesUntil256() {
        assertEquals(256 to 128, ObjectMediaPlayback.resolveTextureSize(1024, 512, 0, 0, lowPriority = true))
        assertEquals(256 to 256, ObjectMediaPlayback.resolveTextureSize(256, 256, 0, 0, lowPriority = true))
    }

    @Test fun entrySizeOver2048IsInvalid() {
        assertFalse(ObjectMediaPlayback.isValidEntrySize(2049, 256))
        assertFalse(ObjectMediaPlayback.isValidEntrySize(256, 2049))
        assertTrue(ObjectMediaPlayback.isValidEntrySize(2048, 2048))
        assertTrue(ObjectMediaPlayback.isValidEntrySize(0, 0))
    }

    @Test fun pluginFromContentType() {
        assertEquals(MediaPlugin.WEB, ObjectMediaPlayback.resolvePlugin("https://example.com/", "text/html"))
        assertEquals(MediaPlugin.WEB, ObjectMediaPlayback.resolvePlugin("https://example.com/", "text/html; charset=utf-8"))
        assertEquals(MediaPlugin.VIDEO, ObjectMediaPlayback.resolvePlugin("https://example.com/v.mp4", "video/mp4"))
        assertEquals(MediaPlugin.VIDEO, ObjectMediaPlayback.resolvePlugin("https://example.com/a.mp3", "audio/mpeg"))
        assertEquals(MediaPlugin.UNKNOWN, ObjectMediaPlayback.resolvePlugin("https://example.com/i.png", "image/png"))
    }

    @Test fun pluginFromSchemeWithoutType() {
        assertEquals(MediaPlugin.UNKNOWN, ObjectMediaPlayback.resolvePlugin("https://example.com/", null))
        assertEquals(MediaPlugin.WEB, ObjectMediaPlayback.resolvePlugin("data:text/html,hi", null))
        assertEquals(MediaPlugin.WEB, ObjectMediaPlayback.resolvePlugin("file:///x.html", null))
        assertEquals(MediaPlugin.VIDEO, ObjectMediaPlayback.resolvePlugin("libvlc://x", null))
        assertEquals(MediaPlugin.UNKNOWN, ObjectMediaPlayback.resolvePlugin("rtsp://example.com/x", null))
    }

    @Test fun navigatePayloadHasNoVerb() {
        val payload = ObjectMediaPlayback.navigatePayload(objectId, 2, "https://example.com/page")
        assertEquals(objectId, payload["object_id"])
        assertEquals("https://example.com/page", payload["current_url"])
        assertEquals(2, payload["texture_index"])
        assertFalse(payload.containsKey("verb"))
    }

    @Test fun permitsInteractFollowsBits() {
        assertTrue(ObjectMediaPlayback.permitsInteract(ObjectMediaPlayback.PERM_ALL, isOwner = false, isGroupMember = false))
        assertTrue(ObjectMediaPlayback.permitsInteract(ObjectMediaPlayback.PERM_OWNER, isOwner = true, isGroupMember = false))
        assertFalse(ObjectMediaPlayback.permitsInteract(ObjectMediaPlayback.PERM_OWNER, isOwner = false, isGroupMember = true))
        assertTrue(ObjectMediaPlayback.permitsInteract(ObjectMediaPlayback.PERM_GROUP, isOwner = false, isGroupMember = true))
        assertFalse(ObjectMediaPlayback.permitsInteract(0, isOwner = true, isGroupMember = true))
    }

    @Test fun navigationAllowedNeedsWhitelistAndPerms() {
        val whitelisted = entry.copy(whitelistEnable = true, whitelist = listOf("https://example.com/"))
        assertTrue(ObjectMediaPlayback.isNavigationAllowed(whitelisted, "https://example.com/page", isOwner = false, isGroupMember = false))
        assertFalse(ObjectMediaPlayback.isNavigationAllowed(whitelisted, "https://evil.example/", isOwner = false, isGroupMember = false))
        assertTrue(ObjectMediaPlayback.isNavigationAllowed(entry, "https://example.com/page", isOwner = false, isGroupMember = false))
        val permsNone = entry.copy(permsInteract = 0)
        assertFalse(ObjectMediaPlayback.isNavigationAllowed(permsNone, "https://example.com/page", isOwner = true, isGroupMember = true))
        val ownerOnly = entry.copy(permsInteract = ObjectMediaPlayback.PERM_OWNER)
        assertTrue(ObjectMediaPlayback.isNavigationAllowed(ownerOnly, "https://example.com/page", isOwner = true, isGroupMember = false))
        assertFalse(ObjectMediaPlayback.isNavigationAllowed(ownerOnly, "https://example.com/page", isOwner = false, isGroupMember = false))
    }

    @Test fun firstClickNeedsFocusOrFlagAndSetting() {
        assertTrue(ObjectMediaPlayback.firstClickShouldInteract(focused = true, firstClickInteract = false, settingAllows = false))
        assertTrue(ObjectMediaPlayback.firstClickShouldInteract(focused = false, firstClickInteract = true, settingAllows = true))
        assertFalse(ObjectMediaPlayback.firstClickShouldInteract(focused = false, firstClickInteract = true, settingAllows = false))
        assertFalse(ObjectMediaPlayback.firstClickShouldInteract(focused = false, firstClickInteract = false, settingAllows = true))
    }

    @Test fun newImplDefaults() {
        val s = impl()
        assertEquals(MediaPlaybackState.IDLE, s.state)
        assertEquals("", s.currentUrl)
        assertEquals("https://example.com/", s.homeUrl)
        assertEquals(512, s.textureWidth)
        assertEquals(256, s.textureHeight)
        assertTrue(s.needsNewTexture)
        assertFalse(s.hasSource)
        assertEquals(0xFFFFFFFF.toInt(), s.backgroundColorArgb)
    }

    @Test fun entryArrivalStartsAutoPlayableImpl() {
        val next = ObjectMediaPlayback.onEntryArrived(impl(), entry, wasLoaded = false, updateFromSelf = false, true, true)
        assertNotNull(next)
        assertEquals(MediaPlaybackState.LOADING, next!!.state)
        assertEquals("https://example.com/page", next.currentUrl)
    }

    @Test fun entryArrivalWithoutUrlUnloads() {
        assertNull(ObjectMediaPlayback.onEntryArrived(impl(), entry.copy(currentUrl = "", homeUrl = ""), wasLoaded = true, updateFromSelf = false, true, true))
    }

    @Test fun entryArrivalResolvesNewSize() {
        val next = ObjectMediaPlayback.onEntryArrived(impl(), entry.copy(widthPx = 1024, heightPx = 1024), wasLoaded = true, updateFromSelf = false, true, true)
        assertNotNull(next)
        assertEquals(1024, next!!.textureWidth)
        assertTrue(next.needsNewTexture)
    }

    @Test fun playPauseStartStop() {
        val playing = ObjectMediaPlayback.play(impl())
        assertEquals(MediaPlaybackState.PLAYING, playing.state)
        assertTrue(playing.hasSource)
        assertNull(playing.previousState)
        assertEquals(MediaPlaybackState.PAUSED, ObjectMediaPlayback.pause(playing).state)
        assertEquals(MediaPlaybackState.STOPPED, ObjectMediaPlayback.stop(playing).state)
    }

    @Test fun pauseAndStartWithoutSourceOnlyRemember() {
        val paused = ObjectMediaPlayback.pause(impl())
        assertEquals(MediaPlaybackState.IDLE, paused.state)
        assertEquals(MediaPlaybackState.PAUSED, paused.previousState)
        val started = ObjectMediaPlayback.start(impl())
        assertEquals(MediaPlaybackState.IDLE, started.state)
        assertEquals(MediaPlaybackState.PLAYING, started.previousState)
    }

    @Test fun seekRemembersTimeWithoutSource() {
        assertEquals(42.5f, ObjectMediaPlayback.seek(impl(), 42.5f).previousTime)
    }

    @Test fun navigateToLoadsAndFlagsPluginChange() {
        val loading = ObjectMediaPlayback.navigateTo(impl(), "https://example.com/v.mp4", MediaPlugin.VIDEO)
        assertEquals(MediaPlaybackState.LOADING, loading.state)
        assertEquals("https://example.com/v.mp4", loading.currentUrl)
        assertEquals(MediaPlugin.VIDEO, loading.plugin)
        assertTrue(loading.needsNewTexture)
        assertEquals(0f, loading.previousTime)
    }

    @Test fun navigateToSamePluginKeepsTexture() {
        val cleared = ObjectMediaPlayback.onTextureCreated(impl())
        assertFalse(cleared.needsNewTexture)
        val again = ObjectMediaPlayback.navigateTo(cleared, "https://example.com/other", MediaPlugin.UNKNOWN)
        assertFalse(again.needsNewTexture)
    }

    @Test fun firstFrameStartsLoadingImpl() {
        val loading = ObjectMediaPlayback.navigateTo(impl(), "https://example.com/page", MediaPlugin.WEB)
        assertEquals(MediaPlaybackState.PLAYING, ObjectMediaPlayback.onFrameArrived(loading).state)
        assertEquals(MediaPlaybackState.PAUSED, ObjectMediaPlayback.onFrameArrived(ObjectMediaPlayback.pause(ObjectMediaPlayback.play(impl()))).state)
    }

    @Test fun unloadAndPluginExit() {
        val unloaded = ObjectMediaPlayback.unload(ObjectMediaPlayback.play(impl()))
        assertEquals(MediaPlaybackState.IDLE, unloaded.state)
        assertEquals("", unloaded.currentUrl)
        assertFalse(unloaded.hasSource)
        val exited = ObjectMediaPlayback.onPluginExited(ObjectMediaPlayback.play(impl()))
        assertFalse(exited.hasSource)
        assertTrue(exited.needsNewTexture)
        assertEquals(MediaPlaybackState.IDLE, exited.state)
    }

    @Test fun bounceBackPrefersCurrentThenHomeThenFails() {
        val (toCurrent, url1) = ObjectMediaPlayback.bounceBack(impl().copy(currentUrl = "https://example.com/page"))
        assertEquals("https://example.com/page", url1)
        assertEquals(MediaPlaybackState.LOADING, toCurrent.state)
        val (toHome, url2) = ObjectMediaPlayback.bounceBack(impl())
        assertEquals("https://example.com/", url2)
        assertEquals(MediaPlaybackState.LOADING, toHome.state)
        val (failed, url3) = ObjectMediaPlayback.bounceBack(impl().copy(homeUrl = ""))
        assertNull(url3)
        assertTrue(failed.failed)
        assertEquals(MediaPlaybackState.IDLE, failed.state)
    }

    @Test fun frameValidation() {
        val good = ObjectMediaPlayback.MediaFrame(512, 256, 0, 0, 512, 256, ByteArray(512 * 256 * 4))
        assertTrue(good.isValid)
        val rect = ObjectMediaPlayback.MediaFrame(512, 256, 10, 20, 64, 32, ByteArray(64 * 32 * 4))
        assertTrue(rect.isValid)
        assertFalse(ObjectMediaPlayback.MediaFrame(512, 256, 500, 0, 64, 32, ByteArray(64 * 32 * 4)).isValid)
        assertFalse(ObjectMediaPlayback.MediaFrame(512, 256, 0, 0, 64, 32, ByteArray(64 * 32 * 3)).isValid)
        assertFalse(ObjectMediaPlayback.MediaFrame(0, 256, 0, 0, 64, 32, ByteArray(64 * 32 * 4)).isValid)
    }

    @Test fun renderTierPolicyDefinesMediaTextureDimensionCeilings() {
        assertEquals(256, RenderTierPolicy.forTier(DeviceTier.CONSTRAINED).maxMediaTextureDimension)
        assertEquals(1024, RenderTierPolicy.forTier(DeviceTier.STANDARD).maxMediaTextureDimension)
        assertEquals(2048, RenderTierPolicy.forTier(DeviceTier.HIGH_END).maxMediaTextureDimension)
        assertEquals(RenderTierPolicy.CONSTRAINED.maxMediaTextureDimension, DeviceTierDefaults.CONSTRAINED.maxMediaTextureDimension)
        assertEquals(RenderTierPolicy.STANDARD.maxMediaTextureDimension, DeviceTierDefaults.STANDARD.maxMediaTextureDimension)
        assertEquals(RenderTierPolicy.HIGH_END.maxMediaTextureDimension, DeviceTierDefaults.HIGH_END.maxMediaTextureDimension)
    }

    @Test fun resolveTextureSizeRespectsDeviceTierCeilings() {
        val constrainedCap = RenderTierPolicy.forTier(DeviceTier.CONSTRAINED).maxMediaTextureDimension
        val standardCap = RenderTierPolicy.forTier(DeviceTier.STANDARD).maxMediaTextureDimension
        val highEndCap = RenderTierPolicy.forTier(DeviceTier.HIGH_END).maxMediaTextureDimension

        // Unset dimensions default to min(DEFAULT_TEXTURE_SIZE, tierCap).
        assertEquals(256 to 256, ObjectMediaPlayback.resolveTextureSize(0, 0, 0, 0, lowPriority = false, maxTextureDimension = constrainedCap))
        assertEquals(1024 to 1024, ObjectMediaPlayback.resolveTextureSize(0, 0, 0, 0, lowPriority = false, maxTextureDimension = standardCap))
        assertEquals(1024 to 1024, ObjectMediaPlayback.resolveTextureSize(0, 0, 0, 0, lowPriority = false, maxTextureDimension = highEndCap))

        // Large requested dimensions clamp to each tier's ceiling.
        assertEquals(256 to 256, ObjectMediaPlayback.resolveTextureSize(2048, 2048, 0, 0, lowPriority = false, maxTextureDimension = constrainedCap))
        assertEquals(256 to 128, ObjectMediaPlayback.resolveTextureSize(1024, 128, 0, 0, lowPriority = false, maxTextureDimension = constrainedCap))
        assertEquals(128 to 64, ObjectMediaPlayback.resolveTextureSize(128, 64, 0, 0, lowPriority = false, maxTextureDimension = constrainedCap))
        assertEquals(1024 to 1024, ObjectMediaPlayback.resolveTextureSize(2048, 2048, 0, 0, lowPriority = false, maxTextureDimension = standardCap))
        assertEquals(2048 to 2048, ObjectMediaPlayback.resolveTextureSize(2048, 2048, 0, 0, lowPriority = false, maxTextureDimension = highEndCap))
        assertEquals(2048 to 1024, ObjectMediaPlayback.resolveTextureSize(2048, 1000, 0, 0, lowPriority = false, maxTextureDimension = highEndCap))
    }

    @Test fun newImplAndOnEntryArrivedClampToTierCeiling() {
        val constrainedCap = RenderTierPolicy.forTier(DeviceTier.CONSTRAINED).maxMediaTextureDimension
        val standardCap = RenderTierPolicy.forTier(DeviceTier.STANDARD).maxMediaTextureDimension
        val highEndCap = RenderTierPolicy.forTier(DeviceTier.HIGH_END).maxMediaTextureDimension

        val bigEntry = entry.copy(widthPx = 2048, heightPx = 1024)
        val constrainedImpl = ObjectMediaPlayback.newImpl(objectId, 0, textureId, bigEntry, maxTextureDimension = constrainedCap)
        assertEquals(256, constrainedImpl.textureWidth)
        assertEquals(256, constrainedImpl.textureHeight)

        val standardImpl = ObjectMediaPlayback.newImpl(objectId, 0, textureId, bigEntry, maxTextureDimension = standardCap)
        assertEquals(1024, standardImpl.textureWidth)
        assertEquals(1024, standardImpl.textureHeight)

        val highEndImpl = ObjectMediaPlayback.newImpl(objectId, 0, textureId, bigEntry, maxTextureDimension = highEndCap)
        assertEquals(2048, highEndImpl.textureWidth)
        assertEquals(1024, highEndImpl.textureHeight)

        val updated = ObjectMediaPlayback.onEntryArrived(
            state = constrainedImpl,
            entry = entry.copy(widthPx = 0, heightPx = 0),
            wasLoaded = true,
            updateFromSelf = false,
            parcelMediaAutoPlayEnabled = true,
            tentativeAutoPlay = true,
            maxTextureDimension = constrainedCap,
        )
        assertNotNull(updated)
        assertEquals(256, updated!!.textureWidth)
        assertEquals(256, updated.textureHeight)
    }

    @Test fun focusAndUnfocusHelpersToggleFocusedFlag() {
        val initial = impl()
        assertFalse(initial.focused)

        val focused = ObjectMediaPlayback.focus(initial)
        assertTrue(focused.focused)
        assertEquals(focused, ObjectMediaPlayback.focus(focused))

        val unfocused = ObjectMediaPlayback.unfocus(focused)
        assertFalse(unfocused.focused)
        assertEquals(unfocused, ObjectMediaPlayback.unfocus(unfocused))
    }

    @Test fun viewerSessionFocusObjectMediaMaintainsSingleFocusAndCreatesMissingImpl() {
        val dummyHttp = object : Http {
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
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val session = createTestViewerSession(http = dummyHttp, scope = scope)
            val objAId = UUID.randomUUID()
            val objBId = UUID.randomUUID()
            val entryA0 = MediaEntry(homeUrl = "https://example.invalid/a0", firstClickInteract = false)
            val entryA1 = MediaEntry(homeUrl = "https://example.invalid/a1", firstClickInteract = false)
            val entryB0 = MediaEntry(homeUrl = "https://example.invalid/b0", firstClickInteract = false)

            session.scene.putForTest(
                SimObject(
                    localId = 101L,
                    fullId = objAId,
                    position = Vec3.ZERO,
                    mediaEntries = listOf(entryA0, entryA1),
                ),
            )
            session.scene.putForTest(
                SimObject(
                    localId = 102L,
                    fullId = objBId,
                    position = Vec3.ZERO,
                    mediaTextureIds = listOf(UUID.randomUUID()),
                    mediaEntries = listOf(entryB0),
                ),
            )

            // Focusing a face with a MediaEntry but no MediaImplState creates and focuses it.
            assertNull(session.mediaImplFor(objAId, 0))
            session.focusObjectMedia(objAId, 0)
            assertTrue(session.mediaImplFor(objAId, 0)?.focused == true)

            // Focusing another face on the same object clears focus on the previous face.
            session.focusObjectMedia(objAId, 1)
            assertFalse(session.mediaImplFor(objAId, 0)?.focused == true)
            assertTrue(session.mediaImplFor(objAId, 1)?.focused == true)

            // Focusing a face on a different object clears focus on the first object.
            session.focusObjectMedia(objBId, 0)
            assertFalse(session.mediaImplFor(objAId, 1)?.focused == true)
            assertTrue(session.mediaImplFor(objBId, 0)?.focused == true)

            // Focusing a face with no MediaEntry clears prior focus without creating a bogus impl.
            session.focusObjectMedia(objBId, 2)
            assertFalse(session.mediaImplFor(objBId, 0)?.focused == true)
            assertNull(session.mediaImplFor(objBId, 2))

            // Refocusing and clearing clears all active focus.
            session.focusObjectMedia(objBId, 0)
            assertTrue(session.mediaImplFor(objBId, 0)?.focused == true)
            session.clearObjectMediaFocus()
            assertFalse(session.mediaImplFor(objBId, 0)?.focused == true)
        } finally {
            scope.cancel()
        }
    }
}
