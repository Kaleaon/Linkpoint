package app.linkpoint.viewer

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.ui.PeopleHubTab
import app.linkpoint.viewer.voice.VoiceCallNotifications
import app.linkpoint.viewer.widgets.PresenceWidgetDeepLink
import app.linkpoint.viewer.widgets.PresenceWidgetDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class MainActivityDeepLinkRobolectricTest {

    @Test
    fun mainActivityLaunchesWithTestLinkpointAppAndBindsHost() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.onActivity { activity ->
                assertTrue(activity.application is TestLinkpointApp)
                assertNotNull(app.host)
                assertNotNull(app.bugReporter)
            }
        }
    }

    @Test
    fun actionViewSecondLifeSlurlRoutesPendingLoginDestination() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val launchIntent = Intent(app, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse("secondlife://Ahern/128/64/25")
        }

        ActivityScenario.launch<MainActivity>(launchIntent).use {
            assertEquals("uri:Ahern&128&64&25", Prefs(app).startLocation)
        }
    }

    @Test
    fun actionViewMapsSecondLifeHttpsUrlRoutesPendingLoginDestination() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val launchIntent = Intent(app, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse("https://maps.secondlife.com/secondlife/Morris/200/150/30")
        }

        ActivityScenario.launch<MainActivity>(launchIntent).use {
            assertEquals("uri:Morris&200&150&30", Prefs(app).startLocation)
        }
    }

    @Test
    fun presenceWidgetDeepLinkPeopleSelectsFriendsTabAndNavigatesToPeople() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val widgetIntent = PresenceWidgetDeepLink.createLaunchIntent(app, PresenceWidgetDestination.PEOPLE)

        ActivityScenario.launch<MainActivity>(widgetIntent).use {
            assertEquals("PEOPLE", app.host.activeAppTab.value)
            assertEquals(PeopleHubTab.FRIENDS, app.host.peopleHubTab.value)
        }
    }

    @Test
    fun onNewIntentVoiceUiActionRoutesToWorldTab() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val voiceIntent = Intent(app, MainActivity::class.java).apply {
                action = VoiceCallNotifications.ACTION_OPEN_VOICE_UI
            }
            val _ = controller.newIntent(voiceIntent)
            assertEquals("WORLD", app.host.activeAppTab.value)
        } finally {
            val _ = controller.pause().stop().destroy()
        }
    }

    @Test
    fun mainActivitySkipsNotificationPermissionPromptWhenAlreadyGranted() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.onActivity { activity ->
                assertNull(
                    "MainActivity must not launch a permission dialog when POST_NOTIFICATIONS is granted",
                    Shadows.shadowOf(activity).nextStartedActivity,
                )
            }
        }
    }
}
