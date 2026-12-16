package app.linkpoint.viewer.world

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Dynamic waves (Killer Frost water prims, spec §3 `Y`, 0/1; Phase 5 track,
 * step (c)+(d)): the description's dynamic-waves toggle freezes the wave
 * field.
 *
 * Trunk translation, pinned here (the spec gives the key but no formula):
 *
 * - Y = 0 freezes the wave field: the wave time in both water.mat paths
 *   is gated by `uDynamicWaves`, so the surface holds a static snapshot
 *   of the wave pattern — the spatial terms still vary across the surface,
 *   only the phase stops. Y = 1 (or absent) is today's animated surface;
 * - the normal-mapped path gates the scroll time, `t = uTime * 0.5 *
 *   uDynamicWaves`; the analytic fallback gates the phase term, `arg =
 *   ... + uTime * uDynamicWaves * phase[i]`;
 * - the displacer wake is NOT gated: it reads raw uTime, so a wake keeps
 *   rippling against a frozen surface. S still scales uTime itself, so
 *   S = 0 freezes everything including the wake while Y = 0 freezes only
 *   the waves;
 * - rejected: dropping the waves entirely at Y = 0 (a flat normal) — the
 *   key reads as a motion toggle, and a frozen pattern still reads as
 *   water; and gating the glint/fresnel — they derive from the same
 *   normal, so they freeze with it for free.
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`). The region water
 * has no description, so its instance sets uDynamicWaves 1 at creation
 * (pinned by regionWaterSetsDynamicWavesOne below); the .mat default is
 * 1 as well. The underwater variant (underwater.mat) has no wave terms
 * and does not consume Y.
 * (The .mat default cannot be confirmed from matc's reflection output,
 * so the region instance also sets it explicitly in EnvironmentRenderer —
 * pinned by regionWaterSetsDynamicWavesOne below — rather than relying
 * on the default alone.)
 */
class WaterDynamicWavesMaterialTest {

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

    @Test fun dynamicWavesUniformDeclared() {
        assertTrue(
            "uDynamicWaves declared as float",
            src.contains("{ type : float,  name : uDynamicWaves, default : 1.0 }"),
        )
    }

    @Test fun regionWaterSetsDynamicWavesOne() {
        // The region water has no description, so it is always animated:
        // WaterMaterialDriver sets uDynamicWaves 1 at creation and defaults
        // dynamicWaves = true in WaterSurfaceParams. Resolved from the
        // materials dir's parent (the repo root) in both the sandbox and
        // Gradle layouts.
        val driver = File(
            materialsDir().parentFile,
            "app/src/main/kotlin/app/linkpoint/viewer/world/WaterMaterialDriver.kt",
        )
        assertTrue("WaterMaterialDriver.kt found under ${materialsDir().parentFile}", driver.isFile)
        val driverSrc = driver.readText()
        assertTrue(
            "WaterMaterialDriver initializes uDynamicWaves 1f",
            driverSrc.contains("waterMi.setParameter(\"uDynamicWaves\", 1f)"),
        )
        assertTrue(
            "WaterMaterialDriver writes uDynamicWaves from params",
            driverSrc.contains("waterMi.setParameter(\"uDynamicWaves\", if (params.dynamicWaves) 1f else 0f)"),
        )
        val env = File(
            materialsDir().parentFile,
            "app/src/main/kotlin/app/linkpoint/viewer/world/EnvironmentRenderer.kt",
        )
        assertTrue(
            "EnvironmentRenderer uses WaterMaterialDriver",
            env.readText().contains("WaterMaterialDriver(engine, materials, gpuTextures)"),
        )
    }

    @Test fun normalPathGatesWaveTime() {
        // The scroll time carries the gate; the un-gated line is gone, so
        // Y = 0 really freezes the normal-mapped wave field.
        assertTrue(
            "normal-mapped wave time gated by uDynamicWaves",
            src.contains("float t = materialParams.uTime * 0.5 * materialParams.uDynamicWaves;"),
        )
        assertTrue(
            "the un-gated wave-time line is gone",
            !src.contains("float t = materialParams.uTime * 0.5;"),
        )
    }

    @Test fun analyticPathGatesPhase() {
        // The phase term carries the gate; the un-gated line is gone, so
        // Y = 0 really freezes the analytic wave field at its t = 0 shape.
        assertTrue(
            "analytic phase gated by uDynamicWaves",
            src.contains("float arg = dot(direction[i], vWorld.xy) * frequency[i] + materialParams.uTime * materialParams.uDynamicWaves * phase[i];"),
        )
        assertTrue(
            "the un-gated phase line is gone",
            !src.contains("float arg = dot(direction[i], vWorld.xy) * frequency[i] + materialParams.uTime * phase[i];"),
        )
    }

    @Test fun dynamicWavesReadInExactlyTwoPlacesAndWakeNotGated() {
        // One declaration plus the two application sites — the wave-time
        // gate in the normal-mapped path and the phase gate in the analytic
        // path — and no other consumer in water.mat.
        val uses = Regex("materialParams\\.uDynamicWaves").findAll(src).count()
        assertTrue("uDynamicWaves read exactly twice (wave time + phase), found $uses", uses == 2)
        // The displacer wake keeps animating against a frozen surface: its
        // call sites still pass raw uTime, never the gated value.
        assertTrue(
            "wake call sites pass raw uTime",
            src.contains("materialParams.uTime, wakeSlope"),
        )
        assertTrue(
            "no wake call passes the gated value",
            !src.contains("uDynamicWaves, wakeSlope"),
        )
    }
}
