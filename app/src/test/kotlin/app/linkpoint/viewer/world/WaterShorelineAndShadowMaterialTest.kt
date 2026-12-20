package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.DisplacerCut
import app.linkpoint.core.scene.MatFileParser
import app.linkpoint.core.scene.RenderTierPolicy
import com.google.android.filament.Material
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class WaterShorelineAndShadowMaterialTest {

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
    fun shorelineUniformDefaultsAreSafeAndConsistent() {
        assertEquals(0.35f, WaterMaterialDriver.DEFAULT_SHORE_FADE_DEPTH_METERS, 1e-6f)
        assertEquals(0.65f, WaterMaterialDriver.DEFAULT_SHORE_FOAM_DEPTH_METERS, 1e-6f)
        assertEquals(0.55f, WaterMaterialDriver.DEFAULT_SHORE_FOAM_STRENGTH, 1e-6f)

        val params = WaterSurfaceParams(
            fogColorR = 0.2f,
            fogColorG = 0.4f,
            fogColorB = 0.5f,
            fogDensity = 0.1f,
            fogModifier = 1.0,
            fresnelScale = 0.4f,
            fresnelOffset = 0.5f,
            timeSeconds = 0f,
            pixelAngle = 0.001f,
            waterHeight = 20f,
            waveDir1X = 1f,
            waveDir1Y = 0f,
            waveDir2X = 0f,
            waveDir2Y = 1f,
            normalScaleMapX = 1f,
            normalScaleMapY = 1f,
            normalScaleMapZ = 1f,
            normalMapCurrent = UUID(0L, 0L),
            blurMultiplier = 0.04,
            refractionAbove = 0.03f,
            refractionBelow = 0.02f,
            displacerTarget = DisplacerCut.REGION,
        )
        assertEquals(0.35f, params.shoreFadeDepth, 1e-6f)
        assertEquals(0.65f, params.shoreFoamDepth, 1e-6f)
        assertEquals(0.55f, params.shoreFoamStrength, 1e-6f)
    }

    @Test
    fun waterLitStartupGatingAndVariantWarmupMatchDeviceTier() {
        assertFalse(RenderTierPolicy.forTier(DeviceTier.CONSTRAINED).isMaterialEnabled(RenderTierPolicy.MATERIAL_WATER_LIT))
        assertTrue(RenderTierPolicy.forTier(DeviceTier.STANDARD).isMaterialEnabled(RenderTierPolicy.MATERIAL_WATER_LIT))
        assertTrue(RenderTierPolicy.forTier(DeviceTier.HIGH_END).isMaterialEnabled(RenderTierPolicy.MATERIAL_WATER_LIT))

        assertFalse(Materials.shouldLoadWaterLitAtStartup(DeviceTier.CONSTRAINED))
        assertTrue(Materials.shouldLoadWaterLitAtStartup(DeviceTier.STANDARD))
        assertTrue(Materials.shouldLoadWaterLitAtStartup(DeviceTier.HIGH_END))

        assertTrue(RenderTierPolicy.MATERIAL_WATER_LIT in MaterialVariantWarmupCoordinator.CORE_WARMUP_MATERIAL_NAMES)
        assertTrue(RenderTierPolicy.MATERIAL_WATER_LIT in Materials.TIER_STAGEABLE_MATERIAL_NAMES)
        assertFalse(RenderTierPolicy.MATERIAL_WATER_LIT in Materials.selectCoreWarmupMaterialNames(DeviceTier.CONSTRAINED))
        assertTrue(RenderTierPolicy.MATERIAL_WATER_LIT in Materials.selectCoreWarmupMaterialNames(DeviceTier.STANDARD))
        assertTrue(RenderTierPolicy.MATERIAL_WATER_LIT in Materials.selectCoreWarmupMaterialNames(DeviceTier.HIGH_END))
        assertFalse(
            RenderTierPolicy.MATERIAL_WATER_LIT in Materials.selectCoreWarmupMaterialNames(
                deviceTier = DeviceTier.STANDARD,
                hasWaterLit = false,
            ),
        )

        val mask = MaterialVariantWarmupCoordinator.variantMaskFor("water_lit")
        assertTrue(
            "water_lit warmup variant mask must include SHADOW_RECEIVER",
            (mask and Material.UserVariantFilterBit.SHADOW_RECEIVER) != 0,
        )
    }

    @Test
    fun waterShadowSwitchStateTogglesLitWaterAndReceiveShadowsSafely() {
        val standardState = WaterShadowSwitchState(hasLitMaterial = true)
        assertFalse(standardState.useLitWater)
        assertFalse(standardState.effectiveReceiveShadows(isUnderwater = false))

        // Enabling shadows above water activates water_lit and receiveShadows(true).
        val enableAbove = standardState.updateShadowPreference(requestedShadows = true, isUnderwater = false)
        assertTrue(enableAbove.changed)
        assertTrue(enableAbove.useLitWater)
        assertTrue(enableAbove.receiveShadows)

        // Redundant enable is a no-op.
        val redundant = standardState.updateShadowPreference(requestedShadows = true, isUnderwater = false)
        assertFalse(redundant.changed)

        // Underwater disables receiveShadows even while shadow preference stays enabled.
        assertFalse(standardState.effectiveReceiveShadows(isUnderwater = true))
        assertTrue(standardState.effectiveReceiveShadows(isUnderwater = false))

        // Disabling shadows returns to unlit water and receiveShadows(false).
        val disable = standardState.updateShadowPreference(requestedShadows = false, isUnderwater = false)
        assertTrue(disable.changed)
        assertFalse(disable.useLitWater)
        assertFalse(disable.receiveShadows)

        // Constrained devices without water_lit stay unlit until water_lit attaches lazily.
        val constrainedState = WaterShadowSwitchState(hasLitMaterial = false)
        val constrainedEnable = constrainedState.updateShadowPreference(requestedShadows = true, isUnderwater = false)
        assertFalse(constrainedEnable.changed)
        assertFalse(constrainedEnable.useLitWater)
        assertFalse(constrainedEnable.receiveShadows)

        // Once water_lit attaches after a tier upgrade, the previously requested shadow preference activates.
        val lazyAttach = constrainedState.updateLitMaterialAvailability(hasLitMaterial = true, isUnderwater = false)
        assertTrue(lazyAttach.changed)
        assertTrue(lazyAttach.useLitWater)
        assertTrue(lazyAttach.receiveShadows)

        // Redundant availability update is a no-op.
        val redundantAttach = constrainedState.updateLitMaterialAvailability(hasLitMaterial = true, isUnderwater = false)
        assertFalse(redundantAttach.changed)

        // Lazy attach while underwater marks useLitWater=true while keeping receiveShadows=false underwater.
        val underwaterState = WaterShadowSwitchState(hasLitMaterial = false)
        val _ = underwaterState.updateShadowPreference(requestedShadows = true, isUnderwater = true)
        val lazyUnderwaterAttach = underwaterState.updateLitMaterialAvailability(hasLitMaterial = true, isUnderwater = true)
        assertTrue(lazyUnderwaterAttach.changed)
        assertTrue(lazyUnderwaterAttach.useLitWater)
        assertFalse(lazyUnderwaterAttach.receiveShadows)
        assertTrue(underwaterState.effectiveReceiveShadows(isUnderwater = false))
    }

    @Test
    fun waterMatAndWaterLitMatDeclareShorelineUniformsAndRespectSamplerBudget() {
        val samplerRegex = Regex("""\{\s*type\s*:\s*sampler""")
        for (name in listOf("water.mat", "water_lit.mat")) {
            val src = mat(name)
            assertTrue("$name declares uShoreFadeDepth", src.contains("{ type : float,  name : uShoreFadeDepth, default : 0.35 }"))
            assertTrue("$name declares uShoreFoamDepth", src.contains("{ type : float,  name : uShoreFoamDepth, default : 0.65 }"))
            assertTrue("$name declares uShoreFoamStrength", src.contains("{ type : float,  name : uShoreFoamStrength, default : 0.55 }"))
            assertTrue("$name computes shoreFade from columnDepth", src.contains("shoreFade = smoothstep(0.0, max(materialParams.uShoreFadeDepth, 0.05), columnDepth);"))
            assertTrue("$name computes animated shoreline foam", src.contains("shoreFoam = foamDepthBand * lapBand"))
            val samplerCount = samplerRegex.findAll(src).count()
            assertTrue("$name must stay within <= 9 user samplers, found $samplerCount", samplerCount <= 9)
        }
    }

    @Test
    fun waterLitMatUsesLitShadingWithShadowReceiverAndNormalBeforePrepareMaterial() {
        val src = mat("water_lit.mat")
        val parsed = MatFileParser.parse(src)
        assertEquals("lit", parsed.shadingModel)
        assertEquals("transparent", parsed.blending)
        assertNull("water_lit.mat must omit postLightingBlending so view fog attenuates the full water surface", parsed.postLightingBlending)
        assertFalse(
            "water_lit.mat must keep shadowReceiver enabled in variantFilter",
            "shadowReceiver" in parsed.variantFilter,
        )
        assertFalse(
            "water_lit.mat must keep fog enabled in variantFilter",
            "fog" in parsed.variantFilter,
        )
        assertTrue(
            "water_lit.mat requires tangents for world-space wave normal",
            src.contains("requires : [ tangents ]"),
        )
        val normalAt = parsed.fragmentCode.indexOf("material.normal = puncN;")
        val prepareAt = parsed.fragmentCode.indexOf("prepareMaterial(material);")
        assertTrue("water_lit.mat assigns material.normal before prepareMaterial", normalAt in 0 until prepareAt)
        assertFalse(
            "water_lit.mat must not write material.postLightingColor",
            parsed.fragmentCode.contains("material.postLightingColor"),
        )
        assertTrue(
            "water_lit.mat routes unshadowedColor through material.emissive with exposure weight 1.0",
            parsed.fragmentCode.contains("material.emissive = vec4(unshadowedColor * alpha, 1.0);"),
        )
        assertTrue(
            "water_lit.mat un-exposes screen-space refraction samples before Filament applies exposure once",
            parsed.fragmentCode.contains("sampled /= max(cameraExposure, 1e-4);"),
        )
    }
}
