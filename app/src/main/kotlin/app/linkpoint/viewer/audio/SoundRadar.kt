package app.linkpoint.viewer.audio

import app.linkpoint.core.audio.ActiveSoundInfo
import app.linkpoint.core.audio.Listener
import app.linkpoint.core.audio.SoundSourceCategory
import app.linkpoint.core.audio.SpatialAudio
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.voice.VoiceParticipant
import java.util.UUID

/** Visual classification for a directional blip on the peripheral 3D HUD radar ring. */
enum class SoundRadarBlipKind {
    VOICE,
    AVATAR_SOUND,
    OBJECT_SOUND,
}

/**
 * Listener-relative directional indicator rendered on the peripheral 3D HUD sound & voice radar.
 *
 * - [azimuthRad]: `0` = front (top of ring), `+PI/2` = right, `-PI/2` = left, `±PI` = back.
 * - [elevationRad]: `+PI/2` = above, `-PI/2` = below.
 * - [intensity]: normalized `0..1` signal strength after attenuation and short fade-out decay.
 */
data class SoundRadarBlip(
    val id: String,
    val kind: SoundRadarBlipKind,
    val azimuthRad: Float,
    val elevationRad: Float,
    val distanceMeters: Float,
    val intensity: Float,
    val label: String,
    val sourceId: UUID? = null,
)

/**
 * Merges active 3D sound telemetry ([ActiveSoundInfo]) and active remote voice speakers
 * ([VoiceParticipant]) into a bounded, decayed list of [SoundRadarBlip] entries for the 3D HUD.
 */
