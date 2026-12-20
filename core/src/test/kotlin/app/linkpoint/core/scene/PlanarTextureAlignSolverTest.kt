package app.linkpoint.core.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor

class PlanarTextureAlignSolverTest {

    private fun evaluatePlanarFinalUv(
        worldPoint: Vec3,
        primPos: Vec3,
        primRot: Quat,
        primScale: Vec3,
        faceIndex: Int,
        face: FaceAppearance,
    ): Pair<Float, Float> {
        val (uWorld, vWorld) = PlanarTextureAlignSolver.computeWorldPlanarBasis(primRot, primScale, faceIndex)
        val rel = worldPoint - primPos
        val uProj = rel.dot(uWorld) * PlanarUvProjector.PLANAR_UV_SCALE + 0.5f
        val vProj = rel.dot(vWorld) * PlanarUvProjector.PLANAR_UV_SCALE + 0.5f
        val out = FloatArray(2)
        PlanarUvProjector.applyTextureEntryTransform(
            u = uProj,
            v = vProj,
            repeatU = face.repeatU,
            repeatV = face.repeatV,
            offsetU = face.offsetU,
            offsetV = face.offsetV,
            rotation = face.rotation,
            outUv = out,
        )
        return out[0] to out[1]
    }

    private fun assertFractionalPhaseEquals(expected: Float, actual: Float, eps: Float = 1e-3f) {
        val diff = actual - expected
        val wrappedDiff = diff - floor(diff + 0.5).toFloat()
        assertTrue(
            "Expected fractional phase $expected to match $actual (diff=$wrappedDiff)",
            abs(wrappedDiff) <= eps,
        )
    }

    @Test
    fun alignsAdjacentWallsPlanarPhaseAcrossSharedSeam() {
        val scene = SceneStore()
        val texId = UUID.randomUUID()
        val refFace = FaceAppearance(
            textureId = texId,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 0.5f,
            repeatV = 0.5f,
            glow = 0f,
            offsetU = 0.17f,
            offsetV = -0.23f,
            rotation = 0.35f,
            texGen = FaceAppearance.TEX_GEN_PLANAR,
        )
        val unalignedTargetFace = FaceAppearance(
            textureId = texId,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1.25f,
            repeatV = 0.75f,
            glow = 0f,
            offsetU = 0.42f,
            offsetV = 0.31f,
            rotation = 1.1f,
            texGen = FaceAppearance.TEX_GEN_PLANAR,
        )

        // Two adjacent walls along X: wallA centered at x=10, width 3m; wallB (reference) centered at x=13.5, width 4m.
        // Shared seam at x=11.5, y=20.25, z=10.0 on face 1 (+Y).
        val wallA = SimObject(
            localId = 10L,
            fullId = UUID(0L, 10L),
            position = Vec3(10.0f, 20.0f, 10.0f),
            scale = Vec3(3.0f, 0.5f, 3.0f),
            rotation = Quat.IDENTITY,
            textures = TextureEntry(unalignedTargetFace, emptyMap()),
        )
        val wallBRef = SimObject(
            localId = 20L,
            fullId = UUID(0L, 20L),
            position = Vec3(13.5f, 20.0f, 10.3f),
            scale = Vec3(4.0f, 0.5f, 3.0f),
            rotation = Quat.IDENTITY,
            textures = TextureEntry(refFace, emptyMap()),
        )
        scene.putForTest(wallA)
        scene.putForTest(wallBRef)

        // Last-selected (20L) is reference.
        val result = PlanarTextureAlignSolver.solve(
            scene = scene,
            selectedLocalIds = listOf(10L, 20L),
            faceIndex = 1,
        )
        assertEquals(20L, result.referenceLocalId)
        assertEquals(1, result.updates.size)
        assertEquals(10L, result.updates.first().localId)
        assertEquals(listOf(1), result.updates.first().alignedFaceIndices)

        val alignedFace = result.updates.first().updatedTextureEntry.face(1)
        assertEquals(refFace.repeatU, alignedFace.repeatU, 1e-5f)
        assertEquals(refFace.repeatV, alignedFace.repeatV, 1e-5f)
        assertTrue(alignedFace.offsetU in -0.5f..0.5f)
        assertTrue(alignedFace.offsetV in -0.5f..0.5f)

        // Verify exact UV phase continuity at multiple points along the shared seam!
        for (zSample in listOf(9.0f, 10.0f, 11.2f)) {
            val seamPoint = Vec3(11.5f, 20.25f, zSample)
            val (refU, refV) = evaluatePlanarFinalUv(seamPoint, wallBRef.position, wallBRef.rotation, wallBRef.scale, 1, refFace)
            val (tgtU, tgtV) = evaluatePlanarFinalUv(seamPoint, wallA.position, wallA.rotation, wallA.scale, 1, alignedFace)
            assertFractionalPhaseEquals(refU, tgtU)
            assertFractionalPhaseEquals(refV, tgtV)
        }
    }

