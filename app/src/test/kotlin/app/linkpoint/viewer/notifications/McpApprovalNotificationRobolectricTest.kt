package app.linkpoint.viewer.notifications

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.mcp.McpAuditDecision
import app.linkpoint.core.mcp.McpExecutionResult
import app.linkpoint.core.mcp.McpPendingApproval
import app.linkpoint.core.mcp.McpPolicyController
import app.linkpoint.core.mcp.McpSessionBridge
import app.linkpoint.core.mcp.McpToolCategory
import app.linkpoint.core.mcp.McpToolPermission
import app.linkpoint.viewer.AndroidBackgroundNotificationPoster
import app.linkpoint.viewer.AndroidMcpApprovalNotificationPoster
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.BackgroundNotificationChannelConfig
import app.linkpoint.viewer.MainActivity
import app.linkpoint.viewer.McpApprovalActionSecurity
import app.linkpoint.viewer.McpApprovalNotificationActions
import app.linkpoint.viewer.McpApprovalNotificationSnapshot
import app.linkpoint.viewer.McpRuntime
import app.linkpoint.viewer.NotificationDeepLink
import app.linkpoint.viewer.NotificationDestination
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.audio.UiSoundEffect
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.localizedCategoryLabel
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.NotificationAlertsAndTonesPanel
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class McpApprovalNotificationRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeBridge : McpSessionBridge {
        override suspend fun executeTool(toolName: String, arguments: JsonObject): McpExecutionResult = McpExecutionResult(text = "{\"ok\":true}")

        override suspend fun readResource(uri: String): McpExecutionResult = McpExecutionResult(text = "{\"uri\":\"$uri\"}")

        override fun onKillSwitchTriggered() = Unit
    }

    @After
    fun tearDown() {
        McpRuntime.policyController = null
    }

    @Test
    fun `builds high-priority notification with countdown, relay warning, queue badge, deep link, and immutable actions`() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val nm = app.getSystemService(NotificationManager::class.java)!!
        val bgPoster = AndroidBackgroundNotificationPoster(
            context = app,
            channelConfigProvider = { BackgroundNotificationChannelConfig() },
        )
        bgPoster.ensureChannelsRegistered()

        val channel = nm.getNotificationChannel(BackgroundNotificationChannel.MCP_APPROVALS.versionedChannelId(1))
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel!!.importance)

        val poster = AndroidMcpApprovalNotificationPoster(
            context = app,
            ensureChannels = { bgPoster.ensureChannelsRegistered() },
        )

        val untrustedClient = "Relay (untrusted: Remote Agent)"
        val pending = McpPendingApproval(
            id = "req-42",
            clientName = untrustedClient,
            toolName = "send_local_chat",
            toolTitle = "Send Local Chat",
            category = McpToolCategory.SOCIAL,
            argumentsSummary = "message=\"On my way to the sandbox!\"",
            createdAtMs = 10_000L,
            expiresAtMs = 55_000L,
            canApproveForSession = true,
            extensionsUsed = 0,
            maxExtensions = 10,
        )
        val notification = poster.buildNotification(
            McpApprovalNotificationSnapshot(
                pending = pending,
                queueCount = 2,
                untrustedRelayWarning = true,
                remainingMs = 45_000L,
                onlyAlertOnce = false,
            ),
        )

        assertEquals(BackgroundNotificationChannel.MCP_APPROVALS.versionedChannelId(1), notification.channelId)
        assertEquals("Agent Action Request", notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals("+1 queued", notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString())
        assertTrue(notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(notification.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(55_000L, notification.`when`)
        assertEquals(45_000L, notification.timeoutAfter)

        val bigText = notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        assertTrue(bigText.contains("Send Local Chat (${McpToolCategory.SOCIAL.label})"))
        assertTrue(bigText.contains("Relay-supplied client name is unverified"))
        assertTrue(bigText.contains("send_local_chat: message=\"On my way to the sandbox!\""))

        // Content intent targets MainActivity with MCP_CONTROL_CENTER deep link
        val contentPending = Shadows.shadowOf(notification.contentIntent)
        assertTrue((contentPending.flags and PendingIntent.FLAG_IMMUTABLE) != 0)
        assertEquals(MainActivity::class.java.name, contentPending.savedIntent.component?.className)
        val deepLink = NotificationDeepLink.parseFromIntent(contentPending.savedIntent)
        assertNotNull(deepLink)
        assertEquals(NotificationDestination.MCP_CONTROL_CENTER, deepLink!!.destination)

        // Actions: Approve, Deny, Extend +45s (never Allow For Session)
        val actions = notification.actions ?: emptyArray()
        assertEquals(3, actions.size)
        assertEquals("Approve", actions[0].title.toString())
        assertEquals("Deny", actions[1].title.toString())
        assertEquals("Extend +45s", actions[2].title.toString())

        for (action in actions) {
            val shadowPi = Shadows.shadowOf(action.actionIntent)
            assertTrue((shadowPi.flags and PendingIntent.FLAG_IMMUTABLE) != 0)
            assertEquals("req-42", shadowPi.savedIntent.getStringExtra(McpApprovalNotificationActions.EXTRA_REQUEST_ID))
            assertEquals(
                McpApprovalActionSecurity.processNonce,
                shadowPi.savedIntent.getStringExtra(McpApprovalNotificationActions.EXTRA_ACTION_NONCE),
            )
            assertEquals(
                pending.sessionEpoch,
                shadowPi.savedIntent.getLongExtra(McpApprovalNotificationActions.EXTRA_SESSION_EPOCH, -1L),
            )
        }

        // When canExtend is false, Extend +45s is omitted and queue badge is omitted for single item
        val nonExtendable = pending.copy(extensionsUsed = 10, maxExtensions = 10)
        val nonExtendableNotif = poster.buildNotification(
            McpApprovalNotificationSnapshot(
                pending = nonExtendable,
                queueCount = 1,
                untrustedRelayWarning = false,
                remainingMs = 15_000L,
                onlyAlertOnce = true,
            ),
        )
        assertNull(nonExtendableNotif.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertEquals(2, nonExtendableNotif.actions?.size)
        assertTrue((nonExtendableNotif.flags and NotificationCompat.FLAG_ONLY_ALERT_ONCE) != 0)
    }

    @Test
    fun `McpApprovalActionReceiver resolves with valid nonce and ignores invalid nonce`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val bridge = FakeBridge()
        val policy = McpPolicyController(approvalTimeoutMs = 45_000L)
        policy.setPermission("send_local_chat", McpToolPermission.ASK)
        McpRuntime.policyController = policy

        val receiver = McpApprovalActionReceiver()
        val call = async {
            policy.authorizeAndExecuteTool(
                clientName = "Claude Desktop",
                toolName = "send_local_chat",
                arguments = buildJsonObject { put("message", JsonPrimitive("Hi")) },
                bridge = bridge,
            )
        }
        val pending = withTimeout(2_000L) {
            policy.pendingApprovals.first { it.isNotEmpty() }.first()
        }

        // Invalid nonce -> ignored safely
        val invalidIntent = Intent(app, McpApprovalActionReceiver::class.java).apply {
            action = McpApprovalNotificationActions.ACTION_APPROVE
            putExtra(McpApprovalNotificationActions.EXTRA_REQUEST_ID, pending.id)
            putExtra(McpApprovalNotificationActions.EXTRA_ACTION_NONCE, "forged-nonce")
        }
        receiver.onReceive(app, invalidIntent)
        assertEquals(1, policy.pendingApprovals.value.size)

        // Stale session epoch -> ignored safely even with valid nonce
        val staleEpochIntent = McpApprovalNotificationActions.buildActionIntent(
            context = app,
            action = McpApprovalNotificationActions.ACTION_APPROVE,
            requestId = pending.id,
            sessionEpoch = pending.sessionEpoch + 1L,
        )
        receiver.onReceive(app, staleEpochIntent)
        assertEquals(1, policy.pendingApprovals.value.size)

        // Valid nonce + matching session epoch -> resolves APPROVE_ONCE
        val validIntent = McpApprovalNotificationActions.buildActionIntent(
            context = app,
            action = McpApprovalNotificationActions.ACTION_APPROVE,
            requestId = pending.id,
            sessionEpoch = pending.sessionEpoch,
        )
        receiver.onReceive(app, validIntent)
        val result = withTimeout(2_000L) { call.await() }
        assertFalse(result.isError)
        assertEquals(McpAuditDecision.APPROVED_ONCE, policy.auditLog.value.first().decision)
    }

    @Test
    fun `SoundScreen exposes MCP Approvals controls and tone rotation propagates to foreground and background alerts`() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val prefs = Prefs(app)
        app.host.setNotifyMcpApprovals(true)
        app.host.setNotificationTone(BackgroundNotificationChannel.MCP_APPROVALS, null)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    NotificationAlertsAndTonesPanel(host = app.host)
                }
            }
        }

        val _ = composeRule.onNodeWithTag("sound_notif_mcp_approvals_switch").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("sound_notif_mcp_approvals_choose_tone").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("sound_notif_mcp_approvals_preview").performScrollTo().assertIsEnabled()
        val _ = composeRule.onNodeWithTag("sound_notif_mcp_approvals_os_settings").performScrollTo().assertIsDisplayed()

        // Toggling switch off updates host state and Prefs.
        val _ = composeRule.onNodeWithTag("sound_notif_mcp_approvals_switch").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(app.host.notifyMcpApprovals.value)
        assertFalse(prefs.notifyMcpApprovals)

        // Re-enable and rotate to a custom tone -> revision increments and notification uses rotated channel ID.
        val _ = composeRule.onNodeWithTag("sound_notif_mcp_approvals_switch").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(app.host.notifyMcpApprovals.value)

        val initialRev = app.host.notificationChannelRevisions.value[BackgroundNotificationChannel.MCP_APPROVALS] ?: 1
        val customTone = "content://media/internal/audio/media/99"
        app.host.setNotificationTone(BackgroundNotificationChannel.MCP_APPROVALS, customTone)
        val rotatedRev = app.host.notificationChannelRevisions.value[BackgroundNotificationChannel.MCP_APPROVALS] ?: 1
        assertEquals(initialRev + 1, rotatedRev)
        assertEquals(customTone, app.host.notificationToneUris.value[BackgroundNotificationChannel.MCP_APPROVALS])

        val poster = AndroidMcpApprovalNotificationPoster(
            context = app,
            ensureChannels = { app.host.backgroundNotifications.ensureChannelsRegistered() },
            channelConfigProvider = { channel ->
                BackgroundNotificationChannelConfig(
                    revision = app.host.notificationChannelRevisions.value[channel] ?: 1,
                    toneUri = app.host.notificationToneUris.value[channel],
                )
            },
        )
        val pending = McpPendingApproval(
            id = "req-tone",
            clientName = "Claude Desktop",
            toolName = "send_local_chat",
            toolTitle = "Send Local Chat",
            category = McpToolCategory.SOCIAL,
            argumentsSummary = "message=\"Hi\"",
            createdAtMs = 10_000L,
            expiresAtMs = 55_000L,
            canApproveForSession = true,
        )
        val notification = poster.buildNotification(
            McpApprovalNotificationSnapshot(
                pending = pending,
                queueCount = 1,
                untrustedRelayWarning = false,
                remainingMs = 45_000L,
                onlyAlertOnce = false,
            ),
        )
        assertEquals(
            BackgroundNotificationChannel.MCP_APPROVALS.versionedChannelId(rotatedRev),
            notification.channelId,
        )

        // Setting tone to Silent disables preview button and silences foreground LocalUiSounds playback.
        app.host.setNotificationTone(BackgroundNotificationChannel.MCP_APPROVALS, Prefs.NOTIFICATION_TONE_SILENT)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("sound_notif_mcp_approvals_preview").performScrollTo().assertIsNotEnabled()
        assertFalse(app.host.uiSounds.play(UiSoundEffect.ALERT, channel = BackgroundNotificationChannel.MCP_APPROVALS))
    }

    @Test
    fun `buildNotification uses localized McpToolCategory label for non-English locales`() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val esContext = contextForLocale(app, "es")
        val jaContext = contextForLocale(app, "ja")

        for (category in McpToolCategory.entries) {
            val esLabel = localizedCategoryLabel(esContext, category)
            val jaLabel = localizedCategoryLabel(jaContext, category)
            assertTrue("Expected non-blank Spanish label for $category", esLabel.isNotBlank())
            assertTrue("Expected non-blank Japanese label for $category", jaLabel.isNotBlank())
            assertNotEquals("Spanish label for $category must not fall back to English", category.label, esLabel)
            assertNotEquals("Japanese label for $category must not fall back to English", category.label, jaLabel)
        }

        val pending = McpPendingApproval(
            id = "req-es-1",
            clientName = "Claude Desktop",
            toolName = "send_local_chat",
            toolTitle = "Send Local Chat",
            category = McpToolCategory.SOCIAL,
            argumentsSummary = "message=\"Hola\"",
            createdAtMs = 10_000L,
            expiresAtMs = 55_000L,
            canApproveForSession = true,
            extensionsUsed = 0,
            maxExtensions = 10,
        )
        val snapshot = McpApprovalNotificationSnapshot(
            pending = pending,
            queueCount = 1,
            untrustedRelayWarning = false,
            remainingMs = 45_000L,
            onlyAlertOnce = false,
        )

        val esNotification = AndroidMcpApprovalNotificationPoster(
            context = esContext,
            ensureChannels = {},
        ).buildNotification(snapshot)
        val esContentText = esNotification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val esBigText = esNotification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        assertTrue("Expected Spanish category label in '$esContentText'", esContentText.contains("Social y avatar"))
        assertTrue("Expected Spanish category label in '$esBigText'", esBigText.contains("Social y avatar"))
        assertFalse("Unexpected English category label in '$esContentText'", esContentText.contains(McpToolCategory.SOCIAL.label))

        val jaNotification = AndroidMcpApprovalNotificationPoster(
            context = jaContext,
            ensureChannels = {},
        ).buildNotification(snapshot)
        val jaContentText = jaNotification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue("Expected Japanese category label in '$jaContentText'", jaContentText.contains("ソーシャルとアバター"))
        assertFalse("Unexpected English category label in '$jaContentText'", jaContentText.contains(McpToolCategory.SOCIAL.label))
    }

    private fun contextForLocale(base: Context, languageTag: String): Context {
        val config = Configuration(base.resources.configuration)
        config.setLocale(Locale.forLanguageTag(languageTag))
        return base.createConfigurationContext(config)
    }
}
