package app.linkpoint.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerIdentityTest {

    @Test
    fun viewerIdentityFallbackIsTheLocalBuildDefault() {
        // Cycle 452: no source file pins a release number (it goes stale on
        // the next publish). The fallback matches the local-build defaults
        // in app/build.gradle.kts; CI stamps the real version per run.
        assertEquals("2.0.0", ViewerIdentity.VERSION)
        assertEquals(0, ViewerIdentity.BUILD_RUN)
        assertEquals(1, ViewerIdentity.VERSION_CODE)
        assertEquals("Linkpoint Viewer 2.0.0", ViewerIdentity.IDENTITY)
    }
}
