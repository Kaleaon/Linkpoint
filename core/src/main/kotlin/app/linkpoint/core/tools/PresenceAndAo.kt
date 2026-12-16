package app.linkpoint.core.tools

import app.linkpoint.core.model.InventoryItem
import java.util.UUID
import kotlin.random.Random

/**
 * Resident online presence state mirrored to the simulator (`AgentControl.AWAY` + standard SL
 * Away/Busy built-in animations) and used to trigger rate-limited IM auto-responses.
 */
enum class PresenceStatus(val label: String, val shortLabel: String) {
    ONLINE("Online", "Online"),
    AWAY("Away", "Away"),
    BUSY("Busy (Do Not Disturb)", "Busy"),
    ;

    companion object {
        /** Standard Second Life built-in Away animation UUID (`ANIM_AGENT_AWAY`). */
        val AWAY_ANIM_ID: UUID = UUID.fromString("fd037134-85d4-f241-72c6-4f42164fedee")

        /** Standard Second Life built-in Busy animation UUID (`ANIM_AGENT_BUSY`). */
        val BUSY_ANIM_ID: UUID = UUID.fromString("efcf670c-2d18-8128-973a-034ebc806b67")

        fun fromKey(raw: String?): PresenceStatus = entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: ONLINE
    }
}

/** Editable presence configuration persisted locally. */
data class PresenceConfig(
    val status: PresenceStatus = PresenceStatus.ONLINE,
    val awayMessage: String = DEFAULT_AWAY_MESSAGE,
    val busyMessage: String = DEFAULT_BUSY_MESSAGE,
    val busyAutoDeclineTp: Boolean = true,
    val busyAutoDeclineInventory: Boolean = true,
    val autoAwayTimeoutSeconds: Int = DEFAULT_AUTO_AWAY_TIMEOUT_SECONDS,
    val autoAwayOnBackground: Boolean = false,
    val autoResponseEnabled: Boolean = false,
    val autoResponseMessage: String = DEFAULT_AUTO_RESPONSE_MESSAGE,
    val autoResponseNonFriendsEnabled: Boolean = false,
    val autoResponseNonFriendsMessage: String = DEFAULT_AUTO_RESPONSE_NON_FRIENDS_MESSAGE,
    val autoResponseMutedEnabled: Boolean = false,
    val autoResponseMutedMessage: String = DEFAULT_AUTO_RESPONSE_MUTED_MESSAGE,
) {
    fun normalizedAutoAwayTimeoutSeconds(): Int = autoAwayTimeoutSeconds.coerceIn(0, MAX_AUTO_AWAY_TIMEOUT_SECONDS)

    fun activeAutoReplyText(): String? = when (status) {
        PresenceStatus.ONLINE -> if (autoResponseEnabled) {
            autoResponseMessage.trim().ifBlank { DEFAULT_AUTO_RESPONSE_MESSAGE }
        } else {
            null
        }

        PresenceStatus.AWAY -> awayMessage.trim().ifBlank { DEFAULT_AWAY_MESSAGE }

        PresenceStatus.BUSY -> busyMessage.trim().ifBlank { DEFAULT_BUSY_MESSAGE }
    }

    companion object {
        const val DEFAULT_AWAY_MESSAGE = "I am currently away from my device and will reply when I return."
        const val DEFAULT_BUSY_MESSAGE = "I am in Busy mode right now and cannot respond to messages."
        const val DEFAULT_AUTO_RESPONSE_MESSAGE =
            "I am currently online, but using auto-response and will reply when available."
        const val DEFAULT_AUTO_RESPONSE_NON_FRIENDS_MESSAGE =
            "I am currently only responding to friends and will reply when available."
        const val DEFAULT_AUTO_RESPONSE_MUTED_MESSAGE =
            "You have been muted and your messages are not being received."
        const val DEFAULT_AUTO_AWAY_TIMEOUT_SECONDS = 0
        const val MAX_AUTO_AWAY_TIMEOUT_SECONDS = 86_400
        val AUTO_AWAY_TIMEOUT_PRESETS_SECONDS: List<Int> = listOf(0, 60, 300, 600, 900, 1800)
    }
}

/**
 * Pure, JVM-testable inactivity tracker that tracks app foreground state and distinguishes
 * background-triggered automatic Away, inactivity-triggered automatic Away, and manual
 * Away or Busy selections.
 */
