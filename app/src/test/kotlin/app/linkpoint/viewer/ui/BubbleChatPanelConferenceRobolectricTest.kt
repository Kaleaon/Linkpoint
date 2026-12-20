package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.ConferenceSession
import app.linkpoint.viewer.BackgroundNotificationManager
import app.linkpoint.viewer.NotificationDeepLink
import app.linkpoint.viewer.NotificationDestination
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1400dp", application = TestLinkpointApp::class)
class BubbleChatPanelConferenceRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun conferenceSessionsFlow(app: TestLinkpointApp): MutableStateFlow<Map<UUID, ConferenceSession>> {
        val field = app.host.session.javaClass.getDeclaredField("_conferenceSessions").apply { isAccessible = true }
        return field.get(app.host.session) as MutableStateFlow<Map<UUID, ConferenceSession>>
    }

    @Test
    fun activeConferenceDeepLinkOpensConferenceConversationViewAndReportsActiveKey() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val confId = UUID.randomUUID()
        val aliceId = UUID.randomUUID()
        conferenceSessionsFlow(app).value = mapOf(
            confId to ConferenceSession(
                sessionId = confId,
                title = "Design Review",
                participantIds = setOf(aliceId),
                participantNames = mapOf(aliceId to "Alice"),
                startedAtMs = 1_000L,
            ),
        )
        val reportedKeys = mutableListOf<String?>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("")) {
                BubbleChatPanel(
                    host = app.host,
                    deepLink = NotificationDeepLink(
                        destination = NotificationDestination.CONFERENCE_CHAT,
                        targetId = confId,
                        displayName = "Design Review",
                    ),
                    onOpenInFullApp = {},
                    onActiveConversationChanged = { reportedKeys += it },
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("bubble_chat_panel").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("conference_session_view").assertIsDisplayed()
        assertEquals(BackgroundNotificationManager.conferenceChatKey(confId), reportedKeys.lastOrNull())
    }

    @Test
    fun endedConferenceDeepLinkRendersEndedSessionState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val endedConfId = UUID.randomUUID()
        conferenceSessionsFlow(app).value = emptyMap()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("")) {
                BubbleChatPanel(
                    host = app.host,
                    deepLink = NotificationDeepLink(
                        destination = NotificationDestination.CONFERENCE_CHAT,
                        targetId = endedConfId,
                        displayName = "Ended Sync",
                    ),
                    onOpenInFullApp = {},
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("bubble_chat_panel").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("conference_session_ended_state").assertIsDisplayed()
    }
}
