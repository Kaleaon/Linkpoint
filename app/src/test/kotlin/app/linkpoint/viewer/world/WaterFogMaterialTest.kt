package app.linkpoint.viewer.world

import app.linkpoint.core.scene.MatFileParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Water fog — the underwater look for objects seen through water (design
 * §6, underwater bullet; session 247, all-effects audit E-4). The viewer
 * fogs objects ONLY in the alpha/blend passes (`waterFogF.glsl`,
 * `applySkyAndWaterFog` callers at cf58687: `fullbrightF.glsl:92` IS_ALPHA,
 * `materialF.glsl:419` BLEND, `alphaF.glsl:305`, `pbralphaF.glsl:214`,
 * `pbrmetallicroughnessF.glsl:318` ALPHA_BLEND) — never on the opaque lit
 * path, whose objects are fogged through the water surface's framebuffer
 * sample (`waterF.glsl:282-283`). So the trunk fogs `prim_blend.mat` (the
 * transparent unlit path) + `prim_lit_mask.mat` (the masked lit path) and
 * deliberately NOT `prim_lit.mat` (opaque) or `prim.mat` (opaque unlit;
 * masked-fullbright faces share it, a recorded gap).
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`).
 */
class WaterFogMaterialTest {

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

    private val blend get() = mat("prim_blend.mat")
    private val masked get() = mat("prim_lit_mask.mat")
    private val litBlend get() = mat("prim_lit_blend.mat")
    private val terrain get() = mat("terrain.mat")
    private val opaqueLit get() = mat("prim_lit.mat")
    private val opaqueUnlit get() = mat("prim.mat")

    private val foggedMaterials get() = listOf(
        "prim_blend.mat" to blend,
        "prim_lit_mask.mat" to masked,
        "prim_lit_blend.mat" to litBlend,
        "terrain.mat" to terrain,
    )

    // The NoClip core (waterFogF.glsl:40-73) — the same five lines in all
    // fogged materials; a changed constant moves a pinned value.
    private val noClipLines = listOf(
        "float t1 = -kd * pow(0.98, ks * e0);",
        "float t2 = max(kd + ks * es, 1e-4);",
        "float t3 = pow(0.98, t2 * l) - 1.0;",
        "float L = pow(clamp(t1 / t2 * t3, 0.0, 1.0), 1.0 / 1.7);",
        "float D = pow(0.98, l * kd);",
    )

    @Test fun fogParametersDeclaredInAllFoggedMaterials() {
        for ((name, src) in foggedMaterials) {
            assertTrue("$name: fog colour", src.contains("{ type : float3, name : uWaterFogColor }"))
            assertTrue("$name: density", src.contains("{ type : float,  name : uWaterFogDensity }"))
            assertTrue("$name: KS", src.contains("{ type : float,  name : uWaterFogKS }"))
            assertTrue("$name: height", src.contains("{ type : float,  name : uWaterHeight }"))
            assertFalse("$name: must not declare uEyePos", src.contains("uEyePos"))
            assertTrue("$name: reads built-in world camera position", src.contains("vec3 eyePos = getWorldCameraPosition();"))
        }
    }

    @Test fun noClipCoreIdenticalInAllFoggedMaterials() {
        for ((name, src) in foggedMaterials) {
            for (line in noClipLines) {
                assertTrue("$name: $line", src.contains(line))
            }
        }
    }

    @Test fun planeGateAndEyeTermsInAllFoggedMaterials() {
        for ((name, src) in foggedMaterials) {
            assertTrue("$name: plane gate", src.contains("fragPos.z > materialParams.uWaterHeight"))
            assertTrue("$name: es", src.contains("float es = -view.z;"))
            assertTrue("$name: e0", src.contains("float e0 = max(materialParams.uWaterHeight - eyePos.z, 0.0);"))
            assertTrue("$name: entry mix", src.contains("mix(eyePos + view * t, eyePos, step(eyePos.z, materialParams.uWaterHeight))"))
            assertTrue("$name: path clamp", src.contains("float l = max(depth, 0.1);"))
            assertTrue("$name: fog colour linearised", src.contains("srgbToLinear(materialParams.uWaterFogColor)"))
        }
    }

    @Test fun unlitFogRunsInLinearSpaceWithoutGammaRoundTrip() {
        // The unlit blend path computes albedo, lighting, and underwater fog in
        // linear scene-referred space, applying linearToSrgb only when
        // uOutputLinear <= 0.5 (post-off HUD view), then premultiplying by c.a.
        assertTrue(blend.contains("depthWrite : false"))
        assertTrue(blend.contains("return color * D + srgbToLinear(materialParams.uWaterFogColor) * L;"))
        assertFalse(blend.contains("vec3(1.0 / 2.2)"))
        assertTrue(blend.contains("vec3 fogged = waterFog(finalColor, getWorldPosition());"))
        assertTrue(blend.contains("vec3 outColor = materialParams.uOutputLinear > 0.5 ? fogged : linearToSrgb(fogged);"))
        assertTrue(blend.contains("material.baseColor = vec4(outColor * c.a, c.a);"))
    }

    @Test fun transparentAndParticleMaterialsPremultiplyAlphaAndStaySyncedWithAssets() {
        val particle = mat("particle.mat")
        val particleAdd = mat("particle_add.mat")
        assertTrue("prim_blend.mat must disable depthWrite", blend.contains("depthWrite : false"))
        assertTrue("particle.mat must premultiply RGB by alpha", particle.contains("material.baseColor = vec4(c.rgb * c.a, c.a);"))
        assertTrue("particle_add.mat must weight additive RGB by alpha", particleAdd.contains("material.baseColor = vec4(c.rgb * c.a, c.a);"))

        val assetsMaterialsDir = listOf(
            File("src/main/assets/materials"),
            File("app/src/main/assets/materials"),
        ).firstOrNull { it.isDirectory }
        if (assetsMaterialsDir != null) {
            val canonicalMats = materialsDir().listFiles { f -> f.isFile && f.extension == "mat" }.orEmpty()
            assertTrue("Expected canonical .mat files under ${materialsDir()}", canonicalMats.isNotEmpty())
            for (matFile in canonicalMats) {
                val filamat = File(assetsMaterialsDir, "${matFile.nameWithoutExtension}.filamat")
                assertTrue(
                    "Precompiled ${filamat.name} must exist and be non-empty under $assetsMaterialsDir",
                    filamat.isFile && filamat.length() > 0L,
                )
            }
            val strayMats = assetsMaterialsDir.listFiles { f -> f.isFile && f.extension == "mat" }.orEmpty()
            assertTrue(
                "assets/materials must not carry duplicate .mat copies: ${strayMats.map { it.name }}",
                strayMats.isEmpty(),
            )
        }
    }

    @Test fun maskedAndLitBlendFogLiveInsideMaterialWithCorrectPostLightingBlending() {
        // Filament strips any custom `void postLighting(...)` fragment function;
        // underwater fog must execute inside `material(inout MaterialInputs)`.
        assertFalse("prim_lit_mask.mat must not define uninvoked postLighting()", masked.contains("void postLighting("))
        assertFalse("prim_lit_blend.mat must not define uninvoked postLighting()", litBlend.contains("void postLighting("))
        assertFalse("terrain.mat must not define uninvoked postLighting()", terrain.contains("void postLighting("))

        // Masked lit and terrain: postLightingBlending : transparent blends
        // `post.rgb + lit.rgb * (1 - post.a)` = `(lit + postAdd) * D + fogAdd`.
        for ((name, src) in listOf("prim_lit_mask.mat" to masked, "terrain.mat" to terrain)) {
            assertTrue("$name: postLightingBlending : transparent", src.contains("postLightingBlending : transparent,"))
            assertTrue("$name: above-water postLightingColor", src.contains("material.postLightingColor = vec4(postAdd, 0.0);"))
            assertTrue(
                "$name: underwater postLightingColor blends (lit + postAdd) * D + fogAdd",
                src.contains("postAdd * D + srgbToLinear(materialParams.uWaterFogColor) * L,") &&
                    src.contains("clamp(1.0 - D, 0.0, 1.0)"),
            )
        }

        // Blended lit: postLightingBlending : add preserves translucent alpha;
        // scale pre-lighting baseColor/emissive/reflectance by D and add fog in-scatter.
        assertTrue("prim_lit_blend.mat: postLightingBlending : add", litBlend.contains("postLightingBlending : add,"))
        assertTrue("prim_lit_blend.mat: scales baseColor.rgb by D", litBlend.contains("material.baseColor.rgb *= D;"))
        assertTrue("prim_lit_blend.mat: scales emissive.rgb by D", litBlend.contains("material.emissive.rgb *= D;"))
        assertTrue("prim_lit_blend.mat: scales reflectance by sqrt(D)", litBlend.contains("material.reflectance = 0.5 * sqrt(D);"))
        assertTrue(
            "prim_lit_blend.mat: premultiplied underwater fog in-scatter",
            litBlend.contains("waterFogAdd = srgbToLinear(materialParams.uWaterFogColor) * L * c.a;"),
        )
        assertTrue(
            "prim_lit_blend.mat: adds postAdd + waterFogAdd with alpha 0.0",
            litBlend.contains("material.postLightingColor = vec4(postAdd + waterFogAdd, 0.0);"),
        )
        assertFalse("prim_lit_blend.mat: must not double-attenuate postAdd by D", litBlend.contains("postAdd * D"))
    }

    @Test fun opaqueMaterialsCarryNoFogTerm() {
        // Viewer-faithful: the opaque lit path (materialF non-BLEND) and the
        // opaque unlit path never call applySkyAndWaterFog.
        for ((name, src) in listOf("prim_lit.mat" to opaqueLit, "prim.mat" to opaqueUnlit)) {
            assertFalse("$name: no fog colour param", src.contains("uWaterFogColor"))
            assertFalse("$name: no fog density param", src.contains("uWaterFogDensity"))
            assertFalse("$name: no fog KS param", src.contains("uWaterFogKS"))
            assertFalse("$name: no fog height param", src.contains("uWaterFogHeight"))
            assertFalse("$name: no fog term", src.contains("waterFog("))
            assertFalse("$name: no NoClip core", src.contains("float t1 = -kd * pow(0.98, ks * e0);"))
        }
        assertFalse("prim_lit.mat: no postLighting fog hook", opaqueLit.contains("void postLighting(inout vec4 color, vec2 uv) {"))
    }

    private fun worldSource(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/world/$name"),
            File("app/src/main/kotlin/app/linkpoint/viewer/world/$name"),
        )
        val f = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("$name not found; tried: ${candidates.joinToString()}")
        return f.readText()
    }

    @Test fun fogDirtyCheckSkipsBroadcastsAcrossCameraMovement() {
        val cache = WaterFogStateCache()
        val lighting = Lighting(
            fogColor = floatArrayOf(0.02f, 0.15f, 0.25f),
            fogDensity = 2.0f,
            fogKS = 1.2f,
            waterHeight = 20.0f,
        )
        val instanceCount = 128
        var setParameterCalls = 0
        fun simulateRefog(l: Lighting) {
            if (!cache.updateIfChanged(l)) return
            // Four uniforms per instance: uWaterFogColor, uWaterFogDensity, uWaterFogKS, uWaterHeight.
            setParameterCalls += instanceCount * 4
        }

        // First frame initializes all instances (4 uniforms per instance).
        simulateRefog(lighting)
        assertTrue("Cache should be ready after first refog", cache.ready)
        assertEquals(instanceCount * 4, setParameterCalls)

        // Simulate 60 frames of continuous camera movement while environment fog stays constant.
        val callsBeforeMovement = setParameterCalls
        repeat(60) {
            simulateRefog(lighting)
        }
        assertEquals(
            "Camera movement with constant environment fog must push 0 fog uniforms",
            0,
            setParameterCalls - callsBeforeMovement,
        )

        // Crossing the water plane changes modified fogDensity and must trigger a broadcast.
        lighting.fogDensity = 0.5f
        simulateRefog(lighting)
        assertEquals(instanceCount * 4, setParameterCalls - callsBeforeMovement)

        // Subsequent frames at the new underwater fog state skip broadcasts again.
        val callsAfterUnderwater = setParameterCalls
        repeat(10) { simulateRefog(lighting) }
        assertEquals(0, setParameterCalls - callsAfterUnderwater)

        // Changing fogColor, fogKS, or waterHeight each invalidate the cache.
        lighting.fogColor = floatArrayOf(0.05f, 0.20f, 0.30f)
        assertTrue("fogColor change invalidates cache", cache.updateIfChanged(lighting))
        assertFalse("unchanged fogColor skips broadcast", cache.updateIfChanged(lighting))

        lighting.fogKS = 2.5f
        assertTrue("fogKS change invalidates cache", cache.updateIfChanged(lighting))
        assertFalse("unchanged fogKS skips broadcast", cache.updateIfChanged(lighting))

        lighting.waterHeight = 25.0f
        assertTrue("waterHeight change invalidates cache", cache.updateIfChanged(lighting))
        assertFalse("unchanged waterHeight skips broadcast", cache.updateIfChanged(lighting))
    }

    @Test fun materialsAndWorldRendererAvoidPerFrameEyeFogBroadcasts() {
        val materialsSrc = worldSource("Materials.kt")
        assertFalse("Materials.kt must not track lastFogEye", materialsSrc.contains("lastFogEye"))
        assertFalse("Materials.kt must not set uEyePos", materialsSrc.contains("\"uEyePos\""))
        assertTrue("Materials.kt refog takes only Lighting", materialsSrc.contains("fun refog(l: Lighting)"))

        val applyStart = materialsSrc.indexOf("fun applyPrimWaterFog(")
        val applyEnd = materialsSrc.indexOf("}", applyStart)
        assertTrue("applyPrimWaterFog located", applyStart in 0 until applyEnd)
        val applyBody = materialsSrc.substring(applyStart, applyEnd)
        val setParamCount = Regex("""mi\.setParameter\(""").findAll(applyBody).count()
        assertEquals("applyPrimWaterFog must push exactly 4 uniforms", 4, setParamCount)

        val worldRendererSrc = worldSource("WorldRenderer.kt")
        assertFalse("WorldRenderer.kt must not pass camPos to materials.refog", worldRendererSrc.contains("materials.refog(lighting, camPos)"))
        val syncLightsStart = worldRendererSrc.indexOf("private fun syncLights(")
        val syncLightsEnd = worldRendererSrc.indexOf("private fun createLightEntity(", syncLightsStart)
        assertTrue("syncLights located", syncLightsStart in 0 until syncLightsEnd)
        assertFalse(
            "WorldRenderer.syncLights must not call materials.refog",
            worldRendererSrc.substring(syncLightsStart, syncLightsEnd).contains("materials.refog("),
        )
        val syncEnvStart = worldRendererSrc.indexOf("private fun syncEnvironment(")
        val syncEnvEnd = worldRendererSrc.indexOf("private fun syncSunShadows(", syncEnvStart)
        assertTrue("syncEnvironment located", syncEnvStart in 0 until syncEnvEnd)
        assertTrue(
            "WorldRenderer.syncEnvironment must call materials.refog(lighting)",
            worldRendererSrc.substring(syncEnvStart, syncEnvEnd).contains("materials.refog(lighting)"),
        )
    }
}
