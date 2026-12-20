package app.linkpoint.core.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicBoolean

/** Semantic icon identifier for curated and custom Quick Routines (mapped to Material icons in `:app`). */
enum class QuickRoutineIcon {
    PHOTO_CAMERA,
    MUSIC_NOTE,
    BATTERY_SAVER,
    DARK_MODE,
    SHIELD,
    CHECKROOM,
    ACCESSIBILITY,
    WB_SUNNY,
    PLACE,
    TUNE,
    AUTO_AWESOME,
}

/** Single ordered MCP tool invocation within a [QuickRoutine]. */
data class QuickRoutineStep(
    val label: String,
    val toolName: String,
    val arguments: JsonObject = buildJsonObject {},
)

/** Curated or user-authored multi-step on-device automation routine built from safe [McpCatalog.TOOLS]. */
data class QuickRoutine(
    val id: String,
    val name: String,
    val summary: String,
    val icon: QuickRoutineIcon,
    val steps: List<QuickRoutineStep>,
    val isBuiltIn: Boolean = true,
)

/** Observable lifecycle state of [QuickRoutineRunner]. */
sealed class QuickRoutineStatus {
    data object Idle : QuickRoutineStatus()

    data class Running(
        val routineId: String,
        val routineName: String,
        val stepIndex: Int,
        val totalSteps: Int,
        val stepLabel: String,
        val stepToolName: String,
        val triggerSource: String? = null,
    ) : QuickRoutineStatus()

    data class Completed(
        val routineId: String,
        val routineName: String,
        val stepsExecuted: Int,
        val summary: String,
        val triggerSource: String? = null,
    ) : QuickRoutineStatus()

    data class Cancelled(
        val routineId: String,
        val routineName: String,
        val completedSteps: Int,
        val totalSteps: Int,
        val reason: String,
    ) : QuickRoutineStatus()

    data class Failed(
        val routineId: String,
        val routineName: String,
        val failedStepIndex: Int,
        val totalSteps: Int,
        val failedStepLabel: String,
        val failedToolName: String,
        val errorMessage: String,
    ) : QuickRoutineStatus()
}

/**
 * Curated on-device Quick Routines catalog.
 *
 * Every routine only invokes safe, non-destructive tools from [McpCatalog.TOOLS] and never
 * includes [McpToolCategory.WORLD_BUILD] tools (`rez_prim`, `rename_object`).
 */
object BuiltInRoutines {
    val PHOTO_STUDIO = QuickRoutine(
        id = "photo_studio",
        name = "Photo Studio",
        summary = "Front camera, portrait look, editorial pose, and clear weather",
        icon = QuickRoutineIcon.PHOTO_CAMERA,
        steps = listOf(
            QuickRoutineStep(
                label = "Front Camera",
                toolName = "set_camera_preset",
                arguments = buildJsonObject { put("preset", "front") },
            ),
            QuickRoutineStep(
                label = "Portrait Look",
                toolName = "set_cinematic_look",
                arguments = buildJsonObject {
                    put("filter", "golden_film")
                    put("dofEnabled", true)
                    put("focusDistanceMeters", 2.5)
                },
            ),
            QuickRoutineStep(
                label = "Editorial Pose",
                toolName = "apply_avatar_pose",
                arguments = buildJsonObject { put("preset", "editorial") },
            ),
            QuickRoutineStep(
                label = "Clear Weather",
                toolName = "set_weather",
                arguments = buildJsonObject { put("preset", "clear") },
            ),
        ),
    )

    val CLUB_ARRIVAL = QuickRoutine(
        id = "club_arrival",
        name = "Club Arrival",
        summary = "Online presence, balanced venue graphics, and neon look",
        icon = QuickRoutineIcon.MUSIC_NOTE,
        steps = listOf(
            QuickRoutineStep(
                label = "Online Presence",
                toolName = "send_social_message",
                arguments = buildJsonObject {
                    put("mode", "presence")
                    put("presence", "online")
                },
            ),
            QuickRoutineStep(
                label = "Venue Graphics",
                toolName = "configure_viewer_settings",
                arguments = buildJsonObject {
                    put("graphicsPreset", "medium")
                    put("drawDistanceMeters", 96)
                },
            ),
            QuickRoutineStep(
                label = "Cyber Neon Look",
                toolName = "set_cinematic_look",
                arguments = buildJsonObject {
                    put("filter", "cyber_neon")
                    put("dofEnabled", false)
                },
            ),
        ),
    )

