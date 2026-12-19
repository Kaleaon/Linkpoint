package app.linkpoint.core

import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import app.linkpoint.core.scene.DisplacerCut
import app.linkpoint.core.scene.RefractionMode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaterPrim
import app.linkpoint.core.scene.WaterPrimTracker
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/**
 * Killer Frost water prims (studio-plan/water-prims-format.md): the marker,
 * the description-token parser, the face-0 colour/clarity formulas, and the
 * per-appearance fetch tracker. Renderer integration (hide the prim's faces,
 * surface/water-level rules, displacers) follows as its own chunk.
 */
class WaterPrimTest {
    private val marker = "\u2800"
    private val idA = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val idB = UUID.fromString("66666666-7777-8888-9999-000000000000")

    // Marker detection (spec §1).

    @Test fun markerIsExactlyOneBrailleBlank() {
        assertTrue(WaterPrim.isWaterMarker(marker))
        assertTrue(WaterPrim.isWaterMarker("  $marker  "))
        assertTrue(WaterPrim.isWaterMarker("\t$marker\n"))
    }

    @Test fun markerRejectsEverythingElse() {
        assertFalse(WaterPrim.isWaterMarker(null))
        assertFalse(WaterPrim.isWaterMarker(""))
        assertFalse(WaterPrim.isWaterMarker("   "))
        assertFalse(WaterPrim.isWaterMarker("$marker$marker"))
        assertFalse(WaterPrim.isWaterMarker("${marker}x"))
        assertFalse(WaterPrim.isWaterMarker("x$marker"))
        assertFalse(WaterPrim.isWaterMarker("water"))
        assertFalse(WaterPrim.isWaterMarker(" "))
    }

    // Description parser (spec §3).

    @Test fun specExampleParses() {
        val s = WaterPrim.parseDescription("w0.5,-0.3 v1.2,0.8 a0.04 b0.2 C1.5")
        assertArrayEquals(floatArrayOf(0.5f, -0.3f), s.largeWaveDirection!!, 0f)
        assertArrayEquals(floatArrayOf(1.2f, 0.8f), s.smallWaveDirection!!, 0f)
        assertEquals(0.04f, s.refractionAbove!!, 0f)
        assertEquals(0.2f, s.refractionBelow!!, 0f)
        assertEquals(1.5f, s.caustics!!, 0f)
        assertFalse(s.isDisplacer)
        assertEquals(DisplacerCut.BOTH, s.displacerCut)
        assertNull(s.wakeStrength)
    }

    @Test fun emptyDescriptionMeansPlainWater() {
        val s = WaterPrim.parseDescription("")
        assertFalse(s.isDisplacer)
        assertEquals(DisplacerCut.BOTH, s.displacerCut)
        assertNull(s.wakeStrength)
        assertNull(s.largeWaveDirection)
        assertNull(s.normalMapId)
        assertNull(s.volumetricLighting)
        assertEquals(WaterPrim.parseDescription("   "), s)
    }

    @Test fun allKeysParse() {
        val s = WaterPrim.parseDescription(
            "d xr k2.5 u3.5 n1,2,3 w-4,5 v6,-7 r0.25,0.75 a1.5 b2.5 l-0.25 " +
                "m11111111-2222-3333-4444-555555555555 Ri D12.5 P0.5 W25 O370 T0.75 S2 C8 V1 Y0 U1",
        )
        assertTrue(s.isDisplacer)
        assertEquals(DisplacerCut.REGION, s.displacerCut)
        assertEquals(2.5f, s.wakeStrength!!, 0f)
        assertEquals(3.5f, s.underwaterFogModifier!!, 0f)
        assertArrayEquals(floatArrayOf(1f, 2f, 3f), s.waveletNormalScale!!, 0f)
        assertArrayEquals(floatArrayOf(-4f, 5f), s.largeWaveDirection!!, 0f)
        assertArrayEquals(floatArrayOf(6f, -7f), s.smallWaveDirection!!, 0f)
        assertArrayEquals(floatArrayOf(0.25f, 0.75f), s.fresnel!!, 0f)
        assertEquals(1.5f, s.refractionAbove!!, 0f)
        assertEquals(2.5f, s.refractionBelow!!, 0f)
        assertEquals(-0.25f, s.blurMultiplier!!, 0f)
        assertEquals(UUID.fromString("11111111-2222-3333-4444-555555555555"), s.normalMapId)
        assertEquals(RefractionMode.IOR, s.refractionMode)
        assertEquals(12.5f, s.refractionDepth!!, 0f)
        assertEquals(0.5f, s.dispersion!!, 0f)
        assertEquals(25f, s.windSpeed!!, 0f)
        assertEquals(10f, s.windRotation!!, 0f) // 370 wraps to 10
        assertEquals(0.75f, s.turbulence!!, 0f)
        assertEquals(2f, s.timeScale!!, 0f)
        assertEquals(8f, s.caustics!!, 0f)
        assertEquals(true, s.volumetricLighting)
        assertEquals(false, s.dynamicWaves)
        assertEquals(true, s.underwaterEffect)
    }

