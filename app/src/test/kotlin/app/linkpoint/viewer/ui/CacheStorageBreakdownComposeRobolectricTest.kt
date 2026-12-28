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
import app.linkpoint.viewer.ScreenSubViewRegistry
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
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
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
                host.setCacheOverviewForTest(testOverview)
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

    @Test
    fun sharedStoragePanelRendersAllSevenContributorsAndUnknownFallbackSummingToSubtitle() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val originalOverview = host.cacheOverview.value
        val mib = AssetCacheManager.BYTES_PER_MIB

        val sharedContributors = linkedMapOf(
            AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES to 2L * mib,
            AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS to 10L * mib,
            AssetCacheManager.CONTRIBUTOR_FILAMAT_CACHE to 3L * mib,
            AssetCacheManager.CONTRIBUTOR_OUTFIT_LOOKBOOK to 0L,
            AssetCacheManager.CONTRIBUTOR_BUG_REPORTS to 4L * mib,
            AssetCacheManager.CONTRIBUTOR_CHAT_LOGS to 1L * mib,
            AssetCacheManager.CONTRIBUTOR_APPSEARCH_INDEX to 5L * mib,
            "future_custom_store" to 6L * mib,
        )
        val expectedSharedTotal = sharedContributors.values.sum()

        val testOverview = CacheOverview(
            totalBytesUsed = 4L * mib,
            totalLimitBytes = 2048L * mib,
            freeDiskBytes = 4L * AssetCacheManager.BYTES_PER_GIB,
            externalLocation = false,
            rootPath = "/tmp/cache/grids/agni",
            buckets = CacheBucket.entries.map { bucket ->
                BucketStats(
                    bucket = bucket,
                    bytesUsed = if (bucket == CacheBucket.TEXTURES) 4L * mib else 0L,
                    limitBytes = 256L * mib,
                    entryCount = if (bucket == CacheBucket.TEXTURES) 1 else 0,
                    hits = 0L,
                    misses = 0L,
                    enabled = true,
                )
            },
            activeGridKey = Grid.AGNI.key,
            allGridsBytesUsed = 4L * mib,
            cachedGridCount = 1,
            gridEntries = listOf(
                GridCacheSummary(gridKey = Grid.AGNI.key, bytesUsed = 4L * mib, isActive = true),
            ),
            activeGridBytesUsed = 4L * mib,
            sharedExternalBytesUsed = expectedSharedTotal,
            sharedExternalContributorBytes = sharedContributors,
            sharedReclaimableExternalBytes = 12L * mib,
            sharedPreservedExternalBytes = expectedSharedTotal - 12L * mib,
            clearAllReclaimableBytes = 16L * mib,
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
                host.setCacheOverviewForTest(testOverview)
            }
            composeRule.waitForIdle()

            val sharedPanel = composeRule.onNodeWithTag("settings_cache_shared_storage_panel")
            val _ = sharedPanel.performScrollTo()
            val _ = sharedPanel.assertIsDisplayed()
            val _ = composeRule.onNodeWithText("31.0 MB shared across all grids", substring = true).assertIsDisplayed()

            val expectedLabels = mapOf(
                AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES to "Shared WebView Overhead",
                AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS to "Offline Translation Language Packs (ML Kit)",
                AssetCacheManager.CONTRIBUTOR_FILAMAT_CACHE to "Compiled Shader Materials",
                AssetCacheManager.CONTRIBUTOR_OUTFIT_LOOKBOOK to "Outfit Lookbook Thumbnails",
                AssetCacheManager.CONTRIBUTOR_BUG_REPORTS to "Diagnostic Bug Reports",
                AssetCacheManager.CONTRIBUTOR_CHAT_LOGS to "Legacy Chat Transcripts",
                AssetCacheManager.CONTRIBUTOR_APPSEARCH_INDEX to "Legacy Search Index",
                "future_custom_store" to "Future Custom Store",
            )
            for ((contributorId, bytes) in sharedContributors) {
                val row = composeRule.onNodeWithTag("settings_cache_shared_row_$contributorId")
                val _ = row.performScrollTo()
                val _ = row.assertIsDisplayed()
                val _ = composeRule.onNodeWithText(expectedLabels.getValue(contributorId)).assertIsDisplayed()
                val _ = composeRule.onNodeWithTag("settings_cache_shared_size_$contributorId")
                    .assertTextContains(AssetCacheManager.formatBytes(bytes))
            }
        } finally {
            host.cacheOverview.value = originalOverview
        }
    }

    @Test
    fun cachedGridsAndClearDialogsReportExactReclaimableBytesExcludingPreservedData() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val originalOverview = host.cacheOverview.value
        val mib = AssetCacheManager.BYTES_PER_MIB

        val agniReclaimable = 8L * mib
        val agniPreserved = 7L * mib
        val osgridReclaimable = 4L * mib
        val osgridPreserved = 5L * mib
        val sharedReclaimable = 12L * mib // webview (2 MB) + translation (10 MB)
        val sharedPreserved = 15L * mib // filamat + bug reports + legacy chat + appsearch

        val testOverview = CacheOverview(
            totalBytesUsed = agniReclaimable + agniPreserved,
            totalLimitBytes = 2048L * mib,
            freeDiskBytes = 4L * AssetCacheManager.BYTES_PER_GIB,
            externalLocation = false,
            rootPath = "/tmp/cache/grids/agni",
            buckets = CacheBucket.entries.map { bucket ->
                BucketStats(
                    bucket = bucket,
                    bytesUsed = if (bucket == CacheBucket.TEXTURES) agniReclaimable else 0L,
                    limitBytes = 256L * mib,
                    entryCount = if (bucket == CacheBucket.TEXTURES) 1 else 0,
                    hits = 0L,
                    misses = 0L,
                    enabled = true,
                )
            },
            activeGridKey = Grid.AGNI.key,
            allGridsBytesUsed = agniReclaimable + agniPreserved + osgridReclaimable + osgridPreserved,
            cachedGridCount = 2,
            gridEntries = listOf(
                GridCacheSummary(
                    gridKey = Grid.AGNI.key,
                    bytesUsed = agniReclaimable + agniPreserved,
                    isActive = true,
                    reclaimableBytes = agniReclaimable,
                    preservedBytes = agniPreserved,
                ),
                GridCacheSummary(
                    gridKey = Grid.OSGRID.key,
                    bytesUsed = osgridReclaimable + osgridPreserved,
                    isActive = false,
                    reclaimableBytes = osgridReclaimable,
                    preservedBytes = osgridPreserved,
                ),
            ),
            activeGridBytesUsed = agniReclaimable + agniPreserved,
            sharedExternalBytesUsed = sharedReclaimable + sharedPreserved,
            sharedExternalContributorBytes = linkedMapOf(
                AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES to 2L * mib,
                AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS to 10L * mib,
                AssetCacheManager.CONTRIBUTOR_FILAMAT_CACHE to 6L * mib,
                AssetCacheManager.CONTRIBUTOR_BUG_REPORTS to 5L * mib,
                AssetCacheManager.CONTRIBUTOR_CHAT_LOGS to 1L * mib,
                AssetCacheManager.CONTRIBUTOR_APPSEARCH_INDEX to 3L * mib,
            ),
            activeGridReclaimableBytes = agniReclaimable,
            activeGridPreservedBytes = agniPreserved,
            allGridsReclaimableBytes = agniReclaimable + osgridReclaimable,
            allGridsPreservedBytes = agniPreserved + osgridPreserved,
            sharedReclaimableExternalBytes = sharedReclaimable,
            sharedPreservedExternalBytes = sharedPreserved,
            clearAllReclaimableBytes = agniReclaimable + osgridReclaimable + sharedReclaimable,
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
                host.setCacheOverviewForTest(testOverview)
            }
            composeRule.waitForIdle()

            // Cached Grids rows show reclaimable bytes and preserved bytes separately.
            val cachedGridsPanel = composeRule.onNodeWithTag("settings_cache_cached_grids_panel")
            val _ = cachedGridsPanel.performScrollTo()
            val _ = cachedGridsPanel.assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("settings_cache_grid_size_${Grid.AGNI.key}")
                .assertTextContains("8.0 MB")
            val _ = composeRule.onNodeWithTag("settings_cache_grid_preserved_${Grid.AGNI.key}")
                .assertTextContains("7.0 MB preserved", substring = true)
            val _ = composeRule.onNodeWithTag("settings_cache_grid_size_${Grid.OSGRID.key}")
                .assertTextContains("4.0 MB")
            val _ = composeRule.onNodeWithTag("settings_cache_grid_preserved_${Grid.OSGRID.key}")
                .assertTextContains("5.0 MB preserved", substring = true)

            // Inactive grid clear dialog reports 4.0 MB (not 9.0 MB including preserved chat logs).
            val clearOsgridBtn = composeRule.onNodeWithTag("settings_cache_clear_grid_${Grid.OSGRID.key}")
            val _ = clearOsgridBtn.performScrollTo()
            val _ = clearOsgridBtn.performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithText("(4.0 MB)", substring = true).assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("settings_cache_clear_grid_dismiss").performClick()
            composeRule.waitForIdle()

            // Clear Current Grid dialog reports 8.0 MB (not 15.0 MB including preserved chat logs).
            val clearCurrentBtn = composeRule.onNodeWithTag("settings_cache_clear_current_grid")
            val _ = clearCurrentBtn.performScrollTo()
            val _ = clearCurrentBtn.performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithText("(8.0 MB)", substring = true).assertIsDisplayed()
            val _ = composeRule.onNodeWithText("Cancel").performClick()
            composeRule.waitForIdle()

            // Clear All Grids dialog reports 24.0 MB (8 + 4 + 12), excluding 12 MB per-grid chat logs and 15 MB preserved shared stores.
            val clearAllBtn = composeRule.onNodeWithTag("settings_cache_clear_all")
            val _ = clearAllBtn.performScrollTo()
            val _ = clearAllBtn.performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithText("24.0 MB total", substring = true).assertIsDisplayed()
        } finally {
            host.cacheOverview.value = originalOverview
        }
    }

    @Test
    fun cacheScreenSeparatesPrefsPoliciesFromCacheUsageAndBreakdowns() {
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
            host.subViews.select(ScreenSubViewRegistry.SCREEN_CACHE, "prefs")
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        CacheScreen(host = host)
                    }
                }
            }
            composeRule.waitForIdle()
            composeRule.runOnUiThread {
                host.setCacheOverviewForTest(testOverview)
            }
            composeRule.waitForIdle()

            // Prefs tab shows policy & limit controls and excludes usage breakdowns & purge buttons.
            val _ = composeRule.onNodeWithTag("cache_subview_prefs").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("settings_cache_budget_slider").performScrollTo().assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("settings_cache_limit_input").performScrollTo().assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("settings_cache_external_switch").performScrollTo().assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("settings_cache_autopurge_switch").performScrollTo().assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("settings_cache_purge_now").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("settings_cache_clear_current_grid").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_cache_clear_all").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_cache_cached_grids_panel").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_cache_shared_storage_panel").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_cache_toggle_textures").assertDoesNotExist()

            // Switch to Cache tab -> usage overview, breakdowns, and purge controls appear; policy controls hide.
            composeRule.runOnUiThread {
                host.subViews.select(ScreenSubViewRegistry.SCREEN_CACHE, "cache")
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("cache_subview_cache").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("settings_cache_clear_current_grid").performScrollTo().assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("settings_cache_clear_all").performScrollTo().assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("settings_cache_cached_grids_panel").performScrollTo().assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("settings_cache_shared_storage_panel").performScrollTo().assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("settings_cache_toggle_textures").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("settings_cache_budget_slider").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_cache_limit_input").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_cache_external_switch").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_cache_autopurge_switch").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_cache_purge_now").assertDoesNotExist()
        } finally {
            host.cacheOverview.value = originalOverview
        }
    }
}
