package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.readBoundedBytes
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Regression (Erin, Linkpoint 2.0.247 on Agni): login failed with
 * "HTTP response body exceed limit of 1048576 bytes" because the XML-RPC
 * login response — which carries the account's inventory skeleton, buddy
 * list, and gestures — was capped at 1 MiB. Account-scaled login/seed
 * payloads must clear 1 MiB; small fixed-shape capability replies stay capped.
 */
class LoginResponseCapTest {

    /** Fake transport that enforces the caller's byte cap exactly like the real one. */
    private class CappingHttp(private val body: ByteArray) : Http {
        var lastMaxResponseBytes: Int = -1

        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = respond(maxResponseBytes)

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = respond(maxResponseBytes)

        private fun respond(maxResponseBytes: Int): HttpResponse {
            lastMaxResponseBytes = maxResponseBytes
            val bounded = readBoundedBytes(
                ByteArrayInputStream(body),
                declaredLength = body.size.toLong(),
                maxBytes = maxResponseBytes,
            )
            return HttpResponse(200, bounded)
        }
    }

    @Test
    fun loginWithOverOneMiBInventorySkeletonSucceeds() = runBlocking {
        val folderCount = 6_000
        val skeleton = buildString {
            for (i in 1..folderCount) {
                append("<value><struct>")
                append("<member><name>folder_id</name><value><string>${UUID(0L, i.toLong())}</string></value></member>")
                append("<member><name>parent_id</name><value><string>${UUID(0L, 0L)}</string></value></member>")
                append("<member><name>name</name><value><string>Folder $i</string></value></member>")
                append("<member><name>type_default</name><value><i4>-1</i4></value></member>")
                append("<member><name>version</name><value><i4>1</i4></value></member>")
                append("</struct></value>")
            }
        }
        val xml = """<?xml version="1.0"?><methodResponse><params><param><value><struct>
            <member><name>login</name><value><string>true</string></value></member>
            <member><name>agent_id</name><value><string>${UUID.randomUUID()}</string></value></member>
            <member><name>session_id</name><value><string>${UUID.randomUUID()}</string></value></member>
            <member><name>secure_session_id</name><value><string>${UUID.randomUUID()}</string></value></member>
            <member><name>circuit_code</name><value><i4>12345</i4></value></member>
            <member><name>sim_ip</name><value><string>1.2.3.4</string></value></member>
            <member><name>sim_port</name><value><i4>13000</i4></value></member>
            <member><name>seed_capability</name><value><string>https://sim.example.org/seed</string></value></member>
            <member><name>first_name</name><value><string>Test</string></value></member>
            <member><name>last_name</name><value><string>Resident</string></value></member>
            <member><name>inventory-skeleton</name><value><array><data>$skeleton</data></array></value></member>
          </struct></value></param></params></methodResponse>"""
        val body = xml.toByteArray(Charsets.UTF_8)
        assertTrue("fixture must exceed the old 1 MiB cap", body.size > 1024 * 1024)

        val http = CappingHttp(body)
        val result = LoginClient.login(
            http,
            LoginRequest(Grid.AGNI, "Test Resident", "secret", deviceId = "dev-1"),
        )
        assertEquals(folderCount, result.inventorySkeleton.size)
        assertTrue(http.lastMaxResponseBytes > 1024 * 1024)
        assertEquals(LoginClient.MAX_XMLRPC_RESPONSE_BYTES, http.lastMaxResponseBytes)
    }

    @Test
    fun seedFetchWithOverOneMiBBodySucceeds() = runBlocking {
        val xml = Llsd.toXml(
            mapOf(
                "GetTexture" to "https://asset-cdn.example.org/textures",
                "Padding" to "x".repeat(1200 * 1024),
            ),
        )
        val body = xml.toByteArray(Charsets.UTF_8)
        assertTrue("fixture must exceed the old 1 MiB cap", body.size > 1024 * 1024)

        val http = CappingHttp(body)
        val caps = Caps.fetch(http, "https://sim.example.org:12043/cap/seed")
        assertEquals("https://asset-cdn.example.org/textures", caps["GetTexture"])
        assertEquals(Caps.MAX_SEED_RESPONSE_BYTES, http.lastMaxResponseBytes)
        assertTrue(Caps.MAX_EVENT_QUEUE_RESPONSE_BYTES > 1024 * 1024)
    }

    @Test
    fun smallCapabilityRepliesStayCappedAtOneMiB() {
        assertEquals(1024 * 1024, Caps.MAX_CAPABILITY_RESPONSE_BYTES)
        try {
            readBoundedBytes(
                ByteArrayInputStream(ByteArray(1024 * 1024 + 1)),
                declaredLength = 1024L * 1024 + 1,
                maxBytes = Caps.MAX_CAPABILITY_RESPONSE_BYTES,
            )
            fail("Expected IOException above the small-capability cap")
        } catch (_: IOException) {
            // expected
        }
    }
}
