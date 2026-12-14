package app.linkpoint.viewer.update

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File

/**
 * Hands a downloaded APK to the system package installer through the app's
 * existing FileProvider (authority `<packageName>.files`, the same one the
 * bug-report share flow uses). All published builds share one signing key,
 * so the system installer offers an in-place update.
 */
object UpdateInstaller {

    /**
     * Whether Android currently lets this app request package installs.
     * Since API 26 the grant is per-app; without it the installer intent is
     * refused and the user must be routed to Settings first.
     */
    fun canRequestInstall(ctx: Context): Boolean =
        ctx.packageManager.canRequestPackageInstalls()

    fun installIntent(ctx: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun launchInstall(ctx: Context, apk: File) {
        ctx.startActivity(installIntent(ctx, apk))
    }

    /** The per-app "Install unknown apps" settings screen for this package. */
    fun unknownSourcesSettingsIntent(ctx: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            "package:${ctx.packageName}".toUri(),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
