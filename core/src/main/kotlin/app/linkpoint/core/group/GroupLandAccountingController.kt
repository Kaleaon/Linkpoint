package app.linkpoint.core.group

import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.MemoryTrimTier
import app.linkpoint.core.SynchronizedLruMap
import app.linkpoint.core.model.GroupAccountDetailEntry
import app.linkpoint.core.model.GroupAccountDetails
import app.linkpoint.core.model.GroupAccountTransaction
import app.linkpoint.core.model.GroupAccountTransactions
import app.linkpoint.core.model.GroupAccountingState
import app.linkpoint.core.model.GroupAccountingSubView
import app.linkpoint.core.model.GroupContributionResult
import app.linkpoint.core.model.GroupParcelInfo
import app.linkpoint.core.model.GroupParcelsState
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.SessionNoticeReason
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Outgoing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Clean-room controller for Second Life group land and L$ accounting:
 * - Group-owned parcels (`PlacesQuery` / `PlacesReply`, Low 29/30 with `DFQ_GROUP_OWNED = 0x10`)
 * - Land tier contribution updates (`SetGroupContribution`, Low 369 + `AgentDataUpdateRequest` refresh)
 * - Group L$ planning summary (`GroupAccountSummaryRequest` / `GroupAccountSummaryReply`, Low 353/354)
 * - Group L$ itemized details (`GroupAccountDetailsRequest` / `GroupAccountDetailsReply`, Low 355/356)
 * - Group L$ sales & transactions (`GroupAccountTransactionsRequest` / `GroupAccountTransactionsReply`, Low 357/358)
 *
 * Delegated by `ViewerSession` following the `GroupAdminController` pattern so land/accounting
 * state assembly, `RequestID` correlation, permission gating, and timeout recovery stay modular
 * and directly unit-testable.
 */
