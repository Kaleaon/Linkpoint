package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.inventory.NotecardEmbeddedItem
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class NotecardReaderComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleAttachments(): List<NotecardEmbeddedItem> = listOf(
        NotecardEmbeddedItem(
            extCharIndex = 0,
            itemId = UUID.fromString("11111111-1111-4111-8111-111111111111"),
            name = "Autumn Plaza Landmark",
            assetType = 3,
            invType = 3,
        ),
        NotecardEmbeddedItem(
            extCharIndex = 1,
            itemId = UUID.fromString("22222222-2222-4222-8222-222222222222"),
            name = "Velvet Jacket Demo",
            assetType = 6,
            invType = 6,
        ),
        NotecardEmbeddedItem(
            extCharIndex = 2,
            itemId = UUID.fromString("33333333-3333-4333-8333-333333333333"),
            name = "Event Poster Texture",
            assetType = 0,
            invType = 0,
        ),
    )

    @Test
    fun rendersCleanedBodyTextAttachmentsAndMinimumTouchTargets() {
        val attachments = sampleAttachments()
        val copiedIds = mutableListOf<UUID>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                NotecardReaderBottomSheet(
                    notecardKey = "card-1",
                    title = "Autumn Market Event Guide",
                    loading = false,
                    error = null,
                    body = "Grab \uDBC0\uDC00 and try \uDBC0\uDC01!",
                    embeddedItems = attachments,
                    canEdit = true,
                    onDismiss = {},
                    onRetryLoad = {},
                    onEdit = {},
                    onTeleportSlurl = {},
                    onCopyItem = { item -> copiedIds += item.itemId },
                )
            }
        }

        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("notecard_reader_body_text")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Grab [Autumn Plaza Landmark] and try [Velvet Jacket Demo]!")
        val _ = composeRule.onNodeWithTag("notecard_embedded_items_header")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Embedded Items (3)")
        val _ = composeRule.onNodeWithTag("notecard_copy_all_button")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)

        for (index in attachments.indices) {
            val _ = composeRule.onNodeWithTag("notecard_attachment_row_$index")
                .performScrollTo()
                .assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("notecard_attachment_copy_button_$index")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
                .assertTextContains("Copy")
        }

        // Tap Copy on the first attachment and verify transition to Copied.
        val _ = composeRule.onNodeWithTag("notecard_attachment_copy_button_0")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000L) { copiedIds.size == 1 }
        composeRule.waitForIdle()
        assertEquals(listOf(attachments[0].itemId), copiedIds)
        val _ = composeRule.onNodeWithTag("notecard_attachment_copy_button_0")
            .performScrollTo()
            .assertTextContains("Copied")
        val _ = composeRule.onNodeWithTag("notecard_copy_status_banner")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Autumn Plaza Landmark", substring = true)
    }

    @Test
    fun copyAllCopiesSequentiallyAndReportsPartialFailuresWithRetryState() {
        val attachments = sampleAttachments()
        val attemptedIds = mutableListOf<UUID>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                NotecardReaderBottomSheet(
                    notecardKey = "card-2",
                    title = "Gift Pack",
                    loading = false,
                    error = null,
                    body = "Enjoy your gifts!",
                    embeddedItems = attachments,
                    canEdit = false,
                    onDismiss = {},
                    onRetryLoad = {},
                    onEdit = {},
                    onTeleportSlurl = {},
                    onCopyItem = { item ->
                        attemptedIds += item.itemId
                        if (item.itemId == attachments[1].itemId) {
                            throw IOException("Region busy")
                        }
                    },
                )
            }
        }

        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("notecard_copy_all_button")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000L) { attemptedIds.size == attachments.size }
        composeRule.waitForIdle()

        assertEquals(attachments.map { it.itemId }, attemptedIds)
        val _ = composeRule.onNodeWithTag("notecard_attachment_copy_button_0")
            .performScrollTo()
            .assertTextContains("Copied")
        val _ = composeRule.onNodeWithTag("notecard_attachment_copy_button_1")
            .performScrollTo()
            .assertTextContains("Retry")
        val _ = composeRule.onNodeWithTag("notecard_attachment_copy_button_2")
            .performScrollTo()
            .assertTextContains("Copied")
        val _ = composeRule.onNodeWithTag("notecard_copy_status_banner")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Copied 2 of 3 items (1 failed).")
    }

    @Test
    fun notecardEditorListsPreservedAttachmentNamesAboveBodyField() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val attachments = sampleAttachments().take(2)
        val item = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            assetId = UUID.randomUUID(),
            name = "Autumn Market Event Guide",
            description = "",
            assetType = 7,
            invType = 7,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                NotecardEditorDialog(
                    host = app.host,
                    mode = NotecardEditMode.Edit(
                        item = item,
                        initialText = "Welcome!",
                        embeddedItemsBlock = byteArrayOf(1, 2, 3),
                        embeddedItemCount = 2,
                        embeddedItems = attachments,
                    ),
                    onSaved = {},
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("notecard_editor_embedded_items_notice")
            .assertIsDisplayed()
            .assertTextContains("Autumn Plaza Landmark, Velvet Jacket Demo", substring = true)
    }
}
