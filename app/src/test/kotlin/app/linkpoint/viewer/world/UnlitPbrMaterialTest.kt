package app.linkpoint.viewer.world

import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.MatFileParser
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.TextureTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Verifies that both unlit prim materials (`prim.mat`, `prim_blend.mat`) declare linear PBR
 * `uBaseColorFactor` and `KHR_texture_transform` (`uKhrXform`, `uKhrRotation`) uniforms, include
 * `pbr_lit_helpers.glsl`, apply `teUv` before `khrUv`, and multiply `uBaseColorFactor` in linear
 * space without double-decoding it through `srgbToLinear`.
 */
class UnlitPbrMaterialTest {

    private fun materialsDir(): File {
        val prop = System.getProperty("linkpoint.materials.dir")
        val candidates = listOfNotNull(
            prop?.let { File(it) },
            File("materials"),
            File("../materials"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: throw AssertionError("materials dir not found; tried: ${candidates.joinToString()}")
    }

    private fun rawMat(name: String): String {
        val f = File(materialsDir(), name)
        assertTrue("$name missing under ${materialsDir()}", f.isFile)
        return f.readText()
    }

    private fun expandedMat(name: String): String {
        val dir = materialsDir()
        return MatFileParser.expandIncludes(rawMat(name)) { includePath ->
            File(File(dir, "include"), includePath).takeIf { it.isFile }?.readText()
                ?: File(dir, includePath).takeIf { it.isFile }?.readText()
        }
    }

    private val unlitMatNames = listOf("prim.mat", "prim_mask.mat", "prim_blend.mat", "prim_blend_2pass.mat")

    @Test
    fun unlitShadersDeclarePbrBaseColorKhrAndEmissiveUniforms() {
        for (name in unlitMatNames) {
            val parsed = MatFileParser.parse(expandedMat(name))
            val byName = parsed.parameters.associateBy { it.name }
            assertEquals("$name: uBaseColorFactor must be float4", "float4", byName["uBaseColorFactor"]?.type)
            assertEquals("$name: uKhrXform must be float4", "float4", byName["uKhrXform"]?.type)
            assertEquals("$name: uKhrRotation must be float", "float", byName["uKhrRotation"]?.type)
            assertEquals("$name: uEmissive must be float3", "float3", byName["uEmissive"]?.type)
            assertEquals("$name: uUseEmissiveMap must be float", "float", byName["uUseEmissiveMap"]?.type)
            assertEquals("$name: uKhrEmissiveXform must be float4", "float4", byName["uKhrEmissiveXform"]?.type)
            assertEquals("$name: uKhrEmissiveRotation must be float", "float", byName["uKhrEmissiveRotation"]?.type)
            assertEquals("$name: uEmissiveMap must be sampler2d", "sampler2d", byName["uEmissiveMap"]?.type)
        }
    }

    @Test
    fun unlitShadersIncludeHelpersAndApplyTeUvThenKhrUv() {
        for (name in unlitMatNames) {
            val raw = rawMat(name)
            assertTrue("$name: must include pbr_lit_helpers.glsl", raw.contains("//!include pbr_lit_helpers.glsl"))

            val expanded = expandedMat(name)
            assertTrue("$name: expanded shader must define teUv", expanded.contains("vec2 teUv("))
            assertTrue("$name: expanded shader must define khrUv", expanded.contains("vec2 khrUv("))

            val teIdx = expanded.indexOf("vec2 uv = teUv(getUV0(), materialParams.uUvXform.xy, materialParams.uUvXform.zw, materialParams.uRotation);")
            val khrIdx = expanded.indexOf("vec2 baseUv = khrUv(uv, materialParams.uKhrXform, materialParams.uKhrRotation);")
            val sampleIdx = expanded.indexOf("vec4 tex = texture(materialParams_uTexture, baseUv);")
            assertTrue("$name: must compute TE UV via teUv", teIdx >= 0)
            assertTrue("$name: must compute KHR UV via khrUv after teUv", khrIdx > teIdx)
            assertTrue("$name: must sample uTexture with baseUv after khrUv", sampleIdx > khrIdx)
        }
    }

    @Test
    fun unlitShadersMultiplyLinearBaseColorFactorWithoutSrgbDecode() {
        for (name in unlitMatNames) {
            val expanded = expandedMat(name)
            assertFalse(
                "$name: uBaseColorFactor is already linear and must not pass through srgbToLinear",
                expanded.contains("srgbToLinear(materialParams.uBaseColorFactor"),
            )
            val srgbLine = "vec4 c = base * vec4(srgbToLinear(materialParams.uColor.rgb), materialParams.uColor.a);"
            val factorLine = "c *= materialParams.uBaseColorFactor;"
            val srgbIdx = expanded.indexOf(srgbLine)
            val factorIdx = expanded.indexOf(factorLine)
            assertTrue("$name: must keep sRGB decode on uColor", srgbIdx >= 0)
            assertTrue("$name: must multiply linear uBaseColorFactor after linearizing uColor", factorIdx > srgbIdx)
        }
    }

    @Test
    fun unlitMaterialKeyDefaultsMatchIdentityPbrAndDifferentiateOnBaseColorAndKhr() {
        val face = FaceAppearance(
            textureId = UUID.fromString("22222222-2222-2222-2222-222222222222"),
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
            offsetU = 0f,
            offsetV = 0f,
            rotation = 0f,
            fullbright = true,
        )
        val defaultKey = UnlitMaterialKey.of(face, textureNative = 7L, blend = false)
        val identityPbrKey = UnlitMaterialKey.of(
            face,
            textureNative = 7L,
            blend = false,
            pbr = LitMaterial.LEGACY_PRIM_PBR,
            khrBase = TextureTransform(),
        )
        assertEquals(defaultKey, identityPbrKey)
        assertEquals(1f, defaultKey.baseColorR)
        assertEquals(1f, defaultKey.baseColorG)
        assertEquals(1f, defaultKey.baseColorB)
        assertEquals(1f, defaultKey.baseColorA)
        assertEquals(TextureTransform(), defaultKey.khrBase)

        val tintedPbr = ResolvedPbr.resolve(null, null).copy(baseColor = floatArrayOf(0.2f, 0.4f, 0.8f, 0.6f))
        val tintedKey = UnlitMaterialKey.of(face, textureNative = 7L, blend = true, pbr = tintedPbr)
        assertEquals(0.2f, tintedKey.baseColorR)
        assertEquals(0.4f, tintedKey.baseColorG)
        assertEquals(0.8f, tintedKey.baseColorB)
        assertEquals(0.6f, tintedKey.baseColorA)
        assertNotEquals(UnlitMaterialKey.of(face, textureNative = 7L, blend = true), tintedKey)

        val atlasKhr = TextureTransform(offsetU = 0.5f, offsetV = 0.25f, scaleU = 0.5f, scaleV = 0.5f, rotation = 1.57f)
        val khrKey = UnlitMaterialKey.of(face, textureNative = 7L, blend = false, pbr = tintedPbr, khrBase = atlasKhr)
        assertEquals(atlasKhr, khrKey.khrBase)
        assertNotEquals(UnlitMaterialKey.of(face, textureNative = 7L, blend = false, pbr = tintedPbr), khrKey)

        // Masked unlit keys differentiate by masked flag and cutoff, while non-masked keys normalize cutoff to 0f.
        val maskKey42 = UnlitMaterialKey.of(face, textureNative = 7L, blend = false, masked = true, cutoff = 0.42f)
        val maskKey75 = UnlitMaterialKey.of(face, textureNative = 7L, blend = false, masked = true, cutoff = 0.75f)
        assertTrue(maskKey42.masked)
        assertFalse(maskKey42.blend)
        assertEquals(0.42f, maskKey42.cutoff)
        assertNotEquals(defaultKey, maskKey42)
        assertNotEquals(maskKey42, maskKey75)
        assertEquals(
            defaultKey,
            UnlitMaterialKey.of(face, textureNative = 7L, blend = false, masked = false, cutoff = 0.75f),
        )

        // Emissive defaults match legacy zero-cost values and differentiate on factor, texture, KHR transform, and sRGB decode.
        assertEquals(0f, defaultKey.emissiveR)
        assertEquals(0f, defaultKey.emissiveG)
        assertEquals(0f, defaultKey.emissiveB)
        assertEquals(0L, defaultKey.emissiveNative)
        assertEquals(TextureTransform(), defaultKey.khrEmissive)
        assertFalse(defaultKey.emissiveTextureRequiresShaderSrgbDecode)

        val emissivePbr = ResolvedPbr.resolve(null, null).copy(emissive = floatArrayOf(0.9f, 0.3f, 0.1f))
        val emissiveFactorKey = UnlitMaterialKey.of(face, textureNative = 7L, blend = false, pbr = emissivePbr)
        assertEquals(0.9f, emissiveFactorKey.emissiveR)
        assertEquals(0.3f, emissiveFactorKey.emissiveG)
        assertEquals(0.1f, emissiveFactorKey.emissiveB)
        assertNotEquals(defaultKey, emissiveFactorKey)

        val emissiveTexKey = UnlitMaterialKey.of(
            face,
            textureNative = 7L,
            blend = false,
            pbr = emissivePbr,
            emissiveTextureNative = 99L,
        )
        assertEquals(99L, emissiveTexKey.emissiveNative)
        assertNotEquals(emissiveFactorKey, emissiveTexKey)

        val emissiveKhr = TextureTransform(offsetU = 0.25f, offsetV = 0.5f, scaleU = 0.5f, scaleV = 0.25f, rotation = 0.75f)
        val emissiveKhrKey = UnlitMaterialKey.of(
            face,
            textureNative = 7L,
            blend = false,
            pbr = emissivePbr,
            emissiveTextureNative = 99L,
            khrEmissive = emissiveKhr,
        )
        assertEquals(emissiveKhr, emissiveKhrKey.khrEmissive)
        assertNotEquals(emissiveTexKey, emissiveKhrKey)

        val emissiveSrgbKey = UnlitMaterialKey.of(
            face,
            textureNative = 7L,
            blend = false,
            pbr = emissivePbr,
            emissiveTextureNative = 99L,
            khrEmissive = emissiveKhr,
            emissiveTextureRequiresShaderSrgbDecode = true,
        )
        assertTrue(emissiveSrgbKey.emissiveTextureRequiresShaderSrgbDecode)
        assertNotEquals(emissiveKhrKey, emissiveSrgbKey)
    }
}
