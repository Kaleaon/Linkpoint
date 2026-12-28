package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.IdentityHashMap

/**
 * Behavioral unit tests for preset-scaled hardware anisotropic filtering:
 * - [GraphicsPreset.anisotropyLevel] mapping across all 7 presets,
 * - [WorldRenderOptimization.resolveAnisotropyLevel] Battery Saver, thermal-tier, device-tier,
 *   conserve-mode, and GPU-overload overrides,
 * - [SamplerAnisotropyLogic] clamping, no-op gating, and active slot rebinding,
 * - [rebindTerrainArraySamplers] (`uDetailArray`, `uNormalArray`, `uMrArray`, `uEmissiveArray`)
 *   and [rebindWaterNormalMapSlots] (`uNormalMap`, `uNormalMap2`) sampler rebinding.
 */
class AnisotropicFilteringTest {

    private class FakeTexture(val label: String, var alive: Boolean = true)

    private class FakeMaterialInstance(val id: Int, var alive: Boolean = true) {
        val reboundParams = mutableListOf<Pair<String, FakeTexture>>()
    }

    private data class FakeSlot(
        val instance: FakeMaterialInstance,
        val textureParam: String,
    )

    @Test
    fun `GraphicsPreset maps expected anisotropy levels across Low through Ultra`() {
        assertEquals(0f, GraphicsPreset.LOW.anisotropyLevel, 0.001f)
        assertEquals(2f, GraphicsPreset.LOW_MID.anisotropyLevel, 0.001f)
        assertEquals(4f, GraphicsPreset.MID.anisotropyLevel, 0.001f)
        assertEquals(4f, GraphicsPreset.MID_HIGH.anisotropyLevel, 0.001f)
        assertEquals(8f, GraphicsPreset.HIGH.anisotropyLevel, 0.001f)
        assertEquals(8f, GraphicsPreset.HIGH_ULTRA.anisotropyLevel, 0.001f)
        assertEquals(8f, GraphicsPreset.ULTRA.anisotropyLevel, 0.001f)
    }

    @Test
    fun `Battery Saver drops anisotropy to zero across all graphics presets`() {
        for (preset in GraphicsPreset.entries) {
            assertEquals(
                "Battery Saver must override ${preset.label} anisotropy to 0f",
                0f,
                WorldRenderOptimization.resolveAnisotropyLevel(
                    preset = preset,
                    batterySaverEnabled = true,
                    thermalTier = ThermalHeadroomTier.NORMAL,
                ),
                0.001f,
            )
        }
    }

    @Test
    fun `thermal headroom tiers cap pre-throttle to 4x and drop throttled to 0x`() {
        assertEquals(
            8f,
            WorldRenderOptimization.resolveAnisotropyLevel(
                preset = GraphicsPreset.ULTRA,
                thermalTier = ThermalHeadroomTier.NORMAL,
            ),
            0.001f,
        )
        assertEquals(
            4f,
            WorldRenderOptimization.resolveAnisotropyLevel(
                preset = GraphicsPreset.HIGH,
                thermalTier = ThermalHeadroomTier.PRE_THROTTLE,
            ),
            0.001f,
        )
        assertEquals(
            2f,
            WorldRenderOptimization.resolveAnisotropyLevel(
                preset = GraphicsPreset.LOW_MID,
                thermalTier = ThermalHeadroomTier.PRE_THROTTLE,
            ),
            0.001f,
        )
        assertEquals(
            0f,
            WorldRenderOptimization.resolveAnisotropyLevel(
                preset = GraphicsPreset.ULTRA,
                thermalTier = ThermalHeadroomTier.THROTTLED,
            ),
            0.001f,
        )
        assertEquals(
            0f,
            WorldRenderOptimization.resolveAnisotropyLevel(
                preset = GraphicsPreset.MID,
                thermalTier = ThermalHeadroomTier.NORMAL,
                thermalThrottling = true,
            ),
            0.001f,
        )
    }

    @Test
    fun `DeviceTier CONSTRAINED drops anisotropy to zero across all graphics presets`() {
        for (preset in GraphicsPreset.entries) {
            assertEquals(
                "DeviceTier.CONSTRAINED must override ${preset.label} anisotropy to 0f",
                0f,
                WorldRenderOptimization.resolveAnisotropyLevel(
                    preset = preset,
                    deviceTier = DeviceTier.CONSTRAINED,
                ),
                0.001f,
            )
        }
    }

