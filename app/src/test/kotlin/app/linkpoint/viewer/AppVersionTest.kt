package app.linkpoint.viewer

import android.content.pm.PackageInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class AppVersionTest {
    @Test
    fun `null context falls back to static BuildConfig defaults`() {
        val version = AppVersion.read(null)
        assertEquals(BuildConfig.VERSION_NAME, version.versionName)
        assertEquals(BuildConfig.VERSION_CODE, version.versionCode)
    }

    @Test
    fun `fromPackageInfo returns stamped manifest version when present`() {
        val info =
            PackageInfo().apply {
                versionName = "2.0.0.105"
                @Suppress("DEPRECATION")
                versionCode = 1105
            }
        val version = AppVersion.fromPackageInfo(info, fallbackName = "2.0.0", fallbackCode = 1)
        assertEquals("2.0.0.105", version.versionName)
        assertEquals(1105, version.versionCode)
    }

    @Test
    fun `fromPackageInfo falls back when fields are missing or blank`() {
        val info =
            PackageInfo().apply {
                versionName = "   "
                @Suppress("DEPRECATION")
                versionCode = 0
            }
        val version = AppVersion.fromPackageInfo(info, fallbackName = "2.0.0", fallbackCode = 1)
        assertEquals("2.0.0", version.versionName)
        assertEquals(1, version.versionCode)
    }

    @Test
    fun `fromPackageInfo falls back when PackageInfo is null`() {
        val version = AppVersion.fromPackageInfo(null, fallbackName = "2.0.0", fallbackCode = 1)
        assertEquals("2.0.0", version.versionName)
        assertEquals(1, version.versionCode)
    }
}
