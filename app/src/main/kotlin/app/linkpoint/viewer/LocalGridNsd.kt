package app.linkpoint.viewer

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import app.linkpoint.core.tools.PairingPayloadCodec
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * A local-network grid discovered via Android [NsdManager] (mDNS / DNS-SD).
 */
data class DiscoveredLanGrid(
    val serviceName: String,
    val host: String,
    val port: Int,
    val loginUrl: String,
    val regionName: String? = null,
    val serviceType: String = LocalGridNsd.SERVICE_TYPE_LINKPOINT,
) {
    val displayName: String
        get() = regionName?.takeIf { it.isNotBlank() } ?: serviceName
}

/**
 * Constants and pure validation helpers for LAN mDNS advertisement and discovery of local grids.
 */
object LocalGridNsd {
    const val SERVICE_TYPE_LINKPOINT = "_linkpoint-grid._tcp."
    const val SERVICE_TYPE_OPENSIM = "_opensim._tcp."
    const val DEFAULT_LOGIN_PATH = "/login"
    const val ATTR_LOGIN_PATH = "loginPath"
    const val ATTR_REGION = "region"
    const val ATTR_PROTOCOL = "protocol"
    const val PROTOCOL_OPENSIM_XMLRPC = "opensim-xmlrpc"

    val DISCOVERY_SERVICE_TYPES: List<String> = listOf(
        SERVICE_TYPE_LINKPOINT,
        SERVICE_TYPE_OPENSIM,
    )

    /**
     * Validates and constructs a [DiscoveredLanGrid] from resolved mDNS service fields.
     *
     * Rejects non-private LAN hosts (such as loopback or public IPs) and invalid ports.
     */
    fun buildDiscoveredGrid(
        serviceName: String,
        serviceType: String,
        hostAddress: String?,
        port: Int,
        attributes: Map<String, ByteArray?> = emptyMap(),
    ): DiscoveredLanGrid? {
        val cleanHost = hostAddress?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!PairingPayloadCodec.isPrivateLanHost(cleanHost)) return null
        if (port !in 1..65535) return null

        val cleanName = serviceName.trim().ifEmpty { "Local Grid" }
        val rawPath = decodeAttribute(attributes[ATTR_LOGIN_PATH])
        val loginPath = sanitizeLoginPath(rawPath)
        val regionName = decodeAttribute(attributes[ATTR_REGION])
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.any(Char::isISOControl) }

        return DiscoveredLanGrid(
            serviceName = cleanName,
            host = cleanHost,
            port = port,
            loginUrl = "http://$cleanHost:$port$loginPath",
            regionName = regionName,
            serviceType = normalizeServiceType(serviceType),
        )
    }

    /**
     * Merges a newly resolved [DiscoveredLanGrid] into [existing], deduplicating by [DiscoveredLanGrid.loginUrl]
     * and preferring `_linkpoint-grid._tcp.` metadata over generic `_opensim._tcp.` entries.
     */
    fun mergeDiscoveredGrid(
        existing: List<DiscoveredLanGrid>,
        candidate: DiscoveredLanGrid,
    ): List<DiscoveredLanGrid> {
        val index = existing.indexOfFirst { it.loginUrl.equals(candidate.loginUrl, ignoreCase = true) }
        if (index < 0) {
            return (existing + candidate).sortedBy { it.displayName.lowercase() }
        }
        val current = existing[index]
        val shouldReplace =
            candidate.serviceType == SERVICE_TYPE_LINKPOINT ||
                current.serviceType != SERVICE_TYPE_LINKPOINT
        if (!shouldReplace) return existing
        val updated = existing.toMutableList()
        updated[index] = candidate
        return updated.sortedBy { it.displayName.lowercase() }
    }

    internal fun sanitizeLoginPath(rawPath: String?): String {
        val trimmed = rawPath?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return DEFAULT_LOGIN_PATH
        }
        return if (trimmed.startsWith('/')) trimmed else "/$trimmed"
    }

    internal fun normalizeServiceType(rawType: String): String {
        val trimmed = rawType.trim()
        return if (trimmed.endsWith('.')) trimmed else "$trimmed."
    }

    internal fun selectPrivateIpv4Host(addresses: List<InetAddress>): String? = addresses
        .filterIsInstance<Inet4Address>()
        .mapNotNull { it.hostAddress?.trim() }
        .firstOrNull { PairingPayloadCodec.isPrivateLanHost(it) }

    private fun decodeAttribute(bytes: ByteArray?): String? {
        if (bytes == null || bytes.isEmpty()) return null
        return runCatching { String(bytes, StandardCharsets.UTF_8) }.getOrNull()
    }
}

