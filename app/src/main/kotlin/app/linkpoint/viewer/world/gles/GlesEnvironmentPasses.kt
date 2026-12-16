package app.linkpoint.viewer.world.gles

import android.graphics.Rect
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.Matrix
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.env.AuroraAtmosphereFrame
import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvSample
import app.linkpoint.core.env.WaterFog
import app.linkpoint.core.env.WeatherFrame
import app.linkpoint.core.env.starAlpha
import app.linkpoint.core.model.TerrainInfo
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.AlphaResolver
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.BeaconClassifier
import app.linkpoint.core.scene.CategoryBeacon
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.HudExtents
import app.linkpoint.core.scene.HudLayout
import app.linkpoint.core.scene.HudPrimPlacement
import app.linkpoint.core.scene.MaterialFetcher
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.ParticleSprite
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.scene.ResolvedAlphaKind
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureAnimParams
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldBeacon
import app.linkpoint.core.scene.blurHappySize
import app.linkpoint.core.scene.effectiveBaseColorTexture
import app.linkpoint.core.scene.sunShadowsEnabled
import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.core.terrain.TerrainComposition
import app.linkpoint.core.terrain.TerrainRebuildThrottle
import app.linkpoint.viewer.world.Geometry
import app.linkpoint.viewer.world.Lighting
import app.linkpoint.viewer.world.TerrainLodPolicy
import app.linkpoint.viewer.world.VirtualWorldNode
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import app.linkpoint.viewer.world.shared.ProjectedWorldLabel
import app.linkpoint.viewer.world.shared.SharedGeometryKey
import app.linkpoint.viewer.world.shared.SharedHudPassCoordinator
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin sky color selection policy for [GlesEnvironmentPasses]:
 * - Offscreen post-processing passes (`directToneMap == false`) receive raw linear radiance from
 *   [Env.atmosphereColor] so `POST_BLOOM` performs tone mapping exactly once.
 * - Direct-to-screen passes (`directToneMap == true`) receive pre-tone-mapped sky colors via
 *   [Env.toneMapSky].
 * - The sun disc/halo color uses `st.sunDiffuse` rather than `st.lightDiffuse` so night-time
 *   moonlight never tints the sun disc.
 */
internal object GlesSkyColorPolicy {
    private val HORIZON_DIR = doubleArrayOf(1.0, 0.0, 0.05)
    private val ZENITH_DIR = doubleArrayOf(0.0, 0.0, 1.0)

    data class ResolvedSkyColors(
        val horizon: FloatArray,
        val zenith: FloatArray,
        val sunColor: FloatArray,
        val sceneLightColor: FloatArray,
    )

    fun resolve(
        sample: EnvSample,
        directToneMap: Boolean,
    ): ResolvedSkyColors {
        val rawHorizon = Env.atmosphereColor(sample.sky, sample.state, HORIZON_DIR)
        val rawZenith = Env.atmosphereColor(sample.sky, sample.state, ZENITH_DIR)
        val horizon = if (directToneMap) Env.toneMapSky(rawHorizon) else rawHorizon
        val zenith = if (directToneMap) Env.toneMapSky(rawZenith) else rawZenith
        val st = sample.state
        return ResolvedSkyColors(
            horizon = floatArrayOf(horizon[0].toFloat(), horizon[1].toFloat(), horizon[2].toFloat()),
            zenith = floatArrayOf(zenith[0].toFloat(), zenith[1].toFloat(), zenith[2].toFloat()),
            sunColor = floatArrayOf(st.sunDiffuse[0].toFloat(), st.sunDiffuse[1].toFloat(), st.sunDiffuse[2].toFloat()),
            sceneLightColor =
            floatArrayOf(st.lightDiffuse[0].toFloat(), st.lightDiffuse[1].toFloat(), st.lightDiffuse[2].toFloat()),
        )
    }

    fun selectHorizonZenith(
        linearColor: FloatArray,
        toneMappedColor: FloatArray,
        directToneMap: Boolean,
    ): FloatArray = if (directToneMap) toneMappedColor else linearColor
}

/**
 * Pure-Kotlin terrain vertex/index builder for OpenGL ES 3.0 (256x256, `step = 1`) and
 * OpenGL ES 2.0 (128x128, `step = 2` so 16-bit index buffers remain valid).
 */
internal object GlesTerrainGrid {
    val EMPTY_INDICES = IntArray(0)

    fun gridStep(isEs3: Boolean): Int = if (isEs3) 1 else 2

    fun gridCols(size: Int, isEs3: Boolean): Int = (size - 1) / gridStep(isEs3) + 1

    fun gridColsForStep(size: Int, step: Int): Int = (size - 1 + step - 1) / step + 1

    fun fillVertices(
        heights: FloatArray,
        size: Int,
        step: Int,
        cols: Int,
        pos: FloatArray,
        nrm: FloatArray,
        uv: FloatArray,
    ) {
        val maxIdx = size - 1
        val invMax = 1f / maxIdx.toFloat()
        for (gj in 0 until cols) {
            val j = (gj * step).coerceAtMost(maxIdx)
            val jDown = maxOf(j - 1, 0)
            val jUp = minOf(j + 1, maxIdx)
            val dySpan = (jUp - jDown).coerceAtLeast(1)
            val rowOffset = j * size
            val downOffset = jDown * size
            val upOffset = jUp * size
            for (gi in 0 until cols) {
                val i = (gi * step).coerceAtMost(maxIdx)
                val k = gj * cols + gi
                val k3 = k * 3
                val k2 = k * 2
                pos[k3] = i.toFloat()
                pos[k3 + 1] = j.toFloat()
                pos[k3 + 2] = heights[rowOffset + i]
                val iLeft = maxOf(i - 1, 0)
                val iRight = minOf(i + 1, maxIdx)
                val hl = heights[rowOffset + iLeft]
                val hr = heights[rowOffset + iRight]
                val hd = heights[downOffset + i]
                val hu = heights[upOffset + i]
                val dx = (hr - hl) / (iRight - iLeft).coerceAtLeast(1)
                val dy = (hu - hd) / dySpan
                val len = sqrt(dx * dx + dy * dy + 1f)
                nrm[k3] = -dx / len
                nrm[k3 + 1] = -dy / len
                nrm[k3 + 2] = 1f / len
                uv[k2] = i * invMax
                uv[k2 + 1] = j * invMax
            }
        }
    }

    fun buildIndices(cols: Int): IntArray {
        val idx = IntArray((cols - 1) * (cols - 1) * 6)
        var t = 0
        for (j in 0 until cols - 1) {
            for (i in 0 until cols - 1) {
                val a = j * cols + i
                val b = a + 1
                val c = a + cols
                val d = c + 1
                idx[t++] = a
                idx[t++] = b
                idx[t++] = d
                idx[t++] = a
                idx[t++] = d
                idx[t++] = c
            }
        }
        return idx
    }
}

/**
 * Sky dome, 256x256 terrain heightmap + 4-band splat composition, animated region/prim water,
 * camera-facing billboard particles + 3D sky beacon, and orthographic worn HUD pass for the
 * OpenGL ES 3.0/2.0 viewer engine.
 */
