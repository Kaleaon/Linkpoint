package app.linkpoint.core

import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.MaterialFetcher
import app.linkpoint.core.scene.TextureSlot
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GltfMaterialTest {
    private val baseUuid = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val mrUuid = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")

    private fun gltf(materialsJson: String) =
        """{"asset":{"version":"2.0"},"materials":[$materialsJson],"textures":[{"source":0},{"source":1}],"images":[{"uri":"$baseUuid"},{"uri":"$mrUuid"}]}"""

    private fun envelope(dataJson: String, version: String = "1.1", type: String = "GLTF 2.0") =
        "{'version':'$version','type':'$type','data':'${dataJson.replace("'", "\\'")}'}".toByteArray(Charsets.UTF_8)

    @Test fun fullMaterialParses() {
        val json = gltf(
            """{"pbrMetallicRoughness":{"baseColorFactor":[0.5,0.25,0.125,1.0],"metallicFactor":0.2,"roughnessFactor":0.8,
            |"baseColorTexture":{"index":0,"extensions":{"KHR_texture_transform":{"offset":[0.1,0.2],"scale":[2.0,3.0],"rotation":0.5}}},
            |"metallicRoughnessTexture":{"index":1}},
            |"emissiveFactor":[0.1,0.2,0.3],"alphaMode":"MASK","alphaCutoff":0.25,"doubleSided":true}""".trimMargin(),
        )
        val m = GltfMaterial.parseGltf(json)
        assertArrayEquals(floatArrayOf(0.5f, 0.25f, 0.125f, 1f), m.baseColor, 0.001f)
        assertEquals(0.2f, m.metallicFactor, 0.001f)
        assertEquals(0.8f, m.roughnessFactor, 0.001f)
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.3f), m.emissive, 0.001f)
        assertEquals(AlphaMode.MASK, m.alphaMode)
        assertEquals(0.25f, m.alphaCutoff, 0.001f)
        assertTrue(m.doubleSided)
        assertEquals(baseUuid, m.textures[TextureSlot.BASE_COLOR])
        assertEquals(mrUuid, m.textures[TextureSlot.METALLIC_ROUGHNESS])
        val xf = m.transforms[TextureSlot.BASE_COLOR]!!
        assertEquals(0.1f, xf.offsetU, 0.001f); assertEquals(0.2f, xf.offsetV, 0.001f)
        assertEquals(2f, xf.scaleU, 0.001f); assertEquals(3f, xf.scaleV, 0.001f)
        assertEquals(0.5f, xf.rotation, 0.001f)
    }

    @Test fun emptyMaterialIsThePinnedDefault() {
        val m = GltfMaterial.parseGltf(gltf("{}"))
        assertArrayEquals(floatArrayOf(1f, 1f, 1f, 1f), m.baseColor, 0f)
        assertEquals(1f, m.metallicFactor, 0f)
        assertEquals(1f, m.roughnessFactor, 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), m.emissive, 0f)
        assertEquals(AlphaMode.OPAQUE, m.alphaMode)
        assertEquals(0.5f, m.alphaCutoff, 0f)
        assertFalse(m.doubleSided)
        assertTrue(m.textures.isEmpty())
        assertEquals(0f, m.transforms[TextureSlot.BASE_COLOR]!!.offsetU, 0f)
        assertEquals(1f, m.transforms[TextureSlot.BASE_COLOR]!!.scaleU, 0f)
    }

    @Test fun factorsClampToUnitRange() {
        val m = GltfMaterial.parseGltf(gltf("""{"pbrMetallicRoughness":{"metallicFactor":1.5,"roughnessFactor":-0.2},"alphaCutoff":2.0}"""))
        assertEquals(1f, m.metallicFactor, 0f)
        assertEquals(0f, m.roughnessFactor, 0f)
        assertEquals(1f, m.alphaCutoff, 0f)
    }

    @Test fun onlyModelZeroIsRead() {
        // Two materials in the glTF JSON: only index 0 is ever read (setFromModel(model, 0)).
        val two = """{"materials":[{"pbrMetallicRoughness":{"metallicFactor":0.1}},{"pbrMetallicRoughness":{"metallicFactor":0.9}}]}"""
        assertEquals(0.1f, GltfMaterial.parseGltf(two).metallicFactor, 0.001f)
    }

    @Test fun nonUuidImageUriLeavesSlotEmpty() {
        val json = """{"materials":[{"pbrMetallicRoughness":{"baseColorTexture":{"index":0}}}],"textures":[{"source":0}],"images":[{"uri":"not-a-uuid"}]}"""
        assertTrue(GltfMaterial.parseGltf(json).textures.isEmpty())
    }

    @Test fun unknownAlphaModeIsOpaque() {
        assertEquals(AlphaMode.OPAQUE, GltfMaterial.parseGltf(gltf("""{"alphaMode":"OPAQUE"}""")).alphaMode)
        assertEquals(AlphaMode.BLEND, GltfMaterial.parseGltf(gltf("""{"alphaMode":"BLEND"}""")).alphaMode)
    }

    @Test fun missingMaterialsArrayThrows() {
        assertThrows(IllegalArgumentException::class.java) { GltfMaterial.parseGltf("""{"asset":{"version":"2.0"}}""") }
    }

    @Test fun envelopeAcceptsVersions10And11() {
        val json = gltf("""{"pbrMetallicRoughness":{"metallicFactor":0.3}}""")
        assertEquals(0.3f, GltfMaterial.parseAsset(envelope(json, version = "1.0")).metallicFactor, 0.001f)
        assertEquals(0.3f, GltfMaterial.parseAsset(envelope(json, version = "1.1")).metallicFactor, 0.001f)
    }

    @Test fun envelopeRejectsBadVersionTypeAndMissingData() {
        val json = gltf("{}")
        assertThrows(IllegalArgumentException::class.java) { GltfMaterial.parseAsset(envelope(json, version = "2.0")) }
        // "material" is only the URL query type name, never the envelope type.
        assertThrows(IllegalArgumentException::class.java) { GltfMaterial.parseAsset(envelope(json, type = "material")) }
        assertThrows(IllegalArgumentException::class.java) {
            GltfMaterial.parseAsset("{'version':'1.1','type':'GLTF 2.0'}".toByteArray(Charsets.UTF_8))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GltfMaterial.parseAsset("[i1,i2]".toByteArray(Charsets.UTF_8))
        }
    }

    @Test fun fetcherUsesViewerAssetMaterialIdAndCaches() = runBlocking {
        val id = UUID.randomUUID()
        val json = gltf("""{"pbrMetallicRoughness":{"metallicFactor":0.4}}""")
        var calls = 0
        val http = FakeHttp { url, _ ->
            calls++
            assertTrue(url.startsWith("https://cap.example/asset/?material_id=$id"))
            HttpResponse(200, envelope(json))
        }
        val fetcher = MaterialFetcher(http, CoroutineScope(Dispatchers.Default), { "https://cap.example/asset/" })
        val first = fetcher.request(id)!!
        assertEquals(0.4f, first.await().getOrThrow().metallicFactor, 0.001f)
        assertEquals(0.4f, fetcher.peek(id)!!.metallicFactor, 0.001f)
        assertSame(first, fetcher.request(id))
        assertEquals(1, calls)
    }

    @Test fun fetcherRecordsHttpFailure() = runBlocking {
        val id = UUID.randomUUID()
        val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
        val fetcher = MaterialFetcher(http, CoroutineScope(Dispatchers.Default), { "https://cap.example/asset/" })
        val result = fetcher.request(id)!!.await()
        assertTrue(result.isFailure)
        assertNotNull(fetcher.failure(id))
        assertNull(fetcher.peek(id))
    }

    @Test fun fetcherReturnsNullWithoutCapability() {
        val fetcher = MaterialFetcher(FakeHttp { _, _ -> HttpResponse(200, ByteArray(0)) }, CoroutineScope(Dispatchers.Default), { null })
        assertNull(fetcher.request(UUID.randomUUID()))
    }
}
