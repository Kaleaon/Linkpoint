package app.linkpoint.viewer

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.login.Grid
import app.linkpoint.viewer.update.ReleaseInfo
import app.linkpoint.viewer.update.UpdateUiState
import app.linkpoint.viewer.world.RenderEngineBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class BenchmarkIntentHandlingTest {

    @Test
    fun benchmarkWorkloadIntentSelectsBackendLocalGridAndWorldTab() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.prefs.gridKey = Grid.AGNI.key
        val activity = MainActivity()
        val intent = Intent().apply {
            val _ = putExtra("benchmark_backend", "opengl_es")
            val _ = putExtra("benchmark_workload", "local")
        }

        activity.handleBenchmarkIntent(host, intent)

        assertEquals(RenderEngineBackend.OPENGL_ES, host.renderEngineBackend.value)
        assertEquals("WORLD", host.debugTab.value)
        assertEquals(Grid.LOCAL.key, host.prefs.gridKey)
        assertTrue(host.updates.isAutoCheckSuppressed)
    }

    @Test
    fun benchmarkModeSuppressesAutoUpdateChecksAndDismissesAvailableDialog() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.updates.setStateForTest(
            UpdateUiState.Available(
                release = ReleaseInfo(
                    tag = "v2.0.0.688",
                    name = "Linkpoint 2.0.688",
                    run = 688,
                    apk = null,
                ),
                currentVersionName = "2.0.0",
            ),
        )
        val activity = MainActivity()
        val intent = Intent().apply {
            val _ = putExtra("benchmark_mode", true)
        }

        activity.handleBenchmarkIntent(host, intent)

        assertTrue(host.updates.isAutoCheckSuppressed)
        assertEquals(UpdateUiState.Idle, host.updates.state.value)
        assertNull(host.debugTab.value)
    }

    @Test
    fun benchmarkExplicitTabOverridesDefault() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val activity = MainActivity()
        val intent = Intent().apply {
            val _ = putExtra("benchmark_backend", "filament")
            val _ = putExtra("benchmark_workload", "dense-pbr")
            val _ = putExtra("benchmark_tab", "WORLD")
        }

        activity.handleBenchmarkIntent(host, intent)

        assertEquals(RenderEngineBackend.FILAMENT, host.renderEngineBackend.value)
        assertEquals("WORLD", host.debugTab.value)
        assertTrue(host.updates.isAutoCheckSuppressed)
    }

    @Test
    fun benchmarkIntentWithoutWorkloadOrTabLeavesDebugTabAndUpdatesUnchanged() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val activity = MainActivity()

        activity.handleBenchmarkIntent(host, Intent())

        assertNull(host.debugTab.value)
        assertFalse(host.updates.isAutoCheckSuppressed)
    }

    @Test
    fun benchmarkIntentRejectsNonLoopbackLoginUrl() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val activity = MainActivity()
        val intent = Intent().apply {
            val _ = putExtra("benchmark_workload", "dense-pbr")
            val _ = putExtra("benchmark_login_url", "https://example.com/login")
        }

        activity.handleBenchmarkIntent(host, intent)

        assertEquals(LoginUi.Idle, host.loginUi.value)
        assertEquals("WORLD", host.debugTab.value)
    }
}
