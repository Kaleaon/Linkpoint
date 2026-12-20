package app.linkpoint.viewer.world

import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.LegacyMaterial
import app.linkpoint.core.scene.LegacySurfaceMaterial
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PlanarUvProjector
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.computeGlesObjectSignature
import app.linkpoint.viewer.world.gles.resolveGlesFaceMaterial
import app.linkpoint.viewer.world.shared.SharedGeometryKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Behavioral unit tests for shared planar UV cache invalidation and legacy `FaceAppearance`
 * shininess/bumpiness fallback resolution across Filament and OpenGL ES.
 */
class LegacySurfaceAndPlanarCacheTest {
    private fun face(
        texGen: Int = FaceAppearance.TEX_GEN_DEFAULT,
        shininess: Int = 0,
        bumpiness: Int = 0,
        fullbright: Boolean = false,
    ) = FaceAppearance(
        textureId = FaceAppearance.NULL_ID,
        color = floatArrayOf(1f, 1f, 1f, 1f),
        repeatU = 1f,
        repeatV = 1f,
        glow = 0f,
        fullbright = fullbright,
        bumpiness = bumpiness,
        shininess = shininess,
        texGen = texGen,
    )

    private fun primObj(
        scale: Vec3 = Vec3(1f, 1f, 1f),
        textures: TextureEntry? = null,
    ) = SimObject(
        localId = 42L,
        fullId = UUID(0L, 42L),
        parentId = 0L,
        pcode = PCode.PRIM,
        position = Vec3(128f, 128f, 24f),
        rotation = Quat(0f, 0f, 0f, 1f),
        scale = scale,
        params = PrimParams(),
        textures = textures,
    )

    @Test
    fun filamentResolveEffectiveFacePbrEnforcesStrictPrecedence() {
        val gltfPbr = ResolvedPbr.resolve(null, null).copy(metallic = 0.7f, roughness = 0.25f)
        val renderMat = LegacyMaterial(specExp = 128, envIntensity = 64)

        // 1. glTF 2.0 PBR wins over RenderMaterials and FaceAppearance shininess.
        val resolvedGltf = resolveEffectiveFacePbr(
            pbr = gltfPbr,
            legacyMaterial = renderMat,
            shininess = LegacySurfaceMaterial.SHININESS_HIGH,
        )
        assertSame(gltfPbr, resolvedGltf)

        // 2. RenderMaterials wins over FaceAppearance shininess.
        val resolvedRenderMat = resolveEffectiveFacePbr(
            pbr = null,
            legacyMaterial = renderMat,
            shininess = LegacySurfaceMaterial.SHININESS_HIGH,
        )
        assertEquals(renderMat.toDielectricPbr().roughness, resolvedRenderMat.roughness, 1e-6f)
        assertEquals(0f, resolvedRenderMat.metallic, 1e-6f)

        // 3. FaceAppearance shininess (LOW/MEDIUM/HIGH) applies only when no glTF PBR or RenderMaterials is bound.
        val resolvedNone = resolveEffectiveFacePbr(pbr = null, legacyMaterial = null, shininess = LegacySurfaceMaterial.SHININESS_NONE)
        val resolvedLow = resolveEffectiveFacePbr(pbr = null, legacyMaterial = null, shininess = LegacySurfaceMaterial.SHININESS_LOW)
        val resolvedMed = resolveEffectiveFacePbr(pbr = null, legacyMaterial = null, shininess = LegacySurfaceMaterial.SHININESS_MEDIUM)
        val resolvedHigh = resolveEffectiveFacePbr(pbr = null, legacyMaterial = null, shininess = LegacySurfaceMaterial.SHININESS_HIGH)
        assertEquals(LitMaterial.LEGACY_PRIM_PBR.roughness, resolvedNone.roughness, 1e-6f)
        assertEquals(LegacySurfaceMaterial.ROUGHNESS_LOW, resolvedLow.roughness, 1e-6f)
        assertEquals(LegacySurfaceMaterial.ROUGHNESS_MEDIUM, resolvedMed.roughness, 1e-6f)
        assertEquals(LegacySurfaceMaterial.ROUGHNESS_HIGH, resolvedHigh.roughness, 1e-6f)
        assertEquals(0f, resolvedHigh.metallic, 1e-6f)

        // 4. HUD faces ignore legacy shininess and stay on LEGACY_PRIM_PBR.
        val resolvedHud = resolveEffectiveFacePbr(
            pbr = null,
            legacyMaterial = null,
            hud = true,
            shininess = LegacySurfaceMaterial.SHININESS_HIGH,
        )
        assertSame(LitMaterial.LEGACY_PRIM_PBR, resolvedHud)
    }

