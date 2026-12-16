package app.linkpoint.viewer.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.Spatializer
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import app.linkpoint.core.audio.ChannelSpatialState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Live status of Android 12L+/13+ Spatializer and head-tracking earbuds.
 */
data class SpatializerStatus(
    val supportedByOs: Boolean = false,
    val isAvailable: Boolean = false,
    val isEnabled: Boolean = false,
    val isHeadTrackerAvailable: Boolean = false,
    val canSpatializeMultichannel: Boolean = false,
    val userPreferenceEnabled: Boolean = true,
) {
    /**
     * True when the OS spatializer + head-tracking earbuds are ready for multichannel 5.1 audio
     * and the user has enabled Head-Tracked Spatial Audio in Audio Settings.
     */
    val isActive: Boolean
        get() =
            supportedByOs &&
                userPreferenceEnabled &&
                isAvailable &&
                isEnabled &&
                isHeadTrackerAvailable &&
                canSpatializeMultichannel
}

/**
 * Observes Android Spatializer availability, system enablement, and head-tracker connection state.
 */
internal interface SpatializerMonitor {
    val status: StateFlow<SpatializerStatus>

    fun setUserPreferenceEnabled(enabled: Boolean)

    fun setOnActiveChanged(listener: (Boolean) -> Unit)

    fun release()
}

/**
 * No-op [SpatializerMonitor] for pre-API 32 devices and JVM unit tests that test stereo fallback.
 */
internal class UnsupportedSpatializerMonitor(
    initialUserPreferenceEnabled: Boolean = true,
) : SpatializerMonitor {
    private val _status =
        MutableStateFlow(
            SpatializerStatus(
                supportedByOs = false,
                userPreferenceEnabled = initialUserPreferenceEnabled,
            ),
        )
    override val status: StateFlow<SpatializerStatus> = _status.asStateFlow()

    override fun setUserPreferenceEnabled(enabled: Boolean) {
        _status.value = _status.value.copy(userPreferenceEnabled = enabled)
    }

    override fun setOnActiveChanged(listener: (Boolean) -> Unit) = Unit

    override fun release() = Unit
}

/**
 * API 32+ / 33+ implementation backed by [AudioManager.getSpatializer].
 */
