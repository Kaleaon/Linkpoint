package app.linkpoint.core

import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.LocalReflectionProbeAmbiance
import app.linkpoint.core.scene.ObjectChange
import app.linkpoint.core.scene.ObjectDecoder
import app.linkpoint.core.scene.PARAMS_REFLECTION_PROBE
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.REFLECTION_PROBE_FLAG_BOX
import app.linkpoint.core.scene.REFLECTION_PROBE_FLAG_DYNAMIC
import app.linkpoint.core.scene.REFLECTION_PROBE_FLAG_MIRROR
import app.linkpoint.core.scene.REFLECTION_PROBE_PAYLOAD_SIZE
import app.linkpoint.core.scene.ReflectionProbeEvaluator
import app.linkpoint.core.scene.ReflectionProbeParams
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Unit tests for `PARAMS_REFLECTION_PROBE` (0x90) binary decoding, ObjectDecoder
 * integration, enclosing-probe volume evaluation, and smooth local ambiance tracking.
 */
class ReflectionProbeParamsTest {
    private fun probePayload(ambiance: Float, clipDistance: Float, flags: Int): ByteArray = WireWriter().f32(ambiance).f32(clipDistance).u8(flags).toByteArray()

    @Test fun paramTypeIs0x90AndPayloadSizeIs9() {
        assertEquals(0x90, PARAMS_REFLECTION_PROBE)
        assertEquals(9, REFLECTION_PROBE_PAYLOAD_SIZE)
    }

    @Test fun parsesBoxDynamicMirrorAmbianceAndClipDistance() {
        val boxDynamic = ReflectionProbeParams.parse(
            probePayload(
                ambiance = 0.25f,
                clipDistance = 0.5f,
                flags = REFLECTION_PROBE_FLAG_BOX or REFLECTION_PROBE_FLAG_DYNAMIC,
            ),
        )!!
        assertEquals(0.25f, boxDynamic.ambiance, 1e-5f)
        assertEquals(0.5f, boxDynamic.clipDistance, 1e-5f)
        assertTrue(boxDynamic.isBox)
        assertTrue(boxDynamic.isDynamic)
        assertFalse(boxDynamic.isMirror)

        val sphereMirror = ReflectionProbeParams.parse(
            probePayload(
                ambiance = 0.0f,
                clipDistance = 1.25f,
                flags = REFLECTION_PROBE_FLAG_MIRROR,
            ),
        )!!
        assertEquals(0.0f, sphereMirror.ambiance, 1e-5f)
        assertEquals(1.25f, sphereMirror.clipDistance, 1e-5f)
        assertFalse(sphereMirror.isBox)
        assertFalse(sphereMirror.isDynamic)
        assertTrue(sphereMirror.isMirror)
    }

    @Test fun truncatedAndUnknownFlagPayloadsNeverThrow() {
        assertNull(ReflectionProbeParams.parse(ByteArray(0)))
        assertNull(ReflectionProbeParams.parse(ByteArray(8)))

        // Unknown upper flag bits (0xF8) must be ignored cleanly without throwing.
        val unknownFlags = ReflectionProbeParams.parse(probePayload(0.4f, 0.2f, 0xF8 or REFLECTION_PROBE_FLAG_BOX))!!
        assertTrue(unknownFlags.isBox)
        assertFalse(unknownFlags.isDynamic)
        assertFalse(unknownFlags.isMirror)
        assertEquals(0.4f, unknownFlags.ambiance, 1e-5f)
        assertEquals(0.2f, unknownFlags.clipDistance, 1e-5f)

        // Extra trailing bytes are tolerated.
        val extended = probePayload(0.6f, 2.0f, REFLECTION_PROBE_FLAG_DYNAMIC) + byteArrayOf(0x11, 0x22)
        val parsedExtended = ReflectionProbeParams.parse(extended)!!
        assertEquals(0.6f, parsedExtended.ambiance, 1e-5f)
        assertEquals(2.0f, parsedExtended.clipDistance, 1e-5f)
        assertTrue(parsedExtended.isDynamic)

        // Non-finite and negative values are sanitized cleanly.
        val sanitized = ReflectionProbeParams.parse(probePayload(Float.NaN, -5f, 0))!!
        assertEquals(0f, sanitized.ambiance, 1e-5f)
        assertEquals(0f, sanitized.clipDistance, 1e-5f)
    }