    @Test
    fun legacyBumpinessPrecedenceRespectsGltfPbrRenderMaterialsAndHud() {
        val gltfPbr = ResolvedPbr.resolve(null, null)
        val renderMat = LegacyMaterial()

        assertEquals(
            LegacySurfaceMaterial.BUMP_NONE,
            resolveEffectiveLegacyBumpiness(gltfPbr, null, LegacySurfaceMaterial.BUMP_BRICKS, hud = false),
        )
        assertEquals(
            LegacySurfaceMaterial.BUMP_NONE,
            resolveEffectiveLegacyBumpiness(null, renderMat, LegacySurfaceMaterial.BUMP_BRICKS, hud = false),
        )
        assertEquals(
            LegacySurfaceMaterial.BUMP_NONE,
            resolveEffectiveLegacyBumpiness(null, null, LegacySurfaceMaterial.BUMP_BRICKS, hud = true),
        )
        assertEquals(
            LegacySurfaceMaterial.BUMP_BRICKS,
            resolveEffectiveLegacyBumpiness(null, null, LegacySurfaceMaterial.BUMP_BRICKS, hud = false),
        )
        assertEquals(
            LegacySurfaceMaterial.BUMP_BRIGHTNESS,
            resolveEffectiveLegacyBumpiness(null, null, LegacySurfaceMaterial.BUMP_BRIGHTNESS, hud = false),
        )
        assertEquals(
            LegacySurfaceMaterial.BUMP_DARKNESS,
            resolveEffectiveLegacyBumpiness(null, null, LegacySurfaceMaterial.BUMP_DARKNESS, hud = false),
        )
    }

