package app.linkpoint.viewer.layout

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure-Kotlin state coordinator connecting [LpLayoutPackSwitcher] with a persisted
 * namespaced property store (e.g. `Prefs.layoutPackOverrides`).
 *
 * Keeps per-pack panel visibility, dock slots, and Zen state synchronized across pack
 * switches and app restarts using [LpLayoutPackSwitcher.loadForPack],
 * [LpLayoutPackSwitcher.switchPack], and [LpLayoutPackSwitcher.mergeSave].
 */
class LayoutPackStateController(
    initialPackKey: String,
    initialPaletteKey: String,
    private val loadOverrides: () -> Map<String, String>,
    private val saveOverrides: (Map<String, String>) -> Unit,
    private val switcher: LpLayoutPackSwitcher = LpLayoutPackSwitcher,
    initialViewport: LpViewport = DEFAULT_PHONE_VIEWPORT,
) {
    private val lock = Any()

    private val _layoutState = MutableStateFlow(
        switcher.loadForPack(
            stored = loadOverrides(),
            packKey = initialPackKey,
            viewport = initialViewport,
            currentPaletteKey = initialPaletteKey,
        ),
    )

    /** Live [LpLayoutState] for the currently active layout pack. */
    val layoutState: StateFlow<LpLayoutState> = _layoutState.asStateFlow()

    /**
     * Switches to [requestedKey] via [LpLayoutPackSwitcher.switchPack], first merging
     * current pack edits into the store and then persisting the target pack's merged state.
     */
    fun switchPack(
        requestedKey: String,
        paletteKey: String = _layoutState.value.paletteKey,
    ): LpLayoutPackSwitcher.SwitchOutcome = synchronized(lock) {
        val current = _layoutState.value
        val storedWithCurrent = switcher.mergeSave(loadOverrides(), current)
        val outcome = switcher.switchPack(
            current = current,
            requestedKey = requestedKey,
            stored = storedWithCurrent,
            viewport = current.viewport,
            paletteKey = paletteKey,
        )
        val persisted = switcher.mergeSave(storedWithCurrent, outcome.state)
        saveOverrides(persisted)
        _layoutState.value = outcome.state
        outcome
    }

    /**
     * Applies [transform] to the active [LpLayoutState] and persists the result via
     * [LpLayoutPackSwitcher.mergeSave] without clobbering other packs' stored overrides.
     */
    fun updateState(transform: (LpLayoutState) -> LpLayoutState): LpLayoutState = synchronized(lock) {
        val current = _layoutState.value
        val updated = transform(current)
        if (updated != current) {
            val persisted = switcher.mergeSave(loadOverrides(), updated)
            saveOverrides(persisted)
            _layoutState.value = updated
        }
        updated
    }

    fun setPanelVisible(panelId: String, visible: Boolean): LpLayoutState = updateState { state ->
        if (visible) {
            LpLayoutModel.openPanel(state, panelId)
        } else {
            LpLayoutModel.closePanel(state, panelId)
        }
    }

    fun setZen(enabled: Boolean): LpLayoutState = updateState { state -> LpLayoutModel.setZen(state, enabled) }

    fun updatePalette(paletteKey: String): LpLayoutState = updateState { state ->
        val resolved = LpLayoutModel.resolvedPaletteKey(paletteKey, state.paletteKey)
        state.copy(paletteKey = resolved)
    }

    /**
     * Discards in-memory layout state and reloads [packKey] and [paletteKey] directly from the
     * persisted override store (used after settings backup restore or reset).
     */
    fun reloadFromStore(packKey: String, paletteKey: String): LpLayoutState = synchronized(lock) {
        val current = _layoutState.value
        val reloaded = switcher.loadForPack(
            stored = loadOverrides(),
            packKey = packKey,
            viewport = current.viewport,
            currentPaletteKey = paletteKey,
        )
        _layoutState.value = reloaded
        reloaded
    }

    companion object {
        /** Default portrait phone viewport in dp before runtime layout measurement. */
        val DEFAULT_PHONE_VIEWPORT = LpViewport(widthDp = 412, heightDp = 915)
    }
}
