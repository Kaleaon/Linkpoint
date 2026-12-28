package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.CommerceConfirmationDialogDefaults
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedCommerceConfirmationDialog
import app.linkpoint.viewer.ui.components.ThemedDropdownSelector
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedInlineStatusBanner
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class CommerceAccessibilityComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun hasPoliteLiveRegion(): SemanticsMatcher = SemanticsMatcher.expectValue(
        SemanticsProperties.LiveRegion,
        LiveRegionMode.Polite,
    )

    private fun sampleQuote(uploadPrice: Int = 12_500): AssetUploadQuote = AssetUploadQuote(
        assetType = "mesh",
        inventoryType = "object",
        assetTypeCode = 49,
        invTypeCode = 6,
        folderId = UUID.randomUUID(),
        name = "Chair",
        description = "Uploaded from Linkpoint",
        nextOwnerMask = AssetUploadLogic.PERM_MOVE or AssetUploadLogic.PERM_COPY or AssetUploadLogic.PERM_TRANSFER,
        uploaderUrl = "https://sim.example.test/upload/1234",
        uploadPrice = uploadPrice,
        downloadCost = 1.4,
        physicsCost = 0.6,
        serverCost = 0.5,
    )

    @Test
    fun themedInlineStatusBannerExposesPoliteLiveRegionAndActionSlots() {
        var retried = false
        var refreshed = false
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedInlineStatusBanner(
                    message = "Could not load estate covenant",
                    modifier = Modifier.testTag("test_banner"),
                    trailingAction = {
                        ThemedButton(
                            onClick = { refreshed = true },
                            modifier = Modifier.testTag("test_banner_trailing"),
                        ) {
                            Text("Refresh")
                        }
                    },
                    bottomAction = {
                        ThemedButton(
                            onClick = { retried = true },
                            modifier = Modifier.testTag("test_banner_bottom"),
                        ) {
                            Text("Retry")
                        }
                    },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("test_banner")
            .assertIsDisplayed()
            .assert(hasPoliteLiveRegion())
        val _ = composeRule.onNodeWithTag("test_banner_trailing").performClick()
        val _ = composeRule.onNodeWithTag("test_banner_bottom").performClick()
        composeRule.waitForIdle()
        assertTrue(refreshed)
        assertTrue(retried)
    }

    @Test
    fun themedDropdownSelectorExposesGroupLabelRoleExpandedStateAnd48DpHeight() {
        var expanded by mutableStateOf(false)
        var selected by mutableStateOf("Coastal Builders Guild")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedDropdownSelector(
                    label = "Group",
                    selectedValue = selected,
                    expanded = expanded,
                    onExpandedChange = { expanded = it },
                    modifier = Modifier.testTag("buy_land_group_selector"),
                ) {
                    DropdownMenuItem(
                        text = { Text("Bayview Yacht Club") },
                        onClick = {
                            selected = "Bayview Yacht Club"
                            expanded = false
                        },
                    )
                }
            }
        }

        val selector = composeRule.onNodeWithTag("buy_land_group_selector")
        val _ = selector
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Group: Coastal Builders Guild")))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))

        val _ = selector.performClick()
        composeRule.waitForIdle()

        val _ = selector.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        val _ = composeRule.onNodeWithText("Bayview Yacht Club").performClick()
        composeRule.waitForIdle()

        assertEquals("Bayview Yacht Club", selected)
        val _ = selector
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Group: Bayview Yacht Club")))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
    }

    @Test
    fun serverFeeQuoteTrayExposesPoliteLiveRegionsAndWrapsConfirmButtonAt200PercentFontScale() {
        var quoteState: UploadQuoteState by mutableStateOf(UploadQuoteState.Failed("Simulator quote request timed out"))
        var balance: Int? by mutableStateOf(100)
        var refreshed = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f, fontScale = 2.0f),
                ) {
                    Box(modifier = Modifier.width(320.dp)) {
                        ServerFeeQuoteTray(
                            quoteState = quoteState,
                            balanceLinden = balance,
                            payloadReadyForQuote = true,
                            canConfirmUpload = true,
                            hasUploadCap = true,
                            uploading = false,
                            onRequestQuote = {},
                            onConfirmUpload = {},
                            onRefreshBalance = { refreshed = true },
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("quote_error_text")
            .assertIsDisplayed()
            .assert(hasPoliteLiveRegion())
            .assertTextContains("Simulator quote request timed out", substring = true)

        composeRule.runOnUiThread {
            quoteState = UploadQuoteState.Expired("Upload quote expired (HTTP 410).")
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("quote_error_text")
            .assertIsDisplayed()
            .assert(hasPoliteLiveRegion())
            .assertTextContains("Upload quote expired (HTTP 410).", substring = true)

        composeRule.runOnUiThread {
            quoteState = UploadQuoteState.Quoted(sampleQuote(uploadPrice = 12_500))
            balance = 500
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("quote_insufficient_balance_banner")
            .assertIsDisplayed()
            .assert(hasPoliteLiveRegion())
        val _ = composeRule.onNodeWithTag("quote_refresh_balance_btn")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertTrue(refreshed)

        val submitBtn = composeRule.onNodeWithTag("upload_submit_btn")
        val _ = submitBtn
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextContains("Confirm & Pay L$ 12,500")
    }

    @Test
    fun buyLandModalExposesPoliteLiveRegionsForMissingGroupsBalanceUnavailableAndWrapsConfirmButton() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val parcel = ParcelInfo(
            localId = 42,
            name = "Emerald Cove",
            description = "Waterfront parcel",
            areaSqm = 1024,
            ownerId = UUID.randomUUID(),
            maxPrims = 350,
            totalPrims = 12,
            musicUrl = "",
            mediaUrl = "",
            groupId = UUID(0L, 0L),
            salePrice = 12_500,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f, fontScale = 2.0f),
                ) {
                    Box(modifier = Modifier.width(320.dp)) {
                        BuyLandModal(
                            host = app.host,
                            parcel = parcel,
                            onDismiss = {},
                            onStatus = {},
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("buy_land_balance_unavailable")
            .assert(hasPoliteLiveRegion())

        val _ = composeRule.onNodeWithTag("buy_land_mode_group").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("buy_land_no_eligible_groups")
            .assert(hasPoliteLiveRegion())

        val _ = composeRule.onNodeWithTag("buy_land_confirm_btn")
            .assertHeightIsAtLeast(48.dp)
            .assertTextContains("L$ 12,500", substring = true)
    }

    @Test
    fun uploadHeaderBalancePillChipMeets48DpTouchTargetAndRoleButton() {
        var clicked = false
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedFlowActionRow {
                    ThemedChip(
                        onClick = { clicked = true },
                        label = { Text("L$ 420") },
                        modifier = Modifier.testTag("upload_header_balance_pill"),
                    )
                }
            }
        }

        val pill = composeRule.onNodeWithTag("upload_header_balance_pill")
        val _ = pill
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val touchHeightDp = with(composeRule.density) {
            pill.fetchSemanticsNode().touchBoundsInRoot.height.toDp()
        }
        assertTrue(
            "Expected upload_header_balance_pill touch height >= 48.dp, was $touchHeightDp",
            touchHeightDp >= 48.dp,
        )
        val _ = pill.performClick()
        composeRule.waitForIdle()
        assertTrue(clicked)
    }

    @Suppress("UNCHECKED_CAST")
    private fun setSessionBalance(session: ViewerSession, balance: Int?) {
        val field = ViewerSession::class.java.getDeclaredField("_balance")
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<Int?>).value = balance
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun themedCommerceConfirmationDialogRendersWarningChromeHandlesEscapeAndRespectsCanDismiss() {
        var dismissCount = 0
        var canDismiss by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedCommerceConfirmationDialog(
                    title = "Confirm L$ Purchase",
                    onDismissRequest = { dismissCount++ },
                    canDismiss = canDismiss,
                    playTransitionSound = false,
                    modifier = Modifier.testTag("test_commerce_dialog"),
                ) {
                    Text("Ledger details")
                }
            }
        }

        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("test_commerce_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag(CommerceConfirmationDialogDefaults.WARNING_BORDER_TEST_TAG).assertExists()
        val _ = composeRule.onNodeWithTag(CommerceConfirmationDialogDefaults.WARNING_ICON_TEST_TAG).assertIsDisplayed()

        // Escape must do nothing when canDismiss == false
        val headingNode = composeRule.onNode(isHeading() and isFocusable())
        val _ = headingNode.performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        assertEquals(0, dismissCount)

        // Escape must dismiss when canDismiss == true
        composeRule.runOnUiThread { canDismiss = true }
        composeRule.waitForIdle()

        val _ = composeRule.onNode(isHeading() and isFocusable()).performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
    }

    @Test
    @Config(qualifiers = "w720dp-h1024dp-mdpi")
    fun themedCommerceConfirmationDialogConstrainsWidthOnTabletBreakpoint() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedCommerceConfirmationDialog(
                    title = "Tablet Commerce Check",
                    onDismissRequest = {},
                    playTransitionSound = false,
                    modifier = Modifier.testTag("tablet_commerce_dialog"),
                ) {
                    Text("Tablet body")
                }
            }
        }

        composeRule.waitForIdle()
        val bounds = composeRule.onNodeWithTag("tablet_commerce_dialog").getUnclippedBoundsInRoot()
        assertTrue(
            "Tablet commerce dialog width (${bounds.width}) must be <= 440.dp",
            bounds.width <= CommerceConfirmationDialogDefaults.TABLET_MAX_WIDTH + 1.dp,
        )
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-mdpi")
    fun themedCommerceConfirmationDialogConstrainsWidthOnDesktopBreakpoint() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedCommerceConfirmationDialog(
                    title = "Desktop Commerce Check",
                    onDismissRequest = {},
                    playTransitionSound = false,
                    modifier = Modifier.testTag("desktop_commerce_dialog"),
                ) {
                    Text("Desktop body")
                }
            }
        }

        composeRule.waitForIdle()
        val bounds = composeRule.onNodeWithTag("desktop_commerce_dialog").getUnclippedBoundsInRoot()
        assertTrue(
            "Desktop commerce dialog width (${bounds.width}) must be <= 460.dp",
            bounds.width <= CommerceConfirmationDialogDefaults.DESKTOP_MAX_WIDTH + 1.dp,
        )
    }

    @Test
    fun buyLandModalRendersWarningChromeAndProjectedBalanceRow() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        setSessionBalance(app.host.session, 20_000)
        val parcel = ParcelInfo(
            localId = 43,
            name = "Harbor View",
            description = "Coastal parcel",
            areaSqm = 1024,
            ownerId = UUID.randomUUID(),
            maxPrims = 350,
            totalPrims = 10,
            musicUrl = "",
            mediaUrl = "",
            groupId = UUID(0L, 0L),
            salePrice = 12_500,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BuyLandModal(
                    host = app.host,
                    parcel = parcel,
                    onDismiss = {},
                    onStatus = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("buy_land_modal").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag(CommerceConfirmationDialogDefaults.WARNING_BORDER_TEST_TAG).assertExists()
        val _ = composeRule.onNodeWithTag(CommerceConfirmationDialogDefaults.WARNING_ICON_TEST_TAG).assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("buy_land_sale_price").assertTextContains("12,500", substring = true)
        val _ = composeRule.onNodeWithTag("buy_land_current_balance").assertTextContains("20,000", substring = true)
        val _ = composeRule.onNodeWithTag("buy_land_projected_balance").assertTextContains("7,500", substring = true)
    }

    @Test
    fun lindenPaymentModalRendersWarningChromeAndItemizedLedgerRows() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        setSessionBalance(app.host.session, 500)
        val recipient = PaymentTarget.Resident(
            id = UUID.fromString("55555555-5555-5555-5555-555555555555"),
            name = "Ada Resident",
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                LindenPaymentModal(
                    host = app.host,
                    target = recipient,
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("linden_payment_modal").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag(CommerceConfirmationDialogDefaults.WARNING_BORDER_TEST_TAG).assertExists()
        val _ = composeRule.onNodeWithTag(CommerceConfirmationDialogDefaults.WARNING_ICON_TEST_TAG).assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("payment_current_balance").assertTextContains("500", substring = true)

        val _ = composeRule.onNodeWithTag("payment_preset_20").performScrollTo().performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("payment_ledger_amount").assertTextContains("20", substring = true)
        val _ = composeRule.onNodeWithTag("payment_projected_balance").assertTextContains("480", substring = true)
    }

    @Test
    fun objectBuySheetRendersCommerceConfirmationDialogWithWarningChromeLedgerAndExplicitDismissal() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        setSessionBalance(app.host.session, 1_000)
        val objId = UUID.fromString("66666666-6666-6666-6666-666666666666")
        val hit = PickHit(
            obj = SimObject(localId = 77L, fullId = objId),
            distance = 3f,
            worldPoint = Vec3.ZERO,
            localPoint = Vec3.ZERO,
            faceIndex = 0,
            uv = Vec3.ZERO,
            isAvatar = false,
            fullId = objId,
        )
        val props = ObjectInspectInfo(
            objectId = objId,
            name = "Vintage Lamp",
            saleType = 2,
            salePrice = 250,
        )
        var dismissed = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ObjectBuySheet(
                    host = app.host,
                    hit = hit,
                    props = props,
                    displayName = "Vintage Lamp",
                    onDismiss = { dismissed = true },
                    onPurchased = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("object_buy_sheet").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag(CommerceConfirmationDialogDefaults.WARNING_BORDER_TEST_TAG).assertExists()
        val _ = composeRule.onNodeWithTag(CommerceConfirmationDialogDefaults.WARNING_ICON_TEST_TAG).assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("object_buy_amount").assertTextContains("250", substring = true)
        val _ = composeRule.onNodeWithTag("object_buy_current_balance").assertTextContains("1,000", substring = true)
        val _ = composeRule.onNodeWithTag("object_buy_projected_balance").assertTextContains("750", substring = true)
        val _ = composeRule.onNodeWithTag("tool_panel_close").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("object_buy_confirm").performScrollTo().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("object_buy_cancel").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()
        assertTrue("Explicit Cancel click must dismiss ObjectBuySheet", dismissed)
    }
}
