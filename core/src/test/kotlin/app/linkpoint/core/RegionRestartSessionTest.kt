package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.RegionRestartAlertParser
import app.linkpoint.core.model.RegionRestartAlertResult
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.SimEvent
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

class RegionRestartSessionTest {

    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun login(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun alertMessageBody(message: String, extras: List<Pair<String, String>> = emptyList()): ByteArray {
        val w = WireWriter().str1(message).u8(extras.size)
        for ((k, v) in extras) w.str1(k).str1(v)
        return w.toByteArray()
    }

    private fun regionHandshakeBody(
        regionName: String,
        regionId: UUID,
        waterHeight: Float = 20f,
    ): ByteArray {
        val w = WireWriter()
            .u32(0L) // RegionFlags
            .u8(13) // SimAccess (PG)
            .str1(regionName)
            .uuid(UUID(0, 0)) // SimOwner
            .bool(false) // IsEstateManager
            .f32(waterHeight) // WaterHeight
            .f32(1f) // BillableFactor
            .uuid(UUID(0, 0)) // CacheID
            .uuid(UUID(0, 0)) // TerrainBase0
            .uuid(UUID(0, 0)) // TerrainBase1
            .uuid(UUID(0, 0)) // TerrainBase2
            .uuid(UUID(0, 0)) // TerrainBase3
            .uuid(UUID(0, 0)) // TerrainDetail0
            .uuid(UUID(0, 0)) // TerrainDetail1
            .uuid(UUID(0, 0)) // TerrainDetail2
            .uuid(UUID(0, 0)) // TerrainDetail3
            .f32(10f).f32(10f).f32(10f).f32(10f) // TerrainStartHeight00..11
            .f32(20f).f32(20f).f32(20f).f32(20f) // TerrainHeightRange00..11
            // RegionInfo2
            .uuid(regionId)
        return w.toByteArray()
    }

    @Test
    fun parserExtractsStructuredParamsAndPlainTextFallbackAndCancellations() {
        val structured = RegionRestartAlertParser.parse(
            message = "RegionRestart",
            extraParams = listOf("SECONDS" to "272", "NAME" to "Caledon Oxbridge"),
            currentRegionName = "Fallback Region",
        )
        assertEquals(
            RegionRestartAlertResult.Restarting(regionName = "Caledon Oxbridge", remainingSeconds = 272L),
            structured,
        )

        val textMinutes = RegionRestartAlertParser.parse(
            message = "Da Boom will restart in 5 minutes for maintenance.",
            currentRegionName = null,
        )
        assertEquals(
            RegionRestartAlertResult.Restarting(regionName = "Da Boom", remainingSeconds = 300L),
            textMinutes,
        )

        val textComposite = RegionRestartAlertParser.parse(
            message = "This region is restarting in 2 minutes and 30 seconds.",
            currentRegionName = "Ahern",
        )
        assertEquals(
            RegionRestartAlertResult.Restarting(regionName = "Ahern", remainingSeconds = 150L),
            textComposite,
        )

        val textClock = RegionRestartAlertParser.parse(
            message = "Region will restart in 04:32.",
            currentRegionName = "Bay City",
        )
        assertEquals(
            RegionRestartAlertResult.Restarting(regionName = "Bay City", remainingSeconds = 272L),
            textClock,
        )

        val cancelledText = RegionRestartAlertParser.parse(
            message = "The region restart has been canceled.",
            currentRegionName = "Caledon Oxbridge",
        )
        assertEquals(RegionRestartAlertResult.Cancelled(regionName = "Caledon Oxbridge"), cancelledText)

        val cancelledParam = RegionRestartAlertParser.parse(
            message = "",
            extraParams = listOf("Message" to "RegionRestartCancelled", "NAME" to "Ahern"),
        )
        assertEquals(RegionRestartAlertResult.Cancelled(regionName = "Ahern"), cancelledParam)

        assertEquals("04:32", RegionRestartAlertParser.formatCountdown(272L))
        assertEquals("00:00", RegionRestartAlertParser.formatCountdown(0L))
        assertEquals("1:05:09", RegionRestartAlertParser.formatCountdown(3909L))
    }

    @Test
    fun udpAndEventQueueRestartAlertsPopulateStateDeduplicateAndCancel() = runBlocking {
        val nowMs = AtomicLong(1_000_000L)
        val sim = FakeSim()
        val sc = scope()
        val session = createTestViewerSession(
            http = noHttp,
            scope = sc,
            clock = { nowMs.get() },
        )
        val notices = mutableListOf<ViewerNotice>()
        val noticeJob = launch(Dispatchers.Unconfined) {
            session.notices.collect { notices += it }
        }
        try {
            session.connect(login(sim))
            // Drain FakeSim's auto RegionHandshake ("Testville", sent on
            // CompleteAgentMovement) before injecting our own: connect()
            // returns before it is necessarily processed, and a late
            // auto-handshake would flip the previous region and make the
            // same-region handshake below look like a region change.
            val _ = session.region.awaitState(timeoutMs = 3_000L, what = "FakeSim auto-handshake") {
                it?.name == "Testville"
            }
            sim.inject(Outgoing(Msg.RegionHandshake, regionHandshakeBody("Caledon Oxbridge", UUID.randomUUID()), true))
            val _ = session.region.awaitState(timeoutMs = 3_000L, what = "Caledon Oxbridge handshake") {
                it?.name == "Caledon Oxbridge"
            }

            // 1. UDP AlertMessage with AlertInfo SECONDS and NAME
            sim.inject(
                Outgoing(
                    Msg.AlertMessage,
                    alertMessageBody(
                        message = "This region will restart for rolling maintenance.",
                        extras = listOf("SECONDS" to "300", "NAME" to "Caledon Oxbridge"),
                    ),
                    true,
                ),
            )
            val firstState = session.regionRestartState.awaitStateValue(timeoutMs = 3_000L, what = "initial restart state") { it }
            assertEquals("Caledon Oxbridge", firstState.regionName)
            assertEquals(1_000_000L + 300_000L, firstState.restartAtMs)
            assertEquals(300L, firstState.remainingSeconds(1_000_000L))
            val firstNotificationId = firstState.notificationId
            val activeAlerts1 = session.notifications.value.filter { it.kind == NotificationKind.SIMULATOR_ALERT }
            assertEquals(1, activeAlerts1.size)
            assertEquals(firstNotificationId, activeAlerts1.single().id)

            // 2. Follow-up EventQueue AlertMessage updates the same restart state and notification in place
            nowMs.set(1_060_000L)
            session.onEvent(
                SimEvent(
                    message = "AlertMessage",
                    body = mapOf(
                        "AlertData" to listOf(mapOf("Message" to "Region will restart in 4 minutes.")),
                        "AlertInfo" to listOf(
                            mapOf("Message" to "SECONDS", "ExtraParams" to "240"),
                            mapOf("Message" to "NAME", "ExtraParams" to "Caledon Oxbridge"),
                        ),
                    ),
                ),
            )
            val updatedState = session.regionRestartState.awaitStateValue(timeoutMs = 3_000L, what = "updated restart state") {
                it?.takeIf { state -> state.updatedAtMs == 1_060_000L }
            }
            assertEquals(firstNotificationId, updatedState.notificationId)
            assertEquals(1_060_000L + 240_000L, updatedState.restartAtMs)
            assertEquals("Region will restart in 4 minutes.", updatedState.rawMessage)
            val activeAlerts2 = session.notifications.value.filter { it.kind == NotificationKind.SIMULATOR_ALERT }
            assertEquals("Follow-up warning must deduplicate in place", 1, activeAlerts2.size)
            assertEquals(firstNotificationId, activeAlerts2.single().id)
            assertEquals("Region will restart in 4 minutes.", activeAlerts2.single().body)

            // 3. Cancellation clears regionRestartState, resolves notification, and emits info notice
            nowMs.set(1_070_000L)
            sim.inject(
                Outgoing(
                    Msg.AlertMessage,
                    alertMessageBody("The region restart has been canceled."),
                    true,
                ),
            )
            val _ = session.regionRestartState.awaitState(timeoutMs = 3_000L, what = "restart cancellation") { it == null }

            val resolvedAlert = session.notifications.value.first { it.id == firstNotificationId }
            assertEquals(NotificationStatus.RESOLVED, resolvedAlert.status)
            assertEquals("Restart canceled", resolvedAlert.resolutionSummary)
            assertTrue(
                "Cancellation should emit confirmation info notice",
                notices.any { it is ViewerNotice.Info && it.text.contains("canceled", ignoreCase = true) },
            )
        } finally {
            noticeJob.cancel()
            session.logout()
            sim.close()
            sc.cancel()
        }
    }

    @Test
    fun plainTextFallbackAndRegionHandshakeClearRestartState() = runBlocking {
        val nowMs = AtomicLong(2_000_000L)
        val sim = FakeSim()
        val sc = scope()
        val session = createTestViewerSession(
            http = noHttp,
            scope = sc,
            clock = { nowMs.get() },
        )
        try {
            session.connect(login(sim))
            // Drain FakeSim's auto RegionHandshake ("Testville", sent on
            // CompleteAgentMovement) before injecting our own: connect()
            // returns before it is necessarily processed, and a late
            // auto-handshake would flip the previous region and make the
            // same-region handshake below look like a region change.
            val _ = session.region.awaitState(timeoutMs = 3_000L, what = "FakeSim auto-handshake") {
                it?.name == "Testville"
            }
            val regionAId = UUID.randomUUID()
            val regionBId = UUID.randomUUID()
            sim.inject(Outgoing(Msg.RegionHandshake, regionHandshakeBody("Caledon Oxbridge", regionAId), true))
            val _ = session.region.awaitState(timeoutMs = 3_000L, what = "Caledon Oxbridge handshake") {
                it?.name == "Caledon Oxbridge"
            }

            // Plain-text fallback without AlertInfo params
            session.onEvent(
                SimEvent(
                    message = "AlertMessage",
                    body = mapOf(
                        "AlertData" to listOf(mapOf("Message" to "Caledon Oxbridge will restart in 2 minutes for maintenance.")),
                    ),
                ),
            )
            val state = session.regionRestartState.awaitStateValue(timeoutMs = 3_000L, what = "plain-text restart state") { it }
            assertEquals("Caledon Oxbridge", state.regionName)
            assertEquals(2_000_000L + 120_000L, state.restartAtMs)
            val notifId = state.notificationId

            // Same-region handshake must NOT clear active restart
            sim.inject(Outgoing(Msg.RegionHandshake, regionHandshakeBody("Caledon Oxbridge", regionAId, waterHeight = 21f), true))
            val _ = session.region.awaitState(timeoutMs = 3_000L, what = "same-region handshake processed") {
                it?.name == "Caledon Oxbridge" && it.waterHeight == 21f
            }
            assertNotNull(
                "Same-region handshake must not clear restart state " +
                    "(region=${session.region.value}, restart=${session.regionRestartState.value}, " +
                    "notification=${session.notifications.value.firstOrNull { it.id == notifId }})",
                session.regionRestartState.value,
            )

            // Different-region handshake clears restart state and resolves notification
            sim.inject(Outgoing(Msg.RegionHandshake, regionHandshakeBody("Bay City Harbor", regionBId), true))
            val _ = session.region.awaitState(timeoutMs = 3_000L, what = "Bay City Harbor handshake") {
                it?.name == "Bay City Harbor"
            }
            val _ = session.regionRestartState.awaitState(timeoutMs = 3_000L, what = "restart cleared on region change") {
                it == null
            }

            assertNull(session.regionRestartState.value)
            val resolved = session.notifications.value.first { it.id == notifId }
            assertEquals(NotificationStatus.RESOLVED, resolved.status)
            assertEquals("Left restarting region", resolved.resolutionSummary)
        } finally {
            session.logout()
            sim.close()
            sc.cancel()
        }
    }

    @Test
    fun disconnectClearsActiveRegionRestartState() = runBlocking {
        val nowMs = AtomicLong(3_000_000L)
        val sim = FakeSim()
        val sc = scope()
        val session = createTestViewerSession(
            http = noHttp,
            scope = sc,
            clock = { nowMs.get() },
        )
        try {
            session.connect(login(sim))
            sim.inject(
                Outgoing(
                    Msg.AlertMessage,
                    alertMessageBody("Region is restarting in 3 minutes."),
                    true,
                ),
            )
            val restartState = session.regionRestartState.awaitStateValue(timeoutMs = 3_000L, what = "disconnect test restart state") { it }
            val notifId = restartState.notificationId

            session.logout()
            assertNull(session.regionRestartState.value)
            assertTrue(
                "No active restart notification should remain after logout",
                session.notifications.value.none { it.id == notifId && it.isActive },
            )
        } finally {
            sim.close()
            sc.cancel()
        }
    }
}