class PresenceInactivityTracker(
    initialActivityMs: Long = 0L,
    initialInForeground: Boolean = true,
) {
    var lastActivityMs: Long = initialActivityMs
        private set

    var inForeground: Boolean = initialInForeground
        private set

    var autoAwayActive: Boolean = false
        private set

    var backgroundAutoAwayActive: Boolean = false
        private set

    fun reset(nowMs: Long, inForeground: Boolean = this.inForeground) {
        lastActivityMs = nowMs
        this.inForeground = inForeground
        autoAwayActive = false
        backgroundAutoAwayActive = false
    }

    /** Updates tracked foreground visibility without triggering a status transition. */
    fun setForeground(inForeground: Boolean) {
        this.inForeground = inForeground
    }

    /**
     * Records user interaction or input. Always updates [lastActivityMs]. Restores
     * [PresenceStatus.ONLINE] only if automatic Away was active and not held by background
     * auto-away while the app remains backgrounded; manual Away and manual Busy are never cleared.
     */
    fun recordActivity(nowMs: Long, currentStatus: PresenceStatus): PresenceStatus? {
        lastActivityMs = nowMs
        if (!autoAwayActive) return null
        if (!inForeground && backgroundAutoAwayActive) return null
        autoAwayActive = false
        backgroundAutoAwayActive = false
        return if (currentStatus == PresenceStatus.AWAY) PresenceStatus.ONLINE else null
    }

    /**
     * Handles the app entering the foreground. Records foreground activity and restores
     * [PresenceStatus.ONLINE] if any automatic Away (background or inactivity) was active;
     * manual Away and manual Busy are never cleared.
     */
    fun onForegrounded(nowMs: Long, currentStatus: PresenceStatus): PresenceStatus? {
        inForeground = true
        return recordActivity(nowMs, currentStatus)
    }

    /** Records an explicit manual presence selection, clearing any automatic-Away flags. */
    fun onManualStatusSelected(status: PresenceStatus, nowMs: Long) {
        autoAwayActive = false
        backgroundAutoAwayActive = false
        lastActivityMs = nowMs
    }

    /**
     * Handles the app entering the background. Marks [inForeground] false and evaluates whether
     * background auto-away should activate.
     */
    fun onBackgrounded(config: PresenceConfig, currentStatus: PresenceStatus, nowMs: Long): PresenceStatus? {
        inForeground = false
        return evaluateBackgroundAutoAway(config, currentStatus, nowMs)
    }

    /**
     * Evaluates whether background auto-away should be active given the current foreground state
     * and [PresenceConfig.autoAwayOnBackground]. Safe to invoke on reconnect recovery or config
     * updates without affecting manual Away or Busy selections.
     */
    fun evaluateBackgroundAutoAway(
        config: PresenceConfig,
        currentStatus: PresenceStatus,
        nowMs: Long,
    ): PresenceStatus? {
        if (inForeground || !config.autoAwayOnBackground) return null
        if (currentStatus == PresenceStatus.AWAY && autoAwayActive) {
            backgroundAutoAwayActive = true
            return null
        }
        if (currentStatus != PresenceStatus.ONLINE) return null
        autoAwayActive = true
        backgroundAutoAwayActive = true
        return PresenceStatus.AWAY
    }

    /** Elapsed inactivity in milliseconds since [lastActivityMs], clamped at 0 for clock jitter. */
    fun elapsedInactivityMs(nowMs: Long): Long = (nowMs - lastActivityMs).coerceAtLeast(0L)

    /**
     * Remaining milliseconds before automatic Away triggers, or `null` if auto-away is disabled
     * or the resident is not currently [PresenceStatus.ONLINE].
     */
    fun remainingTimeoutMs(config: PresenceConfig, currentStatus: PresenceStatus, nowMs: Long): Long? {
        if (currentStatus != PresenceStatus.ONLINE) return null
        val timeoutSeconds = config.normalizedAutoAwayTimeoutSeconds()
        if (timeoutSeconds <= 0) return null
        val timeoutMs = timeoutSeconds.toLong() * 1_000L
        return (timeoutMs - elapsedInactivityMs(nowMs)).coerceAtLeast(0L)
    }

    /**
     * Evaluates whether inactivity has exceeded [PresenceConfig.autoAwayTimeoutSeconds]. Returns
     * [PresenceStatus.AWAY] when the threshold is reached while [PresenceStatus.ONLINE].
     */
    fun evaluateTimeout(config: PresenceConfig, currentStatus: PresenceStatus, nowMs: Long): PresenceStatus? {
        val remaining = remainingTimeoutMs(config, currentStatus, nowMs) ?: return null
        if (remaining > 0L) return null
        autoAwayActive = true
        backgroundAutoAwayActive = false
        return PresenceStatus.AWAY
    }
}

/** Autoresponse mode matched by [PresenceAutoReplyPolicy.evaluateReply], ordered by precedence. */
enum class PresenceAutoReplyMode(val label: String) {
    MUTED("Muted"),
    BUSY("Busy"),
    AWAY("Away"),
    AUTO_RESPONSE("Auto-Response"),
    NON_FRIEND("Non-Friend"),
}

/** Typed autoresponse decision returned by [PresenceAutoReplyPolicy.evaluateReply]. */
data class PresenceAutoReplyDecision(
    val mode: PresenceAutoReplyMode,
    val message: String,
)

/**
 * Pure, JVM-testable loop-safe IM auto-responder rate limiter.
 * Sends at most one auto-response per unique sender within [cooldownMs] (default 10 minutes),
 * and suppresses replies to self, group messages, system/object IMs, or other auto-responses.
 */