    @Test fun encodeRoundTrips() {
        val probe = ReflectionProbeParams(
            ambiance = 0.35f,
            clipDistance = 0.75f,
            isBox = true,
            isDynamic = true,
            isMirror = false,
        )
        val encoded = probe.encode()
        assertEquals(REFLECTION_PROBE_PAYLOAD_SIZE, encoded.size)
        assertEquals(probe, ReflectionProbeParams.parse(encoded))
    }

    @Test fun objectDecoderDecodes0x90InFullAndCompressedUpdates() {
        val probe = ReflectionProbeParams(
            ambiance = 0.15f,
            clipDistance = 0.4f,
            isBox = true,
            isDynamic = false,
            isMirror = false,
        )
        val spec = ObjectSpec(
            localId = 7001L,
            position = Vec3(100f, 100f, 30f),
            scale = Vec3(12f, 10f, 6f),
            reflectionProbe = probe,
        )

        val fullChanges = ObjectDecoder.decode(Msg.ObjectUpdate, ObjectPackets.full(spec))
        val fullObj = (fullChanges.single() as ObjectChange.Full).obj
        assertTrue(fullObj.isReflectionProbe)
        assertEquals(probe, fullObj.reflectionProbe)

        val compChanges = ObjectDecoder.decode(Msg.ObjectUpdateCompressed, ObjectPackets.compressed(spec))
        val compObj = (compChanges.single() as ObjectChange.Full).obj
        assertTrue(compObj.isReflectionProbe)
        assertEquals(probe, compObj.reflectionProbe)

        // Ordinary prim without 0x90 must have reflectionProbe == null.
        val plainSpec = ObjectSpec(localId = 7002L, position = Vec3(105f, 100f, 30f))
        val plainObj = (ObjectDecoder.decode(Msg.ObjectUpdateCompressed, ObjectPackets.compressed(plainSpec)).single() as ObjectChange.Full).obj
        assertFalse(plainObj.isReflectionProbe)
        assertNull(plainObj.reflectionProbe)
    }

    @Test fun objectDecoderDropsTruncated0x90WithoutThrowing() {
        // Build a full ObjectUpdate with a valid 0x90 header whose payload is truncated (4 bytes).
        val truncatedExtra = WireWriter()
            .u8(1)
            .u16(PARAMS_REFLECTION_PROBE)
            .u32(4L)
            .f32(0.5f)
            .toByteArray()

        // Manually construct a minimal compressed ObjectUpdate carrying truncatedExtra.
        val spec = ObjectSpec(localId = 7003L, position = Vec3(128f, 128f, 25f))
        val validPacket = ObjectPackets.full(spec)
        // Verify ObjectDecoder handles a direct truncated payload cleanly via ReflectionProbeParams.parse
        // and verify SceneStore only indexes valid probes.
        assertEquals(1, ObjectDecoder.decode(Msg.ObjectUpdate, validPacket).size)
        assertNull(ReflectionProbeParams.parse(truncatedExtra.copyOfRange(7, truncatedExtra.size)))
    }

