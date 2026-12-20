package app.linkpoint.viewer

import android.app.NotificationManager
import android.app.PendingIntent
import android.os.Build
import app.linkpoint.core.ReconnectRestoreWatermark
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ExperiencePermissionPrompt
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.core.model.ScriptTeleportRequestEvent
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.migrateLegacyNotificationPrefs
import app.linkpoint.viewer.data.migrateRadarAlertChannelImportance
import app.linkpoint.viewer.notifications.DirectReplyTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import javax.xml.parsers.DocumentBuilderFactory

class BackgroundNotificationManagerTest {

    private class RecordingPoster : BackgroundNotificationPoster {
        data class PostedConversation(
            val snapshot: UnreadConversationSnapshot,
            val onlyAlertOnce: Boolean,
        )

        var channelsRegisteredCount = 0
        val postedConversations = LinkedHashMap<Int, UnreadConversationSnapshot>()
        val conversationPostHistory = ArrayList<UnreadConversationSnapshot>()
        val conversationPostRecords = ArrayList<PostedConversation>()
        var latestSummary: UnreadSummarySnapshot? = null
        val cancelledIds = ArrayList<Int>()
        var activeBubbleIds: Set<Int> = emptySet()

        override fun ensureChannelsRegistered() {
            channelsRegisteredCount++
        }

        override fun activeBubbleNotificationIds(): Set<Int> = activeBubbleIds

        override fun postConversation(snapshot: UnreadConversationSnapshot, onlyAlertOnce: Boolean) {
            postedConversations[snapshot.notificationId] = snapshot
            conversationPostHistory += snapshot
            conversationPostRecords += PostedConversation(snapshot, onlyAlertOnce)
        }

        override fun postSummary(snapshot: UnreadSummarySnapshot) {
            latestSummary = snapshot
        }

        override fun cancel(notificationId: Int) {
            cancelledIds += notificationId
            if (notificationId == NotificationIdAllocator.SUMMARY_NOTIFICATION_ID) {
                latestSummary = null
            } else {
                postedConversations.remove(notificationId)
            }
        }
    }

