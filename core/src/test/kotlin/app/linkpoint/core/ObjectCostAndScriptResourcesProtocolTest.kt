package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.model.AttachmentResourcesReport
import app.linkpoint.core.model.CapabilityResourceResult
import app.linkpoint.core.model.LandResourcesEndpoints
import app.linkpoint.core.model.LandResourcesReport
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.GridPlatform
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.ObjectCostData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class ObjectCostAndScriptResourcesProtocolTest {

    @Test
    fun capsWantedIncludesNewCapabilitiesAndPreservesLocalWanted() {
        assertTrue("Caps.WANTED must include GetObjectCost", "GetObjectCost" in Caps.WANTED)
        assertTrue("Caps.WANTED must include AttachmentResources", "AttachmentResources" in Caps.WANTED)
        assertTrue("Caps.WANTED must include LandResources", "LandResources" in Caps.WANTED)

        val localCaps = Caps.wantedFor(GridPlatform.LOCAL)
        assertFalse("LOCAL_WANTED must omit GetObjectCost", "GetObjectCost" in localCaps)
        assertFalse("LOCAL_WANTED must omit AttachmentResources", "AttachmentResources" in localCaps)
        assertFalse("LOCAL_WANTED must omit LandResources", "LandResources" in localCaps)
    }

    @Test
    fun objectCostDataParsesSingleMultiObjectAndMissingFieldFallbacks() {
        val obj1 = UUID.randomUUID()
        val obj2 = UUID.randomUUID()
        val multiLlsd = mapOf(
            obj1.toString().uppercase() to mapOf(
                "streaming" to 3.4,
                "physics" to 1.2,
                "simulation" to 0.5,
                "resource" to 3.4,
                "linked_set_resource" to 7.6,
                "linked_set_physics" to 2.1,
            ),
            obj2.toString() to mapOf(
                "download_cost" to 0.4,
                "physics_cost" to 0.3,
                "server_cost" to 0.5,
            ),
            "not-a-uuid" to mapOf("streaming" to 9.0),
            UUID.randomUUID().toString() to emptyMap<String, Any?>(),
        )

        val all = ObjectCostData.parseAllFromLlsdResponse(multiLlsd)
        assertEquals(2, all.size)

        val c1 = all[obj1]
        assertNotNull(c1)
        assertEquals(3.4, c1!!.downloadWeight, 1e-4)
        assertEquals(1.2, c1.physicsWeight, 1e-4)
        assertEquals(0.5, c1.serverWeight, 1e-4)
        assertEquals(7.6, c1.linkedSetResourceCost!!, 1e-4)
        assertEquals(8, c1.landImpact)

        val c2 = ObjectCostData.parseFromLlsdResponse(multiLlsd, obj2)
        assertNotNull(c2)
        assertEquals(0.4, c2!!.downloadWeight, 1e-4)
        assertEquals(0.3, c2.physicsWeight, 1e-4)
        assertEquals(0.5, c2.serverWeight, 1e-4)
        assertEquals(1, c2.landImpact)

        // Direct unwrapped entry fallback
        val direct = ObjectCostData.parseFromLlsdResponse(
            mapOf("streaming" to 2.0),
            UUID.randomUUID(),
        )
        assertNotNull(direct)
        assertEquals(2.0, direct!!.downloadWeight, 1e-4)
        assertEquals(0.0, direct.physicsWeight, 1e-4)
        assertEquals(0.0, direct.serverWeight, 1e-4)
        assertEquals(2, direct.landImpact)

        // Empty / invalid response returns null
        assertNull(ObjectCostData.parseFromLlsdResponse(emptyMap<String, Any?>(), obj1))
        assertNull(ObjectCostData.parseFromLlsdResponse("invalid", obj1))
    }

    @Test
    fun attachmentResourcesReportParsesSummaryAttachmentsAndFallbackTotals() {
        val hudId = UUID.randomUUID()
        val aoId = UUID.randomUUID()
        val llsd = mapOf(
            "summary" to listOf(
                mapOf("type" to "memory", "amount" to 196_608, "available" to 10_485_760),
                mapOf("type" to "urls", "amount" to 3, "available" to 32),
            ),
            "attachments" to listOf(
                mapOf(
                    "location" to "HUD Top Right",
                    "objects" to listOf(
                        mapOf(
                            "id" to hudId,
                            "name" to "Mesh Body HUD",
                            "resources" to mapOf("memory" to 131_072, "urls" to 2),
                        ),
                    ),
                ),
                mapOf(
                    "location" to "Center 2",
                    "objects" to listOf(
                        mapOf(
                            "id" to aoId.toString(),
                            "name" to "ZHAO AO",
                            "resources" to mapOf("memory" to 65_536, "urls" to 1),
                        ),
                    ),
                ),
            ),
        )

        val report = AttachmentResourcesReport.parseFromLlsdResponse(llsd)
        assertNotNull(report)
        assertEquals(192L, report!!.summary.usedMemoryKb)
        assertEquals(10_240L, report.summary.availableMemoryKb)
        assertEquals(3, report.summary.usedUrls)
        assertEquals(32, report.summary.availableUrls)
        assertEquals(2, report.attachments.size)
        assertEquals("Mesh Body HUD", report.attachments[0].name)
        assertEquals(128L, report.attachments[0].memoryKb)
        assertEquals(2, report.attachments[0].urls)
        assertEquals("HUD Top Right", report.attachments[0].attachmentPoint)

        // Missing summary falls back to summed attachment entries
        val noSummary = AttachmentResourcesReport.parseFromLlsdResponse(
            mapOf(
                "attachments" to listOf(
                    mapOf(
                        "location" to "Chest",
                        "objects" to listOf(
                            mapOf(
                                "id" to aoId,
                                "name" to "Collar",
                                "resources" to mapOf("memory" to 65_536, "urls" to 4),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertNotNull(noSummary)
        assertEquals(64L, noSummary!!.summary.usedMemoryKb)
        assertEquals(4, noSummary.summary.usedUrls)
        assertNull(AttachmentResourcesReport.parseFromLlsdResponse(emptyMap<String, Any?>()))
    }

    @Test
    fun landResourcesParsesStep1EndpointsAndStep2SummaryAndDetails() {
        val endpoints = LandResourcesEndpoints.parseFromLlsdResponse(
            mapOf(
                "ScriptResourceSummary" to "https://sim.example.org/cap/summary",
                "ScriptResourceDetails" to "https://sim.example.org/cap/details",
            ),
        )
        assertNotNull(endpoints)
        assertEquals("https://sim.example.org/cap/summary", endpoints!!.summaryUrl)
        assertEquals("https://sim.example.org/cap/details", endpoints.detailsUrl)
        assertNull(LandResourcesEndpoints.parseFromLlsdResponse(emptyMap<String, Any?>()))

        val parcelId = UUID.randomUUID()
        val objA = UUID.randomUUID()
        val objB = UUID.randomUUID()
        val ownerId = UUID.randomUUID()
        val summaryLlsd = mapOf(
            "summary" to listOf(
                mapOf("type" to "memory", "amount" to 262_144, "available" to 4_194_304),
                mapOf("type" to "urls", "amount" to 5, "available" to 100),
            ),
        )
        val detailsLlsd = mapOf(
            "parcels" to listOf(
                mapOf(
                    "id" to parcelId,
                    "name" to "Sandbox Parcel",
                    "objects" to listOf(
                        mapOf(
                            "id" to objA,
                            "name" to "Vendor Server",
                            "owner" to ownerId,
                            "location" to listOf(128.0, 64.5, 22.0),
                            "resources" to mapOf("memory" to 196_608, "urls" to 4),
                        ),
                        mapOf(
                            "id" to objB,
                            "name" to "Greeter",
                            "resources" to mapOf("memory" to 65_536, "urls" to 1),
                        ),
                    ),
                ),
            ),
        )

        val report = LandResourcesReport.parseSummaryAndDetails(summaryLlsd, detailsLlsd)
        assertEquals(256L, report.summary.usedMemoryKb)
        assertEquals(4096L, report.summary.availableMemoryKb)
        assertEquals(5, report.summary.usedUrls)
        assertEquals(2, report.objects.size)
        assertEquals("Vendor Server", report.objects[0].name)
        assertEquals(192L, report.objects[0].memoryKb)
        assertEquals(4, report.objects[0].urls)
        assertEquals(ownerId, report.objects[0].ownerId)
        assertEquals("Sandbox Parcel", report.objects[0].parcelName)
        assertEquals(128f, report.objects[0].location!!.x, 1e-4f)
    }

    private fun loginResult(sim: FakeSim, seedCap: String = "") = app.linkpoint.core.login.LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 101,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedCap,
        firstName = "Script",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun viewerSessionFetchesObjectCostAttachmentResourcesAndTwoStepLandResources() = runBlocking {
        val objId = UUID.randomUUID()
        val parcelId = UUID.randomUUID()
        val localId = 5L
        val seedCapUrl = "http://127.0.0.1:9199/cap/seed"
        val costCapUrl = "http://127.0.0.1:9199/cap/GetObjectCost"
        val attachCapUrl = "http://127.0.0.1:9199/cap/AttachmentResources"
        val landCapUrl = "http://127.0.0.1:9199/cap/LandResources"
        val landSummaryUrl = "http://127.0.0.1:9199/cap/ScriptResourceSummary"
        val landDetailsUrl = "http://127.0.0.1:9199/cap/ScriptResourceDetails"
        val requestedUrls = CopyOnWriteArrayList<String>()

        val fakeHttp = FakeHttp { url, _ ->
            requestedUrls += url
            when (url) {
                seedCapUrl -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "GetObjectCost" to costCapUrl,
                            "AttachmentResources" to attachCapUrl,
                            "LandResources" to landCapUrl,
                        ),
                    ).toByteArray(Charsets.UTF_8),
                )

                costCapUrl -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            objId.toString() to mapOf(
                                "streaming" to 4.2,
                                "physics" to 1.5,
                                "simulation" to 0.5,
                                "resource" to 4.2,
                            ),
                        ),
                    ).toByteArray(Charsets.UTF_8),
                )

                attachCapUrl -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "summary" to listOf(
                                mapOf("type" to "memory", "amount" to 65_536, "available" to 1_048_576),
                                mapOf("type" to "urls", "amount" to 2, "available" to 32),
                            ),
                            "attachments" to listOf(
                                mapOf(
                                    "location" to "HUD Center",
                                    "objects" to listOf(
                                        mapOf(
                                            "id" to UUID.randomUUID(),
                                            "name" to "Radar HUD",
                                            "resources" to mapOf("memory" to 65_536, "urls" to 2),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ).toByteArray(Charsets.UTF_8),
                )

                landCapUrl -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "ScriptResourceSummary" to landSummaryUrl,
                            "ScriptResourceDetails" to landDetailsUrl,
                        ),
                    ).toByteArray(Charsets.UTF_8),
                )

                landSummaryUrl -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "summary" to listOf(
                                mapOf("type" to "memory", "amount" to 131_072, "available" to 2_097_152),
                                mapOf("type" to "urls", "amount" to 3, "available" to 64),
                            ),
                        ),
                    ).toByteArray(Charsets.UTF_8),
                )

                landDetailsUrl -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "parcels" to listOf(
                                mapOf(
                                    "id" to parcelId,
                                    "name" to "Home Parcel",
                                    "objects" to listOf(
                                        mapOf(
                                            "id" to objId,
                                            "name" to "Security Orb",
                                            "resources" to mapOf("memory" to 131_072, "urls" to 3),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ).toByteArray(Charsets.UTF_8),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(fakeHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, seedCap = seedCapUrl))
                val _ = session.scene.awaitObject(localId)
                session.scene.updateObjectLocal(localId) { it.copy(fullId = objId) }

                val _ = session.capabilities.awaitStateValue(what = "resource capabilities") { caps ->
                    if ("GetObjectCost" in caps && "AttachmentResources" in caps && "LandResources" in caps) caps else null
                }

                // 1. GetObjectCost caches on SceneObject.costData
                val cost = session.requestObjectCost(objId)
                assertNotNull(cost)
                assertEquals(4, cost!!.landImpact)
                assertEquals(4.2, cost.downloadWeight, 1e-4)
                assertEquals(1.5, cost.physicsWeight, 1e-4)
                assertEquals(0.5, cost.serverWeight, 1e-4)
                assertEquals(cost, session.scene.get(localId)?.costData)

                // 2. AttachmentResources
                val attachResult = session.requestAttachmentResources()
                assertTrue(attachResult is CapabilityResourceResult.Available)
                val attachReport = (attachResult as CapabilityResourceResult.Available).data
                assertEquals(64L, attachReport.summary.usedMemoryKb)
                assertEquals(2, attachReport.summary.usedUrls)
                assertEquals(1, attachReport.attachments.size)
                assertEquals("Radar HUD", attachReport.attachments[0].name)

                // 3. Two-step LandResources
                val landResult = session.requestLandResources(parcelId)
                assertTrue(landResult is CapabilityResourceResult.Available)
                val landReport = (landResult as CapabilityResourceResult.Available).data
                assertEquals(128L, landReport.summary.usedMemoryKb)
                assertEquals(3, landReport.summary.usedUrls)
                assertEquals(1, landReport.objects.size)
                assertEquals("Security Orb", landReport.objects[0].name)
                assertTrue(landCapUrl in requestedUrls)
                assertTrue(landSummaryUrl in requestedUrls)
                assertTrue(landDetailsUrl in requestedUrls)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun missingCapabilitiesReturnUnavailableGracefully() = runBlocking {
        FakeSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, seedCap = ""))
                assertTrue(session.requestObjectCostResult(UUID.randomUUID()) is CapabilityResourceResult.CapabilityUnavailable)
                assertNull(session.requestObjectCost(UUID.randomUUID()))
                assertTrue(session.requestAttachmentResources() is CapabilityResourceResult.CapabilityUnavailable)
                assertTrue(session.requestLandResources(UUID.randomUUID()) is CapabilityResourceResult.CapabilityUnavailable)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }
}
