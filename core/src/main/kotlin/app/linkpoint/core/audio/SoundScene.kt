package app.linkpoint.core.audio

import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.GriefGuardCoordinator
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.SoundFlags
import app.linkpoint.core.scene.Vec3
import java.util.UUID

/** Plays sound channels. [channel] numbers are chosen by [SoundScene]; the backend reports a finished one-shot with [SoundScene.onChannelFinished]. */
interface SoundBackend {
    fun play(channel: Int, soundId: UUID, loop: Boolean, left: Float, right: Float)

    /**
     * Starts a channel with an explicit [nonSpatial] hint (true for worn local HUD sounds that
     * bypass 3D attenuation, binaural HRTF filtering, and OS Spatializer routing). Defaults to
     * delegating to the 5-argument [play] for backward compatibility with stereo-only backends.
     */
    fun play(
        channel: Int,
        soundId: UUID,
        loop: Boolean,
        left: Float,
        right: Float,
        nonSpatial: Boolean,
    ) = play(channel, soundId, loop, left, right)

    fun setVolume(channel: Int, left: Float, right: Float)
    fun stop(channel: Int)

    /**
     * Optional 3D listener pose update (region coordinates, Second Life Z-up).
     * Software binaural HRTF and spatializer backends override this to transform 3D sources into ear space.
     */
    fun setListenerPose(listener: Listener) = Unit

    /** Optional: receives per-channel 3D world and listener-relative coordinates plus attenuated gain. */
    fun setChannelSpatial(channel: Int, spatial: ChannelSpatialState) = Unit

    /**
     * Optional 3D source pose update for a channel (world position, attenuated scalar gain,
     * distance, and listener-relative azimuth/elevation). Default is a no-op for stereo-only backends.
     */
    fun setSourcePose(channel: Int, pose: SpatialSourcePose) = Unit

    /** Optional: suspends backend playback, sensors, and render threads during background pause. */
    fun suspend() = Unit

    /** Optional: resumes backend after a prior [suspend]. */
    fun resume() = Unit
}

/** Where sound data comes from. [request] must be cheap to call repeatedly (it is called every tick for sounds not yet ready). */
interface SoundAssets {
    fun request(soundId: UUID)
    fun isReady(soundId: UUID): Boolean
}

/** Snapshot of an actively playing or telemetry-tracked 3D sound source for UI diagnostics, radar, and 1-tap object muting. */
data class ActiveSoundInfo(
    val objectId: UUID?,
    val ownerId: UUID?,
    val soundId: UUID,
    val label: String,
    val distanceMeters: Float,
    val loudness: Float,
    val looping: Boolean,
    val azimuthRad: Float = 0f,
    val elevationRad: Float = 0f,
    val sourceCategory: SoundSourceCategory = SoundSourceCategory.OBJECT,
    val nonSpatial: Boolean = false,
)

/** High-level emitter category for Sound Explorer filtering. */
enum class SoundSourceCategory {
    AVATAR,
    OBJECT,
}

/** Source filter applied in Sound Explorer. */
enum class SoundExplorerFilter {
    ALL,
    AVATARS,
    OBJECTS,
}

/**
 * Recorded entry in [SoundScene]'s bounded rolling history log, retained after playback ends so
 * residents can inspect, preview locally, locate, or blacklist brief one-shot sounds.
 */
data class SoundHistoryEntry(
    val id: Long,
    val soundId: UUID,
    val objectId: UUID?,
    val ownerId: UUID?,
    val label: String,
    val sourceCategory: SoundSourceCategory,
    val worldPosition: Vec3,
    val distanceMeters: Float,
    val looping: Boolean,
    val active: Boolean,
    val timestampMs: Long,
)

/**
 * Applies source category filtering and optional repeated-asset deduplication (keeping the newest
 * entry per [SoundHistoryEntry.soundId] while preserving active status if any matching instance is
 * currently playing).
 */
