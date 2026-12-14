package app.linkpoint.viewer.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.SoundPool
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import app.linkpoint.core.audio.BinauralHrtfMixer
import app.linkpoint.core.audio.ChannelSpatialState
import app.linkpoint.core.audio.Listener
import app.linkpoint.core.audio.SoundBackend
import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.audio.SpatialSourcePose
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.max

/**
 * 3D spatial sound backend for Second Life Ogg Vorbis sound assets.
 *
 * Primary path (binaural HRTF engine):
 * - Decodes cached `.ogg` assets to mono 44.1 kHz PCM buffers off-thread on [ioExecutor] with an
 *   in-memory LRU PCM cache (falling back to staged `.ogg` files after `SoundFetcher.trimMemory()`).
 * - Mixes up to 16 simultaneous 3D sources through [BinauralHrtfMixer] (Woodworth-Schlosberg ITD,
 *   Brown-Duda KEMAR head-shadow IIR, pinna elevation/front-back cues, and optional Android 13+
 *   [AndroidHeadTracker] orientation deltas) into a single low-latency stereo [AudioTrack].
 * - Works on all headphones regardless of Android Spatializer support.
 *
 * Fallback path (legacy `SoundPool` + `MediaPlayer`):
 * - Used automatically if `AudioTrack` fails to initialize on a device, or when constructed via the
 *   legacy test constructor with [poolFactory]/[playerFactory].
 *
 * Concurrency & threading contract:
 * - [lock] guards ONLY in-memory state (channel maps, LRU sample/PCM tables, staging sets, release flag).
 * - [onFinished], disk writes (atomic `.tmp` -> `.ogg`), file deletions, PCM decodes, and
 *   `MediaPlayer`/`AudioTrack` teardowns NEVER run inside `synchronized(lock)`.
 * - Callbacks and timers never bind to the Android main looper.
 */
