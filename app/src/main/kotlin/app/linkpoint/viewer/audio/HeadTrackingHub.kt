package app.linkpoint.viewer.audio

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList

/** Live status of the shared Android 13+ head-tracking hub. */
data class HeadTrackingStatus(
    val supportedByOs: Boolean = false,
    val sensorAvailable: Boolean = false,
    val active: Boolean = false,
)

/**
 * Shared hub owned by [app.linkpoint.viewer.ViewerHost] that manages a single [AndroidHeadTracker]
 * instance and fans out relative head-orientation delta quaternions `(qx, qy, qz, qw)` to both
 * 3D binaural sound effects ([AndroidSoundBackend]) and WebRTC spatial voice ([SoundController]).
 *
 * Consumer leases are reference-counted by consumer ID so suspending or muting 3D SFX never stops
 * head tracking while spatial voice is still active on a headset.
 */
class HeadTrackingHub internal constructor(
    private val supportedByOs: Boolean,
    private val trackerFactory: (
        onDelta: (qx: Float, qy: Float, qz: Float, qw: Float) -> Unit,
        onSensorActiveChanged: (Boolean) -> Unit,
    ) -> AndroidSoundBackend.HeadTrackerHandle,
) {
    constructor(context: Context) : this(
        supportedByOs = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
        trackerFactory = { onDelta, onSensorActiveChanged ->
            AndroidHeadTracker(
                context = context.applicationContext,
                onDeltaQuaternion = onDelta,
                onSensorActiveChanged = onSensorActiveChanged,
            )
        },
    )

    private val lock = Any()
    private val activeConsumers = LinkedHashSet<String>()
    private val listeners = CopyOnWriteArrayList<(Float, Float, Float, Float) -> Unit>()

    private var tracker: AndroidSoundBackend.HeadTrackerHandle? = null
    private var started = false
    private var released = false
    private var sensorAttached = false

    private val _status = MutableStateFlow(
        HeadTrackingStatus(supportedByOs = supportedByOs),
    )

    /** Live OS support, sensor availability, and active tracking status. */
    val status: StateFlow<HeadTrackingStatus> = _status.asStateFlow()

    @Volatile private var lastQx: Float = 0f

    @Volatile private var lastQy: Float = 0f

    @Volatile private var lastQz: Float = 0f

    @Volatile private var lastQw: Float = 1f

    /** Registers a delta-quaternion listener and immediately seeds it with the latest delta. */
    fun addListener(listener: (qx: Float, qy: Float, qz: Float, qw: Float) -> Unit) {
        if (listener !in listeners) {
            val _ = listeners.add(listener)
        }
        listener(lastQx, lastQy, lastQz, lastQw)
    }

    /** Removes a previously registered delta-quaternion listener. */
    fun removeListener(listener: (qx: Float, qy: Float, qz: Float, qw: Float) -> Unit) {
        val _ = listeners.remove(listener)
    }

    /**
     * Marks [consumerId] (e.g. `"binaural_sfx"` or `"spatial_voice"`) as active or inactive.
     * Starts the single shared tracker on the 0 -> 1 transition and stops it on the 1 -> 0 transition.
     */
    fun setConsumerActive(consumerId: String, active: Boolean) {
        var trackerToStart: AndroidSoundBackend.HeadTrackerHandle? = null
        var trackerToStop: AndroidSoundBackend.HeadTrackerHandle? = null
        synchronized(lock) {
            if (released) return
            if (active) {
                val _ = activeConsumers.add(consumerId)
                if (!started && supportedByOs) {
                    val handle = tracker ?: trackerFactory(::onDelta, ::onSensorActiveChanged).also {
                        tracker = it
                    }
                    started = true
                    trackerToStart = handle
                }
            } else {
                val _ = activeConsumers.remove(consumerId)
                if (started && activeConsumers.isEmpty()) {
                    started = false
                    sensorAttached = false
                    trackerToStop = tracker
                }
            }
            publishStatusLocked()
        }
        trackerToStart?.let { handle ->
            val _ = runCatching { handle.start() }
        }
        trackerToStop?.let { handle ->
            val _ = runCatching { handle.stop() }
            onDelta(0f, 0f, 0f, 1f)
        }
    }

    /** Re-zeros the reference head orientation so the current pose becomes forward `(0, 0, 0, 1)`. */
    fun recenter() {
        val handle = synchronized(lock) {
            if (released || !started) null else tracker
        }
        handle?.let { val _ = runCatching { it.recenter() } }
        onDelta(0f, 0f, 0f, 1f)
    }

    /** Stops the shared head tracker and clears all consumers and listeners. */
    fun release() {
        val handle = synchronized(lock) {
            if (released) return
            released = true
            activeConsumers.clear()
            started = false
            sensorAttached = false
            publishStatusLocked()
            val t = tracker
            tracker = null
            t
        }
        handle?.let { val _ = runCatching { it.stop() } }
        listeners.clear()
        lastQx = 0f
        lastQy = 0f
        lastQz = 0f
        lastQw = 1f
    }

    /**
     * Returns an [AndroidSoundBackend.HeadTrackerHandle] adapter backed by this hub so
     * [AndroidSoundBackend] shares the single tracker without stopping spatial voice when SFX suspends.
     */
    internal fun asSoundBackendHandle(
        consumerId: String = CONSUMER_BINAURAL_SFX,
        onDelta: (qx: Float, qy: Float, qz: Float, qw: Float) -> Unit,
    ): AndroidSoundBackend.HeadTrackerHandle = object : AndroidSoundBackend.HeadTrackerHandle {
        override fun start() {
            addListener(onDelta)
            setConsumerActive(consumerId, true)
        }

        override fun recenter() {
            this@HeadTrackingHub.recenter()
        }

        override fun stop() {
            setConsumerActive(consumerId, false)
            removeListener(onDelta)
            onDelta(0f, 0f, 0f, 1f)
        }
    }

    private fun onDelta(qx: Float, qy: Float, qz: Float, qw: Float) {
        lastQx = qx
        lastQy = qy
        lastQz = qz
        lastQw = qw
        for (listener in listeners) {
            listener(qx, qy, qz, qw)
        }
    }

    private fun onSensorActiveChanged(attached: Boolean) {
        synchronized(lock) {
            if (released) return
            sensorAttached = attached
            publishStatusLocked()
        }
    }

    private fun publishStatusLocked() {
        _status.value = HeadTrackingStatus(
            supportedByOs = supportedByOs,
            sensorAvailable = sensorAttached,
            active = started && sensorAttached,
        )
    }

    companion object {
        const val CONSUMER_BINAURAL_SFX = "binaural_sfx"
        const val CONSUMER_SPATIAL_VOICE = "spatial_voice"
    }
}
