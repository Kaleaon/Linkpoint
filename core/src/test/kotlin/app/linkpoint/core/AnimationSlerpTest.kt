package app.linkpoint.core

import app.linkpoint.core.scene.AnimationPlayer
import app.linkpoint.core.scene.KeyframeAnim
import app.linkpoint.core.scene.Quat
import java.util.UUID
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins spherical linear interpolation (slerp) for `.anim` rotation keys and
 * player blends — the Phase 1 deviation-1 fix (plan run 34): the trunk used
 * normalized lerp, which is not constant-angular-velocity like the official
 * viewer's slerp. The quarter-turn values below discriminate the two: at
 * t = 0.25 of a 90-degree turn slerp gives 22.5 degrees (z = sin 11.25 deg
 * = 0.19509) while nlerp gives ~21.6 degrees (z = 0.18735).
 */
class AnimationSlerpTest {

    /** 90 degrees about Z. */
    private val rot90 = Quat(0f, 0f, 0.70710677f, 0.70710677f)

    private fun quatLen(q: Quat): Float =
        sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w)

    private fun animWithOneRotKey(
        rot: Quat,
        easeIn: Float = 0f,
        duration: Float = 1f,
    ): KeyframeAnim = KeyframeAnim(
        version = 1,
        subVersion = 0,
        basePriority = 4,
        duration = duration,
        emoteName = "",
        loopInPoint = 0f,
        loopOutPoint = duration,
        loop = true,
        easeInDuration = easeIn,
        easeOutDuration = 0f,
        handPose = 0,
        joints = listOf(
            KeyframeAnim.JointTrack(
                name = "mHead",
                priority = 4,
                rotations = listOf(KeyframeAnim.RotKey(0f, rot)),
                positions = emptyList(),
            ),
        ),
    )

    @Test
    fun slerpQuarterTurnIsConstantVelocity() {
        // 22.5 degrees about Z: z = sin(11.25 deg), w = cos(11.25 deg).
        val q = KeyframeAnim.slerpQuat(Quat.IDENTITY, rot90, 0.25f)
        assertEquals(0.19509f, q.z, 1e-3f)
        assertEquals(0.98079f, q.w, 1e-3f)
        assertEquals(0f, q.x, 1e-6f)
        assertEquals(0f, q.y, 1e-6f)
        assertEquals(1f, quatLen(q), 1e-4f)
    }

    @Test
    fun slerpMidpointIsHalfAngle() {
        // 45 degrees about Z: z = sin(22.5 deg), w = cos(22.5 deg).
        val q = KeyframeAnim.slerpQuat(Quat.IDENTITY, rot90, 0.5f)
        assertEquals(0.38268f, q.z, 1e-3f)
        assertEquals(0.92388f, q.w, 1e-3f)
        assertEquals(1f, quatLen(q), 1e-4f)
    }

    @Test
    fun slerpEndpointsReturnInputs() {
        val at0 = KeyframeAnim.slerpQuat(Quat.IDENTITY, rot90, 0f)
        assertEquals(0f, at0.z, 1e-6f)
        assertEquals(1f, at0.w, 1e-6f)
        val at1 = KeyframeAnim.slerpQuat(Quat.IDENTITY, rot90, 1f)
        assertEquals(rot90.z, at1.z, 1e-6f)
        assertEquals(rot90.w, at1.w, 1e-6f)
    }

    @Test
    fun slerpTakesShortestArcForAntipodalInput() {
        // -rot90 is the same rotation as rot90; the midpoint must match the
        // non-negated path (45 deg about +Z), not the long way around.
        val negated = Quat(0f, 0f, -rot90.z, -rot90.w)
        val q = KeyframeAnim.slerpQuat(Quat.IDENTITY, negated, 0.5f)
        assertEquals(0.38268f, q.z, 1e-3f)
        assertEquals(0.92388f, q.w, 1e-3f)
        assertTrue("Shortest arc keeps z positive", q.z > 0.3f)
    }

    @Test
    fun slerpNearIdenticalFallsBackWithoutBlowingUp() {
        // 0.01 degrees about Z: dot is within 1e-6 of 1, so the nlerp
        // fallback runs instead of dividing by sin(~0).
        val tiny = Quat(0f, 0f, 0.00008727f, 0.99999999f)
        val q = KeyframeAnim.slerpQuat(Quat.IDENTITY, tiny, 0.5f)
        assertTrue("Result must stay finite", q.x.isFinite() && q.y.isFinite() && q.z.isFinite() && q.w.isFinite())
        assertEquals(1f, quatLen(q), 1e-4f)
        assertTrue("Half of a 0.01-degree turn stays tiny", q.z > 0f && q.z < 0.001f)
    }

    @Test
    fun sampleRotationInterpolatesWithSlerp() {
        val anim = KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 4,
            duration = 2f,
            emoteName = "",
            loopInPoint = 0f,
            loopOutPoint = 2f,
            loop = true,
            easeInDuration = 0f,
            easeOutDuration = 0f,
            handPose = 0,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mTorso",
                    priority = 4,
                    rotations = listOf(
                        KeyframeAnim.RotKey(0f, Quat.IDENTITY),
                        KeyframeAnim.RotKey(2f, rot90),
                    ),
                    positions = emptyList(),
                ),
            ),
        )
        // t = 0.5s is a quarter of the 2s span: 22.5 degrees about Z.
        val q = anim.sampleRotation(anim.joints[0], 0.5f)!!
        assertEquals(0.19509f, q.z, 1e-3f)
        assertEquals(0.98079f, q.w, 1e-3f)
    }

    @Test
    fun playerEaseInBlendUsesSlerp() {
        val id = UUID.randomUUID()
        val anim = animWithOneRotKey(rot90, easeIn = 1f)
        val player = AnimationPlayer()
        player.syncActive(listOf(id), nowSec = 0f)
        // 0.25s into a 1s ease-in: weight 0.25, so the blend from identity
        // is a quarter of the 90-degree turn = 22.5 degrees about Z.
        val pose = player.evaluate(nowSec = 0.25f) { if (it == id) anim else null }
        val headRot = pose.rotations["mHead"]
        assertNotNull(headRot)
        assertEquals(0.19509f, headRot!!.z, 1e-3f)
        assertEquals(0.98079f, headRot.w, 1e-3f)
    }
}
