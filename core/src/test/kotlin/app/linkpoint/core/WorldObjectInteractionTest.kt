package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.AgentControl
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.scene.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/**
 * End-to-end verification of 3D ray-picking, ObjectProperties metadata resolution, ObjectGrab /
 * ObjectDeGrab with face index + UV/ST coordinates, AgentRequestSit / AgentSit, and Stand recovery
 * against [MockGrid] over real UDP sockets.
 */
class WorldObjectInteractionTest {

    @Test
    fun pickTouchSitAndStandRoundTripAgainstMockGrid() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "pick-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                val _ = session.scene.awaitSceneValue(what = "scene objects") { if (it.size >= 14) true else null }
                val caps = session.capabilities.awaitStateValue(what = "mesh capability") {
                    it.takeIf { c -> "GetMesh2" in c }
                }
                val fetcherScope = CoroutineScope(SupervisorJob(scope.coroutineContext[Job]) + Dispatchers.Default)
                val meshes = MeshFetcher(http, fetcherScope, { caps["GetMesh2"] })
                val _ = meshes.request(MockGrid.MESH_PYRAMID)
                fetcherScope.awaitIdle(what = "pyramid mesh")
                val pyramidDecoded = meshes.peek(MockGrid.MESH_PYRAMID)!!

                val cpuProvider: (SimObject, Float) -> List<MeshFace>? = { obj, _ ->
                    when {
                        obj.isAvatar -> null
                        obj.sculpt?.kind == SculptKind.MESH -> meshes.peek(obj.sculpt.assetId)?.faces
                        else -> WorldPicker.primFaces(obj.params)
                    }
                }
                assertTrue(pyramidDecoded.faces.isNotEmpty())

                // 1. Ray-pick Object #2 (Checker Pillar, repeatU=2, repeatV=2) and trigger Touch.
                val pillar = session.scene.awaitObject(2L)
                val pillarPos = session.scene.worldTransform(pillar)!!.first
                val eye = pillarPos + Vec3(-4f, 0.25f, 0.35f)
                val ray = WorldPicker.screenToRay(
                    normX = 0.5f,
                    normY = 0.5f,
                    eye = eye,
                    lookAt = pillarPos + Vec3(0f, 0.25f, 0.35f),
                    fovYDegrees = 60f,
                    aspect = 1.0f,
                )
                val hit = WorldPicker.pick(ray, session.scene, ignoreLocalId = 40L, geometryProvider = cpuProvider)
                assertNotNull("Ray aimed at Checker Pillar must hit", hit)
                assertEquals(2L, hit!!.obj.localId)
                assertTrue(hit.st.x in 0f..1f && hit.st.y in 0f..1f)
                assertTrue(hit.uv.x.isFinite() && hit.uv.y.isFinite())
                val expectedUv = HudLayout.stCoords(hit.st.x, hit.st.y, pillar.textures?.face(hit.faceIndex))
                assertEquals(expectedUv.x, hit.uv.x, 1e-5f)
                assertEquals(expectedUv.y, hit.uv.y, 1e-5f)
                assertEquals(1f, hit.normal.length(), 1e-4f)
                assertEquals(1f, hit.binormal.length(), 1e-4f)

                session.touchObject(hit.obj.localId, hit.faceIndex, hit.worldPoint, hit.uv, hit.st, hit.normal, hit.binormal)
                val touches = grid.awaitState(what = "ObjectGrab and ObjectDeGrab") {
                    it.touchesReceived.takeIf { t -> t.size >= 2 }
                }
                val grab = touches[0]
                val deGrab = touches[1]
                assertFalse(grab.isDeGrab)
                assertTrue(deGrab.isDeGrab)
                assertEquals(2L, grab.localId)
                assertEquals(2L, deGrab.localId)
                assertEquals(hit.faceIndex, grab.faceIndex)
                assertEquals(hit.faceIndex, deGrab.faceIndex)
                assertEquals(hit.uv.x, grab.uv.x, 1e-5f)
                assertEquals(hit.uv.y, grab.uv.y, 1e-5f)
                assertEquals(hit.st.x, grab.st.x, 1e-5f)
                assertEquals(hit.st.y, grab.st.y, 1e-5f)
                assertEquals(hit.st.x, deGrab.st.x, 1e-5f)
                assertEquals(hit.st.y, deGrab.st.y, 1e-5f)
                assertEquals(hit.normal.x, grab.normal.x, 1e-5f)
                assertEquals(hit.normal.y, grab.normal.y, 1e-5f)
                assertEquals(hit.normal.z, grab.normal.z, 1e-5f)
                assertEquals(hit.binormal.x, grab.binormal.x, 1e-5f)
                assertEquals(hit.binormal.y, grab.binormal.y, 1e-5f)
                assertEquals(hit.binormal.z, grab.binormal.z, 1e-5f)

