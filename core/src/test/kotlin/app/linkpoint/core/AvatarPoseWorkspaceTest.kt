package app.linkpoint.core

import app.linkpoint.core.scene.AnimConstraints
import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarPose
import app.linkpoint.core.scene.AvatarPoseWorkspace
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.AvatarShapeMorph
import app.linkpoint.core.scene.BlendedPose
import app.linkpoint.core.scene.IndexedJointPosOverrides
import app.linkpoint.core.scene.KeyframeAnim
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshSkinner
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests verifying exact parity (`1e-5f`) between [AvatarRig.computePose] and
 * [AvatarRig.computePoseInto], [AnimConstraints.apply] and [AnimConstraints.applyInPlace],
 * workspace reuse isolation across heterogeneous frames, and flat-matrix [MeshSkinner] palettes.
 */
class AvatarPoseWorkspaceTest {

    private fun assertPoseEquals(expected: AvatarPose, actual: AvatarPose, label: String, eps: Float = 1e-5f) {
        assertEquals("$label: heightScale", expected.heightScale, actual.heightScale, eps)
        assertEquals("$label: pelvisZ", expected.pelvisZ, actual.pelvisZ, eps)
        for (j in AvatarRig.JOINTS) {
            val ep = expected.jointPosition(j.name)
            val ap = actual.jointPosition(j.name)
            assertEquals("$label: ${j.name}.pos.x", ep.x, ap.x, eps)
            assertEquals("$label: ${j.name}.pos.y", ep.y, ap.y, eps)
            assertEquals("$label: ${j.name}.pos.z", ep.z, ap.z, eps)

            val er = expected.jointRotation(j.name)
            val ar = actual.jointRotation(j.name)
            // Quaternions q and -q represent the same rotation; compare aligned sign.
            val sign = if (er.x * ar.x + er.y * ar.y + er.z * ar.z + er.w * ar.w < 0f) -1f else 1f
            assertEquals("$label: ${j.name}.rot.x", er.x, ar.x * sign, eps)
            assertEquals("$label: ${j.name}.rot.y", er.y, ar.y * sign, eps)
            assertEquals("$label: ${j.name}.rot.z", er.z, ar.z * sign, eps)
            assertEquals("$label: ${j.name}.rot.w", er.w, ar.w * sign, eps)

            val es = expected.jointScale(j.name)
            val asVal = actual.jointScale(j.name)
            assertEquals("$label: ${j.name}.scale.x", es.x, asVal.x, eps)
            assertEquals("$label: ${j.name}.scale.y", es.y, asVal.y, eps)
            assertEquals("$label: ${j.name}.scale.z", es.z, asVal.z, eps)

            val em = expected.jointMatrix(j.name)!!
            val am = actual.jointMatrix(j.name)!!
            for (k in 0 until 16) {
                assertEquals("$label: ${j.name}.mat[$k]", em[k], am[k], eps)
            }
        }
    }

    private fun customShapeMorph(): AvatarShapeMorph {
        val params = VisualParams.defaultParams()
        params[VisualParams.IDX_HEIGHT] = 210.toByte()
        params[VisualParams.IDX_BODY_THICKNESS] = 175.toByte()
        params[VisualParams.IDX_BODY_FAT] = 90.toByte()
        params[VisualParams.IDX_SHOULDER_WIDTH] = 190.toByte()
        params[VisualParams.IDX_HIP_WIDTH] = 165.toByte()
        params[VisualParams.IDX_TORSO_LENGTH] = 180.toByte()
        params[VisualParams.IDX_LEG_LENGTH] = 200.toByte()
        params[VisualParams.IDX_ARM_LENGTH] = 170.toByte()
        params[VisualParams.IDX_HEAD_SIZE] = 155.toByte()
        params[VisualParams.IDX_HAND_SIZE] = 145.toByte()
        params[VisualParams.IDX_FOOT_SIZE] = 160.toByte()
        params[VisualParams.IDX_HOVER] = 140.toByte()
        return VisualParams.decode(params)
    }

    private fun constraint(
        chainLength: Int,
        type: Int = AnimConstraints.CONSTRAINT_TYPE_POINT,
        sourceVolume: String,
        sourceOffset: Vec3 = Vec3.ZERO,
        targetVolume: String,
        targetOffset: Vec3 = Vec3.ZERO,
        easeInStart: Float = 0f,
        easeInStop: Float = 1f,
        easeOutStart: Float = 9f,
        easeOutStop: Float = 10f,
    ) = KeyframeAnim.AnimConstraint(
        chainLength = chainLength,
        constraintType = type,
        sourceVolume = sourceVolume,
        sourceOffset = sourceOffset,
        targetVolume = targetVolume,
        targetOffset = targetOffset,
        targetDir = Vec3.ZERO,
        easeInStart = easeInStart,
        easeInStop = easeInStop,
        easeOutStart = easeOutStart,
        easeOutStop = easeOutStop,
    )

