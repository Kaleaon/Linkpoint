package app.linkpoint.viewer.net

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import app.linkpoint.core.net.NetworkMonitor
import app.linkpoint.core.net.NetworkTransport
import kotlinx.coroutines.flow.StateFlow

/**
 * Bridges Android [ConnectivityManager] default-network callbacks into Linkpoint's
 * [NetworkMonitor] so offline queueing, interface handoff detection (Wi-Fi <-> cellular),
 * and automatic reconnect recovery/bug-report flushes react in real time. Requires only normal
 * install-time `ACCESS_NETWORK_STATE`.
 */
class AndroidConnectivityObserver internal constructor(
    private val connectivityAccess: ConnectivityAccess?,
    private val networkMonitor: NetworkMonitor,
    private val registrar: NetworkCallbackRegistrar?,
    private val capabilityReader: (NetworkCapabilities, Int) -> Boolean = { caps, cap -> caps.hasCapability(cap) },
    private val transportReader: (NetworkCapabilities, Int) -> Boolean = { caps, transport -> caps.hasTransport(transport) },
    private val dozeStateAccess: DozeStateAccess? = null,
    private val dozeReceiverRegistrar: DozeReceiverRegistrar? = null,
    private val sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT },
) {
    internal constructor(
        cm: ConnectivityManager?,
        networkMonitor: NetworkMonitor,
        registrar: NetworkCallbackRegistrar?,
    ) : this(
        connectivityAccess = cm?.let(::SystemConnectivityAccess),
        networkMonitor = networkMonitor,
        registrar = registrar,
    )

    constructor(
        context: Context?,
        networkMonitor: NetworkMonitor,
    ) : this(
        connectivityAccess = runCatching {
            context?.getSystemService(ConnectivityManager::class.java)?.let(::SystemConnectivityAccess)
        }.getOrNull(),
        networkMonitor = networkMonitor,
        registrar = null,
        dozeStateAccess = runCatching {
            context?.getSystemService(PowerManager::class.java)?.let(::SystemDozeStateAccess)
        }.getOrNull(),
        dozeReceiverRegistrar = context?.applicationContext?.let(::SystemDozeReceiverRegistrar),
    )

    internal interface DozeStateAccess {
        fun isDeviceIdleMode(): Boolean
        fun isDeviceLightIdleMode(): Boolean
    }

    private class SystemDozeStateAccess(
        private val pm: PowerManager,
    ) : DozeStateAccess {
        override fun isDeviceIdleMode(): Boolean = pm.isDeviceIdleMode

        override fun isDeviceLightIdleMode(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.isDeviceLightIdleMode
        } else {
            false
        }
    }

    internal interface DozeReceiverRegistrar {
        fun register(receiver: BroadcastReceiver, actions: List<String>)
        fun unregister(receiver: BroadcastReceiver)
    }

    private class SystemDozeReceiverRegistrar(
        private val appContext: Context,
    ) : DozeReceiverRegistrar {
        override fun register(receiver: BroadcastReceiver, actions: List<String>) {
            val filter = IntentFilter().apply {
                for (action in actions) {
                    addAction(action)
                }
            }
            val _ = ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }

        override fun unregister(receiver: BroadcastReceiver) {
            appContext.unregisterReceiver(receiver)
        }
    }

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

    @Volatile private var _isDozeReceiverRegistered: Boolean = false

    /** Optional callback invoked whenever the device exits deep or light Android Doze. */
    @Volatile var onDozeExit: (() -> Unit)? = null

    /** True while the [ConnectivityManager.NetworkCallback] is actively registered. */
    val isRegistered: Boolean get() = _isRegistered

    /** True while the runtime Doze-exit [BroadcastReceiver] is actively registered. */
    internal val isDozeReceiverRegistered: Boolean get() = _isDozeReceiverRegistered

    internal val dozeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            onDozeBroadcast(intent?.action)
        }
    }

    internal fun dozeIntentActions(): List<String> = buildList {
        add(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        if (sdkIntProvider() >= Build.VERSION_CODES.TIRAMISU) {
            add(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    PowerManager.ACTION_DEVICE_LIGHT_IDLE_MODE_CHANGED
                } else {
                    ACTION_DEVICE_LIGHT_IDLE_MODE_CHANGED
                },
            )
        }
    }

    internal fun onDozeBroadcast(action: String?) {
        val exitedDoze = when (action) {
            PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED ->
                dozeStateAccess?.let { !it.isDeviceIdleMode() } ?: true

            ACTION_DEVICE_LIGHT_IDLE_MODE_CHANGED ->
                sdkIntProvider() >= Build.VERSION_CODES.TIRAMISU &&
                    (dozeStateAccess?.let { !it.isDeviceLightIdleMode() } ?: true)

            else -> false
        }
        if (!exitedDoze) return
        val _ = runCatching { Log.i(TAG, "Doze exit detected (action=$action); refreshing network and triggering recovery") }
        refreshNow()
        onDozeExit?.invoke()
    }

    /** Monotonic handover / connectivity-restoration counter backed by [NetworkMonitor.networkGeneration]. */
    val handoverCount: StateFlow<Long> get() = networkMonitor.networkGeneration

    /** Reactive metered-network indicator backed by [NetworkMonitor.isMetered]. */
    val isMetered: StateFlow<Boolean> get() = networkMonitor.isMetered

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

    /**
     * Evaluates whether [capabilities] represent a metered network connection (i.e. lacking
     * [NetworkCapabilities.NET_CAPABILITY_NOT_METERED]). Returns `false` when [capabilities] is `null`.
     */
    internal fun isNetworkCapabilitiesMetered(capabilities: NetworkCapabilities?): Boolean {
        if (capabilities == null) return false
        return !capabilityReader(capabilities, NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /**
     * Resolves the active [NetworkTransport] from [capabilities] when [online] is `true`.
     */
    internal fun resolveNetworkTransport(capabilities: NetworkCapabilities?, online: Boolean): NetworkTransport {
        if (!online || capabilities == null) return NetworkTransport.NONE
        return when {
            transportReader(capabilities, NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WIFI
            transportReader(capabilities, NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
            else -> NetworkTransport.OTHER
        }
    }

    internal val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // Rely on the immediately following onCapabilitiesChanged callback for authoritative
            // validated capabilities instead of querying ConnectivityManager synchronously.
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            val ready = isNetworkCapabilitiesReady(networkCapabilities)
            val metered = ready && isNetworkCapabilitiesMetered(networkCapabilities)
            val transport = resolveNetworkTransport(networkCapabilities, ready)
            onNetworkSnapshot(
                network.networkHandle,
                online = ready,
                forceOffline = true,
                metered = metered,
                transport = transport,
            )
        }

        override fun onLost(network: Network) {
            onNetworkSnapshot(network.networkHandle, online = false, metered = false, transport = NetworkTransport.NONE)
        }

        override fun onUnavailable() {
            synchronized(handleLock) {
                activeNetworkHandle = null
                networkMonitor.setOnlineStatus(false)
                networkMonitor.setMeteredStatus(false)
                networkMonitor.setNetworkTransport(NetworkTransport.NONE)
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
        metered: Boolean? = null,
        transport: NetworkTransport? = null,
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
                    networkMonitor.setMeteredStatus(false)
                    networkMonitor.setNetworkTransport(NetworkTransport.NONE)
                }
            }
            return
        }
        val (wasOnline, switchedInterface, generation) = synchronized(handleLock) {
            val prevOnline = networkMonitor.isOnline.value
            val prev = activeNetworkHandle
            if (networkHandle != null) activeNetworkHandle = networkHandle
            val switched = prev != null && networkHandle != null && prev != networkHandle
            if (metered != null) {
                networkMonitor.setMeteredStatus(metered)
            }
            if (transport != null) {
                networkMonitor.setNetworkTransport(transport)
            }
            if (switched) {
                networkMonitor.notifyNetworkHandover()
            } else {
                networkMonitor.setOnlineStatus(true)
            }
            Triple(prevOnline, switched, networkMonitor.networkGeneration.value)
        }
        if (switchedInterface || !wasOnline) {
            val _ = runCatching {
                Log.i(TAG, "Network ready (handover=$switchedInterface, metered=${networkMonitor.isMetered.value}, gen=$generation)")
            }
        }
    }

    /** Registers the default [ConnectivityManager.NetworkCallback] and Doze-exit receiver if not already registered. */
    fun start() {
        synchronized(registrationLock) {
            registerDozeReceiverLocked()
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

    /** Unregisters the [ConnectivityManager.NetworkCallback] and Doze-exit receiver if currently registered. */
    fun stop() {
        synchronized(registrationLock) {
            unregisterDozeReceiverLocked()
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

    private fun registerDozeReceiverLocked() {
        if (_isDozeReceiverRegistered) return
        val reg = dozeReceiverRegistrar ?: return
        runCatching {
            reg.register(dozeReceiver, dozeIntentActions())
            _isDozeReceiverRegistered = true
        }.onFailure { t ->
            val _ = runCatching { Log.w(TAG, "Unable to register Doze-exit receiver", t) }
        }
    }

    private fun unregisterDozeReceiverLocked() {
        if (!_isDozeReceiverRegistered) return
        _isDozeReceiverRegistered = false
        val reg = dozeReceiverRegistrar ?: return
        runCatching {
            reg.unregister(dozeReceiver)
        }.onFailure { t ->
            val _ = runCatching { Log.w(TAG, "Unable to unregister Doze-exit receiver", t) }
        }
    }

    fun refreshNow() {
        val access = connectivityAccess ?: return
        val snapshotResult = runCatching {
            val active = access.activeNetwork() ?: return@runCatching NetworkSnapshot(null, false, false, NetworkTransport.NONE)
            val caps = access.getNetworkCapabilities(active)
                ?: return@runCatching NetworkSnapshot(active.networkHandle, false, false, NetworkTransport.NONE)
            val ready = isNetworkCapabilitiesReady(caps)
            val metered = ready && isNetworkCapabilitiesMetered(caps)
            val transport = resolveNetworkTransport(caps, ready)
            NetworkSnapshot(active.networkHandle, ready, metered, transport)
        }
        snapshotResult.fold(
            onSuccess = { snapshot ->
                onNetworkSnapshot(
                    snapshot.handle,
                    online = snapshot.ready,
                    forceOffline = true,
                    metered = snapshot.metered,
                    transport = snapshot.transport,
                )
            },
            onFailure = { t ->
                val _ = runCatching { Log.w(TAG, "Failed to refresh network connectivity state", t) }
                onNetworkSnapshot(
                    networkHandle = null,
                    online = false,
                    forceOffline = true,
                    metered = false,
                    transport = NetworkTransport.NONE,
                )
            },
        )
    }

    private data class NetworkSnapshot(
        val handle: Long?,
        val ready: Boolean,
        val metered: Boolean,
        val transport: NetworkTransport,
    )

    companion object {
        private const val TAG = "ConnectivityObserver"

        /** String value of `PowerManager.ACTION_DEVICE_LIGHT_IDLE_MODE_CHANGED` (API 33+) for API-safe matching. */
        internal const val ACTION_DEVICE_LIGHT_IDLE_MODE_CHANGED =
            "android.os.action.DEVICE_LIGHT_IDLE_MODE_CHANGED"
    }
}
