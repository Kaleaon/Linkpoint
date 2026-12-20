package app.linkpoint.core

import app.linkpoint.core.inventory.AisClient
import app.linkpoint.core.inventory.AisHttpResponse
import app.linkpoint.core.inventory.AisTransport
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.net.EventQueue
import app.linkpoint.core.net.EventQueueExit
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LiveLatencyMetricsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun budgetsParseSplitCapabilityThresholdsAndPerTypeCompletionRatios() {
        val budgets = LiveLatencyBudgets.fromEnv(
            mapOf(
                "OPENSIM_BUDGET_MODE" to "strict",
                "OPENSIM_BUDGET_GET_TEXTURE_MS" to "1200",
                "OPENSIM_BUDGET_GET_MESH2_MS" to "1400",
                "OPENSIM_BUDGET_SCULPT_FETCH_MS" to "1100",
                "OPENSIM_BUDGET_VIEWER_ASSET_MS" to "1300",
                "OPENSIM_BUDGET_EVENT_QUEUE_DELIVERY_MS" to "900",
                "OPENSIM_BUDGET_AIS_OUTFIT_MS" to "800",
                "OPENSIM_BUDGET_MIN_ASSET_COMPLETION_RATIO" to "0.92",
                "OPENSIM_BUDGET_MIN_TEXTURE_COMPLETION_RATIO" to "0.95",
                "OPENSIM_BUDGET_MIN_MESH_COMPLETION_RATIO" to "0.98",
                "OPENSIM_BUDGET_MIN_SCULPT_COMPLETION_RATIO" to "0.90",
                "OPENSIM_BUDGET_MIN_VIEWER_ASSET_COMPLETION_RATIO" to "0.99",
            ),
        )

        assertEquals(BudgetEnforcementMode.STRICT, budgets.enforcementMode)
        assertEquals(1200L, budgets.getTextureMs)
        assertEquals(1400L, budgets.getMesh2Ms)
        assertEquals(1100L, budgets.sculptFetchMs)
        assertEquals(1300L, budgets.viewerAssetMs)
        assertEquals(900L, budgets.eventQueueDeliveryMs)
        assertEquals(800L, budgets.aisOutfitMs)
        assertEquals(0.92, budgets.minAssetCompletionRatio, 1e-6)
        assertEquals(0.95, budgets.minTextureCompletionRatio, 1e-6)
        assertEquals(0.98, budgets.minMeshCompletionRatio, 1e-6)
        assertEquals(0.90, budgets.minSculptCompletionRatio, 1e-6)
        assertEquals(0.99, budgets.minViewerAssetCompletionRatio, 1e-6)
    }

    @Test
    fun recorderPersistsSplitCapabilitiesPerTypeRatiosAndUnsupportedMarker() {
        val outDir = tempFolder.newFolder("split-metrics")
        var fakeClock = 5_000L
        val budgets = LiveLatencyBudgets.fromEnv(
            mapOf(
                "OPENSIM_BUDGET_MODE" to "strict",
                "OPENSIM_BUDGET_GET_TEXTURE_MS" to "1000",
                "OPENSIM_BUDGET_GET_MESH2_MS" to "1000",
                "OPENSIM_BUDGET_SCULPT_FETCH_MS" to "1000",
                "OPENSIM_BUDGET_VIEWER_ASSET_MS" to "1000",
                "OPENSIM_BUDGET_EVENT_QUEUE_DELIVERY_MS" to "1000",
                "OPENSIM_BUDGET_MIN_MESH_COMPLETION_RATIO" to "0.95",
            ),
        )
        val recorder = LiveLatencyRecorder(
            suite = "OpenSimLiveTest",
            testName = "splitCapsPass",
            budgets = budgets,
            outputDir = outDir,
            monotonicMs = { fakeClock },
            clockUtc = { "2026-12-19T00:00:00Z" },
        )
        fakeClock = 5_400L
        recorder.recordOperation("get_texture", 180L, budgets.getTextureMs)
        recorder.recordOperation("get_mesh2", 210L, budgets.getMesh2Ms)
        recorder.recordOperation("sculpt_fetch", 95L, budgets.sculptFetchMs)
        recorder.recordOperation("viewer_asset", 120L, budgets.viewerAssetMs)
        recorder.recordOperation("event_queue_get", 150L, budgets.eventQueueDeliveryMs)
        recorder.recordUnsupportedOperation("ais3_cof", "InventoryAPIv3 capability not advertised by simulator")
        recorder.recordTypedAssetCompletion("get_texture", requested = 10, decoded = 10, failed = 0)
        recorder.recordTypedAssetCompletion("get_mesh2", requested = 20, decoded = 20, failed = 0)
        recorder.recordAssetCompletion(requested = 30, decoded = 30, failed = 0)

        val report = recorder.finishAndEnforce()
        assertEquals("PASS", report.status)
        assertTrue(report.budgetViolations.isEmpty())

        val jsonFile = outDir.resolve("OpenSimLiveTest-splitCapsPass.json")
        assertTrue(jsonFile.isFile)
        val decoded = Json.decodeFromString<LiveLatencyReport>(jsonFile.readText(Charsets.UTF_8))
        assertEquals(report, decoded)
        val aisOp = decoded.operations.single { it.name == "ais3_cof" }
        assertEquals("UNSUPPORTED", aisOp.status)
        assertTrue(aisOp.withinBudget)
        assertEquals("InventoryAPIv3 capability not advertised by simulator", aisOp.note)
        assertEquals(20, decoded.assetsByType["get_mesh2"]?.decoded)
    }

    @Test
    fun typedAssetCompletionBreachThrowsInStrictMode() {
        val outDir = tempFolder.newFolder("typed-breach")
        val budgets = LiveLatencyBudgets.fromEnv(
            mapOf(
                "OPENSIM_BUDGET_MODE" to "strict",
                "OPENSIM_BUDGET_MIN_TEXTURE_COMPLETION_RATIO" to "0.95",
            ),
        )
        val recorder = LiveLatencyRecorder(
            suite = "OpenSimWorkloadBenchmarkTest",
            testName = "dense-pbr",
            budgets = budgets,
            outputDir = outDir,
            monotonicMs = { 100L },
            clockUtc = { "2026-12-19T00:00:00Z" },
        )
        recorder.recordTypedAssetCompletion("get_texture", requested = 10, decoded = 8, failed = 2)

        val err = try {
            val _ = recorder.finishAndEnforce()
            null
        } catch (e: AssertionError) {
            e
        }
        assertNotNull("Expected strict breach to throw AssertionError", err)
        assertTrue(err!!.message.orEmpty().contains("get_texture"))
        val report = Json.decodeFromString<LiveLatencyReport>(
            outDir.resolve("OpenSimWorkloadBenchmarkTest-dense-pbr.json").readText(Charsets.UTF_8),
        )
        assertEquals("FAIL", report.status)
        assertFalse(report.assetsByType.getValue("get_texture").withinBudget)
    }

    @Test
    fun eventQueueOnPollElapsedMeasuresTransientRecoveryAndDeliveryLatency() = runTest {
        var fakeClock = 1_000L
        var calls = 0
        val pollObservations = ArrayList<Pair<Long, Int>>()
        val transientFailures = ArrayList<Int>()
        val deliveredEvents = ArrayList<String>()

        val fakeHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                calls++
                return if (calls == 1) {
                    fakeClock += 40L
                    HttpResponse(503, "transient error".toByteArray())
                } else {
                    fakeClock += 125L
                    val xml = Llsd.toXml(
                        mapOf(
                            "id" to 7,
                            "events" to listOf(
                                mapOf("message" to "TeleportFinish", "body" to mapOf("ok" to true)),
                            ),
                        ),
                    )
                    HttpResponse(200, xml.toByteArray())
                }
            }
        }

        val eq = EventQueue(
            http = fakeHttp,
            url = "http://127.0.0.1:9002/caps/eq",
            baseBackoffMs = 0L,
            clock = { fakeClock },
        )
        var exit: EventQueueExit? = null
        val job = launch {
            exit = eq.run(
                scope = this,
                onEvent = { ev ->
                    deliveredEvents += ev.message
                    this.cancel()
                },
                onTransientFailure = { count, _ -> transientFailures += count },
                onPollElapsed = { elapsedMs, status -> pollObservations += elapsedMs to status },
            )
        }
        job.join()

        assertEquals(listOf(1), transientFailures)
        assertEquals(listOf("TeleportFinish"), deliveredEvents)
        assertEquals(listOf(40L to 503, 125L to 200), pollObservations)
        assertTrue(exit == null || exit == EventQueueExit.CANCELLED)

        val outDir = tempFolder.newFolder("eq-metrics")
        val budgets = LiveLatencyBudgets.fromEnv(
            mapOf(
                "OPENSIM_BUDGET_MODE" to "strict",
                "OPENSIM_BUDGET_EVENT_QUEUE_DELIVERY_MS" to "500",
            ),
        )
        val recorder = LiveLatencyRecorder(
            suite = "OpenSimLiveSessionTest",
            testName = "eventQueueRecovery",
            budgets = budgets,
            outputDir = outDir,
            monotonicMs = { fakeClock },
            clockUtc = { "2026-12-19T00:00:00Z" },
        )
        recorder.recordOperation(
            name = "event_queue_get",
            elapsedMs = pollObservations.last().first,
            budgetMs = budgets.eventQueueDeliveryMs,
            samplesMs = pollObservations.filter { it.second == 200 }.map { it.first },
        )
        val report = recorder.finishAndEnforce()
        assertEquals("PASS", report.status)
        assertEquals(125L, report.operations.single().elapsedMs)
    }

    @Test
    fun aisClientOperationLatencyCanBeRecordedAndStrictlyEnforced() = runTest {
        var fakeClock = 10_000L
        val transport = object : AisTransport {
            override suspend fun execute(
                method: String,
                url: String,
                body: String?,
                headers: Map<String, String>,
            ): AisHttpResponse {
                fakeClock += 320L
                val xml = Llsd.toXml(mapOf("category_id" to "11111111-1111-4111-8111-111111111111"))
                return AisHttpResponse(200, xml)
            }
        }
        val ais = AisClient(transport, "http://127.0.0.1:9002/caps/ais3", clockMs = { fakeClock }, delayFn = {})
        val start = fakeClock
        val created = ais.createFolder("00000000-0000-0000-0000-000000000001", "LinkpointLiveAisProbe")
        val elapsed = fakeClock - start
        assertEquals("11111111-1111-4111-8111-111111111111", created)

        val outDir = tempFolder.newFolder("ais-metrics")
        val strictBudgets = LiveLatencyBudgets.fromEnv(
            mapOf(
                "OPENSIM_BUDGET_MODE" to "strict",
                "OPENSIM_BUDGET_AIS_OUTFIT_MS" to "200",
            ),
        )
        val recorder = LiveLatencyRecorder(
            suite = "OpenSimLiveSessionTest",
            testName = "ais3CofBreach",
            budgets = strictBudgets,
            outputDir = outDir,
            monotonicMs = { fakeClock },
            clockUtc = { "2026-12-19T00:00:00Z" },
        )
        recorder.recordOperation("ais3_cof", elapsed, strictBudgets.aisOutfitMs)
        val err = try {
            val _ = recorder.finishAndEnforce()
            null
        } catch (e: AssertionError) {
            e
        }
        assertNotNull("Expected AIS3 budget breach to fail in strict mode", err)
        assertTrue(err!!.message.orEmpty().contains("ais3_cof"))
        assertTrue(err.message.orEmpty().contains("320ms"))
    }

    @Test
    fun calibratedDefaultsAreTightAndComputeP50AndP95Accurately() {
        val defaults = LiveLatencyBudgets()
        assertEquals(5_000L, defaults.loginMs)
        assertEquals(10_000L, defaults.objectStreamingMs)
        assertEquals(12_000L, defaults.assetFetchMs)
        assertEquals(8_000L, defaults.getTextureMs)
        assertEquals(8_000L, defaults.getMesh2Ms)
        assertEquals(5_000L, defaults.eventQueueDeliveryMs)
        assertEquals(5_000L, defaults.aisOutfitMs)
        assertEquals(15_000L, defaults.chatEchoMs)
        assertEquals(45_000L, defaults.interRegionTeleportMs)
        assertEquals(150L, defaults.maxPingRttMs)
        assertEquals(0.01f, defaults.maxPacketLossRatio, 1e-6f)

        val envDefaults = LiveLatencyBudgets.fromEnv(emptyMap())
        assertEquals(defaults.chatEchoMs, envDefaults.chatEchoMs)
        assertEquals(defaults.interRegionTeleportMs, envDefaults.interRegionTeleportMs)

        val samples = listOf(10L, 20L, 30L, 40L, 50L, 60L, 70L, 80L, 90L, 100L)
        assertEquals(50L, LiveLatencyRecorder.computeP50(samples))
        assertEquals(100L, LiveLatencyRecorder.computeP95(samples))
        assertEquals(42L, LiveLatencyRecorder.computeP50(listOf(42L)))
        assertEquals(42L, LiveLatencyRecorder.computeP95(listOf(42L)))
    }

    @Test
    fun recordCapabilityLatencyTracksSeparateP50AndP95ForAllFourCapabilities() {
        val outDir = tempFolder.newFolder("cap-percentiles")
        val budgets = LiveLatencyBudgets.fromEnv(
            mapOf(
                "OPENSIM_BUDGET_MODE" to "strict",
                "OPENSIM_BUDGET_GET_TEXTURE_P50_MS" to "100",
                "OPENSIM_BUDGET_GET_TEXTURE_P95_MS" to "250",
                "OPENSIM_BUDGET_GET_MESH2_P50_MS" to "120",
                "OPENSIM_BUDGET_GET_MESH2_P95_MS" to "300",
                "OPENSIM_BUDGET_EVENT_QUEUE_GET_P50_MS" to "150",
                "OPENSIM_BUDGET_EVENT_QUEUE_GET_P95_MS" to "400",
                "OPENSIM_BUDGET_AIS3_P50_MS" to "80",
                "OPENSIM_BUDGET_AIS3_P95_MS" to "200",
            ),
        )
        assertEquals(100L, budgets.getTextureP50Ms)
        assertEquals(250L, budgets.getTextureP95Ms)
        assertEquals(120L, budgets.getMesh2P50Ms)
        assertEquals(300L, budgets.getMesh2P95Ms)
        assertEquals(150L, budgets.eventQueueGetP50Ms)
        assertEquals(400L, budgets.eventQueueGetP95Ms)
        assertEquals(80L, budgets.ais3P50Ms)
        assertEquals(200L, budgets.ais3P95Ms)

        val recorder = LiveLatencyRecorder(
            suite = "OpenSimLiveTest",
            testName = "capabilityPercentilesPass",
            budgets = budgets,
            outputDir = outDir,
            monotonicMs = { 1_000L },
            clockUtc = { "2026-12-20T00:00:00Z" },
        )
        recorder.recordCapabilityLatency(
            capability = "GetTexture",
            elapsedMs = 400L,
            samplesMs = listOf(20L, 40L, 60L, 80L, 180L),
            budgetMs = budgets.getTextureMs,
            p50BudgetMs = budgets.getTextureP50Ms,
            p95BudgetMs = budgets.getTextureP95Ms,
        )
        recorder.recordCapabilityLatency(
            capability = "GetMesh2",
            elapsedMs = 450L,
            samplesMs = listOf(30L, 50L, 70L, 90L, 220L),
            budgetMs = budgets.getMesh2Ms,
            p50BudgetMs = budgets.getMesh2P50Ms,
            p95BudgetMs = budgets.getMesh2P95Ms,
        )
        recorder.recordCapabilityLatency(
            capability = "EventQueueGet",
            elapsedMs = 500L,
            samplesMs = listOf(40L, 60L, 90L, 120L, 350L),
            budgetMs = budgets.eventQueueDeliveryMs,
            p50BudgetMs = budgets.eventQueueGetP50Ms,
            p95BudgetMs = budgets.eventQueueGetP95Ms,
        )
        recorder.recordCapabilityLatency(
            capability = "AIS3",
            elapsedMs = 200L,
            samplesMs = listOf(15L, 25L, 35L, 45L, 110L),
            budgetMs = budgets.aisOutfitMs,
            p50BudgetMs = budgets.ais3P50Ms,
            p95BudgetMs = budgets.ais3P95Ms,
        )

        val report = recorder.finishAndEnforce()
        assertEquals("PASS", report.status)
        assertTrue(report.budgetViolations.isEmpty())
        val byName = report.operations.associateBy { it.name }
        assertEquals(60L, byName.getValue("get_texture").p50Ms)
        assertEquals(180L, byName.getValue("get_texture").p95Ms)
        assertEquals(70L, byName.getValue("get_mesh2").p50Ms)
        assertEquals(220L, byName.getValue("get_mesh2").p95Ms)
        assertEquals(90L, byName.getValue("event_queue_get").p50Ms)
        assertEquals(350L, byName.getValue("event_queue_get").p95Ms)
        assertEquals(35L, byName.getValue("ais3_cof").p50Ms)
        assertEquals(110L, byName.getValue("ais3_cof").p95Ms)
    }

    @Test
    fun capabilityP95BreachThrowsInStrictMode() {
        val outDir = tempFolder.newFolder("cap-p95-breach")
        val budgets = LiveLatencyBudgets.fromEnv(
            mapOf(
                "OPENSIM_BUDGET_MODE" to "strict",
                "OPENSIM_BUDGET_GET_TEXTURE_P50_MS" to "100",
                "OPENSIM_BUDGET_GET_TEXTURE_P95_MS" to "150",
            ),
        )
        val recorder = LiveLatencyRecorder(
            suite = "OpenSimLiveTest",
            testName = "capabilityP95Breach",
            budgets = budgets,
            outputDir = outDir,
            monotonicMs = { 2_000L },
            clockUtc = { "2026-12-20T00:00:00Z" },
        )
        recorder.recordCapabilityLatency(
            capability = "GetTexture",
            elapsedMs = 300L,
            samplesMs = listOf(20L, 30L, 40L, 50L, 260L),
            budgetMs = budgets.getTextureMs,
            p50BudgetMs = budgets.getTextureP50Ms,
            p95BudgetMs = budgets.getTextureP95Ms,
        )

        val err = try {
            val _ = recorder.finishAndEnforce()
            null
        } catch (e: AssertionError) {
            e
        }
        assertNotNull("Expected GetTexture P95 breach to fail in strict mode", err)
        assertTrue(err!!.message.orEmpty().contains("get_texture"))
        assertTrue(err.message.orEmpty().contains("P95 was 260ms"))
    }

    @Test
    fun liveLatencyRecorderWritesStructuredJsonAndEnforcesWarnVsStrictBudgets() {
        val outDir = tempFolder.newFolder("live-latency")
        var fakeClock = 1_000L

        val warnBudgets = LiveLatencyBudgets.fromEnv(
            mapOf(
                "OPENSIM_BUDGET_MODE" to "warn",
                "OPENSIM_BUDGET_LOGIN_MS" to "100",
                "OPENSIM_BUDGET_PING_RTT_MS" to "50",
                "OPENSIM_BUDGET_PACKET_LOSS_RATIO" to "0.02",
                "OPENSIM_BUDGET_MIN_ASSET_COMPLETION_RATIO" to "0.95",
            ),
        )
        val warnRecorder = LiveLatencyRecorder(
            suite = "OpenSimLiveTest",
            testName = "warnSample",
            budgets = warnBudgets,
            outputDir = outDir,
            monotonicMs = { fakeClock },
            clockUtc = { "2026-12-18T12:00:00Z" },
        )
        fakeClock = 1_250L
        warnRecorder.recordOperation("login", elapsedMs = 150L, budgetMs = warnBudgets.loginMs, samplesMs = listOf(80L, 120L, 150L))
        warnRecorder.recordCircuitMetrics(lastPingRttMs = 75L, packetLossRatio = 0.04f)
        warnRecorder.recordAssetCompletion(requested = 10, decoded = 9, failed = 1)
        val warnReport = warnRecorder.finishAndEnforce()

        assertEquals("WARN", warnReport.status)
        assertEquals("warn", warnReport.enforcementMode)
        assertEquals(250L, warnReport.totalElapsedMs)
        assertEquals(75L, warnReport.lastPingRttMs)
        assertEquals(120L, warnReport.operations.single().p50Ms)
        assertEquals(150L, warnReport.operations.single().p95Ms)
        assertEquals(4, warnReport.budgetViolations.size)

        val writtenFile = outDir.resolve("OpenSimLiveTest-warnSample.json")
        assertTrue("Expected JSON report file to exist", writtenFile.isFile)
        val decoded = Json.decodeFromString<LiveLatencyReport>(writtenFile.readText(Charsets.UTF_8))
        assertEquals(warnReport, decoded)

        val strictBudgets = LiveLatencyBudgets.fromEnv(
            mapOf(
                "OPENSIM_STRICT_BUDGETS" to "1",
                "OPENSIM_BUDGET_CHAT_ECHO_MS" to "200",
            ),
        )
        val strictRecorder = LiveLatencyRecorder(
            suite = "OpenSimLiveSessionTest",
            testName = "strictSample",
            budgets = strictBudgets,
            outputDir = outDir,
            monotonicMs = { 2_000L },
            clockUtc = { "2026-12-18T12:01:00Z" },
        )
        strictRecorder.recordOperation("chat_echo", elapsedMs = 450L, budgetMs = strictBudgets.chatEchoMs)
        strictRecorder.recordCircuitMetrics(lastPingRttMs = null, packetLossRatio = 0f)
        val failure = try {
            val _ = strictRecorder.finishAndEnforce()
            null
        } catch (e: AssertionError) {
            e
        }
        assertNotNull("Expected strict budget breach to throw AssertionError", failure)
        val message = failure!!.message.orEmpty()
        assertTrue("Expected measured value in assertion message: $message", message.contains("450ms"))
        assertTrue("Expected threshold in assertion message: $message", message.contains("<=200ms") || message.contains("<= 200ms"))

        val strictFile = outDir.resolve("OpenSimLiveSessionTest-strictSample.json")
        assertTrue("Expected strict failure JSON report to be written", strictFile.isFile)
        val strictDecoded = Json.decodeFromString<LiveLatencyReport>(strictFile.readText(Charsets.UTF_8))
        assertEquals("FAIL", strictDecoded.status)
        assertNull("Unknown ping RTT must stay null", strictDecoded.lastPingRttMs)
    }
}
