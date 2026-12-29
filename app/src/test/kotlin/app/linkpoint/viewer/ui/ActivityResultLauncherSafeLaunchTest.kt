package app.linkpoint.viewer.ui

import android.content.ActivityNotFoundException
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ActivityResultLauncherSafeLaunchTest {

    private class FakeLauncher<I>(
        private val onLaunch: (I) -> Unit,
    ) : ActivityResultLauncher<I>() {
        override fun launch(
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            onLaunch(input)
        }

        override fun unregister() = Unit

        @Suppress("UNCHECKED_CAST")
        override val contract: ActivityResultContract<I, *> = ActivityResultContracts.CreateDocument("text/plain") as ActivityResultContract<I, *>
    }

    @Test
    fun safeLaunchReturnsTrueAndForwardsInputOnSuccess() {
        var received: String? = null
        var unavailableCalled = false
        val launcher = FakeLauncher<String> { input -> received = input }

        val launched = launcher.safeLaunch("export.txt") {
            unavailableCalled = true
        }

        assertTrue(launched)
        assertEquals("export.txt", received)
        assertFalse(unavailableCalled)
    }

    @Test
    fun safeLaunchCatchesActivityNotFoundExceptionInvokesCallbackAndReturnsFalse() {
        val expected = ActivityNotFoundException("No document picker installed")
        var caught: ActivityNotFoundException? = null
        val launcher = FakeLauncher<String> { throw expected }

        val launched = launcher.safeLaunch("export.txt") { err ->
            caught = err
        }

        assertFalse(launched)
        assertSame(expected, caught)
    }

    @Test
    fun safeLaunchRethrowsUnrelatedRuntimeExceptionsWithoutInvokingCallback() {
        val expected = IllegalStateException("Launcher has not been initialized")
        var unavailableCalled = false
        val launcher = FakeLauncher<String> { throw expected }

        try {
            val _ = launcher.safeLaunch("export.txt") {
                unavailableCalled = true
            }
            fail("Expected IllegalStateException to be rethrown")
        } catch (actual: IllegalStateException) {
            assertSame(expected, actual)
        }

        assertFalse(unavailableCalled)
    }
}
