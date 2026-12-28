package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.login.Grid
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class PlanetScreenAndMyWorldTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val allControlTags = listOf(
        "planet_leave",
        "planet_look_up",
        "planet_look_down",
        "planet_jump",
        "planet_fly",
        "planet_turn_left",
        "planet_turn_right",
        "planet_strafe_left",
        "planet_strafe_right",
        "planet_forward",
        "planet_back",
    )

    private val holdPadTags = listOf(
        "planet_look_up",
        "planet_look_down",
        "planet_jump",
        "planet_turn_left",
        "planet_turn_right",
        "planet_strafe_left",
        "planet_strafe_right",
        "planet_forward",
        "planet_back",
    )

    @Test
    fun planetScreenPinsDirectionalMovementPadToLtrInRtlLocales() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.enterWorld(Grid.MY_WORLD, "Explorer")
        val session = requireNotNull(app.host.worldSession.value)
        val paletteKey = app.host.palette.value
        var layoutDirection by mutableStateOf(LayoutDirection.Ltr)

        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                LinkpointTheme(palette = Palettes.byKey(paletteKey)) {
                    Box(Modifier.size(width = 360.dp, height = 740.dp)) {
                        PlanetScreen(host = app.host, session = session, isInPip = false)
                    }
                }
            }
        }

        composeRule.waitForIdle()

        val movementTags = listOf(
            "planet_turn_left",
            "planet_turn_right",
            "planet_strafe_left",
            "planet_strafe_right",
            "planet_forward",
            "planet_back",
        )
        val ltrBounds = movementTags.associateWith { tag ->
            composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        }
        val lookUpLtr = composeRule.onNodeWithTag("planet_look_up").getUnclippedBoundsInRoot()
        val lookDownLtr = composeRule.onNodeWithTag("planet_look_down").getUnclippedBoundsInRoot()
        assertTrue(
            "Upper dock Look Up (${lookUpLtr.right}) should be left of Look Down (${lookDownLtr.left}) in LTR",
            lookUpLtr.right <= lookDownLtr.left,
        )

        composeRule.runOnUiThread {
            layoutDirection = LayoutDirection.Rtl
        }
        composeRule.waitForIdle()

        val rtlBounds = movementTags.associateWith { tag ->
            composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        }
        val turnLeft = rtlBounds.getValue("planet_turn_left")
        val turnRight = rtlBounds.getValue("planet_turn_right")
        val strafeLeft = rtlBounds.getValue("planet_strafe_left")
        val strafeRight = rtlBounds.getValue("planet_strafe_right")
        val forward = rtlBounds.getValue("planet_forward")
        val back = rtlBounds.getValue("planet_back")

        assertTrue(
            "Turn Left (${turnLeft.right}) must remain physically left of Turn Right (${turnRight.left}) in RTL",
            turnLeft.right <= turnRight.left,
        )
        assertTrue(
            "Strafe Left (${strafeLeft.right}) must remain physically left of Strafe Right (${strafeRight.left}) in RTL",
            strafeLeft.right <= strafeRight.left,
        )
        assertTrue(
            "Left thumb cluster (${turnRight.right}) must remain physically left of Forward (${forward.left}) in RTL",
            turnRight.right < forward.left,
        )
        assertTrue(
            "Left thumb cluster (${strafeRight.right}) must remain physically left of Back (${back.left}) in RTL",
            strafeRight.right < back.left,
        )
        assertTrue(
            "Forward (${forward.bottom}) must remain above Back (${back.top}) in RTL",
            forward.bottom <= back.top,
        )

        for (tag in movementTags) {
            val ltr = ltrBounds.getValue(tag)
            val rtl = rtlBounds.getValue(tag)
            assertEquals(
                "Physical left coordinate of $tag must not shift in RTL",
                ltr.left.value,
                rtl.left.value,
                0.5f,
            )
            assertEquals(
                "Physical right coordinate of $tag must not shift in RTL",
                ltr.right.value,
                rtl.right.value,
                0.5f,
            )
        }

        val lookUpRtl = composeRule.onNodeWithTag("planet_look_up").getUnclippedBoundsInRoot()
        val lookDownRtl = composeRule.onNodeWithTag("planet_look_down").getUnclippedBoundsInRoot()
        assertTrue(
            "Upper dock controls should still mirror in RTL: Look Down (${lookDownRtl.right}) <= Look Up (${lookUpRtl.left})",
            lookDownRtl.right <= lookUpRtl.left,
        )

        app.host.leaveWorld()
    }

    @Test
    fun planetScreenFitsInside360dpViewportAtDefaultFontScaleWith48dpTargets() {
        verifyPlanetControlsFitViewport(fontScale = 1.0f)
    }

    @Test
    fun planetScreenFitsInside360dpViewportAt200PercentFontScaleWith48dpTargets() {
        verifyPlanetControlsFitViewport(fontScale = 2.0f)
    }

    private fun verifyPlanetControlsFitViewport(fontScale: Float) {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.enterWorld(Grid.MY_WORLD, "Explorer With A Very Long Display Name")
        val session = requireNotNull(app.host.worldSession.value)
        val paletteKey = app.host.palette.value

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
            ) {
                LinkpointTheme(palette = Palettes.byKey(paletteKey)) {
                    Box(Modifier.size(width = 360.dp, height = 740.dp)) {
                        PlanetScreen(host = app.host, session = session, isInPip = false)
                    }
                }
            }
        }

        composeRule.waitForIdle()

        verifyControlTagsFitViewport(allControlTags, fontScale)

        val _ = composeRule.onNodeWithTag("planet_fly").performClick()
        composeRule.waitForIdle()

        verifyControlTagsFitViewport(allControlTags + "planet_descend", fontScale)

        app.host.leaveWorld()
    }

    @Test
    fun narrowViewportSwitchesUpperDockToTwoRowsWhenFlying() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.enterWorld(Grid.MY_WORLD, "Explorer")
        val session = requireNotNull(app.host.worldSession.value)
        val paletteKey = app.host.palette.value

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 1.0f),
            ) {
                LinkpointTheme(palette = Palettes.byKey(paletteKey), largeTypeEnabled = false) {
                    Box(Modifier.size(width = 360.dp, height = 740.dp)) {
                        PlanetScreen(host = app.host, session = session, isInPip = false)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Walking at default font scale on 360dp keeps the 4 upper controls in a single row.
        val walkingLookUp = composeRule.onNodeWithTag("planet_look_up").getUnclippedBoundsInRoot()
        val walkingJump = composeRule.onNodeWithTag("planet_jump").getUnclippedBoundsInRoot()
        val walkingFly = composeRule.onNodeWithTag("planet_fly").getUnclippedBoundsInRoot()
        assertEquals(walkingLookUp.top.value, walkingJump.top.value, 1.5f)
        assertEquals(walkingLookUp.top.value, walkingFly.top.value, 1.5f)

        // Enabling flight on 360dp splits into two rows: Look Up/Down over Up/Down/Fly.
        val _ = composeRule.onNodeWithTag("planet_fly").performClick()
        composeRule.waitForIdle()

        val flyingLookUp = composeRule.onNodeWithTag("planet_look_up").getUnclippedBoundsInRoot()
        val flyingLookDown = composeRule.onNodeWithTag("planet_look_down").getUnclippedBoundsInRoot()
        val flyingUp = composeRule.onNodeWithTag("planet_jump").getUnclippedBoundsInRoot()
        val flyingDown = composeRule.onNodeWithTag("planet_descend").getUnclippedBoundsInRoot()
        val flyingFly = composeRule.onNodeWithTag("planet_fly").getUnclippedBoundsInRoot()

        assertEquals(flyingLookUp.top.value, flyingLookDown.top.value, 1.5f)
        assertTrue(
            "Flight row 2 (Up top=${flyingUp.top}) must sit below Look row 1 (bottom=${flyingLookUp.bottom})",
            flyingUp.top >= flyingLookUp.bottom - 0.5.dp,
        )
        assertEquals(flyingUp.top.value, flyingDown.top.value, 1.5f)
        assertEquals(flyingUp.top.value, flyingFly.top.value, 1.5f)

        verifyControlTagsFitViewport(allControlTags + "planet_descend", fontScale = 1.0f)
        app.host.leaveWorld()
    }

    @Test
    @Config(qualifiers = "w600dp-h740dp")
    fun wideViewportKeepsUpperDockSingleRowWhenFlying() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.enterWorld(Grid.MY_WORLD, "Explorer")
        val session = requireNotNull(app.host.worldSession.value)
        val paletteKey = app.host.palette.value

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 1.0f),
            ) {
                LinkpointTheme(palette = Palettes.byKey(paletteKey), largeTypeEnabled = false) {
                    Box(Modifier.size(width = 600.dp, height = 740.dp)) {
                        PlanetScreen(host = app.host, session = session, isInPip = false)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("planet_fly").performClick()
        composeRule.waitForIdle()

        val lookUp = composeRule.onNodeWithTag("planet_look_up").getUnclippedBoundsInRoot()
        val lookDown = composeRule.onNodeWithTag("planet_look_down").getUnclippedBoundsInRoot()
        val up = composeRule.onNodeWithTag("planet_jump").getUnclippedBoundsInRoot()
        val down = composeRule.onNodeWithTag("planet_descend").getUnclippedBoundsInRoot()
        val fly = composeRule.onNodeWithTag("planet_fly").getUnclippedBoundsInRoot()

        assertEquals(lookUp.top.value, lookDown.top.value, 1.5f)
        assertEquals(lookUp.top.value, up.top.value, 1.5f)
        assertEquals(lookUp.top.value, down.top.value, 1.5f)
        assertEquals(lookUp.top.value, fly.top.value, 1.5f)

        app.host.leaveWorld()
    }

    @Test
    fun inAppLargeTypeEnablesTwoRowUpperDockOnNarrowViewportAtDefaultOsFontScale() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.enterWorld(Grid.MY_WORLD, "Explorer")
        val session = requireNotNull(app.host.worldSession.value)
        val paletteKey = app.host.palette.value

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 1.0f),
            ) {
                LinkpointTheme(palette = Palettes.byKey(paletteKey), largeTypeEnabled = true) {
                    Box(Modifier.size(width = 360.dp, height = 740.dp)) {
                        PlanetScreen(host = app.host, session = session, isInPip = false)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Even while walking, in-app Large Type raises effectiveFontScale to >= 1.35f (> 1.3f)
        // and splits the upper dock into two rows on narrow screens.
        val lookUpBounds = composeRule.onNodeWithTag("planet_look_up").getUnclippedBoundsInRoot()
        val jumpBounds = composeRule.onNodeWithTag("planet_jump").getUnclippedBoundsInRoot()
        val flyBounds = composeRule.onNodeWithTag("planet_fly").getUnclippedBoundsInRoot()

        assertTrue(
            "Large Type row 2 (Jump top=${jumpBounds.top}) must sit below Look row 1 (bottom=${lookUpBounds.bottom})",
            jumpBounds.top >= lookUpBounds.bottom - 0.5.dp,
        )
        assertEquals(jumpBounds.top.value, flyBounds.top.value, 1.5f)
        verifyControlTagsFitViewport(allControlTags, fontScale = 1.0f)

        app.host.leaveWorld()
    }

    @Test
    fun flyControlTogglesOncePerTapAndExposesSwitchSemantics() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.enterWorld(Grid.MY_WORLD, "Explorer")
        val session = requireNotNull(app.host.worldSession.value)
        val paletteKey = app.host.palette.value

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey(paletteKey)) {
                PlanetScreen(host = app.host, session = session, isInPip = false)
            }
        }
        composeRule.waitForIdle()

        val flyNode = composeRule.onNodeWithTag("planet_fly")
        val _ = flyNode.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
                .and(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Walking"))
                .and(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off)),
        )

        // Real pointer touch tap must invoke the single ThemedButton onClick handler once (not double-toggle).
        val _ = flyNode.performTouchInput { click() }
        composeRule.waitForIdle()
        val _ = flyNode.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
                .and(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Flying"))
                .and(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On)),
        )

        // Second tap returns cleanly to Walking / Off.
        val _ = flyNode.performTouchInput { click() }
        composeRule.waitForIdle()
        val _ = flyNode.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
                .and(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Walking"))
                .and(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off)),
        )

        app.host.leaveWorld()
    }

    private fun verifyControlTagsFitViewport(tags: List<String>, fontScale: Float) {
        for (tag in tags) {
            val node = composeRule.onNodeWithTag(tag)
            val _ = node.assertExists().assertIsDisplayed()
            val bounds = node.getUnclippedBoundsInRoot()
            assertTrue(
                "Control $tag left (${bounds.left}) should be >= 0dp at fontScale=$fontScale",
                bounds.left >= (-0.5).dp,
            )
            assertTrue(
                "Control $tag right (${bounds.right}) should be <= 360dp at fontScale=$fontScale",
                bounds.right <= 360.5.dp,
            )
            val width = bounds.right - bounds.left
            val height = bounds.bottom - bounds.top
            assertTrue(
                "Control $tag width ($width) should be >= 48dp at fontScale=$fontScale",
                width >= 47.5.dp,
            )
            assertTrue(
                "Control $tag height ($height) should be >= 48dp at fontScale=$fontScale",
                height >= 47.5.dp,
            )
        }
    }

    @Test
    fun planetScreenHoldPadsExposeButtonSemanticsAndLocalizedDescriptions() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.enterWorld(Grid.MY_WORLD, "Explorer")
        val session = requireNotNull(app.host.worldSession.value)
        val paletteKey = app.host.palette.value

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey(paletteKey)) {
                PlanetScreen(host = app.host, session = session, isInPip = false)
            }
        }

        composeRule.waitForIdle()

        for (tag in holdPadTags) {
            val _ = composeRule.onNodeWithTag(tag).assert(
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
                    .and(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
                    .and(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Released")),
            )
        }

        composeRule.onNodeWithTag("planet_descend").assertDoesNotExist()

        val flyNode = composeRule.onNodeWithTag("planet_fly")
        val _ = flyNode.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Walking"))
        val _ = flyNode.performClick()
        composeRule.waitForIdle()
        val _ = flyNode.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Flying"))
        val _ = composeRule.onNodeWithTag("planet_descend").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
                .and(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
                .and(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Released")),
        )

        val _ = composeRule.onNodeWithTag("planet_leave").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_leave_confirm").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertNull("Confirming leave should clear worldSession", app.host.worldSession.value)
    }

    @Test
    fun planetScreenHidesHudControlsInPictureInPictureMode() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.enterWorld(Grid.MY_WORLD, "Explorer")
        val session = requireNotNull(app.host.worldSession.value)
        val paletteKey = app.host.palette.value

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey(paletteKey)) {
                PlanetScreen(host = app.host, session = session, isInPip = true)
            }
        }

        composeRule.waitForIdle()

        for (tag in allControlTags) {
            composeRule.onNodeWithTag(tag).assertDoesNotExist()
        }

        app.host.leaveWorld()
    }

    @Test
    fun myWorldInLoginScreenHidesGridSplashPanelInCompactAndWideLayouts() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.prefs.gridKey = Grid.MY_WORLD.key
        val paletteKey = app.host.palette.value

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey(paletteKey)) {
                Box(Modifier.size(width = 360.dp, height = 740.dp)) {
                    LoginScreen(app.host)
                }
            }
        }

        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("world_display_name_input").assertExists()
        val _ = composeRule.onNodeWithTag("world_enter_button").assertExists()
        composeRule.onNodeWithTag("login_pane_splash").assertDoesNotExist()
        composeRule.onNodeWithTag("grid_splash_panel").assertDoesNotExist()
    }

    @Test
    fun myWorldInLoginScreenHidesGridSplashPanelInWideLayout() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.prefs.gridKey = Grid.MY_WORLD.key
        val paletteKey = app.host.palette.value

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey(paletteKey)) {
                Box(Modifier.size(width = 1000.dp, height = 740.dp)) {
                    LoginScreen(app.host)
                }
            }
        }

        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("world_display_name_input").assertExists()
        val _ = composeRule.onNodeWithTag("world_enter_button").assertExists()
        composeRule.onNodeWithTag("grid_splash_panel").assertDoesNotExist()
    }

    @Test
    fun planetScreenAndGridSplashContractsEnforceStructuredConcurrencyAndOfflineGating() {
        val planetSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/PlanetScreen.kt")
        val rootSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")
        val gridSplashSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/GridSplashPanel.kt")

        assertFalse("PlanetScreen must not allocate raw Thread for jump impulse", planetSrc.contains("Thread {"))
        assertFalse("PlanetScreen must replace legacy HoldPad", planetSrc.contains("fun HoldPad("))
        assertTrue("PlanetScreen must use ThemedHudSurface", planetSrc.contains("ThemedHudSurface("))
        assertTrue("PlanetScreen must use ThemedHoldActionButton", planetSrc.contains("ThemedHoldActionButton("))
        assertTrue("PlanetScreen must store fly with rememberSaveable", planetSrc.contains("var fly by rememberSaveable"))
        assertTrue("PlanetScreen must register PredictiveBackHandler to leaveWorld", planetSrc.contains("PredictiveBackHandler"))
        assertTrue("Root must pass isInPip to PlanetScreen", rootSrc.contains("PlanetScreen(host, worldSession!!, isInPip = isInPip)"))
        assertTrue(
            "GridSplashPanel must skip fetchGridLiveInfo for LINKPOINT_WORLD",
            gridSplashSrc.contains("grid.kind == DestinationKind.LINKPOINT_WORLD"),
        )
    }

    private fun readAppSource(relativePath: String): String {
        val direct = File(relativePath)
        val file = if (direct.exists()) direct else File("app/$relativePath")
        return file.readText()
    }
}
