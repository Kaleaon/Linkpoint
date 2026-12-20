package app.linkpoint.viewer.locale

import android.Manifest
import android.app.LocaleManager
import android.app.Notification
import android.app.NotificationManager
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.mcp.McpPendingApproval
import app.linkpoint.core.mcp.McpToolCategory
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.viewer.AndroidBackgroundNotificationPoster
import app.linkpoint.viewer.AndroidMcpApprovalNotificationPoster
import app.linkpoint.viewer.BackgroundNotificationChannelConfig
import app.linkpoint.viewer.LocaleRefreshCoordinator
import app.linkpoint.viewer.McpApprovalNotificationController
import app.linkpoint.viewer.NotificationIdAllocator
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.ui.SharedMediaWebViewCanvas
import app.linkpoint.viewer.ui.SlurlWebView
import app.linkpoint.viewer.voice.VoiceCallNotifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class WebViewLocaleGuardAndNotificationRefreshRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: TestLinkpointApp
    private lateinit var originalDefaultLocale: Locale

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        originalDefaultLocale = Locale.getDefault()
        WebViewLocaleGuard.resetForTest()
        VoiceCallNotifications.clearTrackedNotificationsForTest()
        LocaleRefreshCoordinator.refreshObserverForTest = null
        Prefs(app).appLanguageTag = ""
        val lm = app.getSystemService(LocaleManager::class.java)
        lm?.applicationLocales = LocaleList.getEmptyLocaleList()
        applyAppConfigLocale("en")
    }

    @After
    fun tearDown() {
        WebViewLocaleGuard.resetForTest()
        VoiceCallNotifications.clearTrackedNotificationsForTest()
        LocaleRefreshCoordinator.refreshObserverForTest = null
        Prefs(app).appLanguageTag = ""
        val lm = app.getSystemService(LocaleManager::class.java)
        lm?.applicationLocales = LocaleList.getEmptyLocaleList()
        Locale.setDefault(originalDefaultLocale)
    }

    private fun applyAppConfigLocale(tag: String) {
        val locale = Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        val config = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList(locale))
            setLayoutDirection(locale)
        }
        @Suppress("DEPRECATION")
        app.resources.updateConfiguration(config, app.resources.displayMetrics)
        app.onConfigurationChanged(config)
    }

    private fun findWebView(view: android.view.View): WebView? {
        if (view is WebView) return view
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findWebView(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    @Test
    fun firstWebViewInitOnApi29To32RestoresAppLocaleInResourcesAndDefaultLocale() {
        for (apiLevel in Build.VERSION_CODES.Q..Build.VERSION_CODES.S_V2) {
            WebViewLocaleGuard.resetForTest()
            val activity = composeRule.activity
            val english = Locale.forLanguageTag("en")

            val sentinel = WebViewLocaleGuard.createWebViewInternal(
                context = activity,
                sdkInt = apiLevel,
                storedTagProvider = { "ja" },
                webViewFactory = { ctx ->
                    // Simulate Chromium first-init resetting host Resources and Locale.getDefault()
                    Locale.setDefault(english)
                    val resetConfig = Configuration(ctx.resources.configuration).apply {
                        setLocales(LocaleList(english))
                    }
                    @Suppress("DEPRECATION")
                    ctx.resources.updateConfiguration(resetConfig, ctx.resources.displayMetrics)
                    "webview-$apiLevel"
                },
            )

            assertEquals("webview-$apiLevel", sentinel)
            assertEquals(
                "API $apiLevel must restore Locale.getDefault() to Japanese",
                "ja",
                Locale.getDefault().language,
            )
            assertEquals(
                "API $apiLevel must restore activity Resources locale to Japanese",
                "ja",
                activity.resources.configuration.locales[0].language,
            )
            assertEquals(
                "API $apiLevel must restore application Resources locale to Japanese",
                "ja",
                app.resources.configuration.locales[0].language,
            )

            // Subsequent WebView creation after first init should not reapply again
            Locale.setDefault(english)
            val _ = WebViewLocaleGuard.createWebViewInternal(
                context = activity,
                sdkInt = apiLevel,
                storedTagProvider = { "ja" },
                webViewFactory = { "second-$apiLevel" },
            )
            assertEquals(
                "Subsequent WebView creation after first init should not override Locale again",
                "en",
                Locale.getDefault().language,
            )
        }
    }

    @Test
    fun webViewLocaleGuardDoesNotOverrideOnApi33OrWhenSystemDefaultIsActive() {
        val activity = composeRule.activity
        val english = Locale.forLanguageTag("en")
        Locale.setDefault(english)

        val _ = WebViewLocaleGuard.createWebViewInternal(
            context = activity,
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            storedTagProvider = { "ja" },
            webViewFactory = { "api33-wv" },
        )
        assertEquals("API 33+ must leave Locale untouched", "en", Locale.getDefault().language)

        WebViewLocaleGuard.resetForTest()
        val _ = WebViewLocaleGuard.createWebViewInternal(
            context = activity,
            sdkInt = Build.VERSION_CODES.S,
            storedTagProvider = { "" },
            webViewFactory = { "system-default-wv" },
        )
        assertEquals("System default must leave Locale untouched", "en", Locale.getDefault().language)
    }

    @Test
    fun acceptLanguageHeadersPreferActiveAppLocaleAndFallbackToSystemLocale() {
        val explicitJa = WebViewLocaleGuard.acceptLanguageHeadersInternal(
            explicitLanguageTag = "ja",
            hasExplicitAppLocale = false,
            activeLocaleTagProvider = { "en-US" },
            systemLocaleProvider = { Locale.forLanguageTag("de-DE") },
        )
        assertEquals(mapOf("Accept-Language" to "ja"), explicitJa)

        val activePtBr = WebViewLocaleGuard.acceptLanguageHeadersInternal(
            explicitLanguageTag = null,
            hasExplicitAppLocale = true,
            activeLocaleTagProvider = { "pt-BR" },
            systemLocaleProvider = { Locale.forLanguageTag("en-GB") },
        )
        assertEquals(mapOf("Accept-Language" to "pt-BR"), activePtBr)

        val systemFallback = WebViewLocaleGuard.acceptLanguageHeadersInternal(
            explicitLanguageTag = null,
            hasExplicitAppLocale = false,
            activeLocaleTagProvider = { "fr" },
            systemLocaleProvider = { Locale.forLanguageTag("de-DE") },
        )
        assertEquals(mapOf("Accept-Language" to "de-DE"), systemFallback)

        val undFallback = WebViewLocaleGuard.acceptLanguageHeadersInternal(
            explicitLanguageTag = "und",
            hasExplicitAppLocale = true,
            activeLocaleTagProvider = { "und" },
            systemLocaleProvider = { Locale.forLanguageTag("es-ES") },
        )
        assertEquals(mapOf("Accept-Language" to "es-ES"), undFallback)
    }

    @Test
    fun slurlWebViewSendsAcceptLanguageAndReloadsWhenAppLanguageChanges() {
        var languageTag by mutableStateOf("ja")
        val targetUrl = "https://viewer-splash.secondlife.com/"

        composeRule.setContent {
            MaterialTheme {
                SlurlWebView(
                    url = targetUrl,
                    reloadKey = "locale-reload-test",
                    appLanguageTag = languageTag,
                    onSlurlSelected = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        composeRule.waitForIdle()

        val initialWebView = findWebView(composeRule.activity.window.decorView)
        assertNotNull("Expected SlurlWebView to mount a WebView", initialWebView)
        val initialShadow = shadowOf(initialWebView)
        assertEquals(targetUrl, initialShadow.lastLoadedUrl)
        assertEquals("ja", initialShadow.lastAdditionalHttpHeaders?.get("Accept-Language"))

        languageTag = "fr"
        composeRule.waitForIdle()

        val reloadedWebView = findWebView(composeRule.activity.window.decorView)
        assertNotNull("Expected SlurlWebView to mount a WebView after language switch", reloadedWebView)
        val reloadedShadow = shadowOf(reloadedWebView)
        assertEquals(targetUrl, reloadedShadow.lastLoadedUrl)
        assertEquals("fr", reloadedShadow.lastAdditionalHttpHeaders?.get("Accept-Language"))
    }

    @Test
    fun sharedMediaWebViewCanvasSendsAcceptLanguageAndReloadsWhenAppLanguageChanges() {
        var languageTag by mutableStateOf("ja")
        val targetUrl = "https://example.org/shared-media"
        val createdWebViews = mutableListOf<WebView>()

        composeRule.setContent {
            MaterialTheme {
                SharedMediaWebViewCanvas(
                    url = targetUrl,
                    isMuted = false,
                    gridCacheKey = "sl-main",
                    generation = 0,
                    webViewStorage = null,
                    appLanguageTag = languageTag,
                    onWebViewReady = { createdWebViews += it },
                    onPageTitleChanged = {},
                    onNavStateChanged = { _, _, _ -> },
                    onInterceptNavigation = { false },
                    onError = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, createdWebViews.size)
        val firstShadow = shadowOf(createdWebViews.first())
        assertEquals(targetUrl, firstShadow.lastLoadedUrl)
        assertEquals("ja", firstShadow.lastAdditionalHttpHeaders?.get("Accept-Language"))

        languageTag = "de"
        composeRule.waitForIdle()

        assertEquals(2, createdWebViews.size)
        val secondShadow = shadowOf(createdWebViews.last())
        assertEquals(targetUrl, secondShadow.lastLoadedUrl)
        assertEquals("de", secondShadow.lastAdditionalHttpHeaders?.get("Accept-Language"))
    }

    @Test
    fun voiceCallNotificationsRefreshSilentlyOnLocaleChangeAndStopAfterDismissal() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(NotificationManager::class.java)!!
        val incomingCall = IncomingVoiceCall(
            callId = "call-incoming-1",
            sessionId = UUID.randomUUID(),
            callerName = "Maya Resident",
            sessionName = "",
            isGroupCall = false,
        )
        val missedCall = IncomingVoiceCall(
            callId = "call-missed-1",
            sessionId = UUID.randomUUID(),
            callerName = "Alex Resident",
            sessionName = "",
            isGroupCall = false,
        )
        val missedId = VoiceCallNotifications.missedCallNotificationId(missedCall.sessionId.toString())

        assertTrue(VoiceCallNotifications.showIncomingCall(app, incomingCall))
        assertTrue(VoiceCallNotifications.showMissedCall(app, missedCall))

        val enIncoming = shadowOf(nm).getNotification(VoiceCallNotifications.NOTIFICATION_ID_INCOMING_CALL)
        val enMissed = shadowOf(nm).getNotification(missedId)
        assertNotNull(enIncoming)
        assertNotNull(enMissed)
        assertEquals(
            app.getString(R.string.voice_incoming_call_title),
            enIncoming.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )
        assertEquals(
            app.getString(R.string.voice_missed_call_title),
            enMissed.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )

        // Switch locale to Japanese and refresh via LocaleRefreshCoordinator
        val lm = app.getSystemService(LocaleManager::class.java)!!
        lm.applicationLocales = LocaleList.forLanguageTags("ja")
        Prefs(app).appLanguageTag = "ja"
        applyAppConfigLocale("ja")

        LocaleRefreshCoordinator.refresh(app)

        val jaContext = AppLocaleController.createLocalizedContext(app, "ja")
        val jaIncoming = shadowOf(nm).getNotification(VoiceCallNotifications.NOTIFICATION_ID_INCOMING_CALL)
        val jaMissed = shadowOf(nm).getNotification(missedId)
        assertNotNull(jaIncoming)
        assertNotNull(jaMissed)

        assertEquals(
            jaContext.getString(R.string.voice_incoming_call_title),
            jaIncoming.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )
        assertTrue(
            "Refreshed incoming call notification must set FLAG_ONLY_ALERT_ONCE",
            (jaIncoming.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0,
        )
        assertEquals(
            "Refreshed incoming call notification must not re-add FLAG_INSISTENT",
            0,
            jaIncoming.flags and Notification.FLAG_INSISTENT,
        )
        assertEquals(
            jaContext.getString(R.string.social_voice_call_accept),
            jaIncoming.actions?.getOrNull(0)?.title?.toString(),
        )
        assertEquals(
            jaContext.getString(R.string.social_voice_call_decline),
            jaIncoming.actions?.getOrNull(1)?.title?.toString(),
        )

        assertEquals(
            jaContext.getString(R.string.voice_missed_call_title),
            jaMissed.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )
        assertTrue(
            "Refreshed missed call notification must set FLAG_ONLY_ALERT_ONCE",
            (jaMissed.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0,
        )
        assertEquals(
            jaContext.getString(R.string.voice_action_call_back),
            jaMissed.actions?.getOrNull(0)?.title?.toString(),
        )

        // Dismiss both notifications and verify LocaleRefreshCoordinator does not re-post them
        VoiceCallNotifications.dismissIncomingCall(app)
        VoiceCallNotifications.dismissMissedCall(app, missedCall.sessionId.toString())
        assertNull(shadowOf(nm).getNotification(VoiceCallNotifications.NOTIFICATION_ID_INCOMING_CALL))
        assertNull(shadowOf(nm).getNotification(missedId))

        LocaleRefreshCoordinator.refresh(app)

        assertNull(
            "Dismissed incoming call notification must not be re-posted on locale refresh",
            shadowOf(nm).getNotification(VoiceCallNotifications.NOTIFICATION_ID_INCOMING_CALL),
        )
        assertNull(
            "Dismissed missed call notification must not be re-posted on locale refresh",
            shadowOf(nm).getNotification(missedId),
        )
    }

    @Test
    fun mcpApprovalNotificationRefreshesSilentlyOnLocaleChangeAndDoesNotRepostAfterResolution() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(NotificationManager::class.java)!!
        val bgPoster = AndroidBackgroundNotificationPoster(
            context = app,
            channelConfigProvider = { BackgroundNotificationChannelConfig() },
        )
        bgPoster.ensureChannelsRegistered()
        val poster = AndroidMcpApprovalNotificationPoster(
            context = app,
            ensureChannels = { bgPoster.ensureChannelsRegistered() },
        )

        val pending = McpPendingApproval(
            id = "req-locale-1",
            clientName = "Test Agent",
            toolName = "send_local_chat",
            toolTitle = "Send Local Chat",
            category = McpToolCategory.SOCIAL,
            argumentsSummary = "message=\"hello\"",
            createdAtMs = 1_000L,
            expiresAtMs = 60_000L,
            canApproveForSession = true,
            extensionsUsed = 0,
            maxExtensions = 3,
        )
        val pendingFlow = MutableStateFlow(listOf(pending))
        val inForegroundFlow = MutableStateFlow(false)
        val inPipFlow = MutableStateFlow(false)
        val controller = McpApprovalNotificationController(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            pendingApprovals = pendingFlow,
            appInForeground = inForegroundFlow,
            isInPictureInPictureMode = inPipFlow,
            poster = poster,
            clock = { 10_000L },
        )

        controller.reconcile(
            pending = pendingFlow.value,
            inForeground = false,
            inPip = false,
        )

        val enNotification = shadowOf(nm).getNotification(NotificationIdAllocator.MCP_APPROVAL_NOTIFICATION_ID)
        assertNotNull(enNotification)
        assertEquals(
            app.getString(R.string.settings_mcp_hud_agent_action_request),
            enNotification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )
        assertEquals(
            app.getString(R.string.settings_mcp_hud_approve),
            enNotification.actions?.getOrNull(0)?.title?.toString(),
        )

        // Switch locale to Japanese and refresh active notification
        val lm = app.getSystemService(LocaleManager::class.java)!!
        lm.applicationLocales = LocaleList.forLanguageTags("ja")
        Prefs(app).appLanguageTag = "ja"
        applyAppConfigLocale("ja")

        controller.refreshActiveNotification()

        val jaContext = AppLocaleController.createLocalizedContext(app, "ja")
        val jaNotification = shadowOf(nm).getNotification(NotificationIdAllocator.MCP_APPROVAL_NOTIFICATION_ID)
        assertNotNull(jaNotification)
        assertEquals(
            jaContext.getString(R.string.settings_mcp_hud_agent_action_request),
            jaNotification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )
        assertEquals(
            jaContext.getString(R.string.settings_mcp_hud_approve),
            jaNotification.actions?.getOrNull(0)?.title?.toString(),
        )
        assertEquals(
            jaContext.getString(R.string.settings_mcp_hud_deny),
            jaNotification.actions?.getOrNull(1)?.title?.toString(),
        )
        assertTrue(
            "Refreshed MCP approval notification must set FLAG_ONLY_ALERT_ONCE",
            (jaNotification.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0,
        )

        // Resolve the approval and ensure refreshActiveNotification() does not re-post
        pendingFlow.value = emptyList()
        controller.reconcile(
            pending = emptyList(),
            inForeground = false,
            inPip = false,
        )
        assertNull(shadowOf(nm).getNotification(NotificationIdAllocator.MCP_APPROVAL_NOTIFICATION_ID))

        controller.refreshActiveNotification()
        assertNull(
            "Resolved MCP approval notification must not be re-posted on locale refresh",
            shadowOf(nm).getNotification(NotificationIdAllocator.MCP_APPROVAL_NOTIFICATION_ID),
        )
    }

    @Test
    fun localeRefreshCoordinatorInvokesMcpApprovalNotificationHook() {
        var mcpRefreshed = false
        var voiceRefreshed = false
        LocaleRefreshCoordinator.refreshInternal(
            refreshBackgroundNotifications = {},
            refreshVoiceCallNotifications = { voiceRefreshed = true },
            refreshMcpApprovalNotifications = { mcpRefreshed = true },
            refreshViewerService = {},
            refreshLocalGridService = {},
            refreshMcpBridgeService = {},
            refreshPresenceWidget = {},
            refreshQuickSettingsTiles = {},
        )
        assertTrue(voiceRefreshed)
        assertTrue(mcpRefreshed)
    }
}
