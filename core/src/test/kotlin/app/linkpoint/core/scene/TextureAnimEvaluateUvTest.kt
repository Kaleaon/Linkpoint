package app.linkpoint.core.scene

import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Pure-JVM unit tests verifying that [TextureAnimParams.evaluateUv] matches
 * [TextureAnimParams.applyTo] across all flag combinations and that [SceneStore]
 * preserves [SimObject.textureAnim] across motion updates.
 */
class TextureAnimEvaluateUvTest {
    private val customBase =
        FaceAppearance(
            textureId = UUID(1L, 2L),
            color = floatArrayOf(1f, 0.8f, 0.6f, 0.9f),
            repeatU = 2.5f,
            repeatV = 1.75f,
            offsetU = 0.15f,
            offsetV = -0.25f,
            rotation = 0.42f,
            glow = 0.1f,
            fullbright = false,
        )

    private fun assertEvaluateMatchesApplyTo(
        anim: TextureAnimParams,
        faceIndex: Int,
        times: FloatArray = floatArrayOf(0f, 0.13f, 0.5f, 1.25f, 2.7f, 5.4f, 11.8f),
    ) {
        val scratch = FloatArray(TextureAnimParams.UV_SCRATCH_SIZE)
        for (t in times) {
            val expected = anim.applyTo(customBase, faceIndex, t)
            anim.evaluateUv(
                baseRepeatU = customBase.repeatU,
                baseRepeatV = customBase.repeatV,
                baseOffsetU = customBase.offsetU,
                baseOffsetV = customBase.offsetV,
                baseRotation = customBase.rotation,
                faceIndex = faceIndex,
                timeSeconds = t,
                out = scratch,
            )
            assertEquals("repeatU mismatch at t=$t for $anim", expected.repeatU, scratch[TextureAnimParams.UV_REPEAT_U], 1e-6f)
            assertEquals("repeatV mismatch at t=$t for $anim", expected.repeatV, scratch[TextureAnimParams.UV_REPEAT_V], 1e-6f)
            assertEquals("offsetU mismatch at t=$t for $anim", expected.offsetU, scratch[TextureAnimParams.UV_OFFSET_U], 1e-6f)
            assertEquals("offsetV mismatch at t=$t for $anim", expected.offsetV, scratch[TextureAnimParams.UV_OFFSET_V], 1e-6f)
            assertEquals("rotation mismatch at t=$t for $anim", expected.rotation, scratch[TextureAnimParams.UV_ROTATION], 1e-6f)
        }
    }

    @Test
    fun evaluateUvMatchesApplyToAcrossAllModeAndFlagCombinations() {
        val primaryModes =
            intArrayOf(
                0, // Sprite-sheet stepped
                TextureAnimParams.SMOOTH, // Smooth slide
                TextureAnimParams.ROTATE, // Stepped rotate
                TextureAnimParams.ROTATE or TextureAnimParams.SMOOTH, // Smooth rotate
                TextureAnimParams.SCALE, // Scale
                TextureAnimParams.SCALE or TextureAnimParams.SMOOTH, // Scale + smooth
            )
        val modifierMasks =
            intArrayOf(
                0,
                TextureAnimParams.LOOP,
                TextureAnimParams.REVERSE,
                TextureAnimParams.LOOP or TextureAnimParams.REVERSE,
                TextureAnimParams.LOOP or TextureAnimParams.PING_PONG,
                TextureAnimParams.LOOP or TextureAnimParams.REVERSE or TextureAnimParams.PING_PONG,
            )
        val faces = intArrayOf(TextureAnimParams.ALL_SIDES, 0, 2)

        for (primary in primaryModes) {
            for (modifier in modifierMasks) {
                for (targetFace in faces) {
                    val anim =
                        TextureAnimParams(
                            mode = TextureAnimParams.ANIM_ON or primary or modifier,
                            face = targetFace,
                            sizeX = 4,
                            sizeY = 2,
                            start = 0.25f,
                            length = 6f,
                            rate = 2.4f,
                        )
                    // Check matching face and non-matching face.
                    assertEvaluateMatchesApplyTo(anim, faceIndex = 0)
                    assertEvaluateMatchesApplyTo(anim, faceIndex = 2)
                    assertEvaluateMatchesApplyTo(anim, faceIndex = 5)
                }
            }
        }
    }