@RequiresApi(Build.VERSION_CODES.S_V2)
internal class AndroidSpatializerMonitor(
    context: Context,
    private val callbackExecutor: Executor,
    initialUserPreferenceEnabled: Boolean = true,
    private val onRelease: () -> Unit = {},
) : SpatializerMonitor {
    private val lock = Any()
    private val spatializer: Spatializer? =
        runCatching {
            val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.spatializer
        }.getOrNull()

    private val spatialAttrs: AudioAttributes = SpatialAudioFormats.buildSpatialAudioAttributes()
    private val spatialFormat: AudioFormat = SpatialAudioFormats.buildMultichannelAudioFormat()

    private val _status = MutableStateFlow(readSnapshot(initialUserPreferenceEnabled))
    override val status: StateFlow<SpatializerStatus> = _status.asStateFlow()

    @Volatile private var onActiveChanged: (Boolean) -> Unit = {}
    private var released = false

    private val stateListener =
        object : Spatializer.OnSpatializerStateChangedListener {
            override fun onSpatializerEnabledChanged(
                spat: Spatializer,
                enabled: Boolean,
            ) {
                refresh()
            }

            override fun onSpatializerAvailableChanged(
                spat: Spatializer,
                available: Boolean,
            ) {
                refresh()
            }
        }

    private val headTrackerRegistration: AutoCloseable? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && spatializer != null) {
            HeadTrackerApi33.register(spatializer, callbackExecutor) { refresh() }
        } else {
            null
        }

    init {
        spatializer?.let { spat ->
            val _ =
                runCatching {
                    spat.addOnSpatializerStateChangedListener(callbackExecutor, stateListener)
                }.onFailure { e ->
                    Log.w(TAG, "Could not register Spatializer state listener: ${e.message}")
                }
        }
    }

    override fun setUserPreferenceEnabled(enabled: Boolean) {
        val transition: Boolean? =
            synchronized(lock) {
                if (released) return
                val prev = _status.value
                if (prev.userPreferenceEnabled == enabled) return
                val next = readSnapshot(enabled)
                _status.value = next
                if (prev.isActive != next.isActive) next.isActive else null
            }
        transition?.let { onActiveChanged(it) }
    }

    override fun setOnActiveChanged(listener: (Boolean) -> Unit) {
        onActiveChanged = listener
    }

    private fun refresh() {
        val transition: Boolean? =
            synchronized(lock) {
                if (released) return
                val prev = _status.value
                val next = readSnapshot(prev.userPreferenceEnabled)
                _status.value = next
                if (prev.isActive != next.isActive) next.isActive else null
            }
        transition?.let { onActiveChanged(it) }
    }

    private fun readSnapshot(userPref: Boolean): SpatializerStatus {
        val spat = spatializer ?: return SpatializerStatus(
            supportedByOs = false,
            userPreferenceEnabled = userPref,
        )
        val available = runCatching { spat.isAvailable }.getOrDefault(false)
        val enabled = runCatching { spat.isEnabled }.getOrDefault(false)
        val level =
            runCatching { spat.immersiveAudioLevel }
                .getOrDefault(Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE)
        val headTracker =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                HeadTrackerApi33.isHeadTrackerAvailable(spat)
            } else {
                false
            }
        val canSpatialize =
            level != Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE &&
                runCatching { spat.canBeSpatialized(spatialAttrs, spatialFormat) }.getOrDefault(false)
        return SpatializerStatus(
            supportedByOs = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            isAvailable = available,
            isEnabled = enabled,
            isHeadTrackerAvailable = headTracker,
            canSpatializeMultichannel = canSpatialize,
            userPreferenceEnabled = userPref,
        )
    }

    override fun release() {
        synchronized(lock) {
            if (released) return
            released = true
        }
        spatializer?.let { spat ->
            val _ = runCatching { spat.removeOnSpatializerStateChangedListener(stateListener) }
        }
        val _ = runCatching { headTrackerRegistration?.close() }
        val _ = runCatching { onRelease() }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private object HeadTrackerApi33 {
        fun isHeadTrackerAvailable(spatializer: Spatializer): Boolean = runCatching { spatializer.isHeadTrackerAvailable }.getOrDefault(false)

        fun register(
            spatializer: Spatializer,
            executor: Executor,
            onChanged: () -> Unit,
        ): AutoCloseable? {
            val listener =
                Spatializer.OnHeadTrackerAvailableListener { _, _ ->
                    onChanged()
                }
            val registered =
                runCatching {
                    spatializer.addOnHeadTrackerAvailableListener(executor, listener)
                    true
                }.getOrDefault(false)
            if (!registered) return null
            return AutoCloseable {
                val _ = runCatching { spatializer.removeOnHeadTrackerAvailableListener(listener) }
            }
        }
    }

    private companion object {
        const val TAG = "SpatializerMonitor"
    }
}

/**
 * Shared [AudioAttributes] and [AudioFormat] builders for 5.1 multichannel spatial rendering.
 */
internal object SpatialAudioFormats {
    const val SAMPLE_RATE_HZ = 48_000
    const val CHANNEL_COUNT_5POINT1 = 6

    fun buildSpatialAudioAttributes(): AudioAttributes {
        val builder =
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2) {
            SpatializationAttrApi32.applyAuto(builder)
        }
        return builder.build()
    }

    fun buildMultichannelAudioFormat(): AudioFormat = AudioFormat
        .Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setSampleRate(SAMPLE_RATE_HZ)
        .setChannelMask(AudioFormat.CHANNEL_OUT_5POINT1)
        .build()

    @RequiresApi(Build.VERSION_CODES.S_V2)
    private object SpatializationAttrApi32 {
        fun applyAuto(builder: AudioAttributes.Builder) {
            val _ = builder.setSpatializationBehavior(AudioAttributes.SPATIALIZATION_BEHAVIOR_AUTO)
        }
    }
}

/**
 * Pure-math constant-power 5.1 speaker-ring VBAP panning.
 *
 * Channel layout matches Android [AudioFormat.CHANNEL_OUT_5POINT1]:
 * `[0]=FL (-30°), [1]=FR (+30°), [2]=FC (0°), [3]=LFE, [4]=BL (-120°), [5]=BR (+120°)`.
 */
internal object Spatial51Panning {
    const val CH_FL = 0
    const val CH_FR = 1
    const val CH_FC = 2
    const val CH_LFE = 3
    const val CH_BL = 4
    const val CH_BR = 5
    const val CHANNEL_COUNT = 6