    @Test
    fun glesResolveFaceMaterialEnforcesPrecedenceAndJellyExclusion() {
        val gltfPbr = ResolvedPbr.resolve(null, null).copy(metallic = 0.6f, roughness = 0.2f)
        val renderMat = LegacyMaterial(specExp = 100)

        // Plain face (shininess=0, bumpiness=0) stays on non-PBR path (zero regression).
        val plain = resolveGlesFaceMaterial(pbr = null, legacyMaterial = null, isJelly = false)
        assertFalse(plain.isPbr)
        assertNull(plain.effectivePbr)

        // Legacy shininess routes through dielectric PBR with bounded roughness.
        val shinyHigh = resolveGlesFaceMaterial(
            pbr = null,
            legacyMaterial = null,
            isJelly = false,
            shininess = LegacySurfaceMaterial.SHININESS_HIGH,
            bumpiness = LegacySurfaceMaterial.BUMP_NONE,
        )
        assertTrue(shinyHigh.isPbr)
        assertEquals(0f, shinyHigh.metallic, 1e-6f)
        assertEquals(LegacySurfaceMaterial.ROUGHNESS_HIGH, shinyHigh.roughness, 1e-6f)
        assertFalse(shinyHigh.legacySpecularMode)
        assertFalse(shinyHigh.legacyNormalUv)

        // Legacy bumpiness alone also routes through dielectric PBR with default matte roughness.
        val bumpyOnly = resolveGlesFaceMaterial(
            pbr = null,
            legacyMaterial = null,
            isJelly = false,
            shininess = LegacySurfaceMaterial.SHININESS_NONE,
            bumpiness = LegacySurfaceMaterial.BUMP_WOODGRAIN,
        )
        assertTrue(bumpyOnly.isPbr)
        assertEquals(0f, bumpyOnly.metallic, 1e-6f)
        assertEquals(LegacySurfaceMaterial.ROUGHNESS_NONE, bumpyOnly.roughness, 1e-6f)

        // RenderMaterials overrides FaceAppearance shininess & bumpiness.
        val withRenderMat = resolveGlesFaceMaterial(
            pbr = null,
            legacyMaterial = renderMat,
            isJelly = false,
            shininess = LegacySurfaceMaterial.SHININESS_HIGH,
            bumpiness = LegacySurfaceMaterial.BUMP_BRICKS,
        )
        assertTrue(withRenderMat.legacySpecularMode)
        assertEquals(renderMat.toDielectricPbr().roughness, withRenderMat.roughness, 1e-6f)

        // glTF PBR overrides both RenderMaterials and FaceAppearance shininess & bumpiness.
        val withGltf = resolveGlesFaceMaterial(
            pbr = gltfPbr,
            legacyMaterial = renderMat,
            isJelly = false,
            shininess = LegacySurfaceMaterial.SHININESS_HIGH,
            bumpiness = LegacySurfaceMaterial.BUMP_BRICKS,
        )
        assertEquals(0.6f, withGltf.metallic, 1e-6f)
        assertEquals(0.2f, withGltf.roughness, 1e-6f)
        assertFalse(withGltf.legacySpecularMode)

        // ARC JellyDoll suppresses all PBR and legacy shininess/bumpiness.
        val jelly = resolveGlesFaceMaterial(
            pbr = null,
            legacyMaterial = null,
            isJelly = true,
            shininess = LegacySurfaceMaterial.SHININESS_HIGH,
            bumpiness = LegacySurfaceMaterial.BUMP_BRICKS,
        )
        assertFalse(jelly.isPbr)
        assertNull(jelly.effectivePbr)

        // When pbrMaterialsEnabled is false, legacy shininess and bumpiness stay on the non-PBR path.
        val shinyPbrOff = resolveGlesFaceMaterial(
            pbr = null,
            legacyMaterial = null,
            isJelly = false,
            shininess = LegacySurfaceMaterial.SHININESS_HIGH,
            bumpiness = LegacySurfaceMaterial.BUMP_NONE,
            pbrMaterialsEnabled = false,
        )
        assertFalse(shinyPbrOff.isPbr)
        assertNull(shinyPbrOff.effectivePbr)

        val bumpyPbrOff = resolveGlesFaceMaterial(
            pbr = null,
            legacyMaterial = null,
            isJelly = false,
            shininess = LegacySurfaceMaterial.SHININESS_NONE,
            bumpiness = LegacySurfaceMaterial.BUMP_WOODGRAIN,
            pbrMaterialsEnabled = false,
        )
        assertFalse(bumpyPbrOff.isPbr)
        assertNull(bumpyPbrOff.effectivePbr)

        val shinyAndBumpyPbrOff = resolveGlesFaceMaterial(
            pbr = null,
            legacyMaterial = null,
            isJelly = false,
            shininess = LegacySurfaceMaterial.SHININESS_HIGH,
            bumpiness = LegacySurfaceMaterial.BUMP_BRICKS,
            pbrMaterialsEnabled = false,
        )
        assertFalse(shinyAndBumpyPbrOff.isPbr)
        assertNull(shinyAndBumpyPbrOff.effectivePbr)

        // Explicit pbrMaterialsEnabled = true keeps legacy shininess/bumpiness on the dielectric PBR path.
        val shinyPbrOn = resolveGlesFaceMaterial(
            pbr = null,
            legacyMaterial = null,
            isJelly = false,
            shininess = LegacySurfaceMaterial.SHININESS_HIGH,
            bumpiness = LegacySurfaceMaterial.BUMP_BRICKS,
            pbrMaterialsEnabled = true,
        )
        assertTrue(shinyPbrOn.isPbr)
        assertEquals(0f, shinyPbrOn.metallic, 1e-6f)
        assertEquals(LegacySurfaceMaterial.ROUGHNESS_HIGH, shinyPbrOn.roughness, 1e-6f)

        // RenderMaterials precedence remains unchanged even when pbrMaterialsEnabled is false.
        val renderMatPbrOff = resolveGlesFaceMaterial(
            pbr = null,
            legacyMaterial = renderMat,
            isJelly = false,
            shininess = LegacySurfaceMaterial.SHININESS_HIGH,
            bumpiness = LegacySurfaceMaterial.BUMP_BRICKS,
            pbrMaterialsEnabled = false,
        )
        assertTrue(renderMatPbrOff.isPbr)
        assertTrue(renderMatPbrOff.legacySpecularMode)
        assertEquals(renderMat.toDielectricPbr().roughness, renderMatPbrOff.roughness, 1e-6f)
    }

