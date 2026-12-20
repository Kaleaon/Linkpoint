package app.linkpoint.viewer

import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/**
 * Strictly in-memory session-override state for the one-tap Grief Panic Shield.
 *
 * Never mutates persisted user preferences (`Prefs`): toggling the shield off restores the
 * resident's saved particle cap, 3D audio settings, and `maxAvatarComplexity` cleanly.
 *
 * Guardrails:
 * - Never suppresses worn local HUD sounds (`SoundScene` keeps `nonSpatial` HUD channels active).
 * - Never clamps or JellyDolls the resident's own avatar (`isSelf` always takes precedence).
 */
data class GriefPanicShieldState(
    val active: Boolean = false,
) {
    /** Effective global particle budget without mutating saved render optimization preferences. */
    fun effectiveMaxParticles(savedMaxParticles: Int): Int = if (active) 0 else savedMaxParticles

    /** Whether non-HUD 3D world sounds should be silenced while keeping worn local HUD audio active. */
    val effectiveMuteNonHud3dSounds: Boolean
        get() = active

    /** Whether all non-self avatars should be forced to JellyDoll impostors on the next frame. */
    val effectiveForceJellyDollNonSelf: Boolean
        get() = active

    /**
     * Saved `maxAvatarComplexity` ceiling is never mutated while Panic Shield is active;
     * non-self clamping uses [effectiveForceJellyDollNonSelf] so disabling restores the exact
     * saved ARC ceiling.
     */
    fun effectiveMaxAvatarComplexity(savedMaxComplexity: Int): Int = savedMaxComplexity
}

/**
 * Stateful strictly-in-memory controller backing [ViewerHost.griefPanicShieldState].
 *
 * Modeled on [PrivacyShieldController], keeping all panic overrides ephemeral to the active
 * session so disabling the shield restores prior saved settings cleanly.
 */
class GriefPanicShieldController(
    private val onStateChanged: (GriefPanicShieldState) -> Unit = {},
) {
    private val _state = MutableStateFlow(GriefPanicShieldState())
    val state: StateFlow<GriefPanicShieldState> = _state.asStateFlow()

    val isActive: Boolean
        get() = _state.value.active

    fun setActive(active: Boolean) {
        var changed = false
        var updated = _state.value
        _state.update { current ->
            if (current.active == active) {
                changed = false
                updated = current
                return@update current
            }
            changed = true
            updated = current.copy(active = active)
            updated
        }
        if (changed) {
            onStateChanged(updated)
        }
    }

    fun toggle(): Boolean {
        val next = !_state.value.active
        setActive(next)
        return next
    }

    fun reset() {
        setActive(false)
    }
}

internal const val REZ_MATCH_RADIUS_METERS = 6.0f

/**
 * Selects the newly rezzed box owned by [selfId]. Never falls back to objects owned by other
 * residents: requires `ownerId == selfId` and either a case-insensitive name match or proximity
 * within [maxDistanceMeters] of [rezTarget].
 */
internal fun selectRezzedBoxCandidate(
    candidates: List<SimObject>,
    selfId: UUID?,
    boxName: String,
    objectProperties: Map<UUID, ObjectPropertiesInfo>,
    rezTarget: Vec3?,
    maxDistanceMeters: Float = REZ_MATCH_RADIUS_METERS,
): SimObject? {
    if (selfId == null) return null
    val owned = candidates.filter { obj ->
        val propsOwner = obj.fullId?.let { objectProperties[it]?.ownerId }
            ?.takeUnless { it.mostSignificantBits == 0L && it.leastSignificantBits == 0L }
        val effectiveOwner = propsOwner ?: obj.ownerId
        effectiveOwner == selfId
    }
    if (owned.isEmpty()) return null
    owned.firstOrNull { obj ->
        val propsName = obj.fullId?.let { objectProperties[it]?.name }
        propsName != null && propsName.equals(boxName, ignoreCase = true)
    }?.let { return it }
    if (rezTarget != null) {
        val maxDistSq = maxDistanceMeters * maxDistanceMeters
        return owned
            .mapNotNull { obj ->
                val dx = obj.position.x - rezTarget.x
                val dy = obj.position.y - rezTarget.y
                val dz = obj.position.z - rezTarget.z
                val distSq = dx * dx + dy * dy + dz * dz
                if (distSq <= maxDistSq) obj to distSq else null
            }
            .minByOrNull { it.second }
            ?.first
    }
    return null
}

/**
 * In-memory session-scoped store of dismissed 1-to-1 IM threads owned by [ViewerHost].
 *
 * Maps each dismissed peer's [UUID] to the latest message timestamp observed when the thread
 * was closed. Same-account reconnects preserve dismissed state; switching accounts or logging
 * out clears it. Never deletes persisted [app.linkpoint.viewer.data.ChatLogStore] history.
 */
class ImDismissedThreadStore {
    private val accountLock = Any()
    private var boundAccountKey: String? = null

    private val _dismissedAtMs = MutableStateFlow<Map<UUID, Long>>(emptyMap())
    val dismissedAtMs: StateFlow<Map<UUID, Long>> = _dismissedAtMs.asStateFlow()

    fun dismiss(peerId: UUID, timestampMs: Long) {
        _dismissedAtMs.update { current ->
            val existing = current[peerId]
            val targetTimestamp = if (existing != null) maxOf(existing, timestampMs) else timestampMs
            if (existing == targetTimestamp) current else current + (peerId to targetTimestamp)
        }
    }

    fun reopen(peerId: UUID) {
        _dismissedAtMs.update { current ->
            if (peerId !in current) current else current - peerId
        }
    }

    fun clearAll() {
        synchronized(accountLock) {
            boundAccountKey = null
            _dismissedAtMs.value = emptyMap()
        }
    }

    /**
     * Binds the store to the connected resident account key.
     *
     * Same-account reconnects preserve existing dismissed threads; connecting under a different
     * account clears all previously dismissed threads.
     */
    fun bindAccount(accountKey: String) {
        val normalized = accountKey.trim()
        if (normalized.isEmpty()) return
        synchronized(accountLock) {
            val previous = boundAccountKey
            if (previous != null && previous != normalized) {
                _dismissedAtMs.value = emptyMap()
            }
            boundAccountKey = normalized
        }
    }
}
