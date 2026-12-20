package app.linkpoint.core.net

import app.linkpoint.core.diagnostics.NetworkTelemetry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** A raw received message, before it is decoded into an [Incoming]. */
class Received(val id: Int, val body: ByteArray)

/**
 * One UDP circuit to a simulator: sequence numbers, reliable delivery (acks and resends), ping
 * replies and duplicate suppression. Decoding of the messages themselves is left to the caller.
 */
class Circuit @JvmOverloads constructor(
    private val scope: CoroutineScope,
    val remote: InetSocketAddress,
    private val resendIntervalMs: Long = 1_000,
    private val maxResends: Int = 5,
    private val ackIntervalMs: Long = 200,
    private val monotonicClock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val pingSilenceMs: Long = -1L,
    private val pingIntervalMs: Long = 5_000,
    private val pingTimeoutMs: Long = pingIntervalMs,
    private val maxUnansweredPings: Int = 3,
    maxMissedPings: Int = maxUnansweredPings,
    endpointPolicy: EndpointPolicy = EndpointPolicy.PUBLIC_ONLY,
    /**
     * Dispatcher for the maintenance loop only; send/receive stay on [Dispatchers.IO] because
     * they block on the UDP socket. Tests inject a test dispatcher so maintenance deadlines
     * run on virtual time against a fake [monotonicClock] instead of wall-clock sleeps.
     */
    private val maintenanceDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val defaultPingSilenceMs: Long = if (pingSilenceMs >= 0L) pingSilenceMs else pingIntervalMs * 2L

    @Volatile private var effectivePingSilenceMs: Long = defaultPingSilenceMs
    private val effectiveMaxMissedPings: Int = maxMissedPings

    init {
        val addr = remote.address
            ?: throw EndpointBlockedException("Unresolved UDP circuit address: ${remote.hostString}")
        endpointPolicy.validateAddress(addr, remote.hostString)
    }

    private val socketLock = Any()
    private val pingLock = Any()

    @Volatile private var socket = DatagramSocket()
    private val sequence = AtomicInteger(0)
    private val pingId = AtomicInteger(0)
    private val packetsSentCount = AtomicLong(0L)
    private val packetsReceivedCount = AtomicLong(0L)
    private val packetsResentCount = AtomicLong(0L)
    private val packetsLostCount = AtomicLong(0L)
    private val bytesSentCount = AtomicLong(0L)
    private val bytesReceivedCount = AtomicLong(0L)

    /** Fixed-size circular bucket ring buffer (zero per-packet allocations) for sliding-window kbps & loss. */
    private val telemetryLock = Any()
    private var firstTelemetryAtMs: Long = Long.MIN_VALUE
    private val bucketEpochSec = LongArray(TELEMETRY_WINDOW_BUCKETS) { Long.MIN_VALUE }
    private val bucketBytesIn = LongArray(TELEMETRY_WINDOW_BUCKETS)
    private val bucketBytesOut = LongArray(TELEMETRY_WINDOW_BUCKETS)
    private val bucketPacketsSent = LongArray(TELEMETRY_WINDOW_BUCKETS)
    private val bucketPacketsResent = LongArray(TELEMETRY_WINDOW_BUCKETS)
    private val bucketPacketsLost = LongArray(TELEMETRY_WINDOW_BUCKETS)

    /** Total reliable packets resent due to missing acknowledgements. */
    val packetsResent: Long get() = packetsResentCount.get()

    /** Total reliable packets dropped after exhausting [maxResends]. */
    val packetsLost: Long get() = packetsLostCount.get()

    /** Total UDP payload bytes transmitted on this circuit. */
    val bytesSent: Long get() = bytesSentCount.get()

    /** Total UDP payload bytes received from the remote simulator on this circuit. */
    val bytesReceived: Long get() = bytesReceivedCount.get()

    /** Estimated packet loss ratio in `[0f, 1f]` computed from resent and dropped reliable packets. */
    val packetLossRatio: Float
        get() {
            val sent = packetsSentCount.get()
            if (sent <= 0L) return 0f
            val dropped = packetsResentCount.get() + packetsLostCount.get()
            return (dropped.toFloat() / sent.toFloat()).coerceIn(0f, 1f)
        }

    private fun recordWindowSample(
        nowMs: Long,
        bytesIn: Long = 0L,
        bytesOut: Long = 0L,
        sent: Long = 0L,
        resent: Long = 0L,
        lost: Long = 0L,
    ) {
        val sec = Math.floorDiv(nowMs, TELEMETRY_BUCKET_MS)
        val idx = Math.floorMod(sec, TELEMETRY_WINDOW_BUCKETS)
        synchronized(telemetryLock) {
            if (firstTelemetryAtMs == Long.MIN_VALUE || nowMs < firstTelemetryAtMs) {
                firstTelemetryAtMs = nowMs
            }
            if (bucketEpochSec[idx] != sec) {
                bucketEpochSec[idx] = sec
                bucketBytesIn[idx] = 0L
                bucketBytesOut[idx] = 0L
                bucketPacketsSent[idx] = 0L
                bucketPacketsResent[idx] = 0L
                bucketPacketsLost[idx] = 0L
            }
            if (bytesIn > 0L) bucketBytesIn[idx] += bytesIn
            if (bytesOut > 0L) bucketBytesOut[idx] += bytesOut
            if (sent > 0L) bucketPacketsSent[idx] += sent
            if (resent > 0L) bucketPacketsResent[idx] += resent
            if (lost > 0L) bucketPacketsLost[idx] += lost
        }
    }

    /**
     * Compute an immutable [NetworkTelemetry] snapshot combining lifetime counters with
     * sliding-window UDP kbps and packet loss rates. Derived ratios are computed only here.
     */
    fun telemetrySnapshot(nowMs: Long = monotonicClock()): NetworkTelemetry {
        val currentSec = Math.floorDiv(nowMs, TELEMETRY_BUCKET_MS)
        var winBytesIn = 0L
        var winBytesOut = 0L
        var winSent = 0L
        var winResent = 0L
        var winLost = 0L
        val windowDurationSec: Float
        synchronized(telemetryLock) {
            for (i in 0 until TELEMETRY_WINDOW_BUCKETS) {
                val epoch = bucketEpochSec[i]
                if (epoch != Long.MIN_VALUE) {
                    val age = currentSec - epoch
                    if (age in 0L until TELEMETRY_WINDOW_BUCKETS.toLong()) {
                        winBytesIn += bucketBytesIn[i]
                        winBytesOut += bucketBytesOut[i]
                        winSent += bucketPacketsSent[i]
                        winResent += bucketPacketsResent[i]
                        winLost += bucketPacketsLost[i]
                    }
                }
            }
            windowDurationSec = if (firstTelemetryAtMs == Long.MIN_VALUE) {
                0f
            } else {
                val elapsedMs = (nowMs - firstTelemetryAtMs)
                    .coerceAtLeast(TELEMETRY_BUCKET_MS)
                    .coerceAtMost(TELEMETRY_WINDOW_BUCKETS.toLong() * TELEMETRY_BUCKET_MS)
                elapsedMs / 1_000f
            }
        }
        val inKbps = if (windowDurationSec > 0f) {
            ((winBytesIn * 8.0) / 1_000.0 / windowDurationSec.toDouble()).toFloat()
        } else {
            0f
        }
        val outKbps = if (windowDurationSec > 0f) {
            ((winBytesOut * 8.0) / 1_000.0 / windowDurationSec.toDouble()).toFloat()
        } else {
            0f
        }
        val windowLoss = if (winSent > 0L) {
            ((winResent + winLost).toFloat() / winSent.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        val sentTotal = packetsSentCount.get()
        val resentTotal = packetsResentCount.get()
        val lostTotal = packetsLostCount.get()
        val lifetimeLoss = if (sentTotal > 0L) {
            ((resentTotal + lostTotal).toFloat() / sentTotal.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        return NetworkTelemetry(
            udpInKbps = inKbps,
            udpOutKbps = outKbps,
            bytesIn = bytesReceivedCount.get(),
            bytesOut = bytesSentCount.get(),
            packetsSent = sentTotal,
            packetsReceived = packetsReceivedCount.get(),
            packetsResent = resentTotal,
            packetsLost = lostTotal,
            packetLossRatio = lifetimeLoss,
            windowPacketLossRatio = windowLoss,
            windowSeconds = windowDurationSec,
            pingRttMs = lastPingRttMs.takeIf { it >= 0L },
        )
    }
    private class Pending(var bytes: ByteArray, var sentAt: Long, var tries: Int, val id: Int)
    private val pending = ConcurrentHashMap<Int, Pending>()
    private val toAck = java.util.Collections.synchronizedList(ArrayList<Int>())
    private var ackDeadlineAt: Long = Long.MAX_VALUE
    private val seen = LinkedHashSet<Int>()
    private val sendQueue = Channel<ByteArray>(Channel.UNLIMITED)
    private val maintenanceWake = Channel<Unit>(Channel.CONFLATED)
    private val _maintenanceWakeCount = MutableStateFlow(0L)
    private val _maintenanceWakeRequestCount = MutableStateFlow(0L)
    private val _inboundPacketCount = MutableStateFlow(0L)
    private val jobs = CopyOnWriteArrayList<Job>()

    @Volatile private var closed = false
    internal val isClosed: Boolean get() = closed
    internal val isSocketClosed: Boolean get() = synchronized(socketLock) { socket.isClosed }
    internal val currentSocketTimeoutMs: Int get() = synchronized(socketLock) { socket.soTimeout }
    internal val maintenanceWakeCount: Long get() = _maintenanceWakeCount.value

    /** [maintenanceWakeCount] as a flow, so tests await the emission instead of polling it. */
    internal val maintenanceWakeCountFlow: StateFlow<Long> = _maintenanceWakeCount.asStateFlow()

    /** Maintenance wakeups requested via [wakeMaintenance], counted before the loop processes them. */
    internal val maintenanceWakeRequestCount: Long get() = _maintenanceWakeRequestCount.value
    internal val maintenanceWakeRequestCountFlow: StateFlow<Long> = _maintenanceWakeRequestCount.asStateFlow()

    /**
     * Accepted inbound datagrams fully processed by the receive loop (wake decision included).
     * Lets tests prove a burst that must not wake maintenance was actually processed, rather
     * than sleeping and hoping it was.
     */
    internal val inboundPacketCount: Long get() = _inboundPacketCount.value
    internal val inboundPacketCountFlow: StateFlow<Long> = _inboundPacketCount.asStateFlow()

    @Volatile var lastReceivedAt: Long = monotonicClock()
        private set

    @Volatile var lastPongAt: Long = 0L
        private set

    @Volatile var lastPingRttMs: Long = -1L
        private set

    @Volatile var unansweredPings: Int = 0
        private set
    internal val unansweredPingCount: Int get() = synchronized(pingLock) { unansweredPings }

    @Volatile var isTimedOut: Boolean = false
        private set
    private var pingSilenceAnchorAt: Long = lastReceivedAt
    private var lastPingId: Int = -1
    private var lastPingSentAt: Long = 0L
    private var awaitingPong: Boolean = false

    /**
     * When a datagram last arrived on the *current* socket (0 = none yet). [rebind] resets
     * this, and a datagram received on the pre-rebind socket never stamps it, so a handover
     * probe can tell "the simulator answered on the new socket" apart from a stale
     * pre-handover datagram that was only processed after the rebind. The stamp/reset pair
     * is serialized on [socketLock] against the socket swap, so the distinction is exact
     * rather than a wall-clock comparison against a baseline captured before the rebind.
     */
    @Volatile var lastReceivedOnCurrentSocketAt: Long = 0L
        private set

    private val _messages = MutableSharedFlow<Received>(extraBufferCapacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val messages: SharedFlow<Received> = _messages

    internal fun emitMessageForTest(received: Received): Boolean = _messages.tryEmit(received)

    /** Reliable messages that never got an ack after all resends (their message numbers). */
    private val _lost = MutableSharedFlow<Int>(extraBufferCapacity = 16)
    val lost: SharedFlow<Int> = _lost

    /** Emits when [maxUnansweredPings] consecutive StartPingCheck probes go unanswered. */
    private val _timedOut = MutableSharedFlow<Unit>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val timedOut: SharedFlow<Unit> = _timedOut

    /** Emits the consecutive unanswered ping count when keepalive pings time out. */
    private val _pingTimeout = MutableSharedFlow<Int>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val pingTimeout: SharedFlow<Int> = _pingTimeout

    val localPort: Int get() = socket.localPort

    fun start() {
        if (closed) return
        val now = monotonicClock()
        synchronized(pingLock) {
            pingSilenceAnchorAt = now
            lastPingSentAt = 0L
            awaitingPong = false
            unansweredPings = 0
            isTimedOut = false
        }
        jobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                close()
            }
        }
        if (closed) {
            jobs.forEach { it.cancel() }
            return
        }
        jobs += scope.launch(Dispatchers.IO) { sendLoop() }
        jobs += scope.launch(Dispatchers.IO) { receiveLoop() }
        jobs += scope.launch(maintenanceDispatcher) { maintenanceLoop() }
        if (closed) {
            jobs.forEach { it.cancel() }
        }
    }

    /**
     * Replaces the underlying [DatagramSocket] in place so a mobile network interface handover
     * (e.g. Wi-Fi to cellular) can resume UDP traffic without resetting [sequence], [pending],
     * [toAck], or [seen]. Unacknowledged reliable packets are queued for immediate retransmission
     * over the newly bound socket, and ping failure counters are reset so keepalive probing resumes.
     */
    fun rebind(): Boolean {
        if (closed) return false
        val old: DatagramSocket
        synchronized(socketLock) {
            if (closed) return false
            val fresh = DatagramSocket()
            old = socket
            socket = fresh
            lastReceivedOnCurrentSocketAt = 0L
        }
        val _ = runCatching { old.close() }
        val now = monotonicClock()
        synchronized(pingLock) {
            pingSilenceAnchorAt = now
            lastPingSentAt = 0L
            awaitingPong = false
            unansweredPings = 0
            isTimedOut = false
        }
        for ((_, p) in pending) {
            p.sentAt = now
            transmit(p.bytes)
        }
        wakeMaintenance()
        return true
    }

    fun send(msg: Outgoing) {
        if (closed) return
        val seq = sequence.incrementAndGet()
        val flags = if (msg.reliable) PacketFlags.RELIABLE else 0
        val bytes = if (msg.zeroCoded) {
            PacketCodec.encodeZeroCoded(seq, flags, msg.id, msg.body)
        } else {
            PacketCodec.encode(seq, flags, msg.id, msg.body)
        }
        val now = monotonicClock()
        if (msg.reliable) {
            pending[seq] = Pending(bytes, now, 0, msg.id)
            wakeMaintenance()
        }
        val _ = packetsSentCount.incrementAndGet()
        recordWindowSample(now, sent = 1L)
        transmit(bytes)
    }

    private fun transmit(bytes: ByteArray) {
        if (closed) return
        sendQueue.trySend(bytes)
    }

    private suspend fun sendLoop() {
        for (bytes in sendQueue) {
            if (closed) return
            val s = socket
            try {
                s.send(DatagramPacket(bytes, bytes.size, remote))
                val size = bytes.size.toLong()
                val _ = bytesSentCount.addAndGet(size)
                recordWindowSample(monotonicClock(), bytesOut = size)
            } catch (_: java.io.IOException) {
                if (!closed && socket !== s) {
                    val sentFallback = runCatching { socket.send(DatagramPacket(bytes, bytes.size, remote)) }.isSuccess
                    if (sentFallback) {
                        val size = bytes.size.toLong()
                        val _ = bytesSentCount.addAndGet(size)
                        recordWindowSample(monotonicClock(), bytesOut = size)
                    }
                }
                /* socket closed or network down; resend logic covers reliable messages */
            }
        }
    }

    private fun receiveLoop() {
        val buf = ByteArray(2048)
        while (scope.isActive && !closed) {
            val dp = DatagramPacket(buf, buf.size)
            val s = socket
            try {
                s.receive(dp)
            } catch (_: java.io.IOException) {
                if (closed || !scope.isActive) return else continue
            }
            // Only accept datagrams from the simulator this circuit talks to.
            if (dp.address != remote.address || dp.port != remote.port) continue
            val packet = try {
                PacketCodec.decode(buf, dp.length)
            } catch (_: IllegalArgumentException) {
                continue
            }
            val now = monotonicClock()
            val rxBytes = dp.length.toLong()
            val _ = bytesReceivedCount.addAndGet(rxBytes)
            val _ = packetsReceivedCount.incrementAndGet()
            recordWindowSample(now, bytesIn = rxBytes)
            lastReceivedAt = now
            // Only a datagram that arrived on the socket still current now proves the
            // post-rebind path works; one queued on the old socket must not stamp this.
            synchronized(socketLock) {
                if (socket === s) lastReceivedOnCurrentSocketAt = if (now == 0L) 1L else now
            }
            val pingRequestedWake = recordInboundPingActivity(packet, now)
            val handleRequestedWake = handle(packet, now)
            if (handleRequestedWake || pingRequestedWake) {
                wakeMaintenance()
            }
            _inboundPacketCount.update { it + 1L }
        }
    }

    private fun handle(p: Packet, now: Long): Boolean {
        for (a in p.acks) pending.remove(a)
        var shouldWake = false
        if (p.reliable) {
            synchronized(toAck) {
                if (toAck.isEmpty()) {
                    ackDeadlineAt = now + ackIntervalMs.coerceAtLeast(0L)
                    shouldWake = true
                }
                toAck.add(p.sequence)
            }
            // Duplicate suppression: a resent packet is acked again but delivered once.
            val fresh = synchronized(seen) {
                val added = seen.add(p.sequence)
                if (seen.size > 2048) seen.remove(seen.first())
                added
            }
            if (!fresh) return shouldWake
        }
        when (p.messageId) {
            Msg.PacketAck -> {
                val r = WireReader(p.body)
                try {
                    repeat(r.u8()) { pending.remove(r.u32().toInt()) }
                } catch (_: IllegalArgumentException) { /* truncated ack list */ }
            }

            Msg.StartPingCheck -> if (p.body.isNotEmpty()) send(Messages.completePingCheck(p.body[0].toInt() and 0xFF))

            Msg.CompletePingCheck -> Unit

            else -> _messages.tryEmit(Received(p.messageId, p.body))
        }
        return shouldWake
    }

    private fun recordInboundPingActivity(packet: Packet, now: Long): Boolean = synchronized(pingLock) {
        val shouldWake = isTimedOut ||
            (
                pingIntervalMs > 0L &&
                    unansweredPings > 0 &&
                    now + effectivePingSilenceMs < lastPingSentAt + pingTimeoutMs.coerceAtLeast(1L)
                )
        if (packet.messageId == Msg.CompletePingCheck && packet.body.isNotEmpty()) {
            val pingId = packet.body[0].toInt() and 0xFF
            lastPongAt = now
            if (awaitingPong && pingId == lastPingId) {
                lastPingRttMs = (now - lastPingSentAt).coerceAtLeast(0L)
            }
        }
        pingSilenceAnchorAt = now
        lastPingSentAt = 0L
        awaitingPong = false
        unansweredPings = 0
        isTimedOut = false
        shouldWake
    }

    internal val currentPingSilenceMs: Long get() = synchronized(pingLock) { effectivePingSilenceMs }

    /**
     * Dynamically adjusts the inactivity silence window before sending keepalive `StartPingCheck`
     * probes (pass `null` to restore [defaultPingSilenceMs]). When the silence window shortens
     * while idle (`unansweredPings == 0`), wakes the maintenance loop immediately so foreground
     * resume never waits for a long background deadline.
     */
    fun setPingSilenceMs(silenceMs: Long?) {
        val target = (silenceMs ?: defaultPingSilenceMs).coerceAtLeast(0L)
        val shouldWake = synchronized(pingLock) {
            val previous = effectivePingSilenceMs
            if (previous == target) return@synchronized false
            effectivePingSilenceMs = target
            pingIntervalMs > 0L && !isTimedOut && unansweredPings == 0 && target < previous
        }
        if (shouldWake) {
            wakeMaintenance()
        }
    }

    internal fun wakeMaintenance() {
        if (!closed) {
            _maintenanceWakeRequestCount.update { it + 1L }
            val _ = maintenanceWake.trySend(Unit)
        }
    }

    internal fun nextMaintenanceDeadlineAt(): Long {
        var next = Long.MAX_VALUE
        synchronized(toAck) {
            if (toAck.isNotEmpty() && ackDeadlineAt < next) {
                next = ackDeadlineAt
            }
        }
        val effectiveResendMs = resendIntervalMs.coerceAtLeast(1L)
        for (p in pending.values) {
            val resendAt = p.sentAt + effectiveResendMs
            if (resendAt < next) next = resendAt
        }
        if (pingIntervalMs > 0L) {
            synchronized(pingLock) {
                if (!isTimedOut) {
                    val pingAt = if (unansweredPings == 0) {
                        pingSilenceAnchorAt + effectivePingSilenceMs
                    } else {
                        lastPingSentAt + pingTimeoutMs.coerceAtLeast(1L)
                    }
                    if (pingAt < next) next = pingAt
                }
            }
        }
        return next
    }

    private suspend fun maintenanceLoop() {
        while (scope.isActive && !closed) {
            val now = monotonicClock()
            val deadline = nextMaintenanceDeadlineAt()
            if (deadline == Long.MAX_VALUE) {
                val result = maintenanceWake.receiveCatching()
                if (result.isClosed || closed || !scope.isActive) return
            } else {
                val waitMs = deadline - now
                if (waitMs > 0L) {
                    val _ = withTimeoutOrNull(waitMs) {
                        maintenanceWake.receiveCatching()
                    }
                    if (closed || !scope.isActive) return
                }
            }
            if (closed || !scope.isActive) return
            _maintenanceWakeCount.update { it + 1L }
            val tickNow = monotonicClock()
            flushAcksIfDue(tickNow)
            resend(tickNow)
            checkPing(tickNow)
        }
    }

    private fun checkPing(now: Long) {
        if (pingIntervalMs <= 0L || closed) return
        var pingToSendId = -1
        var timedOutCount = 0
        synchronized(pingLock) {
            if (isTimedOut) return
            if (unansweredPings == 0) {
                if (now - pingSilenceAnchorAt >= effectivePingSilenceMs) {
                    unansweredPings = 1
                    lastPingSentAt = now
                    awaitingPong = true
                    pingToSendId = pingId.incrementAndGet() and 0xFF
                    lastPingId = pingToSendId
                }
            } else if (now - lastPingSentAt >= pingTimeoutMs) {
                if (unansweredPings >= effectiveMaxMissedPings) {
                    isTimedOut = true
                    awaitingPong = false
                    timedOutCount = unansweredPings
                } else {
                    unansweredPings++
                    lastPingSentAt = now
                    awaitingPong = true
                    pingToSendId = pingId.incrementAndGet() and 0xFF
                    lastPingId = pingToSendId
                }
            }
        }
        if (pingToSendId >= 0) {
            val oldest = pending.keys.minOrNull() ?: 0
            send(Messages.startPingCheck(pingToSendId, oldest))
        } else if (timedOutCount > 0) {
            _timedOut.tryEmit(Unit)
            _pingTimeout.tryEmit(timedOutCount)
        }
    }

    private fun drainPendingAcks(): List<Int> = synchronized(toAck) {
        if (toAck.isEmpty()) return emptyList()
        val batch = ArrayList(toAck)
        toAck.clear()
        ackDeadlineAt = Long.MAX_VALUE
        batch
    }

    private fun flushAcksIfDue(now: Long) {
        val batch: List<Int> = synchronized(toAck) {
            if (toAck.isEmpty() || now < ackDeadlineAt) return
            val c = ArrayList(toAck)
            toAck.clear()
            ackDeadlineAt = Long.MAX_VALUE
            c
        }
        for (chunk in batch.chunked(255)) send(Messages.packetAck(chunk))
    }

    private fun flushAcksDirectlyLocked(targetSocket: DatagramSocket) {
        if (targetSocket.isClosed) return
        val batch = drainPendingAcks()
        if (batch.isEmpty()) return
        for (chunk in batch.chunked(255)) {
            val msg = Messages.packetAck(chunk)
            val seq = sequence.incrementAndGet()
            val flags = if (msg.reliable) PacketFlags.RELIABLE else 0
            val bytes = if (msg.zeroCoded) {
                PacketCodec.encodeZeroCoded(seq, flags, msg.id, msg.body)
            } else {
                PacketCodec.encode(seq, flags, msg.id, msg.body)
            }
            val now = monotonicClock()
            val _ = packetsSentCount.incrementAndGet()
            recordWindowSample(now, sent = 1L)
            try {
                targetSocket.send(DatagramPacket(bytes, bytes.size, remote))
                val size = bytes.size.toLong()
                val _ = bytesSentCount.addAndGet(size)
                recordWindowSample(now, bytesOut = size)
            } catch (_: Exception) {
                return
            }
        }
    }

    /**
     * Best-effort flush of buffered reliable-packet ACKs directly over the active UDP socket on
     * [Dispatchers.IO] so orderly shutdowns (such as `LogoutReply`) deliver their `PacketAck`
     * before socket closure without performing network I/O on the caller's thread.
     */
    suspend fun flushAcksNow() {
        if (closed) return
        withContext(Dispatchers.IO) {
            synchronized(socketLock) {
                if (!closed) flushAcksDirectlyLocked(socket)
            }
        }
    }

    private fun resend(now: Long) {
        val effectiveResendMs = resendIntervalMs.coerceAtLeast(1L)
        for ((seq, p) in pending) {
            if (now - p.sentAt < effectiveResendMs) continue
            if (p.tries >= maxResends) {
                pending.remove(seq)
                val _ = packetsLostCount.incrementAndGet()
                recordWindowSample(now, lost = 1L)
                _lost.tryEmit(p.id)
                continue
            }
            p.tries++
            p.sentAt = now
            val _ = packetsResentCount.incrementAndGet()
            recordWindowSample(now, resent = 1L)
            val resentBytes = p.bytes.copyOf().also { it[0] = (it[0].toInt() or PacketFlags.RESENT).toByte() }
            p.bytes = resentBytes
            transmit(resentBytes)
        }
    }

    fun close() {
        closed = true
        sendQueue.close()
        maintenanceWake.close()
        jobs.forEach { it.cancel() }
        synchronized(socketLock) {
            flushAcksDirectlyLocked(socket)
            val _ = runCatching { socket.close() }
        }
    }

    companion object {
        private const val TELEMETRY_WINDOW_BUCKETS: Int = 10
        private const val TELEMETRY_BUCKET_MS: Long = 1_000L

        @JvmOverloads
        fun to(
            scope: CoroutineScope,
            host: String,
            port: Int,
            endpointPolicy: EndpointPolicy = EndpointPolicy.PUBLIC_ONLY,
            monotonicClock: () -> Long = { System.nanoTime() / 1_000_000L },
        ): Circuit {
            val addr = endpointPolicy.resolveAndValidate(host).first()
            return Circuit(
                scope,
                InetSocketAddress(addr, port),
                monotonicClock = monotonicClock,
                endpointPolicy = endpointPolicy,
            )
        }
    }
}
