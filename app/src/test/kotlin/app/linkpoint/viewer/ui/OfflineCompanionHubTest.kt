package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.viewer.LoginUi
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.CachedFavoriteLandmark
import app.linkpoint.viewer.data.CachedOutfitMetadata
import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.data.OfflineOutboxPayload
import app.linkpoint.viewer.data.OfflineOutfitEntry
import app.linkpoint.viewer.data.OutfitAppearanceSnapshot
import app.linkpoint.viewer.data.SavedAccountProfile
import app.linkpoint.viewer.data.SnapshotVec3
import app.linkpoint.viewer.security.GateDecision
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp", application = TestLinkpointApp::class)
class OfflineCompanionHubTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: TestLinkpointApp
    private lateinit var host: ViewerHost

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        host = app.host
    }

    @Test
    fun accountOptionsAreScopedByCanonicalAccountScopeAndDeduplicated() {
        val alice = SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Alice Resident")
        val bob = SavedAccountProfile(Grid.ADITI.key, Grid.ADITI.label, "Bob Resident")
        val options = OfflineCompanionHubLogic.buildAccountOptions(
            savedAccounts = listOf(alice, bob),
            currentGridKey = Grid.AGNI.key,
            currentResidentName = "Alice Resident",
            customGrids = emptyList(),
            canonicalScopeResolver = { gridKey, name -> host.prefs.canonicalAccountScope(gridKey, name) },
        )

        assertEquals(2, options.size)
        assertEquals(
            host.prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Resident"),
            options[0].canonicalScope,
        )
        assertEquals(
            host.prefs.canonicalAccountScope(Grid.ADITI.key, "Bob Resident"),
            options[1].canonicalScope,
        )
    }

    @Test
    fun landmarkHandoffGeneratesNormalizedStartLocationUriAndSlurl() {
        val favorite = CachedFavoriteLandmark(
            name = "Quiet Cafe",
            regionName = "Ahern",
            x = 128,
            y = 140,
            z = 32,
        )
        val favItem = OfflineCompanionHubLogic.favoriteToOfflineItem(favorite)
        assertNotNull(favItem)
        assertEquals(favorite.toStartLocationUri(), favItem!!.startLocationUri)
        assertEquals("uri:Ahern&128&140&32", favItem.startLocationUri)
        assertTrue(favItem.slurl.contains("Ahern"))
        assertTrue(favItem.slurl.contains("128/140/32"))

        val recent = TeleportHistoryEntry(
            regionName = "Morris",
            regionHandle = 1234L,
            x = 64.4f,
            y = 192.6f,
            z = 25.2f,
            timestampMs = 1_700_000_000_000L,
        )
        val recentItem = OfflineCompanionHubLogic.recentToOfflineItem(recent)
        assertNotNull(recentItem)
        assertEquals("uri:Morris&64&193&25", recentItem!!.startLocationUri)
        assertFalse(recentItem.isFavorite)
    }

    @Test
    fun canAutoStartLoginRespectsBiometricMfaTosAndCredentialGates() {
        val agni = Grid.AGNI
        // Allowed when ToS accepted, no MFA, biometric allows, and password exists.
        assertTrue(
            OfflineCompanionHubLogic.canAutoStartLogin(
                isWorking = false,
                grid = agni,
                tosAccepted = true,
                loginUi = LoginUi.Idle,
                biometricDecision = GateDecision.AllowDirectly,
                isAccountAlreadyUnlocked = false,
                hasUsablePassword = true,
            ),
        )
        // Blocked when biometric prompt is required and account is not yet unlocked.
        assertFalse(
            OfflineCompanionHubLogic.canAutoStartLogin(
                isWorking = false,
                grid = agni,
                tosAccepted = true,
                loginUi = LoginUi.Idle,
                biometricDecision = GateDecision.RequirePrompt,
                isAccountAlreadyUnlocked = false,
                hasUsablePassword = true,
            ),
        )
        // Blocked when MFA is required.
        assertFalse(
            OfflineCompanionHubLogic.canAutoStartLogin(
                isWorking = false,
                grid = agni,
                tosAccepted = true,
                loginUi = LoginUi.NeedsMfa("Enter 2FA code"),
                biometricDecision = GateDecision.AllowDirectly,
                isAccountAlreadyUnlocked = true,
                hasUsablePassword = true,
            ),
        )
        // Blocked when ToS is not accepted.
        assertFalse(
            OfflineCompanionHubLogic.canAutoStartLogin(
                isWorking = false,
                grid = agni,
                tosAccepted = false,
                loginUi = LoginUi.Idle,
                biometricDecision = GateDecision.AllowDirectly,
                isAccountAlreadyUnlocked = true,
                hasUsablePassword = true,
            ),
        )
        // Blocked when no usable password on password-required grid.
        assertFalse(
            OfflineCompanionHubLogic.canAutoStartLogin(
                isWorking = false,
                grid = agni,
                tosAccepted = true,
                loginUi = LoginUi.Idle,
                biometricDecision = GateDecision.AllowDirectly,
                isAccountAlreadyUnlocked = true,
                hasUsablePassword = false,
            ),
        )
    }

    @Test
    fun offlineHubIsolatesAccountsBrowsesAllTabsAndPreservesLoginFormOnBack() {
        val alice = SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Alice Resident", lastLoginMs = 200L)
        val bob = SavedAccountProfile(Grid.ADITI.key, Grid.ADITI.label, "Bob Resident", lastLoginMs = 100L)
        val _ = host.prefs.upsertSavedAccount(alice)
        val _ = host.prefs.upsertSavedAccount(bob)
        host.prefs.gridKey = Grid.AGNI.key
        host.prefs.rememberedName = "Alice Resident"
        host.savedAccounts.value = host.prefs.loadSavedAccounts()

        val aliceScope = host.prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Resident")
        val bobScope = host.prefs.canonicalAccountScope(Grid.ADITI.key, "Bob Resident")

        host.chatLogStore.append(
            aliceScope,
            ChatLogRecord(
                timestampMs = 1_700_000_001_000L,
                channelKey = ChatLogStore.CHANNEL_LOCAL,
                channelLabel = "Local Chat",
                senderName = "Charlie",
                message = "Alice secret subway message",
                outgoing = false,
            ),
        )
        host.chatLogStore.append(
            bobScope,
            ChatLogRecord(
                timestampMs = 1_700_000_002_000L,
                channelKey = "im_bob",
                channelLabel = "IM: Dana",
                senderName = "Dana",
                message = "Bob exclusive aditi note",
                outgoing = false,
            ),
        )

        host.prefs.saveCachedFavoriteLandmarks(
            Grid.AGNI.key,
            "Alice Resident",
            listOf(CachedFavoriteLandmark("Alice Lounge", "Ahern", 128, 128, 30)),
        )
        host.prefs.saveCachedFavoriteLandmarks(
            Grid.ADITI.key,
            "Bob Resident",
            listOf(CachedFavoriteLandmark("Bob Sandbox", "Morris", 90, 90, 25)),
        )

        val aliceOutfitId = UUID.randomUUID()
        val bobOutfitId = UUID.randomUUID()
        host.outfitLookbookStore.saveOutfitMetadata(
            aliceScope,
            listOf(CachedOutfitMetadata(aliceOutfitId, "Alice Gala Dress", 9)),
        )
        val _ = host.outfitLookbookStore.setPinned(aliceScope, aliceOutfitId, true)
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        try {
            assertTrue(host.outfitLookbookStore.saveThumbnail(aliceScope, aliceOutfitId, bmp))
        } finally {
            bmp.recycle()
        }
        host.outfitLookbookStore.saveOutfitMetadata(
            bobScope,
            listOf(CachedOutfitMetadata(bobOutfitId, "Bob Space Suit", 4)),
        )

        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                LoginScreen(host)
            }
        }

        awaitComposeCondition {
            composeRule.onAllNodesWithTag("login_browse_offline_button").fetchSemanticsNodes().isNotEmpty()
        }

        // Type an unsaved password on LoginScreen to verify back navigation preserves it.
        val _ = composeRule.onNodeWithTag("login_password_input").performScrollTo()
        composeRule.onNodeWithTag("login_password_input").performTextInput("unsaved-draft-pass")

        // Open Offline Companion Hub.
        val _ = composeRule.onNodeWithTag("login_browse_offline_button").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("offline_hub_screen").assertIsDisplayed()

        // Chat Logs tab loads Alice's message and not Bob's.
        awaitComposeCondition {
            composeRule.onAllNodesWithText("Alice secret subway message").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(composeRule.onAllNodesWithText("Bob exclusive aditi note").fetchSemanticsNodes().isEmpty())

        // Switch account to Bob -> Chat Logs immediately isolates to Bob's message.
        val _ = composeRule.onNodeWithTag("offline_hub_account_${Grid.ADITI.key}_Bob Resident").performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithText("Bob exclusive aditi note").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(composeRule.onAllNodesWithText("Alice secret subway message").fetchSemanticsNodes().isEmpty())

        // Switch to Outfits tab -> shows Bob's outfit and not Alice's.
        val _ = composeRule.onNodeWithTag("offline_hub_tab_outfits").performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithText("Bob Space Suit").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(composeRule.onAllNodesWithText("Alice Gala Dress").fetchSemanticsNodes().isEmpty())

        // Switch back to Alice -> shows Alice's pinned outfit.
        val _ = composeRule.onNodeWithTag("offline_hub_account_${Grid.AGNI.key}_Alice Resident").performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithText("Alice Gala Dress").fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("offline_hub_outfit_pinned_$aliceOutfitId").assertIsDisplayed()

        // Switch to Landmarks tab -> shows Alice Lounge.
        val _ = composeRule.onNodeWithTag("offline_hub_tab_landmarks").performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithText("Alice Lounge").fetchSemanticsNodes().isNotEmpty()
        }

        // Back button returns cleanly to LoginScreen without clearing unsaved login form inputs.
        val _ = composeRule.onNodeWithTag("startup_settings_back").performClick()
        val _ = composeRule.onNodeWithTag("login_submit_button").performScrollTo().assertIsDisplayed()
        assertEquals(
            "unsaved-draft-pass",
            host.currentLoginFormDraft("${Grid.AGNI.key}|Alice Resident")?.password,
        )

        // Clear the unsaved password so Connect & Teleport stops at LoginScreen with destination set.
        val _ = composeRule.onNodeWithTag("login_password_input").performScrollTo()
        composeRule.onNodeWithTag("login_password_input").performTextClearance()

        // Re-open hub and tap Connect & Teleport on Alice Lounge.
        val _ = composeRule.onNodeWithTag("login_browse_offline_button").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("offline_hub_tab_landmarks").performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithTag("offline_hub_favorite_Ahern_connect_teleport").fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("offline_hub_favorite_Ahern_connect_teleport").performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithTag("offline_hub_screen").fetchSemanticsNodes().isEmpty()
        }
        val _ = composeRule.onNodeWithTag("login_submit_button").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Alice Lounge").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun offlineHubChatPluralsAndExportStringsResolveSingularAndPluralForms() {
        assertEquals(
            "Saved 1 log line.",
            app.resources.getQuantityString(R.plurals.offline_hub_chat_export_saved, 1, 1),
        )
        assertEquals(
            "Saved 5 log lines.",
            app.resources.getQuantityString(R.plurals.offline_hub_chat_export_saved, 5, 5),
        )
        assertEquals(
            "1 stored line",
            app.resources.getQuantityString(R.plurals.offline_hub_chat_stored_summary, 1, 1),
        )
        assertEquals(
            "12 stored lines",
            app.resources.getQuantityString(R.plurals.offline_hub_chat_stored_summary, 12, 12),
        )
        assertEquals(
            "Load more (1 remaining)",
            app.resources.getQuantityString(R.plurals.offline_hub_chat_load_more, 1, 1),
        )
        assertEquals(
            "Load more (42 remaining)",
            app.resources.getQuantityString(R.plurals.offline_hub_chat_load_more, 42, 42),
        )
        assertEquals("All Channels", app.getString(R.string.offline_hub_chat_all_channels_label))
        assertEquals(
            "Unable to open destination file.",
            app.getString(R.string.offline_hub_chat_export_open_failed),
        )
        assertEquals(
            "Linkpoint Chat Log — Alice Resident",
            app.getString(R.string.offline_hub_chat_share_subject, "Alice Resident"),
        )
    }

    @Test
    fun filterOutfitsHandlesEmptyQueryNameMatchesFallbackTitleAndPinnedFilter() {
        val pinnedNamed = OfflineOutfitEntry(
            folderId = UUID.randomUUID(),
            name = "Gala Dress",
            itemCount = 9,
            isPinned = true,
            hasThumbnail = true,
        )
        val unpinnedNamed = OfflineOutfitEntry(
            folderId = UUID.randomUUID(),
            name = "Space Suit",
            itemCount = 4,
            isPinned = false,
            hasThumbnail = false,
        )
        val unpinnedBlank = OfflineOutfitEntry(
            folderId = UUID.randomUUID(),
            name = "   ",
            itemCount = null,
            isPinned = false,
            hasThumbnail = true,
        )
        val pinnedNull = OfflineOutfitEntry(
            folderId = UUID.randomUUID(),
            name = null,
            itemCount = 2,
            isPinned = true,
            hasThumbnail = false,
        )
        val all = listOf(pinnedNamed, unpinnedNamed, unpinnedBlank, pinnedNull)

        assertEquals(
            all,
            OfflineCompanionHubLogic.filterOutfits(all, query = "   ", pinnedOnly = false, fallbackTitle = "Saved Outfit"),
        )
        assertEquals(
            listOf(pinnedNamed, pinnedNull),
            OfflineCompanionHubLogic.filterOutfits(all, query = "", pinnedOnly = true, fallbackTitle = "Saved Outfit"),
        )
        assertEquals(
            listOf(pinnedNamed),
            OfflineCompanionHubLogic.filterOutfits(all, query = "  gala  ", pinnedOnly = false, fallbackTitle = "Saved Outfit"),
        )
        assertEquals(
            listOf(unpinnedBlank, pinnedNull),
            OfflineCompanionHubLogic.filterOutfits(all, query = "saved outfit", pinnedOnly = false, fallbackTitle = "Saved Outfit"),
        )
        assertEquals(
            listOf(pinnedNull),
            OfflineCompanionHubLogic.filterOutfits(all, query = "saved outfit", pinnedOnly = true, fallbackTitle = "Saved Outfit"),
        )
        assertTrue(
            OfflineCompanionHubLogic.filterOutfits(all, query = "cyberpunk", pinnedOnly = false, fallbackTitle = "Saved Outfit").isEmpty(),
        )
    }

    @Test
    fun chatPaginationPreservesScrollPositionAndResetsOnSearchQueryChange() {
        val alice = SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Alice Resident", lastLoginMs = 200L)
        val _ = host.prefs.upsertSavedAccount(alice)
        host.savedAccounts.value = host.prefs.loadSavedAccounts()
        val aliceScope = host.prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Resident")

        val pageSize = host.defaultChatLogDisplayWindow().coerceAtLeast(100)
        val totalRecords = pageSize + 30
        val newestLineText = "Pagination line ${(totalRecords - 1).toString().padStart(3, '0')}"
        for (i in 0 until totalRecords) {
            host.chatLogStore.append(
                aliceScope,
                ChatLogRecord(
                    timestampMs = 1_700_000_000_000L + i * 1_000L,
                    channelKey = ChatLogStore.CHANNEL_LOCAL,
                    channelLabel = "Local Chat",
                    senderName = "Resident",
                    message = "Pagination line ${i.toString().padStart(3, '0')}",
                    outgoing = false,
                ),
            )
        }

        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                OfflineCompanionHubScreen(
                    host = host,
                    currentGridKey = Grid.AGNI.key,
                    currentResidentName = "Alice Resident",
                    onConnectAndTeleport = { _, _ -> },
                )
            }
        }

        awaitComposeCondition {
            composeRule.onAllNodesWithTag("offline_hub_chat_list").fetchSemanticsNodes().isNotEmpty()
        }

        // Scroll to the bottom of the first window where the Load more button lives.
        val _ = composeRule.onNodeWithTag("offline_hub_chat_list").performScrollToKey("load_more")
        val _ = composeRule.onNodeWithTag("offline_hub_chat_load_more").assertIsDisplayed()
        // Newest record (top of list) should be scrolled off-screen before tapping Load more.
        assertTrue(
            composeRule.onAllNodesWithText(newestLineText).fetchSemanticsNodes().isEmpty(),
        )

        // Tap Load more: LazyColumn stays mounted and scroll position does not reset to top.
        val _ = composeRule.onNodeWithTag("offline_hub_chat_load_more").performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithTag("offline_hub_chat_load_more").fetchSemanticsNodes().isEmpty()
        }
        val _ = composeRule.onNodeWithTag("offline_hub_chat_list").assertIsDisplayed()
        assertTrue(
            "Expected scroll position to remain near bottom after pagination instead of jumping to top",
            composeRule.onAllNodesWithText(newestLineText).fetchSemanticsNodes().isEmpty(),
        )

        // Changing search query filters results and resets displayLimit back to pageSize.
        composeRule.onNodeWithTag("offline_hub_chat_search_input").performTextInput("line 005")
        composeRule.mainClock.advanceTimeBy(250L)
        awaitComposeCondition {
            composeRule.onAllNodesWithText("Pagination line 005").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText("Pagination line 004").fetchSemanticsNodes().isEmpty()
        }
        val _ = composeRule.onNodeWithTag("offline_hub_chat_search_clear").performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithText(newestLineText).fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("offline_hub_chat_list").performScrollToKey("load_more")
        val _ = composeRule.onNodeWithTag("offline_hub_chat_load_more").assertIsDisplayed()
    }

    @Test
    fun chatErrorStatusBannerShowsAssertiveErrorAndDismissesCleanly() {
        val alice = SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Alice Resident", lastLoginMs = 200L)
        val _ = host.prefs.upsertSavedAccount(alice)
        host.savedAccounts.value = host.prefs.loadSavedAccounts()
        val aliceScope = host.prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Resident")

        host.chatLogStore.append(
            aliceScope,
            ChatLogRecord(
                timestampMs = 1_700_000_001_000L,
                channelKey = ChatLogStore.CHANNEL_LOCAL,
                channelLabel = "Local Chat",
                senderName = "Charlie",
                message = "Export error test line",
                outgoing = false,
            ),
        )

        // Block shared cache directory with a regular file so share export deterministically fails.
        val sharedBlocker = File(app.cacheDir, "shared")
        if (sharedBlocker.exists()) {
            val _ = sharedBlocker.deleteRecursively()
        }
        val _ = sharedBlocker.createNewFile()

        try {
            val palette = Palettes.byKey(host.palette.value)
            composeRule.setContent {
                LinkpointTheme(palette = palette) {
                    OfflineCompanionHubScreen(
                        host = host,
                        currentGridKey = Grid.AGNI.key,
                        currentResidentName = "Alice Resident",
                        onConnectAndTeleport = { _, _ -> },
                    )
                }
            }

            awaitComposeCondition {
                composeRule.onAllNodesWithText("Export error test line").fetchSemanticsNodes().isNotEmpty()
            }

            val _ = composeRule.onNodeWithTag("offline_hub_chat_export_share").performClick()
            awaitComposeCondition {
                composeRule.onAllNodesWithTag("offline_hub_chat_status").fetchSemanticsNodes().isNotEmpty()
            }

            val _ = composeRule.onNodeWithTag("offline_hub_chat_status")
                .assertIsDisplayed()
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.LiveRegion,
                        LiveRegionMode.Assertive,
                    ),
                )
                .assert(hasText("Share failed:", substring = true))

            val _ = composeRule.onNodeWithTag("offline_hub_chat_status_dismiss")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performClick()

            awaitComposeCondition {
                composeRule.onAllNodesWithTag("offline_hub_chat_status").fetchSemanticsNodes().isEmpty()
            }
        } finally {
            val _ = sharedBlocker.delete()
        }
    }

    @Test
    fun outfitsTabSupportsSearchPinnedFilterDistinctEmptyStatesAndAccountReset() {
        val alice = SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Alice Resident", lastLoginMs = 200L)
        val bob = SavedAccountProfile(Grid.ADITI.key, Grid.ADITI.label, "Bob Resident", lastLoginMs = 100L)
        val _ = host.prefs.upsertSavedAccount(alice)
        val _ = host.prefs.upsertSavedAccount(bob)
        host.savedAccounts.value = host.prefs.loadSavedAccounts()

        val aliceScope = host.prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Resident")
        val bobScope = host.prefs.canonicalAccountScope(Grid.ADITI.key, "Bob Resident")

        val galaId = UUID.randomUUID()
        val streetId = UUID.randomUUID()
        val unnamedId = UUID.randomUUID()
        host.outfitLookbookStore.saveOutfitMetadata(
            aliceScope,
            listOf(
                CachedOutfitMetadata(galaId, "Alice Gala Dress", 9),
                CachedOutfitMetadata(streetId, "Alice Streetwear", 5),
            ),
        )
        val _ = host.outfitLookbookStore.setPinned(aliceScope, galaId, true)
        // Save a thumbnail without metadata so OfflineOutfitEntry has name == null and uses fallbackTitle.
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        try {
            assertTrue(host.outfitLookbookStore.saveThumbnail(aliceScope, unnamedId, bmp))
        } finally {
            bmp.recycle()
        }

        val bobOutfitId = UUID.randomUUID()
        host.outfitLookbookStore.saveOutfitMetadata(
            bobScope,
            listOf(CachedOutfitMetadata(bobOutfitId, "Bob Space Suit", 4)),
        )

        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                OfflineCompanionHubScreen(
                    host = host,
                    currentGridKey = Grid.AGNI.key,
                    currentResidentName = "Alice Resident",
                    onConnectAndTeleport = { _, _ -> },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("offline_hub_tab_outfits").performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithText("Alice Gala Dress").fetchSemanticsNodes().isNotEmpty()
        }

        val _ = composeRule.onNodeWithTag("offline_hub_outfits_filter_all")
            .assertIsDisplayed()
            .assert(hasText("All (3)"))
        val _ = composeRule.onNodeWithTag("offline_hub_outfits_filter_pinned")
            .assertIsDisplayed()
            .assert(hasText("Pinned (1)"))

        // Pinned filter isolates to pinned outfit only.
        val _ = composeRule.onNodeWithTag("offline_hub_outfits_filter_pinned").performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithText("Alice Streetwear").fetchSemanticsNodes().isEmpty()
        }
        val _ = composeRule.onNodeWithText("Alice Gala Dress").assertIsDisplayed()

        // Search with no matches shows distinct search empty state.
        composeRule.onNodeWithTag("offline_hub_outfits_search_input").performTextInput("NoSuchOutfit")
        awaitComposeCondition {
            composeRule.onAllNodesWithTag("offline_hub_outfits_empty").fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithText(app.getString(R.string.offline_hub_outfits_empty_search))
            .assertIsDisplayed()

        // Clear search, switch back to All, and search by fallback title for unnamed outfit.
        val _ = composeRule.onNodeWithTag("offline_hub_outfits_search_clear").performClick()
        val _ = composeRule.onNodeWithTag("offline_hub_outfits_filter_all").performClick()
        composeRule.onNodeWithTag("offline_hub_outfits_search_input")
            .performTextInput(app.getString(R.string.offline_hub_outfits_fallback_title))
        awaitComposeCondition {
            composeRule.onAllNodesWithTag("offline_hub_outfit_card_$unnamedId").fetchSemanticsNodes().isNotEmpty()
        }

        // Switching accounts resets search and pinnedOnly cleanly.
        val _ = composeRule.onNodeWithTag("offline_hub_account_${Grid.ADITI.key}_Bob Resident").performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithText("Bob Space Suit").fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("offline_hub_outfits_filter_all")
            .assert(hasText("All (1)"))
        val _ = composeRule.onNodeWithTag("offline_hub_outfits_filter_pinned")
            .assert(hasText("Pinned (0)"))

        // Pinned filter on account with no pinned outfits shows distinct pinned empty state.
        val _ = composeRule.onNodeWithTag("offline_hub_outfits_filter_pinned").performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithTag("offline_hub_outfits_empty").fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithText(app.getString(R.string.offline_hub_outfits_empty_pinned))
            .assertIsDisplayed()
    }

    @Test
    fun outfitsTabOpensDressingRoomSheetWithFallbackBannerControlsAndQueuesDeferredEquip() {
        val alice = SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Alice Resident", lastLoginMs = 200L)
        val _ = host.prefs.upsertSavedAccount(alice)
        host.savedAccounts.value = host.prefs.loadSavedAccounts()

        val aliceScope = host.prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Resident")
        val outfitId = UUID.randomUUID()
        host.outfitLookbookStore.saveOutfitMetadata(
            aliceScope,
            listOf(CachedOutfitMetadata(outfitId, "Midnight Couture", 7)),
        )
        val bmp = Bitmap.createBitmap(64, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        try {
            assertTrue(host.outfitLookbookStore.saveThumbnail(aliceScope, outfitId, bmp))
        } finally {
            bmp.recycle()
        }
        assertTrue(
            host.outfitLookbookStore.saveAppearanceSnapshot(
                aliceScope,
                OutfitAppearanceSnapshot(
                    folderId = outfitId,
                    gridKey = Grid.AGNI.key,
                    capturedAtMs = 1_700_000_000_000L,
                    avatarId = UUID.randomUUID(),
                    avatarScale = SnapshotVec3(0.45f, 0.6f, 1.82f),
                    hoverHeight = SnapshotVec3(0f, 0f, 0f),
                    visualParams = byteArrayOf(10, 20, 30),
                ),
            ),
        )

        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                OfflineCompanionHubScreen(
                    host = host,
                    currentGridKey = Grid.AGNI.key,
                    currentResidentName = "Alice Resident",
                    onConnectAndTeleport = { _, _ -> },
                )
            }
        }

        // Open Outfits tab and tap the outfit preview to launch the dressing room sheet.
        val _ = composeRule.onNodeWithTag("offline_hub_tab_outfits").performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithTag("offline_hub_outfit_preview_$outfitId").fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("offline_hub_outfit_preview_$outfitId").performClick()

        awaitComposeCondition {
            composeRule.onAllNodesWithTag("offline_dressing_room_sheet").fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("offline_dressing_room_title")
            .assertIsDisplayed()
            .assert(hasText("Midnight Couture"))

        // Under Robolectric (no native Filament GPU backend), the safe 2D fallback & status banner render cleanly.
        awaitComposeCondition {
            composeRule.onAllNodesWithTag("offline_dressing_room_2d_fallback").fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("offline_dressing_room_asset_banner").assertIsDisplayed()

        // Pose and studio lighting preset chips are interactive.
        val _ = composeRule.onNodeWithTag("offline_dressing_room_pose_wave").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("offline_dressing_room_light_rim_drama").performScrollTo().performClick()

        // Queue outfit for next login directly from the dressing room sheet.
        val _ = composeRule.onNodeWithTag("offline_dressing_room_queue_action").performScrollTo().performClick()
        awaitComposeCondition {
            host.offlineOutboxStore.loadItems(aliceScope).any { item ->
                val payload = item.payload
                payload is OfflineOutboxPayload.DeferredOutfitEquip &&
                    payload.folderId == outfitId.toString()
            }
        }
        // Strictly offline: session must remain disconnected.
        assertEquals(ConnectionState.DISCONNECTED, host.session.state.value)

        // Close sheet cleanly.
        val _ = composeRule.onNodeWithTag("offline_dressing_room_close").performScrollTo().performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithTag("offline_dressing_room_sheet").fetchSemanticsNodes().isEmpty()
        }
    }

    private fun awaitComposeCondition(predicate: () -> Boolean) {
        val mainLooper = shadowOf(app.mainLooper)
        val previousAutoAdvance = composeRule.mainClock.autoAdvance
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.waitUntil(timeoutMillis = 10_000L) {
                mainLooper.idle()
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
                if (predicate()) {
                    true
                } else {
                    Thread.yield()
                    false
                }
            }
        } finally {
            composeRule.mainClock.autoAdvance = previousAutoAdvance
        }
        assertTrue("Condition was not satisfied after draining main looper and Compose frames", predicate())
    }
}