    private const val DEG_TO_RAD = (PI / 180.0).toFloat()
    private const val ANGLE_BL = -120f * DEG_TO_RAD
    private const val ANGLE_FL = -30f * DEG_TO_RAD
    private const val ANGLE_FC = 0f
    private const val ANGLE_FR = 30f * DEG_TO_RAD
    private const val ANGLE_BR = 120f * DEG_TO_RAD
    private const val ANGLE_BL_WRAP = 240f * DEG_TO_RAD
    private const val HALF_PI = (PI / 2.0).toFloat()
    private const val OMNI_GAIN = 0.4472136f // 1 / sqrt(5) for constant-energy omnidirectional blend

    /**
     * Computes 6-channel gains `[FL, FR, FC, LFE, BL, BR]` into [outGains] (length >= 6).
     */
    fun computeGains(
        spatial: ChannelSpatialState,
        outGains: FloatArray,
    ) {
        val gain = spatial.attenuation.coerceIn(0f, 1f)
        if (gain <= 0f) {
            outGains.fill(0f, 0, CHANNEL_COUNT)
            return
        }

        val horiz = hypot(spatial.relativeRight, spatial.relativeForward)
        val directional = FloatArray(CHANNEL_COUNT)
        if (horiz > 1e-4f) {
            val theta = atan2(spatial.relativeRight, spatial.relativeForward) // 0 = front, +right, -left
            when {
                theta >= ANGLE_FL && theta < ANGLE_FC -> {
                    panPair(directional, CH_FL, CH_FC, (theta - ANGLE_FL) / (ANGLE_FC - ANGLE_FL))
                }

                theta >= ANGLE_FC && theta < ANGLE_FR -> {
                    panPair(directional, CH_FC, CH_FR, (theta - ANGLE_FC) / (ANGLE_FR - ANGLE_FC))
                }

                theta >= ANGLE_FR && theta < ANGLE_BR -> {
                    panPair(directional, CH_FR, CH_BR, (theta - ANGLE_FR) / (ANGLE_BR - ANGLE_FR))
                }

                theta >= ANGLE_BL && theta < ANGLE_FL -> {
                    panPair(directional, CH_BL, CH_FL, (theta - ANGLE_BL) / (ANGLE_FL - ANGLE_BL))
                }

                else -> {
                    val wrapped = if (theta < 0f) theta + (2.0 * PI).toFloat() else theta
                    panPair(directional, CH_BR, CH_BL, (wrapped - ANGLE_BR) / (ANGLE_BL_WRAP - ANGLE_BR))
                }
            }
        } else {
            directional[CH_FL] = OMNI_GAIN
            directional[CH_FR] = OMNI_GAIN
            directional[CH_FC] = OMNI_GAIN
            directional[CH_BL] = OMNI_GAIN
            directional[CH_BR] = OMNI_GAIN
        }

        // Pull very close sources (< 1m) smoothly toward omnidirectional so walking through emitters has no jump.
        val dirWeight = min(1f, horiz.coerceAtLeast(0f))
        val omniWeight = 1f - dirWeight
        for (i in 0 until CHANNEL_COUNT) {
            outGains[i] =
                if (i == CH_LFE) {
                    0f
                } else {
                    (directional[i] * dirWeight + OMNI_GAIN * omniWeight) * gain
                }
        }
    }

    private fun panPair(
        out: FloatArray,
        chA: Int,
        chB: Int,
        tRaw: Float,
    ) {
        val t = tRaw.coerceIn(0f, 1f)
        val angle = t * HALF_PI
        out[chA] = cos(angle)
        out[chB] = sin(angle)
    }
}

/**
 * Multichannel spatial audio renderer used by [AndroidSoundBackend] when Android Spatializer is active.
 */
internal interface SpatialAudioEngine {
    val maxVoices: Int

    fun setOnVoiceFinished(listener: (Int) -> Unit)

    fun startVoice(
        channel: Int,
        soundId: UUID,
        oggFile: File,
        loop: Boolean,
        initialSpatial: ChannelSpatialState,
    ): Boolean

    fun updateSpatial(
        channel: Int,
        spatial: ChannelSpatialState,
    )

    fun stopVoice(channel: Int)

    fun stopAllVoices()

    fun clearCache()

    fun trimMemory(aggressive: Boolean)

    fun updateCacheLimits(maxPcmCacheBytes: Long) = Unit

    fun release()
}

/**
 * No-op [SpatialAudioEngine] for pre-API 32 devices or stereo-only unit tests.
 */
