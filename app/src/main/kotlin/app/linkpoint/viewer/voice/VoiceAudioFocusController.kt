package app.linkpoint.viewer.voice

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/** High-level category for a selectable Android voice communication audio route. */
enum class VoiceAudioRouteKind {
    SPEAKER,
    EARPIECE,
    BLUETOOTH,
    HEARING_AID,
    WIRED_HEADSET,
    USB_HEADSET,
}

/** Represents a single selectable audio output endpoint for active WebRTC voice calls. */
data class VoiceAudioRoute(
    val deviceType: Int,
    val kind: VoiceAudioRouteKind,
    val productName: String? = null,
) {
    /** True when audio is routed to an external headset/earbuds/hearing aid where head-tracked spatial voice is safe. */
    val isHeadset: Boolean
        get() = kind == VoiceAudioRouteKind.BLUETOOTH ||
            kind == VoiceAudioRouteKind.HEARING_AID ||
            kind == VoiceAudioRouteKind.WIRED_HEADSET ||
            kind == VoiceAudioRouteKind.USB_HEADSET
}

/** Live snapshot of available and active voice communication audio routes. */
data class VoiceAudioRoutingState(
    val availableRoutes: List<VoiceAudioRoute> = emptyList(),
    val activeRoute: VoiceAudioRoute? = null,
    val userPreferredDeviceType: Int? = null,
    val defaultHandheldSpeaker: Boolean = false,
) {
    val isSpeakerActive: Boolean
        get() = activeRoute?.deviceType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER

    val isHeadsetActive: Boolean
        get() = activeRoute?.isHeadset == true
}

/**
 * Manages Android voice-communication audio focus, headset/Bluetooth/speakerphone routing,
 * and `ACTION_AUDIO_BECOMING_NOISY` handling for active WebRTC voice peer connections.
 *
 * - Requests `AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE` with `USAGE_VOICE_COMMUNICATION`
 *   and `CONTENT_TYPE_SPEECH` on [acquire], and abandons focus cleanly on [release].
 * - On API 31+, routes communication audio using `AudioManager.setCommunicationDevice`
 *   and observes changes with `OnCommunicationDeviceChangedListener` + `AudioDeviceCallback`.
 * - On API 26–30, manages speakerphone and Bluetooth SCO with `setSpeakerphoneOn`,
 *   `startBluetoothSco`, `setBluetoothScoOn`, and `ACTION_SCO_AUDIO_STATE_UPDATED`.
 * - Registers dynamic receivers with `ContextCompat.RECEIVER_NOT_EXPORTED` and unregisters
 *   all listeners/receivers idempotently on [release].
 */
