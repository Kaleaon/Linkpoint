package app.linkpoint.viewer.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.CacheOperationState
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LocalReduceMotionPreference
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class CacheAndOutfitsBusyStateComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun cacheSettingsDisablesMutationControlsAndShowsInlineLoaderWhileRunning() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.cacheOperationCoordinator.setStateForTest(
            CacheOperationState.Running("Clearing Second Life cache..."),
        )

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        LazyColumn {
                            storageAndCacheSettingsItems(host)
                        }
                    }
                }
            }
            composeRule.waitForIdle()

            val banner = composeRule.onNodeWithTag("settings_cache_operation_banner")
            val _ = banner.assertIsDisplayed()
            val _ = banner.assert(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            )
            val _ = composeRule.onNodeWithTag("settings_cache_operation_loader", useUnmergedTree = true).assertExists()

            val refreshButton = composeRule.onNodeWithTag("settings_cache_refresh")
            val _ = refreshButton.performScrollTo()
            val _ = refreshButton.assertIsNotEnabled()

            val clearCurrent = composeRule.onNodeWithTag("settings_cache_clear_current_grid")
            val _ = clearCurrent.performScrollTo()
            val _ = clearCurrent.assertIsNotEnabled()

            val clearAll = composeRule.onNodeWithTag("settings_cache_clear_all")
            val _ = clearAll.performScrollTo()
            val _ = clearAll.assertIsNotEnabled()

            val externalSwitch = composeRule.onNodeWithTag("settings_cache_external_switch")
            val _ = externalSwitch.performScrollTo()
            val _ = externalSwitch.assertIsNotEnabled()

            val purgeNow = composeRule.onNodeWithTag("settings_cache_purge_now")
            val _ = purgeNow.performScrollTo()
            val _ = purgeNow.assertIsNotEnabled()

            val clearSounds = composeRule.onNodeWithTag("settings_cache_clear_sounds")
            val _ = clearSounds.performScrollTo()
            val _ = clearSounds.assertIsNotEnabled()

            // Transition to Succeeded -> controls re-enable and banner remains polite.
            composeRule.runOnUiThread {
                host.cacheOperationCoordinator.setStateForTest(
                    CacheOperationState.Succeeded("Cleared Second Life cache."),
                )
            }
            composeRule.waitForIdle()

            val _ = refreshButton.performScrollTo()
            val _ = refreshButton.assertIsEnabled()
            val _ = clearCurrent.performScrollTo()
            val _ = clearCurrent.assertIsEnabled()
            val _ = clearAll.performScrollTo()
            val _ = clearAll.assertIsEnabled()
            val _ = purgeNow.performScrollTo()
            val _ = purgeNow.assertIsEnabled()
            val _ = clearSounds.performScrollTo()
            val _ = clearSounds.assertIsEnabled()

            // Transition to Failed -> banner uses Assertive live region.
            composeRule.runOnUiThread {
                host.cacheOperationCoordinator.setStateForTest(
                    CacheOperationState.Failed("Failed to delete 1 cached file(s)."),
                )
            }
            composeRule.waitForIdle()

            val _ = banner.performScrollTo()
            val _ = banner.assertIsDisplayed()
            val _ = banner.assert(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive),
            )
        } finally {
            host.cacheOperationCoordinator.setStateForTest(CacheOperationState.Idle)
        }
    }

    @Test
    fun cacheOperationBannerUsesPoliteForRunningAndSucceededAndAssertiveForFailed() {
        val stateHolder = mutableStateOf<CacheOperationState>(CacheOperationState.Idle)

        composeRule.setContent {
            CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    CacheOperationStatusBanner(state = stateHolder.value)
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_cache_operation_banner").assertDoesNotExist()

        composeRule.runOnUiThread {
            stateHolder.value = CacheOperationState.Running("Clearing Second Life cache...")
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("settings_cache_operation_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.runOnUiThread {
            stateHolder.value = CacheOperationState.Succeeded("Cleared Second Life cache.")
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("settings_cache_operation_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.runOnUiThread {
            stateHolder.value = CacheOperationState.Failed("Disk I/O error")
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("settings_cache_operation_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
    }

    @Test
    fun viewerHostRejectsOverlappingCacheOperationsWhileMutexIsHeld() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()

        val acquired = host.cacheOperationCoordinator.launchGuarded(
            runningLabel = "Clearing test cache...",
            failureFallback = "Failed",
        ) {
            started.complete(Unit)
            gate.await()
            "Done"
        }
        assertEquals(true, acquired)
        try {
            // While running, calling clearAllCaches/clearAllGridCaches/runBackgroundCacheMaintenanceNow
            // must be rejected by the mutex without replacing the active Running state.
            host.clearAllCaches()
            host.clearAllGridCaches()
            host.runBackgroundCacheMaintenanceNow()
            assertEquals(
                CacheOperationState.Running("Clearing test cache..."),
                host.cacheOperationState.value,
            )
            assertFalse(
                host.cacheOperationCoordinator.tryBegin("Should be rejected"),
            )
        } finally {
            gate.complete(Unit)
        }
    }
}
