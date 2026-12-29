package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ChatUnreadState
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h1400dp", application = TestLinkpointApp::class)
class ShellDestinationBadgesRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun <T> setSessionFlow(
        session: ViewerSession,
        fieldName: String,
        value: T,
    ) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<T>).value = value
    }

    @Suppress("UNCHECKED_CAST")
    private fun sessionFlowSubscriptionCount(
        session: ViewerSession,
        fieldName: String,
    ): Int {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        return (field.get(session) as MutableStateFlow<Any?>).subscriptionCount.value
    }

    @Test
    fun rememberShellDestinationBadges_tracksIncrementalChatUnreadStateWithoutSubscribingToTranscripts() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        // Isolated session, not the shared app.host.session: ViewerHost keeps
        // permanent collectors on its session (e.g. the presence-snapshot
        // combine over chatUnreadState) that subscribe asynchronously on the
        // host scope, so a subscription-count delta measured on the shared
        // session races those collectors landing during composition.
        // Unconfined makes this session's own init collectors subscribe
        // eagerly, before the baseline counts below are captured.
        val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = ViewerSession(
            http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL),
            scope = sessionScope,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        val imSessionId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val conferenceId = UUID.randomUUID()

        setSessionFlow(session, "_chat", emptyList<ChatEntry>())
        setSessionFlow(session, "_groupChat", emptyMap<UUID, List<GroupChatEntry>>())
        setSessionFlow(session, "_chatUnreadState", ChatUnreadState())
        setSessionFlow(session, "_unreadNoticeCount", 0)
        setSessionFlow(session, "_offers", emptyList<PendingOffer>())

        val chatSubsBefore = sessionFlowSubscriptionCount(session, "_chat")
        val groupChatSubsBefore = sessionFlowSubscriptionCount(session, "_groupChat")
        val chatUnreadSubsBefore = sessionFlowSubscriptionCount(session, "_chatUnreadState")

        var latestBadges: Map<NavDestination, Int> = emptyMap()
        var recompositions = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                val badges = rememberShellDestinationBadges(session = session)
                latestBadges = badges
                recompositions++
                Box(Modifier.width(960.dp).height(720.dp)) {
                    PspXmbShell(
                        state = ShellChromeState(
                            title = "World",
                            subtitle = "Region",
                            balance = "L$ 0",
                            isWide = true,
                            snack = remember { SnackbarHostState() },
                            host = app.host,
                            destinationBadges = badges,
                            onOpenBalance = {},
                            onOpenMyProfile = {},
                            onOpenAppearance = {},
                            onLogout = {},
                            selectedDestination = NavDestination.WORLD,
                            onSelectDestination = {},
                        ),
                    ) {
                        Text("Content")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val chatLabel = app.getString(NavDestination.CHAT.railLabelRes)
        val friendsLabel = app.getString(NavDestination.FRIENDS.railLabelRes)

        // Must subscribe to incremental chatUnreadState, never adding subscribers to full chat/groupChat transcripts.
        assertEquals(chatSubsBefore, sessionFlowSubscriptionCount(session, "_chat"))
        assertEquals(groupChatSubsBefore, sessionFlowSubscriptionCount(session, "_groupChat"))
        assertEquals(chatUnreadSubsBefore + 1, sessionFlowSubscriptionCount(session, "_chatUnreadState"))
        assertEquals(0, latestBadges[NavDestination.CHAT])
        assertEquals(
            listOf(chatLabel),
            composeRule.onNodeWithTag("nav_tab_${NavDestination.CHAT.testTagKey}")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription),
        )

        // Appending raw transcript entries without changing chatUnreadState must not recompose or create badges.
        val recompositionsBeforeTranscriptMutation = recompositions
        composeRule.runOnUiThread {
            setSessionFlow(
                session,
                "_chat",
                listOf(
                    ChatEntry(
                        id = 1L,
                        kind = ChatKind.LOCAL,
                        fromId = UUID.randomUUID(),
                        fromName = "Alice",
                        text = "Transcript entry",
                        outgoing = false,
                        timestampMs = 1_000L,
                    ),
                ),
            )
            setSessionFlow(
                session,
                "_groupChat",
                mapOf(
                    groupId to listOf(
                        GroupChatEntry(
                            id = 2L,
                            groupId = groupId,
                            fromId = UUID.randomUUID(),
                            fromName = "Bob",
                            text = "Group transcript entry",
                            outgoing = false,
                            timestampMs = 2_000L,
                        ),
                    ),
                ),
            )
        }
        composeRule.waitForIdle()
        assertEquals(recompositionsBeforeTranscriptMutation, recompositions)
        assertEquals(0, latestBadges[NavDestination.CHAT])
        assertEquals(
            listOf(chatLabel),
            composeRule.onNodeWithTag("nav_tab_${NavDestination.CHAT.testTagKey}")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription),
        )

        // Updating incremental chatUnreadState across all channels immediately updates the rendered chat badge.
        composeRule.runOnUiThread {
            setSessionFlow(
                session,
                "_chatUnreadState",
                ChatUnreadState(
                    localCount = 2,
                    imCounts = mapOf(imSessionId to 3),
                    groupCounts = mapOf(groupId to 1),
                    conferenceCounts = mapOf(conferenceId to 4),
                ),
            )
            setSessionFlow(session, "_unreadNoticeCount", 2)
        }
        composeRule.waitForIdle()

        assertEquals(10, latestBadges[NavDestination.CHAT])
        assertEquals(2, latestBadges[NavDestination.FRIENDS])
        val expectedChatSemantics = app.resources.getQuantityString(R.plurals.shell_tab_unread_count, 10, 10)
        assertEquals(
            listOf(chatLabel, expectedChatSemantics),
            composeRule.onNodeWithTag("nav_tab_${NavDestination.CHAT.testTagKey}")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription),
        )
        val expectedFriendsSemantics = app.resources.getQuantityString(R.plurals.shell_tab_unread_count, 2, 2)
        assertEquals(
            listOf(friendsLabel, expectedFriendsSemantics),
            composeRule.onNodeWithTag("nav_tab_${NavDestination.FRIENDS.testTagKey}")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription),
        )

        // Updating chatUnreadState updates badge semantics and clearing it removes the badge.
        composeRule.runOnUiThread {
            setSessionFlow(
                session,
                "_chatUnreadState",
                ChatUnreadState(localCount = 120),
            )
        }
        composeRule.waitForIdle()
        assertEquals(120, latestBadges[NavDestination.CHAT])
        val expectedOverflowSemantics = app.resources.getQuantityString(R.plurals.shell_tab_unread_count, 120, 120)
        assertEquals(
            listOf(chatLabel, expectedOverflowSemantics),
            composeRule.onNodeWithTag("nav_tab_${NavDestination.CHAT.testTagKey}")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription),
        )

        composeRule.runOnUiThread {
            setSessionFlow(session, "_chatUnreadState", ChatUnreadState())
            setSessionFlow(session, "_unreadNoticeCount", 0)
        }
        composeRule.waitForIdle()
        assertEquals(0, latestBadges[NavDestination.CHAT])
        assertEquals(0, latestBadges[NavDestination.FRIENDS])
        assertEquals(
            listOf(chatLabel),
            composeRule.onNodeWithTag("nav_tab_${NavDestination.CHAT.testTagKey}")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription),
        )
        assertEquals(
            listOf(friendsLabel),
            composeRule.onNodeWithTag("nav_tab_${NavDestination.FRIENDS.testTagKey}")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription),
        )
        sessionScope.cancel()
    }
}
