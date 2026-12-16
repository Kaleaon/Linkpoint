package app.linkpoint.viewer.world

import app.linkpoint.core.env.AuroraAtmosphereFrame
import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvSample
import app.linkpoint.core.env.StarField
import app.linkpoint.core.env.WaterFog
import app.linkpoint.core.env.resolveCloudBind
import app.linkpoint.core.env.resolveHaloRainbowBind
import app.linkpoint.core.env.resolveStarBind
import app.linkpoint.core.env.resolveSunMoonBind
import app.linkpoint.core.env.starAlpha
import app.linkpoint.core.scene.DisplacerCut
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.WaterPrimRender
import app.linkpoint.core.scene.WaterRenderLayers
import com.google.android.filament.Box
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndexBuffer
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.VertexBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.sqrt

/** Float3 helper for the atmosphere uniforms below. */
private fun f3(a: DoubleArray) = floatArrayOf(a[0].toFloat(), a[1].toFloat(), a[2].toFloat())

/**
 * The shared atmosphere uniforms (the `uBlueHorizon` … `uSunMoonGlow`
 * parameters all the .mat files take): the sky, cloud and water materials
 * all take the same block from the same sample — and the water-prim
 * instances take it too — so one function binds it everywhere and the
 * four can never disagree.
 */
internal fun setAtmosphereUniforms(mi: MaterialInstance, s: EnvSample) {
    val sky = s.sky
    val st = s.state
    fun v(name: String, a: DoubleArray) {
        val f = f3(a)
        mi.setParameter(name, f[0], f[1], f[2])
    }
    v("uBlueHorizon", sky.blueHorizon)
    v("uBlueDensity", sky.blueDensity)
    v("uAmbient", sky.ambient)
    v("uSunlight", sky.sunlightColor)
    v("uGlow", sky.glow)
    v("uLightNorm", st.lightDirection)
    mi.setParameter("uHazeHorizon", sky.hazeHorizon.toFloat())
    mi.setParameter("uHazeDensity", sky.hazeDensity.toFloat())
    mi.setParameter("uDensityMultiplier", sky.densityMultiplier.toFloat())
    mi.setParameter("uMaxY", sky.maxY.toFloat())
    mi.setParameter("uCloudShadow", sky.cloudShadow.toFloat())
    mi.setParameter("uSunUp", if (st.sunUp) 1f else 0f)
    mi.setParameter("uSunMoonGlow", st.sunMoonGlowFactor.toFloat())
}

/**
 * The sky dome (atmospheric scattering with sun and moon discs), the star field on that
 * dome, the procedural cloud layer, and the animated water surface, driven by the region's
 * environment. Parameters are named as in materials/sky.mat, stars.mat, clouds.mat and water.mat.
 */
