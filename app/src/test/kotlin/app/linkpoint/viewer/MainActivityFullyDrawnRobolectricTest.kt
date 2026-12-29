package app.linkpoint.viewer

import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class MainActivityFullyDrawnRobolectricTest {

    @Test
    fun reportFullyDrawnOnceIsIdempotentAndSafeAfterLaunch() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.onActivity { activity ->
                activity.reportFullyDrawnOnce()
                activity.reportFullyDrawnOnce()
            }
        }
    }
}
