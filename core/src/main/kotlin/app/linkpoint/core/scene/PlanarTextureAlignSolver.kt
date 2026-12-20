package app.linkpoint.core.scene

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/** Computed texture entry update for one prim during planar face alignment. */
data class PlanarAlignObjectUpdate(
    val localId: Long,
    val updatedTextureEntry: TextureEntry,
    val alignedFaceIndices: List<Int>,
)

/** Outcome of a [PlanarTextureAlignSolver.solve] calculation. */
data class PlanarAlignResult(
    val referenceLocalId: Long?,
    val updates: List<PlanarAlignObjectUpdate>,
    val skippedNonPlanarCount: Int,
) {
    val alignedFaceCount: Int
        get() = updates.sumOf { it.alignedFaceIndices.size }
}

/**
 * Pure-Kotlin planar texture UV phase alignment solver modeled on Firestorm's
 * `Align planar faces` (`panel_tools_texture.xml` / `LLPanelFace::alignPlanarFaces`).
 *
 * Uses [PlanarUvProjector.computePlanarBasis] and [PlanarUvProjector.PLANAR_UV_SCALE] so the
 * aligned target faces' world-space texture phase (`offsetU`, `offsetV`, `rotation`, `repeatU`,
 * `repeatV`) matches the last-selected reference face across adjacent prims without visible seams.
 */
object PlanarTextureAlignSolver {
    private const val TWO_PI: Float = (2.0 * PI).toFloat()
    private const val MIN_PROJECTION_LEN_SQ: Float = 1e-8f

    /**
     * Returns the canonical local outward unit normal for standard prim box face index `0..5`.
     * Matches Second Life box face numbering:
     * `0 = +Z`, `1 = +Y`, `2 = +X`, `3 = -Y`, `4 = -X`, `5 = -Z`.
     */
    fun canonicalBoxFaceNormal(faceIndex: Int): Vec3 = when (faceIndex) {
        0 -> Vec3(0f, 0f, 1f)
        1 -> Vec3(0f, 1f, 0f)
        2 -> Vec3(1f, 0f, 0f)
        3 -> Vec3(0f, -1f, 0f)
        4 -> Vec3(-1f, 0f, 0f)
        5 -> Vec3(0f, 0f, -1f)
        else -> Vec3(0f, 0f, 1f)
    }

    /**
     * Computes world-space planar tangent `U` and bitangent `V` axes for [faceIndex] on a prim
     * with world rotation [worldRotation] and [scale], using [PlanarUvProjector.computePlanarBasis].
     */
    fun computeWorldPlanarBasis(
        worldRotation: Quat,
        scale: Vec3,
        faceIndex: Int,
        localNormal: Vec3 = canonicalBoxFaceNormal(faceIndex),
    ): Pair<Vec3, Vec3> {
        val basis = FloatArray(6)
        PlanarUvProjector.computePlanarBasis(
            nx = localNormal.x,
            ny = localNormal.y,
            nz = localNormal.z,
            sx = scale.x,
            sy = scale.y,
            sz = scale.z,
            outBasis = basis,
        )
        val rot = worldRotation.normalized()
        val uWorld = rot.rotate(Vec3(basis[0], basis[1], basis[2])).normalized(fallback = Vec3(1f, 0f, 0f))
        val vWorld = rot.rotate(Vec3(basis[3], basis[4], basis[5])).normalized(fallback = Vec3(0f, 1f, 0f))
        return uWorld to vWorld
    }

    /**
     * Aligns [targetFace] on a prim at `(targetWorldPos, targetWorldRot, targetScale)` to match
     * the world-space planar UV phase of [referenceFace] at `(refWorldPos, refWorldRot, refScale)`.
     *
     * Preserves [targetFace]'s texture UUID, color, glow, fullbright, bumpiness, shininess,
     * `hasMedia`, `mediaReservedFlags`, and `materialId`.
     */
    fun alignFace(
        refWorldPos: Vec3,
        refWorldRot: Quat,
        refScale: Vec3,
        refFaceIndex: Int,
        referenceFace: FaceAppearance,
        targetWorldPos: Vec3,
        targetWorldRot: Quat,
        targetScale: Vec3,
        targetFaceIndex: Int,
        targetFace: FaceAppearance,
    ): FaceAppearance {
        val (uRef, vRef) = computeWorldPlanarBasis(refWorldRot, refScale, refFaceIndex)
        val (uTgt, vTgt) = computeWorldPlanarBasis(targetWorldRot, targetScale, targetFaceIndex)

        val cosRef = cos(referenceFace.rotation.toDouble()).toFloat()
        val sinRef = sin(referenceFace.rotation.toDouble()).toFloat()

        // World-space directions of the reference face's rotated texture U and V axes,
        // matching PlanarUvProjector.applyTextureEntryTransform:
        //   ru = cu * cos(rot) - cv * sin(rot)
        //   rv = cu * sin(rot) + cv * cos(rot)
        val texURef = uRef * cosRef - vRef * sinRef
        val texVRef = uRef * sinRef + vRef * cosRef

        // Project reference texture U direction onto target's tangent plane to solve target rotation:
        //   uTgt * cos(rotTgt) - vTgt * sin(rotTgt) == proj(texURef)
        val projCos = uTgt.dot(texURef)
        val projSin = -vTgt.dot(texURef)
        val targetRot = if (projCos * projCos + projSin * projSin > MIN_PROJECTION_LEN_SQ) {
            normalizeRadians(atan2(projSin.toDouble(), projCos.toDouble()).toFloat())
        } else {
            normalizeRadians(referenceFace.rotation)
        }

        // Solve offset so that at W = targetWorldPos (where target cu = cv = 0),
        // target final UV equals reference final UV (mod 1).
        val deltaPos = targetWorldPos - refWorldPos
        val phaseShiftU = deltaPos.dot(texURef) * PlanarUvProjector.PLANAR_UV_SCALE * referenceFace.repeatU
        val phaseShiftV = deltaPos.dot(texVRef) * PlanarUvProjector.PLANAR_UV_SCALE * referenceFace.repeatV

        val alignedOffsetU = wrapOffsetHalf(referenceFace.offsetU + phaseShiftU)
        val alignedOffsetV = wrapOffsetHalf(referenceFace.offsetV + phaseShiftV)

        return targetFace.copy(
            repeatU = referenceFace.repeatU,
            repeatV = referenceFace.repeatV,
            offsetU = alignedOffsetU,
            offsetV = alignedOffsetV,
            rotation = targetRot,
            texGen = FaceAppearance.TEX_GEN_PLANAR,
        )
    }

