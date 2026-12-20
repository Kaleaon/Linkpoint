package app.linkpoint.viewer

import android.content.ComponentName
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class BubbleChatActivityHostResolutionTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun coldLaunchKeepsHostNullShowsFallbackAndOpensMainAppWithDeepLink() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertNull(app.hostOrNull)

        val deepLink = NotificationDeepLink(
            destination = NotificationDestination.PRIVATE_IM,
            targetId = UUID.fromString("11111111-2222-3333-4444-555555555555"),
            displayName = "Alex Resident",
        )
        val launchIntent = deepLink.applyToIntent(Intent(app, BubbleChatActivity::class.java))

        val controller = Robolectric.buildActivity(BubbleChatActivity::class.java, launchIntent).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(activity.mainLooper).idle()
            composeRule.waitForIdle()

            assertNull("Cold BubbleChatActivity launch must not initialize ViewerHost", app.hostOrNull)
            val _ = composeRule.onNodeWithText(activity.getString(R.string.bubble_chat_unavailable)).assertIsDisplayed()
            val _ = composeRule.onNodeWithText(activity.getString(R.string.bubble_chat_open_in_app)).assertIsDisplayed()
            composeRule.onNodeWithTag("bubble_chat_panel").assertDoesNotExist()

            val _ = composeRule.onNodeWithText(activity.getString(R.string.bubble_chat_open_in_app)).performClick()
            composeRule.waitForIdle()

            val startedIntent = Shadows.shadowOf(activity).nextStartedActivity
            assertNotNull("Tapping open-in-app button must launch MainActivity", startedIntent)
            assertEquals(MainActivity::class.java.name, startedIntent.component?.className)
            assertEquals(deepLink, NotificationDeepLink.parseFromIntent(startedIntent))
            assertNull("Tapping open-in-app from cold bubble must still leave ViewerHost uninitialized", app.hostOrNull)
        } finally {
            val _ = controller.pause().stop().destroy()
        }
    }

    @Test
    fun coldLaunchWithBoundViewerServiceStaysOnFallbackWithoutInitializingHost() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertNull(app.hostOrNull)

        val serviceController = Robolectric.buildService(ViewerService::class.java).create()
        val serviceBinder = serviceController.get().onBind(null)
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, ViewerService::class.java),
            serviceBinder,
        )

        val controller = Robolectric.buildActivity(BubbleChatActivity::class.java).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(activity.mainLooper).idle()
            composeRule.waitForIdle()

            assertNull("Binding cold ViewerService must not initialize ViewerHost", app.hostOrNull)
            val _ = composeRule.onNodeWithText(activity.getString(R.string.bubble_chat_unavailable)).assertIsDisplayed()
            composeRule.onNodeWithTag("bubble_chat_panel").assertDoesNotExist()
        } finally {
            val _ = controller.pause().stop().destroy()
            val _ = serviceController.destroy()
        }
    }

    @Test
    fun warmLaunchAttachesToExistingHostRendersBubbleChatPanelAndRegistersConversation() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val warmHost = app.host
        assertSame(warmHost, app.hostOrNull)

        val deepLink = NotificationDeepLink(
            destination = NotificationDestination.PRIVATE_IM,
            targetId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
            displayName = "Blair Resident",
        )
        val conversationKey = requireNotNull(BackgroundNotificationManager.conversationKeyFor(deepLink))
        val launchIntent = deepLink.applyToIntent(Intent(app, BubbleChatActivity::class.java))

        val controller = Robolectric.buildActivity(BubbleChatActivity::class.java, launchIntent).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(activity.mainLooper).idle()
            composeRule.waitForIdle()

            assertSame(warmHost, app.hostOrNull)
            val _ = composeRule.onNodeWithTag("bubble_chat_panel").assertIsDisplayed()
            composeRule.onNodeWithText(activity.getString(R.string.bubble_chat_unavailable)).assertDoesNotExist()
            assertTrue(
                "Warm BubbleChatActivity must register its active conversation as open in a bubble",
                warmHost.backgroundNotifications.isConversationOpenInBubble(conversationKey),
            )
        } finally {
            val _ = controller.pause().stop().destroy()
        }
        assertFalse(
            "Stopped BubbleChatActivity must unregister its open bubble conversation",
            warmHost.backgroundNotifications.isConversationOpenInBubble(conversationKey),
        )
    }

    @Test
    fun restartAfterHostInitializationTransitionsFromFallbackToBubbleChatPanel() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertNull(app.hostOrNull)

        val deepLink = NotificationDeepLink(
            destination = NotificationDestination.PRIVATE_IM,
            targetId = UUID.fromString("99999999-8888-7777-6666-555555555555"),
            displayName = "Casey Resident",
        )
        val conversationKey = requireNotNull(BackgroundNotificationManager.conversationKeyFor(deepLink))
        val launchIntent = deepLink.applyToIntent(Intent(app, BubbleChatActivity::class.java))

        val controller = Robolectric.buildActivity(BubbleChatActivity::class.java, launchIntent).setup()
        var initializedHost: ViewerHost? = null
        try {
            val activity = controller.get()
            Shadows.shadowOf(activity.mainLooper).idle()
            composeRule.waitForIdle()

            assertNull(app.hostOrNull)
            val _ = composeRule.onNodeWithText(activity.getString(R.string.bubble_chat_unavailable)).assertIsDisplayed()
            composeRule.onNodeWithTag("bubble_chat_panel").assertDoesNotExist()

            // Simulate user opening MainActivity (which initializes ViewerHost) and returning to the bubble.
            val _ = controller.pause().stop()
            val warmHost = app.host
            initializedHost = warmHost
            val _ = controller.restart().start().resume()
            Shadows.shadowOf(activity.mainLooper).idle()
            composeRule.waitForIdle()

            assertSame(warmHost, app.hostOrNull)
            val _ = composeRule.onNodeWithTag("bubble_chat_panel").assertIsDisplayed()
            composeRule.onNodeWithText(activity.getString(R.string.bubble_chat_unavailable)).assertDoesNotExist()
            assertTrue(
                "Restarted BubbleChatActivity must register its open bubble conversation once host is active",
                warmHost.backgroundNotifications.isConversationOpenInBubble(conversationKey),
            )
        } finally {
            val _ = controller.pause().stop().destroy()
        }
        assertFalse(
            requireNotNull(initializedHost).backgroundNotifications.isConversationOpenInBubble(conversationKey),
        )
    }
}
