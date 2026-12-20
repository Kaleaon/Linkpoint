package app.linkpoint.viewer.ui

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.AvatarGroupEntry
import app.linkpoint.core.model.AvatarPickDetail
import app.linkpoint.core.model.AvatarPickSummary
import app.linkpoint.core.model.AvatarProfile
import app.linkpoint.core.model.GroupProfile
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.AsyncLoadState
import app.linkpoint.viewer.ui.components.loadAsyncListOrError
import app.linkpoint.viewer.ui.components.loadAsyncOrError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ProfileAsyncLoadStateComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testAvatarId = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val testGroupId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
    private val testPickId = UUID.fromString("99999999-8888-7777-6666-555555555555")

    private fun sampleProfile(): AvatarProfile = AvatarProfile(
        id = testAvatarId,
        about = "Explorer of virtual worlds",
        bornOn = "04/12/2018",
        partnerId = null,
        profileUrl = "https://example.org/aria",
        flags = 0L,
    )

    private fun sampleGroupEntry(): AvatarGroupEntry = AvatarGroupEntry(
        groupId = testGroupId,
        groupName = "Builders Guild",
    )

    private fun sampleGroupProfile(): GroupProfile = GroupProfile(
        groupId = testGroupId,
        name = "Builders Guild",
        charter = "Weekly sandbox builds and mentoring.",
        memberTitle = "Builder",
        founderId = testAvatarId,
        insigniaId = Messages.NULL_UUID,
        membershipFee = 0,
        openEnrollment = true,
        memberCount = 42,
        roleCount = 3,
    )

    @Test
    fun loadAsyncHelpersMapSuccessNullEmptyErrorAndRethrowCancellation() = runBlocking {
        val loaded = loadAsyncOrError("Failed") { "ok" }
        assertEquals(AsyncLoadState.Loaded("ok"), loaded)

        val nullResult = loadAsyncOrError<String>("Failed") { null }
        assertEquals(AsyncLoadState.Error("Failed"), nullResult)

        val thrownResult = loadAsyncOrError<String>("Failed") { error("boom") }
        assertEquals(AsyncLoadState.Error("Failed"), thrownResult)

        var cancellationPropagated = false
        try {
            val _ = loadAsyncOrError<String>("Failed") { throw CancellationException("cancelled") }
        } catch (_: CancellationException) {
            cancellationPropagated = true
        }
        assertTrue("loadAsyncOrError must rethrow CancellationException", cancellationPropagated)

        val emptyList = loadAsyncListOrError<String>("List failed", "Empty") { emptyList() }
        assertEquals(AsyncLoadState.Empty("Empty"), emptyList)

        val nonEmptyList = loadAsyncListOrError("List failed", "Empty") { listOf("Pick A") }
        assertEquals(AsyncLoadState.Loaded(listOf("Pick A")), nonEmptyList)

        val listError = loadAsyncListOrError<String>("List failed", "Empty") { error("timeout") }
        assertEquals(AsyncLoadState.Error("List failed"), listError)

        var listCancellationPropagated = false
        try {
            val _ = loadAsyncListOrError<String>("List failed", "Empty") {
                throw CancellationException("cancelled")
            }
        } catch (_: CancellationException) {
            listCancellationPropagated = true
        }
        assertTrue("loadAsyncListOrError must rethrow CancellationException", listCancellationPropagated)
    }

    @Test
    fun profileScreenNullProfileShowsErrorCardWithRetryAndNoDashPlaceholder() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_PROFILE, "2nd_life")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileScreen(
                    host = app.host,
                    selfIdOverride = testAvatarId,
                    loadProfile = { null },
                    loadPicks = { emptyList() },
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("profile_screen").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("profile_2nd_life_error").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.profile_load_failed)).assertIsDisplayed()
        val retryNode = composeRule.onNodeWithTag("profile_2nd_life_retry")
        val _ = retryNode.assertIsDisplayed()
        val _ = retryNode.assertHeightIsAtLeast(48.dp)
        val _ = retryNode.assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithText("Born: —").assertDoesNotExist()
    }

    @Test
    fun profileScreenRetryTransitionsToLoadingAndRecoversProfile() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_PROFILE, "2nd_life")
        var attempts = 0
        val secondAttemptGate = CompletableDeferred<AvatarProfile?>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileScreen(
                    host = app.host,
                    selfIdOverride = testAvatarId,
                    loadProfile = {
                        attempts++
                        if (attempts == 1) {
                            throw IllegalStateException("grid offline")
                        }
                        secondAttemptGate.await()
                    },
                    loadPicks = { emptyList() },
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, attempts)
        val _ = composeRule.onNodeWithTag("profile_2nd_life_error").assertIsDisplayed()

        composeRule.mainClock.autoAdvance = false
        val _ = composeRule.onNodeWithTag("profile_2nd_life_retry")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Snapshot.sendApplyNotifications()
            composeRule.mainClock.advanceTimeByFrame()
            ShadowLooper.idleMainLooper()
            attempts == 2
        }

        assertEquals(2, attempts)
        composeRule.mainClock.advanceTimeByFrame()
        val _ = composeRule.onNodeWithTag("profile_2nd_life_loading").assertIsDisplayed()

        val _ = secondAttemptGate.complete(sampleProfile())
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithText("Explorer of virtual worlds").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Born: 04/12/2018").assertIsDisplayed()
    }

    @Test
    fun profileScreenPicksErrorShowsRetryInsteadOfEmptyAndRecoversOnRetry() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_PROFILE, "picks")
        var pickAttempts = 0
        val retryGate = CompletableDeferred<List<AvatarPickSummary>>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileScreen(
                    host = app.host,
                    selfIdOverride = testAvatarId,
                    loadProfile = { sampleProfile() },
                    loadPicks = {
                        pickAttempts++
                        if (pickAttempts == 1) {
                            throw IllegalStateException("picks failed")
                        }
                        retryGate.await()
                    },
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, pickAttempts)
        val _ = composeRule.onNodeWithTag("profile_picks_error").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.profile_picks_load_failed)).assertIsDisplayed()
        composeRule.onNodeWithTag("profile_picks_empty").assertDoesNotExist()

        val retryNode = composeRule.onNodeWithTag("profile_picks_retry")
        val _ = retryNode.assertIsDisplayed()
        val _ = retryNode.assertHeightIsAtLeast(48.dp)
        val _ = retryNode.assertWidthIsAtLeast(48.dp)

        composeRule.mainClock.autoAdvance = false
        val _ = retryNode.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Snapshot.sendApplyNotifications()
            composeRule.mainClock.advanceTimeByFrame()
            ShadowLooper.idleMainLooper()
            pickAttempts == 2
        }

        assertEquals(2, pickAttempts)
        composeRule.mainClock.advanceTimeByFrame()
        val _ = composeRule.onNodeWithTag("profile_picks_loading").assertIsDisplayed()

        val _ = retryGate.complete(listOf(AvatarPickSummary(testPickId, "Sunset Beach")))
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithText("Sunset Beach").assertIsDisplayed()
    }

    @Test
    fun profileScreenDisconnectedShowsErrorStateOnBothTabs() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_PROFILE, "2nd_life")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileScreen(
                    host = app.host,
                    selfIdOverride = null,
                    loadProfile = { error("should not be called when disconnected") },
                    loadPicks = { error("should not be called when disconnected") },
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("profile_2nd_life_error").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.profile_load_failed)).assertIsDisplayed()
        composeRule.onNodeWithText("Born: —").assertDoesNotExist()

        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_PROFILE, "picks")
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("profile_picks_error").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.profile_picks_load_failed)).assertIsDisplayed()
        composeRule.onNodeWithTag("profile_picks_empty").assertDoesNotExist()
    }

    @Test
    fun profileScreenLeavingMidFetchCancelsCleanly() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_PROFILE, "2nd_life")
        var showScreen by mutableStateOf(true)
        var profileCancelled = false
        var picksCancelled = false

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                if (showScreen) {
                    ProfileScreen(
                        host = app.host,
                        selfIdOverride = testAvatarId,
                        loadProfile = {
                            try {
                                CompletableDeferred<AvatarProfile?>().await()
                            } catch (e: CancellationException) {
                                profileCancelled = true
                                throw e
                            }
                        },
                        loadPicks = {
                            try {
                                CompletableDeferred<List<AvatarPickSummary>>().await()
                            } catch (e: CancellationException) {
                                picksCancelled = true
                                throw e
                            }
                        },
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        val _ = composeRule.onNodeWithTag("profile_2nd_life_loading").assertIsDisplayed()

        composeRule.runOnUiThread {
            showScreen = false
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertTrue("Profile fetch coroutine should be cancelled on leave", profileCancelled)
        assertTrue("Picks fetch coroutine should be cancelled on leave", picksCancelled)
    }

    @Test
    fun groupInspectorNullOrErrorShowsRetryAndCloseAndRecoversOnRetry() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val group = sampleGroupEntry()
        var attempts = 0
        val retryGate = CompletableDeferred<GroupProfile?>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileGroupInspectorDialog(
                    host = app.host,
                    group = group,
                    onDismiss = {},
                    loadGroupProfile = {
                        attempts++
                        when (attempts) {
                            1 -> null
                            2 -> throw IllegalStateException("network drop")
                            else -> retryGate.await()
                        }
                    },
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, attempts)
        val _ = composeRule.onNodeWithTag("profile_group_inspector_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("profile_group_inspector_error").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("profile_group_inspector_close_btn").assertIsDisplayed()
        val retryBtn = composeRule.onNodeWithTag("profile_group_inspector_retry")
        val _ = retryBtn.assertIsDisplayed()
        val _ = retryBtn.assertHeightIsAtLeast(48.dp)
        val _ = retryBtn.assertWidthIsAtLeast(48.dp)

        // First retry throws -> still shows error card + Close button
        val _ = retryBtn.performClick()
        composeRule.waitForIdle()
        assertEquals(2, attempts)
        val _ = composeRule.onNodeWithTag("profile_group_inspector_error").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("profile_group_inspector_close_btn").assertIsDisplayed()

        // Second retry suspends in Loading -> then completes with loaded GroupProfile
        composeRule.mainClock.autoAdvance = false
        val _ = composeRule.onNodeWithTag("profile_group_inspector_retry")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Snapshot.sendApplyNotifications()
            composeRule.mainClock.advanceTimeByFrame()
            ShadowLooper.idleMainLooper()
            attempts == 3
        }
        assertEquals(3, attempts)
        composeRule.mainClock.advanceTimeByFrame()
        val _ = composeRule.onNodeWithTag("profile_group_inspector_loading").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("profile_group_inspector_close_btn").assertIsDisplayed()

        val _ = retryGate.complete(sampleGroupProfile())
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithText("Weekly sandbox builds and mentoring.").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("profile_group_inspector_close_btn")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.social_info_close))
    }

    @Test
    fun groupInspectorDismissMidFetchCancelsCleanly() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val group = sampleGroupEntry()
        var showDialog by mutableStateOf(true)
        var groupCancelled = false

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                if (showDialog) {
                    ProfileGroupInspectorDialog(
                        host = app.host,
                        group = group,
                        onDismiss = { showDialog = false },
                        loadGroupProfile = {
                            try {
                                CompletableDeferred<GroupProfile?>().await()
                            } catch (e: CancellationException) {
                                groupCancelled = true
                                throw e
                            }
                        },
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        val _ = composeRule.onNodeWithTag("profile_group_inspector_loading").assertIsDisplayed()

        val _ = composeRule.onNodeWithTag("profile_group_inspector_close_btn").performClick()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertTrue("Group fetch coroutine should be cancelled on dismiss", groupCancelled)
    }

    @Test
    fun profileScreenHeroBannerPortraitStatusAndHelperFormatting() {
        assertEquals("secondlife:///app/agent/$testAvatarId/about", buildAgentProfileUri(testAvatarId))
        assertEquals("@aria.linden", formatResidentHandle("Aria Linden"))
        assertEquals("—", formatResidentHandle("   "))
        assertEquals(
            "@aria.linden · Online · Mainland Sandbox",
            buildProfileStatusLine("@aria.linden", "Online", "Mainland Sandbox"),
        )
        assertEquals(
            "@aria.linden · Offline",
            buildProfileStatusLine("@aria.linden", "Offline", null),
        )

        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_PROFILE, "2nd_life")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileScreen(
                    host = app.host,
                    selfIdOverride = testAvatarId,
                    loadProfile = {
                        sampleProfile().copy(
                            flags = ProfileFlagBits.ONLINE or ProfileFlagBits.ALLOW_PUBLISH,
                        )
                    },
                    loadPicks = { emptyList() },
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("profile_hero_banner")
            .assertIsDisplayed()
            .assertHeightIsEqualTo(158.dp)
        val _ = composeRule.onNodeWithTag("profile_hero_portrait")
            .assertIsDisplayed()
            .assertWidthIsEqualTo(76.dp)
            .assertHeightIsEqualTo(76.dp)
        val _ = composeRule.onNodeWithTag("profile_display_name")
            .assertIsDisplayed()
            .assertTextContains(app.host.activeAccountLabel())
        val _ = composeRule.onNodeWithTag("profile_status_line")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.presence_status_online), substring = true)
    }

    @Test
    fun profileScreenOverflowMenuCopiesShareUriAndResidentNameWithFeedback() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_PROFILE, "2nd_life")
        val copiedEntries = mutableListOf<Pair<String, String>>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileScreen(
                    host = app.host,
                    selfIdOverride = testAvatarId,
                    loadProfile = { sampleProfile() },
                    loadPicks = { emptyList() },
                    onCopyToClipboard = { _, label, text ->
                        copiedEntries += label to text
                        true
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val overflowBtn = composeRule.onNodeWithTag("profile_overflow_btn")
        val _ = overflowBtn
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("profile_menu_share")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, copiedEntries.size)
        assertEquals("secondlife:///app/agent/$testAvatarId/about", copiedEntries[0].second)
        val _ = composeRule.onNodeWithTag("profile_feedback_banner")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.social_profile_copied_uri))

        val _ = overflowBtn.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("profile_menu_copy_name")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(2, copiedEntries.size)
        assertEquals(app.host.activeAccountLabel(), copiedEntries[1].second)
        val _ = composeRule.onNodeWithTag("profile_feedback_banner")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.social_profile_copied_name))
    }

    @Test
    fun profileScreenLongBioScrollsCleanlyAndValidatesUrlsAndPartnerLink() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_PROFILE, "2nd_life")
        val partnerId = UUID.fromString("22222222-3333-4444-5555-666666666666")
        val openedUris = mutableListOf<Uri>()
        var openedPartner: Pair<UUID, String>? = null
        val longBio = buildString {
            repeat(18) { idx ->
                append("Paragraph ${idx + 1}: Building virtual spaces across mainland regions and exploring sandboxes.\n")
            }
            append("BIO_TAIL_SENTINEL")
        }

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileScreen(
                    host = app.host,
                    selfIdOverride = testAvatarId,
                    loadProfile = {
                        sampleProfile().copy(
                            about = longBio,
                            partnerId = partnerId,
                            profileUrl = "https://example.org/aria",
                            flags = ProfileFlagBits.ALLOW_PUBLISH,
                        )
                    },
                    loadPicks = { emptyList() },
                    onOpenPartnerProfile = { id, name -> openedPartner = id to name },
                    onOpenExternalUri = { _, uri ->
                        openedUris += uri
                        true
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("profile_card_2nd_life").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("profile_bio_text")
            .assertTextContains("BIO_TAIL_SENTINEL", substring = true)

        val _ = composeRule.onNodeWithTag("profile_scroll_container")
            .performScrollToNode(hasTestTag("profile_web_link"))
        val _ = composeRule.onNodeWithTag("profile_web_link")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(Uri.parse("https://example.org/aria")), openedUris)

        val _ = composeRule.onNodeWithTag("profile_scroll_container")
            .performScrollToNode(hasTestTag("profile_card_rezzed"))
        val _ = composeRule.onNodeWithTag("profile_card_rezzed").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("profile_search_status")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.social_profile_listed_in_search))
        val _ = composeRule.onNodeWithTag("profile_partner_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(partnerId, openedPartner?.first)
    }

    @Test
    fun profileScreenBlocksUnsafeProfileUrlScheme() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_PROFILE, "2nd_life")
        var openedAnyUri = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileScreen(
                    host = app.host,
                    selfIdOverride = testAvatarId,
                    loadProfile = {
                        sampleProfile().copy(profileUrl = "javascript:alert(1)")
                    },
                    loadPicks = { emptyList() },
                    onOpenExternalUri = { _, _ ->
                        openedAnyUri = true
                        true
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("profile_web_link").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("profile_web_unsafe_text").assertIsDisplayed()
        assertTrue("Unsafe URL scheme must never open external intent", !openedAnyUri)
    }

    @Test
    fun profileScreenPicksHidesRawUuidLoadsDetailsAndTeleports() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_PROFILE, "picks")
        val snapshotId = UUID.fromString("77777777-6666-5555-4444-333333333333")
        val detailGate = CompletableDeferred<AvatarPickDetail?>()
        var detailAttempts = 0
        var teleportedTarget: Triple<String, Float, Float>? = null
        var teleportedZ: Float? = null

        val sampleDetail = AvatarPickDetail(
            pickId = testPickId,
            creatorId = testAvatarId,
            topPick = false,
            parcelId = UUID.fromString("33333333-4444-5555-6666-777777777777"),
            name = "Sunset Beach",
            description = "Quiet coastal overlook with live music.",
            snapshotId = snapshotId,
            userName = "Aria Linden",
            originalName = "Sunset Beach",
            simName = "Coral Bay",
            posGlobalX = 256128.0,
            posGlobalY = 256064.0,
            posGlobalZ = 24.0,
            sortOrder = 0,
            enabled = true,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileScreen(
                    host = app.host,
                    selfIdOverride = testAvatarId,
                    loadProfile = { sampleProfile() },
                    loadPicks = { listOf(AvatarPickSummary(testPickId, "Sunset Beach")) },
                    loadPickDetail = { _, _ ->
                        detailAttempts++
                        if (detailAttempts == 1) {
                            null
                        } else {
                            detailGate.await()
                        }
                    },
                    onTeleportToPick = { sim, x, y, z ->
                        teleportedTarget = Triple(sim, x, y)
                        teleportedZ = z
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(testPickId.toString()).assertDoesNotExist()
        val pickRow = composeRule.onNodeWithTag("profile_pick_item_$testPickId")
        val _ = pickRow
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .performClick()
        composeRule.waitForIdle()
        val _ = pickRow
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))

        assertEquals(1, detailAttempts)
        val _ = composeRule.onNodeWithTag("profile_pick_detail_error").assertIsDisplayed()
        val retryDetailBtn = composeRule.onNodeWithTag("profile_pick_detail_retry")
        val _ = retryDetailBtn
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        composeRule.mainClock.autoAdvance = false
        val _ = retryDetailBtn.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Snapshot.sendApplyNotifications()
            composeRule.mainClock.advanceTimeByFrame()
            ShadowLooper.idleMainLooper()
            detailAttempts == 2
        }
        composeRule.mainClock.advanceTimeByFrame()
        val _ = composeRule.onNodeWithTag("profile_pick_detail_loading").assertIsDisplayed()

        val _ = detailGate.complete(sampleDetail)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("profile_scroll_container")
            .performScrollToNode(hasTestTag("profile_pick_teleport_btn"))
        val _ = composeRule.onNodeWithTag("profile_pick_snapshot").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Quiet coastal overlook with live music.").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("profile_pick_location")
            .assertIsDisplayed()
            .assertTextContains("Coral Bay (128, 64, 24)")

        val _ = composeRule.onNodeWithTag("profile_pick_teleport_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(Triple("Coral Bay", 128f, 64f), teleportedTarget)
        assertEquals(24f, teleportedZ)
    }
}
