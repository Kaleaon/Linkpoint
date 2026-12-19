package app.linkpoint.core

import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.scene.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/**
 * The whole viewer stack against a fake grid over real sockets: XML-RPC login, UDP circuit,
 * region handshake, terrain, objects, capabilities, texture / mesh / sculpt downloads and decoding.
 */
class MockGridTest {
    @Test fun fullSessionAgainstTheMockGrid() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val result = LoginClient.login(http, LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "t"))
            assertEquals(grid.agent.toString(), result.agentId)

            val s = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(result)
            assertEquals(ConnectionState.CONNECTED, s.state.value)

            // Region, balance, chat, friends.
            val region = s.region.awaitStateValue(what = "region") { it?.takeIf { r -> r.name == "Mock Isle" && r.terrain != null } }
            assertEquals(1000, region.gridX)
            assertEquals(1001, region.gridY)
            assertEquals(20f, region.waterHeight!!, 0f)
            val _ = s.balance.awaitStateValue(what = "balance") { it }.also { assertEquals(1234, it) }
            val _ = s.chat.awaitStateValue(what = "welcome chat") { it.firstOrNull { m -> m.kind == ChatKind.LOCAL && m.text.startsWith("Welcome") } }
            val _ = s.friends.awaitStateValue(what = "friend name") { it.firstOrNull { f -> f.name == "Friendly Pal" && f.online == true } }

            // Terrain arrives in full and matches the generating function.
            val _ = s.terrainVersion.awaitState(what = "terrain") { s.heightmap.isComplete }
            for ((x, y) in listOf(20 to 30, 128 to 128, 200 to 77, 255 to 255)) {
                val expected = MockGrid.height(x.toFloat(), y.toFloat())
                val actual = s.heightmap.at(x.toFloat(), y.toFloat())!!
                assertEquals("height at $x,$y", expected, actual, 1.0f)
            }

            // Objects: all spawned, the id-only one was requested, the orbiter moves.
            val _ = s.scene.awaitSceneValue(what = "objects") { if (it.size >= 14) true else null }
            val first = s.scene.awaitObject(20).position
            val moved = grid.awaitState(what = "orbiter to move") { s.scene.get(20)?.position?.takeIf { p -> p != first } }
            assertTrue(first.x != moved.x || first.y != moved.y)
            assertNotNull(s.scene.get(1)!!.textures)
            assertEquals(0.9f, s.scene.get(1)!!.textures!!.face(0).color[0], 0.01f)
            assertEquals(MockGrid.TEX_CHECKER, s.scene.get(2)!!.textures!!.default.textureId)
            assertEquals(SculptKind.MESH, s.scene.get(6)!!.sculpt!!.kind)
            assertEquals(SculptKind.SCULPT, s.scene.get(7)!!.sculpt!!.kind)
            assertNotNull(s.scene.get(8)!!.particles)
            assertEquals(2, s.scene.snapshot().count { it.isAvatar })
            assertEquals("Mock sign", s.scene.get(30)!!.text)
            // The child of a linkset follows its root.
            val child = s.scene.get(10)!!
            val wt = s.scene.worldTransform(child)!!.first
            assertEquals(s.scene.get(9)!!.position.z + 1.6f, wt.z, 0.01f)
            assertTrue("the simulator was asked nothing it could not answer", grid.packetsReceived.contains(app.linkpoint.core.net.Msg.RequestMultipleObjects))

            // Every shape builds finite geometry.
            for (o in s.scene.snapshot().filter { !it.isAvatar && it.sculpt == null }) {
                val mesh = PrimVolume.build(o.params)
                assertTrue("object ${o.localId} has geometry", mesh.faces.isNotEmpty())
                assertTrue(mesh.faces.all { f -> f.positions.all { it.isFinite() } })
            }

            // Capabilities, then textures, a mesh and a sculpt map through the real fetchers.
            val caps = s.capabilities.awaitStateValue(what = "capabilities") { it.takeIf { c -> "GetTexture" in c && "GetMesh2" in c } }
            val fetcherScope = CoroutineScope(SupervisorJob(scope.coroutineContext[Job]) + Dispatchers.Default)
            val textures = TextureFetcher(http, fetcherScope, { caps["GetTexture"] })
            val _ = textures.request(MockGrid.TEX_CHECKER)
            for (id in MockGrid.TERRAIN_DETAIL) {
                val _ = textures.request(id)
            }
            fetcherScope.awaitIdle(what = "checker and terrain textures")
            val checker = textures.peek(MockGrid.TEX_CHECKER)!!
            assertEquals(128, checker.width)
            assertEquals(8, checker.levels.size) // 128 .. 1
            // Once uploaded, the CPU copy can be released; asking again fetches it again.
            textures.release(MockGrid.TEX_CHECKER)
            assertNull(textures.peek(MockGrid.TEX_CHECKER))
            val _ = textures.request(MockGrid.TEX_CHECKER)
            fetcherScope.awaitIdle(what = "re-fetch after release")
            assertNotNull(textures.peek(MockGrid.TEX_CHECKER))
            assertTrue(MockGrid.TERRAIN_DETAIL.all { textures.peek(it) != null })

            val meshes = MeshFetcher(http, fetcherScope, { caps["GetMesh2"] })
            val _ = meshes.request(MockGrid.MESH_PYRAMID)
            fetcherScope.awaitIdle(what = "mesh")
            val mesh = meshes.peek(MockGrid.MESH_PYRAMID)!!
            assertEquals(1, mesh.faces.size)
            assertEquals(18, mesh.faces[0].indices.size)

            val sculpts = SculptFetcher(http, fetcherScope, { caps["GetTexture"] })
            val _ = sculpts.request(MockGrid.TEX_SCULPT)
            fetcherScope.awaitIdle(what = "sculpt map")
            val image = sculpts.peek(MockGrid.TEX_SCULPT)!!
            val face = Sculpt.build(image, 1)
            assertEquals(32 * 32, face.vertexCount)

            // Chat out and in.
            s.sendChat("hello mock")
            val _ = s.chat.awaitStateValue(what = "echo") { it.firstOrNull { m -> m.text == "you said: hello mock" } }
            assertTrue(grid.chatReceived.contains("hello mock"))

            // Event-queue events: groups and parcel.
            val groups = s.groups.awaitStateValue(what = "groups") { it.takeIf { g -> g.size == 2 } }
            assertEquals(listOf("Alpha Club", "Mock Builders"), groups.map { it.name })
            val parcel = s.parcel.awaitStateValue(what = "parcel") { it }
            assertEquals("Mock Parcel", parcel.name)
            assertEquals(4096, parcel.areaSqm)
            assertEquals(468, parcel.maxPrims)
            assertEquals(grid.agent, parcel.ownerId)

            // Environment: the grid's day cycle replaces the estimated sky.
            val env = s.environment.awaitStateValue(what = "region environment") { it.takeIf { e -> !e.estimated } }
            val sample = env.sample(1000.0)
            assertFalse(sample.estimated)
            assertTrue(sample.state.sunUp)
            assertEquals(0.05, sample.water.fogColor[0], 1e-9)

            // Inventory: skeleton from login, contents fetched on demand.
            val inv = s.inventory.value
            assertEquals(MockGrid.INV_ROOT, inv.rootId)
            assertEquals(5, inv.folders.size)
            assertEquals(listOf("Calling Cards", "Notecards", "Objects", "Textures"), inv.children(MockGrid.INV_ROOT).map { it.name })
            s.fetchInventoryFolder(MockGrid.INV_TEXTURES)
            val items = s.inventory.value.items[MockGrid.INV_TEXTURES]!!
            assertEquals(listOf("Checker board", "Grass"), items.map { it.name })
            assertEquals(0, items[0].assetType)
            assertTrue(MockGrid.INV_TEXTURES in s.inventory.value.loaded)

            // Profile.
            val profile = s.requestProfile(grid.agent)!!
            assertTrue(profile.about.contains("mock regions"))
            assertEquals("2009-03-04", profile.bornOn)

            // Offers: a teleport lure and a friendship offer, answered.
            s.sendChat("give offers")
            val offers = s.offers.awaitStateValue(what = "offers") { it.takeIf { o -> o.size == 2 } }
            val lure = offers.filterIsInstance<app.linkpoint.core.model.PendingOffer.Lure>().single()
            val friend = offers.filterIsInstance<app.linkpoint.core.model.PendingOffer.Friend>().single()
            assertEquals(MockGrid.LURE_ID, lure.id)
            assertEquals("Visiting Avatar", lure.fromName)
            s.acceptOffer(lure)
            s.declineOffer(friend)
            val _ = grid.awaitState(what = "lure acceptance reaching the grid") { it.lureAccepted.firstOrNull() }.also { assertEquals(MockGrid.LURE_ID, it) }
            val _ = grid.awaitState(what = "friend decline reaching the grid") { it.friendshipDeclined.firstOrNull() }.also { assertEquals(MockGrid.FRIEND_OFFER_ID, it) }
            assertTrue(s.offers.value.isEmpty())

            s.logout()
            assertEquals(ConnectionState.DISCONNECTED, s.state.value)
            scope.cancel()
        }
    }
}
