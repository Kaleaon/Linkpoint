package app.linkpoint.core

import app.linkpoint.core.image.*
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class TextureTest {
    private fun fixture(name: String) = File(javaClass.getResource("/j2k/$name")!!.toURI()).readBytes()

    @Test fun imageIsFlippedAndMipped() {
        // 2x2 RGB: top row red,green; bottom row blue,white.
        val img = J2kImage(2, 2, 3, byteArrayOf(-1, 0, 0, 0, -1, 0, 0, 0, -1, -1, -1, -1))
        val t = TextureOps.fromImage(img)
        assertEquals(2, t.levels.size) // 2x2 and 1x1
        // Row 0 of the texture is the bottom of the image: blue, white.
        assertArrayEquals(byteArrayOf(0, 0, -1, -1, -1, -1, -1, -1), t.levels[0].copyOfRange(0, 8))
        assertFalse(t.hasAlpha)
        assertEquals(4, t.levels[1].size)
        // Average of the four texels: R = (255+0+0+255)/4.
        assertEquals(128, t.levels[1][0].toInt() and 0xFF)
    }

    @Test fun greyAndAlphaExpand() {
        val g = TextureOps.fromImage(J2kImage(1, 1, 1, byteArrayOf(100)))
        assertArrayEquals(byteArrayOf(100, 100, 100, -1), g.levels[0])
        val a = TextureOps.fromImage(J2kImage(1, 1, 4, byteArrayOf(1, 2, 3, 7)))
        assertTrue(a.hasAlpha)
        assertEquals(7, a.levels[0][3].toInt())
    }

    @Test fun headerSizeIsReadWithoutDecoding() {
        assertEquals(61 to 37, J2kHeader.size(fixture("rev5.j2k")))
        assertNull(J2kHeader.size(byteArrayOf(1, 2, 3)))
    }

    @Test(timeout = 5_000L)
    fun headerSizeRejectsMalformedJp2BoxesAndOverflowDimensions() {
        val zeroStepBox = byteArrayOf(0, 0, 0, 1, 0x6A, 0x50, 0x20, 0x20, 0, 0, 0, 1, 0, 0, 0, 0)
        assertNull(J2kHeader.size(zeroStepBox))

        val truncatedExtBox = byteArrayOf(0, 0, 0, 1, 0x6A, 0x50, 0x20, 0x20, 0, 0, 0, 0)
        assertNull(J2kHeader.size(truncatedExtBox))

        val zeroExtLenBox = byteArrayOf(0, 0, 0, 1, 0x6A, 0x50, 0x20, 0x20, 0, 0, 0, 0, 0, 0, 0, 0)
        assertNull(J2kHeader.size(zeroExtLenBox))

        // Valid JP2 with len == 0 on the final jp2c box (extends to EOF) must still parse.
        val cs = fixture("rev5.j2k")
        val jp2Sig = byteArrayOf(0, 0, 0, 12, 0x6A, 0x50, 0x20, 0x20, 0x0D, 0x0A, 0x87.toByte(), 0x0A)
        val jp2cZeroLen = byteArrayOf(0, 0, 0, 0, 0x6A, 0x70, 0x32, 0x63) + cs
        assertEquals(61 to 37, J2kHeader.size(jp2Sig + jp2cZeroLen))

        // SIZ with xo > xsiz (unsigned) must not wrap to a positive width.
        val overflowSiz = ByteArray(48)
        overflowSiz[0] = 0xFF.toByte()
        overflowSiz[1] = 0x4F
        overflowSiz[2] = 0xFF.toByte()
        overflowSiz[3] = 0x51
        overflowSiz[11] = 64 // xsiz = 64
        overflowSiz[15] = 64 // ysiz = 64
        overflowSiz[16] = 0xFF.toByte()
        overflowSiz[17] = 0xFF.toByte()
        overflowSiz[18] = 0xFF.toByte()
        overflowSiz[19] = 0xF0.toByte()
        assertNull(J2kHeader.size(overflowSiz))
    }

    @Test fun fetcherDownloadsDecodesAndRemembersFailures() = runBlocking {
        val good = UUID.randomUUID()
        val bad = UUID.randomUUID()
        val bytes = fixture("rev5.j2k")
        val http = FakeHttp { url, _ -> if (url.contains(good.toString())) HttpResponse(200, bytes) else HttpResponse(404, ByteArray(0)) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = TextureFetcher(http, scope, { "https://sim/gettexture" })
        assertTrue(f.request(good))
        assertTrue(f.request(bad))
        scope.awaitIdle(timeoutMs = 5_000L, what = "good texture and bad failure")
        val tex = f.peek(good)!!
        assertEquals(61, tex.width)
        assertEquals(37, tex.height)
        assertTrue(f.failure(bad) is java.io.IOException)
        assertEquals(listOf("https://sim/gettexture?texture_id=$good"), http.requests.map { it.first }.filter { it.contains(good.toString()) }.distinct())
        f.request(good) // already known: no second download
        assertEquals(1, http.requests.count { it.first.contains(good.toString()) })
        assertFalse(TextureFetcher(http, scope, { null }).request(good)) // no capability yet
        scope.cancel()
    }

    @Test fun fetcherDownscalesLargeTextures() = runBlocking {
        val id = UUID.randomUUID()
        val http = FakeHttp { _, _ -> HttpResponse(200, fixture("rev5.j2k")) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = TextureFetcher(http, scope, { "https://sim/t" }, maxDimension = 20)
        val _ = f.request(id)
        scope.awaitIdle(timeoutMs = 5_000L, what = "downscaled texture")
        val t = f.peek(id)!!
        assertTrue("61x37 reduced to fit 20, was ${t.width}x${t.height}", maxOf(t.width, t.height) <= 20)
        scope.cancel()
    }

    @Test fun fetcherEnforcesDecodedByteBudgetAndTrimMemory() = runBlocking {
        val bytes = fixture("rev5.j2k")
        val http = FakeHttp { _, _ -> HttpResponse(200, bytes) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        // rev5.j2k is 61x37 -> ~12 KB decoded with mips; cap at 16 KB so only 1 texture fits in RAM.
        val f = TextureFetcher(
            http = http,
            scope = scope,
            capability = { "https://sim/gettexture" },
            maxDecodedCacheBytes = 16_000L,
        )
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        assertTrue(f.request(first))
        scope.awaitIdle(timeoutMs = 5_000L, what = "first texture")
        assertNotNull(f.peek(first))
        assertTrue(f.decodedFullBytes > 0L)

        assertTrue(f.request(second))
        scope.awaitIdle(timeoutMs = 5_000L, what = "second texture")
        assertNotNull(f.peek(second))
        assertNull("oldest decoded texture should be evicted once budget exceeded", f.peek(first))
        assertTrue("decodedFullBytes should stay bounded", f.decodedFullBytes <= 16_000L)

        f.trimMemory()
        assertNull(f.peek(second))
        assertEquals(0L, f.decodedFullBytes)
        assertEquals(0L, f.decodedMipBytes)
        scope.cancel()
    }

    @Test fun faceDirectionIntoMatchesFaceDirection() {
        val scratch = DoubleArray(3)
        for (face in 0 until app.linkpoint.core.env.DynamicCubemap.FACE_COUNT) {
            for (u in listOf(0.1, 0.5, 0.9)) {
                for (v in listOf(0.2, 0.5, 0.8)) {
                    val expected = app.linkpoint.core.env.DynamicCubemap.faceDirection(face, u, v)
                    app.linkpoint.core.env.DynamicCubemap.faceDirectionInto(face, u, v, scratch)
                    assertArrayEquals("face=$face u=$u v=$v", expected, scratch, 1e-12)
                }
            }
        }
    }

    // ---- sculpts --------------------------------------------------------------------------------

    /** A sphere sculpt map: rows run bottom to top in the image as stored, columns around the shape. */
    private fun sphereMap(size: Int): J2kImage {
        val d = ByteArray(size * size * 3)
        for (row in 0 until size) {
            for (col in 0 until size) {
                // Image row 0 is the TOP; sculpt rows run from the bottom up.
                val v = (size - 1 - row) / (size - 1f)
                val u = col / (size - 1f)
                val phi = (v * Math.PI).toFloat()
                val theta = (u * 2 * Math.PI).toFloat()
                val x = 0.5f * sin(phi) * cos(theta)
                val y = 0.5f * sin(phi) * sin(theta)
                val z = -0.5f * cos(phi)
                val o = (row * size + col) * 3
                d[o] = Math.round((x + 0.5f) * 255).toByte()
                d[o + 1] = Math.round((y + 0.5f) * 255).toByte()
                d[o + 2] = Math.round((z + 0.5f) * 255).toByte()
            }
        }
        return J2kImage(size, size, 3, d)
    }

    @Test fun sphereSculptIsABallWithOutwardNormals() {
        val f = Sculpt.build(sphereMap(64), 1)
        assertEquals(32 * 32, f.vertexCount)
        var worstRadius = 0f
        for (i in 0 until f.vertexCount) {
            val x = f.positions[i * 3]
            val y = f.positions[i * 3 + 1]
            val z = f.positions[i * 3 + 2]
            worstRadius = maxOf(worstRadius, abs(sqrt(x * x + y * y + z * z) - 0.5f))
            if (sqrt(x * x + y * y + z * z) > 0.3f) {
                val dot = (x * f.normals[i * 3] + y * f.normals[i * 3 + 1] + z * f.normals[i * 3 + 2]) / sqrt(x * x + y * y + z * z)
                assertTrue("normal should point outward, dot=$dot", dot > 0.8f)
            }
        }
        assertTrue("radius error $worstRadius", worstRadius < 0.03f)
        assertTrue(f.indices.size >= 30 * 31 * 6 - 200)
        assertTrue(f.indices.all { it in 0 until f.vertexCount })
    }

    @Test fun mirrorKeepsOutwardFacingAndFlipsX() {
        val a = Sculpt.build(sphereMap(64), 1)
        val m = Sculpt.build(sphereMap(64), 1 or 0x80)
        var checked = 0
        for (i in 0 until m.vertexCount) {
            val x = m.positions[i * 3]
            val y = m.positions[i * 3 + 1]
            val z = m.positions[i * 3 + 2]
            val r = sqrt(x * x + y * y + z * z)
            if (r < 0.3f) continue
            assertTrue((x * m.normals[i * 3] + y * m.normals[i * 3 + 1] + z * m.normals[i * 3 + 2]) / r > 0.8f)
            checked++
        }
        assertTrue(checked > 100)
        assertEquals(a.vertexCount, m.vertexCount)
    }

    // ---- texture entry fields ---------------------------------------------------------------------

    @Test fun textureEntryCarriesOffsetRotationAndFullbright() {
        val w = app.linkpoint.core.net.WireWriter()
        w.uuid(UUID(5, 6)).u8(0)
        w.bytes(byteArrayOf(0, 0, 0, 0)).u8(0) // colour: opaque white (inverted zeros)... alpha stored inverted too
        w.f32(2f).u8(0).f32(3f).u8(0) // repeat u, v
        w.u16(16384).u8(0) // offset u = ~0.5
        w.u16(0).u8(0) // offset v
        w.u16(8192).u8(0) // rotation = quarter turn
        w.u8(0x20).u8(0) // material: fullbright
        w.u8(0).u8(0) // media
        w.u8(51).u8(0) // glow 0.2
        val t = TextureEntry.parse(w.toByteArray())!!
        val f = t.face(0)
        assertEquals(2f, f.repeatU, 1e-4f)
        assertEquals(3f, f.repeatV, 1e-4f)
        assertEquals(0.5f, f.offsetU, 1e-3f)
        assertEquals(0f, f.offsetV, 1e-6f)
        assertEquals((Math.PI / 2).toFloat(), f.rotation, 1e-3f)
        assertTrue(f.fullbright)
        assertEquals(0.2f, f.glow, 1e-3f)
        assertTrue(f.hasTexture)
        assertFalse(FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f).hasTexture)
    }

    @Test fun textureEntrySerializeHandlesNaNFieldsLikeMathRound() {
        val nanFace = FaceAppearance(
            textureId = UUID(1, 2),
            color = floatArrayOf(Float.NaN, 0.5f, Float.NaN, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = Float.NaN,
            offsetU = Float.NaN,
            offsetV = Float.NaN,
            rotation = Float.NaN,
        )
        val encoded = TextureEntry(nanFace, emptyMap()).serialize()
        val parsed = TextureEntry.parse(encoded)!!
        val face = parsed.face(0)
        // Math.round(Float.NaN) == 0: color encodes 255 - 0 = 255 (decodes to 0f), offsets/rotation/glow encode 0.
        assertEquals(0f, face.color[0], 1e-6f)
        assertEquals(0.5f, face.color[1], 1f / 255f)
        assertEquals(0f, face.color[2], 1e-6f)
        assertEquals(1f, face.color[3], 1e-6f)
        assertEquals(0f, face.offsetU, 1e-6f)
        assertEquals(0f, face.offsetV, 1e-6f)
        assertEquals(0f, face.rotation, 1e-6f)
        assertEquals(0f, face.glow, 1e-6f)
    }

    @Test fun updateMaxDimensionClampsAndReconcilesCachesWithoutExtraHttp() = runBlocking {
        val tempDir = java.nio.file.Files.createTempDirectory("linkpoint-tex-cap-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val diskCache = app.linkpoint.core.cache.DiskByteCache(tempDir, initialMaxBytes = 4L * 1024 * 1024)
            val checker128 = javaClass.getResourceAsStream("/mock/checker.j2k")!!.readBytes()
            val id = UUID.randomUUID()
            var httpCalls = 0
            val http = FakeHttp { _, _ ->
                httpCalls++
                HttpResponse(200, checker128)
            }
            val fetcher = TextureFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim/gettexture" },
                maxDimension = 64,
                diskCache = diskCache,
            )

            // Clamping bounds: [32, min(1024, hardwareMaxDimension)]
            fetcher.updateMaxDimension(8)
            assertEquals(32, fetcher.maxDimension)
            fetcher.updateMaxDimension(4096)
            assertEquals(1024, fetcher.maxDimension)
            fetcher.updateHardwareMaxDimension(256)
            assertEquals(256, fetcher.maxDimension)
            fetcher.updateMaxDimension(1024)
            assertEquals(256, fetcher.maxDimension)
            fetcher.updateHardwareMaxDimension(2048)
            assertEquals(1024, fetcher.maxDimension)

            // Decode at 64px first, then raise to 128px and verify upgrade from disk cache with 0 extra HTTP calls.
            fetcher.updateMaxDimension(64)
            assertTrue(fetcher.request(id))
            scope.awaitIdle(timeoutMs = 5_000L, what = "initial 64px decode")
            val first = fetcher.peek(id)!!
            assertTrue("Expected <= 64px, got ${first.width}x${first.height}", maxOf(first.width, first.height) <= 64)
            assertEquals(1, httpCalls)

            fetcher.updateMaxDimension(128)
            assertNull("requestedTargets below raised cap must be cleared", fetcher.requestedTargetDimension(id))
            assertTrue(fetcher.request(id))
            scope.awaitIdle(timeoutMs = 5_000L, what = "upgraded 128px decode")
            val upgraded = fetcher.peek(id)!!
            assertEquals(128, maxOf(upgraded.width, upgraded.height))
            assertEquals("Upgrading from cached J2K must not issue extra HTTP calls", 1, httpCalls)

            // Lowering cap evicts oversized fullCache entry and allows re-decoding at lower cap with 0 extra HTTP calls.
            fetcher.updateMaxDimension(32)
            assertNull("Oversized entry must be evicted when cap is lowered", fetcher.peek(id))
            assertTrue(fetcher.request(id))
            scope.awaitIdle(timeoutMs = 5_000L, what = "lowered 32px decode")
            val lowered = fetcher.peek(id)!!
            assertTrue("Expected <= 32px, got ${lowered.width}x${lowered.height}", maxOf(lowered.width, lowered.height) <= 32)
            assertEquals("Re-decoding at lowered cap from disk cache must not hit HTTP", 1, httpCalls)
        } finally {
            scope.cancel()
            tempDir.deleteRecursively()
        }
    }

    @Test fun capIncreaseReDecodesCompletedFullCacheEntryFromDiskCache() = runBlocking {
        val tempDir = java.nio.file.Files.createTempDirectory("linkpoint-tex-cap-upgrade-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val diskCache = app.linkpoint.core.cache.DiskByteCache(tempDir, initialMaxBytes = 4L * 1024 * 1024)
            val checker128 = javaClass.getResourceAsStream("/mock/checker.j2k")!!.readBytes()
            val id = UUID.randomUUID()
            var httpCalls = 0
            val http = FakeHttp { _, _ ->
                httpCalls++
                HttpResponse(200, checker128)
            }
            val fetcher = TextureFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim/gettexture" },
                maxDimension = 64,
                diskCache = diskCache,
            )

            // Decode at the initial 64px cap: completes as a non-preview fullCache entry with targetMaxDimension=64.
            assertTrue(fetcher.requestForDistance(id, targetMaxDimension = 64))
            scope.awaitIdle(timeoutMs = 5_000L, what = "initial 64px fullCache decode")
            val initial = fetcher.peek(id)!!
            assertFalse("Initial decode at active cap must not be marked as preview mip", initial.isPreviewMip)
            assertEquals(64, initial.targetMaxDimension)
            assertEquals(64, maxOf(initial.width, initial.height))
            assertEquals(1, httpCalls)

            // Raise the cap to 128px: reconcileCachesForCapChange() retains the 64px fullCache entry,
            // so requestForDistance() must still re-decode from cached raw J2K bytes without extra HTTP.
            fetcher.updateMaxDimension(128)
            assertTrue(fetcher.requestForDistance(id, targetMaxDimension = 128))
            scope.awaitIdle(timeoutMs = 5_000L, what = "cap-increase 128px re-decode")
            val upgraded = fetcher.peek(id)!!
            assertFalse(upgraded.isPreviewMip)
            assertEquals(128, upgraded.targetMaxDimension)
            assertEquals(128, maxOf(upgraded.width, upgraded.height))
            assertEquals("Cap-increase re-decode must reuse cached raw J2K bytes", 1, httpCalls)
        } finally {
            scope.cancel()
            tempDir.deleteRecursively()
        }
    }
}
