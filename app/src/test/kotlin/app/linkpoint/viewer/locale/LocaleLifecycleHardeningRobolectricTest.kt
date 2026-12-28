package app.linkpoint.viewer.locale

import android.Manifest
import android.app.LocaleManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.mcp.McpApprovalChoice
import app.linkpoint.core.mcp.McpExecutionResult
import app.linkpoint.core.mcp.McpSessionBridge
import app.linkpoint.core.mcp.McpToolPermission
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.LocaleRefreshCoordinator
import app.linkpoint.viewer.NotificationIdAllocator
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.notifications.EventReminderBootReceiver
import app.linkpoint.viewer.voice.AndroidPipeVoiceCaptionRecognizer
import app.linkpoint.viewer.voice.VoiceCaptionPcmRingBuffer
import app.linkpoint.viewer.voice.VoiceCaptionRecognizerCallback
import app.linkpoint.viewer.voice.VoiceCaptionRecognizerClient
import app.linkpoint.viewer.voice.VoiceLiveCaptionController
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class LocaleLifecycleHardeningRobolectricTest {

    private lateinit var app: TestLinkpointApp
    private lateinit var prefs: Prefs
    private lateinit var previousDefaultLocale: Locale

    private class FakeMcpBridge : McpSessionBridge {
        override suspend fun executeTool(
            toolName: String,
            arguments: JsonObject,
        ): McpExecutionResult = McpExecutionResult(text = "{\"ok\":true}")

        override suspend fun readResource(uri: String): McpExecutionResult = McpExecutionResult(text = "{\"uri\":\"$uri\"}")

        override fun onKillSwitchTriggered() = Unit
    }

    @Before
    fun setUp() {
        previousDefaultLocale = Locale.getDefault()
        app = ApplicationProvider.getApplicationContext()
        prefs = Prefs(app)
        LocaleRefreshCoordinator.refreshObserverForTest = null
        AppLocaleController.clearPendingConfigRefreshForTest()
    }

    @After
    fun tearDown() {
        LocaleRefreshCoordinator.refreshObserverForTest = null
        AppLocaleController.clearPendingConfigRefreshForTest()
        Locale.setDefault(previousDefaultLocale)
    }

    private fun withSdkInt(
        sdkInt: Int,
        block: () -> Unit,
    ) {
        val original = Build.VERSION.SDK_INT
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdkInt)
        try {
            block()
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", original)
        }
    }

    @Test
    fun api33OnCreateMigratesStoredTagBeforeViewerHostInitAndHostRemainsIdempotent() {
        val localeManager = app.getSystemService(LocaleManager::class.java)
        localeManager.applicationLocales = LocaleList.getEmptyLocaleList()
        prefs.appLocaleMigratedToPlatform = false
        prefs.appLanguageTag = "ja"

        assertNull("ViewerHost must start uninitialized", app.hostOrNull)

        app.onCreate()

        assertNull(
            "LinkpointApp.onCreate() must reconcile locale without initializing ViewerHost",
            app.hostOrNull,
        )
        assertTrue(
            "LinkpointApp.onCreate() must set appLocaleMigratedToPlatform sentinel on API 33+",
            prefs.appLocaleMigratedToPlatform,
        )
        assertEquals("ja", localeManager.applicationLocales.toLanguageTags())
        assertEquals("ja", app.lastObservedLocaleTag)

        // Lazy ViewerHost initialization reads the already reconciled tag idempotently.
        val host = app.host
        assertEquals("ja", host.appLanguageTag.value)
        assertEquals("ja", localeManager.applicationLocales.toLanguageTags())
        assertTrue(prefs.appLocaleMigratedToPlatform)
    }

    @Test
    fun api26To32OnCreateSetsDefaultLocaleAndLastObservedTagWithoutInitializingHost() {
        withSdkInt(Build.VERSION_CODES.S) {
            Locale.setDefault(Locale.US)
            prefs.appLanguageTag = "fr"

            assertNull("ViewerHost must start uninitialized", app.hostOrNull)

            app.onCreate()

            assertNull(
                "LinkpointApp.onCreate() must not initialize ViewerHost on API 26-32",
                app.hostOrNull,
            )
            assertEquals("fr", Locale.getDefault().language)
            assertEquals("fr", app.lastObservedLocaleTag)
        }
    }

    @Test
    fun refreshCoordinatorForwardsTargetContextToMcpNotificationsPresenceConfigAndParcelAudio() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val localeManager = app.getSystemService(LocaleManager::class.java)
        localeManager.applicationLocales = LocaleList.forLanguageTags("en")

        val host = app.host
        val nm = app.getSystemService(NotificationManager::class.java)!!
        host.mcpPolicy.setPermission("send_local_chat", McpToolPermission.ASK)

        val pendingCall = async {
            host.mcpPolicy.authorizeAndExecuteTool(
                clientName = "Test Agent",
                toolName = "send_local_chat",
                arguments = buildJsonObject { put("message", JsonPrimitive("hello")) },
                bridge = FakeMcpBridge(),
            )
        }

        try {
            val pendingList = withTimeout(5_000L) {
                host.mcpPolicy.pendingApprovals.first { it.isNotEmpty() }
            }
            host.mcpApprovalNotifications.reconcile(
                pending = pendingList,
                inForeground = false,
                inPip = false,
                doNotDisturb = false,
                enabled = true,
            )

            val enTitle = app.getString(R.string.settings_mcp_hud_agent_action_request)
            val enNotification = shadowOf(nm).getNotification(NotificationIdAllocator.MCP_APPROVAL_NOTIFICATION_ID)
            assertNotNull(enNotification)
            assertEquals(enTitle, enNotification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())

            // Keep one presence message customized and leave the rest at localized defaults.
            prefs.awayMessage = "Custom away note"
            prefs.busyMessage = ""
            prefs.autoResponseMessage = ""
            prefs.autoResponseNonFriendsMessage = ""
            prefs.autoResponseMutedMessage = ""

            // Create a Japanese target context while host.app itself remains in English (IMMEDIATE_WITH_TARGET_CONTEXT).
            val jaTargetContext = AppLocaleController.createTargetLocaleContext(app, "ja")
            val jaExpectedMcpTitle = jaTargetContext.getString(R.string.settings_mcp_hud_agent_action_request)
            assertNotEquals(enTitle, jaExpectedMcpTitle)

            LocaleRefreshCoordinator.refresh(jaTargetContext)

            // 1. MCP approval notification updated using jaTargetContext (not stale host.app).
            val refreshedMcp = shadowOf(nm).getNotification(NotificationIdAllocator.MCP_APPROVAL_NOTIFICATION_ID)
            assertNotNull(refreshedMcp)
            assertEquals(
                jaExpectedMcpTitle,
                refreshedMcp.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            )
            assertEquals(
                jaTargetContext.getString(R.string.settings_mcp_hud_approve),
                refreshedMcp.actions?.getOrNull(0)?.title?.toString(),
            )
            assertTrue(
                "Refreshed MCP notification must keep FLAG_ONLY_ALERT_ONCE",
                (refreshedMcp.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0,
            )

            // 2. Presence config updated defaults from jaTargetContext while keeping custom away message.
            val presenceConfig = host.session.presenceConfig.value
            assertEquals("Custom away note", presenceConfig.awayMessage)
            assertEquals(
                jaTargetContext.getString(R.string.social_presence_default_busy_message),
                presenceConfig.busyMessage,
            )
            assertEquals(
                jaTargetContext.getString(R.string.social_presence_default_auto_response_message),
                presenceConfig.autoResponseMessage,
            )
            assertEquals(
                jaTargetContext.getString(R.string.social_presence_default_auto_response_non_friends_message),
                presenceConfig.autoResponseNonFriendsMessage,
            )
            assertEquals(
                jaTargetContext.getString(R.string.social_presence_default_auto_response_muted_message),
                presenceConfig.autoResponseMutedMessage,
            )

            // 3. Parcel audio fallback title resolves from jaTargetContext instead of stale host.app.
            assertEquals(
                jaTargetContext.getString(R.string.media_default_title),
                host.parcelAudio.resolveFallbackTitle(jaTargetContext),
            )
            assertNotEquals(
                app.getString(R.string.media_default_title),
                host.parcelAudio.resolveFallbackTitle(jaTargetContext),
            )
        } finally {
            host.mcpPolicy.pendingApprovals.value.forEach { pending ->
                val _ = host.mcpPolicy.resolveApproval(pending.id, McpApprovalChoice.DENY)
            }
            val _ = runCatching { pendingCall.await() }
        }
    }

    @Test
    fun voiceLiveCaptionControllerRefreshLocaleUsesTargetContextLanguageTag() {
        val localeManager = app.getSystemService(LocaleManager::class.java)
        localeManager.applicationLocales = LocaleList.forLanguageTags("en")

        val capturedLanguageTags = mutableListOf<String?>()
        val fakeRecognizer = object : VoiceCaptionRecognizerClient {
            override fun start(ringBuffer: VoiceCaptionPcmRingBuffer, callback: VoiceCaptionRecognizerCallback) {
                capturedLanguageTags += null
            }

            override fun start(
                ringBuffer: VoiceCaptionPcmRingBuffer,
                callback: VoiceCaptionRecognizerCallback,
                languageTagOverride: String?,
            ) {
                capturedLanguageTags += languageTagOverride
            }

            override fun stop() = Unit
            override fun release() = Unit
        }

        val controller = VoiceLiveCaptionController(
            isSupportedProvider = { true },
            recognizerClient = fakeRecognizer,
            setAudioTap = { _, _ -> },
            resolveSpeakerName = { null },
            initialEnabled = true,
        )
        controller.onVoiceSessionStateChanged(VoiceSessionState.CONNECTED)
        assertEquals(listOf<String?>(null), capturedLanguageTags)

        val jaTargetContext = AppLocaleController.createTargetLocaleContext(app, "ja")
        assertEquals("ja", AndroidPipeVoiceCaptionRecognizer.resolveLanguageTagForRefresh(jaTargetContext))

        controller.refreshLocale(jaTargetContext)
        assertEquals(listOf(null, "ja"), capturedLanguageTags)
    }

    @Test
    fun manifestDeclaresEnabledLocalePackageReplacedReceiverAndKeepsEventReminderBootReceiverDisabled() {
        val pm = app.packageManager

        val localeReceiverComponent = ComponentName(app, LocalePackageReplacedReceiver::class.java)
        val localeReceiverInfo = pm.getReceiverInfo(localeReceiverComponent, PackageManager.MATCH_DISABLED_COMPONENTS)
        assertTrue("LocalePackageReplacedReceiver must be enabled", localeReceiverInfo.enabled)
        assertFalse("LocalePackageReplacedReceiver must not be exported", localeReceiverInfo.exported)

        val replaceIntent = Intent(Intent.ACTION_MY_PACKAGE_REPLACED).setPackage(app.packageName)
        val resolvedReceivers = pm.queryBroadcastReceivers(replaceIntent, 0)
        assertTrue(
            "MY_PACKAGE_REPLACED must resolve to LocalePackageReplacedReceiver",
            resolvedReceivers.any { it.activityInfo.name == LocalePackageReplacedReceiver::class.java.name },
        )

        val bootReceiverComponent = ComponentName(app, EventReminderBootReceiver::class.java)
        val bootReceiverInfo = pm.getReceiverInfo(bootReceiverComponent, PackageManager.MATCH_DISABLED_COMPONENTS)
        assertFalse("EventReminderBootReceiver must remain disabled by default", bootReceiverInfo.enabled)
    }

    @Test
    fun localePackageReplacedReceiverRefreshesOnMyPackageReplacedWithoutInitializingHost() {
        val localeManager = app.getSystemService(LocaleManager::class.java)
        localeManager.applicationLocales = LocaleList.forLanguageTags("ja")

        val observedTags = mutableListOf<String>()
        LocaleRefreshCoordinator.refreshObserverForTest = { ctx ->
            observedTags += AppLocaleController.activeLocaleTag(ctx)
        }

        val receiver = LocalePackageReplacedReceiver()

        // Unrelated and null intents are ignored.
        receiver.onReceive(app, null)
        receiver.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(observedTags.isEmpty())
        assertNull(app.hostOrNull)

        // MY_PACKAGE_REPLACED triggers refresh with active locale without initializing ViewerHost.
        receiver.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertEquals(listOf("ja"), observedTags)
        assertNull(
            "LocalePackageReplacedReceiver must not initialize ViewerHost",
            app.hostOrNull,
        )

        // Exceptions thrown during refresh are caught cleanly.
        LocaleRefreshCoordinator.refreshObserverForTest = {
            error("simulated refresh failure")
        }
        receiver.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertNull(app.hostOrNull)
    }

    @Test
    fun localePackageReplacedReceiverWrapsContextWithStoredLocaleOnApi26To32() {
        withSdkInt(Build.VERSION_CODES.S) {
            prefs.appLanguageTag = "de"

            val observedConfigLanguages = mutableListOf<String>()
            LocaleRefreshCoordinator.refreshObserverForTest = { ctx ->
                observedConfigLanguages += ctx.resources.configuration.locales[0].language
            }

            LocalePackageReplacedReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))

            assertEquals(listOf("de"), observedConfigLanguages)
            assertNull(
                "LocalePackageReplacedReceiver must not initialize ViewerHost on API 26-32",
                app.hostOrNull,
            )
        }
    }
}
