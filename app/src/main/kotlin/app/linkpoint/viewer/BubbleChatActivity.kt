package app.linkpoint.viewer

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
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
import app.linkpoint.viewer.ui.BubbleChatPanel
import app.linkpoint.viewer.ui.components.LocalHapticsEnabled
import app.linkpoint.viewer.ui.components.LocalReduceMotionPreference
import app.linkpoint.viewer.ui.components.ThemedButton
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
    private val deepLinkState = mutableStateOf<NotificationDeepLink?>(null)
    private val hostState = mutableStateOf<ViewerHost?>(null)
    private var serviceBound = false

    private val viewerServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? ViewerService.LocalBinder ?: return
            binder.resolveViewerHost()?.let { hostState.value = it }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceBound = false
        }
    }

    override fun attachBaseContext(newBase: Context) {
        val languageTag = Prefs.readAppLanguageTag(newBase)
        val wrapped = if (languageTag.isNotEmpty()) {
            AppLocaleController.wrapContext(newBase, languageTag)
        } else {
            LocalizedContextProvider.wrap(newBase)
        }
        super.attachBaseContext(wrapped)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        deepLinkState.value = NotificationDeepLink.parseFromIntent(intent)
        hostState.value = resolveApplicationHost()
        observeAppLanguageChanges()

        setContent {
            val host = hostState.value
            val deepLink = deepLinkState.value
            val appLanguageTag = if (host != null) {
                host.appLanguageTag.collectAsState().value
            } else {
                remember { Prefs.readAppLanguageTag(this@BubbleChatActivity) }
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
                CompositionLocalProvider(
                    LocalLayoutDirection provides resolvedLayoutDirection,
                ) {
                    LinkpointTheme(palette = Palettes.byKey("")) {
                        Surface(
                            modifier = Modifier
                                .fillMaxSize()
                                .systemBarsPadding()
                                .imePadding(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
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
                val paletteKey by host.palette.collectAsState()
                val layoutKey by host.layout.collectAsState()
                val hapticsEnabled by host.hapticFeedbackEnabled.collectAsState()
                val reduceMotionEnabled by host.reduceMotionEnabled.collectAsState()
                val crtEffectsEnabled by host.crtEffectsEnabled.collectAsState()
                val glassEffectsEnabled by host.glassEffectsEnabled.collectAsState()

                CompositionLocalProvider(
                    LocalHapticsEnabled provides hapticsEnabled,
                    LocalReduceMotionPreference provides reduceMotionEnabled,
                    LocalLayoutDirection provides resolvedLayoutDirection,
                ) {
                    LinkpointTheme(
                        palette = Palettes.byKey(paletteKey),
                        layout = LayoutPacks.byKey(layoutKey),
                        crtEffectsEnabled = crtEffectsEnabled,
                        glassEffectsEnabled = glassEffectsEnabled,
                    ) {
                        Surface(
                            modifier = Modifier
                                .fillMaxSize()
                                .systemBarsPadding()
                                .imePadding(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            BubbleChatPanel(
                                host = host,
                                deepLink = deepLink,
                                onOpenInFullApp = { openInMainApp(deepLink) },
                            )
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
        val bound = runCatching {
            bindService(Intent(this, ViewerService::class.java), viewerServiceConnection, 0)
        }.getOrDefault(false)
        serviceBound = bound
        if (hostState.value == null) {
            hostState.value = resolveApplicationHost()
        }
    }

    override fun onStop() {
        if (serviceBound) {
            val _ = runCatching { unbindService(viewerServiceConnection) }
            serviceBound = false
        }
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        NotificationDeepLink.parseFromIntent(intent)?.let { deepLinkState.value = it }
    }

    private fun resolveApplicationHost(): ViewerHost? = (application as? LinkpointApp)?.let { app ->
        runCatching { app.host }.getOrNull()
    }

    private fun openInMainApp(deepLink: NotificationDeepLink?) {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        deepLink?.applyToIntent(launchIntent)
        startActivity(launchIntent)
    }
}
