package app.linkpoint.viewer.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression guards for Filament 1.81.0 deprecated API isolation and ColorGrading teardown:
 * 1. `WorldRenderer.kt` configures `ColorGrading` via non-deprecated `ToneMapper.Generic` /
 *    `ToneMapper.Linear` / `ColorGrading.Builder.toneMapper(...)` instead of the deprecated no-op
 *    `View.setToneMapping` or deprecated `ColorGrading.Builder.toneMapping`, and clears
 *    `view.colorGrading` before calling `engine.destroyColorGrading` and `engine.destroyView(view)`.
 * 2. `FilamentTextureUploads.kt` is the sole file under `app/src/main/kotlin/app/linkpoint/viewer/world`
 *    that references `Texture.PixelBufferDescriptor`, isolating the single `@Suppress("DEPRECATION")`.
 */
class FilamentDeprecationGuardTest {

    private fun worldDir(): File {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/world"),
            File("app/src/main/kotlin/app/linkpoint/viewer/world"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: throw AssertionError("world directory not found; tried: ${candidates.joinToString()}")
    }

    @Test
    fun worldRendererUsesLinearToneMapperAndDestroysColorGradingWithoutSetToneMapping() {
        val src = File(worldDir(), "WorldRenderer.kt").readText()

        assertTrue("WorldRenderer must use ToneMapper.Linear", src.contains("ToneMapper.Linear"))
        assertTrue("WorldRenderer must use ColorGrading.Builder.toneMapper", src.contains(".toneMapper("))
        assertFalse("WorldRenderer must not call deprecated View.setToneMapping", src.contains("setToneMapping("))
        assertFalse(
            "WorldRenderer must not call deprecated ColorGrading.Builder.toneMapping",
            src.contains(".toneMapping("),
        )

        val destroyStart = src.indexOf("fun destroy()")
        assertTrue("WorldRenderer.destroy() located", destroyStart >= 0)
        val destroyBody = src.substring(destroyStart)
        val clearGradingAt = destroyBody.indexOf("view.colorGrading = null")
        val destroyGradingAt = destroyBody.indexOf("engine.destroyColorGrading(")
        val destroyViewAt = destroyBody.indexOf("engine.destroyView(view)")
        assertTrue(
            "destroy() must clear view.colorGrading before engine.destroyColorGrading",
            clearGradingAt in 0 until destroyGradingAt,
        )
        assertTrue(
            "destroy() must call engine.destroyColorGrading before engine.destroyView(view)",
            destroyGradingAt in 0 until destroyViewAt,
        )
    }

    @Test
    fun filamentTextureUploadsIsolatesPixelBufferDescriptorInWorldPackage() {
        val dir = worldDir()
        val matchingFiles = dir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("Texture.PixelBufferDescriptor") }
            .map { it.relativeTo(dir).path }
            .sorted()
            .toList()

        assertEquals(
            "Only FilamentTextureUploads.kt may reference Texture.PixelBufferDescriptor in viewer.world",
            listOf("FilamentTextureUploads.kt"),
            matchingFiles,
        )

        val uploadsSrc = File(dir, "FilamentTextureUploads.kt").readText()
        val suppressCount = Regex("""^\s*@Suppress\("DEPRECATION"\)""", RegexOption.MULTILINE)
            .findAll(uploadsSrc)
            .count()
        assertEquals(
            "FilamentTextureUploads.kt should contain exactly one @Suppress(\"DEPRECATION\") annotation",
            1,
            suppressCount,
        )
    }
}