    @Test fun displacerCutVariants() {
        assertEquals(DisplacerCut.PRIMS, WaterPrim.parseDescription("d xp").displacerCut)
        assertEquals(DisplacerCut.BOTH, WaterPrim.parseDescription("d xrp").displacerCut)
        assertEquals(DisplacerCut.NONE, WaterPrim.parseDescription("d x0").displacerCut)
        assertEquals(DisplacerCut.BOTH, WaterPrim.parseDescription("d").displacerCut)
        assertEquals(DisplacerCut.BOTH, WaterPrim.parseDescription("d xzz").displacerCut)
    }

    @Test fun unknownAndBadTokensIgnored() {
        val s = WaterPrim.parseDescription("z9 q1 c0.5 f0.5 t2 kXYZ w1 n1,2 mnot-a-uuid V2 Rq Oabc aNaN")
        assertFalse(s.isDisplacer)
        assertNull(s.wakeStrength)
        assertNull(s.largeWaveDirection)
        assertNull(s.waveletNormalScale)
        assertNull(s.normalMapId)
        assertNull(s.volumetricLighting)
        assertNull(s.refractionMode)
        assertNull(s.windRotation)
        assertNull(s.refractionAbove)
    }

    @Test fun oldKeysIgnored() {
        // c/f/t/q were removed: colour and clarity now come from face 0.
        val s = WaterPrim.parseDescription("c1,0,0 f0.5 t0.2 q9")
        assertEquals(WaterPrim.parseDescription(""), s)
    }

    @Test fun valuesClampToSpecRanges() {
        val s = WaterPrim.parseDescription(
            "k99 u-5 n-1,11,5 w-30,30 v25,-25 r-1,2 a9 b-1 l-2 D0.01 P2 W0.05 T-1 S9 C99",
        )
        assertEquals(10f, s.wakeStrength!!, 0f)
        assertEquals(0f, s.underwaterFogModifier!!, 0f)
        assertArrayEquals(floatArrayOf(0f, 10f, 5f), s.waveletNormalScale!!, 0f)
        assertArrayEquals(floatArrayOf(-20f, 20f), s.largeWaveDirection!!, 0f)
        assertArrayEquals(floatArrayOf(20f, -20f), s.smallWaveDirection!!, 0f)
        assertArrayEquals(floatArrayOf(0f, 1f), s.fresnel!!, 0f)
        assertEquals(3f, s.refractionAbove!!, 0f)
        assertEquals(0f, s.refractionBelow!!, 0f)
        assertEquals(-0.5f, s.blurMultiplier!!, 0f)
        assertEquals(0.1f, s.refractionDepth!!, 0f)
        assertEquals(1f, s.dispersion!!, 0f)
        assertEquals(0.1f, s.windSpeed!!, 0f)
        assertEquals(0f, s.turbulence!!, 0f)
        assertEquals(4f, s.timeScale!!, 0f)
        assertEquals(10f, s.caustics!!, 0f)
    }

