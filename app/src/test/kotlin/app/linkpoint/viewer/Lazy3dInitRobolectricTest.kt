package app.linkpoint.viewer

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.world.FilamentInitStatus
import app.linkpoint.viewer.world.FilamentRuntimeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class Lazy3dInitRobolectricTest {

    @Test
    fun appLaunchLeavesFilamentNotAttemptedAndWorldTabInactive() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertEquals(FilamentInitStatus.NOT_ATTEMPTED, FilamentRuntimeState.status)
        assertFalse(app.host.worldTabActive.value)
    }

    @Test
    fun onTrimMemoryBackgroundOn2dTabSignalsParkedWorldRelease() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setWorldTabActive(false)
        val initialSignal = app.host.releaseParkedWorldSignal.value

        // Non-aggressive trim does not unmount a parked World viewport.
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals(initialSignal, app.host.releaseParkedWorldSignal.value)

        // Aggressive trim on a 2D tab increments releaseParkedWorldSignal.
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(initialSignal + 1L, app.host.releaseParkedWorldSignal.value)

        // Aggressive trim while World tab is active in the foreground does not release the active World viewport.
        app.host.onActivityStarted()
        app.host.setWorldTabActive(true)
        try {
            app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
            assertEquals(initialSignal + 1L, app.host.releaseParkedWorldSignal.value)
        } finally {
            app.host.onActivityStopped()
        }

        // Aggressive trim while app is backgrounded increments releaseParkedWorldSignal even when World tab was active.
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(initialSignal + 2L, app.host.releaseParkedWorldSignal.value)
        app.host.setWorldTabActive(false)
    }

    @Test
    fun prefsContextUsesActivityManagerMemoryTierForKeepWorldDefault() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val sp = app.getSharedPreferences("linkpoint", Context.MODE_PRIVATE)
        sp.edit().remove("keep_world_scene_in_background").commit()

        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val shadowAm = Shadows.shadowOf(am)

        // Low-RAM device defaults to false.
        shadowAm.setIsLowRamDevice(true)
        val lowRamPrefs = Prefs(app)
        assertFalse(lowRamPrefs.keepWorldSceneInBackground)

        // Explicit user override takes precedence over low-RAM default.
        lowRamPrefs.keepWorldSceneInBackground = true
        assertTrue(Prefs(app).keepWorldSceneInBackground)

        // Removing explicit override restores RAM-tier default on high-RAM device.
        sp.edit().remove("keep_world_scene_in_background").commit()
        shadowAm.setIsLowRamDevice(false)
        val memInfo = ActivityManager.MemoryInfo().apply {
            totalMem = 8L * 1024L * 1024L * 1024L
        }
        shadowAm.setMemoryInfo(memInfo)
        assertTrue(Prefs(app).keepWorldSceneInBackground)

        // Under 4 GiB RAM without isLowRamDevice still defaults to false.
        val lowMemInfo = ActivityManager.MemoryInfo().apply {
            totalMem = 3L * 1024L * 1024L * 1024L
        }
        shadowAm.setMemoryInfo(lowMemInfo)
        assertFalse(Prefs(app).keepWorldSceneInBackground)
    }
}
