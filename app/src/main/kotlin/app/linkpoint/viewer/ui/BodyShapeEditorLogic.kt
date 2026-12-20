package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.ShapeSliderSpec
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.viewer.R
import java.util.UUID

/** Pending navigation or reset action paused by the unsaved-changes confirmation dialog. */
sealed class PendingShapeLeaveAction {
    data class SwitchTab(
        val targetTab: Int,
    ) : PendingShapeLeaveAction()

    data object ResetNeutral : PendingShapeLeaveAction()
}

/**
 * Pure-Kotlin state and decision helpers for [OutfitsAppearanceScreen]'s Body Shape editor.
 */
object BodyShapeEditorLogic {
    /** Ordered category chip list exposed in the Body Shape studio. */
    val categories: List<String> = VisualParams.SLIDER_CATEGORIES

    /** Filter [VisualParams.EDITABLE_SLIDERS] to the selected [category]. */
    fun slidersForCategory(category: String): List<ShapeSliderSpec> = VisualParams.slidersForCategory(category)

    /** Return sliders for [slot] filtered to match avatar sex [isMale]. */
    fun slidersForSlotAndSex(
        slot: WearableType,
        isMale: Boolean,
    ): List<ShapeSliderSpec> = VisualParams.filterSlidersForSex(VisualParams.slidersFor(slot), isMale)

    /** Group sliders for [slot] by display category, filtered to match avatar sex [isMale]. */
    fun groupedSlidersForSlot(
        slot: WearableType,
        isMale: Boolean,
    ): Map<String, List<ShapeSliderSpec>> = slidersForSlotAndSex(slot, isMale).groupBy { it.category }

    /**
     * Derive visible sliders from [slot], [selectedCategory], [query], and avatar sex [isMale].
     * Always incorporates [slot] so switching from Skin/Clothing back to Shape never returns stale
     * or empty results.
     */
    fun visibleSliders(
        slot: WearableType,
        selectedCategory: String,
        query: String,
        isMale: Boolean,
    ): List<ShapeSliderSpec> {
        val slotSliders = slidersForSlotAndSex(slot, isMale)
        val trimmed = query.trim()
        return when {
            trimmed.isNotEmpty() -> slotSliders.filter { spec ->
                spec.label.contains(trimmed, ignoreCase = true) ||
                    spec.category.contains(trimmed, ignoreCase = true)
            }

            slot == WearableType.SHAPE -> slotSliders.filter { it.category == selectedCategory }

            else -> slotSliders
        }
    }

    /** Derive visible sliders grouped by category from [slot], [selectedCategory], [query], and [isMale]. */
    fun visibleGroupedSliders(
        slot: WearableType,
        selectedCategory: String,
        query: String,
        isMale: Boolean,
    ): Map<String, List<ShapeSliderSpec>> {
        val slotSliders = slidersForSlotAndSex(slot, isMale)
        val trimmed = query.trim()
        return when {
            trimmed.isNotEmpty() -> filterShapeSliders(slotSliders, trimmed)

            slot == WearableType.SHAPE -> {
                val catSliders = slotSliders.filter { it.category == selectedCategory }
                if (catSliders.isEmpty()) emptyMap() else mapOf(selectedCategory to catSliders)
            }

            else -> slotSliders.groupBy { it.category }
        }
    }

    /**
     * Resolve the normalized `0f..1f` slider value for [spec] from [activeWearable], falling back
     * to [VisualParams.readSlider] on [params] when [activeWearable] is null or omits
     * [ShapeSliderSpec.wearableParamId].
     */
    fun resolveSliderNormalized(
        activeWearable: LLWearable?,
        params: ByteArray,
        spec: ShapeSliderSpec,
    ): Float = activeWearable?.readSliderNormalizedOrNull(spec) ?: VisualParams.readSlider(params, spec)

    /** True when the Appearance editor's in-place Save button should be enabled (blocks on load failure). */
    internal fun canSaveWearableInPlace(
        loadState: WearableLoadState?,
        isSlotDirty: Boolean,
        canModify: Boolean,
        hasRequiredCap: Boolean,
        saving: Boolean,
        syncActive: Boolean,
    ): Boolean = loadState is WearableLoadState.Loaded &&
        isSlotDirty &&
        canModify &&
        hasRequiredCap &&
        !saving &&
        !syncActive

    /** True when the Appearance editor's wearable parameter sliders and shape reset should be enabled. */
    internal fun canEditWearableSliders(
        loadState: WearableLoadState?,
        hasActiveWearable: Boolean,
        saving: Boolean,
        syncActive: Boolean,
    ): Boolean = loadState is WearableLoadState.Loaded &&
        hasActiveWearable &&
        !saving &&
        !syncActive

    /** True when the Appearance editor's Save As Copy / Save as New Shape button should be enabled. */
    internal fun canSaveWearableAsCopy(
        isConnected: Boolean,
        selectedSlot: WearableType,
        hasActiveWearable: Boolean,
        loading: Boolean,
        saving: Boolean,
        syncActive: Boolean,
    ): Boolean = isConnected &&
        !loading &&
        !saving &&
        !syncActive &&
        (selectedSlot == WearableType.SHAPE || hasActiveWearable)

    /** True when the Save As Copy confirmation dialog's confirm button should be enabled. */
    internal fun canConfirmWearableCopySave(
        isConnected: Boolean,
        hasActiveWearable: Boolean,
        saving: Boolean,
        syncActive: Boolean,
    ): Boolean = isConnected &&
        hasActiveWearable &&
        !saving &&
        !syncActive

