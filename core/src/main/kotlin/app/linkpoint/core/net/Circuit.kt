package app.linkpoint.core.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
) {
    private val effectivePingSilenceMs: Long = if (pingSilenceMs >= 0L) pingSilenceMs else pingIntervalMs * 2L
    private val effectiveMaxMissedPings: Int = maxMissedPings

    init {
        val addr = remote.address
            ?: throw EndpointBlockedException("Unresolved UDP circuit address: ${remote.hostString}")
        endpointPolicy.validateAddress(addr, remote.hostString)
    }

    private val socketLock = Any()
    private val pingLock = Any()

    @Volatile private var socket = DatagramSocket().apply { soTimeout = 500 }
    private val sequence = AtomicInteger(0)
    private val pingId = AtomicInteger(0)
    private val packetsSentCount = AtomicLong(0L)
    private val packetsResentCount = AtomicLong(0L)
    private val packetsLostCount = AtomicLong(0L)

    /** Estimated packet loss ratio in `[0f, 1f]` computed from resent and dropped reliable packets. */
    val packetLossRatio: Float
        get() {
            val sent = packetsSentCount.get()
            if (sent <= 0L) return 0f
            val dropped = packetsResentCount.get() + packetsLostCount.get()
            return (dropped.toFloat() / sent.toFloat()).coerceIn(0f, 1f)
        }
    private class Pending(var bytes: ByteArray, var sentAt: Long, var tries: Int, val id: Int)
    private val pending = ConcurrentHashMap<Int, Pending>()
    private val toAck = java.util.Collections.synchronizedList(ArrayList<Int>())
    private val seen = LinkedHashSet<Int>()
    private val sendQueue = Channel<ByteArray>(Channel.UNLIMITED)
    private val jobs = CopyOnWriteArrayList<Job>()

    @Volatile private var scopeCompletionHandle: DisposableHandle? = null

    @Volatile private var closed = false
    internal val isClosed: Boolean get() = closed
    internal val isSocketClosed: Boolean get() = synchronized(socketLock) { socket.isClosed }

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
        scopeCompletionHandle?.dispose()
        scopeCompletionHandle = scope.coroutineContext[Job]?.invokeOnCompletion {
            close()
        }
        if (closed) {
            scopeCompletionHandle?.dispose()
            scopeCompletionHandle = null
            return
        }
        jobs += scope.launch(Dispatchers.IO) { sendLoop() }
        jobs += scope.launch(Dispatchers.IO) { receiveLoop() }
        jobs += scope.launch(Dispatchers.IO) { maintenanceLoop() }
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
            val fresh = DatagramSocket().apply { soTimeout = 500 }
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
        if (msg.reliable) pending[seq] = Pending(bytes, monotonicClock(), 0, msg.id)
        packetsSentCount.incrementAndGet()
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
            } catch (_: java.io.IOException) {
                if (!closed && socket !== s) {
                    val _ = runCatching { socket.send(DatagramPacket(bytes, bytes.size, remote)) }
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
            } catch (_: java.net.SocketTimeoutException) {
                continue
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
            lastReceivedAt = now
            // Only a datagram that arrived on the socket still current now proves the
            // post-rebind path works; one queued on the old socket must not stamp this.
            synchronized(socketLock) {
                if (socket === s) lastReceivedOnCurrentSocketAt = if (now == 0L) 1L else now
            }
            handle(packet, now)
            synchronized(pingLock) {
                pingSilenceAnchorAt = now
                lastPingSentAt = 0L
                awaitingPong = false
                unansweredPings = 0
                isTimedOut = false
            }
        }
    }

    private fun handle(p: Packet, now: Long) {
        for (a in p.acks) pending.remove(a)
        if (p.reliable) {
            toAck.add(p.sequence)
            // Duplicate suppression: a resent packet is acked again but delivered once.
            val fresh = synchronized(seen) {
                val added = seen.add(p.sequence)
                if (seen.size > 2048) seen.remove(seen.first())
                added
            }
            if (!fresh) return
        }
        when (p.messageId) {
            Msg.PacketAck -> {
                val r = WireReader(p.body)
                try {
                    repeat(r.u8()) { pending.remove(r.u32().toInt()) }
                } catch (_: IllegalArgumentException) { /* truncated ack list */ }
            }

            Msg.StartPingCheck -> if (p.body.isNotEmpty()) send(Messages.completePingCheck(p.body[0].toInt() and 0xFF))

            Msg.CompletePingCheck -> if (p.body.isNotEmpty()) handleCompletePingCheck(p.body[0].toInt() and 0xFF, now)

            else -> _messages.tryEmit(Received(p.messageId, p.body))
        }
    }

    private fun handleCompletePingCheck(pingId: Int, now: Long) {
        synchronized(pingLock) {
            lastPongAt = now
            if (awaitingPong && pingId == lastPingId) {
                lastPingRttMs = (now - lastPingSentAt).coerceAtLeast(0L)
            }
            awaitingPong = false
            unansweredPings = 0
            isTimedOut = false
        }
    }

    private suspend fun maintenanceLoop() {
        var sinceResend = 0L
        while (scope.isActive && !closed) {
            delay(ackIntervalMs)
            flushAcks()
            sinceResend += ackIntervalMs
            if (sinceResend >= resendIntervalMs / 2) {
                sinceResend = 0
                resend()
            }
            checkPing(monotonicClock())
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
        batch
    }

    private fun flushAcks() {
        val batch = drainPendingAcks()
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
            packetsSentCount.incrementAndGet()
            try {
                targetSocket.send(DatagramPacket(bytes, bytes.size, remote))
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

    private fun resend() {
        val now = monotonicClock()
        for ((seq, p) in pending) {
            if (now - p.sentAt < resendIntervalMs) continue
            if (p.tries >= maxResends) {
                pending.remove(seq)
                packetsLostCount.incrementAndGet()
                _lost.tryEmit(p.id)
                continue
            }
            p.tries++
            p.sentAt = now
            packetsResentCount.incrementAndGet()
            val resentBytes = p.bytes.copyOf().also { it[0] = (it[0].toInt() or PacketFlags.RESENT).toByte() }
            p.bytes = resentBytes
            transmit(resentBytes)
        }
    }

    fun close() {
        closed = true
        scopeCompletionHandle?.dispose()
        scopeCompletionHandle = null
        sendQueue.close()
        jobs.forEach { it.cancel() }
        synchronized(socketLock) {
            flushAcksDirectlyLocked(socket)
            val _ = runCatching { socket.close() }
        }
    }

    companion object {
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
