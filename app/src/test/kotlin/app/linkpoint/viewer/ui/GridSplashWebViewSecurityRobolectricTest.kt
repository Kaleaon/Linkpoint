package app.linkpoint.viewer.ui

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.net.toUri
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class GridSplashWebViewSecurityRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun fakeRequest(url: String, isMainFrame: Boolean = false): WebResourceRequest = object : WebResourceRequest {
        override fun getUrl(): Uri = url.toUri()
        override fun isForMainFrame(): Boolean = isMainFrame
        override fun isRedirect(): Boolean = false
        override fun hasGesture(): Boolean = false
        override fun getMethod(): String = "GET"
        override fun getRequestHeaders(): Map<String, String> = emptyMap()
    }

    @Test
    fun interceptSplashWebViewRequestReturns403ForBlockedTargetsAndNullForPublicHosts() {
        val policy = EndpointPolicy.withResolver(allowsLocal = false) { host ->
            when (host) {
                "viewer-splash.secondlife.com" -> listOf(
                    InetAddress.getByAddress(host, byteArrayOf(93, 184.toByte(), 216.toByte(), 34)),
                )

                "internal.example.test" -> listOf(
                    InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)),
                )

                else -> throw UnknownHostException(host)
            }
        }

        assertNull(interceptSplashWebViewRequest("https://viewer-splash.secondlife.com/index.html", policy))

        val blockedTargets = listOf(
            "https://127.0.0.1:8443/probe",
            "https://169.254.169.254/latest/meta-data/",
            "https://192.168.1.1/admin",
            "https://localhost:8443/probe",
            "https://[::1]:8443/probe",
            "https://internal.example.test/beacon",
            "https://dns-fail.example.invalid/script.js",
            "http://viewer-splash.secondlife.com/insecure.js",
        )
        for (target in blockedTargets) {
            val response = interceptSplashWebViewRequest(target, policy)
            assertNotNull("Expected 403 WebResourceResponse for $target", response)
            assertEquals(403, response?.statusCode)
            assertEquals("Forbidden", response?.reasonPhrase)
            assertEquals(0, response?.data?.readBytes()?.size)
        }
    }

    @Test
    fun slurlWebViewClientShouldInterceptRequestBlocksNonPublicSubresources() {
        var attachedWebView: WebView? = null
        composeRule.setContent {
            MaterialTheme {
                SlurlWebView(
                    url = "https://viewer-splash.secondlife.com/",
                    reloadKey = "ssrf-guard-test",
                    onSlurlSelected = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        composeRule.waitForIdle()

        val root = composeRule.activity.window.decorView
        fun findWebView(view: android.view.View): WebView? {
            if (view is WebView) return view
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) {
                    val found = findWebView(view.getChildAt(i))
                    if (found != null) return found
                }
            }
            return null
        }
        attachedWebView = findWebView(root)
        assertNotNull("Expected SlurlWebView to mount a WebView", attachedWebView)

        val client = shadowOf(attachedWebView).webViewClient
        assertNotNull("Expected SlurlWebView to attach a WebViewClient", client)

        for (target in listOf(
            "https://127.0.0.1:8443/probe",
            "https://169.254.169.254/latest/meta-data/",
            "https://192.168.1.1/admin",
            "https://localhost:8443/probe",
            "https://[::1]:8443/probe",
            "http://viewer-splash.secondlife.com/sub.js",
        )) {
            val response = client.shouldInterceptRequest(attachedWebView, fakeRequest(target))
            assertNotNull("Expected shouldInterceptRequest to block $target", response)
            assertEquals(403, response?.statusCode)
        }
    }
}
