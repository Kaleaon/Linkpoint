package app.linkpoint.viewer

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.locale.AppLanguages
import app.linkpoint.viewer.locale.AppLocaleController
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.UiEffectsPolicy
import app.linkpoint.viewer.theme.enableTransparentEdgeToEdge
import app.linkpoint.viewer.theme.refreshWindowBackgroundForConfigChange
import app.linkpoint.viewer.ui.BubbleChatPanel
import app.linkpoint.viewer.ui.components.LocalHapticsEnabled
import app.linkpoint.viewer.ui.components.LocalReduceMotionPreference
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.safeAreaChromePadding
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * Lightweight, embeddable floating chat bubble activity for Android 11+ (API 30+).
 *
 * Binds to the running [ViewerService] and renders [BubbleChatPanel] directly against [ViewerHost]
 * so residents can read and reply to Private IM and Group Chat threads over other apps without
 * launching [MainActivity] or waking the 3D Filament surface.
 */
class BubbleChatActivity : ComponentActivity() {
    private val bubbleToken = Any()
    private val deepLinkState = mutableStateOf<NotificationDeepLink?>(null)
    private val hostState = mutableStateOf<ViewerHost?>(null)
    private var serviceBound = false
    private var isActivityStarted = false
    private var activeConversationKey: String? = null
    private var registeredHost: ViewerHost? = null
    private var screenCaptureProtectionBridge: ScreenCaptureProtectionBridge? = null
    private var screenRecordingActive = false
    private var screenCaptureHost: ViewerHost? = null

