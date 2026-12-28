package app.linkpoint.viewer.world

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Host-owned persistence coordinator for [MultiHudState].
 *
 * Hydrates durable per-HUD layout overrides and manual-hide flags from `Prefs` when an avatar
 * session connects, debounces continuous pinch/pan gesture writes so touch events never block on
 * synchronous disk I/O, and flushes immediately on visibility toggles, resets, app backgrounding,
 * and session disconnect/account switches.
 */
class MultiHudPersistenceController(
    val multiHudState: MultiHudState,
    private val loadPersisted: (avatarId: UUID, gridScope: String) -> List<PersistedHudEntry>,
    private val savePersisted: (avatarId: UUID, entries: List<PersistedHudEntry>, gridScope: String) -> Unit,
    private val scope: CoroutineScope,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
) {
    private val lock = Any()
    private var boundAvatarId: UUID? = null
    private var boundGridScope: String? = null
    private var dirty: Boolean = false
    private var debounceJob: Job? = null

    /**
     * Bind to ([avatarId], [gridScope]) and hydrate [multiHudState] from persisted entries.
     * Flushes any pending debounced write for a previously bound session before switching.
     */
    fun bindAndHydrate(avatarId: UUID, gridScope: String) {
        val pendingSave = synchronized(lock) {
            val sameBinding = boundAvatarId == avatarId && boundGridScope == gridScope
            if (sameBinding) {
                val pending = cancelPendingLocked()
                pending
            } else {
                val pending = cancelPendingLocked()
                boundAvatarId = avatarId
                boundGridScope = gridScope
                pending
            }
        }
        if (pendingSave != null) {
            savePersisted(pendingSave.first, multiHudState.exportPersistedEntries(), pendingSave.second)
        }
        val persisted = loadPersisted(avatarId, gridScope)
        val _ = multiHudState.hydratePersistedEntries(persisted)
    }

    /**
     * Notify the controller that a durable HUD override changed.
     * - [immediate] = `true`: cancels any pending debounce timer and writes immediately.
     * - [immediate] = `false`: schedules a debounced write after [debounceMs] of quiet time.
     */
    fun onMutation(immediate: Boolean) {
        val immediateTarget = synchronized(lock) {
            val avatarId = boundAvatarId ?: return
            val gridScope = boundGridScope ?: return
            if (immediate) {
                debounceJob?.cancel()
                debounceJob = null
                dirty = false
                avatarId to gridScope
            } else {
                dirty = true
                debounceJob?.cancel()
                val scheduledAvatarId = avatarId
                val scheduledGridScope = gridScope
                var launchedJob: Job? = null
                launchedJob = scope.launch {
                    if (debounceMs > 0L) {
                        delay(debounceMs)
                    }
                    val target = synchronized(lock) {
                        if (debounceJob !== launchedJob || !dirty) {
                            null
                        } else if (boundAvatarId == scheduledAvatarId && boundGridScope == scheduledGridScope) {
                            debounceJob = null
                            dirty = false
                            scheduledAvatarId to scheduledGridScope
                        } else {
                            null
                        }
                    }
                    if (target != null) {
                        savePersisted(target.first, multiHudState.exportPersistedEntries(), target.second)
                    }
                }
                debounceJob = launchedJob
                null
            }
        }
        if (immediateTarget != null) {
            savePersisted(immediateTarget.first, multiHudState.exportPersistedEntries(), immediateTarget.second)
        }
    }

    /**
     * Immediately persist any pending debounced gesture write for the currently bound session.
     * Called on app backgrounding and before session teardown.
     */
    fun flushPending() {
        val target = synchronized(lock) { cancelPendingLocked() } ?: return
        savePersisted(target.first, multiHudState.exportPersistedEntries(), target.second)
    }

    /**
     * Flush pending writes for the departing session, then reset transient worn tracking (and
     * optionally clear in-memory overrides when switching accounts or logging out) while keeping
     * persisted disk entries intact.
     */
    fun onSessionDisconnected(clearOverrides: Boolean = true) {
        val pendingTarget = synchronized(lock) {
            val pending = cancelPendingLocked()
            if (clearOverrides) {
                boundAvatarId = null
                boundGridScope = null
            }
            pending
        }
        if (pendingTarget != null) {
            savePersisted(pendingTarget.first, multiHudState.exportPersistedEntries(), pendingTarget.second)
        }
        if (clearOverrides) {
            val _ = multiHudState.resetForAccountChange()
        } else {
            val _ = multiHudState.clearWornTracking()
        }
    }

    private fun cancelPendingLocked(): Pair<UUID, String>? {
        val wasDirty = dirty || debounceJob != null
        debounceJob?.cancel()
        debounceJob = null
        dirty = false
        if (!wasDirty) return null
        val avatarId = boundAvatarId ?: return null
        val gridScope = boundGridScope ?: return null
        return avatarId to gridScope
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 400L
    }
}
