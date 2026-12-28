package app.linkpoint.core.mcp

import app.linkpoint.core.net.NetworkTransport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.Locale

/** Trigger event categories supported by [AutomationRuleEngine]. */
enum class AutomationTriggerType {
    REGION_ENTER,
    PARCEL_ENTER,
    BATTERY_SAVER,
    THERMAL_THROTTLE,
    BATTERY_OR_THERMAL,
    APP_BACKGROUND,
    BLUETOOTH_AUDIO_CONNECTED,
    BLUETOOTH_AUDIO_DISCONNECTED,
    NETWORK_WIFI,
    NETWORK_CELLULAR,
    ;

    val requiresLocationMatch: Boolean
        get() = this == REGION_ENTER || this == PARCEL_ENTER

    val blocksTeleportSteps: Boolean
        get() = this == REGION_ENTER || this == PARCEL_ENTER

    val defaultDebounceMs: Long
        get() = when (this) {
            REGION_ENTER, PARCEL_ENTER -> DEFAULT_LOCATION_DEBOUNCE_MS
            BATTERY_SAVER, THERMAL_THROTTLE, BATTERY_OR_THERMAL -> DEFAULT_POWER_DEBOUNCE_MS
            APP_BACKGROUND -> DEFAULT_BACKGROUND_DEBOUNCE_MS
            BLUETOOTH_AUDIO_CONNECTED, BLUETOOTH_AUDIO_DISCONNECTED -> DEFAULT_BLUETOOTH_DEBOUNCE_MS
            NETWORK_WIFI, NETWORK_CELLULAR -> DEFAULT_NETWORK_DEBOUNCE_MS
        }

    companion object {
        const val DEFAULT_LOCATION_DEBOUNCE_MS: Long = 3_000L
        const val DEFAULT_POWER_DEBOUNCE_MS: Long = 5_000L
        const val DEFAULT_BACKGROUND_DEBOUNCE_MS: Long = 15_000L
        const val DEFAULT_BLUETOOTH_DEBOUNCE_MS: Long = 3_000L
        const val DEFAULT_NETWORK_DEBOUNCE_MS: Long = 5_000L
        const val DEFAULT_COOLDOWN_MS: Long = 60_000L
        const val MIN_DEBOUNCE_MS: Long = 0L
        const val MAX_DEBOUNCE_MS: Long = 120_000L
        const val MIN_COOLDOWN_MS: Long = 5_000L
        const val MAX_COOLDOWN_MS: Long = 3_600_000L
    }
}

/**
 * User-configured binding connecting a live [AutomationTriggerType] transition to a [QuickRoutine].
 */
data class AutomationRule(
    val id: String,
    val name: String,
    val routineId: String,
    val triggerType: AutomationTriggerType,
    val matchValue: String = "",
    val enabled: Boolean = true,
    val debounceMs: Long = triggerType.defaultDebounceMs,
    val cooldownMs: Long = AutomationTriggerType.DEFAULT_COOLDOWN_MS,
    val gridScope: String = "",
) {
    fun sanitized(): AutomationRule = copy(
        id = id.trim().take(64).ifBlank { "rule_${System.currentTimeMillis()}" },
        name = name.trim().take(64).ifBlank { "Automation Rule" },
        routineId = routineId.trim().take(64),
        matchValue = matchValue.trim().take(96),
        debounceMs = debounceMs.coerceIn(
            AutomationTriggerType.MIN_DEBOUNCE_MS,
            AutomationTriggerType.MAX_DEBOUNCE_MS,
        ),
        cooldownMs = cooldownMs.coerceIn(
            AutomationTriggerType.MIN_COOLDOWN_MS,
            AutomationTriggerType.MAX_COOLDOWN_MS,
        ),
        gridScope = gridScope.trim().lowercase(Locale.ROOT).take(64),
    )
}

/**
 * Immutable snapshot of live session, parcel, power/thermal, device audio, network transport,
 * and lifecycle context fed into [AutomationRuleEngine].
 */
