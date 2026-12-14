package app.linkpoint.viewer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ParcelMediaExternalUrlTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/$relativePath"),
            File("app/src/main/kotlin/$relativePath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun allowsPublicHttpAndHttpsUrlsAndTrimsWhitespace() {
        assertEquals(
            "https://example.com/media/page",
            validatedExternalParcelMediaUrl("https://example.com/media/page"),
        )
        assertEquals(
            "http://example.com:8080/stream?id=42",
            validatedExternalParcelMediaUrl("http://example.com:8080/stream?id=42"),
        )
        assertEquals(
            "HTTPS://EXAMPLE.COM/watch",
            validatedExternalParcelMediaUrl("  HTTPS://EXAMPLE.COM/watch \t\n"),
        )
        assertEquals(
            "https://93.184.216.34/video",
            validatedExternalParcelMediaUrl("https://93.184.216.34/video"),
        )
    }

    @Test
    fun rejectsBlankAndMalformedUrls() {
        val invalid = listOf(
            "",
            "   ",
            "not a url",
            "https://",
            "https:///path-only",
            "https://example.com/has space",
            "https://user:pass@example.com/private",
        )
        for (url in invalid) {
            assertNull("Expected malformed/blank URL to be rejected: $url", validatedExternalParcelMediaUrl(url))
        }
    }

    @Test
    fun rejectsNonHttpAndDangerousSchemes() {
        val dangerous = listOf(
            "tel:+15551234567",
            "sms:+15551234567",
            "mailto:resident@example.com",
            "file:///etc/passwd",
            "content://app.linkpoint.viewer.fileprovider/secret",
            "secondlife://Region/128/128/25",
            "javascript:alert(1)",
            "intent://scan/#Intent;scheme=zxing;package=com.google.zxing.client.android;end",
            "ftp://example.com/archive.zip",
            "  tel:+15551234567  ",
        )
        for (url in dangerous) {
            assertNull("Expected unsafe scheme to be rejected: $url", validatedExternalParcelMediaUrl(url))
        }
    }

    @Test
    fun rejectsLoopbackPrivateAndLocalNetworkHosts() {
        val nonPublic = listOf(
            "http://localhost/admin",
            "https://sub.localhost/admin",
            "http://printer.local/status",
            "http://127.0.0.1/internal",
            "https://127.0.0.1:8443/api",
            "http://10.0.0.1/router",
            "http://172.16.0.1/panel",
            "http://192.168.1.1/config",
            "http://169.254.169.254/latest/meta-data/",
            "http://100.64.0.1/cgnat",
            "http://0.0.0.0/",
            "http://[::1]/loopback",
            "http://[fc00::1]/ula",
            "http://[fe80::1]/link-local",
        )
        for (url in nonPublic) {
            assertNull("Expected non-public host to be rejected: $url", validatedExternalParcelMediaUrl(url))
        }
    }

    @Test
    fun soundScreenGatesExternalParcelMediaIntentOnValidatedUrl() {
        val src = readAppSource("app/linkpoint/viewer/ui/SoundScreen.kt")
        assertTrue(
            "SoundScreen must validate parcel media URLs with validatedExternalParcelMediaUrl",
            src.contains("val externalUrl = validatedExternalParcelMediaUrl(media.url)"),
        )
        assertTrue(
            "SoundScreen must re-validate parcel media URLs inside the Open externally onClick handler",
            src.contains("val safeUrl = validatedExternalParcelMediaUrl(media.url)"),
        )
        assertFalse(
            "SoundScreen must not pass raw media.url.toUri() directly to an external ACTION_VIEW intent",
            src.contains("media.url.toUri()"),
        )
    }
}
