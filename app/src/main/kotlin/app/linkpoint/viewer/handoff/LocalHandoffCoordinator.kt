package app.linkpoint.viewer.handoff

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

data class ResolvedLocalHandoffEndpoint(
    val host: InetAddress,
    val port: Int,
)

/**
 * Pluggable LAN service discovery interface (backed by Android [android.net.nsd.NsdManager]
 * on device and fakes in JVM unit tests).
 */
interface LocalHandoffServiceDiscoverer {
    suspend fun discover(
        serviceType: String,
        serviceName: String,
        timeoutMs: Long,
    ): ResolvedLocalHandoffEndpoint?
}

sealed class LocalHandoffReleaseResult {
    data object Released : LocalHandoffReleaseResult()

    data object TimedOut : LocalHandoffReleaseResult()

    data object Skipped : LocalHandoffReleaseResult()

    data class Rejected(val reason: String) : LocalHandoffReleaseResult()

    data class Failed(val reason: String) : LocalHandoffReleaseResult()
}

/**
 * Receiving-device coordinator that discovers the source Linkpoint instance over local mDNS/NSD,
 * transmits the single-use handoff nonce over TCP, and awaits graceful logout acknowledgment
 * within strict timeout bounds before target login proceeds.
 */
class LocalHandoffCoordinator(
    private val discoverer: LocalHandoffServiceDiscoverer,
    private val discoveryTimeoutMs: Long = DEFAULT_DISCOVERY_TIMEOUT_MS,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val releaseAckTimeoutMs: Int = DEFAULT_RELEASE_ACK_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun requestSessionRelease(
        serviceId: String?,
        nonce: String?,
    ): LocalHandoffReleaseResult {
        val cleanServiceId = serviceId?.trim().orEmpty()
        val cleanNonce = nonce?.trim().orEmpty()
        if (cleanServiceId.isEmpty() || cleanNonce.isEmpty()) {
            return LocalHandoffReleaseResult.Skipped
        }

        val endpoint = withTimeoutOrNull(discoveryTimeoutMs) {
            discoverer.discover(
                serviceType = LocalHandoffSourceServer.SERVICE_TYPE,
                serviceName = cleanServiceId,
                timeoutMs = discoveryTimeoutMs,
            )
        } ?: return LocalHandoffReleaseResult.TimedOut

        return withContext(ioDispatcher) {
            sendReleaseRequest(endpoint, cleanServiceId, cleanNonce)
        }
    }

    private fun sendReleaseRequest(
        endpoint: ResolvedLocalHandoffEndpoint,
        serviceId: String,
        nonce: String,
    ): LocalHandoffReleaseResult {
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress(endpoint.host, endpoint.port), connectTimeoutMs)
            socket.soTimeout = releaseAckTimeoutMs
            val out = socket.getOutputStream()
            val payload = "${LocalHandoffSourceServer.COMMAND_RELEASE} $serviceId $nonce\n"
            out.write(payload.toByteArray(Charsets.UTF_8))
            out.flush()

            val response = readBoundedLine(socket)
            when {
                response == LocalHandoffSourceServer.RESPONSE_OK_RELEASED ->
                    LocalHandoffReleaseResult.Released

                response.startsWith("ERR ") ->
                    LocalHandoffReleaseResult.Rejected(response.removePrefix("ERR ").trim())

                response.isEmpty() ->
                    LocalHandoffReleaseResult.Failed("Empty response from source device")

                else ->
                    LocalHandoffReleaseResult.Failed("Unexpected response: $response")
            }
        } catch (_: SocketTimeoutException) {
            LocalHandoffReleaseResult.TimedOut
        } catch (e: Exception) {
            LocalHandoffReleaseResult.Failed(e.message ?: e::class.simpleName ?: "Network error")
        } finally {
            val _ = runCatching { socket.close() }
        }
    }

    private fun readBoundedLine(socket: Socket): String {
        val input = BufferedInputStream(socket.getInputStream())
        val out = ByteArrayOutputStream(128)
        while (out.size() < MAX_RESPONSE_LINE_BYTES) {
            val b = input.read()
            if (b == -1) break
            if (b == '\n'.code) break
            if (b == '\r'.code) continue
            out.write(b)
        }
        return out.toString(Charsets.UTF_8.name()).trim()
    }

    companion object {
        const val DEFAULT_DISCOVERY_TIMEOUT_MS = 3_000L
        const val DEFAULT_CONNECT_TIMEOUT_MS = 1_500
        const val DEFAULT_RELEASE_ACK_TIMEOUT_MS = 5_000
        const val MAX_RESPONSE_LINE_BYTES = LocalHandoffSourceServer.MAX_REQUEST_LINE_BYTES
    }
}
