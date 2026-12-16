package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.util.UUID

/**
 * Static guardrail preventing new non-live `:core` tests from:
 * 1. Constructing [ViewerSession] directly without fast timeouts (instead of [createTestViewerSession]).
 * 2. Defining local UDP fake simulators that handle `Msg.CompleteAgentMovement` without replying to
 *    `Msg.LogoutRequest`.
 *
 * Modeled on [NoWallClockPollingGuardrailTest], with ratcheted legacy allowlists for pre-existing
 * files that are out of scope for bulk migration.
 */
class TestViewerSessionGuardrailTest {

    data class Violation(
        val filePath: String,
        val lineNumber: Int,
        val kind: Kind,
        val reason: String,
        val line: String,
    ) {
        enum class Kind {
            DIRECT_VIEWER_SESSION_WITHOUT_FAST_TIMEOUTS,
            FAKE_SIM_MISSING_LOGOUT_REQUEST,
        }

        override fun toString(): String = "$filePath:$lineNumber: $reason -> ${line.trim()}"
    }

    @Test
    fun noNewCoreTestsBypassFastTestViewerSessionTimeouts() {
        val testRoot = WallClockPollingScanner.resolveModuleTestRoot("core")
        val violationsByFile = scanDirectory(testRoot)
            .filter { it.kind == Violation.Kind.DIRECT_VIEWER_SESSION_WITHOUT_FAST_TIMEOUTS }
            .groupBy { it.filePath }

        val unlisted = violationsByFile
            .filterKeys { it !in LEGACY_DIRECT_VIEWER_SESSION_ALLOWLIST }
            .values
            .flatten()

        assertTrue(
            "New non-live :core tests must construct ViewerSession via createTestViewerSession(...) " +
                "or explicitly configure logoutTimeoutMs:\n" +
                unlisted.joinToString("\n"),
            unlisted.isEmpty(),
        )

        val stale = LEGACY_DIRECT_VIEWER_SESSION_ALLOWLIST.filter { it !in violationsByFile }
        assertTrue(
            "Stale entries in LEGACY_DIRECT_VIEWER_SESSION_ALLOWLIST (remove migrated files to ratchet downward):\n" +
                stale.joinToString("\n"),
            stale.isEmpty(),
        )
    }

    @Test
    fun noNewLocalFakeSimsOmitLogoutRequest() {
        val testRoot = WallClockPollingScanner.resolveModuleTestRoot("core")
        val violationsByFile = scanDirectory(testRoot)
            .filter { it.kind == Violation.Kind.FAKE_SIM_MISSING_LOGOUT_REQUEST }
            .groupBy { it.filePath }

        val unlisted = violationsByFile
            .filterKeys { it !in LEGACY_SIM_MISSING_LOGOUT_ALLOWLIST }
            .values
            .flatten()

        assertTrue(
            "New local fake UDP simulators in :core tests must handle Msg.LogoutRequest with Msg.LogoutReply:\n" +
                unlisted.joinToString("\n"),
            unlisted.isEmpty(),
        )

        val stale = LEGACY_SIM_MISSING_LOGOUT_ALLOWLIST.filter { it !in violationsByFile }
        assertTrue(
            "Stale entries in LEGACY_SIM_MISSING_LOGOUT_ALLOWLIST (remove fixed files to ratchet downward):\n" +
                stale.joinToString("\n"),
            stale.isEmpty(),
        )
    }

    @Test
    fun rejectsDirectViewerSessionWithoutFastTimeouts() {
        val sample =
            """
            package app.linkpoint.core
            class SampleUnconfiguredSessionTest {
                fun badTest() {
                    val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                }
            }
            """.trimIndent()

        val violations = scanSource("app/linkpoint/core/SampleUnconfiguredSessionTest.kt", sample)
        assertEquals(1, violations.size)
        assertEquals(Violation.Kind.DIRECT_VIEWER_SESSION_WITHOUT_FAST_TIMEOUTS, violations.single().kind)
    }

