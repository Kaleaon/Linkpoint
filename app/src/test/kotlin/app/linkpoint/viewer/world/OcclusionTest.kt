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
    fun bothLitMaterialsFeedMrRedIntoOcclusionWithStrengthMix() {
        for (name in litNames) {
            val src = mat(name)
            assertTrue(
                "$name: R channel must feed material.ambientOcclusion blended by uOcclusionStrength",
                src.contains("material.ambientOcclusion = mix(1.0, mr.r, materialParams.uOcclusionStrength);"),
            )
        }
    }

    @Test
    fun occlusionIsOneWithoutTheMrMap() {
        for (name in litNames) {
            val src = mat(name)
            assertTrue("$name: occlusion must fall back to 1.0 without the MR map", src.contains("material.ambientOcclusion = 1.0;"))
        }
    }

    @Test
    fun occlusionStrengthParameterExists() {
        for (name in litNames) {
            val src = mat(name)
            assertTrue("$name: uOcclusionStrength parameter must be declared", src.contains("{ type : float,  name : uOcclusionStrength }"))
            assertFalse("$name: the old 'not consumed' gap wording must be gone", src.contains("not consumed"))
        }
    }
}
