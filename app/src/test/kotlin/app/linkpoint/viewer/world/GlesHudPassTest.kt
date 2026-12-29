package app.linkpoint.viewer.world

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.AlphaResolver
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.LegacyAlphaMode
import app.linkpoint.core.scene.LegacyMaterial
import app.linkpoint.core.scene.LegacyMaterialFetcher
import app.linkpoint.core.scene.MaterialFetcher
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PlanarUvProjector
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureAnimParams
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.GlesHudDrawCommand
import app.linkpoint.viewer.world.gles.GlesHudDrawOps
import app.linkpoint.viewer.world.gles.GlesHudDrawPlanner
import app.linkpoint.viewer.world.gles.GlesHudDrawStateTracker
import app.linkpoint.viewer.world.gles.GlesHudFaceCandidate
import app.linkpoint.viewer.world.gles.GlesHudPass
import app.linkpoint.viewer.world.gles.GlesHudUniformUploader
import app.linkpoint.viewer.world.gles.GlesMeshBuffer
import app.linkpoint.viewer.world.gles.GlesProgram
import app.linkpoint.viewer.world.gles.GlesShaderCatalog
import app.linkpoint.viewer.world.gles.GlesShaderCatalogTestFixtures
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import app.linkpoint.viewer.world.gles.GlesTexture
import app.linkpoint.viewer.world.gles.GlesTextureCache
import app.linkpoint.viewer.world.shared.PackedGlesMeshFace
import app.linkpoint.viewer.world.shared.SharedGeometryKey
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.cos
import kotlin.math.sin

class GlesHudPassTest {
    private val identityMatrix = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    private fun faceApp(textureId: UUID, alpha: Float = 1f): FaceAppearance = FaceAppearance(
        textureId = textureId,
        color = floatArrayOf(1f, 1f, 1f, alpha),
        repeatU = 1f,
        repeatV = 1f,
        glow = 0f,
    )

    @Test
    fun invisibleAndTransparentSentinelTexturesAreSkippedInPreloadAndDrawWithoutBindingWhiteTexture() {
        val visibleTexId = UUID.randomUUID()
        val resolvedIds = ArrayList<UUID>()

        val invisibleApp = faceApp(AvatarTextureSlots.IMG_INVISIBLE)
        val transparentApp = faceApp(AvatarTextureSlots.IMG_TRANSPARENT)
        val visibleApp = faceApp(visibleTexId)

        assertNull(GlesHudDrawPlanner.preloadTextureId(invisibleApp))
        assertNull(GlesHudDrawPlanner.preloadTextureId(transparentApp))
        assertEquals(visibleTexId, GlesHudDrawPlanner.preloadTextureId(visibleApp))

        val whiteTextureId = 999
        val plan = GlesHudDrawPlanner.plan(
            candidates = listOf(
                GlesHudFaceCandidate(0, 0.0f, identityMatrix, "invisible-click-catcher", invisibleApp),
                GlesHudFaceCandidate(0, 0.0f, identityMatrix, "transparent-click-catcher", transparentApp),
                GlesHudFaceCandidate(0, -0.01f, identityMatrix, "visible-button", visibleApp),
            ),
            whiteTextureId = whiteTextureId,
            resolveTexture = { id ->
                resolvedIds += id
                if (id == visibleTexId) GlesTexture(glId = 42, hasAlpha = false, width = 64, height = 64) else null
            },
        )

        assertEquals(listOf(visibleTexId), resolvedIds)
        assertEquals(listOf("visible-button"), plan.opaque.map { it.mesh })
        assertTrue(plan.blended.isEmpty())
        assertFalse(plan.opaque.any { it.glTextureId == whiteTextureId })
    }

    @Test
    fun opaqueFacesDrawBeforeBlendedFacesWithDepthMaskDisabledAndStateRestored() {
        val opaqueTexId = UUID.randomUUID()
        val alphaTexId = UUID.randomUUID()
        val whiteTextureId = 77

        val plan = GlesHudDrawPlanner.plan(
            candidates = listOf(
                // Blended face in front layer (submitted first to verify opaque still runs first)
                GlesHudFaceCandidate(
                    orderIndex = 1,
                    viewZ = 0.02f,
                    modelMatrix = identityMatrix,
                    mesh = "front-alpha-overlay",
                    appearance = faceApp(alphaTexId),
                ),
                // Semi-transparent color face in back layer
                GlesHudFaceCandidate(
                    orderIndex = 0,
                    viewZ = 0.0f,
                    modelMatrix = identityMatrix,
                    mesh = "back-translucent-panel",
                    appearance = faceApp(opaqueTexId, alpha = 0.5f),
                ),
                // Opaque face in back layer
                GlesHudFaceCandidate(
                    orderIndex = 0,
                    viewZ = -0.01f,
                    modelMatrix = identityMatrix,
                    mesh = "back-opaque-panel",
                    appearance = faceApp(opaqueTexId),
                ),
            ),
            whiteTextureId = whiteTextureId,
            resolveTexture = { id ->
                when (id) {
                    opaqueTexId -> GlesTexture(glId = 10, hasAlpha = false, width = 64, height = 64)
                    alphaTexId -> GlesTexture(glId = 20, hasAlpha = true, width = 64, height = 64)
                    else -> null
                }
            },
        )

        assertEquals(listOf("back-opaque-panel"), plan.opaque.map { it.mesh })
        assertEquals(listOf("back-translucent-panel", "front-alpha-overlay"), plan.blended.map { it.mesh })

        val events = ArrayList<String>()
        var depthMask = true
        var blendEnabled = false
        val ops = object : GlesHudDrawOps {
            override fun clearDepthBuffer() {
                events += "clearDepth"
            }
            override fun enableDepthTest() {
                events += "enableDepthTest"
            }
            override fun disableCullFace() {
                events += "disableCullFace"
            }
            override fun depthMask(flag: Boolean) {
                depthMask = flag
                events += "depthMask($flag)"
            }
            override fun enableBlend() {
                blendEnabled = true
                events += "enableBlend"
            }
            override fun disableBlend() {
                blendEnabled = false
                events += "disableBlend"
            }
            override fun blendFuncSrcAlphaOneMinusSrcAlpha() {
                events += "blendFunc"
            }
            override fun bindTexture2d(glTextureId: Int) {
                events += "bindTex($glTextureId)"
            }
        }

        GlesHudDrawPlanner.execute(
            plan = plan,
            ops = ops,
            onPrepareProgram = { events += "prepareProgram" },
            onDrawCommand = { cmd ->
                ops.bindTexture2d(cmd.glTextureId)
                events += "draw(${cmd.mesh},depthMask=$depthMask,blend=$blendEnabled)"
            },
        )

        val opaqueDrawIdx = events.indexOf("draw(back-opaque-panel,depthMask=true,blend=false)")
        val backBlendedDrawIdx = events.indexOf("draw(back-translucent-panel,depthMask=false,blend=true)")
        val frontBlendedDrawIdx = events.indexOf("draw(front-alpha-overlay,depthMask=false,blend=true)")
        assertTrue("Opaque face must draw with depthMask=true and blend=false", opaqueDrawIdx >= 0)
        assertTrue("Back blended face must draw with depthMask=false and blend=true", backBlendedDrawIdx > opaqueDrawIdx)
        assertTrue("Front blended face must draw after back blended face", frontBlendedDrawIdx > backBlendedDrawIdx)

        // State must be restored before returning.
        assertTrue("glDepthMask(true) must be restored before returning", depthMask)
        assertFalse("GL_BLEND must be disabled before returning", blendEnabled)
        assertEquals(listOf("depthMask(true)", "disableBlend"), events.takeLast(2))
    }

