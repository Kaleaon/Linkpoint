package app.linkpoint.viewer

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Integration and lifecycle contract tests verifying that MainActivity.onStart / onStop
 * propagate foreground transitions through ViewerHost to ViewerSession, and that ViewerHost
 * injects SystemClock::elapsedRealtime as ViewerSession's monotonic clock.
 */
class ForegroundLifecycleWiringTest {
    private val stubHttp = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ) = HttpResponse(404, ByteArray(0))
    }

    private fun resolveAppFile(relative: String): File {
        val candidates = listOf(File(relative), File("app/$relative"), File("../app/$relative"))
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relative from ${File(".").absolutePath}")
    }

    @Test
    fun bindForegroundLifecyclePropagatesAppInForegroundToViewerSession() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val appInForeground = MutableStateFlow(true)
        val session = ViewerSession(stubHttp, scope)
        val binding = bindForegroundLifecycle(scope, appInForeground, session)
        try {
            assertTrue(session.inForeground.value)

            appInForeground.value = false
            assertFalse(session.inForeground.value)

            appInForeground.value = true
            assertTrue(session.inForeground.value)
        } finally {
            binding.cancel()
            scope.cancel()
        }
    }

    @Test
    fun mainActivityAndViewerHostWireForegroundTransitionsAndElapsedRealtimeClock() {
        val mainActivitySrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/MainActivity.kt").readText()
        val viewerHostSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").readText()

        assertTrue(
            "MainActivity.onStart must propagate foreground start through ViewerHost",
            mainActivitySrc.contains("host.onActivityStarted()"),
        )
        assertTrue(
            "MainActivity.onStop must propagate foreground stop through ViewerHost",
            mainActivitySrc.contains("host.onActivityStopped()"),
        )
        assertTrue(
            "ViewerHost must inject SystemClock::elapsedRealtime into ViewerSession",
            viewerHostSrc.contains("monotonicClock = SystemClock::elapsedRealtime"),
        )
        assertTrue(
            "ViewerHost.onAppForegroundChanged must forward to session.setForeground",
            viewerHostSrc.contains("private fun onAppForegroundChanged(inForeground: Boolean)") &&
                viewerHostSrc.contains("session.setForeground(inForeground)"),
        )
        assertTrue(
            "ViewerHost.init must bind appInForeground flow to session",
            viewerHostSrc.contains("bindForegroundLifecycle(scope, appInForeground, session)"),
        )
    }
}
