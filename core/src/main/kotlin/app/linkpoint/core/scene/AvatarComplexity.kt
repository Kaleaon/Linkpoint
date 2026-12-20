package app.linkpoint.core.scene

import java.util.UUID
import kotlin.math.roundToInt

/** Per-resident visual rendering override (Firestorm / SL standard). */
enum class AvatarRenderOverride {
    /** Follow the global max complexity ceiling automatically. */
    AUTO,

    /** Always render full avatar & attachments regardless of ARC score. */
    ALWAYS_RENDER,

    /** Always render as a lightweight JellyDoll impostor. */
    ALWAYS_JELLYDOLL,
}

/** Per-attachment Avatar Rendering Cost (ARC) breakdown entry. */
data class AttachmentComplexity(
    val localId: Long,
    val fullId: UUID? = null,
    val attachItemId: UUID? = null,
    val displayName: String? = null,
    val attachmentPoint: Int = 0,
    val score: Int,
    val triangleEstimate: Int,
    val isMesh: Boolean,
)

/** Evaluated complexity report for one avatar in the region. */
data class AvatarComplexityReport(
    val avatarId: UUID,
    val localId: Long,
    val score: Int,
    val attachmentCount: Int,
    val triangleEstimate: Int,
    val isJellyDoll: Boolean,
    val attachments: List<AttachmentComplexity> = emptyList(),
    val isCrasherSpike: Boolean = false,
)

/**
 * Second Life–aligned **Avatar Rendering Cost (ARC)** calculator and JellyDoll threshold
 * evaluator (`llcharacter` / `LLVOAvatar::calculateUpdateRenderCost`).
 *
 * Keeps mobile GPUs safe in crowded venues by automatically falling back to lightweight
 * tinted JellyDoll silhouettes when a resident exceeds the user's complexity ceiling.
 */
object AvatarComplexity {
    const val DEFAULT_MAX_COMPLEXITY = 120_000
    const val MIN_COMPLEXITY_LIMIT = 15_000
    const val MAX_COMPLEXITY_LIMIT = 350_000
    const val DEFAULT_CRASHER_COMPLEXITY_THRESHOLD = 350_000
    const val BASE_SYSTEM_AVATAR_COST = 1_500
    const val JELLYDOLL_RELEASE_MARGIN_RATIO = 0.85f

    private class AttachmentAccumulator(
        val root: SimObject,
        var score: Int = 0,
        var triangles: Int = 0,
        var isMesh: Boolean = false,
    )

