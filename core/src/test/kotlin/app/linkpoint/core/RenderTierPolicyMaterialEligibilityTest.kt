package app.linkpoint.core

import app.linkpoint.core.scene.RenderTierPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderTierPolicyMaterialEligibilityTest {

    private val allOptionalMaterials = listOf(
        "beacon",
        RenderTierPolicy.MATERIAL_AURORA_SKY,
        RenderTierPolicy.MATERIAL_GOD_RAYS,
        "weather_precip",
        RenderTierPolicy.MATERIAL_PROBE_GGX_PREFILTER,
    )

    private val allStageableMaterials = allOptionalMaterials + listOf(
        RenderTierPolicy.MATERIAL_PRIM_MIRROR,
        RenderTierPolicy.MATERIAL_WATER_LIT,
        RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS,
        RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND,
        RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS,
    )

    @Test
    fun `CONSTRAINED excludes aurora_sky, god_rays, probe_ggx_prefilter, prim_mirror, water_lit, and disabled blend materials while retaining beacon and weather_precip`() {
        val policy = RenderTierPolicy.forTier(DeviceTier.CONSTRAINED)

        assertFalse(policy.isMaterialEnabled(RenderTierPolicy.MATERIAL_AURORA_SKY))
        assertFalse(policy.isMaterialEnabled(RenderTierPolicy.MATERIAL_GOD_RAYS))
        assertFalse(policy.isMaterialEnabled(RenderTierPolicy.MATERIAL_PROBE_GGX_PREFILTER))
        assertFalse(policy.isMaterialEnabled(RenderTierPolicy.MATERIAL_PRIM_MIRROR))
        assertFalse(policy.isMaterialEnabled(RenderTierPolicy.MATERIAL_WATER_LIT))
        assertFalse(policy.isMaterialEnabled(RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS))
        assertFalse(policy.isMaterialEnabled(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND))
        assertFalse(policy.isMaterialEnabled(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS))
        assertTrue(policy.isMaterialEnabled("beacon"))
        assertTrue(policy.isMaterialEnabled("weather_precip"))
        assertTrue(policy.isMaterialEnabled("prim_blend"))
        assertEquals(0, policy.maxLitBlendMaterialInstances)

        assertEquals(
            listOf("beacon", "weather_precip"),
            policy.filterOptionalMaterialNames(allOptionalMaterials),
        )
    }

    @Test
    fun `STANDARD and HIGH_END retain all optional materials, prim_mirror, and blend materials`() {
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val policy = RenderTierPolicy.forTier(tier)
            for (name in allStageableMaterials) {
                assertTrue("$tier must enable $name", policy.isMaterialEnabled(name))
            }
            assertEquals(allOptionalMaterials, policy.filterOptionalMaterialNames(allOptionalMaterials))
        }
    }

    @Test
    fun `filterWarmupMaterialNames omits prim_mirror and disabled blend materials on CONSTRAINED and two-pass blend variants when disallowed`() {
        val coreWarmups = listOf(
            "prim_lit",
            "prim_lit_mask",
            RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND,
            RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS,
            "prim",
            "prim_mask",
            "prim_blend",
            RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS,
            "terrain",
            "sky",
            "water",
            RenderTierPolicy.MATERIAL_WATER_LIT,
            "clouds",
            RenderTierPolicy.MATERIAL_PRIM_MIRROR,
        )

        val constrainedTwoPassAllowed = RenderTierPolicy.CONSTRAINED.filterWarmupMaterialNames(
            materialNames = coreWarmups,
            allowTwoPassBlend = true,
        )
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_MIRROR in constrainedTwoPassAllowed)
        assertFalse(RenderTierPolicy.MATERIAL_WATER_LIT in constrainedTwoPassAllowed)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND in constrainedTwoPassAllowed)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS in constrainedTwoPassAllowed)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS in constrainedTwoPassAllowed)
        assertEquals(9, constrainedTwoPassAllowed.size)

        val constrainedTwoPassDisallowed = RenderTierPolicy.CONSTRAINED.filterWarmupMaterialNames(
            materialNames = coreWarmups,
            allowTwoPassBlend = false,
        )
        assertEquals(constrainedTwoPassAllowed, constrainedTwoPassDisallowed)
        assertEquals(9, constrainedTwoPassDisallowed.size)

        val standardTwoPassAllowed = RenderTierPolicy.STANDARD.filterWarmupMaterialNames(
            materialNames = coreWarmups,
            allowTwoPassBlend = true,
        )
        assertEquals(coreWarmups, standardTwoPassAllowed)

        val standardTwoPassDisallowed = RenderTierPolicy.STANDARD.filterWarmupMaterialNames(
            materialNames = coreWarmups,
            allowTwoPassBlend = false,
        )
        assertTrue(RenderTierPolicy.MATERIAL_PRIM_MIRROR in standardTwoPassDisallowed)
        assertTrue(RenderTierPolicy.MATERIAL_WATER_LIT in standardTwoPassDisallowed)
        assertTrue(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND in standardTwoPassDisallowed)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS in standardTwoPassDisallowed)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS in standardTwoPassDisallowed)
    }

    @Test
    fun `missingEnabledMaterials computes exact upgrade delta from CONSTRAINED to STANDARD and empty on downgrade`() {
        val loadedOnConstrained = setOf("beacon", "weather_precip")

        val missingOnStandard = RenderTierPolicy.STANDARD.missingEnabledMaterials(
            candidateNames = allStageableMaterials,
            loadedNames = loadedOnConstrained,
        )
        assertEquals(
            listOf(
                RenderTierPolicy.MATERIAL_AURORA_SKY,
                RenderTierPolicy.MATERIAL_GOD_RAYS,
                RenderTierPolicy.MATERIAL_PROBE_GGX_PREFILTER,
                RenderTierPolicy.MATERIAL_PRIM_MIRROR,
                RenderTierPolicy.MATERIAL_WATER_LIT,
                RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS,
                RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND,
                RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS,
            ),
            missingOnStandard,
        )

        val missingAfterUpgrade = RenderTierPolicy.STANDARD.missingEnabledMaterials(
            candidateNames = allStageableMaterials,
            loadedNames = allStageableMaterials.toSet(),
        )
        assertTrue(missingAfterUpgrade.isEmpty())

        val missingOnDowngrade = RenderTierPolicy.CONSTRAINED.missingEnabledMaterials(
            candidateNames = allStageableMaterials,
            loadedNames = allStageableMaterials.toSet(),
        )
        assertTrue(missingOnDowngrade.isEmpty())
    }
}
