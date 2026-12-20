package app.linkpoint.viewer.ui

import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.Grid
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.FakeWebViewProfileBackend
import app.linkpoint.viewer.data.GridWebViewStorageManager
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.applyThemedWebViewSurface
import app.linkpoint.viewer.ui.components.applyThemedWebViewSurfaceInternal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ThemedWebViewSurfaceRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun darkPalette() = Palettes.ALL.first { !it.light }

    private fun lightPalette() = Palettes.ALL.first { it.light }

    private fun voidLayout() = LayoutPacks.ALL.first { it.useVoidBackground }

    private fun standardLayout() = LayoutPacks.DEFAULT

    private fun backgroundArgbOf(webView: WebView): Int = shadowOf(webView).backgroundColor

    @Test
    fun applyThemedWebViewSurfaceSetsBackgroundAndTogglesDarkeningWhenSupported() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val webView = WebView(app)
        val recorded = mutableListOf<Boolean>()

        val darkSurface = Color(0xFF12161C)
        applyThemedWebViewSurfaceInternal(
            webView = webView,
            surfaceColor = darkSurface,
            isDark = true,
            isAlgorithmicDarkeningSupported = { true },
            setAlgorithmicDarkeningAllowed = { _, allowed -> recorded += allowed },
        )
        assertEquals(darkSurface.toArgb(), backgroundArgbOf(webView))
        assertEquals(listOf(true), recorded)

        val lightSurface = Color(0xFFF6F7F9)
        applyThemedWebViewSurfaceInternal(
            webView = webView,
            surfaceColor = lightSurface,
            isDark = false,
            isAlgorithmicDarkeningSupported = { true },
            setAlgorithmicDarkeningAllowed = { _, allowed -> recorded += allowed },
        )
        assertEquals(lightSurface.toArgb(), backgroundArgbOf(webView))
        assertEquals(listOf(true, false), recorded)
    }

    @Test
    fun applyThemedWebViewSurfaceSkipsDarkeningWhenUnsupportedOrThrowing() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val webView = WebView(app)
        var setterInvoked = false

        val voidSurface = Color(0xFF0E0E14)
        applyThemedWebViewSurfaceInternal(
            webView = webView,
            surfaceColor = voidSurface,
            isDark = true,
            isAlgorithmicDarkeningSupported = { false },
            setAlgorithmicDarkeningAllowed = { _, _ -> setterInvoked = true },
        )
        assertEquals(voidSurface.toArgb(), backgroundArgbOf(webView))
        assertFalse("Darkening setter must not be called when feature is unsupported", setterInvoked)

        val fallbackSurface = Color(0xFF1B2028)
        applyThemedWebViewSurfaceInternal(
            webView = webView,
            surfaceColor = fallbackSurface,
            isDark = true,
            isAlgorithmicDarkeningSupported = { throw UnsupportedOperationException("no webkit glue") },
            setAlgorithmicDarkeningAllowed = { _, _ -> setterInvoked = true },
        )
        assertEquals(fallbackSurface.toArgb(), backgroundArgbOf(webView))
        assertFalse(setterInvoked)

        val publicSurface = Color(0xFF20242A)
        applyThemedWebViewSurface(webView, publicSurface, isDark = true)
        assertEquals(publicSurface.toArgb(), backgroundArgbOf(webView))
    }

    @Test
    fun slurlWebViewAppliesAndUpdatesThemedSurfaceAcrossDarkLightAndVoidWithoutRecreating() {
        val dark = darkPalette()
        val light = lightPalette()
        val standard = standardLayout()
        val voidPack = voidLayout()

        val gridKey = GridCacheKey.fromGrid(Grid.AGNI)
        val backend = FakeWebViewProfileBackend(multiProfileSupported = true)
        val storage = GridWebViewStorageManager(
            initialGridKey = gridKey,
            backend = backend,
            mainThreadExecutor = { it.run() },
        )

        var activePalette by mutableStateOf(dark)
        var activeLayout by mutableStateOf(standard)
        var observedSurface by mutableStateOf(Color.Unspecified)
        var observedIsLight by mutableStateOf(true)

        composeRule.setContent {
            LinkpointTheme(palette = activePalette, layout = activeLayout) {
                observedSurface = MaterialTheme.colorScheme.surface
                observedIsLight = LocalLinkpoint.current.isLight
                SlurlWebView(
                    url = "https://secondlife.com/destinations",
                    reloadKey = "theme-surface-test",
                    gridCacheKey = gridKey,
                    webViewStorage = storage,
                    onSlurlSelected = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, backend.boundProfiles.size)
        val webView = backend.boundProfiles.single().first
        assertFalse("Dark palette should resolve isLight = false", observedIsLight)
        assertEquals(observedSurface.toArgb(), backgroundArgbOf(webView))
        assertEquals("https://secondlife.com/destinations", shadowOf(webView).lastLoadedUrl)

        // Switch to light palette: background updates in-place without recreating or reloading WebView.
        composeRule.runOnUiThread {
            activePalette = light
        }
        composeRule.waitForIdle()

        assertTrue("Light palette on standard layout should resolve isLight = true", observedIsLight)
        assertEquals(1, backend.boundProfiles.size)
        assertSame(webView, backend.boundProfiles.single().first)
        assertFalse(shadowOf(webView).wasDestroyCalled())
        assertEquals(observedSurface.toArgb(), backgroundArgbOf(webView))

        // Switch to void layout with light palette: forceVoid makes surface dark and isLight = false.
        composeRule.runOnUiThread {
            activeLayout = voidPack
        }
        composeRule.waitForIdle()

        assertFalse("Void layout must override light palette to dark (isLight = false)", observedIsLight)
        assertEquals(1, backend.boundProfiles.size)
        assertSame(webView, backend.boundProfiles.single().first)
        assertFalse(shadowOf(webView).wasDestroyCalled())
        assertEquals(observedSurface.toArgb(), backgroundArgbOf(webView))
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, webView.settings.mixedContentMode)
    }

    @Test
    fun sharedMediaWebViewCanvasAppliesAndUpdatesThemedSurfaceAcrossDarkLightAndVoidWithoutRecreating() {
        val dark = darkPalette()
        val light = lightPalette()
        val standard = standardLayout()
        val voidPack = voidLayout()

        val readyViews = mutableListOf<WebView>()
        val disposedViews = mutableListOf<WebView>()

        var activePalette by mutableStateOf(dark)
        var activeLayout by mutableStateOf(standard)
        var observedSurface by mutableStateOf(Color.Unspecified)
        var observedIsLight by mutableStateOf(true)

        composeRule.setContent {
            LinkpointTheme(palette = activePalette, layout = activeLayout) {
                observedSurface = MaterialTheme.colorScheme.surface
                observedIsLight = LocalLinkpoint.current.isLight
                SharedMediaWebViewCanvas(
                    url = "https://example.com/media",
                    isMuted = false,
                    gridCacheKey = GridCacheKey.fromGrid(Grid.AGNI),
                    generation = 0,
                    webViewStorage = null,
                    onWebViewReady = { readyViews += it },
                    onWebViewDisposed = { disposedViews += it },
                    onPageTitleChanged = {},
                    onNavStateChanged = { _, _, _ -> },
                    onInterceptNavigation = { false },
                    onError = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, readyViews.size)
        assertTrue(disposedViews.isEmpty())
        val webView = readyViews.single()
        assertFalse("Dark palette should resolve isLight = false", observedIsLight)
        assertEquals(observedSurface.toArgb(), backgroundArgbOf(webView))

        // Switch to light palette: updates surface color without destroying or remounting WebView.
        composeRule.runOnUiThread {
            activePalette = light
        }
        composeRule.waitForIdle()

        assertTrue("Light palette on standard layout should resolve isLight = true", observedIsLight)
        assertEquals(1, readyViews.size)
        assertTrue(disposedViews.isEmpty())
        assertFalse(shadowOf(webView).wasDestroyCalled())
        assertEquals(observedSurface.toArgb(), backgroundArgbOf(webView))

        // Switch to void layout with light palette: forceVoid makes surface dark and isLight = false.
        composeRule.runOnUiThread {
            activeLayout = voidPack
        }
        composeRule.waitForIdle()

        assertFalse("Void layout must override light palette to dark (isLight = false)", observedIsLight)
        assertEquals(1, readyViews.size)
        assertTrue(disposedViews.isEmpty())
        assertFalse(shadowOf(webView).wasDestroyCalled())
        assertEquals(observedSurface.toArgb(), backgroundArgbOf(webView))
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, webView.settings.mixedContentMode)
        assertFalse(webView.settings.allowFileAccess)
        assertFalse(webView.settings.allowContentAccess)
    }
}
