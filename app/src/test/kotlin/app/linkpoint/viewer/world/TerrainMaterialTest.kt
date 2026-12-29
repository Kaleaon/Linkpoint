package app.linkpoint.viewer.world

import app.linkpoint.core.scene.MatFileParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pins the lit Filament terrain material (`materials/terrain.mat`) and confirms manual single-light
 * uniforms and vertex varyings were removed so terrain receives Filament's scene lighting, sun/spot
 * shadows, and IBL.
 */
class TerrainMaterialTest {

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

    private fun worldFile(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/world/$name"),
            File("app/src/main/kotlin/app/linkpoint/viewer/world/$name"),
        )
        val f = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("$name not found; tried: ${candidates.joinToString()}")
        return f.readText()
    }

    private fun terrainMat(): String {
        val dir = materialsDir()
        val f = File(dir, "terrain.mat")
        assertTrue("terrain.mat missing under $dir", f.isFile)
        return MatFileParser.expandIncludes(f.readText()) { includePath ->
            File(File(dir, "include"), includePath).takeIf { it.isFile }?.readText()
                ?: File(dir, includePath).takeIf { it.isFile }?.readText()
        }
    }

    @Test
    fun terrainMaterialUsesLitShadingAndBlendedPbrParameters() {
        val src = terrainMat()
        assertTrue("terrain.mat must use shadingModel : lit", src.contains("shadingModel : lit"))
        assertFalse("terrain.mat must not use shadingModel : unlit", src.contains("shadingModel : unlit"))
        assertTrue("terrain.mat must require uv0 and tangents", src.contains("requires : [ uv0, tangents ]"))
        val pbrRequired = listOf(
            "{ type : sampler2dArray, name : uDetailArray }",
            "{ type : sampler2dArray, name : uNormalArray }",
            "{ type : sampler2dArray, name : uMrArray }",
            "{ type : sampler2dArray, name : uEmissiveArray }",
            "{ type : float4, name : uOcclusionUse }",
            "{ type : float4, name : uEmissiveUse }",
            "{ type : float3, name : uEmissiveFactor0 }",
            "{ type : float3, name : uEmissiveFactor1 }",
            "{ type : float3, name : uEmissiveFactor2 }",
            "{ type : float3, name : uEmissiveFactor3 }",
            "{ type : float,  name : uUseTriplanar }",
            "reflections : screenspace,",
            "material.normal = safeNormalize(mix(lowerNormal, upperNormal, f), vec3(0.0, 0.0, 1.0));",
            "textureGrad(materialParams_uMrArray, vec3(occuv, layer), occddx, occddy).a",
            "material.roughness = clamp(mrAo.x, 0.04, 1.0);",
            "material.metallic = clamp(mrAo.y, 0.0, 1.0);",
            "material.ambientOcclusion = clamp(mrAo.z, 0.0, 1.0);",
            "material.emissive = vec4(emissive, 1.0);",
            "{ type : float4, name : uBaseOffset01 }",
            "{ type : float4, name : uBaseOffset23 }",
            "{ type : float4, name : uNormalOffset01 }",
            "{ type : float4, name : uNormalOffset23 }",
            "{ type : float4, name : uMrOffset01 }",
            "{ type : float4, name : uMrOffset23 }",
            "{ type : float4, name : uOcclusionOffset01 }",
            "{ type : float4, name : uOcclusionOffset23 }",
            "{ type : float4, name : uEmissiveXform0 }",
            "{ type : float4, name : uEmissiveXform1 }",
            "{ type : float4, name : uEmissiveXform2 }",
            "{ type : float4, name : uEmissiveXform3 }",
            "{ type : float4, name : uEmissiveOffset01 }",
            "{ type : float4, name : uEmissiveOffset23 }",
        )
        for (snippet in pbrRequired) {
            assertTrue("terrain.mat missing PBR snippet: $snippet", snippet in src)
        }
        assertFalse("terrain.mat must not use legacy scalar rotation uniform uBaseRot", "uBaseRot" in src)
        assertFalse("terrain.mat must not use legacy scalar rotation uniform uNormalRot", "uNormalRot" in src)
        assertFalse("terrain.mat must not use legacy scalar rotation uniform uMrRot", "uMrRot" in src)

        // Stay well within Filament Feature Level 1 / OpenGL ES 3.0 budget with screenspace reflections (7 user samplers <= 9).
        val samplerCount = Regex("""\{\s*type\s*:\s*sampler2d(?:Array)?\b""").findAll(src).count()
        assertTrue("terrain.mat must use exactly 7 user samplers for ES 3.0 + SSR, found $samplerCount", samplerCount == 7)
    }

    @Test
    fun terrainMaterialUsesHardwareSrgbAndTwoLayerTextureGradSampling() {
        val src = terrainMat()
        val requiredSnippets = buildList {
            add("hardware sRGB decoding")
            add("pbr_lit_base_sample.glsl")
            add("vec2 khrUv(")
            add("vec2 khrGrad(")
            add("vec2 ddx = dFdx(tiled);")
            add("vec2 ddy = dFdy(tiled);")
            add("if (base < 0.5)")
            add("else if (base < 1.5)")
            add("vec3 srgbToLinear(vec3 c)")
            add("srgbToLinear(materialParams.uWaterFogColor)")
            add("materialParams_uDetailArray,")
            add("materialParams_uEmissiveArray,")
            add("material.baseColor = vec4(albedo, 1.0);")
            add("material.emissive = vec4(emissive, 1.0);")
            val channels = listOf("x", "y", "z", "w")
            for (i in 0..3) {
                add("materialParams.uDetailUse.${channels[i]} > 0.5")
                add("materialParams.uEmissiveUse.${channels[i]}")
                add("materialParams.uFallback$i")
                add("materialParams.uBaseColorFactor$i")
                add("materialParams.uEmissiveFactor$i")
            }
        }
        for (snippet in requiredSnippets) {
            assertTrue("terrain.mat missing required snippet: $snippet", snippet in src)
        }

        val forbiddenSnippets = buildList {
            for (i in 0..3) {
                add("{ type : sampler2d, name : uDetail$i }")
                add("srgbToLinear(materialParams.uFallback$i)")
                add("srgbToLinear(texture(materialParams_uDetail$i")
                add("texture(materialParams_uDetail$i")
                add("materialParams_uDetail$i")
            }
        }
        for (snippet in forbiddenSnippets) {
            assertFalse("terrain.mat must not contain: $snippet", snippet in src)
        }

        val branch0Idx = src.indexOf("if (base < 0.5)")
        val ddxIdx = src.indexOf("vec2 ddx = dFdx(tiled);")
        val ddyIdx = src.indexOf("vec2 ddy = dFdy(tiled);")
        assertTrue("terrain.mat must compute dFdx(tiled) before branching on base", ddxIdx in 0 until branch0Idx)
        assertTrue("terrain.mat must compute dFdy(tiled) before branching on base", ddyIdx in 0 until branch0Idx)
    }

    @Test
    fun terrainMaterialUsesSlopeGatedTriplanarProjectionWithPreBranchDerivatives() {
        val src = terrainMat()
        val requiredSnippets = listOf(
            "{ type : float,  name : uUseTriplanar }",
            "vec3 worldPos = getWorldPosition();",
            "mat3 worldTbn = getWorldTangentFrame();",
            "float triScale = materialParams.uTileScale / 256.0;",
            "vec2 rawDdxXZ = dFdx(rawUvXZ);",
            "vec2 rawDdyXZ = dFdy(rawUvXZ);",
            "vec2 rawDdxYZ = dFdx(rawUvYZ);",
            "vec2 rawDdyYZ = dFdy(rawUvYZ);",
            "bool useTriplanar = materialParams.uUseTriplanar > 0.5 && abs(worldGeoNormal.z) < slopeThreshold;",
            "transpose(worldTbn)",
            "vec3 safeNormalize(vec3 v, vec3 fallback)",
        )
        for (snippet in requiredSnippets) {
            assertTrue("terrain.mat missing triplanar snippet: $snippet", snippet in src)
        }

        fun offsetOf(token: String): Int = src.indexOf(token)

        val prepareIdx = offsetOf("prepareMaterial(material);")
        val useTriBranchIdx = offsetOf("if (useTriplanar)")
        val baseBranchIdx = offsetOf("if (base < 0.5)")
        val sampleLowerBranchIdx = offsetOf("if (sampleLower)")
        val sampleUpperBranchIdx = offsetOf("if (sampleUpper)")
        assertTrue("worldPos must be read before prepareMaterial", offsetOf("vec3 worldPos = getWorldPosition();") in 0 until prepareIdx)
        assertTrue("worldTbn must be read before prepareMaterial", offsetOf("mat3 worldTbn = getWorldTangentFrame();") in 0 until prepareIdx)

        for (deriv in listOf(
            "vec2 ddx = dFdx(tiled);",
            "vec2 ddy = dFdy(tiled);",
            "vec2 rawDdxXZ = dFdx(rawUvXZ);",
            "vec2 rawDdyXZ = dFdy(rawUvXZ);",
            "vec2 rawDdxYZ = dFdx(rawUvYZ);",
            "vec2 rawDdyYZ = dFdy(rawUvYZ);",
        )) {
            val derivIdx = offsetOf(deriv)
            assertTrue("derivative '$deriv' must precede if (useTriplanar)", derivIdx in 0 until useTriBranchIdx)
            assertTrue("derivative '$deriv' must precede if (base < 0.5)", derivIdx in 0 until baseBranchIdx)
            assertTrue("derivative '$deriv' must precede if (sampleLower)", derivIdx in 0 until sampleLowerBranchIdx)
            assertTrue("derivative '$deriv' must precede if (sampleUpper)", derivIdx in 0 until sampleUpperBranchIdx)
        }
    }

    @Test
    fun terrainMaterialPrunesNearZeroTriplanarAxesAndZeroWeightLayers() {
        val src = terrainMat()
        val pruningSnippets = listOf(
            "const float triWeightEps = 0.01;",
            "triW *= step(vec3(triWeightEps), triW);",
            "float prunedTriWSum = triW.x + triW.y + triW.z;",
            "triW = prunedTriWSum > 1e-5 ? (triW / prunedTriWSum) : vec3(0.0, 0.0, 1.0);",
            "if (triW.x <= 0.0 && triW.y <= 0.0)",
            "useTriplanar = false;",
            "const float layerWeightEps = 0.004;",
            "bool sampleLower = f < (1.0 - layerWeightEps);",
            "bool sampleUpper = f > layerWeightEps;",
            "f = !sampleUpper ? 0.0 : (!sampleLower ? 1.0 : f);",
            "anyNormal = (sampleLower && materialParams.uNormalUse.x > 0.5)",
            "|| (sampleUpper && materialParams.uNormalUse.y > 0.5);",
            "anyNormal = (sampleLower && materialParams.uNormalUse.y > 0.5)",
            "|| (sampleUpper && materialParams.uNormalUse.z > 0.5);",
            "anyNormal = (sampleLower && materialParams.uNormalUse.z > 0.5)",
            "|| (sampleUpper && materialParams.uNormalUse.w > 0.5);",
            "upperNormal = lowerNormal;",
            "lowerNormal = upperNormal;",
            "upper = lower;",
            "lower = upper;",
            "upperMrAo = lowerMrAo;",
            "lowerMrAo = upperMrAo;",
            "upperEmissive = lowerEmissive;",
            "lowerEmissive = upperEmissive;",
        )
        for (snippet in pruningSnippets) {
            assertTrue("terrain.mat missing pruning snippet: $snippet", snippet in src)
        }

        val helperSpecs = listOf(
            "vec3 sampleLayerDetail(" to "vec3 sampleLayerEmissive(",
            "vec3 sampleLayerEmissive(" to "vec3 sampleLayerNormalPlane(",
            "vec3 sampleLayerNormal(" to "vec3 sampleLayerMrPlane(",
            "vec3 sampleLayerMr(" to "void material(",
        )
        for ((startToken, endToken) in helperSpecs) {
            val afterStart = src.split(startToken, limit = 2)
            assertEquals("Expected single definition of $startToken", 2, afterStart.size)
            val body = afterStart[1].split(endToken, limit = 2)[0]
            for (guard in listOf("if (!useTriplanar)", "if (triW.z > 0.0)", "if (triW.y > 0.0)", "if (triW.x > 0.0)")) {
                assertTrue("Helper '$startToken' missing triplanar guard '$guard'", guard in body)
            }
        }
    }

    @Test
    fun terrainMaterialRemovesManualLightUniformsAndVertexBlock() {
        val src = terrainMat()
        assertFalse("terrain.mat must not declare uLightPos", src.contains("uLightPos"))
        assertFalse("terrain.mat must not declare uLightColor", src.contains("uLightColor"))
        assertFalse("terrain.mat must not declare uAmbientColor", src.contains("uAmbientColor"))
        assertFalse("terrain.mat must not declare custom variables block", src.contains("variables :"))
        assertFalse("terrain.mat must not declare a vertex shader block", src.contains("vertex {"))
    }

    @Test
    fun filamentRenderersNoLongerPushManualTerrainLightUniforms() {
        val terrainKt = worldFile("Terrain.kt")
        assertFalse("Terrain.kt must not write uLightPos", terrainKt.contains("\"uLightPos\""))
        assertFalse("Terrain.kt must not write uLightColor", terrainKt.contains("\"uLightColor\""))
        assertFalse("Terrain.kt must not write uAmbientColor", terrainKt.contains("\"uAmbientColor\""))
        assertFalse("Terrain.kt must not expose setLight", terrainKt.contains("fun setLight("))

        val worldRendererKt = worldFile("WorldRenderer.kt")
        assertFalse("WorldRenderer.kt must not call terrain.setLight", worldRendererKt.contains("terrain.setLight("))
    }

    @Test
    fun terrainMaterialDeclaresAndSamplesProjectorShadowMapUniforms() {
        val src = terrainMat()
        assertTrue("terrain.mat must declare uUseProjector", src.contains("{ type : float,  name : uUseProjector }"))
        assertTrue("terrain.mat must declare uProjShadow", src.contains("{ type : float,  name : uProjShadow }"))
        assertTrue("terrain.mat must declare uUseProjShadowMap", src.contains("{ type : float,  name : uUseProjShadowMap }"))
        assertTrue(
            "terrain.mat must declare uProjLightSpaceMatrix",
            src.contains("{ type : mat4,   name : uProjLightSpaceMatrix }"),
        )
        assertTrue(
            "terrain.mat must declare uProjShadowMap",
            src.contains("{ type : sampler2d, name : uProjShadowMap }"),
        )
        assertTrue(
            "terrain.mat must gate shadow-map sampling on uUseProjShadowMap",
            src.contains("if (materialParams.uUseProjShadowMap > 0.5) {"),
        )
        assertTrue(
            "terrain.mat must sample uProjShadowMap with 2x2 PCF",
            src.contains("materialParams_uProjShadowMap") && src.contains("projShadow = projPcf * 0.25;"),
        )
    }

    @Test
    fun terrainMaterialUsesTransparentPostLightingBlendingPostAddAndInlineWaterFog() {
        val src = terrainMat()
        assertTrue(
            "terrain.mat must declare postLightingBlending : transparent",
            src.contains("postLightingBlending : transparent,"),
        )
        assertTrue("terrain.mat must initialize postAdd accumulator", src.contains("vec3 postAdd = vec3(0.0);"))
        assertTrue("terrain.mat must accumulate projector term into postAdd", src.contains("postAdd += projDiffuse + projSpec + projAmb;"))
        assertTrue("terrain.mat must accumulate amblit term into postAdd", src.contains("postAdd += amblitTerm;"))
        assertFalse(
            "terrain.mat must never overwrite postLightingColor with alpha 1.0",
            src.contains("material.postLightingColor = vec4(projDiffuse + projAmb, 1.0);"),
        )
        assertFalse(
            "terrain.mat must not define dead void postLighting() stripped by matc",
            src.contains("void postLighting("),
        )
        assertTrue(
            "terrain.mat must write exposed postAdd with alpha 0.0 above water",
            src.contains("material.postLightingColor = vec4(postAdd * exposure, 0.0);"),
        )
        assertTrue(
            "terrain.mat must blend exposed underwater fog inline via postLightingColor",
            src.contains("(postAdd * D + srgbToLinear(materialParams.uWaterFogColor) * L) * exposure,") &&
                src.contains("clamp(1.0 - D, 0.0, 1.0)"),
        )
    }

    @Test
    fun registerTerrainInstanceInitializesProjectorShadowDefaultsBeforeCachedGlobals() {
        val materialsKt = worldFile("Materials.kt")
        val registerBody = materialsKt
            .substringAfter("fun registerTerrainInstance(")
            .substringBefore("fun unregisterTerrainInstance(")
        val shadowInitIdx = registerBody.indexOf("applyProjectorShadowToInstance(mi, null, null)")
        val cachedGlobalsIdx = registerBody.indexOf("applyCachedLitGlobals(mi, includeFog = true)")
        assertTrue(
            "registerTerrainInstance must initialize projector shadow defaults",
            shadowInitIdx >= 0,
        )
        assertTrue(
            "registerTerrainInstance must apply cached lit globals after shadow defaults",
            cachedGlobalsIdx > shadowInitIdx,
        )
    }

    @Test
    fun compiledLitAndTerrainFilamatAssetsContainProjectorShadowMapUniforms() {
        val prop = System.getProperty("linkpoint.generated.materials.dir")
        val assetDir = listOfNotNull(
            prop?.let { File(it) },
            File("build/generated/assets/materials"),
            File("app/build/generated/assets/materials"),
            File("src/main/assets/materials"),
            File("app/src/main/assets/materials"),
        ).firstOrNull { it.isDirectory }
            ?: throw AssertionError("generated assets/materials dir not found")

        val requiredUniforms = listOf("uUseProjShadowMap", "uProjLightSpaceMatrix", "uProjShadowMap", "uProjShadow")
        for (bundleName in listOf("prim_lit.filamat", "prim_lit_mask.filamat", "prim_lit_blend.filamat", "terrain.filamat")) {
            val bundle = File(assetDir, bundleName)
            assertTrue("$bundleName missing under $assetDir", bundle.isFile)
            val bytes = bundle.readBytes()
            val latin1 = String(bytes, Charsets.ISO_8859_1)
            for (uniform in requiredUniforms) {
                assertTrue(
                    "$bundleName is stale or missing required projector shadow uniform '$uniform'",
                    latin1.contains(uniform),
                )
            }
        }

        for (bundleName in listOf("prim_lit.filamat", "prim_lit_mask.filamat", "prim_lit_blend.filamat")) {
            val litFilamat = File(assetDir, bundleName).readBytes().toString(Charsets.ISO_8859_1)
            for (occUniform in listOf("uUseOcclusionMap", "uOcclusionMap", "uKhrOcclusionXform", "uKhrOcclusionRotation")) {
                assertTrue(
                    "$bundleName is stale or missing occlusion uniform '$occUniform'",
                    litFilamat.contains(occUniform),
                )
            }
        }

        val terrainFilamat = File(assetDir, "terrain.filamat").readBytes().toString(Charsets.ISO_8859_1)
        for (fogUniform in listOf("uWaterFogColor", "uWaterFogDensity", "uWaterFogKS", "uWaterHeight")) {
            assertTrue(
                "terrain.filamat is stale or missing underwater fog uniform '$fogUniform'",
                terrainFilamat.contains(fogUniform),
            )
        }
        for (
        pbrUniform in listOf(
            "uDetailArray",
            "uNormalArray",
            "uMrArray",
            "uEmissiveArray",
            "uNormalUse",
            "uMrUse",
            "uOcclusionUse",
            "uEmissiveUse",
            "uEmissiveFactor0",
            "uRoughnessFactors",
            "uMetallicFactors",
            "uNormalScales",
            "uOcclusionStrengths",
            "uBaseXform0",
            "uBaseOffset01",
            "uBaseOffset23",
            "uNormalOffset01",
            "uMrOffset01",
            "uOcclusionXform0",
            "uOcclusionOffset01",
            "uOcclusionOffset23",
            "uEmissiveXform0",
            "uEmissiveOffset01",
            "uEmissiveOffset23",
            "uUseTriplanar",
        )
        ) {
            assertTrue(
                "terrain.filamat is stale or missing PBR terrain uniform '$pbrUniform'",
                terrainFilamat.contains(pbrUniform),
            )
        }
        assertFalse(
            "terrain.filamat must not contain dead postLighting( symbol",
            terrainFilamat.contains("postLighting("),
        )
    }

    @Test
    fun resolveTerrainSrgbUseFlagEncodesHardwareSrgbAndLinearFallback() {
        assertEquals(0f, resolveTerrainSrgbUseFlag(applied = false, supportsSrgb8A8 = true), 0f)
        assertEquals(0f, resolveTerrainSrgbUseFlag(applied = false, supportsSrgb8A8 = false), 0f)
        assertEquals(1f, resolveTerrainSrgbUseFlag(applied = true, supportsSrgb8A8 = true), 0f)
        assertEquals(2f, resolveTerrainSrgbUseFlag(applied = true, supportsSrgb8A8 = false), 0f)
    }
}