data class AutomationContextSnapshot(
    val regionName: String? = null,
    val regionHandle: Long? = null,
    val parcelLocalId: Int? = null,
    val parcelName: String? = null,
    val batterySaverActive: Boolean = false,
    val thermalThrottlingActive: Boolean = false,
    val appInForeground: Boolean = true,
    val gridScope: String? = null,
    val bluetoothAudioConnected: Boolean = false,
    val bluetoothAudioDeviceLabel: String? = null,
    val networkTransport: NetworkTransport = NetworkTransport.NONE,
)

/**
 * Supported typed step templates for the Routine Builder UI.
 * Every template compiles to a safe, non-destructive [QuickRoutineStep] executed via [McpCatalog].
 */
enum class AutomationStepKind(val toolName: String) {
    OUTFIT("wear_or_detach_inventory"),
    AO_SET("select_ao_set"),
    EEP_ENVIRONMENT("set_eep_environment"),
    LANDMARK("teleport_to_slurl"),
    PRESENCE("send_social_message"),
    CAMERA("set_camera_preset"),
    WEATHER("set_weather"),
    GRAPHICS("configure_viewer_settings"),
    STOP_MOVEMENT("stop_movement"),
    AVATAR_POSE("apply_avatar_pose"),
    CINEMATIC_LOOK("set_cinematic_look"),
    ;

    companion object {
        fun fromToolName(toolName: String): AutomationStepKind? = entries.firstOrNull { it.toolName == toolName }
    }
}

/**
 * Typed step builders ensuring every user-created routine step uses valid, non-destructive
 * [McpCatalog.TOOLS] arguments.
 */
object AutomationStepBuilders {
    const val TELEPORT_TOOL_NAME = "teleport_to_slurl"
    const val TELEPORT_HISTORY_TOOL_NAME = "teleport_history_action"

    fun outfitStep(
        outfitQuery: String,
        replaceOutfit: Boolean = true,
        folderUuid: String? = null,
    ): QuickRoutineStep {
        val clean = outfitQuery.trim().take(96)
        val cleanFolderUuid = folderUuid?.trim()?.takeIf { it.isNotEmpty() }
        return QuickRoutineStep(
            label = if (clean.isNotEmpty()) "Outfit: $clean" else "Wear Outfit",
            toolName = "wear_or_detach_inventory",
            arguments = buildJsonObject {
                put("action", "wear_outfit")
                if (cleanFolderUuid != null) put("folderUuid", cleanFolderUuid)
                put("query", clean)
                put("replaceOutfit", replaceOutfit)
            },
        )
    }

    fun aoSetStep(
        setName: String,
        setId: String? = null,
        enabled: Boolean = true,
    ): QuickRoutineStep {
        val cleanName = setName.trim().take(64)
        return QuickRoutineStep(
            label = if (cleanName.isNotEmpty()) "AO: $cleanName" else "Select AO Set",
            toolName = "select_ao_set",
            arguments = buildJsonObject {
                if (!setId.isNullOrBlank()) put("setId", setId.trim())
                if (cleanName.isNotEmpty()) put("setName", cleanName)
                put("enabled", enabled)
            },
        )
    }

    fun eepEnvironmentStep(
        mode: String = "preset",
        preset: String = "Midday",
    ): QuickRoutineStep {
        val cleanMode = mode.trim().lowercase().ifBlank { "preset" }
        val cleanPreset = preset.trim().take(64)
        val label = if (cleanMode == "shared" || cleanMode == "region") {
            "EEP: Shared Region"
        } else if (cleanPreset.isNotEmpty()) {
            "EEP: $cleanPreset"
        } else {
            "EEP Environment"
        }
        return QuickRoutineStep(
            label = label,
            toolName = "set_eep_environment",
            arguments = buildJsonObject {
                put("mode", cleanMode)
                if (cleanPreset.isNotEmpty()) put("preset", cleanPreset)
            },
        )
    }

    fun landmarkStep(destination: String): QuickRoutineStep {
        val clean = destination.trim().take(160)
        return QuickRoutineStep(
            label = if (clean.isNotEmpty()) "Teleport: $clean" else "Teleport",
            toolName = TELEPORT_TOOL_NAME,
            arguments = buildJsonObject {
                put("destination", clean)
            },
        )
    }

    fun teleportHomeStep(): QuickRoutineStep = QuickRoutineStep(
        label = "Teleport: Home",
        toolName = TELEPORT_HISTORY_TOOL_NAME,
        arguments = buildJsonObject {
            put("action", "home")
        },
    )

