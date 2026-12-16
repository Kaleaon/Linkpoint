package app.linkpoint.core.scene

import java.util.UUID

/** Per-resident visual rendering override (Firestorm / SL standard). */
enum class AvatarRenderOverride {
    /** Follow the global max complexity ceiling automatically. */
    AUTO,

    /** Always render full avatar & attachments regardless of ARC score. */
    ALWAYS_RENDER,

    /** Always render as a lightweight JellyDoll impostor. */
    ALWAYS_JELLYDOLL,
}

/** Evaluated complexity report for one avatar in the region. */
data class AvatarComplexityReport(
    val avatarId: UUID,
    val localId: Long,
    val score: Int,
    val attachmentCount: Int,
    val triangleEstimate: Int,
    val isJellyDoll: Boolean,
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
    const val BASE_SYSTEM_AVATAR_COST = 1_500

    /**
     * Estimate ARC score for an avatar from its non-HUD body attachments and known decoded
     * triangle counts.
     */
    fun evaluate(
        avatar: SimObject,
        bodyAttachments: List<SimObject>,
        triangleLookup: (SimObject) -> Int = { defaultTriangleEstimate(it) },
        maxComplexity: Int = DEFAULT_MAX_COMPLEXITY,
        isSelf: Boolean = false,
        override: AvatarRenderOverride = AvatarRenderOverride.AUTO,
    ): AvatarComplexityReport {
        var score = BASE_SYSTEM_AVATAR_COST
        var totalTris = 2_400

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
        }

        val jelly = when {
            isSelf -> false

            // Never JellyDoll the resident's own avatar.
            override == AvatarRenderOverride.ALWAYS_RENDER -> false

            override == AvatarRenderOverride.ALWAYS_JELLYDOLL -> true

            maxComplexity <= 0 -> false

            // 0 = unlimited
            else -> score > maxComplexity
        }

        return AvatarComplexityReport(
            avatarId = avatar.fullId ?: UUID(0, avatar.localId),
            localId = avatar.localId,
            score = score,
            attachmentCount = bodyAttachments.size,
            triangleEstimate = totalTris,
            isJellyDoll = jelly,
        )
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
