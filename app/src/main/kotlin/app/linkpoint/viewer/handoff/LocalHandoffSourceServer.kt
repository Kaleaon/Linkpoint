package app.linkpoint.viewer.handoff

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pluggable LAN service advertisement interface (backed by Android [android.net.nsd.NsdManager]
 * on device and fakes in JVM unit tests).
 */
interface LocalHandoffServiceAdvertiser {
    fun register(serviceName: String, serviceType: String, port: Int)

    fun unregister()
}

object NoOpLocalHandoffServiceAdvertiser : LocalHandoffServiceAdvertiser {
    override fun register(serviceName: String, serviceType: String, port: Int) = Unit

    override fun unregister() = Unit
}

/** Active local handoff token exposed to [HandoffPayloadCodec]. */
data class LocalHandoffToken(
    val serviceId: String,
    val nonce: String,
    val port: Int,
    val expiresAtMs: Long,
)

/**
 * Short-lived ephemeral TCP listener started by the source device during Android 17 Handoff
 * when local-network session release is opted in.
 *
 * Security & lifecycle invariants:
 * - Expires automatically after [ttlMs] (default 60 seconds) OR after one valid release request,
 *   whichever comes first.
 * - Validates both `serviceId` and `nonce` in constant time using [HandoffNonceUtil.constantTimeEquals].
 * - Rejects missing, malformed, expired, invalid, or replayed requests without disconnecting the
 *   active session.
 * - Invokes [onReleaseRequested] (graceful logout awaiting `Incoming.LogoutReply`), sends
 *   `OK RELEASED\n`, and immediately tears down the socket and NSD advertisement.
 */