    /** True when the Appearance editor's texture Pick button and texture dialog apply/clear actions should be enabled. */
    internal fun canEditWearableTextures(
        hasActiveWearable: Boolean,
        saving: Boolean,
        syncActive: Boolean,
    ): Boolean = hasActiveWearable &&
        !saving &&
        !syncActive

    /** True when Body Shape Studio's parameter sliders should be enabled. */
    internal fun canEditBodyShapeSliders(
        hydrated: Boolean,
        isSyncInProgress: Boolean,
    ): Boolean = hydrated && !isSyncInProgress

    /**
     * True when [AppearanceEditorTab]'s fetch effect can skip reloading [slot]/[itemId] because
     * the slot already has a loaded, active dirty draft. A dirty slot whose previous load was
     * cancelled (still [WearableLoadState.Loading]), failed, or lacks an active wearable must
     * still fetch so sliders and reset do not remain permanently locked.
     */
    internal fun shouldSkipWearableFetch(
        state: BodyShapeEditorState,
        slot: WearableType,
        itemId: UUID? = null,
    ): Boolean = state.isSlotDirty(slot, itemId) &&
        state.loadStateFor(slot, itemId) is WearableLoadState.Loaded &&
        state.activeWearableFor(slot, itemId) != null

    /** Localized caption indicating which sex-specific sliders are currently shown. */
    @StringRes
    fun sexFilterCaptionRes(isMale: Boolean): Int = if (isMale) {
        R.string.settings_outfits_appearance_showing_male_sliders
    } else {
        R.string.settings_outfits_appearance_showing_female_sliders
    }

    /**
     * Optional localized summary note for a wearable slider, or `null` when no extra note applies.
     *
     * Classic-morph-only shape sliders persist in `LLWearable` assets and 249-byte wire params,
     * but do not deform the local joint-skinned preview mesh.
     */
    @StringRes
    fun sliderSummaryRes(spec: ShapeSliderSpec): Int? = if (
        spec.wearableType == WearableType.SHAPE &&
        !spec.hasLocalVisualEffect
    ) {
        R.string.settings_outfits_appearance_classic_morph_no_preview
    } else {
        null
    }

    /** True when any editable slider byte differs between [current] and [savedBaseline]. */
    fun hasUnsavedChanges(
        current: ByteArray,
        savedBaseline: ByteArray,
    ): Boolean {
        for (spec in VisualParams.EDITABLE_SLIDERS) {
            val idx = spec.paramIndex
            val curByte = if (idx in current.indices) current[idx].toInt() and 0xFF else -1
            val baseByte = if (idx in savedBaseline.indices) savedBaseline[idx].toInt() and 0xFF else -1
            if (curByte != baseByte) return true
        }
        return false
    }

    /** True when the in-place Save button should be enabled. */
    fun canSaveInPlace(
        hasUnsavedChanges: Boolean,
        canModifyWornShape: Boolean,
        saving: Boolean,
    ): Boolean = hasUnsavedChanges && canModifyWornShape && !saving

    /** True when Save As should be visually emphasized (e.g. worn shape is no-modify). */
    fun shouldHighlightSaveAs(
        canModifyWornShape: Boolean,
        hasUnsavedChanges: Boolean,
    ): Boolean = !canModifyWornShape || !hasUnsavedChanges

    /** Build a default Save As shape name from the currently worn shape name. */
    fun defaultSaveAsName(currentShapeName: String?): String {
        val clean = currentShapeName?.trim().orEmpty()
        return if (clean.isEmpty()) "Custom Shape" else "${clean.take(56)} Copy"
    }

    /** Normalize a user-entered Save As name; returns null if blank. */
    fun sanitizeSaveAsName(raw: String): String? = raw.trim().take(63).takeIf { it.isNotEmpty() }

    /** Decide whether switching from [currentTab] to [targetTab] requires an unsaved-changes prompt. */
    fun shouldPromptOnTabSwitch(
        currentTab: Int,
        targetTab: Int,
        bodyShapeTabIndex: Int,
        hasUnsavedChanges: Boolean,
    ): Boolean = currentTab == bodyShapeTabIndex && targetTab != bodyShapeTabIndex && hasUnsavedChanges

    /** Resolve the localized `@StringRes` label for a [VisualParams.SLIDER_CATEGORIES] entry. */
    @StringRes
    fun categoryLabelRes(category: String): Int = when (category) {
        "Body" -> R.string.settings_outfits_appearance_shape_category_body
        "Torso" -> R.string.settings_outfits_appearance_shape_category_torso
        "Legs" -> R.string.settings_outfits_appearance_shape_category_legs
        "Arms" -> R.string.settings_outfits_appearance_shape_category_arms
        "Head" -> R.string.settings_outfits_appearance_shape_category_head
        "Eyes" -> R.string.settings_outfits_appearance_shape_category_eyes
        "Ears" -> R.string.settings_outfits_appearance_shape_category_ears
        "Nose" -> R.string.settings_outfits_appearance_shape_category_nose
        "Mouth" -> R.string.settings_outfits_appearance_shape_category_mouth
        "Chin" -> R.string.settings_outfits_appearance_shape_category_chin
        "Extremities" -> R.string.settings_outfits_appearance_shape_category_extremities
        else -> R.string.settings_outfits_appearance_shape_category_body
    }
}
