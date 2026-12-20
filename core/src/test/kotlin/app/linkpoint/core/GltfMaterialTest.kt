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

        // ResolvedPbr.resolve(null, null) defaults normalScale and emissiveStrength to 1f,
        // and occlusionStrength to 0f when no occlusionTexture is present.
        val defaultResolved = ResolvedPbr.resolve(null, null)
        assertEquals(1f, defaultResolved.normalScale, 0f)
        assertEquals(0f, defaultResolved.occlusionStrength, 0f)
        assertEquals(1f, defaultResolved.emissiveStrength, 0f)

        // Fingerprint changes whenever any of the three scalars changes.
        assertNotEquals(
            defaultResolved.fingerprint(),
            ResolvedPbr.resolve(GltfMaterial(normalScale = 0.5f), null).fingerprint(),
        )
        val occBase = ResolvedPbr.resolve(
            GltfMaterial(textures = mapOf(TextureSlot.OCCLUSION to mrUuid), occlusionStrength = 1.0f),
            null,
        )
        assertNotEquals(
            occBase.fingerprint(),
            ResolvedPbr.resolve(
                GltfMaterial(textures = mapOf(TextureSlot.OCCLUSION to mrUuid), occlusionStrength = 0.5f),
                null,
            ).fingerprint(),
        )
        assertNotEquals(
            defaultResolved.fingerprint(),
            ResolvedPbr.resolve(GltfMaterial(emissiveStrength = 2.0f), null).fingerprint(),
        )
    }

    @Test fun textureSlotOrdinalsPreserveWireCompatibility() {
        assertEquals(0, TextureSlot.BASE_COLOR.ordinal)
        assertEquals(1, TextureSlot.NORMAL.ordinal)
        assertEquals(2, TextureSlot.METALLIC_ROUGHNESS.ordinal)
        assertEquals(3, TextureSlot.EMISSIVE.ordinal)
        assertEquals(4, TextureSlot.OCCLUSION.ordinal)
    }

    @Test fun occlusionTextureNonOrmPackedSeparateStandaloneAndInvalid() {
        val occUuid = UUID.fromString("bbbbbbbb-cccc-dddd-eeee-ffffffffffff")

        // 1. Non-ORM MR-only material (no occlusionTexture): slot is absent and strength is 0f.
        val nonOrm = GltfMaterial.parseGltf(
            gltf("""{"pbrMetallicRoughness":{"metallicRoughnessTexture":{"index":1}}}"""),
        )
        assertEquals(mrUuid, nonOrm.textures[TextureSlot.METALLIC_ROUGHNESS])
        assertNull(nonOrm.textures[TextureSlot.OCCLUSION])
        assertEquals(0f, nonOrm.occlusionStrength, 0f)
        assertEquals(0f, ResolvedPbr.resolve(nonOrm, null).occlusionStrength, 0f)

        // 2. Packed ORM (occlusionTexture shares MR texture index): slot binds mrUuid, strength defaults to 1f.
        val packedOrm = GltfMaterial.parseGltf(
            gltf(
                """{
                |"pbrMetallicRoughness":{"metallicRoughnessTexture":{"index":1}},
                |"occlusionTexture":{"index":1}
                |}
                """.trimMargin(),
            ),
        )
        assertEquals(mrUuid, packedOrm.textures[TextureSlot.METALLIC_ROUGHNESS])
        assertEquals(mrUuid, packedOrm.textures[TextureSlot.OCCLUSION])
        assertEquals(1f, packedOrm.occlusionStrength, 0f)

        // 3. Separate occlusionTexture with independent KHR_texture_transform.
        val separateJson = """{"asset":{"version":"2.0"},"materials":[{
            |"pbrMetallicRoughness":{"metallicRoughnessTexture":{"index":1}},
            |"occlusionTexture":{"index":2,"strength":0.75,"extensions":{"KHR_texture_transform":{"offset":[0.25,0.5],"scale":[2.0,4.0],"rotation":0.3}}}
            |}],"textures":[{"source":0},{"source":1},{"source":2}],"images":[{"uri":"$baseUuid"},{"uri":"$mrUuid"},{"uri":"$occUuid"}]}
        """.trimMargin()
        val separate = GltfMaterial.parseGltf(separateJson)
        assertEquals(mrUuid, separate.textures[TextureSlot.METALLIC_ROUGHNESS])
        assertEquals(occUuid, separate.textures[TextureSlot.OCCLUSION])
        assertEquals(0.75f, separate.occlusionStrength, 0.001f)
        val occXf = separate.transforms[TextureSlot.OCCLUSION]!!
        assertEquals(0.25f, occXf.offsetU, 0.001f)
        assertEquals(0.5f, occXf.offsetV, 0.001f)
        assertEquals(2f, occXf.scaleU, 0.001f)
        assertEquals(4f, occXf.scaleV, 0.001f)
        assertEquals(0.3f, occXf.rotation, 0.001f)

        // 4. Standalone occlusionTexture without metallicRoughnessTexture.
        val standalone = GltfMaterial.parseGltf(
            gltf("""{"occlusionTexture":{"index":1,"strength":0.6}}"""),
        )
        assertNull(standalone.textures[TextureSlot.METALLIC_ROUGHNESS])
        assertEquals(mrUuid, standalone.textures[TextureSlot.OCCLUSION])
        assertEquals(0.6f, standalone.occlusionStrength, 0.001f)

        // 5. Invalid non-UUID occlusionTexture URI leaves slot absent and strength 0f.
        val invalidUri = GltfMaterial.parseGltf(
            """{"materials":[{"occlusionTexture":{"index":0,"strength":0.9}}],"textures":[{"source":0}],"images":[{"uri":"not-a-uuid"}]}""",
        )
        assertNull(invalidUri.textures[TextureSlot.OCCLUSION])
        assertEquals(0f, invalidUri.occlusionStrength, 0f)
    }

    @Test fun resolvedPbrOverrideKeepsPackedOrmBoundButPreservesSeparateOcclusion() {
        val occUuid = UUID.fromString("bbbbbbbb-cccc-dddd-eeee-ffffffffffff")
        val overrideMrUuid = UUID.fromString("cccccccc-dddd-eeee-ffff-111111111111")
        val overrideXf = app.linkpoint.core.scene.TextureTransform(0.1f, 0.2f, 3f, 4f, 0.25f)
        val overrideXfPatch = app.linkpoint.core.scene.TextureTransformOverride(
            offsetU = 0.1f,
            offsetV = 0.2f,
            scaleU = 3f,
            scaleV = 4f,
            rotation = 0.25f,
        )

        // Packed ORM base + MR-only 0x4175 override -> occlusion tracks overridden MR texture & transform.
        val packedBase = GltfMaterial(
            textures = mapOf(
                TextureSlot.METALLIC_ROUGHNESS to mrUuid,
                TextureSlot.OCCLUSION to mrUuid,
            ),
            occlusionStrength = 0.8f,
        )
        val mrOverride = app.linkpoint.core.scene.MaterialOverride(
            textures = listOf(null, null, overrideMrUuid),
            transforms = mapOf(TextureSlot.METALLIC_ROUGHNESS to overrideXfPatch),
        )
        val resolvedPacked = ResolvedPbr.resolve(packedBase, mrOverride)
        assertEquals(overrideMrUuid, resolvedPacked.textures[TextureSlot.METALLIC_ROUGHNESS])
        assertEquals(overrideMrUuid, resolvedPacked.textures[TextureSlot.OCCLUSION])
        assertEquals(overrideXf, resolvedPacked.transforms[TextureSlot.OCCLUSION])
        assertEquals(0.8f, resolvedPacked.occlusionStrength, 0.001f)

        // Separate occlusion base + MR-only 0x4175 override -> separate occlusion texture & transform stay intact.
        val separateOccXf = app.linkpoint.core.scene.TextureTransform(0.5f, 0.5f, 2f, 2f, 0f)
        val separateBase = GltfMaterial(
            textures = mapOf(
                TextureSlot.METALLIC_ROUGHNESS to mrUuid,
                TextureSlot.OCCLUSION to occUuid,
            ),
            transforms = mapOf(TextureSlot.OCCLUSION to separateOccXf),
            occlusionStrength = 0.65f,
        )
        val resolvedSeparate = ResolvedPbr.resolve(separateBase, mrOverride)
        assertEquals(overrideMrUuid, resolvedSeparate.textures[TextureSlot.METALLIC_ROUGHNESS])
        assertEquals(occUuid, resolvedSeparate.textures[TextureSlot.OCCLUSION])
        assertEquals(separateOccXf, resolvedSeparate.transforms[TextureSlot.OCCLUSION])
        assertEquals(0.65f, resolvedSeparate.occlusionStrength, 0.001f)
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
