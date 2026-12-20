package app.linkpoint.viewer.theme

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewParent
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.BubbleChatActivity
import app.linkpoint.viewer.MainActivity
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class EdgeToEdgeThemeRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val darkPalette: PaletteDef = CanonicalPalettes.ALL.first { !it.light }
    private val lightPalette: PaletteDef = CanonicalPalettes.ALL.first { it.light }

    @Test
    @Config(qualifiers = "+notnight")
    fun darkPaletteUnderOsLightModeUsesDarkSystemBarsWithoutContrastScrim() {
        composeRule.activity.window.isNavigationBarContrastEnforced = true

        composeRule.setContent {
            LinkpointTheme(palette = darkPalette) {
                Text("Dark palette on light OS")
            }
        }
        composeRule.waitForIdle()

        val window = composeRule.activity.window
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        assertFalse(
            "Dark palette must render light status bar icons (isAppearanceLightStatusBars == false)",
            insetsController.isAppearanceLightStatusBars,
        )
        assertFalse(
            "Dark palette must render light navigation bar icons (isAppearanceLightNavigationBars == false)",
            insetsController.isAppearanceLightNavigationBars,
        )
        assertFalse(
            "LinkpointTheme must disable navigation bar contrast enforcement",
            window.isNavigationBarContrastEnforced,
        )
    }

    @Test
    @Config(qualifiers = "+night")
    fun lightPaletteUnderOsDarkModeUsesLightSystemBarsWithoutContrastScrim() {
        composeRule.activity.window.isNavigationBarContrastEnforced = true

        composeRule.setContent {
            LinkpointTheme(palette = lightPalette) {
                Text("Light palette on dark OS")
            }
        }
        composeRule.waitForIdle()

        val window = composeRule.activity.window
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        assertTrue(
            "Light palette must render dark status bar icons (isAppearanceLightStatusBars == true)",
            insetsController.isAppearanceLightStatusBars,
        )
        assertTrue(
            "Light palette must render dark navigation bar icons (isAppearanceLightNavigationBars == true)",
            insetsController.isAppearanceLightNavigationBars,
        )
        assertFalse(
            "LinkpointTheme must disable navigation bar contrast enforcement",
            window.isNavigationBarContrastEnforced,
        )
    }

    @Test
    @Config(qualifiers = "+notnight")
    fun runtimeUiModeToggleReconcilesBarsWithoutRecreatingMainActivity() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setPalette(darkPalette.key)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(activity.mainLooper).idle()

            val window = activity.window
            val insetsController = WindowCompat.getInsetsController(window, window.decorView)
            assertFalse(insetsController.isAppearanceLightStatusBars)
            assertFalse(insetsController.isAppearanceLightNavigationBars)
            assertFalse(window.isNavigationBarContrastEnforced)

            // Simulate OS clobbering bar appearance/contrast enforcement during a runtime dark-mode switch.
            insetsController.isAppearanceLightStatusBars = true
            insetsController.isAppearanceLightNavigationBars = true
            window.isNavigationBarContrastEnforced = true

            val nightConfig = Configuration(activity.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
            }
            val _ = controller.configurationChange(nightConfig)
            activity.window.decorView.dispatchConfigurationChanged(nightConfig)
            Shadows.shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(100))
            composeRule.waitForIdle()

            assertFalse("MainActivity must not be destroyed on uiMode toggle", activity.isDestroyed)
            assertFalse("MainActivity must not finish on uiMode toggle", activity.isFinishing)
            assertFalse(
                "Dark palette status bar icons must remain light after runtime uiMode toggle",
                insetsController.isAppearanceLightStatusBars,
            )
            assertFalse(
                "Dark palette navigation bar icons must remain light after runtime uiMode toggle",
                insetsController.isAppearanceLightNavigationBars,
            )
            assertFalse(
                "Navigation bar contrast enforcement must stay disabled after runtime uiMode toggle",
                window.isNavigationBarContrastEnforced,
            )
        } finally {
            val _ = controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "+night")
    fun runtimeUiModeToggleReconcilesBarsWithoutRecreatingBubbleChatActivity() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setPalette(lightPalette.key)

        val controller = Robolectric.buildActivity(BubbleChatActivity::class.java).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(activity.mainLooper).idle()

            val window = activity.window
            val insetsController = WindowCompat.getInsetsController(window, window.decorView)
            assertTrue(insetsController.isAppearanceLightStatusBars)
            assertTrue(insetsController.isAppearanceLightNavigationBars)
            assertFalse(window.isNavigationBarContrastEnforced)

            // Simulate OS clobbering bar appearance/contrast enforcement during a runtime light-mode switch.
            insetsController.isAppearanceLightStatusBars = false
            insetsController.isAppearanceLightNavigationBars = false
            window.isNavigationBarContrastEnforced = true

            val lightConfig = Configuration(activity.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_NO
            }
            val _ = controller.configurationChange(lightConfig)
            activity.window.decorView.dispatchConfigurationChanged(lightConfig)
            Shadows.shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(100))
            composeRule.waitForIdle()

            assertFalse("BubbleChatActivity must not be destroyed on uiMode toggle", activity.isDestroyed)
            assertFalse("BubbleChatActivity must not finish on uiMode toggle", activity.isFinishing)
            assertTrue(
                "Light palette status bar icons must remain dark after runtime uiMode toggle",
                insetsController.isAppearanceLightStatusBars,
            )
            assertTrue(
                "Light palette navigation bar icons must remain dark after runtime uiMode toggle",
                insetsController.isAppearanceLightNavigationBars,
            )
            assertFalse(
                "Navigation bar contrast enforcement must stay disabled after runtime uiMode toggle",
                window.isNavigationBarContrastEnforced,
            )
        } finally {
            val _ = controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "+night")
    fun syncDialogWindowSystemBarsUpdatesPolarityAndDisablesContrastEnforcement() {
        var activePalette by mutableStateOf(lightPalette)
        var capturedDialogWindow: Window? = null

        composeRule.setContent {
            LinkpointTheme(palette = activePalette) {
                Dialog(onDismissRequest = {}) {
                    val dialogView = LocalView.current
                    SideEffect {
                        val window = findDialogWindowForTest(dialogView)
                        if (window != null && capturedDialogWindow == null) {
                            capturedDialogWindow = window
                        }
                    }
                    SyncDialogWindowSystemBars()
                    Text("Modal content")
                }
            }
        }
        composeRule.waitForIdle()

        val dialogWindow = capturedDialogWindow
        assertNotNull("Expected DialogWindowProvider window to be attached", dialogWindow)
        val controller = WindowCompat.getInsetsController(dialogWindow!!, dialogWindow.decorView)
        assertTrue(
            "Dialog status bar icons must be dark for light palette under OS Dark mode",
            controller.isAppearanceLightStatusBars,
        )
        assertTrue(
            "Dialog navigation bar icons must be dark for light palette under OS Dark mode",
            controller.isAppearanceLightNavigationBars,
        )
        assertFalse(
            "SyncDialogWindowSystemBars must disable navigation bar contrast enforcement",
            dialogWindow.isNavigationBarContrastEnforced,
        )

        // Switch to dark palette while dialog remains open.
        dialogWindow.isNavigationBarContrastEnforced = true
        activePalette = darkPalette
        composeRule.waitForIdle()

        assertFalse(
            "Dialog status bar icons must switch to light for dark palette",
            controller.isAppearanceLightStatusBars,
        )
        assertFalse(
            "Dialog navigation bar icons must switch to light for dark palette",
            controller.isAppearanceLightNavigationBars,
        )
        assertFalse(
            "SyncDialogWindowSystemBars must keep navigation bar contrast enforcement disabled",
            dialogWindow.isNavigationBarContrastEnforced,
        )
    }

    @Test
    @Config(qualifiers = "+notnight")
    fun dayNightXmlThemesResolveLightBackgroundsInDefaultConfiguration() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val expectedLightBg = Color.parseColor("#F4F7F6")
        val expectedLauncherBg = Color.parseColor("#0A1112")

        assertEquals(expectedLauncherBg, app.getColor(R.color.ic_launcher_background))
        assertEquals(expectedLightBg, resolveThemeColorAttr(app, R.style.Theme_Linkpoint, android.R.attr.windowBackground))
        assertEquals(expectedLightBg, resolveThemeColorAttr(app, R.style.Theme_Linkpoint_Splash, android.R.attr.windowBackground))
        assertEquals(
            expectedLightBg,
            resolveThemeColorAttr(app, R.style.Theme_Linkpoint_Splash, android.R.attr.windowSplashScreenBackground),
        )
    }

    @Test
    @Config(qualifiers = "+night")
    fun dayNightXmlThemesResolveDarkBackgroundsInNightConfiguration() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val expectedDarkBg = Color.parseColor("#0A1112")

        assertEquals(expectedDarkBg, app.getColor(R.color.ic_launcher_background))
        assertEquals(expectedDarkBg, resolveThemeColorAttr(app, R.style.Theme_Linkpoint, android.R.attr.windowBackground))
        assertEquals(expectedDarkBg, resolveThemeColorAttr(app, R.style.Theme_Linkpoint_Splash, android.R.attr.windowBackground))
        assertEquals(
            expectedDarkBg,
            resolveThemeColorAttr(app, R.style.Theme_Linkpoint_Splash, android.R.attr.windowSplashScreenBackground),
        )
    }

    private fun resolveThemeColorAttr(context: android.content.Context, themeResId: Int, attr: Int): Int {
        val themed = ContextThemeWrapper(context, themeResId)
        val attrs = themed.obtainStyledAttributes(intArrayOf(attr))
        try {
            val drawable = attrs.getDrawable(0)
            if (drawable is ColorDrawable) {
                return drawable.color
            }
            return attrs.getColor(0, Color.MAGENTA)
        } finally {
            attrs.recycle()
        }
    }

    private fun findDialogWindowForTest(view: View): Window? {
        if (view is DialogWindowProvider) return view.window
        var current: ViewParent? = view.parent
        while (current != null) {
            if (current is DialogWindowProvider) return current.window
            current = current.parent
        }
        return null
    }
}