    @Test
    fun materialCacheKeysAndDrawItemsIncludeTexGenShininessAndBumpiness() {
        val baseFace = face()
        val planarFace = face(texGen = FaceAppearance.TEX_GEN_PLANAR)
        val shinyFace = face(shininess = LegacySurfaceMaterial.SHININESS_MEDIUM)
        val bumpyFace = face(bumpiness = LegacySurfaceMaterial.BUMP_STONETILE)
        val fullbrightPlanarFace = face(texGen = FaceAppearance.TEX_GEN_PLANAR, fullbright = true)

        // Fullbright planar face stays unlit while encoding texGen in UnlitMaterialKey.
        assertFalse(LitMaterial.shouldUseLit(fullbrightPlanarFace, blend = false))
        val unlitDefault = UnlitMaterialKey.of(face(fullbright = true), textureNative = 1L, blend = false)
        val unlitPlanar = UnlitMaterialKey.of(fullbrightPlanarFace, textureNative = 1L, blend = false)
        assertNotEquals(unlitDefault, unlitPlanar)
        assertEquals(FaceAppearance.TEX_GEN_PLANAR, unlitPlanar.texGen)

        // LitMaterialKey invalidates on texGen, shininess, and bumpiness.
        val id = TextureTransform()
        val litBase = LitMaterialKey.ofOpaque(baseFace, 1L, LitMaterial.LEGACY_PRIM_PBR, id, 0L, id, 0L, id, 0L, id)
        val litPlanar = LitMaterialKey.ofOpaque(planarFace, 1L, LitMaterial.LEGACY_PRIM_PBR, id, 0L, id, 0L, id, 0L, id)
        val litShiny = LitMaterialKey.ofOpaque(shinyFace, 1L, LitMaterial.LEGACY_PRIM_PBR, id, 0L, id, 0L, id, 0L, id)
        val litBumpy = LitMaterialKey.ofOpaque(bumpyFace, 1L, LitMaterial.LEGACY_PRIM_PBR, id, 0L, id, 0L, id, 0L, id)
        assertNotEquals(litBase, litPlanar)
        assertNotEquals(litBase, litShiny)
        assertNotEquals(litBase, litBumpy)

        // GlesDrawItem carries texGen, shininess, and bumpiness.
        val drawDefault = GlesDrawItem(localId = 1L, mesh = "m", modelMatrix = FloatArray(16), textureGlId = 1, colorR = 1f, colorG = 1f, colorB = 1f, colorA = 1f)
        val drawPlanarShinyBumpy = drawDefault.copy(
            texGen = FaceAppearance.TEX_GEN_PLANAR,
            shininess = LegacySurfaceMaterial.SHININESS_HIGH,
            bumpiness = LegacySurfaceMaterial.BUMP_WEAVE,
        )
        assertNotEquals(drawDefault, drawPlanarShinyBumpy)
        assertEquals(FaceAppearance.TEX_GEN_PLANAR, drawPlanarShinyBumpy.texGen)
        assertEquals(LegacySurfaceMaterial.SHININESS_HIGH, drawPlanarShinyBumpy.shininess)
        assertEquals(LegacySurfaceMaterial.BUMP_WEAVE, drawPlanarShinyBumpy.bumpiness)
    }

