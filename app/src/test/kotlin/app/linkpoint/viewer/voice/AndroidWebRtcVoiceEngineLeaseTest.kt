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
            private val activeVoiceTokens = LinkedHashSet<Long>()
            private val activeMediaTokens = LinkedHashSet<Long>()

            override fun requestVoiceFocus(
                token: Long,
                onFocusChange: (Int) -> Unit,
            ): Int {
                voiceRequests++
                val _ = activeVoiceTokens.add(token)
                return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }

            override fun abandonVoiceFocus(token: Long) {
                if (activeVoiceTokens.remove(token)) {
                    voiceAbandons++
                }
            }

            override fun requestMediaFocus(
                token: Long,
                onFocusChange: (Int) -> Unit,
            ): Int {
                mediaRequests++
                val _ = activeMediaTokens.add(token)
                return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }

            override fun abandonMediaFocus(token: Long) {
                val _ = activeMediaTokens.remove(token)
            }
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

    @Test
    fun transientFocusLossMutesSpeakerBeforeReleasingModeAndDuckKeepsVoiceActive() {
        val events = mutableListOf<String>()
        val muteCalls = mutableListOf<Boolean>()
        val bridge = object : VoiceAudioFocusController.AudioBridge by RecordingAudioBridge(
            initialMode = AudioManager.MODE_NORMAL,
        ) {
            private var focusListener: ((Int) -> Unit)? = null

            override fun requestAudioFocus(onFocusChange: (Int) -> Unit): Int {
                focusListener = onFocusChange
                return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }

            override fun setMode(mode: Int) {
                events += "setMode:$mode"
            }

            override fun getAvailableCommunicationDeviceTypes(): List<Int> = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)

            override fun setCommunicationDeviceByType(type: Int): Boolean {
                events += "setCommDevice:$type"
                return true
            }

            override fun clearCommunicationDevice() {
                events += "clearCommDevice"
            }

            fun dispatchFocusChange(change: Int) {
                focusListener?.invoke(change)
            }
        }
        val leaseManager = VoiceAudioLeaseManager(
            setSpeakerMute = { muted ->
                muteCalls += muted
                events += "setSpeakerMute:$muted"
            },
        ) { onSuspended, onRestored, onLostPermanently ->
            VoiceAudioFocusController(
                bridge = bridge,
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                onFocusSuspended = onSuspended,
                onFocusRestored = onRestored,
                onFocusLostPermanently = onLostPermanently,
            )
        }

        val lease = leaseManager.acquireLease(onFocusSuspended = {}, onFocusRestored = {})
        assertFalse(leaseManager.isSpeakerMuted)
        assertTrue(muteCalls.isEmpty())

        // AUDIOFOCUS_LOSS_TRANSIENT mutes speaker strictly before clearing communication device and restoring MODE_NORMAL.
        events.clear()
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(lease.isFocusMuted)
        assertTrue(leaseManager.isSpeakerMuted)
        assertEquals(listOf(true), muteCalls)
        assertEquals(
            listOf(
                "setSpeakerMute:true",
                "clearCommDevice",
                "setMode:${AudioManager.MODE_NORMAL}",
            ),
            events,
        )

        // AUDIOFOCUS_GAIN restores MODE_IN_COMMUNICATION and routing strictly before unmuting speaker.
        events.clear()
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(lease.isFocusMuted)
        assertFalse(leaseManager.isSpeakerMuted)
        assertEquals(listOf(true, false), muteCalls)
        assertEquals(
            listOf(
                "setMode:${AudioManager.MODE_IN_COMMUNICATION}",
                "setCommDevice:${AudioDeviceInfo.TYPE_BUILTIN_EARPIECE}",
                "setSpeakerMute:false",
            ),
            events,
        )

        // AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK keeps voice active and unmuted without changing mode or routing.
        muteCalls.clear()
        events.clear()
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertFalse(lease.isFocusMuted)
        assertTrue(leaseManager.controller.isFocusDucked)
        assertFalse(leaseManager.isSpeakerMuted)
        assertTrue(muteCalls.isEmpty())
        assertTrue(events.isEmpty())

        // AUDIOFOCUS_GAIN after ducking clears isFocusDucked without mutating mode, routing, or speaker mute.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(leaseManager.controller.isFocusDucked)
        assertFalse(lease.isFocusMuted)
        assertFalse(leaseManager.isSpeakerMuted)
        assertTrue(muteCalls.isEmpty())
        assertTrue(events.isEmpty())

        lease.release()
        assertFalse(leaseManager.isSpeakerMuted)
        assertTrue(muteCalls.isEmpty())
    }

    @Test
    fun permanentFocusLossMutesSpeakerStrictlyBeforeRestoringNormalMode() {
        val events = mutableListOf<String>()
        val muteCalls = mutableListOf<Boolean>()
        val bridge = object : VoiceAudioFocusController.AudioBridge by RecordingAudioBridge(
            initialMode = AudioManager.MODE_NORMAL,
        ) {
            private var focusListener: ((Int) -> Unit)? = null

            override fun requestAudioFocus(onFocusChange: (Int) -> Unit): Int {
                focusListener = onFocusChange
                return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }

            override fun setMode(mode: Int) {
                events += "setMode:$mode"
            }

            override fun abandonAudioFocus(externalLoss: Boolean) {
                events += "abandonFocus:$externalLoss"
                focusListener = null
            }

            fun dispatchFocusChange(change: Int) {
                focusListener?.invoke(change)
            }
        }
        val leaseManager = VoiceAudioLeaseManager(
            setSpeakerMute = { muted ->
                muteCalls += muted
                events += "setSpeakerMute:$muted"
            },
        ) { onSuspended, onRestored, onLostPermanently ->
            VoiceAudioFocusController(
                bridge = bridge,
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                onFocusSuspended = onSuspended,
                onFocusRestored = onRestored,
                onFocusLostPermanently = onLostPermanently,
            )
        }

        val lease = leaseManager.acquireLease(onFocusSuspended = {}, onFocusRestored = {})
        events.clear()

        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS)

        assertTrue(lease.isFocusMuted)
        assertTrue(leaseManager.isSpeakerMuted)
        assertEquals(listOf(true), muteCalls)
        val muteIdx = events.indexOf("setSpeakerMute:true")
        val modeNormalIdx = events.indexOf("setMode:${AudioManager.MODE_NORMAL}")
        assertTrue("Expected setSpeakerMute(true) strictly before setMode(MODE_NORMAL), got $events", muteIdx in 0 until modeNormalIdx)

        lease.release()
        assertFalse(leaseManager.isSpeakerMuted)
        assertEquals(listOf(true, false), muteCalls)
    }

    @Test
    fun reacquireUnmutesSpeakerOnlyWhenGrantedAfterTransientOrPermanentLossAndFailedInitialAcquire() {
        val bridge = RecordingAudioBridge(initialMode = AudioManager.MODE_NORMAL).apply {
            nextFocusResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        }
        val muteCalls = mutableListOf<Boolean>()
        val leaseManager = VoiceAudioLeaseManager(
            setSpeakerMute = { muteCalls += it },
        ) { onSuspended, onRestored, onLostPermanently ->
            VoiceAudioFocusController(
                bridge = bridge,
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                onFocusSuspended = onSuspended,
                onFocusRestored = onRestored,
                onFocusLostPermanently = onLostPermanently,
            )
        }

        // Initial acquire fails -> speaker stays muted.
        val lease = leaseManager.acquireLease(onFocusSuspended = {}, onFocusRestored = {})
        assertFalse(lease.isAcquired)
        assertTrue(lease.isFocusMuted)
        assertTrue(leaseManager.isSpeakerMuted)
        assertEquals(listOf(true), muteCalls)

        // Reacquire while still denied -> stays muted without invoking setSpeakerMute(false).
        assertFalse(lease.reacquire())
        assertTrue(leaseManager.isSpeakerMuted)
        assertEquals(listOf(true), muteCalls)

        // Reacquire succeeds -> unmutes speaker.
        bridge.nextFocusResult = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        assertTrue(lease.reacquire())
        assertTrue(lease.isAcquired)
        assertFalse(lease.isFocusMuted)
        assertFalse(leaseManager.isSpeakerMuted)
        assertEquals(listOf(true, false), muteCalls)

        // Transient loss -> reacquire denied stays muted -> reacquire granted unmutes.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(listOf(true, false, true), muteCalls)
        bridge.nextFocusResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        assertFalse(lease.reacquire())
        assertTrue(leaseManager.isSpeakerMuted)
        assertEquals(listOf(true, false, true), muteCalls)
        bridge.nextFocusResult = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        assertTrue(lease.reacquire())
        assertFalse(leaseManager.isSpeakerMuted)
        assertEquals(listOf(true, false, true, false), muteCalls)

        // Permanent loss -> reacquire denied stays muted -> reacquire granted unmutes.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(listOf(true, false, true, false, true), muteCalls)
        bridge.nextFocusResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        assertFalse(lease.reacquire())
        assertTrue(leaseManager.isSpeakerMuted)
        assertEquals(listOf(true, false, true, false, true), muteCalls)
        bridge.nextFocusResult = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        assertTrue(lease.reacquire())
        assertFalse(leaseManager.isSpeakerMuted)
        assertEquals(listOf(true, false, true, false, true, false), muteCalls)

        lease.release()
    }

    @Test
    fun overlappingLeasesKeepSpeakerMutedDuringFocusLossUntilLastLeaseOrReleaseAll() {
        val bridge = RecordingAudioBridge(initialMode = AudioManager.MODE_NORMAL)
        val muteCalls = mutableListOf<Boolean>()
        val leaseManager = VoiceAudioLeaseManager(
            setSpeakerMute = { muteCalls += it },
        ) { onSuspended, onRestored, onLostPermanently ->
            VoiceAudioFocusController(
                bridge = bridge,
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                onFocusSuspended = onSuspended,
                onFocusRestored = onRestored,
                onFocusLostPermanently = onLostPermanently,
            )
        }

        val lease1 = leaseManager.acquireLease(onFocusSuspended = {}, onFocusRestored = {})
        val lease2 = leaseManager.acquireLease(onFocusSuspended = {}, onFocusRestored = {})
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(leaseManager.isSpeakerMuted)
        assertEquals(listOf(true), muteCalls)

        // Releasing peer 1 while peer 2 remains open keeps speaker muted.
        lease1.release()
        assertTrue(leaseManager.isSpeakerMuted)
        assertEquals(listOf(true), muteCalls)

        // Releasing peer 2 (last lease) resets speaker mute cleanly.
        lease2.release()
        assertFalse(leaseManager.isSpeakerMuted)
        assertEquals(listOf(true, false), muteCalls)

        // releaseAll() also resets speaker mute cleanly when leases remain open during focus loss.
        muteCalls.clear()
        val lease3 = leaseManager.acquireLease(onFocusSuspended = {}, onFocusRestored = {})
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertTrue(leaseManager.isSpeakerMuted)
        assertEquals(listOf(true), muteCalls)

        leaseManager.releaseAll()
        assertFalse(leaseManager.isSpeakerMuted)
        assertEquals(listOf(true, false), muteCalls)
        lease3.release()
        assertEquals(listOf(true, false), muteCalls)
    }

    @Test
    fun permanentFocusLossRecoveryUnmutesSpeakerAndNotifiesRestoredAfterDeniedRetry() {
        val bridge = RecordingAudioBridge(initialMode = AudioManager.MODE_NORMAL)
        val muteCalls = mutableListOf<Boolean>()
        val leaseManager = VoiceAudioLeaseManager(
            setSpeakerMute = { muteCalls += it },
        ) { onSuspended, onRestored, onLostPermanently ->
            VoiceAudioFocusController(
                bridge = bridge,
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                onFocusSuspended = onSuspended,
                onFocusRestored = onRestored,
                onFocusLostPermanently = onLostPermanently,
            )
        }

        var suspendedCount = 0
        var restoredCount = 0
        var lostPermanentlyCount = 0
        val lease = leaseManager.acquireLease(
            onFocusSuspended = { suspendedCount++ },
            onFocusRestored = { restoredCount++ },
            onFocusLostPermanently = { lostPermanentlyCount++ },
        )
        assertTrue(lease.isAcquired)
        assertFalse(leaseManager.isSpeakerMuted)

        // Permanent loss mutes speaker and releases focus.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(lease.isAcquired)
        assertTrue(lease.isFocusMuted)
        assertTrue(leaseManager.isSpeakerMuted)
        assertEquals(1, suspendedCount)
        assertEquals(1, lostPermanentlyCount)
        assertEquals(0, restoredCount)

        // Resume attempt while another app holds exclusive focus fails safely.
        bridge.nextFocusResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        assertFalse(lease.reacquire())
        assertFalse(lease.isAcquired)
        assertTrue(lease.isFocusMuted)
        assertTrue(leaseManager.isSpeakerMuted)
        assertEquals(0, restoredCount)

        // Retry once external app releases focus restores focus, speaker, and callback.
        bridge.nextFocusResult = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        assertTrue(lease.reacquire())
        assertTrue(lease.isAcquired)
        assertFalse(lease.isFocusMuted)
        assertFalse(leaseManager.isSpeakerMuted)
        assertEquals(1, restoredCount)
        assertEquals(listOf(true, false), muteCalls)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, bridge.currentMode)

        lease.release()
    }
}
