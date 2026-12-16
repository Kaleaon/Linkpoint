package app.linkpoint.viewer.world

import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.AlphaResolver
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.TextureAnimParams
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.viewer.world.gles.GlesHudDrawOps
import app.linkpoint.viewer.world.gles.GlesHudDrawPlanner
import app.linkpoint.viewer.world.gles.GlesHudFaceCandidate
import app.linkpoint.viewer.world.gles.GlesTexture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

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

        // Preload precedence: media > PBR BASE_COLOR > face texture; invisible PBR sentinels skipped.
        assertEquals(pbrTexId, GlesHudDrawPlanner.preloadTextureId(faceApp, pbr = pbrWithBaseTex))
        assertEquals(mediaTexId, GlesHudDrawPlanner.preloadTextureId(faceApp, mediaTextureId = mediaTexId, pbr = pbrWithBaseTex))
        assertEquals(faceTexId, GlesHudDrawPlanner.preloadTextureId(faceApp, pbr = pbrWithoutBaseTex))
        assertNull(GlesHudDrawPlanner.preloadTextureId(faceApp, pbr = pbrInvisibleBase))
        assertNull(GlesHudDrawPlanner.preloadTextureId(faceApp, pbr = pbrTransparentBase))

        val plan = GlesHudDrawPlanner.plan(
            candidates = listOf(
                GlesHudFaceCandidate(0, 0f, identityMatrix, "pbr-base-tex", faceApp, pbr = pbrWithBaseTex),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "pbr-no-base-tex", faceApp, pbr = pbrWithoutBaseTex),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "pbr-identity", faceApp, pbr = pbrIdentityBase),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "legacy-no-pbr", faceApp, pbr = null),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "pbr-invisible", faceApp, pbr = pbrInvisibleBase),
                GlesHudFaceCandidate(0, 0f, identityMatrix, "pbr-transparent", faceApp, pbr = pbrTransparentBase),
            ),
            whiteTextureId = 999,
            resolveTexture = { id ->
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
        assertEquals(setOf("pbr-base-tex", "pbr-no-base-tex", "pbr-identity", "legacy-no-pbr"), byMesh.keys)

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
}
