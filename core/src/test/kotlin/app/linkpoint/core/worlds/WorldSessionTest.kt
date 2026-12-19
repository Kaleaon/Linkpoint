package app.linkpoint.core.worlds

import app.linkpoint.core.login.DestinationKind
import app.linkpoint.core.login.Grid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

class WorldSessionTest {

    private fun session(seed: Long = 42L) = LocalWorldSession(PlanetParams(seed = seed), "Tester")

    @Test fun generationIsDeterministicPerSeed() {
        val a = session(42L)
        val b = session(42L)
        val c = session(43L)
        val dirs = listOf(Vec3d.Y, Vec3d.X, Vec3d(1.0, 2.0, 3.0), Vec3d(-0.5, 0.25, 0.75))
        for (d in dirs) assertEquals(a.heightAt(d), b.heightAt(d), 0.0)
        assertTrue(dirs.any { abs(a.heightAt(it) - c.heightAt(it)) > 1e-6 })
    }

    @Test fun spawnStandsOnSurface() {
        val s = session()
        val st = s.state
        val groundR = s.params.radius + s.heightAt(st.position.normalized(Vec3d.Y))
        assertEquals(groundR, st.position.length(), 1e-9)
        assertTrue(st.grounded)
    }

    @Test fun walkingOverPoleDoesNotFlip() {
        val s = session()
        // Face -Z from spawn (up +Y) and walk forward a full circumference:
        // passes over both poles. Orientation must stay finite, up must
        // track the surface normal, and heading must not snap 180 degrees
        // in a single tick (the pole-flip failure mode).
        var prevForward = s.state.forward
        var maxHeadingStep = 0.0
        val dt = 1.0 / 30.0
        val steps = (2.0 * Math.PI * s.params.radius / LocalWorldSession.WALK_SPEED / dt).toInt() + 60
        repeat(steps) {
            val st = s.tick(MoveInput(forward = 1.0), dt)
            assertTrue(st.position.length().isFinite())
            assertTrue("lost ground contact while walking", st.grounded)
            val groundR = s.params.radius + s.heightAt(st.position.normalized(Vec3d.Y))
            assertEquals(groundR, st.position.length(), 1e-9)
            val upDot = st.orientation.rotate(Vec3d.Y).dot(st.up)
            assertTrue("up drifted from surface normal: $upDot", upDot > 0.999)
            val step = kotlin.math.acos(st.forward.dot(prevForward).coerceIn(-1.0, 1.0))
            if (step > maxHeadingStep) maxHeadingStep = step
            prevForward = st.forward
        }
        assertTrue("heading snapped $maxHeadingStep rad in one tick", maxHeadingStep < 0.2)
        // Roughly back near spawn after a full loop (terrain slope aside).
        val spawn = session().state.position
        assertTrue("did not complete the loop", s.state.position.minus(spawn).length() < 12.0)
    }

    @Test fun walkingAt60And120FpsStaysGroundedAcrossSlopes() {
        for (fps in listOf(60, 120)) {
            val s = session()
            val dt = 1.0 / fps
            var prevHeight = s.heightAt(s.state.position.normalized(Vec3d.Y))
            var sawUphill = false
            var sawDownhill = false
            repeat(fps * 15) { step ->
                val st = s.tick(MoveInput(forward = 1.0), dt)
                val groundR = s.params.radius + s.heightAt(st.position.normalized(Vec3d.Y))
                assertTrue("lost ground at $fps FPS step $step", st.grounded)
                assertEquals(0.0, st.radialVelocity, 0.0)
                assertEquals(groundR, st.position.length(), 1e-9)
                val h = s.heightAt(st.position.normalized(Vec3d.Y))
                if (h > prevHeight + 1e-4) sawUphill = true
                if (h < prevHeight - 1e-4) sawDownhill = true
                prevHeight = h
            }
            assertTrue("expected uphill terrain at $fps FPS", sawUphill)
            assertTrue("expected downhill terrain at $fps FPS", sawDownhill)
        }
    }

