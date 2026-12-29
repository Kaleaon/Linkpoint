package app.linkpoint.viewer

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Surface
import android.view.View
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.viewer.ui.NavDestination

/**
 * Resolve the active [Surface] rotation (`ROTATION_0`, `ROTATION_90`, `ROTATION_180`, or
 * `ROTATION_270`) for the current window display without requiring a visual [Context] to be
 * retained by sensor/system-service consumers.
 *
 * Resolution priority:
 * 1. Attached [hostView]'s [View.getDisplay] (API 29+).
 * 2. Visual [context]'s [Context.getDisplay] on API 30+ (safely ignoring
 *    [UnsupportedOperationException] thrown by non-visual `Application` contexts).
 * 3. [DisplayManager.getDisplay] for [Display.DEFAULT_DISPLAY].
 * 4. [Surface.ROTATION_0] fallback.
 */
internal fun resolveActiveDisplayRotation(
    context: Context,
    hostView: View? = null,
): Int {
    hostView?.display?.rotation?.let { return it }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val contextRotation = runCatching { context.display.rotation }.getOrNull()
        if (contextRotation != null) return contextRotation
    }
    val displayManager = context.getSystemService(DisplayManager::class.java)
    return displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
}

internal fun PackageManager.getPackageInfoCompat(
    packageName: String,
    flags: Int = 0,
): PackageInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
} else {
    @Suppress("DEPRECATION")
    getPackageInfo(packageName, flags)
}

internal fun PackageManager.getPackageArchiveInfoCompat(
    archiveFilePath: String,
    flags: Int = 0,
): PackageInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    getPackageArchiveInfo(archiveFilePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
} else {
    @Suppress("DEPRECATION")
    getPackageArchiveInfo(archiveFilePath, flags)
}

internal fun PackageManager.queryIntentServicesCompat(
    intent: Intent,
    flags: Int = 0,
): List<ResolveInfo> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
} else {
    @Suppress("DEPRECATION")
    queryIntentServices(intent, flags)
}

/**
 * Pure, JVM-testable Picture-in-Picture eligibility and viewport lifecycle rules.
 *
 * PiP is only enabled when the resident is actively connected (or reconnecting) on [NavDestination.WORLD],
 * has opted into Picture-in-Picture in Settings, and the device supports Android PiP.
 */
object PictureInPicturePolicy {
    const val ASPECT_RATIO_NUMERATOR = 16
    const val ASPECT_RATIO_DENOMINATOR = 9
    const val ACTION_RESTORE_FULLSCREEN = "app.linkpoint.viewer.action.PIP_RESTORE_FULLSCREEN"
    const val REQ_PIP_RESTORE_FULLSCREEN = 4201

    fun isEligible(
        connectionState: ConnectionState,
        activeAppTab: String,
        settingEnabled: Boolean,
        deviceSupported: Boolean = true,
    ): Boolean {
        if (!deviceSupported || !settingEnabled) return false
        val loggedIn = connectionState == ConnectionState.CONNECTED ||
            connectionState == ConnectionState.RECONNECTING
        if (!loggedIn) return false
        return activeAppTab.equals(NavDestination.WORLD.name, ignoreCase = true)
    }

    /**
     * Determines whether the 3D World viewport should actively render frames.
     *
     * Android moves an Activity in Picture-in-Picture into the `STARTED` (paused, not `RESUMED`)
     * lifecycle state. Keeping rendering active while `isStarted && isInPictureInPictureMode`
     * prevents black/frozen frames in PiP while still stopping cleanly on `ON_STOP`.
     */
    fun shouldRenderWorldViewport(
        isActive: Boolean,
        isResumed: Boolean,
        isStarted: Boolean,
        isInPictureInPictureMode: Boolean,
    ): Boolean = isActive && (isResumed || (isStarted && isInPictureInPictureMode))
}