    @Test
    fun `conserveMode and gpuOverloaded drop anisotropy to zero across all graphics presets`() {
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            for (preset in GraphicsPreset.entries) {
                assertEquals(
                    "conserveMode must override ${preset.label} on $tier to 0f",
                    0f,
                    WorldRenderOptimization.resolveAnisotropyLevel(
                        preset = preset,
                        deviceTier = tier,
                        conserveMode = true,
                    ),
                    0.001f,
                )
                assertEquals(
                    "gpuOverloaded must override ${preset.label} on $tier to 0f",
                    0f,
                    WorldRenderOptimization.resolveAnisotropyLevel(
                        preset = preset,
                        deviceTier = tier,
                        gpuOverloaded = true,
                    ),
                    0.001f,
                )
            }
        }
    }

    @Test
    fun `STANDARD and HIGH_END preserve preset anisotropy and pre-throttle cap when normal`() {
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            for (preset in GraphicsPreset.entries) {
                assertEquals(
                    "$tier must preserve ${preset.label} anisotropy during normal operation",
                    preset.anisotropyLevel,
                    WorldRenderOptimization.resolveAnisotropyLevel(
                        preset = preset,
                        deviceTier = tier,
                        conserveMode = false,
                        gpuOverloaded = false,
                    ),
                    0.001f,
                )
            }
            assertEquals(
                4f,
                WorldRenderOptimization.resolveAnisotropyLevel(
                    preset = GraphicsPreset.ULTRA,
                    thermalTier = ThermalHeadroomTier.PRE_THROTTLE,
                    deviceTier = tier,
                    conserveMode = false,
                    gpuOverloaded = false,
                ),
                0.001f,
            )
        }
    }

    @Test
    fun `SamplerAnisotropyLogic clamps levels to 0 through 8 and guards NaN`() {
        assertEquals(0f, SamplerAnisotropyLogic.clamp(-4f), 0.001f)
        assertEquals(0f, SamplerAnisotropyLogic.clamp(Float.NaN), 0.001f)
        assertEquals(0f, SamplerAnisotropyLogic.clamp(0f), 0.001f)
        assertEquals(2f, SamplerAnisotropyLogic.clamp(2f), 0.001f)
        assertEquals(4f, SamplerAnisotropyLogic.clamp(4f), 0.001f)
        assertEquals(8f, SamplerAnisotropyLogic.clamp(8f), 0.001f)
        assertEquals(8f, SamplerAnisotropyLogic.clamp(16f), 0.001f)
    }

    @Test
    fun `SamplerAnisotropyLogic rebinds alive slots on change and skips unchanged or dead entries`() {
        val texAlive = FakeTexture("albedo", alive = true)
        val texNormal = FakeTexture("normal", alive = true)
        val texDead = FakeTexture("evicted", alive = false)

        val miAlive = FakeMaterialInstance(1, alive = true)
        val miDead = FakeMaterialInstance(2, alive = false)

        val bindings = IdentityHashMap<FakeTexture, List<FakeSlot>>()
        bindings[texAlive] = listOf(
            FakeSlot(miAlive, "uTexture"),
            FakeSlot(miDead, "uTexture"),
        )
        bindings[texNormal] = listOf(FakeSlot(miAlive, "uNormalMap"))
        bindings[texDead] = listOf(FakeSlot(miAlive, "uEmissiveMap"))

        var samplerAnisotropy = 0f
        var changeCallbacks = 0

        // No-op when clamped level matches current level (0f -> -2f clamps to 0f).
        val unchanged = SamplerAnisotropyLogic.applyAnisotropy(
            currentLevel = samplerAnisotropy,
            requestedLevel = -2f,
            textureBindings = bindings,
            isTextureAlive = { it.alive },
            instanceOf = { it.instance },
            isInstanceAlive = { it.alive },
            onAnisotropyChanged = {
                samplerAnisotropy = it
                changeCallbacks++
            },
            rebindSlot = { tex, slot -> slot.instance.reboundParams.add(slot.textureParam to tex) },
        )
        assertNull(unchanged)
        assertEquals(0, changeCallbacks)
        assertTrue(miAlive.reboundParams.isEmpty())

        // Changing 0f -> 16f clamps to 8f, updates sampler first, then rebinds alive slots only.
        val applied = SamplerAnisotropyLogic.applyAnisotropy(
            currentLevel = samplerAnisotropy,
            requestedLevel = 16f,
            textureBindings = bindings,
            isTextureAlive = { it.alive },
            instanceOf = { it.instance },
            isInstanceAlive = { it.alive },
            onAnisotropyChanged = {
                samplerAnisotropy = it
                changeCallbacks++
            },
            rebindSlot = { tex, slot ->
                assertEquals(8f, samplerAnisotropy, 0.001f)
                slot.instance.reboundParams.add(slot.textureParam to tex)
            },
        )
        assertEquals(8f, applied ?: -1f, 0.001f)
        assertEquals(1, changeCallbacks)
        assertEquals(2, miAlive.reboundParams.size)
        assertTrue(miAlive.reboundParams.contains("uTexture" to texAlive))
        assertTrue(miAlive.reboundParams.contains("uNormalMap" to texNormal))
        assertTrue("Destroyed MaterialInstance must be skipped", miDead.reboundParams.isEmpty())

        // Repeating 8f is a no-op with zero extra rebinds.
        miAlive.reboundParams.clear()
        val repeated = SamplerAnisotropyLogic.applyAnisotropy(
            currentLevel = samplerAnisotropy,
            requestedLevel = 8f,
            textureBindings = bindings,
            isTextureAlive = { it.alive },
            instanceOf = { it.instance },
            isInstanceAlive = { it.alive },
            onAnisotropyChanged = { changeCallbacks++ },
            rebindSlot = { tex, slot -> slot.instance.reboundParams.add(slot.textureParam to tex) },
        )
        assertNull(repeated)
        assertEquals(1, changeCallbacks)
        assertTrue(miAlive.reboundParams.isEmpty())
    }

    @Test
    fun `rebindTerrainArraySamplers rebinds all four array samplers with alive textures or defaults`() {
        val defaultDetail = FakeTexture("default_detail")
        val defaultNormal = FakeTexture("default_normal")
        val defaultMr = FakeTexture("default_mr")
        val defaultEmissive = FakeTexture("default_emissive")
        val detail = FakeTexture("detail_array", alive = true)
        val deadNormal = FakeTexture("normal_array", alive = false)
        val emissive = FakeTexture("emissive_array", alive = true)
        val rebound = LinkedHashMap<String, FakeTexture>()

        rebindTerrainArraySamplers(
            detailArray = detail,
            defaultDetailArray = defaultDetail,
            normalArray = deadNormal,
            defaultNormalArray = defaultNormal,
            mrArray = null,
            defaultMrArray = defaultMr,
            emissiveArray = emissive,
            defaultEmissiveArray = defaultEmissive,
            isTextureAlive = { it.alive },
            bindSampler = { paramName, texture -> rebound[paramName] = texture },
        )

        assertSame(detail, rebound["uDetailArray"])
        assertSame(defaultNormal, rebound["uNormalArray"])
        assertSame(defaultMr, rebound["uMrArray"])
        assertSame(emissive, rebound["uEmissiveArray"])
    }

    @Test
    fun `rebindWaterNormalMapSlots rebinds uNormalMap and uNormalMap2 with alive textures or fallback`() {
        val white = FakeTexture("white")
        val cur = FakeTexture("water_cur", alive = true)
        val dead = FakeTexture("water_dead", alive = false)
        var bound1: FakeTexture? = null
        var bound2: FakeTexture? = null

        rebindWaterNormalMapSlots(
            normalMapTex = cur,
            normalMap2Tex = dead,
            fallbackTexture = white,
            isTextureAlive = { it.alive },
            bindNormalMap = { bound1 = it },
            bindNormalMap2 = { bound2 = it },
        )

        assertSame(cur, bound1)
        assertSame(white, bound2)

        rebindWaterNormalMapSlots(
            normalMapTex = null,
            normalMap2Tex = cur,
            fallbackTexture = white,
            isTextureAlive = { it.alive },
            bindNormalMap = { bound1 = it },
            bindNormalMap2 = { bound2 = it },
        )

        assertSame(white, bound1)
        assertSame(cur, bound2)
    }
}
