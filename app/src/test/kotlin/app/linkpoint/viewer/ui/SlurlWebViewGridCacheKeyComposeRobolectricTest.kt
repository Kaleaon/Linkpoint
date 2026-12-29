package app.linkpoint.viewer.ui

import android.webkit.WebView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.Grid
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.FakeWebViewProfileBackend
import app.linkpoint.viewer.data.GridWebViewStorageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class SlurlWebViewGridCacheKeyComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun recomposingWithNewGridCacheKeyDetachesOldWebViewAttachesNewAndLoadsUrl() {
        val customGrid = Grid(
            key = "custom:beta.example.test",
            label = "Beta Grid",
            loginUrl = "https://login.beta.example.test/",
            destinationsUrl = "https://secondlife.com/destinations",
        )
        val oldKey = GridCacheKey.fromGrid(customGrid)
        val newKey = GridCacheKey.fromGrid(Grid.AGNI)
        val oldProfile = "grid_$oldKey"
        val newProfile = "grid_$newKey"
        val targetUrl = "https://secondlife.com/destinations"

        val backend = FakeWebViewProfileBackend(multiProfileSupported = true)
        val storage = GridWebViewStorageManager(
            initialGridKey = oldKey,
            backend = backend,
            mainThreadExecutor = { it.run() },
        )

        var activeGridCacheKey by mutableStateOf(oldKey)

        composeRule.setContent {
            MaterialTheme {
                SlurlWebView(
                    url = targetUrl,
                    reloadKey = "shared-destinations-reload-key",
                    gridCacheKey = activeGridCacheKey,
                    webViewStorage = storage,
                    onSlurlSelected = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, backend.boundProfiles.size)
        val firstWebView: WebView = backend.boundProfiles[0].first
        assertEquals(oldProfile, backend.boundProfiles[0].second)
        assertEquals(1, storage.activeWebViewCount(oldKey))
        assertEquals(targetUrl, shadowOf(firstWebView).lastLoadedUrl)

        // Change ONLY gridCacheKey while url, reloadKey, and retryCount remain unchanged.
        composeRule.runOnUiThread {
            activeGridCacheKey = newKey
        }
        composeRule.waitForIdle()

        assertEquals("Old grid profile must have zero active WebViews after detach", 0, storage.activeWebViewCount(oldKey))
        assertEquals(
            "Previous WebView must be blanked during onDispose on gridCacheKey change",
            "about:blank",
            shadowOf(firstWebView).lastLoadedUrl,
        )
        assertTrue("Previous WebView must be destroyed on gridCacheKey change", shadowOf(firstWebView).wasDestroyCalled())

        assertEquals("A second WebView must be attached to the new grid profile", 2, backend.boundProfiles.size)
        val secondWebView: WebView = backend.boundProfiles[1].first
        assertNotSame("New gridCacheKey must create a new WebView instance", firstWebView, secondWebView)
        assertEquals(newProfile, backend.boundProfiles[1].second)
        assertEquals(1, storage.activeWebViewCount(newKey))
        assertEquals(
            "New WebView must execute loadUrl(url) even when url and reloadKey stayed unchanged",
            targetUrl,
            shadowOf(secondWebView).lastLoadedUrl,
        )

        // Deleting the old grid storage must succeed immediately without deferring in pendingDeleteProfiles.
        storage.deleteGridStorage(oldKey)
        assertFalse(
            "Old grid profile must not be deferred once SlurlWebView detached on gridCacheKey change",
            storage.isProfilePendingDeletion(oldKey),
        )
        assertTrue(
            "Old grid profile must be deleted immediately",
            oldProfile in backend.deletedProfiles,
        )
    }
}