    fun presenceStep(presence: String): QuickRoutineStep {
        val normalized = when (presence.trim().lowercase()) {
            "away" -> "away"
            "busy" -> "busy"
            else -> "online"
        }
        val title = normalized.replaceFirstChar { it.uppercase() }
        return QuickRoutineStep(
            label = "Presence: $title",
            toolName = "send_social_message",
            arguments = buildJsonObject {
                put("mode", "presence")
                put("presence", normalized)
            },
        )
    }

    fun cameraStep(preset: String): QuickRoutineStep {
        val normalized = preset.trim().lowercase().ifBlank { "behind" }
        val title = normalized.replaceFirstChar { it.uppercase() }
        return QuickRoutineStep(
            label = "Camera: $title",
            toolName = "set_camera_preset",
            arguments = buildJsonObject {
                put("preset", normalized)
            },
        )
    }

    fun weatherStep(preset: String): QuickRoutineStep {
        val normalized = preset.trim().lowercase().ifBlank { "clear" }
        val title = normalized.split('_').joinToString(" ") { part ->
            part.replaceFirstChar { it.uppercase() }
        }
        return QuickRoutineStep(
            label = "Weather: $title",
            toolName = "set_weather",
            arguments = buildJsonObject {
                put("preset", normalized)
            },
        )
    }

    fun graphicsStep(
        graphicsPreset: String = "medium",
        drawDistanceMeters: Int? = null,
        miniMapVisible: Boolean? = null,
    ): QuickRoutineStep {
        val normalizedPreset = graphicsPreset.trim().lowercase().ifBlank { "medium" }
        val parts = buildList {
            add("${normalizedPreset.replaceFirstChar { it.uppercase() }} Graphics")
            if (drawDistanceMeters != null) add("$drawDistanceMeters m Draw")
            if (miniMapVisible == false) add("Hide Minimap")
            if (miniMapVisible == true) add("Show Minimap")
        }
        return QuickRoutineStep(
            label = parts.joinToString(" · "),
            toolName = "configure_viewer_settings",
            arguments = buildJsonObject {
                put("graphicsPreset", normalizedPreset)
                if (drawDistanceMeters != null) {
                    put("drawDistanceMeters", drawDistanceMeters.coerceIn(32, 512))
                }
                if (miniMapVisible != null) {
                    put("miniMapVisible", miniMapVisible)
                }
            },
        )
    }

    fun stopMovementStep(): QuickRoutineStep = QuickRoutineStep(
        label = "Stop Movement",
        toolName = "stop_movement",
    )

    /** Returns `true` if [step] is an explicit Home teleport step (`teleport_history_action` with `action = "home"`). */
    fun isTeleportHomeStep(step: QuickRoutineStep): Boolean = step.toolName == TELEPORT_HISTORY_TOOL_NAME &&
        (step.arguments["action"] as? JsonPrimitive)?.contentOrNull?.trim()?.equals("home", ignoreCase = true) == true

    /** Returns `true` if [routine] contains a `teleport_to_slurl` or `teleport_history_action(action="home")` step. */
    fun containsTeleportStep(routine: QuickRoutine): Boolean = routine.steps.any { step ->
        step.toolName == TELEPORT_TOOL_NAME || isTeleportHomeStep(step)
    }

    /** Returns `true` if [routine] is safe to bind to an automatic rule of [triggerType]. */
    fun isRoutineSafeForTrigger(
        routine: QuickRoutine,
        triggerType: AutomationTriggerType,
    ): Boolean {
        if (routine.steps.isEmpty()) return false
        if (routine.steps.any { !QuickRoutineRunner.isToolAllowedInRoutine(it.toolName) }) return false
        if (triggerType.blocksTeleportSteps && containsTeleportStep(routine)) return false
        return true
    }

    /** Formats a concise single-line summary of [steps] for rule and routine cards. */
    fun summarizeSteps(steps: List<QuickRoutineStep>): String = steps.take(3).joinToString(" · ") { it.label }
}

/**
 * Curated starter automatic rules shown out-of-the-box (disabled by default until the resident
 * enables them or edits their target region/routine, preventing unexpected background actions).
 */