class LocalHandoffSourceServer(
    private val advertiser: LocalHandoffServiceAdvertiser,
    private val onReleaseRequested: suspend () -> Boolean,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val serviceId: String = HandoffNonceUtil.generateServiceId(),
    private val nonce: String = HandoffNonceUtil.generateNonce(),
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val clientSlots = Semaphore(MAX_CONCURRENT_CLIENTS)
    private val consumed = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val closedSignal = CompletableDeferred<Unit>()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var expiresAtMs: Long = 0L

    private var acceptJob: Job? = null
    private var expiryJob: Job? = null

    val isClosed: Boolean
        get() = closed.get()

    suspend fun awaitClosed() {
        closedSignal.await()
    }

    val isConsumed: Boolean
        get() = consumed.get()

    fun activeToken(minRemainingMs: Long = 0L): LocalHandoffToken? {
        if (closed.get() || consumed.get()) return null
        val sock = serverSocket ?: return null
        val now = clock()
        if (now + minRemainingMs >= expiresAtMs) return null
        return LocalHandoffToken(
            serviceId = serviceId,
            nonce = nonce,
            port = sock.localPort,
            expiresAtMs = expiresAtMs,
        )
    }

    /**
     * Binds an ephemeral TCP port, registers the temporary mDNS/NSD advertisement, and starts
     * both the accept loop and the automatic 60-second expiry timer.
     */
    fun start(): LocalHandoffToken {
        check(!closed.get()) { "LocalHandoffSourceServer has already been shut down" }
        val sock = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(0))
        }
        serverSocket = sock
        val port = sock.localPort
        expiresAtMs = clock() + ttlMs
        val _ = runCatching { advertiser.register(serviceId, SERVICE_TYPE, port) }

        expiryJob = scope.launch {
            delay(ttlMs)
            shutdown()
        }

        acceptJob = scope.launch {
            while (isActive && !closed.get()) {
                val client = try {
                    sock.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: Exception) {
                    if (closed.get()) break else continue
                }
                if (closed.get() || !clientSlots.tryAcquire()) {
                    val _ = runCatching { client.close() }
                    continue
                }
                try {
                    val _ = launch {
                        try {
                            handleClient(client)
                        } finally {
                            clientSlots.release()
                        }
                    }
                } catch (_: Throwable) {
                    clientSlots.release()
                    val _ = runCatching { client.close() }
                }
            }
        }

        return LocalHandoffToken(
            serviceId = serviceId,
            nonce = nonce,
            port = port,
            expiresAtMs = expiresAtMs,
        )
    }

    private suspend fun handleClient(client: Socket) {
        try {
            client.soTimeout = CLIENT_READ_TIMEOUT_MS
            val line = readBoundedLine(client)
            if (line == null) {
                writeResponse(client, RESPONSE_ERR_BAD_REQUEST)
                return
            }
            if (closed.get() || clock() >= expiresAtMs) {
                try {
                    val _ = runCatching { writeResponse(client, RESPONSE_ERR_EXPIRED) }
                } finally {
                    shutdown()
                }
                return
            }
            val parts = line.trim().split(' ').filter { it.isNotEmpty() }
            if (parts.size != 3 || parts[0] != COMMAND_RELEASE) {
                writeResponse(client, RESPONSE_ERR_BAD_REQUEST)
                return
            }
            val receivedServiceId = parts[1]
            val receivedNonce = parts[2]
            val serviceIdOk = HandoffNonceUtil.constantTimeEquals(serviceId, receivedServiceId)
            val nonceOk = HandoffNonceUtil.constantTimeEquals(nonce, receivedNonce)
            if (!serviceIdOk || !nonceOk) {
                writeResponse(client, RESPONSE_ERR_INVALID_NONCE)
                return
            }
            if (!consumed.compareAndSet(false, true)) {
                writeResponse(client, RESPONSE_ERR_ALREADY_USED)
                return
            }
            // Immediately stop advertising so no other LAN peer discovers this one-time endpoint.
            val _ = runCatching { advertiser.unregister() }
            withContext(NonCancellable) {
                try {
                    val released = runCatching { onReleaseRequested() }.getOrDefault(false)
                    val _ = runCatching {
                        writeResponse(
                            client,
                            if (released) RESPONSE_OK_RELEASED else RESPONSE_ERR_LOGOUT_FAILED,
                        )
                    }
                } finally {
                    shutdown()
                }
            }
        } catch (_: Exception) {
            // Best-effort close on malformed or dropped peer connection.
        } finally {
            val _ = runCatching { client.close() }
        }
    }

    fun shutdown() {
        if (!closed.compareAndSet(false, true)) return
        expiryJob?.cancel()
        acceptJob?.cancel()
        val _ = runCatching { advertiser.unregister() }
        val _ = runCatching { serverSocket?.close() }
        serverSocket = null
        scope.cancel()
        val _ = closedSignal.complete(Unit)
    }

    private fun readBoundedLine(socket: Socket): String? {
        val input = BufferedInputStream(socket.getInputStream())
        val out = ByteArrayOutputStream(128)
        while (out.size() < MAX_REQUEST_LINE_BYTES) {
            val b = input.read()
            if (b == -1) break
            if (b == '\n'.code) break
            if (b == '\r'.code) continue
            out.write(b)
        }
        if (out.size() == 0) return null
        return out.toString(Charsets.UTF_8.name())
    }

    private fun writeResponse(socket: Socket, response: String) {
        val out = socket.getOutputStream()
        out.write((response + "\n").toByteArray(Charsets.UTF_8))
        out.flush()
    }

    companion object {
        const val SERVICE_TYPE = "_linkpoint-ho._tcp."
        const val DEFAULT_TTL_MS = 60_000L
        const val CLIENT_READ_TIMEOUT_MS = 2_000
        const val MAX_REQUEST_LINE_BYTES = 512
        const val MAX_CONCURRENT_CLIENTS = 4

        const val COMMAND_RELEASE = "RELEASE"
        const val RESPONSE_OK_RELEASED = "OK RELEASED"
        const val RESPONSE_ERR_BAD_REQUEST = "ERR BAD_REQUEST"
        const val RESPONSE_ERR_INVALID_NONCE = "ERR INVALID_NONCE"
        const val RESPONSE_ERR_EXPIRED = "ERR EXPIRED"
        const val RESPONSE_ERR_ALREADY_USED = "ERR ALREADY_USED"
        const val RESPONSE_ERR_LOGOUT_FAILED = "ERR LOGOUT_FAILED"
    }
}