    @Test
    fun rejectsLocalFakeSimMissingLogoutRequest() {
        val sample =
            """
            package app.linkpoint.core
            class SampleSimTest {
                private class LocalSim : AutoCloseable {
                    val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
                    fun handle(id: Int) {
                        when (id) {
                            Msg.CompleteAgentMovement -> Unit
                        }
                    }
                    override fun close() = socket.close()
                }
            }
            """.trimIndent()

        val violations = scanSource("app/linkpoint/core/SampleSimTest.kt", sample)
        assertEquals(1, violations.size)
        assertEquals(Violation.Kind.FAKE_SIM_MISSING_LOGOUT_REQUEST, violations.single().kind)
    }

    @Test
    fun acceptsCreateTestViewerSessionAndLogoutHandlingSim() {
        val sample =
            """
            package app.linkpoint.core
            class SampleGoodTest {
                private class GoodSim : AutoCloseable {
                    val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
                    fun handle(id: Int) {
                        when (id) {
                            Msg.CompleteAgentMovement -> Unit
                            Msg.LogoutRequest -> Unit
                        }
                    }
                    override fun close() = socket.close()
                }
                fun goodTest() {
                    val session = createTestViewerSession(http, scope)
                    val explicit = ViewerSession(
                        http,
                        scope,
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                        logoutTimeoutMs = 100L,
                    )
                }
            }
            """.trimIndent()

        val violations = scanSource("app/linkpoint/core/SampleGoodTest.kt", sample)
        assertTrue("Expected no violations for valid test setup, got: $violations", violations.isEmpty())
    }

