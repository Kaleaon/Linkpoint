package app.linkpoint.viewer

import android.app.NotificationManager
import android.app.PendingIntent
import android.os.Build
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.migrateLegacyNotificationPrefs
import app.linkpoint.viewer.notifications.DirectReplyTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

        override fun ensureChannelsRegistered() {
            channelsRegisteredCount++
        }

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
        groupChatFlow: MutableStateFlow<Map<UUID, List<GroupChatEntry>>>? = null,
        groupNoticesFlow: MutableStateFlow<List<GroupNotice>>? = null,
        offersFlow: MutableStateFlow<List<PendingOffer>>? = null,
        clock: () -> Long = { 1_700_000_000_000L },
        alertCooldownMs: Long = BackgroundNotificationManager.DEFAULT_ALERT_COOLDOWN_MS,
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
            notifyInventoryOffers = notifyInventoryOffers,
            offersFlow = offersFlow ?: session.offers,
            alertCooldownMs = alertCooldownMs,
        )
        return Triple(manager, poster, session)
    }

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun `channel definitions expose five distinct channels separate from connection`() {
        val channels = BackgroundNotificationChannel.entries
        assertEquals(5, channels.size)
        assertEquals(
            setOf("private_im", "group_chat", "local_chat", "inventory_offers", "world_alerts"),
            channels.map { it.channelId }.toSet(),
        )
        assertFalse(channels.any { it.channelId == "connection" || it.channelId == "messages" })
        assertEquals(5, channels.map { it.displayName }.toSet().size)
        assertEquals(5, channels.map { it.description }.toSet().size)
        assertTrue(channels.all { it.showBadge })

        assertEquals(NotificationManager.IMPORTANCE_HIGH, BackgroundNotificationChannel.PRIVATE_IM.importance)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, BackgroundNotificationChannel.GROUP_CHAT.importance)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, BackgroundNotificationChannel.LOCAL_CHAT.importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, BackgroundNotificationChannel.INVENTORY_OFFERS.importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, BackgroundNotificationChannel.WORLD_ALERTS.importance)

        assertEquals("private_im_v1", BackgroundNotificationChannel.PRIVATE_IM.versionedChannelId(0))
        assertEquals("private_im_v1", BackgroundNotificationChannel.PRIVATE_IM.versionedChannelId(1))
        assertEquals("inventory_offers_v3", BackgroundNotificationChannel.INVENTORY_OFFERS.versionedChannelId(3))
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
        assertEquals(BackgroundNotificationChannel.PRIVATE_IM, aliceCard.channel)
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
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, card.channel)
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
        assertEquals(BackgroundNotificationChannel.WORLD_ALERTS, card1!!.channel)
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
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, firstCard.channel)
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
    fun `registerBackgroundChannels creates only the five canonical channels and deletes retired legacy channels`() {
        val createdIds = mutableListOf<String>()
        val deletedIds = mutableListOf<String>()

        registerBackgroundChannels(
            createChannel = { createdIds += it.channelId },
            deleteLegacyChannel = { deletedIds += it },
        )

        assertEquals(
            listOf("private_im", "group_chat", "local_chat", "inventory_offers", "world_alerts"),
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
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, card.channel)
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
        assertTrue(chatScreen.contains("host.backgroundNotifications.clearPrivateIm(it)"))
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
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, card.channel)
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
    fun `channel registration deletes legacy duplicate channels before creating the five versioned channels`() {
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
        assertEquals(BackgroundNotificationChannel.INVENTORY_OFFERS, invCard!!.channel)
        assertEquals(1, invCard.totalUnreadCount)
        assertTrue(invCard.latestLine.contains("Wooden Crate"))

        val worldCard = poster.postedConversations[NotificationIdAllocator.WORLD_ALERTS_NOTIFICATION_ID]
        assertNotNull("Lure and Friend offers must remain on WORLD_ALERTS card", worldCard)
        assertEquals(BackgroundNotificationChannel.WORLD_ALERTS, worldCard!!.channel)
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
            channel = BackgroundNotificationChannel.PRIVATE_IM,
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
            channel = BackgroundNotificationChannel.GROUP_CHAT,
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
}
