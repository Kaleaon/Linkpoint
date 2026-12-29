package app.linkpoint.wear.ui

import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.linkpoint.core.wear.WearCommand
import app.linkpoint.wear.data.WearCommandSender
import app.linkpoint.wear.data.WearPresenceStore
import app.linkpoint.wear.locale.WearLocaleHelper

/**
 * Main Wear OS companion launcher activity hosting [WearCompanionScreen].
 */
class WearMainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(WearLocaleHelper.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialSnapshot = WearPresenceStore.read(this)
        val initialLanguageTag = initialSnapshot.appLanguageTag
        WearLocaleHelper.applySyncedLocale(this, initialLanguageTag)
        WearPresenceStore.hydrateFromDataClient(this)
        WearCommandSender.sendAsync(this, WearCommand.RequestSync) { }

        val initialDestination = intent?.getStringExtra(EXTRA_DESTINATION)
            ?.let { raw -> runCatching { WearDestination.valueOf(raw) }.getOrNull() }
            ?: WearDestination.OVERVIEW

        setContent {
            val snapshot by WearPresenceStore.snapshot.collectAsStateWithLifecycle()
            val unreadIms by WearPresenceStore.unreadIms.collectAsStateWithLifecycle()
            val nearbyRadar by WearPresenceStore.nearbyRadar.collectAsStateWithLifecycle()
            val routines by WearPresenceStore.routines.collectAsStateWithLifecycle()
            val cameraStatus by WearPresenceStore.cameraStatus.collectAsStateWithLifecycle()
            LaunchedEffect(snapshot.appLanguageTag) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
                    snapshot.appLanguageTag != initialLanguageTag
                ) {
                    recreate()
                }
            }
            WearCompanionScreen(
                snapshot = snapshot,
                unreadIms = unreadIms,
                nearbyRadar = nearbyRadar,
                routines = routines,
                cameraStatus = cameraStatus,
                initialDestination = initialDestination,
                onCommand = { command -> WearCommandSender.send(this, command) },
            )
        }
    }

    companion object {
        const val EXTRA_DESTINATION = "app.linkpoint.wear.extra.DESTINATION"
    }
}
