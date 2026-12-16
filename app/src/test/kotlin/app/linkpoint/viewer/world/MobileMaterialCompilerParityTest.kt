package app.linkpoint.viewer.world

import app.linkpoint.core.scene.MatFileParser
import com.google.android.filament.filamat.MaterialBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pure-JVM behavioral tests verifying runtime parity in [MobileMaterialCompiler] for
 * `postLightingBlending`, `specularAntiAliasing`, `specularAmbientOcclusion`, and
 * `multiBounceAmbientOcclusion`.
 */
class MobileMaterialCompilerParityTest {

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

    private fun expandedMat(name: String): String {
        val dir = materialsDir()
        val file = File(dir, name)
        assertTrue("$name missing under $dir", file.isFile)
        return MatFileParser.expandIncludes(file.readText()) { includePath ->
            File(File(dir, "include"), includePath).takeIf { it.isFile }?.readText()
                ?: File(dir, includePath).takeIf { it.isFile }?.readText()
        }
    }

    @Test
    fun mapSpecularAmbientOcclusionMapsCaseInsensitively() {
        assertEquals(
            MaterialBuilder.SpecularAmbientOcclusion.NONE,
            MobileMaterialCompiler.mapSpecularAmbientOcclusion("none"),
        )
        assertEquals(
            MaterialBuilder.SpecularAmbientOcclusion.NONE,
            MobileMaterialCompiler.mapSpecularAmbientOcclusion("NONE"),
        )
        assertEquals(
            MaterialBuilder.SpecularAmbientOcclusion.SIMPLE,
            MobileMaterialCompiler.mapSpecularAmbientOcclusion("simple"),
        )
        assertEquals(
            MaterialBuilder.SpecularAmbientOcclusion.SIMPLE,
            MobileMaterialCompiler.mapSpecularAmbientOcclusion("Simple"),
        )
        assertEquals(
            MaterialBuilder.SpecularAmbientOcclusion.BENT_NORMALS,
            MobileMaterialCompiler.mapSpecularAmbientOcclusion("bentNormals"),
        )
        assertEquals(
            MaterialBuilder.SpecularAmbientOcclusion.BENT_NORMALS,
            MobileMaterialCompiler.mapSpecularAmbientOcclusion("BENTNORMALS"),
        )
        assertEquals(
            MaterialBuilder.SpecularAmbientOcclusion.BENT_NORMALS,
            MobileMaterialCompiler.mapSpecularAmbientOcclusion("bent_normals"),
        )
        assertEquals(
            MaterialBuilder.SpecularAmbientOcclusion.BENT_NORMALS,
            MobileMaterialCompiler.mapSpecularAmbientOcclusion(" BENT_NORMALS "),
        )
        assertEquals(
            MaterialBuilder.SpecularAmbientOcclusion.NONE,
            MobileMaterialCompiler.mapSpecularAmbientOcclusion("unknown"),
        )
    }

    @Test
    fun mapBlendingMapsPostLightingBlendingModes() {
        assertEquals(MaterialBuilder.BlendingMode.ADD, MobileMaterialCompiler.mapBlending("add"))
        assertEquals(MaterialBuilder.BlendingMode.ADD, MobileMaterialCompiler.mapBlending("ADD"))
        assertEquals(MaterialBuilder.BlendingMode.TRANSPARENT, MobileMaterialCompiler.mapBlending("transparent"))
        assertEquals(MaterialBuilder.BlendingMode.OPAQUE, MobileMaterialCompiler.mapBlending("opaque"))
        assertEquals(MaterialBuilder.BlendingMode.MASKED, MobileMaterialCompiler.mapBlending("masked"))
        assertEquals(MaterialBuilder.BlendingMode.FADE, MobileMaterialCompiler.mapBlending("fade"))
        assertEquals(MaterialBuilder.BlendingMode.MULTIPLY, MobileMaterialCompiler.mapBlending("multiply"))
        assertEquals(MaterialBuilder.BlendingMode.SCREEN, MobileMaterialCompiler.mapBlending("screen"))
    }

    @Test
    fun canonicalLitMaterialsMapToExpectedBuilderEnums() {
        val expectedPostBlend = mapOf(
            "prim_lit.mat" to MaterialBuilder.BlendingMode.TRANSPARENT,
            "prim_lit_mask.mat" to MaterialBuilder.BlendingMode.TRANSPARENT,
            "prim_lit_blend.mat" to MaterialBuilder.BlendingMode.ADD,
            "terrain.mat" to MaterialBuilder.BlendingMode.TRANSPARENT,
            "prim_mirror.mat" to MaterialBuilder.BlendingMode.ADD,
        )

        for ((name, expectedMode) in expectedPostBlend) {
            val parsed = MatFileParser.parse(expandedMat(name))
            assertTrue("$name: specularAntiAliasing must be true", parsed.specularAntiAliasing)
            assertTrue("$name: multiBounceAmbientOcclusion must be true", parsed.multiBounceAmbientOcclusion)
            assertEquals(
                "$name: specularAmbientOcclusion must map to BENT_NORMALS",
                MaterialBuilder.SpecularAmbientOcclusion.BENT_NORMALS,
                MobileMaterialCompiler.mapSpecularAmbientOcclusion(parsed.specularAmbientOcclusion!!),
            )
            assertEquals(
                "$name: postLightingBlending must map to $expectedMode",
                expectedMode,
                MobileMaterialCompiler.mapBlending(parsed.postLightingBlending!!),
            )
        }
    }

    @Test
    fun cacheFileNameInvalidatesWhenSpecularAaAoDirectivesChange() {
        val oldSrc = """
            material {
                name : prim_lit,
                shadingModel : lit,
                blending : opaque,
                postLightingBlending : transparent
            }
            fragment { void material(inout MaterialInputs material) { prepareMaterial(material); } }
        """.trimIndent()
        val newSrc = """
            material {
                name : prim_lit,
                shadingModel : lit,
                blending : opaque,
                postLightingBlending : transparent,
                specularAntiAliasing : true,
                specularAmbientOcclusion : bentNormals,
                multiBounceAmbientOcclusion : true
            }
            fragment { void material(inout MaterialInputs material) { prepareMaterial(material); } }
        """.trimIndent()

        val oldKey = MobileMaterialCompiler.cacheFileName("prim_lit", MaterialBuilder.TargetApi.OPENGL.name, oldSrc)
        val newKey = MobileMaterialCompiler.cacheFileName("prim_lit", MaterialBuilder.TargetApi.OPENGL.name, newSrc)
        assertNotEquals("Updated .mat directives must invalidate filamat_cache filename", oldKey, newKey)
    }
}
