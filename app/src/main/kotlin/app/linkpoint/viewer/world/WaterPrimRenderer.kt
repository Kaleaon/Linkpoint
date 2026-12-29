package app.linkpoint.viewer.world

import app.linkpoint.core.env.EnvSample
import app.linkpoint.core.env.WaterFog
import app.linkpoint.core.env.resolveEnvironmentMapBind
import app.linkpoint.core.scene.DisplacerCut
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.WaterAabb
import app.linkpoint.core.scene.WaterPrimRender
import app.linkpoint.core.scene.WaterPrimWind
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

/**
 * Killer Frost water prims, app renderer (studio-plan/water-prims-format.md
 * §4; Phase 5 track, steps (c)+(d)): the [WaterPrimRender.Plan.Water]
 * half of the render decision, drawn.
 *
 * Each marked prim gets one water entity: its surface footprint (world XY
 * at z = 0 — water.mat's vertex stage lifts every vertex to uWaterHeight,
 * exactly like the region water quad) with its own water material instance,
 * driven by the plan's resolved parameters — face-0 colour as the fog
 * colour, clarity-derived fog density, description-over-EEP fresnel /
 * wave directions / normal scale / blur, and the description's normal map
 * when it has landed (analytic four-wave fallback until then, same as the
 * region water). The prim's own faces are hidden by [WorldRenderer]
 * (the INVISIBLE_APPEARANCE path in refreshTextures); the prim entity
 * itself stays in the scene graph, so picking still hits it — touch, edit
 * and right-click keep working.
 *
 * The underwater variant (spec §4 "camera inside"): while the eye is
 * inside a prim's water volume — ray parity against the mesh plus below
 * the level, decided in :core ([WaterPrimRender.isEyeInsideVolume]) and
 * carried on the [Entry] — the surface entity swaps to the underwater
 * material instance (underwater.mat with the prim's own fog: face-0
 * colour, clarity density modified by the `u` fog modifier), exactly the
 * region water's swap in [EnvironmentRenderer], per prim. The
 * description's `U0` disables the effect for that prim; an absent `U`
 * leaves it on. The finite-box walls keep drawing while underwater and
 * take the same modified fog density. Displacer cuts of this prim's
 * water (spec §3 `d`/`x`/`k`) ARE done here: the caller passes the
 * region's displacers and each prim water instance takes the ones whose
 * Z range straddles its own level. The reflections cubemap bind IS done
 * here too: [bindEnvironmentMap] (same policy as the region water's,
 * design §6 W-3) puts the reflections texture on every live prim-water
 * instance, and a prim created after the cubemap landed starts in the
 * bound state. The renderer-specific keys S/W/O/T/Y (spec §3) ARE done here
 * too, via [WaterPrimWind]: the time scale S scales uTime, the wind
 * rotation O turns the wave directions in world frame, and the wind
 * speed W scales their scroll rate; T rides as uTurbulence, the
 * small-wave boost in water.mat (see the .mat comment for the trunk
 * choice), and Y rides as uDynamicWaves, the wave-time gate that
 * freezes the wave field at Y = 0 (the displacer wake keeps animating
 * — it reads raw uTime). C rides as uCaustics, the surface-caustic
 * shimmer on the refracted colour (see the .mat comment for the trunk
 * choice). V rides as uVolumetric, the sun-direction brightening of the
 * underwater fog in underwater.mat (see the .mat comment for the trunk
 * choice) — the surface itself does not consume V. R/D/P ride as the
 * screen-space refraction in water.mat (see the .mat comment for the
 * trunk choice): [bindRefractionMap] puts the RefractionPass texture on
 * every live prim-water instance, and updateUniforms resolves the plan
 * per sync (the eye side picks the active a/b scale, IOR inverts its
 * eta under the surface) — so a prim's water shows the scene behind
 * it, offset by the wave normal (or the Snell-refracted ray).
 *
 * Unverified until a device/CI run proves it: no Filament entity for a
 * water prim has ever rendered on screen.
 */