/**
 * Registers and unregisters [LocalGridService] on the local network via Android [NsdManager].
 *
 * Advertises both `_linkpoint-grid._tcp.` and `_opensim._tcp.` with non-secret TXT metadata
 * (`loginPath`, `region`, `protocol`). Invite codes and passwords are never placed in mDNS TXT records.
 */
internal class LocalGridNsdAdvertiser(
    private val context: Context,
) {
    private val lock = Any()
    private val activeListeners = mutableListOf<NsdManager.RegistrationListener>()

    fun register(
        serviceName: String,
        port: Int,
        regionName: String,
    ) {
        unregisterAll()
        if (port !in 1..65535) return
        val nsdManager = runCatching {
            context.getSystemService(Context.NSD_SERVICE) as? NsdManager
        }.getOrNull() ?: return

        val cleanServiceName = serviceName.trim().ifEmpty { "Linkpoint Local" }
        val cleanRegion = regionName.trim().ifEmpty { cleanServiceName }

        for (serviceType in LocalGridNsd.DISCOVERY_SERVICE_TYPES) {
            val serviceInfo = NsdServiceInfo().apply {
                this.serviceName = cleanServiceName
                this.serviceType = serviceType
                this.port = port
                setAttribute(LocalGridNsd.ATTR_LOGIN_PATH, LocalGridNsd.DEFAULT_LOGIN_PATH)
                setAttribute(LocalGridNsd.ATTR_REGION, cleanRegion)
                setAttribute(LocalGridNsd.ATTR_PROTOCOL, LocalGridNsd.PROTOCOL_OPENSIM_XMLRPC)
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) {
                    val _ = runCatching {
                        Log.i(TAG, "Registered mDNS service ${info.serviceName} ($serviceType) on port $port")
                    }
                }

                override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                    synchronized(lock) {
                        val _ = activeListeners.remove(this)
                    }
                    val _ = runCatching {
                        Log.w(TAG, "mDNS registration failed for $serviceType (code=$errorCode)")
                    }
                }

                override fun onServiceUnregistered(info: NsdServiceInfo) {
                    synchronized(lock) {
                        val _ = activeListeners.remove(this)
                    }
                }

                override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                    synchronized(lock) {
                        val _ = activeListeners.remove(this)
                    }
                }
            }
            val registered = runCatching {
                synchronized(lock) {
                    val _ = activeListeners.add(listener)
                }
                nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
                true
            }.getOrDefault(false)
            if (!registered) {
                synchronized(lock) {
                    val _ = activeListeners.remove(listener)
                }
            }
        }
    }

    fun unregisterAll() {
        val toUnregister = synchronized(lock) {
            val copy = activeListeners.toList()
            activeListeners.clear()
            copy
        }
        if (toUnregister.isEmpty()) return
        val nsdManager = runCatching {
            context.getSystemService(Context.NSD_SERVICE) as? NsdManager
        }.getOrNull() ?: return
        for (listener in toUnregister) {
            val _ = runCatching { nsdManager.unregisterService(listener) }
        }
    }

    companion object {
        private const val TAG = "LocalGridNsdAdvertiser"
    }
}

