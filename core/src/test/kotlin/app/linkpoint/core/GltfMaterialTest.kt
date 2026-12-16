package app.linkpoint.core

import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.MaterialFetcher
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.TextureSlot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class GltfMaterialTest {
    private val baseUuid = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val mrUuid = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")

    private fun gltf(materialsJson: String) = """{"asset":{"version":"2.0"},"materials":[$materialsJson],"textures":[{"source":0},{"source":1}],"images":[{"uri":"$baseUuid"},{"uri":"$mrUuid"}]}"""

    private fun envelope(dataJson: String, version: String = "1.1", type: String = "GLTF 2.0") = "{'version':'$version','type':'$type','data':'${dataJson.replace("'", "\\'")}'}".toByteArray(Charsets.UTF_8)

    @Test fun fullMaterialParses() {
        val json = gltf(
            """{"pbrMetallicRoughness":{"baseColorFactor":[0.5,0.25,0.125,1.0],"metallicFactor":0.2,"roughnessFactor":0.8,
            |"baseColorTexture":{"index":0,"extensions":{"KHR_texture_transform":{"offset":[0.1,0.2],"scale":[2.0,3.0],"rotation":0.5}}},
            |"metallicRoughnessTexture":{"index":1}},
            |"emissiveFactor":[0.1,0.2,0.3],"alphaMode":"MASK","alphaCutoff":0.25,"doubleSided":true}
            """.trimMargin(),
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
        assertEquals(0.1f, xf.offsetU, 0.001f)
        assertEquals(0.2f, xf.offsetV, 0.001f)
        assertEquals(2f, xf.scaleU, 0.001f)
        assertEquals(3f, xf.scaleV, 0.001f)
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
        assertEquals(1f, m.normalScale, 0f)
        assertEquals(0f, m.occlusionStrength, 0f)
        assertEquals(1f, m.emissiveStrength, 0f)
    }

    @Test fun materialScalarsParseAndClampWithDefaults() {
        val parsed = GltfMaterial.parseGltf(
            gltf(
                """{
                |"normalTexture":{"index":0,"scale":0.35},
                |"occlusionTexture":{"index":1,"strength":0.6},
                |"emissiveFactor":[0.5,0.25,0.1],
                |"extensions":{"KHR_materials_emissive_strength":{"emissiveStrength":4.5}}
                |}
                """.trimMargin(),
            ),
        )
        assertEquals(0.35f, parsed.normalScale, 0.001f)
        assertEquals(0.6f, parsed.occlusionStrength, 0.001f)
        assertEquals(4.5f, parsed.emissiveStrength, 0.001f)

        val resolved = ResolvedPbr.resolve(parsed, null)
        assertEquals(0.35f, resolved.normalScale, 0.001f)
        assertEquals(0.6f, resolved.occlusionStrength, 0.001f)
        assertEquals(4.5f, resolved.emissiveStrength, 0.001f)

        // Clamping: occlusionStrength clamps to [0, 1], emissiveStrength clamps to >= 0,
        // normalScale allows arbitrary finite values (including > 1 and 0).
        val clampedHigh = GltfMaterial.parseGltf(
            gltf(
                """{
                |"normalTexture":{"index":0,"scale":2.5},
                |"occlusionTexture":{"index":1,"strength":1.8},
                |"extensions":{"KHR_materials_emissive_strength":{"emissiveStrength":12.0}}
                |}
                """.trimMargin(),
            ),
        )
        assertEquals(2.5f, clampedHigh.normalScale, 0.001f)
        assertEquals(1f, clampedHigh.occlusionStrength, 0f)
        assertEquals(12f, clampedHigh.emissiveStrength, 0.001f)

        val clampedLow = GltfMaterial.parseGltf(
            gltf(
                """{
                |"normalTexture":{"index":0,"scale":0.0},
                |"occlusionTexture":{"index":1,"strength":-0.5},
                |"extensions":{"KHR_materials_emissive_strength":{"emissiveStrength":-3.0}}
                |}
                """.trimMargin(),
            ),
        )
        assertEquals(0f, clampedLow.normalScale, 0f)
        assertEquals(0f, clampedLow.occlusionStrength, 0f)
        assertEquals(0f, clampedLow.emissiveStrength, 0f)

        // Missing scalar sub-fields fall back to glTF 2.0 spec defaults (1f when the texture block is present).
        val missingScalars = GltfMaterial.parseGltf(
            gltf(
                """{
                |"normalTexture":{"index":0},
                |"occlusionTexture":{"index":1},
                |"extensions":{"KHR_materials_emissive_strength":{}}
                |}
                """.trimMargin(),
            ),
        )
        assertEquals(1f, missingScalars.normalScale, 0f)
        assertEquals(1f, missingScalars.occlusionStrength, 0f)
        assertEquals(1f, missingScalars.emissiveStrength, 0f)

        // Omitting occlusionTexture disables occlusion (0f) even when metallicRoughnessTexture is present.
        val mrWithoutOcclusion = GltfMaterial.parseGltf(
            gltf("""{"pbrMetallicRoughness":{"metallicRoughnessTexture":{"index":1}}}"""),
        )
        assertEquals(0f, mrWithoutOcclusion.occlusionStrength, 0f)

        // ResolvedPbr.resolve(null, null) defaults occlusionStrength to 0f, normalScale and emissiveStrength to 1f.
        val defaultResolved = ResolvedPbr.resolve(null, null)
        assertEquals(1f, defaultResolved.normalScale, 0f)
        assertEquals(0f, defaultResolved.occlusionStrength, 0f)
        assertEquals(1f, defaultResolved.emissiveStrength, 0f)

        // Fingerprint changes whenever any of the three scalars changes.
        assertNotEquals(
            defaultResolved.fingerprint(),
            ResolvedPbr.resolve(GltfMaterial(normalScale = 0.5f), null).fingerprint(),
        )
        assertNotEquals(
            defaultResolved.fingerprint(),
            ResolvedPbr.resolve(GltfMaterial(occlusionStrength = 0.5f), null).fingerprint(),
        )
        assertNotEquals(
            defaultResolved.fingerprint(),
            ResolvedPbr.resolve(GltfMaterial(emissiveStrength = 2.0f), null).fingerprint(),
        )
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
