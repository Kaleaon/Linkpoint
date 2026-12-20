// O5 layout-pack switcher — Android port of the Windows bridge switcher.
// (Mirror cycle 131; Windows source: pc-seed
// app/src/main/kotlin/app/linkpoint/pc/layout/swing/PcDockedWindow.kt
// switchPack/loadLayoutState/saveLayoutState at linkpoint-pc main 67d11c48;
// spec: hidden_files/o5-layout-pack-switcher-spec.md in the Windows goal.)
//
// Android parameters (DIFFERENT PARAMETERS RULE): single-window
// phone/tablet form factor, touch input, safe areas, Compose UI. This file
// is the MODEL half of the switch — pure Kotlin, no Compose, no Android
// framework imports, so its vectors run as plain JVM unit tests. The UI
// halves live in the render layer (the O2 adapter follow-up):
// - theme half: ViewerHost.setLayout (persists prefs.layoutKey, updates
//   the layout flow) + LinkpointTheme recomposition — the Android
//   equivalent of PcTheme.apply + applyTo(frame).
// - chrome half: the header quick-switcher + Settings appearance picker
//   (AppearancePicker.kt) calling switchPack; the tabbed window keeps
//   only the Settings picker (O5 §6, theme-only there).
// - store half: Prefs (SharedPreferences) applying mergeSave's map.
//
// Decisions carried from the O5 spec (D-O5-1..D-O5-13):
// - D-O5-3 per-pack stored state: a switch loads the TARGET pack's stored
//   state (or its defaults on first use), never the source pack's state.
// - D-O5-4 first use is defaults, never a copy of the current pack.
// - D-O5-6 unknown key resolves to polished, never throws.
// - D-O5-7 palette is orthogonal: a switch never changes the palette.
// - D-O5-9 Zen composes: switching while Zen is on changes the stored
//   geometry under Zen; the visible window stays Zen until Zen toggles off.
// - D-O5-10 fail-open, never half-applies: geometry first, theme second.
//   The model step here cannot fail the window; the theme half (UI layer)
//   runs after and a theme failure leaves the persisted geometry valid.
// - O5 §4.2 navChrome re-homing is placement data here (C-O5-5): the
//   Android shell has no movable toolbar component to re-parent today —
//   the header row is frame chrome and the chat bar is a panel — so the
//   switcher returns the placement for the pack's navChrome and the
//   render layer consumes it. The mapping is keyed by navChrome NAME,
//   never by pack key, so a future pack lands in the table by construction.
package app.linkpoint.viewer.layout

/** The O5 in-app pack switch, model half. Holds no state of its own:
 *  the caller owns the current state and the stored map. */
object LpLayoutPackSwitcher {

    /** Result of one switchPack call. */
    data class SwitchOutcome(
        /** The state after the switch (== the input state on a no-op). */
        val state: LpLayoutState,
        /** False when the requested pack was already current (O5 §3.1 step 2). */
        val switched: Boolean,
        /** Status-line sentence for the switch ("Layout: <pack key>" or
         *  the no-op / fallback note). The UI formats the pack NAME;
         *  the model only ever carries the key. */
        val note: String,
    )

    /** Where the primary navigation chrome lives for a navChrome value
     *  (O5 §4.2 table, Android rows added for the two Android-only packs).
     *  Keyed by navChrome NAME, never by pack key (V-O5-11). */
    enum class LpChromePlacement {
        /** Bottom dock (polished) / bottom terminal bar (terminal) /
         *  bottom editorial bar (press) — the bottom chrome family. */
        BOTTOM_DOCK,
        BOTTOM_TERMINAL,
        BOTTOM_EDITORIAL,

        /** LCARS split frame (elbow rail). */
        SPLIT_FRAME,

        /** Top pivot strip (metro). */
        TOP_PIVOT,

        /** Left rail (rule_rail). */
        LEFT_RAIL,

        /** Floating translucent canopy (orbital, Android-only). */
        ORBITAL_CANOPY,

        /** Ultra-slim spatial dock/rail (compact, Android-only). */
        COMPACT_DOCK,
    }

