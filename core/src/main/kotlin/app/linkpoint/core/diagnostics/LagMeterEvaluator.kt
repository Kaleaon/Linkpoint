package app.linkpoint.core.diagnostics

import app.linkpoint.core.model.SimStatsFreshness
import app.linkpoint.core.model.SimTelemetry

/** Traffic-light severity for Client, Network, and Server lag indicators. */
enum class LagSeverity {
    NORMAL,
    WARNING,
    CRITICAL,
    UNKNOWN,
}

/** Per-subsystem simulator time bucket reported in `SimStats`. */
enum class ServerSubsystem {
    SCRIPTS,
    PHYSICS,
    AGENT,
    NET,
    IMAGE,
}

/** Structured root-cause code modeled on Firestorm `llfloaterlagmeter.cpp` and `floater_lagmeter.xml`. */
enum class LagCause {
    NONE,
    CLIENT_UNMEASURED,
    CLIENT_LOADING_ASSETS,
    CLIENT_HIGH_VRAM,
    CLIENT_LOW_FPS,
    TELEMETRY_NO_SAMPLE,
    TELEMETRY_STALE,
    NETWORK_NO_PING,
    NETWORK_PACKET_LOSS,
    NETWORK_HIGH_PING,
    SERVER_NO_DATA,
    SERVER_SCRIPTS,
    SERVER_PHYSICS,
    SERVER_AGENTS,
    SERVER_NET,
    SERVER_IMAGES,
    SERVER_GENERAL,
}

/** Evaluation result for a single lag domain (Client, Network, or Server). */
data class LagDomainStatus(
    val severity: LagSeverity,
    val cause: LagCause,
    val message: String,
    val dominantSubsystem: ServerSubsystem? = null,
)

/** Combined Client, Network, and Server lag assessment for the in-world Lag Meter HUD. */
data class LagMeterAssessment(
    val client: LagDomainStatus,
    val network: LagDomainStatus,
    val server: LagDomainStatus,
    val freshness: SimStatsFreshness,
    val overallSeverity: LagSeverity,
    val primaryCause: LagDomainStatus?,
)

/**
 * Pure-Kotlin lag classifier modeled on Firestorm Viewer's `LLFloaterLagMeter`
 * (`determineClient`, `determineNetwork`, `determineServer`), respecting Linkpoint's
 * C.17 telemetry freshness rule (stale or missing simulator samples never report [LagSeverity.NORMAL]).
 */
object LagMeterEvaluator {
    const val CLIENT_FPS_CRITICAL: Int = 10
    const val CLIENT_FPS_WARNING: Int = 20
    const val CLIENT_PENDING_TEXTURES_THRESHOLD: Int = 15
    const val CLIENT_PENDING_MESHES_THRESHOLD: Int = 10
    const val CLIENT_HIGH_VRAM_RATIO: Float = 0.90f

    const val NETWORK_PING_WARNING_MS: Long = 300L
    const val NETWORK_PING_CRITICAL_MS: Long = 600L
    const val NETWORK_LOSS_WARNING_PERCENT: Float = 3.0f
    const val NETWORK_LOSS_CRITICAL_PERCENT: Float = 5.0f

    const val SERVER_FPS_WARNING: Float = 35.0f
    const val SERVER_FPS_CRITICAL: Float = 20.0f
    const val SERVER_DILATION_WARNING: Float = 0.85f
    const val SERVER_DILATION_CRITICAL: Float = 0.65f
    const val SERVER_SUBSYSTEM_DOMINANT_MIN_MS: Float = 4.0f

    fun evaluate(
        clientFps: Int,
        simTelemetry: SimTelemetry,
        nowMs: Long,
        texturesPending: Int = 0,
        meshesPending: Int = 0,
        vramUsedMb: Int = 0,
        vramBudgetMb: Int = 0,
        circuitPingRttMs: Long? = null,
        circuitPacketLossRatio: Float? = null,
        regionName: String? = null,
    ): LagMeterAssessment {
        val freshness = simTelemetry.freshness(nowMs)
        val client = determineClient(
            clientFps = clientFps,
            texturesPending = texturesPending,
            meshesPending = meshesPending,
            vramUsedMb = vramUsedMb,
            vramBudgetMb = vramBudgetMb,
        )
        val network = determineNetwork(
            simTelemetry = simTelemetry,
            freshness = freshness,
            circuitPingRttMs = circuitPingRttMs,
            circuitPacketLossRatio = circuitPacketLossRatio,
        )
        val server = determineServer(
            simTelemetry = simTelemetry,
            freshness = freshness,
            regionName = regionName,
        )
        val domains = listOf(server, network, client)
        val overallSeverity = when {
            domains.any { it.severity == LagSeverity.CRITICAL } -> LagSeverity.CRITICAL
            domains.any { it.severity == LagSeverity.WARNING } -> LagSeverity.WARNING
            domains.all { it.severity == LagSeverity.NORMAL } -> LagSeverity.NORMAL
            else -> LagSeverity.UNKNOWN
        }
        val primaryCause = domains.firstOrNull { it.severity == LagSeverity.CRITICAL }
            ?: domains.firstOrNull { it.severity == LagSeverity.WARNING }
            ?: domains.firstOrNull { it.severity == LagSeverity.UNKNOWN && it.cause != LagCause.NONE }
        return LagMeterAssessment(
            client = client,
            network = network,
            server = server,
            freshness = freshness,
            overallSeverity = overallSeverity,
            primaryCause = primaryCause,
        )
    }