/**
 * Abstract discovery client so [app.linkpoint.viewer.ui.AddCustomGridDialog] can bind to real
 * [NsdManager] discovery in production and deterministic fakes in Compose UI tests.
 */
internal interface LanGridDiscoveryClient {
    fun start(
        onGridsChanged: (List<DiscoveredLanGrid>) -> Unit,
        onScanningChanged: (Boolean) -> Unit = {},
    )

    fun stop()
}

/**
 * Thin seam over Android [NsdManager] so [NsdLanGridDiscoveryClient] can be unit-tested
 * deterministically across API 29–33 and API 34+ code paths.
 */
internal interface NsdDiscoveryBackend {
    fun isAvailable(): Boolean

    fun discoverServices(
        serviceType: String,
        listener: NsdManager.DiscoveryListener,
    )

    fun stopServiceDiscovery(listener: NsdManager.DiscoveryListener)

    fun resolveServiceLegacy(
        serviceInfo: NsdServiceInfo,
        listener: NsdManager.ResolveListener,
    )

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun registerServiceInfoCallback(
        serviceInfo: NsdServiceInfo,
        executor: Executor,
        callback: NsdManager.ServiceInfoCallback,
    )

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun unregisterServiceInfoCallback(callback: NsdManager.ServiceInfoCallback)
}

