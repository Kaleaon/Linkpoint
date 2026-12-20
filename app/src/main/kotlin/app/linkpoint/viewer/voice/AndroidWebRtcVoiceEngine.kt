package app.linkpoint.viewer.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import app.linkpoint.core.voice.IceServerConfig
import app.linkpoint.core.voice.VoiceCandidate
import app.linkpoint.core.voice.VoiceDataChannel
import app.linkpoint.core.voice.VoiceDataChannelListener
import app.linkpoint.core.voice.VoiceEngine
import app.linkpoint.core.voice.VoiceException
import app.linkpoint.core.voice.VoicePeerConnection
import app.linkpoint.core.voice.VoicePeerListener
import app.linkpoint.core.voice.VoiceProcessingSettings
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.AudioTrackSink
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Callback receiving decoded remote WebRTC audio PCM frames when live captions are opted in.
 * Invoked directly on WebRTC's audio decode thread; implementations must be strictly non-blocking.
 */
fun interface VoiceRemoteAudioSink {
    fun onRemoteAudioData(
        audioData: ByteBuffer,
        bitsPerSample: Int,
        sampleRate: Int,
        numberOfChannels: Int,
        numberOfFrames: Int,
        absoluteCaptureTimestampMs: Long,
    )
}

/**
 * Pure-Kotlin Android WebRTC implementation of `:core`'s [VoiceEngine] contract backed by
 * `io.getstream:stream-webrtc-android`.
 *
 * Honours every contract requirement in [VoiceEngine]:
 * - Unified Plan SDP, `MAXBUNDLE`, `REQUIRE` RTCP mux
 * - Ordered `"SLData"` data channel created before `createOffer`
 * - Software WebRTC APM media constraints (AEC/AGC/NS) hot-swappable mid-call via `RtpSender.setTrack`
 * - Safe listen-only operation when `RECORD_AUDIO` has not yet been granted
 * - Idempotent native resource disposal
 */
