package app.linkpoint.viewer

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.TileService
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.app.RemoteInput
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.notifications.ChatDirectReply
import app.linkpoint.viewer.notifications.ChatDirectReplyReceiver
import app.linkpoint.viewer.notifications.DirectReplyTarget
import app.linkpoint.viewer.tiles.LinkpointAwayTileService
import app.linkpoint.viewer.tiles.LinkpointVoiceMuteTileService
import app.linkpoint.viewer.voice.VoiceCallActionReceiver
import app.linkpoint.viewer.voice.VoiceCallNotifications
import app.linkpoint.viewer.widgets.PresenceGlanceWidget
import app.linkpoint.viewer.widgets.PresenceGlanceWidgetReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ManifestComponentsInstrumentationTest {

    @get:Rule
    val grantNotificationPermissionRule: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            GrantPermissionRule.grant()
        }

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun linkpointAppInitializesBugReporterAndViewerHostAndHandlesTrimMemory() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue("Expected LinkpointApp application instance", context is LinkpointApp)
        val app = context as LinkpointApp
        assertNotNull(app.bugReporter)
        assertNotNull(app.host)

        // Exercise onTrimMemory paths without crashing.
        app.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        app.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
    }

    @Test
    fun mainActivityLaunchesRendersComposeLoginAndHandlesSlurlDeepLink() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse("secondlife://Ahern/128/128/25")
        }

        ActivityScenario.launch<MainActivity>(launchIntent).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("login_grid_selector").assertExists()
            val _ = composeRule.onNodeWithTag("login_name_input").assertExists()
            assertEquals("uri:Ahern&128&128&25", Prefs(context).startLocation)
        }
    }

    @Test
    fun viewerServiceManifestDeclarationAndStopFlowWorkCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val component = ComponentName(context, ViewerService::class.java)
        val info = context.packageManager.getServiceInfo(component, 0)
        assertEquals(ViewerService::class.java.name, info.name)
        assertTrue("ViewerService must not be exported", !info.exported)

        val _ = context.stopService(Intent(context, ViewerService::class.java))
    }

    @Test
    fun localGridServiceStartsAndStopsInDeviceOnlyMode() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val component = ComponentName(context, LocalGridService::class.java)
        val info = context.packageManager.getServiceInfo(component, 0)
        assertEquals(LocalGridService::class.java.name, info.name)

        // Verify disabled intent cleanly stops the service without throwing.
        val stopIntent = Intent(context, LocalGridService::class.java).apply {
            putExtra(LocalGridService.EXTRA_ENABLED, false)
        }
        val _ = context.startService(stopIntent)
        val _ = context.stopService(Intent(context, LocalGridService::class.java))
    }

    @Test
    fun mcpBridgeServiceManifestDeclarationAndDisabledStopWorkCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val component = ComponentName(context, McpBridgeService::class.java)
        val info = context.packageManager.getServiceInfo(component, 0)
        assertEquals(McpBridgeService::class.java.name, info.name)
        assertTrue("McpBridgeService must not be exported", !info.exported)

        val stopIntent = Intent(context, McpBridgeService::class.java).apply {
            putExtra(McpBridgeService.EXTRA_ENABLED, false)
        }
        val _ = context.startService(stopIntent)
        val _ = context.stopService(Intent(context, McpBridgeService::class.java))
    }

    @Test
    fun voiceCallActionReceiverAndChatDirectReplyReceiverHandleIntentsSafely() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val voiceReceiver = VoiceCallActionReceiver()
        voiceReceiver.onReceive(context, null)
        voiceReceiver.onReceive(
            context,
            Intent(VoiceCallNotifications.ACTION_TOGGLE_MUTE).apply {
                putExtra(VoiceCallNotifications.EXTRA_CALL_ID, "test-call-1")
            },
        )

        val replyReceiver = ChatDirectReplyReceiver()
        replyReceiver.onReceive(context, null)

        val peerId = UUID.randomUUID()
        val replyIntent = ChatDirectReply.createReplyIntent(
            context = context,
            target = DirectReplyTarget.PrivateIm(
                peerId = peerId,
                sessionId = peerId,
                peerName = "Test Resident",
            ),
            notificationId = 4201,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        val results = Bundle().apply {
            putCharSequence(ChatDirectReply.KEY_TEXT_REPLY, "Hello from androidTest")
        }
        RemoteInput.addResultsToIntent(
            arrayOf(RemoteInput.Builder(ChatDirectReply.KEY_TEXT_REPLY).build()),
            replyIntent,
            results,
        )
        replyReceiver.onReceive(context, replyIntent)
    }

    @Test
    fun quickSettingsTileServicesAreRegisteredWithRequiredPermission() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager

        val voiceTileInfo = pm.getServiceInfo(
            ComponentName(context, LinkpointVoiceMuteTileService::class.java),
            PackageManager.GET_META_DATA,
        )
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", voiceTileInfo.permission)
        assertTrue(voiceTileInfo.exported)

        val awayTileInfo = pm.getServiceInfo(
            ComponentName(context, LinkpointAwayTileService::class.java),
            PackageManager.GET_META_DATA,
        )
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", awayTileInfo.permission)
        assertTrue(awayTileInfo.exported)

        // Request listening state without crashing on the Android runtime.
        val _ = runCatching {
            TileService.requestListeningState(
                context,
                ComponentName(context, LinkpointVoiceMuteTileService::class.java),
            )
            TileService.requestListeningState(
                context,
                ComponentName(context, LinkpointAwayTileService::class.java),
            )
        }
    }

    @Test
    fun presenceGlanceWidgetReceiverIsRegisteredAndExposesPresenceGlanceWidget() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val receiverInfo = context.packageManager.getReceiverInfo(
            ComponentName(context, PresenceGlanceWidgetReceiver::class.java),
            PackageManager.GET_META_DATA,
        )
        assertEquals(PresenceGlanceWidgetReceiver::class.java.name, receiverInfo.name)
        assertTrue(receiverInfo.exported)

        val receiver = PresenceGlanceWidgetReceiver()
        assertTrue(receiver.glanceAppWidget is PresenceGlanceWidget)
        receiver.onReceive(context, Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE))
    }

    @Test
    fun fileProviderServesConfiguredSharedUpdatesAndBugReportPaths() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val authority = "${context.packageName}.files"

        val dirs = listOf(
            File(context.cacheDir, "shared"),
            File(context.cacheDir, "updates"),
            File(context.filesDir, "bug_reports"),
        )
        for (dir in dirs) {
            val _ = dir.mkdirs()
            val probe = File(dir, "provider-probe.txt")
            val payload = "linkpoint-fileprovider-${dir.name}"
            probe.writeText(payload, Charsets.UTF_8)
            try {
                val uri = FileProvider.getUriForFile(context, authority, probe)
                assertEquals("content", uri.scheme)
                assertEquals(authority, uri.authority)
                val readBack = context.contentResolver.openInputStream(uri)?.use { input ->
                    input.readBytes().toString(Charsets.UTF_8)
                }
                assertEquals(payload, readBack)
            } finally {
                val _ = probe.delete()
            }
        }
    }
}
