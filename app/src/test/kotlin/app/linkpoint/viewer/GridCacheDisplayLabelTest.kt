package app.linkpoint.viewer

import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.Grid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GridCacheDisplayLabelTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun resolvesBuiltInPresetGridLabels() {
        assertEquals(Grid.AGNI.label, resolveGridCacheDisplayLabel("agni", emptyList()))
        assertEquals(Grid.ADITI.label, resolveGridCacheDisplayLabel("aditi", emptyList()))
        assertEquals(Grid.OSGRID.label, resolveGridCacheDisplayLabel("osgrid", emptyList()))
        assertEquals(Grid.KITELY.label, resolveGridCacheDisplayLabel("kitely", emptyList()))
        assertEquals(Grid.LOCAL.label, resolveGridCacheDisplayLabel("local", emptyList()))
        assertEquals(Grid.LOCAL.label, resolveGridCacheDisplayLabel(Grid.LEGACY_MOCK_KEY, emptyList()))
    }

    @Test
    fun resolvesCustomGridLabelAndFallsBackForOrphanedDirectory() {
        val custom = Grid(
            key = "custom-metro",
            label = "Metropolis Grid",
            loginUrl = "http://hypergrid.org:8002/",
        )
        val customCacheKey = GridCacheKey.fromGrid(custom)

        assertEquals(
            "Metropolis Grid",
            resolveGridCacheDisplayLabel(customCacheKey, listOf(custom)),
        )

        val orphanedKey = "removed_grid_8002-0123456789abcdef"
        assertEquals(
            orphanedKey,
            resolveGridCacheDisplayLabel(orphanedKey, listOf(custom)),
        )
    }

    @Test
    fun perGridClearControlsUseConfirmDestructiveDialogAnd48dpTouchTargets() {
        val cacheSettings = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/CacheSettingsSection.kt")
        assertTrue(
            "CacheSettingsSection must render the Cached Grids panel",
            cacheSettings.contains("settings_cache_cached_grids_panel") &&
                cacheSettings.contains("R.string.settings_cache_cached_grids_title"),
        )
        assertTrue(
            "CacheSettingsSection must gate per-grid clear behind ConfirmDestructiveDialog",
            cacheSettings.contains("pendingClearGrid?.let") &&
                cacheSettings.contains("host.clearGridCache(target.gridKey)") &&
                cacheSettings.contains("settings_cache_clear_grid_confirm"),
        )
        assertTrue(
            "CacheSettingsSection per-grid Clear buttons must meet 48.dp minHeight",
            cacheSettings.contains("settings_cache_clear_grid_\${entry.gridKey}") &&
                cacheSettings.contains(".defaultMinSize(minHeight = 48.dp)"),
        )

        val destinationScreens = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/DestinationScreens.kt")
        assertTrue(
            "DestinationScreens offline cache tab must render per-grid clear controls guarded by ConfirmDestructiveDialog",
            destinationScreens.contains("R.string.offline_grid_cached_grids_title") &&
                destinationScreens.contains("offline_grid_clear_grid_\${entry.gridKey}") &&
                destinationScreens.contains("host?.clearGridCache(target.gridKey)") &&
                destinationScreens.contains("offline_grid_clear_grid_confirm"),
        )
    }

    @Test
    fun clearGridCacheChecksActiveGridKeyOffMainThread() {
        val viewerHost = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")
        val fnStart = viewerHost.indexOf("fun clearGridCache(gridKey: String)")
        assertTrue("ViewerHost must define clearGridCache(gridKey: String)", fnStart >= 0)
        val fnEnd = viewerHost.indexOf("fun resolveGridDisplayLabel", startIndex = fnStart)
        assertTrue("Expected resolveGridDisplayLabel after clearGridCache", fnEnd > fnStart)
        val body = viewerHost.substring(fnStart, fnEnd)
        val launchIdx = body.indexOf("scope.launch(Dispatchers.IO)")
        val activeCheckIdx = body.indexOf("caches.activeGridKey()")
        assertTrue("clearGridCache must launch on Dispatchers.IO", launchIdx >= 0)
        assertTrue(
            "clearGridCache must check caches.activeGridKey() only inside Dispatchers.IO",
            activeCheckIdx > launchIdx,
        )
        assertTrue(
            "clearGridCache must share clearActiveGridCachesLocked() with clearAllCaches()",
            body.contains("clearActiveGridCachesLocked()"),
        )
    }
}
