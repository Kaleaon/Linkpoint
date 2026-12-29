package app.linkpoint.core.mock

import app.linkpoint.core.net.Msg
import kotlin.math.ceil
import kotlin.random.Random

/**
 * Two-state Gilbert-Elliott Markov burst packet-loss model.
 *
 * The channel transitions between a `GOOD` state (low drop rate [goodDropProb]) and a `BAD` burst
 * state (elevated drop rate [badDropProb]) with transition probabilities [goodToBadProb] and
 * [badToGoodProb].
 */
data class GilbertElliottModel(
    val goodToBadProb: Double,
    val badToGoodProb: Double,
    val goodDropProb: Double,
    val badDropProb: Double,
) {
    init {
        require(goodToBadProb in 0.0..1.0) { "goodToBadProb must be in 0.0..1.0, was $goodToBadProb" }
        require(badToGoodProb in 0.0..1.0) { "badToGoodProb must be in 0.0..1.0, was $badToGoodProb" }
        require(goodDropProb in 0.0..1.0) { "goodDropProb must be in 0.0..1.0, was $goodDropProb" }
        require(badDropProb in 0.0..1.0) { "badDropProb must be in 0.0..1.0, was $badDropProb" }
    }

    companion object {
        val LOSSLESS: GilbertElliottModel = GilbertElliottModel(
            goodToBadProb = 0.0,
            badToGoodProb = 1.0,
            goodDropProb = 0.0,
            badDropProb = 0.0,
        )
    }
}

/**
 * Deterministic seeded mobile network fault profile for [MockGrid].
 *
 * Models one-way UDP/HTTP latency, bounded RTT jitter, asymmetric uplink/downlink Gilbert-Elliott
 * burst packet loss, server-to-client packet drops, and configurable bandwidth throttling without
 * requiring external kernel emulators (`tc netem`) or Docker sidecars.
 */
