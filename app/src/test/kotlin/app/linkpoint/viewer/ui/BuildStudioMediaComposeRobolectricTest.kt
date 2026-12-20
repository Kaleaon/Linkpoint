package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.MediaEntry
import app.linkpoint.core.scene.ObjectMedia
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class BuildStudioMediaComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun defaultTextureEntry(hasMedia: Boolean = false): TextureEntry = TextureEntry(
        FaceAppearance(
            textureId = FaceAppearance.BLANK_ID,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
            hasMedia = hasMedia,
        ),
        emptyMap(),
    )

    @Test
    fun textureModeToggleSwitchesToMediaAndLoadsExistingFaceEntry() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val mediaEntry = MediaEntry(
            homeUrl = "https://shop.example.org/catalog",
            currentUrl = "https://shop.example.org/catalog/featured",
            autoPlay = true,
            autoScale = true,
            widthPx = 1024,
            heightPx = 512,
            firstClickInteract = true,
            controls = ObjectMedia.CONTROLS_STANDARD,
            permsInteract = ObjectMediaPlayback.PERM_OWNER,
            permsControl = ObjectMediaPlayback.PERM_OWNER,
        )
        val obj = SimObject(
            localId = 101L,
            fullId = UUID.randomUUID(),
            textures = defaultTextureEntry(hasMedia = true),
            mediaEntries = listOf(mediaEntry),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BuildStudioSheet(
                    host = app.host,
                    selectedObject = obj,
                    initialTab = BuildStudioTab.TEXTURE,
                    initialFaceIndex = 0,
                    onClose = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("build_texture_mode_legacy").assertExists()
        val _ = composeRule.onNodeWithTag("build_texture_mode_pbr").assertExists()
        val mediaTab = composeRule.onNodeWithTag("build_texture_mode_media")
        val _ = mediaTab.assertExists()
        val _ = mediaTab.performScrollTo()
        val _ = mediaTab.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("build_media_summary_card").assertExists()
        val _ = composeRule.onNodeWithTag("build_media_summary_title")
            .assertTextContains("1024", substring = true)
        val _ = composeRule.onNodeWithTag("build_media_home_url")
            .assertTextContains("https://shop.example.org/catalog", substring = true)
        val _ = composeRule.onNodeWithTag("build_media_current_url")
            .assertTextContains("https://shop.example.org/catalog/featured", substring = true)
    }

    @Test
    fun missingCapabilityOrNoModifyDisablesAuthoringAndShowsBanner() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val obj = SimObject(
            localId = 102L,
            fullId = UUID.randomUUID(),
            textures = defaultTextureEntry(hasMedia = false),
            mediaEntries = emptyList(),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    BuildStudioMediaSection(
                        host = app.host,
                        liveObject = obj,
                        faceIdx = 0,
                        faceCount = 6,
                        textureEntry = defaultTextureEntry(hasMedia = false),
                        capabilities = emptyMap(),
                        isConnected = true,
                        canModifyObject = true,
                        disconnectedMsg = "Disconnected",
                        readOnlyMsg = "Read-only",
                        onTextureEntryUpdated = { _, _ -> },
                        onStatus = { _, _ -> },
                        onSceneVersionRefresh = {},
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("build_media_unavailable_banner").assertExists()
        val _ = composeRule.onNodeWithTag("build_media_apply").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("build_media_remove").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("build_media_summary_title")
            .assertTextContains("No Shared Media", substring = true)
    }

    @Test
    fun invalidUrlAndOutOfRangeSizeShowInlineErrorWithoutLosingUnsavedInput() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val obj = SimObject(
            localId = 103L,
            fullId = UUID.randomUUID(),
            textures = defaultTextureEntry(hasMedia = true),
            mediaEntries = listOf(MediaEntry(homeUrl = "https://example.org", widthPx = 1024, heightPx = 512)),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    BuildStudioMediaSection(
                        host = app.host,
                        liveObject = obj,
                        faceIdx = 0,
                        faceCount = 6,
                        textureEntry = defaultTextureEntry(hasMedia = true),
                        capabilities = mapOf("ObjectMedia" to "https://sim.example.org/cap/ObjectMedia"),
                        isConnected = true,
                        canModifyObject = true,
                        disconnectedMsg = "Disconnected",
                        readOnlyMsg = "Read-only",
                        onTextureEntryUpdated = { _, _ -> },
                        onStatus = { _, _ -> },
                        onSceneVersionRefresh = {},
                    )
                }
            }
        }

        // Invalid URL shows error while keeping typed text intact
        val urlField = composeRule.onNodeWithTag("build_media_home_url")
        val _ = urlField.performScrollTo()
        urlField.performTextReplacement("not-a-valid-url")
        val applyBtn = composeRule.onNodeWithTag("build_media_apply")
        val _ = applyBtn.performScrollTo()
        val _ = applyBtn.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("build_media_validation_error").assertExists()
        val _ = urlField.assertTextContains("not-a-valid-url", substring = true)

        // Valid URL + out-of-range pixel width (> 2048) shows error while keeping unsaved width
        val _ = urlField.performScrollTo()
        urlField.performTextReplacement("https://shop.example.org")
        val widthField = composeRule.onNodeWithTag("build_media_width")
        val _ = widthField.performScrollTo()
        widthField.performTextReplacement("4096")
        val _ = applyBtn.performScrollTo()
        val _ = applyBtn.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("build_media_validation_error").assertExists()
        val _ = widthField.assertTextContains("4096", substring = true)
    }

    @Test
    fun accordionsExpandAndRemoveConfirmationDialogOpensWithAccessibleTouchTargets() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val obj = SimObject(
            localId = 104L,
            fullId = UUID.randomUUID(),
            textures = defaultTextureEntry(hasMedia = true),
            mediaEntries = listOf(MediaEntry(homeUrl = "https://shop.example.org", widthPx = 1024, heightPx = 512)),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    BuildStudioMediaSection(
                        host = app.host,
                        liveObject = obj,
                        faceIdx = 0,
                        faceCount = 6,
                        textureEntry = defaultTextureEntry(hasMedia = true),
                        capabilities = mapOf("ObjectMedia" to "https://sim.example.org/cap/ObjectMedia"),
                        isConnected = true,
                        canModifyObject = true,
                        disconnectedMsg = "Disconnected",
                        readOnlyMsg = "Read-only",
                        onTextureEntryUpdated = { _, _ -> },
                        onStatus = { _, _ -> },
                        onSceneVersionRefresh = {},
                    )
                }
            }
        }

        // Verify >= 48.dp touch target height on action buttons and preset chips
        listOf(
            "build_media_apply",
            "build_media_align_uv",
            "build_media_remove",
            "build_media_preset_1024x1024",
            "build_media_preset_1280x720",
            "build_media_preset_1024x512",
        ).forEach { tag ->
            val node = composeRule.onNodeWithTag(tag)
            val _ = node.performScrollTo()
            val bounds = node.getUnclippedBoundsInRoot()
            assertTrue("Expected $tag height >= 48.dp, was ${bounds.bottom - bounds.top}", (bounds.bottom - bounds.top) >= 48.dp)
        }

        // Expand Permissions & Controls accordion
        val permsAccordion = composeRule.onNodeWithTag("build_media_permissions_accordion")
        val _ = permsAccordion.performScrollTo()
        val _ = permsAccordion.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("build_media_controls_mini").assertExists()
        val _ = composeRule.onNodeWithTag("build_media_interact_owner").assertExists()
        val _ = composeRule.onNodeWithTag("build_media_control_anyone").assertExists()

        // Expand Security Whitelist accordion and add/remove a pattern
        val whitelistAccordion = composeRule.onNodeWithTag("build_media_whitelist_accordion")
        val _ = whitelistAccordion.performScrollTo()
        val _ = whitelistAccordion.performClick()
        composeRule.waitForIdle()
        val whitelistInput = composeRule.onNodeWithTag("build_media_whitelist_input")
        val _ = whitelistInput.performScrollTo()
        whitelistInput.performTextReplacement("https://shop.example.org/*")
        val addBtn = composeRule.onNodeWithTag("build_media_whitelist_add")
        val _ = addBtn.performScrollTo()
        val _ = addBtn.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("build_media_whitelist_item_0")
            .assertTextContains("https://shop.example.org/*", substring = true)

        // Tap Remove and verify confirmation dialog opens
        val removeBtn = composeRule.onNodeWithTag("build_media_remove")
        val _ = removeBtn.performScrollTo()
        val _ = removeBtn.assertIsEnabled()
        val _ = removeBtn.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("build_media_remove_dialog").assertExists()
        val _ = composeRule.onNodeWithTag("build_media_remove_confirm").assertExists()
        val _ = composeRule.onNodeWithTag("build_media_remove_cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("build_media_remove_dialog").assertDoesNotExist()
    }
}
