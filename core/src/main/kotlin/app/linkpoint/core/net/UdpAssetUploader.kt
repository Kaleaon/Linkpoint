package app.linkpoint.core.net

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Result of a confirmed UDP `AssetUploadRequest` (+ optional outbound Xfer) upload. */
data class UdpAssetUploadResult(
    val transactionId: UUID,
    val assetId: UUID,
)

/**
 * Coordinates standard Second Life / OpenSim UDP asset uploads:
 * - Payloads up to [MAX_INLINE_UPLOAD_BYTES] (1000 bytes) are sent inline in `AssetUploadRequest`.
 * - Larger payloads send an empty-body `AssetUploadRequest` and stream chunks via outbound Xfer
 *   (`RequestXfer` -> `SendXferPacket` / `ConfirmXferPacket`) with bounded retransmission retries.
 * - `AssetUploadComplete` replies are correlated by the protocol-derived asset ID
 *   (`MD5(transactionId || secureSessionId)`).
 * - Simulator rejections (`success = false`), `AbortXfer`, retries exhausted, or upload timeouts
 *   always fail cleanly with [IOException] and release all in-flight state.
 */
class UdpAssetUploader(
    private val scope: CoroutineScope,
    private val sendPacket: (Outgoing) -> Unit,
    private val uploadTimeoutMs: Long = DEFAULT_UPLOAD_TIMEOUT_MS,
    private val xferRetryIntervalMs: Long = DEFAULT_XFER_RETRY_INTERVAL_MS,
    private val xferMaxRetries: Int = DEFAULT_XFER_MAX_RETRIES,
) {
    private class PendingUpload(
        val transactionId: UUID,
        val expectedAssetId: UUID,
        val assetType: Int,
        val payload: ByteArray,
        val completion: CompletableDeferred<Incoming.AssetUploadComplete> = CompletableDeferred(),
    ) {
        @Volatile var activeXferId: Long? = null
    }

    private class ActiveOutboundXfer(
        val xferId: Long,
        val upload: PendingUpload,
        val chunkSize: Int,
        val totalPackets: Int,
    ) {
        var currentPacket: Int = 0
        var retryJob: Job? = null
    }

    private val pendingByAssetId = ConcurrentHashMap<UUID, PendingUpload>()
    private val activeXfersById = ConcurrentHashMap<Long, ActiveOutboundXfer>()

    /** Number of currently pending uploads (visible for diagnostics/tests). */
    val pendingCount: Int get() = pendingByAssetId.size

    /** Number of currently active outbound Xfer streams (visible for diagnostics/tests). */
    val activeXferCount: Int get() = activeXfersById.size

    /**
     * Upload [payload] of [assetType] over UDP and await simulator `AssetUploadComplete`.
     * Throws [IOException] on timeout, simulator rejection, or Xfer abort.
     */
    suspend fun upload(
        assetType: Int,
        payload: ByteArray,
        secureSessionId: UUID,
        transactionId: UUID = UUID.randomUUID(),
        tempfile: Boolean = false,
        storeLocal: Boolean = false,
    ): UdpAssetUploadResult {
        val expectedAssetId = deriveAssetId(transactionId, secureSessionId)
        val pending = PendingUpload(
            transactionId = transactionId,
            expectedAssetId = expectedAssetId,
            assetType = assetType,
            payload = payload,
        )
        pendingByAssetId[expectedAssetId] = pending

        try {
            val inlinePayload = if (payload.size <= MAX_INLINE_UPLOAD_BYTES) payload else ByteArray(0)
            sendPacket(
                Messages.assetUploadRequest(
                    transactionId = transactionId,
                    assetType = assetType,
                    assetData = inlinePayload,
                    tempfile = tempfile,
                    storeLocal = storeLocal,
                ),
            )
            val reply = withTimeoutOrNull(uploadTimeoutMs) { pending.completion.await() }
                ?: throw IOException("Timed out waiting for simulator to confirm asset upload.")
            if (!reply.success) {
                throw IOException("Simulator rejected UDP asset upload.")
            }
            val confirmedAssetId = reply.assetId.takeUnless { it == Messages.NULL_UUID }
                ?: throw IOException("Simulator returned a null asset ID for the uploaded asset.")
            return UdpAssetUploadResult(
                transactionId = transactionId,
                assetId = confirmedAssetId,
            )
        } finally {
            cleanupPending(pending)
        }
    }

    /** Handle an incoming `RequestXfer` from the simulator for a pending >1000-byte upload. */
    fun onRequestXfer(msg: Incoming.RequestXfer): Boolean {
        val pending = pendingByAssetId[msg.vFileId] ?: return false
        val existingXferId = pending.activeXferId
        if (existingXferId == msg.xferId && activeXfersById.containsKey(msg.xferId)) {
            return true
        }
        val chunkSize = if (msg.useBigPackets) BIG_XFER_CHUNK_BYTES else DEFAULT_XFER_CHUNK_BYTES
        val totalPackets = maxOf(1, (pending.payload.size + chunkSize - 1) / chunkSize)
        val xfer = ActiveOutboundXfer(
            xferId = msg.xferId,
            upload = pending,
            chunkSize = chunkSize,
            totalPackets = totalPackets,
        )
        pending.activeXferId = msg.xferId
        activeXfersById[msg.xferId] = xfer
        synchronized(xfer) {
            if (activeXfersById[msg.xferId] === xfer) {
                sendCurrentPacketLocked(xfer)
            }
        }
        return true
    }

    /** Handle an incoming `ConfirmXferPacket` acknowledging the current outbound chunk. */
    fun onConfirmXferPacket(msg: Incoming.ConfirmXferPacket): Boolean {
        val xfer = activeXfersById[msg.xferId] ?: return false
        synchronized(xfer) {
            if (activeXfersById[msg.xferId] !== xfer) return false
            if (msg.packetNum != xfer.currentPacket) return true
            xfer.retryJob?.cancel()
            xfer.retryJob = null
            if (xfer.currentPacket + 1 >= xfer.totalPackets) {
                activeXfersById.remove(msg.xferId, xfer)
            } else {
                xfer.currentPacket++
                sendCurrentPacketLocked(xfer)
            }
        }
        return true
    }

    /** Handle an incoming `AbortXfer` for an active outbound upload stream. */
    fun onAbortXfer(msg: Incoming.AbortXfer): Boolean {
        val xfer = activeXfersById.remove(msg.xferId) ?: return false
        synchronized(xfer) {
            xfer.retryJob?.cancel()
            xfer.retryJob = null
        }
        pendingByAssetId.remove(xfer.upload.expectedAssetId, xfer.upload)
        xfer.upload.completion.completeExceptionally(
            IOException("Simulator aborted asset upload transfer (code ${msg.result})."),
        )
        return true
    }

    /** Correlate an incoming `AssetUploadComplete` with the pending upload matching `msg.assetId`. */
    fun onAssetUploadComplete(msg: Incoming.AssetUploadComplete): Boolean {
        val pending = pendingByAssetId.remove(msg.assetId) ?: return false
        cancelActiveXfer(pending)
        pending.completion.complete(msg)
        return true
    }

    /** Cancel and release all in-flight uploads and outbound Xfers (e.g. on disconnect). */
    fun cancelAll(reason: String = "Connection closed during asset upload.") {
        val xfers = activeXfersById.values.toList()
        activeXfersById.clear()
        for (xfer in xfers) {
            synchronized(xfer) {
                xfer.retryJob?.cancel()
                xfer.retryJob = null
            }
        }
        val uploads = pendingByAssetId.values.toList()
        pendingByAssetId.clear()
        val error = IOException(reason)
        for (upload in uploads) {
            upload.completion.completeExceptionally(error)
        }
    }

    private fun cleanupPending(pending: PendingUpload) {
        pendingByAssetId.remove(pending.expectedAssetId, pending)
        cancelActiveXfer(pending)
    }

    private fun cancelActiveXfer(pending: PendingUpload) {
        val xferId = pending.activeXferId ?: return
        val xfer = activeXfersById.remove(xferId) ?: return
        synchronized(xfer) {
            xfer.retryJob?.cancel()
            xfer.retryJob = null
        }
    }

    private fun sendCurrentPacketLocked(xfer: ActiveOutboundXfer) {
        val pktNum = xfer.currentPacket
        val payload = xfer.upload.payload
        val offset = pktNum * xfer.chunkSize
        val end = minOf(offset + xfer.chunkSize, payload.size)
        val chunk = if (offset < end) payload.copyOfRange(offset, end) else ByteArray(0)
        val isLast = pktNum == xfer.totalPackets - 1
        val totalSizePrefix = if (pktNum == 0) payload.size else null
        val outgoing = Messages.sendXferPacket(
            xferId = xfer.xferId,
            packetNum = pktNum,
            payload = chunk,
            isLast = isLast,
            totalSizePrefix = totalSizePrefix,
        )
        sendPacket(outgoing)

        xfer.retryJob?.cancel()
        xfer.retryJob = scope.launch {
            repeat(xferMaxRetries) {
                delay(xferRetryIntervalMs)
                val shouldResend = synchronized(xfer) {
                    activeXfersById[xfer.xferId] === xfer && xfer.currentPacket == pktNum
                }
                if (!shouldResend) return@launch
                sendPacket(outgoing)
            }
            delay(xferRetryIntervalMs)
            val exhausted = synchronized(xfer) {
                if (activeXfersById[xfer.xferId] === xfer && xfer.currentPacket == pktNum) {
                    activeXfersById.remove(xfer.xferId, xfer)
                    xfer.retryJob = null
                    true
                } else {
                    false
                }
            }
            if (exhausted) {
                try {
                    sendPacket(Messages.abortXfer(xfer.xferId, -1))
                } catch (_: Exception) {
                    // Best-effort abort notification.
                }
                pendingByAssetId.remove(xfer.upload.expectedAssetId, xfer.upload)
                xfer.upload.completion.completeExceptionally(
                    IOException("Timed out waiting for simulator to confirm Xfer packet $pktNum."),
                )
            }
        }
    }

    companion object {
        /** Maximum asset payload sent inline in `AssetUploadRequest`; larger payloads use outbound Xfer. */
        const val MAX_INLINE_UPLOAD_BYTES = 1000

        /** Standard Xfer chunk size when `useBigPackets = false`. */
        const val DEFAULT_XFER_CHUNK_BYTES = 1000

        /** Large Xfer chunk size when `useBigPackets = true`. */
        const val BIG_XFER_CHUNK_BYTES = 4096

        /** Default overall timeout for UDP asset upload + Xfer confirmation. */
        const val DEFAULT_UPLOAD_TIMEOUT_MS = 30_000L

        /** Default delay before retransmitting an unconfirmed `SendXferPacket`. */
        const val DEFAULT_XFER_RETRY_INTERVAL_MS = 2_000L

        /** Default maximum number of retransmissions per Xfer chunk before aborting. */
        const val DEFAULT_XFER_MAX_RETRIES = 5

        /**
         * Derive the Second Life / OpenSim protocol asset ID from [transactionId] and
         * [secureSessionId] (`LLUUID::combine` / `UUID.Combine`: `MD5(txId || secureSessionId)`).
         */
        fun deriveAssetId(transactionId: UUID, secureSessionId: UUID): UUID {
            val input = WireWriter().uuid(transactionId).uuid(secureSessionId).toByteArray()
            val digest = MessageDigest.getInstance("MD5").digest(input)
            return WireReader(digest).uuid()
        }
    }
}
