package app.linkpoint.viewer.net

import android.net.TrafficStats
import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Tracks cumulative bytes transferred by this app UID while on a metered network during the
 * current session using Android's standard [TrafficStats] UID counters (no extra permissions).
 */
class MeteredSessionTrafficTracker(
    private val uidBytesProvider: () -> Long? = ::readCurrentUidTotalBytes,
) {
    private val lock = Any()
    private var lastTotalBytes: Long? = null
    private var lastSampledMetered: Boolean = false

    private val _meteredSessionBytes = MutableStateFlow(0L)

    /** Total bytes transferred (RX + TX) while on a metered network in the current session. */
    val meteredSessionBytes: StateFlow<Long> = _meteredSessionBytes.asStateFlow()

    /**
     * Samples current UID traffic counters and attributes any positive delta since the previous
     * sample to [meteredSessionBytes] when the previous interval was metered.
     *
     * Also updates whether subsequent traffic should be attributed to metered usage.
     */
    fun sample(isMeteredNow: Boolean): Long = synchronized(lock) {
        val currentTotal = runCatching { uidBytesProvider() }.getOrNull()?.takeIf { it >= 0L }
        val prevTotal = lastTotalBytes
        if (currentTotal != null) {
            if (prevTotal != null && lastSampledMetered && currentTotal > prevTotal) {
                _meteredSessionBytes.value += (currentTotal - prevTotal)
            }
            lastTotalBytes = currentTotal
        }
        lastSampledMetered = isMeteredNow
        _meteredSessionBytes.value
    }

    /** Resets the session metered byte counter and re-baselines [TrafficStats] to current totals. */
    fun resetSession(isMeteredNow: Boolean) {
        synchronized(lock) {
            lastTotalBytes = runCatching { uidBytesProvider() }.getOrNull()?.takeIf { it >= 0L }
            lastSampledMetered = isMeteredNow
            _meteredSessionBytes.value = 0L
        }
    }

    internal fun recordMeteredBytesForTest(bytes: Long) {
        synchronized(lock) {
            _meteredSessionBytes.value = (_meteredSessionBytes.value + bytes).coerceAtLeast(0L)
        }
    }

    companion object {
        internal fun readCurrentUidTotalBytes(): Long? {
            val uid = Process.myUid()
            val rx = TrafficStats.getUidRxBytes(uid)
            val tx = TrafficStats.getUidTxBytes(uid)
            if (rx == TrafficStats.UNSUPPORTED.toLong() || tx == TrafficStats.UNSUPPORTED.toLong()) {
                return null
            }
            if (rx < 0L || tx < 0L) return null
            return rx + tx
        }
    }
}
