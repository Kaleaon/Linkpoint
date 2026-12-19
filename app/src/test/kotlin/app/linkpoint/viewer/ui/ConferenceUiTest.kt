package app.linkpoint.viewer.ui

import app.linkpoint.core.model.ChatUnreadState
import app.linkpoint.viewer.NotificationDeepLink
import app.linkpoint.viewer.NotificationDestination
import app.linkpoint.viewer.applyNotificationDeepLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Unit and UI-contract tests for ad-hoc conference session UX:
 * - Unread counts fold into Messages tab totals without adding a 4th Chat tab
 * - FriendsScreen and RadarScreen wire multi-select conference launch with themed controls
 * - ChatScreen wires conference invitations, threads, roster sheet, and leave action
 * - Background notifications and deep links route CONFERENCE_CHAT into Chat -> Messages
 */
class ConferenceUiTest {

    private fun readAppSource(relPath: String): String {
        val f = listOf(File(relPath), File("app", relPath)).first { it.exists() }
        return f.readText()
    }

    @Test
    fun conferenceUnreadCountsRollIntoMessagesTotalAndGlobalTotal() {
        val imPeer = UUID.randomUUID()
        val conf1 = UUID.randomUUID()
        val conf2 = UUID.randomUUID()
        val group1 = UUID.randomUUID()

        val state = ChatUnreadState(
            localCount = 2,
            imCounts = mapOf(imPeer to 3),
            conferenceCounts = mapOf(conf1 to 4, conf2 to 1),
            groupCounts = mapOf(group1 to 5),
        )

        assertEquals(5, state.conferenceTotal)
        assertEquals(8, state.messagesTotal)
        assertEquals(15, state.totalCount)
    }

    @Test
    fun notificationDeepLinkRoutesConferenceChatToConferenceTarget() {
        val confId = UUID.randomUUID()
        var openedConference: Pair<UUID, String>? = null
        var openedIm: Pair<UUID, String>? = null
        var openedGroup: Pair<UUID, String>? = null
        var openedChatTabMode: Int? = null

        applyNotificationDeepLink(
            deepLink = NotificationDeepLink(
                destination = NotificationDestination.CONFERENCE_CHAT,
                targetId = confId,
                displayName = "Design Sync",
            ),
            knownName = { null },
            knownGroupName = { null },
            knownConferenceName = { "Fallback Sync" },
            openPrivateIm = { id, name -> openedIm = id to name },
            openConferenceChat = { id, name -> openedConference = id to name },
            openGroupChat = { id, name, _ -> openedGroup = id to name },
            openLocalChat = {},
            openChatTab = { openedChatTabMode = it },
            openWorldAlerts = {},
        )

        assertEquals(confId to "Design Sync", openedConference)
        assertEquals(null, openedIm)
        assertEquals(null, openedGroup)
        assertEquals(null, openedChatTabMode)

        // When targetId is missing, falls back to opening the Messages chat tab (mode 1).
        applyNotificationDeepLink(
            deepLink = NotificationDeepLink(
                destination = NotificationDestination.CONFERENCE_CHAT,
                targetId = null,
                displayName = "Design Sync",
            ),
            knownName = { null },
            knownGroupName = { null },
            openPrivateIm = { _, _ -> },
            openConferenceChat = { _, _ -> },
            openGroupChat = { _, _, _ -> },
            openLocalChat = {},
            openChatTab = { openedChatTabMode = it },
            openWorldAlerts = {},
        )
        assertEquals(1, openedChatTabMode)
    }

    @Test
    fun chatScreenKeepsThreeTabsAndWiresConferenceUiInsideMessages() {
        val chatScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt")
        val viewerHost = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")

        // Keep ChatScreen limited to its 3 existing top tabs (Local, Messages, Groups).
        assertTrue(viewerHost.contains("SCREEN_CHAT"))
        assertTrue(chatScreen.contains("when (activeSubView)"))
        assertFalse(chatScreen.contains("\"conference\" ->"))

        // Messages tab wires conference invitations, active threads, roster sheet, and leave action.
        assertTrue(chatScreen.contains("host.conferenceTarget.collectAsState()"))
        assertTrue(chatScreen.contains("ConferenceInvitationBanner("))
        assertTrue(chatScreen.contains("ConferenceConversationView("))
        assertTrue(chatScreen.contains("host.session.acceptConferenceInvitation("))
        assertTrue(chatScreen.contains("host.session.declineConferenceInvitation("))
        assertTrue(chatScreen.contains("host.session.leaveConferenceSession("))
        assertTrue(chatScreen.contains("host.session.markConferenceRead("))
        assertTrue(chatScreen.contains("ThemedBottomSheet("))
        assertTrue(chatScreen.contains("conference_roster_sheet"))
    }

    @Test
    fun friendsAndRadarScreensWireMultiSelectConferenceLaunchWithThemedControls() {
        val peopleScreens = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/PeopleScreens.kt")

        assertTrue(peopleScreens.contains("friends_conference_select_toggle"))
        assertTrue(peopleScreens.contains("radar_conference_select_toggle"))
        assertTrue(peopleScreens.contains("friends_conference_action_bar"))
        assertTrue(peopleScreens.contains("radar_conference_action_bar"))
        assertTrue(peopleScreens.contains("friends_conference_start_btn"))
        assertTrue(peopleScreens.contains("radar_conference_start_btn"))
        assertTrue(peopleScreens.contains("host.session.startConferenceSession(selectedConferenceIds)"))
        assertTrue(peopleScreens.contains("host.conferenceTarget.value = sid to title"))
        assertTrue(peopleScreens.contains("val canStart = selectedCount >= 2"))
        assertTrue(peopleScreens.contains("ThemedToolPanel("))
    }

    @Test
    fun offerHostsAndBackgroundNotificationsHandleConferenceInvitationAndMessages() {
        val dialogHost = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/SystemDialogSheetHost.kt")
        val notifCenter = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/NotificationCenterUi.kt")
        val bgNotif = readAppSource("src/main/kotlin/app/linkpoint/viewer/BackgroundNotificationManager.kt")
        val root = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")

        assertTrue(dialogHost.contains("is PendingOffer.ConferenceInvitation"))
        assertTrue(notifCenter.contains("NotificationOfferSubtype.CONFERENCE_INVITATION"))
        assertTrue(bgNotif.contains("NotificationDestination.CONFERENCE_CHAT"))
        assertTrue(bgNotif.contains("observeConferenceChat()"))
        assertTrue(root.contains("host.conferenceTarget.collectAsState()"))
        assertTrue(root.contains("chatUnread.messagesTotal"))
    }
}
