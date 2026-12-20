package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.diagnostics.MaterialCompileRecord
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.viewer.world.gles.GlesProgram
import app.linkpoint.viewer.world.gles.GlesShaderCatalog
import app.linkpoint.viewer.world.gles.GlesShaderLibrary
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import app.linkpoint.viewer.world.gles.GlesShaderWarmupPolicy
import app.linkpoint.viewer.world.gles.resolveGlesOffscreenPostProgram
import app.linkpoint.viewer.world.gles.resolveGlesSunShadowPrograms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-Kotlin host JVM unit tests for [GlesShaderWarmupPolicy], tier/ES/shadow-filtered
 * [GlesShaderLibrary] deferred warmup, and [resolveGlesSunShadowPrograms] /
 * [resolveGlesOffscreenPostProgram] lazy lookup gating.
 */
class GlesShaderWarmupPolicyTest {
    private val shadowPrograms = setOf(
        GlesShaderProgramId.SHADOW_DEPTH,
        GlesShaderProgramId.SHADOW_RIGGED,
        GlesShaderProgramId.SHADOW_DEPTH_MASKED,
        GlesShaderProgramId.SHADOW_RIGGED_MASKED,
    )

    private val optionalPostPrograms = setOf(
        GlesShaderProgramId.POST_BLOOM,
        GlesShaderProgramId.GOD_RAYS,
        GlesShaderProgramId.WEATHER_PRECIP,
    )

    private val visibleWorldDeferredPrograms = listOf(
        GlesShaderProgramId.WATER,
        GlesShaderProgramId.RIGGED_MESH,
        GlesShaderProgramId.HUD,
        GlesShaderProgramId.PARTICLE,
    )

    private fun createTrackingLibrary(
        preferEs3: Boolean,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        shadowDetail: Int = 1,
    ): Pair<GlesShaderLibrary, MutableList<GlesShaderProgramId>> {
        val compiled = mutableListOf<GlesShaderProgramId>()
        var nextHandle = 100
        val versionLabel = if (preferEs3) "glsl_300_es" else "glsl_100"
        val maxBones = if (preferEs3) GlesShaderCatalog.MAX_GPU_BONES_ES3 else GlesShaderCatalog.MAX_GPU_BONES_ES2
        val lib = GlesShaderLibrary(
            preferEs3 = preferEs3,
            deviceTier = deviceTier,
            shadowDetail = shadowDetail,
            compilerDelegate = { id ->
                compiled += id
                GlesProgram(id, nextHandle++, versionLabel, maxBones) to
                    MaterialCompileRecord(id.programName, versionLabel, 256, 1L, error = null)
            },
        )
        return lib to compiled
    }

    private fun drainWarmup(
        lib: GlesShaderLibrary,
        maxFrames: Int = 20,
        frameBudget: Int = GlesShaderLibrary.DEFAULT_FRAME_COMPILE_BUDGET,
        warmupPerFrame: Int = GlesShaderLibrary.DEFAULT_WARMUP_PER_FRAME,
    ): Int {
        var frames = 0
        while (lib.hasPendingDeferredPrograms && frames < maxFrames) {
            lib.beginFrame(frameBudget)
            val compiled = lib.warmUpNext(warmupPerFrame)
            assertTrue("Expected 1..$warmupPerFrame compiles per frame, got $compiled", compiled in 1..warmupPerFrame)
            frames++
        }
        return frames
    }

