package app.linkpoint.viewer.voice

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import app.linkpoint.viewer.audio.MediaFocusState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VoiceAudioFocusControllerTest {

    private class FakeAudioBridge(
        initialMode: Int = AudioManager.MODE_NORMAL,
        initialSpeakerphone: Boolean = false,
    ) : VoiceAudioFocusController.AudioBridge {
        var currentMode: Int = initialMode
        var currentSpeakerphoneOn: Boolean = initialSpeakerphone
        var isSpeakerphoneOnCallCount: Int = 0
        var setSpeakerphoneOnCallCount: Int = 0
        var focusRequestCount: Int = 0
        var focusAbandonCount: Int = 0
        var lastAbandonExternalLoss: Boolean = false
        var nextFocusResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        var noisyRegistered: Boolean = false
        var scoReceiverRegistered: Boolean = false
        var commListenerRegistered: Boolean = false
        var deviceCallbackRegistered: Boolean = false
        var availableCommDevices: List<Int> = emptyList()
        var availableOutputDevices: List<Int> = emptyList()
        var selectedCommDeviceType: Int? = null
        var clearCommDeviceCount: Int = 0
        var failingCommDeviceTypes: Set<Int> = emptySet()
        val setCommDeviceAttempts: MutableList<Int> = mutableListOf()
        var scoAvailableOffCall: Boolean = true
        var scoStartedCount: Int = 0
        var scoStoppedCount: Int = 0
        var currentBluetoothScoOn: Boolean = false
        var startBluetoothScoError: Throwable? = null
        var setBluetoothScoOnError: Throwable? = null
        val telecomVoiceActiveHistory: MutableList<Boolean> = mutableListOf()
        val telecomVoiceHeldHistory: MutableList<Boolean> = mutableListOf()

        private var focusListener: ((Int) -> Unit)? = null
        private var noisyListener: (() -> Unit)? = null
        private var scoListener: ((Int, Boolean) -> Unit)? = null
        private var deviceCallback: (() -> Unit)? = null
        private var commDeviceListener: ((Int?) -> Unit)? = null

        override fun getMode(): Int = currentMode
        override fun setMode(mode: Int) {
            currentMode = mode
        }
        override fun isSpeakerphoneOn(): Boolean {
            isSpeakerphoneOnCallCount++
            return currentSpeakerphoneOn
        }
        override fun setSpeakerphoneOn(on: Boolean) {
            setSpeakerphoneOnCallCount++
            currentSpeakerphoneOn = on
        }

        override fun requestAudioFocus(onFocusChange: (Int) -> Unit): Int {
            focusRequestCount++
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
            lastAbandonExternalLoss = externalLoss
            focusListener = null
        }

        override fun setTelecomVoiceActive(active: Boolean) {
            telecomVoiceActiveHistory += active
        }

        override fun setTelecomVoiceHeld(held: Boolean) {
            telecomVoiceHeldHistory += held
        }

        override fun getAvailableCommunicationDeviceTypes(): List<Int> = availableCommDevices

        override fun setCommunicationDeviceByType(type: Int): Boolean {
            setCommDeviceAttempts += type
            if (type !in availableCommDevices || type in failingCommDeviceTypes) return false
            selectedCommDeviceType = type
            return true
        }

        override fun clearCommunicationDevice() {
            clearCommDeviceCount++
            selectedCommDeviceType = null
        }

        override fun registerCommunicationDeviceListener(onChanged: (Int?) -> Unit) {
            commListenerRegistered = true
            commDeviceListener = onChanged
        }

        override fun unregisterCommunicationDeviceListener() {
            commListenerRegistered = false
            commDeviceListener = null
        }

        override fun getAvailableOutputDeviceTypes(): List<Int> = availableOutputDevices
        override fun isBluetoothScoAvailableOffCall(): Boolean = scoAvailableOffCall
        override fun startBluetoothSco() {
            scoStartedCount++
            startBluetoothScoError?.let { throw it }
        }
        override fun stopBluetoothSco() {
            scoStoppedCount++
        }
        override fun setBluetoothScoOn(on: Boolean) {
            if (on) {
                setBluetoothScoOnError?.let { throw it }
            }
            currentBluetoothScoOn = on
        }

        override fun registerAudioDeviceCallback(onDevicesChanged: () -> Unit) {
            deviceCallbackRegistered = true
            deviceCallback = onDevicesChanged
        }

        override fun unregisterAudioDeviceCallback() {
            deviceCallbackRegistered = false
            deviceCallback = null
        }

        override fun registerAudioBecomingNoisyReceiver(onNoisy: () -> Unit) {
            noisyRegistered = true
            noisyListener = onNoisy
        }

        override fun unregisterAudioBecomingNoisyReceiver() {
            noisyRegistered = false
            noisyListener = null
        }

        override fun registerScoStateReceiver(onScoState: (Int, Boolean) -> Unit) {
            scoReceiverRegistered = true
            scoListener = onScoState
        }

        override fun unregisterScoStateReceiver() {
            scoReceiverRegistered = false
            scoListener = null
        }

        fun dispatchFocusChange(change: Int) {
            focusListener?.invoke(change)
        }
        fun dispatchNoisy() {
            noisyListener?.invoke()
        }
        fun dispatchScoState(
            state: Int,
            isInitialSticky: Boolean = false,
        ) {
            scoListener?.invoke(state, isInitialSticky)
        }
        fun dispatchDevicesChanged() {
            deviceCallback?.invoke()
        }
        fun dispatchCommDeviceChanged(type: Int?) {
            commDeviceListener?.invoke(type)
        }
    }

    @Test
    fun acquireAndReleaseManageFocusModeReceiversAndAreIdempotent() {
        val bridge = FakeAudioBridge(initialMode = AudioManager.MODE_NORMAL).apply {
            availableCommDevices = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        }
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = {},
            onFocusRestored = {},
        )

        controller.acquire()
        controller.acquire() // idempotent
        assertTrue(controller.isAcquired)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, bridge.currentMode)
        assertEquals(1, bridge.focusRequestCount)
        assertTrue(bridge.noisyRegistered)
        assertTrue(bridge.commListenerRegistered)
        assertTrue(bridge.deviceCallbackRegistered)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, bridge.selectedCommDeviceType)

        controller.release()
        controller.release() // idempotent
        assertFalse(controller.isAcquired)
        assertEquals(AudioManager.MODE_NORMAL, bridge.currentMode)
        assertEquals(1, bridge.focusAbandonCount)
        assertEquals(1, bridge.clearCommDeviceCount)
        assertFalse(bridge.noisyRegistered)
        assertFalse(bridge.commListenerRegistered)
        assertFalse(bridge.deviceCallbackRegistered)
        assertNull(controller.activeCommunicationDeviceType)
    }

    @Test
    fun transientFocusLossSuspendsAndGainRestoresWithoutOverridingManualMute() {
        val bridge = FakeAudioBridge().apply {
            availableCommDevices = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        }
        var userMicEnabled = true
        var focusSuspended = false
        var effectiveMic = true

        fun syncMic() {
            effectiveMic = userMicEnabled && !focusSuspended
        }

        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = {
                focusSuspended = true
                syncMic()
            },
            onFocusRestored = {
                focusSuspended = false
                syncMic()
            },
        )
        controller.acquire()

        // Incoming phone call (AUDIOFOCUS_LOSS_TRANSIENT) mutes local mic without releasing session.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(controller.isFocusMuted)
        assertTrue(controller.isAcquired)
        assertFalse(effectiveMic)

        // Focus returns -> unmuted user gets mic back.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(controller.isFocusMuted)
        assertTrue(effectiveMic)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, bridge.currentMode)

        // User manually mutes mic, then another transient focus loss + gain occurs:
        // AUDIOFOCUS_GAIN must NEVER unmute a manually muted user.
        userMicEnabled = false
        syncMic()
        assertFalse(effectiveMic)

        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(effectiveMic)
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(controller.isFocusMuted)
        assertFalse(effectiveMic)

        controller.release()
    }

    @Test
    fun permanentFocusLossSuspendsAndReleasesAudioResources() {
        val bridge = FakeAudioBridge(initialMode = AudioManager.MODE_NORMAL).apply {
            availableCommDevices = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        }
        var permanentLossCount = 0
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = {},
            onFocusRestored = {},
            onFocusLostPermanently = { permanentLossCount++ },
        )
        controller.acquire()

        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(1, permanentLossCount)
        assertFalse(controller.isAcquired)
        assertEquals(1, bridge.focusAbandonCount)
        assertEquals(AudioManager.MODE_NORMAL, bridge.currentMode)
        assertFalse(bridge.noisyRegistered)
    }

    @Test
    fun api31CommunicationDevicePriorityAndBecomingNoisyFallback() {
        val bridge = FakeAudioBridge().apply {
            availableCommDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
            )
        }
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.S,
            onFocusSuspended = {},
            onFocusRestored = {},
        )
        controller.acquire()
        assertEquals(AudioDeviceInfo.TYPE_BLE_HEADSET, bridge.selectedCommDeviceType)

        // BLE disconnects -> falls back to Bluetooth SCO.
        bridge.availableCommDevices = listOf(
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        )
        bridge.dispatchDevicesChanged()
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, bridge.selectedCommDeviceType)

        // Bluetooth SCO disconnects -> falls back to wired headset.
        bridge.availableCommDevices = listOf(
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
        )
        bridge.dispatchDevicesChanged()
        assertEquals(AudioDeviceInfo.TYPE_WIRED_HEADSET, bridge.selectedCommDeviceType)

        // Wired headset unplugged -> ACTION_AUDIO_BECOMING_NOISY routes safely to earpiece (not speaker).
        bridge.availableCommDevices = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        bridge.dispatchNoisy()
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, bridge.selectedCommDeviceType)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, controller.activeCommunicationDeviceType)

        controller.release()
    }

    @Test
    fun api26To30BluetoothScoRoutingAndBecomingNoisyFallback() {
        val bridge = FakeAudioBridge(initialSpeakerphone = true).apply {
            availableOutputDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            )
        }
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.Q, // API 29
            onFocusSuspended = {},
            onFocusRestored = {},
        )
        controller.acquire()
        assertTrue(bridge.scoReceiverRegistered)
        assertEquals(1, bridge.scoStartedCount)
        assertTrue(bridge.currentBluetoothScoOn)
        assertFalse(bridge.currentSpeakerphoneOn)

        // SCO connects.
        bridge.dispatchScoState(LegacyAudioApi26To30.SCO_AUDIO_STATE_CONNECTED)
        assertTrue(bridge.currentBluetoothScoOn)
        assertFalse(bridge.currentSpeakerphoneOn)
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, controller.activeCommunicationDeviceType)

        // Headset unplugs -> ACTION_AUDIO_BECOMING_NOISY disables SCO and keeps speakerphone off.
        bridge.availableOutputDevices = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        bridge.dispatchNoisy()
        assertFalse(bridge.currentBluetoothScoOn)
        assertEquals(1, bridge.scoStoppedCount)
        assertFalse(bridge.currentSpeakerphoneOn)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, controller.activeCommunicationDeviceType)

        controller.release()
        assertFalse(bridge.scoReceiverRegistered)
        assertTrue(bridge.currentSpeakerphoneOn) // restored prior speakerphone state
    }

    @Test
    fun api31ClearsCommunicationDeviceWhenNoPreferredDeviceExists() {
        val bridge = FakeAudioBridge().apply {
            availableCommDevices = listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET)
        }
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.S,
            onFocusSuspended = {},
            onFocusRestored = {},
        )
        controller.acquire()
        assertEquals(AudioDeviceInfo.TYPE_WIRED_HEADSET, bridge.selectedCommDeviceType)
        assertEquals(0, bridge.clearCommDeviceCount)

        // Headset disconnects and no supported communication device remains.
        bridge.availableCommDevices = emptyList()
        bridge.dispatchDevicesChanged()
        assertEquals(1, bridge.clearCommDeviceCount)
        assertNull(bridge.selectedCommDeviceType)
        assertNull(controller.activeCommunicationDeviceType)

        controller.release()
    }

    @Test
    fun api26To30ScoDisconnectResetsScoRequestedSoReconnectRestartsSco() {
        val bridge = FakeAudioBridge().apply {
            availableOutputDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            )
        }
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.Q, // API 29
            onFocusSuspended = {},
            onFocusRestored = {},
        )
        controller.acquire()
        assertEquals(1, bridge.scoStartedCount)

        // SCO disconnects via broadcast (e.g. headset dropped SCO link).
        bridge.dispatchScoState(LegacyAudioApi26To30.SCO_AUDIO_STATE_DISCONNECTED)
        assertFalse(bridge.currentBluetoothScoOn)
        assertFalse(bridge.currentSpeakerphoneOn)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, controller.activeCommunicationDeviceType)

        // Headset reconnects and audio devices change -> startBluetoothSco() MUST be called again.
        bridge.availableOutputDevices = listOf(
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        )
        bridge.dispatchDevicesChanged()
        assertEquals(2, bridge.scoStartedCount)
        assertTrue(bridge.currentBluetoothScoOn)
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, controller.activeCommunicationDeviceType)

        controller.release()
    }

    @Test
    fun permanentFocusLossCanBeReacquiredAndRestoresModeAndRouting() {
        val bridge = FakeAudioBridge(initialMode = AudioManager.MODE_NORMAL).apply {
            availableCommDevices = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        }
        var permanentLossCount = 0
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = {},
            onFocusRestored = {},
            onFocusLostPermanently = { permanentLossCount++ },
        )
        assertTrue(controller.acquire())

        // External app triggers permanent AUDIOFOCUS_LOSS.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(1, permanentLossCount)
        assertTrue(controller.isFocusMuted)
        assertFalse(controller.isAcquired)
        assertTrue(bridge.lastAbandonExternalLoss)
        assertEquals(AudioManager.MODE_NORMAL, bridge.currentMode)

        // If Android denies focus during another active exclusive call, reacquire returns false.
        bridge.nextFocusResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        assertFalse(controller.reacquire())
        assertFalse(controller.isAcquired)
        assertTrue(controller.isFocusMuted)

        // Once Android grants focus again, reacquire restores mode, receivers, and routing.
        bridge.nextFocusResult = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        assertTrue(controller.reacquire())
        assertTrue(controller.isAcquired)
        assertFalse(controller.isFocusMuted)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, bridge.currentMode)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, bridge.selectedCommDeviceType)
        assertTrue(bridge.noisyRegistered)

        controller.release()
        assertFalse(bridge.lastAbandonExternalLoss)
    }

    @Test
    fun api26To30InitialStickyScoDisconnectedIsIgnoredAndReleaseStopsBluetoothSco() {
        val bridge = FakeAudioBridge().apply {
            availableOutputDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            )
        }
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.Q, // API 29
            onFocusSuspended = {},
            onFocusRestored = {},
        )
        assertTrue(controller.acquire())
        assertEquals(1, bridge.scoStartedCount)
        assertTrue(bridge.currentBluetoothScoOn)

        // Sticky initial SCO_AUDIO_STATE_DISCONNECTED broadcast delivered right after registration
        // must be ignored so scoRequested stays true and Bluetooth SCO stays active.
        bridge.dispatchScoState(LegacyAudioApi26To30.SCO_AUDIO_STATE_DISCONNECTED, isInitialSticky = true)
        assertTrue(bridge.currentBluetoothScoOn)
        assertEquals(0, bridge.scoStoppedCount)
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, controller.activeCommunicationDeviceType)

        // Releasing the controller stops Bluetooth SCO cleanly because scoRequested remained true.
        controller.release()
        assertEquals(1, bridge.scoStoppedCount)
        assertFalse(bridge.currentBluetoothScoOn)
    }

    @Test
    fun api26To30NonStickyScoDisconnectStopsBluetoothScoWhenStarted() {
        val bridge = FakeAudioBridge().apply {
            availableOutputDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            )
        }
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.Q, // API 29
            onFocusSuspended = {},
            onFocusRestored = {},
        )
        assertTrue(controller.acquire())
        assertEquals(1, bridge.scoStartedCount)

        bridge.dispatchScoState(LegacyAudioApi26To30.SCO_AUDIO_STATE_DISCONNECTED, isInitialSticky = false)
        assertEquals(1, bridge.scoStoppedCount)
        assertFalse(bridge.currentBluetoothScoOn)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, controller.activeCommunicationDeviceType)

        controller.release()
    }

    @Test
    fun api31AcquireAndReleaseNeverInvokeDeprecatedSpeakerphoneApis() {
        val bridge = FakeAudioBridge(initialSpeakerphone = true).apply {
            availableCommDevices = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        }
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.S,
            onFocusSuspended = {},
            onFocusRestored = {},
        )

        assertTrue(controller.acquire())
        bridge.dispatchDevicesChanged()
        bridge.dispatchNoisy()
        controller.release()

        assertEquals(0, bridge.isSpeakerphoneOnCallCount)
        assertEquals(0, bridge.setSpeakerphoneOnCallCount)
        assertTrue(bridge.currentSpeakerphoneOn)
    }

    @Test
    fun wiredHeadphonesSelectedAheadOfEarpieceOnApi31AndApi26To30() {
        // API 31+ communication device selection
        val api31Bridge = FakeAudioBridge().apply {
            availableCommDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            )
        }
        val api31Controller = VoiceAudioFocusController(
            bridge = api31Bridge,
            sdkInt = Build.VERSION_CODES.S,
            onFocusSuspended = {},
            onFocusRestored = {},
        )
        assertTrue(api31Controller.acquire())
        assertEquals(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, api31Bridge.selectedCommDeviceType)
        assertEquals(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, api31Controller.activeCommunicationDeviceType)
        api31Controller.release()

        // Wired headset (with mic) remains preferred over microphone-less wired headphones.
        assertEquals(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            VoiceAudioFocusController.selectPreferredDeviceType(
                listOf(
                    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                ),
            ),
        )

        // API 26-30 legacy fallback selection
        val api29Bridge = FakeAudioBridge().apply {
            availableOutputDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            )
        }
        val api29Controller = VoiceAudioFocusController(
            bridge = api29Bridge,
            sdkInt = Build.VERSION_CODES.Q,
            onFocusSuspended = {},
            onFocusRestored = {},
        )
        assertTrue(api29Controller.acquire())
        assertEquals(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, api29Controller.activeCommunicationDeviceType)
        api29Controller.release()
    }

    @Test
    fun reacquireDuringTransientLossAbandonsPriorVoiceFocusRequestBeforeRequestingNewOne() {
        val focusCallLog = mutableListOf<String>()
        var voiceListener: ((Int) -> Unit)? = null
        val coordinatorBridge = object : AppAudioFocusCoordinator.FocusBridge {
            private val activeVoiceListeners = LinkedHashMap<Long, (Int) -> Unit>()
            private val activeMediaTokens = LinkedHashSet<Long>()

            override fun requestVoiceFocus(
                token: Long,
                onFocusChange: (Int) -> Unit,
            ): Int {
                focusCallLog += "requestVoice"
                val _ = activeVoiceListeners.put(token, onFocusChange)
                voiceListener = onFocusChange
                return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }

            override fun abandonVoiceFocus(token: Long) {
                if (activeVoiceListeners.remove(token) != null) {
                    focusCallLog += "abandonVoice"
                    voiceListener = activeVoiceListeners.values.lastOrNull()
                }
            }

            override fun requestMediaFocus(
                token: Long,
                onFocusChange: (Int) -> Unit,
            ): Int {
                focusCallLog += "requestMedia"
                val _ = activeMediaTokens.add(token)
                return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }

            override fun abandonMediaFocus(token: Long) {
                if (activeMediaTokens.remove(token)) {
                    focusCallLog += "abandonMedia"
                }
            }
        }
        val coordinator = AppAudioFocusCoordinator(coordinatorBridge)
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        focusCallLog.clear()

        val audioBridge = object : VoiceAudioFocusController.AudioBridge by FakeAudioBridge() {
            override fun requestAudioFocus(onFocusChange: (Int) -> Unit): Int = coordinator.requestVoiceFocus(this, onFocusChange)

            override fun abandonAudioFocus() {
                coordinator.abandonVoiceFocus(this, externalLoss = false)
            }

            override fun abandonAudioFocus(externalLoss: Boolean) {
                coordinator.abandonVoiceFocus(this, externalLoss = externalLoss)
            }
        }
        val controller = VoiceAudioFocusController(
            bridge = audioBridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = {},
            onFocusRestored = {},
        )
        assertTrue(controller.acquire())
        assertEquals(listOf("abandonMedia", "requestVoice"), focusCallLog)

        // Transient focus loss suspends voice while controller stays acquired.
        voiceListener?.invoke(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(controller.isAcquired)
        assertTrue(controller.isFocusMuted)

        // Reacquire must abandon the previous voice AudioFocusRequest before requesting a new one,
        // and must NOT spuriously request parcel media focus in between.
        assertTrue(controller.reacquire())
        assertEquals(
            listOf("abandonMedia", "requestVoice", "abandonVoice", "requestVoice"),
            focusCallLog,
        )
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        controller.release()
    }

    @Test
    fun permanentFocusLossNotifiesSuspensionBeforeRestoringNormalMode() {
        val events = mutableListOf<String>()
        val bridge = object : VoiceAudioFocusController.AudioBridge by FakeAudioBridge(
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

            override fun clearCommunicationDevice() {
                events += "clearCommDevice"
            }

            override fun abandonAudioFocus(externalLoss: Boolean) {
                events += "abandonFocus:$externalLoss"
                focusListener = null
            }

            fun dispatchFocusChange(change: Int) {
                focusListener?.invoke(change)
            }
        }
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = { events += "onFocusSuspended" },
            onFocusRestored = { events += "onFocusRestored" },
            onFocusLostPermanently = { events += "onFocusLostPermanently" },
        )
        assertTrue(controller.acquire())
        events.clear()

        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS)

        assertTrue(controller.isFocusMuted)
        assertFalse(controller.isAcquired)
        val suspendIdx = events.indexOf("onFocusSuspended")
        val modeNormalIdx = events.indexOf("setMode:${AudioManager.MODE_NORMAL}")
        val lostIdx = events.indexOf("onFocusLostPermanently")
        assertTrue("Expected onFocusSuspended before setMode(MODE_NORMAL), got $events", suspendIdx in 0 until modeNormalIdx)
        assertTrue("Expected setMode(MODE_NORMAL) before onFocusLostPermanently, got $events", modeNormalIdx in 0 until lostIdx)
    }

    @Test
    fun focusGainRestoresCommunicationModeAndRoutingBeforeNotifyingRestored() {
        val events = mutableListOf<String>()
        val bridge = object : VoiceAudioFocusController.AudioBridge by FakeAudioBridge(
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

            fun dispatchFocusChange(change: Int) {
                focusListener?.invoke(change)
            }
        }
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = { events += "onFocusSuspended" },
            onFocusRestored = { events += "onFocusRestored" },
        )
        assertTrue(controller.acquire())
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        events.clear()

        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)

        assertFalse(controller.isFocusMuted)
        assertEquals(
            listOf(
                "setMode:${AudioManager.MODE_IN_COMMUNICATION}",
                "setCommDevice:${AudioDeviceInfo.TYPE_BUILTIN_EARPIECE}",
                "onFocusRestored",
            ),
            events,
        )
        controller.release()
    }

    @Test
    fun viewerHostHandoverWiresVoiceAndParcelAudioReconnect() {
        val rootDir = listOf(File("."), File("..")).first {
            File(it, "app/src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").exists()
        }
        val hostSrc = File(rootDir, "app/src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").readText()
        assertTrue(hostSrc.contains("session.probeOrReconnectAfterHandover()"))
        assertEquals(
            1,
            Regex("""session\.voice\.onNetworkHandover\(\)""").findAll(hostSrc).count(),
        )
        assertTrue(hostSrc.contains("parcelAudio.reconnectActiveStreams()"))
    }

    @Test
    fun onAudioModeChangedFiresOnAcquireTransientLossReacquireFocusGainAndRelease() {
        val bridge = FakeAudioBridge(initialMode = AudioManager.MODE_NORMAL).apply {
            availableCommDevices = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        }
        val recordedModes = mutableListOf<Int>()
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.Q,
            onFocusSuspended = {},
            onFocusRestored = {},
            onAudioModeChanged = { recordedModes += bridge.currentMode },
        )

        assertTrue(controller.acquire())
        assertEquals(listOf(AudioManager.MODE_IN_COMMUNICATION), recordedModes)

        // Transient loss restores MODE_NORMAL; AUDIOFOCUS_GAIN restores MODE_IN_COMMUNICATION.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(
            listOf(AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_NORMAL),
            recordedModes,
        )
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(
            listOf(
                AudioManager.MODE_IN_COMMUNICATION,
                AudioManager.MODE_NORMAL,
                AudioManager.MODE_IN_COMMUNICATION,
            ),
            recordedModes,
        )

        // Transient loss + explicit reacquire restores MODE_NORMAL then MODE_IN_COMMUNICATION.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(AudioManager.MODE_NORMAL, recordedModes.last())
        assertTrue(controller.reacquire())
        assertEquals(5, recordedModes.size)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, recordedModes.last())

        // Release restores MODE_NORMAL and triggers callback once (idempotent on second release).
        controller.release()
        controller.release()
        assertEquals(6, recordedModes.size)
        assertEquals(AudioManager.MODE_NORMAL, recordedModes.last())
    }

    @Test
    fun transientFocusLossReleasesApi31RoutingAndModeAndSuppressesCallbacksWhileMuted() {
        val events = mutableListOf<String>()
        val bridge = object : VoiceAudioFocusController.AudioBridge by FakeAudioBridge(
            initialMode = AudioManager.MODE_NORMAL,
        ) {
            var currentMode: Int = AudioManager.MODE_NORMAL
            var selectedDevice: Int? = null
            var clearCount: Int = 0
            var noisyReg: Boolean = false
            var commListenerReg: Boolean = false
            var devCallbackReg: Boolean = false
            var abandonCount: Int = 0
            var commDevices: List<Int> = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            )
            private var focusListener: ((Int) -> Unit)? = null
            private var noisyListener: (() -> Unit)? = null
            private var deviceCallback: (() -> Unit)? = null
            private var commListener: ((Int?) -> Unit)? = null

            override fun getMode(): Int = currentMode
            override fun setMode(mode: Int) {
                currentMode = mode
                events += "setMode:$mode"
            }

            override fun requestAudioFocus(onFocusChange: (Int) -> Unit): Int {
                focusListener = onFocusChange
                return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }

            override fun abandonAudioFocus(externalLoss: Boolean) {
                abandonCount++
                focusListener = null
            }

            override fun getAvailableCommunicationDeviceTypes(): List<Int> = commDevices
            override fun setCommunicationDeviceByType(type: Int): Boolean {
                if (type !in commDevices) return false
                selectedDevice = type
                events += "setCommDevice:$type"
                return true
            }

            override fun clearCommunicationDevice() {
                clearCount++
                selectedDevice = null
                events += "clearCommDevice"
            }

            override fun registerCommunicationDeviceListener(onChanged: (Int?) -> Unit) {
                commListenerReg = true
                commListener = onChanged
            }

            override fun unregisterCommunicationDeviceListener() {
                commListenerReg = false
                commListener = null
            }

            override fun registerAudioDeviceCallback(onDevicesChanged: () -> Unit) {
                devCallbackReg = true
                deviceCallback = onDevicesChanged
            }

            override fun unregisterAudioDeviceCallback() {
                devCallbackReg = false
                deviceCallback = null
            }

            override fun registerAudioBecomingNoisyReceiver(onNoisy: () -> Unit) {
                noisyReg = true
                noisyListener = onNoisy
            }

            override fun unregisterAudioBecomingNoisyReceiver() {
                noisyReg = false
                noisyListener = null
            }

            fun dispatchFocusChange(change: Int) = focusListener?.invoke(change)
            fun dispatchNoisy() = noisyListener?.invoke()
            fun dispatchDevicesChanged() = deviceCallback?.invoke()
            fun dispatchCommDeviceChanged(type: Int?) = commListener?.invoke(type)
        }

        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = { events += "onFocusSuspended" },
            onFocusRestored = { events += "onFocusRestored" },
        )

        assertTrue(controller.acquire())
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, bridge.selectedDevice)
        events.clear()

        // AUDIOFOCUS_LOSS_TRANSIENT suspends voice first, then clears communication device and restores MODE_NORMAL,
        // while keeping focus and listeners registered.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(controller.isAcquired)
        assertTrue(controller.isFocusMuted)
        assertFalse(controller.isFocusDucked)
        assertEquals(AudioManager.MODE_NORMAL, bridge.currentMode)
        assertNull(bridge.selectedDevice)
        assertNull(controller.activeCommunicationDeviceType)
        assertTrue(bridge.noisyReg)
        assertTrue(bridge.commListenerReg)
        assertTrue(bridge.devCallbackReg)
        assertEquals(0, bridge.abandonCount)
        assertEquals(
            listOf("onFocusSuspended", "clearCommDevice", "setMode:${AudioManager.MODE_NORMAL}"),
            events,
        )

        // Repeated transient loss does not duplicate mode/routing release.
        events.clear()
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(listOf("onFocusSuspended"), events)
        assertEquals(1, bridge.clearCount)

        // Routing callbacks and comm device listener updates are suppressed while muted.
        events.clear()
        bridge.dispatchDevicesChanged()
        bridge.dispatchNoisy()
        bridge.dispatchCommDeviceChanged(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        assertTrue(events.isEmpty())
        assertNull(bridge.selectedDevice)
        assertNull(controller.activeCommunicationDeviceType)

        // AUDIOFOCUS_GAIN restores mode, routing, and voice.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(controller.isFocusMuted)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, bridge.currentMode)
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, bridge.selectedDevice)
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, controller.activeCommunicationDeviceType)
        assertEquals(
            listOf(
                "setMode:${AudioManager.MODE_IN_COMMUNICATION}",
                "setCommDevice:${AudioDeviceInfo.TYPE_BLUETOOTH_SCO}",
                "onFocusRestored",
            ),
            events,
        )

        // Permanent loss or release while already transiently suspended unregisters all listeners
        // and abandons focus without duplicating mode restoration.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        events.clear()
        val clearCountBeforeRelease = bridge.clearCount
        controller.release()
        assertFalse(controller.isAcquired)
        assertFalse(bridge.noisyReg)
        assertFalse(bridge.commListenerReg)
        assertFalse(bridge.devCallbackReg)
        assertEquals(1, bridge.abandonCount)
        assertEquals(clearCountBeforeRelease, bridge.clearCount)
        assertTrue("Expected no duplicate mode/routing calls on release after transient loss, got $events", events.isEmpty())
    }

    @Test
    fun transientFocusLossReleasesLegacyScoAndSpeakerphoneAndSuppressesCallbacksWhileMuted() {
        val bridge = FakeAudioBridge(
            initialMode = AudioManager.MODE_NORMAL,
            initialSpeakerphone = true,
        ).apply {
            availableOutputDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            )
        }
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.Q,
            onFocusSuspended = {},
            onFocusRestored = {},
        )

        assertTrue(controller.acquire())
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, bridge.currentMode)
        assertEquals(1, bridge.scoStartedCount)
        assertTrue(bridge.currentBluetoothScoOn)
        assertFalse(bridge.currentSpeakerphoneOn)

        // Transient loss stops SCO, restores prior speakerphone and audio mode, and keeps receivers registered.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(controller.isAcquired)
        assertTrue(controller.isFocusMuted)
        assertEquals(AudioManager.MODE_NORMAL, bridge.currentMode)
        assertEquals(1, bridge.scoStoppedCount)
        assertFalse(bridge.currentBluetoothScoOn)
        assertTrue(bridge.currentSpeakerphoneOn)
        assertNull(controller.activeCommunicationDeviceType)
        assertTrue(bridge.scoReceiverRegistered)
        assertTrue(bridge.noisyRegistered)
        assertTrue(bridge.deviceCallbackRegistered)

        // Legacy callbacks (SCO state, device change, noisy) are suppressed while muted.
        val speakerphoneCallsBefore = bridge.setSpeakerphoneOnCallCount
        bridge.dispatchScoState(LegacyAudioApi26To30.SCO_AUDIO_STATE_CONNECTED)
        bridge.dispatchDevicesChanged()
        bridge.dispatchNoisy()
        assertEquals(1, bridge.scoStartedCount)
        assertEquals(1, bridge.scoStoppedCount)
        assertFalse(bridge.currentBluetoothScoOn)
        assertEquals(speakerphoneCallsBefore, bridge.setSpeakerphoneOnCallCount)
        assertNull(controller.activeCommunicationDeviceType)

        // AUDIOFOCUS_GAIN restores MODE_IN_COMMUNICATION and restarts SCO.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(controller.isFocusMuted)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, bridge.currentMode)
        assertEquals(2, bridge.scoStartedCount)
        assertTrue(bridge.currentBluetoothScoOn)
        assertFalse(bridge.currentSpeakerphoneOn)
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, controller.activeCommunicationDeviceType)

        // Permanent loss after transient loss still unregisters all receivers and abandons focus without double-stopping SCO.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(2, bridge.scoStoppedCount)
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(controller.isAcquired)
        assertFalse(bridge.scoReceiverRegistered)
        assertFalse(bridge.noisyRegistered)
        assertFalse(bridge.deviceCallbackRegistered)
        assertEquals(1, bridge.focusAbandonCount)
        assertEquals(2, bridge.scoStoppedCount)
    }

    @Test
    fun transientCanDuckKeepsVoiceActiveUnmutedAndRoutingIntact() {
        val bridge = FakeAudioBridge(initialMode = AudioManager.MODE_NORMAL).apply {
            availableCommDevices = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        }
        var suspendedCount = 0
        var restoredCount = 0
        var modeChangeCount = 0
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = { suspendedCount++ },
            onFocusRestored = { restoredCount++ },
            onAudioModeChanged = { modeChangeCount++ },
        )

        assertTrue(controller.acquire())
        assertEquals(1, modeChangeCount)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, bridge.currentMode)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, bridge.selectedCommDeviceType)

        // AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK tracks ducking without muting, suspending, or changing mode/routing.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertTrue(controller.isAcquired)
        assertTrue(controller.isFocusDucked)
        assertFalse(controller.isFocusMuted)
        assertEquals(0, suspendedCount)
        assertEquals(1, modeChangeCount)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, bridge.currentMode)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, bridge.selectedCommDeviceType)
        assertEquals(0, bridge.clearCommDeviceCount)

        // Subsequent AUDIOFOCUS_GAIN clears isFocusDucked without redundant mode/routing restoration or restore callbacks.
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(controller.isFocusDucked)
        assertFalse(controller.isFocusMuted)
        assertEquals(0, restoredCount)
        assertEquals(1, modeChangeCount)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, bridge.currentMode)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, bridge.selectedCommDeviceType)

        controller.release()
    }

    @Test
    fun api31SelectRouteSwitchesDevicesAndPreservesChoiceAcrossTransientFocusLoss() {
        val bridge = FakeAudioBridge(initialMode = AudioManager.MODE_NORMAL).apply {
            availableCommDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
            )
        }
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = {},
            onFocusRestored = {},
        )

        assertTrue(controller.acquire())
        // Auto-selects Bluetooth SCO first on acquire
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, bridge.selectedCommDeviceType)
        assertEquals(VoiceAudioRouteKind.BLUETOOTH, controller.routingState.value.activeRoute?.kind)
        assertTrue(controller.routingState.value.isHeadsetActive)

        // User explicitly selects Speaker
        assertTrue(controller.selectRoute(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, bridge.selectedCommDeviceType)
        assertTrue(controller.routingState.value.isSpeakerActive)
        assertFalse(controller.routingState.value.isHeadsetActive)

        // Transient focus loss + gain must preserve user's Speaker choice instead of reverting to Bluetooth
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, bridge.selectedCommDeviceType)
        assertTrue(controller.routingState.value.isSpeakerActive)

        // User switches to Wired Headset
        assertTrue(controller.selectRoute(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertEquals(AudioDeviceInfo.TYPE_WIRED_HEADSET, bridge.selectedCommDeviceType)
        assertEquals(VoiceAudioRouteKind.WIRED_HEADSET, controller.routingState.value.activeRoute?.kind)

        // toggleSpeakerphone switches from Wired Headset to Speaker, then back to Earpiece
        controller.toggleSpeakerphone()
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, bridge.selectedCommDeviceType)
        assertTrue(controller.routingState.value.isSpeakerActive)

        controller.toggleSpeakerphone()
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, bridge.selectedCommDeviceType)
        assertFalse(controller.routingState.value.isSpeakerActive)

        controller.release()
    }

    @Test
    fun api26To30SelectRouteControlsSpeakerphoneAndScoAndPreservesAcrossTransientFocusLoss() {
        val bridge = FakeAudioBridge(initialMode = AudioManager.MODE_NORMAL).apply {
            availableOutputDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            )
            scoAvailableOffCall = true
        }
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.Q,
            onFocusSuspended = {},
            onFocusRestored = {},
        )

        assertTrue(controller.acquire())
        assertEquals(1, bridge.scoStartedCount)

        // User selects Speaker -> stops SCO and enables speakerphone
        assertTrue(controller.selectRoute(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertTrue(bridge.currentSpeakerphoneOn)
        assertFalse(bridge.currentBluetoothScoOn)
        assertTrue(controller.routingState.value.isSpeakerActive)

        // Transient focus loss + gain preserves Speaker choice
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(bridge.currentSpeakerphoneOn)
        assertTrue(controller.routingState.value.isSpeakerActive)

        // User selects Earpiece -> disables speakerphone
        assertTrue(controller.selectRoute(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        assertFalse(bridge.currentSpeakerphoneOn)
        assertEquals(VoiceAudioRouteKind.EARPIECE, controller.routingState.value.activeRoute?.kind)

        // User selects Bluetooth SCO -> starts SCO again
        val scoStartsBefore = bridge.scoStartedCount
        assertTrue(controller.selectRoute(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertEquals(scoStartsBefore + 1, bridge.scoStartedCount)
        assertEquals(VoiceAudioRouteKind.BLUETOOTH, controller.routingState.value.activeRoute?.kind)

        controller.release()
    }

    @Test
    fun api29To30AutomaticScoStartupSecurityExceptionFallsBackAndClearsPreferredRoute() {
        // API 29: default handheld earpiece fallback when startBluetoothSco throws SecurityException
        val api29Bridge = FakeAudioBridge(initialMode = AudioManager.MODE_NORMAL).apply {
            availableOutputDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            )
            scoAvailableOffCall = true
            startBluetoothScoError = SecurityException("Need android.permission.BLUETOOTH")
        }
        val api29Controller = VoiceAudioFocusController(
            bridge = api29Bridge,
            sdkInt = Build.VERSION_CODES.Q,
            onFocusSuspended = {},
            onFocusRestored = {},
            defaultHandheldSpeaker = false,
        )

        assertTrue(api29Controller.selectRoute(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertEquals(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            api29Controller.routingState.value.userPreferredDeviceType,
        )
        assertTrue(api29Controller.acquire())
        assertEquals(1, api29Bridge.scoStartedCount)
        assertFalse(api29Bridge.currentBluetoothScoOn)
        assertFalse(api29Bridge.currentSpeakerphoneOn)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, api29Controller.activeCommunicationDeviceType)
        assertEquals(VoiceAudioRouteKind.EARPIECE, api29Controller.routingState.value.activeRoute?.kind)
        assertNull(api29Controller.routingState.value.userPreferredDeviceType)

        api29Controller.release()
        assertEquals(0, api29Bridge.scoStoppedCount)

        // API 30: wired headset / speakerphone fallback when setBluetoothScoOn throws SecurityException
        val api30Bridge = FakeAudioBridge(initialMode = AudioManager.MODE_NORMAL).apply {
            availableOutputDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
            )
            scoAvailableOffCall = true
            setBluetoothScoOnError = SecurityException("Need android.permission.BLUETOOTH")
        }
        val api30Controller = VoiceAudioFocusController(
            bridge = api30Bridge,
            sdkInt = Build.VERSION_CODES.R,
            onFocusSuspended = {},
            onFocusRestored = {},
            defaultHandheldSpeaker = true,
        )

        assertTrue(api30Controller.acquire())
        assertEquals(1, api30Bridge.scoStartedCount)
        assertEquals(1, api30Bridge.scoStoppedCount)
        assertFalse(api30Bridge.currentBluetoothScoOn)
        assertFalse(api30Bridge.currentSpeakerphoneOn)
        assertEquals(AudioDeviceInfo.TYPE_WIRED_HEADSET, api30Controller.activeCommunicationDeviceType)
        assertEquals(VoiceAudioRouteKind.WIRED_HEADSET, api30Controller.routingState.value.activeRoute?.kind)
        assertNull(api30Controller.routingState.value.userPreferredDeviceType)

        // Removing wired headset falls back to defaultHandheldSpeaker = true (Speakerphone)
        api30Bridge.availableOutputDevices = listOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        )
        api30Bridge.dispatchDevicesChanged()
        assertTrue(api30Bridge.currentSpeakerphoneOn)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, api30Controller.activeCommunicationDeviceType)
        assertTrue(api30Controller.routingState.value.isSpeakerActive)

        api30Controller.release()
    }

    @Test
    fun api29To30ManualSelectBluetoothScoSecurityExceptionKeepsPriorRoutingState() {
        val bridge = FakeAudioBridge(initialMode = AudioManager.MODE_NORMAL).apply {
            availableOutputDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            )
            scoAvailableOffCall = true
        }
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.R,
            onFocusSuspended = {},
            onFocusRestored = {},
        )

        assertTrue(controller.acquire())
        assertTrue(controller.selectRoute(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertTrue(bridge.currentSpeakerphoneOn)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, controller.activeCommunicationDeviceType)

        // Manual SCO selection fails in startBluetoothSco() -> returns false and keeps speakerphone active
        bridge.startBluetoothScoError = SecurityException("Need android.permission.BLUETOOTH")
        val scoStopsBeforeStartFailure = bridge.scoStoppedCount
        assertFalse(controller.selectRoute(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertTrue(bridge.currentSpeakerphoneOn)
        assertFalse(bridge.currentBluetoothScoOn)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, controller.activeCommunicationDeviceType)
        assertTrue(controller.routingState.value.isSpeakerActive)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, controller.routingState.value.userPreferredDeviceType)
        assertEquals(scoStopsBeforeStartFailure, bridge.scoStoppedCount)

        // Manual SCO selection fails in setBluetoothScoOn(true) -> cleans up SCO and keeps speakerphone active
        bridge.startBluetoothScoError = null
        bridge.setBluetoothScoOnError = SecurityException("Need android.permission.BLUETOOTH")
        assertFalse(controller.selectRoute(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertTrue(bridge.currentSpeakerphoneOn)
        assertFalse(bridge.currentBluetoothScoOn)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, controller.activeCommunicationDeviceType)
        assertTrue(controller.routingState.value.isSpeakerActive)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, controller.routingState.value.userPreferredDeviceType)
        assertEquals(scoStopsBeforeStartFailure + 1, bridge.scoStoppedCount)

        // Releasing must not attempt to stop SCO again since scoRequested was reset to false
        controller.release()
        assertEquals(scoStopsBeforeStartFailure + 1, bridge.scoStoppedCount)
    }

    @Test
    fun noisyDisconnectFallsBackToConfiguredHandheldDefaultSpeakerOrEarpiece() {
        // Default handheld = Earpiece
        val earpieceBridge = FakeAudioBridge().apply {
            availableCommDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            )
        }
        val earpieceController = VoiceAudioFocusController(
            bridge = earpieceBridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = {},
            onFocusRestored = {},
            defaultHandheldSpeaker = false,
        )
        assertTrue(earpieceController.acquire())
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, earpieceBridge.selectedCommDeviceType)

        // Headset disconnects (noisy + device list updated)
        earpieceBridge.availableCommDevices = listOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
        )
        earpieceBridge.dispatchNoisy()
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, earpieceBridge.selectedCommDeviceType)
        assertEquals(VoiceAudioRouteKind.EARPIECE, earpieceController.routingState.value.activeRoute?.kind)
        earpieceController.release()

        // Default handheld = Speaker
        val speakerBridge = FakeAudioBridge().apply {
            availableCommDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_USB_HEADSET,
            )
        }
        val speakerController = VoiceAudioFocusController(
            bridge = speakerBridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = {},
            onFocusRestored = {},
            defaultHandheldSpeaker = true,
        )
        assertTrue(speakerController.acquire())
        assertEquals(AudioDeviceInfo.TYPE_USB_HEADSET, speakerBridge.selectedCommDeviceType)

        speakerBridge.availableCommDevices = listOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
        )
        speakerBridge.dispatchNoisy()
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, speakerBridge.selectedCommDeviceType)
        assertTrue(speakerController.routingState.value.isSpeakerActive)
        speakerController.release()
    }

    @Test
    fun releaseClearsUserPreferredRouteSoNextCallRoutesToBluetooth() {
        // API 31+
        val api31Bridge = FakeAudioBridge().apply {
            availableCommDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            )
        }
        val api31Controller = VoiceAudioFocusController(
            bridge = api31Bridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = {},
            onFocusRestored = {},
        )

        assertTrue(api31Controller.acquire())
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, api31Bridge.selectedCommDeviceType)

        // User toggles speakerphone during call 1.
        assertTrue(api31Controller.toggleSpeakerphone())
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, api31Bridge.selectedCommDeviceType)
        assertEquals(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            api31Controller.routingState.value.userPreferredDeviceType,
        )

        // Ending call 1 clears userPreferredDeviceType.
        api31Controller.release()
        assertNull(api31Controller.routingState.value.userPreferredDeviceType)

        // Starting call 2 with Bluetooth connected routes to Bluetooth instead of stale speaker.
        assertTrue(api31Controller.acquire())
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, api31Bridge.selectedCommDeviceType)
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, api31Controller.activeCommunicationDeviceType)
        assertNull(api31Controller.routingState.value.userPreferredDeviceType)

        // Releasing while transiently suspended also clears userPreferredDeviceType in routingState.
        assertTrue(api31Controller.selectRoute(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        api31Bridge.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        api31Controller.release()
        assertNull(api31Controller.routingState.value.userPreferredDeviceType)

        // Legacy API 26-30
        val api29Bridge = FakeAudioBridge().apply {
            availableOutputDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            )
            scoAvailableOffCall = true
        }
        val api29Controller = VoiceAudioFocusController(
            bridge = api29Bridge,
            sdkInt = Build.VERSION_CODES.Q,
            onFocusSuspended = {},
            onFocusRestored = {},
        )

        assertTrue(api29Controller.acquire())
        assertTrue(api29Controller.toggleSpeakerphone())
        assertTrue(api29Bridge.currentSpeakerphoneOn)
        assertEquals(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            api29Controller.routingState.value.userPreferredDeviceType,
        )

        api29Controller.release()
        assertNull(api29Controller.routingState.value.userPreferredDeviceType)

        assertTrue(api29Controller.acquire())
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, api29Controller.activeCommunicationDeviceType)
        assertTrue(api29Bridge.currentBluetoothScoOn)
        assertFalse(api29Bridge.currentSpeakerphoneOn)
        api29Controller.release()
    }

    @Test
    fun midCallHeadsetPluginClearsHandheldOverrideWhilePreservingPreCallAndExistingHeadsetOverrides() {
        // API 31+: pre-call speaker selection is honored on acquire even if Bluetooth is already connected.
        val preCallBridge = FakeAudioBridge().apply {
            availableCommDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            )
        }
        val preCallController = VoiceAudioFocusController(
            bridge = preCallBridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = {},
            onFocusRestored = {},
        )
        assertTrue(preCallController.selectRoute(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertTrue(preCallController.acquire())
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, preCallBridge.selectedCommDeviceType)
        assertEquals(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            preCallController.routingState.value.userPreferredDeviceType,
        )

        // Device callback with the same already-observed headset keeps speaker active.
        preCallBridge.dispatchDevicesChanged()
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, preCallBridge.selectedCommDeviceType)
        preCallController.release()

        // API 31+: active call starts handheld, user toggles speaker, then plugs in wired headset mid-call.
        val midCallBridge = FakeAudioBridge().apply {
            availableCommDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            )
        }
        val midCallController = VoiceAudioFocusController(
            bridge = midCallBridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = {},
            onFocusRestored = {},
        )
        assertTrue(midCallController.acquire())
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, midCallBridge.selectedCommDeviceType)
        assertTrue(midCallController.toggleSpeakerphone())
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, midCallBridge.selectedCommDeviceType)
        assertEquals(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            midCallController.routingState.value.userPreferredDeviceType,
        )

        // Plugging in a new headset clears the stale handheld override and routes to the headset.
        midCallBridge.availableCommDevices = listOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
        )
        midCallBridge.dispatchDevicesChanged()
        assertEquals(AudioDeviceInfo.TYPE_WIRED_HEADSET, midCallBridge.selectedCommDeviceType)
        assertEquals(AudioDeviceInfo.TYPE_WIRED_HEADSET, midCallController.activeCommunicationDeviceType)
        assertNull(midCallController.routingState.value.userPreferredDeviceType)

        // Explicit mid-call speaker toggle while wired headset remains connected stays on speaker.
        assertTrue(midCallController.toggleSpeakerphone())
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, midCallBridge.selectedCommDeviceType)
        midCallBridge.dispatchDevicesChanged()
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, midCallBridge.selectedCommDeviceType)
        midCallController.release()

        // Legacy API 26-30: mid-call Bluetooth headset connect clears handheld speaker override.
        val legacyBridge = FakeAudioBridge().apply {
            availableOutputDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            )
            scoAvailableOffCall = true
        }
        val legacyController = VoiceAudioFocusController(
            bridge = legacyBridge,
            sdkInt = Build.VERSION_CODES.Q,
            onFocusSuspended = {},
            onFocusRestored = {},
        )
        assertTrue(legacyController.acquire())
        assertTrue(legacyController.toggleSpeakerphone())
        assertTrue(legacyBridge.currentSpeakerphoneOn)

        legacyBridge.availableOutputDevices = listOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        )
        legacyBridge.dispatchDevicesChanged()
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, legacyController.activeCommunicationDeviceType)
        assertTrue(legacyBridge.currentBluetoothScoOn)
        assertFalse(legacyBridge.currentSpeakerphoneOn)
        assertNull(legacyController.routingState.value.userPreferredDeviceType)
        legacyController.release()
    }

    @Test
    fun api31FallsBackThroughCandidatesWhenSetCommunicationDeviceFailsAndClearsIfAllFail() {
        val bridge = FakeAudioBridge().apply {
            availableCommDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            )
            failingCommDeviceTypes = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        }
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = {},
            onFocusRestored = {},
        )

        // Pre-select Bluetooth SCO which fails setCommunicationDeviceByType -> clears user preference
        // and falls back in priority order to wired headset.
        assertTrue(controller.selectRoute(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertTrue(controller.acquire())
        assertEquals(
            listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_WIRED_HEADSET),
            bridge.setCommDeviceAttempts,
        )
        assertEquals(AudioDeviceInfo.TYPE_WIRED_HEADSET, bridge.selectedCommDeviceType)
        assertEquals(AudioDeviceInfo.TYPE_WIRED_HEADSET, controller.activeCommunicationDeviceType)
        assertNull(controller.routingState.value.userPreferredDeviceType)

        // When every available candidate returns false, clearCommunicationDevice() is called and
        // activeCommunicationDeviceType is reset to null so no stale route remains.
        bridge.setCommDeviceAttempts.clear()
        bridge.failingCommDeviceTypes = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        )
        bridge.dispatchDevicesChanged()
        assertEquals(
            listOf(
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            ),
            bridge.setCommDeviceAttempts,
        )
        assertEquals(1, bridge.clearCommDeviceCount)
        assertNull(bridge.selectedCommDeviceType)
        assertNull(controller.activeCommunicationDeviceType)
        assertNull(controller.routingState.value.activeRoute)

        controller.release()
    }

    @Test
    fun api31EarpieceLessTabletFallsBackToBuiltInSpeaker() {
        val bridge = FakeAudioBridge().apply {
            availableCommDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
            )
        }
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.S,
            onFocusSuspended = {},
            onFocusRestored = {},
            defaultHandheldSpeaker = false,
        )

        assertTrue(controller.acquire())
        assertEquals(AudioDeviceInfo.TYPE_WIRED_HEADSET, bridge.selectedCommDeviceType)

        // Headset disconnects on an earpiece-less tablet (only speaker remains) -> selects speaker.
        bridge.availableCommDevices = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        bridge.dispatchDevicesChanged()
        assertEquals(0, bridge.clearCommDeviceCount)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, bridge.selectedCommDeviceType)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, controller.activeCommunicationDeviceType)
        assertTrue(controller.routingState.value.isSpeakerActive)

        // Direct priority helper also selects speaker when earpiece is absent.
        assertEquals(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            VoiceAudioFocusController.selectPreferredDeviceType(
                availableTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
                defaultHandheldSpeaker = false,
            ),
        )

        controller.release()
    }

    @Test
    fun telecomHoldForwardsToBridgeAndReacquireInvokesResumeDelegate() {
        val bridge = FakeAudioBridge()
        var suspendedCount = 0
        var restoredCount = 0
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = { suspendedCount++ },
            onFocusRestored = { restoredCount++ },
        )

        controller.setTelecomManaged(true)
        assertTrue(controller.acquire())
        assertEquals(listOf(true), bridge.telecomVoiceActiveHistory)

        // Telecom puts call on hold -> forwards hold to bridge and suspends voice.
        controller.onTelecomHoldChanged(true)
        assertTrue(controller.isFocusMuted)
        assertEquals(1, suspendedCount)
        assertEquals(listOf(true), bridge.telecomVoiceHeldHistory)

        // Rejected resume delegate keeps call held and reacquire() returns false.
        var resumeRequests = 0
        controller.setTelecomResumeRequester {
            resumeRequests++
            false
        }
        assertFalse(controller.reacquire())
        assertEquals(1, resumeRequests)
        assertTrue(controller.isFocusMuted)
        assertEquals(0, restoredCount)

        // Resume delegate that triggers Telecom activation clears hold and reacquire() returns true.
        controller.setTelecomResumeRequester {
            resumeRequests++
            controller.onTelecomHoldChanged(false)
            true
        }
        assertTrue(controller.reacquire())
        assertEquals(2, resumeRequests)
        assertFalse(controller.isFocusMuted)
        assertEquals(1, restoredCount)
        assertEquals(listOf(true, false), bridge.telecomVoiceHeldHistory)

        controller.release()
    }

    @Test
    fun telecomOwnershipLossWhileHeldFallsBackToRawFocusWhenGranted() {
        val bridge = FakeAudioBridge().apply {
            availableCommDevices = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        }
        var suspendedCount = 0
        var restoredCount = 0
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = { suspendedCount++ },
            onFocusRestored = { restoredCount++ },
        )

        controller.setTelecomManaged(true)
        assertTrue(controller.acquire())
        controller.onTelecomHoldChanged(true)
        assertTrue(controller.isFocusMuted)
        assertEquals(1, suspendedCount)
        assertEquals(0, bridge.focusRequestCount)

        // Telecom drops ownership while held -> falls back to raw AudioManager focus and restores voice.
        controller.setTelecomManaged(false)
        assertFalse(controller.isTelecomManaged)
        assertTrue(controller.isAcquired)
        assertFalse(controller.isFocusMuted)
        assertEquals(1, bridge.focusRequestCount)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, bridge.currentMode)
        assertEquals(1, restoredCount)
        assertEquals(listOf(true, false), bridge.telecomVoiceActiveHistory)

        controller.release()
    }

    @Test
    fun telecomOwnershipLossWhileHeldKeepsMutedWhenRawFocusDeniedUntilLaterReacquire() {
        val bridge = FakeAudioBridge().apply {
            availableCommDevices = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
            nextFocusResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        }
        var suspendedCount = 0
        var restoredCount = 0
        val controller = VoiceAudioFocusController(
            bridge = bridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = { suspendedCount++ },
            onFocusRestored = { restoredCount++ },
        )

        controller.setTelecomManaged(true)
        assertTrue(controller.acquire())
        controller.onTelecomHoldChanged(true)
        assertTrue(controller.isFocusMuted)
        assertEquals(1, suspendedCount)

        // Telecom drops ownership while cellular call still holds OS focus -> raw focus denied,
        // acquired becomes false, and voice stays muted without calling onFocusRestored.
        controller.setTelecomManaged(false)
        assertFalse(controller.isTelecomManaged)
        assertFalse(controller.isAcquired)
        assertTrue(controller.isFocusMuted)
        assertEquals(1, bridge.focusRequestCount)
        assertEquals(0, restoredCount)

        // Later when cellular call ends, reacquire() acquires raw focus cleanly.
        bridge.nextFocusResult = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        assertTrue(controller.reacquire())
        assertTrue(controller.isAcquired)
        assertFalse(controller.isFocusMuted)
        assertEquals(2, bridge.focusRequestCount)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, bridge.currentMode)

        controller.release()
    }

    @Test
    fun telecomManagedGuardsRefreshAvailableRoutesDefaultSpeakerAndRawRoutingHelpers() {
        val hearingAidRoute = VoiceAudioRoute(
            deviceType = AudioDeviceInfo.TYPE_HEARING_AID,
            kind = VoiceAudioRouteKind.HEARING_AID,
            productName = "Oticon More",
        )
        val speakerRoute = VoiceAudioRoute(
            deviceType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            kind = VoiceAudioRouteKind.SPEAKER,
        )

        // API 31+ path: raw communication routing and route discovery must not overwrite Telecom state.
        val api34Bridge = FakeAudioBridge().apply {
            availableCommDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            )
        }
        val api34Controller = VoiceAudioFocusController(
            bridge = api34Bridge,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            onFocusSuspended = {},
            onFocusRestored = {},
        )
        api34Controller.setTelecomManaged(true)
        assertTrue(api34Controller.acquire())
        api34Controller.updateTelecomRoutingState(
            availableRoutes = listOf(hearingAidRoute, speakerRoute),
            activeRoute = hearingAidRoute,
        )

        api34Controller.refreshAvailableRoutes()
        assertEquals(listOf(hearingAidRoute, speakerRoute), api34Controller.routingState.value.availableRoutes)
        assertEquals(hearingAidRoute, api34Controller.routingState.value.activeRoute)
        assertTrue(api34Bridge.setCommDeviceAttempts.isEmpty())

        api34Controller.setDefaultHandheldSpeaker(true)
        assertTrue(api34Controller.routingState.value.defaultHandheldSpeaker)
        assertEquals(listOf(hearingAidRoute, speakerRoute), api34Controller.routingState.value.availableRoutes)
        assertEquals(hearingAidRoute, api34Controller.routingState.value.activeRoute)
        assertTrue(api34Bridge.setCommDeviceAttempts.isEmpty())

        api34Controller.refreshCommunicationRouting()
        assertTrue(api34Bridge.setCommDeviceAttempts.isEmpty())
        assertEquals(0, api34Bridge.clearCommDeviceCount)
        assertEquals(hearingAidRoute, api34Controller.routingState.value.activeRoute)
        api34Controller.release()

        // Legacy API 26-30 path: raw legacy routing and route discovery must not touch speakerphone/SCO.
        val api29Bridge = FakeAudioBridge().apply {
            availableOutputDevices = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            )
            scoAvailableOffCall = true
        }
        val api29Controller = VoiceAudioFocusController(
            bridge = api29Bridge,
            sdkInt = Build.VERSION_CODES.Q,
            onFocusSuspended = {},
            onFocusRestored = {},
        )
        api29Controller.setTelecomManaged(true)
        assertTrue(api29Controller.acquire())
        api29Controller.updateTelecomRoutingState(
            availableRoutes = listOf(speakerRoute),
            activeRoute = speakerRoute,
        )

        api29Controller.refreshAvailableRoutes()
        api29Controller.setDefaultHandheldSpeaker(true)
        api29Controller.refreshLegacyRouting()

        assertTrue(api29Controller.routingState.value.defaultHandheldSpeaker)
        assertEquals(listOf(speakerRoute), api29Controller.routingState.value.availableRoutes)
        assertEquals(speakerRoute, api29Controller.routingState.value.activeRoute)
        assertEquals(0, api29Bridge.setSpeakerphoneOnCallCount)
        assertEquals(0, api29Bridge.scoStartedCount)
        assertFalse(api29Bridge.currentBluetoothScoOn)
        api29Controller.release()
    }
}