class AndroidSoundBackend private constructor(
    @Volatile private var dir: File,
    private val sounds: SoundFetcher,
    private val poolFactory: (() -> PoolHandle)?,
    private val playerFactory: (() -> PlayerHandle)?,
    private val pcmDecoder: PcmDecoder?,
    private val audioSinkFactory: (() -> StereoAudioSink)?,
    private val headTrackerFactory: (((Float, Float, Float, Float) -> Unit) -> HeadTrackerHandle)?,
    private val callbackScheduler: CallbackScheduler,
    private val ioExecutor: ExecutorService,
    private val shutdownIoExecutorOnRelease: Boolean,
    private val spatializerMonitor: SpatializerMonitor = UnsupportedSpatializerMonitor(),
    private val spatialAudioEngine: SpatialAudioEngine = NoOpSpatialAudioEngine(),
) : SoundBackend {

    internal interface PoolHandle {
        fun setOnLoadCompleteListener(listener: (sampleId: Int, status: Int) -> Unit)
        fun load(path: String): Int
        fun unload(sampleId: Int)
        fun play(sampleId: Int, left: Float, right: Float, loop: Boolean): Int
        fun setVolume(streamId: Int, left: Float, right: Float)
        fun stop(streamId: Int)
        fun release()
    }

    internal interface PlayerHandle {
        fun setDataSource(path: String)
        fun setLooping(loop: Boolean)
        fun setVolume(left: Float, right: Float)
        fun setOnPreparedListener(listener: () -> Unit)
        fun setOnCompletionListener(listener: () -> Unit)
        fun setOnErrorListener(listener: (what: Int, extra: Int) -> Unit)
        fun prepareAsync()
        fun start()
        fun stopResetRelease()
    }

    internal interface CallbackScheduler {
        fun post(action: Runnable)
        fun postDelayed(action: Runnable, delayMs: Long)
        fun removeCallbacks(action: Runnable)
        fun shutdown()
    }

    internal fun interface PcmDecoder {
        fun decode(bytes: ByteArray?, stagedFile: File?): FloatArray?
    }

    internal interface StereoAudioSink {
        val bufferFrames: Int
        fun play()
        fun pauseAndFlush()
        fun write(pcm16Interleaved: ShortArray, offset: Int, count: Int): Int
        fun stopAndRelease()
    }

    internal interface HeadTrackerHandle {
        fun start()
        fun recenter()
        fun stop()
    }

    /** Production constructor: binaural HRTF mixer over a single stereo AudioTrack with optional API 33+ HeadTracker. */
    constructor(
        context: Context,
        sounds: SoundFetcher,
        cacheDir: File = File(context.cacheDir, "sounds"),
    ) : this(
        context = context,
        dir = cacheDir,
        sounds = sounds,
        audioAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build(),
        spatializerMonitor = createPlatformSpatializerMonitor(context),
        spatialAudioEngine = createPlatformSpatialAudioEngine(),
    )

    private constructor(
        context: Context,
        dir: File,
        sounds: SoundFetcher,
        audioAttrs: AudioAttributes,
        spatializerMonitor: SpatializerMonitor,
        spatialAudioEngine: SpatialAudioEngine,
    ) : this(
        dir = dir,
        sounds = sounds,
        poolFactory = {
            AndroidPoolHandle(
                SoundPool.Builder()
                    .setMaxStreams(MAX_STREAMS)
                    .setAudioAttributes(audioAttrs)
                    .build(),
            )
        },
        playerFactory = { AndroidPlayerHandle(audioAttrs) },
        pcmDecoder = PcmDecoder { bytes, stagedFile -> OggVorbisPcmDecoder.decode(bytes, stagedFile) },
        audioSinkFactory = { AndroidAudioTrackSink(audioAttrs) },
        headTrackerFactory = { onDelta -> AndroidHeadTracker(context.applicationContext, onDelta) },
        callbackScheduler = HandlerThreadCallbackScheduler(),
        ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "SoundBackendIO").apply { isDaemon = true }
        },
        shutdownIoExecutorOnRelease = true,
        spatializerMonitor = spatializerMonitor,
        spatialAudioEngine = spatialAudioEngine,
    )

    /** Legacy SoundPool/MediaPlayer constructor retained for fallback, spatializer, & lock-order unit tests. */
    internal constructor(
        dir: File,
        sounds: SoundFetcher,
        poolFactory: () -> PoolHandle,
        playerFactory: () -> PlayerHandle,
        callbackScheduler: CallbackScheduler,
        ioExecutor: ExecutorService,
        shutdownIoExecutorOnRelease: Boolean = true,
        spatializerMonitor: SpatializerMonitor = UnsupportedSpatializerMonitor(),
        spatialAudioEngine: SpatialAudioEngine = NoOpSpatialAudioEngine(),
    ) : this(
        dir = dir,
        sounds = sounds,
        poolFactory = poolFactory,
        playerFactory = playerFactory,
        pcmDecoder = null,
        audioSinkFactory = null,
        headTrackerFactory = null,
        callbackScheduler = callbackScheduler,
        ioExecutor = ioExecutor,
        shutdownIoExecutorOnRelease = shutdownIoExecutorOnRelease,
        spatializerMonitor = spatializerMonitor,
        spatialAudioEngine = spatialAudioEngine,
    )

    /** Binaural HRTF constructor with injectable decoder, AudioTrack sink, and head tracker for unit tests. */
    internal constructor(
        dir: File,
        sounds: SoundFetcher,
        pcmDecoder: PcmDecoder,
        audioSinkFactory: () -> StereoAudioSink,
        headTrackerFactory: ((Float, Float, Float, Float) -> Unit) -> HeadTrackerHandle,
        callbackScheduler: CallbackScheduler,
        ioExecutor: ExecutorService,
        shutdownIoExecutorOnRelease: Boolean = true,
        spatializerMonitor: SpatializerMonitor = UnsupportedSpatializerMonitor(),
        spatialAudioEngine: SpatialAudioEngine = NoOpSpatialAudioEngine(),
    ) : this(
        dir = dir,
        sounds = sounds,
        poolFactory = null,
        playerFactory = null,
        pcmDecoder = pcmDecoder,
        audioSinkFactory = audioSinkFactory,
        headTrackerFactory = headTrackerFactory,
        callbackScheduler = callbackScheduler,
        ioExecutor = ioExecutor,
        shutdownIoExecutorOnRelease = shutdownIoExecutorOnRelease,
        spatializerMonitor = spatializerMonitor,
        spatialAudioEngine = spatialAudioEngine,
    )

    private val lock = Any()
    private val renderWakeLock = ReentrantLock()
    private val renderWakeCondition = renderWakeLock.newCondition()
    private val renderStopped = AtomicBoolean(false)

    @Volatile private var binauralEnabled = pcmDecoder != null && audioSinkFactory != null

    @Volatile private var pool: PoolHandle? = null
    private var released = false

    // ---- Binaural HRTF engine state ----
    private val mixer: BinauralHrtfMixer? = if (binauralEnabled) {
        BinauralHrtfMixer(
            sampleRateHz = BinauralHrtfMixer.SAMPLE_RATE_HZ,
            maxSources = MAX_STREAMS,
        )
    } else {
        null
    }
    private var headTracker: HeadTrackerHandle? = null
    private var renderThread: Thread? = null

    /** Decoded mono 44.1 kHz PCM buffers, LRU ordered. */
    private val pcmCache = LinkedHashMap<UUID, FloatArray>(32, 0.75f, true)
    private var pcmCacheBytes = 0L

    /** Sound IDs currently being decoded to mono PCM on [ioExecutor]. */
    private val decodingPcm = HashSet<UUID>()

    // ---- Legacy SoundPool / MediaPlayer fallback state ----

    /** Short sounds handed to SoundPool, LRU ordered. */
    private val samples = LinkedHashMap<UUID, Int>(32, 0.75f, true)
    private val readySamples = HashSet<Int>()

    /** Short sound IDs currently staging to disk or awaiting SoundPool.load on the callback thread. */
    private val stagingSamples = HashSet<UUID>()

    /** Sample IDs whose load-complete failure fired synchronously before load() returned. */
    private val failedLoadSamples = HashSet<Int>()

    /** Sounds that failed SoundPool load (e.g. exceeded PCM limit) and should route to MediaPlayer. */
    private val longSoundOverrides = HashSet<UUID>()

    private class Chan(
        val id: Int,
        val soundId: UUID,
        val loop: Boolean,
        var left: Float,
        var right: Float,
    ) {
        var pose: SpatialSourcePose? = null
        var binauralActive = false
        var stream = 0
        var finish: Runnable? = null
        var mediaPlayer: PlayerHandle? = null
        var longReserved = false
        var spatialReserved = false
        var spatialActive = false
        var spatialState: ChannelSpatialState? = null
    }

    private class DetachedResources {
        val binauralStops = ArrayList<Int>()
        val finishes = ArrayList<Runnable>()
        val streams = ArrayList<Int>()
        val players = ArrayList<PlayerHandle>()
        val unloads = ArrayList<Int>()
        val deleteSoundIds = ArrayList<UUID>()
        val spatialChannels = ArrayList<Int>()
    }

    private class SpatialStageRequest(
        val channel: Int,
        val chan: Chan,
        val soundId: UUID,
        val bytes: ByteArray?,
    )

    private class BinauralStartRequest(
        val channel: Int,
        val chan: Chan,
        val pcm: FloatArray,
    )

    private class PcmDecodeRequest(
        val soundId: UUID,
        val bytes: ByteArray?,
    )

    private class PoolPlayRequest(
        val channel: Int,
        val chan: Chan,
        val sampleId: Int,
    )

    private class ShortStageRequest(
        val soundId: UUID,
        val bytes: ByteArray?,
    )

    private class LongStageRequest(
        val channel: Int,
        val chan: Chan,
        val soundId: UUID,
        val bytes: ByteArray?,
    )

    private val channels = HashMap<Int, Chan>()

    @Volatile private var lastListener: Listener? = null

    /** Live Android Spatializer and earbud head-tracking status. */
    val spatializerStatus: StateFlow<SpatializerStatus>
        get() = spatializerMonitor.status

    /** Enable or disable head-tracked multichannel spatial audio routing (falls back to stereo when false). */
    fun setSpatialAudioEnabled(enabled: Boolean) {
        spatializerMonitor.setUserPreferenceEnabled(enabled)
    }

    /** Called (on any thread) when a one-shot has finished, so the scene can free the channel. */
    @Volatile var onFinished: (Int) -> Unit = {}

    init {
        spatialAudioEngine.setOnVoiceFinished(::onSpatialVoiceFinished)
        spatializerMonitor.setOnActiveChanged(::onSpatializerActiveChanged)
        if (binauralEnabled && mixer != null) {
            mixer.onChannelFinished = ::onBinauralChannelFinished
            startBinauralEngine()
        } else {
            initLegacySoundPoolAsync()
        }
    }

    private fun startBinauralEngine() {
        val sinkFactory = audioSinkFactory ?: return
        val activeMixer = mixer ?: return
        val sink = runCatching { sinkFactory() }.getOrElse { e ->
            Log.w(TAG, "AudioTrack binaural sink unavailable (${e.message}); falling back to SoundPool/MediaPlayer")
            binauralEnabled = false
            initLegacySoundPoolAsync()
            return
        }

        headTrackerFactory?.let { factory ->
            runCatching {
                val tracker = factory { qx, qy, qz, qw ->
                    activeMixer.setHeadTrackingRotation(qx, qy, qz, qw)
                }
                tracker.start()
                synchronized(lock) {
                    if (released) {
                        tracker.stop()
                    } else {
                        headTracker = tracker
                    }
                }
            }.onFailure { e ->
                Log.w(TAG, "Optional HeadTracker init skipped: ${e.message}")
            }
        }

        val thread = Thread(
            { runBinauralRenderLoop(activeMixer, sink) },
            "BinauralAudioRender",
        ).apply {
            isDaemon = true
        }
        val shouldStart = synchronized(lock) {
            if (released) {
                false
            } else {
                renderThread = thread
                true
            }
        }
        if (shouldStart) {
            thread.start()
        } else {
            val _ = runCatching { sink.stopAndRelease() }
        }
    }

    private fun runBinauralRenderLoop(activeMixer: BinauralHrtfMixer, sink: StereoAudioSink) {
        val _ = runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        val pcm16Scratch = ShortArray(BinauralHrtfMixer.BLOCK_FRAMES * 2)
        var playing = false
        var idleSinceNs = 0L

        try {
            while (!renderStopped.get()) {
                if (activeMixer.activeSourceCount == 0) {
                    if (playing) {
                        val now = System.nanoTime()
                        if (idleSinceNs == 0L) {
                            idleSinceNs = now
                        } else if (now - idleSinceNs >= IDLE_PAUSE_NS) {
                            val _ = runCatching { sink.pauseAndFlush() }
                            playing = false
                            idleSinceNs = 0L
                        }
                    }
                    if (!playing) {
                        renderWakeLock.withLock {
                            if (!renderStopped.get() && activeMixer.activeSourceCount == 0) {
                                val _ = runCatching {
                                    renderWakeCondition.await(IDLE_WAIT_MS, TimeUnit.MILLISECONDS)
                                }
                            }
                        }
                        continue
                    }
                } else {
                    idleSinceNs = 0L
                    if (!playing) {
                        val _ = runCatching { sink.play() }
                        playing = true
                    }
                }

                val _ = activeMixer.renderBlock(pcm16Scratch, BinauralHrtfMixer.BLOCK_FRAMES)
                val written = runCatching {
                    sink.write(pcm16Scratch, 0, pcm16Scratch.size)
                }.getOrDefault(-1)
                if (written < 0 && !renderStopped.get()) {
                    val _ = runCatching { Thread.sleep(10L) }
                }
            }
        } finally {
            val _ = runCatching { sink.stopAndRelease() }
        }
    }

    private fun wakeRenderThread() {
        renderWakeLock.withLock {
            renderWakeCondition.signalAll()
        }
    }

    private fun initLegacySoundPoolAsync() {
        val factory = poolFactory ?: return
        callbackScheduler.post {
            if (synchronized(lock) { released }) return@post
            val created = runCatching { factory() }.getOrElse { e ->
                Log.w(TAG, "Could not initialize SoundPool: ${e.message}")
                return@post
            }
            created.setOnLoadCompleteListener(::onPoolLoadComplete)
            val releaseImmediately = synchronized(lock) {
                if (released) {
                    true
                } else {
                    pool = created
                    false
                }
            }
            if (releaseImmediately) {
                val _ = runCatching { created.release() }
            }
        }
    }

    override fun setListenerPose(listener: Listener) {
        lastListener = listener
        if (binauralEnabled) {
            mixer?.setListenerPose(listener)
        }
    }

    override fun setChannelSpatial(channel: Int, spatial: ChannelSpatialState) {
        val forwardToSpatial =
            synchronized(lock) {
                if (released) return
                val c = channels[channel] ?: return
                c.spatialState = spatial
                c.spatialActive
            }
        if (forwardToSpatial) {
            spatialAudioEngine.updateSpatial(channel, spatial)
        }
    }

    override fun setSourcePose(channel: Int, pose: SpatialSourcePose) {
        if (!binauralEnabled) return
        val updateMixer = synchronized(lock) {
            if (released) return
            val c = channels[channel] ?: return
            c.pose = pose
            c.binauralActive
        }
        if (updateMixer) {
            mixer?.updateSourcePose(channel, pose)
        }
    }

    override fun play(channel: Int, soundId: UUID, loop: Boolean, left: Float, right: Float) {
        if (binauralEnabled && mixer != null) {
            playBinaural(channel, soundId, loop, left, right)
            return
        }
        playLegacy(channel, soundId, loop, left, right)
    }

    private fun playBinaural(channel: Int, soundId: UUID, loop: Boolean, left: Float, right: Float) {
        val detached = DetachedResources()
        var spatialStageRequest: SpatialStageRequest? = null
        var startReq: BinauralStartRequest? = null
        var decodeReq: PcmDecodeRequest? = null
        val useSpatial = spatializerMonitor.status.value.isActive && spatialAudioEngine.maxVoices > 0

        synchronized(lock) {
            if (released) return
            channels[channel]?.let { previous ->
                stopChannelLocked(channel, previous, detached)
            }
            val c = Chan(channel, soundId, loop, left, right)
            channels[channel] = c
            val activeSpatialCount =
                if (useSpatial) {
                    channels.values.count { it.spatialReserved || it.spatialActive }
                } else {
                    0
                }
            if (useSpatial && activeSpatialCount < spatialAudioEngine.maxVoices) {
                c.spatialReserved = true
                spatialStageRequest = SpatialStageRequest(channel, c, soundId, sounds.peek(soundId)?.bytes)
            } else {
                val cachedPcm = pcmCache[soundId]
                if (cachedPcm != null) {
                    c.binauralActive = true
                    startReq = BinauralStartRequest(channel, c, cachedPcm)
                } else if (soundId !in decodingPcm) {
                    decodingPcm += soundId
                    decodeReq = PcmDecodeRequest(soundId, sounds.peek(soundId)?.bytes)
                }
            }
        }

        cleanupDetached(detached)
        spatialStageRequest?.let { scheduleSpatialStage(it) }
        startReq?.let { startBinauralChannelUnlocked(it) }
        decodeReq?.let { schedulePcmDecode(it) }
    }

    private fun startBinauralChannelUnlocked(req: BinauralStartRequest) {
        val activeMixer = mixer ?: return
        val left: Float
        val right: Float
        val pose: SpatialSourcePose?
        synchronized(lock) {
            if (released || channels[req.channel] !== req.chan) return
            left = req.chan.left
            right = req.chan.right
            pose = req.chan.pose
        }
        val started = activeMixer.startSource(
            channel = req.channel,
            pcmMono44k = req.pcm,
            loop = req.chan.loop,
            fallbackLeft = left,
            fallbackRight = right,
            pose = pose,
        )
        if (started) {
            wakeRenderThread()
        } else {
            val finishedChannels = ArrayList<Int>(1)
            val detached = DetachedResources()
            synchronized(lock) {
                finishNowLocked(req.channel, req.chan, finishedChannels, detached)
            }
            cleanupDetached(detached)
            for (ch in finishedChannels) onFinished(ch)
        }
    }

    private fun schedulePcmDecode(req: PcmDecodeRequest) {
        val decoder = pcmDecoder ?: return
        submitIo {
            val shouldContinue = synchronized(lock) {
                !released && req.soundId in decodingPcm
            }
            if (!shouldContinue) return@submitIo

            val diskFile = File(dir, "${req.soundId}.ogg").takeIf { it.isFile && it.length() > 0L }
            val decoded = decoder.decode(req.bytes, diskFile)

            val finishedChannels = ArrayList<Int>(2)
            val detached = DetachedResources()
            val startRequests = ArrayList<BinauralStartRequest>(2)

            synchronized(lock) {
                decodingPcm.remove(req.soundId)
                if (released) return@synchronized
                if (decoded == null || decoded.isEmpty()) {
                    for ((channel, c) in channels.toMap()) {
                        if (c.soundId == req.soundId && !c.binauralActive && !c.spatialActive && !c.spatialReserved) {
                            finishNowLocked(channel, c, finishedChannels, detached)
                        }
                    }
                } else {
                    putPcmLocked(req.soundId, decoded)
                    for ((channel, c) in channels.toMap()) {
                        if (c.soundId == req.soundId && !c.binauralActive && !c.spatialActive && !c.spatialReserved) {
                            c.binauralActive = true
                            startRequests += BinauralStartRequest(channel, c, decoded)
                        }
                    }
                }
            }

            cleanupDetached(detached)
            for (ch in finishedChannels) onFinished(ch)
            for (start in startRequests) startBinauralChannelUnlocked(start)
        }
    }

    private fun putPcmLocked(soundId: UUID, pcm: FloatArray) {
        pcmCache.remove(soundId)?.let { old ->
            pcmCacheBytes = (pcmCacheBytes - old.size * 4L).coerceAtLeast(0L)
        }
        pcmCache[soundId] = pcm
        pcmCacheBytes += pcm.size * 4L

        if (pcmCache.size <= MAX_PCM_ENTRIES && pcmCacheBytes <= MAX_PCM_CACHE_BYTES) return
        val busy = HashSet<UUID>(channels.size + decodingPcm.size)
        for (c in channels.values) busy += c.soundId
        busy.addAll(decodingPcm)
        busy += soundId
        val it = pcmCache.entries.iterator()
        while ((pcmCache.size > MAX_PCM_ENTRIES || pcmCacheBytes > MAX_PCM_CACHE_BYTES) && it.hasNext()) {
            val (id, buf) = it.next()
            if (id in busy) continue
            pcmCacheBytes = (pcmCacheBytes - buf.size * 4L).coerceAtLeast(0L)
            it.remove()
        }
    }

    /**
     * Evict idle decoded PCM buffers under Android memory pressure.
     * Holds [lock], preserves sounds referenced by active [channels] or [decodingPcm],
     * and evicts least-recently-used idle entries down to 50% of current cached bytes on
     * normal trim or all idle entries on aggressive trim.
     */
    fun trimMemory(aggressive: Boolean) {
        synchronized(lock) {
            if (released || pcmCache.isEmpty()) return
            val busy = HashSet<UUID>(channels.size + decodingPcm.size)
            for (c in channels.values) busy += c.soundId
            busy.addAll(decodingPcm)
            val targetBytes = if (aggressive) 0L else pcmCacheBytes / 2L
            val it = pcmCache.entries.iterator()
            while (it.hasNext() && (aggressive || pcmCacheBytes > targetBytes)) {
                val (id, buf) = it.next()
                if (id in busy) continue
                pcmCacheBytes = (pcmCacheBytes - buf.size * 4L).coerceAtLeast(0L)
                it.remove()
            }
        }
    }

    internal val cachedPcmCount: Int
        get() = synchronized(lock) { pcmCache.size }

    internal val cachedPcmBytes: Long
        get() = synchronized(lock) { pcmCacheBytes }

    internal fun isPcmCached(soundId: UUID): Boolean = synchronized(lock) { pcmCache.containsKey(soundId) }

    private fun onBinauralChannelFinished(channel: Int) {
        val finished = synchronized(lock) {
            val c = channels[channel]
            if (c != null && c.binauralActive) {
                channels.remove(channel)
                c.binauralActive = false
                true
            } else {
                false
            }
        }
        if (finished) onFinished(channel)
    }

    private fun playLegacy(channel: Int, soundId: UUID, loop: Boolean, left: Float, right: Float) {
        val finishedChannels = ArrayList<Int>(1)
        val detached = DetachedResources()
        var spatialStageRequest: SpatialStageRequest? = null
        var poolPlayRequest: PoolPlayRequest? = null
        var shortStageRequest: ShortStageRequest? = null
        var longStageRequest: LongStageRequest? = null
        val useSpatial = spatializerMonitor.status.value.isActive && spatialAudioEngine.maxVoices > 0

        synchronized(lock) {
            if (released) return
            channels[channel]?.let { previous ->
                stopChannelLocked(channel, previous, detached)
            }
            val c = Chan(channel, soundId, loop, left, right)
            channels[channel] = c
            val activeSpatialCount =
                if (useSpatial) {
                    channels.values.count { it.spatialReserved || it.spatialActive }
                } else {
                    0
                }
            if (useSpatial && activeSpatialCount < spatialAudioEngine.maxVoices) {
                c.spatialReserved = true
                spatialStageRequest = SpatialStageRequest(channel, c, soundId, sounds.peek(soundId)?.bytes)
            } else if (shouldUseLongPlayerLocked(soundId)) {
                longStageRequest = reserveLongChannelLocked(channel, c, finishedChannels, detached)
            } else {
                val existingSample = samples[soundId]
                if (existingSample != null) {
                    if (existingSample in readySamples) {
                        poolPlayRequest = PoolPlayRequest(channel, c, existingSample)
                    }
                } else if (soundId !in stagingSamples) {
                    stagingSamples += soundId
                    shortStageRequest = ShortStageRequest(soundId, sounds.peek(soundId)?.bytes)
                }
            }
        }

        cleanupDetached(detached)
        for (ch in finishedChannels) onFinished(ch)
        spatialStageRequest?.let { scheduleSpatialStage(it) }
        poolPlayRequest?.let { startPoolChannelUnlocked(it) }
        shortStageRequest?.let { scheduleShortStage(it) }
        longStageRequest?.let { scheduleLongStage(it) }
    }

    override fun setVolume(channel: Int, left: Float, right: Float) {
        var binauralActive = false
        var stream = 0
        var player: PlayerHandle? = null
        synchronized(lock) {
            if (released) return
            val c = channels[channel] ?: return
            c.left = left
            c.right = right
            binauralActive = c.binauralActive
            stream = c.stream
            player = c.mediaPlayer
        }
        if (binauralActive) {
            mixer?.updateStereoFallback(channel, left, right)
        }
        if (stream != 0) {
            pool?.let { activePool -> val _ = runCatching { activePool.setVolume(stream, left, right) } }
        }
        player?.let { mp ->
            val _ = runCatching { mp.setVolume(left, right) }
        }
    }

    override fun stop(channel: Int) {
        val detached = DetachedResources()
        synchronized(lock) {
            val c = channels.remove(channel) ?: return
            stopChannelLocked(channel, c, detached)
        }
        cleanupDetached(detached)
    }

    /**
     * Stop all active channels, unload cached PCM/SoundPool samples, recenter head tracking, and
     * optionally switch the Ogg staging directory (for per-grid isolation) or wipe staged `.ogg` files.
     */
    fun resetForGridSwitch(newDir: File? = null, clearOldDir: Boolean = false) {
        val detached = DetachedResources()
        val unloadedSampleIds: List<Int>
        val activePool: PoolHandle?
        val activeTracker: HeadTrackerHandle?
        val oldDir: File
        synchronized(lock) {
            if (released) return
            oldDir = dir
            if (newDir != null) {
                dir = newDir
            }
            for ((ch, c) in channels) stopChannelLocked(ch, c, detached)
            channels.clear()
            pcmCache.clear()
            pcmCacheBytes = 0L
            decodingPcm.clear()
            unloadedSampleIds = samples.values.toList()
            samples.clear()
            readySamples.clear()
            stagingSamples.clear()
            failedLoadSamples.clear()
            longSoundOverrides.clear()
            activePool = pool
            activeTracker = headTracker
        }

        mixer?.stopAll()
        activeTracker?.recenter()
        cleanupDetached(detached)
        spatialAudioEngine.stopAllVoices()
        spatialAudioEngine.clearCache()
        if (activePool != null && unloadedSampleIds.isNotEmpty()) {
            callbackScheduler.post {
                for (sampleId in unloadedSampleIds) {
                    val _ = runCatching { activePool.unload(sampleId) }
                }
            }
        }
        if (clearOldDir) {
            try {
                ioExecutor.execute {
                    app.linkpoint.core.cache.DiskByteCache.deleteDirectoryContents(oldDir)
                }
            } catch (_: RejectedExecutionException) {
            }
        }
    }

    /** Stop playback, unload cached samples, and delete staged `.ogg` files in the active directory. */
    fun clearStagedSounds() = resetForGridSwitch(newDir = null, clearOldDir = true)

    /** Stops everything and gives all native audio memory back; the backend cannot be used afterwards. */
    fun release() {
        val detached = DetachedResources()
        val activePool: PoolHandle?
        val activeTracker: HeadTrackerHandle?
        val activeRenderThread: Thread?
        synchronized(lock) {
            if (released) return
            released = true
            for ((ch, c) in channels) stopChannelLocked(ch, c, detached)
            channels.clear()
            pcmCache.clear()
            pcmCacheBytes = 0L
            decodingPcm.clear()
            samples.clear()
            readySamples.clear()
            stagingSamples.clear()
            failedLoadSamples.clear()
            longSoundOverrides.clear()
            activePool = pool
            pool = null
            activeTracker = headTracker
            headTracker = null
            activeRenderThread = renderThread
            renderThread = null
        }

        renderStopped.set(true)
        mixer?.stopAll()
        wakeRenderThread()
        activeTracker?.let { val _ = runCatching { it.stop() } }
        activeRenderThread?.let {
            val _ = runCatching { it.join(RENDER_JOIN_TIMEOUT_MS) }
        }

        spatializerMonitor.release()
        spatialAudioEngine.release()
        for (finish in detached.finishes) {
            callbackScheduler.removeCallbacks(finish)
        }
        if (activePool != null) {
            for (stream in detached.streams) {
                val _ = runCatching { activePool.stop(stream) }
            }
        }
        if (detached.players.isNotEmpty()) {
            releasePlayersAsync(detached.players)
        }
        if (activePool != null) {
            callbackScheduler.post {
                val _ = runCatching { activePool.release() }
            }
        }
        callbackScheduler.shutdown()
        if (shutdownIoExecutorOnRelease) {
            ioExecutor.shutdown()
        }
    }

    private fun scheduleSpatialStage(req: SpatialStageRequest) {
        submitIo {
            val initialSpatial: ChannelSpatialState =
                synchronized(lock) {
                    if (released || channels[req.channel] !== req.chan || !req.chan.spatialReserved) {
                        return@submitIo
                    }
                    req.chan.spatialState ?: fallbackSpatialState(req.chan)
                }

            val file = ensureDiskFile(req.soundId, req.bytes)
            if (file == null) {
                val finishedChannels = ArrayList<Int>(1)
                val detached = DetachedResources()
                synchronized(lock) {
                    finishNowLocked(req.channel, req.chan, finishedChannels, detached)
                }
                cleanupDetached(detached)
                for (ch in finishedChannels) onFinished(ch)
                return@submitIo
            }

            val started =
                if (spatializerMonitor.status.value.isActive) {
                    spatialAudioEngine.startVoice(
                        channel = req.channel,
                        soundId = req.soundId,
                        oggFile = file,
                        loop = req.chan.loop,
                        initialSpatial = initialSpatial,
                    )
                } else {
                    false
                }

            if (!started) {
                fallbackToStereoAfterSpatialFailure(req.channel, req.chan)
                return@submitIo
            }

            var stopOrphanSpatial = false
            var latestSpatial: ChannelSpatialState? = null
            synchronized(lock) {
                if (released || channels[req.channel] !== req.chan || !spatializerMonitor.status.value.isActive) {
                    stopOrphanSpatial = true
                } else {
                    req.chan.spatialActive = true
                    latestSpatial = req.chan.spatialState
                }
            }
            if (stopOrphanSpatial) {
                spatialAudioEngine.stopVoice(req.channel)
                if (!synchronized(lock) { released }) {
                    fallbackToStereoAfterSpatialFailure(req.channel, req.chan)
                }
                return@submitIo
            }
            latestSpatial?.let { spatialAudioEngine.updateSpatial(req.channel, it) }
        }
    }

    private fun fallbackToStereoAfterSpatialFailure(
        channel: Int,
        c: Chan,
    ) {
        val finishedChannels = ArrayList<Int>(1)
        val detached = DetachedResources()
        var binauralStartReq: BinauralStartRequest? = null
        var pcmDecodeReq: PcmDecodeRequest? = null
        var poolPlayRequest: PoolPlayRequest? = null
        var shortStageRequest: ShortStageRequest? = null
        var longStageRequest: LongStageRequest? = null

        synchronized(lock) {
            if (released || channels[channel] !== c) return
            c.spatialReserved = false
            c.spatialActive = false
            if (binauralEnabled && mixer != null) {
                val cachedPcm = pcmCache[c.soundId]
                if (cachedPcm != null) {
                    c.binauralActive = true
                    binauralStartReq = BinauralStartRequest(channel, c, cachedPcm)
                } else if (c.soundId !in decodingPcm) {
                    decodingPcm += c.soundId
                    pcmDecodeReq = PcmDecodeRequest(c.soundId, sounds.peek(c.soundId)?.bytes)
                }
            } else if (shouldUseLongPlayerLocked(c.soundId)) {
                longStageRequest = reserveLongChannelLocked(channel, c, finishedChannels, detached)
            } else {
                val existingSample = samples[c.soundId]
                if (existingSample != null) {
                    if (existingSample in readySamples) {
                        poolPlayRequest = PoolPlayRequest(channel, c, existingSample)
                    }
                } else if (c.soundId !in stagingSamples) {
                    stagingSamples += c.soundId
                    shortStageRequest = ShortStageRequest(c.soundId, sounds.peek(c.soundId)?.bytes)
                }
            }
        }

        cleanupDetached(detached)
        for (ch in finishedChannels) onFinished(ch)
        binauralStartReq?.let { startBinauralChannelUnlocked(it) }
        pcmDecodeReq?.let { schedulePcmDecode(it) }
        poolPlayRequest?.let { startPoolChannelUnlocked(it) }
        shortStageRequest?.let { scheduleShortStage(it) }
        longStageRequest?.let { scheduleLongStage(it) }
    }

    private fun onSpatialVoiceFinished(channel: Int) {
        val finished =
            synchronized(lock) {
                val c = channels[channel]
                if (c != null && (c.spatialActive || c.spatialReserved)) {
                    channels.remove(channel)
                    c.spatialActive = false
                    c.spatialReserved = false
                    true
                } else {
                    false
                }
            }
        if (finished) onFinished(channel)
    }

    private fun onSpatializerActiveChanged(active: Boolean) {
        val finishedChannels = ArrayList<Int>()
        val detached = DetachedResources()
        synchronized(lock) {
            if (released) return
            for ((ch, c) in channels.toMap()) {
                val shouldReroute =
                    if (active) {
                        // Promote looping stereo/binaural channels on the next SoundScene tick.
                        c.loop && !c.spatialActive && !c.spatialReserved
                    } else {
                        // Drop spatial channels so SoundScene immediately resumes them on binaural/stereo.
                        c.spatialActive || c.spatialReserved
                    }
                if (shouldReroute) {
                    finishNowLocked(ch, c, finishedChannels, detached)
                }
            }
        }
        cleanupDetached(detached)
        if (!active) {
            spatialAudioEngine.stopAllVoices()
        }
        for (ch in finishedChannels) onFinished(ch)
    }

    private fun fallbackSpatialState(c: Chan): ChannelSpatialState {
        val atten = max(c.left, c.right).coerceIn(0f, 1f)
        val pan =
            if (atten > 1e-4f) {
                ((c.right - c.left) / atten).coerceIn(-1f, 1f)
            } else {
                0f
            }
        return ChannelSpatialState(
            worldPosition = lastListener?.position ?: Vec3.ZERO,
            relativeRight = pan,
            relativeForward = 1f,
            relativeUp = 0f,
            distanceMeters = 1f,
            attenuation = atten,
        )
    }

    private fun Chan.isAwaitingPoolLocked(): Boolean = stream == 0 && !longReserved && mediaPlayer == null && !spatialReserved && !spatialActive && !binauralActive

    private fun stopChannelLocked(channel: Int, c: Chan, detached: DetachedResources) {
        if (c.binauralActive) {
            detached.binauralStops += channel
            c.binauralActive = false
        }
        c.finish?.let {
            detached.finishes += it
            c.finish = null
        }
        if (c.stream != 0) {
            detached.streams += c.stream
            c.stream = 0
        }
        c.mediaPlayer?.let {
            detached.players += it
            c.mediaPlayer = null
        }
        c.longReserved = false
        if (c.spatialReserved || c.spatialActive) {
            detached.spatialChannels += c.id
            c.spatialReserved = false
            c.spatialActive = false
        }
    }

    private fun shouldUseLongPlayerLocked(soundId: UUID): Boolean {
        if (soundId in longSoundOverrides) return true
        val data = sounds.peek(soundId) ?: return false
        val info = data.info
        val estPcmBytes = info.totalSamples * info.channels.coerceAtLeast(1) * 2L
        return info.durationMs > SOUNDPOOL_MAX_DURATION_MS || estPcmBytes > SOUNDPOOL_MAX_PCM_BYTES
    }

    private fun reserveLongChannelLocked(
        channel: Int,
        c: Chan,
        finishedOut: MutableList<Int>,
        detached: DetachedResources,
    ): LongStageRequest? {
        if (c.longReserved || c.mediaPlayer != null) return null
        // Cap concurrent MediaPlayer long-channels (staging + active) to avoid exhausting hardware codecs.
        val activeLongCount = channels.values.count { it.longReserved || it.mediaPlayer != null }
        if (activeLongCount >= MAX_LONG_PLAYERS) {
            finishNowLocked(channel, c, finishedOut, detached)
            return null
        }
        c.longReserved = true
        return LongStageRequest(channel, c, c.soundId, sounds.peek(c.soundId)?.bytes)
    }

    private fun onPoolLoadComplete(sampleId: Int, status: Int) {
        val finishedChannels = ArrayList<Int>(2)
        val detached = DetachedResources()
        val playRequests = ArrayList<PoolPlayRequest>(2)
        val longRequests = ArrayList<LongStageRequest>(2)

        synchronized(lock) {
            if (released) return
            if (status != 0) {
                Log.w(TAG, "SoundPool could not load sample $sampleId (status $status); falling back to MediaPlayer")
                val failedSoundId = samples.entries.firstOrNull { it.value == sampleId }?.key
                if (failedSoundId != null) {
                    samples.remove(failedSoundId)
                    readySamples.remove(sampleId)
                    longSoundOverrides += failedSoundId
                    for ((channel, c) in channels.toMap()) {
                        if (c.isAwaitingPoolLocked() && c.soundId == failedSoundId) {
                            reserveLongChannelLocked(channel, c, finishedChannels, detached)?.let { longRequests += it }
                        }
                    }
                } else {
                    failedLoadSamples += sampleId
                }
            } else {
                readySamples += sampleId
                for ((channel, c) in channels.toMap()) {
                    if (c.isAwaitingPoolLocked() && samples[c.soundId] == sampleId) {
                        playRequests += PoolPlayRequest(channel, c, sampleId)
                    }
                }
            }
        }

        cleanupDetached(detached)
        for (ch in finishedChannels) onFinished(ch)
        for (req in playRequests) startPoolChannelUnlocked(req)
        for (req in longRequests) scheduleLongStage(req)
    }

    private fun startPoolChannelUnlocked(req: PoolPlayRequest) {
        val left: Float
        val right: Float
        synchronized(lock) {
            if (released || channels[req.channel] !== req.chan) return
            if (req.chan.stream != 0 || req.chan.longReserved || req.chan.mediaPlayer != null) return
            left = req.chan.left
            right = req.chan.right
        }

        val activePool = pool
        val stream = if (activePool != null) {
            runCatching { activePool.play(req.sampleId, left, right, req.chan.loop) }.getOrDefault(0)
        } else {
            0
        }

        if (stream == 0) {
            Log.w(TAG, "SoundPool refused to play ${req.chan.soundId}; retrying via MediaPlayer")
            val finishedChannels = ArrayList<Int>(1)
            val detached = DetachedResources()
            var longRequest: LongStageRequest? = null
            synchronized(lock) {
                if (!released && channels[req.channel] === req.chan &&
                    req.chan.stream == 0 && !req.chan.longReserved && req.chan.mediaPlayer == null
                ) {
                    longRequest = reserveLongChannelLocked(req.channel, req.chan, finishedChannels, detached)
                }
            }
            cleanupDetached(detached)
            for (ch in finishedChannels) onFinished(ch)
            longRequest?.let { scheduleLongStage(it) }
            return
        }

        val finishDelayMs = if (!req.chan.loop) {
            (sounds.peek(req.chan.soundId)?.info?.durationMs?.takeIf { it > 0L } ?: 3_000L) + 150L
        } else {
            0L
        }
        val finishRunnable = if (!req.chan.loop) {
            Runnable {
                val finished = synchronized(lock) {
                    if (channels[req.channel] === req.chan) {
                        channels.remove(req.channel)
                        req.chan.finish = null
                        req.chan.stream = 0
                        true
                    } else {
                        false
                    }
                }
                if (finished) onFinished(req.channel)
            }
        } else {
            null
        }

        var stopOrphanStream = false
        var updatedLeft = left
        var updatedRight = right
        var volumeChanged = false
        synchronized(lock) {
            if (released || channels[req.channel] !== req.chan) {
                stopOrphanStream = true
            } else {
                req.chan.stream = stream
                if (req.chan.left != left || req.chan.right != right) {
                    updatedLeft = req.chan.left
                    updatedRight = req.chan.right
                    volumeChanged = true
                }
                if (finishRunnable != null) {
                    req.chan.finish = finishRunnable
                }
            }
        }

        if (stopOrphanStream) {
            activePool?.let { val _ = runCatching { it.stop(stream) } }
            return
        }
        if (volumeChanged) {
            activePool?.let { val _ = runCatching { it.setVolume(stream, updatedLeft, updatedRight) } }
        }
        if (finishRunnable != null) {
            callbackScheduler.postDelayed(finishRunnable, finishDelayMs)
        }
    }

    private fun scheduleShortStage(req: ShortStageRequest) {
        submitIo {
            val shouldContinue = synchronized(lock) {
                !released && req.soundId in stagingSamples
            }
            if (!shouldContinue) return@submitIo

            val file = ensureDiskFile(req.soundId, req.bytes)
            if (file == null) {
                val finishedChannels = ArrayList<Int>(2)
                val detached = DetachedResources()
                synchronized(lock) {
                    stagingSamples.remove(req.soundId)
                    for ((channel, c) in channels.toMap()) {
                        if (c.soundId == req.soundId && c.stream == 0 && !c.longReserved && c.mediaPlayer == null) {
                            finishNowLocked(channel, c, finishedChannels, detached)
                        }
                    }
                }
                cleanupDetached(detached)
                for (ch in finishedChannels) onFinished(ch)
                return@submitIo
            }

            callbackScheduler.post {
                loadStagedSampleOnCallbackThread(req.soundId, file)
            }
        }
    }

    private fun loadStagedSampleOnCallbackThread(soundId: UUID, file: File) {
        val trimDetached = DetachedResources()
        val shouldLoad = synchronized(lock) {
            if (released || soundId !in stagingSamples) {
                false
            } else if (soundId in samples || soundId in longSoundOverrides) {
                stagingSamples.remove(soundId)
                false
            } else {
                trimLocked(trimDetached)
                true
            }
        }
        if (!shouldLoad) return

        // Execute evicted unloads directly on the callback thread before loading the new sample.
        val activePool = pool
        if (activePool != null) {
            for (evictedSample in trimDetached.unloads) {
                val _ = runCatching { activePool.unload(evictedSample) }
            }
        }
        if (trimDetached.deleteSoundIds.isNotEmpty()) {
            scheduleConditionalDeletes(trimDetached.deleteSoundIds)
        }

        val sampleId = if (activePool != null) {
            try {
                activePool.load(file.absolutePath)
            } catch (e: Exception) {
                Log.w(TAG, "Could not load sound $soundId: ${e.message}")
                0
            }
        } else {
            0
        }

        val finishedChannels = ArrayList<Int>(2)
        val detached = DetachedResources()
        val playRequests = ArrayList<PoolPlayRequest>(2)
        val longRequests = ArrayList<LongStageRequest>(2)
        var unloadOrphanSample = 0

        synchronized(lock) {
            stagingSamples.remove(soundId)
            if (released) {
                if (sampleId > 0) unloadOrphanSample = sampleId
            } else if (sampleId <= 0) {
                for ((channel, c) in channels.toMap()) {
                    if (c.soundId == soundId && c.isAwaitingPoolLocked()) {
                        finishNowLocked(channel, c, finishedChannels, detached)
                    }
                }
            } else if (failedLoadSamples.remove(sampleId)) {
                readySamples.remove(sampleId)
                longSoundOverrides += soundId
                for ((channel, c) in channels.toMap()) {
                    if (c.soundId == soundId && c.isAwaitingPoolLocked()) {
                        reserveLongChannelLocked(channel, c, finishedChannels, detached)?.let { longRequests += it }
                    }
                }
            } else {
                samples[soundId] = sampleId
                if (sampleId in readySamples) {
                    for ((channel, c) in channels.toMap()) {
                        if (c.soundId == soundId && c.isAwaitingPoolLocked()) {
                            playRequests += PoolPlayRequest(channel, c, sampleId)
                        }
                    }
                }
            }
        }

        if (unloadOrphanSample > 0) {
            activePool?.let { val _ = runCatching { it.unload(unloadOrphanSample) } }
        }
        cleanupDetached(detached)
        for (ch in finishedChannels) onFinished(ch)
        for (req in playRequests) startPoolChannelUnlocked(req)
        for (req in longRequests) scheduleLongStage(req)
    }

    private fun scheduleLongStage(req: LongStageRequest) {
        submitIo {
            val stillActive = synchronized(lock) {
                !released && channels[req.channel] === req.chan
            }
            if (!stillActive) return@submitIo

            val file = ensureDiskFile(req.soundId, req.bytes)
            if (file == null) {
                val finishedChannels = ArrayList<Int>(1)
                val detached = DetachedResources()
                synchronized(lock) {
                    finishNowLocked(req.channel, req.chan, finishedChannels, detached)
                }
                cleanupDetached(detached)
                for (ch in finishedChannels) onFinished(ch)
                return@submitIo
            }

            callbackScheduler.post {
                startLongPlayerOnCallbackThread(req.channel, req.chan, file)
            }
        }
    }

    private fun startLongPlayerOnCallbackThread(channel: Int, c: Chan, file: File) {
        val factory = playerFactory ?: return
        val left: Float
        val right: Float
        synchronized(lock) {
            if (released || channels[channel] !== c) return
            left = c.left
            right = c.right
        }

        var mp: PlayerHandle? = null
        try {
            val player = factory()
            mp = player
            player.setDataSource(file.absolutePath)
            player.setLooping(c.loop)
            player.setVolume(left, right)
            player.setOnPreparedListener {
                var curLeft = 0f
                var curRight = 0f
                val detached = DetachedResources()
                val shouldStart = synchronized(lock) {
                    if (released || channels[channel] !== c || c.mediaPlayer !== player) {
                        detached.players += player
                        false
                    } else {
                        curLeft = c.left
                        curRight = c.right
                        true
                    }
                }
                if (!shouldStart) {
                    cleanupDetached(detached)
                    return@setOnPreparedListener
                }
                runCatching {
                    player.setVolume(curLeft, curRight)
                    player.start()
                }.onFailure {
                    val finishedChannels = ArrayList<Int>(1)
                    val failDetached = DetachedResources()
                    synchronized(lock) {
                        finishNowLocked(channel, c, finishedChannels, failDetached)
                    }
                    cleanupDetached(failDetached)
                    for (ch in finishedChannels) onFinished(ch)
                }
            }
            player.setOnCompletionListener {
                if (!c.loop) {
                    val finishedChannels = ArrayList<Int>(1)
                    val detached = DetachedResources()
                    synchronized(lock) {
                        finishNowLocked(channel, c, finishedChannels, detached)
                    }
                    cleanupDetached(detached)
                    for (ch in finishedChannels) onFinished(ch)
                }
            }
            player.setOnErrorListener { what, extra ->
                Log.w(TAG, "Long-sound MediaPlayer error $what/$extra for ${c.soundId}")
                val finishedChannels = ArrayList<Int>(1)
                val detached = DetachedResources()
                synchronized(lock) {
                    finishNowLocked(channel, c, finishedChannels, detached)
                }
                cleanupDetached(detached)
                for (ch in finishedChannels) onFinished(ch)
            }

            val attachDetached = DetachedResources()
            val attached = synchronized(lock) {
                if (released || channels[channel] !== c) {
                    attachDetached.players += player
                    false
                } else {
                    c.mediaPlayer = player
                    true
                }
            }
            if (!attached) {
                cleanupDetached(attachDetached)
                return
            }

            player.prepareAsync()
        } catch (e: Exception) {
            Log.w(TAG, "Could not start long sound ${c.soundId}: ${e.message}")
            val finishedChannels = ArrayList<Int>(1)
            val detached = DetachedResources()
            synchronized(lock) {
                if (mp != null && c.mediaPlayer !== mp) {
                    detached.players += mp
                }
                finishNowLocked(channel, c, finishedChannels, detached)
            }
            cleanupDetached(detached)
            for (ch in finishedChannels) onFinished(ch)
        }
    }

    private fun finishNowLocked(
        channel: Int,
        expected: Chan,
        finishedOut: MutableList<Int>,
        detached: DetachedResources,
    ) {
        if (channels[channel] === expected) {
            channels.remove(channel)
            stopChannelLocked(channel, expected, detached)
            finishedOut += channel
        }
    }

    /**
     * Ensures [soundId].ogg exists on disk using atomic `.tmp` -> `.ogg` rename.
     * If [bytes] is null (e.g. after [SoundFetcher.trimMemory]), reuses an existing non-empty `.ogg` file.
     */
    private fun ensureDiskFile(soundId: UUID, bytes: ByteArray?): File? {
        val file = File(dir, "$soundId.ogg")
        return try {
            if (bytes == null) {
                return if (file.isFile && file.length() > 0L) file else null
            }
            if (!dir.exists()) {
                val _ = dir.mkdirs()
            }
            if (file.isFile && file.length() == bytes.size.toLong()) {
                return file
            }
            val tmp = File(dir, "$soundId.${System.nanoTime()}.tmp")
            try {
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(file)) {
                    val _ = file.delete()
                    if (!tmp.renameTo(file)) {
                        val _ = tmp.delete()
                        return null
                    }
                }
                file
            } catch (e: Exception) {
                val _ = tmp.delete()
                throw e
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not cache sound $soundId to disk: ${e.message}")
            null
        }
    }

    /** Keep the number of loaded samples bounded: evict LRU entries that are not playing or staging. */
    private fun trimLocked(detached: DetachedResources) {
        if (samples.size < MAX_SAMPLES) return
        val busy = HashSet<UUID>(channels.size + stagingSamples.size)
        for (c in channels.values) busy += c.soundId
        busy.addAll(stagingSamples)
        val it = samples.entries.iterator()
        while (samples.size >= MAX_SAMPLES && it.hasNext()) {
            val (id, sample) = it.next()
            if (id in busy) continue
            detached.unloads += sample
            readySamples.remove(sample)
            it.remove()
            detached.deleteSoundIds += id
        }
    }

    private fun cleanupDetached(detached: DetachedResources) {
        if (detached.binauralStops.isNotEmpty()) {
            val activeMixer = mixer
            if (activeMixer != null) {
                for (ch in detached.binauralStops) {
                    activeMixer.stopSource(ch)
                }
            }
        }
        for (finish in detached.finishes) {
            callbackScheduler.removeCallbacks(finish)
        }
        if (detached.streams.isNotEmpty()) {
            val activePool = pool
            if (activePool != null) {
                for (stream in detached.streams) {
                    val _ = runCatching { activePool.stop(stream) }
                }
            }
        }
        if (detached.unloads.isNotEmpty()) {
            val unloads = detached.unloads.toList()
            callbackScheduler.post {
                val activePool = pool ?: return@post
                for (sampleId in unloads) {
                    val _ = runCatching { activePool.unload(sampleId) }
                }
            }
        }
        if (detached.players.isNotEmpty()) {
            releasePlayersAsync(detached.players)
        }
        if (detached.spatialChannels.isNotEmpty()) {
            for (ch in detached.spatialChannels) {
                spatialAudioEngine.stopVoice(ch)
            }
        }
        if (detached.deleteSoundIds.isNotEmpty()) {
            scheduleConditionalDeletes(detached.deleteSoundIds)
        }
    }

    private fun releasePlayersAsync(players: List<PlayerHandle>) {
        val snapshot = players.toList()
        submitIo(
            task = {
                for (mp in snapshot) {
                    mp.stopResetRelease()
                }
            },
            onRejected = {
                for (mp in snapshot) {
                    mp.stopResetRelease()
                }
            },
        )
    }

    private fun scheduleConditionalDeletes(soundIds: List<UUID>) {
        val snapshot = soundIds.toList()
        submitIo {
            for (id in snapshot) {
                val canDelete = synchronized(lock) {
                    id !in samples &&
                        id !in stagingSamples &&
                        channels.values.none { it.soundId == id }
                }
                if (canDelete) {
                    val _ = runCatching { File(dir, "$id.ogg").delete() }
                }
            }
        }
    }

    private fun submitIo(onRejected: (() -> Unit)? = null, task: () -> Unit) {
        try {
            ioExecutor.execute(task)
        } catch (_: RejectedExecutionException) {
            onRejected?.invoke()
        }
    }

    private class AndroidAudioTrackSink(audioAttrs: AudioAttributes) : StereoAudioSink {
        private val minBufBytes = AudioTrack.getMinBufferSize(
            BinauralHrtfMixer.SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(TARGET_BUFFER_BYTES)

        private val blockBytes = BinauralHrtfMixer.BLOCK_FRAMES * STEREO_FRAME_BYTES
        private val chosenBytes = ((maxOf(minBufBytes, TARGET_BUFFER_BYTES) + blockBytes - 1) / blockBytes) * blockBytes

        override val bufferFrames: Int = chosenBytes / STEREO_FRAME_BYTES

        private val track = AudioTrack.Builder()
            .setAudioAttributes(audioAttrs)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(BinauralHrtfMixer.SAMPLE_RATE_HZ)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build(),
            )
            .setBufferSizeInBytes(chosenBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()

        init {
            check(track.state == AudioTrack.STATE_INITIALIZED) {
                "AudioTrack failed to initialize (state=${track.state}, bufferBytes=$chosenBytes)"
            }
        }

        override fun play() {
            track.play()
        }

        override fun pauseAndFlush() {
            val _ = runCatching { track.pause() }
            val _ = runCatching { track.flush() }
        }

        override fun write(pcm16Interleaved: ShortArray, offset: Int, count: Int): Int = track.write(pcm16Interleaved, offset, count, AudioTrack.WRITE_BLOCKING)

        override fun stopAndRelease() {
            val _ = runCatching { track.pause() }
            val _ = runCatching { track.flush() }
            val _ = runCatching { track.stop() }
            val _ = runCatching { track.release() }
        }
    }

    private class AndroidPoolHandle(private val delegate: SoundPool) : PoolHandle {
        override fun setOnLoadCompleteListener(listener: (sampleId: Int, status: Int) -> Unit) {
            delegate.setOnLoadCompleteListener { _, sampleId, status -> listener(sampleId, status) }
        }

        override fun load(path: String): Int = delegate.load(path, 1)

        override fun unload(sampleId: Int) {
            delegate.unload(sampleId)
        }

        override fun play(sampleId: Int, left: Float, right: Float, loop: Boolean): Int = delegate.play(sampleId, left, right, 1, if (loop) -1 else 0, 1f)

        override fun setVolume(streamId: Int, left: Float, right: Float) {
            delegate.setVolume(streamId, left, right)
        }

        override fun stop(streamId: Int) {
            delegate.stop(streamId)
        }

        override fun release() {
            delegate.release()
        }
    }

    private class AndroidPlayerHandle(audioAttrs: AudioAttributes) : PlayerHandle {
        private val delegate = MediaPlayer().apply {
            setAudioAttributes(audioAttrs)
        }

        override fun setDataSource(path: String) {
            delegate.setDataSource(path)
        }

        override fun setLooping(loop: Boolean) {
            delegate.isLooping = loop
        }

        override fun setVolume(left: Float, right: Float) {
            delegate.setVolume(left, right)
        }

        override fun setOnPreparedListener(listener: () -> Unit) {
            delegate.setOnPreparedListener { listener() }
        }

        override fun setOnCompletionListener(listener: () -> Unit) {
            delegate.setOnCompletionListener { listener() }
        }

        override fun setOnErrorListener(listener: (what: Int, extra: Int) -> Unit) {
            delegate.setOnErrorListener { _, what, extra ->
                listener(what, extra)
                true
            }
        }

        override fun prepareAsync() {
            delegate.prepareAsync()
        }

        override fun start() {
            delegate.start()
        }

        override fun stopResetRelease() {
            val _ = runCatching { if (delegate.isPlaying) delegate.stop() }
            val _ = runCatching { delegate.reset() }
            val _ = runCatching { delegate.release() }
        }
    }

    private class HandlerThreadCallbackScheduler : CallbackScheduler {
        private val thread = HandlerThread("SoundBackendCallbacks").apply {
            isDaemon = true
            start()
        }
        private val handler = Handler(thread.looper)

        override fun post(action: Runnable) {
            handler.post(action)
        }

        override fun postDelayed(action: Runnable, delayMs: Long) {
            handler.postDelayed(action, delayMs)
        }

        override fun removeCallbacks(action: Runnable) {
            handler.removeCallbacks(action)
        }

        override fun shutdown() {
            thread.quitSafely()
        }
    }

    private companion object {
        const val TAG = "SoundBackend"
        const val MAX_STREAMS = 16
        const val MAX_SAMPLES = 48
        const val MAX_PCM_ENTRIES = 48
        const val MAX_PCM_CACHE_BYTES = 24L * 1024 * 1024
        const val MAX_LONG_PLAYERS = 6
        const val SOUNDPOOL_MAX_DURATION_MS = 4_500L
        const val SOUNDPOOL_MAX_PCM_BYTES = 900_000L

        const val STEREO_FRAME_BYTES = 4 // 2 channels * 16-bit PCM
        const val TARGET_BUFFER_FRAMES = BinauralHrtfMixer.BLOCK_FRAMES * 4 // 1024 frames ~= 23.2 ms (< 50 ms)
        const val TARGET_BUFFER_BYTES = TARGET_BUFFER_FRAMES * STEREO_FRAME_BYTES
        const val IDLE_PAUSE_NS = 200_000_000L
        const val IDLE_WAIT_MS = 50L
        const val RENDER_JOIN_TIMEOUT_MS = 500L
    }
}