class WaterPrimRenderer(
    private val engine: Engine,
    private val scene: Scene,
    private val materials: Materials,
    private val gpuTextures: GpuTextures,
) {
    /** One drawn water prim: the plan, its footprint, and the prim's world rotation. */
    data class Entry(
        val plan: WaterPrimRender.Plan.Water,
        val geometry: WaterPrimRender.SurfaceGeometry,
        /**
         * The prim's world rotation: the description's wave directions are
         * prim-local (spec §3, "rotates with prim yaw") and must be rotated
         * into world frame before they reach the shader's world-XY scroll.
         */
        val rotation: Quat,
        /** The finite-box side walls (empty unless the plan is a finite box). */
        val walls: WaterPrimRender.WallGeometry,
        /**
         * Whether the eye is inside this prim's water volume — ray parity
         * against the mesh plus below the water level, decided in :core
         * ([WaterPrimRender.isEyeInsideVolume]) at plan time in
         * [WorldRenderer.syncWaterPrims]. The renderer swaps this prim's
         * surface to the underwater variant while this is true, unless
         * the description sets `U0`.
         */
        val underwater: Boolean,
    )

    private class PrimWater(
        val objectId: UUID,
        val entity: Int,
        var vb: VertexBuffer?,
        var ib: IndexBuffer?,
        val water: WaterMaterialDriver,
        var positions: FloatArray,
        var wall: WallWater?,
        /** Cached world-space AABB for frustum visibility culling of the refraction pass. */
        var worldBounds: WaterAabb,
        /** Raw ray-parity eye-inside-volume flag (independent of `U0` underwaterEffect). */
        var eyeInsideVolume: Boolean,
        /** Latest resolved `S` time scale for per-frame `WaterPrimWind.scaledTime`. */
        var timeScale: Float?,
        /** Latest water surface Z level for per-frame refraction side checks. */
        var waterLevel: Float,
        /** Whether `U` underwater effect is enabled for this prim (`underwaterEffect != false`). */
        var underwaterEffectEnabled: Boolean,
    )

    /**
     * One drawn finite-box wall set: a `prim_blend` entity over the wall
     * geometry. The walls reuse the plain-prim material, not water.mat —
     * water.mat's vertex stage flattens z to uWaterHeight, so it cannot
     * draw vertical faces — with the prim's face-0 colour and alpha as
     * uColor: the walls look like the prim's own side faces, which is what
     * other viewers show for the same prim (spec §2: the plain prim stays
     * a fair stand-in). The water-fog term on those faces runs on the
     * prim's own fog colour/density/level, not the region's — the eye sees
     * the walls through this prim's water.
     */
    private class WallWater(
        val entity: Int,
        var gpuFace: GpuFace,
        val mi: MaterialInstance,
        var positions: FloatArray,
    )

    private val prims = HashMap<UUID, PrimWater>()
    private val activePrims = ArrayList<PrimWater>()
    private var cachedWaterPrimBounds: List<WaterAabb> = emptyList()
    private var cachedEyeInsideAnyWaterPrim: Boolean = false

    /** True while at least one custom water prim surface is live in the scene. */
    val hasActiveWaterPrims: Boolean get() = prims.isNotEmpty()

    /** Lightweight world-space AABBs for all currently synced water prims (zero per-frame allocation). */
    val activeWaterPrimBounds: List<WaterAabb> get() = cachedWaterPrimBounds

    /** True when the camera eye was inside any active water prim volume on the latest sync. */
    val isEyeInsideAnyWaterPrim: Boolean get() = cachedEyeInsideAnyWaterPrim

    /**
     * Reflections cubemap currently bound to prim water's
     * `uEnvironmentMap` (design §6, W-3; same applied-id pattern as
     * [EnvironmentRenderer.bindEnvironmentMap]): the cubemap is rebuilt
     * as a fresh Texture object when the SH fingerprint moves, so an
     * identity check is the rebind trigger. Null while the analytic
     * atmosphereColor path is in use. No separate enabled flag: the
     * identity gate in [resolveEnvironmentMapBind] subsumes it — a null
     * bind after a null bind is a no-change, never a re-set.
     */
    private var appliedEnvironmentMap: Texture? = null

    /**
     * Refraction texture currently bound to prim water's
     * `uRefractionMap` (Killer Frost water prims, spec §3 R/D/P; Phase 5
     * track, step (c)+(d)): the RefractionPass colour texture (the scene
     * behind the water, water entities excluded). Same applied-id pattern
     * as [bindEnvironmentMap]: the pass rebuilds its target as a fresh
     * Texture object on resize, so an identity check is the rebind
     * trigger. Null until the first resize — the water keeps the analytic
     * refracted colour until then.
     */
    private var appliedRefractionMap: Texture? = null
    private var appliedRefractionDepthMap: Texture? = null
    private var waterReceiveShadows: Boolean = false

    /** Enable or disable directional CSM shadow reception across all live and future water prim surfaces. */
    fun setWaterReceiveShadows(enabled: Boolean) {
        if (waterReceiveShadows == enabled) return
        waterReceiveShadows = enabled
        for (pw in prims.values) {
            pw.water.setReceiveShadows(pw.entity, enabled)
        }
    }

    /**
     * Lazily attach `water_lit.mat` to all live water prim drivers after a runtime tier upgrade and
     * re-apply the current shadow reception preference without hitting the unchanged-flag early return.
     */
    fun onWaterLitMaterialAttached() {
        for (pw in prims.values) {
            val _ = pw.water.attachLitMaterialIfAvailable(pw.entity)
            pw.water.setReceiveShadows(pw.entity, waterReceiveShadows)
        }
    }

    /**
     * Bind the refraction color and optional sampleable depth textures into every live prim-water
     * instance (Killer Frost water prims, spec §3 R/D/P; Phase 5 track, step (c)+(d)). The caller
     * is [WorldRenderer.bindWaterRefractionMap], so both water kinds always see the same textures:
     * [texture] is `RefractionPass.texture` and [depthTexture] is `RefractionPass.depthTexture`,
     * or null before the first resize / when sampleable depth is unavailable. A null color bind
     * unbinds both color and depth and leaves the analytic path in place. Rebinds only when either
     * texture identity moves; a prim created after a bind starts in the bound state — see [create].
     */
    fun bindRefractionMap(texture: Texture?, depthTexture: Texture? = null) {
        val bind = resolveRefractionTextureBind(
            requestedColor = texture,
            appliedColor = appliedRefractionMap,
            requestedDepth = depthTexture,
            appliedDepth = appliedRefractionDepthMap,
        )
        if (bind.colorChanged || bind.depthChanged) {
            for (pw in prims.values) pw.water.bindRefractionMap(bind.colorTexture, bind.depthTexture)
        }
        appliedRefractionMap = bind.colorTexture
        appliedRefractionDepthMap = bind.depthTexture
    }

    /**
     * Bind the reflections cubemap into every live prim-water instance
     * (design §6, W-3; Killer Frost water prims, spec §3, Phase 5 track,
     * step (c)+(d)). The caller is [WorldRenderer.syncEnvironment],
     * beside the region water's bind, so both water kinds always see
     * the same cubemap: [texture] is `ReflectionsManager.reflections`,
     * or null when the cubemap was torn down (dynamic-sky IBL flag off)
     * or never built (format unsupported). A null bind restores the
     * white placeholder and flips the flag back to 0, so the analytic
     * path resumes. Rebinds only when the texture identity moves; a
     * prim created after a bind starts in the bound state — see [create].
     */
    fun bindEnvironmentMap(texture: Texture?) {
        val bind = resolveEnvironmentMapBind(texture, appliedEnvironmentMap)
        if (bind.changed) {
            for (pw in prims.values) pw.water.bindEnvironmentMap(texture)
        }
        appliedEnvironmentMap = texture
    }

    /**
     * The effective underwater state for one entry: the eye is inside
     * the prim's water volume, unless the description sets `U0` (spec
     * §3, underwater effect off for this prim). An absent `U` leaves
     * the effect on — the region/parcel EEP water has no such toggle to
     * fall back to.
     */
    private fun isUnderwaterEffect(entry: Entry): Boolean = entry.underwater && entry.plan.params.underwaterEffect != false

    /**
     * Reconcile the drawn water prims with the current plans and push the
     * per-sync uniforms. Runs on the object-sync cadence (scene version
     * change or 500 ms), like the region water's ~1/s cadence — the time
     * and camera uniforms ride every sync, so the waves keep moving.
     * Uniform sets are unconditional per sync (the region water does the
     * same); only the normal-map bind is applied-id gated.
     * [displacers] is the region's full displacer list (world space);
     * each prim water instance takes the ones whose Z range straddles its
     * own level and whose `x` cuts prims — the region water takes its own
     * selection in [EnvironmentRenderer].
     */
    fun sync(
        entries: List<Entry>,
        displacers: List<WaterPrimRender.DisplacerCutGeometry>,
        sample: EnvSample,
        camera: FloatArray,
        timeSeconds: Float,
        pixelAngle: Float,
        light: Lighting,
    ) {
        val keep = HashSet<UUID>()
        for (entry in entries) {
            val id = entry.plan.objectId ?: continue
            if (entry.geometry.indexCount == 0 || entry.geometry.indexCount > 65535) continue
            keep += id
            var pw = prims[id]
            if (pw == null) {
                pw = create(id, entry)
                prims[id] = pw
            } else {
                if (!entry.geometry.positions.contentEquals(pw.positions)) {
                    rebuildGeometry(pw, entry.geometry, entry.plan.waterLevel)
                } else if (entry.plan.waterLevel != pw.waterLevel) {
                    val inst = engine.renderableManager.getInstance(pw.entity)
                    if (inst != 0) {
                        engine.renderableManager.setAxisAlignedBoundingBox(
                            inst,
                            footprintBounds(entry.geometry.positions, entry.plan.waterLevel),
                        )
                    }
                }
                pw.worldBounds = computeWorldAabb(entry.geometry.positions, entry.plan.waterLevel, entry.walls.positions)
                pw.eyeInsideVolume = entry.underwater
                pw.timeScale = entry.plan.params.timeScale
                pw.waterLevel = entry.plan.waterLevel
                pw.underwaterEffectEnabled = entry.plan.params.underwaterEffect != false
            }
            updateUniforms(pw, entry, displacers, sample, camera, timeSeconds, pixelAngle)
            syncWall(pw, entry, light)
        }
        val stale = prims.keys.filter { it !in keep }
        for (id in stale) destroyPrim(prims.remove(id)!!)
        activePrims.clear()
        if (prims.isEmpty()) {
            cachedWaterPrimBounds = emptyList()
            cachedEyeInsideAnyWaterPrim = false
        } else {
            val boundsList = ArrayList<WaterAabb>(prims.size)
            var eyeInside = false
            for (pw in prims.values) {
                activePrims.add(pw)
                boundsList.add(pw.worldBounds)
                if (pw.eyeInsideVolume) eyeInside = true
            }
            cachedWaterPrimBounds = boundsList
            cachedEyeInsideAnyWaterPrim = eyeInside
        }
    }

    /**
     * Lightweight per-frame uniform tick for active Killer Frost water prims:
     * updates scaled `uTime`, refraction side state, and underwater material swaps
     * every frame without running full mesh reconciliation in [sync]. Allocates
     * nothing on the heap.
     */
    fun updateFrame(camera: FloatArray, timeSeconds: Float) {
        val count = activePrims.size
        for (i in 0 until count) {
            val pw = activePrims[i]
            val scaledTime = WaterPrimWind.scaledTime(timeSeconds, pw.timeScale)
            val wantUnderwater = pw.eyeInsideVolume && pw.underwaterEffectEnabled
            pw.water.updateFrame(
                entity = pw.entity,
                camera = camera,
                timeSeconds = scaledTime,
                waterHeight = pw.waterLevel,
                wantUnderwater = wantUnderwater,
            )
        }
    }

    /**
     * Reconcile the finite-box walls for one prim: create the wall entity
     * on the first sync that carries walls, rebuild it when the wall
     * geometry moves, and destroy it when the plan stops being a finite
     * box (or the geometry empties). A wall entity is never created for a
     * plan without walls.
     */
    private fun syncWall(pw: PrimWater, entry: Entry, light: Lighting) {
        val walls = entry.walls
        if (walls.indexCount == 0 || walls.indexCount > 65535) {
            pw.wall?.let {
                destroyWall(it)
                pw.wall = null
            }
            return
        }
        var wall = pw.wall
        if (wall == null) {
            wall = createWall(entry, light)
            pw.wall = wall
        } else if (!walls.positions.contentEquals(wall.positions)) {
            val inst = engine.renderableManager.getInstance(wall.entity)
            val newFace = uploadWalls(walls)
            if (inst != 0) {
                try {
                    engine.renderableManager.setGeometryAt(
                        inst,
                        0,
                        RenderableManager.PrimitiveType.TRIANGLES,
                        newFace.vb,
                        newFace.ib,
                        0,
                        walls.indexCount,
                    )
                    engine.renderableManager.setAxisAlignedBoundingBox(inst, newFace.bounds)
                } catch (e: Throwable) {
                    newFace.destroy(engine)
                    throw e
                }
            }
            val oldFace = wall.gpuFace
            wall.gpuFace = newFace
            wall.positions = walls.positions
            oldFace.destroy(engine)
        }
        updateWallUniforms(wall, entry, light)
    }

    private fun createWall(entry: Entry, light: Lighting): WallWater {
        val p = entry.plan.params
        val mi = materials.primBlend.createInstance()
        val c = p.colour
        mi.setParameter("uColor", c.r, c.g, c.b, p.wallAlpha)
        mi.setParameter("uBaseColorFactor", 1f, 1f, 1f, 1f)
        mi.setParameter("uGlow", 0f)
        mi.setParameter("uFullbright", 0f)
        mi.setParameter("uUseTexture", 0f)
        mi.setParameter("uUvXform", 1f, 1f, 0f, 0f)
        mi.setParameter("uRotation", 0f)
        mi.setParameter("uKhrXform", 0f, 0f, 1f, 1f)
        mi.setParameter("uKhrRotation", 0f)
        mi.setParameter("uTexture", materials.white, materials.sampler)
        materials.applyLight(mi, light)
        val gpuFace = uploadWalls(entry.walls)
        val entity = EntityManager.get().create()
        RenderableManager.Builder(1).boundingBox(gpuFace.bounds)
            .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, gpuFace.vb, gpuFace.ib, 0, entry.walls.indexCount).material(0, mi)
            .culling(true).priority(FilamentRenderPolicy.PRIORITY_WATER).castShadows(false).receiveShadows(false)
            // Water layer only: the refraction pass deselects this bit, so the
            // walls never appear in the behind-water target (see WaterRenderLayers).
            .layerMask(WaterRenderLayers.WATER_LAYER_SELECT, WaterRenderLayers.WATER_LAYER_VALUES)
            .build(engine, entity)
        scene.addEntity(entity)
        val wall = WallWater(entity, gpuFace, mi, entry.walls.positions)
        updateWallUniforms(wall, entry, light)
        return wall
    }

    /** Pack the wall triangle soup into the prim vertex layout (position + tangent frame + UV), world space, identity transform. */
    private fun uploadWalls(walls: WaterPrimRender.WallGeometry): GpuFace {
        val face = MeshFace(0, walls.positions, walls.normals, walls.uvs, IntArray(walls.indexCount) { it })
        return Geometry.upload(engine, face)
    }

    /** Per-sync wall uniforms: the live lighting plus the prim's own water-fog parameters (face-0 colour, clarity density, water level). The density is modified by the `u` fog modifier while the eye is inside this prim's water (WaterFog.getModifiedWaterFogDensity) — above water the raw density is returned unchanged, so the above-water look is identical. */
    private fun updateWallUniforms(wall: WallWater, entry: Entry, light: Lighting) {
        val p = entry.plan.params
        materials.applyLight(wall.mi, light)
        materials.applyPrimWaterFog(
            wall.mi,
            floatArrayOf(p.colour.r, p.colour.g, p.colour.b),
            WaterFog.modifiedWaterFogDensity(p.fogDensity.toDouble(), p.fogModifier.toDouble(), isUnderwaterEffect(entry)).toFloat(),
            1f / maxOf(light.lightDir[2], 0.3f),
            entry.plan.waterLevel,
        )
    }

    private fun destroyWall(wall: WallWater) {
        scene.remove(wall.entity)
        engine.destroyEntity(wall.entity)
        EntityManager.get().destroy(wall.entity)
        wall.gpuFace.destroy(engine)
        engine.destroyMaterialInstance(wall.mi)
    }

    private fun create(id: UUID, entry: Entry): PrimWater {
        val water = WaterMaterialDriver(
            engine = engine,
            materials = materials,
            gpuTextures = gpuTextures,
            initialEnvironmentMap = appliedEnvironmentMap,
            initialRefractionMap = appliedRefractionMap,
            initialRefractionDepthMap = appliedRefractionDepthMap,
        )
        val (vb, ib) = buildBuffers(entry.geometry)
        val entity = EntityManager.get().create()
        val bounds = footprintBounds(entry.geometry.positions, entry.plan.waterLevel)
        RenderableManager.Builder(1).boundingBox(bounds)
            .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib, 0, entry.geometry.indexCount).material(0, water.waterMi)
            .culling(true).priority(FilamentRenderPolicy.PRIORITY_WATER).castShadows(false).receiveShadows(false)
            // Water layer only: the refraction pass deselects this bit, so the
            // surface never appears in the behind-water target (see WaterRenderLayers).
            .layerMask(WaterRenderLayers.WATER_LAYER_SELECT, WaterRenderLayers.WATER_LAYER_VALUES)
            .build(engine, entity)
        if (waterReceiveShadows) {
            water.setReceiveShadows(entity, true)
        }
        scene.addEntity(entity)
        val worldBounds = computeWorldAabb(entry.geometry.positions, entry.plan.waterLevel, entry.walls.positions)
        return PrimWater(
            objectId = id,
            entity = entity,
            vb = vb,
            ib = ib,
            water = water,
            positions = entry.geometry.positions,
            wall = null,
            worldBounds = worldBounds,
            eyeInsideVolume = entry.underwater,
            timeScale = entry.plan.params.timeScale,
            waterLevel = entry.plan.waterLevel,
            underwaterEffectEnabled = entry.plan.params.underwaterEffect != false,
        )
    }

    private fun rebuildGeometry(pw: PrimWater, geometry: WaterPrimRender.SurfaceGeometry, waterLevel: Float) {
        val inst = engine.renderableManager.getInstance(pw.entity)
        if (inst != 0) {
            val (vb, ib) = buildBuffers(geometry)
            try {
                engine.renderableManager.setGeometryAt(
                    inst,
                    0,
                    RenderableManager.PrimitiveType.TRIANGLES,
                    vb,
                    ib,
                    0,
                    geometry.indexCount,
                )
                engine.renderableManager.setAxisAlignedBoundingBox(
                    inst,
                    footprintBounds(geometry.positions, waterLevel),
                )
            } catch (e: Throwable) {
                engine.destroyVertexBuffer(vb)
                engine.destroyIndexBuffer(ib)
                throw e
            }
            val oldVb = pw.vb
            val oldIb = pw.ib
            pw.vb = vb
            pw.ib = ib
            pw.positions = geometry.positions
            oldVb?.let { engine.destroyVertexBuffer(it) }
            oldIb?.let { engine.destroyIndexBuffer(it) }
        } else {
            pw.positions = geometry.positions
        }
    }

    private fun buildBuffers(geometry: WaterPrimRender.SurfaceGeometry): Pair<VertexBuffer, IndexBuffer> {
        val vb = VertexBuffer.Builder().bufferCount(2).vertexCount(geometry.indexCount)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 12)
            .attribute(VertexBuffer.VertexAttribute.TANGENTS, 1, VertexBuffer.AttributeType.SHORT4, 0, 8)
            .normalized(VertexBuffer.VertexAttribute.TANGENTS)
            .build(engine)
        var ib: IndexBuffer? = null
        try {
            val vd = ByteBuffer.allocateDirect(geometry.positions.size * 4).order(ByteOrder.nativeOrder())
                .also { b ->
                    geometry.positions.forEach { b.putFloat(it) }
                    b.flip()
                }
            vb.setBufferAt(engine, 0, vd)
            val td = ByteBuffer.allocateDirect(geometry.indexCount * 8).order(ByteOrder.nativeOrder())
                .also { b ->
                    repeat(geometry.indexCount) {
                        b.putShort(0).putShort(0).putShort(0).putShort(Short.MAX_VALUE)
                    }
                    b.flip()
                }
            vb.setBufferAt(engine, 1, td)
            val builtIb = IndexBuffer.Builder().indexCount(geometry.indexCount).bufferType(IndexBuffer.Builder.IndexType.USHORT).build(engine)
            ib = builtIb
            val id = ByteBuffer.allocateDirect(geometry.indexCount * 2).order(ByteOrder.nativeOrder())
                .also { b ->
                    for (i in 0 until geometry.indexCount) b.putShort(i.toShort())
                    b.flip()
                }
            builtIb.setBuffer(engine, id)
            return vb to builtIb
        } catch (e: Throwable) {
            ib?.let { engine.destroyIndexBuffer(it) }
            engine.destroyVertexBuffer(vb)
            throw e
        }
    }

    private fun footprintBounds(positions: FloatArray, waterLevel: Float): Box {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (i in positions.indices step 3) {
            if (positions[i] < minX) minX = positions[i]
            if (positions[i] > maxX) maxX = positions[i]
            if (positions[i + 1] < minY) minY = positions[i + 1]
            if (positions[i + 1] > maxY) maxY = positions[i + 1]
        }
        return Box(
            (minX + maxX) / 2,
            (minY + maxY) / 2,
            waterLevel,
            (maxX - minX) / 2,
            (maxY - minY) / 2,
            SURFACE_BOUNDS_HALF_Z_METERS,
        )
    }

    private fun computeWorldAabb(positions: FloatArray, waterLevel: Float, wallPositions: FloatArray): WaterAabb {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var minZ = waterLevel - FilamentRenderPolicy.REGION_WATER_SLAB_HALF_Z_METERS
        var maxZ = waterLevel + FilamentRenderPolicy.REGION_WATER_SLAB_HALF_Z_METERS
        var i = 0
        while (i + 2 < positions.size) {
            val x = positions[i]
            val y = positions[i + 1]
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            i += 3
        }
        var w = 0
        while (w + 2 < wallPositions.size) {
            val x = wallPositions[w]
            val y = wallPositions[w + 1]
            val z = wallPositions[w + 2]
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            if (z < minZ) minZ = z
            if (z > maxZ) maxZ = z
            w += 3
        }
        if (minX > maxX || minY > maxY) {
            return WaterAabb(0f, 0f, minZ, 0f, 0f, maxZ)
        }
        return WaterAabb(minX, minY, minZ, maxX, maxY, maxZ)
    }

    private fun updateUniforms(
        pw: PrimWater,
        entry: Entry,
        displacers: List<WaterPrimRender.DisplacerCutGeometry>,
        sample: EnvSample,
        camera: FloatArray,
        timeSeconds: Float,
        pixelAngle: Float,
    ) {
        val p = entry.plan.params
        val c = p.colour
        val wind = WaterPrimWind.resolve(
            p.largeWaveDirection,
            p.smallWaveDirection,
            entry.rotation,
            p.windSpeed,
            p.windRotation,
            p.timeScale,
        )
        val ns = p.waveletNormalScale
        pw.water.update(
            entity = pw.entity,
            sample = sample,
            camera = camera,
            params = WaterSurfaceParams(
                fogColorR = c.r,
                fogColorG = c.g,
                fogColorB = c.b,
                fogDensity = p.fogDensity,
                fogModifier = p.fogModifier.toDouble(),
                fresnelScale = p.fresnelScale,
                fresnelOffset = p.fresnelOffset,
                timeSeconds = WaterPrimWind.scaledTime(timeSeconds, p.timeScale),
                pixelAngle = pixelAngle,
                waterHeight = entry.plan.waterLevel,
                waveDir1X = wind.largeDirection[0],
                waveDir1Y = wind.largeDirection[1],
                waveDir2X = wind.smallDirection[0],
                waveDir2Y = wind.smallDirection[1],
                normalScaleMapX = ns[0],
                normalScaleMapY = ns[1],
                normalScaleMapZ = ns[2],
                normalMapCurrent = p.normalMapId,
                blurMultiplier = p.blurMultiplier.toDouble(),
                refractionAbove = p.refractionAbove,
                refractionBelow = p.refractionBelow,
                refractionMode = p.refractionMode,
                refractionDepth = p.refractionDepth,
                dispersion = p.dispersion,
                turbulence = p.turbulence ?: 0f,
                dynamicWaves = p.dynamicWaves != false,
                caustics = p.caustics ?: 0f,
                volumetricLighting = p.volumetricLighting == true,
                displacers = displacers,
                displacerTarget = DisplacerCut.PRIMS,
            ),
            wantUnderwater = isUnderwaterEffect(entry),
        )
    }

    private fun destroyPrim(pw: PrimWater) {
        pw.wall?.let {
            destroyWall(it)
            pw.wall = null
        }
        scene.remove(pw.entity)
        engine.destroyEntity(pw.entity)
        EntityManager.get().destroy(pw.entity)
        pw.vb?.let { engine.destroyVertexBuffer(it) }
        pw.ib?.let { engine.destroyIndexBuffer(it) }
        pw.water.destroy()
    }

    /** Record all texture UUIDs currently bound to active prim-water normal-map samplers. */
    fun collectActiveTextures(out: MutableSet<UUID>) {
        for (pw in prims.values) {
            pw.water.collectActiveTextures(out)
        }
    }

    /** Rebind normal-map samplers on all active water prims after [Materials.sampler] anisotropy changes. */
    fun rebindWaterSamplers() {
        for (pw in prims.values) {
            pw.water.rebindNormalMapSamplers()
        }
    }

    /** Rebind or unbind any prim-water normal-map sampler referencing [oldTexture] before destruction. */
    fun onBeforeDestroyTexture(oldTexture: Texture, replacement: Texture?) {
        for (pw in prims.values) {
            pw.water.onBeforeDestroyTexture(oldTexture, replacement)
        }
    }

    fun destroy() {
        for (pw in prims.values) destroyPrim(pw)
        prims.clear()
        activePrims.clear()
        cachedWaterPrimBounds = emptyList()
        cachedEyeInsideAnyWaterPrim = false
    }

    companion object {
        /** Vertical half-extent (meters) around `waterLevel` for surface wave displacement culling margin. */
        internal const val SURFACE_BOUNDS_HALF_Z_METERS: Float = 1f
    }
}
