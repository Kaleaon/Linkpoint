package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.FriendRights
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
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
@Config(sdk = [35], qualifiers = "w480dp-h1200dp", application = TestLinkpointApp::class)
class FriendsParityAndTieredActionsRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun <T> setSessionFlow(session: ViewerSession, fieldName: String, value: T) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<T>).value = value
    }

    @Test
    fun peopleHubBadgesFriendsTabWithPendingFriendOfferCountOnly() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val friendOffer1 = PendingOffer.Friend(
            id = UUID.fromString("aaaaaaaa-1111-1111-1111-111111111111"),
            fromName = "Elena Vance",
            text = "Would you like to be friends?",
        )
        val friendOffer2 = PendingOffer.Friend(
            id = UUID.fromString("aaaaaaaa-2222-2222-2222-222222222222"),
            fromName = "Marcus Sterling",
            text = "Adding you!",
        )
        val lureOffer = PendingOffer.Lure(
            id = UUID.fromString("bbbbbbbb-1111-1111-1111-111111111111"),
            fromName = "Maya Lin",
            text = "Join me at the plaza",
        )
        setSessionFlow(app.host.session, "_offers", listOf(friendOffer1, friendOffer2, lureOffer))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(440.dp).height(900.dp)) {
                    PeopleHubScreen(app.host)
                }
            }
        }

        val _ = composeRule.onNodeWithTag("people_tab_friends_badge", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertContentDescriptionEquals("2 unread")

        setSessionFlow(app.host.session, "_offers", emptyList<PendingOffer>())
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("people_tab_friends_badge", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun pendingFriendRequestsBannerRendersOffersAndGuardsDisconnectedState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val offerId = UUID.fromString("cccccccc-1111-1111-1111-111111111111")
        val offer = PendingOffer.Friend(
            id = offerId,
            fromName = "Elena Vance",
            text = "Let's explore together!",
        )
        setSessionFlow(app.host.session, "_state", ConnectionState.DISCONNECTED)
        setSessionFlow(app.host.session, "_offers", listOf(offer))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(440.dp).height(900.dp)) {
                    FriendsScreen(app.host)
                }
            }
        }

        val _ = composeRule.onNodeWithTag("friends_pending_requests_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("friends_pending_request_$offerId").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Elena Vance").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Let's explore together!").assertIsDisplayed()

        val acceptNode = composeRule.onNodeWithTag("friends_pending_accept_$offerId")
        val declineNode = composeRule.onNodeWithTag("friends_pending_decline_$offerId")
        val _ = acceptNode.assertIsDisplayed().assertIsNotEnabled()
        val _ = declineNode.assertIsDisplayed().assertIsNotEnabled()
        assertTrue("Accept button height must be >= 48.dp", acceptNode.getUnclippedBoundsInRoot().height >= 48.dp)
        assertTrue("Decline button height must be >= 48.dp", declineNode.getUnclippedBoundsInRoot().height >= 48.dp)

        // When connected, Accept and Decline become enabled.
        setSessionFlow(app.host.session, "_state", ConnectionState.CONNECTED)
        composeRule.waitForIdle()
        val _ = acceptNode.assertIsEnabled()
        val _ = declineNode.assertIsEnabled()
    }

    @Test
    fun headerShowsOnlineSummaryAndAddFriendNavigatesToPeopleSearch() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val aliceId = UUID.fromString("11111111-aaaa-1111-1111-111111111111")
        val bobId = UUID.fromString("22222222-bbbb-2222-2222-222222222222")
        setSessionFlow(
            app.host.session,
            "_friends",
            listOf(
                Friend(id = aliceId, name = "Alice Resident", online = true, rightsGiven = 0, rightsHas = 0),
                Friend(id = bobId, name = "Bob Builder", online = false, rightsGiven = 0, rightsHas = 0),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(440.dp).height(900.dp)) {
                    FriendsScreen(app.host)
                }
            }
        }

        val _ = composeRule.onNodeWithTag("friends_online_summary")
            .assertIsDisplayed()
            .assertTextContains("1 online", substring = true)
            .assertTextContains("2 total contacts", substring = true)

        val addFriendButton = composeRule.onNodeWithTag("friends_add_friend_button")
        val _ = addFriendButton.assertIsDisplayed()
        assertTrue(
            "Add Friend button height must be >= 48.dp",
            addFriendButton.getUnclippedBoundsInRoot().height >= 48.dp,
        )

        val _ = addFriendButton.performClick()
        composeRule.waitForIdle()

        assertEquals(
            "people",
            app.host.subViews.activeSubViews.value[ScreenSubViewRegistry.SCREEN_SEARCH],
        )
        assertEquals("MORE", app.host.activeAppTab.value)
        assertEquals("GRID_SEARCH", app.host.activeMoreSubscreen.value)
    }

    @Test
    fun friendRowExposesInlinePermissionsQuickActionsAndHidesThemInConferenceMode() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val aliceId = UUID.fromString("33333333-aaaa-3333-3333-333333333333")
        setSessionFlow(app.host.session, "_state", ConnectionState.DISCONNECTED)
        setSessionFlow(
            app.host.session,
            "_friends",
            listOf(
                Friend(
                    id = aliceId,
                    name = "Alice Resident",
                    online = true,
                    rightsGiven = FriendRights.ONLINE,
                    rightsHas = 0,
                ),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(440.dp).height(900.dp)) {
                    FriendsScreen(app.host)
                }
            }
        }

        val onlineToggle = composeRule.onNodeWithTag("friend_row_perm_online_$aliceId")
        val mapToggle = composeRule.onNodeWithTag("friend_row_perm_map_$aliceId")
        val modifyToggle = composeRule.onNodeWithTag("friend_row_perm_modify_$aliceId")
        val quickIm = composeRule.onNodeWithTag("friend_row_im_$aliceId")
        val quickOfferTp = composeRule.onNodeWithTag("friend_row_offer_tp_$aliceId")

        val _ = onlineToggle.assertIsDisplayed().assertIsOn().assertIsNotEnabled()
        val _ = mapToggle.assertIsDisplayed().assertIsOff().assertIsNotEnabled()
        val _ = modifyToggle.assertIsDisplayed().assertIsOff().assertIsNotEnabled()
        val _ = quickOfferTp.assertIsDisplayed().assertIsNotEnabled()
        val _ = quickIm.assertIsDisplayed().assertIsEnabled()

        assertTrue("ONLINE chip height must be >= 48.dp", onlineToggle.getUnclippedBoundsInRoot().height >= 48.dp)
        assertTrue("MAP chip height must be >= 48.dp", mapToggle.getUnclippedBoundsInRoot().height >= 48.dp)
        assertTrue("EDIT chip height must be >= 48.dp", modifyToggle.getUnclippedBoundsInRoot().height >= 48.dp)
        assertTrue("Message chip height must be >= 48.dp", quickIm.getUnclippedBoundsInRoot().height >= 48.dp)
        assertTrue("Offer TP chip height must be >= 48.dp", quickOfferTp.getUnclippedBoundsInRoot().height >= 48.dp)

        // Quick Message opens IM target immediately without opening detail sheet.
        val _ = quickIm.performClick()
        composeRule.waitForIdle()
        assertEquals(aliceId to "Alice Resident", app.host.imTarget.value)
        composeRule.onNodeWithTag("friend_detail_sheet").assertDoesNotExist()

        // Connected state enables permission toggles and Offer Teleport.
        setSessionFlow(app.host.session, "_state", ConnectionState.CONNECTED)
        composeRule.waitForIdle()
        val _ = onlineToggle.assertIsEnabled()
        val _ = mapToggle.assertIsEnabled()
        val _ = modifyToggle.assertIsEnabled()
        val _ = quickOfferTp.assertIsEnabled()

        // Conference selection mode hides inline row controls.
        val _ = composeRule.onNodeWithTag("friends_conference_select_toggle").performClick()
        composeRule.waitForIdle()
        onlineToggle.assertDoesNotExist()
        mapToggle.assertDoesNotExist()
        modifyToggle.assertDoesNotExist()
        quickIm.assertDoesNotExist()
        quickOfferTp.assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w840dp-h1200dp")
    fun friendDetailSheetGroupsActionsIntoSocialUtilitiesAndModerationWithDivider() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val aliceId = UUID.fromString("44444444-aaaa-4444-4444-444444444444")
        setSessionFlow(app.host.session, "_state", ConnectionState.CONNECTED)
        setSessionFlow(
            app.host.session,
            "_friends",
            listOf(
                Friend(
                    id = aliceId,
                    name = "Alice Resident",
                    online = true,
                    rightsGiven = FriendRights.ONLINE,
                    rightsHas = FriendRights.MAP,
                ),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(800.dp).height(1100.dp)) {
                    FriendsScreen(app.host)
                }
            }
        }

        val _ = composeRule.onNodeWithTag("friend_row_$aliceId").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("friend_detail_sheet").assertIsDisplayed()

        val socialBounds = composeRule.onNodeWithTag("friend_detail_section_social").getUnclippedBoundsInRoot()
        val utilitiesBounds = composeRule.onNodeWithTag("friend_detail_section_utilities").getUnclippedBoundsInRoot()
        val dividerBounds = composeRule.onNodeWithTag("friend_detail_moderation_divider").getUnclippedBoundsInRoot()
        val moderationBounds = composeRule.onNodeWithTag("friend_detail_section_moderation").getUnclippedBoundsInRoot()

        assertTrue("Social section must precede Utilities", socialBounds.bottom <= utilitiesBounds.top)
        assertTrue("Utilities section must precede moderation divider", utilitiesBounds.bottom <= dividerBounds.top)
        assertTrue("Moderation divider must precede Moderation section", dividerBounds.bottom <= moderationBounds.top)

        // All existing action and permission test tags remain intact.
        val expectedTags = listOf(
            "friend_im_$aliceId",
            "friend_offer_tp_$aliceId",
            "friend_request_tp_$aliceId",
            "friend_locate_map_$aliceId",
            "friend_pay_$aliceId",
            "friend_share_$aliceId",
            "friend_profile_$aliceId",
            "friend_save_contact_$aliceId",
            "friend_block_$aliceId",
            "friend_report_abuse_$aliceId",
            "friend_remove_$aliceId",
            "friend_right_online_$aliceId",
            "friend_right_map_$aliceId",
            "friend_right_modify_$aliceId",
        )
        expectedTags.forEach { tag ->
            val _ = composeRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        }

        // Remove Friend still opens RemoveFriendConfirmationDialog.
        val _ = composeRule.onNodeWithTag("friend_remove_$aliceId").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("friend_remove_confirm_dialog").assertIsDisplayed()
    }
}
