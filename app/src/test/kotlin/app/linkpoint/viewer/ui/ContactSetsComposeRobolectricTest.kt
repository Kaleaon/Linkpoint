package app.linkpoint.viewer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import app.linkpoint.core.model.Friend
import app.linkpoint.core.tools.ContactSet
import app.linkpoint.core.tools.ContactSetState
import app.linkpoint.core.tools.ContactSets
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ContactSetsComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val aliceId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val bobId = UUID.fromString("22222222-2222-2222-2222-222222222222")

    @Test
    fun filterBarSelectsSetAndOpensManager() {
        val staffSet = ContactSet(
            id = "staff",
            name = "Club Staff",
            colorArgb = 0xFF1565C0L,
            memberIds = listOf(aliceId.toString(), bobId.toString()),
        )
        val friends = listOf(
            Friend(id = aliceId, name = "Alice", rightsGiven = 0, rightsHas = 0, online = true),
            Friend(id = bobId, name = "Bob", rightsGiven = 0, rightsHas = 0, online = false),
        )
        var selectedId: String? = null
        var managerOpened = false

        composeRule.setContent {
            MaterialTheme {
                ContactSetFilterBar(
                    sets = listOf(staffSet),
                    selectedSetId = selectedId,
                    friends = friends,
                    onSelectSet = { selectedId = it },
                    onOpenManager = { managerOpened = true },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("contact_sets_filter_all").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("contact_sets_filter_staff").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("contact_sets_filter_staff").performClick()
        assertEquals("staff", selectedId)

        val _ = composeRule.onNodeWithTag("contact_sets_manage_button").performClick()
        assertTrue(managerOpened)
    }

    @Test
    fun batchActionBarEnablesConferenceAndTeleportBasedOnOnlineCount() {
        val staffSet = ContactSet(
            id = "staff",
            name = "Club Staff",
            colorArgb = 0xFF2E7D32L,
            memberIds = listOf(aliceId.toString(), bobId.toString()),
        )
        val oneOnline = listOf(
            Friend(id = aliceId, name = "Alice", rightsGiven = 0, rightsHas = 0, online = true),
        )
        var teleportRequested = false

        composeRule.setContent {
            MaterialTheme {
                ContactSetBatchActionBar(
                    set = staffSet,
                    onlineRecipients = oneOnline,
                    isConnected = true,
                    feedback = AsyncActionFeedback.Idle,
                    onDismissFeedback = {},
                    onStartConference = {},
                    onRequestBatchTeleport = { teleportRequested = true },
                )
            }
        }

        // Conference requires >= 2 online members; Teleport Set requires >= 1.
        val _ = composeRule.onNodeWithTag("contact_set_batch_conference_btn").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("contact_set_batch_teleport_btn").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("contact_set_batch_teleport_btn").performClick()
        assertTrue(teleportRequested)
    }

    @Test
    fun managerCreatesNewContactSetWithChosenColorAndAlertToggle() {
        var createdName: String? = null
        var createdColor: Long? = null
        var createdNotify: Boolean? = null

        composeRule.setContent {
            MaterialTheme {
                ContactSetsManagerContent(
                    sets = emptyList(),
                    friends = emptyList(),
                    onCreateSet = { name, color, notify, _ ->
                        createdName = name
                        createdColor = color
                        createdNotify = notify
                    },
                    onUpdateSet = { _, _, _, _, _ -> },
                    onDeleteSet = {},
                    onSetMembers = { _, _ -> },
                    onClose = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("contact_sets_create_button").performClick()
        composeRule.onNodeWithTag("contact_set_name_input").performTextInput("Close Friends")
        val _ = composeRule.onNodeWithTag("contact_set_color_2").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("contact_set_notify_switch").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("contact_set_save_button").performScrollTo().performClick()

        assertEquals("Close Friends", createdName)
        assertEquals(ContactSets.PALETTE_COLORS[2], createdColor)
        assertFalse(createdNotify == true)
    }

    @Test
    fun friendAliasAndSetsSectionSavesClearsAliasAndTogglesMembership() {
        val friend = Friend(id = aliceId, name = "Alice Resident", rightsGiven = 0, rightsHas = 0, online = true)
        val vipSet = ContactSet(id = "vip", name = "VIP", colorArgb = 0xFF6A1B9AL)
        val initialState = ContactSets.setAlias(ContactSetState(sets = listOf(vipSet)), aliceId, "Ali")
        val resolved = ContactSets.resolve(initialState, aliceId)

        var savedAlias: String? = "UNCHANGED"
        var toggledSet: Pair<String, Boolean>? = null

        composeRule.setContent {
            MaterialTheme {
                FriendAliasAndSetsSection(
                    friend = friend,
                    resolved = resolved,
                    allSets = listOf(vipSet),
                    onSaveAlias = { savedAlias = it },
                    onToggleSetMembership = { setId, isMember -> toggledSet = setId to isMember },
                    onOpenSetsManager = {},
                )
            }
        }

        val _ = composeRule.onNodeWithText("Resident name: Alice Resident").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("friend_set_chip_vip").performClick()
        assertEquals("vip" to true, toggledSet)

        composeRule.onNodeWithTag("friend_alias_input").performTextClearance()
        composeRule.onNodeWithTag("friend_alias_input").performTextInput("DJ Alice")
        val _ = composeRule.onNodeWithTag("friend_alias_save_button").performClick()
        assertEquals("DJ Alice", savedAlias)

        val _ = composeRule.onNodeWithTag("friend_alias_clear_button").performClick()
        assertNull(savedAlias)
    }
}
