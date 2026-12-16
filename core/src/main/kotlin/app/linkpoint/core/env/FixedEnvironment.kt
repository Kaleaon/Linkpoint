package app.linkpoint.core.env

import java.util.UUID

/**
 * Fixed sky (W-5, Joe directive item 2): the viewer's ENV_LOCAL selection — a fixed sky/water
 * pair installed as the viewer-local environment, with no day-cycle animation and no return to
 * the region sky until the user clears it. Spec-capture session 218 (browser-task:2a2dedf0;
 * pinned official viewer cf58687), written into NEW-VERSION-DESIGN.md §6.
 *
 * Viewer facts this mirrors (all llenvironment, cf58687):
 * - `EnvSelection_t` (llenvironment.h:97-107): EDIT 0, LOCAL 1, PUSH 2, PARCEL 3, REGION 4,
 *   DEFAULT 5, END 6, CURRENT -1, NONE -2. `getSelectedEnvironmentInstance()` (:1472-1480)
 *   iterates from the selected slot upward to DEFAULT and returns the first non-null instance.
 * - `setEnvironment(env, fixed, version)` (:1142): `fixedEnvironment_t` is a pair of sky + water
 *   pointers (llenvironment.h:112), either may be null; it writes the slot and sets
 *   NO_ANIMATE_SKY (0x01) / NO_ANIMATE_WATER (0x02), but does NOT activate anything — callers
 *   call `setSelectedEnvironment(env, transition)` for that. A fixed track uses NO blender at
 *   all: `DayInstance::animate()` (:2774-2835) installs a `LLTrackBlenderLoopingTime` only when
 *   the flag is clear, so `applyTimeDelta()` has nothing to advance for a flagged track.
 * - The fixed sky sticks across region change and teleport (`onRegionChange` :1011-1033 and
 *   `onParcelChange` :1034-1051 touch neither the LOCAL slot nor the selection); the only way
 *   back is the menu's "region" item or `clearEnvironment(ENV_LOCAL)`.
 * - A fixed pair turned into a day cycle is a single-keyframe cycle
 *   (`createDayCycleFromEnvironment`, :2377-2414): the existing day cloned, one sky keyframe at
 *   0.0 on track 1, one water keyframe at 0.0 on track 0, day length default 14400 s.
 */
enum class EnvironmentSelection(val value: Int) {
    EDIT(0),
    LOCAL(1),
    PUSH(2),
    PARCEL(3),
    REGION(4),
    DEFAULT(5),
    ;

    companion object {
        /** Sentinel: the currently selected slot (llenvironment.h:97-107). */
        const val CURRENT = -1

        /** Sentinel: no selection (llenvironment.h:97-107). */
        const val NONE = -2
        fun fromValue(v: Int): EnvironmentSelection? = entries.firstOrNull { it.value == v }
    }
}

/** The five known skies (LLEnvironment::KNOWN_SKY_*, llenvironment.cpp:816-820, cf58687) — the World > Environment menu's named fixed skies. */
object KnownSkies {
    /** Menu "sunrise". */
    val SUNRISE: UUID = UUID.fromString("01e41537-ff51-2f1f-8ef7-17e4df760bfb")

    /** Menu "noon". */
    val MIDDAY: UUID = UUID.fromString("c46226b4-0e43-5a56-9708-d27ca1df3292")

    /** Menu "legacy noon". */
    val LEGACY_MIDDAY: UUID = UUID.fromString("6c83e853-e7f8-cad7-8ee6-5f31c453721c")

    /** Menu "sunset". */
    val SUNSET: UUID = UUID.fromString("084e26cd-a900-28e8-08d0-64a9de5c15e2")

    /** Menu "midnight". */
    val MIDNIGHT: UUID = UUID.fromString("8a01b97a-cb20-c1ea-ac63-f7ea84ad0090")
}

/**
 * Mirror of `LLEnvironment::getSelectedEnvironmentInstance` (llenvironment.cpp:1472-1480):
 * from the selected slot upward to DEFAULT, the first non-null slot wins. Slots with no trunk
 * model yet (EDIT, PUSH) are simply absent from [slots] and skipped by the same rule.
 */
fun resolveEnvironment(
    selection: EnvironmentSelection,
    slots: Map<EnvironmentSelection, RegionEnvironment?>,
): RegionEnvironment? {
    val ordered = EnvironmentSelection.entries.sortedBy { it.value }
    val start = ordered.indexOf(selection)
    if (start < 0) return null
    for (i in start until ordered.size) {
        slots[ordered[i]]?.let { return it }
    }
    return null
}
