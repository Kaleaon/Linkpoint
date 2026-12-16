package app.linkpoint.viewer.ui

import app.linkpoint.core.model.WearableType
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.SliderNumericInputMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

class BodyShapeEditorTest {
    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun categoryChipFilteringCoversAllCategoriesWithNonEmptySliders() {
        val expected =
            listOf(
                "Body",
                "Torso",
                "Legs",
                "Head",
                "Eyes",
                "Ears",
                "Nose",
                "Mouth",
                "Chin",
            )
        assertEquals(expected, BodyShapeEditorLogic.categories)
        for (cat in expected) {
            val sliders = BodyShapeEditorLogic.slidersForCategory(cat)
            assertTrue("Category $cat must expose sliders", sliders.isNotEmpty())
            assertTrue("All sliders in $cat must match category", sliders.all { it.category == cat })
            assertTrue(BodyShapeEditorLogic.categoryLabelRes(cat) != 0)
        }
        val headLabels = BodyShapeEditorLogic.slidersForCategory("Head").map { it.label }
        assertTrue(
            headLabels.containsAll(
                listOf("Head Size", "Head Shape", "Head Length", "Egg Head", "Head Stretch", "Face Shear"),
            ),
        )
    }

    @Test
    fun dirtyStateDetectionTracksSliderEditsAndClearsWhenRestored() {
        val baseline = VisualParams.defaultParams()
        assertFalse(BodyShapeEditorLogic.hasUnsavedChanges(baseline.copyOf(), baseline))

        val eggHead = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_EGG_HEAD }
        val edited = VisualParams.writeSlider(baseline, eggHead, 0.85f)
        assertTrue(BodyShapeEditorLogic.hasUnsavedChanges(edited, baseline))

