package app.linkpoint.viewer.ui.qr

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import app.linkpoint.core.tools.McpTransport
import app.linkpoint.core.tools.PairingPayload
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import android.graphics.Color as AndroidColor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w420dp-h900dp")
class QrPairingTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun qrCodeCodecRoundTripsSlurlLocalRegionAndMcpPayloads() {
        val payloads =
            listOf(
                PairingPayloadCodec.encodeSlurl("Ahern Plaza", 128, 64, 30)!!,
                PairingPayloadCodec.encodeLocalRegion("http://192.168.1.42:9000/", "48291037")!!,
                PairingPayloadCodec.encodeMcp(
                    endpointUrl = "https://192.168.1.42:8443/mcp",
                    transport = McpTransport.STREAMABLE_HTTP,
                    tlsFingerprintSha256 = "9F:4A:2C:8E:1B:7D:3A:0F",
                    bearerToken = "secret-token",
                    includeSecrets = false,
                )!!,
            )

        for (payload in payloads) {
            val matrix = QrCodeCodec.encodeQrMatrix(payload)
            assertNotNull("Expected QR matrix for $payload", matrix)
            val bitmap = renderMatrixToBitmap(matrix!!, modulePx = 6, quietZoneModules = 4)
            try {
                val decoded = QrCodeCodec.decodeQrFromBitmap(bitmap)
                assertEquals(payload, decoded)
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test
    fun qrPairingSheetDefaultsSecretsOffRequiresWarningAndTogglesFlagSecure() {
        var showSheet by mutableStateOf(true)
        var includeSecrets by mutableStateOf(false)
        val endpoint = "https://192.168.1.42:8443/mcp"
        val tls = "9F:4A:2C:8E:1B:7D:3A:0F"

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first { !it.light }) {
                if (showSheet) {
                    val payload =
                        PairingPayloadCodec.encodeMcp(
                            endpointUrl = endpoint,
                            transport = McpTransport.STREAMABLE_HTTP,
                            tlsFingerprintSha256 = tls,
                            bearerToken = "keystore-bearer-token",
                            includeSecrets = includeSecrets,
                        )
                    QrPairingSheet(
                        title = "Pair MCP Client",
                        qrPayload = payload,
                        summaryRows = listOf(QrSummaryRow("Endpoint", endpoint), QrSummaryRow("TLS", "SHA256: $tls")),
                        isSensitive = includeSecrets,
                        copyActionLabel = "Copy Client Config",
                        onCopyClick = {},
                        onDismiss = { showSheet = false },
                        showSecretsToggle = true,
                        includeSecretsChecked = includeSecrets,
                        onIncludeSecretsChange = { includeSecrets = it },
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("qr_white_quiet_zone").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("qr_matrix_canvas").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("qr_include_secrets_switch").assertIsOff()

        // Default state: not sensitive -> FLAG_SECURE not set
        assertFalse(hasFlagSecure())

        // Tapping toggle opens explicit warning card rather than immediately embedding secrets
        val _ =
            composeRule
                .onNodeWithTag("qr_include_secrets_switch")
                .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("qr_secrets_warning_confirm").performScrollTo().assertIsDisplayed()
        assertFalse(includeSecrets)

        // Confirming enables secrets and sets FLAG_SECURE
        val _ =
            composeRule
                .onNodeWithTag("qr_secrets_warning_confirm")
                .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(includeSecrets)
        val _ = composeRule.onNodeWithTag("qr_include_secrets_switch").performScrollTo().assertIsOn()
        val _ = composeRule.onNodeWithTag("qr_secure_notice").performScrollTo().assertIsDisplayed()
        assertTrue(hasFlagSecure())

        // Dismissing restores FLAG_SECURE cleanly
        composeRule.runOnUiThread { showSheet = false }
        composeRule.waitForIdle()
        assertFalse(hasFlagSecure())
    }

    @Test
    fun qrPairingSheetRendersAcrossLightPaletteAndSetsFlagSecureForLocalRegion() {
        var showSheet by mutableStateOf(true)
        val qrPayload = PairingPayloadCodec.encodeLocalRegion("http://192.168.1.42:9000/", "48291037")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first { it.light }) {
                if (showSheet) {
                    QrPairingSheet(
                        title = "Share Local Region",
                        qrPayload = qrPayload,
                        summaryRows =
                        listOf(
                            QrSummaryRow("Login URL", "http://192.168.1.42:9000/"),
                            QrSummaryRow("Invite Code", "48291037"),
                        ),
                        isSensitive = true,
                        copyActionLabel = "Copy Invite",
                        onCopyClick = {},
                        onDismiss = { showSheet = false },
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("qr_white_quiet_zone").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("qr_secure_notice").assertIsDisplayed()
        assertTrue(hasFlagSecure())

        composeRule.runOnUiThread { showSheet = false }
        composeRule.waitForIdle()
        assertFalse(hasFlagSecure())
    }

    @Test
    fun nonGmsDeviceShowsPhotoPickerFallbackDialogWithoutCrashing() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first { !it.light }) {
                val launchScanner =
                    rememberQrScannerLauncher(
                        onPayloadScanned = {},
                        onScanError = {},
                        gmsAvailabilityChecker = GmsAvailabilityChecker { false },
                    )
                Button(
                    onClick = launchScanner,
                    modifier = Modifier.testTag("trigger_scan"),
                ) {
                    Text("Scan QR")
                }
            }
        }

        val _ = composeRule.onNodeWithTag("trigger_scan").performClick()
        val _ = composeRule.onNodeWithTag("qr_fallback_dialog_body").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("qr_fallback_choose_image_button").assertIsDisplayed()
    }

    @Test
    fun scannedLocalRegionConfirmDialogRequiresExplicitConfirmation() {
        var confirmed = false
        val payload = PairingPayload.LocalRegion("http://10.0.0.12:9000/", "12345678", "Studio Sim")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first { !it.light }) {
                ScannedLocalRegionConfirmDialog(
                    payload = payload,
                    onConfirm = { confirmed = true },
                    onDismiss = {},
                )
            }
        }

        assertFalse(confirmed)
        val _ = composeRule.onNodeWithTag("qr_local_region_confirm_button").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("qr_local_region_confirm_button").performClick()
        assertTrue(confirmed)
    }

    private fun hasFlagSecure(): Boolean {
        val flags = composeRule.activity.window.attributes.flags
        return (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
    }

    private fun renderMatrixToBitmap(
        matrix: QrMatrix,
        modulePx: Int,
        quietZoneModules: Int,
    ): Bitmap {
        val totalModules = matrix.size + quietZoneModules * 2
        val dim = totalModules * modulePx
        val bitmap = Bitmap.createBitmap(dim, dim, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(AndroidColor.WHITE)
        for (y in 0 until matrix.size) {
            for (x in 0 until matrix.size) {
                if (matrix[x, y]) {
                    val left = (x + quietZoneModules) * modulePx
                    val top = (y + quietZoneModules) * modulePx
                    for (dy in 0 until modulePx) {
                        for (dx in 0 until modulePx) {
                            bitmap.setPixel(left + dx, top + dy, AndroidColor.BLACK)
                        }
                    }
                }
            }
        }
        return bitmap
    }
}
