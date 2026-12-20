package app.linkpoint.viewer.ui

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.content.res.Configuration
import android.database.Cursor
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.ExperiencePermissionPrompt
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
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.diagnostics.BugReportExporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class SystemDialogAndCsubTest {

    private class FakeDownloadsMediaStoreProvider : ContentProvider() {
        val insertedUris = mutableListOf<Uri>()
        val insertedValues = mutableListOf<ContentValues>()
        val updatedValues = mutableListOf<Pair<Uri, ContentValues>>()
        val deletedUris = mutableListOf<Uri>()
        var nextId: Long = 1L
        var insertReturnsNull: Boolean = false
        var openFileBehavior: (Uri) -> ParcelFileDescriptor? = { null }
        var updateBehavior: ((Uri, ContentValues?) -> Int)? = null

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? {
            insertedUris.add(uri)
            values?.let { insertedValues.add(ContentValues(it)) }
            if (insertReturnsNull) return null
            return Uri.withAppendedPath(uri, (nextId++).toString())
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            updateBehavior?.let { return it(uri, values) }
            values?.let { updatedValues.add(uri to ContentValues(it)) }
            return 1
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            deletedUris.add(uri)
            return 1
        }

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor? = openFileBehavior(uri)

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = null
    }

    private fun setupFakeDownloadsMediaStore(): Pair<Context, FakeDownloadsMediaStoreProvider> {
        val info = ProviderInfo().apply { authority = MediaStore.AUTHORITY }
        val provider = Robolectric.buildContentProvider(FakeDownloadsMediaStoreProvider::class.java)
            .create(info)
            .get()
        val appContext = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        return appContext to provider
    }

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
    fun `worn HUD dialogs bypass do not disturb and zen mode while world dialogs remain suppressed`() {
        val hudDialog = ScriptDialog(
            objectId = UUID.randomUUID(),
            objectName = "AO HUD",
            ownerName = "Self Resident",
            message = "Select walk",
            channel = -100,
            imageId = UUID(0, 0),
            buttons = listOf("Walk 1", "Walk 2"),
            isFromWornHud = true,
        )
        val worldDialog = ScriptDialog(
            objectId = UUID.randomUUID(),
            objectName = "Shop Kiosk",
            ownerName = "Merchant",
            message = "Pick item",
            channel = -200,
            imageId = UUID(0, 0),
            buttons = listOf("Buy"),
            isFromWornHud = false,
        )

        val dndQueue = SystemDialogQueueBuilder.buildQueue(
            scriptPermissions = emptyList(),
            notifications = emptyList(),
            offers = emptyList(),
            paymentTarget = null,
            dialogs = listOf(worldDialog, hudDialog),
            doNotDisturb = true,
            isZen = false,
        )
        assertEquals(1, dndQueue.size)
        val dndPrompt = dndQueue.single() as SystemDialogMoment.ScriptDialogPrompt
        assertEquals(hudDialog, dndPrompt.dialog)

        val zenQueue = SystemDialogQueueBuilder.buildQueue(
            scriptPermissions = emptyList(),
            notifications = emptyList(),
            offers = emptyList(),
            paymentTarget = null,
            dialogs = listOf(worldDialog, hudDialog),
            doNotDisturb = false,
            isZen = true,
        )
        assertEquals(1, zenQueue.size)
        val zenPrompt = zenQueue.single() as SystemDialogMoment.ScriptDialogPrompt
        assertEquals(hudDialog, zenPrompt.dialog)
    }

    @Test
    fun `experience permissions order ahead of simulator alerts and defer under do not disturb and zen mode`() {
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
        val expPrompt = ExperiencePermissionPrompt(
            experienceId = UUID.randomUUID(),
            objectName = "Welcome Teleporter",
            experienceName = "Welcome Hub",
            ownerName = "Governor Linden",
        )
        val generalAlert = alertRecord(
            id = "alert:info",
            body = "Parcel music stream updated.",
        )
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
            notifications = listOf(generalAlert),
            offers = emptyList(),
            paymentTarget = null,
            dialogs = listOf(dialog),
            doNotDisturb = false,
            experiencePermissions = listOf(expPrompt),
        )

        assertEquals(5, queue.size)
        assertTrue(queue[0] is SystemDialogMoment.CautionScriptPermission)
        assertTrue(queue[1] is SystemDialogMoment.ScriptPermission)
        assertTrue(queue[2] is SystemDialogMoment.ExperiencePermission)
        assertEquals(expPrompt, (queue[2] as SystemDialogMoment.ExperiencePermission).prompt)
        assertTrue(queue[3] is SystemDialogMoment.SimulatorAlert)
        assertTrue(queue[4] is SystemDialogMoment.ScriptDialogPrompt)

        val dndQueue = SystemDialogQueueBuilder.buildQueue(
            scriptPermissions = listOf(cautionPerm),
            notifications = emptyList(),
            offers = emptyList(),
            paymentTarget = null,
            dialogs = emptyList(),
            doNotDisturb = true,
            experiencePermissions = listOf(expPrompt),
        )
        assertEquals(1, dndQueue.size)
        assertTrue(dndQueue.single() is SystemDialogMoment.CautionScriptPermission)

        val zenQueue = SystemDialogQueueBuilder.buildQueue(
            scriptPermissions = emptyList(),
            notifications = emptyList(),
            offers = emptyList(),
            paymentTarget = null,
            dialogs = emptyList(),
            doNotDisturb = false,
            isZen = true,
            experiencePermissions = listOf(expPrompt),
        )
        assertTrue(zenQueue.isEmpty())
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
        val outfitsEntries = registry.entriesFor(ScreenSubViewRegistry.SCREEN_OUTFITS)
        assertEquals(
            listOf("outfits", "saved", "appearance"),
            outfitsEntries.map { it.id },
        )
        assertEquals(
            listOf("WORN", "SAVED", "APP"),
            outfitsEntries.map { it.shortLabel },
        )
        assertEquals(
            listOf("01", "02", "03"),
            outfitsEntries.map { it.code },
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

        // Self-managed 3D overlays (WORLD, BUILD) are explicitly excluded from shell sub-view resolution
        assertNull(resolveSubViewKey(NavDestination.WORLD, null, null))
        assertNull(resolveSubViewKey(NavDestination.WORLD, null, "BUILD_STUDIO"))

        // People hub active tab routing
        assertEquals(ScreenSubViewRegistry.SCREEN_PEOPLE, resolveSubViewKey(NavDestination.FRIENDS, null, null, null))
        assertEquals(ScreenSubViewRegistry.SCREEN_PEOPLE, resolveSubViewKey(NavDestination.FRIENDS, null, null, PeopleHubTab.FRIENDS.name))
        assertEquals(ScreenSubViewRegistry.SCREEN_RADAR, resolveSubViewKey(NavDestination.FRIENDS, null, null, PeopleHubTab.NEARBY.name))
        assertEquals(ScreenSubViewRegistry.SCREEN_GROUPS, resolveSubViewKey(NavDestination.FRIENDS, null, null, PeopleHubTab.GROUPS.name))
        assertNull(resolveSubViewKey(NavDestination.FRIENDS, null, null, PeopleHubTab.CONTACTS.name))

        // More subscreen routing
        assertEquals(ScreenSubViewRegistry.SCREEN_GROUPS, resolveSubViewKey(NavDestination.MORE, "GROUPS", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_OFFLINE_GRID, resolveSubViewKey(NavDestination.MORE, "OFFLINE_GRID", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_GRID_CONSOLE, resolveSubViewKey(NavDestination.MORE, "GRID_CONSOLE", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_OUTFITS, resolveSubViewKey(NavDestination.MORE, "OUTFITS", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_INVENTORY, resolveSubViewKey(NavDestination.MORE, "INVENTORY", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_SEARCH, resolveSubViewKey(NavDestination.MORE, "GRID_SEARCH", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_OBJECTS, resolveSubViewKey(NavDestination.MORE, "AREA_SEARCH", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_PARCEL, resolveSubViewKey(NavDestination.MORE, "PARCEL", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_TRANSACTIONS, resolveSubViewKey(NavDestination.MORE, "TRANSACTIONS", null))
        assertNull(resolveSubViewKey(NavDestination.MORE, "TELEPORT", null))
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

        assertEquals(R.string.social_radar_compass_north, RadarElevationLogic.computeCompassBearing(0f, 10f))
        assertEquals(R.string.social_radar_compass_east, RadarElevationLogic.computeCompassBearing(10f, 0f))
        assertEquals(R.string.social_radar_compass_south, RadarElevationLogic.computeCompassBearing(0f, -10f))
        assertEquals(R.string.social_radar_compass_west, RadarElevationLogic.computeCompassBearing(-10f, 0f))
        assertEquals(R.string.social_radar_compass_north_east, RadarElevationLogic.computeCompassBearing(10f, 10f))

        // Non-finite wire values are unknown, never a crash or a
        // fabricated LEVEL/North; extreme deltas saturate.
        assertNull(RadarElevationLogic.computeElevationDeltaMeters(Float.NaN, 22.0f))
        assertNull(RadarElevationLogic.computeElevationDeltaMeters(22.0f, Float.NaN))
        assertEquals(
            Int.MAX_VALUE,
            RadarElevationLogic.computeElevationDeltaMeters(Float.POSITIVE_INFINITY, 22.0f),
        )
        assertEquals(
            Int.MIN_VALUE,
            RadarElevationLogic.computeElevationDeltaMeters(Float.NEGATIVE_INFINITY, 22.0f),
        )
        assertNull(RadarElevationLogic.computeCompassBearing(0f, 0f))
        assertNull(RadarElevationLogic.computeCompassBearing(Float.NaN, 10f))
        assertNull(RadarElevationLogic.computeCompassBearing(10f, Float.POSITIVE_INFINITY))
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
        assertEquals(1, summary.info)
        assertEquals(1, summary.warnings)
        assertEquals(1, summary.errors)

        assertEquals(3, GridConsoleLogic.filterLogs(logs, "all", "").size)
        assertEquals(listOf(error), GridConsoleLogic.filterLogs(logs, "errors", ""))
        assertEquals(listOf(warn), GridConsoleLogic.filterLogs(logs, "all", "handshake"))
        assertEquals(listOf(error), GridConsoleLogic.filterLogs(logs, "errors", "503"))
        assertTrue(GridConsoleLogic.filterLogs(logs, "errors", "handshake").isEmpty())

        // Multi-severity filtering with explicit active level sets.
        assertEquals(
            listOf(warn, error),
            GridConsoleLogic.filterLogs(logs, setOf(GridConsoleSeverity.WARN, GridConsoleSeverity.ERROR), ""),
        )
        assertEquals(
            listOf(info),
            GridConsoleLogic.filterLogs(logs, setOf(GridConsoleSeverity.INFO), ""),
        )
        assertTrue(GridConsoleLogic.filterLogs(logs, emptySet(), "").isEmpty())
        assertEquals(
            listOf(warn),
            GridConsoleLogic.filterLogs(logs, setOf(GridConsoleSeverity.INFO, GridConsoleSeverity.WARN), "UDP"),
        )

        // Pause snapshot buffered-count tracking (newest-first storage).
        val newest = TelemetryEntry(
            timestamp = "12:00:04",
            category = "NET",
            code = "PING",
            message = "Heartbeat",
        )
        val newest2 = TelemetryEntry(
            timestamp = "12:00:05",
            category = "NET",
            code = "PONG",
            message = "Heartbeat ack",
        )
        val snapshotNewestFirst = listOf(error, warn, info)
        assertEquals(0, GridConsoleLogic.countBufferedSincePause(snapshotNewestFirst, snapshotNewestFirst))
        assertEquals(
            2,
            GridConsoleLogic.countBufferedSincePause(listOf(newest2, newest, error, warn, info), snapshotNewestFirst),
        )
        assertEquals(
            2,
            GridConsoleLogic.countBufferedSincePause(listOf(newest2, newest), emptyList()),
        )
        // Evicted head (e.g. >100 entries rolled past buffer cap) reports full live buffer size.
        assertEquals(
            2,
            GridConsoleLogic.countBufferedSincePause(listOf(newest2, newest), snapshotNewestFirst),
        )
        assertEquals(0, GridConsoleLogic.countBufferedSincePause(emptyList(), snapshotNewestFirst))

        // Empty-state cause resolution.
        assertEquals(
            GridConsoleEmptyState.NO_LOGS,
            GridConsoleLogic.resolveEmptyState(0, GridConsoleLogic.ALL_SEVERITIES, ""),
        )
        assertEquals(
            GridConsoleEmptyState.ALL_SEVERITIES_OFF,
            GridConsoleLogic.resolveEmptyState(3, emptySet(), ""),
        )
        assertEquals(
            GridConsoleEmptyState.QUERY_NO_MATCH,
            GridConsoleLogic.resolveEmptyState(3, GridConsoleLogic.ALL_SEVERITIES, "nomatch"),
        )
        assertEquals(
            GridConsoleEmptyState.FILTER_NO_MATCH,
            GridConsoleLogic.resolveEmptyState(3, setOf(GridConsoleSeverity.ERROR), ""),
        )
        assertEquals(
            GridConsoleEmptyState.FILTER_NO_MATCH,
            GridConsoleLogic.resolveEmptyState(3, setOf(GridConsoleSeverity.WARN), "nomatch"),
        )

        val exported = GridConsoleLogic.formatLogsForExport(listOf(info, error))
        assertTrue(exported.contains("[12:00:01] [INFO] [CONNECTED] Circuit established"))
        assertTrue(exported.contains("[12:00:03] [ERROR] [CAPS_FAIL] Seed capability failed"))
    }

    @Test
    fun `grid console exportLogsToDownloads writes logs to MediaStore Downloads and publishes row`() {
        val (context, provider) = setupFakeDownloadsMediaStore()
        val tempFile = File.createTempFile("grid_console_export_ok_", ".log")
        try {
            provider.openFileBehavior = {
                ParcelFileDescriptor.open(
                    tempFile,
                    ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE,
                )
            }
            val payload = "[12:00:01] [INFO] [CONNECTED] Circuit established"

            val relativePath = GridConsoleLogic.exportLogsToDownloads(
                context = context,
                content = payload,
                fileName = "grid-console-1000.log",
            )

            val expectedDir = "${Environment.DIRECTORY_DOWNLOADS}/${BugReportExporter.DOWNLOADS_SUBFOLDER}"
            assertEquals("$expectedDir/grid-console-1000.log", relativePath)
            assertEquals(payload, tempFile.readBytes().toString(Charsets.UTF_8))
            assertEquals(listOf(MediaStore.Downloads.EXTERNAL_CONTENT_URI), provider.insertedUris)
            val inserted = provider.insertedValues.single()
            assertEquals("grid-console-1000.log", inserted.getAsString(MediaStore.Downloads.DISPLAY_NAME))
            assertEquals("text/plain", inserted.getAsString(MediaStore.Downloads.MIME_TYPE))
            assertEquals(expectedDir, inserted.getAsString(MediaStore.Downloads.RELATIVE_PATH))
            assertEquals(1, inserted.getAsInteger(MediaStore.Downloads.IS_PENDING))
            assertEquals(1, provider.updatedValues.size)
            assertEquals(0, provider.updatedValues.single().second.getAsInteger(MediaStore.Downloads.IS_PENDING))
            assertTrue(provider.deletedUris.isEmpty())
        } finally {
            val _ = tempFile.delete()
        }
    }

    @Test
    fun `grid console exportLogsToDownloads deletes pending row when openOutputStream returns null`() {
        val (context, provider) = setupFakeDownloadsMediaStore()
        provider.openFileBehavior = { null }

        try {
            val _ = GridConsoleLogic.exportLogsToDownloads(
                context = context,
                content = "log line",
                fileName = "grid-console-null-stream.log",
            )
            fail("Expected IOException when openOutputStream returns null")
        } catch (e: IOException) {
            assertEquals("Could not open Downloads output stream for grid-console-null-stream.log.", e.message)
        }

        assertEquals(1, provider.insertedValues.size)
        assertEquals(1, provider.deletedUris.size)
        assertTrue(provider.updatedValues.isEmpty())
    }

    @Test
    fun `grid console exportLogsToDownloads deletes pending row when write throws IOException`() {
        val (context, provider) = setupFakeDownloadsMediaStore()
        val tempFile = File.createTempFile("grid_console_readonly_", ".log")
        try {
            provider.openFileBehavior = {
                ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            try {
                val _ = GridConsoleLogic.exportLogsToDownloads(
                    context = context,
                    content = "log line",
                    fileName = "grid-console-write-fail.log",
                )
                fail("Expected IOException when writing to read-only stream")
            } catch (_: IOException) {
                // expected
            }

            assertEquals(1, provider.insertedValues.size)
            assertEquals(1, provider.deletedUris.size)
            assertTrue(provider.updatedValues.isEmpty())
        } finally {
            val _ = tempFile.delete()
        }
    }

    @Test
    fun `grid console exportLogsToDownloads deletes pending row when publish update throws`() {
        val (context, provider) = setupFakeDownloadsMediaStore()
        val tempFile = File.createTempFile("grid_console_update_fail_", ".log")
        try {
            provider.openFileBehavior = {
                ParcelFileDescriptor.open(
                    tempFile,
                    ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE,
                )
            }
            provider.updateBehavior = { _, _ -> throw IllegalStateException("MediaStore publish failed") }

            try {
                val _ = GridConsoleLogic.exportLogsToDownloads(
                    context = context,
                    content = "log line",
                    fileName = "grid-console-update-fail.log",
                )
                fail("Expected IllegalStateException when publish update fails")
            } catch (_: IllegalStateException) {
                // expected
            }

            assertEquals(1, provider.insertedValues.size)
            assertEquals(1, provider.deletedUris.size)
            assertTrue(provider.updatedValues.isEmpty())
        } finally {
            val _ = tempFile.delete()
        }
    }

    @Test
    fun `grid console exportLogsToDownloads throws IOException when insert returns null`() {
        val (context, provider) = setupFakeDownloadsMediaStore()
        provider.insertReturnsNull = true

        try {
            val _ = GridConsoleLogic.exportLogsToDownloads(
                context = context,
                content = "log line",
                fileName = "grid-console-insert-null.log",
            )
            fail("Expected IOException when MediaStore insert returns null")
        } catch (e: IOException) {
            assertEquals("MediaStore declined creating grid-console-insert-null.log in Downloads.", e.message)
        }

        assertTrue(provider.deletedUris.isEmpty())
        assertTrue(provider.updatedValues.isEmpty())
    }

    @Test
    fun `grid console runDownloadExport formats notices and rethrows CancellationException`() = runBlocking {
        val successNotice = GridConsoleLogic.runDownloadExport(
            ioDispatcher = Dispatchers.Unconfined,
            export = { "Download/Linkpoint/grid-console-1.log" },
            formatSuccess = { path -> "Exported logs to $path" },
            formatFailure = { reason -> "Failed to export logs: $reason" },
        )
        assertEquals("Exported logs to Download/Linkpoint/grid-console-1.log", successNotice)

        val failureNotice = GridConsoleLogic.runDownloadExport(
            ioDispatcher = Dispatchers.Unconfined,
            export = { throw IOException("No space left on device") },
            formatSuccess = { path -> "Exported logs to $path" },
            formatFailure = { reason -> "Failed to export logs: $reason" },
        )
        assertEquals("Failed to export logs: No space left on device", failureNotice)

        try {
            val _ = GridConsoleLogic.runDownloadExport(
                ioDispatcher = Dispatchers.Unconfined,
                export = { throw CancellationException("screen left composition") },
                formatSuccess = { path -> "Exported logs to $path" },
                formatFailure = { reason -> "Failed to export logs: $reason" },
            )
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }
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
        assertFalse("TransactionsScreen must not render duplicate in-body sub-view tabs", destinations.contains("transactions_subview_tabs"))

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
            listOf("all", "recent", "worn", "inbox", "library"),
            ScreenSubViewRegistry.CSUB[ScreenSubViewRegistry.SCREEN_INVENTORY]?.map { it.id },
        )
        assertEquals(
            listOf("all", "residents", "objects"),
            ScreenSubViewRegistry.CSUB[ScreenSubViewRegistry.SCREEN_MUTE_LIST]?.map { it.id },
        )
        assertEquals(
            listOf("general", "media", "permissions", "objects", "access", "terraform", "estate", "experiences"),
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
            "GROUPS",
            "PARCEL",
            "TRANSACTIONS",
            "BLOCKED",
            "SETTINGS",
            "CACHE",
            "NOTICES",
            "PROFILE",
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
        assertEquals(ScreenSubViewRegistry.LIVE_SHELL_SCREENS, mappedKeys)

        val consumerFilesByKey = mapOf(
            ScreenSubViewRegistry.SCREEN_CHAT to "app/linkpoint/viewer/ui/ChatScreen.kt",
            ScreenSubViewRegistry.SCREEN_PEOPLE to "app/linkpoint/viewer/ui/PeopleScreens.kt",
            ScreenSubViewRegistry.SCREEN_RADAR to "app/linkpoint/viewer/ui/PeopleScreens.kt",
            ScreenSubViewRegistry.SCREEN_PROFILE to "app/linkpoint/viewer/ui/ProfileScreen.kt",
            ScreenSubViewRegistry.SCREEN_GROUPS to "app/linkpoint/viewer/ui/InfoScreens.kt",
            ScreenSubViewRegistry.SCREEN_NOTICES to "app/linkpoint/viewer/ui/NotificationCenterUi.kt",
            ScreenSubViewRegistry.SCREEN_MAP to "app/linkpoint/viewer/ui/MapScreen.kt",
            ScreenSubViewRegistry.SCREEN_INVENTORY to "app/linkpoint/viewer/ui/InfoScreens.kt",
            ScreenSubViewRegistry.SCREEN_OUTFITS to "app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt",
            ScreenSubViewRegistry.SCREEN_OBJECTS to "app/linkpoint/viewer/ui/AreaSearchPanel.kt",
            ScreenSubViewRegistry.SCREEN_PARCEL to "app/linkpoint/viewer/ui/ParcelAdminScreen.kt",
            ScreenSubViewRegistry.SCREEN_TRANSACTIONS to "app/linkpoint/viewer/ui/DestinationScreens.kt",
            ScreenSubViewRegistry.SCREEN_MUTE_LIST to "app/linkpoint/viewer/ui/BlockedListScreen.kt",
            ScreenSubViewRegistry.SCREEN_SEARCH to "app/linkpoint/viewer/ui/GridSearchScreen.kt",
            ScreenSubViewRegistry.SCREEN_SETTINGS to "app/linkpoint/viewer/ui/SettingsScreen.kt",
            ScreenSubViewRegistry.SCREEN_CACHE to "app/linkpoint/viewer/ui/MoreScreens.kt",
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

        val blockedListScreen = sourceCache.getValue("app/linkpoint/viewer/ui/BlockedListScreen.kt")
        assertFalse("BlockedListScreen must not render duplicate local BlockFilter chips", blockedListScreen.contains("blocked_filter_"))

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
            ScreenSubViewRegistry.SCREEN_PROFILE,
            ScreenSubViewRegistry.SCREEN_GROUPS,
            ScreenSubViewRegistry.SCREEN_NOTICES,
            ScreenSubViewRegistry.SCREEN_MAP,
            ScreenSubViewRegistry.SCREEN_INVENTORY,
            ScreenSubViewRegistry.SCREEN_OUTFITS,
            ScreenSubViewRegistry.SCREEN_OBJECTS,
            ScreenSubViewRegistry.SCREEN_PARCEL,
            ScreenSubViewRegistry.SCREEN_TRANSACTIONS,
            ScreenSubViewRegistry.SCREEN_MUTE_LIST,
            ScreenSubViewRegistry.SCREEN_SEARCH,
            ScreenSubViewRegistry.SCREEN_SETTINGS,
            ScreenSubViewRegistry.SCREEN_CACHE,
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
            ScreenSubViewRegistry.SCREEN_TELEPORT,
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

    @Test
    fun `experience permission TalkBack accessibility strings resolve and localize across locales`() {
        val baseContext = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val title = "Welcome Hub"
        val owner = "Governor Linden"

        fun localizedContext(locale: Locale): Context {
            val config = Configuration(baseContext.resources.configuration)
            config.setLocale(locale)
            return baseContext.createConfigurationContext(config)
        }

        val enContext = localizedContext(Locale.US)
        val enExplanation = enContext.getString(R.string.system_dialog_experience_permission_explanation)
        val enAnnouncement = enContext.getString(
            R.string.system_dialog_experience_permission_announcement,
            title,
            owner,
            enExplanation,
        )
        val enAllow = enContext.getString(R.string.system_dialog_experience_allow_cd, title, owner)
        val enIgnore = enContext.getString(R.string.system_dialog_experience_ignore_cd, title, owner)
        val enBlock = enContext.getString(R.string.system_dialog_experience_block_cd, title, owner)

        assertTrue(title in enAnnouncement)
        assertTrue(owner in enAnnouncement)
        assertTrue(enExplanation in enAnnouncement)
        assertEquals("Allow Experience $title (Owner: $owner)", enAllow)
        assertEquals("Ignore Experience $title (Owner: $owner)", enIgnore)
        assertEquals("Block Experience $title (Owner: $owner)", enBlock)

        val localizedLocales = listOf(
            Locale.forLanguageTag("ar"),
            Locale.GERMAN,
            Locale.forLanguageTag("es"),
            Locale.FRENCH,
            Locale.ITALIAN,
            Locale.JAPANESE,
            Locale.KOREAN,
            Locale.forLanguageTag("pt-BR"),
            Locale.forLanguageTag("ru"),
            Locale.SIMPLIFIED_CHINESE,
        )
        for (locale in localizedLocales) {
            val ctx = localizedContext(locale)
            val explanation = ctx.getString(R.string.system_dialog_experience_permission_explanation)
            val announcement = ctx.getString(
                R.string.system_dialog_experience_permission_announcement,
                title,
                owner,
                explanation,
            )
            val allow = ctx.getString(R.string.system_dialog_experience_allow_cd, title, owner)
            val ignore = ctx.getString(R.string.system_dialog_experience_ignore_cd, title, owner)
            val block = ctx.getString(R.string.system_dialog_experience_block_cd, title, owner)

            assertTrue("Announcement in $locale must contain title", title in announcement)
            assertTrue("Announcement in $locale must contain owner", owner in announcement)
            assertTrue("Announcement in $locale must contain explanation", explanation in announcement)
            assertFalse("Announcement in $locale must be localized", announcement == enAnnouncement)

            assertTrue("Allow CD in $locale must contain title", title in allow)
            assertTrue("Allow CD in $locale must contain owner", owner in allow)
            assertFalse("Allow CD in $locale must be localized", allow == enAllow)

            assertTrue("Ignore CD in $locale must contain title", title in ignore)
            assertTrue("Ignore CD in $locale must contain owner", owner in ignore)
            assertFalse("Ignore CD in $locale must be localized", ignore == enIgnore)

            assertTrue("Block CD in $locale must contain title", title in block)
            assertTrue("Block CD in $locale must contain owner", owner in block)
            assertFalse("Block CD in $locale must be localized", block == enBlock)
        }
    }
}