    val BATTERY_SAVER = QuickRoutine(
        id = "battery_saver",
        name = "Battery Saver",
        summary = "Low graphics preset, 64 m draw distance, and hidden minimap",
        icon = QuickRoutineIcon.BATTERY_SAVER,
        steps = listOf(
            QuickRoutineStep(
                label = "Low Graphics",
                toolName = "configure_viewer_settings",
                arguments = buildJsonObject { put("graphicsPreset", "low") },
            ),
            QuickRoutineStep(
                label = "64 m Draw Distance",
                toolName = "configure_viewer_settings",
                arguments = buildJsonObject { put("drawDistanceMeters", 64) },
            ),
            QuickRoutineStep(
                label = "Hide Minimap",
                toolName = "configure_viewer_settings",
                arguments = buildJsonObject { put("miniMapVisible", false) },
            ),
        ),
    )

    val STEALTH_AWAY = QuickRoutine(
        id = "stealth_away",
        name = "Stealth Away",
        summary = "Stop movement, set presence to Away, and reset avatar pose",
        icon = QuickRoutineIcon.DARK_MODE,
        steps = listOf(
            QuickRoutineStep(
                label = "Stop Movement",
                toolName = "stop_movement",
            ),
            QuickRoutineStep(
                label = "Away Presence",
                toolName = "send_social_message",
                arguments = buildJsonObject {
                    put("mode", "presence")
                    put("presence", "away")
                },
            ),
            QuickRoutineStep(
                label = "Reset Pose",
                toolName = "apply_avatar_pose",
                arguments = buildJsonObject { put("preset", "reset") },
            ),
        ),
    )

    val SAFETY_CHECK = QuickRoutine(
        id = "safety_check",
        name = "Safety Check",
        summary = "Stop movement, inspect RLVa status, and scan nearby avatars",
        icon = QuickRoutineIcon.SHIELD,
        steps = listOf(
            QuickRoutineStep(
                label = "Stop Movement",
                toolName = "stop_movement",
            ),
            QuickRoutineStep(
                label = "Avatar & RLVa Status",
                toolName = "get_avatar_status",
            ),
            QuickRoutineStep(
                label = "Nearby Avatars Scan",
                toolName = "get_nearby_avatars",
            ),
        ),
    )

    val PRIVACY_SHIELD = QuickRoutine(
        id = "privacy_shield",
        name = "Privacy Shield",
        summary = "Mask L$ balance, region title, nameplates, hover text, and alert previews",
        icon = QuickRoutineIcon.SHIELD,
        steps = listOf(
            QuickRoutineStep(
                label = "Enable Privacy Shield",
                toolName = "configure_viewer_settings",
                arguments = buildJsonObject { put("privacyShieldEnabled", true) },
            ),
        ),
    )

    val ALL: List<QuickRoutine> = listOf(
        PHOTO_STUDIO,
        CLUB_ARRIVAL,
        BATTERY_SAVER,
        STEALTH_AWAY,
        SAFETY_CHECK,
        PRIVACY_SHIELD,
    )

    fun byId(id: String): QuickRoutine? = ALL.firstOrNull { it.id == id }
}

/**
 * Pure-JVM on-device sequential runner for curated [QuickRoutine] workflows.
 *
 * Executes every step in-process through [McpPolicyController.authorizeAndExecuteTool] over
 * [McpSessionBridge] with `clientName = "Quick Routine"`, enforcing single active routine
 * execution, non-destructive guardrails, and immediate cancellation on user Stop or Emergency
 * Kill Switch.
 */
