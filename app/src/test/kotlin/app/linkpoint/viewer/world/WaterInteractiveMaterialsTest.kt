package app.linkpoint.viewer.world

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Contract tests for the Filament `.mat` shader additions supporting:
 * 1. Tier-gated interactive 2D ripple/wake normal perturbation (`water.mat`)
 * 2. Smooth waterline meniscus & analytic Snell's window (`water.mat`, `underwater.mat`)
 * 3. Tier-gated depth-attenuated procedural underwater caustics (`terrain.mat`)
 */
class WaterInteractiveMaterialsTest {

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

    @Test
    fun waterMatDeclaresGatedRippleFieldAndMeniscus() {
        val src = mat("water.mat")
        assertTrue("uRippleMap declared", src.contains("{ type : sampler2d, name : uRippleMap }"))
        assertTrue("uRippleBounds declared", src.contains("{ type : float4, name : uRippleBounds }"))
        assertTrue("uUseRippleMap declared with default 0.0", src.contains("{ type : float,  name : uUseRippleMap, default : 0.0 }"))
        assertTrue("uMeniscusFactor declared with default 0.0", src.contains("{ type : float,  name : uMeniscusFactor, default : 0.0 }"))
        assertTrue("ripple fetch gated on uUseRippleMap", src.contains("if (materialParams.uUseRippleMap > 0.5)"))
        assertTrue("ripple slope subtracts into wakeSlope", src.contains("wakeSlope -= localSlope * materialParams.uRippleBounds.w * edgeFade;"))
    }

    @Test
    fun underwaterMatAddsAnalyticSnellWindowAndMeniscusWithZeroSamplers() {
        val src = mat("underwater.mat")
        assertTrue("uSnellStrength declared", src.contains("{ type : float,  name : uSnellStrength, default : 0.0 }"))
        assertTrue("uMeniscusFactor declared", src.contains("{ type : float,  name : uMeniscusFactor, default : 0.0 }"))
        assertTrue("uSkyZenithColor declared", src.contains("{ type : float3, name : uSkyZenithColor }"))
        assertTrue("Snell window smoothstep present", src.contains("float snellWindow = smoothstep(0.58, 0.74, upCos);"))
        assertFalse("underwater.mat remains texture-free", src.contains("texture(") || src.contains("textureLod("))
    }

    @Test
    fun terrainMatAddsZeroSamplerTierGatedUnderwaterCaustics() {
        val src = mat("terrain.mat")
        assertTrue(
            "uUnderwaterCausticsStrength declared with default 0.0",
            src.contains("{ type : float,  name : uUnderwaterCausticsStrength, default : 0.0 }"),
        )
        assertTrue(
            "uUnderwaterCausticsTime declared with default 0.0",
            src.contains("{ type : float,  name : uUnderwaterCausticsTime, default : 0.0 }"),
        )
        assertTrue(
            "uUnderwaterCausticsColor declared",
            src.contains("{ type : float3, name : uUnderwaterCausticsColor }"),
        )
        assertTrue(
            "caustics gated on uUnderwaterCausticsStrength > 0.001",
            src.contains("if (materialParams.uUnderwaterCausticsStrength > 0.001)"),
        )
        val samplerCount = Regex("\\{\\s*type\\s*:\\s*sampler").findAll(src).count()
        assertTrue("terrain.mat stays within <= 9 user samplers, found $samplerCount", samplerCount <= 9)
    }
}