class VoiceAudioFocusController internal constructor(
    private val bridge: AudioBridge,
    private val sdkInt: Int,
    private val onFocusSuspended: () -> Unit,
    private val onFocusRestored: () -> Unit,
    private val onFocusLostPermanently: () -> Unit = onFocusSuspended,
    private val onAudioModeChanged: () -> Unit = {},
    defaultHandheldSpeaker: Boolean = false,
) {
    constructor(
        context: Context,
        onFocusSuspended: () -> Unit,
        onFocusRestored: () -> Unit,
        onFocusLostPermanently: () -> Unit = onFocusSuspended,
        coordinator: AppAudioFocusCoordinator? = null,
        onAudioModeChanged: () -> Unit = {},
        defaultHandheldSpeaker: Boolean = false,
    ) : this(
        bridge = AndroidAudioBridge(context.applicationContext, coordinator),
        sdkInt = Build.VERSION.SDK_INT,
        onFocusSuspended = onFocusSuspended,
        onFocusRestored = onFocusRestored,
        onFocusLostPermanently = onFocusLostPermanently,
        onAudioModeChanged = onAudioModeChanged,
        defaultHandheldSpeaker = defaultHandheldSpeaker,
    )

    private val acquired = AtomicBoolean(false)

    @Volatile
    private var previousAudioMode: Int = AudioManager.MODE_NORMAL

    @Volatile
    private var previousSpeakerphoneOn: Boolean = false

    @Volatile
    private var scoRequested: Boolean = false

    @Volatile
    private var routingSuspended: Boolean = false

    @Volatile
    private var defaultHandheldSpeaker: Boolean = defaultHandheldSpeaker

    @Volatile
    private var userPreferredDeviceType: Int? = null

    @Volatile
    private var observedHeadsetDeviceTypes: Set<Int>? = null

    @Volatile
    private var telecomManaged: Boolean = false

    @Volatile
    private var telecomRouteSelector: ((Int) -> Boolean)? = null

    @Volatile
    private var telecomResumeRequester: (() -> Boolean)? = null

    @Volatile
    private var rawFocusActive: Boolean = false

    @Volatile
    var isFocusMuted: Boolean = false
        private set

    val isTelecomManaged: Boolean
        get() = telecomManaged

    @Volatile
    var isFocusDucked: Boolean = false
        private set

    @Volatile
    var activeCommunicationDeviceType: Int? = null
        private set

    private val _routingState = MutableStateFlow(
        VoiceAudioRoutingState(defaultHandheldSpeaker = defaultHandheldSpeaker),
    )

    /** Live stream of available output routes and the currently active route. */
    val routingState: StateFlow<VoiceAudioRoutingState> = _routingState.asStateFlow()

    val isAcquired: Boolean
        get() = acquired.get()

    /**
     * Marks whether Android Telecom currently owns communication audio mode, focus, and endpoint
     * routing for the active voice call.
     *
     * When transitioning into Telecom ownership while raw AudioManager focus is held, raw focus
     * and listeners are released cleanly without disrupting the active lease.
     */
    fun setTelecomManaged(managed: Boolean) {
        if (telecomManaged == managed) return
        telecomManaged = managed
        if (managed) {
            if (rawFocusActive) {
                releaseRawAudioManagerResources(externalLoss = false)
            }
            if (acquired.get()) {
                val _ = runCatching { bridge.setTelecomVoiceActive(true) }
            }
        } else {
            val _ = runCatching { bridge.setTelecomVoiceActive(false) }
            if (acquired.get() && !rawFocusActive) {
                val wasFocusMuted = isFocusMuted
                val granted = acquireRawAudioManagerResources()
                if (granted && wasFocusMuted) {
                    onFocusRestored()
                }
            }
        }
    }

    /** Registers the Telecom endpoint-selection delegate used while [isTelecomManaged] is true. */
    fun setTelecomRouteSelector(selector: ((Int) -> Boolean)?) {
        telecomRouteSelector = selector
    }

    /** Registers the Telecom call-resume delegate used while [isTelecomManaged] is true. */
    fun setTelecomResumeRequester(requester: (() -> Boolean)?) {
        telecomResumeRequester = requester
    }

    /**
     * Projects Telecom `CallControlScope` endpoints into [routingState] while Telecom owns routing.
     */
    fun updateTelecomRoutingState(
        availableRoutes: List<VoiceAudioRoute>,
        activeRoute: VoiceAudioRoute?,
    ) {
        if (!telecomManaged) return
        activeCommunicationDeviceType = activeRoute?.deviceType
        _routingState.value = VoiceAudioRoutingState(
            availableRoutes = availableRoutes,
            activeRoute = activeRoute,
            userPreferredDeviceType = userPreferredDeviceType,
            defaultHandheldSpeaker = defaultHandheldSpeaker,
        )
    }

    /**
     * Applies Telecom call hold (`onSetInactive`) and resume (`onSetActive`) transitions without
     * abandoning voice audio focus permanently.
     */
    fun onTelecomHoldChanged(held: Boolean) {
        isFocusDucked = false
        if (held) {
            isFocusMuted = true
            val _ = runCatching { bridge.setTelecomVoiceHeld(true) }
            onFocusSuspended()
        } else {
            isFocusMuted = false
            val _ = runCatching { bridge.setTelecomVoiceHeld(false) }
            onFocusRestored()
        }
    }

    /**
     * Acquire voice communication audio focus, set audio mode, and configure headset/speaker routing.
     * When Android Telecom owns the active call, delegates OS focus/mode/routing to Telecom while
     * coordinating app-local audio lanes via [AppAudioFocusCoordinator].
     * Idempotent when already acquired. Returns `true` when focus is held.
     */
    fun acquire(): Boolean {
        if (!acquired.compareAndSet(false, true)) return !isFocusMuted
        if (telecomManaged) {
            isFocusMuted = false
            isFocusDucked = false
            routingSuspended = false
            val _ = runCatching { bridge.setTelecomVoiceActive(true) }
            return true
        }
        return acquireRawAudioManagerResources()
    }

    private fun acquireRawAudioManagerResources(): Boolean {
        previousAudioMode = bridge.getMode()
        if (sdkInt < Build.VERSION_CODES.S) {
            previousSpeakerphoneOn = bridge.isSpeakerphoneOn()
        }
        val result = runCatching {
            bridge.requestAudioFocus { focusChange -> onAudioFocusChange(focusChange) }
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            isFocusMuted = true
            isFocusDucked = false
            routingSuspended = false
            rawFocusActive = false
            acquired.set(false)
            return false
        }
        rawFocusActive = true
        isFocusMuted = false
        isFocusDucked = false
        routingSuspended = false
        setAudioMode(AudioManager.MODE_IN_COMMUNICATION)
        val _ = runCatching { bridge.registerAudioBecomingNoisyReceiver { onAudioBecomingNoisy() } }

        if (sdkInt >= Build.VERSION_CODES.S) {
            val _ = runCatching {
                bridge.registerCommunicationDeviceListener { type ->
                    if (acquired.get() && rawFocusActive && !isFocusMuted) {
                        activeCommunicationDeviceType = type
                        publishRoutingState(
                            devices = runCatching { bridge.getAvailableCommunicationDeviceDescriptors() }.getOrDefault(emptyList()),
                            activeType = type,
                        )
                    }
                }
            }
            val _ = runCatching { bridge.registerAudioDeviceCallback { refreshCommunicationRouting() } }
            refreshCommunicationRouting()
        } else {
            val _ = runCatching {
                bridge.registerScoStateReceiver { state, isInitialSticky ->
                    onScoAudioStateUpdated(state, isInitialSticky)
                }
            }
            val _ = runCatching { bridge.registerAudioDeviceCallback { refreshLegacyRouting() } }
            refreshLegacyRouting()
        }
        return true
    }

    /**
     * Re-acquire voice communication focus after `AUDIOFOCUS_LOSS` (when released) or while
     * suspended by a transient loss. Restores `MODE_IN_COMMUNICATION` and routing when focus is granted.
     */
    fun reacquire(): Boolean {
        if (telecomManaged) {
            if (!acquired.get()) {
                return acquire()
            }
            if (isFocusMuted) {
                val _ = runCatching { telecomResumeRequester?.invoke() }
            }
            return !isFocusMuted
        }
        if (!acquired.get()) {
            return acquire()
        }
        if (!isFocusMuted && !routingSuspended) return true
        val result = runCatching {
            bridge.requestAudioFocus { focusChange -> onAudioFocusChange(focusChange) }
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            return false
        }
        rawFocusActive = true
        isFocusMuted = false
        isFocusDucked = false
        routingSuspended = false
        setAudioMode(AudioManager.MODE_IN_COMMUNICATION)
        if (sdkInt >= Build.VERSION_CODES.S) {
            refreshCommunicationRouting()
        } else {
            refreshLegacyRouting()
        }
        return true
    }

    /** Refreshes the list of available routes in [routingState] without altering active audio focus. */
    fun refreshAvailableRoutes() {
        if (telecomManaged) return
        val devices = if (sdkInt >= Build.VERSION_CODES.S) {
            runCatching { bridge.getAvailableCommunicationDeviceDescriptors() }.getOrDefault(emptyList())
        } else {
            runCatching { bridge.getAvailableOutputDeviceDescriptors() }.getOrDefault(emptyList())
        }
        publishRoutingState(devices = devices, activeType = activeCommunicationDeviceType)
    }

    /** Updates the default handheld route preference (`true` = Speaker, `false` = Earpiece). */
    fun setDefaultHandheldSpeaker(speakerDefault: Boolean) {
        defaultHandheldSpeaker = speakerDefault
        val current = _routingState.value
        _routingState.value = current.copy(defaultHandheldSpeaker = speakerDefault)
        if (telecomManaged) return
        if (acquired.get() && userPreferredDeviceType == null) {
            val active = activeCommunicationDeviceType
            if (active == null ||
                active == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ||
                active == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            ) {
                if (sdkInt >= Build.VERSION_CODES.S) {
                    refreshCommunicationRouting()
                } else {
                    refreshLegacyRouting()
                }
            }
        }
    }

    /**
     * Explicitly routes voice output to [deviceType] (Speaker, Earpiece, Bluetooth, USB, or Wired).
     * Returns `true` when the route was accepted/applied.
     */
    @SuppressLint("InlinedApi")
    fun selectRoute(deviceType: Int): Boolean {
        if (routeKindForDeviceType(deviceType) == null) return false
        if (telecomManaged) {
            val applied = runCatching { telecomRouteSelector?.invoke(deviceType) ?: false }.getOrDefault(false)
            if (applied) {
                userPreferredDeviceType = deviceType
            }
            return applied
        }
        if (!acquired.get()) {
            val devices = if (sdkInt >= Build.VERSION_CODES.S) {
                runCatching { bridge.getAvailableCommunicationDeviceDescriptors() }.getOrDefault(emptyList())
            } else {
                runCatching { bridge.getAvailableOutputDeviceDescriptors() }.getOrDefault(emptyList())
            }
            val isHandheld = deviceType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ||
                deviceType == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            if (!isHandheld && devices.none { it.type == deviceType }) return false
            userPreferredDeviceType = deviceType
            publishRoutingState(devices = devices, activeType = activeCommunicationDeviceType)
            return true
        }
        return if (sdkInt >= Build.VERSION_CODES.S) {
            selectRouteApi31(deviceType)
        } else {
            selectRouteLegacy(deviceType)
        }
    }

    /**
     * Toggles between built-in Speakerphone and Earpiece (or available non-speaker fallback).
     * Returns `true` when the route change was applied.
     */
    fun toggleSpeakerphone(): Boolean {
        val isSpeaker = activeCommunicationDeviceType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ||
            _routingState.value.isSpeakerActive
        return if (isSpeaker) {
            if (selectRoute(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)) {
                true
            } else {
                val fallback = _routingState.value.availableRoutes
                    .firstOrNull { it.deviceType != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?.deviceType
                fallback != null && selectRoute(fallback)
            }
        } else {
            selectRoute(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        }
    }

    private fun selectRouteApi31(deviceType: Int): Boolean {
        val devices = runCatching { bridge.getAvailableCommunicationDeviceDescriptors() }.getOrDefault(emptyList())
        if (devices.none { it.type == deviceType }) return false
        val applied = runCatching { bridge.setCommunicationDeviceByType(deviceType) }.getOrDefault(false)
        if (!applied) return false
        userPreferredDeviceType = deviceType
        activeCommunicationDeviceType = deviceType
        observedHeadsetDeviceTypes = devices.asSequence()
            .map { it.type }
            .filter { isHeadsetDeviceType(it) }
            .toSet()
        publishRoutingState(devices = devices, activeType = deviceType)
        return true
    }

    private fun selectRouteLegacy(deviceType: Int): Boolean {
        val devices = runCatching { bridge.getAvailableOutputDeviceDescriptors() }.getOrDefault(emptyList())
        val outputs = devices.map { it.type }
        when (deviceType) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> {
                stopBluetoothScoIfActive()
                val _ = runCatching { bridge.setSpeakerphoneOn(true) }
            }

            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> {
                stopBluetoothScoIfActive()
                val _ = runCatching { bridge.setSpeakerphoneOn(false) }
            }

            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> {
                if (AudioDeviceInfo.TYPE_BLUETOOTH_SCO !in outputs || !bridge.isBluetoothScoAvailableOffCall()) {
                    return false
                }
                val wasSpeakerActive = activeCommunicationDeviceType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                val _ = runCatching { bridge.setSpeakerphoneOn(false) }
                if (!tryStartBluetoothSco()) {
                    if (wasSpeakerActive) {
                        val _ = runCatching { bridge.setSpeakerphoneOn(true) }
                    }
                    return false
                }
            }

            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            -> {
                if (deviceType !in outputs) return false
                stopBluetoothScoIfActive()
                val _ = runCatching { bridge.setSpeakerphoneOn(false) }
            }

            else -> return false
        }
        userPreferredDeviceType = deviceType
        activeCommunicationDeviceType = deviceType
        val hasBtSco = AudioDeviceInfo.TYPE_BLUETOOTH_SCO in outputs && bridge.isBluetoothScoAvailableOffCall()
        observedHeadsetDeviceTypes = legacyHeadsetDeviceTypes(outputs, hasBtSco)
        publishRoutingState(devices = devices, activeType = deviceType)
        return true
    }

    private fun tryStartBluetoothSco(): Boolean {
        if (!scoRequested) {
            if (runCatching { bridge.startBluetoothSco() }.isFailure) {
                scoRequested = false
                return false
            }
            scoRequested = true
        }
        if (runCatching { bridge.setBluetoothScoOn(true) }.isFailure) {
            scoRequested = false
            val _ = runCatching { bridge.setBluetoothScoOn(false) }
            val _ = runCatching { bridge.stopBluetoothSco() }
            return false
        }
        return true
    }

    private fun stopBluetoothScoIfActive() {
        if (scoRequested) {
            scoRequested = false
            val _ = runCatching { bridge.setBluetoothScoOn(false) }
            val _ = runCatching { bridge.stopBluetoothSco() }
        } else {
            val _ = runCatching { bridge.setBluetoothScoOn(false) }
        }
    }

    /** Abandon audio focus, unregister all receivers/listeners, and restore prior audio mode and routing. Idempotent. */
    fun release() {
        releaseInternal(externalLoss = false)
    }

    private fun suspendRoutingAndMode() {
        if (routingSuspended) return
        routingSuspended = true
        activeCommunicationDeviceType = null
        if (sdkInt >= Build.VERSION_CODES.S) {
            val _ = runCatching { bridge.clearCommunicationDevice() }
        } else {
            if (scoRequested) {
                scoRequested = false
                val _ = runCatching { bridge.setBluetoothScoOn(false) }
                val _ = runCatching { bridge.stopBluetoothSco() }
            }
            val _ = runCatching { bridge.setSpeakerphoneOn(previousSpeakerphoneOn) }
        }
        setAudioMode(previousAudioMode)
        publishRoutingState(devices = emptyList(), activeType = null)
    }

    private fun releaseRawAudioManagerResources(externalLoss: Boolean) {
        rawFocusActive = false
        val _ = runCatching { bridge.unregisterAudioBecomingNoisyReceiver() }
        val _ = runCatching { bridge.unregisterAudioDeviceCallback() }
        if (sdkInt >= Build.VERSION_CODES.S) {
            val _ = runCatching { bridge.unregisterCommunicationDeviceListener() }
        } else {
            val _ = runCatching { bridge.unregisterScoStateReceiver() }
        }
        val wasSuspended = routingSuspended
        suspendRoutingAndMode()
        if (wasSuspended) {
            publishRoutingState(devices = emptyList(), activeType = null)
        }
        routingSuspended = false
        val _ = runCatching { bridge.abandonAudioFocus(externalLoss = externalLoss) }
    }

    private fun releaseInternal(externalLoss: Boolean) {
        if (!acquired.compareAndSet(true, false)) return
        isFocusDucked = false
        userPreferredDeviceType = null
        observedHeadsetDeviceTypes = null
        if (rawFocusActive) {
            releaseRawAudioManagerResources(externalLoss = externalLoss)
        } else {
            routingSuspended = false
            activeCommunicationDeviceType = null
            publishRoutingState(devices = emptyList(), activeType = null)
        }
        if (telecomManaged) {
            val _ = runCatching { bridge.setTelecomVoiceActive(false) }
        }
    }

    private fun setAudioMode(mode: Int) {
        val _ = runCatching { bridge.setMode(mode) }
        val _ = runCatching { onAudioModeChanged() }
    }

    internal fun onAudioFocusChange(focusChange: Int) {
        if (!acquired.get()) return
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                isFocusDucked = false
                isFocusMuted = true
                onFocusSuspended()
                suspendRoutingAndMode()
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                isFocusDucked = true
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                val shouldRestore = isFocusMuted || routingSuspended
                isFocusDucked = false
                if (shouldRestore) {
                    isFocusMuted = false
                    routingSuspended = false
                    setAudioMode(AudioManager.MODE_IN_COMMUNICATION)
                    if (sdkInt >= Build.VERSION_CODES.S) {
                        refreshCommunicationRouting()
                    } else {
                        refreshLegacyRouting()
                    }
                    onFocusRestored()
                }
            }

            AudioManager.AUDIOFOCUS_LOSS -> {
                isFocusDucked = false
                isFocusMuted = true
                onFocusSuspended()
                releaseInternal(externalLoss = true)
                if (onFocusLostPermanently !== onFocusSuspended) {
                    onFocusLostPermanently()
                }
            }
        }
    }

    internal fun onAudioBecomingNoisy() {
        if (!acquired.get() || isFocusMuted) return
        if (isHeadsetDeviceType(userPreferredDeviceType)) {
            userPreferredDeviceType = null
        }
        if (sdkInt >= Build.VERSION_CODES.S) {
            refreshCommunicationRouting()
        } else {
            if (scoRequested) {
                scoRequested = false
                val _ = runCatching { bridge.setBluetoothScoOn(false) }
                val _ = runCatching { bridge.stopBluetoothSco() }
            }
            val devices = runCatching { bridge.getAvailableOutputDeviceDescriptors() }.getOrDefault(emptyList())
            val outputs = devices.map { it.type }
            val hasBtSco = AudioDeviceInfo.TYPE_BLUETOOTH_SCO in outputs && bridge.isBluetoothScoAvailableOffCall()
            observedHeadsetDeviceTypes = legacyHeadsetDeviceTypes(outputs, hasBtSco)
            val fallback = if (userPreferredDeviceType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            } else if (userPreferredDeviceType == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            } else {
                selectLegacyFallbackDeviceType(outputs, defaultHandheldSpeaker)
            }
            val _ = runCatching { bridge.setSpeakerphoneOn(fallback == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) }
            activeCommunicationDeviceType = fallback
            publishRoutingState(devices = devices, activeType = fallback)
        }
    }

    internal fun onScoAudioStateUpdated(
        state: Int,
        isInitialSticky: Boolean = false,
    ) {
        if (isInitialSticky || !acquired.get() || isFocusMuted || sdkInt >= Build.VERSION_CODES.S) return
        val devices = runCatching { bridge.getAvailableOutputDeviceDescriptors() }.getOrDefault(emptyList())
        when (state) {
            LegacyAudioApi26To30.SCO_AUDIO_STATE_CONNECTED -> {
                val userPref = userPreferredDeviceType
                if (userPref == null || userPref == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                    val _ = runCatching { bridge.setSpeakerphoneOn(false) }
                    val _ = runCatching { bridge.setBluetoothScoOn(true) }
                    activeCommunicationDeviceType = AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    publishRoutingState(devices = devices, activeType = AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
                }
            }

            LegacyAudioApi26To30.SCO_AUDIO_STATE_DISCONNECTED -> {
                if (scoRequested) {
                    scoRequested = false
                    val _ = runCatching { bridge.setBluetoothScoOn(false) }
                    val _ = runCatching { bridge.stopBluetoothSco() }
                } else {
                    val _ = runCatching { bridge.setBluetoothScoOn(false) }
                }
                if (userPreferredDeviceType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                    userPreferredDeviceType = null
                }
                val outputs = devices.map { it.type }
                val fallback = if (userPreferredDeviceType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                } else if (userPreferredDeviceType == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                } else {
                    selectLegacyFallbackDeviceType(outputs, defaultHandheldSpeaker)
                }
                val _ = runCatching { bridge.setSpeakerphoneOn(fallback == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) }
                activeCommunicationDeviceType = fallback
                publishRoutingState(devices = devices, activeType = fallback)
            }
        }
    }

    private fun queryCommunicationDescriptors(): List<AudioDeviceDescriptor> {
        val descriptors = runCatching { bridge.getAvailableCommunicationDeviceDescriptors() }.getOrDefault(emptyList())
        if (descriptors.isNotEmpty()) return descriptors
        return runCatching { bridge.getAvailableCommunicationDeviceTypes() }
            .getOrDefault(emptyList())
            .map { AudioDeviceDescriptor(it) }
    }

    private fun queryOutputDescriptors(): List<AudioDeviceDescriptor> {
        val descriptors = runCatching { bridge.getAvailableOutputDeviceDescriptors() }.getOrDefault(emptyList())
        if (descriptors.isNotEmpty()) return descriptors
        return runCatching { bridge.getAvailableOutputDeviceTypes() }
            .getOrDefault(emptyList())
            .map { AudioDeviceDescriptor(it) }
    }

    private fun reconcileHeadsetObservation(currentHeadsets: Set<Int>) {
        val previousHeadsets = observedHeadsetDeviceTypes
        if (previousHeadsets != null &&
            currentHeadsets.any { it !in previousHeadsets } &&
            isHandheldDeviceType(userPreferredDeviceType)
        ) {
            userPreferredDeviceType = null
        }
        observedHeadsetDeviceTypes = currentHeadsets
    }

    private fun legacyHeadsetDeviceTypes(
        outputs: List<Int>,
        hasBtSco: Boolean,
    ): Set<Int> = outputs.asSequence()
        .filter { type ->
            isHeadsetDeviceType(type) && (type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO || hasBtSco)
        }
        .toSet()

    private fun buildCommunicationCandidateOrder(
        availableTypes: Set<Int>,
        preferredType: Int?,
        defaultHandheldSpeaker: Boolean,
    ): List<Int> {
        val priority = if (defaultHandheldSpeaker) {
            COMMUNICATION_DEVICE_PRIORITY_SPEAKER_DEFAULT
        } else {
            COMMUNICATION_DEVICE_PRIORITY
        }
        return buildList {
            if (preferredType != null && preferredType in availableTypes) {
                add(preferredType)
            }
            for (type in priority) {
                if (type in availableTypes && type != preferredType) {
                    add(type)
                }
            }
        }
    }

    internal fun refreshCommunicationRouting() {
        if (telecomManaged || !acquired.get() || isFocusMuted || sdkInt < Build.VERSION_CODES.S) return
        val devices = queryCommunicationDescriptors()
        val types = devices.map { it.type }
        val availableTypeSet = types.toSet()
        reconcileHeadsetObservation(availableTypeSet.filterTo(LinkedHashSet()) { isHeadsetDeviceType(it) })

        val userPref = userPreferredDeviceType
        if (userPref != null && userPref !in availableTypeSet) {
            userPreferredDeviceType = null
        }
        val candidates = buildCommunicationCandidateOrder(
            availableTypes = availableTypeSet,
            preferredType = userPreferredDeviceType,
            defaultHandheldSpeaker = defaultHandheldSpeaker,
        )

        var selected: Int? = null
        for (candidate in candidates) {
            val applied = runCatching { bridge.setCommunicationDeviceByType(candidate) }.getOrDefault(false)
            if (applied) {
                selected = candidate
                break
            }
            if (userPreferredDeviceType == candidate) {
                userPreferredDeviceType = null
            }
        }

        if (selected != null) {
            activeCommunicationDeviceType = selected
        } else {
            val _ = runCatching { bridge.clearCommunicationDevice() }
            activeCommunicationDeviceType = null
        }
        publishRoutingState(devices = devices, activeType = activeCommunicationDeviceType)
    }

    internal fun refreshLegacyRouting() {
        if (telecomManaged || !acquired.get() || isFocusMuted || sdkInt >= Build.VERSION_CODES.S) return
        val devices = queryOutputDescriptors()
        val outputs = devices.map { it.type }
        val hasBtSco = AudioDeviceInfo.TYPE_BLUETOOTH_SCO in outputs && bridge.isBluetoothScoAvailableOffCall()
        reconcileHeadsetObservation(legacyHeadsetDeviceTypes(outputs, hasBtSco))
        val userPref = userPreferredDeviceType
        val resolvedUserPref = when (userPref) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            -> userPref

            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> if (hasBtSco) userPref else null

            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            -> if (userPref in outputs) userPref else null

            else -> null
        }
        if (userPref != null && resolvedUserPref == null) {
            userPreferredDeviceType = null
        }
        var target = resolvedUserPref ?: if (hasBtSco) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        } else {
            selectLegacyFallbackDeviceType(outputs, defaultHandheldSpeaker)
        }
        if (target == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            val _ = runCatching { bridge.setSpeakerphoneOn(false) }
            if (!tryStartBluetoothSco()) {
                if (userPreferredDeviceType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                    userPreferredDeviceType = null
                }
                target = selectLegacyFallbackDeviceType(outputs, defaultHandheldSpeaker)
            }
        }
        when (target) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> Unit

            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> {
                if (scoRequested) {
                    scoRequested = false
                    val _ = runCatching { bridge.setBluetoothScoOn(false) }
                    val _ = runCatching { bridge.stopBluetoothSco() }
                }
                val _ = runCatching { bridge.setSpeakerphoneOn(true) }
            }

            else -> {
                if (scoRequested) {
                    scoRequested = false
                    val _ = runCatching { bridge.setBluetoothScoOn(false) }
                    val _ = runCatching { bridge.stopBluetoothSco() }
                }
                val _ = runCatching { bridge.setSpeakerphoneOn(false) }
            }
        }
        activeCommunicationDeviceType = target
        publishRoutingState(devices = devices, activeType = target)
    }

    private fun publishRoutingState(
        devices: List<AudioDeviceDescriptor>,
        activeType: Int?,
    ) {
        val routes = buildAvailableRoutes(devices)
        val activeRoute = activeType?.let { type ->
            routes.firstOrNull { it.deviceType == type }
                ?: routeKindForDeviceType(type)?.let { kind -> VoiceAudioRoute(deviceType = type, kind = kind) }
        }
        _routingState.value = VoiceAudioRoutingState(
            availableRoutes = routes,
            activeRoute = activeRoute,
            userPreferredDeviceType = userPreferredDeviceType,
            defaultHandheldSpeaker = defaultHandheldSpeaker,
        )
    }

    internal data class AudioDeviceDescriptor(
        val type: Int,
        val productName: String? = null,
    )

    internal interface AudioBridge {
        fun getMode(): Int
        fun setMode(mode: Int)
        fun isSpeakerphoneOn(): Boolean
        fun setSpeakerphoneOn(on: Boolean)
        fun requestAudioFocus(onFocusChange: (Int) -> Unit): Int
        fun abandonAudioFocus()
        fun abandonAudioFocus(externalLoss: Boolean) = abandonAudioFocus()
        fun setTelecomVoiceActive(active: Boolean) = Unit
        fun setTelecomVoiceHeld(held: Boolean) = Unit
        fun getAvailableCommunicationDeviceTypes(): List<Int>
        fun getAvailableCommunicationDeviceDescriptors(): List<AudioDeviceDescriptor> = getAvailableCommunicationDeviceTypes().map { AudioDeviceDescriptor(it) }
        fun setCommunicationDeviceByType(type: Int): Boolean
        fun clearCommunicationDevice()
        fun registerCommunicationDeviceListener(onChanged: (Int?) -> Unit)
        fun unregisterCommunicationDeviceListener()
        fun getAvailableOutputDeviceTypes(): List<Int>
        fun getAvailableOutputDeviceDescriptors(): List<AudioDeviceDescriptor> = getAvailableOutputDeviceTypes().map { AudioDeviceDescriptor(it) }
        fun isBluetoothScoAvailableOffCall(): Boolean
        fun startBluetoothSco()
        fun stopBluetoothSco()
        fun setBluetoothScoOn(on: Boolean)
        fun registerAudioDeviceCallback(onDevicesChanged: () -> Unit)
        fun unregisterAudioDeviceCallback()
        fun registerAudioBecomingNoisyReceiver(onNoisy: () -> Unit)
        fun unregisterAudioBecomingNoisyReceiver()
        fun registerScoStateReceiver(onScoState: (Int, Boolean) -> Unit)
        fun unregisterScoStateReceiver()
    }

    private class AndroidAudioBridge(
        private val appContext: Context,
        private val coordinator: AppAudioFocusCoordinator? = null,
    ) : AudioBridge {
        private val audioManager: AudioManager? =
            appContext.getSystemService(AudioManager::class.java)

        private val focusLock = Any()
        private var focusRequest: AudioFocusRequest? = null
        private var noisyReceiver: BroadcastReceiver? = null
        private var scoReceiver: BroadcastReceiver? = null
        private var deviceCallback: AudioDeviceCallback? = null
        private var commDeviceListener: Any? = null

        override fun getMode(): Int = audioManager?.mode ?: AudioManager.MODE_NORMAL

        override fun setMode(mode: Int) {
            audioManager?.mode = mode
        }

        override fun isSpeakerphoneOn(): Boolean = LegacyAudioApi26To30.isSpeakerphoneOn(audioManager)

        override fun setSpeakerphoneOn(on: Boolean) {
            LegacyAudioApi26To30.setSpeakerphoneOn(audioManager, on)
        }

        override fun requestAudioFocus(onFocusChange: (Int) -> Unit): Int {
            if (coordinator != null) {
                return coordinator.requestVoiceFocus(this, onFocusChange)
            }
            val am = audioManager ?: return AudioManager.AUDIOFOCUS_REQUEST_FAILED
            val previous = synchronized(focusLock) {
                val existing = focusRequest
                focusRequest = null
                existing
            }
            if (previous != null) {
                val _ = am.abandonAudioFocusRequest(previous)
            }
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener { change -> onFocusChange(change) }
                .build()
            synchronized(focusLock) {
                focusRequest = req
            }
            val result = try {
                am.requestAudioFocus(req)
            } catch (t: Throwable) {
                synchronized(focusLock) {
                    if (focusRequest === req) {
                        focusRequest = null
                    }
                }
                throw t
            }
            if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                synchronized(focusLock) {
                    if (focusRequest === req) {
                        focusRequest = null
                    }
                }
            }
            return result
        }

        override fun abandonAudioFocus() {
            abandonAudioFocus(externalLoss = false)
        }

        override fun abandonAudioFocus(externalLoss: Boolean) {
            if (coordinator != null) {
                coordinator.abandonVoiceFocus(this, externalLoss = externalLoss)
                return
            }
            val req = synchronized(focusLock) {
                val existing = focusRequest
                focusRequest = null
                existing
            } ?: return
            val _ = audioManager?.abandonAudioFocusRequest(req)
        }

        override fun setTelecomVoiceActive(active: Boolean) {
            coordinator?.setTelecomVoiceActive(active)
        }

        override fun setTelecomVoiceHeld(held: Boolean) {
            coordinator?.setTelecomVoiceHeld(held)
        }

        override fun getAvailableCommunicationDeviceTypes(): List<Int> = getAvailableCommunicationDeviceDescriptors().map { it.type }

        override fun getAvailableCommunicationDeviceDescriptors(): List<AudioDeviceDescriptor> {
            val am = audioManager ?: return emptyList()
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getAvailableCommunicationDevicesApi31(am)
            } else {
                emptyList()
            }
        }

        @RequiresApi(Build.VERSION_CODES.S)
        private fun getAvailableCommunicationDevicesApi31(am: AudioManager): List<AudioDeviceDescriptor> = am.availableCommunicationDevices.map { device ->
            AudioDeviceDescriptor(
                type = device.type,
                productName = device.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() },
            )
        }

        override fun setCommunicationDeviceByType(type: Int): Boolean {
            val am = audioManager ?: return false
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setCommunicationDeviceByTypeApi31(am, type)
            } else {
                false
            }
        }

        @RequiresApi(Build.VERSION_CODES.S)
        private fun setCommunicationDeviceByTypeApi31(am: AudioManager, type: Int): Boolean {
            val device = am.availableCommunicationDevices.firstOrNull { it.type == type } ?: return false
            return am.setCommunicationDevice(device)
        }

        override fun clearCommunicationDevice() {
            val am = audioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                clearCommunicationDeviceApi31(am)
            }
        }

        @RequiresApi(Build.VERSION_CODES.S)
        private fun clearCommunicationDeviceApi31(am: AudioManager) {
            am.clearCommunicationDevice()
        }

        override fun registerCommunicationDeviceListener(onChanged: (Int?) -> Unit) {
            val am = audioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                registerCommunicationDeviceListenerApi31(am, onChanged)
            }
        }

        @RequiresApi(Build.VERSION_CODES.S)
        private fun registerCommunicationDeviceListenerApi31(
            am: AudioManager,
            onChanged: (Int?) -> Unit,
        ) {
            unregisterCommunicationDeviceListenerApi31(am)
            val listener = AudioManager.OnCommunicationDeviceChangedListener { device ->
                onChanged(device?.type)
            }
            commDeviceListener = listener
            am.addOnCommunicationDeviceChangedListener(appContext.mainExecutor, listener)
        }

        override fun unregisterCommunicationDeviceListener() {
            val am = audioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                unregisterCommunicationDeviceListenerApi31(am)
            }
        }

        @RequiresApi(Build.VERSION_CODES.S)
        private fun unregisterCommunicationDeviceListenerApi31(am: AudioManager) {
            val listener = commDeviceListener as? AudioManager.OnCommunicationDeviceChangedListener ?: return
            commDeviceListener = null
            am.removeOnCommunicationDeviceChangedListener(listener)
        }

        override fun getAvailableOutputDeviceTypes(): List<Int> = getAvailableOutputDeviceDescriptors().map { it.type }

        override fun getAvailableOutputDeviceDescriptors(): List<AudioDeviceDescriptor> {
            val am = audioManager ?: return emptyList()
            return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { device ->
                AudioDeviceDescriptor(
                    type = device.type,
                    productName = device.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
        }

        override fun isBluetoothScoAvailableOffCall(): Boolean = LegacyAudioApi26To30.isBluetoothScoAvailableOffCall(audioManager)

        override fun startBluetoothSco() {
            LegacyAudioApi26To30.startBluetoothSco(audioManager)
        }

        override fun stopBluetoothSco() {
            LegacyAudioApi26To30.stopBluetoothSco(audioManager)
        }

        override fun setBluetoothScoOn(on: Boolean) {
            LegacyAudioApi26To30.setBluetoothScoOn(audioManager, on)
        }

        override fun registerAudioDeviceCallback(onDevicesChanged: () -> Unit) {
            val am = audioManager ?: return
            unregisterAudioDeviceCallback()
            val cb = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                    onDevicesChanged()
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                    onDevicesChanged()
                }
            }
            deviceCallback = cb
            am.registerAudioDeviceCallback(cb, null)
        }

        override fun unregisterAudioDeviceCallback() {
            val cb = deviceCallback ?: return
            deviceCallback = null
            audioManager?.unregisterAudioDeviceCallback(cb)
        }

        override fun registerAudioBecomingNoisyReceiver(onNoisy: () -> Unit) {
            unregisterAudioBecomingNoisyReceiver()
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                        onNoisy()
                    }
                }
            }
            noisyReceiver = receiver
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }

        override fun unregisterAudioBecomingNoisyReceiver() {
            val receiver = noisyReceiver ?: return
            noisyReceiver = null
            appContext.unregisterReceiver(receiver)
        }

        override fun registerScoStateReceiver(onScoState: (Int, Boolean) -> Unit) {
            unregisterScoStateReceiver()
            scoReceiver = LegacyAudioApi26To30.registerScoStateReceiver(appContext, onScoState)
        }

        override fun unregisterScoStateReceiver() {
            val receiver = scoReceiver ?: return
            scoReceiver = null
            appContext.unregisterReceiver(receiver)
        }
    }

    companion object {
        @SuppressLint("InlinedApi")
        val COMMUNICATION_DEVICE_PRIORITY: List<Int> = listOf(
            AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        )

        @SuppressLint("InlinedApi")
        private val COMMUNICATION_DEVICE_PRIORITY_SPEAKER_DEFAULT: List<Int> = listOf(
            AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
        )

        @SuppressLint("InlinedApi")
        private val ROUTE_DISPLAY_ORDER: List<Int> = listOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        )

        @SuppressLint("InlinedApi")
        fun routeKindForDeviceType(deviceType: Int): VoiceAudioRouteKind? = when (deviceType) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> VoiceAudioRouteKind.SPEAKER
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> VoiceAudioRouteKind.EARPIECE
            AudioDeviceInfo.TYPE_HEARING_AID -> VoiceAudioRouteKind.HEARING_AID
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> VoiceAudioRouteKind.BLUETOOTH
            AudioDeviceInfo.TYPE_USB_HEADSET -> VoiceAudioRouteKind.USB_HEADSET
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> VoiceAudioRouteKind.WIRED_HEADSET
            else -> null
        }

        fun isHeadsetDeviceType(deviceType: Int?): Boolean {
            if (deviceType == null) return false
            val kind = routeKindForDeviceType(deviceType) ?: return false
            return kind == VoiceAudioRouteKind.BLUETOOTH ||
                kind == VoiceAudioRouteKind.HEARING_AID ||
                kind == VoiceAudioRouteKind.WIRED_HEADSET ||
                kind == VoiceAudioRouteKind.USB_HEADSET
        }

        private fun isHandheldDeviceType(deviceType: Int?): Boolean = deviceType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ||
            deviceType == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE

        internal fun buildAvailableRoutes(devices: List<AudioDeviceDescriptor>): List<VoiceAudioRoute> {
            val byType = LinkedHashMap<Int, VoiceAudioRoute>()
            for (device in devices) {
                val kind = routeKindForDeviceType(device.type) ?: continue
                val existing = byType[device.type]
                val cleanName = if (kind == VoiceAudioRouteKind.SPEAKER || kind == VoiceAudioRouteKind.EARPIECE) {
                    null
                } else {
                    device.productName?.trim()?.takeIf { it.isNotEmpty() }
                }
                if (existing == null || (existing.productName == null && cleanName != null)) {
                    byType[device.type] = VoiceAudioRoute(
                        deviceType = device.type,
                        kind = kind,
                        productName = cleanName,
                    )
                }
            }
            return ROUTE_DISPLAY_ORDER.mapNotNull { byType[it] }
        }

        fun selectPreferredDeviceType(
            availableTypes: Collection<Int>,
            defaultHandheldSpeaker: Boolean = false,
        ): Int? {
            val priority = if (defaultHandheldSpeaker) {
                COMMUNICATION_DEVICE_PRIORITY_SPEAKER_DEFAULT
            } else {
                COMMUNICATION_DEVICE_PRIORITY
            }
            return priority.firstOrNull { it in availableTypes }
        }

        fun selectLegacyFallbackDeviceType(
            availableTypes: Collection<Int>,
            defaultHandheldSpeaker: Boolean = false,
        ): Int = when {
            AudioDeviceInfo.TYPE_WIRED_HEADSET in availableTypes -> AudioDeviceInfo.TYPE_WIRED_HEADSET
            AudioDeviceInfo.TYPE_USB_HEADSET in availableTypes -> AudioDeviceInfo.TYPE_USB_HEADSET
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES in availableTypes -> AudioDeviceInfo.TYPE_WIRED_HEADPHONES
            defaultHandheldSpeaker -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            else -> AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
        }
    }
}