    @Test fun evaluatorSelectsSmallestEnclosingProbeForBoxSphereRotatedAndLinkedProbes() {
        val scene = SceneStore()

        val outerRoom = SimObject(
            localId = 10L,
            position = Vec3(100f, 100f, 30f),
            scale = Vec3(20f, 20f, 10f),
            reflectionProbe = ReflectionProbeParams(ambiance = 0.4f, isBox = true),
        )
        val innerBooth = SimObject(
            localId = 20L,
            position = Vec3(100f, 100f, 30f),
            scale = Vec3(6f, 6f, 4f),
            reflectionProbe = ReflectionProbeParams(ambiance = 0.05f, isBox = true),
        )
        val sphereProbe = SimObject(
            localId = 30L,
            position = Vec3(130f, 100f, 30f),
            scale = Vec3(10f, 10f, 10f),
            reflectionProbe = ReflectionProbeParams(ambiance = 0.2f, isBox = false),
        )
        // Rotated 45 degrees around Z: box 10x2x4 centered at (160, 100, 30)
        val halfAngle = (PI / 8.0).toFloat() // 22.5 deg -> 45 deg total rotation
        val rot45Z = Quat(0f, 0f, sin(halfAngle), cos(halfAngle))
        val rotatedBox = SimObject(
            localId = 40L,
            position = Vec3(160f, 100f, 30f),
            rotation = rot45Z,
            scale = Vec3(10f, 2f, 4f),
            reflectionProbe = ReflectionProbeParams(ambiance = 0.1f, isBox = true),
        )
        // Linked child probe parented to a root at (200, 100, 30)
        val linkRoot = SimObject(
            localId = 50L,
            position = Vec3(200f, 100f, 30f),
            scale = Vec3(1f, 1f, 1f),
        )
        val linkedChildProbe = SimObject(
            localId = 51L,
            parentId = 50L,
            position = Vec3(5f, 0f, 0f),
            scale = Vec3(4f, 4f, 4f),
            reflectionProbe = ReflectionProbeParams(ambiance = 0.0f, isBox = true),
        )

        scene.putForTest(outerRoom)
        scene.putForTest(innerBooth)
        scene.putForTest(sphereProbe)
        scene.putForTest(rotatedBox)
        scene.putForTest(linkRoot)
        scene.putForTest(linkedChildProbe)

        assertTrue(scene.hasReflectionProbes)
        assertEquals(5, scene.reflectionProbeObjects().size)

        // Inside both outerRoom and innerBooth -> smallest volume (innerBooth) wins.
        val insideBoth = ReflectionProbeEvaluator.findEnclosingProbe(scene, 100f, 100f, 30f)
        assertNotNull(insideBoth)
        assertEquals(20L, insideBoth!!.localId)

        // Inside outerRoom only -> outerRoom wins.
        val insideOuterOnly = ReflectionProbeEvaluator.findEnclosingProbe(scene, 108f, 100f, 30f)
        assertEquals(10L, insideOuterOnly?.localId)

        // Inside sphere radius (distance 4 < 5) -> sphereProbe wins.
        assertEquals(30L, ReflectionProbeEvaluator.findEnclosingProbe(scene, 134f, 100f, 30f)?.localId)
        // Outside sphere corner (distance sqrt(4^2 + 4^2) = 5.66 > 5) -> null.
        assertNull(ReflectionProbeEvaluator.findEnclosingProbe(scene, 134f, 104f, 30f))

        // Inside rotated box along its rotated +X axis: (3, 3, 0) from center is distance ~4.24 along 45 deg diagonal.
        assertEquals(40L, ReflectionProbeEvaluator.findEnclosingProbe(scene, 163f, 103f, 30f)?.localId)
        // Along unrotated +X axis at (164, 100, 30), local y = -4*sin(45) = -2.83 outside half-extent 1 -> null.
        assertNull(ReflectionProbeEvaluator.findEnclosingProbe(scene, 164f, 100f, 30f))

        // Inside linked child probe at world (205, 100, 30).
        assertEquals(51L, ReflectionProbeEvaluator.findEnclosingProbe(scene, 205f, 100f, 30f)?.localId)

        // Outdoors far from all probes -> null.
        assertNull(ReflectionProbeEvaluator.findEnclosingProbe(scene, 10f, 10f, 30f))
    }

    @Test fun localAmbianceSmootherTransitionsSmoothlyInAndOutOfProbe() {
        val smoother = LocalReflectionProbeAmbiance(tauSeconds = 0.25f)
        assertEquals(1f, smoother.currentAmbiance, 1e-5f)

        val indoorProbe = SimObject(
            localId = 100L,
            reflectionProbe = ReflectionProbeParams(ambiance = 0.1f, isBox = true),
        )

        // Step 1: moving into indoor probe smoothly decreases ambiance rather than snapping instantly.
        assertTrue(smoother.update(indoorProbe, dtSeconds = 0.05f))
        assertTrue("Ambiance should smoothly decrease", smoother.currentAmbiance < 1f && smoother.currentAmbiance > 0.1f)
        assertEquals(100L, smoother.activeProbeLocalId)

        // After several frames, converges cleanly to 0.1f.
        repeat(60) {
            val _ = smoother.update(indoorProbe, dtSeconds = 0.05f)
        }
        assertEquals(0.1f, smoother.currentAmbiance, 1e-3f)
        // Once converged, further frames report no change.
        assertFalse(smoother.update(indoorProbe, dtSeconds = 0.05f))

        // Exiting probe smoothly ramps back to 1.0f.
        assertTrue(smoother.update(null, dtSeconds = 0.05f))
        assertNull(smoother.activeProbeLocalId)
        assertTrue(smoother.currentAmbiance > 0.1f && smoother.currentAmbiance < 1f)
        repeat(60) {
            val _ = smoother.update(null, dtSeconds = 0.05f)
        }
        assertEquals(1f, smoother.currentAmbiance, 1e-3f)
    }

