package app.linkpoint.core

import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.MeshFetcher
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.zip.Deflater
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Minimal binary-LLSD writer for building fixtures (same shape as MeshAndSceneTest's). */
private class MeshB {
    val out = ByteArrayOutputStream()
    fun raw(vararg b: Int) = apply { b.forEach { out.write(it) } }
    fun i32(v: Int) = apply { out.write(ByteBuffer.allocate(4).putInt(v).array()) }
    fun key(k: String) = apply { raw('k'.code).i32(k.length); out.write(k.toByteArray()) }
    fun int(v: Int) = apply { raw('i'.code).i32(v) }
    fun real(v: Double) = apply { raw('r'.code); out.write(ByteBuffer.allocate(8).putDouble(v).array()) }
    fun bin(b: ByteArray) = apply { raw('b'.code).i32(b.size); out.write(b) }
    fun map(n: Int) = raw('{'.code).i32(n)
    fun endMap() = raw('}'.code)
    fun arr(n: Int) = raw('['.code).i32(n)
    fun endArr() = raw(']'.code)
    fun bytes() = out.toByteArray()
}

/** Pins the MeshFetcher download-once / decode-per-LOD shape (design §6, session 235). */
class MeshFetcherTest {
    private val id = UUID(0L, 42L)

    private fun u16s(vararg v: Int): ByteArray {
        val o = ByteArrayOutputStream()
        for (x in v) { o.write(x and 0xFF); o.write(x ushr 8) }
        return o.toByteArray()
    }

    private fun deflate(b: ByteArray): ByteArray {
        val d = Deflater(); d.setInput(b); d.finish()
        val out = ByteArrayOutputStream(); val buf = ByteArray(1024)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end(); return out.toByteArray()
    }

    /** One submesh of [tris] triangles over the unit-cube domain. */
    private fun submesh(tris: IntArray): ByteArray {
        val verts = intArrayOf(0, 0, 0, 65535, 0, 0, 0, 65535, 0, 65535, 65535, 0)
        return MeshB().arr(1).map(5)
            .key("Position").bin(u16s(*verts))
            .key("Normal").bin(u16s(32768, 32768, 65535, 32768, 32768, 65535, 32768, 32768, 65535, 32768, 32768, 65535))
            .key("TexCoord0").bin(u16s(0, 0, 65535, 0, 0, 65535, 65535, 65535))
            .key("TriangleList").bin(u16s(*tris))
            .key("PositionDomain").map(2)
            .key("Min").arr(3).real(-0.5).real(-0.5).real(-0.5).endArr()
            .key("Max").arr(3).real(0.5).real(0.5).real(0.5).endArr()
            .endMap().endMap().endArr().bytes()
    }

    /** Two LODs in one asset: high = 2 triangles, lowest = 1 triangle. */
    private fun twoLodAsset(): ByteArray {
        val high = deflate(submesh(intArrayOf(0, 1, 2, 1, 3, 2)))
        val low = deflate(submesh(intArrayOf(0, 1, 2)))
        val header = MeshB().map(2)
            .key("high_lod").map(2).key("offset").int(0).key("size").int(high.size).endMap()
            .key("lowest_lod").map(2).key("offset").int(high.size).key("size").int(low.size).endMap()
            .endMap().bytes()
        return header + high + low
    }

    private fun fetcher(asset: ByteArray = twoLodAsset(), gets: IntArray = intArrayOf(0)): Pair<MeshFetcher, CoroutineScope> {
        val http = FakeHttp { url, _ ->
            if (url.contains("mesh_id=")) { gets[0]++; HttpResponse(200, asset) } else HttpResponse(404, ByteArray(0))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        return MeshFetcher(http, scope, { "http://sim.test/GetMesh2" }) to scope
    }

    @Test fun requestDecodesHighestByDefault() = runBlocking {
        val gets = intArrayOf(0)
        val (f, scope) = fetcher(gets = gets)
        try {
            val d = f.request(id)!!.await().getOrThrow()
            assertEquals("high_lod", d.lod)
            assertEquals(2, d.faces.single().indices.size / 3)
            assertSame(d, f.peek(id))
            assertEquals("one download for the whole asset", 1, gets[0])
        } finally { scope.cancel() }
    }

    @Test fun peekDecodesTheRequestedLodFromTheSameDownload() = runBlocking {
        val gets = intArrayOf(0)
        val (f, scope) = fetcher(gets = gets)
        try {
            val _ = f.request(id)!!.await().getOrThrow()
            val low = f.peek(id, "lowest_lod")!!
            assertEquals("lowest_lod", low.lod)
            assertEquals(1, low.faces.single().indices.size / 3)
            assertSame("the per-LOD decode is cached", low, f.peek(id, "lowest_lod"))
            assertEquals("no second download for another LOD", 1, gets[0])
            // A LOD the asset does not carry falls back to the highest available.
            assertEquals("high_lod", f.peek(id, "medium_lod")!!.lod)
            assertEquals(1, gets[0])
        } finally { scope.cancel() }
    }

    @Test fun peekBeforeAnyRequestIsNull() = runBlocking {
        val (f, scope) = fetcher()
        try {
            assertNull(f.peek(id))
            assertNull(f.peek(id, "lowest_lod"))
        } finally { scope.cancel() }
    }

    @Test fun failedDownloadReportsFailure() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val f = MeshFetcher(http, scope, { "http://sim.test/GetMesh2" })
            assertTrue(f.request(id)!!.await().isFailure)
            assertNull(f.peek(id))
            assertNotNull(f.failure(id))
        } finally { scope.cancel() }
    }

    @Test fun peekNonBlockingDoesNotBlockBeforeCompletionAndReturnsDecodedLodAfterward() = runBlocking {
        val (f, scope) = fetcher()
        try {
            assertNull(f.peekNonBlocking(id, "lowest_lod"))
            val _ = f.request(id, preferredLod = "lowest_lod", highPriority = true)!!.await().getOrThrow()
            val decoded = f.peekNonBlocking(id, "lowest_lod")
            assertNotNull(decoded)
            assertEquals("lowest_lod", decoded!!.lod)
        } finally { scope.cancel() }
    }
}
