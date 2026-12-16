package app.linkpoint.viewer.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Source-contract tests for inline clickable SLURL/web link wiring and session `chatUnreadState`
 * badge wiring across ChatScreen, WorldChatBar, Root, and ViewerHost.
 */
class ChatLinkRenderingTest {

    private fun viewerDir(): File {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer"),
            File("app/src/main/kotlin/app/linkpoint/viewer"),
        )
        return candidates.first { it.isDirectory }
    }

    @Test
    fun chatScreenWorldChatBarAndRootWireClickableLinksAndChatUnreadState() {
        val chatSrc = File(viewerDir(), "ui/ChatScreen.kt").readText()
        val worldChatSrc = File(viewerDir(), "ui/WorldChatBar.kt").readText()
        val rootSrc = File(viewerDir(), "ui/Root.kt").readText()
        val hostSrc = File(viewerDir(), "ViewerHost.kt").readText()

        assertTrue(chatSrc.contains("LinkifiedMessageText("))
        assertTrue(chatSrc.contains("host.handleViewerUri"))
        assertTrue(chatSrc.contains("host.session.chatUnreadState.collectAsState()"))
        assertTrue(chatSrc.contains("semantics(mergeDescendants = true)"))

        assertTrue(worldChatSrc.contains("LinkifiedMessageText("))
        assertTrue(worldChatSrc.contains("host.handleViewerUri"))

        assertTrue(rootSrc.contains("session.chatUnreadState.collectAsState()"))
        assertTrue(rootSrc.contains("NavDestination.CHAT to maxOf(chatUnread.totalCount, unreadChatCount)"))

        assertTrue(hostSrc.contains("fun openWebLinkCaution(url: String"))
    }
}