    @Test
    fun objectSignaturesAndSharedGeometryKeysInvalidateOnPlanarToggleAndScale() {
        val defaultTe = TextureEntry(face(texGen = FaceAppearance.TEX_GEN_DEFAULT), emptyMap())
        val planarTe = TextureEntry(face(texGen = FaceAppearance.TEX_GEN_PLANAR), emptyMap())

        val defaultSmall = primObj(scale = Vec3(1f, 1f, 1f), textures = defaultTe)
        val defaultWide = primObj(scale = Vec3(4f, 1f, 1f), textures = defaultTe)
        val planarSmall = primObj(scale = Vec3(1f, 1f, 1f), textures = planarTe)
        val planarWide = primObj(scale = Vec3(4f, 1f, 1f), textures = planarTe)

        // Non-planar prims keep identical signatures across scale changes (zero extra rebuilds).
        assertEquals(computeWorldObjectSignature(defaultSmall), computeWorldObjectSignature(defaultWide))
        assertEquals(computeGlesObjectSignature(defaultSmall, null, 0L), computeGlesObjectSignature(defaultWide, null, 0L))

        // Toggling to planar or scaling a planar prim invalidates both Filament and GLES signatures.
        assertNotEquals(computeWorldObjectSignature(defaultSmall), computeWorldObjectSignature(planarSmall))
        assertNotEquals(computeWorldObjectSignature(planarSmall), computeWorldObjectSignature(planarWide))
        assertNotEquals(computeGlesObjectSignature(defaultSmall, null, 0L), computeGlesObjectSignature(planarSmall, null, 0L))
        assertNotEquals(computeGlesObjectSignature(planarSmall, null, 0L), computeGlesObjectSignature(planarWide, null, 0L))

        // SharedGeometryKey.Prim distinguishes planar keys while keeping null for default mapping.
        val keyDefault = SharedGeometryKey.Prim(PrimParams(), 0, 24, PlanarUvProjector.cacheKey(defaultTe, Vec3(1f, 1f, 1f)))
        val keyPlanarA = SharedGeometryKey.Prim(PrimParams(), 0, 24, PlanarUvProjector.cacheKey(planarTe, Vec3(1f, 1f, 1f)))
        val keyPlanarB = SharedGeometryKey.Prim(PrimParams(), 0, 24, PlanarUvProjector.cacheKey(planarTe, Vec3(4f, 1f, 1f)))
        assertNull(keyDefault.planarKey)
        assertNotEquals(keyDefault, keyPlanarA)
        assertNotEquals(keyPlanarA, keyPlanarB)
    }

    @Test
    fun meshAndSculptCacheKeysAndSignaturesIsolatePlanarMappingAndScale() {
        val assetId = UUID.fromString("11111111-2222-4333-8444-555555555555")
        val defaultTe = TextureEntry(face(texGen = FaceAppearance.TEX_GEN_DEFAULT), emptyMap())
        val planarTe = TextureEntry(face(texGen = FaceAppearance.TEX_GEN_PLANAR), emptyMap())
        val scaleA = Vec3(1f, 1f, 1f)
        val scaleB = Vec3(3f, 1f, 1f)

        // SharedGeometryKey.Mesh keeps planarKey == null for default texGen and isolates planar/scale.
        val meshDefaultImplicit = SharedGeometryKey.Mesh(assetId, "high_lod", mirrorMask = 0)
        val meshDefaultExplicit = SharedGeometryKey.Mesh(assetId, "high_lod", mirrorMask = 0, planarKey = PlanarUvProjector.cacheKey(defaultTe, scaleA))
        val meshPlanarA = SharedGeometryKey.Mesh(assetId, "high_lod", mirrorMask = 0, planarKey = PlanarUvProjector.cacheKey(planarTe, scaleA))
        val meshPlanarB = SharedGeometryKey.Mesh(assetId, "high_lod", mirrorMask = 0, planarKey = PlanarUvProjector.cacheKey(planarTe, scaleB))
        assertNull(meshDefaultExplicit.planarKey)
        assertEquals(meshDefaultImplicit, meshDefaultExplicit)
        assertNotEquals(meshDefaultExplicit, meshPlanarA)
        assertNotEquals(meshPlanarA, meshPlanarB)

        // SharedGeometryKey.Sculpt keeps planarKey == null for default texGen and isolates planar/scale.
        val sculptDefaultImplicit = SharedGeometryKey.Sculpt(assetId, type = 1, mirrorMask = 0, gridSize = 32)
        val sculptDefaultExplicit = SharedGeometryKey.Sculpt(assetId, type = 1, mirrorMask = 0, gridSize = 32, planarKey = PlanarUvProjector.cacheKey(defaultTe, scaleA))
        val sculptPlanarA = SharedGeometryKey.Sculpt(assetId, type = 1, mirrorMask = 0, gridSize = 32, planarKey = PlanarUvProjector.cacheKey(planarTe, scaleA))
        val sculptPlanarB = SharedGeometryKey.Sculpt(assetId, type = 1, mirrorMask = 0, gridSize = 32, planarKey = PlanarUvProjector.cacheKey(planarTe, scaleB))
        assertNull(sculptDefaultExplicit.planarKey)
        assertEquals(sculptDefaultImplicit, sculptDefaultExplicit)
        assertNotEquals(sculptDefaultExplicit, sculptPlanarA)
        assertNotEquals(sculptPlanarA, sculptPlanarB)

        // computeGlesObjectSignature stays stable for non-planar meshes/sculpts and invalidates on planar toggle/scale.
        val meshInfo = SculptInfo(assetId, type = 5)
        val sculptInfo = SculptInfo(assetId, type = 1)
        for (info in listOf(meshInfo, sculptInfo)) {
            val defaultObjA = primObj(scale = scaleA, textures = defaultTe).copy(sculpt = info)
            val defaultObjB = primObj(scale = scaleB, textures = defaultTe).copy(sculpt = info)
            val planarObjA = primObj(scale = scaleA, textures = planarTe).copy(sculpt = info)
            val planarObjB = primObj(scale = scaleB, textures = planarTe).copy(sculpt = info)

            assertEquals(
                computeGlesObjectSignature(defaultObjA, "high_lod", 0L),
                computeGlesObjectSignature(defaultObjB, "high_lod", 0L),
            )
            assertNotEquals(
                computeGlesObjectSignature(defaultObjA, "high_lod", 0L),
                computeGlesObjectSignature(planarObjA, "high_lod", 0L),
            )
            assertNotEquals(
                computeGlesObjectSignature(planarObjA, "high_lod", 0L),
                computeGlesObjectSignature(planarObjB, "high_lod", 0L),
            )
        }
    }

