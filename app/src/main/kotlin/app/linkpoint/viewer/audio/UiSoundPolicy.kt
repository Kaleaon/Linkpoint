package app.linkpoint.viewer.audio

import java.util.EnumMap
import java.util.UUID

/**
 * Pure-Kotlin category-routed policy that decides whether a local UI/world sound effect should play.
 *
 * Enforces global [AudioSettings.uiSoundsOn], per-category mute flags, Do Not Disturb,
 * muted sender filtering, and per-category debounce cooldowns so rapid chat bursts do not overlap
 * [android.media.AudioTrack] instances.
 */
class UiSoundPolicy(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val cooldownsMs: Map<UiSoundCategory, Long> = DEFAULT_COOLDOWNS_MS,
) {
    private val lock = Any()
    private val lastPlayedAtMs = EnumMap<UiSoundCategory, Long>(UiSoundCategory::class.java)

    /**
     * Non-mutating check that returns `true` when [effect] passes all mute, DND, sender, and
     * cooldown checks without recording a playback timestamp. Call [recordPlayed] after playback
     * is accepted.
     */
    fun canPlay(
        effect: UiSoundEffect,
        settings: AudioSettings,
        doNotDisturb: Boolean = false,
        respectDoNotDisturb: Boolean = true,
        senderId: UUID? = null,
        mutedIds: Set<UUID> = emptySet(),
    ): Boolean {
        if (!passesStaticGates(effect, settings, doNotDisturb, respectDoNotDisturb, senderId, mutedIds)) {
            return false
        }
        val cooldownMs = cooldownsMs[effect.category] ?: 0L
        if (cooldownMs <= 0L) {
            return true
        }
        return synchronized(lock) {
            val now = clockMs()
            val last = lastPlayedAtMs[effect.category]
            last == null || now - last >= cooldownMs
        }
    }

    /**
     * Records a successful playback timestamp for [category] so subsequent bursts within its
     * cooldown window are debounced.
     */
    fun recordPlayed(category: UiSoundCategory) {
        val cooldownMs = cooldownsMs[category] ?: 0L
        if (cooldownMs <= 0L) return
        synchronized(lock) {
            lastPlayedAtMs[category] = clockMs()
        }
    }

    /**
     * Returns `true` when [effect] passes all mute, DND, sender, and cooldown checks, recording
     * the playback timestamp for [UiSoundEffect.category] when allowed.
     */
    fun shouldPlay(
        effect: UiSoundEffect,
        settings: AudioSettings,
        doNotDisturb: Boolean = false,
        respectDoNotDisturb: Boolean = true,
        senderId: UUID? = null,
        mutedIds: Set<UUID> = emptySet(),
    ): Boolean {
        if (!passesStaticGates(effect, settings, doNotDisturb, respectDoNotDisturb, senderId, mutedIds)) {
            return false
        }
        val cooldownMs = cooldownsMs[effect.category] ?: 0L
        if (cooldownMs <= 0L) {
            return true
        }
        return synchronized(lock) {
            val now = clockMs()
            val last = lastPlayedAtMs[effect.category]
            if (last != null && now - last < cooldownMs) {
                false
            } else {
                lastPlayedAtMs[effect.category] = now
                true
            }
        }
    }

    private fun passesStaticGates(
        effect: UiSoundEffect,
        settings: AudioSettings,
        doNotDisturb: Boolean,
        respectDoNotDisturb: Boolean,
        senderId: UUID?,
        mutedIds: Set<UUID>,
    ): Boolean {
        if (settings.effectiveCategoryVolume(effect.category) <= MIN_AUDIBLE_VOLUME) {
            return false
        }
        if (respectDoNotDisturb && doNotDisturb) {
            return false
        }
        if (senderId != null && senderId in mutedIds) {
            return false
        }
        return true
    }

    /** Clears recorded per-category cooldown timestamps (e.g. on disconnect or logout). */
    fun resetCooldowns() {
        synchronized(lock) {
            lastPlayedAtMs.clear()
        }
    }

    companion object {
        const val MIN_AUDIBLE_VOLUME = 0.001f
        const val CHAT_COOLDOWN_MS = 1_200L
        const val IM_AND_GROUPS_COOLDOWN_MS = 1_200L
        const val INVENTORY_AND_COMMERCE_COOLDOWN_MS = 600L
        const val WORLD_EVENTS_COOLDOWN_MS = 500L

        val DEFAULT_COOLDOWNS_MS: Map<UiSoundCategory, Long> = mapOf(
            UiSoundCategory.CHAT to CHAT_COOLDOWN_MS,
            UiSoundCategory.IM_AND_GROUPS to IM_AND_GROUPS_COOLDOWN_MS,
            UiSoundCategory.INVENTORY_AND_COMMERCE to INVENTORY_AND_COMMERCE_COOLDOWN_MS,
            UiSoundCategory.WORLD_EVENTS to WORLD_EVENTS_COOLDOWN_MS,
            UiSoundCategory.CAMERA_AND_UI to 0L,
        )
    }
}
