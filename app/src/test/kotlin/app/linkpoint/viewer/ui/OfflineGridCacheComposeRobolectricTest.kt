package app.linkpoint.viewer.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.cache.BucketStats
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.CacheOverview
import app.linkpoint.core.cache.GridCacheSummary
import app.linkpoint.viewer.CacheOperationState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LocalReduceMotionPreference
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class OfflineGridCacheComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleOverview(externalLocation: Boolean = false): CacheOverview = CacheOverview(
        totalBytesUsed = 4_096L,
        totalLimitBytes = 64L * 1024L * 1024L,
        freeDiskBytes = 1024L * 1024L * 1024L,
        externalLocation = externalLocation,
        rootPath = "/tmp/test-cache",
        buckets = listOf(
            BucketStats(
                bucket = CacheBucket.TEXTURES,
                bytesUsed = 4_096L,
                limitBytes = 32L * 1024L * 1024L,
                entryCount = 2,
                hits = 1L,
                misses = 0L,
                enabled = true,
            ),
            BucketStats(
                bucket = CacheBucket.SOUNDS,
                bytesUsed = 0L,
                limitBytes = 16L * 1024L * 1024L,
                entryCount = 0,
                hits = 0L,
                misses = 0L,
                enabled = true,
            ),
        ),
        activeGridKey = "agni",
        allGridsBytesUsed = 8_192L,
        cachedGridCount = 2,
        gridEntries = listOf(
            GridCacheSummary(gridKey = "agni", bytesUsed = 4_096L, isActive = true),
            GridCacheSummary(gridKey = "osgrid", bytesUsed = 4_096L, isActive = false),
        ),
        activeGridBytesUsed = 4_096L,
    )

    @Test
    fun offlineGridCacheDisablesClearButtonsWhileRunningAndRendersStatusBanner() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val originalOverview = host.cacheOverview.value
        host.caches.textures.put("offline-grid-busy-test", ByteArray(4_096) { 0x5A })
        host.subViews.select(ScreenSubViewRegistry.SCREEN_OFFLINE_GRID, "cache")
        host.cacheOverview.value = sampleOverview()
        host.cacheOperationCoordinator.setStateForTest(
            CacheOperationState.Running("Clearing Textures cache..."),
        )

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        OfflineGridScreen(host = host)
                    }
                }
            }
            composeRule.waitForIdle()
            composeRule.runOnUiThread {
                host.cacheOverview.value = sampleOverview()
            }
            composeRule.waitForIdle()

            val banner = composeRule.onNodeWithTag("settings_cache_operation_banner")
            val _ = banner.assertIsDisplayed()
            val _ = banner.assert(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            )
            val _ = composeRule.onNodeWithTag("settings_cache_operation_loader", useUnmergedTree = true).assertExists()

            val textureBucketBtn = composeRule.onNodeWithTag("offline_grid_clear_bucket_${CacheBucket.TEXTURES.dirName}")
            val _ = textureBucketBtn.performScrollTo()
            val _ = textureBucketBtn.assertIsNotEnabled()

            val emptyBucketBtn = composeRule.onNodeWithTag("offline_grid_clear_bucket_${CacheBucket.SOUNDS.dirName}")
            val _ = emptyBucketBtn.performScrollTo()
            val _ = emptyBucketBtn.assertIsNotEnabled()

            val clearAllBtn = composeRule.onNodeWithTag("offline_grid_clear_all_caches_button")
            val _ = clearAllBtn.performScrollTo()
            val _ = clearAllBtn.assertIsNotEnabled()

            val perGridBtn = composeRule.onNodeWithTag("offline_grid_clear_grid_agni")
            val _ = perGridBtn.performScrollTo()
            val _ = perGridBtn.assertIsNotEnabled()

            // Transition to Succeeded -> buttons with eligible data re-enable, empty bucket stays disabled, banner stays polite.
            composeRule.runOnUiThread {
                host.cacheOverview.value = sampleOverview()
                host.cacheOperationCoordinator.setStateForTest(
                    CacheOperationState.Succeeded("Cleared Textures cache."),
                )
            }
            composeRule.waitForIdle()

            val _ = textureBucketBtn.performScrollTo()
            val _ = textureBucketBtn.assertIsEnabled()
            val _ = emptyBucketBtn.performScrollTo()
            val _ = emptyBucketBtn.assertIsNotEnabled()
            val _ = clearAllBtn.performScrollTo()
            val _ = clearAllBtn.assertIsEnabled()
            val _ = perGridBtn.performScrollTo()
            val _ = perGridBtn.assertIsEnabled()

            val _ = banner.performScrollTo()
            val _ = banner.assertIsDisplayed()
            val _ = banner.assert(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            )

            // Transition to Failed -> banner uses Assertive live region and buttons stay enabled.
            composeRule.runOnUiThread {
                host.cacheOperationCoordinator.setStateForTest(
                    CacheOperationState.Failed("Failed to delete cached files."),
                )
            }
            composeRule.waitForIdle()

            val _ = banner.performScrollTo()
            val _ = banner.assertIsDisplayed()
            val _ = banner.assert(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive),
            )
            val _ = clearAllBtn.performScrollTo()
            val _ = clearAllBtn.assertIsEnabled()
        } finally {
            host.caches.clearBucket(CacheBucket.TEXTURES)
            host.cacheOperationCoordinator.setStateForTest(CacheOperationState.Idle)
            host.cacheOverview.value = originalOverview
            host.subViews.reset()
        }
    }

    @Test
    fun bucketAndClearAllButtonsRequireConfirmationBeforeClearing() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val originalOverview = host.cacheOverview.value
        host.caches.textures.put("offline-grid-confirm-test", ByteArray(4_096) { 0x3C })
        host.subViews.select(ScreenSubViewRegistry.SCREEN_OFFLINE_GRID, "cache")
        host.setCacheOverviewForTest(host.caches.overview())
        host.cacheOperationCoordinator.setStateForTest(CacheOperationState.Idle)

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        OfflineGridScreen(host = host)
                    }
                }
            }
            composeRule.waitForIdle()
            // Entering the cache subview launches an async overview refresh that
            // overwrites the seeded overview with a real snapshot; let it settle,
            // then pin the sample overview so bucket enablement is deterministic
            // regardless of leftover on-disk cache contents.
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                host.lastCacheOverviewRefreshJob?.isCompleted == true
            }
            composeRule.runOnUiThread {
                host.setCacheOverviewForTest(sampleOverview())
                host.cacheOperationCoordinator.setStateForTest(CacheOperationState.Idle)
            }
            composeRule.waitForIdle()

            // Tapping bucket clear opens ConfirmDestructiveDialog without showing a premature notice.
            val textureBucketBtn = composeRule.onNodeWithTag("offline_grid_clear_bucket_${CacheBucket.TEXTURES.dirName}")
            val _ = textureBucketBtn.performScrollTo()
            val _ = textureBucketBtn.assertIsEnabled()
            val _ = textureBucketBtn.performClick()
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("offline_grid_clear_bucket_confirm").assertIsDisplayed()
            composeRule.onNodeWithTag("settings_cache_operation_banner").assertDoesNotExist()
            composeRule.onNodeWithText("Cleared ${CacheBucket.TEXTURES.label} cache.").assertDoesNotExist()

            // Dismissing closes the dialog without invoking clearCacheBucket.
            val _ = composeRule.onNodeWithTag("offline_grid_clear_bucket_dismiss").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("offline_grid_clear_bucket_confirm").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_cache_operation_banner").assertDoesNotExist()

            // Re-open and confirm -> invokes clearCacheBucket via CacheOperationCoordinator.
            val _ = textureBucketBtn.performScrollTo()
            val _ = textureBucketBtn.performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("offline_grid_clear_bucket_confirm").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper()
                host.cacheOperationState.value is CacheOperationState.Succeeded ||
                    host.cacheOperationState.value is CacheOperationState.Failed
            }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("settings_cache_operation_banner").performScrollTo().assertIsDisplayed()

            // Reset to Idle and restore sample overview so clear-all button is rendered.
            composeRule.runOnUiThread {
                host.setCacheOverviewForTest(sampleOverview())
                host.cacheOperationCoordinator.setStateForTest(CacheOperationState.Idle)
            }
            composeRule.waitForIdle()

            // Tapping clear-all opens ConfirmDestructiveDialog without immediate clearing.
            val clearAllBtn = composeRule.onNodeWithTag("offline_grid_clear_all_caches_button")
            val _ = clearAllBtn.performScrollTo()
            val _ = clearAllBtn.assertIsEnabled()
            val _ = clearAllBtn.performClick()
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("offline_grid_clear_all_confirm").assertIsDisplayed()
            composeRule.onNodeWithTag("settings_cache_operation_banner").assertDoesNotExist()
            composeRule.onNodeWithText("Cleared all active grid caches.").assertDoesNotExist()

            // Dismissing cancels clear-all.
            val _ = composeRule.onNodeWithTag("offline_grid_clear_all_dismiss").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("offline_grid_clear_all_confirm").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_cache_operation_banner").assertDoesNotExist()

            // Re-open and confirm -> invokes clearAllCaches via CacheOperationCoordinator.
            val _ = clearAllBtn.performScrollTo()
            val _ = clearAllBtn.performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("offline_grid_clear_all_confirm").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper()
                host.cacheOperationState.value is CacheOperationState.Succeeded ||
                    host.cacheOperationState.value is CacheOperationState.Failed
            }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("settings_cache_operation_banner").performScrollTo().assertIsDisplayed()
        } finally {
            host.caches.clearBucket(CacheBucket.TEXTURES)
            host.cacheOperationCoordinator.setStateForTest(CacheOperationState.Idle)
            host.setCacheOverviewForTest(originalOverview)
            host.subViews.reset()
        }
    }

    @Test
    fun storageLocationLabelReflectsCacheOverviewExternalLocationNotPrefs() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        assertTrue("Robolectric test app must expose externalCacheDir", host.hasExternalCacheDir)
        val originalOverview = host.cacheOverview.value
        val originalPref = host.prefs.cacheLocationExternal
        host.subViews.select(ScreenSubViewRegistry.SCREEN_OFFLINE_GRID, "cache")
        // Deliberately diverge prefs from cacheOverview to prove UI binds to cacheOverview.externalLocation.
        host.prefs.cacheLocationExternal = true
        host.cacheOverview.value = sampleOverview(externalLocation = false)

        val internalText = app.getString(
            R.string.dest_offline_grid_cache_location,
            app.getString(R.string.dest_offline_grid_cache_internal),
        )
        val externalText = app.getString(
            R.string.dest_offline_grid_cache_location,
            app.getString(R.string.dest_offline_grid_cache_external),
        )

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        OfflineGridScreen(host = host)
                    }
                }
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithText(internalText).assertIsDisplayed()
            composeRule.onNodeWithText(externalText).assertDoesNotExist()

            // Flip cacheOverview.externalLocation to true while prefs is false -> label updates to External.
            composeRule.runOnUiThread {
                host.prefs.cacheLocationExternal = false
                host.cacheOverview.value = sampleOverview(externalLocation = true)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithText(externalText).assertIsDisplayed()
            composeRule.onNodeWithText(internalText).assertDoesNotExist()
        } finally {
            host.prefs.cacheLocationExternal = originalPref
            host.cacheOverview.value = originalOverview
            host.subViews.reset()
        }
    }
}
