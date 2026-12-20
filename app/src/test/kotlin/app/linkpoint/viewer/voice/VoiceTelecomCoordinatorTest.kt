package app.linkpoint.viewer.voice

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.telecom.DisconnectCause
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallEndpointCompat
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import app.linkpoint.viewer.audio.MediaFocusState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceTelecomCoordinatorTest {

    private class FakeCallHandle(
        initialEndpoint: TelecomCallEndpoint = TelecomCallEndpoint(
            id = "earpiece-1",
            name = "Earpiece",
            type = CallEndpointCompat.TYPE_EARPIECE,
        ),
        initialAvailable: List<TelecomCallEndpoint> = listOf(initialEndpoint),
    ) : TelecomCallSessionHandle {
        override val currentEndpoint = MutableStateFlow(initialEndpoint)
        override val availableEndpoints = MutableStateFlow(initialAvailable)
        override val isMuted = MutableStateFlow(false)

        val setActiveCalls = mutableListOf<Unit>()
        val setInactiveCalls = mutableListOf<Unit>()
        val answerAudioCalls = mutableListOf<Unit>()
        val disconnectCauses = mutableListOf<Int>()
        val requestedEndpoints = mutableListOf<TelecomCallEndpoint>()
        val completed = CompletableDeferred<Unit>()
        var nextSetActiveResult: Boolean = true

        override suspend fun setActive(): Boolean {
            setActiveCalls += Unit
            return nextSetActiveResult
        }

        override suspend fun setInactive(): Boolean {
            setInactiveCalls += Unit
            return true
        }

        override suspend fun answerAudio(): Boolean {
            answerAudioCalls += Unit
            return true
        }

        override suspend fun disconnect(causeCode: Int): Boolean {
            disconnectCauses += causeCode
            val _ = completed.complete(Unit)
            return true
        }

        override suspend fun requestEndpointChange(endpoint: TelecomCallEndpoint): Boolean {
            requestedEndpoints += endpoint
            currentEndpoint.value = endpoint
            return true
        }
    }

    private class FakeTelecomCallsBridge(
        var failRegistration: Boolean = false,
        var failAddCall: Boolean = false,
        var hearingAidNames: Set<String> = emptySet(),
        var usbHeadsetNames: Set<String> = emptySet(),
    ) : TelecomCallsBridge {
        var registerCount = 0
        var addCallCancelledCount = 0
        var sessionReadyGate: CompletableDeferred<Unit>? = null
        val requests = mutableListOf<TelecomCallRequest>()
        val handles = mutableListOf<FakeCallHandle>()
        val handlesByCallId = linkedMapOf<String, FakeCallHandle>()
        val onAnswerByCallId = linkedMapOf<String, suspend (Int) -> Unit>()
        val onDisconnectByCallId = linkedMapOf<String, suspend (Int) -> Unit>()
        val onSetActiveByCallId = linkedMapOf<String, suspend () -> Unit>()
        val onSetInactiveByCallId = linkedMapOf<String, suspend () -> Unit>()

        var lastOnAnswer: (suspend (Int) -> Unit)? = null
        var lastOnDisconnect: (suspend (Int) -> Unit)? = null
        var lastOnSetActive: (suspend () -> Unit)? = null
        var lastOnSetInactive: (suspend () -> Unit)? = null

        override fun registerAppWithTelecom() {
            registerCount++
            if (failRegistration) {
                throw SecurityException("Telecom registration blocked in work profile")
            }
        }

        override suspend fun addCall(
            request: TelecomCallRequest,
            onAnswer: suspend (Int) -> Unit,
            onDisconnect: suspend (Int) -> Unit,
            onSetActive: suspend () -> Unit,
            onSetInactive: suspend () -> Unit,
            onSessionReady: suspend (TelecomCallSessionHandle) -> Unit,
        ) {
            requests += request
            if (failAddCall) {
                throw IllegalStateException("Telecom rejected addCall")
            }
            val handle = FakeCallHandle()
            handles += handle
            handlesByCallId[request.callId] = handle
            val wrappedDisconnect: suspend (Int) -> Unit = { cause ->
                try {
                    onDisconnect(cause)
                } finally {
                    val _ = handle.completed.complete(Unit)
                }
            }
            onAnswerByCallId[request.callId] = onAnswer
            onDisconnectByCallId[request.callId] = wrappedDisconnect
            onSetActiveByCallId[request.callId] = onSetActive
            onSetInactiveByCallId[request.callId] = onSetInactive
            lastOnAnswer = onAnswer
            lastOnDisconnect = wrappedDisconnect
            lastOnSetActive = onSetActive
            lastOnSetInactive = onSetInactive
            try {
                sessionReadyGate?.await()
                onSessionReady(handle)
                handle.completed.await()
            } catch (ce: CancellationException) {
                addCallCancelledCount++
                throw ce
            }
        }

        override fun getHearingAidProductNames(): Set<String> = hearingAidNames

        override fun getUsbHeadsetProductNames(): Set<String> = usbHeadsetNames
    }

    private class FakeVoiceAudioBridge(
        private val coordinator: AppAudioFocusCoordinator? = null,
    ) : VoiceAudioFocusController.AudioBridge {
        var currentMode: Int = AudioManager.MODE_NORMAL
        var requestFocusCalls: Int = 0
        var abandonFocusCalls: Int = 0
        var setModeCalls: Int = 0
        var nextFocusResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        val telecomActiveHistory = mutableListOf<Boolean>()
        val telecomHeldHistory = mutableListOf<Boolean>()

        override fun getMode(): Int = currentMode
        override fun setMode(mode: Int) {
            currentMode = mode
            setModeCalls++
        }
        override fun isSpeakerphoneOn(): Boolean = false
        override fun setSpeakerphoneOn(on: Boolean) = Unit
        override fun requestAudioFocus(onFocusChange: (Int) -> Unit): Int {
            requestFocusCalls++
            return nextFocusResult
        }
        override fun abandonAudioFocus() {
            abandonFocusCalls++
        }
        override fun setTelecomVoiceActive(active: Boolean) {
            telecomActiveHistory += active
            coordinator?.setTelecomVoiceActive(active)
        }
        override fun setTelecomVoiceHeld(held: Boolean) {
            telecomHeldHistory += held
            coordinator?.setTelecomVoiceHeld(held)
        }
        override fun getAvailableCommunicationDeviceTypes(): List<Int> = listOf(
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        )
        override fun setCommunicationDeviceByType(type: Int): Boolean = true
        override fun clearCommunicationDevice() = Unit
        override fun registerCommunicationDeviceListener(onChanged: (Int?) -> Unit) = Unit
        override fun unregisterCommunicationDeviceListener() = Unit
        override fun getAvailableOutputDeviceTypes(): List<Int> = getAvailableCommunicationDeviceTypes()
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
    }

    private class FakeAppFocusBridge : AppAudioFocusCoordinator.FocusBridge {
        var voiceRequests = 0
        var mediaRequests = 0
        var mediaAbandons = 0

        override fun requestVoiceFocus(token: Long, onFocusChange: (Int) -> Unit): Int {
            voiceRequests++
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        override fun abandonVoiceFocus(token: Long) = Unit
        override fun requestRingtoneFocus(token: Long, onFocusChange: (Int) -> Unit): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        override fun abandonRingtoneFocus(token: Long) = Unit
        override fun requestTonePreviewFocus(token: Long, onFocusChange: (Int) -> Unit): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        override fun abandonTonePreviewFocus(token: Long) = Unit
        override fun requestUiChimeFocus(token: Long): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        override fun abandonUiChimeFocus(token: Long) = Unit
        override fun requestMediaFocus(token: Long, onFocusChange: (Int) -> Unit): Int {
            mediaRequests++
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        override fun abandonMediaFocus(token: Long) {
            mediaAbandons++
        }
    }

    @Test
    fun `incoming call responds to headset answer, mute, hold, resume, and hang up`() = runTest {
        val bridge = FakeTelecomCallsBridge()
        val answered = mutableListOf<String>()
        val rejected = mutableListOf<String>()
        var hangUps = 0
        val mutes = mutableListOf<Boolean>()
        val holds = mutableListOf<Boolean>()
        val ownership = mutableListOf<Boolean>()

        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
            onTelecomAnswerIncoming = { answered += it },
            onTelecomRejectIncoming = { rejected += it },
            onTelecomHangUp = { hangUps++ },
            onTelecomMuteChanged = { mutes += it },
            onTelecomHoldChanged = { holds += it },
            onTelecomOwnershipChanged = { ownership += it },
        )

        assertTrue(coordinator.registerAppOnStartup())
        assertTrue(coordinator.isTelecomRegistered.value)

        val incoming = IncomingVoiceCall(
            callId = "call-p2p-1",
            sessionId = UUID.randomUUID(),
            callerName = "Alice Resident",
            sessionName = "Alice Resident",
            isGroupCall = false,
        )
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.IDLE,
            voiceContinuityActive = false,
            isSpatialChannel = false,
            activeCallLabel = null,
            regionName = "Sandbox",
            incomingCall = incoming,
        )
        advanceUntilIdle()

        assertEquals(1, bridge.requests.size)
        assertEquals(CallAttributesCompat.DIRECTION_INCOMING, bridge.requests.single().direction)
        assertEquals("Alice Resident", bridge.requests.single().displayName)
        assertEquals(listOf(true), ownership)

        // Headset / Android Auto answers the incoming call.
        bridge.lastOnAnswer?.invoke(CallAttributesCompat.CALL_TYPE_AUDIO_CALL)
        assertEquals(listOf("call-p2p-1"), answered)

        // WebRTC connects -> reuses the same Telecom session instead of starting a new one.
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = false,
            activeCallLabel = "Alice Resident",
            regionName = "Sandbox",
            incomingCall = null,
        )
        advanceUntilIdle()
        assertEquals(1, bridge.requests.size)
        assertEquals(1, bridge.handles.single().setActiveCalls.size)

        // Android Auto / Wear OS toggles mute.
        bridge.handles.single().isMuted.value = true
        advanceUntilIdle()
        bridge.handles.single().isMuted.value = false
        advanceUntilIdle()
        assertEquals(listOf(false, true, false), mutes)

        // Incoming cellular call places Linkpoint voice on hold, then resumes automatically.
        bridge.lastOnSetInactive?.invoke()
        assertTrue(coordinator.isCallOnHold.value)
        bridge.lastOnSetActive?.invoke()
        assertFalse(coordinator.isCallOnHold.value)
        assertEquals(listOf(true, false), holds)

        // Headset ends the active call.
        bridge.lastOnDisconnect?.invoke(DisconnectCause.LOCAL)
        advanceUntilIdle()
        assertEquals(1, hangUps)
        assertTrue(rejected.isEmpty())
        assertFalse(coordinator.hasActiveTelecomCall.value)
        assertEquals(listOf(true, false), ownership)
    }

    @Test
    fun `declining ringing incoming call via Telecom rejects invite without hanging up`() = runTest {
        val bridge = FakeTelecomCallsBridge()
        val rejected = mutableListOf<String>()
        var hangUps = 0

        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
            onTelecomRejectIncoming = { rejected += it },
            onTelecomHangUp = { hangUps++ },
        )
        assertTrue(coordinator.registerAppOnStartup())

        val incoming = IncomingVoiceCall(
            callId = "call-group-2",
            sessionId = UUID.randomUUID(),
            sessionName = "Builders Guild",
            isGroupCall = true,
        )
        coordinator.registerIncomingCall(incoming)
        advanceUntilIdle()

        bridge.lastOnDisconnect?.invoke(DisconnectCause.REJECTED)
        advanceUntilIdle()

        assertEquals(listOf("call-group-2"), rejected)
        assertEquals(0, hangUps)
        assertFalse(coordinator.hasActiveTelecomCall.value)
    }

    @Test
    fun `spatial voice reuses active Telecom session across region teleports without hanging up`() = runTest {
        val bridge = FakeTelecomCallsBridge()
        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
        )
        assertTrue(coordinator.registerAppOnStartup())

        // Join spatial voice in Region Alpha.
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Alpha Island",
            incomingCall = null,
        )
        advanceUntilIdle()

        assertEquals(1, bridge.requests.size)
        assertEquals(CallAttributesCompat.DIRECTION_OUTGOING, bridge.requests.single().direction)
        assertEquals("Spatial Voice · Alpha Island", coordinator.activeCallDisplayName.value)

        // Region teleport: voice temporarily drops to IDLE while voiceContinuityActive remains true.
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.IDLE,
            voiceContinuityActive = true,
            isSpatialChannel = false,
            activeCallLabel = "Spatial Voice",
            regionName = "Beta Plaza",
            incomingCall = null,
        )
        advanceUntilIdle()

        assertEquals(1, bridge.requests.size)
        assertTrue(bridge.handles.single().disconnectCauses.isEmpty())
        assertTrue(coordinator.hasActiveTelecomCall.value)

        // Arrives in Region Beta and reconnects spatial voice -> still reuses the same Telecom call.
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Beta Plaza",
            incomingCall = null,
        )
        advanceUntilIdle()

        assertEquals(1, bridge.requests.size)
        assertTrue(bridge.handles.single().disconnectCauses.isEmpty())
        assertEquals("Spatial Voice · Beta Plaza", coordinator.activeCallDisplayName.value)

        // Leaving spatial voice cleanly disconnects the Telecom session.
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.IDLE,
            voiceContinuityActive = false,
            isSpatialChannel = false,
            activeCallLabel = null,
            regionName = "Beta Plaza",
            incomingCall = null,
        )
        advanceUntilIdle()

        assertEquals(listOf(DisconnectCause.LOCAL), bridge.handles.single().disconnectCauses)
        assertFalse(coordinator.hasActiveTelecomCall.value)
    }

    @Test
    fun `Telecom endpoints project HEARING_AID and update isHeadsetActive and route selection`() = runTest {
        val bridge = FakeTelecomCallsBridge(
            hearingAidNames = setOf("Oticon More"),
        )
        val audioBridge = FakeVoiceAudioBridge()
        val focusController = VoiceAudioFocusController(
            bridge = audioBridge,
            sdkInt = 35,
            onFocusSuspended = {},
            onFocusRestored = {},
        )
        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
            onTelecomOwnershipChanged = { focusController.setTelecomManaged(it) },
            onTelecomRoutingChanged = { routes, active ->
                focusController.updateTelecomRoutingState(routes, active)
            },
        )
        focusController.setTelecomRouteSelector { deviceType ->
            coordinator.requestEndpointChange(deviceType)
        }
        assertTrue(coordinator.registerAppOnStartup())

        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Sandbox",
            incomingCall = null,
        )
        advanceUntilIdle()

        val speakerEndpoint = TelecomCallEndpoint("sp-1", "Speaker", CallEndpointCompat.TYPE_SPEAKER)
        val earpieceEndpoint = TelecomCallEndpoint("ep-1", "Earpiece", CallEndpointCompat.TYPE_EARPIECE)
        val hearingAidEndpoint = TelecomCallEndpoint("ha-1", "Oticon More", CallEndpointCompat.TYPE_BLUETOOTH)
        val btEndpoint = TelecomCallEndpoint("bt-1", "Pixel Buds", CallEndpointCompat.TYPE_BLUETOOTH)

        val handle = bridge.handles.single()
        handle.availableEndpoints.value = listOf(speakerEndpoint, earpieceEndpoint, hearingAidEndpoint, btEndpoint)
        handle.currentEndpoint.value = hearingAidEndpoint
        advanceUntilIdle()

        val state = focusController.routingState.value
        assertEquals(AudioDeviceInfo.TYPE_HEARING_AID, state.activeRoute?.deviceType)
        assertEquals(VoiceAudioRouteKind.HEARING_AID, state.activeRoute?.kind)
        assertTrue(state.isHeadsetActive)
        assertTrue(state.availableRoutes.any { it.kind == VoiceAudioRouteKind.HEARING_AID })
        assertTrue(state.availableRoutes.any { it.kind == VoiceAudioRouteKind.BLUETOOTH })

        // Switching to Speaker routes through CallControlScope and disables headset head-tracking flag.
        assertTrue(focusController.selectRoute(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        advanceUntilIdle()

        assertEquals(listOf(speakerEndpoint), handle.requestedEndpoints)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, focusController.routingState.value.activeRoute?.deviceType)
        assertTrue(focusController.routingState.value.isSpeakerActive)
        assertFalse(focusController.routingState.value.isHeadsetActive)

        coordinator.close()
        advanceUntilIdle()
    }

    @Test
    fun `Telecom hold and resume suspend and restore WebRTC lease without permanent focus abandonment`() = runTest {
        val bridge = FakeTelecomCallsBridge()
        val audioBridge = FakeVoiceAudioBridge()
        val speakerMutes = mutableListOf<Boolean>()
        val leaseManager = VoiceAudioLeaseManager(
            setSpeakerMute = { speakerMutes += it },
            controllerFactory = { onSuspended, onRestored, onLostPermanently ->
                VoiceAudioFocusController(
                    bridge = audioBridge,
                    sdkInt = 35,
                    onFocusSuspended = onSuspended,
                    onFocusRestored = onRestored,
                    onFocusLostPermanently = onLostPermanently,
                )
            },
        )
        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
            onTelecomHoldChanged = { leaseManager.controller.onTelecomHoldChanged(it) },
            onTelecomOwnershipChanged = { leaseManager.controller.setTelecomManaged(it) },
        )
        assertTrue(coordinator.registerAppOnStartup())

        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = false,
            activeCallLabel = "Bob Resident",
            regionName = null,
            incomingCall = null,
        )
        advanceUntilIdle()

        var peerSuspendedCount = 0
        var peerRestoredCount = 0
        var peerPermanentLossCount = 0
        val lease = leaseManager.acquireLease(
            onFocusSuspended = { peerSuspendedCount++ },
            onFocusRestored = { peerRestoredCount++ },
            onFocusLostPermanently = { peerPermanentLossCount++ },
        )

        // Telecom owns focus, so raw AudioManager focus and mode are NOT requested.
        assertEquals(0, audioBridge.requestFocusCalls)
        assertEquals(0, audioBridge.setModeCalls)
        assertEquals(listOf(true), audioBridge.telecomActiveHistory)
        assertTrue(lease.isAcquired)
        assertFalse(lease.isFocusMuted)

        // Cellular call arrives -> Telecom calls onSetInactive -> speaker muted, mic suspended.
        bridge.lastOnSetInactive?.invoke()
        assertEquals(1, peerSuspendedCount)
        assertEquals(0, peerPermanentLossCount)
        assertTrue(lease.isFocusMuted)
        assertTrue(leaseManager.isSpeakerMuted)

        // Cellular call ends -> Telecom calls onSetActive -> speaker & mic restore automatically.
        bridge.lastOnSetActive?.invoke()
        assertEquals(1, peerRestoredCount)
        assertFalse(lease.isFocusMuted)
        assertFalse(leaseManager.isSpeakerMuted)

        lease.release()
        coordinator.close()
        advanceUntilIdle()
    }

    @Test
    fun `graceful fallback to raw AudioManager focus when CallsManager rejects registration`() = runTest {
        val bridge = FakeTelecomCallsBridge(failRegistration = true)
        val audioBridge = FakeVoiceAudioBridge()
        val focusController = VoiceAudioFocusController(
            bridge = audioBridge,
            sdkInt = 35,
            onFocusSuspended = {},
            onFocusRestored = {},
        )
        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
            onTelecomOwnershipChanged = { focusController.setTelecomManaged(it) },
        )

        assertFalse(coordinator.registerAppOnStartup())
        assertFalse(coordinator.isTelecomRegistered.value)

        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Sandbox",
            incomingCall = null,
        )
        advanceUntilIdle()

        // No Telecom call registered, and VoiceAudioFocusController falls back to raw AudioManager focus.
        assertTrue(bridge.requests.isEmpty())
        assertFalse(focusController.isTelecomManaged)
        assertTrue(focusController.acquire())
        assertEquals(1, audioBridge.requestFocusCalls)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, audioBridge.currentMode)
        focusController.release()
    }

    @Test
    fun `AppAudioFocusCoordinator ducks parcel media under Telecom voice without raw voice focus`() {
        val appFocusBridge = FakeAppFocusBridge()
        val coordinator = AppAudioFocusCoordinator(appFocusBridge)

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertEquals(1, appFocusBridge.mediaRequests)

        coordinator.setTelecomVoiceActive(true)
        assertTrue(coordinator.isVoiceFocusActive)
        assertTrue(coordinator.isTelecomVoiceActive)
        assertEquals(0, appFocusBridge.voiceRequests)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)
        assertEquals(1, appFocusBridge.mediaAbandons)

        coordinator.setTelecomVoiceActive(false)
        assertFalse(coordinator.isVoiceFocusActive)
        assertFalse(coordinator.isTelecomVoiceActive)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertEquals(2, appFocusBridge.mediaRequests)
    }

    @Test
    fun `VoiceAudioFocusController classifies TYPE_HEARING_AID as headset route`() {
        assertEquals(
            VoiceAudioRouteKind.HEARING_AID,
            VoiceAudioFocusController.routeKindForDeviceType(AudioDeviceInfo.TYPE_HEARING_AID),
        )
        assertTrue(VoiceAudioFocusController.isHeadsetDeviceType(AudioDeviceInfo.TYPE_HEARING_AID))
        assertTrue(VoiceAudioFocusController.COMMUNICATION_DEVICE_PRIORITY.contains(AudioDeviceInfo.TYPE_HEARING_AID))
        val route = VoiceAudioRoute(
            deviceType = AudioDeviceInfo.TYPE_HEARING_AID,
            kind = VoiceAudioRouteKind.HEARING_AID,
            productName = "Phonak",
        )
        assertTrue(route.isHeadset)
        assertNotNull(VoiceAudioFocusController.selectPreferredDeviceType(listOf(AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)))
        assertEquals(
            AudioDeviceInfo.TYPE_HEARING_AID,
            VoiceAudioFocusController.selectPreferredDeviceType(listOf(AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)),
        )
        assertNull(VoiceAudioFocusController.routeKindForDeviceType(-999))
    }

    @Test
    fun `in-app reacquire during Telecom hold calls handle setActive and pauses parcel media while held`() = runTest {
        val bridge = FakeTelecomCallsBridge()
        val appFocusBridge = FakeAppFocusBridge()
        val appAudioFocus = AppAudioFocusCoordinator(appFocusBridge)
        val audioBridge = FakeVoiceAudioBridge(coordinator = appAudioFocus)
        var suspendedCount = 0
        var restoredCount = 0
        val focusController = VoiceAudioFocusController(
            bridge = audioBridge,
            sdkInt = 35,
            onFocusSuspended = { suspendedCount++ },
            onFocusRestored = { restoredCount++ },
        )
        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
            onTelecomHoldChanged = { focusController.onTelecomHoldChanged(it) },
            onTelecomOwnershipChanged = { focusController.setTelecomManaged(it) },
        )
        focusController.setTelecomResumeRequester { coordinator.requestResumeCall() }
        assertTrue(coordinator.registerAppOnStartup())

        // Parcel media starts at GAINED.
        assertEquals(MediaFocusState.GAINED, appAudioFocus.setMediaPlaybackWanted(true))

        // Telecom call connects and voice focus acquires under Telecom -> parcel media ducks.
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = false,
            activeCallLabel = "Bob Resident",
            regionName = null,
            incomingCall = null,
        )
        advanceUntilIdle()
        assertTrue(focusController.acquire())
        assertEquals(MediaFocusState.DUCKED, appAudioFocus.mediaFocusState.value)

        // Telecom places call on hold -> voice suspends and parcel media pauses.
        bridge.lastOnSetInactive?.invoke()
        assertTrue(coordinator.isCallOnHold.value)
        assertTrue(focusController.isFocusMuted)
        assertEquals(1, suspendedCount)
        assertEquals(MediaFocusState.PAUSED, appAudioFocus.mediaFocusState.value)

        // If Telecom rejects setActive() (e.g. cellular call still active), voice stays suspended.
        val handle = bridge.handles.single()
        val initialSetActiveCount = handle.setActiveCalls.size
        handle.nextSetActiveResult = false
        assertFalse(focusController.reacquire())
        advanceUntilIdle()
        assertEquals(initialSetActiveCount + 1, handle.setActiveCalls.size)
        assertTrue(coordinator.isCallOnHold.value)
        assertTrue(focusController.isFocusMuted)
        assertEquals(0, restoredCount)
        assertEquals(MediaFocusState.PAUSED, appAudioFocus.mediaFocusState.value)

        // Once Telecom accepts setActive(), hold clears, voice restores, and parcel media returns to DUCKED.
        handle.nextSetActiveResult = true
        assertFalse(focusController.reacquire()) // async coroutine not yet run; stays suspended until Telecom confirms
        advanceUntilIdle()
        assertEquals(initialSetActiveCount + 2, handle.setActiveCalls.size)
        assertFalse(coordinator.isCallOnHold.value)
        assertFalse(focusController.isFocusMuted)
        assertEquals(1, restoredCount)
        assertEquals(MediaFocusState.DUCKED, appAudioFocus.mediaFocusState.value)

        focusController.release()
        coordinator.close()
        advanceUntilIdle()
        assertEquals(MediaFocusState.GAINED, appAudioFocus.mediaFocusState.value)
    }

    @Test
    fun `Telecom session end while held falls back cleanly to raw AudioManager focus`() = runTest {
        val bridge = FakeTelecomCallsBridge()
        val audioBridge = FakeVoiceAudioBridge()
        var suspendedCount = 0
        var restoredCount = 0
        val focusController = VoiceAudioFocusController(
            bridge = audioBridge,
            sdkInt = 35,
            onFocusSuspended = { suspendedCount++ },
            onFocusRestored = { restoredCount++ },
        )
        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
            onTelecomHoldChanged = { focusController.onTelecomHoldChanged(it) },
            onTelecomOwnershipChanged = { focusController.setTelecomManaged(it) },
        )
        assertTrue(coordinator.registerAppOnStartup())

        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = false,
            activeCallLabel = "Alice Resident",
            regionName = null,
            incomingCall = null,
        )
        advanceUntilIdle()
        assertTrue(focusController.acquire())

        // Put Telecom call on hold, then simulate Telecom dropping ownership while held.
        bridge.lastOnSetInactive?.invoke()
        assertTrue(focusController.isFocusMuted)
        assertEquals(1, suspendedCount)

        bridge.handles.single().completed.complete(Unit)
        advanceUntilIdle()

        // Ownership dropped -> VoiceAudioFocusController acquired raw focus and restored audio.
        assertFalse(focusController.isTelecomManaged)
        assertTrue(focusController.isAcquired)
        assertFalse(focusController.isFocusMuted)
        assertEquals(1, audioBridge.requestFocusCalls)
        assertEquals(1, restoredCount)

        focusController.release()
    }

    @Test
    fun `pre-ready disconnects deliver exact REJECTED, MISSED, CANCELED, and LOCAL causes when onSessionReady arrives`() = runTest {
        val bridge = FakeTelecomCallsBridge()
        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
        )
        assertTrue(coordinator.registerAppOnStartup())

        // 1. REJECTED before onSessionReady
        val gateRejected = CompletableDeferred<Unit>()
        bridge.sessionReadyGate = gateRejected
        coordinator.registerIncomingCall(
            IncomingVoiceCall(
                callId = "call-pre-rejected",
                sessionId = UUID.randomUUID(),
                callerName = "Alice",
                sessionName = "Alice",
                isGroupCall = false,
            ),
        )
        runCurrent()
        coordinator.onIncomingCallRejectedLocally("call-pre-rejected")
        assertFalse(coordinator.hasActiveTelecomCall.value)
        val _ = gateRejected.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(DisconnectCause.REJECTED), bridge.handles.last().disconnectCauses)

        // 2. MISSED before onSessionReady
        val gateMissed = CompletableDeferred<Unit>()
        bridge.sessionReadyGate = gateMissed
        coordinator.registerIncomingCall(
            IncomingVoiceCall(
                callId = "call-pre-missed",
                sessionId = UUID.randomUUID(),
                callerName = "Bob",
                sessionName = "Bob",
                isGroupCall = false,
            ),
        )
        runCurrent()
        coordinator.onIncomingCallTimedOut("call-pre-missed")
        assertFalse(coordinator.hasActiveTelecomCall.value)
        val _ = gateMissed.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(DisconnectCause.MISSED), bridge.handles.last().disconnectCauses)

        // 3. CANCELED before onSessionReady (incoming invite withdrawn while IDLE)
        val gateCanceled = CompletableDeferred<Unit>()
        bridge.sessionReadyGate = gateCanceled
        coordinator.registerIncomingCall(
            IncomingVoiceCall(
                callId = "call-pre-canceled",
                sessionId = UUID.randomUUID(),
                callerName = "Carol",
                sessionName = "Carol",
                isGroupCall = false,
            ),
        )
        runCurrent()
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.IDLE,
            voiceContinuityActive = false,
            isSpatialChannel = false,
            activeCallLabel = null,
            regionName = null,
            incomingCall = null,
        )
        assertFalse(coordinator.hasActiveTelecomCall.value)
        val _ = gateCanceled.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(DisconnectCause.CANCELED), bridge.handles.last().disconnectCauses)

        // 4. LOCAL before onSessionReady (outgoing spatial hang-up)
        val gateLocal = CompletableDeferred<Unit>()
        bridge.sessionReadyGate = gateLocal
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTING,
            voiceContinuityActive = false,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Sandbox",
            incomingCall = null,
        )
        runCurrent()
        coordinator.onLocalHangUp()
        assertFalse(coordinator.hasActiveTelecomCall.value)
        val _ = gateLocal.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(DisconnectCause.LOCAL), bridge.handles.last().disconnectCauses)
    }

    @Test
    fun `pre-ready disconnect cancels session cleanly when onSessionReady never arrives`() = runTest {
        val bridge = FakeTelecomCallsBridge().apply {
            sessionReadyGate = CompletableDeferred()
        }
        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
        )
        assertTrue(coordinator.registerAppOnStartup())

        coordinator.registerIncomingCall(
            IncomingVoiceCall(
                callId = "call-never-ready",
                sessionId = UUID.randomUUID(),
                callerName = "Dave",
                sessionName = "Dave",
                isGroupCall = false,
            ),
        )
        runCurrent()
        coordinator.onIncomingCallRejectedLocally("call-never-ready")
        advanceUntilIdle()

        assertEquals(1, bridge.addCallCancelledCount)
        assertTrue(bridge.handles.single().disconnectCauses.isEmpty())
        assertFalse(coordinator.hasActiveTelecomCall.value)
    }

    @Test
    fun `scope cancellation with close disconnects active Telecom handle under NonCancellable`() = runTest {
        val bridge = FakeTelecomCallsBridge()
        val hostScope = CoroutineScope(coroutineContext + SupervisorJob())
        val coordinator = VoiceTelecomCoordinator(
            scope = hostScope,
            bridge = bridge,
        )
        val _ = hostScope.coroutineContext[Job]?.invokeOnCompletion {
            coordinator.close()
        }
        assertTrue(coordinator.registerAppOnStartup())

        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Sandbox",
            incomingCall = null,
        )
        advanceUntilIdle()
        assertTrue(coordinator.hasActiveTelecomCall.value)

        hostScope.cancel()
        advanceUntilIdle()

        assertEquals(listOf(DisconnectCause.LOCAL), bridge.handles.single().disconnectCauses)
        assertFalse(coordinator.hasActiveTelecomCall.value)
    }

    @Test
    fun `syncVoiceSession cancels unanswered incoming call when incomingCall becomes null while leaving connected call intact`() = runTest {
        val bridge = FakeTelecomCallsBridge()
        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
        )
        assertTrue(coordinator.registerAppOnStartup())

        val incoming = IncomingVoiceCall(
            callId = "call-dnd-cancel",
            sessionId = UUID.randomUUID(),
            callerName = "Alice",
            sessionName = "Alice",
            isGroupCall = false,
        )
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.IDLE,
            voiceContinuityActive = false,
            isSpatialChannel = false,
            activeCallLabel = null,
            regionName = "Sandbox",
            incomingCall = incoming,
        )
        advanceUntilIdle()
        assertEquals(1, bridge.handles.size)
        assertTrue(coordinator.hasActiveTelecomCall.value)

        // Suppressing the ringing invite (e.g. DND enabled or silenced mid-ring) cancels it with CANCELED.
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.IDLE,
            voiceContinuityActive = false,
            isSpatialChannel = false,
            activeCallLabel = null,
            regionName = "Sandbox",
            incomingCall = null,
        )
        advanceUntilIdle()
        assertEquals(listOf(DisconnectCause.CANCELED), bridge.handles.first().disconnectCauses)
        assertFalse(coordinator.hasActiveTelecomCall.value)

        // An active connected voice session remains registered and intact when incomingCall is null.
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = false,
            isSpatialChannel = false,
            activeCallLabel = "Bob",
            regionName = "Sandbox",
            incomingCall = null,
        )
        advanceUntilIdle()
        assertEquals(2, bridge.handles.size)
        assertTrue(coordinator.hasActiveTelecomCall.value)
        assertTrue(bridge.handles.last().disconnectCauses.isEmpty())

        // Re-syncing while connected with incomingCall = null keeps the active Telecom call intact.
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = false,
            isSpatialChannel = false,
            activeCallLabel = "Bob",
            regionName = "Sandbox",
            incomingCall = null,
        )
        advanceUntilIdle()
        assertEquals(2, bridge.handles.size)
        assertTrue(coordinator.hasActiveTelecomCall.value)
        assertTrue(bridge.handles.last().disconnectCauses.isEmpty())

        coordinator.close()
        advanceUntilIdle()
    }

    @Test
    fun `incoming call during active spatial voice registers alongside spatial session without overwriting state`() = runTest {
        val bridge = FakeTelecomCallsBridge()
        val mutes = mutableListOf<Boolean>()
        val holds = mutableListOf<Boolean>()
        val ownership = mutableListOf<Boolean>()
        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
            onTelecomMuteChanged = { mutes += it },
            onTelecomHoldChanged = { holds += it },
            onTelecomOwnershipChanged = { ownership += it },
        )
        assertTrue(coordinator.registerAppOnStartup())

        // Join active spatial voice.
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Alpha Island",
            incomingCall = null,
        )
        advanceUntilIdle()

        val spatialHandle = bridge.handlesByCallId[VoiceTelecomCoordinator.SPATIAL_CALL_ID]!!
        val btEndpoint = TelecomCallEndpoint("bt-1", "Pixel Buds", CallEndpointCompat.TYPE_BLUETOOTH)
        val speakerEndpoint = TelecomCallEndpoint("sp-1", "Speaker", CallEndpointCompat.TYPE_SPEAKER)
        spatialHandle.availableEndpoints.value = listOf(btEndpoint, speakerEndpoint)
        spatialHandle.currentEndpoint.value = btEndpoint
        advanceUntilIdle()

        assertEquals(1, bridge.requests.size)
        assertEquals("Spatial Voice · Alpha Island", coordinator.activeCallDisplayName.value)
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, coordinator.telecomRoutingState.value.activeRoute?.deviceType)
        assertEquals(listOf(false), mutes)

        // Incoming P2P call arrives while spatial voice is active.
        val incoming = IncomingVoiceCall(
            callId = "call-during-spatial-1",
            sessionId = UUID.randomUUID(),
            callerName = "Alice Resident",
            sessionName = "Alice Resident",
            isGroupCall = false,
        )
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Alpha Island",
            incomingCall = incoming,
        )
        advanceUntilIdle()

        assertEquals(2, bridge.requests.size)
        assertEquals(CallAttributesCompat.DIRECTION_INCOMING, bridge.requests.last().direction)
        assertEquals("call-during-spatial-1", bridge.requests.last().callId)
        assertTrue(spatialHandle.disconnectCauses.isEmpty())
        assertEquals("Spatial Voice · Alpha Island", coordinator.activeCallDisplayName.value)
        assertEquals(listOf(true), ownership)

        // Ringing incoming session's endpoint, mute, and hold updates must not overwrite live spatial session.
        val incomingHandle = bridge.handlesByCallId["call-during-spatial-1"]!!
        incomingHandle.availableEndpoints.value = listOf(speakerEndpoint)
        incomingHandle.currentEndpoint.value = speakerEndpoint
        incomingHandle.isMuted.value = true
        bridge.onSetInactiveByCallId["call-during-spatial-1"]?.invoke()
        advanceUntilIdle()

        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, coordinator.telecomRoutingState.value.activeRoute?.deviceType)
        assertEquals(listOf(false), mutes)
        assertFalse(coordinator.isCallOnHold.value)
        assertTrue(holds.isEmpty())

        coordinator.close()
        advanceUntilIdle()
        assertEquals(listOf(DisconnectCause.LOCAL), spatialHandle.disconnectCauses)
        assertEquals(listOf(DisconnectCause.LOCAL), incomingHandle.disconnectCauses)
        assertFalse(coordinator.hasActiveTelecomCall.value)
    }

    @Test
    fun `Telecom decline and ring timeout during held spatial voice preserve spatial session and ownership`() = runTest {
        val bridge = FakeTelecomCallsBridge()
        val rejected = mutableListOf<String>()
        var hangUps = 0
        val ownership = mutableListOf<Boolean>()
        val holds = mutableListOf<Boolean>()
        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
            onTelecomRejectIncoming = { rejected += it },
            onTelecomHangUp = { hangUps++ },
            onTelecomOwnershipChanged = { ownership += it },
            onTelecomHoldChanged = { holds += it },
        )
        assertTrue(coordinator.registerAppOnStartup())

        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Sandbox",
            incomingCall = null,
        )
        advanceUntilIdle()
        val spatialHandle = bridge.handlesByCallId[VoiceTelecomCoordinator.SPATIAL_CALL_ID]!!

        // Telecom puts spatial voice on hold when an incoming invite rings.
        bridge.onSetInactiveByCallId[VoiceTelecomCoordinator.SPATIAL_CALL_ID]?.invoke()
        assertTrue(coordinator.isCallOnHold.value)

        val invite1 = IncomingVoiceCall(
            callId = "call-decline-1",
            sessionId = UUID.randomUUID(),
            callerName = "Bob",
            sessionName = "Bob",
            isGroupCall = false,
        )
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Sandbox",
            incomingCall = invite1,
        )
        advanceUntilIdle()

        // User declines invite1 via Telecom headset/Auto button.
        bridge.onDisconnectByCallId["call-decline-1"]?.invoke(DisconnectCause.REJECTED)
        advanceUntilIdle()

        assertEquals(listOf("call-decline-1"), rejected)
        assertEquals(0, hangUps)
        assertTrue(spatialHandle.disconnectCauses.isEmpty())
        assertTrue(coordinator.hasActiveTelecomCall.value)
        assertTrue(coordinator.isCallOnHold.value)
        assertEquals(listOf(true), ownership)

        // Second invite arrives and times out locally.
        val invite2 = IncomingVoiceCall(
            callId = "call-timeout-2",
            sessionId = UUID.randomUUID(),
            callerName = "Carol",
            sessionName = "Carol",
            isGroupCall = false,
        )
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Sandbox",
            incomingCall = invite2,
        )
        advanceUntilIdle()

        coordinator.onIncomingCallTimedOut("call-timeout-2")
        advanceUntilIdle()

        assertEquals(listOf(DisconnectCause.MISSED), bridge.handlesByCallId["call-timeout-2"]?.disconnectCauses)
        assertTrue(spatialHandle.disconnectCauses.isEmpty())
        assertTrue(coordinator.hasActiveTelecomCall.value)
        assertEquals(listOf(true), ownership)
        assertEquals(listOf(true), holds)

        coordinator.close()
        advanceUntilIdle()
    }

    @Test
    fun `second incoming invite during spatial voice cancels only previous pending invite`() = runTest {
        val bridge = FakeTelecomCallsBridge()
        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
        )
        assertTrue(coordinator.registerAppOnStartup())

        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Sandbox",
            incomingCall = null,
        )
        advanceUntilIdle()
        val spatialHandle = bridge.handlesByCallId[VoiceTelecomCoordinator.SPATIAL_CALL_ID]!!

        val invite1 = IncomingVoiceCall(
            callId = "call-first",
            sessionId = UUID.randomUUID(),
            callerName = "Alice",
            sessionName = "Alice",
            isGroupCall = false,
        )
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Sandbox",
            incomingCall = invite1,
        )
        advanceUntilIdle()

        val invite2 = IncomingVoiceCall(
            callId = "call-second",
            sessionId = UUID.randomUUID(),
            callerName = "Bob",
            sessionName = "Bob",
            isGroupCall = false,
        )
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Sandbox",
            incomingCall = invite2,
        )
        advanceUntilIdle()

        assertEquals(3, bridge.requests.size)
        assertTrue(spatialHandle.disconnectCauses.isEmpty())
        assertEquals(listOf(DisconnectCause.CANCELED), bridge.handlesByCallId["call-first"]?.disconnectCauses)
        assertTrue(bridge.handlesByCallId["call-second"]!!.disconnectCauses.isEmpty())
        assertTrue(coordinator.hasActiveTelecomCall.value)

        coordinator.close()
        advanceUntilIdle()
    }

    @Test
    fun `Telecom answer during spatial voice survives incomingCall clearing and promotes on multiagent connect`() = runTest {
        val bridge = FakeTelecomCallsBridge()
        val answered = mutableListOf<String>()
        val holds = mutableListOf<Boolean>()
        val ownership = mutableListOf<Boolean>()
        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
            onTelecomAnswerIncoming = { answered += it },
            onTelecomHoldChanged = { holds += it },
            onTelecomOwnershipChanged = { ownership += it },
        )
        assertTrue(coordinator.registerAppOnStartup())

        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Alpha Island",
            incomingCall = null,
        )
        advanceUntilIdle()
        val spatialHandle = bridge.handlesByCallId[VoiceTelecomCoordinator.SPATIAL_CALL_ID]!!

        val incoming = IncomingVoiceCall(
            callId = "call-promote-telecom",
            sessionId = UUID.randomUUID(),
            callerName = "Alice Resident",
            sessionName = "Alice Resident",
            isGroupCall = false,
        )
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Alpha Island",
            incomingCall = incoming,
        )
        advanceUntilIdle()
        val incomingHandle = bridge.handlesByCallId["call-promote-telecom"]!!

        // Telecom puts spatial voice on hold, then user answers via Bluetooth headset / Auto.
        bridge.onSetInactiveByCallId[VoiceTelecomCoordinator.SPATIAL_CALL_ID]?.invoke()
        bridge.onAnswerByCallId["call-promote-telecom"]?.invoke(CallAttributesCompat.CALL_TYPE_AUDIO_CALL)
        assertEquals(listOf("call-promote-telecom"), answered)

        // VoiceController.acceptIncomingCall() clears _incomingCall while spatial voice is still connected.
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Alpha Island",
            incomingCall = null,
        )
        advanceUntilIdle()

        // Answered pending session must stay alive until multiagent takes over.
        assertTrue(incomingHandle.disconnectCauses.isEmpty())
        assertTrue(spatialHandle.disconnectCauses.isEmpty())

        // joinMultiagent() starts connecting -> promotes incoming session and disconnects spatial session.
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTING,
            voiceContinuityActive = true,
            isSpatialChannel = false,
            activeCallLabel = "Alice Resident",
            regionName = "Alpha Island",
            incomingCall = null,
        )
        advanceUntilIdle()

        assertEquals(2, bridge.requests.size)
        assertEquals(listOf(DisconnectCause.LOCAL), spatialHandle.disconnectCauses)
        assertTrue(incomingHandle.disconnectCauses.isEmpty())
        assertEquals("Alice Resident", coordinator.activeCallDisplayName.value)
        assertFalse(coordinator.isCallOnHold.value)
        assertEquals(listOf(true, false), holds)
        assertTrue(incomingHandle.setActiveCalls.isEmpty())

        // Multiagent reaches CONNECTED -> calls setActive() on the promoted incoming handle.
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = false,
            activeCallLabel = "Alice Resident",
            regionName = "Alpha Island",
            incomingCall = null,
        )
        advanceUntilIdle()

        assertEquals(2, bridge.requests.size)
        assertEquals(1, incomingHandle.setActiveCalls.size)
        assertEquals(listOf(true), ownership)

        coordinator.close()
        advanceUntilIdle()
    }

    @Test
    fun `local answer during spatial voice answers pending handle and promotes on multiagent connect`() = runTest {
        val bridge = FakeTelecomCallsBridge()
        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
        )
        assertTrue(coordinator.registerAppOnStartup())

        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Sandbox",
            incomingCall = null,
        )
        advanceUntilIdle()
        val spatialHandle = bridge.handlesByCallId[VoiceTelecomCoordinator.SPATIAL_CALL_ID]!!

        val incoming = IncomingVoiceCall(
            callId = "call-promote-local",
            sessionId = UUID.randomUUID(),
            callerName = "Bob Resident",
            sessionName = "Bob Resident",
            isGroupCall = false,
        )
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Sandbox",
            incomingCall = incoming,
        )
        advanceUntilIdle()
        val incomingHandle = bridge.handlesByCallId["call-promote-local"]!!

        // User answers in-app -> calls answerAudio() on pending incoming handle.
        coordinator.onLocalCallAnswered("call-promote-local")
        advanceUntilIdle()
        assertEquals(1, incomingHandle.answerAudioCalls.size)

        // _incomingCall clears before joinMultiagent() transitions channel.
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Sandbox",
            incomingCall = null,
        )
        advanceUntilIdle()
        assertTrue(incomingHandle.disconnectCauses.isEmpty())

        // Multiagent connects -> promotes incoming handle and disconnects spatial handle.
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = false,
            activeCallLabel = "Bob Resident",
            regionName = "Sandbox",
            incomingCall = null,
        )
        advanceUntilIdle()

        assertEquals(2, bridge.requests.size)
        assertEquals(listOf(DisconnectCause.LOCAL), spatialHandle.disconnectCauses)
        assertTrue(incomingHandle.disconnectCauses.isEmpty())
        assertEquals(1, incomingHandle.setActiveCalls.size)
        assertEquals("Bob Resident", coordinator.activeCallDisplayName.value)

        coordinator.close()
        advanceUntilIdle()
    }

    @Test
    fun `accept failure cleans up answered pending incoming session and keeps held spatial voice resumable`() = runTest {
        val bridge = FakeTelecomCallsBridge()
        val holds = mutableListOf<Boolean>()
        val ownership = mutableListOf<Boolean>()
        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
            onTelecomHoldChanged = { holds += it },
            onTelecomOwnershipChanged = { ownership += it },
        )
        assertTrue(coordinator.registerAppOnStartup())

        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Sandbox",
            incomingCall = null,
        )
        advanceUntilIdle()
        val spatialHandle = bridge.handlesByCallId[VoiceTelecomCoordinator.SPATIAL_CALL_ID]!!
        val initialSpatialSetActiveCalls = spatialHandle.setActiveCalls.size

        val incoming = IncomingVoiceCall(
            callId = "call-accept-fail",
            sessionId = UUID.randomUUID(),
            callerName = "Dave Resident",
            sessionName = "Dave Resident",
            isGroupCall = false,
        )
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Sandbox",
            incomingCall = incoming,
        )
        advanceUntilIdle()
        val incomingHandle = bridge.handlesByCallId["call-accept-fail"]!!

        // Spatial call placed on hold, incoming call answered via Telecom, then accept fails.
        bridge.onSetInactiveByCallId[VoiceTelecomCoordinator.SPATIAL_CALL_ID]?.invoke()
        bridge.onAnswerByCallId["call-accept-fail"]?.invoke(CallAttributesCompat.CALL_TYPE_AUDIO_CALL)
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Sandbox",
            incomingCall = null,
        )
        advanceUntilIdle()

        coordinator.onIncomingCallAcceptFailed("call-accept-fail")
        assertTrue(coordinator.isCallOnHold.value)
        assertTrue(coordinator.requestResumeCall())
        advanceUntilIdle()

        assertEquals(listOf(DisconnectCause.LOCAL), incomingHandle.disconnectCauses)
        assertTrue(spatialHandle.disconnectCauses.isEmpty())
        assertEquals(initialSpatialSetActiveCalls + 1, spatialHandle.setActiveCalls.size)
        assertFalse(coordinator.isCallOnHold.value)
        assertEquals(listOf(true, false), holds)
        assertEquals(listOf(true), ownership)

        coordinator.close()
        advanceUntilIdle()
    }

    @Test
    fun `unanswered incoming call during spatial teleport continuity does not disconnect spatial voice`() = runTest {
        val bridge = FakeTelecomCallsBridge()
        val coordinator = VoiceTelecomCoordinator(
            scope = this,
            bridge = bridge,
        )
        assertTrue(coordinator.registerAppOnStartup())

        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.CONNECTED,
            voiceContinuityActive = true,
            isSpatialChannel = true,
            activeCallLabel = "Spatial Voice",
            regionName = "Alpha Island",
            incomingCall = null,
        )
        advanceUntilIdle()
        val spatialHandle = bridge.handlesByCallId[VoiceTelecomCoordinator.SPATIAL_CALL_ID]!!

        // Teleporting: voiceState is IDLE, voiceContinuityActive is true, isSpatialChannel is false,
        // and an incoming call rings at the same time.
        val incoming = IncomingVoiceCall(
            callId = "call-during-teleport",
            sessionId = UUID.randomUUID(),
            callerName = "Eve",
            sessionName = "Eve",
            isGroupCall = false,
        )
        coordinator.syncVoiceSession(
            voiceState = VoiceSessionState.IDLE,
            voiceContinuityActive = true,
            isSpatialChannel = false,
            activeCallLabel = "Spatial Voice",
            regionName = "Beta Plaza",
            incomingCall = incoming,
        )
        advanceUntilIdle()

        assertEquals(2, bridge.requests.size)
        assertTrue(spatialHandle.disconnectCauses.isEmpty())
        assertTrue(bridge.handlesByCallId["call-during-teleport"]!!.disconnectCauses.isEmpty())
        assertTrue(coordinator.hasActiveTelecomCall.value)

        coordinator.close()
        advanceUntilIdle()
    }
}