    @Test
    fun negativeScaleMirroringBeforePlanarProjectionUsesMirroredNormals() {
        val rawFace = MeshFace(
            faceIndex = 0,
            positions = floatArrayOf(
                0.5f, -0.5f, -0.5f,
                0.5f, 0.5f, -0.5f,
                0.5f, 0.5f, 0.5f,
                0.5f, -0.5f, 0.5f,
            ),
            normals = floatArrayOf(
                1f, 0f, 0f,
                1f, 0f, 0f,
                1f, 0f, 0f,
                1f, 0f, 0f,
            ),
            uvs = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f),
            indices = intArrayOf(0, 1, 2, 0, 2, 3),
        )
        val negativeScale = Vec3(-2f, 1.5f, 1f)
        val mask = Geometry.mirrorMask(negativeScale.x, negativeScale.y, negativeScale.z)
        assertNotEquals(0, mask)

        val planarTe = TextureEntry(face(texGen = FaceAppearance.TEX_GEN_PLANAR), emptyMap())
        val mirroredFirst = PlanarUvProjector.applyIfNeeded(
            listOf(Geometry.mirrorFace(rawFace, mask)),
            negativeScale,
            planarTe,
        ).single()
        val projectedBeforeMirror = Geometry.mirrorFace(
            PlanarUvProjector.applyIfNeeded(listOf(rawFace), negativeScale, planarTe).single(),
            mask,
        )

        // Mirroring along X flips the +X normal to -X, reversing the planar U tangent direction.
        assertEquals(-1f, mirroredFirst.normals[0], 1e-5f)
        for (i in 0 until mirroredFirst.vertexCount) {
            assertTrue(mirroredFirst.uvs[i * 2].isFinite())
            assertTrue(mirroredFirst.uvs[i * 2 + 1].isFinite())
        }
        // Vertex 0 (y = -0.5, z = -0.5): +X normal projects U = -1.0, whereas mirrored -X normal projects U = +2.0.
        assertNotEquals(projectedBeforeMirror.uvs[0], mirroredFirst.uvs[0], 1e-3f)
        assertEquals(1f - projectedBeforeMirror.uvs[0], mirroredFirst.uvs[0], 1e-4f)
        assertEquals(projectedBeforeMirror.uvs[1], mirroredFirst.uvs[1], 1e-4f)
    }
}