    @Test
    fun textureAnimUpdatesHudDrawCommandUvRepeatOffsetAndRotationAtElapsedTime() {
        val texId = UUID.randomUUID()
        val baseApp = FaceAppearance(
            textureId = texId,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
            offsetU = 0.1f,
            offsetV = 0.2f,
            rotation = 0.25f,
        )
        val slideAnim = TextureAnimParams(
            mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.SMOOTH,
            face = 0,
            sizeX = 1,
            sizeY = 1,
            start = 0f,
            length = 1f,
            rate = 0.5f,
        )
        val rotateAnim = TextureAnimParams(
            mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.SMOOTH or TextureAnimParams.ROTATE,
            face = TextureAnimParams.ALL_SIDES,
            sizeX = 1,
            sizeY = 1,
            start = 0.5f,
            length = 1f,
            rate = 2.0f,
        )
        val spriteAnim = TextureAnimParams(
            mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP,
            face = 2,
            sizeX = 4,
            sizeY = 2,
            start = 0f,
            length = 8f,
            rate = 2.0f,
        )

        val elapsedSeconds = 1.5f
        val plan = GlesHudDrawPlanner.plan(
            candidates = listOf(
                GlesHudFaceCandidate(0, 0f, identityMatrix, "slide-face-0", baseApp, faceIndex = 0, textureAnim = slideAnim),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "static-face-1", baseApp, faceIndex = 1, textureAnim = slideAnim),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "rotate-face", baseApp, faceIndex = 0, textureAnim = rotateAnim),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "sprite-face-2", baseApp, faceIndex = 2, textureAnim = spriteAnim),
            ),
            whiteTextureId = 1,
            resolveTexture = { GlesTexture(glId = 55, hasAlpha = false, width = 64, height = 64) },
            elapsedSeconds = elapsedSeconds,
        )

        val byMesh = plan.opaque.associateBy { it.mesh }
        val expectedSlide = slideAnim.applyTo(baseApp, 0, elapsedSeconds)
        val slideCmd = byMesh["slide-face-0"]!!
        assertEquals(expectedSlide.offsetU, slideCmd.offsetU, 1e-5f)
        assertEquals(expectedSlide.offsetV, slideCmd.offsetV, 1e-5f)

        // Face 1 is unaffected by face-0-only animation.
        val staticCmd = byMesh["static-face-1"]!!
        assertEquals(baseApp.offsetU, staticCmd.offsetU, 1e-5f)
        assertEquals(baseApp.rotation, staticCmd.rotation, 1e-5f)

        val expectedRotate = rotateAnim.applyTo(baseApp, 0, elapsedSeconds)
        val rotateCmd = byMesh["rotate-face"]!!
        assertEquals(expectedRotate.rotation, rotateCmd.rotation, 1e-5f)

        val expectedSprite = spriteAnim.applyTo(baseApp, 2, elapsedSeconds)
        val spriteCmd = byMesh["sprite-face-2"]!!
        assertEquals(expectedSprite.repeatU, spriteCmd.repeatU, 1e-5f)
        assertEquals(expectedSprite.repeatV, spriteCmd.repeatV, 1e-5f)
        assertEquals(expectedSprite.offsetU, spriteCmd.offsetU, 1e-5f)
        assertEquals(expectedSprite.offsetV, spriteCmd.offsetV, 1e-5f)
    }

    @Test
    fun mediaTextureIdTakesPrecedenceOverFaceTextureAndFallsBackOnNullIdOrMissingFrame() {
        val faceTexId = UUID.randomUUID()
        val mediaTexId = UUID.randomUUID()
        val pendingMediaTexId = UUID.randomUUID()
        val whiteTextureId = 777
        val resolvedIds = ArrayList<UUID>()

        val texturedFace = faceApp(faceTexId)
        val untexturedFace = faceApp(FaceAppearance.NULL_ID)

        // Preload: mediaTextureId wins over face texture (and works when face has no texture).
        assertEquals(mediaTexId, GlesHudDrawPlanner.preloadTextureId(texturedFace, mediaTexId))
        assertEquals(mediaTexId, GlesHudDrawPlanner.preloadTextureId(untexturedFace, mediaTexId))
        assertEquals(mediaTexId, GlesHudDrawPlanner.preloadTextureId(null, mediaTexId))
        // Preload: FaceAppearance.NULL_ID falls back to face texture (or null when untextured).
        assertEquals(faceTexId, GlesHudDrawPlanner.preloadTextureId(texturedFace, FaceAppearance.NULL_ID))
        assertNull(GlesHudDrawPlanner.preloadTextureId(untexturedFace, FaceAppearance.NULL_ID))
        // Preload: invisible sentinel media texture is skipped even when face texture is valid.
        assertNull(GlesHudDrawPlanner.preloadTextureId(texturedFace, AvatarTextureSlots.IMG_INVISIBLE))
        assertNull(GlesHudDrawPlanner.preloadTextureId(texturedFace, AvatarTextureSlots.IMG_TRANSPARENT))

        val plan = GlesHudDrawPlanner.plan(
            candidates = listOf(
                GlesHudFaceCandidate(0, 0.0f, identityMatrix, "media-over-face", texturedFace, mediaTextureId = mediaTexId),
                GlesHudFaceCandidate(0, 0.0f, identityMatrix, "media-over-null-app", null, mediaTextureId = mediaTexId),
                GlesHudFaceCandidate(0, 0.0f, identityMatrix, "null-media-fallback", texturedFace, mediaTextureId = FaceAppearance.NULL_ID),
                GlesHudFaceCandidate(0, 0.0f, identityMatrix, "pending-media-white", texturedFace, mediaTextureId = pendingMediaTexId),
                GlesHudFaceCandidate(0, 0.0f, identityMatrix, "invisible-media", texturedFace, mediaTextureId = AvatarTextureSlots.IMG_INVISIBLE),
                GlesHudFaceCandidate(0, 0.0f, identityMatrix, "transparent-media", texturedFace, mediaTextureId = AvatarTextureSlots.IMG_TRANSPARENT),
            ),
            whiteTextureId = whiteTextureId,
            resolveTexture = { id ->
                resolvedIds += id
                when (id) {
                    mediaTexId -> GlesTexture(glId = 101, hasAlpha = false, width = 256, height = 256)
                    faceTexId -> GlesTexture(glId = 202, hasAlpha = false, width = 64, height = 64)
                    else -> null
                }
            },
        )

        assertEquals(listOf(mediaTexId, mediaTexId, faceTexId, pendingMediaTexId), resolvedIds)
        assertTrue(plan.blended.isEmpty())
        val byMesh = plan.opaque.associateBy { it.mesh }
        assertEquals(setOf("media-over-face", "media-over-null-app", "null-media-fallback", "pending-media-white"), byMesh.keys)
        assertEquals(101, byMesh["media-over-face"]!!.glTextureId)
        assertEquals(101, byMesh["media-over-null-app"]!!.glTextureId)
        assertEquals(202, byMesh["null-media-fallback"]!!.glTextureId)
        assertEquals(whiteTextureId, byMesh["pending-media-white"]!!.glTextureId)
    }

    private fun pbrMaterial(
        baseColor: FloatArray = floatArrayOf(1f, 1f, 1f, 1f),
        alphaMode: AlphaMode = AlphaMode.OPAQUE,
        alphaCutoff: Float = 0.5f,
        textures: Map<TextureSlot, UUID> = emptyMap(),
        transforms: Map<TextureSlot, TextureTransform> = emptyMap(),
    ): ResolvedPbr = ResolvedPbr(
        baseColor = baseColor,
        metallic = 0f,
        roughness = 1f,
        emissive = floatArrayOf(0f, 0f, 0f),
        alphaMode = alphaMode,
        alphaCutoff = alphaCutoff,
        doubleSided = false,
        textures = textures,
        transforms = transforms,
    )

    @Test
    fun pbrBaseColorTexturePrecedenceInvisibleSentinelsAndKhrTransformPropagation() {
        val faceTexId = UUID.randomUUID()
        val pbrTexId = UUID.randomUUID()
        val mediaTexId = UUID.randomUUID()
        val khrTransform = TextureTransform(offsetU = 0.25f, offsetV = -0.1f, scaleU = 2f, scaleV = 0.5f, rotation = 0.75f)
        val faceApp = FaceAppearance(
            textureId = faceTexId,
            color = floatArrayOf(0.8f, 0.5f, 0.25f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
        )

        val pbrWithBaseTex = pbrMaterial(
            baseColor = floatArrayOf(0.5f, 0.4f, 0.8f, 1f),
            alphaMode = AlphaMode.OPAQUE,
            textures = mapOf(TextureSlot.BASE_COLOR to pbrTexId),
            transforms = mapOf(TextureSlot.BASE_COLOR to khrTransform),
        )
        val pbrWithoutBaseTex = pbrMaterial(
            baseColor = floatArrayOf(0.5f, 0.5f, 0.5f, 1f),
            alphaMode = AlphaMode.OPAQUE,
            textures = emptyMap(),
            transforms = mapOf(TextureSlot.BASE_COLOR to khrTransform),
        )
        val pbrIdentityBase = pbrMaterial(
            baseColor = floatArrayOf(1f, 1f, 1f, 1f),
            alphaMode = AlphaMode.OPAQUE,
            textures = mapOf(TextureSlot.BASE_COLOR to pbrTexId),
        )
        val pbrInvisibleBase = pbrMaterial(
            alphaMode = AlphaMode.OPAQUE,
            textures = mapOf(TextureSlot.BASE_COLOR to AvatarTextureSlots.IMG_INVISIBLE),
        )
        val pbrTransparentBase = pbrMaterial(
            alphaMode = AlphaMode.OPAQUE,
            textures = mapOf(TextureSlot.BASE_COLOR to AvatarTextureSlots.IMG_TRANSPARENT),
        )
        val pbrBlendInvisibleBase = pbrMaterial(
            alphaMode = AlphaMode.BLEND,
            textures = mapOf(TextureSlot.BASE_COLOR to AvatarTextureSlots.IMG_INVISIBLE),
        )
        val pbrMaskTransparentBase = pbrMaterial(
            alphaMode = AlphaMode.MASK,
            textures = mapOf(TextureSlot.BASE_COLOR to AvatarTextureSlots.IMG_TRANSPARENT),
        )
        val legacyInvisibleFaceApp = FaceAppearance(
            textureId = AvatarTextureSlots.IMG_INVISIBLE,
            color = floatArrayOf(0.8f, 0.5f, 0.25f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
        )
        val legacyTransparentFaceApp = FaceAppearance(
            textureId = AvatarTextureSlots.IMG_TRANSPARENT,
            color = floatArrayOf(0.8f, 0.5f, 0.25f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
        )

        // Preload precedence: media > PBR BASE_COLOR > face texture; invisible PBR sentinels skipped.
        assertEquals(pbrTexId, GlesHudDrawPlanner.preloadTextureId(faceApp, pbr = pbrWithBaseTex))
        assertEquals(mediaTexId, GlesHudDrawPlanner.preloadTextureId(faceApp, mediaTextureId = mediaTexId, pbr = pbrWithBaseTex))
        assertEquals(faceTexId, GlesHudDrawPlanner.preloadTextureId(faceApp, pbr = pbrWithoutBaseTex))
        assertNull(GlesHudDrawPlanner.preloadTextureId(faceApp, pbr = pbrInvisibleBase))
        assertNull(GlesHudDrawPlanner.preloadTextureId(faceApp, pbr = pbrTransparentBase))
        assertNull(GlesHudDrawPlanner.preloadTextureId(legacyInvisibleFaceApp, pbr = pbrWithoutBaseTex))
        assertNull(GlesHudDrawPlanner.preloadTextureId(legacyTransparentFaceApp, pbr = pbrWithoutBaseTex))

        val resolvedIds = mutableListOf<UUID>()
        val plan = GlesHudDrawPlanner.plan(
            candidates = listOf(
                GlesHudFaceCandidate(0, 0f, identityMatrix, "pbr-base-tex", faceApp, pbr = pbrWithBaseTex),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "pbr-no-base-tex", faceApp, pbr = pbrWithoutBaseTex),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "pbr-identity", faceApp, pbr = pbrIdentityBase),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "legacy-no-pbr", faceApp, pbr = null),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "pbr-invisible", faceApp, pbr = pbrInvisibleBase),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "pbr-transparent", faceApp, pbr = pbrTransparentBase),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "pbr-opaque-legacy-invisible", legacyInvisibleFaceApp, pbr = pbrWithoutBaseTex),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "pbr-opaque-legacy-transparent", legacyTransparentFaceApp, pbr = pbrWithoutBaseTex),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "pbr-blend-invisible", faceApp, pbr = pbrBlendInvisibleBase),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "pbr-mask-transparent", faceApp, pbr = pbrMaskTransparentBase),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "legacy-invisible", legacyInvisibleFaceApp, pbr = null),
            ),
            whiteTextureId = 999,
            resolveTexture = { id ->
                resolvedIds += id
                when (id) {
                    pbrTexId -> GlesTexture(glId = 301, hasAlpha = false, width = 128, height = 128)
                    faceTexId -> GlesTexture(glId = 302, hasAlpha = false, width = 64, height = 64)
                    else -> null
                }
            },
        )

        fun expectedLinearTint(srgb: Float, linearFactor: Float): Float = DynamicSH.linearToSrgb(DynamicSH.srgbToLinear(srgb.toDouble()) * linearFactor.toDouble()).toFloat()

        assertTrue(plan.blended.isEmpty())
        val byMesh = plan.opaque.associateBy { it.mesh }
        assertEquals(
            setOf(
                "pbr-base-tex",
                "pbr-no-base-tex",
                "pbr-identity",
                "legacy-no-pbr",
                "pbr-invisible",
                "pbr-transparent",
                "pbr-opaque-legacy-invisible",
                "pbr-opaque-legacy-transparent",
            ),
            byMesh.keys,
        )
        // Invisible sentinel UUIDs must never be passed to resolveTexture; opaque PBR faces bind whiteTextureId.
        assertFalse(AvatarTextureSlots.IMG_INVISIBLE in resolvedIds)
        assertFalse(AvatarTextureSlots.IMG_TRANSPARENT in resolvedIds)
        for (opaqueInvisibleMesh in listOf("pbr-invisible", "pbr-transparent", "pbr-opaque-legacy-invisible", "pbr-opaque-legacy-transparent")) {
            val cmd = byMesh[opaqueInvisibleMesh]!!
            assertEquals(999, cmd.glTextureId)
            assertEquals(1f, cmd.a, 1e-5f)
        }

        // PBR BASE_COLOR wins over face texture, multiplies tint in linear space, and attaches KHR_texture_transform.
        val pbrCmd = byMesh["pbr-base-tex"]!!
        assertEquals(301, pbrCmd.glTextureId)
        assertEquals(expectedLinearTint(0.8f, 0.5f), pbrCmd.r, 1e-5f)
        assertEquals(expectedLinearTint(0.5f, 0.4f), pbrCmd.g, 1e-5f)
        assertEquals(expectedLinearTint(0.25f, 0.8f), pbrCmd.b, 1e-5f)
        assertEquals(1f, pbrCmd.a, 1e-5f)
        assertEquals(khrTransform, pbrCmd.khrBase)

        // Without PBR BASE_COLOR texture, face texture is used and stray KHR transform is NOT attached.
        val fallbackCmd = byMesh["pbr-no-base-tex"]!!
        assertEquals(302, fallbackCmd.glTextureId)
        assertEquals(expectedLinearTint(0.8f, 0.5f), fallbackCmd.r, 1e-5f)
        assertEquals(expectedLinearTint(0.5f, 0.5f), fallbackCmd.g, 1e-5f)
        assertEquals(expectedLinearTint(0.25f, 0.5f), fallbackCmd.b, 1e-5f)
        assertNull(fallbackCmd.khrBase)

        // Identity PBR baseColor (1, 1, 1) and null PBR skip the sRGB round-trip with zero floating-point drift.
        val identityCmd = byMesh["pbr-identity"]!!
        assertEquals(0.8f, identityCmd.r, 0f)
        assertEquals(0.5f, identityCmd.g, 0f)
        assertEquals(0.25f, identityCmd.b, 0f)

        val legacyCmd = byMesh["legacy-no-pbr"]!!
        assertEquals(0.8f, legacyCmd.r, 0f)
        assertEquals(0.5f, legacyCmd.g, 0f)
        assertEquals(0.25f, legacyCmd.b, 0f)
    }

    @Test
    fun pbrAlphaModesOpaqueMaskAndBlendRouteHudCommandsAndFilamentShadersCorrectly() {
        val alphaTexId = UUID.randomUUID()
        val transparentTexId = UUID.randomUUID()
        val solidTexId = UUID.randomUUID()

        val opaquePbr = pbrMaterial(
            baseColor = floatArrayOf(1f, 0.8f, 0.6f, 0.2f),
            alphaMode = AlphaMode.OPAQUE,
            textures = mapOf(TextureSlot.BASE_COLOR to transparentTexId),
        )
        val maskPbr = pbrMaterial(
            baseColor = floatArrayOf(0.9f, 0.9f, 0.9f, 0.8f),
            alphaMode = AlphaMode.MASK,
            alphaCutoff = 0.42f,
            textures = mapOf(TextureSlot.BASE_COLOR to alphaTexId),
        )
        val maskZeroCutoffPbr = pbrMaterial(
            baseColor = floatArrayOf(1f, 1f, 1f, 0f),
            alphaMode = AlphaMode.MASK,
            alphaCutoff = 0f,
            textures = mapOf(TextureSlot.BASE_COLOR to transparentTexId),
        )
        val maskLowAlphaPbr = pbrMaterial(
            baseColor = floatArrayOf(1f, 1f, 1f, 1f),
            alphaMode = AlphaMode.MASK,
            alphaCutoff = 0.005f,
            textures = mapOf(TextureSlot.BASE_COLOR to alphaTexId),
        )
        val maskTransparentCulledPbr = pbrMaterial(
            baseColor = floatArrayOf(1f, 1f, 1f, 1f),
            alphaMode = AlphaMode.MASK,
            alphaCutoff = 0.42f,
            textures = mapOf(TextureSlot.BASE_COLOR to transparentTexId),
        )
        val blendPbr = pbrMaterial(
            baseColor = floatArrayOf(1f, 1f, 1f, 0.5f),
            alphaMode = AlphaMode.BLEND,
            textures = mapOf(TextureSlot.BASE_COLOR to solidTexId),
        )

        val plan = GlesHudDrawPlanner.plan(
            candidates = listOf(
                GlesHudFaceCandidate(0, 0f, identityMatrix, "hud-pbr-opaque", faceApp(FaceAppearance.NULL_ID, alpha = 0.0f), pbr = opaquePbr),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "hud-pbr-mask", faceApp(FaceAppearance.NULL_ID, alpha = 0.75f), pbr = maskPbr),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "hud-pbr-mask-zero-cutoff", faceApp(FaceAppearance.NULL_ID, alpha = 0.0f), pbr = maskZeroCutoffPbr),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "hud-pbr-mask-low-alpha", faceApp(FaceAppearance.NULL_ID, alpha = 0.008f), pbr = maskLowAlphaPbr),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "hud-pbr-mask-below-cutoff", faceApp(FaceAppearance.NULL_ID, alpha = 0.5f), pbr = maskPbr),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "hud-pbr-mask-transparent-culled", faceApp(FaceAppearance.NULL_ID, alpha = 1.0f), pbr = maskTransparentCulledPbr),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "hud-pbr-blend", faceApp(FaceAppearance.NULL_ID, alpha = 0.6f), pbr = blendPbr),
            ),
            whiteTextureId = 888,
            resolveTexture = { id ->
                when (id) {
                    transparentTexId -> GlesTexture(glId = 401, hasAlpha = true, isFullyTransparent = true, width = 64, height = 64)
                    alphaTexId -> GlesTexture(glId = 402, hasAlpha = true, width = 64, height = 64)
                    solidTexId -> GlesTexture(glId = 403, hasAlpha = false, width = 64, height = 64)
                    else -> null
                }
            },
        )

        val opaqueByMesh = plan.opaque.associateBy { it.mesh }
        assertEquals(
            setOf("hud-pbr-opaque", "hud-pbr-mask", "hud-pbr-mask-zero-cutoff", "hud-pbr-mask-low-alpha"),
            opaqueByMesh.keys,
        )

        // AlphaMode.OPAQUE stays in opaque list with alphaCutoff=0 and clamped alpha=1 even when texture/color alpha is 0.
        val opaqueCmd = opaqueByMesh["hud-pbr-opaque"]!!
        assertEquals(401, opaqueCmd.glTextureId)
        assertEquals(0f, opaqueCmd.alphaCutoff, 1e-6f)
        assertEquals(1f, opaqueCmd.a, 1e-6f)

        // AlphaMode.MASK emits in opaque list (depth writes on) with exact glTF alphaCutoff and multiplied alpha.
        val maskCmd = opaqueByMesh["hud-pbr-mask"]!!
        assertEquals(402, maskCmd.glTextureId)
        assertEquals(0.42f, maskCmd.alphaCutoff, 1e-6f)
        assertEquals(0.6f, maskCmd.a, 1e-5f)

        // AlphaMode.MASK with alphaCutoff=0f stays visible even when face alpha is 0 and texture is fully transparent.
        val zeroCutoffCmd = opaqueByMesh["hud-pbr-mask-zero-cutoff"]!!
        assertEquals(401, zeroCutoffCmd.glTextureId)
        assertEquals(0f, zeroCutoffCmd.alphaCutoff, 1e-6f)
        assertEquals(0f, zeroCutoffCmd.a, 1e-6f)

        // AlphaMode.MASK with low alpha (< 0.01f) still above alphaCutoff bypasses blend-only culling.
        val lowAlphaMaskCmd = opaqueByMesh["hud-pbr-mask-low-alpha"]!!
        assertEquals(402, lowAlphaMaskCmd.glTextureId)
        assertEquals(0.005f, lowAlphaMaskCmd.alphaCutoff, 1e-6f)
        assertEquals(0.008f, lowAlphaMaskCmd.a, 1e-6f)

        // AlphaMode.BLEND emits in blended list with multiplied alpha and 0.01f discard threshold.
        assertEquals(listOf("hud-pbr-blend"), plan.blended.map { it.mesh })
        val blendCmd = plan.blended.single()
        assertEquals(403, blendCmd.glTextureId)
        assertEquals(0.01f, blendCmd.alphaCutoff, 1e-6f)
        assertEquals(0.3f, blendCmd.a, 1e-5f)

        // Verify Filament shader selection routes HUD MASK to UNLIT_MASK, HUD BLEND to UNLIT_BLEND, and HUD OPAQUE to UNLIT_OPAQUE.
        val resolvedOpaque = AlphaResolver.resolve(hud = true, pbrAlphaMode = AlphaMode.OPAQUE)
        val resolvedMask = AlphaResolver.resolve(hud = true, pbrAlphaMode = AlphaMode.MASK, pbrAlphaCutoff = 0.42f)
        val resolvedBlend = AlphaResolver.resolve(hud = true, pbrAlphaMode = AlphaMode.BLEND)
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.UNLIT_OPAQUE,
            WorldRenderOptimization.selectFilamentFaceShader(resolvedOpaque, fullbright = false, hud = true),
        )
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.UNLIT_MASK,
            WorldRenderOptimization.selectFilamentFaceShader(resolvedMask, fullbright = false, hud = true),
        )
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.UNLIT_BLEND,
            WorldRenderOptimization.selectFilamentFaceShader(resolvedBlend, fullbright = false, hud = true),
        )
    }

    private val stubHttp = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))
    }

    private fun sampleRgbaTexture(size: Int = 16): TextureData = TextureData(
        width = size,
        height = size,
        hasAlpha = false,
        levels = listOf(ByteArray(size * size * 4) { 0x7F }),
        isFullyTransparent = false,
        isPreviewMip = false,
        targetMaxDimension = size,
        pixelFormat = TexturePixelFormat.RGBA8,
    )

    private fun createResolvedHudProgram(): GlesProgram {
        val program = GlesProgram(
            id = GlesShaderProgramId.HUD,
            handle = 1,
            glslVersionLabel = "300 es",
            maxBones = 0,
        )
        val locations = mapOf(
            "uOrthoProj" to 1,
            "uTex" to 2,
            "uModel" to 3,
            "uTexFlipY" to 4,
            "uColor" to 5,
            "uUvTransform" to 6,
            "uUvRot" to 7,
            "uAlphaCutoff" to 8,
            "uKhrBaseXform" to 9,
            "uKhrBaseRot" to 10,
        )
        program.resolveDrawLocations(
            uniformLookup = { name -> locations[name] ?: -1 },
            attribLookup = { -1 },
        )
        return program
    }

    private class RecordingHudDrawOps : GlesHudDrawOps {
        var clearDepthCount = 0
        override fun clearDepthBuffer() {
            clearDepthCount++
        }
        override fun enableDepthTest() = Unit
        override fun disableCullFace() = Unit
        override fun depthMask(flag: Boolean) = Unit
        override fun enableBlend() = Unit
        override fun disableBlend() = Unit
        override fun blendFuncSrcAlphaOneMinusSrcAlpha() = Unit
        override fun bindTexture2d(glTextureId: Int) = Unit
    }

    private class RecordingUniformUploader : GlesHudUniformUploader {
        var bindTextureCalls = 0
        var bindEmissiveTextureCalls = 0
        var modelMatrixCalls = 0
        var texFlipYCalls = 0
        var emissiveFlipYCalls = 0
        var colorCalls = 0
        var uvTransformCalls = 0
        var uvRotCalls = 0
        var alphaCutoffCalls = 0
        var khrBaseXformCalls = 0
        var khrBaseRotCalls = 0
        var emissiveFactorCalls = 0
        var khrEmissiveXformCalls = 0
        var khrEmissiveRotCalls = 0
        var glowCalls = 0

        var lastEmissiveGlTextureId = -1
        var lastModelLoc = -1
        var lastTexFlipYLoc = -1
        var lastEmissiveFlipYLoc = -1
        var lastColorLoc = -1
        var lastUvTransformLoc = -1
        var lastUvRotLoc = -1
        var lastAlphaCutoffLoc = -1
        var lastKhrBaseXformLoc = -1
        var lastKhrBaseRotLoc = -1
        var lastEmissiveFactorLoc = -1
        var lastKhrEmissiveXformLoc = -1
        var lastKhrEmissiveRotLoc = -1
        var lastGlowLoc = -1

        var lastOffsetU = Float.NaN
        var lastOffsetV = Float.NaN
        var lastUvCos = Float.NaN
        var lastUvSin = Float.NaN
        var lastEmissiveR = Float.NaN
        var lastEmissiveG = Float.NaN
        var lastEmissiveB = Float.NaN
        var lastGlow = Float.NaN

        val totalUniformCalls: Int
            get() = modelMatrixCalls + texFlipYCalls + emissiveFlipYCalls + colorCalls + uvTransformCalls +
                uvRotCalls + alphaCutoffCalls + khrBaseXformCalls + khrBaseRotCalls +
                emissiveFactorCalls + khrEmissiveXformCalls + khrEmissiveRotCalls + glowCalls

        fun resetCounts() {
            bindTextureCalls = 0
            bindEmissiveTextureCalls = 0
            modelMatrixCalls = 0
            texFlipYCalls = 0
            emissiveFlipYCalls = 0
            colorCalls = 0
            uvTransformCalls = 0
            uvRotCalls = 0
            alphaCutoffCalls = 0
            khrBaseXformCalls = 0
            khrBaseRotCalls = 0
            emissiveFactorCalls = 0
            khrEmissiveXformCalls = 0
            khrEmissiveRotCalls = 0
            glowCalls = 0
        }

        override fun bindTexture2d(glTextureId: Int) {
            bindTextureCalls++
        }

        override fun bindEmissiveTexture2d(glTextureId: Int) {
            lastEmissiveGlTextureId = glTextureId
            bindEmissiveTextureCalls++
        }

        override fun uniformModelMatrix(loc: Int, matrix: FloatArray) {
            lastModelLoc = loc
            modelMatrixCalls++
        }

        override fun uniformTexFlipY(loc: Int, value: Float) {
            lastTexFlipYLoc = loc
            texFlipYCalls++
        }

        override fun uniformEmissiveFlipY(loc: Int, value: Float) {
            lastEmissiveFlipYLoc = loc
            emissiveFlipYCalls++
        }

        override fun uniformColor(loc: Int, r: Float, g: Float, b: Float, a: Float) {
            lastColorLoc = loc
            colorCalls++
        }

        override fun uniformUvTransform(loc: Int, repeatU: Float, repeatV: Float, offsetU: Float, offsetV: Float) {
            lastUvTransformLoc = loc
            lastOffsetU = offsetU
            lastOffsetV = offsetV
            uvTransformCalls++
        }

        override fun uniformUvRot(loc: Int, cosVal: Float, sinVal: Float) {
            lastUvRotLoc = loc
            lastUvCos = cosVal
            lastUvSin = sinVal
            uvRotCalls++
        }

        override fun uniformAlphaCutoff(loc: Int, value: Float) {
            lastAlphaCutoffLoc = loc
            alphaCutoffCalls++
        }

        override fun uniformKhrBaseXform(loc: Int, offsetU: Float, offsetV: Float, scaleU: Float, scaleV: Float) {
            lastKhrBaseXformLoc = loc
            khrBaseXformCalls++
        }

        override fun uniformKhrBaseRot(loc: Int, cosVal: Float, sinVal: Float) {
            lastKhrBaseRotLoc = loc
            khrBaseRotCalls++
        }

        override fun uniformEmissiveFactor(loc: Int, r: Float, g: Float, b: Float) {
            lastEmissiveFactorLoc = loc
            lastEmissiveR = r
            lastEmissiveG = g
            lastEmissiveB = b
            emissiveFactorCalls++
        }

        override fun uniformKhrEmissiveXform(loc: Int, offsetU: Float, offsetV: Float, scaleU: Float, scaleV: Float) {
            lastKhrEmissiveXformLoc = loc
            khrEmissiveXformCalls++
        }

        override fun uniformKhrEmissiveRot(loc: Int, cosVal: Float, sinVal: Float) {
            lastKhrEmissiveRotLoc = loc
            khrEmissiveRotCalls++
        }

        override fun uniformGlow(loc: Int, value: Float) {
            lastGlowLoc = loc
            lastGlow = value
            glowCalls++
        }
    }

    private class HudPassHarness(
        val scope: CoroutineScope,
        val pool: SharedRenderResourcePool,
        val session: ViewerSession,
        val textures: GlesTextureCache,
        val materials: MaterialFetcher,
        val ops: RecordingHudDrawOps,
        val uploader: RecordingUniformUploader,
        val drawnMeshes: MutableList<GlesMeshBuffer>,
        val hudPass: GlesHudPass,
        val program: GlesProgram,
    ) {
        fun close() {
            hudPass.destroy()
            pool.shutdown()
            scope.cancel()
        }
    }

    private fun createHudPassHarness(facesPerPrim: Int = 2): HudPassHarness {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val pool = SharedRenderResourcePool()
        val session = ViewerSession(stubHttp, scope)
        val meshes = MeshFetcher(stubHttp, scope, { null })
        val sculpts = SculptFetcher(stubHttp, scope, { null })
        val materials = MaterialFetcher(stubHttp, scope, { null })
        val texFetcher = TextureFetcher(stubHttp, scope, { null })
        val nextGlId = AtomicInteger(100)
        val textures = GlesTextureCache(
            fetcher = texFetcher,
            isEs3 = true,
            sharedPool = pool,
            uploadOverride = { _, data ->
                GlesTexture(
                    glId = nextGlId.getAndIncrement(),
                    hasAlpha = data.hasAlpha,
                    width = data.width,
                    height = data.height,
                    isFullyTransparent = data.isFullyTransparent,
                    isPreviewMip = data.isPreviewMip,
                    targetMaxDimension = data.targetMaxDimension,
                )
            },
            deleteOverride = { _ -> },
            clockNs = { 1_000_000L },
        )
        val ops = RecordingHudDrawOps()
        val uploader = RecordingUniformUploader()
        val drawnMeshes = ArrayList<GlesMeshBuffer>()
        val hudPass = GlesHudPass(
            session = session,
            meshes = meshes,
            sculpts = sculpts,
            textures = textures,
            isEs3 = true,
            sharedPool = pool,
            uploadFacesOverride = { _, _ ->
                List(facesPerPrim) { faceIdx ->
                    GlesMeshBuffer(
                        vbo = 0,
                        ibo = 0,
                        indexCount = 6,
                        indexType = 0,
                        vertexCount = 4,
                        faceIndex = faceIdx,
                        isRigged = false,
                        boundsCenter = Vec3.ZERO,
                        boundsHalfExtents = Vec3(0.5f, 0.5f, 0.5f),
                    )
                }
            },
            materialFetcher = materials,
            drawOps = ops,
            uniformUploader = uploader,
            drawMeshOverride = { _, mesh -> val _ = drawnMeshes.add(mesh) },
        )
        hudPass.setViewport(1080, 1920)
        val program = createResolvedHudProgram()
        return HudPassHarness(scope, pool, session, textures, materials, ops, uploader, drawnMeshes, hudPass, program)
    }

    private fun putHudPrim(
        harness: HudPassHarness,
        localId: Long,
        textureId: UUID,
        attachmentPoint: Int = AttachmentPoint.HUD_TOP_LEFT,
        textureAnim: TextureAnimParams? = null,
        mediaTextureIds: List<UUID> = emptyList(),
        materialIds: List<UUID> = emptyList(),
    ) {
        val obj = SimObject(
            localId = localId,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            position = Vec3.ZERO,
            rotation = Quat.IDENTITY,
            scale = Vec3(0.2f, 0.2f, 0.2f),
            attachmentPoint = attachmentPoint,
            textures = TextureEntry(default = faceApp(textureId), faces = emptyMap()),
            textureAnim = textureAnim,
            mediaTextureIds = mediaTextureIds,
            materialIds = materialIds,
        )
        harness.session.scene.putForTest(obj)
    }

    @Test
    fun steadyStateFramesReuseCachedPlanAndResolvePbrOncePerFace() {
        val harness = createHudPassHarness(facesPerPrim = 2)
        try {
            val tex1 = UUID.randomUUID()
            val tex2 = UUID.randomUUID()
            harness.pool.putTexture(tex1, sampleRgbaTexture())
            harness.pool.putTexture(tex2, sampleRgbaTexture())
            // Pre-warm textures into GL cache so hasPendingHudAssets becomes false on frame 1.
            val _ = harness.textures.get(tex1, highPriority = true)
            val _ = harness.textures.get(tex2, highPriority = true)

            putHudPrim(harness, 101L, tex1, AttachmentPoint.HUD_TOP_LEFT)
            putHudPrim(harness, 102L, tex2, AttachmentPoint.HUD_BOTTOM_RIGHT)
            val visibleIds = listOf(101L, 102L)
            val sv = harness.session.scene.structuralVersion

            // Frame 1: builds plan once and calls resolvePbr exactly once per face (4 faces total).
            val _ = harness.hudPass.syncAndDraw(
                program = harness.program,
                visibleHudIds = visibleIds,
                transformFor = { HudLayoutTransform() },
                elapsedSeconds = 0f,
                structuralVersion = sv,
                hudStateRevision = 1L,
                materialCompletionVersion = 0L,
            )
            assertEquals(1, harness.hudPass.planBuildCount)
            assertEquals(0, harness.hudPass.planReuseCount)
            assertEquals(4, harness.hudPass.resolvePbrCallCount)
            assertEquals(4, harness.drawnMeshes.size)
            assertFalse(harness.hudPass.hasPendingHudAssets)

            // Frames 2..10: static steady state reuses cached plan with zero rebuilds and zero resolvePbr calls.
            for (frame in 2..10) {
                val dirty = harness.hudPass.syncAndDraw(
                    program = harness.program,
                    visibleHudIds = visibleIds,
                    transformFor = { HudLayoutTransform() },
                    elapsedSeconds = frame * 0.016f,
                    structuralVersion = sv,
                    hudStateRevision = 1L,
                    materialCompletionVersion = 0L,
                )
                assertFalse("Steady-state frame must not report snapshotsDirty", dirty)
            }
            assertEquals(1, harness.hudPass.planBuildCount)
            assertEquals(9, harness.hudPass.planReuseCount)
            assertEquals(4, harness.hudPass.resolvePbrCallCount)
            assertEquals(40, harness.drawnMeshes.size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun everyInvalidationTriggerRebuildsCachedPlan() {
        val harness = createHudPassHarness(facesPerPrim = 1)
        try {
            val tex = UUID.randomUUID()
            harness.pool.putTexture(tex, sampleRgbaTexture())
            val _ = harness.textures.get(tex, highPriority = true)
            putHudPrim(harness, 201L, tex)
            val visibleIds = listOf(201L)
            var sv = harness.session.scene.structuralVersion
            var hudRev = 1L
            var matVer = 0L

            fun drawFrame(
                motionBatch: SceneStore.MotionDirtyBatch = SceneStore.MotionDirtyBatch.EMPTY,
                mediaFrameCreated: Boolean = false,
                allowStreamPoll: Boolean = false,
            ) {
                val _ = harness.hudPass.syncAndDraw(
                    program = harness.program,
                    visibleHudIds = visibleIds,
                    transformFor = { HudLayoutTransform() },
                    elapsedSeconds = 0f,
                    structuralVersion = sv,
                    hudStateRevision = hudRev,
                    materialCompletionVersion = matVer,
                    motionBatch = motionBatch,
                    mediaFrameCreated = mediaFrameCreated,
                    allowStreamPoll = allowStreamPoll,
                )
            }

            // Initial build.
            drawFrame()
            assertEquals(1, harness.hudPass.planBuildCount)

            // 1. structuralVersion change.
            sv += 1L
            drawFrame()
            assertEquals(2, harness.hudPass.planBuildCount)

            // 2. hudStateRevision change.
            hudRev += 1L
            drawFrame()
            assertEquals(3, harness.hudPass.planBuildCount)

            // 3. materialCompletionVersion change.
            matVer += 1L
            drawFrame()
            assertEquals(4, harness.hudPass.planBuildCount)

            // 4. Unrelated motion ID does NOT rebuild.
            drawFrame(motionBatch = SceneStore.MotionDirtyBatch(longArrayOf(9999L), overflowed = false))
            assertEquals(4, harness.hudPass.planBuildCount)

            // 5. Matching motion ID rebuilds.
            drawFrame(motionBatch = SceneStore.MotionDirtyBatch(longArrayOf(201L), overflowed = false))
            assertEquals(5, harness.hudPass.planBuildCount)

            // 6. Motion overflow rebuilds.
            drawFrame(motionBatch = SceneStore.MotionDirtyBatch.OVERFLOW)
            assertEquals(6, harness.hudPass.planBuildCount)

            // 7. markTexturesDirty rebuilds.
            harness.hudPass.markTexturesDirty()
            drawFrame()
            assertEquals(7, harness.hudPass.planBuildCount)

            // 8. mediaFrameCreated rebuilds.
            drawFrame(mediaFrameCreated = true)
            assertEquals(8, harness.hudPass.planBuildCount)

            // 9. setViewport with same aspect does NOT rebuild; different aspect DOES rebuild.
            harness.hudPass.setViewport(1080, 1920)
            drawFrame()
            assertEquals(8, harness.hudPass.planBuildCount)
            harness.hudPass.setViewport(1920, 1080)
            drawFrame()
            assertEquals(9, harness.hudPass.planBuildCount)

            // 10. clearMembers invalidates cached plan and forces rebuild.
            harness.hudPass.clearMembers()
            drawFrame()
            assertEquals(10, harness.hudPass.planBuildCount)

            // 11. handleContextLost invalidates cached plan without GL deletes and forces rebuild.
            harness.hudPass.handleContextLost()
            drawFrame()
            assertEquals(11, harness.hudPass.planBuildCount)
        } finally {
            harness.close()
        }
    }

    @Test
    fun hasPendingHudAssetsStaysTrueForPendingTexturesMediaAndMaterials() {
        val harness = createHudPassHarness(facesPerPrim = 1)
        try {
            val missingTex = UUID.randomUUID()
            val missingMedia = UUID.randomUUID()
            val missingMat = UUID.randomUUID()
            val residentTex = UUID.randomUUID()
            harness.pool.putTexture(residentTex, sampleRgbaTexture())
            val _ = harness.textures.get(residentTex, highPriority = true)

            // Case 1: missing regular texture.
            putHudPrim(harness, 301L, missingTex)
            val _ = harness.hudPass.syncAndDraw(
                program = harness.program,
                visibleHudIds = listOf(301L),
                transformFor = { HudLayoutTransform() },
                structuralVersion = 1L,
                hudStateRevision = 1L,
            )
            assertTrue("Missing texture must keep hasPendingHudAssets=true", harness.hudPass.hasPendingHudAssets)

            // allowStreamPoll=false reuses cached plan; allowStreamPoll=true re-polls.
            val _ = harness.hudPass.syncAndDraw(
                program = harness.program,
                visibleHudIds = listOf(301L),
                transformFor = { HudLayoutTransform() },
                structuralVersion = 1L,
                hudStateRevision = 1L,
                allowStreamPoll = false,
            )
            assertEquals(1, harness.hudPass.planBuildCount)
            val _ = harness.hudPass.syncAndDraw(
                program = harness.program,
                visibleHudIds = listOf(301L),
                transformFor = { HudLayoutTransform() },
                structuralVersion = 1L,
                hudStateRevision = 1L,
                allowStreamPoll = true,
            )
            assertEquals(2, harness.hudPass.planBuildCount)

            // Case 2: pending media frame on resident-textured prim.
            putHudPrim(harness, 302L, residentTex, mediaTextureIds = listOf(missingMedia))
            val _ = harness.hudPass.syncAndDraw(
                program = harness.program,
                visibleHudIds = listOf(302L),
                transformFor = { HudLayoutTransform() },
                structuralVersion = 2L,
                hudStateRevision = 2L,
            )
            assertTrue("Missing media texture must keep hasPendingHudAssets=true", harness.hudPass.hasPendingHudAssets)

            // Case 3: pending PBR material on resident-textured prim.
            putHudPrim(harness, 303L, residentTex, materialIds = listOf(missingMat))
            val _ = harness.hudPass.syncAndDraw(
                program = harness.program,
                visibleHudIds = listOf(303L),
                transformFor = { HudLayoutTransform() },
                structuralVersion = 3L,
                hudStateRevision = 3L,
            )
            assertTrue("Missing PBR material must keep hasPendingHudAssets=true", harness.hudPass.hasPendingHudAssets)
        } finally {
            harness.close()
        }
    }

    @Test
    fun activeTextureAnimRefreshesUvsEveryFrameWithoutRebuildingPlan() {
        val harness = createHudPassHarness(facesPerPrim = 1)
        try {
            val tex = UUID.randomUUID()
            harness.pool.putTexture(tex, sampleRgbaTexture())
            val _ = harness.textures.get(tex, highPriority = true)
            val rotateAnim = TextureAnimParams(
                mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.SMOOTH or TextureAnimParams.ROTATE,
                face = TextureAnimParams.ALL_SIDES,
                sizeX = 1,
                sizeY = 1,
                start = 0f,
                length = 1f,
                rate = 1.0f,
            )
            putHudPrim(harness, 401L, tex, textureAnim = rotateAnim)
            val sv = harness.session.scene.structuralVersion

            // Frame 1 builds plan at t = 0.25s.
            val _ = harness.hudPass.syncAndDraw(
                program = harness.program,
                visibleHudIds = listOf(401L),
                transformFor = { HudLayoutTransform() },
                elapsedSeconds = 0.25f,
                structuralVersion = sv,
                hudStateRevision = 1L,
            )
            assertEquals(1, harness.hudPass.planBuildCount)
            assertEquals(0, harness.hudPass.textureAnimRefreshCount)
            val cosAtT1 = harness.uploader.lastUvCos
            val sinAtT1 = harness.uploader.lastUvSin

            // Frame 2 at t = 1.0s reuses cached plan but refreshes animated UVs in place.
            val _ = harness.hudPass.syncAndDraw(
                program = harness.program,
                visibleHudIds = listOf(401L),
                transformFor = { HudLayoutTransform() },
                elapsedSeconds = 1.0f,
                structuralVersion = sv,
                hudStateRevision = 1L,
            )
            assertEquals(1, harness.hudPass.planBuildCount)
            assertEquals(1, harness.hudPass.planReuseCount)
            assertEquals(1, harness.hudPass.textureAnimRefreshCount)
            val expectedAnim = rotateAnim.applyTo(faceApp(tex), 0, 1.0f)
            assertEquals(cos(expectedAnim.rotation), harness.uploader.lastUvCos, 1e-5f)
            assertEquals(sin(expectedAnim.rotation), harness.uploader.lastUvSin, 1e-5f)
            assertTrue(
                "Animated UV rotation must update between frames",
                cosAtT1 != harness.uploader.lastUvCos || sinAtT1 != harness.uploader.lastUvSin,
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun primitiveBlendedComparatorOrdersByOrderIndexThenViewZ() {
        val alphaTex = UUID.randomUUID()
        val plan = GlesHudDrawPlanner.plan(
            candidates = listOf(
                GlesHudFaceCandidate(2, -0.5f, identityMatrix, "order2-zNeg", faceApp(alphaTex, alpha = 0.5f)),
                GlesHudFaceCandidate(0, 0.3f, identityMatrix, "order0-zPos", faceApp(alphaTex, alpha = 0.5f)),
                GlesHudFaceCandidate(1, 0.1f, identityMatrix, "order1-zPos", faceApp(alphaTex, alpha = 0.5f)),
                GlesHudFaceCandidate(0, -0.2f, identityMatrix, "order0-zNeg", faceApp(alphaTex, alpha = 0.5f)),
                GlesHudFaceCandidate(0, 0.0f, identityMatrix, "order0-zZero", faceApp(alphaTex, alpha = 0.5f)),
                GlesHudFaceCandidate(1, -0.4f, identityMatrix, "order1-zNeg", faceApp(alphaTex, alpha = 0.5f)),
            ),
            whiteTextureId = 1,
            resolveTexture = { GlesTexture(glId = 50, hasAlpha = true, width = 32, height = 32) },
        )
        assertEquals(
            listOf(
                "order0-zNeg",
                "order0-zZero",
                "order0-zPos",
                "order1-zNeg",
                "order1-zPos",
                "order2-zNeg",
            ),
            plan.blended.map { it.mesh },
        )
    }

    @Test
    fun drawStateTrackerUsesCachedProgramLocationsDeduplicatesUploadsAndResetsPerPass() {
        val program = createResolvedHudProgram()
        assertEquals(1, program.uOrthoProjLoc)
        assertEquals(2, program.uTexLoc)
        assertEquals(3, program.uModelLoc)
        assertEquals(4, program.uTexFlipYLoc)
        assertEquals(5, program.uColorLoc)
        assertEquals(6, program.uUvTransformLoc)
        assertEquals(7, program.uUvRotLoc)
        assertEquals(8, program.uAlphaCutoffLoc)
        assertEquals(9, program.uKhrBaseXformLoc)
        assertEquals(10, program.uKhrBaseRotLoc)

        val tracker = GlesHudDrawStateTracker()
        val uploader = RecordingUniformUploader()
        val sharedModel = identityMatrix.copyOf()
        val secondModel = identityMatrix.copyOf()

        val cmd1 = GlesHudDrawCommand(
            orderIndex = 0,
            viewZ = 0f,
            modelMatrix = sharedModel,
            mesh = "face-0",
            glTextureId = 42,
            r = 1f,
            g = 1f,
            b = 1f,
            a = 1f,
            repeatU = 1f,
            repeatV = 1f,
            offsetU = 0f,
            offsetV = 0f,
            rotation = 0f,
            alphaCutoff = 0f,
        )
        val cmd2SameState = cmd1.copy(mesh = "face-1")
        val cmd3NewModelAndColor = cmd1.copy(mesh = "face-2", modelMatrix = secondModel, r = 0.5f)

        // First command uploads everything once using cached u*Loc fields.
        tracker.reset()
        tracker.applyCommand(program, cmd1, uploader)
        assertEquals(1, uploader.bindTextureCalls)
        assertEquals(8, uploader.totalUniformCalls)
        assertEquals(3, uploader.lastModelLoc)
        assertEquals(4, uploader.lastTexFlipYLoc)
        assertEquals(5, uploader.lastColorLoc)
        assertEquals(6, uploader.lastUvTransformLoc)
        assertEquals(7, uploader.lastUvRotLoc)
        assertEquals(8, uploader.lastAlphaCutoffLoc)
        assertEquals(9, uploader.lastKhrBaseXformLoc)
        assertEquals(10, uploader.lastKhrBaseRotLoc)

        // Identical second command uploads nothing.
        uploader.resetCounts()
        tracker.applyCommand(program, cmd2SameState, uploader)
        assertEquals(0, uploader.bindTextureCalls)
        assertEquals(0, uploader.totalUniformCalls)

        // Third command changes only modelMatrix and color -> exactly 2 uniform calls, 0 texture binds.
        uploader.resetCounts()
        tracker.applyCommand(program, cmd3NewModelAndColor, uploader)
        assertEquals(0, uploader.bindTextureCalls)
        assertEquals(1, uploader.modelMatrixCalls)
        assertEquals(1, uploader.colorCalls)
        assertEquals(2, uploader.totalUniformCalls)

        // Resetting for a new pass forces full re-upload on the next command.
        uploader.resetCounts()
        tracker.reset()
        tracker.applyCommand(program, cmd3NewModelAndColor, uploader)
        assertEquals(1, uploader.bindTextureCalls)
        assertEquals(8, uploader.totalUniformCalls)
    }

    @Test
    fun cachedHudPlanExecutionUploadsFarFewerUniformsThanUncachedPerFramePlanningOn300Faces600Frames() {
        val faceCount = 300
        val frames = 600
        val texIds = List(10) { UUID.randomUUID() }
        val resolvedTextures = texIds.mapIndexed { idx, id ->
            id to GlesTexture(glId = 200 + idx, hasAlpha = idx % 3 == 0, width = 64, height = 64)
        }.toMap()
        val sharedMatrices = List(50) { identityMatrix.copyOf() }
        val candidates = List(faceCount) { idx ->
            val primIdx = idx / 6
            val texId = texIds[primIdx % texIds.size]
            GlesHudFaceCandidate(
                orderIndex = primIdx % 3,
                viewZ = (primIdx % 10) * 0.01f,
                modelMatrix = sharedMatrices[primIdx],
                mesh = idx,
                appearance = faceApp(texId, alpha = if (idx % 3 == 0) 0.75f else 1f),
                faceIndex = idx % 6,
            )
        }

        val program = createResolvedHudProgram()
        val ops = RecordingHudDrawOps()
        val uncachedUploader = RecordingUniformUploader()
        val cachedUploader = RecordingUniformUploader()
        val tracker = GlesHudDrawStateTracker()

        // Warmup JIT.
        repeat(20) {
            val p = GlesHudDrawPlanner.plan(candidates, whiteTextureId = 1, resolveTexture = resolvedTextures::get)
            GlesHudDrawPlanner.execute(p, ops, onPrepareProgram = { tracker.reset() }) { cmd ->
                tracker.applyCommand(program, cmd, cachedUploader)
            }
        }
        uncachedUploader.resetCounts()
        cachedUploader.resetCounts()

        // Baseline: rebuild plan every frame and upload all uniforms unconditionally.
        repeat(frames) {
            val plan = GlesHudDrawPlanner.plan(candidates, whiteTextureId = 1, resolveTexture = resolvedTextures::get)
            GlesHudDrawPlanner.execute(plan, ops, onPrepareProgram = {}) { cmd ->
                uncachedUploader.uniformModelMatrix(program.uModelLoc, cmd.modelMatrix)
                uncachedUploader.bindTexture2d(cmd.glTextureId)
                uncachedUploader.uniformTexFlipY(program.uTexFlipYLoc, if (cmd.textureFlipY) 1f else 0f)
                uncachedUploader.uniformColor(program.uColorLoc, cmd.r, cmd.g, cmd.b, cmd.a)
                uncachedUploader.uniformUvTransform(program.uUvTransformLoc, cmd.repeatU, cmd.repeatV, cmd.offsetU, cmd.offsetV)
                uncachedUploader.uniformUvRot(program.uUvRotLoc, cos(cmd.rotation), sin(cmd.rotation))
                uncachedUploader.uniformAlphaCutoff(program.uAlphaCutoffLoc, cmd.alphaCutoff)
                uncachedUploader.uniformKhrBaseXform(program.uKhrBaseXformLoc, 0f, 0f, 1f, 1f)
                uncachedUploader.uniformKhrBaseRot(program.uKhrBaseRotLoc, 1f, 0f)
            }
        }
        // Optimized: build plan once, reuse across 600 frames with per-pass uniform deduplication.
        val cachedPlan = GlesHudDrawPlanner.plan(candidates, whiteTextureId = 1, resolveTexture = resolvedTextures::get)
        repeat(frames) {
            GlesHudDrawPlanner.execute(cachedPlan, ops, onPrepareProgram = { tracker.reset() }) { cmd ->
                tracker.applyCommand(program, cmd, cachedUploader)
            }
        }
        // Deterministic proxy for the speedup: deduplicated uniform
        // uploads must be less than half the uncached count. (The old
        // timed 2x-faster assertion was a tight microbenchmark.)
        assertTrue(
            "Deduplicated uniform uploads (${cachedUploader.totalUniformCalls}) must be strictly fewer than uncached (${uncachedUploader.totalUniformCalls})",
            cachedUploader.totalUniformCalls < uncachedUploader.totalUniformCalls / 2,
        )
    }

    @Test
    fun legacyAlphaModesInGlesHudDrawPlannerKeepNoneAndEmissiveOpaqueAndRouteMaskCutoff() {
        val fullyTransparentTexId = UUID.randomUUID()
        val alphaIconTexId = UUID.randomUUID()
        val whiteTextureId = 777

        val legacyNone = LegacyMaterial(diffuseAlphaMode = LegacyAlphaMode.NONE)
        val legacyEmissive = LegacyMaterial(diffuseAlphaMode = LegacyAlphaMode.EMISSIVE)
        val legacyMaskHalf = LegacyMaterial(diffuseAlphaMode = LegacyAlphaMode.MASK, alphaMaskCutoff = 128)
        val legacyMaskZero = LegacyMaterial(diffuseAlphaMode = LegacyAlphaMode.MASK, alphaMaskCutoff = 0)
        val legacyMaskHigh = LegacyMaterial(diffuseAlphaMode = LegacyAlphaMode.MASK, alphaMaskCutoff = 200)
        val legacyBlend = LegacyMaterial(diffuseAlphaMode = LegacyAlphaMode.BLEND)
        val pbrBlend = ResolvedPbr.resolve(null, null).copy(alphaMode = AlphaMode.BLEND)

        val plan = GlesHudDrawPlanner.plan(
            candidates = listOf(
                // Legacy NONE with fully transparent texture stays opaque.
                GlesHudFaceCandidate(
                    orderIndex = 0,
                    viewZ = 0f,
                    modelMatrix = identityMatrix,
                    mesh = "legacy-none-transparent-tex",
                    appearance = faceApp(fullyTransparentTexId, alpha = 1f),
                    legacyMaterial = legacyNone,
                ),
                // Legacy EMISSIVE with fully transparent texture stays opaque.
                GlesHudFaceCandidate(
                    orderIndex = 0,
                    viewZ = 0f,
                    modelMatrix = identityMatrix,
                    mesh = "legacy-emissive-transparent-tex",
                    appearance = faceApp(fullyTransparentTexId, alpha = 1f),
                    legacyMaterial = legacyEmissive,
                ),
                // Legacy MASK routes to opaque pass with normalizedAlphaCutoff.
                GlesHudFaceCandidate(
                    orderIndex = 0,
                    viewZ = 0f,
                    modelMatrix = identityMatrix,
                    mesh = "legacy-mask-half",
                    appearance = faceApp(alphaIconTexId, alpha = 1f),
                    legacyMaterial = legacyMaskHalf,
                ),
                // Legacy MASK with cutoff=0 does not cull even with faceAlpha=0 or fully transparent texture.
                GlesHudFaceCandidate(
                    orderIndex = 0,
                    viewZ = 0f,
                    modelMatrix = identityMatrix,
                    mesh = "legacy-mask-zero",
                    appearance = faceApp(fullyTransparentTexId, alpha = 0f),
                    legacyMaterial = legacyMaskZero,
                ),
                // Legacy MASK with faceAlpha below cutoff is culled.
                GlesHudFaceCandidate(
                    orderIndex = 0,
                    viewZ = 0f,
                    modelMatrix = identityMatrix,
                    mesh = "legacy-mask-culled-by-alpha",
                    appearance = faceApp(alphaIconTexId, alpha = 0.5f),
                    legacyMaterial = legacyMaskHigh,
                ),
                // Legacy BLEND with fully transparent texture is culled.
                GlesHudFaceCandidate(
                    orderIndex = 0,
                    viewZ = 0f,
                    modelMatrix = identityMatrix,
                    mesh = "legacy-blend-culled-by-tex",
                    appearance = faceApp(fullyTransparentTexId, alpha = 1f),
                    legacyMaterial = legacyBlend,
                ),
                // glTF PBR BLEND strictly overrides legacy NONE.
                GlesHudFaceCandidate(
                    orderIndex = 0,
                    viewZ = 0f,
                    modelMatrix = identityMatrix,
                    mesh = "pbr-blend-over-legacy-none",
                    appearance = faceApp(alphaIconTexId, alpha = 1f),
                    pbr = pbrBlend,
                    legacyMaterial = legacyNone,
                ),
                // Invisible click-catcher sentinel stays skipped in GLES draw even with legacy NONE.
                GlesHudFaceCandidate(
                    orderIndex = 0,
                    viewZ = 0f,
                    modelMatrix = identityMatrix,
                    mesh = "invisible-click-catcher-legacy-none",
                    appearance = faceApp(AvatarTextureSlots.IMG_INVISIBLE, alpha = 1f),
                    legacyMaterial = legacyNone,
                ),
            ),
            whiteTextureId = whiteTextureId,
            resolveTexture = { id ->
                when (id) {
                    fullyTransparentTexId -> GlesTexture(
                        glId = 101,
                        hasAlpha = true,
                        width = 32,
                        height = 32,
                        isFullyTransparent = true,
                    )

                    alphaIconTexId -> GlesTexture(
                        glId = 102,
                        hasAlpha = true,
                        width = 32,
                        height = 32,
                        isFullyTransparent = false,
                    )

                    else -> null
                }
            },
        )

        assertEquals(
            listOf(
                "legacy-none-transparent-tex",
                "legacy-emissive-transparent-tex",
                "legacy-mask-half",
                "legacy-mask-zero",
            ),
            plan.opaque.map { it.mesh },
        )
        assertEquals(0f, plan.opaque[0].alphaCutoff, 1e-6f)
        assertEquals(1f, plan.opaque[0].a, 1e-6f)
        assertEquals(0f, plan.opaque[1].alphaCutoff, 1e-6f)
        assertEquals(1f, plan.opaque[1].a, 1e-6f)
        assertEquals(128f / 255f, plan.opaque[2].alphaCutoff, 1e-6f)
        assertEquals(0f, plan.opaque[3].alphaCutoff, 1e-6f)

        assertEquals(listOf("pbr-blend-over-legacy-none"), plan.blended.map { it.mesh })
        assertEquals(0.01f, plan.blended[0].alphaCutoff, 1e-6f)
    }

    @Test
    fun legacyMaterialCompletionVersionRebuildsCachedHudPlanAndTracksPendingLegacyFetch() {
        val harness = createHudPassHarness(facesPerPrim = 1)
        try {
            val tex = UUID.randomUUID()
            harness.pool.putTexture(tex, sampleRgbaTexture())
            val _ = harness.textures.get(tex, highPriority = true)
            putHudPrim(harness, 401L, tex)
            val visibleIds = listOf(401L)
            val sv = harness.session.scene.structuralVersion

            // Initial build at legacyMaterialCompletionVersion = 0.
            val _ = harness.hudPass.syncAndDraw(
                program = harness.program,
                visibleHudIds = visibleIds,
                transformFor = { HudLayoutTransform() },
                elapsedSeconds = 0f,
                structuralVersion = sv,
                hudStateRevision = 1L,
                materialCompletionVersion = 0L,
                legacyMaterialCompletionVersion = 0L,
            )
            assertEquals(1, harness.hudPass.planBuildCount)

            // Steady state reuses cached plan when legacyMaterialCompletionVersion is unchanged.
            val _ = harness.hudPass.syncAndDraw(
                program = harness.program,
                visibleHudIds = visibleIds,
                transformFor = { HudLayoutTransform() },
                elapsedSeconds = 0.016f,
                structuralVersion = sv,
                hudStateRevision = 1L,
                materialCompletionVersion = 0L,
                legacyMaterialCompletionVersion = 0L,
            )
            assertEquals(1, harness.hudPass.planBuildCount)
            assertEquals(1, harness.hudPass.planReuseCount)

            // Advancing legacyMaterialCompletionVersion invalidates cachedPlan and rebuilds immediately.
            val _ = harness.hudPass.syncAndDraw(
                program = harness.program,
                visibleHudIds = visibleIds,
                transformFor = { HudLayoutTransform() },
                elapsedSeconds = 0.032f,
                structuralVersion = sv,
                hudStateRevision = 1L,
                materialCompletionVersion = 0L,
                legacyMaterialCompletionVersion = 1L,
            )
            assertEquals(2, harness.hudPass.planBuildCount)
        } finally {
            harness.close()
        }

        // Verify GlesHudPass marks hasPendingHudAssets = true while a legacy RenderMaterials fetch is in-flight.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val pool = SharedRenderResourcePool()
        val legacyGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val blockingHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                legacyGate.await()
                return HttpResponse(500, ByteArray(0))
            }
        }
        val legacyFetcher = LegacyMaterialFetcher(
            http = blockingHttp,
            scope = scope,
            capability = { "https://sim.example/RenderMaterials" },
            batchDelayMs = 0L,
        )
        val session = ViewerSession(stubHttp, scope)
        val meshes = MeshFetcher(stubHttp, scope, { null })
        val sculpts = SculptFetcher(stubHttp, scope, { null })
        val texFetcher = TextureFetcher(stubHttp, scope, { null })
        val textures = GlesTextureCache(
            fetcher = texFetcher,
            isEs3 = true,
            sharedPool = pool,
            uploadOverride = { _, data ->
                GlesTexture(glId = 555, hasAlpha = data.hasAlpha, width = data.width, height = data.height)
            },
            deleteOverride = { _ -> },
            clockNs = { 1_000_000L },
        )
        val hudPass = GlesHudPass(
            session = session,
            meshes = meshes,
            sculpts = sculpts,
            textures = textures,
            isEs3 = true,
            sharedPool = pool,
            uploadFacesOverride = { _, _ ->
                listOf(
                    GlesMeshBuffer(
                        vbo = 0,
                        ibo = 0,
                        indexCount = 6,
                        indexType = 0,
                        vertexCount = 4,
                        faceIndex = 0,
                        isRigged = false,
                        boundsCenter = Vec3.ZERO,
                        boundsHalfExtents = Vec3(0.5f, 0.5f, 0.5f),
                    ),
                )
            },
            legacyMaterialFetcher = legacyFetcher,
            drawOps = RecordingHudDrawOps(),
            uniformUploader = RecordingUniformUploader(),
            drawMeshOverride = { _, _ -> },
        )
        try {
            hudPass.setViewport(1080, 1920)
            val texId = UUID.randomUUID()
            val legacyMatId = UUID.randomUUID()
            pool.putTexture(texId, sampleRgbaTexture())
            val _ = textures.get(texId, highPriority = true)
            val faceWithLegacy = FaceAppearance(
                textureId = texId,
                color = floatArrayOf(1f, 1f, 1f, 1f),
                repeatU = 1f,
                repeatV = 1f,
                glow = 0f,
                materialId = legacyMatId,
            )
            session.scene.putForTest(
                SimObject(
                    localId = 402L,
                    fullId = UUID.randomUUID(),
                    pcode = PCode.PRIM,
                    position = Vec3.ZERO,
                    rotation = Quat.IDENTITY,
                    scale = Vec3(0.2f, 0.2f, 0.2f),
                    attachmentPoint = AttachmentPoint.HUD_TOP_LEFT,
                    textures = TextureEntry(default = faceWithLegacy, faces = emptyMap()),
                ),
            )
            val program = createResolvedHudProgram()
            val sv = session.scene.structuralVersion

            // While the RenderMaterials fetch is in-flight, hasPendingHudAssets must be true.
            val _ = hudPass.syncAndDraw(
                program = program,
                visibleHudIds = listOf(402L),
                transformFor = { HudLayoutTransform() },
                structuralVersion = sv,
                hudStateRevision = 1L,
            )
            assertTrue("Pending legacy material fetch must set hasPendingHudAssets", hudPass.hasPendingHudAssets)

            // Unblock the fetch so completionVersion advances and inFlight clears.
            val _ = legacyGate.complete(Unit)
            assertTrue(legacyFetcher.completionVersion > 0L)
            assertFalse(legacyFetcher.isPending(legacyMatId))

            val _ = hudPass.syncAndDraw(
                program = program,
                visibleHudIds = listOf(402L),
                transformFor = { HudLayoutTransform() },
                structuralVersion = sv,
                hudStateRevision = 1L,
                legacyMaterialCompletionVersion = legacyFetcher.completionVersion,
            )
            assertEquals(2, hudPass.planBuildCount)
            assertFalse("Completed legacy material fetch must clear hasPendingHudAssets", hudPass.hasPendingHudAssets)
        } finally {
            hudPass.destroy()
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun bomSentinelsAreFilteredInHudPreloadShouldEnqueuePreloadAndPlanAcrossAllElevenChannels() {
        val visibleTexId = UUID.randomUUID()
        val whiteTextureId = 555

        for (channel in AvatarTextureSlots.BOM_CHANNELS) {
            val legacyBomApp = faceApp(channel.sentinelUuid)
            val pbrBomBase = ResolvedPbr.resolve(null, null).copy(
                textures = mapOf(TextureSlot.BASE_COLOR to channel.sentinelUuid),
            )

            assertNull(
                "HUD preloadTextureId must filter legacy ${channel.label} BoM sentinel to null",
                GlesHudDrawPlanner.preloadTextureId(legacyBomApp),
            )
            assertNull(
                "HUD preloadTextureId must filter PBR ${channel.label} BoM sentinel to null",
                GlesHudDrawPlanner.preloadTextureId(faceApp(visibleTexId), pbr = pbrBomBase),
            )
            assertFalse(
                "HUD shouldEnqueuePreload must reject ${channel.label} BoM sentinel",
                GlesHudDrawPlanner.shouldEnqueuePreload(channel.sentinelUuid),
            )
        }

        val resolvedIds = ArrayList<UUID>()
        val candidates = AvatarTextureSlots.BOM_CHANNELS.mapIndexed { idx, channel ->
            GlesHudFaceCandidate(
                orderIndex = idx,
                viewZ = -0.01f * idx,
                modelMatrix = identityMatrix,
                mesh = "hud-bom-${channel.shortLabel}",
                appearance = faceApp(channel.sentinelUuid),
            )
        } + GlesHudFaceCandidate(
            orderIndex = 99,
            viewZ = 0f,
            modelMatrix = identityMatrix,
            mesh = "hud-regular",
            appearance = faceApp(visibleTexId),
        )

        val plan = GlesHudDrawPlanner.plan(
            candidates = candidates,
            whiteTextureId = whiteTextureId,
            resolveTexture = { id ->
                resolvedIds += id
                if (id == visibleTexId) GlesTexture(glId = 77, hasAlpha = false, width = 64, height = 64) else null
            },
        )

        assertEquals(
            "HUD plan must never pass BoM sentinels to resolveTexture",
            listOf(visibleTexId),
            resolvedIds,
        )
        assertEquals(
            "HUD BoM sentinel faces remain visible with whiteTextureId instead of being culled as invisible",
            AvatarTextureSlots.BOM_CHANNELS.size + 1,
            plan.opaque.size,
        )
        assertTrue(plan.blended.isEmpty())
        assertEquals(
            AvatarTextureSlots.BOM_CHANNELS.size,
            plan.opaque.count { it.glTextureId == whiteTextureId },
        )
        assertEquals(1, plan.opaque.count { it.glTextureId == 77 })
    }

    @Test
    fun uploadHudFacesKeysAndCachesPlanarPrimsWithPlanarKeyInSharedPool() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val pool = SharedRenderResourcePool()
        val session = ViewerSession(stubHttp, scope)
        val meshes = MeshFetcher(stubHttp, scope, { null })
        val sculpts = SculptFetcher(stubHttp, scope, { null })
        val materials = MaterialFetcher(stubHttp, scope, { null })
        val texFetcher = TextureFetcher(stubHttp, scope, { null })
        val textures = GlesTextureCache(
            fetcher = texFetcher,
            isEs3 = true,
            sharedPool = pool,
            uploadOverride = { _, data ->
                GlesTexture(glId = 100, hasAlpha = data.hasAlpha, width = data.width, height = data.height)
            },
            deleteOverride = { _ -> },
            clockNs = { 1_000_000L },
        )
        val uploadedPacked = ArrayList<PackedGlesMeshFace>()
        val uploadedStatic = ArrayList<MeshFace>()
        val hudPass = GlesHudPass(
            session = session,
            meshes = meshes,
            sculpts = sculpts,
            textures = textures,
            isEs3 = true,
            sharedPool = pool,
            materialFetcher = materials,
            drawOps = RecordingHudDrawOps(),
            uniformUploader = RecordingUniformUploader(),
            drawMeshOverride = { _, _ -> },
            uploadPackedFace = { packed, _, _ ->
                uploadedPacked += packed
                GlesMeshBuffer(
                    vbo = 0,
                    ibo = 0,
                    indexCount = packed.indexCount,
                    indexType = 0,
                    vertexCount = packed.vertexCount,
                    faceIndex = packed.faceIndex,
                    isRigged = false,
                    boundsCenter = packed.boundsCenter,
                    boundsHalfExtents = packed.boundsHalfExtents,
                )
            },
            uploadStaticFace = { face, _, _ ->
                uploadedStatic += face
                GlesMeshBuffer(
                    vbo = 0,
                    ibo = 0,
                    indexCount = face.indices.size,
                    indexType = 0,
                    vertexCount = face.vertexCount,
                    faceIndex = face.faceIndex,
                    isRigged = false,
                    boundsCenter = Vec3.ZERO,
                    boundsHalfExtents = Vec3(0.5f, 0.5f, 0.5f),
                )
            },
        )
        try {
            hudPass.setViewport(1080, 1920)
            val program = createResolvedHudProgram()
            val texId = UUID.randomUUID()
            pool.putTexture(texId, sampleRgbaTexture())
            val _ = textures.get(texId, highPriority = true)

            val scale = Vec3(0.05f, 0.8f, 0.2f)
            val planarFaceApp = FaceAppearance(
                textureId = texId,
                color = floatArrayOf(1f, 1f, 1f, 1f),
                repeatU = 1f,
                repeatV = 1f,
                glow = 0f,
                texGen = FaceAppearance.TEX_GEN_PLANAR,
            )
            val defaultFaceApp = planarFaceApp.copy(texGen = FaceAppearance.TEX_GEN_DEFAULT)
            val planarObj = SimObject(
                localId = 701L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                position = Vec3.ZERO,
                rotation = Quat.IDENTITY,
                scale = scale,
                params = PrimParams(),
                attachmentPoint = AttachmentPoint.HUD_CENTER,
                textures = TextureEntry(default = planarFaceApp, faces = emptyMap()),
            )
            val defaultObj = planarObj.copy(
                localId = 702L,
                fullId = UUID.randomUUID(),
                textures = TextureEntry(default = defaultFaceApp, faces = emptyMap()),
            )
            session.scene.putForTest(planarObj)
            session.scene.putForTest(defaultObj)

            val planarKey = PlanarUvProjector.cacheKey(planarObj.textures, planarObj.scale)
            assertNotNull("Planar prim must produce a non-null PlanarUvCacheKey", planarKey)
            val sharedPlanarKey = SharedGeometryKey.Prim(planarObj.params, mirrorMask = 0, planarKey = planarKey)
            val sharedDefaultKey = SharedGeometryKey.Prim(defaultObj.params, mirrorMask = 0, planarKey = null)

            // 1. Pool miss while pinned stores and packs planar-projected faces under planarKey (not planarKey = null).
            pool.beginBackendSwapPin()
            val _ = hudPass.syncAndDraw(
                program = program,
                visibleHudIds = listOf(701L),
                transformFor = { HudLayoutTransform() },
                structuralVersion = session.scene.structuralVersion,
                hudStateRevision = 1L,
            )
            val cachedPlanar = pool.getGeometry(sharedPlanarKey)
            assertNotNull("Expected planar HUD prim to be cached under SharedGeometryKey.Prim with planarKey", cachedPlanar)
            assertNotNull("Expected packed GLES faces to be cached under planarKey", cachedPlanar!!.currentGlesPacked())
            assertNull("Planar HUD prim must not populate the planarKey=null entry", pool.getGeometry(sharedDefaultKey))
            assertTrue("Expected packed upload on pinned miss", uploadedPacked.isNotEmpty())
            assertTrue("Expected no unpinned static upload on pinned miss", uploadedStatic.isEmpty())

            val expectedPlanarFaces = PlanarUvProjector.applyIfNeeded(
                PrimVolume.build(planarObj.params).faces,
                planarObj.scale,
                planarObj.textures,
            )
            assertEquals(expectedPlanarFaces.size, cachedPlanar.faces.size)
            for (i in expectedPlanarFaces.indices) {
                for (j in expectedPlanarFaces[i].uvs.indices) {
                    assertEquals(expectedPlanarFaces[i].uvs[j], cachedPlanar.faces[i].uvs[j], 1e-5f)
                }
            }

            // 2. Subsequent sync after clearMembers hits the cached packed planarKey entry without rebuilding.
            uploadedPacked.clear()
            hudPass.clearMembers()
            val hitsBefore = pool.packedHits
            val _ = hudPass.syncAndDraw(
                program = program,
                visibleHudIds = listOf(701L),
                transformFor = { HudLayoutTransform() },
                structuralVersion = session.scene.structuralVersion,
                hudStateRevision = 2L,
            )
            assertEquals(hitsBefore + 1L, pool.packedHits)
            assertEquals(expectedPlanarFaces.size, uploadedPacked.size)

            // 3. Non-planar prim uses planarKey=null and preserves default UVs.
            val _ = hudPass.syncAndDraw(
                program = program,
                visibleHudIds = listOf(702L),
                transformFor = { HudLayoutTransform() },
                structuralVersion = session.scene.structuralVersion,
                hudStateRevision = 3L,
            )
            val cachedDefault = pool.getGeometry(sharedDefaultKey)
            assertNotNull("Non-planar HUD prim must cache under planarKey=null", cachedDefault)
            val rawFaces = PrimVolume.build(defaultObj.params).faces
            assertEquals(rawFaces.size, cachedDefault!!.faces.size)
            for (i in rawFaces.indices) {
                for (j in rawFaces[i].uvs.indices) {
                    assertEquals(rawFaces[i].uvs[j], cachedDefault.faces[i].uvs[j], 1e-5f)
                }
            }
        } finally {
            hudPass.destroy()
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun uploadHudFacesMirrorsNegativeScalePlanarPrimBeforeProjectingMatchingFilament() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val pool = SharedRenderResourcePool()
        val session = ViewerSession(stubHttp, scope)
        val meshes = MeshFetcher(stubHttp, scope, { null })
        val sculpts = SculptFetcher(stubHttp, scope, { null })
        val materials = MaterialFetcher(stubHttp, scope, { null })
        val texFetcher = TextureFetcher(stubHttp, scope, { null })
        val textures = GlesTextureCache(
            fetcher = texFetcher,
            isEs3 = true,
            sharedPool = pool,
            uploadOverride = { _, data ->
                GlesTexture(glId = 101, hasAlpha = data.hasAlpha, width = data.width, height = data.height)
            },
            deleteOverride = { _ -> },
            clockNs = { 1_000_000L },
        )
        val uploadedFaces = ArrayList<MeshFace>()
        val hudPass = GlesHudPass(
            session = session,
            meshes = meshes,
            sculpts = sculpts,
            textures = textures,
            isEs3 = true,
            sharedPool = pool,
            materialFetcher = materials,
            drawOps = RecordingHudDrawOps(),
            uniformUploader = RecordingUniformUploader(),
            drawMeshOverride = { _, _ -> },
            uploadStaticFace = { face, _, _ ->
                uploadedFaces += face
                GlesMeshBuffer(
                    vbo = 0,
                    ibo = 0,
                    indexCount = face.indices.size,
                    indexType = 0,
                    vertexCount = face.vertexCount,
                    faceIndex = face.faceIndex,
                    isRigged = false,
                    boundsCenter = Vec3.ZERO,
                    boundsHalfExtents = Vec3(0.5f, 0.5f, 0.5f),
                )
            },
        )
        try {
            hudPass.setViewport(1080, 1920)
            val program = createResolvedHudProgram()
            val texId = UUID.randomUUID()
            pool.putTexture(texId, sampleRgbaTexture())
            val _ = textures.get(texId, highPriority = true)

            val mirroredScale = Vec3(-0.05f, 0.8f, 0.2f)
            val mask = Geometry.mirrorMask(mirroredScale.x, mirroredScale.y, mirroredScale.z)
            assertEquals(1, mask)

            val planarFaceApp = FaceAppearance(
                textureId = texId,
                color = floatArrayOf(1f, 1f, 1f, 1f),
                repeatU = 1f,
                repeatV = 1f,
                glow = 0f,
                texGen = FaceAppearance.TEX_GEN_PLANAR,
            )
            val mirroredPlanarObj = SimObject(
                localId = 710L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                position = Vec3.ZERO,
                rotation = Quat.IDENTITY,
                scale = mirroredScale,
                params = PrimParams(),
                attachmentPoint = AttachmentPoint.HUD_CENTER,
                textures = TextureEntry(default = planarFaceApp, faces = emptyMap()),
            )
            session.scene.putForTest(mirroredPlanarObj)

            val _ = hudPass.syncAndDraw(
                program = program,
                visibleHudIds = listOf(710L),
                transformFor = { HudLayoutTransform() },
                structuralVersion = session.scene.structuralVersion,
                hudStateRevision = 1L,
            )

            // Filament / 3D GLES order: mirror raw prim faces first, then apply PlanarUvProjector.
            val rawFaces = PrimVolume.build(mirroredPlanarObj.params).faces
            val expectedFilamentFaces = PlanarUvProjector.applyIfNeeded(
                rawFaces.map { Geometry.mirrorFace(it, mask) },
                mirroredPlanarObj.scale,
                mirroredPlanarObj.textures,
            )
            // Wrong order: project before mirroring.
            val wrongOrderFaces = PlanarUvProjector.applyIfNeeded(
                rawFaces,
                mirroredPlanarObj.scale,
                mirroredPlanarObj.textures,
            ).map { Geometry.mirrorFace(it, mask) }

            assertEquals(expectedFilamentFaces.size, uploadedFaces.size)
            var anyDiffFromWrongOrder = false
            for (i in expectedFilamentFaces.indices) {
                val expected = expectedFilamentFaces[i]
                val actual = uploadedFaces[i]
                val wrong = wrongOrderFaces[i]
                assertEquals(expected.faceIndex, actual.faceIndex)
                assertEquals(expected.positions.size, actual.positions.size)
                for (j in expected.positions.indices) {
                    assertEquals(expected.positions[j], actual.positions[j], 1e-5f)
                    assertEquals(expected.normals[j], actual.normals[j], 1e-5f)
                }
                assertEquals(expected.indices.size, actual.indices.size)
                for (j in expected.indices.indices) {
                    assertEquals(expected.indices[j], actual.indices[j])
                }
                assertEquals(expected.uvs.size, actual.uvs.size)
                for (j in expected.uvs.indices) {
                    assertEquals(expected.uvs[j], actual.uvs[j], 1e-5f)
                    if (kotlin.math.abs(expected.uvs[j] - wrong.uvs[j]) > 1e-3f) {
                        anyDiffFromWrongOrder = true
                    }
                }
            }
            assertTrue(
                "Mirrored planar prim UVs must differ from project-before-mirror order",
                anyDiffFromWrongOrder,
            )
        } finally {
            hudPass.destroy()
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun plannerPreloadsEmissiveTexturePopulatesEmissiveAndGlowAndSkipsInvisibleSentinels() {
        val baseTexId = UUID.randomUUID()
        val emissiveTexId = UUID.randomUUID()
        val emissiveKhr = TextureTransform(offsetU = 0.25f, offsetV = 0.5f, scaleU = 0.5f, scaleV = 0.5f, rotation = 0.5f)
        val pbrWithEmissive = ResolvedPbr.resolve(null, null).copy(
            emissive = floatArrayOf(0.8f, 0.4f, 0.2f),
            textures = mapOf(TextureSlot.EMISSIVE to emissiveTexId),
            transforms = mapOf(TextureSlot.EMISSIVE to emissiveKhr),
        )
        val pbrWithInvisibleEmissive = ResolvedPbr.resolve(null, null).copy(
            emissive = floatArrayOf(0.5f, 0.5f, 0.5f),
            textures = mapOf(TextureSlot.EMISSIVE to AvatarTextureSlots.IMG_INVISIBLE),
            transforms = mapOf(TextureSlot.EMISSIVE to emissiveKhr),
        )

        assertEquals(emissiveTexId, GlesHudDrawPlanner.preloadEmissiveTextureId(pbrWithEmissive))
        assertNull(GlesHudDrawPlanner.preloadEmissiveTextureId(pbrWithInvisibleEmissive))
        assertNull(GlesHudDrawPlanner.preloadEmissiveTextureId(null))

        val resolvedIds = ArrayList<UUID>()
        val whiteTextureId = 999
        val glowingApp = FaceAppearance(
            textureId = baseTexId,
            color = floatArrayOf(0.2f, 0.2f, 0.2f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0.35f,
        )
        val plan = GlesHudDrawPlanner.plan(
            candidates = listOf(
                GlesHudFaceCandidate(0, 0f, identityMatrix, "pbr-emissive-button", glowingApp, pbr = pbrWithEmissive),
                GlesHudFaceCandidate(0, 0.01f, identityMatrix, "invisible-emissive-sentinel", glowingApp, pbr = pbrWithInvisibleEmissive),
            ),
            whiteTextureId = whiteTextureId,
            resolveTexture = { id ->
                resolvedIds += id
                when (id) {
                    baseTexId -> GlesTexture(glId = 10, hasAlpha = false, width = 64, height = 64, isTopDown = false)
                    emissiveTexId -> GlesTexture(glId = 20, hasAlpha = false, width = 64, height = 64, isTopDown = true)
                    else -> null
                }
            },
        )

        // Invisible emissive sentinel must never be resolved.
        assertFalse(AvatarTextureSlots.IMG_INVISIBLE in resolvedIds)
        assertTrue(emissiveTexId in resolvedIds)
        assertEquals(2, plan.opaque.size)

        val emissiveCmd = plan.opaque[0]
        assertEquals(20, emissiveCmd.emissiveGlTextureId)
        assertTrue(emissiveCmd.emissiveFlipY)
        assertEquals(0.8f, emissiveCmd.emissiveR, 1e-6f)
        assertEquals(0.4f, emissiveCmd.emissiveG, 1e-6f)
        assertEquals(0.2f, emissiveCmd.emissiveB, 1e-6f)
        assertEquals(emissiveKhr, emissiveCmd.khrEmissive)
        assertEquals(cos(0.5f), emissiveCmd.khrEmissiveCos, 1e-6f)
        assertEquals(sin(0.5f), emissiveCmd.khrEmissiveSin, 1e-6f)
        assertEquals(0.35f, emissiveCmd.glow, 1e-6f)

        val sentinelCmd = plan.opaque[1]
        assertEquals(whiteTextureId, sentinelCmd.emissiveGlTextureId)
        assertFalse(sentinelCmd.emissiveFlipY)
        assertNull(sentinelCmd.khrEmissive)
        assertEquals(0.5f, sentinelCmd.emissiveR, 1e-6f)
        assertEquals(0.35f, sentinelCmd.glow, 1e-6f)
    }

    @Test
    fun stateTrackerDeduplicatesEmissiveAndGlowUniformUploads() {
        val program = GlesProgram(
            id = GlesShaderProgramId.HUD,
            handle = 1,
            glslVersionLabel = "300 es",
            maxBones = 0,
        )
        val locations = mapOf(
            "uOrthoProj" to 1,
            "uTex" to 2,
            "uModel" to 3,
            "uTexFlipY" to 4,
            "uColor" to 5,
            "uUvTransform" to 6,
            "uUvRot" to 7,
            "uAlphaCutoff" to 8,
            "uKhrBaseXform" to 9,
            "uKhrBaseRot" to 10,
            "uPbrMapFlipY" to 12,
            "uEmissiveFactor" to 13,
            "uKhrEmissiveXform" to 14,
            "uKhrEmissiveRot" to 15,
            "uGlow" to 16,
        )
        program.resolveDrawLocations(
            uniformLookup = { name -> locations[name] ?: -1 },
            attribLookup = { -1 },
        )
        assertEquals(12, program.uPbrMapFlipYLoc)
        assertEquals(13, program.uEmissiveFactorLoc)
        assertEquals(14, program.uKhrEmissiveXformLoc)
        assertEquals(15, program.uKhrEmissiveRotLoc)
        assertEquals(16, program.uGlowLoc)

        val tracker = GlesHudDrawStateTracker()
        val uploader = RecordingUniformUploader()
        val cmd1 = GlesHudDrawCommand(
            orderIndex = 0,
            viewZ = 0f,
            modelMatrix = identityMatrix,
            mesh = "glow-button-0",
            glTextureId = 42,
            r = 1f,
            g = 1f,
            b = 1f,
            a = 1f,
            repeatU = 1f,
            repeatV = 1f,
            offsetU = 0f,
            offsetV = 0f,
            rotation = 0f,
            alphaCutoff = 0f,
            emissiveGlTextureId = 77,
            emissiveFlipY = true,
            emissiveR = 0.9f,
            emissiveG = 0.2f,
            emissiveB = 0.1f,
            khrEmissive = TextureTransform(offsetU = 0.1f, offsetV = 0.2f, scaleU = 0.5f, scaleV = 0.5f, rotation = 0.3f),
            glow = 0.25f,
        )

        tracker.reset()
        tracker.applyCommand(program, cmd1, uploader)
        assertEquals(1, uploader.bindEmissiveTextureCalls)
        assertEquals(77, uploader.lastEmissiveGlTextureId)
        assertEquals(1, uploader.emissiveFlipYCalls)
        assertEquals(1, uploader.emissiveFactorCalls)
        assertEquals(1, uploader.khrEmissiveXformCalls)
        assertEquals(1, uploader.khrEmissiveRotCalls)
        assertEquals(1, uploader.glowCalls)
        assertEquals(12, uploader.lastEmissiveFlipYLoc)
        assertEquals(13, uploader.lastEmissiveFactorLoc)
        assertEquals(14, uploader.lastKhrEmissiveXformLoc)
        assertEquals(15, uploader.lastKhrEmissiveRotLoc)
        assertEquals(16, uploader.lastGlowLoc)

        // Identical command uploads nothing.
        uploader.resetCounts()
        tracker.applyCommand(program, cmd1.copy(mesh = "glow-button-1"), uploader)
        assertEquals(0, uploader.bindEmissiveTextureCalls)
        assertEquals(0, uploader.totalUniformCalls)

        // Changing only emissive texture, emissive factor, and glow uploads only those deltas.
        uploader.resetCounts()
        tracker.applyCommand(
            program,
            cmd1.copy(mesh = "glow-button-2", emissiveGlTextureId = 88, emissiveG = 0.7f, glow = 0.6f),
            uploader,
        )
        assertEquals(1, uploader.bindEmissiveTextureCalls)
        assertEquals(88, uploader.lastEmissiveGlTextureId)
        assertEquals(1, uploader.emissiveFactorCalls)
        assertEquals(1, uploader.glowCalls)
        assertEquals(0, uploader.emissiveFlipYCalls)
        assertEquals(0, uploader.khrEmissiveXformCalls)
        assertEquals(0, uploader.khrEmissiveRotCalls)
        assertEquals(2, uploader.totalUniformCalls)
    }

    @Test
    fun hudShaderDeclaresEmissiveAndGlowUniformsInBothEs3AndEs2() {
        val required = GlesShaderCatalogTestFixtures.requiredUniforms(GlesShaderProgramId.HUD)
        for (uniform in listOf("uEmissiveMap", "uPbrMapFlipY", "uEmissiveFactor", "uKhrEmissiveXform", "uKhrEmissiveRot", "uGlow")) {
            assertTrue("HUD requiredUniforms must include $uniform", uniform in required)
        }
        for (useEs3 in listOf(true, false)) {
            val label = if (useEs3) "ES3" else "ES2"
            val pair = GlesShaderCatalog.shaderPair(GlesShaderProgramId.HUD, useEs3 = useEs3)
            val fs = pair.fragmentSource
            assertTrue("$label HUD shader must declare uEmissiveMap", "uniform sampler2D uEmissiveMap;" in fs)
            assertTrue("$label HUD shader must declare uPbrMapFlipY", "uniform vec4 uPbrMapFlipY;" in fs)
            assertTrue("$label HUD shader must declare uEmissiveFactor", "uniform vec3 uEmissiveFactor;" in fs)
            assertTrue("$label HUD shader must declare uKhrEmissiveXform", "uniform vec4 uKhrEmissiveXform;" in fs)
            assertTrue("$label HUD shader must declare uKhrEmissiveRot", "uniform vec2 uKhrEmissiveRot;" in fs)
            assertTrue("$label HUD shader must declare uGlow", "uniform float uGlow;" in fs)
            assertTrue("$label HUD shader must add linear glow and emissive before linearToSrgb", "baseLinear + baseLinear * uGlow + emissiveLinear" in fs)
            assertTrue("$label HUD shader must convert back via linearToSrgb", "linearToSrgb(finalLinear)" in fs)
        }
    }
}
