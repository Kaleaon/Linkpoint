package app.linkpoint.viewer.world

import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureAnimParams
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.DRAW_UV_COS_ROT
import app.linkpoint.viewer.world.gles.DRAW_UV_OFFSET_U
import app.linkpoint.viewer.world.gles.DRAW_UV_OFFSET_V
import app.linkpoint.viewer.world.gles.DRAW_UV_REPEAT_U
import app.linkpoint.viewer.world.gles.DRAW_UV_REPEAT_V
import app.linkpoint.viewer.world.gles.DRAW_UV_SCRATCH_SIZE
import app.linkpoint.viewer.world.gles.DRAW_UV_SIN_ROT
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesDrawListPlanner
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import app.linkpoint.viewer.world.gles.RetainedGlesDrawCache
import app.linkpoint.viewer.world.gles.computeGlesObjectSignature
import app.linkpoint.viewer.world.gles.evaluateDrawItemUv
import app.linkpoint.viewer.world.gles.resolveFaceTextureAnim
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure-JVM behavioral tests for draw-time [TextureAnimParams] evaluation in the OpenGL ES
 * draw-list pipeline:
 * - [GlesDrawItem] carries `textureAnim` only for matching faces (`ALL_SIDES` or exact face index),
 * - [evaluateDrawItemUv] matches [TextureAnimParams.applyTo] across opaque, transparent,
 *   fullbright, PBR, and rigged draw items,
 * - [RetainedGlesDrawCache] keeps incrementing `reuseHits` with zero extra rebuilds for static
 *   scenes containing animated faces,
 * - [computeGlesObjectSignature] excludes `textureAnim` so toggling animation never rebuilds VBOs.
 */
class GlesTextureAnimDrawBucketTest {
    private val identity = FloatArray(16)
    private val dummyBones = FloatArray(16)

    private fun makeItem(
        localId: Long,
        faceIndex: Int,
        anim: TextureAnimParams?,
        repeatU: Float = 2f,
        repeatV: Float = 1.5f,
        offsetU: Float = 0.1f,
        offsetV: Float = -0.2f,
        baseRotation: Float = 0.35f,
        isTransparent: Boolean = false,
        fullbright: Boolean = false,
        isPbr: Boolean = false,
        isRigged: Boolean = false,
    ): GlesDrawItem<String> = GlesDrawItem(
        localId = localId,
        mesh = "mesh_${localId}_f$faceIndex",
        modelMatrix = identity,
        textureGlId = 100 + faceIndex,
        colorR = 1f,
        colorG = 1f,
        colorB = 1f,
        colorA = if (isTransparent) 0.5f else 1f,
        repeatU = repeatU,
        repeatV = repeatV,
        offsetU = offsetU,
        offsetV = offsetV,
        cosRot = cos(baseRotation),
        sinRot = sin(baseRotation),
        fullbright = fullbright,
        isTransparent = isTransparent,
        isRigged = isRigged,
        boneMatrices = if (isRigged) dummyBones else null,
        boneCount = if (isRigged) 1 else 0,
        isPbr = isPbr,
        textureAnim = resolveFaceTextureAnim(anim, faceIndex),
        faceIndex = faceIndex,
        baseRotation = baseRotation,
    )

    @Test
    fun drawItemCarriesTextureAnimOnlyForMatchingFaces() {
        val singleFaceAnim =
            TextureAnimParams(
                mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.SMOOTH,
                face = 2,
                sizeX = 1,
                sizeY = 1,
                start = 0f,
                length = 1f,
                rate = 0.75f,
            )
        val face0 = makeItem(localId = 1L, faceIndex = 0, anim = singleFaceAnim)
        val face2 = makeItem(localId = 1L, faceIndex = 2, anim = singleFaceAnim)
        val face3 = makeItem(localId = 1L, faceIndex = 3, anim = singleFaceAnim)

        assertNull("Non-matching face 0 must have null textureAnim", face0.textureAnim)
        assertEquals(singleFaceAnim, face2.textureAnim)
        assertNull("Non-matching face 3 must have null textureAnim", face3.textureAnim)

        val allSidesAnim = singleFaceAnim.copy(face = TextureAnimParams.ALL_SIDES)
        for (f in 0..5) {
            val item = makeItem(localId = 2L, faceIndex = f, anim = allSidesAnim)
            assertEquals(allSidesAnim, item.textureAnim)
        }

        val disabledAnim = allSidesAnim.copy(mode = TextureAnimParams.LOOP or TextureAnimParams.SMOOTH)
        assertNull("Disabled animation (ANIM_ON == 0) must leave textureAnim null", makeItem(3L, 0, disabledAnim).textureAnim)
        assertNull("Null animation must leave textureAnim null", makeItem(4L, 0, null).textureAnim)
    }

