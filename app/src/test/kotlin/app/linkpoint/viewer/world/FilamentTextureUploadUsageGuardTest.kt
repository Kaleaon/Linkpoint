package app.linkpoint.viewer.world

import com.google.android.filament.Texture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression guards for Filament 1.81's strict uploadability precondition
 * (`IllegalArgumentException: Precondition in setImageCommon:478 reason: Texture is not uploadable.`,
 * which aborts JNI with SIGABRT — GitHub issue #758).
 *
 * In Filament 1.81.x, any `Texture` receiving CPU pixel uploads via `Texture.setImage(...)`
 * (including via `Texture.uploadImage(...)` in `FilamentTextureUploads.kt`) must include
 * `Texture.Usage.UPLOADABLE` (bit `8`, included in `Texture.Usage.DEFAULT = UPLOADABLE | SAMPLEABLE`).
 * Passing an explicit `.usage(Texture.Usage.SAMPLEABLE)` or attachment-only flag mask without
 * `UPLOADABLE` overwrites the builder's `DEFAULT` usage and triggers the native crash.
 */
class FilamentTextureUploadUsageGuardTest {

    private fun worldDir(): File {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/world"),
            File("app/src/main/kotlin/app/linkpoint/viewer/world"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: throw AssertionError("world directory not found; tried: ${candidates.joinToString()}")
    }

    @Test
    fun filamentUsageConstantsSatisfyUploadableContract() {
        assertNotEquals(
            "Texture.Usage.DEFAULT must include Texture.Usage.UPLOADABLE",
            0,
            Texture.Usage.DEFAULT and Texture.Usage.UPLOADABLE,
        )
        assertNotEquals(
            "Texture.Usage.DEFAULT must include Texture.Usage.SAMPLEABLE",
            0,
            Texture.Usage.DEFAULT and Texture.Usage.SAMPLEABLE,
        )
        assertEquals(
            "Texture.Usage.SAMPLEABLE alone lacks UPLOADABLE and would crash setImageCommon:478",
            0,
            Texture.Usage.SAMPLEABLE and Texture.Usage.UPLOADABLE,
        )
        assertNotEquals(
            "Mipmapped texture usage (DEFAULT or GEN_MIPMAPPABLE) must include UPLOADABLE",
            0,
            (Texture.Usage.DEFAULT or Texture.Usage.GEN_MIPMAPPABLE) and Texture.Usage.UPLOADABLE,
        )
    }

    @Test
    fun reflectionsManagerBuildsCubemapWithUploadableUsage() {
        val src = stripComments(File(worldDir(), "ReflectionsManager.kt").readText())
        val buildTextureStart = src.indexOf("private fun buildTexture(")
        assertTrue("ReflectionsManager.buildTexture located", buildTextureStart >= 0)
        val buildTextureBody = src.substring(buildTextureStart)
        val nextFun = buildTextureBody.indexOf("\n    fun ", startIndex = 1)
        val section = if (nextFun > 0) buildTextureBody.substring(0, nextFun) else buildTextureBody

        assertFalse(
            "ReflectionsManager.buildTexture must not pass bare Texture.Usage.SAMPLEABLE",
            Regex("""\.usage\(\s*Texture\.Usage\.SAMPLEABLE\s*\)""").containsMatchIn(section),
        )
        assertTrue(
            "ReflectionsManager.buildTexture must include Texture.Usage.DEFAULT or Texture.Usage.UPLOADABLE",
            section.contains(".usage(Texture.Usage.DEFAULT)") ||
                Regex("""\.usage\([^)]*Texture\.Usage\.UPLOADABLE[^)]*\)""").containsMatchIn(section),
        )
    }

    @Test
    fun allCpuUploadedTextureBuildersInWorldPackageAllowUploadableUsage() {
        val dir = worldDir()
        val ktFiles = dir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.relativeTo(dir).path }
            .toList()

        val violations = mutableListOf<String>()
        var auditedBuilderCount = 0

        for (file in ktFiles) {
            val relPath = file.relativeTo(dir).path
            val src = stripComments(file.readText())
            val builders = extractTextureBuilders(src)
            if (builders.isEmpty()) continue
            auditedBuilderCount += builders.size

            val hasCpuUpload = CPU_UPLOAD_CALL_REGEX.containsMatchIn(src)
            if (!hasCpuUpload) continue

            violations += findNonUploadableBuilders(relPath, src, builders)
        }

        assertTrue(
            "Expected to audit at least 6 Texture.Builder sites across viewer.world, found $auditedBuilderCount",
            auditedBuilderCount >= 6,
        )
        assertEquals(
            "All Texture.Builder chains in files calling setImage/uploadImage must allow Texture.Usage.UPLOADABLE",
            emptyList<String>(),
            violations,
        )
    }

    @Test
    fun attachmentOnlyRenderTargetPassesNeverInvokeCpuImageUploads() {
        val dir = worldDir()
        for (fileName in listOf("ProjectorShadowPass.kt", "RefractionPass.kt", "OffscreenRenderTarget2D.kt")) {
            val src = stripComments(File(dir, fileName).readText())
            assertFalse(
                "$fileName builds attachment-only textures without UPLOADABLE and must not call setImage/uploadImage",
                CPU_UPLOAD_CALL_REGEX.containsMatchIn(src),
            )
        }
    }

    @Test
    fun guardDetectsSampleableOnlyAndAttachmentOnlyUsageOnUploadedTextures() {
        val badInline = """
            val tex = Texture.Builder()
                .width(64).height(64).levels(1)
                .sampler(Texture.Sampler.SAMPLER_CUBEMAP)
                .format(Texture.InternalFormat.R11F_G11F_B10F)
                .usage(Texture.Usage.SAMPLEABLE)
                .build(engine)
            tex.uploadImage(engine, 0, buf, Texture.Format.RGBA, Texture.Type.UBYTE)
        """.trimIndent()
        val inlineViolations = findNonUploadableBuilders("BadInline.kt", badInline, extractTextureBuilders(badInline))
        assertEquals(1, inlineViolations.size)

        val badBranch = """
            val usage = if (mip) {
                Texture.Usage.DEFAULT or Texture.Usage.GEN_MIPMAPPABLE
            } else {
                Texture.Usage.SAMPLEABLE
            }
            val tex = Texture
                .Builder()
                .width(64).height(64).levels(1)
                .usage(usage)
                .build(engine)
            tex.setImage(engine, 0, descriptor)
        """.trimIndent()
        val branchViolations = findNonUploadableBuilders("BadBranch.kt", badBranch, extractTextureBuilders(badBranch))
        assertEquals(1, branchViolations.size)

        val goodExplicit = """
            val tex = Texture.Builder()
                .width(64).height(64).levels(1)
                .usage(Texture.Usage.SAMPLEABLE or Texture.Usage.UPLOADABLE)
                .build(engine)
            tex.setImage(engine, 0, descriptor)
        """.trimIndent()
        val goodViolations = findNonUploadableBuilders("Good.kt", goodExplicit, extractTextureBuilders(goodExplicit))
        assertEquals(emptyList<String>(), goodViolations)
    }

    private data class BuilderSite(
        val startOffset: Int,
        val chain: String,
    )

    private fun stripComments(src: String): String {
        val withoutBlock = BLOCK_COMMENT_REGEX.replace(src, "")
        return LINE_COMMENT_REGEX.replace(withoutBlock, "")
    }

    private fun extractTextureBuilders(src: String): List<BuilderSite> = TEXTURE_BUILDER_CHAIN_REGEX.findAll(src)
        .map { match -> BuilderSite(match.range.first, match.value) }
        .toList()

    private fun findNonUploadableBuilders(
        relPath: String,
        src: String,
        builders: List<BuilderSite>,
    ): List<String> {
        val violations = mutableListOf<String>()
        for (builder in builders) {
            val usageMatch = USAGE_CALL_REGEX.find(builder.chain) ?: continue
            val usageArg = usageMatch.groupValues[1].trim()
            if (expressionGuaranteesUploadable(usageArg)) continue

            // Support local `val <name> = ...` declarations immediately preceding the builder.
            if (IDENTIFIER_REGEX.matches(usageArg)) {
                val prefix = src.substring(0, builder.startOffset)
                val declRegex = Regex("""val\s+${Regex.escape(usageArg)}\s*=\s*""")
                val lastDecl = declRegex.findAll(prefix).lastOrNull()
                if (lastDecl != null) {
                    val rhs = prefix.substring(lastDecl.range.last + 1)
                    if (localUsageDeclarationGuaranteesUploadable(rhs)) continue
                }
            }
            violations += "$relPath: Texture.Builder().usage($usageArg) does not include Texture.Usage.UPLOADABLE or Texture.Usage.DEFAULT"
        }
        return violations
    }

    private fun expressionGuaranteesUploadable(expr: String): Boolean = expr.contains("Texture.Usage.UPLOADABLE") || expr.contains("Texture.Usage.DEFAULT")

    private fun localUsageDeclarationGuaranteesUploadable(rhs: String): Boolean {
        // Every `Texture.Usage.*` line/branch in the local declaration must include DEFAULT or UPLOADABLE.
        val usageLines = rhs.lines()
            .takeWhile { line ->
                val trimmed = line.trimStart()
                !trimmed.startsWith("val ") &&
                    !trimmed.startsWith("var ") &&
                    trimmed != "Texture" &&
                    !trimmed.startsWith("Texture.Builder")
            }
            .filter { it.contains("Texture.Usage.") }
        return usageLines.isNotEmpty() && usageLines.all { line -> expressionGuaranteesUploadable(line) }
    }

    companion object {
        private val BLOCK_COMMENT_REGEX = Regex("""/\*[\s\S]*?\*/""")
        private val LINE_COMMENT_REGEX = Regex("""//[^\n]*""")
        private val TEXTURE_BUILDER_CHAIN_REGEX = Regex("""Texture\s*\.\s*Builder\s*\(\s*\)[\s\S]*?\.build\s*\(""")
        private val USAGE_CALL_REGEX = Regex("""\.usage\s*\(([^)]*)\)""")
        private val CPU_UPLOAD_CALL_REGEX = Regex("""\.(?:setImage|uploadImage)\s*\(""")
        private val IDENTIFIER_REGEX = Regex("""[A-Za-z_][A-Za-z0-9_]*""")
    }
}
