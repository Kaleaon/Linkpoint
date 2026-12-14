package app.linkpoint.viewer.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import app.linkpoint.core.net.BasicNetworkMonitor
import kotlinx.coroutines.flow.StateFlow

/**
 * Bridges Android [ConnectivityManager] default-network callbacks into Linkpoint's
 * [BasicNetworkMonitor] so offline queueing, interface handoff detection (Wi-Fi <-> cellular),
 * and automatic reconnect recovery/bug-report flushes react in real time. Requires only normal
 * install-time `ACCESS_NETWORK_STATE`.
 */
class AndroidConnectivityObserver internal constructor(
    private val connectivityAccess: ConnectivityAccess?,
    private val networkMonitor: BasicNetworkMonitor,
    private val registrar: NetworkCallbackRegistrar?,
    private val capabilityReader: (NetworkCapabilities, Int) -> Boolean = { caps, cap -> caps.hasCapability(cap) },
) {
    internal constructor(
        cm: ConnectivityManager?,
        networkMonitor: BasicNetworkMonitor,
        registrar: NetworkCallbackRegistrar?,
    ) : this(
        connectivityAccess = cm?.let(::SystemConnectivityAccess),
        networkMonitor = networkMonitor,
        registrar = registrar,
    )

    constructor(
        context: Context?,
        networkMonitor: BasicNetworkMonitor,
    ) : this(
        cm = runCatching {
            context?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        }.getOrNull(),
        networkMonitor = networkMonitor,
        registrar = null,
    )

    internal interface ConnectivityAccess {
        fun registerDefaultNetworkCallback(callback: ConnectivityManager.NetworkCallback)
        fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback)
        fun activeNetwork(): Network?
        fun getNetworkCapabilities(network: Network): NetworkCapabilities?
    }

    private class SystemConnectivityAccess(
        private val cm: ConnectivityManager,
    ) : ConnectivityAccess {
        override fun registerDefaultNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
            cm.registerDefaultNetworkCallback(callback)
        }

        override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
            cm.unregisterNetworkCallback(callback)
        }

        override fun activeNetwork(): Network? = cm.activeNetwork

        override fun getNetworkCapabilities(network: Network): NetworkCapabilities? = cm.getNetworkCapabilities(network)
    }

    internal interface NetworkCallbackRegistrar {
        fun register(callback: ConnectivityManager.NetworkCallback)
        fun unregister(callback: ConnectivityManager.NetworkCallback)
    }

    private val handleLock = Any()
    private val registrationLock = Any()

    @Volatile private var activeNetworkHandle: Long? = null

    @Volatile private var _isRegistered: Boolean = false

    /** True while the [ConnectivityManager.NetworkCallback] is actively registered. */
    val isRegistered: Boolean get() = _isRegistered

    /** Monotonic handover / connectivity-restoration counter backed by [BasicNetworkMonitor.networkGeneration]. */
    val handoverCount: StateFlow<Long> get() = networkMonitor.networkGeneration

    /**
     * Evaluates whether [capabilities] represent a validated, non-captive internet connection.
     * Requires [NetworkCapabilities.NET_CAPABILITY_INTERNET], [NetworkCapabilities.NET_CAPABILITY_VALIDATED],
     * and the absence of [NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL].
     */
    internal fun isNetworkCapabilitiesReady(capabilities: NetworkCapabilities?): Boolean {
        if (capabilities == null) return false
        return capabilityReader(capabilities, NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilityReader(capabilities, NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            !capabilityReader(capabilities, NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
    }

    internal val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // Rely on the immediately following onCapabilitiesChanged callback for authoritative
            // validated capabilities instead of querying ConnectivityManager synchronously.
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            val ready = isNetworkCapabilitiesReady(networkCapabilities)
            onNetworkSnapshot(network.networkHandle, online = ready, forceOffline = true)
        }

        override fun onLost(network: Network) {
            onNetworkSnapshot(network.networkHandle, online = false)
        }

        override fun onUnavailable() {
            synchronized(handleLock) {
                activeNetworkHandle = null
                networkMonitor.setOnlineStatus(false)
            }
        }
    }

    /**
     * Pure state transition helper used by [ConnectivityManager.NetworkCallback] and JVM unit tests.
     * Detects seamless interface handoffs (different [networkHandle] while [online] remains `true`)
     * as well as offline-to-online restorations and increments [handoverCount].
     */
    internal fun onNetworkSnapshot(
        networkHandle: Long?,
        online: Boolean,
        forceOffline: Boolean = false,
    ) {
        if (!online) {
            synchronized(handleLock) {
                val matchesActive =
                    forceOffline ||
                        networkHandle == null ||
                        activeNetworkHandle == null ||
                        activeNetworkHandle == networkHandle
                if (matchesActive) {
                    activeNetworkHandle = null
                    networkMonitor.setOnlineStatus(false)
                }
            }
            return
        }
        val (wasOnline, switchedInterface, generation) = synchronized(handleLock) {
            val prevOnline = networkMonitor.isOnline.value
            val prev = activeNetworkHandle
            if (networkHandle != null) activeNetworkHandle = networkHandle
            val switched = prev != null && networkHandle != null && prev != networkHandle
            if (switched) {
                networkMonitor.notifyNetworkHandover()
            } else {
                networkMonitor.setOnlineStatus(true)
            }
            Triple(prevOnline, switched, networkMonitor.networkGeneration.value)
        }
        if (switchedInterface || !wasOnline) {
            val _ = runCatching {
                Log.i(TAG, "Network ready (handover=$switchedInterface, gen=$generation)")
            }
        }
    }

    /** Registers the default [ConnectivityManager.NetworkCallback] if not already registered. */
    fun start() {
        synchronized(registrationLock) {
            if (_isRegistered) return
            val reg = registrar
            if (reg != null) {
                runCatching {
                    reg.register(callback)
                    _isRegistered = true
                }.onFailure { t ->
                    val _ = runCatching { Log.w(TAG, "Unable to register default network callback", t) }
                }
                return
            }
            val access = connectivityAccess ?: return
            refreshNow()
            runCatching {
                access.registerDefaultNetworkCallback(callback)
                _isRegistered = true
            }.onFailure { t ->
                val _ = runCatching { Log.w(TAG, "Unable to register default network callback", t) }
            }
        }
    }

    /** Unregisters the [ConnectivityManager.NetworkCallback] if currently registered. */
    fun stop() {
        synchronized(registrationLock) {
            if (!_isRegistered) return
            _isRegistered = false
            val reg = registrar
            if (reg != null) {
                val _ = runCatching { reg.unregister(callback) }
                return
            }
            val access = connectivityAccess ?: return
            runCatching {
                access.unregisterNetworkCallback(callback)
            }.onFailure { t ->
                val _ = runCatching { Log.w(TAG, "Unable to unregister default network callback", t) }
            }
        }
    }

    fun refreshNow() {
        val access = connectivityAccess ?: return
        val snapshotResult = runCatching {
            val active = access.activeNetwork() ?: return@runCatching (null to false)
            val caps = access.getNetworkCapabilities(active) ?: return@runCatching (active.networkHandle to false)
            active.networkHandle to isNetworkCapabilitiesReady(caps)
        }
        snapshotResult.fold(
            onSuccess = { (handle, ready) ->
                onNetworkSnapshot(handle, online = ready, forceOffline = true)
            },
            onFailure = { t ->
                val _ = runCatching { Log.w(TAG, "Failed to refresh network connectivity state", t) }
                onNetworkSnapshot(networkHandle = null, online = false, forceOffline = true)
            },
        )
    }

    companion object {
        private const val TAG = "ConnectivityObserver"
    }
}