class PresenceAutoReplyPolicy(
    val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
) {
    private val lastRepliedBySender = LinkedHashMap<UUID, Long>()

    fun clearHistory() {
        lastRepliedBySender.clear()
    }

    /**
     * Returns the matched [PresenceAutoReplyDecision] to send for an incoming IM, or `null` if no
     * auto-reply should be sent.
     *
     * Precedence order:
     * 1. Muted (when [isMuted] is true: sends muted reply if enabled, otherwise suppresses all replies)
     * 2. Busy ([PresenceStatus.BUSY])
     * 3. Away ([PresenceStatus.AWAY])
     * 4. Standalone Autoresponse ([PresenceConfig.autoResponseEnabled])
     * 5. Non-friend Autoresponse ([PresenceConfig.autoResponseNonFriendsEnabled] when `!isFriend`)
     */
    fun evaluateReply(
        config: PresenceConfig,
        senderId: UUID,
        selfId: UUID?,
        fromGroup: Boolean,
        isStandardAgentIm: Boolean,
        nowMs: Long,
        isFriend: Boolean = false,
        isMuted: Boolean = false,
    ): PresenceAutoReplyDecision? {
        if (!isStandardAgentIm || fromGroup) return null
        if (senderId == UUID(0, 0) || senderId == selfId) return null

        val decision = when {
            isMuted -> if (config.autoResponseMutedEnabled) {
                PresenceAutoReplyDecision(
                    mode = PresenceAutoReplyMode.MUTED,
                    message = config.autoResponseMutedMessage.trim()
                        .ifBlank { PresenceConfig.DEFAULT_AUTO_RESPONSE_MUTED_MESSAGE },
                )
            } else {
                null
            }

            config.status == PresenceStatus.BUSY -> PresenceAutoReplyDecision(
                mode = PresenceAutoReplyMode.BUSY,
                message = config.busyMessage.trim().ifBlank { PresenceConfig.DEFAULT_BUSY_MESSAGE },
            )

            config.status == PresenceStatus.AWAY -> PresenceAutoReplyDecision(
                mode = PresenceAutoReplyMode.AWAY,
                message = config.awayMessage.trim().ifBlank { PresenceConfig.DEFAULT_AWAY_MESSAGE },
            )

            config.autoResponseEnabled -> PresenceAutoReplyDecision(
                mode = PresenceAutoReplyMode.AUTO_RESPONSE,
                message = config.autoResponseMessage.trim()
                    .ifBlank { PresenceConfig.DEFAULT_AUTO_RESPONSE_MESSAGE },
            )

            config.autoResponseNonFriendsEnabled && !isFriend -> PresenceAutoReplyDecision(
                mode = PresenceAutoReplyMode.NON_FRIEND,
                message = config.autoResponseNonFriendsMessage.trim()
                    .ifBlank { PresenceConfig.DEFAULT_AUTO_RESPONSE_NON_FRIENDS_MESSAGE },
            )

            else -> null
        } ?: return null

        val prev = lastRepliedBySender[senderId]
        if (prev != null && (nowMs - prev) in 0L until cooldownMs) {
            return null
        }
        lastRepliedBySender[senderId] = nowMs
        if (lastRepliedBySender.size > MAX_TRACKED_SENDERS) {
            val iter = lastRepliedBySender.entries.iterator()
            if (iter.hasNext()) {
                checkNotNull(iter.next())
                iter.remove()
            }
        }
        return decision
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS: Long = 10L * 60L * 1_000L
        private const val MAX_TRACKED_SENDERS = 256
    }
}

/** Avatar locomotion slots supported by Linkpoint's built-in client-side Animation Overrider (AO). */
enum class AoSlot(val label: String, val shortLabel: String) {
    STAND("Standing", "Stand"),
    WALK("Walking", "Walk"),
    RUN("Running", "Run"),
    FLY("Flying", "Fly"),
    FLY_SLOW("Flying Slow", "Fly Slow"),
    HOVER("Hovering", "Hover"),
    FLY_UP("Flying Up", "Fly Up"),
    FLY_DOWN("Flying Down", "Fly Down"),
    SIT("Sitting", "Sit"),
    GROUND_SIT("Ground Sit", "Ground Sit"),
    PRE_JUMP("Pre-Jumping", "Pre-Jump"),
    JUMP("Jumping", "Jump"),
    FALL("Falling", "Fall"),
    LAND("Landing", "Land"),
    SOFT_LAND("Soft Landing", "Soft Land"),
    CROUCH("Crouching", "Crouch"),
    CROUCH_WALK("Crouch Walking", "Crouch Walk"),
    TURN_LEFT("Turning Left", "Turn L"),
    TURN_RIGHT("Turning Right", "Turn R"),
    SWIM_IDLE("Floating", "Float"),
    SWIM_FORWARD("Swimming Forward", "Swim Fwd"),
    SWIM_UP("Swimming Up", "Swim Up"),
    SWIM_DOWN("Swimming Down", "Swim Down"),
    TYPING("Typing", "Typing"),
    ;

    companion object {
        fun fromKey(raw: String?): AoSlot? = entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
    }
}

/** Single animation assigned to an [AoSlot]. */
data class AoAnimEntry(
    val itemId: UUID,
    val assetId: UUID,
    val name: String,
)

