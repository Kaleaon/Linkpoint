package app.linkpoint.core.appearance

import app.linkpoint.core.inventory.InventoryFetchException
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.model.AppearanceBakeStage
import app.linkpoint.core.model.AppearanceSyncFailureReason
import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.AppearanceSyncSuccessReason
import app.linkpoint.core.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Active region Server-Side Appearance (SSA) capability & SimulatorFeatures state. */
data class RegionSsaConfig(
    val updateAvatarAppearanceUrl: String? = null,
    val centralBakeVersion: Int? = null,
    val appearanceServiceUrl: String? = null,
) {
    /**
     * SSA is enabled when the simulator grants `UpdateAvatarAppearance` and does not explicitly
     * disable central baking via `CentralBakeVersion == 0`.
     */
    val isSsaEnabled: Boolean
        get() = !updateAvatarAppearanceUrl.isNullOrBlank() && centralBakeVersion != 0
}

/**
 * Coordinates Current Outfit Folder (COF) mutations, Server-Side Appearance (SSA)
 * `UpdateAvatarAppearance` HTTP requests, version-mismatch retries, and legacy UDP
 * `AgentSetAppearance` fallback.
 *
 * Follows the official Second Life viewer `LLAppearanceMgr` pipeline:
 * 1. Serialize all COF link additions/deletions before triggering appearance sync.
 * 2. Coalesce rapid back-to-back mutations inside a short debounce window into one bake request.
 * 3. On SSA regions, POST LLSD `{"cof_version": int}` to `UpdateAvatarAppearance`; on version
 *    mismatch or transient 5xx, refresh COF via `FetchInventoryDescendents2` and retry with
 *    bounded exponential backoff.
 * 4. On non-SSA regions (`UpdateAvatarAppearance` absent or `CentralBakeVersion == 0`), fall back
 *    to legacy UDP `AgentSetAppearance` (plus `AgentWearablesRequest` for manual rebakes).
 * 5. Cancel in-flight bake retries immediately on region switch or disconnect.
 */