    @Test fun windRotationWraps() {
        assertEquals(0f, WaterPrim.parseDescription("O360").windRotation!!, 0f)
        assertEquals(330f, WaterPrim.parseDescription("O-30").windRotation!!, 0f)
        assertEquals(90f, WaterPrim.parseDescription("O450").windRotation!!, 0f)
    }

    @Test fun lastTokenWinsForSameKey() {
        val s = WaterPrim.parseDescription("k1 k2.5 a0.1 a0.2")
        assertEquals(2.5f, s.wakeStrength!!, 0f)
        assertEquals(0.2f, s.refractionAbove!!, 0f)
    }

    @Test fun tokenOrderDoesNotMatter() {
        val a = WaterPrim.parseDescription("w0.5,-0.3 C1.5 a0.04")
        val b = WaterPrim.parseDescription("a0.04 C1.5 w0.5,-0.3")
        assertEquals(a, b)
    }

    @Test fun refractionModeSimple() {
        assertEquals(RefractionMode.SIMPLE, WaterPrim.parseDescription("Rs").refractionMode)
    }

    @Test fun displacerNeedsBareDToken() {
        assertFalse(WaterPrim.parseDescription("d0.5").isDisplacer)
        assertFalse(WaterPrim.parseDescription("dx").isDisplacer)
        assertTrue(WaterPrim.parseDescription("d k1").isDisplacer)
    }

    // Colour / clarity formulas (spec §2).

    @Test fun clarityFromFaceAlpha() {
        assertEquals(0.05f, WaterPrim.clarityFromFaceAlpha(1f), 1e-6f)
        assertEquals(12.5f, WaterPrim.clarityFromFaceAlpha(0f), 1e-6f)
        assertEquals(6.25f, WaterPrim.clarityFromFaceAlpha(0.5f), 1e-6f)
        assertEquals(1.25f, WaterPrim.clarityFromFaceAlpha(0.9f), 1e-6f)
        assertEquals(0.05f, WaterPrim.clarityFromFaceAlpha(1.5f), 1e-6f) // clamped alpha
    }

    @Test fun fogDensityFromClarity() {
        // -1 / (clarity * ln 0.98); ln(0.98) ~= -0.0202027.
        assertEquals(3.96f, WaterPrim.fogDensityFromClarity(12.5f), 0.01f)
        assertEquals(990.0f, WaterPrim.fogDensityFromClarity(0.05f), 1.0f)
        assertEquals(7.92f, WaterPrim.fogDensityFromClarity(6.25f), 0.01f)
    }

    @Test fun surfaceFaceRule() {
        assertTrue(WaterPrim.isSurfaceFace(0.51f))
        assertTrue(WaterPrim.isSurfaceFace(1f))
        assertFalse(WaterPrim.isSurfaceFace(0.5f))
        assertFalse(WaterPrim.isSurfaceFace(0f))
        assertFalse(WaterPrim.isSurfaceFace(-1f))
    }

    // Fetch tracker (spec §1: re-read only when the marker (re)appears).

    @Test fun trackerFetchesOncePerAppearance() {
        val t = WaterPrimTracker()
        assertEquals(WaterPrimTracker.Event.Fetch(idA), t.note(idA, true, true))
        t.markFetched(idA)
        assertEquals(WaterPrimTracker.Event.None, t.note(idA, true, true))
        assertEquals(WaterPrimTracker.Event.None, t.note(idA, true, true))
        assertTrue(t.isMarked(idA))
    }

    @Test fun trackerRefetchesAfterMarkerClears() {
        val t = WaterPrimTracker()
        t.note(idA, true, true)
        t.markFetched(idA)
        assertEquals(WaterPrimTracker.Event.Clear(idA), t.note(idA, false, true))
        assertFalse(t.isMarked(idA))
        assertEquals(WaterPrimTracker.Event.Fetch(idA), t.note(idA, true, true))
    }

    @Test fun trackerIgnoresAttachmentsAvatarsAndNullIds() {
        val t = WaterPrimTracker()
        assertEquals(WaterPrimTracker.Event.None, t.note(idA, true, false)) // attachment
        assertEquals(WaterPrimTracker.Event.None, t.note(null, true, true))
        assertEquals(WaterPrimTracker.Event.None, t.note(idB, false, true))
        assertEquals(0, t.markedCount)
    }

