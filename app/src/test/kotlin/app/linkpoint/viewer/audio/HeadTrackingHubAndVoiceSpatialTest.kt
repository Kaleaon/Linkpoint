package app.linkpoint.viewer.audio

import android.media.AudioDeviceInfo
import app.linkpoint.core.voice.SlData
import app.linkpoint.viewer.voice.VoiceAudioRoute
import app.linkpoint.viewer.voice.VoiceAudioRouteKind
import app.linkpoint.viewer.voice.VoiceAudioRoutingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class HeadTrackingHubAndVoiceSpatialTest {

    private class FakeHeadTrackerHandle(
        private val onDelta: (Float, Float, Float, Float) -> Unit,
        private val onSensorActiveChanged: (Boolean) -> Unit,
    ) : AndroidSoundBackend.HeadTrackerHandle {
        var startCount = 0
        var stopCount = 0
        var recenterCount = 0
        var running = false

        override fun start() {
            startCount++
            running = true
            onSensorActiveChanged(true)
        }

        override fun stop() {
            stopCount++
            running = false
            onSensorActiveChanged(false)
        }

        override fun recenter() {
            recenterCount++
            onDelta(0f, 0f, 0f, 1f)
        }

        fun emitDelta(qx: Float, qy: Float, qz: Float, qw: Float) {
            onDelta(qx, qy, qz, qw)
        }
    }

    @Test
    fun hubSharesSingleTrackerBetweenBinauralSfxAndSpatialVoiceAndSurvivesSfxSuspend() {
        var createdCount = 0
        var createdTracker: FakeHeadTrackerHandle? = null
        val hub = HeadTrackingHub(
            supportedByOs = true,
            trackerFactory = { onDelta, onSensorActive ->
                createdCount++
                FakeHeadTrackerHandle(onDelta, onSensorActive).also { createdTracker = it }
            },
        )

        val sfxDeltas = mutableListOf<FloatArray>()
        val voiceDeltas = mutableListOf<FloatArray>()

        val sfxHandle = hub.asSoundBackendHandle { x, y, z, w ->
            sfxDeltas += floatArrayOf(x, y, z, w)
        }
        val voiceListener: (Float, Float, Float, Float) -> Unit = { x, y, z, w ->
            voiceDeltas += floatArrayOf(x, y, z, w)
        }
        hub.addListener(voiceListener)

        // Both binaural SFX and spatial voice activate -> only 1 tracker created and started once.
        sfxHandle.start()
        hub.setConsumerActive(HeadTrackingHub.CONSUMER_SPATIAL_VOICE, true)

        assertEquals(1, createdCount)
        assertEquals(1, createdTracker?.startCount)
        assertEquals(0, createdTracker?.stopCount)
        assertTrue(hub.status.value.active)
        assertTrue(hub.status.value.sensorAvailable)

        // Emit a head rotation -> both consumers receive it.
        createdTracker?.emitDelta(0f, 0f, 0.5f, 0.8660254f)
        assertEquals(0.5f, sfxDeltas.last()[2], 1e-4f)
        assertEquals(0.5f, voiceDeltas.last()[2], 1e-4f)

        // Suspending/muting 3D SFX releases CONSUMER_BINAURAL_SFX, but tracker stays alive for voice.
        sfxHandle.stop()
        assertEquals(0, createdTracker?.stopCount)
        assertTrue(hub.status.value.active)

        createdTracker?.emitDelta(0f, 0f, -0.5f, 0.8660254f)
        assertEquals(-0.5f, voiceDeltas.last()[2], 1e-4f)

        // Recenter forwards to the single shared tracker.
        hub.recenter()
        assertEquals(1, createdTracker?.recenterCount)
        assertEquals(0f, voiceDeltas.last()[2], 1e-4f)
        assertEquals(1f, voiceDeltas.last()[3], 1e-4f)

        // Releasing the final consumer stops the shared tracker cleanly.
        hub.setConsumerActive(HeadTrackingHub.CONSUMER_SPATIAL_VOICE, false)
        assertEquals(1, createdTracker?.stopCount)
        assertFalse(hub.status.value.active)

        hub.removeListener(voiceListener)
        hub.release()
    }

    @Test
    fun shouldApplyVoiceHeadTrackingDisablesOnHandheldSpeakerAndEarpiece() {
        val btRoute = VoiceAudioRoutingState(
            activeRoute = VoiceAudioRoute(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, VoiceAudioRouteKind.BLUETOOTH, "Pixel Buds"),
        )
        val wiredRoute = VoiceAudioRoutingState(
            activeRoute = VoiceAudioRoute(AudioDeviceInfo.TYPE_WIRED_HEADSET, VoiceAudioRouteKind.WIRED_HEADSET),
        )
        val speakerRoute = VoiceAudioRoutingState(
            activeRoute = VoiceAudioRoute(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, VoiceAudioRouteKind.SPEAKER),
        )
        val earpieceRoute = VoiceAudioRoutingState(
            activeRoute = VoiceAudioRoute(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, VoiceAudioRouteKind.EARPIECE),
        )

        assertTrue(
            SoundController.shouldApplyVoiceHeadTracking(
                headTrackedSpatialAudioEnabled = true,
                headTrackerSensorActive = true,
                voiceRouteIsHeadset = btRoute.isHeadsetActive,
            ),
        )
        assertTrue(
            SoundController.shouldApplyVoiceHeadTracking(
                headTrackedSpatialAudioEnabled = true,
                headTrackerSensorActive = true,
                voiceRouteIsHeadset = wiredRoute.isHeadsetActive,
            ),
        )
        assertFalse(
            SoundController.shouldApplyVoiceHeadTracking(
                headTrackedSpatialAudioEnabled = true,
                headTrackerSensorActive = true,
                voiceRouteIsHeadset = speakerRoute.isHeadsetActive,
            ),
        )
        assertFalse(
            SoundController.shouldApplyVoiceHeadTracking(
                headTrackedSpatialAudioEnabled = true,
                headTrackerSensorActive = true,
                voiceRouteIsHeadset = earpieceRoute.isHeadsetActive,
            ),
        )
        assertFalse(
            SoundController.shouldApplyVoiceHeadTracking(
                headTrackedSpatialAudioEnabled = false,
                headTrackerSensorActive = true,
                voiceRouteIsHeadset = btRoute.isHeadsetActive,
            ),
        )
        assertFalse(
            SoundController.shouldApplyVoiceHeadTracking(
                headTrackedSpatialAudioEnabled = true,
                headTrackerSensorActive = false,
                voiceRouteIsHeadset = btRoute.isHeadsetActive,
            ),
        )
    }

    @Test
    fun composeListenerHeadingRotatesOnActiveHeadsetAndKeepsUnrotatedOnSpeakerOrDisabled() {
        var fakeTracker: FakeHeadTrackerHandle? = null
        val hub = HeadTrackingHub(
            supportedByOs = true,
            trackerFactory = { onDelta, onSensorActive ->
                FakeHeadTrackerHandle(onDelta, onSensorActive).also { fakeTracker = it }
            },
        )
        var lastDelta = floatArrayOf(0f, 0f, 0f, 1f)
        hub.addListener { qx, qy, qz, qw -> lastDelta = floatArrayOf(qx, qy, qz, qw) }
        hub.setConsumerActive(HeadTrackingHub.CONSUMER_SPATIAL_VOICE, true)

        val baseHeading = SlData.Heading.fromYaw(0f)
        val halfAngle = Math.toRadians(90.0) / 2.0
        fakeTracker?.emitDelta(0f, 0f, sin(halfAngle).toFloat(), cos(halfAngle).toFloat())

        // 1) Active Bluetooth headset + head tracking enabled -> lh is rotated by 90 deg yaw.
        val btRouting = VoiceAudioRoutingState(
            activeRoute = VoiceAudioRoute(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, VoiceAudioRouteKind.BLUETOOTH, "Pixel Buds"),
        )
        val applyOnHeadset = SoundController.shouldApplyVoiceHeadTracking(
            headTrackedSpatialAudioEnabled = true,
            headTrackerSensorActive = hub.status.value.sensorAvailable,
            voiceRouteIsHeadset = btRouting.isHeadsetActive,
        )
        val headsetLh = SoundController.composeListenerHeading(
            baseHeading = baseHeading,
            headQx = lastDelta[0],
            headQy = lastDelta[1],
            headQz = lastDelta[2],
            headQw = lastDelta[3],
            applyHeadTracking = applyOnHeadset,
        )
        assertTrue(applyOnHeadset)
        assertTrue("Expected rotated lh.z (~71), got $headsetLh", abs(headsetLh.z - 71) <= 2)
        assertTrue("Expected rotated lh.w (~71), got $headsetLh", abs(headsetLh.w - 71) <= 2)

        // 2) Handheld Speaker -> lh stays unrotated.
        val speakerRouting = VoiceAudioRoutingState(
            activeRoute = VoiceAudioRoute(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, VoiceAudioRouteKind.SPEAKER),
        )
        val applyOnSpeaker = SoundController.shouldApplyVoiceHeadTracking(
            headTrackedSpatialAudioEnabled = true,
            headTrackerSensorActive = hub.status.value.sensorAvailable,
            voiceRouteIsHeadset = speakerRouting.isHeadsetActive,
        )
        val speakerLh = SoundController.composeListenerHeading(
            baseHeading = baseHeading,
            headQx = lastDelta[0],
            headQy = lastDelta[1],
            headQz = lastDelta[2],
            headQw = lastDelta[3],
            applyHeadTracking = applyOnSpeaker,
        )
        assertFalse(applyOnSpeaker)
        assertEquals(baseHeading, speakerLh)

        // 3) Disabled in AudioSettings -> lh stays unrotated even on Bluetooth headset.
        val applyWhenDisabled = SoundController.shouldApplyVoiceHeadTracking(
            headTrackedSpatialAudioEnabled = false,
            headTrackerSensorActive = hub.status.value.sensorAvailable,
            voiceRouteIsHeadset = btRouting.isHeadsetActive,
        )
        val disabledLh = SoundController.composeListenerHeading(
            baseHeading = baseHeading,
            headQx = lastDelta[0],
            headQy = lastDelta[1],
            headQz = lastDelta[2],
            headQw = lastDelta[3],
            applyHeadTracking = applyWhenDisabled,
        )
        assertFalse(applyWhenDisabled)
        assertEquals(baseHeading, disabledLh)

        hub.release()
    }
}
