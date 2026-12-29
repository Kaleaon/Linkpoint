package app.linkpoint.viewer

import app.linkpoint.core.mcp.McpPendingApproval
import app.linkpoint.core.mcp.McpToolCategory
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ExperiencePermissionPrompt
import app.linkpoint.core.model.ExperienceSummary
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.RadarPresenceEvent
import app.linkpoint.core.model.RadarPresenceTransition
import app.linkpoint.core.model.RadarPresenceZone
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.core.model.ScriptTeleportRequestEvent
import app.linkpoint.viewer.audio.AudioSettings
import app.linkpoint.viewer.audio.SpokenAlertEvent
import app.linkpoint.viewer.audio.UiSoundEffect
import app.linkpoint.viewer.audio.UiSoundPolicy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class ForegroundAlertRouterTest {

    private data class SoundCall(
        val effect: UiSoundEffect,
        val senderId: UUID?,
        val respectDoNotDisturb: Boolean,
    )

    private class RouterFixture(
        scope: TestScope,
        initialChat: List<ChatEntry> = emptyList(),
        initialGroupChat: Map<UUID, List<GroupChatEntry>> = emptyMap(),
        initialConferenceChat: Map<UUID, List<ConferenceChatEntry>> = emptyMap(),
        initialOffers: List<PendingOffer> = emptyList(),
        initialDialogs: List<ScriptDialog> = emptyList(),
        initialScriptPermissions: List<ScriptPermissionPrompt> = emptyList(),
        initialPaymentNotices: List<PaymentNotice> = emptyList(),
        initialGroupNotices: List<GroupNotice> = emptyList(),
        initialMcpPendingApprovals: List<McpPendingApproval> = emptyList(),
        initialExperiencePermissions: List<ExperiencePermissionPrompt> = emptyList(),
        val policy: UiSoundPolicy? = null,
        val settings: MutableStateFlow<AudioSettings> = MutableStateFlow(AudioSettings(uiSoundsOn = true)),
        val doNotDisturb: MutableStateFlow<Boolean> = MutableStateFlow(false),
        val mutedIds: MutableStateFlow<Set<UUID>> = MutableStateFlow(emptySet()),
        val keywordMatcherProvider: () -> KeywordAlertMatcher? = { null },
        val isGroupMuted: (UUID) -> Boolean = { false },
        val isMcpApprovalsEnabled: () -> Boolean = { true },
        val isInPictureInPictureMode: () -> Boolean = { false },
    ) {
        val chat = MutableStateFlow(initialChat)
        val groupChat = MutableStateFlow(initialGroupChat)
        val conferenceChat = MutableStateFlow(initialConferenceChat)
        val offers = MutableStateFlow(initialOffers)
        val dialogs = MutableStateFlow(initialDialogs)
        val scriptPermissions = MutableStateFlow(initialScriptPermissions)
        val paymentNotices = MutableStateFlow(initialPaymentNotices)
        val groupNotices = MutableStateFlow(initialGroupNotices)
        val mcpPendingApprovals = MutableStateFlow(initialMcpPendingApprovals)
        val experiencePermissions = MutableStateFlow(initialExperiencePermissions)
        val scriptTeleportRequests = MutableSharedFlow<ScriptTeleportRequestEvent>(extraBufferCapacity = 8)
        val played = mutableListOf<SoundCall>()
        val playedChannels = mutableListOf<AlertBackgroundChannel?>()

        val router = ForegroundAlertRouter(
            scope = scope.backgroundScope,
            chat = chat,
            groupChat = groupChat,
            conferenceChat = conferenceChat,
            offers = offers,
            dialogs = dialogs,
            scriptPermissions = scriptPermissions,
            paymentNotices = paymentNotices,
            groupNotices = groupNotices,
            scriptTeleportRequests = scriptTeleportRequests,
            playSound = { effect, senderId, respectDnd, channel, cooldownBucket ->
                val allowed = policy?.shouldPlay(
                    effect = effect,
                    settings = settings.value,
                    doNotDisturb = doNotDisturb.value,
                    respectDoNotDisturb = respectDnd,
                    senderId = senderId,
                    mutedIds = mutedIds.value,
                    cooldownBucket = cooldownBucket,
                ) ?: true
                if (allowed) {
                    played += SoundCall(effect, senderId, respectDnd)
                    playedChannels += channel
                }
            },
            keywordMatcherProvider = keywordMatcherProvider,
            isGroupMuted = isGroupMuted,
            mcpPendingApprovals = mcpPendingApprovals,
            isMcpApprovalsEnabled = isMcpApprovalsEnabled,
            isInPictureInPictureMode = isInPictureInPictureMode,
            experiencePermissions = experiencePermissions,
        )
    }

    @Test
    fun `live group notice emits one GROUP_NOTICE chime and zero ALERT chimes while displaying toast`() = runTest {
        val fixture = RouterFixture(this)
        fixture.router.start()
        runCurrent()

        val coordinator = NotificationPresentationCoordinator(
            scope = backgroundScope,
            isDoNotDisturb = { false },
            onPlayAlertSound = { record -> fixture.router.onNotificationPresented(record) },
            onMarkNotificationRead = {},
            toastAutoDismissMs = 6_000L,
        )

        val groupId = UUID.randomUUID()
        val noticeId = UUID.randomUUID()
        val notice = GroupNotice(
            id = noticeId,
            groupId = groupId,
            groupName = "Caledon Arts",
            senderName = "Aria",
            subject = "Gallery Opening",
            body = "Join us tonight!",
            timestampMs = 5_000L,
        )
        val record = NotificationRecord(
            id = "gn_$noticeId",
            category = NotificationCategory.ACTIONABLE,
            kind = NotificationKind.GROUP_NOTICE,
            title = notice.subject,
            subtitle = "Caledon Arts · From Aria",
            body = notice.body,
            timestampMs = 5_000L,
            status = NotificationStatus.UNREAD,
            groupId = groupId.toString(),
        )

        fixture.groupNotices.value = listOf(notice)
        coordinator.onLiveNotification(record)
        runCurrent()

        assertEquals(listOf(record), coordinator.activeAlertToasts.value)
        assertEquals(
            listOf(SoundCall(UiSoundEffect.GROUP_NOTICE, groupId, true)),
            fixture.played,
        )
        assertEquals(0, fixture.played.count { it.effect == UiSoundEffect.ALERT })
    }

    @Test
    fun `muted group ID suppresses group notice chime without breaking toast coalescing`() = runTest {
        var now = 10_000L
        val mutedGroupId = UUID.randomUUID()
        val policy = UiSoundPolicy(clockMs = { now })
        val fixture = RouterFixture(
            scope = this,
            policy = policy,
            mutedIds = MutableStateFlow(setOf(mutedGroupId)),
        )
        fixture.router.start()
        runCurrent()

        val coordinator = NotificationPresentationCoordinator(
            scope = backgroundScope,
            isDoNotDisturb = { false },
            onPlayAlertSound = { record -> fixture.router.onNotificationPresented(record) },
            onMarkNotificationRead = {},
            clockMs = { now },
            toastAutoDismissMs = 6_000L,
        )

        val notice1 = GroupNotice(
            id = UUID.randomUUID(),
            groupId = mutedGroupId,
            groupName = "Muted Group",
            senderName = "Host",
            subject = "Weekly Event",
            body = "Starts now",
            timestampMs = now,
        )
        val record1 = NotificationRecord(
            id = "gn1",
            category = NotificationCategory.ACTIONABLE,
            kind = NotificationKind.GROUP_NOTICE,
            title = "Weekly Event",
            subtitle = "Muted Group",
            body = "Starts now",
            timestampMs = now,
            status = NotificationStatus.UNREAD,
            groupId = mutedGroupId.toString(),
        )
        val record2 = record1.copy(id = "gn2")

        fixture.groupNotices.value = listOf(notice1)
        coordinator.onLiveNotification(record1)
        now += 1_000L
        coordinator.onLiveNotification(record2)
        runCurrent()

        assertTrue("Muted group ID must suppress GROUP_NOTICE chime", fixture.played.isEmpty())
        assertEquals(1, coordinator.activeAlertToasts.value.size)
        assertEquals("gn1", coordinator.activeAlertToasts.value.first().id)
    }

    @Test
    fun `initial state replay seeds seen IDs without playing historical chimes across all flows`() = runTest {
        val groupId = UUID.randomUUID()
        val confId = UUID.randomUUID()
        val senderId = UUID.randomUUID()
        val objectId = UUID.randomUUID()
        val taskId = UUID.randomUUID()

        val initialChat = listOf(ChatEntry(1L, ChatKind.IM, senderId, "Alice", "Old IM", timestampMs = 1_000L))
        val initialGroupChat = mapOf(groupId to listOf(GroupChatEntry(1L, groupId, senderId, "Alice", "Old group", timestampMs = 1_000L)))
        val initialConf = mapOf(confId to listOf(ConferenceChatEntry(1L, confId, senderId, "Alice", "Old conf", timestampMs = 1_000L)))
        val initialOffers = listOf(PendingOffer.Lure(UUID.randomUUID(), "Alice", "Old lure", senderId))
        val initialDialogs = listOf(
            ScriptDialog(objectId, "Kiosk", "Owner", "Old menu", -10, UUID.randomUUID(), listOf("OK"), receivedAt = 1_000L),
        )
        val initialPerms = listOf(
            ScriptPermissionPrompt(taskId, UUID.randomUUID(), "Vendor", "Owner", ScriptPermissionPrompt.PERM_DEBIT, receivedAt = 1_000L),
        )
        val initialPayments = listOf(
            PaymentNotice(1L, PaymentDirection.INCOMING, PaymentStatus.RECEIVED, senderId, "Alice", true, amount = 10, timestampMs = 1_000L),
        )
        val initialNotices = listOf(
            GroupNotice(UUID.randomUUID(), groupId, "Group", "Alice", "Old", "Body", timestampMs = 1_000L),
        )

        val fixture = RouterFixture(
            scope = this,
            initialChat = initialChat,
            initialGroupChat = initialGroupChat,
            initialConferenceChat = initialConf,
            initialOffers = initialOffers,
            initialDialogs = initialDialogs,
            initialScriptPermissions = initialPerms,
            initialPaymentNotices = initialPayments,
            initialGroupNotices = initialNotices,
        )
        fixture.router.start()
        runCurrent()

        assertTrue("Initial replay must emit zero sounds", fixture.played.isEmpty())

        // Now emit one new live event on conference chat, dialogs, and script permissions.
        val newConfSender = UUID.randomUUID()
        val newDialogObject = UUID.randomUUID()
        val newPermTask = UUID.randomUUID()

        fixture.conferenceChat.value = mapOf(
            confId to (initialConf.getValue(confId) + ConferenceChatEntry(2L, confId, newConfSender, "Bob", "Live conf", timestampMs = 2_000L)),
        )
        fixture.dialogs.value = initialDialogs + ScriptDialog(
            newDialogObject,
            "Menu",
            "Owner",
            "Live dialog",
            -20,
            UUID.randomUUID(),
            listOf("Go"),
            receivedAt = 2_000L,
        )
        fixture.scriptPermissions.value = initialPerms + ScriptPermissionPrompt(
            newPermTask,
            UUID.randomUUID(),
            "ATM",
            "Owner",
            ScriptPermissionPrompt.PERM_DEBIT,
            receivedAt = 2_000L,
        )
        runCurrent()

        assertEquals(
            setOf(
                SoundCall(UiSoundEffect.IM_RECEIVED, newConfSender, true),
                SoundCall(UiSoundEffect.ALERT, newDialogObject, true),
                SoundCall(UiSoundEffect.ALERT, newPermTask, true),
            ),
            fixture.played.toSet(),
        )
    }

    @Test
    fun `OBJECT_IM routes to IM_RECEIVED and PendingOffer subtypes split InventoryOffer from world alerts`() = runTest {
        val fixture = RouterFixture(this)
        fixture.router.start()
        runCurrent()

        val objectSender = UUID.randomUUID()
        fixture.chat.value = listOf(
            ChatEntry(1L, ChatKind.OBJECT_IM, objectSender, "HUD Script", "Ready", timestampMs = 1_000L),
        )
        runCurrent()

        assertEquals(
            listOf(SoundCall(UiSoundEffect.IM_RECEIVED, objectSender, true)),
            fixture.played,
        )
        fixture.played.clear()

        val senderId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val invOffer = PendingOffer.InventoryOffer(UUID.randomUUID(), "Shop", "Box", senderId)
        val lureOffer = PendingOffer.Lure(UUID.randomUUID(), "Alice", "TP", senderId)
        val tpReqOffer = PendingOffer.TeleportRequest(UUID.randomUUID(), "Bob", "TP me", senderId)
        val friendOffer = PendingOffer.Friend(UUID.randomUUID(), "Carol", "Friend?", senderId)
        val groupOffer = PendingOffer.GroupInvitation(UUID.randomUUID(), "Dave", "Join", groupId, "Builders")
        val confOffer = PendingOffer.ConferenceInvitation(UUID.randomUUID(), "Eve", "Conf", sessionId, "Sync", senderId)

        fixture.offers.value = listOf(invOffer, lureOffer, tpReqOffer, friendOffer, groupOffer, confOffer)
        runCurrent()

        assertEquals(
            listOf(
                SoundCall(UiSoundEffect.OFFER_RECEIVED, senderId, true),
                SoundCall(UiSoundEffect.ALERT, senderId, true),
                SoundCall(UiSoundEffect.ALERT, senderId, true),
                SoundCall(UiSoundEffect.ALERT, senderId, true),
                SoundCall(UiSoundEffect.ALERT, groupId, true),
                SoundCall(UiSoundEffect.ALERT, senderId, true),
            ),
            fixture.played,
        )
    }

    @Test
    fun `muted object or task ID suppresses script dialog and L dollar debit permission sounds`() = runTest {
        var now = 1_000L
        val mutedObjectId = UUID.randomUUID()
        val mutedTaskId = UUID.randomUUID()
        val allowedTaskId = UUID.randomUUID()
        val policy = UiSoundPolicy(clockMs = { now }, cooldownsMs = emptyMap())

        val fixture = RouterFixture(
            scope = this,
            policy = policy,
            mutedIds = MutableStateFlow(setOf(mutedObjectId, mutedTaskId)),
        )
        fixture.router.start()
        runCurrent()

        fixture.dialogs.value = listOf(
            ScriptDialog(mutedObjectId, "Spam", "Owner", "Click", -1, UUID.randomUUID(), listOf("No"), receivedAt = now),
        )
        fixture.scriptPermissions.value = listOf(
            ScriptPermissionPrompt(mutedTaskId, UUID.randomUUID(), "SpamATM", "Owner", ScriptPermissionPrompt.PERM_DEBIT, receivedAt = now),
            ScriptPermissionPrompt(allowedTaskId, UUID.randomUUID(), "LegitATM", "Owner", ScriptPermissionPrompt.PERM_DEBIT, receivedAt = now + 1),
        )
        runCurrent()

        assertEquals(
            listOf(SoundCall(UiSoundEffect.ALERT, allowedTaskId, true)),
            fixture.played,
        )
    }

    @Test
    fun `coordinator presented simulator alert and web link play ALERT`() = runTest(StandardTestDispatcher()) {
        val fixture = RouterFixture(this)
        fixture.router.start()
        runCurrent()

        val coordinator = NotificationPresentationCoordinator(
            scope = backgroundScope,
            isDoNotDisturb = { false },
            onPlayAlertSound = { record -> fixture.router.onNotificationPresented(record) },
            onMarkNotificationRead = {},
            toastAutoDismissMs = 6_000L,
        )

        val simAlert = NotificationRecord(
            id = "a1",
            category = NotificationCategory.ALERTS,
            kind = NotificationKind.SIMULATOR_ALERT,
            title = "Simulator Alert",
            body = "Region restart in 5 minutes",
            timestampMs = 1_000L,
            status = NotificationStatus.UNREAD,
        )
        val webLink = NotificationRecord(
            id = "l1",
            category = NotificationCategory.LINKS,
            kind = NotificationKind.WEB_LINK,
            title = "Web Link",
            body = "Open guide",
            timestampMs = 2_000L,
            status = NotificationStatus.UNREAD,
            url = "https://example.com",
            host = "example.com",
        )

        coordinator.onLiveNotification(simAlert)
        coordinator.onLiveNotification(webLink)

        assertEquals(
            listOf(
                SoundCall(UiSoundEffect.ALERT, null, true),
                SoundCall(UiSoundEffect.ALERT, null, true),
            ),
            fixture.played,
        )
    }

    @Test
    fun `group chat routes to GROUP_CHAT channel while IM routes to PRIVATE_IM and payments stay procedural`() = runTest {
        val fixture = RouterFixture(this)
        fixture.router.start()
        runCurrent()

        val senderId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        fixture.chat.value = listOf(
            ChatEntry(1L, ChatKind.IM, senderId, "Alice", "Hello", outgoing = false, timestampMs = 1_000L),
        )
        fixture.groupChat.value = mapOf(
            groupId to listOf(
                GroupChatEntry(2L, groupId, senderId, "Alice", "Group hi", outgoing = false, timestampMs = 2_000L),
            ),
        )
        fixture.paymentNotices.value = listOf(
            PaymentNotice(
                id = 3L,
                direction = PaymentDirection.INCOMING,
                targetId = senderId,
                targetName = "Alice",
                isResident = true,
                amount = 10,
                status = PaymentStatus.RECEIVED,
                timestampMs = 3_000L,
            ),
        )
        runCurrent()

        assertEquals(
            listOf(
                SoundCall(UiSoundEffect.IM_RECEIVED, senderId, true),
                SoundCall(UiSoundEffect.IM_RECEIVED, senderId, true),
                SoundCall(UiSoundEffect.PAYMENT, senderId, true),
            ),
            fixture.played,
        )
        assertEquals(
            listOf(
                AlertBackgroundChannel.PRIVATE_IM,
                AlertBackgroundChannel.GROUP_CHAT,
                null,
            ),
            fixture.playedChannels,
        )
    }

    @Test
    fun `keyword matches in live chat, group chat, and conference route to KEYWORD_ALERT while honoring muted and DND`() = runTest {
        var now = 10_000L
        val policy = UiSoundPolicy(clockMs = { now })
        val senderId = UUID.randomUUID()
        val mutedSenderId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val confId = UUID.randomUUID()
        val matcher = KeywordAlertMatcher.compile(
            KeywordAlertConfig(
                enabled = true,
                rawKeywords = "event, music",
                includeAvatarName = false,
                wholeWordsOnly = true,
                watchLocalChat = true,
                watchPrivateIm = true,
                watchGroupChat = true,
            ),
        )
        val fixture = RouterFixture(
            scope = this,
            policy = policy,
            mutedIds = MutableStateFlow(setOf(mutedSenderId)),
            keywordMatcherProvider = { matcher },
        )
        fixture.router.start()
        runCurrent()

        // Live local chat keyword match plays KEYWORD_ALERT on KEYWORD_ALERTS.
        fixture.chat.value = listOf(
            ChatEntry(1L, ChatKind.LOCAL, senderId, "Aria", "Live music starts now!", timestampMs = now),
        )
        runCurrent()
        assertEquals(listOf(SoundCall(UiSoundEffect.KEYWORD_ALERT, senderId, true)), fixture.played)
        assertEquals(listOf(AlertBackgroundChannel.KEYWORD_ALERTS), fixture.playedChannels)

        // Advance past cooldown and test muted sender + historical + outgoing are skipped.
        now += 2_000L
        fixture.chat.value = fixture.chat.value + listOf(
            ChatEntry(2L, ChatKind.LOCAL, mutedSenderId, "Muted", "Live music!", timestampMs = now),
            ChatEntry(3L, ChatKind.LOCAL, senderId, "Aria", "Old event", isHistorical = true, timestampMs = now),
            ChatEntry(4L, ChatKind.LOCAL, senderId, "Me", "My event", outgoing = true, timestampMs = now),
        )
        runCurrent()
        assertEquals(1, fixture.played.size)

        // Group chat keyword match plays KEYWORD_ALERT.
        now += 2_000L
        fixture.groupChat.value = mapOf(
            groupId to listOf(
                GroupChatEntry(10L, groupId, senderId, "Bob", "Big event at plaza!", timestampMs = now),
            ),
        )
        runCurrent()
        assertEquals(2, fixture.played.size)
        assertEquals(UiSoundEffect.KEYWORD_ALERT, fixture.played.last().effect)
        assertEquals(AlertBackgroundChannel.KEYWORD_ALERTS, fixture.playedChannels.last())

        // Conference chat keyword match plays KEYWORD_ALERT.
        now += 2_000L
        fixture.conferenceChat.value = mapOf(
            confId to listOf(
                ConferenceChatEntry(20L, confId, senderId, "Carol", "Check out the music!", timestampMs = now),
            ),
        )
        runCurrent()
        assertEquals(3, fixture.played.size)
        assertEquals(UiSoundEffect.KEYWORD_ALERT, fixture.played.last().effect)
        assertEquals(AlertBackgroundChannel.KEYWORD_ALERTS, fixture.playedChannels.last())

        // Do Not Disturb suppresses foreground keyword chime.
        now += 2_000L
        fixture.doNotDisturb.value = true
        fixture.chat.value = fixture.chat.value + ChatEntry(5L, ChatKind.LOCAL, senderId, "Aria", "Another event!", timestampMs = now)
        runCurrent()
        assertEquals(3, fixture.played.size)
    }

    @Test
    fun `group chat does not block private IM and routine world events do not block keyword or debit alerts`() = runTest {
        var now = 20_000L
        val senderId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val taskId = UUID.randomUUID()
        val policy = UiSoundPolicy(clockMs = { now })
        val matcher = KeywordAlertMatcher.compile(
            KeywordAlertConfig(
                enabled = true,
                rawKeywords = "alertword",
                includeAvatarName = false,
                wholeWordsOnly = true,
                watchLocalChat = true,
                watchPrivateIm = true,
                watchGroupChat = true,
            ),
        )
        val fixture = RouterFixture(
            scope = this,
            policy = policy,
            keywordMatcherProvider = { matcher },
        )
        fixture.router.start()
        runCurrent()

        // Group chat arrives, then Private IM arrives 200ms later (well within 1200ms IM_AND_GROUPS window).
        fixture.groupChat.value = mapOf(
            groupId to listOf(GroupChatEntry(1L, groupId, senderId, "Bob", "Group chatter", timestampMs = now)),
        )
        runCurrent()
        now += 200L
        fixture.chat.value = listOf(
            ChatEntry(1L, ChatKind.IM, senderId, "Alice", "Private DM", timestampMs = now),
        )
        runCurrent()
        assertEquals(2, fixture.played.size)
        assertEquals(AlertBackgroundChannel.GROUP_CHAT, fixture.playedChannels[0])
        assertEquals(AlertBackgroundChannel.PRIVATE_IM, fixture.playedChannels[1])

        // Routine FRIEND_ONLINE plays, then KEYWORD_ALERT and debit ScriptPermissionPrompt arrive 100ms later.
        assertTrue(policy.shouldPlay(UiSoundEffect.FRIEND_ONLINE, fixture.settings.value))
        now += 100L
        fixture.chat.value = fixture.chat.value + ChatEntry(2L, ChatKind.LOCAL, senderId, "Carol", "alertword here", timestampMs = now)
        fixture.scriptPermissions.value = listOf(
            ScriptPermissionPrompt(
                taskId = taskId,
                itemId = UUID.randomUUID(),
                objectName = "Vendor",
                objectOwner = "Owner",
                questions = ScriptPermissionPrompt.PERM_DEBIT,
                receivedAt = now,
            ),
        )
        runCurrent()
        assertEquals(4, fixture.played.size)
        assertEquals(UiSoundEffect.KEYWORD_ALERT, fixture.played[2].effect)
        assertEquals(UiSoundEffect.ALERT, fixture.played[3].effect)
    }

    @Test
    fun `live script teleport requests emit ALERT on WORLD_ALERTS and respect Do Not Disturb`() = runTest {
        var now = 10_000L
        val policy = UiSoundPolicy(clockMs = { now })
        val fixture = RouterFixture(
            scope = this,
            policy = policy,
        )
        fixture.router.start()
        runCurrent()

        val request = ScriptTeleportRequestEvent(
            objectName = "Teleporter Pad",
            simName = "Ahern",
            x = 128,
            y = 128,
            z = 24,
        )
        assertTrue(fixture.scriptTeleportRequests.tryEmit(request))
        runCurrent()

        assertEquals(listOf(SoundCall(UiSoundEffect.ALERT, null, true)), fixture.played)
        assertEquals(listOf(AlertBackgroundChannel.WORLD_ALERTS), fixture.playedChannels)

        // Do Not Disturb suppresses foreground script teleport request chime.
        now += 5_000L
        fixture.doNotDisturb.value = true
        assertTrue(fixture.scriptTeleportRequests.tryEmit(request.copy(objectName = "Second Pad")))
        runCurrent()

        assertEquals(1, fixture.played.size)
    }

    @Test
    fun `silenced group suppresses foreground sounds including keyword matches and resumes cleanly on unmute`() = runTest {
        val silencedGroup = UUID.randomUUID()
        val loudGroup = UUID.randomUUID()
        val senderId = UUID.randomUUID()
        var mutedGroups = setOf(silencedGroup)
        val matcher = KeywordAlertMatcher.compile(
            KeywordAlertConfig(
                enabled = true,
                rawKeywords = "urgent",
                includeAvatarName = false,
                wholeWordsOnly = true,
                watchLocalChat = false,
                watchPrivateIm = false,
                watchGroupChat = true,
            ),
        )
        val fixture = RouterFixture(
            scope = this,
            keywordMatcherProvider = { matcher },
            isGroupMuted = { it in mutedGroups },
        )
        fixture.router.start()
        runCurrent()

        // Both normal and keyword-matching messages in the silenced group emit zero sounds.
        fixture.groupChat.value = mapOf(
            silencedGroup to listOf(
                GroupChatEntry(1L, silencedGroup, senderId, "Alice", "Normal chatter", timestampMs = 1_000L),
                GroupChatEntry(2L, silencedGroup, senderId, "Alice", "urgent sale now", timestampMs = 2_000L),
            ),
            loudGroup to listOf(
                GroupChatEntry(3L, loudGroup, senderId, "Bob", "Hello loud group", timestampMs = 3_000L),
            ),
        )
        runCurrent()

        assertEquals(1, fixture.played.size)
        assertEquals(UiSoundEffect.IM_RECEIVED, fixture.played.single().effect)
        assertEquals(AlertBackgroundChannel.GROUP_CHAT, fixture.playedChannels.single())

        // Unmuting must not replay previously silenced messages, but subsequent messages must sound.
        mutedGroups = emptySet()
        fixture.groupChat.value = fixture.groupChat.value + (
            silencedGroup to fixture.groupChat.value[silencedGroup].orEmpty() +
                GroupChatEntry(4L, silencedGroup, senderId, "Alice", "Back online", timestampMs = 4_000L)
            )
        runCurrent()

        assertEquals(2, fixture.played.size)
        assertEquals(UiSoundEffect.IM_RECEIVED, fixture.played[1].effect)
    }

    private fun sampleMcpApproval(
        id: String,
        expiresAtMs: Long = 55_000L,
        extensionsUsed: Int = 0,
    ) = McpPendingApproval(
        id = id,
        clientName = "Claude Desktop",
        toolName = "send_local_chat",
        toolTitle = "Send Local Chat",
        category = McpToolCategory.SOCIAL,
        argumentsSummary = "message=\"Hello\"",
        createdAtMs = 10_000L,
        expiresAtMs = expiresAtMs,
        canApproveForSession = true,
        extensionsUsed = extensionsUsed,
    )

    @Test
    fun `mcp pending approvals seed initial IDs, chime on new approvals, ignore extensions, and honor DND and toggle`() = runTest {
        var now = 10_000L
        var mcpApprovalsEnabled = true
        val policy = UiSoundPolicy(clockMs = { now })
        val restored = sampleMcpApproval(id = "req-restored")
        val fixture = RouterFixture(
            scope = this,
            initialMcpPendingApprovals = listOf(restored),
            policy = policy,
            isMcpApprovalsEnabled = { mcpApprovalsEnabled },
        )
        fixture.router.start()
        runCurrent()

        // Initial emission seeds existing IDs without chiming.
        assertTrue("Initial restored MCP approval must not chime", fixture.played.isEmpty())

        // Extending an already-pending approval must not chime.
        val extendedRestored = restored.copy(expiresAtMs = 100_000L, extensionsUsed = 1)
        fixture.mcpPendingApprovals.value = listOf(extendedRestored)
        runCurrent()
        assertTrue("Timeout extension of existing approval must not chime", fixture.played.isEmpty())

        // Newly queued approval chimes once on MCP_APPROVALS channel.
        val req1 = sampleMcpApproval(id = "req-1")
        fixture.mcpPendingApprovals.value = listOf(extendedRestored, req1)
        runCurrent()
        assertEquals(listOf(SoundCall(UiSoundEffect.ALERT, null, true)), fixture.played)
        assertEquals(listOf(AlertBackgroundChannel.MCP_APPROVALS), fixture.playedChannels)

        // Queue update (removing restored item + extending req-1) must not replay req-1 chime.
        now += 1_000L
        fixture.mcpPendingApprovals.value = listOf(req1.copy(expiresAtMs = 100_000L, extensionsUsed = 1))
        runCurrent()
        assertEquals(1, fixture.played.size)

        // Do Not Disturb suppresses new MCP approval chime.
        now += 1_000L
        fixture.doNotDisturb.value = true
        val req2 = sampleMcpApproval(id = "req-2")
        fixture.mcpPendingApprovals.value = fixture.mcpPendingApprovals.value + req2
        runCurrent()
        assertEquals(1, fixture.played.size)

        // Turning off notifyMcpApprovals suppresses new MCP approval chime even with DND off.
        now += 1_000L
        fixture.doNotDisturb.value = false
        mcpApprovalsEnabled = false
        val req3 = sampleMcpApproval(id = "req-3")
        fixture.mcpPendingApprovals.value = fixture.mcpPendingApprovals.value + req3
        runCurrent()
        assertEquals(1, fixture.played.size)

        // Re-enabling notifyMcpApprovals chimes for subsequent new approval without replaying req3.
        now += 1_000L
        mcpApprovalsEnabled = true
        val req4 = sampleMcpApproval(id = "req-4")
        fixture.mcpPendingApprovals.value = fixture.mcpPendingApprovals.value + req4
        runCurrent()
        assertEquals(2, fixture.played.size)
        assertEquals(AlertBackgroundChannel.MCP_APPROVALS, fixture.playedChannels.last())
    }

    @Test
    fun `experience permissions suppress initial replay, deduplicate metadata enrichment, and re-alert after dismissal`() = runTest {
        val initialExpId = UUID.randomUUID()
        val initialObjectId = UUID.randomUUID()
        val liveExpId = UUID.randomUUID()
        val liveObjectId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()

        val initialPrompt = ExperiencePermissionPrompt(
            experienceId = initialExpId,
            objectId = initialObjectId,
            objectName = "Existing Portal",
            receivedAt = 1_000L,
        )
        val fixture = RouterFixture(
            scope = this,
            initialExperiencePermissions = listOf(initialPrompt),
        )
        fixture.router.start()
        runCurrent()

        // Initial StateFlow emission must not chime.
        assertTrue("Initial replayed experience permission must not chime", fixture.played.isEmpty())

        // Metadata enrichment on an already-active experienceId must not chime.
        val enrichedInitial = initialPrompt.copy(
            experienceName = "Existing Hub Experience",
            ownerId = ownerId,
            ownerName = "Governor Linden",
            summary = ExperienceSummary(
                experienceId = initialExpId,
                name = "Existing Hub Experience",
                ownerId = ownerId,
                ownerName = "Governor Linden",
            ),
        )
        fixture.experiencePermissions.value = listOf(enrichedInitial)
        runCurrent()
        assertTrue("Enriching an already-active experience prompt must not chime", fixture.played.isEmpty())

        // A newly arriving experience permission chimes once on WORLD_ALERTS.
        val livePrompt = ExperiencePermissionPrompt(
            experienceId = liveExpId,
            objectId = liveObjectId,
            objectName = "Welcome Gate",
            receivedAt = 2_000L,
        )
        fixture.experiencePermissions.value = listOf(enrichedInitial, livePrompt)
        runCurrent()
        assertEquals(listOf(SoundCall(UiSoundEffect.ALERT, liveObjectId, true)), fixture.played)
        assertEquals(listOf(AlertBackgroundChannel.WORLD_ALERTS), fixture.playedChannels)

        // Enriching the live prompt (GetExperienceInfo / owner name backfill) must not replay audio.
        val enrichedLive = livePrompt.copy(
            experienceName = "Welcome Hub",
            ownerId = ownerId,
            ownerName = "Aria Linden",
            summary = ExperienceSummary(
                experienceId = liveExpId,
                name = "Welcome Hub",
                ownerId = ownerId,
                ownerName = "Aria Linden",
            ),
        )
        fixture.experiencePermissions.value = listOf(enrichedInitial, enrichedLive)
        runCurrent()
        assertEquals(1, fixture.played.size)

        // Dismissing all prompts and receiving the same experienceId again chimes once more.
        fixture.experiencePermissions.value = emptyList()
        runCurrent()
        fixture.experiencePermissions.value = listOf(livePrompt.copy(receivedAt = 3_000L))
        runCurrent()
        assertEquals(2, fixture.played.size)
        assertEquals(AlertBackgroundChannel.WORLD_ALERTS, fixture.playedChannels.last())
    }

    @Test
    fun `mcp pending approvals suppress in-app chime during Picture-in-Picture and chime in foreground`() = runTest {
        var inPip = true
        val fixture = RouterFixture(
            scope = this,
            isInPictureInPictureMode = { inPip },
        )
        fixture.router.start()
        runCurrent()

        // While in Picture-in-Picture, McpApprovalNotificationController owns the OS alert so
        // ForegroundAlertRouter must emit zero in-app chimes.
        val pipApproval = sampleMcpApproval(id = "req-pip")
        fixture.mcpPendingApprovals.value = listOf(pipApproval)
        runCurrent()
        assertTrue("In-app MCP chime must be suppressed during PiP", fixture.played.isEmpty())

        // Returning to full-screen foreground does not replay a chime for the already-seen approval.
        inPip = false
        fixture.mcpPendingApprovals.value = listOf(pipApproval.copy(expiresAtMs = 100_000L, extensionsUsed = 1))
        runCurrent()
        assertTrue("Exiting PiP must not replay chime for an approval already alerted in PiP", fixture.played.isEmpty())

        // A new approval arriving in non-PiP foreground plays the in-app chime.
        val foregroundApproval = sampleMcpApproval(id = "req-fg")
        fixture.mcpPendingApprovals.value = listOf(pipApproval, foregroundApproval)
        runCurrent()
        assertEquals(listOf(SoundCall(UiSoundEffect.ALERT, null, true)), fixture.played)
        assertEquals(listOf(AlertBackgroundChannel.MCP_APPROVALS), fixture.playedChannels)
    }

    @Test
    fun `forwards live chat group conference radar and script dialogs to spoken readout while preserving chimes`() = runTest {
        val chat = MutableStateFlow<List<ChatEntry>>(emptyList())
        val groupChat = MutableStateFlow<Map<UUID, List<GroupChatEntry>>>(emptyMap())
        val conferenceChat = MutableStateFlow<Map<UUID, List<ConferenceChatEntry>>>(emptyMap())
        val dialogs = MutableStateFlow<List<ScriptDialog>>(emptyList())
        val radar = MutableSharedFlow<RadarPresenceEvent>(extraBufferCapacity = 8)
        val spokenEvents = mutableListOf<SpokenAlertEvent>()
        val chimes = mutableListOf<UiSoundEffect>()

        val router = ForegroundAlertRouter(
            scope = backgroundScope,
            chat = chat,
            groupChat = groupChat,
            conferenceChat = conferenceChat,
            offers = MutableStateFlow(emptyList()),
            dialogs = dialogs,
            scriptPermissions = MutableStateFlow(emptyList()),
            paymentNotices = MutableStateFlow(emptyList()),
            groupNotices = MutableStateFlow(emptyList()),
            playSound = { effect, _, _, _, _ -> chimes += effect },
            radarPresenceEvents = radar,
            shouldPlayRadarPresenceSound = { true },
            onSpokenAlert = { spokenEvents += it },
            shouldSpeakRadarPresence = { true },
        )
        router.start()
        runCurrent()

        val peerId = UUID.randomUUID()
        chat.value = listOf(
            ChatEntry(id = 1001L, kind = ChatKind.IM, fromId = peerId, fromName = "Aria", text = "Hi!", timestampMs = 1_000L),
        )
        val groupId = UUID.randomUUID()
        groupChat.value = mapOf(
            groupId to listOf(GroupChatEntry(id = 1002L, groupId = groupId, fromId = UUID.randomUUID(), fromName = "Ben", text = "Group update", timestampMs = 2_000L)),
        )
        val confId = UUID.randomUUID()
        conferenceChat.value = mapOf(
            confId to listOf(ConferenceChatEntry(id = 1003L, sessionId = confId, fromId = UUID.randomUUID(), fromName = "Cora", text = "Conf note", timestampMs = 3_000L)),
        )
        dialogs.value = listOf(
            ScriptDialog(
                objectId = UUID.randomUUID(),
                objectName = "Vendor",
                ownerName = "Shop Owner",
                message = "Pick a color",
                channel = 7,
                imageId = UUID.randomUUID(),
                buttons = listOf("Red", "Blue"),
            ),
        )
        val _ = radar.tryEmit(
            RadarPresenceEvent(
                avatarId = UUID.randomUUID(),
                displayName = "Devon",
                zone = RadarPresenceZone.CHAT_RANGE,
                transition = RadarPresenceTransition.ENTER,
                distanceMeters = 10.0,
                timestampMs = 4_000L,
            ),
        )
        runCurrent()

        assertTrue(chimes.contains(UiSoundEffect.IM_RECEIVED))
        assertTrue(chimes.contains(UiSoundEffect.ALERT))
        assertEquals(5, spokenEvents.size)
        assertTrue(spokenEvents.any { it is SpokenAlertEvent.Chat && it.classification.priority == AlertPriority.HIGH })
        assertTrue(spokenEvents.any { it is SpokenAlertEvent.GroupChat })
        assertTrue(spokenEvents.any { it is SpokenAlertEvent.ConferenceChat })
        assertTrue(spokenEvents.any { it is SpokenAlertEvent.ScriptDialogAlert })
        assertTrue(spokenEvents.any { it is SpokenAlertEvent.RadarPresence })
    }

    @Test
    fun `muted group suppresses new group notice chime and does not replay after unmuting`() = runTest {
        val mutedGroupId = UUID.randomUUID()
        val activeGroupId = UUID.randomUUID()
        var mutedGroups = setOf(mutedGroupId)
        val fixture = RouterFixture(
            scope = this,
            isGroupMuted = { it in mutedGroups },
        )
        fixture.router.start()
        runCurrent()

        val silencedNotice = GroupNotice(
            id = UUID.randomUUID(),
            groupId = mutedGroupId,
            groupName = "Noisy Group",
            senderName = "Officer",
            subject = "Muted Announcement",
            body = "Should stay silent",
            timestampMs = 1_000L,
        )
        fixture.groupNotices.value = listOf(silencedNotice)
        runCurrent()

        assertTrue("Muted group notice must emit zero foreground chimes", fixture.played.isEmpty())

        // Unmuting the group and re-emitting the same notice must not replay the previously silenced notice.
        mutedGroups = emptySet()
        val unmutedGroupNotice = GroupNotice(
            id = UUID.randomUUID(),
            groupId = activeGroupId,
            groupName = "Active Group",
            senderName = "Leader",
            subject = "Live Update",
            body = "Should chime once",
            timestampMs = 2_000L,
        )
        fixture.groupNotices.value = listOf(silencedNotice, unmutedGroupNotice)
        runCurrent()

        assertEquals(
            listOf(SoundCall(UiSoundEffect.GROUP_NOTICE, activeGroupId, true)),
            fixture.played,
        )

        // A brand-new notice in the newly unmuted group chimes normally.
        val postUnmuteNotice = GroupNotice(
            id = UUID.randomUUID(),
            groupId = mutedGroupId,
            groupName = "Noisy Group",
            senderName = "Officer",
            subject = "After Unmute",
            body = "Now audible",
            timestampMs = 3_000L,
        )
        fixture.groupNotices.value = listOf(silencedNotice, unmutedGroupNotice, postUnmuteNotice)
        runCurrent()

        assertEquals(
            listOf(
                SoundCall(UiSoundEffect.GROUP_NOTICE, activeGroupId, true),
                SoundCall(UiSoundEffect.GROUP_NOTICE, mutedGroupId, true),
            ),
            fixture.played,
        )
    }
}