    @Test
    fun evaluateUvHandlesZeroLengthFallbackAndDisabledAnimation() {
        val zeroLengthSprite =
            TextureAnimParams(
                mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP,
                face = TextureAnimParams.ALL_SIDES,
                sizeX = 3,
                sizeY = 3,
                start = 0f,
                length = 0f,
                rate = 3f,
            )
        assertEvaluateMatchesApplyTo(zeroLengthSprite, faceIndex = 0)

        val zeroLengthScale =
            TextureAnimParams(
                mode = TextureAnimParams.ANIM_ON or TextureAnimParams.SCALE or TextureAnimParams.LOOP,
                face = 1,
                sizeX = 1,
                sizeY = 1,
                start = 0.5f,
                length = 0f,
                rate = 1.5f,
            )
        assertEvaluateMatchesApplyTo(zeroLengthScale, faceIndex = 1)

        val disabled =
            TextureAnimParams(
                mode = TextureAnimParams.LOOP or TextureAnimParams.SMOOTH,
                face = TextureAnimParams.ALL_SIDES,
                sizeX = 1,
                sizeY = 1,
                start = 0f,
                length = 1f,
                rate = 2f,
            )
        assertEvaluateMatchesApplyTo(disabled, faceIndex = 0)
    }

    @Test
    fun evaluateUvReusesCallerScratchBufferAndRejectsUndersizedBuffer() {
        val anim =
            TextureAnimParams(
                mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.SMOOTH,
                face = TextureAnimParams.ALL_SIDES,
                sizeX = 1,
                sizeY = 1,
                start = 0f,
                length = 1f,
                rate = 1f,
            )
        // Larger caller buffer (e.g. 6-element GLES buffer) is accepted without allocating.
        val scratch = FloatArray(6) { -99f }
        anim.evaluateUv(
            baseRepeatU = 2f,
            baseRepeatV = 3f,
            baseOffsetU = 0.1f,
            baseOffsetV = 0.2f,
            baseRotation = 0.5f,
            faceIndex = 0,
            timeSeconds = 0.25f,
            out = scratch,
        )
        assertEquals(2f, scratch[TextureAnimParams.UV_REPEAT_U], 1e-6f)
        assertEquals(3f, scratch[TextureAnimParams.UV_REPEAT_V], 1e-6f)
        assertEquals(0.35f, scratch[TextureAnimParams.UV_OFFSET_U], 1e-6f)
        assertEquals(0.2f, scratch[TextureAnimParams.UV_OFFSET_V], 1e-6f)
        assertEquals(0.5f, scratch[TextureAnimParams.UV_ROTATION], 1e-6f)
        assertEquals(-99f, scratch[5], 1e-6f)

        var threw = false
        try {
            anim.evaluateUv(1f, 1f, 0f, 0f, 0f, 0, 0f, FloatArray(4))
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected IllegalArgumentException for undersized scratch array", threw)
    }

    @Test
    fun sceneStorePreservesTextureAnimAcrossMotionAndBumpsStructuralVersionOnFullUpdate() {
        val store = SceneStore()
        val anim =
            TextureAnimParams(
                mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.SMOOTH,
                face = TextureAnimParams.ALL_SIDES,
                sizeX = 1,
                sizeY = 1,
                start = 0f,
                length = 1f,
                rate = 0.5f,
            )
        val fullId = UUID(42L, 99L)
        store.putForTest(
            SimObject(
                localId = 500L,
                fullId = fullId,
                parentId = 0L,
                pcode = PCode.PRIM,
                position = Vec3(10f, 20f, 30f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
                textureAnim = anim,
            ),
        )

        val structBeforeMotion = store.structuralVersion
        val missingAfterMotion =
            store.process(Received(Msg.ImprovedTerseObjectUpdate, ObjectPackets.terse(500L, Vec3(12f, 22f, 32f))))
        assertTrue(missingAfterMotion.isEmpty())
        assertEquals(structBeforeMotion, store.structuralVersion)
        assertEquals(anim, store.get(500L)?.textureAnim)

        // Full update replacing the object (e.g. script disabling llSetTextureAnim) bumps structuralVersion.
        val missingAfterFull =
            store.process(
                Received(Msg.ObjectUpdate, ObjectPackets.full(ObjectSpec(500, fullId = fullId, position = Vec3(12f, 22f, 32f)))),
            )
        assertTrue(missingAfterFull.isEmpty())
        assertTrue(store.structuralVersion > structBeforeMotion)
        assertNull(store.get(500L)?.textureAnim)
    }
}
