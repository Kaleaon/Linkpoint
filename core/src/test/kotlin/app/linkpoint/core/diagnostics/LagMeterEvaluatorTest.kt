package app.linkpoint.core.diagnostics

import app.linkpoint.core.model.SimStatsFreshness
import app.linkpoint.core.model.SimTelemetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LagMeterEvaluatorTest {

    private fun healthyLiveTelemetry(nowMs: Long = 10_000L): SimTelemetry = SimTelemetry(
        simFps = 45.0f,
        timeDilation = 1.0f,
        physicsFps = 45.0f,
        pingRttMs = 68L,
        packetLossRatio = 0.002f,
        activeAgents = 10,
        activeScripts = 200,
        updatedAtMs = nowMs - 500L,
        frameTimeMs = 22.0f,
        netTimeMs = 1.2f,
        physicsTimeMs = 1.5f,
        scriptsTimeMs = 2.5f,
        agentTimeMs = 1.1f,
        imageTimeMs = 0.7f,
    )

    @Test
    fun `all healthy live metrics classify as NORMAL with no lag cause`() {
        val nowMs = 10_000L
        val assessment = LagMeterEvaluator.evaluate(
            clientFps = 58,
            simTelemetry = healthyLiveTelemetry(nowMs),
            nowMs = nowMs,
            regionName = "Bay City - Rollers",
        )
        assertEquals(SimStatsFreshness.LIVE, assessment.freshness)
        assertEquals(LagSeverity.NORMAL, assessment.client.severity)
        assertEquals(LagSeverity.NORMAL, assessment.network.severity)
        assertEquals(LagSeverity.NORMAL, assessment.server.severity)
        assertEquals(LagSeverity.NORMAL, assessment.overallSeverity)
        assertNull(assessment.primaryCause)
    }

    @Test
    fun `client lag classifies WARNING and CRITICAL with asset, VRAM, and FPS causes`() {
        val nowMs = 10_000L
        val loadingAssets = LagMeterEvaluator.evaluate(
            clientFps = 15,
            simTelemetry = healthyLiveTelemetry(nowMs),
            nowMs = nowMs,
            texturesPending = 24,
        )
        assertEquals(LagSeverity.WARNING, loadingAssets.client.severity)
        assertEquals(LagCause.CLIENT_LOADING_ASSETS, loadingAssets.client.cause)
        assertEquals(LagSeverity.WARNING, loadingAssets.overallSeverity)

        val highVram = LagMeterEvaluator.evaluate(
            clientFps = 8,
            simTelemetry = healthyLiveTelemetry(nowMs),
            nowMs = nowMs,
            vramUsedMb = 480,
            vramBudgetMb = 512,
        )
        assertEquals(LagSeverity.CRITICAL, highVram.client.severity)
        assertEquals(LagCause.CLIENT_HIGH_VRAM, highVram.client.cause)
        assertEquals(LagSeverity.CRITICAL, highVram.overallSeverity)

        val genericLowFps = LagMeterEvaluator.determineClient(clientFps = 14)
        assertEquals(LagSeverity.WARNING, genericLowFps.severity)
        assertEquals(LagCause.CLIENT_LOW_FPS, genericLowFps.cause)

        val unmeasured = LagMeterEvaluator.determineClient(clientFps = 0)
        assertEquals(LagSeverity.UNKNOWN, unmeasured.severity)
        assertEquals(LagCause.CLIENT_UNMEASURED, unmeasured.cause)
    }

    @Test
    fun `network lag classifies high ping and packet loss across WARNING and CRITICAL`() {
        val nowMs = 10_000L
        val highPing = LagMeterEvaluator.evaluate(
            clientFps = 60,
            simTelemetry = healthyLiveTelemetry(nowMs).copy(pingRttMs = 380L),
            nowMs = nowMs,
        )
        assertEquals(LagSeverity.WARNING, highPing.network.severity)
        assertEquals(LagCause.NETWORK_HIGH_PING, highPing.network.cause)

        val criticalPing = LagMeterEvaluator.evaluate(
            clientFps = 60,
            simTelemetry = healthyLiveTelemetry(nowMs).copy(pingRttMs = 720L),
            nowMs = nowMs,
        )
        assertEquals(LagSeverity.CRITICAL, criticalPing.network.severity)
        assertEquals(LagCause.NETWORK_HIGH_PING, criticalPing.network.cause)

        val warningLoss = LagMeterEvaluator.evaluate(
            clientFps = 60,
            simTelemetry = healthyLiveTelemetry(nowMs).copy(packetLossRatio = 0.035f),
            nowMs = nowMs,
        )
        assertEquals(LagSeverity.WARNING, warningLoss.network.severity)
        assertEquals(LagCause.NETWORK_PACKET_LOSS, warningLoss.network.cause)

        val criticalLoss = LagMeterEvaluator.evaluate(
            clientFps = 60,
            simTelemetry = healthyLiveTelemetry(nowMs).copy(packetLossRatio = 0.06f),
            nowMs = nowMs,
        )
        assertEquals(LagSeverity.CRITICAL, criticalLoss.network.severity)
        assertEquals(LagCause.NETWORK_PACKET_LOSS, criticalLoss.network.cause)
    }

    @Test
    fun `server lag attributes dominant per-subsystem server time`() {
        val nowMs = 10_000L
        val scriptLag = LagMeterEvaluator.evaluate(
            clientFps = 58,
            simTelemetry = healthyLiveTelemetry(nowMs).copy(
                simFps = 34.2f,
                timeDilation = 0.84f,
                scriptsTimeMs = 16.4f,
                physicsTimeMs = 2.1f,
                agentTimeMs = 1.8f,
                netTimeMs = 1.4f,
                imageTimeMs = 0.9f,
            ),
            nowMs = nowMs,
            regionName = "Bay City - Rollers",
        )
        assertEquals(LagSeverity.NORMAL, scriptLag.client.severity)
        assertEquals(LagSeverity.NORMAL, scriptLag.network.severity)
        assertEquals(LagSeverity.WARNING, scriptLag.server.severity)
        assertEquals(LagCause.SERVER_SCRIPTS, scriptLag.server.cause)
        assertEquals(ServerSubsystem.SCRIPTS, scriptLag.server.dominantSubsystem)
        assertTrue(scriptLag.server.message.contains("Bay City - Rollers"))
        assertEquals(LagSeverity.WARNING, scriptLag.overallSeverity)

        val physicsLag = LagMeterEvaluator.determineServer(
            simTelemetry = healthyLiveTelemetry(nowMs).copy(
                simFps = 18.0f,
                timeDilation = 0.60f,
                physicsTimeMs = 19.2f,
                scriptsTimeMs = 3.0f,
            ),
            freshness = SimStatsFreshness.LIVE,
        )
        assertEquals(LagSeverity.CRITICAL, physicsLag.severity)
        assertEquals(LagCause.SERVER_PHYSICS, physicsLag.cause)
        assertEquals(ServerSubsystem.PHYSICS, physicsLag.dominantSubsystem)

        val agentLag = LagMeterEvaluator.determineServer(
            simTelemetry = healthyLiveTelemetry(nowMs).copy(simFps = 28.0f, agentTimeMs = 12.0f),
            freshness = SimStatsFreshness.LIVE,
        )
        assertEquals(LagCause.SERVER_AGENTS, agentLag.cause)
        assertEquals(ServerSubsystem.AGENT, agentLag.dominantSubsystem)

        val netLag = LagMeterEvaluator.determineServer(
            simTelemetry = healthyLiveTelemetry(nowMs).copy(simFps = 28.0f, netTimeMs = 11.0f),
            freshness = SimStatsFreshness.LIVE,
        )
        assertEquals(LagCause.SERVER_NET, netLag.cause)
        assertEquals(ServerSubsystem.NET, netLag.dominantSubsystem)

        val imageLag = LagMeterEvaluator.determineServer(
            simTelemetry = healthyLiveTelemetry(nowMs).copy(simFps = 28.0f, imageTimeMs = 9.5f),
            freshness = SimStatsFreshness.LIVE,
        )
        assertEquals(LagCause.SERVER_IMAGES, imageLag.cause)
        assertEquals(ServerSubsystem.IMAGE, imageLag.dominantSubsystem)
    }

    @Test
    fun `stale or missing telemetry never classifies Network, Server, or overall as NORMAL`() {
        val nowMs = 20_000L
        val staleTelemetry = healthyLiveTelemetry(nowMs = 10_000L) // updatedAtMs = 9_500L -> > 2.5s old
        val staleAssessment = LagMeterEvaluator.evaluate(
            clientFps = 60,
            simTelemetry = staleTelemetry,
            nowMs = nowMs,
        )
        assertEquals(SimStatsFreshness.STALE, staleAssessment.freshness)
        assertEquals(LagSeverity.NORMAL, staleAssessment.client.severity)
        assertEquals(LagSeverity.UNKNOWN, staleAssessment.network.severity)
        assertEquals(LagCause.TELEMETRY_STALE, staleAssessment.network.cause)
        assertEquals(LagSeverity.UNKNOWN, staleAssessment.server.severity)
        assertEquals(LagCause.TELEMETRY_STALE, staleAssessment.server.cause)
        assertEquals(LagSeverity.UNKNOWN, staleAssessment.overallSeverity)

        val noSampleAssessment = LagMeterEvaluator.evaluate(
            clientFps = 60,
            simTelemetry = SimTelemetry(),
            nowMs = nowMs,
        )
        assertEquals(SimStatsFreshness.NO_SAMPLE, noSampleAssessment.freshness)
        assertEquals(LagSeverity.UNKNOWN, noSampleAssessment.network.severity)
        assertEquals(LagCause.TELEMETRY_NO_SAMPLE, noSampleAssessment.network.cause)
        assertEquals(LagSeverity.UNKNOWN, noSampleAssessment.server.severity)
        assertEquals(LagCause.TELEMETRY_NO_SAMPLE, noSampleAssessment.server.cause)
        assertEquals(LagSeverity.UNKNOWN, noSampleAssessment.overallSeverity)
    }
}
