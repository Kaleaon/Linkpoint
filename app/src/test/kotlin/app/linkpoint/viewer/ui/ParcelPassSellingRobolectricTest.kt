package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ParcelPassSellingRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun setSessionParcel(session: Any, parcel: ParcelInfo?) {
        val field = session.javaClass.getDeclaredField("_parcel")
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<ParcelInfo?>).value = parcel
    }

    private fun setSessionAgentId(session: Any, agentId: UUID) {
        val field = session.javaClass.getDeclaredField("agentIdBacking")
        field.isAccessible = true
        field.set(session, agentId)
    }

    @Test
    fun accessTabRendersPassControlsAndGatesEditsForNonOwners() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val ownerId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        val visitorId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
        setSessionAgentId(host.session, visitorId)
        setSessionParcel(
            host.session,
            ParcelInfo(
                localId = 12,
                name = "Gallery",
                description = "Public showcase",
                areaSqm = 1024,
                ownerId = ownerId,
                maxPrims = 350,
                totalPrims = 40,
                musicUrl = "",
                mediaUrl = "",
                parcelFlags = ParcelFlags.USE_PASS_LIST,
                passPrice = 50,
                passHours = 2.5f,
            ),
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "access")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelAdminScreen(host = host)
            }
        }

        val _ = composeRule.onNodeWithTag("parcel_pass_card").assertIsDisplayed()
        val _ =
            composeRule
                .onNodeWithTag("parcel_pass_sell_switch")
                .assertIsDisplayed()
                .assertIsOn()
                .assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("parcel_pass_price_input").assertTextContains("50")
        val _ = composeRule.onNodeWithTag("parcel_pass_hours_input").assertTextContains("2.5")
        val _ =
            composeRule
                .onNodeWithTag("parcel_pass_apply")
                .assertHeightIsAtLeast(48.dp)
                .assertIsNotEnabled()
    }

    @Test
    fun ownerCanToggleSellPassesAndSeesValidationErrorsForZeroValues() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val ownerId = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc")
        setSessionAgentId(host.session, ownerId)
        setSessionParcel(
            host.session,
            ParcelInfo(
                localId = 15,
                name = "Club Horizon",
                description = "Members and passes",
                areaSqm = 4096,
                ownerId = ownerId,
                maxPrims = 900,
                totalPrims = 120,
                musicUrl = "",
                mediaUrl = "",
                parcelFlags = ParcelFlags.ALLOW_FLY,
                passPrice = 0,
                passHours = 0f,
            ),
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "access")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelAdminScreen(host = host)
            }
        }

        val switchNode = composeRule.onNodeWithTag("parcel_pass_sell_switch")
        val _ = switchNode.assertIsDisplayed().assertIsEnabled().assertIsOff()
        val _ = switchNode.performClick()
        composeRule.waitForIdle()
        val _ = switchNode.assertIsOn()

        val applyNode = composeRule.onNodeWithTag("parcel_pass_apply")
        val _ = applyNode.assertIsEnabled().performClick()
        composeRule.waitForIdle()

        val _ =
            composeRule
                .onNodeWithText(app.getString(R.string.settings_parcel_admin_pass_price_invalid))
                .performScrollTo()
                .assertIsDisplayed()
        val _ =
            composeRule
                .onNodeWithText(app.getString(R.string.settings_parcel_admin_pass_hours_invalid))
                .performScrollTo()
                .assertIsDisplayed()

        // Entering valid values clears errors.
        val priceField = composeRule.onNodeWithTag("parcel_pass_price_input")
        priceField.performTextClearance()
        priceField.performTextInput("25")
        val hoursField = composeRule.onNodeWithTag("parcel_pass_hours_input")
        hoursField.performTextClearance()
        hoursField.performTextInput("1.5")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(app.getString(R.string.settings_parcel_admin_pass_price_invalid))
            .assertDoesNotExist()
        composeRule
            .onNodeWithText(app.getString(R.string.settings_parcel_admin_pass_hours_invalid))
            .assertDoesNotExist()
    }
}
