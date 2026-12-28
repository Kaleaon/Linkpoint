package app.linkpoint.core

import app.linkpoint.core.scene.AnimConstraints
import app.linkpoint.core.scene.AnimationPlayer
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import java.util.UUID
import kotlin.math.abs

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

    private fun testAnim(
        basePriority: Int,
        duration: Float = 2.0f,
        loop: Boolean = true,
        easeIn: Float = 0.4f,
        easeOut: Float = 0.4f,
        joints: List<KeyframeAnim.JointTrack>,
        constraints: List<KeyframeAnim.AnimConstraint> = emptyList(),
    ) = KeyframeAnim(
        version = 1,
        subVersion = 0,
        basePriority = basePriority,
        duration = duration,
        emoteName = "",
        loopInPoint = 0f,
        loopOutPoint = duration,
        loop = loop,
        easeInDuration = easeIn,
        easeOutDuration = easeOut,
        handPose = 0,
        joints = joints,
        constraints = constraints,
    )

    @Test
    fun evaluateIntoMatchesLegacyEvaluateAndComputePoseAcrossEdgeCases() {
        val idLow = UUID(1L, 1L)
        val idEqA = UUID(1L, 2L)
        val idEqB = UUID(1L, 3L)
        val idHighNonLoop = UUID(1L, 4L)
        val idUnresolved = UUID(1L, 99L)

        val qLow1 = Quat(0.10f, 0.20f, -0.05f, 0.97f).normalized()
        val qLow2 = Quat(-0.08f, 0.25f, 0.12f, 0.95f).normalized()
        val qEqA1 = Quat(0.25f, -0.10f, 0.15f, 0.95f).normalized()
        val qEqA2 = Quat(0.30f, -0.18f, 0.08f, 0.93f).normalized()
        val qEqB1 = Quat(-0.22f, 0.14f, -0.18f, 0.94f).normalized()
        val qEqB2 = Quat(-0.15f, 0.22f, -0.10f, 0.95f).normalized()
        val qHigh = Quat(0.04f, 0.35f, -0.20f, 0.91f).normalized()

        val anims = mapOf(
            idLow to testAnim(
                basePriority = 1,
                duration = 2.0f,
                loop = true,
                easeIn = 0.5f,
                easeOut = 0.5f,
                joints = listOf(
                    KeyframeAnim.JointTrack(
                        name = "mTorso",
                        priority = 1,
                        rotations = listOf(KeyframeAnim.RotKey(0f, qLow1), KeyframeAnim.RotKey(2f, qLow2)),
                        positions = emptyList(),
                    ),
                    KeyframeAnim.JointTrack(
                        name = "mPelvis",
                        priority = 1,
                        rotations = listOf(KeyframeAnim.RotKey(0f, qLow2)),
                        positions = listOf(
                            KeyframeAnim.PosKey(0f, Vec3(0.02f, -0.01f, 0.04f)),
                            KeyframeAnim.PosKey(2f, Vec3(0.06f, 0.02f, -0.02f)),
                        ),
                    ),
                    KeyframeAnim.JointTrack(
                        name = "UNKNOWN_CUSTOM_JOINT",
                        priority = 4,
                        rotations = listOf(KeyframeAnim.RotKey(0f, qHigh)),
                        positions = listOf(KeyframeAnim.PosKey(0f, Vec3(1f, 2f, 3f))),
                    ),
                ),
            ),
            idEqA to testAnim(
                basePriority = 3,
                duration = 1.6f,
                loop = true,
                easeIn = 0.6f,
                easeOut = 0.5f,
                joints = listOf(
                    KeyframeAnim.JointTrack(
                        name = "mTorso",
                        priority = 3,
                        rotations = listOf(KeyframeAnim.RotKey(0f, qEqA1), KeyframeAnim.RotKey(1.6f, qEqA2)),
                        positions = emptyList(),
                    ),
                    KeyframeAnim.JointTrack(
                        name = "mChest",
                        priority = 3,
                        rotations = listOf(KeyframeAnim.RotKey(0f, qEqA2)),
                        positions = listOf(
                            KeyframeAnim.PosKey(0f, Vec3(0.01f, 0.02f, 0.03f)),
                            KeyframeAnim.PosKey(1.6f, Vec3(-0.01f, 0.01f, 0.05f)),
                        ),
                    ),
                ),
                constraints = listOf(
                    constraint(
                        chainLength = 2,
                        type = AnimConstraints.CONSTRAINT_TYPE_POINT,
                        sourceVolume = "L_HAND",
                        sourceOffset = Vec3(0.01f, 0.04f, 0f),
                        targetVolume = "CHEST",
                        targetOffset = Vec3(0.02f, 0f, 0.04f),
                        easeInStart = 0f,
                        easeInStop = 0.5f,
                        easeOutStart = 1.2f,
                        easeOutStop = 1.6f,
                    ),
                ),
            ),
            idEqB to testAnim(
                basePriority = 3,
                duration = 1.6f,
                loop = true,
                easeIn = 0.8f,
                easeOut = 0.6f,
                joints = listOf(
                    KeyframeAnim.JointTrack(
                        name = "mTorso",
                        priority = 3,
                        rotations = listOf(KeyframeAnim.RotKey(0f, qEqB1), KeyframeAnim.RotKey(1.6f, qEqB2)),
                        positions = emptyList(),
                    ),
                    KeyframeAnim.JointTrack(
                        name = "mChest",
                        priority = 3,
                        rotations = listOf(KeyframeAnim.RotKey(0f, qEqB2)),
                        positions = listOf(KeyframeAnim.PosKey(0f, Vec3(-0.02f, 0.01f, 0.02f))),
                    ),
                ),
                constraints = listOf(
                    constraint(
                        chainLength = 2,
                        type = AnimConstraints.CONSTRAINT_TYPE_PLANE,
                        sourceVolume = "R_HAND",
                        sourceOffset = Vec3(0.01f, -0.04f, 0f),
                        targetVolume = "CHEST",
                        targetOffset = Vec3(0.03f, -0.02f, 0.05f),
                        easeInStart = 0f,
                        easeInStop = 0.4f,
                        easeOutStart = 1.2f,
                        easeOutStop = 1.6f,
                    ),
                ),
            ),
            idHighNonLoop to testAnim(
                basePriority = 4,
                duration = 0.5f,
                loop = false,
                easeIn = 0.2f,
                easeOut = 0.3f,
                joints = listOf(
                    KeyframeAnim.JointTrack(
                        name = "mHead",
                        priority = 4,
                        rotations = listOf(KeyframeAnim.RotKey(0f, qHigh)),
                        positions = emptyList(),
                    ),
                    KeyframeAnim.JointTrack(
                        name = "mTorso",
                        priority = 4,
                        rotations = listOf(KeyframeAnim.RotKey(0f, qHigh)),
                        positions = emptyList(),
                    ),
                ),
            ),
        )

        val legacyPlayer = AnimationPlayer()
        val flatPlayer = AnimationPlayer()
        val workspace = AvatarPoseWorkspace()
        val morph = customShapeMorph()
        val jointOverrides = mapOf("mHead" to Vec3(0.01f, 0f, 0.09f))
        val indexedOverrides = IndexedJointPosOverrides.fromMap(jointOverrides)
        val poserOverrides = mapOf("mShoulderLeft" to Quat(-0.15f, 0.10f, 0.05f, 0.98f).normalized())
        val resolve: (UUID) -> KeyframeAnim? = { anims[it] }

        fun stepAndAssert(label: String, activeIds: List<UUID>, nowSec: Float, motion: AvatarMotionPose) {
            legacyPlayer.syncActive(activeIds, nowSec)
            flatPlayer.syncActive(activeIds, nowSec)
            assertEquals("$label: hasTracks", legacyPlayer.trackIds().isNotEmpty(), flatPlayer.hasTracks())

            val procedural = AvatarRig.proceduralLocalRotations(motion, nowSec)
            val blended = legacyPlayer.evaluate(nowSec, baseRotations = procedural, resolve = resolve)
            val expected = AvatarRig.computePose(
                avatarScaleZ = 1.90f,
                hoverZ = 0.08f,
                motion = motion,
                phaseSeconds = nowSec,
                blendedPose = blended,
                shapeMorph = morph,
                jointPosOverrides = jointOverrides,
                poserOverrides = poserOverrides,
            )

            AvatarRig.writeProceduralLocalRotationsInto(workspace, motion, nowSec)
            val applied = flatPlayer.evaluateInto(nowSec, workspace, resolve)
            assertEquals("$label: hasActiveKeyframeTracks", blended.hasActiveKeyframeTracks, applied)
            val actual = AvatarRig.computePoseInto(
                workspace = workspace,
                avatarScaleZ = 1.90f,
                hoverZ = 0.08f,
                motion = motion,
                phaseSeconds = nowSec,
                shapeMorph = morph,
                poserOverrides = poserOverrides,
                indexedJointPosOverrides = indexedOverrides,
                useWorkspaceAnim = true,
            )
            assertPoseEquals(expected, actual, label, eps = 1e-5f)
        }

        // 1. Mid-ease-in with equal-priority tie-break + priority override + pelvis pos + constraints + unknown joint.
        stepAndAssert(
            label = "mid-ease-in",
            activeIds = listOf(idLow, idEqA, idEqB, idHighNonLoop),
            nowSec = 0.25f,
            motion = AvatarMotionPose.WALK,
        )
        // 2. Non-looping high-priority track begins auto-easing out while equal-priority tracks are active.
        stepAndAssert(
            label = "high-auto-ease-out",
            activeIds = listOf(idLow, idEqA, idEqB, idHighNonLoop),
            nowSec = 0.65f,
            motion = AvatarMotionPose.WALK,
        )
        // 3. Non-looping track expired; stop idEqA so it eases out against idEqB & idLow.
        stepAndAssert(
            label = "eqA-ease-out",
            activeIds = listOf(idLow, idEqB),
            nowSec = 0.95f,
            motion = AvatarMotionPose.RUN,
        )
        // 4. Mid-ease-out of idEqA.
        stepAndAssert(
            label = "eqA-mid-ease-out",
            activeIds = listOf(idLow, idEqB),
            nowSec = 1.20f,
            motion = AvatarMotionPose.RUN,
        )
        // 5. Stop all remaining tracks and advance past ease-out so all tracks expire -> procedural fallback.
        stepAndAssert(
            label = "stop-all",
            activeIds = emptyList(),
            nowSec = 1.50f,
            motion = AvatarMotionPose.STAND,
        )
        stepAndAssert(
            label = "all-expired-procedural-fallback",
            activeIds = emptyList(),
            nowSec = 2.50f,
            motion = AvatarMotionPose.STAND,
        )
        assertFalse("All tracks should have expired", flatPlayer.hasTracks())

        // 6. Only unresolved track active -> procedural rotations retained, zero positions/constraints.
        stepAndAssert(
            label = "unresolved-only",
            activeIds = listOf(idUnresolved),
            nowSec = 3.00f,
            motion = AvatarMotionPose.WALK,
        )
    }

    @Test
    fun evaluateIntoHandlesDynamicPoolGrowthBeyondInitialCapacities() {
        val trackCount = 10
        val rotJointsPerTrack = 20
        val posJointsPerTrack = 5
        val constraintsPerTrack = 2

        val anims = LinkedHashMap<UUID, KeyframeAnim>(trackCount)
        val activeIds = ArrayList<UUID>(trackCount)
        for (t in 0 until trackCount) {
            val id = UUID(2L, t.toLong() + 1L)
            activeIds.add(id)
            val joints = ArrayList<KeyframeAnim.JointTrack>(rotJointsPerTrack)
            for (j in 0 until rotJointsPerTrack) {
                val jointName = AvatarRig.JOINTS[(t * 3 + j) % AvatarRig.JOINTS.size].name
                val q0 = Quat(0.05f * (t + 1) * 0.1f, -0.03f * (j % 5), 0.04f, 0.99f).normalized()
                val q1 = Quat(-0.04f, 0.06f * ((t + j) % 4) * 0.2f, -0.02f, 0.98f).normalized()
                val posKeys = if (j < posJointsPerTrack) {
                    listOf(
                        KeyframeAnim.PosKey(0f, Vec3(0.002f * t, -0.001f * j, 0.003f)),
                        KeyframeAnim.PosKey(2f, Vec3(-0.001f * t, 0.002f * j, 0.001f)),
                    )
                } else {
                    emptyList()
                }
                joints.add(
                    KeyframeAnim.JointTrack(
                        name = jointName,
                        priority = (t % 4) + 1,
                        rotations = listOf(KeyframeAnim.RotKey(0f, q0), KeyframeAnim.RotKey(2f, q1)),
                        positions = posKeys,
                    ),
                )
            }
            val constraints = List(constraintsPerTrack) { ci ->
                constraint(
                    chainLength = 2,
                    type = if (ci % 2 == 0) AnimConstraints.CONSTRAINT_TYPE_POINT else AnimConstraints.CONSTRAINT_TYPE_PLANE,
                    sourceVolume = if (ci % 2 == 0) "L_HAND" else "R_HAND",
                    sourceOffset = Vec3(0.01f, 0.02f * (ci + 1), 0f),
                    targetVolume = "CHEST",
                    targetOffset = Vec3(0.02f, -0.01f * t * 0.1f, 0.03f),
                )
            }
            anims[id] = testAnim(
                basePriority = (t % 4) + 1,
                duration = 2.0f,
                loop = true,
                easeIn = 0.6f,
                easeOut = 0.4f,
                joints = joints,
                constraints = constraints,
            )
        }

        val resolve: (UUID) -> KeyframeAnim? = { anims[it] }
        val legacyPlayer = AnimationPlayer()
        val flatPlayer = AnimationPlayer()
        val workspace = AvatarPoseWorkspace()

        legacyPlayer.syncActive(activeIds, 0f)
        flatPlayer.syncActive(activeIds, 0f)

        val nowSec = 0.35f // Partial ease-in so multiple tracks blend through the grown pools.
        val procedural = AvatarRig.proceduralLocalRotations(AvatarMotionPose.WALK, nowSec)
        val blended = legacyPlayer.evaluate(nowSec, baseRotations = procedural, resolve = resolve)
        val expected = AvatarRig.computePose(
            avatarScaleZ = 1.82f,
            motion = AvatarMotionPose.WALK,
            phaseSeconds = nowSec,
            blendedPose = blended,
        )

        AvatarRig.writeProceduralLocalRotationsInto(workspace, AvatarMotionPose.WALK, nowSec)
        val applied = flatPlayer.evaluateInto(nowSec, workspace, resolve)
        assertTrue("Expected dynamic-growth evaluation to apply keyframe tracks", applied)
        val actual = AvatarRig.computePoseInto(
            workspace = workspace,
            avatarScaleZ = 1.82f,
            motion = AvatarMotionPose.WALK,
            phaseSeconds = nowSec,
            useWorkspaceAnim = true,
        )
        assertPoseEquals(expected, actual, "dynamic-pool-growth", eps = 1e-5f)
    }

    @Test
    fun steadyStateEvaluateIntoAndComputePoseIntoAllocatesZeroBytes() {
        val threadBean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean ?: return
        if (!threadBean.isThreadAllocatedMemorySupported) return
        if (!threadBean.isThreadAllocatedMemoryEnabled) {
            threadBean.isThreadAllocatedMemoryEnabled = true
        }

        val trackCount = 4
        val rotJointCount = 80
        val posJointCount = 16
        val anims = HashMap<UUID, KeyframeAnim>(trackCount)
        val activeIds = ArrayList<UUID>(trackCount)
        for (t in 0 until trackCount) {
            val id = UUID(3L, t.toLong() + 1L)
            activeIds.add(id)
            val joints = ArrayList<KeyframeAnim.JointTrack>(rotJointCount)
            for (j in 0 until rotJointCount) {
                val jointName = AvatarRig.JOINTS[(j * 2 + t) % AvatarRig.JOINTS.size].name
                val q0 = Quat(0.1f, -0.05f * (t + 1), 0.08f, 0.98f).normalized()
                val q1 = Quat(-0.08f, 0.12f, -0.06f * (t + 1), 0.98f).normalized()
                val posKeys = if (j < posJointCount) {
                    listOf(
                        KeyframeAnim.PosKey(0f, Vec3(0.01f, -0.005f, 0.015f)),
                        KeyframeAnim.PosKey(2f, Vec3(-0.01f, 0.005f, -0.005f)),
                    )
                } else {
                    emptyList()
                }
                joints.add(
                    KeyframeAnim.JointTrack(
                        name = jointName,
                        priority = (t % 3) + 1,
                        rotations = listOf(KeyframeAnim.RotKey(0f, q0), KeyframeAnim.RotKey(2f, q1)),
                        positions = posKeys,
                    ),
                )
            }
            anims[id] = testAnim(
                basePriority = (t % 3) + 1,
                duration = 2.0f,
                loop = true,
                easeIn = 0.5f,
                easeOut = 0.5f,
                joints = joints,
                constraints = if (t == 0) {
                    listOf(
                        constraint(
                            chainLength = 2,
                            type = AnimConstraints.CONSTRAINT_TYPE_POINT,
                            sourceVolume = "L_HAND",
                            sourceOffset = Vec3(0.01f, 0.04f, 0f),
                            targetVolume = "CHEST",
                            targetOffset = Vec3(0.02f, 0f, 0.04f),
                        ),
                    )
                } else {
                    emptyList()
                },
            )
        }

        val player = AnimationPlayer()
        val workspace = AvatarPoseWorkspace()
        val morph = customShapeMorph()
        val indexedOverrides = IndexedJointPosOverrides.fromMap(mapOf("mHead" to Vec3(0.01f, 0f, 0.09f)))
        val resolve: (UUID) -> KeyframeAnim? = { anims[it] }

        player.syncActive(activeIds, 0f)

        // Warmup so JIT compiles all paths and pools reach steady-state capacity.
        var t = 0.1f
        repeat(2500) {
            player.syncActive(activeIds, t)
            AvatarRig.writeProceduralLocalRotationsInto(workspace, AvatarMotionPose.WALK, t)
            val _ = player.evaluateInto(t, workspace, resolve)
            val _ = AvatarRig.computePoseInto(
                workspace = workspace,
                avatarScaleZ = 1.85f,
                motion = AvatarMotionPose.WALK,
                phaseSeconds = t,
                shapeMorph = morph,
                indexedJointPosOverrides = indexedOverrides,
                useWorkspaceAnim = true,
            )
            t += 1f / 30f
        }

        val tid = Thread.currentThread().threadId()
        // Warm up ThreadMXBean probe and calibrate self-allocation overhead across consecutive samples.
        var probeOverhead = Long.MAX_VALUE
        var probePrev = threadBean.getThreadAllocatedBytes(tid)
        repeat(16) {
            val probeNext = threadBean.getThreadAllocatedBytes(tid)
            val delta = (probeNext - probePrev).coerceAtLeast(0L)
            if (delta < probeOverhead) {
                probeOverhead = delta
            }
            probePrev = probeNext
        }

        val windowCount = 5
        val measuredTicks = 200
        val windowTotals = LongArray(windowCount)
        val windowSync = LongArray(windowCount)
        val windowProc = LongArray(windowCount)
        val windowEval = LongArray(windowCount)
        val windowPose = LongArray(windowCount)
        for (w in 0 until windowCount) {
            var syncBytes = 0L
            var procBytes = 0L
            var evalBytes = 0L
            var poseBytes = 0L
            repeat(measuredTicks) {
                val b0 = threadBean.getThreadAllocatedBytes(tid)
                player.syncActive(activeIds, t)
                val b1 = threadBean.getThreadAllocatedBytes(tid)
                AvatarRig.writeProceduralLocalRotationsInto(workspace, AvatarMotionPose.WALK, t)
                val b2 = threadBean.getThreadAllocatedBytes(tid)
                val _ = player.evaluateInto(t, workspace, resolve)
                val b3 = threadBean.getThreadAllocatedBytes(tid)
                val _ = AvatarRig.computePoseInto(
                    workspace = workspace,
                    avatarScaleZ = 1.85f,
                    motion = AvatarMotionPose.WALK,
                    phaseSeconds = t,
                    shapeMorph = morph,
                    indexedJointPosOverrides = indexedOverrides,
                    useWorkspaceAnim = true,
                )
                val b4 = threadBean.getThreadAllocatedBytes(tid)
                syncBytes += (b1 - b0 - probeOverhead).coerceAtLeast(0L)
                procBytes += (b2 - b1 - probeOverhead).coerceAtLeast(0L)
                evalBytes += (b3 - b2 - probeOverhead).coerceAtLeast(0L)
                poseBytes += (b4 - b3 - probeOverhead).coerceAtLeast(0L)
                t += 1f / 30f
            }
            windowSync[w] = syncBytes
            windowProc[w] = procBytes
            windowEval[w] = evalBytes
            windowPose[w] = poseBytes
            windowTotals[w] = syncBytes + procBytes + evalBytes + poseBytes
        }
        var bestWindow = 0
        for (w in 1 until windowCount) {
            if (windowTotals[w] < windowTotals[bestWindow]) {
                bestWindow = w
            }
        }
        val minAllocatedBytes = windowTotals[bestWindow]
        assertEquals(
            "Expected 0 bytes allocated in at least one $measuredTicks-tick steady-state window " +
                "(bestWindow=$bestWindow: total=$minAllocatedBytes, " +
                "sync=${windowSync[bestWindow]}, proc=${windowProc[bestWindow]}, " +
                "eval=${windowEval[bestWindow]}, pose=${windowPose[bestWindow]}; " +
                "allWindows=${windowTotals.contentToString()}, probeOverhead=$probeOverhead)",
            0L,
            minAllocatedBytes,
        )
    }

    @Test
    fun computePoseIntoAndAnimeshPoseIntoApplyClampedPelvisOffsetAndResetClearsIt() {
        val workspace = AvatarPoseWorkspace()
        val baseline = AvatarRig.computePoseInto(workspace, avatarScaleZ = 2.4f)
        val basePelvisZ = baseline.pelvisZ
        val baseHeadZ = baseline.jointPosition("mHead").z

        val shifted = AvatarRig.computePoseInto(workspace, avatarScaleZ = 2.4f, pelvisOffsetZ = 0.15f)
        assertEquals(basePelvisZ + 0.15f, shifted.pelvisZ, 1e-5f)
        assertEquals(baseHeadZ + 0.15f, shifted.jointPosition("mHead").z, 1e-5f)

        val clampedHigh = AvatarRig.computePoseInto(workspace, avatarScaleZ = 2.4f, pelvisOffsetZ = 10f)
        assertEquals(basePelvisZ + 3.0f, clampedHigh.pelvisZ, 1e-5f)

        val nonFinite = AvatarRig.computePoseInto(workspace, avatarScaleZ = 2.4f, pelvisOffsetZ = Float.NaN)
        assertEquals(basePelvisZ, nonFinite.pelvisZ, 1e-5f)

        val reset = AvatarRig.resetWorkspaceToBindPose(workspace, avatarScaleZ = 2.4f)
        assertEquals(basePelvisZ, reset.pelvisZ, 1e-5f)

        // Animesh pose workspace
        val animeshBase = AvatarRig.computeAnimeshPoseInto(workspace)
        assertEquals(0f, animeshBase.pelvisZ, 1e-6f)
        val animeshBaseHeadZ = animeshBase.jointPosition("mHead").z

        val animeshShifted = AvatarRig.computeAnimeshPoseInto(workspace, pelvisOffsetZ = 0.25f)
        assertEquals(0.25f, animeshShifted.pelvisZ, 1e-5f)
        assertEquals(animeshBaseHeadZ + 0.25f, animeshShifted.jointPosition("mHead").z, 1e-5f)

        val animeshClamped = AvatarRig.computeAnimeshPoseInto(workspace, pelvisOffsetZ = -9.5f)
        assertEquals(-3.0f, animeshClamped.pelvisZ, 1e-5f)

        val animeshNaN = AvatarRig.computeAnimeshPoseInto(workspace, pelvisOffsetZ = Float.POSITIVE_INFINITY)
        assertEquals(0f, animeshNaN.pelvisZ, 1e-6f)
    }

    @Test
    fun pelvisPositionWeightBlendingMatchesBetweenEvaluateAndEvaluateInto() {
        val idLow = UUID(9L, 1L)
        val idHigh = UUID(9L, 2L)
        val anims = mapOf(
            idLow to testAnim(
                basePriority = 2,
                duration = 2.0f,
                loop = true,
                easeIn = 1.0f,
                easeOut = 1.0f,
                joints = listOf(
                    KeyframeAnim.JointTrack(
                        name = "mPelvis",
                        priority = 2,
                        rotations = emptyList(),
                        positions = listOf(KeyframeAnim.PosKey(0f, Vec3(0f, 0f, -0.08f))),
                    ),
                ),
            ),
            idHigh to testAnim(
                basePriority = 4,
                duration = 2.0f,
                loop = true,
                easeIn = 0.8f,
                easeOut = 0.8f,
                joints = listOf(
                    KeyframeAnim.JointTrack(
                        name = "mPelvis",
                        priority = 4,
                        rotations = emptyList(),
                        positions = listOf(KeyframeAnim.PosKey(0f, Vec3(0f, 0f, -0.18f))),
                    ),
                ),
            ),
        )
        val resolve: (UUID) -> KeyframeAnim? = { anims[it] }
        val legacyPlayer = AnimationPlayer()
        val flatPlayer = AnimationPlayer()
        val workspace = AvatarPoseWorkspace()

        fun stepAndAssert(label: String, activeIds: List<UUID>, nowSec: Float, motion: AvatarMotionPose) {
            legacyPlayer.syncActive(activeIds, nowSec)
            flatPlayer.syncActive(activeIds, nowSec)

            val procedural = AvatarRig.proceduralLocalRotations(motion, nowSec)
            val blended = legacyPlayer.evaluate(nowSec, baseRotations = procedural, resolve = resolve)
            val expected = AvatarRig.computePose(
                avatarScaleZ = AvatarRig.REST_HEIGHT,
                motion = motion,
                phaseSeconds = nowSec,
                blendedPose = blended,
            )

            AvatarRig.writeProceduralLocalRotationsInto(workspace, motion, nowSec)
            val applied = flatPlayer.evaluateInto(nowSec, workspace, resolve)
            assertEquals("$label: hasActiveKeyframeTracks", blended.hasActiveKeyframeTracks, applied)
            assertEquals("$label: positionWeights count", blended.positionWeights.size, workspace.animPosCount)
            for (k in 0 until workspace.animPosCount) {
                val jointName = AvatarRig.JOINTS[workspace.animPosJointIndices[k]].name
                assertEquals(
                    "$label: positionWeight parity for $jointName",
                    blended.positionWeights[jointName] ?: -1f,
                    workspace.animPosWeights[k],
                    1e-5f,
                )
            }

            val actual = AvatarRig.computePoseInto(
                workspace = workspace,
                avatarScaleZ = AvatarRig.REST_HEIGHT,
                motion = motion,
                phaseSeconds = nowSec,
                useWorkspaceAnim = true,
            )
            assertPoseEquals(expected, actual, label, eps = 1e-5f)
        }

        // Partial ease-in frames on SIT posture.
        stepAndAssert("ease-in-25", listOf(idLow), nowSec = 0.0f, motion = AvatarMotionPose.SIT)
        stepAndAssert("ease-in-25-eval", listOf(idLow), nowSec = 0.25f, motion = AvatarMotionPose.SIT)
        stepAndAssert("ease-in-50", listOf(idLow), nowSec = 0.50f, motion = AvatarMotionPose.SIT)
        stepAndAssert("ease-in-full", listOf(idLow), nowSec = 1.00f, motion = AvatarMotionPose.SIT)
        // Priority cross-fade with high-priority track easing in on CROUCH posture.
        stepAndAssert("layered-start", listOf(idLow, idHigh), nowSec = 1.00f, motion = AvatarMotionPose.CROUCH)
        stepAndAssert("layered-mid", listOf(idLow, idHigh), nowSec = 1.40f, motion = AvatarMotionPose.CROUCH)
        // Ease-out all tracks on SIT_GROUND posture.
        stepAndAssert("ease-out-start", emptyList(), nowSec = 1.80f, motion = AvatarMotionPose.SIT_GROUND)
        stepAndAssert("ease-out-mid", emptyList(), nowSec = 2.30f, motion = AvatarMotionPose.SIT_GROUND)
        stepAndAssert("ease-out-expired", emptyList(), nowSec = 2.90f, motion = AvatarMotionPose.SIT_GROUND)
    }
}
