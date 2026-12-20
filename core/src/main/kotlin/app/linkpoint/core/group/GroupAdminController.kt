package app.linkpoint.core.group

import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.MemoryTrimTier
import app.linkpoint.core.SynchronizedLruMap
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.LlsdDate
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.model.CreateGroupResult
import app.linkpoint.core.model.GroupBanEntry
import app.linkpoint.core.model.GroupBanListState
import app.linkpoint.core.model.GroupInfoUpdate
import app.linkpoint.core.model.GroupRoleChange
import app.linkpoint.core.model.GroupRoleUpdateAction
import app.linkpoint.core.model.GroupRoleUpdateType
import app.linkpoint.core.model.SessionNoticeReason
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Outgoing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Clean-room controller for Second Life group administration:
 * - `GroupBanList` HTTP/LLSD capability (`GET` ban list, `POST` ban/unban)
 * - Role-member mappings (`GroupRoleMembersRequest` / `GroupRoleMembersReply`, Low 373/374)
 * - Role membership mutations (`GroupRoleChanges`, Low 342)
 * - Role CRUD (`GroupRoleUpdate`, Low 378)
 * - Group profile updates (`UpdateGroupInfo`, Low 341)
 * - Group creation (`CreateGroupRequest` / `CreateGroupReply`, Low 339/340)
 *
 * Delegated by `ViewerSession` so group admin state and codecs stay modular and directly testable.
 */
