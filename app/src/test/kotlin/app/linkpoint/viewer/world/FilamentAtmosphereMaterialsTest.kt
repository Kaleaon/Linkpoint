package app.linkpoint.viewer.world

import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.scene.BeaconCategory
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.MatFileParser
import com.google.android.filament.LightManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verifies the canonical Filament environment, sky, cloud, water, and overlay shaders under
 * `materials/` and their precompiled `.filamat` bundles under `app/src/main/assets/materials/`
 * so regressions that caused black skies, camera-locked streaky cloud overlays, unpremultiplied
 * water washout, or depth-test bypass cannot return:
 *
 * - All sky/overlay domes (`sky`, `clouds`, `stars`, `aurora_sky`, `god_rays`) use `vertexDomain : world`
 *   with hardware `depthCulling : true` and `depthWrite : false` (never `vertexDomain : device` or
 *   `clip.xyww` which breaks under Filament reversed-Z and OpenGL ES clip-space conventions).
 * - Strictly nested dome radii (`1060m` sky > `1050m` stars/aurora > `1040m` clouds > `1030m` god rays)
 *   all inside `CAMERA_FAR = 1100m`.
 * - True Z-up horizontal cloud UV projection (`dir.xy / (dir.z + 0.35)`), below-horizon discard
 *   (`dir.z <= 0.02`), and premultiplied alpha output in `clouds.mat`.
 * - Premultiplied alpha output in `water.mat` and `underwater.mat` plus clamped screen-space
 *   refraction UVs in `water.mat`.
 */
class FilamentAtmosphereMaterialsTest {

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

