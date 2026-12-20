package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.closeNotificationDrawerIfOpen
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class NotificationReadStateWiringTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun closeNotificationDrawerIfOpenMarksReadOnlyOnOpenToClosedTransition() {
        val drawerOpen = MutableStateFlow(false)
        var markAllReadCalls = 0

        // Repeated close calls while already closed must not mark newly arrived alerts read.
        assertFalse(closeNotificationDrawerIfOpen(drawerOpen) { markAllReadCalls++ })
        assertFalse(drawerOpen.value)
        assertEquals(0, markAllReadCalls)

        // Opening and then closing triggers mark-all-read exactly once.
        drawerOpen.value = true
        assertTrue(closeNotificationDrawerIfOpen(drawerOpen) { markAllReadCalls++ })
        assertFalse(drawerOpen.value)
        assertEquals(1, markAllReadCalls)

        // A second close call without reopening does not re-trigger mark-all-read.
        assertFalse(closeNotificationDrawerIfOpen(drawerOpen) { markAllReadCalls++ })
        assertEquals(1, markAllReadCalls)

        // Reopening and closing again triggers mark-all-read again.
        drawerOpen.value = true
        assertTrue(closeNotificationDrawerIfOpen(drawerOpen) { markAllReadCalls++ })
        assertFalse(drawerOpen.value)
        assertEquals(2, markAllReadCalls)
    }

    @Test
    fun viewerHostOpenAndCloseNotificationDrawerTogglesDrawerState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host

        assertFalse(host.notificationDrawerOpen.value)
        host.openNotificationDrawer()
        assertTrue(host.notificationDrawerOpen.value)

        host.closeNotificationDrawer()
        assertFalse(host.notificationDrawerOpen.value)

        // Closing again while already closed is a safe no-op.
        host.closeNotificationDrawer()
        assertFalse(host.notificationDrawerOpen.value)
    }

    @Test
    fun notificationCenterDrawerRendersUtilityActionsAndDisablesMarkAllReadWhenEmpty() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                NotificationCenterDrawer(
                    host = app.host,
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("notification_mark_all_read")
            .assertIsDisplayed()
            .assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("notification_clear_read").assertIsDisplayed()
    }

    @Test
    fun notificationCenterEmptyCategoryTabOffersShowAllWhenOtherNotificationsExist() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val notifField = ViewerSession::class.java.getDeclaredField("_notifications")
        notifField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val notifFlow = notifField.get(app.host.session) as MutableStateFlow<List<NotificationRecord>>
        notifFlow.value = listOf(
            NotificationRecord(
                id = "alert-1",
                category = NotificationCategory.ALERTS,
                kind = NotificationKind.SIMULATOR_ALERT,
                title = "Region Restart",
                body = "Region restarting in 5 minutes.",
                timestampMs = 1_700_000_000_000L,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                NotificationCenterDrawer(
                    host = app.host,
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Switch to Links tab (empty) while Alerts tab holds an item
        val _ = composeRule.onNodeWithTag("notification_filter_links").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("notification_empty_state").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("linkpoint_state_block_empty").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("linkpoint_state_block_primary_cta")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        // Show all switches back to ALL and displays the alert
        val _ = composeRule.onNodeWithText("Region Restart").assertIsDisplayed()
    }
}