object DefaultAutomationRules {
    val THERMAL_BATTERY_GUARD = AutomationRule(
        id = "rule_thermal_battery_guard",
        name = "Thermal & Battery Guard",
        routineId = BuiltInRoutines.BATTERY_SAVER.id,
        triggerType = AutomationTriggerType.BATTERY_OR_THERMAL,
        enabled = false,
        debounceMs = AutomationTriggerType.DEFAULT_POWER_DEBOUNCE_MS,
        cooldownMs = AutomationTriggerType.DEFAULT_COOLDOWN_MS,
    )

    val STEALTH_BACKGROUND = AutomationRule(
        id = "rule_stealth_background",
        name = "Stealth Background",
        routineId = BuiltInRoutines.STEALTH_AWAY.id,
        triggerType = AutomationTriggerType.APP_BACKGROUND,
        enabled = false,
        debounceMs = AutomationTriggerType.DEFAULT_BACKGROUND_DEBOUNCE_MS,
        cooldownMs = AutomationTriggerType.DEFAULT_COOLDOWN_MS,
    )

    val STARTER_RULES: List<AutomationRule> = listOf(
        THERMAL_BATTERY_GUARD,
        STEALTH_BACKGROUND,
    )
}

/**
 * Versioned JSON serializer/deserializer for custom [QuickRoutine] definitions and
 * [AutomationRule] bindings persisted in `Prefs` and exported via `SettingsBackupCodec`.
 *
 * Fail-closed invariants:
 * - Unknown/corrupt JSON payloads decode to empty lists without throwing.
 * - Any step referencing a `WORLD_BUILD`, `requireConfirmationFloor`, or unknown MCP tool is
 *   stripped during decode and encode.
 */
object AutomationStorageCodec {
    const val SCHEMA_VERSION: Int = 1

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    fun encodeCustomRoutines(routines: List<QuickRoutine>): String {
        val sanitized = routines.mapNotNull { routine -> sanitizeRoutine(routine) }
        val root = buildJsonObject {
            put("schemaVersion", SCHEMA_VERSION)
            put(
                "routines",
                buildJsonArray {
                    for (routine in sanitized) {
                        add(
                            buildJsonObject {
                                put("id", routine.id)
                                put("name", routine.name)
                                put("summary", routine.summary)
                                put("icon", routine.icon.name)
                                put(
                                    "steps",
                                    buildJsonArray {
                                        for (step in routine.steps) {
                                            add(
                                                buildJsonObject {
                                                    put("label", step.label)
                                                    put("toolName", step.toolName)
                                                    put("arguments", step.arguments)
                                                },
                                            )
                                        }
                                    },
                                )
                            },
                        )
                    }
                },
            )
        }
        return root.toString()
    }

    fun decodeCustomRoutines(raw: String?): List<QuickRoutine> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val root = json.parseToJsonElement(raw).jsonObject
            val version = root["schemaVersion"]?.jsonPrimitive?.intOrNull ?: return emptyList()
            if (version != SCHEMA_VERSION) return emptyList()
            val array = root["routines"]?.jsonArray ?: return emptyList()
            array.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
                val summary = obj["summary"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val iconName = obj["icon"]?.jsonPrimitive?.contentOrNull
                val icon = iconName?.let { runCatching { QuickRoutineIcon.valueOf(it) }.getOrNull() }
                    ?: QuickRoutineIcon.AUTO_AWESOME
                val stepsArray = obj["steps"] as? JsonArray ?: return@mapNotNull null
                val steps = stepsArray.mapNotNull { stepElem ->
                    val stepObj = stepElem as? JsonObject ?: return@mapNotNull null
                    val toolName = stepObj["toolName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (!QuickRoutineRunner.isToolAllowedInRoutine(toolName)) return@mapNotNull null
                    val label = stepObj["label"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        .ifEmpty { McpCatalog.TOOLS_BY_NAME[toolName]?.title ?: toolName }
                    val args = (stepObj["arguments"] as? JsonObject) ?: buildJsonObject {}
                    QuickRoutineStep(label = label.take(80), toolName = toolName, arguments = args)
                }
                if (steps.isEmpty()) return@mapNotNull null
                QuickRoutine(
                    id = id.take(64),
                    name = name.take(64),
                    summary = summary.ifBlank { AutomationStepBuilders.summarizeSteps(steps) }.take(160),
                    icon = icon,
                    steps = steps,
                    isBuiltIn = false,
                )
            }
        }.getOrDefault(emptyList())
    }

