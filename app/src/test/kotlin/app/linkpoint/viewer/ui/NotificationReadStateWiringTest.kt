package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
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
@Config(sdk = [35], application = TestLinkpointApp::class)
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
}
