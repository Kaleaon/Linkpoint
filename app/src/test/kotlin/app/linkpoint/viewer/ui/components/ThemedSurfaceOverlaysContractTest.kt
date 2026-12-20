package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.QuickReplySendResult
import app.linkpoint.viewer.QuickReplyToastCandidate
import app.linkpoint.viewer.QuickReplyToastContext
import app.linkpoint.viewer.QuickReplyToastController
import app.linkpoint.viewer.QuickReplyToastKind
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.ShadowPolicy
import app.linkpoint.viewer.theme.buildLinkpointColorScheme
import app.linkpoint.viewer.theme.buildLinkpointExtraColors
import app.linkpoint.viewer.ui.PrivacyShieldScreenshotBanner
import app.linkpoint.viewer.ui.RegionRestartCountdownBadge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ThemedSurfaceOverlaysContractTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun themedSurfaceShadowElevationZeroesForShaderBackdropAndShadowPolicyNoneAcrossAllPacks() {
        val palette = Palettes.ALL.first()
        for (pack in LayoutPacks.ALL) {
            val scheme = buildLinkpointColorScheme(palette, pack)
            val extra = buildLinkpointExtraColors(palette, pack)
            val look = LookResolver.resolve(pack, scheme, extra)
            val expectedNonShader = if (look.shadowPolicy == ShadowPolicy.NONE) 0.dp else 8.dp

            assertEquals(
                "${pack.key}: useShaderBackdrop=true must always zero shadowElevation",
                0.dp,
                resolveThemedSurfaceShadowElevation(
                    look = look,
                    styleElevation = 4.dp,
                    shadowElevation = 8.dp,
                    useShaderBackdrop = true,
                ),
            )
            assertEquals(
                "${pack.key}: shadowPolicy=${look.shadowPolicy} non-shader shadowElevation mismatch",
                expectedNonShader,
                resolveThemedSurfaceShadowElevation(
                    look = look,
                    styleElevation = 4.dp,
                    shadowElevation = 8.dp,
                    useShaderBackdrop = false,
                ),
            )
        }
    }

    @Test
    fun themedSurfaceStyleMeetsWcagAaAcrossAll64PalettesBy21LayoutPacks() {
        assertEquals(64, Palettes.ALL.size)
        assertEquals(21, LayoutPacks.ALL.size)

        for (palette in Palettes.ALL) {
            for (pack in LayoutPacks.ALL) {
                val scheme = buildLinkpointColorScheme(palette, pack)
                val extra = buildLinkpointExtraColors(palette, pack)
                val look = LookResolver.resolve(pack, scheme, extra)

                for (role in ThemedSurfaceRole.entries) {
                    val style = resolveThemedSurfaceStyle(
                        look = look,
                        colorScheme = scheme,
                        role = role,
                    )
                    val bgRef = when {
                        style.containerColor == Color.Transparent -> scheme.surface
                        style.containerColor.alpha < 1f -> style.containerColor.compositeOver(scheme.surface)
                        else -> style.containerColor
                    }
                    val label = "${palette.key} x ${pack.key} [$role]"
                    val textContrast = ColorContrast.contrastRatio(style.contentColor, bgRef)
                    assertTrue(
                        "$label content contrast ${"%.2f".format(textContrast)}:1 < 4.5:1",
                        textContrast >= ColorContrast.WCAG_AA_TEXT - 0.01,
                    )
                }
            }
        }
    }

    @Test
    fun quickReplyToastHostHonorsApplyTopInsetPaddingFalseWithoutDoubleHorizontalPadding() {
        val controller = QuickReplyToastController()
        val nowMs = System.currentTimeMillis()
        val _ = controller.offer(
            candidate = QuickReplyToastCandidate(
                kind = QuickReplyToastKind.PRIVATE_IM,
                conversationKey = "im:11111111-1111-1111-1111-111111111111",
                senderId = "sender-1",
                messageTimestampMs = nowMs,
            ),
            title = "Ada Lovelace",
            text = "Meet at the plaza?",
            context = QuickReplyToastContext(nowMs = nowMs, appInForeground = true, doNotDisturb = false),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink"), layout = LayoutPacks.POLISHED) {
                Box(modifier = Modifier.width(360.dp)) {
                    QuickReplyToastHost(
                        controller = controller,
                        onSend = { _, _ -> QuickReplySendResult.Sent },
                        onOpen = {},
                        applyTopInsetPadding = false,
                    )
                }
            }
        }

        val card = composeRule.onNodeWithTag("quick_reply_toast_im:11111111-1111-1111-1111-111111111111")
        val _ = card.assertIsDisplayed()
        val bounds = card.getUnclippedBoundsInRoot()
        assertEquals(
            "applyTopInsetPadding = false should not add extra horizontal screen padding",
            0f,
            bounds.left.value,
            1.5f,
        )
    }

    @Test
    fun quickReplyToastCardStacksActionsBelowInputOnCompactWidthWith48dpTargets() {
        val controller = QuickReplyToastController()
        val nowMs = System.currentTimeMillis()
        val key = "im:22222222-2222-2222-2222-222222222222"
        val _ = controller.offer(
            candidate = QuickReplyToastCandidate(
                kind = QuickReplyToastKind.PRIVATE_IM,
                conversationKey = key,
                senderId = "sender-2",
                messageTimestampMs = nowMs,
            ),
            title = "Ada Lovelace",
            text = "Checking compact phone layout",
            context = QuickReplyToastContext(nowMs = nowMs, appInForeground = true, doNotDisturb = false),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink"), layout = LayoutPacks.POLISHED) {
                Box(modifier = Modifier.width(320.dp)) {
                    QuickReplyToastHost(
                        controller = controller,
                        onSend = { _, _ -> QuickReplySendResult.Sent },
                        onOpen = {},
                        applyTopInsetPadding = false,
                    )
                }
            }
        }

        val inputNode = composeRule.onNodeWithTag("quick_reply_field_$key")
        val openNode = composeRule.onNodeWithTag("quick_reply_open_$key")
        val sendNode = composeRule.onNodeWithTag("quick_reply_send_$key")

        val _ = inputNode.assertIsDisplayed()
        val _ = openNode.assertIsDisplayed()
        val _ = sendNode.assertIsDisplayed()
        val _ = openNode.assertHeightIsAtLeast(48.dp)
        val _ = sendNode.assertHeightIsAtLeast(48.dp)

        val inputBounds = inputNode.getUnclippedBoundsInRoot()
        val openBounds = openNode.getUnclippedBoundsInRoot()
        val sendBounds = sendNode.getUnclippedBoundsInRoot()

        assertTrue(
            "Compact width (320dp) should stack Open button below input (open.top=${openBounds.top}, input.bottom=${inputBounds.bottom})",
            openBounds.top >= inputBounds.bottom - 1.dp,
        )
        assertTrue(
            "Compact width (320dp) should stack Send button below input (send.top=${sendBounds.top}, input.bottom=${inputBounds.bottom})",
            sendBounds.top >= inputBounds.bottom - 1.dp,
        )
    }

    @Test
    fun migratedOverlaysRenderAcrossShadowPolicyAndShaderPacks() {
        val packs = listOf(
            LayoutPacks.METRO, // ShadowPolicy.NONE
            LayoutPacks.WIN95, // BEVEL
            LayoutPacks.LIQUID_GLASS, // FROSTED shader
            LayoutPacks.FRUTIGER_AERO, // GLOSS shader
        )
        val activePack = androidx.compose.runtime.mutableStateOf(packs.first())

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink"), layout = activePack.value) {
                PrivacyShieldScreenshotBanner(
                    onEnablePrivacyShield = {},
                    onDismiss = {},
                )
                RegionRestartCountdownBadge(
                    remainingSeconds = 95L,
                    testTagName = "region_restart_countdown_badge",
                )
            }
        }

        for (pack in packs) {
            composeRule.runOnIdle { activePack.value = pack }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("privacy_shield_screenshot_banner").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("region_restart_countdown_badge").assertIsDisplayed()
        }
    }
}
