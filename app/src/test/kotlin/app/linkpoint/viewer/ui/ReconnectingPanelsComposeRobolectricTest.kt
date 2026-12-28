package app.linkpoint.viewer.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.AppearanceSyncFailureReason
import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LocalReduceMotionPreference
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1400dp", application = TestLinkpointApp::class)
class ReconnectingPanelsComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun setAppearanceSyncState(session: ViewerSession, state: AppearanceSyncState) {
        val field = ViewerSession::class.java.getDeclaredField("_appearanceSyncState")
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<AppearanceSyncState>).value = state
    }

    @Test
    fun outfitsAndWornTabShowsSharedReconnectingBannerWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertEquals(ConnectionState.DISCONNECTED, app.host.session.state.value)
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "outfits")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("linkpoint")) {
                OutfitsAppearanceScreen(host = app.host)
            }
        }

        val _ = composeRule.onNodeWithTag("outfits_reconnecting_banner").assertIsDisplayed()
    }

    @Test
    fun appearanceEditorTabShowsSharedReconnectingBannerEvenDuringActiveSyncAndSyncError() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertEquals(ConnectionState.DISCONNECTED, app.host.session.state.value)
        setAppearanceSyncState(app.host.session, AppearanceSyncState.Uploading())

        composeRule.setContent {
            CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                LinkpointTheme(palette = Palettes.byKey("linkpoint")) {
                    AppearanceEditorTab(host = app.host)
                }
            }
        }

        val _ = composeRule.onNodeWithTag("appearance_reconnecting_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("shape_sync_progress_banner").assertIsDisplayed()

        composeRule.runOnUiThread {
            setAppearanceSyncState(
                app.host.session,
                AppearanceSyncState.Failed(
                    failureReason = AppearanceSyncFailureReason.ShapeSyncFailed("Upload timed out"),
                    persisted = false,
                ),
            )
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("appearance_reconnecting_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("shape_sync_error_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("shape_disconnected_banner").assertDoesNotExist()
    }

    @Test
    fun profileExtrasDialogShowsSharedReconnectingBannerWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertEquals(ConnectionState.DISCONNECTED, app.host.session.state.value)
        val residentId = UUID.fromString("00000000-0000-4000-8000-000000000777")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("linkpoint")) {
                ProfileExtrasDialog(
                    host = app.host,
                    id = residentId,
                    name = "Test Resident",
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("profile_reconnecting_banner").assertIsDisplayed()
    }

    @Test
    fun lindenPaymentModalShowsReconnectingBannerGatesReviewAndAvoidsPayPriceErrorWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertEquals(ConnectionState.DISCONNECTED, app.host.session.state.value)
        val vendorId = UUID.fromString("00000000-0000-4000-8000-000000000888")
        val payPriceFailedText = app.getString(R.string.pay_price_load_failed)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("linkpoint")) {
                LindenPaymentModal(
                    host = app.host,
                    target = PaymentTarget.InWorldObject(id = vendorId, name = "Vendor Box"),
                    onDismiss = {},
                )
            }
        }

        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("payment_reconnecting_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("payment_modal_refresh_balance").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("payment_review_button").assertIsNotEnabled()
        composeRule.onNodeWithText(payPriceFailedText).assertDoesNotExist()
    }

    @Test
    fun balanceAndPaymentsDialogShowsReconnectingBannerAndDisablesRefreshWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertEquals(ConnectionState.DISCONNECTED, app.host.session.state.value)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("linkpoint")) {
                BalanceAndPaymentsDialog(
                    host = app.host,
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("balance_reconnecting_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("balance_dialog_refresh_button").assertIsNotEnabled()
    }

    @Test
    fun voiceControlsSheetShowsReconnectingBannerDisablesJoinAndRendersPreSessionFailure() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertEquals(ConnectionState.DISCONNECTED, app.host.session.state.value)
        app.host.session.voice.reportFailure("No voice engine installed")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("linkpoint")) {
                VoiceControlsSheet(
                    host = app.host,
                    onClose = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("voice_reconnecting_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("voice_join_button").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("voice_failure_message")
            .assertIsDisplayed()
            .assertTextContains("No voice engine installed")
    }
}
