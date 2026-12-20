package app.linkpoint.viewer.world.gles

import android.opengl.GLES20
import app.linkpoint.core.scene.FilamentLightSpec
import app.linkpoint.core.scene.LightImageParams
import app.linkpoint.core.scene.LightParams
import app.linkpoint.core.scene.NearbyLight
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SpotProjector
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.resolveFilamentLightsInto
import app.linkpoint.core.scene.resolveSpotProjector
import app.linkpoint.viewer.world.shared.LocalLightBudgeter
import app.linkpoint.viewer.world.shared.ResolvedEffectsBudget
import java.util.UUID

/** One scene object light entry collected by [GlesWorldRenderer.syncLights]. */
internal data class GlesLightSceneEntry(
    val localId: Long,
    val position: Vec3,
    val rotation: Quat,
    val scale: Vec3,
    val light: LightParams,
    val lightImage: LightImageParams?,
)

/** Resident GLES 2D texture handle and metadata for a spotlight projector map. */
internal data class GlesProjectorTextureHandle(
    val glId: Int,
    val width: Int,
    val flipY: Boolean,
)

/** One active ES 3.0 spotlight projector bound for the current frame. */
internal data class GlesActiveProjector(
    val projector: SpotProjector,
    val textureGlId: Int,
    val flipY: Boolean,
)

/** Budgeted per-frame point lights, ES 3.0 spot projectors, and non-resident projector textures to prefetch. */
internal data class GlesResolvedLighting(
    val pointLights: List<GlesLightUniform>,
    val projectors: List<GlesActiveProjector>,
    val prefetchTextureIds: List<UUID>,
)

/**
 * Determine the maximum number of simultaneous ES 3.0 spotlight projectors allowed by [effectsBudget].
 * Returns `0` on ES 2.0, when projector prefetching is disabled by the effects budget, or when the
 * local light budget is exhausted.
 */
internal fun resolveGlesProjectorBudget(
    effectsBudget: ResolvedEffectsBudget,
    isEs3: Boolean,
): Int {
    if (!isEs3 || !effectsBudget.allowProjectorPrefetch) return 0
    val localLights = effectsBudget.maxGlesLocalLights
    if (localLights <= 0) return 0
    if (localLights <= 2) return 1
    return GlesShaderCatalog.MAX_SPOT_PROJECTORS
}

/** Resolved ES 3.0 spotlight projectors, their local IDs (excluded from point lights), and textures to prefetch. */
internal data class GlesResolvedSpotProjectors(
    val projectors: List<GlesActiveProjector>,
    val activeLocalIds: Set<Long>,
    val prefetchTextureIds: List<UUID>,
)

/**
 * Resolve up to [resolveGlesProjectorBudget] nearest ES 3.0 [SpotProjector]s with resident
 * projection textures from [entries]. Non-resident candidates within budget are returned in
 * [GlesResolvedSpotProjectors.prefetchTextureIds] and excluded from [GlesResolvedSpotProjectors.activeLocalIds]
 * so they remain in the point-light fallback pool without blanking.
 */
internal fun resolveGlesSpotProjectors(
    entries: List<GlesLightSceneEntry>,
    eye: Vec3,
    effectsBudget: ResolvedEffectsBudget,
    isEs3: Boolean,
    resolveTexture: (UUID) -> GlesProjectorTextureHandle?,
): GlesResolvedSpotProjectors {
    val maxProjectors = resolveGlesProjectorBudget(effectsBudget, isEs3)
    if (maxProjectors <= 0) {
        return GlesResolvedSpotProjectors(
            projectors = emptyList(),
            activeLocalIds = emptySet(),
            prefetchTextureIds = emptyList(),
        )
    }

    val activeProjectors = ArrayList<GlesActiveProjector>(maxProjectors)
    val activeProjectorIds = HashSet<Long>(maxProjectors * 2)
    val prefetchTextureIds = ArrayList<UUID>(maxProjectors)

    val spotEntries = ArrayList<Pair<Float, GlesLightSceneEntry>>()
    for (entry in entries) {
        if (entry.light.radius <= 0.05f || entry.light.intensity <= 0.01f) continue
        val image = entry.lightImage ?: continue
        if (!image.isSpotlight) continue
        val dist = (entry.position - eye).length()
        if (dist <= effectsBudget.maxLightRangeMeters) {
            spotEntries += dist to entry
        }
    }
    spotEntries.sortWith(compareBy<Pair<Float, GlesLightSceneEntry>> { it.first }.thenBy { it.second.localId })

    if (spotEntries.isNotEmpty()) {
        val entryById = HashMap<Long, GlesLightSceneEntry>(spotEntries.size * 2)
        val nearby = ArrayList<NearbyLight>(spotEntries.size)
        for ((dist, entry) in spotEntries) {
            entryById[entry.localId] = entry
            nearby += NearbyLight(
                localId = entry.localId,
                position = entry.position,
                params = entry.light,
                distance = dist,
                rotation = entry.rotation,
                lightImage = entry.lightImage,
            )
        }
        val specs = ArrayList<FilamentLightSpec>(nearby.size)
        resolveFilamentLightsInto(nearby, specs)

        val seenPrefetch = HashSet<UUID>(maxProjectors * 2)
        for (spec in specs) {
            if (activeProjectors.size >= maxProjectors) break
            val texId = spec.projectionTexture ?: continue
            val entry = entryById[spec.localId] ?: continue
            val image = entry.lightImage ?: continue
            val handle = resolveTexture(texId)
            if (handle == null || handle.glId == 0 || handle.width <= 0) {
                if (prefetchTextureIds.size < maxProjectors && seenPrefetch.add(texId)) {
                    prefetchTextureIds += texId
                }
                continue
            }
            val projector = resolveSpotProjector(
                spec = spec,
                image = image,
                rotation = entry.rotation,
                scale = entry.scale,
                textureWidth = handle.width,
            ) ?: continue
            activeProjectors += GlesActiveProjector(
                projector = projector,
                textureGlId = handle.glId,
                flipY = handle.flipY,
            )
            activeProjectorIds += entry.localId
        }
    }

    return GlesResolvedSpotProjectors(
        projectors = activeProjectors,
        activeLocalIds = activeProjectorIds,
        prefetchTextureIds = prefetchTextureIds,
    )
}

