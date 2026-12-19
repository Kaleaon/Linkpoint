package app.linkpoint.viewer.net

import app.linkpoint.core.net.Http
import app.linkpoint.core.net.readBoundedBytes
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetSocketAddress

class OkHttpViewerHttpCapTest {

    private suspend inline fun <reified T : Throwable> assertThrowsSuspend(
        description: String,
        crossinline block: suspend () -> Unit,
    ): T {
        try {
            block()
        } catch (t: Throwable) {
            if (t is T) return t
            throw AssertionError("Expected ${T::class.java.simpleName} for $description, got ${t::class.java.name}: ${t.message}", t)
        }
        fail("Expected ${T::class.java.simpleName} for $description, but call succeeded")
        throw AssertionError("Unreachable")
    }

    @Test
    fun readBoundedBytesRejectsOversizedDeclaredLengthWithoutPreallocation() {
        val stream = ByteArrayInputStream(ByteArray(128 * 1024))
        try {
            readBoundedBytes(stream, declaredLength = 100L * 1024 * 1024, maxBytes = 64 * 1024)
            fail("Expected IOException for declaredLength > maxBytes")
        } catch (_: IOException) {
            // expected
        }
    }

    @Test
    fun okHttpViewerHttpEnforces200And500ResponseCaps() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/ok-fixed") { ex ->
                val payload = ByteArray(40 * 1024) { 0x41 }
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
            server.createContext("/ok-chunked") { ex ->
                val payload = ByteArray(40 * 1024) { 0x42 }
                ex.sendResponseHeaders(200, 0)
                ex.responseBody.use { it.write(payload) }
            }
            server.createContext("/err-big") { ex ->
                val payload = ByteArray(80 * 1024) { 0x45 }
                ex.sendResponseHeaders(500, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
            server.createContext("/err-small") { ex ->
                val payload = "server error".toByteArray()
                ex.sendResponseHeaders(500, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
            server.start()

            val base = "http://127.0.0.1:${server.address.port}"
            val http = OkHttpViewerHttp(endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)

            // Within cap succeeds
            val okRes = http.get("$base/ok-fixed", maxResponseBytes = 40 * 1024)
            assertEquals(200, okRes.status)
            assertEquals(40 * 1024, okRes.body.size)

            // Fixed Content-Length exceeding maxResponseBytes throws IOException
            assertThrowsSuspend<IOException>("OkHttp fixed 200 > maxResponseBytes") {
                http.get("$base/ok-fixed", maxResponseBytes = 32 * 1024)
            }

            // Chunked 200 exceeding maxResponseBytes throws IOException
            assertThrowsSuspend<IOException>("OkHttp chunked 200 > maxResponseBytes") {
                http.get("$base/ok-chunked", maxResponseBytes = 32 * 1024)
            }

            // HTTP 500 exceeding 64 KiB throws IOException even with 16 MiB cap
            assertThrowsSuspend<IOException>("OkHttp 500 > 64 KiB") {
                http.get("$base/err-big", maxResponseBytes = Http.DEFAULT_MAX_RESPONSE_BYTES)
            }

            // HTTP 500 within 64 KiB succeeds
            val errRes = http.get("$base/err-small", maxResponseBytes = Http.DEFAULT_MAX_RESPONSE_BYTES)
            assertEquals(500, errRes.status)
            assertEquals("server error", errRes.text)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun okHttpViewerHttpHandlesLargeNewUserLoginReplyAndRejectsOverCapGracefully() = runBlocking {
        val agentId = java.util.UUID.randomUUID()
        val sessionId = java.util.UUID.randomUUID()
        val rootId = java.util.UUID.randomUUID()
        val sb = StringBuilder(2 * 1024 * 1024)
        sb.append("<?xml version=\"1.0\"?><methodResponse><params><param><value><struct>")
        sb.append("<member><name>login</name><value><string>true</string></value></member>")
        sb.append("<member><name>agent_id</name><value><string>$agentId</string></value></member>")
        sb.append("<member><name>session_id</name><value><string>$sessionId</string></value></member>")
        sb.append("<member><name>secure_session_id</name><value><string>${java.util.UUID.randomUUID()}</string></value></member>")
        sb.append("<member><name>circuit_code</name><value><i4>100</i4></value></member>")
        sb.append("<member><name>sim_ip</name><value><string>216.82.1.2</string></value></member>")
        sb.append("<member><name>sim_port</name><value><i4>13001</i4></value></member>")
        sb.append("<member><name>seed_capability</name><value><string>https://sim.agni/seed</string></value></member>")
        sb.append("<member><name>first_name</name><value><string>Starter</string></value></member>")
        sb.append("<member><name>last_name</name><value><string>Resident</string></value></member>")
        sb.append("<member><name>inventory-root</name><value><array><data><value><struct>")
        sb.append("<member><name>folder_id</name><value><string>$rootId</string></value></member>")
        sb.append("</struct></value></data></array></value></member>")
        sb.append("<member><name>inventory-skel-lib</name><value><array><data>")
        for (i in 0 until 4_000) {
            val fid = java.util.UUID(0x3000L, i.toLong() + 1L)
            sb.append("<value><struct>")
            sb.append("<member><name>folder_id</name><value><string>$fid</string></value></member>")
            sb.append("<member><name>parent_id</name><value><string>$rootId</string></value></member>")
            sb.append("<member><name>name</name><value><string>Library Starter Avatar Item $i</string></value></member>")
            sb.append("<member><name>type_default</name><value><i4>-1</i4></value></member>")
            sb.append("<member><name>version</name><value><i4>1</i4></value></member>")
            sb.append("</struct></value>")
        }
        sb.append("</data></array></value></member>")
        sb.append("</struct></value></param></params></methodResponse>")
        val payload = sb.toString().toByteArray(Charsets.UTF_8)
        org.junit.Assert.assertTrue("Expected > 1 MiB login payload, got ${payload.size}", payload.size > 1 * 1024 * 1024)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/login") { ex ->
                ex.responseHeaders.add("Content-Type", "text/xml")
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
            server.start()
            val http = OkHttpViewerHttp(endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val grid = app.linkpoint.core.login.Grid.LOCAL.copy(
                loginUrl = "http://127.0.0.1:${server.address.port}/login",
            )
            val req = app.linkpoint.core.login.LoginRequest(
                grid = grid,
                username = "Starter Resident",
                password = "secret",
                deviceId = "dev-1",
                tosAccepted = true,
            )

            // Default login cap succeeds on realistic > 1 MiB new-user reply
            val result = app.linkpoint.core.login.LoginClient.login(http, req)
            assertEquals(agentId.toString(), result.agentId)
            assertEquals(rootId.toString(), result.inventoryRootId)

            // Exceeding the cap is caught and translated into a structured LoginFailure
            val failure = assertThrowsSuspend<app.linkpoint.core.login.LoginFailure>("OkHttp login > cap") {
                app.linkpoint.core.login.LoginClient.login(http, req, maxResponseBytes = 512 * 1024)
            }
            assertEquals("response_too_large", failure.code)
            assertEquals("response_too_large", failure.reason)
        } finally {
            server.stop(0)
        }
    }
}