private class SystemNsdDiscoveryBackend(
    private val context: Context,
) : NsdDiscoveryBackend {
    private fun nsdManager(): NsdManager? = runCatching {
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    }.getOrNull()

    override fun isAvailable(): Boolean = nsdManager() != null

    override fun discoverServices(
        serviceType: String,
        listener: NsdManager.DiscoveryListener,
    ) {
        val manager = nsdManager() ?: error("NsdManager unavailable")
        manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    override fun stopServiceDiscovery(listener: NsdManager.DiscoveryListener) {
        val manager = nsdManager() ?: return
        manager.stopServiceDiscovery(listener)
    }

    @Suppress("DEPRECATION")
    override fun resolveServiceLegacy(
        serviceInfo: NsdServiceInfo,
        listener: NsdManager.ResolveListener,
    ) {
        val manager = nsdManager() ?: error("NsdManager unavailable")
        manager.resolveService(serviceInfo, listener)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun registerServiceInfoCallback(
        serviceInfo: NsdServiceInfo,
        executor: Executor,
        callback: NsdManager.ServiceInfoCallback,
    ) {
        val manager = nsdManager() ?: error("NsdManager unavailable")
        manager.registerServiceInfoCallback(serviceInfo, executor, callback)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun unregisterServiceInfoCallback(callback: NsdManager.ServiceInfoCallback) {
        val manager = nsdManager() ?: return
        manager.unregisterServiceInfoCallback(callback)
    }
}

/**
 * Live [NsdManager]-backed LAN grid discovery client for `_linkpoint-grid._tcp.` and `_opensim._tcp.`.
 */
internal class NsdLanGridDiscoveryClient(
    private val backend: NsdDiscoveryBackend,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) : LanGridDiscoveryClient {
    constructor(context: Context) : this(
        backend = SystemNsdDiscoveryBackend(context),
        sdkInt = Build.VERSION.SDK_INT,
    )

    private data class PendingLegacyResolve(
        val key: String,
        val serviceInfo: NsdServiceInfo,
        val retryCount: Int = 0,
    )

    private val lock = Any()
    private val activeDiscoveryListeners = mutableListOf<NsdManager.DiscoveryListener>()
    private val activeServiceInfoCallbacks = mutableMapOf<String, Any>()
    private val pendingLegacyResolves = ArrayDeque<PendingLegacyResolve>()
    private var legacyResolveInFlight = false
    private var activeLegacyResolveKey: String? = null
    private var activeLegacyResolveLost = false
    private var sessionId = 0L
    private var discovered: List<DiscoveredLanGrid> = emptyList()
    private var stopped = false
    private var callbackExecutor: Executor? = null
    private var ownedExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "linkpoint-nsd-discovery").apply { isDaemon = true }
    }

    override fun start(
        onGridsChanged: (List<DiscoveredLanGrid>) -> Unit,
        onScanningChanged: (Boolean) -> Unit,
    ) {
        if (!backend.isAvailable()) {
            onScanningChanged(false)
            return
        }

        val currentSessionId = synchronized(lock) {
            sessionId++
            stopped = false
            discovered = emptyList()
            pendingLegacyResolves.clear()
            legacyResolveInFlight = false
            activeLegacyResolveKey = null
            activeLegacyResolveLost = false
            callbackExecutor = ownedExecutor
            sessionId
        }

        var startedAny = false
        for (serviceType in LocalGridNsd.DISCOVERY_SERVICE_TYPES) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {
                    onScanningChanged(true)
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    val isStopped = synchronized(lock) { stopped || sessionId != currentSessionId }
                    if (isStopped) return
                    resolveDiscoveredService(serviceInfo, onGridsChanged, currentSessionId)
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                    val lostName = serviceInfo.serviceName ?: return
                    val lostType = LocalGridNsd.normalizeServiceType(serviceInfo.serviceType.orEmpty())
                    val lostKey = serviceKey(lostType, lostName)
                    val updated = synchronized(lock) {
                        unregisterServiceCallbackLocked(lostKey)
                        val _ = pendingLegacyResolves.removeAll { it.key == lostKey }
                        if (activeLegacyResolveKey == lostKey) {
                            activeLegacyResolveLost = true
                        }
                        discovered = discovered.filterNot {
                            it.serviceName == lostName && it.serviceType == lostType
                        }
                        discovered
                    }
                    onGridsChanged(updated)
                }

                override fun onDiscoveryStopped(serviceType: String) {
                    val remaining = synchronized(lock) {
                        val _ = activeDiscoveryListeners.remove(this)
                        activeDiscoveryListeners.isNotEmpty()
                    }
                    if (!remaining) {
                        onScanningChanged(false)
                    }
                }

                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    val remaining = synchronized(lock) {
                        val _ = activeDiscoveryListeners.remove(this)
                        activeDiscoveryListeners.isNotEmpty()
                    }
                    val _ = runCatching { backend.stopServiceDiscovery(this) }
                    if (!remaining) {
                        onScanningChanged(false)
                    }
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                    synchronized(lock) {
                        val _ = activeDiscoveryListeners.remove(this)
                    }
                    onScanningChanged(false)
                }
            }

            val ok = runCatching {
                synchronized(lock) {
                    val _ = activeDiscoveryListeners.add(listener)
                }
                backend.discoverServices(serviceType, listener)
                true
            }.getOrDefault(false)
            if (ok) {
                startedAny = true
            } else {
                synchronized(lock) {
                    val _ = activeDiscoveryListeners.remove(listener)
                }
            }
        }
        onScanningChanged(startedAny)
    }

    override fun stop() {
        val listenersToStop: List<NsdManager.DiscoveryListener>
        val callbacksToStop: List<Any>
        synchronized(lock) {
            stopped = true
            sessionId++
            listenersToStop = activeDiscoveryListeners.toList()
            activeDiscoveryListeners.clear()
            callbacksToStop = activeServiceInfoCallbacks.values.toList()
            activeServiceInfoCallbacks.clear()
            pendingLegacyResolves.clear()
            legacyResolveInFlight = false
            activeLegacyResolveKey = null
            activeLegacyResolveLost = false
            callbackExecutor = null
        }
        if (backend.isAvailable()) {
            if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            ) {
                for (cb in callbacksToStop) {
                    unregisterServiceInfoCallbackApi34(cb)
                }
            }
            for (listener in listenersToStop) {
                val _ = runCatching { backend.stopServiceDiscovery(listener) }
            }
        }
        val _ = runCatching { ownedExecutor.shutdownNow() }
    }

    private fun resolveDiscoveredService(
        serviceInfo: NsdServiceInfo,
        onGridsChanged: (List<DiscoveredLanGrid>) -> Unit,
        resolveSessionId: Long,
    ) {
        if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        ) {
            resolveServiceApi34(serviceInfo, onGridsChanged)
        } else {
            resolveServiceLegacy(serviceInfo, onGridsChanged, resolveSessionId)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun resolveServiceApi34(
        serviceInfo: NsdServiceInfo,
        onGridsChanged: (List<DiscoveredLanGrid>) -> Unit,
    ) {
        val executor = synchronized(lock) { callbackExecutor } ?: return
        val key = serviceKey(serviceInfo.serviceType, serviceInfo.serviceName)
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                synchronized(lock) {
                    val _ = activeServiceInfoCallbacks.remove(key)
                }
            }

            override fun onServiceUpdated(updatedInfo: NsdServiceInfo) {
                val host = LocalGridNsd.selectPrivateIpv4Host(updatedInfo.hostAddresses) ?: return
                val grid = LocalGridNsd.buildDiscoveredGrid(
                    serviceName = updatedInfo.serviceName.orEmpty(),
                    serviceType = updatedInfo.serviceType.orEmpty(),
                    hostAddress = host,
                    port = updatedInfo.port,
                    attributes = updatedInfo.attributes,
                ) ?: return
                val snapshot = synchronized(lock) {
                    if (stopped) return
                    discovered = LocalGridNsd.mergeDiscoveredGrid(discovered, grid)
                    discovered
                }
                onGridsChanged(snapshot)
            }

            override fun onServiceLost() {
                val parts = key.split('|', limit = 2)
                val lostType = parts.getOrNull(0).orEmpty()
                val lostName = parts.getOrNull(1).orEmpty()
                val snapshot = synchronized(lock) {
                    if (stopped) return
                    discovered = discovered.filterNot {
                        it.serviceName == lostName && it.serviceType == lostType
                    }
                    discovered
                }
                onGridsChanged(snapshot)
            }

            override fun onServiceInfoCallbackUnregistered() {
                synchronized(lock) {
                    val _ = activeServiceInfoCallbacks.remove(key)
                }
            }
        }
        synchronized(lock) {
            if (stopped) return
            unregisterServiceCallbackLocked(key)
            activeServiceInfoCallbacks[key] = callback
        }
        val _ = runCatching {
            backend.registerServiceInfoCallback(serviceInfo, executor, callback)
        }
    }

    private fun resolveServiceLegacy(
        serviceInfo: NsdServiceInfo,
        onGridsChanged: (List<DiscoveredLanGrid>) -> Unit,
        resolveSessionId: Long,
    ) {
        val key = serviceKey(serviceInfo.serviceType, serviceInfo.serviceName)
        val shouldDrain = synchronized(lock) {
            if (stopped || sessionId != resolveSessionId) {
                return
            }
            val alreadyTracked =
                (activeLegacyResolveKey == key && !activeLegacyResolveLost) ||
                    pendingLegacyResolves.any { it.key == key }
            if (!alreadyTracked) {
                pendingLegacyResolves.addLast(PendingLegacyResolve(key = key, serviceInfo = serviceInfo))
            }
            !legacyResolveInFlight
        }
        if (shouldDrain) {
            drainLegacyResolveQueue(onGridsChanged, resolveSessionId)
        }
    }

    @Suppress("DEPRECATION")
    private fun drainLegacyResolveQueue(
        onGridsChanged: (List<DiscoveredLanGrid>) -> Unit,
        resolveSessionId: Long,
    ) {
        while (true) {
            val next = synchronized(lock) {
                if (stopped || sessionId != resolveSessionId || legacyResolveInFlight) {
                    return
                }
                val entry = pendingLegacyResolves.removeFirstOrNull() ?: return
                legacyResolveInFlight = true
                activeLegacyResolveKey = entry.key
                activeLegacyResolveLost = false
                entry
            }

            val listener = object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    val shouldLogWarning: Boolean
                    val shouldDrain = synchronized(lock) {
                        if (stopped || sessionId != resolveSessionId) {
                            return
                        }
                        val wasLost = activeLegacyResolveLost
                        legacyResolveInFlight = false
                        activeLegacyResolveKey = null
                        activeLegacyResolveLost = false
                        if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE &&
                            !wasLost &&
                            next.retryCount < MAX_LEGACY_ALREADY_ACTIVE_RETRIES
                        ) {
                            if (pendingLegacyResolves.none { it.key == next.key }) {
                                pendingLegacyResolves.addLast(next.copy(retryCount = next.retryCount + 1))
                            }
                            shouldLogWarning = false
                        } else {
                            shouldLogWarning = true
                        }
                        true
                    }
                    if (shouldLogWarning) {
                        val _ = runCatching {
                            Log.w(
                                TAG,
                                "mDNS resolve failed for ${next.key} (code=$errorCode, retries=${next.retryCount})",
                            )
                        }
                    }
                    if (shouldDrain) {
                        drainLegacyResolveQueue(onGridsChanged, resolveSessionId)
                    }
                }

                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    val host = resolved.host?.hostAddress
                    val grid = host?.let {
                        LocalGridNsd.buildDiscoveredGrid(
                            serviceName = resolved.serviceName.orEmpty(),
                            serviceType = resolved.serviceType.orEmpty(),
                            hostAddress = it,
                            port = resolved.port,
                            attributes = resolved.attributes,
                        )
                    }
                    var snapshot: List<DiscoveredLanGrid>? = null
                    val shouldDrain = synchronized(lock) {
                        if (stopped || sessionId != resolveSessionId) {
                            return
                        }
                        val wasLost = activeLegacyResolveLost
                        legacyResolveInFlight = false
                        activeLegacyResolveKey = null
                        activeLegacyResolveLost = false
                        if (!wasLost && grid != null) {
                            discovered = LocalGridNsd.mergeDiscoveredGrid(discovered, grid)
                            snapshot = discovered
                        }
                        true
                    }
                    snapshot?.let(onGridsChanged)
                    if (shouldDrain) {
                        drainLegacyResolveQueue(onGridsChanged, resolveSessionId)
                    }
                }
            }

            val result = runCatching {
                backend.resolveServiceLegacy(next.serviceInfo, listener)
            }
            if (result.isFailure) {
                val _ = runCatching {
                    Log.w(TAG, "mDNS resolveService threw for ${next.key}", result.exceptionOrNull())
                }
                synchronized(lock) {
                    if (stopped || sessionId != resolveSessionId) {
                        return
                    }
                    legacyResolveInFlight = false
                    activeLegacyResolveKey = null
                    activeLegacyResolveLost = false
                }
                continue
            }
            return
        }
    }

    private fun unregisterServiceCallbackLocked(key: String) {
        val existing = activeServiceInfoCallbacks.remove(key) ?: return
        if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        ) {
            unregisterServiceInfoCallbackApi34(existing)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun unregisterServiceInfoCallbackApi34(callback: Any) {
        val typed = callback as? NsdManager.ServiceInfoCallback ?: return
        val _ = runCatching { backend.unregisterServiceInfoCallback(typed) }
    }

    private fun serviceKey(serviceType: String?, serviceName: String?): String = "${LocalGridNsd.normalizeServiceType(serviceType.orEmpty())}|${serviceName.orEmpty()}"

    companion object {
        private const val TAG = "NsdLanGridDiscovery"
        internal const val MAX_LEGACY_ALREADY_ACTIVE_RETRIES = 2
    }
}
