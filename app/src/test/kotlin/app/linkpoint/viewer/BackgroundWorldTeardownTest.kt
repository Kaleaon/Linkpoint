package app.linkpoint.viewer

import android.content.ComponentCallbacks2
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceHardwareProfile
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierThresholds
import app.linkpoint.core.image.TextureData
import app.linkpoint.viewer.ui.shouldMountWorldViewport
import app.linkpoint.viewer.world.RenderMemoryTrimmable
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ConstrainedTestLinkpointApp : LinkpointApp() {
    override fun probeDeviceHardwareProfile(): DeviceHardwareProfile = DeviceHardwareProfile(
        isLowRamDevice = true,
        totalRamBytes = 3L * DeviceTierThresholds.BYTES_PER_GIB,
        memoryClassMb = 128,
        largeMemoryClassMb = 192,
        maxHeapBytes = 192L * DeviceTierThresholds.BYTES_PER_MIB,
    )

    override fun initNativeGraphics() {
        // Native Android .so libraries are not loaded on the host JVM.
    }
}

class HighEndTestLinkpointApp : LinkpointApp() {
    override fun probeDeviceHardwareProfile(): DeviceHardwareProfile = DeviceHardwareProfile(
        isLowRamDevice = false,
        totalRamBytes = 12L * DeviceTierThresholds.BYTES_PER_GIB,
        memoryClassMb = 512,
        largeMemoryClassMb = 1024,
        maxHeapBytes = 1024L * DeviceTierThresholds.BYTES_PER_MIB,
    )

    override fun initNativeGraphics() {
        // Native Android .so libraries are not loaded on the host JVM.
    }
}

private class RecordingTrimmableEngine : RenderMemoryTrimmable {
    val tiers = CopyOnWriteArrayList<MemoryTrimTier>()
    val aggressiveLatch = CountDownLatch(1)