class AndroidWebRtcVoiceEngine(
    private val context: Context,
    private val audioFocusCoordinator: AppAudioFocusCoordinator? = null,
    private val onAudioModeChanged: () -> Unit = {},
    defaultHandheldSpeaker: Boolean = false,
) : VoiceEngine {

    private val appContext = context.applicationContext

    @Volatile private var initialized = false

    @Volatile private var processing = VoiceProcessingSettings.DEFAULT
    private var factory: PeerConnectionFactory? = null
    private val admLock = Any()
    private var audioDeviceModule: JavaAudioDeviceModule? = null

    @Volatile private var speakerMuted: Boolean = false

    @Volatile private var remoteAudioTapEnabled: Boolean = false

    @Volatile private var remoteAudioSink: VoiceRemoteAudioSink? = null
    private var apmFactory: LinkpointAudioProcessingFactory? = null
    private val activePeers = CopyOnWriteArrayList<AndroidPeerConnection>()
    private val audioLeaseManager = VoiceAudioLeaseManager(
        appContext = appContext,
        coordinator = audioFocusCoordinator,
        setSpeakerMute = ::setSpeakerMute,
        onAudioModeChanged = onAudioModeChanged,
        defaultHandheldSpeaker = defaultHandheldSpeaker,
    )

    /** Live stream of available voice output devices and the active communication route. */
    val audioRoutingState: StateFlow<VoiceAudioRoutingState>
        get() = audioLeaseManager.controller.routingState

    /** Routes voice output to [deviceType] (Speaker, Earpiece, Bluetooth, USB, or Wired). */
    fun selectAudioRoute(deviceType: Int): Boolean = audioLeaseManager.controller.selectRoute(deviceType)

    /** Toggles between built-in Speakerphone and Earpiece (or available non-speaker fallback). */
    fun toggleSpeakerphone(): Boolean = audioLeaseManager.controller.toggleSpeakerphone()

    /** Updates the default handheld route preference (`true` = Speaker, `false` = Earpiece). */
    fun setDefaultHandheldSpeaker(speakerDefault: Boolean) {
        audioLeaseManager.controller.setDefaultHandheldSpeaker(speakerDefault)
    }

    /** Refreshes the list of available audio output routes for UI display. */
    fun refreshAudioRoutes() {
        audioLeaseManager.controller.refreshAvailableRoutes()
    }

    /** Marks whether Android Telecom currently owns communication audio focus and device routing. */
    fun setTelecomManaged(managed: Boolean) {
        audioLeaseManager.controller.setTelecomManaged(managed)
    }

    /** Registers the Telecom endpoint-selection delegate used while Telecom owns call routing. */
    fun setTelecomRouteSelector(selector: ((Int) -> Boolean)?) {
        audioLeaseManager.controller.setTelecomRouteSelector(selector)
    }

    /** Registers the Telecom call-resume delegate used while Telecom owns call audio. */
    fun setTelecomResumeRequester(requester: (() -> Boolean)?) {
        audioLeaseManager.controller.setTelecomResumeRequester(requester)
    }

    /** Projects Telecom endpoint state into [audioRoutingState] while Telecom owns call routing. */
    fun updateTelecomRoutingState(
        availableRoutes: List<VoiceAudioRoute>,
        activeRoute: VoiceAudioRoute?,
    ) {
        audioLeaseManager.controller.updateTelecomRoutingState(
            availableRoutes = availableRoutes,
            activeRoute = activeRoute,
        )
    }

    /**
     * Applies Telecom hold (`onSetInactive`) and resume (`onSetActive`) transitions so active
     * peers cleanly detach/reattach microphone capture and mute/unmute speaker output.
     */
    fun onTelecomHoldChanged(held: Boolean) {
        audioLeaseManager.controller.onTelecomHoldChanged(held)
    }

    internal fun setSpeakerMute(muted: Boolean) {
        synchronized(admLock) {
            speakerMuted = muted
            val adm = audioDeviceModule ?: return
            val _ = runCatching { adm.setSpeakerMute(muted) }
        }
    }

    /**
     * Enables or disables non-blocking tapping of decoded remote WebRTC audio frames for
     * opt-in live captioning. Safe to toggle mid-call; works even when speaker output is muted.
     */
    fun setRemoteAudioTap(enabled: Boolean, sink: VoiceRemoteAudioSink?) {
        remoteAudioSink = if (enabled) sink else null
        remoteAudioTapEnabled = enabled && sink != null
    }

    private fun ensureFactory(): PeerConnectionFactory {
        factory?.let { return it }
        synchronized(this) {
            factory?.let { return it }
            if (!initialized) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(appContext)
                        .setEnableInternalTracer(false)
                        .createInitializationOptions(),
                )
                initialized = true
            }
            val nativeApmAvailable = NativeVoiceApmBridge.isAvailable()
            val customApm = if (nativeApmAvailable) LinkpointAudioProcessingFactory(processing) else null
            // Disable hardware AEC/NS in JavaAudioDeviceModule so either the native
            // WebRTC AudioProcessing::Config or the software MediaConstraints hot-swap
            // fallback has full live mid-call control over AEC/NS toggling.
            val adm = JavaAudioDeviceModule.builder(appContext)
                .setUseHardwareAcousticEchoCanceler(false)
                .setUseHardwareNoiseSuppressor(false)
                .createAudioDeviceModule()
            synchronized(admLock) {
                audioDeviceModule = adm
                val _ = runCatching { adm.setSpeakerMute(speakerMuted) }
            }
            apmFactory = customApm
            val builder = PeerConnectionFactory.builder()
                .setAudioDeviceModule(adm)
            if (customApm != null) {
                builder.setAudioProcessingFactory(customApm)
            }
            val f = builder.createPeerConnectionFactory()
            factory = f
            return f
        }
    }

    override fun applyVoiceProcessing(settings: VoiceProcessingSettings) {
        processing = settings
        val appliedNatively = synchronized(this) {
            apmFactory?.applySettings(settings) == true
        }
        if (!appliedNatively) {
            for (peer in activePeers) {
                peer.updateVoiceProcessing(settings)
            }
        }
    }

    override fun createPeerConnection(iceServers: List<IceServerConfig>): VoicePeerConnection {
        val rtcConfig = buildRtcConfig(iceServers)
        return synchronized(this) {
            val f = ensureFactory()
            lateinit var peer: AndroidPeerConnection
            peer = AndroidPeerConnection(
                appContext = appContext,
                factory = f,
                rtcConfig = rtcConfig,
                processingProvider = { processing },
                audioLeaseManager = audioLeaseManager,
                remoteAudioTapEnabledProvider = { remoteAudioTapEnabled },
                remoteAudioSinkProvider = { remoteAudioSink },
                onClosed = { activePeers.remove(peer) },
            )
            activePeers.add(peer)
            peer
        }
    }

    fun release() {
        setRemoteAudioTap(false, null)
        synchronized(this) {
            val peersToClose = activePeers.toList()
            activePeers.clear()
            for (peer in peersToClose) {
                try {
                    peer.close()
                } catch (_: Exception) {}
            }
            try {
                apmFactory?.release()
            } catch (_: Exception) {}
            apmFactory = null
            try {
                factory?.dispose()
            } catch (_: Exception) {}
            factory = null
            synchronized(admLock) {
                val adm = audioDeviceModule
                audioDeviceModule = null
                speakerMuted = false
                try {
                    adm?.release()
                } catch (_: Exception) {}
            }
        }
        val _ = runCatching { audioLeaseManager.releaseAll() }
    }
}

