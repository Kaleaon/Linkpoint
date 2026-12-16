package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.AvatarGroupEntry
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
@Config(sdk = [35], application = TestLinkpointApp::class)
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
}
