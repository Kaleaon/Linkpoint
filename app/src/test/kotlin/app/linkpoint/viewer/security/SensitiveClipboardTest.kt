package app.linkpoint.viewer.security

import android.content.ClipDescription
import android.os.Build
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class SensitiveClipboardTest {
    @Test
    fun sensitiveClipOnApi33PlusSetsExtraIsSensitive() {
        val clip =
            SensitiveClipboard.newPlainText(
                label = "Bearer Token",
                text = "secret-token-value",
                isSensitive = true,
                sdkInt = Build.VERSION_CODES.TIRAMISU,
            )

        assertEquals("Bearer Token", clip.description.label.toString())
        assertEquals("secret-token-value", clip.getItemAt(0).text.toString())
        val extras = clip.description.extras
        assertNotNull(extras)
        assertTrue(extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false))
    }

    @Test
    fun sensitiveClipOnApi29To32SetsLegacySensitiveExtra() {
        for (apiLevel in listOf(Build.VERSION_CODES.Q, Build.VERSION_CODES.S_V2)) {
            val clip =
                SensitiveClipboard.newPlainText(
                    label = "Local region invite code",
                    text = "INVITE-1234",
                    isSensitive = true,
                    sdkInt = apiLevel,
                )

            assertEquals("Local region invite code", clip.description.label.toString())
            assertEquals("INVITE-1234", clip.getItemAt(0).text.toString())
            val extras = clip.description.extras
            assertNotNull(extras)
            assertTrue(extras!!.getBoolean("android.content.extra.IS_SENSITIVE", false))
        }
    }

    @Test
    fun nonSensitiveClipOmitsExtras() {
        val explicitFalse =
            SensitiveClipboard.newPlainText(
                label = "MCP URL",
                text = "http://127.0.0.1:8765/mcp",
                isSensitive = false,
            )
        val defaultClip =
            SensitiveClipboard.newPlainText(
                label = "TLS SHA-256 Fingerprint",
                text = "AA:BB:CC",
            )

        assertEquals("MCP URL", explicitFalse.description.label.toString())
        assertEquals("http://127.0.0.1:8765/mcp", explicitFalse.getItemAt(0).text.toString())
        assertNull(explicitFalse.description.extras)

        assertEquals("TLS SHA-256 Fingerprint", defaultClip.description.label.toString())
        assertEquals("AA:BB:CC", defaultClip.getItemAt(0).text.toString())
        assertNull(defaultClip.description.extras)
    }

    @Test
    fun publicApiMarksSensitiveOnRuntimeApi35() {
        val clip =
            SensitiveClipboard.newPlainText(
                label = "Relay Registration Token",
                text = "relay-secret",
                isSensitive = true,
            )

        val extras = clip.description.extras
        assertNotNull(extras)
        assertTrue(extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false))
    }
}
