package app.linkpoint.viewer.world

import app.linkpoint.core.env.DynamicCubemap
import com.google.android.filament.Box
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndexBuffer
import com.google.android.filament.Material
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderTarget
import com.google.android.filament.RenderableManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.google.android.filament.VertexBuffer
import com.google.android.filament.View
import com.google.android.filament.Viewport
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Shared Filament GPU GGX cubemap roughness prefilter pass backed by `materials/probe_ggx_prefilter.mat`.
 *
 * Renders mip levels `0 until levels` across all 6 cubemap faces from a box-mipped source cubemap
 * into a freshly allocated destination cubemap using [DynamicCubemap]'s perceptual-roughness
 * mapping (`roughness = level / (levels - 1)`) and Hammersley sample counts.
 *
 * Shared by both [LocalProbeCapturePass] (local reflection probes) and [ReflectionsManager]
 * (dynamic sky IBL cubemaps) so they reuse one fullscreen-triangle scene/view/buffer setup.
 *
 * All methods MUST run strictly on the Filament render thread, and [prefilter] MUST be called
 * between `Renderer.beginFrame` and `Renderer.endFrame`.
 */
internal class CubemapGgxPrefilterPass(
    private val engine: Engine,
    private val materialProvider: () -> Material?,
    private val textureDestroyer: FilamentTextureDestroyer? = null,
) {
    private class PrefilterResources(
        val scene: Scene,
        val cameraEntity: Int,
        val view: View,
        val vertexBuffer: VertexBuffer,
        val indexBuffer: IndexBuffer,
        val quadEntity: Int,
        val sampler: TextureSampler,
    )

    internal class PrefilterSession(
        val destCubemap: Texture,
        val material: Material,
        val materialInstance: MaterialInstance,
        val size: Int,
        val levels: Int,
        var activeLevel: Int = -1,
        var activeLevelTargets: Array<RenderTarget?>? = null,
        var renderSubmitted: Boolean = false,
    )

    private var resources: PrefilterResources? = null
    private var initFailed: Boolean = false

    /** True when the prefilter material is loaded and fullscreen-pass initialization has not failed. */
    val isAvailable: Boolean
        get() = !initFailed && materialProvider() != null

    private fun retireTexture(texture: Texture) {
        if (textureDestroyer != null) {
            textureDestroyer.enqueue(texture)
        } else {
            engine.destroyTexture(texture)
        }
    }

    private fun destroyTextureImmediately(texture: Texture) {
        if (textureDestroyer != null) {
            textureDestroyer.destroyImmediately(texture)
        } else {
            engine.destroyTexture(texture)
        }
    }

    private fun ensureResources(material: Material): PrefilterResources? {
        resources?.let { return it }
        if (initFailed) return null
        var createdScene: Scene? = null
        var createdCamEntity = 0
        var createdView: View? = null
        var createdVb: VertexBuffer? = null
        var createdIb: IndexBuffer? = null
        var createdQuadEntity = 0
        return try {
            val pScene = engine.createScene().also { createdScene = it }
            val pCamEntity = EntityManager.get().create().also { createdCamEntity = it }
            val pCam = engine.createCamera(pCamEntity)
            val pView = engine.createView().also { createdView = it }
            pView.scene = pScene
            pView.camera = pCam
            pView.isPostProcessingEnabled = false
            pView.isShadowingEnabled = false
            pView.isScreenSpaceRefractionEnabled = false
            pView.antiAliasing = View.AntiAliasing.NONE
            pView.dithering = View.Dithering.NONE
            pView.isFrustumCullingEnabled = false

            // Single device-space fullscreen triangle covering NDC [-1, 1]^2 with zero diagonal seam.
            val verts = floatArrayOf(
                -1f, -1f, 0f,
                3f, -1f, 0f,
                -1f, 3f, 0f,
            )
            val vb = VertexBuffer.Builder()
                .bufferCount(1)
                .vertexCount(3)
                .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 12)
                .build(engine)
                .also { createdVb = it }
            val vd = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).apply {
                for (v in verts) {
                    val _ = putFloat(v)
                }
                val _ = flip()
            }
            vb.setBufferAt(engine, 0, vd)

            val ib = IndexBuffer.Builder()
                .indexCount(3)
                .bufferType(IndexBuffer.Builder.IndexType.USHORT)
                .build(engine)
                .also { createdIb = it }
            val id = ByteBuffer.allocateDirect(3 * 2).order(ByteOrder.nativeOrder()).apply {
                val _ = putShort(0)
                val _ = putShort(1)
                val _ = putShort(2)
                val _ = flip()
            }
            ib.setBuffer(engine, id)

            val quadEntity = EntityManager.get().create().also { createdQuadEntity = it }
            RenderableManager.Builder(1)
                .boundingBox(Box(0f, 0f, 0f, 2f, 2f, 2f))
                .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib, 0, 3)
                .material(0, material.defaultInstance)
                .culling(false)
                .castShadows(false)
                .receiveShadows(false)
                .build(engine, quadEntity)
            pScene.addEntity(quadEntity)

            val sampler = TextureSampler(
                TextureSampler.MinFilter.LINEAR_MIPMAP_LINEAR,
                TextureSampler.MagFilter.LINEAR,
                TextureSampler.WrapMode.CLAMP_TO_EDGE,
            )
            PrefilterResources(
                scene = pScene,
                cameraEntity = pCamEntity,
                view = pView,
                vertexBuffer = vb,
                indexBuffer = ib,
                quadEntity = quadEntity,
                sampler = sampler,
            ).also { resources = it }
        } catch (_: Exception) {
            initFailed = true
            if (createdQuadEntity != 0) {
                createdScene?.remove(createdQuadEntity)
                engine.destroyEntity(createdQuadEntity)
                EntityManager.get().destroy(createdQuadEntity)
            }
            createdVb?.let { engine.destroyVertexBuffer(it) }
            createdIb?.let { engine.destroyIndexBuffer(it) }
            createdView?.let { engine.destroyView(it) }
            if (createdCamEntity != 0) {
                engine.destroyCameraComponent(createdCamEntity)
                EntityManager.get().destroy(createdCamEntity)
            }
            createdScene?.let { engine.destroyScene(it) }
            null
        }
    }

    /**
     * Render a GGX roughness-prefiltered cubemap from [sourceCubemap] (whose box mip chain has
     * already been generated via [Texture.generateMipmaps]). Populates mip 0 (direct copy) and
     * mips `1 until levels` using [DynamicCubemap]'s GGX roughness mapping.
     *
     * Returns `null` if the prefilter material is unavailable or any GPU step fails; any failed
     * destination cubemap is cleaned up via [LocalProbeTextureLifecycle.cleanupFailedPrefilterTarget].
     */
    fun prefilter(
        renderer: Renderer,
        sourceCubemap: Texture,
        size: Int,
        levels: Int,
        format: Texture.InternalFormat,
        usage: Int = OUTPUT_CUBEMAP_USAGE,
        allocateDestination: (() -> Texture?)? = null,
    ): Texture? {
        val material = materialProvider() ?: return null
        val res = ensureResources(material) ?: return null
        val destCubemap = if (allocateDestination != null) {
            allocateDestination()
        } else {
            try {
                Texture.Builder()
                    .width(size)
                    .height(size)
                    .levels(levels)
                    .sampler(Texture.Sampler.SAMPLER_CUBEMAP)
                    .format(format)
                    .usage(usage)
                    .build(engine)
            } catch (_: Exception) {
                null
            }
        } ?: return null

        val rm = engine.renderableManager
        val renderableInstance = rm.getInstance(res.quadEntity)
        if (renderableInstance == 0) {
            destroyTextureImmediately(destCubemap)
            return null
        }

        val mi = try {
            material.createInstance()
        } catch (_: Exception) {
            destroyTextureImmediately(destCubemap)
            return null
        }

        var activeTarget: RenderTarget? = null
        var renderSubmitted = false
        return try {
            mi.setParameter("uSourceCubemap", sourceCubemap, res.sampler)
            mi.setParameter("uSourceResolution", size.toFloat())
            mi.setParameter("uMaxMipLevel", (levels - 1).toFloat())
            rm.setMaterialInstanceAt(renderableInstance, 0, mi)

            for (level in 0 until levels) {
                val levelSize = DynamicCubemap.mipSizeForLevel(size, level)
                val roughness = DynamicCubemap.ggxPerceptualRoughnessForLevel(level, levels)
                val sampleCount = DynamicCubemap.ggxSampleCountForLevel(level)
                mi.setParameter("uRoughness", roughness)
                mi.setParameter("uSampleCount", sampleCount.toFloat())
                mi.setParameter("uMipLevel", level.toFloat())
                res.view.viewport = Viewport(0, 0, levelSize, levelSize)

                for (faceIndex in CUBEMAP_FACES.indices) {
                    val face = CUBEMAP_FACES[faceIndex]
                    mi.setParameter("uFaceIndex", faceIndex.toFloat())
                    val target = RenderTarget.Builder()
                        .texture(RenderTarget.AttachmentPoint.COLOR0, destCubemap)
                        .mipLevel(RenderTarget.AttachmentPoint.COLOR0, level)
                        .layer(RenderTarget.AttachmentPoint.COLOR0, face.ordinal)
                        .build(engine)
                    activeTarget = target
                    res.view.renderTarget = target
                    renderSubmitted = true
                    renderer.render(res.view)
                    res.view.renderTarget = null
                    engine.destroyRenderTarget(target)
                    activeTarget = null
                }
            }
            destCubemap
        } catch (_: Exception) {
            res.view.renderTarget = null
            activeTarget?.let { engine.destroyRenderTarget(it) }
            LocalProbeTextureLifecycle.cleanupFailedPrefilterTarget(
                destCubemap = destCubemap,
                renderSubmitted = renderSubmitted,
                retire = ::retireTexture,
                destroyImmediately = ::destroyTextureImmediately,
            )
            null
        } finally {
            res.view.renderTarget = null
            rm.setMaterialInstanceAt(renderableInstance, 0, material.defaultInstance)
            engine.destroyMaterialInstance(mi)
        }
    }

    /**
     * Begin an amortized per-mip GGX prefilter session for [sourceCubemap] (whose box mip chain
     * has already been generated via [Texture.generateMipmaps]). Callers advance one mip level per
     * frame via [renderMipLevel] (at most 6 face passes and 6 cached [RenderTarget]s per frame)
     * and MUST release the session's [MaterialInstance] and any targets via [finishSession].
     *
     * Ownership of [PrefilterSession.destCubemap] transfers to the caller once returned.
     */
    fun beginSession(
        sourceCubemap: Texture,
        size: Int,
        levels: Int,
        format: Texture.InternalFormat,
        usage: Int = OUTPUT_CUBEMAP_USAGE,
        allocateDestination: (() -> Texture?)? = null,
    ): PrefilterSession? {
        val material = materialProvider() ?: return null
        val res = ensureResources(material) ?: return null
        val destCubemap = if (allocateDestination != null) {
            allocateDestination()
        } else {
            try {
                Texture.Builder()
                    .width(size)
                    .height(size)
                    .levels(levels)
                    .sampler(Texture.Sampler.SAMPLER_CUBEMAP)
                    .format(format)
                    .usage(usage)
                    .build(engine)
            } catch (_: Exception) {
                null
            }
        } ?: return null

        val renderableInstance = engine.renderableManager.getInstance(res.quadEntity)
        if (renderableInstance == 0) {
            destroyTextureImmediately(destCubemap)
            return null
        }

        val mi = try {
            material.createInstance()
        } catch (_: Exception) {
            destroyTextureImmediately(destCubemap)
            return null
        }

        return try {
            mi.setParameter("uSourceCubemap", sourceCubemap, res.sampler)
            mi.setParameter("uSourceResolution", size.toFloat())
            mi.setParameter("uMaxMipLevel", (levels - 1).toFloat())
            PrefilterSession(
                destCubemap = destCubemap,
                material = material,
                materialInstance = mi,
                size = size,
                levels = levels,
            )
        } catch (_: Exception) {
            engine.destroyMaterialInstance(mi)
            destroyTextureImmediately(destCubemap)
            null
        }
    }

    private fun destroySessionLevelTargets(session: PrefilterSession) {
        resources?.view?.renderTarget = null
        val targets = session.activeLevelTargets
        if (targets != null) {
            for (i in targets.indices) {
                targets[i]?.let { engine.destroyRenderTarget(it) }
                targets[i] = null
            }
        }
        session.activeLevelTargets = null
        session.activeLevel = -1
    }

    private fun ensureSessionLevelTargets(
        session: PrefilterSession,
        level: Int,
    ): Array<RenderTarget?> {
        val existing = session.activeLevelTargets
        if (existing != null && session.activeLevel == level) {
            return existing
        }
        destroySessionLevelTargets(session)
        val targets = arrayOfNulls<RenderTarget>(CUBEMAP_FACES.size)
        session.activeLevelTargets = targets
        session.activeLevel = level
        for (faceIndex in CUBEMAP_FACES.indices) {
            val face = CUBEMAP_FACES[faceIndex]
            targets[faceIndex] = RenderTarget.Builder()
                .texture(RenderTarget.AttachmentPoint.COLOR0, session.destCubemap)
                .mipLevel(RenderTarget.AttachmentPoint.COLOR0, level)
                .layer(RenderTarget.AttachmentPoint.COLOR0, face.ordinal)
                .build(engine)
        }
        return targets
    }

    /**
     * Render all 6 faces of a single GGX prefilter mip [level] (`0 until session.levels`).
     * Rebinds [PrefilterSession.materialInstance] for the duration of the call and restores
     * `defaultInstance` on exit so synchronous [prefilter] callers (such as [ReflectionsManager])
     * can safely share this pass on intervening frames.
     */
    fun renderMipLevel(
        renderer: Renderer,
        session: PrefilterSession,
        level: Int,
    ): Boolean {
        val res = resources ?: return false
        val rm = engine.renderableManager
        val renderableInstance = rm.getInstance(res.quadEntity)
        if (renderableInstance == 0) return false
        return try {
            rm.setMaterialInstanceAt(renderableInstance, 0, session.materialInstance)
            val levelSize = DynamicCubemap.mipSizeForLevel(session.size, level)
            val roughness = DynamicCubemap.ggxPerceptualRoughnessForLevel(level, session.levels)
            val sampleCount = DynamicCubemap.ggxSampleCountForLevel(level)
            session.materialInstance.setParameter("uRoughness", roughness)
            session.materialInstance.setParameter("uSampleCount", sampleCount.toFloat())
            session.materialInstance.setParameter("uMipLevel", level.toFloat())
            res.view.viewport = Viewport(0, 0, levelSize, levelSize)

            val levelTargets = ensureSessionLevelTargets(session, level)
            for (faceIndex in CUBEMAP_FACES.indices) {
                val target = levelTargets[faceIndex] ?: return false
                session.materialInstance.setParameter("uFaceIndex", faceIndex.toFloat())
                res.view.renderTarget = target
                session.renderSubmitted = true
                renderer.render(res.view)
            }
            true
        } catch (_: Exception) {
            false
        } finally {
            res.view.renderTarget = null
            destroySessionLevelTargets(session)
            rm.setMaterialInstanceAt(renderableInstance, 0, session.material.defaultInstance)
        }
    }

    /** Destroy the session's [MaterialInstance] and any remaining per-level [RenderTarget]s. */
    fun finishSession(session: PrefilterSession) {
        destroySessionLevelTargets(session)
        engine.destroyMaterialInstance(session.materialInstance)
    }

    /** Destroy the shared fullscreen-triangle resources. Call on the Filament render thread during teardown. */
    fun destroy() {
        val res = resources ?: return
        resources = null
        res.view.renderTarget = null
        res.scene.remove(res.quadEntity)
        engine.destroyEntity(res.quadEntity)
        EntityManager.get().destroy(res.quadEntity)
        engine.destroyVertexBuffer(res.vertexBuffer)
        engine.destroyIndexBuffer(res.indexBuffer)
        engine.destroyView(res.view)
        engine.destroyCameraComponent(res.cameraEntity)
        EntityManager.get().destroy(res.cameraEntity)
        engine.destroyScene(res.scene)
    }

    companion object {
        /**
         * Usage flags for GPU GGX prefilter output cubemaps: rendered per-mip via color attachment
         * and sampled by `IndirectLight`, `Skybox`, and water shaders (no CPU `setImage` upload).
         */
        internal const val OUTPUT_CUBEMAP_USAGE: Int =
            Texture.Usage.COLOR_ATTACHMENT or Texture.Usage.SAMPLEABLE

        private val CUBEMAP_FACES: Array<Texture.CubemapFace> = arrayOf(
            Texture.CubemapFace.POSITIVE_X,
            Texture.CubemapFace.NEGATIVE_X,
            Texture.CubemapFace.POSITIVE_Y,
            Texture.CubemapFace.NEGATIVE_Y,
            Texture.CubemapFace.POSITIVE_Z,
            Texture.CubemapFace.NEGATIVE_Z,
        )
    }
}
