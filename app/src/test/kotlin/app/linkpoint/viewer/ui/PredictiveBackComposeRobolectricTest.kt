package app.linkpoint.viewer.ui

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ui.components.PredictiveBackContentHost
import app.linkpoint.viewer.ui.components.PredictiveBackDrawerContainer
import app.linkpoint.viewer.ui.components.PredictiveBackSheetContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class PredictiveBackComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class TestBackOwner : OnBackPressedDispatcherOwner {
        private val registry = LifecycleRegistry(this).apply {
            currentState = Lifecycle.State.RESUMED
        }
        override val lifecycle: Lifecycle
            get() = registry
        override val onBackPressedDispatcher: OnBackPressedDispatcher = OnBackPressedDispatcher()
    }

    @Test
    fun drawerContainerReportsProgressRecoversOnCancelAndDismissesOnCommit() {
        val owner = TestBackOwner()
        var open by mutableStateOf(true)
        var latestProgress = -1f

        composeRule.setContent {
            CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides owner) {
                if (open) {
                    PredictiveBackDrawerContainer(
                        onDismiss = { open = false },
                        scrimColor = Color.Black.copy(alpha = 0.55f),
                        onProgressChanged = { latestProgress = it },
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Box(Modifier.testTag("test_drawer_panel")) {
                            Text("Places")
                        }
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("test_drawer_panel").assertIsDisplayed()

        // Start & progress predictive back gesture, then cancel
        composeRule.runOnUiThread {
            owner.onBackPressedDispatcher.dispatchOnBackStarted(
                BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT),
            )
            owner.onBackPressedDispatcher.dispatchOnBackProgressed(
                BackEventCompat(40f, 100f, 0.45f, BackEventCompat.EDGE_LEFT),
            )
        }
        composeRule.waitForIdle()
        assertTrue("Drawer should remain open during preview", open)
        assertEquals(0.45f, latestProgress, 0.05f)

        composeRule.runOnUiThread {
            owner.onBackPressedDispatcher.dispatchOnBackCancelled()
        }
        composeRule.waitForIdle()
        assertTrue("Cancelled swipe must not dismiss drawer", open)
        assertEquals(0f, latestProgress, 0.01f)

        // Start, progress, and commit dismissal
        composeRule.runOnUiThread {
            owner.onBackPressedDispatcher.dispatchOnBackStarted(
                BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT),
            )
            owner.onBackPressedDispatcher.dispatchOnBackProgressed(
                BackEventCompat(80f, 100f, 0.8f, BackEventCompat.EDGE_LEFT),
            )
            owner.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertFalse("Committed swipe must dismiss drawer", open)
    }

    @Test
    fun sheetContainerRecoversOnCancelAndDismissesOnDiscreteFallbackBack() {
        val owner = TestBackOwner()
        var open by mutableStateOf(true)
        var latestProgress = -1f

        composeRule.setContent {
            CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides owner) {
                if (open) {
                    PredictiveBackSheetContainer(
                        onDismiss = { open = false },
                        onProgressChanged = { latestProgress = it },
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Box(Modifier.testTag("test_sheet_panel")) {
                            Text("Sheet")
                        }
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("test_sheet_panel").assertIsDisplayed()

        composeRule.runOnUiThread {
            owner.onBackPressedDispatcher.dispatchOnBackStarted(
                BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_RIGHT),
            )
            owner.onBackPressedDispatcher.dispatchOnBackProgressed(
                BackEventCompat(30f, 100f, 0.6f, BackEventCompat.EDGE_RIGHT),
            )
        }
        composeRule.waitForIdle()
        assertEquals(0.6f, latestProgress, 0.05f)
        assertTrue(open)

        composeRule.runOnUiThread {
            owner.onBackPressedDispatcher.dispatchOnBackCancelled()
        }
        composeRule.waitForIdle()
        assertTrue("Cancelled swipe must keep sheet open", open)
        assertEquals(0f, latestProgress, 0.01f)

        // Discrete back press (API 26-33 fallback without predictive start/progress events)
        composeRule.runOnUiThread {
            owner.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertFalse("Discrete fallback back press must dismiss sheet", open)
    }

    @Test
    fun contentHostHandlesCancellationAndCommitCleanly() {
        val owner = TestBackOwner()
        var detailOpen by mutableStateOf(true)

        composeRule.setContent {
            CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides owner) {
                PredictiveBackContentHost(
                    enabled = detailOpen,
                    onBack = { detailOpen = false },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Box(Modifier.testTag("test_subscreen")) {
                        Text(if (detailOpen) "Detail" else "List")
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("test_subscreen").assertIsDisplayed()

        composeRule.runOnUiThread {
            owner.onBackPressedDispatcher.dispatchOnBackStarted(
                BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT),
            )
            owner.onBackPressedDispatcher.dispatchOnBackProgressed(
                BackEventCompat(50f, 200f, 0.5f, BackEventCompat.EDGE_LEFT),
            )
            owner.onBackPressedDispatcher.dispatchOnBackCancelled()
        }
        composeRule.waitForIdle()
        assertTrue("Cancelled swipe must keep sub-screen open", detailOpen)

        composeRule.runOnUiThread {
            owner.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertFalse("Committed back must close sub-screen", detailOpen)
    }
}