/** Per-peer audio focus lease backed by [AndroidWebRtcVoiceEngine]'s shared [VoiceAudioFocusController]. */
internal interface VoiceAudioLease {
    val isAcquired: Boolean
    val isFocusMuted: Boolean
    fun reacquire(): Boolean
    fun release()
}

/**
 * Owns a single shared [VoiceAudioFocusController] for [AndroidWebRtcVoiceEngine] and issues
 * per-connection [VoiceAudioLease] tokens so overlapping peer lifecycles capture `previousAudioMode`
 * and `previousSpeakerphoneOn` once on the 0 -> 1 transition and restore them once on the 1 -> 0
 * transition.
 */
internal class VoiceAudioLeaseManager internal constructor(
    private val setSpeakerMute: (Boolean) -> Unit = {},
    controllerFactory: (
        onFocusSuspended: () -> Unit,
        onFocusRestored: () -> Unit,
        onFocusLostPermanently: () -> Unit,
    ) -> VoiceAudioFocusController,
) {
    constructor(
        appContext: Context,
        coordinator: AppAudioFocusCoordinator? = null,
        setSpeakerMute: (Boolean) -> Unit = {},
        onAudioModeChanged: () -> Unit = {},
        defaultHandheldSpeaker: Boolean = false,
    ) : this(
        setSpeakerMute = setSpeakerMute,
        controllerFactory = { onSuspended, onRestored, onLostPermanently ->
            VoiceAudioFocusController(
                context = appContext,
                onFocusSuspended = onSuspended,
                onFocusRestored = onRestored,
                onFocusLostPermanently = onLostPermanently,
                coordinator = coordinator,
                onAudioModeChanged = onAudioModeChanged,
                defaultHandheldSpeaker = defaultHandheldSpeaker,
            )
        },
    )

    private val controllerLock = Any()
    private val listenersLock = Any()
    private val speakerMuteLock = Any()
    private val activeLeases = LinkedHashSet<LeaseToken>()

    @Volatile
    private var speakerMuted: Boolean = false

    val isSpeakerMuted: Boolean
        get() = speakerMuted

    internal val controller: VoiceAudioFocusController = controllerFactory(
        { handleFocusSuspended() },
        { handleFocusRestored() },
        { handleFocusLostPermanently() },
    )

    val activeLeaseCount: Int
        get() = synchronized(listenersLock) { activeLeases.size }

    fun acquireLease(
        onFocusSuspended: () -> Unit,
        onFocusRestored: () -> Unit,
        onFocusLostPermanently: () -> Unit = onFocusSuspended,
    ): VoiceAudioLease {
        val token = LeaseToken(
            onFocusSuspended = onFocusSuspended,
            onFocusRestored = onFocusRestored,
            onFocusLostPermanently = onFocusLostPermanently,
        )
        synchronized(controllerLock) {
            val shouldAcquire = synchronized(listenersLock) {
                val wasEmpty = activeLeases.isEmpty()
                val _ = activeLeases.add(token)
                wasEmpty || !controller.isAcquired
            }
            if (shouldAcquire) {
                val _ = controller.acquire()
            }
            updateSpeakerMute(!controller.isAcquired || controller.isFocusMuted)
        }
        return token
    }

    fun releaseAll() {
        synchronized(controllerLock) {
            synchronized(listenersLock) {
                activeLeases.clear()
            }
            controller.release()
            updateSpeakerMute(false)
        }
    }

    private fun releaseLease(token: LeaseToken) {
        synchronized(controllerLock) {
            val shouldRelease = synchronized(listenersLock) {
                if (!activeLeases.remove(token)) return
                activeLeases.isEmpty()
            }
            if (shouldRelease) {
                controller.release()
                updateSpeakerMute(false)
            }
        }
    }

    private fun reacquireLease(token: LeaseToken): Boolean {
        val granted = synchronized(controllerLock) {
            val isActive = synchronized(listenersLock) { token in activeLeases }
            if (!isActive) return false
            val reacquired = controller.reacquire()
            updateSpeakerMute(!reacquired || !controller.isAcquired || controller.isFocusMuted)
            reacquired
        }
        if (granted) {
            notifyActiveLeases { it.onFocusRestored() }
        }
        return granted
    }

    private fun handleFocusSuspended() {
        updateSpeakerMute(true)
        notifyActiveLeases { it.onFocusSuspended() }
    }

    private fun handleFocusRestored() {
        val hasActiveLeases = synchronized(listenersLock) { activeLeases.isNotEmpty() }
        if (hasActiveLeases) {
            updateSpeakerMute(false)
        }
        notifyActiveLeases { it.onFocusRestored() }
    }

    private fun handleFocusLostPermanently() {
        updateSpeakerMute(true)
        notifyActiveLeases { it.onFocusLostPermanently() }
    }

    private fun updateSpeakerMute(muted: Boolean) {
        synchronized(speakerMuteLock) {
            if (speakerMuted == muted) return
            speakerMuted = muted
            val _ = runCatching { setSpeakerMute(muted) }
        }
    }

    private fun notifyActiveLeases(action: (LeaseToken) -> Unit) {
        val snapshot = synchronized(listenersLock) { activeLeases.toList() }
        for (lease in snapshot) {
            action(lease)
        }
    }

    private inner class LeaseToken(
        val onFocusSuspended: () -> Unit,
        val onFocusRestored: () -> Unit,
        val onFocusLostPermanently: () -> Unit,
    ) : VoiceAudioLease {
        private val released = AtomicBoolean(false)

        override val isAcquired: Boolean
            get() = !released.get() && controller.isAcquired

        override val isFocusMuted: Boolean
            get() = controller.isFocusMuted

        override fun reacquire(): Boolean {
            if (released.get()) return false
            return reacquireLease(this)
        }

        override fun release() {
            if (!released.compareAndSet(false, true)) return
            releaseLease(this)
        }
    }
}