    @Test fun trackerClearOnlyFiresWhenMarked() {
        val t = WaterPrimTracker()
        assertEquals(WaterPrimTracker.Event.None, t.note(idA, false, true))
        t.note(idA, true, true)
        t.markFetched(idA)
        // Losing the object (attachment / avatar) also clears it.
        assertEquals(WaterPrimTracker.Event.Clear(idA), t.note(idA, true, false))
    }

    @Test fun trackerUnlaunchedFetchStaysPending() {
        val t = WaterPrimTracker()
        // Fetch offered but never launched (batch bound): the next batch
        // must offer it again, not silently drop it.
        assertEquals(WaterPrimTracker.Event.Fetch(idA), t.note(idA, true, true))
        assertEquals(WaterPrimTracker.Event.Fetch(idA), t.note(idA, true, true))
        t.markFetched(idA)
        assertEquals(WaterPrimTracker.Event.None, t.note(idA, true, true))
    }

    @Test fun trackerPruneDropsDepartedObjects() {
        val t = WaterPrimTracker()
        t.note(idA, true, true)
        t.markFetched(idA)
        t.note(idB, true, true)
        t.markFetched(idB)
        t.prune(setOf(idA))
        assertTrue(t.isMarked(idA))
        assertFalse(t.isMarked(idB))
        t.clear()
        assertEquals(0, t.markedCount)
    }

    @Test fun trackerRemoveAllDropsKilledObjectsDirectly() {
        val t = WaterPrimTracker()
        t.note(idA, true, true)
        t.markFetched(idA)
        t.note(idB, true, true)
        t.markFetched(idB)
        t.removeAll(setOf(idB))
        assertTrue(t.isMarked(idA))
        assertFalse(t.isMarked(idB))
        assertEquals(1, t.markedCount)
    }

    @Test fun dirtyWaterQueueTracksMarkerChangesSkipsMotionAndCleansUpOnKill() {
        val store = SceneStore()
        // Object without text does not enter dirty water queue.
        store.process(Received(Msg.ObjectUpdate, ObjectPackets.full(ObjectSpec(10, fullId = idA, position = Vec3.ZERO, text = ""))))
        assertTrue(store.drainDirtyWaterObjects().isEmpty())

        // Adding the U+2800 marker marks it dirty.
        store.process(Received(Msg.ObjectUpdate, ObjectPackets.full(ObjectSpec(10, fullId = idA, position = Vec3.ZERO, text = marker))))
        assertEquals(listOf(10L), store.drainDirtyWaterObjects().map { it.localId })
        assertTrue(store.drainDirtyWaterObjects().isEmpty())

        // Pure terse motion does not re-dirty water markers.
        store.process(Received(Msg.ImprovedTerseObjectUpdate, ObjectPackets.terse(10L, Vec3(20f, 20f, 25f))))
        assertTrue(store.drainDirtyWaterObjects().isEmpty())

        // Requeue rollover preserves pending fetch for next tick.
        store.requeueDirtyWater(10L)
        assertEquals(listOf(10L), store.drainDirtyWaterObjects().map { it.localId })

        // Clearing the marker marks it dirty so ViewerSession can clear water settings.
        store.process(Received(Msg.ObjectUpdate, ObjectPackets.full(ObjectSpec(10, fullId = idA, position = Vec3.ZERO, text = ""))))
        assertEquals(listOf(10L), store.drainDirtyWaterObjects().map { it.localId })

        // KillObject removes from dirty queue and records killed fullId.
        store.process(Received(Msg.ObjectUpdate, ObjectPackets.full(ObjectSpec(11, fullId = idB, position = Vec3.ZERO, text = marker))))
        store.process(Received(Msg.KillObject, ObjectPackets.kill(listOf(11L))))
        assertTrue(store.drainDirtyWaterObjects().isEmpty())
        assertEquals(setOf(idB), store.drainKilledFullIds())
    }
}