fun filterSoundHistory(
    entries: List<SoundHistoryEntry>,
    filter: SoundExplorerFilter = SoundExplorerFilter.ALL,
    deduplicateRepeatedAssets: Boolean = false,
): List<SoundHistoryEntry> {
    val filtered = when (filter) {
        SoundExplorerFilter.ALL -> entries
        SoundExplorerFilter.AVATARS -> entries.filter { it.sourceCategory == SoundSourceCategory.AVATAR }
        SoundExplorerFilter.OBJECTS -> entries.filter { it.sourceCategory == SoundSourceCategory.OBJECT }
    }
    if (!deduplicateRepeatedAssets) return filtered
    val activeSoundIds = HashSet<UUID>()
    for (entry in filtered) {
        if (entry.active) {
            val _ = activeSoundIds.add(entry.soundId)
        }
    }
    val seen = HashSet<UUID>()
    val result = ArrayList<SoundHistoryEntry>(filtered.size)
    for (entry in filtered) {
        if (seen.add(entry.soundId)) {
            result += if (!entry.active && entry.soundId in activeSoundIds) entry.copy(active = true) else entry
        }
    }
    return result
}

/**
 * Decides, several times a second, which sounds are audible and how loud, and drives a [SoundBackend] accordingly.
 *
 * Sources: sounds that objects carry in their updates (looping or play-once), sounds attached by AttachedSound messages, and
 * one-shot triggers. Each is placed in the region (linksets and attachments through their parents), run through
 * [SpatialAudio] against the [Listener], filtered against [mutedIds] and [blacklistedSoundIds], and only the loudest
 * [maxChannels] are played; others are stopped and come back when they are loud enough again.
 */