class EnvironmentRenderer(
    private val engine: Engine,
    private val scene: Scene,
    private val materials: Materials,
    private val gpuTextures: GpuTextures,
) {
    private val skyMi: MaterialInstance = materials.sky.createInstance()
    private val waterDriver = WaterMaterialDriver(engine, materials, gpuTextures)
    private var lastRegionWaterHeight = 20f

    /** True when the camera eye is currently below the region water surface. */
    val isEyeUnderwater: Boolean get() = waterDriver.isUnderwater

    /** Most recently synced region water elevation in meters. */
    val currentRegionWaterHeight: Float get() = lastRegionWaterHeight
    private val cloudMi: MaterialInstance = materials.clouds.createInstance()
    private val starsMi: MaterialInstance = materials.stars.createInstance()
    private var auroraSkyMi: MaterialInstance? = materials.auroraSky?.createInstance()
    private var godRaysMi: MaterialInstance? = materials.godRays?.createInstance()
    private var skyEntity = 0
    private var skyVb: VertexBuffer? = null
    private var skyIb: IndexBuffer? = null
    private var waterEntity = 0
    private var waterVb: VertexBuffer? = null
    private var waterIb: IndexBuffer? = null
    private var cloudEntity = 0
    private var cloudVb: VertexBuffer? = null
    private var cloudIb: IndexBuffer? = null
    private var starEntity = 0
    private var starVb: VertexBuffer? = null
    private var starIb: IndexBuffer? = null
    private var auroraSkyEntity = 0
    private var auroraSkyVb: VertexBuffer? = null
    private var auroraSkyIb: IndexBuffer? = null
    private var auroraSkyInScene = false
    private var godRaysEntity = 0
    private var godRaysVb: VertexBuffer? = null
    private var godRaysIb: IndexBuffer? = null
    private var godRaysInScene = false
    private var skyInScene = false
    private var waterInScene = false
    private var skyLayerVisible = true
    private var waterLayerVisible = true
    private var cloudsAndStarsVisible = true
    private var lastAppliedGodRaysStrength = 0f

    /** Whether the star field is currently in the scene: it is added on the
     * first successful bloom-texture bind and removed again if the bound id
     * moves to a map that has not landed yet, or while star_alpha is below
     * 0.001 — the viewer draws nothing with a null bloom texture and returns
     * early below the threshold (design §6, stars). */
    private var starInScene = false

    val isSkyVisible: Boolean get() = skyInScene
    val isCloudsActive: Boolean get() = cloudInScene
    val isStarsActive: Boolean get() = starInScene
    val isWaterVisible: Boolean get() = waterInScene
    val isAuroraSkyActive: Boolean get() = auroraSkyInScene
    val isGodRaysActive: Boolean get() = godRaysInScene
    val activeGodRaysStrength: Float get() = if (godRaysInScene) lastAppliedGodRaysStrength else 0f

    fun setLayerVisibility(
        showSky: Boolean,
        showWater: Boolean,
        showCloudsAndStars: Boolean = true,
    ) {
        skyLayerVisible = showSky
        waterLayerVisible = showWater
        cloudsAndStarsVisible = showCloudsAndStars
        if (skyEntity != 0) {
            if (showSky && !skyInScene) {
                scene.addEntity(skyEntity)
                skyInScene = true
            } else if (!showSky && skyInScene) {
                scene.remove(skyEntity)
                skyInScene = false
            }
        }
        if (!showSky || !showCloudsAndStars) {
            if (cloudInScene && cloudEntity != 0) {
                scene.remove(cloudEntity)
                cloudInScene = false
            }
            if (starInScene && starEntity != 0) {
                scene.remove(starEntity)
                starInScene = false
            }
        }
        if (!showSky) {
            if (auroraSkyInScene && auroraSkyEntity != 0) {
                scene.remove(auroraSkyEntity)
                auroraSkyInScene = false
            }
            if (godRaysInScene && godRaysEntity != 0) {
                scene.remove(godRaysEntity)
                godRaysInScene = false
                lastAppliedGodRaysStrength = 0f
            }
        }
        if (waterEntity != 0) {
            if (showWater && !waterInScene) {
                scene.addEntity(waterEntity)
                waterInScene = true
            } else if (!showWater && waterInScene) {
                scene.remove(waterEntity)
                waterInScene = false
            }
        }
    }

    /** Bloom-texture ids currently bound to uBloom / uBloomNext, so the bind
     * only re-issues when the bound id moves (same applied-id pattern as
     * WorldRenderer.refreshTextures). Null while the star field is off. */
    private var appliedBloom: UUID? = null
    private var appliedBloomTex: Texture? = null
    private var appliedBloomNext: UUID? = null
    private var appliedBloomNextTex: Texture? = null

    /** Sun/moon disc-texture ids currently bound to uSunTexture / uSunTextureNext /
     * uMoonTexture, so the bind only re-issues when the bound id moves (same
     * applied-id pattern as WorldRenderer.refreshTextures). Null while the
     * disc path is off. The moon binds the current texture only — the viewer
     * never cross-fades it (design §6, sun/moon discs). */
    private var appliedSun: UUID? = null
    private var appliedSunTex: Texture? = null
    private var appliedSunNext: UUID? = null
    private var appliedSunNextTex: Texture? = null
    private var appliedSunBlend = -1.0
    private var appliedMoon: UUID? = null
    private var appliedMoonTex: Texture? = null
    private var sunDiscEnabled = false
    private var moonDiscEnabled = false

    /** Rainbow/halo texture ids currently bound to uRainbowTexture /
     * uHaloTexture, so the bind only re-issues when the bound id moves (same
     * applied-id pattern as WorldRenderer.refreshTextures). Null while the
     * term is off. Neither texture cross-fades — the viewer binds the current
     * texture only (design §6, halo/rainbow, W-8). */
    private var appliedRainbow: UUID? = null
    private var appliedRainbowTex: Texture? = null
    private var appliedHalo: UUID? = null
    private var appliedHaloTex: Texture? = null
    private var rainbowEnabled = false
    private var haloEnabled = false

    /** Whether the cloud renderable is currently in the scene: it is added on the first
     * successful noise-texture bind and removed again if the bound id moves to a map that
     * has not landed yet — the viewer draws nothing with a null noise texture, no
     * placeholder (design §6, clouds). */
    private var cloudInScene = false

    /** Noise-texture ids currently bound to uCloudNoise / uCloudNoiseNext, so the bind
     * only re-issues when the bound id moves (same applied-id pattern as
     * WorldRenderer.refreshTextures). Null while the cloud layer is off. */
    private var appliedCloudNoise: UUID? = null
    private var appliedCloudNoiseTex: Texture? = null
    private var appliedCloudNoiseNext: UUID? = null
    private var appliedCloudNoiseNextTex: Texture? = null
    private var appliedCloudBlend = -1.0

    /**
     * Pure-Kotlin per-frame animation state: caches the latest 1 Hz [EnvSample]
     * animation inputs (cloud scroll rate, base cloud_pos_density1, water fog
     * density/modifier, water height, and underwater state) and accumulates
     * cloud scroll delta in place with zero per-frame heap allocations.
     */
    private val frameState = EnvironmentFrameAnimationState()

    /**
     * Displacer cuts for the region water (Killer Frost water prims, spec §3
     * `d`/`x`/`k`; Phase 5 track, step (c)+(d)): the latest world-space cut
     * geometries from [WorldRenderer.syncWaterPrims], stored here so
     * [update] can filter them against the live region water level — the
     * Z-range straddle test needs the level, which only update() knows.
     * Empty until the first sync that finds a displacer.
     */
    private var regionDisplacers: List<WaterPrimRender.DisplacerCutGeometry> = emptyList()

    /**
     * Push the latest displacer cuts for the region water (called from
     * [WorldRenderer.syncWaterPrims] on the object-sync cadence). The
     * uniforms themselves are applied in [update], filtered by the live
     * water level — a stored list is never applied stale, because update()
     * re-filters every sync.
     */
    fun setRegionWaterDisplacers(cuts: List<WaterPrimRender.DisplacerCutGeometry>) {
        regionDisplacers = cuts
    }

    init {
        buildSky()
        buildWater()
        buildClouds()
        buildStars()
        if (auroraSkyMi != null) buildAuroraSky()
        if (godRaysMi != null) buildGodRays()
        // Cloud noise samplers (design §6, clouds): bound white until the first fetch
        // lands; the renderable is not in the scene until then, so nothing samples
        // them. See bindCloudNoise() for the bind policy.
        cloudMi.setParameter("uCloudNoise", materials.white, materials.sampler)
        cloudMi.setParameter("uCloudNoiseNext", materials.white, materials.sampler)
        cloudMi.setParameter("uBlendFactor", 0f)
        // Bloom samplers (design §6, stars): bound white until the first fetch
        // lands; the renderable is not in the scene until then, so nothing samples
        // them. The blend factor is always 0.0 — renderStarsDeferred never
        // assigns it anything else. See bindStarBloom() for the bind policy.
        starsMi.setParameter("uBloom", materials.white, materials.sampler)
        starsMi.setParameter("uBloomNext", materials.white, materials.sampler)
        starsMi.setParameter("uBlendFactor", 0f)
        starsMi.setParameter("uCustomAlpha", 0f)
        starsMi.setParameter("uStarTime", 0f)
        starsMi.setParameter("uStarAngle", 0f)
        // Sun/moon disc samplers (design §6, sun/moon discs): bound white until the first fetch
        // lands; the shader's uUseSunTexture/uUseMoonTexture flags stay 0 until then, so no disc
        // is ever drawn from the placeholder. See bindSunMoonTextures() for the bind policy.
        skyMi.setParameter("uSunTexture", materials.white, materials.sampler)
        skyMi.setParameter("uSunTextureNext", materials.white, materials.sampler)
        skyMi.setParameter("uMoonTexture", materials.white, materials.sampler)
        skyMi.setParameter("uRainbowTexture", materials.white, materials.sampler)
        skyMi.setParameter("uHaloTexture", materials.white, materials.sampler)
        skyMi.setParameter("uSunBlend", 0f)
        skyMi.setParameter("uUseSunTexture", 0f)
        skyMi.setParameter("uUseMoonTexture", 0f)
        skyMi.setParameter("uUseRainbowTexture", 0f)
        skyMi.setParameter("uUseHaloTexture", 0f)
    }

    private fun buildSky() {
        val (verts, idx) = icosphere(2)
        val vb = VertexBuffer.Builder().bufferCount(1).vertexCount(verts.size / 3)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 12).build(engine)
        val vd = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).also { b ->
            verts.forEach { b.putFloat(it) }
            b.flip()
        }
        vb.setBufferAt(engine, 0, vd)
        val ib = IndexBuffer.Builder().indexCount(idx.size).bufferType(IndexBuffer.Builder.IndexType.USHORT).build(engine)
        val id = ByteBuffer.allocateDirect(idx.size * 2).order(ByteOrder.nativeOrder()).also { b ->
            idx.forEach { b.putShort(it.toShort()) }
            b.flip()
        }
        ib.setBuffer(engine, id)
        val e = EntityManager.get().create()
        RenderableManager.Builder(1).boundingBox(Box(0f, 0f, 0f, 1.0e6f, 1.0e6f, 1.0e6f))
            .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib, 0, idx.size).material(0, skyMi)
            .culling(false).priority(FilamentRenderPolicy.PRIORITY_SKY).castShadows(false).receiveShadows(false)
            .layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, WaterRenderLayers.NON_CASTER_LAYER_VALUES)
            .build(engine, e)
        if (skyLayerVisible) {
            scene.addEntity(e)
            skyInScene = true
        }
        skyEntity = e
        skyVb = vb
        skyIb = ib
    }

    /**
     * The cloud layer's dome (design §6, clouds): the same unit icosphere as the sky dome,
     * drawn at renderable priority 2 so this transparent layer blends over the sky (0) and
     * the stars (1) — the viewer's draw order is haze → heavenly bodies → stars → clouds.
     * The entity is built here but NOT added to the scene — bindCloudNoise() adds it on the
     * first successful noise-texture bind, matching the viewer drawing nothing with a
     * null noise texture.
     */
    private fun buildClouds() {
        val (verts, idx) = icosphere(2)
        val vb = VertexBuffer.Builder().bufferCount(1).vertexCount(verts.size / 3)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 12).build(engine)
        val vd = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).also { b ->
            verts.forEach { b.putFloat(it) }
            b.flip()
        }
        vb.setBufferAt(engine, 0, vd)
        val ib = IndexBuffer.Builder().indexCount(idx.size).bufferType(IndexBuffer.Builder.IndexType.USHORT).build(engine)
        val id = ByteBuffer.allocateDirect(idx.size * 2).order(ByteOrder.nativeOrder()).also { b ->
            idx.forEach { b.putShort(it.toShort()) }
            b.flip()
        }
        ib.setBuffer(engine, id)
        val e = EntityManager.get().create()
        RenderableManager.Builder(1).boundingBox(Box(0f, 0f, 0f, 1.0e6f, 1.0e6f, 1.0e6f))
            .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib, 0, idx.size).material(0, cloudMi)
            .culling(false).priority(FilamentRenderPolicy.PRIORITY_CLOUDS).castShadows(false).receiveShadows(false)
            .layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, WaterRenderLayers.NON_CASTER_LAYER_VALUES)
            .build(engine, e)
        cloudEntity = e
        cloudVb = vb
        cloudIb = ib
    }

    /**
     * The star field (design §6, stars): 1000 camera-facing billboard quads on the unit
     * dome, built once from the core [StarField] (deterministic seed — the viewer's
     * unseeded ll_frand is not reproducible). The quads are tangent to the sphere, so
     * they face the camera exactly — the dome is centred on the camera, so no per-frame
     * rebuild is needed. Drawn at renderable priority 1, between the sky (0) and the
     * clouds (2). The entity is built here but NOT added to the scene — bindStarBloom()
     * adds it on the first successful bloom-texture bind, matching the viewer drawing
     * nothing with a null bloom texture.
     */
    private fun buildStars() {
        val quads = StarField.buildQuads(StarField.generate())
        val vb = VertexBuffer.Builder().bufferCount(3).vertexCount(quads.positions.size / 3)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 12)
            .attribute(VertexBuffer.VertexAttribute.COLOR, 1, VertexBuffer.AttributeType.FLOAT4, 0, 16)
            .attribute(VertexBuffer.VertexAttribute.UV0, 2, VertexBuffer.AttributeType.FLOAT2, 0, 8).build(engine)
        fun floatBuf(a: FloatArray) = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder())
            .also { b ->
                a.forEach { b.putFloat(it) }
                b.flip()
            }
        vb.setBufferAt(engine, 0, floatBuf(quads.positions))
        vb.setBufferAt(engine, 1, floatBuf(quads.colors))
        vb.setBufferAt(engine, 2, floatBuf(quads.uvs))
        val ib = IndexBuffer.Builder().indexCount(quads.indices.size).bufferType(IndexBuffer.Builder.IndexType.USHORT).build(engine)
        val id = ByteBuffer.allocateDirect(quads.indices.size * 2).order(ByteOrder.nativeOrder())
            .also { b ->
                quads.indices.forEach { b.putShort(it.toShort()) }
                b.flip()
            }
        ib.setBuffer(engine, id)
        val e = EntityManager.get().create()
        RenderableManager.Builder(1).boundingBox(Box(0f, 0f, 0f, 1.0e6f, 1.0e6f, 1.0e6f))
            .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib, 0, quads.indices.size).material(0, starsMi)
            .culling(false).priority(FilamentRenderPolicy.PRIORITY_STARS_AND_AURORA).castShadows(false).receiveShadows(false)
            .layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, WaterRenderLayers.NON_CASTER_LAYER_VALUES)
            .build(engine, e)
        starEntity = e
        starVb = vb
        starIb = ib
    }

    private fun buildWater() {
        val lo = 128f - 1536f
        val hi = 128f + 1536f
        val vb = VertexBuffer.Builder().bufferCount(1).vertexCount(4)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 12).build(engine)
        val vd = ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder())
        for ((x, y) in listOf(lo to lo, hi to lo, hi to hi, lo to hi)) vd.putFloat(x).putFloat(y).putFloat(0f)
        vd.flip()
        vb.setBufferAt(engine, 0, vd)
        val ib = IndexBuffer.Builder().indexCount(6).bufferType(IndexBuffer.Builder.IndexType.USHORT).build(engine)
        val id = ByteBuffer.allocateDirect(12).order(ByteOrder.nativeOrder())
        for (i in shortArrayOf(0, 1, 2, 0, 2, 3)) id.putShort(i)
        id.flip()
        ib.setBuffer(engine, id)
        val e = EntityManager.get().create()
        RenderableManager.Builder(1).boundingBox(Box(128f, 128f, 0f, 1536f, 1536f, 1f))
            .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib, 0, 6).material(0, waterDriver.waterMi)
            .culling(false).priority(FilamentRenderPolicy.PRIORITY_WATER).castShadows(false).receiveShadows(false)
            // Water layer only: the refraction pass deselects this bit, so the
            // region water never appears in the behind-water target (see WaterRenderLayers).
            .layerMask(WaterRenderLayers.WATER_LAYER_SELECT, WaterRenderLayers.WATER_LAYER_VALUES)
            .build(engine, e)
        if (waterLayerVisible) {
            scene.addEntity(e)
            waterInScene = true
        }
        waterEntity = e
        waterVb = vb
        waterIb = ib
    }

    private fun buildAuroraSky() {
        val mi = auroraSkyMi ?: return
        val (verts, idx) = icosphere(2)
        val vb = VertexBuffer.Builder().bufferCount(1).vertexCount(verts.size / 3)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 12).build(engine)
        val vd = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).also { b ->
            verts.forEach { b.putFloat(it) }
            b.flip()
        }
        vb.setBufferAt(engine, 0, vd)
        val ib = IndexBuffer.Builder().indexCount(idx.size).bufferType(IndexBuffer.Builder.IndexType.USHORT).build(engine)
        val id = ByteBuffer.allocateDirect(idx.size * 2).order(ByteOrder.nativeOrder()).also { b ->
            idx.forEach { b.putShort(it.toShort()) }
            b.flip()
        }
        ib.setBuffer(engine, id)
        val e = EntityManager.get().create()
        RenderableManager.Builder(1).boundingBox(Box(0f, 0f, 0f, 1.0e6f, 1.0e6f, 1.0e6f))
            .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib, 0, idx.size).material(0, mi)
            .culling(false).priority(FilamentRenderPolicy.PRIORITY_STARS_AND_AURORA).castShadows(false).receiveShadows(false)
            .layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, WaterRenderLayers.NON_CASTER_LAYER_VALUES)
            .build(engine, e)
        auroraSkyEntity = e
        auroraSkyVb = vb
        auroraSkyIb = ib
    }

    private fun buildGodRays() {
        val mi = godRaysMi ?: return
        val (verts, idx) = icosphere(2)
        val vertexCount = verts.size / 3
        val uvs = FloatArray(vertexCount * 2) { 0.5f }
        val vb = VertexBuffer.Builder().bufferCount(2).vertexCount(vertexCount)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 12)
            .attribute(VertexBuffer.VertexAttribute.UV0, 1, VertexBuffer.AttributeType.FLOAT2, 0, 8)
            .build(engine)
        val pBuf = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder())
            .also { b ->
                verts.forEach { b.putFloat(it) }
                b.flip()
            }
        val uBuf = ByteBuffer.allocateDirect(uvs.size * 4).order(ByteOrder.nativeOrder())
            .also { b ->
                uvs.forEach { b.putFloat(it) }
                b.flip()
            }
        vb.setBufferAt(engine, 0, pBuf)
        vb.setBufferAt(engine, 1, uBuf)
        val ib = IndexBuffer.Builder().indexCount(idx.size).bufferType(IndexBuffer.Builder.IndexType.USHORT).build(engine)
        val iBuf = ByteBuffer.allocateDirect(idx.size * 2).order(ByteOrder.nativeOrder())
            .also { b ->
                idx.forEach { b.putShort(it.toShort()) }
                b.flip()
            }
        ib.setBuffer(engine, iBuf)
        val e = EntityManager.get().create()
        RenderableManager.Builder(1).boundingBox(Box(0f, 0f, 0f, 1.0e6f, 1.0e6f, 1.0e6f))
            .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib, 0, idx.size).material(0, mi)
            .culling(false).priority(FilamentRenderPolicy.PRIORITY_GOD_RAYS).castShadows(false).receiveShadows(false)
            // Keep sky god rays out of the projector shadow pass.
            .layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, WaterRenderLayers.NON_CASTER_LAYER_VALUES)
            .build(engine, e)
        godRaysEntity = e
        godRaysVb = vb
        godRaysIb = ib
    }

    private fun ensureAuroraSkyReady(): MaterialInstance? {
        auroraSkyMi?.let { return it }
        val mat = materials.auroraSky ?: return null
        val mi = mat.createInstance()
        auroraSkyMi = mi
        buildAuroraSky()
        return mi
    }

    private fun ensureGodRaysReady(): MaterialInstance? {
        godRaysMi?.let { return it }
        val mat = materials.godRays ?: return null
        val mi = mat.createInstance()
        godRaysMi = mi
        buildGodRays()
        return mi
    }

    /** Update per-frame sky aurora curtains and sun/moon radial god-ray uniforms + visibility. */
    fun updateAurora(
        aurora: AuroraAtmosphereFrame,
        timeSeconds: Float,
        aspect: Float,
        showSky: Boolean,
        effectiveAuroraStrength: Float = aurora.auroraStrength,
        effectiveGodRaysStrength: Float = aurora.godRaysStrength,
    ) {
        val wantAurora = showSky && skyLayerVisible && effectiveAuroraStrength > 0.005f
        val auroraMi = if (wantAurora) ensureAuroraSkyReady() else auroraSkyMi
        if (wantAurora && auroraMi != null && auroraSkyEntity != 0) {
            if (!auroraSkyInScene) {
                scene.addEntity(auroraSkyEntity)
                auroraSkyInScene = true
            }
            auroraMi.setParameter("uAuroraStrength", effectiveAuroraStrength)
            auroraMi.setParameter("uAuroraPhase", aurora.auroraPhase)
            auroraMi.setParameter("uTime", timeSeconds)
            auroraMi.setParameter("uAuroraPrimary", aurora.auroraPrimaryColor[0], aurora.auroraPrimaryColor[1], aurora.auroraPrimaryColor[2])
            auroraMi.setParameter("uAuroraSecondary", aurora.auroraSecondaryColor[0], aurora.auroraSecondaryColor[1], aurora.auroraSecondaryColor[2])
        } else if (auroraSkyInScene && auroraSkyEntity != 0) {
            scene.remove(auroraSkyEntity)
            auroraSkyInScene = false
        }

        val wantGodRays = showSky && skyLayerVisible && effectiveGodRaysStrength > 0.005f
        val raysMi = if (wantGodRays) ensureGodRaysReady() else godRaysMi
        if (wantGodRays && raysMi != null && godRaysEntity != 0) {
            if (!godRaysInScene) {
                scene.addEntity(godRaysEntity)
                godRaysInScene = true
            }
            raysMi.setParameter("uSunScreenPos", aurora.sunScreenU, aurora.sunScreenV)
            raysMi.setParameter("uRayColor", aurora.godRaysColor[0], aurora.godRaysColor[1], aurora.godRaysColor[2])
            raysMi.setParameter("uRayStrength", effectiveGodRaysStrength)
            raysMi.setParameter("uTime", timeSeconds)
            raysMi.setParameter("uAspect", aspect.coerceAtLeast(0.2f))
            lastAppliedGodRaysStrength = effectiveGodRaysStrength
        } else {
            if (godRaysInScene && godRaysEntity != 0) {
                scene.remove(godRaysEntity)
                godRaysInScene = false
            }
            lastAppliedGodRaysStrength = 0f
        }
    }

    /**
     * Lightweight per-frame animation tick for clouds, stars, region water
     * waves/reflections, and immediate underwater surface/fog transitions.
     * Safely no-ops and returns `false` before the first [EnvSample] arrives.
     * Returns `true` only when the underwater state (or water level) changed
     * and [Materials.refog] should be invoked.
     */
    fun updateFrame(
        waterHeight: Float,
        camera: FloatArray,
        timeSeconds: Float,
        lighting: Lighting,
    ): Boolean {
        if (!frameState.hasSample) return false
        lastRegionWaterHeight = waterHeight
        return frameState.stepFrame(
            waterHeight = waterHeight,
            cameraZ = camera[2],
            timeSeconds = timeSeconds,
            cloudInScene = cloudInScene,
            starInScene = starInScene,
            onUpdateCloudScroll = { x, y, z ->
                cloudMi.setParameter("uCloudPosDensity1", x, y, z)
            },
            onUpdateStars = { starTime, starAngle ->
                starsMi.setParameter("uStarTime", starTime)
                starsMi.setParameter("uStarAngle", starAngle)
            },
            onUpdateWater = { resolvedWaterHeight, eyeBelow ->
                waterDriver.updateFrame(
                    entity = waterEntity,
                    camera = camera,
                    timeSeconds = timeSeconds,
                    waterHeight = resolvedWaterHeight,
                    wantUnderwater = eyeBelow,
                )
            },
            onFogChanged = { modifiedFogDensity, resolvedWaterHeight ->
                lighting.fogDensity = modifiedFogDensity
                lighting.waterHeight = resolvedWaterHeight
            },
        )
    }

    /** Apply a new environment sample. [waterHeight] is the region's water level, [camera] the eye position. */
    fun update(s: EnvSample, waterHeight: Float, camera: FloatArray, timeSeconds: Float, pixelAngle: Float, lighting: Lighting) {
        setAtmosphereUniforms(skyMi, s)
        val sky = s.sky
        val st = s.state
        fun v(name: String, a: DoubleArray) {
            val f = f3(a)
            skyMi.setParameter(name, f[0], f[1], f[2])
        }
        v("uSunDir", st.sunDirection)
        v("uMoonDir", st.moonDirection)
        // The disc size is the sun/moon scale (LLSettingsSky sun_scale/moon_scale); the shader
        // turns it into the viewer's angular half-size (0.05 / 0.045 × scale, llvosky.cpp:72-73).
        skyMi.setParameter("uSunScale", sky.sunScale.toFloat())
        skyMi.setParameter("uMoonScale", sky.moonScale.toFloat())
        skyMi.setParameter("uMoonBrightness", sky.moonBrightness.toFloat())
        skyMi.setParameter("uMoonUp", if (st.moonUp) 1f else 0f)
        bindSunMoonTextures(s)
        bindRainbowHaloTextures(s)

        setAtmosphereUniforms(cloudMi, s)
        val c = s.sky
        val w = s.water
        val eyeBelow = WaterFog.cameraUnderWater(camera[2].toDouble(), waterHeight.toDouble())
        val cd = f3(c.cloudColor)
        cloudMi.setParameter("uCloudColor", cd[0], cd[1], cd[2])
        // Scroll fold (design §6, CLOUD_SCROLL resolved): the accumulated delta is
        // folded into the bound d1.xy with x negated — there is no scroll uniform in
        // the viewer; the shader's `uv1 += d1.xy` is the only consumer. The delta
        // lives in frameState because it persists across sky transitions
        // (LLEnvironment::mCloudScrollDelta) and advances smoothly in updateFrame().
        frameState.recordSync(
            cloudScrollRate = c.cloudScrollRate,
            cloudPosDensity1 = c.cloudPosDensity1,
            waterFogDensity = w.fogDensity,
            waterFogMod = w.fogMod,
            waterHeight = waterHeight,
            eyeUnderwater = eyeBelow,
            timeSeconds = timeSeconds,
            onUpdateCloudScroll = { x, y, z ->
                cloudMi.setParameter("uCloudPosDensity1", x, y, z)
            },
        )
        val d2 = f3(c.cloudPosDensity2)
        cloudMi.setParameter("uCloudPosDensity2", d2[0], d2[1], d2[2])
        cloudMi.setParameter("uCloudScale", c.cloudScale.toFloat())
        cloudMi.setParameter("uCloudVariance", c.cloudVariance.toFloat())
        bindCloudNoise(s)
        bindStarBloom(s, timeSeconds)

        val fog = f3(w.fogColor)
        val lc = f3(st.lightDiffuse)
        lastRegionWaterHeight = waterHeight
        val ns = f3(w.normalScale)
        waterDriver.update(
            entity = waterEntity,
            sample = s,
            camera = camera,
            params = WaterSurfaceParams(
                fogColorR = fog[0],
                fogColorG = fog[1],
                fogColorB = fog[2],
                fogDensity = w.fogDensity.toFloat(),
                fogModifier = w.fogMod,
                fresnelScale = w.fresnelScale.toFloat(),
                fresnelOffset = w.fresnelOffset.toFloat(),
                timeSeconds = timeSeconds,
                pixelAngle = pixelAngle,
                waterHeight = waterHeight,
                waveDir1X = w.wave1Direction[0].toFloat(),
                waveDir1Y = w.wave1Direction[1].toFloat(),
                waveDir2X = w.wave2Direction[0].toFloat(),
                waveDir2Y = w.wave2Direction[1].toFloat(),
                normalScaleMapX = ns[0],
                normalScaleMapY = ns[1],
                normalScaleMapZ = ns[2],
                normalMapCurrent = w.normalMap,
                normalMapNext = s.waterNext.normalMap,
                waterBlend = s.waterBlend.toFloat(),
                blurMultiplier = w.blurMultiplier,
                refractionAbove = w.scaleAbove.toFloat(),
                refractionBelow = w.scaleBelow.toFloat(),
                displacers = regionDisplacers,
                displacerTarget = DisplacerCut.REGION,
            ),
            wantUnderwater = eyeBelow,
        )

        // Surfaces are lit by the one scene light (design §6, all-effects audit E-1):
        // lightDirection is sun / moon / straight down, lightDiffuse sun / moon / black.
        lighting.lightDir = f3(st.lightDirection)
        lighting.lightColor = lc
        // Scene ambient (design §6, E-6, session 259): the RAW sky ambient by day
        // (EnvSample.ambientColor) — the viewer's AMBIENT uniform is getTotalAmbient()
        // (raw); the cloud-shadow raise is re-applied in-shader for the analytic amblit
        // term only and never reaches the probe scale, so Lighting.ambient (IBL
        // intensity + reflections fingerprint) must not carry it. The water ambient
        // above deliberately keeps the raised sunAmbient (the amblit analogue).
        lighting.ambient = f3(s.ambientColor)
        // Water fog (design §6, underwater bullet; session 247, E-4): the
        // per-sync fog uniforms for the alpha-path materials (`prim_blend.mat`
        // + `prim_lit_mask.mat`, via `Materials.refog`). The density is
        // modified for the underwater state here — the viewer's
        // `getModifiedWaterFogDensity`, applied in
        // `LLSettingsVOWater::applySpecial` (`llsettingsvo.cpp:1130-1131`) —
        // while the eye position itself is read directly in-shader via
        // Filament's `getWorldCameraPosition()`, so camera movement needs no
        // per-frame fog uniform broadcasts.
        lighting.fogColor = f3(w.fogColor)
        val modifiedFogDensity = WaterFog.modifiedWaterFogDensity(w.fogDensity, w.fogMod, eyeBelow)
        lighting.fogDensity = modifiedFogDensity.toFloat()
        lighting.fogKS = WaterFog.waterFogKS(st.lightDirection[2]).toFloat()
        lighting.waterHeight = waterHeight
        // The clear colour behind everything, for pixels the dome does not cover: the horizon colour.
        val horizon = Env.toneMapSky(Env.atmosphereColor(sky, st, doubleArrayOf(1.0, 0.0, 0.05)))
        lighting.sky = floatArrayOf(horizon[0].toFloat(), horizon[1].toFloat(), horizon[2].toFloat())
    }

    /**
     * Bind the reflections cubemap into the region water via [WaterMaterialDriver].
     */
    fun bindEnvironmentMap(texture: Texture?) {
        waterDriver.bindEnvironmentMap(texture)
    }

    /**
     * Bind the refraction texture into the region water via [WaterMaterialDriver].
     */
    fun bindRefractionMap(texture: Texture?) {
        waterDriver.bindRefractionMap(texture)
    }

    /** Rebind region water normal-map samplers after [Materials.sampler] anisotropy changes. */
    fun rebindWaterSamplers() {
        waterDriver.rebindNormalMapSamplers()
    }

    private fun bindCloudNoise(s: EnvSample) {
        if (!skyLayerVisible || !cloudsAndStarsVisible) {
            if (cloudInScene && cloudEntity != 0) {
                scene.remove(cloudEntity)
                cloudInScene = false
            }
            return
        }
        val curFetched = gpuTextures.get(s.sky.cloudId)
        val nxt = if (s.skyNext.cloudId != s.sky.cloudId) gpuTextures.get(s.skyNext.cloudId) else curFetched
        val cur = if (s.skyNext.cloudId != s.sky.cloudId) gpuTextures.peekResident(s.sky.cloudId) else nxt
        val bind = resolveCloudBind(s.sky.cloudId, s.skyNext.cloudId, cur != null, nxt != null, s.sky.cloudScrollRate, s.skyBlend)
        if (bind.bind) {
            if (!cloudInScene) {
                scene.addEntity(cloudEntity)
                cloudInScene = true
            }
            val curTex = cur!!.texture
            val nxtTex = (nxt ?: cur).texture
            if (appliedCloudNoise != bind.currentId || appliedCloudNoiseTex !== curTex) {
                cloudMi.setParameter("uCloudNoise", curTex, materials.sampler)
                appliedCloudNoise = bind.currentId
                appliedCloudNoiseTex = curTex
            }
            if (appliedCloudNoiseNext != bind.nextId || appliedCloudNoiseNextTex !== nxtTex) {
                cloudMi.setParameter("uCloudNoiseNext", nxtTex, materials.sampler)
                appliedCloudNoiseNext = bind.nextId
                appliedCloudNoiseNextTex = nxtTex
            }
            if (appliedCloudBlend != bind.blendFactor) {
                cloudMi.setParameter("uBlendFactor", bind.blendFactor.toFloat())
                appliedCloudBlend = bind.blendFactor
            }
        } else if (cloudInScene) {
            scene.remove(cloudEntity)
            cloudMi.setParameter("uCloudNoise", materials.white, materials.sampler)
            cloudMi.setParameter("uCloudNoiseNext", materials.white, materials.sampler)
            cloudInScene = false
            appliedCloudNoise = null
            appliedCloudNoiseTex = null
            appliedCloudNoiseNext = null
            appliedCloudNoiseNextTex = null
            appliedCloudBlend = -1.0
        }
    }

    /**
     * Fetch + bind the bloom textures for the star field (design §6, stars —
     * fetch + bind, session 211). Runs at most once per second
     * (syncEnvironment's throttle); [GpuTextures.get] returns null while a map
     * is still downloading or has failed, and retries on the next sync, like
     * the refreshTextures pattern — a failed map retries every sync, no
     * back-off built. The bind itself follows [resolveStarBind]: the current
     * map must be uploaded and `star_alpha` must clear 0.001 before the field
     * turns on, and while the next map is still downloading the current map is
     * bound to both slots. Applied ids are tracked so a bind re-issues only
     * when the bound id moves; a move to a not-yet-downloaded current map, or
     * a day sky (star_brightness near 0), takes the renderable back out of
     * the scene until it lands. The per-sync uniforms ride here too:
     * `uCustomAlpha` is the blended sky's `star_brightness / 500`
     * (renderStarsDeferred `:230`), `uStarTime` is the elapsed seconds the
     * twinkle runs on, and `uStarAngle` is the slow Z rotation
     * (`gFrameTimeSeconds * 0.01`, `:267`) — the trunk's `timeSeconds` is
     * elapsed since the environment started, so the rate matches and only a
     * constant rotation offset differs, which is unobservable.
     */
    private fun bindStarBloom(s: EnvSample, timeSeconds: Float) {
        if (!skyLayerVisible || !cloudsAndStarsVisible) {
            if (starInScene && starEntity != 0) {
                scene.remove(starEntity)
                starInScene = false
            }
            return
        }
        val alpha = starAlpha(s.sky.starBrightness)
        val curFetched = gpuTextures.get(s.sky.bloomId)
        val nxt = if (s.skyNext.bloomId != s.sky.bloomId) gpuTextures.get(s.skyNext.bloomId) else curFetched
        val cur = if (s.skyNext.bloomId != s.sky.bloomId) gpuTextures.peekResident(s.sky.bloomId) else nxt
        val bind = resolveStarBind(s.sky.bloomId, s.skyNext.bloomId, cur != null, nxt != null, alpha)
        if (bind.bind) {
            if (!starInScene) {
                scene.addEntity(starEntity)
                starInScene = true
            }
            val curTex = cur!!.texture
            val nxtTex = (nxt ?: cur).texture
            if (appliedBloom != bind.currentId || appliedBloomTex !== curTex) {
                starsMi.setParameter("uBloom", curTex, materials.sampler)
                appliedBloom = bind.currentId
                appliedBloomTex = curTex
            }
            if (appliedBloomNext != bind.nextId || appliedBloomNextTex !== nxtTex) {
                starsMi.setParameter("uBloomNext", nxtTex, materials.sampler)
                appliedBloomNext = bind.nextId
                appliedBloomNextTex = nxtTex
            }
            starsMi.setParameter("uCustomAlpha", alpha.toFloat())
            starsMi.setParameter("uStarTime", timeSeconds)
            starsMi.setParameter("uStarAngle", timeSeconds * 0.01f)
        } else if (starInScene) {
            scene.remove(starEntity)
            starsMi.setParameter("uBloom", materials.white, materials.sampler)
            starsMi.setParameter("uBloomNext", materials.white, materials.sampler)
            starInScene = false
            appliedBloom = null
            appliedBloomTex = null
            appliedBloomNext = null
            appliedBloomNextTex = null
        }
    }

    /**
     * Fetch + bind the sun/moon disc textures for the sky shader (design §6, sun/moon discs —
     * fetch + bind, session 214). Runs at most once per second (syncEnvironment's throttle);
     * [GpuTextures.get] returns null while a map is still downloading or has failed, and retries
     * on the next sync, like the refreshTextures pattern — a failed map retries every sync, no
     * back-off built. The bind itself follows [resolveSunMoonBind]: the sun cross-fades by the
     * day-cycle bracket blend (the viewer's `blend_factor`), the moon binds the current texture
     * only (its blend lines are commented out), and a disc whose body is down or whose texture
     * has not landed stays off — the viewer draws nothing with a null texture, and the default
     * sky has no sun texture at all, so the sun flag stays 0 there. Applied ids are tracked so
     * a bind re-issues only when the bound id moves; a move to a not-yet-downloaded current map
     * turns that disc back off until it lands.
     */
    private fun bindSunMoonTextures(s: EnvSample) {
        val sunCurFetched = s.sky.sunId?.let { gpuTextures.get(it) }
        val _ = if (s.skyNext.sunId != null && s.skyNext.sunId != s.sky.sunId) gpuTextures.get(s.skyNext.sunId!!) else sunCurFetched
        val moonCurTex = gpuTextures.get(s.sky.moonId)
        val sunCurTex = s.sky.sunId?.let { gpuTextures.peekResident(it) }
        val sunNxtTex = s.skyNext.sunId?.let { gpuTextures.peekResident(it) }
        val bind = resolveSunMoonBind(
            s.sky.sunId, s.skyNext.sunId, sunCurTex != null, sunNxtTex != null, s.state.sunUp, s.skyBlend,
            s.sky.moonId, moonCurTex != null, s.state.moonUp,
        )

        // The resolver's ids name the textures to bind: in the tex_b-only branch the "current"
        // id IS the next sky's id, so the texture is looked up by id, not by slot.
        fun sunTexFor(id: UUID?) = when (id) {
            s.sky.sunId -> sunCurTex
            s.skyNext.sunId -> sunNxtTex
            else -> null
        }
        if (bind.bindSun) {
            val sunTex = sunTexFor(bind.sunCurrentId)!!.texture
            val sunNxt = sunTexFor(bind.sunNextId)!!.texture
            if (appliedSun != bind.sunCurrentId || appliedSunTex !== sunTex) {
                skyMi.setParameter("uSunTexture", sunTex, materials.sampler)
                appliedSun = bind.sunCurrentId
                appliedSunTex = sunTex
            }
            if (appliedSunNext != bind.sunNextId || appliedSunNextTex !== sunNxt) {
                skyMi.setParameter("uSunTextureNext", sunNxt, materials.sampler)
                appliedSunNext = bind.sunNextId
                appliedSunNextTex = sunNxt
            }
            if (appliedSunBlend != bind.sunBlend) {
                skyMi.setParameter("uSunBlend", bind.sunBlend.toFloat())
                appliedSunBlend = bind.sunBlend
            }
            if (!sunDiscEnabled) {
                skyMi.setParameter("uUseSunTexture", 1f)
                sunDiscEnabled = true
            }
        } else if (sunDiscEnabled) {
            skyMi.setParameter("uSunTexture", materials.white, materials.sampler)
            skyMi.setParameter("uSunTextureNext", materials.white, materials.sampler)
            skyMi.setParameter("uUseSunTexture", 0f)
            sunDiscEnabled = false
            appliedSun = null
            appliedSunTex = null
            appliedSunNext = null
            appliedSunNextTex = null
            appliedSunBlend = -1.0
        }
        if (bind.bindMoon) {
            val moonTex = moonCurTex!!.texture
            if (appliedMoon != bind.moonCurrentId || appliedMoonTex !== moonTex) {
                skyMi.setParameter("uMoonTexture", moonTex, materials.sampler)
                appliedMoon = bind.moonCurrentId
                appliedMoonTex = moonTex
            }
            if (!moonDiscEnabled) {
                skyMi.setParameter("uUseMoonTexture", 1f)
                moonDiscEnabled = true
            }
        } else if (moonDiscEnabled) {
            skyMi.setParameter("uMoonTexture", materials.white, materials.sampler)
            skyMi.setParameter("uUseMoonTexture", 0f)
            moonDiscEnabled = false
            appliedMoon = null
            appliedMoonTex = null
        }
    }

    /**
     * Fetch + bind the rainbow/halo textures for the sky shader (design §6, halo/rainbow —
     * fetch + bind, session 221). Runs at most once per second (syncEnvironment's throttle);
     * [GpuTextures.get] returns null while a map is still downloading or has failed, and retries
     * on the next sync, like the refreshTextures pattern — a failed map retries every sync, no
     * back-off built. The bind itself follows [resolveHaloRainbowBind]: neither texture
     * cross-fades (the viewer binds the current texture only, like the moon), and the
     * no-light hobble zeroes both levels when neither body is up while droplet_radius passes
     * through unchanged. The levels ride here every sync (they are per-sync uniforms, not
     * bind state). Applied ids are tracked so a bind re-issues only when the bound id moves;
     * a move to a not-yet-downloaded current map turns that term back off until it lands — a
     * deliberate trunk improvement over the viewer's init-only fetch (design §6, W-8).
     */
    private fun bindRainbowHaloTextures(s: EnvSample) {
        val _ = gpuTextures.get(s.sky.rainbowId)
        val haloTex = gpuTextures.get(s.sky.haloId)
        val rainbowTex = gpuTextures.peekResident(s.sky.rainbowId)
        val bind = resolveHaloRainbowBind(
            s.sky.rainbowId, rainbowTex != null, s.sky.moistureLevel, s.sky.dropletRadius,
            s.sky.haloId, haloTex != null, s.sky.iceLevel,
            s.state.sunUp, s.state.moonUp,
        )
        skyMi.setParameter("uMoistureLevel", bind.moistureLevel.toFloat())
        skyMi.setParameter("uDropletRadius", bind.dropletRadius.toFloat())
        skyMi.setParameter("uIceLevel", bind.iceLevel.toFloat())
        if (bind.bindRainbow) {
            val rTex = rainbowTex!!.texture
            if (appliedRainbow != bind.rainbowId || appliedRainbowTex !== rTex) {
                skyMi.setParameter("uRainbowTexture", rTex, materials.sampler)
                appliedRainbow = bind.rainbowId
                appliedRainbowTex = rTex
            }
            if (!rainbowEnabled) {
                skyMi.setParameter("uUseRainbowTexture", 1f)
                rainbowEnabled = true
            }
        } else if (rainbowEnabled) {
            skyMi.setParameter("uRainbowTexture", materials.white, materials.sampler)
            skyMi.setParameter("uUseRainbowTexture", 0f)
            rainbowEnabled = false
            appliedRainbow = null
            appliedRainbowTex = null
        }
        if (bind.bindHalo) {
            val hTex = haloTex!!.texture
            if (appliedHalo != bind.haloId || appliedHaloTex !== hTex) {
                skyMi.setParameter("uHaloTexture", hTex, materials.sampler)
                appliedHalo = bind.haloId
                appliedHaloTex = hTex
            }
            if (!haloEnabled) {
                skyMi.setParameter("uUseHaloTexture", 1f)
                haloEnabled = true
            }
        } else if (haloEnabled) {
            skyMi.setParameter("uHaloTexture", materials.white, materials.sampler)
            skyMi.setParameter("uUseHaloTexture", 0f)
            haloEnabled = false
            appliedHalo = null
            appliedHaloTex = null
        }
    }

    /** Record all texture UUIDs currently bound to sky, cloud, star, and region water samplers. */
    fun collectActiveTextures(out: MutableSet<UUID>) {
        waterDriver.collectActiveTextures(out)
        appliedCloudNoise?.let { out += it }
        appliedCloudNoiseNext?.let { out += it }
        appliedBloom?.let { out += it }
        appliedBloomNext?.let { out += it }
        appliedSun?.let { out += it }
        appliedSunNext?.let { out += it }
        appliedMoon?.let { out += it }
        appliedRainbow?.let { out += it }
        appliedHalo?.let { out += it }
    }

    /** Rebind or safely unbind any environment sampler referencing [oldTexture] before Filament destroys it. */
    fun onBeforeDestroyTexture(oldTexture: Texture, replacement: Texture?) {
        val target = replacement ?: materials.white
        waterDriver.onBeforeDestroyTexture(oldTexture, replacement)
        if (appliedCloudNoiseTex === oldTexture || appliedCloudNoiseNextTex === oldTexture) {
            if (appliedCloudNoiseTex === oldTexture) {
                cloudMi.setParameter("uCloudNoise", target, materials.sampler)
                appliedCloudNoiseTex = replacement
                if (replacement == null) appliedCloudNoise = null
            }
            if (appliedCloudNoiseNextTex === oldTexture) {
                cloudMi.setParameter("uCloudNoiseNext", target, materials.sampler)
                appliedCloudNoiseNextTex = replacement
                if (replacement == null) appliedCloudNoiseNext = null
            }
            if (replacement == null && cloudInScene) {
                scene.remove(cloudEntity)
                cloudInScene = false
                appliedCloudBlend = -1.0
            }
        }
        if (appliedBloomTex === oldTexture || appliedBloomNextTex === oldTexture) {
            if (appliedBloomTex === oldTexture) {
                starsMi.setParameter("uBloom", target, materials.sampler)
                appliedBloomTex = replacement
                if (replacement == null) appliedBloom = null
            }
            if (appliedBloomNextTex === oldTexture) {
                starsMi.setParameter("uBloomNext", target, materials.sampler)
                appliedBloomNextTex = replacement
                if (replacement == null) appliedBloomNext = null
            }
            if (replacement == null && starInScene) {
                scene.remove(starEntity)
                starInScene = false
            }
        }
        if (appliedSunTex === oldTexture || appliedSunNextTex === oldTexture) {
            if (appliedSunTex === oldTexture) {
                skyMi.setParameter("uSunTexture", target, materials.sampler)
                appliedSunTex = replacement
                if (replacement == null) appliedSun = null
            }
            if (appliedSunNextTex === oldTexture) {
                skyMi.setParameter("uSunTextureNext", target, materials.sampler)
                appliedSunNextTex = replacement
                if (replacement == null) appliedSunNext = null
            }
            if (replacement == null && sunDiscEnabled) {
                skyMi.setParameter("uUseSunTexture", 0f)
                sunDiscEnabled = false
                appliedSunBlend = -1.0
            }
        }
        if (appliedMoonTex === oldTexture) {
            skyMi.setParameter("uMoonTexture", target, materials.sampler)
            appliedMoonTex = replacement
            if (replacement == null) {
                appliedMoon = null
                if (moonDiscEnabled) {
                    skyMi.setParameter("uUseMoonTexture", 0f)
                    moonDiscEnabled = false
                }
            }
        }
        if (appliedRainbowTex === oldTexture) {
            skyMi.setParameter("uRainbowTexture", target, materials.sampler)
            appliedRainbowTex = replacement
            if (replacement == null) {
                appliedRainbow = null
                if (rainbowEnabled) {
                    skyMi.setParameter("uUseRainbowTexture", 0f)
                    rainbowEnabled = false
                }
            }
        }
        if (appliedHaloTex === oldTexture) {
            skyMi.setParameter("uHaloTexture", target, materials.sampler)
            appliedHaloTex = replacement
            if (replacement == null) {
                appliedHalo = null
                if (haloEnabled) {
                    skyMi.setParameter("uUseHaloTexture", 0f)
                    haloEnabled = false
                }
            }
        }
    }

    fun destroy() {
        if (skyEntity != 0) {
            if (skyInScene) scene.remove(skyEntity)
            engine.destroyEntity(skyEntity)
            EntityManager.get().destroy(skyEntity)
        }
        if (waterEntity != 0) {
            if (waterInScene) scene.remove(waterEntity)
            engine.destroyEntity(waterEntity)
            EntityManager.get().destroy(waterEntity)
        }
        if (cloudEntity != 0) {
            if (cloudInScene) scene.remove(cloudEntity)
            engine.destroyEntity(cloudEntity)
            EntityManager.get().destroy(cloudEntity)
        }
        if (starEntity != 0) {
            if (starInScene) scene.remove(starEntity)
            engine.destroyEntity(starEntity)
            EntityManager.get().destroy(starEntity)
        }
        if (auroraSkyEntity != 0) {
            if (auroraSkyInScene) scene.remove(auroraSkyEntity)
            engine.destroyEntity(auroraSkyEntity)
            EntityManager.get().destroy(auroraSkyEntity)
        }
        if (godRaysEntity != 0) {
            if (godRaysInScene) scene.remove(godRaysEntity)
            engine.destroyEntity(godRaysEntity)
            EntityManager.get().destroy(godRaysEntity)
        }
        skyInScene = false
        waterInScene = false
        cloudInScene = false
        starInScene = false
        auroraSkyInScene = false
        godRaysInScene = false
        skyVb?.let { engine.destroyVertexBuffer(it) }
        skyIb?.let { engine.destroyIndexBuffer(it) }
        waterVb?.let { engine.destroyVertexBuffer(it) }
        waterIb?.let { engine.destroyIndexBuffer(it) }
        cloudVb?.let { engine.destroyVertexBuffer(it) }
        cloudIb?.let { engine.destroyIndexBuffer(it) }
        starVb?.let { engine.destroyVertexBuffer(it) }
        starIb?.let { engine.destroyIndexBuffer(it) }
        auroraSkyVb?.let { engine.destroyVertexBuffer(it) }
        auroraSkyIb?.let { engine.destroyIndexBuffer(it) }
        godRaysVb?.let { engine.destroyVertexBuffer(it) }
        godRaysIb?.let { engine.destroyIndexBuffer(it) }
        engine.destroyMaterialInstance(skyMi)
        waterDriver.destroy()
        engine.destroyMaterialInstance(cloudMi)
        engine.destroyMaterialInstance(starsMi)
        auroraSkyMi?.let { engine.destroyMaterialInstance(it) }
        godRaysMi?.let { engine.destroyMaterialInstance(it) }
    }

    /** Unit icosphere (20 * 4^n faces) with triangles wound inward, as seen from inside the dome. */
    private fun icosphere(subdivisions: Int): Pair<FloatArray, IntArray> {
        val t = (1 + sqrt(5.0)) / 2
        val seed = listOf(
            doubleArrayOf(-1.0, t, 0.0), doubleArrayOf(1.0, t, 0.0), doubleArrayOf(-1.0, -t, 0.0), doubleArrayOf(1.0, -t, 0.0),
            doubleArrayOf(0.0, -1.0, t), doubleArrayOf(0.0, 1.0, t), doubleArrayOf(0.0, -1.0, -t), doubleArrayOf(0.0, 1.0, -t),
            doubleArrayOf(t, 0.0, -1.0), doubleArrayOf(t, 0.0, 1.0), doubleArrayOf(-t, 0.0, -1.0), doubleArrayOf(-t, 0.0, 1.0),
        )
        fun norm(v: DoubleArray): DoubleArray {
            val l = sqrt(v.sumOf { it * it })
            return DoubleArray(3) { v[it] / l }
        }
        val verts = ArrayList(seed.map(::norm))
        var faces = listOf(
            intArrayOf(0, 11, 5), intArrayOf(0, 5, 1), intArrayOf(0, 1, 7), intArrayOf(0, 7, 10), intArrayOf(0, 10, 11),
            intArrayOf(1, 5, 9), intArrayOf(5, 11, 4), intArrayOf(11, 10, 2), intArrayOf(10, 7, 6), intArrayOf(7, 1, 8),
            intArrayOf(3, 9, 4), intArrayOf(3, 4, 2), intArrayOf(3, 2, 6), intArrayOf(3, 6, 8), intArrayOf(3, 8, 9),
            intArrayOf(4, 9, 5), intArrayOf(2, 4, 11), intArrayOf(6, 2, 10), intArrayOf(8, 6, 7), intArrayOf(9, 8, 1),
        )
        repeat(subdivisions) {
            val cache = HashMap<Long, Int>()
            fun mid(a: Int, b: Int): Int {
                val key = if (a < b) a.toLong() * 100000 + b else b.toLong() * 100000 + a
                return cache.getOrPut(key) {
                    verts.add(norm(DoubleArray(3) { (verts[a][it] + verts[b][it]) / 2 }))
                    verts.size - 1
                }
            }
            val next = ArrayList<IntArray>()
            for ((a, b, c) in faces.map { Triple(it[0], it[1], it[2]) }) {
                val ab = mid(a, b)
                val bc = mid(b, c)
                val ca = mid(c, a)
                next += intArrayOf(a, ab, ca)
                next += intArrayOf(b, bc, ab)
                next += intArrayOf(c, ca, bc)
                next += intArrayOf(ab, bc, ca)
            }
            faces = next
        }
        val out = FloatArray(verts.size * 3) { verts[it / 3][it % 3].toFloat() }
        val idx = IntArray(faces.size * 3)
        for ((i, f) in faces.withIndex()) {
            idx[i * 3] = f[0]
            idx[i * 3 + 1] = f[2]
            idx[i * 3 + 2] = f[1]
        }
        return out to idx
    }
}