    @Test
    fun parentIndicesAreStrictlyTopological() {
        for (i in AvatarRig.JOINTS.indices) {
            val pIdx = AvatarRig.PARENT_INDEX[i]
            assertTrue(
                "Joint ${AvatarRig.JOINTS[i].name} ($i) has non-topological parent $pIdx",
                pIdx < i,
            )
        }
    }

    @Test
    fun computePoseIntoMatchesComputePoseAcrossMotionsMorphsOverridesAndReuse() {
        val workspace = AvatarPoseWorkspace()
        val morph = customShapeMorph()
        val jointOverrides = mapOf(
            "mHead" to Vec3(0.01f, 0f, 0.09f),
            "mNeck" to Vec3(-0.015f, 0f, 0.27f),
            "mHipLeft" to Vec3(0.04f, 0.14f, -0.05f),
        )
        val indexedOverrides = IndexedJointPosOverrides.fromMap(jointOverrides)
        val poserOverrides = mapOf(
            "mHead" to Quat(0.1f, -0.15f, 0.2f, 0.96f).normalized(),
            "mShoulderLeft" to Quat(-0.2f, 0.1f, 0.05f, 0.97f).normalized(),
        )
        val blendedWithAll = BlendedPose(
            rotations = mapOf(
                "mTorso" to Quat(0.05f, 0.08f, -0.04f, 0.99f).normalized(),
                "mElbowRight" to Quat(0.12f, -0.25f, 0.1f, 0.95f).normalized(),
            ),
            positions = mapOf(
                "mPelvis" to Vec3(0.02f, -0.03f, 0.05f),
                "mChest" to Vec3(0f, 0f, 0.015f),
            ),
            constraints = listOf(
                AnimConstraints.ConstraintApplication(
                    constraint(
                        chainLength = 2,
                        type = AnimConstraints.CONSTRAINT_TYPE_POINT,
                        sourceVolume = "L_HAND",
                        sourceOffset = Vec3(0.01f, 0.05f, 0f),
                        targetVolume = "CHEST",
                        targetOffset = Vec3(0.02f, 0f, 0.04f),
                    ),
                    sampleTimeSec = 5f,
                ),
                AnimConstraints.ConstraintApplication(
                    constraint(
                        chainLength = 2,
                        type = AnimConstraints.CONSTRAINT_TYPE_PLANE,
                        sourceVolume = "R_HAND",
                        sourceOffset = Vec3(0.01f, -0.05f, 0f),
                        targetVolume = "CHEST",
                        targetOffset = Vec3(0.03f, -0.02f, 0.05f),
                    ),
                    sampleTimeSec = 0.5f, // partial ease weight 0.5
                ),
                AnimConstraints.ConstraintApplication(
                    constraint(
                        chainLength = 0,
                        type = AnimConstraints.CONSTRAINT_TYPE_POINT,
                        sourceVolume = "mSkull",
                        targetVolume = "mHead",
                        targetOffset = Vec3(0.02f, 0.01f, 0.09f),
                    ),
                    sampleTimeSec = 5f,
                ),
            ),
        )

        // Frame 1: Full complex pose (morph + overrides + poser + anim + 3 constraints including chainLength=0).
        val expectedComplex = AvatarRig.computePose(
            avatarScaleZ = 1.95f,
            hoverZ = 0.12f,
            motion = AvatarMotionPose.WALK,
            phaseSeconds = 1.35f,
            blendedPose = blendedWithAll,
            shapeMorph = morph,
            jointPosOverrides = jointOverrides,
            poserOverrides = poserOverrides,
        )
        val procedural = AvatarRig.proceduralLocalRotations(AvatarMotionPose.WALK, 1.35f)
        val actualComplex = AvatarRig.computePoseInto(
            workspace = workspace,
            avatarScaleZ = 1.95f,
            hoverZ = 0.12f,
            motion = AvatarMotionPose.WALK,
            phaseSeconds = 1.35f,
            blendedPose = blendedWithAll,
            shapeMorph = morph,
            poserOverrides = poserOverrides,
            proceduralRotations = procedural,
            indexedJointPosOverrides = indexedOverrides,
        )
        assertSame(workspace.pose, actualComplex)
        assertPoseEquals(expectedComplex, actualComplex, "complex")

        // Frame 2: Reuse the SAME workspace for a clean pose (no morph, no overrides, no constraints, no poser)
        // to confirm zero stale state leaks from Frame 1 (especially extraPos, worldScale, localRot).
        for (motion in AvatarMotionPose.entries) {
            val phase = 0.73f + motion.ordinal * 0.21f
            val expectedClean = AvatarRig.computePose(
                avatarScaleZ = 1.72f,
                motion = motion,
                phaseSeconds = phase,
            )
            val actualClean = AvatarRig.computePoseInto(
                workspace = workspace,
                avatarScaleZ = 1.72f,
                motion = motion,
                phaseSeconds = phase,
            )
            assertSame(workspace.pose, actualClean)
            assertPoseEquals(expectedClean, actualClean, "reuse-clean-$motion")
        }

        // Frame 3: Verify explicit proceduralRotations == null matches explicit proceduralRotations map.
        val expectedWithMap = AvatarRig.computePoseInto(
            workspace = AvatarPoseWorkspace(),
            avatarScaleZ = 1.85f,
            motion = AvatarMotionPose.RUN,
            phaseSeconds = 2.4f,
            proceduralRotations = AvatarRig.proceduralLocalRotations(AvatarMotionPose.RUN, 2.4f),
        )
        val actualWithoutMap = AvatarRig.computePoseInto(
            workspace = workspace,
            avatarScaleZ = 1.85f,
            motion = AvatarMotionPose.RUN,
            phaseSeconds = 2.4f,
            proceduralRotations = null,
        )
        assertPoseEquals(expectedWithMap, actualWithoutMap, "procedural-null-vs-map")
    }

