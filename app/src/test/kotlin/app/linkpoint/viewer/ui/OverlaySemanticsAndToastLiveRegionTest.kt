package app.linkpoint.viewer.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.SemanticsProperties
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.accessibleOverlayPane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Semantics and source-contract tests for [Modifier.accessibleOverlayPane] on
 * `PlacesDrawer`, `SnapshotPreviewSheet`, and `NotificationCenterDrawer`, and
 * [AlertToastAccessibility] live regions on `AlertToastHost` (WCAG 2.2 SC 2.4.3, 4.1.2, 4.1.3).
 */
class OverlaySemanticsAndToastLiveRegionTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun alertRecord(
        id: String = "alert-1",
        title: String = "Simulator Alert",
        body: String = "Welcome to Ahern.",
        requiresCaution: Boolean = false,
        modal: Boolean = false,
    ): NotificationRecord = NotificationRecord(
        id = id,
        category = NotificationCategory.ALERTS,
        kind = NotificationKind.SIMULATOR_ALERT,
        title = title,
        body = body,
        timestampMs = 1_700_000_000_000L,
        requiresCaution = requiresCaution,
        modal = modal,
    )

    @Test
    fun accessibleOverlayPaneSetsPaneTitleAndTraversalGroupWithoutClearingDescendants() {
        for (title in listOf("Places", "Snapshot Preview", "Notifications")) {
            val modifier = Modifier.accessibleOverlayPane(title) as SemanticsModifier
            val config = modifier.semanticsConfiguration
            assertEquals(title, config[SemanticsProperties.PaneTitle])
            assertEquals(true, config[SemanticsProperties.IsTraversalGroup])
            assertFalse(
                "Overlay pane must not clear descendant semantics",
                config.isClearingSemantics,
            )

            val builtConfig = SemanticsConfiguration().apply(
                AccessibleControlsDefaults.buildOverlayPaneSemantics(title),
            )
            assertEquals(title, builtConfig[SemanticsProperties.PaneTitle])
            assertEquals(true, builtConfig[SemanticsProperties.IsTraversalGroup])
        }
    }

    @Test
    fun alertToastLiveRegionUsesPoliteForRoutineAlertsAndAssertiveForCriticalAlerts() {
        val routineAlert = alertRecord(
            id = "routine-1",
            title = "Simulator Alert",
            body = "Parcel music stream updated.",
            requiresCaution = false,
            modal = false,
        )
        assertFalse(AlertToastAccessibility.isCriticalOrErrorAlert(routineAlert))
        val routineMod = with(AlertToastAccessibility) {
            Modifier.alertToastLiveRegion(routineAlert)
        } as SemanticsModifier
        assertEquals(
            LiveRegionMode.Polite,
            routineMod.semanticsConfiguration[SemanticsProperties.LiveRegion],
        )

        val cautionAlert = alertRecord(
            id = "caution-1",
            title = "Security Warning",
            body = "Script requested debit permission.",
            requiresCaution = true,
        )
        assertTrue(AlertToastAccessibility.isCriticalOrErrorAlert(cautionAlert))
        val cautionMod = with(AlertToastAccessibility) {
            Modifier.alertToastLiveRegion(cautionAlert)
        } as SemanticsModifier
        assertEquals(
            LiveRegionMode.Assertive,
            cautionMod.semanticsConfiguration[SemanticsProperties.LiveRegion],
        )

        val restartAlert = alertRecord(
            id = "restart-1",
            title = "Simulator Alert",
            body = "This region will restart in 5 minutes.",
        )
        assertTrue(AlertToastAccessibility.isCriticalOrErrorAlert(restartAlert))
        val restartMod = with(AlertToastAccessibility) {
            Modifier.alertToastLiveRegion(restartAlert)
        } as SemanticsModifier
        assertEquals(
            LiveRegionMode.Assertive,
            restartMod.semanticsConfiguration[SemanticsProperties.LiveRegion],
        )

        val modalAlert = alertRecord(
            id = "modal-1",
            title = "Estate Alert",
            body = "Urgent estate notice.",
            modal = true,
        )
        assertTrue(AlertToastAccessibility.isCriticalOrErrorAlert(modalAlert))
        val modalMod = with(AlertToastAccessibility) {
            Modifier.alertToastLiveRegion(modalAlert)
        } as SemanticsModifier
        assertEquals(
            LiveRegionMode.Assertive,
            modalMod.semanticsConfiguration[SemanticsProperties.LiveRegion],
        )
    }

    @Test
    fun drawersSheetsAndAlertToastHostWireOverlaySemanticsAndLiveRegions() {
        val placesSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/PlacesDrawer.kt")
        val placesDrawerFn = placesSource.substringAfter("fun PlacesDrawer(")
        assertTrue(
            "PlacesDrawer must resolve localized pane title from R.string.world_map_places",
            placesDrawerFn.contains("val placesTitle = stringResource(R.string.world_map_places)"),
        )
        assertTrue(
            "PlacesDrawer root Surface must attach accessibleOverlayPane(placesTitle)",
            placesDrawerFn.contains(".accessibleOverlayPane(placesTitle)"),
        )

        val snapshotSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/SnapshotPreviewSheet.kt")
        val snapshotSheetFn = snapshotSource.substringAfter("fun SnapshotPreviewSheet(")
        assertTrue(
            "SnapshotPreviewSheet must resolve localized pane title from R.string.snapshot_preview_title",
            snapshotSheetFn.contains("val sheetTitle = stringResource(R.string.snapshot_preview_title)"),
        )
        assertTrue(
            "SnapshotPreviewSheet root Surface must attach accessibleOverlayPane(sheetTitle)",
            snapshotSheetFn.contains(".accessibleOverlayPane(sheetTitle)"),
        )

        val notificationSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/NotificationCenterUi.kt")
        val notificationDrawerFn = notificationSource.substringAfter("fun NotificationCenterDrawer(")
        assertTrue(
            "NotificationCenterDrawer must resolve localized pane title from R.string.shell_notification_center_notifications",
            notificationDrawerFn.contains(
                "val drawerTitle = stringResource(R.string.shell_notification_center_notifications)",
            ),
        )
        assertTrue(
            "NotificationCenterDrawer root Surface must attach accessibleOverlayPane(drawerTitle)",
            notificationDrawerFn.contains(".accessibleOverlayPane(drawerTitle)"),
        )

        val alertToastHostFn = notificationSource
            .substringAfter("fun AlertToastHost(")
            .substringBefore("fun SimulatorAlertModalDialog(")
        assertTrue(
            "AlertToastHost must attach alertToastLiveRegion(item) on toast cards",
            alertToastHostFn.contains(".alertToastLiveRegion(item)"),
        )
    }
}