/**
 * Pure-Kotlin per-frame animation state for [EnvironmentRenderer].
 * Caches the latest 1 Hz [EnvSample] animation inputs and advances cloud scroll,
 * star twinkle/rotation, and underwater fog state transitions on every rendered
 * frame with zero per-frame heap allocations.
 */
internal class EnvironmentFrameAnimationState {
    var hasSample: Boolean = false
        private set
    val cloudScrollDelta = DoubleArray(2)
    var lastWaterHeight: Float = 20f
        private set
    var lastEyeUnderwater: Boolean = false
        private set

    private var lastCloudTimeSeconds: Float = Float.NaN
    private var hasCloudScrollRate: Boolean = false
    private var cloudScrollRateX: Double = 0.0
    private var cloudScrollRateY: Double = 0.0
    private var cloudPosDensity1X: Float = 0f
    private var cloudPosDensity1Y: Float = 0f
    private var cloudPosDensity1Z: Float = 0f
    private var waterFogDensity: Double = 0.0
    private var waterFogMod: Double = 0.0

    inline fun recordSync(
        cloudScrollRate: DoubleArray,
        cloudPosDensity1: DoubleArray,
        waterFogDensity: Double,
        waterFogMod: Double,
        waterHeight: Float,
        eyeUnderwater: Boolean,
        timeSeconds: Float,
        onUpdateCloudScroll: (x: Float, y: Float, z: Float) -> Unit,
    ) {
        hasSample = true
        if (cloudScrollRate.size >= 2) {
            hasCloudScrollRate = true
            cloudScrollRateX = cloudScrollRate[0]
            cloudScrollRateY = cloudScrollRate[1]
        } else {
            hasCloudScrollRate = false
        }
        cloudPosDensity1X = cloudPosDensity1[0].toFloat()
        cloudPosDensity1Y = cloudPosDensity1[1].toFloat()
        cloudPosDensity1Z = cloudPosDensity1[2].toFloat()
        this.waterFogDensity = waterFogDensity
        this.waterFogMod = waterFogMod
        this.lastWaterHeight = waterHeight
        this.lastEyeUnderwater = eyeUnderwater

        advanceCloudScrollInPlace(timeSeconds)
        onUpdateCloudScroll(
            (cloudPosDensity1X - cloudScrollDelta[0]).toFloat(),
            (cloudPosDensity1Y + cloudScrollDelta[1]).toFloat(),
            cloudPosDensity1Z,
        )
    }

