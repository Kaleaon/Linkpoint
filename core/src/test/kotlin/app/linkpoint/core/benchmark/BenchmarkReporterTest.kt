package app.linkpoint.core.benchmark

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class BenchmarkReporterTest {
    private lateinit var tempDir: File
    private var previousReportDir: String? = null
    private var previousCommitSha: String? = null
    private var previousCommitRef: String? = null

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("benchmark-reporter-test").toFile()
        previousReportDir = System.getProperty(BenchmarkReporter.REPORT_DIR_PROPERTY)
        previousCommitSha = System.getProperty(BenchmarkReporter.COMMIT_SHA_PROPERTY)
        previousCommitRef = System.getProperty(BenchmarkReporter.COMMIT_REF_PROPERTY)
        val _ = System.setProperty(BenchmarkReporter.REPORT_DIR_PROPERTY, tempDir.absolutePath)
        val _ = System.setProperty(BenchmarkReporter.COMMIT_SHA_PROPERTY, "deadbeef1234567890")
        val _ = System.setProperty(BenchmarkReporter.COMMIT_REF_PROPERTY, "main")
        BenchmarkReporter.clearInMemoryState()
    }

    @After
    fun tearDown() {
        BenchmarkReporter.clearInMemoryState()
        restoreProperty(BenchmarkReporter.REPORT_DIR_PROPERTY, previousReportDir)
        restoreProperty(BenchmarkReporter.COMMIT_SHA_PROPERTY, previousCommitSha)
        restoreProperty(BenchmarkReporter.COMMIT_REF_PROPERTY, previousCommitRef)
        val _ = tempDir.deleteRecursively()
    }

    private fun restoreProperty(key: String, value: String?) {
        if (value == null) {
            val _ = System.clearProperty(key)
        } else {
            val _ = System.setProperty(key, value)
        }
    }

    @Test
    fun recordsMultipleMetricsInSameSuiteAsValidJson() {
        BenchmarkReporter.recordSamples(
            suite = "SampleSuiteBenchmarkTest",
            metric = "latency_ms",
            unit = "ms",
            samples = doubleArrayOf(10.0, 2.0, 4.0, 6.0, 8.0, 12.0, 14.0, 16.0, 18.0, 20.0),
        )
        BenchmarkReporter.recordValue(
            suite = "SampleSuiteBenchmarkTest",
            metric = "speedup_ratio",
            unit = "ratio",
            value = 4.5,
            direction = BenchmarkReporter.Direction.HIGHER_IS_BETTER,
        )

        val reportFile = File(tempDir, "SampleSuiteBenchmarkTest.json")
        assertTrue("Expected JSON report file to exist", reportFile.isFile)

        val root = Json.parseToJsonElement(reportFile.readText(Charsets.UTF_8)).jsonObject
        assertEquals(BenchmarkReporter.SCHEMA_VERSION, root["schemaVersion"]!!.jsonPrimitive.int)
        assertEquals("SampleSuiteBenchmarkTest", root["suite"]!!.jsonPrimitive.content)
        val commit = root["commit"]!!.jsonObject
        assertEquals("deadbeef1234567890", commit["sha"]!!.jsonPrimitive.content)
        assertEquals("main", commit["ref"]!!.jsonPrimitive.content)
        assertTrue(commit["timestampUtc"]!!.jsonPrimitive.content.isNotBlank())

        val cases = root["cases"]!!.jsonArray
        assertEquals(2, cases.size)

        val first = cases[0].jsonObject
        assertEquals("latency_ms", first["metric"]!!.jsonPrimitive.content)
        assertEquals("ms", first["unit"]!!.jsonPrimitive.content)
        assertEquals("lower_is_better", first["direction"]!!.jsonPrimitive.content)
        assertEquals(10, first["sampleCount"]!!.jsonPrimitive.int)
        assertEquals(11.0, first["median"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(20.0, first["p95"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(2.0, first["min"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(20.0, first["max"]!!.jsonPrimitive.double, 1e-6)

        val second = cases[1].jsonObject
        assertEquals("speedup_ratio", second["metric"]!!.jsonPrimitive.content)
        assertEquals("higher_is_better", second["direction"]!!.jsonPrimitive.content)
        assertEquals(1, second["sampleCount"]!!.jsonPrimitive.int)
        assertEquals(4.5, second["median"]!!.jsonPrimitive.double, 1e-6)
    }

    @Test
    fun escapesSpecialCharactersInJsonStrings() {
        val escaped = BenchmarkReporter.jsonString("quote \"slash\" \\ line\nbreak\tctrl")
        assertEquals("\"quote \\\"slash\\\" \\\\ line\\nbreak\\tctrl\"", escaped)
    }

    @Test
    fun recordNanosScalesToRequestedUnit() {
        BenchmarkReporter.recordNanos(
            suite = "NanoSuiteBenchmarkTest",
            metric = "op_latency",
            samplesNanos = longArrayOf(1_000_000L, 2_000_000L, 3_000_000L),
            unit = "ms",
        )
        val reportFile = File(tempDir, "NanoSuiteBenchmarkTest.json")
        val root = Json.parseToJsonElement(reportFile.readText(Charsets.UTF_8)).jsonObject
        val first = root["cases"]!!.jsonArray[0].jsonObject
        assertEquals(2.0, first["median"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(3.0, first["p95"]!!.jsonPrimitive.double, 1e-6)
    }
}
