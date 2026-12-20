package app.linkpoint.viewer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import app.linkpoint.core.sim.LocalGridAccountInfo
import app.linkpoint.core.sim.LocalGridAccountStore
import app.linkpoint.core.sim.LocalGridOarCodec
import app.linkpoint.core.sim.LocalGridServer
import app.linkpoint.core.sim.LocalScenePrim
import app.linkpoint.core.sim.OarExportResult
import app.linkpoint.core.sim.OarImportResult
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

sealed interface LocalGridStatus {
    data object Stopped : LocalGridStatus
    data object Starting : LocalGridStatus
    data class Hosting(val loginUrl: String, val shareable: Boolean, val inviteCode: String?) : LocalGridStatus
    data class Failed(val message: String) : LocalGridStatus

    /**
     * Explicit, reflection-free wire status label for MCP JSON payloads so status values remain
     * stable across refactors.
     */
    val wireName: String
        get() = when (this) {
            Stopped -> "Stopped"
            Starting -> "Starting"
            is Hosting -> "Hosting"
            is Failed -> "Failed"
        }
}

object LocalGridRuntime {
    private val mutableStatus = MutableStateFlow<LocalGridStatus>(LocalGridStatus.Stopped)
    val status: StateFlow<LocalGridStatus> = mutableStatus

    @Volatile private var secret: String? = null

    @Volatile private var activeServer: LocalGridServer? = null

    internal fun activeSecret(): String? = secret

    internal fun update(status: LocalGridStatus, secret: String? = null, server: LocalGridServer? = null) {
        this.secret = if (status is LocalGridStatus.Hosting) secret else null
        this.activeServer = if (status is LocalGridStatus.Hosting) server else null
        mutableStatus.value = status
    }

    fun residentsFile(filesDir: File): File = File(filesDir, "local-grid/residents.properties")

    fun listAccounts(filesDir: File): List<LocalGridAccountInfo> = activeServer?.listAccounts() ?: LocalGridAccountStore.listAccounts(residentsFile(filesDir))

    fun createAccount(
        filesDir: File,
        firstName: String,
        lastName: String,
        password: String? = null,
    ): LocalGridAccountInfo {
        val running = activeServer
        return if (running != null) {
            running.createAccount(firstName, lastName, password)
        } else {
            LocalGridAccountStore.createAccount(residentsFile(filesDir), firstName, lastName, password)
        }
    }

    fun resetPassword(
        filesDir: File,
        firstName: String,
        lastName: String,
        newPassword: String,
    ): LocalGridAccountInfo {
        val running = activeServer
        return if (running != null) {
            running.resetPassword(firstName, lastName, newPassword)
        } else {
            LocalGridAccountStore.resetPassword(residentsFile(filesDir), firstName, lastName, newPassword)
        }
    }

    fun sceneObjects(): List<LocalScenePrim> = activeServer?.sceneObjectsSnapshot().orEmpty()

    fun exportOar(output: OutputStream): OarExportResult {
        val running = activeServer
        return if (running != null) {
            running.exportOar(output)
        } else {
            LocalGridOarCodec.exportOar(
                regionName = LocalGridServer.REGION_NAME,
                prims = emptyList(),
                output = output,
            )
        }
    }

    fun importOar(input: InputStream): OarImportResult {
        val running = activeServer
        return if (running != null) {
            running.importOar(input)
        } else {
            LocalGridOarCodec.importOar(input)
        }
    }
}

/** Hosts a single Linkpoint-compatible region while the persistent notification is present. */
open class LocalGridService : Service() {
    internal data class StartRequest(
        val enabled: Boolean,
        val shareable: Boolean,
        val accessCode: String,
    )

    internal open val ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    private val serviceJob = SupervisorJob()
    private val serviceScope by lazy { CoroutineScope(serviceJob + ioDispatcher) }
    private val serverLock = Any()
    private val startupGeneration = AtomicLong(0L)

    @Volatile internal var server: LocalGridServer? = null

    @Volatile private var startupJob: Job? = null

    @Volatile private var isDestroyed = false

    @Volatile private var idleWatchdogExecutor: ScheduledExecutorService? = null

    @Volatile private var idleWatchdogFuture: ScheduledFuture<*>? = null

