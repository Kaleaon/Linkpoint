import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.scene.ExtendedMeshFlags
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.PARAMS_RENDER_MATERIAL
import app.linkpoint.core.scene.ParticleParams
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.parseRenderMaterialParams
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID
import java.util.zip.GZIPInputStream
import kotlin.io.encoding.Base64

class OarBuilderMainTest {
    private val nullUuid = UUID(0L, 0L)
    private val maxCompressedOarBytes = 150L * 1024L * 1024L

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

    private fun embeddedAssetIds(entries: Map<String, ByteArray>): Set<UUID> = entries.keys
        .filter { it.startsWith("assets/") }
        .map { key -> UUID.fromString(key.removePrefix("assets/").substringBefore('_')) }
        .toSet()

    private fun collectReferencedAssetIds(entries: Map<String, ByteArray>): Set<UUID> {
        val refs = LinkedHashSet<UUID>()
        val texEntryRx = Regex("<TextureEntry>([^<]+)</TextureEntry>")
        val sculptGuidRx = Regex("<SculptTexture><Guid>([^<]+)</Guid></SculptTexture>")
        val soundGuidRx = Regex("<SoundID><Guid>([^<]+)</Guid></SoundID>")
        val particleRx = Regex("<ParticleSystem>([^<]+)</ParticleSystem>")
        val extraParamsRx = Regex("<ExtraParams>([^<]+)</ExtraParams>")
        val mediaIdRx = Regex("<MediaID>([^<]+)</MediaID>")

        fun addIfReal(u: UUID?) {
            if (u != null && u != nullUuid && u != FaceAppearance.BLANK_ID && u != FaceAppearance.NULL_ID) {
                refs += u
            }
        }

        for ((name, bytes) in entries) {
            if (name.startsWith("objects/") && name.endsWith(".xml")) {
                val xml = bytes.toString(Charsets.UTF_8)
                for (m in texEntryRx.findAll(xml)) {
                    val te = TextureEntry.parse(Base64.Default.decode(m.groupValues[1]))
                    assertNotNull("TextureEntry in $name must parse", te)
                    addIfReal(te!!.default.textureId)
                    for (face in 0 until 8) addIfReal(te.face(face).textureId)
                }
                for (m in sculptGuidRx.findAll(xml)) {
                    addIfReal(UUID.fromString(m.groupValues[1]))
                }
                for (m in soundGuidRx.findAll(xml)) {
                    addIfReal(UUID.fromString(m.groupValues[1]))
                }
                for (m in particleRx.findAll(xml)) {
                    val parsed = ParticleParams.parse(Base64.Default.decode(m.groupValues[1]))
                    addIfReal(parsed?.textureId)
                }
                for (m in extraParamsRx.findAll(xml)) {
                    val raw = Base64.Default.decode(m.groupValues[1])
                    val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
                    val count = buf.get().toInt() and 0xFF
                    repeat(count) {
                        val type = buf.short.toInt() and 0xFFFF
                        val len = buf.int
                        val payload = ByteArray(len)
                        buf.get(payload)
                        when (type) {
                            0x30 -> {
                                val pbuf = ByteBuffer.wrap(payload)
                                addIfReal(UUID(pbuf.long, pbuf.long))
                            }

                            PARAMS_RENDER_MATERIAL -> {
                                parseRenderMaterialParams(payload).forEach { addIfReal(it) }
                            }
                        }
                    }
                }
            } else if (name.startsWith("landdata/") && name.endsWith(".xml")) {
                val xml = bytes.toString(Charsets.UTF_8)
                for (m in mediaIdRx.findAll(xml)) {
                    addIfReal(UUID.fromString(m.groupValues[1]))
                }
            } else if (name.startsWith("assets/") && name.endsWith("_prmat.dat")) {
                val mat = GltfMaterial.parseAsset(bytes)
                mat.textures.values.forEach { addIfReal(it) }
            }
        }
        return refs
    }

