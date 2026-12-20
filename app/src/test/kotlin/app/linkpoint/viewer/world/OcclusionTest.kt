package app.linkpoint.viewer.world

import app.linkpoint.core.scene.MatFileParser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The occlusion (R) channel of the metallic-roughness texture (design §6,
 * occlusion bullet; session 193) with glTF 2.0 `occlusionTexture.strength`.
 * The mapping lives in the lit materials' fragment shaders, so this pins the
 * shader source itself:
 *
 * - the MR sample's R channel feeds Filament's `material.ambientOcclusion`
 *   blended with `1.0` via `materialParams.uOcclusionStrength` (reducing to
 *   `mr.r` at the default strength `1.0` and `1.0` at strength `0.0`);
 * - without the MR map occlusion is 1.0 (the viewer's default ORM occlusion,
 *   pbropaqueF.glsl:95);
 * - `uOcclusionStrength` is declared in the shared lit parameters include.
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`).
 */
class OcclusionTest {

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

    private fun mat(name: String): String {
        val dir = materialsDir()
        val f = File(dir, name)
        assertTrue("$name missing under $dir", f.isFile)
        return MatFileParser.expandIncludes(f.readText()) { includePath ->
            File(File(dir, "include"), includePath).takeIf { it.isFile }?.readText()
                ?: File(dir, includePath).takeIf { it.isFile }?.readText()
        }
    }

    private val litNames = listOf("prim_lit.mat", "prim_lit_mask.mat", "prim_lit_blend.mat")

    @Test
    fun litMaterialsSupportThreeModeOcclusionWithPackedOrmFastPathAndSeparateSampler() {
        for (name in litNames) {
            val src = mat(name)
            assertTrue(
                "$name: packed ORM fast path must capture mr.r without an extra texture fetch",
                src.contains("packedOcc = mr.r;"),
            )
            assertTrue(
                "$name: separate occlusion mode (> 1.5) must sample materialParams_uOcclusionMap.r with uKhrOcclusionXform",
                src.contains("if (materialParams.uUseOcclusionMap > 1.5)") &&
                    src.contains("vec2 occUv = khrUv(uv, materialParams.uKhrOcclusionXform, materialParams.uKhrOcclusionRotation);") &&
                    src.contains("float occSample = texture(materialParams_uOcclusionMap, occUv).r;") &&
                    src.contains("material.ambientOcclusion = mix(1.0, occSample, materialParams.uOcclusionStrength);"),
            )
            assertTrue(
                "$name: packed ORM mode (> 0.5 && uUseMetallicRoughnessMap > 0.5) must mix packedOcc with uOcclusionStrength",
                src.contains("else if (materialParams.uUseOcclusionMap > 0.5 && materialParams.uUseMetallicRoughnessMap > 0.5)") &&
                    src.contains("material.ambientOcclusion = mix(1.0, packedOcc, materialParams.uOcclusionStrength);"),
            )
        }
    }

    @Test
    fun occlusionIsOneWhenOcclusionMapIsDisabled() {
        for (name in litNames) {
            val src = mat(name)
            assertTrue("$name: occlusion must fall back to 1.0 when disabled", src.contains("material.ambientOcclusion = 1.0;"))
        }
    }

    @Test
    fun occlusionParametersAndSamplerAreDeclared() {
        for (name in litNames) {
            val src = mat(name)
            assertTrue("$name: uOcclusionStrength parameter must be declared", src.contains("{ type : float,  name : uOcclusionStrength }"))
            assertTrue("$name: uUseOcclusionMap parameter must be declared", src.contains("{ type : float,  name : uUseOcclusionMap }"))
            assertTrue("$name: uKhrOcclusionXform parameter must be declared", src.contains("{ type : float4, name : uKhrOcclusionXform }"))
            assertTrue("$name: uKhrOcclusionRotation parameter must be declared", src.contains("{ type : float,  name : uKhrOcclusionRotation }"))
            assertTrue("$name: uOcclusionMap sampler must be declared", src.contains("{ type : sampler2d, name : uOcclusionMap }"))
            assertFalse("$name: the old 'not consumed' gap wording must be gone", src.contains("not consumed"))
        }
    }
}