class GroupAdminController(
    private val http: Http,
    private val endpointPolicy: EndpointPolicy,
    private val banListCapUrl: () -> String?,
    private val requireConnected: () -> Unit,
    private val agentId: () -> UUID,
    private val sessionId: () -> UUID,
    private val sendPacket: (Outgoing) -> Unit,
    private val requestNames: (Collection<UUID>) -> Unit,
    private val requestGroupProfile: (UUID) -> Unit,
    private val requestGroupRoles: (UUID) -> Unit,
    private val requestAgentDataUpdate: () -> Unit,
    private val onMembersBanned: (groupId: UUID, bannedIds: Collection<UUID>) -> Unit,
    private val onSystemMessage: (String) -> Unit,
    private val onErrorNotice: (String) -> Unit = {},
    private val onTypedErrorNotice: ((SessionNoticeReason, String) -> Unit)? = null,
    private val createGroupTimeoutMs: Long = CREATE_GROUP_TIMEOUT_MS,
    private val scope: CoroutineScope? = null,
    private val roleMembersFlushWindowMs: Long = DEFAULT_ROLE_MEMBERS_FLUSH_WINDOW_MS,
    maxCachedGroups: Int = DeviceTierDefaults.DEFAULT_GROUP_ROSTER_CACHE_GROUPS_CAP,
    maxMembersPerGroup: Int = DeviceTierDefaults.DEFAULT_GROUP_ROSTER_MAX_MEMBERS_PER_GROUP,
) {
    @Volatile
    private var effectiveMaxCachedGroups: Int = maxCachedGroups.coerceAtLeast(1)

    @Volatile
    private var effectiveMaxMembersPerGroup: Int = maxMembersPerGroup.coerceAtLeast(1)

    private fun emitErrorNotice(reason: SessionNoticeReason, message: String) {
        onTypedErrorNotice?.invoke(reason, message)
        onErrorNotice(message)
    }

    private class RoleMemberBuffer(
        val groupId: UUID,
        val requestId: UUID,
    ) {
        val mutableRoles = LinkedHashMap<UUID, MutableSet<UUID>>()
        val cachedSnapshots = LinkedHashMap<UUID, Set<UUID>>()
        val dirtyMembers = LinkedHashSet<UUID>()
        var pairCount: Int = 0
    }

    private val _groupBanLists = MutableStateFlow<Map<UUID, GroupBanListState>>(emptyMap())

    /** Per-group ban list state fetched from the `GroupBanList` capability. */
    val groupBanLists: StateFlow<Map<UUID, GroupBanListState>> = _groupBanLists

    private val groupRoleMembersBacking = SynchronizedLruMap<UUID, Map<UUID, Set<UUID>>>(effectiveMaxCachedGroups)
    private val _groupRoleMembers = MutableStateFlow<Map<UUID, Map<UUID, Set<UUID>>>>(emptyMap())

    /** Per-group role assignments keyed as `groupId -> (memberId -> setOf(roleId))`. */
    val groupRoleMembers: StateFlow<Map<UUID, Map<UUID, Set<UUID>>>> = _groupRoleMembers

    private val activeRoleMemberRequests = ConcurrentHashMap<UUID, UUID>()
    private val roleMemberBuffers = ConcurrentHashMap<UUID, RoleMemberBuffer>()
    private val dirtyRoleMemberGroups = ConcurrentHashMap<UUID, UUID>()
    private val roleMembersFlushScheduled = AtomicBoolean(false)
    private val roleMembersFlushLock = Any()
    private val roleMemberPublishLock = Any()
    private var roleMembersFlushJob: Job? = null
    private val createGroupLock = Any()

    @Volatile
    private var pendingCreateGroup: CompletableDeferred<CreateGroupResult>? = null

    /** Returns `true` when the current region advertises the `GroupBanList` capability. */
    fun hasGroupBanListCap(): Boolean = !banListCapUrl().isNullOrBlank()

    /**
     * Fetch the ban list for [groupId] via HTTP GET on the `GroupBanList` capability.
     * Gracefully marks `capAvailable = false` when the region omits the capability instead of throwing.
     */
    suspend fun fetchGroupBanList(groupId: UUID): GroupBanListState {
        val baseUrl = banListCapUrl()?.takeIf { it.isNotBlank() }
        if (baseUrl == null) {
            val unavailable = GroupBanListState(
                groupId = groupId,
                entries = emptyList(),
                loading = false,
                capAvailable = false,
                error = null,
            )
            _groupBanLists.update { it + (groupId to unavailable) }
            return unavailable
        }
        val previous = _groupBanLists.value[groupId]?.entries.orEmpty()
        _groupBanLists.update {
            it + (
                groupId to GroupBanListState(
                    groupId = groupId,
                    entries = previous,
                    loading = true,
                    capAvailable = true,
                    error = null,
                )
                )
        }
        val url = buildGroupBanListUrl(baseUrl, groupId)
        val resultState = try {
            endpointPolicy.validateUrl(url, allowUnresolvedHost = true)
            val response = http.get(
                url = url,
                headers = mapOf("Accept" to "application/llsd+xml"),
                maxResponseBytes = Caps.MAX_CAPABILITY_RESPONSE_BYTES,
            )
            when {
                response.status == 404 || response.status == 410 -> GroupBanListState(
                    groupId = groupId,
                    entries = emptyList(),
                    loading = false,
                    capAvailable = false,
                    error = null,
                )

                !response.ok -> GroupBanListState(
                    groupId = groupId,
                    entries = previous,
                    loading = false,
                    capAvailable = true,
                    error = "HTTP ${response.status}",
                )

                else -> {
                    val entries = parseGroupBanListResponse(response.body)
                    val ids = entries.map { it.agentId }
                    if (ids.isNotEmpty()) requestNames(ids)
                    GroupBanListState(
                        groupId = groupId,
                        entries = entries,
                        loading = false,
                        capAvailable = true,
                        error = null,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            GroupBanListState(
                groupId = groupId,
                entries = previous,
                loading = false,
                capAvailable = true,
                error = e.message ?: e::class.simpleName,
            )
        }
        _groupBanLists.update { it + (groupId to resultState) }
        return resultState
    }

    /**
     * Ban one or more residents from [groupId] via `GroupBanList` POST (`ban_action = 1`).
     * Automatically filters out nil UUIDs, [selfId], and any [protectedOwnerIds].
     */
    suspend fun banGroupMembers(
        groupId: UUID,
        agentIds: List<UUID>,
        protectedOwnerIds: Set<UUID> = emptySet(),
    ): Boolean {
        val self = agentId()
        val validIds = agentIds
            .asSequence()
            .filter { it != Messages.NULL_UUID && it != self && it !in protectedOwnerIds }
            .distinct()
            .toList()
        if (validIds.isEmpty()) return false
        val ok = postGroupBanAction(groupId = groupId, banAction = BAN_ACTION_CREATE, agentIds = validIds)
        if (ok) {
            onMembersBanned(groupId, validIds)
            val _ = fetchGroupBanList(groupId)
            onSystemMessage("Updated group ban list (${validIds.size} banned)")
        }
        return ok
    }

    /**
     * Remove one or more residents from [groupId]'s ban list via `GroupBanList` POST (`ban_action = 2`).
     */
    suspend fun unbanGroupMembers(groupId: UUID, agentIds: List<UUID>): Boolean {
        val validIds = agentIds
            .asSequence()
            .filter { it != Messages.NULL_UUID }
            .distinct()
            .toList()
        if (validIds.isEmpty()) return false
        val ok = postGroupBanAction(groupId = groupId, banAction = BAN_ACTION_DELETE, agentIds = validIds)
        if (ok) {
            val _ = fetchGroupBanList(groupId)
            onSystemMessage("Removed ${validIds.size} resident(s) from group ban list")
        }
        return ok
    }

    private suspend fun postGroupBanAction(
        groupId: UUID,
        banAction: Int,
        agentIds: List<UUID>,
    ): Boolean {
        val baseUrl = banListCapUrl()?.takeIf { it.isNotBlank() }
        if (baseUrl == null) {
            _groupBanLists.update {
                it + (
                    groupId to GroupBanListState(
                        groupId = groupId,
                        entries = emptyList(),
                        loading = false,
                        capAvailable = false,
                        error = null,
                    )
                    )
            }
            return false
        }
        val url = buildGroupBanListUrl(baseUrl, groupId)
        val payload = encodeGroupBanRequest(banAction = banAction, agentIds = agentIds)
        return try {
            endpointPolicy.validateUrl(url, allowUnresolvedHost = true)
            val response = http.post(
                url = url,
                body = payload.toByteArray(Charsets.UTF_8),
                contentType = "application/llsd+xml",
                maxResponseBytes = Caps.MAX_CAPABILITY_RESPONSE_BYTES,
            )
            if (response.status == 404 || response.status == 410) {
                _groupBanLists.update {
                    it + (
                        groupId to GroupBanListState(
                            groupId = groupId,
                            entries = emptyList(),
                            loading = false,
                            capAvailable = false,
                            error = null,
                        )
                        )
                }
                false
            } else if (!response.ok) {
                emitErrorNotice(
                    SessionNoticeReason.GroupBanRequestHttpFailed(response.status),
                    "Group ban request failed (HTTP ${response.status})",
                )
                false
            } else {
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val detail = e.message ?: e::class.simpleName
            emitErrorNotice(
                SessionNoticeReason.GroupBanRequestFailed(detail),
                "Group ban request failed: $detail",
            )
            false
        }
    }

    /** Request role-to-member mappings for [groupId] (`GroupRoleMembersRequest`, Low 373). */
    fun requestGroupRoleMembers(groupId: UUID) {
        requireConnected()
        val reqId = UUID.randomUUID()
        synchronized(roleMemberPublishLock) {
            val _ = dirtyRoleMemberGroups.remove(groupId)
            activeRoleMemberRequests.put(groupId, reqId)?.let { oldReq ->
                val _ = roleMemberBuffers.remove(oldReq)
            }
            roleMemberBuffers[reqId] = RoleMemberBuffer(groupId = groupId, requestId = reqId)
        }
        cancelRoleMembersFlushIfIdle()
        sendPacket(Messages.groupRoleMembersRequest(agentId(), sessionId(), groupId, reqId))
    }

    /** Handle an incoming `GroupRoleMembersReply` packet (Low 374), assembling multi-packet batches. */
    fun onGroupRoleMembersReply(reply: Incoming.GroupRoleMembersReply) {
        val expected = activeRoleMemberRequests[reply.groupId]
        if (expected != null && expected != reply.requestId) return
        val buf = roleMemberBuffers.computeIfAbsent(reply.requestId) {
            RoleMemberBuffer(groupId = reply.groupId, requestId = reply.requestId)
        }
        val isComplete = synchronized(buf) {
            for (pair in reply.pairs) {
                val existingSet = buf.mutableRoles[pair.memberId]
                if (existingSet != null) {
                    if (existingSet.add(pair.roleId)) {
                        buf.pairCount++
                        val _ = buf.dirtyMembers.add(pair.memberId)
                    }
                } else if (buf.mutableRoles.size < effectiveMaxMembersPerGroup) {
                    val newSet = LinkedHashSet<UUID>()
                    val _ = newSet.add(pair.roleId)
                    buf.mutableRoles[pair.memberId] = newSet
                    buf.pairCount++
                    val _ = buf.dirtyMembers.add(pair.memberId)
                } else {
                    buf.pairCount++
                }
            }
            reply.pairs.isEmpty() || buf.pairCount >= reply.totalPairs
        }
        if (isComplete) {
            synchronized(roleMemberPublishLock) {
                val currentExpected = activeRoleMemberRequests[reply.groupId]
                if (currentExpected != null && currentExpected != reply.requestId) return
                val _ = dirtyRoleMemberGroups.remove(reply.groupId, reply.requestId)
                val _ = roleMemberBuffers.remove(reply.requestId)
                val snapshot = synchronized(buf) { buildRoleMembersSnapshotLocked(buf) }
                groupRoleMembersBacking[reply.groupId] = snapshot
                _groupRoleMembers.value = groupRoleMembersBacking.toMap()
            }
            cancelRoleMembersFlushIfIdle()
        } else {
            val currentExpected = activeRoleMemberRequests[reply.groupId]
            if (currentExpected == null || currentExpected == reply.requestId) {
                dirtyRoleMemberGroups[reply.groupId] = reply.requestId
                scheduleRoleMembersFlush()
            }
        }
    }

    /**
     * Immediately publish any coalesced `GroupRoleMembersReply` snapshots.
     * Invoked automatically on the coalescing window and callable from deterministic unit tests.
     */
    fun flushPendingRoleMembers() {
        flushPendingRoleMembers(fromScheduledJob = false)
    }

    private fun scheduleRoleMembersFlush() {
        val coroutineScope = scope ?: return
        if (!roleMembersFlushScheduled.compareAndSet(false, true)) return
        synchronized(roleMembersFlushLock) {
            if (!roleMembersFlushScheduled.get()) return
            roleMembersFlushJob?.cancel()
            roleMembersFlushJob = coroutineScope.launch {
                delay(roleMembersFlushWindowMs)
                flushPendingRoleMembers(fromScheduledJob = true)
            }
        }
    }

    private fun cancelRoleMembersFlushIfIdle() {
        if (dirtyRoleMemberGroups.isNotEmpty()) return
        synchronized(roleMembersFlushLock) {
            if (dirtyRoleMemberGroups.isEmpty()) {
                roleMembersFlushScheduled.set(false)
                roleMembersFlushJob?.cancel()
                roleMembersFlushJob = null
            }
        }
    }

    private fun flushPendingRoleMembers(fromScheduledJob: Boolean) {
        synchronized(roleMembersFlushLock) {
            if (fromScheduledJob && !roleMembersFlushScheduled.get()) return
            roleMembersFlushScheduled.set(false)
            if (!fromScheduledJob) {
                roleMembersFlushJob?.cancel()
            }
            roleMembersFlushJob = null
        }
        if (dirtyRoleMemberGroups.isEmpty()) return
        val pending = dirtyRoleMemberGroups.entries.map { it.key to it.value }
        for ((groupId, reqId) in pending) {
            synchronized(roleMemberPublishLock) {
                if (!dirtyRoleMemberGroups.remove(groupId, reqId)) return@synchronized
                val expected = activeRoleMemberRequests[groupId]
                if (expected != null && expected != reqId) return@synchronized
                val buf = roleMemberBuffers[reqId] ?: return@synchronized
                val snapshot = synchronized(buf) { buildRoleMembersSnapshotLocked(buf) }
                groupRoleMembersBacking[groupId] = snapshot
                _groupRoleMembers.value = groupRoleMembersBacking.toMap()
            }
        }
    }

    private fun buildRoleMembersSnapshotLocked(buf: RoleMemberBuffer): Map<UUID, Set<UUID>> {
        if (buf.dirtyMembers.isNotEmpty()) {
            for (memberId in buf.dirtyMembers) {
                val roleSet = buf.mutableRoles[memberId] ?: continue
                buf.cachedSnapshots[memberId] = roleSet.toSet()
            }
            buf.dirtyMembers.clear()
        }
        return LinkedHashMap(buf.cachedSnapshots)
    }

    /**
     * Add and/or remove roles for [memberId] in [groupId] (`GroupRoleChanges`, Low 342).
     * Never removes `Everyone` (`NULL_UUID`) and never removes [ownerRoleId] from an owner or from self.
     */
    fun updateMemberRoles(
        groupId: UUID,
        memberId: UUID,
        addRoleIds: Set<UUID>,
        removeRoleIds: Set<UUID>,
        ownerRoleId: UUID = Messages.NULL_UUID,
        targetIsOwner: Boolean = false,
    ): Boolean {
        requireConnected()
        if (memberId == Messages.NULL_UUID) return false
        val protectOwnerRole = ownerRoleId != Messages.NULL_UUID && (targetIsOwner || memberId == agentId())
        val filteredAdd = addRoleIds.filter { it != Messages.NULL_UUID }
        val filteredRemove = removeRoleIds.filter { roleId ->
            roleId != Messages.NULL_UUID && !(protectOwnerRole && roleId == ownerRoleId)
        }
        val changes = ArrayList<GroupRoleChange>(filteredAdd.size + filteredRemove.size)
        for (roleId in filteredAdd) {
            val _ = changes.add(GroupRoleChange(roleId = roleId, memberId = memberId, add = true))
        }
        for (roleId in filteredRemove) {
            val _ = changes.add(GroupRoleChange(roleId = roleId, memberId = memberId, add = false))
        }
        if (changes.isEmpty()) return false
        for (chunk in changes.chunked(255)) {
            sendPacket(Messages.groupRoleChanges(agentId(), sessionId(), groupId, chunk))
        }
        synchronized(roleMemberPublishLock) {
            val currentGroupMap = groupRoleMembersBacking[groupId].orEmpty()
            val updatedMemberRoles = (currentGroupMap[memberId].orEmpty() + filteredAdd) - filteredRemove.toSet()
            groupRoleMembersBacking[groupId] = currentGroupMap + (memberId to updatedMemberRoles)
            _groupRoleMembers.value = groupRoleMembersBacking.toMap()
            requestGroupRoleMembers(groupId)
        }
        requestGroupRoles(groupId)
        return true
    }

    /** Create a new role in [groupId] (`GroupRoleUpdate`, `CREATE`). Returns the generated role UUID. */
    fun createGroupRole(
        groupId: UUID,
        name: String,
        title: String,
        description: String,
        powers: Long,
    ): UUID {
        requireConnected()
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Role name must not be empty" }
        val newRoleId = UUID.randomUUID()
        val action = GroupRoleUpdateAction(
            roleId = newRoleId,
            name = cleanName,
            description = description.trim(),
            title = title.trim(),
            powers = powers,
            updateType = GroupRoleUpdateType.CREATE,
        )
        sendPacket(Messages.groupRoleUpdate(agentId(), sessionId(), groupId, listOf(action)))
        requestGroupRoles(groupId)
        onSystemMessage("Created role \"$cleanName\"")
        return newRoleId
    }

    /** Update an existing role's properties and/or powers (`GroupRoleUpdate`). */
    fun updateGroupRole(
        groupId: UUID,
        roleId: UUID,
        name: String,
        title: String,
        description: String,
        powers: Long,
        updateType: GroupRoleUpdateType = GroupRoleUpdateType.UPDATE_ALL,
    ) {
        requireConnected()
        val action = GroupRoleUpdateAction(
            roleId = roleId,
            name = name.trim(),
            description = description.trim(),
            title = title.trim(),
            powers = powers,
            updateType = updateType,
        )
        sendPacket(Messages.groupRoleUpdate(agentId(), sessionId(), groupId, listOf(action)))
        requestGroupRoles(groupId)
        onSystemMessage("Updated role \"${name.trim().ifBlank { roleId.toString().take(8) }}\"")
    }

    /**
     * Delete a non-default role from [groupId] (`GroupRoleUpdate`, `DELETE`).
     * Refuses to delete `Everyone` (`NULL_UUID`) or [ownerRoleId].
     */
    fun deleteGroupRole(
        groupId: UUID,
        roleId: UUID,
        ownerRoleId: UUID = Messages.NULL_UUID,
    ): Boolean {
        requireConnected()
        if (roleId == Messages.NULL_UUID) return false
        if (ownerRoleId != Messages.NULL_UUID && roleId == ownerRoleId) return false
        val action = GroupRoleUpdateAction(
            roleId = roleId,
            name = "",
            description = "",
            title = "",
            powers = 0L,
            updateType = GroupRoleUpdateType.DELETE,
        )
        sendPacket(Messages.groupRoleUpdate(agentId(), sessionId(), groupId, listOf(action)))
        requestGroupRoles(groupId)
        onSystemMessage("Deleted group role")
        return true
    }

    /** Update group charter, insignia, fee, and enrollment settings (`UpdateGroupInfo`, Low 341). */
    fun updateGroupInfo(update: GroupInfoUpdate) {
        requireConnected()
        sendPacket(
            Messages.updateGroupInfo(
                agentId = agentId(),
                sessionId = sessionId(),
                groupId = update.groupId,
                charter = update.charter,
                showInList = update.showInList,
                insigniaId = update.insigniaId,
                membershipFee = update.membershipFee,
                openEnrollment = update.openEnrollment,
                allowPublish = update.allowPublish,
                maturePublish = update.maturePublish,
            ),
        )
        requestGroupProfile(update.groupId)
        onSystemMessage("Updated group info")
    }

    /** Create a new group (`CreateGroupRequest` -> `CreateGroupReply`, Low 339/340). */
    suspend fun createGroup(
        name: String,
        charter: String = "",
        showInList: Boolean = true,
        insigniaId: UUID = Messages.NULL_UUID,
        membershipFee: Int = 0,
        openEnrollment: Boolean = false,
        allowPublish: Boolean = true,
        maturePublish: Boolean = false,
    ): CreateGroupResult {
        requireConnected()
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Group name must not be empty" }
        val wait = CompletableDeferred<CreateGroupResult>()
        synchronized(createGroupLock) {
            pendingCreateGroup?.cancel()
            pendingCreateGroup = wait
        }
        sendPacket(
            Messages.createGroupRequest(
                agentId = agentId(),
                sessionId = sessionId(),
                name = cleanName,
                charter = charter,
                showInList = showInList,
                insigniaId = insigniaId,
                membershipFee = membershipFee,
                openEnrollment = openEnrollment,
                allowPublish = allowPublish,
                maturePublish = maturePublish,
            ),
        )
        val reply = try {
            withTimeoutOrNull(createGroupTimeoutMs) { wait.await() }
                ?: CreateGroupResult(
                    groupId = Messages.NULL_UUID,
                    success = false,
                    message = "Timed out waiting for group creation reply.",
                )
        } finally {
            synchronized(createGroupLock) {
                if (pendingCreateGroup === wait) {
                    pendingCreateGroup = null
                }
            }
        }
        if (reply.success) {
            requestAgentDataUpdate()
            onSystemMessage("Created group \"$cleanName\"")
        } else if (reply.message.isNotBlank()) {
            emitErrorNotice(SessionNoticeReason.GroupServerMessage(reply.message), reply.message)
        }
        return reply
    }

    /** Complete an in-flight [createGroup] call when `CreateGroupReply` (Low 340) arrives. */
    fun onCreateGroupReply(reply: Incoming.CreateGroupReply) {
        val result = CreateGroupResult(
            groupId = reply.groupId,
            success = reply.success,
            message = reply.message,
        )
        val wait = synchronized(createGroupLock) {
            val current = pendingCreateGroup
            pendingCreateGroup = null
            current
        }
        val _ = wait?.complete(result)
    }

    internal val currentMaxCachedGroups: Int get() = groupRoleMembersBacking.capacity
    internal val currentMaxMembersPerGroup: Int get() = effectiveMaxMembersPerGroup

    /** Update cached group and per-group member caps in place (e.g. after runtime device-tier reclassification). */
    fun updateLimits(
        maxCachedGroups: Int,
        maxMembersPerGroup: Int = effectiveMaxMembersPerGroup,
    ) {
        val clampedGroups = maxCachedGroups.coerceAtLeast(1)
        val clampedMembers = maxMembersPerGroup.coerceAtLeast(1)
        synchronized(roleMemberPublishLock) {
            effectiveMaxCachedGroups = clampedGroups
            effectiveMaxMembersPerGroup = clampedMembers
            groupRoleMembersBacking.updateMaxEntries(clampedGroups)
            _groupRoleMembers.value = groupRoleMembersBacking.toMap()
        }
    }

    /**
     * Evict cached role-member maps and stale in-flight buffers in response to memory trim signals.
     * - [MemoryTrimTier.MODERATE]: trims to half capacity while preserving [protectedGroupIds] and in-flight requests.
     * - [MemoryTrimTier.NORMAL]: evicts groups not in [protectedGroupIds] and not currently in-flight.
     * - [MemoryTrimTier.AGGRESSIVE]: clears all idle role-member maps while keeping actively in-flight requests.
     */
    fun trimCaches(tier: MemoryTrimTier, protectedGroupIds: Set<UUID> = emptySet()) {
        synchronized(roleMemberPublishLock) {
            val bufferIterator = roleMemberBuffers.entries.iterator()
            while (bufferIterator.hasNext()) {
                val (reqId, buf) = bufferIterator.next()
                val expected = activeRoleMemberRequests[buf.groupId]
                if (expected != null && expected != reqId) {
                    bufferIterator.remove()
                    val _ = dirtyRoleMemberGroups.remove(buf.groupId, reqId)
                }
            }
            val inFlightGroups = roleMemberBuffers.values.mapTo(HashSet()) { it.groupId }
            val changed = when (tier) {
                MemoryTrimTier.MODERATE -> {
                    val half = (groupRoleMembersBacking.capacity / 2).coerceAtLeast(1)
                    groupRoleMembersBacking.trimToSize(half) { groupId, _ ->
                        groupId in protectedGroupIds || groupId in inFlightGroups
                    }
                }

                MemoryTrimTier.NORMAL -> groupRoleMembersBacking.removeWhere { groupId, _ ->
                    groupId !in protectedGroupIds && groupId !in inFlightGroups
                }

                MemoryTrimTier.AGGRESSIVE -> groupRoleMembersBacking.removeWhere { groupId, _ ->
                    groupId !in inFlightGroups
                }
            }
            if (changed) {
                _groupRoleMembers.value = groupRoleMembersBacking.toMap()
            }
            val activeIterator = activeRoleMemberRequests.entries.iterator()
            while (activeIterator.hasNext()) {
                val (groupId, reqId) = activeIterator.next()
                if (!roleMemberBuffers.containsKey(reqId) && !groupRoleMembersBacking.containsKey(groupId)) {
                    activeIterator.remove()
                }
            }
        }
        cancelRoleMembersFlushIfIdle()
    }

    /** Cancel pending role-member flushes and clear cached state for a single [groupId] (e.g. on leave). */
    fun clearGroup(groupId: UUID) {
        synchronized(roleMemberPublishLock) {
            val _ = dirtyRoleMemberGroups.remove(groupId)
            activeRoleMemberRequests.remove(groupId)?.let { oldReq ->
                val _ = roleMemberBuffers.remove(oldReq)
            }
            val _ = groupRoleMembersBacking.remove(groupId)
            _groupRoleMembers.value = groupRoleMembersBacking.toMap()
            _groupBanLists.update { it - groupId }
        }
        cancelRoleMembersFlushIfIdle()
    }

    /** Clear all in-flight waits and cached state on disconnect/session reset. */
    fun clear() {
        synchronized(createGroupLock) {
            pendingCreateGroup?.cancel()
            pendingCreateGroup = null
        }
        synchronized(roleMembersFlushLock) {
            roleMembersFlushScheduled.set(false)
            roleMembersFlushJob?.cancel()
            roleMembersFlushJob = null
        }
        synchronized(roleMemberPublishLock) {
            dirtyRoleMemberGroups.clear()
            activeRoleMemberRequests.clear()
            roleMemberBuffers.clear()
            groupRoleMembersBacking.clear()
            _groupBanLists.value = emptyMap()
            _groupRoleMembers.value = emptyMap()
        }
    }

    companion object {
        const val BAN_ACTION_CREATE: Int = 1
        const val BAN_ACTION_DELETE: Int = 2
        private const val CREATE_GROUP_TIMEOUT_MS: Long = 10_000L
        internal const val DEFAULT_ROLE_MEMBERS_FLUSH_WINDOW_MS: Long = 75L

        /** Append `group_id=<uuid>` query parameter to a `GroupBanList` capability URL. */
        fun buildGroupBanListUrl(baseUrl: String, groupId: UUID): String {
            val separator = if ('?' in baseUrl) "&" else "?"
            return "${baseUrl}${separator}group_id=$groupId"
        }

        /** Encode a `GroupBanList` POST LLSD XML payload (`ban_action` + `ban_ids`). */
        fun encodeGroupBanRequest(banAction: Int, agentIds: List<UUID>): String {
            val payload = linkedMapOf<String, Any>(
                "ban_action" to banAction,
                "ban_ids" to agentIds,
            )
            return Llsd.toXml(payload)
        }

        /** Parse a `GroupBanList` GET LLSD XML response body into sorted [GroupBanEntry] items. */
        fun parseGroupBanListResponse(body: ByteArray): List<GroupBanEntry> {
            if (body.isEmpty()) return emptyList()
            val root = Llsd.parseXml(body).asLlsdMap() ?: return emptyList()
            val banMap = root["ban_list"].asLlsdMap() ?: return emptyList()
            val entries = ArrayList<GroupBanEntry>(banMap.size)
            for ((rawKey, rawValue) in banMap) {
                val parsedId = runCatching { UUID.fromString(rawKey.trim()) }.getOrNull() ?: continue
                if (parsedId == Messages.NULL_UUID) continue
                val detailMap = rawValue.asLlsdMap()
                val banDate = extractBanDateIso(detailMap?.get("ban_date"))
                val _ = entries.add(GroupBanEntry(agentId = parsedId, banDateIso = banDate))
            }
            return entries.sortedByDescending { it.banDateIso }
        }

        private fun extractBanDateIso(raw: Any?): String = when (raw) {
            is LlsdDate -> raw.iso
            is String -> raw.trim()
            is Int -> if (raw > 0) Instant.ofEpochSecond(raw.toLong()).toString() else ""
            is Double -> if (raw > 0.0) Instant.ofEpochSecond(raw.toLong()).toString() else ""
            else -> ""
        }
    }
}