/** Named collection of locomotion overrides managed by the client-side AO. */
data class AoSet(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Default AO",
    val slots: Map<AoSlot, List<AoAnimEntry>> = emptyMap(),
    val standCycleSeconds: Int = 30,
    val randomizeStands: Boolean = false,
    val overrideSits: Boolean = false,
    val yieldToHudAo: Boolean = false,
) {
    fun animationsFor(slot: AoSlot): List<AoAnimEntry> = slots[slot].orEmpty()

    fun totalAnimationCount(): Int = slots.values.sumOf { it.size }

    fun withAnimationAdded(slot: AoSlot, entry: AoAnimEntry): AoSet {
        val current = slots[slot].orEmpty()
        if (current.any { it.assetId == entry.assetId }) return this
        return copy(slots = slots + (slot to (current + entry)))
    }

    fun withAnimationRemoved(slot: AoSlot, assetId: UUID): AoSet {
        val updated = slots[slot].orEmpty().filterNot { it.assetId == assetId }
        return if (updated.isEmpty()) {
            copy(slots = slots - slot)
        } else {
            copy(slots = slots + (slot to updated))
        }
    }
}

/** Persisted client-side AO profile (supports multiple named AO sets per account). */
data class AoProfile(
    val enabled: Boolean = false,
    val activeSetId: String = DEFAULT_SET_ID,
    val sets: List<AoSet> = listOf(AoSet(id = DEFAULT_SET_ID, name = "Default AO")),
) {
    fun activeSet(): AoSet = sets.firstOrNull { it.id == activeSetId } ?: sets.firstOrNull() ?: AoSet(id = DEFAULT_SET_ID, name = "Default AO")

    companion object {
        const val DEFAULT_SET_ID = "default_ao"
    }
}

/** Live avatar locomotion snapshot fed into [ClientAoController]. */
data class AoLocomotionState(
    val forward: Int = 0,
    val strafe: Int = 0,
    val up: Int = 0,
    val turn: Int = 0,
    val isFlying: Boolean = false,
    val isRunning: Boolean = false,
    val isSeated: Boolean = false,
    val isGroundSitting: Boolean = false,
    val isFalling: Boolean = false,
    val isJumping: Boolean = false,
    val isCrouching: Boolean = false,
    val isCrouchWalking: Boolean = false,
    val isPreJumping: Boolean = false,
    val isLanding: Boolean = false,
    val isSoftLanding: Boolean = false,
    val isFlyingSlow: Boolean = false,
    val isSwimming: Boolean = false,
    val isTyping: Boolean = false,
) {
    fun detectSlot(): AoSlot = when {
        isGroundSitting -> AoSlot.GROUND_SIT

        isSeated -> AoSlot.SIT

        isSwimming -> when {
            up > 0 -> AoSlot.SWIM_UP
            up < 0 -> AoSlot.SWIM_DOWN
            forward != 0 || strafe != 0 -> AoSlot.SWIM_FORWARD
            else -> AoSlot.SWIM_IDLE
        }

        isFlying -> when {
            up > 0 -> AoSlot.FLY_UP
            up < 0 -> AoSlot.FLY_DOWN
            isFlyingSlow -> AoSlot.FLY_SLOW
            forward != 0 || strafe != 0 -> AoSlot.FLY
            else -> AoSlot.HOVER
        }

        isFalling -> AoSlot.FALL

        isPreJumping -> AoSlot.PRE_JUMP

        isJumping || up > 0 -> AoSlot.JUMP

        isSoftLanding -> AoSlot.SOFT_LAND

        isLanding -> AoSlot.LAND

        isCrouchWalking || ((isCrouching || up < 0) && (forward != 0 || strafe != 0)) -> AoSlot.CROUCH_WALK

        isCrouching || up < 0 -> AoSlot.CROUCH

        forward != 0 || strafe != 0 -> if (isRunning) AoSlot.RUN else AoSlot.WALK

        turn > 0 -> AoSlot.TURN_LEFT

        turn < 0 -> AoSlot.TURN_RIGHT

        else -> AoSlot.STAND
    }
}

/** Live UI telemetry for the World HUD AO badge & AO Manager sheet. */
data class AoRuntimeState(
    val enabled: Boolean = false,
    val activeSetId: String = AoProfile.DEFAULT_SET_ID,
    val activeSetName: String = "Default AO",
    val detectedSlot: AoSlot = AoSlot.STAND,
    val playingAssetId: UUID? = null,
    val playingName: String? = null,
    val hudAoConflictDetected: Boolean = false,
    val hudAoConflictSourceName: String? = null,
    val yieldedToHudAo: Boolean = false,
)

/**
 * Pure, JVM-testable state machine for Linkpoint's client-side Animation Overrider.
 * Translates locomotion state changes and stand-cycle intervals into minimal `AgentAnimation`
 * `(assetId, start)` diffs so we never spam redundant packets or leak stuck animations.
 */
