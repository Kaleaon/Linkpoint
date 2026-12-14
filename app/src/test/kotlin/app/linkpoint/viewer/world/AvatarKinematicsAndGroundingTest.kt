package app.linkpoint.viewer.world

import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.Vec4
import app.linkpoint.viewer.world.shared.SharedAvatarPoseCoordinator
import java.util.UUID
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarKinematicsAndGroundingTest {

    @Test
    fun locomotionSpeedStaysSteadyFromDecodedVelocityAndCollisionPlaneGroundsPelvis() {
        var nowNs = 1_000_000_000L
        val store = SceneStore(clockNanos = { nowNs })
        val avFullId = UUID(0x1234L, 0x5678L)
        store.process(
            Received(
                Msg.ObjectUpdate,
                ObjectPackets.full(
                    ObjectSpec(
                        localId = 1L,
                        fullId = avFullId,
                        pcode = PCode.AVATAR,
                        scale = Vec3(0.45f, 0.6f, AvatarRig.REST_HEIGHT),
                        position = Vec3(128f, 128f, 21.15f),
                    ),
                ),
            ),
        )

        // Terse avatar update: walking at 3.2 m/s horizontally on a sloped plane 0.20m below default sole.
        val nx = 0.2f
        val nz = sqrt(1f - nx * nx)
        val groundZ = 20.0f
        val d = -(nx * 128f + nz * groundZ)
        val slopePlane = Vec4(nx, 0f, nz, d)
        store.process(
            Received(
                Msg.ImprovedTerseObjectUpdate,
                ObjectPackets.terse(
                    localId = 1L,
                    pos = Vec3(128f, 128f, 21.15f),
                    avatar = true,
                    velocity = Vec3(3.2f, 0f, 0f),
                    collisionPlane = slopePlane,
                ),
            ),
        )

        val coordinator = SharedAvatarPoseCoordinator()
        val speeds = ArrayList<Float>()
        repeat(10) {
            nowNs += 16_666_667L // 60 Hz frames with no new packet
            coordinator.updatePoses(
                scene = store,
                dt = 1f / 60f,
                nowNanos = nowNs,
                ownAvatarId = avFullId,
            )
            speeds += coordinator.stateFor(1L)!!.speedMps
        }

        // Speed must remain steady near 3.2 m/s with zero-to-spike oscillations eliminated.
        for (s in speeds) {
            assertEquals(3.2f, s, 0.05f)
        }
        val state = coordinator.stateFor(1L)!!
        assertTrue(
            "Expected WALK or RUN classification, got ${state.motion}",
            state.motion == AvatarMotionPose.WALK || state.motion == AvatarMotionPose.RUN,
        )

        // Pelvis height must reflect the sloped collision plane rather than floating at default sole height.
        val ungrounded = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = state.motion,
            phaseSeconds = state.phaseSeconds,
        )
        assertTrue(
            "Expected grounded pelvisZ (${state.pose.pelvisZ}) < ungrounded (${ungrounded.pelvisZ})",
            state.pose.pelvisZ < ungrounded.pelvisZ - 0.10f,
        )
    }
}
