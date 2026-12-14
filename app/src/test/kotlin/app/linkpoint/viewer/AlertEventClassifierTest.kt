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
import app.linkpoint.viewer.audio.UiSoundCategory
import app.linkpoint.viewer.audio.UiSoundEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class AlertEventClassifierTest {

    @Test
    fun `chat classification maps IM and OBJECT_IM to IM_RECEIVED and LOCAL to CHAT_MESSAGE`() {
        val senderId = UUID.randomUUID()

        val im = AlertEventClassifier.classifyChat(
            ChatEntry(1L, ChatKind.IM, senderId, "Alice", "Hi", timestampMs = 1_000L),
        )
        assertEquals(UiSoundEffect.IM_RECEIVED, im?.soundEffect)
        assertEquals(UiSoundCategory.IM_AND_GROUPS, im?.soundCategory)
        assertEquals(AlertBackgroundChannel.PRIVATE_IM, im?.backgroundChannel)
        assertEquals(senderId, im?.senderId)

        val objectIm = AlertEventClassifier.classifyChat(
            ChatEntry(2L, ChatKind.OBJECT_IM, senderId, "Vendor Box", "Thank you", timestampMs = 2_000L),
        )
        assertEquals(UiSoundEffect.IM_RECEIVED, objectIm?.soundEffect)
        assertEquals(UiSoundCategory.IM_AND_GROUPS, objectIm?.soundCategory)
        assertEquals(AlertBackgroundChannel.PRIVATE_IM, objectIm?.backgroundChannel)
        assertEquals(senderId, objectIm?.senderId)

        val local = AlertEventClassifier.classifyChat(
            ChatEntry(3L, ChatKind.LOCAL, senderId, "Bob", "Hello nearby", timestampMs = 3_000L),
        )
        assertEquals(UiSoundEffect.CHAT_MESSAGE, local?.soundEffect)
        assertEquals(UiSoundCategory.CHAT, local?.soundCategory)
        assertEquals(AlertBackgroundChannel.LOCAL_CHAT, local?.backgroundChannel)
        assertEquals(senderId, local?.senderId)

        assertNull(
            AlertEventClassifier.classifyChat(
                ChatEntry(4L, ChatKind.SYSTEM, null, "System", "Connected", timestampMs = 4_000L),
            ),
        )
        assertNull(
            AlertEventClassifier.classifyChat(
                ChatEntry(5L, ChatKind.IM, senderId, "Me", "Outgoing", outgoing = true, timestampMs = 5_000L),
            ),
        )
        assertNull(
            AlertEventClassifier.classifyChat(
                ChatEntry(6L, ChatKind.IM, senderId, "Alice", "Old", isHistorical = true, timestampMs = 6_000L),
            ),
        )
    }

    @Test
    fun `group chat, conference chat, and group notices map to IM_AND_GROUPS`() {
        val senderId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()

        val groupChat = AlertEventClassifier.classifyGroupChat(
            GroupChatEntry(1L, groupId, senderId, "Carol", "Group hi", timestampMs = 1_000L),
        )
        assertEquals(UiSoundEffect.IM_RECEIVED, groupChat?.soundEffect)
        assertEquals(UiSoundCategory.IM_AND_GROUPS, groupChat?.soundCategory)
        assertEquals(AlertBackgroundChannel.GROUP_CHAT, groupChat?.backgroundChannel)
        assertEquals(senderId, groupChat?.senderId)
        assertNull(
            AlertEventClassifier.classifyGroupChat(
                GroupChatEntry(2L, groupId, senderId, "Me", "Out", outgoing = true, timestampMs = 1_000L),
            ),
        )

        val conf = AlertEventClassifier.classifyConferenceChat(
            ConferenceChatEntry(1L, sessionId, senderId, "Dave", "Conf hi", timestampMs = 1_000L),
        )
        assertEquals(UiSoundEffect.IM_RECEIVED, conf?.soundEffect)
        assertEquals(UiSoundCategory.IM_AND_GROUPS, conf?.soundCategory)
        assertEquals(AlertBackgroundChannel.PRIVATE_IM, conf?.backgroundChannel)
        assertEquals(senderId, conf?.senderId)
        assertNull(
            AlertEventClassifier.classifyConferenceChat(
                ConferenceChatEntry(2L, sessionId, senderId, "Me", "Out", outgoing = true, timestampMs = 1_000L),
            ),
        )

        val notice = AlertEventClassifier.classifyGroupNotice(
            GroupNotice(
                id = UUID.randomUUID(),
                groupId = groupId,
                groupName = "Builders",
                senderName = "Eve",
                subject = "Meeting",
                body = "Starts at 5pm",
                timestampMs = 2_000L,
            ),
        )
        assertEquals(UiSoundEffect.GROUP_NOTICE, notice.soundEffect)
        assertEquals(UiSoundCategory.IM_AND_GROUPS, notice.soundCategory)
        assertEquals(AlertBackgroundChannel.GROUP_CHAT, notice.backgroundChannel)
        assertEquals(groupId, notice.senderId)
    }

    @Test
    fun `only InventoryOffer maps to OFFER_RECEIVED while other five PendingOffer subtypes map to ALERT`() {
        val senderId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()

        val inv = AlertEventClassifier.classifyOffer(
            PendingOffer.InventoryOffer(
                id = UUID.randomUUID(),
                fromName = "Shop",
                text = "Gift Box",
                fromId = senderId,
            ),
        )
        assertEquals(UiSoundEffect.OFFER_RECEIVED, inv.soundEffect)
        assertEquals(UiSoundCategory.INVENTORY_AND_COMMERCE, inv.soundCategory)
        assertEquals(AlertBackgroundChannel.INVENTORY_OFFERS, inv.backgroundChannel)
        assertEquals(senderId, inv.senderId)

        val worldOffers = listOf(
            PendingOffer.Lure(UUID.randomUUID(), "Alice", "Come here", senderId),
            PendingOffer.TeleportRequest(UUID.randomUUID(), "Bob", "TP me", senderId),
            PendingOffer.Friend(UUID.randomUUID(), "Carol", "Be friends?", senderId),
            PendingOffer.GroupInvitation(UUID.randomUUID(), "Dave", "Join us", groupId, "Builders"),
            PendingOffer.ConferenceInvitation(UUID.randomUUID(), "Eve", "Chat", sessionId, "Planning", senderId),
        )
        for (offer in worldOffers) {
            val c = AlertEventClassifier.classifyOffer(offer)
            assertEquals("Expected ALERT for ${offer::class.simpleName}", UiSoundEffect.ALERT, c.soundEffect)
            assertEquals(UiSoundCategory.WORLD_EVENTS, c.soundCategory)
            assertEquals(AlertBackgroundChannel.WORLD_ALERTS, c.backgroundChannel)
            assertEquals(offer.fromAgentId, c.senderId)
        }
    }

    @Test
    fun `script dialogs and script permissions classify as ALERT with object or task senderId`() {
        val objectId = UUID.randomUUID()
        val taskId = UUID.randomUUID()
        val dialog = AlertEventClassifier.classifyDialog(
            ScriptDialog(
                objectId = objectId,
                objectName = "Menu Kiosk",
                ownerName = "Owner",
                message = "Choose option",
                channel = -42,
                imageId = UUID.randomUUID(),
                buttons = listOf("Yes", "No"),
                receivedAt = 1_000L,
            ),
        )
        assertEquals(UiSoundEffect.ALERT, dialog.soundEffect)
        assertEquals(UiSoundCategory.WORLD_EVENTS, dialog.soundCategory)
        assertEquals(AlertBackgroundChannel.WORLD_ALERTS, dialog.backgroundChannel)
        assertEquals(objectId, dialog.senderId)

        val perm = AlertEventClassifier.classifyScriptPermission(
            ScriptPermissionPrompt(
                taskId = taskId,
                itemId = UUID.randomUUID(),
                objectName = "Tip Jar",
                objectOwner = "Owner",
                questions = ScriptPermissionPrompt.PERM_DEBIT,
                receivedAt = 2_000L,
            ),
        )
        assertEquals(UiSoundEffect.ALERT, perm.soundEffect)
        assertEquals(UiSoundCategory.WORLD_EVENTS, perm.soundCategory)
        assertEquals(AlertBackgroundChannel.WORLD_ALERTS, perm.backgroundChannel)
        assertEquals(taskId, perm.senderId)
    }

    @Test
    fun `payment notices classify RECEIVED and CONFIRMED with expected DND and sender rules`() {
        val payerId = UUID.randomUUID()
        val received = AlertEventClassifier.classifyPaymentNotice(
            PaymentNotice(
                id = 1L,
                direction = PaymentDirection.INCOMING,
                status = PaymentStatus.RECEIVED,
                targetId = payerId,
                targetName = "Alice",
                isResident = true,
                amount = 100,
                timestampMs = 1_000L,
            ),
        )
        assertNotNull(received)
        assertEquals(UiSoundEffect.PAYMENT, received?.soundEffect)
        assertEquals(payerId, received?.senderId)
        assertTrue(received!!.respectDoNotDisturb)

        val confirmed = AlertEventClassifier.classifyPaymentNotice(
            PaymentNotice(
                id = 2L,
                direction = PaymentDirection.OUTGOING,
                status = PaymentStatus.CONFIRMED,
                targetId = payerId,
                targetName = "Shop",
                isResident = false,
                amount = 50,
                timestampMs = 2_000L,
            ),
        )
        assertNotNull(confirmed)
        assertEquals(UiSoundEffect.PAYMENT, confirmed?.soundEffect)
        assertNull(confirmed?.senderId)
        assertFalse(confirmed!!.respectDoNotDisturb)

        assertNull(
            AlertEventClassifier.classifyPaymentNotice(
                PaymentNotice(3L, PaymentDirection.OUTGOING, PaymentStatus.SENT, payerId, "Shop", false, amount = 50, timestampMs = 3_000L),
            ),
        )
        assertNull(
            AlertEventClassifier.classifyPaymentNotice(
                PaymentNotice(4L, PaymentDirection.OUTGOING, PaymentStatus.FAILED, payerId, "Shop", false, amount = 50, timestampMs = 4_000L),
            ),
        )
    }

    @Test
    fun `presented notification classification plays ALERT for simulator alert and web link and skips group notice`() {
        val senderId = UUID.randomUUID()
        val alert = NotificationRecord(
            id = "a1",
            category = NotificationCategory.ALERTS,
            kind = NotificationKind.SIMULATOR_ALERT,
            title = "Alert",
            body = "Region restart",
            timestampMs = 1_000L,
            status = NotificationStatus.UNREAD,
            senderId = senderId.toString(),
        )
        val alertClass = AlertEventClassifier.classifyPresentedNotification(alert)
        assertEquals(UiSoundEffect.ALERT, alertClass?.soundEffect)
        assertEquals(senderId, alertClass?.senderId)

        val link = NotificationRecord(
            id = "l1",
            category = NotificationCategory.LINKS,
            kind = NotificationKind.WEB_LINK,
            title = "Web Link",
            body = "Visit",
            timestampMs = 1_000L,
            status = NotificationStatus.UNREAD,
            url = "https://example.com",
            host = "example.com",
        )
        val linkClass = AlertEventClassifier.classifyPresentedNotification(link)
        assertEquals(UiSoundEffect.ALERT, linkClass?.soundEffect)
        assertNull(linkClass?.senderId)

        val groupNotice = NotificationRecord(
            id = "gn1",
            category = NotificationCategory.ACTIONABLE,
            kind = NotificationKind.GROUP_NOTICE,
            title = "Notice",
            body = "Hello",
            timestampMs = 1_000L,
            status = NotificationStatus.UNREAD,
        )
        assertNull(AlertEventClassifier.classifyPresentedNotification(groupNotice))
    }
}