data class MockNetworkFaultProfile(
    val name: String,
    val seed: Long,
    /** Base one-way UDP propagation delay (ms). */
    val baseUdpDelayMs: Long,
    /** Maximum symmetric jitter (+/- ms) added deterministically around [baseUdpDelayMs]. */
    val udpJitterMs: Long,
    /** Base HTTP capability response delay (ms). */
    val baseHttpDelayMs: Long,
    /** Maximum symmetric jitter (+/- ms) added deterministically around [baseHttpDelayMs]. */
    val httpJitterMs: Long,
    /** Client-to-server (inbound) UDP burst-loss model. */
    val uplinkLoss: GilbertElliottModel,
    /** Server-to-client (outbound) UDP burst-loss model. */
    val downlinkLoss: GilbertElliottModel,
    /** Bandwidth ceiling in bytes/sec (0 = unlimited). */
    val bandwidthBytesPerSec: Long = 0L,
    /**
     * Optional set of outbound server-to-client UDP message IDs exempt from random downlink drops
     * (useful when testing against a stateless mock server that does not retransmit one-shot
     * session handshake packets).
     */
    val exemptDownlinkMessageIds: Set<Int> = DEFAULT_EXEMPT_DOWNLINK_MESSAGES,
) {
    init {
        require(baseUdpDelayMs >= 0L) { "baseUdpDelayMs must be >= 0" }
        require(udpJitterMs >= 0L) { "udpJitterMs must be >= 0" }
        require(baseHttpDelayMs >= 0L) { "baseHttpDelayMs must be >= 0" }
        require(httpJitterMs >= 0L) { "httpJitterMs must be >= 0" }
        require(bandwidthBytesPerSec >= 0L) { "bandwidthBytesPerSec must be >= 0" }
    }

    companion object {
        const val DEFAULT_WIFI_SEED: Long = 1001L
        const val DEFAULT_LTE_SEED: Long = 2002L
        const val DEFAULT_CONGESTED_5G_SEED: Long = 3003L

        /**
         * One-shot handshake/logout packets that [MockGrid] sends without a server-side
         * retransmission queue; exempting them by default lets mobile fault tests verify real
         * downlink drops on `PacketAck`, `CompletePingCheck`, `ChatFromSimulator`, `ObjectUpdate`,
         * and `LayerData` without stalling initial session setup.
         */
        val DEFAULT_EXEMPT_DOWNLINK_MESSAGES: Set<Int> = setOf(
            Msg.AgentMovementComplete,
            Msg.RegionHandshake,
            Msg.LogoutReply,
        )

        /** Typical residential/office Wi-Fi: low latency, mild jitter, rare short bursts, ~20 Mbps. */
        fun wifi(
            seed: Long = DEFAULT_WIFI_SEED,
            exemptDownlinkMessageIds: Set<Int> = DEFAULT_EXEMPT_DOWNLINK_MESSAGES,
        ): MockNetworkFaultProfile = MockNetworkFaultProfile(
            name = "wifi",
            seed = seed,
            baseUdpDelayMs = 10L,
            udpJitterMs = 6L,
            baseHttpDelayMs = 15L,
            httpJitterMs = 8L,
            uplinkLoss = GilbertElliottModel(
                goodToBadProb = 0.015,
                badToGoodProb = 0.65,
                goodDropProb = 0.002,
                badDropProb = 0.25,
            ),
            downlinkLoss = GilbertElliottModel(
                goodToBadProb = 0.015,
                badToGoodProb = 0.65,
                goodDropProb = 0.002,
                badDropProb = 0.20,
            ),
            bandwidthBytesPerSec = 2_500_000L,
            exemptDownlinkMessageIds = exemptDownlinkMessageIds,
        )

        /** Mobile 4G LTE: moderate latency and jitter, periodic Gilbert-Elliott bursts, ~4 Mbps. */
        fun lte(
            seed: Long = DEFAULT_LTE_SEED,
            exemptDownlinkMessageIds: Set<Int> = DEFAULT_EXEMPT_DOWNLINK_MESSAGES,
        ): MockNetworkFaultProfile = MockNetworkFaultProfile(
            name = "lte",
            seed = seed,
            baseUdpDelayMs = 28L,
            udpJitterMs = 16L,
            baseHttpDelayMs = 40L,
            httpJitterMs = 18L,
            uplinkLoss = GilbertElliottModel(
                goodToBadProb = 0.04,
                badToGoodProb = 0.40,
                goodDropProb = 0.005,
                badDropProb = 0.45,
            ),
            downlinkLoss = GilbertElliottModel(
                goodToBadProb = 0.035,
                badToGoodProb = 0.45,
                goodDropProb = 0.005,
                badDropProb = 0.35,
            ),
            bandwidthBytesPerSec = 500_000L,
            exemptDownlinkMessageIds = exemptDownlinkMessageIds,
        )

        /** Congested urban 5G cell: elevated jitter, deeper burst loss, throttled ~1 Mbps downlink. */
        fun congested5G(
            seed: Long = DEFAULT_CONGESTED_5G_SEED,
            exemptDownlinkMessageIds: Set<Int> = DEFAULT_EXEMPT_DOWNLINK_MESSAGES,
        ): MockNetworkFaultProfile = MockNetworkFaultProfile(
            name = "congested-5g",
            seed = seed,
            baseUdpDelayMs = 45L,
            udpJitterMs = 35L,
            baseHttpDelayMs = 60L,
            httpJitterMs = 30L,
            uplinkLoss = GilbertElliottModel(
                goodToBadProb = 0.08,
                badToGoodProb = 0.32,
                goodDropProb = 0.01,
                badDropProb = 0.60,
            ),
            downlinkLoss = GilbertElliottModel(
                goodToBadProb = 0.07,
                badToGoodProb = 0.35,
                goodDropProb = 0.01,
                badDropProb = 0.50,
            ),
            bandwidthBytesPerSec = 128_000L,
            exemptDownlinkMessageIds = exemptDownlinkMessageIds,
        )
    }
}

/** Result of evaluating a single packet or HTTP response against [DeterministicFaultEngine]. */
data class FaultDecision(
    val drop: Boolean,
    val delayMs: Long,
    val inBurstState: Boolean,
)

/**
 * Thread-safe, deterministic fault engine backed by a seeded [Random] instance.
 *
 * Given the same [MockNetworkFaultProfile] (including [MockNetworkFaultProfile.seed]) and the same
 * sequence of calls, this engine produces bit-for-bit identical drop, jitter, burst-state, and
 * bandwidth-throttling decisions across all JVM runs and CI runners.
 */
