package app.linkpoint.viewer.ui.qr

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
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
import org.robolectric.RuntimeEnvironment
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

    @Test
    fun qrPairingSheetAnnouncesSecretsWarningAssertivelyAndTransfersFocus() {
        var includeSecrets by mutableStateOf(false)
        val endpoint = "https://192.168.1.42:8443/mcp"
        val tls = "9F:4A:2C:8E:1B:7D:3A:0F"

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first { !it.light }) {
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
                    summaryRows = listOf(QrSummaryRow("Endpoint", endpoint)),
                    isSensitive = includeSecrets,
                    copyActionLabel = "Copy Client Config",
                    onCopyClick = {},
                    onDismiss = {},
                    showSecretsToggle = true,
                    includeSecretsChecked = includeSecrets,
                    onIncludeSecretsChange = { includeSecrets = it },
                )
            }
        }

        // Opening warning card sets assertive live region and moves focus to the warning card
        val _ =
            composeRule
                .onNodeWithTag("qr_include_secrets_switch")
                .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ =
            composeRule
                .onNodeWithTag("qr_secrets_warning_card")
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
                .assertIsFocused()

        // Cancelling returns focus to the secrets switch without enabling secrets
        val _ =
            composeRule
                .onNodeWithTag("qr_secrets_warning_cancel")
                .performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(includeSecrets)
        val _ = composeRule.onNodeWithTag("qr_include_secrets_switch").assertIsOff().assertIsFocused()

        // Re-opening and confirming also returns focus to the secrets switch
        val _ =
            composeRule
                .onNodeWithTag("qr_include_secrets_switch")
                .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("qr_secrets_warning_card").assertIsFocused()
        val _ =
            composeRule
                .onNodeWithTag("qr_secrets_warning_confirm")
                .performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(includeSecrets)
        val _ = composeRule.onNodeWithTag("qr_include_secrets_switch").assertIsOn().assertIsFocused()
    }

    @Test
    fun qrPairingSheetAttachesPoliteLiveRegionsToNoticesAndCopyFeedback() {
        var copiedCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first { !it.light }) {
                QrPairingSheet(
                    title = "Share Local Region",
                    qrPayload = null,
                    summaryRows = listOf(QrSummaryRow("Invite Code", "48291037")),
                    isSensitive = true,
                    copyActionLabel = "Copy Invite",
                    onCopyClick = { copiedCount += 1 },
                    onDismiss = {},
                )
            }
        }

        // Encode error fallback announces politely
        val _ =
            composeRule
                .onNodeWithTag("qr_encode_error")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        // Screen-capture notice announces politely with merged descendants
        val secureNoticeNode = composeRule.onNodeWithTag("qr_secure_notice").assertIsDisplayed().fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, secureNoticeNode.config[SemanticsProperties.LiveRegion])
        assertTrue(secureNoticeNode.config.isMergingSemanticsOfDescendants)

        // Copy button must NOT have a live region before the user taps copy
        val copyBefore =
            composeRule
                .onNodeWithTag("qr_sheet_copy_button")
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertFalse(SemanticsProperties.LiveRegion in copyBefore.config)

        // After tapping copy, copy confirmation announces politely
        val _ =
            composeRule
                .onNodeWithTag("qr_sheet_copy_button")
                .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, copiedCount)
        val _ =
            composeRule
                .onNodeWithTag("qr_sheet_copy_button")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun qrPairingSheetMergesSummaryRowsAndWrapsLongValuesAt200PercentFontScale() {
        val longEndpoint =
            "https://very-long-local-region-hostname.example.internal:8443/mcp/v1/streamable-http/session"
        val longFingerprint =
            "SHA256: 9F:4A:2C:8E:1B:7D:3A:0F:E2:5C:91:B4:6D:88:12:AF:3C:77:D0:19:AB:CD:EF:01"

        RuntimeEnvironment.setFontScale(2.0f)
        try {
            composeRule.setContent {
                val baseDensity = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
                ) {
                    LinkpointTheme(palette = Palettes.ALL.first { !it.light }) {
                        QrPairingSheet(
                            title = "Pair MCP Client",
                            qrPayload = "https://example.com/mcp",
                            summaryRows =
                            listOf(
                                QrSummaryRow("Endpoint", longEndpoint),
                                QrSummaryRow("TLS Fingerprint", longFingerprint),
                            ),
                            isSensitive = false,
                            copyActionLabel = "Copy Client Config",
                            onCopyClick = {},
                            onDismiss = {},
                        )
                    }
                }
            }

            // Verify each summary row merges label and value descendants for TalkBack
            val summaryCardBounds =
                composeRule
                    .onNodeWithTag("qr_summary_card")
                    .performScrollTo()
                    .assertIsDisplayed()
                    .fetchSemanticsNode()
                    .boundsInRoot

            val expectedRows =
                listOf(
                    "qr_summary_row_0" to ("Endpoint" to longEndpoint),
                    "qr_summary_row_1" to ("TLS Fingerprint" to longFingerprint),
                )
            for ((rowTag, pair) in expectedRows) {
                val (expectedLabel, expectedValue) = pair
                val mergedRow =
                    composeRule
                        .onNodeWithTag(rowTag)
                        .performScrollTo()
                        .assertIsDisplayed()
                        .fetchSemanticsNode()
                assertTrue(mergedRow.config.isMergingSemanticsOfDescendants)
                val mergedTexts = mergedRow.config[SemanticsProperties.Text].map { it.text }
                assertEquals(listOf(expectedLabel, expectedValue), mergedTexts)

                val unmergedChildren =
                    composeRule
                        .onNodeWithTag(rowTag, useUnmergedTree = true)
                        .fetchSemanticsNode()
                        .children
                assertEquals(2, unmergedChildren.size)
                val labelNode = unmergedChildren[0]
                val valueNode = unmergedChildren[1]

                // Stacked vertical layout: value sits below label and stays within card width
                assertTrue(
                    "Expected $rowTag value (top=${valueNode.boundsInRoot.top}) below label (bottom=${labelNode.boundsInRoot.bottom})",
                    valueNode.boundsInRoot.top >= labelNode.boundsInRoot.bottom,
                )
                assertTrue(valueNode.boundsInRoot.left >= summaryCardBounds.left)
                assertTrue(valueNode.boundsInRoot.right <= summaryCardBounds.right)

                // Verify unbounded wrapping and no ellipsis clipping at 200% font scale
                val layouts = mutableListOf<TextLayoutResult>()
                val layoutAction = valueNode.config[SemanticsActions.GetTextLayoutResult].action
                assertNotNull(layoutAction)
                assertTrue(layoutAction!!.invoke(layouts))
                val layout = layouts.first()
                assertEquals(Int.MAX_VALUE, layout.layoutInput.maxLines)
                assertTrue(layout.layoutInput.softWrap)
                assertTrue(layout.layoutInput.overflow != TextOverflow.Ellipsis)
                assertFalse(layout.isLineEllipsized(0))
                assertTrue(
                    "Expected 200% font scale inside bottom sheet dialog, got ${layout.layoutInput.density.fontScale}",
                    layout.layoutInput.density.fontScale >= 2.0f,
                )
            }
        } finally {
            RuntimeEnvironment.setFontScale(1.0f)
        }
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