class AppearanceBakeCoordinator(
    private val http: Http,
    private val scope: CoroutineScope,
    private val cofVersionProvider: () -> Int?,
    private val refreshCof: suspend () -> Int?,
    private val sendLegacyAppearance: (isRebake: Boolean) -> Unit,
    private val isConnected: () -> Boolean,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val retryBaseDelayMs: Long = DEFAULT_RETRY_BASE_DELAY_MS,
    private val maxRetryDelayMs: Long = DEFAULT_MAX_RETRY_DELAY_MS,
    private val maxRetries: Int = DEFAULT_MAX_RETRIES,
    private val requestTimeoutMs: Int = DEFAULT_REQUEST_TIMEOUT_MS,
    private val onBakeEvent: (String) -> Unit = {},
    private val fallbackSsaCapUrl: () -> String? = { null },
    private val onLegacyAppearanceWithIndices: ((isRebake: Boolean, forcedRebakeIndices: Set<Int>) -> Unit)? = null,
    private val onBakeState: (AppearanceSyncState) -> Unit = {},
    private val awaitCofBeforeLegacySync: () -> Boolean = { true },
    private val onCancelLegacyBake: () -> Unit = {},
) {
    private val _regionConfig = MutableStateFlow(RegionSsaConfig())
    val regionConfig: StateFlow<RegionSsaConfig> = _regionConfig

    private val regionConfigured = AtomicBoolean(false)
    val isRegionConfigured: Boolean
        get() = regionConfigured.get()

    private fun effectiveSsaUrl(): String? {
        val cfg = _regionConfig.value
        if (cfg.centralBakeVersion == 0) return null
        cfg.updateAvatarAppearanceUrl?.takeIf { it.isNotBlank() }?.let { return it }
        return fallbackSsaCapUrl()?.takeIf { it.isNotBlank() }
    }

    private fun isRegionResolutionPending(): Boolean = !regionConfigured.get() && effectiveSsaUrl() == null

    val isSsaEnabled: Boolean
        get() = effectiveSsaUrl() != null

    private data class DeferredLegacySync(
        val generation: Long,
        val isRebake: Boolean,
        val forcedRebakeIndices: Set<Int>,
    )

    private val regionGeneration = AtomicLong(0L)
    private val bakeGeneration = AtomicLong(0L)
    private val mutationMutex = Mutex()
    private val cofVersionStale = AtomicBoolean(false)
    internal val isCofVersionStale: Boolean
        get() = cofVersionStale.get()

    private val scheduleLock = Any()
    private var pendingMutations = 0
    private var bakeJob: Job? = null
    private var pendingRebake = false
    private var pendingSyncNeeded = false
    private var syncEpoch = 0L
    private val pendingForcedRebakeIndices = LinkedHashSet<Int>()
    private var pendingDeferredLegacySync = false
    private var pendingDeferredLegacyRebake = false
    private val pendingDeferredLegacyIndices = LinkedHashSet<Int>()
    private var ssaFallbackLegacySync: DeferredLegacySync? = null

    /**
     * Notify that the session is leaving the current region (teleport or region crossing).
     * Cancels any in-flight bake retries and clears the stale capability URL so it can never be reused.
     */
    fun onRegionChanging(): Long {
        val gen = synchronized(scheduleLock) {
            val nextGen = regionGeneration.incrementAndGet()
            val _ = bakeGeneration.incrementAndGet()
            regionConfigured.set(false)
            _regionConfig.value = RegionSsaConfig()
            bakeJob?.cancel()
            bakeJob = null
            pendingRebake = false
            pendingSyncNeeded = false
            pendingForcedRebakeIndices.clear()
            pendingDeferredLegacySync = false
            pendingDeferredLegacyRebake = false
            pendingDeferredLegacyIndices.clear()
            ssaFallbackLegacySync = null
            nextGen
        }
        onCancelLegacyBake()
        onBakeState(AppearanceSyncState.Idle)
        return gen
    }

    /**
     * Configure the active region's SSA capability and optional inline `SimulatorFeatures`.
     * Returns the region generation token for asynchronous `SimulatorFeatures` follow-ups.
     */
    fun configureRegion(
        updateAvatarAppearanceUrl: String?,
        centralBakeVersion: Int? = null,
        appearanceServiceUrl: String? = null,
    ): Long {
        val next =
            RegionSsaConfig(
                updateAvatarAppearanceUrl = updateAvatarAppearanceUrl?.takeIf { it.isNotBlank() },
                centralBakeVersion = centralBakeVersion,
                appearanceServiceUrl = appearanceServiceUrl?.takeIf { it.isNotBlank() },
            )
        var shouldCancelLegacyBake = false
        var deferredLegacyToFlush: Pair<Boolean, Set<Int>>? = null
        val gen = synchronized(scheduleLock) {
            val prev = _regionConfig.value
            val urlChanged = prev.updateAvatarAppearanceUrl != next.updateAvatarAppearanceUrl
            val generation = if (urlChanged) regionGeneration.incrementAndGet() else regionGeneration.get()
            regionConfigured.set(true)
            _regionConfig.value = next
            ssaFallbackLegacySync = null
            if (urlChanged || !next.isSsaEnabled) {
                bakeJob?.cancel()
                bakeJob = null
            }
            if (next.isSsaEnabled || urlChanged) {
                shouldCancelLegacyBake = true
            }
            if (next.isSsaEnabled) {
                if (pendingDeferredLegacySync && next.centralBakeVersion == null) {
                    ssaFallbackLegacySync =
                        DeferredLegacySync(
                            generation = generation,
                            isRebake = pendingDeferredLegacyRebake,
                            forcedRebakeIndices = pendingDeferredLegacyIndices.toSet(),
                        )
                }
                pendingDeferredLegacySync = false
                pendingDeferredLegacyRebake = false
                pendingDeferredLegacyIndices.clear()
            } else if (pendingDeferredLegacySync) {
                val deferredRebake = pendingDeferredLegacyRebake
                val deferredIndices = LinkedHashSet(pendingDeferredLegacyIndices)
                pendingDeferredLegacySync = false
                pendingDeferredLegacyRebake = false
                pendingDeferredLegacyIndices.clear()
                if (awaitCofBeforeLegacySync() && pendingMutations > 0) {
                    pendingSyncNeeded = true
                    if (deferredRebake) pendingRebake = true
                    pendingForcedRebakeIndices.addAll(deferredIndices)
                } else {
                    val effectiveRebake = pendingRebake || deferredRebake
                    pendingRebake = false
                    val combinedIndices = LinkedHashSet(pendingForcedRebakeIndices)
                    combinedIndices.addAll(deferredIndices)
                    pendingForcedRebakeIndices.clear()
                    deferredLegacyToFlush = effectiveRebake to combinedIndices
                }
            }
            generation
        }
        if (shouldCancelLegacyBake) {
            onCancelLegacyBake()
        }
        if (deferredLegacyToFlush != null && isConnected()) {
            dispatchLegacyAppearance(deferredLegacyToFlush.first, deferredLegacyToFlush.second)
        }
        return gen
    }

    /**
     * Apply asynchronously fetched `SimulatorFeatures` for [generation]. Ignored if the session
     * has already moved to another region or disconnected.
     */
    fun updateSimulatorFeatures(
        generation: Long,
        centralBakeVersion: Int?,
        appearanceServiceUrl: String?,
    ) {
        var fallbackLegacyToFlush: Pair<Boolean, Set<Int>>? = null
        synchronized(scheduleLock) {
            if (regionGeneration.get() != generation) return
            val current = _regionConfig.value
            val updated =
                current.copy(
                    centralBakeVersion = centralBakeVersion ?: current.centralBakeVersion,
                    appearanceServiceUrl = appearanceServiceUrl?.takeIf { it.isNotBlank() } ?: current.appearanceServiceUrl,
                )
            _regionConfig.value = updated
            if (!updated.isSsaEnabled) {
                bakeJob?.cancel()
                bakeJob = null
                val fallback = ssaFallbackLegacySync
                if (fallback != null && fallback.generation == generation) {
                    ssaFallbackLegacySync = null
                    if (awaitCofBeforeLegacySync() && pendingMutations > 0) {
                        pendingSyncNeeded = true
                        if (fallback.isRebake) pendingRebake = true
                        pendingForcedRebakeIndices.addAll(fallback.forcedRebakeIndices)
                    } else {
                        val effectiveRebake = pendingRebake || fallback.isRebake
                        pendingRebake = false
                        val combinedIndices = LinkedHashSet(pendingForcedRebakeIndices)
                        combinedIndices.addAll(fallback.forcedRebakeIndices)
                        pendingForcedRebakeIndices.clear()
                        fallbackLegacyToFlush = effectiveRebake to combinedIndices
                    }
                }
            } else if (updated.centralBakeVersion != null) {
                if (ssaFallbackLegacySync?.generation == generation) {
                    ssaFallbackLegacySync = null
                }
            }
        }
        if (fallbackLegacyToFlush != null && isConnected()) {
            dispatchLegacyAppearance(fallbackLegacyToFlush.first, fallbackLegacyToFlush.second)
        }
    }

    /** Reset all coordinator state and cancel in-flight retries on disconnect/teardown. */
    fun onDisconnected() {
        synchronized(scheduleLock) {
            val _ = regionGeneration.incrementAndGet()
            val _ = bakeGeneration.incrementAndGet()
            regionConfigured.set(false)
            _regionConfig.value = RegionSsaConfig()
            cofVersionStale.set(false)
            bakeJob?.cancel()
            bakeJob = null
            pendingRebake = false
            pendingSyncNeeded = false
            pendingForcedRebakeIndices.clear()
            pendingDeferredLegacySync = false
            pendingDeferredLegacyRebake = false
            pendingDeferredLegacyIndices.clear()
            ssaFallbackLegacySync = null
        }
        onCancelLegacyBake()
        onBakeState(AppearanceSyncState.Idle)
    }

    /** Mark that local COF version may be stale (e.g., after UDP link fallback) and must refresh before SSA bake. */
    fun markCofVersionStale() {
        cofVersionStale.set(true)
    }

    /** Mark that COF was freshly fetched from the simulator with an authoritative version. */
    fun markCofVersionFresh() {
        cofVersionStale.set(false)
    }

    /**
     * Queue a non-blocking COF mutation (e.g. from `wearItem`, `takeOffWearable`, `wearFolderOutfitItems`)
     * so all COF mutations execute sequentially before appearance sync runs.
     */
    fun enqueueCofMutationAndSync(
        triggerSync: Boolean = true,
        mutation: suspend () -> Unit,
    ) {
        if (!isSsaEnabled && !awaitCofBeforeLegacySync()) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                mutationMutex.withLock {
                    yield()
                    val _ = runCatching { mutation() }
                }
            }
            if (triggerSync) {
                scheduleBakeLockedOrUnlocked(isRebake = false, immediate = false)
            }
            return
        }
        var cancelLegacyBake = false
        val epochAtEnqueue = synchronized(scheduleLock) {
            pendingMutations++
            if (triggerSync) {
                pendingSyncNeeded = true
                if (bakeJob != null) {
                    val _ = bakeGeneration.incrementAndGet()
                    bakeJob?.cancel()
                    bakeJob = null
                }
                cancelLegacyBake = true
            }
            syncEpoch
        }
        if (cancelLegacyBake) {
            onCancelLegacyBake()
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                mutationMutex.withLock {
                    yield()
                    val _ = runCatching { mutation() }
                }
            } finally {
                val shouldSchedule =
                    synchronized(scheduleLock) {
                        pendingMutations--
                        val needed = pendingSyncNeeded && pendingMutations == 0
                        if (needed) pendingSyncNeeded = false
                        needed
                    }
                if (shouldSchedule) {
                    scheduleBakeLockedOrUnlocked(isRebake = false, immediate = false, expectedEpoch = epochAtEnqueue)
                }
            }
        }
    }

    /**
     * Queue a non-blocking COF mutation and schedule appearance sync only when [mutation] returns `true`
     * (indicating COF actually changed).
     */
    fun enqueueConditionalCofMutationAndSync(
        mutation: suspend () -> Boolean,
    ) {
        if (!isSsaEnabled && !awaitCofBeforeLegacySync()) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val mutated =
                    mutationMutex.withLock {
                        yield()
                        runCatching { mutation() }.getOrDefault(false)
                    }
                if (mutated) {
                    scheduleBakeLockedOrUnlocked(isRebake = false, immediate = false)
                }
            }
            return
        }
        val epochAtEnqueue = synchronized(scheduleLock) {
            pendingMutations++
            syncEpoch
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var mutated = false
            try {
                mutationMutex.withLock {
                    yield()
                    mutated = runCatching { mutation() }.getOrDefault(false)
                }
            } finally {
                val shouldSchedule =
                    synchronized(scheduleLock) {
                        pendingMutations--
                        if (mutated) {
                            pendingSyncNeeded = true
                        }
                        val needed = pendingSyncNeeded && pendingMutations == 0
                        if (needed) pendingSyncNeeded = false
                        needed
                    }
                if (shouldSchedule) {
                    scheduleBakeLockedOrUnlocked(isRebake = false, immediate = false, expectedEpoch = epochAtEnqueue)
                }
            }
        }
    }

    /**
     * Run a COF mutation inside the coordinator's serialization mutex (used by `suspend` callers
     * like `wearOutfitFolder`) and schedule appearance sync strictly after it completes.
     */
    suspend fun <T> runCofMutationAndSync(
        triggerSync: Boolean = true,
        mutation: suspend () -> T,
    ): T {
        var cancelLegacyBake = false
        val epochAtEnqueue = synchronized(scheduleLock) {
            pendingMutations++
            if (triggerSync) {
                pendingSyncNeeded = true
                if (bakeJob != null) {
                    val _ = bakeGeneration.incrementAndGet()
                    bakeJob?.cancel()
                    bakeJob = null
                }
                cancelLegacyBake = true
            }
            syncEpoch
        }
        if (cancelLegacyBake) {
            onCancelLegacyBake()
        }
        return try {
            mutationMutex.withLock {
                mutation()
            }
        } finally {
            val shouldSchedule =
                synchronized(scheduleLock) {
                    pendingMutations--
                    val needed = pendingSyncNeeded && pendingMutations == 0
                    if (needed) pendingSyncNeeded = false
                    needed
                }
            if (shouldSchedule) {
                scheduleBakeLockedOrUnlocked(isRebake = false, immediate = false, expectedEpoch = epochAtEnqueue)
            }
        }
    }

    /**
     * Cancel any in-flight or debounced background SSA bake and advance [bakeGeneration] so stale
     * callbacks from the cancelled bake cannot overwrite an explicit appearance save's sync state.
     */
    fun cancelPendingBackgroundBake() {
        synchronized(scheduleLock) {
            val _ = bakeGeneration.incrementAndGet()
            bakeJob?.cancel()
            bakeJob = null
            if (pendingMutations == 0) {
                pendingSyncNeeded = false
            }
        }
    }

    /**
     * Execute a Server-Side Appearance bake (`UpdateAvatarAppearance`) serialized under
     * [mutationMutex] and await its completion.
     *
     * Returns `true` when the simulator accepts the bake, or `false` when disconnected,
     * SSA is disabled (`UpdateAvatarAppearance` absent or `CentralBakeVersion == 0`), the
     * region generation changes mid-flight, or all retry attempts fail.
     */
    suspend fun requestBakeAndAwait(emitBakeState: Boolean = false): Boolean {
        if (!isConnected() || !isSsaEnabled) return false
        val generation = regionGeneration.get()
        var myBakeGeneration = synchronized(scheduleLock) {
            val nextBakeGen = bakeGeneration.incrementAndGet()
            bakeJob?.cancel()
            bakeJob = null
            if (pendingMutations == 0) {
                pendingSyncNeeded = false
            }
            nextBakeGen
        }
        return mutationMutex.withLock {
            synchronized(scheduleLock) {
                if (pendingMutations == 0) {
                    pendingSyncNeeded = false
                    if (bakeJob != null) {
                        myBakeGeneration = bakeGeneration.incrementAndGet()
                        bakeJob?.cancel()
                        bakeJob = null
                    }
                }
            }
            executeSsaBake(
                generation = generation,
                bakeGen = myBakeGeneration,
                emitBakeState = emitBakeState,
            )
        }
    }

    /**
     * Request an appearance sync or manual rebake. If COF mutations are currently in flight,
     * defers until they finish; otherwise triggers immediately when [immediate] is true (or
     * coalesces within [debounceMs]).
     */
    fun requestSync(
        isRebake: Boolean = false,
        immediate: Boolean = false,
        forcedRebakeIndices: Set<Int> = emptySet(),
    ) {
        if (!isConnected()) return
        val ssaEnabled = isSsaEnabled
        val shouldSerializeWithCof = ssaEnabled || awaitCofBeforeLegacySync()
        if (shouldSerializeWithCof) {
            val deferred =
                synchronized(scheduleLock) {
                    if (pendingMutations > 0) {
                        pendingSyncNeeded = true
                        if (isRebake) pendingRebake = true
                        pendingForcedRebakeIndices.addAll(forcedRebakeIndices)
                        if (bakeJob != null) {
                            val _ = bakeGeneration.incrementAndGet()
                            bakeJob?.cancel()
                            bakeJob = null
                        }
                        true
                    } else {
                        false
                    }
                }
            if (deferred) {
                onCancelLegacyBake()
                return
            }
        }
        if (!ssaEnabled && immediate) {
            val (effectiveRebake, combinedIndices) = synchronized(scheduleLock) {
                if (bakeJob != null) {
                    val _ = bakeGeneration.incrementAndGet()
                    bakeJob?.cancel()
                    bakeJob = null
                }
                pendingSyncNeeded = false
                syncEpoch++
                val r = pendingRebake || isRebake
                pendingRebake = false
                val all = LinkedHashSet(pendingForcedRebakeIndices)
                all.addAll(forcedRebakeIndices)
                pendingForcedRebakeIndices.clear()
                r to all
            }
            dispatchLegacyAppearance(effectiveRebake, combinedIndices)
            return
        }
        scheduleBakeLockedOrUnlocked(
            isRebake = isRebake,
            immediate = immediate,
            forcedRebakeIndices = forcedRebakeIndices,
        )
    }

    /**
     * Request an immediate legacy UDP appearance sync only if SSA is not enabled.
     *
     * Avoids a TOCTOU race where a caller checks `!isSsaEnabled` and then invokes [requestSync],
     * only for SSA capabilities to arrive in between and trigger an unintended SSA bake.
     */
    fun requestLegacySyncIfNotSsa(
        isRebake: Boolean = false,
        forcedRebakeIndices: Set<Int> = emptySet(),
    ) {
        if (!isConnected() || isSsaEnabled) return
        val shouldSerializeWithCof = awaitCofBeforeLegacySync()
        val toDispatch: Pair<Boolean, Set<Int>>? = synchronized(scheduleLock) {
            if (isSsaEnabled) return
            if (isRegionResolutionPending()) {
                pendingDeferredLegacySync = true
                if (isRebake) pendingDeferredLegacyRebake = true
                pendingDeferredLegacyIndices.addAll(forcedRebakeIndices)
                return
            }
            if (shouldSerializeWithCof && pendingMutations > 0) {
                pendingSyncNeeded = true
                if (isRebake) pendingRebake = true
                pendingForcedRebakeIndices.addAll(forcedRebakeIndices)
                if (bakeJob != null) {
                    val _ = bakeGeneration.incrementAndGet()
                    bakeJob?.cancel()
                    bakeJob = null
                }
                return
            }
            if (bakeJob != null) {
                val _ = bakeGeneration.incrementAndGet()
                bakeJob?.cancel()
                bakeJob = null
            }
            syncEpoch++
            val effectiveRebake = pendingRebake || isRebake
            pendingRebake = false
            val combinedIndices = LinkedHashSet(pendingForcedRebakeIndices)
            combinedIndices.addAll(forcedRebakeIndices)
            pendingForcedRebakeIndices.clear()
            effectiveRebake to combinedIndices
        }
        if (toDispatch != null) {
            dispatchLegacyAppearance(toDispatch.first, toDispatch.second)
        }
    }

    private fun dispatchLegacyAppearance(isRebake: Boolean, forcedRebakeIndices: Set<Int>) {
        val custom = onLegacyAppearanceWithIndices
        if (custom != null) {
            custom(isRebake, forcedRebakeIndices)
        } else {
            sendLegacyAppearance(isRebake)
        }
    }

    private fun scheduleBakeLockedOrUnlocked(
        isRebake: Boolean,
        immediate: Boolean,
        forcedRebakeIndices: Set<Int> = emptySet(),
        expectedEpoch: Long? = null,
    ) {
        if (!isConnected()) return
        val generation = regionGeneration.get()
        synchronized(scheduleLock) {
            // An immediate sync dispatched after this mutation was enqueued
            // already covered it; scheduling the debounced bake anyway would
            // fire a second, empty legacy sync (Publish #684 core flake).
            if (expectedEpoch != null && expectedEpoch != syncEpoch) return
            val effectiveRebake = pendingRebake || isRebake
            pendingRebake = effectiveRebake
            pendingForcedRebakeIndices.addAll(forcedRebakeIndices)
            val myBakeGeneration = bakeGeneration.incrementAndGet()
            bakeJob?.cancel()
            bakeJob =
                scope.launch {
                    if (!immediate && debounceMs > 0L) {
                        delay(debounceMs)
                    }
                    if (!isActive || !isConnected() || regionGeneration.get() != generation || bakeGeneration.get() != myBakeGeneration) {
                        return@launch
                    }
                    val ssaEnabled = isSsaEnabled
                    val shouldSerializeWithCof = ssaEnabled || awaitCofBeforeLegacySync()
                    val (rebake, indices) =
                        synchronized(scheduleLock) {
                            if (shouldSerializeWithCof && pendingMutations > 0) {
                                pendingSyncNeeded = true
                                null
                            } else {
                                val r = pendingRebake
                                val idx = pendingForcedRebakeIndices.toSet()
                                pendingRebake = false
                                pendingForcedRebakeIndices.clear()
                                r to idx
                            }
                        } ?: return@launch
                    if (!ssaEnabled) {
                        dispatchLegacyAppearance(rebake, indices)
                        return@launch
                    }
                    mutationMutex.withLock {
                        val _ = executeSsaBake(
                            generation = generation,
                            bakeGen = myBakeGeneration,
                            emitBakeState = true,
                        )
                    }
                }
        }
    }

    private suspend fun executeSsaBake(
        generation: Long,
        bakeGen: Long,
        emitBakeState: Boolean,
    ): Boolean {
        if (!isConnected() || regionGeneration.get() != generation) return false
        if (emitBakeState && bakeGeneration.get() != bakeGen) return false
        val capUrl = effectiveSsaUrl() ?: return false

        if (emitBakeState) {
            if (bakeGeneration.get() != bakeGen) return false
            onBakeState(AppearanceSyncState.Baking(AppearanceBakeStage.REQUESTING_GRID_BAKE))
        }
        var terminalStateEmitted = false
        try {
            var cofVersion = resolveInitialCofVersion(generation)
            if (!isConnected() || regionGeneration.get() != generation) return false
            if (emitBakeState && bakeGeneration.get() != bakeGen) return false

            var attempt = 0
            while (attempt <= maxRetries) {
                if (!isConnected() || regionGeneration.get() != generation) return false
                if (emitBakeState && bakeGeneration.get() != bakeGen) return false
                val payload = Llsd.toXml(mapOf("cof_version" to cofVersion)).toByteArray(Charsets.UTF_8)
                val response =
                    try {
                        http.post(
                            url = capUrl,
                            body = payload,
                            contentType = "application/llsd+xml",
                            headers = mapOf("Accept" to "application/llsd+xml"),
                            timeoutMs = requestTimeoutMs,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IOException) {
                        onBakeEvent("UpdateAvatarAppearance network error (attempt ${attempt + 1}): ${e.message}")
                        if (attempt >= maxRetries) {
                            if (emitBakeState && bakeGeneration.get() == bakeGen) {
                                terminalStateEmitted = true
                                onBakeState(
                                    AppearanceSyncState.Failed(
                                        failureReason = AppearanceSyncFailureReason.GridBakeRequestFailed(
                                            detail = e.message?.takeIf { it.isNotBlank() },
                                        ),
                                        retryable = true,
                                    ),
                                )
                            }
                            return false
                        }
                        cofVersion = refreshCofAndReconcile(generation, cofVersion, expectedVersion = null)
                        delayBackoff(attempt)
                        attempt++
                        continue
                    }

                if (!isConnected() || regionGeneration.get() != generation) return false
                if (emitBakeState && bakeGeneration.get() != bakeGen) return false

                if (response.status in 500..599) {
                    onBakeEvent("UpdateAvatarAppearance HTTP ${response.status} (attempt ${attempt + 1})")
                    if (attempt >= maxRetries) {
                        if (emitBakeState && bakeGeneration.get() == bakeGen) {
                            terminalStateEmitted = true
                            onBakeState(
                                AppearanceSyncState.Failed(
                                    failureReason = AppearanceSyncFailureReason.GridBakeHttpError(response.status),
                                    retryable = true,
                                ),
                            )
                        }
                        return false
                    }
                    cofVersion = refreshCofAndReconcile(generation, cofVersion, expectedVersion = null)
                    delayBackoff(attempt)
                    attempt++
                    continue
                }

                if (response.status !in 200..299) {
                    onBakeEvent("UpdateAvatarAppearance non-retryable HTTP ${response.status}")
                    if (emitBakeState && bakeGeneration.get() == bakeGen) {
                        terminalStateEmitted = true
                        onBakeState(
                            AppearanceSyncState.Failed(
                                failureReason = AppearanceSyncFailureReason.GridBakeHttpError(response.status),
                                retryable = true,
                            ),
                        )
                    }
                    return false
                }

                val parsed = runCatching { Llsd.parseXml(response.body).asLlsdMap() }.getOrNull()
                val success = parsed?.get("success") as? Boolean
                val expectedVersion = (parsed?.get("expected") as? Number)?.toInt()
                val reportedCofVersion = (parsed?.get("cof_version") as? Number)?.toInt()
                val errorText = parsed?.get("error")?.toString().orEmpty()

                val versionMismatch =
                    (expectedVersion != null && expectedVersion != cofVersion) ||
                        (reportedCofVersion != null && reportedCofVersion != cofVersion) ||
                        (
                            success == false && (
                                expectedVersion != null || reportedCofVersion != null ||
                                    errorText.contains("version", ignoreCase = true) ||
                                    errorText.contains("cof", ignoreCase = true)
                                )
                            )

                if (!versionMismatch && success != false) {
                    onBakeEvent("UpdateAvatarAppearance succeeded for cof_version=$cofVersion")
                    if (emitBakeState && bakeGeneration.get() == bakeGen) {
                        terminalStateEmitted = true
                        onBakeState(AppearanceSyncState.Succeeded(AppearanceSyncSuccessReason.BakedOnGrid))
                    }
                    return true
                }

                onBakeEvent(
                    "UpdateAvatarAppearance mismatch/retry (attempt ${attempt + 1}, sent=$cofVersion, " +
                        "expected=$expectedVersion, cof_version=$reportedCofVersion, error=$errorText)",
                )
                if (attempt >= maxRetries) {
                    if (emitBakeState && bakeGeneration.get() == bakeGen) {
                        terminalStateEmitted = true
                        onBakeState(
                            AppearanceSyncState.Failed(
                                failureReason = AppearanceSyncFailureReason.GridBakeRequestFailed(
                                    detail = errorText.takeIf { it.isNotBlank() },
                                ),
                                retryable = true,
                            ),
                        )
                    }
                    return false
                }
                val serverHint = expectedVersion ?: reportedCofVersion
                cofVersion = refreshCofAndReconcile(generation, cofVersion, expectedVersion = serverHint)
                delayBackoff(attempt)
                attempt++
            }
            return false
        } finally {
            if (emitBakeState && !terminalStateEmitted && bakeGeneration.get() == bakeGen) {
                onBakeState(AppearanceSyncState.Idle)
            }
        }
    }

    private suspend fun resolveInitialCofVersion(generation: Long): Int {
        val current = cofVersionProvider()
        if (!cofVersionStale.get() && current != null) {
            return current
        }
        if (regionGeneration.get() != generation || !isConnected()) {
            return current ?: 0
        }
        val refreshed =
            try {
                refreshCof()
            } catch (e: CancellationException) {
                throw e
            } catch (e: InventoryFetchException) {
                onBakeEvent(formatCofRefreshError("resolveInitialCofVersion", e))
                null
            } catch (_: Throwable) {
                null
            }
        if (refreshed != null) {
            cofVersionStale.set(false)
            return refreshed
        }
        return current ?: 0
    }

    private suspend fun refreshCofAndReconcile(
        generation: Long,
        previousVersion: Int,
        expectedVersion: Int?,
    ): Int {
        if (regionGeneration.get() != generation || !isConnected()) return previousVersion
        val refreshed =
            try {
                refreshCof()
            } catch (e: CancellationException) {
                throw e
            } catch (e: InventoryFetchException) {
                onBakeEvent(formatCofRefreshError("refreshCofAndReconcile", e))
                null
            } catch (_: Throwable) {
                null
            }
        if (refreshed != null) {
            cofVersionStale.set(false)
        }
        return when {
            refreshed != null && expectedVersion != null && refreshed != expectedVersion -> {
                maxOf(refreshed, expectedVersion)
            }

            refreshed != null -> {
                refreshed
            }

            expectedVersion != null -> {
                expectedVersion
            }

            else -> {
                cofVersionProvider() ?: previousVersion
            }
        }
    }

    private fun formatCofRefreshError(phase: String, e: InventoryFetchException): String {
        val statusPart = e.statusCode?.let { "HTTP $it" } ?: "network/cap error"
        val detail = e.message?.takeIf { it.isNotBlank() } ?: e.cause?.message ?: "unknown error"
        return "COF refresh failed during $phase ($statusPart, retryable=${e.retryable}): $detail"
    }

    private suspend fun delayBackoff(attempt: Int) {
        if (retryBaseDelayMs <= 0L) return
        val shift = attempt.coerceAtMost(10)
        val backoff = (retryBaseDelayMs * (1L shl shift)).coerceAtMost(maxRetryDelayMs)
        delay(backoff)
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS: Long = 150L
        const val DEFAULT_RETRY_BASE_DELAY_MS: Long = 250L
        const val DEFAULT_MAX_RETRY_DELAY_MS: Long = 4_000L
        const val DEFAULT_MAX_RETRIES: Int = 3
        const val DEFAULT_REQUEST_TIMEOUT_MS: Int = 30_000
    }
}
