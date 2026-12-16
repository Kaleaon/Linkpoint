package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.scene.FlexibleParams
import app.linkpoint.core.scene.LightImageParams
import app.linkpoint.core.scene.LightParams
import app.linkpoint.core.scene.ObjectChange
import app.linkpoint.core.scene.ObjectPhysicsData
import app.linkpoint.core.scene.PARAMS_LIGHT
import app.linkpoint.core.scene.PARAMS_LIGHT_IMAGE
import app.linkpoint.core.scene.SimObject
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

class BuildStudioFeaturesProtocolTest {

    @Test
    fun flexibleParamsEncodeRoundTripsAcrossEdgeValues() {
        val samples = listOf(
            FlexibleParams(softness = 0, gravity = -10f, drag = 0f, wind = 0f, tension = 0f, force = Vec3(-10f, -5.5f, 0f)),
            FlexibleParams(softness = 1, gravity = 0.3f, drag = 2.0f, wind = 3.5f, tension = 1.0f, force = Vec3(0.25f, -0.75f, 1.5f)),
            FlexibleParams(softness = 2, gravity = 5.4f, drag = 7.8f, wind = 10.0f, tension = 6.2f, force = Vec3(10f, 10f, -10f)),
            FlexibleParams(softness = 3, gravity = 10f, drag = 10f, wind = 10f, tension = 10f, force = Vec3(0f, 0f, 0f)),
        )
        for (sample in samples) {
            val encoded = sample.encode()
            assertEquals(16, encoded.size)
            val decoded = FlexibleParams.parse(encoded)
            assertNotNull(decoded)
            assertEquals(sample.softness, decoded!!.softness)
            assertEquals(sample.gravity, decoded.gravity, 0.05f)
            assertEquals(sample.drag, decoded.drag, 0.05f)
            assertEquals(sample.wind, decoded.wind, 0.05f)
            assertEquals(sample.tension, decoded.tension, 0.05f)
            assertEquals(sample.force.x, decoded.force.x, 1e-5f)
            assertEquals(sample.force.y, decoded.force.y, 1e-5f)
            assertEquals(sample.force.z, decoded.force.z, 1e-5f)
        }
    }

    @Test
    fun objectFlagUpdateEncodesZeroOrOneExtraPhysicsBlock() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()

        val withoutExtra = Messages.objectFlagUpdate(
            agentId = agentId,
            sessionId = sessionId,
            localId = 101L,
            usePhysics = true,
            isTemporary = false,
            isPhantom = true,
            castShadows = false,
        )
        assertEquals(Msg.ObjectFlagUpdate, withoutExtra.id)
        val r0 = WireReader(withoutExtra.body)
        assertEquals(agentId, r0.uuid())
        assertEquals(sessionId, r0.uuid())
        assertEquals(101L, r0.u32())
        assertTrue(r0.bool())
        assertFalse(r0.bool())
        assertTrue(r0.bool())
        assertFalse(r0.bool())
        assertEquals(0, r0.u8())