    /** Explicit placement table covering all 21 `NavChrome` enum names. */
    val CHROME_PLACEMENTS: Map<String, LpChromePlacement> = mapOf(
        "BOTTOM_DOCK" to LpChromePlacement.BOTTOM_DOCK,
        "SKEUOMORPH" to LpChromePlacement.BOTTOM_DOCK,
        "LIQUID_GLASS" to LpChromePlacement.BOTTOM_DOCK,
        "M3_EXPRESSIVE" to LpChromePlacement.BOTTOM_DOCK,
        "FRUTIGER_AERO" to LpChromePlacement.BOTTOM_DOCK,
        "MAC_AQUA" to LpChromePlacement.BOTTOM_DOCK,
        "WIN95_CLASSIC" to LpChromePlacement.BOTTOM_DOCK,
        "BOTTOM_TERMINAL" to LpChromePlacement.BOTTOM_TERMINAL,
        "BRUTALIST" to LpChromePlacement.BOTTOM_TERMINAL,
        "PIP_BOY" to LpChromePlacement.BOTTOM_TERMINAL,
        "WINAMP_CLASSIC" to LpChromePlacement.BOTTOM_TERMINAL,
        "LCARS_SPLIT_FRAME" to LpChromePlacement.SPLIT_FRAME,
        "STARGATE_COMMAND" to LpChromePlacement.SPLIT_FRAME,
        "TOP_PIVOT" to LpChromePlacement.TOP_PIVOT,
        "PSP_XMB" to LpChromePlacement.TOP_PIVOT,
        "LEFT_RAIL" to LpChromePlacement.LEFT_RAIL,
        "SWISS_GRID" to LpChromePlacement.LEFT_RAIL,
        "CYBERPUNK" to LpChromePlacement.LEFT_RAIL,
        "BOTTOM_EDITORIAL" to LpChromePlacement.BOTTOM_EDITORIAL,
        "ORBITAL_HUD" to LpChromePlacement.ORBITAL_CANOPY,
        "COMPACT_DOCK" to LpChromePlacement.COMPACT_DOCK,
    )

    /** The nav-chrome placement for a navChrome name (O5 §4.2). Unknown
     *  names fall open to the polished placement (BOTTOM_DOCK); never throws.
     *  The names are LayoutPacks.NavChrome entry names (LayoutPacks.kt);
     *  the model takes the name as a string so it never imports Compose. */
    fun chromePlacementFor(navChromeName: String): LpChromePlacement = CHROME_PLACEMENTS[navChromeName] ?: LpChromePlacement.BOTTOM_DOCK

    /** Load the persisted layout state FOR THE NAMED PACK, or that pack's
     *  defaults when no stored state (or a corrupt one) exists —
     *  fail-open, O1 D-O1-9. This is the map half of the O5 load; the
     *  Prefs wiring reads the stored map from SharedPreferences and
     *  applies mergeSave's result back. */
    fun loadForPack(
        stored: Map<String, String>,
        packKey: String,
        viewport: LpViewport,
        currentPaletteKey: String = "ink",
    ): LpLayoutState = LpLayoutModel.fromPropertiesForPack(stored, packKey, viewport, currentPaletteKey)

    /** Persist a layout state with a MERGE, never an overwrite (O5 C-O5-7):
     *  the store holds one namespaced state per pack, and a plain
     *  overwrite would destroy every other pack's stored state on the
     *  first switch (D-O5-3 needs per-pack memory). This pack's stale
     *  keys are dropped first (a panel that stopped floating leaves
     *  floatXdp behind otherwise); every other pack's keys survive
     *  untouched. Returns the new stored map; the caller writes it. */
    fun mergeSave(stored: Map<String, String>, state: LpLayoutState): Map<String, String> {
        val prefix = "layout.pack.${state.packKey}."
        val out = stored.filterKeys { !it.startsWith(prefix) }.toMutableMap()
        out.putAll(LpLayoutModel.toProperties(state))
        return out
    }

    /** The O5 switch (spec §3.1, model steps 1–5; steps 6–8 theme /
     *  chrome / sync belong to the UI call site and run after this
     *  returns):
     *  1. Resolve — unknown keys resolve to polished (D-O5-6).
     *  2. No-op check — the current pack returns unchanged.
     *  3. Load the target pack's stored state (or its defaults on first
     *     use, D-O5-3/D-O5-4).
     *  4. Repair pass — applyPack, a no-op on the switch path by
     *     construction (C-O5-8); the call pins the sequence so a future
     *     geometry-record change that needs a repair pass has its hook.
     *  5. Zen + palette carry across (D-O5-7, D-O5-9): the switch never
     *     changes the palette and never flips Zen; Zen stays on and the
     *     new pack's geometry shows when Zen toggles off.
     *  Order matters: geometry first, theme second (D-O5-10). */
    fun switchPack(
        current: LpLayoutState,
        requestedKey: String,
        stored: Map<String, String>,
        viewport: LpViewport = current.viewport,
        paletteKey: String = current.paletteKey,
    ): SwitchOutcome {
        val key = LpLayoutModel.resolvedPackKey(requestedKey)
        if (key == current.packKey) {
            return SwitchOutcome(current, false, "Layout: $key")
        }
        val loaded = loadForPack(stored, key, viewport, paletteKey)
        // Step-4 repair pass (O5 §3.1, C-O5-8): applyPack is a no-op here
        // by construction — the forced loader already returns the
        // requested pack's state with clamped rects — but the call pins
        // the sequence, so a future geometry-record change that needs a
        // repair pass has its hook.
        val next = LpLayoutModel.applyPack(
            loaded.copy(zen = current.zen, paletteKey = paletteKey),
            key,
        )
        val isKnown = LpLayoutModel.isKnownPackKey(requestedKey)
        val note = if (!isKnown) {
            "Layout: $key (unknown pack \"$requestedKey\" fell back to polished)"
        } else if (current.zen) {
            "Layout: $key (applies when Zen is off)"
        } else {
            "Layout: $key"
        }
        return SwitchOutcome(next, true, note)
    }
}