    @Test
    fun `policy excludes shadows and POST_BLOOM on ES 2_0 across all tiers`() {
        for (tier in DeviceTier.entries) {
            for (shadowDetail in listOf(0, 1, 2)) {
                val policy = GlesShaderWarmupPolicy.resolve(
                    preferEs3 = false,
                    deviceTier = tier,
                    shadowDetail = shadowDetail,
                )
                assertFalse("Shadows must be ineligible on ES 2.0 ($tier, detail=$shadowDetail)", policy.shadowsEligible)
                assertFalse("POST_BLOOM must be ineligible on ES 2.0 ($tier, detail=$shadowDetail)", policy.postBloomEligible)
                val eligible = policy.selectDeferredWarmupPrograms()
                for (shadowId in shadowPrograms) {
                    assertFalse("$shadowId must be excluded on ES 2.0", shadowId in eligible)
                }
                assertFalse("POST_BLOOM must be excluded on ES 2.0", GlesShaderProgramId.POST_BLOOM in eligible)
                if (tier == DeviceTier.CONSTRAINED) {
                    assertFalse(GlesShaderProgramId.GOD_RAYS in eligible)
                    assertFalse(GlesShaderProgramId.WEATHER_PRECIP in eligible)
                    assertEquals(5, eligible.size)
                } else {
                    assertTrue(GlesShaderProgramId.GOD_RAYS in eligible)
                    assertTrue(GlesShaderProgramId.WEATHER_PRECIP in eligible)
                    assertEquals(7, eligible.size)
                }
            }
        }
    }

    @Test
    fun `policy excludes shadows when maxSunShadowCascades is zero even on ES 3_0`() {
        val noShadowTierPolicy = RenderTierPolicy.STANDARD.copy(maxSunShadowCascades = 0)
        val policy = GlesShaderWarmupPolicy(
            preferEs3 = true,
            tierPolicy = noShadowTierPolicy,
            shadowDetail = 2,
        )
        assertFalse(policy.shadowsEligible)
        val eligible = policy.selectDeferredWarmupPrograms()
        for (shadowId in shadowPrograms) {
            assertFalse("$shadowId must be excluded when maxSunShadowCascades <= 0", shadowId in eligible)
        }
        assertTrue(GlesShaderProgramId.POST_BLOOM in eligible)
        assertTrue(GlesShaderProgramId.GOD_RAYS in eligible)
        assertTrue(GlesShaderProgramId.WEATHER_PRECIP in eligible)
    }

    @Test
    fun `warmUpNext never compiles shadow or POST_BLOOM shaders when preferEs3 is false`() {
        val (lib, compiled) = createTrackingLibrary(
            preferEs3 = false,
            deviceTier = DeviceTier.STANDARD,
            shadowDetail = 2,
        )
        lib.compileCore()
        assertEquals(GlesShaderLibrary.CORE_PROGRAMS, compiled)

        val frames = drainWarmup(lib)
        assertFalse(lib.hasPendingDeferredPrograms)
        assertEquals(7, frames)

        val deferredCompiled = compiled.drop(GlesShaderLibrary.CORE_PROGRAMS.size)
        assertEquals(
            listOf(
                GlesShaderProgramId.WATER,
                GlesShaderProgramId.RIGGED_MESH,
                GlesShaderProgramId.HUD,
                GlesShaderProgramId.PARTICLE,
                GlesShaderProgramId.GOD_RAYS,
                GlesShaderProgramId.WEATHER_PRECIP,
                GlesShaderProgramId.AVATAR_SILHOUETTE,
            ),
            deferredCompiled,
        )
        for (excluded in shadowPrograms + GlesShaderProgramId.POST_BLOOM) {
            assertFalse("$excluded must never compile on ES 2.0", excluded in compiled)
            assertNull(lib.peek(excluded))
        }
    }

    @Test
    fun `warmUpNext never compiles optional post-FX or shadow shaders on CONSTRAINED with shadowDetail 0`() {
        val (lib, compiled) = createTrackingLibrary(
            preferEs3 = true,
            deviceTier = DeviceTier.CONSTRAINED,
            shadowDetail = 0,
        )
        lib.compileCore()

        val frames = drainWarmup(lib)
        assertFalse(lib.hasPendingDeferredPrograms)
        assertEquals(5, frames)

        val deferredCompiled = compiled.drop(GlesShaderLibrary.CORE_PROGRAMS.size)
        assertEquals(
            listOf(
                GlesShaderProgramId.WATER,
                GlesShaderProgramId.RIGGED_MESH,
                GlesShaderProgramId.HUD,
                GlesShaderProgramId.PARTICLE,
                GlesShaderProgramId.AVATAR_SILHOUETTE,
            ),
            deferredCompiled,
        )
        for (excluded in shadowPrograms + optionalPostPrograms) {
            assertFalse("$excluded must not compile on CONSTRAINED with shadowDetail 0", excluded in compiled)
            assertNull(lib.peek(excluded))
        }
        assertEquals(12, GlesShaderLibrary.DEFERRED_PROGRAMS.size)
    }

