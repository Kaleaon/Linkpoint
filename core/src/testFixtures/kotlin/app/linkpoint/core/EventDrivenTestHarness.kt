package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

/** Default deadlock-guard timeout for event-driven test awaiters. */
const val DEFAULT_AWAIT_TIMEOUT_MS: Long = 10_000L

/**
 * Awaits the first emission from [this] flow matching [predicate], guarded by a deadlock timeout.
 *
 * Unlike wall-clock polling loops (`while (System.currentTimeMillis() < end) delay(...)`), this
 * suspends directly on [Flow.first] and wakes immediately upon emission.
 */
suspend fun <T> Flow<T>.awaitFirst(
    timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
    what: String = "flow condition",
    predicate: (T) -> Boolean,
): T = try {
    withTimeout(timeoutMs) { first(predicate) }
} catch (_: TimeoutCancellationException) {
    val diag = if (this is StateFlow<T>) " (last value=${this.value})" else ""
    throw AssertionError("Timed out after ${timeoutMs}ms awaiting $what$diag")
}

/**
 * Awaits the first emission from [this] flow for which [transform] returns a non-null value,
 * guarded by a deadlock timeout.
 */
suspend fun <T, R : Any> Flow<T>.awaitValue(
    timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
    what: String = "flow value",
    transform: (T) -> R?,
): R = try {
    withTimeout(timeoutMs) { mapNotNull(transform).first() }
} catch (_: TimeoutCancellationException) {
    val diag = if (this is StateFlow<T>) " (last value=${this.value})" else ""
    throw AssertionError("Timed out after ${timeoutMs}ms awaiting $what$diag")
}

/**
 * Awaits [StateFlow] reaching a value satisfying [predicate]. Evaluates the current [StateFlow.value]
 * immediately before suspending on subsequent updates.
 */
suspend fun <T> StateFlow<T>.awaitState(
    timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
    what: String = "state condition",
    predicate: (T) -> Boolean,
): T = awaitFirst(timeoutMs = timeoutMs, what = what, predicate = predicate)

/**
 * Awaits [StateFlow] producing a value for which [transform] returns non-null.
 * Evaluates the current [StateFlow.value] immediately before suspending on subsequent updates.
 */
suspend fun <T, R : Any> StateFlow<T>.awaitStateValue(
    timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
    what: String = "state value",
    transform: (T) -> R?,
): R = awaitValue(timeoutMs = timeoutMs, what = what, transform = transform)

/**
 * Awaits an event matching [predicate] on a [SharedFlow].
 *
 * For `replay = 0` flows where the event might fire concurrently with test setup, prefer recording
 * into a [StateFlow] via [recordIn] before triggering the action.
 */
suspend fun <T> SharedFlow<T>.awaitEvent(
    timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
    what: String = "shared event",
    predicate: (T) -> Boolean = { true },
): T = awaitFirst(timeoutMs = timeoutMs, what = what, predicate = predicate)

/**
 * Awaits an element matching [predicate] from a [Channel], guarded by a deadlock timeout.
 */
suspend fun <T> Channel<T>.awaitReceive(
    timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
    what: String = "channel item",
    predicate: (T) -> Boolean = { true },
): T = try {
    withTimeout(timeoutMs) {
        while (true) {
            val item = receive()
            if (predicate(item)) return@withTimeout item
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }
} catch (_: TimeoutCancellationException) {
    throw AssertionError("Timed out after ${timeoutMs}ms awaiting $what")
}

/**
 * Subscribes eagerly (`CoroutineStart.UNDISPATCHED`) to a [Flow] in [scope] and accumulates
 * all emitted items into a [StateFlow] list. Tests can inspect `recorded.value` or call
 * `recorded.awaitStateValue { ... }` without missing events emitted before the await begins.
 */
fun <T> Flow<T>.recordIn(scope: CoroutineScope): StateFlow<List<T>> {
    val recorded = MutableStateFlow<List<T>>(emptyList())
    val _ =
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            collect { item -> recorded.update { it + item } }
        }
    return recorded.asStateFlow()
}

/** Awaits a [SceneStore] object with [localId] to appear, waking immediately on structural updates. */
suspend fun SceneStore.awaitObject(
    localId: Long,
    timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
): SimObject = structuralRevision.awaitStateValue(
    timeoutMs = timeoutMs,
    what = "scene object $localId",
) { get(localId) }

/**
 * Awaits a non-null result from [check] on [SceneStore], re-evaluating immediately on every
 * structural or appearance revision change.
 */
suspend fun <R : Any> SceneStore.awaitSceneValue(
    timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
    what: String = "scene condition",
    check: (SceneStore) -> R?,
): R {
    check(this)?.let { return it }
    return try {
        withTimeout(timeoutMs) {
            merge(structuralRevision, appearanceRevision)
                .mapNotNull { check(this@awaitSceneValue) }
                .first()
        }
    } catch (_: TimeoutCancellationException) {
        throw AssertionError("Timed out after ${timeoutMs}ms awaiting $what")
    }
}