class QuickRoutineRunner(
    private val policy: McpPolicyController,
    private val bridge: McpSessionBridge,
    private val clientName: String = DEFAULT_CLIENT_NAME,
) {
    private val stateLock = Any()
    private val runningFlag = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)

    @Volatile
    private var stopReason: String = DEFAULT_STOP_REASON

    @Volatile
    private var activeJob: Job? = null

    private val _status = MutableStateFlow<QuickRoutineStatus>(QuickRoutineStatus.Idle)
    val status: StateFlow<QuickRoutineStatus> = _status.asStateFlow()

    val isRunning: Boolean
        get() = runningFlag.get()

    /**
     * Launch [routine] asynchronously in [scope]. Returns `false` if another routine is already
     * running (single-flight guarantee).
     */
    fun start(
        routine: QuickRoutine,
        scope: CoroutineScope,
        triggerSource: String? = null,
        userInitiated: Boolean = true,
    ): Boolean {
        synchronized(stateLock) {
            if (!runningFlag.compareAndSet(false, true)) {
                return false
            }
            stopRequested.set(false)
            stopReason = DEFAULT_STOP_REASON
            activeJob = scope.launch {
                executeOwned(
                    routine = routine,
                    triggerSource = triggerSource,
                    userInitiated = userInitiated,
                )
            }
            return true
        }
    }

    /**
     * Run [routine] sequentially on the caller's coroutine. Returns the terminal
     * [QuickRoutineStatus], or the current active [QuickRoutineStatus] if another routine is
     * already running.
     */
    suspend fun run(
        routine: QuickRoutine,
        triggerSource: String? = null,
        userInitiated: Boolean = true,
        clientNameOverride: String? = null,
    ): QuickRoutineStatus {
        if (!runningFlag.compareAndSet(false, true)) {
            return _status.value
        }
        stopRequested.set(false)
        stopReason = DEFAULT_STOP_REASON
        return executeOwned(
            routine = routine,
            triggerSource = triggerSource,
            userInitiated = userInitiated,
            clientNameOverride = clientNameOverride,
        )
    }

    /**
     * Cancel any in-progress routine, halt avatar movement, and log the cancellation in
     * [McpPolicyController.auditLog].
     */
    fun stop(reason: String = DEFAULT_STOP_REASON) {
        val currentStatus = _status.value
        val wasRunning = runningFlag.get()
        stopReason = reason
        stopRequested.set(true)

        val jobToCancel = synchronized(stateLock) {
            val job = activeJob
            activeJob = null
            job
        }
        jobToCancel?.cancel(CancellationException(reason))

        if (wasRunning && currentStatus is QuickRoutineStatus.Running) {
            bridge.onKillSwitchTriggered()
            policy.recordAuditEvent(
                clientName = clientName,
                action = "ROUTINE_CANCELLED",
                summary = "${currentStatus.routineName} cancelled at step ${currentStatus.stepIndex}/${currentStatus.totalSteps}",
                decision = McpAuditDecision.DENIED_BY_USER,
                note = reason,
            )
            _status.value = QuickRoutineStatus.Cancelled(
                routineId = currentStatus.routineId,
                routineName = currentStatus.routineName,
                completedSteps = (currentStatus.stepIndex - 1).coerceAtLeast(0),
                totalSteps = currentStatus.totalSteps,
                reason = reason,
            )
        }
    }

    /** Called when the Emergency Kill Switch is engaged to immediately halt any active routine. */
    fun onKillSwitchTriggered() {
        val currentStatus = _status.value
        stopReason = KILL_SWITCH_REASON
        stopRequested.set(true)

        val jobToCancel = synchronized(stateLock) {
            val job = activeJob
            activeJob = null
            job
        }
        jobToCancel?.cancel(CancellationException(KILL_SWITCH_REASON))

        if (currentStatus is QuickRoutineStatus.Running) {
            _status.value = QuickRoutineStatus.Cancelled(
                routineId = currentStatus.routineId,
                routineName = currentStatus.routineName,
                completedSteps = (currentStatus.stepIndex - 1).coerceAtLeast(0),
                totalSteps = currentStatus.totalSteps,
                reason = KILL_SWITCH_REASON,
            )
        }
    }

    /** Dismiss a terminal banner (`Completed`, `Cancelled`, `Failed`) back to [QuickRoutineStatus.Idle]. */
    fun dismissStatus() {
        if (_status.value !is QuickRoutineStatus.Running) {
            _status.value = QuickRoutineStatus.Idle
        }
    }

    private suspend fun executeOwned(
        routine: QuickRoutine,
        triggerSource: String? = null,
        userInitiated: Boolean = true,
        clientNameOverride: String? = null,
    ): QuickRoutineStatus {
        val effectiveClientName = clientNameOverride?.takeIf { it.isNotBlank() } ?: clientName
        var completedSteps = 0
        try {
            // Defense-in-depth guardrail: never allow WORLD_BUILD or confirmation-floor tools in routines.
            val forbiddenStep = routine.steps.firstOrNull { step ->
                !isToolAllowedInRoutine(step.toolName)
            }
            if (forbiddenStep != null) {
                val failed = QuickRoutineStatus.Failed(
                    routineId = routine.id,
                    routineName = routine.name,
                    failedStepIndex = routine.steps.indexOf(forbiddenStep) + 1,
                    totalSteps = routine.steps.size,
                    failedStepLabel = forbiddenStep.label,
                    failedToolName = forbiddenStep.toolName,
                    errorMessage = "Blocked: Quick Routines cannot execute world-building or restricted tool '${forbiddenStep.toolName}'.",
                )
                _status.value = failed
                return failed
            }

            if (policy.killSwitchEngaged.value) {
                policy.recordAuditEvent(
                    clientName = effectiveClientName,
                    action = "ROUTINE_BLOCKED",
                    summary = "${routine.name} blocked by Emergency Kill Switch",
                    decision = McpAuditDecision.KILLED,
                    note = KILL_SWITCH_REASON,
                )
                val cancelled = QuickRoutineStatus.Cancelled(
                    routineId = routine.id,
                    routineName = routine.name,
                    completedSteps = 0,
                    totalSteps = routine.steps.size,
                    reason = KILL_SWITCH_REASON,
                )
                _status.value = cancelled
                return cancelled
            }

            for ((idx, step) in routine.steps.withIndex()) {
                currentCoroutineContext().ensureActive()

                if (policy.killSwitchEngaged.value) {
                    val cancelled = QuickRoutineStatus.Cancelled(
                        routineId = routine.id,
                        routineName = routine.name,
                        completedSteps = completedSteps,
                        totalSteps = routine.steps.size,
                        reason = KILL_SWITCH_REASON,
                    )
                    _status.value = cancelled
                    return cancelled
                }

                if (stopRequested.get()) {
                    val cancelled = QuickRoutineStatus.Cancelled(
                        routineId = routine.id,
                        routineName = routine.name,
                        completedSteps = completedSteps,
                        totalSteps = routine.steps.size,
                        reason = stopReason,
                    )
                    _status.value = cancelled
                    return cancelled
                }

                _status.value = QuickRoutineStatus.Running(
                    routineId = routine.id,
                    routineName = routine.name,
                    stepIndex = idx + 1,
                    totalSteps = routine.steps.size,
                    stepLabel = step.label,
                    stepToolName = step.toolName,
                    triggerSource = triggerSource,
                )

                val result = policy.authorizeAndExecuteTool(
                    clientName = effectiveClientName,
                    toolName = step.toolName,
                    arguments = step.arguments,
                    bridge = bridge,
                    userInitiated = userInitiated,
                )

                if (policy.killSwitchEngaged.value) {
                    val cancelled = QuickRoutineStatus.Cancelled(
                        routineId = routine.id,
                        routineName = routine.name,
                        completedSteps = completedSteps,
                        totalSteps = routine.steps.size,
                        reason = KILL_SWITCH_REASON,
                    )
                    _status.value = cancelled
                    return cancelled
                }

                if (stopRequested.get()) {
                    val cancelled = QuickRoutineStatus.Cancelled(
                        routineId = routine.id,
                        routineName = routine.name,
                        completedSteps = completedSteps,
                        totalSteps = routine.steps.size,
                        reason = stopReason,
                    )
                    _status.value = cancelled
                    return cancelled
                }

                if (result.isError) {
                    val failed = QuickRoutineStatus.Failed(
                        routineId = routine.id,
                        routineName = routine.name,
                        failedStepIndex = idx + 1,
                        totalSteps = routine.steps.size,
                        failedStepLabel = step.label,
                        failedToolName = step.toolName,
                        errorMessage = result.text,
                    )
                    _status.value = failed
                    return failed
                }

                completedSteps = idx + 1
            }

            val completed = QuickRoutineStatus.Completed(
                routineId = routine.id,
                routineName = routine.name,
                stepsExecuted = completedSteps,
                summary = triggerSource ?: "${routine.name} complete ($completedSteps steps)",
                triggerSource = triggerSource,
            )
            _status.value = completed
            return completed
        } catch (e: CancellationException) {
            if (_status.value !is QuickRoutineStatus.Cancelled) {
                _status.value = QuickRoutineStatus.Cancelled(
                    routineId = routine.id,
                    routineName = routine.name,
                    completedSteps = completedSteps,
                    totalSteps = routine.steps.size,
                    reason = if (policy.killSwitchEngaged.value) KILL_SWITCH_REASON else stopReason,
                )
            }
            throw e
        } finally {
            synchronized(stateLock) {
                activeJob = null
                runningFlag.set(false)
            }
        }
    }

    companion object {
        const val DEFAULT_CLIENT_NAME = "Quick Routine"
        const val DEFAULT_STOP_REASON = "Stopped by user"
        const val KILL_SWITCH_REASON = "Halted by Emergency Kill Switch"

        /**
         * Returns `true` iff [toolName] is a known non-destructive MCP tool that is allowed inside
         * manual and automated routines (never [McpToolCategory.WORLD_BUILD] or
         * [McpToolDefinition.requireConfirmationFloor]).
         */
        fun isToolAllowedInRoutine(toolName: String): Boolean {
            val def = McpCatalog.TOOLS_BY_NAME[toolName] ?: return false
            return def.category != McpToolCategory.WORLD_BUILD && !def.requireConfirmationFloor
        }
    }
}