    private fun readCanonicalMat(name: String): String {
        val file = File(materialsDir(), name)
        assertTrue("$name missing under ${materialsDir()}", file.isFile)
        return file.readText()
    }

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app/$relPath"))
        val file = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("$relPath missing; tried: ${candidates.joinToString()}")
        return file.readText()
    }

    @Test
    fun `all sky and atmospheric dome shaders use world vertex domain with depthCulling true and depthWrite false`() {
        val names = listOf("sky.mat", "clouds.mat", "stars.mat", "aurora_sky.mat", "god_rays.mat")
        for (name in names) {
            val source = readCanonicalMat(name)
            val parsed = MatFileParser.parse(source)
            assertTrue("$name must enable hardware depthCulling", parsed.depthCulling)
            assertEquals("$name must disable depthWrite", false, parsed.depthWrite)
            assertEquals("$name must use world vertex domain", "world", parsed.vertexDomain)
            val vertexCode = parsed.vertexCode
            assertNotNull("$name must define a vertex block", vertexCode)
            assertFalse("$name must never use clip.xyww", vertexCode!!.contains("clip.xyww"))
            assertFalse("$name must never manually multiply getClipFromWorldMatrix in vertex stage", vertexCode.contains("getClipFromWorldMatrix"))
            assertTrue("$name must center dome on getWorldCameraPosition()", vertexCode.contains("getWorldCameraPosition()"))
        }
    }

    @Test
    fun `canonical sky shader includes atmosphere scattering and projects onto 1060m world dome`() {
        val raw = readCanonicalMat("sky.mat")
        val parsed = MatFileParser.parse(raw)
        assertEquals("sky", parsed.name)
        assertEquals("unlit", parsed.shadingModel)
        assertEquals("opaque", parsed.blending)
        assertEquals("world", parsed.vertexDomain)
        assertTrue(parsed.vertexCode!!.contains("1060.0"))
        assertTrue("Canonical sky.mat must include atmosphere.glsl", raw.contains("//!include atmosphere.glsl"))
        val atmosphereInclude = File(materialsDir(), "include/atmosphere.glsl")
        assertTrue("materials/include/atmosphere.glsl must exist", atmosphereInclude.isFile)
        val atmosphereSrc = atmosphereInclude.readText()
        assertTrue(atmosphereSrc.contains("vec3 atmosphereColor(vec3 dir)"))
        assertFalse(
            "atmosphere.glsl must not define toneMapSky once sky.mat and clouds.mat emit linear HDR radiance",
            atmosphereSrc.contains("toneMapSky"),
        )
        assertFalse(
            "atmosphere.glsl must not apply 1/2.2 gamma encoding",
            atmosphereSrc.contains("1.0 / 2.2"),
        )
    }

    @Test
    fun `main-view unlit shaders output linear scene-referred radiance without 1 over 2_2 gamma`() {
        val unlitMainViewShaders = listOf(
            "sky.mat",
            "clouds.mat",
            "water.mat",
            "underwater.mat",
            "prim.mat",
            "prim_blend.mat",
            "stars.mat",
            "particle.mat",
            "particle_add.mat",
        )
        for (name in unlitMainViewShaders) {
            val src = readCanonicalMat(name)
            assertFalse("$name must not apply 1/2.2 gamma encoding", src.contains("1.0 / 2.2"))
        }
        for (name in listOf("sky.mat", "clouds.mat", "water.mat")) {
            assertFalse("$name must not call toneMapSky", readCanonicalMat(name).contains("toneMapSky("))
        }
    }

    @Test
    fun `canonical clouds shader uses Z-up overhead projection, below-horizon discard, premultiplied alpha, and 1040m world dome`() {
        val parsed = MatFileParser.parse(readCanonicalMat("clouds.mat"))

        assertEquals("unlit", parsed.shadingModel)
        assertEquals("transparent", parsed.blending)
        assertEquals("world", parsed.vertexDomain)
        assertTrue(
            "clouds.mat vertex shader must project onto 1040m world dome",
            parsed.vertexCode!!.contains("getWorldCameraPosition() + p * 1040.0"),
        )
        assertTrue(
            "clouds.mat must discard below-horizon fragments in Z-up space",
            parsed.fragmentCode.contains("if (dir.z <= 0.02)"),
        )
        assertTrue(
            "clouds.mat must use Z-up horizontal dome projection dir.xy / (dir.z + 0.35)",
            parsed.fragmentCode.contains("vec2 domePlane = dir.xy / (dir.z + 0.35);"),
        )
        assertFalse(
            "clouds.mat must not use broken Y-up (-dir.z + 1.0) horizontal UV mapping",
            parsed.fragmentCode.contains("(-dir.z + 1.0)"),
        )
        assertTrue(
            "clouds.mat must discard near-zero alpha sky pixels",
            parsed.fragmentCode.contains("if (alpha1 <= 0.001)"),
        )
        assertTrue(
            "clouds.mat must premultiply exposed linear HDR RGB by alpha1 for Filament transparent blending",
            parsed.fragmentCode.contains("material.baseColor = vec4(color * getExposure() * alpha1, alpha1);"),
        )
        assertFalse(
            "clouds.mat must not call toneMapSky",
            parsed.fragmentCode.contains("toneMapSky("),
        )
    }

    @Test
    fun `canonical stars, aurora, and god rays shaders use nested world domes and discard near-zero alpha`() {
        val stars = MatFileParser.parse(readCanonicalMat("stars.mat"))
        assertTrue(stars.vertexCode!!.contains("getWorldCameraPosition() + p * 1050.0"))
        assertTrue(stars.fragmentCode.contains("discard;"))
        assertTrue(stars.fragmentCode.contains("material.baseColor = vec4(col.rgb * getExposure() * col.a, col.a);"))

        val aurora = MatFileParser.parse(readCanonicalMat("aurora_sky.mat"))
        assertTrue(aurora.vertexCode!!.contains("getWorldCameraPosition() + p * 1050.0"))
        assertTrue(aurora.fragmentCode.contains("discard;"))
        assertTrue(aurora.fragmentCode.contains("material.baseColor = vec4(auroraCol * getExposure() * alpha, alpha);"))

        val godRays = MatFileParser.parse(readCanonicalMat("god_rays.mat"))
        assertTrue(godRays.vertexCode!!.contains("getWorldCameraPosition() + p * 1030.0"))
        assertTrue(godRays.fragmentCode.contains("getNormalizedViewportCoord().xy"))
        assertTrue(godRays.fragmentCode.contains("if (materialParams.uRayStrength <= 0.005)"))
        assertTrue(godRays.fragmentCode.contains("0.0, 0.45"))
    }

    @Test
    fun `canonical water and underwater shaders premultiply alpha and clamp screen-space refraction UVs`() {
        val waterRaw = readCanonicalMat("water.mat")
        val water = MatFileParser.parse(waterRaw)
        assertEquals("water", water.name)
        assertEquals("unlit", water.shadingModel)
        assertEquals("transparent", water.blending)
        assertTrue(water.depthCulling)
        assertEquals(false, water.depthWrite)
        assertTrue("Canonical water.mat must include atmosphere.glsl", waterRaw.contains("//!include atmosphere.glsl"))
        assertTrue("water.mat must clamp refraction UVs safely inside viewport", water.fragmentCode.contains("vec2(0.002), vec2(0.998)"))
        assertTrue(
            "water.mat must premultiply RGB by alpha for Filament transparent blending",
            water.fragmentCode.contains("material.baseColor = vec4(color * alpha, alpha);"),
        )
        assertFalse(
            "water.mat must retain the Filament fog shader variant so distant water blends into horizon fog",
            water.variantFilter.any { it.equals("fog", ignoreCase = true) },
        )
        assertTrue(
            "water.mat must use Filament per-view getWorldCameraPosition()",
            "getWorldCameraPosition()" in water.fragmentCode,
        )
        assertFalse(
            "water.mat must not declare or read mono uCameraPos",
            "uCameraPos" in waterRaw,
        )

        val underwaterRaw = readCanonicalMat("underwater.mat")
        val underwater = MatFileParser.parse(underwaterRaw)
        assertEquals("underwater", underwater.name)
        assertEquals("unlit", underwater.shadingModel)
        assertEquals("transparent", underwater.blending)
        assertTrue(underwater.depthCulling)
        assertEquals(false, underwater.depthWrite)
        assertTrue(
            "underwater.mat must strip the Filament fog variant",
            underwater.variantFilter.any { it.equals("fog", ignoreCase = true) },
        )
        assertTrue(
            "underwater.mat must premultiply exposed RGB by opacity for Filament transparent blending",
            underwater.fragmentCode.contains("material.baseColor = vec4(color * getExposure() * opacity, opacity);"),
        )
        assertTrue(
            "underwater.mat must use Filament per-view getWorldCameraPosition()",
            "getWorldCameraPosition()" in underwater.fragmentCode,
        )
        assertFalse(
            "underwater.mat must not declare or read mono uCameraPos",
            "uCameraPos" in underwaterRaw,
        )

        for (skyName in listOf("sky.mat", "clouds.mat", "stars.mat", "aurora_sky.mat", "god_rays.mat")) {
            val skyMat = MatFileParser.parse(readCanonicalMat(skyName))
            assertTrue(
                "$skyName must keep the Filament fog variant stripped so the sky dome stays crisp",
                skyMat.variantFilter.any { it.equals("fog", ignoreCase = true) },
            )
        }
    }

    @Test
    fun `Materials loader uses precompiled filamat assets without preferSourceOverAsset overrides`() {
        val materialsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/Materials.kt")
        assertFalse(
            "Materials.kt must not bypass precompiled .filamat assets with preferSourceOverAsset = true",
            materialsSrc.contains("preferSourceOverAsset = true"),
        )
        for (name in listOf("prim_blend", "particle", "particle_add", "sky", "water", "underwater", "clouds", "stars")) {
            assertTrue(
                "Materials.kt must load precompiled '$name.filamat'",
                materialsSrc.contains("load(\"$name\")"),
            )
        }
        val matFiles = materialsDir().listFiles { f -> f.isFile && f.extension == "mat" }.orEmpty()
        assertTrue("Expected canonical .mat shader files under materials/", matFiles.isNotEmpty())
        for (matFile in matFiles) {
            val filamat = File(assetsMaterialsDir(), "${matFile.nameWithoutExtension}.filamat")
            assertTrue("Precompiled ${filamat.name} must exist in assets/materials/", filamat.isFile && filamat.length() > 0L)
        }
        val worldRendererSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        assertTrue("WorldRenderer CAMERA_FAR must remain 1100f", worldRendererSrc.contains("const val CAMERA_FAR = 1100f"))
        assertTrue(FilamentRenderPolicy.SKY_DOME_RADIUS_METERS < 1100f)
        assertTrue(FilamentRenderPolicy.STARS_AURORA_DOME_RADIUS_METERS < FilamentRenderPolicy.SKY_DOME_RADIUS_METERS)
        assertTrue(FilamentRenderPolicy.CLOUDS_DOME_RADIUS_METERS < FilamentRenderPolicy.STARS_AURORA_DOME_RADIUS_METERS)
        assertTrue(FilamentRenderPolicy.GOD_RAYS_DOME_RADIUS_METERS < FilamentRenderPolicy.CLOUDS_DOME_RADIUS_METERS)
    }

    @Test
    fun `LightManager ShadowOptions accepts selectCascadeSplitPositions for every cascade count`() {
        val fullSplits = floatArrayOf(0.06f, 0.22f, 0.54f)
        for (cascades in 1..4) {
            val shadowOptions = LightManager.ShadowOptions()
            shadowOptions.shadowCascades = cascades
            val splits = FilamentRenderPolicy.selectCascadeSplitPositions(fullSplits, cascades)
            shadowOptions.setCascadeSplitPositions(splits)
            assertEquals(3, shadowOptions.cascadeSplitPositions.size)
            assertEquals(splits[0], shadowOptions.cascadeSplitPositions[0], 1e-5f)
            assertEquals(splits[1], shadowOptions.cascadeSplitPositions[1], 1e-5f)
            assertEquals(splits[2], shadowOptions.cascadeSplitPositions[2], 1e-5f)
        }
    }

    @Test
    fun `canonical weather precipitation shader uses world-space transparent premultiplied blending and depth testing`() {
        val parsed = MatFileParser.parse(readCanonicalMat("weather_precip.mat"))
        assertEquals("weather_precip", parsed.name)
        assertEquals("unlit", parsed.shadingModel)
        assertEquals("transparent", parsed.blending)
        assertTrue("weather_precip.mat must enable hardware depthCulling", parsed.depthCulling)
        assertEquals("weather_precip.mat must disable depthWrite", false, parsed.depthWrite)
        assertEquals("weather_precip.mat must disable flipUV so symmetric quad UVs stay centered", false, parsed.flipUV)
        assertTrue(
            "weather_precip.mat vertex stage must read material.uv0 and material.uv1 directly",
            parsed.vertexCode!!.contains("material.uv0") && parsed.vertexCode!!.contains("material.uv1"),
        )
        assertTrue(
            "weather_precip.mat must premultiply exposed RGB by finalAlpha for Filament transparent blending",
            parsed.fragmentCode.contains("material.baseColor = vec4(litTint * getExposure() * finalAlpha, finalAlpha);"),
        )
        assertTrue(
            "weather_precip.mat must use dropActive instead of reserved GLSL keyword active",
            parsed.vertexCode!!.contains("dropActive") && parsed.fragmentCode.contains("dropActive"),
        )
        val materialsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/Materials.kt")
        assertTrue(
            "Materials.kt must load weather_precip via MobileMaterialCompiler.loadOrCompile",
            materialsSrc.contains("loadOrCompile(engine, context, \"weather_precip\", targetApi = targetApi)"),
        )
    }

    @Test
    fun `unlit scene shaders and planar mirror apply camera exposure while HUD overlays stay unexposed`() {
        val unlitSceneShaders = listOf(
            "sky.mat",
            "clouds.mat",
            "underwater.mat",
            "stars.mat",
            "aurora_sky.mat",
            "god_rays.mat",
            "particle.mat",
            "particle_add.mat",
            "weather_precip.mat",
            "beacon.mat",
        )
        val exposureInPremultipliedBaseColor = Regex("""material\.baseColor\s*=\s*vec4\([^\n]*getExposure\(\)""")
        for (name in unlitSceneShaders) {
            val fragment = MatFileParser.parse(readCanonicalMat(name)).fragmentCode
            assertTrue(
                "$name must multiply linear scene RGB by getExposure() before premultiplied baseColor output",
                exposureInPremultipliedBaseColor.find(fragment) != null,
            )
        }

        val mirrorFragment = MatFileParser.parse(readCanonicalMat("prim_mirror.mat")).fragmentCode
        assertTrue(
            "prim_mirror.mat must scale reflected postAdd by getExposure() without scaling postLightingColor.a",
            "material.postLightingColor = vec4(postAdd * getExposure(), 0.0);" in mirrorFragment,
        )

        for (hudName in listOf("flat.mat")) {
            val hudFragment = MatFileParser.parse(readCanonicalMat(hudName)).fragmentCode
            assertFalse(
                "$hudName HUD/UI overlay shader must not scale output by getExposure()",
                "getExposure()" in hudFragment,
            )
        }
    }

    @Test
    fun `resolveBeaconColor linearizes display-sRGB RGB channels and preserves linear alpha`() {
        val defaultCyan = LitMaterial.resolveBeaconColor(0.15f, 0.92f, 1.0f, 0.75f)
        assertEquals(DynamicSH.srgbToLinear(0.15).toFloat(), defaultCyan[0], 1e-6f)
        assertEquals(DynamicSH.srgbToLinear(0.92).toFloat(), defaultCyan[1], 1e-6f)
        assertEquals(DynamicSH.srgbToLinear(1.0).toFloat(), defaultCyan[2], 1e-6f)
        assertEquals(0.75f, defaultCyan[3], 1e-6f)

        for (category in BeaconCategory.entries) {
            val resolved = LitMaterial.resolveBeaconColor(category.r, category.g, category.b, category.a)
            assertEquals("$category red", DynamicSH.srgbToLinear(category.r.toDouble()).toFloat(), resolved[0], 1e-6f)
            assertEquals("$category green", DynamicSH.srgbToLinear(category.g.toDouble()).toFloat(), resolved[1], 1e-6f)
            assertEquals("$category blue", DynamicSH.srgbToLinear(category.b.toDouble()).toFloat(), resolved[2], 1e-6f)
            assertEquals("$category alpha", category.a, resolved[3], 1e-6f)
        }

        val clamped = LitMaterial.resolveBeaconColor(-0.5f, 1.5f, 0.5f, 1.25f)
        assertEquals(0f, clamped[0], 1e-6f)
        assertEquals(1f, clamped[1], 1e-6f)
        assertEquals(DynamicSH.srgbToLinear(0.5).toFloat(), clamped[2], 1e-6f)
        assertEquals(1f, clamped[3], 1e-6f)

        val clampedAlphaLow = LitMaterial.resolveBeaconColor(0f, 0f, 0f, -0.2f)
        assertEquals(0f, clampedAlphaLow[3], 1e-6f)
    }

    @Test
    fun `all canonical mat vertex stages avoid fragment-only Filament helpers`() {
        val fragmentOnlyRegex = Regex(
            """\b(getUV0|getUV1|getColor|getWorldPosition|getWorldTangentFrame|getWorldViewVector|getWorldNormalVector|getNormalizedViewportCoord)\s*\(""",
        )
        val commentRegex = Regex("""//.*|/\*[\s\S]*?\*/""")
        val matFiles = materialsDir().listFiles { f -> f.isFile && f.extension == "mat" }.orEmpty()
        assertTrue("Expected .mat shader files under materials/", matFiles.isNotEmpty())
        for (file in matFiles) {
            val vertexCode = MatFileParser.parse(file.readText()).vertexCode ?: continue
            val stripped = commentRegex.replace(vertexCode, "")
            val match = fragmentOnlyRegex.find(stripped)
            assertEquals(
                "${file.name} vertex stage must not call fragment-only Filament helper '${match?.value}'",
                null,
                match?.value,
            )
        }
    }

    @Test
    fun `all canonical mat shaders avoid GLSL ES reserved keywords in vertex and fragment stages`() {
        val reservedRegex = Regex(
            """\b(active|input|output|filter|common|partition|resource|superp|sample|subroutine|patch|fixed|half|sizeof|cast|namespace|using|asm|class|union|enum|typedef|template|this|packed|inline|noinline|public|static|extern|external|interface|long|short|double|unsigned|goto|volatile|hvec2|hvec3|hvec4|dvec2|dvec3|dvec4|fvec2|fvec3|fvec4)\b""",
        )
        val commentRegex = Regex("""//.*|/\*[\s\S]*?\*/""")
        val matFiles = materialsDir().listFiles { f -> f.isFile && f.extension == "mat" }.orEmpty()
        assertTrue("Expected .mat shader files under materials/", matFiles.isNotEmpty())
        for (file in matFiles) {
            val parsed = MatFileParser.parse(file.readText())
            for ((stage, code) in listOf("vertex" to parsed.vertexCode, "fragment" to parsed.fragmentCode)) {
                if (code == null) continue
                val stripped = commentRegex.replace(code, "")
                val match = reservedRegex.find(stripped)
                assertEquals(
                    "${file.name} ($stage stage) must not use GLSL reserved keyword '${match?.value}'",
                    null,
                    match?.value,
                )
            }
        }
    }
}
