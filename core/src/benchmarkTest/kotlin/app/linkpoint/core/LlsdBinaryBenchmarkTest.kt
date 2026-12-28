package app.linkpoint.core

import app.linkpoint.core.benchmark.BenchmarkReporter
import app.linkpoint.core.llsd.LlsdBinary
import app.linkpoint.core.llsd.asLlsdMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Pure-JVM benchmark for [LlsdBinary.encode] and [LlsdBinary.parse] across representative
 * Second Life binary maps/arrays and notation payloads.
 */
class LlsdBinaryBenchmarkTest {

    private fun buildRepresentativePayload(): Map<String, Any?> {
        val entries = List(48) { idx ->
            mapOf(
                "item_id" to UUID(0x1000_0000L + idx, 0x2000_0000L + idx * 17L),
                "name" to "Second Life Mesh Attachment #$idx",
                "enabled" to (idx % 2 == 0),
                "lod" to (idx % 4),
                "weight" to (0.125 * (idx + 1)),
                "bounds" to listOf(-1.5 + idx * 0.01, -0.75, 0.0, 1.5, 0.75, 2.25),
                "blob" to ByteArray(64) { b -> ((idx * 31 + b * 7) and 0xFF).toByte() },
                "optional_note" to if (idx % 5 == 0) null else "slot-$idx",
            )
        }
        return mapOf(
            "region" to "Linkpoint Bench Sandbox",
            "agent_id" to UUID(0x2AAA_BBBB_CCCC_DDDDL, 0x1111_2222_3333_4444L),
            "version" to 2,
            "entries" to entries,
        )
    }

    private fun buildNotationPayload(): ByteArray {
        val sb = StringBuilder(8192)
        sb.append("{'region':'Linkpoint Bench Sandbox','version':i2,'active':true,'items':[")
        for (idx in 0 until 48) {
            if (idx > 0) sb.append(',')
            sb.append("{'id':u00000000-0000-0000-0000-")
            sb.append(idx.toString().padStart(12, '0'))
            sb.append(",'name':'Attachment ")
            sb.append(idx)
            sb.append("','lod':i")
            sb.append(idx % 4)
            sb.append(",'scale':r")
            sb.append(1.0 + idx * 0.05)
            sb.append(",'pos':[r128.5,r64.25,r25.0]}")
        }
        sb.append("]}")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    @Test
    fun benchmarkLlsdBinaryEncodeAndParse() {
        val payload = buildRepresentativePayload()
        val binaryBytes = LlsdBinary.encode(payload, includeSentinel = true)
        val notationBytes = buildNotationPayload()

        // Sanity-check round-trip correctness before timing.
        val parsedBin = LlsdBinary.parse(binaryBytes)
        val binMap = parsedBin.value.asLlsdMap()
        assertNotNull(binMap)
        assertEquals("Linkpoint Bench Sandbox", binMap?.get("region"))
        assertEquals(binaryBytes.size, parsedBin.end)

        val parsedNot = LlsdBinary.parse(notationBytes)
        val notMap = parsedNot.value.asLlsdMap()
        assertNotNull(notMap)
        assertEquals("Linkpoint Bench Sandbox", notMap?.get("region"))

        val warmupBatches = 5
        val samples = 15
        val opsPerSample = 20

        // Warmup
        repeat(warmupBatches) {
            repeat(opsPerSample) {
                val encoded = LlsdBinary.encode(payload, includeSentinel = true)
                assertTrue(encoded.isNotEmpty())
                assertNotNull(LlsdBinary.parse(binaryBytes).value)
                assertNotNull(LlsdBinary.parse(notationBytes).value)
            }
        }

        val encodeSamplesNs = LongArray(samples)
        val parseBinarySamplesNs = LongArray(samples)
        val parseNotationSamplesNs = LongArray(samples)
        var checksum = 0

        for (s in 0 until samples) {
            val t0 = System.nanoTime()
            repeat(opsPerSample) {
                checksum += LlsdBinary.encode(payload, includeSentinel = true).size
            }
            encodeSamplesNs[s] = System.nanoTime() - t0

            val t1 = System.nanoTime()
            repeat(opsPerSample) {
                checksum += LlsdBinary.parse(binaryBytes).end
            }
            parseBinarySamplesNs[s] = System.nanoTime() - t1

            val t2 = System.nanoTime()
            repeat(opsPerSample) {
                checksum += LlsdBinary.parse(notationBytes).end
            }
            parseNotationSamplesNs[s] = System.nanoTime() - t2
        }

        assertTrue("Expected positive checksum", checksum > 0)

        BenchmarkReporter.recordNanos(
            suite = "LlsdBinaryBenchmarkTest",
            metric = "encode_complex_map_20ops",
            samplesNanos = encodeSamplesNs,
            unit = "ms",
        )
        BenchmarkReporter.recordNanos(
            suite = "LlsdBinaryBenchmarkTest",
            metric = "parse_binary_map_20ops",
            samplesNanos = parseBinarySamplesNs,
            unit = "ms",
        )
        BenchmarkReporter.recordNanos(
            suite = "LlsdBinaryBenchmarkTest",
            metric = "parse_notation_map_20ops",
            samplesNanos = parseNotationSamplesNs,
            unit = "ms",
        )
    }
}
