package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.AbuseReportCategory
import app.linkpoint.core.model.AbuseReportCodec
import app.linkpoint.core.model.AbuseReportConstants
import app.linkpoint.core.model.AbuseReportRequest
import app.linkpoint.core.model.AbuseReportTransport
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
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
import java.util.concurrent.CopyOnWriteArrayList

class AbuseReportTest {

    private data class HttpCall(
        val method: String,
        val url: String,
        val contentType: String?,
        val body: ByteArray?,
    )

    private fun buildLogin(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 101,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Abuse",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        inventorySkeleton = emptyList(),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun buildHttp(
        includeAbuseCap: Boolean,
        calls: MutableList<HttpCall>,
        signal: TestSignal = TestSignal(),
    ): Http = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

        override suspend fun request(
            method: String,
            url: String,
            body: ByteArray?,
            contentType: String?,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse {
            calls += HttpCall(method, url, contentType, body)
            signal.signal()
            return when (url) {
                "http://sim.test/seed" -> {
                    val caps = LinkedHashMap<String, String>()
                    if (includeAbuseCap) {
                        caps["SendUserReportWithScreenshot"] = "http://sim.test/send_user_report"
                    }
                    HttpResponse(200, Llsd.toXml(caps).toByteArray(Charsets.UTF_8))
                }

                "http://sim.test/send_user_report" -> {
                    HttpResponse(
                        200,
                        Llsd.toXml(mapOf("uploader" to "http://sim.test/report_uploader", "state" to "upload"))
                            .toByteArray(Charsets.UTF_8),
                    )
                }

                "http://sim.test/report_uploader" -> {
                    HttpResponse(
                        200,
                        Llsd.toXml(mapOf("state" to "complete")).toByteArray(Charsets.UTF_8),
                    )
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }
    }

    @Test
    fun capsWantedIncludesSendUserReportWithScreenshot() {
        assertTrue(
            "Caps.WANTED must request SendUserReportWithScreenshot",
            "SendUserReportWithScreenshot" in Caps.WANTED,
        )
    }

    @Test
    fun userReportWireMessageIdMatchesLow133() {
        assertEquals((0xFFFF0000L or 133L).toInt(), Msg.UserReport)
    }

    @Test
    fun userReportUdpWireEncodingMatchesMessageTemplate() {
        val agentId = UUID.fromString("11111111-2222-4333-8444-555555555555")
        val sessionId = UUID.fromString("22222222-3333-4444-8555-666666666666")
        val screenshotId = UUID.fromString("33333333-4444-4555-8666-777777777777")
        val objectId = UUID.fromString("44444444-5555-4666-8777-888888888888")
        val abuserId = UUID.fromString("55555555-6666-4777-8888-999999999999")
        val regionId = UUID.fromString("66666666-7777-4888-8999-aaaaaaaaaaaa")

        val msg = Messages.userReport(
            agentId = agentId,
            sessionId = sessionId,
            reportType = AbuseReportConstants.COMPLAINT_REPORT,
            category = AbuseReportCategory.HARASSMENT_VERBAL_ABUSE.id,
            position = Vec3(128.5f, 64.25f, 23.75f),
            checkFlags = 0,
            screenshotId = screenshotId,
            objectId = objectId,
            abuserId = abuserId,
            abuseRegionName = "Sandcastle",
            abuseRegionId = regionId,
            summary = "Repeated harassment in local chat",
            details = "Resident followed me across the parcel and spammed slurs.",
            versionString = "Linkpoint Viewer 2.0.0",
        )

        assertEquals(Msg.UserReport, msg.id)
        assertTrue("UserReport must be reliable", msg.reliable)
        assertTrue("UserReport must be zerocoded", msg.zeroCoded)

        val wireBytes = PacketCodec.encodeZeroCoded(7, PacketFlags.RELIABLE, msg.id, msg.body)
        val decoded = PacketCodec.decode(wireBytes)
        assertEquals(Msg.UserReport, decoded.messageId)

        val r = WireReader(decoded.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(AbuseReportConstants.COMPLAINT_REPORT, r.u8())
        assertEquals(AbuseReportCategory.HARASSMENT_VERBAL_ABUSE.id, r.u8())
        val pos = r.vec3()
        assertEquals(128.5f, pos[0], 0.001f)
        assertEquals(64.25f, pos[1], 0.001f)
        assertEquals(23.75f, pos[2], 0.001f)
        assertEquals(0, r.u8())
        assertEquals(screenshotId, r.uuid())
        assertEquals(objectId, r.uuid())
        assertEquals(abuserId, r.uuid())
        assertEquals("Sandcastle", r.str1())
        assertEquals(regionId, r.uuid())
        assertEquals("Repeated harassment in local chat", r.str1())
        assertEquals("Resident followed me across the parcel and spammed slurs.", r.str2())
        assertEquals("Linkpoint Viewer 2.0.0", r.str1())
        assertEquals(0, r.remaining)
    }

    @Test
    fun userReportUdpTruncatesOversizedUtf8FieldsSafely() {
        val longSummary = "é".repeat(200) // 400 UTF-8 bytes > 254 limit
        val msg = Messages.userReport(
            agentId = UUID.randomUUID(),
            sessionId = UUID.randomUUID(),
            reportType = AbuseReportConstants.COMPLAINT_REPORT,
            category = AbuseReportCategory.OTHER.id,
            position = Vec3.ZERO,
            abuseRegionName = "Region",
            summary = longSummary,
            details = "Details",
            versionString = "Linkpoint",
        )
        val r = WireReader(msg.body)
        r.uuid()
        r.uuid()
        r.u8()
        r.u8()
        r.vec3()
        r.u8()
        r.uuid()
        r.uuid()
        r.uuid()
        assertEquals("Region", r.str1())
        r.uuid()
        val decodedSummary = r.str1()
        assertTrue(decodedSummary.toByteArray(Charsets.UTF_8).size <= 254)
        assertFalse(decodedSummary.contains('\uFFFD'))
    }

    @Test
    fun sendUserReportWithScreenshotLlsdPayloadMatchesOfficialViewer() {
        val abuserId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee")
        val objectId = UUID.fromString("bbbbbbbb-cccc-4ddd-8eee-ffffffffffff")
        val regionId = UUID.fromString("cccccccc-dddd-4eee-8fff-111111111111")
        val screenshotId = UUID.fromString("dddddddd-eeee-4fff-8111-222222222222")

        val req = AbuseReportRequest(
            category = AbuseReportCategory.DISTURBING_PEACE_OBJECT_LITTERING,
            summary = "Griefing prim litter",
            details = "Self-replicating prims blocking the landing point.",
            abuserId = abuserId,
            objectId = objectId,
            objectName = "Spam Box",
        )

        val map = AbuseReportCodec.toLlsdMap(
            request = req,
            resolvedPosition = Vec3(10.5f, 20.25f, 30.0f),
            resolvedRegionName = "Welcome Hub",
            resolvedRegionId = regionId,
            resolvedScreenshotId = screenshotId,
            resolvedVersionString = "Linkpoint Viewer 2.0.0",
        )
        val xml = Llsd.toXml(map)
        val parsed = Llsd.parseXml(xml.toByteArray(Charsets.UTF_8)).asLlsdMap()
        assertNotNull(parsed)
        assertEquals(AbuseReportConstants.COMPLAINT_REPORT, (parsed!!["report-type"] as Number).toInt())
        assertEquals(AbuseReportCategory.DISTURBING_PEACE_OBJECT_LITTERING.id, (parsed["category"] as Number).toInt())
        val posList = parsed["position"].asLlsdList()
        assertNotNull(posList)
        assertEquals(3, posList!!.size)
        assertEquals(10.5, (posList[0] as Number).toDouble(), 0.001)
        assertEquals(20.25, (posList[1] as Number).toDouble(), 0.001)
        assertEquals(30.0, (posList[2] as Number).toDouble(), 0.001)
        assertEquals(0, (parsed["check-flags"] as Number).toInt())
        assertEquals(screenshotId, parsed["screenshot-id"])
        assertEquals(objectId, parsed["object-id"])
        assertEquals(abuserId, parsed["abuser-id"])
        assertEquals("Welcome Hub", parsed["abuse-region-name"])
        assertEquals(regionId, parsed["abuse-region-id"])
        assertEquals("Griefing prim litter", parsed["summary"])
        assertEquals("Self-replicating prims blocking the landing point.", parsed["details"])
        assertEquals("Linkpoint Viewer 2.0.0", parsed["version-string"])
    }

    @Test
    fun submitAbuseReportWithScreenshotPostsLlsdAndUploadsJ2k(): Unit = runBlocking {
        FakeSim().use { sim ->
            val calls = CopyOnWriteArrayList<HttpCall>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                http = buildHttp(includeAbuseCap = true, calls = calls),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "SendUserReportWithScreenshot cap") { session.hasAbuseReportScreenshotCapability() }

                val j2kBytes = byteArrayOf(0xFF.toByte(), 0x4F, 0xFF.toByte(), 0x51, 0x00, 0x2F, 0x01, 0x02)
                val abuserId = UUID.randomUUID()
                val objectId = UUID.randomUUID()
                val result = session.submitAbuseReport(
                    AbuseReportRequest(
                        category = AbuseReportCategory.ASSAULT_SHOOTING_PUSHING,
                        summary = "Avatar pushing residents off platform",
                        details = "Using scripted cage and push weapon.",
                        abuserId = abuserId,
                        objectId = objectId,
                        position = Vec3(42f, 84f, 25f),
                        screenshotJ2kBytes = j2kBytes,
                    ),
                )

                assertEquals(AbuseReportTransport.CAPABILITY_WITH_SCREENSHOT, result.transport)
                assertTrue(result.screenshotUploaded)
                assertNotNull(result.screenshotId)

                val capCall = calls.firstOrNull { it.url == "http://sim.test/send_user_report" }
                assertNotNull("Expected POST to SendUserReportWithScreenshot", capCall)
                assertEquals("application/llsd+xml", capCall!!.contentType)
                val capPayload = Llsd.parseXml(capCall.body!!).asLlsdMap()!!
                assertEquals(AbuseReportCategory.ASSAULT_SHOOTING_PUSHING.id, (capPayload["category"] as Number).toInt())
                assertEquals(abuserId, capPayload["abuser-id"])
                assertEquals(objectId, capPayload["object-id"])
                assertEquals(result.screenshotId, capPayload["screenshot-id"])
                assertEquals("Avatar pushing residents off platform", capPayload["summary"])

                val uploadCall = calls.firstOrNull { it.url == "http://sim.test/report_uploader" }
                assertNotNull("Expected POST of J2K bytes to uploader URL", uploadCall)
                assertEquals("application/octet-stream", uploadCall!!.contentType)
                assertArrayEquals(j2kBytes, uploadCall.body)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun submitAbuseReportWithoutCapabilityFallsBackToUdpUserReport(): Unit = runBlocking {
        FakeSim().use { sim ->
            val calls = CopyOnWriteArrayList<HttpCall>()
            val httpSignal = TestSignal()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                http = buildHttp(includeAbuseCap = false, calls = calls, signal = httpSignal),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                httpSignal.awaitCondition(what = "seed HTTP call") { calls.any { it.url == "http://sim.test/seed" } }
                assertFalse(session.hasAbuseReportScreenshotCapability())

                val abuserId = UUID.randomUUID()
                val result = session.submitAbuseReport(
                    AbuseReportRequest(
                        category = AbuseReportCategory.FRAUD_LINDEN_DOLLAR,
                        summary = "Scam vendor taking L$ without delivery",
                        details = "Paid L$500 and vendor immediately deleted itself.",
                        abuserId = abuserId,
                        position = Vec3(100f, 110f, 30f),
                        screenshotJ2kBytes = byteArrayOf(0xFF.toByte(), 0x4F),
                    ),
                )

                assertEquals(AbuseReportTransport.UDP_FALLBACK, result.transport)
                assertFalse(result.screenshotUploaded)
                assertNull(result.screenshotId)

                val _ = sim.awaitPacket(Msg.UserReport)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun submitAbuseReportWithoutScreenshotUsesUdpEvenWhenCapPresent(): Unit = runBlocking {
        FakeSim().use { sim ->
            val calls = CopyOnWriteArrayList<HttpCall>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                http = buildHttp(includeAbuseCap = true, calls = calls),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "SendUserReportWithScreenshot cap") { session.hasAbuseReportScreenshotCapability() }

                val result = session.submitAbuseReport(
                    AbuseReportRequest(
                        category = AbuseReportCategory.HARASSMENT_VERBAL_ABUSE,
                        summary = "Verbal harassment in local chat",
                        details = "Details of incident.",
                        abuserId = UUID.randomUUID(),
                    ),
                )

                assertEquals(AbuseReportTransport.UDP_FALLBACK, result.transport)
                assertFalse(result.screenshotUploaded)
                assertNull(calls.firstOrNull { it.url == "http://sim.test/send_user_report" })
                val _ = sim.awaitPacket(Msg.UserReport)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