                // 2. Mesh triangle hit accuracy on Object #6 (Pyramid Shrine).
                val pyramid = session.scene.awaitObject(6L)
                val pyrPos = session.scene.worldTransform(pyramid)!!.first
                val pyrHitRay = Ray3(origin = pyrPos + Vec3(-5f, 0f, -0.3f), dir = Vec3(1f, 0f, 0f))
                val pyrHit = WorldPicker.pick(pyrHitRay, session.scene, ignoreLocalId = 40L, geometryProvider = cpuProvider)
                assertNotNull(pyrHit)
                assertEquals(6L, pyrHit!!.obj.localId)

                // Ray through upper corner of #6's 3x3x3 bounding box (offset +1.35m Y, +1.35m Z) misses sloped mesh triangles.
                val pyrCornerRay = Ray3(origin = pyrPos + Vec3(-5f, 1.35f, 1.35f), dir = Vec3(1f, 0f, 0f))
                val pyrCornerHit = WorldPicker.pick(pyrCornerRay, session.scene, ignoreLocalId = 40L, geometryProvider = cpuProvider)
                assertNotEquals("Empty OBB corner of pyramid mesh must not hit #6", 6L, pyrCornerHit?.obj?.localId)

                // 3. ObjectProperties + owner name resolution for Object #1 (Mock Bench).
                val benchId = UUID(0x1234, 1L)
                session.requestObjectProperties(1L, benchId, force = true)
                val benchProps = session.objectProperties.awaitStateValue(what = "Mock Bench properties") {
                    it[benchId]
                }
                assertEquals("Mock Bench", benchProps.name)
                assertEquals("Sit Here", benchProps.sitName)
                assertEquals("Touch", benchProps.touchName)
                val ownerUuid = benchProps.ownerId
                assertNotNull(ownerUuid)
                val ownerName = session.knownNames.awaitStateValue(what = "owner name") {
                    it[ownerUuid]
                }
                assertEquals("Friendly Pal", ownerName)

                // 4. Sit on Object #1 -> sends AgentRequestSit, waits for AvatarSitResponse, sends AgentSit, and seats avatar once parented.
                assertFalse(session.isSeated.value)
                assertTrue(session.sitOn(benchId))
                // Simulate WorldScreen's 10 Hz idle movement loop ticking during sit handshake.
                session.setMovement(forward = 0, strafe = 0)

                grid.awaitCondition(what = "AgentRequestSit & AgentSit packets") {
                    Msg.AgentRequestSit in it.packetsReceived && Msg.AgentSit in it.packetsReceived
                }
                assertTrue(grid.sitRequestsReceived.any { it.first == benchId })
                val _ = session.scene.awaitSceneValue(what = "avatar parented to bench #1") {
                    it.get(40L)?.takeIf { o -> o.parentId == 1L }
                }
                val _ = session.isSeated.awaitState(what = "session marked seated after parenting") { it }
                assertTrue(session.isSeated.value)

                // 5. Stand up -> sends STAND_UP, unparents avatar, and restores standing movement.
                session.standUp()
                session.setMovement(forward = 1, strafe = 0)
                assertFalse("Stand must immediately clear seated state", session.isSeated.value)
                grid.awaitCondition(what = "stand up packet at simulator") {
                    it.standUpCount.get() >= 1
                }
                val _ = session.scene.awaitSceneValue(what = "avatar unparented on stand") {
                    it.get(40L)?.takeIf { o -> o.parentId == 0L }
                }
                session.setMovement(forward = 1, strafe = 0)
                grid.awaitCondition(what = "standing forward movement control flag") {
                    it.controlFlagsReceived.any { f -> (f and AgentControl.AT_POS) != 0L }
                }

                // 6. Nearby Objects list fallback helper (defaultTouchHit) sends valid touch coordinates.
                val beforeCount = grid.touchesReceived.size
                val listHit = WorldPicker.defaultTouchHit(pillar, pillarPos, distance = 5f)
                session.touchObject(pillar.localId, listHit.faceIndex, listHit.worldPoint, listHit.uv, listHit.st)
                grid.awaitCondition(what = "list fallback touch packets") {
                    it.touchesReceived.size >= beforeCount + 2
                }

                session.logout()
                assertFalse("sitOn must return false instead of throwing when disconnected", session.sitOn(benchId))
                assertFalse("standUp must return false instead of throwing when disconnected", session.standUp())
            } finally {
                scope.cancel()
            }
        }
    }
}
