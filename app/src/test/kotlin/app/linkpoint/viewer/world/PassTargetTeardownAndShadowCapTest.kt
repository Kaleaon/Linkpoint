package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.GlesEnvironmentPasses
import app.linkpoint.viewer.world.gles.GlesPostBloomPass
import app.linkpoint.viewer.world.gles.GlesProgram
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import app.linkpoint.viewer.world.gles.GlesTextureCache
import app.linkpoint.viewer.world.gles.GlesUniformBuffers
import app.linkpoint.viewer.world.gles.resolveGlesSunShadowMapSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavioral unit tests for immediate offscreen render-pass target teardown and constrained
 * OpenGL ES shadow-map capping across [GlesPostBloomPass], [GlesEnvironmentPasses], and
 * [ProjectorShadowPingPong] / [DeferredTextureDestroyQueue].
 */
class PassTargetTeardownAndShadowCapTest {

    @Test
    fun glesPostBloomPassBeginScenePassDisabledDeletesAllFbosAndResetsDimensions() {
        val pass = GlesPostBloomPass(isEs3 = true)
        seedAllocatedPostFbos(pass, quadVbo = 99)

        val active = pass.beginScenePass(
            sceneWidth = 1080,
            sceneHeight = 1920,
            wantOffscreenScene = false,
            wantBloom = true,
            wantDofDepth = true,
        )

        assertFalse("beginScenePass must return false when offscreen scene is disabled", active)
        assertAllPostFbosReleased(pass)
        assertEquals("quadVbo must remain alive for lazy reallocation", 99, getIntField(pass, "quadVbo"))
    }

    @Test
    fun glesPostBloomPassBeginScenePassWithZeroQuadVboDeletesFbos() {
        val pass = GlesPostBloomPass(isEs3 = true)
        seedAllocatedPostFbos(pass, quadVbo = 0)

        val active = pass.beginScenePass(
            sceneWidth = 1080,
            sceneHeight = 1920,
            wantOffscreenScene = true,
            wantBloom = true,
            wantDofDepth = true,
        )

        assertFalse("beginScenePass must return false when quadVbo is 0", active)
        assertAllPostFbosReleased(pass)
    }

    @Test
    fun glesPostBloomPassReleaseTargetsDeletesAllFbosAndPreservesQuadVbo() {
        val pass = GlesPostBloomPass(isEs3 = true)
        seedAllocatedPostFbos(pass, quadVbo = 77)

        pass.releaseTargets()

        assertAllPostFbosReleased(pass)
        assertEquals("releaseTargets must preserve quadVbo for lazy reallocation", 77, getIntField(pass, "quadVbo"))
    }

    @Test
    fun glesEnvironmentPassesRenderSunShadowMapDisabledOrShedDeletesShadowResources() {
        withGlesEnvironmentPasses { env ->
            val ubo = GlesUniformBuffers()
            val lighting = Lighting()

            // Disabled via shadowDetail = 0
            seedAllocatedShadowTarget(env)
            env.renderSunShadowMap(
                depthProgram = null,
                riggedDepthProgram = null,
                uniformBuffers = ubo,
                uboReady = false,
                opaqueItems = emptyList(),
                lighting = lighting,
                focusPos = Vec3.ZERO,
                viewportWidth = 1920,
                viewportHeight = 1080,
                shadowDetail = 0,
                shadowResolutionScale = 1.0f,
                batterySaverEnabled = false,
                renderTerrain = false,
                deviceTier = DeviceTier.STANDARD,
            )
            assertShadowTargetReleased(env)

            // Shed via gpuOverloaded = true
            seedAllocatedShadowTarget(env)
            env.renderSunShadowMap(
                depthProgram = null,
                riggedDepthProgram = null,
                uniformBuffers = ubo,
                uboReady = false,
                opaqueItems = emptyList(),
                lighting = lighting,
                focusPos = Vec3.ZERO,
                viewportWidth = 1920,
                viewportHeight = 1080,
                shadowDetail = 2,
                shadowResolutionScale = 1.0f,
                batterySaverEnabled = false,
                renderTerrain = false,
                gpuOverloaded = true,
                deviceTier = DeviceTier.CONSTRAINED,
            )
            assertShadowTargetReleased(env)

            // Shed via sunCascadeReduction = 2
            seedAllocatedShadowTarget(env)
            env.renderSunShadowMap(
                depthProgram = null,
                riggedDepthProgram = null,
                uniformBuffers = ubo,
                uboReady = false,
                opaqueItems = emptyList(),
                lighting = lighting,
                focusPos = Vec3.ZERO,
                viewportWidth = 1920,
                viewportHeight = 1080,
                shadowDetail = 2,
                shadowResolutionScale = 1.0f,
                batterySaverEnabled = false,
                renderTerrain = false,
                sunCascadeReduction = 2,
                deviceTier = DeviceTier.STANDARD,
            )
            assertShadowTargetReleased(env)

            // Shed via batterySaverEnabled = true
            seedAllocatedShadowTarget(env)
            env.renderSunShadowMap(
                depthProgram = null,
                riggedDepthProgram = null,
                uniformBuffers = ubo,
                uboReady = false,
                opaqueItems = emptyList(),
                lighting = lighting,
                focusPos = Vec3.ZERO,
                viewportWidth = 1920,
                viewportHeight = 1080,
                shadowDetail = 2,
                shadowResolutionScale = 1.0f,
                batterySaverEnabled = true,
                renderTerrain = false,
                deviceTier = DeviceTier.STANDARD,
            )
            assertShadowTargetReleased(env)
        }
    }

