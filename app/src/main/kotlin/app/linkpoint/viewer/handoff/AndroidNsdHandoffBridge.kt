package app.linkpoint.viewer.handoff

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Android [NsdManager]-backed service advertiser for [LocalHandoffSourceServer].
 */
class AndroidNsdHandoffAdvertiser(
    context: Context,
) : LocalHandoffServiceAdvertiser {
    private val nsdManager: NsdManager? = context.applicationContext.getSystemService(NsdManager::class.java)
    private val lock = Any()
    private var activeListener: NsdManager.RegistrationListener? = null

    override fun register(serviceName: String, serviceType: String, port: Int) {
        val manager = nsdManager ?: return
        unregister()
        val info = NsdServiceInfo().apply {
            this.serviceName = serviceName
            this.serviceType = serviceType
            this.port = port
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) = Unit

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                synchronized(lock) {
                    if (activeListener === this) {
                        activeListener = null
                    }
                }
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        synchronized(lock) {
            activeListener = listener
        }
        val registered = runCatching {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            true
        }.getOrDefault(false)
        if (!registered) {
            synchronized(lock) {
                if (activeListener === listener) {
                    activeListener = null
                }
            }
        }
    }

    override fun unregister() {
        val manager = nsdManager ?: return
        val listener = synchronized(lock) {
            val current = activeListener
            activeListener = null
            current
        } ?: return
        val _ = runCatching { manager.unregisterService(listener) }
    }
}

/**
 * Android [NsdManager]-backed service discoverer for [LocalHandoffCoordinator].
 */
class AndroidNsdHandoffDiscoverer(
    context: Context,
) : LocalHandoffServiceDiscoverer {
    private val nsdManager: NsdManager? = context.applicationContext.getSystemService(NsdManager::class.java)
    private val directExecutor = Executor { command -> command.run() }

    override suspend fun discover(
        serviceType: String,
        serviceName: String,
        timeoutMs: Long,
    ): ResolvedLocalHandoffEndpoint? {
        val manager = nsdManager ?: return null
        return withTimeoutOrNull(timeoutMs) {
            discoverOnce(manager, serviceType, serviceName)
        }
    }

    private suspend fun discoverOnce(
        manager: NsdManager,
        serviceType: String,
        targetServiceName: String,
    ): ResolvedLocalHandoffEndpoint? = suspendCancellableCoroutine { cont ->
        val stateLock = Any()
        val finished = AtomicBoolean(false)
        val resolving = AtomicBoolean(false)
        var serviceInfoCallback: NsdManager.ServiceInfoCallback? = null
        var discoveryListener: NsdManager.DiscoveryListener? = null

        fun cleanup() {
            val cbToUnregister: NsdManager.ServiceInfoCallback?
            val listenerToStop: NsdManager.DiscoveryListener?
            synchronized(stateLock) {
                cbToUnregister = serviceInfoCallback
                serviceInfoCallback = null
                listenerToStop = discoveryListener
                discoveryListener = null
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                cbToUnregister?.let { cb ->
                    val _ = runCatching { manager.unregisterServiceInfoCallback(cb) }
                }
            }
            listenerToStop?.let { listener ->
                val _ = runCatching { manager.stopServiceDiscovery(listener) }
            }
        }

        fun finish(result: ResolvedLocalHandoffEndpoint?) {
            if (finished.compareAndSet(false, true)) {
                cleanup()
                if (cont.isActive) {
                    cont.resume(result)
                }
            }
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (finished.get()) return
                val foundName = serviceInfo.serviceName?.trim().orEmpty()
                if (!foundName.equals(targetServiceName, ignoreCase = true)) return
                if (!resolving.compareAndSet(false, true)) return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val cb = object : NsdManager.ServiceInfoCallback {
                        override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                            finish(null)
                        }

                        override fun onServiceUpdated(updatedInfo: NsdServiceInfo) {
                            val address = pickBestAddress(updatedInfo.hostAddresses)
                            val port = updatedInfo.port
                            if (address != null && port > 0) {
                                finish(ResolvedLocalHandoffEndpoint(address, port))
                            }
                        }

                        override fun onServiceLost() {
                            finish(null)
                        }

                        override fun onServiceInfoCallbackUnregistered() = Unit
                    }
                    val shouldRegister = synchronized(stateLock) {
                        if (finished.get()) {
                            false
                        } else {
                            serviceInfoCallback = cb
                            true
                        }
                    }
                    if (!shouldRegister) return
                    val started = runCatching {
                        manager.registerServiceInfoCallback(serviceInfo, directExecutor, cb)
                        true
                    }.getOrDefault(false)
                    if (!started) {
                        synchronized(stateLock) {
                            if (serviceInfoCallback === cb) {
                                serviceInfoCallback = null
                            }
                        }
                        finish(null)
                    } else if (finished.get()) {
                        synchronized(stateLock) {
                            if (serviceInfoCallback === cb) {
                                serviceInfoCallback = null
                            }
                        }
                        val _ = runCatching { manager.unregisterServiceInfoCallback(cb) }
                    }
                } else {
                    if (synchronized(stateLock) { finished.get() }) return

                    @Suppress("DEPRECATION")
                    val resolveListener = object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                            finish(null)
                        }

                        override fun onServiceResolved(resolvedInfo: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = resolvedInfo.host
                            val port = resolvedInfo.port
                            if (host != null && port > 0) {
                                finish(ResolvedLocalHandoffEndpoint(host, port))
                            } else {
                                finish(null)
                            }
                        }
                    }

                    @Suppress("DEPRECATION")
                    val started = runCatching {
                        manager.resolveService(serviceInfo, resolveListener)
                        true
                    }.getOrDefault(false)
                    if (!started) {
                        finish(null)
                    }
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                finish(null)
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                finish(null)
            }
        }

        cont.invokeOnCancellation {
            if (finished.compareAndSet(false, true)) {
                cleanup()
            }
        }
        val shouldStartDiscovery = synchronized(stateLock) {
            if (finished.get()) {
                false
            } else {
                discoveryListener = listener
                true
            }
        }
        if (!shouldStartDiscovery) return@suspendCancellableCoroutine
        val started = runCatching {
            manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
            true
        }.getOrDefault(false)
        if (!started) {
            synchronized(stateLock) {
                if (discoveryListener === listener) {
                    discoveryListener = null
                }
            }
            finish(null)
        } else if (finished.get()) {
            synchronized(stateLock) {
                if (discoveryListener === listener) {
                    discoveryListener = null
                }
            }
            val _ = runCatching { manager.stopServiceDiscovery(listener) }
        }
    }

    private fun pickBestAddress(addresses: List<InetAddress>): InetAddress? {
        val nonLoopback = addresses.filterNot { it.isLoopbackAddress }
        return nonLoopback.firstOrNull { it is Inet4Address }
            ?: nonLoopback.firstOrNull()
            ?: addresses.firstOrNull()
    }
}