class DeterministicFaultEngine(
    val profile: MockNetworkFaultProfile,
) {
    private val uplinkLock = Any()
    private val downlinkLock = Any()
    private val httpLock = Any()
    private var uplinkRng: Random = Random(deriveStreamSeed(profile.seed, UPLINK_STREAM_SALT))
    private var downlinkRng: Random = Random(deriveStreamSeed(profile.seed, DOWNLINK_STREAM_SALT))
    private var httpRng: Random = Random(deriveStreamSeed(profile.seed, HTTP_STREAM_SALT))
    private var uplinkInBadState: Boolean = false
    private var downlinkInBadState: Boolean = false

    fun reset() {
        synchronized(uplinkLock) {
            uplinkRng = Random(deriveStreamSeed(profile.seed, UPLINK_STREAM_SALT))
            uplinkInBadState = false
        }
        synchronized(downlinkLock) {
            downlinkRng = Random(deriveStreamSeed(profile.seed, DOWNLINK_STREAM_SALT))
            downlinkInBadState = false
        }
        synchronized(httpLock) {
            httpRng = Random(deriveStreamSeed(profile.seed, HTTP_STREAM_SALT))
        }
    }

    /** Evaluates an inbound client-to-server UDP packet of [packetBytes] bytes. */
    fun nextUplinkDecision(packetBytes: Int): FaultDecision = synchronized(uplinkLock) {
        val (inBad, dropped) = stepGilbertElliott(uplinkRng, profile.uplinkLoss, uplinkInBadState)
        uplinkInBadState = inBad
        val delayMs = sampleDelayMs(uplinkRng, profile.baseUdpDelayMs, profile.udpJitterMs, packetBytes)
        FaultDecision(drop = dropped, delayMs = delayMs, inBurstState = inBad)
    }

    /** Evaluates an outbound server-to-client UDP packet of [packetBytes] bytes. */
    fun nextDownlinkDecision(packetBytes: Int, messageId: Int? = null): FaultDecision = synchronized(downlinkLock) {
        val (inBad, rawDrop) = stepGilbertElliott(downlinkRng, profile.downlinkLoss, downlinkInBadState)
        downlinkInBadState = inBad
        val dropped = rawDrop && (messageId == null || messageId !in profile.exemptDownlinkMessageIds)
        val delayMs = sampleDelayMs(downlinkRng, profile.baseUdpDelayMs, profile.udpJitterMs, packetBytes)
        FaultDecision(drop = dropped, delayMs = delayMs, inBurstState = inBad)
    }

    /** Evaluates an HTTP capability response of [responseBytes] bytes (jitter + bandwidth throttling). */
    fun nextHttpDecision(responseBytes: Int): FaultDecision = synchronized(httpLock) {
        val delayMs = sampleDelayMs(httpRng, profile.baseHttpDelayMs, profile.httpJitterMs, responseBytes)
        FaultDecision(drop = false, delayMs = delayMs, inBurstState = false)
    }

    /** Computes deterministic serialization delay for [bytes] at [MockNetworkFaultProfile.bandwidthBytesPerSec]. */
    fun bandwidthDelayMs(bytes: Int): Long {
        val bps = profile.bandwidthBytesPerSec
        if (bps <= 0L || bytes <= 0) return 0L
        return ceil(bytes.toDouble() * 1000.0 / bps.toDouble()).toLong().coerceAtLeast(1L)
    }

    private fun stepGilbertElliott(rng: Random, model: GilbertElliottModel, currentlyBad: Boolean): Pair<Boolean, Boolean> {
        val nextBad = if (currentlyBad) {
            rng.nextDouble() >= model.badToGoodProb
        } else {
            rng.nextDouble() < model.goodToBadProb
        }
        val dropProb = if (nextBad) model.badDropProb else model.goodDropProb
        val dropped = rng.nextDouble() < dropProb
        return nextBad to dropped
    }

    private fun sampleDelayMs(rng: Random, baseMs: Long, jitterMs: Long, payloadBytes: Int): Long {
        val jitterOffset = if (jitterMs > 0L) {
            rng.nextLong(-jitterMs, jitterMs + 1L)
        } else {
            0L
        }
        val serializationMs = bandwidthDelayMs(payloadBytes)
        return (baseMs + jitterOffset + serializationMs).coerceAtLeast(0L)
    }

    private companion object {
        private const val UPLINK_STREAM_SALT: Long = -7046029254386353131L // 0x9E3779B97F4A7C15
        private const val DOWNLINK_STREAM_SALT: Long = -4265267296055464877L // 0xC4CEB9FE1A85EC53
        private const val HTTP_STREAM_SALT: Long = -7723592293110705685L // 0x94D049BB133111EB

        private fun deriveStreamSeed(seed: Long, salt: Long): Long {
            var z = seed + salt
            z = (z xor (z ushr 30)) * -4658895280553007687L
            z = (z xor (z ushr 27)) * -7723592293110705685L
            return z xor (z ushr 31)
        }
    }
}