    /**
     * Solves planar UV alignment across [selectedLocalIds] in [scene], using the **last-selected**
     * object as the reference face source (matching Firestorm `Align planar faces`).
     *
     * - When [faceIndex] >= 0, aligns that face on every other selected prim to the reference prim's
     *   same face (requiring Planar mapping on the reference face).
     * - When [faceIndex] < 0 (All Faces), aligns each planar face `0 until minOf(faceCount, 6)` on
     *   every other selected prim to the corresponding face on the reference prim.
     * - When [forcePlanarOnTargets] is `false`, target faces not already set to `TEX_GEN_PLANAR`
     *   are skipped and counted in [PlanarAlignResult.skippedNonPlanarCount].
     */
    fun solve(
        scene: SceneStore,
        selectedLocalIds: List<Long>,
        faceIndex: Int,
        forcePlanarOnTargets: Boolean = false,
    ): PlanarAlignResult {
        val uniqueIds = LinkedHashSet<Long>(selectedLocalIds).toList()
        if (uniqueIds.size < 2) {
            return PlanarAlignResult(
                referenceLocalId = uniqueIds.lastOrNull(),
                updates = emptyList(),
                skippedNonPlanarCount = 0,
            )
        }
        val refId = uniqueIds.last()
        val refObj = scene.get(refId) ?: return PlanarAlignResult(
            referenceLocalId = null,
            updates = emptyList(),
            skippedNonPlanarCount = 0,
        )
        val refTransform = scene.worldTransform(refObj) ?: (refObj.position to refObj.rotation)
        val refTe = refObj.textures ?: defaultTextureEntry()

        val updates = ArrayList<PlanarAlignObjectUpdate>(uniqueIds.size - 1)
        var skippedNonPlanar = 0

        for (i in 0 until uniqueIds.size - 1) {
            val targetId = uniqueIds[i]
            val targetObj = scene.get(targetId) ?: continue
            val targetTransform = scene.worldTransform(targetObj) ?: (targetObj.position to targetObj.rotation)
            var workingTe = targetObj.textures ?: defaultTextureEntry()
            val targetFaces = if (faceIndex >= 0) {
                listOf(faceIndex)
            } else {
                (0 until minOf(targetObj.resolvedFaceCount(), 6)).toList()
            }
            val alignedIndices = ArrayList<Int>(targetFaces.size)

            for (fIdx in targetFaces) {
                val refFace = refTe.face(fIdx)
                if (!PlanarUvProjector.isPlanar(refFace)) {
                    skippedNonPlanar += 1
                    continue
                }
                val tgtFace = workingTe.face(fIdx)
                if (!forcePlanarOnTargets && !PlanarUvProjector.isPlanar(tgtFace)) {
                    skippedNonPlanar += 1
                    continue
                }
                val aligned = alignFace(
                    refWorldPos = refTransform.first,
                    refWorldRot = refTransform.second,
                    refScale = refObj.scale,
                    refFaceIndex = fIdx,
                    referenceFace = refFace,
                    targetWorldPos = targetTransform.first,
                    targetWorldRot = targetTransform.second,
                    targetScale = targetObj.scale,
                    targetFaceIndex = fIdx,
                    targetFace = tgtFace,
                )
                workingTe = workingTe.withFace(fIdx, aligned)
                val _ = alignedIndices.add(fIdx)
            }

            if (alignedIndices.isNotEmpty()) {
                val _ = updates.add(
                    PlanarAlignObjectUpdate(
                        localId = targetId,
                        updatedTextureEntry = workingTe,
                        alignedFaceIndices = alignedIndices,
                    ),
                )
            }
        }

        return PlanarAlignResult(
            referenceLocalId = refId,
            updates = updates,
            skippedNonPlanarCount = skippedNonPlanar,
        )
    }

    /** Wraps an arbitrary UV offset into `[-0.5f, 0.5f]` while preserving exact fractional phase. */
    fun wrapOffsetHalf(offset: Float): Float {
        if (!offset.isFinite()) return 0f
        var wrapped = offset - floor(offset + 0.5).toFloat()
        if (wrapped > 0.5f) wrapped -= 1f
        if (wrapped < -0.5f) wrapped += 1f
        return if (wrapped == 0f) 0f else wrapped.coerceIn(-1f, 1f)
    }

    private fun normalizeRadians(rad: Float): Float {
        if (!rad.isFinite()) return 0f
        val norm = ((rad % TWO_PI) + TWO_PI) % TWO_PI
        return if (norm == 0f || norm >= TWO_PI) 0f else norm
    }

    private fun defaultTextureEntry(): TextureEntry = TextureEntry(
        FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
        emptyMap(),
    )
}
