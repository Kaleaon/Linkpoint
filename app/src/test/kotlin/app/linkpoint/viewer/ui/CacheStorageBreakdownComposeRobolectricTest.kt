package app.linkpoint.viewer.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.BucketStats
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.CacheOverview
import app.linkpoint.core.cache.GridCacheSummary
import app.linkpoint.core.login.Grid
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LocalReduceMotionPreference
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class CacheStorageBreakdownComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun storageSettingsSeparatesActiveGridCachedGridsAndSharedAppStorage() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val originalOverview = host.cacheOverview.value

        val agniBytes = 10L * AssetCacheManager.BYTES_PER_MIB
        val osgridBytes = 5L * AssetCacheManager.BYTES_PER_MIB
        val mlKitBytes = 30L * AssetCacheManager.BYTES_PER_MIB
        val sharedWebViewBytes = 2L * AssetCacheManager.BYTES_PER_MIB

        val testOverview = CacheOverview(
            totalBytesUsed = agniBytes,
            totalLimitBytes = 2048L * AssetCacheManager.BYTES_PER_MIB,
            freeDiskBytes = 4L * AssetCacheManager.BYTES_PER_GIB,
            externalLocation = false,
            rootPath = "/tmp/cache/grids/agni",
            buckets = CacheBucket.entries.map { bucket ->
                BucketStats(
                    bucket = bucket,
                    bytesUsed = if (bucket == CacheBucket.TEXTURES) agniBytes else 0L,
                    limitBytes = 256L * AssetCacheManager.BYTES_PER_MIB,
                    entryCount = if (bucket == CacheBucket.TEXTURES) 1 else 0,
                    hits = 0L,
                    misses = 0L,
                    enabled = true,
                )
            },
            activeGridKey = Grid.AGNI.key,
            allGridsBytesUsed = agniBytes + osgridBytes,
            cachedGridCount = 2,
            gridEntries = listOf(
                GridCacheSummary(gridKey = Grid.AGNI.key, bytesUsed = agniBytes, isActive = true),
                GridCacheSummary(gridKey = Grid.OSGRID.key, bytesUsed = osgridBytes, isActive = false),
            ),
            externalContributorBytes = mapOf(
                AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS to mlKitBytes,
                AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES to osgridBytes + sharedWebViewBytes,
            ),
            externalContributorsTotalBytes = mlKitBytes + osgridBytes + sharedWebViewBytes,
            activeGridBytesUsed = agniBytes,
            sharedExternalBytesUsed = mlKitBytes + sharedWebViewBytes,
            sharedExternalContributorBytes = mapOf(
                AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS to mlKitBytes,
                AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES to sharedWebViewBytes,
            ),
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
            composeRule.runOnUiThread {
                host.cacheOverview.value = testOverview
            }
            composeRule.waitForIdle()

            // Storage panel subtitle shows active grid (10.0 MB) and all-grids sum (15.0 MB), not inflated by 32 MB shared.
            val _ = composeRule.onNodeWithText("10.0 MB used of", substring = true).assertIsDisplayed()
            val _ = composeRule.onNodeWithText("15.0 MB across 2 grids", substring = true).assertIsDisplayed()

            // Cached Grids panel lists both active grid and WebView-only inactive grid.
            val cachedGridsPanel = composeRule.onNodeWithTag("settings_cache_cached_grids_panel")
            val _ = cachedGridsPanel.performScrollTo()
            val _ = cachedGridsPanel.assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("settings_cache_grid_size_${Grid.AGNI.key}")
                .assertTextContains("10.0 MB")
            val _ = composeRule.onNodeWithTag("settings_cache_grid_size_${Grid.OSGRID.key}")
                .assertTextContains("5.0 MB")

            // Shared App Storage panel displays ML Kit models and shared WebView overhead separately.
            val sharedPanel = composeRule.onNodeWithTag("settings_cache_shared_storage_panel")
            val _ = sharedPanel.performScrollTo()
            val _ = sharedPanel.assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("settings_cache_shared_size_${AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS}")
                .assertTextContains("30.0 MB")
            val _ = composeRule.onNodeWithTag("settings_cache_shared_size_${AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES}")
                .assertTextContains("2.0 MB")

            // Clear Current Grid dialog reports active-grid usage (10.0 MB), not app-wide total.
            val clearCurrentBtn = composeRule.onNodeWithTag("settings_cache_clear_current_grid")
            val _ = clearCurrentBtn.performScrollTo()
            val _ = clearCurrentBtn.performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithText("(10.0 MB)", substring = true).assertIsDisplayed()
            val _ = composeRule.onNodeWithText("Cancel").performClick()
            composeRule.waitForIdle()

            // Clear All Grids dialog reports total reclaimable storage across all grids + shared caches (47.0 MB).
            val clearAllBtn = composeRule.onNodeWithTag("settings_cache_clear_all")
            val _ = clearAllBtn.performScrollTo()
            val _ = clearAllBtn.performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithText("47.0 MB total", substring = true).assertIsDisplayed()
        } finally {
            host.cacheOverview.value = originalOverview
        }
    }
}
