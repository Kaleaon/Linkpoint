package app.linkpoint.viewer.ui

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.net.ParcelMediaHttpGuard
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * Behavioral Robolectric security tests for Shared Media WebView hardening:
 * strict TLS (`MIXED_CONTENT_NEVER_ALLOW`), geolocation/file/content access disabled,
 * navigation scheme/IP blocking, and `shouldInterceptRequest` public-only DNS enforcement.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class SharedMediaWebViewSecurityRobolectricTest {

    private fun fakeRequest(url: String, isMainFrame: Boolean): WebResourceRequest = object : WebResourceRequest {
        override fun getUrl(): Uri = url.toUri()
        override fun isForMainFrame(): Boolean = isMainFrame
        override fun isRedirect(): Boolean = false
        override fun hasGesture(): Boolean = true
        override fun getMethod(): String = "GET"
        override fun getRequestHeaders(): Map<String, String> = emptyMap()
    }

    private fun buildTestPublicOnlyDns(): Dns {
        val fakeRecords = mapOf(
            "loopback4.example" to listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))),
            "loopback6.example" to listOf(InetAddress.getByAddress(ByteArray(16).apply { this[15] = 1 })),
            "rfc1918-10.example" to listOf(InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1))),
            "rfc1918-172.example" to listOf(InetAddress.getByAddress(byteArrayOf(172.toByte(), 16, 0, 1))),
            "rfc1918-192.example" to listOf(InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 1))),
            "linklocal4.example" to listOf(InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()))),
            "cgnat.example" to listOf(InetAddress.getByAddress(byteArrayOf(100, 64, 0, 1))),
            "ula6.example" to listOf(InetAddress.getByAddress(byteArrayOf(0xFD.toByte(), 0x12, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1))),
            "multicast4.example" to listOf(InetAddress.getByAddress(byteArrayOf(224.toByte(), 0, 0, 1))),
            "mixed.example" to listOf(
                InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34)),
                InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 0, 5)),
            ),
            "public4.example" to listOf(InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))),
            "public6.example" to listOf(
                InetAddress.getByAddress(
                    byteArrayOf(0x26, 0x06, 0x47, 0x00, 0x47, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0x11, 0x11),
                ),
            ),
        )
        return ParcelMediaHttpGuard.PublicOnlyDns(
            delegate = Dns { host -> fakeRecords[host] ?: throw UnknownHostException(host) },
        )
    }

    @Test
    fun configureSharedMediaWebViewEnforcesNeverAllowMixedContentAndDisablesFileAccess() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val webView = WebView(app)
        configureSharedMediaWebView(webView)

        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, webView.settings.mixedContentMode)
        assertFalse(webView.settings.allowFileAccess)
        assertFalse(webView.settings.allowContentAccess)
    }

    @Test
    fun shouldOverrideUrlLoadingBlocksDataFileAndNonPublicNavigations() {
        val errors = mutableListOf<SharedMediaStatus>()
        val forwarded = mutableListOf<String>()
        val client = SharedMediaWebViewClient(
            dns = buildTestPublicOnlyDns(),
            onInterceptNavigation = { url ->
                forwarded += url
                false
            },
            onError = { status -> errors += status },
        )

        val blockedNavigations = listOf(
            "data:text/html,<script>fetch('http://127.0.0.1')</script>",
            "file:///etc/passwd",
            "about:srcdoc",
            "javascript:alert(1)",
            "http://127.0.0.1/secret",
            "http://localhost/admin",
            "http://192.168.1.1/router",
            "http://10.0.0.1/internal",
            "http://169.254.169.254/latest/meta-data/",
            "http://[::1]/",
        )
        for (url in blockedNavigations) {
            assertTrue(
                "Expected shouldOverrideUrlLoading to block $url",
                client.shouldOverrideUrlLoading(null, fakeRequest(url, isMainFrame = true)),
            )
        }
        assertTrue("Blocked navigations must not forward to session", forwarded.isEmpty())
        assertEquals(blockedNavigations.size, errors.size)
        for (status in errors) {
            assertEquals(SharedMediaStatusKind.POLICY_NOTICE, status.kind)
            assertFalse("Policy blocks must not be retryable", status.isRetryable)
            assertTrue(
                "Expected localized scheme or non-public address error resource",
                status.message.resId == R.string.world_shared_media_error_unsupported_scheme ||
                    status.message.resId == R.string.world_shared_media_error_non_public_address,
            )
        }

        assertFalse(client.shouldOverrideUrlLoading(null, fakeRequest("https://public4.example/kiosk", isMainFrame = true)))
        assertFalse(client.shouldOverrideUrlLoading(null, fakeRequest("about:blank", isMainFrame = true)))
        assertEquals(listOf("https://public4.example/kiosk", "about:blank"), forwarded)
    }

    @Test
    fun onRenderProcessGoneInvokesCallbackAndEmitsFatalRecoveryStatus() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val webView = WebView(app)
        var crashedView: WebView? = null
        val statuses = mutableListOf<SharedMediaStatus>()
        val client = SharedMediaWebViewClient(
            dns = buildTestPublicOnlyDns(),
            onError = { statuses += it },
            onRenderProcessGoneCallback = { crashedView = it },
        )

        assertTrue(client.onRenderProcessGone(webView, null))
        assertTrue("Expected onRenderProcessGoneCallback to receive crashed WebView", crashedView === webView)
        assertEquals(1, statuses.size)
        val status = statuses.single()
        assertEquals(SharedMediaStatusKind.FATAL_CANVAS_RECOVERY, status.kind)
        assertEquals(SharedMediaRecoveryTarget.WEBVIEW_REMOUNT, status.recoveryTarget)
        assertTrue(status.isFatalCanvas)
        assertTrue(status.isRetryable)
        assertEquals(R.string.world_shared_media_recovery_webview_title, status.title?.resId)
        assertEquals(R.string.world_shared_media_recovery_webview_body, status.message.resId)
    }

    @Test
    fun onReceivedErrorEmitsRetryableBannerErrorOnlyForMainFrame() {
        val statuses = mutableListOf<SharedMediaStatus>()
        val client = SharedMediaWebViewClient(
            dns = buildTestPublicOnlyDns(),
            onError = { statuses += it },
        )

        client.onReceivedError(null, fakeRequest("https://public4.example/sub.js", isMainFrame = false), null)
        assertTrue("Subresource errors should not trigger main-frame banner", statuses.isEmpty())

        client.onReceivedError(null, fakeRequest("https://public4.example/page", isMainFrame = true), null)
        assertEquals(1, statuses.size)
        val status = statuses.single()
        assertEquals(SharedMediaStatusKind.RETRYABLE_BANNER_ERROR, status.kind)
        assertEquals(SharedMediaRecoveryTarget.RELOAD_CURRENT, status.recoveryTarget)
        assertTrue(status.isRetryable)
        assertFalse(status.isFatalCanvas)
        assertEquals(R.string.world_shared_media_error_page_load_failed, status.message.resId)
    }

    @Test
    fun shouldInterceptRequestReturns403ForNonHttpSchemesAndNonPublicDnsMainAndSubresources() {
        val client = SharedMediaWebViewClient(dns = buildTestPublicOnlyDns())

        val blockedTargets = listOf(
            "data:text/html,<h1>untrusted</h1>",
            "file:///etc/passwd",
            "content://com.android.contacts/data",
            "blob:https://public4.example/1234",
            "http://127.0.0.1/internal",
            "http://localhost/admin",
            "https://loopback4.example/api",
            "https://loopback6.example/api",
            "https://rfc1918-10.example/api",
            "https://rfc1918-172.example/api",
            "https://rfc1918-192.example/api",
            "http://linklocal4.example/latest/meta-data/",
            "https://cgnat.example/internal",
            "https://ula6.example/internal",
            "http://multicast4.example/stream",
            "https://mixed.example/rebind",
            "https://unresolvable.invalid/resource",
        )

        for (url in blockedTargets) {
            for (isMainFrame in listOf(true, false)) {
                val resp = client.shouldInterceptRequest(null, fakeRequest(url, isMainFrame = isMainFrame))
                assertNotNull("Expected 403 WebResourceResponse for $url (mainFrame=$isMainFrame)", resp)
                assertEquals("Expected HTTP 403 for $url", 403, resp!!.statusCode)
                assertEquals("Expected empty body for blocked $url", 0, resp.data.readBytes().size)
            }
        }

        val allowedTargets = listOf(
            "https://public4.example/index.html",
            "http://public4.example/app.js",
            "https://public6.example/style.css",
        )
        for (url in allowedTargets) {
            for (isMainFrame in listOf(true, false)) {
                val resp = client.shouldInterceptRequest(null, fakeRequest(url, isMainFrame = isMainFrame))
                assertNull("Expected null (allow) for public URL $url (mainFrame=$isMainFrame)", resp)
            }
        }
    }
}