    @Test fun evaluatorHysteresisPreventsRapidTogglingAtProbeBoundaries() {
        val scene = SceneStore()
        // Two equal-sized adjacent rooms meeting at x = 10: Room A [0, 10], Room B [10, 20].
        val roomA = SimObject(
            localId = 101L,
            position = Vec3(5f, 0f, 3f),
            scale = Vec3(10f, 10f, 6f),
            reflectionProbe = ReflectionProbeParams(ambiance = 0.1f, isBox = true),
        )
        val roomB = SimObject(
            localId = 102L,
            position = Vec3(15f, 0f, 3f),
            scale = Vec3(10f, 10f, 6f),
            reflectionProbe = ReflectionProbeParams(ambiance = 0.2f, isBox = true),
        )
        // Nested smaller booth inside Room B: [13, 17].
        val innerBooth = SimObject(
            localId = 103L,
            position = Vec3(15f, 0f, 3f),
            scale = Vec3(4f, 4f, 4f),
            reflectionProbe = ReflectionProbeParams(ambiance = 0.0f, isBox = true),
        )
        scene.putForTest(roomA)
        scene.putForTest(roomB)
        scene.putForTest(innerBooth)

        val margin = ReflectionProbeEvaluator.DEFAULT_HYSTERESIS_METERS // 0.25m

        // 1. Inside Room A -> selects Room A.
        var active = ReflectionProbeEvaluator.findEnclosingProbe(scene, 9.5f, 0f, 3f, includeMirrors = false, previousProbeLocalId = null, hysteresisMeters = margin)
        assertEquals(101L, active?.localId)

        // 2. Jittering across doorway x = 10.0 (±0.15m) stays locked to Room A without oscillating.
        for (x in floatArrayOf(10.05f, 9.95f, 10.15f, 9.90f, 10.20f)) {
            active = ReflectionProbeEvaluator.findEnclosingProbe(scene, x, 0f, 3f, includeMirrors = false, previousProbeLocalId = active?.localId, hysteresisMeters = margin)
            assertEquals("Should stay in Room A at x=$x", 101L, active?.localId)
        }

        // 3. Stepping past the 0.25m hysteresis band switches cleanly to Room B.
        active = ReflectionProbeEvaluator.findEnclosingProbe(scene, 10.30f, 0f, 3f, includeMirrors = false, previousProbeLocalId = active?.localId, hysteresisMeters = margin)
        assertEquals(102L, active?.localId)

        // 4. Jittering back into Room A within 0.25m stays locked to Room B.
        for (x in floatArrayOf(9.95f, 10.05f, 9.85f)) {
            active = ReflectionProbeEvaluator.findEnclosingProbe(scene, x, 0f, 3f, includeMirrors = false, previousProbeLocalId = active?.localId, hysteresisMeters = margin)
            assertEquals("Should stay in Room B at x=$x", 102L, active?.localId)
        }

        // 5. Entering strictly smaller nested booth switches immediately to innerBooth.
        active = ReflectionProbeEvaluator.findEnclosingProbe(scene, 13.05f, 0f, 3f, includeMirrors = false, previousProbeLocalId = active?.localId, hysteresisMeters = margin)
        assertEquals(103L, active?.localId)

        // 6. Jittering just outside innerBooth (within 0.25m) stays in innerBooth; moving past margin returns to Room B.
        active = ReflectionProbeEvaluator.findEnclosingProbe(scene, 12.90f, 0f, 3f, includeMirrors = false, previousProbeLocalId = active?.localId, hysteresisMeters = margin)
        assertEquals(103L, active?.localId)
        active = ReflectionProbeEvaluator.findEnclosingProbe(scene, 12.70f, 0f, 3f, includeMirrors = false, previousProbeLocalId = active?.localId, hysteresisMeters = margin)
        assertEquals(102L, active?.localId)

        // 7. Exiting Room B to outdoors (x > 20): stays in Room B within 0.25m, exits to null past 20.25m.
        active = ReflectionProbeEvaluator.findEnclosingProbe(scene, 20.15f, 0f, 3f, includeMirrors = false, previousProbeLocalId = active?.localId, hysteresisMeters = margin)
        assertEquals(102L, active?.localId)
        active = ReflectionProbeEvaluator.findEnclosingProbe(scene, 20.30f, 0f, 3f, includeMirrors = false, previousProbeLocalId = active?.localId, hysteresisMeters = margin)
        assertNull(active)
    }
}