class ClientAoController(
    private val random: Random = Random.Default,
) {
    private var playingAssetId: UUID? = null
    private var playingName: String? = null
    private var lastSlot: AoSlot = AoSlot.STAND
    private var standIndex: Int = 0
    private var lastStandSwitchMs: Long = 0L

    fun currentPlayingAssetId(): UUID? = playingAssetId

    /**
     * Evaluate [profile] against [locomotion] at [nowMs] and return any `AgentAnimation` updates
     * `(assetId to start)` required plus the updated [AoRuntimeState].
     */
    fun evaluate(
        profile: AoProfile,
        locomotion: AoLocomotionState,
        nowMs: Long,
        forceNextStand: Boolean = false,
        hudAoConflictDetected: Boolean = false,
        hudAoConflictSourceName: String? = null,
    ): Pair<List<Pair<UUID, Boolean>>, AoRuntimeState> {
        val activeSet = profile.activeSet()
        val slot = locomotion.detectSlot()
        lastSlot = slot

        if (!profile.enabled) {
            val stopList = stopCurrent()
            return stopList to AoRuntimeState(
                enabled = false,
                activeSetId = activeSet.id,
                activeSetName = activeSet.name,
                detectedSlot = slot,
                playingAssetId = null,
                playingName = null,
                hudAoConflictDetected = hudAoConflictDetected,
                hudAoConflictSourceName = hudAoConflictSourceName,
                yieldedToHudAo = false,
            )
        }

        // Optional HUD AO yield: when a worn scripted HUD AO is actively animating the avatar
        // and the set is configured to yield, stop client AO overrides cleanly.
        if (hudAoConflictDetected && activeSet.yieldToHudAo) {
            val stopList = stopCurrent()
            return stopList to AoRuntimeState(
                enabled = true,
                activeSetId = activeSet.id,
                activeSetName = activeSet.name,
                detectedSlot = slot,
                playingAssetId = null,
                playingName = null,
                hudAoConflictDetected = true,
                hudAoConflictSourceName = hudAoConflictSourceName,
                yieldedToHudAo = true,
            )
        }

        // Smart Sit Override: when sitting on furniture with overrideSits == false, yield to furniture poses.
        if (slot == AoSlot.SIT && !activeSet.overrideSits) {
            val stopList = stopCurrent()
            return stopList to AoRuntimeState(
                enabled = true,
                activeSetId = activeSet.id,
                activeSetName = activeSet.name,
                detectedSlot = slot,
                playingAssetId = null,
                playingName = null,
                hudAoConflictDetected = hudAoConflictDetected,
                hudAoConflictSourceName = hudAoConflictSourceName,
                yieldedToHudAo = false,
            )
        }

        val desired = selectAnimationForSlot(activeSet, slot, nowMs, forceNextStand)
        val updates = ArrayList<Pair<UUID, Boolean>>(2)
        if (desired == null) {
            updates += stopCurrent()
        } else if (desired.assetId != playingAssetId) {
            playingAssetId?.let { prev -> updates += (prev to false) }
            updates += (desired.assetId to true)
            playingAssetId = desired.assetId
            playingName = desired.name
            if (slot == AoSlot.STAND) {
                lastStandSwitchMs = nowMs
            }
        }

        return updates to AoRuntimeState(
            enabled = true,
            activeSetId = activeSet.id,
            activeSetName = activeSet.name,
            detectedSlot = slot,
            playingAssetId = playingAssetId,
            playingName = playingName,
            hudAoConflictDetected = hudAoConflictDetected,
            hudAoConflictSourceName = hudAoConflictSourceName,
            yieldedToHudAo = false,
        )
    }

    /**
     * Clears local simulator playback tracking after a teleport or region crossing without
     * emitting a stop packet to the previous simulator. The next [evaluate] call will
     * immediately emit a fresh `AgentAnimation` start packet on the destination simulator.
     */
    fun invalidateSimulatorState() {
        playingAssetId = null
        playingName = null
    }

    /**
     * Returns the remaining milliseconds until the next stand cycle for [set] at [nowMs],
     * bounded within `[0, cycleMs]`.
     */
    fun remainingStandCycleMs(set: AoSet, nowMs: Long): Long {
        val cycleMs = set.standCycleSeconds.coerceIn(5, 600) * 1_000L
        if (lastStandSwitchMs <= 0L) return cycleMs
        val elapsed = (nowMs - lastStandSwitchMs).coerceAtLeast(0L)
        return (cycleMs - elapsed).coerceAtLeast(0L)
    }

    /** Stop any active override cleanly (e.g. on disconnect or logout). */
    fun reset(): List<Pair<UUID, Boolean>> = stopCurrent()

    private fun stopCurrent(): List<Pair<UUID, Boolean>> {
        val prev = playingAssetId ?: return emptyList()
        playingAssetId = null
        playingName = null
        return listOf(prev to false)
    }

    private fun selectAnimationForSlot(
        set: AoSet,
        slot: AoSlot,
        nowMs: Long,
        forceNextStand: Boolean,
    ): AoAnimEntry? {
        val candidates = resolveFallbackCandidates(set, slot)
        if (candidates.isEmpty()) return null
        if (slot != AoSlot.STAND || candidates.size == 1) {
            return candidates.first()
        }

        val cycleMs = set.standCycleSeconds.coerceIn(5, 600) * 1_000L
        val curIdx = candidates.indexOfFirst { it.assetId == playingAssetId }
        if (curIdx >= 0 && !forceNextStand && (nowMs - lastStandSwitchMs) < cycleMs) {
            return candidates[curIdx]
        }

        val nextIdx = if (set.randomizeStands && candidates.size > 1) {
            var pick = random.nextInt(candidates.size)
            if (pick == curIdx) pick = (pick + 1) % candidates.size
            pick
        } else {
            standIndex = if (curIdx >= 0) (curIdx + 1) % candidates.size else (standIndex % candidates.size)
            standIndex
        }
        lastStandSwitchMs = nowMs
        return candidates[nextIdx]
    }

    private fun resolveFallbackCandidates(set: AoSet, slot: AoSlot): List<AoAnimEntry> {
        val direct = set.animationsFor(slot)
        if (direct.isNotEmpty()) return direct
        return when (slot) {
            AoSlot.RUN -> set.animationsFor(AoSlot.WALK)
            AoSlot.CROUCH_WALK -> set.animationsFor(AoSlot.CROUCH)
            AoSlot.FLY_UP, AoSlot.FLY_DOWN -> set.animationsFor(AoSlot.FLY).ifEmpty { set.animationsFor(AoSlot.HOVER) }
            AoSlot.FLY_SLOW -> set.animationsFor(AoSlot.FLY).ifEmpty { set.animationsFor(AoSlot.HOVER) }
            AoSlot.HOVER -> set.animationsFor(AoSlot.FLY)
            AoSlot.SWIM_FORWARD -> set.animationsFor(AoSlot.SWIM_IDLE)
            AoSlot.SWIM_UP, AoSlot.SWIM_DOWN -> set.animationsFor(AoSlot.SWIM_FORWARD).ifEmpty { set.animationsFor(AoSlot.SWIM_IDLE) }
            AoSlot.SOFT_LAND -> set.animationsFor(AoSlot.LAND)
            AoSlot.PRE_JUMP -> set.animationsFor(AoSlot.JUMP)
            AoSlot.TURN_LEFT, AoSlot.TURN_RIGHT -> set.animationsFor(AoSlot.STAND)
            else -> emptyList()
        }
    }
}

