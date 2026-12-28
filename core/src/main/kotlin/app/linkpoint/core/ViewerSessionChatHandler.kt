package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ConferenceSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupModerationResult
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.GroupSessionParticipant
import app.linkpoint.core.model.MuteFlags
import app.linkpoint.core.model.NoticeAttachmentState
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.ImDialog
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.PresenceStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import java.util.UUID

/**
 * Internal domain delegate for Instant Messaging, Group Chat, Conference Chat,
 * and ChatterBox session / agent-list handling owned by [ViewerSession].
 */
internal class ViewerSessionChatHandler(
    private val session: ViewerSession,
) {
    fun onInstantMessage(m: Incoming.InstantMessage) {
        with(session) {
            val from = m.fromAgentId
            val text = m.message
            val isOffline = m.offline != 0
            val entryTs = if (isOffline && m.timestamp > 0L) m.timestamp * 1000L else clock()
            when (m.dialog) {
                ImDialog.MESSAGE_FROM_AGENT -> {
                    if (!m.fromGroup) {
                        noteTypingPeer(from, typing = false)
                        if (from != Messages.NULL_UUID && m.fromName.isNotBlank() && names[from].isNullOrBlank()) {
                            names[from] = m.fromName
                            _knownNames.value = names.toMap()
                        }
                        addChat(
                            ChatEntry(
                                nextId(),
                                ChatKind.IM,
                                from,
                                m.fromName,
                                text,
                                1,
                                m.sessionId,
                                false,
                                entryTs,
                                peerName = m.fromName.takeIf { it.isNotBlank() },
                            ),
                        )
                        if (!isOffline) {
                            maybeSendPresenceAutoReply(m, isMuted = false, addLocalEcho = true)
                        }
                    } else if (m.sessionId in _activeGroupSessions.value && text.isNotBlank()) {
                        appendGroupChatEntry(m.sessionId, from, m.fromName, text, outgoing = from == agentId)
                    }
                }

                ImDialog.BUSY_AUTO_RESPONSE -> {
                    if (!m.fromGroup && text.isNotBlank()) {
                        addChat(
                            ChatEntry(
                                nextId(),
                                ChatKind.IM,
                                from,
                                m.fromName,
                                "[Auto-Response] $text",
                                1,
                                m.sessionId,
                                false,
                                clock(),
                                peerName = m.fromName.takeIf { it.isNotBlank() },
                            ),
                        )
                    }
                }

                ImDialog.SESSION_INVITE -> {
                    if (m.sessionId == Messages.NULL_UUID) return
                    val isKnownConference = m.sessionId in _conferenceSessions.value
                    val isFormalGroup = !isKnownConference && (
                        m.fromGroup ||
                            _groups.value.any { it.id == m.sessionId } ||
                            m.sessionId in _activeGroupSessions.value
                        )
                    if (isFormalGroup) {
                        if (m.sessionId in _activeGroupSessions.value && text.isNotBlank()) {
                            appendGroupChatEntry(m.sessionId, from, m.fromName, text, outgoing = from == agentId)
                        }
                    } else if (!isMuted(m.sessionId, propertyFlag = MuteFlags.TEXT_CHAT)) {
                        val senderId = from.takeIf { it != Messages.NULL_UUID }
                        val senderName = m.fromName.ifBlank { senderId?.let { resolveConferenceParticipantName(it) } ?: "—" }
                        val parsedTitle = Messages.parseConferenceInviteTitle(m.binaryBucket, senderName)
                        handleIncomingConferenceInvitation(
                            confSessionId = m.sessionId,
                            senderId = senderId,
                            senderName = senderName,
                            sessionName = parsedTitle,
                            messageText = text.trim(),
                        )
                    }
                }

                ImDialog.SESSION_SEND -> {
                    if (m.sessionId != UUID(0, 0) && text.isNotBlank()) {
                        if (m.sessionId in _conferenceSessions.value) {
                            if (!isMuted(m.sessionId, propertyFlag = MuteFlags.TEXT_CHAT)) {
                                appendConferenceChatEntry(m.sessionId, from, m.fromName, text, outgoing = from == agentId)
                                if (from != Messages.NULL_UUID) {
                                    val resolvedName = m.fromName.ifBlank { resolveConferenceParticipantName(from) }
                                    _conferenceSessions.update { cur ->
                                        val existing = cur[m.sessionId] ?: return@update cur
                                        cur + (
                                            m.sessionId to existing.copy(
                                                participantIds = existing.participantIds + from,
                                                participantNames = existing.participantNames + (from to resolvedName),
                                            )
                                            )
                                    }
                                }
                            }
                        } else if (_offers.value.any { it is PendingOffer.ConferenceInvitation && it.sessionId == m.sessionId }) {
                            // Do not pollute formal group chat while an ad-hoc conference invitation is still pending.
                        } else {
                            appendGroupChatEntry(m.sessionId, from, m.fromName, text, outgoing = from == agentId)
                        }
                    }
                }

                ImDialog.MESSAGE_FROM_OBJECT -> {
                    addChat(ChatEntry(nextId(), ChatKind.OBJECT_IM, m.fromAgentId, m.fromName, text, 1, null, false, clock()))
                }

                ImDialog.INVENTORY_OFFERED, ImDialog.TASK_INVENTORY_OFFERED -> {
                    val cfg = _presenceConfig.value
                    val busyAutoDecline = cfg.status == PresenceStatus.BUSY && cfg.busyAutoDeclineInventory
                    val dndActive = _doNotDisturb.value
                    if (!isOffline && (busyAutoDecline || dndActive) && _state.value == ConnectionState.CONNECTED) {
                        val replyText = if (m.dialog == ImDialog.INVENTORY_OFFERED) cfg.activeAutoReplyText().orEmpty() else ""
                        autoDeclineInventoryOffer(m, replyText = replyText)
                        val reason = if (busyAutoDecline) "Busy" else "Do Not Disturb"
                        system("Auto-declined inventory offer from ${m.fromName} while $reason")
                        return
                    }
                    val parsed = Messages.parseInventoryOfferBucket(m.binaryBucket)
                    val offerId = if (m.sessionId != UUID(0, 0)) m.sessionId else UUID.randomUUID()
                    val offer = PendingOffer.InventoryOffer(
                        id = offerId,
                        fromName = m.fromName,
                        text = text,
                        fromId = from,
                        assetType = parsed.assetType,
                        objectId = parsed.objectId,
                        isTaskOffer = m.dialog == ImDialog.TASK_INVENTORY_OFFERED,
                        fromGroup = m.fromGroup,
                        isOffline = isOffline,
                    )
                    system("${m.fromName} offered you an item: $text")
                    _offers.update { list -> if (list.any { it.id == offer.id }) list else list + offer }
                    recordOfferNotification(offer)
                }

                ImDialog.GROUP_INVITATION -> {
                    val parsed = Messages.parseGroupInvitationBucket(m.binaryBucket)
                    val groupId = from
                    val knownGroupName = resolveGroupNameOrNull(groupId) ?: Messages.extractGroupNameFromInvitationText(text)
                    if (knownGroupName != null && groupId != UUID(0, 0)) {
                        groupNames[groupId] = knownGroupName
                        _knownGroupNames.value = groupNames.toMap()
                    } else if (groupId != UUID(0, 0)) {
                        requestGroupNames(listOf(groupId))
                    }
                    val displayGroup = knownGroupName ?: "—"
                    val offerId = if (m.sessionId != UUID(0, 0)) m.sessionId else UUID.randomUUID()
                    val invite = PendingOffer.GroupInvitation(
                        id = offerId,
                        fromName = m.fromName,
                        text = text,
                        groupId = groupId,
                        groupName = displayGroup,
                        membershipFee = parsed.membershipFee,
                        roleId = parsed.roleId,
                        useOfflineCap = parsed.useOfflineCap,
                    )
                    system("${m.fromName} invited you to join group $displayGroup")
                    _offers.update { list -> if (list.any { it.id == invite.id }) list else list + invite }
                    recordOfferNotification(invite)
                }

                ImDialog.GROUP_NOTICE -> {
                    // Ignore non-group synthetic packets without notice delimiter or notice binary bucket.
                    if (!m.fromGroup && m.binaryBucket.size < 18 && !text.contains('|')) return
                    val parsed = Messages.parseGroupNoticePayload(from, text, m.binaryBucket)
                    val resolvedGroupName = resolveGroupNameOrNull(parsed.groupId) ?: run {
                        if (parsed.groupId != UUID(0, 0)) requestGroupNames(listOf(parsed.groupId))
                        "—"
                    }
                    val noticeId = if (m.sessionId != UUID(0, 0)) m.sessionId else UUID.randomUUID()
                    val tsMs = if (m.timestamp > 0L) m.timestamp * 1000L else clock()
                    val notice = GroupNotice(
                        id = noticeId,
                        groupId = parsed.groupId,
                        groupName = resolvedGroupName,
                        senderName = m.fromName.ifBlank { "—" },
                        subject = parsed.subject.ifBlank { "Group Notice" },
                        body = parsed.body,
                        timestampMs = tsMs,
                        hasAttachment = parsed.hasAttachment,
                        attachmentAssetType = parsed.attachmentAssetType,
                        attachmentName = parsed.attachmentName,
                    )
                    _groupNotices.update { list ->
                        (listOf(notice) + list.filterNot { it.id == notice.id }).take(MAX_GROUP_NOTICES)
                    }
                    incrementUnreadNotice(parsed.groupId)
                    recordGroupNoticeNotification(notice)
                }

                ImDialog.LURE_USER -> {
                    val cfg = _presenceConfig.value
                    val isFriend = _friends.value.any { it.id == from }
                    val exemptFromBusyDecline = isFriend && cfg.busyExemptFriendsFromTpDecline
                    if (!isOffline &&
                        cfg.status == PresenceStatus.BUSY &&
                        cfg.busyAutoDeclineTp &&
                        !exemptFromBusyDecline &&
                        _state.value == ConnectionState.CONNECTED
                    ) {
                        circuit?.send(
                            Messages.instantMessage(
                                agentId = agentId,
                                sessionId = sessionId,
                                fromName = selfName ?: "",
                                toId = from,
                                text = cfg.activeAutoReplyText().orEmpty(),
                                dialog = ImDialog.DENY_LURE,
                                sessionIdForIm = m.sessionId,
                            ),
                        )
                        system("Auto-declined teleport offer from ${m.fromName} while Busy")
                    } else {
                        val lure = PendingOffer.Lure(m.sessionId, m.fromName, text, from)
                        val canAutoAccept = !isOffline &&
                            isFriend &&
                            cfg.autoAcceptFriendTp &&
                            _state.value == ConnectionState.CONNECTED &&
                            rlva.canAcceptTeleportLure(from) &&
                            checkManualTeleportAllowedWhileSeated()
                        if (canAutoAccept) {
                            system("Auto-accepted teleport offer from ${m.fromName}")
                            acceptOffer(lure)
                        } else {
                            system("${m.fromName} offered you a teleport: $text")
                            _offers.update { it + lure }
                            recordOfferNotification(lure)
                        }
                    }
                }

                ImDialog.TELEPORT_REQUEST -> {
                    val offerId = if (m.sessionId != UUID(0, 0)) m.sessionId else UUID.randomUUID()
                    val req = PendingOffer.TeleportRequest(
                        id = offerId,
                        fromName = m.fromName,
                        text = text,
                        fromId = from,
                    )
                    system("${m.fromName} requested a teleport: $text")
                    _offers.update { list -> if (list.any { it.id == req.id }) list else list + req }
                    recordOfferNotification(req)
                }

                ImDialog.MESSAGE_BOX -> {
                    if (text.isNotBlank()) {
                        onAlertMessage(
                            message = text,
                            modal = true,
                            senderName = m.fromName,
                            senderId = from.takeIf { it != Messages.NULL_UUID },
                        )
                    }
                }

                ImDialog.GOTO_URL -> {
                    val (prompt, url) = Messages.parseGotoUrlPayload(text, m.binaryBucket)
                    onLoadUrl(
                        objectName = m.fromName,
                        objectId = from,
                        ownerId = from,
                        ownerIsGroup = m.fromGroup,
                        message = prompt,
                        url = url,
                    )
                }

                ImDialog.FROM_TASK_AS_ALERT -> {
                    if (text.isNotBlank()) {
                        onAlertMessage(
                            message = text,
                            modal = false,
                            senderName = m.fromName,
                            senderId = from.takeIf { it != Messages.NULL_UUID },
                            senderIsObject = true,
                        )
                    }
                }

                ImDialog.FRIENDSHIP_ACCEPTED -> {
                    system("${m.fromName} accepted your friendship offer")
                    _friends.update { list -> if (list.any { it.id == from }) list else list + Friend(from, m.fromName, null, 0, 0) }
                    names[from] = m.fromName
                    knownNamesDirty.set(false)
                    _knownNames.value = names.toMap()
                }

                ImDialog.FRIENDSHIP_DECLINED -> system("${m.fromName} declined your friendship offer")

                ImDialog.GROUP_NOTICE_REQUESTED -> onGroupNoticeIm(m)

                ImDialog.FRIENDSHIP_OFFERED -> if (m.fromGroup) {
                    onGroupNoticeIm(m)
                } else {
                    system("${m.fromName} sent a friendship offer: $text")
                    val friendOffer = PendingOffer.Friend(m.sessionId, m.fromName, text, from)
                    _offers.update { it + friendOffer }
                    recordOfferNotification(friendOffer)
                }

                ImDialog.TYPING_START -> {
                    if (!m.fromGroup && !isOffline) noteTypingPeer(from, typing = true)
                }

                ImDialog.TYPING_STOP -> {
                    if (!m.fromGroup) noteTypingPeer(from, typing = false)
                }

                else -> Unit // other dialogs are not shown
            }
        }
    }

    private fun onGroupNoticeIm(m: Incoming.InstantMessage) {
        with(session) {
            val parsed = Messages.parseGroupNoticePayload(m.fromAgentId, m.message, m.binaryBucket)
            val resolvedGroupName = resolveGroupNameOrNull(parsed.groupId) ?: run {
                if (parsed.groupId != UUID(0, 0)) requestGroupNames(listOf(parsed.groupId))
                "—"
            }
            val noticeId = if (m.sessionId != UUID(0, 0)) m.sessionId else UUID.randomUUID()
            val tsMs = if (m.timestamp > 0L) m.timestamp * 1000L else clock()
            val subject = parsed.subject.ifBlank { "Group Notice" }
            val notice = GroupNotice(
                id = noticeId,
                groupId = parsed.groupId,
                groupName = resolvedGroupName,
                senderName = m.fromName.ifBlank { "—" },
                subject = subject,
                body = parsed.body,
                timestampMs = tsMs,
                hasAttachment = parsed.hasAttachment,
                attachmentAssetType = parsed.attachmentAssetType,
                attachmentName = parsed.attachmentName,
            )
            _groupNotices.update { list ->
                (listOf(notice) + list.filterNot { it.id == notice.id }).take(MAX_GROUP_NOTICES)
            }
        }
    }

    /** Ask [toId] to be friends. The answer arrives later as a friendship accepted/declined message. */

    fun appendGroupChatEntry(
        groupId: UUID,
        fromId: UUID?,
        fromName: String,
        text: String,
        outgoing: Boolean,
        fromLocalSend: Boolean = false,
    ) {
        with(session) {
            val now = clock()
            synchronized(chatBudgetLock) {
                var appendedEntry: GroupChatEntry? = null
                var evictedSingle: GroupChatEntry? = null
                var evictedMany: List<GroupChatEntry>? = null
                var lruEvictedGroups: MutableList<UUID>? = null
                _groupChat.update { cur ->
                    val existing = cur[groupId].orEmpty()
                    // Avoid duplicating our own optimistic outgoing message if the simulator echoes it back
                    // (tolerate minor negative wall-clock / NTP slews across threads).
                    if (!fromLocalSend && fromId != null && fromId == agentIdBacking) {
                        val recentSelf = existing.lastOrNull { it.outgoing && it.text == text && now - it.timestampMs in -2_000L..10_000L }
                        if (recentSelf != null) {
                            appendedEntry = null
                            return@update cur
                        }
                    }
                    val entry = GroupChatEntry(
                        id = nextId(),
                        groupId = groupId,
                        fromId = fromId,
                        fromName = fromName.ifBlank { "—" },
                        text = text,
                        outgoing = outgoing,
                        timestampMs = now,
                    )
                    appendedEntry = entry
                    val maxPerSession = effectiveMaxGroupChatPerSession
                    val updated: List<GroupChatEntry>
                    if (existing.size >= maxPerSession) {
                        val dropCount = (existing.size + 1) - maxPerSession
                        if (dropCount == 1) {
                            evictedSingle = existing[0]
                            evictedMany = null
                        } else {
                            evictedSingle = null
                            evictedMany = existing.subList(0, dropCount)
                        }
                        val nextList = ArrayList<GroupChatEntry>(maxPerSession)
                        val _ = nextList.addAll(existing.subList(dropCount, existing.size))
                        val _ = nextList.add(entry)
                        updated = nextList
                    } else {
                        evictedSingle = null
                        evictedMany = null
                        val nextList = ArrayList<GroupChatEntry>(existing.size + 1)
                        val _ = nextList.addAll(existing)
                        val _ = nextList.add(entry)
                        updated = nextList
                    }
                    val next = LinkedHashMap<UUID, List<GroupChatEntry>>(cur.size + 1)
                    for ((id, entries) in cur) {
                        if (id != groupId) {
                            next[id] = entries
                        }
                    }
                    next[groupId] = updated
                    val evictedSessions = if (next.size > effectiveMaxRetainedGroupChatSessions) ArrayList<UUID>(2) else null
                    pruneSessionMapLru(
                        map = next,
                        maxSessions = effectiveMaxRetainedGroupChatSessions,
                        protectedId = groupId,
                        activeIds = startedGroupSessions.keys,
                        evictedSessionsOut = evictedSessions,
                    )
                    lruEvictedGroups = evictedSessions
                    next
                }
                val entry = appendedEntry ?: return
                val budgetEviction = enforceGlobalGroupAndConferenceChatBudget(protectedGroupId = groupId)
                synchronized(unreadCursorLock) {
                    val muted = _mutedIds.value
                    val self = agentIdBacking
                    val groupMuted = isGroupMuted(groupId)
                    if (groupMuted) {
                        val prev = groupChatReadCursorIds[groupId] ?: 0L
                        if (entry.id > prev) {
                            groupChatReadCursorIds[groupId] = entry.id
                        }
                    }
                    val prevGroupCount = unreadGroupCountsBacking[groupId] ?: 0
                    var otherGroupChanged = false
                    var conferenceChanged = false

                    if (!groupMuted) {
                        if (isGroupChatEntryUnread(groupId, entry, self, muted, checkGroupMuted = false)) {
                            incrementUnreadMapCounter(unreadGroupCountsBacking, groupId)
                        }
                        evictedSingle?.let { evicted ->
                            if (isGroupChatEntryUnread(groupId, evicted, self, muted, checkGroupMuted = false)) {
                                val _ = decrementUnreadMapCounter(unreadGroupCountsBacking, groupId)
                            }
                        }
                        evictedMany?.let { evictedList ->
                            for (evicted in evictedList) {
                                if (isGroupChatEntryUnread(groupId, evicted, self, muted, checkGroupMuted = false)) {
                                    val _ = decrementUnreadMapCounter(unreadGroupCountsBacking, groupId)
                                }
                            }
                        }
                    }

                    lruEvictedGroups?.let { evictedSessions ->
                        for (evictedGroupId in evictedSessions) {
                            if (unreadGroupCountsBacking.remove(evictedGroupId) != null) {
                                otherGroupChanged = true
                            }
                        }
                    }

                    if (budgetEviction != null) {
                        val (bgGroupChanged, bgConfChanged) = applyBudgetEvictionLocked(budgetEviction, self, muted)
                        if (bgGroupChanged) otherGroupChanged = true
                        if (bgConfChanged) conferenceChanged = true
                    }

                    val groupChanged = otherGroupChanged || (unreadGroupCountsBacking[groupId] ?: 0) != prevGroupCount
                    publishChatUnreadChanges(
                        groupChanged = groupChanged,
                        conferenceChanged = conferenceChanged,
                    )
                }
            }
        }
    }

    fun resolveConferenceParticipantName(residentId: UUID): String {
        return with(session) {
            if (residentId == agentIdBacking) {
                login?.fullName?.takeIf { it.isNotBlank() }?.let { return it }
            }
            names[residentId]?.takeIf { it.isNotBlank() }?.let { return it }
            _friends.value.firstOrNull { it.id == residentId }?.name?.takeIf { it.isNotBlank() }?.let { return it }
            _nearby.value.firstOrNull { it.id == residentId }?.name?.takeIf { it.isNotBlank() }?.let { return it }
            return "—"
        }
    }

    fun handleIncomingConferenceInvitation(
        confSessionId: UUID,
        senderId: UUID?,
        senderName: String,
        sessionName: String?,
        messageText: String,
    ) {
        with(session) {
            val cleanSender = senderName.ifBlank { "—" }
            val resolvedTitle = sessionName?.takeIf { it.isNotBlank() } ?: "$cleanSender's Conference"
            if (senderId != null && senderId != Messages.NULL_UUID && cleanSender != "—" && names[senderId].isNullOrBlank()) {
                names[senderId] = cleanSender
                _knownNames.value = names.toMap()
            }
            if (confSessionId in _conferenceSessions.value) {
                if (!sessionName.isNullOrBlank()) {
                    _conferenceSessions.update { cur ->
                        val existing = cur[confSessionId] ?: return@update cur
                        val updatedNames = if (senderId != null && cleanSender != "—") {
                            existing.participantNames + (senderId to cleanSender)
                        } else {
                            existing.participantNames
                        }
                        val updatedIds = if (senderId != null) existing.participantIds + senderId else existing.participantIds
                        cur + (
                            confSessionId to existing.copy(
                                title = sessionName,
                                participantIds = updatedIds,
                                participantNames = updatedNames,
                            )
                            )
                    }
                }
                if (messageText.isNotEmpty()) {
                    appendConferenceChatEntry(
                        confSessionId = confSessionId,
                        fromId = senderId,
                        fromName = cleanSender,
                        text = messageText,
                        outgoing = senderId != null && senderId == agentIdBacking,
                    )
                }
                return
            }
            val invite = PendingOffer.ConferenceInvitation(
                id = confSessionId,
                fromName = cleanSender,
                text = messageText,
                sessionId = confSessionId,
                sessionName = resolvedTitle,
                fromId = senderId,
                initialParticipants = listOfNotNull(senderId),
            )
            var isNew = false
            _offers.update { list ->
                val existingIdx = list.indexOfFirst { it.id == invite.id }
                if (existingIdx >= 0) {
                    val existing = list[existingIdx]
                    if (existing is PendingOffer.ConferenceInvitation) {
                        val merged = existing.copy(
                            fromName = if (existing.fromName == "—" && cleanSender != "—") cleanSender else existing.fromName,
                            sessionName = sessionName?.takeIf { it.isNotBlank() } ?: existing.sessionName,
                            text = messageText.ifBlank { existing.text },
                            fromId = existing.fromId ?: senderId,
                        )
                        list.toMutableList().apply { set(existingIdx, merged) }
                    } else {
                        list
                    }
                } else {
                    isNew = true
                    list + invite
                }
            }
            if (isNew) {
                system("$cleanSender invited you to conference $resolvedTitle")
                recordOfferNotification(invite)
            }
        }
    }

    private fun parseOptionalLlsdBoolean(raw: Any?): Boolean? = when (raw) {
        is Boolean -> raw

        is Number -> raw.toInt() != 0

        is String -> when (raw.trim().lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }

        else -> null
    }

    fun handleChatterBoxAgentListUpdates(body: Map<String, Any?>) {
        with(session) {
            val sid = body["session_id"] as? UUID ?: return
            if (sid == Messages.NULL_UUID) return
            val updatesMap = body["agent_updates"].asLlsdMap() ?: return
            if (sid in _conferenceSessions.value) {
                val entered = LinkedHashMap<UUID, String>()
                val left = HashSet<UUID>()
                val unknownIds = ArrayList<UUID>()
                for ((key, rawInfo) in updatesMap) {
                    val aid = runCatching { UUID.fromString(key) }.getOrNull() ?: continue
                    if (aid == Messages.NULL_UUID) continue
                    val entry = rawInfo.asLlsdMap()
                    val transition = entry?.get("transition")?.toString()?.uppercase()
                    if (transition == "LEAVE") {
                        val _ = left.add(aid)
                    } else {
                        val explicitName = (entry?.get("name") ?: entry?.get("info").asLlsdMap()?.get("name"))
                            ?.toString()?.takeIf { it.isNotBlank() }
                        val resolved = explicitName ?: resolveConferenceParticipantName(aid)
                        entered[aid] = resolved
                        if (resolved == "—") {
                            val _ = unknownIds.add(aid)
                        }
                    }
                }
                if (entered.isEmpty() && left.isEmpty()) return
                _conferenceSessions.update { cur ->
                    val existing = cur[sid] ?: return@update cur
                    val updatedIds = (existing.participantIds - left) + entered.keys
                    val updatedNames = existing.participantNames.toMutableMap().apply {
                        for ((id, name) in entered) {
                            if (name != "—" || !containsKey(id)) put(id, name)
                        }
                    }
                    cur + (sid to existing.copy(participantIds = updatedIds, participantNames = updatedNames))
                }
                if (unknownIds.isNotEmpty() && _state.value == ConnectionState.CONNECTED) {
                    requestNames(unknownIds)
                }
                return
            }

            val isKnownGroup = sid in _activeGroupSessions.value ||
                startedGroupSessions.containsKey(sid)
            if (!isKnownGroup) return

            val maxParticipants = tierDefaults.groupSessionRosterMaxParticipantsPerGroup.coerceAtLeast(1)
            val nameLookupCap = tierDefaults.groupRosterInitialNameLookupCap.coerceAtLeast(1)
            val selfIdSnapshot = agentIdBacking
            val unknownIds = LinkedHashSet<UUID>()
            var changed = false
            synchronized(groupSessionRosterLock) {
                val existingGroup = groupSessionRostersBacking[sid].orEmpty()
                val updatedGroup = LinkedHashMap<UUID, GroupSessionParticipant>(existingGroup)
                for ((key, rawInfo) in updatesMap) {
                    val aid = runCatching { UUID.fromString(key) }.getOrNull() ?: continue
                    if (aid == Messages.NULL_UUID) continue
                    val entry = rawInfo.asLlsdMap()
                    val transition = entry?.get("transition")?.toString()?.uppercase()
                    if (transition == "LEAVE") {
                        if (updatedGroup.remove(aid) != null) {
                            changed = true
                        }
                    } else {
                        val existing = updatedGroup[aid]
                        val info = entry?.get("info").asLlsdMap()
                        val isModerator = parseOptionalLlsdBoolean(info?.get("is_moderator") ?: entry?.get("is_moderator"))
                            ?: existing?.isModerator
                            ?: false
                        val mutesMap = (info?.get("mutes") ?: entry?.get("mutes")).asLlsdMap()
                        val isTextMuted = parseOptionalLlsdBoolean(mutesMap?.get("text"))
                            ?: existing?.isTextMuted
                            ?: false
                        val isVoiceMuted = parseOptionalLlsdBoolean(mutesMap?.get("voice"))
                            ?: existing?.isVoiceMuted
                            ?: false
                        val explicitName = (entry?.get("name") ?: info?.get("name"))
                            ?.toString()?.trim()?.takeIf { it.isNotBlank() }
                        val resolvedName = explicitName
                            ?: existing?.name?.takeIf { it.isNotBlank() && it != "—" }
                            ?: resolveConferenceParticipantName(aid)
                        val nextParticipant = GroupSessionParticipant(
                            agentId = aid,
                            name = resolvedName,
                            isModerator = isModerator,
                            isTextMuted = isTextMuted,
                            isVoiceMuted = isVoiceMuted,
                        )
                        if (existing != nextParticipant) {
                            updatedGroup[aid] = nextParticipant
                            changed = true
                        }
                        if (resolvedName == "—") {
                            val _ = unknownIds.add(aid)
                        }
                    }
                }
                if (updatedGroup.size > maxParticipants) {
                    trimParticipantsMapToCap(updatedGroup, maxParticipants, selfIdSnapshot)
                    changed = true
                }
                if (changed) {
                    groupSessionRostersBacking[sid] = updatedGroup.toMap()
                    _groupSessionRosters.value = groupSessionRostersBacking.toMap()
                }
                if (unknownIds.isNotEmpty()) {
                    val _ = unknownIds.retainAll(updatedGroup.keys)
                }
            }
            if (unknownIds.isNotEmpty() && _state.value == ConnectionState.CONNECTED) {
                requestNames(unknownIds.take(nameLookupCap))
            }
        }
    }

    fun handleChatterBoxForceClose(body: Map<String, Any?>) {
        with(session) {
            val sid = body["session_id"] as? UUID ?: return
            val reason = (body["reason"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            val removedConf = _conferenceSessions.value[sid]
            if (removedConf != null) {
                _conferenceSessions.update { it - sid }
                synchronized(unreadCursorLock) { conferenceReadCursorIds.remove(sid) }
                recomputeChatUnreadState()
                val suffix = reason?.let { ": $it" }.orEmpty()
                system("Conference \"${removedConf.title}\" closed$suffix")
            }
            val hadPendingInvite = _offers.value.any { it is PendingOffer.ConferenceInvitation && it.sessionId == sid }
            if (hadPendingInvite) {
                _offers.update { list -> list.filterNot { it is PendingOffer.ConferenceInvitation && it.sessionId == sid } }
                resolveNotificationsByReference(sid.toString(), NotificationStatus.EXPIRED, "Closed")
            }
            synchronized(groupSessionOrder) {
                if (groupSessionOrder.remove(sid)) {
                    _activeGroupSessions.value = groupSessionOrder.toSet()
                }
            }
            val _ = startedGroupSessions.remove(sid)
            unmarkGroupSessionReady(sid)
            synchronized(groupSessionRosterLock) {
                if (groupSessionRostersBacking.remove(sid) != null) {
                    _groupSessionRosters.value = groupSessionRostersBacking.toMap()
                }
            }
        }
    }

    fun appendConferenceChatEntry(
        confSessionId: UUID,
        fromId: UUID?,
        fromName: String,
        text: String,
        outgoing: Boolean,
        fromLocalSend: Boolean = false,
    ) {
        with(session) {
            val now = clock()
            synchronized(chatBudgetLock) {
                var appendedEntry: ConferenceChatEntry? = null
                var evictedSingle: ConferenceChatEntry? = null
                var evictedMany: List<ConferenceChatEntry>? = null
                var lruEvictedConferences: MutableList<UUID>? = null
                _conferenceChat.update { cur ->
                    val existing = cur[confSessionId].orEmpty()
                    if (!fromLocalSend && fromId != null && fromId == agentIdBacking) {
                        val recentSelf = existing.lastOrNull { it.outgoing && it.text == text && now - it.timestampMs in -2_000L..10_000L }
                        if (recentSelf != null) {
                            appendedEntry = null
                            return@update cur
                        }
                    }
                    val entry = ConferenceChatEntry(
                        id = nextId(),
                        sessionId = confSessionId,
                        fromId = fromId,
                        fromName = fromName.ifBlank { "—" },
                        text = text,
                        outgoing = outgoing,
                        timestampMs = now,
                    )
                    appendedEntry = entry
                    val maxPerSession = effectiveMaxGroupChatPerSession
                    val updated: List<ConferenceChatEntry>
                    if (existing.size >= maxPerSession) {
                        val dropCount = (existing.size + 1) - maxPerSession
                        if (dropCount == 1) {
                            evictedSingle = existing[0]
                            evictedMany = null
                        } else {
                            evictedSingle = null
                            evictedMany = existing.subList(0, dropCount)
                        }
                        val nextList = ArrayList<ConferenceChatEntry>(maxPerSession)
                        val _ = nextList.addAll(existing.subList(dropCount, existing.size))
                        val _ = nextList.add(entry)
                        updated = nextList
                    } else {
                        evictedSingle = null
                        evictedMany = null
                        val nextList = ArrayList<ConferenceChatEntry>(existing.size + 1)
                        val _ = nextList.addAll(existing)
                        val _ = nextList.add(entry)
                        updated = nextList
                    }
                    val next = LinkedHashMap<UUID, List<ConferenceChatEntry>>(cur.size + 1)
                    for ((id, entries) in cur) {
                        if (id != confSessionId) {
                            next[id] = entries
                        }
                    }
                    next[confSessionId] = updated
                    val evictedSessions = if (next.size > effectiveMaxRetainedConferenceChatSessions) ArrayList<UUID>(2) else null
                    pruneSessionMapLru(
                        map = next,
                        maxSessions = effectiveMaxRetainedConferenceChatSessions,
                        protectedId = confSessionId,
                        activeIds = _conferenceSessions.value.keys,
                        evictedSessionsOut = evictedSessions,
                    )
                    lruEvictedConferences = evictedSessions
                    next
                }
                val entry = appendedEntry ?: return
                val budgetEviction = enforceGlobalGroupAndConferenceChatBudget(protectedConferenceId = confSessionId)
                synchronized(unreadCursorLock) {
                    val activeConferences = _conferenceSessions.value.keys
                    val muted = _mutedIds.value
                    val self = agentIdBacking
                    val isActive = confSessionId in activeConferences
                    val prevConfCount = unreadConferenceCountsBacking[confSessionId] ?: 0
                    var groupChanged = false
                    var otherConfChanged = false

                    if (isActive) {
                        if (isConferenceChatEntryUnread(confSessionId, entry, activeConferences, self, muted, checkActive = false)) {
                            incrementUnreadMapCounter(unreadConferenceCountsBacking, confSessionId)
                        }
                        evictedSingle?.let { evicted ->
                            if (isConferenceChatEntryUnread(confSessionId, evicted, activeConferences, self, muted, checkActive = false)) {
                                val _ = decrementUnreadMapCounter(unreadConferenceCountsBacking, confSessionId)
                            }
                        }
                        evictedMany?.let { evictedList ->
                            for (evicted in evictedList) {
                                if (isConferenceChatEntryUnread(confSessionId, evicted, activeConferences, self, muted, checkActive = false)) {
                                    val _ = decrementUnreadMapCounter(unreadConferenceCountsBacking, confSessionId)
                                }
                            }
                        }
                    }

                    lruEvictedConferences?.let { evictedSessions ->
                        for (evictedConfId in evictedSessions) {
                            if (unreadConferenceCountsBacking.remove(evictedConfId) != null) {
                                otherConfChanged = true
                            }
                        }
                    }

                    if (budgetEviction != null) {
                        val (bgGroupChanged, bgConfChanged) = applyBudgetEvictionLocked(budgetEviction, self, muted)
                        if (bgGroupChanged) groupChanged = true
                        if (bgConfChanged) otherConfChanged = true
                    }

                    val conferenceChanged = otherConfChanged || (unreadConferenceCountsBacking[confSessionId] ?: 0) != prevConfCount
                    publishChatUnreadChanges(
                        groupChanged = groupChanged,
                        conferenceChanged = conferenceChanged,
                    )
                }
            }
        }
    }

    internal fun parseChatSessionResponse(bodyBytes: ByteArray): Pair<Map<String, Any?>?, app.linkpoint.core.voice.VoiceChannelInfo?> {
        if (bodyBytes.isEmpty()) return null to null
        val parsed = runCatching { Llsd.parseXml(bodyBytes) }.getOrNull().asLlsdMap() ?: return null to null
        val channelInfo = app.linkpoint.core.voice.VoiceChannelInfo.parse(parsed["voice_channel_info"])
            ?: app.linkpoint.core.voice.VoiceChannelInfo.parse(parsed)
        return parsed to channelInfo
    }

    fun parseGroupPowers(raw: Any?): Long = when (raw) {
        is Number -> raw.toLong()

        is ByteArray -> {
            var acc = 0L
            for (i in 0 until minOf(raw.size, 8)) {
                acc = (acc shl 8) or (raw[i].toLong() and 0xFFL)
            }
            acc
        }

        is String -> raw.trim().let { s ->
            if (s.startsWith("0x", ignoreCase = true)) {
                s.substring(2).toULongOrNull(16)?.toLong() ?: 0L
            } else {
                s.toLongOrNull() ?: s.toULongOrNull()?.toLong() ?: 0L
            }
        }

        else -> 0L
    }

    internal suspend fun postChatSessionRequest(
        capUrl: String,
        method: String,
        groupSessionId: UUID,
        params: Any? = null,
    ): ViewerSession.ChatSessionRequestResult {
        return with(session) {
            val requestMap = LinkedHashMap<String, Any>(3)
            requestMap["method"] = method
            requestMap["session-id"] = groupSessionId
            when (params) {
                is List<*> -> if (params.isNotEmpty()) requestMap["params"] = params
                is Map<*, *> -> if (params.isNotEmpty()) requestMap["params"] = params
                null -> Unit
                else -> requestMap["params"] = params
            }
            val payload = Llsd.toXml(requestMap)
            return try {
                val r = http.post(capUrl, payload.toByteArray(), "application/llsd+xml", mapOf("Accept" to "application/llsd+xml"), 15_000)
                if (!r.ok) {
                    return ViewerSession.ChatSessionRequestResult(
                        ok = false,
                        httpCode = r.status,
                        errorDetail = "ChatSessionRequest failed (HTTP ${r.status})",
                    )
                }
                val (parsed, channelInfo) = parseChatSessionResponse(r.body)
                ViewerSession.ChatSessionRequestResult(ok = true, body = parsed, voiceChannelInfo = channelInfo, httpCode = r.status)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ViewerSession.ChatSessionRequestResult(
                    ok = false,
                    errorDetail = e.message?.takeIf { it.isNotBlank() },
                )
            }
        }
    }

    /**
     * Evaluates whether the local resident currently has moderation authority for [groupId] via
     * either the live `is_moderator` flag or [GroupPowers.SESSION_MODERATE].
     */
    fun isLocalGroupModerator(groupId: UUID): Boolean = with(session) {
        app.linkpoint.core.model.isLocalGroupModerator(
            groupId = groupId,
            selfId = selfId,
            groups = _groups.value,
            liveRoster = _groupSessionRosters.value[groupId].orEmpty(),
        )
    }

    /**
     * Request a simulator-enforced group chat text and/or voice mute update for [targetAgentId]
     * via `ChatSessionRequest` (`method = "mute update"`).
     */
    suspend fun setGroupParticipantMute(
        groupId: UUID,
        targetAgentId: UUID,
        muteText: Boolean,
        muteVoice: Boolean,
    ): GroupModerationResult {
        return with(session) {
            if (_state.value != ConnectionState.CONNECTED) {
                return GroupModerationResult(ok = false, errorMessage = "Not connected to the grid.")
            }
            if (groupId == Messages.NULL_UUID || targetAgentId == Messages.NULL_UUID) {
                return GroupModerationResult(ok = false, errorMessage = "Invalid group or participant.")
            }
            if (targetAgentId == agentIdBacking) {
                return GroupModerationResult(ok = false, errorMessage = "You cannot group-mute yourself.")
            }
            val capUrl = _capabilities.value["ChatSessionRequest"]?.takeIf { it.isNotBlank() }
                ?: return GroupModerationResult(
                    ok = false,
                    errorMessage = "Group moderation is unavailable on this region.",
                )
            val params = linkedMapOf<String, Any>(
                "agent_id" to targetAgentId,
                "mute_info" to linkedMapOf<String, Any>(
                    "text" to muteText,
                    "voice" to muteVoice,
                ),
            )
            val res = postChatSessionRequest(capUrl, "mute update", groupId, params)
            if (!res.ok) {
                return GroupModerationResult(
                    ok = false,
                    errorMessage = "The simulator rejected the group mute update.",
                )
            }
            val explicitError = res.body?.get("error")?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val explicitSuccess = parseOptionalLlsdBoolean(res.body?.get("success"))
            if (explicitError != null || explicitSuccess == false) {
                return GroupModerationResult(
                    ok = false,
                    errorMessage = explicitError ?: "The simulator rejected the group mute update.",
                )
            }
            val maxParticipants = tierDefaults.groupSessionRosterMaxParticipantsPerGroup.coerceAtLeast(1)
            val selfIdSnapshot = agentIdBacking
            synchronized(groupSessionRosterLock) {
                val groupMap = LinkedHashMap<UUID, GroupSessionParticipant>(groupSessionRostersBacking[groupId].orEmpty())
                val existing = groupMap[targetAgentId]
                val updatedParticipant = (
                    existing ?: GroupSessionParticipant(
                        agentId = targetAgentId,
                        name = resolveConferenceParticipantName(targetAgentId),
                    )
                    ).copy(
                    isTextMuted = muteText,
                    isVoiceMuted = muteVoice,
                )
                groupMap[targetAgentId] = updatedParticipant
                if (groupMap.size > maxParticipants) {
                    trimParticipantsMapToCap(groupMap, maxParticipants, selfIdSnapshot)
                }
                groupSessionRostersBacking[groupId] = groupMap.toMap()
                _groupSessionRosters.value = groupSessionRostersBacking.toMap()
            }
            return GroupModerationResult(ok = true)
        }
    }
}
