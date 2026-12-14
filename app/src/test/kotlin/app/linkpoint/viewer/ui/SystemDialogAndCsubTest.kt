package app.linkpoint.viewer.ui

import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.core.net.TelemetryEntry
import app.linkpoint.viewer.ScreenSubViewRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class SystemDialogAndCsubTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/$relativePath"),
            File("app/src/main/kotlin/$relativePath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun alertRecord(
        id: String = "alert:1",
        title: String = "Simulator Alert",
        body: String,
        status: NotificationStatus = NotificationStatus.UNREAD,
        kind: NotificationKind = NotificationKind.SIMULATOR_ALERT,
    ) = NotificationRecord(
        id = id,
        category = NotificationCategory.ALERTS,
        kind = kind,
        title = title,
        subtitle = "Estate",
        body = body,
        timestampMs = 1_000L,
        status = status,
        modal = true,
    )

    @Test
    fun `region restart detector identifies restart and shutdown simulator alerts only`() {
        assertTrue(
            RegionRestartAlertDetector.isRegionRestartAlert(
                alertRecord(body = "Da Boom will restart in 2 minutes for maintenance."),
            ),
        )
        assertTrue(
            RegionRestartAlertDetector.isRegionRestartAlert(
                alertRecord(body = "This region is restarting in 5 minutes."),
            ),
        )
        assertTrue(
            RegionRestartAlertDetector.isRegionRestartAlert(
                alertRecord(body = "Simulator is shutting down for rolling restart."),
            ),
        )
        assertFalse(
            RegionRestartAlertDetector.isRegionRestartAlert(
                alertRecord(body = "Welcome to Da Boom! Enjoy your stay."),
            ),
        )
        assertFalse(
            RegionRestartAlertDetector.isRegionRestartAlert(
                alertRecord(
                    body = "Region restart in 2 minutes",
                    kind = NotificationKind.SCRIPT_DIALOG,
                ),
            ),
        )
    }

    @Test
    fun `queue prioritizes caution permissions, region restart, teleport lures, payments, offers, and dialogs deterministically`() {
        val cautionPerm = ScriptPermissionPrompt(
            taskId = UUID.randomUUID(),
            itemId = UUID.randomUUID(),
            objectName = "Vendor",
            objectOwner = "Owner",
            questions = ScriptPermissionPrompt.PERM_DEBIT,
        )
        val normalPerm = ScriptPermissionPrompt(
            taskId = UUID.randomUUID(),
            itemId = UUID.randomUUID(),
            objectName = "Dance Ball",
            objectOwner = "Owner",
            questions = ScriptPermissionPrompt.PERM_TRIGGER_ANIMATION,
        )
        val restartAlert = alertRecord(
            id = "alert:restart",
            body = "Da Boom will restart in 2 minutes for maintenance.",
        )
        val generalAlert = alertRecord(
            id = "alert:info",
            body = "Parcel music stream updated.",
        )
        val readRestartAlert = alertRecord(
            id = "alert:old",
            body = "Region restart in 1 minute.",
            status = NotificationStatus.DISMISSED,
        )
        val lure = PendingOffer.Lure(
            id = UUID.randomUUID(),
            fromName = "Alex",
            text = "Join me at Da Boom",
        )
        val invOffer = PendingOffer.InventoryOffer(
            id = UUID.randomUUID(),
            fromName = "Shop",
            text = "Gift Box",
            fromId = UUID.randomUUID(),
            assetType = 6,
        )
        val payment = PaymentTarget.Resident(UUID.randomUUID(), "Merchant")
        val dialog = ScriptDialog(
            objectId = UUID.randomUUID(),
            objectName = "HUD",
            ownerName = "Owner",
            message = "Choose option",
            channel = -42,
            imageId = UUID(0, 0),
            buttons = listOf("Yes", "No"),
        )

        val queue = SystemDialogQueueBuilder.buildQueue(
            scriptPermissions = listOf(normalPerm, cautionPerm),
            notifications = listOf(generalAlert, readRestartAlert, restartAlert),
            offers = listOf(invOffer, lure),
            paymentTarget = payment,
            dialogs = listOf(dialog),
            doNotDisturb = false,
        )

        assertEquals(8, queue.size)
        assertTrue(queue[0] is SystemDialogMoment.CautionScriptPermission)
        assertTrue(queue[1] is SystemDialogMoment.RegionRestartAlert)
        assertTrue(queue[2] is SystemDialogMoment.TeleportOffer)
        assertTrue(queue[3] is SystemDialogMoment.PaymentPrompt)
        assertTrue(queue[4] is SystemDialogMoment.InventoryOrSocialOffer)
        assertTrue(queue[5] is SystemDialogMoment.ScriptPermission)
        assertTrue(queue[6] is SystemDialogMoment.SimulatorAlert)
        assertTrue(queue[7] is SystemDialogMoment.ScriptDialogPrompt)
    }

    @Test
    fun `do not disturb suppresses non-urgent prompts while preserving caution permissions, restart alerts, and payments`() {
        val cautionPerm = ScriptPermissionPrompt(
            taskId = UUID.randomUUID(),
            itemId = UUID.randomUUID(),
            objectName = "Vendor",
            objectOwner = "Owner",
            questions = ScriptPermissionPrompt.PERM_DEBIT,
        )
        val normalPerm = ScriptPermissionPrompt(
            taskId = UUID.randomUUID(),
            itemId = UUID.randomUUID(),
            objectName = "Chair",
            objectOwner = "Owner",
            questions = ScriptPermissionPrompt.PERM_TRIGGER_ANIMATION,
        )
        val restartAlert = alertRecord(
            id = "alert:restart",
            body = "Region will restart in 2 minutes.",
        )
        val lure = PendingOffer.Lure(UUID.randomUUID(), "Alex", "Come over")
        val payment = PaymentTarget.Resident(UUID.randomUUID(), "Merchant")
        val dialog = ScriptDialog(
            objectId = UUID.randomUUID(),
            objectName = "HUD",
            ownerName = "Owner",
            message = "Hi",
            channel = -1,
            imageId = UUID(0, 0),
            buttons = listOf("OK"),
        )

        val queue = SystemDialogQueueBuilder.buildQueue(
            scriptPermissions = listOf(normalPerm, cautionPerm),
            notifications = listOf(restartAlert),
            offers = listOf(lure),
            paymentTarget = payment,
            dialogs = listOf(dialog),
            doNotDisturb = true,
        )

        assertEquals(3, queue.size)
        assertTrue(queue[0] is SystemDialogMoment.CautionScriptPermission)
        assertTrue(queue[1] is SystemDialogMoment.RegionRestartAlert)
        assertTrue(queue[2] is SystemDialogMoment.PaymentPrompt)
    }

    @Test
    fun `csub registry covers all 21 canonical screens plus build, tracks active sub-views, rejects unknown ids, and resets cleanly`() {
        assertEquals(21, ScreenSubViewRegistry.CANONICAL_SCREENS.size)
        for (screen in ScreenSubViewRegistry.CANONICAL_SCREENS) {
            val entries = ScreenSubViewRegistry.CSUB[screen]
            assertTrue("Canonical screen $screen must be registered in CSUB", !entries.isNullOrEmpty())
        }
        assertTrue(
            "Android BUILD screen must remain registered in CSUB",
            !ScreenSubViewRegistry.CSUB[ScreenSubViewRegistry.SCREEN_BUILD].isNullOrEmpty(),
        )

        val registry = ScreenSubViewRegistry()

        assertEquals("local", registry.activeSubView(ScreenSubViewRegistry.SCREEN_CHAT))
        assertEquals("all", registry.activeSubView(ScreenSubViewRegistry.SCREEN_PEOPLE))
        assertEquals("avatar", registry.activeSubView(ScreenSubViewRegistry.SCREEN_RADAR))
        assertEquals("world", registry.activeSubView(ScreenSubViewRegistry.SCREEN_MAP))
        assertEquals("cam", registry.activeSubView(ScreenSubViewRegistry.SCREEN_WORLD))
        assertEquals("outfits", registry.activeSubView(ScreenSubViewRegistry.SCREEN_OUTFITS))
        assertEquals("status", registry.activeSubView(ScreenSubViewRegistry.SCREEN_OFFLINE_GRID))
        assertEquals("all", registry.activeSubView(ScreenSubViewRegistry.SCREEN_GRID_CONSOLE))
        assertEquals("create", registry.activeSubView(ScreenSubViewRegistry.SCREEN_BUILD))

        // Every entry across all registered screens can be selected cleanly.
        for ((screen, entries) in ScreenSubViewRegistry.CSUB) {
            for (entry in entries) {
                registry.select(screen, entry.id)
                assertEquals(entry.id, registry.activeSubView(screen))
            }
            // Unknown sub-view id is ignored without altering state.
            val before = registry.activeSubView(screen)
            registry.select(screen, "nonexistent_subview_id")
            assertEquals(before, registry.activeSubView(screen))
        }

        // Removed redundant shape/studio sub-views must be rejected.
        registry.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "appearance")
        registry.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "shape")
        registry.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "studio")
        assertEquals("appearance", registry.activeSubView(ScreenSubViewRegistry.SCREEN_OUTFITS))
        assertEquals(
            listOf("outfits", "appearance"),
            registry.entriesFor(ScreenSubViewRegistry.SCREEN_OUTFITS).map { it.id },
        )

        registry.reset()
        assertEquals("local", registry.activeSubView(ScreenSubViewRegistry.SCREEN_CHAT))
        assertEquals("avatar", registry.activeSubView(ScreenSubViewRegistry.SCREEN_RADAR))
        assertEquals("world", registry.activeSubView(ScreenSubViewRegistry.SCREEN_MAP))
        assertEquals("outfits", registry.activeSubView(ScreenSubViewRegistry.SCREEN_OUTFITS))
        assertEquals("status", registry.activeSubView(ScreenSubViewRegistry.SCREEN_OFFLINE_GRID))
        assertEquals("all", registry.activeSubView(ScreenSubViewRegistry.SCREEN_GRID_CONSOLE))
        assertEquals("cam", registry.activeSubView(ScreenSubViewRegistry.SCREEN_WORLD))
    }

    @Test
    fun `resolveSubViewKey maps destinations, more subscreens, world tools, and people hub tabs consistently`() {
        assertEquals(ScreenSubViewRegistry.SCREEN_CHAT, resolveSubViewKey(NavDestination.CHAT, null, null))
        assertEquals(ScreenSubViewRegistry.SCREEN_MAP, resolveSubViewKey(NavDestination.MAP, null, null))
        assertEquals(ScreenSubViewRegistry.SCREEN_RADAR, resolveSubViewKey(NavDestination.RADAR, null, null))
        assertEquals(ScreenSubViewRegistry.SCREEN_INVENTORY, resolveSubViewKey(NavDestination.INVENTORY, null, null))
        assertEquals(ScreenSubViewRegistry.SCREEN_OUTFITS, resolveSubViewKey(NavDestination.OUTFITS, null, null))
        assertEquals(ScreenSubViewRegistry.SCREEN_OBJECTS, resolveSubViewKey(NavDestination.OBJECTS, null, null))
        assertEquals(ScreenSubViewRegistry.SCREEN_PARCEL, resolveSubViewKey(NavDestination.PARCEL, null, null))
        assertEquals(ScreenSubViewRegistry.SCREEN_TRANSACTIONS, resolveSubViewKey(NavDestination.TRANSACTIONS, null, null))
        assertEquals(ScreenSubViewRegistry.SCREEN_MUTE_LIST, resolveSubViewKey(NavDestination.MUTE_LIST, null, null))

        // World tool routing
        assertEquals(ScreenSubViewRegistry.SCREEN_WORLD, resolveSubViewKey(NavDestination.WORLD, null, null))
        assertEquals(ScreenSubViewRegistry.SCREEN_BUILD, resolveSubViewKey(NavDestination.WORLD, null, "BUILD_STUDIO"))

        // People hub active tab routing
        assertEquals(ScreenSubViewRegistry.SCREEN_PEOPLE, resolveSubViewKey(NavDestination.FRIENDS, null, null, null))
        assertEquals(ScreenSubViewRegistry.SCREEN_PEOPLE, resolveSubViewKey(NavDestination.FRIENDS, null, null, PeopleHubTab.FRIENDS.name))
        assertEquals(ScreenSubViewRegistry.SCREEN_RADAR, resolveSubViewKey(NavDestination.FRIENDS, null, null, PeopleHubTab.NEARBY.name))
        assertEquals(ScreenSubViewRegistry.SCREEN_GROUPS, resolveSubViewKey(NavDestination.FRIENDS, null, null, PeopleHubTab.GROUPS.name))

        // More subscreen routing
        assertEquals(ScreenSubViewRegistry.SCREEN_OFFLINE_GRID, resolveSubViewKey(NavDestination.MORE, "OFFLINE_GRID", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_GRID_CONSOLE, resolveSubViewKey(NavDestination.MORE, "GRID_CONSOLE", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_OUTFITS, resolveSubViewKey(NavDestination.MORE, "OUTFITS", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_INVENTORY, resolveSubViewKey(NavDestination.MORE, "INVENTORY", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_SEARCH, resolveSubViewKey(NavDestination.MORE, "GRID_SEARCH", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_OBJECTS, resolveSubViewKey(NavDestination.MORE, "AREA_SEARCH", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_PARCEL, resolveSubViewKey(NavDestination.MORE, "PARCEL", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_TRANSACTIONS, resolveSubViewKey(NavDestination.MORE, "TRANSACTIONS", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_TELEPORT, resolveSubViewKey(NavDestination.MORE, "TELEPORT", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_MUTE_LIST, resolveSubViewKey(NavDestination.MORE, "BLOCKED", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_SETTINGS, resolveSubViewKey(NavDestination.MORE, "SETTINGS", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_DIAGNOSTICS, resolveSubViewKey(NavDestination.MORE, "DIAGNOSTICS", null))
        assertNull(resolveSubViewKey(NavDestination.MORE, null, null))
    }

    @Test
    fun `radar elevation logic computes delta meters, formats badges, and derives compass bearings`() {
        assertEquals(14, RadarElevationLogic.computeElevationDeltaMeters(36.2f, 22.0f))
        assertEquals(-5, RadarElevationLogic.computeElevationDeltaMeters(17.1f, 22.0f))
        assertEquals(0, RadarElevationLogic.computeElevationDeltaMeters(22.2f, 22.0f))

        assertEquals("+14m", RadarElevationLogic.formatElevationDelta(14))
        assertEquals("-5m", RadarElevationLogic.formatElevationDelta(-5))
        assertEquals("LEVEL", RadarElevationLogic.formatElevationDelta(0))

        assertEquals("N", RadarElevationLogic.computeCompassBearing(0f, 10f))
        assertEquals("E", RadarElevationLogic.computeCompassBearing(10f, 0f))
        assertEquals("S", RadarElevationLogic.computeCompassBearing(0f, -10f))
        assertEquals("W", RadarElevationLogic.computeCompassBearing(-10f, 0f))
        assertEquals("NE", RadarElevationLogic.computeCompassBearing(10f, 10f))
    }

    @Test
    fun `grid console logic classifies severities, summarizes counts, filters all vs errors, and formats export`() {
        val info = TelemetryEntry(
            timestamp = "12:00:01",
            category = "NET",
            code = "CONNECTED",
            message = "Circuit established",
        )
        val warn = TelemetryEntry(
            timestamp = "12:00:02",
            category = "NET",
            code = "RETRY_SCHEDULED",
            message = "Retrying UDP handshake",
        )
        val error = TelemetryEntry(
            timestamp = "12:00:03",
            category = "ERROR",
            code = "CAPS_FAIL",
            message = "Seed capability failed",
            details = mapOf("status" to "503"),
        )
        val logs = listOf(info, warn, error)

        assertEquals(GridConsoleSeverity.INFO, GridConsoleLogic.classifySeverity(info))
        assertEquals(GridConsoleSeverity.WARN, GridConsoleLogic.classifySeverity(warn))
        assertEquals(GridConsoleSeverity.ERROR, GridConsoleLogic.classifySeverity(error))

        val summary = GridConsoleLogic.summarize(logs)
        assertEquals(3, summary.entries)
        assertEquals(1, summary.warnings)
        assertEquals(1, summary.errors)

        assertEquals(3, GridConsoleLogic.filterLogs(logs, "all", "").size)
        assertEquals(listOf(error), GridConsoleLogic.filterLogs(logs, "errors", ""))
        assertEquals(listOf(warn), GridConsoleLogic.filterLogs(logs, "all", "handshake"))
        assertEquals(listOf(error), GridConsoleLogic.filterLogs(logs, "errors", "503"))
        assertTrue(GridConsoleLogic.filterLogs(logs, "errors", "handshake").isEmpty())

        val exported = GridConsoleLogic.formatLogsForExport(listOf(info, error))
        assertTrue(exported.contains("[12:00:01] [INFO] [CONNECTED] Circuit established"))
        assertTrue(exported.contains("[12:00:03] [ERROR] [CAPS_FAIL] Seed capability failed"))
    }

    @Test
    fun `root, notification center, and migrated screens wire unified shell csub bar and parity views`() {
        val root = readAppSource("app/linkpoint/viewer/ui/Root.kt")
        assertTrue("Root must mount SystemDialogSheetHost", root.contains("SystemDialogSheetHost("))
        assertTrue("Root must mount AutoPilotFloatingChip overlay", root.contains("AutoPilotFloatingChip("))
        assertTrue("Root must keep movableContentOf for viewport", root.contains("movableContentOf"))
        assertTrue("LcarsSplitFrameShell must render indented sub-segments", root.contains("lcars_subview_"))
        assertTrue("Root must host unified ThemedSegmentedSubViewBar", root.contains("ThemedSegmentedSubViewBar("))
        assertTrue("Root must share resolveSubViewKey helper", root.contains("resolveSubViewKey("))
        assertFalse("Root activeContent must not stack OffersBanner inline", root.contains("OffersBanner(host)"))
        assertFalse("Root activeContent must not stack ScriptPermissionBanner inline", root.contains("ScriptPermissionBanner(host)"))
        assertFalse("Root activeContent must not stack ScriptDialogCard inline", root.contains("ScriptDialogCard(host)"))

        val notif = readAppSource("app/linkpoint/viewer/ui/NotificationCenterUi.kt")
        assertTrue("NotificationCenterUi must detect region restart alerts", notif.contains("RegionRestartAlertDetector.isRegionRestartAlert("))
        assertTrue("NotificationCenterUi must wire TELEPORT HOME", notif.contains("host.session.teleportHome()"))

        val chat = readAppSource("app/linkpoint/viewer/ui/ChatScreen.kt")
        assertFalse("ChatScreen must rely on shell-hosted ThemedSegmentedSubViewBar", chat.contains("ThemedSegmentedSubViewBar("))

        val outfits = readAppSource("app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt")
        assertFalse("OutfitsAppearanceScreen must rely on shell-hosted ThemedSegmentedSubViewBar", outfits.contains("ThemedSegmentedSubViewBar("))

        val buildStudio = readAppSource("app/linkpoint/viewer/ui/BuildStudioSheet.kt")
        assertTrue("BuildStudioSheet must use ThemedSegmentedSubViewBar", buildStudio.contains("ThemedSegmentedSubViewBar("))

        val people = readAppSource("app/linkpoint/viewer/ui/PeopleScreens.kt")
        assertTrue("PeopleHubScreen must use ThemedSegmentedSubViewBar", people.contains("ThemedSegmentedSubViewBar("))
        assertFalse("PeopleScreens must not use raw SecondaryScrollableTabRow", people.contains("SecondaryScrollableTabRow"))
        assertTrue("RadarScreen must render RadarElevationBadge", people.contains("RadarElevationBadge("))
        assertTrue("RadarScreen must wire SCREEN_RADAR", people.contains("ScreenSubViewRegistry.SCREEN_RADAR"))

        val map = readAppSource("app/linkpoint/viewer/ui/MapScreen.kt")
        assertTrue("MapScreen must wire SCREEN_MAP", map.contains("ScreenSubViewRegistry.SCREEN_MAP"))
        assertTrue("MapScreen must render mini view", map.contains("map_mini_view"))
        assertTrue("MapScreen must render world view", map.contains("map_world_view"))

        val destinations = readAppSource("app/linkpoint/viewer/ui/DestinationScreens.kt")
        assertTrue("OfflineGridScreen must wire SCREEN_OFFLINE_GRID", destinations.contains("ScreenSubViewRegistry.SCREEN_OFFLINE_GRID"))
        assertTrue("GridConsoleScreen must wire SCREEN_GRID_CONSOLE", destinations.contains("ScreenSubViewRegistry.SCREEN_GRID_CONSOLE"))
        assertTrue("GridConsoleScreen must provide download action", destinations.contains("grid_console_download_button"))
        assertTrue("GridConsoleScreen must provide clear action", destinations.contains("grid_console_clear_button"))
        assertTrue("TransactionsScreen must wire SCREEN_TRANSACTIONS", destinations.contains("ScreenSubViewRegistry.SCREEN_TRANSACTIONS"))
        assertTrue("TeleportScreen must wire SCREEN_TELEPORT", destinations.contains("ScreenSubViewRegistry.SCREEN_TELEPORT"))

        assertTrue("Root must extract shared SubViewBarHost", root.contains("internal fun SubViewBarHost("))
        assertTrue("Root must gate shell and LCARS bars on hasLiveShellConsumer", root.contains("ScreenSubViewRegistry.hasLiveShellConsumer("))

        val cockpit = readAppSource("app/linkpoint/viewer/ui/AdaptiveSplitCockpit.kt")
        assertTrue("AdaptiveSplitCockpitPane must mount SubViewBarHost", cockpit.contains("SubViewBarHost("))
        assertTrue("AdaptiveSplitCockpitPane must show SubViewBarHost on LCARS", cockpit.contains("hideOnLcars = false"))
        assertTrue("AdaptiveSplitCockpitPane must resolve split cockpit sub-view keys", cockpit.contains("resolveSplitCockpitSubViewKey("))
    }

    @Test
    fun `aligned csub entries match real screen categories for inventory, mute list, parcel, and search`() {
        assertEquals(
            listOf("all", "recent", "worn", "inbox"),
            ScreenSubViewRegistry.CSUB[ScreenSubViewRegistry.SCREEN_INVENTORY]?.map { it.id },
        )
        assertEquals(
            listOf("all", "residents", "objects"),
            ScreenSubViewRegistry.CSUB[ScreenSubViewRegistry.SCREEN_MUTE_LIST]?.map { it.id },
        )
        assertEquals(
            listOf("general", "permissions", "objects", "access", "terraform", "estate"),
            ScreenSubViewRegistry.CSUB[ScreenSubViewRegistry.SCREEN_PARCEL]?.map { it.id },
        )
        assertEquals(
            listOf("places", "land_sales", "events", "groups", "people", "classifieds"),
            ScreenSubViewRegistry.CSUB[ScreenSubViewRegistry.SCREEN_SEARCH]?.map { it.id },
        )
    }

    @Test
    fun `every screen key returned by resolveSubViewKey has an active screen consumer and no duplicate local tab bars`() {
        val moreSubscreens = listOf(
            null,
            "INVENTORY",
            "OUTFITS",
            "GRID_SEARCH",
            "AREA_SEARCH",
            "PARCEL",
            "TRANSACTIONS",
            "TELEPORT",
            "BLOCKED",
            "SETTINGS",
            "DIAGNOSTICS",
            "OFFLINE_GRID",
            "GRID_CONSOLE",
        )
        val mappedKeys = buildSet {
            for (dest in NavDestination.entries) {
                resolveSubViewKey(dest, null, null, null)?.let(::add)
            }
            for (tab in PeopleHubTab.entries) {
                resolveSubViewKey(NavDestination.FRIENDS, null, null, tab.name)?.let(::add)
            }
            resolveSubViewKey(NavDestination.WORLD, null, "BUILD_STUDIO", null)?.let(::add)
            for (sub in moreSubscreens) {
                resolveSubViewKey(NavDestination.MORE, sub, null, null)?.let(::add)
            }
        }
        assertEquals(19, mappedKeys.size)

        val consumerFilesByKey = mapOf(
            ScreenSubViewRegistry.SCREEN_WORLD to "app/linkpoint/viewer/ui/WorldScreen.kt",
            ScreenSubViewRegistry.SCREEN_BUILD to "app/linkpoint/viewer/ui/BuildStudioSheet.kt",
            ScreenSubViewRegistry.SCREEN_CHAT to "app/linkpoint/viewer/ui/ChatScreen.kt",
            ScreenSubViewRegistry.SCREEN_PEOPLE to "app/linkpoint/viewer/ui/PeopleScreens.kt",
            ScreenSubViewRegistry.SCREEN_RADAR to "app/linkpoint/viewer/ui/PeopleScreens.kt",
            ScreenSubViewRegistry.SCREEN_GROUPS to "app/linkpoint/viewer/ui/InfoScreens.kt",
            ScreenSubViewRegistry.SCREEN_MAP to "app/linkpoint/viewer/ui/MapScreen.kt",
            ScreenSubViewRegistry.SCREEN_INVENTORY to "app/linkpoint/viewer/ui/InfoScreens.kt",
            ScreenSubViewRegistry.SCREEN_OUTFITS to "app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt",
            ScreenSubViewRegistry.SCREEN_OBJECTS to "app/linkpoint/viewer/ui/AreaSearchPanel.kt",
            ScreenSubViewRegistry.SCREEN_PARCEL to "app/linkpoint/viewer/ui/ParcelAdminScreen.kt",
            ScreenSubViewRegistry.SCREEN_TRANSACTIONS to "app/linkpoint/viewer/ui/DestinationScreens.kt",
            ScreenSubViewRegistry.SCREEN_MUTE_LIST to "app/linkpoint/viewer/ui/MoreScreens.kt",
            ScreenSubViewRegistry.SCREEN_SEARCH to "app/linkpoint/viewer/ui/GridSearchScreen.kt",
            ScreenSubViewRegistry.SCREEN_TELEPORT to "app/linkpoint/viewer/ui/DestinationScreens.kt",
            ScreenSubViewRegistry.SCREEN_SETTINGS to "app/linkpoint/viewer/ui/MoreScreens.kt",
            ScreenSubViewRegistry.SCREEN_DIAGNOSTICS to "app/linkpoint/viewer/ui/MoreScreens.kt",
            ScreenSubViewRegistry.SCREEN_OFFLINE_GRID to "app/linkpoint/viewer/ui/DestinationScreens.kt",
            ScreenSubViewRegistry.SCREEN_GRID_CONSOLE to "app/linkpoint/viewer/ui/DestinationScreens.kt",
        )

        val sourceCache = mutableMapOf<String, String>()
        for (key in mappedKeys) {
            val consumerFile = consumerFilesByKey[key]
                ?: error("No screen consumer registered for resolveSubViewKey result: $key")
            val source = sourceCache.getOrPut(consumerFile) { readAppSource(consumerFile) }
            assertTrue(
                "$consumerFile must collect host.subViews.activeSubViews for $key",
                source.contains("subViews.activeSubViews") || source.contains("subViews?.activeSubViews"),
            )
            assertTrue(
                "$consumerFile must consume ScreenSubViewRegistry.SCREEN_$key",
                source.contains("ScreenSubViewRegistry.SCREEN_$key"),
            )
        }

        // Verify duplicate local tab bars are removed on the 4 migrated screens
        val infoScreens = sourceCache.getValue("app/linkpoint/viewer/ui/InfoScreens.kt")
        assertFalse("InventoryScreen must not render duplicate local PrimaryTabRow", infoScreens.contains("inventory_tab_row"))

        val moreScreens = sourceCache.getValue("app/linkpoint/viewer/ui/MoreScreens.kt")
        assertFalse("BlockedListScreen must not render duplicate local BlockFilter chips", moreScreens.contains("blocked_filter_"))

        val parcelScreen = sourceCache.getValue("app/linkpoint/viewer/ui/ParcelAdminScreen.kt")
        assertFalse("ParcelAdminScreen must not render duplicate local ParcelAdminTab chips", parcelScreen.contains("parcel_tab_general"))

        val gridSearchScreen = sourceCache.getValue("app/linkpoint/viewer/ui/GridSearchScreen.kt")
        assertFalse("GridSearchScreen must not render duplicate local GridSearchTab chips", gridSearchScreen.contains("grid_search_tab_"))

        // Verify Root hosts the live Inventory Inbox badge and gates shell bar on hasLiveShellConsumer (excluding WORLD/BUILD)
        val root = readAppSource("app/linkpoint/viewer/ui/Root.kt")
        assertTrue("Root must wire live inbox unread badge tag", root.contains("inventory_tab_inbox_badge"))
        assertTrue("Root must gate shell sub-view bar on hasLiveShellConsumer", root.contains("ScreenSubViewRegistry.hasLiveShellConsumer("))
        assertFalse("SCREEN_WORLD must be excluded from top shell bar", ScreenSubViewRegistry.hasLiveShellConsumer(ScreenSubViewRegistry.SCREEN_WORLD))
        assertFalse("SCREEN_BUILD must be excluded from top shell bar", ScreenSubViewRegistry.hasLiveShellConsumer(ScreenSubViewRegistry.SCREEN_BUILD))
    }

    @Test
    fun `transactions and diagnostics sub-view filters separate entries deterministically`() {
        val outgoing = PaymentNotice(
            id = 1L,
            direction = PaymentDirection.OUTGOING,
            status = PaymentStatus.CONFIRMED,
            targetId = UUID.randomUUID(),
            targetName = "Merchant",
            isResident = true,
            amount = 50,
            timestampMs = 1_000L,
        )
        val incoming = PaymentNotice(
            id = 2L,
            direction = PaymentDirection.INCOMING,
            status = PaymentStatus.RECEIVED,
            targetId = UUID.randomUUID(),
            targetName = "Tipper",
            isResident = true,
            amount = 25,
            timestampMs = 2_000L,
        )
        val system = PaymentNotice(
            id = 3L,
            direction = PaymentDirection.SYSTEM,
            status = PaymentStatus.CONFIRMED,
            targetId = null,
            targetName = "Second Life",
            isResident = false,
            amount = 0,
            simulatorMessage = "Balance updated",
            timestampMs = 3_000L,
        )
        val allNotices = listOf(outgoing, incoming, system)
        assertEquals(allNotices, filterTransactionNotices(allNotices, "all"))
        assertEquals(listOf(outgoing, incoming), filterTransactionNotices(allNotices, "payments"))

        assertTrue(matchesDiagnosticsGridProfile("Second Life (Agni)", "agni"))
        assertTrue(matchesDiagnosticsGridProfile("—", "agni"))
        assertFalse(matchesDiagnosticsGridProfile("Second Life Beta (Aditi)", "agni"))
        assertTrue(matchesDiagnosticsGridProfile("Second Life Beta (Aditi)", "aditi"))
        assertFalse(matchesDiagnosticsGridProfile("Second Life (Agni)", "aditi"))
    }

    @Test
    fun `live shell consumer gating includes all wired shell consumers and excludes self-managed or non-shell keys`() {
        val expectedLive = setOf(
            ScreenSubViewRegistry.SCREEN_CHAT,
            ScreenSubViewRegistry.SCREEN_PEOPLE,
            ScreenSubViewRegistry.SCREEN_RADAR,
            ScreenSubViewRegistry.SCREEN_GROUPS,
            ScreenSubViewRegistry.SCREEN_MAP,
            ScreenSubViewRegistry.SCREEN_INVENTORY,
            ScreenSubViewRegistry.SCREEN_OUTFITS,
            ScreenSubViewRegistry.SCREEN_OBJECTS,
            ScreenSubViewRegistry.SCREEN_PARCEL,
            ScreenSubViewRegistry.SCREEN_TRANSACTIONS,
            ScreenSubViewRegistry.SCREEN_MUTE_LIST,
            ScreenSubViewRegistry.SCREEN_SEARCH,
            ScreenSubViewRegistry.SCREEN_TELEPORT,
            ScreenSubViewRegistry.SCREEN_SETTINGS,
            ScreenSubViewRegistry.SCREEN_DIAGNOSTICS,
            ScreenSubViewRegistry.SCREEN_OFFLINE_GRID,
            ScreenSubViewRegistry.SCREEN_GRID_CONSOLE,
        )
        assertEquals(expectedLive, ScreenSubViewRegistry.LIVE_SHELL_SCREENS)

        for (liveKey in expectedLive) {
            assertTrue("$liveKey must be a live shell consumer", ScreenSubViewRegistry.hasLiveShellConsumer(liveKey))
            assertTrue(
                "$liveKey must match case-insensitively",
                ScreenSubViewRegistry.hasLiveShellConsumer(liveKey.lowercase()),
            )
            assertTrue("$liveKey must remain in CSUB", !ScreenSubViewRegistry.CSUB[liveKey].isNullOrEmpty())
        }

        val excludedKeys = listOf(
            ScreenSubViewRegistry.SCREEN_WORLD,
            ScreenSubViewRegistry.SCREEN_BUILD,
            ScreenSubViewRegistry.SCREEN_PROFILE,
            ScreenSubViewRegistry.SCREEN_NOTICES,
            ScreenSubViewRegistry.SCREEN_CACHE,
        )
        for (excludedKey in excludedKeys) {
            assertFalse(
                "$excludedKey must NOT render a shell or LCARS spine sub-view bar",
                ScreenSubViewRegistry.hasLiveShellConsumer(excludedKey),
            )
        }
        assertFalse(ScreenSubViewRegistry.hasLiveShellConsumer(null))
        assertFalse(ScreenSubViewRegistry.hasLiveShellConsumer("UNKNOWN"))
    }

    @Test
    fun `resolveSplitCockpitSubViewKey maps live panes and hides bar for non-live panes`() {
        assertEquals(
            ScreenSubViewRegistry.SCREEN_CHAT,
            resolveSplitCockpitSubViewKey(SplitCockpitPane.CHAT),
        )
        assertEquals(
            ScreenSubViewRegistry.SCREEN_PEOPLE,
            resolveSplitCockpitSubViewKey(SplitCockpitPane.PEOPLE, null),
        )
        assertEquals(
            ScreenSubViewRegistry.SCREEN_PEOPLE,
            resolveSplitCockpitSubViewKey(SplitCockpitPane.PEOPLE, PeopleHubTab.FRIENDS.name),
        )
        assertEquals(
            ScreenSubViewRegistry.SCREEN_RADAR,
            resolveSplitCockpitSubViewKey(SplitCockpitPane.PEOPLE, PeopleHubTab.NEARBY.name),
        )
        assertEquals(
            ScreenSubViewRegistry.SCREEN_GROUPS,
            resolveSplitCockpitSubViewKey(SplitCockpitPane.PEOPLE, PeopleHubTab.GROUPS.name),
        )
        assertNull(resolveSplitCockpitSubViewKey(SplitCockpitPane.PEOPLE, PeopleHubTab.CONTACTS.name))
        assertEquals(
            ScreenSubViewRegistry.SCREEN_INVENTORY,
            resolveSplitCockpitSubViewKey(SplitCockpitPane.INVENTORY),
        )
        assertEquals(
            ScreenSubViewRegistry.SCREEN_MAP,
            resolveSplitCockpitSubViewKey(SplitCockpitPane.MAP),
        )
        assertEquals(
            ScreenSubViewRegistry.SCREEN_SEARCH,
            resolveSplitCockpitSubViewKey(SplitCockpitPane.SEARCH),
        )
        assertEquals(
            ScreenSubViewRegistry.SCREEN_OUTFITS,
            resolveSplitCockpitSubViewKey(SplitCockpitPane.OUTFITS),
        )
        assertEquals(
            ScreenSubViewRegistry.SCREEN_OBJECTS,
            resolveSplitCockpitSubViewKey(SplitCockpitPane.OBJECTS),
        )
        assertEquals(
            ScreenSubViewRegistry.SCREEN_PARCEL,
            resolveSplitCockpitSubViewKey(SplitCockpitPane.PARCEL),
        )

        val nonLivePanes = listOf(
            SplitCockpitPane.VOICE,
            SplitCockpitPane.SOUND,
        )
        for (pane in nonLivePanes) {
            val resolved = resolveSplitCockpitSubViewKey(pane)
            assertNull("Pane $pane must not resolve a split-cockpit sub-view key", resolved)
            assertFalse(ScreenSubViewRegistry.hasLiveShellConsumer(resolved))
        }

        // Verify every live split-cockpit key is accepted by hasLiveShellConsumer
        for (pane in listOf(
            SplitCockpitPane.CHAT,
            SplitCockpitPane.PEOPLE,
            SplitCockpitPane.INVENTORY,
            SplitCockpitPane.MAP,
            SplitCockpitPane.SEARCH,
            SplitCockpitPane.OUTFITS,
            SplitCockpitPane.OBJECTS,
            SplitCockpitPane.PARCEL,
        )) {
            val resolved = resolveSplitCockpitSubViewKey(pane)
            assertTrue("Pane $pane must resolve a live consumer key", ScreenSubViewRegistry.hasLiveShellConsumer(resolved))
        }

        // Verify Outfits <-> Appearance round-trip in the shared registry
        val registry = ScreenSubViewRegistry()
        assertEquals("outfits", registry.activeSubView(ScreenSubViewRegistry.SCREEN_OUTFITS))
        registry.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "appearance")
        assertEquals("appearance", registry.activeSubView(ScreenSubViewRegistry.SCREEN_OUTFITS))
        registry.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "outfits")
        assertEquals("outfits", registry.activeSubView(ScreenSubViewRegistry.SCREEN_OUTFITS))
    }
}
