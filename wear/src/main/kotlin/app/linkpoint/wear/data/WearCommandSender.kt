package app.linkpoint.wear.data

import android.content.Context
import android.util.Log
import app.linkpoint.core.wear.WearCommand
import com.google.android.gms.tasks.Task
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * Watch-side transport outcome when dispatching a [WearCommand] to the paired phone.
 */
sealed interface WearCommandResult {
    /** At least one connected phone node accepted the Wearable `MessageClient` payload. */
    data object Sent : WearCommandResult

    /** `NodeClient.connectedNodes` returned no reachable phone nodes. */
    data object NoConnectedPhone : WearCommandResult

    /** `NodeClient` or `MessageClient` failed or was canceled before delivery. */
    data class Failed(val message: String? = null) : WearCommandResult
}

/**
 * Sends [WearCommand] messages from the Wear OS watch to all connected phone nodes over
 * the Wearable `MessageClient` and reports structured [WearCommandResult] outcomes.
 */
object WearCommandSender {
    private const val TAG = "LinkpointWearCmd"
    private val directExecutor = Executor { runnable -> runnable.run() }

    internal var connectedNodesTaskProvider: (Context) -> Task<List<Node>> = { context ->
        Wearable.getNodeClient(context).connectedNodes
    }

    internal var sendMessageTaskProvider: (Context, String, String, ByteArray) -> Task<Int> =
        { context, nodeId, path, payload ->
            Wearable.getMessageClient(context).sendMessage(nodeId, path, payload)
        }

    internal var dispatcher: (Context, WearCommand, (WearCommandResult) -> Unit) -> Unit =
        ::sendViaPlayServices

    fun sendAsync(
        context: Context,
        command: WearCommand,
        onResult: (WearCommandResult) -> Unit,
    ) {
        dispatcher(context, command, onResult)
    }

    suspend fun send(context: Context, command: WearCommand): WearCommandResult = suspendCancellableCoroutine { continuation ->
        sendAsync(context, command) { result ->
            if (continuation.isActive) {
                continuation.resume(result)
            }
        }
    }

    internal fun resetForTesting() {
        connectedNodesTaskProvider = { context ->
            Wearable.getNodeClient(context).connectedNodes
        }
        sendMessageTaskProvider = { context, nodeId, path, payload ->
            Wearable.getMessageClient(context).sendMessage(nodeId, path, payload)
        }
        dispatcher = ::sendViaPlayServices
    }

    private fun sendViaPlayServices(
        context: Context,
        command: WearCommand,
        onResult: (WearCommandResult) -> Unit,
    ) {
        val appContext = context.applicationContext ?: context
        val (path, payload) = command.toPathAndPayload()
        val delivered = AtomicBoolean(false)

        fun complete(result: WearCommandResult) {
            if (delivered.compareAndSet(false, true)) {
                onResult(result)
            }
        }

        val nodesTask = runCatching { connectedNodesTaskProvider(appContext) }
            .getOrElse { error ->
                logDebug("Failed to query connected nodes: ${error.message}")
                complete(WearCommandResult.Failed(error.message))
                return
            }

        val _ = nodesTask
            .addOnSuccessListener(directExecutor) { nodes ->
                if (nodes.isEmpty()) {
                    logDebug("No connected phone nodes for $path")
                    complete(WearCommandResult.NoConnectedPhone)
                    return@addOnSuccessListener
                }

                val remaining = AtomicInteger(nodes.size)
                val anySucceeded = AtomicBoolean(false)
                val firstError = AtomicReference<String?>(null)

                fun onNodeComplete(succeeded: Boolean, errorMessage: String?) {
                    if (succeeded) {
                        anySucceeded.set(true)
                    } else if (errorMessage != null) {
                        val _ = firstError.compareAndSet(null, errorMessage)
                    }
                    if (remaining.decrementAndGet() == 0) {
                        val outcome = if (anySucceeded.get()) {
                            WearCommandResult.Sent
                        } else {
                            WearCommandResult.Failed(firstError.get())
                        }
                        complete(outcome)
                    }
                }

                for (node in nodes) {
                    val sendTask = runCatching {
                        sendMessageTaskProvider(appContext, node.id, path, payload)
                    }.getOrElse { error ->
                        logDebug("Failed to send $path to ${node.id}: ${error.message}")
                        onNodeComplete(succeeded = false, errorMessage = error.message)
                        continue
                    }

                    val _ = sendTask
                        .addOnSuccessListener(directExecutor) {
                            onNodeComplete(succeeded = true, errorMessage = null)
                        }
                        .addOnFailureListener(directExecutor) { error ->
                            logDebug("Failed to send $path to ${node.id}: ${error.message}")
                            onNodeComplete(succeeded = false, errorMessage = error.message)
                        }
                        .addOnCanceledListener(directExecutor) {
                            logDebug("Canceled sending $path to ${node.id}")
                            onNodeComplete(succeeded = false, errorMessage = "Canceled")
                        }
                }
            }
            .addOnFailureListener(directExecutor) { error ->
                logDebug("Failed to query connected nodes: ${error.message}")
                complete(WearCommandResult.Failed(error.message))
            }
            .addOnCanceledListener(directExecutor) {
                logDebug("Canceled querying connected nodes")
                complete(WearCommandResult.Failed("Canceled"))
            }
    }

    private fun logDebug(message: String) {
        val _ = runCatching {
            Log.d(TAG, message)
        }
    }
}