/**
 * Extract and budget omnidirectional point lights and ES 3.0 [SpotProjector]s from scene light
 * objects. Spotlights with resident projection textures are promoted into [GlesResolvedLighting.projectors]
 * (up to [resolveGlesProjectorBudget]) and excluded from point lights so they are not double-lit.
 * On ES 2.0, when over the projector budget, or while a projection texture is not yet resident,
 * spotlights remain in [GlesResolvedLighting.pointLights] so they fall back cleanly without blanking.
 */
internal fun resolveGlesLightsAndProjectors(
    entries: List<GlesLightSceneEntry>,
    eye: Vec3,
    effectsBudget: ResolvedEffectsBudget,
    isEs3: Boolean,
    studioLight: GlesLightUniform? = null,
    resolveTexture: (UUID) -> GlesProjectorTextureHandle?,
): GlesResolvedLighting {
    val maxLights = effectsBudget.maxGlesLocalLights.coerceAtMost(GlesShaderCatalog.MAX_POINT_LIGHTS)
    val resolvedProjectors =
        resolveGlesSpotProjectors(
            entries = entries,
            eye = eye,
            effectsBudget = effectsBudget,
            isEs3 = isEs3,
            resolveTexture = resolveTexture,
        )

    val pointCandidates = ArrayList<Pair<Long, GlesLightUniform>>(entries.size)
    for (entry in entries) {
        if (entry.light.radius <= 0.05f || entry.light.intensity <= 0.01f) continue
        if (entry.localId in resolvedProjectors.activeLocalIds) continue
        val l = entry.light
        pointCandidates += entry.localId to
            GlesLightUniform(
                x = entry.position.x,
                y = entry.position.y,
                z = entry.position.z,
                radius = l.radius,
                r = l.colorR,
                g = l.colorG,
                b = l.colorB,
                intensity = l.intensity,
            )
    }

    val maxPointCandidates = if (studioLight != null) (maxLights - 1).coerceAtLeast(0) else maxLights
    val selected =
        LocalLightBudgeter.selectTopLights(
            candidates = pointCandidates,
            cameraPos = eye,
            maxLights = maxPointCandidates,
            maxRangeMeters = effectsBudget.maxLightRangeMeters,
            idOf = { it.first },
            posOf = { Vec3(it.second.x, it.second.y, it.second.z) },
            radiusOf = { it.second.radius },
            intensityOf = { it.second.intensity },
        )
    val pointLights =
        mergeGlesStudioLight(
            selected = selected.map { it.second },
            studio = studioLight,
            maxLights = maxLights,
        )

    return GlesResolvedLighting(
        pointLights = pointLights,
        projectors = resolvedProjectors.projectors,
        prefetchTextureIds = resolvedProjectors.prefetchTextureIds,
    )
}