    /**
     * Estimate ARC score for an avatar from its non-HUD body attachments and known decoded
     * triangle counts, retaining per-attachment costs sorted descending by ARC score.
     */
    fun evaluate(
        avatar: SimObject,
        bodyAttachments: List<SimObject>,
        triangleLookup: (SimObject) -> Int = { defaultTriangleEstimate(it) },
        maxComplexity: Int = DEFAULT_MAX_COMPLEXITY,
        isSelf: Boolean = false,
        override: AvatarRenderOverride = AvatarRenderOverride.AUTO,
        nameLookup: ((SimObject) -> String?)? = null,
        crasherComplexityThreshold: Int = DEFAULT_CRASHER_COMPLEXITY_THRESHOLD,
        forceJellyDoll: Boolean = false,
        wasJellyDolled: Boolean = false,
    ): AvatarComplexityReport {
        var score = BASE_SYSTEM_AVATAR_COST
        var totalTris = 2_400

        val byLocalId = if (bodyAttachments.size > 1) {
            HashMap<Long, SimObject>(bodyAttachments.size * 2).apply {
                for (att in bodyAttachments) {
                    this[att.localId] = att
                }
            }
        } else {
            null
        }
        val accumulators = if (bodyAttachments.isNotEmpty()) {
            LinkedHashMap<Long, AttachmentAccumulator>(bodyAttachments.size * 2)
        } else {
            null
        }

        for (att in bodyAttachments) {
            val tris = triangleLookup(att).coerceAtLeast(12)
            totalTris += tris
            // Rigged mesh attachments carry skinning + vertex cost; prims/sculpts carry base cost.
            val isMesh = att.sculpt?.kind == SculptKind.MESH
            var partCost = if (isMesh) (tris * 2.5f).toInt() + 150 else (tris * 1.4f).toInt() + 80
            if (att.hasFlexible) partCost += 500
            if (att.particles != null) partCost += 400
            if (att.isLight) partCost += 350
            val te = att.textures
            if (te != null) {
                val hasAlpha = te.default.color[3] < 0.99f ||
                    te.explicitFaces.any { te.face(it).color[3] < 0.99f }
                if (hasAlpha) partCost = (partCost * 1.25f).toInt()
                if (te.default.glow > 0f) partCost += 120
            }
            score += partCost

            val root = resolveAttachmentRoot(att, avatar.localId, byLocalId)
            val acc = accumulators!!.getOrPut(root.localId) { AttachmentAccumulator(root) }
            acc.score += partCost
            acc.triangles += tris
            if (isMesh) acc.isMesh = true
        }

        val attachmentEntries = if (accumulators.isNullOrEmpty()) {
            emptyList()
        } else {
            ArrayList<AttachmentComplexity>(accumulators.size).apply {
                for (acc in accumulators.values) {
                    val root = acc.root
                    this += AttachmentComplexity(
                        localId = root.localId,
                        fullId = root.fullId,
                        attachItemId = root.attachItemId,
                        displayName = nameLookup?.invoke(root)?.takeIf { it.isNotBlank() },
                        attachmentPoint = root.attachmentPoint,
                        score = acc.score,
                        triangleEstimate = acc.triangles,
                        isMesh = acc.isMesh,
                    )
                }
                sortWith(
                    compareByDescending<AttachmentComplexity> { it.score }
                        .thenByDescending { it.triangleEstimate }
                        .thenBy { it.localId },
                )
            }
        }

        val crasherSpike = !isSelf &&
            crasherComplexityThreshold > 0 &&
            score >= crasherComplexityThreshold

        val releaseThreshold = (maxComplexity * JELLYDOLL_RELEASE_MARGIN_RATIO).roundToInt()
        val jelly = when {
            isSelf -> false

            // Never JellyDoll the resident's own avatar.
            forceJellyDoll || crasherSpike -> true

            override == AvatarRenderOverride.ALWAYS_RENDER -> false

            override == AvatarRenderOverride.ALWAYS_JELLYDOLL -> true

            maxComplexity <= 0 -> false

            // 0 = unlimited
            wasJellyDolled -> score >= releaseThreshold

            else -> score > maxComplexity
        }

        return AvatarComplexityReport(
            avatarId = avatar.fullId ?: UUID(0, avatar.localId),
            localId = avatar.localId,
            score = score,
            attachmentCount = bodyAttachments.size,
            triangleEstimate = totalTris,
            isJellyDoll = jelly,
            attachments = attachmentEntries,
            isCrasherSpike = crasherSpike,
        )
    }

    private fun resolveAttachmentRoot(
        obj: SimObject,
        avatarLocalId: Long,
        byLocalId: Map<Long, SimObject>?,
    ): SimObject {
        if (byLocalId == null || obj.parentId == avatarLocalId || obj.parentId == 0L) return obj
        var current = obj
        var hops = 0
        while (hops < 16 && current.parentId != avatarLocalId && current.parentId != 0L) {
            val parent = byLocalId[current.parentId] ?: break
            current = parent
            hops++
        }
        return current
    }

    /** Deterministic tinted pastel color per avatar UUID for JellyDoll impostors (RGB 0..1). */
    fun jellyDollColor(avatarId: UUID): FloatArray {
        val h = (avatarId.leastSignificantBits xor avatarId.mostSignificantBits).toInt()
        val r = 0.42f + ((h and 0xFF) / 255f) * 0.48f
        val g = 0.42f + (((h ushr 8) and 0xFF) / 255f) * 0.48f
        val b = 0.42f + (((h ushr 16) and 0xFF) / 255f) * 0.48f
        return floatArrayOf(r, g, b, 0.92f)
    }

    fun defaultTriangleEstimate(obj: SimObject): Int = when (obj.sculpt?.kind) {
        SculptKind.MESH -> 1_800
        SculptKind.SCULPT -> 2_048
        else -> 108
    }
}
