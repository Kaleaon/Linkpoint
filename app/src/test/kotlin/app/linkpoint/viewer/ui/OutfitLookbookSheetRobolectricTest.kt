package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.SaveOutfitResult
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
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
class OutfitLookbookSheetRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun lookbookSheetRendersHeaderFiltersAndMeetsTouchTargets() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var closed = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                OutfitLookbookSheet(
                    host = app.host,
                    onClose = { closed = true },
                    embeddedInSheet = true,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("outfit_lookbook_sheet").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("outfit_lookbook_save_as").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("outfit_lookbook_search_toggle").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("outfit_lookbook_collapse_toggle").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("outfit_lookbook_filter_all").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("outfit_lookbook_filter_pinned").assertHeightIsAtLeast(48.dp)

        // Toggling search opens the search field
        val _ = composeRule.onNodeWithTag("outfit_lookbook_search_toggle").performClick()
        val _ = composeRule.onNodeWithTag("outfit_lookbook_search_field").assertIsDisplayed()

        // Closing invokes onClose
        val _ = composeRule.onNodeWithTag("tool_panel_close").performClick()
        assertTrue(closed)
    }

    @Test
    fun saveOutfitDialogShowsFallbackAndDisablesToggleWhenNoSnapshot() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var savedName: String? = null
        var savedThumb: Boolean? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SaveOutfitDialog(
                    host = app.host,
                    candidateThumbnail = null,
                    onDismiss = {},
                    onSave = { name, saveThumb ->
                        savedName = name
                        savedThumb = saveThumb
                    },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("save_outfit_thumbnail_fallback").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("save_outfit_thumbnail_toggle").assertIsNotEnabled()
        composeRule.onNodeWithTag("save_outfit_name_input").performTextInput("Casual Denim")
        val _ = composeRule.onNodeWithTag("save_outfit_confirm").performClick()

        assertEquals("Casual Denim", savedName)
        assertEquals(false, savedThumb)
    }

    @Test
    fun saveOutfitDialogEnablesToggleAndSavesThumbnailWhenCandidatePresent() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val candidate = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.DKGRAY)
        }
        var savedName: String? = null
        var savedThumb: Boolean? = null

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    SaveOutfitDialog(
                        host = app.host,
                        candidateThumbnail = candidate,
                        onDismiss = {},
                        onSave = { name, saveThumb ->
                            savedName = name
                            savedThumb = saveThumb
                        },
                    )
                }
            }

            val _ = composeRule.onNodeWithTag("save_outfit_thumbnail_preview").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("save_outfit_thumbnail_toggle").assertIsEnabled()
            composeRule.onNodeWithTag("save_outfit_name_input").performTextInput("Cyber Streetwear")
            val _ = composeRule.onNodeWithTag("save_outfit_confirm").performClick()

            assertEquals("Cyber Streetwear", savedName)
            assertEquals(true, savedThumb)
        } finally {
            candidate.recycle()
        }
    }

    @Test
    fun saveOutfitDialogHostDismissesAndReportsStatusOnConfirm() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var dismissed = false
        var reportedStatus: OutfitStatusMessage? = null

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SaveOutfitDialogHost(
                    visible = true,
                    host = app.host,
                    candidateThumbnail = null,
                    scope = scope,
                    onDismiss = { dismissed = true },
                    onStatus = { reportedStatus = it },
                )
            }
        }

        composeRule.onNodeWithTag("save_outfit_name_input").performTextInput("Evening Coat")
        val _ = composeRule.onNodeWithTag("save_outfit_confirm").performClick()
        composeRule.waitForIdle()

        assertTrue(dismissed)
        assertTrue(reportedStatus?.isError == true)
        assertTrue(reportedStatus?.text?.isNotBlank() == true)
    }

    @Test
    fun extractSavedOutfitFolderIdOnlyReturnsIdForSuccessAndPartialFailure() {
        val id1 = UUID.randomUUID()
        val id2 = UUID.randomUUID()
        assertEquals(id1, extractSavedOutfitFolderId(SaveOutfitResult.Success(id1, "Look 1", 5)))
        assertEquals(id2, extractSavedOutfitFolderId(SaveOutfitResult.PartialFailure(id2, "Look 2", 4, 1)))
        assertNull(extractSavedOutfitFolderId(SaveOutfitResult.Failed("Failed")))
        assertNull(extractSavedOutfitFolderId(SaveOutfitResult.NotConnected))
        assertFalse(SaveOutfitResult.Failed("x").isSuccess)
    }
}
