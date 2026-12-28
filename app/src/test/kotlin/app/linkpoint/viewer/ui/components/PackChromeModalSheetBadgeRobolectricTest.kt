package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Behavioral Robolectric Compose tests verifying pack-native chrome across FLAT, CHAMFER,
 * CAP, and 0dp BOX layout packs for [ThemedDockedSheetSurface], [ThemedDialog],
 * [MasterAudioMuteButton], and [ThemedStatusBadge].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class PackChromeModalSheetBadgeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val representativePackKeys = listOf(
        "firestorm", // FLAT rounded
        "pipboy", // CHAMFER
        "win95", // CAP
        "metro", // 0dp BOX
    )

    @Composable
    private fun WithPackTheme(packKey: String, content: @Composable () -> Unit) {
        LinkpointTheme(
            palette = Palettes.byKey("neon_cyber"),
            layout = LayoutPacks.byKey(packKey),
            content = content,
        )
    }

    @Test
    fun themedDockedSheetSurfaceRendersPaneTitleAndContentAcrossPackFamilies() {
        var activePack by mutableStateOf(representativePackKeys.first())

        composeRule.setContent {
            WithPackTheme(activePack) {
                ThemedDockedSheetSurface(
                    paneTitleText = "Docked Tool Sheet",
                    modifier = Modifier.testTag("test_docked_sheet"),
                ) {
                    Text("Sheet Body ($activePack)")
                }
            }
        }

        for (packKey in representativePackKeys) {
            activePack = packKey
            composeRule.waitForIdle()
            val _ = composeRule
                .onNodeWithTag("test_docked_sheet")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Docked Tool Sheet"))
            val _ = composeRule
                .onNodeWithText("Sheet Body ($packKey)")
                .assertIsDisplayed()
        }
    }

    @Test
    fun themedDialogRendersHeaderActionsAndDismissesAcrossPackFamilies() {
        var activePack by mutableStateOf(representativePackKeys.first())
        var dismissedCount = 0

        composeRule.setContent {
            WithPackTheme(activePack) {
                ThemedDialog(
                    title = "L$ Debit Permission",
                    subtitle = "High-risk script request",
                    onDismissRequest = { dismissedCount++ },
                    headerActions = {
                        ThemedStatusBadge(
                            label = "Pack $activePack",
                            modifier = Modifier.testTag("dialog_header_badge"),
                        )
                    },
                    modifier = Modifier.testTag("test_themed_dialog"),
                ) {
                    ThemedButton(
                        onClick = { dismissedCount++ },
                        modifier = Modifier.testTag("dialog_action_btn"),
                    ) {
                        Text("Deny")
                    }
                }
            }
        }

        for (packKey in representativePackKeys) {
            activePack = packKey
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("test_themed_dialog").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("dialog_header_badge").assertIsDisplayed()
            val _ = composeRule.onNodeWithText("L$ Debit Permission", substring = true, ignoreCase = true).assertIsDisplayed()
        }

        val _ = composeRule.onNodeWithTag("dialog_action_btn").performClick()
        composeRule.waitForIdle()
        assertTrue("Expected dialog action to trigger dismiss callback", dismissedCount >= 1)
    }

    @Test
    fun masterAudioMuteButtonAndStatusBadgeRenderAcrossAllPacks() {
        var activePack by mutableStateOf(representativePackKeys.first())
        var muted by mutableStateOf(false)

        composeRule.setContent {
            WithPackTheme(activePack) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MasterAudioMuteButton(
                        muted = muted,
                        onToggle = { muted = !muted },
                        modifier = Modifier.testTag("test_master_mute"),
                    )
                    ThemedStatusBadge(
                        label = "Connected",
                        modifier = Modifier.testTag("test_status_badge"),
                    )
                }
            }
        }

        for (packKey in representativePackKeys) {
            activePack = packKey
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("test_master_mute").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("test_status_badge").assertIsDisplayed()
        }

        val _ = composeRule.onNodeWithTag("test_master_mute").performClick()
        composeRule.waitForIdle()
        assertTrue("Expected MasterAudioMuteButton click to toggle muted state", muted)
    }
}
