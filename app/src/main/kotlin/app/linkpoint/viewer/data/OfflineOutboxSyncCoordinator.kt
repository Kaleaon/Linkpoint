package app.linkpoint.viewer.data

import app.linkpoint.core.model.OutfitActionResult
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID

enum class OfflineOutboxSyncFailureCode {
    INVALID_RECIPIENT,
    INVALID_OUTFIT_FOLDER,
    NOT_CONNECTED,
    INVENTORY_NOT_READY,
    OUTFIT_BLOCKED_BY_RLVA,
    OUTFIT_MANDATORY_BODY_PART,
    OUTFIT_UNSUPPORTED_ITEM,
    OUTFIT_NOT_WORN,
    OUTFIT_EQUIP_FAILED,
    NETWORK_TIMEOUT,
    NETWORK_ERROR,
    SYNC_FAILED,
}

class OfflineOutboxSyncException(
    val code: OfflineOutboxSyncFailureCode,
    cause: Throwable? = null,
) : Exception(code.name, cause)

/**
 * Abstraction over a live connected [app.linkpoint.core.ViewerSession] for executing approved
 * offline outbox actions sequentially.
 */
interface OfflineOutboxSyncGateway {
    fun isConnected(): Boolean
    fun currentAccountScope(): String
    suspend fun sendInstantMessage(peerId: UUID, messageBody: String, peerDisplayName: String)
    suspend fun createNotecard(title: String, description: String, bodyText: String)
    suspend fun wearOutfitFolder(folderId: UUID, replace: Boolean): OutfitActionResult
}

data class OfflineOutboxSyncReport(
    val succeededCount: Int = 0,
    val failedCount: Int = 0,
    val skippedCount: Int = 0,
    val errors: List<String> = emptyList(),
    val failureCodes: List<OfflineOutboxSyncFailureCode> = emptyList(),
)

/**
 * Executes user-approved [OfflineOutboxItem] entries sequentially on a connected session.
 *
 * Guarantees:
 * - Never sends across account scopes (verifies [OfflineOutboxSyncGateway.currentAccountScope]
 *   matches [accountScope] before every item).
 * - Persists `PENDING -> SYNCING -> removed` on confirmed success, or `FAILED` with a typed
 *   [OfflineOutboxSyncFailureCode] on failure, so retrying failed items never duplicates
 *   already-sent items.
 */