/** Reusable scratch arrays for uploading ES 3.0 [SpotProjector] frustum uniforms without per-frame allocation. */
internal class GlesProjectorUniformBuffers {
    val originNear = FloatArray(GlesShaderCatalog.MAX_SPOT_PROJECTORS * 4)
    val axisTanHalf = FloatArray(GlesShaderCatalog.MAX_SPOT_PROJECTORS * 4)
    val rightAspect = FloatArray(GlesShaderCatalog.MAX_SPOT_PROJECTORS * 4)
    val upRange = FloatArray(GlesShaderCatalog.MAX_SPOT_PROJECTORS * 4)
    val centerSize = FloatArray(GlesShaderCatalog.MAX_SPOT_PROJECTORS * 4)
    val colorFalloff = FloatArray(GlesShaderCatalog.MAX_SPOT_PROJECTORS * 4)
    val focusAmbLodFlip = FloatArray(GlesShaderCatalog.MAX_SPOT_PROJECTORS * 4)
    var activeCount: Int = 0
        private set

    fun pack(projectors: List<GlesActiveProjector>) {
        val count = minOf(projectors.size, GlesShaderCatalog.MAX_SPOT_PROJECTORS)
        activeCount = count
        for (i in 0 until count) {
            val active = projectors[i]
            val p = active.projector
            val off = i * 4
            originNear[off] = p.origin.x
            originNear[off + 1] = p.origin.y
            originNear[off + 2] = p.origin.z
            originNear[off + 3] = p.near

            axisTanHalf[off] = p.axis.x
            axisTanHalf[off + 1] = p.axis.y
            axisTanHalf[off + 2] = p.axis.z
            axisTanHalf[off + 3] = p.tanHalfFov

            rightAspect[off] = p.right.x
            rightAspect[off + 1] = p.right.y
            rightAspect[off + 2] = p.right.z
            rightAspect[off + 3] = p.aspect

            upRange[off] = p.up.x
            upRange[off + 1] = p.up.y
            upRange[off + 2] = p.up.z
            upRange[off + 3] = p.range

            centerSize[off] = p.center.x
            centerSize[off + 1] = p.center.y
            centerSize[off + 2] = p.center.z
            centerSize[off + 3] = p.size

            colorFalloff[off] = p.colorR
            colorFalloff[off + 1] = p.colorG
            colorFalloff[off + 2] = p.colorB
            colorFalloff[off + 3] = p.falloff

            focusAmbLodFlip[off] = p.focus
            focusAmbLodFlip[off + 1] = p.ambiance
            focusAmbLodFlip[off + 2] = p.projLod
            focusAmbLodFlip[off + 3] = if (active.flipY) 1f else 0f
        }
    }
}

/** Upload ES 3.0 spotlight projector frustum uniforms and bind 2D projection textures to consecutive units. */
internal fun uploadGlesProjectorUniforms(
    program: GlesProgram,
    projectors: List<GlesActiveProjector>,
    buffers: GlesProjectorUniformBuffers,
    firstTextureUnit: Int,
    whiteTextureId: Int,
    activateTextureUnit: (Int) -> Unit = { unit -> GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit) },
) {
    val count = minOf(projectors.size, buffers.activeCount, GlesShaderCatalog.MAX_SPOT_PROJECTORS)
    val countLoc = program.uniform("uProjCount")
    if (countLoc >= 0) {
        GLES20.glUniform1i(countLoc, count)
    }
    if (count > 0) {
        val originLoc = program.uniform("uProjOriginNear")
        if (originLoc >= 0) GLES20.glUniform4fv(originLoc, count, buffers.originNear, 0)
        val axisLoc = program.uniform("uProjAxisTanHalf")
        if (axisLoc >= 0) GLES20.glUniform4fv(axisLoc, count, buffers.axisTanHalf, 0)
        val rightLoc = program.uniform("uProjRightAspect")
        if (rightLoc >= 0) GLES20.glUniform4fv(rightLoc, count, buffers.rightAspect, 0)
        val upLoc = program.uniform("uProjUpRange")
        if (upLoc >= 0) GLES20.glUniform4fv(upLoc, count, buffers.upRange, 0)
        val centerLoc = program.uniform("uProjCenterSize")
        if (centerLoc >= 0) GLES20.glUniform4fv(centerLoc, count, buffers.centerSize, 0)
        val colorLoc = program.uniform("uProjColorFalloff")
        if (colorLoc >= 0) GLES20.glUniform4fv(colorLoc, count, buffers.colorFalloff, 0)
        val focusLoc = program.uniform("uProjFocusAmbLodFlip")
        if (focusLoc >= 0) GLES20.glUniform4fv(focusLoc, count, buffers.focusAmbLodFlip, 0)
    }
    for (i in 0 until GlesShaderCatalog.MAX_SPOT_PROJECTORS) {
        val samplerLoc = program.uniform("uProjMap$i")
        if (samplerLoc >= 0) {
            val unit = firstTextureUnit + i
            activateTextureUnit(unit)
            val glId = if (i < count && projectors[i].textureGlId != 0) projectors[i].textureGlId else whiteTextureId
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, glId)
            GLES20.glUniform1i(samplerLoc, unit)
        }
    }
}