/**
 * Lightweight, thread-safe, event-driven signal backed by a monotonic [MutableStateFlow].
 *
 * Test fakes (such as scripted [FakeHttp] handlers, counters, or recorded request lists) call
 * [notify] whenever their state changes. Tests then await predicates via [awaitValue] or
 * [awaitCondition], which wake immediately without wall-clock polling.
 */
class TestSignal {
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    /** Signals all suspended waiters to re-evaluate their predicate. Safe from any thread. */
    fun signal() {
        _version.update { it + 1L }
    }

    /** Suspends until [check] returns a non-null value, re-evaluating on every [signal]. */
    suspend fun <R : Any> awaitValue(
        timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
        what: String = "signal value",
        check: () -> R?,
    ): R = _version.awaitStateValue(timeoutMs = timeoutMs, what = what) { check() }

    /** Suspends until [predicate] returns true, re-evaluating on every [signal]. */
    suspend fun awaitCondition(
        timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
        what: String = "signal condition",
        predicate: () -> Boolean,
    ) {
        val _ = _version.awaitState(timeoutMs = timeoutMs, what = what) { predicate() }
    }

    /**
     * Blocks the calling thread until [predicate] returns true, re-evaluating on every [signal].
     * Intended for non-coroutine JUnit tests; throws [AssertionError] on timeout.
     */
    fun awaitConditionBlocking(
        timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
        what: String = "signal condition",
        predicate: () -> Boolean,
    ) {
        runBlocking {
            awaitCondition(timeoutMs = timeoutMs, what = what, predicate = predicate)
        }
    }
}

/**
 * Channel-backed scripted EventQueue for loopback `FakeHttp` handlers.
 *
 * Instead of spinning with `delay(30)` and HTTP 499 when no events are queued, [pollResponse]
 * suspends on [Channel.receive] until a test calls [enqueue] (or the EventQueue coroutine is
 * cancelled on logout / region switch / scope shutdown).
 */
class ScriptedEventQueue {
    private val channel = Channel<Map<String, Any?>>(Channel.UNLIMITED)
    private var nextId = 1
    private val _pollCount = MutableStateFlow(0)
    val pollCount: StateFlow<Int> = _pollCount.asStateFlow()

    /** Enqueues an event map to be delivered on the active or next `/eq` poll. */
    fun enqueue(event: Map<String, Any?>) {
        check(channel.trySend(event).isSuccess) { "ScriptedEventQueue channel is closed" }
    }

    /** Alias for [enqueue] matching queue-style call sites. */
    fun add(event: Map<String, Any?>) = enqueue(event)

    /**
     * Suspends until at least one event is enqueued, drains any additional buffered events, and
     * returns a 200 LLSD XML EventQueue response.
     */
    suspend fun pollResponse(id: Int = nextId++): HttpResponse {
        _pollCount.update { it + 1 }
        val first = channel.receive()
        val events = mutableListOf(first)
        while (true) {
            val next = channel.tryReceive().getOrNull() ?: break
            events += next
        }
        return HttpResponse(200, Llsd.toXml(mapOf("id" to id, "events" to events)).toByteArray())
    }

    /** Closes the underlying channel. */
    fun close() {
        val _ = channel.close()
    }
}

/**
 * Multi-simulator registry of [ScriptedEventQueue] instances keyed by simulator name.
 */
class ScriptedEventQueues {
    private val queues = ConcurrentHashMap<String, ScriptedEventQueue>()

    fun queue(sim: String): ScriptedEventQueue = queues.computeIfAbsent(sim) { ScriptedEventQueue() }

    fun closeAll() {
        queues.values.forEach { it.close() }
    }
}

/** Awaits [check] returning a non-null result on [MockGrid], waking on every UDP packet or HTTP request. */
suspend fun <R : Any> MockGrid.awaitState(
    timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
    what: String = "MockGrid state",
    check: (MockGrid) -> R?,
): R = activityVersion.awaitStateValue(timeoutMs = timeoutMs, what = what) { check(this) }

/** Awaits [predicate] becoming true on [MockGrid], waking on every UDP packet or HTTP request. */
suspend fun MockGrid.awaitCondition(
    timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
    what: String = "MockGrid condition",
    predicate: (MockGrid) -> Boolean,
) {
    val _ = activityVersion.awaitState(timeoutMs = timeoutMs, what = what) { predicate(this) }
}

/**
 * Suspends until all child coroutines currently active under [this] scope complete,
 * guarded by a deadlock timeout. Useful for awaiting async fetchers (`TextureFetcher`,
 * `MeshFetcher`, `SculptFetcher`, `SoundFetcher`) launched in a dedicated child scope.
 */
suspend fun CoroutineScope.awaitIdle(
    timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
    what: String = "scope jobs",
) {
    val job = coroutineContext[Job] ?: error("CoroutineScope has no Job")
    try {
        withTimeout(timeoutMs) {
            while (true) {
                val active = job.children.filter { it.isActive }.toList()
                if (active.isEmpty()) return@withTimeout
                active.forEach { it.join() }
            }
        }
    } catch (_: TimeoutCancellationException) {
        throw AssertionError("Timed out after ${timeoutMs}ms awaiting $what")
    }
}
