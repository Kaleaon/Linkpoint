package app.linkpoint.viewer.world

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Turbulence (Killer Frost water prims, spec §3 `T`, 0-1; Phase 5 track,
 * step (c)+(d)): the description's turbulence makes the surface choppier.
 *
 * Trunk translation, pinned here (the spec gives the key and range but no
 * formula):
 *
 * - a uniform scale of the normal-mapped wave field would be normalised
 *   away by `normal = normalize(wavef)`, so T boosts the small-wave
 *   layers (littleA/littleB, the high-frequency chop) RELATIVE to the big
 *   wave: `wavef = (wave1 + wave2 * 0.4 * (1 + T) + wave3 * 0.6 * (1 + T))
 *   * 0.5`. At T = 0 the weights are today's 0.4/0.6 exactly; at T = 1
 *   the small waves count double. The surface normal and the IBL normal
 *   both move (they derive from wavef); the per-layer fresnel uses the
 *   raw layers, so it does not move with T;
 * - the analytic fallback scales its slope by the same factor, `slope *=
 *   (1 + T)`, before the normal is built — scaling the slope changes the
 *   direction (slope vs the fixed 1.0 z), so it survives the normalize();
 * - rejected: scaling uNormalScaleMap (the `n` key) — that only touches
 *   the IBL reflection normal, duplicates `n`'s job, and never moves the
 *   surface or the glint; and scroll jitter on the fetch coordinates —
 *   chaotic phase, harder to pin at source level, risks aliasing.
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`). The region water
 * never sets the uniform and stays at the .mat default 0; the underwater
 * variant (underwater.mat) has no wave terms and does not consume T.
 */
class WaterTurbulenceMaterialTest {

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

    @Test fun turbulenceUniformDeclared() {
        assertTrue(
            "uTurbulence declared as float",
            src.contains("{ type : float,  name : uTurbulence }"),
        )
    }

    @Test fun normalPathBoostsSmallWavesRelatively() {
        // The small-wave weights carry (1 + T); the big wave does not, so
        // the boost is relative — a uniform scale would normalise away.
        assertTrue(
            "small-wave weights scale with (1 + uTurbulence)",
            src.contains("vec3 wavef = (wave1 + wave2 * 0.4 * (1.0 + materialParams.uTurbulence) + wave3 * 0.6 * (1.0 + materialParams.uTurbulence)) * 0.5;"),
        )
        assertTrue(
            "the un-boosted wavef line is gone",
            !src.contains("vec3 wavef = (wave1 + wave2 * 0.4 + wave3 * 0.6) * 0.5;"),
        )
    }

    @Test fun analyticPathScalesSlope() {
        // The slope scales by (1 + T) after the wave loop, before the
        // normal is built from it.
        assertTrue(
            "analytic slope scales with (1 + uTurbulence)",
            src.contains("slope *= 1.0 + materialParams.uTurbulence;"),
        )
        val scaleAt = src.indexOf("slope *= 1.0 + materialParams.uTurbulence;")
        val normalAt = src.indexOf("normal = normalize(vec3(-slope * materialParams.uNormalScale, 1.0));")
        assertTrue("slope scale present", scaleAt >= 0)
        assertTrue("analytic normal present", normalAt >= 0)
        assertTrue("slope scales before the normal is built", scaleAt < normalAt)
    }

    @Test fun turbulenceReadInExactlyThreePlaces() {
        // One declaration plus the three application sites — two in the
        // wavef line (one per small-wave layer) and one in the analytic
        // slope — and no other consumer in water.mat.
        val uses = Regex("materialParams\\.uTurbulence").findAll(src).count()
        assertTrue("uTurbulence read exactly three times (two small-wave weights + slope), found $uses", uses == 3)
    }
}