    @Test fun downhillJumpTapLeavesAndReturnsToGround() {
        val s = session()
        val dt = 1.0 / 120.0
        var prevHeight = s.heightAt(s.state.position.normalized(Vec3d.Y))
        var foundDownhill = false
        for (step in 0 until 120 * 15) {
            val st = s.tick(MoveInput(forward = 1.0), dt)
            val h = s.heightAt(st.position.normalized(Vec3d.Y))
            if (h < prevHeight - 1e-4) {
                foundDownhill = true
                break
            }
            prevHeight = h
        }
        assertTrue("expected a downhill slope", foundDownhill)

        val jumpState = s.tick(MoveInput(forward = 1.0, jump = true), dt)
        val jumpGroundR = s.params.radius + s.heightAt(jumpState.position.normalized(Vec3d.Y))
        assertFalse("downhill jump tap should leave ground", jumpState.grounded)
        assertTrue("downhill jump tap should have upward velocity", jumpState.radialVelocity > 0.0)
        assertTrue("downhill jump tap should rise above terrain", jumpState.position.length() > jumpGroundR)

        var landed = false
        for (step in 0 until 120 * 3) {
            val st = s.tick(MoveInput(forward = 1.0), dt)
            if (st.grounded) {
                landed = true
                assertEquals(0.0, st.radialVelocity, 0.0)
                break
            }
        }
        assertTrue("avatar should land after downhill jump", landed)
    }

    @Test fun uphillJumpTapStartsAboveTerrain() {
        val s = session()
        val dt = 1.0 / 120.0
        var prevHeight = s.heightAt(s.state.position.normalized(Vec3d.Y))
        var foundUphill = false
        for (step in 0 until 120 * 15) {
            val st = s.tick(MoveInput(forward = 1.0), dt)
            val h = s.heightAt(st.position.normalized(Vec3d.Y))
            if (h > prevHeight + 1e-4) {
                foundUphill = true
                break
            }
            prevHeight = h
        }
        assertTrue("expected an uphill slope", foundUphill)

        val jumpState = s.tick(MoveInput(forward = 1.0, jump = true), dt)
        val jumpGroundR = s.params.radius + s.heightAt(jumpState.position.normalized(Vec3d.Y))
        assertFalse("uphill jump tap should leave ground", jumpState.grounded)
        assertTrue("uphill jump tap should preserve upward velocity", jumpState.radialVelocity > 0.0)
        assertTrue("uphill jump tap should start above terrain", jumpState.position.length() > jumpGroundR)
    }

    @Test fun disablingFlightInMidAirFallsSmoothlyAndLands() {
        val s = session()
        val dt = 1.0 / 60.0
        repeat(30) {
            val st = s.tick(MoveInput(fly = true, jump = true), dt)
            assertFalse("flying avatar should not be grounded", st.grounded)
        }
        val hover = s.tick(MoveInput(fly = true), dt)
        assertFalse("hovering avatar should not be grounded", hover.grounded)
        assertEquals(0.0, hover.radialVelocity, 0.0)
        val peakAltitude = hover.position.length() - (s.params.radius + s.heightAt(hover.position.normalized(Vec3d.Y)))
        assertTrue("expected to gain altitude while flying: $peakAltitude", peakAltitude > 2.0)

        val firstFall = s.tick(MoveInput.NONE, dt)
        val firstFallAltitude = firstFall.position.length() - (s.params.radius + s.heightAt(firstFall.position.normalized(Vec3d.Y)))
        assertFalse("disabling fly in mid-air must not snap to ground", firstFall.grounded)
        assertTrue("avatar should still be high above terrain on first fall tick", firstFallAltitude > 1.5)
        assertTrue("gravity should accelerate avatar downward", firstFall.radialVelocity < 0.0)

        var fallTicks = 1
        while (!s.state.grounded && fallTicks < 60 * 5) {
            val _ = s.tick(MoveInput.NONE, dt)
            fallTicks++
        }
        assertTrue("avatar should eventually land after disabling flight", s.state.grounded)
        assertTrue("landing from altitude should take multiple ticks", fallTicks > 10)
        assertEquals(0.0, s.state.radialVelocity, 0.0)
        val landGroundR = s.params.radius + s.heightAt(s.state.position.normalized(Vec3d.Y))
        assertEquals(landGroundR, s.state.position.length(), 1e-9)
    }

    @Test fun flyingAlongTerrainNeverSetsGrounded() {
        val s = session()
        val dt = 1.0 / 60.0
        repeat(60 * 5) { step ->
            val st = s.tick(MoveInput(forward = 1.0, fly = true), dt)
            assertFalse("flying avatar should not become grounded at step $step", st.grounded)
            val groundR = s.params.radius + s.heightAt(st.position.normalized(Vec3d.Y))
            assertTrue("flying avatar should not clip underground", st.position.length() >= groundR - 1e-9)
        }
    }