/**
 * Compact, dependency-free wire codec for persisting [AoProfile] in SharedPreferences.
 * Uses structured line records (`v=1`, `enabled=...`, `active=...`, `set|...`, `anim|...`).
 */
object AoCodec {
    private fun esc(s: String): String = s.replace("\\", "\\\\").replace("|", "\\p").replace("\n", "\\n").replace("\r", "")

    private fun unesc(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    '\\' -> sb.append('\\')
                    'p' -> sb.append('|')
                    'n' -> sb.append('\n')
                    else -> sb.append(s[i + 1])
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    fun encode(profile: AoProfile): String = buildString {
        appendLine("v=1")
        appendLine("enabled=${profile.enabled}")
        appendLine("active=${esc(profile.activeSetId)}")
        for (set in profile.sets) {
            appendLine(
                "set|${esc(set.id)}|${esc(set.name)}|${set.standCycleSeconds}|${set.randomizeStands}|${set.overrideSits}|${set.yieldToHudAo}",
            )
            for ((slot, entries) in set.slots) {
                for (entry in entries) {
                    appendLine("anim|${esc(set.id)}|${slot.name}|${entry.itemId}|${entry.assetId}|${esc(entry.name)}")
                }
            }
        }
    }

    fun decode(raw: String?): AoProfile {
        if (raw.isNullOrBlank()) return AoProfile()
        var enabled = false
        var activeId = AoProfile.DEFAULT_SET_ID
        val setOrder = ArrayList<String>()
        val setsById = LinkedHashMap<String, AoSet>()

        for (line in raw.lineSequence()) {
            when {
                line.startsWith("enabled=") -> enabled = line.removePrefix("enabled=").trim().toBooleanStrictOrNull() ?: false

                line.startsWith("active=") -> activeId = unesc(line.removePrefix("active="))

                line.startsWith("set|") -> {
                    val parts = line.split('|')
                    if (parts.size >= 6) {
                        val id = unesc(parts[1]).ifBlank { UUID.randomUUID().toString() }
                        val name = unesc(parts[2]).ifBlank { "AO Set" }
                        val cycle = parts[3].toIntOrNull()?.coerceIn(5, 600) ?: 30
                        val rand = parts[4].toBooleanStrictOrNull() ?: false
                        val sits = parts[5].toBooleanStrictOrNull() ?: false
                        val yieldHud = parts.getOrNull(6)?.toBooleanStrictOrNull() ?: false
                        setsById[id] = AoSet(
                            id = id,
                            name = name,
                            standCycleSeconds = cycle,
                            randomizeStands = rand,
                            overrideSits = sits,
                            yieldToHudAo = yieldHud,
                        )
                        setOrder += id
                    }
                }

                line.startsWith("anim|") -> {
                    val parts = line.split('|')
                    if (parts.size >= 6) {
                        val setId = unesc(parts[1])
                        val slot = AoSlot.fromKey(parts[2]) ?: continue
                        val itemId = runCatching { UUID.fromString(parts[3]) }.getOrNull() ?: continue
                        val assetId = runCatching { UUID.fromString(parts[4]) }.getOrNull() ?: continue
                        val name = unesc(parts[5]).ifBlank { "Animation" }
                        val existing = setsById[setId] ?: continue
                        setsById[setId] = existing.withAnimationAdded(slot, AoAnimEntry(itemId, assetId, name))
                    }
                }
            }
        }

        val sets = setOrder.mapNotNull { setsById[it] }.ifEmpty {
            listOf(AoSet(id = AoProfile.DEFAULT_SET_ID, name = "Default AO"))
        }
        val resolvedActive = if (sets.any { it.id == activeId }) activeId else sets.first().id
        return AoProfile(enabled = enabled, activeSetId = resolvedActive, sets = sets)
    }
}

/** Parsed animation name mappings extracted from a ZHAO-II / Firestorm AO notecard. */
data class ZhaoAoParseResult(
    val slots: Map<AoSlot, List<String>> = emptyMap(),
    val ignoredHeaders: List<String> = emptyList(),
) {
    val totalReferencedCount: Int get() = slots.values.sumOf { it.size }
    val isEmpty: Boolean get() = slots.isEmpty()
}

/** Outcome of resolving and importing a ZHAO-II AO notecard against inventory animations. */
data class ZhaoAoImportResult(
    val setId: String?,
    val setName: String,
    val importedCount: Int,
    val populatedSlotCount: Int,
    val missingAnimations: List<String> = emptyList(),
    val resolvedSlots: Map<AoSlot, List<AoAnimEntry>> = emptyMap(),
)

/**
 * Pure, JVM-testable parser and inventory animation resolver for standard ZHAO-II and Firestorm
 * AO configuration notecards (`[ Standing ] anim1|anim2`, comments starting with `#` or `//`).
 */
object ZhaoAoNotecardParser {
    const val ANIMATION_ASSET_TYPE = 20

