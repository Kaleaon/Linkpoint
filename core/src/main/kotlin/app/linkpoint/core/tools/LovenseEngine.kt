package app.linkpoint.core.tools

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Configuration for the opt-in Lovense Standard API local bridge. */
data class LovenseConfig(
    val enabled: Boolean = false,
    val host: String = DEFAULT_HOST,
    val httpPort: Int = DEFAULT_HTTP_PORT,
    val httpsPort: Int = DEFAULT_HTTPS_PORT,
    val useHttps: Boolean = false,
    val intensityCap: Int = DEFAULT_INTENSITY_CAP,
    val rateLimitWindowMs: Long = DEFAULT_RATE_LIMIT_WINDOW_MS,
    val commandTimeoutMs: Int = LovenseStandardApiClient.MAX_COMMAND_TIMEOUT_MS,
    val trustedOwners: Set<UUID> = emptySet(),
    val trustedObjects: Set<UUID> = emptySet(),
) {
    fun normalized(): LovenseConfig = copy(
        host = host.trim().ifBlank { DEFAULT_HOST },
        httpPort = httpPort.coerceIn(1, 65535),
        httpsPort = httpsPort.coerceIn(1, 65535),
        intensityCap = intensityCap.coerceIn(MIN_INTENSITY_CAP, MAX_INTENSITY_CAP),
        rateLimitWindowMs = rateLimitWindowMs.coerceIn(0L, 5_000L),
        commandTimeoutMs = commandTimeoutMs.coerceIn(100, LovenseStandardApiClient.MAX_COMMAND_TIMEOUT_MS),
    )

    companion object {
        const val DEFAULT_HOST = "127.0.0.1"
        const val DEFAULT_HTTP_PORT = 20010
        const val DEFAULT_HTTPS_PORT = 30010
        const val MIN_INTENSITY_CAP = 1
        const val MAX_INTENSITY_CAP = 20
        const val DEFAULT_INTENSITY_CAP = 20
        const val DEFAULT_RATE_LIMIT_WINDOW_MS = 150L
    }
}

/** One discovered Lovense toy returned by `GetToys`. */
data class LovenseToy(
    val id: String,
    val name: String,
    val nickName: String = "",
    val status: Int = 1,
    val battery: Int = -1,
    val version: String = "",
    val shortFunctionNames: List<String> = emptyList(),
    val fullFunctionNames: List<String> = emptyList(),
) {
    val connected: Boolean get() = status == 1
    val displayName: String get() = nickName.takeIf { it.isNotBlank() } ?: name.ifBlank { id }
}

/** Parsed Lovense Standard API command from an in-world `OwnerSay` payload. */
sealed class LovenseCommand {
    abstract val toyId: String?
    abstract val replyChannel: Int?

    data class GetToys(
        override val replyChannel: Int? = null,
    ) : LovenseCommand() {
        override val toyId: String? = null
    }

    data class Function(
        val action: String,
        val timeSec: Double = 0.0,
        val loopRunningSec: Double? = null,
        val loopPauseSec: Double? = null,
        val stopPrevious: Boolean? = null,
        override val toyId: String? = null,
        override val replyChannel: Int? = null,
    ) : LovenseCommand()

    data class Preset(
        val name: String,
        val timeSec: Double = 0.0,
        override val toyId: String? = null,
        override val replyChannel: Int? = null,
    ) : LovenseCommand()

    data class Pattern(
        val rule: String,
        val strength: String,
        val timeSec: Double = 0.0,
        override val toyId: String? = null,
        override val replyChannel: Int? = null,
    ) : LovenseCommand()

    data class Stop(
        override val toyId: String? = null,
        override val replyChannel: Int? = null,
    ) : LovenseCommand()

    fun shortSummary(): String = when (this) {
        is GetToys -> "GetToys"
        is Function -> "Function($action${if (timeSec > 0) ", ${timeSec}s" else ""})"
        is Preset -> "Preset($name${if (timeSec > 0) ", ${timeSec}s" else ""})"
        is Pattern -> "Pattern($strength${if (timeSec > 0) ", ${timeSec}s" else ""})"
        is Stop -> "Stop"
    }
}

/** Pending consent prompt for an unapproved scripted object attempting to access Lovense toys. */
data class LovenseConsentPrompt(
    val objectId: UUID,
    val objectName: String,
    val ownerId: UUID?,
    val ownerName: String,
    val commandSummary: String,
    val pendingCommand: LovenseCommand,
    val timestampMs: Long,
)