    @Test
    fun applyInPlaceMatchesReferenceApplyAcrossAllConstraintTypes() {
        val applications = listOf(
            // Chain length 1 POINT
            AnimConstraints.ConstraintApplication(
                constraint(
                    chainLength = 1,
                    type = AnimConstraints.CONSTRAINT_TYPE_POINT,
                    sourceVolume = "mWristLeft",
                    targetVolume = "mChest",
                    targetOffset = Vec3(0.05f, 0.1f, 0.05f),
                ),
                sampleTimeSec = 5f,
            ),
            // Chain length 2 POINT with source & target offsets
            AnimConstraints.ConstraintApplication(
                constraint(
                    chainLength = 2,
                    type = AnimConstraints.CONSTRAINT_TYPE_POINT,
                    sourceVolume = "L_HAND",
                    sourceOffset = Vec3(0.01f, 0.04f, 0f),
                    targetVolume = "CHEST",
                    targetOffset = Vec3(0.03f, 0f, 0.02f),
                ),
                sampleTimeSec = 5f,
            ),
            // Chain length 3 PLANE with partial weight (0.6)
            AnimConstraints.ConstraintApplication(
                constraint(
                    chainLength = 3,
                    type = AnimConstraints.CONSTRAINT_TYPE_PLANE,
                    sourceVolume = "R_HAND",
                    sourceOffset = Vec3(0.01f, -0.04f, 0f),
                    targetVolume = "CHEST",
                    targetOffset = Vec3(0.04f, -0.02f, 0.03f),
                ),
                sampleTimeSec = 0.6f,
            ),
            // Chain length 0 positional constraint
            AnimConstraints.ConstraintApplication(
                constraint(
                    chainLength = 0,
                    type = AnimConstraints.CONSTRAINT_TYPE_POINT,
                    sourceVolume = "mHead",
                    targetVolume = "mNeck",
                    targetOffset = Vec3(0.02f, -0.01f, 0.09f),
                ),
                sampleTimeSec = 5f,
            ),
            // Skipped cases (GROUND, unknown volume, chainLength=4, zero weight)
            AnimConstraints.ConstraintApplication(
                constraint(chainLength = 2, sourceVolume = "L_HAND", targetVolume = "GROUND"),
                sampleTimeSec = 5f,
            ),
            AnimConstraints.ConstraintApplication(
                constraint(chainLength = 4, sourceVolume = "L_HAND", targetVolume = "CHEST"),
                sampleTimeSec = 5f,
            ),
            AnimConstraints.ConstraintApplication(
                constraint(chainLength = 2, sourceVolume = "UNKNOWN", targetVolume = "CHEST"),
                sampleTimeSec = 5f,
            ),
        )

        val motion = AvatarMotionPose.WALK
        val phase = 0.85f
        val baseRotations = AvatarRig.proceduralLocalRotations(motion, phase)
        val localOffsets = Array(AvatarRig.JOINTS.size) { AvatarRig.JOINTS[it].pos }
        val pelvisZ = AvatarRig.computePose(AvatarRig.REST_HEIGHT, motion = motion, phaseSeconds = phase).pelvisZ

        fun referenceFk(
            rots: Map<String, Quat>,
            extras: Map<String, Vec3>,
        ): Pair<Array<Vec3>, Array<Quat>> {
            val pos = Array(AvatarRig.JOINTS.size) { Vec3.ZERO }
            val rot = Array(AvatarRig.JOINTS.size) { Quat.IDENTITY }
            for (i in AvatarRig.JOINTS.indices) {
                val j = AvatarRig.JOINTS[i]
                val lr = rots[j.name] ?: Quat.IDENTITY
                val off = localOffsets[i] + (extras[j.name] ?: Vec3.ZERO)
                val pIdx = AvatarRig.PARENT_INDEX[i]
                if (pIdx < 0) {
                    pos[i] = Vec3(off.x, off.y, pelvisZ + off.z)
                    rot[i] = lr
                } else {
                    pos[i] = pos[pIdx] + rot[pIdx].rotate(off)
                    rot[i] = (rot[pIdx] * lr).normalized()
                }
            }
            return pos to rot
        }

        val (initPos, initRot) = referenceFk(baseRotations, emptyMap())
        val solved = AnimConstraints.apply(
            joints = AvatarRig.JOINTS,
            localOffsets = localOffsets,
            localRotations = baseRotations,
            worldPositions = initPos,
            worldRotations = initRot,
            applications = applications,
        ) { rots, extras -> referenceFk(rots, extras) }
        val (expectedPos, expectedRot) = referenceFk(solved.rotations, solved.positions)

        val actualPose = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = motion,
            phaseSeconds = phase,
            blendedPose = BlendedPose(constraints = applications),
        )

