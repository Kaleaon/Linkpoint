import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI

class MockGridMainTest {
    @Test
    fun resolveAdvertisedHostDefaultsToLoopbackAndAcceptsOverride() {
        assertEquals("127.0.0.1", resolveAdvertisedHost(emptyArray()))
        assertEquals("127.0.0.1", resolveAdvertisedHost(arrayOf("")))
        assertEquals("127.0.0.1", resolveAdvertisedHost(arrayOf("   ")))
        assertEquals("10.0.2.2", resolveAdvertisedHost(arrayOf("10.0.2.2")))
        assertEquals("192.168.1.42", resolveAdvertisedHost(arrayOf("192.168.1.42", "ignored")))
        assertEquals("10.0.2.2", resolveAdvertisedHost(arrayOf("--regions=12", "10.0.2.2")))
        assertEquals("10.0.2.2", resolveAdvertisedHost(arrayOf("--regions=16", "10.0.2.2")))
    }

    @Test
    fun resolveRegionCountDefaultsAndParsesFlag() {
        assertEquals(app.linkpoint.core.mock.MockMultiRegionCatalog.DEFAULT_REGION_COUNT, resolveRegionCount(emptyArray()))
        assertEquals(app.linkpoint.core.mock.MockMultiRegionCatalog.DEFAULT_REGION_COUNT, resolveRegionCount(arrayOf("10.0.2.2")))
        assertEquals(12, resolveRegionCount(arrayOf("10.0.2.2", "--regions=12")))
        assertEquals(16, resolveRegionCount(arrayOf("10.0.2.2", "--regions=16")))
        assertEquals(1, resolveRegionCount(arrayOf("--regions=0")))
        assertEquals(app.linkpoint.core.mock.MockMultiRegionCatalog.DEFAULT_REGION_COUNT, resolveRegionCount(arrayOf("--regions=invalid")))
    }

    @Test
    fun createMockGridRespectsRegionCount() {
        createMockGrid(host = "127.0.0.1", httpPort = 0, simPort = 0, regionCount = 12).start().use { grid ->
            assertEquals(12, grid.regionCatalog.regions.size)
            assertEquals(12, grid.regions.size)
            assertEquals("Mock Isle", grid.regionName)
        }
    }

    @Test
    fun createMockGridStartsAndServesLoginEndpointOnEphemeralPorts() {
        createMockGrid(host = "127.0.0.1", httpPort = 0, simPort = 0, regionCount = 12).start().use { grid ->
            assertEquals(12, grid.regions.size)
            assertTrue(
                "Expected loginUrl to start with http://127.0.0.1:",
                grid.loginUrl.startsWith("http://127.0.0.1:"),
            )
            assertTrue("Expected loginUrl to end with /login", grid.loginUrl.endsWith("/login"))
            assertTrue("Expected non-blank regionName", grid.regionName.isNotBlank())

            val conn = URI.create(grid.loginUrl).toURL().openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = 3_000
                conn.readTimeout = 3_000
                conn.setRequestProperty("Content-Type", "text/xml")
                val body =
                    """
                    <?xml version="1.0"?>
                    <methodCall>
                      <methodName>login_to_simulator</methodName>
                      <params>
                        <param><value><struct>
                          <member><name>first</name><value><string>Mock</string></value></member>
                          <member><name>last</name><value><string>Resident</string></value></member>
                          <member><name>passwd</name><value><string>secret</string></value></member>
                        </struct></value></param>
                      </params>
                    </methodCall>
                    """.trimIndent().toByteArray(Charsets.UTF_8)
                conn.outputStream.use { it.write(body) }
                assertEquals(200, conn.responseCode)
                val responseXml = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                assertTrue("Expected login response to contain region_x or sim_port", responseXml.contains("sim_port"))
                assertTrue(
                    "Expected login response to contain seed_capability",
                    responseXml.contains("seed_capability"),
                )
            } finally {
                conn.disconnect()
            }
        }
    }
}
