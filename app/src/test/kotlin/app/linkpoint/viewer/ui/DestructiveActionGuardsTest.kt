package app.linkpoint.viewer.ui

import androidx.compose.material3.SnackbarHostState
import app.linkpoint.viewer.ui.components.UNDO_SNACKBAR_TIMEOUT_MS
import app.linkpoint.viewer.ui.components.showUndoSnackbar
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Behavioral and source-contract tests verifying that:
 * 1. Irreversible server, session, credential, and cache-root actions are gated behind
 *    [app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog].
 * 2. Local destructive resets capture pre-reset snapshots and offer a 5-second Undo snackbar
 *    with a 48dp action target.
 * 3. ParcelAdminScreen gates edits and object returns on `canManageParcel` and awaits
 *    authoritative simulator `ParcelProperties` updates instead of optimistic mutation.
 */
class DestructiveActionGuardsTest {
    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file =
            candidates.firstOrNull { it.exists() }
                ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun readCoreSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("..", relPath), File("core", relPath), File("../core", relPath))
        val file =
            candidates.firstOrNull { it.exists() }
                ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun undoSnackbarTimeoutIsFiveSecondsAndInvokesOnUndoWhenActionPerformed() = runBlocking {
        assertEquals(5_000L, UNDO_SNACKBAR_TIMEOUT_MS)
        val hostState = SnackbarHostState()
        var undone = false
        val job =
            launch {
                val result =
                    showUndoSnackbar(
                        hostState = hostState,
                        message = "Reset completed",
                        undoLabel = "Undo",
                        timeoutMs = 2_000L,
                        onUndo = { undone = true },
                    )
                assertTrue("showUndoSnackbar must return true when Undo is tapped", result)
            }

        // Wait until snackbar becomes active, then perform the Undo action.
        var attempts = 0
        while (hostState.currentSnackbarData == null && attempts < 100) {
            delay(10)
            attempts++
        }
        val current = hostState.currentSnackbarData
        assertTrue("Snackbar should be visible", current != null)
        current!!.performAction()
        job.join()
        assertTrue("onUndo callback must run when Undo action is performed", undone)
    }

    @Test
    fun undoSnackbarDismissesOnTimeoutWithoutCallingOnUndo() = runBlocking {
        val hostState = SnackbarHostState()
        var undone = false
        val result =
            showUndoSnackbar(
                hostState = hostState,
                message = "Reset completed",
                undoLabel = "Undo",
                timeoutMs = 60L,
                onUndo = { undone = true },
            )
        assertFalse("showUndoSnackbar must return false on timeout", result)
        assertFalse("onUndo must not run when snackbar times out", undone)
    }

    @Test
    fun irreversibleServerSessionAndCacheActionsUseConfirmDestructiveDialog() {
        val root = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")
        assertTrue(
            "Root.kt must provide LocalSnackbarHostState",
            root.contains("LocalSnackbarHostState provides snack"),
        )
        assertTrue(
            "Root.kt must confirm logout via ConfirmDestructiveDialog",
            root.contains("topbar_logout_button") && root.contains("ConfirmDestructiveDialog("),
        )
        assertTrue("Root.kt must use LinkpointSnackbarHost", root.contains("LinkpointSnackbarHost(snack)"))

        val worldActionSheet = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldActionSheet.kt")
        assertTrue(
            "WorldActionSheet delete must use ConfirmDestructiveDialog",
            worldActionSheet.contains("deleteObject") && worldActionSheet.contains("ConfirmDestructiveDialog("),
        )
        assertTrue(
            "WorldActionSheet returnObject must be confirmed via ConfirmDestructiveDialog",
            worldActionSheet.contains("session.returnObject(") &&
                worldActionSheet.contains("world_action_return_confirm") &&
                worldActionSheet.contains("ConfirmDestructiveDialog("),
        )
        assertTrue(
            "WorldActionSheet derenderPermanent must be confirmed via ConfirmDestructiveDialog",
            worldActionSheet.contains("host.derenderPermanent(") &&
                worldActionSheet.contains("world_action_derender_perm_confirm") &&
                worldActionSheet.contains("ConfirmDestructiveDialog("),
        )
        assertEquals(
            "WorldActionSheet must gate permanent delete, return, and permanent derender behind ConfirmDestructiveDialog",
            3,
            Regex("""ConfirmDestructiveDialog\(""").findAll(worldActionSheet).count(),
        )

        val buildStudio = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/BuildStudioSheet.kt")
        assertTrue(
            "BuildStudioSheet delete must use ConfirmDestructiveDialog",
            buildStudio.contains("deleteObject") && buildStudio.contains("ConfirmDestructiveDialog("),
        )

        val parcelAdmin = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ParcelAdminScreen.kt")
        assertTrue(
            "ParcelAdminScreen must gate returnParcelObjects behind ConfirmDestructiveDialog",
            parcelAdmin.contains("returnParcelObjects") && parcelAdmin.contains("ConfirmDestructiveDialog("),
        )
        assertTrue(
            "ParcelAdminScreen must tag both return buttons",
            parcelAdmin.contains("parcel_return_others") && parcelAdmin.contains("parcel_return_group"),
        )

        val cacheSettings = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/CacheSettingsSection.kt")
        assertTrue(
            "CacheSettingsSection must confirm cache-root switch and clears",
            cacheSettings.contains("setCacheLocationExternal") && cacheSettings.contains("clearAllCaches") &&
                cacheSettings.contains("ConfirmDestructiveDialog("),
        )

        val soundScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/SoundScreen.kt")
        assertTrue(
            "SoundScreen must confirm audio cache bucket clears",
            soundScreen.contains("clearCacheBucket") && soundScreen.contains("ConfirmDestructiveDialog("),
        )

        val bugReportUi = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/BugReportUi.kt")
        assertTrue(
            "BugReportUi must confirm MobileMaterialCompiler.clearCache",
            bugReportUi.contains("MobileMaterialCompiler.clearCache") &&
                bugReportUi.contains("ConfirmDestructiveDialog("),
        )

        val worldAo = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldAoDrawer.kt")
        assertTrue(
            "WorldAoDrawer must confirm deleteAoSet",
            worldAo.contains("deleteAoSet") && worldAo.contains("ConfirmDestructiveDialog("),
        )

        val mcp = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/McpControlCenterScreen.kt")
        assertTrue(
            "McpControlCenterScreen must confirm rotate token and clear audit log",
            mcp.contains("rotateMcpBearerToken") && mcp.contains("clearMcpAuditLog") &&
                mcp.contains("ConfirmDestructiveDialog("),
        )

        val presenceLogs = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/PresenceAndLogsUi.kt")
        assertTrue(
            "PresenceAndLogsUi must confirm removeSavedAccount",
            presenceLogs.contains("removeSavedAccount") && presenceLogs.contains("ConfirmDestructiveDialog("),
        )

        val poser = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/PoserDrawer.kt")
        assertTrue("PoserDrawer must confirm custom pose deletion", poser.contains("ConfirmDestructiveDialog("))
    }

    @Test
    fun localResetsProvideUndoSnackbarWith48dpActionTarget() {
        val undoComponent = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/UndoSnackbar.kt")
        assertTrue(
            "LinkpointSnackbarHost must enforce 48dp touch height on Undo action",
            undoComponent.contains("minHeight = 48.dp") && undoComponent.contains("undo_snackbar_action"),
        )

        val moreScreens = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ContactsScreen.kt")
        assertTrue(
            "ContactsScreen deleteContact must use showUndoSnackbar",
            moreScreens.contains("showUndoSnackbar") && moreScreens.contains("saveContact(removed)"),
        )

        val bugReportUi = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/BugReportUi.kt")
        assertTrue(
            "BugReportUi clearAll must snapshot and restore via showUndoSnackbar",
            bugReportUi.contains("snapshotReports()") && bugReportUi.contains("restoreReports(snapshot)") &&
                bugReportUi.contains("showUndoSnackbar"),
        )

        val controls = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ControlsSettingsScreen.kt")
        assertTrue(
            "ControlsSettingsScreen must undo Clear Pad and Reset Defaults",
            controls.contains("showUndoSnackbar") && controls.contains("InputConfig.DEFAULT"),
        )

        val outfits = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt")
        assertTrue(
            "OutfitsAppearanceScreen shape reset must use showUndoSnackbar",
            outfits.contains("showUndoSnackbar") && outfits.contains("onResetNeutral("),
        )

        val poser = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/PoserDrawer.kt")
        assertTrue(
            "PoserDrawer Reset All must use showUndoSnackbar and restoreAvatarPose",
            poser.contains("showUndoSnackbar") && poser.contains("restoreAvatarPose"),
        )
    }

    @Test
    fun parcelAdminGatesEditsOnCanManageParcelAndAwaitsSimulatorSync() {
        val parcelAdmin = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ParcelAdminScreen.kt")
        assertTrue(
            "ParcelAdminScreen must compute canManage via host.session.canManageParcel",
            parcelAdmin.contains("host.session.canManageParcel("),
        )
        assertTrue(
            "ParcelAdminScreen must display read-only banner for visitors",
            parcelAdmin.contains("parcel_readonly_banner"),
        )
        assertTrue(
            "ParcelAdminScreen must await parcelPropertiesRevision before confirming saves",
            parcelAdmin.contains("parcelPropertiesRevision"),
        )

        val session = readCoreSource("src/main/kotlin/app/linkpoint/core/ViewerSession.kt")
        val updatePropsFn =
            session
                .substringAfter("fun updateParcelProperties(")
                .substringBefore("fun updateParcelAccessList(")
        assertTrue("updateParcelProperties must check canManageParcel", updatePropsFn.contains("canManageParcel("))
        assertFalse(
            "updateParcelProperties must not optimistically mutate _parcel.value",
            updatePropsFn.contains("_parcel.value ="),
        )

        val updateAccessFn =
            session
                .substringAfter("fun updateParcelAccessList(")
                .substringBefore("fun returnParcelObjects(")
        assertTrue("updateParcelAccessList must check canManageParcel", updateAccessFn.contains("canManageParcel("))
        assertFalse(
            "updateParcelAccessList must not optimistically mutate _parcelBannedList.value",
            updateAccessFn.contains("_parcelBannedList.value ="),
        )
        assertFalse(
            "updateParcelAccessList must not optimistically mutate _parcelAllowedList.value",
            updateAccessFn.contains("_parcelAllowedList.value ="),
        )
    }

    @Test
    fun undoSnackbarTimeoutRegistryPreservesShellResolverAfterDrawerOverlayUnregisters() {
        val hostState = SnackbarHostState()
        val shellResolver: (Long) -> Long = { baseMs -> baseMs + 4_000L }
        val drawerResolver: (Long) -> Long = { baseMs -> baseMs + 2_000L }
        app.linkpoint.viewer.ui.components.UndoSnackbarTimeoutRegistry.register(hostState, shellResolver)
        app.linkpoint.viewer.ui.components.UndoSnackbarTimeoutRegistry.register(hostState, drawerResolver)
        assertEquals(
            7_000L,
            app.linkpoint.viewer.ui.components.UndoSnackbarTimeoutRegistry.resolve(hostState, UNDO_SNACKBAR_TIMEOUT_MS),
        )
        app.linkpoint.viewer.ui.components.UndoSnackbarTimeoutRegistry.unregister(hostState, drawerResolver)
        assertEquals(
            9_000L,
            app.linkpoint.viewer.ui.components.UndoSnackbarTimeoutRegistry.resolve(hostState, UNDO_SNACKBAR_TIMEOUT_MS),
        )
        app.linkpoint.viewer.ui.components.UndoSnackbarTimeoutRegistry.unregister(hostState, shellResolver)
        assertEquals(
            UNDO_SNACKBAR_TIMEOUT_MS,
            app.linkpoint.viewer.ui.components.UndoSnackbarTimeoutRegistry.resolve(hostState, UNDO_SNACKBAR_TIMEOUT_MS),
        )
    }
}