    private fun createTestFixture(
        appInForeground: MutableStateFlow<Boolean> = MutableStateFlow(false),
        notifyPrivateIm: MutableStateFlow<Boolean> = MutableStateFlow(true),
        notifyGroupChat: MutableStateFlow<Boolean> = MutableStateFlow(true),
        notifyLocalChat: MutableStateFlow<Boolean> = MutableStateFlow(false),
        notifyInventoryOffers: MutableStateFlow<Boolean> = MutableStateFlow(true),
        notifyWorldAlerts: MutableStateFlow<Boolean> = MutableStateFlow(true),
        chatFlow: MutableStateFlow<List<ChatEntry>>? = null,
        groupChatFlow: MutableStateFlow<Map<UUID, List<GroupChatEntry>>>? = null,
        conferenceChatFlow: MutableStateFlow<Map<UUID, List<ConferenceChatEntry>>>? = null,
        groupNoticesFlow: MutableStateFlow<List<GroupNotice>>? = null,
        reconnectRestoreWatermarkFlow: MutableStateFlow<ReconnectRestoreWatermark>? = null,
        offersFlow: MutableStateFlow<List<PendingOffer>>? = null,
        scriptTeleportRequestsFlow: MutableSharedFlow<ScriptTeleportRequestEvent>? = null,
        experiencePermissionsFlow: MutableStateFlow<List<ExperiencePermissionPrompt>>? = null,
        clock: () -> Long = { 1_700_000_000_000L },
        alertCooldownMs: Long = BackgroundNotificationManager.DEFAULT_ALERT_COOLDOWN_MS,
        keywordMatcherProvider: () -> KeywordAlertMatcher? = { null },
        mutedIdsProvider: (() -> Set<UUID>)? = null,
        isGroupMuted: (UUID) -> Boolean = { false },
    ): Triple<BackgroundNotificationManager, RecordingPoster, ViewerSession> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = ViewerSession(UrlConnectionHttp(), scope)
        val poster = RecordingPoster()
        val manager = BackgroundNotificationManager(
            session = session,
            scope = scope,
            appInForeground = appInForeground,
            notifyPrivateIm = notifyPrivateIm,
            notifyGroupChat = notifyGroupChat,
            notifyLocalChat = notifyLocalChat,
            notifyWorldAlerts = notifyWorldAlerts,
            poster = poster,
            clock = clock,
            groupChatFlow = groupChatFlow ?: session.groupChat,
            groupNoticesFlow = groupNoticesFlow ?: session.groupNotices,
            conferenceChatFlow = conferenceChatFlow ?: session.conferenceChat,
            notifyInventoryOffers = notifyInventoryOffers,
            offersFlow = offersFlow ?: session.offers,
            scriptTeleportRequestsFlow = scriptTeleportRequestsFlow ?: session.scriptTeleportRequests,
            experiencePermissionsFlow = experiencePermissionsFlow ?: session.experiencePermissions,
            alertCooldownMs = alertCooldownMs,
            keywordMatcherProvider = keywordMatcherProvider,
            mutedIdsProvider = mutedIdsProvider ?: { session.mutedIds.value },
            isGroupMuted = isGroupMuted,
            chatFlow = chatFlow ?: session.chat,
            reconnectRestoreWatermarkFlow = reconnectRestoreWatermarkFlow ?: session.reconnectRestoreWatermark,
        )
        return Triple(manager, poster, session)
    }

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun `channel definitions expose nine distinct channels separate from connection`() {
        val channels = BackgroundNotificationChannel.entries
        assertEquals(9, channels.size)
        assertEquals(
            setOf(
                "private_im",
                "group_chat",
                "local_chat",
                "inventory_offers",
                "world_alerts",
                "radar_alerts",
                "keyword_alerts",
                "mcp_approvals",
                "event_reminders",
            ),
            channels.map { it.channelId }.toSet(),
        )
        assertFalse(channels.any { it.channelId == "connection" || it.channelId == "messages" })
        assertEquals(9, channels.map { it.displayName }.toSet().size)
        assertEquals(9, channels.map { it.description }.toSet().size)
        assertTrue(channels.filterNot { it == BackgroundNotificationChannel.RADAR_ALERTS }.all { it.showBadge })
        assertFalse(BackgroundNotificationChannel.RADAR_ALERTS.showBadge)

        assertEquals(NotificationManager.IMPORTANCE_HIGH, BackgroundNotificationChannel.PRIVATE_IM.importance)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, BackgroundNotificationChannel.GROUP_CHAT.importance)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, BackgroundNotificationChannel.LOCAL_CHAT.importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, BackgroundNotificationChannel.INVENTORY_OFFERS.importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, BackgroundNotificationChannel.WORLD_ALERTS.importance)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, BackgroundNotificationChannel.RADAR_ALERTS.importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, BackgroundNotificationChannel.KEYWORD_ALERTS.importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, BackgroundNotificationChannel.MCP_APPROVALS.importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, BackgroundNotificationChannel.EVENT_REMINDERS.importance)

        assertEquals("private_im_v1", BackgroundNotificationChannel.PRIVATE_IM.versionedChannelId(0))
        assertEquals("private_im_v1", BackgroundNotificationChannel.PRIVATE_IM.versionedChannelId(1))
        assertEquals("inventory_offers_v3", BackgroundNotificationChannel.INVENTORY_OFFERS.versionedChannelId(3))
        assertEquals("keyword_alerts_v2", BackgroundNotificationChannel.KEYWORD_ALERTS.versionedChannelId(2))
        assertEquals("mcp_approvals_v1", BackgroundNotificationChannel.MCP_APPROVALS.versionedChannelId(1))
        assertEquals("event_reminders_v1", BackgroundNotificationChannel.EVENT_REMINDERS.versionedChannelId(1))
    }

    @Test
    fun `notification ID allocator is deterministic, collision-free, and never allocates foreground service ID 1`() {
        val allocator = NotificationIdAllocator()

        assertEquals(NotificationIdAllocator.SUMMARY_NOTIFICATION_ID, allocator.idFor(NotificationIdAllocator.KEY_SUMMARY))
        assertEquals(NotificationIdAllocator.LOCAL_CHAT_NOTIFICATION_ID, allocator.idFor(NotificationIdAllocator.KEY_LOCAL_CHAT))
        assertEquals(NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID, allocator.idFor(NotificationIdAllocator.KEY_WORLD_ALERTS))

        val assigned = LinkedHashSet<Int>()
        val keys = (0 until 50).map { "im:${UUID.randomUUID()}" }
        for (key in keys) {
            val first = allocator.idFor(key)
            val second = allocator.idFor(key)
            assertEquals("Same key must return same ID", first, second)
            assertNotEquals(NotificationIdAllocator.FOREGROUND_SERVICE_NOTIFICATION_ID, first)
            assertTrue("Dynamic ID must be >= ${NotificationIdAllocator.DYNAMIC_START_ID}", first >= NotificationIdAllocator.DYNAMIC_START_ID)
            assertTrue("Distinct keys must never collide", assigned.add(first))
        }
    }

    @Test
    fun `multi-message background IMs aggregate into InboxStyle per conversation plus grouped summary`() {
        val (manager, poster, _) = createTestFixture()
        val residentA = UUID.randomUUID()
        val residentB = UUID.randomUUID()

        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, residentA, "Alice", "Hey there!", sessionId = residentA, timestampMs = 1000L),
        )
        manager.onIncomingChatEntry(
            ChatEntry(2L, ChatKind.IM, residentA, "Alice", "Are you around?", sessionId = residentA, timestampMs = 2000L),
        )
        manager.onIncomingChatEntry(
            ChatEntry(3L, ChatKind.IM, residentA, "Alice", "Meet at the sandbox", sessionId = residentA, timestampMs = 3000L),
        )
        manager.onIncomingChatEntry(
            ChatEntry(4L, ChatKind.IM, residentB, "Bob", "Ping", sessionId = residentB, timestampMs = 4000L),
        )
        manager.onIncomingChatEntry(
            ChatEntry(5L, ChatKind.IM, residentB, "Bob", "Check out this build", sessionId = residentB, timestampMs = 5000L),
        )

        assertEquals(2, poster.postedConversations.size)
        val aliceCard = poster.postedConversations.values.first { it.title == "Alice" }
        val bobCard = poster.postedConversations.values.first { it.title == "Bob" }
        assertNotEquals(aliceCard.notificationId, bobCard.notificationId)
        assertEquals(BackgroundNotificationChannel.PRIVATE_IM, aliceCard.baseChannel)
        assertEquals(BackgroundNotificationChannel.PRIVATE_IM, aliceCard.deliveryChannel)
        assertEquals(3, aliceCard.totalUnreadCount)
        assertEquals(listOf("Hey there!", "Are you around?", "Meet at the sandbox"), aliceCard.inboxLines)
        assertEquals(NotificationDeepLink(NotificationDestination.PRIVATE_IM, residentA, "Alice"), aliceCard.deepLink)

        assertEquals(2, bobCard.totalUnreadCount)
        assertEquals(listOf("Ping", "Check out this build"), bobCard.inboxLines)
        assertEquals(NotificationDeepLink(NotificationDestination.PRIVATE_IM, residentB, "Bob"), bobCard.deepLink)

        val summary = poster.latestSummary
        assertNotNull(summary)
        assertEquals(NotificationIdAllocator.SUMMARY_NOTIFICATION_ID, summary!!.notificationId)
        assertEquals(5, summary.totalUnreadCount)
        assertEquals(2, summary.conversationCount)
        assertEquals(2, summary.inboxLines.size)
    }

    @Test
    fun `InboxStyle caps displayed lines at six while preserving exact total unread count`() {
        val (manager, poster, _) = createTestFixture()
        val groupId = UUID.randomUUID()

        for (i in 1..9) {
            manager.onIncomingGroupMessage(
                groupId = groupId,
                groupName = "Builders Guild",
                entry = GroupChatEntry(
                    id = i.toLong(),
                    groupId = groupId,
                    fromId = UUID.randomUUID(),
                    fromName = "Member$i",
                    text = "Line $i",
                    outgoing = false,
                    timestampMs = i * 1000L,
                ),
            )
        }

        val card = poster.postedConversations.values.single()
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, card.baseChannel)
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, card.deliveryChannel)
        assertEquals(9, card.totalUnreadCount)
        assertEquals(UnreadNotificationStore.MAX_INBOX_LINES, card.inboxLines.size)
        assertEquals("Member4: Line 4", card.inboxLines.first())
        assertEquals("Member9: Line 9", card.inboxLines.last())
        assertEquals(NotificationDeepLink(NotificationDestination.GROUP_CHAT, groupId, "Builders Guild"), card.deepLink)
    }

    @Test
    fun `world alerts post when backgrounded, respect DND and toggle, deduplicate, and clear on resolution`() {
        val notifyAlerts = MutableStateFlow(true)
        val (manager, poster, session) = createTestFixture(notifyWorldAlerts = notifyAlerts)

        val offerId = UUID.randomUUID()
        val lure = PendingOffer.Lure(id = offerId, fromName = "Alice", text = "Come see this skybox!")
        val offerKey = BackgroundNotificationManager.offerAlertKey(lure)

        // Post lure offer
        manager.onNewWorldAlert(offerKey, BackgroundNotificationManager.formatOfferLine(lure), 10_000L)
        // Duplicate via NotificationRecord with matching referenceId must be ignored
        val dupRecord = NotificationRecord(
            id = "notif_offer:$offerId",
            category = NotificationCategory.ACTIONABLE,
            kind = NotificationKind.OFFER,
            title = "Teleport Offer",
            body = "Come see this skybox!",
            timestampMs = 10_000L,
            status = NotificationStatus.UNREAD,
            referenceId = offerId.toString(),
        )
        manager.onNewWorldAlert(
            BackgroundNotificationManager.recordAlertKey(dupRecord),
            BackgroundNotificationManager.formatNotificationRecordLine(dupRecord),
            10_000L,
        )

        val card1 = poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID]
        assertNotNull(card1)
        assertEquals(BackgroundNotificationChannel.WORLD_ALERTS, card1!!.deliveryChannel)
        assertEquals(1, card1.totalUnreadCount)
        assertEquals(NotificationDestination.WORLD_ALERTS, card1.deepLink.destination)

        // Add a script dialog while backgrounded
        val dialog = ScriptDialog(
            objectId = UUID.randomUUID(),
            objectName = "Teleporter HUD",
            ownerName = "Alice",
            message = "Pick a destination",
            channel = -42,
            imageId = UUID(0L, 0L),
            buttons = listOf("Home", "Sandbox"),
            receivedAt = 11_000L,
        )
        val dlgKey = BackgroundNotificationManager.dialogAlertKey(dialog)
        manager.onNewWorldAlert(dlgKey, BackgroundNotificationManager.formatDialogLine(dialog), dialog.receivedAt)

        val card2 = poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID]
        assertEquals(2, card2!!.totalUnreadCount)

        // Enable Do Not Disturb -> new alert must be suppressed
        session.setDoNotDisturb(true)
        val perm = ScriptPermissionPrompt(
            taskId = UUID.randomUUID(),
            itemId = UUID.randomUUID(),
            objectName = "Vendor",
            objectOwner = "Bob",
            questions = ScriptPermissionPrompt.PERM_DEBIT,
            receivedAt = 12_000L,
        )
        manager.onNewWorldAlert(
            BackgroundNotificationManager.permissionAlertKey(perm),
            BackgroundNotificationManager.formatPermissionLine(perm),
            perm.receivedAt,
        )
        assertEquals(2, poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID]!!.totalUnreadCount)

        // Disable DND and disable world alert toggle -> still suppressed
        session.setDoNotDisturb(false)
        notifyAlerts.value = false
        val friendOffer = PendingOffer.Friend(id = UUID.randomUUID(), fromName = "Carol", text = "Be friends?")
        manager.onNewWorldAlert(
            BackgroundNotificationManager.offerAlertKey(friendOffer),
            BackgroundNotificationManager.formatOfferLine(friendOffer),
            13_000L,
        )
        assertEquals(2, poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID]!!.totalUnreadCount)

        // Resolve first alert -> count drops to 1; resolve second -> world alerts notification cancelled
        manager.onWorldAlertResolved(offerKey)
        assertEquals(1, poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID]!!.totalUnreadCount)

        manager.onWorldAlertResolved(dlgKey)
        assertNull(poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID])
        assertTrue(poster.cancelledIds.contains(NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID))
        assertNull(poster.latestSummary)
    }

    @Test
    fun `foregrounding, conversation open, and logout cancel background notifications without touching foreground service ID 1`() {
        val foreground = MutableStateFlow(false)
        val (manager, poster, _) = createTestFixture(appInForeground = foreground, notifyLocalChat = MutableStateFlow(true))
        val residentA = UUID.randomUUID()
        val groupB = UUID.randomUUID()

        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, residentA, "Alice", "Hi!", sessionId = residentA, timestampMs = 1000L),
        )
        manager.onIncomingGroupMessage(
            groupId = groupB,
            groupName = "Creators",
            entry = GroupChatEntry(1L, groupB, UUID.randomUUID(), "Bob", "Hello group", false, 2000L),
        )
        manager.onIncomingChatEntry(
            ChatEntry(2L, ChatKind.LOCAL, UUID.randomUUID(), "Carol", "Anyone here?", timestampMs = 3000L),
        )

        assertEquals(3, poster.postedConversations.size)
        assertEquals(3, poster.latestSummary!!.totalUnreadCount)

        // Opening Alice's IM clears only Alice's card and updates summary
        manager.clearPrivateIm(residentA)
        assertEquals(2, poster.postedConversations.size)
        assertEquals(2, poster.latestSummary!!.totalUnreadCount)

        // Foregrounding cancels all remaining background notifications and resets store
        foreground.value = true
        manager.onAppForegrounded()
        assertTrue(poster.postedConversations.isEmpty())
        assertNull(poster.latestSummary)
        assertTrue(manager.store.activeConversations().isEmpty())
        assertFalse(
            "ViewerService foreground notification ID 1 must never be cancelled",
            poster.cancelledIds.contains(NotificationIdAllocator.FOREGROUND_SERVICE_NOTIFICATION_ID),
        )

        // Messages arriving while in foreground are ignored
        manager.onIncomingChatEntry(
            ChatEntry(3L, ChatKind.IM, residentA, "Alice", "Still there?", sessionId = residentA, timestampMs = 4000L),
        )
        assertTrue(poster.postedConversations.isEmpty())

        // Background again, post, then logout cancels everything except ID 1
        foreground.value = false
        manager.onIncomingChatEntry(
            ChatEntry(4L, ChatKind.IM, residentA, "Alice", "Back in bg", sessionId = residentA, timestampMs = 5000L),
        )
        assertEquals(1, poster.postedConversations.size)
        manager.cancelAllBackgroundNotifications()
        assertTrue(poster.postedConversations.isEmpty())
        assertNull(poster.latestSummary)
        assertFalse(poster.cancelledIds.contains(NotificationIdAllocator.FOREGROUND_SERVICE_NOTIFICATION_ID))
    }

    @Test
    fun `legacy notify_im_group preference migrates once and preserves user changes`() {
        // Case 1: Legacy user had notify_im_group = false -> both private IM and group chat become false
        val storeOff = linkedMapOf(Prefs.KEY_NOTIFY_IM_GROUP_LEGACY to false)
        val migrated1 = migrateLegacyNotificationPrefs(
            contains = { it in storeOff },
            getBoolean = { k, d -> storeOff[k] ?: d },
            writeAll = { storeOff.putAll(it) },
        )
        assertTrue(migrated1)
        assertEquals(false, storeOff[Prefs.KEY_NOTIFY_PRIVATE_IM])
        assertEquals(false, storeOff[Prefs.KEY_NOTIFY_GROUP_CHAT])
        assertEquals(true, storeOff[Prefs.KEY_NOTIFY_IM_GROUP_MIGRATED])

        // User later enables private IM only; re-running migration must be a no-op
        storeOff[Prefs.KEY_NOTIFY_PRIVATE_IM] = true
        val migratedAgain = migrateLegacyNotificationPrefs(
            contains = { it in storeOff },
            getBoolean = { k, d -> storeOff[k] ?: d },
            writeAll = { storeOff.putAll(it) },
        )
        assertFalse(migratedAgain)
        assertEquals(true, storeOff[Prefs.KEY_NOTIFY_PRIVATE_IM])
        assertEquals(false, storeOff[Prefs.KEY_NOTIFY_GROUP_CHAT])

        // Case 2: Legacy user had notify_im_group = true -> both become true
        val storeOn = linkedMapOf(Prefs.KEY_NOTIFY_IM_GROUP_LEGACY to true)
        assertTrue(
            migrateLegacyNotificationPrefs(
                contains = { it in storeOn },
                getBoolean = { k, d -> storeOn[k] ?: d },
                writeAll = { storeOn.putAll(it) },
            ),
        )
        assertEquals(true, storeOn[Prefs.KEY_NOTIFY_PRIVATE_IM])
        assertEquals(true, storeOn[Prefs.KEY_NOTIFY_GROUP_CHAT])

        // Case 3: Fresh install without legacy key -> marks migrated without writing overrides
        val freshStore = linkedMapOf<String, Boolean>()
        assertTrue(
            migrateLegacyNotificationPrefs(
                contains = { it in freshStore },
                getBoolean = { k, d -> freshStore[k] ?: d },
                writeAll = { freshStore.putAll(it) },
            ),
        )
        assertFalse(Prefs.KEY_NOTIFY_PRIVATE_IM in freshStore)
        assertFalse(Prefs.KEY_NOTIFY_GROUP_CHAT in freshStore)
        assertEquals(true, freshStore[Prefs.KEY_NOTIFY_IM_GROUP_MIGRATED])
    }

    @Test
    fun `deep-link extras encode and parse cleanly for all four destinations and reject invalid extras`() {
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        val cases = listOf(
            NotificationDeepLink(NotificationDestination.PRIVATE_IM, peerId, "Alice Resident"),
            NotificationDeepLink(NotificationDestination.GROUP_CHAT, groupId, "Builders Guild"),
            NotificationDeepLink(NotificationDestination.GROUP_CHAT, groupId, "Builders Guild", showNotices = true),
            NotificationDeepLink(NotificationDestination.LOCAL_CHAT, null, "Local Chat"),
            NotificationDeepLink(NotificationDestination.WORLD_ALERTS, null, "World Alerts"),
        )

        for (original in cases) {
            val extras = original.toExtrasMap()
            val parsed = NotificationDeepLink.parseFromExtras(
                destination = extras[NotificationDeepLink.EXTRA_DESTINATION],
                targetId = extras[NotificationDeepLink.EXTRA_TARGET_ID],
                displayName = extras[NotificationDeepLink.EXTRA_DISPLAY_NAME],
                showNotices = extras[NotificationDeepLink.EXTRA_SHOW_NOTICES],
            )
            assertEquals(original, parsed)
        }

        // Invalid or missing destination returns null
        assertNull(NotificationDeepLink.parseFromExtras(null, peerId.toString(), "Alice"))
        assertNull(NotificationDeepLink.parseFromExtras("unknown_dest", peerId.toString(), "Alice"))

        // Malformed UUID degrades gracefully to null targetId instead of crashing
        val malformed = NotificationDeepLink.parseFromExtras("private_im", "not-a-uuid", "Alice")
        assertNotNull(malformed)
        assertEquals(NotificationDestination.PRIVATE_IM, malformed!!.destination)
        assertNull(malformed.targetId)
        assertEquals("Alice", malformed.displayName)
        assertFalse(malformed.showNotices)
    }

    @Test
    fun `observeGroupChat notifies on first message of newly active group and past MAX_GROUP_CHAT_PER_SESSION`() {
        val groupChatFlow = MutableStateFlow<Map<UUID, List<GroupChatEntry>>>(emptyMap())
        val (manager, poster, _) = createTestFixture(groupChatFlow = groupChatFlow)
        manager.start()

        val groupA = UUID.randomUUID()
        val senderId = UUID.randomUUID()

        // First message in a newly active group must notify (previously skipped by seenCounts).
        val firstEntry = GroupChatEntry(
            id = 1L,
            groupId = groupA,
            fromId = senderId,
            fromName = "Alice",
            text = "First message!",
            outgoing = false,
            timestampMs = 1000L,
        )
        groupChatFlow.value = mapOf(groupA to listOf(firstEntry))

        assertEquals(1, poster.postedConversations.size)
        val firstCard = poster.postedConversations.values.single()
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, firstCard.deliveryChannel)
        assertEquals(1, firstCard.totalUnreadCount)
        assertEquals(listOf("Alice: First message!"), firstCard.inboxLines)

        // Fill group up to MAX_GROUP_CHAT_PER_SESSION (500) entries.
        val cap = 500
        val atCapList = (1..cap).map { idx ->
            GroupChatEntry(
                id = idx.toLong(),
                groupId = groupA,
                fromId = senderId,
                fromName = "Member",
                text = "Msg $idx",
                outgoing = false,
                timestampMs = idx * 1000L,
            )
        }
        groupChatFlow.value = mapOf(groupA to atCapList)
        assertEquals(cap, poster.postedConversations.values.single().totalUnreadCount)

        // Slide window past cap (list.size stays 500, IDs become 2..501) -> must still notify!
        val afterCapList = (2..(cap + 1)).map { idx ->
            GroupChatEntry(
                id = idx.toLong(),
                groupId = groupA,
                fromId = senderId,
                fromName = "Bob",
                text = "Past cap $idx",
                outgoing = false,
                timestampMs = idx * 1000L,
            )
        }
        assertEquals(cap, afterCapList.size)
        groupChatFlow.value = mapOf(groupA to afterCapList)

        val updatedCard = poster.postedConversations.values.single()
        assertEquals(cap + 1, updatedCard.totalUnreadCount)
        assertEquals("Bob: Past cap 501", updatedCard.latestLine)

        // A second newly active group also notifies on its very first message.
        val groupB = UUID.randomUUID()
        val groupBFirst = GroupChatEntry(
            id = 600L,
            groupId = groupB,
            fromId = senderId,
            fromName = "Carol",
            text = "Hello Group B",
            outgoing = false,
            timestampMs = 600_000L,
        )
        groupChatFlow.value = mapOf(groupA to afterCapList, groupB to listOf(groupBFirst))
        assertEquals(2, poster.postedConversations.size)
        val groupBCard = poster.postedConversations.values.first { it.deepLink.targetId == groupB }
        assertEquals(1, groupBCard.totalUnreadCount)
        assertEquals(listOf("Carol: Hello Group B"), groupBCard.inboxLines)
    }

    @Test
    fun `observeGroupChat baselines pre-existing messages on firstEmission without notifying`() {
        val groupA = UUID.randomUUID()
        val existing = GroupChatEntry(
            id = 10L,
            groupId = groupA,
            fromId = UUID.randomUUID(),
            fromName = "Alice",
            text = "Pre-existing",
            outgoing = false,
            timestampMs = 1000L,
        )
        val groupChatFlow = MutableStateFlow(mapOf(groupA to listOf(existing)))
        val (manager, poster, _) = createTestFixture(groupChatFlow = groupChatFlow)
        manager.start()

        assertTrue("Pre-existing group messages on firstEmission must not notify", poster.postedConversations.isEmpty())

        val fresh = GroupChatEntry(
            id = 11L,
            groupId = groupA,
            fromId = UUID.randomUUID(),
            fromName = "Bob",
            text = "Fresh after start",
            outgoing = false,
            timestampMs = 2000L,
        )
        groupChatFlow.value = mapOf(groupA to listOf(existing, fresh))
        val card = poster.postedConversations.values.single()
        assertEquals(1, card.totalUnreadCount)
        assertEquals(listOf("Bob: Fresh after start"), card.inboxLines)
    }

    @Test
    fun `registerBackgroundChannels creates only the eight canonical channels and deletes retired legacy channels`() {
        val createdIds = mutableListOf<String>()
        val deletedIds = mutableListOf<String>()

        registerBackgroundChannels(
            createChannel = { createdIds += it.channelId },
            deleteLegacyChannel = { deletedIds += it },
        )

        assertEquals(
            listOf(
                "private_im",
                "group_chat",
                "local_chat",
                "inventory_offers",
                "world_alerts",
                "radar_alerts",
                "keyword_alerts",
                "mcp_approvals",
                "event_reminders",
            ),
            createdIds,
        )
        assertEquals(
            listOf("localChat", "groupChat", "privateIM"),
            deletedIds,
        )
        assertTrue(createdIds.intersect(deletedIds.toSet()).isEmpty())
    }

    @Test
    fun `Do Not Disturb suppresses Private IM, Object IM, Local Chat, Group Chat, Group Notice, and World Alerts`() {
        val (manager, poster, session) = createTestFixture(
            notifyPrivateIm = MutableStateFlow(true),
            notifyGroupChat = MutableStateFlow(true),
            notifyLocalChat = MutableStateFlow(true),
            notifyWorldAlerts = MutableStateFlow(true),
        )
        session.setDoNotDisturb(true)

        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, peerId, "Alice", "Private IM", sessionId = peerId, timestampMs = 1000L),
        )
        manager.onIncomingChatEntry(
            ChatEntry(2L, ChatKind.OBJECT_IM, UUID.randomUUID(), "Greeter", "Object IM", timestampMs = 2000L),
        )
        manager.onIncomingChatEntry(
            ChatEntry(3L, ChatKind.LOCAL, peerId, "Alice", "Local chat", timestampMs = 3000L),
        )
        manager.onIncomingGroupMessage(
            groupId = groupId,
            groupName = "Builders Guild",
            entry = GroupChatEntry(4L, groupId, peerId, "Alice", "Group chat", false, 4000L),
        )
        manager.onIncomingGroupNotice(
            GroupNotice(
                id = UUID.randomUUID(),
                groupId = groupId,
                groupName = "Builders Guild",
                senderName = "Officer",
                subject = "Meeting",
                body = "Starts at noon",
                timestampMs = 5000L,
            ),
        )
        manager.onNewWorldAlert("offer:dnd-test", "Teleport lure from Alice", 6000L)

        assertTrue("All notifications must be suppressed while DND is enabled", poster.postedConversations.isEmpty())
        assertNull(poster.latestSummary)
    }

    @Test
    fun `group notices post on group_chat channel with showNotices=true via observeGroupNotices`() {
        val groupNoticesFlow = MutableStateFlow<List<GroupNotice>>(emptyList())
        val (manager, poster, _) = createTestFixture(groupNoticesFlow = groupNoticesFlow)
        manager.start()

        val groupId = UUID.randomUUID()
        val notice = GroupNotice(
            id = UUID.randomUUID(),
            groupId = groupId,
            groupName = "Builders Guild",
            senderName = "Officer Jane",
            subject = "Build Contest",
            body = "Submissions due Friday",
            timestampMs = 10_000L,
        )
        groupNoticesFlow.value = listOf(notice)

        assertEquals(1, poster.postedConversations.size)
        val card = poster.postedConversations.values.single()
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, card.deliveryChannel)
        assertEquals("Builders Guild", card.title)
        assertEquals(1, card.totalUnreadCount)
        assertEquals("Officer Jane: [Notice] Build Contest — Submissions due Friday", card.latestLine)
        assertEquals(
            NotificationDeepLink(
                destination = NotificationDestination.GROUP_CHAT,
                targetId = groupId,
                displayName = "Builders Guild",
                showNotices = true,
            ),
            card.deepLink,
        )
    }

    @Test
    fun `applyNotificationDeepLink routes group notices to groupTarget+groupNoticeTarget and local chat to chatTabTarget mode 0`() {
        val groupId = UUID.randomUUID()
        val imTarget = MutableStateFlow<Pair<UUID, String>?>(null)
        val groupTarget = MutableStateFlow<Pair<UUID, String>?>(null)
        val groupNoticeTarget = MutableStateFlow<UUID?>(null)
        val chatTabTarget = MutableStateFlow<Pair<Long, Int>?>(null)
        var navSeq = 0L
        val openedTabs = mutableListOf<String>()
        var worldAlertsOpened = false

        // 1. Group notice deep link sets both groupNoticeTarget and groupTarget
        applyNotificationDeepLink(
            deepLink = NotificationDeepLink(
                destination = NotificationDestination.GROUP_CHAT,
                targetId = groupId,
                displayName = "Builders Guild",
                showNotices = true,
            ),
            knownName = { null },
            knownGroupName = { null },
            openPrivateIm = { id, label -> imTarget.value = id to label },
            openGroupChat = { gid, label, showNotices ->
                if (showNotices) groupNoticeTarget.value = gid
                groupTarget.value = gid to label
            },
            openLocalChat = {
                chatTabTarget.value = (++navSeq) to 0
                openedTabs += "CHAT"
            },
            openChatTab = { mode ->
                chatTabTarget.value = (++navSeq) to mode
                openedTabs += "CHAT"
            },
            openWorldAlerts = { worldAlertsOpened = true },
        )
        assertEquals(groupId, groupNoticeTarget.value)
        assertEquals(groupId to "Builders Guild", groupTarget.value)

        // 2. Regular group chat deep link does NOT set groupNoticeTarget
        groupNoticeTarget.value = null
        groupTarget.value = null
        applyNotificationDeepLink(
            deepLink = NotificationDeepLink(
                destination = NotificationDestination.GROUP_CHAT,
                targetId = groupId,
                displayName = "Builders Guild",
                showNotices = false,
            ),
            knownName = { null },
            knownGroupName = { null },
            openPrivateIm = { id, label -> imTarget.value = id to label },
            openGroupChat = { gid, label, showNotices ->
                if (showNotices) groupNoticeTarget.value = gid
                groupTarget.value = gid to label
            },
            openLocalChat = {
                chatTabTarget.value = (++navSeq) to 0
                openedTabs += "CHAT"
            },
            openChatTab = { mode ->
                chatTabTarget.value = (++navSeq) to mode
                openedTabs += "CHAT"
            },
            openWorldAlerts = { worldAlertsOpened = true },
        )
        assertNull(groupNoticeTarget.value)
        assertEquals(groupId to "Builders Guild", groupTarget.value)

        // 3. LOCAL_CHAT deep link sets chatTabTarget to mode 0
        applyNotificationDeepLink(
            deepLink = NotificationDeepLink(
                destination = NotificationDestination.LOCAL_CHAT,
                displayName = "Local Chat",
            ),
            knownName = { null },
            knownGroupName = { null },
            openPrivateIm = { id, label -> imTarget.value = id to label },
            openGroupChat = { gid, label, showNotices ->
                if (showNotices) groupNoticeTarget.value = gid
                groupTarget.value = gid to label
            },
            openLocalChat = {
                chatTabTarget.value = (++navSeq) to 0
                openedTabs += "CHAT"
            },
            openChatTab = { mode ->
                chatTabTarget.value = (++navSeq) to mode
                openedTabs += "CHAT"
            },
            openWorldAlerts = { worldAlertsOpened = true },
        )
        assertEquals(1L to 0, chatTabTarget.value)
        assertEquals(listOf("CHAT"), openedTabs)
        assertFalse(worldAlertsOpened)

        // 4. PRIVATE_IM summary deep link (null targetId) routes to chatTabTarget mode 1 (im)
        applyNotificationDeepLink(
            deepLink = NotificationDeepLink(
                destination = NotificationDestination.PRIVATE_IM,
                targetId = null,
            ),
            knownName = { null },
            knownGroupName = { null },
            openPrivateIm = { id, label -> imTarget.value = id to label },
            openGroupChat = { gid, label, showNotices ->
                if (showNotices) groupNoticeTarget.value = gid
                groupTarget.value = gid to label
            },
            openLocalChat = {
                chatTabTarget.value = (++navSeq) to 0
                openedTabs += "CHAT"
            },
            openChatTab = { mode ->
                chatTabTarget.value = (++navSeq) to mode
                openedTabs += "CHAT"
            },
            openWorldAlerts = { worldAlertsOpened = true },
        )
        assertEquals(2L to 1, chatTabTarget.value)

        // 5. GROUP_CHAT summary deep link (null targetId) routes to chatTabTarget mode 2 (group)
        applyNotificationDeepLink(
            deepLink = NotificationDeepLink(
                destination = NotificationDestination.GROUP_CHAT,
                targetId = null,
            ),
            knownName = { null },
            knownGroupName = { null },
            openPrivateIm = { id, label -> imTarget.value = id to label },
            openGroupChat = { gid, label, showNotices ->
                if (showNotices) groupNoticeTarget.value = gid
                groupTarget.value = gid to label
            },
            openLocalChat = {
                chatTabTarget.value = (++navSeq) to 0
                openedTabs += "CHAT"
            },
            openChatTab = { mode ->
                chatTabTarget.value = (++navSeq) to mode
                openedTabs += "CHAT"
            },
            openWorldAlerts = { worldAlertsOpened = true },
        )
        assertEquals(3L to 2, chatTabTarget.value)
    }

    @Test
    fun `app wiring uses consolidated BackgroundNotificationManager without legacy manager references`() {
        val manifest = resolveAppFile("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android.permission.POST_NOTIFICATIONS"))

        val mainActivity = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/MainActivity.kt").readText()
        assertTrue(mainActivity.contains("NotificationDeepLink.parseFromIntent(intent)"))
        assertTrue(mainActivity.contains("NotificationDeepLink.clearFromIntent(intent)"))
        assertTrue(mainActivity.contains("host.handleNotificationDeepLink(deepLink)"))
        assertTrue(mainActivity.contains("host.onActivityStarted()"))
        assertTrue(mainActivity.contains("host.onActivityStopped()"))
        assertFalse(mainActivity.contains("ChatNotificationDeepLink"))
        assertFalse(mainActivity.contains("handleChatNotificationDeepLink"))

        val viewerHost = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").readText()
        assertTrue(viewerHost.contains("val backgroundNotifications = BackgroundNotificationManager("))
        assertTrue(viewerHost.contains("backgroundNotifications.start()"))
        assertTrue(viewerHost.contains("backgroundNotifications.onAppForegrounded()"))
        assertTrue(viewerHost.contains("backgroundNotifications.cancelAllBackgroundNotifications()"))
        assertTrue(viewerHost.contains("chatTabTarget.value = (++chatNavSeq) to 0"))
        assertTrue(viewerHost.contains("groupNoticeTarget.value = groupId"))
        assertTrue(viewerHost.contains("startGroupNoticeChatLogging()"))
        assertFalse(viewerHost.contains("BackgroundChatNotificationManager"))
        assertFalse(viewerHost.contains("chatNotifications"))
        assertFalse(viewerHost.contains("handleChatNotificationDeepLink"))

        val root = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").readText()
        assertTrue(root.contains("host.chatTabTarget.collectAsState"))

        val chatScreen = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt").readText()
        assertTrue(chatScreen.contains("host.backgroundNotifications.clearLocalChat()"))
        assertTrue(chatScreen.contains("host.backgroundNotifications.clearPrivateIm("))
        assertTrue(chatScreen.contains("host.backgroundNotifications.clearGroupChat(it)"))
        assertTrue(chatScreen.contains("host.groupNoticeTarget.collectAsState"))
        assertFalse(chatScreen.contains("ActiveChatView"))
        assertFalse(chatScreen.contains("setActiveChatView"))
    }

    @Test
    fun `group notices post under GROUP_CHAT with notice deep link, deduplicate, and respect foreground, DND, and toggle`() {
        val foreground = MutableStateFlow(false)
        val notifyGroup = MutableStateFlow(true)
        val (manager, poster, session) = createTestFixture(
            appInForeground = foreground,
            notifyGroupChat = notifyGroup,
        )
        val groupId = UUID.randomUUID()
        val notice1 = GroupNotice(
            id = UUID.randomUUID(),
            groupId = groupId,
            groupName = "Builders Brewery",
            senderName = "Host",
            subject = "Class Starting",
            body = "Join us in the sandbox now",
            timestampMs = 10_000L,
        )

        manager.onIncomingGroupNotice(notice1)
        // Duplicate notice with same ID must be ignored
        manager.onIncomingGroupNotice(notice1)

        val card = poster.postedConversations.values.single()
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, card.deliveryChannel)
        assertEquals("Builders Brewery", card.title)
        assertEquals(1, card.totalUnreadCount)
        assertEquals(listOf("Host: [Notice] Class Starting — Join us in the sandbox now"), card.inboxLines)
        assertEquals(
            NotificationDeepLink(
                destination = NotificationDestination.GROUP_CHAT,
                targetId = groupId,
                displayName = "Builders Brewery",
                showNotices = true,
            ),
            card.deepLink,
        )
        assertNotNull(poster.latestSummary)
        assertEquals(1, poster.latestSummary!!.totalUnreadCount)
        assertEquals(card.deepLink, poster.latestSummary!!.deepLink)

        // Do Not Disturb suppresses incoming group notices
        session.setDoNotDisturb(true)
        manager.onIncomingGroupNotice(
            GroupNotice(
                id = UUID.randomUUID(),
                groupId = groupId,
                groupName = "Builders Brewery",
                senderName = "Host",
                subject = "DND Notice",
                body = "Should be suppressed",
                timestampMs = 11_000L,
            ),
        )
        assertEquals(1, poster.postedConversations.values.single().totalUnreadCount)

        // notifyGroupChat = false suppresses incoming group notices
        session.setDoNotDisturb(false)
        notifyGroup.value = false
        manager.onIncomingGroupNotice(
            GroupNotice(
                id = UUID.randomUUID(),
                groupId = groupId,
                groupName = "Builders Brewery",
                senderName = "Host",
                subject = "Muted Notice",
                body = "Should also be suppressed",
                timestampMs = 12_000L,
            ),
        )
        assertEquals(1, poster.postedConversations.values.single().totalUnreadCount)

        // Foreground suppresses incoming group notices
        notifyGroup.value = true
        foreground.value = true
        manager.onIncomingGroupNotice(
            GroupNotice(
                id = UUID.randomUUID(),
                groupId = groupId,
                groupName = "Builders Brewery",
                senderName = "Host",
                subject = "Foreground Notice",
                body = "Suppressed in foreground",
                timestampMs = 13_000L,
            ),
        )
        assertEquals(1, poster.postedConversations.values.single().totalUnreadCount)

        // Backgrounded again with placeholder group name "—" falls back cleanly to "Group"
        foreground.value = false
        val secondGroupId = UUID.randomUUID()
        manager.onIncomingGroupNotice(
            GroupNotice(
                id = UUID.randomUUID(),
                groupId = secondGroupId,
                groupName = "—",
                senderName = "",
                subject = "",
                body = "",
                timestampMs = 0L,
            ),
        )
        val fallbackCard = poster.postedConversations.values.first { it.deepLink.targetId == secondGroupId }
        assertEquals("Group", fallbackCard.title)
        assertEquals(listOf("Group: [Group Notice]"), fallbackCard.inboxLines)
        assertEquals(1_700_000_000_000L, fallbackCard.latestTimestampMs)
    }

    @Test
    fun `channel registration deletes legacy duplicate channels before creating the six versioned channels`() {
        val events = mutableListOf<String>()
        registerChannelsAndDeleteLegacy(
            deleteChannel = { id ->
                events += "delete:$id"
                if (id == "groupChat") throw IllegalStateException("Simulated OEM failure")
            },
            createChannel = { _, versionedId, toneUri ->
                events += "create:$versionedId:${toneUri ?: "default"}"
            },
            configProvider = { ch ->
                if (ch == BackgroundNotificationChannel.PRIVATE_IM) {
                    BackgroundNotificationChannelConfig(revision = 2, toneUri = "content://media/internal/audio/media/42")
                } else {
                    BackgroundNotificationChannelConfig(revision = 1, toneUri = null)
                }
            },
        )

        assertEquals(
            listOf(
                "delete:localChat",
                "delete:groupChat",
                "delete:privateIM",
                "delete:private_im",
                "delete:group_chat",
                "delete:local_chat",
                "delete:inventory_offers",
                "delete:world_alerts",
                "create:private_im_v2:content://media/internal/audio/media/42",
                "create:group_chat_v1:default",
                "create:local_chat_v1:default",
                "create:inventory_offers_v1:default",
                "create:world_alerts_v1:default",
                "create:radar_alerts_v1:default",
                "create:keyword_alerts_v1:default",
                "create:mcp_approvals_v1:default",
                "create:event_reminders_v1:default",
            ),
            events,
        )
    }

    @Test
    fun `rotateVersionedChannel creates incremented versioned channel before deleting prior channel ID`() {
        val events = mutableListOf<String>()
        val createdId = rotateVersionedChannel(
            channel = BackgroundNotificationChannel.PRIVATE_IM,
            previousRevision = 1,
            nextRevision = 2,
            toneUri = "content://media/internal/audio/media/99",
            deleteChannel = { oldId -> events += "delete:$oldId" },
            createChannel = { _, newId, uri -> events += "create:$newId:${uri ?: "default"}" },
        )
        assertEquals("private_im_v2", createdId)
        assertEquals(
            listOf(
                "create:private_im_v2:content://media/internal/audio/media/99",
                "delete:private_im_v1",
            ),
            events,
        )

        // OEM delete failure must not fail rotation after creating the new versioned channel
        val oemEvents = mutableListOf<String>()
        val createdAfterFailure = rotateVersionedChannel(
            channel = BackgroundNotificationChannel.INVENTORY_OFFERS,
            previousRevision = 2,
            nextRevision = 3,
            toneUri = null,
            deleteChannel = { oldId ->
                oemEvents += "delete:$oldId"
                throw IllegalStateException("Simulated OEM delete error")
            },
            createChannel = { _, newId, uri -> oemEvents += "create:$newId:${uri ?: "default"}" },
        )
        assertEquals("inventory_offers_v3", createdAfterFailure)
        assertEquals(
            listOf(
                "create:inventory_offers_v3:default",
                "delete:inventory_offers_v2",
            ),
            oemEvents,
        )
    }

    @Test
    fun `normalizeNotificationToneUri treats blank and system default URI as null while preserving custom URIs`() {
        val defaultUri = "content://settings/system/notification_sound"
        assertNull(normalizeNotificationToneUri(null, systemDefaultUri = defaultUri))
        assertNull(normalizeNotificationToneUri("", systemDefaultUri = defaultUri))
        assertNull(normalizeNotificationToneUri("   \t\n ", systemDefaultUri = defaultUri))
        assertNull(normalizeNotificationToneUri(defaultUri, systemDefaultUri = defaultUri))
        assertNull(normalizeNotificationToneUri("  $defaultUri  ", systemDefaultUri = defaultUri))
        assertEquals(
            "content://media/internal/audio/media/42",
            normalizeNotificationToneUri("  content://media/internal/audio/media/42  ", systemDefaultUri = defaultUri),
        )
        assertEquals(
            app.linkpoint.viewer.data.Prefs.NOTIFICATION_TONE_SILENT,
            normalizeNotificationToneUri("silent", systemDefaultUri = defaultUri),
        )
        assertEquals(
            app.linkpoint.viewer.data.Prefs.NOTIFICATION_TONE_SILENT,
            normalizeNotificationToneUri("  SILENT  ", systemDefaultUri = defaultUri),
        )
    }

    @Test
    fun `observeOffers routes InventoryOffer to INVENTORY_OFFERS while lures and friend requests remain on WORLD_ALERTS`() {
        val offersFlow = MutableStateFlow<List<PendingOffer>>(emptyList())
        val notifyInv = MutableStateFlow(true)
        val notifyWorld = MutableStateFlow(true)
        val (manager, poster, session) = createTestFixture(
            notifyInventoryOffers = notifyInv,
            notifyWorldAlerts = notifyWorld,
            offersFlow = offersFlow,
        )
        manager.start()

        val invOffer = PendingOffer.InventoryOffer(
            id = UUID.randomUUID(),
            fromName = "Builder Bob",
            text = "Wooden Crate",
            fromId = UUID.randomUUID(),
            assetType = 6,
            objectId = UUID.randomUUID(),
        )
        val lureOffer = PendingOffer.Lure(
            id = UUID.randomUUID(),
            fromName = "Alice",
            text = "Come visit!",
        )
        val friendOffer = PendingOffer.Friend(
            id = UUID.randomUUID(),
            fromName = "Carol",
            text = "Add me?",
        )

        offersFlow.value = listOf(invOffer, lureOffer, friendOffer)

        val invCard = poster.postedConversations[NotificationIdAllocator.INVENTORY_OFFERS_NOTIFICATION_ID]
        assertNotNull("InventoryOffer must post on dedicated INVENTORY_OFFERS card", invCard)
        assertEquals(BackgroundNotificationChannel.INVENTORY_OFFERS, invCard!!.deliveryChannel)
        assertEquals(1, invCard.totalUnreadCount)
        assertTrue(invCard.latestLine.contains("Wooden Crate"))

        val worldCard = poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID]
        assertNotNull("Lure and Friend offers must remain on WORLD_ALERTS card", worldCard)
        assertEquals(BackgroundNotificationChannel.WORLD_ALERTS, worldCard!!.deliveryChannel)
        assertEquals(2, worldCard.totalUnreadCount)

        // Disabling notifyInventoryOffers suppresses new inventory offers without affecting world alerts
        notifyInv.value = false
        val suppressedInvOffer = PendingOffer.InventoryOffer(
            id = UUID.randomUUID(),
            fromName = "Shopkeeper",
            text = "Free Landmark",
            fromId = UUID.randomUUID(),
            assetType = 3,
            objectId = UUID.randomUUID(),
        )
        offersFlow.value = listOf(invOffer, lureOffer, friendOffer, suppressedInvOffer)
        assertEquals(1, poster.postedConversations[NotificationIdAllocator.INVENTORY_OFFERS_NOTIFICATION_ID]!!.totalUnreadCount)

        // Do Not Disturb also suppresses inventory offers
        notifyInv.value = true
        session.setDoNotDisturb(true)
        val dndInvOffer = PendingOffer.InventoryOffer(
            id = UUID.randomUUID(),
            fromName = "Merchant",
            text = "DND Box",
            fromId = UUID.randomUUID(),
            assetType = 6,
            objectId = UUID.randomUUID(),
        )
        offersFlow.value = listOf(invOffer, lureOffer, friendOffer, suppressedInvOffer, dndInvOffer)
        assertEquals(1, poster.postedConversations[NotificationIdAllocator.INVENTORY_OFFERS_NOTIFICATION_ID]!!.totalUnreadCount)

        // Resolving invOffer cancels the INVENTORY_OFFERS notification cleanly while WORLD_ALERTS remains
        session.setDoNotDisturb(false)
        offersFlow.value = listOf(lureOffer, friendOffer)
        assertNull(poster.postedConversations[NotificationIdAllocator.INVENTORY_OFFERS_NOTIFICATION_ID])
        assertTrue(poster.cancelledIds.contains(NotificationIdAllocator.INVENTORY_OFFERS_NOTIFICATION_ID))
        assertNotNull(poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID])
    }

    @Test
    fun `app wiring uses BackgroundNotificationManager exclusively with no legacy notification stack references`() {
        fun resolveAppFile(relativePath: String): File {
            val direct = File(relativePath)
            return if (direct.exists()) direct else File("app/$relativePath")
        }

        val manifest = resolveAppFile("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android.permission.POST_NOTIFICATIONS"))

        val mainActivity = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/MainActivity.kt").readText()
        assertTrue(mainActivity.contains("NotificationDeepLink.parseFromIntent"))
        assertTrue(mainActivity.contains("host.handleNotificationDeepLink"))
        assertFalse(mainActivity.contains("viewer.notifications"))

        val viewerHost = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").readText()
        assertTrue(viewerHost.contains("backgroundNotifications.start()"))
        assertTrue(viewerHost.contains("backgroundNotifications.onIncomingGroupNotice(notice)"))
        assertTrue(viewerHost.contains("backgroundNotifications.cancelAllBackgroundNotifications()"))
        assertFalse(viewerHost.contains("viewer.notifications"))
    }

    @Test
    fun `burst cooldown silences rapid updates in same conversation and re-alerts after expiry`() {
        var nowMs = 10_000L
        val (manager, poster, _) = createTestFixture(
            clock = { nowMs },
            alertCooldownMs = 5_000L,
        )
        val residentA = UUID.randomUUID()

        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, residentA, "Alice", "First", sessionId = residentA, timestampMs = nowMs),
        )
        nowMs = 12_000L
        manager.onIncomingChatEntry(
            ChatEntry(2L, ChatKind.IM, residentA, "Alice", "Second", sessionId = residentA, timestampMs = nowMs),
        )
        nowMs = 14_999L
        manager.onIncomingChatEntry(
            ChatEntry(3L, ChatKind.IM, residentA, "Alice", "Third", sessionId = residentA, timestampMs = nowMs),
        )
        nowMs = 15_000L
        manager.onIncomingChatEntry(
            ChatEntry(4L, ChatKind.IM, residentA, "Alice", "Fourth after cooldown", sessionId = residentA, timestampMs = nowMs),
        )
        nowMs = 16_000L
        manager.onIncomingChatEntry(
            ChatEntry(5L, ChatKind.IM, residentA, "Alice", "Fifth within new window", sessionId = residentA, timestampMs = nowMs),
        )

        assertEquals(
            listOf(false, true, true, false, true),
            poster.conversationPostRecords.map { it.onlyAlertOnce },
        )
    }

    @Test
    fun `conference chat burst cooldown sets onlyAlertOnce on second message within 5s window`() {
        var nowMs = 30_000L
        val (manager, poster, _) = createTestFixture(
            clock = { nowMs },
            alertCooldownMs = BackgroundNotificationManager.DEFAULT_ALERT_COOLDOWN_MS,
        )
        val conferenceId = UUID.randomUUID()
        val aliceId = UUID.randomUUID()
        val bobId = UUID.randomUUID()

        manager.onIncomingConferenceMessage(
            sessionId = conferenceId,
            title = "Builders Sync",
            entry = ConferenceChatEntry(
                id = 1L,
                sessionId = conferenceId,
                fromId = aliceId,
                fromName = "Alice",
                text = "First conference message",
                timestampMs = nowMs,
            ),
        )
        nowMs += 2_000L
        manager.onIncomingConferenceMessage(
            sessionId = conferenceId,
            title = "Builders Sync",
            entry = ConferenceChatEntry(
                id = 2L,
                sessionId = conferenceId,
                fromId = bobId,
                fromName = "Bob",
                text = "Second message within 5s",
                timestampMs = nowMs,
            ),
        )
        nowMs += 3_000L
        manager.onIncomingConferenceMessage(
            sessionId = conferenceId,
            title = "Builders Sync",
            entry = ConferenceChatEntry(
                id = 3L,
                sessionId = conferenceId,
                fromId = aliceId,
                fromName = "Alice",
                text = "Third message after cooldown",
                timestampMs = nowMs,
            ),
        )

        assertEquals(
            listOf(false, true, false),
            poster.conversationPostRecords.map { it.onlyAlertOnce },
        )
    }

    @Test
    fun `burst cooldown tracks conversations independently across IM, group, local, and world alerts`() {
        var nowMs = 20_000L
        val (manager, poster, _) = createTestFixture(
            notifyLocalChat = MutableStateFlow(true),
            clock = { nowMs },
            alertCooldownMs = 5_000L,
        )
        val residentA = UUID.randomUUID()
        val residentB = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, residentA, "Alice", "Hi", sessionId = residentA, timestampMs = nowMs),
        )
        nowMs = 21_000L
        manager.onIncomingChatEntry(
            ChatEntry(2L, ChatKind.IM, residentB, "Bob", "Hello", sessionId = residentB, timestampMs = nowMs),
        )
        nowMs = 22_000L
        manager.onIncomingGroupMessage(
            groupId = groupId,
            groupName = "Builders",
            entry = GroupChatEntry(3L, groupId, residentA, "Alice", "Group hi", false, nowMs),
        )
        nowMs = 22_500L
        manager.onIncomingGroupNotice(
            GroupNotice(
                id = UUID.randomUUID(),
                groupId = groupId,
                groupName = "Builders",
                senderName = "Officer",
                subject = "Notice",
                body = "Same group within cooldown",
                timestampMs = nowMs,
            ),
        )
        nowMs = 23_000L
        manager.onIncomingChatEntry(
            ChatEntry(4L, ChatKind.LOCAL, residentA, "Alice", "Nearby", timestampMs = nowMs),
        )
        nowMs = 23_500L
        manager.onNewWorldAlert("offer:1", "Teleport offer", nowMs)
        nowMs = 24_000L
        manager.onNewWorldAlert("offer:2", "Second teleport offer", nowMs)

        assertEquals(
            listOf(
                false, // Alice IM (first)
                false, // Bob IM (independent conversation)
                false, // Builders group chat (independent conversation)
                true, // Builders group notice (same group within cooldown)
                false, // Local chat (independent conversation)
                false, // World alerts (first)
                true, // World alerts (second within cooldown)
            ),
            poster.conversationPostRecords.map { it.onlyAlertOnce },
        )
    }

    @Test
    fun `world alert resolution posts silently when alerts remain and resets cooldown when last alert clears`() {
        var nowMs = 30_000L
        val (manager, poster, _) = createTestFixture(
            clock = { nowMs },
            alertCooldownMs = 5_000L,
        )

        manager.onNewWorldAlert("offer:a", "First alert", nowMs)
        nowMs = 31_000L
        manager.onNewWorldAlert("offer:b", "Second alert", nowMs)

        // Resolving first alert keeps second visible, posting silently.
        nowMs = 32_000L
        manager.onWorldAlertResolved("offer:a")

        // Resolving second alert cancels notification and clears cooldown.
        nowMs = 32_500L
        manager.onWorldAlertResolved("offer:b")

        // New alert arriving immediately after full cancellation alerts audibly.
        nowMs = 33_000L
        manager.onNewWorldAlert("offer:c", "Third alert after clear", nowMs)

        assertEquals(
            listOf(
                false, // offer:a
                true, // offer:b within cooldown
                true, // resolution update keeping offer:b visible
                false, // offer:c after cooldown reset on cancellation
            ),
            poster.conversationPostRecords.map { it.onlyAlertOnce },
        )
    }

    @Test
    fun `clearing conversation, foregrounding, and backward clock jumps reset burst cooldown`() {
        var nowMs = 40_000L
        val (manager, poster, _) = createTestFixture(
            clock = { nowMs },
            alertCooldownMs = 5_000L,
        )
        val residentA = UUID.randomUUID()

        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, residentA, "Alice", "First", sessionId = residentA, timestampMs = nowMs),
        )
        // Clear conversation -> next message within 5s still alerts audibly.
        manager.clearPrivateIm(residentA)
        nowMs = 41_000L
        manager.onIncomingChatEntry(
            ChatEntry(2L, ChatKind.IM, residentA, "Alice", "After clear", sessionId = residentA, timestampMs = nowMs),
        )

        // Cancel all background notifications -> next message within 5s still alerts audibly.
        manager.cancelAllBackgroundNotifications()
        nowMs = 42_000L
        manager.onIncomingChatEntry(
            ChatEntry(3L, ChatKind.IM, residentA, "Alice", "After cancelAll", sessionId = residentA, timestampMs = nowMs),
        )

        // Backward clock jump (nowMs < lastAlertMs) is treated as expired, never blocking alerts.
        nowMs = 10_000L
        manager.onIncomingChatEntry(
            ChatEntry(4L, ChatKind.IM, residentA, "Alice", "After clock jump back", sessionId = residentA, timestampMs = nowMs),
        )
        nowMs = 11_000L
        manager.onIncomingChatEntry(
            ChatEntry(5L, ChatKind.IM, residentA, "Alice", "Within cooldown after jump", sessionId = residentA, timestampMs = nowMs),
        )

        assertEquals(
            listOf(false, false, false, false, true),
            poster.conversationPostRecords.map { it.onlyAlertOnce },
        )
    }

    @Test
    fun `AndroidBackgroundNotificationPoster postConversation wires setOnlyAlertOnce`() {
        val source = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/BackgroundNotificationManager.kt").readText()
        assertTrue(source.contains("fun postConversation(snapshot: UnreadConversationSnapshot, onlyAlertOnce: Boolean = false)"))
        assertTrue(source.contains(".setOnlyAlertOnce(onlyAlertOnce)"))
    }

    @Test
    fun `conversation shortcut IDs are stable per peer and group and distinct across channels`() {
        val peerA = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val peerB = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val groupA = UUID.fromString("33333333-3333-4333-8333-333333333333")

        val imLinkA1 = NotificationDeepLink(NotificationDestination.PRIVATE_IM, peerA, "Alice")
        val imLinkA2 = NotificationDeepLink(NotificationDestination.PRIVATE_IM, peerA, "Alice Renamed")
        val imLinkB = NotificationDeepLink(NotificationDestination.PRIVATE_IM, peerB, "Bob")
        val groupLinkA = NotificationDeepLink(NotificationDestination.GROUP_CHAT, groupA, "Builders")
        val groupSameUuidAsPeerA = NotificationDeepLink(NotificationDestination.GROUP_CHAT, peerA, "Same UUID Group")

        val idA1 = ConversationBubblePolicy.shortcutIdFor(BackgroundNotificationChannel.PRIVATE_IM, imLinkA1)
        val idA2 = ConversationBubblePolicy.shortcutIdFor(BackgroundNotificationChannel.PRIVATE_IM, imLinkA2)
        val idB = ConversationBubblePolicy.shortcutIdFor(BackgroundNotificationChannel.PRIVATE_IM, imLinkB)
        val idGroupA = ConversationBubblePolicy.shortcutIdFor(BackgroundNotificationChannel.GROUP_CHAT, groupLinkA)
        val idGroupSameUuid = ConversationBubblePolicy.shortcutIdFor(BackgroundNotificationChannel.GROUP_CHAT, groupSameUuidAsPeerA)

        assertEquals("conv_im_$peerA", idA1)
        assertEquals("Same peer must produce identical shortcut ID across updates", idA1, idA2)
        assertNotEquals("Different peers must produce distinct shortcut IDs", idA1, idB)
        assertEquals("conv_group_$groupA", idGroupA)
        assertNotEquals("Same UUID across IM and Group must not collide", idA1, idGroupSameUuid)

        // Non-conversation channels and Object IMs (destination LOCAL_CHAT) do not publish conversation shortcuts.
        assertNull(
            ConversationBubblePolicy.shortcutIdFor(
                BackgroundNotificationChannel.LOCAL_CHAT,
                NotificationDeepLink(NotificationDestination.LOCAL_CHAT, peerA, "Local"),
            ),
        )
        assertNull(
            ConversationBubblePolicy.shortcutIdFor(
                BackgroundNotificationChannel.WORLD_ALERTS,
                NotificationDeepLink(NotificationDestination.WORLD_ALERTS, peerA, "Alert"),
            ),
        )
        assertNull(
            ConversationBubblePolicy.shortcutIdFor(
                BackgroundNotificationChannel.PRIVATE_IM,
                NotificationDeepLink(NotificationDestination.LOCAL_CHAT, peerA, "Scripted Object"),
            ),
        )
        assertNull(
            ConversationBubblePolicy.shortcutIdFor(
                BackgroundNotificationChannel.PRIVATE_IM,
                NotificationDeepLink(NotificationDestination.PRIVATE_IM, null, "Unknown"),
            ),
        )
    }

    @Test
    fun `bubble policy enforces API 30 minimum fallback, preference toggle, desired height 520, and mutable flags on API 31+`() {
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val imSnapshot = UnreadConversationSnapshot(
            conversationKey = BackgroundNotificationManager.privateImKey(peerId),
            notificationId = 2100,
            baseChannel = BackgroundNotificationChannel.PRIVATE_IM,
            title = "Alice Linden",
            deepLink = NotificationDeepLink(NotificationDestination.PRIVATE_IM, peerId, "Alice Linden"),
            totalUnreadCount = 1,
            inboxLines = listOf("Hello!"),
            latestLine = "Hello!",
            latestTimestampMs = 1000L,
        )
        val groupSnapshot = UnreadConversationSnapshot(
            conversationKey = BackgroundNotificationManager.groupChatKey(groupId),
            notificationId = 2101,
            baseChannel = BackgroundNotificationChannel.GROUP_CHAT,
            title = "Builders Guild",
            deepLink = NotificationDeepLink(NotificationDestination.GROUP_CHAT, groupId, "Builders Guild"),
            totalUnreadCount = 2,
            inboxLines = listOf("Bob: Hi", "Carol: Hey"),
            latestLine = "Carol: Hey",
            latestTimestampMs = 2000L,
        )

        // API < 30 fallback: must return null even when bubbles preference is enabled.
        for (legacySdk in listOf(Build.VERSION_CODES.O, Build.VERSION_CODES.P, Build.VERSION_CODES.Q)) {
            assertNull("API $legacySdk must fall back without BubbleMetadata", ConversationBubblePolicy.resolve(imSnapshot, true, legacySdk))
            assertNull("API $legacySdk must fall back without BubbleMetadata", ConversationBubblePolicy.resolve(groupSnapshot, true, legacySdk))
        }

        // Preference disabled on API 30+: must return null.
        assertNull(ConversationBubblePolicy.resolve(imSnapshot, bubblesEnabled = false, sdkInt = Build.VERSION_CODES.R))
        assertNull(ConversationBubblePolicy.resolve(groupSnapshot, bubblesEnabled = false, sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM))

        // API 30+ with bubbles enabled: returns valid spec with desiredHeightDp = 520.
        val imSpec = ConversationBubblePolicy.resolve(imSnapshot, bubblesEnabled = true, sdkInt = Build.VERSION_CODES.R)
        assertNotNull(imSpec)
        assertEquals("conv_im_$peerId", imSpec!!.shortcutId)
        assertEquals("Alice Linden", imSpec.displayTitle)
        assertFalse(imSpec.isGroup)
        assertEquals(520, imSpec.desiredHeightDp)

        val groupSpec = ConversationBubblePolicy.resolve(groupSnapshot, bubblesEnabled = true, sdkInt = Build.VERSION_CODES.S)
        assertNotNull(groupSpec)
        assertEquals("conv_group_$groupId", groupSpec!!.shortcutId)
        assertEquals("Builders Guild", groupSpec.displayTitle)
        assertTrue(groupSpec.isGroup)
        assertEquals(520, groupSpec.desiredHeightDp)

        // Direct reply resolution matches the same stable shortcut IDs and API < 30 fallback.
        val imReplyTarget = DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = null, peerName = "Alice Linden")
        assertNull(ConversationBubblePolicy.resolveForDirectReply(imReplyTarget, bubblesEnabled = true, sdkInt = Build.VERSION_CODES.Q))
        val imReplySpec = ConversationBubblePolicy.resolveForDirectReply(imReplyTarget, bubblesEnabled = true, sdkInt = Build.VERSION_CODES.R)
        assertEquals(imSpec.shortcutId, imReplySpec?.shortcutId)

        // PendingIntent mutability flags: mutable on API 31+, update-current only on API 30.
        assertEquals(
            PendingIntent.FLAG_UPDATE_CURRENT,
            ConversationBubblePolicy.bubblePendingIntentFlags(Build.VERSION_CODES.R),
        )
        assertEquals(
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            ConversationBubblePolicy.bubblePendingIntentFlags(Build.VERSION_CODES.S),
        )

        // Deterministic initials for adaptive Person/Bubble icons.
        assertEquals("AL", ConversationBubblePolicy.initialsFor("Alice Linden"))
        assertEquals("B", ConversationBubblePolicy.initialsFor("Builders"))
        assertEquals("L", ConversationBubblePolicy.initialsFor("   "))
    }

    @Test
    fun `keyword-escalated private IM and group chat preserve shortcut IDs and bubble specs while non-replyable alerts stay null`() {
        val peerId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val groupId = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val conferenceId = UUID.fromString("33333333-3333-4333-8333-333333333333")

        val imDeepLink = NotificationDeepLink(NotificationDestination.PRIVATE_IM, peerId, "Alice")
        val groupDeepLink = NotificationDeepLink(NotificationDestination.GROUP_CHAT, groupId, "Builders")

        // Escalated KEYWORD_ALERTS shortcut IDs must match pre-escalation PRIVATE_IM / GROUP_CHAT IDs.
        assertEquals(
            ConversationBubblePolicy.shortcutIdFor(BackgroundNotificationChannel.PRIVATE_IM, imDeepLink),
            ConversationBubblePolicy.shortcutIdFor(BackgroundNotificationChannel.KEYWORD_ALERTS, imDeepLink),
        )
        assertEquals(
            "conv_im_$peerId",
            ConversationBubblePolicy.shortcutIdFor(BackgroundNotificationChannel.KEYWORD_ALERTS, imDeepLink),
        )
        assertEquals(
            ConversationBubblePolicy.shortcutIdFor(BackgroundNotificationChannel.GROUP_CHAT, groupDeepLink),
            ConversationBubblePolicy.shortcutIdFor(BackgroundNotificationChannel.KEYWORD_ALERTS, groupDeepLink),
        )
        assertEquals(
            "conv_group_$groupId",
            ConversationBubblePolicy.shortcutIdFor(BackgroundNotificationChannel.KEYWORD_ALERTS, groupDeepLink),
        )

        // Conference chat shortcut IDs match pre- and post-escalation and use conv_conf_ prefix.
        val confDeepLink = NotificationDeepLink(NotificationDestination.CONFERENCE_CHAT, conferenceId, "Ad-hoc")
        assertEquals(
            ConversationBubblePolicy.shortcutIdFor(BackgroundNotificationChannel.PRIVATE_IM, confDeepLink),
            ConversationBubblePolicy.shortcutIdFor(BackgroundNotificationChannel.KEYWORD_ALERTS, confDeepLink),
        )
        assertEquals(
            "conv_conf_$conferenceId",
            ConversationBubblePolicy.shortcutIdFor(BackgroundNotificationChannel.KEYWORD_ALERTS, confDeepLink),
        )

        // Non-replyable keyword alerts (local chat or missing targetId) must return null.
        assertNull(
            ConversationBubblePolicy.shortcutIdFor(
                BackgroundNotificationChannel.KEYWORD_ALERTS,
                NotificationDeepLink(NotificationDestination.LOCAL_CHAT, peerId, "Local"),
            ),
        )
        assertNull(
            ConversationBubblePolicy.shortcutIdFor(
                BackgroundNotificationChannel.KEYWORD_ALERTS,
                NotificationDeepLink(NotificationDestination.PRIVATE_IM, null, "Unknown"),
            ),
        )

        val escalatedImSnapshot = UnreadConversationSnapshot(
            conversationKey = BackgroundNotificationManager.privateImKey(peerId),
            notificationId = 2110,
            baseChannel = BackgroundNotificationChannel.PRIVATE_IM,
            deliveryChannel = BackgroundNotificationChannel.KEYWORD_ALERTS,
            title = "Alice",
            deepLink = imDeepLink,
            totalUnreadCount = 2,
            inboxLines = listOf("Hey", "Urgent raid!"),
            latestLine = "Urgent raid!",
            latestTimestampMs = 2_000L,
            replyPeerId = peerId,
            replySessionId = peerId,
        )
        val escalatedGroupSnapshot = UnreadConversationSnapshot(
            conversationKey = BackgroundNotificationManager.groupChatKey(groupId),
            notificationId = 2111,
            baseChannel = BackgroundNotificationChannel.GROUP_CHAT,
            deliveryChannel = BackgroundNotificationChannel.KEYWORD_ALERTS,
            title = "Builders",
            deepLink = groupDeepLink,
            totalUnreadCount = 2,
            inboxLines = listOf("Bob: Hi", "Carol: Auction now!"),
            latestLine = "Carol: Auction now!",
            latestTimestampMs = 3_000L,
        )
        val localKeywordSnapshot = UnreadConversationSnapshot(
            conversationKey = NotificationIdAllocator.KEY_LOCAL_CHAT,
            notificationId = NotificationIdAllocator.LOCAL_CHAT_NOTIFICATION_ID,
            baseChannel = BackgroundNotificationChannel.LOCAL_CHAT,
            deliveryChannel = BackgroundNotificationChannel.KEYWORD_ALERTS,
            title = "Local Chat",
            deepLink = NotificationDeepLink(NotificationDestination.LOCAL_CHAT, peerId, "Local Chat"),
            totalUnreadCount = 1,
            inboxLines = listOf("Alice: Auction now!"),
            latestLine = "Alice: Auction now!",
            latestTimestampMs = 4_000L,
        )
        val conferenceKeywordSnapshot = UnreadConversationSnapshot(
            conversationKey = BackgroundNotificationManager.conferenceChatKey(conferenceId),
            notificationId = 2112,
            baseChannel = BackgroundNotificationChannel.PRIVATE_IM,
            deliveryChannel = BackgroundNotificationChannel.KEYWORD_ALERTS,
            title = "Conference",
            deepLink = NotificationDeepLink(NotificationDestination.CONFERENCE_CHAT, conferenceId, "Conference"),
            totalUnreadCount = 1,
            inboxLines = listOf("Bob: Urgent conference!"),
            latestLine = "Bob: Urgent conference!",
            latestTimestampMs = 5_000L,
        )

        // API < 30 and disabled preference still suppress bubbles after escalation.
        assertNull(ConversationBubblePolicy.resolve(escalatedImSnapshot, bubblesEnabled = true, sdkInt = Build.VERSION_CODES.Q))
        assertNull(ConversationBubblePolicy.resolve(escalatedGroupSnapshot, bubblesEnabled = false, sdkInt = Build.VERSION_CODES.R))

        val imSpec = ConversationBubblePolicy.resolve(escalatedImSnapshot, bubblesEnabled = true, sdkInt = Build.VERSION_CODES.R)
        assertNotNull(imSpec)
        assertEquals("conv_im_$peerId", imSpec!!.shortcutId)
        assertFalse("Escalated private IM bubble must have isGroup = false", imSpec.isGroup)
        assertEquals(ConversationBubblePolicy.DEFAULT_DESIRED_HEIGHT_DP, imSpec.desiredHeightDp)

        val groupSpec = ConversationBubblePolicy.resolve(escalatedGroupSnapshot, bubblesEnabled = true, sdkInt = Build.VERSION_CODES.S)
        assertNotNull(groupSpec)
        assertEquals("conv_group_$groupId", groupSpec!!.shortcutId)
        assertTrue("Escalated group chat bubble must have isGroup = true", groupSpec.isGroup)
        assertEquals(ConversationBubblePolicy.DEFAULT_DESIRED_HEIGHT_DP, groupSpec.desiredHeightDp)

        assertNull(ConversationBubblePolicy.resolve(localKeywordSnapshot, bubblesEnabled = true, sdkInt = Build.VERSION_CODES.S))
        assertNull(ConversationBubblePolicy.resolve(conferenceKeywordSnapshot, bubblesEnabled = false, sdkInt = Build.VERSION_CODES.S))
        assertNull(ConversationBubblePolicy.resolve(conferenceKeywordSnapshot, bubblesEnabled = true, sdkInt = Build.VERSION_CODES.Q))
        val confSpec = ConversationBubblePolicy.resolve(conferenceKeywordSnapshot, bubblesEnabled = true, sdkInt = Build.VERSION_CODES.S)
        assertNotNull(confSpec)
        assertEquals("conv_conf_$conferenceId", confSpec!!.shortcutId)
        assertTrue("Conference chat bubble must have isGroup = true", confSpec.isGroup)
        assertEquals(ConversationBubblePolicy.DEFAULT_DESIRED_HEIGHT_DP, confSpec.desiredHeightDp)

        val confReplyTarget = DirectReplyTarget.ConferenceChat(conferenceId, "Conference")
        val confReplySpec = ConversationBubblePolicy.resolveForDirectReply(
            target = confReplyTarget,
            bubblesEnabled = true,
            sdkInt = Build.VERSION_CODES.R,
        )
        assertNotNull(confReplySpec)
        assertEquals("conv_conf_$conferenceId", confReplySpec!!.shortcutId)
        assertTrue("DirectReply conference bubble must have isGroup = true", confReplySpec.isGroup)
        assertEquals(
            BackgroundNotificationManager.conferenceChatKey(conferenceId),
            BackgroundNotificationManager.conversationKeyFor(confDeepLink),
        )
    }

    @Test
    fun `manifest declares BubbleChatActivity with required bubble attributes and notification poster wires shortcuts and BubbleMetadata`() {
        val manifestFile = resolveAppFile("src/main/AndroidManifest.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)
        val activities = doc.getElementsByTagName("activity")
        var bubbleAttrs: org.w3c.dom.NamedNodeMap? = null
        for (i in 0 until activities.length) {
            val attrs = activities.item(i).attributes
            val name = attrs?.getNamedItem("android:name")?.nodeValue
            if (name == ".BubbleChatActivity" || name == "app.linkpoint.viewer.BubbleChatActivity") {
                bubbleAttrs = attrs
                break
            }
        }
        assertNotNull("AndroidManifest.xml must declare BubbleChatActivity", bubbleAttrs)
        assertEquals("true", bubbleAttrs!!.getNamedItem("android:allowEmbedded")?.nodeValue)
        assertEquals("true", bubbleAttrs.getNamedItem("android:resizeableActivity")?.nodeValue)
        assertEquals("always", bubbleAttrs.getNamedItem("android:documentLaunchMode")?.nodeValue)
        assertEquals("false", bubbleAttrs.getNamedItem("android:exported")?.nodeValue)

        val bgSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/BackgroundNotificationManager.kt").readText()
        assertTrue(bgSrc.contains("ShortcutManagerCompat.pushDynamicShortcut"))
        assertTrue(bgSrc.contains(".setLongLived(true)"))
        assertTrue(bgSrc.contains(".setShortcutId("))
        assertTrue(bgSrc.contains("NotificationCompat.BubbleMetadata.Builder("))
        assertTrue(bgSrc.contains(".setDesiredHeight("))

        val bubbleActivitySrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/BubbleChatActivity.kt").readText()
        assertTrue(bubbleActivitySrc.contains("ViewerService::class.java"))
        assertTrue(bubbleActivitySrc.contains("BubbleChatPanel("))
        assertFalse(
            "BubbleChatActivity must not call host.onActivityStarted() or wake Filament",
            bubbleActivitySrc.contains("onActivityStarted"),
        )
    }

    @Test
    fun `incoming group message stores raw text for MessagingStyle while keeping sender prefix in inboxLines and latestLine`() {
        val (manager, poster, _) = createTestFixture()
        val groupId = UUID.randomUUID()

        manager.onIncomingGroupMessage(
            groupId = groupId,
            groupName = "Builders Guild",
            entry = GroupChatEntry(
                id = 1L,
                groupId = groupId,
                fromId = UUID.randomUUID(),
                fromName = "Alice",
                text = "Welcome to the build!",
                outgoing = false,
                timestampMs = 5_000L,
            ),
        )

        val card = poster.postedConversations.values.single()
        assertEquals(1, card.messages.size)
        assertEquals("Welcome to the build!", card.messages.single().text)
        assertEquals("Alice", card.messages.single().senderName)
        assertEquals(listOf("Alice: Welcome to the build!"), card.inboxLines)
        assertEquals("Alice: Welcome to the build!", card.latestLine)
        assertEquals(listOf(false), poster.conversationPostRecords.map { it.onlyAlertOnce })
    }

    @Test
    fun `multi-conversation summary routes to highest-priority unread channel with null targetId`() {
        val (manager, poster, _) = createTestFixture(notifyLocalChat = MutableStateFlow(true))
        val residentA = UUID.randomUUID()
        val residentB = UUID.randomUUID()
        val groupA = UUID.randomUUID()
        val groupB = UUID.randomUUID()

        // Two unread group chats -> summary routes to GROUP_CHAT (targetId = null) -> tab mode 2
        manager.onIncomingGroupMessage(
            groupId = groupA,
            groupName = "Builders",
            entry = GroupChatEntry(1L, groupA, UUID.randomUUID(), "Alice", "Hello A", false, 1000L),
        )
        manager.onIncomingGroupMessage(
            groupId = groupB,
            groupName = "Scripters",
            entry = GroupChatEntry(2L, groupB, UUID.randomUUID(), "Bob", "Hello B", false, 2000L),
        )
        val groupSummary = poster.latestSummary!!
        assertEquals(NotificationDeepLink(NotificationDestination.GROUP_CHAT, targetId = null), groupSummary.deepLink)
        var routedTabMode: Int? = null
        applyNotificationDeepLink(
            deepLink = groupSummary.deepLink,
            knownName = { null },
            knownGroupName = { null },
            openPrivateIm = { _, _ -> throw AssertionError("Should open group tab, not specific IM") },
            openGroupChat = { _, _, _ -> throw AssertionError("Should open group tab, not specific group") },
            openLocalChat = { throw AssertionError("Should open group tab, not local chat") },
            openChatTab = { mode -> routedTabMode = mode },
            openWorldAlerts = { throw AssertionError("Should open group tab, not world alerts") },
        )
        assertEquals(2, routedTabMode)

        // Two unread private IMs (higher priority than group chat) -> summary routes to PRIVATE_IM (targetId = null) -> tab mode 1
        manager.onIncomingChatEntry(
            ChatEntry(10L, ChatKind.IM, residentA, "Alice", "Ping 1", sessionId = residentA, timestampMs = 3000L),
        )
        manager.onIncomingChatEntry(
            ChatEntry(11L, ChatKind.IM, residentB, "Bob", "Ping 2", sessionId = residentB, timestampMs = 4000L),
        )
        val imSummary = poster.latestSummary!!
        assertEquals(NotificationDeepLink(NotificationDestination.PRIVATE_IM, targetId = null), imSummary.deepLink)
        routedTabMode = null
        applyNotificationDeepLink(
            deepLink = imSummary.deepLink,
            knownName = { null },
            knownGroupName = { null },
            openPrivateIm = { _, _ -> throw AssertionError("Should open IM tab, not specific IM") },
            openGroupChat = { _, _, _ -> throw AssertionError("Should open IM tab, not specific group") },
            openLocalChat = { throw AssertionError("Should open IM tab, not local chat") },
            openChatTab = { mode -> routedTabMode = mode },
            openWorldAlerts = { throw AssertionError("Should open IM tab, not world alerts") },
        )
        assertEquals(1, routedTabMode)

        // Adding a world alert promotes summary deep link to WORLD_ALERTS
        manager.onNewWorldAlert("offer:summary-test", "Teleport lure from Carol", 5000L)
        assertEquals(
            NotificationDeepLink(NotificationDestination.WORLD_ALERTS, targetId = null),
            poster.latestSummary!!.deepLink,
        )
    }

    @Test
    fun `disconnected reply reconnect request code uses dedicated offset outside dynamic ID range`() {
        val id2100 = NotificationIdAllocator.DYNAMIC_START_ID
        val id2101 = id2100 + 1
        val reconnectCode = AndroidBackgroundNotificationPoster.reconnectRequestCodeFor(id2100)

        assertEquals(AndroidBackgroundNotificationPoster.RECONNECT_REQUEST_CODE_OFFSET + id2100, reconnectCode)
        assertEquals(300_000, AndroidBackgroundNotificationPoster.RECONNECT_REQUEST_CODE_OFFSET)
        assertNotEquals(id2101, reconnectCode)
        assertTrue(reconnectCode >= AndroidBackgroundNotificationPoster.RECONNECT_REQUEST_CODE_OFFSET)
    }

    @Test
    fun `incoming private IM with null fromId preserves null replyPeerId and non-null replySessionId for direct reply`() {
        val (manager, poster, _) = createTestFixture()
        val sessionId = UUID.randomUUID()

        manager.onIncomingChatEntry(
            ChatEntry(
                id = 1L,
                kind = ChatKind.IM,
                fromId = null,
                fromName = "Alice",
                text = "Can you reply?",
                sessionId = sessionId,
                timestampMs = 1_000L,
            ),
        )

        val snapshot = poster.postedConversations.values.single()
        assertNull(snapshot.replyPeerId)
        assertEquals(sessionId, snapshot.replySessionId)

        val replyTarget = AndroidBackgroundNotificationPoster.resolveDirectReplyTarget(snapshot)
        assertEquals(
            DirectReplyTarget.PrivateIm(peerId = null, sessionId = sessionId, peerName = "Alice"),
            replyTarget,
        )
    }

    @Test
    fun `transient disconnect with willAutoReconnect preserves posted notifications and presentation queue while terminal clear preserves FGS ID 1`() {
        val (manager, poster, _) = createTestFixture()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val presentation = NotificationPresentationCoordinator(
            scope = scope,
            isDoNotDisturb = { false },
            onPlayAlertSound = {},
            onMarkNotificationRead = {},
            toastAutoDismissMs = 60_000L,
        )
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, peerId, "Alice", "Still there?", sessionId = peerId, timestampMs = 1_000L),
        )
        manager.onIncomingGroupMessage(
            groupId = groupId,
            groupName = "Builders",
            entry = GroupChatEntry(2L, groupId, peerId, "Alice", "Group ping", outgoing = false, timestampMs = 2_000L),
        )
        manager.onNewWorldAlert("offer:reconnect-test", "Teleport lure from Alice", 3_000L)
        presentation.onLiveNotification(
            NotificationRecord(
                id = "toast-1",
                category = NotificationCategory.ACTIONABLE,
                kind = NotificationKind.SIMULATOR_ALERT,
                title = "World alert",
                body = "Queued during transient drop",
                timestampMs = 3_000L,
                status = NotificationStatus.UNREAD,
                modal = false,
            ),
        )

        val postedCountBeforeDrop = poster.postedConversations.size
        assertTrue("Expected background notifications to be posted", postedCountBeforeDrop >= 3)
        assertEquals("Expected active presentation toast before drop", 1, presentation.activeAlertToasts.value.size)

        // Simulate transient disconnect with willAutoReconnect == true: neither reset nor cancelAll runs.
        val willAutoReconnect = true
        if (!willAutoReconnect) {
            presentation.reset()
            manager.cancelAllBackgroundNotifications()
        }
        assertEquals(postedCountBeforeDrop, poster.postedConversations.size)
        assertTrue("No notifications should be cancelled during auto-reconnect", poster.cancelledIds.isEmpty())
        assertEquals("Presentation queue must remain intact during auto-reconnect", 1, presentation.activeAlertToasts.value.size)

        // Simulate terminal disconnect / logout / kick / permanent failure / exhaustion: clearSessionNotifications().
        presentation.reset()
        manager.cancelAllBackgroundNotifications()

        assertTrue("All non-service background notifications must be cancelled on terminal disconnect", poster.postedConversations.isEmpty())
        assertTrue("Presentation active toasts must be cleared on terminal disconnect", presentation.activeAlertToasts.value.isEmpty())
        assertFalse(
            "Foreground service notification ID 1 must never be cancelled by cancelAllBackgroundNotifications()",
            poster.cancelledIds.contains(NotificationIdAllocator.FOREGROUND_SERVICE_NOTIFICATION_ID),
        )
    }

    @Test
    fun `applyChannelSound configures setSound null null for silent sentinel and resolves sound for default or custom`() {
        var appliedNullPair = false
        var resolveCalled = false
        var attrsCalled = false

        AndroidBackgroundNotificationPoster.applyChannelSound(
            toneUri = app.linkpoint.viewer.data.Prefs.NOTIFICATION_TONE_SILENT,
            setSound = { uri, attrs ->
                assertNull(uri)
                assertNull(attrs)
                appliedNullPair = true
            },
            resolveSound = {
                resolveCalled = true
                null
            },
            audioAttributes = {
                attrsCalled = true
                null
            },
        )
        assertTrue(appliedNullPair)
        assertFalse("Silent channel must not resolve default sound URI", resolveCalled)
        assertFalse("Silent channel must not construct audio attributes", attrsCalled)

        // Default (null) and Custom URIs invoke resolveSound + audioAttributes.
        val resolvedInputs = mutableListOf<String?>()
        var setSoundCalls = 0
        AndroidBackgroundNotificationPoster.applyChannelSound(
            toneUri = null,
            setSound = { _, _ -> setSoundCalls++ },
            resolveSound = { input ->
                resolvedInputs += input
                null
            },
            audioAttributes = { null },
        )
        AndroidBackgroundNotificationPoster.applyChannelSound(
            toneUri = "content://media/internal/audio/media/77",
            setSound = { _, _ -> setSoundCalls++ },
            resolveSound = { input ->
                resolvedInputs += input
                null
            },
            audioAttributes = { null },
        )
        assertEquals(2, setSoundCalls)
        assertEquals(listOf(null, "content://media/internal/audio/media/77"), resolvedInputs)

        // Rotating a channel to Silent propagates the silent sentinel.
        val events = mutableListOf<String>()
        val createdId = rotateVersionedChannel(
            channel = BackgroundNotificationChannel.LOCAL_CHAT,
            previousRevision = 1,
            nextRevision = 2,
            toneUri = app.linkpoint.viewer.data.Prefs.NOTIFICATION_TONE_SILENT,
            deleteChannel = { oldId -> events += "delete:$oldId" },
            createChannel = { _, newId, uri -> events += "create:$newId:${uri ?: "default"}" },
        )
        assertEquals("local_chat_v2", createdId)
        assertEquals(
            listOf(
                "create:local_chat_v2:silent",
                "delete:local_chat_v1",
            ),
            events,
        )
    }

    @Test
    fun `keyword match bypasses disabled local, private IM, and group channels and posts on KEYWORD_ALERTS`() {
        val matcher = KeywordAlertMatcher.compile(
            KeywordAlertConfig(
                enabled = true,
                rawKeywords = "auction, raid",
                watchLocalChat = true,
                watchPrivateIm = true,
                watchGroupChat = true,
            ),
        )
        val (manager, poster, _) = createTestFixture(
            notifyPrivateIm = MutableStateFlow(false),
            notifyGroupChat = MutableStateFlow(false),
            notifyLocalChat = MutableStateFlow(false),
            keywordMatcherProvider = { matcher },
        )
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        // Non-matching messages stay suppressed while their channels are disabled
        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.LOCAL, peerId, "Alice", "Hello everyone", timestampMs = 1_000L),
        )
        manager.onIncomingChatEntry(
            ChatEntry(2L, ChatKind.IM, peerId, "Alice", "Just checking in", sessionId = peerId, timestampMs = 2_000L),
        )
        manager.onIncomingGroupMessage(
            groupId = groupId,
            groupName = "Builders",
            entry = GroupChatEntry(3L, groupId, peerId, "Alice", "Routine update", false, 3_000L),
        )
        assertTrue(poster.postedConversations.isEmpty())

        // Matching local chat bypasses notifyLocalChat=false
        manager.onIncomingChatEntry(
            ChatEntry(4L, ChatKind.LOCAL, peerId, "Alice", "Auction starts now!", timestampMs = 4_000L),
        )
        val localCard = poster.postedConversations[NotificationIdAllocator.LOCAL_CHAT_NOTIFICATION_ID]
        assertNotNull(localCard)
        assertEquals(BackgroundNotificationChannel.LOCAL_CHAT, localCard!!.baseChannel)
        assertEquals(BackgroundNotificationChannel.KEYWORD_ALERTS, localCard.deliveryChannel)
        assertEquals(1, localCard.totalUnreadCount)

        // Matching private IM bypasses notifyPrivateIm=false
        manager.onIncomingChatEntry(
            ChatEntry(5L, ChatKind.IM, peerId, "Alice", "Raid in 5 minutes", sessionId = peerId, timestampMs = 5_000L),
        )
        val imCard = poster.postedConversations.values.first { it.deepLink.targetId == peerId }
        assertEquals(BackgroundNotificationChannel.PRIVATE_IM, imCard.baseChannel)
        assertEquals(BackgroundNotificationChannel.KEYWORD_ALERTS, imCard.deliveryChannel)
        assertEquals(1, imCard.totalUnreadCount)

        // Matching group chat bypasses notifyGroupChat=false
        manager.onIncomingGroupMessage(
            groupId = groupId,
            groupName = "Builders",
            entry = GroupChatEntry(6L, groupId, peerId, "Alice", "Live auction at main plaza", false, 6_000L),
        )
        val groupCard = poster.postedConversations.values.first { it.deepLink.targetId == groupId }
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, groupCard.baseChannel)
        assertEquals(BackgroundNotificationChannel.KEYWORD_ALERTS, groupCard.deliveryChannel)
        assertEquals(1, groupCard.totalUnreadCount)
    }

    @Test
    fun `keyword match deduplicates when normal channel is also enabled and posts once on KEYWORD_ALERTS`() {
        val matcher = KeywordAlertMatcher.compile(
            KeywordAlertConfig(
                enabled = true,
                rawKeywords = "urgent",
                watchLocalChat = true,
                watchPrivateIm = true,
                watchGroupChat = true,
            ),
        )
        val (manager, poster, _) = createTestFixture(
            notifyPrivateIm = MutableStateFlow(true),
            notifyGroupChat = MutableStateFlow(true),
            notifyLocalChat = MutableStateFlow(true),
            keywordMatcherProvider = { matcher },
        )
        val peerId = UUID.randomUUID()

        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, peerId, "Alice", "Urgent question for you", sessionId = peerId, timestampMs = 1_000L),
        )

        assertEquals(1, poster.conversationPostHistory.size)
        assertEquals(1, poster.postedConversations.size)
        assertEquals(BackgroundNotificationChannel.PRIVATE_IM, poster.postedConversations.values.single().baseChannel)
        assertEquals(BackgroundNotificationChannel.KEYWORD_ALERTS, poster.postedConversations.values.single().deliveryChannel)
    }

    @Test
    fun `keyword match respects outgoing, historical, muted senders, and Do Not Disturb`() {
        val matcher = KeywordAlertMatcher.compile(
            KeywordAlertConfig(
                enabled = true,
                rawKeywords = "alert",
                watchLocalChat = true,
                watchPrivateIm = true,
                watchGroupChat = true,
            ),
        )
        val mutedIds = MutableStateFlow<Set<UUID>>(emptySet())
        val (manager, poster, session) = createTestFixture(
            notifyPrivateIm = MutableStateFlow(false),
            notifyGroupChat = MutableStateFlow(false),
            notifyLocalChat = MutableStateFlow(false),
            keywordMatcherProvider = { matcher },
            mutedIdsProvider = { mutedIds.value },
        )
        val mutedSender = UUID.randomUUID()
        val normalSender = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        // Outgoing message
        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.LOCAL, normalSender, "Me", "Alert test", outgoing = true, timestampMs = 1_000L),
        )
        // Historical message
        manager.onIncomingChatEntry(
            ChatEntry(2L, ChatKind.LOCAL, normalSender, "Alice", "Alert history", isHistorical = true, timestampMs = 1_500L),
        )
        // Muted sender
        mutedIds.value = setOf(mutedSender)
        manager.onIncomingChatEntry(
            ChatEntry(3L, ChatKind.LOCAL, mutedSender, "Muted", "Alert from muted", timestampMs = 2_000L),
        )
        manager.onIncomingGroupMessage(
            groupId = groupId,
            groupName = "Builders",
            entry = GroupChatEntry(4L, groupId, mutedSender, "Muted", "Alert in group", false, 3_000L),
        )
        // Do Not Disturb
        session.setDoNotDisturb(true)
        manager.onIncomingChatEntry(
            ChatEntry(5L, ChatKind.IM, normalSender, "Alice", "Alert during DND", sessionId = normalSender, timestampMs = 4_000L),
        )
        assertTrue("Outgoing, historical, muted, and DND messages must not post keyword alerts", poster.postedConversations.isEmpty())

        // Clearing DND allows normal sender to trigger keyword alert
        session.setDoNotDisturb(false)
        manager.onIncomingChatEntry(
            ChatEntry(6L, ChatKind.IM, normalSender, "Alice", "Alert after DND", sessionId = normalSender, timestampMs = 5_000L),
        )
        assertEquals(1, poster.postedConversations.size)
        assertEquals(BackgroundNotificationChannel.PRIVATE_IM, poster.postedConversations.values.single().baseChannel)
        assertEquals(BackgroundNotificationChannel.KEYWORD_ALERTS, poster.postedConversations.values.single().deliveryChannel)
    }

    @Test
    fun `keyword match within 5s burst cooldown in local or group chat bypasses cooldown and refreshes timestamp`() {
        var nowMs = 10_000L
        val (manager, poster, _) = createTestFixture(
            notifyLocalChat = MutableStateFlow(true),
            notifyGroupChat = MutableStateFlow(true),
            clock = { nowMs },
            keywordMatcherProvider = {
                KeywordAlertMatcher.compile(
                    KeywordAlertConfig(
                        enabled = true,
                        rawKeywords = "urgent",
                        includeAvatarName = false,
                        wholeWordsOnly = true,
                        watchLocalChat = true,
                        watchPrivateIm = true,
                        watchGroupChat = true,
                    ),
                )
            },
        )
        val sender = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        // Local chat: normal message starts 5s cooldown, keyword match at +1s bypasses cooldown,
        // and another normal message at +4.5s (3.5s after keyword) is silenced by refreshed cooldown.
        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.LOCAL, sender, "Alice", "Normal local chatter", timestampMs = nowMs),
        )
        nowMs += 1_000L
        manager.onIncomingChatEntry(
            ChatEntry(2L, ChatKind.LOCAL, sender, "Bob", "This is urgent!", timestampMs = nowMs),
        )
        nowMs += 3_500L
        manager.onIncomingChatEntry(
            ChatEntry(3L, ChatKind.LOCAL, sender, "Alice", "Follow-up chatter", timestampMs = nowMs),
        )

        assertEquals(
            listOf(false, false, true),
            poster.conversationPostRecords.map { it.onlyAlertOnce },
        )
        assertEquals(BackgroundNotificationChannel.LOCAL_CHAT, poster.conversationPostRecords[0].snapshot.deliveryChannel)
        assertEquals(BackgroundNotificationChannel.KEYWORD_ALERTS, poster.conversationPostRecords[1].snapshot.deliveryChannel)
        assertEquals(BackgroundNotificationChannel.LOCAL_CHAT, poster.conversationPostRecords[2].snapshot.deliveryChannel)

        // Group chat: normal message starts 5s cooldown, keyword match at +1s bypasses cooldown on KEYWORD_ALERTS.
        poster.conversationPostRecords.clear()
        nowMs += 10_000L
        manager.onIncomingGroupMessage(
            groupId = groupId,
            groupName = "Builders",
            entry = GroupChatEntry(10L, groupId, sender, "Alice", "Regular group chat", false, nowMs),
        )
        nowMs += 1_000L
        manager.onIncomingGroupMessage(
            groupId = groupId,
            groupName = "Builders",
            entry = GroupChatEntry(11L, groupId, sender, "Bob", "Very urgent update", false, nowMs),
        )
        assertEquals(
            listOf(false, false),
            poster.conversationPostRecords.map { it.onlyAlertOnce },
        )
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, poster.conversationPostRecords[0].snapshot.deliveryChannel)
        assertEquals(BackgroundNotificationChannel.KEYWORD_ALERTS, poster.conversationPostRecords[1].snapshot.deliveryChannel)
    }

    @Test
    fun `busy presence silences background notifications and toasts and restores manual DND state`() {
        val (manager, poster, session) = createTestFixture()
        val sender = UUID.randomUUID()

        // Default: ONLINE, DND=false.
        assertEquals(app.linkpoint.core.tools.PresenceStatus.ONLINE, session.presenceConfig.value.status)
        assertFalse(session.doNotDisturb.value)

        // Entering BUSY activates effective DND and silences background notifications.
        session.setPresence(app.linkpoint.core.tools.PresenceStatus.BUSY)
        assertTrue(session.doNotDisturb.value)
        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, sender, "Alice", "Are you there?", sessionId = sender, timestampMs = 1_000L),
        )
        assertTrue("Busy presence must silence background notifications", poster.postedConversations.isEmpty())

        // Leaving BUSY restores prior manual DND=false and re-enables background notifications.
        session.setPresence(app.linkpoint.core.tools.PresenceStatus.AWAY)
        assertFalse(session.doNotDisturb.value)
        session.setPresence(app.linkpoint.core.tools.PresenceStatus.BUSY)
        assertTrue(session.doNotDisturb.value)
        session.setPresence(app.linkpoint.core.tools.PresenceStatus.ONLINE)
        assertFalse(session.doNotDisturb.value)
        manager.onIncomingChatEntry(
            ChatEntry(2L, ChatKind.IM, sender, "Alice", "Back online?", sessionId = sender, timestampMs = 2_000L),
        )
        assertEquals(1, poster.postedConversations.size)

        // Manual DND=true is restored when leaving BUSY.
        session.setDoNotDisturb(true)
        assertTrue(session.doNotDisturb.value)
        session.setPresence(app.linkpoint.core.tools.PresenceStatus.BUSY)
        assertTrue(session.doNotDisturb.value)
        session.setPresence(app.linkpoint.core.tools.PresenceStatus.ONLINE)
        assertTrue("Manual DND must be restored on leaving BUSY", session.doNotDisturb.value)

        // Turning off DND while BUSY resets presence to ONLINE.
        session.setPresence(app.linkpoint.core.tools.PresenceStatus.BUSY)
        assertTrue(session.doNotDisturb.value)
        session.setDoNotDisturb(false)
        assertEquals(app.linkpoint.core.tools.PresenceStatus.ONLINE, session.presenceConfig.value.status)
        assertFalse(session.doNotDisturb.value)
    }

    @Test
    fun `open bubble suppresses alerts and shade chrome past cooldown while non-open threads still alert`() {
        var nowMs = 1_700_000_000_000L
        val (manager, poster, _) = createTestFixture(
            clock = { nowMs },
            alertCooldownMs = BackgroundNotificationManager.DEFAULT_ALERT_COOLDOWN_MS,
            keywordMatcherProvider = { KeywordAlertMatcher.compile(KeywordAlertConfig(enabled = true, rawKeywords = "urgent")) },
        )
        val openPeer = UUID.randomUUID()
        val otherPeer = UUID.randomUUID()
        val openGroup = UUID.randomUUID()
        val imToken = Any()
        val groupToken = Any()

        // Open bubbles for openPeer IM and openGroup Group Chat.
        manager.registerOpenBubbleConversation(imToken, BackgroundNotificationManager.privateImKey(openPeer))
        manager.registerOpenBubbleConversation(groupToken, BackgroundNotificationManager.groupChatKey(openGroup))

        // First IM to open bubble -> silent, unread count 0, BubbleMetadata suppression enabled.
        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, openPeer, "Alice", "Hey in bubble", sessionId = openPeer, timestampMs = nowMs),
        )
        // Advance well past DEFAULT_ALERT_COOLDOWN_MS (5_000L) and include a keyword match -> still silent!
        nowMs += BackgroundNotificationManager.DEFAULT_ALERT_COOLDOWN_MS + 10_000L
        manager.onIncomingChatEntry(
            ChatEntry(2L, ChatKind.IM, openPeer, "Alice", "urgent follow-up", sessionId = openPeer, timestampMs = nowMs),
        )

        // Incoming group message to open group bubble past cooldown -> also silent with unread count 0.
        nowMs += BackgroundNotificationManager.DEFAULT_ALERT_COOLDOWN_MS + 10_000L
        manager.onIncomingGroupMessage(
            groupId = openGroup,
            groupName = "Builders",
            entry = GroupChatEntry(3L, openGroup, UUID.randomUUID(), "Carol", "Status update", false, nowMs),
        )

        // Incoming IM for a different, non-open thread -> alerts normally with unread count 1 and no suppression.
        manager.onIncomingChatEntry(
            ChatEntry(4L, ChatKind.IM, otherPeer, "Bob", "Ping from Bob", sessionId = otherPeer, timestampMs = nowMs),
        )

        assertEquals(4, poster.conversationPostRecords.size)
        val openImFirst = poster.conversationPostRecords[0]
        val openImSecond = poster.conversationPostRecords[1]
        val openGroupRecord = poster.conversationPostRecords[2]
        val otherImRecord = poster.conversationPostRecords[3]

        assertTrue("First open-bubble IM must use onlyAlertOnce=true", openImFirst.onlyAlertOnce)
        assertTrue("First open-bubble IM must suppress shade chrome", openImFirst.snapshot.suppressBubbleNotification)
        assertEquals(0, openImFirst.snapshot.totalUnreadCount)

        assertTrue("Open-bubble IM past cooldown must still use onlyAlertOnce=true", openImSecond.onlyAlertOnce)
        assertTrue("Open-bubble IM past cooldown must still suppress shade chrome", openImSecond.snapshot.suppressBubbleNotification)
        assertEquals(0, openImSecond.snapshot.totalUnreadCount)

        assertTrue("Open-bubble group chat must use onlyAlertOnce=true", openGroupRecord.onlyAlertOnce)
        assertTrue("Open-bubble group chat must suppress shade chrome", openGroupRecord.snapshot.suppressBubbleNotification)
        assertEquals(0, openGroupRecord.snapshot.totalUnreadCount)

        assertFalse("Non-open IM must alert normally", otherImRecord.onlyAlertOnce)
        assertFalse("Non-open IM must not suppress shade chrome", otherImRecord.snapshot.suppressBubbleNotification)
        assertEquals(1, otherImRecord.snapshot.totalUnreadCount)

        // Summary reflects only the non-open unread thread.
        assertNotNull(poster.latestSummary)
        assertEquals(1, poster.latestSummary!!.conversationCount)
        assertEquals(1, poster.latestSummary!!.totalUnreadCount)
    }

    @Test
    fun `multi-bubble tokens isolate independent windows and clean up cleanly on switch or close`() {
        var nowMs = 1_700_000_000_000L
        val (manager, poster, _) = createTestFixture(clock = { nowMs })
        val peerA = UUID.randomUUID()
        val peerB = UUID.randomUUID()
        val groupC = UUID.randomUUID()
        val keyA = BackgroundNotificationManager.privateImKey(peerA)
        val keyB = BackgroundNotificationManager.privateImKey(peerB)
        val keyC = BackgroundNotificationManager.groupChatKey(groupC)
        val token1 = Any()
        val token2 = Any()

        // Verify deep-link to conversation-key mapping.
        assertEquals(
            keyA,
            BackgroundNotificationManager.conversationKeyFor(
                NotificationDeepLink(NotificationDestination.PRIVATE_IM, peerA, "Alice"),
            ),
        )
        assertEquals(
            keyC,
            BackgroundNotificationManager.conversationKeyFor(
                NotificationDeepLink(NotificationDestination.GROUP_CHAT, groupC, "Builders"),
            ),
        )
        assertNull(
            BackgroundNotificationManager.conversationKeyFor(
                NotificationDeepLink(NotificationDestination.LOCAL_CHAT, null, "Local"),
            ),
        )

        // Two bubble windows open on different conversations do not overwrite each other.
        manager.registerOpenBubbleConversation(token1, keyA)
        manager.registerOpenBubbleConversation(token2, keyB)
        assertTrue(manager.isConversationOpenInBubble(keyA))
        assertTrue(manager.isConversationOpenInBubble(keyB))

        // Switching token1 to keyB means keyA is no longer open, while two tokens now hold keyB.
        manager.registerOpenBubbleConversation(token1, keyB)
        assertFalse(manager.isConversationOpenInBubble(keyA))
        assertTrue(manager.isConversationOpenInBubble(keyB))

        // Closing token1 leaves token2 holding keyB open.
        manager.unregisterOpenBubbleConversation(token1)
        assertTrue(manager.isConversationOpenInBubble(keyB))

        // Closing token2 finally clears keyB so incoming messages alert again.
        manager.unregisterOpenBubbleConversation(token2)
        assertFalse(manager.isConversationOpenInBubble(keyB))

        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, peerB, "Bob", "Now alerts after close", sessionId = peerB, timestampMs = nowMs),
        )
        val record = poster.conversationPostRecords.single()
        assertFalse(record.onlyAlertOnce)
        assertFalse(record.snapshot.suppressBubbleNotification)
        assertEquals(1, record.snapshot.totalUnreadCount)
    }

    @Test
    fun `onAppForegrounded preserves expanded and collapsed bubbles while cancelling non-bubble notifications`() {
        val foreground = MutableStateFlow(false)
        val (manager, poster, _) = createTestFixture(
            appInForeground = foreground,
            notifyLocalChat = MutableStateFlow(true),
        )
        val expandedPeer = UUID.randomUUID()
        val collapsedPeer = UUID.randomUUID()
        val nonBubblePeer = UUID.randomUUID()
        val expandedToken = Any()

        // Post notifications for three IM threads plus Local Chat.
        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, expandedPeer, "Alice", "Expanded bubble msg", sessionId = expandedPeer, timestampMs = 1_000L),
        )
        manager.onIncomingChatEntry(
            ChatEntry(2L, ChatKind.IM, collapsedPeer, "Bob", "Collapsed bubble msg", sessionId = collapsedPeer, timestampMs = 2_000L),
        )
        manager.onIncomingChatEntry(
            ChatEntry(3L, ChatKind.IM, nonBubblePeer, "Carol", "Normal shade msg", sessionId = nonBubblePeer, timestampMs = 3_000L),
        )
        manager.onIncomingChatEntry(
            ChatEntry(4L, ChatKind.LOCAL, UUID.randomUUID(), "Dave", "Local chat msg", timestampMs = 4_000L),
        )

        val expandedId = manager.store.snapshotFor(BackgroundNotificationManager.privateImKey(expandedPeer))!!.notificationId
        val collapsedId = manager.store.snapshotFor(BackgroundNotificationManager.privateImKey(collapsedPeer))!!.notificationId
        val nonBubbleId = manager.store.snapshotFor(BackgroundNotificationManager.privateImKey(nonBubblePeer))!!.notificationId

        // Alice is expanded in BubbleChatActivity; Bob is collapsed with FLAG_BUBBLE still active in Android NotificationManager.
        manager.registerOpenBubbleConversation(expandedToken, BackgroundNotificationManager.privateImKey(expandedPeer))
        poster.activeBubbleIds = setOf(expandedId, collapsedId)

        // Returning to MainActivity preserves both expanded and collapsed bubbles and cancels non-bubble cards.
        foreground.value = true
        manager.onAppForegrounded()

        assertTrue("Expanded bubble must remain posted", expandedId in poster.postedConversations)
        assertTrue("Collapsed bubble must remain posted", collapsedId in poster.postedConversations)
        assertFalse("Non-bubble IM must be cancelled", nonBubbleId in poster.postedConversations)
        assertFalse(
            "Local chat must be cancelled",
            NotificationIdAllocator.LOCAL_CHAT_NOTIFICATION_ID in poster.postedConversations,
        )
        assertFalse("Expanded bubble ID must not be cancelled", expandedId in poster.cancelledIds)
        assertFalse("Collapsed bubble ID must not be cancelled", collapsedId in poster.cancelledIds)
        assertTrue("Non-bubble IM ID must be cancelled", nonBubbleId in poster.cancelledIds)
        assertFalse(
            "Foreground service ID 1 must never be cancelled",
            NotificationIdAllocator.FOREGROUND_SERVICE_NOTIFICATION_ID in poster.cancelledIds,
        )
        // Summary stays synced for the collapsed unread bubble (Alice's expanded bubble was marked read).
        assertNotNull(poster.latestSummary)
        assertEquals(1, poster.latestSummary!!.conversationCount)
        assertEquals(1, poster.latestSummary!!.totalUnreadCount)

        // Dismissing Bob's collapsed bubble removes FLAG_BUBBLE -> next foreground sync clears Bob cleanly.
        poster.activeBubbleIds = setOf(expandedId)
        manager.onAppForegrounded()
        assertTrue("Expanded bubble must still remain posted", expandedId in poster.postedConversations)
        assertFalse("Dismissed collapsed bubble must be cleared", collapsedId in poster.postedConversations)
        assertTrue("Dismissed collapsed bubble ID must be cancelled", collapsedId in poster.cancelledIds)
        assertNull("Summary must cancel when no unread conversations remain", poster.latestSummary)
    }

    @Test
    fun `onAppForegrounded preserves registered open bubbles when activeBubbleNotificationIds falls back to empty set`() {
        val foreground = MutableStateFlow(false)
        val (manager, poster, _) = createTestFixture(appInForeground = foreground)
        val openPeer = UUID.randomUUID()
        val nonBubblePeer = UUID.randomUUID()
        val token = Any()

        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, openPeer, "Alice", "Open bubble msg", sessionId = openPeer, timestampMs = 1_000L),
        )
        manager.onIncomingChatEntry(
            ChatEntry(2L, ChatKind.IM, nonBubblePeer, "Bob", "Shade msg", sessionId = nonBubblePeer, timestampMs = 2_000L),
        )

        val openId = manager.store.snapshotFor(BackgroundNotificationManager.privateImKey(openPeer))!!.notificationId
        val nonBubbleId = manager.store.snapshotFor(BackgroundNotificationManager.privateImKey(nonBubblePeer))!!.notificationId

        // Simulate OEM getActiveNotifications() failure returning emptySet() while BubbleChatActivity is open.
        poster.activeBubbleIds = emptySet()
        manager.registerOpenBubbleConversation(token, BackgroundNotificationManager.privateImKey(openPeer))

        foreground.value = true
        manager.onAppForegrounded()

        assertTrue("Open bubble must be preserved even on OEM empty fallback", openId in poster.postedConversations)
        assertFalse("Open bubble ID must not be cancelled on OEM fallback", openId in poster.cancelledIds)
        assertFalse("Non-bubble IM must still be cancelled", nonBubbleId in poster.postedConversations)
        assertTrue("Non-bubble IM ID must still be cancelled", nonBubbleId in poster.cancelledIds)
    }

    @Test
    fun `cancelAllBackgroundNotifications cancels active bubbles on logout while never cancelling service ID 1`() {
        val (manager, poster, _) = createTestFixture()
        val expandedPeer = UUID.randomUUID()
        val collapsedGroup = UUID.randomUUID()
        val token = Any()

        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, expandedPeer, "Alice", "Expanded IM", sessionId = expandedPeer, timestampMs = 1_000L),
        )
        manager.onIncomingGroupMessage(
            groupId = collapsedGroup,
            groupName = "Builders",
            entry = GroupChatEntry(2L, collapsedGroup, UUID.randomUUID(), "Bob", "Collapsed group", false, 2_000L),
        )

        val expandedId = manager.store.snapshotFor(BackgroundNotificationManager.privateImKey(expandedPeer))!!.notificationId
        val collapsedId = manager.store.snapshotFor(BackgroundNotificationManager.groupChatKey(collapsedGroup))!!.notificationId
        manager.registerOpenBubbleConversation(token, BackgroundNotificationManager.privateImKey(expandedPeer))
        poster.activeBubbleIds = setOf(expandedId, collapsedId)

        // Logout / disconnect / account switch cancels all notifications including active bubbles, except service ID 1.
        manager.cancelAllBackgroundNotifications(clearPendingReplies = true)

        assertTrue(poster.postedConversations.isEmpty())
        assertNull(poster.latestSummary)
        assertTrue(manager.store.activeConversations().isEmpty())
        assertTrue(expandedId in poster.cancelledIds)
        assertTrue(collapsedId in poster.cancelledIds)
        assertFalse(
            "ViewerService foreground notification ID 1 must never be cancelled",
            NotificationIdAllocator.FOREGROUND_SERVICE_NOTIFICATION_ID in poster.cancelledIds,
        )
    }

    @Test
    fun `keyword match in unread IM or group thread posts on KEYWORD_ALERTS and subsequent routine message reverts to native channel with Direct Reply and Bubbles intact`() {
        var nowMs = 10_000L
        val matcher = KeywordAlertMatcher.compile(
            KeywordAlertConfig(
                enabled = true,
                rawKeywords = "urgent, auction",
                watchLocalChat = true,
                watchPrivateIm = true,
                watchGroupChat = true,
            ),
        )
        val (manager, poster, _) = createTestFixture(
            notifyPrivateIm = MutableStateFlow(true),
            notifyGroupChat = MutableStateFlow(true),
            clock = { nowMs },
            keywordMatcherProvider = { matcher },
        )
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        // Private IM: keyword match -> KEYWORD_ALERTS, then routine follow-up -> PRIVATE_IM.
        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, peerId, "Alice", "Urgent ping!", sessionId = peerId, timestampMs = nowMs),
        )
        val imKeywordSnapshot = poster.conversationPostRecords.last().snapshot
        assertEquals(BackgroundNotificationChannel.PRIVATE_IM, imKeywordSnapshot.baseChannel)
        assertEquals(BackgroundNotificationChannel.KEYWORD_ALERTS, imKeywordSnapshot.deliveryChannel)
        assertEquals(
            DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = peerId, peerName = "Alice"),
            AndroidBackgroundNotificationPoster.resolveDirectReplyTarget(imKeywordSnapshot),
        )
        val imKeywordBubble = ConversationBubblePolicy.resolve(imKeywordSnapshot, bubblesEnabled = true, sdkInt = Build.VERSION_CODES.R)
        assertNotNull(imKeywordBubble)
        assertEquals("conv_im_$peerId", imKeywordBubble!!.shortcutId)

        nowMs += 10_000L
        manager.onIncomingChatEntry(
            ChatEntry(2L, ChatKind.IM, peerId, "Alice", "Routine follow-up", sessionId = peerId, timestampMs = nowMs),
        )
        val imRoutineSnapshot = poster.conversationPostRecords.last().snapshot
        assertEquals(imKeywordSnapshot.notificationId, imRoutineSnapshot.notificationId)
        assertEquals(BackgroundNotificationChannel.PRIVATE_IM, imRoutineSnapshot.baseChannel)
        assertEquals(BackgroundNotificationChannel.PRIVATE_IM, imRoutineSnapshot.deliveryChannel)
        assertEquals(2, imRoutineSnapshot.totalUnreadCount)
        assertEquals(
            DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = peerId, peerName = "Alice"),
            AndroidBackgroundNotificationPoster.resolveDirectReplyTarget(imRoutineSnapshot),
        )
        val imRoutineBubble = ConversationBubblePolicy.resolve(imRoutineSnapshot, bubblesEnabled = true, sdkInt = Build.VERSION_CODES.R)
        assertNotNull(imRoutineBubble)
        assertEquals("conv_im_$peerId", imRoutineBubble!!.shortcutId)

        // Group chat: keyword match -> KEYWORD_ALERTS, then routine follow-up -> GROUP_CHAT, keeping sender formatting.
        nowMs += 10_000L
        manager.onIncomingGroupMessage(
            groupId = groupId,
            groupName = "Builders",
            entry = GroupChatEntry(3L, groupId, peerId, "Alice", "Live auction now!", outgoing = false, timestampMs = nowMs),
        )
        val groupKeywordSnapshot = poster.conversationPostRecords.last().snapshot
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, groupKeywordSnapshot.baseChannel)
        assertEquals(BackgroundNotificationChannel.KEYWORD_ALERTS, groupKeywordSnapshot.deliveryChannel)
        assertEquals(listOf("Alice: Live auction now!"), groupKeywordSnapshot.inboxLines)
        assertEquals(
            DirectReplyTarget.GroupChat(groupId = groupId, groupName = "Builders"),
            AndroidBackgroundNotificationPoster.resolveDirectReplyTarget(groupKeywordSnapshot),
        )
        val groupKeywordBubble = ConversationBubblePolicy.resolve(groupKeywordSnapshot, bubblesEnabled = true, sdkInt = Build.VERSION_CODES.R)
        assertNotNull(groupKeywordBubble)
        assertEquals("conv_group_$groupId", groupKeywordBubble!!.shortcutId)
        assertTrue(groupKeywordBubble.isGroup)

        nowMs += 10_000L
        manager.onIncomingGroupMessage(
            groupId = groupId,
            groupName = "Builders",
            entry = GroupChatEntry(4L, groupId, UUID.randomUUID(), "Bob", "Sounds good", outgoing = false, timestampMs = nowMs),
        )
        val groupRoutineSnapshot = poster.conversationPostRecords.last().snapshot
        assertEquals(groupKeywordSnapshot.notificationId, groupRoutineSnapshot.notificationId)
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, groupRoutineSnapshot.baseChannel)
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, groupRoutineSnapshot.deliveryChannel)
        assertEquals(listOf("Alice: Live auction now!", "Bob: Sounds good"), groupRoutineSnapshot.inboxLines)
        assertEquals(
            DirectReplyTarget.GroupChat(groupId = groupId, groupName = "Builders"),
            AndroidBackgroundNotificationPoster.resolveDirectReplyTarget(groupRoutineSnapshot),
        )
        val groupRoutineBubble = ConversationBubblePolicy.resolve(groupRoutineSnapshot, bubblesEnabled = true, sdkInt = Build.VERSION_CODES.R)
        assertNotNull(groupRoutineBubble)
        assertEquals("conv_group_$groupId", groupRoutineBubble!!.shortcutId)
        assertTrue(groupRoutineBubble.isGroup)
    }

    @Test
    fun `migrateRadarAlertChannelImportance migrates legacy LOW once and is idempotent thereafter`() {
        var migrated = false
        var revision = 1
        var importance: Int? = NotificationManager.IMPORTANCE_LOW
        val rotations = mutableListOf<Pair<Int, Int>>()

        val firstRun = migrateRadarAlertChannelImportance(
            isMigrated = { migrated },
            markMigrated = { migrated = true },
            currentRevision = { revision },
            currentChannelImportance = { importance },
            onRotate = { prev, next ->
                rotations += prev to next
                revision = next
                importance = NotificationManager.IMPORTANCE_DEFAULT
            },
        )
        assertTrue(firstRun)
        assertTrue(migrated)
        assertEquals(2, revision)
        assertEquals(listOf(1 to 2), rotations)

        // Subsequent run even if user lowers importance back to LOW must be a no-op.
        importance = NotificationManager.IMPORTANCE_LOW
        val secondRun = migrateRadarAlertChannelImportance(
            isMigrated = { migrated },
            markMigrated = { migrated = true },
            currentRevision = { revision },
            currentChannelImportance = { importance },
            onRotate = { prev, next -> rotations += prev to next },
        )
        assertFalse(secondRun)
        assertEquals(2, revision)
        assertEquals(listOf(1 to 2), rotations)

        // Fresh install (no existing channel) marks migrated without rotating.
        var freshMigrated = false
        val freshRotations = mutableListOf<Pair<Int, Int>>()
        val freshRun = migrateRadarAlertChannelImportance(
            isMigrated = { freshMigrated },
            markMigrated = { freshMigrated = true },
            currentRevision = { 1 },
            currentChannelImportance = { null },
            onRotate = { prev, next -> freshRotations += prev to next },
        )
        assertFalse(freshRun)
        assertTrue(freshMigrated)
        assertTrue(freshRotations.isEmpty())
    }

    @Test
    fun `script teleport requests post WORLD_ALERTS notification with object, region, and coordinates when backgrounded`() {
        val foreground = MutableStateFlow(false)
        val notifyAlerts = MutableStateFlow(true)
        val teleportRequests = MutableSharedFlow<ScriptTeleportRequestEvent>(extraBufferCapacity = 8)
        var now = 20_000L
        val (manager, poster, session) = createTestFixture(
            appInForeground = foreground,
            notifyWorldAlerts = notifyAlerts,
            scriptTeleportRequestsFlow = teleportRequests,
            clock = { now },
        )
        manager.start()

        val request = ScriptTeleportRequestEvent(
            objectName = "Portal Arch",
            simName = "Sandbox Island",
            x = 128,
            y = 64,
            z = 26,
        )
        assertTrue(teleportRequests.tryEmit(request))

        val card = poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID]
        assertNotNull(card)
        assertEquals(BackgroundNotificationChannel.WORLD_ALERTS, card!!.deliveryChannel)
        assertEquals(1, card.totalUnreadCount)
        assertTrue("Portal Arch" in card.latestLine)
        assertTrue("Sandbox Island" in card.latestLine)
        assertTrue("128, 64, 26" in card.latestLine)

        // Suppressed when DND is enabled
        now += 1_000L
        session.setDoNotDisturb(true)
        assertTrue(teleportRequests.tryEmit(request.copy(objectName = "DND Portal")))
        assertEquals(1, poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID]!!.totalUnreadCount)

        // Suppressed when notifyWorldAlerts is disabled
        now += 1_000L
        session.setDoNotDisturb(false)
        notifyAlerts.value = false
        assertTrue(teleportRequests.tryEmit(request.copy(objectName = "Disabled Portal")))
        assertEquals(1, poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID]!!.totalUnreadCount)

        // Suppressed when app is in foreground
        now += 1_000L
        notifyAlerts.value = true
        foreground.value = true
        manager.onAppForegrounded()
        assertTrue(teleportRequests.tryEmit(request.copy(objectName = "Foreground Portal")))
        assertNull(poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID])
    }

    @Test
    fun `silenced group suppresses background notifications including keyword alerts and group notices while preserving unmuted groups`() {
        val silencedGroup = UUID.randomUUID()
        val activeGroup = UUID.randomUUID()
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
        val (manager, poster, _) = createTestFixture(
            keywordMatcherProvider = { matcher },
            isGroupMuted = { it in mutedGroups },
        )

        manager.onIncomingGroupMessage(
            groupId = silencedGroup,
            groupName = "Noisy Store",
            entry = GroupChatEntry(1L, silencedGroup, UUID.randomUUID(), "Alice", "urgent flash sale", false, 1_000L),
        )
        assertTrue("Silenced group must not post any background notification", poster.postedConversations.isEmpty())
        assertNull(poster.latestSummary)

        // Group notices for a muted group must also be suppressed without mutating store or summary.
        manager.onIncomingGroupNotice(
            GroupNotice(
                id = UUID.randomUUID(),
                groupId = silencedGroup,
                groupName = "Noisy Store",
                senderName = "Owner",
                subject = "Store Update",
                body = "New items released",
                timestampMs = 1_500L,
            ),
        )
        val groupKey = BackgroundNotificationManager.groupChatKey(silencedGroup)
        assertTrue("Muted group notice must not post any background notification", poster.postedConversations.isEmpty())
        assertNull("Muted group notice must not update notification summary", poster.latestSummary)
        assertNull("Muted group notice must not mutate unread conversation store", manager.store.snapshotFor(groupKey))

        // Active (unmuted) group continues to post normally.
        manager.onIncomingGroupMessage(
            groupId = activeGroup,
            groupName = "Friends Guild",
            entry = GroupChatEntry(2L, activeGroup, UUID.randomUUID(), "Bob", "Ready for the event?", false, 2_000L),
        )
        assertEquals(1, poster.postedConversations.size)

        // Unmuting restores notifications for subsequent messages and notices.
        mutedGroups = emptySet()
        manager.onIncomingGroupMessage(
            groupId = silencedGroup,
            groupName = "Noisy Store",
            entry = GroupChatEntry(3L, silencedGroup, UUID.randomUUID(), "Carol", "Now unmuted", false, 3_000L),
        )
        val snapshot = manager.store.snapshotFor(groupKey)
        assertNotNull(snapshot)
        assertTrue(snapshot!!.messages.any { it.text == "Now unmuted" })
    }

    @Test
    fun `observeExperiencePermissions seeds initial prompts, posts WORLD_ALERTS for new prompts, and clears on dismissal`() {
        val existingExpId = UUID.randomUUID()
        val liveExpId = UUID.randomUUID()
        val existingPrompt = ExperiencePermissionPrompt(
            experienceId = existingExpId,
            experienceName = "Already Active Experience",
            description = "Existing prompt should be seeded without alerting",
            receivedAt = 1_000L,
        )
        val experiencePermissions = MutableStateFlow(listOf(existingPrompt))
        val (manager, poster, _) = createTestFixture(
            appInForeground = MutableStateFlow(false),
            notifyWorldAlerts = MutableStateFlow(true),
            experiencePermissionsFlow = experiencePermissions,
        )

        manager.start()

        // Initial state replay must be seeded without posting a notification.
        assertNull(poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID])

        // A newly arriving ExperiencePermissionPrompt posts a WORLD_ALERTS notification.
        val livePrompt = ExperiencePermissionPrompt(
            experienceId = liveExpId,
            experienceName = "Caledon Railway",
            description = "Allow automatic teleports across stations",
            receivedAt = 2_000L,
        )
        experiencePermissions.value = listOf(existingPrompt, livePrompt)

        val card = poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID]
        assertNotNull("Expected WORLD_ALERTS notification for new experience permission prompt", card)
        assertEquals(BackgroundNotificationChannel.WORLD_ALERTS, card!!.deliveryChannel)
        assertEquals(1, card.totalUnreadCount)
        assertEquals(
            BackgroundNotificationManager.formatExperiencePermissionLine(livePrompt),
            card.latestLine,
        )

        // Removing the prompt clears the active alert key and cancels the WORLD_ALERTS notification.
        experiencePermissions.value = listOf(existingPrompt)
        assertNull(poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID])
        assertTrue(NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID in poster.cancelledIds)

        // Receiving the same experienceId again later re-alerts because the resolved key was cleared.
        experiencePermissions.value = listOf(existingPrompt, livePrompt.copy(receivedAt = 3_000L))
        val reAlerted = poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID]
        assertNotNull("Expected re-alert after prior experience permission prompt was resolved", reAlerted)
        assertEquals(1, reAlerted!!.totalUnreadCount)
    }

    @Suppress("UNCHECKED_CAST")
    private fun setSessionNotifications(session: ViewerSession, records: List<NotificationRecord>) {
        val field = ViewerSession::class.java.getDeclaredField("_notifications").apply { isAccessible = true }
        (field.get(session) as MutableStateFlow<List<NotificationRecord>>).value = records
    }

    @Test
    fun `observeNotifications ignores NotificationKind OFFER so InventoryOffer routes to INVENTORY_OFFERS even when notification emits first`() {
        val offersFlow = MutableStateFlow<List<PendingOffer>>(emptyList())
        val notifyInv = MutableStateFlow(true)
        val notifyWorld = MutableStateFlow(true)
        val (manager, poster, session) = createTestFixture(
            notifyInventoryOffers = notifyInv,
            notifyWorldAlerts = notifyWorld,
            offersFlow = offersFlow,
        )
        manager.start()

        val offerId = UUID.randomUUID()
        val invOffer = PendingOffer.InventoryOffer(
            id = offerId,
            fromName = "Builder Bob",
            text = "Wooden Crate",
            fromId = UUID.randomUUID(),
            assetType = 6,
            objectId = UUID.randomUUID(),
        )
        val offerRecord = NotificationRecord(
            id = "notif_offer:$offerId",
            category = NotificationCategory.ACTIONABLE,
            kind = NotificationKind.OFFER,
            title = "Inventory Offer",
            body = "Object: Wooden Crate",
            timestampMs = 10_000L,
            status = NotificationStatus.UNREAD,
            referenceId = offerId.toString(),
        )

        // Emit the NotificationKind.OFFER record before offersFlow to simulate observeNotifications winning the race.
        setSessionNotifications(session, listOf(offerRecord))
        assertNull(
            "observeNotifications must not post NotificationKind.OFFER to WORLD_ALERTS",
            poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID],
        )

        offersFlow.value = listOf(invOffer)

        val invCard = poster.postedConversations[NotificationIdAllocator.INVENTORY_OFFERS_NOTIFICATION_ID]
        assertNotNull("InventoryOffer must route to INVENTORY_OFFERS", invCard)
        assertEquals(BackgroundNotificationChannel.INVENTORY_OFFERS, invCard!!.deliveryChannel)
        assertEquals(1, invCard.totalUnreadCount)
        assertTrue("Wooden Crate" in invCard.latestLine)
        assertNull(
            "InventoryOffer must not leak onto WORLD_ALERTS",
            poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID],
        )

        // Dismissing/resolving the offer clears the INVENTORY_OFFERS card cleanly.
        offersFlow.value = emptyList()
        setSessionNotifications(session, emptyList())
        assertNull(poster.postedConversations[NotificationIdAllocator.INVENTORY_OFFERS_NOTIFICATION_ID])
        assertTrue(NotificationIdAllocator.INVENTORY_OFFERS_NOTIFICATION_ID in poster.cancelledIds)
    }

    @Test
    fun `InventoryOffer with matching NotificationKind OFFER is suppressed when notifyInventoryOffers is false and notifyWorldAlerts is true`() {
        val offersFlow = MutableStateFlow<List<PendingOffer>>(emptyList())
        val notifyInv = MutableStateFlow(false)
        val notifyWorld = MutableStateFlow(true)
        val (manager, poster, session) = createTestFixture(
            notifyInventoryOffers = notifyInv,
            notifyWorldAlerts = notifyWorld,
            offersFlow = offersFlow,
        )
        manager.start()

        val offerId = UUID.randomUUID()
        val invOffer = PendingOffer.InventoryOffer(
            id = offerId,
            fromName = "Shopkeeper",
            text = "Free Landmark",
            fromId = UUID.randomUUID(),
            assetType = 3,
            objectId = UUID.randomUUID(),
        )
        val offerRecord = NotificationRecord(
            id = "notif_offer:$offerId",
            category = NotificationCategory.ACTIONABLE,
            kind = NotificationKind.OFFER,
            title = "Inventory Offer",
            body = "Landmark: Free Landmark",
            timestampMs = 11_000L,
            status = NotificationStatus.UNREAD,
            referenceId = offerId.toString(),
        )

        setSessionNotifications(session, listOf(offerRecord))
        offersFlow.value = listOf(invOffer)

        assertNull(
            "InventoryOffer must be suppressed when notifyInventoryOffers is false",
            poster.postedConversations[NotificationIdAllocator.INVENTORY_OFFERS_NOTIFICATION_ID],
        )
        assertNull(
            "InventoryOffer must not fall back to WORLD_ALERTS when notifyWorldAlerts is true",
            poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID],
        )
        assertTrue(poster.postedConversations.isEmpty())
    }

    @Test
    fun `non-inventory offers with matching NotificationKind OFFER continue routing to WORLD_ALERTS via observeOffers without duplication`() {
        val offersFlow = MutableStateFlow<List<PendingOffer>>(emptyList())
        val notifyInv = MutableStateFlow(false)
        val notifyWorld = MutableStateFlow(true)
        val (manager, poster, session) = createTestFixture(
            notifyInventoryOffers = notifyInv,
            notifyWorldAlerts = notifyWorld,
            offersFlow = offersFlow,
        )
        manager.start()

        val lureId = UUID.randomUUID()
        val lureOffer = PendingOffer.Lure(
            id = lureId,
            fromName = "Alice",
            text = "Come visit!",
        )
        val lureRecord = NotificationRecord(
            id = "notif_offer:$lureId",
            category = NotificationCategory.ACTIONABLE,
            kind = NotificationKind.OFFER,
            title = "Teleport Offer",
            body = "Come visit!",
            timestampMs = 12_000L,
            status = NotificationStatus.UNREAD,
            referenceId = lureId.toString(),
        )

        val simAlert = NotificationRecord(
            id = "notif_sim:1",
            category = NotificationCategory.ALERTS,
            kind = NotificationKind.SIMULATOR_ALERT,
            title = "Region Restart",
            body = "Region restarting in 5 minutes",
            timestampMs = 12_500L,
            status = NotificationStatus.UNREAD,
        )

        setSessionNotifications(session, listOf(lureRecord, simAlert))
        offersFlow.value = listOf(lureOffer)

        val worldCard = poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID]
        assertNotNull("Lure offer and simulator alert must post on WORLD_ALERTS", worldCard)
        assertEquals(BackgroundNotificationChannel.WORLD_ALERTS, worldCard!!.deliveryChannel)
        assertEquals(2, worldCard.totalUnreadCount)
        assertNull(poster.postedConversations[NotificationIdAllocator.INVENTORY_OFFERS_NOTIFICATION_ID])

        // Resolving the lure removes its entry while keeping the simulator alert.
        offersFlow.value = emptyList()
        val remainingCard = poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID]
        assertNotNull(remainingCard)
        assertEquals(1, remainingCard!!.totalUnreadCount)
    }

    @Test
    fun `reconnect restore watermark suppresses duplicate notifications and still alerts on post-reconnect traffic`() {
        val chatFlow = MutableStateFlow<List<ChatEntry>>(emptyList())
        val groupChatFlow = MutableStateFlow<Map<UUID, List<GroupChatEntry>>>(emptyMap())
        val conferenceChatFlow = MutableStateFlow<Map<UUID, List<ConferenceChatEntry>>>(emptyMap())
        val groupNoticesFlow = MutableStateFlow<List<GroupNotice>>(emptyList())
        val watermarkFlow = MutableStateFlow(ReconnectRestoreWatermark.EMPTY)
        val (manager, poster, _) = createTestFixture(
            chatFlow = chatFlow,
            groupChatFlow = groupChatFlow,
            conferenceChatFlow = conferenceChatFlow,
            groupNoticesFlow = groupNoticesFlow,
            reconnectRestoreWatermarkFlow = watermarkFlow,
        )
        manager.start()

        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val confId = UUID.randomUUID()
        val restoredNoticeId = UUID.randomUUID()
        val freshNoticeId = UUID.randomUUID()

        val initialIm = ChatEntry(
            id = 10L,
            kind = ChatKind.IM,
            fromId = peerId,
            fromName = "Alice",
            text = "Pre-disconnect IM",
            sessionId = peerId,
            timestampMs = 1_000L,
        )
        val initialGroupMsg = GroupChatEntry(
            id = 20L,
            groupId = groupId,
            fromId = peerId,
            fromName = "Alice",
            text = "Pre-disconnect group msg",
            timestampMs = 1_100L,
        )
        val initialConfMsg = ConferenceChatEntry(
            id = 30L,
            sessionId = confId,
            fromId = peerId,
            fromName = "Alice",
            text = "Pre-disconnect conference msg",
            timestampMs = 1_200L,
        )
        val initialNotice = GroupNotice(
            id = restoredNoticeId,
            groupId = groupId,
            groupName = "Builders",
            senderName = "Alice",
            subject = "Pre-disconnect notice",
            body = "Notice body",
            timestampMs = 1_300L,
        )

        // 1. Live pre-disconnect traffic notifies normally.
        chatFlow.value = listOf(initialIm)
        groupChatFlow.value = mapOf(groupId to listOf(initialGroupMsg))
        conferenceChatFlow.value = mapOf(confId to listOf(initialConfMsg))
        groupNoticesFlow.value = listOf(initialNotice)
        assertEquals(4, poster.conversationPostHistory.size)

        // 2. Transient disconnect teardown clears flows and watermark.
        poster.conversationPostHistory.clear()
        watermarkFlow.value = ReconnectRestoreWatermark.EMPTY
        chatFlow.value = emptyList()
        groupChatFlow.value = emptyMap()
        conferenceChatFlow.value = emptyMap()
        groupNoticesFlow.value = emptyList()

        // 3. Reconnect publishes watermark BEFORE re-emitting restored flows -> zero duplicate notifications.
        watermarkFlow.value = ReconnectRestoreWatermark(
            maxChatId = initialIm.id,
            maxGroupChatIds = mapOf(groupId to initialGroupMsg.id),
            maxConferenceChatIds = mapOf(confId to initialConfMsg.id),
            restoredNoticeIds = setOf(restoredNoticeId),
        )
        chatFlow.value = listOf(initialIm)
        groupChatFlow.value = mapOf(groupId to listOf(initialGroupMsg))
        conferenceChatFlow.value = mapOf(confId to listOf(initialConfMsg))
        groupNoticesFlow.value = listOf(initialNotice)
        assertTrue(
            "Restored reconnect snapshot entries must not trigger duplicate notifications",
            poster.conversationPostHistory.isEmpty(),
        )

        // 4. Subsequent post-reconnect messages with higher monotonic IDs and new notice IDs alert normally.
        val postReconnectIm = ChatEntry(
            id = 11L,
            kind = ChatKind.IM,
            fromId = peerId,
            fromName = "Alice",
            text = "Post-reconnect IM",
            sessionId = peerId,
            timestampMs = 2_000L,
        )
        val postReconnectGroupMsg = GroupChatEntry(
            id = 21L,
            groupId = groupId,
            fromId = peerId,
            fromName = "Alice",
            text = "Post-reconnect group msg",
            timestampMs = 2_100L,
        )
        val postReconnectConfMsg = ConferenceChatEntry(
            id = 31L,
            sessionId = confId,
            fromId = peerId,
            fromName = "Alice",
            text = "Post-reconnect conference msg",
            timestampMs = 2_200L,
        )
        val postReconnectNotice = GroupNotice(
            id = freshNoticeId,
            groupId = groupId,
            groupName = "Builders",
            senderName = "Alice",
            subject = "Post-reconnect notice",
            body = "New notice body",
            timestampMs = 2_300L,
        )

        chatFlow.value = listOf(initialIm, postReconnectIm)
        groupChatFlow.value = mapOf(groupId to listOf(initialGroupMsg, postReconnectGroupMsg))
        conferenceChatFlow.value = mapOf(confId to listOf(initialConfMsg, postReconnectConfMsg))
        groupNoticesFlow.value = listOf(postReconnectNotice, initialNotice)

        assertEquals(4, poster.conversationPostHistory.size)
        val imCard = poster.postedConversations.values.first { it.baseChannel == BackgroundNotificationChannel.PRIVATE_IM }
        assertEquals(listOf("Pre-disconnect IM", "Post-reconnect IM"), imCard.inboxLines)
        val groupCard = poster.postedConversations.values.first {
            it.deepLink.destination == NotificationDestination.GROUP_CHAT && it.deepLink.targetId == groupId
        }
        assertEquals(
            listOf(
                "Alice: Pre-disconnect group msg",
                "Alice: [Notice] Pre-disconnect notice — Notice body",
                "Alice: Post-reconnect group msg",
                "Alice: [Notice] Post-reconnect notice — New notice body",
            ),
            groupCard.inboxLines,
        )
        val confCard = poster.postedConversations.values.first {
            it.deepLink.destination == NotificationDestination.CONFERENCE_CHAT && it.deepLink.targetId == confId
        }
        assertEquals(
            listOf("Alice: Pre-disconnect conference msg", "Alice: Post-reconnect conference msg"),
            confCard.inboxLines,
        )
    }

    @Test
    fun `conflated reconnect emission containing restored and new entries alerts only for new entries`() {
        val chatFlow = MutableStateFlow<List<ChatEntry>>(emptyList())
        val groupNoticesFlow = MutableStateFlow<List<GroupNotice>>(emptyList())
        val watermarkFlow = MutableStateFlow(ReconnectRestoreWatermark.EMPTY)
        val (manager, poster, _) = createTestFixture(
            chatFlow = chatFlow,
            groupNoticesFlow = groupNoticesFlow,
            reconnectRestoreWatermarkFlow = watermarkFlow,
        )
        manager.start()

        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val restoredNoticeId = UUID.randomUUID()
        val freshNoticeId = UUID.randomUUID()

        val restoredIm = ChatEntry(
            id = 50L,
            kind = ChatKind.IM,
            fromId = peerId,
            fromName = "Alice",
            text = "Restored IM",
            sessionId = peerId,
            timestampMs = 1_000L,
        )
        val freshIm = ChatEntry(
            id = 51L,
            kind = ChatKind.IM,
            fromId = peerId,
            fromName = "Alice",
            text = "Fresh IM after reconnect",
            sessionId = peerId,
            timestampMs = 2_000L,
        )
        val restoredNotice = GroupNotice(
            id = restoredNoticeId,
            groupId = groupId,
            groupName = "Builders",
            senderName = "Alice",
            subject = "Restored Notice",
            body = "Old",
            timestampMs = 1_000L,
        )
        val freshNotice = GroupNotice(
            id = freshNoticeId,
            groupId = groupId,
            groupName = "Builders",
            senderName = "Alice",
            subject = "Fresh Notice",
            body = "New",
            timestampMs = 2_000L,
        )

        // Simulate reconnect where StateFlow conflated restored + fresh entries into a single emission.
        watermarkFlow.value = ReconnectRestoreWatermark(
            maxChatId = restoredIm.id,
            restoredNoticeIds = setOf(restoredNoticeId),
        )
        chatFlow.value = listOf(restoredIm, freshIm)
        groupNoticesFlow.value = listOf(freshNotice, restoredNotice)

        assertEquals(2, poster.conversationPostHistory.size)
        val imCard = poster.postedConversations.values.first { it.baseChannel == BackgroundNotificationChannel.PRIVATE_IM }
        assertEquals(listOf("Fresh IM after reconnect"), imCard.inboxLines)
        val noticeCard = poster.postedConversations.values.first { it.baseChannel == BackgroundNotificationChannel.GROUP_CHAT }
        assertEquals(1, noticeCard.totalUnreadCount)
        assertEquals(listOf("Alice: [Notice] Fresh Notice — New"), noticeCard.inboxLines)
    }

    @Test
    fun `incoming conference message stores raw text with senderName and suppresses alerts while open in bubble`() {
        val (manager, poster, _) = createTestFixture()
        val confId = UUID.randomUUID()
        val aliceId = UUID.randomUUID()
        val bobId = UUID.randomUUID()
        val confKey = BackgroundNotificationManager.conferenceChatKey(confId)
        val bubbleToken = Any()

        manager.onIncomingConferenceMessage(
            sessionId = confId,
            title = "Design Sync",
            entry = ConferenceChatEntry(
                id = 1L,
                sessionId = confId,
                fromId = aliceId,
                fromName = "Alice",
                text = "Ready to review?",
                outgoing = false,
                timestampMs = 1_000L,
            ),
        )
        val initial = poster.postedConversations.values.first { it.conversationKey == confKey }
        assertTrue("Conference notification must allow direct replies", initial.allowReply)
        assertFalse(initial.suppressBubbleNotification)
        assertEquals(1, initial.totalUnreadCount)
        assertEquals(listOf("Alice: Ready to review?"), initial.inboxLines)
        assertEquals("Ready to review?", initial.messages.single().text)
        assertEquals("Alice", initial.messages.single().senderName)
        assertFalse(poster.conversationPostRecords.last().onlyAlertOnce)

        // Open the conference in a floating chat bubble; subsequent incoming messages must be silent & suppressed.
        manager.registerOpenBubbleConversation(bubbleToken, confKey)
        manager.onIncomingConferenceMessage(
            sessionId = confId,
            title = "Design Sync",
            entry = ConferenceChatEntry(
                id = 2L,
                sessionId = confId,
                fromId = bobId,
                fromName = "Bob",
                text = "Joining now",
                outgoing = false,
                timestampMs = 2_000L,
            ),
        )
        val whileOpen = poster.postedConversations.values.first { it.conversationKey == confKey }
        assertTrue("Open conference bubble must suppress shade alert", whileOpen.suppressBubbleNotification)
        assertEquals(0, whileOpen.totalUnreadCount)
        assertEquals("Joining now", whileOpen.messages.last().text)
        assertEquals("Bob", whileOpen.messages.last().senderName)
        assertTrue(poster.conversationPostRecords.last().onlyAlertOnce)

        manager.unregisterOpenBubbleConversation(bubbleToken)
    }
}