    @Test
    fun viewerSessionPreservesProductionTimeoutDefaultsAndRespectsCustomLogoutTimeout() = runBlocking {
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ) = HttpResponse(404, ByteArray(0))
        }

        // 1. Verify production defaults remain unchanged.
        val defaultScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val prodSession = ViewerSession(http, defaultScope)
            val logoutTimeoutField = ViewerSession::class.java.getDeclaredField("logoutTimeoutMs").apply {
                isAccessible = true
            }
            val bakeRetryField = ViewerSession::class.java.getDeclaredField("appearanceBakeRetryBaseDelayMs").apply {
                isAccessible = true
            }
            assertEquals(5_000L, logoutTimeoutField.getLong(prodSession))
            assertEquals(3_000L, prodSession.udpLinkReplyTimeoutMs)
            assertEquals(15_000L, prodSession.udpFolderFetchTimeoutMs)
            assertEquals(250L, bakeRetryField.getLong(prodSession))
        } finally {
            defaultScope.cancel()
        }

        // 2. Verify createTestViewerSession configures fast positive timeouts and logout() honors logoutTimeoutMs.
        val silentLogoutSim = object : AutoCloseable {
            val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 100 }
            val agent: UUID = UUID.randomUUID()

            @Volatile var running = true
            private var seq = 0

            @Volatile private var client: SocketAddress? = null

            private val thread = Thread {
                val buf = ByteArray(4096)
                while (running) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                    } catch (_: java.net.SocketTimeoutException) {
                        continue
                    } catch (_: Exception) {
                        return@Thread
                    }
                    client = dp.socketAddress
                    val pkt = PacketCodec.decode(buf, dp.length)
                    if (pkt.reliable) send(Messages.packetAck(listOf(pkt.sequence)))
                    if (pkt.messageId == Msg.CompleteAgentMovement) {
                        send(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter()
                                    .uuid(agent)
                                    .uuid(UUID.randomUUID())
                                    .vec3(128f, 128f, 25f)
                                    .vec3(1f, 0f, 0f)
                                    .u64((1000L * 256L shl 32) or (1000L * 256L))
                                    .u32(0)
                                    .u16(0)
                                    .toByteArray(),
                                true,
                            ),
                        )
                    }
                    // Intentionally ignore Msg.LogoutRequest to verify logoutTimeoutMs override.
                }
            }.apply {
                isDaemon = true
                start()
            }

            private fun send(msg: Outgoing) {
                val dest = client ?: return
                val bytes = PacketCodec.encode(++seq, if (msg.reliable) PacketFlags.RELIABLE else 0, msg.id, msg.body)
                val _ = runCatching { socket.send(DatagramPacket(bytes, bytes.size, dest)) }
            }

            override fun close() {
                running = false
                val _ = runCatching { socket.close() }
            }
        }

        silentLogoutSim.use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(http, scope, logoutTimeoutMs = 75L)
            try {
                assertEquals(DEFAULT_TEST_UDP_LINK_REPLY_TIMEOUT_MS, session.udpLinkReplyTimeoutMs)
                assertEquals(DEFAULT_TEST_UDP_FOLDER_FETCH_TIMEOUT_MS, session.udpFolderFetchTimeoutMs)
                session.connect(
                    LoginResult(
                        agentId = sim.agent.toString(),
                        sessionId = UUID.randomUUID().toString(),
                        secureSessionId = UUID.randomUUID().toString(),
                        circuitCode = 42,
                        simIp = "127.0.0.1",
                        simPort = sim.socket.localPort,
                        seedCapability = "",
                        firstName = "Timeout",
                        lastName = "Tester",
                        regionX = 256000,
                        regionY = 256000,
                        message = "",
                        buddies = emptyList(),
                        inventoryRootId = UUID.randomUUID().toString(),
                        mfaHash = null,
                        raw = emptyMap(),
                    ),
                )
                val startNs = System.nanoTime()
                session.logout()
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                assertEquals(ConnectionState.DISCONNECTED, session.state.value)
                assertTrue(
                    "logout() with logoutTimeoutMs=75L should finish well under 2_000ms (took ${elapsedMs}ms)",
                    elapsedMs < 2_000L,
                )
            } finally {
                scope.cancel()
            }
        }
    }

    companion object {
        private val DIRECT_VIEWER_SESSION_REGEX = Regex("""(?<![A-Za-z0-9_])ViewerSession\s*\(""")
        private val LOGOUT_TIMEOUT_ARG_REGEX = Regex("""\blogoutTimeoutMs\s*=""")

        private val EXEMPT_FILES: Set<String> =
            WallClockPollingScanner.DEFAULT_EXEMPT_FILES +
                setOf(
                    "FastTimeoutViewerSessionFixtureTest.kt",
                    "TestViewerSessionFactory.kt",
                    "TestViewerSessionGuardrailTest.kt",
                )

        private val LEGACY_SIM_MISSING_LOGOUT_ALLOWLIST: Set<String> =
            setOf(
                "app/linkpoint/core/GroupAdminControllerTest.kt",
                "app/linkpoint/core/LibraryAutoCopyBeforeWearTest.kt",
                "app/linkpoint/core/MobileNetworkRecoveryTest.kt",
            )

        private val LEGACY_DIRECT_VIEWER_SESSION_ALLOWLIST: Set<String> =
            setOf(
                "app/linkpoint/core/AbuseReportTest.kt",
                "app/linkpoint/core/AccountMaturitySessionTest.kt",
                "app/linkpoint/core/AgentUpdateCoordinatorTest.kt",
                "app/linkpoint/core/AgentWearablesAndCofSyncTest.kt",
                "app/linkpoint/core/AgentWearablesAndCofTest.kt",
                "app/linkpoint/core/AppearanceBakingPipelineTest.kt",
                "app/linkpoint/core/AreaPrefetchAndResidentLookupTest.kt",
                "app/linkpoint/core/AssetUploadFlowTest.kt",
                "app/linkpoint/core/AttachmentProtocolAndNameValueTest.kt",
                "app/linkpoint/core/AutoPilotStepTest.kt",
                "app/linkpoint/core/AvatarNameFanoutCoalescingTest.kt",
                "app/linkpoint/core/AvatarSitHandshakeTest.kt",
                "app/linkpoint/core/BackgroundPowerProfileTest.kt",
                "app/linkpoint/core/BuildAndTaskInventoryTest.kt",
                "app/linkpoint/core/BuildStudioFeaturesProtocolTest.kt",
                "app/linkpoint/core/ChatHistoryHydrationTest.kt",
                "app/linkpoint/core/ChatReadCursorTest.kt",
                "app/linkpoint/core/CofCoordinatorAndAttachmentTrackerTest.kt",
                "app/linkpoint/core/EepSerializerTest.kt",
                "app/linkpoint/core/EepSettingsPipelineTest.kt",
                "app/linkpoint/core/EndpointPolicyAndTransportSecurityTest.kt",
                "app/linkpoint/core/EventDrivenIdleAndDozeRecoveryTest.kt",
                "app/linkpoint/core/EventQueueBackoffAndWatchdogTest.kt",
                "app/linkpoint/core/FindAgentFriendMapTrackingTest.kt",
                "app/linkpoint/core/FixedEnvironmentTest.kt",
                "app/linkpoint/core/GesturePlaybackSessionTest.kt",
                "app/linkpoint/core/GridCapabilityIsolationTest.kt",
                "app/linkpoint/core/GridSearchDirectoryTest.kt",
                "app/linkpoint/core/GridSearchTimeoutTest.kt",
                "app/linkpoint/core/GroundSitTest.kt",
                "app/linkpoint/core/GroupAdminControllerTest.kt",
                "app/linkpoint/core/GroupAndOffersTest.kt",
                "app/linkpoint/core/GroupManagementProtocolTest.kt",
                "app/linkpoint/core/GroupRosterCoalescingTest.kt",
                "app/linkpoint/core/HudTest.kt",
                "app/linkpoint/core/IncrementalLandmarkIndexTest.kt",
                "app/linkpoint/core/InventoryBatchFetchTest.kt",
                "app/linkpoint/core/InventoryBoundedCrawlAndEvictionTest.kt",
                "app/linkpoint/core/InventoryCrawlPerformanceTest.kt",
                "app/linkpoint/core/InventoryGiveAndFilterTest.kt",
                "app/linkpoint/core/InventoryLibraryTest.kt",
                "app/linkpoint/core/InventoryLinkResolutionTest.kt",
                "app/linkpoint/core/InventoryLiveMergeTest.kt",
                "app/linkpoint/core/InventoryPushAndFetchRefreshTest.kt",
                "app/linkpoint/core/InventoryStreamingAndShoppingTest.kt",
                "app/linkpoint/core/KickUserDisconnectOrderingTest.kt",
                "app/linkpoint/core/KillObjectSeatedAvatarTest.kt",
                "app/linkpoint/core/LLWearableCodecAndUploadTest.kt",
                "app/linkpoint/core/LandmarkResolutionTest.kt",
                "app/linkpoint/core/LibraryAutoCopyBeforeWearTest.kt",
                "app/linkpoint/core/LindenPaymentTest.kt",
                "app/linkpoint/core/LocalGridServerTest.kt",
                "app/linkpoint/core/LogoutAckAndMovementRetryTest.kt",
                "app/linkpoint/core/MapSearchTeleportProtocolTest.kt",
                "app/linkpoint/core/MaterialWriterTest.kt",
                "app/linkpoint/core/MeanCollisionAlertTest.kt",
                "app/linkpoint/core/MissedVoiceCallNotificationTest.kt",
                "app/linkpoint/core/MobileNetworkRecoveryTest.kt",
                "app/linkpoint/core/MockGridSoundTest.kt",
                "app/linkpoint/core/MockGridTest.kt",
                "app/linkpoint/core/MonotonicCircuitAndPauseTest.kt",
                "app/linkpoint/core/MultiLayerBomWearablesTest.kt",
                "app/linkpoint/core/NavigationBoundsAndAreaSearchTest.kt",
                "app/linkpoint/core/NotecardSafetyAndInventoryActionsTest.kt",
                "app/linkpoint/core/NotificationCenterAndLoadUrlTest.kt",
                "app/linkpoint/core/ObjectPropertiesFamilyCoalescingTest.kt",
                "app/linkpoint/core/OutfitActionResultTest.kt",
                "app/linkpoint/core/OutfitsSearchSaveAndQuickStripTest.kt",
                "app/linkpoint/core/ParcelCommerceTest.kt",
                "app/linkpoint/core/ParcelEnvironmentSessionTest.kt",
                "app/linkpoint/core/ParcelObjectsAndScopedUpdateTest.kt",
                "app/linkpoint/core/ParcelPermissionsAndSyncTest.kt",
                "app/linkpoint/core/ParcelSaleAndReleaseTest.kt",
                "app/linkpoint/core/PerGridCacheIsolationTest.kt",
                "app/linkpoint/core/PersistentConnectionTest.kt",
                "app/linkpoint/core/ProtocolUtf8AndRlvaFixesTest.kt",
                "app/linkpoint/core/ReconnectContinuityAndClassifierTest.kt",
                "app/linkpoint/core/RegionSearchAndFavoritesTest.kt",
                "app/linkpoint/core/RegionSwitchTest.kt",
                "app/linkpoint/core/RezAndDeRezTest.kt",
                "app/linkpoint/core/RlvaSharedFolderAndVisionTest.kt",
                "app/linkpoint/core/ScriptControlTest.kt",
                "app/linkpoint/core/ScriptDialogTest.kt",
                "app/linkpoint/core/ServerSideAppearanceTest.kt",
                "app/linkpoint/core/SessionAlwaysRunSyncTest.kt",
                "app/linkpoint/core/SessionChatBudgetsTest.kt",
                "app/linkpoint/core/SessionFlightStateTest.kt",
                "app/linkpoint/core/SessionRobustnessTest.kt",
                "app/linkpoint/core/SessionTest.kt",
                "app/linkpoint/core/ShapeSaveSessionTest.kt",
                "app/linkpoint/core/SimTelemetryAndLocalGridTest.kt",
                "app/linkpoint/core/SocialTest.kt",
                "app/linkpoint/core/SoundProtocolTest.kt",
                "app/linkpoint/core/StackedWearablesTest.kt",
                "app/linkpoint/core/TeleportEventQueueRecoveryTest.kt",
                "app/linkpoint/core/TeleportFailureClassificationTest.kt",
                "app/linkpoint/core/TeleportSessionLifecycleTest.kt",
                "app/linkpoint/core/UdpAssetUploadAndWearableSaveTest.kt",
                "app/linkpoint/core/UnreadAndPeerNameTest.kt",
                "app/linkpoint/core/UuidNamesBatchingTest.kt",
                "app/linkpoint/core/ViewerParityTest.kt",
                "app/linkpoint/core/ViewerSessionResetTest.kt",
                "app/linkpoint/core/ViewerSessionRetainedChatTest.kt",
                "app/linkpoint/core/WearableUdpPersistenceTest.kt",
                "app/linkpoint/core/WorldMapProtocolAndLandmarksTest.kt",
                "app/linkpoint/core/WorldObjectInteractionTest.kt",
                "app/linkpoint/core/WornItemResolutionFailClosedTest.kt",
                "app/linkpoint/core/inventory/AssetUploadPipelineSessionTest.kt",
                "app/linkpoint/core/inventory/InventoryBulkOperationsTest.kt",
                "app/linkpoint/core/inventory/InventoryMutationsSessionTest.kt",
                "app/linkpoint/core/inventory/InventoryPermissionsAndPropertiesTest.kt",
                "app/linkpoint/core/tools/LovenseEngineTest.kt",
                "app/linkpoint/core/voice/VoiceCallSignalingTest.kt",
                "app/linkpoint/core/voice/VoiceSessionTest.kt",
            )

        fun scanDirectory(testRoot: File): List<Violation> {
            val violations = mutableListOf<Violation>()
            testRoot.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .filterNot { it.name in EXEMPT_FILES }
                .sortedBy { it.path }
                .forEach { file ->
                    val relativePath = file.relativeTo(testRoot).path.replace(File.separatorChar, '/')
                    violations += scanSource(relativePath, file.readText())
                }
            return violations
        }

        fun scanSource(
            filePath: String,
            source: String,
        ): List<Violation> {
            val violations = mutableListOf<Violation>()
            val lines = source.lines()
            val strippedLines = ArrayList<String>(lines.size)
            var inBlockComment = false
            for (raw in lines) {
                val (code, nextInBlock) = stripComments(raw, inBlockComment)
                inBlockComment = nextInBlock
                strippedLines += code
            }

            for (index in strippedLines.indices) {
                val code = strippedLines[index]
                val match = DIRECT_VIEWER_SESSION_REGEX.find(code) ?: continue
                val callSnippet = extractCallExpression(strippedLines, index, match.range.last)
                if (!LOGOUT_TIMEOUT_ARG_REGEX.containsMatchIn(callSnippet)) {
                    violations +=
                        Violation(
                            filePath = filePath,
                            lineNumber = index + 1,
                            kind = Violation.Kind.DIRECT_VIEWER_SESSION_WITHOUT_FAST_TIMEOUTS,
                            reason = "Direct ViewerSession(...) call without fast timeout configuration",
                            line = lines[index],
                        )
                }
            }

            val strippedAll = strippedLines.joinToString("\n")
            if ("DatagramSocket(" in strippedAll &&
                "Msg.CompleteAgentMovement" in strippedAll &&
                "Msg.LogoutRequest" !in strippedAll
            ) {
                val simLineIndex = strippedLines.indexOfFirst { "DatagramSocket(" in it }.coerceAtLeast(0)
                violations +=
                    Violation(
                        filePath = filePath,
                        lineNumber = simLineIndex + 1,
                        kind = Violation.Kind.FAKE_SIM_MISSING_LOGOUT_REQUEST,
                        reason = "Local fake UDP simulator omits Msg.LogoutRequest reply",
                        line = lines[simLineIndex],
                    )
            }

            return violations
        }

        private fun stripComments(
            line: String,
            initiallyInBlockComment: Boolean,
        ): Pair<String, Boolean> {
            val out = StringBuilder(line.length)
            var inBlock = initiallyInBlockComment
            var i = 0
            while (i < line.length) {
                if (inBlock) {
                    if (i + 1 < line.length && line[i] == '*' && line[i + 1] == '/') {
                        inBlock = false
                        i += 2
                    } else {
                        i++
                    }
                } else {
                    if (i + 1 < line.length && line[i] == '/' && line[i + 1] == '/') {
                        break
                    } else if (i + 1 < line.length && line[i] == '/' && line[i + 1] == '*') {
                        inBlock = true
                        i += 2
                    } else {
                        out.append(line[i])
                        i++
                    }
                }
            }
            return out.toString() to inBlock
        }

        private fun extractCallExpression(
            lines: List<String>,
            startIndex: Int,
            openParenIndex: Int,
        ): String {
            val sb = StringBuilder()
            var depth = 0
            var started = false
            for (i in startIndex until minOf(lines.size, startIndex + 30)) {
                val line = lines[i]
                val begin = if (i == startIndex) openParenIndex else 0
                for (j in begin until line.length) {
                    val ch = line[j]
                    sb.append(ch)
                    if (ch == '(') {
                        depth++
                        started = true
                    } else if (ch == ')') {
                        depth--
                        if (started && depth <= 0) {
                            return sb.toString()
                        }
                    }
                }
                sb.append('\n')
            }
            return sb.toString()
        }
    }
}
