package app.linkpoint.core.sim

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.GZIPInputStream

class LocalGridOarCodecTest {

    @Test
    fun exportAndImportOarUseAsciiOctalTarHeadersUnderNonEnglishLocales() {
        val prims = listOf(
            LocalScenePrim(1L, "Plaza Arch", 128.25f, 130.5f, 25.75f, 4.5f, 1.25f, 3.5f),
            LocalScenePrim(2L, "Beacon", 132.5f, 128.0f, 26.5f, 1.5f, 1.5f, 5.25f),
        )
        val locales = listOf(
            Locale.GERMANY,
            Locale.forLanguageTag("ar"),
            Locale.forLanguageTag("ar-EG"),
        )
        val previous = Locale.getDefault()
        try {
            for (locale in locales) {
                Locale.setDefault(locale)
                val out = ByteArrayOutputStream()
                val exported = LocalGridOarCodec.exportOar("Locale Sandbox", prims, out)
                assertEquals(prims.size, exported.primCount)
                assertTrue(exported.bytesWritten > 0L)

                val oarBytes = out.toByteArray()
                assertAsciiOctalTarHeaders(oarBytes, locale)

                val imported = LocalGridOarCodec.importOar(ByteArrayInputStream(oarBytes))
                assertEquals("Locale Sandbox", imported.regionName)
                assertEquals(prims.size, imported.prims.size)
                assertEquals("Plaza Arch", imported.prims[0].name)
                assertEquals(128.25f, imported.prims[0].x, 0.001f)
                assertEquals(130.5f, imported.prims[0].y, 0.001f)
                assertEquals(25.75f, imported.prims[0].z, 0.001f)
                assertEquals(4.5f, imported.prims[0].sx, 0.001f)
                assertEquals(1.25f, imported.prims[0].sy, 0.001f)
                assertEquals(3.5f, imported.prims[0].sz, 0.001f)
                assertEquals("Beacon", imported.prims[1].name)
                assertEquals(5.25f, imported.prims[1].sz, 0.001f)
            }
        } finally {
            Locale.setDefault(previous)
        }
    }

    private fun assertAsciiOctalTarHeaders(oarBytes: ByteArray, locale: Locale) {
        val tarBytes = GZIPInputStream(ByteArrayInputStream(oarBytes)).use { it.readBytes() }
        var offset = 0
        var headerCount = 0
        while (offset + 512 <= tarBytes.size) {
            val header = tarBytes.copyOfRange(offset, offset + 512)
            offset += 512
            if (header.all { it.toInt() == 0 }) break
            headerCount++

            val sizeField = header.copyOfRange(124, 136)
            assertEquals("size field must be NUL-terminated for ${locale.toLanguageTag()}", 0, sizeField[11].toInt())
            val sizeOctal = String(sizeField, 0, 11, Charsets.US_ASCII)
            assertTrue(
                "size field must be 11 ASCII octal digits for ${locale.toLanguageTag()}, got '$sizeOctal'",
                sizeOctal.all { it in '0'..'7' },
            )

            val mtimeField = header.copyOfRange(136, 148)
            assertEquals("mtime field must be NUL-terminated for ${locale.toLanguageTag()}", 0, mtimeField[11].toInt())
            val mtimeOctal = String(mtimeField, 0, 11, Charsets.US_ASCII)
            assertTrue(
                "mtime field must be 11 ASCII octal digits for ${locale.toLanguageTag()}, got '$mtimeOctal'",
                mtimeOctal.all { it in '0'..'7' },
            )

            val checksumField = header.copyOfRange(148, 156)
            assertEquals("checksum field byte 6 must be NUL for ${locale.toLanguageTag()}", 0, checksumField[6].toInt())
            assertEquals("checksum field byte 7 must be space for ${locale.toLanguageTag()}", ' '.code, checksumField[7].toInt())
            val checksumOctal = String(checksumField, 0, 6, Charsets.US_ASCII)
            assertTrue(
                "checksum field must be 6 ASCII octal digits for ${locale.toLanguageTag()}, got '$checksumOctal'",
                checksumOctal.all { it in '0'..'7' },
            )

            val headerForSum = header.copyOf()
            for (i in 148 until 156) headerForSum[i] = ' '.code.toByte()
            val expectedChecksum = headerForSum.sumOf { it.toInt() and 0xFF }
            assertEquals(
                "TAR header checksum mismatch for ${locale.toLanguageTag()}",
                expectedChecksum,
                checksumOctal.toInt(8),
            )

            val dataSize = sizeOctal.toInt(8)
            val paddedSize = ((dataSize + 511) / 512) * 512
            offset += paddedSize
        }
        assertTrue("Expected at least 4 TAR entries (archive, settings, 2 prims)", headerCount >= 4)
    }
}