private fun buildRtcConfig(iceServers: List<IceServerConfig>): PeerConnection.RTCConfiguration {
    val rtcServers = iceServers.map { cfg ->
        val b = PeerConnection.IceServer.builder(cfg.urls)
        if (!cfg.username.isNullOrEmpty()) b.setUsername(cfg.username)
        if (!cfg.credential.isNullOrEmpty()) b.setPassword(cfg.credential)
        b.createIceServer()
    }
    return PeerConnection.RTCConfiguration(rtcServers).apply {
        sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
        rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
        continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
    }
}

private fun buildAudioConstraints(proc: VoiceProcessingSettings): MediaConstraints = MediaConstraints().apply {
    mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", proc.echoCancellation.toString()))
    mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", proc.automaticGainControl.toString()))
    mandatory.add(
        MediaConstraints.KeyValuePair(
            "googNoiseSuppression",
            (proc.noiseSuppressionLevel > VoiceProcessingSettings.NS_NONE).toString(),
        ),
    )
    mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
}

private class AndroidPeerConnection(
    private val appContext: Context,
    private val factory: PeerConnectionFactory,
    rtcConfig: PeerConnection.RTCConfiguration,
    private val processingProvider: () -> VoiceProcessingSettings,
    private val audioLeaseManager: VoiceAudioLeaseManager,
    private val remoteAudioTapEnabledProvider: () -> Boolean,
    private val remoteAudioSinkProvider: () -> VoiceRemoteAudioSink?,
    private val onClosed: () -> Unit,
) : VoicePeerConnection {

    @Volatile
    override var listener: VoicePeerListener? = null
        set(value) {
            field = value
            if (value != null && focusSuspended) {
                value.onAudioFocusSuspendedChanged(true)
            }
        }
    private val closed = AtomicBoolean(false)
    private val peerLock = Any()

    @Volatile private var userMicrophoneEnabled: Boolean = true

    @Volatile private var focusSuspended: Boolean = false
    private var hasMicrophoneTrack: Boolean = false
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var audioSender: RtpSender? = null
    private var dataChannel: AndroidDataChannel? = null
    private val remoteAudioTracks = LinkedHashSet<AudioTrack>()
    private val remoteAudioTrackSink = AudioTrackSink {
            audioData,
            bitsPerSample,
            sampleRate,
            numberOfChannels,
            numberOfFrames,
            absoluteCaptureTimestampMs,
        ->
        if (closed.get() || !remoteAudioTapEnabledProvider()) return@AudioTrackSink
        val sink = remoteAudioSinkProvider() ?: return@AudioTrackSink
        val _ = runCatching {
            sink.onRemoteAudioData(
                audioData = audioData,
                bitsPerSample = bitsPerSample,
                sampleRate = sampleRate,
                numberOfChannels = numberOfChannels,
                numberOfFrames = numberOfFrames,
                absoluteCaptureTimestampMs = absoluteCaptureTimestampMs,
            )
        }
    }
    private val audioLease: VoiceAudioLease

    private fun effectiveMicrophoneEnabled(): Boolean = userMicrophoneEnabled && !focusSuspended

    private fun hasRecordAudioPermission(): Boolean = appContext.checkSelfPermission(
        Manifest.permission.RECORD_AUDIO,
    ) == PackageManager.PERMISSION_GRANTED

    private fun disposeAudioCaptureLocked(
        track: AudioTrack?,
        source: AudioSource?,
    ) {
        try {
            track?.setEnabled(false)
            track?.dispose()
        } catch (_: Exception) {}
        try {
            source?.dispose()
        } catch (_: Exception) {}
    }

    private fun detachMicrophoneCaptureLocked() {
        val track = audioTrack
        val source = audioSource
        if (track == null && source == null) return
        val sender = audioSender
        val detached = if (sender != null) {
            try {
                sender.setTrack(null, false)
            } catch (_: Exception) {
                false
            }
        } else {
            true
        }
        if (detached) {
            audioTrack = null
            audioSource = null
            disposeAudioCaptureLocked(track, source)
        } else {
            try {
                track?.setEnabled(false)
            } catch (_: Exception) {}
        }
    }

    private fun reattachMicrophoneCaptureLocked(settings: VoiceProcessingSettings) {
        val sender = audioSender ?: return
        if (!hasMicrophoneTrack) return
        if (audioTrack != null && audioSource != null) {
            try {
                audioTrack?.setEnabled(effectiveMicrophoneEnabled())
            } catch (_: Exception) {}
            return
        }
        if (!hasRecordAudioPermission()) {
            // Permission was revoked during transient interruption: stay safely in listen-only mode.
            return
        }
        val newSource = factory.createAudioSource(buildAudioConstraints(settings))
        val newTrack = factory.createAudioTrack("ARDAMSa0", newSource)
        newTrack.setEnabled(effectiveMicrophoneEnabled())
        val attached = try {
            sender.setTrack(newTrack, false)
        } catch (_: Exception) {
            false
        }
        if (attached) {
            audioSource = newSource
            audioTrack = newTrack
        } else {
            disposeAudioCaptureLocked(newTrack, newSource)
        }
    }

    private fun setFocusSuspended(suspended: Boolean) {
        val changed: Boolean
        synchronized(peerLock) {
            changed = focusSuspended != suspended
            focusSuspended = suspended
            if (!closed.get()) {
                if (suspended) {
                    detachMicrophoneCaptureLocked()
                } else {
                    reattachMicrophoneCaptureLocked(processingProvider())
                }
            }
        }
        if (changed && !closed.get()) {
            listener?.onAudioFocusSuspendedChanged(suspended)
        }
    }

    private val pcObserver = object : PeerConnection.Observer {
        override fun onSignalingChange(newState: PeerConnection.SignalingState?) = Unit
        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
            when (newState) {
                PeerConnection.IceConnectionState.DISCONNECTED -> listener?.onIceConnectionDisconnected()

                PeerConnection.IceConnectionState.CONNECTED,
                PeerConnection.IceConnectionState.COMPLETED,
                -> listener?.onIceConnectionConnected()

                PeerConnection.IceConnectionState.FAILED -> listener?.onIceConnectionFailed()

                else -> Unit
            }
        }
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {
            if (newState == PeerConnection.IceGatheringState.COMPLETE) {
                listener?.onIceGatheringComplete()
            }
        }
        override fun onIceCandidate(candidate: IceCandidate?) {
            if (candidate == null) return
            listener?.onIceCandidate(
                VoiceCandidate(
                    candidate = candidate.sdp,
                    sdpMid = candidate.sdpMid,
                    sdpMLineIndex = candidate.sdpMLineIndex,
                ),
            )
        }
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
        override fun onAddStream(stream: MediaStream?) = Unit
        override fun onRemoveStream(stream: MediaStream?) = Unit
        override fun onDataChannel(dc: DataChannel?) = Unit
        override fun onRenegotiationNeeded() = Unit
        override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
            val remoteTrack = receiver?.track() as? AudioTrack ?: return
            synchronized(peerLock) {
                if (closed.get()) return
                if (remoteAudioTracks.add(remoteTrack)) {
                    val _ = runCatching { remoteTrack.addSink(remoteAudioTrackSink) }
                }
            }
        }
    }

    private val pc: PeerConnection = factory.createPeerConnection(rtcConfig, pcObserver)
        ?: throw VoiceException("WebRTC failed to create PeerConnection")

    init {
        audioLease = audioLeaseManager.acquireLease(
            onFocusSuspended = { setFocusSuspended(true) },
            onFocusRestored = { setFocusSuspended(false) },
            onFocusLostPermanently = { setFocusSuspended(true) },
        )
        if (!audioLease.isAcquired || audioLease.isFocusMuted) {
            setFocusSuspended(true)
        }
    }

    override fun createDataChannel(label: String): VoiceDataChannel = synchronized(peerLock) {
        if (closed.get()) {
            throw VoiceException("PeerConnection is closed")
        }
        val init = DataChannel.Init().apply {
            ordered = true
            negotiated = false
        }
        val nativeDc = pc.createDataChannel(label, init)
            ?: throw VoiceException("WebRTC failed to create $label data channel")
        AndroidDataChannel(nativeDc).also { dataChannel = it }
    }

    override fun addMicrophoneTrack(): Boolean {
        if (!hasRecordAudioPermission()) {
            // Listen-only: still negotiate audio receive without capturing mic.
            return false
        }
        synchronized(peerLock) {
            if (closed.get()) return false
            val src = factory.createAudioSource(buildAudioConstraints(processingProvider()))
            val track = factory.createAudioTrack("ARDAMSa0", src)
            track.setEnabled(effectiveMicrophoneEnabled())
            val sender = pc.addTrack(track, listOf("ARDAMS"))
            if (sender == null) {
                disposeAudioCaptureLocked(track, src)
                return false
            }
            hasMicrophoneTrack = true
            audioSender = sender
            audioSource = src
            audioTrack = track
            if (focusSuspended) {
                detachMicrophoneCaptureLocked()
            }
            return true
        }
    }

    fun updateVoiceProcessing(settings: VoiceProcessingSettings) {
        if (closed.get()) return
        synchronized(peerLock) {
            if (closed.get() || focusSuspended) return
            val sender = audioSender ?: return // Listen-only or track not yet attached
            if (audioTrack == null && audioSource == null) return
            if (!hasRecordAudioPermission()) return
            val oldTrack = audioTrack
            val oldSource = audioSource
            val newSource = factory.createAudioSource(buildAudioConstraints(settings))
            val newTrack = factory.createAudioTrack("ARDAMSa0", newSource)
            newTrack.setEnabled(effectiveMicrophoneEnabled())
            val swapped = try {
                // takeOwnership = false
                sender.setTrack(newTrack, false)
            } catch (_: Exception) {
                false
            }
            if (swapped) {
                audioSource = newSource
                audioTrack = newTrack
                disposeAudioCaptureLocked(oldTrack, oldSource)
            } else {
                disposeAudioCaptureLocked(newTrack, newSource)
            }
        }
    }

    override fun updateIceServers(iceServers: List<IceServerConfig>) {
        if (closed.get() || iceServers.isEmpty()) return
        val config = buildRtcConfig(iceServers)
        synchronized(peerLock) {
            if (closed.get()) return
            try {
                pc.setConfiguration(config)
            } catch (_: Exception) {
                // PeerConnection may already be closing.
            }
        }
    }

    override suspend fun createOffer(iceRestart: Boolean): String = suspendCancellableCoroutine { cont ->
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
            if (iceRestart) {
                mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
            }
        }
        val observer = object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) {
                if (!cont.isActive) return
                val sdp = desc?.description
                if (sdp != null) {
                    cont.resume(sdp)
                } else {
                    cont.resumeWithException(VoiceException("Empty SDP offer"))
                }
            }
            override fun onSetSuccess() = Unit
            override fun onCreateFailure(error: String?) {
                if (!cont.isActive) return
                cont.resumeWithException(VoiceException("createOffer failed: ${error ?: "unknown"}"))
            }
            override fun onSetFailure(error: String?) = Unit
        }
        val failure: VoiceException? = synchronized(peerLock) {
            if (closed.get()) {
                VoiceException("PeerConnection is closed")
            } else {
                try {
                    pc.createOffer(observer, constraints)
                    null
                } catch (e: Exception) {
                    VoiceException("createOffer failed: ${e.message ?: e::class.simpleName}")
                }
            }
        }
        if (failure != null && cont.isActive) {
            cont.resumeWithException(failure)
        }
    }

    override suspend fun setLocalDescription(sdp: String): Unit = suspendCancellableCoroutine { cont ->
        val observer = object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) = Unit
            override fun onSetSuccess() {
                if (cont.isActive) cont.resume(Unit)
            }
            override fun onCreateFailure(error: String?) = Unit
            override fun onSetFailure(error: String?) {
                if (!cont.isActive) return
                cont.resumeWithException(VoiceException("setLocalDescription failed: ${error ?: "unknown"}"))
            }
        }
        val failure: VoiceException? = synchronized(peerLock) {
            if (closed.get()) {
                VoiceException("PeerConnection is closed")
            } else {
                try {
                    pc.setLocalDescription(observer, SessionDescription(SessionDescription.Type.OFFER, sdp))
                    null
                } catch (e: Exception) {
                    VoiceException("setLocalDescription failed: ${e.message ?: e::class.simpleName}")
                }
            }
        }
        if (failure != null && cont.isActive) {
            cont.resumeWithException(failure)
        }
    }

    override suspend fun setRemoteDescription(sdp: String): Unit = suspendCancellableCoroutine { cont ->
        val observer = object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) = Unit
            override fun onSetSuccess() {
                if (cont.isActive) cont.resume(Unit)
            }
            override fun onCreateFailure(error: String?) = Unit
            override fun onSetFailure(error: String?) {
                if (!cont.isActive) return
                cont.resumeWithException(VoiceException("setRemoteDescription failed: ${error ?: "unknown"}"))
            }
        }
        val failure: VoiceException? = synchronized(peerLock) {
            if (closed.get()) {
                VoiceException("PeerConnection is closed")
            } else {
                try {
                    pc.setRemoteDescription(observer, SessionDescription(SessionDescription.Type.ANSWER, sdp))
                    null
                } catch (e: Exception) {
                    VoiceException("setRemoteDescription failed: ${e.message ?: e::class.simpleName}")
                }
            }
        }
        if (failure != null && cont.isActive) {
            cont.resumeWithException(failure)
        }
    }

    override fun setMicrophoneEnabled(enabled: Boolean) {
        if (closed.get()) return
        userMicrophoneEnabled = enabled
        if (enabled && (focusSuspended || !audioLease.isAcquired)) {
            val granted = audioLease.reacquire()
            if (granted) {
                setFocusSuspended(false)
                return
            } else {
                setFocusSuspended(true)
                if (!closed.get()) {
                    listener?.onAudioFocusSuspendedChanged(true)
                }
                return
            }
        }
        synchronized(peerLock) {
            if (!closed.get() && !focusSuspended) {
                audioTrack?.setEnabled(effectiveMicrophoneEnabled())
            }
        }
    }

    override fun resumeAudioFocus(): Boolean {
        if (closed.get()) return false
        if (!focusSuspended && audioLease.isAcquired && !audioLease.isFocusMuted) {
            return true
        }
        val granted = audioLease.reacquire()
        if (granted) {
            setFocusSuspended(false)
            return true
        }
        setFocusSuspended(true)
        if (!closed.get()) {
            listener?.onAudioFocusSuspendedChanged(true)
        }
        return false
    }

    override fun restartIce() {
        if (closed.get()) return
        synchronized(peerLock) {
            if (closed.get()) return
            try {
                pc.restartIce()
            } catch (_: Exception) {
                // PeerConnection may already be closing.
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        onClosed()
        listener = null
        synchronized(peerLock) {
            for (remoteTrack in remoteAudioTracks) {
                val _ = runCatching { remoteTrack.removeSink(remoteAudioTrackSink) }
            }
            remoteAudioTracks.clear()
            try {
                dataChannel?.close()
            } catch (_: Exception) {}
            dataChannel = null
            audioSender = null
            try {
                audioTrack?.setEnabled(false)
                audioTrack?.dispose()
            } catch (_: Exception) {}
            audioTrack = null
            try {
                audioSource?.dispose()
            } catch (_: Exception) {}
            audioSource = null
            try {
                pc.close()
            } catch (_: Exception) {}
            try {
                pc.dispose()
            } catch (_: Exception) {}
        }
        try {
            audioLease.release()
        } catch (_: Exception) {}
    }
}

private class AndroidDataChannel(
    private val nativeDc: DataChannel,
) : VoiceDataChannel {

    @Volatile override var listener: VoiceDataChannelListener? = null
    private val closed = AtomicBoolean(false)
    private val lock = Any()

    init {
        nativeDc.registerObserver(
            object : DataChannel.Observer {
                override fun onBufferedAmountChange(previousAmount: Long) = Unit
                override fun onStateChange() {
                    val opened = synchronized(lock) {
                        if (closed.get()) {
                            false
                        } else {
                            try {
                                nativeDc.state() == DataChannel.State.OPEN
                            } catch (_: Exception) {
                                false
                            }
                        }
                    }
                    if (opened) {
                        listener?.onOpen()
                    }
                }
                override fun onMessage(buffer: DataChannel.Buffer?) {
                    if (closed.get() || buffer == null || buffer.binary) return
                    val bytes = ByteArray(buffer.data.remaining())
                    buffer.data.get(bytes)
                    listener?.onMessage(String(bytes, Charsets.UTF_8))
                }
            },
        )
    }

    override val isOpen: Boolean
        get() = synchronized(lock) {
            if (closed.get()) return@synchronized false
            try {
                nativeDc.state() == DataChannel.State.OPEN
            } catch (_: Exception) {
                false
            }
        }

    override fun send(text: String): Boolean {
        val bytes = text.toByteArray(Charsets.UTF_8)
        return synchronized(lock) {
            if (closed.get()) return@synchronized false
            try {
                if (nativeDc.state() != DataChannel.State.OPEN) return@synchronized false
                nativeDc.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
            } catch (_: Exception) {
                false
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        listener = null
        synchronized(lock) {
            try {
                nativeDc.unregisterObserver()
            } catch (_: Exception) {}
            try {
                nativeDc.close()
            } catch (_: Exception) {}
            try {
                nativeDc.dispose()
            } catch (_: Exception) {}
        }
    }
}
