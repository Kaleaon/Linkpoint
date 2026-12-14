import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPInputStream

class OarBuilderMainTest {
    private fun readTarEntries(oarFile: File): Map<String, ByteArray> {
        val rawTar = GZIPInputStream(oarFile.inputStream()).use { it.readBytes() }
        val entries = LinkedHashMap<String, ByteArray>()
        var offset = 0
        while (offset + 512 <= rawTar.size) {
            val header = rawTar.copyOfRange(offset, offset + 512)
            if (header.all { it == 0.toByte() }) break

            val nameEnd = header.indexOfFirst { it == 0.toByte() }.let { if (it in 0..99) it else 100 }
            val name = String(header, 0, nameEnd, Charsets.US_ASCII)
            val sizeOctal = String(header, 124, 12, Charsets.US_ASCII).trim('\u0000', ' ')
            val size = sizeOctal.toInt(8)

            // Verify POSIX ustar header magic and checksum.
            val magic = String(header, 257, 6, Charsets.US_ASCII)
            assertEquals("Expected ustar header for $name", "ustar\u0000", magic)
            val storedChecksum = String(header, 148, 8, Charsets.US_ASCII).trim('\u0000', ' ').toInt(8)
            val checksumHeader = header.copyOf()
            for (i in 148 until 156) checksumHeader[i] = ' '.code.toByte()
            val computedChecksum = checksumHeader.sumOf { it.toInt() and 0xFF }
            assertEquals("Header checksum mismatch for $name", storedChecksum, computedChecksum)

            offset += 512
            val data = rawTar.copyOfRange(offset, offset + size)
            entries[name] = data
            val padded = ((size + 511) / 512) * 512
            offset += padded
        }
        return entries
    }

    @Test
    fun oarBuilderGeneratesValidArchiveWithExpectedObjectsAssetsAndParcel() {
        val tempDir = Files.createTempDirectory("linkpoint-oar-test").toFile()
        try {
            val outFile = File(tempDir, "test-region.oar")
            val objectCount = buildTestOar(outFile)
            assertEquals(15, objectCount)

            assertTrue("OAR output file should exist", outFile.isFile)
            assertTrue("OAR output file should be non-empty", outFile.length() > 0L)

            val entries = readTarEntries(outFile)

            // 1. archive.xml metadata
            val archiveXml = entries["archive.xml"]?.toString(Charsets.UTF_8)
            assertNotNull("archive.xml must be present", archiveXml)
            assertTrue(archiveXml!!.contains("major_version=\"0\""))
            assertTrue(archiveXml.contains("minor_version=\"8\""))
            assertTrue(archiveXml.contains("<is_megaregion>false</is_megaregion>"))

            // 2. 15 top-level scene objects covering prims, sculpt, mesh, rigged mesh, linkset, text, particles, sound
            val objectEntries = entries.filterKeys { it.startsWith("objects/") && it.endsWith(".xml") }
            assertEquals("Expected 15 top-level object XML entries", 15, objectEntries.size)

            val linksetXml =
                objectEntries.entries
                    .firstOrNull { it.key.startsWith("objects/Linkset_root_") }
                    ?.value
                    ?.toString(Charsets.UTF_8)
            assertNotNull("Linkset root object should be present", linksetXml)
            assertTrue(linksetXml!!.contains("<Name>Linkset child A</Name>"))
            assertTrue(linksetXml.contains("<Name>Linkset child B</Name>"))

            val signXml =
                objectEntries.entries
                    .firstOrNull { it.key.startsWith("objects/Sign_") }
                    ?.value
                    ?.toString(Charsets.UTF_8)
            assertNotNull("Sign object should be present", signXml)
            assertTrue(signXml!!.contains("<Text>Linkpoint test</Text>"))

            val particlesXml =
                objectEntries.entries
                    .firstOrNull { it.key.startsWith("objects/Particles_") }
                    ?.value
                    ?.toString(Charsets.UTF_8)
            assertNotNull("Particles object should be present", particlesXml)
            assertTrue(particlesXml!!.contains("<ParticleSystem>"))

            val speakerXml =
                objectEntries.entries
                    .firstOrNull { it.key.startsWith("objects/Speaker_") }
                    ?.value
                    ?.toString(Charsets.UTF_8)
            assertNotNull("Speaker object should be present", speakerXml)
            assertTrue(speakerXml!!.contains("<SoundID>"))
            assertTrue(speakerXml.contains("<SoundRadius>30.0</SoundRadius>"))

            // 3. 6 embedded assets (3 jp2 textures, 2 llmesh meshes, 1 ogg sound)
            val assetEntries = entries.filterKeys { it.startsWith("assets/") }
            assertEquals("Expected 6 asset entries", 6, assetEntries.size)
            assertEquals(3, assetEntries.keys.count { it.endsWith("_texture.jp2") })
            assertEquals(2, assetEntries.keys.count { it.endsWith("_mesh.llmesh") })
            assertEquals(1, assetEntries.keys.count { it.endsWith("_sound.ogg") })
            assertTrue("All asset payloads must be non-empty", assetEntries.values.all { it.isNotEmpty() })

            // 4. Parcel landdata XML with media and music URLs
            val landEntries = entries.filterKeys { it.startsWith("landdata/") && it.endsWith(".xml") }
            assertEquals("Expected 1 parcel landdata XML", 1, landEntries.size)
            val landXml = landEntries.values.single().toString(Charsets.UTF_8)
            assertTrue(landXml.contains("<Name>Linkpoint media parcel</Name>"))
            assertTrue(landXml.contains("<MediaURL>http://media.test/linkpoint-clip.mp4</MediaURL>"))
            assertTrue(landXml.contains("<MusicURL>http://radio.test/linkpoint-stream.mp3</MusicURL>"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
