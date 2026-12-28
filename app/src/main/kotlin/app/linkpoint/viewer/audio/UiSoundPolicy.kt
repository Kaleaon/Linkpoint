package app.linkpoint.viewer.audio

import java.util.EnumMap
import java.util.UUID

/**
 * Isolated debounce bucket for [UiSoundPolicy] so high-priority alerts (`KEYWORD_ALERT`,
 * `DEBIT_ALERT`, `ALERT`, `PRIVATE_IM`, `MCP_APPROVAL`) never share cooldown windows with
 * lower-priority traffic (`LOCAL_CHAT`, `IM_AND_GROUPS`, `RADAR_ALERT`) while preserving the five
 * user-facing [UiSoundCategory] settings.
 */
enum class UiSoundCooldownBucket(val category: UiSoundCategory) {
    LOCAL_CHAT(UiSoundCategory.CHAT),
    PRIVATE_IM(UiSoundCategory.IM_AND_GROUPS),
    IM_AND_GROUPS(UiSoundCategory.IM_AND_GROUPS),
    INVENTORY_AND_COMMERCE(UiSoundCategory.INVENTORY_AND_COMMERCE),
    WORLD_EVENTS(UiSoundCategory.WORLD_EVENTS),
    RADAR_ALERT(UiSoundCategory.WORLD_EVENTS),
    ALERT(UiSoundCategory.WORLD_EVENTS),
    DEBIT_ALERT(UiSoundCategory.WORLD_EVENTS),
    KEYWORD_ALERT(UiSoundCategory.WORLD_EVENTS),
    MCP_APPROVAL(UiSoundCategory.WORLD_EVENTS),
    EVENT_REMINDER(UiSoundCategory.WORLD_EVENTS),
    CAMERA_AND_UI(UiSoundCategory.CAMERA_AND_UI),
    ;

    companion object {
        fun defaultFor(effect: UiSoundEffect): UiSoundCooldownBucket = when (effect) {
            UiSoundEffect.CHAT_MESSAGE -> LOCAL_CHAT

            UiSoundEffect.IM_RECEIVED,
            UiSoundEffect.GROUP_NOTICE,
            -> IM_AND_GROUPS

            UiSoundEffect.OFFER_RECEIVED,
            UiSoundEffect.PAYMENT,
            UiSoundEffect.INVENTORY_UNPACKED,
            -> INVENTORY_AND_COMMERCE

            UiSoundEffect.TELEPORT,
            UiSoundEffect.FRIEND_ONLINE,
            -> WORLD_EVENTS

            UiSoundEffect.ALERT -> ALERT

            UiSoundEffect.KEYWORD_ALERT -> KEYWORD_ALERT

            UiSoundEffect.SNAPSHOT_SHUTTER -> CAMERA_AND_UI
        }

        fun defaultFor(category: UiSoundCategory): UiSoundCooldownBucket = when (category) {
            UiSoundCategory.CHAT -> LOCAL_CHAT
            UiSoundCategory.IM_AND_GROUPS -> IM_AND_GROUPS
            UiSoundCategory.INVENTORY_AND_COMMERCE -> INVENTORY_AND_COMMERCE
            UiSoundCategory.WORLD_EVENTS -> WORLD_EVENTS
            UiSoundCategory.CAMERA_AND_UI -> CAMERA_AND_UI
        }
    }
}

/**
 * Pure-Kotlin category-routed policy that decides whether a local UI/world sound effect should play.
 *
 * Enforces global [AudioSettings.uiSoundsOn], per-category mute flags (with [UiSoundEffect.KEYWORD_ALERT]
 * bypassing the `WORLD_EVENTS` category mute), Do Not Disturb, muted sender filtering, and isolated
 * per-bucket debounce cooldowns so rapid chat bursts do not overlap [android.media.AudioTrack]
 * instances or suppress higher-priority alerts.
 */
class UiSoundPolicy(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val cooldownsMs: Map<UiSoundCategory, Long> = DEFAULT_COOLDOWNS_MS,
) {
    private val lock = Any()
    private val lastPlayedAtMs = EnumMap<UiSoundCooldownBucket, Long>(UiSoundCooldownBucket::class.java)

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
        cooldownBucket: UiSoundCooldownBucket = UiSoundCooldownBucket.defaultFor(effect),
    ): Boolean {
        if (!passesStaticGates(effect, settings, doNotDisturb, respectDoNotDisturb, senderId, mutedIds)) {
            return false
        }
        val cooldownMs = cooldownsMs[cooldownBucket.category] ?: 0L
        if (cooldownMs <= 0L) {
            return true
        }
        return synchronized(lock) {
            val now = clockMs()
            val last = lastPlayedAtMs[cooldownBucket]
            last == null || now - last >= cooldownMs
        }
    }

    /**
     * Records a successful playback timestamp for [bucket] so subsequent bursts within its
     * cooldown window are debounced.
     */
    fun recordPlayed(bucket: UiSoundCooldownBucket) {
        val cooldownMs = cooldownsMs[bucket.category] ?: 0L
        if (cooldownMs <= 0L) return
        synchronized(lock) {
            lastPlayedAtMs[bucket] = clockMs()
        }
    }

    /**
     * Records a successful playback timestamp for [category]'s default cooldown bucket.
     */
    fun recordPlayed(category: UiSoundCategory) {
        recordPlayed(UiSoundCooldownBucket.defaultFor(category))
    }

    /**
     * Returns `true` when [effect] passes all mute, DND, sender, and cooldown checks, recording
     * the playback timestamp for [cooldownBucket] when allowed.
     */
    fun shouldPlay(
        effect: UiSoundEffect,
        settings: AudioSettings,
        doNotDisturb: Boolean = false,
        respectDoNotDisturb: Boolean = true,
        senderId: UUID? = null,
        mutedIds: Set<UUID> = emptySet(),
        cooldownBucket: UiSoundCooldownBucket = UiSoundCooldownBucket.defaultFor(effect),
    ): Boolean {
        if (!passesStaticGates(effect, settings, doNotDisturb, respectDoNotDisturb, senderId, mutedIds)) {
            return false
        }
        val cooldownMs = cooldownsMs[cooldownBucket.category] ?: 0L
        if (cooldownMs <= 0L) {
            return true
        }
        return synchronized(lock) {
            val now = clockMs()
            val last = lastPlayedAtMs[cooldownBucket]
            if (last != null && now - last < cooldownMs) {
                false
            } else {
                lastPlayedAtMs[cooldownBucket] = now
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
        val effectiveVolume = if (effect == UiSoundEffect.KEYWORD_ALERT) {
            settings.effectiveUiVolume
        } else {
            settings.effectiveCategoryVolume(effect.category)
        }
        if (effectiveVolume <= MIN_AUDIBLE_VOLUME) {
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

    /** Clears recorded per-bucket cooldown timestamps (e.g. on disconnect or logout). */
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