internal class SoundRadarTracker(
    private val maxBlips: Int = MAX_RADAR_BLIPS,
    private val oneShotDecayMs: Long = ONE_SHOT_DECAY_MS,
    private val loopDecayMs: Long = LOOP_DECAY_MS,
    private val voiceDecayMs: Long = VOICE_DECAY_MS,
) {
    private class TrackedEntry(
        val blip: SoundRadarBlip,
        val baseIntensity: Float,
        val lastSeenMs: Long,
        val decayMs: Long,
    )

    private val tracked = LinkedHashMap<String, TrackedEntry>()

    fun clear() {
        tracked.clear()
    }

    fun update(
        nowMs: Long,
        listener: Listener,
        activeSources: List<ActiveSoundInfo>,
        voiceParticipants: Map<UUID, VoiceParticipant>,
        scene: SceneStore,
        selfId: UUID?,
        mutedIds: Set<UUID>,
        enabled: Boolean,
    ): List<SoundRadarBlip> {
        if (!enabled) {
            tracked.clear()
            return emptyList()
        }

        val currentIds = HashSet<String>()

        for (info in activeSources) {
            if (info.nonSpatial) continue
            if (info.objectId != null && info.objectId in mutedIds) continue
            if (info.ownerId != null && info.ownerId in mutedIds) continue
            val intensity = info.loudness.coerceIn(0f, 1f)
            if (intensity <= MIN_VISIBLE_INTENSITY) continue
            val key = "sound:${info.objectId ?: info.ownerId ?: info.soundId}:${info.soundId}"
            val kind = when (info.sourceCategory) {
                SoundSourceCategory.AVATAR -> SoundRadarBlipKind.AVATAR_SOUND
                SoundSourceCategory.OBJECT -> SoundRadarBlipKind.OBJECT_SOUND
            }
            val blip = SoundRadarBlip(
                id = key,
                kind = kind,
                azimuthRad = info.azimuthRad,
                elevationRad = info.elevationRad,
                distanceMeters = info.distanceMeters,
                intensity = intensity,
                label = info.label,
                sourceId = info.objectId ?: info.ownerId,
            )
            val decay = if (info.looping) loopDecayMs else oneShotDecayMs
            tracked[key] = TrackedEntry(
                blip = blip,
                baseIntensity = intensity,
                lastSeenMs = nowMs,
                decayMs = decay,
            )
            val _ = currentIds.add(key)
        }

        val voiceBlips = projectVoiceParticipants(
            listener = listener,
            participants = voiceParticipants,
            scene = scene,
            selfId = selfId,
            mutedIds = mutedIds,
        )
        for (blip in voiceBlips) {
            tracked[blip.id] = TrackedEntry(
                blip = blip,
                baseIntensity = blip.intensity,
                lastSeenMs = nowMs,
                decayMs = voiceDecayMs,
            )
            val _ = currentIds.add(blip.id)
        }

        val results = ArrayList<SoundRadarBlip>(tracked.size)
        val iter = tracked.entries.iterator()
        while (iter.hasNext()) {
            val (key, entry) = iter.next()
            val srcId = entry.blip.sourceId
            if (srcId != null && srcId in mutedIds) {
                iter.remove()
                continue
            }
            if (key in currentIds) {
                results += entry.blip
                continue
            }
            val elapsed = (nowMs - entry.lastSeenMs).coerceAtLeast(0L)
            if (entry.decayMs <= 0L || elapsed >= entry.decayMs) {
                iter.remove()
                continue
            }
            val factor = 1f - (elapsed.toFloat() / entry.decayMs.toFloat())
            val decayedIntensity = (entry.baseIntensity * factor).coerceIn(0f, 1f)
            if (decayedIntensity <= MIN_VISIBLE_INTENSITY) {
                iter.remove()
                continue
            }
            results += entry.blip.copy(intensity = decayedIntensity)
        }

        return results
            .sortedWith(
                compareByDescending<SoundRadarBlip> { it.intensity }
                    .thenBy { if (it.kind == SoundRadarBlipKind.VOICE) 0 else 1 },
            )
            .take(maxBlips.coerceAtLeast(1))
    }

    companion object {
        const val MAX_RADAR_BLIPS: Int = 8
        const val ONE_SHOT_DECAY_MS: Long = 1_200L
        const val LOOP_DECAY_MS: Long = 350L
        const val VOICE_DECAY_MS: Long = 600L
        private const val MIN_VOICE_LEVEL: Float = 0.25f
        private const val MIN_VISIBLE_INTENSITY: Float = 0.002f

        /**
         * Projects active remote voice speakers (`speaking == true`, `agentId != selfId`, not in
         * [mutedIds]) into listener-relative [SoundRadarBlip] entries using their world position
         * in [scene].
         */
        fun projectVoiceParticipants(
            listener: Listener,
            participants: Map<UUID, VoiceParticipant>,
            scene: SceneStore,
            selfId: UUID?,
            mutedIds: Set<UUID>,
        ): List<SoundRadarBlip> {
            if (participants.isEmpty()) return emptyList()
            val out = ArrayList<SoundRadarBlip>()
            for (participant in participants.values) {
                if (!participant.speaking) continue
                if (participant.agentId == selfId) continue
                if (participant.agentId in mutedIds) continue
                val avatarObj = scene.findByFullId(participant.agentId) ?: continue
                val worldPos = scene.worldTransform(avatarObj)?.first ?: continue
                val voiceGain = participant.level.coerceIn(MIN_VOICE_LEVEL, 1f)
                val pose = SpatialAudio.computeSourcePose(
                    listener = listener,
                    source = worldPos,
                    gain = voiceGain,
                    masterVolume = 1f,
                ) ?: continue
                val label = avatarObj.text?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: "Avatar ${participant.agentId.toString().take(8)}"
                out += SoundRadarBlip(
                    id = "voice:${participant.agentId}",
                    kind = SoundRadarBlipKind.VOICE,
                    azimuthRad = pose.azimuthRad,
                    elevationRad = pose.elevationRad,
                    distanceMeters = pose.distance,
                    intensity = pose.gain.coerceIn(0f, 1f),
                    label = label,
                    sourceId = participant.agentId,
                )
            }
            return out
        }
    }
}