    private val nsdAdvertiser by lazy { LocalGridNsdAdvertiser(this) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Never silently resurrect a `dataSync` foreground service on a null-intent OS restart.
        if (intent == null) {
            shutdownAndStop(clearEnabledPref = false, updateStatusToStopped = true, startId = startId)
            return START_NOT_STICKY
        }

        val request = readStartRequest(intent)
        if (!request.enabled) {
            tryPromoteForegroundForStop(localizedString(R.string.local_grid_status_stopping))
            shutdownAndStop(clearEnabledPref = true, updateStatusToStopped = true, startId = startId)
            return START_NOT_STICKY
        }

        persistStartPrefs(request.shareable)
        cancelStartupAndStopServer()
        LocalGridRuntime.update(LocalGridStatus.Starting)
        activeInstance = this

        try {
            startForegroundNow(localizedString(R.string.local_grid_status_starting))
        } catch (e: Exception) {
            LocalGridRuntime.update(
                LocalGridStatus.Failed(
                    e.message ?: localizedString(R.string.local_grid_error_start_failed),
                ),
            )
            shutdownAndStop(clearEnabledPref = true, updateStatusToStopped = false, startId = startId)
            return START_NOT_STICKY
        }

        val shareable = request.shareable
        val serverSecret = if (shareable) request.accessCode else generateLocalSecret()
        val inviteCode = if (shareable) serverSecret else null
        val storageFile = resolveStorageFile()
        val generation = startupGeneration.incrementAndGet()

        startupJob = serviceScope.launch {
            try {
                val host = if (shareable) lanAddress() else "127.0.0.1"
                ensureActive()
                val grid = createAndStartServer(
                    storageFile = storageFile,
                    advertisedHost = host,
                    bindAddress = host,
                    inviteCode = serverSecret,
                )
                val loginUrl = grid.endpoint.loginUrl
                val installed = synchronized(serverLock) {
                    if (!isActive || isDestroyed || startupGeneration.get() != generation) {
                        false
                    } else {
                        server = grid
                        LocalGridRuntime.update(
                            LocalGridStatus.Hosting(loginUrl, shareable, inviteCode),
                            secret = serverSecret,
                            server = grid,
                        )
                        true
                    }
                }
                if (!installed) {
                    val _ = runCatching { grid.close() }
                    return@launch
                }
                if (isActive && !isDestroyed && startupGeneration.get() == generation) {
                    if (shareable) {
                        registerNsdAdvertisement(
                            serviceName = LocalGridServer.REGION_NAME,
                            port = grid.endpoint.httpPort,
                            regionName = LocalGridServer.REGION_NAME,
                        )
                    } else {
                        unregisterNsdAdvertisement()
                    }
                    updateNotification(
                        if (shareable) {
                            localizedString(R.string.local_grid_status_lan_visitors, loginUrl)
                        } else {
                            localizedString(R.string.local_grid_status_device_only)
                        },
                    )
                    startIdleWatchdog()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val errorMessage = e.message ?: localizedString(R.string.local_grid_error_start_failed)
                val shouldFail = synchronized(serverLock) {
                    if (!isActive || isDestroyed || startupGeneration.get() != generation) {
                        false
                    } else {
                        LocalGridRuntime.update(LocalGridStatus.Failed(errorMessage))
                        true
                    }
                }
                if (shouldFail) {
                    shutdownAndStop(clearEnabledPref = true, updateStatusToStopped = false, startId = startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    // Android 15 dataSync cap: stop cleanly instead of being killed (#79 class).
    override fun onTimeout(startId: Int, fgsType: Int) {
        handleForegroundTimeout(startId, fgsType)
    }

    /** Android 14 (API 34) timeout callback fallback. */
    override fun onTimeout(startId: Int) {
        handleForegroundTimeout(startId, fgsType = 0)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val _ = runCatching {
            Log.i(TAG, "App task removed; shutting down LocalGrid foreground service.")
        }
        shutdownAndStop(clearEnabledPref = true, updateStatusToStopped = true)
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        isDestroyed = true
        cancelIdleWatchdog()
        cancelStartupAndStopServer()
        serviceJob.cancel()
        stopForegroundNotification()
        if (LocalGridRuntime.status.value !is LocalGridStatus.Failed) {
            LocalGridRuntime.update(LocalGridStatus.Stopped)
        }
        super.onDestroy()
    }

    private fun handleForegroundTimeout(startId: Int, fgsType: Int) {
        val _ = runCatching {
            Log.w(
                TAG,
                "Foreground service timeout reached (startId=$startId, fgsType=$fgsType); stopping LocalGrid immediately.",
            )
        }
        shutdownAndStop(clearEnabledPref = true, updateStatusToStopped = true)
    }

    private fun localizedString(@StringRes resId: Int, vararg formatArgs: Any): String {
        val localized = LocalizedContextProvider.wrap(this)
        return runCatching {
            if (formatArgs.isEmpty()) {
                localized.getString(resId)
            } else {
                localized.getString(resId, *formatArgs)
            }
        }.getOrNull().orEmpty()
    }

    private fun shutdownAndStop(
        clearEnabledPref: Boolean,
        updateStatusToStopped: Boolean,
        startId: Int? = null,
    ) {
        cancelIdleWatchdog()
        cancelStartupAndStopServer()
        if (clearEnabledPref) {
            setLocalGridEnabledPref(false)
        }
        if (updateStatusToStopped) {
            LocalGridRuntime.update(LocalGridStatus.Stopped)
        }
        stopForegroundNotification()
        if (startId != null) {
            requestStopSelf(startId)
        } else {
            requestStopSelf()
        }
    }

    private fun cancelStartupAndStopServer() {
        cancelIdleWatchdog()
        unregisterNsdAdvertisement()
        val _ = startupGeneration.incrementAndGet()
        startupJob?.cancel()
        startupJob = null
        stopServer()
    }

    private fun startIdleWatchdog() {
        cancelIdleWatchdog()
        val executor = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "linkpoint-local-grid-idle-watchdog").apply { isDaemon = true }
        }
        idleWatchdogExecutor = executor
        idleWatchdogFuture = executor.scheduleWithFixedDelay(
            { val _ = runCatching { evaluateIdleWatchdogNow() } },
            IDLE_WATCHDOG_CHECK_INTERVAL_MS,
            IDLE_WATCHDOG_CHECK_INTERVAL_MS,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun cancelIdleWatchdog() {
        val _ = runCatching { idleWatchdogFuture?.cancel(false) }
        idleWatchdogFuture = null
        val _ = runCatching { idleWatchdogExecutor?.shutdown() }
        idleWatchdogExecutor = null
    }

    /**
     * Checks whether the local grid has been idle beyond its allowed foreground window and stops
     * the service proactively to preserve Android 15+'s `dataSync` foreground service quota.
     *
     * @return `true` if the service was stopped due to inactivity.
     */
    internal fun evaluateIdleWatchdogNow(): Boolean {
        val activeServer = server ?: return false
        val idleMs = (nowMs() - activeServer.lastActivityAtMs).coerceAtLeast(0L)
        val connected = activeServer.connectedPeerCount > 0
        val thresholdMs = if (connected) IDLE_CONNECTED_TIMEOUT_MS else IDLE_DISCONNECTED_TIMEOUT_MS
        if (idleMs < thresholdMs) return false

        val _ = runCatching {
            Log.i(
                TAG,
                "Local grid idle for ${idleMs / 1_000L}s (connected=$connected); stopping foreground service to conserve dataSync quota.",
            )
        }
        shutdownAndStop(clearEnabledPref = true, updateStatusToStopped = true)
        return true
    }

    internal open fun nowMs(): Long = System.currentTimeMillis()

    private fun stopServer() {
        val active = synchronized(serverLock) {
            val current = server
            server = null
            current
        }
        val _ = runCatching { active?.close() }
    }

    private fun tryPromoteForegroundForStop(text: String) {
        val _ = runCatching { startForegroundNow(text) }
    }

    internal open fun readStartRequest(intent: Intent): StartRequest {
        val prefs = Prefs(this)
        val enabled = intent.getBooleanExtra(EXTRA_ENABLED, prefs.localGridEnabled)
        val shareable = intent.getBooleanExtra(EXTRA_SHAREABLE, prefs.localGridShareable)
        return StartRequest(
            enabled = enabled,
            shareable = shareable,
            accessCode = prefs.localGridAccessCode,
        )
    }

    internal open fun persistStartPrefs(shareable: Boolean) {
        val _ = runCatching {
            val prefs = Prefs(this)
            prefs.localGridShareable = shareable
            prefs.localGridEnabled = true
        }
    }

    internal open fun setLocalGridEnabledPref(enabled: Boolean) {
        val _ = runCatching { Prefs(this).localGridEnabled = enabled }
    }

    internal open fun resolveStorageFile(): File = File(filesDir, "local-grid/residents.properties")

    internal open fun createAndStartServer(
        storageFile: File,
        advertisedHost: String,
        bindAddress: String,
        inviteCode: String,
    ): LocalGridServer = LocalGridServer(
        storageFile = storageFile,
        advertisedHost = advertisedHost,
        bindAddress = bindAddress,
        inviteCode = inviteCode,
        clock = ::nowMs,
    ).start()

    internal open fun lanAddress(): String {
        val interfaces = NetworkInterface.getNetworkInterfaces()
            ?: throw IllegalStateException(localizedString(R.string.local_grid_error_no_network_interface))
        val addresses = Collections.list(interfaces)
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .sortedBy { if (it.name.startsWith("wlan", true) || it.name.startsWith("wifi", true)) 0 else 1 }
            .flatMap { Collections.list(it.inetAddresses) }
            .filterIsInstance<Inet4Address>()
            .map { it.hostAddress }
            .filterNotNull()
            .filter(::isPrivateLanAddress)
        return addresses.firstOrNull()
            ?: throw IllegalStateException(localizedString(R.string.local_grid_error_no_lan_address))
    }

    private fun isPrivateLanAddress(host: String): Boolean {
        val octets = host.split('.').mapNotNull(String::toIntOrNull)
        if (octets.size != 4) return false
        return octets[0] == 10 ||
            (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 192 && octets[1] == 168)
    }

    internal open fun registerNsdAdvertisement(
        serviceName: String,
        port: Int,
        regionName: String,
    ) {
        nsdAdvertiser.register(
            serviceName = serviceName,
            port = port,
            regionName = regionName,
        )
    }

    internal open fun unregisterNsdAdvertisement() {
        nsdAdvertiser.unregisterAll()
    }

    internal open fun startForegroundNow(text: String) {
        ensureNotificationChannel(this)
        startForeground(
            NOTIFICATION_ID,
            notification(text),
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    internal open fun stopForegroundNotification() {
        val _ = runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    internal open fun requestStopSelf() {
        stopSelf()
    }

    internal open fun requestStopSelf(startId: Int) {
        stopSelf(startId)
    }

    internal open fun updateNotification(text: String) {
        val _ = runCatching {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(text))
        }
    }

    private fun notification(text: String): Notification {
        val localized = LocalizedContextProvider.wrap(this)
        val openApp = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(localized, CHANNEL_ID)
            .setContentTitle(localized.getString(R.string.local_grid_notification_title))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(openApp)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "LocalGridService"
        const val EXTRA_ENABLED = "local_grid_enabled"
        const val EXTRA_SHAREABLE = "local_grid_shareable"
        internal const val IDLE_DISCONNECTED_TIMEOUT_MS = 15L * 60L * 1_000L
        internal const val IDLE_CONNECTED_TIMEOUT_MS = 60L * 60L * 1_000L
        private const val IDLE_WATCHDOG_CHECK_INTERVAL_MS = 60L * 1_000L
        private const val CHANNEL_ID = "local_grid"
        private const val NOTIFICATION_ID = 2
        private const val LOCAL_SECRET_LENGTH = 16
        private const val LOCAL_SECRET_ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"

        @Volatile
        internal var activeInstance: LocalGridService? = null

        fun ensureNotificationChannel(context: Context) {
            val localized = LocalizedContextProvider.wrap(context)
            val manager = localized.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    localized.getString(R.string.local_grid_notification_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }

        fun refreshActiveNotification(context: Context) {
            val instance = activeInstance ?: return
            val localized = LocalizedContextProvider.wrap(context)
            val text = when (val status = LocalGridRuntime.status.value) {
                is LocalGridStatus.Hosting -> if (status.shareable) {
                    localized.getString(R.string.local_grid_status_lan_visitors, status.loginUrl)
                } else {
                    localized.getString(R.string.local_grid_status_device_only)
                }

                LocalGridStatus.Starting -> localized.getString(R.string.local_grid_status_starting)

                is LocalGridStatus.Failed -> status.message

                LocalGridStatus.Stopped -> return
            }
            val _ = runCatching { instance.updateNotification(text) }
        }

        internal fun generateLocalSecret(random: SecureRandom = SecureRandom()): String = buildString(LOCAL_SECRET_LENGTH) {
            repeat(LOCAL_SECRET_LENGTH) {
                append(LOCAL_SECRET_ALPHABET[random.nextInt(LOCAL_SECRET_ALPHABET.length)])
            }
        }
    }
}
