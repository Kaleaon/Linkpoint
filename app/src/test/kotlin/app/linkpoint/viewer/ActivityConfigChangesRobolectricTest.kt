package app.linkpoint.viewer

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.os.PowerManager
import android.view.Display
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ActivityConfigChangesRobolectricTest {

    @Test
    fun mainActivityHandlesDensityFontScaleKeyboardAndNavigationWithoutRecreationAndSyncsDisplay() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val powerManager = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val displayManager = app.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val defaultDisplay = requireNotNull(displayManager.getDisplay(Display.DEFAULT_DISPLAY))

        Shadows.shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
        Shadows.shadowOf(powerManager).setIsPowerSaveMode(false)
        Shadows.shadowOf(defaultDisplay).setRefreshRate(60f)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(activity.mainLooper).idle()
            assertEquals(60f, app.host.displayPowerMonitor.telemetry.value.refreshRateHz, 0.01f)
            assertFalse(app.host.displayPowerMonitor.telemetry.value.powerState.osPowerSaveMode)

            // Simulate display/power changes while moving between displays or changing device config.
            Shadows.shadowOf(defaultDisplay).setRefreshRate(120f)
            Shadows.shadowOf(powerManager).setIsPowerSaveMode(true)
            activity.window.colorMode = ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
            activity.window.setBackgroundDrawable(ColorDrawable(Color.RED))

            val updatedConfig = Configuration(activity.resources.configuration).apply {
                densityDpi = if (densityDpi == 480) 320 else 480
                fontScale = 1.3f
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
                keyboard = Configuration.KEYBOARD_QWERTY
                navigation = Configuration.NAVIGATION_DPAD
            }
            val _ = controller.configurationChange(updatedConfig)
            Shadows.shadowOf(activity.mainLooper).idle()

            assertFalse("MainActivity must not be destroyed on config change", activity.isDestroyed)
            assertFalse("MainActivity must not finish on config change", activity.isFinishing)
            assertEquals(
                "MainActivity.onConfigurationChanged must refresh displayPowerMonitor refresh rate",
                120f,
                app.host.displayPowerMonitor.telemetry.value.refreshRateHz,
                0.01f,
            )
            assertTrue(
                "MainActivity.onConfigurationChanged must refresh displayPowerMonitor OS power save state",
                app.host.displayPowerMonitor.telemetry.value.powerState.osPowerSaveMode,
            )
            assertEquals(
                "MainActivity.onConfigurationChanged must re-evaluate window colorMode for the active display",
                ActivityInfo.COLOR_MODE_DEFAULT,
                activity.window.colorMode,
            )
            assertEquals(
                "MainActivity.onConfigurationChanged must re-resolve the window background for the new uiMode",
                ContextCompat.getColor(activity, R.color.window_background),
                (activity.window.decorView.background as ColorDrawable).color,
            )
        } finally {
            val _ = controller.pause().stop().destroy()
        }
    }

    @Test
    fun bubbleChatActivityHandlesDensityFontScaleKeyboardAndNavigationWithoutRecreationAndRefreshesDisplayMonitor() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val powerManager = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val displayManager = app.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val defaultDisplay = requireNotNull(displayManager.getDisplay(Display.DEFAULT_DISPLAY))

        Shadows.shadowOf(powerManager).setIsPowerSaveMode(false)
        Shadows.shadowOf(defaultDisplay).setRefreshRate(60f)
        val _ = app.host

        val controller = Robolectric.buildActivity(BubbleChatActivity::class.java).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(activity.mainLooper).idle()
            assertEquals(60f, app.host.displayPowerMonitor.telemetry.value.refreshRateHz, 0.01f)
            assertFalse(app.host.displayPowerMonitor.telemetry.value.powerState.osPowerSaveMode)

            Shadows.shadowOf(defaultDisplay).setRefreshRate(90f)
            Shadows.shadowOf(powerManager).setIsPowerSaveMode(true)
            activity.window.setBackgroundDrawable(ColorDrawable(Color.RED))

            val updatedConfig = Configuration(activity.resources.configuration).apply {
                densityDpi = if (densityDpi == 480) 320 else 480
                fontScale = 1.25f
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
                keyboard = Configuration.KEYBOARD_QWERTY
                navigation = Configuration.NAVIGATION_DPAD
            }
            val _ = controller.configurationChange(updatedConfig)
            Shadows.shadowOf(activity.mainLooper).idle()

            assertFalse("BubbleChatActivity must not be destroyed on config change", activity.isDestroyed)
            assertFalse("BubbleChatActivity must not finish on config change", activity.isFinishing)
            assertEquals(
                "BubbleChatActivity.onConfigurationChanged must refresh displayPowerMonitor refresh rate",
                90f,
                app.host.displayPowerMonitor.telemetry.value.refreshRateHz,
                0.01f,
            )
            assertTrue(
                "BubbleChatActivity.onConfigurationChanged must refresh displayPowerMonitor OS power save state",
                app.host.displayPowerMonitor.telemetry.value.powerState.osPowerSaveMode,
            )
            assertEquals(
                "BubbleChatActivity.onConfigurationChanged must re-resolve the window background for the new uiMode",
                ContextCompat.getColor(activity, R.color.window_background),
                (activity.window.decorView.background as ColorDrawable).color,
            )
        } finally {
            val _ = controller.pause().stop().destroy()
        }
    }
}