class SoundScene(
    private val backend: SoundBackend,
    private val assets: SoundAssets,
    private val clock: () -> Long = System::currentTimeMillis,
    var maxChannels: Int = 16,
    private val mutedIds: () -> Set<UUID> = { emptySet() },
    private val blacklistedSoundIds: () -> Set<UUID> = { emptySet() },
    private val maxHistoryEntries: Int = DEFAULT_MAX_HISTORY_ENTRIES,
    private val localAvatarId: () -> UUID? = { null },
    @Volatile var griefGuard: GriefGuardCoordinator? = null,
    private val quarantinedObjectAndOwnerIds: () -> Set<UUID> = { emptySet() },
    private val muteNonHud3dSounds: () -> Boolean = { false },
) {
    /** 0..1, applied on top of everything. */
    @Volatile var masterVolume: Float = 1f

    @Volatile var enabled: Boolean = true

    /**
     * When true, [tick] continues evaluating spatial source poses into [activeSources] even when
     * audio is muted (`!enabled || masterVolume <= 0f`) while not paused, without emitting backend
     * playback ops or requesting `.ogg` sound assets.
     */
    @Volatile var telemetryEnabled: Boolean = false

    private sealed class Key {
        data class Obj(val id: UUID) : Key()
        data class Shot(val n: Long) : Key()
    }
    private class Channel(
        val key: Key,
        val id: Int,
        val soundId: UUID,
        val loop: Boolean,
        val historyEntryId: Long,
        val nonSpatial: Boolean = false,
    )
    private class Shot(
        val n: Long,
        val soundId: UUID,
        val objectId: UUID?,
        val ownerId: UUID?,
        val position: Vec3,
        val gain: Float,
        val createdAt: Long,
    )
    private class Candidate(
        val key: Key,
        val objectId: UUID?,
        val ownerId: UUID?,
        val label: String,
        val sourceCategory: SoundSourceCategory,
        val soundId: UUID,
        val loop: Boolean,
        val worldPosition: Vec3,
        val params: SpatialParams,
        val pose: SpatialSourcePose,
        val nonSpatial: Boolean,
    )

    private class AttachedEntry(
        val event: SoundEvent.Attached,
        val recordedAt: Long,
        var resolvedOnce: Boolean = false,
    )

    private sealed class BackendOp {
        data class ListenerPose(val listener: Listener) : BackendOp()
        data class Stop(val channel: Int) : BackendOp()
        data class Volume(val channel: Int, val left: Float, val right: Float) : BackendOp()
        data class Play(
            val channel: Int,
            val soundId: UUID,
            val loop: Boolean,
            val left: Float,
            val right: Float,
            val nonSpatial: Boolean,
        ) : BackendOp()
        data class Spatial(val channel: Int, val spatial: ChannelSpatialState) : BackendOp()
        data class SourcePose(val channel: Int, val pose: SpatialSourcePose) : BackendOp()
    }

    private val lock = Any()
    private val backendLock = Any()
    private val shots = ArrayList<Shot>()
    private val channels = HashMap<Key, Channel>()
    private val channelKeys = HashMap<Int, Key>()
    private var nextChannel = 1
    private var nextShot = 1L
    private var nextHistoryId = 1L

    /** Play-once object sounds that have already played: object -> sound. Cleared when the object stops carrying that sound. */
    private val playedOnce = HashMap<UUID, UUID>()

    /** Object sounds explicitly stopped by the user: object -> sound. Cleared when the object stops/changes sound or on [stopAll]. */
    private val manuallyStoppedObjectSounds = HashMap<UUID, UUID>()
    private val attached = LinkedHashMap<UUID, AttachedEntry>()
    private val gainChanges = LinkedHashMap<UUID, Float>()
    private val history = ArrayDeque<SoundHistoryEntry>()
    private var paused: Boolean = false

    @Volatile private var _activeSources: List<ActiveSoundInfo> = emptyList()

    @Volatile private var _soundHistory: List<SoundHistoryEntry> = emptyList()

    @Volatile private var knownLocalHudIds: Set<UUID> = emptySet()

    val activeChannels: Int get() = synchronized(lock) { channels.size }
    val activeSources: List<ActiveSoundInfo> get() = _activeSources
    val soundHistory: List<SoundHistoryEntry> get() = _soundHistory
    internal val pendingShotCount: Int get() = synchronized(lock) { shots.size }

    fun onEvent(e: SoundEvent) {
        val blacklisted = blacklistedSoundIds()
        val quarantined = quarantinedObjectAndOwnerIds()
        val muted = mutedIds()
        val canFetchAssets = enabled && masterVolume.coerceIn(0f, 1f) > 0f
        synchronized(lock) {
            when (e) {
                is SoundEvent.Trigger -> {
                    val isHud = e.objectId in knownLocalHudIds
                    val blocked = e.soundId in blacklisted ||
                        e.objectId in muted ||
                        e.objectId in quarantined ||
                        e.ownerId in muted ||
                        e.ownerId in quarantined
                    if (!paused && !blocked && (canFetchAssets || telemetryEnabled)) {
                        val incident = griefGuard?.recordSoundTrigger(
                            objectId = e.objectId,
                            ownerId = e.ownerId,
                            soundId = e.soundId,
                            position = e.position,
                            isLocalHud = isHud,
                        )
                        if (incident == null) {
                            shots += Shot(nextShot++, e.soundId, e.objectId, e.ownerId, e.position, e.gain, clock())
                            if (canFetchAssets) {
                                assets.request(e.soundId)
                            }
                        }
                    }
                }

                is SoundEvent.Attached -> {
                    val _ = gainChanges.remove(e.objectId)
                    val _ = manuallyStoppedObjectSounds.remove(e.objectId)
                    if (e.flags and SoundFlags.STOP != 0) {
                        val _ = attached.remove(e.objectId)
                        val _ = playedOnce.remove(e.objectId)
                    } else {
                        putBounded(attached, e.objectId, AttachedEntry(e, clock()))
                        if (!paused && canFetchAssets && e.soundId !in blacklisted) {
                            assets.request(e.soundId)
                        }
                    }
                }

                is SoundEvent.GainChange -> putBounded(gainChanges, e.objectId, e.gain)

                is SoundEvent.Preload -> {
                    if (!paused && canFetchAssets) {
                        e.soundIds.filterNot { it in blacklisted }.forEach(assets::request)
                    }
                }
            }
        }
    }

    /**
     * Suspends active 3D playback and suppresses sound asset fetches and one-shot accumulation
     * while preserving bounded attached-sound, gain-change, and sound history metadata for foreground resume.
     */
    fun pause() {
        val ops = ArrayList<BackendOp>()
        synchronized(backendLock) {
            synchronized(lock) {
                paused = true
                for (c in channels.values) ops += BackendOp.Stop(c.id)
                channels.clear()
                channelKeys.clear()
                shots.clear()
                _activeSources = emptyList()
                markAllHistoryInactiveLocked()
                publishHistoryLocked()
            }
            dispatchBackendOps(ops)
        }
    }

    /** Resumes 3D sound event handling and allows subsequent [tick] calls to restore active loops. */
    fun resume() {
        synchronized(lock) {
            paused = false
        }
    }

    /** The backend reports a finished one-shot (looped channels never finish on their own). */
    fun onChannelFinished(channel: Int) {
        synchronized(lock) {
            val key = channelKeys.remove(channel) ?: return
            val removed = channels.remove(key)
            if (removed != null) {
                updateHistoryLocked(removed.historyEntryId) { it.copy(active = false) }
                publishHistoryLocked()
            }
        }
    }

    /**
     * Stops active channels and queued playback for [soundId] without clearing the recorded sound
     * history log. Currently playing looping object sounds matching [soundId] remain stopped until
     * the object stops/changes its sound or [stopAll] resets the scene.
     */
    fun stopSound(soundId: UUID) {
        val ops = ArrayList<BackendOp>()
        synchronized(backendLock) {
            synchronized(lock) {
                for (c in channels.values.toList()) {
                    if (c.soundId == soundId) {
                        ops += BackendOp.Stop(c.id)
                        val _ = channels.remove(c.key)
                        val _ = channelKeys.remove(c.id)
                        updateHistoryLocked(c.historyEntryId) { it.copy(active = false) }
                        if (c.key is Key.Obj) {
                            manuallyStoppedObjectSounds[c.key.id] = c.soundId
                        }
                    }
                }
                val _ = shots.removeAll { it.soundId == soundId }
                val attachedIt = attached.entries.iterator()
                while (attachedIt.hasNext()) {
                    if (attachedIt.next().value.event.soundId == soundId) {
                        attachedIt.remove()
                    }
                }
                _activeSources = _activeSources.filterNot { it.soundId == soundId }
                publishHistoryLocked()
            }
            dispatchBackendOps(ops)
        }
    }

    /**
     * Stops all active channels and queued playback without clearing the recorded sound history
     * log. Currently playing looping object sounds remain stopped until the object stops/changes
     * its sound or [stopAll] resets the scene.
     */
    fun stopActiveSounds() {
        val ops = ArrayList<BackendOp>()
        synchronized(backendLock) {
            synchronized(lock) {
                for (c in channels.values) {
                    ops += BackendOp.Stop(c.id)
                    if (c.key is Key.Obj) {
                        manuallyStoppedObjectSounds[c.key.id] = c.soundId
                    }
                }
                channels.clear()
                channelKeys.clear()
                shots.clear()
                attached.clear()
                _activeSources = emptyList()
                markAllHistoryInactiveLocked()
                publishHistoryLocked()
            }
            dispatchBackendOps(ops)
        }
    }

    fun stopAll() {
        val ops = ArrayList<BackendOp>()
        synchronized(backendLock) {
            synchronized(lock) {
                for (c in channels.values) ops += BackendOp.Stop(c.id)
                channels.clear()
                channelKeys.clear()
                shots.clear()
                attached.clear()
                gainChanges.clear()
                playedOnce.clear()
                manuallyStoppedObjectSounds.clear()
                history.clear()
                _activeSources = emptyList()
                _soundHistory = emptyList()
            }
            dispatchBackendOps(ops)
        }
    }

    /** Re-evaluate everything for the current [listener] and [scene]. */
    fun tick(listener: Listener, scene: SceneStore) {
        val ops = ArrayList<BackendOp>()
        synchronized(backendLock) {
            synchronized(lock) {
                val master = masterVolume.coerceIn(0f, 1f)
                val playbackActive = !paused && enabled && master > 0f
                val telemetryOnly = !paused && !playbackActive && telemetryEnabled
                if (!playbackActive && !telemetryOnly) {
                    for (c in channels.values) ops += BackendOp.Stop(c.id)
                    channels.clear()
                    channelKeys.clear()
                    shots.clear()
                    _activeSources = emptyList()
                    markAllHistoryInactiveLocked()
                    publishHistoryLocked()
                } else {
                    if (telemetryOnly) {
                        for (c in channels.values) ops += BackendOp.Stop(c.id)
                        channels.clear()
                        channelKeys.clear()
                        markAllHistoryInactiveLocked()
                    }
                    val effectiveMaster = if (telemetryOnly) 1f else master
                    val now = clock()
                    val muted = mutedIds()
                    val quarantined = quarantinedObjectAndOwnerIds()
                    val blacklisted = blacklistedSoundIds()
                    val panicMuteNonHud = muteNonHud3dSounds()
                    val selfLocalId = localAvatarId()?.let { scene.findByFullId(it)?.localId }
                    val localHudSnapshot = HashSet<UUID>()
                    val wanted = ArrayList<Candidate>()

                    // ---- object sounds: from updates, and from AttachedSound messages for objects whose update names none
                    val seen = HashSet<UUID>()
                    fun consider(o: SimObject, soundId: UUID, loops: Boolean, baseGain: Float, radius: Float) {
                        val id = o.fullId ?: return
                        val _ = seen.add(id)
                        val nonSpatial = isLocalHud(scene, o, selfLocalId)
                        if (nonSpatial) {
                            val _ = localHudSnapshot.add(id)
                        }
                        if (!nonSpatial && panicMuteNonHud) return
                        if (
                            id in muted ||
                            id in quarantined ||
                            (o.ownerId != null && (o.ownerId in muted || o.ownerId in quarantined)) ||
                            soundId in blacklisted
                        ) {
                            return
                        }
                        if (manuallyStoppedObjectSounds[id] == soundId) return
                        val pos = scene.worldTransform(o)?.first ?: return
                        val gain = (gainChanges[id] ?: baseGain)
                        if (!loops && playedOnce[id] == soundId) return
                        if (telemetryOnly) {
                            if (nonSpatial) return
                            val pose = SpatialAudio.computeSourcePose(
                                listener = listener,
                                source = pos,
                                gain = gain,
                                radius = radius,
                                masterVolume = effectiveMaster,
                            ) ?: return
                            val p = SpatialParams(pose.gain, pose.gain, pose.distance, true)
                            val label = o.text?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                                ?: "Object ${id.toString().take(8)}"
                            val category = classifySourceCategory(o, scene, id, o.ownerId)
                            wanted += Candidate(Key.Obj(id), id, o.ownerId, label, category, soundId, loops, pos, p, pose, false)
                            return
                        }
                        val p = if (nonSpatial) {
                            nonSpatialParams(gain, effectiveMaster)
                        } else {
                            scale(SpatialAudio.spatialize(listener, pos, gain, radius), effectiveMaster)
                        }
                        if (!p.audible) return
                        if (!assets.isReady(soundId)) {
                            assets.request(soundId)
                            return
                        }
                        val pose = if (nonSpatial) {
                            SpatialSourcePose(listener.position, p.loudness, 0f, 0f, 0f)
                        } else {
                            SpatialAudio.computeSourcePose(listener, pos, gain, radius, masterVolume = effectiveMaster)
                                ?: SpatialSourcePose(pos, p.loudness, p.distance, 0f, 0f)
                        }
                        val label = o.text?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                            ?: "Object ${id.toString().take(8)}"
                        val category = classifySourceCategory(o, scene, id, o.ownerId)
                        wanted += Candidate(Key.Obj(id), id, o.ownerId, label, category, soundId, loops, pos, p, pose, nonSpatial)
                    }
                    for (o in scene.withSound()) {
                        val s = o.sound ?: continue
                        if (s.stopped) {
                            o.fullId?.let {
                                val _ = playedOnce.remove(it)
                                val _ = manuallyStoppedObjectSounds.remove(it)
                            }
                            continue
                        }
                        consider(o, s.soundId, s.loops, s.gain, s.radius)
                    }
                    val it = attached.entries.iterator()
                    while (it.hasNext()) {
                        val (objId, entry) = it.next()
                        if (objId in seen) {
                            entry.resolvedOnce = true
                            continue
                        }
                        val o = scene.findByFullId(objId)
                        if (o == null) {
                            if (entry.resolvedOnce || now - entry.recordedAt > ATTACHED_WAIT_TIMEOUT_MS) {
                                it.remove()
                                val _ = gainChanges.remove(objId)
                                val _ = playedOnce.remove(objId)
                                val _ = manuallyStoppedObjectSounds.remove(objId)
                            }
                            continue
                        }
                        entry.resolvedOnce = true
                        val a = entry.event
                        consider(o, a.soundId, a.flags and SoundFlags.LOOP != 0, gainChanges[objId] ?: a.gain, o.sound?.radius ?: 0f)
                    }
                    // a play-once or manually stopped sound that went away may play again if it comes back
                    val _ = playedOnce.keys.retainAll(seen)
                    val _ = manuallyStoppedObjectSounds.keys.retainAll(seen)

                    // ---- one-shots
                    val shotIter = shots.iterator()
                    while (shotIter.hasNext()) {
                        val sh = shotIter.next()
                        if (now - sh.createdAt > ONE_SHOT_PATIENCE_MS) {
                            shotIter.remove()
                            continue
                        }
                        if (
                            (sh.objectId != null && (sh.objectId in muted || sh.objectId in quarantined)) ||
                            (sh.ownerId != null && (sh.ownerId in muted || sh.ownerId in quarantined)) ||
                            sh.soundId in blacklisted
                        ) {
                            shotIter.remove()
                            continue
                        }
                        val shObj = sh.objectId?.let { scene.findByFullId(it) }
                        val nonSpatial = isLocalHud(scene, shObj, selfLocalId)
                        if (nonSpatial && sh.objectId != null) {
                            val _ = localHudSnapshot.add(sh.objectId)
                        }
                        if (!nonSpatial && panicMuteNonHud) {
                            shotIter.remove()
                            continue
                        }
                        if (telemetryOnly) {
                            if (nonSpatial) {
                                shotIter.remove()
                                continue
                            }
                            val pose = SpatialAudio.computeSourcePose(
                                listener = listener,
                                source = sh.position,
                                gain = sh.gain,
                                masterVolume = effectiveMaster,
                            )
                            if (pose == null) {
                                shotIter.remove()
                                continue
                            }
                            val p = SpatialParams(pose.gain, pose.gain, pose.distance, true)
                            val label = shObj?.text?.lineSequence()?.firstOrNull()?.trim()?.takeIf(String::isNotEmpty)
                                ?: "Sound ${sh.soundId.toString().take(8)}"
                            val category = classifySourceCategory(shObj, scene, sh.objectId, sh.ownerId)
                            wanted += Candidate(Key.Shot(sh.n), sh.objectId, sh.ownerId, label, category, sh.soundId, false, sh.position, p, pose, false)
                            shotIter.remove()
                            continue
                        }
                        val p = if (nonSpatial) {
                            nonSpatialParams(sh.gain, effectiveMaster)
                        } else {
                            scale(SpatialAudio.spatialize(listener, sh.position, sh.gain), effectiveMaster)
                        }
                        if (!p.audible) {
                            shotIter.remove()
                            continue
                        } // out of earshot when it went off: it never will be audible
                        if (!assets.isReady(sh.soundId)) {
                            assets.request(sh.soundId)
                            continue
                        }
                        val pose = if (nonSpatial) {
                            SpatialSourcePose(listener.position, p.loudness, 0f, 0f, 0f)
                        } else {
                            SpatialAudio.computeSourcePose(listener, sh.position, sh.gain, masterVolume = effectiveMaster)
                                ?: SpatialSourcePose(sh.position, p.loudness, p.distance, 0f, 0f)
                        }
                        val label = shObj?.text?.lineSequence()?.firstOrNull()?.trim()?.takeIf(String::isNotEmpty)
                            ?: "Sound ${sh.soundId.toString().take(8)}"
                        val category = classifySourceCategory(shObj, scene, sh.objectId, sh.ownerId)
                        wanted += Candidate(Key.Shot(sh.n), sh.objectId, sh.ownerId, label, category, sh.soundId, false, sh.position, p, pose, nonSpatial)
                    }

                    knownLocalHudIds = if (localHudSnapshot.isEmpty()) emptySet() else localHudSnapshot

                    // ---- choose the loudest, then reconcile with what is playing
                    val chosen = wanted.sortedByDescending { it.params.loudness }.take(maxChannels)
                    if (!telemetryOnly) {
                        ops += BackendOp.ListenerPose(listener)
                        val chosenKeys = chosen.map { it.key }.toSet()
                        for (c in channels.values.toList()) {
                            if (c.key !in chosenKeys) {
                                ops += BackendOp.Stop(c.id)
                                val _ = channels.remove(c.key)
                                val _ = channelKeys.remove(c.id)
                                updateHistoryLocked(c.historyEntryId) { it.copy(active = false) }
                            }
                        }
                        for (cand in chosen) {
                            val existing = channels[cand.key]
                            if (existing != null && existing.soundId == cand.soundId && existing.nonSpatial == cand.nonSpatial) {
                                ops += BackendOp.Volume(existing.id, cand.params.left, cand.params.right)
                                if (!cand.nonSpatial) {
                                    val spatial = SpatialAudio.channelSpatialState(
                                        listener = listener,
                                        source = cand.worldPosition,
                                        distance = cand.params.distance,
                                        attenuation = cand.params.loudness,
                                    )
                                    ops += BackendOp.Spatial(existing.id, spatial)
                                    ops += BackendOp.SourcePose(existing.id, cand.pose)
                                }
                                updateHistoryLocked(existing.historyEntryId) {
                                    it.copy(
                                        label = cand.label,
                                        worldPosition = cand.worldPosition,
                                        distanceMeters = cand.params.distance,
                                        active = true,
                                    )
                                }
                                continue
                            }
                            if (existing != null) {
                                ops += BackendOp.Stop(existing.id)
                                val _ = channels.remove(cand.key)
                                val _ = channelKeys.remove(existing.id) // the object switched sounds
                                updateHistoryLocked(existing.historyEntryId) { it.copy(active = false) }
                            }
                            val id = nextChannel++
                            val historyEntryId = recordHistoryLocked(
                                soundId = cand.soundId,
                                objectId = cand.objectId,
                                ownerId = cand.ownerId,
                                label = cand.label,
                                sourceCategory = cand.sourceCategory,
                                worldPosition = cand.worldPosition,
                                distanceMeters = cand.params.distance,
                                looping = cand.loop,
                                active = true,
                                timestampMs = now,
                            )
                            val ch = Channel(cand.key, id, cand.soundId, cand.loop, historyEntryId, cand.nonSpatial)
                            channels[cand.key] = ch
                            channelKeys[id] = cand.key
                            ops += BackendOp.Play(id, cand.soundId, cand.loop, cand.params.left, cand.params.right, cand.nonSpatial)
                            if (!cand.nonSpatial) {
                                val spatial = SpatialAudio.channelSpatialState(
                                    listener = listener,
                                    source = cand.worldPosition,
                                    distance = cand.params.distance,
                                    attenuation = cand.params.loudness,
                                )
                                ops += BackendOp.Spatial(id, spatial)
                                ops += BackendOp.SourcePose(id, cand.pose)
                            }
                            when (val k = cand.key) {
                                is Key.Shot -> {
                                    val _ = shots.removeAll { it.n == k.n }
                                }

                                is Key.Obj -> if (!cand.loop) playedOnce[k.id] = cand.soundId
                            }
                        }
                    }
                    _activeSources = chosen.map { c ->
                        ActiveSoundInfo(
                            objectId = c.objectId,
                            ownerId = c.ownerId,
                            soundId = c.soundId,
                            label = c.label,
                            distanceMeters = c.params.distance,
                            loudness = c.params.loudness,
                            looping = c.loop,
                            azimuthRad = c.pose.azimuthRad,
                            elevationRad = c.pose.elevationRad,
                            sourceCategory = c.sourceCategory,
                            nonSpatial = c.nonSpatial,
                        )
                    }
                    publishHistoryLocked()
                }
            }
            dispatchBackendOps(ops)
        }
    }

    private fun classifySourceCategory(
        obj: SimObject?,
        scene: SceneStore,
        objectId: UUID?,
        ownerId: UUID?,
    ): SoundSourceCategory {
        if (obj != null) {
            if (obj.isAvatar || obj.attachmentPoint != 0) return SoundSourceCategory.AVATAR
            var cur: SimObject = obj
            var depth = 0
            while (cur.parentId != 0L && depth++ < MAX_PARENT_DEPTH) {
                val parent = scene.get(cur.parentId) ?: break
                if (parent.isAvatar) return SoundSourceCategory.AVATAR
                cur = parent
            }
            return SoundSourceCategory.OBJECT
        }
        return if (objectId != null && ownerId != null && objectId == ownerId) {
            SoundSourceCategory.AVATAR
        } else {
            SoundSourceCategory.OBJECT
        }
    }

    private fun recordHistoryLocked(
        soundId: UUID,
        objectId: UUID?,
        ownerId: UUID?,
        label: String,
        sourceCategory: SoundSourceCategory,
        worldPosition: Vec3,
        distanceMeters: Float,
        looping: Boolean,
        active: Boolean,
        timestampMs: Long,
    ): Long {
        val entryId = nextHistoryId++
        val entry = SoundHistoryEntry(
            id = entryId,
            soundId = soundId,
            objectId = objectId,
            ownerId = ownerId,
            label = label,
            sourceCategory = sourceCategory,
            worldPosition = worldPosition,
            distanceMeters = distanceMeters,
            looping = looping,
            active = active,
            timestampMs = timestampMs,
        )
        history.addFirst(entry)
        val cap = maxHistoryEntries.coerceAtLeast(1)
        while (history.size > cap) {
            val _ = history.removeLast()
        }
        return entryId
    }

    private fun updateHistoryLocked(
        entryId: Long,
        transform: (SoundHistoryEntry) -> SoundHistoryEntry,
    ) {
        for (index in history.indices) {
            val current = history[index]
            if (current.id == entryId) {
                history[index] = transform(current)
                return
            }
        }
    }

    private fun markAllHistoryInactiveLocked() {
        for (index in history.indices) {
            val current = history[index]
            if (current.active) {
                history[index] = current.copy(active = false)
            }
        }
    }

    private fun publishHistoryLocked() {
        _soundHistory = history.toList()
    }

    private fun dispatchBackendOps(ops: List<BackendOp>) {
        for (op in ops) {
            when (op) {
                is BackendOp.ListenerPose -> backend.setListenerPose(op.listener)
                is BackendOp.Stop -> backend.stop(op.channel)
                is BackendOp.Volume -> backend.setVolume(op.channel, op.left, op.right)
                is BackendOp.Play -> backend.play(op.channel, op.soundId, op.loop, op.left, op.right, op.nonSpatial)
                is BackendOp.Spatial -> backend.setChannelSpatial(op.channel, op.spatial)
                is BackendOp.SourcePose -> backend.setSourcePose(op.channel, op.pose)
            }
        }
    }

    private fun <K, V> putBounded(map: LinkedHashMap<K, V>, key: K, value: V) {
        val _ = map.remove(key)
        map[key] = value
        if (map.size > MAX_METADATA_ENTRIES) {
            val it = map.entries.iterator()
            if (it.hasNext()) {
                val _ = it.next()
                it.remove()
            }
        }
    }

    private fun isLocalHud(scene: SceneStore, obj: SimObject?, selfLocalId: Long?): Boolean {
        if (obj == null || selfLocalId == null) return false
        val attachRoot = scene.attachmentRoot(obj) ?: return false
        return attachRoot.parentId == selfLocalId && AttachmentPoint.isHud(attachRoot.attachmentPoint)
    }

    private fun nonSpatialParams(gain: Float, master: Float): SpatialParams {
        val level = (gain.coerceIn(0f, 1f) * master).coerceIn(0f, 1f)
        return if (level >= 0.002f) {
            SpatialParams(left = level, right = level, distance = 0f, audible = true)
        } else {
            SpatialParams(left = 0f, right = 0f, distance = 0f, audible = false)
        }
    }

    private fun scale(p: SpatialParams, m: Float) = if (m >= 1f) p else p.copy(left = p.left * m, right = p.right * m, audible = p.audible && p.loudness * m >= 0.002f)

    companion object {
        const val ONE_SHOT_PATIENCE_MS = 8_000L
        const val ATTACHED_WAIT_TIMEOUT_MS = 60_000L
        const val MAX_METADATA_ENTRIES = 512
        const val DEFAULT_MAX_HISTORY_ENTRIES = 100
        private const val MAX_PARENT_DEPTH = 8
    }
}

/** Sound happenings the simulator reports, in viewer terms. Positions are region-local metres. */
sealed class SoundEvent {
    /** A one-shot sound at a place (llTriggerSound and friends). */
    data class Trigger(val soundId: UUID, val objectId: UUID, val ownerId: UUID, val position: Vec3, val gain: Float) : SoundEvent()

    /** A sound attached to an object (llPlaySound / llLoopSound); [flags] are [app.linkpoint.core.scene.SoundFlags]. */
    data class Attached(val soundId: UUID, val objectId: UUID, val gain: Float, val flags: Int) : SoundEvent()
    data class GainChange(val objectId: UUID, val gain: Float) : SoundEvent()

    /** Sounds worth fetching before they are triggered. */
    data class Preload(val soundIds: List<UUID>) : SoundEvent()
}