    @Test
    fun evaluateDrawItemUvMatchesFilamentApplyToAcrossAllShaderPaths() {
        val rotateAnim =
            TextureAnimParams(
                mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.SMOOTH or TextureAnimParams.ROTATE,
                face = TextureAnimParams.ALL_SIDES,
                sizeX = 1,
                sizeY = 1,
                start = 0.1f,
                length = 1f,
                rate = 1.2f,
            )
        val scaleAnim =
            TextureAnimParams(
                mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.PING_PONG or TextureAnimParams.SCALE,
                face = 1,
                sizeX = 1,
                sizeY = 1,
                start = 0.5f,
                length = 1.5f,
                rate = 0.8f,
            )
        val slideAnim =
            TextureAnimParams(
                mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.REVERSE or TextureAnimParams.SMOOTH,
                face = TextureAnimParams.ALL_SIDES,
                sizeX = 1,
                sizeY = 1,
                start = 0f,
                length = 1f,
                rate = 0.6f,
            )
        val spriteAnim =
            TextureAnimParams(
                mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP,
                face = 0,
                sizeX = 4,
                sizeY = 4,
                start = 0f,
                length = 16f,
                rate = 8f,
            )

        val cases =
            listOf(
                Triple("opaque_lit_rotate", makeItem(10L, 0, rotateAnim), GlesShaderProgramId.PRIM_LIT),
                Triple("transparent_scale", makeItem(11L, 1, scaleAnim, isTransparent = true), GlesShaderProgramId.PRIM_LIT),
                Triple("fullbright_unlit_slide", makeItem(12L, 0, slideAnim, fullbright = true), GlesShaderProgramId.PRIM_UNLIT),
                Triple("pbr_fullbright_sprite", makeItem(13L, 0, spriteAnim, fullbright = true, isPbr = true), GlesShaderProgramId.PRIM_LIT),
                Triple("rigged_rotate", makeItem(14L, 0, rotateAnim, isRigged = true), GlesShaderProgramId.RIGGED_MESH),
            )

        val scratch = FloatArray(DRAW_UV_SCRATCH_SIZE)
        val times = floatArrayOf(0f, 0.37f, 1.5f, 4.25f)

        for ((label, item, expectedProgram) in cases) {
            assertEquals("Unexpected shader path for $label", expectedProgram, GlesDrawListPlanner.resolveProgramId(item))
            val anim = item.textureAnim
            assertNotNull("Expected active textureAnim for $label", anim)
            val baseApp =
                FaceAppearance(
                    textureId = UUID(0L, 1L),
                    color = floatArrayOf(1f, 1f, 1f, 1f),
                    repeatU = item.repeatU,
                    repeatV = item.repeatV,
                    offsetU = item.offsetU,
                    offsetV = item.offsetV,
                    rotation = item.baseRotation,
                    glow = 0f,
                )
            for (t in times) {
                val expected = anim!!.applyTo(baseApp, item.faceIndex, t)
                evaluateDrawItemUv(item, t, scratch)
                assertEquals("$label repeatU at t=$t", expected.repeatU, scratch[DRAW_UV_REPEAT_U], 1e-6f)
                assertEquals("$label repeatV at t=$t", expected.repeatV, scratch[DRAW_UV_REPEAT_V], 1e-6f)
                assertEquals("$label offsetU at t=$t", expected.offsetU, scratch[DRAW_UV_OFFSET_U], 1e-6f)
                assertEquals("$label offsetV at t=$t", expected.offsetV, scratch[DRAW_UV_OFFSET_V], 1e-6f)
                assertEquals("$label cosRot at t=$t", cos(expected.rotation), scratch[DRAW_UV_COS_ROT], 1e-6f)
                assertEquals("$label sinRot at t=$t", sin(expected.rotation), scratch[DRAW_UV_SIN_ROT], 1e-6f)
            }
        }

        // Static item preserves exact static scalars regardless of elapsedSeconds.
        val staticItem = makeItem(20L, 0, null, repeatU = 3f, repeatV = 4f, offsetU = 0.25f, offsetV = -0.5f, baseRotation = 0.7f)
        evaluateDrawItemUv(staticItem, elapsedSeconds = 123.45f, outUv = scratch)
        assertEquals(3f, scratch[DRAW_UV_REPEAT_U], 1e-6f)
        assertEquals(4f, scratch[DRAW_UV_REPEAT_V], 1e-6f)
        assertEquals(0.25f, scratch[DRAW_UV_OFFSET_U], 1e-6f)
        assertEquals(-0.5f, scratch[DRAW_UV_OFFSET_V], 1e-6f)
        assertEquals(staticItem.cosRot, scratch[DRAW_UV_COS_ROT], 1e-6f)
        assertEquals(staticItem.sinRot, scratch[DRAW_UV_SIN_ROT], 1e-6f)
    }

