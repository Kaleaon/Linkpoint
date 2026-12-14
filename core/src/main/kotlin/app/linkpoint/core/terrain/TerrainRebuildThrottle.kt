package app.linkpoint.core.terrain

/**
 * Cooldown guard for synchronous terrain mesh and composition rebuilds.
 *
 * Allows an immediate rebuild when [Heightmap.isComplete] transitions from `false` to `true`
 * so the final patch of a loading region appears without waiting for the cooldown, then enforces
 * [cooldownNanos] on subsequent terraforming updates until [Heightmap.isComplete] becomes `false`
 * again (for example after [Heightmap.clear]).
 */
class TerrainRebuildThrottle(
    private val cooldownNanos: Long = DEFAULT_COOLDOWN_NANOS,
) {
    private var shownVersion = -1
    private var lastBuildNanos = 0L
    private var hasBuilt = false
    private var shownComplete = false

    val hasShownComplete: Boolean get() = shownComplete

    fun shouldRebuild(heightmap: Heightmap, nowNanos: Long): Boolean = shouldRebuild(heightmap.version, heightmap.patchCount, heightmap.isComplete, nowNanos)

    fun shouldRebuild(
        version: Int,
        patchCount: Int,
        isComplete: Boolean,
        nowNanos: Long,
    ): Boolean {
        if (!isComplete) {
            shownComplete = false
        }
        if (version == shownVersion || patchCount == 0) {
            return false
        }
        val justCompleted = isComplete && !shownComplete
        if (hasBuilt && nowNanos - lastBuildNanos < cooldownNanos && !justCompleted) {
            return false
        }
        shownVersion = version
        lastBuildNanos = nowNanos
        hasBuilt = true
        if (isComplete) {
            shownComplete = true
        }
        return true
    }

    fun reset() {
        shownVersion = -1
        lastBuildNanos = 0L
        hasBuilt = false
        shownComplete = false
    }

    companion object {
        const val DEFAULT_COOLDOWN_NANOS = 1_000_000_000L
    }
}
