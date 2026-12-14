package app.linkpoint.viewer

import android.content.Context
import android.content.pm.PackageInfo
import androidx.core.content.pm.PackageInfoCompat

/** Resolved installed application version metadata. */
data class AppVersionInfo(
    val versionName: String,
    val versionCode: Int,
)

/**
 * Reads the installed APK's `versionName` and `versionCode` from Android's
 * [PackageInfo] so release builds can inject per-run versions into the manifest
 * without changing `BuildConfig` (preserving Gradle build and configuration caches).
 *
 * Falls back to [BuildConfig.VERSION_NAME] / [BuildConfig.VERSION_CODE] when
 * running in JVM unit tests or when package metadata is unavailable.
 */
object AppVersion {
    fun read(context: Context?): AppVersionInfo {
        if (context == null) return fallback()
        val info =
            runCatching {
                val pm = context.packageManager ?: return@runCatching null
                val pkg = context.packageName ?: return@runCatching null
                pm.getPackageInfoCompat(pkg, 0)
            }.getOrNull()
        return fromPackageInfo(info)
    }

    internal fun fromPackageInfo(
        info: PackageInfo?,
        fallbackName: String = BuildConfig.VERSION_NAME,
        fallbackCode: Int = BuildConfig.VERSION_CODE,
    ): AppVersionInfo {
        if (info == null) return AppVersionInfo(fallbackName, fallbackCode)
        val name = info.versionName?.takeIf { it.isNotBlank() } ?: fallbackName
        val code = PackageInfoCompat.getLongVersionCode(info).toInt().takeIf { it > 0 } ?: fallbackCode
        return AppVersionInfo(name, code)
    }

    private fun fallback(): AppVersionInfo = AppVersionInfo(
        versionName = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE,
    )
}
