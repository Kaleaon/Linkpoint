package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.viewer.LoginUi
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.CachedFavoriteLandmark
import app.linkpoint.viewer.data.CachedOutfitMetadata
import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.data.SavedAccountProfile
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

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey(host.palette.value)) {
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

    private fun awaitComposeCondition(predicate: () -> Boolean) {
        val mainLooper = shadowOf(app.mainLooper)
        for (attempt in 0 until 200) {
            mainLooper.idle()
            composeRule.waitForIdle()
            if (predicate()) return
            Thread.yield()
        }
        assertTrue("Condition was not satisfied after draining main looper and Compose frames", predicate())
    }
}
