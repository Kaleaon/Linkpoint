package app.linkpoint.core.scene

import kotlin.math.round

/**
 * Mesh level-of-detail selection, ported from the official viewer (design §6,
 * session 231 spec-capture, pinned `cf58687`).
 *
 * The viewer picks the LOD from the apparent angle: `LLVOVolume::calcLOD()`
 * (`llvovolume.cpp:~1525-1670`) computes `tan_angle = (lod_factor*radius)/distance`,
 * rounds it to 0.01 (`ll_round(tan_angle, 0.01f)`), and `getDetailFromTan()`
 * (`LLVolumeLODGroup`, `indra/llmath/llvolumemgr.cpp:328`) maps it through the
 * thresholds `{0.03, 0.06, 0.24, 3.0}` — 0 = lowest for tan ≤ 0.03, 1 ≤ 0.06,
 * 2 ≤ 0.24, else 3 = highest. `RenderVolumeLODFactor` defaults to 1.0
 * (`settings.xml:10285-10294`, clamped ≥ 0.01 in `llappviewer.cpp:570`; the
 * MAX_LOD_FACTOR upper clamp was not pinned, so this port clamps only the
 * lower bound). **No hysteresis**: the same thresholds apply both directions;
 * a level change applies as soon as the detail changes.
 *
 * Deliberately NOT modelled here (all recorded in the design §6 treatment):
 * the viewer's `sDistanceFactor` / `rampDist` squared-scale / `F_PI/3`
 * distance shaping (values unpinned, no trunk camera model yet), the FOV
 * factor (`DEFAULT_FIELD_OF_VIEW / getDefaultFOV()` unless
 * `IgnoreFOVZoomForLODs`), HUD volumes forcing detail 3, and rigged volumes
 * using the avatar's distance + dynamic-box radius. The resolver is the
 * tan/threshold core; callers supply the distance and radius.
 */
object MeshLod {
    /** `LLVolumeLODGroup::getDetailFromTan()` thresholds (`llvolumemgr.cpp:328`). */
    val DETAIL_THRESHOLDS = floatArrayOf(0.03f, 0.06f, 0.24f, 3.0f)

    /** `RenderVolumeLODFactor` default (`settings.xml:10294`). */
    const val DEFAULT_LOD_FACTOR = 1.0f

    /** Minimum `RenderVolumeLODFactor` (`llappviewer.cpp:570`). */
    const val MIN_LOD_FACTOR = 0.01f

    /** Hysteresis band fraction (10%) applied around threshold crossings when [currentDetail] is known. */
    const val HYSTERESIS_MARGIN = 0.10f

    /** LOD header keys in `LlMesh` order, indexed by viewer detail (0 = lowest). */
    val LOD_NAMES = listOf("lowest_lod", "low_lod", "medium_lod", "high_lod")

    /** Discrete `PrimVolume.build` segment counts indexed by viewer detail tier (`0..3`). */
    val PRIM_DETAIL_STEPS = intArrayOf(6, 10, 16, 24)

    /** Discrete `Sculpt.build` maximum grid sizes indexed by viewer detail tier (`0..3`). */
    val SCULPT_GRID_STEPS = intArrayOf(6, 8, 16, 32)

    /**
     * Resolve a viewer detail index (0 = lowest, 3 = highest) from an `LlMesh`
     * header key, or `null` if [lodName] is null or unrecognized.
     */
    fun detailFromName(lodName: String?): Int? {
        if (lodName == null) return null
        val idx = LOD_NAMES.indexOf(lodName)
        return if (idx >= 0) idx else null
    }

    /** Map a viewer detail tier (`0..3`) to a discrete `PrimVolume.build` segment count (`6`, `10`, `16`, `24`). */
    fun primDetailForTier(detail: Int): Int = PRIM_DETAIL_STEPS[detail.coerceIn(0, 3)]

    /** Map an `LlMesh` LOD header key (or `null` -> highest detail) to a `PrimVolume.build` segment count. */
    fun primDetailForLodName(lodName: String?): Int = primDetailForTier(detailFromName(lodName) ?: 3)

    /** Map a viewer detail tier (`0..3`) to a discrete `Sculpt.build` maximum grid size (`6`, `8`, `16`, `32`). */
    fun sculptGridForTier(detail: Int): Int = SCULPT_GRID_STEPS[detail.coerceIn(0, 3)]

    /** Map an `LlMesh` LOD header key (or `null` -> highest detail) to a `Sculpt.build` maximum grid size. */
    fun sculptGridForLodName(lodName: String?): Int = sculptGridForTier(detailFromName(lodName) ?: 3)

    /**
     * The viewer detail (0 = lowest, 3 = highest) for an object [distance]
     * metres from the camera with bounding-sphere [radius] metres, at the
     * given `RenderVolumeLODFactor`. A non-positive or NaN distance means the
     * camera is inside the object: highest detail. A zero radius subtends
     * nothing: lowest detail.
     *
     * When [currentDetail] is provided (in `0..3`), a [HYSTERESIS_MARGIN] (10%)
     * band around each threshold prevents oscillation when an object sits near
     * a LOD boundary.
     */
    fun selectDetail(
        distance: Float,
        radius: Float,
        lodFactor: Float = DEFAULT_LOD_FACTOR,
        currentDetail: Int? = null,
    ): Int {
        if (distance <= 0f || distance.isNaN()) return 3
        if (radius <= 0f || radius.isNaN()) return 0
        val factor = maxOf(lodFactor, MIN_LOD_FACTOR)
        val rawTan = factor * radius / distance
        // ll_round(tan_angle, 0.01f): round to the nearest hundredth first —
        // the rounding moves the effective boundaries (e.g. tan 0.0345 rounds
        // to 0.03, so detail 0 holds a little past the raw 0.03 threshold).
        val tan = round(rawTan * 100f) / 100f
        val rawDetail = when {
            tan <= DETAIL_THRESHOLDS[0] -> 0
            tan <= DETAIL_THRESHOLDS[1] -> 1
            tan <= DETAIL_THRESHOLDS[2] -> 2
            else -> 3
        }
        if (currentDetail != null && currentDetail in 0..3 && rawDetail != currentDetail) {
            if (rawDetail > currentDetail) {
                var detail = currentDetail
                while (detail < rawDetail && rawTan > DETAIL_THRESHOLDS[detail] * (1f + HYSTERESIS_MARGIN)) {
                    detail++
                }
                return detail
            } else {
                var detail = currentDetail
                while (detail > rawDetail && rawTan < DETAIL_THRESHOLDS[detail - 1] * (1f - HYSTERESIS_MARGIN)) {
                    detail--
                }
                return detail
            }
        }
        return rawDetail
    }

    /** The `LlMesh` header key for a viewer [detail] (0 = lowest, 3 = highest). */
    fun lodName(detail: Int): String = LOD_NAMES[detail.coerceIn(0, 3)]

    /** The `LlMesh` header key for an object [distance] metres away. */
    fun selectLodName(
        distance: Float,
        radius: Float,
        lodFactor: Float = DEFAULT_LOD_FACTOR,
        currentLod: String? = null,
    ): String = lodName(selectDetail(distance, radius, lodFactor, detailFromName(currentLod)))
}
