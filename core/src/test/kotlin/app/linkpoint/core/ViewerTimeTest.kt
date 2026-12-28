package app.linkpoint.core

import app.linkpoint.core.env.RegionEnvironment
import app.linkpoint.core.net.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI

/**
 * SimulatorViewerTime (design §6): Low 150, a single TimeInfo block, no AgentData. The
 * space-time counter is the only effective payload, dead-reckoned between messages;
 * SunPhase is radians (0 = 06:00 sunrise) and never positions the day cycle.
 *
 * No session-level test here: the ViewerSession dispatch branch is a three-line flow update
 * in the shape of the other Incoming branches, and the FakeSim loopback path it would need
 * is in the sandbox's standing socket-failure set (SessionTest 3/3) — UDP is blocked here.
 * Live proof waits on the OpenSim harness.
 */
class ViewerTimeTest {
    private fun body(
        usec: Long = 1_700_000_000_000_000L,
        secPerDay: Long = 14400,
        secPerYear: Long = 31_557_600,
        sunDir: FloatArray = floatArrayOf(0.1f, 0.2f, 0.9f),
        phase: Float = (PI / 2).toFloat(),
        angVel: FloatArray = floatArrayOf(0f, 0f, 0.001f),
    ) = WireWriter().u64(usec).u32(secPerDay).u32(secPerYear)
        .vec3(sunDir[0], sunDir[1], sunDir[2]).f32(phase).vec3(angVel[0], angVel[1], angVel[2]).toByteArray()

    @Test fun parsesTimeInfoInTemplateOrder() {
        val m = Messages.parse(Msg.SimulatorViewerTime, body()) as Incoming.SimulatorViewerTime
        assertEquals(1_700_000_000_000_000L, m.usecSinceStart)
        assertEquals(14400L, m.secPerDay)
        assertEquals(31_557_600L, m.secPerYear)
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.9f), m.sunDirection, 0f)
        assertEquals((PI / 2).toFloat(), m.sunPhase, 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0.001f), m.sunAngVelocity, 0f)
    }

    @Test fun truncatedBodyIsUnhandled() {
        assertTrue(Messages.parse(Msg.SimulatorViewerTime, ByteArray(10)) is Incoming.Unhandled)
    }

    @Test fun sunPhaseIsRadiansWithSunriseAtZero() {
        // (PI/2).toFloat() is not exactly pi/2, so the hour carries float rounding (~2e-7 h).
        assertEquals(6.0, ViewerTime.sunPhaseToHours(0f), 1e-9)
        assertEquals(12.0, ViewerTime.sunPhaseToHours((PI / 2).toFloat()), 1e-6)
        assertEquals(18.0, ViewerTime.sunPhaseToHours(PI.toFloat()), 1e-6)
        assertEquals(0.0, ViewerTime.sunPhaseToHours((3 * PI / 2).toFloat()), 1e-6)
    }

    @Test fun spaceTimeDeadReckonsByRealElapsedTime() {
        val t = ViewerTime(1_000L, 14400, 31_557_600, floatArrayOf(0f, 0f, 1f), 0f, floatArrayOf(0f, 0f, 0f), receivedAtMs = 5000)
        assertEquals(1_000L, t.spaceTimeUsecAt(5000))
        assertEquals(2_001_000L, t.spaceTimeUsecAt(7000))
    }

    @Test fun dayOffsetDefaultsToViewer57600() {
        // Two sky frames at keys 0.0 (red sun) and 0.5 (blue sun), day length 20000, no day_offset:
        // the viewer default offset 57600 puts now=0 at fraction 57600 % 20000 / 20000 = 0.88,
        // 76% of the way from the 0.5 frame (blue) back to the 0.0 frame (red).
        val cycle = mapOf<String, Any?>(
            "day_length" to 20000,
            "day_cycle" to mapOf(
                "tracks" to listOf(
                    listOf<Map<String, Any?>>(),
                    listOf(mapOf("key_keyframe" to 0.0, "key_name" to "red"), mapOf("key_keyframe" to 0.5, "key_name" to "blue")),
                ),
                "frames" to mapOf(
                    "red" to mapOf("type" to "sky", "sunlight_color" to listOf(1.0, 0.0, 0.0)),
                    "blue" to mapOf("type" to "sky", "sunlight_color" to listOf(0.0, 0.0, 1.0)),
                ),
            ),
        )
        val env = RegionEnvironment.fromLlsd(mapOf("environment" to cycle))!!
        val sunlight = env.sample(0.0).sky.sunlightColor
        assertEquals(0.76, sunlight[0], 1e-9)
        assertEquals(0.24, sunlight[2], 1e-9)
    }
}