/** Active controlling scripted object currently driving toys in this session. */
data class LovenseActiveSession(
    val objectId: UUID,
    val objectName: String,
    val ownerId: UUID?,
    val lastCommand: String,
    val lastCommandAtMs: Long,
    val targetToyId: String? = null,
)

/** High-level bridge state displayed in Settings and the World HUD. */
enum class LovenseBridgeState {
    DISABLED,
    IDLE,
    CONNECTED,
    PAUSED_PANIC,
    ERROR,
}

/** Reactive UI snapshot of the Lovense local bridge. */
data class LovenseStatusSnapshot(
    val enabled: Boolean = false,
    val state: LovenseBridgeState = LovenseBridgeState.DISABLED,
    val toys: List<LovenseToy> = emptyList(),
    val activeSessions: List<LovenseActiveSession> = emptyList(),
    val pendingPrompts: List<LovenseConsentPrompt> = emptyList(),
    val panicStopped: Boolean = false,
    val lastError: String? = null,
    val lastCheckedAtMs: Long? = null,
    val intensityCap: Int = LovenseConfig.DEFAULT_INTENSITY_CAP,
    val trustedOwners: Set<UUID> = emptySet(),
    val sessionApprovedObjects: Set<UUID> = emptySet(),
    val sessionApprovedOwners: Set<UUID> = emptySet(),
) {
    val isActiveOutput: Boolean get() = enabled && !panicStopped && activeSessions.isNotEmpty()
}

/** Side effect emitted by [LovenseEngine] when a script expects a chat-channel reply. */
sealed class LovenseEffect {
    data class ReplyOnChannel(val channel: Int, val message: String) : LovenseEffect()
}

/**
 * Parser for prefixed (`@lovense ...`, `!lovense ...`, `lovense:...`, `#lovense ...`) and raw JSON
 * Lovense Standard API `OwnerSay` payloads.
 */
object LovenseCommandParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
    private val PREFIX_REGEX = Regex("""^(?:@lovense|!lovense|#lovense|lovense)\s*[:|\s]\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val VALID_COMMANDS = setOf("gettoys", "function", "preset", "pattern", "stop")
    private val KNOWN_FUNCTIONS = setOf(
        "vibrate", "vibrate1", "vibrate2", "vibrate3", "rotate", "pump",
        "thrusting", "fingering", "suction", "depth", "oscillate", "all", "stop",
    )

    /** Fast check whether [rawMessage] is a valid Lovense Standard API `OwnerSay` command. */
    fun isLovenseCommand(rawMessage: String): Boolean = parse(rawMessage) != null

    /** Parse [rawMessage] into a [LovenseCommand], or `null` if it is not a Lovense payload. */
    fun parse(rawMessage: String): LovenseCommand? {
        val trimmed = rawMessage.trim()
        if (trimmed.isEmpty()) return null

        // 1. Raw JSON payload (e.g. {"command":"Function","action":"Vibrate:10","timeSec":5})
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            return parseJsonPayload(trimmed)
        }

        // 2. Prefixed payload (e.g. @lovense ..., !lovense ..., lovense:..., #lovense ...)
        val match = PREFIX_REGEX.matchEntire(trimmed) ?: return null
        val body = match.groupValues[1].trim()
        if (body.isEmpty()) return null
        if (body.startsWith("{") && body.endsWith("}")) {
            return parseJsonPayload(body)
        }
        return parsePrefixedText(body)
    }

    private fun parseJsonPayload(rawJson: String): LovenseCommand? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val obj: JsonObject = (root["lovense"] as? JsonObject) ?: root
        val cmdName = obj["command"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: return null
        if (cmdName !in VALID_COMMANDS) return null
        val channel = (obj["channel"] ?: obj["replyChannel"] ?: obj["reply_channel"])
            ?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
        val toyId = (obj["toy"] ?: obj["toyId"])?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val timeSec = obj["timeSec"]?.jsonPrimitive?.doubleOrNull?.coerceAtLeast(0.0) ?: 0.0

        return when (cmdName) {
            "gettoys" -> LovenseCommand.GetToys(replyChannel = channel)

            "stop" -> LovenseCommand.Stop(toyId = toyId, replyChannel = channel)

            "function" -> {
                val action = obj["action"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (action.isEmpty()) return null
                if (action.equals("stop", ignoreCase = true)) {
                    LovenseCommand.Stop(toyId = toyId, replyChannel = channel)
                } else {
                    LovenseCommand.Function(
                        action = action,
                        timeSec = timeSec,
                        loopRunningSec = obj["loopRunningSec"]?.jsonPrimitive?.doubleOrNull?.coerceAtLeast(0.0),
                        loopPauseSec = obj["loopPauseSec"]?.jsonPrimitive?.doubleOrNull?.coerceAtLeast(0.0),
                        stopPrevious = obj["stopPrevious"]?.jsonPrimitive?.let { p ->
                            p.booleanOrNull ?: p.intOrNull?.let { it != 0 }
                        },
                        toyId = toyId,
                        replyChannel = channel,
                    )
                }
            }

            "preset" -> {
                val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (name.isEmpty()) return null
                LovenseCommand.Preset(
                    name = name.lowercase(),
                    timeSec = timeSec,
                    toyId = toyId,
                    replyChannel = channel,
                )
            }

            "pattern" -> {
                val rule = obj["rule"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val strength = obj["strength"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (rule.isEmpty() || strength.isEmpty()) return null
                LovenseCommand.Pattern(
                    rule = rule,
                    strength = strength,
                    timeSec = timeSec,
                    toyId = toyId,
                    replyChannel = channel,
                )
            }

            else -> null
        }
    }

    private fun parsePrefixedText(body: String): LovenseCommand? {
        // Tokenize on whitespace or '|' while preserving key=value and action pairs.
        val tokens = body.split(Regex("""[\s|]+""")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null

        val params = LinkedHashMap<String, String>()
        val positional = ArrayList<String>()
        for (tok in tokens) {
            val eq = tok.indexOf('=')
            if (eq > 0) {
                params[tok.substring(0, eq).trim().lowercase()] = tok.substring(eq + 1).trim()
            } else {
                positional += tok
            }
        }

        val first = positional.firstOrNull() ?: params["command"] ?: return null
        val channel = (params["channel"] ?: params["replychannel"] ?: params["reply_channel"])
            ?.toIntOrNull()?.takeIf { it > 0 }
        val toyId = (params["toy"] ?: params["toyid"])?.takeIf { it.isNotBlank() }
        val timeSec = (params["timesec"] ?: params["time"] ?: params["sec"])?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0

        val colonIdx = first.indexOf(':')
        val head = (if (colonIdx >= 0) first.substring(0, colonIdx) else first).lowercase()
        val tail = if (colonIdx >= 0) first.substring(colonIdx + 1).trim() else ""

        return when (head) {
            "gettoys" -> {
                val ch = channel ?: tail.toIntOrNull()?.takeIf { it > 0 }
                    ?: positional.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }
                LovenseCommand.GetToys(replyChannel = ch)
            }

            "stop" -> LovenseCommand.Stop(
                toyId = toyId ?: tail.takeIf { it.isNotBlank() },
                replyChannel = channel,
            )

            "function" -> {
                val action = params["action"]
                    ?: tail.takeIf { it.isNotBlank() }
                    ?: positional.getOrNull(1)
                    ?: return null
                if (action.equals("stop", ignoreCase = true)) {
                    LovenseCommand.Stop(toyId = toyId, replyChannel = channel)
                } else {
                    LovenseCommand.Function(
                        action = action,
                        timeSec = timeSec,
                        loopRunningSec = params["looprunningsec"]?.toDoubleOrNull()?.coerceAtLeast(0.0),
                        loopPauseSec = params["looppausesec"]?.toDoubleOrNull()?.coerceAtLeast(0.0),
                        stopPrevious = params["stopprevious"]?.let { it == "1" || it.equals("true", ignoreCase = true) },
                        toyId = toyId,
                        replyChannel = channel,
                    )
                }
            }

            "preset" -> {
                val name = params["name"]
                    ?: tail.takeIf { it.isNotBlank() }
                    ?: positional.getOrNull(1)
                    ?: return null
                LovenseCommand.Preset(
                    name = name.lowercase(),
                    timeSec = timeSec,
                    toyId = toyId,
                    replyChannel = channel,
                )
            }

            "pattern" -> {
                val rule = params["rule"]
                    ?: tail.takeIf { it.isNotBlank() }
                    ?: positional.getOrNull(1)
                    ?: return null
                val strength = params["strength"]
                    ?: positional.getOrNull(if (tail.isNotBlank()) 1 else 2)
                    ?: return null
                LovenseCommand.Pattern(
                    rule = rule,
                    strength = strength,
                    timeSec = timeSec,
                    toyId = toyId,
                    replyChannel = channel,
                )
            }

            else -> {
                // Shorthand function command, e.g. `@lovense Vibrate:12 timeSec=5` or `@lovense Vibrate:10,Rotate:8`
                if (head in KNOWN_FUNCTIONS && colonIdx >= 0) {
                    LovenseCommand.Function(
                        action = first,
                        timeSec = timeSec,
                        loopRunningSec = params["looprunningsec"]?.toDoubleOrNull()?.coerceAtLeast(0.0),
                        loopPauseSec = params["looppausesec"]?.toDoubleOrNull()?.coerceAtLeast(0.0),
                        stopPrevious = params["stopprevious"]?.let { it == "1" || it.equals("true", ignoreCase = true) },
                        toyId = toyId,
                        replyChannel = channel,
                    )
                } else {
                    null
                }
            }
        }
    }

    /** Clamp all motor levels in [command] to `0..intensityCap` (and Pump to `0..min(3, intensityCap)`). */
    fun clampIntensity(command: LovenseCommand, intensityCap: Int): LovenseCommand {
        val cap = intensityCap.coerceIn(LovenseConfig.MIN_INTENSITY_CAP, LovenseConfig.MAX_INTENSITY_CAP)
        return when (command) {
            is LovenseCommand.Function -> {
                val clampedParts = command.action.split(',').map { rawPart ->
                    val part = rawPart.trim()
                    val idx = part.indexOf(':')
                    if (idx <= 0) {
                        part
                    } else {
                        val motor = part.substring(0, idx).trim()
                        val rawLevel = part.substring(idx + 1).trim().toIntOrNull()
                        if (rawLevel == null) {
                            part
                        } else {
                            val motorMax = if (motor.equals("Pump", ignoreCase = true)) minOf(3, cap) else cap
                            "$motor:${rawLevel.coerceIn(0, motorMax)}"
                        }
                    }
                }
                command.copy(action = clampedParts.joinToString(","))
            }

            is LovenseCommand.Pattern -> {
                val clampedSteps = command.strength.split(';').map { rawStep ->
                    val trimmed = rawStep.trim()
                    val num = trimmed.toIntOrNull()
                    if (num != null) num.coerceIn(0, cap).toString() else trimmed
                }
                command.copy(strength = clampedSteps.joinToString(";"))
            }

            is LovenseCommand.GetToys,
            is LovenseCommand.Preset,
            is LovenseCommand.Stop,
            -> command
        }
    }
}

/**
 * Opt-in Lovense Standard API engine for Second Life `OwnerSay` haptic commands.
 *
 * **Disabled by default** (`config.enabled = false`): when disabled, [isLovenseCommand] /
 * [handleOwnerSay] perform zero interception and zero local network traffic.
 */
class LovenseEngine(
    private val client: LovenseStandardApiClient,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onEffect: (LovenseEffect) -> Unit = {},
) {
    private val stateLock = Any()

    @Volatile
    private var _config: LovenseConfig = LovenseConfig(enabled = false)
    val config: LovenseConfig get() = _config
    val enabled: Boolean get() = _config.enabled

    private var panicStopped: Boolean = false
    private var discoveredToys: List<LovenseToy> = emptyList()
    private var lastError: String? = null
    private var lastCheckedAtMs: Long? = null

    private val sessionApprovedObjects = LinkedHashSet<UUID>()
    private val sessionApprovedOwners = LinkedHashSet<UUID>()
    private val activeSessions = LinkedHashMap<UUID, LovenseActiveSession>()
    private val pendingPrompts = LinkedHashMap<UUID, LovenseConsentPrompt>()

    // Per-toy coalescing / rate-limit state (guarded by stateLock).
    private data class ToyDispatchSlot(
        var lastSentAtMs: Long = 0L,
        var pendingCommand: LovenseCommand? = null,
        var flushJob: Job? = null,
    )
    private val toySlots = HashMap<String, ToyDispatchSlot>()

    private val _status = MutableStateFlow(LovenseStatusSnapshot())
    val status: StateFlow<LovenseStatusSnapshot> = _status

    /** True if [rawMessage] is a recognized Lovense Standard API `OwnerSay` command. */
    fun isLovenseCommand(rawMessage: String): Boolean = LovenseCommandParser.isLovenseCommand(rawMessage)

    /** Update bridge configuration; disabling immediately stops active output and clears prompts. */
    fun updateConfig(newConfig: LovenseConfig) {
        val normalized = newConfig.normalized()
        val wasEnabled: Boolean
        val hadActive: Boolean
        synchronized(stateLock) {
            wasEnabled = _config.enabled
            hadActive = activeSessions.isNotEmpty()
            _config = normalized
            if (!normalized.enabled) {
                cancelAllPendingCoalescedLocked()
                activeSessions.clear()
                pendingPrompts.clear()
                panicStopped = false
                lastError = null
            }
        }
        publishStatus()
        if (wasEnabled && !normalized.enabled && hadActive) {
            dispatchImmediateStop(normalized.copy(enabled = true), toyId = null)
        }
    }

    fun setEnabled(enabled: Boolean) {
        updateConfig(_config.copy(enabled = enabled))
    }

    /**
     * Process an incoming object `OwnerSay` (`sourceType == 2 && chatType == 8`).
     * Returns `true` if the message was intercepted by Lovense (so it should NOT be logged as
     * `ChatKind.OBJECT_IM`), or `false` if disabled or not a Lovense command.
     */
    fun handleOwnerSay(
        objectId: UUID,
        objectName: String,
        ownerId: UUID?,
        ownerName: String,
        rawMessage: String,
    ): Boolean {
        val cfg = _config
        if (!cfg.enabled) return false
        val parsed = LovenseCommandParser.parse(rawMessage) ?: return false

        val cleanObjName = objectName.ifBlank { objectId.toString().take(8) }
        val cleanOwnerName = ownerName.ifBlank { ownerId?.toString()?.take(8) ?: "Unknown" }

        val shouldPrompt: Boolean
        val blockedByPanic: Boolean
        val isApproved: Boolean
        synchronized(stateLock) {
            blockedByPanic = panicStopped
            isApproved = isApprovedLocked(objectId, ownerId)
            shouldPrompt = !blockedByPanic && !isApproved && parsed !is LovenseCommand.Stop
            if (shouldPrompt) {
                pendingPrompts[objectId] = LovenseConsentPrompt(
                    objectId = objectId,
                    objectName = cleanObjName,
                    ownerId = ownerId,
                    ownerName = cleanOwnerName,
                    commandSummary = parsed.shortSummary(),
                    pendingCommand = parsed,
                    timestampMs = clock(),
                )
            }
        }
        if (shouldPrompt) {
            publishStatus()
            return true
        }
        if (blockedByPanic) {
            return true
        }
        if (!isApproved) {
            // Unapproved object sent Stop: intercept so chat stays clean, no network call needed.
            return true
        }

        executeApprovedCommand(
            objectId = objectId,
            objectName = cleanObjName,
            ownerId = ownerId,
            command = parsed,
        )
        return true
    }

    /** Approve a pending object (or its owner) and execute its queued command if still enabled. */
    fun approvePrompt(
        objectId: UUID,
        approveOwnerForSession: Boolean = false,
        trustOwnerPermanently: Boolean = false,
    ): Set<UUID> {
        val prompt: LovenseConsentPrompt?
        val updatedTrusted: Set<UUID>
        synchronized(stateLock) {
            prompt = pendingPrompts.remove(objectId)
            sessionApprovedObjects += objectId
            val ownerId = prompt?.ownerId
            if (ownerId != null && (approveOwnerForSession || trustOwnerPermanently)) {
                sessionApprovedOwners += ownerId
                // Also clear any other pending prompts from the same newly approved owner.
                pendingPrompts.entries.removeIf { it.value.ownerId == ownerId }
            }
            if (ownerId != null && trustOwnerPermanently) {
                _config = _config.copy(trustedOwners = _config.trustedOwners + ownerId)
            }
            updatedTrusted = _config.trustedOwners
        }
        publishStatus()
        if (prompt != null && _config.enabled && !panicStopped) {
            executeApprovedCommand(
                objectId = prompt.objectId,
                objectName = prompt.objectName,
                ownerId = prompt.ownerId,
                command = prompt.pendingCommand,
            )
        }
        return updatedTrusted
    }

    /** Deny and dismiss a pending consent prompt without executing its command. */
    fun denyPrompt(objectId: UUID) {
        synchronized(stateLock) {
            pendingPrompts.remove(objectId)
        }
        publishStatus()
    }

    /** Revoke consent for a specific object and immediately send `Stop`. */
    fun revokeObject(objectId: UUID) {
        val shouldStop: Boolean
        synchronized(stateLock) {
            sessionApprovedObjects.remove(objectId)
            _config = _config.copy(trustedObjects = _config.trustedObjects - objectId)
            pendingPrompts.remove(objectId)
            shouldStop = activeSessions.remove(objectId) != null || activeSessions.isNotEmpty()
            if (shouldStop) cancelAllPendingCoalescedLocked()
        }
        publishStatus()
        if (shouldStop && _config.enabled) {
            dispatchImmediateStop(_config, toyId = null)
        }
    }

    /** Revoke consent for an owner (session + permanent) and immediately send `Stop`. */
    fun revokeOwner(ownerId: UUID): Set<UUID> {
        val shouldStop: Boolean
        val updatedTrusted: Set<UUID>
        synchronized(stateLock) {
            sessionApprovedOwners.remove(ownerId)
            _config = _config.copy(trustedOwners = _config.trustedOwners - ownerId)
            pendingPrompts.entries.removeIf { it.value.ownerId == ownerId }
            val removedAny = activeSessions.entries.removeIf { it.value.ownerId == ownerId }
            shouldStop = removedAny || activeSessions.isNotEmpty()
            if (shouldStop) cancelAllPendingCoalescedLocked()
            updatedTrusted = _config.trustedOwners
        }
        publishStatus()
        if (shouldStop && _config.enabled) {
            dispatchImmediateStop(_config, toyId = null)
        }
        return updatedTrusted
    }

    /**
     * 1-tap HUD Panic Stop: immediately sends `Stop`, clears active sessions, cancels coalesced
     * commands, and blocks all new commands until [resume] is called.
     */
    fun panicStop() {
        val cfg: LovenseConfig
        synchronized(stateLock) {
            cfg = _config
            panicStopped = true
            cancelAllPendingCoalescedLocked()
            activeSessions.clear()
            pendingPrompts.clear()
        }
        publishStatus()
        if (cfg.enabled) {
            dispatchImmediateStop(cfg, toyId = null)
        }
    }

    /** Resume haptic output after a panic stop. */
    fun resume() {
        synchronized(stateLock) {
            panicStopped = false
        }
        publishStatus()
    }

    /** Query the local Lovense companion app for paired toys (`GetToys`). */
    suspend fun discoverToys(): LovenseApiResult {
        val cfg = _config
        if (!cfg.enabled) {
            return LovenseApiResult(ok = false, statusCode = 0, message = "Lovense integration is disabled")
        }
        val res = client.sendCommand(cfg, LovenseCommand.GetToys())
        synchronized(stateLock) {
            lastCheckedAtMs = clock()
            if (res.ok) {
                discoveredToys = res.toys
                lastError = null
            } else {
                lastError = res.message.ifBlank { "Unable to reach Lovense companion" }
            }
        }
        publishStatus()
        return res
    }

    /** Send a brief, intensity-clamped test pulse to verify local toy connectivity. */
    suspend fun sendTestPulse(durationSec: Double = 1.5, level: Int = 5): LovenseApiResult {
        val cfg = _config
        if (!cfg.enabled) {
            return LovenseApiResult(ok = false, statusCode = 0, message = "Lovense integration is disabled")
        }
        val cmd = LovenseCommandParser.clampIntensity(
            LovenseCommand.Function(
                action = "Vibrate:${level.coerceIn(1, 20)}",
                timeSec = durationSec.coerceIn(0.5, 5.0),
            ),
            cfg.intensityCap,
        )
        val res = client.sendCommand(cfg, cmd)
        synchronized(stateLock) {
            lastCheckedAtMs = clock()
            lastError = if (res.ok) null else res.message.ifBlank { "Test pulse failed" }
        }
        publishStatus()
        return res
    }

    /** Automatic safety stop triggered by teleport, stand up, or detach. */
    fun onSafetyStop(reason: String = "Safety stop") {
        val cfg: LovenseConfig
        val hadActive: Boolean
        synchronized(stateLock) {
            cfg = _config
            hadActive = activeSessions.isNotEmpty() || toySlots.values.any { it.pendingCommand != null }
            cancelAllPendingCoalescedLocked()
            activeSessions.clear()
        }
        if (hadActive) {
            publishStatus()
            if (cfg.enabled) {
                dispatchImmediateStop(cfg, toyId = null)
            }
        }
    }

    /** Called when an in-world object is killed/detached; stops output if it was controlling toys. */
    fun onObjectRemoved(objectId: UUID) {
        val cfg: LovenseConfig
        val wasControlling: Boolean
        synchronized(stateLock) {
            cfg = _config
            pendingPrompts.remove(objectId)
            wasControlling = activeSessions.remove(objectId) != null
            if (wasControlling) {
                cancelAllPendingCoalescedLocked()
            }
        }
        if (wasControlling) {
            publishStatus()
            if (cfg.enabled) {
                dispatchImmediateStop(cfg, toyId = null)
            }
        }
    }

    /** Called on logout or session teardown: stops toys and clears session-scoped approvals. */
    fun onSessionDisconnected() {
        val cfg: LovenseConfig
        val hadActive: Boolean
        synchronized(stateLock) {
            cfg = _config
            hadActive = activeSessions.isNotEmpty() || toySlots.values.any { it.pendingCommand != null }
            cancelAllPendingCoalescedLocked()
            activeSessions.clear()
            pendingPrompts.clear()
            sessionApprovedObjects.clear()
            sessionApprovedOwners.clear()
            panicStopped = false
        }
        publishStatus()
        if (hadActive && cfg.enabled) {
            dispatchImmediateStop(cfg, toyId = null)
        }
    }

    private fun executeApprovedCommand(
        objectId: UUID,
        objectName: String,
        ownerId: UUID?,
        command: LovenseCommand,
    ) {
        val cfg = _config
        if (!cfg.enabled || panicStopped) return

        when (command) {
            is LovenseCommand.GetToys -> {
                scope.launch {
                    val res = discoverToys()
                    val ch = command.replyChannel
                    if (ch != null && ch > 0) {
                        val reply = formatToysChannelReply(res)
                        onEffect(LovenseEffect.ReplyOnChannel(ch, reply))
                    }
                }
            }

            is LovenseCommand.Stop -> {
                val toyKey = command.toyId?.takeIf { it.isNotBlank() } ?: ALL_TOYS_KEY
                synchronized(stateLock) {
                    if (toyKey == ALL_TOYS_KEY) {
                        cancelAllPendingCoalescedLocked()
                        activeSessions.remove(objectId)
                    } else {
                        toySlots[toyKey]?.let { slot ->
                            slot.pendingCommand = null
                            slot.flushJob?.cancel()
                            slot.flushJob = null
                        }
                        activeSessions.remove(objectId)
                    }
                }
                publishStatus()
                dispatchImmediateStop(cfg, toyId = command.toyId)
                command.replyChannel?.takeIf { it > 0 }?.let { ch ->
                    onEffect(LovenseEffect.ReplyOnChannel(ch, """{"type":"lovense_status","status":"stopped"}"""))
                }
            }

            is LovenseCommand.Function,
            is LovenseCommand.Preset,
            is LovenseCommand.Pattern,
            -> {
                val clamped = LovenseCommandParser.clampIntensity(command, cfg.intensityCap)
                val now = clock()
                val toyKey = clamped.toyId?.takeIf { it.isNotBlank() } ?: ALL_TOYS_KEY

                val dispatchNow: Boolean
                var delayMs = 0L
                synchronized(stateLock) {
                    activeSessions[objectId] = LovenseActiveSession(
                        objectId = objectId,
                        objectName = objectName,
                        ownerId = ownerId,
                        lastCommand = clamped.shortSummary(),
                        lastCommandAtMs = now,
                        targetToyId = clamped.toyId,
                    )
                    val slot = toySlots.getOrPut(toyKey) { ToyDispatchSlot() }
                    val elapsed = now - slot.lastSentAtMs
                    if (cfg.rateLimitWindowMs <= 0L || slot.lastSentAtMs == 0L || elapsed >= cfg.rateLimitWindowMs) {
                        slot.lastSentAtMs = now
                        slot.pendingCommand = null
                        slot.flushJob?.cancel()
                        slot.flushJob = null
                        dispatchNow = true
                    } else {
                        slot.pendingCommand = clamped
                        delayMs = (cfg.rateLimitWindowMs - elapsed).coerceAtLeast(1L)
                        dispatchNow = false
                        if (slot.flushJob == null || slot.flushJob?.isActive != true) {
                            slot.flushJob = scope.launch {
                                delay(delayMs)
                                flushCoalescedToy(toyKey)
                            }
                        }
                    }
                }
                publishStatus()
                if (dispatchNow) {
                    scope.launch {
                        dispatchToClient(cfg, clamped)
                    }
                }
            }
        }
    }

    private suspend fun flushCoalescedToy(toyKey: String) {
        val cfg: LovenseConfig
        val pending: LovenseCommand?
        synchronized(stateLock) {
            cfg = _config
            val slot = toySlots[toyKey]
            pending = slot?.pendingCommand
            if (slot != null) {
                slot.pendingCommand = null
                slot.flushJob = null
                if (pending != null) {
                    slot.lastSentAtMs = clock()
                }
            }
        }
        if (pending != null && cfg.enabled && !panicStopped) {
            dispatchToClient(cfg, pending)
        }
    }

    private fun dispatchImmediateStop(cfg: LovenseConfig, toyId: String?) {
        scope.launch {
            dispatchToClient(cfg, LovenseCommand.Stop(toyId = toyId))
        }
    }

    private suspend fun dispatchToClient(cfg: LovenseConfig, command: LovenseCommand) {
        try {
            val res = client.sendCommand(cfg, command)
            synchronized(stateLock) {
                lastCheckedAtMs = clock()
                lastError = if (res.ok) null else res.message.ifBlank { "Lovense command failed" }
            }
            publishStatus()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            synchronized(stateLock) {
                lastCheckedAtMs = clock()
                lastError = e.message ?: "Lovense command failed"
            }
            publishStatus()
        }
    }

    private fun formatToysChannelReply(res: LovenseApiResult): String {
        val obj = buildJsonObject {
            put("type", "lovense_toys")
            put("status", if (res.ok) "ok" else "error")
            if (!res.ok) put("error", res.message)
            put(
                "toys",
                buildJsonArray {
                    for (toy in res.toys) {
                        add(
                            buildJsonObject {
                                put("id", toy.id)
                                put("name", toy.name)
                                if (toy.nickName.isNotBlank()) put("nickName", toy.nickName)
                                put("status", toy.status)
                                if (toy.battery >= 0) put("battery", toy.battery)
                            },
                        )
                    }
                },
            )
        }
        return obj.toString()
    }

    private fun isApprovedLocked(objectId: UUID, ownerId: UUID?): Boolean {
        if (objectId in sessionApprovedObjects || objectId in _config.trustedObjects) return true
        if (ownerId != null && (ownerId in sessionApprovedOwners || ownerId in _config.trustedOwners)) return true
        return false
    }

    private fun cancelAllPendingCoalescedLocked() {
        for (slot in toySlots.values) {
            slot.pendingCommand = null
            slot.flushJob?.cancel()
            slot.flushJob = null
        }
    }

    private fun publishStatus() {
        val snap = synchronized(stateLock) {
            val state = when {
                !_config.enabled -> LovenseBridgeState.DISABLED
                panicStopped -> LovenseBridgeState.PAUSED_PANIC
                lastError != null -> LovenseBridgeState.ERROR
                discoveredToys.isNotEmpty() || activeSessions.isNotEmpty() -> LovenseBridgeState.CONNECTED
                else -> LovenseBridgeState.IDLE
            }
            LovenseStatusSnapshot(
                enabled = _config.enabled,
                state = state,
                toys = discoveredToys,
                activeSessions = activeSessions.values.toList(),
                pendingPrompts = pendingPrompts.values.toList(),
                panicStopped = panicStopped,
                lastError = lastError,
                lastCheckedAtMs = lastCheckedAtMs,
                intensityCap = _config.intensityCap,
                trustedOwners = _config.trustedOwners,
                sessionApprovedObjects = sessionApprovedObjects.toSet(),
                sessionApprovedOwners = sessionApprovedOwners.toSet(),
            )
        }
        _status.value = snap
    }

    companion object {
        private const val ALL_TOYS_KEY = "__all__"
    }
}