internal class NoOpSpatialAudioEngine : SpatialAudioEngine {
    override val maxVoices: Int = 0

    override fun setOnVoiceFinished(listener: (Int) -> Unit) = Unit

    override fun startVoice(
        channel: Int,
        soundId: UUID,
        oggFile: File,
        loop: Boolean,
        initialSpatial: ChannelSpatialState,
    ): Boolean = false

    override fun updateSpatial(
        channel: Int,
        spatial: ChannelSpatialState,
    ) = Unit

    override fun stopVoice(channel: Int) = Unit

    override fun stopAllVoices() = Unit

    override fun clearCache() = Unit

    override fun trimMemory(aggressive: Boolean) = Unit

    override fun release() = Unit
}

/**
 * Decodes staged Second Life `.ogg` Vorbis assets to 48 kHz mono 16-bit PCM and mixes up to
 * [maxVoices] active 3D voices into an Android `CHANNEL_OUT_5POINT1` [AudioTrack] configured with
 * [AudioAttributes.SPATIALIZATION_BEHAVIOR_AUTO] so the OS Spatializer applies head-tracked HRTF.
 */
internal class AndroidSpatialAudioEngine(
    override val maxVoices: Int = DEFAULT_MAX_VOICES,
    maxPcmCacheBytes: Long = DEFAULT_MAX_PCM_CACHE_BYTES,
    private val decodeOgg: (File) -> ShortArray? = ::decodeOggToMono48kPlatform,
    private val enableRenderThread: Boolean = true,
) : SpatialAudioEngine {
    @Volatile
    internal var maxPcmCacheBytesLimit: Long = maxPcmCacheBytes.coerceAtLeast(0L)

    private class ActiveVoice(
        val channel: Int,
        val soundId: UUID,
        val pcm: ShortArray,
        val loop: Boolean,
        var framePos: Int = 0,
        val gains: FloatArray = FloatArray(Spatial51Panning.CHANNEL_COUNT),
    )

    private val lock = Any()
    private val voices = HashMap<Int, ActiveVoice>()
    private val pcmCache = LinkedHashMap<UUID, ShortArray>(16, 0.75f, true)
    private var pcmCacheBytes: Long = 0L
    private var released = false
    private var renderThread: Thread? = null

    @Volatile private var onVoiceFinished: (Int) -> Unit = {}

    override fun setOnVoiceFinished(listener: (Int) -> Unit) {
        onVoiceFinished = listener
    }

    override fun startVoice(
        channel: Int,
        soundId: UUID,
        oggFile: File,
        loop: Boolean,
        initialSpatial: ChannelSpatialState,
    ): Boolean {
        val cached = synchronized(lock) {
            if (released) return false
            pcmCache[soundId]
        }
        val pcm = cached ?: decodeOgg(oggFile) ?: return false
        if (pcm.isEmpty()) return false

        synchronized(lock) {
            if (released) return false
            if (soundId !in pcmCache) {
                putCacheLocked(soundId, pcm)
            }
            if (channel !in voices && voices.size >= maxVoices) {
                return false
            }
            val voice = ActiveVoice(channel = channel, soundId = soundId, pcm = pcm, loop = loop)
            Spatial51Panning.computeGains(initialSpatial, voice.gains)
            voices[channel] = voice
            ensureRenderThreadLocked()
        }
        return true
    }

    override fun updateSpatial(
        channel: Int,
        spatial: ChannelSpatialState,
    ) {
        synchronized(lock) {
            val v = voices[channel] ?: return
            Spatial51Panning.computeGains(spatial, v.gains)
        }
    }

    override fun stopVoice(channel: Int) {
        synchronized(lock) {
            val _ = voices.remove(channel)
        }
    }

    override fun stopAllVoices() {
        synchronized(lock) {
            voices.clear()
        }
    }

    override fun clearCache() {
        synchronized(lock) {
            pcmCache.clear()
            pcmCacheBytes = 0L
        }
    }

    override fun updateCacheLimits(maxPcmCacheBytes: Long) {
        val clamped = maxPcmCacheBytes.coerceAtLeast(0L)
        synchronized(lock) {
            maxPcmCacheBytesLimit = clamped
            if (released || pcmCache.isEmpty() || pcmCacheBytes <= clamped) return
            val busy = HashSet<UUID>(voices.size)
            for (v in voices.values) {
                busy += v.soundId
            }
            val it = pcmCache.entries.iterator()
            while (pcmCacheBytes > clamped && it.hasNext()) {
                val (id, buf) = it.next()
                if (id in busy) continue
                pcmCacheBytes = (pcmCacheBytes - buf.size.toLong() * 2L).coerceAtLeast(0L)
                it.remove()
            }
        }
    }

    override fun trimMemory(aggressive: Boolean) {
        synchronized(lock) {
            if (released || pcmCache.isEmpty()) return
            val busy = HashSet<UUID>(voices.size)
            for (v in voices.values) {
                busy += v.soundId
            }
            val targetBytes = if (aggressive) {
                0L
            } else {
                minOf(pcmCacheBytes / 2L, (maxPcmCacheBytesLimit / 2L).coerceAtLeast(0L))
            }
            val it = pcmCache.entries.iterator()
            while (it.hasNext() && (aggressive || pcmCacheBytes > targetBytes)) {
                val (id, buf) = it.next()
                if (id in busy) continue
                pcmCacheBytes = (pcmCacheBytes - buf.size.toLong() * 2L).coerceAtLeast(0L)
                it.remove()
            }
        }
    }

    internal val cachedPcmCount: Int
        get() = synchronized(lock) { pcmCache.size }

    internal val cachedPcmBytes: Long
        get() = synchronized(lock) { pcmCacheBytes }

    internal fun isPcmCached(soundId: UUID): Boolean = synchronized(lock) { pcmCache.containsKey(soundId) }

    internal val activeVoiceCount: Int
        get() = synchronized(lock) { voices.size }

    override fun release() {
        val threadToJoin: Thread?
        synchronized(lock) {
            if (released) return
            released = true
            voices.clear()
            pcmCache.clear()
            pcmCacheBytes = 0L
            threadToJoin = renderThread
            renderThread = null
        }
        threadToJoin?.interrupt()
    }

    private fun putCacheLocked(
        soundId: UUID,
        pcm: ShortArray,
    ) {
        val bytes = pcm.size.toLong() * 2L
        if (bytes > maxPcmCacheBytesLimit) return
        pcmCache.remove(soundId)?.let { old ->
            pcmCacheBytes = (pcmCacheBytes - old.size.toLong() * 2L).coerceAtLeast(0L)
        }
        val it = pcmCache.entries.iterator()
        while ((pcmCache.size >= MAX_CACHED_SOUNDS || pcmCacheBytes + bytes > maxPcmCacheBytesLimit) && it.hasNext()) {
            val entry = it.next()
            pcmCacheBytes = (pcmCacheBytes - entry.value.size.toLong() * 2L).coerceAtLeast(0L)
            it.remove()
        }
        pcmCache[soundId] = pcm
        pcmCacheBytes += bytes
    }

    private fun ensureRenderThreadLocked() {
        if (!enableRenderThread) return
        if (renderThread?.isAlive == true) return
        val t =
            Thread(
                { runRenderLoop() },
                "Spatial51AudioMixer",
            ).apply {
                isDaemon = true
                priority = Thread.MAX_PRIORITY - 1
            }
        renderThread = t
        t.start()
    }

    private fun runRenderLoop() {
        val track = createSpatialAudioTrack()
        if (track == null) {
            val dropped =
                synchronized(lock) {
                    val ids = voices.keys.toList()
                    voices.clear()
                    renderThread = null
                    ids
                }
            for (ch in dropped) onVoiceFinished(ch)
            return
        }

        val mixFloat = FloatArray(MIX_FRAMES * Spatial51Panning.CHANNEL_COUNT)
        val outPcm = ShortArray(MIX_FRAMES * Spatial51Panning.CHANNEL_COUNT)
        val finished = ArrayList<Int>(4)
        var idleBlocks = 0

        try {
            track.play()
            while (true) {
                finished.clear()
                mixFloat.fill(0f)
                val hasActive: Boolean
                synchronized(lock) {
                    if (released) {
                        return
                    }
                    hasActive = voices.isNotEmpty()
                    if (hasActive) {
                        val iter = voices.entries.iterator()
                        while (iter.hasNext()) {
                            val (ch, v) = iter.next()
                            val g0 = v.gains[0]
                            val g1 = v.gains[1]
                            val g2 = v.gains[2]
                            val g3 = v.gains[3]
                            val g4 = v.gains[4]
                            val g5 = v.gains[5]
                            var pos = v.framePos
                            val len = v.pcm.size
                            var done = false
                            for (f in 0 until MIX_FRAMES) {
                                if (pos >= len) {
                                    if (v.loop) {
                                        pos = 0
                                    } else {
                                        done = true
                                        break
                                    }
                                }
                                val sample = v.pcm[pos++].toFloat()
                                val base = f * Spatial51Panning.CHANNEL_COUNT
                                mixFloat[base] += sample * g0
                                mixFloat[base + 1] += sample * g1
                                mixFloat[base + 2] += sample * g2
                                mixFloat[base + 3] += sample * g3
                                mixFloat[base + 4] += sample * g4
                                mixFloat[base + 5] += sample * g5
                            }
                            v.framePos = pos
                            if (done) {
                                iter.remove()
                                finished += ch
                            }
                        }
                    }
                }

                for (ch in finished) {
                    onVoiceFinished(ch)
                }

                if (!hasActive) {
                    idleBlocks++
                    if (idleBlocks >= IDLE_BLOCKS_BEFORE_SHUTDOWN) {
                        synchronized(lock) {
                            if (voices.isEmpty()) {
                                renderThread = null
                                return
                            }
                        }
                        idleBlocks = 0
                    }
                    outPcm.fill(0)
                } else {
                    idleBlocks = 0
                    for (i in outPcm.indices) {
                        val clamped = mixFloat[i].coerceIn(-32768f, 32767f)
                        outPcm[i] = clamped.roundToInt().toShort()
                    }
                }

                val written = track.write(outPcm, 0, outPcm.size, AudioTrack.WRITE_BLOCKING)
                if (written < 0) {
                    Log.w(TAG, "Spatial AudioTrack write failed ($written); stopping mixer")
                    break
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Exception) {
            Log.w(TAG, "Spatial 5.1 render loop stopped: ${e.message}")
        } finally {
            val _ = runCatching { track.pause() }
            val _ = runCatching { track.flush() }
            val _ = runCatching { track.stop() }
            val _ = runCatching { track.release() }
            synchronized(lock) {
                if (renderThread === Thread.currentThread()) {
                    renderThread = null
                }
            }
        }
    }

    private fun createSpatialAudioTrack(): AudioTrack? = runCatching {
        val attrs = SpatialAudioFormats.buildSpatialAudioAttributes()
        val format = SpatialAudioFormats.buildMultichannelAudioFormat()
        val minBuf =
            AudioTrack.getMinBufferSize(
                SpatialAudioFormats.SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_OUT_5POINT1,
                AudioFormat.ENCODING_PCM_16BIT,
            )
        val frameBytes = Spatial51Panning.CHANNEL_COUNT * 2
        val blockBytes = MIX_FRAMES * frameBytes
        val bufBytes = maxOf(minBuf, blockBytes * 3)
        AudioTrack
            .Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .takeIf { it.state == AudioTrack.STATE_INITIALIZED }
    }.onFailure { e ->
        Log.w(TAG, "Could not create 5.1 spatial AudioTrack: ${e.message}")
    }.getOrNull()

    internal companion object {
        private const val TAG = "SpatialAudioEngine"
        private const val DEFAULT_MAX_VOICES = 8
        private const val MIX_FRAMES = 960 // 20 ms at 48 kHz
        private const val IDLE_BLOCKS_BEFORE_SHUTDOWN = 25 // ~500 ms idle before releasing AudioTrack
        private const val CODEC_TIMEOUT_US = 10_000L
        private const val MAX_CACHED_SOUNDS = 16
        const val DEFAULT_MAX_PCM_CACHE_BYTES = 16L * 1024L * 1024L // 16 MB default standalone decoded PCM budget
        private const val MAX_DECODED_SAMPLES = 48_000 * 35 // SL 30s sound cap + margin

        private fun decodeOggToMono48kPlatform(oggFile: File): ShortArray? {
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            try {
                extractor.setDataSource(oggFile.absolutePath)
                var audioTrackIdx = -1
                var trackFormat: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME)
                    if (mime != null && mime.startsWith("audio/")) {
                        audioTrackIdx = i
                        trackFormat = fmt
                        break
                    }
                }
                if (audioTrackIdx < 0 || trackFormat == null) return null
                val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: return null
                var srcRate =
                    if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    } else {
                        44_100
                    }
                var srcChannels =
                    if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    } else {
                        1
                    }
                extractor.selectTrack(audioTrackIdx)

                val decoder = MediaCodec.createDecoderByType(mime)
                codec = decoder
                decoder.configure(trackFormat, null, null, 0)
                decoder.start()

                val info = MediaCodec.BufferInfo()
                var inputEos = false
                var outputEos = false
                var monoOut = ShortArray(4096)
                var monoCount = 0

                while (!outputEos) {
                    if (!inputEos) {
                        val inIdx = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                        if (inIdx >= 0) {
                            val inBuf = decoder.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                val read = extractor.readSampleData(inBuf, 0)
                                if (read < 0) {
                                    decoder.queueInputBuffer(
                                        inIdx,
                                        0,
                                        0,
                                        0L,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                    )
                                    inputEos = true
                                } else {
                                    decoder.queueInputBuffer(
                                        inIdx,
                                        0,
                                        read,
                                        extractor.sampleTime.coerceAtLeast(0L),
                                        0,
                                    )
                                    val _ = extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = decoder.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = decoder.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                srcRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                srcChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            }
                        }

                        outIdx >= 0 -> {
                            val outBuf = decoder.getOutputBuffer(outIdx)
                            if (outBuf != null && info.size > 0) {
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                val shortBuf = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                val totalShorts = shortBuf.remaining()
                                val frames = totalShorts / srcChannels
                                if (monoCount + frames > MAX_DECODED_SAMPLES) {
                                    decoder.releaseOutputBuffer(outIdx, false)
                                    break
                                }
                                if (monoCount + frames > monoOut.size) {
                                    val nextCap = maxOf(monoOut.size * 2, monoCount + frames)
                                    monoOut = monoOut.copyOf(nextCap)
                                }
                                if (srcChannels == 1) {
                                    shortBuf.get(monoOut, monoCount, frames)
                                    monoCount += frames
                                } else {
                                    for (f in 0 until frames) {
                                        var sum = 0
                                        for (c in 0 until srcChannels) {
                                            sum += shortBuf.get().toInt()
                                        }
                                        monoOut[monoCount++] = (sum / srcChannels).toShort()
                                    }
                                }
                            }
                            val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            decoder.releaseOutputBuffer(outIdx, false)
                            if (eos) outputEos = true
                        }
                    }
                }

                if (monoCount == 0) return null
                val trimmed = monoOut.copyOf(monoCount)
                return resampleMono(trimmed, srcRate, SpatialAudioFormats.SAMPLE_RATE_HZ)
            } catch (e: Exception) {
                Log.w(TAG, "Could not decode Ogg for spatializer (${oggFile.name}): ${e.message}")
                return null
            } finally {
                codec?.let {
                    val _ = runCatching { it.stop() }
                    val _ = runCatching { it.release() }
                }
                val _ = runCatching { extractor.release() }
            }
        }

        private fun resampleMono(
            input: ShortArray,
            srcRate: Int,
            dstRate: Int,
        ): ShortArray {
            if (srcRate <= 0 || srcRate == dstRate || input.size < 2) return input
            val outLen = ((input.size.toLong() * dstRate) / srcRate).toInt().coerceAtLeast(1)
            val out = ShortArray(outLen)
            val step = srcRate.toDouble() / dstRate.toDouble()
            val lastIdx = input.size - 1
            for (i in 0 until outLen) {
                val pos = i * step
                val i0 = pos.toInt().coerceIn(0, lastIdx)
                val i1 = (i0 + 1).coerceAtMost(lastIdx)
                val frac = (pos - i0).toFloat()
                val s = input[i0] * (1f - frac) + input[i1] * frac
                out[i] = s.roundToInt().coerceIn(-32768, 32767).toShort()
            }
            return out
        }
    }
}

internal fun createPlatformSpatializerMonitor(context: Context): SpatializerMonitor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2) {
    val executor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "SpatializerState").apply { isDaemon = true }
        }
    AndroidSpatializerMonitor(
        context = context,
        callbackExecutor = executor,
        onRelease = { executor.shutdown() },
    )
} else {
    UnsupportedSpatializerMonitor()
}

internal fun createPlatformSpatialAudioEngine(
    maxPcmCacheBytes: Long = AndroidSpatialAudioEngine.DEFAULT_MAX_PCM_CACHE_BYTES,
): SpatialAudioEngine = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2) {
    AndroidSpatialAudioEngine(maxPcmCacheBytes = maxPcmCacheBytes)
} else {
    NoOpSpatialAudioEngine()
}