    fun determineClient(
        clientFps: Int,
        texturesPending: Int = 0,
        meshesPending: Int = 0,
        vramUsedMb: Int = 0,
        vramBudgetMb: Int = 0,
    ): LagDomainStatus {
        if (clientFps <= 0) {
            return LagDomainStatus(
                severity = LagSeverity.UNKNOWN,
                cause = LagCause.CLIENT_UNMEASURED,
                message = "Waiting for client frame rate sample.",
            )
        }
        val severity = when {
            clientFps < CLIENT_FPS_CRITICAL -> LagSeverity.CRITICAL
            clientFps < CLIENT_FPS_WARNING -> LagSeverity.WARNING
            else -> LagSeverity.NORMAL
        }
        if (severity == LagSeverity.NORMAL) {
            return LagDomainStatus(
                severity = LagSeverity.NORMAL,
                cause = LagCause.NONE,
                message = "Client frame rate is normal.",
            )
        }
        val highVram = vramBudgetMb > 0 && vramUsedMb >= (vramBudgetMb * CLIENT_HIGH_VRAM_RATIO)
        return when {
            texturesPending >= CLIENT_PENDING_TEXTURES_THRESHOLD || meshesPending >= CLIENT_PENDING_MESHES_THRESHOLD ->
                LagDomainStatus(
                    severity = severity,
                    cause = LagCause.CLIENT_LOADING_ASSETS,
                    message = "Client lag: loading textures and meshes; try waiting or reducing draw distance.",
                )

            highVram ->
                LagDomainStatus(
                    severity = severity,
                    cause = LagCause.CLIENT_HIGH_VRAM,
                    message = "Client lag: high graphics memory usage; lower graphics quality or avatar complexity.",
                )

            else ->
                LagDomainStatus(
                    severity = severity,
                    cause = LagCause.CLIENT_LOW_FPS,
                    message = "Client lag: low device frame rate; try reducing draw distance or shadows.",
                )
        }
    }

    fun determineNetwork(
        simTelemetry: SimTelemetry,
        freshness: SimStatsFreshness,
        circuitPingRttMs: Long? = null,
        circuitPacketLossRatio: Float? = null,
    ): LagDomainStatus {
        if (freshness != SimStatsFreshness.LIVE) {
            return staleOrMissingStatus(freshness)
        }
        val pingMs = simTelemetry.pingRttMs?.takeIf { it >= 0L }
            ?: circuitPingRttMs?.takeIf { it >= 0L }
        val lossRatio = circuitPacketLossRatio ?: simTelemetry.packetLossRatio
        val lossPercent = (lossRatio * 100f).coerceIn(0f, 100f)

        val lossSeverity = when {
            lossPercent >= NETWORK_LOSS_CRITICAL_PERCENT -> LagSeverity.CRITICAL
            lossPercent >= NETWORK_LOSS_WARNING_PERCENT -> LagSeverity.WARNING
            else -> LagSeverity.NORMAL
        }
        val pingSeverity = when {
            pingMs == null -> LagSeverity.UNKNOWN
            pingMs >= NETWORK_PING_CRITICAL_MS -> LagSeverity.CRITICAL
            pingMs >= NETWORK_PING_WARNING_MS -> LagSeverity.WARNING
            else -> LagSeverity.NORMAL
        }

        if (lossSeverity == LagSeverity.CRITICAL || (lossSeverity == LagSeverity.WARNING && pingSeverity != LagSeverity.CRITICAL)) {
            return LagDomainStatus(
                severity = lossSeverity,
                cause = LagCause.NETWORK_PACKET_LOSS,
                message = "Network lag: high packet loss; check your Wi-Fi or mobile connection.",
            )
        }
        if (pingSeverity == LagSeverity.CRITICAL || pingSeverity == LagSeverity.WARNING) {
            return LagDomainStatus(
                severity = pingSeverity,
                cause = LagCause.NETWORK_HIGH_PING,
                message = "Network lag: high ping latency to the region simulator.",
            )
        }
        if (pingMs == null) {
            return LagDomainStatus(
                severity = LagSeverity.UNKNOWN,
                cause = LagCause.NETWORK_NO_PING,
                message = "Waiting for network ping measurement.",
            )
        }
        return LagDomainStatus(
            severity = LagSeverity.NORMAL,
            cause = LagCause.NONE,
            message = "Network connection is normal.",
        )
    }