    @Test
    fun glesEnvironmentPassesReleaseShadowTargetsDeletesShadowResources() {
        withGlesEnvironmentPasses { env ->
            seedAllocatedShadowTarget(env)

            env.releaseShadowTargets()

            assertShadowTargetReleased(env)
        }
    }

    @Test
    fun glesSunShadowTargetSizeCappedAt1024OnConstrainedTier() {
        val constrainedCap = RenderTierPolicy.forTier(DeviceTier.CONSTRAINED).maxShadowMapSize
        assertEquals(1024, constrainedCap)

        assertEquals(
            1024,
            resolveGlesSunShadowMapSize(
                viewportWidth = 2400,
                viewportHeight = 1080,
                shadowDetail = 3,
                shadowResolutionScale = 1.0f,
                deviceTier = DeviceTier.CONSTRAINED,
            ),
        )
        assertEquals(
            1024,
            resolveGlesSunShadowMapSize(
                viewportWidth = 3840,
                viewportHeight = 2160,
                shadowDetail = 3,
                shadowResolutionScale = 1.5f,
                deviceTier = DeviceTier.CONSTRAINED,
            ),
        )
        val smallConstrained = resolveGlesSunShadowMapSize(
            viewportWidth = 512,
            viewportHeight = 512,
            shadowDetail = 3,
            shadowResolutionScale = 0.5f,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertTrue(
            "Small viewport on CONSTRAINED must scale below 1024 (got $smallConstrained)",
            smallConstrained in 256 until 1024,
        )
        assertEquals(
            2048,
            resolveGlesSunShadowMapSize(
                viewportWidth = 2400,
                viewportHeight = 1080,
                shadowDetail = 3,
                shadowResolutionScale = 1.0f,
                deviceTier = DeviceTier.STANDARD,
            ),
        )
        assertEquals(
            2048,
            resolveGlesSunShadowMapSize(
                viewportWidth = 2400,
                viewportHeight = 1080,
                shadowDetail = 3,
                shadowResolutionScale = 1.0f,
                deviceTier = DeviceTier.HIGH_END,
            ),
        )
    }

    @Test
    fun glesSunShadowReusesCachedDepthOnStationaryFramesAndInvalidatesOnStateOrLifecycleChanges() {
        withGlesEnvironmentPasses { env ->
            val ubo = GlesUniformBuffers()
            val depthProgram = GlesProgram(
                id = GlesShaderProgramId.SHADOW_DEPTH,
                handle = 5,
                glslVersionLabel = "gles30",
                maxBones = 0,
            )
            val lighting = Lighting().apply {
                lightDir = floatArrayOf(0.25f, 0.35f, 0.90f)
            }
            seedAllocatedShadowTarget(env)
            val focus = Vec3(128f, 128f, 25f)

            fun runShadowPass(
                focusPos: Vec3 = focus,
                structuralVersion: Long = 10L,
                renderTerrain: Boolean = true,
                hasDynamicSceneMotion: Boolean = false,
                sunCascadeReduction: Int = 0,
                deviceTier: DeviceTier = DeviceTier.STANDARD,
            ) {
                env.renderSunShadowMap(
                    depthProgram = depthProgram,
                    riggedDepthProgram = null,
                    uniformBuffers = ubo,
                    uboReady = false,
                    opaqueItems = emptyList(),
                    lighting = lighting,
                    focusPos = focusPos,
                    viewportWidth = 1008,
                    viewportHeight = 1008,
                    shadowDetail = 2,
                    shadowResolutionScale = 1.0f,
                    batterySaverEnabled = false,
                    renderTerrain = renderTerrain,
                    sunCascadeReduction = sunCascadeReduction,
                    gpuOverloaded = false,
                    deviceTier = deviceTier,
                    structuralVersion = structuralVersion,
                    hasDynamicSceneMotion = hasDynamicSceneMotion,
                )
            }

            // First active frame always redraws.
            runShadowPass()
            assertTrue(env.shadowActiveThisFrame)
            assertTrue(env.shadowRedrawnThisFrame)

            // Stationary frame reuses cached shadow map without redrawing.
            runShadowPass()
            assertTrue(env.shadowActiveThisFrame)
            assertFalse(env.shadowRedrawnThisFrame)

            // Structural version change forces immediate redraw.
            runShadowPass(structuralVersion = 11L)
            assertTrue(env.shadowActiveThisFrame)
            assertTrue(env.shadowRedrawnThisFrame)

            // Stationary again -> reused.
            runShadowPass(structuralVersion = 11L)
            assertTrue(env.shadowActiveThisFrame)
            assertFalse(env.shadowRedrawnThisFrame)

            // Terrain visibility toggle forces immediate redraw.
            runShadowPass(structuralVersion = 11L, renderTerrain = false)
            assertTrue(env.shadowActiveThisFrame)
            assertTrue(env.shadowRedrawnThisFrame)

            // Light direction shift beyond epsilon forces immediate redraw.
            lighting.lightDir = floatArrayOf(0.40f, 0.35f, 0.85f)
            runShadowPass(structuralVersion = 11L, renderTerrain = false)
            assertTrue(env.shadowActiveThisFrame)
            assertTrue(env.shadowRedrawnThisFrame)

            // Snapped focus movement forces immediate redraw.
            runShadowPass(focusPos = Vec3(132f, 128f, 25f), structuralVersion = 11L, renderTerrain = false)
            assertTrue(env.shadowActiveThisFrame)
            assertTrue(env.shadowRedrawnThisFrame)

            // Constrained + BALANCED throttles dynamic motion (cadence = 3: skip 2 frames, redraw on 3rd).
            runShadowPass(
                focusPos = Vec3(132f, 128f, 25f),
                structuralVersion = 11L,
                renderTerrain = false,
                hasDynamicSceneMotion = true,
                sunCascadeReduction = 1,
                deviceTier = DeviceTier.CONSTRAINED,
            )
            assertTrue(env.shadowActiveThisFrame)
            assertFalse(env.shadowRedrawnThisFrame)

            runShadowPass(
                focusPos = Vec3(132f, 128f, 25f),
                structuralVersion = 11L,
                renderTerrain = false,
                hasDynamicSceneMotion = true,
                sunCascadeReduction = 1,
                deviceTier = DeviceTier.CONSTRAINED,
            )
            assertTrue(env.shadowActiveThisFrame)
            assertFalse(env.shadowRedrawnThisFrame)

            runShadowPass(
                focusPos = Vec3(132f, 128f, 25f),
                structuralVersion = 11L,
                renderTerrain = false,
                hasDynamicSceneMotion = true,
                sunCascadeReduction = 1,
                deviceTier = DeviceTier.CONSTRAINED,
            )
            assertTrue(env.shadowActiveThisFrame)
            assertTrue(env.shadowRedrawnThisFrame)

            // releaseShadowTargets invalidates cache so next active frame redraws immediately.
            env.releaseShadowTargets()
            assertShadowTargetReleased(env)
            assertFalse(getBooleanField(env, "shadowCacheValid"))
            seedAllocatedShadowTarget(env)
            runShadowPass(focusPos = Vec3(132f, 128f, 25f), structuralVersion = 11L, renderTerrain = false)
            assertTrue(env.shadowActiveThisFrame)
            assertTrue(env.shadowRedrawnThisFrame)

            // handleContextLost drops GL handles and invalidates cache.
            env.handleContextLost()
            assertShadowTargetReleased(env)
            assertFalse(getBooleanField(env, "shadowCacheValid"))
            seedAllocatedShadowTarget(env)
            runShadowPass(focusPos = Vec3(132f, 128f, 25f), structuralVersion = 11L, renderTerrain = false)
            assertTrue(env.shadowActiveThisFrame)
            assertTrue(env.shadowRedrawnThisFrame)
        }
    }

    @Test
    fun projectorShadowPingPongReleaseAndReallocateDefersTextureDestruction() {
        val pingPong = ProjectorShadowPingPong<String, String, String>()
        val destroyedTargets = mutableListOf<String>()
        val destroyedTextures = mutableListOf<String>()
        val deferredQueue = DeferredTextureDestroyQueue<String>(
            frameDelay = DeferredTextureDestroyQueue.DEFAULT_FRAME_DELAY,
            isAlive = { true },
            destroy = { destroyedTextures += it },
        )
        var depthCounter = 0
        var targetCounter = 0

        fun allocate(): Boolean = pingPong.ensureAllocated(
            createDepthTexture = { "depth_${depthCounter++}" },
            createFallbackColorTexture = { throw AssertionError("Color fallback unexpected") },
            buildDepthOnlyTarget = { depth -> "rt_${targetCounter++}_$depth" },
            buildColorDepthTarget = { _, _ -> throw AssertionError("Color+depth unexpected") },
            destroyDepthTexture = { destroyedTextures += it },
            destroyColorTexture = { destroyedTextures += it },
            destroyRenderTarget = { destroyedTargets += it },
        )

        assertTrue(allocate())
        val firstSlot = pingPong.acquireWriteSlot()
        pingPong.commitWriteSlot(firstSlot)
        val firstFront = pingPong.frontDepthTexture
        assertTrue(pingPong.isAllocated)
        assertEquals("depth_0", firstFront)

        // Simulate ProjectorShadowPass.releaseTargets() with FilamentTextureDestroyer.enqueue.
        pingPong.destroy(
            destroyRenderTarget = { destroyedTargets += it },
            destroyDepthTexture = { val _ = deferredQueue.enqueue(it) },
            destroyColorTexture = { val _ = deferredQueue.enqueue(it) },
        )
        assertFalse("isAllocated must be false after releaseTargets", pingPong.isAllocated)
        assertNull("frontDepthTexture must be null after releaseTargets", pingPong.frontDepthTexture)
        assertEquals(2, destroyedTargets.size)
        assertEquals("Both depth textures must await deferred frame retirement", 2, deferredQueue.pendingCount)
        assertTrue("Retired textures must not be destroyed before in-flight frames finish", destroyedTextures.isEmpty())

        // Re-enable before in-flight frames finish: fresh targets must allocate cleanly.
        assertTrue("Subsequent render must lazily reallocate targets", allocate())
        assertTrue(pingPong.isAllocated)
        val reallocatedSlot = pingPong.acquireWriteSlot()
        pingPong.commitWriteSlot(reallocatedSlot)
        assertNotEquals("Reallocated depth texture must be fresh", firstFront, pingPong.frontDepthTexture)
        assertEquals("depth_2", pingPong.frontDepthTexture)

        // Advance frames so retired textures destroy without touching newly allocated ones.
        repeat(DeferredTextureDestroyQueue.DEFAULT_FRAME_DELAY) {
            val _ = deferredQueue.onFrameCompleted()
        }
        assertEquals(0, deferredQueue.pendingCount)
        assertEquals(listOf("depth_0", "depth_1"), destroyedTextures)
    }

    @Test
    fun projectorShadowPingPongReleaseAndReallocateWithR8FallbackDefersAllTextures() {
        val pingPong = ProjectorShadowPingPong<String, String, String>()
        val destroyedTargets = mutableListOf<String>()
        val destroyedTextures = mutableListOf<String>()
        val deferredQueue = DeferredTextureDestroyQueue<String>(
            frameDelay = 2,
            isAlive = { true },
            destroy = { destroyedTextures += it },
        )
        var depthCounter = 0
        var colorCounter = 0
        var targetCounter = 0

        fun allocateWithFallback(): Boolean = pingPong.ensureAllocated(
            createDepthTexture = { "depth_${depthCounter++}" },
            createFallbackColorTexture = { "r8_${colorCounter++}" },
            buildDepthOnlyTarget = { throw IllegalStateException("Depth-only rejected") },
            buildColorDepthTarget = { color, depth -> "rt_${targetCounter++}_${color}_$depth" },
            destroyDepthTexture = { destroyedTextures += it },
            destroyColorTexture = { destroyedTextures += it },
            destroyRenderTarget = { destroyedTargets += it },
        )

        assertTrue(allocateWithFallback())
        val slot = pingPong.acquireWriteSlot()
        pingPong.commitWriteSlot(slot)
        assertTrue(pingPong.usesColorFallback)

        pingPong.destroy(
            destroyRenderTarget = { destroyedTargets += it },
            destroyDepthTexture = { val _ = deferredQueue.enqueue(it) },
            destroyColorTexture = { val _ = deferredQueue.enqueue(it) },
        )
        assertFalse(pingPong.isAllocated)
        assertNull(pingPong.frontDepthTexture)
        assertNull(pingPong.fallbackColorTexture)
        assertEquals(2, destroyedTargets.size)
        assertEquals("Two depth textures + one shared R8 fallback must be queued", 3, deferredQueue.pendingCount)

        // Flush on stopped-handler aggressive trim releases all queued textures immediately.
        val flushed = deferredQueue.flushAll()
        assertEquals(3, flushed)
        assertEquals(listOf("depth_0", "depth_1", "r8_0"), destroyedTextures)

        // Reallocate cleanly on resume.
        assertTrue(allocateWithFallback())
        assertTrue(pingPong.isAllocated)
        assertEquals("r8_1", pingPong.fallbackColorTexture)
    }

    @Test
    fun aggressiveOffscreenPassTeardownUnbindsSamplersAndIblBeforeRetiringTargets() {
        val events = mutableListOf<String>()
        val destroyed = mutableListOf<String>()
        val deferredQueue = DeferredTextureDestroyQueue<String>(
            frameDelay = DeferredTextureDestroyQueue.DEFAULT_FRAME_DELAY,
            isAlive = { true },
            destroy = { destroyed += it },
        )

        var refractionBound = true
        var monoRefractionAllocated = true
        var stereoLeftAllocated = true
        var stereoRightAllocated = true

        var planarMirrorBound = true
        var planarMirrorTargetValid = true
        var planarMirrorWasActive = true
        var planarMirrorLastLocalId: Long? = 42L
        var planarMirrorLastMatrix: FloatArray? = FloatArray(16) { 1f }
        var planarMirrorFramesSinceRedraw = 3
        var planarMirrorAllocated = true

        var activeLocalProbeTexture: String? = "probe_cached_0"
        var localProbeTargetsAllocated = true

        runAggressiveOffscreenPassTeardown(
            unbindAndReleaseProjectorShadow = {
                events += "unbind_projector"
                val _ = deferredQueue.enqueue("projector_depth_0")
                events += "release_projector"
            },
            unbindAndReleaseRefraction = {
                refractionBound = false
                events += "unbind_refraction"
                if (monoRefractionAllocated) {
                    monoRefractionAllocated = false
                    val _ = deferredQueue.enqueue("refraction_mono_color")
                    val _ = deferredQueue.enqueue("refraction_mono_depth")
                }
                if (stereoLeftAllocated) {
                    stereoLeftAllocated = false
                    val _ = deferredQueue.enqueue("refraction_left_color")
                    val _ = deferredQueue.enqueue("refraction_left_depth")
                }
                if (stereoRightAllocated) {
                    stereoRightAllocated = false
                    val _ = deferredQueue.enqueue("refraction_right_color")
                    val _ = deferredQueue.enqueue("refraction_right_depth")
                }
                events += "release_refraction"
            },
            unbindPlanarMirror = {
                planarMirrorBound = false
                planarMirrorTargetValid = false
                planarMirrorWasActive = false
                planarMirrorLastLocalId = null
                planarMirrorLastMatrix = null
                planarMirrorFramesSinceRedraw = 0
                events += "unbind_planar_mirror"
            },
            releasePlanarMirrorTarget = {
                assertFalse("Planar mirror must be unbound before releaseTarget()", planarMirrorBound)
                planarMirrorAllocated = false
                val _ = deferredQueue.enqueue("mirror_color")
                val _ = deferredQueue.enqueue("mirror_depth")
                events += "release_planar_mirror"
            },
            hasActiveLocalProbe = activeLocalProbeTexture != null,
            restoreOutdoorReflections = {
                activeLocalProbeTexture = null
                events += "restore_outdoor_ibl"
            },
            hasAllocatedLocalProbeTargets = localProbeTargetsAllocated,
            releaseLocalProbeTargets = {
                assertNull("Active local probe must be cleared before releaseTargets()", activeLocalProbeTexture)
                localProbeTargetsAllocated = false
                LocalProbeTextureLifecycle.releaseTargets(
                    staging = "probe_staging",
                    depth = "probe_depth",
                    cached = listOf("probe_cached_0", "probe_cached_1"),
                    retire = { val _ = deferredQueue.enqueue(it) },
                )
                events += "release_local_probe"
            },
        )

        assertFalse(refractionBound)
        assertFalse(monoRefractionAllocated)
        assertFalse(stereoLeftAllocated)
        assertFalse(stereoRightAllocated)
        assertFalse(planarMirrorBound)
        assertFalse(planarMirrorTargetValid)
        assertFalse(planarMirrorWasActive)
        assertNull(planarMirrorLastLocalId)
        assertNull(planarMirrorLastMatrix)
        assertEquals(0, planarMirrorFramesSinceRedraw)
        assertFalse(planarMirrorAllocated)
        assertNull(activeLocalProbeTexture)
        assertFalse(localProbeTargetsAllocated)

        assertEquals(
            listOf(
                "unbind_projector",
                "release_projector",
                "unbind_refraction",
                "release_refraction",
                "unbind_planar_mirror",
                "release_planar_mirror",
                "restore_outdoor_ibl",
                "release_local_probe",
            ),
            events,
        )
        assertEquals(
            "All offscreen targets must be queued for safe retirement",
            13,
            deferredQueue.pendingCount,
        )
        assertTrue("Foreground trim must defer native destruction until in-flight frames complete", destroyed.isEmpty())

        // Background stopped-handler path flushes immediately after engine.flushAndWait().
        assertEquals(13, deferredQueue.flushAll())
        assertEquals(0, deferredQueue.pendingCount)
        assertEquals(13, destroyed.size)
    }

    @Test
    fun aggressiveOffscreenPassTeardownSkipsIblRestoreAndProbeReleaseWhenUnallocated() {
        val events = mutableListOf<String>()

        runAggressiveOffscreenPassTeardown(
            unbindAndReleaseProjectorShadow = { events += "projector" },
            unbindAndReleaseRefraction = { events += "refraction" },
            unbindPlanarMirror = { events += "unbind_mirror" },
            releasePlanarMirrorTarget = { events += "release_mirror" },
            hasActiveLocalProbe = false,
            restoreOutdoorReflections = { events += "restore_ibl" },
            hasAllocatedLocalProbeTargets = false,
            releaseLocalProbeTargets = { events += "release_probe" },
        )

        assertEquals(
            listOf("projector", "refraction", "unbind_mirror", "release_mirror"),
            events,
        )
    }

    @Test
    fun detachLocalProbeBeforeReleaseDestroysIndirectLightBeforeTargetRetirementWhenDynamicSkyIblDisabled() {
        val events = mutableListOf<String>()
        val destroyed = mutableListOf<String>()
        val deferredQueue = DeferredTextureDestroyQueue<String>(
            frameDelay = DeferredTextureDestroyQueue.DEFAULT_FRAME_DELAY,
            isAlive = { true },
            destroy = { destroyed += it },
        )

        var activeLocalProbeTexture: String? = "probe_cached_0"
        var activeLocalProbeSh: FloatArray? = FloatArray(27) { 0.1f }
        var iblInstalled = true

        detachLocalProbeBeforeRelease(
            hasActiveLocalProbe = activeLocalProbeTexture != null || activeLocalProbeSh != null,
            dynamicSkyIbl = false,
            iblInstalled = iblInstalled,
            clearActiveLocalProbe = {
                activeLocalProbeTexture = null
                activeLocalProbeSh = null
                events += "clear_local_probe"
            },
            restoreOutdoorReflections = {
                events += "restore_outdoor_ibl"
            },
            destroyIndirectLight = {
                iblInstalled = false
                events += "destroy_ibl"
            },
        )
        assertFalse("IndirectLight must be destroyed before retiring probe cubemaps", iblInstalled)
        LocalProbeTextureLifecycle.releaseTargets(
            staging = "probe_staging",
            depth = "probe_depth",
            cached = listOf("probe_cached_0", "probe_cached_1"),
            retire = { tex ->
                assertFalse("IndirectLight must already be detached when retiring $tex", iblInstalled)
                val _ = deferredQueue.enqueue(tex)
            },
        )
        events += "release_local_probe"

        assertNull(activeLocalProbeTexture)
        assertNull(activeLocalProbeSh)
        assertEquals(
            listOf("clear_local_probe", "destroy_ibl", "release_local_probe"),
            events,
        )
        assertEquals(4, deferredQueue.pendingCount)
        assertEquals(4, deferredQueue.flushAll())
        assertEquals(
            listOf("probe_staging", "probe_depth", "probe_cached_0", "probe_cached_1"),
            destroyed,
        )

        // Even if activeLocalProbeTexture/Sh were already null, dynamicSkyIbl == false with an
        // installed IndirectLight must still destroy IBL before retiring cached targets.
        events.clear()
        iblInstalled = true
        detachLocalProbeBeforeRelease(
            hasActiveLocalProbe = false,
            dynamicSkyIbl = false,
            iblInstalled = iblInstalled,
            clearActiveLocalProbe = { events += "clear_local_probe" },
            restoreOutdoorReflections = { events += "restore_outdoor_ibl" },
            destroyIndirectLight = {
                iblInstalled = false
                events += "destroy_ibl"
            },
        )
        assertFalse(iblInstalled)
        assertEquals(listOf("destroy_ibl"), events)
    }

    @Test
    fun aggressiveOffscreenPassTeardownDetachesActiveLocalProbeShOnlyAndHandlesDisabledDynamicSkyIbl() {
        val events = mutableListOf<String>()
        val destroyed = mutableListOf<String>()
        val deferredQueue = DeferredTextureDestroyQueue<String>(
            frameDelay = DeferredTextureDestroyQueue.DEFAULT_FRAME_DELAY,
            isAlive = { true },
            destroy = { destroyed += it },
        )

        val iblState = IndirectLightState<String>()
        val ambient = floatArrayOf(0.5f, 0.5f, 0.5f)
        val outdoorSh = FloatArray(27) { if (it < 3) 0.2f else 0f }
        val indoorSh = FloatArray(27) { if (it < 3) 0.5f else 0.02f }
        val init = iblState.planEnvironmentUpdate(
            sh = outdoorSh,
            ambient = ambient,
            reflections = "skyCube",
            probeScale = 1.0,
            localProbeAmbiance = 1.0f,
        ) as IndirectLightState.UpdateDecision.Rebuild
        iblState.onLightBuilt(init.shFingerprint, init.reflections, init.intensity)
        val enter = iblState.planReflectionsUpdate("skyCube", shOverride = indoorSh) as IndirectLightState.UpdateDecision.Rebuild
        iblState.onLightBuilt(enter.shFingerprint, enter.reflections, enter.intensity)
        assertTrue(iblState.isUsingLocalProbeSh)

        var activeLocalProbeTexture: String? = null
        var activeLocalProbeSh: FloatArray? = indoorSh
        var dynamicSkyIbl = true
        var iblInstalled = true

        fun runTrimTeardown(
            staging: String,
            depth: String,
            cached: String,
            verifyBeforeRelease: () -> Unit,
        ) {
            runAggressiveOffscreenPassTeardown(
                unbindAndReleaseProjectorShadow = { events += "projector" },
                unbindAndReleaseRefraction = { events += "refraction" },
                unbindPlanarMirror = { events += "unbind_mirror" },
                releasePlanarMirrorTarget = { events += "release_mirror" },
                hasActiveLocalProbe = activeLocalProbeTexture != null || activeLocalProbeSh != null || (!dynamicSkyIbl && iblInstalled),
                restoreOutdoorReflections = {
                    detachLocalProbeBeforeRelease(
                        hasActiveLocalProbe = activeLocalProbeTexture != null || activeLocalProbeSh != null,
                        dynamicSkyIbl = dynamicSkyIbl,
                        iblInstalled = iblInstalled,
                        clearActiveLocalProbe = {
                            activeLocalProbeTexture = null
                            activeLocalProbeSh = null
                            events += "clear_local_probe"
                        },
                        restoreOutdoorReflections = {
                            val decision = iblState.planReflectionsUpdate("skyCube", shOverride = null)
                            assertTrue(decision is IndirectLightState.UpdateDecision.Rebuild)
                            val rebuild = decision as IndirectLightState.UpdateDecision.Rebuild
                            iblState.onLightBuilt(rebuild.shFingerprint, rebuild.reflections, rebuild.intensity)
                            events += "restore_outdoor_ibl"
                        },
                        destroyIndirectLight = {
                            iblInstalled = false
                            iblState.reset()
                            events += "destroy_ibl"
                        },
                    )
                },
                hasAllocatedLocalProbeTargets = true,
                releaseLocalProbeTargets = {
                    verifyBeforeRelease()
                    LocalProbeTextureLifecycle.releaseTargets(
                        staging = staging,
                        depth = depth,
                        cached = listOf(cached),
                        retire = { val _ = deferredQueue.enqueue(it) },
                    )
                    events += "release_local_probe"
                },
            )
        }

        // Case 1: Only activeLocalProbeSh is non-null while dynamicSkyIbl == true.
        runTrimTeardown(
            staging = "probe_staging",
            depth = "probe_depth",
            cached = "probe_cached_0",
            verifyBeforeRelease = {
                assertNull("activeLocalProbeSh must be cleared before releaseTargets()", activeLocalProbeSh)
                assertFalse("IndirectLightState must clear localProbeSh before releaseTargets()", iblState.isUsingLocalProbeSh)
            },
        )

        assertNull(activeLocalProbeSh)
        assertFalse(iblState.isUsingLocalProbeSh)
        assertTrue(iblInstalled)
        assertEquals(
            listOf(
                "projector",
                "refraction",
                "unbind_mirror",
                "release_mirror",
                "clear_local_probe",
                "restore_outdoor_ibl",
                "release_local_probe",
            ),
            events,
        )

        // Case 2: Stopped aggressive trim with dynamicSkyIbl == false destroys IBL before flushAll().
        events.clear()
        val _ = deferredQueue.flushAll()
        destroyed.clear()
        activeLocalProbeTexture = "probe_cached_1"
        activeLocalProbeSh = indoorSh
        dynamicSkyIbl = false
        iblInstalled = true

        runTrimTeardown(
            staging = "probe_staging_2",
            depth = "probe_depth_2",
            cached = "probe_cached_1",
            verifyBeforeRelease = {
                assertFalse("IndirectLight must be destroyed before retiring targets", iblInstalled)
            },
        )

        assertNull(activeLocalProbeTexture)
        assertNull(activeLocalProbeSh)
        assertFalse(iblInstalled)
        assertEquals(
            listOf(
                "projector",
                "refraction",
                "unbind_mirror",
                "release_mirror",
                "clear_local_probe",
                "destroy_ibl",
                "release_local_probe",
            ),
            events,
        )
        assertEquals(3, deferredQueue.flushAll())
        assertEquals(listOf("probe_staging_2", "probe_depth_2", "probe_cached_1"), destroyed)
    }

    private fun seedAllocatedPostFbos(pass: GlesPostBloomPass, quadVbo: Int) {
        setIntField(pass, "quadVbo", quadVbo)
        setIntField(pass, "sceneFbo", 10)
        setIntField(pass, "sceneColorTex", 11)
        setIntField(pass, "sceneDepthRb", 12)
        setIntField(pass, "sceneDepthTex", 13)
        setIntField(pass, "bloomFboA", 14)
        setIntField(pass, "bloomTexA", 15)
        setIntField(pass, "bloomFboB", 16)
        setIntField(pass, "bloomTexB", 17)
        setIntField(pass, "dofFboA", 18)
        setIntField(pass, "dofTexA", 19)
        setIntField(pass, "dofFboB", 20)
        setIntField(pass, "dofTexB", 21)
        setIntField(pass, "fboWidth", 1080)
        setIntField(pass, "fboHeight", 1920)
        setBooleanField(pass, "bloomFbosAllocated", true)
        setBooleanField(pass, "depthTexAllocated", true)
        setBooleanField(pass, "allocatedHdrRequested", true)
        setBooleanField(pass, "activeOffscreen", true)
    }

    private fun assertAllPostFbosReleased(pass: GlesPostBloomPass) {
        for (name in listOf(
            "sceneFbo",
            "sceneColorTex",
            "sceneDepthRb",
            "sceneDepthTex",
            "bloomFboA",
            "bloomTexA",
            "bloomFboB",
            "bloomTexB",
            "dofFboA",
            "dofTexA",
            "dofFboB",
            "dofTexB",
            "fboWidth",
            "fboHeight",
        )) {
            assertEquals("Expected $name == 0 after teardown", 0, getIntField(pass, name))
        }
        assertFalse(pass.isOffscreenActive)
        assertFalse(pass.isBloomFbosAllocated)
        assertFalse(pass.isDepthTexReady)
        assertFalse(getBooleanField(pass, "depthTexAllocated"))
        assertFalse(getBooleanField(pass, "allocatedHdrRequested"))
    }

    private fun seedAllocatedShadowTarget(env: GlesEnvironmentPasses) {
        setIntField(env, "shadowFbo", 31)
        setIntField(env, "shadowDepthTex", 32)
        setIntField(env, "shadowSize", 1024)
        setBooleanField(env, "shadowActiveThisFrame", true)
    }

    private fun assertShadowTargetReleased(env: GlesEnvironmentPasses) {
        assertEquals(0, getIntField(env, "shadowFbo"))
        assertEquals(0, getIntField(env, "shadowDepthTex"))
        assertEquals(0, env.shadowMapTexId)
        assertEquals(0, env.shadowMapSize)
        assertFalse(env.shadowActiveThisFrame)
    }

    private fun withGlesEnvironmentPasses(block: (GlesEnvironmentPasses) -> Unit) {
        val stubHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val fetcher = TextureFetcher(stubHttp, scope, { null })
        val cache = GlesTextureCache(fetcher = fetcher, isEs3 = true)
        try {
            block(GlesEnvironmentPasses(cache, isEs3 = true))
        } finally {
            cache.destroy()
            scope.cancel()
        }
    }

    private fun setIntField(target: Any, name: String, value: Int) {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        f.setInt(target, value)
    }

    private fun getIntField(target: Any, name: String): Int {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        return f.getInt(target)
    }

    private fun setBooleanField(target: Any, name: String, value: Boolean) {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        f.setBoolean(target, value)
    }

    private fun getBooleanField(target: Any, name: String): Boolean {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        return f.getBoolean(target)
    }
}
