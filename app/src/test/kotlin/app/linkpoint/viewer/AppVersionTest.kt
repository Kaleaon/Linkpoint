package app.linkpoint.viewer

import android.content.pm.PackageInfo
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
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
                longVersionCode = 1105L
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
                longVersionCode = 0L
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