    @Test
    fun retainedDrawCacheReusesAnimatedItemsAcrossFramesWithoutExtraRebuilds() {
        val cache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val waterfallAnim =
            TextureAnimParams(
                mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.SMOOTH,
                face = TextureAnimParams.ALL_SIDES,
                sizeX = 1,
                sizeY = 1,
                start = 0f,
                length = 1f,
                rate = 0.5f,
            )

        val buckets =
            cache.getOrRebuild(
                sceneVersion = 1L,
                glowOn = true,
                camX = 10f,
                camY = 20f,
                camZ = 30f,
                hasPendingTextures = false,
            ) {
                listOf(
                    makeItem(localId = 1L, faceIndex = 0, anim = waterfallAnim),
                    makeItem(localId = 2L, faceIndex = 0, anim = null),
                )
            }
        assertEquals(1L, cache.rebuildCount)
        assertEquals(0L, cache.reuseHits)
        assertEquals(2, buckets.opaque.size)

        val scratch = FloatArray(DRAW_UV_SCRATCH_SIZE)
        var previousOffsetU = Float.NaN
        for (frame in 1..60) {
            val reused =
                cache.getOrRebuild(
                    sceneVersion = 1L,
                    glowOn = true,
                    camX = 10f,
                    camY = 20f,
                    camZ = 30f,
                    hasPendingTextures = false,
                ) {
                    error("RetainedGlesDrawCache must not rebuild on frame $frame for animated textures")
                }
            val animatedItem = reused.opaque.first { it.localId == 1L }
            evaluateDrawItemUv(animatedItem, elapsedSeconds = frame * (1f / 60f), outUv = scratch)
            if (frame > 1) {
                assertTrue("Animated UV offsetU must advance across cached frames", scratch[DRAW_UV_OFFSET_U] != previousOffsetU)
            }
            previousOffsetU = scratch[DRAW_UV_OFFSET_U]
        }
        assertEquals(1L, cache.rebuildCount)
        assertEquals(60L, cache.reuseHits)

        // When a script disables ANIM_ON, SceneStore increments structuralVersion -> cache rebuilds once.
        val afterDisable =
            cache.getOrRebuild(
                sceneVersion = 2L,
                glowOn = true,
                camX = 10f,
                camY = 20f,
                camZ = 30f,
                hasPendingTextures = false,
            ) {
                listOf(
                    makeItem(localId = 1L, faceIndex = 0, anim = null),
                    makeItem(localId = 2L, faceIndex = 0, anim = null),
                )
            }
        assertEquals(2L, cache.rebuildCount)
        assertNull(afterDisable.opaque.first { it.localId == 1L }.textureAnim)
    }

    @Test
    fun computeGlesObjectSignatureIgnoresTextureAnimChanges() {
        val basePrim =
            SimObject(
                localId = 77L,
                fullId = UUID(7L, 77L),
                parentId = 0L,
                pcode = PCode.PRIM,
                position = Vec3.ZERO,
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
                textureAnim = null,
            )
        val animatedPrim =
            basePrim.copy(
                textureAnim =
                TextureAnimParams(
                    mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.ROTATE,
                    face = TextureAnimParams.ALL_SIDES,
                    sizeX = 1,
                    sizeY = 1,
                    start = 0f,
                    length = 1f,
                    rate = 2f,
                ),
            )
        assertEquals(
            computeGlesObjectSignature(basePrim, lod = null, ownerKey = 0L),
            computeGlesObjectSignature(animatedPrim, lod = null, ownerKey = 0L),
        )
    }
}
