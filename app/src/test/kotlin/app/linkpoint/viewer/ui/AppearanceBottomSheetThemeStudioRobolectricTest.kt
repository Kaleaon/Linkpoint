package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.SettingsBackupCodec
import app.linkpoint.viewer.data.SettingsBackupParseResult
import app.linkpoint.viewer.data.SettingsCategory
import app.linkpoint.viewer.theme.CustomThemeCodec
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.ThemeValidationError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class AppearanceBottomSheetThemeStudioRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun threeTabsRenderWith48dpTouchTargetsAndSwitchBetweenCustomizePalettesAndLayouts() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.resetCustomTheme()

        composeRule.setContent {
            val paletteKey by app.host.palette.collectAsState()
            LinkpointTheme(palette = Palettes.byKey(paletteKey), layout = LayoutPacks.DEFAULT) {
                AppearanceBottomSheet(host = app.host, onDismiss = {})
            }
        }
        composeRule.waitForIdle()

        // Tabs meet 48dp minimum height
        val _ = composeRule.onNodeWithTag("appearance_tab_customize").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("appearance_tab_palettes").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("appearance_tab_layouts").assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        // Footer actions meet 48dp minimum height
        val _ = composeRule.onNodeWithTag("theme_studio_save").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("theme_studio_share").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("theme_studio_export").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("theme_studio_import").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("theme_studio_reset").assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        // All 15 tokens exist and meet 48dp touch height
        for (token in CustomThemeCodec.EDITABLE_THEME_TOKENS) {
            val _ = composeRule.onNodeWithTag("theme_token_${token.key}")
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
        }

        // Switch to Palettes tab
        val _ = composeRule.onNodeWithTag("appearance_tab_palettes")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("appearance_tab_palettes").assertIsSelected()
        val _ = composeRule.onNodeWithTag("appearance_featured_combos").assertExists()

        // Switch to Layouts tab
        val _ = composeRule.onNodeWithTag("appearance_tab_layouts")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("appearance_tab_layouts").assertIsSelected()
        val _ = composeRule.onNodeWithTag("appearance_large_type_switch").assertExists()
    }

    @Test
    fun editingTokenTriggersLivePreviewContrastWarningSaveAndReset() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setPalette("ink")
        app.host.resetCustomTheme()

        composeRule.setContent {
            val paletteKey by app.host.palette.collectAsState()
            val customTheme by app.host.customTheme.collectAsState()
            LinkpointTheme(
                palette = Palettes.byKey(paletteKey),
                layout = LayoutPacks.DEFAULT,
                customTheme = customTheme,
            ) {
                AppearanceBottomSheet(host = app.host, onDismiss = {})
            }
        }
        composeRule.waitForIdle()

        // Rename theme (and verify 48-char cap)
        composeRule.onNodeWithTag("theme_studio_name_input").performTextClearance()
        composeRule.onNodeWithTag("theme_studio_name_input").performTextInput("Midnight Phosphor")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("theme_studio_name_counter").assertTextContains("17/48")

        // Open Muted text (ink2) color picker and set it to match surf (#101A1C) -> 1.0:1 low contrast
        val _ = composeRule.onNodeWithTag("theme_token_ink2")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("color_picker_hex_input").performTextClearance()
        composeRule.onNodeWithTag("color_picker_hex_input").performTextInput("#101A1C")
        val _ = composeRule.onNodeWithTag("color_picker_done")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Live preview updated immediately and Low contrast banner lists failing pair
        assertEquals("#101A1C", app.host.customTheme.value?.colors?.get("ink2"))
        val _ = composeRule.onNodeWithTag("theme_studio_contrast_warning")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Muted text on surface: 1.0:1", substring = true)

        // Save to device persists to Prefs
        val _ = composeRule.onNodeWithTag("theme_studio_save")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(app.host.prefs.customThemeJson.contains("Midnight Phosphor"))
        assertTrue(app.host.prefs.customThemeJson.contains("#101A1C"))

        // Malformed import fails closed and leaves active saved theme intact
        val badImport = app.host.importCustomThemeJson("""{"version":99,"colors":{}}""")
        assertFalse(badImport.valid)
        assertEquals("Midnight Phosphor", app.host.customTheme.value?.name)

        // Settings backup and reset include custom_theme_v1
        val backupJson = app.host.exportSettingsBackupJson(setOf(SettingsCategory.APPEARANCE_UI))
        assertTrue(backupJson.contains("custom_theme_v1"))
        val parsedBackup = SettingsBackupCodec.decode(backupJson)
        assertTrue(parsedBackup is SettingsBackupParseResult.Success)

        val _ = app.host.resetSettingsCategories(setOf(SettingsCategory.APPEARANCE_UI))
        assertNull(app.host.customTheme.value)
        assertEquals("", app.host.prefs.customThemeJson)

        val doc = (parsedBackup as SettingsBackupParseResult.Success).document
        val _ = app.host.importSettingsBackup(doc, setOf(SettingsCategory.APPEARANCE_UI))
        assertNotNull(app.host.customTheme.value)
        assertEquals("Midnight Phosphor", app.host.customTheme.value?.name)

        // Reset button opens confirmation dialog before clearing custom theme
        val _ = composeRule.onNodeWithTag("theme_studio_reset")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertNotNull(app.host.customTheme.value)
        val _ = composeRule.onNodeWithTag("theme_studio_reset_confirm")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertNull(app.host.customTheme.value)
        assertEquals("", app.host.prefs.customThemeJson)
    }

    @Test
    fun dirtyDismissPromptsSaveDiscardAndKeepEditingAndDiscardRestoresPersistedTheme() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setPalette("ink")
        app.host.resetCustomTheme()
        val saved = CustomThemeCodec.themeFromPalette(Palettes.byKey("ink"), name = "Saved Theme", active = true)
        app.host.saveCustomTheme(saved)

        var dismissedCount = 0
        composeRule.setContent {
            val paletteKey by app.host.palette.collectAsState()
            val customTheme by app.host.customTheme.collectAsState()
            LinkpointTheme(
                palette = Palettes.byKey(paletteKey),
                layout = LayoutPacks.DEFAULT,
                customTheme = customTheme,
            ) {
                AppearanceBottomSheet(host = app.host, onDismiss = { dismissedCount++ })
            }
        }
        composeRule.waitForIdle()

        // Make an unsaved rename edit (updates live preview but not prefs)
        composeRule.onNodeWithTag("theme_studio_name_input").performTextClearance()
        composeRule.onNodeWithTag("theme_studio_name_input").performTextInput("Unsaved Draft")
        composeRule.waitForIdle()
        assertEquals("Unsaved Draft", app.host.customTheme.value?.name)
        assertTrue(app.host.prefs.customThemeJson.contains("Saved Theme"))

        // Tapping close prompts Save / Discard / Keep editing and does NOT dismiss yet
        val _ = composeRule.onNodeWithTag("appearance_sheet_close")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(0, dismissedCount)
        val _ = composeRule.onNodeWithTag("theme_studio_unsaved_keep_editing")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("theme_studio_unsaved_discard")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("theme_studio_unsaved_save")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Keep editing keeps the sheet open with the unsaved draft intact
        val _ = composeRule.onNodeWithTag("theme_studio_unsaved_keep_editing")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(0, dismissedCount)
        assertEquals("Unsaved Draft", app.host.customTheme.value?.name)

        // Close again and choose Discard -> reverts host.customTheme to persisted theme and closes
        val _ = composeRule.onNodeWithTag("appearance_sheet_close")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("theme_studio_unsaved_discard")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, dismissedCount)
        assertEquals("Saved Theme", app.host.customTheme.value?.name)
        assertEquals(
            CustomThemeCodec.parsePersistedOrNull(app.host.prefs.customThemeJson),
            app.host.customTheme.value,
        )
    }

    @Test
    fun dirtyDismissSavePersistsDraftAndClosesSheet() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setPalette("ink")
        app.host.resetCustomTheme()

        var dismissedCount = 0
        composeRule.setContent {
            val paletteKey by app.host.palette.collectAsState()
            val customTheme by app.host.customTheme.collectAsState()
            LinkpointTheme(
                palette = Palettes.byKey(paletteKey),
                layout = LayoutPacks.DEFAULT,
                customTheme = customTheme,
            ) {
                AppearanceBottomSheet(host = app.host, onDismiss = { dismissedCount++ })
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("theme_studio_name_input").performTextClearance()
        composeRule.onNodeWithTag("theme_studio_name_input").performTextInput("Saved On Close")
        composeRule.waitForIdle()
        assertEquals("", app.host.prefs.customThemeJson)

        val _ = composeRule.onNodeWithTag("appearance_sheet_close")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("theme_studio_unsaved_save")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(1, dismissedCount)
        assertEquals("Saved On Close", app.host.customTheme.value?.name)
        assertTrue(app.host.prefs.customThemeJson.contains("Saved On Close"))
    }

    @Test
    fun resetConfirmationAndUndoSnackbarRestoreClearedCustomTheme() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setPalette("ink")
        val saved = CustomThemeCodec.themeFromPalette(Palettes.byKey("ink"), name = "Keeper Theme", active = true)
        app.host.saveCustomTheme(saved)

        composeRule.setContent {
            val paletteKey by app.host.palette.collectAsState()
            val customTheme by app.host.customTheme.collectAsState()
            LinkpointTheme(
                palette = Palettes.byKey(paletteKey),
                layout = LayoutPacks.DEFAULT,
                customTheme = customTheme,
            ) {
                AppearanceBottomSheet(host = app.host, onDismiss = {})
            }
        }
        composeRule.waitForIdle()

        // Cancel on ConfirmDestructiveDialog leaves theme intact
        val _ = composeRule.onNodeWithTag("theme_studio_reset")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("theme_studio_reset_cancel")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("Keeper Theme", app.host.customTheme.value?.name)
        assertTrue(app.host.prefs.customThemeJson.contains("Keeper Theme"))

        // Confirm clears theme and shows Undo snackbar
        val _ = composeRule.onNodeWithTag("theme_studio_reset")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("theme_studio_reset_confirm")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertNull(app.host.customTheme.value)
        assertEquals("", app.host.prefs.customThemeJson)

        // Tapping Undo restores both customTheme and prefs.customThemeJson
        val _ = composeRule.onNodeWithTag("undo_snackbar_action")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("Keeper Theme", app.host.customTheme.value?.name)
        assertTrue(app.host.prefs.customThemeJson.contains("Keeper Theme"))
    }

    @Test
    fun paletteSwitchAndFeaturedComboShowUndoSnackbarRestoringPaletteAndCustomTheme() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setPalette("ink")
        val saved = CustomThemeCodec.themeFromPalette(Palettes.byKey("ink"), name = "Custom Ink", active = true)
        app.host.saveCustomTheme(saved)

        composeRule.setContent {
            val paletteKey by app.host.palette.collectAsState()
            val customTheme by app.host.customTheme.collectAsState()
            LinkpointTheme(
                palette = Palettes.byKey(paletteKey),
                layout = LayoutPacks.DEFAULT,
                customTheme = customTheme,
            ) {
                AppearanceBottomSheet(host = app.host, onDismiss = {})
            }
        }
        composeRule.waitForIdle()

        // Switch to Palettes tab
        val _ = composeRule.onNodeWithTag("appearance_tab_palettes")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Select a featured combo with a different palette
        val combo = LayoutPacks.FEATURED_COMBOS.first { it.paletteKey != "ink" }
        val _ = composeRule.onNodeWithTag("featured_combo_${combo.id}")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(combo.paletteKey, app.host.palette.value)
        assertNull(app.host.customTheme.value)
        assertEquals("", app.host.prefs.customThemeJson)

        // Undo restores both previous palette key and custom theme JSON
        val _ = composeRule.onNodeWithTag("undo_snackbar_action")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals("ink", app.host.palette.value)
        assertEquals("Custom Ink", app.host.customTheme.value?.name)
        assertTrue(app.host.prefs.customThemeJson.contains("Custom Ink"))

        // Also verify direct preset palette switch Undo
        val _ = composeRule.onNodeWithTag("appearance_palettes_list")
            .performScrollToNode(hasTestTag("colour_presets_expand_all_toggle"))
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("colour_presets_expand_all_toggle")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val otherPalette = Palettes.ALL.first { it.key != "ink" }
        val _ = composeRule.onNodeWithTag("appearance_palettes_list")
            .performScrollToNode(hasTestTag("palette_${otherPalette.key}"))
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("palette_${otherPalette.key}")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(otherPalette.key, app.host.palette.value)
        assertNull(app.host.customTheme.value)

        val _ = composeRule.onNodeWithTag("undo_snackbar_action")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals("ink", app.host.palette.value)
        assertEquals("Custom Ink", app.host.customTheme.value?.name)
        assertTrue(app.host.prefs.customThemeJson.contains("Custom Ink"))
    }

    @Test
    fun colorPickerCancelRevertsToInitialHexAndQuickSwatchesMeet48dpAndSemantics() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setPalette("ink")
        val saved = CustomThemeCodec.themeFromPalette(Palettes.byKey("ink"), name = "Picker Test", active = true)
        app.host.saveCustomTheme(saved)
        val initialInk2 = saved.colors.getValue("ink2")

        composeRule.setContent {
            val paletteKey by app.host.palette.collectAsState()
            val customTheme by app.host.customTheme.collectAsState()
            LinkpointTheme(
                palette = Palettes.byKey(paletteKey),
                layout = LayoutPacks.DEFAULT,
                customTheme = customTheme,
            ) {
                AppearanceBottomSheet(host = app.host, onDismiss = {})
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("theme_token_ink2")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // All 8 quick-picker swatches have >= 48dp height and non-empty contentDescription with hex
        val expectedSwatches = listOf(
            "22ff88" to "#22FF88",
            "00e477" to "#00E477",
            "ffbd58" to "#FFBD58",
            "6ec1ff" to "#6EC1FF",
            "d278ff" to "#D278FF",
            "ff6b7a" to "#FF6B7A",
            "dfe3e1" to "#DFE3E1",
            "0a0f0e" to "#0A0F0E",
        )
        // Scroll to the bottom row once so all 8 swatches are measured at the same scroll offset
        val _ = composeRule.onNodeWithTag("color_picker_swatch_0a0f0e").performScrollTo()
        composeRule.waitForIdle()
        val rowTops = expectedSwatches.map { (suffix, hex) ->
            val node = composeRule.onNodeWithTag("color_picker_swatch_$suffix")
            val _ = node.assertHeightIsAtLeast(48.dp)
            val cd = node.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString(" ")
            assertTrue("Expected non-empty contentDescription containing $hex, got '$cd'", cd.contains(hex))
            node.getUnclippedBoundsInRoot().top.value
        }
        // 2x4 grid: first 4 swatches share row 1, last 4 share row 2 below row 1
        assertEquals(rowTops[0], rowTops[3], 1.5f)
        assertEquals(rowTops[4], rowTops[7], 1.5f)
        assertTrue("Expected second row of swatches below first row", rowTops[4] > rowTops[0] + 40f)

        // Edit hex -> live preview updates -> tap Cancel -> reverts to initialHex
        composeRule.onNodeWithTag("color_picker_hex_input").performTextClearance()
        composeRule.onNodeWithTag("color_picker_hex_input").performTextInput("#101A1C")
        composeRule.waitForIdle()
        assertEquals("#101A1C", app.host.customTheme.value?.colors?.get("ink2"))

        val _ = composeRule.onNodeWithTag("color_picker_cancel")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(initialInk2, app.host.customTheme.value?.colors?.get("ink2"))
        val _ = composeRule.onNodeWithTag("theme_token_ink2")
            .performScrollTo()
            .assertTextContains(initialInk2, substring = true)
    }

    @Test
    fun secondaryFooterButtonsRenderIn2x2GridAt320dpWidthAndLargeType() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 1.4f)) {
                LinkpointTheme(
                    palette = Palettes.byKey("ink"),
                    layout = LayoutPacks.DEFAULT,
                    largeTypeEnabled = true,
                ) {
                    Box(modifier = Modifier.width(320.dp)) {
                        CustomThemeStudioFooter(
                            onSave = {},
                            onShareLink = {},
                            onExportJson = {},
                            onImportJson = {},
                            onReset = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val share = composeRule.onNodeWithTag("theme_studio_share").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val export = composeRule.onNodeWithTag("theme_studio_export").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val importBtn = composeRule.onNodeWithTag("theme_studio_import").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val reset = composeRule.onNodeWithTag("theme_studio_reset").assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        val shareBounds = share.getUnclippedBoundsInRoot()
        val exportBounds = export.getUnclippedBoundsInRoot()
        val importBounds = importBtn.getUnclippedBoundsInRoot()
        val resetBounds = reset.getUnclippedBoundsInRoot()

        // 2x2 grid: Share & Export on row 1, Import & Reset on row 2
        assertEquals(shareBounds.top.value, exportBounds.top.value, 1.5f)
        assertEquals(importBounds.top.value, resetBounds.top.value, 1.5f)
        assertTrue("Expected row 2 below row 1", importBounds.top.value > shareBounds.bottom.value)
        assertTrue("Expected Export to the right of Share", exportBounds.left.value > shareBounds.right.value)
        assertTrue("Expected Reset to the right of Import", resetBounds.left.value > importBounds.right.value)
    }

    @Test
    @Config(sdk = [35], qualifiers = "es", application = TestLinkpointApp::class)
    fun themeStudioRendersLocalizedChromeTokensContrastAndValidationErrorsInSpanish() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setPalette("ink")
        app.host.resetCustomTheme()

        var formattedVersionError = ""
        var formattedMissingTokenError = ""

        composeRule.setContent {
            val paletteKey by app.host.palette.collectAsState()
            val customTheme by app.host.customTheme.collectAsState()
            LinkpointTheme(
                palette = Palettes.byKey(paletteKey),
                layout = LayoutPacks.DEFAULT,
                customTheme = customTheme,
            ) {
                formattedVersionError = ThemeValidationError.UnsupportedVersion("2").formatLocalized()
                formattedMissingTokenError = ThemeValidationError.MissingRequiredToken(
                    tokenKey = "pri",
                    labelRes = R.string.theme_studio_token_pri,
                ).formatLocalized()
                AppearanceBottomSheet(host = app.host, onDismiss = {})
            }
        }
        composeRule.waitForIdle()

        // Tabs and footer render in Spanish
        val _ = composeRule.onNodeWithTag("appearance_tab_customize").assertTextContains("Personalizar")
        val _ = composeRule.onNodeWithTag("appearance_tab_palettes").assertTextContains("Paletas")
        val _ = composeRule.onNodeWithTag("appearance_tab_layouts").assertTextContains("Diseños")
        val _ = composeRule.onNodeWithTag("theme_studio_save").assertTextContains("Guardar en el dispositivo")
        val _ = composeRule.onNodeWithTag("theme_studio_share").assertTextContains("Compartir enlace")
        val _ = composeRule.onNodeWithTag("theme_studio_export").assertTextContains("Exportar JSON")
        val _ = composeRule.onNodeWithTag("theme_studio_import").assertTextContains("Importar")
        val _ = composeRule.onNodeWithTag("theme_studio_reset").assertTextContains("Restablecer")

        // Token tile label renders in Spanish
        val _ = composeRule.onNodeWithTag("theme_token_ink2")
            .performScrollTo()
            .assertTextContains("Texto atenuado", substring = true)

        // Trigger low contrast warning and verify Spanish title and contrast pair label
        val _ = composeRule.onNodeWithTag("theme_token_ink2")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("color_picker_hex_input").performTextClearance()
        composeRule.onNodeWithTag("color_picker_hex_input").performTextInput("#101A1C")
        val _ = composeRule.onNodeWithTag("color_picker_done")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("theme_studio_contrast_warning")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Bajo contraste", substring = true)
            .assertTextContains("Texto atenuado sobre superficie:", substring = true)

        // Save status banner renders in Spanish
        val _ = composeRule.onNodeWithTag("theme_studio_save")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("theme_studio_status_banner")
            .performScrollTo()
            .assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Guardado en el dispositivo").assertIsDisplayed()

        // Sheet title renders in Spanish
        val _ = composeRule.onNodeWithText("Estudio de temas").assertExists()

        // Typed validation errors format in Spanish
        assertTrue(formattedVersionError.contains("Versión de tema no compatible"))
        assertTrue(formattedMissingTokenError.contains("Falta el token de color obligatorio"))
        assertTrue(formattedMissingTokenError.contains("Primario"))
    }
}