class OfflineOutboxSyncCoordinator(
    private val store: OfflineOutboxStore,
    private val gateway: OfflineOutboxSyncGateway,
) {
    suspend fun syncApproved(
        accountScope: String,
        approvedIds: Set<String>,
        onProgress: ((List<OfflineOutboxItem>) -> Unit)? = null,
    ): OfflineOutboxSyncReport {
        val cleanScope = OfflineOutboxStore.sanitizeScope(accountScope)
        if (cleanScope.isEmpty() || approvedIds.isEmpty()) {
            return OfflineOutboxSyncReport()
        }
        val items = store.loadItems(cleanScope).filter { it.id in approvedIds }
        if (items.isEmpty()) {
            return OfflineOutboxSyncReport()
        }

        var succeeded = 0
        var failed = 0
        var skipped = 0
        val failureCodes = ArrayList<OfflineOutboxSyncFailureCode>()

        for ((index, item) in items.withIndex()) {
            if (!gateway.isConnected() || OfflineOutboxStore.sanitizeScope(gateway.currentAccountScope()) != cleanScope) {
                skipped += items.size - index
                break
            }

            val _ = store.markStatus(
                accountScope = cleanScope,
                itemId = item.id,
                status = OfflineOutboxItemStatus.SYNCING,
                lastError = null,
                lastErrorCode = null,
            )
            onProgress?.invoke(store.loadItems(cleanScope))

            try {
                when (val payload = item.payload) {
                    is OfflineOutboxPayload.QueuedImReply -> {
                        val peerUuid = payload.peerUuidOrNull()
                            ?: throw OfflineOutboxSyncException(OfflineOutboxSyncFailureCode.INVALID_RECIPIENT)
                        gateway.sendInstantMessage(
                            peerId = peerUuid,
                            messageBody = payload.messageBody,
                            peerDisplayName = payload.peerDisplayName,
                        )
                    }

                    is OfflineOutboxPayload.OfflineNotecardDraft -> {
                        gateway.createNotecard(
                            title = payload.title,
                            description = payload.description,
                            bodyText = payload.bodyText,
                        )
                    }

                    is OfflineOutboxPayload.DeferredOutfitEquip -> {
                        val folderUuid = payload.folderUuidOrNull()
                            ?: throw OfflineOutboxSyncException(OfflineOutboxSyncFailureCode.INVALID_OUTFIT_FOLDER)
                        val result = gateway.wearOutfitFolder(
                            folderId = folderUuid,
                            replace = payload.replace,
                        )
                        if (!result.isSuccess) {
                            throw OfflineOutboxSyncException(classifyOutfitFailure(result))
                        }
                    }
                }
                val _ = store.removeItem(cleanScope, item.id)
                succeeded++
            } catch (e: CancellationException) {
                val _ = store.markStatus(
                    accountScope = cleanScope,
                    itemId = item.id,
                    status = OfflineOutboxItemStatus.PENDING,
                    lastError = null,
                    lastErrorCode = null,
                )
                onProgress?.invoke(store.loadItems(cleanScope))
                throw e
            } catch (e: Exception) {
                val failureCode = classifyException(e, item.payload)
                val _ = store.markStatus(
                    accountScope = cleanScope,
                    itemId = item.id,
                    status = OfflineOutboxItemStatus.FAILED,
                    lastError = null,
                    lastErrorCode = failureCode,
                )
                failed++
                failureCodes += failureCode
            }
            onProgress?.invoke(store.loadItems(cleanScope))
        }

        return OfflineOutboxSyncReport(
            succeededCount = succeeded,
            failedCount = failed,
            skippedCount = skipped,
            failureCodes = failureCodes,
        )
    }

    private fun classifyOutfitFailure(result: OutfitActionResult): OfflineOutboxSyncFailureCode = when (result) {
        OutfitActionResult.NotConnected -> OfflineOutboxSyncFailureCode.NOT_CONNECTED
        is OutfitActionResult.BlockedByRlva -> OfflineOutboxSyncFailureCode.OUTFIT_BLOCKED_BY_RLVA
        is OutfitActionResult.MandatoryBodyPart -> OfflineOutboxSyncFailureCode.OUTFIT_MANDATORY_BODY_PART
        is OutfitActionResult.UnsupportedItem -> OfflineOutboxSyncFailureCode.OUTFIT_UNSUPPORTED_ITEM
        is OutfitActionResult.NotWorn -> OfflineOutboxSyncFailureCode.OUTFIT_NOT_WORN
        is OutfitActionResult.Failed -> OfflineOutboxSyncFailureCode.OUTFIT_EQUIP_FAILED
        is OutfitActionResult.Success -> OfflineOutboxSyncFailureCode.SYNC_FAILED
    }

    private fun classifyException(
        e: Exception,
        payload: OfflineOutboxPayload,
    ): OfflineOutboxSyncFailureCode = when (e) {
        is OfflineOutboxSyncException -> e.code

        is SocketTimeoutException -> OfflineOutboxSyncFailureCode.NETWORK_TIMEOUT

        is IOException -> OfflineOutboxSyncFailureCode.NETWORK_ERROR

        is IllegalArgumentException -> when (payload) {
            is OfflineOutboxPayload.QueuedImReply -> OfflineOutboxSyncFailureCode.INVALID_RECIPIENT
            is OfflineOutboxPayload.DeferredOutfitEquip -> OfflineOutboxSyncFailureCode.INVALID_OUTFIT_FOLDER
            is OfflineOutboxPayload.OfflineNotecardDraft -> OfflineOutboxSyncFailureCode.SYNC_FAILED
        }

        else -> OfflineOutboxSyncFailureCode.SYNC_FAILED
    }
}
