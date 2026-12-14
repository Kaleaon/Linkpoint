package app.linkpoint.viewer.voice

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import app.linkpoint.viewer.audio.MediaFocusState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidWebRtcVoiceEngineLeaseTest {

    private class RecordingAudioBridge(
        initialMode: Int = AudioManager.MODE_NORMAL,
        initialSpeakerphone: Boolean = false,
        private val coordinator: AppAudioFocusCoordinator? = null,
    ) : VoiceAudioFocusController.AudioBridge {
        var currentMode: Int = initialMode
        var currentSpeakerphoneOn: Boolean = initialSpeakerphone
        var focusRequestCount: Int = 0
        var focusAbandonCount: Int = 0
        var nextFocusResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        var availableCommDevices: List<Int> = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        var availableOutputDevices: List<Int> = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)

        private var focusListener: ((Int) -> Unit)? = null

        override fun getMode(): Int = currentMode
        override fun setMode(mode: Int) {
            currentMode = mode
        }

        override fun isSpeakerphoneOn(): Boolean = currentSpeakerphoneOn
        override fun setSpeakerphoneOn(on: Boolean) {
            currentSpeakerphoneOn = on
        }

        override fun requestAudioFocus(onFocusChange: (Int) -> Unit): Int {
            focusRequestCount++
            if (coordinator != null) {
                return coordinator.requestVoiceFocus(this, onFocusChange)
            }
            if (nextFocusResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                focusListener = onFocusChange
            }
            return nextFocusResult
        }

        override fun abandonAudioFocus() {
            abandonAudioFocus(externalLoss = false)
        }

        override fun abandonAudioFocus(externalLoss: Boolean) {
            focusAbandonCount++
            if (coordinator != null) {
                coordinator.abandonVoiceFocus(this, externalLoss = externalLoss)
                return
            }
            focusListener = null
        }

        override fun getAvailableCommunicationDeviceTypes(): List<Int> = availableCommDevices
        override fun setCommunicationDeviceByType(type: Int): Boolean = type in availableCommDevices
        override fun clearCommunicationDevice() = Unit
        override fun registerCommunicationDeviceListener(onChanged: (Int?) -> Unit) = Unit
        override fun unregisterCommunicationDeviceListener() = Unit
        override fun getAvailableOutputDeviceTypes(): List<Int> = availableOutputDevices
        override fun isBluetoothScoAvailableOffCall(): Boolean = false
        override fun startBluetoothSco() = Unit
        override fun stopBluetoothSco() = Unit
        override fun setBluetoothScoOn(on: Boolean) = Unit
        override fun registerAudioDeviceCallback(onDevicesChanged: () -> Unit) = Unit
        override fun unregisterAudioDeviceCallback() = Unit
        override fun registerAudioBecomingNoisyReceiver(onNoisy: () -> Unit) = Unit
        override fun unregisterAudioBecomingNoisyReceiver() = Unit
        override fun registerScoStateReceiver(onScoState: (Int, Boolean) -> Unit) = Unit
        override fun unregisterScoStateReceiver() = Unit

        fun dispatchFocusChange(change: Int) {
            focusListener?.invoke(change)
        }
    }

    @Test
    fun overlappingPeerLifecyclesShareOneLeaseKeepCommunicationModeUntilLastClosesAndRestoreNormal() {
        val bridge = RecordingAudioBridge(
            initialMode = AudioManager.MODE_NORMAL,
            initialSpeakerphone = true,
        )
        val leaseManager = VoiceAudioLeaseManager { onSuspended, onRestored, onLostPermanently ->
            VoiceAudioFocusController(
                bridge = bridge,
                sdkInt = Build.VERSION_CODES.Q,
                onFocusSuspended = onSuspended,
                onFocusRestored = onRestored,
                onFocusLostPermanently = onLostPermanently,
            )
        }

        // Peer 1 connects (0 -> 1): acquires shared controller and switches to MODE_IN_COMMUNICATION.
        val lease1 = leaseManager.acquireLease(
            onFocusSuspended = {},
            onFocusRestored = {},
            onFocusLostPermanently = {},
        )
        assertTrue(lease1.isAcquired)
        assertEquals(1, leaseManager.activeLeaseCount)
        assertEquals(1, bridge.focusRequestCount)
        assertEquals(0, bridge.focusAbandonCount)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, bridge.currentMode)
        assertFalse(bridge.currentSpeakerphoneOn)

        // Peer 2 connects while Peer 1 is still open (1 -> 2): reuses the shared controller without
        // re-acquiring or overwriting previousAudioMode with MODE_IN_COMMUNICATION.
        val lease2 = leaseManager.acquireLease(
            onFocusSuspended = {},
            onFocusRestored = {},
            onFocusLostPermanently = {},
        )
        assertTrue(lease2.isAcquired)
        assertEquals(2, leaseManager.activeLeaseCount)
        assertEquals(1, bridge.focusRequestCount)
        assertEquals(0, bridge.focusAbandonCount)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, bridge.currentMode)

        // Peer 1 finishes closing in background (2 -> 1): MODE_IN_COMMUNICATION and focus stay active.
        lease1.release()
        lease1.release() // idempotent
        assertFalse(lease1.isAcquired)
        assertTrue(lease2.isAcquired)
        assertEquals(1, leaseManager.activeLeaseCount)
        assertEquals(0, bridge.focusAbandonCount)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, bridge.currentMode)

        // Peer 2 closes (1 -> 0): shared controller releases and restores MODE_NORMAL + speakerphone.
        lease2.release()
        assertFalse(lease2.isAcquired)
        assertEquals(0, leaseManager.activeLeaseCount)
        assertEquals(1, bridge.focusAbandonCount)
        assertEquals(AudioManager.MODE_NORMAL, bridge.currentMode)
        assertTrue(bridge.currentSpeakerphoneOn)
    }

    @Test
    fun focusCallbacksFanOutToAllActiveLeasesAndReacquireRoutesThroughSharedController() {
        val bridge = RecordingAudioBridge(initialMode = AudioManager.MODE_NORMAL)
        val leaseManager = VoiceAudioLeaseManager { onSuspended, onRestored, onLostPermanently ->
            VoiceAudioFocusController(
                bridge = bridge,
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                onFocusSuspended = onSuspended,
                onFocusRestored = onRestored,
                onFocusLostPermanently = onLostPermanently,
            )
        }

        var peer1Suspended = 0
        var peer1Restored = 0
        var peer1Lost = 0
        var peer2Suspended = 0
        var peer2Restored = 0
        var peer2Lost = 0

        val lease1 = leaseManager.acquireLease(
            onFocusSuspended = { peer1Suspended++ },
            onFocusRestored = { peer1Restored++ },
            onFocusLostPermanently = { peer1Lost++ },
        )
        val lease2 = leaseManager.acquireLease(
            onFocusSuspended = { peer2Suspended++ },
            onFocusRestored = { peer2Restored++ },
            onFocusLostPermanently = { peer2Lost++ },
        )

        // Transient focus loss notifies both active peers.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(1, peer1Suspended)
        assertEquals(1, peer2Suspended)
        assertTrue(lease1.isFocusMuted)
        assertTrue(lease2.isFocusMuted)

        // Reacquire through lease2 routes through shared controller and notifies active peers.
        assertTrue(lease2.reacquire())
        assertEquals(2, bridge.focusRequestCount)
        assertFalse(lease1.isFocusMuted)
        assertFalse(lease2.isFocusMuted)
        assertEquals(1, peer1Restored)
        assertEquals(1, peer2Restored)

        // Permanent loss notifies both active peers and releases shared controller.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(1, peer1Lost)
        assertEquals(1, peer2Lost)
        assertEquals(AudioManager.MODE_NORMAL, bridge.currentMode)

        // Releasing leases after permanent loss does not double-abandon.
        lease1.release()
        lease2.release()
        assertEquals(1, bridge.focusAbandonCount)
    }

    @Test
    fun releaseAllReleasesSharedControllerWhenLeasesRemainOpenAndPreservesParcelMediaHandoff() {
        val coordinatorBridge = object : AppAudioFocusCoordinator.FocusBridge {
            var voiceRequests = 0
            var voiceAbandons = 0
            var mediaRequests = 0
            override fun requestVoiceFocus(onFocusChange: (Int) -> Unit): Int {
                voiceRequests++
                return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }
            override fun abandonVoiceFocus() {
                voiceAbandons++
            }
            override fun requestMediaFocus(onFocusChange: (Int) -> Unit): Int {
                mediaRequests++
                return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }
            override fun abandonMediaFocus() = Unit
        }
        val coordinator = AppAudioFocusCoordinator(coordinatorBridge)
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))

        val audioBridge = RecordingAudioBridge(
            initialMode = AudioManager.MODE_NORMAL,
            coordinator = coordinator,
        )
        val leaseManager = VoiceAudioLeaseManager { onSuspended, onRestored, onLostPermanently ->
            VoiceAudioFocusController(
                bridge = audioBridge,
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                onFocusSuspended = onSuspended,
                onFocusRestored = onRestored,
                onFocusLostPermanently = onLostPermanently,
            )
        }

        val lease1 = leaseManager.acquireLease(onFocusSuspended = {}, onFocusRestored = {})
        val lease2 = leaseManager.acquireLease(onFocusSuspended = {}, onFocusRestored = {})
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)
        assertEquals(1, coordinatorBridge.voiceRequests)

        // Closing lease1 keeps parcel media ducked while lease2 is still open.
        lease1.release()
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)
        assertEquals(0, coordinatorBridge.voiceAbandons)

        // Engine release() forces releaseAll() even while lease2 was not yet closed.
        leaseManager.releaseAll()
        assertEquals(0, leaseManager.activeLeaseCount)
        assertEquals(AudioManager.MODE_NORMAL, audioBridge.currentMode)
        assertEquals(1, coordinatorBridge.voiceAbandons)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)

        // Late release on lease2 is a safe no-op.
        lease2.release()
        assertEquals(1, coordinatorBridge.voiceAbandons)
    }
}