internal class GlesEnvironmentPasses(
    private val textures: GlesTextureCache,
    private val isEs3: Boolean,
) {
    // ---- Sky dome ----
    private var skyVbo = 0
    private var skyIbo = 0
    private var skyIndexCount = 0
    private var horizonColor = floatArrayOf(0.55f, 0.72f, 0.92f)
    private var zenithColor = floatArrayOf(0.18f, 0.36f, 0.74f)
    private var horizonLinearColor = floatArrayOf(0.55f, 0.72f, 0.92f)
    private var zenithLinearColor = floatArrayOf(0.18f, 0.36f, 0.74f)
    private var sunDir = floatArrayOf(0.4f, 0.3f, 0.85f)
    private var sunColor = floatArrayOf(1.0f, 0.95f, 0.85f)
    private var sceneLightColor = floatArrayOf(1.0f, 0.95f, 0.85f)
    private var moonDir = floatArrayOf(-0.4f, -0.3f, -0.85f)
    private var cloudTint = floatArrayOf(0.95f, 0.96f, 0.98f, 0.45f)
    private var starIntensity = 0f
    private var waterNormalId: UUID? = null
    private var waterNormalGlId = 0
    private var waterNormalFlipY = false
    private var waterFresnel = floatArrayOf(0.4f, 0.25f)
    private var waterWaveDirs = floatArrayOf(1.0f, 0.3f, 0.4f, 0.75f)

    // ---- Terrain ----
    private var terrainMesh: GlesMeshBuffer? = null
    private var terrainCompTex = 0
    private var terrainCompTexSize = 0
    private var terrainCompValues: FloatArray? = null
    private var terrainCompBytes: ByteArray? = null
    private var terrainCompUploadBuffer: ByteBuffer? = null
    private var terrainPosScratch: FloatArray? = null
    private var terrainNrmScratch: FloatArray? = null
    private var terrainUvScratch: FloatArray? = null
    private var terrainScratchCols = 0
    private val terrainThrottle = TerrainRebuildThrottle()
    private var terrainAppliedStep = if (isEs3) TerrainLodPolicy.STEP_FULL else TerrainLodPolicy.STEP_MEDIUM
    private var terrainLastStrideRebuildNanos = 0L
    private val detailGlIds = IntArray(4)
    private val detailApplied = BooleanArray(4)
    private val detailIds = arrayOfNulls<UUID>(4)
    private val detailIsPreview = BooleanArray(4)
    private val detailFlipY = BooleanArray(4)
    private val resolvedDetailIdsScratch = MutableList(4) { FaceAppearance.NULL_ID }

    // ---- Water ----
    private var waterVbo = 0
    private var waterIbo = 0
    private val waterModelMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    // ---- Particles + Sky Beacon ----
    private var particleVbo = 0
    private var particleIbo = 0
    private val particleStride = 12 + 16 + 8 // pos3f + color4f + uv2f
    private val maxParticles = 1536
    private val particleData =
        ByteBuffer
            .allocateDirect(
                maxParticles * 4 * particleStride,
            ).order(ByteOrder.nativeOrder())

    // ---- World-Space Weather Precipitation Volume ----
    private var weatherVbo = 0
    private var weatherIbo = 0
    private val weatherDropCount = 1024
    private val weatherStride = 12 + 8 + 8 // pos3f + uv2f + seed2f

    // ---- Directional Sun/Moon Shadow Map (ES 3.0) ----
    private var shadowFbo = 0
    private var shadowDepthTex = 0
    private var shadowSize = 0
    private val shadowLightView = FloatArray(16)
    private val shadowLightViewScratch = FloatArray(16)
    private val shadowLightProj = FloatArray(16)
    private val shadowLightViewProj = FloatArray(16)
    private val shadowDepthClear = floatArrayOf(1.0f)
    private val shadowUvScratch = FloatArray(DRAW_UV_SCRATCH_SIZE)
    private val sunShadowDrawState = GlesDrawShadowState()
    private val terrainIdentity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private var shadowCacheValid = false
    private var shadowLastSnapX = Float.NaN
    private var shadowLastSnapY = Float.NaN
    private var shadowLastSnapZ = Float.NaN
    private var shadowLastLightDirX = Float.NaN
    private var shadowLastLightDirY = Float.NaN
    private var shadowLastLightDirZ = Float.NaN
    private var shadowLastStructuralVersion = Long.MIN_VALUE
    private var shadowLastSize = 0
    private var shadowLastRenderTerrain = false
    private var shadowFramesSinceLastRedraw = 0
    var shadowActiveThisFrame: Boolean = false
        private set
    var shadowRedrawnThisFrame: Boolean = false
        private set
    val shadowMapTexId: Int get() = shadowDepthTex
    val shadowMapSize: Int get() = shadowSize
    val lightViewProjMatrix: FloatArray get() = shadowLightViewProj

    val isTerrainReady: Boolean get() = terrainMesh != null
    val isCloudsActive: Boolean get() = cloudTint[3] > 0.02f
    val isStarsActive: Boolean get() = starIntensity > 0.02f

    fun initGpuResources() {
        buildSkyDome()
        buildWaterPlane()
        buildParticleBuffers()
        buildWeatherBuffers()
    }

    fun updateEnvironment(
        sample: EnvSample,
        waterHeight: Float,
        camera: FloatArray,
        lighting: Lighting,
    ) {
        val sky = sample.sky
        val st = sample.state
        val rawHorizon = Env.atmosphereColor(sky, st, doubleArrayOf(1.0, 0.0, 0.05))
        val rawZenith = Env.atmosphereColor(sky, st, doubleArrayOf(0.0, 0.0, 1.0))
        val horizon = Env.toneMapSky(rawHorizon)
        val zenith = Env.toneMapSky(rawZenith)
        horizonLinearColor = floatArrayOf(rawHorizon[0].toFloat(), rawHorizon[1].toFloat(), rawHorizon[2].toFloat())
        zenithLinearColor = floatArrayOf(rawZenith[0].toFloat(), rawZenith[1].toFloat(), rawZenith[2].toFloat())
        horizonColor = floatArrayOf(horizon[0].toFloat(), horizon[1].toFloat(), horizon[2].toFloat())
        zenithColor = floatArrayOf(zenith[0].toFloat(), zenith[1].toFloat(), zenith[2].toFloat())
        sunDir = floatArrayOf(st.sunDirection[0].toFloat(), st.sunDirection[1].toFloat(), st.sunDirection[2].toFloat())
        sunColor =
            floatArrayOf(st.sunDiffuse[0].toFloat(), st.sunDiffuse[1].toFloat(), st.sunDiffuse[2].toFloat())
        sceneLightColor =
            floatArrayOf(st.lightDiffuse[0].toFloat(), st.lightDiffuse[1].toFloat(), st.lightDiffuse[2].toFloat())
        moonDir =
            floatArrayOf(st.moonDirection[0].toFloat(), st.moonDirection[1].toFloat(), st.moonDirection[2].toFloat())
        val cloudCov = sky.cloudPosDensity1[2].toFloat().coerceIn(0f, 1f)
        cloudTint =
            floatArrayOf(
                sky.cloudColor[0].toFloat().coerceIn(0f, 1.5f),
                sky.cloudColor[1].toFloat().coerceIn(0f, 1.5f),
                sky.cloudColor[2].toFloat().coerceIn(0f, 1.5f),
                cloudCov,
            )
        starIntensity = starAlpha(sky.starBrightness).toFloat().coerceIn(0f, 1f)

        val w = sample.water
        waterFresnel[0] = w.fresnelScale.toFloat()
        waterFresnel[1] = w.fresnelOffset.toFloat()
        waterWaveDirs[0] = w.wave1Direction[0].toFloat()
        waterWaveDirs[1] = w.wave1Direction[1].toFloat()
        waterWaveDirs[2] = w.wave2Direction[0].toFloat()
        waterWaveDirs[3] = w.wave2Direction[1].toFloat()
        val nextWaterNormalId = w.normalMap.takeUnless { it == FaceAppearance.NULL_ID }
        val prevWaterNormalId = waterNormalId
        if (prevWaterNormalId != null && prevWaterNormalId != nextWaterNormalId) {
            textures.touch(prevWaterNormalId)
        }
        val waterNormalTex = nextWaterNormalId?.let { textures.get(it, allowCompactRgb565 = false) }
        waterNormalGlId = waterNormalTex?.glId ?: 0
        waterNormalId = if (waterNormalGlId != 0) nextWaterNormalId else null
        waterNormalFlipY = waterNormalTex?.isTopDown == true

        lighting.lightDir =
            floatArrayOf(st.lightDirection[0].toFloat(), st.lightDirection[1].toFloat(), st.lightDirection[2].toFloat())
        lighting.lightColor = sceneLightColor
        lighting.ambient =
            floatArrayOf(
                sample.ambientColor[0].toFloat().coerceAtLeast(0.18f),
                sample.ambientColor[1].toFloat().coerceAtLeast(0.18f),
                sample.ambientColor[2].toFloat().coerceAtLeast(0.20f),
            )
        lighting.sky = horizonColor
        val eyeBelow = WaterFog.cameraUnderWater(camera[2].toDouble(), waterHeight.toDouble())
        lighting.fogColor = floatArrayOf(w.fogColor[0].toFloat(), w.fogColor[1].toFloat(), w.fogColor[2].toFloat())
        lighting.fogDensity = WaterFog.modifiedWaterFogDensity(w.fogDensity, w.fogMod, eyeBelow).toFloat()
        lighting.fogKS = WaterFog.waterFogKS(st.lightDirection[2]).toFloat()
        lighting.waterHeight = waterHeight
    }

    fun updateTerrain(
        h: Heightmap,
        info: TerrainInfo?,
        gridX: Int,
        gridY: Int,
        nowNanos: Long,
        step: Int = if (isEs3) TerrainLodPolicy.STEP_FULL else TerrainLodPolicy.STEP_MEDIUM,
        resolveMaterialBaseColor: ((UUID) -> UUID?)? = null,
    ) {
        if (info != null) {
            resolveGlesTerrainDetailTextureIds(
                info = info,
                out = resolvedDetailIdsScratch,
                resolveMaterialBaseColor = resolveMaterialBaseColor,
            )
            reconcileGlesTerrainDetailSlots(
                detailTextureIds = resolvedDetailIdsScratch,
                detailGlIds = detailGlIds,
                detailApplied = detailApplied,
                detailIds = detailIds,
                detailIsPreview = detailIsPreview,
                resolveTexture = { id -> textures.get(id)?.let { it.glId to it.isPreviewMip } },
                detailFlipY = detailFlipY,
                resolveTopDown = { id -> textures.peekResident(id)?.isTopDown == true },
                onUnbindTexture = { textures.touch(it) },
            )
        }
        if (h.patchCount == 0) return
        // Subsample >= 2 on ES 2.0 to keep index buffer <= 65535 vertices (16-bit safe).
        val minStep = if (isEs3) TerrainLodPolicy.STEP_FULL else TerrainLodPolicy.STEP_MEDIUM
        val effectiveStep = TerrainLodPolicy.sanitizeStep(maxOf(step, minStep))
        val strideChanged = terrainMesh != null && effectiveStep != terrainAppliedStep
        val versionRebuild = terrainThrottle.shouldRebuild(h, nowNanos)
        if (!versionRebuild && !strideChanged) return
        if (!versionRebuild && strideChanged &&
            nowNanos - terrainLastStrideRebuildNanos < TerrainLodPolicy.MIN_STRIDE_REBUILD_INTERVAL_NANOS
        ) {
            return
        }

        val n = Heightmap.SIZE
        val sampleCount = n * n
        val heights = h.heights.copyOf()
        if (versionRebuild) {
            val valuesScratch =
                terrainCompValues?.takeIf { it.size == sampleCount }
                    ?: FloatArray(sampleCount).also { terrainCompValues = it }
            val bytesScratch =
                terrainCompBytes?.takeIf { it.size == sampleCount }
                    ?: ByteArray(sampleCount).also { terrainCompBytes = it }
            val values =
                if (info != null) {
                    TerrainComposition.compose(
                        heights,
                        n,
                        TerrainComposition.Params(
                            info.startHeights,
                            info.heightRanges,
                            gridX * 256.0,
                            gridY * 256.0,
                        ),
                        valuesScratch,
                    )
                } else {
                    valuesScratch.fill(1.5f)
                    valuesScratch
                }
            val bytes = TerrainComposition.toBytes(values, bytesScratch)
            uploadTerrainComposition(n, bytes)
        }
        if (terrainMesh == null || strideChanged) {
            terrainLastStrideRebuildNanos = nowNanos
        }
        terrainAppliedStep = effectiveStep

        val cols = GlesTerrainGrid.gridColsForStep(n, effectiveStep)
        val vertCount = cols * cols
        if (terrainScratchCols != cols || terrainPosScratch == null || terrainNrmScratch == null || terrainUvScratch == null) {
            terrainPosScratch = FloatArray(vertCount * 3)
            terrainNrmScratch = FloatArray(vertCount * 3)
            terrainUvScratch = FloatArray(vertCount * 2)
            terrainScratchCols = cols
        }
        val pos = terrainPosScratch ?: return
        val nrm = terrainNrmScratch ?: return
        val uv = terrainUvScratch ?: return
        GlesTerrainGrid.fillVertices(heights, n, effectiveStep, cols, pos, nrm, uv)

        val existingMesh = terrainMesh
        if (existingMesh != null && existingMesh.vertexCount == vertCount) {
            val updated =
                GlesGeometryBuilder.updateStaticVertices(
                    existingMesh,
                    MeshFace(0, pos, nrm, uv, GlesTerrainGrid.EMPTY_INDICES),
                )
            if (updated) {
                shadowCacheValid = false
                return
            }
        }
        val idx = GlesTerrainGrid.buildIndices(cols)
        val built =
            GlesGeometryBuilder.uploadStatic(
                MeshFace(0, pos, nrm, uv, idx),
                dynamicUsage = true,
                isEs3 = isEs3,
            )
        if (built != null) {
            terrainMesh?.destroy()
            terrainMesh = built
            shadowCacheValid = false
        }
    }

    fun drawSky(
        program: GlesProgram?,
        viewRotProj: FloatArray,
        timeSeconds: Float,
        aurora: AuroraAtmosphereFrame,
        directToneMap: Boolean = true,
        allowAurora: Boolean = true,
    ) {
        if (program == null || skyVbo == 0 || skyIbo == 0) return
        val activeHorizon =
            GlesSkyColorPolicy.selectHorizonZenith(horizonLinearColor, horizonColor, directToneMap)
        val activeZenith =
            GlesSkyColorPolicy.selectHorizonZenith(zenithLinearColor, zenithColor, directToneMap)
        GLES20.glDepthMask(false)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        program.use()
        GLES20.glUniformMatrix4fv(program.uniform("uViewProj"), 1, false, viewRotProj, 0)
        GLES20.glUniform3fv(program.uniform("uHorizonColor"), 1, activeHorizon, 0)
        GLES20.glUniform3fv(program.uniform("uZenithColor"), 1, activeZenith, 0)
        GLES20.glUniform3fv(program.uniform("uSunDir"), 1, sunDir, 0)
        GLES20.glUniform3fv(program.uniform("uSunColor"), 1, sunColor, 0)
        GLES20.glUniform3fv(program.uniform("uMoonDir"), 1, moonDir, 0)
        GLES20.glUniform4fv(program.uniform("uCloudTint"), 1, cloudTint, 0)
        GLES20.glUniform1f(program.uniform("uStarIntensity"), starIntensity)
        GLES20.glUniform1f(program.uniform("uTime"), timeSeconds)
        GLES20.glUniform1f(program.uniform("uAuroraStrength"), if (allowAurora) aurora.auroraStrength else 0f)
        GLES20.glUniform1f(program.uniform("uAuroraPhase"), aurora.auroraPhase)
        GLES20.glUniform3fv(program.uniform("uAuroraPrimary"), 1, aurora.auroraPrimaryColor, 0)
        GLES20.glUniform3fv(program.uniform("uAuroraSecondary"), 1, aurora.auroraSecondaryColor, 0)
        val linearOutLoc = program.uniform("uLinearOutput")
        if (linearOutLoc >= 0) {
            GLES20.glUniform1f(linearOutLoc, if (!directToneMap) 1f else 0f)
        }

        val locPos = program.attrib("aPosition")
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, skyVbo)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, skyIbo)
        if (locPos >= 0) {
            GLES20.glEnableVertexAttribArray(locPos)
            GLES20.glVertexAttribPointer(locPos, 3, GLES20.GL_FLOAT, false, 12, 0)
        }
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, skyIndexCount, GLES20.GL_UNSIGNED_SHORT, 0)
        if (locPos >= 0) GLES20.glDisableVertexAttribArray(locPos)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES20.glDepthFunc(GLES20.GL_LESS)
        GLES20.glDepthMask(true)
    }

    fun drawTerrain(
        program: GlesProgram?,
        viewProj: FloatArray,
        lighting: Lighting,
        cameraPos: FloatArray,
        aurora: AuroraAtmosphereFrame,
        linearOutput: Boolean = false,
    ) {
        val mesh = terrainMesh ?: return
        if (program == null) return
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        program.use()
        GLES20.glUniformMatrix4fv(program.uniform("uViewProj"), 1, false, viewProj, 0)
        GLES20.glUniform1f(program.uniform("uTileScale"), 256f / TerrainComposition.DETAIL_TILE_METRES)
        GLES20.glUniform3fv(program.uniform("uLightDir"), 1, lighting.lightDir, 0)
        GLES20.glUniform3fv(program.uniform("uLightColor"), 1, lighting.lightColor, 0)
        GLES20.glUniform3fv(program.uniform("uAmbientColor"), 1, lighting.ambient, 0)
        GLES20.glUniform3fv(program.uniform("uFogColor"), 1, aurora.fogHorizonColor, 0)
        GLES20.glUniform1f(program.uniform("uFogDensity"), aurora.fogDensity)
        GLES20.glUniform1f(program.uniform("uFogHeightFalloff"), aurora.fogHeightFalloff)
        GLES20.glUniform3fv(program.uniform("uFogInscatterColor"), 1, aurora.fogInscatterColor, 0)
        GLES20.glUniform1f(program.uniform("uWaterHeight"), lighting.waterHeight)
        GLES20.glUniform3fv(program.uniform("uCameraPos"), 1, cameraPos, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (terrainCompTex != 0) terrainCompTex else textures.whiteTextureId)
        GLES20.glUniform1i(program.uniform("uComposition"), 0)

        for (i in 0..3) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1 + i)
            val glId = if (detailApplied[i] && detailGlIds[i] != 0) detailGlIds[i] else textures.whiteTextureId
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, glId)
            GLES20.glUniform1i(program.uniform("uDetail$i"), 1 + i)
            val fb = TerrainComposition.FALLBACK_COLORS[i]
            GLES20.glUniform3f(program.uniform("uFallback$i"), fb[0], fb[1], fb[2])
        }
        GLES20.glUniform4f(
            program.uniform("uDetailUse"),
            if (detailApplied[0]) 1f else 0f,
            if (detailApplied[1]) 1f else 0f,
            if (detailApplied[2]) 1f else 0f,
            if (detailApplied[3]) 1f else 0f,
        )
        GLES20.glUniform4f(
            program.uniform("uDetailFlipY"),
            if (detailApplied[0] && detailGlIds[0] != 0 && detailFlipY[0]) 1f else 0f,
            if (detailApplied[1] && detailGlIds[1] != 0 && detailFlipY[1]) 1f else 0f,
            if (detailApplied[2] && detailGlIds[2] != 0 && detailFlipY[2]) 1f else 0f,
            if (detailApplied[3] && detailGlIds[3] != 0 && detailFlipY[3]) 1f else 0f,
        )
        if (isEs3) {
            val lvpLoc = program.uniform("uLightViewProj")
            if (lvpLoc >= 0) {
                GLES20.glUniformMatrix4fv(lvpLoc, 1, false, shadowLightViewProj, 0)
            }
            val shadowMapLoc = program.uniform("uShadowMap")
            if (shadowMapLoc >= 0) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE5)
                GLES20.glBindTexture(
                    GLES20.GL_TEXTURE_2D,
                    if (shadowActiveThisFrame && shadowDepthTex != 0) shadowDepthTex else textures.whiteTextureId,
                )
                GLES20.glUniform1i(shadowMapLoc, 5)
            }
            val shadowParamsLoc = program.uniform("uShadowParams")
            if (shadowParamsLoc >= 0) {
                val texel = if (shadowSize > 0) 1f / shadowSize.toFloat() else 0.001f
                GLES20.glUniform4f(
                    shadowParamsLoc,
                    if (shadowActiveThisFrame) 1f else 0f,
                    texel,
                    0.0025f,
                    0.68f,
                )
            }
            val linearOutLoc = program.uniform("uLinearOutput")
            if (linearOutLoc >= 0) {
                GLES20.glUniform1f(linearOutLoc, if (linearOutput) 1f else 0f)
            }
        }
        GlesGeometryBuilder.drawMesh(program, mesh)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    /**
     * Renders a single-map directional Sun/Moon depth shadow map on OpenGL ES 3.0 when
     * [sunShadowsEnabled] is active, battery saver is off, and the adaptive governor / GPU load
     * state has not shed sun shadows.
     */
    fun renderSunShadowMap(
        depthProgram: GlesProgram?,
        riggedDepthProgram: GlesProgram?,
        maskedDepthProgram: GlesProgram? = null,
        maskedRiggedDepthProgram: GlesProgram? = null,
        whiteTextureId: Int = 0,
        elapsedSeconds: Float = 0f,
        uniformBuffers: GlesUniformBuffers,
        uboReady: Boolean,
        opaqueItems: List<GlesDrawItem<GlesMeshBuffer>>,
        lighting: Lighting,
        focusPos: Vec3,
        viewportWidth: Int,
        viewportHeight: Int,
        shadowDetail: Int,
        shadowResolutionScale: Float,
        batterySaverEnabled: Boolean,
        renderTerrain: Boolean,
        sunCascadeReduction: Int = 0,
        gpuOverloaded: Boolean = false,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        structuralVersion: Long = 0L,
        hasDynamicSceneMotion: Boolean = false,
    ) {
        shadowActiveThisFrame = false
        shadowRedrawnThisFrame = false
        if (!shouldRenderGlesSunShadowMap(
                isEs3 = isEs3,
                shadowDetail = shadowDetail,
                batterySaverEnabled = batterySaverEnabled,
                sunCascadeReduction = sunCascadeReduction,
                gpuOverloaded = gpuOverloaded,
                deviceTier = deviceTier,
            )
        ) {
            destroyShadowResources()
            return
        }
        if (depthProgram == null) {
            invalidateShadowCache()
            return
        }

        val lx = lighting.lightDir[0]
        val ly = lighting.lightDir[1]
        val lz = lighting.lightDir[2]
        val len = sqrt(lx * lx + ly * ly + lz * lz)
        if (len < 1e-4f || lz / len <= 0.03f) {
            invalidateShadowCache()
            return
        }
        val dirX = lx / len
        val dirY = ly / len
        val dirZ = lz / len

        val prevFbo = shadowFbo
        val prevTex = shadowDepthTex
        val prevSize = shadowSize
        if (!ensureShadowTarget(
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                shadowDetail = shadowDetail,
                resolutionScale = shadowResolutionScale,
                gpuOverloaded = gpuOverloaded,
                batterySaverEnabled = batterySaverEnabled,
                deviceTier = deviceTier,
            )
        ) {
            invalidateShadowCache()
            return
        }
        val targetReallocated = shadowFbo != prevFbo || shadowDepthTex != prevTex || shadowSize != prevSize

        val halfExtent = GLES_SUN_SHADOW_HALF_EXTENT
        val lightDist = GLES_SUN_SHADOW_LIGHT_DIST
        buildGlesSunShadowLightView(
            focusX = focusPos.x,
            focusY = focusPos.y,
            focusZ = focusPos.z,
            dirX = dirX,
            dirY = dirY,
            dirZ = dirZ,
            shadowSize = shadowSize,
            outLightView = shadowLightViewScratch,
            halfExtent = halfExtent,
            lightDist = lightDist,
        )
        val snapX = shadowLightViewScratch[12]
        val snapY = shadowLightViewScratch[13]
        val snapZ = shadowLightViewScratch[14]
        val texelWorld = (halfExtent * 2f) / shadowSize.coerceAtLeast(1)
        val elapsedFrames = shadowFramesSinceLastRedraw + 1
        val lightDirChanged =
            !shadowCacheValid ||
                hasGlesSunShadowLightDirChanged(
                    prevDirX = shadowLastLightDirX,
                    prevDirY = shadowLastLightDirY,
                    prevDirZ = shadowLastLightDirZ,
                    curDirX = dirX,
                    curDirY = dirY,
                    curDirZ = dirZ,
                )
        val snappedOriginChanged =
            !shadowCacheValid ||
                hasGlesSunShadowSnappedOriginChanged(
                    prevSnapX = shadowLastSnapX,
                    prevSnapY = shadowLastSnapY,
                    prevSnapZ = shadowLastSnapZ,
                    curSnapX = snapX,
                    curSnapY = snapY,
                    curSnapZ = snapZ,
                    zEpsilon = texelWorld,
                )
        val mustRedraw = shouldRedrawGlesSunShadowMap(
            hasValidCachedShadow = shadowCacheValid && shadowFbo != 0 && shadowDepthTex != 0,
            targetReallocated = targetReallocated,
            framesSinceLastRedraw = elapsedFrames,
            structuralVersionChanged = structuralVersion != shadowLastStructuralVersion,
            terrainVisibilityChanged = renderTerrain != shadowLastRenderTerrain,
            shadowSizeChanged = shadowSize != shadowLastSize,
            lightDirChanged = lightDirChanged,
            snappedOriginChanged = snappedOriginChanged,
            hasDynamicSceneMotion = hasDynamicSceneMotion,
            deviceTier = deviceTier,
            sunCascadeReduction = sunCascadeReduction,
        )
        if (!mustRedraw) {
            shadowFramesSinceLastRedraw = elapsedFrames
            shadowActiveThisFrame = true
            return
        }

        System.arraycopy(shadowLightViewScratch, 0, shadowLightView, 0, 16)
        Matrix.orthoM(
            shadowLightProj,
            0,
            -halfExtent,
            halfExtent,
            -halfExtent,
            halfExtent,
            GLES_SUN_SHADOW_NEAR,
            GLES_SUN_SHADOW_FAR,
        )
        Matrix.multiplyMM(shadowLightViewProj, 0, shadowLightProj, 0, shadowLightView, 0)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, shadowFbo)
        GLES20.glViewport(0, 0, shadowSize, shadowSize)
        GLES20.glColorMask(false, false, false, false)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(true)
        GLES20.glDepthFunc(GLES20.GL_LESS)
        GLES30.glClearBufferfv(GLES30.GL_DEPTH, 0, shadowDepthClear, 0)
        GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
        GLES20.glPolygonOffset(2.0f, 4.0f)

        sunShadowDrawState.beginPass()
        var activeProg: GlesProgram? = null
        var lastBoneMatrices: FloatArray? = null
        var lastBoneCount = -1
        var boundTex = -1
        var cullEnabled = true
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glCullFace(GLES20.GL_BACK)

        if (renderTerrain) {
            val tMesh = terrainMesh
            if (tMesh != null) {
                depthProgram.use()
                activeProg = depthProgram
                GLES20.glDisable(GLES20.GL_CULL_FACE)
                cullEnabled = false
                GLES20.glUniformMatrix4fv(depthProgram.uniform("uLightViewProj"), 1, false, shadowLightViewProj, 0)
                val terrainModelLoc = if (depthProgram.uModelLoc >= 0) depthProgram.uModelLoc else depthProgram.uniform("uModel")
                if (terrainModelLoc >= 0) {
                    GLES20.glUniformMatrix4fv(terrainModelLoc, 1, false, terrainIdentity, 0)
                }
                GlesGeometryBuilder.drawMesh(depthProgram, tMesh)
            }
        }

        val riggedAvailable = riggedDepthProgram != null
        val maskedStaticAvailable = maskedDepthProgram != null
        val maskedRiggedAvailable = maskedRiggedDepthProgram != null

        for (item in opaqueItems) {
            if (!isDrawItemInGlesSunShadowVolume(item, shadowLightView)) continue
            val selectedId =
                GlesDrawListPlanner.resolveShadowProgramId(
                    item = item,
                    riggedAvailable = riggedAvailable,
                    maskedStaticAvailable = maskedStaticAvailable,
                    maskedRiggedAvailable = maskedRiggedAvailable,
                )
            val prog =
                when (selectedId) {
                    GlesShaderProgramId.SHADOW_RIGGED_MASKED -> maskedRiggedDepthProgram ?: riggedDepthProgram ?: depthProgram
                    GlesShaderProgramId.SHADOW_RIGGED -> riggedDepthProgram ?: depthProgram
                    GlesShaderProgramId.SHADOW_DEPTH_MASKED -> maskedDepthProgram ?: depthProgram
                    else -> depthProgram
                }
            val isRigged =
                selectedId == GlesShaderProgramId.SHADOW_RIGGED ||
                    selectedId == GlesShaderProgramId.SHADOW_RIGGED_MASKED
            val isMasked =
                selectedId == GlesShaderProgramId.SHADOW_DEPTH_MASKED ||
                    selectedId == GlesShaderProgramId.SHADOW_RIGGED_MASKED
            if (prog !== activeProg) {
                prog.use()
                activeProg = prog
                lastBoneMatrices = null
                lastBoneCount = -1
                sunShadowDrawState.reset()
                GLES20.glUniformMatrix4fv(prog.uniform("uLightViewProj"), 1, false, shadowLightViewProj, 0)
                if (isMasked) {
                    val texLoc = prog.uniform("uTex")
                    if (texLoc >= 0) {
                        GLES20.glUniform1i(texLoc, 0)
                    }
                }
            }
            val wantCull = !item.doubleSided
            if (wantCull != cullEnabled) {
                if (wantCull) GLES20.glEnable(GLES20.GL_CULL_FACE) else GLES20.glDisable(GLES20.GL_CULL_FACE)
                cullEnabled = wantCull
            }
            if (isRigged) {
                val bones = item.boneMatrices
                if (bones != null && item.boneCount > 0) {
                    val count = minOf(item.boneCount, prog.maxBones)
                    if (prog.usesBoneUbo && uboReady) {
                        if (bones !== lastBoneMatrices || count != lastBoneCount) {
                            uniformBuffers.uploadBones(bones, count)
                            lastBoneMatrices = bones
                            lastBoneCount = count
                        }
                    } else {
                        val bonesLoc = if (prog.uBonesLoc >= 0) prog.uBonesLoc else prog.uniform("uBones")
                        if (sunShadowDrawState.shouldUploadBones(bonesLoc, bones, count)) {
                            GLES20.glUniformMatrix4fv(bonesLoc, count, false, bones, 0)
                        }
                    }
                }
            }
            if (isMasked) {
                val texId = if (item.textureGlId != 0) item.textureGlId else whiteTextureId
                if (texId != boundTex) {
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
                    boundTex = texId
                }
                val uvTransformLoc = prog.uUvTransformLoc
                val uvRotLoc = prog.uUvRotLoc
                if (item.textureAnim != null) {
                    evaluateDrawItemUv(item, elapsedSeconds, shadowUvScratch)
                    val repU = shadowUvScratch[DRAW_UV_REPEAT_U]
                    val repV = shadowUvScratch[DRAW_UV_REPEAT_V]
                    val offU = shadowUvScratch[DRAW_UV_OFFSET_U]
                    val offV = shadowUvScratch[DRAW_UV_OFFSET_V]
                    if (sunShadowDrawState.shouldUploadUvTransform(uvTransformLoc, repU, repV, offU, offV)) {
                        GLES20.glUniform4f(uvTransformLoc, repU, repV, offU, offV)
                    }
                    val cosR = shadowUvScratch[DRAW_UV_COS_ROT]
                    val sinR = shadowUvScratch[DRAW_UV_SIN_ROT]
                    if (sunShadowDrawState.shouldUploadUvRot(uvRotLoc, cosR, sinR)) {
                        GLES20.glUniform2f(uvRotLoc, cosR, sinR)
                    }
                } else {
                    if (sunShadowDrawState.shouldUploadUvTransform(
                            uvTransformLoc,
                            item.repeatU,
                            item.repeatV,
                            item.offsetU,
                            item.offsetV,
                        )
                    ) {
                        GLES20.glUniform4f(uvTransformLoc, item.repeatU, item.repeatV, item.offsetU, item.offsetV)
                    }
                    if (sunShadowDrawState.shouldUploadUvRot(uvRotLoc, item.cosRot, item.sinRot)) {
                        GLES20.glUniform2f(uvRotLoc, item.cosRot, item.sinRot)
                    }
                }
                val khrXformLoc = prog.uKhrBaseXformLoc
                val khrRotLoc = prog.uKhrBaseRotLoc
                val baseKhr = item.baseKhr
                val khrOffsetU = baseKhr?.offsetU ?: 0f
                val khrOffsetV = baseKhr?.offsetV ?: 0f
                val khrScaleU = baseKhr?.scaleU ?: 1f
                val khrScaleV = baseKhr?.scaleV ?: 1f
                if (sunShadowDrawState.shouldUploadKhrXform(
                        GlesDrawShadowState.KHR_SLOT_BASE,
                        khrXformLoc,
                        khrOffsetU,
                        khrOffsetV,
                        khrScaleU,
                        khrScaleV,
                    )
                ) {
                    GLES20.glUniform4f(khrXformLoc, khrOffsetU, khrOffsetV, khrScaleU, khrScaleV)
                }
                val khrRot = baseKhr?.rotation ?: 0f
                if (sunShadowDrawState.shouldUploadKhrRot(GlesDrawShadowState.KHR_SLOT_BASE, khrRotLoc, khrRot)) {
                    if (khrRot != 0f) {
                        GLES20.glUniform2f(khrRotLoc, cos(khrRot), sin(khrRot))
                    } else {
                        GLES20.glUniform2f(khrRotLoc, 1f, 0f)
                    }
                }
                val texFlipLoc = prog.uTexFlipYLoc
                val texFlip = item.textureGlId != 0 && item.textureFlipY
                if (sunShadowDrawState.shouldUploadTexFlipY(texFlipLoc, texFlip)) {
                    GLES20.glUniform1f(texFlipLoc, if (texFlip) 1f else 0f)
                }
                val colorLoc = prog.uColorLoc
                if (sunShadowDrawState.shouldUploadColor(colorLoc, item.colorR, item.colorG, item.colorB, item.colorA)) {
                    GLES20.glUniform4f(colorLoc, item.colorR, item.colorG, item.colorB, item.colorA)
                }
                val alphaCutoffLoc = prog.uAlphaCutoffLoc
                if (sunShadowDrawState.shouldUploadAlphaCutoff(alphaCutoffLoc, item.alphaCutoff)) {
                    GLES20.glUniform1f(alphaCutoffLoc, item.alphaCutoff)
                }
            }
            val modelLoc = if (prog.uModelLoc >= 0) prog.uModelLoc else prog.uniform("uModel")
            if (modelLoc >= 0) {
                GLES20.glUniformMatrix4fv(modelLoc, 1, false, item.modelMatrix, 0)
            }
            GlesGeometryBuilder.drawMesh(prog, item.mesh)
        }

        if (boundTex != -1) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        if (!cullEnabled) {
            GLES20.glEnable(GLES20.GL_CULL_FACE)
        }
        GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
        GLES20.glColorMask(true, true, true, true)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        shadowCacheValid = true
        shadowLastSnapX = snapX
        shadowLastSnapY = snapY
        shadowLastSnapZ = snapZ
        shadowLastLightDirX = dirX
        shadowLastLightDirY = dirY
        shadowLastLightDirZ = dirZ
        shadowLastStructuralVersion = structuralVersion
        shadowLastSize = shadowSize
        shadowLastRenderTerrain = renderTerrain
        shadowFramesSinceLastRedraw = 0
        shadowActiveThisFrame = true
        shadowRedrawnThisFrame = true
    }

    private fun ensureShadowTarget(
        viewportWidth: Int,
        viewportHeight: Int,
        shadowDetail: Int,
        resolutionScale: Float,
        gpuOverloaded: Boolean,
        batterySaverEnabled: Boolean,
        deviceTier: DeviceTier,
    ): Boolean {
        if (!isEs3) return false
        val targetSize = resolveGlesSunShadowMapSize(
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            shadowDetail = shadowDetail,
            shadowResolutionScale = resolutionScale,
            gpuOverloaded = gpuOverloaded,
            batterySaverEnabled = batterySaverEnabled,
            deviceTier = deviceTier,
        )
        if (shadowFbo != 0 && shadowDepthTex != 0 && shadowSize == targetSize) return true
        destroyShadowResources()

        val texIds = IntArray(1)
        GLES20.glGenTextures(1, texIds, 0)
        val texId = texIds[0]
        if (texId == 0) return false
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES30.GL_DEPTH_COMPONENT24,
            targetSize,
            targetSize,
            0,
            GLES20.GL_DEPTH_COMPONENT,
            GLES20.GL_UNSIGNED_INT,
            null,
        )
        if (GLES20.glGetError() != GLES20.GL_NO_ERROR) {
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                GLES20.GL_DEPTH_COMPONENT16,
                targetSize,
                targetSize,
                0,
                GLES20.GL_DEPTH_COMPONENT,
                GLES20.GL_UNSIGNED_SHORT,
                null,
            )
        }
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_MODE, GLES20.GL_NONE)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)

        val fboIds = IntArray(1)
        GLES20.glGenFramebuffers(1, fboIds, 0)
        val fboId = fboIds[0]
        if (fboId == 0) {
            GLES20.glDeleteTextures(1, intArrayOf(texId), 0)
            return false
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER,
            GLES20.GL_DEPTH_ATTACHMENT,
            GLES20.GL_TEXTURE_2D,
            texId,
            0,
        )
        GLES30.glDrawBuffers(1, intArrayOf(GLES20.GL_NONE), 0)
        GLES30.glReadBuffer(GLES20.GL_NONE)
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
            GLES20.glDeleteTextures(1, intArrayOf(texId), 0)
            return false
        }
        shadowFbo = fboId
        shadowDepthTex = texId
        shadowSize = targetSize
        return true
    }

    /**
     * Release the directional sun shadow framebuffer and depth texture to reclaim VRAM while
     * keeping other environment resources alive for lazy reallocation on the next active pass.
     * Must be called while the EGL context is current.
     */
    fun releaseShadowTargets() {
        destroyShadowResources()
    }

    private fun invalidateShadowCache() {
        shadowCacheValid = false
        shadowLastSnapX = Float.NaN
        shadowLastSnapY = Float.NaN
        shadowLastSnapZ = Float.NaN
        shadowLastLightDirX = Float.NaN
        shadowLastLightDirY = Float.NaN
        shadowLastLightDirZ = Float.NaN
        shadowLastStructuralVersion = Long.MIN_VALUE
        shadowLastSize = 0
        shadowLastRenderTerrain = false
        shadowFramesSinceLastRedraw = 0
        shadowRedrawnThisFrame = false
    }

    private fun destroyShadowResources() {
        if (shadowFbo != 0) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(shadowFbo), 0)
            shadowFbo = 0
        }
        if (shadowDepthTex != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(shadowDepthTex), 0)
            shadowDepthTex = 0
        }
        shadowSize = 0
        shadowActiveThisFrame = false
        invalidateShadowCache()
    }

    fun drawWater(
        program: GlesProgram?,
        viewProj: FloatArray,
        waterHeight: Float,
        timeSeconds: Float,
        lighting: Lighting,
        cameraPos: FloatArray,
        waterPrims: Collection<GlesWaterPrimRenderer.GlesPrimWater>,
        linearOutput: Boolean = false,
    ) {
        if (program == null) return
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDepthMask(false)
        GLES20.glDisable(GLES20.GL_CULL_FACE)

        program.use()
        val uModelLoc = program.uniform("uModel")
        val uTimeLoc = program.uniform("uTime")
        val uWaterHeightLoc = program.uniform("uWaterHeight")
        val uFogColorLoc = program.uniform("uFogColor")
        val uFogDensityLoc = program.uniform("uFogDensity")
        val uFresnelLoc = program.uniform("uFresnelParams")
        val uWaveDirsLoc = program.uniform("uWaveDirs")

        GLES20.glUniformMatrix4fv(program.uniform("uViewProj"), 1, false, viewProj, 0)
        GLES20.glUniform1f(uTimeLoc, timeSeconds)
        GLES20.glUniform3fv(program.uniform("uCameraPos"), 1, cameraPos, 0)
        GLES20.glUniform1f(uWaterHeightLoc, waterHeight)
        GLES20.glUniform3fv(uFogColorLoc, 1, lighting.fogColor, 0)
        GLES20.glUniform1f(uFogDensityLoc, lighting.fogDensity)
        val waterSkyColor = if (linearOutput) horizonLinearColor else lighting.sky
        GLES20.glUniform3fv(program.uniform("uSkyColor"), 1, waterSkyColor, 0)
        GLES20.glUniform3fv(program.uniform("uLightDir"), 1, lighting.lightDir, 0)
        GLES20.glUniform3fv(program.uniform("uLightColor"), 1, lighting.lightColor, 0)
        GLES20.glUniform2fv(uFresnelLoc, 1, waterFresnel, 0)
        GLES20.glUniform4fv(uWaveDirsLoc, 1, waterWaveDirs, 0)
        val linearOutLoc = program.uniform("uLinearOutput")
        if (linearOutLoc >= 0) {
            GLES20.glUniform1f(linearOutLoc, if (linearOutput) 1f else 0f)
        }

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        val hasNorm = waterNormalGlId != 0
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (hasNorm) waterNormalGlId else textures.whiteTextureId)
        GLES20.glUniform1i(program.uniform("uNormalMap"), 0)
        GLES20.glUniform1f(program.uniform("uUseNormalMap"), if (hasNorm) 1f else 0f)
        GLES20.glUniform1f(program.uniform("uNormalMapFlipY"), if (hasNorm && waterNormalFlipY) 1f else 0f)

        // 1. Region water plane
        if (waterVbo != 0 && waterIbo != 0) {
            Matrix.setIdentityM(waterModelMatrix, 0)
            waterModelMatrix[14] = waterHeight
            GLES20.glUniformMatrix4fv(uModelLoc, 1, false, waterModelMatrix, 0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, waterVbo)
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, waterIbo)
            val locPos = program.attrib("aPosition")
            val locUv = program.attrib("aUv")
            if (locPos >= 0) {
                GLES20.glEnableVertexAttribArray(locPos)
                GLES20.glVertexAttribPointer(locPos, 3, GLES20.GL_FLOAT, false, 20, 0)
            }
            if (locUv >= 0) {
                GLES20.glEnableVertexAttribArray(locUv)
                GLES20.glVertexAttribPointer(locUv, 2, GLES20.GL_FLOAT, false, 20, 12)
            }
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, 6, GLES20.GL_UNSIGNED_SHORT, 0)
            if (locUv >= 0) GLES20.glDisableVertexAttribArray(locUv)
            if (locPos >= 0) GLES20.glDisableVertexAttribArray(locPos)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        }

        // 2. Marked water prims (Killer Frost / studio water prims)
        if (waterPrims.isNotEmpty()) {
            for (prim in waterPrims) {
                Matrix.setIdentityM(waterModelMatrix, 0)
                waterModelMatrix[14] = prim.waterLevel
                GLES20.glUniformMatrix4fv(uModelLoc, 1, false, waterModelMatrix, 0)
                GLES20.glUniform1f(uWaterHeightLoc, prim.waterLevel)
                GLES20.glUniform1f(uTimeLoc, if (prim.dynamicWaves) timeSeconds * prim.timeScale else 0f)
                GLES20.glUniform3fv(uFogColorLoc, 1, prim.fogColor, 0)
                GLES20.glUniform1f(uFogDensityLoc, prim.fogDensity)
                GLES20.glUniform2fv(uFresnelLoc, 1, prim.fresnelParams, 0)
                GLES20.glUniform4fv(uWaveDirsLoc, 1, prim.waveDirs, 0)
                GlesGeometryBuilder.drawMesh(program, prim.surfaceBuffer)
            }

            // Restore region water uniforms after per-prim overrides.
            GLES20.glUniform1f(uTimeLoc, timeSeconds)
            GLES20.glUniform1f(uWaterHeightLoc, waterHeight)
            GLES20.glUniform3fv(uFogColorLoc, 1, lighting.fogColor, 0)
            GLES20.glUniform1f(uFogDensityLoc, lighting.fogDensity)
            GLES20.glUniform2fv(uFresnelLoc, 1, waterFresnel, 0)
            GLES20.glUniform4fv(uWaveDirsLoc, 1, waterWaveDirs, 0)
        }

        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    fun drawParticlesAndBeacon(
        program: GlesProgram?,
        viewProj: FloatArray,
        sprites: List<ParticleSprite>,
        beacon: WorldBeacon?,
        rx: Float,
        ry: Float,
        rz: Float,
        ux: Float,
        uy: Float,
        uz: Float,
        maxSpritesTotal: Int = maxParticles,
        linearOutput: Boolean = false,
        categoryBeacons: List<CategoryBeacon> = emptyList(),
        beaconHalfWidth: Float = 0.22f,
    ) {
        val singleBatch = if (sprites.isEmpty()) emptyMap() else mapOf((FaceAppearance.BLANK_ID to false) to sprites)
        drawParticlesAndBeacon(
            program,
            viewProj,
            singleBatch,
            beacon,
            rx,
            ry,
            rz,
            ux,
            uy,
            uz,
            maxSpritesTotal,
            linearOutput,
            categoryBeacons,
            beaconHalfWidth,
        )
    }

    fun drawParticlesAndBeacon(
        program: GlesProgram?,
        viewProj: FloatArray,
        particleBatches: Map<Pair<UUID, Boolean>, List<ParticleSprite>>,
        beacon: WorldBeacon?,
        rx: Float,
        ry: Float,
        rz: Float,
        ux: Float,
        uy: Float,
        uz: Float,
        maxSpritesTotal: Int = maxParticles,
        linearOutput: Boolean = false,
        categoryBeacons: List<CategoryBeacon> = emptyList(),
        beaconHalfWidth: Float = 0.22f,
        frustumCuller: FrustumCuller? = null,
    ) {
        if (program == null || particleVbo == 0 || particleIbo == 0) return
        val hasParticles = particleBatches.values.any { it.isNotEmpty() } && maxSpritesTotal > 0
        if (!hasParticles && beacon == null && categoryBeacons.isEmpty()) return

        // Pre-upload particle textures outside the VBO/attribute draw state before glDrawElements.
        if (hasParticles) {
            var needsDrain = false
            for ((key, sprites) in particleBatches) {
                if (sprites.isEmpty()) continue
                val texId = key.first
                if (texId == FaceAppearance.NULL_ID ||
                    texId == FaceAppearance.BLANK_ID ||
                    AvatarTextureSlots.isInvisibleTexture(texId)
                ) {
                    continue
                }
                if (textures.peekResident(texId) == null) {
                    textures.enqueuePriority(
                        texId,
                        PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                        16f,
                        targetMaxDimension = 256,
                        highPriority = false,
                    )
                    needsDrain = true
                }
            }
            if (needsDrain && textures.canAcceptForegroundUpload()) {
                textures.drainPriorityQueueAndCollectUploaded(maxItems = 4)
            }
            for ((key, sprites) in particleBatches) {
                if (sprites.isEmpty()) continue
                val texId = key.first
                if (texId == FaceAppearance.NULL_ID ||
                    texId == FaceAppearance.BLANK_ID ||
                    AvatarTextureSlots.isInvisibleTexture(texId)
                ) {
                    continue
                }
                if (textures.peekResident(texId) == null) {
                    textures.get(texId, targetMaxDimension = 256)
                }
            }
        }

        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glDepthMask(false)
        GLES20.glDisable(GLES20.GL_CULL_FACE)

        program.use()
        GLES20.glUniformMatrix4fv(program.uniform("uViewProj"), 1, false, viewProj, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glUniform1i(program.uniform("uTex"), 0)
        val linearOutLoc = program.uniform("uLinearOutput")
        if (linearOutLoc >= 0) {
            GLES20.glUniform1f(linearOutLoc, if (linearOutput) 1f else 0f)
        }

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, particleVbo)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, particleIbo)

        val locPos = program.attrib("aPosition")
        val locCol = program.attrib("aColor")
        val locUv = program.attrib("aUv")
        if (locPos >= 0) {
            GLES20.glEnableVertexAttribArray(locPos)
            GLES20.glVertexAttribPointer(locPos, 3, GLES20.GL_FLOAT, false, particleStride, 0)
        }
        if (locCol >= 0) {
            GLES20.glEnableVertexAttribArray(locCol)
            GLES20.glVertexAttribPointer(locCol, 4, GLES20.GL_FLOAT, false, particleStride, 12)
        }
        if (locUv >= 0) {
            GLES20.glEnableVertexAttribArray(locUv)
            GLES20.glVertexAttribPointer(locUv, 2, GLES20.GL_FLOAT, false, particleStride, 28)
        }

        var remaining = maxSpritesTotal.coerceIn(0, maxParticles)
        if (hasParticles) {
            for ((key, sprites) in particleBatches) {
                if (sprites.isEmpty() || remaining <= 0) continue
                val batchCount = minOf(sprites.size, remaining, maxParticles)
                remaining -= batchCount

                particleData.clear()
                for (i in 0 until batchCount) {
                    val s = sprites[i]
                    val hx = s.sizeX * 0.5f
                    val hy = s.sizeY * 0.5f
                    putQuad(
                        s.x - rx * hx - ux * hy,
                        s.y - ry * hx - uy * hy,
                        s.z - rz * hx - uz * hy,
                        s.x + rx * hx - ux * hy,
                        s.y + ry * hx - uy * hy,
                        s.z + rz * hx - uz * hy,
                        s.x + rx * hx + ux * hy,
                        s.y + ry * hx + uy * hy,
                        s.z + rz * hx + uz * hy,
                        s.x - rx * hx + ux * hy,
                        s.y - ry * hx + uy * hy,
                        s.z - rz * hx + uz * hy,
                        s.r,
                        s.g,
                        s.b,
                        s.a,
                    )
                }
                particleData.flip()

                val texId = key.first
                val emissive = key.second
                val useWhite =
                    texId == FaceAppearance.NULL_ID ||
                        texId == FaceAppearance.BLANK_ID ||
                        AvatarTextureSlots.isInvisibleTexture(texId)
                val particleTex = if (useWhite) null else textures.peekResident(texId)
                val glTex = particleTex?.glId ?: textures.whiteTextureId
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, glTex)
                GLES20.glUniform1f(program.uniform("uTexFlipY"), if (particleTex?.isTopDown == true) 1f else 0f)
                GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, if (emissive) GLES20.GL_ONE else GLES20.GL_ONE_MINUS_SRC_ALPHA)
                GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, 0, particleData.remaining(), particleData)
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, batchCount * 6, GLES20.GL_UNSIGNED_SHORT, 0)
            }
        }

        if (beacon != null || categoryBeacons.isNotEmpty()) {
            particleData.clear()
            var emittedBeacons = 0
            if (beacon != null && emittedBeacons < maxParticles) {
                val bx = beacon.position.x
                val by = beacon.position.y
                val bz = beacon.position.z
                val halfW = 0.22f
                val topZ = bz + 96f
                putQuad(
                    bx - rx * halfW,
                    by - ry * halfW,
                    bz,
                    bx + rx * halfW,
                    by + ry * halfW,
                    bz,
                    bx + rx * halfW,
                    by + ry * halfW,
                    topZ,
                    bx - rx * halfW,
                    by - ry * halfW,
                    topZ,
                    0.15f,
                    0.92f,
                    1.0f,
                    0.78f,
                )
                emittedBeacons++
            }
            val safeHalfW = beaconHalfWidth.coerceIn(0.08f, 1.0f)
            for (cb in categoryBeacons) {
                if (emittedBeacons >= maxParticles) break
                val bx = cb.position.x
                val by = cb.position.y
                val bz = cb.position.z
                if (frustumCuller != null &&
                    !BeaconClassifier.isColumnVisible(
                        frustumCuller = frustumCuller,
                        x = bx,
                        y = by,
                        z = bz,
                        halfWidthMeters = safeHalfW,
                        heightMeters = CATEGORY_BEACON_HEIGHT_METERS,
                    )
                ) {
                    continue
                }
                val topZ = bz + CATEGORY_BEACON_HEIGHT_METERS
                val cat = cb.category
                putQuad(
                    bx - rx * safeHalfW,
                    by - ry * safeHalfW,
                    bz,
                    bx + rx * safeHalfW,
                    by + ry * safeHalfW,
                    bz,
                    bx + rx * safeHalfW,
                    by + ry * safeHalfW,
                    topZ,
                    bx - rx * safeHalfW,
                    by - ry * safeHalfW,
                    topZ,
                    cat.r,
                    cat.g,
                    cat.b,
                    cat.a,
                )
                emittedBeacons++
            }
            if (emittedBeacons > 0) {
                particleData.flip()
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures.whiteTextureId)
                GLES20.glUniform1f(program.uniform("uTexFlipY"), 0f)
                GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, 0, particleData.remaining(), particleData)
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, emittedBeacons * 6, GLES20.GL_UNSIGNED_SHORT, 0)
            }
        }

        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        if (locUv >= 0) GLES20.glDisableVertexAttribArray(locUv)
        if (locCol >= 0) GLES20.glDisableVertexAttribArray(locCol)
        if (locPos >= 0) GLES20.glDisableVertexAttribArray(locPos)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun putQuad(
        x0: Float,
        y0: Float,
        z0: Float,
        x1: Float,
        y1: Float,
        z1: Float,
        x2: Float,
        y2: Float,
        z2: Float,
        x3: Float,
        y3: Float,
        z3: Float,
        r: Float,
        g: Float,
        b: Float,
        a: Float,
    ) {
        particleData
            .putFloat(
                x0,
            ).putFloat(y0)
            .putFloat(z0)
            .putFloat(r)
            .putFloat(g)
            .putFloat(b)
            .putFloat(a)
            .putFloat(0f)
            .putFloat(0f)
        particleData
            .putFloat(
                x1,
            ).putFloat(y1)
            .putFloat(z1)
            .putFloat(r)
            .putFloat(g)
            .putFloat(b)
            .putFloat(a)
            .putFloat(1f)
            .putFloat(0f)
        particleData
            .putFloat(
                x2,
            ).putFloat(y2)
            .putFloat(z2)
            .putFloat(r)
            .putFloat(g)
            .putFloat(b)
            .putFloat(a)
            .putFloat(1f)
            .putFloat(1f)
        particleData
            .putFloat(
                x3,
            ).putFloat(y3)
            .putFloat(z3)
            .putFloat(r)
            .putFloat(g)
            .putFloat(b)
            .putFloat(a)
            .putFloat(0f)
            .putFloat(1f)
    }

    private fun uploadTerrainComposition(
        size: Int,
        bytes: ByteArray,
    ) {
        val created = terrainCompTex == 0
        if (created) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            terrainCompTex = ids[0]
            terrainCompTexSize = 0
        }
        if (terrainCompTex == 0) return
        val buf =
            terrainCompUploadBuffer?.takeIf { it.capacity() >= bytes.size }
                ?: ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).also {
                    terrainCompUploadBuffer = it
                }
        buf.clear()
        buf.put(bytes, 0, bytes.size)
        buf.flip()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, terrainCompTex)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        if (created || terrainCompTexSize != size) {
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                GLES20.GL_LUMINANCE,
                size,
                size,
                0,
                GLES20.GL_LUMINANCE,
                GLES20.GL_UNSIGNED_BYTE,
                buf,
            )
            terrainCompTexSize = size
        } else {
            GLES20.glTexSubImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                0,
                0,
                size,
                size,
                GLES20.GL_LUMINANCE,
                GLES20.GL_UNSIGNED_BYTE,
                buf,
            )
        }
    }

    private fun buildSkyDome() {
        val (verts, idx) = buildIcosphere(2)
        skyIndexCount = idx.size
        val vBuf =
            ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).also { b ->
                verts.forEach { b.putFloat(it) }
                b.flip()
            }
        val iBuf =
            ByteBuffer.allocateDirect(idx.size * 2).order(ByteOrder.nativeOrder()).also { b ->
                idx.forEach { b.putShort(it.toShort()) }
                b.flip()
            }
        val ids = IntArray(2)
        GLES20.glGenBuffers(2, ids, 0)
        skyVbo = ids[0]
        skyIbo = ids[1]
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, skyVbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, vBuf.remaining(), vBuf, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, skyIbo)
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, iBuf.remaining(), iBuf, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun buildWaterPlane() {
        val lo = 128f - 1536f
        val hi = 128f + 1536f
        val verts =
            floatArrayOf(
                lo,
                lo,
                0f,
                0f,
                0f,
                hi,
                lo,
                0f,
                1f,
                0f,
                hi,
                hi,
                0f,
                1f,
                1f,
                lo,
                hi,
                0f,
                0f,
                1f,
            )
        val idx = shortArrayOf(0, 1, 2, 0, 2, 3)
        val vBuf =
            ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).also { b ->
                verts.forEach { b.putFloat(it) }
                b.flip()
            }
        val iBuf =
            ByteBuffer.allocateDirect(idx.size * 2).order(ByteOrder.nativeOrder()).also { b ->
                idx.forEach { b.putShort(it) }
                b.flip()
            }
        val ids = IntArray(2)
        GLES20.glGenBuffers(2, ids, 0)
        waterVbo = ids[0]
        waterIbo = ids[1]
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, waterVbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, vBuf.remaining(), vBuf, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, waterIbo)
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, iBuf.remaining(), iBuf, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun buildParticleBuffers() {
        val idx = ByteBuffer.allocateDirect(maxParticles * 6 * 2).order(ByteOrder.nativeOrder())
        for (q in 0 until maxParticles) {
            val b = q * 4
            idx.putShort(b.toShort()).putShort((b + 1).toShort()).putShort((b + 2).toShort())
            idx.putShort(b.toShort()).putShort((b + 2).toShort()).putShort((b + 3).toShort())
        }
        idx.flip()
        val ids = IntArray(2)
        GLES20.glGenBuffers(2, ids, 0)
        particleVbo = ids[0]
        particleIbo = ids[1]
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, particleVbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, maxParticles * 4 * particleStride, null, GLES20.GL_DYNAMIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, particleIbo)
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, idx.remaining(), idx, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun buildWeatherBuffers() {
        val vertexCount = weatherDropCount * 4
        val indexCount = weatherDropCount * 6
        val vBuf = ByteBuffer.allocateDirect(vertexCount * weatherStride).order(ByteOrder.nativeOrder())
        val fBuf = vBuf.asFloatBuffer()
        val iBuf = ByteBuffer.allocateDirect(indexCount * 2).order(ByteOrder.nativeOrder())
        val sBuf = iBuf.asShortBuffer()

        var state = 0x9E3779B9L

        fun nextRand(): Float {
            state = state * 6364136223846793005L + 1442695040888963407L
            return ((state ushr 40) and 0xFFFFFFL).toFloat() / 16777216f
        }

        val cornerU = floatArrayOf(-0.5f, 0.5f, 0.5f, -0.5f)
        val cornerV = floatArrayOf(-0.5f, -0.5f, 0.5f, 0.5f)
        for (i in 0 until weatherDropCount) {
            val sx = nextRand() - 0.5f
            val sy = nextRand() - 0.5f
            val sz = nextRand() - 0.5f
            val phase = i.toFloat() / weatherDropCount.toFloat()
            val variance = nextRand()
            for (c in 0 until 4) {
                fBuf.put(sx).put(sy).put(sz)
                fBuf.put(cornerU[c]).put(cornerV[c])
                fBuf.put(phase).put(variance)
            }
            val base = (i * 4).toShort()
            sBuf.put(base)
            sBuf.put((base + 1).toShort())
            sBuf.put((base + 2).toShort())
            sBuf.put(base)
            sBuf.put((base + 2).toShort())
            sBuf.put((base + 3).toShort())
        }
        vBuf.position(0)
        iBuf.position(0)

        val ids = IntArray(2)
        GLES20.glGenBuffers(2, ids, 0)
        weatherVbo = ids[0]
        weatherIbo = ids[1]
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, weatherVbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, vertexCount * weatherStride, vBuf, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, weatherIbo)
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, indexCount * 2, iBuf, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    fun drawWeatherPrecip(
        program: GlesProgram?,
        viewProj: FloatArray,
        frame: WeatherFrame,
        cameraPos: FloatArray,
        timeSeconds: Float,
        maxDropCount: Int = weatherDropCount,
        linearOutput: Boolean = false,
    ) {
        if (program == null || weatherVbo == 0 || weatherIbo == 0) return
        val activeDropCount = resolveActiveWeatherDropCount(maxDropCount, weatherDropCount)
        if (activeDropCount <= 0 || !frame.isPrecipitationVisible || frame.activeDensity <= 0.01f) return

        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        program.use()
        GLES20.glUniformMatrix4fv(program.uniform("uViewProj"), 1, false, viewProj, 0)
        GLES20.glUniform3f(program.uniform("uCameraPos"), cameraPos[0], cameraPos[1], cameraPos[2])
        GLES20.glUniform3f(program.uniform("uVolumeSize"), frame.volumeSizeX, frame.volumeSizeY, frame.volumeSizeZ)
        GLES20.glUniform1f(program.uniform("uTime"), timeSeconds)
        GLES20.glUniform1f(program.uniform("uDensity"), frame.activeDensity)
        GLES20.glUniform1f(program.uniform("uKind"), frame.precipitationKind.shaderId)
        GLES20.glUniform1f(program.uniform("uFallSpeed"), frame.fallSpeedMetersPerSec)
        GLES20.glUniform2f(program.uniform("uWindDrift"), frame.windDriftX, frame.windDriftY)
        GLES20.glUniform2f(program.uniform("uDropSize"), frame.dropWidthMeters, frame.streakHeightMeters)
        GLES20.glUniform1f(program.uniform("uSwayAmp"), frame.swayAmplitudeMeters)
        GLES20.glUniform3f(program.uniform("uTint"), frame.tintR, frame.tintG, frame.tintB)
        GLES20.glUniform1f(program.uniform("uLightningBoost"), frame.lightningFlashIntensity)
        val linearOutLoc = program.uniform("uLinearOutput")
        if (linearOutLoc >= 0) {
            GLES20.glUniform1f(linearOutLoc, if (linearOutput) 1f else 0f)
        }

        val locPos = program.attrib("aPosition")
        val locUv = program.attrib("aUv")
        val locSeed = program.attrib("aSeed")
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, weatherVbo)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, weatherIbo)
        if (locPos >= 0) {
            GLES20.glEnableVertexAttribArray(locPos)
            GLES20.glVertexAttribPointer(locPos, 3, GLES20.GL_FLOAT, false, weatherStride, 0)
        }
        if (locUv >= 0) {
            GLES20.glEnableVertexAttribArray(locUv)
            GLES20.glVertexAttribPointer(locUv, 2, GLES20.GL_FLOAT, false, weatherStride, 12)
        }
        if (locSeed >= 0) {
            GLES20.glEnableVertexAttribArray(locSeed)
            GLES20.glVertexAttribPointer(locSeed, 2, GLES20.GL_FLOAT, false, weatherStride, 20)
        }
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, activeDropCount * 6, GLES20.GL_UNSIGNED_SHORT, 0)
        if (locSeed >= 0) GLES20.glDisableVertexAttribArray(locSeed)
        if (locUv >= 0) GLES20.glDisableVertexAttribArray(locUv)
        if (locPos >= 0) GLES20.glDisableVertexAttribArray(locPos)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)

        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glDepthMask(true)
    }

    /** Record all texture UUIDs currently bound to terrain detail and water normal-map samplers. */
    fun collectActiveTextures(out: MutableSet<UUID>) {
        for (i in 0..3) {
            if (detailApplied[i]) {
                detailIds[i]?.let { out += it }
            }
        }
        waterNormalId?.let { out += it }
    }

    fun onBeforeDestroyTexture(
        oldGlId: Int,
        replacementGlId: Int?,
    ) {
        val replacementFlipY = replacementGlId?.takeIf { it != 0 }?.let { textures.isTopDownGlId(it) } ?: false
        handleGlesTerrainDetailTextureDestroy(
            oldGlId = oldGlId,
            replacementGlId = replacementGlId,
            detailGlIds = detailGlIds,
            detailApplied = detailApplied,
            detailIds = detailIds,
            detailIsPreview = detailIsPreview,
            detailFlipY = detailFlipY,
            replacementFlipY = replacementFlipY,
        )
        if (oldGlId != 0 && waterNormalGlId == oldGlId) {
            val validReplacement = replacementGlId?.takeIf { it != 0 }
            waterNormalGlId = validReplacement ?: 0
            waterNormalFlipY = if (validReplacement != null) replacementFlipY else false
            if (validReplacement == null) {
                waterNormalId = null
            }
        }
    }

    /** Drop stale texture UUID and GL handle state after `EGL_CONTEXT_LOST` without issuing GL delete calls. */
    fun handleContextLost() {
        for (i in 0..3) {
            detailGlIds[i] = 0
            detailApplied[i] = false
            detailIds[i] = null
            detailIsPreview[i] = false
            detailFlipY[i] = false
        }
        waterNormalId = null
        waterNormalGlId = 0
        waterNormalFlipY = false
        shadowFbo = 0
        shadowDepthTex = 0
        shadowSize = 0
        shadowActiveThisFrame = false
        invalidateShadowCache()
    }

    fun destroy() {
        destroyShadowResources()
        terrainMesh?.destroy()
        terrainMesh = null
        terrainAppliedStep = if (isEs3) TerrainLodPolicy.STEP_FULL else TerrainLodPolicy.STEP_MEDIUM
        terrainLastStrideRebuildNanos = 0L
        if (terrainCompTex != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(terrainCompTex), 0)
            terrainCompTex = 0
        }
        terrainCompTexSize = 0
        terrainCompValues = null
        terrainCompBytes = null
        terrainCompUploadBuffer = null
        terrainPosScratch = null
        terrainNrmScratch = null
        terrainUvScratch = null
        terrainScratchCols = 0
        terrainThrottle.reset()
        for (i in 0..3) {
            detailIds[i]?.let { textures.touch(it) }
            detailGlIds[i] = 0
            detailApplied[i] = false
            detailIds[i] = null
            detailIsPreview[i] = false
            detailFlipY[i] = false
        }
        waterNormalId?.let { textures.touch(it) }
        waterNormalId = null
        waterNormalGlId = 0
        waterNormalFlipY = false
        val bufs =
            intArrayOf(skyVbo, skyIbo, waterVbo, waterIbo, particleVbo, particleIbo, weatherVbo, weatherIbo)
                .filter {
                    it !=
                        0
                }.toIntArray()
        if (bufs.isNotEmpty()) GLES20.glDeleteBuffers(bufs.size, bufs, 0)
        skyVbo = 0
        skyIbo = 0
        waterVbo = 0
        waterIbo = 0
        particleVbo = 0
        particleIbo = 0
        weatherVbo = 0
        weatherIbo = 0
    }

    private fun buildIcosphere(subdivisions: Int): Pair<FloatArray, IntArray> {
        val t = ((1.0 + sqrt(5.0)) / 2.0).toFloat()
        val verts =
            mutableListOf(
                -1f,
                t,
                0f,
                1f,
                t,
                0f,
                -1f,
                -t,
                0f,
                1f,
                -t,
                0f,
                0f,
                -1f,
                t,
                0f,
                1f,
                t,
                0f,
                -1f,
                -t,
                0f,
                1f,
                -t,
                t,
                0f,
                -1f,
                t,
                0f,
                1f,
                -t,
                0f,
                -1f,
                -t,
                0f,
                1f,
            )

        fun normalizeAt(i: Int) {
            val x = verts[i * 3]
            val y = verts[i * 3 + 1]
            val z = verts[i * 3 + 2]
            val l = sqrt(x * x + y * y + z * z).coerceAtLeast(1e-6f)
            verts[i * 3] = x / l
            verts[i * 3 + 1] = y / l
            verts[i * 3 + 2] = z / l
        }
        for (i in 0 until verts.size / 3) normalizeAt(i)
        var faces =
            mutableListOf(
                0,
                11,
                5,
                0,
                5,
                1,
                0,
                1,
                7,
                0,
                7,
                10,
                0,
                10,
                11,
                1,
                5,
                9,
                5,
                11,
                4,
                11,
                10,
                2,
                10,
                7,
                6,
                7,
                1,
                8,
                3,
                9,
                4,
                3,
                4,
                2,
                3,
                2,
                6,
                3,
                6,
                8,
                3,
                8,
                9,
                4,
                9,
                5,
                2,
                4,
                11,
                6,
                2,
                10,
                8,
                6,
                7,
                9,
                8,
                1,
            )
        repeat(subdivisions) {
            val midCache = HashMap<Long, Int>()

            fun midpoint(
                a: Int,
                b: Int,
            ): Int {
                val key = (minOf(a, b).toLong() shl 32) or maxOf(a, b).toLong()
                return midCache.getOrPut(key) {
                    val idx = verts.size / 3
                    verts += (verts[a * 3] + verts[b * 3]) * 0.5f
                    verts += (verts[a * 3 + 1] + verts[b * 3 + 1]) * 0.5f
                    verts += (verts[a * 3 + 2] + verts[b * 3 + 2]) * 0.5f
                    normalizeAt(idx)
                    idx
                }
            }
            val next = ArrayList<Int>(faces.size * 4)
            var i = 0
            while (i < faces.size) {
                val v0 = faces[i]
                val v1 = faces[i + 1]
                val v2 = faces[i + 2]
                val a = midpoint(v0, v1)
                val b = midpoint(v1, v2)
                val c = midpoint(v2, v0)
                next.addAll(listOf(v0, a, c, v1, b, a, v2, c, b, a, b, c))
                i += 3
            }
            faces = next
        }
        return verts.toFloatArray() to faces.toIntArray()
    }
}