    @Test
    fun `visible world shaders compile on frames 1 and 2 without losing budget to disabled shadow shaders`() {
        val (lib, compiled) = createTrackingLibrary(
            preferEs3 = true,
            deviceTier = DeviceTier.CONSTRAINED,
            shadowDetail = 0,
        )
        lib.compileCore()

        // Frame 1: shadow lookup gated off; visible shaders WATER + RIGGED_MESH consume the 2-compile budget.
        lib.beginFrame(GlesShaderLibrary.DEFAULT_FRAME_COMPILE_BUDGET)
        val frame1Shadows = resolveGlesSunShadowPrograms(
            lib = lib,
            isEs3 = true,
            shadowDetail = 0,
            batterySaverEnabled = false,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertNull(frame1Shadows.depth)
        assertNotNull(lib[GlesShaderProgramId.WATER])
        assertNotNull(lib[GlesShaderProgramId.RIGGED_MESH])
        assertEquals(0, lib.warmUpNext(GlesShaderLibrary.DEFAULT_WARMUP_PER_FRAME))

        // Frame 2: HUD + PARTICLE compile cleanly without shadow shaders consuming budget.
        lib.beginFrame(GlesShaderLibrary.DEFAULT_FRAME_COMPILE_BUDGET)
        val frame2Shadows = resolveGlesSunShadowPrograms(
            lib = lib,
            isEs3 = true,
            shadowDetail = 0,
            batterySaverEnabled = false,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertNull(frame2Shadows.depth)
        assertNotNull(lib[GlesShaderProgramId.HUD])
        assertNotNull(lib[GlesShaderProgramId.PARTICLE])

        val deferredCompiled = compiled.drop(GlesShaderLibrary.CORE_PROGRAMS.size)
        assertEquals(visibleWorldDeferredPrograms, deferredCompiled)
    }

    @Test
    fun `changing shadowDetail from 0 to 1 on ES 3_0 makes shadow shaders pending again and compiles within budget`() {
        val (lib, compiled) = createTrackingLibrary(
            preferEs3 = true,
            deviceTier = DeviceTier.STANDARD,
            shadowDetail = 0,
        )
        lib.compileCore()
        drainWarmup(lib)
        assertFalse(lib.hasPendingDeferredPrograms)
        for (shadowId in shadowPrograms) {
            assertFalse("$shadowId should not compile while shadowDetail is 0", shadowId in compiled)
        }

        // Enable sun shadows at runtime without restarting the renderer.
        lib.updateWarmupPolicy(deviceTier = DeviceTier.STANDARD, shadowDetail = 1)
        assertTrue("Shadow shaders must become pending when shadowDetail changes 0 -> 1", lib.hasPendingDeferredPrograms)

        val beforeCount = compiled.size
        val frames = drainWarmup(
            lib = lib,
            frameBudget = GlesShaderLibrary.DEFAULT_FRAME_COMPILE_BUDGET,
            warmupPerFrame = GlesShaderLibrary.DEFAULT_WARMUP_PER_FRAME,
        )
        assertFalse(lib.hasPendingDeferredPrograms)
        assertEquals(4, frames)
        val newlyCompiled = compiled.drop(beforeCount)
        assertEquals(
            listOf(
                GlesShaderProgramId.SHADOW_DEPTH,
                GlesShaderProgramId.SHADOW_RIGGED,
                GlesShaderProgramId.SHADOW_DEPTH_MASKED,
                GlesShaderProgramId.SHADOW_RIGGED_MASKED,
            ),
            newlyCompiled,
        )
    }

    @Test
    fun `changing shadowDetail from 0 to 1 on ES 2_0 keeps shadow shaders ineligible`() {
        val (lib, compiled) = createTrackingLibrary(
            preferEs3 = false,
            deviceTier = DeviceTier.STANDARD,
            shadowDetail = 0,
        )
        lib.compileCore()
        drainWarmup(lib)
        assertFalse(lib.hasPendingDeferredPrograms)
        val countBefore = compiled.size

        lib.updateWarmupPolicy(deviceTier = DeviceTier.STANDARD, shadowDetail = 2)
        assertFalse(lib.hasPendingDeferredPrograms)
        lib.beginFrame(GlesShaderLibrary.DEFAULT_FRAME_COMPILE_BUDGET)
        assertEquals(0, lib.warmUpNext(GlesShaderLibrary.DEFAULT_WARMUP_PER_FRAME))
        assertEquals(countBefore, compiled.size)
    }

    @Test
    fun `upgrading deviceTier from CONSTRAINED to STANDARD on ES 3_0 warms optional post-FX shaders`() {
        val (lib, compiled) = createTrackingLibrary(
            preferEs3 = true,
            deviceTier = DeviceTier.CONSTRAINED,
            shadowDetail = 0,
        )
        lib.compileCore()
        drainWarmup(lib)
        assertFalse(lib.hasPendingDeferredPrograms)
        for (postId in optionalPostPrograms) {
            assertFalse("$postId must not compile on CONSTRAINED", postId in compiled)
        }

        lib.updateWarmupPolicy(deviceTier = DeviceTier.STANDARD, shadowDetail = 0)
        assertTrue(lib.hasPendingDeferredPrograms)
        val beforeCount = compiled.size
        val frames = drainWarmup(lib)
        assertFalse(lib.hasPendingDeferredPrograms)
        assertEquals(3, frames)
        assertEquals(
            listOf(
                GlesShaderProgramId.POST_BLOOM,
                GlesShaderProgramId.GOD_RAYS,
                GlesShaderProgramId.WEATHER_PRECIP,
            ),
            compiled.drop(beforeCount),
        )
    }

    @Test
    fun `resolveGlesSunShadowPrograms skips shadow shader lookups when shouldRenderGlesSunShadowMap is false`() {
        // ES 2.0
        run {
            val (lib, compiled) = createTrackingLibrary(preferEs3 = false, deviceTier = DeviceTier.STANDARD, shadowDetail = 2)
            lib.beginFrame(GlesShaderLibrary.DEFAULT_FRAME_COMPILE_BUDGET)
            val result = resolveGlesSunShadowPrograms(
                lib = lib,
                isEs3 = false,
                shadowDetail = 2,
                batterySaverEnabled = false,
                deviceTier = DeviceTier.STANDARD,
            )
            assertNull(result.depth)
            assertNull(result.riggedDepth)
            assertNull(result.maskedDepth)
            assertNull(result.maskedRiggedDepth)
            assertTrue("ES 2.0 must never compile shadow shaders", compiled.isEmpty())
        }

        // shadowDetail = 0 on ES 3.0
        run {
            val (lib, compiled) = createTrackingLibrary(preferEs3 = true, deviceTier = DeviceTier.CONSTRAINED, shadowDetail = 0)
            lib.beginFrame(GlesShaderLibrary.DEFAULT_FRAME_COMPILE_BUDGET)
            val result = resolveGlesSunShadowPrograms(
                lib = lib,
                isEs3 = true,
                shadowDetail = 0,
                batterySaverEnabled = false,
                deviceTier = DeviceTier.CONSTRAINED,
            )
            assertNull(result.depth)
            assertTrue("shadowDetail = 0 must never compile shadow shaders", compiled.isEmpty())
        }

        // Battery saver / GPU overloaded / governor cascade reduction >= 2
        run {
            val (lib, compiled) = createTrackingLibrary(preferEs3 = true, deviceTier = DeviceTier.STANDARD, shadowDetail = 2)
            lib.beginFrame(GlesShaderLibrary.DEFAULT_FRAME_COMPILE_BUDGET)
            assertNull(
                resolveGlesSunShadowPrograms(
                    lib = lib,
                    isEs3 = true,
                    shadowDetail = 2,
                    batterySaverEnabled = true,
                ).depth,
            )
            assertNull(
                resolveGlesSunShadowPrograms(
                    lib = lib,
                    isEs3 = true,
                    shadowDetail = 2,
                    batterySaverEnabled = false,
                    gpuOverloaded = true,
                ).depth,
            )
            assertNull(
                resolveGlesSunShadowPrograms(
                    lib = lib,
                    isEs3 = true,
                    shadowDetail = 2,
                    batterySaverEnabled = false,
                    sunCascadeReduction = 2,
                ).depth,
            )
            assertTrue("Disabled shadow gates must never compile shadow shaders", compiled.isEmpty())
        }

        // Enabled on ES 3.0 compiles up to frame budget (2 per frame)
        run {
            val (lib, compiled) = createTrackingLibrary(preferEs3 = true, deviceTier = DeviceTier.STANDARD, shadowDetail = 1)
            lib.beginFrame(GlesShaderLibrary.DEFAULT_FRAME_COMPILE_BUDGET)
            val frame1 = resolveGlesSunShadowPrograms(
                lib = lib,
                isEs3 = true,
                shadowDetail = 1,
                batterySaverEnabled = false,
                deviceTier = DeviceTier.STANDARD,
            )
            assertNotNull(frame1.depth)
            assertNotNull(frame1.riggedDepth)
            assertNull(frame1.maskedDepth)
            assertNull(frame1.maskedRiggedDepth)
            assertEquals(listOf(GlesShaderProgramId.SHADOW_DEPTH, GlesShaderProgramId.SHADOW_RIGGED), compiled)
        }
    }

    @Test
    fun `resolveGlesOffscreenPostProgram gates POST_BLOOM lookup behind isEs3, FBO health, and optional post`() {
        // ES 2.0 must never look up or compile POST_BLOOM even when bloom and optional post are true.
        run {
            val (lib, compiled) = createTrackingLibrary(preferEs3 = false, deviceTier = DeviceTier.STANDARD, shadowDetail = 0)
            lib.beginFrame(GlesShaderLibrary.DEFAULT_FRAME_COMPILE_BUDGET)
            val program = resolveGlesOffscreenPostProgram(
                lib = lib,
                isEs3 = false,
                fboBroken = false,
                bloomEnabled = true,
                gradeActive = true,
                allowOptionalPost = true,
            )
            assertNull(program)
            assertTrue("ES 2.0 must never compile POST_BLOOM", compiled.isEmpty())
        }

        // ES 3.0 with fboBroken or allowOptionalPost = false must not compile POST_BLOOM.
        run {
            val (lib, compiled) = createTrackingLibrary(preferEs3 = true, deviceTier = DeviceTier.CONSTRAINED, shadowDetail = 0)
            lib.beginFrame(GlesShaderLibrary.DEFAULT_FRAME_COMPILE_BUDGET)
            assertNull(
                resolveGlesOffscreenPostProgram(
                    lib = lib,
                    isEs3 = true,
                    fboBroken = true,
                    bloomEnabled = true,
                    gradeActive = false,
                    allowOptionalPost = true,
                ),
            )
            assertNull(
                resolveGlesOffscreenPostProgram(
                    lib = lib,
                    isEs3 = true,
                    fboBroken = false,
                    bloomEnabled = true,
                    gradeActive = false,
                    allowOptionalPost = false,
                ),
            )
            assertTrue(compiled.isEmpty())
        }

        // ES 3.0 with optional post enabled compiles POST_BLOOM on demand.
        run {
            val (lib, compiled) = createTrackingLibrary(preferEs3 = true, deviceTier = DeviceTier.STANDARD, shadowDetail = 0)
            lib.beginFrame(GlesShaderLibrary.DEFAULT_FRAME_COMPILE_BUDGET)
            val program = resolveGlesOffscreenPostProgram(
                lib = lib,
                isEs3 = true,
                fboBroken = false,
                bloomEnabled = true,
                gradeActive = false,
                allowOptionalPost = true,
            )
            assertNotNull(program)
            assertEquals(listOf(GlesShaderProgramId.POST_BLOOM), compiled)
        }
    }
}