    fun determineServer(
        simTelemetry: SimTelemetry,
        freshness: SimStatsFreshness,
        regionName: String? = null,
    ): LagDomainStatus {
        if (freshness != SimStatsFreshness.LIVE) {
            return staleOrMissingStatus(freshness)
        }
        val simFps = simTelemetry.simFps
        val dilation = simTelemetry.timeDilation
        if (simFps == null && dilation == null) {
            return LagDomainStatus(
                severity = LagSeverity.UNKNOWN,
                cause = LagCause.SERVER_NO_DATA,
                message = "Waiting for simulator performance data.",
            )
        }
        val fpsSeverity = when {
            simFps == null -> LagSeverity.NORMAL
            simFps < SERVER_FPS_CRITICAL -> LagSeverity.CRITICAL
            simFps < SERVER_FPS_WARNING -> LagSeverity.WARNING
            else -> LagSeverity.NORMAL
        }
        val dilationSeverity = when {
            dilation == null -> LagSeverity.NORMAL
            dilation < SERVER_DILATION_CRITICAL -> LagSeverity.CRITICAL
            dilation < SERVER_DILATION_WARNING -> LagSeverity.WARNING
            else -> LagSeverity.NORMAL
        }
        val severity = when {
            fpsSeverity == LagSeverity.CRITICAL || dilationSeverity == LagSeverity.CRITICAL -> LagSeverity.CRITICAL
            fpsSeverity == LagSeverity.WARNING || dilationSeverity == LagSeverity.WARNING -> LagSeverity.WARNING
            else -> LagSeverity.NORMAL
        }
        if (severity == LagSeverity.NORMAL) {
            return LagDomainStatus(
                severity = LagSeverity.NORMAL,
                cause = LagCause.NONE,
                message = "Region simulator is running normally.",
            )
        }

        val regionSuffix = regionName?.takeIf { it.isNotBlank() }?.let { " in $it" } ?: ""
        val subsystemTimes = listOfNotNull(
            simTelemetry.scriptsTimeMs?.let { ServerSubsystem.SCRIPTS to it },
            simTelemetry.physicsTimeMs?.let { ServerSubsystem.PHYSICS to it },
            simTelemetry.agentTimeMs?.let { ServerSubsystem.AGENT to it },
            simTelemetry.netTimeMs?.let { ServerSubsystem.NET to it },
            simTelemetry.imageTimeMs?.let { ServerSubsystem.IMAGE to it },
        )
        val dominant = subsystemTimes
            .maxByOrNull { it.second }
            ?.takeIf { it.second >= SERVER_SUBSYSTEM_DOMINANT_MIN_MS }
            ?.first

        return when (dominant) {
            ServerSubsystem.SCRIPTS -> LagDomainStatus(
                severity = severity,
                cause = LagCause.SERVER_SCRIPTS,
                message = "Server lag: high script load$regionSuffix.",
                dominantSubsystem = ServerSubsystem.SCRIPTS,
            )

            ServerSubsystem.PHYSICS -> LagDomainStatus(
                severity = severity,
                cause = LagCause.SERVER_PHYSICS,
                message = "Server lag: high physics load$regionSuffix.",
                dominantSubsystem = ServerSubsystem.PHYSICS,
            )

            ServerSubsystem.AGENT -> LagDomainStatus(
                severity = severity,
                cause = LagCause.SERVER_AGENTS,
                message = "Server lag: many moving avatars$regionSuffix.",
                dominantSubsystem = ServerSubsystem.AGENT,
            )

            ServerSubsystem.NET -> LagDomainStatus(
                severity = severity,
                cause = LagCause.SERVER_NET,
                message = "Server lag: simulator network congestion$regionSuffix.",
                dominantSubsystem = ServerSubsystem.NET,
            )

            ServerSubsystem.IMAGE -> LagDomainStatus(
                severity = severity,
                cause = LagCause.SERVER_IMAGES,
                message = "Server lag: high simulator image load$regionSuffix.",
                dominantSubsystem = ServerSubsystem.IMAGE,
            )

            null -> LagDomainStatus(
                severity = severity,
                cause = LagCause.SERVER_GENERAL,
                message = "Server lag: low simulator frame rate$regionSuffix.",
            )
        }
    }

    private fun staleOrMissingStatus(freshness: SimStatsFreshness): LagDomainStatus = when (freshness) {
        SimStatsFreshness.STALE -> LagDomainStatus(
            severity = LagSeverity.UNKNOWN,
            cause = LagCause.TELEMETRY_STALE,
            message = "Simulator telemetry is stale; updates may be delayed.",
        )

        SimStatsFreshness.NO_SAMPLE,
        SimStatsFreshness.LIVE,
        -> LagDomainStatus(
            severity = LagSeverity.UNKNOWN,
            cause = LagCause.TELEMETRY_NO_SAMPLE,
            message = "Waiting for simulator telemetry.",
        )
    }
}
