package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CameraSnapAngle
import app.linkpoint.core.scene.CameraSnapPreset
import app.linkpoint.core.scene.FollowCamController
import app.linkpoint.core.scene.FollowCamParam
import app.linkpoint.core.scene.FollowCamParams
import app.linkpoint.core.scene.FollowCamSourceStack
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Unit and session-integration tests for scripted follow-camera packets
 * (`SetFollowCamProperties` Low 159, `ClearFollowCamProperties` Low 160),
 * [FollowCamSourceStack], [FollowCamController], [CameraRig] integration,
 * RLVa distance bounds, mouselook/reset precedence, and lifecycle resets.
 */
class FollowCamTest {

    private fun setFollowCamBody(objectId: UUID, vararg props: Pair<Int, Float>): ByteArray {
        val w = WireWriter().uuid(objectId).u8(props.size)
        for ((type, value) in props) {
            w.s32(type).f32(value)
        }
        return w.toByteArray()
    }

    private fun clearFollowCamBody(objectId: UUID): ByteArray = WireWriter().uuid(objectId).toByteArray()

    // ---- Wire protocol & sanitization -----------------------------------------------------------

    @Test
    fun followCamWireIdsAndPacketFramingMatchMessageTemplate() {
        // message_template.msg:
        //   SetFollowCamProperties   Low 159 Trusted Unencoded (0xFFFF009F)
        //   ClearFollowCamProperties Low 160 Trusted Unencoded (0xFFFF00A0)
        val wire159 = 0xFFFF009FL.toInt()
        val wire160 = 0xFFFF00A0L.toInt()
        assertEquals(wire159, Msg.SetFollowCamProperties)
        assertEquals(wire160, Msg.ClearFollowCamProperties)

        val objectId = UUID.randomUUID()
        val setBody = setFollowCamBody(
            objectId,
            FollowCamParam.ACTIVE to 1f,
            FollowCamParam.DISTANCE to 8.5f,
            FollowCamParam.PITCH to 15f,
        )
        val setPacket = PacketCodec.encode(1, 0, wire159, setBody)
        assertArrayEquals(
            byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x00, 0x9F.toByte()),
            setPacket.copyOfRange(6, 10),
        )
        val decodedSet = PacketCodec.decode(setPacket)
        val parsedSet = Messages.parse(decodedSet.messageId, decodedSet.body) as Incoming.SetFollowCamProperties
        assertEquals(objectId, parsedSet.objectId)
        assertEquals(3, parsedSet.properties.size)
        assertEquals(Incoming.FollowCamProperty(FollowCamParam.ACTIVE, 1f), parsedSet.properties[0])
        assertEquals(Incoming.FollowCamProperty(FollowCamParam.DISTANCE, 8.5f), parsedSet.properties[1])
        assertEquals(Incoming.FollowCamProperty(FollowCamParam.PITCH, 15f), parsedSet.properties[2])

