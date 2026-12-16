package app.linkpoint.viewer.theme

import android.content.SharedPreferences
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.world.DevicePowerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Exhaustive JVM unit and contract tests for [UiEffectsPolicy], startup hardware-tier defaults
 * in [Prefs], and zero-allocation / power-gating contracts for UI effects.
 */
class UiEffectsPolicyTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun classifyHardwareTierHandlesLowRamAndMemoryClassThresholds() {
        assertEquals(
            DeviceHardwareTier.CONSTRAINED,
            UiEffectsPolicy.classifyHardwareTier(isLowRamDevice = true, memoryClassMb = 512),
        )
        assertEquals(
            DeviceHardwareTier.CONSTRAINED,
            UiEffectsPolicy.classifyHardwareTier(isLowRamDevice = false, memoryClassMb = 64),
        )
        assertEquals(
            DeviceHardwareTier.CONSTRAINED,
            UiEffectsPolicy.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = UiEffectsPolicy.LOW_MEMORY_CLASS_MB,
            ),
        )
        assertEquals(
            DeviceHardwareTier.STANDARD,
            UiEffectsPolicy.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = UiEffectsPolicy.LOW_MEMORY_CLASS_MB + 1,
            ),
        )
        assertEquals(
            DeviceHardwareTier.STANDARD,
            UiEffectsPolicy.classifyHardwareTier(isLowRamDevice = false, memoryClassMb = 256),
        )
        assertEquals(
            DeviceHardwareTier.STANDARD,
            UiEffectsPolicy.classifyHardwareTier(isLowRamDevice = false, memoryClassMb = 0),
        )
    }

    @Test
    fun resolveCoversEveryCombinationOfPreferencesHardwarePowerThermalAndReducedMotion() {
        val prefOptions = listOf<Boolean?>(null, false, true)
        val tiers = DeviceHardwareTier.entries
        val bools = listOf(false, true)
        var testedCases = 0

        for (crtPref in prefOptions) {
            for (glassPref in prefOptions) {
                for (tier in tiers) {
                    for (appBatterySaver in bools) {
                        for (osPowerSaveMode in bools) {
                            for (thermalThrottling in bools) {
                                for (reducedMotion in bools) {
                                    testedCases++
                                    val state = UiEffectsPolicy.resolve(
                                        crtPreference = crtPref,
                                        glassPreference = glassPref,
                                        hardwareTier = tier,
                                        appBatterySaver = appBatterySaver,
                                        osPowerSaveMode = osPowerSaveMode,
                                        thermalThrottling = thermalThrottling,
                                        reducedMotion = reducedMotion,
                                    )
                                    val defaultOn = tier != DeviceHardwareTier.CONSTRAINED
                                    val desiredCrt = crtPref ?: defaultOn
                                    val desiredGlass = glassPref ?: defaultOn
                                    val suspended = appBatterySaver || osPowerSaveMode || thermalThrottling

                                    assertEquals(
                                        "powerOrThermalSuspended mismatch",
                                        suspended,
                                        state.powerOrThermalSuspended,
                                    )
                                    assertEquals(
                                        "crtEffectsEnabled mismatch",
                                        desiredCrt && !suspended,
                                        state.crtEffectsEnabled,
                                    )
                                    assertEquals(
                                        "glassEffectsEnabled mismatch",
                                        desiredGlass && !suspended,
                                        state.glassEffectsEnabled,
                                    )
                                    assertEquals(
                                        "decorativeAnimationsEnabled mismatch",
                                        tier != DeviceHardwareTier.CONSTRAINED && !suspended && !reducedMotion,
                                        state.decorativeAnimationsEnabled,
                                    )
                                    assertEquals(
                                        "crtPausedByPowerPolicy mismatch",
                                        desiredCrt && suspended,
                                        state.crtPausedByPowerPolicy,
                                    )
                                    assertEquals(
                                        "glassPausedByPowerPolicy mismatch",
                                        desiredGlass && suspended,
                                        state.glassPausedByPowerPolicy,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        assertEquals(288, testedCases)
    }

    @Test
    fun resolveFromDevicePowerStateSuspendsOnBatterySaverOsPowerSaveAndThermalProtection() {
        val normal = UiEffectsPolicy.resolve(
            crtPreference = true,
            glassPreference = true,
            hardwareTier = DeviceHardwareTier.STANDARD,
            powerState = DevicePowerState(),
        )
        assertTrue(normal.crtEffectsEnabled)
        assertTrue(normal.glassEffectsEnabled)
        assertTrue(normal.decorativeAnimationsEnabled)
        assertFalse(normal.powerOrThermalSuspended)
        assertFalse(normal.crtPausedByPowerPolicy)
        assertFalse(normal.glassPausedByPowerPolicy)

        val appSaver = UiEffectsPolicy.resolve(
            crtPreference = true,
            glassPreference = true,
            hardwareTier = DeviceHardwareTier.STANDARD,
            powerState = DevicePowerState(appBatterySaver = true),
        )
        assertFalse(appSaver.crtEffectsEnabled)
        assertFalse(appSaver.glassEffectsEnabled)
        assertFalse(appSaver.decorativeAnimationsEnabled)
        assertTrue(appSaver.powerOrThermalSuspended)
        assertTrue(appSaver.crtPausedByPowerPolicy)
        assertTrue(appSaver.glassPausedByPowerPolicy)

        val osSaver = UiEffectsPolicy.resolve(
            crtPreference = true,
            glassPreference = true,
            hardwareTier = DeviceHardwareTier.STANDARD,
            powerState = DevicePowerState(osPowerSaveMode = true),
        )
        assertFalse(osSaver.crtEffectsEnabled)
        assertFalse(osSaver.glassEffectsEnabled)
        assertFalse(osSaver.decorativeAnimationsEnabled)
        assertTrue(osSaver.powerOrThermalSuspended)

        val thermalHeadroomCritical = UiEffectsPolicy.resolve(
            crtPreference = true,
            glassPreference = true,
            hardwareTier = DeviceHardwareTier.STANDARD,
            powerState = DevicePowerState(thermalHeadroom = DevicePowerState.THERMAL_HEADROOM_CRITICAL_THRESHOLD),
        )
        assertFalse(thermalHeadroomCritical.crtEffectsEnabled)
        assertFalse(thermalHeadroomCritical.glassEffectsEnabled)
        assertFalse(thermalHeadroomCritical.decorativeAnimationsEnabled)
        assertTrue(thermalHeadroomCritical.powerOrThermalSuspended)

        val preThrottleOnly = UiEffectsPolicy.resolve(
            crtPreference = true,
            glassPreference = true,
            hardwareTier = DeviceHardwareTier.STANDARD,
            powerState = DevicePowerState(thermalHeadroom = DevicePowerState.THERMAL_HEADROOM_WARN_THRESHOLD),
        )
        assertTrue(preThrottleOnly.crtEffectsEnabled)
        assertTrue(preThrottleOnly.glassEffectsEnabled)
        assertTrue(preThrottleOnly.decorativeAnimationsEnabled)
        assertFalse(preThrottleOnly.powerOrThermalSuspended)
    }

    @Test
    fun prefsUsesHardwareTierOnlyWhenKeysAreUnsetAndBatterySaverNeverMutatesPrefs() {
        val constrainedStore = InMemorySharedPreferences()
        val constrainedPrefs = Prefs(constrainedStore, DeviceHardwareTier.CONSTRAINED)
        assertFalse(constrainedPrefs.crtEffectsEnabled)
        assertFalse(constrainedPrefs.glassEffectsEnabled)
        assertFalse("Reading unset defaults must not mutate SharedPreferences", constrainedStore.contains("crt_effects_enabled"))
        assertFalse("Reading unset defaults must not mutate SharedPreferences", constrainedStore.contains("glass_effects_enabled"))

        // Explicit user opt-in overrides constrained tier default
        constrainedPrefs.crtEffectsEnabled = true
        constrainedPrefs.glassEffectsEnabled = true
        assertTrue(constrainedPrefs.crtEffectsEnabled)
        assertTrue(constrainedPrefs.glassEffectsEnabled)

        val standardStore = InMemorySharedPreferences()
        val standardPrefs = Prefs(standardStore, DeviceHardwareTier.STANDARD)
        assertTrue(standardPrefs.crtEffectsEnabled)
        assertTrue(standardPrefs.glassEffectsEnabled)
        assertFalse(standardStore.contains("crt_effects_enabled"))
        assertFalse(standardStore.contains("glass_effects_enabled"))

        // Toggling Battery Saver on and off suspends and restores effective effects without mutating SharedPreferences
        val duringSaver = UiEffectsPolicy.resolve(
            crtPreference = standardPrefs.crtEffectsEnabled,
            glassPreference = standardPrefs.glassEffectsEnabled,
            hardwareTier = standardPrefs.hardwareTier,
            appBatterySaver = true,
        )
        assertFalse(duringSaver.crtEffectsEnabled)
        assertFalse(duringSaver.glassEffectsEnabled)
        assertTrue(duringSaver.crtPausedByPowerPolicy)
        assertTrue(duringSaver.glassPausedByPowerPolicy)
        assertFalse(standardStore.contains("crt_effects_enabled"))
        assertFalse(standardStore.contains("glass_effects_enabled"))

        val afterSaver = UiEffectsPolicy.resolve(
            crtPreference = standardPrefs.crtEffectsEnabled,
            glassPreference = standardPrefs.glassEffectsEnabled,
            hardwareTier = standardPrefs.hardwareTier,
            appBatterySaver = false,
        )
        assertTrue(afterSaver.crtEffectsEnabled)
        assertTrue(afterSaver.glassEffectsEnabled)
        assertFalse(afterSaver.crtPausedByPowerPolicy)
        assertFalse(afterSaver.glassPausedByPowerPolicy)
    }

    @Test
    fun prefsAlignsDeviceTierDefaultsAndHardwareTierFallbacks() {
        val constrainedFromDefaults = Prefs(InMemorySharedPreferences(), DeviceTierDefaults.CONSTRAINED)
        assertEquals(DeviceHardwareTier.CONSTRAINED, constrainedFromDefaults.hardwareTier)
        assertFalse(constrainedFromDefaults.crtEffectsEnabled)
        assertFalse(constrainedFromDefaults.glassEffectsEnabled)

        val highEndFromDefaults = Prefs(InMemorySharedPreferences(), DeviceTierDefaults.HIGH_END)
        assertEquals(DeviceHardwareTier.STANDARD, highEndFromDefaults.hardwareTier)
        assertTrue(highEndFromDefaults.crtEffectsEnabled)
        assertTrue(highEndFromDefaults.glassEffectsEnabled)

        val constrainedFromHardware = Prefs(InMemorySharedPreferences(), DeviceHardwareTier.CONSTRAINED)
        assertEquals(DeviceTierDefaults.CONSTRAINED, constrainedFromHardware.deviceTierDefaults)
        assertFalse(constrainedFromHardware.crtEffectsEnabled)
        assertFalse(constrainedFromHardware.glassEffectsEnabled)
    }

    @Test
    fun xmbSilkWaveBackdropPreallocatesPathsAndAvoidsPerFramePathAllocation() {
        val shaders = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/LiquidGlassShaders.kt")
        val fnStart = shaders.indexOf("fun XmbSilkWaveBackdrop(")
        val fnEnd = shaders.indexOf("fun WinampEqVisualizer(")
        assertTrue("Expected XmbSilkWaveBackdrop before WinampEqVisualizer", fnStart in 0 until fnEnd)
        val xmbBody = shaders.substring(fnStart, fnEnd)

        assertTrue("XmbSilkWaveBackdrop must check LocalDecorativeMotionAllowed", xmbBody.contains("LocalDecorativeMotionAllowed.current"))
        assertTrue("XmbSilkWaveBackdrop must rewind reused Path objects", xmbBody.contains(".rewind()"))
        val canvasStart = xmbBody.indexOf("Canvas(")
        assertTrue("XmbSilkWaveBackdrop must contain a Canvas", canvasStart > 0)
        val canvasBody = xmbBody.substring(canvasStart)
        assertFalse(
            "XmbSilkWaveBackdrop Canvas draw block must not allocate Path() per frame",
            canvasBody.contains("Path()"),
        )
    }

    @Test
    fun decorativeAnimationsAndOverlaysRespectPowerGatingContracts() {
        val shaders = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/LiquidGlassShaders.kt")
        val winampStart = shaders.indexOf("fun WinampEqVisualizer(")
        val winampEnd = shaders.indexOf("fun MacAquaTrafficLights(")
        assertTrue("Expected WinampEqVisualizer before MacAquaTrafficLights", winampStart in 0 until winampEnd)
        val winampBody = shaders.substring(winampStart, winampEnd)
        assertTrue("WinampEqVisualizer must check LocalDecorativeMotionAllowed", winampBody.contains("LocalDecorativeMotionAllowed.current"))
        assertTrue("liquidGlassSurface must guard RuntimeShader behind glassEnabled", shaders.contains("if (glassEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)"))

        val statePrimitives = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/StatePrimitives.kt")
        val shimmerStart = statePrimitives.indexOf("fun rememberSkeletonShimmerAlpha(")
        val shimmerEnd = statePrimitives.indexOf("fun SkeletonBar(")
        assertTrue("Expected rememberSkeletonShimmerAlpha before SkeletonBar", shimmerStart in 0 until shimmerEnd)
        val shimmerBody = statePrimitives.substring(shimmerStart, shimmerEnd)
        assertTrue("rememberSkeletonShimmerAlpha must check LocalDecorativeMotionAllowed", shimmerBody.contains("LocalDecorativeMotionAllowed.current"))
        assertTrue("rememberSkeletonShimmerAlpha must use shouldRunDecorativeAnimation", shimmerBody.contains("AccessibleControlsDefaults.shouldRunDecorativeAnimation("))

        val shells = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/DesignPackShells.kt")
        val crtStart = shells.indexOf("fun CrtScanlineOverlay(")
        val crtEnd = shells.indexOf("internal fun PipBoyConsoleShell(")
        val crtBody = shells.substring(crtStart, crtEnd)
        assertTrue("CrtScanlineOverlay must return early when disabled", crtBody.contains("if (!enabled) return"))

        val picker = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/AppearancePicker.kt")
        assertTrue("AppearancePicker must display CRT paused note", picker.contains("appearance_crt_paused_note"))
        assertTrue("AppearancePicker must display Glass paused note", picker.contains("appearance_glass_paused_note"))
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            @Suppress("UNCHECKED_CAST")
            return (data[key] as? MutableSet<String>) ?: defValues
        }
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                for ((k, v) in pending) {
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }
    }
}