    @Test
    fun alignsRotatedTopCapFaceAndSkipsNonPlanarFaces() {
        val scene = SceneStore()
        val refFace = FaceAppearance(
            textureId = FaceAppearance.BLANK_ID,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 0.5f,
            repeatV = 0.5f,
            glow = 0f,
            offsetU = 0.1f,
            offsetV = 0.2f,
            rotation = 0.0f,
            texGen = FaceAppearance.TEX_GEN_PLANAR,
        )
        val rotatedTargetFace = refFace.copy(offsetU = 0f, offsetV = 0f, rotation = 0f)
        val defaultMappedFace = refFace.copy(texGen = FaceAppearance.TEX_GEN_DEFAULT)

        val floorRef = SimObject(
            localId = 1L,
            fullId = UUID(0L, 1L),
            position = Vec3(50f, 50f, 20f),
            scale = Vec3(4f, 4f, 0.2f),
            rotation = Quat.IDENTITY,
            textures = TextureEntry(refFace, emptyMap()),
        )
        // Rotated 90 degrees around Z on top face (0)
        val floorTarget = SimObject(
            localId = 2L,
            fullId = UUID(0L, 2L),
            position = Vec3(54f, 51.3f, 20f),
            scale = Vec3(4f, 4f, 0.2f),
            rotation = Quat.fromEulerDegrees(0f, 0f, 90f),
            textures = TextureEntry(rotatedTargetFace, emptyMap()),
        )
        val nonPlanarPrim = SimObject(
            localId = 3L,
            fullId = UUID(0L, 3L),
            position = Vec3(58f, 50f, 20f),
            scale = Vec3(4f, 4f, 0.2f),
            rotation = Quat.IDENTITY,
            textures = TextureEntry(defaultMappedFace, emptyMap()),
        )
        scene.putForTest(floorRef)
        scene.putForTest(floorTarget)
        scene.putForTest(nonPlanarPrim)

        val result = PlanarTextureAlignSolver.solve(
            scene = scene,
            selectedLocalIds = listOf(2L, 3L, 1L),
            faceIndex = 0,
        )
        assertEquals(1L, result.referenceLocalId)
        assertEquals(1, result.updates.size)
        assertEquals(2L, result.updates.first().localId)
        assertEquals(1, result.skippedNonPlanarCount)

        val aligned = result.updates.first().updatedTextureEntry.face(0)
        val seamPoint = Vec3(52f, 51.0f, 20.1f)
        val (refU, refV) = evaluatePlanarFinalUv(seamPoint, floorRef.position, floorRef.rotation, floorRef.scale, 0, refFace)
        val (tgtU, tgtV) = evaluatePlanarFinalUv(seamPoint, floorTarget.position, floorTarget.rotation, floorTarget.scale, 0, aligned)
        assertFractionalPhaseEquals(refU, tgtU)
        assertFractionalPhaseEquals(refV, tgtV)
    }
}
