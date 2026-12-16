package app.linkpoint.viewer.ui.components

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi", application = TestLinkpointApp::class)
class ThemedTextFieldAccessibilityComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun accessibilityLabelPersistsBeforeAndAfterTextEntry() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                var text by remember { mutableStateOf("") }
                ThemedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("Message Local Chat") },
                    accessibilityLabel = "Message Local Chat",
                    modifier = Modifier.testTag("composer_field"),
                )
            }
        }

        val beforeNode = composeRule.onNodeWithTag("composer_field").fetchSemanticsNode()
        assertEquals(
            listOf("Message Local Chat"),
            beforeNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )

        composeRule.onNodeWithTag("composer_field").performTextInput("Hello world")
        composeRule.waitForIdle()

        val afterNode = composeRule.onNodeWithTag("composer_field").fetchSemanticsNode()
        assertEquals(
            listOf("Message Local Chat"),
            afterNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
    }

    @Test
    fun persistentLabelRemainsVisibleBeforeAndAfterTextEntry() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                var query by remember { mutableStateOf("") }
                ThemedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Filter landmarks") },
                    singleLine = true,
                    modifier = Modifier.testTag("filter_field"),
                )
            }
        }

        val _ = composeRule.onNodeWithText("Filter landmarks").assertIsDisplayed()
        composeRule.onNodeWithTag("filter_field").performTextInput("Ahern")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Filter landmarks").assertIsDisplayed()
    }

    @Test
    fun blankAccessibilityLabelDoesNotAttachContentDescription() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                var value by remember { mutableStateOf("") }
                ThemedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text("Region") },
                    accessibilityLabel = "   ",
                    modifier = Modifier.testTag("region_field"),
                )
            }
        }

        val node = composeRule.onNodeWithTag("region_field").fetchSemanticsNode()
        assertNull(node.config.getOrNull(SemanticsProperties.ContentDescription))
    }
}
