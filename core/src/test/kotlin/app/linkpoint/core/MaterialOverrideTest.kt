package app.linkpoint.core

import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.MAX_TES
import app.linkpoint.core.scene.MaterialOverride
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.TextureTransformOverride
import app.linkpoint.core.scene.parseOverridePayload
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class MaterialOverrideTest {
    private val texUuid = UUID.fromString("12345678-1234-1234-1234-123456789abc")

    private fun payload(te: String, od: String, id: Int = 123) = "{'id':i$id,'te':$te,'od':$od}".toByteArray(Charsets.UTF_8)

    @Test fun payloadParsesFacesAndOverrides() {
        val p = parseOverridePayload(
            payload(
                "[i0,i2]",
                "[{'bc':[r1,r0.5,r0.25,r1],'mf':r0.2,'am':i2,'ds':1},{'rf':r0.9,'tex':[u$texUuid]}]",
            ),
        )
        assertEquals(123, p.localId)
        assertEquals(listOf(0, 2), p.faces.map { it.first })
        val first = p.faces[0].second
        assertArrayEquals(floatArrayOf(1f, 0.5f, 0.25f, 1f), first.baseColor!!, 0.001f)
        assertEquals(0.2f, first.metallicFactor!!, 0.001f)
        assertEquals(AlphaMode.MASK, first.alphaMode)
        assertTrue(first.doubleSided!!)
        val second = p.faces[1].second
        assertEquals(0.9f, second.roughnessFactor!!, 0.001f)
        assertEquals(texUuid, second.textures[0])
    }

    @Test fun facesBeyondMaxTesAreDropped() {
        val te = (0 until MAX_TES + 1).joinToString(",", "[", "]") { "i$it" }
        val od = (0 until MAX_TES + 1).joinToString(",", "[", "]") { "{}" }
        val p = parseOverridePayload(payload(te, od))
        assertEquals(MAX_TES, p.faces.size)
        assertEquals(MAX_TES - 1, p.faces.last().first)
    }

    @Test fun malformedPayloadThrows() {
        assertThrows(IllegalArgumentException::class.java) { parseOverridePayload("{'id':i1}".toByteArray(Charsets.UTF_8)) }
        assertThrows(IllegalArgumentException::class.java) { parseOverridePayload("{'id':i1,'od':[]}".toByteArray(Charsets.UTF_8)) }
        assertThrows(IllegalArgumentException::class.java) { parseOverridePayload("[i1,i2]".toByteArray(Charsets.UTF_8)) }
    }

    @Test fun alphaModeAcceptsIntegerAndString() {
        val byInt = MaterialOverride.parse(mapOf("am" to 1))
        assertEquals(AlphaMode.BLEND, byInt.alphaMode)
        val byString = MaterialOverride.parse(mapOf("am" to "MASK"))
        assertEquals(AlphaMode.MASK, byString.alphaMode)
        val opaque = MaterialOverride.parse(mapOf("am" to 0))
        assertEquals(AlphaMode.OPAQUE, opaque.alphaMode)
    }

    @Test fun transformsParsePerSlot() {
        val o = MaterialOverride.parse(
            mapOf(
                "ti" to listOf(mapOf("o" to listOf(0.1, 0.2), "s" to listOf(2.0, 3.0), "r" to 0.5)),
            ),
        )
        val xf = o.transforms[TextureSlot.BASE_COLOR]!!
        assertEquals(0.1f, xf.offsetU!!, 0.001f)
        assertEquals(0.2f, xf.offsetV!!, 0.001f)
        assertEquals(2f, xf.scaleU!!, 0.001f)
        assertEquals(3f, xf.scaleV!!, 0.001f)
        assertEquals(0.5f, xf.rotation!!, 0.001f)
    }

    @Test fun emptyTiEntriesAreSkippedAndPreserveBaseTransforms() {
        val baseXform = TextureTransform(offsetU = 0.1f, offsetV = 0.2f, scaleU = 2f, scaleV = 3f, rotation = 0.4f)
        val normalXform = TextureTransform(offsetU = 0.3f, offsetV = 0.4f, scaleU = 1.5f, scaleV = 2.5f, rotation = 0.8f)
        val base = GltfMaterial(
            transforms = mapOf(
                TextureSlot.BASE_COLOR to baseXform,
                TextureSlot.NORMAL to normalXform,
            ),
        )
        val o = MaterialOverride.parse(
            mapOf(
                "ti" to listOf(
                    emptyMap<String, Any>(),
                    emptyMap<String, Any>(),
                ),
            ),
        )
        assertTrue("Empty ti entries must be skipped", o.transforms.isEmpty())
        val resolved = ResolvedPbr.resolve(base, o)
        assertEquals(baseXform, resolved.transforms[TextureSlot.BASE_COLOR])
        assertEquals(normalXform, resolved.transforms[TextureSlot.NORMAL])
    }

    @Test fun partialTransformOverridesPreserveUntouchedBaseFieldsPerSlot() {
        val baseBase = TextureTransform(offsetU = 0.1f, offsetV = 0.2f, scaleU = 2f, scaleV = 3f, rotation = 0.4f)
        val baseNormal = TextureTransform(offsetU = 0.5f, offsetV = 0.6f, scaleU = 4f, scaleV = 5f, rotation = 0.7f)
        val baseMr = TextureTransform(offsetU = 0.25f, offsetV = 0.75f, scaleU = 1.5f, scaleV = 2.5f, rotation = 1.1f)
        val baseEmissive = TextureTransform(offsetU = 0.2f, offsetV = 0.3f, scaleU = 6f, scaleV = 7f, rotation = 1.2f)
        val base = GltfMaterial(
            transforms = mapOf(
                TextureSlot.BASE_COLOR to baseBase,
                TextureSlot.NORMAL to baseNormal,
                TextureSlot.METALLIC_ROUGHNESS to baseMr,
                TextureSlot.EMISSIVE to baseEmissive,
            ),
        )
        val o = MaterialOverride.parse(
            mapOf(
                "ti" to listOf(
                    mapOf("o" to listOf(0.9, 0.8)), // offset only
                    mapOf("s" to listOf(8.0, 9.0)), // scale only
                    mapOf("r" to 1.5), // rotation only
                    emptyMap<String, Any>(), // untouched
                ),
            ),
        )
        assertNull(o.transforms[TextureSlot.BASE_COLOR]?.scaleU)
        assertNull(o.transforms[TextureSlot.BASE_COLOR]?.rotation)
        assertNull(o.transforms[TextureSlot.NORMAL]?.offsetU)
        assertNull(o.transforms[TextureSlot.METALLIC_ROUGHNESS]?.offsetU)
        assertNull(o.transforms[TextureSlot.EMISSIVE])

        val resolved = ResolvedPbr.resolve(base, o)
        assertEquals(
            TextureTransform(offsetU = 0.9f, offsetV = 0.8f, scaleU = 2f, scaleV = 3f, rotation = 0.4f),
            resolved.transforms[TextureSlot.BASE_COLOR],
        )
        assertEquals(
            TextureTransform(offsetU = 0.5f, offsetV = 0.6f, scaleU = 8f, scaleV = 9f, rotation = 0.7f),
            resolved.transforms[TextureSlot.NORMAL],
        )
        assertEquals(
            TextureTransform(offsetU = 0.25f, offsetV = 0.75f, scaleU = 1.5f, scaleV = 2.5f, rotation = 1.5f),
            resolved.transforms[TextureSlot.METALLIC_ROUGHNESS],
        )
        assertEquals(baseEmissive, resolved.transforms[TextureSlot.EMISSIVE])
    }

    @Test fun partialTransformOverrideWithoutBaseUsesIdentityDefaultsForOmittedFields() {
        val o = MaterialOverride.parse(
            mapOf("ti" to listOf(mapOf("r" to 0.75))),
        )
        val resolved = ResolvedPbr.resolve(null, o)
        assertEquals(
            TextureTransform(offsetU = 0f, offsetV = 0f, scaleU = 1f, scaleV = 1f, rotation = 0.75f),
            resolved.transforms[TextureSlot.BASE_COLOR],
        )
    }

    @Test fun explicitEmptyTextureTransformOverridePreservesBase() {
        val baseXform = TextureTransform(offsetU = 0.1f, offsetV = 0.2f, scaleU = 2f, scaleV = 3f, rotation = 0.4f)
        val base = GltfMaterial(transforms = mapOf(TextureSlot.BASE_COLOR to baseXform))
        val o = MaterialOverride(transforms = mapOf(TextureSlot.BASE_COLOR to TextureTransformOverride()))
        val resolved = ResolvedPbr.resolve(base, o)
        assertEquals(baseXform, resolved.transforms[TextureSlot.BASE_COLOR])
    }

    @Test fun resolvePrefersOverrideThenBaseThenDefault() {
        val base = GltfMaterial(metallicFactor = 0.3f, roughnessFactor = 0.4f, alphaCutoff = 0.2f)
        val over = MaterialOverride(metallicFactor = 0.7f)
        val r = ResolvedPbr.resolve(base, over)
        assertEquals(0.7f, r.metallic, 0.001f) // override wins
        assertEquals(0.4f, r.roughness, 0.001f) // base fills the rest
        assertEquals(0.2f, r.alphaCutoff, 0.001f)
        val neither = ResolvedPbr.resolve(null, null)
        assertEquals(1f, neither.metallic, 0f) // sDefault
        assertEquals(1f, neither.roughness, 0f)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f, 1f), neither.baseColor, 0f)
        assertEquals(AlphaMode.OPAQUE, neither.alphaMode)
    }

    @Test fun resolveClampsOutOfRangeFactors() {
        val r = ResolvedPbr.resolve(null, MaterialOverride(metallicFactor = 2f, roughnessFactor = -1f, alphaCutoff = 5f))
        assertEquals(1f, r.metallic, 0f)
        assertEquals(0f, r.roughness, 0f)
        assertEquals(1f, r.alphaCutoff, 0f)
    }

    @Test fun resolveTexturesOverrideWinsPerSlot() {
        val baseTex = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val overTex = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val base = GltfMaterial(textures = mapOf(TextureSlot.BASE_COLOR to baseTex, TextureSlot.NORMAL to baseTex))
        val over = MaterialOverride(textures = listOf(overTex))
        val r = ResolvedPbr.resolve(base, over)
        assertEquals(overTex, r.textures[TextureSlot.BASE_COLOR]) // overridden slot
        assertEquals(baseTex, r.textures[TextureSlot.NORMAL]) // untouched slot keeps base
    }

    @Test fun emptyOverrideMapResolvesToBase() {
        val base = GltfMaterial(metallicFactor = 0.25f)
        val r = ResolvedPbr.resolve(base, MaterialOverride())
        assertEquals(0.25f, r.metallic, 0.001f)
    }
}
