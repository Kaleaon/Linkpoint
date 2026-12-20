package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class MoreNoticesDrawerRoutingTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun readAppFile(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun tappingMoreItemNoticesOpensSharedNotificationCenterDrawerAndReturnsToMoreOnClose() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.closeNotificationDrawer()
        val _ = host.session.recordMissedVoiceCall(
            IncomingVoiceCall(
                callId = "call-1",
                sessionId = UUID.randomUUID(),
                callerId = UUID.randomUUID(),
                callerName = "Marcus Chen",
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    MoreScreen(host = host)
                    val drawerOpen by host.notificationDrawerOpen.collectAsState()
                    if (drawerOpen) {
                        NotificationCenterDrawer(
                            host = host,
                            onDismiss = host::closeNotificationDrawer,
                        )
                    }
                }
            }
        }

        val _ = composeRule
            .onNodeWithTag("more_menu_list")
            .performScrollToNode(hasTestTag("more_item_notices"))
        val _ = composeRule
            .onNodeWithTag("more_item_notices_badge", useUnmergedTree = true)
            .assertIsDisplayed()
        val _ = composeRule
            .onNodeWithTag("more_item_notices")
            .assertTextContains("1")
        val _ = composeRule.onNodeWithTag("more_item_notices").performClick()
        composeRule.waitForIdle()

        assertTrue("Tapping More > Notices must open the shared notification drawer", host.notificationDrawerOpen.value)
        val _ = composeRule.onNodeWithTag("notification_center_drawer").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("notification_filter_all").assertExists()
        val _ = composeRule.onNodeWithTag("notification_filter_actionable").assertExists()
        val _ = composeRule.onNodeWithTag("notification_filter_links").assertExists()
        val _ = composeRule.onNodeWithTag("notification_filter_alerts").assertExists()
        val _ = composeRule.onNodeWithTag("notification_dnd_row").assertExists()
        val _ = composeRule.onNodeWithTag("notification_mark_all_read").assertExists()
        val _ = composeRule.onNodeWithTag("notification_clear_read").assertExists()
        composeRule.onNodeWithTag("notices_screen").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("notification_drawer_close").performClick()
        composeRule.waitForIdle()

        assertFalse("Closing the drawer must clear notificationDrawerOpen", host.notificationDrawerOpen.value)
        composeRule.onNodeWithTag("notification_center_drawer").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("more_menu_list").assertIsDisplayed()
    }

    @Test
    fun programmaticPendingMoreNavigationToNoticesOpensDrawerWithCleanBackStack() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.closeNotificationDrawer()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    MoreScreen(host = host)
                    val drawerOpen by host.notificationDrawerOpen.collectAsState()
                    if (drawerOpen) {
                        NotificationCenterDrawer(
                            host = host,
                            onDismiss = host::closeNotificationDrawer,
                        )
                    }
                }
            }
        }

        composeRule.runOnUiThread {
            host.pendingMoreNavigation.value = 42L to "NOTICES"
        }
        composeRule.waitForIdle()

        assertTrue("Programmatic NOTICES navigation must open NotificationCenterDrawer", host.notificationDrawerOpen.value)
        val _ = composeRule.onNodeWithTag("notification_center_drawer").assertIsDisplayed()
        composeRule.onNodeWithTag("notices_screen").assertDoesNotExist()
        composeRule.onNodeWithTag("more_back_button").assertDoesNotExist()
        assertEquals(null, host.pendingMoreNavigation.value)
    }

    @Test
    fun standaloneNoticesScreenIsRemovedAndLocalizedSubtitlesOmitIms() {
        val moreSrc = readAppFile("src/main/kotlin/app/linkpoint/viewer/ui/MoreScreens.kt")
        assertFalse("NoticesScreen must be removed from MoreScreens.kt", moreSrc.contains("fun NoticesScreen("))
        assertFalse("Read-only notices_screen tag must be removed", moreSrc.contains("\"notices_screen\""))
        assertTrue(
            "MoreScreens must route MoreScreen.NOTICES to host.openNotificationDrawer()",
            moreSrc.contains("MoreScreen.NOTICES -> host.openNotificationDrawer()"),
        )

        val localeDirs = listOf(
            "values",
            "values-ar",
            "values-de",
            "values-es",
            "values-fr",
            "values-it",
            "values-ja",
            "values-ko",
            "values-pt-rBR",
            "values-ru",
            "values-zh-rCN",
        )
        val subtitleRegex = Regex("""<string name="more_notices_subtitle">([^<]+)</string>""")
        val forbiddenImTokens = listOf("IM", "MIs", "MP,", "ЛС,", "私信", "الرسائل الفورية")

        for (dir in localeDirs) {
            val xml = readAppFile("src/main/res/$dir/strings.xml")
            val match = subtitleRegex.find(xml)
            assertTrue("Expected more_notices_subtitle in $dir/strings.xml", match != null)
            val value = match!!.groupValues[1]
            for (token in forbiddenImTokens) {
                assertFalse(
                    "$dir/strings.xml more_notices_subtitle must not mention IMs (found '$token' in '$value')",
                    value.contains(token),
                )
            }
            assertFalse("$dir/strings.xml must remove notices_empty_im", xml.contains("name=\"notices_empty_im\""))
            assertFalse("$dir/strings.xml must remove notices_empty_system", xml.contains("name=\"notices_empty_system\""))
            assertFalse("$dir/strings.xml must remove notices_mark_all_read", xml.contains("name=\"notices_mark_all_read\""))
        }
    }
}
