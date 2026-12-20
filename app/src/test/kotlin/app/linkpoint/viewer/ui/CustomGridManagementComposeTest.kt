package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.login.Grid
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.SavedAccountProfile
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1400dp", application = TestLinkpointApp::class)
class CustomGridManagementComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun advanceManualFrames(count: Int = 3) {
        Snapshot.sendApplyNotifications()
        for (i in 0 until count) {
            composeRule.mainClock.advanceTimeByFrame()
        }
    }

    @Test
    fun countAffectedSavedAccountsMatchesExclusiveAndSharedScopes() {
        val alpha = Grid(
            key = "custom-alpha",
            label = "Alpha Grid",
            loginUrl = "https://alpha.example.test:8002/",
        )
        val beta = Grid(
            key = "custom-beta",
            label = "Beta Grid",
            loginUrl = "https://beta.example.test:8002/",
        )
        val alphaAlias = Grid(
            key = "custom-alpha-alias",
            label = "Alpha Alias",
            loginUrl = "https://alpha.example.test:8002/",
        )

        val accounts = listOf(
            SavedAccountProfile(gridKey = "custom-alpha", gridLabel = "Alpha Grid", residentName = "Alice Tester"),
            SavedAccountProfile(gridKey = "custom-alpha", gridLabel = "Alpha Grid", residentName = "Bob Tester"),
            SavedAccountProfile(gridKey = "custom-beta", gridLabel = "Beta Grid", residentName = "Carol Tester"),
            SavedAccountProfile(gridKey = Grid.AGNI.key, gridLabel = Grid.AGNI.label, residentName = "Dana Resident"),
        )

        assertEquals(2, countAffectedSavedAccountsForCustomGrid(alpha, listOf(alpha, beta), accounts))
        assertEquals(1, countAffectedSavedAccountsForCustomGrid(beta, listOf(alpha, beta), accounts))
        assertEquals(0, countAffectedSavedAccountsForCustomGrid(alpha, listOf(alpha, beta), emptyList()))

        // When another custom grid shares the same canonical cache key, only profiles explicitly bound to the deleted key count.
        assertEquals(0, countAffectedSavedAccountsForCustomGrid(alphaAlias, listOf(alpha, alphaAlias), accounts))
        assertEquals(2, countAffectedSavedAccountsForCustomGrid(alpha, listOf(alpha, alphaAlias), accounts))
    }

    @Test
    fun loginScreenDeleteCustomGridRequiresConfirmationAndRespectsCancelThenConfirm() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val customGrid = Grid(
            key = "custom-confirm-test",
            label = "Confirm Test Grid",
            loginUrl = "https://confirm-grid.example.test:8002/",
        )
        val _ = host.prefs.addCustomGrid(customGrid)
        host.customGrids.value = host.prefs.loadCustomGrids()
        host.selectActiveGrid(customGrid.key)
        val _ = host.prefs.upsertSavedAccount(
            SavedAccountProfile(gridKey = customGrid.key, gridLabel = customGrid.label, residentName = "Alice Tester"),
        )
        val _ = host.prefs.upsertSavedAccount(
            SavedAccountProfile(gridKey = customGrid.key, gridLabel = customGrid.label, residentName = "Bob Tester"),
        )
        host.savedAccounts.value = host.prefs.loadSavedAccounts()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                LoginScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        // Open grid dropdown and tap the inline delete icon.
        val _ = composeRule.onNodeWithTag("login_grid_selector").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("login_delete_grid_${customGrid.key}").performClick()
        composeRule.waitForIdle()

        // Confirmation dialog appears with grid label, exact account count, and erased local data summary; grid is NOT deleted yet.
        val expectedMessage = app.resources.getQuantityString(
            R.plurals.shell_login_confirm_delete_grid_message_with_accounts,
            2,
            customGrid.label,
            2,
        )
        val _ = composeRule.onNodeWithText(app.getString(R.string.shell_login_confirm_delete_grid_title))
            .assertIsDisplayed()
        val _ = composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()
        assertTrue(
            "Custom grid must remain until deletion is confirmed",
            host.customGrids.value.any { it.key == customGrid.key },
        )
        assertEquals(2, host.savedAccounts.value.count { it.gridKey == customGrid.key })

        // Tapping Cancel keeps the custom grid and its saved accounts intact.
        val _ = composeRule.onNodeWithTag("login_delete_grid_dismiss").performClick()
        composeRule.waitForIdle()
        assertTrue(host.customGrids.value.any { it.key == customGrid.key })
        assertEquals(2, host.savedAccounts.value.count { it.gridKey == customGrid.key })

        // Re-open, tap delete, and confirm deletion -> grid and saved accounts are removed and active grid resets to Agni.
        val _ = composeRule.onNodeWithTag("login_grid_selector").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("login_delete_grid_${customGrid.key}").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("login_delete_grid_confirm").performClick()
        composeRule.waitForIdle()

        assertFalse(host.customGrids.value.any { it.key == customGrid.key })
        assertEquals(0, host.savedAccounts.value.count { it.gridKey == customGrid.key })
        assertEquals(Grid.AGNI.key, host.prefs.gridKey)
    }

    @Test
    fun loginScreenDeleteCustomGridShowsZeroAccountMessageVariant() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val customGrid = Grid(
            key = "custom-empty-grid",
            label = "Empty Grid",
            loginUrl = "https://empty-grid.example.test:8002/",
        )
        val _ = host.prefs.addCustomGrid(customGrid)
        host.customGrids.value = host.prefs.loadCustomGrids()
        host.savedAccounts.value = emptyList()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                LoginScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("login_grid_selector").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("login_delete_grid_${customGrid.key}").performClick()
        composeRule.waitForIdle()

        val expectedMessage = app.getString(
            R.string.shell_login_confirm_delete_grid_message_no_accounts,
            customGrid.label,
        )
        val _ = composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()

        // Clean up by confirming deletion.
        val _ = composeRule.onNodeWithTag("login_delete_grid_confirm").performClick()
        composeRule.waitForIdle()
        assertFalse(host.customGrids.value.any { it.key == customGrid.key })
    }

    @Test
    fun addCustomGridDialogCancelWhileProbingCancelsJobWithoutErrorOrSaving() {
        var dialogOpen by mutableStateOf(true)
        var probeCancelled = false
        var savedGridCount = 0
        val probeGate = CompletableDeferred<Unit>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                if (dialogOpen) {
                    AddCustomGridDialog(
                        initialUri = "https://slow.grid.example:8002/",
                        onDismiss = { dialogOpen = false },
                        onAddGrid = { _, _ ->
                            try {
                                probeGate.await()
                                savedGridCount += 1
                            } catch (e: CancellationException) {
                                probeCancelled = true
                                throw e
                            }
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        try {
            val _ = composeRule.onNodeWithTag("custom_grid_confirm").performClick()
            advanceManualFrames()

            val _ = composeRule.onNodeWithTag("custom_grid_cancel").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("custom_grid_cancel").performClick()
            advanceManualFrames()

            assertTrue("Expected in-flight probe coroutine to be cancelled on Cancel", probeCancelled)
            assertFalse("Expected dialog to close on Cancel while probing", dialogOpen)
            assertEquals("Cancelled probe must not save the grid", 0, savedGridCount)
            composeRule.onNodeWithTag("custom_grid_error").assertDoesNotExist()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun addCustomGridDialogDisposalWhileProbingCancelsActiveJob() {
        var dialogOpen by mutableStateOf(true)
        var probeCancelled = false
        val probeGate = CompletableDeferred<Unit>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                if (dialogOpen) {
                    AddCustomGridDialog(
                        initialUri = "https://disposed.grid.example:8002/",
                        onDismiss = { dialogOpen = false },
                        onAddGrid = { _, _ ->
                            try {
                                probeGate.await()
                            } catch (e: CancellationException) {
                                probeCancelled = true
                                throw e
                            }
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        try {
            val _ = composeRule.onNodeWithTag("custom_grid_confirm").performClick()
            advanceManualFrames()

            dialogOpen = false
            advanceManualFrames()

            assertTrue("Expected in-flight probe coroutine to be cancelled on disposal", probeCancelled)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }
}
