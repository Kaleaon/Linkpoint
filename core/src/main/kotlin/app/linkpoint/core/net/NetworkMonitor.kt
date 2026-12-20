package app.linkpoint.core.net

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Coarse active network transport observed by [NetworkMonitor] for automation triggers. */
enum class NetworkTransport {
    NONE,
    WIFI,
    CELLULAR,
    OTHER,
}

/**
 * Interface and basic implementation for tracking network connectivity state.
 */
interface NetworkMonitor {
    val isOnline: StateFlow<Boolean>
    val isMetered: StateFlow<Boolean>
    val networkGeneration: StateFlow<Long>
    val networkTransport: StateFlow<NetworkTransport>?
        get() = null

    fun setOnlineStatus(online: Boolean)
    fun setMeteredStatus(metered: Boolean) {}
    fun setNetworkTransport(transport: NetworkTransport) {}
    fun notifyNetworkHandover() {}
}

class BasicNetworkMonitor(
    initialOnline: Boolean = true,
    initialMetered: Boolean = false,
    initialTransport: NetworkTransport? = null,
) : NetworkMonitor {
    private val _isOnline = MutableStateFlow(initialOnline)
    override val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _isMetered = MutableStateFlow(initialMetered)
    override val isMetered: StateFlow<Boolean> = _isMetered.asStateFlow()

    private val _networkGeneration = MutableStateFlow(0L)
    override val networkGeneration: StateFlow<Long> = _networkGeneration.asStateFlow()

    private var hasExplicitTransport: Boolean = initialTransport != null
    private val _networkTransport = MutableStateFlow(
        initialTransport ?: deriveTransport(initialOnline, initialMetered),
    )
    override val networkTransport: StateFlow<NetworkTransport> = _networkTransport.asStateFlow()

    override fun setOnlineStatus(online: Boolean) {
        val wasOnline = _isOnline.value
        _isOnline.value = online
        if (!online) {
            _networkTransport.value = NetworkTransport.NONE
        } else if (!hasExplicitTransport || _networkTransport.value == NetworkTransport.NONE) {
            _networkTransport.value = deriveTransport(true, _isMetered.value)
        }
        if (!wasOnline && online) {
            _networkGeneration.value += 1L
        }
    }

    override fun setMeteredStatus(metered: Boolean) {
        _isMetered.value = metered
        if (!hasExplicitTransport) {
            _networkTransport.value = deriveTransport(_isOnline.value, metered)
        }
    }

    override fun setNetworkTransport(transport: NetworkTransport) {
        hasExplicitTransport = true
        _networkTransport.value = transport
    }

    override fun notifyNetworkHandover() {
        _isOnline.value = true
        if (!hasExplicitTransport || _networkTransport.value == NetworkTransport.NONE) {
            _networkTransport.value = deriveTransport(true, _isMetered.value)
        }
        _networkGeneration.value += 1L
    }

    companion object {
        fun deriveTransport(online: Boolean, metered: Boolean): NetworkTransport = when {
            !online -> NetworkTransport.NONE
            metered -> NetworkTransport.CELLULAR
            else -> NetworkTransport.WIFI
        }
    }
}
