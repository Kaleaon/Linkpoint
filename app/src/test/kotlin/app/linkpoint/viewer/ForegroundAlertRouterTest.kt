package app.linkpoint.viewer

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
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
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.viewer.audio.AudioSettings
import app.linkpoint.viewer.audio.UiSoundEffect
import app.linkpoint.viewer.audio.UiSoundPolicy
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
        val policy: UiSoundPolicy? = null,
        val settings: MutableStateFlow<AudioSettings> = MutableStateFlow(AudioSettings(uiSoundsOn = true)),
        val doNotDisturb: MutableStateFlow<Boolean> = MutableStateFlow(false),
        val mutedIds: MutableStateFlow<Set<UUID>> = MutableStateFlow(emptySet()),
    ) {
        val chat = MutableStateFlow(initialChat)
        val groupChat = MutableStateFlow(initialGroupChat)
        val conferenceChat = MutableStateFlow(initialConferenceChat)
        val offers = MutableStateFlow(initialOffers)
        val dialogs = MutableStateFlow(initialDialogs)
        val scriptPermissions = MutableStateFlow(initialScriptPermissions)
        val paymentNotices = MutableStateFlow(initialPaymentNotices)
        val groupNotices = MutableStateFlow(initialGroupNotices)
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
            playSound = { effect, senderId, respectDnd, channel ->
                val allowed = policy?.shouldPlay(
                    effect = effect,
                    settings = settings.value,
                    doNotDisturb = doNotDisturb.value,
                    respectDoNotDisturb = respectDnd,
                    senderId = senderId,
                    mutedIds = mutedIds.value,
                ) ?: true
                if (allowed) {
                    played += SoundCall(effect, senderId, respectDnd)
                    playedChannels += channel
                }
            },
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
}
