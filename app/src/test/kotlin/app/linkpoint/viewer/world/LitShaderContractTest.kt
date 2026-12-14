package app.linkpoint.viewer.world

import app.linkpoint.core.scene.MatFileParser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Contract guards for all unified lit PBR Filament shaders (serving both static
 * and GPU-skinned faces: opaque, masked, and blended):
 *
 * - Filament's `prepareMaterial(material)` transforms `material.normal` from
 *   tangent space to world space (`shading_normal`). Any `material.normal`
 *   assignment after `prepareMaterial(material)` is ignored by Filament's
 *   directional and IBL lighting calculations, so normal map sampling must
 *   happen strictly before `prepareMaterial(material)`.
 * - Normal map samples are linear data and must never be sRGB-decoded.
 * - `material.emissive` uses exposure weight `0.0` so normalized glTF emissive
 *   textures and TextureEntry glow evaluate independently of Sunny-16 camera
 *   exposure and can reach Filament's bloom threshold.
 */
class LitShaderContractTest {

    private data class LitShaderSpec(
        val fileName: String,
        val normalUseFlag: String,
        val normalSampler: String,
    )

    private val litShaders = listOf(
        LitShaderSpec("prim_lit.mat", "materialParams.uUseNormalMap > 0.5", "materialParams_uNormalMap"),
        LitShaderSpec("prim_lit_mask.mat", "materialParams.uUseNormalMap > 0.5", "materialParams_uNormalMap"),
        LitShaderSpec("prim_lit_blend.mat", "materialParams.uUseNormalMap > 0.5", "materialParams_uNormalMap"),
    )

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

    @Test
    fun allSixLitShadersAssignNormalBeforePrepareMaterial() {
        val normalAssignPattern = Regex("""\bmaterial\.normal\s*=""")
        for (spec in litShaders) {
            val src = mat(spec.fileName)
            val materialFnStart = src.indexOf("void material(inout MaterialInputs material)")
            assertTrue("${spec.fileName}: material() entry point must exist", materialFnStart >= 0)
            val body = src.substring(materialFnStart)

            val gateIndex = body.indexOf("if (${spec.normalUseFlag})")
            val prepareIndex = body.indexOf("prepareMaterial(material);")
            val normalMatch = normalAssignPattern.find(body)

            assertTrue("${spec.fileName}: normal map gate '${spec.normalUseFlag}' must exist", gateIndex >= 0)
            assertTrue("${spec.fileName}: prepareMaterial(material) call must exist", prepareIndex >= 0)
            assertTrue("${spec.fileName}: material.normal assignment must exist", normalMatch != null)

            val normalIndex = normalMatch!!.range.first
            assertTrue(
                "${spec.fileName}: normal map gate must precede material.normal assignment",
                gateIndex < normalIndex,
            )
            assertTrue(
                "${spec.fileName}: material.normal assignment must strictly precede prepareMaterial(material)",
                normalIndex < prepareIndex,
            )
            assertFalse(
                "${spec.fileName}: material.normal must not be assigned after prepareMaterial(material)",
                normalAssignPattern.containsMatchIn(body.substring(prepareIndex)),
            )
        }
    }

    @Test
    fun allSixLitShadersSampleNormalMapsLinearly() {
        for (spec in litShaders) {
            val src = mat(spec.fileName)
            val normalSampleLines = src.lines().filter {
                it.contains(spec.normalSampler) && it.contains("texture(")
            }
            assertTrue("${spec.fileName}: must sample ${spec.normalSampler}", normalSampleLines.isNotEmpty())
            for (line in normalSampleLines) {
                assertFalse(
                    "${spec.fileName}: normal map sample must not apply srgbToLinear: $line",
                    line.contains("srgbToLinear"),
                )
            }
        }
    }

    @Test
    fun allSixLitShadersUseExposureIndependentEmissiveWeight() {
        for (spec in litShaders) {
            val src = mat(spec.fileName)
            assertTrue(
                "${spec.fileName}: must assign material.emissive with exposure weight 0.0",
                src.contains("material.emissive = vec4(emissive, 0.0);"),
            )
            assertFalse(
                "${spec.fileName}: must not assign material.emissive with exposure weight 1.0",
                src.contains("material.emissive = vec4(emissive, 1.0);"),
            )
        }
    }
}
