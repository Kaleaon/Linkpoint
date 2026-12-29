package app.linkpoint.viewer.ui

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.Friend
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.ContactLink
import app.linkpoint.core.tools.ContactSet
import app.linkpoint.core.tools.ContactSetState
import app.linkpoint.core.tools.ContactSets
import app.linkpoint.core.tools.LinkService
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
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

    @Test
    fun swatchCheckTintMeetsWcagAaContrastForAllPaletteColorsInLightAndDarkSchemes() {
        val schemes = listOf(
            "light" to lightColorScheme(),
            "dark" to darkColorScheme(),
        )
        for ((schemeName, scheme) in schemes) {
            for (argb in ContactSets.PALETTE_COLORS) {
                val swatchColor = Color(argb)
                val tint = contactSetSwatchCheckTint(
                    swatchColor = swatchColor,
                    preferred = scheme.onPrimary,
                    alternate = scheme.onSurface,
                )
                val ratio = ColorContrast.contrastRatio(tint, swatchColor)
                assertTrue(
                    "Expected >= ${ColorContrast.WCAG_AA_TEXT}:1 contrast for swatch 0x${argb.toString(16)} " +
                        "in $schemeName scheme, got $ratio",
                    ratio >= ColorContrast.WCAG_AA_TEXT,
                )
            }
        }
    }

    @Test
    fun contactsScreenLinkChipHandlesActivityNotFoundExceptionWithSnackbar() {
        assertContactLinkChipLaunchFailureShowsSnackbar(
            throwable = ActivityNotFoundException("No browser installed"),
        )
    }

    @Test
    fun contactsScreenLinkChipHandlesSecurityExceptionWithSnackbar() {
        assertContactLinkChipLaunchFailureShowsSnackbar(
            throwable = SecurityException("Browser launch denied"),
        )
    }

    private fun assertContactLinkChipLaunchFailureShowsSnackbar(throwable: RuntimeException) {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val contactId = aliceId.toString()
        val contact = Contact(
            id = contactId,
            name = "Alice Resident",
            links = listOf(ContactLink(LinkService.WEB, "Portfolio", "https://example.com")),
            savedAt = 1_000L,
            updatedAt = 1_000L,
        )
        var attemptedIntent: Intent? = null
        val failingContext = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent?) {
                attemptedIntent = intent
                throw throwable
            }
        }

        app.host.saveContact(contact)
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    CompositionLocalProvider(LocalContext provides failingContext) {
                        ContactsScreen(host = app.host)
                    }
                }
            }

            composeRule.waitForIdle()
            val _ = composeRule
                .onNode(hasText("Portfolio") and hasClickAction() and !hasText("Alice Resident"))
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()

            assertNotNull(attemptedIntent)
            assertEquals(Intent.ACTION_VIEW, attemptedIntent!!.action)
            assertTrue((attemptedIntent!!.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
            val _ = composeRule.onNodeWithText(app.getString(R.string.contacts_open_link_failed))
                .assertIsDisplayed()
        } finally {
            app.host.deleteContact(contactId)
        }
    }
}
