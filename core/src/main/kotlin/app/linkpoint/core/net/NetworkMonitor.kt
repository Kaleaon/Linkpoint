package app.linkpoint.core.net

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Interface and basic implementation for tracking network connectivity state.
 */
interface NetworkMonitor {
    val isOnline: StateFlow<Boolean>
    val networkGeneration: StateFlow<Long>
    fun setOnlineStatus(online: Boolean)
    fun notifyNetworkHandover() {}
}

class BasicNetworkMonitor(initialOnline: Boolean = true) : NetworkMonitor {
    private val _isOnline = MutableStateFlow(initialOnline)
    override val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _networkGeneration = MutableStateFlow(0L)
    override val networkGeneration: StateFlow<Long> = _networkGeneration.asStateFlow()

    override fun setOnlineStatus(online: Boolean) {
        val wasOnline = _isOnline.value
        if (!wasOnline && online) {
            _networkGeneration.value += 1L
        }
        _isOnline.value = online
    }

    override fun notifyNetworkHandover() {
        _isOnline.value = true
        _networkGeneration.value += 1L
    }
}
