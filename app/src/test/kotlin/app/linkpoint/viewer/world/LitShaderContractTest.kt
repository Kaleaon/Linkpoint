package app.linkpoint.viewer.world

import app.linkpoint.core.scene.MatFileParser
import app.linkpoint.core.scene.SpotProjector
import app.linkpoint.core.scene.Vec3
import com.google.android.filament.Material
import com.google.android.filament.filamat.MaterialBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Contract guards for all unified lit PBR Filament shaders (serving both static
 * and GPU-skinned faces: opaque, masked, and blended) and double-sided support
 * across all five prim/mesh Filament materials:
 *
 * - Filament's `prepareMaterial(material)` transforms `material.normal` from
 *   tangent space to world space (`shading_normal`). Any `material.normal`
 *   assignment after `prepareMaterial(material)` is ignored by Filament's
 *   directional and IBL lighting calculations, so normal map sampling must
 *   happen strictly before `prepareMaterial(material)`.
 * - Normal map samples are linear data and must never be sRGB-decoded.
 * - `material.emissive` uses exposure weight `1.0` and `material.postLightingColor.rgb`
 *   is scaled by `getExposure()` so glTF emissive textures, TextureEntry glow,
 *   emissive alpha masks, spot-light projectors, analytic amblit, and underwater
 *   fog scale in lockstep with adaptive camera exposure while preserving `1.0x`
 *   output at `0.0 EV`.
 * - All five prim/mesh materials (`prim_lit`, `prim_lit_mask`, `prim_lit_blend`,
 *   `prim`, `prim_blend`) explicitly declare `doubleSided : false` so `matc`
 *   emits `MAT_DOSS=0x01` (`MaterialDoubleSidedSet`, enabling runtime
 *   `MaterialInstance.setDoubleSided` and the `_doubleSided` uniform) while
 *   keeping `MAT_DOSI=0x00` (`MaterialDoubleSided`, single-sided default) and
 *   `MAT_CUMO=0x02` (back-face culling default).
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
        LitShaderSpec("prim_lit_blend_2pass.mat", "materialParams.uUseNormalMap > 0.5", "materialParams_uNormalMap"),
    )

    private val primMaterials = listOf(
        "prim_lit",
        "prim_lit_mask",
        "prim_lit_blend",
        "prim",
        "prim_mask",
        "prim_blend",
    )

    private val ssrLitMaterials = setOf(
        "prim_lit",
        "prim_lit_mask",
        "prim_lit_blend",
        "prim_lit_blend_2pass",
        "terrain",
        "prim_mirror",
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

    private fun assetsMaterialsDir(): File {
        val prop = System.getProperty("linkpoint.generated.materials.dir")
        val candidates = listOfNotNull(
            prop?.let { File(it) },
            File("build/generated/assets/materials"),
            File("app/build/generated/assets/materials"),
            File("src/main/assets/materials"),
            File("app/src/main/assets/materials"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: throw AssertionError("generated assets/materials dir not found; tried: ${candidates.joinToString()}")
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

    private fun extractMaterialHeaderBlock(rawMat: String): String {
        val withoutLineComments = rawMat.lines().joinToString("\n") { line ->
            val commentIdx = line.indexOf("//")
            if (commentIdx >= 0) line.substring(0, commentIdx) else line
        }
        val match = Regex("""\bmaterial\s*\{""").find(withoutLineComments)
            ?: throw AssertionError("material { ... } header block not found")
        val openBrace = match.range.last
        var depth = 0
        for (i in openBrace until withoutLineComments.length) {
            when (withoutLineComments[i]) {
                '{' -> depth++

                '}' -> {
                    depth--
                    if (depth == 0) {
                        return withoutLineComments.substring(openBrace + 1, i)
                    }
                }
            }
        }
        throw AssertionError("Unterminated material { ... } header block")
    }

    private fun parseFilamatChunks(bytes: ByteArray): Map<String, ByteArray> {
        val chunks = LinkedHashMap<String, ByteArray>()
        var offset = 0
        while (offset < bytes.size) {
            assertTrue("Truncated chunk header at offset $offset", offset + 12 <= bytes.size)
            val tagChars = CharArray(8) { idx -> bytes[offset + 7 - idx].toInt().toChar() }
            val tag = String(tagChars)
            val size = ByteBuffer.wrap(bytes, offset + 8, 4).order(ByteOrder.LITTLE_ENDIAN).int
            assertTrue("Invalid chunk size $size for $tag at offset $offset", size >= 0 && offset + 12 + size <= bytes.size)
            chunks[tag] = bytes.copyOfRange(offset + 12, offset + 12 + size)
            offset += 12 + size
        }
        assertEquals("Chunk table did not terminate cleanly at EOF", bytes.size, offset)
        return chunks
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
    fun allLitShadersApplyCameraExposureToEmissiveAndPostLighting() {
        for (spec in litShaders) {
            val src = mat(spec.fileName)
            assertTrue(
                "${spec.fileName}: must assign material.emissive with exposure weight 1.0",
                src.contains("material.emissive = vec4(emissive, 1.0);"),
            )
            assertFalse(
                "${spec.fileName}: must not assign material.emissive with exposure weight 0.0",
                src.contains("material.emissive = vec4(emissive, 0.0);"),
            )
            val postAssignIdx = src.lastIndexOf("material.postLightingColor = vec4(")
            assertTrue(
                "${spec.fileName}: must assign material.postLightingColor",
                postAssignIdx >= 0,
            )
            assertTrue(
                "${spec.fileName}: must scale material.postLightingColor RGB by getExposure()",
                src.contains("getExposure()"),
            )
        }

        val terrainSrc = mat("terrain.mat")
        val terrainPostAssignIdx = terrainSrc.lastIndexOf("material.postLightingColor = vec4(")
        assertTrue("terrain.mat: must assign material.postLightingColor", terrainPostAssignIdx >= 0)
        assertTrue(
            "terrain.mat: must scale material.postLightingColor RGB by getExposure()",
            terrainSrc.contains("float exposure = getExposure();") &&
                terrainSrc.contains("material.postLightingColor = vec4(postAdd * exposure, 0.0);"),
        )
    }

    @Test
    fun allFivePrimMaterialsExplicitlyDeclareDoubleSidedFalseInHeader() {
        val dir = materialsDir()
        val doubleSidedFalsePattern = Regex("""\bdoubleSided\s*:\s*false\b""")
        val doubleSidedTruePattern = Regex("""\bdoubleSided\s*:\s*true\b""")
        for (name in primMaterials) {
            val matFile = File(dir, "$name.mat")
            assertTrue("$name.mat missing under $dir", matFile.isFile)
            val header = extractMaterialHeaderBlock(matFile.readText())
            assertTrue(
                "$name.mat: material { ... } header must explicitly declare 'doubleSided : false' so matc enables per-instance setDoubleSided()",
                doubleSidedFalsePattern.containsMatchIn(header),
            )
            assertFalse(
                "$name.mat: material { ... } header must not default doubleSided to true",
                doubleSidedTruePattern.containsMatchIn(header),
            )
        }
    }

    @Test
    fun allFivePrimFilamatBinariesEnableDoubleSidedCapabilityWithSingleSidedDefault() {
        val assetDir = assetsMaterialsDir()
        for (name in primMaterials) {
            val filamat = File(assetDir, "$name.filamat")
            assertTrue("$name.filamat missing under $assetDir", filamat.isFile)
            val chunks = parseFilamatChunks(filamat.readBytes())

            val doss = chunks["MAT_DOSS"]
            assertNotNull("$name.filamat missing MAT_DOSS chunk", doss)
            assertEquals("$name.filamat MAT_DOSS chunk must be 1 byte", 1, doss!!.size)
            assertEquals(
                "$name.filamat must have MAT_DOSS=0x01 (doubleSided capability enabled for runtime setDoubleSided)",
                0x01.toByte(),
                doss[0],
            )

            val dosi = chunks["MAT_DOSI"]
            assertNotNull("$name.filamat missing MAT_DOSI chunk", dosi)
            assertEquals("$name.filamat MAT_DOSI chunk must be 1 byte", 1, dosi!!.size)
            assertEquals(
                "$name.filamat must have MAT_DOSI=0x00 (single-sided default)",
                0x00.toByte(),
                dosi[0],
            )

            val cumo = chunks["MAT_CUMO"]
            assertNotNull("$name.filamat missing MAT_CUMO chunk", cumo)
            assertEquals("$name.filamat MAT_CUMO chunk must be 1 byte", 1, cumo!!.size)
            assertEquals(
                "$name.filamat must preserve MAT_CUMO=0x02 (back-face culling default)",
                0x02.toByte(),
                cumo[0],
            )
        }
    }

    @Test
    fun allLitShadersDecodeCompactedRgb565BaseAndEmissiveTexturesWhenFlagExceedsOnePointFive() {
        for (spec in litShaders) {
            val src = mat(spec.fileName)
            assertTrue(
                "${spec.fileName}: must sRGB-decode base texture when uUseTexture > 1.5",
                src.contains("if (materialParams.uUseTexture > 1.5)") &&
                    src.contains("tex.rgb = srgbToLinear(tex.rgb);"),
            )
            assertTrue(
                "${spec.fileName}: must sRGB-decode emissive texture when uUseEmissiveMap > 1.5",
                src.contains("if (materialParams.uUseEmissiveMap > 1.5)") &&
                    src.contains("emissiveTex = srgbToLinear(emissiveTex);"),
            )
        }
    }

    @Test
    fun litColorUseFlagAndPreviewPromotionRebindUpdateSrgbDecodeFlagsWithoutTouchingNormalOrUnlit() {
        // Initial bind flag encoding: 0f = none, 1f = hardware sRGB / linear, 2f = compacted RGB565 sRGB decode.
        assertEquals(0f, TextureRebindLogic.resolveLitColorUseFlag(hasTexture = false, requiresShaderSrgbDecode = false), 0f)
        assertEquals(0f, TextureRebindLogic.resolveLitColorUseFlag(hasTexture = false, requiresShaderSrgbDecode = true), 0f)
        assertEquals(1f, TextureRebindLogic.resolveLitColorUseFlag(hasTexture = true, requiresShaderSrgbDecode = false), 0f)
        assertEquals(2f, TextureRebindLogic.resolveLitColorUseFlag(hasTexture = true, requiresShaderSrgbDecode = true), 0f)

        // Preview promotion (SRGB8_A8 -> RGB565) updates lit uUseTexture / uUseEmissiveMap to 2f.
        assertEquals(
            2f,
            TextureRebindLogic.resolveRebindUseFlag(
                hasReplacement = true,
                isLitMaterial = true,
                useFlagParam = "uUseTexture",
                replacementRequiresShaderSrgbDecode = true,
            ),
        )
        assertEquals(
            2f,
            TextureRebindLogic.resolveRebindUseFlag(
                hasReplacement = true,
                isLitMaterial = true,
                useFlagParam = "uUseEmissiveMap",
                replacementRequiresShaderSrgbDecode = true,
            ),
        )
        // Replacement with hardware-decoded SRGB8_A8 sets flag back to 1f.
        assertEquals(
            1f,
            TextureRebindLogic.resolveRebindUseFlag(
                hasReplacement = true,
                isLitMaterial = true,
                useFlagParam = "uUseTexture",
                replacementRequiresShaderSrgbDecode = false,
            ),
        )
        // Eviction (no replacement) zeroes out the use flag on all slots.
        assertEquals(
            0f,
            TextureRebindLogic.resolveRebindUseFlag(
                hasReplacement = false,
                isLitMaterial = true,
                useFlagParam = "uUseTexture",
                replacementRequiresShaderSrgbDecode = true,
            ),
        )
        // Normal maps and metallic-roughness maps are untouched during replacement.
        assertEquals(
            null,
            TextureRebindLogic.resolveRebindUseFlag(
                hasReplacement = true,
                isLitMaterial = true,
                useFlagParam = "uUseNormalMap",
                replacementRequiresShaderSrgbDecode = true,
            ),
        )
        assertEquals(
            null,
            TextureRebindLogic.resolveRebindUseFlag(
                hasReplacement = true,
                isLitMaterial = true,
                useFlagParam = "uUseMetallicRoughnessMap",
                replacementRequiresShaderSrgbDecode = true,
            ),
        )
        // Unlit materials share the hardware sRGB / RGB565 uUseTexture and uUseEmissiveMap contract.
        assertEquals(
            2f,
            TextureRebindLogic.resolveRebindUseFlag(
                hasReplacement = true,
                isLitMaterial = false,
                useFlagParam = "uUseTexture",
                replacementRequiresShaderSrgbDecode = true,
            ),
        )
        assertEquals(
            1f,
            TextureRebindLogic.resolveRebindUseFlag(
                hasReplacement = true,
                isLitMaterial = false,
                useFlagParam = "uUseTexture",
                replacementRequiresShaderSrgbDecode = false,
            ),
        )
        assertEquals(
            2f,
            TextureRebindLogic.resolveRebindUseFlag(
                hasReplacement = true,
                isLitMaterial = false,
                useFlagParam = "uUseEmissiveMap",
                replacementRequiresShaderSrgbDecode = true,
            ),
        )
        assertEquals(
            1f,
            TextureRebindLogic.resolveRebindUseFlag(
                hasReplacement = true,
                isLitMaterial = false,
                useFlagParam = "uUseEmissiveMap",
                replacementRequiresShaderSrgbDecode = false,
            ),
        )
    }

    @Test
    fun allFiveLitMaterialsDeclareScreenspaceReflectionsInHeader() {
        val dir = materialsDir()
        val reflectionsPattern = Regex("""\breflections\s*:\s*screenspace\b""")
        for (name in ssrLitMaterials) {
            val matFile = File(dir, "$name.mat")
            assertTrue("$name.mat missing under $dir", matFile.isFile)
            val header = extractMaterialHeaderBlock(matFile.readText())
            assertTrue(
                "$name.mat: material { ... } header must declare 'reflections : screenspace'",
                reflectionsPattern.containsMatchIn(header),
            )
            val parsed = MatFileParser.parse(mat("$name.mat"))
            assertEquals(
                "$name.mat: MatFileParser must parse reflections as screenspace",
                "screenspace",
                parsed.reflections,
            )
        }
    }

    @Test
    fun litFilamatBinariesEncodeScreenSpaceReflectionsAndUnlitRemainDefault() {
        val assetDir = assetsMaterialsDir()
        val filamatFiles = assetDir.listFiles { file -> file.isFile && file.extension == "filamat" }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue("Expected compiled .filamat assets under $assetDir", filamatFiles.isNotEmpty())

        val seenLit = mutableSetOf<String>()
        var unlitCount = 0
        for (filamat in filamatFiles) {
            val name = filamat.nameWithoutExtension
            val chunks = parseFilamatChunks(filamat.readBytes())
            val refl = chunks["MAT_REFL"]
            assertNotNull("$name.filamat missing MAT_REFL chunk", refl)
            assertEquals("$name.filamat MAT_REFL chunk must be 1 byte", 1, refl!!.size)
            if (name in ssrLitMaterials) {
                seenLit += name
                assertEquals(
                    "$name.filamat must encode MAT_REFL=0x01 (ReflectionMode::SCREEN_SPACE)",
                    0x01.toByte(),
                    refl[0],
                )
            } else {
                unlitCount++
                assertEquals(
                    "$name.filamat (non-lit) must preserve MAT_REFL=0x00 (ReflectionMode::DEFAULT)",
                    0x00.toByte(),
                    refl[0],
                )
            }
        }
        assertEquals("All five SSR lit .filamat bundles must exist", ssrLitMaterials, seenLit)
        assertTrue("Expected non-lit .filamat assets to be verified", unlitCount >= 15)
    }

    @Test
    fun allMaterialSourcesKeepSsrVariantUnfiltered() {
        val dir = materialsDir()
        val matFiles = dir.listFiles { file -> file.isFile && file.extension == "mat" }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue("Expected .mat shader sources under $dir", matFiles.size >= 25)

        val seenNames = mutableSetOf<String>()
        for (matFile in matFiles) {
            val name = matFile.nameWithoutExtension
            seenNames += name
            val parsed = MatFileParser.parse(mat(matFile.name))
            assertFalse(
                "$name.mat must not include 'ssr' in variantFilter (Filament 1.82.0 requests Variant::SSR 0x39 when SSR is enabled; issue #2012)",
                parsed.variantFilter.any { it.equals("ssr", ignoreCase = true) },
            )
            val filterMask = MobileMaterialCompiler.mapVariantFilterMask(parsed.variantFilter)
            assertEquals(
                "$name.mat MobileMaterialCompiler variantFilter mask must not set UserVariantFilterBit.SSR",
                0,
                filterMask and Material.UserVariantFilterBit.SSR,
            )
        }
        assertTrue("sky.mat must be audited", "sky" in seenNames)
    }

    @Test
    fun allCompiledFilamatBundlesIncludeSsrVariantForRuntimeSsrToggle() {
        val assetDir = assetsMaterialsDir()
        val filamatFiles = assetDir.listFiles { file -> file.isFile && file.extension == "filamat" }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue("Expected compiled .filamat assets under $assetDir", filamatFiles.size >= 25)

        val seenNames = mutableSetOf<String>()
        for (filamat in filamatFiles) {
            val name = filamat.nameWithoutExtension
            seenNames += name
            val chunks = parseFilamatChunks(filamat.readBytes())

            val vflt = chunks["MAT_VFLT"]
            assertNotNull("$name.filamat missing MAT_VFLT chunk", vflt)
            assertEquals("$name.filamat MAT_VFLT chunk must be 4 bytes", 4, vflt!!.size)
            val variantFilterMask = ByteBuffer.wrap(vflt).order(ByteOrder.LITTLE_ENDIAN).int
            assertEquals(
                "$name.filamat MAT_VFLT must not filter UserVariantFilterBit.SSR (issue #2012)",
                0,
                variantFilterMask and Material.UserVariantFilterBit.SSR,
            )

            val spir = chunks["MAT_SPIR"]
            assertNotNull("$name.filamat missing MAT_SPIR chunk", spir)
            val spirBuf = ByteBuffer.wrap(spir!!).order(ByteOrder.LITTLE_ENDIAN)
            val shaderCount = spirBuf.long.toInt()
            assertTrue("$name.filamat MAT_SPIR must declare at least one shader", shaderCount > 0)
            var hasFragmentSsrVariant = false
            for (i in 0 until shaderCount) {
                val shaderModel = spirBuf.get().toInt() and 0xFF
                val variant = spirBuf.get().toInt() and 0xFF
                val stage = spirBuf.get().toInt() and 0xFF
                val dictIndex = spirBuf.int
                assertTrue("$name.filamat invalid MAT_SPIR shaderModel=$shaderModel dictIndex=$dictIndex", shaderModel > 0 && dictIndex >= 0)
                // Filament Variant::SSR = 0x39, ShaderStage::FRAGMENT = 1.
                if (variant == 0x39 && stage == 1) {
                    hasFragmentSsrVariant = true
                }
            }
            assertTrue(
                "$name.filamat MAT_SPIR must contain fragment shader variant 0x39 (SSR) to avoid prepareProgramSlow PostconditionPanic (issue #2012)",
                hasFragmentSsrVariant,
            )
        }
        assertTrue("sky.filamat must be verified", "sky" in seenNames)
    }

    @Test
    fun mobileMaterialCompilerMapsReflectionModeStrings() {
        assertEquals(
            MaterialBuilder.ReflectionMode.SCREEN_SPACE,
            MobileMaterialCompiler.mapReflectionMode("screenspace"),
        )
        assertEquals(
            MaterialBuilder.ReflectionMode.SCREEN_SPACE,
            MobileMaterialCompiler.mapReflectionMode("screen_space"),
        )
        assertEquals(
            MaterialBuilder.ReflectionMode.SCREEN_SPACE,
            MobileMaterialCompiler.mapReflectionMode("  SCREENSPACE  "),
        )
        assertEquals(
            MaterialBuilder.ReflectionMode.DEFAULT,
            MobileMaterialCompiler.mapReflectionMode("default"),
        )
        assertEquals(
            MaterialBuilder.ReflectionMode.DEFAULT,
            MobileMaterialCompiler.mapReflectionMode(""),
        )
        assertEquals(
            MaterialBuilder.ReflectionMode.DEFAULT,
            MobileMaterialCompiler.mapReflectionMode("ibl"),
        )
    }

    @Test
    fun allLitShadersDecodeSpotProjectorSamplesOnlyWhenFlagExceedsOnePointFive() {
        for (spec in litShaders) {
            val src = mat(spec.fileName)
            assertTrue(
                "${spec.fileName}: must guard projPlcol.rgb srgbToLinear decode with uUseProjector > 1.5",
                src.contains("vec4 projPlcol = textureLod(materialParams_uProjMap, projTc, projLod);\n                    if (materialParams.uUseProjector > 1.5) {\n                        projPlcol.rgb = srgbToLinear(projPlcol.rgb);\n                    }"),
            )
            assertTrue(
                "${spec.fileName}: must guard projAmbTex.rgb srgbToLinear decode with uUseProjector > 1.5",
                src.contains("vec4 projAmbTex = textureLod(materialParams_uProjMap, projTc, materialParams.uProjLod);\n                    if (materialParams.uUseProjector > 1.5) {\n                        projAmbTex.rgb = srgbToLinear(projAmbTex.rgb);\n                    }"),
            )
        }
    }

    @Test
    fun terrainMaterialDecodesFallbackSrgbDetailEmissiveAndProjectorOnlyWhenFlagExceedsOnePointFive() {
        val src = mat("terrain.mat")
        assertTrue(
            "terrain.mat must decode detail XY sample via srgbToLinear when useDetail > 1.5",
            src.contains("if (useDetail > 1.5) {\n            cXY = srgbToLinear(cXY);\n        }"),
        )
        assertTrue(
            "terrain.mat must decode triplanar detail XZ/YZ samples via srgbToLinear when useDetail > 1.5",
            src.contains("if (useDetail > 1.5) {\n            cXZ = srgbToLinear(cXZ);\n            cYZ = srgbToLinear(cYZ);\n        }"),
        )
        assertTrue(
            "terrain.mat must decode emissive XY sample via srgbToLinear when useEmissive > 1.5",
            src.contains("if (useEmissive > 1.5) {\n            eXY = srgbToLinear(eXY);\n        }"),
        )
        assertTrue(
            "terrain.mat must decode triplanar emissive XZ/YZ samples via srgbToLinear when useEmissive > 1.5",
            src.contains("if (useEmissive > 1.5) {\n            eXZ = srgbToLinear(eXZ);\n            eYZ = srgbToLinear(eYZ);\n        }"),
        )
        assertTrue(
            "terrain.mat must decode projector diffuse sample via srgbToLinear when uUseProjector > 1.5",
            src.contains("vec4 projPlcol = textureLod(materialParams_uProjMap, projTc, projLod);\n                    if (materialParams.uUseProjector > 1.5) {\n                        projPlcol.rgb = srgbToLinear(projPlcol.rgb);\n                    }"),
        )
        assertTrue(
            "terrain.mat must decode projector ambient sample via srgbToLinear when uUseProjector > 1.5",
            src.contains("vec4 projAmbTex = textureLod(materialParams_uProjMap, projTc, materialParams.uProjLod);\n                    if (materialParams.uUseProjector > 1.5) {\n                        projAmbTex.rgb = srgbToLinear(projAmbTex.rgb);\n                    }"),
        )
    }

    @Test
    fun projectorUniformStateTracksShaderSrgbDecodeAcrossUpdatesAndReplacements() {
        val state = ProjectorUniformState<String>()
        val projector = SpotProjector(
            localId = 1L,
            texture = java.util.UUID.randomUUID(),
            origin = Vec3(0f, 0f, 5f),
            axis = Vec3(0f, 0f, -1f),
            right = Vec3(1f, 0f, 0f),
            up = Vec3(0f, 1f, 0f),
            tanHalfFov = 0.5f,
            aspect = 1f,
            near = 0.1f,
            far = 10.1f,
            range = 10f,
            focus = 0f,
            ambiance = 0.1f,
            projLod = 8f,
            colorR = 1f,
            colorG = 1f,
            colorB = 1f,
            falloff = 1f,
            size = 10f,
            center = Vec3(0f, 0f, 0f),
        )
        val texA = "proj-a"
        val texB = "proj-b"

        assertEquals(
            ProjectorUniformState.ReprojectAction.APPLY_PROJECTOR_ONLY,
            state.updateProjector(projector, texA, requiresShaderSrgbDecode = false),
        )
        assertFalse(state.currentProjectorRequiresShaderSrgbDecode)

        // Same projector & texture with changed decode requirement must re-apply.
        assertEquals(
            ProjectorUniformState.ReprojectAction.APPLY_PROJECTOR_ONLY,
            state.updateProjector(projector, texA, requiresShaderSrgbDecode = true),
        )
        assertTrue(state.currentProjectorRequiresShaderSrgbDecode)

        // Stationary frame with identical decode flag returns NONE.
        assertEquals(
            ProjectorUniformState.ReprojectAction.NONE,
            state.updateProjector(projector, texA, requiresShaderSrgbDecode = true),
        )

        // Preview promotion / replacement updates currentProjectorRequiresShaderSrgbDecode.
        state.onProjectorTextureReplaced(texB, replacementRequiresShaderSrgbDecode = false)
        assertFalse(state.currentProjectorRequiresShaderSrgbDecode)

        state.onProjectorTextureReplaced(texA, replacementRequiresShaderSrgbDecode = true)
        assertTrue(state.currentProjectorRequiresShaderSrgbDecode)

        // Eviction clears decode flag.
        state.onProjectorTextureReplaced(null, replacementRequiresShaderSrgbDecode = true)
        assertFalse(state.currentProjectorRequiresShaderSrgbDecode)
    }
}
