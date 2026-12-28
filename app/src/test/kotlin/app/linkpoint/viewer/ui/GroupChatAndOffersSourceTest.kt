package app.linkpoint.viewer.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FlightTakeoff
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.PersonAdd
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.model.NotificationOfferSubtype
import app.linkpoint.core.model.PendingOffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class GroupChatAndOffersSourceTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun chatScreenIncludesGroupsTabLazySessionJoinAndSessionNoticeList() {
        val rootSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").readText()
        val chatSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt").readText()
        assertTrue(rootSource.contains("chat_tab_local"))
        assertTrue(rootSource.contains("chat_tab_messages"))
        assertTrue(rootSource.contains("chat_tab_groups"))
        assertTrue(chatSource.contains("host.session.startGroupSession("))
        assertTrue(chatSource.contains("host.session.sendGroupChat("))
        assertTrue(chatSource.contains("group_session_notice_list"))
        assertFalse(chatSource.contains("CircularProgressIndicator"))
    }

    @Test
    fun offersBannerAndGroupsScreenExposeEnrollmentFeeAttachmentsAndIcsExport() {
        val systemDialogHostSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/SystemDialogSheetHost.kt").readText()
        val infoSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt").readText()
        assertTrue(systemDialogHostSource.contains("pending_offers_banner"))
        assertTrue(systemDialogHostSource.contains("group_invite_fee_badge"))
        assertTrue(systemDialogHostSource.contains("R.string.system_dialog_group_enrollment_fee_paid"))
        assertTrue(systemDialogHostSource.contains("offer_accept_button"))
        assertTrue(systemDialogHostSource.contains("offer_decline_button"))
        assertTrue(infoSource.contains("notice_accept_attachment_"))
        assertTrue(infoSource.contains("notice_decline_attachment_"))
        assertTrue(infoSource.contains("notice_export_ics_"))
        assertTrue(infoSource.contains("Ics.fromGroupNotice("))
        assertFalse(infoSource.contains("CircularProgressIndicator"))
    }

    @Test
    fun resolvedOfferNotificationIconsUsePersistedSubtypeWhenLiveOfferIsNull() {
        assertEquals(Icons.Filled.PersonAdd, offerNotificationIcon(null, NotificationOfferSubtype.FRIEND))
        assertEquals(Icons.Filled.Inventory2, offerNotificationIcon(null, NotificationOfferSubtype.INVENTORY))
        assertEquals(Icons.Filled.Groups, offerNotificationIcon(null, NotificationOfferSubtype.GROUP_INVITATION))
        assertEquals(Icons.Filled.FlightTakeoff, offerNotificationIcon(null, NotificationOfferSubtype.LURE))
        assertEquals(Icons.Filled.FlightTakeoff, offerNotificationIcon(null, NotificationOfferSubtype.TELEPORT_REQUEST))
        assertEquals(Icons.Filled.FlightTakeoff, offerNotificationIcon(null, null))
    }

    @Test
    fun taskOfferBlockUsesGroupOrAgentMuteTypeMatchingOwnerKind() {
        val residentTaskOffer = PendingOffer.InventoryOffer(
            id = UUID.randomUUID(),
            fromName = "Vendor Prim",
            text = "Shirt",
            fromId = UUID.randomUUID(),
            assetType = 5,
            isTaskOffer = true,
            fromGroup = false,
        )
        val groupTaskOffer = PendingOffer.InventoryOffer(
            id = UUID.randomUUID(),
            fromName = "Group Vendor Prim",
            text = "Landmark",
            fromId = UUID.randomUUID(),
            assetType = 3,
            isTaskOffer = true,
            fromGroup = true,
        )
        val avatarOffer = PendingOffer.InventoryOffer(
            id = UUID.randomUUID(),
            fromName = "Friend Resident",
            text = "Gift",
            fromId = UUID.randomUUID(),
            assetType = 6,
            isTaskOffer = false,
            fromGroup = false,
        )
        assertEquals(MuteType.AGENT, offerBlockMuteType(residentTaskOffer))
        assertEquals(MuteType.GROUP, offerBlockMuteType(groupTaskOffer))
        assertEquals(MuteType.AGENT, offerBlockMuteType(avatarOffer))
    }

    @Test
    fun notificationCenterRendersGroupNoticeAndGroupsScreenRemovesDuplicatePlainTextSection() {
        val notifSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/NotificationCenterUi.kt").readText()
        assertTrue(notifSource.contains("NotificationKind.GROUP_NOTICE -> Icons.Filled.Campaign"))
        assertTrue(notifSource.contains("LinkifiedMessageText("))
        assertTrue(notifSource.contains("host.session.acceptGroupNoticeAttachment(liveGroupNotice)"))
        assertTrue(notifSource.contains("host.session.declineGroupNoticeAttachment(liveGroupNotice)"))
        assertTrue(notifSource.contains("host.openNotificationDrawer()"))

        val infoSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt").readText()
        assertFalse(infoSource.contains("Opened & Live Notices"))
        assertFalse(infoSource.contains("receivedGroupNotices"))
    }
}
