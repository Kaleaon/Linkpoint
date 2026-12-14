package app.linkpoint.core

import app.linkpoint.core.net.UrlConnectionHttp
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.MalformedURLException
import java.net.URISyntaxException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HttpUrlValidationTest {
    private val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)

    private fun Throwable.hasCause(predicate: (Throwable) -> Boolean): Boolean =
        generateSequence(cause) { it.cause }.any(predicate)

    private suspend inline fun <reified T : Throwable> assertThrowsSuspend(
        urlDescription: String,
        crossinline block: suspend () -> Unit,
    ): T {
        try {
            block()
        } catch (t: Throwable) {
            if (t is T) return t
            throw AssertionError("Expected ${T::class.java.simpleName} for $urlDescription, but got ${t::class.java.name}: ${t.message}", t)
        }
        fail("Expected ${T::class.java.simpleName} for $urlDescription, but call succeeded")
        throw AssertionError("Unreachable")
    }

    @Test
    fun validLocalhostHttpGetAndPostSucceed() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/ok") { ex ->
                val customHeader = ex.requestHeaders.getFirst("X-Test-Header").orEmpty()
                val bytes = "hello:$customHeader".toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            server.createContext("/echo") { ex ->
                val body = ex.requestBody.use { it.readBytes() }
                val contentType = ex.requestHeaders.getFirst("Content-Type").orEmpty()
                val reply = "$contentType|${body.toString(Charsets.UTF_8)}".toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(201, reply.size.toLong())
                ex.responseBody.use { it.write(reply) }
            }
            server.createContext("/fail") { ex ->
                val err = "bad request".toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(400, err.size.toLong())
                ex.responseBody.use { it.write(err) }
            }
            server.start()

            val base = "http://127.0.0.1:${server.address.port}"

            val getRes = http.get("$base/ok?query=1", headers = mapOf("X-Test-Header" to "ping"))
            assertTrue(getRes.ok)
            assertEquals(200, getRes.status)
            assertEquals("hello:ping", getRes.text)

            val postRes = http.post(
                "$base/echo",
                "payload".toByteArray(Charsets.UTF_8),
                "application/llsd+xml",
            )
            assertTrue(postRes.ok)
            assertEquals(201, postRes.status)
            assertEquals("application/llsd+xml|payload", postRes.text)

            val errRes = http.get("$base/fail")
            assertFalse(errRes.ok)
            assertEquals(400, errRes.status)
            assertEquals("bad request", errRes.text)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun disallowedProtocolsThrowIllegalArgumentException() = runBlocking {
        for (disallowed in listOf("file:///etc/hosts", "ftp://example.com/resource")) {
            val getErr = assertThrowsSuspend<IllegalArgumentException>(disallowed) {
                http.get(disallowed)
            }
            assertEquals("Only http(s) URLs are supported", getErr.message)

            val postErr = assertThrowsSuspend<IllegalArgumentException>(disallowed) {
                http.post(disallowed, ByteArray(0), "text/plain")
            }
            assertEquals("Only http(s) URLs are supported", postErr.message)
        }
    }

    @Test
    fun relativeOrEmptyUrlsThrowMalformedUrlException() = runBlocking {
        for (relative in listOf("", "/login", "example.com/login", "//example.com/login")) {
            val err = assertThrowsSuspend<MalformedURLException>("'$relative'") {
                http.get(relative)
            }
            assertTrue(
                "Expected IllegalArgumentException cause for '$relative', got ${err.cause}",
                err.hasCause { it is IllegalArgumentException },
            )
        }
    }

    @Test
    fun malformedOrUnknownSchemeUrlsThrowMalformedUrlException() = runBlocking {
        for (badSyntax in listOf("://missing-scheme", "http://", "http://127.0.0.1/unencoded space", "not a url")) {
            val err = assertThrowsSuspend<MalformedURLException>("'$badSyntax'") {
                http.get(badSyntax)
            }
            assertTrue(
                "Expected URISyntaxException cause for '$badSyntax', got ${err.cause}",
                err.hasCause { it is URISyntaxException },
            )
        }

        for (unknownScheme in listOf("sl://Ahern", "secondlife://Ahern/128/128/30")) {
            assertThrowsSuspend<MalformedURLException>("'$unknownScheme'") {
                http.get(unknownScheme)
            }
        }
    }
}
