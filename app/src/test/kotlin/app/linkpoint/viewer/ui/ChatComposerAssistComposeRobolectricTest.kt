package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.viewer.ChatDraftKey
import app.linkpoint.viewer.TestLinkpointApp
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ChatComposerAssistComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun worldChatBarShowsDistanceSortedMentionChipsWith48dpTargetsAndInsertsOnTap() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val ariaId = UUID.randomUUID()
        val arikId = UUID.randomUUID()
        val arisId = UUID.randomUUID()
        seedNearbyAvatars(
            app.host.session,
            listOf(
                NearbyAvatar(id = arisId, name = "Aris Thorne", x = 128, y = 128, z = 24, distance = 28.0),
                NearbyAvatar(id = ariaId, name = "Aria Vance", x = 128, y = 128, z = 24, distance = 6.0),
                NearbyAvatar(id = arikId, name = "Arik Solis", x = 128, y = 128, z = 24, distance = 14.0),
            ),
        )

        composeRule.setContent {
            WorldChatBar(
                host = app.host,
                focusRequester = remember { FocusRequester() },
                onOpenFullChat = {},
            )
        }

        val input = composeRule.onNodeWithTag("world_chat_input")
        input.performTextInput("Hey @ari")
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("chat_mention_strip").assertIsDisplayed()
        val ariaChip = composeRule.onNodeWithTag("chat_mention_chip_$ariaId")
        val _ = ariaChip.assertIsDisplayed()
        val _ = ariaChip.assertHeightIsAtLeast(48.dp)
        val _ = ariaChip.assertWidthIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithText("@Aria Vance", substring = true).assertIsDisplayed()
        val _ = composeRule.onNodeWithText("· 6m", substring = true).assertIsDisplayed()

        val _ = ariaChip.performClick()
        composeRule.waitForIdle()

        val _ = input.assertTextContains("Hey @Aria Vance ")
        composeRule.onNodeWithTag("chat_mention_strip").assertDoesNotExist()
    }

    @Test
    fun worldChatBarRecallsSentHistoryByTouchAndKeyboardAndRestoresDraftAndPreservesEscape() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.chatSentHistory.clearAll()
        app.host.chatSentHistory.record(ChatDraftKey.Local, "/1 dance_sync start")
        app.host.chatSentHistory.record(ChatDraftKey.Local, "Meet by the fountain")

        var dismissed = false
        composeRule.setContent {
            WorldChatBar(
                host = app.host,
                focusRequester = remember { FocusRequester() },
                onOpenFullChat = {},
                onDismissed = { dismissed = true },
            )
        }

        val input = composeRule.onNodeWithTag("world_chat_input")
        val prevBtn = composeRule.onNodeWithTag("chat_history_recall_prev")
        val nextBtn = composeRule.onNodeWithTag("chat_history_recall_next")

        val _ = prevBtn.assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        val _ = nextBtn.assertIsDisplayed().assertIsNotEnabled().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)

        input.performTextInput("unsent draft")
        composeRule.waitForIdle()

        // Touch Up -> newest sent line
        val _ = prevBtn.performClick()
        composeRule.waitForIdle()
        val _ = input.assertTextContains("Meet by the fountain")
        val _ = nextBtn.assertIsEnabled()

        // Keyboard DirectionUp -> older sent line
        input.performKeyInput {
            pressKey(Key.DirectionUp)
        }
        composeRule.waitForIdle()
        val _ = input.assertTextContains("/1 dance_sync start")
        val _ = prevBtn.assertIsNotEnabled()

        // Keyboard DirectionDown -> newer sent line, then restores active draft
        input.performKeyInput {
            pressKey(Key.DirectionDown)
        }
        composeRule.waitForIdle()
        val _ = input.assertTextContains("Meet by the fountain")

        val _ = nextBtn.performClick()
        composeRule.waitForIdle()
        val _ = input.assertTextContains("unsent draft")
        val _ = nextBtn.assertIsNotEnabled()

        // Existing Escape dismissal still works
        input.performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        assertTrue(dismissed)
    }

    @Test
    fun rlvaShowNamesRestrictionHidesMentionCandidates() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val ariaId = UUID.randomUUID()
        seedNearbyAvatars(
            app.host.session,
            listOf(
                NearbyAvatar(id = ariaId, name = "Aria Vance", x = 128, y = 128, z = 24, distance = 6.0),
            ),
        )
        app.host.setRlvaEnabled(true)
        app.host.session.rlva.enabled = true
        val _ = app.host.session.rlva.processCommand(UUID.randomUUID(), "Relay", "@shownames=n")
        syncRlvaRestrictionsFlow(app.host.session)

        composeRule.setContent {
            WorldChatBar(
                host = app.host,
                focusRequester = remember { FocusRequester() },
                onOpenFullChat = {},
            )
        }

        val input = composeRule.onNodeWithTag("world_chat_input")
        input.performTextInput("Hey @ari")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chat_mention_strip").assertDoesNotExist()
        composeRule.onNodeWithTag("chat_mention_chip_$ariaId").assertDoesNotExist()
    }

    @Test
    fun imeCompositionDefersMentionReplacementUntilCompositionClears() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val ariaId = UUID.randomUUID()
        seedNearbyAvatars(
            app.host.session,
            listOf(
                NearbyAvatar(id = ariaId, name = "Aria Vance", x = 128, y = 128, z = 24, distance = 6.0),
            ),
        )

        var controllerRef: ChatComposerAssistController? = null
        var currentText by mutableStateOf("")

        composeRule.setContent {
            val autoReplace = rememberChatAutoReplaceController(
                host = app.host,
                text = currentText,
                onTextChange = { currentText = it },
                isLocalChat = true,
            )
            val assist = rememberChatComposerAssistController(
                host = app.host,
                threadKey = ChatDraftKey.Local,
                autoReplace = autoReplace,
            )
            controllerRef = assist
        }

        composeRule.runOnIdle {
            // Simulate active Android IME composing span on "@ari"
            controllerRef!!.onFieldValueChange(
                TextFieldValue(
                    text = "Hey @ari",
                    selection = TextRange(8),
                    composition = TextRange(4, 8),
                ),
            )
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            val assist = requireNotNull(controllerRef)
            val candidate = assist.mentionSuggestions.single()
            assist.onSelectMention(candidate)
        }
        composeRule.waitForIdle()

        // Must NOT mutate while IME composing span is active.
        assertEquals("Hey @ari", currentText)

        // Once IME commits (composition == null), deferred mention replacement applies cleanly.
        composeRule.runOnIdle {
            val assist = requireNotNull(controllerRef)
            assist.onFieldValueChange(
                TextFieldValue(
                    text = "Hey @ari",
                    selection = TextRange(8),
                    composition = null,
                ),
            )
        }
        composeRule.waitForIdle()

        assertEquals("Hey @Aria Vance ", currentText)
    }

    @Test
    fun chatScreenLocalComposerSupportsCtrlUpDownInMultilineAndAccountSwitchClearsHistory() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.chatSentHistory.clearAll()
        app.host.chatSentHistory.bindAccount("resident-a@agni")
        app.host.chatSentHistory.record(ChatDraftKey.Local, "Previous local line")
        app.host.chatSentHistory.record(ChatDraftKey.Im(UUID.randomUUID()), "Private IM line")
        app.host.chatDrafts.setDraft(ChatDraftKey.Local, "line 1\nline 2")

        composeRule.setContent {
            ChatScreen(host = app.host)
        }

        val input = composeRule.onNodeWithTag("chat_composer_input")
        val _ = input.assertIsDisplayed()
        val _ = input.performClick()
        composeRule.waitForIdle()

        // Plain DirectionUp in multi-line text must NOT replace the multi-line draft.
        input.performKeyInput {
            pressKey(Key.DirectionUp)
        }
        composeRule.waitForIdle()
        val _ = input.assertTextContains("line 1\nline 2")

        // Ctrl+DirectionUp DOES recall sent history even in multi-line text.
        input.performKeyInput {
            withKeyDown(Key.CtrlLeft) {
                pressKey(Key.DirectionUp)
            }
        }
        composeRule.waitForIdle()
        val _ = input.assertTextContains("Previous local line")

        // Account switch clears all per-thread sent-history buffers.
        app.host.chatSentHistory.bindAccount("resident-b@agni")
        assertTrue(app.host.chatSentHistory.historyFor(ChatDraftKey.Local).isEmpty())
    }

    @Suppress("UNCHECKED_CAST")
    private fun seedNearbyAvatars(session: ViewerSession, avatars: List<NearbyAvatar>) {
        val field = ViewerSession::class.java.getDeclaredField("_nearby")
        field.isAccessible = true
        val flow = field.get(session) as MutableStateFlow<List<NearbyAvatar>>
        flow.value = avatars
    }

    @Suppress("UNCHECKED_CAST")
    private fun syncRlvaRestrictionsFlow(session: ViewerSession) {
        val field = ViewerSession::class.java.getDeclaredField("_rlvaRestrictions")
        field.isAccessible = true
        val flow = field.get(session) as MutableStateFlow<List<app.linkpoint.core.tools.RlvaRestriction>>
        flow.value = session.rlva.activeRestrictions()
    }
}