    @Test fun jumpLeavesAndReturnsToGround() {
        val s = session()
        s.tick(MoveInput(jump = true), 1.0 / 30.0)
        var sawAirborne = false
        repeat(120) {
            val st = s.tick(MoveInput.NONE, 1.0 / 30.0)
            if (!st.grounded) sawAirborne = true
        }
        assertTrue(sawAirborne)
        assertTrue(s.state.grounded)
    }

    @Test fun angularRatesAreFrameRateIndependentAcross60HzAnd120Hz() {
        val session60 = session()
        val session120 = session()
        val input = MoveInput(yawRate = 1.8, pitchRate = 1.0)

        repeat(60) { session60.tick(input, 1.0 / 60.0) }
        repeat(120) { session120.tick(input, 1.0 / 120.0) }

        assertEquals(1.0, session60.state.camPitch, 1e-9)
        assertEquals(session60.state.camPitch, session120.state.camPitch, 1e-9)

        val headingDiff = kotlin.math.acos(
            session60.state.forward.dot(session120.state.forward).coerceIn(-1.0, 1.0),
        )
        assertEquals(0.0, headingDiff, 1e-6)
        // Verify turning actually occurred (1.8 rad around +Y from -Z).
        val spawnForward = session().state.forward
        val turnedAngle = kotlin.math.acos(
            session60.state.forward.dot(spawnForward).coerceIn(-1.0, 1.0),
        )
        assertEquals(1.8, turnedAngle, 1e-6)
    }

    @Test fun flyingAscendHoverAndDescend() {
        val s = session()
        val dt = 1.0 / 60.0
        val startRadius = s.state.position.length()

        // Ascend while flying.
        repeat(30) { s.tick(MoveInput(fly = true, jump = true), dt) }
        val peakRadius = s.state.position.length()
        assertTrue("expected flying ascend to increase altitude", peakRadius > startRadius + 2.0)

        // Hover with neither jump nor descend.
        repeat(15) { s.tick(MoveInput(fly = true), dt) }
        assertEquals(peakRadius, s.state.position.length(), 1e-9)

        // Simultaneous jump + descend cancels out (hovers).
        repeat(15) { s.tick(MoveInput(fly = true, jump = true, descend = true), dt) }
        assertEquals(peakRadius, s.state.position.length(), 1e-9)

        // Descend halfway back down.
        repeat(15) { s.tick(MoveInput(fly = true, descend = true), dt) }
        val midRadius = s.state.position.length()
        assertTrue("expected flying descend to lower altitude", midRadius < peakRadius - 1.0)
        assertTrue("expected avatar still above ground", midRadius > startRadius + 0.5)

        // Continue descending into ground: must clamp to surface without sinking underground.
        repeat(60) { s.tick(MoveInput(fly = true, descend = true), dt) }
        val groundR = s.params.radius + s.heightAt(s.state.position.normalized(Vec3d.Y))
        assertEquals(groundR, s.state.position.length(), 1e-9)
        assertFalse("flying avatar should remain ungrounded even at surface", s.state.grounded)
    }

    @Test fun yawAndPitchAreIndependentOfRefreshRate() {
        val input = MoveInput(yawRate = 1.8, pitchRate = 1.2)
        val ratesHz = listOf(30, 60, 90, 120, 144)
        val results = ratesHz.map { hz ->
            val s = session()
            val dt = 1.0 / hz
            repeat(hz) {
                val _ = s.tick(input, dt)
            }
            s.state
        }
        val baseline = results.first()
        val baselineYaw = atan2(-baseline.forward.x, -baseline.forward.z)
        assertEquals(1.8, baselineYaw, 1e-9)
        assertEquals(1.2, baseline.camPitch, 1e-9)
        for ((hz, st) in ratesHz.zip(results)) {
            val yaw = atan2(-st.forward.x, -st.forward.z)
            assertEquals("yaw mismatch at $hz Hz", baselineYaw, yaw, 1e-9)
            assertEquals("pitch mismatch at $hz Hz", baseline.camPitch, st.camPitch, 1e-9)
            assertEquals("forward.x mismatch at $hz Hz", baseline.forward.x, st.forward.x, 1e-9)
            assertEquals("forward.y mismatch at $hz Hz", baseline.forward.y, st.forward.y, 1e-9)
            assertEquals("forward.z mismatch at $hz Hz", baseline.forward.z, st.forward.z, 1e-9)
        }
    }

