package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger

class CapsHostDeduplicationTest {

    @Test
    fun fetchWithFeaturesDeduplicatesHostLookupsAcross35CapabilitiesAndRejectsInvalidUrls() = runBlocking {
        val lookupCount = AtomicInteger(0)
        val policy = EndpointPolicy.withResolver(allowsLocal = false) { host ->
            lookupCount.incrementAndGet()
            when (host.lowercase()) {
                "sim.example.org" -> listOf(InetAddress.getByAddress(host, byteArrayOf(93, 184.toByte(), 216.toByte(), 34)))
                "cdn.example.org" -> listOf(InetAddress.getByAddress(host, byteArrayOf(93, 184.toByte(), 216.toByte(), 35)))
                else -> listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
            }
        }

        val capMap = LinkedHashMap<String, Any?>()
        // 35 capability entries across 2 hostnames (sim.example.org + cdn.example.org)
        val distinctNames = Caps.WANTED.distinct()
        var index = 0
        for (name in distinctNames) {
            val url = if (index % 2 == 0) {
                val host = if (index % 4 == 0) "sim.example.org" else "SIM.EXAMPLE.ORG"
                "https://$host:12043/cap/$name"
            } else {
                val host = if (index % 3 == 0) "CDN.EXAMPLE.ORG" else "cdn.example.org"
                "https://$host/cap/$name"
            }
            capMap[name] = url
            index++
        }
        while (capMap.size < 35) {
            val extra = "ExtraCap${capMap.size}"
            capMap[extra] = "https://cdn.example.org/cap/$extra"
        }
        val expectedValidCount = capMap.size

        // Inject disallowed local IP literals and malformed URLs on the allowed seed host
        capMap["LocalIpv4"] = "http://127.0.0.1:9000/local"
        capMap["LocalPrivate"] = "http://192.168.1.10/private"
        capMap["LocalIpv6"] = "http://[::1]:9000/local6"
        capMap["BadScheme"] = "ftp://sim.example.org/file"
        capMap["HasUserinfo"] = "https://user:pass@sim.example.org/cap/secret"
        capMap["MalformedUrl"] = "not a valid url"
        capMap["OutOfRangePort"] = "https://sim.example.org:99999/cap/badport"

        val fakeHttp = FakeHttp { _, _ ->
            HttpResponse(200, Llsd.toXml(capMap).toByteArray(Charsets.UTF_8))
        }

        val result = Caps.fetchWithFeatures(
            http = fakeHttp,
            seedUrl = "https://sim.example.org:12043/cap/seed",
            endpointPolicy = policy,
        )

        assertTrue("Expected at most 2 hostResolver calls, got ${lookupCount.get()}", lookupCount.get() <= 2)
        assertEquals(expectedValidCount, result.caps.size)
        assertNull(result.caps["LocalIpv4"])
        assertNull(result.caps["LocalPrivate"])
        assertNull(result.caps["LocalIpv6"])
        assertNull(result.caps["BadScheme"])
        assertNull(result.caps["HasUserinfo"])
        assertNull(result.caps["MalformedUrl"])
        assertNull(result.caps["OutOfRangePort"])
    }
}
