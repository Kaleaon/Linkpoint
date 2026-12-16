package app.linkpoint.core.audio

import app.linkpoint.core.scene.AttachmentPoint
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

/** Snapshot of an actively playing 3D sound source for UI diagnostics and 1-tap object muting. */
data class ActiveSoundInfo(
    val objectId: UUID?,
    val ownerId: UUID?,
    val soundId: UUID,
    val label: String,
    val distanceMeters: Float,
    val loudness: Float,
    val looping: Boolean,
)

/**
 * Decides, several times a second, which sounds are audible and how loud, and drives a [SoundBackend] accordingly.
 *
 * Sources: sounds that objects carry in their updates (looping or play-once), sounds attached by AttachedSound messages, and
 * one-shot triggers. Each is placed in the region (linksets and attachments through their parents), run through
 * [SpatialAudio] against the [Listener], filtered against [mutedIds], and only the loudest [maxChannels] are played;
 * others are stopped and come back when they are loud enough again.
 */
class SoundScene(
    private val backend: SoundBackend,
    private val assets: SoundAssets,
    private val clock: () -> Long = System::currentTimeMillis,
    var maxChannels: Int = 16,
    private val mutedIds: () -> Set<UUID> = { emptySet() },
    private val localAvatarId: () -> UUID? = { null },
) {
    /** 0..1, applied on top of everything. */
    @Volatile var masterVolume: Float = 1f

    @Volatile var enabled: Boolean = true

    private sealed class Key {
        data class Obj(val id: UUID) : Key()
        data class Shot(val n: Long) : Key()
    }
    private class Channel(
        val key: Key,
        val id: Int,
        val soundId: UUID,
        val loop: Boolean,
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

    /** Play-once object sounds that have already played: object -> sound. Cleared when the object stops carrying that sound. */
    private val playedOnce = HashMap<UUID, UUID>()
    private val attached = LinkedHashMap<UUID, AttachedEntry>()
    private val gainChanges = LinkedHashMap<UUID, Float>()
    private var paused: Boolean = false

    @Volatile private var _activeSources: List<ActiveSoundInfo> = emptyList()

    val activeChannels: Int get() = synchronized(lock) { channels.size }
    val activeSources: List<ActiveSoundInfo> get() = _activeSources
    internal val pendingShotCount: Int get() = synchronized(lock) { shots.size }

    fun onEvent(e: SoundEvent) {
        synchronized(lock) {
            when (e) {
                is SoundEvent.Trigger -> {
                    if (!paused) {
                        shots += Shot(nextShot++, e.soundId, e.objectId, e.ownerId, e.position, e.gain, clock())
                        assets.request(e.soundId)
                    }
                }

                is SoundEvent.Attached -> {
                    val _ = gainChanges.remove(e.objectId)
                    if (e.flags and SoundFlags.STOP != 0) {
                        val _ = attached.remove(e.objectId)
                        val _ = playedOnce.remove(e.objectId)
                    } else {
                        putBounded(attached, e.objectId, AttachedEntry(e, clock()))
                        if (!paused) {
                            assets.request(e.soundId)
                        }
                    }
                }

                is SoundEvent.GainChange -> putBounded(gainChanges, e.objectId, e.gain)

                is SoundEvent.Preload -> {
                    if (!paused) {
                        e.soundIds.forEach(assets::request)
                    }
                }
            }
        }
    }

    /**
     * Suspends active 3D playback and suppresses sound asset fetches and one-shot accumulation
     * while preserving bounded attached-sound and gain-change metadata for foreground resume.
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
            channels.remove(key)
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
                _activeSources = emptyList()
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
                if (paused || !enabled || master <= 0f) {
                    for (c in channels.values) ops += BackendOp.Stop(c.id)
                    channels.clear()
                    channelKeys.clear()
                    shots.clear()
                    _activeSources = emptyList()
                } else {
                    val now = clock()
                    val muted = mutedIds()
                    val selfLocalId = localAvatarId()?.let { scene.findByFullId(it)?.localId }
                    val wanted = ArrayList<Candidate>()

                    // ---- object sounds: from updates, and from AttachedSound messages for objects whose update names none
                    val seen = HashSet<UUID>()
                    fun consider(o: SimObject, soundId: UUID, loops: Boolean, baseGain: Float, radius: Float) {
                        val id = o.fullId ?: return
                        seen += id
                        if (id in muted || (o.ownerId != null && o.ownerId in muted)) return
                        val pos = scene.worldTransform(o)?.first ?: return
                        val gain = (gainChanges[id] ?: baseGain)
                        if (!loops && playedOnce[id] == soundId) return
                        val nonSpatial = isLocalHud(scene, o, selfLocalId)
                        val p = if (nonSpatial) {
                            nonSpatialParams(gain, master)
                        } else {
                            scale(SpatialAudio.spatialize(listener, pos, gain, radius), master)
                        }
                        if (!p.audible) return
                        if (!assets.isReady(soundId)) {
                            assets.request(soundId)
                            return
                        }
                        val pose = if (nonSpatial) {
                            SpatialSourcePose(listener.position, p.loudness, 0f, 0f, 0f)
                        } else {
                            SpatialAudio.computeSourcePose(listener, pos, gain, radius, masterVolume = master)
                                ?: SpatialSourcePose(pos, p.loudness, p.distance, 0f, 0f)
                        }
                        val label = o.text?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                            ?: "Object ${id.toString().take(8)}"
                        wanted += Candidate(Key.Obj(id), id, o.ownerId, label, soundId, loops, pos, p, pose, nonSpatial)
                    }
                    for (o in scene.withSound()) {
                        val s = o.sound ?: continue
                        if (s.stopped) {
                            o.fullId?.let { playedOnce.remove(it) }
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
                                gainChanges.remove(objId)
                                playedOnce.remove(objId)
                            }
                            continue
                        }
                        entry.resolvedOnce = true
                        val a = entry.event
                        consider(o, a.soundId, a.flags and SoundFlags.LOOP != 0, gainChanges[objId] ?: a.gain, o.sound?.radius ?: 0f)
                    }
                    // a play-once sound that went away may play again if it comes back
                    playedOnce.keys.retainAll(seen)

                    // ---- one-shots
                    val shotIter = shots.iterator()
                    while (shotIter.hasNext()) {
                        val sh = shotIter.next()
                        if (now - sh.createdAt > ONE_SHOT_PATIENCE_MS) {
                            shotIter.remove()
                            continue
                        }
                        if ((sh.objectId != null && sh.objectId in muted) || (sh.ownerId != null && sh.ownerId in muted)) {
                            shotIter.remove()
                            continue
                        }
                        val shObj = sh.objectId?.let { scene.findByFullId(it) }
                        val nonSpatial = isLocalHud(scene, shObj, selfLocalId)
                        val p = if (nonSpatial) {
                            nonSpatialParams(sh.gain, master)
                        } else {
                            scale(SpatialAudio.spatialize(listener, sh.position, sh.gain), master)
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
                            SpatialAudio.computeSourcePose(listener, sh.position, sh.gain, masterVolume = master)
                                ?: SpatialSourcePose(sh.position, p.loudness, p.distance, 0f, 0f)
                        }
                        val label = shObj?.text?.lineSequence()?.firstOrNull()?.trim()?.takeIf(String::isNotEmpty)
                            ?: "Sound ${sh.soundId.toString().take(8)}"
                        wanted += Candidate(Key.Shot(sh.n), sh.objectId, sh.ownerId, label, sh.soundId, false, sh.position, p, pose, nonSpatial)
                    }

                    // ---- choose the loudest, then reconcile with what is playing
                    ops += BackendOp.ListenerPose(listener)
                    val chosen = wanted.sortedByDescending { it.params.loudness }.take(maxChannels)
                    val chosenKeys = chosen.map { it.key }.toSet()
                    for (c in channels.values.toList()) {
                        if (c.key !in chosenKeys) {
                            ops += BackendOp.Stop(c.id)
                            channels.remove(c.key)
                            channelKeys.remove(c.id)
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
                            continue
                        }
                        if (existing != null) {
                            ops += BackendOp.Stop(existing.id)
                            channels.remove(cand.key)
                            channelKeys.remove(existing.id) // the object switched sounds
                        }
                        val id = nextChannel++
                        val ch = Channel(cand.key, id, cand.soundId, cand.loop, cand.nonSpatial)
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
                            is Key.Shot -> shots.removeAll { it.n == k.n }
                            is Key.Obj -> if (!cand.loop) playedOnce[k.id] = cand.soundId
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
                        )
                    }
                }
            }
            dispatchBackendOps(ops)
        }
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
    }
}
