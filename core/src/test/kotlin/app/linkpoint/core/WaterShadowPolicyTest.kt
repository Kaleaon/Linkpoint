package app.linkpoint.core

import app.linkpoint.core.scene.FilamentPowerLoadPolicy
import app.linkpoint.core.scene.FilamentRenderPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaterShadowPolicyTest {

    @Test
    fun `shouldUseLitWaterShadows enables lit water only on Standard and High tiers when sun shadows are active and battery saver is off`() {
        assertFalse(
            FilamentRenderPolicy.shouldUseLitWaterShadows(
                sunShadowsActive = true,
                deviceTier = DeviceTier.CONSTRAINED,
                batterySaver = false,
            ),
        )
        assertTrue(
            FilamentRenderPolicy.shouldUseLitWaterShadows(
                sunShadowsActive = true,
                deviceTier = DeviceTier.STANDARD,
                batterySaver = false,
            ),
        )
        assertTrue(
            FilamentRenderPolicy.shouldUseLitWaterShadows(
                sunShadowsActive = true,
                deviceTier = DeviceTier.HIGH_END,
                batterySaver = false,
            ),
        )
        assertFalse(
            FilamentRenderPolicy.shouldUseLitWaterShadows(
                sunShadowsActive = false,
                deviceTier = DeviceTier.HIGH_END,
                batterySaver = false,
            ),
        )
        assertFalse(
            FilamentRenderPolicy.shouldUseLitWaterShadows(
                sunShadowsActive = true,
                deviceTier = DeviceTier.HIGH_END,
                batterySaver = true,
            ),
        )
    }

    @Test
    fun `shouldUseLitWaterShadows shadowDetail overload respects shadowDetail, deviceTier, and batterySaver`() {
        assertFalse(
            FilamentRenderPolicy.shouldUseLitWaterShadows(
                shadowDetail = 0,
                deviceTier = DeviceTier.HIGH_END,
            ),
        )
        assertTrue(
            FilamentRenderPolicy.shouldUseLitWaterShadows(
                shadowDetail = 1,
                deviceTier = DeviceTier.STANDARD,
            ),
        )
        assertTrue(
            FilamentRenderPolicy.shouldUseLitWaterShadows(
                shadowDetail = 3,
                deviceTier = DeviceTier.HIGH_END,
            ),
        )
        assertFalse(
            FilamentRenderPolicy.shouldUseLitWaterShadows(
                shadowDetail = 3,
                deviceTier = DeviceTier.CONSTRAINED,
            ),
        )
        assertFalse(
            FilamentRenderPolicy.shouldUseLitWaterShadows(
                shadowDetail = 3,
                deviceTier = DeviceTier.STANDARD,
                batterySaver = true,
            ),
        )
    }

    @Test
    fun `shouldUseLitWaterShadows sheds lit water under GPU overload, thermal throttling, conserve mode, and battery saver then recovers`() {
        val normalPolicy = FilamentPowerLoadPolicy()
        assertTrue(normalPolicy.allowLitWaterShadows)

        val constrainedPolicies = listOf(
            FilamentPowerLoadPolicy(gpuOverloaded = true),
            FilamentPowerLoadPolicy(thermalThrottling = true),
            FilamentPowerLoadPolicy(conserveMode = true),
            FilamentPowerLoadPolicy(batterySaverEnabled = true),
        )

        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            for (policy in constrainedPolicies) {
                assertFalse(policy.allowLitWaterShadows)
                assertFalse(
                    FilamentRenderPolicy.shouldUseLitWaterShadows(
                        sunShadowsActive = true,
                        deviceTier = tier,
                        batterySaver = false,
                        powerPolicy = policy,
                    ),
                )
            }
            // Explicit default powerPolicy must not override batterySaver = true.
            assertFalse(
                FilamentRenderPolicy.shouldUseLitWaterShadows(
                    sunShadowsActive = true,
                    deviceTier = tier,
                    batterySaver = true,
                    powerPolicy = normalPolicy,
                ),
            )
            // Recovers automatically when load and thermal constraints clear.
            assertTrue(
                FilamentRenderPolicy.shouldUseLitWaterShadows(
                    sunShadowsActive = true,
                    deviceTier = tier,
                    batterySaver = false,
                    powerPolicy = normalPolicy,
                ),
            )
        }

        // Constrained tier remains unlit even when powerPolicy is normal.
        assertFalse(
            FilamentRenderPolicy.shouldUseLitWaterShadows(
                sunShadowsActive = true,
                deviceTier = DeviceTier.CONSTRAINED,
                batterySaver = false,
                powerPolicy = normalPolicy,
            ),
        )
    }

    @Test
    fun `shouldUseLitWaterShadows shadowDetail overload sheds lit water under GPU overload, cascade reduction, thermal throttling, and conserve mode then recovers`() {
        val normalPolicy = FilamentPowerLoadPolicy()

        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            assertFalse(
                FilamentRenderPolicy.shouldUseLitWaterShadows(
                    shadowDetail = 3,
                    deviceTier = tier,
                    gpuOverloaded = true,
                ),
            )
            assertFalse(
                FilamentRenderPolicy.shouldUseLitWaterShadows(
                    shadowDetail = 3,
                    deviceTier = tier,
                    gpuOverloaded = true,
                    powerPolicy = normalPolicy,
                ),
            )
            assertFalse(
                FilamentRenderPolicy.shouldUseLitWaterShadows(
                    shadowDetail = 3,
                    deviceTier = tier,
                    cascadeReduction = 1,
                ),
            )
            assertFalse(
                FilamentRenderPolicy.shouldUseLitWaterShadows(
                    shadowDetail = 3,
                    deviceTier = tier,
                    cascadeReduction = 1,
                    powerPolicy = normalPolicy,
                ),
            )
            assertFalse(
                FilamentRenderPolicy.shouldUseLitWaterShadows(
                    shadowDetail = 3,
                    deviceTier = tier,
                    powerPolicy = FilamentPowerLoadPolicy(thermalThrottling = true),
                ),
            )
            assertFalse(
                FilamentRenderPolicy.shouldUseLitWaterShadows(
                    shadowDetail = 3,
                    deviceTier = tier,
                    powerPolicy = FilamentPowerLoadPolicy(conserveMode = true),
                ),
            )
            assertFalse(
                FilamentRenderPolicy.shouldUseLitWaterShadows(
                    shadowDetail = 3,
                    deviceTier = tier,
                    powerPolicy = FilamentPowerLoadPolicy(gpuOverloaded = true),
                ),
            )
            // Recovers automatically when load and thermal constraints clear.
            assertTrue(
                FilamentRenderPolicy.shouldUseLitWaterShadows(
                    shadowDetail = 3,
                    deviceTier = tier,
                    gpuOverloaded = false,
                    cascadeReduction = 0,
                    powerPolicy = normalPolicy,
                ),
            )
        }
    }
}