    inline fun stepFrame(
        waterHeight: Float,
        cameraZ: Float,
        timeSeconds: Float,
        cloudInScene: Boolean,
        starInScene: Boolean,
        onUpdateCloudScroll: (x: Float, y: Float, z: Float) -> Unit,
        onUpdateStars: (starTime: Float, starAngle: Float) -> Unit,
        onUpdateWater: (waterHeight: Float, eyeUnderwater: Boolean) -> Unit,
        onFogChanged: (modifiedFogDensity: Float, waterHeight: Float) -> Unit,
    ): Boolean {
        if (!hasSample) return false
        advanceCloudScrollInPlace(timeSeconds)
        if (cloudInScene) {
            onUpdateCloudScroll(
                (cloudPosDensity1X - cloudScrollDelta[0]).toFloat(),
                (cloudPosDensity1Y + cloudScrollDelta[1]).toFloat(),
                cloudPosDensity1Z,
            )
        }
        if (starInScene) {
            onUpdateStars(timeSeconds, timeSeconds * 0.01f)
        }
        val eyeBelow = WaterFog.cameraUnderWater(cameraZ.toDouble(), waterHeight.toDouble())
        onUpdateWater(waterHeight, eyeBelow)

        val waterHeightChanged = waterHeight != lastWaterHeight
        val underwaterChanged = eyeBelow != lastEyeUnderwater
        lastWaterHeight = waterHeight
        if (underwaterChanged || waterHeightChanged) {
            lastEyeUnderwater = eyeBelow
            val modifiedFogDensity = WaterFog.modifiedWaterFogDensity(waterFogDensity, waterFogMod, eyeBelow).toFloat()
            onFogChanged(modifiedFogDensity, waterHeight)
            return true
        }
        return false
    }

    /**
     * In-place equivalent of [Env.accumulateCloudScroll] so per-frame cloud
     * scrolling never allocates a `DoubleArray`.
     */
    private fun advanceCloudScrollInPlace(timeSeconds: Float) {
        val dt = if (lastCloudTimeSeconds.isNaN()) 0.0 else (timeSeconds - lastCloudTimeSeconds).toDouble()
        lastCloudTimeSeconds = timeSeconds
        if (!hasCloudScrollRate) return
        if (cloudScrollRateX == 0.0 && cloudScrollRateY == 0.0) {
            cloudScrollDelta[0] = 0.0
            cloudScrollDelta[1] = 0.0
            return
        }
        if (dt.isFinite() && dt > 0.0) {
            cloudScrollDelta[0] += dt * cloudScrollRateX / 100.0
            cloudScrollDelta[1] += dt * cloudScrollRateY / 100.0
        }
    }
}
