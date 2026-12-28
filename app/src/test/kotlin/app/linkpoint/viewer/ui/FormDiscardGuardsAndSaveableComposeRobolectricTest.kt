package app.linkpoint.viewer.ui

import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.GroupProfile
import app.linkpoint.core.model.GroupRoleData
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1400dp", application = TestLinkpointApp::class)
class FormDiscardGuardsAndSaveableComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "general")
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> setSessionFlow(session: ViewerSession, fieldName: String, value: T) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<T>).value = value
    }

    private fun setSelfId(session: ViewerSession, selfId: UUID) {
        val field = ViewerSession::class.java.getDeclaredField("agentIdBacking")
        field.isAccessible = true
        field.set(session, selfId)
    }

    @Test
    fun postGroupNoticeDialogGuardsDirtyDismissAndRestoresDraftAcrossRecreation() {
        val folderId = UUID.fromString("11111111-1111-4111-8111-000000000101")
        val itemId = UUID.fromString("22222222-2222-4222-8222-000000000102")
        val item = InventoryItem(
            id = itemId,
            parentId = folderId,
            assetId = UUID.fromString("33333333-3333-4333-8333-000000000103"),
            name = "Event Flyer",
            description = "",
            assetType = 7,
            invType = 7,
        )
        val inv = InventoryState(
            rootId = folderId,
            items = mapOf(folderId to listOf(item)),
        )
        var dismissCount = 0

        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PostGroupNoticeDialogContent(
                    inv = inv,
                    onSendNotice = { _, _, _ -> Result.success(Unit) },
                    onDismiss = { dismissCount++ },
                    attachmentPickerSheet = { onSelect, _ ->
                        onSelect(item)
                    },
                )
            }
        }

        // Clean dismiss succeeds immediately without prompt.
        composeRule.onNodeWithTag("group_post_notice_cancel").performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag("group_post_notice_discard_confirm").assertDoesNotExist()

        // Dirty edits survive StateRestorationTester recreation.
        composeRule.onNodeWithTag("group_post_notice_subject").performTextInput("Weekly Meetup")
        composeRule.onNodeWithTag("group_post_notice_body").performTextInput("Starts at 6 PM SLT.")
        composeRule.onNodeWithTag("group_post_notice_pick_attachment").performClick()
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_post_notice_subject")
            .assertTextContains("Weekly Meetup", substring = true)
        val _ = composeRule.onNodeWithTag("group_post_notice_body")
            .assertTextContains("Starts at 6 PM SLT.", substring = true)
        val _ = composeRule.onNodeWithTag("group_post_notice_attachment_name")
            .assertTextContains("Event Flyer", substring = true)

        // Dismissing while dirty opens discard confirmation; Keep Editing preserves draft; Discard dismisses.
        composeRule.onNodeWithTag("group_post_notice_cancel").performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        val _ = composeRule.onNodeWithTag("group_post_notice_discard_keep_editing").assertIsDisplayed()

        composeRule.onNodeWithTag("group_post_notice_discard_keep_editing").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_post_notice_discard_confirm").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("group_post_notice_subject")
            .assertTextContains("Weekly Meetup", substring = true)

        composeRule.onNodeWithTag("group_post_notice_cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_post_notice_discard_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissCount)
    }

    @Test
    fun roleEditorDialogGuardsDirtyDismissAndRestoresAcrossRecreation() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val groupId = UUID.fromString("44444444-4444-4444-8444-000000000001")
        val role = GroupRoleData(
            roleId = UUID.fromString("44444444-4444-4444-8444-000000000002"),
            name = "Moderator",
            title = "Mod",
            description = "Keeps chat tidy",
            powers = GroupPowers.ROLE_PROPERTIES,
            memberCount = 3,
        )
        var dismissCount = 0

        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                RoleEditorDialog(
                    host = app.host,
                    groupId = groupId,
                    existingRole = role,
                    isOwnersRole = false,
                    effectivePowers = GroupPowers.ROLE_PROPERTIES or GroupPowers.ROLE_CHANGE_ACTIONS,
                    onDismiss = { dismissCount++ },
                )
            }
        }

        // Clean dismiss closes immediately.
        composeRule.onNodeWithText(app.getString(R.string.action_cancel)).performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)

        // Edit role title and verify survival across recreation.
        composeRule.onNodeWithTag("group_role_title_input").performTextInput(" Senior")
        composeRule.waitForIdle()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_role_title_input")
            .assertTextContains("Senior", substring = true)

        // Dismiss while dirty triggers confirmation.
        composeRule.onNodeWithText(app.getString(R.string.action_cancel)).performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        val _ = composeRule.onNodeWithTag("group_role_discard_confirm").assertIsDisplayed()

        composeRule.onNodeWithTag("group_role_discard_keep_editing").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_role_discard_confirm").assertDoesNotExist()

        composeRule.onNodeWithText(app.getString(R.string.action_cancel)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_role_discard_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissCount)
    }

    @Test
    fun editGroupInfoAndCreateGroupDialogsGuardDirtyDismissAndRestoreAcrossRecreation() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val groupId = UUID.fromString("55555555-5555-4555-8555-000000000001")
        val group = GroupInfo(id = groupId, name = "Builders Guild", acceptNotices = true, powers = 0L)
        val profile = GroupProfile(
            groupId = groupId,
            name = "Builders Guild",
            charter = "Original charter",
            memberTitle = "Owner",
            founderId = UUID.randomUUID(),
            insigniaId = UUID(0L, 0L),
            membershipFee = 0,
            openEnrollment = true,
            memberCount = 5,
            roleCount = 2,
            showInList = true,
            allowPublish = true,
            maturePublish = false,
            money = 0,
        )
        var editDismissCount = 0

        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                EditGroupInfoDialog(
                    host = app.host,
                    group = group,
                    profile = profile,
                    onDismiss = { editDismissCount++ },
                )
            }
        }

        composeRule.onNodeWithTag("group_edit_charter_input").performTextInput(" v2")
        composeRule.waitForIdle()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_edit_charter_input")
            .assertTextContains("v2", substring = true)

        composeRule.onNodeWithText(app.getString(R.string.action_cancel)).performClick()
        composeRule.waitForIdle()
        assertEquals(0, editDismissCount)
        composeRule.onNodeWithTag("group_edit_info_discard_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(1, editDismissCount)
    }

    @Test
    fun createGroupDialogGuardsDirtyDismissAndRestoresAcrossRecreation() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var dismissCount = 0

        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CreateGroupDialog(
                    host = app.host,
                    onDismiss = { dismissCount++ },
                )
            }
        }

        // Clean dismiss closes immediately.
        composeRule.onNodeWithText(app.getString(R.string.action_cancel)).performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)

        composeRule.onNodeWithTag("group_create_name_input").performTextInput("Starship Crew")
        composeRule.waitForIdle()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_create_name_input")
            .assertTextContains("Starship Crew", substring = true)

        composeRule.onNodeWithText(app.getString(R.string.action_cancel)).performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag("group_create_discard_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissCount)
    }

    @Test
    fun reportAbuseDialogGuardsDirtyDismissAndRestoresAcrossRecreation() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val target = ViewerHost.AbuseReportTarget(
            abuserId = UUID.fromString("66666666-6666-4666-8666-000000000001"),
            abuserName = "Griefer Resident",
            regionName = "Sandbox",
        )
        var dismissCount = 0

        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ReportAbuseDialog(
                    host = app.host,
                    target = target,
                    onDismiss = { dismissCount++ },
                )
            }
        }

        // Clean dismiss succeeds immediately.
        composeRule.onNodeWithTag("report_abuse_cancel_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)

        // Type draft summary & details and verify StateRestorationTester preserves them.
        composeRule.onNodeWithTag("report_abuse_summary_field").performTextInput("Repeated orb push")
        composeRule.onNodeWithTag("report_abuse_details_field").performTextInput("Happened near landing point.")
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("report_abuse_summary_field")
            .assertTextContains("Repeated orb push", substring = true)
        val _ = composeRule.onNodeWithTag("report_abuse_details_field")
            .assertTextContains("Happened near landing point.", substring = true)

        // Dismiss while dirty triggers confirmation dialog.
        composeRule.onNodeWithTag("report_abuse_cancel_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        val _ = composeRule.onNodeWithTag("report_abuse_discard_keep_editing").assertIsDisplayed()

        composeRule.onNodeWithTag("report_abuse_discard_keep_editing").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("report_abuse_discard_confirm").assertDoesNotExist()

        composeRule.onNodeWithTag("report_abuse_cancel_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("report_abuse_discard_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissCount)
    }

    @Test
    fun lindenPaymentModalGuardsDirtyDismissAndRestoresDraftAcrossRecreation() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        setSessionFlow(app.host.session, "_balance", 500)
        val recipient = PaymentTarget.Resident(
            id = UUID.fromString("77777777-7777-4777-8777-000000000001"),
            name = "Aurora Builder",
        )
        var dismissCount = 0

        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                LindenPaymentModal(
                    host = app.host,
                    target = recipient,
                    onDismiss = { dismissCount++ },
                )
            }
        }

        // Clean dismiss closes immediately without prompt.
        composeRule.onNodeWithTag("payment_cancel_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)

        // Enter custom amount and payment note, then emulate recreation.
        composeRule.onNodeWithTag("payment_custom_amount_input").performScrollTo().performTextInput("75")
        composeRule.onNodeWithTag("payment_description_input").performScrollTo().performTextInput("Rent contribution")
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("payment_custom_amount_input")
            .assertTextContains("75", substring = true)
        val _ = composeRule.onNodeWithTag("payment_description_input")
            .assertTextContains("Rent contribution", substring = true)

        // Dismiss while dirty triggers confirmation; Keep Editing preserves draft; Discard dismisses.
        composeRule.onNodeWithTag("payment_cancel_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        val _ = composeRule.onNodeWithTag("payment_discard_keep_editing").assertIsDisplayed()

        composeRule.onNodeWithTag("payment_discard_keep_editing").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("payment_discard_confirm").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("payment_description_input")
            .assertTextContains("Rent contribution", substring = true)

        composeRule.onNodeWithTag("payment_cancel_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("payment_discard_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissCount)
    }

    @Test
    fun profileExtrasDialogGuardsDirtyNotesAndRestoresDraftAcrossRecreation() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val targetId = UUID.fromString("88888888-8888-4888-8888-000000000001")
        setSelfId(app.host.session, targetId)
        var dismissCount = 0

        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileExtrasDialog(
                    host = app.host,
                    id = targetId,
                    name = "Test Resident",
                    onDismiss = { dismissCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        val closeCd = app.getString(R.string.shell_chrome_close_named_cd, "Test Resident")
        // Clean dismiss closes immediately without prompt.
        composeRule.onNodeWithContentDescription(closeCd).performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)

        // Open Picks tab and open new pick form, type a title & description.
        composeRule.onNodeWithText(app.getString(R.string.social_profile_tab_picks)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("profile_add_pick_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("profile_pick_title_input").performTextInput("Sunset Pier")
        composeRule.onNodeWithTag("profile_pick_desc_input").performTextInput("Great view at dusk")
        composeRule.waitForIdle()

        // Emulate activity recreation and verify tab, form visibility, and typed inputs survive.
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("profile_pick_title_input")
            .assertTextContains("Sunset Pier", substring = true)
        val _ = composeRule.onNodeWithTag("profile_pick_desc_input")
            .assertTextContains("Great view at dusk", substring = true)

        // Header close while dirty opens discard confirmation.
        composeRule.onNodeWithContentDescription(closeCd).performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        val _ = composeRule.onNodeWithTag("profile_discard_keep_editing").assertIsDisplayed()

        composeRule.onNodeWithTag("profile_discard_keep_editing").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("profile_discard_confirm").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("profile_pick_title_input")
            .assertTextContains("Sunset Pier", substring = true)

        composeRule.onNodeWithContentDescription(closeCd).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("profile_discard_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissCount)
    }

    @Test
    fun parcelAdminScreenRestoresDraftAndGuardsBackPressWhenDirty() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val ownerId = UUID.fromString("99999999-9999-4999-8999-000000000001")
        setSelfId(app.host.session, ownerId)
        setSessionFlow(app.host.session, "_state", ConnectionState.CONNECTED)
        setSessionFlow(
            app.host.session,
            "_parcel",
            ParcelInfo(
                localId = 14,
                name = "Harbor Lot",
                description = "Waterfront parcel",
                areaSqm = 1024,
                ownerId = ownerId,
                maxPrims = 351,
                totalPrims = 12,
                musicUrl = "",
                mediaUrl = "",
                parcelFlags = ParcelFlags.ALLOW_FLY,
                otherCleanTime = 15,
            ),
        )
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "general")

        var fallbackBackPressed = false
        val backOwner = object : OnBackPressedDispatcherOwner, LifecycleOwner {
            private val registry = LifecycleRegistry(this).apply {
                currentState = Lifecycle.State.RESUMED
            }
            override val lifecycle: Lifecycle get() = registry
            override val onBackPressedDispatcher = OnBackPressedDispatcher().apply {
                addCallback(
                    object : OnBackPressedCallback(true) {
                        override fun handleOnBackPressed() {
                            fallbackBackPressed = true
                        }
                    },
                )
            }
        }

        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides backOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    ParcelAdminScreen(host = app.host)
                }
            }
        }
        composeRule.waitForIdle()

        // Edit parcel name and verify survival across recreation.
        composeRule.onNodeWithTag("parcel_name_input").performScrollTo().performTextInput(" South")
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("parcel_name_input")
            .assertTextContains("South", substring = true)

        // Pressing Back while dirty intercepts navigation and opens discard confirmation.
        composeRule.runOnIdle { backOwner.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        assertFalse(fallbackBackPressed)
        val _ = composeRule.onNodeWithTag("parcel_discard_keep_editing").assertIsDisplayed()

        // Keep Editing preserves draft and stays on screen.
        composeRule.onNodeWithTag("parcel_discard_keep_editing").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("parcel_discard_confirm").assertDoesNotExist()
        assertFalse(fallbackBackPressed)
        val _ = composeRule.onNodeWithTag("parcel_name_input")
            .assertTextContains("South", substring = true)

        // Discard Changes clears dirty edits and dispatches Back navigation.
        composeRule.runOnIdle { backOwner.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("parcel_discard_confirm").performClick()
        composeRule.waitForIdle()
        assertTrue(fallbackBackPressed)
    }
}