    @Test fun camPitchClampsToPlusMinus1Point4Radians() {
        val s = session()
        val dt = 1.0 / 60.0
        repeat(120) {
            val _ = s.tick(MoveInput(pitchRate = 1.2), dt)
        }
        assertEquals(1.4, s.state.camPitch, 1e-12)

        repeat(180) {
            val _ = s.tick(MoveInput(pitchRate = -1.2), dt)
        }
        assertEquals(-1.4, s.state.camPitch, 1e-12)
    }

    @Test fun zeroAndNonFiniteAndTinyDtPreserveValidOrientation() {
        val s = session()
        val initial = s.state
        val input = MoveInput(yawRate = 1.8, pitchRate = 1.2)

        // Zero, negative, and non-finite dt must be no-ops.
        for (badDt in listOf(0.0, -0.05, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            val st = s.tick(input, badDt)
            assertEquals(initial, st)
        }

        // Very small dt must not denormalize orientation.
        repeat(100) {
            val st = s.tick(input, 1e-12)
            val o = st.orientation
            val norm = sqrt(o.x * o.x + o.y * o.y + o.z * o.z + o.w * o.w)
            assertTrue("orientation became non-finite", norm.isFinite())
            assertEquals("orientation drifted from unit length", 1.0, norm, 1e-12)
        }

        // Large dt hitch is clamped to 0.1 s.
        val hitchSession = session()
        val hitchState = hitchSession.tick(input, 0.5)
        assertEquals(1.2 * 0.1, hitchState.camPitch, 1e-12)
        val hitchYaw = atan2(-hitchState.forward.x, -hitchState.forward.z)
        assertEquals(1.8 * 0.1, hitchYaw, 1e-9)
    }

    @Test fun flyAscentHoverAndTerrainClampedDescent() {
        val s = session()
        val dt = 1.0 / 30.0
        val startR = s.state.position.length()

        // Ascend while flying.
        repeat(30) {
            val st = s.tick(MoveInput(fly = true, jump = true), dt)
            assertFalse(st.grounded)
            assertEquals(LocalWorldSession.FLY_SPEED * 0.6, st.radialVelocity, 1e-9)
        }
        val peakR = s.state.position.length()
        assertTrue("expected altitude gain while flying", peakR > startR + 5.0)

        // Hover when neither jump nor descend is active.
        repeat(15) {
            val st = s.tick(MoveInput(fly = true), dt)
            assertFalse(st.grounded)
            assertEquals(0.0, st.radialVelocity, 1e-9)
            assertEquals(peakR, st.position.length(), 1e-9)
        }

        // Descend smoothly and clamp at terrain surface.
        val firstDescent = s.tick(MoveInput(fly = true, descend = true), dt)
        assertFalse(firstDescent.grounded)
        assertEquals(-LocalWorldSession.FLY_SPEED * 0.6, firstDescent.radialVelocity, 1e-9)
        assertTrue(firstDescent.position.length() < peakR)

        repeat(60) {
            s.tick(MoveInput(fly = true, descend = true), dt)
        }
        val landed = s.state
        val groundR = s.params.radius + s.heightAt(landed.position.normalized(Vec3d.Y))
        assertFalse(landed.grounded)
        assertEquals(0.0, landed.radialVelocity, 1e-9)
        assertEquals(groundR, landed.position.length(), 1e-9)

        // Lifting off again after terrain-clamped descent works cleanly.
        val liftoff = s.tick(MoveInput(fly = true, jump = true), dt)
        assertFalse(liftoff.grounded)
        assertEquals(LocalWorldSession.FLY_SPEED * 0.6, liftoff.radialVelocity, 1e-9)
        assertTrue(liftoff.position.length() > groundR)
    }

    @Test fun flyJumpAndDescendCancelToHover() {
        val s = session()
        val dt = 1.0 / 30.0
        repeat(15) {
            s.tick(MoveInput(fly = true, jump = true), dt)
        }
        val hoverR = s.state.position.length()
        repeat(15) {
            val st = s.tick(MoveInput(fly = true, jump = true, descend = true), dt)
            assertFalse(st.grounded)
            assertEquals(0.0, st.radialVelocity, 1e-9)
            assertEquals(hoverR, st.position.length(), 1e-9)
        }
    }

    @Test fun groundedDescendIsNoOp() {
        val s = session()
        val dt = 1.0 / 30.0
        val initialPos = s.state.position
        repeat(30) {
            val st = s.tick(MoveInput(descend = true), dt)
            assertTrue(st.grounded)
            assertEquals(0.0, st.radialVelocity, 1e-9)
            assertEquals(initialPos.length(), st.position.length(), 1e-9)
        }
    }

    @Test fun cameraPoseIsBehindAndAbove() {
        val s = session()
        val (camPos, _) = s.cameraPose()
        val st = s.state
        val behind = camPos.minus(st.position).dot(st.forward)
        assertTrue("camera not behind avatar: $behind", behind < 0.0)
        assertTrue(camPos.length() > st.position.length())
    }

    @Test fun planetMeshMatchesHeightFunctionAndFacesOutward() {
        val s = session()
        val mesh = PlanetMesh.generate(s, resolution = 16)
        assertEquals(6 * 17 * 17, mesh.vertexCount)
        for (v in 0 until mesh.vertexCount step 97) {
            val p = Vec3d(
                mesh.positions[v * 3].toDouble(),
                mesh.positions[v * 3 + 1].toDouble(),
                mesh.positions[v * 3 + 2].toDouble(),
            )
            val expected = s.params.radius + s.heightAt(p.normalized(Vec3d.Y))
            assertEquals(expected, p.length(), 1e-3)
        }
        // First triangle of each face must wind outward (normal . centroid > 0).
        for (f in 0 until 6) {
            val i0 = mesh.indices[f * 16 * 16 * 6]
            val i1 = mesh.indices[f * 16 * 16 * 6 + 1]
            val i2 = mesh.indices[f * 16 * 16 * 6 + 2]
            fun vert(i: Int) = Vec3d(
                mesh.positions[i * 3].toDouble(),
                mesh.positions[i * 3 + 1].toDouble(),
                mesh.positions[i * 3 + 2].toDouble(),
            )
            val a = vert(i0)
            val b = vert(i1)
            val c = vert(i2)
            val n = b.minus(a).cross(c.minus(a))
            val centroid = a.plus(b).plus(c)
            assertTrue("face $f winds inward", n.dot(centroid) > 0.0)
        }
    }

    @Test fun storedCustomGridsDecodeIdenticallyWithoutKindField() {
        // Pre-Worlds stored JSON: no kind/worldSeed/worldTicket fields.
        val legacy = """[{"key":"mygrid","label":"My Grid","loginUrl":"http://login.example.org/","splashUrl":"","destinationsUrl":"","gridInfoUrl":"","statusApiUrl":"","termsUrl":""}]"""
        val decoded = Grid.decodeCustomList(legacy)
        assertEquals(1, decoded.size)
        assertEquals(DestinationKind.LINDEN_GRID, decoded[0].kind)
        assertEquals("mygrid", decoded[0].key)
        assertEquals("http://login.example.org/", decoded[0].loginUrl)
        assertEquals(0L, decoded[0].worldSeed)
        assertEquals("", decoded[0].worldTicket)
    }

    @Test fun storedWorldDestinationDecodesAndRoundTrips() {
        val world = Grid(
            key = "world:home",
            label = "Home Planet",
            loginUrl = "",
            kind = DestinationKind.LINKPOINT_WORLD,
            worldTicket = "ticket-abc",
            worldSeed = 7L,
        )
        val encoded = Grid.encodeCustomList(listOf(world, Grid.AGNI))
        val decoded = Grid.decodeCustomList(encoded)
        assertEquals(1, decoded.size) // preset filtered out
        assertEquals(world, decoded[0])
        // Non-namespaced world keys and preset keys are rejected.
        val bad = """[{"key":"home","label":"X","loginUrl":"","kind":"LINKPOINT_WORLD","worldSeed":1}]"""
        assertTrue(Grid.decodeCustomList(bad).isEmpty())
        assertEquals(DestinationKind.LINKPOINT_WORLD, Grid.MY_WORLD.kind)
        assertEquals(Grid.MY_WORLD, Grid.byKey(Grid.MY_WORLD.key))
    }
}
