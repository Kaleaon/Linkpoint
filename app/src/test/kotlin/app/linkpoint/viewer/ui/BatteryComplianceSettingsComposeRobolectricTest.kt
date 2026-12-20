package app.linkpoint.viewer.ui

import android.app.ActivityManager
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onChild
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class BatteryComplianceSettingsComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun openBatteryOptimizationSettingsFallsBackToPackageAppDetailsAndReportsUnavailable() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val expectedUri = Uri.fromParts("package", app.packageName, null)

        // Neither intent resolves -> safe UNAVAILABLE outcome with no activity started.
        assertEquals(
            BatterySettingsLaunchOutcome.UNAVAILABLE,
            openBatteryOptimizationSettings(app),
        )
        assertNull(shadowOf(app).nextStartedActivity)

        // Register only package-scoped ACTION_APPLICATION_DETAILS_SETTINGS -> OEM fallback launches it.
        val shadowPm = shadowOf(app.packageManager)
        val appDetailsComponent = ComponentName("com.android.settings", "com.android.settings.AppDetails")
        shadowPm.addOrUpdateActivity(
            ActivityInfo().apply {
                packageName = appDetailsComponent.packageName
                name = appDetailsComponent.className
            },
        )
        shadowPm.addIntentFilterForActivity(
            appDetailsComponent,
            IntentFilter(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataScheme("package")
            },
        )

        assertEquals(
            BatterySettingsLaunchOutcome.OPENED_APP_DETAILS_FALLBACK,
            openBatteryOptimizationSettings(app),
        )
        val fallbackLaunched = shadowOf(app).nextStartedActivity
        assertNotNull(fallbackLaunched)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, fallbackLaunched.action)
        assertEquals(expectedUri, fallbackLaunched.data)

        // Register primary ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS -> primary wins.
        val batteryListComponent = ComponentName("com.android.settings", "com.android.settings.BatteryOptList")
        shadowPm.addOrUpdateActivity(
            ActivityInfo().apply {
                packageName = batteryListComponent.packageName
                name = batteryListComponent.className
            },
        )
        shadowPm.addIntentFilterForActivity(
            batteryListComponent,
            IntentFilter(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
            },
        )

        assertEquals(
            BatterySettingsLaunchOutcome.OPENED_BATTERY_OPTIMIZATION_LIST,
            openBatteryOptimizationSettings(app),
        )
        val primaryLaunched = shadowOf(app).nextStartedActivity
        assertNotNull(primaryLaunched)
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, primaryLaunched.action)
    }

    @Test
    fun readBatteryComplianceStateReadsPowerManagerAndActivityManager() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val powerManager = app.getSystemService(PowerManager::class.java)
        val activityManager = app.getSystemService(ActivityManager::class.java)
        val usageStatsManager = app.getSystemService(UsageStatsManager::class.java)
        assertNotNull(powerManager)
        assertNotNull(activityManager)
        assertNotNull(usageStatsManager)

        shadowOf(powerManager).setIgnoringBatteryOptimizations(app.packageName, false)
        shadowOf(activityManager).setBackgroundRestricted(false)
        shadowOf(usageStatsManager).setCurrentAppStandbyBucket(UsageStatsManager.STANDBY_BUCKET_ACTIVE)
        assertEquals(BatteryComplianceState.OPTIMIZED, readBatteryComplianceState(app))

        shadowOf(usageStatsManager).setCurrentAppStandbyBucket(UsageStatsManager.STANDBY_BUCKET_RARE)
        assertEquals(BatteryComplianceState.OPTIMIZED, readBatteryComplianceState(app))

        shadowOf(usageStatsManager).setCurrentAppStandbyBucket(UsageStatsManager.STANDBY_BUCKET_RESTRICTED)
        assertEquals(BatteryComplianceState.RESTRICTED, readBatteryComplianceState(app))

        shadowOf(usageStatsManager).setCurrentAppStandbyBucket(UsageStatsManager.STANDBY_BUCKET_RESTRICTED + 5)
        assertEquals(BatteryComplianceState.RESTRICTED, readBatteryComplianceState(app))

        shadowOf(powerManager).setIgnoringBatteryOptimizations(app.packageName, true)
        assertEquals(BatteryComplianceState.UNRESTRICTED, readBatteryComplianceState(app))

        shadowOf(powerManager).setIgnoringBatteryOptimizations(app.packageName, false)
        shadowOf(usageStatsManager).setCurrentAppStandbyBucket(UsageStatsManager.STANDBY_BUCKET_ACTIVE)
        shadowOf(activityManager).setBackgroundRestricted(true)
        assertEquals(BatteryComplianceState.RESTRICTED, readBatteryComplianceState(app))

        shadowOf(powerManager).setIgnoringBatteryOptimizations(app.packageName, true)
        assertEquals(BatteryComplianceState.UNRESTRICTED, readBatteryComplianceState(app))
    }

    @Test
    fun connectionSettingsPanelReflectsRestrictedStandbyBucketAndRefreshesOnResume() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val powerManager = app.getSystemService(PowerManager::class.java)!!
        val activityManager = app.getSystemService(ActivityManager::class.java)!!
        val usageStatsManager = app.getSystemService(UsageStatsManager::class.java)!!

        // Unexempted, not background-restricted, but in STANDBY_BUCKET_RESTRICTED -> Restricted UI.
        shadowOf(powerManager).setIgnoringBatteryOptimizations(app.packageName, false)
        shadowOf(activityManager).setBackgroundRestricted(false)
        shadowOf(usageStatsManager).setCurrentAppStandbyBucket(UsageStatsManager.STANDBY_BUCKET_RESTRICTED)

        val testLifecycleOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this).apply {
                currentState = Lifecycle.State.RESUMED
            }
            override val lifecycle: Lifecycle get() = registry
        }

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides testLifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        ConnectionSettingsPanel(
                            host = host,
                            presetGroup = PaletteFamily.entries.first(),
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("settings_battery_optimization_row")
            .performScrollTo()
            .assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("settings_battery_optimization_badge", useUnmergedTree = true)
            .assertIsDisplayed()
            .onChild()
            .assertTextContains(app.getString(R.string.settings_background_battery_opt_badge_restricted))
        val _ = composeRule.onNodeWithText(
            app.getString(R.string.settings_background_battery_opt_restricted),
            substring = false,
            useUnmergedTree = true,
        ).assertExists()
        val _ = composeRule.onNodeWithText(
            app.getString(R.string.settings_connection_subtitle_battery_restricted),
            substring = true,
        ).assertExists()

        // Lift standby bucket restriction and refresh on ON_RESUME -> Optimized UI.
        shadowOf(usageStatsManager).setCurrentAppStandbyBucket(UsageStatsManager.STANDBY_BUCKET_ACTIVE)
        composeRule.runOnUiThread {
            testLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            testLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("settings_battery_optimization_badge", useUnmergedTree = true)
            .onChild()
            .assertTextContains(app.getString(R.string.settings_background_battery_opt_badge_optimized))
        val _ = composeRule.onNodeWithText(
            app.getString(R.string.settings_background_battery_opt_optimized),
            substring = false,
            useUnmergedTree = true,
        ).assertExists()
        val _ = composeRule.onNodeWithText(
            app.getString(R.string.settings_connection_subtitle_battery_optimized),
            substring = true,
        ).assertExists()
    }

    @Test
    fun connectionSettingsPanelRendersThreeStatesRefreshesOnResumeAndShowsUnavailableNotice() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val powerManager = app.getSystemService(PowerManager::class.java)!!
        val activityManager = app.getSystemService(ActivityManager::class.java)!!

        // Start in Restricted state.
        shadowOf(powerManager).setIgnoringBatteryOptimizations(app.packageName, false)
        shadowOf(activityManager).setBackgroundRestricted(true)

        val testLifecycleOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this).apply {
                currentState = Lifecycle.State.RESUMED
            }
            override val lifecycle: Lifecycle get() = registry
        }

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides testLifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        ConnectionSettingsPanel(
                            host = host,
                            presetGroup = PaletteFamily.entries.first(),
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("settings_battery_optimization_row")
            .performScrollTo()
            .assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("settings_battery_optimization_badge", useUnmergedTree = true)
            .assertIsDisplayed()
            .onChild()
            .assertTextContains(app.getString(R.string.settings_background_battery_opt_badge_restricted))
        val _ = composeRule.onNodeWithText(
            app.getString(R.string.settings_background_battery_opt_restricted),
            substring = false,
            useUnmergedTree = true,
        ).assertExists()
        val _ = composeRule.onNodeWithText(
            app.getString(R.string.settings_connection_subtitle_battery_restricted),
            substring = true,
        ).assertExists()

        // Tap battery row when no settings intent resolves -> shows fallback unavailable notice.
        val _ = composeRule.onNodeWithTag("settings_battery_optimization_row")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("settings_battery_optimization_unavailable_notice")
            .performScrollTo()
            .assertIsDisplayed()

        // Simulate user lifting restriction in OS settings and returning (ON_PAUSE -> ON_RESUME -> Optimized).
        shadowOf(activityManager).setBackgroundRestricted(false)
        composeRule.runOnUiThread {
            testLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            testLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("settings_battery_optimization_badge", useUnmergedTree = true)
            .onChild()
            .assertTextContains(app.getString(R.string.settings_background_battery_opt_badge_optimized))
        val _ = composeRule.onNodeWithText(
            app.getString(R.string.settings_background_battery_opt_optimized),
            substring = false,
            useUnmergedTree = true,
        ).assertExists()
        val _ = composeRule.onNodeWithText(
            app.getString(R.string.settings_connection_subtitle_battery_optimized),
            substring = true,
        ).assertExists()
        composeRule.onNodeWithTag("settings_battery_optimization_unavailable_notice").assertDoesNotExist()

        // Transition to Unrestricted and verify ON_RESUME refresh.
        shadowOf(powerManager).setIgnoringBatteryOptimizations(app.packageName, true)
        composeRule.runOnUiThread {
            testLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            testLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("settings_battery_optimization_badge", useUnmergedTree = true)
            .onChild()
            .assertTextContains(app.getString(R.string.settings_background_battery_opt_badge_unrestricted))
        val _ = composeRule.onNodeWithText(
            app.getString(R.string.settings_background_battery_opt_unrestricted),
            substring = false,
            useUnmergedTree = true,
        ).assertExists()
        val _ = composeRule.onNodeWithText(
            app.getString(R.string.settings_connection_subtitle_battery_unrestricted),
            substring = true,
        ).assertExists()
    }
}
