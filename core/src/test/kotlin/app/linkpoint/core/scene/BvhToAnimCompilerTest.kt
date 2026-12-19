package app.linkpoint.core.scene

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BvhToAnimCompilerTest {
    private val sampleBvh =
        """
        HIERARCHY
        ROOT hip
        {
          OFFSET 0.0 0.0 0.0
          CHANNELS 6 Xposition Yposition Zposition Zrotation Xrotation Yrotation
          JOINT chest
          {
            OFFSET 0.0 10.0 0.0
            CHANNELS 3 Zrotation Xrotation Yrotation
            JOINT rShldr
            {
              OFFSET -5.0 2.0 0.0
              CHANNELS 3 Zrotation Xrotation Yrotation
              End Site
              {
                OFFSET -10.0 0.0 0.0
              }
            }
          }
        }
        MOTION
        Frames: 3
        Frame Time: 0.5
        0.0 0.0 0.0 0.0 0.0 0.0 0.0 0.0 0.0 0.0 0.0 0.0
        10.0 5.0 0.0 0.0 0.0 90.0 0.0 30.0 0.0 45.0 0.0 0.0
        20.0 10.0 0.0 0.0 0.0 180.0 0.0 60.0 0.0 90.0 0.0 0.0
        """.trimIndent().toByteArray(Charsets.UTF_8)

    @Test
    fun compilesBvhToValidSlAnimAndRoundTripsThroughAnimDecoder() {
        assertTrue(BvhToAnimCompiler.isBvh(sampleBvh))

        val compiled =
            BvhToAnimCompiler.compile(
                sampleBvh,
                BvhCompileOptions(basePriority = 4, loop = true, easeInDuration = 0.2f, easeOutDuration = 0.4f),
            )
        assertFalse(BvhToAnimCompiler.isBvh(compiled))

        val decoded = AnimDecoder.decode(compiled)
        assertEquals(1, decoded.version)
        assertEquals(0, decoded.subVersion)
        assertEquals(4, decoded.basePriority)
        assertEquals(1.0f, decoded.duration, 1e-4f)
        assertTrue(decoded.loop)
        assertEquals(0.2f, decoded.easeInDuration, 1e-4f)
        assertEquals(0.4f, decoded.easeOutDuration, 1e-4f)
        assertEquals(listOf("mPelvis", "mChest", "mShoulderRight"), decoded.joints.map { it.name })

        val pelvis = decoded.joints[0]
        assertEquals(3, pelvis.rotations.size)
        assertEquals(3, pelvis.positions.size)
        // Frame 0 position delta is (0, 0, 0); frame 2 delta is (x=20in->y_sl=0.508m, y=10in->z_sl=0.254m)
        assertEquals(0f, pelvis.positions[0].position.y, 1e-3f)
        assertEquals(0.508f, pelvis.positions[2].position.y, 1e-3f)
        assertEquals(0.254f, pelvis.positions[2].position.z, 1e-3f)
        // Frame 1: Yrotation=90 deg around BVH Y -> SL Z axis -> qz ~= sin(45 deg) = 0.7071
        assertEquals(0.7071f, pelvis.rotations[1].rotation.z, 1e-2f)
    }

    @Test
    fun prepareForUploadPassesValidAnimThroughAndRejectsGarbage() {
        val validAnim = BvhToAnimCompiler.compile(sampleBvh)
        val passthrough = BvhToAnimCompiler.prepareForUpload(validAnim)
        assertArrayEquals(validAnim, passthrough)

        assertThrows(IllegalArgumentException::class.java) {
            BvhToAnimCompiler.prepareForUpload("not a bvh or anim".toByteArray(Charsets.UTF_8))
        }
    }

    @Test
    fun rejectsBvhExceedingSecondLifeDurationLimit() {
        val tooLongBvh =
            """
            HIERARCHY
            ROOT mPelvis
            {
              OFFSET 0 0 0
              CHANNELS 3 Zrotation Xrotation Yrotation
            }
            MOTION
            Frames: 2
            Frame Time: 65.0
            0 0 0
            0 0 0
            """.trimIndent().toByteArray(Charsets.UTF_8)

        assertThrows(IllegalArgumentException::class.java) {
            BvhToAnimCompiler.compile(tooLongBvh)
        }
    }
}
