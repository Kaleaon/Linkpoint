package app.linkpoint.viewer.locale

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.linkpoint.viewer.LocaleRefreshCoordinator

/**
 * Refreshes localized Android system surfaces (notification channels, Glance widgets, Quick
 * Settings tiles, and cached system labels) after an app update delivers updated translations,
 * without eagerly initializing `ViewerHost`.
 */
class LocalePackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val _ = runCatching {
            val localizedContext = AppLocaleController.wrapContext(context)
            LocaleRefreshCoordinator.refresh(localizedContext)
        }
    }
}
