package app.linkpoint.viewer.world

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Volumetric lighting (Killer Frost water prims, spec §3 `V`, 0/1; Phase 5
 * track, step (c)+(d)): the description's volumetric flag makes the
 * underwater fog brighter where the eye looks toward the sun.
 *
 * Trunk translation, pinned here (the spec gives the key but no formula):
 *
 * - a true light-shaft pass (a screen-space ray march through the volume)
 *   is out of scope for this chunk, so this is a surface form: the fog
 *   term is brightened where the eye-to-fragment ray aligns with the sun
 *   direction, `volumetric = max(dot(view, lightDir), 0)^2`, so looking
 *   straight at the sun doubles the fog contribution at V = 1 and
 *   looking away leaves it untouched; V = 0 is today's fog exactly;
 * - only the fog term is modulated — the refracted surface tint
 *   (`color * fogD`) is not;
 * - the term is gated on uVolumetric: the region water never sets the
 *   uniform (its .mat default is 0) and its uLightDir stays unset, so the
 *   normalize only ever runs when the prim renderer has set a real sun
 *   direction beside uVolumetric = 1;
 * - rejected: brightening the whole colour (the surface tint is not the
 *   volume, and the fog is what the eye is looking through); and a
 *   caustics-style tilt term (the underwater material has no wave field
 *   to tilt).
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`). The region water
 * never sets the uniform and stays at the .mat default 0; water.mat (the
 * surface) and the finite-box walls have no fog term of their own and do
 * not consume V.
 */
class WaterVolumetricMaterialTest {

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

    private val src get() = mat("underwater.mat")

    @Test fun volumetricUniformDeclared() {
        assertTrue(
            "uVolumetric declared as float with default 0.0",
            src.contains("{ type : float,  name : uVolumetric, default : 0.0 }"),
        )
        assertTrue(
            "uLightDir declared as float3",
            src.contains("{ type : float3, name : uLightDir }"),
        )
    }

    @Test fun volumetricTermFromSunDirection() {
        // The shaft term comes from the eye-to-fragment ray (`view`) and
        // the sun direction: 1 looking straight at the sun, 0 at 90° and
        // beyond, squared for a soft falloff.
        assertTrue(
            "volumetric term from the sun direction",
            src.contains("volumetric = pow(max(dot(view, normalize(materialParams.uLightDir)), 0.0), 2.0);"),
        )
    }

    @Test fun fogModulatedByVolumetric() {
        // The fog term is scaled by 1 + V * volumetric, after the fog
        // terms are computed — so V = 0 reproduces today's fog exactly
        // (the factor is 1.0) and V = 1 doubles the fog contribution
        // when looking straight at the sun.
        assertTrue(
            "fog modulated by uVolumetric",
            src.contains("color = color * fogD + fogLinear * fogL * (1.0 + materialParams.uVolumetric * volumetric);"),
        )
        val fogAt = src.indexOf("float fogL = pow(clamp(t1 / t2 * t3, 0.0, 1.0), 1.0 / 1.7);")
        val gateAt = src.indexOf("if (materialParams.uVolumetric > 0.5) {")
        val termAt = src.indexOf("volumetric = pow(max(dot(view, normalize(materialParams.uLightDir)), 0.0), 2.0);")
        val modulateAt = src.indexOf("color = color * fogD + fogLinear * fogL * (1.0 + materialParams.uVolumetric * volumetric);")
        assertTrue("fog terms present", fogAt >= 0)
        assertTrue("volumetric gate present", gateAt >= 0)
        assertTrue("volumetric term present", termAt >= 0)
        assertTrue("modulation present", modulateAt >= 0)
        assertTrue("modulation applied after the fog terms", fogAt < modulateAt)
        assertTrue("term computed inside the gate", gateAt < termAt)
        assertTrue("modulation applied after the term", termAt < modulateAt)
    }

    @Test fun volumetricReadInExactlyTwoPlaces() {
        // Two reads of uVolumetric in underwater.mat: the gate (so the
        // normalize only runs on a real sun direction) and the fog
        // modulation itself. No other consumer.
        val uses = Regex("materialParams\\.uVolumetric").findAll(src).count()
        assertTrue("uVolumetric read exactly twice (gate + modulation), found $uses", uses == 2)
    }

    @Test fun primRendererSetsVolumetricFromResolvedParams() {
        // WaterMaterialDriver sets uVolumetric and uLightDir on underwaterMi
        // every sync, and WaterPrimRenderer forwards p.volumetricLighting == true.
        val driver = File(
            materialsDir().parentFile,
            "app/src/main/kotlin/app/linkpoint/viewer/world/WaterMaterialDriver.kt",
        )
        assertTrue("WaterMaterialDriver.kt found under ${materialsDir().parentFile}", driver.isFile)
        val driverText = driver.readText()
        assertTrue(
            "shared driver sets uVolumetric from params.volumetricLighting",
            driverText.contains("underwaterMi.setParameter(\"uVolumetric\", if (params.volumetricLighting) 1f else 0f)"),
        )
        assertTrue(
            "shared driver sets uLightDir on the underwater instance",
            driverText.contains("underwaterMi.setParameter(\"uLightDir\""),
        )
        val renderer = File(
            materialsDir().parentFile,
            "app/src/main/kotlin/app/linkpoint/viewer/world/WaterPrimRenderer.kt",
        )
        assertTrue("WaterPrimRenderer.kt found under ${materialsDir().parentFile}", renderer.isFile)
        assertTrue(
            "prim renderer forwards p.volumetricLighting to WaterMaterialDriver",
            renderer.readText().contains("volumetricLighting = p.volumetricLighting == true"),
        )
    }
}
