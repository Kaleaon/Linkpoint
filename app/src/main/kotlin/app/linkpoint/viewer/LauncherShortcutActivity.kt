package app.linkpoint.viewer

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Non-exported trampoline activity targeted by Linkpoint's static (`res/xml/shortcuts.xml`)
 * and dynamic (`LauncherShortcutPublisher`) launcher shortcuts.
 *
 * The system launcher invokes shortcuts via `LauncherApps.startShortcut`, while declaring this
 * activity `android:exported="false"` prevents third-party apps from spoofing shortcut intents
 * against exported `MainActivity`.
 */
class LauncherShortcutActivity : Activity() {
    private var launchedMainUi: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val resolvedHost = (application as? LinkpointApp)?.let { runCatching { it.host }.getOrNull() }
        if (resolvedHost == null) {
            finish()
            return
        }
        if (handleShortcutIntent(resolvedHost, intent)) {
            launchMainUi()
        }
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val resolvedHost = (application as? LinkpointApp)?.let { runCatching { it.host }.getOrNull() }
        if (resolvedHost == null) {
            finish()
            return
        }
        if (handleShortcutIntent(resolvedHost, intent)) {
            launchMainUi()
        }
        finish()
    }

    private fun handleShortcutIntent(host: ViewerHost, intent: Intent?): Boolean {
        val shortcutAction = LauncherShortcutPlanner.parseFromIntent(intent)
        LauncherShortcutPlanner.clearFromIntent(intent)
        if (shortcutAction == null) return false
        LauncherShortcutPublisher.reportUsed(applicationContext, shortcutAction)
        host.handleLauncherShortcut(shortcutAction)
        return true
    }

    private fun launchMainUi() {
        if (launchedMainUi) return
        launchedMainUi = true
        val mainIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        startActivity(mainIntent)
    }
}
