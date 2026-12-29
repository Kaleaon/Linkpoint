package app.linkpoint.viewer.ui

import android.app.Application
import android.content.Context
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class InventoryDialogsRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun createHost(prefsName: String): ViewerHost {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        return ViewerHost(app, Prefs(sp))
    }

    @Test
    fun residentPickerClearSearchButtonHasLocalizedContentDescriptionAndClearsQuery() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clearSearchLabel = app.getString(R.string.inventory_share_clear_search_cd)
        val host = createHost("inventory_dialogs_clear_search_test")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                ResidentPickerDialog(
                    target = null,
                    requiresNoCopyConfirm = false,
                    host = host,
                    onDismiss = {},
                    onConfirmShare = { _, _ -> },
                    dialogTitleOverride = "Share item",
                )
            }
        }

        // Clear-search button is absent when search query is empty.
        composeRule.onNodeWithContentDescription(clearSearchLabel).assertDoesNotExist()

        // Entering a query reveals the trailing clear-search icon button with button role and localized label.
        composeRule.onNodeWithTag("inventory_share_search_input").performTextInput("Alex")
        composeRule.waitForIdle()

        val clearButton = composeRule.onNodeWithContentDescription(clearSearchLabel)
        val _ = clearButton
            .assertIsDisplayed()
            .assert(hasClickAction())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        // Tapping the clear-search button resets the search input and hides the button.
        val _ = clearButton.performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(clearSearchLabel).assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("inventory_share_search_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
    }
}
