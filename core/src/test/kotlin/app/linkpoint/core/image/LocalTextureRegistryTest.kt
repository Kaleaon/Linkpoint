package app.linkpoint.core.image

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.MaterialWriter
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class LocalTextureRegistryTest {

    private fun solidRgba(width: Int, height: Int, r: Int = 200, g: Int = 100, b: Int = 50, a: Int = 255): ByteArray {
        val out = ByteArray(width * height * 4)
        for (i in 0 until width * height) {
            val base = i * 4
            out[base] = r.toByte()
            out[base + 1] = g.toByte()
            out[base + 2] = b.toByte()
            out[base + 3] = a.toByte()
        }
        return out
    }

    @Test
    fun `synthetic local texture UUIDs are recognized statelessly and enforce power-of-two caps`() {
        val registry = LocalTextureRegistry()
        val (entry, evicted) = registry.register(
            displayName = "Brick Wall",
            width = 64,
            height = 64,
            rgbaBottomUp = solidRgba(64, 64),
            hasAlpha = false,
            pngBytes = byteArrayOf(1, 2, 3, 4),
        )
        assertTrue(evicted.isEmpty())
        assertTrue(LocalTextureRegistry.isLocalTextureId(entry.id))
        assertFalse(LocalTextureRegistry.isLocalTextureId(UUID.randomUUID()))
        assertNotNull(registry.resolveTextureData(entry.id))
        assertEquals(64, entry.textureData.width)
        assertEquals(64, entry.textureData.height)
        assertFalse(entry.textureData.isTopDown)
        assertTrue(entry.textureData.levels.size > 1)

        // Non-power-of-two and > 1024 px are rejected.
        var threwNonPot = false
        try {
            val _ = registry.register("Bad", 100, 100, solidRgba(100, 100), false, ByteArray(0))
        } catch (_: IllegalArgumentException) {
            threwNonPot = true
        }
        assertTrue("Non-power-of-two dimensions must be rejected", threwNonPot)

        var threwOversized = false
        try {
            val _ = registry.register("Huge", 2048, 2048, ByteArray(2048 * 2048 * 4), false, ByteArray(0))
        } catch (_: IllegalArgumentException) {
            threwOversized = true
        }
        assertTrue("Dimensions above 1024 px must be rejected", threwOversized)
    }

    @Test
    fun `sanitizeForSimulator strips synthetic local texture UUIDs from ObjectImage TextureEntry`() {
        val registry = LocalTextureRegistry()
        val (localEntry, _) = registry.register(
            displayName = "Test Tile",
            width = 32,
            height = 32,
            rgbaBottomUp = solidRgba(32, 32),
            hasAlpha = false,
            pngBytes = byteArrayOf(9, 8, 7),
        )
        val serverDefaultId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val serverFace2Id = UUID.fromString("66666666-7777-8888-9999-aaaaaaaaaaaa")
        val localId = 42L

        assertTrue(registry.bindFace(localId, 2, localEntry.id, serverFace2Id))

        val localTextureEntry = TextureEntry(
            default = FaceAppearance(
                textureId = serverDefaultId,
                color = floatArrayOf(1f, 1f, 1f, 1f),
                repeatU = 1f,
                repeatV = 1f,
                glow = 0f,
            ),
            faces = mapOf(
                2 to FaceAppearance(
                    textureId = localEntry.id,
                    color = floatArrayOf(1f, 1f, 1f, 1f),
                    repeatU = 3f,
                    repeatV = 2f,
                    glow = 0f,
                    offsetU = 0.25f,
                ),
            ),
        )
        assertTrue(LocalTextureRegistry.containsSyntheticUuid(localTextureEntry))

        val sanitized = registry.sanitizeForSimulator(localId, localTextureEntry)
        assertFalse(
            "Sanitized ObjectImage TextureEntry must never contain synthetic local UUIDs",
            LocalTextureRegistry.containsSyntheticUuid(sanitized),
        )
        assertEquals(serverDefaultId, sanitized.default.textureId)
        assertEquals(serverFace2Id, sanitized.face(2).textureId)
        // Non-texture face edits (repeat/offset) are preserved for the simulator.
        assertEquals(3f, sanitized.face(2).repeatU, 0.001f)
        assertEquals(0.25f, sanitized.face(2).offsetU, 0.001f)
    }

    @Test
    fun `MaterialWriter rejects synthetic local texture UUIDs in ModifyMaterialParams`() {
        val registry = LocalTextureRegistry()
        val (localEntry, _) = registry.register(
            displayName = "PBR Test",
            width = 16,
            height = 16,
            rgbaBottomUp = solidRgba(16, 16),
            hasAlpha = false,
            pngBytes = byteArrayOf(1),
        )
        var httpPosts = 0
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, ByteArray(0), emptyMap())

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                httpPosts += 1
                return HttpResponse(200, ByteArray(0), emptyMap())
            }
        }
        val writer = MaterialWriter(http = http, capability = { "https://sim.example/cap" })
        val objId = UUID.randomUUID()

        assertFalse(
            "MaterialWriter.queueApply must reject synthetic local UUID",
            writer.queueApply(objId, 0, localEntry.id),
        )
        assertFalse(
            "MaterialWriter.queueModify must reject glTF JSON embedding a synthetic local UUID",
            writer.queueModify(objId, 0, """{"images":[{"uri":"${localEntry.id}"}]}"""),
        )
        assertEquals(0, writer.pendingCount)
        assertTrue(writer.queueApply(objId, 0, UUID.randomUUID()))
        assertEquals(1, writer.pendingCount)
        assertEquals(0, httpPosts)
    }

    @Test
    fun `TextureFetcher resolves synthetic local texture UUIDs without network calls`() {
        val registry = LocalTextureRegistry()
        val (localEntry, _) = registry.register(
            displayName = "Stone",
            width = 32,
            height = 32,
            rgbaBottomUp = solidRgba(32, 32),
            hasAlpha = false,
            pngBytes = byteArrayOf(1, 2),
        )
        var httpCalls = 0
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                httpCalls += 1
                error("Should never fetch synthetic local texture over HTTP")
            }

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                httpCalls += 1
                error("Should never POST for synthetic local texture")
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val fetcher = TextureFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim.example/gettexture" },
                localTextureResolver = registry::resolveTextureData,
            )
            assertTrue(fetcher.request(localEntry.id, usage = TextureUsage.SRGB_COLOR))
            assertTrue(fetcher.hasAny(localEntry.id))
            val resolved = fetcher.peek(localEntry.id, TextureUsage.SRGB_COLOR)
            assertNotNull(resolved)
            assertEquals(32, resolved!!.width)
            assertFalse(fetcher.requestMip(localEntry.id))
            assertEquals(0, httpCalls)

            // Evict / clear: subsequent lookup returns null without network calls.
            val cleared = registry.clear()
            assertTrue(localEntry.id in cleared)
            assertNull(fetcher.peek(localEntry.id))
            assertFalse(fetcher.request(localEntry.id))
            assertEquals(0, httpCalls)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `promoteTexture removes local override and returns affected prim faces`() {
        val registry = LocalTextureRegistry()
        val (localEntry, _) = registry.register(
            displayName = "Wood",
            width = 16,
            height = 16,
            rgbaBottomUp = solidRgba(16, 16),
            hasAlpha = false,
            pngBytes = byteArrayOf(4, 5, 6),
        )
        val origId = UUID.randomUUID()
        val serverAssetId = UUID.randomUUID()
        assertTrue(registry.bindFace(101L, 0, localEntry.id, origId))
        assertTrue(registry.bindFace(101L, 1, localEntry.id, origId))

        val promoted = registry.promoteTexture(localEntry.id, serverAssetId)
        assertEquals(2, promoted.size)
        assertTrue(promoted.all { it.localId == 101L && it.serverAssetId == serverAssetId })
        assertNull(registry.get(localEntry.id))
        assertNull(registry.bindingForFace(101L, 0))
    }

    @Test
    fun `ViewerSession clears local textures on disconnect logout`() = runTest {
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, ByteArray(0), emptyMap())

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, ByteArray(0), emptyMap())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val session = app.linkpoint.core.createTestViewerSession(http = http, scope = scope)
            val (entry, _) = session.localTextures.register(
                displayName = "Session Local",
                width = 16,
                height = 16,
                rgbaBottomUp = solidRgba(16, 16),
                hasAlpha = false,
                pngBytes = byteArrayOf(7),
            )
            assertEquals(1, session.localTextures.size)
            assertTrue(session.localTextures.bindFace(55L, 0, entry.id, Llsd.NIL_UUID))

            val cleared = session.clearLocalTextures()
            assertTrue(entry.id in cleared)
            assertEquals(0, session.localTextures.size)
            assertNull(session.localTextures.bindingForFace(55L, 0))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `ViewerSession configures LocalTextureRegistry caps from DeviceTier and scales 1024px to 256px on CONSTRAINED`() = runTest {
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, ByteArray(0), emptyMap())

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, ByteArray(0), emptyMap())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val constrainedSession = app.linkpoint.core.createTestViewerSession(
                http = http,
                scope = scope,
                deviceTier = DeviceTier.CONSTRAINED,
            )
            assertEquals(256, constrainedSession.localTextures.maxDimension)
            assertEquals(LocalTextureRegistry.CONSTRAINED_MAX_ENTRIES, constrainedSession.localTextures.maxEntries)
            assertEquals(LocalTextureRegistry.CONSTRAINED_MAX_TOTAL_BYTES, constrainedSession.localTextures.maxTotalBytes)

            val (scaledEntry, _) = constrainedSession.localTextures.register(
                displayName = "Large Photo",
                width = 1024,
                height = 1024,
                rgbaBottomUp = solidRgba(1024, 1024),
                hasAlpha = false,
            )
            assertEquals(256, scaledEntry.width)
            assertEquals(256, scaledEntry.height)
            assertEquals(256, scaledEntry.textureData.width)
            assertEquals(256, scaledEntry.textureData.height)
            assertTrue(
                "Constrained totalResidentBytes (${constrainedSession.localTextures.totalResidentBytes}) must stay <= 4 MiB",
                constrainedSession.localTextures.totalResidentBytes <= LocalTextureRegistry.CONSTRAINED_MAX_TOTAL_BYTES,
            )

            val standardSession = app.linkpoint.core.createTestViewerSession(
                http = http,
                scope = scope,
                deviceTier = DeviceTier.STANDARD,
            )
            assertEquals(1024, standardSession.localTextures.maxDimension)
            assertEquals(LocalTextureRegistry.DEFAULT_MAX_ENTRIES, standardSession.localTextures.maxEntries)
            assertEquals(LocalTextureRegistry.DEFAULT_MAX_TOTAL_BYTES, standardSession.localTextures.maxTotalBytes)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `residentBytes includes pngBytes and triggers eviction when budget is exceeded`() {
        val maxBytes = 100_000L
        val registry = LocalTextureRegistry(
            maxEntries = 16,
            maxTotalPixelBytes = maxBytes,
            maxDimension = 256,
        )
        val largePng = ByteArray(60_000) { 0x2A }
        val (first, evicted1) = registry.register(
            displayName = "First",
            width = 16,
            height = 16,
            rgbaBottomUp = solidRgba(16, 16),
            hasAlpha = false,
            pngBytes = largePng,
        )
        assertTrue(evicted1.isEmpty())
        assertEquals(first.pixelBytes + largePng.size.toLong(), first.residentBytes)
        assertEquals(first.residentBytes, registry.totalResidentBytes)

        val (second, evicted2) = registry.register(
            displayName = "Second",
            width = 16,
            height = 16,
            rgbaBottomUp = solidRgba(16, 16),
            hasAlpha = false,
            pngBytes = largePng,
        )
        assertEquals(listOf(first.id), evicted2)
        assertEquals(1, registry.size)
        assertNotNull(registry.get(second.id))
        assertTrue(
            "Total resident bytes (${registry.totalResidentBytes}) must stay <= $maxBytes",
            registry.totalResidentBytes <= maxBytes,
        )
    }

    @Test
    fun `trimMemory normal halves budget and aggressive clears all while restoring bound faces locally`() = runTest {
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, ByteArray(0), emptyMap())

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, ByteArray(0), emptyMap())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val session = app.linkpoint.core.createTestViewerSession(
                http = http,
                scope = scope,
                deviceTier = DeviceTier.CONSTRAINED,
            )
            val originalServerTex = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
            val primLocalId = 777L
            val initialTe = TextureEntry(
                default = FaceAppearance(originalServerTex, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                faces = mapOf(
                    0 to FaceAppearance(originalServerTex, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                    1 to FaceAppearance(originalServerTex, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                ),
            )
            session.scene.putForTest(
                SimObject(
                    localId = primLocalId,
                    fullId = UUID.randomUUID(),
                    parentId = 0L,
                    position = Vec3(128f, 128f, 25f),
                    scale = Vec3(1f, 1f, 1f),
                    textures = initialTe,
                ),
            )

            // Register 6 entries (CONSTRAINED maxEntries = 8 -> normal trim halves to 4 entries).
            val entries = (0 until 6).map { idx ->
                val (e, _) = session.localTextures.register(
                    displayName = "Tex $idx",
                    width = 64,
                    height = 64,
                    rgbaBottomUp = solidRgba(64, 64),
                    hasAlpha = false,
                )
                e
            }
            // Bind oldest entry to face 0 and newest entry to face 1.
            assertTrue(session.localTextures.bindFace(primLocalId, 0, entries.first().id, originalServerTex))
            assertTrue(session.localTextures.bindFace(primLocalId, 1, entries.last().id, originalServerTex))
            session.scene.updateObjectLocal(primLocalId) { obj ->
                val te = obj.textures!!
                obj.copy(
                    textures = te
                        .withFace(0, te.face(0).copy(textureId = entries.first().id))
                        .withFace(1, te.face(1).copy(textureId = entries.last().id)),
                )
            }

            // Normal trim halves maxEntries (8 -> 4), evicting the 2 oldest entries and restoring face 0.
            val normalEvicted = session.trimLocalTextures(aggressive = false)
            assertEquals(listOf(entries[0].id, entries[1].id), normalEvicted)
            assertEquals(4, session.localTextures.size)
            assertEquals(originalServerTex, session.scene.get(primLocalId)!!.textures!!.face(0).textureId)
            assertEquals(entries.last().id, session.scene.get(primLocalId)!!.textures!!.face(1).textureId)

            // Aggressive trim clears all remaining local textures and restores face 1 locally.
            val aggressiveEvicted = session.trimLocalTextures(aggressive = true)
            assertEquals(4, aggressiveEvicted.size)
            assertEquals(0, session.localTextures.size)
            assertEquals(originalServerTex, session.scene.get(primLocalId)!!.textures!!.face(1).textureId)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `TextureFetcher peek caps local textures to maxDimension and applies block compression when enabled`() {
        val registry = LocalTextureRegistry()
        val (localEntry, _) = registry.register(
            displayName = "HiRes Brick",
            width = 512,
            height = 512,
            rgbaBottomUp = solidRgba(512, 512),
            hasAlpha = false,
        )
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, ByteArray(0), emptyMap())

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, ByteArray(0), emptyMap())
        }
        var compressCalls = 0
        var lastCompressedWidth = 0
        val fakeCompressor = TextureBlockCompressor { _, width, height, _, _ ->
            compressCalls += 1
            lastCompressedWidth = width
            listOf(ByteArray(((width + 3) / 4) * ((height + 3) / 4) * 8))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val fetcher = TextureFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim.example/gettexture" },
                maxDimension = 256,
                initialCompressionProfile = TextureCompressionProfile(
                    opaqueFormat = TexturePixelFormat.ETC2_RGB8,
                    alphaFormat = TexturePixelFormat.ETC2_EAC_RGBA8,
                ),
                blockCompressor = fakeCompressor,
                localTextureResolver = registry::resolveTextureData,
            )
            val resolved = fetcher.peek(localEntry.id, TextureUsage.SRGB_COLOR)
            assertNotNull(resolved)
            assertEquals(256, resolved!!.width)
            assertEquals(256, resolved.height)
            assertEquals(TexturePixelFormat.ETC2_RGB8, resolved.pixelFormat)
            assertTrue(resolved.isTopDown)
            assertEquals(256, lastCompressedWidth)
            assertEquals(1, compressCalls)

            // Repeated peek hits prepared cache without re-compressing.
            val resolvedAgain = fetcher.peek(localEntry.id, TextureUsage.SRGB_COLOR)
            assertEquals(resolved, resolvedAgain)
            assertEquals(1, compressCalls)
        } finally {
            scope.cancel()
        }
    }
}
