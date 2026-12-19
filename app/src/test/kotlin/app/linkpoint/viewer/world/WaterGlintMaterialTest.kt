package app.linkpoint.viewer.world

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * PBR water glint (design §6, water bullet; session 249, E-4). The
 * viewer's sun term is GGX `pbrPunctual` (`class1/deferred/
 * deferredUtil.glsl:457-517`, called from `class3/environment/waterF.glsl:
 * 321`) — there is NO Blinn-Phong exponent anywhere in the water path, so
 * the trunk's old fixed `pow(..., 220.0) * 3.0` glint is gone. The probe
 * mip is the class3 rule (`class3/deferred/reflectionProbeF.glsl:749`):
 * `lod = (1-gloss)*reflection_lods`, applied to the trunk's single
 * roughness-mipped cubemap via `textureLod`.
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`). Assertions target code
 * lines, not comments (comments cite viewer line numbers and would trip a
 * naive contains check — the s209 lesson).
 */
class WaterGlintMaterialTest {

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
        val f = File(materialsDir(), name)
        assertTrue("$name missing under ${materialsDir()}", f.isFile)
        return f.readText()
    }

    private val src get() = mat("water.mat")

    @Test fun glintUniformsDeclared() {
        assertTrue(
            "uRoughness declared",
            src.contains("{ type : float,  name : uRoughness }"),
        )
        assertTrue(
            "uReflectionLod declared",
            src.contains("{ type : float,  name : uReflectionLod }"),
        )
        assertTrue(
            "uSpecular declared",
            src.contains("{ type : float3, name : uSpecular }"),
        )
    }

    @Test fun noFixedExponentGlint() {
        // The old placeholder: a fixed Blinn-Phong exponent and a * 3.0
        // fudge. The viewer has no such exponent — the lobe width comes
        // from the GGX distribution via the roughness.
        assertFalse("no fixed 220 exponent", src.contains("220.0"))
        assertFalse("no * 3.0 glint fudge", src.contains("glint * 3.0"))
        assertFalse("no glint variable at all", src.contains("float glint"))
    }

    @Test fun ggxTermsPresent() {
        // deferredUtil.glsl:468-517 — roughness floor, GGX distribution,
        // Smith-Schlick-GGX occlusion, Schlick Fresnel (pow 5), the
        // F*G*D/(4*NdotL*NdotV) spec term, and the viewer's clamp to 10
        // (waterF.glsl:323).
        assertTrue("roughness floor 8/255", src.contains("max(materialParams.uRoughness, 8.0 / 255.0)"))
        assertTrue("alphaRoughness squared", src.contains("float alphaRough = rough * rough;"))
        assertTrue("Schlick Fresnel pow 5", src.contains("pow(clamp(1.0 - vDotH, 0.0, 1.0), 5.0)"))
        assertTrue("GGX distribution", src.contains("roughSq / (3.14159265 * fDen * fDen)"))
        assertTrue("spec denominator 4*NdotL*NdotV", src.contains("/ (4.0 * nDotL * nDotV)"))
        assertTrue("punctual clamped to 10", src.contains("clamp(nDotL * specTerm, vec3(0.0), vec3(10.0))"))
        assertTrue("punctual added to the colour", src.contains("+ punctual;"))
    }

    @Test fun punctualNormalIsDistanceFlattened() {
        // waterF.glsl:321 — normalize(wavef + up*max(dist,32)/32*(1-vdu));
        // the trunk's vdu is clamp(2*viewDir.z, 0, 1).
        assertTrue("vdu from viewDir.z", src.contains("float vdu = clamp(2.0 * viewDir.z, 0.0, 1.0);"))
        assertTrue("flattened normal", src.contains("vec3 puncN = normalize(normal + vec3(0.0, 0.0, 1.0) * (max(distanceToCamera, 32.0) / 32.0 * (1.0 - vdu)));"))
        assertTrue(
            "specular linearised with the unlit 2.2 pair",
            src.contains("pow(materialParams.uSpecular, vec3(2.2))"),
        )
    }

    @Test fun envMapSampledWithProbeLod() {
        // class3 reflectionProbeF.glsl:749 — lod = (1-gloss)*reflection_lods,
        // bound as uReflectionLod; the class2 form has no lod.
        assertTrue(
            "textureLod with uReflectionLod",
            src.contains("textureLod(materialParams_uEnvironmentMap, reflectDir, materialParams.uReflectionLod)"),
        )
        assertFalse(
            "no plain texture() env-map sample left",
            src.contains("texture(materialParams_uEnvironmentMap, reflectDir)"),
        )
    }
}