    private val viewerServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? ViewerService.LocalBinder ?: return
            binder.resolveViewerHost()?.let {
                hostState.value = it
                syncOpenBubbleConversation()
                syncScreenRecordingState()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceBound = false
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleController.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableTransparentEdgeToEdge()
        val parsedDeepLink = NotificationDeepLink.parseFromIntent(intent)
        deepLinkState.value = parsedDeepLink
        activeConversationKey = BackgroundNotificationManager.conversationKeyFor(parsedDeepLink)
        hostState.value = resolveApplicationHost()
        screenCaptureProtectionBridge = ScreenCaptureProtectionBridge(
            activity = this,
            onScreenCaptured = {
                hostState.value?.onScreenCaptured()
            },
            onScreenRecordingStateChanged = { active ->
                screenRecordingActive = active
                syncScreenRecordingState()
            },
        )
        observeAppLanguageChanges()

        setContent {
            val host = hostState.value
            val deepLink = deepLinkState.value
            val appLanguageTag = if (host != null) {
                host.appLanguageTag.collectAsState().value
            } else {
                remember { AppLocaleController.readActiveTag(this@BubbleChatActivity) }
            }
            val systemLayoutDirection = LocalLayoutDirection.current
            val resolvedLayoutDirection = remember(appLanguageTag, systemLayoutDirection) {
                if (appLanguageTag.isBlank()) {
                    systemLayoutDirection
                } else if (AppLanguages.isRtl(appLanguageTag)) {
                    LayoutDirection.Rtl
                } else {
                    LayoutDirection.Ltr
                }
            }
            if (host == null) {
                val fallbackUiEffects = remember {
                    UiEffectsPolicy.resolve(
                        crtPreference = null,
                        glassPreference = null,
                        hardwareTier = UiEffectsPolicy.detectHardwareTier(this@BubbleChatActivity),
                    )
                }
                CompositionLocalProvider(
                    LocalLayoutDirection provides resolvedLayoutDirection,
                ) {
                    LinkpointTheme(
                        palette = Palettes.byKey(""),
                        crtEffectsEnabled = fallbackUiEffects.crtEffectsEnabled,
                        glassEffectsEnabled = fallbackUiEffects.glassEffectsEnabled,
                        decorativeMotionAllowed = fallbackUiEffects.decorativeAnimationsEnabled,
                        uiEffectsState = fallbackUiEffects,
                    ) {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .safeAreaChromePadding()
                                    .imePadding()
                                    .padding(24.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = stringResource(R.string.bubble_chat_unavailable),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                ThemedButton(onClick = { openInMainApp(deepLink) }) {
                                    Text(stringResource(R.string.bubble_chat_open_in_app))
                                }
                            }
                        }
                    }
                }
            } else {
                LaunchedEffect(host) {
                    host.displayPowerMonitor.refresh()
                }
                val paletteKey by host.palette.collectAsState()
                val layoutKey by host.layout.collectAsState()
                val hapticsEnabled by host.hapticFeedbackEnabled.collectAsState()
                val reduceMotionEnabled by host.reduceMotionEnabled.collectAsState()
                val crtEffectsEnabled by host.crtEffectsEnabled.collectAsState()
                val glassEffectsEnabled by host.glassEffectsEnabled.collectAsState()
                val displayTelemetry by host.displayPowerMonitor.telemetry.collectAsState()
                val activePack = LayoutPacks.byKey(layoutKey)
                val uiEffects = remember(
                    crtEffectsEnabled,
                    glassEffectsEnabled,
                    host.prefs.hardwareTier,
                    displayTelemetry.powerState,
                    reduceMotionEnabled,
                    activePack.motionProfile,
                ) {
                    UiEffectsPolicy.resolve(
                        crtPreference = crtEffectsEnabled,
                        glassPreference = glassEffectsEnabled,
                        hardwareTier = host.prefs.hardwareTier,
                        powerState = displayTelemetry.powerState,
                        reducedMotion = reduceMotionEnabled,
                        motionProfile = activePack.motionProfile,
                    )
                }
                val largeTypeEnabled by host.largeTypeEnabled.collectAsState()

                CompositionLocalProvider(
                    LocalHapticsEnabled provides hapticsEnabled,
                    LocalReduceMotionPreference provides reduceMotionEnabled,
                    LocalLayoutDirection provides resolvedLayoutDirection,
                ) {
                    LinkpointTheme(
                        palette = Palettes.byKey(paletteKey),
                        layout = activePack,
                        crtEffectsEnabled = uiEffects.crtEffectsEnabled,
                        glassEffectsEnabled = uiEffects.glassEffectsEnabled,
                        decorativeMotionAllowed = uiEffects.decorativeAnimationsEnabled,
                        largeTypeEnabled = largeTypeEnabled,
                        uiEffectsState = uiEffects,
                    ) {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .safeAreaChromePadding()
                                    .imePadding(),
                            ) {
                                BubbleChatPanel(
                                    host = host,
                                    deepLink = deepLink,
                                    onOpenInFullApp = { openInMainApp(deepLink) },
                                    onActiveConversationChanged = { conversationKey ->
                                        activeConversationKey = conversationKey
                                        syncOpenBubbleConversation()
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun observeAppLanguageChanges() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
        lifecycleScope.launch {
            snapshotFlow { hostState.value }
                .filterNotNull()
                .distinctUntilChanged()
                .collectLatest { host ->
                    host.appLanguageTag.drop(1).collect {
                        recreate()
                    }
                }
        }
    }

    override fun onStart() {
        super.onStart()
        isActivityStarted = true
        val bound = runCatching {
            bindService(Intent(this, ViewerService::class.java), viewerServiceConnection, 0)
        }.getOrDefault(false)
        serviceBound = bound
        if (hostState.value == null) {
            hostState.value = resolveApplicationHost()
        }
        screenCaptureProtectionBridge?.register()
        syncOpenBubbleConversation()
        syncScreenRecordingState()
    }

    override fun onStop() {
        isActivityStarted = false
        screenCaptureProtectionBridge?.unregister()
        clearScreenRecordingState()
        unregisterOpenBubbleConversation()
        if (serviceBound) {
            val _ = runCatching { unbindService(viewerServiceConnection) }
            serviceBound = false
        }
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshWindowBackgroundForConfigChange()
        hostState.value?.displayPowerMonitor?.refresh()
    }

    override fun onDestroy() {
        screenCaptureProtectionBridge?.unregister()
        screenCaptureProtectionBridge = null
        clearScreenRecordingState()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        NotificationDeepLink.parseFromIntent(intent)?.let { parsed ->
            deepLinkState.value = parsed
            activeConversationKey = BackgroundNotificationManager.conversationKeyFor(parsed)
            syncOpenBubbleConversation()
        }
    }

    private fun syncOpenBubbleConversation() {
        val host = hostState.value
        val key = activeConversationKey
        if (registeredHost != null && registeredHost !== host) {
            registeredHost?.backgroundNotifications?.unregisterOpenBubbleConversation(bubbleToken)
            registeredHost = null
        }
        if (!isActivityStarted || host == null || key == null) {
            unregisterOpenBubbleConversation()
            return
        }
        host.backgroundNotifications.registerOpenBubbleConversation(bubbleToken, key)
        registeredHost = host
    }

    private fun unregisterOpenBubbleConversation() {
        registeredHost?.backgroundNotifications?.unregisterOpenBubbleConversation(bubbleToken)
        registeredHost = null
    }

    private fun syncScreenRecordingState() {
        val host = hostState.value
        if (screenCaptureHost != null && screenCaptureHost !== host) {
            screenCaptureHost?.onScreenRecordingStateChanged(bubbleToken, false)
            screenCaptureHost = null
        }
        if (!isActivityStarted) {
            clearScreenRecordingState()
            return
        }
        if (host == null) return
        host.onScreenRecordingStateChanged(bubbleToken, screenRecordingActive)
        screenCaptureHost = if (screenRecordingActive) host else null
    }

    private fun clearScreenRecordingState() {
        screenRecordingActive = false
        screenCaptureHost?.onScreenRecordingStateChanged(bubbleToken, false)
        screenCaptureHost = null
    }

    private fun resolveApplicationHost(): ViewerHost? = (application as? LinkpointApp)?.hostOrNull

    private fun openInMainApp(deepLink: NotificationDeepLink?) {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        deepLink?.applyToIntent(launchIntent)
        startActivity(launchIntent)
    }
}