/**
 * Isolates deprecated API 26–30 speakerphone and Bluetooth SCO APIs into a single suppressed helper.
 *
 * API 31+ voice routing uses `AudioManager.setCommunicationDevice`, `OnCommunicationDeviceChangedListener`,
 * and `AudioDeviceCallback` exclusively and never invokes these helpers.
 */
@Suppress("DEPRECATION")
internal object LegacyAudioApi26To30 {
    const val SCO_AUDIO_STATE_CONNECTED: Int = AudioManager.SCO_AUDIO_STATE_CONNECTED
    const val SCO_AUDIO_STATE_DISCONNECTED: Int = AudioManager.SCO_AUDIO_STATE_DISCONNECTED

    fun isSpeakerphoneOn(audioManager: AudioManager?): Boolean = audioManager?.isSpeakerphoneOn ?: false

    fun setSpeakerphoneOn(audioManager: AudioManager?, on: Boolean) {
        audioManager?.isSpeakerphoneOn = on
    }

    fun isBluetoothScoAvailableOffCall(audioManager: AudioManager?): Boolean = audioManager?.isBluetoothScoAvailableOffCall ?: false

    fun startBluetoothSco(audioManager: AudioManager?) {
        audioManager?.startBluetoothSco()
    }

    fun stopBluetoothSco(audioManager: AudioManager?) {
        audioManager?.stopBluetoothSco()
    }

    fun setBluetoothScoOn(audioManager: AudioManager?, on: Boolean) {
        audioManager?.isBluetoothScoOn = on
    }

    fun registerScoStateReceiver(
        appContext: Context,
        onScoState: (Int, Boolean) -> Unit,
    ): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (isInitialStickyBroadcast) return
                if (intent?.action == AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED) {
                    val state = intent.getIntExtra(
                        AudioManager.EXTRA_SCO_AUDIO_STATE,
                        AudioManager.SCO_AUDIO_STATE_DISCONNECTED,
                    )
                    onScoState(state, false)
                }
            }
        }
        ContextCompat.registerReceiver(
            appContext,
            receiver,
            IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        return receiver
    }
}