/**
 * Orthographic worn-HUD pass for the OpenGL ES engine: clears only the depth buffer over the
 * rendered 3D world, applies [HudLayout.fitMatrix], handles HUD taps via [HudLayout.pick], and
 * projects TalkBack [VirtualWorldNode] rectangles.
 */
internal class GlesHudPass(
    private val session: ViewerSession,
    meshes: MeshFetcher,
    sculpts: SculptFetcher,
    private val textures: GlesTextureCache,
    private val isEs3: Boolean,
    private val sharedPool: SharedRenderResourcePool? = null,
    lodFactorProvider: () -> Float = { 2f },
    geometrySignature: (SimObject) -> Int = { it.params.hashCode() },
    private val uploadFacesOverride: ((SimObject, Int) -> List<GlesMeshBuffer>?)? = null,
    onHudMediaPickProvider: () -> ((PickHit) -> Unit)? = { null },
    onHudClickActionProvider: () -> ((PickHit, Int) -> Unit)? = { null },
    private val materialFetcher: MaterialFetcher? = null,
) {
    private data class HudMember(
        val obj: SimObject,
        val placement: HudPrimPlacement,
        val faces: List<GlesMeshBuffer>,
        val apps: List<FaceAppearance?>,
        val localMatrix: FloatArray,
    )

    private class GlesHudSlot(
        val hudId: Long,
        val members: ArrayList<HudMember> = ArrayList(),
        var placements: List<HudPrimPlacement> = emptyList(),
        var extents: HudExtents? = null,
        var fingerprint: Int = 0,
        var incomplete: Boolean = false,
    )

    private val passCoordinator = SharedHudPassCoordinator(
        session = session,
        meshes = meshes,
        sculpts = sculpts,
        lodFactorProvider = lodFactorProvider,
        geometrySignature = geometrySignature,
        onHudMediaPickProvider = onHudMediaPickProvider,
        onHudClickActionProvider = onHudClickActionProvider,
    )
    private val slots = LinkedHashMap<Long, GlesHudSlot>()
    private val orthoProj = FloatArray(16)
    private var aspect: Float = 1f

    fun setViewport(
        width: Int,
        height: Int,
    ) {
        aspect = (width.toFloat() / height.coerceAtLeast(1)).coerceAtLeast(0.1f)
        Matrix.orthoM(orthoProj, 0, -aspect, aspect, -1f, 1f, -10f, 10f)
    }

    private fun resolvePbr(
        obj: SimObject,
        faceIndex: Int,
        requestFetch: Boolean,
    ): ResolvedPbr? {
        val matId = obj.materialIds.getOrNull(faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
        val matOverride = session.scene.overridesFor(obj.localId)?.get(faceIndex)
        if (matId == null && matOverride == null) return null
        val fetched = if (matId != null) {
            if (requestFetch) materialFetcher?.request(matId)
            materialFetcher?.peek(matId)
        } else {
            null
        }
        return ResolvedPbr.resolve(fetched, matOverride)
    }

    /** Record all texture UUIDs currently bound to displayed HUD prim faces. */
    fun collectActiveTextures(out: MutableSet<UUID>) {
        for (slot in slots.values) {
            for (m in slot.members) {
                val liveObj = session.scene.get(m.obj.localId) ?: m.obj
                for (i in m.faces.indices) {
                    val buf = m.faces[i]
                    val app = liveObj.textures?.face(buf.faceIndex) ?: m.apps.getOrNull(i)
                    val mediaId = liveObj.mediaTextureIds.getOrNull(buf.faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
                    val pbr = resolvePbr(liveObj, buf.faceIndex, requestFetch = false)
                    GlesHudDrawPlanner.preloadTextureId(app, mediaId, pbr)?.let { out += it }
                }
            }
        }
    }

    fun syncAndDraw(
        program: GlesProgram?,
        visibleHudIds: List<Long>,
        transformFor: (Long) -> app.linkpoint.viewer.world.HudLayoutTransform,
        elapsedSeconds: Float = 0f,
    ): Boolean {
        if (visibleHudIds.isEmpty()) {
            if (slots.isNotEmpty()) {
                clearMembers()
                return true
            }
            return false
        }

        val visibleSet = visibleHudIds.toHashSet()
        var snapshotsDirty = false
        val iter = slots.entries.iterator()
        while (iter.hasNext()) {
            val (id, slot) = iter.next()
            if (id !in visibleSet || session.scene.get(id) == null) {
                destroySlotMembers(slot)
                iter.remove()
                snapshotsDirty = true
            }
        }

        val drawSlots = ArrayList<Pair<GlesHudSlot, SimObject>>(visibleHudIds.size)
        for (id in visibleHudIds) {
            val rootObj = session.scene.get(id) ?: continue
            val slot = slots.getOrPut(id) {
                snapshotsDirty = true
                GlesHudSlot(id)
            }
            val ms = session.scene.members(rootObj)
            val fp = passCoordinator.fingerprint(rootObj, ms)
            if (fp != slot.fingerprint || slot.incomplete || slot.extents == null) {
                rebuildSlot(slot, rootObj, ms, fp)
                snapshotsDirty = true
            }
            if (slot.extents != null && slot.members.isNotEmpty()) {
                drawSlots += slot to rootObj
            }
        }

        if (snapshotsDirty) {
            passCoordinator.publishSnapshots(visibleHudIds) { id ->
                slots[id]?.let { it.placements to it.extents }
            }
        }
        if (program == null || drawSlots.isEmpty()) return snapshotsDirty

        // Pre-upload HUD textures into GL before clearing depth or drawing any HUD face.
        var queuedHudTextures = false
        for ((slot, _) in drawSlots) {
            for (m in slot.members) {
                val liveObj = session.scene.get(m.obj.localId) ?: m.obj
                for (i in m.faces.indices) {
                    val buf = m.faces[i]
                    val app = liveObj.textures?.face(buf.faceIndex) ?: m.apps.getOrNull(i)
                    val mediaId = liveObj.mediaTextureIds.getOrNull(buf.faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
                    val pbr = resolvePbr(liveObj, buf.faceIndex, requestFetch = true)
                    val texId = GlesHudDrawPlanner.preloadTextureId(app, mediaId, pbr) ?: continue
                    if (GlesHudDrawPlanner.shouldEnqueuePreload(texId, mediaId) && !textures.isResidentFull(texId)) {
                        textures.enqueuePriority(
                            id = texId,
                            priorityTier = PriorityTextureLoadQueue.TIER_OTHER_AVATAR_OR_HUD,
                            distanceSq = 0f,
                            highPriority = true,
                        )
                        queuedHudTextures = true
                    }
                }
            }
        }
        if (queuedHudTextures && textures.canAcceptForegroundUpload()) {
            textures.drainPriorityQueueAndCollectUploaded(maxItems = 6)
        }

        val candidates = ArrayList<GlesHudFaceCandidate<GlesMeshBuffer>>()
        val syntheticMediaIds = HashSet<UUID>()
        for ((orderIndex, pair) in drawSlots.withIndex()) {
            val (slot, rootObj) = pair
            val ext = slot.extents ?: continue
            val transform = transformFor(slot.hudId)
            val point = AttachmentPoint.of(rootObj.attachmentPoint)
            val fit = HudLayout.fitMatrix(
                extents = ext,
                userScale = transform.scaleFactor,
                offsetH = transform.offsetX,
                offsetV = transform.offsetY,
                anchorY = point?.anchorY ?: 0f,
                anchorZ = point?.anchorZ ?: 0f,
                aspect = aspect,
                zOffset = orderIndex * SharedHudPassCoordinator.HUD_LAYER_Z_STEP,
                maxDepth = SharedHudPassCoordinator.HUD_LAYER_MAX_DEPTH,
                paddingH = transform.paddingH,
                paddingTop = transform.paddingTop,
                paddingBottom = transform.paddingBottom,
            )
            for (m in slot.members) {
                val liveObj = session.scene.get(m.obj.localId) ?: m.obj
                val modelMatrix = FloatArray(16)
                Matrix.multiplyMM(modelMatrix, 0, fit, 0, m.localMatrix, 0)
                val viewZ = modelMatrix[14]
                for (i in m.faces.indices) {
                    val buf = m.faces[i]
                    val app = liveObj.textures?.face(buf.faceIndex) ?: m.apps.getOrNull(i)
                    val mediaId = liveObj.mediaTextureIds.getOrNull(buf.faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
                    if (mediaId != null) {
                        val _ = syntheticMediaIds.add(mediaId)
                    }
                    val pbr = resolvePbr(liveObj, buf.faceIndex, requestFetch = true)
                    candidates += GlesHudFaceCandidate(
                        orderIndex = orderIndex,
                        viewZ = viewZ,
                        modelMatrix = modelMatrix,
                        mesh = buf,
                        appearance = app,
                        faceIndex = buf.faceIndex,
                        textureAnim = liveObj.textureAnim,
                        mediaTextureId = mediaId,
                        pbr = pbr,
                    )
                }
            }
        }

        val plan = GlesHudDrawPlanner.plan(
            candidates = candidates,
            whiteTextureId = textures.whiteTextureId,
            resolveTexture = { texId ->
                if (texId in syntheticMediaIds) {
                    textures.getResidentMedia(texId)
                } else {
                    textures.get(texId, highPriority = true)
                }
            },
            elapsedSeconds = elapsedSeconds,
        )
        executeDrawPlan(program, plan, RealGlesHudDrawOps)
        return snapshotsDirty
    }

    private fun executeDrawPlan(
        program: GlesProgram,
        plan: GlesHudDrawPlan<GlesMeshBuffer>,
        ops: GlesHudDrawOps,
    ) {
        GlesHudDrawPlanner.execute(
            plan = plan,
            ops = ops,
            onPrepareProgram = {
                program.use()
                GLES20.glUniformMatrix4fv(program.uniform("uOrthoProj"), 1, false, orthoProj, 0)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glUniform1i(program.uniform("uTex"), 0)
            },
            onDrawCommand = { cmd ->
                GLES20.glUniformMatrix4fv(program.uniform("uModel"), 1, false, cmd.modelMatrix, 0)
                ops.bindTexture2d(cmd.glTextureId)
                GLES20.glUniform1f(program.uniform("uTexFlipY"), if (cmd.textureFlipY) 1f else 0f)
                GLES20.glUniform4f(program.uniform("uColor"), cmd.r, cmd.g, cmd.b, cmd.a)
                GLES20.glUniform4f(
                    program.uniform("uUvTransform"),
                    cmd.repeatU,
                    cmd.repeatV,
                    cmd.offsetU,
                    cmd.offsetV,
                )
                GLES20.glUniform2f(program.uniform("uUvRot"), cos(cmd.rotation), sin(cmd.rotation))
                GLES20.glUniform1f(program.uniform("uAlphaCutoff"), cmd.alphaCutoff)
                val khr = cmd.khrBase
                GLES20.glUniform4f(
                    program.uniform("uKhrBaseXform"),
                    khr?.offsetU ?: 0f,
                    khr?.offsetV ?: 0f,
                    khr?.scaleU ?: 1f,
                    khr?.scaleV ?: 1f,
                )
                val khrRot = khr?.rotation ?: 0f
                GLES20.glUniform2f(
                    program.uniform("uKhrBaseRot"),
                    if (khrRot != 0f) cos(khrRot) else 1f,
                    if (khrRot != 0f) sin(khrRot) else 0f,
                )
                GlesGeometryBuilder.drawMesh(program, cmd.mesh)
            },
        )
    }

    fun pickAt(
        visibleHudIds: List<Long>,
        transformFor: (Long) -> app.linkpoint.viewer.world.HudLayoutTransform,
        x: Float,
        y: Float,
        viewWidth: Int,
        viewHeight: Int,
    ): app.linkpoint.viewer.world.HudPickHit? = passCoordinator.pickAt(visibleHudIds, transformFor, x, y, viewWidth, viewHeight)

    fun pickHud(
        hudRootId: Long,
        transform: app.linkpoint.viewer.world.HudLayoutTransform,
        x: Float,
        y: Float,
        viewWidth: Int,
        viewHeight: Int,
    ): app.linkpoint.viewer.world.HudPickHit? = passCoordinator.pickHud(hudRootId, transform, x, y, viewWidth, viewHeight)

    fun onTap(
        visibleHudIds: List<Long>,
        transformFor: (Long) -> app.linkpoint.viewer.world.HudLayoutTransform,
        x: Float,
        y: Float,
        viewWidth: Int,
        viewHeight: Int,
    ): Boolean = passCoordinator.onTap(visibleHudIds, transformFor, x, y, viewWidth, viewHeight)

    fun virtualNodes(
        visibleHudIds: List<Long>,
        transformFor: (Long) -> app.linkpoint.viewer.world.HudLayoutTransform,
        viewWidth: Int,
        viewHeight: Int,
    ): List<VirtualWorldNode> = passCoordinator.virtualNodes(visibleHudIds, transformFor, viewWidth, viewHeight)

    fun projectedHoverLabels(
        visibleHudIds: List<Long>,
        transformFor: (Long) -> app.linkpoint.viewer.world.HudLayoutTransform,
        viewWidth: Int,
        viewHeight: Int,
    ): List<ProjectedWorldLabel> = passCoordinator.projectedHoverLabels(visibleHudIds, transformFor, viewWidth, viewHeight)

    /**
     * Trigger a HUD touch on [localId] from an accessibility `ACTION_CLICK` or focused HUD activation,
     * preferring exact ray-picked face/UV/ST coordinates at `(centerX, centerY)` and falling back to
     * center UV when mesh geometry is still streaming or hollow at center (parity with `HudRenderer`).
     */
    fun activateVirtualPrim(
        visibleHudIds: List<Long>,
        transformFor: (Long) -> app.linkpoint.viewer.world.HudLayoutTransform,
        localId: Long,
        centerX: Float,
        centerY: Float,
        viewWidth: Int,
        viewHeight: Int,
    ): Boolean = passCoordinator.activateVirtualPrim(
        visibleIds = visibleHudIds,
        transformFor = transformFor,
        localId = localId,
        centerX = centerX,
        centerY = centerY,
        viewWidth = viewWidth,
        viewHeight = viewHeight,
    )

    private fun rebuildSlot(slot: GlesHudSlot, rootObj: SimObject, ms: List<SimObject>, fp: Int) {
        destroySlotMembers(slot)
        slot.fingerprint = fp
        slot.incomplete = false
        val pls = ms.mapNotNull { o ->
            session.scene.relativeTransform(o, rootObj)?.let { (p, r) -> HudPrimPlacement(o, p, r) }
        }
        slot.placements = pls
        slot.extents = HudLayout.extents(pls)
        for (p in pls) {
            val mask = Geometry.mirrorMask(p.obj.scale.x, p.obj.scale.y, p.obj.scale.z)
            val uploaded = uploadHudFaces(p.obj, mask)
            if (uploaded == null) {
                if (!passCoordinator.isPermanentAssetFailure(p.obj)) slot.incomplete = true
                continue
            }
            if (uploaded.isEmpty()) continue
            val m = Geometry.transform(
                p.position.x, p.position.y, p.position.z,
                p.rotation.x, p.rotation.y, p.rotation.z, p.rotation.w,
                kotlin.math.abs(p.obj.scale.x), kotlin.math.abs(p.obj.scale.y), kotlin.math.abs(p.obj.scale.z),
            )
            slot.members += HudMember(
                obj = p.obj,
                placement = p,
                faces = uploaded,
                apps = uploaded.map { p.obj.textures?.face(it.faceIndex) },
                localMatrix = m,
            )
        }
    }

    private fun destroySlotMembers(slot: GlesHudSlot) {
        for (m in slot.members) {
            val liveObj = session.scene.get(m.obj.localId) ?: m.obj
            for (i in m.faces.indices) {
                val buf = m.faces[i]
                val app = liveObj.textures?.face(buf.faceIndex) ?: m.apps.getOrNull(i)
                val mediaId = liveObj.mediaTextureIds.getOrNull(buf.faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
                GlesHudDrawPlanner.preloadTextureId(app, mediaId)?.let { textures.touch(it) }
            }
            for (f in m.faces) f.destroy()
        }
        slot.members.clear()
        slot.placements = emptyList()
        slot.extents = null
        slot.incomplete = false
    }

    private fun uploadHudFaces(o: SimObject, mask: Int): List<GlesMeshBuffer>? {
        uploadFacesOverride?.let { return it(o, mask) }
        val s = o.sculpt
        val sharedKey: SharedGeometryKey? =
            when {
                s != null && s.kind == SculptKind.MESH -> {
                    SharedGeometryKey.Mesh(s.assetId, passCoordinator.selectMeshLodName(o), mask)
                }

                s != null -> {
                    SharedGeometryKey.Sculpt(s.assetId, s.type, mask)
                }

                o.pcode == PCode.PRIM -> {
                    SharedGeometryKey.Prim(o.params, mask)
                }

                else -> {
                    null
                }
            }
        val pool = sharedPool
        if (pool != null && sharedKey != null) {
            val entry = pool.getGeometry(sharedKey)
            if (entry != null) {
                val packed = entry.currentGlesPacked()
                if (packed != null && packed.all { it.vertexCount <= 65535 || it.useUintIndices == isEs3 }) {
                    pool.recordPackedHit()
                    val uploaded =
                        packed.mapNotNull {
                            GlesGeometryBuilder.uploadPacked(
                                it,
                                dynamicUsage = false,
                                isEs3 = isEs3,
                            )
                        }
                    pool.consumeGeometryAfterGpuUpload(sharedKey, keepCpuFacesForSkinning = false)
                    return uploaded
                }
                if (pool.isBackendSwapPinned) {
                    val rebuiltPacked = entry.faces.mapNotNull { GlesGeometryBuilder.packStatic(it, isEs3 = isEs3) }
                    pool.attachGlesPacked(sharedKey, entry.faces, rebuiltPacked)
                    return rebuiltPacked.mapNotNull {
                        GlesGeometryBuilder.uploadPacked(
                            it,
                            dynamicUsage = false,
                            isEs3 = isEs3,
                        )
                    }
                }
                val uploaded =
                    entry.faces.mapNotNull {
                        GlesGeometryBuilder.uploadStatic(
                            it,
                            dynamicUsage = false,
                            isEs3 = isEs3,
                            scratchPool = pool.geometryScratchPool,
                        )
                    }
                pool.consumeGeometryAfterGpuUpload(sharedKey, keepCpuFacesForSkinning = false)
                return uploaded
            }
        }
        val rawFaces = passCoordinator.cpuFacesFor(o) ?: return null
        val faces = if (mask != 0) rawFaces.map { Geometry.mirrorFace(it, mask) } else rawFaces
        if (pool != null && sharedKey != null && pool.isBackendSwapPinned) {
            val packed = faces.mapNotNull { GlesGeometryBuilder.packStatic(it, isEs3 = isEs3) }
            pool.putGeometry(sharedKey, faces, glesPacked = packed)
            return packed.mapNotNull { GlesGeometryBuilder.uploadPacked(it, dynamicUsage = false, isEs3 = isEs3) }
        }
        return faces.mapNotNull {
            GlesGeometryBuilder.uploadStatic(
                it,
                isEs3 = isEs3,
                scratchPool = pool?.geometryScratchPool,
            )
        }
    }

    fun clearMembers() {
        for (slot in slots.values) destroySlotMembers(slot)
        slots.clear()
        passCoordinator.clearSnapshots()
    }

    fun destroy() = clearMembers()
}

internal data class GlesHudFaceCandidate<T>(
    val orderIndex: Int,
    val viewZ: Float,
    val modelMatrix: FloatArray,
    val mesh: T,
    val appearance: FaceAppearance?,
    val faceIndex: Int = 0,
    val textureAnim: TextureAnimParams? = null,
    val mediaTextureId: UUID? = null,
    val pbr: ResolvedPbr? = null,
)

internal data class GlesHudDrawCommand<T>(
    val orderIndex: Int,
    val viewZ: Float,
    val modelMatrix: FloatArray,
    val mesh: T,
    val glTextureId: Int,
    val r: Float,
    val g: Float,
    val b: Float,
    val a: Float,
    val repeatU: Float,
    val repeatV: Float,
    val offsetU: Float,
    val offsetV: Float,
    val rotation: Float,
    val alphaCutoff: Float,
    val textureFlipY: Boolean = false,
    val khrBase: TextureTransform? = null,
)

internal data class GlesHudDrawPlan<T>(
    val opaque: List<GlesHudDrawCommand<T>>,
    val blended: List<GlesHudDrawCommand<T>>,
)

internal interface GlesHudDrawOps {
    fun clearDepthBuffer()
    fun enableDepthTest()
    fun disableCullFace()
    fun depthMask(flag: Boolean)
    fun enableBlend()
    fun disableBlend()
    fun blendFuncSrcAlphaOneMinusSrcAlpha()
    fun bindTexture2d(glTextureId: Int)
}

private object RealGlesHudDrawOps : GlesHudDrawOps {
    override fun clearDepthBuffer() = GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT)
    override fun enableDepthTest() = GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    override fun disableCullFace() = GLES20.glDisable(GLES20.GL_CULL_FACE)
    override fun depthMask(flag: Boolean) = GLES20.glDepthMask(flag)
    override fun enableBlend() = GLES20.glEnable(GLES20.GL_BLEND)
    override fun disableBlend() = GLES20.glDisable(GLES20.GL_BLEND)
    override fun blendFuncSrcAlphaOneMinusSrcAlpha() = GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
    override fun bindTexture2d(glTextureId: Int) = GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, glTextureId)
}

internal object GlesHudDrawPlanner {
    private val DEFAULT_WHITE = floatArrayOf(1f, 1f, 1f, 1f)
    private val DEFAULT_APPEARANCE = FaceAppearance(FaceAppearance.NULL_ID, DEFAULT_WHITE, 1f, 1f, 0f)

    /** Returns the texture UUID to pre-upload for [app] / [mediaTextureId] / [pbr], skipping unset and invisible sentinel textures. */
    fun preloadTextureId(
        app: FaceAppearance?,
        mediaTextureId: UUID? = null,
        pbr: ResolvedPbr? = null,
    ): UUID? {
        val rawTexId = if (app?.hasTexture == true) app.textureId else null
        val sanitizedMediaId = mediaTextureId?.takeUnless { it == FaceAppearance.NULL_ID }
        val texId = effectiveBaseColorTexture(pbr, rawTexId, sanitizedMediaId) ?: return null
        return if (AvatarTextureSlots.isInvisibleTexture(texId)) null else texId
    }

    /**
     * Returns true when [texId] should be enqueued for asset fetching/preloading.
     * Synthetic media UUIDs resolved from [mediaTextureId] are populated by the media frame
     * pipeline rather than the texture asset fetcher and must never enqueue network fetches.
     */
    fun shouldEnqueuePreload(texId: UUID?, mediaTextureId: UUID? = null): Boolean {
        if (texId == null) return false
        val sanitizedMediaId = mediaTextureId?.takeUnless { it == FaceAppearance.NULL_ID }
        return sanitizedMediaId == null || texId != sanitizedMediaId
    }

    /**
     * Filter invisible/fully-transparent HUD faces, evaluate active `TEXTURE_ANIM` UV parameters
     * at [elapsedSeconds], classify remaining faces via [AlphaResolver.resolve], and partition
     * into opaque and back-to-front blended draw lists.
     */
    fun <T> plan(
        candidates: List<GlesHudFaceCandidate<T>>,
        whiteTextureId: Int,
        resolveTexture: (UUID) -> GlesTexture?,
        elapsedSeconds: Float = 0f,
    ): GlesHudDrawPlan<T> {
        val opaque = ArrayList<GlesHudDrawCommand<T>>(candidates.size)
        val blended = ArrayList<GlesHudDrawCommand<T>>()
        for (candidate in candidates) {
            val baseApp = candidate.appearance
            val anim = candidate.textureAnim
            val app = if (anim != null && anim.appliesToFace(candidate.faceIndex)) {
                anim.applyTo(baseApp ?: DEFAULT_APPEARANCE, candidate.faceIndex, elapsedSeconds)
            } else {
                baseApp
            }
            val pbr = candidate.pbr
            val c = app?.color ?: DEFAULT_WHITE
            val baseFactor = pbr?.baseColor
            val r = tintSrgbWithLinearFactor(c[0], baseFactor?.getOrElse(0) { 1f } ?: 1f)
            val g = tintSrgbWithLinearFactor(c[1], baseFactor?.getOrElse(1) { 1f } ?: 1f)
            val b = tintSrgbWithLinearFactor(c[2], baseFactor?.getOrElse(2) { 1f } ?: 1f)
            val effectiveAlpha = (c[3] * (baseFactor?.getOrElse(3) { 1f } ?: 1f)).coerceIn(0f, 1f)
            val alphaMode = pbr?.alphaMode
            val maskCutoff = if (alphaMode == AlphaMode.MASK) pbr.alphaCutoff.coerceIn(0f, 1f) else 0f
            val cullByAlpha = when (alphaMode) {
                AlphaMode.OPAQUE -> false
                AlphaMode.MASK -> maskCutoff > 0f && effectiveAlpha < maskCutoff
                AlphaMode.BLEND, null -> effectiveAlpha < 0.01f
            }
            if (cullByAlpha) continue
            val rawTexId = if (app?.hasTexture == true) app.textureId else null
            val sanitizedMediaId = candidate.mediaTextureId?.takeUnless { it == FaceAppearance.NULL_ID }
            val texId = effectiveBaseColorTexture(pbr, rawTexId, sanitizedMediaId)
            if (AvatarTextureSlots.isInvisibleTexture(texId)) continue
            val tex = texId?.let(resolveTexture)
            val cullByTransparentTexture = when (alphaMode) {
                AlphaMode.OPAQUE -> false
                AlphaMode.MASK -> maskCutoff > 0f && tex?.isFullyTransparent == true
                AlphaMode.BLEND, null -> tex?.isFullyTransparent == true
            }
            if (cullByTransparentTexture) continue
            val resolvedAlpha = AlphaResolver.resolve(
                hud = true,
                isInvisibleTexture = false,
                faceAlpha = effectiveAlpha,
                textureHasAlpha = tex?.hasAlpha == true,
                textureFullyTransparent = tex?.isFullyTransparent == true,
                pbrAlphaMode = pbr?.alphaMode,
                pbrAlphaCutoff = pbr?.alphaCutoff ?: 0.5f,
            )
            val khrBase = pbr?.textures?.get(TextureSlot.BASE_COLOR)
                ?.let { pbr.transforms[TextureSlot.BASE_COLOR] }
            val alphaCutoff = when (resolvedAlpha.kind) {
                ResolvedAlphaKind.BLEND -> 0.01f
                ResolvedAlphaKind.MASK -> resolvedAlpha.alphaCutoff
                ResolvedAlphaKind.OPAQUE, ResolvedAlphaKind.HIDDEN -> 0f
            }
            val cmd = GlesHudDrawCommand(
                orderIndex = candidate.orderIndex,
                viewZ = candidate.viewZ,
                modelMatrix = candidate.modelMatrix,
                mesh = candidate.mesh,
                glTextureId = tex?.glId ?: whiteTextureId,
                r = r,
                g = g,
                b = b,
                a = if (resolvedAlpha.isOpaque) 1f else effectiveAlpha,
                repeatU = app?.repeatU ?: 1f,
                repeatV = app?.repeatV ?: 1f,
                offsetU = app?.offsetU ?: 0f,
                offsetV = app?.offsetV ?: 0f,
                rotation = app?.rotation ?: 0f,
                alphaCutoff = alphaCutoff,
                textureFlipY = tex?.isTopDown == true,
                khrBase = khrBase,
            )
            if (resolvedAlpha.isBlended) {
                blended += cmd
            } else {
                opaque += cmd
            }
        }
        blended.sortWith(compareBy<GlesHudDrawCommand<T>>({ it.orderIndex }, { it.viewZ }))
        return GlesHudDrawPlan(opaque = opaque, blended = blended)
    }

    /**
     * Multiply an sRGB [FaceAppearance.color] channel by a linear glTF `baseColorFactor` channel
     * in linear space and convert back to sRGB, matching Filament's `prim`/`prim_mask`/`prim_blend`
     * HUD shaders. Skips the round-trip when [linearFactor] is `1f` to avoid floating-point drift
     * on legacy or untinted HUD colors.
     */
    private fun tintSrgbWithLinearFactor(srgbChannel: Float, linearFactor: Float): Float {
        if (linearFactor == 1f) return srgbChannel
        val linear = DynamicSH.srgbToLinear(srgbChannel.toDouble().coerceAtLeast(0.0)) *
            linearFactor.toDouble().coerceAtLeast(0.0)
        return DynamicSH.linearToSrgb(linear).toFloat()
    }

    /**
     * Execute the two-phase HUD pass (opaque with depth writes enabled, then blended with
     * depth writes disabled) and always restore `glDepthMask(true)` and `GL_BLEND` disabled.
     */
    fun <T> execute(
        plan: GlesHudDrawPlan<T>,
        ops: GlesHudDrawOps,
        onPrepareProgram: () -> Unit,
        onDrawCommand: (GlesHudDrawCommand<T>) -> Unit,
    ) {
        // Lumiya's classic HUD pass: clear depth only so all HUDs draw cleanly over the 3D scene.
        ops.clearDepthBuffer()
        ops.enableDepthTest()
        ops.disableCullFace()
        try {
            onPrepareProgram()
            if (plan.opaque.isNotEmpty()) {
                ops.disableBlend()
                ops.depthMask(true)
                for (cmd in plan.opaque) {
                    onDrawCommand(cmd)
                }
            }
            if (plan.blended.isNotEmpty()) {
                ops.enableBlend()
                ops.blendFuncSrcAlphaOneMinusSrcAlpha()
                ops.depthMask(false)
                for (cmd in plan.blended) {
                    onDrawCommand(cmd)
                }
            }
        } finally {
            ops.depthMask(true)
            ops.disableBlend()
        }
    }
}

internal fun resolveGlesTerrainDetailTextureIds(
    info: TerrainInfo,
    out: MutableList<UUID>,
    resolveMaterialBaseColor: ((UUID) -> UUID?)? = null,
) {
    for (i in 0..3) {
        val matId = info.materialIds.getOrNull(i)?.takeIf { it != FaceAppearance.NULL_ID }
        val pbrBaseId = if (matId != null && resolveMaterialBaseColor != null) {
            resolveMaterialBaseColor(matId)?.takeIf { it != FaceAppearance.NULL_ID }
        } else {
            null
        }
        out[i] = pbrBaseId ?: info.detailTextureIds.getOrNull(i) ?: FaceAppearance.NULL_ID
    }
}

internal fun reconcileGlesTerrainDetailSlots(
    detailTextureIds: List<UUID>,
    detailGlIds: IntArray,
    detailApplied: BooleanArray,
    detailIds: Array<UUID?>,
    detailIsPreview: BooleanArray,
    resolveTexture: (UUID) -> Pair<Int, Boolean>?,
    detailFlipY: BooleanArray? = null,
    resolveTopDown: ((UUID) -> Boolean)? = null,
    onUnbindTexture: (UUID) -> Unit = {},
) {
    for (i in 0..3) {
        val id = detailTextureIds.getOrNull(i) ?: FaceAppearance.NULL_ID
        if (id == FaceAppearance.NULL_ID) {
            detailIds[i]?.let(onUnbindTexture)
            detailGlIds[i] = 0
            detailApplied[i] = false
            detailIds[i] = null
            detailIsPreview[i] = false
            detailFlipY?.set(i, false)
            continue
        }
        if (detailIds[i] != id) {
            detailIds[i]?.let(onUnbindTexture)
            detailGlIds[i] = 0
            detailApplied[i] = false
            detailIds[i] = id
            detailIsPreview[i] = false
            detailFlipY?.set(i, false)
        }
        if (detailApplied[i] && detailGlIds[i] != 0 && !detailIsPreview[i]) continue
        val resolved = resolveTexture(id)
        if (resolved == null || resolved.first == 0) {
            detailGlIds[i] = 0
            detailApplied[i] = false
            detailIsPreview[i] = false
            detailFlipY?.set(i, false)
            continue
        }
        val (glId, isPreview) = resolved
        detailGlIds[i] = glId
        detailApplied[i] = true
        detailIds[i] = id
        detailIsPreview[i] = isPreview
        detailFlipY?.set(i, resolveTopDown?.invoke(id) == true)
    }
}

internal fun handleGlesTerrainDetailTextureDestroy(
    oldGlId: Int,
    replacementGlId: Int?,
    detailGlIds: IntArray,
    detailApplied: BooleanArray,
    detailIds: Array<UUID?>,
    detailIsPreview: BooleanArray,
    detailFlipY: BooleanArray? = null,
    replacementFlipY: Boolean = false,
) {
    if (oldGlId == 0) return
    val validReplacement = replacementGlId?.takeIf { it != 0 }
    for (i in 0..3) {
        if (detailGlIds[i] == oldGlId) {
            if (validReplacement != null) {
                detailGlIds[i] = validReplacement
                detailApplied[i] = true
                detailIsPreview[i] = false
                detailFlipY?.set(i, replacementFlipY)
            } else {
                detailGlIds[i] = 0
                detailApplied[i] = false
                detailIds[i] = null
                detailIsPreview[i] = false
                detailFlipY?.set(i, false)
            }
        }
    }
}

internal fun resolveActiveWeatherDropCount(maxDropCount: Int, capacity: Int): Int = maxDropCount.coerceIn(0, capacity.coerceAtLeast(0))

internal const val GLES_SUN_SHADOW_HALF_EXTENT: Float = 48f
internal const val GLES_SUN_SHADOW_LIGHT_DIST: Float = 96f
internal const val GLES_SUN_SHADOW_NEAR: Float = 2f
internal const val GLES_SUN_SHADOW_FAR: Float = GLES_SUN_SHADOW_LIGHT_DIST * 2.5f

/**
 * Conservative bounding-radius padding (meters) added to rigged avatars, rigged attachments,
 * and animesh so extended limbs or attachments near the shadow-box boundary are never clipped.
 */
internal const val GLES_RIGGED_SHADOW_RADIUS_PADDING_METERS: Float = 1.5f

/** Minimum normalized light-direction delta (`1 - dot`) that forces an immediate shadow redraw. */
internal const val GLES_SUN_SHADOW_LIGHT_DIR_EPSILON: Float = 0.0001f

/** Minimum snapped X/Y shadow origin delta (meters) that forces an immediate shadow redraw. */
internal const val GLES_SUN_SHADOW_ORIGIN_EPSILON_METERS: Float = 0.001f

/** Per-frame dynamic shadow redraw cadence on STANDARD / HIGH_END under FULL budget. */
internal const val GLES_SUN_SHADOW_FULL_CADENCE_FRAMES: Int = 1

/** Reduced dynamic shadow redraw cadence under BALANCED budget (`sunCascadeReduction == 1`). */
internal const val GLES_SUN_SHADOW_BALANCED_CADENCE_FRAMES: Int = 2

/** Reduced dynamic shadow redraw cadence on CONSTRAINED tier under FULL budget. */
internal const val GLES_SUN_SHADOW_CONSTRAINED_CADENCE_FRAMES: Int = 2

/** Reduced dynamic shadow redraw cadence on CONSTRAINED tier under BALANCED budget. */
internal const val GLES_SUN_SHADOW_CONSTRAINED_BALANCED_CADENCE_FRAMES: Int = 3

/** Maximum stationary frames before refreshing a cached GLES sun shadow map. */
internal const val GLES_SUN_SHADOW_MAX_STALE_FRAMES: Int = 30

/**
 * Pure-Kotlin column-major lookAt + texel-snapped light-view matrix builder for the directional
 * GLES sun shadow map. Writes directly into [outLightView] (length >= 16) with zero allocations
 * and no `android.opengl.Matrix` dependency so JVM unit tests run identically to device code.
 */
internal fun buildGlesSunShadowLightView(
    focusX: Float,
    focusY: Float,
    focusZ: Float,
    dirX: Float,
    dirY: Float,
    dirZ: Float,
    shadowSize: Int,
    outLightView: FloatArray,
    halfExtent: Float = GLES_SUN_SHADOW_HALF_EXTENT,
    lightDist: Float = GLES_SUN_SHADOW_LIGHT_DIST,
) {
    require(outLightView.size >= 16) {
        "outLightView must have length >= 16, got ${outLightView.size}"
    }
    val upX = 0f
    val upY = if (abs(dirZ) > 0.96f) 1f else 0f
    val upZ = if (abs(dirZ) > 0.96f) 0f else 1f

    // Forward axis f = normalize(center - eye) = (-dirX, -dirY, -dirZ)
    val fx = -dirX
    val fy = -dirY
    val fz = -dirZ

    // Right axis s = normalize(f x up)
    var sx = fy * upZ - fz * upY
    var sy = fz * upX - fx * upZ
    var sz = fx * upY - fy * upX
    val sLen = sqrt(sx * sx + sy * sy + sz * sz)
    if (sLen > 1e-6f) {
        sx /= sLen
        sy /= sLen
        sz /= sLen
    } else {
        sx = 1f
        sy = 0f
        sz = 0f
    }

    // True up axis u = s x f
    val ux = sy * fz - sz * fy
    val uy = sz * fx - sx * fz
    val uz = sx * fy - sy * fx

    val eyeX = focusX + dirX * lightDist
    val eyeY = focusY + dirY * lightDist
    val eyeZ = focusZ + dirZ * lightDist

    outLightView[0] = sx
    outLightView[1] = ux
    outLightView[2] = -fx
    outLightView[3] = 0f

    outLightView[4] = sy
    outLightView[5] = uy
    outLightView[6] = -fy
    outLightView[7] = 0f

    outLightView[8] = sz
    outLightView[9] = uz
    outLightView[10] = -fz
    outLightView[11] = 0f

    val rawTx = -(sx * eyeX + sy * eyeY + sz * eyeZ)
    val rawTy = -(ux * eyeX + uy * eyeY + uz * eyeZ)
    val rawTz = fx * eyeX + fy * eyeY + fz * eyeZ

    // Snap orthographic X/Y translation to shadow-map texel increments to suppress edge shimmering.
    val texelWorld = (halfExtent * 2f) / shadowSize.coerceAtLeast(1)
    outLightView[12] = floor((rawTx / texelWorld).toDouble()).toFloat() * texelWorld
    outLightView[13] = floor((rawTy / texelWorld).toDouble()).toFloat() * texelWorld
    outLightView[14] = rawTz
    outLightView[15] = 1f
}

/**
 * Pure-Kotlin bounding-sphere test against the snapped orthographic directional sun shadow volume
 * defined by [lightView], [halfExtent], [near], and [far].
 *
 * Returns `true` conservatively when bounds are non-finite or negative, and adds
 * [GLES_RIGGED_SHADOW_RADIUS_PADDING_METERS] for rigged casters so extended limbs/attachments
 * straddling the shadow boundary are never clipped.
 */
internal fun isSphereInGlesSunShadowVolume(
    lightView: FloatArray,
    centerX: Float,
    centerY: Float,
    centerZ: Float,
    radius: Float,
    isRigged: Boolean = false,
    halfExtent: Float = GLES_SUN_SHADOW_HALF_EXTENT,
    near: Float = GLES_SUN_SHADOW_NEAR,
    far: Float = GLES_SUN_SHADOW_FAR,
): Boolean {
    if (lightView.size < 16) return true
    if (!centerX.isFinite() || !centerY.isFinite() || !centerZ.isFinite() || !radius.isFinite() || radius < 0f) {
        return true
    }
    val effectiveRadius = radius + if (isRigged) GLES_RIGGED_SHADOW_RADIUS_PADDING_METERS else 0f
    val limitXY = halfExtent + effectiveRadius
    val vx = lightView[0] * centerX + lightView[4] * centerY + lightView[8] * centerZ + lightView[12]
    if (vx < -limitXY || vx > limitXY) return false
    val vy = lightView[1] * centerX + lightView[5] * centerY + lightView[9] * centerZ + lightView[13]
    if (vy < -limitXY || vy > limitXY) return false
    val vz = lightView[2] * centerX + lightView[6] * centerY + lightView[10] * centerZ + lightView[14]
    return vz >= -far - effectiveRadius && vz <= -near + effectiveRadius
}

/** Pure-Kotlin wrapper testing a [GlesDrawItem]'s world bounding sphere against [lightView]. */
internal fun <T> isDrawItemInGlesSunShadowVolume(
    item: GlesDrawItem<T>,
    lightView: FloatArray,
    halfExtent: Float = GLES_SUN_SHADOW_HALF_EXTENT,
    near: Float = GLES_SUN_SHADOW_NEAR,
    far: Float = GLES_SUN_SHADOW_FAR,
): Boolean = isSphereInGlesSunShadowVolume(
    lightView = lightView,
    centerX = item.worldCenterX,
    centerY = item.worldCenterY,
    centerZ = item.worldCenterZ,
    radius = item.worldBoundingRadius,
    isRigged = item.isRigged,
    halfExtent = halfExtent,
    near = near,
    far = far,
)

/**
 * Pure-Kotlin dynamic shadow redraw cadence divisor for [deviceTier] and [sunCascadeReduction].
 * `STANDARD` and `HIGH_END` under `BudgetTier.FULL` (`sunCascadeReduction == 0`) redraw every
 * frame (`1`); `BudgetTier.BALANCED` (`sunCascadeReduction >= 1`) and `DeviceTier.CONSTRAINED`
 * throttle dynamic shadow redraws to a reduced frame cadence.
 */
internal fun resolveGlesSunShadowMotionCadence(
    deviceTier: DeviceTier,
    sunCascadeReduction: Int,
): Int = when {
    deviceTier == DeviceTier.CONSTRAINED && sunCascadeReduction >= 1 ->
        GLES_SUN_SHADOW_CONSTRAINED_BALANCED_CADENCE_FRAMES

    deviceTier == DeviceTier.CONSTRAINED ->
        GLES_SUN_SHADOW_CONSTRAINED_CADENCE_FRAMES

    sunCascadeReduction >= 1 ->
        GLES_SUN_SHADOW_BALANCED_CADENCE_FRAMES

    else ->
        GLES_SUN_SHADOW_FULL_CADENCE_FRAMES
}

/** Returns `true` when the normalized light direction shifted beyond [epsilon]. */
internal fun hasGlesSunShadowLightDirChanged(
    prevDirX: Float,
    prevDirY: Float,
    prevDirZ: Float,
    curDirX: Float,
    curDirY: Float,
    curDirZ: Float,
    epsilon: Float = GLES_SUN_SHADOW_LIGHT_DIR_EPSILON,
): Boolean {
    if (!prevDirX.isFinite() || !prevDirY.isFinite() || !prevDirZ.isFinite()) return true
    val dot = (prevDirX * curDirX + prevDirY * curDirY + prevDirZ * curDirZ).coerceIn(-1f, 1f)
    return (1f - dot) >= epsilon
}

/** Returns `true` when the texel-snapped light-view origin shifted beyond its thresholds. */
internal fun hasGlesSunShadowSnappedOriginChanged(
    prevSnapX: Float,
    prevSnapY: Float,
    prevSnapZ: Float,
    curSnapX: Float,
    curSnapY: Float,
    curSnapZ: Float,
    xyEpsilon: Float = GLES_SUN_SHADOW_ORIGIN_EPSILON_METERS,
    zEpsilon: Float = GLES_SUN_SHADOW_ORIGIN_EPSILON_METERS,
): Boolean {
    if (!prevSnapX.isFinite() || !prevSnapY.isFinite() || !prevSnapZ.isFinite()) return true
    return abs(curSnapX - prevSnapX) >= xyEpsilon ||
        abs(curSnapY - prevSnapY) >= xyEpsilon ||
        abs(curSnapZ - prevSnapZ) >= zEpsilon
}

/**
 * Pure-Kotlin redraw policy modeled on [FilamentRenderPolicy.shouldRedrawProjectorShadowPass].
 *
 * [framesSinceLastRedraw] is 1-based (`1` on the frame immediately following a completed redraw).
 * Forces an immediate redraw on first active frame, target reallocation/resize, structural or
 * terrain visibility changes, light-direction shifts, or snapped shadow-origin steps; throttles
 * dynamic scene motion by [resolveGlesSunShadowMotionCadence]; and skips stationary redraws until
 * [framesSinceLastRedraw] reaches [maxStaleFrames].
 */
internal fun shouldRedrawGlesSunShadowMap(
    hasValidCachedShadow: Boolean,
    targetReallocated: Boolean,
    framesSinceLastRedraw: Int,
    structuralVersionChanged: Boolean,
    terrainVisibilityChanged: Boolean,
    shadowSizeChanged: Boolean,
    lightDirChanged: Boolean,
    snappedOriginChanged: Boolean,
    hasDynamicSceneMotion: Boolean,
    deviceTier: DeviceTier = DeviceTier.STANDARD,
    sunCascadeReduction: Int = 0,
    maxStaleFrames: Int = GLES_SUN_SHADOW_MAX_STALE_FRAMES,
): Boolean {
    if (!hasValidCachedShadow || targetReallocated) return true
    if (structuralVersionChanged || terrainVisibilityChanged || shadowSizeChanged) return true
    if (lightDirChanged || snappedOriginChanged) return true
    if (hasDynamicSceneMotion) {
        val cadence = resolveGlesSunShadowMotionCadence(
            deviceTier = deviceTier,
            sunCascadeReduction = sunCascadeReduction,
        )
        return framesSinceLastRedraw >= minOf(cadence, maxStaleFrames)
    }
    return framesSinceLastRedraw >= maxStaleFrames
}

/**
 * Pure-Kotlin gate deciding whether OpenGL ES directional sun shadow depth rendering should
 * execute for the current ES version, shadow detail, power mode, governor budget, GPU load,
 * and [deviceTier].
 */
internal fun shouldRenderGlesSunShadowMap(
    isEs3: Boolean,
    shadowDetail: Int,
    batterySaverEnabled: Boolean,
    sunCascadeReduction: Int = 0,
    gpuOverloaded: Boolean = false,
    deviceTier: DeviceTier = DeviceTier.STANDARD,
): Boolean {
    if (!isEs3 || !sunShadowsEnabled(shadowDetail) || batterySaverEnabled || gpuOverloaded) {
        return false
    }
    if (RenderTierPolicy.forTier(deviceTier).maxSunShadowCascades <= 0) {
        return false
    }
    if (sunCascadeReduction >= 2) {
        return false
    }
    if (deviceTier == DeviceTier.CONSTRAINED && sunCascadeReduction >= 1 && shadowDetail <= 1) {
        return false
    }
    return true
}

/**
 * Pure-Kotlin sun shadow-map target resolution for OpenGL ES 3.0, aligned with
 * [FilamentRenderPolicy.resolveShadowMapMaxSize] so [DeviceTier.CONSTRAINED] devices never
 * allocate depth targets larger than their tier ceiling.
 */
internal const val CATEGORY_BEACON_HEIGHT_METERS: Float = 96f

internal fun resolveGlesSunShadowMapSize(
    viewportWidth: Int,
    viewportHeight: Int,
    shadowDetail: Int,
    shadowResolutionScale: Float,
    gpuOverloaded: Boolean = false,
    batterySaverEnabled: Boolean = false,
    deviceTier: DeviceTier = DeviceTier.STANDARD,
): Int {
    val maxSize = FilamentRenderPolicy.resolveShadowMapMaxSize(
        shadowDetail = shadowDetail,
        gpuOverloaded = gpuOverloaded,
        batterySaver = batterySaverEnabled,
        deviceTier = deviceTier,
    ).coerceAtLeast(256)
    val baseDim = maxOf(viewportWidth, viewportHeight).coerceIn(minOf(512, maxSize), maxSize)
    return blurHappySize(baseDim, shadowResolutionScale).coerceIn(256, maxSize)
}
