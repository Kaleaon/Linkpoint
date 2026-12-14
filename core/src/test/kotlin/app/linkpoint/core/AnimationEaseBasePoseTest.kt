package app.linkpoint.core

import app.linkpoint.core.scene.AnimationPlayer
import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.KeyframeAnim
import app.linkpoint.core.scene.Quat
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the Phase 1 deviation-2 fix (plan run 35): the ease cross-fade blends
 * from the underlying procedural locomotion pose, not from bind pose. Before
 * the fix [AnimationPlayer.evaluate] started every joint's accumulation at
 * [Quat.IDENTITY], so a joint mid-ease-in faded from the T-pose while
 * [AvatarRig.computePose] replaced the procedural rotation with the blend —
 * the player's KDoc claimed a cross-fade onto the locomotion pose, the code
 * did not do it. The discriminating values below separate the two: a 90-degree
 * procedural base eased 25% toward a 180-degree clip is 112.5 degrees about Z
 * (z = sin 56.25 deg = 0.83147), while the old bind-pose fade would give 45
 * degrees (z = sin 22.5 deg = 0.38268).
 */
class AnimationEaseBasePoseTest {

    /** 90 degrees about Z. */
    private val rot90 = Quat(0f, 0f, 0.70710677f, 0.70710677f)

    /** 180 degrees about Z. */
    private val rot180 = Quat(0f, 0f, 1f, 0f)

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
    fun easeInBlendsFromProceduralBaseNotIdentity() {
        val id = UUID.randomUUID()
        val anim = animWithOneRotKey(rot180, easeIn = 1f)
        val player = AnimationPlayer()
        player.syncActive(listOf(id), nowSec = 0f)
        // 0.25s into a 1s ease-in: weight 0.25, so the blend from the 90-degree
        // procedural base toward the 180-degree clip is 112.5 degrees about Z.
        val pose = player.evaluate(
            nowSec = 0.25f,
            baseRotations = mapOf("mHead" to rot90),
        ) { if (it == id) anim else null }
        val headRot = pose.rotations["mHead"]
        assertNotNull(headRot)
        assertEquals(0.83147f, headRot!!.z, 1e-3f)
        assertEquals(0.55557f, headRot.w, 1e-3f)
    }

    @Test
    fun fullEaseReturnsClipExactlyRegardlessOfBase() {
        val id = UUID.randomUUID()
        val anim = animWithOneRotKey(rot180, easeIn = 1f)
        val player = AnimationPlayer()
        player.syncActive(listOf(id), nowSec = 0f)
        // Weight 1: the clip wins exactly, the base no longer matters.
        val pose = player.evaluate(
            nowSec = 1f,
            baseRotations = mapOf("mHead" to rot90),
        ) { if (it == id) anim else null }
        val headRot = pose.rotations["mHead"]
        assertNotNull(headRot)
        assertEquals(1f, headRot!!.z, 1e-6f)
        assertEquals(0f, headRot.w, 1e-6f)
    }

    @Test
    fun baseDoesNotLeakUnanimatedJoints() {
        val id = UUID.randomUUID()
        val anim = animWithOneRotKey(rot180, easeIn = 1f)
        val player = AnimationPlayer()
        player.syncActive(listOf(id), nowSec = 0f)
        // The clip only touches mHead: a base entry for mTorso must not
        // manufacture an mTorso override in the blended pose.
        val pose = player.evaluate(
            nowSec = 0.25f,
            baseRotations = mapOf("mHead" to rot90, "mTorso" to rot90),
        ) { if (it == id) anim else null }
        assertNotNull(pose.rotations["mHead"])
        assertNull(pose.rotations["mTorso"])
        assertTrue(pose.rotations.keys == setOf("mHead"))
    }

    @Test
    fun proceduralLocalRotationsCoverStandAndWalk() {
        // STAND at phase 0: exactly the 9 joints the idle pose drives.
        val stand = AvatarRig.proceduralLocalRotations(AvatarMotionPose.STAND, 0f)
        assertEquals(
            setOf(
                "mTorso", "mChest", "mHead",
                "mCollarLeft", "mCollarRight",
                "mShoulderLeft", "mShoulderRight",
                "mElbowLeft", "mElbowRight",
            ),
            stand.keys,
        )
        // Arms hang down at the sides: the shoulder rotation is X-dominant
        // (euler(-1.14, -0.04, -0.05) -> x ~= -0.54).
        val shoulder = stand["mShoulderLeft"]
        assertNotNull(shoulder)
        assertTrue("Shoulder X must dominate the swing down", shoulder!!.x < -0.5f)
        assertTrue("Shoulder Y/Z stay small", kotlin.math.abs(shoulder.y) < 0.05f)
        // WALK drives the legs, which STAND never touches.
        val walk = AvatarRig.proceduralLocalRotations(AvatarMotionPose.WALK, 0.35f)
        assertNotNull(walk["mHipLeft"])
        assertNotNull(walk["mKneeLeft"])
        assertNull(walk["mHead"])
    }
}
