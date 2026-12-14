package app.linkpoint.viewer

import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build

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