        val physics = ObjectPhysicsData(
            physicsShapeType = ObjectPhysicsData.PHYSICS_SHAPE_CONVEX_HULL,
            density = 1250f,
            friction = 0.8f,
            restitution = 0.25f,
            gravityMultiplier = 1.5f,
        )
        val withExtra = Messages.objectFlagUpdate(
            agentId = agentId,
            sessionId = sessionId,
            localId = 202L,
            usePhysics = false,
            isTemporary = true,
            isPhantom = false,
            castShadows = true,
            extraPhysics = physics,
        )
        assertEquals(Msg.ObjectFlagUpdate, withExtra.id)
        val r1 = WireReader(withExtra.body)
        assertEquals(agentId, r1.uuid())
        assertEquals(sessionId, r1.uuid())
        assertEquals(202L, r1.u32())
        assertFalse(r1.bool())
        assertTrue(r1.bool())
        assertFalse(r1.bool())
        assertTrue(r1.bool())
        assertEquals(1, r1.u8())
        assertEquals(ObjectPhysicsData.PHYSICS_SHAPE_CONVEX_HULL, r1.u8())
        assertEquals(1250f, r1.f32(), 1e-4f)
        assertEquals(0.8f, r1.f32(), 1e-4f)
        assertEquals(0.25f, r1.f32(), 1e-4f)
        assertEquals(1.5f, r1.f32(), 1e-4f)
    }

    @Test
    fun capsWantedIncludesGetObjectPhysicsDataAndParserHandlesLlsdResponse() {
        assertTrue("Caps.WANTED must request GetObjectPhysicsData", "GetObjectPhysicsData" in Caps.WANTED)

        val objId = UUID.randomUUID()
        val llsd = mapOf(
            objId.toString() to mapOf(
                "PhysicsShapeType" to ObjectPhysicsData.PHYSICS_SHAPE_NONE,
                "Density" to 850.0,
                "Friction" to 0.4,
                "Restitution" to 0.7,
                "GravityMultiplier" to 0.5,
            ),
        )
        val parsed = ObjectPhysicsData.parseFromLlsdResponse(llsd, objId)
        assertNotNull(parsed)
        assertEquals(ObjectPhysicsData.PHYSICS_SHAPE_NONE, parsed!!.physicsShapeType)
        assertEquals(850f, parsed.density, 1e-4f)
        assertEquals(0.4f, parsed.friction, 1e-4f)
        assertEquals(0.7f, parsed.restitution, 1e-4f)
        assertEquals(0.5f, parsed.gravityMultiplier, 1e-4f)
    }

    private fun loginResult(sim: FakeSim, seedCap: String = "") = app.linkpoint.core.login.LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedCap,
        firstName = "Builder",
        lastName = "One",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun viewerSessionEmitsExtraParamsAndExtraPhysicsAndUpdatesSceneOptimistically() = runBlocking {
        val objId = UUID.randomUUID()
        val localId = 5L
        val physicsCapUrl = "http://127.0.0.1:9199/cap/GetObjectPhysicsData"
        val seedCapUrl = "http://127.0.0.1:9199/cap/seed"
        val postedUrls = java.util.concurrent.CopyOnWriteArrayList<String>()
        val fakeHttp = FakeHttp { url, _ ->
            postedUrls += url
            when (url) {
                seedCapUrl -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("GetObjectPhysicsData" to physicsCapUrl)).toByteArray(Charsets.UTF_8),
                )

                physicsCapUrl -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            objId.toString() to mapOf(
                                "PhysicsShapeType" to ObjectPhysicsData.PHYSICS_SHAPE_CONVEX_HULL,
                                "Density" to 900.0,
                                "Friction" to 0.65,
                                "Restitution" to 0.35,
                                "GravityMultiplier" to 1.25,
                            ),
                        ),
                    ).toByteArray(Charsets.UTF_8),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        FakeSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(fakeHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, seedCap = seedCapUrl))
                val _ = session.scene.awaitObject(localId)
                session.scene.updateObjectLocal(localId) {
                    it.copy(
                        fullId = objId,
                        updateFlags = 0x00000001L or 0x00000400L or 0x00800000L, // Physical + Phantom + Shadows
                    )
                }

                // Wait for seed capability fetch to populate GetObjectPhysicsData
                session.capabilities.awaitStateValue(what = "GetObjectPhysicsData capability") { caps ->
                    caps["GetObjectPhysicsData"]
                }

                // 0. Fetch physics data via GetObjectPhysicsData capability
                val fetched = session.requestObjectPhysicsData(objId)
                assertNotNull(fetched)
                assertEquals(ObjectPhysicsData.PHYSICS_SHAPE_CONVEX_HULL, fetched!!.physicsShapeType)
                assertEquals(900f, fetched.density, 1e-4f)
                assertEquals(fetched, session.scene.get(localId)?.physicsData)
                assertTrue(physicsCapUrl in postedUrls)

                // 1. Enable Point Light
                val light = LightParams(
                    colorR = 1f,
                    colorG = 0.8f,
                    colorB = 0.4f,
                    intensity = 0.9f,
                    radius = 12f,
                    falloff = 1.2f,
                    cutoff = 45f,
                )
                session.updateObjectLight(localId, light)
                assertEquals(light, session.scene.get(localId)?.light)

                // 2. Enable Light Projector
                val projectorTex = UUID.randomUUID()
                val lightImage = LightImageParams(texture = projectorTex, fov = 1.2f, focus = 2.5f, ambiance = 0.3f)
                session.updateObjectLightImage(localId, lightImage)
                assertEquals(lightImage, session.scene.get(localId)?.lightImage)

                // 3. Enable Flexible Path
                val flexible = FlexibleParams(
                    softness = 3,
                    gravity = 1.5f,
                    drag = 3.0f,
                    wind = 4.5f,
                    tension = 2.0f,
                    force = Vec3(0.5f, -0.5f, 1.0f),
                )
                session.updateObjectFlexible(localId, flexible)
                assertTrue(session.scene.get(localId)?.hasFlexible == true)
                assertEquals(flexible, session.scene.get(localId)?.flexible)

                // 4. Clear Point Light
                session.updateObjectLight(localId, null)
                assertNull(session.scene.get(localId)?.light)

                // 5. Update Physics preserving existing flags
                val physics = ObjectPhysicsData(
                    physicsShapeType = ObjectPhysicsData.PHYSICS_SHAPE_NONE,
                    density = 500f,
                    friction = 0.4f,
                    restitution = 0.2f,
                    gravityMultiplier = 0.8f,
                )
                session.updateObjectPhysics(localId, physics)
                assertEquals(physics, session.scene.get(localId)?.physicsData)

                // Wait for packets to arrive at FakeSim
                val extraPackets = sim.activityVersion.awaitStateValue(what = "4 ObjectExtraParams packets") {
                    sim.packets.filter { it.first == Msg.ObjectExtraParams }.takeIf { it.size >= 4 }
                }

                // Verify first ObjectExtraParams packet (PARAMS_LIGHT enable)
                val lr = WireReader(extraPackets[0].second)
                lr.uuid()
                lr.uuid()
                assertEquals(1, lr.u8())
                assertEquals(localId, lr.u32())
                assertEquals(PARAMS_LIGHT, lr.u16())
                assertTrue(lr.bool())
                assertEquals(16L, lr.u32())
                assertArrayEquals(light.encode(), lr.bin1())

                // Verify second ObjectExtraParams packet (PARAMS_LIGHT_IMAGE enable)
                val ir = WireReader(extraPackets[1].second)
                ir.uuid()
                ir.uuid()
                assertEquals(1, ir.u8())
                assertEquals(localId, ir.u32())
                assertEquals(PARAMS_LIGHT_IMAGE, ir.u16())
                assertTrue(ir.bool())
                assertEquals(28L, ir.u32())
                assertArrayEquals(lightImage.encode(), ir.bin1())

                // Verify third ObjectExtraParams packet (PARAMS_FLEXIBLE enable)
                val fr = WireReader(extraPackets[2].second)
                fr.uuid()
                fr.uuid()
                assertEquals(1, fr.u8())
                assertEquals(localId, fr.u32())
                assertEquals(FlexibleParams.EXTRA_PARAM_FLEXIBLE, fr.u16())
                assertTrue(fr.bool())
                assertEquals(16L, fr.u32())
                assertArrayEquals(flexible.encode(), fr.bin1())

                // Verify fourth ObjectExtraParams packet (PARAMS_LIGHT disable)
                val dr = WireReader(extraPackets[3].second)
                dr.uuid()
                dr.uuid()
                assertEquals(1, dr.u8())
                assertEquals(localId, dr.u32())
                assertEquals(PARAMS_LIGHT, dr.u16())
                assertFalse(dr.bool())
                assertEquals(0L, dr.u32())
                assertEquals(0, dr.bin1().size)

                // Verify ObjectFlagUpdate packet preserves Physical/Phantom/Shadows and sends ExtraPhysics
                val flagPkt = sim.activityVersion.awaitStateValue(what = "ObjectFlagUpdate packet") {
                    sim.packets.firstOrNull { it.first == Msg.ObjectFlagUpdate }
                }
                val pr = WireReader(flagPkt.second)
                pr.uuid()
                pr.uuid()
                assertEquals(localId, pr.u32())
                assertTrue("Physical flag must be preserved", pr.bool())
                assertFalse("Temporary flag must be preserved", pr.bool())
                assertTrue("Phantom flag must be preserved", pr.bool())
                assertTrue("Shadows flag must be preserved", pr.bool())
                assertEquals(1, pr.u8())
                assertEquals(ObjectPhysicsData.PHYSICS_SHAPE_NONE, pr.u8())
                assertEquals(500f, pr.f32(), 1e-4f)
                assertEquals(0.4f, pr.f32(), 1e-4f)
                assertEquals(0.2f, pr.f32(), 1e-4f)
                assertEquals(0.8f, pr.f32(), 1e-4f)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun requestObjectPhysicsDataFallsBackGracefullyWithoutCapability() = runBlocking {
        FakeSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val emptyHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = ViewerSession(emptyHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim))
                assertNull(session.requestObjectPhysicsData(UUID.randomUUID()))
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }
}