        val clearPacket = PacketCodec.encode(2, 0, wire160, clearFollowCamBody(objectId))
        assertArrayEquals(
            byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x00, 0xA0.toByte()),
            clearPacket.copyOfRange(6, 10),
        )
        val decodedClear = PacketCodec.decode(clearPacket)
        val parsedClear = Messages.parse(decodedClear.messageId, decodedClear.body) as Incoming.ClearFollowCamProperties
        assertEquals(objectId, parsedClear.objectId)
    }

    @Test
    fun followCamDecodersGuardTruncatedPayloadsAndSanitizeNonFiniteFloats() {
        val objectId = UUID.randomUUID()

        // Truncated SetFollowCamProperties header (< 17 bytes) -> Unhandled
        assertTrue(Messages.parse(Msg.SetFollowCamProperties, ByteArray(16)) is Incoming.Unhandled)
        // Truncated CameraProperty entries (claims 2 entries = 16 bytes, only 8 bytes present) -> Unhandled
        val truncatedEntries = WireWriter()
            .uuid(objectId)
            .u8(2)
            .s32(FollowCamParam.DISTANCE)
            .f32(5f)
            .toByteArray()
        assertTrue(Messages.parse(Msg.SetFollowCamProperties, truncatedEntries) is Incoming.Unhandled)

        // Truncated ClearFollowCamProperties (< 16 bytes) -> Unhandled
        assertTrue(Messages.parse(Msg.ClearFollowCamProperties, ByteArray(15)) is Incoming.Unhandled)

        // Non-finite floats (NaN, +Inf, -Inf) are filtered out before creating Incoming.SetFollowCamProperties
        val mixedBody = setFollowCamBody(
            objectId,
            FollowCamParam.ACTIVE to 1f,
            FollowCamParam.DISTANCE to Float.NaN,
            FollowCamParam.PITCH to Float.POSITIVE_INFINITY,
            FollowCamParam.POSITION_LAG to Float.NEGATIVE_INFINITY,
            FollowCamParam.BEHINDNESS_ANGLE to 25f,
        )
        val parsed = Messages.parse(Msg.SetFollowCamProperties, mixedBody) as Incoming.SetFollowCamProperties
        assertEquals(2, parsed.properties.size)
        assertTrue(parsed.properties.all { it.value.isFinite() })
        assertEquals(FollowCamParam.ACTIVE, parsed.properties[0].type)
        assertEquals(FollowCamParam.BEHINDNESS_ANGLE, parsed.properties[1].type)
        assertEquals(25f, parsed.properties[1].value, 1e-6f)
    }

    // ---- Source stack ---------------------------------------------------------------------------

    @Test
    fun sourceStackMergesIncrementalUpdatesAndFallsBackOnClearOrDeactivate() {
        val stack = FollowCamSourceStack()
        val hudId = UUID.randomUUID()
        val seatId = UUID.randomUUID()

        // HUD configures distance first (inactive), then activates
        assertNull(stack.applyProperties(hudId, listOf(Incoming.FollowCamProperty(FollowCamParam.DISTANCE, 6f))))
        val hudActive = stack.applyProperties(
            hudId,
            listOf(
                Incoming.FollowCamProperty(FollowCamParam.ACTIVE, 1f),
                Incoming.FollowCamProperty(FollowCamParam.PITCH, 12f),
            ),
        )
        assertNotNull(hudActive)
        assertEquals(hudId, hudActive!!.sourceObjectId)
        assertEquals(6f, hudActive.distance, 1e-5f)
        assertEquals(12f, hudActive.pitchDegrees, 1e-5f)

        // Seat overrides camera on top of HUD
        val seatActive = stack.applyProperties(
            seatId,
            listOf(
                Incoming.FollowCamProperty(FollowCamParam.ACTIVE, 1f),
                Incoming.FollowCamProperty(FollowCamParam.DISTANCE, 14f),
            ),
        )
        assertEquals(seatId, seatActive!!.sourceObjectId)
        assertEquals(14f, seatActive.distance, 1e-5f)

        // Clearing seat restores HUD override intact
        val restored = stack.clearObject(seatId)
        assertNotNull(restored)
        assertEquals(hudId, restored!!.sourceObjectId)
        assertEquals(6f, restored.distance, 1e-5f)
        assertEquals(12f, restored.pitchDegrees, 1e-5f)

        // Deactivating HUD (ACTIVE = 0) yields null active snapshot
        assertNull(stack.applyProperties(hudId, listOf(Incoming.FollowCamProperty(FollowCamParam.ACTIVE, 0f))))
    }

    @Test
    fun sourceStackRetainObjectsPreservesOrderAndFallsBackWhenTopPruned() {
        val stack = FollowCamSourceStack()
        val hudId = UUID.randomUUID()
        val vehicleId = UUID.randomUUID()
        val stationaryId = UUID.randomUUID()

        val _ = stack.applyProperties(
            hudId,
            listOf(
                Incoming.FollowCamProperty(FollowCamParam.ACTIVE, 1f),
                Incoming.FollowCamProperty(FollowCamParam.DISTANCE, 6f),
            ),
        )
        val _ = stack.applyProperties(
            vehicleId,
            listOf(
                Incoming.FollowCamProperty(FollowCamParam.ACTIVE, 1f),
                Incoming.FollowCamProperty(FollowCamParam.DISTANCE, 12f),
            ),
        )
        val topBefore = stack.applyProperties(
            stationaryId,
            listOf(
                Incoming.FollowCamProperty(FollowCamParam.ACTIVE, 1f),
                Incoming.FollowCamProperty(FollowCamParam.DISTANCE, 20f),
            ),
        )
        assertEquals(stationaryId, topBefore!!.sourceObjectId)
        assertEquals(3, stack.size)

        // Prune stationary old-region source while keeping HUD and vehicle -> falls back to vehicle (most recent survivor).
        val afterPrune = stack.retainObjects(setOf(hudId, vehicleId))
        assertNotNull(afterPrune)
        assertEquals(vehicleId, afterPrune!!.sourceObjectId)
        assertEquals(12f, afterPrune.distance, 1e-5f)
        assertEquals(setOf(hudId, vehicleId), stack.objectIds())

        // Clearing vehicle falls back to HUD, confirming stack order was preserved.
        val afterClearVehicle = stack.clearObject(vehicleId)
        assertNotNull(afterClearVehicle)
        assertEquals(hudId, afterClearVehicle!!.sourceObjectId)
        assertEquals(6f, afterClearVehicle.distance, 1e-5f)
    }

    @Test
    fun sourceStackRetainObjectsEmptySetClearsAllAndHandlesInactiveSurvivors() {
        val stack = FollowCamSourceStack()
        val inactiveHudId = UUID.randomUUID()
        val activeStationaryId = UUID.randomUUID()

        assertNull(
            stack.applyProperties(
                inactiveHudId,
                listOf(
                    Incoming.FollowCamProperty(FollowCamParam.ACTIVE, 0f),
                    Incoming.FollowCamProperty(FollowCamParam.DISTANCE, 8f),
                ),
            ),
        )
        val activeTop = stack.applyProperties(
            activeStationaryId,
            listOf(
                Incoming.FollowCamProperty(FollowCamParam.ACTIVE, 1f),
                Incoming.FollowCamProperty(FollowCamParam.DISTANCE, 15f),
            ),
        )
        assertEquals(activeStationaryId, activeTop!!.sourceObjectId)

        // Retaining only the inactive HUD removes the active stationary entry and yields null active snapshot.
        assertNull(stack.retainObjects(setOf(inactiveHudId)))
        assertEquals(setOf(inactiveHudId), stack.objectIds())
        assertEquals(1, stack.size)

        // Re-activating the surviving HUD preserves its previously configured distance.
        val reactivated = stack.applyProperties(
            inactiveHudId,
            listOf(Incoming.FollowCamProperty(FollowCamParam.ACTIVE, 1f)),
        )
        assertNotNull(reactivated)
        assertEquals(8f, reactivated!!.distance, 1e-5f)

        // Retaining an empty set clears the entire stack.
        assertNull(stack.retainObjects(emptySet()))
        assertEquals(0, stack.size)
        assertTrue(stack.objectIds().isEmpty())
    }

    @Test
    fun sourceStackClearObjectsBulkRemovesPreservesFallbackAndHandlesNoOps() {
        val stack = FollowCamSourceStack()
        val hudId = UUID.randomUUID()
        val seatId = UUID.randomUUID()
        val childPrimId = UUID.randomUUID()
        val unrelatedId = UUID.randomUUID()

        // Empty stack no-ops cleanly.
        assertNull(stack.clearObjects(emptyList()))
        assertNull(stack.clearObjects(listOf(unrelatedId)))

        val _ = stack.applyProperties(
            hudId,
            listOf(
                Incoming.FollowCamProperty(FollowCamParam.ACTIVE, 1f),
                Incoming.FollowCamProperty(FollowCamParam.DISTANCE, 6f),
            ),
        )
        val _ = stack.applyProperties(
            seatId,
            listOf(
                Incoming.FollowCamProperty(FollowCamParam.ACTIVE, 1f),
                Incoming.FollowCamProperty(FollowCamParam.DISTANCE, 12f),
            ),
        )
        val topBefore = stack.applyProperties(
            childPrimId,
            listOf(
                Incoming.FollowCamProperty(FollowCamParam.ACTIVE, 1f),
                Incoming.FollowCamProperty(FollowCamParam.DISTANCE, 18f),
            ),
        )
        assertEquals(childPrimId, topBefore!!.sourceObjectId)
        assertEquals(3, stack.size)

        // Clearing empty or unrelated IDs leaves the stack and active snapshot unchanged.
        assertEquals(topBefore, stack.clearObjects(emptySet()))
        assertEquals(topBefore, stack.clearObjects(setOf(unrelatedId)))
        assertEquals(3, stack.size)

        // Bulk-removing seat and child prim falls back to HUD.
        val afterBulkClear = stack.clearObjects(listOf(seatId, childPrimId))
        assertNotNull(afterBulkClear)
        assertEquals(hudId, afterBulkClear!!.sourceObjectId)
        assertEquals(6f, afterBulkClear.distance, 1e-5f)
        assertEquals(setOf(hudId), stack.objectIds())

        // Removing the remaining source yields null and empties the stack.
        assertNull(stack.clearObjects(setOf(hudId)))
        assertEquals(0, stack.size)
        assertTrue(stack.objectIds().isEmpty())
    }

    // ---- FollowCamController math & CameraRig integration ---------------------------------------

    @Test
    fun followCamControllerResolvesDistancePitchAndFocusOffset() {
        val rig = CameraRig()
        val objId = UUID.randomUUID()
        val params = FollowCamParams(
            sourceObjectId = objId,
            active = true,
            distance = 10f,
            pitchDegrees = 30f,
            focusOffset = Vec3(2f, 0f, 1f),
            positionLag = 0f,
            focusLag = 0f,
            positionThreshold = 0f,
            focusThreshold = 0f,
            behindnessAngleDegrees = 0f,
            behindnessLag = 0f,
        )
        rig.applyFollowCam(params)
        val avatarPos = Vec3(100f, 50f, 20f)
        val eyeHeight = 1.6f
        rig.stepFollowCam(dtSeconds = 0.016f, avatarPos = avatarPos, avatarEyeHeight = eyeHeight, avatarHeadingRad = 0f)
        val pose = rig.resolveMono(avatarPos, avatarEyeHeight = eyeHeight)

        // Focus = head (100, 50, 21.6) + rotated offset (2, 0, 1) = (102, 50, 22.6)
        assertEquals(102f, pose.center.x, 1e-3f)
        assertEquals(50f, pose.center.y, 1e-3f)
        assertEquals(22.6f, pose.center.z, 1e-3f)

        // Eye is 10m behind focus at +30 deg pitch
        val pitchRad = (30.0 * PI / 180.0).toFloat()
        assertEquals(102f - 10f * cos(pitchRad), pose.eye.x, 1e-3f)
        assertEquals(50f, pose.eye.y, 1e-3f)
        assertEquals(22.6f + 10f * sin(pitchRad), pose.eye.z, 1e-3f)
    }

    @Test
    fun followCamControllerRespectsPositionLockAndFocusLock() {
        val controller = FollowCamController()
        val objId = UUID.randomUUID()
        val lockedPos = Vec3(10f, 20f, 30f)
        val lockedFocus = Vec3(40f, 50f, 25f)
        controller.applyParams(
            FollowCamParams(
                sourceObjectId = objId,
                active = true,
                explicitPosition = lockedPos,
                explicitPositionSeq = 1L,
                explicitFocus = lockedFocus,
                explicitFocusSeq = 1L,
                positionLocked = true,
                focusLocked = true,
                positionLag = 0f,
                focusLag = 0f,
                positionThreshold = 0f,
                focusThreshold = 0f,
            ),
        )

        // Avatar moves far away across multiple frames, locked position & focus must not budge
        controller.step(0.016f, Vec3(100f, 100f, 20f), 1.62f, 0f)
        controller.step(0.05f, Vec3(200f, 150f, 40f), 1.62f, 1.2f)
        val pose = controller.resolvePose(Vec3(200f, 150f, 40f), 1.62f, 1.2f, 60f)!!
        assertEquals(lockedPos.x, pose.eye.x, 1e-4f)
        assertEquals(lockedPos.y, pose.eye.y, 1e-4f)
        assertEquals(lockedPos.z, pose.eye.z, 1e-4f)
        assertEquals(lockedFocus.x, pose.center.x, 1e-4f)
        assertEquals(lockedFocus.y, pose.center.y, 1e-4f)
        assertEquals(lockedFocus.z, pose.center.z, 1e-4f)
    }

    @Test
    fun followCamControllerRespectsThresholdsLagAndBehindnessRotation() {
        val controller = FollowCamController()
        val objId = UUID.randomUUID()
        controller.applyParams(
            FollowCamParams(
                sourceObjectId = objId,
                active = true,
                distance = 6f,
                pitchDegrees = 0f,
                positionLag = 0.25f,
                focusLag = 0.25f,
                positionThreshold = 2f,
                focusThreshold = 2f,
                behindnessAngleDegrees = 15f,
                behindnessLag = 0.2f,
            ),
        )

        // Initialize at origin facing +X
        controller.step(0.016f, Vec3(0f, 0f, 0f), 1.5f, 0f)
        val initial = controller.resolvePose(Vec3(0f, 0f, 0f), 1.5f, 0f, 60f)!!

        // Move avatar by 1.0m (< 2.0m threshold): focus should remain anchored inside deadzone
        controller.step(0.05f, Vec3(1f, 0f, 0f), 1.5f, 0f)
        val insideThreshold = controller.resolvePose(Vec3(1f, 0f, 0f), 1.5f, 0f, 60f)!!
        assertEquals(initial.center.x, insideThreshold.center.x, 1e-4f)

        // Move avatar by 10m (> threshold) and turn 90 deg left (+PI/2): camera smoothly catches up
        val turnHeading = (PI / 2.0).toFloat()
        controller.step(0.05f, Vec3(10f, 0f, 0f), 1.5f, turnHeading)
        val midPose = controller.resolvePose(Vec3(10f, 0f, 0f), 1.5f, turnHeading, 60f)!!
        assertTrue("Focus should move smoothly toward avatar", midPose.center.x > initial.center.x && midPose.center.x < 10f)

        // Step 3 seconds in 0.05s increments: behindness rotation brings camera yaw within 15 deg of +PI/2
        for (i in 0 until 60) {
            controller.step(0.05f, Vec3(10f, 0f, 0f), 1.5f, turnHeading)
        }
        val settled = controller.resolvePose(Vec3(10f, 0f, 0f), 1.5f, turnHeading, 60f)!!
        val camYaw = atan2(settled.center.y - settled.eye.y, settled.center.x - settled.eye.x)
        val yawErrDeg = abs(CameraRig.wrapAngle(turnHeading - camYaw)) * (180.0 / PI).toFloat()
        assertTrue("Camera yaw should converge inside behindness cone (err=$yawErrDeg deg)", yawErrDeg <= 16.5f)
    }

    @Test
    fun followCamControllerClampsHugeAndNonFiniteDtAndRespectsRlvaDistanceBounds() {
        val rig = CameraRig()
        val objId = UUID.randomUUID()
        rig.applyFollowCam(
            FollowCamParams(
                sourceObjectId = objId,
                active = true,
                distance = 25f,
                pitchDegrees = 10f,
                positionLag = 0.2f,
                focusLag = 0.2f,
                positionThreshold = 0f,
                focusThreshold = 0f,
            ),
        )
        // RLVa restricts camera distance to [2m, 5m]
        rig.applyDistanceLimits(minMeters = 2f, maxMeters = 5f)

        val avatarPos = Vec3(50f, 50f, 20f)
        rig.stepFollowCam(dtSeconds = 120f, avatarPos = avatarPos, avatarEyeHeight = 1.62f, avatarHeadingRad = 0f)
        rig.stepFollowCam(dtSeconds = Float.NaN, avatarPos = avatarPos, avatarEyeHeight = 1.62f, avatarHeadingRad = 0f)
        val pose = rig.resolveMono(avatarPos, avatarEyeHeight = 1.62f)
        assertTrue(pose.eye.x.isFinite() && pose.eye.y.isFinite() && pose.eye.z.isFinite())
        assertTrue(pose.center.x.isFinite() && pose.center.y.isFinite() && pose.center.z.isFinite())
        val dist = (pose.eye - pose.center).length()
        assertTrue("Resolved follow-cam distance ($dist) must respect RLVa [2, 5]", dist in 1.99f..5.01f)
    }

    @Test
    fun mouselookTakesPriorityUserResetEscapesAndCopyFromPreservesFollowCam() {
        val rig = CameraRig()
        val objId = UUID.randomUUID()
        val lockedPos = Vec3(12f, 34f, 56f)
        val lockedFocus = Vec3(22f, 34f, 56f)
        rig.applyFollowCam(
            FollowCamParams(
                sourceObjectId = objId,
                active = true,
                explicitPosition = lockedPos,
                explicitPositionSeq = 1L,
                explicitFocus = lockedFocus,
                explicitFocusSeq = 1L,
                positionLocked = true,
                focusLocked = true,
            ),
        )
        val avatarPos = Vec3(100f, 100f, 20f)
        rig.stepFollowCam(0.016f, avatarPos, 1.62f, 0f)

        // Active follow-cam in ORBIT mode
        val followPose = rig.resolveMono(avatarPos, 1.62f)
        assertEquals(lockedPos.x, followPose.eye.x, 1e-4f)

        // Mouselook takes priority over follow-camera and suspends scripted camera
        rig.toggleMouselook(avatarYaw = 0f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertTrue(rig.scriptedCameraSuspended)
        val mlPose = rig.resolveMono(avatarPos, 1.62f)
        assertEquals(avatarPos.x, mlPose.eye.x, 1e-4f)
        assertEquals(avatarPos.z + 1.62f, mlPose.eye.z, 1e-4f)

        // Leaving mouselook enters manual ORBIT while keeping FollowCam suspended until reset
        rig.toggleMouselook(avatarYaw = 0f)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertTrue(rig.scriptedCameraSuspended)
        assertTrue(rig.isFollowCamActive)
        val postMlOrbitPose = rig.resolveMono(avatarPos, 1.62f)
        assertEquals(avatarPos.z + 1.62f, postMlOrbitPose.center.z, 1e-4f)

        // Reset restores active follow-camera cleanly
        rig.resetToDefault(avatarYaw = 0f)
        assertFalse(rig.scriptedCameraSuspended)
        assertEquals(lockedPos.x, rig.resolveMono(avatarPos, 1.62f).eye.x, 1e-4f)

        // copyFrom preserves active follow-camera params and damped pose across backend swap
        val copied = CameraRig()
        copied.copyFrom(rig)
        assertTrue(copied.isFollowCamActive)
        assertEquals(objId, copied.followCamParams?.sourceObjectId)
        assertEquals(lockedPos.x, copied.resolveMono(avatarPos, 1.62f).eye.x, 1e-4f)

        // resetToDefault restores scripted follow-camera instead of clearing it
        copied.orbit(deltaYaw = 0.4f, deltaPitch = 0.1f)
        assertTrue(copied.scriptedCameraSuspended)
        assertTrue(copied.isFollowCamActive)
        val suspendedPose = copied.resolveMono(avatarPos, 1.62f)
        assertEquals(avatarPos.z + 1.62f, suspendedPose.center.z, 1e-4f)

        copied.resetToDefault(avatarYaw = 0f)
        assertFalse(copied.scriptedCameraSuspended)
        assertTrue(copied.isFollowCamActive)
        val restoredPose = copied.resolveMono(avatarPos, 1.62f)
        assertEquals(lockedPos.x, restoredPose.eye.x, 1e-4f)
        assertEquals(lockedFocus.x, restoredPose.center.x, 1e-4f)

        // Simulator teardown via clearFollowCam permanently clears FollowCam
        copied.clearFollowCam()
        assertFalse(copied.isFollowCamActive)
        val clearedPose = copied.resolveMono(avatarPos, 1.62f)
        assertEquals(avatarPos.z + 1.62f, clearedPose.center.z, 1e-4f)

        // yawFromRotation helper matches Quat.aroundZ
        val yaw90 = CameraRig.yawFromRotation(Quat.aroundZ((PI / 2.0).toFloat()), 0f)
        assertEquals((PI / 2.0).toFloat(), yaw90, 1e-4f)
    }

    @Test
    fun manualAdjustmentsAndTransitionsSuspendFollowCamAndResetRestoresWithFreshIntegrator() {
        val avatarPos = Vec3(100f, 100f, 20f)
        val eyeHeight = 1.62f
        val objId = UUID.randomUUID()
        val lockedPos = Vec3(12f, 34f, 56f)
        val lockedFocus = Vec3(22f, 34f, 56f)
        val lockedParams = FollowCamParams(
            sourceObjectId = objId,
            active = true,
            explicitPosition = lockedPos,
            explicitPositionSeq = 1L,
            explicitFocus = lockedFocus,
            explicitFocusSeq = 1L,
            positionLocked = true,
            focusLocked = true,
        )

        fun followRig(): CameraRig = CameraRig().apply {
            applyFollowCam(lockedParams)
            stepFollowCam(0.016f, avatarPos, eyeHeight, 0f)
            assertFalse(scriptedCameraSuspended)
            assertEquals(lockedPos.x, resolveMono(avatarPos, eyeHeight).eye.x, 1e-4f)
        }

        val actions: List<Pair<String, (CameraRig) -> Unit>> = listOf(
            "orbit" to { it.orbit(deltaYaw = 0.5f, deltaPitch = 0.1f) },
            "zoom" to { it.zoom(deltaMeters = 2.0f) },
            "pan" to { it.pan(deltaRight = 1.0f, deltaUp = 0.5f) },
            "applyGyroViewfinderDelta" to {
                it.beginGyroViewfinder()
                it.applyGyroViewfinderDelta(deltaYawRad = 0.25f, deltaPitchRad = 0.1f)
            },
            "focusOn" to { it.focusOn(Vec3(110f, 105f, 22f)) },
            "enterMovementFollow" to { it.enterMovementFollow(avatarYaw = 0.4f) },
            "enterCameraOnlyOrbit" to { it.enterCameraOnlyOrbit() },
            "enterCameraOnlyPan" to { it.enterCameraOnlyPan() },
            "cycleMode" to { it.cycleMode(avatarYaw = 0.3f) },
            "snapToPreset" to { it.snapToPreset(CameraSnapPreset.SHOULDER, avatarYaw = 0.6f) },
            "snapToCustomAngle" to {
                it.snapToCustomAngle(
                    CameraSnapAngle(yawOffsetRad = 0.4f, pitchRad = 0.2f, distanceMeters = 5f, decouplesAvatar = false),
                    avatarYaw = 0.6f,
                )
            },
            "applyBookmark" to {
                it.applyBookmark(
                    CameraBookmark(
                        id = "orb",
                        name = "Orbit",
                        yaw = 0.8f,
                        pitch = 0.3f,
                        distance = 6f,
                        mode = CameraMode.ORBIT,
                    ),
                )
            },
        )

        for ((label, action) in actions) {
            val rig = followRig()
            action(rig)
            assertTrue("$label must suspend FollowCam", rig.scriptedCameraSuspended)
            assertTrue("$label must preserve active FollowCam params", rig.isFollowCamActive)
            // resolveMono must return manual pose rather than locked FollowCam pose
            val manualPose = rig.resolveMono(avatarPos, eyeHeight)
            assertTrue(
                "$label must not resolve locked FollowCam eye while suspended",
                abs(manualPose.eye.x - lockedPos.x) > 1f,
            )

            // copyFrom preserves suspension state
            val copied = CameraRig()
            copied.copyFrom(rig)
            assertTrue("$label copyFrom must preserve scriptedCameraSuspended", copied.scriptedCameraSuspended)
            assertTrue("$label copyFrom must preserve isFollowCamActive", copied.isFollowCamActive)

            // resetToDefault restores FollowCam immediately
            rig.resetToDefault(avatarYaw = 0f)
            assertFalse("$label resetToDefault must clear scriptedCameraSuspended", rig.scriptedCameraSuspended)
            assertTrue("$label resetToDefault must keep FollowCam active", rig.isFollowCamActive)
            val restored = rig.resolveMono(avatarPos, eyeHeight)
            assertEquals("$label restored eye.x", lockedPos.x, restored.eye.x, 1e-4f)
            assertEquals("$label restored center.x", lockedFocus.x, restored.center.x, 1e-4f)
        }

        // Dynamic FollowCam: stepping is skipped while suspended, and resetToDefault re-anchors cleanly
        // onto the avatar's new position via resetIntegrator() instead of lagging from stale coordinates.
        val dynRig = CameraRig()
        dynRig.applyFollowCam(
            FollowCamParams(
                sourceObjectId = objId,
                active = true,
                distance = 6f,
                pitchDegrees = 0f,
                positionLag = 2.0f,
                focusLag = 2.0f,
                positionThreshold = 0f,
                focusThreshold = 0f,
            ),
        )
        dynRig.stepFollowCam(0.016f, Vec3(10f, 10f, 20f), eyeHeight, 0f)
        dynRig.orbit(deltaYaw = 0.4f, deltaPitch = 0f)
        assertTrue(dynRig.scriptedCameraSuspended)

        // Avatar walks far away while FollowCam is suspended; stepFollowCam is a no-op while suspended.
        val movedPos = Vec3(200f, 150f, 20f)
        dynRig.stepFollowCam(0.05f, movedPos, eyeHeight, 0f)
        assertTrue(dynRig.scriptedCameraSuspended)

        // Reset restores FollowCam and re-anchors cleanly onto movedPos immediately.
        dynRig.resetToDefault(avatarYaw = 0f)
        assertFalse(dynRig.scriptedCameraSuspended)
        val reanchored = dynRig.resolveMono(movedPos, eyeHeight)
        assertEquals(movedPos.x, reanchored.center.x, 1e-3f)
        assertEquals(movedPos.y, reanchored.center.y, 1e-3f)
        assertEquals(movedPos.z + eyeHeight, reanchored.center.z, 1e-3f)
        assertEquals(movedPos.x - 6f, reanchored.eye.x, 1e-3f)

        // Repeated active applyFollowCam updates from the same sourceObjectId must NOT clear suspension.
        dynRig.zoom(deltaMeters = 2f)
        assertTrue(dynRig.scriptedCameraSuspended)
        val manualBeforeUpdate = dynRig.resolveMono(movedPos, eyeHeight)
        dynRig.applyFollowCam(
            FollowCamParams(
                sourceObjectId = objId,
                active = true,
                distance = 8f,
                pitchDegrees = 0f,
            ),
        )
        assertTrue(dynRig.scriptedCameraSuspended)
        assertEquals(8f, dynRig.followCamParams?.distance ?: 0f, 1e-4f)
        val manualAfterUpdate = dynRig.resolveMono(movedPos, eyeHeight)
        assertEquals(manualBeforeUpdate.eye.x, manualAfterUpdate.eye.x, 1e-4f)
        assertEquals(manualBeforeUpdate.eye.y, manualAfterUpdate.eye.y, 1e-4f)
        assertEquals(manualBeforeUpdate.eye.z, manualAfterUpdate.eye.z, 1e-4f)

        // Reset restores FollowCam using the updated same-source parameters.
        dynRig.resetToDefault(avatarYaw = 0f)
        assertFalse(dynRig.scriptedCameraSuspended)
        val resumedUpdatedPose = dynRig.resolveMono(movedPos, eyeHeight)
        assertEquals(movedPos.x - 8f, resumedUpdatedPose.eye.x, 1e-3f)

        // Switching to a different sourceObjectId clears suspension and resets integrator.
        dynRig.zoom(deltaMeters = 2f)
        assertTrue(dynRig.scriptedCameraSuspended)
        val otherObjId = UUID.randomUUID()
        dynRig.applyFollowCam(
            FollowCamParams(
                sourceObjectId = otherObjId,
                active = true,
                distance = 10f,
                pitchDegrees = 0f,
                positionLag = 2.0f,
                focusLag = 2.0f,
            ),
        )
        assertFalse(dynRig.scriptedCameraSuspended)
        val otherSourcePos = Vec3(240f, 180f, 20f)
        dynRig.stepFollowCam(0.016f, otherSourcePos, eyeHeight, 0f)
        val otherSourcePose = dynRig.resolveMono(otherSourcePos, eyeHeight)
        assertEquals(otherSourcePos.x - 10f, otherSourcePose.eye.x, 1e-3f)

        // Transitioning from inactive (active = false) to active clears suspension and resets integrator.
        dynRig.orbit(deltaYaw = 0.5f, deltaPitch = 0f)
        assertTrue(dynRig.scriptedCameraSuspended)
        dynRig.applyFollowCam(
            FollowCamParams(
                sourceObjectId = otherObjId,
                active = false,
                distance = 10f,
            ),
        )
        assertFalse(dynRig.isFollowCamActive)
        assertTrue(dynRig.scriptedCameraSuspended)
        dynRig.applyFollowCam(
            FollowCamParams(
                sourceObjectId = otherObjId,
                active = true,
                distance = 9f,
                pitchDegrees = 0f,
                positionLag = 2.0f,
                focusLag = 2.0f,
            ),
        )
        assertFalse(dynRig.scriptedCameraSuspended)
        dynRig.stepFollowCam(0.016f, movedPos, eyeHeight, 0f)
        val reactivatedPose = dynRig.resolveMono(movedPos, eyeHeight)
        assertEquals(movedPos.x - 9f, reactivatedPose.eye.x, 1e-3f)

        // Forced mouselook (@camdistmax = 0) takes precedence over FollowCam even after resetToDefault.
        dynRig.applyDistanceLimits(minMeters = null, maxMeters = 0f)
        dynRig.resetToDefault(avatarYaw = 0f)
        assertEquals(CameraMode.MOUSELOOK, dynRig.mode)
        val forcedMlPose = dynRig.resolveMono(movedPos, eyeHeight)
        assertEquals(movedPos.x, forcedMlPose.eye.x, 1e-4f)
        assertEquals(movedPos.z + eyeHeight, forcedMlPose.eye.z, 1e-4f)

        // applyFollowCam(null) permanently clears FollowCam so resetToDefault does not restore it.
        dynRig.applyDistanceLimits(minMeters = null, maxMeters = null)
        dynRig.applyFollowCam(null)
        assertFalse(dynRig.isFollowCamActive)
        dynRig.resetToDefault(avatarYaw = 0f)
        val defaultPose = dynRig.resolveMono(movedPos, eyeHeight)
        assertEquals(CameraRig.DEFAULT_DISTANCE, (defaultPose.eye - defaultPose.center).length(), 1e-3f)
    }

    @Test
    fun resetIntegratorDoesNotReplayConsumedUnlockedExplicitCoordsWhileRetainingLockedCoords() {
        val eyeHeight = 1.62f
        val objId = UUID.randomUUID()
        val oneShotPos = Vec3(10f, 20f, 30f)
        val oneShotFocus = Vec3(15f, 25f, 28f)

        // 1. Unlocked one-shot explicit coordinates apply once initially, then must not replay on reset.
        val unlockedRig = CameraRig()
        val unlockedParams = FollowCamParams(
            sourceObjectId = objId,
            active = true,
            distance = 6f,
            pitchDegrees = 0f,
            explicitPosition = oneShotPos,
            explicitPositionSeq = 1L,
            explicitFocus = oneShotFocus,
            explicitFocusSeq = 1L,
            positionLocked = false,
            focusLocked = false,
            positionLag = 2.0f,
            focusLag = 2.0f,
            positionThreshold = 0f,
            focusThreshold = 0f,
        )
        unlockedRig.applyFollowCam(unlockedParams)
        val initialAvatarPos = Vec3(50f, 50f, 20f)
        unlockedRig.stepFollowCam(0.016f, initialAvatarPos, eyeHeight, 0f)
        val initialPose = unlockedRig.resolveMono(initialAvatarPos, eyeHeight)
        assertEquals(oneShotPos.x, initialPose.eye.x, 1e-4f)
        assertEquals(oneShotFocus.x, initialPose.center.x, 1e-4f)

        // Suspend, move avatar far away, then resetToDefault: must anchor to movedAvatarPos, not stale one-shot coords.
        unlockedRig.orbit(deltaYaw = 0.5f, deltaPitch = 0f)
        assertTrue(unlockedRig.scriptedCameraSuspended)
        val movedAvatarPos = Vec3(220f, 180f, 24f)
        unlockedRig.resetToDefault(avatarYaw = 0f)
        assertFalse(unlockedRig.scriptedCameraSuspended)
        val resetPose = unlockedRig.resolveMono(movedAvatarPos, eyeHeight)
        assertEquals(movedAvatarPos.x, resetPose.center.x, 1e-3f)
        assertEquals(movedAvatarPos.y, resetPose.center.y, 1e-3f)
        assertEquals(movedAvatarPos.z + eyeHeight, resetPose.center.z, 1e-3f)
        assertEquals(movedAvatarPos.x - 6f, resetPose.eye.x, 1e-3f)
        assertEquals(movedAvatarPos.y, resetPose.eye.y, 1e-3f)

        // A fresh one-shot update (incremented seq) still applies once.
        val nextOneShotPos = Vec3(300f, 310f, 40f)
        val nextOneShotFocus = Vec3(305f, 310f, 40f)
        unlockedRig.applyFollowCam(
            unlockedParams.copy(
                explicitPosition = nextOneShotPos,
                explicitPositionSeq = 2L,
                explicitFocus = nextOneShotFocus,
                explicitFocusSeq = 2L,
            ),
        )
        unlockedRig.stepFollowCam(0.016f, movedAvatarPos, eyeHeight, 0f)
        val freshOneShotPose = unlockedRig.resolveMono(movedAvatarPos, eyeHeight)
        assertEquals(nextOneShotPos.x, freshOneShotPose.eye.x, 1e-4f)
        assertEquals(nextOneShotFocus.x, freshOneShotPose.center.x, 1e-4f)

        // 2. Locked explicit coordinates are retained across resetToDefault even when already consumed.
        val lockedRig = CameraRig()
        val lockedPos = Vec3(12f, 34f, 56f)
        val lockedFocus = Vec3(22f, 34f, 56f)
        lockedRig.applyFollowCam(
            FollowCamParams(
                sourceObjectId = objId,
                active = true,
                explicitPosition = lockedPos,
                explicitPositionSeq = 1L,
                explicitFocus = lockedFocus,
                explicitFocusSeq = 1L,
                positionLocked = true,
                focusLocked = true,
            ),
        )
        lockedRig.stepFollowCam(0.016f, initialAvatarPos, eyeHeight, 0f)
        lockedRig.orbit(deltaYaw = 0.5f, deltaPitch = 0f)
        lockedRig.resetToDefault(avatarYaw = 0f)
        val lockedRestored = lockedRig.resolveMono(movedAvatarPos, eyeHeight)
        assertEquals(lockedPos.x, lockedRestored.eye.x, 1e-4f)
        assertEquals(lockedPos.y, lockedRestored.eye.y, 1e-4f)
        assertEquals(lockedPos.z, lockedRestored.eye.z, 1e-4f)
        assertEquals(lockedFocus.x, lockedRestored.center.x, 1e-4f)
        assertEquals(lockedFocus.y, lockedRestored.center.y, 1e-4f)
        assertEquals(lockedFocus.z, lockedRestored.center.z, 1e-4f)
    }

    @Test
    fun applySitCameraResetsSuspendedFollowCamIntegratorBeforeResuming() {
        val eyeHeight = 1.62f
        val objId = UUID.randomUUID()
        val rig = CameraRig()
        rig.applyFollowCam(
            FollowCamParams(
                sourceObjectId = objId,
                active = true,
                distance = 6f,
                pitchDegrees = 0f,
                positionLag = 2.0f,
                focusLag = 2.0f,
                positionThreshold = 0f,
                focusThreshold = 0f,
            ),
        )

        val initialPos = Vec3(10f, 15f, 20f)
        rig.stepFollowCam(0.016f, initialPos, eyeHeight, 0f)
        rig.orbit(deltaYaw = 0.4f, deltaPitch = 0f)
        assertTrue(rig.scriptedCameraSuspended)

        // Avatar moves elsewhere while follow-cam is suspended, then sits on an object with sit camera offsets.
        val seatPos = Vec3(210f, 160f, 25f)
        rig.stepFollowCam(0.05f, seatPos, eyeHeight, 0f)
        rig.applySitCamera(eyeOffset = Vec3(-3f, 0f, 1.5f), atOffset = Vec3(0f, 0f, 1f), forceMouselook = false)
        assertFalse(rig.scriptedCameraSuspended)

        // Resumed FollowCam must re-anchor cleanly at seatPos instead of resuming the frozen initialPos view.
        val resumed = rig.resolveMono(seatPos, eyeHeight)
        assertEquals(seatPos.x, resumed.center.x, 1e-3f)
        assertEquals(seatPos.y, resumed.center.y, 1e-3f)
        assertEquals(seatPos.z + eyeHeight, resumed.center.z, 1e-3f)
        assertEquals(seatPos.x - 6f * cos(0.4f), resumed.eye.x, 1e-3f)
        assertEquals(seatPos.y - 6f * sin(0.4f), resumed.eye.y, 1e-3f)
    }

    @Test
    fun copyFromFollowedByRedundantApplyFollowCamPreservesSuspensionAndIntegrator() {
        val eyeHeight = 1.62f
        val objId = UUID.randomUUID()
        val lockedPos = Vec3(12f, 34f, 56f)
        val lockedFocus = Vec3(22f, 34f, 56f)
        val params = FollowCamParams(
            sourceObjectId = objId,
            active = true,
            distance = 6f,
            explicitPosition = lockedPos,
            explicitPositionSeq = 1L,
            explicitFocus = lockedFocus,
            explicitFocusSeq = 1L,
            positionLocked = true,
            focusLocked = true,
        )
        val avatarPos = Vec3(100f, 100f, 20f)

        // Suspend active FollowCam on old rig, swap to new rig via copyFrom, then replay unchanged params.
        val oldRig = CameraRig()
        oldRig.applyFollowCam(params)
        oldRig.stepFollowCam(0.016f, avatarPos, eyeHeight, 0f)
        oldRig.orbit(deltaYaw = 0.5f, deltaPitch = 0.1f)
        assertTrue(oldRig.scriptedCameraSuspended)

        val newRig = CameraRig()
        newRig.copyFrom(oldRig)
        newRig.applyFollowCam(params.copy())
        assertTrue("Redundant active applyFollowCam must preserve scriptedCameraSuspended", newRig.scriptedCameraSuspended)
        assertTrue(newRig.isFollowCamActive)
        val manualPose = newRig.resolveMono(avatarPos, eyeHeight)
        assertTrue(
            "Manual camera pose must remain active after redundant applyFollowCam",
            abs(manualPose.eye.x - lockedPos.x) > 1f,
        )

        // A same-source active update updates parameters without clearing suspension.
        newRig.applyFollowCam(params.copy(distance = 9f))
        assertTrue(newRig.scriptedCameraSuspended)
        assertEquals(9f, newRig.followCamParams?.distance ?: 0f, 1e-4f)

        // Switching to a new FollowCam source clears suspension and resumes FollowCam.
        newRig.applyFollowCam(params.copy(sourceObjectId = UUID.randomUUID(), distance = 9f))
        assertFalse(newRig.scriptedCameraSuspended)
        val resumedPose = newRig.resolveMono(avatarPos, eyeHeight)
        assertEquals(lockedPos.x, resumedPose.eye.x, 1e-4f)
        assertEquals(lockedFocus.x, resumedPose.center.x, 1e-4f)

        // applyFollowCam(null) still clears the active FollowCam.
        newRig.applyFollowCam(null)
        assertFalse(newRig.isFollowCamActive)
    }

    @Test
    fun locomotionTurnPreservesActiveFollowCamAndTracksNewHeading() {
        val avatarPos = Vec3(100f, 100f, 20f)
        val eyeHeight = 1.62f
        val rig = CameraRig()
        rig.applyFollowCam(
            FollowCamParams(
                sourceObjectId = UUID.randomUUID(),
                active = true,
                distance = 6f,
                pitchDegrees = 0f,
                positionLag = 0f,
                focusLag = 0f,
                positionThreshold = 0f,
                focusThreshold = 0f,
                behindnessAngleDegrees = 0f,
                behindnessLag = 0f,
            ),
        )

        rig.stepFollowCam(0.016f, avatarPos, eyeHeight, rig.yaw)
        val beforePose = rig.resolveMono(avatarPos, eyeHeight)
        assertFalse(rig.scriptedCameraSuspended)
        assertEquals(avatarPos.x - 6f, beforePose.eye.x, 1e-3f)
        assertEquals(avatarPos.y, beforePose.eye.y, 1e-3f)

        val deltaYaw = (Math.PI / 2.0).toFloat()
        rig.applyLocomotionTurn(deltaYaw)
        assertFalse("Locomotion turn must not suspend FollowCam", rig.scriptedCameraSuspended)
        assertTrue(rig.isFollowCamActive)
        assertEquals(deltaYaw, rig.yaw, 1e-4f)

        rig.stepFollowCam(0.016f, avatarPos, eyeHeight, rig.yaw)
        val afterPose = rig.resolveMono(avatarPos, eyeHeight)
        assertFalse(rig.scriptedCameraSuspended)
        assertEquals(avatarPos.x, afterPose.eye.x, 1e-3f)
        assertEquals(avatarPos.y - 6f, afterPose.eye.y, 1e-3f)

        // Subsequent manual orbit still suspends FollowCam and resetToDefault restores it.
        rig.orbit(deltaYaw = 0.5f, deltaPitch = 0.1f)
        assertTrue(rig.scriptedCameraSuspended)
        rig.resetToDefault(avatarYaw = deltaYaw)
        assertFalse(rig.scriptedCameraSuspended)
        rig.stepFollowCam(0.016f, avatarPos, eyeHeight, rig.yaw)
        val restored = rig.resolveMono(avatarPos, eyeHeight)
        assertEquals(avatarPos.x, restored.eye.x, 1e-3f)
        assertEquals(avatarPos.y - 6f, restored.eye.y, 1e-3f)
    }

    @Test
    fun locomotionTurnPreservesPrimSitCameraAndUpdatesYaw() {
        val avatarPos = Vec3(50f, 60f, 25f)
        val eyeHeight = 1.62f
        val rig = CameraRig()
        rig.applySitCamera(
            eyeOffset = Vec3(-3f, 1.5f, 2f),
            atOffset = Vec3(2f, 0f, 1f),
            forceMouselook = false,
        )
        assertFalse(rig.scriptedCameraSuspended)

        val beforePose = rig.resolveMono(avatarPos, eyeHeight)
        assertEquals(avatarPos.x - 3f, beforePose.eye.x, 1e-4f)
        assertEquals(avatarPos.y + 1.5f, beforePose.eye.y, 1e-4f)
        assertEquals(avatarPos.z + 2f, beforePose.eye.z, 1e-4f)

        rig.applyLocomotionTurn(deltaYaw = 0.65f)
        assertFalse("Locomotion turn must not suspend sit camera", rig.scriptedCameraSuspended)
        assertEquals(0.65f, rig.yaw, 1e-4f)

        val afterPose = rig.resolveMono(avatarPos, eyeHeight)
        assertEquals(beforePose.eye.x, afterPose.eye.x, 1e-4f)
        assertEquals(beforePose.eye.y, afterPose.eye.y, 1e-4f)
        assertEquals(beforePose.eye.z, afterPose.eye.z, 1e-4f)
        assertEquals(beforePose.center.x, afterPose.center.x, 1e-4f)
        assertEquals(beforePose.center.y, afterPose.center.y, 1e-4f)
        assertEquals(beforePose.center.z, afterPose.center.z, 1e-4f)
    }

    @Test
    fun locomotionTurnSyncsGyroAnchorHandlesMouselookAndIgnoresDecoupledModes() {
        val rig = CameraRig()
        rig.beginGyroViewfinder()
        rig.applyLocomotionTurn(deltaYaw = 2.8f)
        rig.applyLocomotionTurn(deltaYaw = 1.0f)
        val expectedWrappedYaw = CameraRig.wrapAngle(3.8f)
        assertEquals(expectedWrappedYaw, rig.yaw, 1e-4f)
        // Zero-delta gyro viewfinder update must keep the locomotion-turned yaw via gyroAnchorYaw.
        rig.applyGyroViewfinderDelta(deltaYawRad = 0f, deltaPitchRad = 0f)
        assertEquals(expectedWrappedYaw, rig.yaw, 1e-4f)
        rig.endGyroViewfinder()

        // Non-finite and zero deltas are no-ops.
        rig.applyLocomotionTurn(deltaYaw = 0f)
        rig.applyLocomotionTurn(deltaYaw = Float.NaN)
        rig.applyLocomotionTurn(deltaYaw = Float.POSITIVE_INFINITY)
        assertEquals(expectedWrappedYaw, rig.yaw, 1e-4f)

        // Mouselook is a coupled mode and preserves lockedYawOffset heading resolution.
        rig.mode = CameraMode.MOUSELOOK
        rig.yaw = 0.5f
        rig.lockedYawOffset = 0.1f
        rig.applyLocomotionTurn(deltaYaw = 0.25f)
        assertEquals(0.75f, rig.yaw, 1e-4f)
        assertEquals(0.65f, rig.avatarHeadingForMovement(currentAvatarYaw = 0f), 1e-4f)

        // Decoupled modes (FOCUS, FREE_PAN) ignore locomotion turns.
        rig.enterCameraOnlyOrbit()
        val focusYaw = rig.yaw
        rig.applyLocomotionTurn(deltaYaw = 0.4f)
        assertEquals(focusYaw, rig.yaw, 1e-4f)

        rig.enterCameraOnlyPan()
        val panYaw = rig.yaw
        rig.applyLocomotionTurn(deltaYaw = -0.4f)
        assertEquals(panYaw, rig.yaw, 1e-4f)
    }

    // ---- ViewerSession integration --------------------------------------------------------------

    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private fun login(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun sessionStacksFollowCamSourcesFallsBackOnClearAndResetsOnRevokeAndDisconnect() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = createTestViewerSession(noHttp, sc)
            session.connect(login(sim))
            assertNull(session.followCam.value)

            val hudId = UUID.randomUUID()
            val seatId = UUID.randomUUID()

            // 1. HUD activates follow-cam
            sim.inject(
                Outgoing(
                    Msg.SetFollowCamProperties,
                    setFollowCamBody(
                        hudId,
                        FollowCamParam.ACTIVE to 1f,
                        FollowCamParam.DISTANCE to 7f,
                    ),
                    true,
                ),
            )
            val hudState = session.followCam.awaitStateValue(what = "HUD followCam active") {
                it?.takeIf { p -> p.sourceObjectId == hudId }
            }
            assertEquals(7f, hudState.distance, 1e-5f)

            // 2. Seat overrides follow-cam
            sim.inject(
                Outgoing(
                    Msg.SetFollowCamProperties,
                    setFollowCamBody(
                        seatId,
                        FollowCamParam.ACTIVE to 1f,
                        FollowCamParam.DISTANCE to 12f,
                        FollowCamParam.PITCH to 20f,
                    ),
                    true,
                ),
            )
            val seatState = session.followCam.awaitStateValue(what = "Seat followCam active") {
                it?.takeIf { p -> p.sourceObjectId == seatId }
            }
            assertEquals(12f, seatState.distance, 1e-5f)
            assertEquals(20f, seatState.pitchDegrees, 1e-5f)

            // 3. Seat clears -> falls back to HUD
            sim.inject(Outgoing(Msg.ClearFollowCamProperties, clearFollowCamBody(seatId), true))
            val restored = session.followCam.awaitStateValue(what = "HUD followCam restored") {
                it?.takeIf { p -> p.sourceObjectId == hudId }
            }
            assertEquals(7f, restored.distance, 1e-5f)

            // 4. stopAnimationsAndRevokePermissions clears follow-cam and revokes HUD object
            val revokeResult = session.stopAnimationsAndRevokePermissions(ScriptPermissionPrompt.ALL_REVOCABLE_PERMISSIONS)
            assertTrue(revokeResult.success)
            assertTrue("Expected at least 1 revoked object", revokeResult.revokedObjects >= 1)
            assertNull(session.followCam.value)

            // 5. Re-activate and verify logout/disconnect clears follow-cam
            sim.inject(
                Outgoing(
                    Msg.SetFollowCamProperties,
                    setFollowCamBody(hudId, FollowCamParam.ACTIVE to 1f, FollowCamParam.DISTANCE to 5f),
                    true,
                ),
            )
            val _ = session.followCam.awaitStateValue(what = "HUD followCam re-activated") {
                it?.takeIf { p -> p.sourceObjectId == hudId }
            }
            session.logout()
            assertNull(session.followCam.value)
            sc.cancel()
        }
    }

    @Test
    fun sessionKillObjectClearsSingleSourceFollowCam() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = createTestViewerSession(noHttp, sc)
            try {
                session.connect(login(sim))
                val vehicleLocalId = 101L
                val vehicleFullId = UUID.randomUUID()

                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        ObjectPackets.full(
                            ObjectSpec(
                                localId = vehicleLocalId,
                                fullId = vehicleFullId,
                                position = Vec3(128f, 128f, 25f),
                            ),
                        ),
                        true,
                    ),
                )
                val _ = session.scene.awaitObject(vehicleLocalId)

                sim.inject(
                    Outgoing(
                        Msg.SetFollowCamProperties,
                        setFollowCamBody(
                            vehicleFullId,
                            FollowCamParam.ACTIVE to 1f,
                            FollowCamParam.DISTANCE to 9f,
                        ),
                        true,
                    ),
                )
                val active = session.followCam.awaitStateValue(what = "Vehicle followCam active") {
                    it?.takeIf { p -> p.sourceObjectId == vehicleFullId }
                }
                assertEquals(9f, active.distance, 1e-5f)

                sim.inject(Outgoing(Msg.KillObject, ObjectPackets.kill(listOf(vehicleLocalId)), true))
                val _ = session.followCam.awaitState(what = "Vehicle followCam cleared on KillObject") { it == null }
                assertNull(session.followCam.value)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun sessionKillObjectFallsBackToHudAndClearsChildPrimFollowCam() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = createTestViewerSession(noHttp, sc)
            try {
                session.connect(login(sim))
                val hudId = UUID.randomUUID()
                val seatLocalId = 201L
                val seatFullId = UUID.randomUUID()
                val rootLocalId = 202L
                val rootFullId = UUID.randomUUID()
                val childLocalId = 203L
                val childFullId = UUID.randomUUID()

                for (spec in listOf(
                    ObjectSpec(localId = seatLocalId, fullId = seatFullId, position = Vec3(128f, 128f, 25f)),
                    ObjectSpec(localId = rootLocalId, fullId = rootFullId, position = Vec3(130f, 128f, 25f)),
                    ObjectSpec(
                        localId = childLocalId,
                        fullId = childFullId,
                        parent = rootLocalId,
                        position = Vec3(0f, 0f, 1f),
                    ),
                )) {
                    sim.inject(Outgoing(Msg.ObjectUpdate, ObjectPackets.full(spec), true))
                }
                val _ = session.scene.awaitObject(seatLocalId)
                val _ = session.scene.awaitObject(rootLocalId)
                val _ = session.scene.awaitObject(childLocalId)

                // 1. HUD activates follow-cam.
                sim.inject(
                    Outgoing(
                        Msg.SetFollowCamProperties,
                        setFollowCamBody(
                            hudId,
                            FollowCamParam.ACTIVE to 1f,
                            FollowCamParam.DISTANCE to 7f,
                        ),
                        true,
                    ),
                )
                val _ = session.followCam.awaitStateValue(what = "HUD followCam active") {
                    it?.takeIf { p -> p.sourceObjectId == hudId }
                }

                // 2. Seat overrides follow-cam; killing seat falls back to HUD.
                sim.inject(
                    Outgoing(
                        Msg.SetFollowCamProperties,
                        setFollowCamBody(
                            seatFullId,
                            FollowCamParam.ACTIVE to 1f,
                            FollowCamParam.DISTANCE to 14f,
                        ),
                        true,
                    ),
                )
                val _ = session.followCam.awaitStateValue(what = "Seat followCam active") {
                    it?.takeIf { p -> p.sourceObjectId == seatFullId }
                }
                sim.inject(Outgoing(Msg.KillObject, ObjectPackets.kill(listOf(seatLocalId)), true))
                val restoredFromSeat = session.followCam.awaitStateValue(what = "HUD followCam restored after seat kill") {
                    it?.takeIf { p -> p.sourceObjectId == hudId }
                }
                assertEquals(7f, restoredFromSeat.distance, 1e-5f)

                // 3. Child prim in a linkset overrides follow-cam; killing the root prim removes the child prim too.
                sim.inject(
                    Outgoing(
                        Msg.SetFollowCamProperties,
                        setFollowCamBody(
                            childFullId,
                            FollowCamParam.ACTIVE to 1f,
                            FollowCamParam.DISTANCE to 19f,
                        ),
                        true,
                    ),
                )
                val _ = session.followCam.awaitStateValue(what = "Child prim followCam active") {
                    it?.takeIf { p -> p.sourceObjectId == childFullId }
                }
                sim.inject(Outgoing(Msg.KillObject, ObjectPackets.kill(listOf(rootLocalId)), true))
                val restoredFromChild = session.followCam.awaitStateValue(what = "HUD followCam restored after root kill") {
                    it?.takeIf { p -> p.sourceObjectId == hudId }
                }
                assertEquals(7f, restoredFromChild.distance, 1e-5f)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun sessionKillObjectForUnrelatedObjectPreservesActiveFollowCam() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = createTestViewerSession(noHttp, sc)
            try {
                session.connect(login(sim))
                val controllerLocalId = 301L
                val controllerFullId = UUID.randomUUID()
                val unrelatedLocalId = 302L
                val unrelatedFullId = UUID.randomUUID()

                for (spec in listOf(
                    ObjectSpec(localId = controllerLocalId, fullId = controllerFullId, position = Vec3(128f, 128f, 25f)),
                    ObjectSpec(localId = unrelatedLocalId, fullId = unrelatedFullId, position = Vec3(135f, 128f, 25f)),
                )) {
                    sim.inject(Outgoing(Msg.ObjectUpdate, ObjectPackets.full(spec), true))
                }
                val _ = session.scene.awaitObject(controllerLocalId)
                val _ = session.scene.awaitObject(unrelatedLocalId)

                sim.inject(
                    Outgoing(
                        Msg.SetFollowCamProperties,
                        setFollowCamBody(
                            controllerFullId,
                            FollowCamParam.ACTIVE to 1f,
                            FollowCamParam.DISTANCE to 11f,
                        ),
                        true,
                    ),
                )
                val active = session.followCam.awaitStateValue(what = "Controller followCam active") {
                    it?.takeIf { p -> p.sourceObjectId == controllerFullId }
                }
                assertEquals(11f, active.distance, 1e-5f)

                // Kill an unrelated object followed by an ordered UUIDNameReply barrier so we assert strictly after
                // onMessage has processed the KillObject cleanup path.
                sim.inject(Outgoing(Msg.KillObject, ObjectPackets.kill(listOf(unrelatedLocalId)), true))
                val barrierId = UUID.randomUUID()
                sim.inject(
                    Outgoing(
                        Msg.UUIDNameReply,
                        WireWriter().u8(1).uuid(barrierId).str1("Kill").str1("Barrier").toByteArray(),
                        true,
                    ),
                )
                val _ = session.knownNames.awaitState(what = "Unrelated KillObject barrier processed") { barrierId in it }

                val stillActive = session.followCam.value
                assertNotNull(stillActive)
                assertEquals(controllerFullId, stillActive!!.sourceObjectId)
                assertEquals(11f, stillActive.distance, 1e-5f)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }
}
