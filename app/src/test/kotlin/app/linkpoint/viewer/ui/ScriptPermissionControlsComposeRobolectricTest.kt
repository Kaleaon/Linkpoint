package app.linkpoint.viewer.ui

import android.app.Application
import android.content.Context
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w480dp-h1400dp", application = TestLinkpointApp::class)
class ScriptPermissionControlsComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun createHost(prefsName: String): ViewerHost {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        return ViewerHost(app, Prefs(sp))
    }

    private fun hasNonBlankContentDescription(): SemanticsMatcher = SemanticsMatcher("has non-blank contentDescription") { node ->
        val descriptions = node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
        descriptions.any { it.isNotBlank() }
    }

    @Test
    fun scriptPermissionSheetOfflineAllowsIgnoreAndCloseWhileDisablingConnectedActions() {
        val host = createHost("script_perm_sheet_offline_test")
        assertFalse(host.session.isConnected())
        val prompt = ScriptPermissionPrompt(
            taskId = UUID.randomUUID(),
            itemId = UUID.randomUUID(),
            objectName = "Dance HUD",
            objectOwner = "DJ Resident",
            questions = ScriptPermissionPrompt.PERM_TRIGGER_ANIMATION,
        )
        val notices = mutableListOf<String>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(modifier = Modifier.width(420.dp)) {
                    ScriptPermissionSheetContent(
                        host = host,
                        prompt = prompt,
                        queueSize = 1,
                        isConnected = false,
                        disconnectedMsg = "Reconnecting to simulator",
                        reconnectingNotice = null,
                        onDisconnected = notices::add,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("script_permission_reconnecting_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("script_permission_block_object")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
            .assert(hasNonBlankContentDescription())
        val _ = composeRule.onNodeWithTag("script_permission_deny")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
            .assert(hasNonBlankContentDescription())
        val _ = composeRule.onNodeWithTag("script_permission_grant")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
            .assert(hasNonBlankContentDescription())
        val _ = composeRule.onNodeWithTag("script_permission_ignore")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .assert(hasNonBlankContentDescription())

        // Clicking Ignore while disconnected logs the local ignore audit entry without triggering disconnected error.
        val _ = composeRule.onNodeWithTag("script_permission_ignore").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(notices.isEmpty())
        assertTrue(host.session.chat.value.any { it.text.contains("[Script Permissions] Ignored") && it.text.contains("Dance HUD") })

        // Close button also routes to ignoreScriptPermission without requiring connection.
        val beforeCount = host.session.chat.value.size
        val _ = composeRule.onNodeWithTag("system_dialog_close").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(notices.isEmpty())
        assertTrue(host.session.chat.value.size > beforeCount)
    }

    @Test
    fun scriptPermissionSheetOnlineEnablesAllActionsWithTouchTargets() {
        val host = createHost("script_perm_sheet_online_test")
        val prompt = ScriptPermissionPrompt(
            taskId = UUID.randomUUID(),
            itemId = UUID.randomUUID(),
            objectName = "Camera HUD",
            objectOwner = "Builder Resident",
            questions = ScriptPermissionPrompt.PERM_CONTROL_CAMERA,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(modifier = Modifier.width(420.dp)) {
                    ScriptPermissionSheetContent(
                        host = host,
                        prompt = prompt,
                        queueSize = 1,
                        isConnected = true,
                        disconnectedMsg = "Reconnecting to simulator",
                        reconnectingNotice = null,
                        onDisconnected = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("script_permission_block_object")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .assert(hasNonBlankContentDescription())
        val _ = composeRule.onNodeWithTag("script_permission_ignore")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .assert(hasNonBlankContentDescription())
        val _ = composeRule.onNodeWithTag("script_permission_deny")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("script_permission_grant")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun scriptCautionModalDismissAndIgnoreDoNotInvokeDenyAndRespectDisconnectedState() {
        val prompt = ScriptPermissionPrompt(
            taskId = UUID.randomUUID(),
            itemId = UUID.randomUUID(),
            objectName = "Vendor Box",
            objectOwner = "Merchant Resident",
            questions = ScriptPermissionPrompt.PERM_DEBIT,
        )
        var denyCount = 0
        var grantCount = 0
        var ignoreCount = 0
        var blockCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                ScriptCautionModal(
                    prompt = prompt,
                    isConnected = false,
                    onDeny = { denyCount++ },
                    onGrant = { grantCount++ },
                    onIgnore = { ignoreCount++ },
                    onBlockObject = { blockCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("script_caution_reconnecting_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("script_caution_grant")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("script_caution_deny")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("script_caution_block_object")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
            .assert(hasNonBlankContentDescription())
        val _ = composeRule.onNodeWithTag("script_caution_ignore")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .assert(hasNonBlankContentDescription())

        // Tapping Ignore invokes onIgnore, never onDeny.
        val _ = composeRule.onNodeWithTag("script_caution_ignore").performClick()
        composeRule.waitForIdle()
        assertEquals(1, ignoreCount)
        assertEquals(0, denyCount)
        assertEquals(0, grantCount)
        assertEquals(0, blockCount)

        // Pressing system Back invokes onDismissRequest -> onIgnore, never onDeny.
        composeRule.runOnUiThread {
            val dialog = requireNotNull(ShadowDialog.getLatestDialog()) { "Expected active ScriptCautionModal Dialog" }
            (dialog as ComponentDialog).onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertEquals(2, ignoreCount)
        assertEquals(0, denyCount)
    }

    @Test
    fun scriptCautionModalOnlineEnablesDenyGrantAndBlockObject() {
        val prompt = ScriptPermissionPrompt(
            taskId = UUID.randomUUID(),
            itemId = UUID.randomUUID(),
            objectName = "Tip Jar",
            objectOwner = "Host Resident",
            questions = ScriptPermissionPrompt.PERM_DEBIT,
        )
        var denyCount = 0
        var blockCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                ScriptCautionModal(
                    prompt = prompt,
                    isConnected = true,
                    onDeny = { denyCount++ },
                    onGrant = {},
                    onIgnore = {},
                    onBlockObject = { blockCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("script_caution_deny").assertIsEnabled().performClick()
        val _ = composeRule.onNodeWithTag("script_caution_block_object").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(1, denyCount)
        assertEquals(1, blockCount)
    }

    @Test
    fun notificationCenterScriptPermissionActionsSupportOfflineIgnoreAndConnectedBlockObject() {
        val host = createHost("notif_script_perm_actions_test")
        val prompt = ScriptPermissionPrompt(
            taskId = UUID.randomUUID(),
            itemId = UUID.randomUUID(),
            objectName = "Prize Vendor",
            objectOwner = "Shopkeeper",
            questions = ScriptPermissionPrompt.PERM_DEBIT,
        )
        val itemId = "notif_perm_test_1"

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(modifier = Modifier.width(420.dp)) {
                    ScriptPermissionNotificationActions(
                        host = host,
                        itemId = itemId,
                        livePermission = prompt,
                        isCautionCard = true,
                        isConnected = false,
                        disconnectedMsg = "Reconnecting",
                        onDisconnected = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("notif_script_perm_grant_$itemId")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
            .assert(hasNonBlankContentDescription())
        val _ = composeRule.onNodeWithTag("notif_script_perm_deny_$itemId")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
            .assert(hasNonBlankContentDescription())
        val _ = composeRule.onNodeWithTag("notif_script_perm_block_object_$itemId")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
            .assert(hasNonBlankContentDescription())
        val _ = composeRule.onNodeWithTag("notif_script_perm_ignore_$itemId")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .assert(hasNonBlankContentDescription())
            .performClick()

        composeRule.waitForIdle()
        assertTrue(host.session.chat.value.any { it.text.contains("[Script Security Audit] Ignored") && it.text.contains("Prize Vendor") })
    }
}