    private val HEADER_TO_SLOT: Map<String, AoSlot> =
        mapOf(
            "standing" to AoSlot.STAND,
            "walking" to AoSlot.WALK,
            "running" to AoSlot.RUN,
            "flying" to AoSlot.FLY,
            "flying slow" to AoSlot.FLY_SLOW,
            "fly slow" to AoSlot.FLY_SLOW,
            "flyingslow" to AoSlot.FLY_SLOW,
            "hovering" to AoSlot.HOVER,
            "hovering up" to AoSlot.FLY_UP,
            "flying up" to AoSlot.FLY_UP,
            "hovering down" to AoSlot.FLY_DOWN,
            "flying down" to AoSlot.FLY_DOWN,
            "sitting" to AoSlot.SIT,
            "sitting on ground" to AoSlot.GROUND_SIT,
            "ground sitting" to AoSlot.GROUND_SIT,
            "ground sit" to AoSlot.GROUND_SIT,
            "pre jumping" to AoSlot.PRE_JUMP,
            "pre-jumping" to AoSlot.PRE_JUMP,
            "prejumping" to AoSlot.PRE_JUMP,
            "pre jump" to AoSlot.PRE_JUMP,
            "pre-jump" to AoSlot.PRE_JUMP,
            "jumping" to AoSlot.JUMP,
            "falling" to AoSlot.FALL,
            "falling down" to AoSlot.FALL,
            "fall" to AoSlot.FALL,
            "landing" to AoSlot.LAND,
            "land" to AoSlot.LAND,
            "soft landing" to AoSlot.SOFT_LAND,
            "soft land" to AoSlot.SOFT_LAND,
            "softlanding" to AoSlot.SOFT_LAND,
            "crouching" to AoSlot.CROUCH,
            "crouch walking" to AoSlot.CROUCH_WALK,
            "crouch walk" to AoSlot.CROUCH_WALK,
            "crouchwalking" to AoSlot.CROUCH_WALK,
            "turning left" to AoSlot.TURN_LEFT,
            "turning right" to AoSlot.TURN_RIGHT,
            "floating" to AoSlot.SWIM_IDLE,
            "swimming idle" to AoSlot.SWIM_IDLE,
            "swim idle" to AoSlot.SWIM_IDLE,
            "swimming" to AoSlot.SWIM_FORWARD,
            "swimming forward" to AoSlot.SWIM_FORWARD,
            "swim forward" to AoSlot.SWIM_FORWARD,
            "swim" to AoSlot.SWIM_FORWARD,
            "swimming up" to AoSlot.SWIM_UP,
            "swim up" to AoSlot.SWIM_UP,
            "swimming down" to AoSlot.SWIM_DOWN,
            "swim down" to AoSlot.SWIM_DOWN,
            "typing" to AoSlot.TYPING,
        )

    private val WHITESPACE_REGEX = Regex("\\s+")

    /**
     * Parses a ZHAO-II or Firestorm AO notecard body into [AoSlot] -> ordered unique animation
     * names. Supports inline (`[ Standing ]stand1|stand2`) and multi-line section entries,
     * case-insensitive headers with extra internal spaces, and `#`/`//` comment lines.
     */
    fun parse(text: String): ZhaoAoParseResult {
        if (text.isBlank()) return ZhaoAoParseResult()
        val slotBuckets = LinkedHashMap<AoSlot, LinkedHashMap<String, String>>()
        val ignoredHeaders = LinkedHashMap<String, String>()
        var currentSlot: AoSlot? = null
        var firstLine = true

        for (rawLine in text.lineSequence()) {
            val cleanedLine = if (firstLine) {
                firstLine = false
                rawLine.removePrefix("\uFEFF")
            } else {
                rawLine
            }
            val trimmed = cleanedLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) {
                continue
            }

            if (trimmed.startsWith("[")) {
                val closeIdx = trimmed.indexOf(']')
                if (closeIdx > 0) {
                    val rawHeader = trimmed.substring(1, closeIdx).trim()
                    val normalizedHeader = normalizeHeader(rawHeader)
                    val matchedSlot = HEADER_TO_SLOT[normalizedHeader]
                    if (matchedSlot != null) {
                        currentSlot = matchedSlot
                        val remainder = trimmed.substring(closeIdx + 1).trim()
                        if (remainder.isNotEmpty()) {
                            addPipeSeparatedNames(slotBuckets, matchedSlot, remainder)
                        }
                    } else {
                        currentSlot = null
                        if (rawHeader.isNotEmpty()) {
                            ignoredHeaders.putIfAbsent(normalizedHeader, rawHeader)
                        }
                    }
                    continue
                }
            }

            val activeSlot = currentSlot ?: continue
            addPipeSeparatedNames(slotBuckets, activeSlot, trimmed)
        }

