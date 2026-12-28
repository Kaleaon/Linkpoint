package app.linkpoint.core.scene

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Shared dirty-gated and refresh-throttled diagnostic category beacon collector used by both
 * Filament (`WorldRenderer`) and OpenGL ES (`GlesWorldRenderer`).
 *
 * Re-scans [SceneStore] only when:
 * - No cached result exists yet or the [SceneStore] instance changed,
 * - [SceneStore.structuralVersion] changed,
 * - Enabled category mask, range, cap, column bounds, or frustum availability changed,
 * - The camera position moved by at least [cameraMoveThresholdMeters],
 * - The camera view direction rotated past [cameraViewDotThreshold], or
 * - The tier-scaled [refreshIntervalNs] elapsed (catching kinematic object motion).
 *
 * On all steady frames, [collect] returns the cached [List] directly with zero [SceneStore] scans
 * and zero heap allocations.
 */
class CategoryBeaconCollector(
    private val cameraMoveThresholdMeters: Float = DEFAULT_CAMERA_MOVE_THRESHOLD_METERS,
    private val cameraViewDotThreshold: Float = DEFAULT_CAMERA_VIEW_DOT_THRESHOLD,
) {
    private val cachedBeacons = ArrayList<CategoryBeacon>()
    private val posScratch = FloatArray(3)
    private val candidatesScratch = ArrayList<SimObject>(256)
    private var hasCache = false
    private var lastScene: SceneStore? = null
    private var lastStructuralVersion: Long = Long.MIN_VALUE
    private var lastCategoryMask: Int = 0
    private var lastMaxRangeMeters: Float = 0f
    private var lastMaxBeacons: Int = 0
    private var lastHadFrustum: Boolean = false
    private var lastColumnHeightMeters: Float = 0f
    private var lastColumnHalfWidthMeters: Float = 0f
    private var lastCamX: Float = 0f
    private var lastCamY: Float = 0f
    private var lastCamZ: Float = 0f
    private var lastFwdX: Float = 1f
    private var lastFwdY: Float = 0f
    private var lastFwdZ: Float = 0f
    private var lastCollectNanos: Long = 0L

    /** Number of full [SceneStore] beacon collection scans performed since creation or [clear]. */
    var collectionCount: Long = 0L
        private set

    /** Clears the cached beacon list and invalidates all dirty-tracking state. */
    fun clear() {
        cachedBeacons.clear()
        candidatesScratch.clear()
        hasCache = false
        lastScene = null
        lastStructuralVersion = Long.MIN_VALUE
        lastCategoryMask = 0
        lastMaxRangeMeters = 0f
        lastMaxBeacons = 0
        lastHadFrustum = false
        lastColumnHeightMeters = 0f
        lastColumnHalfWidthMeters = 0f
        lastCollectNanos = 0L
    }

    /**
     * Returns the current list of nearest visible [CategoryBeacon]s, reusing the cached list when
     * the scene, filter, budget, camera pose, and refresh interval are unchanged.
     *
     * Note: The returned list is owned by this collector and updated in place on the next refresh;
     * callers should consume it synchronously on the render thread within the same frame.
     */
    fun collect(
        scene: SceneStore,
        cameraPosX: Float,
        cameraPosY: Float,
        cameraPosZ: Float,
        cameraLookAtX: Float,
        cameraLookAtY: Float,
        cameraLookAtZ: Float,
        enabledCategoryMask: Int,
        maxRangeMeters: Float,
        maxBeacons: Int,
        refreshIntervalNs: Long,
        nowNanos: Long,
        frustumCuller: FrustumCuller? = null,
        columnHeightMeters: Float = BeaconClassifier.DEFAULT_COLUMN_HEIGHT_METERS,
        columnHalfWidthMeters: Float = BeaconClassifier.DEFAULT_COLUMN_HALF_WIDTH_METERS,
    ): List<CategoryBeacon> {
        if (enabledCategoryMask == 0 || maxBeacons <= 0 || maxRangeMeters <= 0f) {
            if (hasCache || cachedBeacons.isNotEmpty()) {
                clear()
            }
            return emptyList()
        }

        val structuralVer = scene.structuralVersion
        val hasFrustum = frustumCuller != null

        var fwdX = cameraLookAtX - cameraPosX
        var fwdY = cameraLookAtY - cameraPosY
        var fwdZ = cameraLookAtZ - cameraPosZ
        val fwdLenSq = fwdX * fwdX + fwdY * fwdY + fwdZ * fwdZ
        if (fwdLenSq > 1e-12f) {
            val invLen = 1f / sqrt(fwdLenSq)
            fwdX *= invLen
            fwdY *= invLen
            fwdZ *= invLen
        } else {
            fwdX = lastFwdX
            fwdY = lastFwdY
            fwdZ = lastFwdZ
        }

        val needsRefresh = if (!hasCache || scene !== lastScene) {
            true
        } else if (structuralVer != lastStructuralVersion ||
            enabledCategoryMask != lastCategoryMask ||
            maxBeacons != lastMaxBeacons ||
            hasFrustum != lastHadFrustum ||
            abs(maxRangeMeters - lastMaxRangeMeters) > FLOAT_EPSILON ||
            abs(columnHeightMeters - lastColumnHeightMeters) > FLOAT_EPSILON ||
            abs(columnHalfWidthMeters - lastColumnHalfWidthMeters) > FLOAT_EPSILON
        ) {
            true
        } else if (refreshIntervalNs <= 0L || (nowNanos - lastCollectNanos) >= refreshIntervalNs) {
            true
        } else {
            val dx = cameraPosX - lastCamX
            val dy = cameraPosY - lastCamY
            val dz = cameraPosZ - lastCamZ
            val moveThreshSq = cameraMoveThresholdMeters * cameraMoveThresholdMeters
            val moved = (dx * dx + dy * dy + dz * dz) >= moveThreshSq
            val viewDot = fwdX * lastFwdX + fwdY * lastFwdY + fwdZ * lastFwdZ
            val rotated = viewDot < cameraViewDotThreshold
            moved || rotated
        }

        if (!needsRefresh) {
            return cachedBeacons
        }

        BeaconClassifier.collectCategoryBeaconsInto(
            scene = scene,
            cameraPosX = cameraPosX,
            cameraPosY = cameraPosY,
            cameraPosZ = cameraPosZ,
            enabledCategoryMask = enabledCategoryMask,
            maxRangeMeters = maxRangeMeters,
            maxBeacons = maxBeacons,
            out = cachedBeacons,
            posScratch = posScratch,
            frustumCuller = frustumCuller,
            columnHeightMeters = columnHeightMeters,
            columnHalfWidthMeters = columnHalfWidthMeters,
            candidatesScratch = candidatesScratch,
        )

        hasCache = true
        lastScene = scene
        lastStructuralVersion = structuralVer
        lastCategoryMask = enabledCategoryMask
        lastMaxRangeMeters = maxRangeMeters
        lastMaxBeacons = maxBeacons
        lastHadFrustum = hasFrustum
        lastColumnHeightMeters = columnHeightMeters
        lastColumnHalfWidthMeters = columnHalfWidthMeters
        lastCamX = cameraPosX
        lastCamY = cameraPosY
        lastCamZ = cameraPosZ
        lastFwdX = fwdX
        lastFwdY = fwdY
        lastFwdZ = fwdZ
        lastCollectNanos = nowNanos
        collectionCount++
        return cachedBeacons
    }

    companion object {
        const val DEFAULT_CAMERA_MOVE_THRESHOLD_METERS: Float = 0.5f

        /** Cosine of ~3 degrees (`cos(3°)`). */
        const val DEFAULT_CAMERA_VIEW_DOT_THRESHOLD: Float = 0.9986f

        private const val FLOAT_EPSILON: Float = 0.01f
    }
}
