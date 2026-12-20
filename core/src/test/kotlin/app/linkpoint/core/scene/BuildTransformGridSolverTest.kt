package app.linkpoint.core.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class BuildTransformGridSolverTest {

    @Test
    fun worldLocalAndReferenceFrameConversionsRoundTrip() {
        val objPos = Vec3(128.5f, 96.0f, 24.2f)
        val objRot = Quat.fromEulerDegrees(0f, 0f, 37f)
        val refPos = Vec3(100.0f, 80.0f, 20.0f)
        val refRot = Quat.fromEulerDegrees(15f, -20f, 60f)

        val worldBasis = BuildTransformGridSolver.resolveFrameBasis(
            frame = BuildCoordinateFrame.WORLD,
            objectPosition = objPos,
            objectRotation = objRot,
        )
        assertEquals(Vec3.ZERO, worldBasis.origin)
        assertEquals(Quat.IDENTITY, worldBasis.rotation)

        val localBasis = BuildTransformGridSolver.resolveFrameBasis(
            frame = BuildCoordinateFrame.LOCAL,
            objectPosition = objPos,
            objectRotation = objRot,
        )
        val worldPoint = Vec3(131.2f, 99.4f, 27.8f)
        val localPoint = BuildTransformGridSolver.worldToFramePosition(worldPoint, localBasis)
        val backFromLocal = BuildTransformGridSolver.frameToWorldPosition(localPoint, localBasis)
        assertVec3Equals(worldPoint, backFromLocal, 1e-4f)

        val refBasis = BuildTransformGridSolver.resolveFrameBasis(
            frame = BuildCoordinateFrame.REFERENCE,
            objectPosition = objPos,
            objectRotation = objRot,
            referencePosition = refPos,
            referenceRotation = refRot,
        )
        val refPoint = BuildTransformGridSolver.worldToFramePosition(worldPoint, refBasis)
        val backFromRef = BuildTransformGridSolver.frameToWorldPosition(refPoint, refBasis)
        assertVec3Equals(worldPoint, backFromRef, 1e-4f)

        val frameDelta = BuildTransformGridSolver.worldToFrameDelta(Vec3(2f, -3f, 4f), refBasis)
        val backDelta = BuildTransformGridSolver.frameToWorldDelta(frameDelta, refBasis)
        assertVec3Equals(Vec3(2f, -3f, 4f), backDelta, 1e-4f)

        val frameRot = BuildTransformGridSolver.worldToFrameRotation(objRot, refBasis)
        val backRot = BuildTransformGridSolver.frameToWorldRotation(frameRot, refBasis)
        val testVec = Vec3(1f, 2f, 3f)
        assertVec3Equals(objRot.rotate(testVec), backRot.rotate(testVec), 1e-4f)
    }

    @Test
    fun gridQuantizationSubUnitSnappingAndRotationStep() {
        val standard = BuildGridSettings(
            snapEnabled = true,
            gridUnitMeters = 0.25f,
            snapToSubUnits = false,
            rotationStepDegrees = 15f,
            decimalPrecision = 3,
        )
        assertEquals(0.25f, standard.effectiveLinearStepMeters, 1e-6f)
        assertEquals(1.25f, BuildTransformGridSolver.snapScalar(1.19f, standard), 1e-6f)
        assertEquals(1.0f, BuildTransformGridSolver.snapScalar(1.11f, standard), 1e-6f)

        val subUnit = standard.copy(snapToSubUnits = true)
        assertEquals(0.125f, subUnit.effectiveLinearStepMeters, 1e-6f)
        assertEquals(1.125f, BuildTransformGridSolver.snapScalar(1.14f, subUnit), 1e-6f)

        val snappedRot = BuildTransformGridSolver.snapRotationDegrees(Vec3(7.6f, 22.4f, 38.0f), standard)
        assertVec3Equals(Vec3(15f, 15f, 45f), snappedRot, 1e-4f)

        val disabled = standard.copy(snapEnabled = false)
        assertEquals(1.19f, BuildTransformGridSolver.snapScalar(1.19f, disabled), 1e-6f)
        assertVec3Equals(Vec3(7.6f, 22.4f, 38.0f), BuildTransformGridSolver.snapRotationDegrees(Vec3(7.6f, 22.4f, 38.0f), disabled), 1e-6f)
    }

    @Test
    fun settingsSanitizationClampsToFirestormBounds() {
        val raw = BuildGridSettings(
            gridUnitMeters = 12.0f,
            rotationStepDegrees = 400.0f,
            decimalPrecision = 99,
        ).sanitized()
        assertEquals(BuildGridSettings.MAX_GRID_UNIT_METERS, raw.gridUnitMeters, 1e-6f)
        assertEquals(BuildGridSettings.MAX_ROTATION_STEP_DEGREES, raw.rotationStepDegrees, 1e-6f)
        assertEquals(BuildGridSettings.MAX_DECIMAL_PRECISION, raw.decimalPrecision)

        val low = BuildGridSettings(
            gridUnitMeters = -1.0f,
            rotationStepDegrees = 0.0f,
            decimalPrecision = -2,
        ).sanitized()
        assertEquals(BuildGridSettings.MIN_GRID_UNIT_METERS, low.gridUnitMeters, 1e-6f)
        assertEquals(BuildGridSettings.MIN_ROTATION_STEP_DEGREES, low.rotationStepDegrees, 1e-6f)
        assertEquals(BuildGridSettings.MIN_DECIMAL_PRECISION, low.decimalPrecision)
    }

    @Test
    fun nudgingRotatedWallAlongLocalXMovesExactlyByGridUnitWithoutDrift() {
        val startPos = Vec3(128.5f, 96.0f, 24.2f)
        val rot37 = Quat.fromEulerDegrees(0f, 0f, 37f)
        val settings = BuildGridSettings(
            frame = BuildCoordinateFrame.LOCAL,
            snapEnabled = true,
            gridUnitMeters = 0.25f,
            snapToSubUnits = false,
        )
        val localBasis = BuildTransformGridSolver.resolveFrameBasis(
            frame = BuildCoordinateFrame.LOCAL,
            objectPosition = startPos,
            objectRotation = rot37,
        )
        val moved = BuildTransformGridSolver.nudgePositionAlongFrameAxis(
            worldPosition = startPos,
            axis = TransformAxis.X,
            direction = 1,
            basis = localBasis,
            stepMeters = 0.1f,
            settings = settings,
        )
        val rad = 37.0 * PI / 180.0
        val expected = Vec3(
            x = startPos.x + (0.25 * cos(rad)).toFloat(),
            y = startPos.y + (0.25 * sin(rad)).toFloat(),
            z = startPos.z,
        )
        assertVec3Equals(expected, moved, 1e-4f)
    }

    @Test
    fun singleSideStretchOffsetsCenterAlongActiveFrameKeepingOppositeFaceAnchored() {
        val pos = Vec3(10.0f, 20.0f, 5.0f)
        val rot90Z = Quat.fromEulerDegrees(0f, 0f, 90f)
        val currentScale = Vec3(2.0f, 1.0f, 1.0f)
        val targetScale = Vec3(4.0f, 1.0f, 1.0f)

        // Stretch Both Sides ON: center does not move.
        val bothSides = BuildTransformGridSolver.computeStretchTransform(
            currentPosition = pos,
            currentScale = currentScale,
            targetScale = targetScale,
            objectRotation = rot90Z,
            frame = BuildCoordinateFrame.LOCAL,
            stretchBothSides = true,
        )
        assertVec3Equals(pos, bothSides.position, 1e-5f)
        assertVec3Equals(Vec3.ZERO, bothSides.positionOffset, 1e-5f)

        // Stretch Both Sides OFF in LOCAL frame (rotated 90 deg around Z):
        // Local +X points along World +Y, so lengthening X by +2m shifts center by +1m in World Y.
        val singleSideLocal = BuildTransformGridSolver.computeStretchTransform(
            currentPosition = pos,
            currentScale = currentScale,
            targetScale = targetScale,
            objectRotation = rot90Z,
            frame = BuildCoordinateFrame.LOCAL,
            stretchBothSides = false,
        )
        assertVec3Equals(Vec3(10.0f, 21.0f, 5.0f), singleSideLocal.position, 1e-4f)
        // Verify opposite (-X local) face world position stayed at (10, 19, 5):
        val oldMinFace = pos + rot90Z.rotate(Vec3(-currentScale.x * 0.5f, 0f, 0f))
        val newMinFace = singleSideLocal.position + rot90Z.rotate(Vec3(-targetScale.x * 0.5f, 0f, 0f))
        assertVec3Equals(oldMinFace, newMinFace, 1e-4f)
    }

    @Test
    fun stretchTexturesScalesDefaultMappedFacesAndSkipsPlanarFaces() {
        val texId = UUID.randomUUID()
        val matId = UUID.randomUUID()
        val defaultFace = FaceAppearance(
            textureId = texId,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1.0f,
            repeatV = 2.0f,
            glow = 0f,
            texGen = FaceAppearance.TEX_GEN_DEFAULT,
            materialId = matId,
            hasMedia = true,
        )
        val planarFace = defaultFace.copy(
            repeatU = 0.5f,
            repeatV = 0.5f,
            texGen = FaceAppearance.TEX_GEN_PLANAR,
        )
        val entry = TextureEntry(defaultFace, mapOf(1 to planarFace))

        val stretched = BuildTransformGridSolver.computeStretchedTextureEntry(
            entry = entry,
            previousScale = Vec3(2.0f, 1.0f, 1.0f),
            nextScale = Vec3(4.0f, 1.0f, 1.0f),
            faceCount = 6,
        )
        // Face 0 (+Z top): U along X (2x), V along Y (1x)
        assertEquals(2.0f, stretched.face(0).repeatU, 1e-4f)
        assertEquals(2.0f, stretched.face(0).repeatV, 1e-4f)
        assertTrue(stretched.face(0).hasMedia)
        assertEquals(matId, stretched.face(0).materialId)

        // Face 1 (+Y north): Planar mapped -> untouched!
        assertEquals(0.5f, stretched.face(1).repeatU, 1e-4f)
        assertEquals(0.5f, stretched.face(1).repeatV, 1e-4f)
        assertEquals(FaceAppearance.TEX_GEN_PLANAR, stretched.face(1).texGen)

        // Face 2 (+X east): U along Y (1x), V along Z (1x)
        assertEquals(1.0f, stretched.face(2).repeatU, 1e-4f)
        assertEquals(2.0f, stretched.face(2).repeatV, 1e-4f)

        // Face 3 (-Y south): U along X (2x), V along Z (1x)
        assertEquals(2.0f, stretched.face(3).repeatU, 1e-4f)
        assertEquals(2.0f, stretched.face(3).repeatV, 1e-4f)
        assertFalse(stretched.face(3).texGen == FaceAppearance.TEX_GEN_PLANAR)
    }

    private fun assertVec3Equals(expected: Vec3, actual: Vec3, eps: Float) {
        assertEquals("x mismatch", expected.x, actual.x, eps)
        assertEquals("y mismatch", expected.y, actual.y, eps)
        assertEquals("z mismatch", expected.z, actual.z, eps)
    }
}