    fun encodeRules(rules: List<AutomationRule>): String {
        val sanitized = rules.map { it.sanitized() }.filter { it.routineId.isNotEmpty() }
        val root = buildJsonObject {
            put("schemaVersion", SCHEMA_VERSION)
            put(
                "rules",
                buildJsonArray {
                    for (rule in sanitized) {
                        add(
                            buildJsonObject {
                                put("id", rule.id)
                                put("name", rule.name)
                                put("routineId", rule.routineId)
                                put("triggerType", rule.triggerType.name)
                                put("matchValue", rule.matchValue)
                                put("enabled", rule.enabled)
                                put("debounceMs", rule.debounceMs)
                                put("cooldownMs", rule.cooldownMs)
                                if (rule.gridScope.isNotEmpty()) {
                                    put("gridScope", rule.gridScope)
                                }
                            },
                        )
                    }
                },
            )
        }
        return root.toString()
    }

    /**
     * Decodes persisted rules, or returns `null` when [raw] is null/blank (signaling "not yet
     * initialized" so the host can seed [DefaultAutomationRules.STARTER_RULES]).
     */
    fun decodeRules(raw: String?): List<AutomationRule>? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val root = json.parseToJsonElement(raw).jsonObject
            val version = root["schemaVersion"]?.jsonPrimitive?.intOrNull ?: return emptyList()
            if (version != SCHEMA_VERSION) return emptyList()
            val array = root["rules"]?.jsonArray ?: return emptyList()
            array.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val routineId = obj["routineId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val triggerRaw = obj["triggerType"]?.jsonPrimitive?.contentOrNull
                val triggerType = triggerRaw?.let {
                    runCatching { AutomationTriggerType.valueOf(it) }.getOrNull()
                } ?: return@mapNotNull null
                if (id.isEmpty() || name.isEmpty() || routineId.isEmpty()) return@mapNotNull null
                AutomationRule(
                    id = id,
                    name = name,
                    routineId = routineId,
                    triggerType = triggerType,
                    matchValue = obj["matchValue"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true,
                    debounceMs = obj["debounceMs"]?.jsonPrimitive?.longOrNull
                        ?: triggerType.defaultDebounceMs,
                    cooldownMs = obj["cooldownMs"]?.jsonPrimitive?.longOrNull
                        ?: AutomationTriggerType.DEFAULT_COOLDOWN_MS,
                    gridScope = obj["gridScope"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                ).sanitized()
            }
        }.getOrDefault(emptyList())
    }

    /** Sanitizes a custom routine, stripping any disallowed tools and enforcing safe limits. */
    fun sanitizeRoutine(routine: QuickRoutine): QuickRoutine? {
        val safeSteps = routine.steps.filter { QuickRoutineRunner.isToolAllowedInRoutine(it.toolName) }
        if (safeSteps.isEmpty()) return null
        val cleanName = routine.name.trim().take(64).ifBlank { "Custom Routine" }
        val cleanId = routine.id.trim().take(64).ifBlank { "custom_${System.currentTimeMillis()}" }
        val cleanSummary = routine.summary.trim().ifBlank { AutomationStepBuilders.summarizeSteps(safeSteps) }.take(160)
        return routine.copy(
            id = cleanId,
            name = cleanName,
            summary = cleanSummary,
            steps = safeSteps,
            isBuiltIn = false,
        )
    }

    /** Helper to read a string argument from a [QuickRoutineStep]. */
    fun QuickRoutineStep.stringArg(key: String): String = (arguments[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    /** Helper to read a boolean argument from a [QuickRoutineStep]. */
    fun QuickRoutineStep.boolArg(key: String, default: Boolean = false): Boolean = (arguments[key] as? JsonPrimitive)?.booleanOrNull ?: default

    /** Helper to read an int argument from a [QuickRoutineStep]. */
    fun QuickRoutineStep.intArg(key: String): Int? = (arguments[key] as? JsonPrimitive)?.intOrNull
}
