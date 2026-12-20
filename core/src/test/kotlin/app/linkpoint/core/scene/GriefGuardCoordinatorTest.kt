package app.linkpoint.core.scene

import app.linkpoint.core.audio.Listener
import app.linkpoint.core.audio.SoundAssets
import app.linkpoint.core.audio.SoundBackend
import app.linkpoint.core.audio.SoundEvent
import app.linkpoint.core.audio.SoundScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class GriefGuardCoordinatorTest {

    private class RecordingSoundBackend : SoundBackend {
        val playing = LinkedHashMap<Int, Pair<UUID, Boolean>>()
        val stopped = ArrayList<Int>()

        override fun play(
            channel: Int,
            soundId: UUID,
            loop: Boolean,
            left: Float,
            right: Float,
            nonSpatial: Boolean,
        ) {
            playing[channel] = soundId to nonSpatial
        }

        override fun play(channel: Int, soundId: UUID, loop: Boolean, left: Float, right: Float) {
            play(channel, soundId, loop, left, right, nonSpatial = false)
        }

        override fun setVolume(channel: Int, left: Float, right: Float) = Unit

        override fun stop(channel: Int) {
            val _ = playing.remove(channel)
            val _ = stopped.add(channel)
        }
    }

    private object AlwaysReadySoundAssets : SoundAssets {
        override fun request(soundId: UUID) = Unit
        override fun isReady(soundId: UUID): Boolean = true
    }

    @Test
    fun particleFloodQuarantinesTemporarilyWithinTwoSecondsAndNeverQuarantinesSelf() {
        var nowMs = 10_000L
        val selfId = UUID.randomUUID()
        val grieferObj = UUID.randomUUID()
        val grieferOwner = UUID.randomUUID()
        val store = AssetBlacklistStore()
        val coordinator = GriefGuardCoordinator(
            blacklistStore = store,
            clock = { nowMs },
            selfAvatarIdProvider = { selfId },
            regionNameProvider = { "Club Sandbox" },
            nameResolver = { if (it == grieferOwner) "Flood Griefer" else null },
        )

        // Self avatar and self attachment are never quarantined even under extreme sprite counts.
        assertNull(
            coordinator.recordParticleEmission(
                objectId = selfId,
                ownerId = selfId,
                spriteCount = 400,
                maxParticles = 400,
                isSelfAttachment = false,
            ),
        )
        assertNull(
            coordinator.recordParticleEmission(
                objectId = UUID.randomUUID(),
                ownerId = selfId,
                spriteCount = 400,
                maxParticles = 400,
                isSelfAttachment = true,
            ),
        )
        assertTrue(store.state.value.isEmpty)

        // First frame above threshold starts rolling streak without false-positive instant quarantine.
        assertNull(
            coordinator.recordParticleEmission(
                objectId = grieferObj,
                ownerId = grieferOwner,
                spriteCount = 300,
                maxParticles = 400,
                objectName = "Particle Bomb",
                position = Vec3(128f, 120f, 25f),
            ),
        )
        assertFalse(store.isBlacklisted(grieferObj))

        // Sustained emission within 2 seconds triggers temporary quarantine.
        nowMs += 1_100L
        val incident = coordinator.recordParticleEmission(
            objectId = grieferObj,
            ownerId = grieferOwner,
            spriteCount = 300,
            maxParticles = 400,
            objectName = "Particle Bomb",
            position = Vec3(128f, 120f, 25f),
        )
        assertNotNull(incident)
        assertEquals(GriefGuardAnomalyKind.PARTICLE_FLOOD, incident!!.reason)
        assertEquals(grieferObj, incident.targetId)
        assertEquals(grieferOwner, incident.offenderId)
        assertEquals("Flood Griefer", incident.offenderName)
        assertEquals("Club Sandbox", incident.regionName)
        assertTrue(store.state.value.isTemporary(grieferObj))
        assertFalse(store.state.value.isPermanent(grieferObj))
    }

    @Test
    fun soundTriggerSpammerIsQuarantinedAndPanicShieldMutesOnlyNonHud3dSounds() {
        var nowMs = 5_000L
        val selfId = UUID.randomUUID()
        val spammerObj = UUID.randomUUID()
        val spammerOwner = UUID.randomUUID()
        val spamSound = UUID.randomUUID()
        val hudObjId = UUID.randomUUID()
        val hudSound = UUID.randomUUID()
        val worldObjId = UUID.randomUUID()
        val worldSound = UUID.randomUUID()
        val store = AssetBlacklistStore()
        val coordinator = GriefGuardCoordinator(
            blacklistStore = store,
            clock = { nowMs },
            selfAvatarIdProvider = { selfId },
            regionNameProvider = { "Concert Stage" },
        )
        var panicMute = false
        val backend = RecordingSoundBackend()
        val soundScene = SoundScene(
            backend = backend,
            assets = AlwaysReadySoundAssets,
            clock = { nowMs },
            localAvatarId = { selfId },
            blacklistedSoundIds = { store.state.value.soundIds },
            griefGuard = coordinator,
            quarantinedObjectAndOwnerIds = { store.state.value.objectAndAvatarIds },
            muteNonHud3dSounds = { panicMute },
        )

        // Rapid-fire SoundEvent.Trigger burst within 2s quarantines the spamming object.
        repeat(coordinator.config.soundTriggerBurstThreshold) { i ->
            nowMs += 50L
            soundScene.onEvent(
                SoundEvent.Trigger(
                    soundId = spamSound,
                    objectId = spammerObj,
                    ownerId = spammerOwner,
                    position = Vec3(128f, 128f, 25f),
                    gain = 1f,
                ),
            )
            if (i < coordinator.config.soundTriggerBurstThreshold - 1) {
                assertFalse(store.state.value.isTemporary(spammerObj))
            }
        }

        assertTrue(store.state.value.isTemporary(spammerObj))
        assertEquals(1, coordinator.state.value.incidents.size)
        assertEquals(GriefGuardAnomalyKind.SOUND_SPAM, coordinator.state.value.incidents.first().reason)

        // Build scene with self avatar, worn local HUD sound, and a non-HUD world object sound.
        val scene = SceneStore()
        scene.putForTest(
            SimObject(
                localId = 1L,
                fullId = selfId,
                pcode = PCode.AVATAR,
                position = Vec3(128f, 128f, 25f),
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 2L,
                fullId = hudObjId,
                parentId = 1L,
                attachmentPoint = AttachmentPoint.HUD_CENTER,
                position = Vec3.ZERO,
                sound = ObjectSound(soundId = hudSound, gain = 1f, flags = SoundFlags.LOOP, radius = 0f),
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 3L,
                fullId = worldObjId,
                ownerId = UUID.randomUUID(),
                position = Vec3(129f, 128f, 25f),
                sound = ObjectSound(soundId = worldSound, gain = 1f, flags = SoundFlags.LOOP, radius = 0f),
            ),
        )

        val listener = Listener(position = Vec3(128f, 128f, 25f))
        soundScene.tick(listener, scene)
        assertEquals(2, backend.playing.size)

        // Enable Panic Shield mute -> world 3D sound stops immediately, worn local HUD sound stays audible.
        panicMute = true
        soundScene.tick(listener, scene)
        assertEquals(1, backend.playing.size)
        val remaining = backend.playing.values.single()
        assertEquals(hudSound, remaining.first)
        assertTrue(remaining.second)

        // Disable Panic Shield mute -> world 3D sound resumes cleanly.
        panicMute = false
        soundScene.tick(listener, scene)
        assertEquals(2, backend.playing.size)
    }

    @Test
    fun crasherArcSpikeAndAttachmentBurstQuarantineNonSelfOnly() {
        var nowMs = 20_000L
        val selfId = UUID.randomUUID()
        val crasherId = UUID.randomUUID()
        val burstId = UUID.randomUUID()
        val store = AssetBlacklistStore()
        val coordinator = GriefGuardCoordinator(
            blacklistStore = store,
            clock = { nowMs },
            selfAvatarIdProvider = { selfId },
            regionNameProvider = { "Welcome Hub" },
        )

        val selfAvatar = SimObject(localId = 10L, fullId = selfId, pcode = PCode.AVATAR)
        val crasherAvatar = SimObject(localId = 11L, fullId = crasherId, pcode = PCode.AVATAR)
        val heavyAttachment = SimObject(
            localId = 100L,
            fullId = UUID.randomUUID(),
            parentId = 11L,
            sculpt = SculptInfo(UUID.randomUUID(), type = 5),
        )

        // Self avatar with extreme complexity is never JellyDolled or quarantined.
        val selfReport = AvatarComplexity.evaluate(
            avatar = selfAvatar,
            bodyAttachments = listOf(heavyAttachment.copy(parentId = 10L)),
            triangleLookup = { 200_000 },
            isSelf = true,
            forceJellyDoll = true,
        )
        assertFalse(selfReport.isJellyDoll)
        assertFalse(selfReport.isCrasherSpike)
        assertNull(coordinator.recordAvatarComplexity(selfId, selfReport, isSelf = true))

        // Crasher avatar exceeds crasher ARC ceiling -> forced JellyDoll & temporary quarantine.
        val crasherReport = AvatarComplexity.evaluate(
            avatar = crasherAvatar,
            bodyAttachments = listOf(heavyAttachment),
            triangleLookup = { 200_000 },
            maxComplexity = 120_000,
            isSelf = false,
            override = AvatarRenderOverride.ALWAYS_RENDER,
        )
        assertTrue(crasherReport.isCrasherSpike)
        assertTrue(crasherReport.isJellyDoll)
        val crasherIncident = coordinator.recordAvatarComplexity(
            avatarId = crasherId,
            report = crasherReport,
            avatarName = "Crasher Bot",
            position = Vec3(64f, 64f, 22f),
        )
        assertNotNull(crasherIncident)
        assertEquals(GriefGuardAnomalyKind.AVATAR_CRASHER_ARC, crasherIncident!!.reason)
        assertTrue(coordinator.isAvatarQuarantined(crasherId))
        assertTrue(store.state.value.isTemporary(crasherId))

        // Rapid attachment burst triggers quarantine within 2s window.
        val initialBurstReport = AvatarComplexityReport(
            avatarId = burstId,
            localId = 12L,
            score = 20_000,
            attachmentCount = 2,
            triangleEstimate = 5_000,
            isJellyDoll = false,
        )
        assertNull(coordinator.recordAvatarComplexity(burstId, initialBurstReport))
        nowMs += 500L
        val spikedBurstReport = initialBurstReport.copy(attachmentCount = 20)
        val burstIncident = coordinator.recordAvatarComplexity(burstId, spikedBurstReport)
        assertNotNull(burstIncident)
        assertEquals(GriefGuardAnomalyKind.AVATAR_ATTACHMENT_BURST, burstIncident!!.reason)
        assertTrue(coordinator.isAvatarQuarantined(burstId))
        assertTrue(store.state.value.isTemporary(burstId))
    }

    @Test
    fun restoringQuarantinedUuidRemovesFromStoreAndExemptsForSession() {
        var nowMs = 30_000L
        val djEmitter = UUID.randomUUID()
        val store = AssetBlacklistStore()
        val coordinator = GriefGuardCoordinator(
            blacklistStore = store,
            clock = { nowMs },
            regionNameProvider = { "Live Club" },
        )

        // Trigger flood quarantine.
        assertNull(coordinator.recordParticleEmission(djEmitter, null, spriteCount = 320, maxParticles = 400))
        nowMs += 1_200L
        val firstIncident = coordinator.recordParticleEmission(djEmitter, null, spriteCount = 320, maxParticles = 400)
        assertNotNull(firstIncident)
        assertTrue(store.state.value.isTemporary(djEmitter))

        // Restore removes from store and marks UUID session-exempt.
        assertTrue(coordinator.restoreIncident(djEmitter))
        assertFalse(store.isBlacklisted(djEmitter))
        assertTrue(coordinator.isSessionExempt(djEmitter))
        assertTrue(coordinator.state.value.incidents.first().restored)
        assertNull(coordinator.state.value.latestBannerIncident)

        // Continued emission in the same session is NOT re-quarantined.
        nowMs += 500L
        assertNull(coordinator.recordParticleEmission(djEmitter, null, spriteCount = 390, maxParticles = 400))
        nowMs += 1_500L
        assertNull(coordinator.recordParticleEmission(djEmitter, null, spriteCount = 390, maxParticles = 400))
        assertFalse(store.isBlacklisted(djEmitter))

        // Session/region reset clears exemptions and temporary telemetry cleanly.
        coordinator.onSessionOrRegionReset()
        assertFalse(coordinator.isSessionExempt(djEmitter))
        assertTrue(coordinator.state.value.incidents.isEmpty())
    }
}
