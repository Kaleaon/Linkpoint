package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ExperienceSummary
import app.linkpoint.core.model.ParcelExperiencesState
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.RegionExperiencesState
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class LandAndEstateExperiencesComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val selfId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val otherId = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val expNeon = UUID.fromString("aaaaaaaa-1111-1111-1111-111111111111")
    private val expTeleport = UUID.fromString("bbbbbbbb-2222-2222-2222-222222222222")
    private val expBlocked = UUID.fromString("cccccccc-3333-3333-3333-333333333333")
    private val expKey = UUID.fromString("dddddddd-4444-4444-4444-444444444444")

    @Suppress("UNCHECKED_CAST")
    private fun setField(session: ViewerSession, name: String, value: Any?) {
        val field = ViewerSession::class.java.getDeclaredField(name)
        field.isAccessible = true
        val current = field.get(session)
        if (current is MutableStateFlow<*>) {
            (current as MutableStateFlow<Any?>).value = value
        } else {
            field.set(session, value)
        }
    }

    @Test
    fun parcelAdminExperiencesTabDisplaysEnrichedCardsAndGatesNonManagers() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        setField(session, "_state", ConnectionState.CONNECTED)
        setField(session, "agentIdBacking", selfId)
        setField(
            session,
            "_region",
            RegionInfo(
                name = "Mainland",
                access = 21,
                handle = 1L,
                simOwner = otherId,
                isEstateManager = false,
            ),
        )
        setField(
            session,
            "_parcel",
            ParcelInfo(
                localId = 12,
                name = "Starlight Arcade",
                description = "Arcade parcel",
                areaSqm = 4096,
                ownerId = otherId,
                maxPrims = 1406,
                totalPrims = 937,
                musicUrl = "",
                mediaUrl = "",
                parcelFlags = 0L,
            ),
        )
        setField(
            session,
            "_parcelExperiences",
            ParcelExperiencesState(
                parcelLocalId = 12,
                allowedIds = listOf(expNeon, expTeleport),
                blockedIds = listOf(expBlocked),
                summaries = mapOf(
                    expNeon to ExperienceSummary(expNeon, "Neon Quest RPG", ownerName = "Linden Games", maturity = 21),
                    expTeleport to ExperienceSummary(expTeleport, "Teleport Hub Grid", ownerName = "Aria Voss", maturity = 13),
                    expBlocked to ExperienceSummary(expBlocked, "Noisy Teleporter", ownerName = "Spam Co", maturity = 42),
                ),
                loaded = true,
                capabilitiesAvailable = true,
                findByNameAvailable = true,
            ),
        )
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "experiences")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    ParcelAdminScreen(host = app.host)
                }
            }
        }

        // Read-only notice visible for non-owner
        val _ = composeRule.onNodeWithTag("parcel_readonly_banner").assertIsDisplayed()

        // Filter chips and Add button meet >= 48dp floor
        val _ = composeRule.onNodeWithTag("parcel_experiences_chip_allowed")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("parcel_experiences_chip_blocked")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("parcel_experiences_add_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsNotEnabled()

        // Enriched Experience cards and disabled Remove buttons
        val _ = composeRule.onNodeWithText("Neon Quest RPG").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Owner: Linden Games · Moderate").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("parcel_experience_remove_$expNeon")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assertIsNotEnabled()

        // Switch to Blocked chip
        val _ = composeRule.onNodeWithTag("parcel_experiences_chip_blocked").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Noisy Teleporter").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun estateAdminExperiencesTabShowsKeyAllowedBlockedAndUnsupportedStateOnOpenSim() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        setField(session, "_state", ConnectionState.CONNECTED)
        setField(session, "agentIdBacking", selfId)
        setField(
            session,
            "_region",
            RegionInfo(
                name = "Aurelia Estate",
                access = 21,
                handle = 1L,
                simOwner = selfId,
                isEstateManager = true,
            ),
        )
        setField(
            session,
            "_regionExperiences",
            RegionExperiencesState(
                keyIds = listOf(expKey),
                allowedIds = listOf(expNeon),
                blockedIds = listOf(expBlocked),
                summaries = mapOf(
                    expKey to ExperienceSummary(expKey, "Estate Key Exp", ownerName = "Estate Admin", maturity = 13),
                    expNeon to ExperienceSummary(expNeon, "Neon Quest RPG", ownerName = "Linden Games", maturity = 21),
                    expBlocked to ExperienceSummary(expBlocked, "Disruptive Exp", ownerName = "Griefer", maturity = 42),
                ),
                loaded = true,
                capabilitiesAvailable = true,
                findByNameAvailable = true,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    EstateAdminTabs(
                        host = app.host,
                        isConnected = true,
                        canManageEstate = true,
                        disconnectedMsg = "Disconnected",
                        onStatus = {},
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("estate_admin_tab_experiences")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        // All 3 Estate chips render with >= 48dp touch targets
        val _ = composeRule.onNodeWithTag("estate_experiences_chip_key").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("estate_experiences_chip_allowed").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("estate_experiences_chip_blocked").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("estate_experiences_add_btn").assertIsEnabled()

        val _ = composeRule.onNodeWithText("Estate Key Exp").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("estate_experiences_chip_allowed").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Neon Quest RPG").assertIsDisplayed()

        // Flip to unsupported-grid state (e.g., OpenSim)
        setField(
            session,
            "_regionExperiences",
            RegionExperiencesState(capabilitiesAvailable = false),
        )
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("estate_experiences_unsupported_state").assertIsDisplayed()
    }

    @Test
    fun landExperiencesPanelSupportsUuidAddAndSingleTapRemoveInThreeTapsOrFewer() {
        val addedCalls = mutableListOf<Pair<LandExperienceListKind, UUID>>()
        val removedCalls = mutableListOf<Pair<LandExperienceListKind, UUID>>()
        val newExpId = UUID.fromString("eeeeeeee-5555-5555-5555-555555555555")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                LandExperiencesPanel(
                    scopeTag = "test",
                    categories = listOf(LandExperienceListKind.ALLOWED, LandExperienceListKind.BLOCKED),
                    listsByCategory = mapOf(
                        LandExperienceListKind.ALLOWED to listOf(expNeon),
                        LandExperienceListKind.BLOCKED to emptyList(),
                    ),
                    summaries = mapOf(
                        expNeon to ExperienceSummary(expNeon, "Neon Quest RPG", ownerName = "Linden Games", maturity = 21),
                    ),
                    isConnected = true,
                    capabilitiesAvailable = true,
                    findByNameAvailable = false,
                    canEdit = true,
                    loading = false,
                    error = null,
                    helperTextFor = { "Helper" },
                    onAddExperience = { kind, id ->
                        addedCalls += kind to id
                        Result.success(Unit)
                    },
                    onRemoveExperience = { kind, id ->
                        removedCalls += kind to id
                        Result.success(Unit)
                    },
                    onRefresh = {},
                    onSearchByName = { Result.success(emptyList()) },
                )
            }
        }

        // Single-tap Remove (1 tap)
        val _ = composeRule.onNodeWithTag("test_experience_remove_$expNeon").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(LandExperienceListKind.ALLOWED to expNeon), removedCalls)

        // Add Experience by UUID (Tap 1: Add Experience button, enter UUID, Tap 2: Add by UUID)
        val _ = composeRule.onNodeWithTag("test_experiences_add_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("test_experiences_add_input").performTextInput(newExpId.toString())
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("test_experiences_add_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(LandExperienceListKind.ALLOWED to newExpId), addedCalls)
    }
}
