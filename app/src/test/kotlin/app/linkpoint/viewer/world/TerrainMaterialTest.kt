package app.linkpoint.viewer.world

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
        val f = File(materialsDir(), "terrain.mat")
        assertTrue("terrain.mat missing under ${materialsDir()}", f.isFile)
        return f.readText()
    }

    @Test
    fun terrainMaterialUsesLitShadingAndBlendedPbrParameters() {
        val src = terrainMat()
        assertTrue("terrain.mat must use shadingModel : lit", src.contains("shadingModel : lit"))
        assertFalse("terrain.mat must not use shadingModel : unlit", src.contains("shadingModel : unlit"))
        assertTrue("terrain.mat must require uv0 and tangents", src.contains("requires : [ uv0, tangents ]"))
        val pbrRequired = listOf(
            "{ type : sampler2dArray, name : uNormalArray }",
            "{ type : sampler2dArray, name : uMrArray }",
            "material.normal = normalize(mix(lowerNormal, upperNormal, f));",
            "material.roughness = clamp(mrAo.x, 0.04, 1.0);",
            "material.metallic = clamp(mrAo.y, 0.0, 1.0);",
            "material.ambientOcclusion = clamp(mrAo.z, 0.0, 1.0);",
            "{ type : float4, name : uBaseOffset01 }",
            "{ type : float4, name : uBaseOffset23 }",
            "{ type : float4, name : uNormalOffset01 }",
            "{ type : float4, name : uNormalOffset23 }",
            "{ type : float4, name : uMrOffset01 }",
            "{ type : float4, name : uMrOffset23 }",
        )
        for (snippet in pbrRequired) {
            assertTrue("terrain.mat missing PBR snippet: $snippet", snippet in src)
        }
        assertFalse("terrain.mat must not use legacy scalar rotation uniform uBaseRot", "uBaseRot" in src)
        assertFalse("terrain.mat must not use legacy scalar rotation uniform uNormalRot", "uNormalRot" in src)
        assertFalse("terrain.mat must not use legacy scalar rotation uniform uMrRot", "uMrRot" in src)

        // Stay within Filament Feature Level 1 / OpenGL ES 3.0 budget (<= 10 user samplers).
        val samplerCount = Regex("""\{\s*type\s*:\s*sampler2d(?:Array)?\b""").findAll(src).count()
        assertTrue("terrain.mat must stay within <= 10 user samplers for ES 3.0, found $samplerCount", samplerCount <= 10)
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
            add("material.baseColor = vec4(albedo, 1.0);")
            val channels = listOf("x", "y", "z", "w")
            for (i in 0..3) {
                add("materialParams.uDetailUse.${channels[i]} > 0.5")
                add("materialParams_uDetail$i,")
                add("materialParams.uFallback$i")
                add("materialParams.uBaseColorFactor$i")
            }
        }
        for (snippet in requiredSnippets) {
            assertTrue("terrain.mat missing required snippet: $snippet", snippet in src)
        }

        val forbiddenSnippets = buildList {
            for (i in 0..3) {
                add("srgbToLinear(materialParams.uFallback$i)")
                add("srgbToLinear(texture(materialParams_uDetail$i")
                add("texture(materialParams_uDetail$i")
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
        assertTrue("terrain.mat must accumulate projector term into postAdd", src.contains("postAdd += projDiffuse + projAmb;"))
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
        val assetDir = listOf(
            File("src/main/assets/materials"),
            File("app/src/main/assets/materials"),
        ).firstOrNull { it.isDirectory }
            ?: throw AssertionError("assets/materials dir not found")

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

        val terrainFilamat = File(assetDir, "terrain.filamat").readBytes().toString(Charsets.ISO_8859_1)
        for (fogUniform in listOf("uWaterFogColor", "uWaterFogDensity", "uWaterFogKS", "uWaterHeight")) {
            assertTrue(
                "terrain.filamat is stale or missing underwater fog uniform '$fogUniform'",
                terrainFilamat.contains(fogUniform),
            )
        }
        for (
        pbrUniform in listOf(
            "uNormalArray",
            "uMrArray",
            "uNormalUse",
            "uMrUse",
            "uRoughnessFactors",
            "uMetallicFactors",
            "uNormalScales",
            "uOcclusionStrengths",
            "uBaseXform0",
            "uBaseOffset01",
            "uBaseOffset23",
            "uNormalOffset01",
            "uMrOffset01",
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
}