class GroupLandAccountingController(
    private val requireConnected: () -> Unit,
    private val agentId: () -> UUID,
    private val sessionId: () -> UUID,
    private val hasGroupPower: (groupId: UUID, power: Long) -> Boolean,
    private val sendPacket: (Outgoing) -> Unit,
    private val requestAgentDataUpdate: () -> Unit,
    private val requestGroupProfile: (UUID) -> Unit,
    private val onSystemMessage: (String) -> Unit,
    private val onErrorNotice: (String) -> Unit = {},
    private val onTypedErrorNotice: ((SessionNoticeReason, String) -> Unit)? = null,
    private val scope: CoroutineScope? = null,
    private val requestTimeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_MS,
    maxCachedGroups: Int = DeviceTierDefaults.DEFAULT_GROUP_LAND_ACCOUNTING_CACHE_GROUPS_CAP,
) {
    private fun emitErrorNotice(reason: SessionNoticeReason, message: String) {
        onTypedErrorNotice?.invoke(reason, message)
        onErrorNotice(message)
    }
    private class ParcelBuffer(
        val groupId: UUID,
        val transactionId: UUID,
    ) {
        val parcels = ArrayList<GroupParcelInfo>()
    }

    private class DetailsBuffer(
        val groupId: UUID,
        val requestId: UUID,
        val intervalDays: Int,
        val currentInterval: Int,
    ) {
        var startDate: String = ""
        val items = ArrayList<GroupAccountDetailEntry>()
    }

    private class TransactionsBuffer(
        val groupId: UUID,
        val requestId: UUID,
        val intervalDays: Int,
        val currentInterval: Int,
    ) {
        var startDate: String = ""
        val items = ArrayList<GroupAccountTransaction>()
    }

    private val cacheLock = Any()
    private val groupParcelsBacking = SynchronizedLruMap<UUID, GroupParcelsState>(maxCachedGroups.coerceAtLeast(1))
    private val _groupParcels = MutableStateFlow<Map<UUID, GroupParcelsState>>(emptyMap())

    /** Per-group owned parcel list and total land-in-use state (`PlacesReply`, Low 30). */
    val groupParcels: StateFlow<Map<UUID, GroupParcelsState>> = _groupParcels

    private val groupAccountingBacking = SynchronizedLruMap<UUID, GroupAccountingState>(maxCachedGroups.coerceAtLeast(1))
    private val _groupAccounting = MutableStateFlow<Map<UUID, GroupAccountingState>>(emptyMap())

    /** Per-group L$ accounting state (summary, itemized details, and sales transactions). */
    val groupAccounting: StateFlow<Map<UUID, GroupAccountingState>> = _groupAccounting

    internal val currentMaxCachedGroups: Int get() = groupParcelsBacking.capacity

    private inline fun updateGroupParcels(
        groupId: UUID,
        transform: (GroupParcelsState?) -> GroupParcelsState?,
    ) {
        synchronized(cacheLock) {
            val existing = groupParcelsBacking[groupId]
            val next = transform(existing) ?: return
            groupParcelsBacking[groupId] = next
            _groupParcels.value = groupParcelsBacking.toMap()
        }
    }

    private inline fun updateGroupAccounting(
        groupId: UUID,
        transform: (GroupAccountingState?) -> GroupAccountingState?,
    ) {
        synchronized(cacheLock) {
            val existing = groupAccountingBacking[groupId]
            val next = transform(existing) ?: return
            groupAccountingBacking[groupId] = next
            _groupAccounting.value = groupAccountingBacking.toMap()
        }
    }

    private val activeParcelTransactions = ConcurrentHashMap<UUID, UUID>()
    private val parcelBuffers = ConcurrentHashMap<UUID, ParcelBuffer>()
    private val parcelTimeoutJobs = ConcurrentHashMap<UUID, Job>()

    private val activeSummaryRequests = ConcurrentHashMap<UUID, UUID>()
    private val summaryTimeoutJobs = ConcurrentHashMap<UUID, Job>()

    private val activeDetailsRequests = ConcurrentHashMap<UUID, UUID>()
    private val detailsBuffers = ConcurrentHashMap<UUID, DetailsBuffer>()
    private val detailsTimeoutJobs = ConcurrentHashMap<UUID, Job>()

    private val activeTransactionsRequests = ConcurrentHashMap<UUID, UUID>()
    private val transactionsBuffers = ConcurrentHashMap<UUID, TransactionsBuffer>()
    private val transactionsTimeoutJobs = ConcurrentHashMap<UUID, Job>()

    /**
     * Request group-owned parcels via `PlacesQuery` (Low 29) with `DFQ_GROUP_OWNED` (`0x10`).
     * Returns the correlation `transactionId` used to match incoming `PlacesReply` packets.
     */
    fun requestGroupParcels(
        groupId: UUID,
        transactionId: UUID = UUID.randomUUID(),
    ): UUID {
        requireConnected()
        val previousTx = activeParcelTransactions.put(groupId, transactionId)
        if (previousTx != null) {
            val _ = parcelBuffers.remove(previousTx)
        }
        parcelBuffers[transactionId] = ParcelBuffer(groupId = groupId, transactionId = transactionId)
        updateGroupParcels(groupId) { existing ->
            GroupParcelsState(
                groupId = groupId,
                parcels = existing?.parcels.orEmpty(),
                totalLandInUse = existing?.totalLandInUse ?: 0,
                loading = true,
                complete = false,
                hasReceivedReply = existing?.hasReceivedReply ?: false,
                error = null,
            )
        }
        sendPacket(
            Messages.placesQuery(
                agentId = agentId(),
                sessionId = sessionId(),
                queryId = groupId,
                transactionId = transactionId,
                queryFlags = Messages.DFQ_GROUP_OWNED,
            ),
        )
        scheduleTimeout(parcelTimeoutJobs, groupId) {
            if (activeParcelTransactions[groupId] == transactionId) {
                val buf = parcelBuffers[transactionId]
                val snapshot = if (buf != null) synchronized(buf) { buf.parcels.toList() } else emptyList()
                updateGroupParcels(groupId) { existing ->
                    val current = existing ?: GroupParcelsState(groupId = groupId)
                    if (!current.loading) return@updateGroupParcels null
                    current.copy(
                        parcels = if (current.hasReceivedReply) snapshot else current.parcels,
                        totalLandInUse = if (current.hasReceivedReply) snapshot.sumOf { it.actualArea } else current.totalLandInUse,
                        loading = false,
                        complete = current.hasReceivedReply,
                        error = if (current.hasReceivedReply) null else TIMEOUT_ERROR_MESSAGE,
                    )
                }
            }
        }
        return transactionId
    }

    /** Correlate and assemble an incoming `PlacesReply` (Low 30) packet into [groupParcels]. */
    fun onPlacesReply(reply: Incoming.PlacesReply) {
        val buf = parcelBuffers[reply.transactionId]
            ?: activeParcelTransactions[reply.queryId]?.let { activeTx ->
                if (reply.transactionId == Messages.NULL_UUID) parcelBuffers[activeTx] else null
            }
            ?: return
        val groupId = buf.groupId
        if (activeParcelTransactions[groupId] != buf.transactionId) return

        val snapshot: List<GroupParcelInfo> = synchronized(buf) {
            for (parcel in reply.parcels) {
                buf.parcels += parcel
            }
            buf.parcels.toList()
        }
        val isComplete = !reply.hasMore
        if (isComplete) {
            parcelTimeoutJobs.remove(groupId)?.cancel()
        }
        updateGroupParcels(groupId) {
            GroupParcelsState(
                groupId = groupId,
                parcels = snapshot,
                totalLandInUse = snapshot.sumOf { it.actualArea },
                loading = !isComplete,
                complete = isComplete,
                hasReceivedReply = true,
                error = null,
            )
        }
    }

    /**
     * Update the resident's square-meter land tier contribution to [groupId] via
     * `SetGroupContribution` (Low 369) and immediately request `AgentDataUpdateRequest`
     * plus `GroupProfileRequest` so `GroupInfo.contribution` stays synchronized with the simulator.
     *
     * Returns [GroupContributionResult.InvalidAmount] if [contribution] is negative, or
     * [GroupContributionResult.NotConnected] if the session is disconnected/reconnecting.
     */
    fun setGroupContribution(
        groupId: UUID,
        contribution: Int,
    ): GroupContributionResult {
        if (contribution < 0) {
            emitErrorNotice(
                SessionNoticeReason.GroupLandContributionNegative,
                "Land tier contribution must be zero or greater",
            )
            return GroupContributionResult.InvalidAmount
        }
        try {
            requireConnected()
            sendPacket(
                Messages.setGroupContribution(
                    agentId = agentId(),
                    sessionId = sessionId(),
                    groupId = groupId,
                    contribution = contribution,
                ),
            )
            requestAgentDataUpdate()
            requestGroupProfile(groupId)
        } catch (_: IllegalStateException) {
            emitErrorNotice(
                SessionNoticeReason.NotConnected,
                "Not connected to Second Life",
            )
            return GroupContributionResult.NotConnected
        }
        onSystemMessage("Updated group land tier contribution to $contribution m²")
        return GroupContributionResult.Submitted
    }

    /** Record an error (for example an offline dispatch failure) on [groupId]'s parcel state. */
    fun recordParcelsError(
        groupId: UUID,
        message: String,
    ) {
        parcelTimeoutJobs.remove(groupId)?.cancel()
        updateGroupParcels(groupId) { existing ->
            (existing ?: GroupParcelsState(groupId = groupId)).copy(loading = false, error = message)
        }
    }

    /**
     * Record an error (for example an offline dispatch failure) on a specific accounting [subView].
     * When [currentInterval] is provided and differs from the stored period, stale snapshots for
     * all three sub-tabs are cleared so prior-week data cannot mask the error.
     */
    fun recordAccountingError(
        groupId: UUID,
        subView: GroupAccountingSubView,
        message: String,
        intervalDays: Int = DEFAULT_INTERVAL_DAYS,
        currentInterval: Int? = null,
    ) {
        val safeIntervalDays = intervalDays.coerceAtLeast(1)
        val existingBefore = _groupAccounting.value[groupId]
        val targetInterval = (currentInterval ?: existingBefore?.currentInterval ?: 0).coerceAtLeast(0)
        val intervalChangedBefore = existingBefore != null &&
            (existingBefore.intervalDays != safeIntervalDays || existingBefore.currentInterval != targetInterval)
        if (intervalChangedBefore) {
            cancelAccountingRequests(groupId, exclude = null)
        } else {
            when (subView) {
                GroupAccountingSubView.PLANNING -> summaryTimeoutJobs.remove(groupId)?.cancel()
                GroupAccountingSubView.DETAILS -> detailsTimeoutJobs.remove(groupId)?.cancel()
                GroupAccountingSubView.SALES -> transactionsTimeoutJobs.remove(groupId)?.cancel()
            }
        }
        updateGroupAccounting(groupId) { existingOrNull ->
            val existing = existingOrNull ?: GroupAccountingState(groupId = groupId)
            val effectiveInterval = (currentInterval ?: existing.currentInterval).coerceAtLeast(0)
            val intervalChanged = existing.intervalDays != safeIntervalDays || existing.currentInterval != effectiveInterval
            val base = if (intervalChanged) {
                existing.copy(
                    intervalDays = safeIntervalDays,
                    currentInterval = effectiveInterval,
                    summary = null,
                    details = null,
                    transactions = null,
                    loadingSummary = false,
                    loadingDetails = false,
                    loadingTransactions = false,
                    summaryError = null,
                    detailsError = null,
                    transactionsError = null,
                )
            } else {
                existing
            }
            when (subView) {
                GroupAccountingSubView.PLANNING -> base.copy(loadingSummary = false, summaryError = message)
                GroupAccountingSubView.DETAILS -> base.copy(loadingDetails = false, detailsError = message)
                GroupAccountingSubView.SALES -> base.copy(loadingTransactions = false, transactionsError = message)
            }
        }
    }

    /**
     * Request weekly group L$ planning summary (`GroupAccountSummaryRequest`, Low 353).
     * Gated behind [GroupPowers.GP_ACCOUNTING_ACCOUNTABLE]; returns `null` without sending
     * a packet if the resident lacks accounting permission.
     */
    fun requestAccountSummary(
        groupId: UUID,
        intervalDays: Int = DEFAULT_INTERVAL_DAYS,
        currentInterval: Int = 0,
        requestId: UUID = UUID.randomUUID(),
    ): UUID? {
        if (!hasGroupPower(groupId, GroupPowers.GP_ACCOUNTING_ACCOUNTABLE)) return null
        requireConnected()
        val safeIntervalDays = intervalDays.coerceAtLeast(1)
        val safeCurrentInterval = currentInterval.coerceAtLeast(0)
        val previousState = _groupAccounting.value[groupId]
        if (previousState != null &&
            (previousState.intervalDays != safeIntervalDays || previousState.currentInterval != safeCurrentInterval)
        ) {
            cancelAccountingRequests(groupId, exclude = GroupAccountingSubView.PLANNING)
        }
        val _ = activeSummaryRequests.put(groupId, requestId)
        updateGroupAccounting(groupId) { existingOrNull ->
            val existing = existingOrNull ?: GroupAccountingState(groupId = groupId)
            val intervalChanged = existing.intervalDays != safeIntervalDays || existing.currentInterval != safeCurrentInterval
            existing.copy(
                intervalDays = safeIntervalDays,
                currentInterval = safeCurrentInterval,
                summary = if (intervalChanged) null else existing.summary,
                details = if (intervalChanged) null else existing.details,
                transactions = if (intervalChanged) null else existing.transactions,
                loadingSummary = true,
                loadingDetails = if (intervalChanged) false else existing.loadingDetails,
                loadingTransactions = if (intervalChanged) false else existing.loadingTransactions,
                summaryError = null,
                detailsError = if (intervalChanged) null else existing.detailsError,
                transactionsError = if (intervalChanged) null else existing.transactionsError,
            )
        }
        sendPacket(
            Messages.groupAccountSummaryRequest(
                agentId = agentId(),
                sessionId = sessionId(),
                groupId = groupId,
                requestId = requestId,
                intervalDays = safeIntervalDays,
                currentInterval = safeCurrentInterval,
            ),
        )
        scheduleTimeout(summaryTimeoutJobs, groupId) {
            if (activeSummaryRequests[groupId] == requestId) {
                updateGroupAccounting(groupId) { current ->
                    if (current == null || !current.loadingSummary) return@updateGroupAccounting null
                    current.copy(loadingSummary = false, summaryError = TIMEOUT_ERROR_MESSAGE)
                }
            }
        }
        return requestId
    }

    /**
     * Request itemized group L$ accounting details (`GroupAccountDetailsRequest`, Low 355).
     * Gated behind [GroupPowers.GP_ACCOUNTING_ACCOUNTABLE]; returns `null` when unauthorized.
     */
    fun requestAccountDetails(
        groupId: UUID,
        intervalDays: Int = DEFAULT_INTERVAL_DAYS,
        currentInterval: Int = 0,
        requestId: UUID = UUID.randomUUID(),
    ): UUID? {
        if (!hasGroupPower(groupId, GroupPowers.GP_ACCOUNTING_ACCOUNTABLE)) return null
        requireConnected()
        val safeIntervalDays = intervalDays.coerceAtLeast(1)
        val safeCurrentInterval = currentInterval.coerceAtLeast(0)
        val previousState = _groupAccounting.value[groupId]
        if (previousState != null &&
            (previousState.intervalDays != safeIntervalDays || previousState.currentInterval != safeCurrentInterval)
        ) {
            cancelAccountingRequests(groupId, exclude = GroupAccountingSubView.DETAILS)
        }
        val previousReq = activeDetailsRequests.put(groupId, requestId)
        if (previousReq != null) {
            val _ = detailsBuffers.remove(previousReq)
        }
        detailsBuffers[requestId] = DetailsBuffer(
            groupId = groupId,
            requestId = requestId,
            intervalDays = safeIntervalDays,
            currentInterval = safeCurrentInterval,
        )
        updateGroupAccounting(groupId) { existingOrNull ->
            val existing = existingOrNull ?: GroupAccountingState(groupId = groupId)
            val intervalChanged = existing.intervalDays != safeIntervalDays || existing.currentInterval != safeCurrentInterval
            existing.copy(
                intervalDays = safeIntervalDays,
                currentInterval = safeCurrentInterval,
                summary = if (intervalChanged) null else existing.summary,
                details = if (intervalChanged) null else existing.details,
                transactions = if (intervalChanged) null else existing.transactions,
                loadingSummary = if (intervalChanged) false else existing.loadingSummary,
                loadingDetails = true,
                loadingTransactions = if (intervalChanged) false else existing.loadingTransactions,
                summaryError = if (intervalChanged) null else existing.summaryError,
                detailsError = null,
                transactionsError = if (intervalChanged) null else existing.transactionsError,
            )
        }
        sendPacket(
            Messages.groupAccountDetailsRequest(
                agentId = agentId(),
                sessionId = sessionId(),
                groupId = groupId,
                requestId = requestId,
                intervalDays = safeIntervalDays,
                currentInterval = safeCurrentInterval,
            ),
        )
        scheduleTimeout(detailsTimeoutJobs, groupId) {
            if (activeDetailsRequests[groupId] == requestId) {
                updateGroupAccounting(groupId) { current ->
                    if (current == null || !current.loadingDetails) return@updateGroupAccounting null
                    current.copy(loadingDetails = false, detailsError = TIMEOUT_ERROR_MESSAGE)
                }
            }
        }
        return requestId
    }

    /**
     * Request group L$ sales and payout transactions (`GroupAccountTransactionsRequest`, Low 357).
     * Gated behind [GroupPowers.GP_ACCOUNTING_ACCOUNTABLE]; returns `null` when unauthorized.
     */
    fun requestAccountTransactions(
        groupId: UUID,
        intervalDays: Int = DEFAULT_INTERVAL_DAYS,
        currentInterval: Int = 0,
        requestId: UUID = UUID.randomUUID(),
    ): UUID? {
        if (!hasGroupPower(groupId, GroupPowers.GP_ACCOUNTING_ACCOUNTABLE)) return null
        requireConnected()
        val safeIntervalDays = intervalDays.coerceAtLeast(1)
        val safeCurrentInterval = currentInterval.coerceAtLeast(0)
        val previousState = _groupAccounting.value[groupId]
        if (previousState != null &&
            (previousState.intervalDays != safeIntervalDays || previousState.currentInterval != safeCurrentInterval)
        ) {
            cancelAccountingRequests(groupId, exclude = GroupAccountingSubView.SALES)
        }
        val previousReq = activeTransactionsRequests.put(groupId, requestId)
        if (previousReq != null) {
            val _ = transactionsBuffers.remove(previousReq)
        }
        transactionsBuffers[requestId] = TransactionsBuffer(
            groupId = groupId,
            requestId = requestId,
            intervalDays = safeIntervalDays,
            currentInterval = safeCurrentInterval,
        )
        updateGroupAccounting(groupId) { existingOrNull ->
            val existing = existingOrNull ?: GroupAccountingState(groupId = groupId)
            val intervalChanged = existing.intervalDays != safeIntervalDays || existing.currentInterval != safeCurrentInterval
            existing.copy(
                intervalDays = safeIntervalDays,
                currentInterval = safeCurrentInterval,
                summary = if (intervalChanged) null else existing.summary,
                details = if (intervalChanged) null else existing.details,
                transactions = if (intervalChanged) null else existing.transactions,
                loadingSummary = if (intervalChanged) false else existing.loadingSummary,
                loadingDetails = if (intervalChanged) false else existing.loadingDetails,
                loadingTransactions = true,
                summaryError = if (intervalChanged) null else existing.summaryError,
                detailsError = if (intervalChanged) null else existing.detailsError,
                transactionsError = null,
            )
        }
        sendPacket(
            Messages.groupAccountTransactionsRequest(
                agentId = agentId(),
                sessionId = sessionId(),
                groupId = groupId,
                requestId = requestId,
                intervalDays = safeIntervalDays,
                currentInterval = safeCurrentInterval,
            ),
        )
        scheduleTimeout(transactionsTimeoutJobs, groupId) {
            if (activeTransactionsRequests[groupId] == requestId) {
                updateGroupAccounting(groupId) { current ->
                    if (current == null || !current.loadingTransactions) return@updateGroupAccounting null
                    current.copy(loadingTransactions = false, transactionsError = TIMEOUT_ERROR_MESSAGE)
                }
            }
        }
        return requestId
    }

    /** Correlate incoming `GroupAccountSummaryReply` (Low 354) by `RequestID`. */
    fun onGroupAccountSummaryReply(reply: Incoming.GroupAccountSummaryReply) {
        val summary = reply.summary
        val expected = activeSummaryRequests[summary.groupId]
        if (expected != null && summary.requestId != Messages.NULL_UUID && expected != summary.requestId) {
            return
        }
        val existingState = _groupAccounting.value[summary.groupId]
        if (expected == null && existingState != null &&
            (existingState.intervalDays != summary.intervalDays || existingState.currentInterval != summary.currentInterval)
        ) {
            return
        }
        summaryTimeoutJobs.remove(summary.groupId)?.cancel()
        updateGroupAccounting(summary.groupId) { existingOrNull ->
            val existing = existingOrNull ?: GroupAccountingState(groupId = summary.groupId)
            existing.copy(
                intervalDays = summary.intervalDays,
                currentInterval = summary.currentInterval,
                summary = summary,
                loadingSummary = false,
                summaryError = null,
            )
        }
    }

    /** Correlate and accumulate multi-packet `GroupAccountDetailsReply` (Low 356) by `RequestID`. */
    fun onGroupAccountDetailsReply(reply: Incoming.GroupAccountDetailsReply) {
        val details = reply.details
        val expected = activeDetailsRequests[details.groupId]
        if (expected != null && details.requestId != Messages.NULL_UUID && expected != details.requestId) {
            return
        }
        val existingState = _groupAccounting.value[details.groupId]
        if (expected == null && existingState != null &&
            (existingState.intervalDays != details.intervalDays || existingState.currentInterval != details.currentInterval)
        ) {
            return
        }
        detailsTimeoutJobs.remove(details.groupId)?.cancel()
        val buf = detailsBuffers[details.requestId] ?: expected?.let { detailsBuffers[it] }
        val merged = if (buf != null) {
            synchronized(buf) {
                if (details.startDate.isNotBlank()) buf.startDate = details.startDate
                buf.items.addAll(details.items)
                GroupAccountDetails(
                    groupId = buf.groupId,
                    requestId = buf.requestId,
                    intervalDays = details.intervalDays,
                    currentInterval = details.currentInterval,
                    startDate = buf.startDate,
                    items = buf.items.toList(),
                )
            }
        } else {
            details
        }
        updateGroupAccounting(details.groupId) { existingOrNull ->
            val existing = existingOrNull ?: GroupAccountingState(groupId = details.groupId)
            existing.copy(
                intervalDays = merged.intervalDays,
                currentInterval = merged.currentInterval,
                details = merged,
                loadingDetails = false,
                detailsError = null,
            )
        }
    }

    /** Correlate and accumulate multi-packet `GroupAccountTransactionsReply` (Low 358) by `RequestID`. */
    fun onGroupAccountTransactionsReply(reply: Incoming.GroupAccountTransactionsReply) {
        val tx = reply.transactions
        val expected = activeTransactionsRequests[tx.groupId]
        if (expected != null && tx.requestId != Messages.NULL_UUID && expected != tx.requestId) {
            return
        }
        val existingState = _groupAccounting.value[tx.groupId]
        if (expected == null && existingState != null &&
            (existingState.intervalDays != tx.intervalDays || existingState.currentInterval != tx.currentInterval)
        ) {
            return
        }
        transactionsTimeoutJobs.remove(tx.groupId)?.cancel()
        val buf = transactionsBuffers[tx.requestId] ?: expected?.let { transactionsBuffers[it] }
        val merged = if (buf != null) {
            synchronized(buf) {
                if (tx.startDate.isNotBlank()) buf.startDate = tx.startDate
                buf.items.addAll(tx.items)
                GroupAccountTransactions(
                    groupId = buf.groupId,
                    requestId = buf.requestId,
                    intervalDays = tx.intervalDays,
                    currentInterval = tx.currentInterval,
                    startDate = buf.startDate,
                    items = buf.items.toList(),
                )
            }
        } else {
            tx
        }
        updateGroupAccounting(tx.groupId) { existingOrNull ->
            val existing = existingOrNull ?: GroupAccountingState(groupId = tx.groupId)
            existing.copy(
                intervalDays = merged.intervalDays,
                currentInterval = merged.currentInterval,
                transactions = merged,
                loadingTransactions = false,
                transactionsError = null,
            )
        }
    }

    /** Update the maximum cached group count in place and immediately evict oldest entries over the new cap. */
    fun updateMaxCachedGroups(maxCachedGroups: Int) {
        val clamped = maxCachedGroups.coerceAtLeast(1)
        synchronized(cacheLock) {
            groupParcelsBacking.updateMaxEntries(clamped)
            groupAccountingBacking.updateMaxEntries(clamped)
            _groupParcels.value = groupParcelsBacking.toMap()
            _groupAccounting.value = groupAccountingBacking.toMap()
            cleanupEvictedCorrelationStateLocked()
        }
    }

    /**
     * Evict cached group parcel lists and accounting ledgers in response to memory trim signals.
     * - [MemoryTrimTier.MODERATE]: trims to half capacity while preserving [protectedGroupIds] and in-flight requests.
     * - [MemoryTrimTier.NORMAL]: evicts groups not in [protectedGroupIds] and not currently in-flight.
     * - [MemoryTrimTier.AGGRESSIVE]: clears all idle entries while keeping actively in-flight requests.
     */
    fun trimCaches(tier: MemoryTrimTier, protectedGroupIds: Set<UUID> = emptySet()) {
        synchronized(cacheLock) {
            val parcelsChanged = when (tier) {
                MemoryTrimTier.MODERATE -> {
                    val half = (groupParcelsBacking.capacity / 2).coerceAtLeast(1)
                    groupParcelsBacking.trimToSize(half) { groupId, state ->
                        groupId in protectedGroupIds || isParcelInFlight(groupId, state)
                    }
                }

                MemoryTrimTier.NORMAL -> groupParcelsBacking.removeWhere { groupId, state ->
                    groupId !in protectedGroupIds && !isParcelInFlight(groupId, state)
                }

                MemoryTrimTier.AGGRESSIVE -> groupParcelsBacking.removeWhere { groupId, state ->
                    !isParcelInFlight(groupId, state)
                }
            }
            if (parcelsChanged) {
                _groupParcels.value = groupParcelsBacking.toMap()
            }

            val accountingChanged = when (tier) {
                MemoryTrimTier.MODERATE -> {
                    val half = (groupAccountingBacking.capacity / 2).coerceAtLeast(1)
                    groupAccountingBacking.trimToSize(half) { groupId, state ->
                        groupId in protectedGroupIds || isAccountingInFlight(groupId, state)
                    }
                }

                MemoryTrimTier.NORMAL -> groupAccountingBacking.removeWhere { groupId, state ->
                    groupId !in protectedGroupIds && !isAccountingInFlight(groupId, state)
                }

                MemoryTrimTier.AGGRESSIVE -> groupAccountingBacking.removeWhere { groupId, state ->
                    !isAccountingInFlight(groupId, state)
                }
            }
            if (accountingChanged) {
                _groupAccounting.value = groupAccountingBacking.toMap()
            }

            if (parcelsChanged || accountingChanged) {
                cleanupEvictedCorrelationStateLocked()
            }
        }
    }

    private fun isParcelInFlight(groupId: UUID, state: GroupParcelsState): Boolean = state.loading || parcelTimeoutJobs.containsKey(groupId)

    private fun isAccountingInFlight(groupId: UUID, state: GroupAccountingState): Boolean = state.loadingSummary ||
        state.loadingDetails ||
        state.loadingTransactions ||
        summaryTimeoutJobs.containsKey(groupId) ||
        detailsTimeoutJobs.containsKey(groupId) ||
        transactionsTimeoutJobs.containsKey(groupId)

    private fun cleanupEvictedCorrelationStateLocked() {
        val parcelIt = activeParcelTransactions.entries.iterator()
        while (parcelIt.hasNext()) {
            val (gid, txId) = parcelIt.next()
            if (!groupParcelsBacking.containsKey(gid) && !parcelTimeoutJobs.containsKey(gid)) {
                parcelIt.remove()
                val _ = parcelBuffers.remove(txId)
            }
        }
        val summaryIt = activeSummaryRequests.entries.iterator()
        while (summaryIt.hasNext()) {
            val (gid, _) = summaryIt.next()
            if (!groupAccountingBacking.containsKey(gid) && !summaryTimeoutJobs.containsKey(gid)) {
                summaryIt.remove()
            }
        }
        val detailsIt = activeDetailsRequests.entries.iterator()
        while (detailsIt.hasNext()) {
            val (gid, reqId) = detailsIt.next()
            if (!groupAccountingBacking.containsKey(gid) && !detailsTimeoutJobs.containsKey(gid)) {
                detailsIt.remove()
                val _ = detailsBuffers.remove(reqId)
            }
        }
        val txIt = activeTransactionsRequests.entries.iterator()
        while (txIt.hasNext()) {
            val (gid, reqId) = txIt.next()
            if (!groupAccountingBacking.containsKey(gid) && !transactionsTimeoutJobs.containsKey(gid)) {
                txIt.remove()
                val _ = transactionsBuffers.remove(reqId)
            }
        }
    }

    /** Clear cached state and cancel pending timers for a single group (e.g. on leave). */
    fun clearGroup(groupId: UUID) {
        parcelTimeoutJobs.remove(groupId)?.cancel()
        summaryTimeoutJobs.remove(groupId)?.cancel()
        detailsTimeoutJobs.remove(groupId)?.cancel()
        transactionsTimeoutJobs.remove(groupId)?.cancel()
        synchronized(cacheLock) {
            activeParcelTransactions.remove(groupId)?.let { val _ = parcelBuffers.remove(it) }
            val _ = activeSummaryRequests.remove(groupId)
            activeDetailsRequests.remove(groupId)?.let { val _ = detailsBuffers.remove(it) }
            activeTransactionsRequests.remove(groupId)?.let { val _ = transactionsBuffers.remove(it) }
            val _ = groupParcelsBacking.remove(groupId)
            val _ = groupAccountingBacking.remove(groupId)
            _groupParcels.value = groupParcelsBacking.toMap()
            _groupAccounting.value = groupAccountingBacking.toMap()
        }
    }

    /** Clear all cached land/accounting state and cancel pending timers (on disconnect/logout). */
    fun clear() {
        parcelTimeoutJobs.values.forEach { it.cancel() }
        parcelTimeoutJobs.clear()
        summaryTimeoutJobs.values.forEach { it.cancel() }
        summaryTimeoutJobs.clear()
        detailsTimeoutJobs.values.forEach { it.cancel() }
        detailsTimeoutJobs.clear()
        transactionsTimeoutJobs.values.forEach { it.cancel() }
        transactionsTimeoutJobs.clear()
        synchronized(cacheLock) {
            activeParcelTransactions.clear()
            parcelBuffers.clear()
            activeSummaryRequests.clear()
            activeDetailsRequests.clear()
            detailsBuffers.clear()
            activeTransactionsRequests.clear()
            transactionsBuffers.clear()
            groupParcelsBacking.clear()
            groupAccountingBacking.clear()
            _groupParcels.value = emptyMap()
            _groupAccounting.value = emptyMap()
        }
    }

    private fun cancelAccountingRequests(
        groupId: UUID,
        exclude: GroupAccountingSubView?,
    ) {
        if (exclude != GroupAccountingSubView.PLANNING) {
            summaryTimeoutJobs.remove(groupId)?.cancel()
            val _ = activeSummaryRequests.remove(groupId)
        }
        if (exclude != GroupAccountingSubView.DETAILS) {
            detailsTimeoutJobs.remove(groupId)?.cancel()
            activeDetailsRequests.remove(groupId)?.let { val _ = detailsBuffers.remove(it) }
        }
        if (exclude != GroupAccountingSubView.SALES) {
            transactionsTimeoutJobs.remove(groupId)?.cancel()
            activeTransactionsRequests.remove(groupId)?.let { val _ = transactionsBuffers.remove(it) }
        }
    }

    private fun scheduleTimeout(
        jobs: ConcurrentHashMap<UUID, Job>,
        groupId: UUID,
        onTimeout: () -> Unit,
    ) {
        jobs.remove(groupId)?.cancel()
        val coroutineScope = scope ?: return
        if (requestTimeoutMs <= 0L) return
        jobs[groupId] = coroutineScope.launch {
            delay(requestTimeoutMs)
            onTimeout()
        }
    }

    companion object {
        const val DEFAULT_INTERVAL_DAYS: Int = 7
        const val DEFAULT_REQUEST_TIMEOUT_MS: Long = 10_000L
        const val TIMEOUT_ERROR_MESSAGE: String = "Request timed out"
    }
}