        val resolvedSlots = LinkedHashMap<AoSlot, List<String>>()
        for ((slot, namesByLower) in slotBuckets) {
            if (namesByLower.isNotEmpty()) {
                resolvedSlots[slot] = namesByLower.values.toList()
            }
        }
        return ZhaoAoParseResult(
            slots = resolvedSlots,
            ignoredHeaders = ignoredHeaders.values.toList(),
        )
    }

    /**
     * Resolves parsed animation names against [preferredAnimations] (typically sibling items in
     * the notecard's parent folder) first, then [fallbackAnimations] (other loaded inventory
     * animations). Only items with [InventoryItem.assetType] == [ANIMATION_ASSET_TYPE] are matched.
     */
    fun resolve(
        parsed: ZhaoAoParseResult,
        preferredAnimations: Iterable<InventoryItem>,
        fallbackAnimations: Iterable<InventoryItem> = emptyList(),
        setName: String = "Imported AO",
    ): ZhaoAoImportResult {
        val preferredExact = HashMap<String, InventoryItem>()
        val preferredLower = HashMap<String, InventoryItem>()
        indexAnimations(preferredAnimations, preferredExact, preferredLower)

        val fallbackExact = HashMap<String, InventoryItem>()
        val fallbackLower = HashMap<String, InventoryItem>()
        indexAnimations(fallbackAnimations, fallbackExact, fallbackLower)

        val resolvedSlots = LinkedHashMap<AoSlot, List<AoAnimEntry>>()
        val missingByLower = LinkedHashMap<String, String>()

        for ((slot, animNames) in parsed.slots) {
            val entries = ArrayList<AoAnimEntry>(animNames.size)
            val seenAssetIds = HashSet<UUID>()
            for (animName in animNames) {
                val lower = animName.lowercase()
                val match = preferredExact[animName]
                    ?: preferredLower[lower]
                    ?: fallbackExact[animName]
                    ?: fallbackLower[lower]
                if (match != null) {
                    val assetId = match.assetId ?: match.id
                    if (seenAssetIds.add(assetId)) {
                        entries += AoAnimEntry(
                            itemId = match.id,
                            assetId = assetId,
                            name = match.name.ifBlank { animName },
                        )
                    }
                } else {
                    missingByLower.putIfAbsent(lower, animName)
                }
            }
            if (entries.isNotEmpty()) {
                resolvedSlots[slot] = entries
            }
        }

        return ZhaoAoImportResult(
            setId = null,
            setName = setName.trim().ifBlank { "Imported AO" },
            importedCount = resolvedSlots.values.sumOf { it.size },
            populatedSlotCount = resolvedSlots.size,
            missingAnimations = missingByLower.values.toList(),
            resolvedSlots = resolvedSlots,
        )
    }

    fun parseAndResolve(
        text: String,
        preferredAnimations: Iterable<InventoryItem>,
        fallbackAnimations: Iterable<InventoryItem> = emptyList(),
        setName: String = "Imported AO",
    ): ZhaoAoImportResult = resolve(
        parsed = parse(text),
        preferredAnimations = preferredAnimations,
        fallbackAnimations = fallbackAnimations,
        setName = setName,
    )

    private fun normalizeHeader(raw: String): String = raw.trim().replace(WHITESPACE_REGEX, " ").lowercase()

    private fun addPipeSeparatedNames(
        buckets: MutableMap<AoSlot, LinkedHashMap<String, String>>,
        slot: AoSlot,
        rawList: String,
    ) {
        val slotMap = buckets.getOrPut(slot) { LinkedHashMap() }
        for (part in rawList.split('|')) {
            val name = part.trim()
            if (name.isNotEmpty()) {
                slotMap.putIfAbsent(name.lowercase(), name)
            }
        }
    }

    private fun indexAnimations(
        items: Iterable<InventoryItem>,
        exactMap: MutableMap<String, InventoryItem>,
        lowerMap: MutableMap<String, InventoryItem>,
    ) {
        for (item in items) {
            if (item.assetType != ANIMATION_ASSET_TYPE) continue
            val trimmed = item.name.trim()
            if (trimmed.isEmpty()) continue
            exactMap.putIfAbsent(trimmed, item)
            lowerMap.putIfAbsent(trimmed.lowercase(), item)
        }
    }
}