    private fun countAnimeshParts(entries: Map<String, ByteArray>): Int {
        val extraParamsRx = Regex("<ExtraParams>([^<]+)</ExtraParams>")
        var count = 0
        for ((name, bytes) in entries) {
            if (!name.startsWith("objects/") || !name.endsWith(".xml")) continue
            val xml = bytes.toString(Charsets.UTF_8)
            for (m in extraParamsRx.findAll(xml)) {
                val raw = Base64.Default.decode(m.groupValues[1])
                val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
                val blockCount = buf.get().toInt() and 0xFF
                repeat(blockCount) {
                    val type = buf.short.toInt() and 0xFFFF
                    val len = buf.int
                    val payload = ByteArray(len)
                    buf.get(payload)
                    if (type == ExtendedMeshFlags.EXTRA_PARAM_EXTENDED_MESH && ExtendedMeshFlags.isAnimesh(payload)) {
                        count++
                    }
                }
            }
        }
        return count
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

    @Test
    fun allCanonicalProfilesAreDeterministicCompactAndHaveZeroDanglingAssets() {
        val tempDir = Files.createTempDirectory("linkpoint-oar-profiles-test").toFile()
        try {
            for (profile in OarWorkloadProfile.CANONICAL) {
                val outA = File(tempDir, "${profile.cliName}-a.oar")
                val outB = File(tempDir, "${profile.cliName}-b.oar")
                val resA = buildWorkloadOar(OarBuildConfig(out = outA, profile = profile, seed = 4242L, regionIndex = 0))
                val resB = buildWorkloadOar(OarBuildConfig(out = outB, profile = profile, seed = 4242L, regionIndex = 0))

                assertEquals("Root object count must be deterministic for ${profile.cliName}", resA.rootObjectCount, resB.rootObjectCount)
                assertEquals("Total prim count must be deterministic for ${profile.cliName}", resA.totalPrimCount, resB.totalPrimCount)
                assertEquals("Asset count must be deterministic for ${profile.cliName}", resA.assetCount, resB.assetCount)
                assertTrue(
                    "Compressed OAR for ${profile.cliName} must be under 150 MB (was ${outA.length()} bytes)",
                    outA.length() in 1L until maxCompressedOarBytes,
                )

                val entriesA = readTarEntries(outA)
                val entriesB = readTarEntries(outB)
                assertEquals("Tar entry keys must match identically for ${profile.cliName}", entriesA.keys, entriesB.keys)
                for ((key, bytesA) in entriesA) {
                    assertArrayEquals("Tar entry payload mismatch for ${profile.cliName}:$key", bytesA, entriesB[key])
                }

                // Every referenced asset UUID must exist in assets/ inside the OAR.
                val embedded = embeddedAssetIds(entriesA)
                val referenced = collectReferencedAssetIds(entriesA)
                assertTrue("Profile ${profile.cliName} must reference at least one asset", referenced.isNotEmpty())
                val missing = referenced - embedded
                assertTrue("Profile ${profile.cliName} has dangling asset references: $missing", missing.isEmpty())

                // Verify every embedded J2K texture decodes cleanly.
                for ((entryName, payload) in entriesA) {
                    if (entryName.startsWith("assets/") && entryName.endsWith("_texture.jp2")) {
                        val decoded = J2kDecoder.decode(payload)
                        assertTrue("Decoded J2K $entryName must have positive dimensions", decoded.width > 0 && decoded.height > 0)
                    }
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun canonicalProfilesMeetExpectedCountsAndFeatureInvariants() {
        val tempDir = Files.createTempDirectory("linkpoint-oar-invariants-test").toFile()
        try {
            // 1. Sparse baseline
            val sparseFile = File(tempDir, "sparse.oar")
            val sparseRes = buildWorkloadOar(OarBuildConfig(sparseFile, OarWorkloadProfile.SPARSE_BASELINE, seed = 1337L))
            assertEquals(12, sparseRes.rootObjectCount)
            assertEquals(14, sparseRes.totalPrimCount)
            assertEquals(3, sparseRes.assetCount)

            // 2. Dense PBR: high object count, multi-LOD meshes, and glTF PBR materials
            val denseFile = File(tempDir, "dense.oar")
            val denseRes = buildWorkloadOar(OarBuildConfig(denseFile, OarWorkloadProfile.DENSE_PBR, seed = 1337L))
            assertEquals(120, denseRes.rootObjectCount)
            assertEquals(160, denseRes.totalPrimCount)
            val denseEntries = readTarEntries(denseFile)
            val denseMeshes = denseEntries.filterKeys { it.startsWith("assets/") && it.endsWith("_mesh.llmesh") }
            assertEquals(4, denseMeshes.size)
            for ((name, bytes) in denseMeshes) {
                for (lod in listOf("high_lod", "medium_lod", "low_lod", "lowest_lod")) {
                    val decoded = LlMesh.decode(bytes, preferred = lod)
                    assertEquals("Expected $lod in $name", lod, decoded.lod)
                    assertTrue("Expected triangles in $name:$lod", decoded.faces.sumOf { it.indices.size / 3 } > 0)
                }
            }
            val denseMaterials = denseEntries.filterKeys { it.startsWith("assets/") && it.endsWith("_prmat.dat") }
            assertEquals(6, denseMaterials.size)
            for ((name, bytes) in denseMaterials) {
                val mat = GltfMaterial.parseAsset(bytes)
                assertTrue("Expected PBR textures in $name", mat.textures.isNotEmpty())
            }

            // 3. Crowded avatars: rigged meshes with known joints + Animesh objects
            val crowdFile = File(tempDir, "crowd.oar")
            val crowdRes = buildWorkloadOar(OarBuildConfig(crowdFile, OarWorkloadProfile.CROWDED_AVATARS, seed = 1337L))
            assertEquals(23, crowdRes.rootObjectCount)
            val crowdEntries = readTarEntries(crowdFile)
            assertEquals("Expected 8 Animesh objects in crowded-avatars", 8, countAnimeshParts(crowdEntries))
            val crowdMeshes = crowdEntries.filterKeys { it.startsWith("assets/") && it.endsWith("_mesh.llmesh") }
            assertEquals(4, crowdMeshes.size)
            for ((name, bytes) in crowdMeshes) {
                val decoded = LlMesh.decode(bytes)
                assertTrue("Expected skinned mesh for $name", decoded.hasSkin)
                assertNotNull("Expected decoded skin for $name", decoded.skin)
                assertTrue("Expected standard avatar joints for $name", decoded.skin!!.unknownJoints.isEmpty())
            }

            // 4. Teleport churn: region-disjoint textures across region indices 0, 1, 2 and distinct across seeds
            val churn0 = File(tempDir, "churn-0.oar")
            val churn1 = File(tempDir, "churn-1.oar")
            val churn2 = File(tempDir, "churn-2.oar")
            val churn0OtherSeed = File(tempDir, "churn-0-seed99.oar")
            val r0 = buildWorkloadOar(OarBuildConfig(churn0, OarWorkloadProfile.TELEPORT_CHURN, seed = 1337L, regionIndex = 0))
            val r1 = buildWorkloadOar(OarBuildConfig(churn1, OarWorkloadProfile.TELEPORT_CHURN, seed = 1337L, regionIndex = 1))
            val r2 = buildWorkloadOar(OarBuildConfig(churn2, OarWorkloadProfile.TELEPORT_CHURN, seed = 1337L, regionIndex = 2))
            val _ = buildWorkloadOar(OarBuildConfig(churn0OtherSeed, OarWorkloadProfile.TELEPORT_CHURN, seed = 99L, regionIndex = 0))
            assertEquals(29, r0.rootObjectCount)
            assertEquals(29, r1.rootObjectCount)
            assertEquals(29, r2.rootObjectCount)

            fun texIds(f: File): Set<UUID> = readTarEntries(f).keys
                .filter { it.startsWith("assets/") && it.endsWith("_texture.jp2") }
                .map { UUID.fromString(it.removePrefix("assets/").substringBefore('_')) }
                .toSet()

            val t0 = texIds(churn0)
            val t1 = texIds(churn1)
            val t2 = texIds(churn2)
            val t0Other = texIds(churn0OtherSeed)
            assertEquals(28, t0.size)
            assertEquals(28, t1.size)
            assertEquals(28, t2.size)
            assertTrue("Region 0 and Region 1 textures must be disjoint", (t0 intersect t1).isEmpty())
            assertTrue("Region 1 and Region 2 textures must be disjoint", (t1 intersect t2).isEmpty())
            assertTrue("Region 0 and Region 2 textures must be disjoint", (t0 intersect t2).isEmpty())
            assertNotEquals("Different seeds must produce distinct texture UUIDs", t0, t0Other)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun parseOarArgsSupportsProfilesSeedRegionIndexAndLegacyPositional() {
        val legacy = parseOarArgs(arrayOf("/tmp/legacy.oar"))
        assertEquals(OarWorkloadProfile.DEFAULT, legacy.profile)
        assertEquals(File("/tmp/legacy.oar"), legacy.out)
        assertEquals(DEFAULT_OAR_SEED, legacy.seed)
        assertEquals(0, legacy.regionIndex)

        val configured =
            parseOarArgs(
                arrayOf("--profile", "teleport-churn", "--seed", "9001", "--region-index", "2", "--output", "/tmp/churn-2.oar"),
            )
        assertEquals(OarWorkloadProfile.TELEPORT_CHURN, configured.profile)
        assertEquals(9001L, configured.seed)
        assertEquals(2, configured.regionIndex)
        assertEquals(File("/tmp/churn-2.oar"), configured.out)
        assertFalse(OarWorkloadProfile.CANONICAL.contains(OarWorkloadProfile.DEFAULT))
    }
}
