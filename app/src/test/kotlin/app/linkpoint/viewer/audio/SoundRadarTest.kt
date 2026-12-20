package app.linkpoint.viewer.audio

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.audio.ActiveSoundInfo
import app.linkpoint.core.audio.Listener
import app.linkpoint.core.audio.SoundSourceCategory
import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.voice.VoiceParticipant
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.math.PI

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class SoundRadarTest {

    private val listener = Listener(position = Vec3(100f, 100f, 30f), forward = Vec3(1f, 0f, 0f))

    @Test
    fun voiceSpeakerProjectionComputesListenerRelativeAzimuthAndElevation() {
        val scene = SceneStore()
        val selfId = UUID.fromString("11111111-0000-4000-8000-000000000001")
        val speakerRightId = UUID.fromString("22222222-0000-4000-8000-000000000002")
        val silentId = UUID.fromString("33333333-0000-4000-8000-000000000003")
        val mutedSpeakerId = UUID.fromString("44444444-0000-4000-8000-000000000004")

        // Facing +X (east): -Y (south) is listener's right (+PI/2), +Z is above (+elevation).
        scene.process(
            Received(
                Msg.ObjectUpdate,
                ObjectPackets.full(
                    ObjectSpec(
                        localId = 10L,
                        fullId = speakerRightId,
                        position = Vec3(100f, 90f, 40f), // 10m right, 10m above => +PI/2 az, +PI/4 elev
                    ),
                ),
            ),
        )
        scene.process(
            Received(
                Msg.ObjectUpdate,
                ObjectPackets.full(ObjectSpec(localId = 11L, fullId = selfId, position = Vec3(100f, 100f, 30f))),
            ),
        )
        scene.process(
            Received(
                Msg.ObjectUpdate,
                ObjectPackets.full(ObjectSpec(localId = 12L, fullId = silentId, position = Vec3(105f, 100f, 30f))),
            ),
        )
        scene.process(
            Received(
                Msg.ObjectUpdate,
                ObjectPackets.full(ObjectSpec(localId = 13L, fullId = mutedSpeakerId, position = Vec3(105f, 100f, 30f))),
            ),
        )

        val participants = mapOf(
            selfId to VoiceParticipant(agentId = selfId, level = 0.9f, speaking = true),
            speakerRightId to VoiceParticipant(agentId = speakerRightId, level = 0.8f, speaking = true),
            silentId to VoiceParticipant(agentId = silentId, level = 0.0f, speaking = false),
            mutedSpeakerId to VoiceParticipant(agentId = mutedSpeakerId, level = 0.95f, speaking = true),
        )

        val blips = SoundRadarTracker.projectVoiceParticipants(
            listener = listener,
            participants = participants,
            scene = scene,
            selfId = selfId,
            mutedIds = setOf(mutedSpeakerId),
        )

        assertEquals(1, blips.size)
        val blip = blips.single()
        assertEquals(SoundRadarBlipKind.VOICE, blip.kind)
        assertEquals(speakerRightId, blip.sourceId)
        assertEquals((PI / 2.0).toFloat(), blip.azimuthRad, 0.05f)
        assertEquals((PI / 4.0).toFloat(), blip.elevationRad, 0.05f)
        assertTrue(blip.distanceMeters > 14f && blip.distanceMeters < 15f)
        assertTrue(blip.intensity > 0f)
    }

    @Test
    fun trackerMergesCapsToTopEightExcludesNonSpatialAndDecaysOneShots() {
        val tracker = SoundRadarTracker(maxBlips = 8, oneShotDecayMs = 1_000L)
        val scene = SceneStore()
        val sources = (1..10).map { i ->
            ActiveSoundInfo(
                objectId = UUID.randomUUID(),
                ownerId = null,
                soundId = UUID.randomUUID(),
                label = "Emitter $i",
                distanceMeters = i.toFloat(),
                loudness = (11 - i) * 0.09f,
                looping = false,
                azimuthRad = (i * 0.2f),
                elevationRad = 0f,
                sourceCategory = if (i % 2 == 0) SoundSourceCategory.AVATAR else SoundSourceCategory.OBJECT,
                nonSpatial = false,
            )
        } + ActiveSoundInfo(
            objectId = UUID.randomUUID(),
            ownerId = null,
            soundId = UUID.randomUUID(),
            label = "Local HUD",
            distanceMeters = 0f,
            loudness = 1.0f,
            looping = true,
            azimuthRad = 0f,
            elevationRad = 0f,
            sourceCategory = SoundSourceCategory.AVATAR,
            nonSpatial = true,
        )

        val firstTick = tracker.update(
            nowMs = 1_000L,
            listener = listener,
            activeSources = sources,
            voiceParticipants = emptyMap(),
            scene = scene,
            selfId = null,
            mutedIds = emptySet(),
            enabled = true,
        )
        assertEquals("Capped to top 8 blips", 8, firstTick.size)
        assertTrue("Non-spatial HUD sound excluded", firstTick.none { it.label == "Local HUD" })
        assertEquals("Loudest blip is first", "Emitter 1", firstTick.first().label)

        // Halfway through one-shot decay with empty activeSources: still visible at ~50% intensity
        val decayedTick = tracker.update(
            nowMs = 1_500L,
            listener = listener,
            activeSources = emptyList(),
            voiceParticipants = emptyMap(),
            scene = scene,
            selfId = null,
            mutedIds = emptySet(),
            enabled = true,
        )
        assertEquals(8, decayedTick.size)
        assertEquals(firstTick.first().intensity * 0.5f, decayedTick.first().intensity, 1e-4f)

        // Past decay window: expired
        val expiredTick = tracker.update(
            nowMs = 2_050L,
            listener = listener,
            activeSources = emptyList(),
            voiceParticipants = emptyMap(),
            scene = scene,
            selfId = null,
            mutedIds = emptySet(),
            enabled = true,
        )
        assertTrue(expiredTick.isEmpty())
    }

    @Test
    fun trackerClearsImmediatelyWhenDisabled() {
        val tracker = SoundRadarTracker()
        val scene = SceneStore()
        val info = ActiveSoundInfo(
            objectId = UUID.randomUUID(),
            ownerId = null,
            soundId = UUID.randomUUID(),
            label = "Bell",
            distanceMeters = 4f,
            loudness = 0.5f,
            looping = true,
            azimuthRad = 0.5f,
        )
        val active = tracker.update(1_000L, listener, listOf(info), emptyMap(), scene, null, emptySet(), enabled = true)
        assertEquals(1, active.size)

        val disabled = tracker.update(1_100L, listener, listOf(info), emptyMap(), scene, null, emptySet(), enabled = false)
        assertTrue(disabled.isEmpty())
    }

    @Test
    fun audioSettingsSoundRadarModeLogicAndPrefsPersistence() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = Prefs(context)

        // Default is AUTO_WHEN_MUTED
        assertEquals(SoundRadarMode.AUTO_WHEN_MUTED, prefs.soundRadarMode)
        val defaultCfg = AudioSettings.load(prefs)
        assertEquals(SoundRadarMode.AUTO_WHEN_MUTED, defaultCfg.soundRadarMode)
        assertFalse("Unmuted + AUTO_WHEN_MUTED -> inactive", defaultCfg.copy(masterMuted = false, soundOn = true).isSoundRadarActive)
        assertTrue("Muted + AUTO_WHEN_MUTED -> active", defaultCfg.copy(masterMuted = true).isSoundRadarActive)
        assertTrue("Zero volume + AUTO_WHEN_MUTED -> active", defaultCfg.copy(masterVolume = 0f).isSoundRadarActive)
        assertFalse("OFF -> always inactive", defaultCfg.copy(masterMuted = true, soundRadarMode = SoundRadarMode.OFF).isSoundRadarActive)
        assertTrue("ALWAYS_ON -> active even unmuted", defaultCfg.copy(masterMuted = false, soundRadarMode = SoundRadarMode.ALWAYS_ON).isSoundRadarActive)

        // Persist ALWAYS_ON and reload
        prefs.soundRadarMode = SoundRadarMode.ALWAYS_ON
        assertEquals(SoundRadarMode.ALWAYS_ON, AudioSettings.load(prefs).soundRadarMode)

        // Persist OFF and reload
        prefs.soundRadarMode = SoundRadarMode.OFF
        assertEquals(SoundRadarMode.OFF, AudioSettings.load(prefs).soundRadarMode)

        // Restore default
        prefs.soundRadarMode = SoundRadarMode.AUTO_WHEN_MUTED
    }
}
