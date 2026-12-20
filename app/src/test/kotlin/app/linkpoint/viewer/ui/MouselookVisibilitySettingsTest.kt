package app.linkpoint.viewer.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.diagnostics.MouselookSelfVisibility
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class MouselookVisibilitySettingsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun controlsAndDeveloperSettingsStaySynchronizedAcrossAllThreeMouselookModes() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.setMouselookSelfVisibility(MouselookSelfVisibility.HIDE_ALL)

        composeRule.setContent {
            val paletteKey by host.palette.collectAsState()
            val layoutKey by host.layout.collectAsState()
            LinkpointTheme(
                palette = Palettes.byKey(paletteKey),
                layout = LayoutPacks.byKey(layoutKey),
            ) {
                ControlsSettingsScreen(host = host)
            }
        }

        composeRule.onNodeWithTag("controls_tab_tuning")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasTestTag("controls_mouselook_visibility"))
        composeRule.onNodeWithTag("controls_mouselook_visibility_hide_all")
            .assertIsSelected()

        composeRule.onNodeWithTag("controls_mouselook_visibility_hide_head_only")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(MouselookSelfVisibility.HIDE_HEAD_ONLY, host.mouselookSelfVisibility.value)
        assertEquals(MouselookSelfVisibility.HIDE_HEAD_ONLY, host.prefs.mouselookSelfVisibility)
        assertEquals(MouselookSelfVisibility.HIDE_HEAD_ONLY, host.renderDebugFilter.value.mouselookSelfVisibility)
        assertTrue(host.hideSelfInMouselook.value)

        composeRule.onNodeWithTag("controls_mouselook_visibility_show_all")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(MouselookSelfVisibility.SHOW_ALL, host.mouselookSelfVisibility.value)
        assertEquals(MouselookSelfVisibility.SHOW_ALL, host.prefs.mouselookSelfVisibility)
        assertEquals(MouselookSelfVisibility.SHOW_ALL, host.renderDebugFilter.value.mouselookSelfVisibility)
        assertFalse(host.hideSelfInMouselook.value)
    }

    @Test
    fun developerSettingsReflectsAndUpdatesSharedMouselookVisibilityPreference() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.setMouselookSelfVisibility(MouselookSelfVisibility.HIDE_HEAD_ONLY)

        composeRule.setContent {
            val paletteKey by host.palette.collectAsState()
            val layoutKey by host.layout.collectAsState()
            LinkpointTheme(
                palette = Palettes.byKey(paletteKey),
                layout = LayoutPacks.byKey(layoutKey),
            ) {
                DeveloperSettingsScreen(host = host)
            }
        }

        composeRule.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasTestTag("dev_settings_mouselook_visibility"))
        composeRule.onNodeWithTag("dev_settings_mouselook_visibility_hide_head_only").assertIsSelected()

        composeRule.onNodeWithTag("dev_settings_mouselook_visibility_hide_all")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(MouselookSelfVisibility.HIDE_ALL, host.mouselookSelfVisibility.value)
        assertEquals(MouselookSelfVisibility.HIDE_ALL, host.prefs.mouselookSelfVisibility)
        assertEquals(MouselookSelfVisibility.HIDE_ALL, host.renderDebugFilter.value.mouselookSelfVisibility)
        assertTrue(host.hideSelfInMouselook.value)
    }
}