        val restored = VisualParams.writeSlider(edited, eggHead, eggHead.defaultNormalized)
        assertFalse(BodyShapeEditorLogic.hasUnsavedChanges(restored, baseline))
    }

    @Test
    fun saveButtonDisabledForNoModifyShapesCleanStateOrInFlightSave() {
        assertTrue(
            BodyShapeEditorLogic.canSaveInPlace(hasUnsavedChanges = true, canModifyWornShape = true, saving = false),
        )
        assertFalse(
            BodyShapeEditorLogic.canSaveInPlace(hasUnsavedChanges = false, canModifyWornShape = true, saving = false),
        )
        assertFalse(
            BodyShapeEditorLogic.canSaveInPlace(hasUnsavedChanges = true, canModifyWornShape = false, saving = false),
        )
        assertFalse(
            BodyShapeEditorLogic.canSaveInPlace(hasUnsavedChanges = true, canModifyWornShape = true, saving = true),
        )
        assertTrue(BodyShapeEditorLogic.shouldHighlightSaveAs(canModifyWornShape = false, hasUnsavedChanges = true))
    }

    @Test
    fun saveAsNameDefaultsAndValidationHandleBlankAndLongNames() {
        assertEquals("Classic Female Shape Copy", BodyShapeEditorLogic.defaultSaveAsName("Classic Female Shape"))
        assertEquals("Custom Shape", BodyShapeEditorLogic.defaultSaveAsName(null))
        assertEquals("Custom Shape", BodyShapeEditorLogic.defaultSaveAsName("   "))

        assertNull(BodyShapeEditorLogic.sanitizeSaveAsName("   "))
        assertEquals("My Shape", BodyShapeEditorLogic.sanitizeSaveAsName("  My Shape  "))
        val longName = "A".repeat(100)
        assertEquals(63, BodyShapeEditorLogic.sanitizeSaveAsName(longName)!!.length)
    }

    @Test
    fun unsavedChangesPromptTriggersOnlyWhenLeavingBodyShapeTabWhileDirty() {
        assertTrue(
            BodyShapeEditorLogic.shouldPromptOnTabSwitch(
                currentTab = 2,
                targetTab = 0,
                bodyShapeTabIndex = 2,
                hasUnsavedChanges = true,
            ),
        )
        assertFalse(
            BodyShapeEditorLogic.shouldPromptOnTabSwitch(
                currentTab = 2,
                targetTab = 2,
                bodyShapeTabIndex = 2,
                hasUnsavedChanges = true,
            ),
        )
        assertFalse(
            BodyShapeEditorLogic.shouldPromptOnTabSwitch(
                currentTab = 2,
                targetTab = 1,
                bodyShapeTabIndex = 2,
                hasUnsavedChanges = false,
            ),
        )
        assertFalse(
            BodyShapeEditorLogic.shouldPromptOnTabSwitch(
                currentTab = 0,
                targetTab = 2,
                bodyShapeTabIndex = 2,
                hasUnsavedChanges = true,
            ),
        )
    }

    @Test
    fun outfitsAppearanceScreenWiresSaveSaveAsCategoryChipsAndLivePreview() {
        val screenSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt").readText()
        assertTrue(screenSrc.contains("appearance_save"))
        assertTrue(screenSrc.contains("shape_save_as_new"))
        assertTrue(screenSrc.contains("shape_reset_defaults"))
        assertTrue(screenSrc.contains("appearance_shape_category_row"))
        assertTrue(screenSrc.contains("appearance_shape_cat_chip_"))
        assertTrue(screenSrc.contains("shape_open_live_preview"))
        assertTrue(screenSrc.contains("saveAndSyncShape("))
        assertTrue(screenSrc.contains("worldTool = \"BODY_SHAPE\""))

        val stringsXml = resolveAppFile("src/main/res/values/strings_settings.xml").readText()
        assertNotNull(stringsXml)
        assertTrue(stringsXml.contains("settings_outfits_appearance_live_shape_morphs"))
        assertTrue(stringsXml.contains("settings_outfits_appearance_live_3d_preview"))
        assertTrue(stringsXml.contains("settings_outfits_appearance_save_as_new_shape"))
        assertTrue(stringsXml.contains("settings_outfits_reset_shape_undo"))
    }

    @Test
    fun dragCoalescingRecordsSingleUndoStepForContinuousSliderDrag() {
        val avatarId = UUID.fromString("22222222-1111-4111-8111-111111111101")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val baseline = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 128.toByte() }
        var state = BodyShapeEditorState.initial(
            AvatarAppearanceState(avatarId = avatarId, visualParams = baseline, revision = 1L),
        )

        // Simulate a continuous multi-tick drag from 50% -> 60% -> 70% -> 80%.
        state = state.onSliderChanged(heightSpec, 0.60f)
        state = state.onSliderChanged(heightSpec, 0.70f)
        state = state.onSliderChanged(heightSpec, 0.80f)
        assertTrue("Drag anchor should be captured before pointer release", state.dragStartSnapshot != null)
        assertEquals("Undo stack should remain empty until drag finishes", 0, state.undoStack.size)

        state = state.onSliderDragFinished()
        assertNull("Drag anchor should clear on finish", state.dragStartSnapshot)
        assertEquals("Entire continuous drag must coalesce into 1 undo step", 1, state.undoStack.size)
        assertEquals((0.80f * 255f).roundToInt().toByte(), state.params[VisualParams.IDX_HEIGHT])

        // Single Undo reverts all the way back to the pre-drag baseline (128).
        state = state.onUndo()
        assertEquals(128.toByte(), state.params[VisualParams.IDX_HEIGHT])
        assertFalse("Undoing back to initial state should clear dirty flag", state.dirty)
        assertEquals(0, state.undoStack.size)
        assertEquals(1, state.redoStack.size)

        // Single Redo restores the post-drag value (80%).
        state = state.onRedo()
        assertEquals((0.80f * 255f).roundToInt().toByte(), state.params[VisualParams.IDX_HEIGHT])
        assertTrue(state.dirty)
        assertEquals(1, state.undoStack.size)
        assertEquals(0, state.redoStack.size)
    }

    @Test
    fun historyStacksAreBoundedToFiftyStepsForUndoAndRedo() {
        val avatarId = UUID.fromString("22222222-1111-4111-8111-111111111102")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val baseline = VisualParams.defaultParams()
        var state = BodyShapeEditorState.initial(
            AvatarAppearanceState(avatarId = avatarId, visualParams = baseline, revision = 1L),
        )

        // Commit 65 distinct edits -> undoStack caps at 50.
        for (i in 1..65) {
            state = state.onSliderCommitted(heightSpec, (i % 100) / 100f)
        }
        assertEquals(BodyShapeEditorState.MAX_HISTORY_STEPS, state.undoStack.size)
        assertEquals(0, state.redoStack.size)

        // Undo all 50 steps -> redoStack caps at 50 and undoStack empties.
        for (i in 1..60) {
            state = state.onUndo()
        }
        assertEquals(0, state.undoStack.size)
        assertEquals(BodyShapeEditorState.MAX_HISTORY_STEPS, state.redoStack.size)

        // Redo all 50 steps -> undoStack returns to 50 and redoStack empties.
        for (i in 1..60) {
            state = state.onRedo()
        }
        assertEquals(BodyShapeEditorState.MAX_HISTORY_STEPS, state.undoStack.size)
        assertEquals(0, state.redoStack.size)
    }

    @Test
    fun singleSliderBaselineResetRestoresOnlyThatSliderAndRecordsOneUndoStep() {
        val avatarId = UUID.fromString("22222222-1111-4111-8111-111111111103")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val headSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEAD_SIZE }
        val baseline = VisualParams.defaultParams().also {
            it[VisualParams.IDX_HEIGHT] = 100.toByte()
            it[VisualParams.IDX_HEAD_SIZE] = 140.toByte()
        }
        var state = BodyShapeEditorState.initial(
            AvatarAppearanceState(avatarId = avatarId, visualParams = baseline, revision = 1L),
        )

        state = state.onSliderCommitted(heightSpec, 0.90f)
        state = state.onSliderCommitted(headSpec, 0.20f)
        val editedHeadByte = state.params[VisualParams.IDX_HEAD_SIZE]
        assertTrue(state.isSliderModifiedFromBaseline(heightSpec))
        assertTrue(state.isSliderModifiedFromBaseline(headSpec))
        assertEquals(2, state.undoStack.size)

        // Reset only Height to baseline -> Head Size stays edited and 1 undo step is recorded.
        state = state.onResetSliderToBaseline(heightSpec)
        assertEquals(100.toByte(), state.params[VisualParams.IDX_HEIGHT])
        assertEquals(editedHeadByte, state.params[VisualParams.IDX_HEAD_SIZE])
        assertFalse(state.isSliderModifiedFromBaseline(heightSpec))
        assertTrue(state.isSliderModifiedFromBaseline(headSpec))
        assertTrue(state.dirty)
        assertEquals(3, state.undoStack.size)

        // Undoing the reset brings Height back to 0.90f.
        state = state.onUndo()
        assertEquals((0.90f * 255f).roundToInt().toByte(), state.params[VisualParams.IDX_HEIGHT])
        assertEquals(editedHeadByte, state.params[VisualParams.IDX_HEAD_SIZE])

        // Resetting both sliders back to baseline clears dirty state.
        state = state.onResetSliderToBaseline(heightSpec)
        state = state.onResetSliderToBaseline(headSpec)
        assertFalse(state.isSliderModifiedFromBaseline(heightSpec))
        assertFalse(state.isSliderModifiedFromBaseline(headSpec))
        assertFalse(state.hasAnyDirty)
    }

    @Test
    fun newEditClearsRedoStackAndSyncOrDiscardResetsHistoryAndCompare() {
        val avatarId = UUID.fromString("22222222-1111-4111-8111-111111111104")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val baseline = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 120.toByte() }
        var state = BodyShapeEditorState.initial(
            AvatarAppearanceState(avatarId = avatarId, visualParams = baseline, revision = 1L),
        )

        state = state.onSliderCommitted(heightSpec, 0.70f)
        state = state.onSliderCommitted(heightSpec, 0.85f)
        state = state.onUndo()
        assertEquals(1, state.redoStack.size)

        // New edit clears redoStack.
        state = state.onSliderCommitted(heightSpec, 0.30f)
        assertEquals(0, state.redoStack.size)
        assertFalse(state.canRedo)

        // Sync to grid clears undoStack, redoStack, and comparingBaseline.
        state = state.onToggleCompareBaseline()
        assertTrue(state.comparingBaseline)
        val synced = state.onSyncedToGrid()
        assertTrue(synced.undoStack.isEmpty())
        assertTrue(synced.redoStack.isEmpty())
        assertFalse(synced.comparingBaseline)

        // Discard all clears undoStack, redoStack, and comparingBaseline.
        val discarded = state.onDiscardAll()
        assertTrue(discarded.undoStack.isEmpty())
        assertTrue(discarded.redoStack.isEmpty())
        assertFalse(discarded.comparingBaseline)
    }

    @Test
    fun comparingBaselineIsIsolatedFromDirtySlotsAndHistory() {
        val avatarId = UUID.fromString("22222222-1111-4111-8111-111111111105")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val baseline = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 110.toByte() }
        var state = BodyShapeEditorState.initial(
            AvatarAppearanceState(avatarId = avatarId, visualParams = baseline, revision = 1L),
        )

        state = state.onSliderCommitted(heightSpec, 0.80f)
        val editedByte = state.params[VisualParams.IDX_HEIGHT]
        val expectedDirtySlots = setOf(WearableType.SHAPE to null)
        assertEquals(expectedDirtySlots, state.dirtySlots)
        assertEquals(1, state.undoStack.size)

        // Toggling Compare shows baseline in previewParams without losing edits, dirtySlots, or history.
        state = state.onToggleCompareBaseline()
        assertTrue(state.comparingBaseline)
        assertEquals(110.toByte(), state.previewParams[VisualParams.IDX_HEIGHT])
        assertEquals(editedByte, state.params[VisualParams.IDX_HEIGHT])
        assertEquals(expectedDirtySlots, state.dirtySlots)
        assertTrue(state.hasAnyDirty)
        assertEquals(1, state.undoStack.size)

        // Toggling Compare off restores live edited previewParams.
        state = state.onToggleCompareBaseline()
        assertFalse(state.comparingBaseline)
        assertEquals(editedByte, state.previewParams[VisualParams.IDX_HEIGHT])
        assertEquals(expectedDirtySlots, state.dirtySlots)
    }

    @Test
    fun numericInputParserClampsPercentAndSignedMetersRanges() {
        assertEquals(0.75f, AccessibleControlsDefaults.parseSliderNumericInput("75", SliderNumericInputMode.INTEGER_0_TO_100)!!, 1e-4f)
        assertEquals(0.0f, AccessibleControlsDefaults.parseSliderNumericInput("-15", SliderNumericInputMode.INTEGER_0_TO_100)!!, 1e-4f)
        assertEquals(1.0f, AccessibleControlsDefaults.parseSliderNumericInput("250", SliderNumericInputMode.INTEGER_0_TO_100)!!, 1e-4f)
        assertNull(AccessibleControlsDefaults.parseSliderNumericInput("   ", SliderNumericInputMode.INTEGER_0_TO_100))

        assertEquals(0.5f, AccessibleControlsDefaults.parseSliderNumericInput("0.00", SliderNumericInputMode.SIGNED_METERS_2M)!!, 1e-4f)
        assertEquals(1.0f, AccessibleControlsDefaults.parseSliderNumericInput("3.5", SliderNumericInputMode.SIGNED_METERS_2M)!!, 1e-4f)
        assertEquals(0.0f, AccessibleControlsDefaults.parseSliderNumericInput("-5.0", SliderNumericInputMode.SIGNED_METERS_2M)!!, 1e-4f)
        assertEquals(0.75f, AccessibleControlsDefaults.parseSliderNumericInput("+1.00", SliderNumericInputMode.SIGNED_METERS_2M)!!, 1e-4f)
    }

    @Test
    fun numericInputFormatsParsesAndFiltersAcrossGermanFrenchAndArabicLocales() {
        val arLocale = Locale.forLanguageTag("ar")
        val arEgLocale = Locale.forLanguageTag("ar-EG")

        // German and French use comma decimal separators for SIGNED_METERS_2M.
        assertEquals("1,00", AccessibleControlsDefaults.formatSliderNumericInput(0.75f, SliderNumericInputMode.SIGNED_METERS_2M, Locale.GERMANY))
        assertEquals("-1,00", AccessibleControlsDefaults.formatSliderNumericInput(0.25f, SliderNumericInputMode.SIGNED_METERS_2M, Locale.FRANCE))
        assertEquals("0,00", AccessibleControlsDefaults.formatSliderNumericInput(0.501f, SliderNumericInputMode.SIGNED_METERS_2M, Locale.GERMANY))

        // Arabic locale formats and round-trips cleanly.
        val formattedAr = AccessibleControlsDefaults.formatSliderNumericInput(0.75f, SliderNumericInputMode.SIGNED_METERS_2M, arLocale)
        assertEquals(String.format(arLocale, "%.2f", 1.0f), formattedAr)
        assertEquals(0.75f, AccessibleControlsDefaults.parseSliderNumericInput(formattedAr, SliderNumericInputMode.SIGNED_METERS_2M, arLocale)!!, 1e-4f)

        val formattedArEg = AccessibleControlsDefaults.formatSliderNumericInput(0.25f, SliderNumericInputMode.SIGNED_METERS_2M, arEgLocale)
        assertEquals(String.format(arEgLocale, "%.2f", -1.0f), formattedArEg)
        assertEquals(0.25f, AccessibleControlsDefaults.parseSliderNumericInput(formattedArEg, SliderNumericInputMode.SIGNED_METERS_2M, arEgLocale)!!, 1e-4f)

        // Parsing accepts German/French comma, Unicode minus, Arabic-Indic digits, Arabic decimal separator, and directional marks.
        assertEquals(0.75f, AccessibleControlsDefaults.parseSliderNumericInput("1,00", SliderNumericInputMode.SIGNED_METERS_2M, Locale.GERMANY)!!, 1e-4f)
        assertEquals(0.25f, AccessibleControlsDefaults.parseSliderNumericInput("\u22121,00", SliderNumericInputMode.SIGNED_METERS_2M, Locale.FRANCE)!!, 1e-4f)
        assertEquals(0.75f, AccessibleControlsDefaults.parseSliderNumericInput("\u200F١٫٠٠\u200E", SliderNumericInputMode.SIGNED_METERS_2M, arLocale)!!, 1e-4f)
        assertEquals(0.25f, AccessibleControlsDefaults.parseSliderNumericInput("\u061C\u2212١٫٠٠", SliderNumericInputMode.SIGNED_METERS_2M, arLocale)!!, 1e-4f)
        assertEquals(0.75f, AccessibleControlsDefaults.parseSliderNumericInput("٧٥", SliderNumericInputMode.INTEGER_0_TO_100, arLocale)!!, 1e-4f)

        // Inline text filter preserves localized signs/separators and strips directional marks before maxLen.
        val pastedRtl = "\u200F\u200F\u061C\u2212١٫٢٥\u200E"
        val filteredRtl = AccessibleControlsDefaults.filterSliderNumericInput(pastedRtl, SliderNumericInputMode.SIGNED_METERS_2M, arLocale)
        assertEquals("\u2212١٫٢٥", filteredRtl)
        assertEquals(0.1875f, AccessibleControlsDefaults.parseSliderNumericInput(filteredRtl, SliderNumericInputMode.SIGNED_METERS_2M, arLocale)!!, 1e-4f)

        assertEquals("\u22121,25", AccessibleControlsDefaults.filterSliderNumericInput(" \u22121,25 m ", SliderNumericInputMode.SIGNED_METERS_2M, Locale.GERMANY))
        assertEquals("٧٥٥", AccessibleControlsDefaults.filterSliderNumericInput("\u200F٧٥٫٥\u200E", SliderNumericInputMode.INTEGER_0_TO_100, arLocale))
        assertEquals("\u2212٧٥", AccessibleControlsDefaults.filterSliderNumericInput("\u200F\u200F\u2212٧٥\u200E", SliderNumericInputMode.INTEGER_0_TO_100, arLocale))
    }

    @Test
    fun shapeUndoRedoAfterSavingNonShapeWearablesPreservesSavedSkinAndClothing() {
        val avatarId = UUID.fromString("22222222-1111-4111-8111-111111111111")
        val shapeId = UUID.fromString("33333333-1111-4111-8111-111111111101")
        val skinId = UUID.fromString("33333333-1111-4111-8111-111111111102")
        val shirtId = UUID.fromString("33333333-1111-4111-8111-111111111103")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val skinSpec = VisualParams.slidersFor(WearableType.SKIN).first { it.paramIndex >= 0 }
        val shirtSpec = VisualParams.slidersFor(WearableType.SHIRT).first { it.paramIndex >= 0 }

        val initialParams = VisualParams.defaultParams().also {
            it[heightSpec.paramIndex] = 110.toByte()
            it[skinSpec.paramIndex] = 80.toByte()
            it[shirtSpec.paramIndex] = 90.toByte()
        }
        val savedShape = LLWearable.createDefault(WearableType.SHAPE, "Base Shape", seedVisualParams = initialParams)
        val savedSkin = LLWearable.createDefault(WearableType.SKIN, "Base Skin", seedVisualParams = initialParams)
        val savedShirt = LLWearable.createDefault(WearableType.SHIRT, "Base Shirt", seedVisualParams = initialParams)

        var state = BodyShapeEditorState.initial(
            AvatarAppearanceState(avatarId = avatarId, visualParams = initialParams, revision = 1L),
        )
            .onWearableLoaded(WearableType.SHAPE, savedShape, shapeId)
            .onWearableLoaded(WearableType.SKIN, savedSkin, skinId)
            .onWearableLoaded(WearableType.SHIRT, savedShirt, shirtId)

        val baselineHeightByte = state.params[heightSpec.paramIndex]

        // 1. Edit Shape.
        state = state.onSliderCommitted(heightSpec, 0.80f, itemId = shapeId)
        val editedHeightByte = state.params[heightSpec.paramIndex]

        // 2. Edit and save Skin while Shape remains dirty.
        val editedSkin = savedSkin.withSliderNormalized(skinSpec, 0.90f)
        val paramsWithSkin = VisualParams.writeSlider(state.params, skinSpec, 0.90f)
        state = state.onWearableEdited(WearableType.SKIN, editedSkin, paramsWithSkin, skinId)
        val savedSkinByte = state.params[skinSpec.paramIndex]
        state = state.onWearableSaved(WearableType.SKIN, editedSkin, itemId = skinId)

        // 3. Edit and save Shirt while Shape remains dirty.
        val editedShirt = savedShirt.withSliderNormalized(shirtSpec, 0.85f)
        val paramsWithShirt = VisualParams.writeSlider(state.params, shirtSpec, 0.85f)
        state = state.onWearableEdited(WearableType.SHIRT, editedShirt, paramsWithShirt, shirtId)
        val savedShirtByte = state.params[shirtSpec.paramIndex]
        state = state.onWearableSaved(WearableType.SHIRT, editedShirt, itemId = shirtId)

        assertEquals(setOf(WearableType.SHAPE to shapeId), state.dirtySlots)
        assertTrue(state.canUndo)

        // 4. Undo Shape -> only Shape reverts; saved Skin & Shirt remain intact and clean.
        state = state.onUndo()
        assertEquals(baselineHeightByte, state.params[heightSpec.paramIndex])
        assertEquals(savedSkinByte, state.params[skinSpec.paramIndex])
        assertEquals(savedShirtByte, state.params[shirtSpec.paramIndex])
        assertEquals(savedSkinByte, state.baselineParams!![skinSpec.paramIndex])
        assertEquals(savedShirtByte, state.baselineParams[shirtSpec.paramIndex])
        assertEquals(editedSkin, state.draftWearables[WearableType.SKIN to skinId])
        assertEquals(editedShirt, state.draftWearables[WearableType.SHIRT to shirtId])
        assertEquals(emptySet<Pair<WearableType, UUID?>>(), state.dirtySlots)
        assertFalse(state.dirty)
        assertFalse(state.hasAnyDirty)
        assertFalse(state.canRevert)
        assertFalse(state.canCompare)

        // 5. Redo Shape -> Shape edit returns; saved Skin & Shirt remain untouched.
        state = state.onRedo()
        assertEquals(editedHeightByte, state.params[heightSpec.paramIndex])
        assertEquals(savedSkinByte, state.params[skinSpec.paramIndex])
        assertEquals(savedShirtByte, state.params[shirtSpec.paramIndex])
        assertEquals(savedSkinByte, state.baselineParams!![skinSpec.paramIndex])
        assertEquals(savedShirtByte, state.baselineParams[shirtSpec.paramIndex])
        assertEquals(editedSkin, state.draftWearables[WearableType.SKIN to skinId])
        assertEquals(editedShirt, state.draftWearables[WearableType.SHIRT to shirtId])
        assertEquals(setOf(WearableType.SHAPE to shapeId), state.dirtySlots)
        assertTrue(state.dirty)
        assertTrue(state.canRevert)
        assertTrue(state.canCompare)
    }

    @Test
    fun shapeUndoRedoAfterDiscardingNonShapeDraftDoesNotRestoreDiscardedWearable() {
        val avatarId = UUID.fromString("22222222-1111-4111-8111-111111111112")
        val shapeId = UUID.fromString("33333333-1111-4111-8111-111111111104")
        val skinId = UUID.fromString("33333333-1111-4111-8111-111111111105")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val skinSpec = VisualParams.slidersFor(WearableType.SKIN).first { it.paramIndex >= 0 }

        val initialParams = VisualParams.defaultParams().also {
            it[heightSpec.paramIndex] = 115.toByte()
            it[skinSpec.paramIndex] = 70.toByte()
        }
        val savedShape = LLWearable.createDefault(WearableType.SHAPE, "Base Shape", seedVisualParams = initialParams)
        val savedSkin = LLWearable.createDefault(WearableType.SKIN, "Base Skin", seedVisualParams = initialParams)

        var state = BodyShapeEditorState.initial(
            AvatarAppearanceState(avatarId = avatarId, visualParams = initialParams, revision = 1L),
        )
            .onWearableLoaded(WearableType.SHAPE, savedShape, shapeId)
            .onWearableLoaded(WearableType.SKIN, savedSkin, skinId)

        val baselineHeightByte = state.params[heightSpec.paramIndex]
        val baselineSkinByte = state.params[skinSpec.paramIndex]

        // 1. Edit Skin first so a naive cross-slot snapshot would capture the dirty Skin draft.
        val editedSkin = savedSkin.withSliderNormalized(skinSpec, 0.92f)
        state = state.onWearableEdited(
            WearableType.SKIN,
            editedSkin,
            VisualParams.writeSlider(state.params, skinSpec, 0.92f),
            skinId,
        )

        // 2. Edit Shape (both committed step and in-progress drag anchor).
        state = state.onSliderCommitted(heightSpec, 0.72f, itemId = shapeId)
        val firstShapeByte = state.params[heightSpec.paramIndex]
        state = state.onSliderChanged(heightSpec, 0.90f, itemId = shapeId)
        val secondShapeByte = state.params[heightSpec.paramIndex]

        // 3. Discard Skin draft while Shape remains dirty.
        state = state.onWearableDiscarded(WearableType.SKIN, skinId)
        assertEquals(baselineSkinByte, state.params[skinSpec.paramIndex])
        assertEquals(savedSkin, state.draftWearables[WearableType.SKIN to skinId])
        assertEquals(setOf(WearableType.SHAPE to shapeId), state.dirtySlots)

        // 4. Undo active drag and committed edit -> Skin stays discarded at baseline.
        state = state.onUndo()
        assertEquals(firstShapeByte, state.params[heightSpec.paramIndex])
        assertEquals(baselineSkinByte, state.params[skinSpec.paramIndex])
        assertEquals(savedSkin, state.draftWearables[WearableType.SKIN to skinId])
        assertEquals(setOf(WearableType.SHAPE to shapeId), state.dirtySlots)

        state = state.onUndo()
        assertEquals(baselineHeightByte, state.params[heightSpec.paramIndex])
        assertEquals(baselineSkinByte, state.params[skinSpec.paramIndex])
        assertEquals(savedSkin, state.draftWearables[WearableType.SKIN to skinId])
        assertEquals(emptySet<Pair<WearableType, UUID?>>(), state.dirtySlots)
        assertFalse(state.dirty)
        assertFalse(state.canRevert)
        assertFalse(state.canCompare)

        // 5. Redo restores Shape steps without resurrecting the discarded Skin draft.
        state = state.onRedo()
        state = state.onRedo()
        assertEquals(secondShapeByte, state.params[heightSpec.paramIndex])
        assertEquals(baselineSkinByte, state.params[skinSpec.paramIndex])
        assertEquals(savedSkin, state.draftWearables[WearableType.SKIN to skinId])
        assertEquals(setOf(WearableType.SHAPE to shapeId), state.dirtySlots)
        assertTrue(state.dirty)
    }

    @Test
    fun shapeUndoToBaselineWhileNonShapeWearableRemainsDirtyPreservesNonShapeStateAndDirtyFlags() {
        val avatarId = UUID.fromString("22222222-1111-4111-8111-111111111113")
        val shapeId = UUID.fromString("33333333-1111-4111-8111-111111111106")
        val skinId = UUID.fromString("33333333-1111-4111-8111-111111111107")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val skinSpec = VisualParams.slidersFor(WearableType.SKIN).first { it.paramIndex >= 0 }

        val initialParams = VisualParams.defaultParams().also {
            it[heightSpec.paramIndex] = 120.toByte()
            it[skinSpec.paramIndex] = 65.toByte()
        }
        val savedShape = LLWearable.createDefault(WearableType.SHAPE, "Base Shape", seedVisualParams = initialParams)
        val savedSkin = LLWearable.createDefault(WearableType.SKIN, "Base Skin", seedVisualParams = initialParams)

        var state = BodyShapeEditorState.initial(
            AvatarAppearanceState(avatarId = avatarId, visualParams = initialParams, revision = 1L),
        )
            .onWearableLoaded(WearableType.SHAPE, savedShape, shapeId)
            .onWearableLoaded(WearableType.SKIN, savedSkin, skinId)

        val baselineHeightByte = state.params[heightSpec.paramIndex]

        // Edit Shape, then edit Skin and leave Skin dirty.
        state = state.onSliderCommitted(heightSpec, 0.82f, itemId = shapeId)
        val editedHeightByte = state.params[heightSpec.paramIndex]
        val editedSkin = savedSkin.withSliderNormalized(skinSpec, 0.94f)
        state = state.onWearableEdited(
            WearableType.SKIN,
            editedSkin,
            VisualParams.writeSlider(state.params, skinSpec, 0.94f),
            skinId,
        )
        val editedSkinByte = state.params[skinSpec.paramIndex]

        // Undo Shape back to baseline while Skin is still dirty.
        state = state.onUndo()
        assertEquals(baselineHeightByte, state.params[heightSpec.paramIndex])
        assertEquals(editedSkinByte, state.params[skinSpec.paramIndex])
        assertEquals(editedSkin, state.draftWearables[WearableType.SKIN to skinId])
        assertEquals(setOf(WearableType.SKIN to skinId), state.dirtySlots)
        assertTrue(state.dirty)
        assertTrue(state.hasAnyDirty)
        assertTrue(state.canRevert)
        assertTrue(state.canCompare)

        // Redo Shape restores Shape dirty state alongside Skin.
        state = state.onRedo()
        assertEquals(editedHeightByte, state.params[heightSpec.paramIndex])
        assertEquals(editedSkinByte, state.params[skinSpec.paramIndex])
        assertEquals(editedSkin, state.draftWearables[WearableType.SKIN to skinId])
        assertEquals(setOf(WearableType.SHAPE to shapeId, WearableType.SKIN to skinId), state.dirtySlots)
        assertTrue(state.dirty)
        assertTrue(state.hasAnyDirty)
    }

    @Test
    fun shapeUndoRebuildsShapeDraftFromSavedWearableWhenEditPrecededLoad() {
        val avatarId = UUID.fromString("22222222-1111-4111-8111-111111111114")
        val shapeId = UUID.fromString("33333333-1111-4111-8111-111111111108")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val initialParams = VisualParams.defaultParams().also { it[heightSpec.paramIndex] = 105.toByte() }
        val savedShape = LLWearable.createDefault(WearableType.SHAPE, "Loaded Shape", seedVisualParams = initialParams)

        // Edit before onWearableLoaded(SHAPE) completes -> snapshot has null shape draft.
        var state = BodyShapeEditorState.initial(
            AvatarAppearanceState(avatarId = avatarId, visualParams = initialParams, revision = 1L),
        )
        state = state.onSliderCommitted(heightSpec, 0.85f)
        state = state.onWearableLoaded(WearableType.SHAPE, savedShape, shapeId)

        // Undo restores baseline params and rebuilds the shape draft aligned with params.
        state = state.onUndo()
        assertEquals(105.toByte(), state.params[heightSpec.paramIndex])
        val restoredDraft = state.draftWearables[WearableType.SHAPE to shapeId]
        assertNotNull(restoredDraft)
        assertEquals(
            VisualParams.readSlider(state.params, heightSpec),
            restoredDraft!!.readSliderNormalized(heightSpec),
            0.01f,
        )
        assertEquals(emptySet<Pair<WearableType, UUID?>>(), state.dirtySlots)
        assertFalse(state.dirty)
    }

    @Test
    fun nonShapeSliderAndWearableTransitionsDoNotRecordShapeHistoryOrClearRedo() {
        val avatarId = UUID.fromString("22222222-1111-4111-8111-111111111115")
        val shapeId = UUID.fromString("33333333-1111-4111-8111-111111111109")
        val skinId = UUID.fromString("33333333-1111-4111-8111-111111111110")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val skinSpec = VisualParams.slidersFor(WearableType.SKIN).first { it.paramIndex >= 0 }

        val initialParams = VisualParams.defaultParams().also {
            it[heightSpec.paramIndex] = 128.toByte()
            it[skinSpec.paramIndex] = 90.toByte()
        }
        val savedShape = LLWearable.createDefault(WearableType.SHAPE, "Base Shape", seedVisualParams = initialParams)
        val savedSkin = LLWearable.createDefault(WearableType.SKIN, "Base Skin", seedVisualParams = initialParams)

        var state = BodyShapeEditorState.initial(
            AvatarAppearanceState(avatarId = avatarId, visualParams = initialParams, revision = 1L),
        )
            .onWearableLoaded(WearableType.SHAPE, savedShape, shapeId)
            .onWearableLoaded(WearableType.SKIN, savedSkin, skinId)

        // Create a redo step on Shape.
        state = state.onSliderCommitted(heightSpec, 0.78f, itemId = shapeId)
        state = state.onUndo()
        assertEquals(0, state.undoStack.size)
        assertEquals(1, state.redoStack.size)

        // Non-shape slider drag/commit/reset and wearable edit must not record shape history or clear redoStack.
        state = state.onSliderChanged(skinSpec, 0.80f, itemId = skinId)
        assertNull(state.dragStartSnapshot)
        state = state.onSliderDragFinished()
        assertEquals(0, state.undoStack.size)
        assertEquals(1, state.redoStack.size)

        state = state.onSliderCommitted(skinSpec, 0.88f, itemId = skinId)
        assertEquals(0, state.undoStack.size)
        assertEquals(1, state.redoStack.size)

        state = state.onResetSliderToBaseline(skinSpec, itemId = skinId)
        assertEquals(0, state.undoStack.size)
        assertEquals(1, state.redoStack.size)

        val editedSkin = savedSkin.withSliderNormalized(skinSpec, 0.95f)
        state = state.onWearableEdited(
            WearableType.SKIN,
            editedSkin,
            VisualParams.writeSlider(state.params, skinSpec, 0.95f),
            skinId,
        )
        assertEquals(0, state.undoStack.size)
        assertEquals(1, state.redoStack.size)

        // Saving or discarding Skin when remainingDirty becomes empty preserves Shape redoStack and clears comparingBaseline.
        state = state.onToggleCompareBaseline()
        assertTrue(state.comparingBaseline)
        val afterSave = state.onWearableSaved(WearableType.SKIN, editedSkin, itemId = skinId)
        assertEquals(1, afterSave.redoStack.size)
        assertFalse(afterSave.comparingBaseline)

        val afterDiscard = state.onWearableDiscarded(WearableType.SKIN, skinId)
        assertEquals(1, afterDiscard.redoStack.size)
        assertFalse(afterDiscard.comparingBaseline)
    }
}
