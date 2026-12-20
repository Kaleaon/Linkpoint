package app.linkpoint.viewer.diagnostics

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Bundle
import app.linkpoint.viewer.BuildConfig
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.getPackageInfoCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class AutoBugReporterManifestKeyTest {
    @Test
    fun `null context falls back to blank key`() {
        assertEquals("", AutoBugReporter.readManifestAppKey(null))
    }

    @Test
    fun `appKeyFromPackageInfo returns trimmed metadata key when present`() {
        val info =
            PackageInfo().apply {
                applicationInfo =
                    ApplicationInfo().apply {
                        metaData =
                            Bundle().apply {
                                putString(
                                    AutoBugReporter.BUG_REPORT_KEY_META_DATA,
                                    "  lp_key&<xml>\"'123  ",
                                )
                            }
                    }
            }
        assertEquals("lp_key&<xml>\"'123", AutoBugReporter.appKeyFromPackageInfo(info))
    }

    @Test
    fun `appKeyFromPackageInfo returns blank when metadata is null, missing, blank, or placeholder`() {
        assertEquals("", AutoBugReporter.appKeyFromPackageInfo(null))
        assertEquals("", AutoBugReporter.appKeyFromPackageInfo(PackageInfo()))

        val missingKeyInfo =
            PackageInfo().apply {
                applicationInfo = ApplicationInfo().apply { metaData = Bundle() }
            }
        assertEquals("", AutoBugReporter.appKeyFromPackageInfo(missingKeyInfo))

        val blankKeyInfo =
            PackageInfo().apply {
                applicationInfo =
                    ApplicationInfo().apply {
                        metaData =
                            Bundle().apply {
                                putString(AutoBugReporter.BUG_REPORT_KEY_META_DATA, "   ")
                            }
                    }
            }
        assertEquals("", AutoBugReporter.appKeyFromPackageInfo(blankKeyInfo))

        val placeholderKeyInfo =
            PackageInfo().apply {
                applicationInfo =
                    ApplicationInfo().apply {
                        metaData =
                            Bundle().apply {
                                putString(
                                    AutoBugReporter.BUG_REPORT_KEY_META_DATA,
                                    "BUG_REPORT_KEY_DEFAULT_VALUE",
                                )
                            }
                    }
            }
        assertEquals("", AutoBugReporter.appKeyFromPackageInfo(placeholderKeyInfo))
    }

    @Test
    fun `AutoBugReporter resolves key from PackageManager metadata and respects explicit override`() {
        val context = RuntimeEnvironment.getApplication()
        val packageInfo =
            context.packageManager.getPackageInfoCompat(
                context.packageName,
                PackageManager.GET_META_DATA,
            )!!
        val originalMetaData = packageInfo.applicationInfo?.metaData
        val reportsDir = Files.createTempDirectory("linkpoint-manifest-key-test").toFile()
        try {
            val prefs = Prefs(context.getSharedPreferences("manifest_key_test_prefs", 0))

            // Absent metadata -> blank key fallback.
            packageInfo.applicationInfo?.metaData = Bundle()
            Shadows.shadowOf(context.packageManager).installPackage(packageInfo)
            val withoutKey =
                AutoBugReporter(
                    context = context,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                )
            assertFalse(
                "Missing manifest metadata must leave hasConfiguredAppKey false",
                withoutKey.hasConfiguredAppKey,
            )

            // Stamped metadata -> resolved automatically via PackageManager.GET_META_DATA.
            packageInfo.applicationInfo?.metaData =
                Bundle().apply {
                    putString(AutoBugReporter.BUG_REPORT_KEY_META_DATA, "stamped-ingest-key-42")
                }
            Shadows.shadowOf(context.packageManager).installPackage(packageInfo)
            assertEquals("stamped-ingest-key-42", AutoBugReporter.readManifestAppKey(context))
            val fromManifest =
                AutoBugReporter(
                    context = context,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                )
            assertTrue(
                "Stamped manifest metadata must configure AutoBugReporter appKey",
                fromManifest.hasConfiguredAppKey,
            )

            // Explicit appKey parameter still overrides manifest metadata.
            val explicitBlank =
                AutoBugReporter(
                    context = context,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    appKey = "",
                )
            assertFalse(
                "Explicit blank appKey must override manifest metadata",
                explicitBlank.hasConfiguredAppKey,
            )
        } finally {
            packageInfo.applicationInfo?.metaData = originalMetaData
            Shadows.shadowOf(context.packageManager).installPackage(packageInfo)
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun `BuildConfig omits BUG_REPORT_KEY and keeps BUG_REPORT_ENDPOINT`() {
        val fieldNames = BuildConfig::class.java.declaredFields.map { it.name }.toSet()
        assertFalse(
            "BuildConfig must not declare BUG_REPORT_KEY so release compilation stays cacheable",
            "BUG_REPORT_KEY" in fieldNames,
        )
        assertTrue(
            "BuildConfig must still declare BUG_REPORT_ENDPOINT",
            "BUG_REPORT_ENDPOINT" in fieldNames,
        )
    }
}
