package app.linkpoint.core

import app.linkpoint.core.image.EquirectangularStitcher
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AnimDecoder
import app.linkpoint.core.scene.AnimationPlayer
import app.linkpoint.core.scene.AreaSearchEngine
import app.linkpoint.core.scene.AreaSearchQuery
import app.linkpoint.core.scene.AvatarComplexity
import app.linkpoint.core.scene.AvatarRenderOverride
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FlexibleParams
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.KeyframeAnim
import app.linkpoint.core.scene.LightParams
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureAnimParams
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.core.scene.WorldPicker
import app.linkpoint.core.tools.RlvaEffect
import app.linkpoint.core.tools.RlvaEngine
import app.linkpoint.core.tools.RlvaOwnerVerificationMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt

class ViewerParityTest {

    @Test
    fun animDecoderRoundTripAndKeyframeSampling() {
        val rot90 = Quat(0f, 0f, 0.70710677f, 0.70710677f)
        val original = KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 4,
            duration = 2.0f,
            emoteName = "",
            loopInPoint = 0f,
            loopOutPoint = 2.0f,
            loop = true,
            easeInDuration = 0.25f,
            easeOutDuration = 0.25f,
            handPose = 1,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mTorso",
                    priority = 4,
                    rotations = listOf(
                        KeyframeAnim.RotKey(0f, Quat.IDENTITY),
                        KeyframeAnim.RotKey(2.0f, rot90),
                    ),
                    positions = listOf(
                        KeyframeAnim.PosKey(0f, Vec3(0f, 0f, 0f)),
                        KeyframeAnim.PosKey(2.0f, Vec3(0f, 0f, 0.4f)),
                    ),
                ),
            ),
        )

        val encoded = AnimDecoder.encode(original)
        val decoded = AnimDecoder.decode(encoded)

        assertEquals(4, decoded.basePriority)
        assertEquals(2.0f, decoded.duration, 1e-4f)
        assertTrue(decoded.loop)
        assertEquals(1, decoded.joints.size)
        assertEquals("mTorso", decoded.joints[0].name)

        val midPos = decoded.samplePosition(decoded.joints[0], 1.0f)!!
        assertEquals(0.2f, midPos.z, 0.02f)

        val midRot = decoded.sampleRotation(decoded.joints[0], 1.0f)!!
        assertTrue(midRot.z > 0.25f && midRot.z < 0.55f)
    }

    @Test
    fun animationPlayerPriorityOverridesLowerTrack() {
        val lowId = UUID.randomUUID()
        val highId = UUID.randomUUID()
        val lowAnim = KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 1,
            duration = 1f,
            emoteName = "",
            loopInPoint = 0f,
            loopOutPoint = 1f,
            loop = true,
            easeInDuration = 0f,
            easeOutDuration = 0f,
            handPose = 0,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mHead",
                    priority = 1,
                    rotations = listOf(KeyframeAnim.RotKey(0f, Quat(0f, 0f, 0.5f, 0.8660254f))),
                    positions = emptyList(),
                ),
            ),
        )
        val highAnim = KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 4,
            duration = 1f,
            emoteName = "",
            loopInPoint = 0f,
            loopOutPoint = 1f,
            loop = true,
            easeInDuration = 0f,
            easeOutDuration = 0f,
            handPose = 0,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mHead",
                    priority = 4,
                    rotations = listOf(KeyframeAnim.RotKey(0f, Quat(0.70710677f, 0f, 0f, 0.70710677f))),
                    positions = emptyList(),
                ),
            ),
        )

        val player = AnimationPlayer()
        player.syncActive(listOf(lowId, highId), nowSec = 0f)
        val pose = player.evaluate(nowSec = 0.5f) { id ->
            when (id) {
                lowId -> lowAnim
                highId -> highAnim
                else -> null
            }
        }

        val headRot = pose.rotations["mHead"]
        assertNotNull(headRot)
        assertTrue("Higher priority track should dominate mHead rotation", headRot!!.x > 0.65f)
    }

    @Test
    fun visualParamsMorphsCollisionVolumesAndRoundTripsSliders() {
        val base = VisualParams.defaultParams()
        assertEquals(249, VisualParams.STANDARD_PARAM_COUNT)
        assertEquals(249, VisualParams.TRANSMITTED_PARAM_IDS.size)
        assertEquals(249, base.size)
        assertEquals(83, VisualParams.EDITABLE_SLIDERS.size)
        assertEquals(
            listOf("Body", "Torso", "Legs", "Head", "Eyes", "Ears", "Nose", "Mouth", "Chin"),
            VisualParams.SHAPE_CATEGORIES,
        )

        // Verify exact ID-sorted group="0" wire indices from avatar_lad.xml.
        val expectedIndices = mapOf(
            33 to VisualParams.IDX_HEIGHT,
            34 to VisualParams.IDX_BODY_THICKNESS,
            36 to VisualParams.IDX_SHOULDER_WIDTH,
            37 to VisualParams.IDX_HIP_WIDTH,
            38 to VisualParams.IDX_TORSO_LENGTH,
            80 to VisualParams.IDX_MALE,
            105 to VisualParams.IDX_BREAST_SIZE,
            157 to VisualParams.IDX_BELLY_SIZE,
            507 to VisualParams.IDX_BREAST_BUOYANCY,
            515 to VisualParams.IDX_FOOT_SIZE,
            637 to VisualParams.IDX_BODY_FAT,
            675 to VisualParams.IDX_HAND_SIZE,
            676 to VisualParams.IDX_LOVE_HANDLES,
            682 to VisualParams.IDX_HEAD_SIZE,
            683 to VisualParams.IDX_NECK_THICKNESS,
            684 to VisualParams.IDX_BREAST_CLEAVAGE,
            685 to VisualParams.IDX_PECTORALS,
            692 to VisualParams.IDX_LEG_LENGTH,
            693 to VisualParams.IDX_ARM_LENGTH,
            753 to VisualParams.IDX_SADDLEBAGS,
            756 to VisualParams.IDX_NECK_LENGTH,
            795 to VisualParams.IDX_BUTT_SIZE,
            841 to VisualParams.IDX_KNEE_ANGLE,
            842 to VisualParams.IDX_HIP_LENGTH,
            879 to VisualParams.IDX_PACKAGE,
            11001 to VisualParams.IDX_HOVER,
        )
        val byId = VisualParams.EDITABLE_SLIDERS.associateBy { it.id }
        for ((paramId, wireIdx) in expectedIndices) {
            val spec = byId[paramId]
            assertNotNull("Missing slider spec for avatar_lad param id=$paramId", spec)
            assertEquals("Wire index mismatch for param id=$paramId", wireIdx, spec!!.paramIndex)
            assertEquals("wireIndexForParamId mismatch for param id=$paramId", wireIdx, VisualParams.wireIndexForParamId(paramId))
        }
        assertEquals(VisualParams.IDX_HIP_LENGTH, VisualParams.IDX_WAIST_HEIGHT)

        // Round-trip writeSlider/readSlider across all 83 sliders.
        for (spec in VisualParams.EDITABLE_SLIDERS) {
            val written = VisualParams.writeSlider(base, spec, 0.80f)
            assertEquals(VisualParams.STANDARD_PARAM_COUNT, written.size)
            assertEquals("Round-trip mismatch for ${spec.label} (id=${spec.id})", 0.80f, VisualParams.readSlider(written, spec), 0.01f)
        }

        // Verify breast slider expands LEFT_PEC collision volume.
        val breastSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_BREAST_SIZE }
        val updated = VisualParams.writeSlider(base, breastSpec, 0.95f)
        assertEquals(0.95f, VisualParams.readSlider(updated, breastSpec), 0.02f)

        val morph = VisualParams.decode(updated)
        val pecScale = morph.scaleFor("LEFT_PEC")
        assertTrue("Increasing chest slider should expand LEFT_PEC collision volume (got $pecScale)", pecScale.x > 1.25f)

        // Byte 50 is Hair Sides (id 134) and must NEVER alter pelvis height in AvatarRig.computePose.
        val hairSidesLow = base.copyOf().also { it[50] = 0.toByte() }
        val hairSidesHigh = base.copyOf().also { it[50] = 255.toByte() }
        val poseBase = AvatarRig.computePose(avatarScaleZ = 1.80f, hoverZ = 0.12f, shapeMorph = VisualParams.decode(base))
        val poseLow = AvatarRig.computePose(avatarScaleZ = 1.80f, hoverZ = 0.12f, shapeMorph = VisualParams.decode(hairSidesLow))
        val poseHigh = AvatarRig.computePose(avatarScaleZ = 1.80f, hoverZ = 0.12f, shapeMorph = VisualParams.decode(hairSidesHigh))
        assertEquals(poseBase.pelvisZ, poseLow.pelvisZ, 1e-5f)
        assertEquals(poseBase.pelvisZ, poseHigh.pelvisZ, 1e-5f)
        assertEquals(poseBase.jointPosition("mPelvis").z, poseHigh.jointPosition("mPelvis").z, 1e-5f)

        // Pelvis Z must respond solely to avatarScaleZ and hoverZ (AppearanceHover), not extraHoverZ.
        val poseRaisedHover = AvatarRig.computePose(avatarScaleZ = 1.80f, hoverZ = 0.37f, shapeMorph = VisualParams.decode(hairSidesHigh))
        assertEquals(0.25f, poseRaisedHover.pelvisZ - poseHigh.pelvisZ, 1e-5f)

        // Verify decode handles arbitrary payload lengths safely (0, truncated, 218, 249).
        assertEquals(app.linkpoint.core.scene.AvatarShapeMorph.IDENTITY, VisualParams.decode(ByteArray(0)))
        assertNotNull(VisualParams.decode(ByteArray(10) { 128.toByte() }))
        assertNotNull(VisualParams.decode(ByteArray(218) { 128.toByte() }))
        assertNotNull(VisualParams.decode(ByteArray(249) { 128.toByte() }))
    }

    @Test
    fun bentoFacialSlidersDriveMFaceBonesAndRigContainsAll46FacialJoints() {
        val mFaceJointsInRig = app.linkpoint.core.scene.AvatarRig.JOINT_INDEX.keys.filter { it.startsWith("mFace") }
        assertEquals("AvatarRig must contain all 46 Bento mFace* joints", 46, mFaceJointsInRig.size)
        assertTrue("mFaceEyecornerInnerLeft" in app.linkpoint.core.scene.AvatarRig.JOINT_INDEX)
        assertTrue("mFaceEyecornerInnerRight" in app.linkpoint.core.scene.AvatarRig.JOINT_INDEX)

        val base = VisualParams.defaultParams()
        val baseMorph = VisualParams.decode(base)
        val byLabel = VisualParams.EDITABLE_SLIDERS.associateBy { it.label }

        val facialChecks = listOf(
            "Nose Size" to "mFaceNoseCenter",
            "Jaw Angle" to "mFaceJawShaper",
            "Eye Spacing" to "mFaceEyeLidUpperLeft",
            "Lip Width" to "mFaceLipCornerLeft",
            "Head Size" to "mHead",
        )
        for ((sliderLabel, expectedBone) in facialChecks) {
            val spec = byLabel[sliderLabel]
            assertNotNull("Missing slider '$sliderLabel'", spec)
            val morphed = VisualParams.decode(VisualParams.writeSlider(base, spec!!, 1.0f))
            val scaleChanged = morphed.scaleFor(expectedBone) != baseMorph.scaleFor(expectedBone)
            val offsetChanged = morphed.offsetFor(expectedBone) != baseMorph.offsetFor(expectedBone)
            assertTrue(
                "Slider '$sliderLabel' should modify bone '$expectedBone' (scale=${morphed.scaleFor(expectedBone)}, offset=${morphed.offsetFor(expectedBone)})",
                scaleChanged || offsetChanged,
            )
        }
    }

    @Test
    fun classicAvatarBodyMeshDeformsWithBodyVolumeAndFacialSliders() {
        val base = VisualParams.defaultParams()
        val basePose = app.linkpoint.core.scene.AvatarRig.computePose(1.8f, shapeMorph = VisualParams.decode(base))
        val baseFaces = app.linkpoint.core.scene.AvatarBodyMesh.skinFor(basePose)

        fun maxDelta(a: FloatArray, b: FloatArray): Float {
            var m = 0f
            for (i in a.indices) {
                val d = kotlin.math.abs(a[i] - b[i])
                if (d > m) m = d
            }
            return m
        }

        // Body-volume sliders deform FACE_UPPER and FACE_LOWER.
        val upperSliders = listOf("Breast Size", "Belly Size", "Love Handles", "Body Fat")
        for (label in upperSliders) {
            val spec = VisualParams.EDITABLE_SLIDERS.first { it.label == label }
            val morphedPose = app.linkpoint.core.scene.AvatarRig.computePose(
                1.8f,
                shapeMorph = VisualParams.decode(VisualParams.writeSlider(base, spec, 1.0f)),
            )
            val skinned = app.linkpoint.core.scene.AvatarBodyMesh.skinFor(morphedPose)
            val upperDiff = maxDelta(
                baseFaces[app.linkpoint.core.scene.AvatarBodyMesh.FACE_UPPER].positions,
                skinned[app.linkpoint.core.scene.AvatarBodyMesh.FACE_UPPER].positions,
            )
            assertTrue("Slider '$label' must visibly deform FACE_UPPER (maxDelta=$upperDiff)", upperDiff > 0.002f)
        }

        val lowerSliders = listOf("Butt Size", "Body Fat")
        for (label in lowerSliders) {
            val spec = VisualParams.EDITABLE_SLIDERS.first { it.label == label }
            val morphedPose = app.linkpoint.core.scene.AvatarRig.computePose(
                1.8f,
                shapeMorph = VisualParams.decode(VisualParams.writeSlider(base, spec, 1.0f)),
            )
            val skinned = app.linkpoint.core.scene.AvatarBodyMesh.skinFor(morphedPose)
            val lowerDiff = maxDelta(
                baseFaces[app.linkpoint.core.scene.AvatarBodyMesh.FACE_LOWER].positions,
                skinned[app.linkpoint.core.scene.AvatarBodyMesh.FACE_LOWER].positions,
            )
            assertTrue("Slider '$label' must visibly deform FACE_LOWER (maxDelta=$lowerDiff)", lowerDiff > 0.002f)
        }

        // Facial sliders deform front vertices of FACE_HEAD.
        val noseSpec = VisualParams.EDITABLE_SLIDERS.first { it.label == "Nose Size" }
        val nosePose = app.linkpoint.core.scene.AvatarRig.computePose(
            1.8f,
            shapeMorph = VisualParams.decode(VisualParams.writeSlider(base, noseSpec, 1.0f)),
        )
        val noseFaces = app.linkpoint.core.scene.AvatarBodyMesh.skinFor(nosePose)
        val headDiff = maxDelta(
            baseFaces[app.linkpoint.core.scene.AvatarBodyMesh.FACE_HEAD].positions,
            noseFaces[app.linkpoint.core.scene.AvatarBodyMesh.FACE_HEAD].positions,
        )
        assertTrue("Slider 'Nose Size' must deform FACE_HEAD front vertices (maxDelta=$headDiff)", headDiff > 0.001f)
    }

    @Test
    fun visualParamsShortLegacyPayloadPreservesBytesOnWriteSlider() {
        val legacy218 = ByteArray(218) { 128.toByte() }.apply {
            this[VisualParams.IDX_HEIGHT] = 200.toByte()
        }
        val legacyMorph = VisualParams.decode(legacy218)
        assertTrue(legacyMorph.heightScale > 1.0f)

        val waistSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_WAIST_HEIGHT }
        val extended = VisualParams.writeSlider(legacy218, waistSpec, 0.75f)
        assertEquals(VisualParams.STANDARD_PARAM_COUNT, extended.size)
        assertEquals(200, extended[VisualParams.IDX_HEIGHT].toInt() and 0xFF)
        assertEquals(0.75f, VisualParams.readSlider(extended, waistSpec), 0.02f)
    }

    @Test
    fun worldPickerHitsClosestOrientedBox() {
        val scene = SceneStore()
        val nearObj = SimObject(
            localId = 10L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            position = Vec3(10f, 0f, 0f),
            scale = Vec3(2f, 2f, 2f),
            rotation = Quat.IDENTITY,
        )
        val farObj = SimObject(
            localId = 20L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            position = Vec3(25f, 0f, 0f),
            scale = Vec3(2f, 2f, 2f),
            rotation = Quat.IDENTITY,
        )
        scene.putForTest(nearObj)
        scene.putForTest(farObj)

        val ray = WorldPicker.centerRay(eye = Vec3(0f, 0f, 0f), lookAt = Vec3(10f, 0f, 0f))
        val hit = WorldPicker.pick(ray, scene)
        assertNotNull(hit)
        assertEquals(10L, hit!!.obj.localId)
        assertTrue(hit.distance in 8.5f..9.5f)
    }

    @Test
    fun cameraRigModesStereoEyesAndCubemapPoses() {
        val rig = CameraRig()
        val avatarPos = Vec3(128f, 128f, 25f)

        val orbitPose = rig.resolveMono(avatarPos)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertTrue(orbitPose.eye.x < avatarPos.x)

        rig.toggleMouselook()
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        val mlPose = rig.resolveMono(avatarPos)
        assertEquals(avatarPos.z + 1.62f, mlPose.eye.z, 1e-3f)

        val (left, right) = rig.resolveStereoEyes(avatarPos)
        val ipd = sqrt(
            (right.eye.x - left.eye.x) * (right.eye.x - left.eye.x) +
                (right.eye.y - left.eye.y) * (right.eye.y - left.eye.y) +
                (right.eye.z - left.eye.z) * (right.eye.z - left.eye.z),
        )
        assertEquals(rig.stereo.ipdMeters, ipd, 1e-3f)

        val faces = rig.cubemapPoses(avatarPos)
        assertEquals(6, faces.size)
        assertTrue(faces.all { it.fovYDegrees == 90f })

        val bm = CameraBookmark("b1", "Hero", yaw = 1.2f, pitch = 0.5f, distance = 12f, fovDegrees = 45f, mode = CameraMode.ORBIT)
        rig.applyBookmark(bm)
        assertEquals(45f, rig.fovDegrees, 1e-3f)
        assertEquals(12f, rig.distance, 1e-3f)
    }

    @Test
    fun frustumCullerAcceptsVisibleAndRejectsBehindCamera() {
        val rig = CameraRig()
        val pose = rig.resolveMono(Vec3(128f, 128f, 25f))
        val frustum = FrustumCuller.fromCamera(pose, aspect = 16f / 9f, near = 0.2f, far = 256f)

        assertTrue(frustum.intersectsSphere(Vec3(128f, 128f, 26.6f), 1.5f))
        assertFalse(frustum.intersectsSphere(Vec3(80f, 128f, 25f), 1.0f))
    }

    @Test
    fun dynamicTextureAnimAndFlexibleDeformWork() {
        val anim = TextureAnimParams(
            mode = TextureAnimParams.ANIM_ON or TextureAnimParams.SMOOTH or TextureAnimParams.LOOP,
            face = -1,
            sizeX = 1,
            sizeY = 1,
            start = 0f,
            length = 1f,
            rate = 0.5f,
        )
        assertTrue(anim.isEnabled)
        assertTrue(anim.appliesToFace(0))
        val base = FaceAppearance(UUID(0L, 0L), floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)
        val shifted = anim.applyTo(base, 0, timeSeconds = 1.0f)
        assertTrue(abs(shifted.offsetU - base.offsetU) > 0.1f)

        val flex = FlexibleParams(softness = 3, gravity = 0.5f, drag = 1.0f, wind = 1.5f, tension = 1.0f, force = Vec3(0.2f, 0f, 0f))
        val face = MeshFace(
            faceIndex = 0,
            positions = floatArrayOf(0f, 0f, -0.5f, 0f, 0f, 0.5f, 0.1f, 0f, 0.5f),
            normals = floatArrayOf(0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f),
            uvs = floatArrayOf(0f, 0f, 0f, 1f, 1f, 1f),
            indices = intArrayOf(0, 1, 2),
        )
        val deformed = flex.deformFace(face, timeSeconds = 1.2f)
        assertEquals(0f, deformed.positions[0], 1e-4f)
        assertTrue(abs(deformed.positions[3] - face.positions[3]) > 0.001f || abs(deformed.positions[4] - face.positions[4]) > 0.001f)
        assertFalse("flex deformation must update the lighting normals", face.normals.contentEquals(deformed.normals))
        for (i in 0 until deformed.vertexCount) {
            val x = deformed.normals[i * 3]
            val y = deformed.normals[i * 3 + 1]
            val z = deformed.normals[i * 3 + 2]
            assertEquals(1f, sqrt(x * x + y * y + z * z), 1e-4f)
        }
    }

    @Test
    fun rlvaIsOffByDefaultAndEnforcesWhenOptedIn() {
        val rlva = RlvaEngine()
        assertFalse("RLVa MUST be disabled by default", rlva.enabled)

        val collarId = UUID.randomUUID()
        val ignored = rlva.processCommand(collarId, "Collar", "@sit=n,version=2222")
        assertTrue(ignored.isEmpty())
        assertTrue(rlva.canSit())

        rlva.enabled = true
        val effects = rlva.processCommand(collarId, "Collar", "@sit=n,version=2222")
        assertFalse(rlva.canSit())
        assertTrue(effects.any { it is RlvaEffect.ReplyOnChannel && it.channel == 2222 })

        rlva.processCommand(collarId, "Collar", "@clear")
        assertTrue(rlva.canSit())
    }

    @Test
    fun rlvaOwnerVerificationModesEnforcePolicyAndRejectZeroUuid() {
        val agentId = UUID.randomUUID()
        val trustedOwnerId = UUID.randomUUID()
        val strangerOwnerId = UUID.randomUUID()
        val rlva = RlvaEngine(enabled = true)

        assertEquals(RlvaOwnerVerificationMode.OWNER_ONLY, rlva.ownerVerificationMode)
        assertTrue(rlva.isAuthorizedOwner(agentId, agentId))
        assertFalse(rlva.isAuthorizedOwner(trustedOwnerId, agentId))
        assertFalse(rlva.isAuthorizedOwner(RlvaEngine.NULL_UUID, agentId))
        assertFalse(rlva.isAuthorizedOwner(RlvaEngine.NULL_UUID, RlvaEngine.NULL_UUID))

        rlva.ownerVerificationMode = RlvaOwnerVerificationMode.TRUSTED_OWNERS
        rlva.setTrustedOwners(setOf(trustedOwnerId, RlvaEngine.NULL_UUID))
        assertFalse("NULL_UUID must never be retained in trustedOwners", RlvaEngine.NULL_UUID in rlva.trustedOwners())
        assertTrue(rlva.isAuthorizedOwner(agentId, agentId))
        assertTrue(rlva.isAuthorizedOwner(trustedOwnerId, agentId))
        assertFalse(rlva.isAuthorizedOwner(strangerOwnerId, agentId))
        assertFalse(rlva.isAuthorizedOwner(RlvaEngine.NULL_UUID, agentId))

        rlva.ownerVerificationMode = RlvaOwnerVerificationMode.ALLOW_ALL
        assertTrue(rlva.isAuthorizedOwner(agentId, agentId))
        assertTrue(rlva.isAuthorizedOwner(trustedOwnerId, agentId))
        assertTrue(rlva.isAuthorizedOwner(strangerOwnerId, agentId))
        assertTrue(rlva.isAuthorizedOwner(RlvaEngine.NULL_UUID, agentId))

        assertEquals(RlvaOwnerVerificationMode.OWNER_ONLY, RlvaOwnerVerificationMode.fromKey(null))
        assertEquals(RlvaOwnerVerificationMode.OWNER_ONLY, RlvaOwnerVerificationMode.fromKey("unknown"))
        assertEquals(RlvaOwnerVerificationMode.TRUSTED_OWNERS, RlvaOwnerVerificationMode.fromKey("trusted_owners"))
        assertEquals(RlvaOwnerVerificationMode.ALLOW_ALL, RlvaOwnerVerificationMode.fromKey("ALLOW_ALL"))
    }

    private fun rlvaChatPacket(
        fromName: String,
        objectFullId: UUID,
        ownerId: UUID,
        message: String,
    ): ByteArray = WireWriter()
        .str1(fromName)
        .uuid(objectFullId)
        .uuid(ownerId)
        .u8(2).u8(8).u8(1)
        .vec3(130f, 130f, 30f)
        .str2(message)
        .toByteArray()

    private fun chatRepliesOnChannel(sim: FakeSim, channel: Int): List<String> = sim.packets
        .filter { it.first == Msg.ChatFromViewer }
        .mapNotNull { (_, body) ->
            val r = WireReader(body)
            r.uuid()
            r.uuid()
            val msg = r.str2()
            r.u8() // type
            val ch = r.s32()
            if (ch == channel) msg else null
        }

    @Test
    fun rlvaOwnerVerificationPoliciesAndKillObjectCleanupOverLoopback() = runBlocking {
        FakeSim("Origin", 1000, 1001).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                val login = LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = UUID.randomUUID().toString(),
                    secureSessionId = "",
                    circuitCode = 42,
                    simIp = "127.0.0.1",
                    simPort = sim.socket.localPort,
                    seedCapability = "",
                    firstName = "Test",
                    lastName = "Resident",
                    regionX = sim.gridX * 256,
                    regionY = sim.gridY * 256,
                    message = "",
                    buddies = emptyList(),
                    inventoryRootId = null,
                    mfaHash = null,
                    raw = emptyMap(),
                )
                session.connect(login)
                val _ = session.region.awaitState(what = "Origin region") { it?.name == "Origin" }
                session.setRlvaEnabled(true)

                val objectLocalId = 77L
                val objectFullId = UUID.randomUUID()
                val foreignOwnerId = UUID.randomUUID()
                val trustedOwnerId = UUID.randomUUID()

                // Register the object in SceneStore so KillObject can map localId -> fullId.
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        ObjectPackets.full(ObjectSpec(localId = objectLocalId, fullId = objectFullId, position = Vec3(130f, 130f, 30f))),
                        reliable = true,
                    ),
                )
                val _ = session.scene.awaitObject(objectLocalId)

                // 1. OWNER_ONLY (default): foreign owner command is ignored (no restriction, no reply on channel 2222).
                val foreignCmd = "@sendchat=n,versionnum=2222"
                sim.inject(Outgoing(Msg.ChatFromSimulator, rlvaChatPacket("Foreign Prim", objectFullId, foreignOwnerId, foreignCmd), reliable = true))
                val _ = session.chat.awaitState(what = "foreign RLVa chat") { it.any { c -> c.text == foreignCmd } }
                delay(80)
                assertTrue("OWNER_ONLY must reject foreign owner @sendchat=n", session.rlva.canSendChat(0))
                assertTrue("OWNER_ONLY must not reply to foreign @versionnum=2222", chatRepliesOnChannel(sim, 2222).isEmpty())
                assertTrue(session.rlvaRestrictions.value.isEmpty())

                // 2. OWNER_ONLY accepts ownerId == agentId and Msg.KillObject releases restrictions + updates StateFlow.
                sim.inject(
                    Outgoing(
                        Msg.ChatFromSimulator,
                        rlvaChatPacket("Owned Prim", objectFullId, sim.agent, "@sendchat=n,setsphere=n,versionnum=2223"),
                        reliable = true,
                    ),
                )
                val _ = session.rlvaRestrictions.awaitState(what = "owned RLVa sendchat restriction") {
                    !session.rlva.canSendChat(0) && it.any { r -> r.objectId == objectFullId && r.behaviour == "sendchat" }
                }
                val _ = sim.awaitState(what = "RLVa reply on channel 2223") { f ->
                    chatRepliesOnChannel(f, 2223).firstOrNull()
                }
                assertTrue(session.rlvaRestrictions.value.any { it.objectId == objectFullId && it.behaviour == "sendchat" })
                assertTrue(session.rlvaVisionSphere.value.active)

                sim.inject(Outgoing(Msg.KillObject, ObjectPackets.kill(listOf(objectLocalId)), reliable = true))
                val _ = session.rlvaRestrictions.awaitState(what = "rlvaRestrictions cleared on KillObject") { it.isEmpty() }
                val _ = session.rlvaVisionSphere.awaitState(what = "rlvaVisionSphere cleared on KillObject") { !it.active }
                assertTrue(session.rlva.canSendChat(0))
                assertTrue("KillObject must update exposed rlvaRestrictions", session.rlvaRestrictions.value.isEmpty())
                assertFalse("KillObject must clear vision sphere state", session.rlvaVisionSphere.value.active)

                // 3. TRUSTED_OWNERS accepts allowlisted foreign owner and rejects unlisted foreign owner.
                session.setRlvaOwnerVerificationMode(RlvaOwnerVerificationMode.TRUSTED_OWNERS)
                session.setRlvaTrustedOwners(setOf(trustedOwnerId))

                val trustedObjLocalId = 78L
                val trustedObjFullId = UUID.randomUUID()
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        ObjectPackets.full(ObjectSpec(localId = trustedObjLocalId, fullId = trustedObjFullId, position = Vec3(131f, 130f, 30f))),
                        reliable = true,
                    ),
                )
                val _ = session.scene.awaitObject(trustedObjLocalId)

                val unlistedCmd = "@fly=n,versionnum=2224"
                sim.inject(Outgoing(Msg.ChatFromSimulator, rlvaChatPacket("Unlisted Prim", trustedObjFullId, foreignOwnerId, unlistedCmd), reliable = true))
                val _ = session.chat.awaitState(what = "unlisted RLVa chat") { it.any { c -> c.text == unlistedCmd } }
                delay(80)
                assertTrue("TRUSTED_OWNERS must reject unlisted foreign owner", session.rlva.canFly())
                assertTrue(chatRepliesOnChannel(sim, 2224).isEmpty())

                sim.inject(Outgoing(Msg.ChatFromSimulator, rlvaChatPacket("Trusted Prim", trustedObjFullId, trustedOwnerId, "@fly=n,versionnum=2225"), reliable = true))
                val _ = session.rlvaRestrictions.awaitState(what = "trusted RLVa fly restriction") { !session.rlva.canFly() && it.isNotEmpty() }
                val _ = sim.awaitState(what = "RLVa reply on channel 2225") { f ->
                    chatRepliesOnChannel(f, 2225).firstOrNull()
                }

                // KillObject still cleans up in TRUSTED_OWNERS mode.
                sim.inject(Outgoing(Msg.KillObject, ObjectPackets.kill(listOf(trustedObjLocalId)), reliable = true))
                val _ = session.rlvaRestrictions.awaitState(what = "trusted RLVa cleared on KillObject") { it.isEmpty() }
                assertTrue(session.rlva.canFly())
                assertTrue(session.rlvaRestrictions.value.isEmpty())

                // 4. ALLOW_ALL accepts foreign-owned commands, and KillObject still cleans up.
                session.setRlvaOwnerVerificationMode(RlvaOwnerVerificationMode.ALLOW_ALL)
                val anyObjLocalId = 79L
                val anyObjFullId = UUID.randomUUID()
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        ObjectPackets.full(ObjectSpec(localId = anyObjLocalId, fullId = anyObjFullId, position = Vec3(132f, 130f, 30f))),
                        reliable = true,
                    ),
                )
                val _ = session.scene.awaitObject(anyObjLocalId)

                sim.inject(Outgoing(Msg.ChatFromSimulator, rlvaChatPacket("Foreign Play Set", anyObjFullId, foreignOwnerId, "@sit=n,versionnum=2226"), reliable = true))
                val _ = session.rlvaRestrictions.awaitState(what = "ALLOW_ALL RLVa sit restriction") { !session.rlva.canSit() && it.isNotEmpty() }
                val _ = sim.awaitState(what = "RLVa reply on channel 2226") { f ->
                    chatRepliesOnChannel(f, 2226).firstOrNull()
                }

                sim.inject(Outgoing(Msg.KillObject, ObjectPackets.kill(listOf(anyObjLocalId)), reliable = true))
                val _ = session.rlvaRestrictions.awaitState(what = "ALLOW_ALL RLVa cleared on KillObject") { it.isEmpty() }
                assertTrue(session.rlva.canSit())
                assertTrue(session.rlvaRestrictions.value.isEmpty())

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun regionTransitionClearsNonAttachedRlvaRestrictionsWhilePreservingWornAttachments() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                val queues = ScriptedEventQueues()
                val http = FakeHttp { url, _ ->
                    val simName = url.removePrefix("http://caps.test/").substringBefore('/')
                    when {
                        url.endsWith("/seed") -> HttpResponse(200, Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/$simName/eq")).toByteArray())
                        url.endsWith("/eq") -> queues.queue(simName).pollResponse()
                        else -> HttpResponse(404, ByteArray(0))
                    }
                }
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                    val login = LoginResult(
                        agentId = west.agent.toString(),
                        sessionId = UUID.randomUUID().toString(),
                        secureSessionId = "",
                        circuitCode = 88,
                        simIp = "127.0.0.1",
                        simPort = west.socket.localPort,
                        seedCapability = "http://caps.test/west/seed",
                        firstName = "Test",
                        lastName = "Resident",
                        regionX = west.gridX * 256,
                        regionY = west.gridY * 256,
                        message = "",
                        buddies = emptyList(),
                        inventoryRootId = null,
                        mfaHash = null,
                        raw = emptyMap(),
                    )
                    session.connect(login)
                    val _ = session.region.awaitState(what = "West region") { it?.name == "West" }
                    session.setRlvaEnabled(true)

                    val rezzedFullId = UUID.randomUUID()
                    val wornCollarFullId = UUID.randomUUID()
                    session.scene.putForTest(
                        SimObject(
                            localId = 101L,
                            fullId = rezzedFullId,
                            attachmentPoint = 0,
                            pcode = PCode.PRIM,
                        ),
                    )
                    session.scene.putForTest(
                        SimObject(
                            localId = 102L,
                            fullId = wornCollarFullId,
                            attachmentPoint = 1, // chest attachment
                            pcode = PCode.PRIM,
                        ),
                    )

                    // Issue one restriction from the rezzed world object and one from the worn attachment.
                    west.inject(Outgoing(Msg.ChatFromSimulator, rlvaChatPacket("Rezzed Cage", rezzedFullId, west.agent, "@sendchat=n"), reliable = true))
                    west.inject(Outgoing(Msg.ChatFromSimulator, rlvaChatPacket("Worn Collar", wornCollarFullId, west.agent, "@fly=n"), reliable = true))
                    val _ = session.rlvaRestrictions.awaitState(what = "2 RLVa restrictions") {
                        !session.rlva.canSendChat(0) && !session.rlva.canFly() && it.size == 2
                    }
                    assertEquals(2, session.rlvaRestrictions.value.size)

                    // Cross into East region -> enterSimulator clears non-attached objects while keeping worn attachments.
                    queues.queue("west").enqueue(
                        mapOf(
                            "message" to "CrossedRegion",
                            "body" to mapOf(
                                "RegionData" to listOf(
                                    mapOf(
                                        "SimIP" to byteArrayOf(127, 0, 0, 1),
                                        "SimPort" to east.socket.localPort,
                                        "SeedCapability" to "http://caps.test/east/seed",
                                    ),
                                ),
                            ),
                        ),
                    )
                    val _ = session.region.awaitState(what = "East region") { it?.name == "East" }

                    assertTrue("Rezzed object @sendchat=n must clear on region crossing", session.rlva.canSendChat(0))
                    assertFalse("Worn attachment @fly=n must persist across region crossing", session.rlva.canFly())
                    assertEquals(1, session.rlvaRestrictions.value.size)
                    assertEquals(wornCollarFullId, session.rlvaRestrictions.value.single().objectId)

                    session.logout()
                } finally {
                    queues.closeAll()
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun avatarComplexityAndJellyDollEvaluation() {
        val avId = UUID.randomUUID()
        val avatar = SimObject(localId = 1L, fullId = avId, pcode = PCode.AVATAR)
        val heavyMeshAttachments = (1..25).map { idx ->
            SimObject(
                localId = 100L + idx,
                parentId = 1L,
                pcode = PCode.PRIM,
                sculpt = SculptInfo(UUID.randomUUID(), type = 5), // 5 = MESH
            )
        }

        val capped = AvatarComplexity.evaluate(avatar, heavyMeshAttachments, maxComplexity = 50_000)
        assertTrue(capped.score > 50_000)
        assertTrue(capped.isJellyDoll)

        val selfExempt = AvatarComplexity.evaluate(avatar, heavyMeshAttachments, maxComplexity = 50_000, isSelf = true)
        assertFalse("Own avatar must never become a JellyDoll", selfExempt.isJellyDoll)

        val overridden = AvatarComplexity.evaluate(
            avatar,
            heavyMeshAttachments,
            maxComplexity = 50_000,
            override = AvatarRenderOverride.ALWAYS_RENDER,
        )
        assertFalse(overridden.isJellyDoll)
    }

    @Test
    fun avatarComplexityUsesDecodedTriangleCountsToEnforceLowPresetCap() {
        val avId = UUID.randomUUID()
        val avatar = SimObject(localId = 1L, fullId = avId, pcode = PCode.AVATAR)
        val meshAttachment = SimObject(
            localId = 101L,
            parentId = 1L,
            pcode = PCode.PRIM,
            sculpt = SculptInfo(UUID.randomUUID(), type = 5), // MESH
        )

        // With the 1,800-triangle fallback, a single mesh attachment stays well below Low's 50,000 cap.
        val fallbackReport = AvatarComplexity.evaluate(
            avatar = avatar,
            bodyAttachments = listOf(meshAttachment),
            maxComplexity = 50_000,
        )
        assertFalse("Fallback 1,800 estimate should not trip 50,000 cap", fallbackReport.isJellyDoll)

        // Once decoded with 25,000 triangles, ARC exceeds 50,000 and triggers JellyDoll.
        val decodedReport = AvatarComplexity.evaluate(
            avatar = avatar,
            bodyAttachments = listOf(meshAttachment),
            triangleLookup = { 25_000 },
            maxComplexity = 50_000,
        )
        assertTrue("Decoded 25,000-tri mesh must exceed Low preset 50,000 cap", decodedReport.score > 50_000)
        assertTrue("Heavy decoded mesh must trigger JellyDoll on Low preset", decodedReport.isJellyDoll)

        val selfExempt = AvatarComplexity.evaluate(
            avatar = avatar,
            bodyAttachments = listOf(meshAttachment),
            triangleLookup = { 25_000 },
            maxComplexity = 50_000,
            isSelf = true,
        )
        assertFalse("Self avatar must never JellyDoll even with heavy decoded mesh", selfExempt.isJellyDoll)
    }

    @Test
    fun areaSearchFiltersByTextScriptedAndDistance() {
        val scene = SceneStore()
        val lamp = SimObject(
            localId = 50L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            position = Vec3(132f, 128f, 25f),
            text = "Magic Lamp",
            updateFlags = 0x00000004L, // scripted
            light = LightParams.DEFAULT,
        )
        val rock = SimObject(
            localId = 51L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            position = Vec3(160f, 128f, 25f),
            text = "Plain Rock",
        )
        scene.putForTest(lamp)
        scene.putForTest(rock)

        val hits = AreaSearchEngine.search(
            scene = scene,
            referencePos = Vec3(128f, 128f, 25f),
            query = AreaSearchQuery(text = "magic", onlyScripted = true, onlyLights = true),
        )
        assertEquals(1, hits.size)
        assertEquals(50L, hits[0].localId)
    }

    @Test
    fun equirectangularStitcherAndGpanoXmpInjection() {
        val faceSize = 8
        val solidFaces = List(6) { idx ->
            ByteArray(faceSize * faceSize * 4) { i ->
                when (i % 4) {
                    0 -> (40 * idx).toByte()
                    1 -> 120.toByte()
                    2 -> 200.toByte()
                    else -> 255.toByte()
                }
            }
        }
        val stitched = EquirectangularStitcher.stitch(solidFaces, faceSize, outWidth = 32, outHeight = 16)
        assertEquals(32 * 16 * 4, stitched.size)

        val xmp = EquirectangularStitcher.buildGpanoXmp(2048, 1024)
        assertTrue(xmp.contains("GPano:ProjectionType>equirectangular"))

        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        val injected = EquirectangularStitcher.injectXmpIntoJpeg(fakeJpeg, xmp)
        assertTrue(injected.size > fakeJpeg.size)
        assertEquals(0xFF.toByte(), injected[0])
        assertEquals(0xD8.toByte(), injected[1])
        assertEquals(0xFF.toByte(), injected[2])
        assertEquals(0xE1.toByte(), injected[3])
    }

    @Test
    fun concurrentMediaMapMutationsRemainThreadSafe(): Unit = runBlocking {
        FakeSim("MediaSim", 1000, 1001).use { sim ->
            val http = FakeHttp { url, body ->
                when {
                    url.endsWith("/seed") -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "EventQueueGet" to "http://caps.test/eq",
                                "ObjectMedia" to "http://caps.test/media",
                            ),
                        ).toByteArray(),
                    )

                    url.endsWith("/media") -> {
                        val req = Llsd.parseXml(body) as? Map<*, *>
                        val version = req?.get("media_version") as? String ?: "x-mv:0000000001/${UUID(0, 1)}"
                        val resp = mapOf(
                            "media_version" to version,
                            "object_media_data" to listOf(
                                mapOf(
                                    "home_url" to "https://example.com/media",
                                    "current_url" to "https://example.com/media",
                                    "auto_play" to true,
                                    "width_pixels" to 64,
                                    "height_pixels" to 64,
                                ),
                            ),
                        )
                        HttpResponse(200, Llsd.toXml(resp).toByteArray())
                    }

                    url.endsWith("/eq") -> {
                        Thread.sleep(30)
                        HttpResponse(499, ByteArray(0))
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                val login = LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = UUID.randomUUID().toString(),
                    secureSessionId = "",
                    circuitCode = 91,
                    simIp = "127.0.0.1",
                    simPort = sim.socket.localPort,
                    seedCapability = "http://caps.test/seed",
                    firstName = "Test",
                    lastName = "Resident",
                    regionX = sim.gridX * 256,
                    regionY = sim.gridY * 256,
                    message = "",
                    buddies = emptyList(),
                    inventoryRootId = null,
                    mfaHash = null,
                    raw = emptyMap(),
                )
                session.connect(login)
                val _ = session.capabilities.awaitStateValue(what = "ObjectMedia cap") { it["ObjectMedia"] }

                val mediaObjectIds = (1..8).map { idx ->
                    val id = UUID(10L, idx.toLong())
                    sim.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            ObjectPackets.full(
                                ObjectSpec(
                                    localId = 500L + idx,
                                    fullId = id,
                                    position = Vec3(128f, 128f, 25f),
                                    mediaVersion = "x-mv:0000000001/$id",
                                ),
                            ),
                            reliable = true,
                        ),
                    )
                    id
                }
                val _ = session.scene.awaitSceneValue(what = "all 8 object media applied") {
                    if (mediaObjectIds.all { id -> it.findByFullId(id)?.mediaEntries?.isNotEmpty() == true }) true else null
                }
                val mediaJobsField = ViewerSession::class.java.getDeclaredField("mediaFetchJobs").apply { isAccessible = true }

                @Suppress("UNCHECKED_CAST")
                val inFlightMediaJobs = (mediaJobsField.get(session) as Map<UUID, kotlinx.coroutines.Job>).values.toList()
                inFlightMediaJobs.forEach { it.join() }
                assertTrue("Expected all media impls to be initialized", mediaObjectIds.all { session.mediaImplFor(it, 0) != null })

                val frame = ObjectMediaPlayback.MediaFrame(
                    textureWidth = 4,
                    textureHeight = 4,
                    dirtyX = 0,
                    dirtyY = 0,
                    dirtyWidth = 4,
                    dirtyHeight = 4,
                    rgba = ByteArray(4 * 4 * 4),
                )

                val workers = (0 until 6).map { worker ->
                    async(Dispatchers.Default) {
                        repeat(60) { iter ->
                            val id = mediaObjectIds[(worker + iter) % mediaObjectIds.size]
                            when (iter % 6) {
                                0 -> session.playObjectMedia(id, 0)

                                1 -> {
                                    val _ = session.submitMediaFrame(id, 0, frame)
                                }

                                2 -> session.markMediaTextureCreated(id, 0)

                                3 -> session.seekObjectMedia(id, 0, iter.toFloat())

                                4 -> session.navigateObjectMedia(id, 0, "https://example.com/v$iter", "text/html")

                                else -> {
                                    val _ = session.mediaImplsSnapshot()
                                    val _ = session.drainMediaFrames()
                                }
                            }
                            if (worker == 0 && iter % 10 == 0) {
                                val nextSeq = (iter / 10) + 2
                                val ver = "x-mv:${nextSeq.toString().padStart(10, '0')}/$id"
                                sim.inject(
                                    Outgoing(
                                        Msg.ObjectUpdate,
                                        ObjectPackets.full(
                                            ObjectSpec(
                                                localId = 500L + ((worker + iter) % mediaObjectIds.size) + 1,
                                                fullId = id,
                                                position = Vec3(128f, 128f, 25f),
                                                mediaVersion = ver,
                                            ),
                                        ),
                                        reliable = true,
                                    ),
                                )
                            }
                        }
                    }
                }
                workers.awaitAll()
                assertTrue(session.mediaImplsSnapshot().isNotEmpty())
                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun concurrentEnableChildWithImmediatePacketsCreatesOnlyOneActiveCircuit(): Unit = runBlocking {
        FakeSim("RootSim", 1000, 1001).use { rootSim ->
            FakeSim("NeighborSim", 1001, 1001).use { neighborSim ->
                val createdCircuits = CopyOnWriteArrayList<Circuit>()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val session = ViewerSession(
                        http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) },
                        scope = scope,
                        circuitFactory = { s, h, p ->
                            Circuit(
                                scope = s,
                                remote = InetSocketAddress(InetAddress.getByName(h), p),
                                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                            ).also { createdCircuits += it }
                        },
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    )
                    val login = LoginResult(
                        agentId = rootSim.agent.toString(),
                        sessionId = UUID.randomUUID().toString(),
                        secureSessionId = "",
                        circuitCode = 92,
                        simIp = "127.0.0.1",
                        simPort = rootSim.socket.localPort,
                        seedCapability = "",
                        firstName = "Test",
                        lastName = "Resident",
                        regionX = rootSim.gridX * 256,
                        regionY = rootSim.gridY * 256,
                        message = "",
                        buddies = emptyList(),
                        inventoryRootId = null,
                        mfaHash = null,
                        raw = emptyMap(),
                    )
                    session.connect(login)
                    val _ = session.region.awaitStateValue(what = "RootSim region") { it?.takeIf { r -> r.name == "RootSim" } }

                    val startGate = CountDownLatch(1)
                    val callers = (1..8).map {
                        async(Dispatchers.Default) {
                            assertTrue(startGate.await(5, TimeUnit.SECONDS))
                            session.enableChild("127.0.0.1", neighborSim.socket.localPort, circuitCode = 92)
                        }
                    }
                    startGate.countDown()
                    callers.awaitAll()

                    val _ = neighborSim.awaitPacket(Msg.UseCircuitCode)
                    neighborSim.inject(
                        Outgoing(
                            Msg.RegionHandshake,
                            WireWriter().u32(0).u8(13).str1("NeighborSim").uuid(UUID.randomUUID()).bool(false).f32(20f).f32(1f).uuid(UUID.randomUUID())
                                .also { w ->
                                    repeat(4) { w.uuid(UUID(0, 0)) }
                                    repeat(4) { w.uuid(UUID(9, it.toLong())) }
                                    repeat(4) { w.f32(10f + it) }
                                    repeat(4) { w.f32(40f) }
                                }.toByteArray(),
                            reliable = true,
                        ),
                    )
                    val _ = neighborSim.awaitPacket(Msg.RegionHandshakeReply)
                    val neighborCircuits = createdCircuits.filter { it.remote.port == neighborSim.socket.localPort }
                    assertTrue(neighborCircuits.isNotEmpty())
                    val openNeighborCircuits = neighborCircuits.filter { !it.isClosed && !it.isSocketClosed }
                    assertEquals("Exactly one child circuit must remain open for a given neighbour key", 1, openNeighborCircuits.size)
                    val duplicateCircuits = neighborCircuits.filter { it !== openNeighborCircuits.single() }
                    assertTrue(duplicateCircuits.all { it.isClosed && it.isSocketClosed })

                    session.logout()
                } finally {
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun enterSimulatorCancellationClosesBothFreshAndPreviousCircuits(): Unit = runBlocking {
        FakeSim("OriginSim", 1000, 1001).use { originSim ->
            DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { silentDest ->
                val createdCircuits = CopyOnWriteArrayList<Circuit>()
                val circuitSignal = TestSignal()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val session = ViewerSession(
                        http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) },
                        scope = scope,
                        circuitFactory = { s, h, p ->
                            Circuit(
                                scope = s,
                                remote = InetSocketAddress(InetAddress.getByName(h), p),
                                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                            ).also {
                                createdCircuits += it
                                circuitSignal.signal()
                            }
                        },
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    )
                    val login = LoginResult(
                        agentId = originSim.agent.toString(),
                        sessionId = UUID.randomUUID().toString(),
                        secureSessionId = "",
                        circuitCode = 93,
                        simIp = "127.0.0.1",
                        simPort = originSim.socket.localPort,
                        seedCapability = "",
                        firstName = "Test",
                        lastName = "Resident",
                        regionX = originSim.gridX * 256,
                        regionY = originSim.gridY * 256,
                        message = "",
                        buddies = emptyList(),
                        inventoryRootId = null,
                        mfaHash = null,
                        raw = emptyMap(),
                    )
                    session.connect(login)
                    val _ = session.region.awaitStateValue(what = "OriginSim region") { it?.takeIf { r -> r.name == "OriginSim" } }
                    assertEquals(1, createdCircuits.size)
                    val previousCircuit = createdCircuits[0]
                    assertFalse(previousCircuit.isClosed)

                    // Cancel only the enterSimulator coroutine while session scope stays active.
                    val switchJob = scope.launch {
                        session.enterSimulator(
                            ip = "127.0.0.1",
                            port = silentDest.localPort,
                            seedCapability = "",
                            timeoutMs = 15_000L,
                            circuitCode = 93,
                            startCapabilities = false,
                        )
                    }
                    val freshCircuit = circuitSignal.awaitValue(what = "second circuit created") { createdCircuits.getOrNull(1) }

                    switchJob.cancelAndJoin()

                    assertTrue("Fresh circuit must be closed when enterSimulator is cancelled", freshCircuit.isClosed)
                    assertTrue("Fresh socket must be closed when enterSimulator is cancelled", freshCircuit.isSocketClosed)
                    assertTrue("Previous circuit must be closed when enterSimulator is cancelled", previousCircuit.isClosed)
                    assertTrue("Previous socket must be closed when enterSimulator is cancelled", previousCircuit.isSocketClosed)

                    session.logout()
                } finally {
                    scope.cancel()
                }
            }
        }
    }
}