        for (i in AvatarRig.JOINTS.indices) {
            val name = AvatarRig.JOINTS[i].name
            val ap = actualPose.jointPosition(name)
            assertEquals("$name pos.x", expectedPos[i].x, ap.x, 1e-5f)
            assertEquals("$name pos.y", expectedPos[i].y, ap.y, 1e-5f)
            assertEquals("$name pos.z", expectedPos[i].z, ap.z, 1e-5f)

            val er = expectedRot[i]
            val ar = actualPose.jointRotation(name)
            val sign = if (er.x * ar.x + er.y * ar.y + er.z * ar.z + er.w * ar.w < 0f) -1f else 1f
            assertEquals("$name rot.x", er.x, ar.x * sign, 1e-5f)
            assertEquals("$name rot.y", er.y, ar.y * sign, 1e-5f)
            assertEquals("$name rot.z", er.z, ar.z * sign, 1e-5f)
            assertEquals("$name rot.w", er.w, ar.w * sign, 1e-5f)
        }
    }

    @Test
    fun meshSkinnerFlatPaletteMatchesArrayPaletteOnFlatAvatarPose() {
        val workspace = AvatarPoseWorkspace()
        val pose = AvatarRig.computePoseInto(
            workspace = workspace,
            avatarScaleZ = 1.88f,
            motion = AvatarMotionPose.WALK,
            phaseSeconds = 0.6f,
            shapeMorph = customShapeMorph(),
        )
        val identity = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f,
        )
        val skin = LlMesh.MeshSkin(
            bindShape = identity,
            jointNames = listOf("mPelvis", "mChest", "LEFT_PEC", "CUSTOM_UNKNOWN_BONE"),
            inverseBind = listOf(identity, identity, identity, identity),
            altInverseBind = null,
            pelvisOffset = 0.05f,
        )
        val arrayPalette = MeshSkinner.palette(skin, pose)
        val flatBuf = FloatArray(skin.jointNames.size * 16)
        val flatPalette = MeshSkinner.paletteInto(skin, pose, flatBuf)
        assertSame(flatBuf, flatPalette)
        for (j in arrayPalette.indices) {
            for (k in 0 until 16) {
                assertTrue(
                    "Palette mismatch at joint $j element $k",
                    abs(arrayPalette[j][k] - flatPalette[j * 16 + k]) <= 1e-6f,
                )
            }
        }
    }
}
