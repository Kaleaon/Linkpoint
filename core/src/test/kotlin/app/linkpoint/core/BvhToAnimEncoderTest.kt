package app.linkpoint.core

import app.linkpoint.core.scene.AnimDecoder
import app.linkpoint.core.scene.BvhEncodeOptions
import app.linkpoint.core.scene.BvhToAnimEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BvhToAnimEncoderTest {

    private val sampleBvh = """
        HIERARCHY
        ROOT hip
        {
          OFFSET 0.0 0.0 0.0
          CHANNELS 6 Xposition Yposition Zposition Zrotation Xrotation Yrotation
          JOINT chest
          {
            OFFSET 0.0 10.0 0.0
            CHANNELS 3 Zrotation Xrotation Yrotation
            End Site
            {
              OFFSET 0.0 5.0 0.0
            }
          }
        }
        MOTION
        Frames: 4
        Frame Time: 0.25
        0.0 0.0 0.0  0.0 0.0 0.0  0.0 0.0 0.0
        0.0 2.0 0.0  0.0 15.0 0.0  10.0 0.0 0.0
        0.0 4.0 0.0  0.0 30.0 0.0  20.0 0.0 0.0
        0.0 2.0 0.0  0.0 15.0 0.0  10.0 0.0 0.0
    """.trimIndent().toByteArray(Charsets.UTF_8)

    @Test
    fun bvhEncodesToAnimV1AndRoundTripsThroughAnimDecoder() {
        val opts = BvhEncodeOptions(
            priority = 5,
            loop = true,
            loopInFraction = 0.25f,
            loopOutFraction = 1.0f,
            easeInSec = 0.2f,
            easeOutSec = 0.2f,
        )
        val encoded = BvhToAnimEncoder.encodeBvh(sampleBvh, opts)
        assertEquals(4, encoded.frameCount)
        assertEquals(2, encoded.jointCount)
        assertEquals(0.75f, encoded.durationSec, 1e-4f)
        assertTrue(encoded.animBytes.isNotEmpty())

        val decoded = AnimDecoder.decode(encoded.animBytes)
        assertEquals(1, decoded.version)
        assertEquals(0, decoded.subVersion)
        assertEquals(5, decoded.basePriority)
        assertTrue(decoded.loop)
        assertEquals(0.75f, decoded.duration, 1e-4f)
        assertEquals(0.75f * 0.25f, decoded.loopInPoint, 1e-3f)
        assertEquals(0.75f, decoded.loopOutPoint, 1e-3f)
        assertEquals(2, decoded.joints.size)
        assertEquals("mPelvis", decoded.joints[0].name)
        assertEquals("mChest", decoded.joints[1].name)
        assertEquals(4, decoded.joints[0].rotations.size)
        assertEquals(4, decoded.joints[0].positions.size)
        assertEquals(4, decoded.joints[1].rotations.size)
        assertEquals(0, decoded.joints[1].positions.size)
    }

    @Test
    fun rejectsBvhExceeding60SecondSecondLifeLimit() {
        val tooLongBvh = buildString {
            appendLine("HIERARCHY")
            appendLine("ROOT hip")
            appendLine("{")
            appendLine("  OFFSET 0 0 0")
            appendLine("  CHANNELS 3 Zrotation Xrotation Yrotation")
            appendLine("}")
            appendLine("MOTION")
            appendLine("Frames: 70")
            appendLine("Frame Time: 1.0")
            repeat(70) { appendLine("0 0 0") }
        }.toByteArray(Charsets.UTF_8)

        assertThrows(IllegalArgumentException::class.java) {
            BvhToAnimEncoder.encodeBvh(tooLongBvh)
        }
    }
}