    override fun trimMemory(tier: MemoryTrimTier) {
        tiers.add(tier)
        if (tier.isAggressive) {
            aggressiveLatch.countDown()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ConstrainedTestLinkpointApp::class)
class BackgroundWorldTeardownConstrainedTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun shouldMountWorldViewportHandlesForegroundBackgroundGraceAndPipStates() {
        // Foreground World tab stays mounted.
        assertTrue(
            shouldMountWorldViewport(
                isWorldDestination = true,
                worldVisited = true,
                keepWorldInBackground = false,
                appInForeground = true,
                backgroundWorldTeardownActive = false,
            ),
        )

        // Backgrounded World tab before grace timer expires stays mounted for fast return.
        assertTrue(
            shouldMountWorldViewport(
                isWorldDestination = true,
                worldVisited = true,
                keepWorldInBackground = false,
                appInForeground = false,
                backgroundWorldTeardownActive = false,
            ),
        )

        // Backgrounded World tab after grace timer expires unmounts the 3D viewport.
        assertFalse(
            shouldMountWorldViewport(
                isWorldDestination = true,
                worldVisited = true,
                keepWorldInBackground = false,
                appInForeground = false,
                backgroundWorldTeardownActive = true,
            ),
        )

        // Explicit keepWorldInBackground=true opt-in keeps viewport mounted in background.
        assertTrue(
            shouldMountWorldViewport(
                isWorldDestination = true,
                worldVisited = true,
                keepWorldInBackground = true,
                appInForeground = false,
                backgroundWorldTeardownActive = true,
            ),
        )

        // Returning to foreground remounts World tab automatically.
        assertTrue(
            shouldMountWorldViewport(
                isWorldDestination = true,
                worldVisited = true,
                keepWorldInBackground = false,
                appInForeground = true,
                backgroundWorldTeardownActive = false,
            ),
        )

        // Non-World tab respects keepWorldInBackground && worldVisited.
        assertFalse(
            shouldMountWorldViewport(
                isWorldDestination = false,
                worldVisited = true,
                keepWorldInBackground = false,
                appInForeground = true,
                backgroundWorldTeardownActive = false,
            ),
        )
        assertTrue(
            shouldMountWorldViewport(
                isWorldDestination = false,
                worldVisited = true,
                keepWorldInBackground = true,
                appInForeground = true,
                backgroundWorldTeardownActive = false,
            ),
        )
    }

    @Test
    fun constrainedDeviceEscalatesUiHiddenTrimToAggressive() {
        val app = ApplicationProvider.getApplicationContext<ConstrainedTestLinkpointApp>()
        assertEquals(DeviceTier.CONSTRAINED, app.deviceTier)
        assertEquals(DeviceTier.CONSTRAINED, app.host.deviceTier)
        assertFalse(app.host.keepWorldSceneInBackground.value)

        val engine = RecordingTrimmableEngine()
        app.host.registerActiveRenderEngine(engine)
        try {
            app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertEquals(listOf(MemoryTrimTier.AGGRESSIVE), engine.tiers)
        } finally {
            app.host.unregisterActiveRenderEngine(engine)
        }
    }

    @Test
    fun constrainedBackgroundGraceExpiryTriggersTeardownAndAggressiveTrimWhilePreservingDiskCache() {
        val app = ApplicationProvider.getApplicationContext<ConstrainedTestLinkpointApp>()
        val host = app.host
        host.backgroundWorldTeardownGraceMs = 40L
        host.setKeepWorldSceneInBackground(false)
        host.setWorldTabActive(true)

        val engine = RecordingTrimmableEngine()
        host.registerActiveRenderEngine(engine)

        // Seed shared render pool and verify disk cache entry survives aggressive background trim.
        val sampleTex = TextureData(
            width = 8,
            height = 8,
            hasAlpha = false,
            levels = listOf(ByteArray(8 * 8 * 4) { 0x22 }),
        )
        host.sharedRenderPool.putTexture(UUID.randomUUID(), sampleTex)
        val diskProbeKey = "teardown_disk_probe_${UUID.randomUUID()}"
        val diskProbeBytes = byteArrayOf(1, 2, 3, 4)
        host.caches.textures.put(diskProbeKey, diskProbeBytes)

        try {
            host.onActivityStarted()
            assertTrue(host.appInForeground.value)
            assertFalse(host.backgroundWorldTeardownActive.value)
            val signalBefore = host.releaseParkedWorldSignal.value

            host.onActivityStopped()
            assertFalse(host.appInForeground.value)

            assertTrue(
                "Aggressive trim should fire after grace timer expires on CONSTRAINED device",
                engine.aggressiveLatch.await(2, TimeUnit.SECONDS),
            )
            assertTrue(host.backgroundWorldTeardownActive.value)
            assertEquals(listOf(MemoryTrimTier.AGGRESSIVE), engine.tiers)
            assertEquals(0, host.sharedRenderPool.textureCount)
            assertTrue(host.releaseParkedWorldSignal.value > signalBefore)
            assertTrue(
                "Disk cache must remain intact after aggressive trim",
                host.caches.textures.get(diskProbeKey)?.contentEquals(diskProbeBytes) == true,
            )

            // Returning to foreground clears teardown state so WorldScreen remounts.
            host.onActivityStarted()
            assertTrue(host.appInForeground.value)
            assertFalse(host.backgroundWorldTeardownActive.value)
        } finally {
            host.unregisterActiveRenderEngine(engine)
            host.setWorldTabActive(false)
            if (host.appInForeground.value) {
                host.onActivityStopped()
            }
            host.backgroundWorldTeardownGraceMs = ViewerHost.DEFAULT_BACKGROUND_WORLD_TEARDOWN_GRACE_MS
        }
    }

    @Test
    fun returningBeforeGraceTimerExpiresCancelsTeardownAndAggressiveTrim() {
        val app = ApplicationProvider.getApplicationContext<ConstrainedTestLinkpointApp>()
        val host = app.host
        host.backgroundWorldTeardownGraceMs = 400L
        host.setKeepWorldSceneInBackground(false)
        host.setWorldTabActive(true)

        val engine = RecordingTrimmableEngine()
        host.registerActiveRenderEngine(engine)
        try {
            host.onActivityStarted()
            host.onActivityStopped()
            assertFalse(host.appInForeground.value)
            assertFalse(host.backgroundWorldTeardownActive.value)

            // Return immediately before the 400ms grace period elapses.
            host.onActivityStarted()
            assertTrue(host.appInForeground.value)

            assertFalse(
                "Early foreground return must cancel pending aggressive trim",
                engine.aggressiveLatch.await(600, TimeUnit.MILLISECONDS),
            )
            assertFalse(host.backgroundWorldTeardownActive.value)
            assertTrue(engine.tiers.isEmpty())
        } finally {
            host.unregisterActiveRenderEngine(engine)
            host.setWorldTabActive(false)
            if (host.appInForeground.value) {
                host.onActivityStopped()
            }
            host.backgroundWorldTeardownGraceMs = ViewerHost.DEFAULT_BACKGROUND_WORLD_TEARDOWN_GRACE_MS
        }
    }

    @Test
    fun pictureInPictureFromWorldTabPreventsBackgroundTeardownAndAggressiveTrim() {
        val app = ApplicationProvider.getApplicationContext<ConstrainedTestLinkpointApp>()
        val host = app.host
        host.backgroundWorldTeardownGraceMs = 30L
        host.setKeepWorldSceneInBackground(false)
        host.setWorldTabActive(true)

        val engine = RecordingTrimmableEngine()
        host.registerActiveRenderEngine(engine)
        try {
            host.onActivityStarted()
            host.setPictureInPictureMode(true)
            host.onActivityStopped()

            // PiP keeps appInForeground true, so teardown and aggressive trim must not run.
            assertTrue(host.appInForeground.value)
            assertFalse(
                "PiP must never trigger aggressive background trim",
                engine.aggressiveLatch.await(200, TimeUnit.MILLISECONDS),
            )
            assertFalse(host.backgroundWorldTeardownActive.value)
            assertTrue(engine.tiers.isEmpty())
        } finally {
            host.setPictureInPictureMode(false)
            host.unregisterActiveRenderEngine(engine)
            host.setWorldTabActive(false)
            host.backgroundWorldTeardownGraceMs = ViewerHost.DEFAULT_BACKGROUND_WORLD_TEARDOWN_GRACE_MS
        }
    }

    @Test
    fun keepWorldSceneInBackgroundOptInPreventsBackgroundTeardown() {
        val app = ApplicationProvider.getApplicationContext<ConstrainedTestLinkpointApp>()
        val host = app.host
        host.backgroundWorldTeardownGraceMs = 30L
        host.setKeepWorldSceneInBackground(true)
        host.setWorldTabActive(true)

        val engine = RecordingTrimmableEngine()
        host.registerActiveRenderEngine(engine)
        try {
            host.onActivityStarted()
            host.onActivityStopped()
            assertFalse(host.appInForeground.value)

            assertFalse(
                "keepWorldSceneInBackground=true must prevent aggressive background trim",
                engine.aggressiveLatch.await(200, TimeUnit.MILLISECONDS),
            )
            assertFalse(host.backgroundWorldTeardownActive.value)
            assertTrue(engine.tiers.isEmpty())
        } finally {
            host.setKeepWorldSceneInBackground(false)
            host.unregisterActiveRenderEngine(engine)
            host.setWorldTabActive(false)
            host.backgroundWorldTeardownGraceMs = ViewerHost.DEFAULT_BACKGROUND_WORLD_TEARDOWN_GRACE_MS
        }
    }

    @Test
    fun composeViewportDisposesOnBackgroundTeardownAndRemountsOnForegroundReturn() {
        val appInForeground = MutableStateFlow(true)
        val teardownActive = MutableStateFlow(false)
        val mountCount = AtomicInteger(0)
        val destroyCount = AtomicInteger(0)

        composeRule.setContent {
            val fg by appInForeground.collectAsState()
            val tornDown by teardownActive.collectAsState()
            val shouldMount = shouldMountWorldViewport(
                isWorldDestination = true,
                worldVisited = true,
                keepWorldInBackground = false,
                appInForeground = fg,
                backgroundWorldTeardownActive = tornDown,
            )
            if (shouldMount) {
                DisposableEffect(Unit) {
                    mountCount.incrementAndGet()
                    onDispose {
                        destroyCount.incrementAndGet()
                    }
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(1, mountCount.get())
        assertEquals(0, destroyCount.get())

        // Backgrounded before grace timer expires: viewport remains mounted.
        appInForeground.value = false
        composeRule.waitForIdle()
        assertEquals(1, mountCount.get())
        assertEquals(0, destroyCount.get())

        // Grace timer expires: viewport unmounts and DisposableEffect calls destroy().
        teardownActive.value = true
        composeRule.waitForIdle()
        assertEquals(1, mountCount.get())
        assertEquals(1, destroyCount.get())

        // Returning to foreground remounts viewport automatically.
        teardownActive.value = false
        appInForeground.value = true
        composeRule.waitForIdle()
        assertEquals(2, mountCount.get())
        assertEquals(1, destroyCount.get())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = HighEndTestLinkpointApp::class)
class BackgroundWorldTeardownHighEndTest {

    @Test
    fun highEndDevicePreservesNormalTierOnUiHiddenTrim() {
        val app = ApplicationProvider.getApplicationContext<HighEndTestLinkpointApp>()
        assertEquals(DeviceTier.HIGH_END, app.deviceTier)

        val engine = RecordingTrimmableEngine()
        app.host.registerActiveRenderEngine(engine)
        try {
            app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertEquals(listOf(MemoryTrimTier.NORMAL), engine.tiers)
        } finally {
            app.host.unregisterActiveRenderEngine(engine)
        }
    }
}
