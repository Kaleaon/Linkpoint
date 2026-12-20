package app.linkpoint.viewer

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Intent
import android.os.Build
import app.linkpoint.core.env.WeatherSettings
import app.linkpoint.core.mcp.AutomationRule
import app.linkpoint.core.mcp.AutomationStorageCodec
import app.linkpoint.core.mcp.BuiltInRoutines
import app.linkpoint.core.mcp.McpAccessScope
import app.linkpoint.core.mcp.McpApprovalChoice
import app.linkpoint.core.mcp.McpAuditDecision
import app.linkpoint.core.mcp.McpExecutionResult
import app.linkpoint.core.mcp.McpPermissionProfile
import app.linkpoint.core.mcp.McpToolPermission
import app.linkpoint.core.mcp.QuickRoutine
import app.linkpoint.core.mcp.QuickRoutineRunner
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.viewer.world.GraphicsQualitySnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.encoding.Base64

internal const val MCP_BACKGROUND_START_MESSAGE =
    "MCP server cannot start while Linkpoint is in the background. Return to the app to resume."

/**
 * Returns true when starting or updating [McpBridgeService] via `startForegroundService` is safe:
 * below Android 12 (API 31) background foreground-service starts are allowed, and on Android 12+
 * either the app is in the foreground or [McpBridgeService] is already running (safe to update in
 * place while the app is in the background).
 */
internal fun shouldStartMcpForegroundService(
    appInForeground: Boolean,
    serviceRunning: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean = sdkInt < Build.VERSION_CODES.S || appInForeground || serviceRunning

/**
 * Guards [McpBridgeService] foreground startup against Android 12+ background start restrictions,
 * resetting `prefs.mcpEnabled` to `false` and publishing [MCP_BACKGROUND_START_MESSAGE] when
 * denied from the background or when `startForegroundService` throws
 * [ForegroundServiceStartNotAllowedException].
 */
internal fun startMcpForegroundService(
    appInForeground: Boolean,
    serviceRunning: Boolean,
    setMcpEnabled: (Boolean) -> Unit,
    updateStatus: (McpRuntimeStatus) -> Unit,
    startForegroundService: () -> Unit,
    sdkInt: Int = Build.VERSION.SDK_INT,
    backgroundStartMessage: String = MCP_BACKGROUND_START_MESSAGE,
    foregroundServiceFailureMessage: String = "Could not start MCP foreground service",
) {
    if (!shouldStartMcpForegroundService(
            appInForeground = appInForeground,
            serviceRunning = serviceRunning,
            sdkInt = sdkInt,
        )
    ) {
        setMcpEnabled(false)
        updateStatus(McpRuntimeStatus.Failed(backgroundStartMessage))
        return
    }
    try {
        startForegroundService()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        setMcpEnabled(false)
        if (sdkInt >= Build.VERSION_CODES.S &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            e is ForegroundServiceStartNotAllowedException
        ) {
            updateStatus(McpRuntimeStatus.Failed(backgroundStartMessage))
        } else {
            updateStatus(
                McpRuntimeStatus.Failed(e.message ?: foregroundServiceFailureMessage),
            )
        }
    }
}

/** Non-blocking banner state surfaced when an automatic rule runs or completes with Undo. */
data class AutomationBannerState(
    val executionId: Long,
    val ruleName: String,
    val routineName: String,
    val message: String,
    val canUndo: Boolean,
    val isRunning: Boolean,
)

/** Snapshot of restorable local viewer settings captured right before an automatic rule executes. */
internal data class AutomationUndoSnapshot(
    val graphics: GraphicsQualitySnapshot,
    val miniMapVisible: Boolean,
    val presenceStatus: PresenceStatus,
    val aoEnabled: Boolean,
    val aoActiveSetId: String,
    val skyPreset: String,
    val skyAzimuthDeg: Float,
    val skyElevationDeg: Float,
    val skyActiveAssetId: UUID?,
    val weather: WeatherSettings,
    val cinematicLook: CinematicLookSettings,
)

/**
 * Cohesive feature controller for Local & Internet MCP Server control, safety policy,
 * token rotation, custom Quick Routines, and event-driven Automation Rules, delegated from [ViewerHost].
 */
internal class ViewerHostMcpController(
    private val host: ViewerHost,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val isAppInForeground: () -> Boolean = { host.appInForeground.value },
    private val isServiceRunning: () -> Boolean = { McpBridgeService.activeInstance != null },
    private val sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT },
    private val startForegroundServiceAction: (Intent) -> Unit = { host.app.startForegroundService(it) },
    private val stopServiceAction: (Intent) -> Unit = { host.app.stopService(it) },
    private val scope: CoroutineScope = host.scope,
) {
    @Volatile
    private var lastUndoSnapshot: AutomationUndoSnapshot? = null

    private val startJobLock = Any()

    @Volatile
    private var startJob: Job? = null

    private val startGeneration = AtomicLong(0L)

    fun setMcpServerEnabled(enabled: Boolean) {
        val scopeMode = host.mcpAccessScope.value
        val intent = Intent(host.app, McpBridgeService::class.java)
            .putExtra(McpBridgeService.EXTRA_ENABLED, enabled)
            .putExtra(McpBridgeService.EXTRA_SCOPE, scopeMode.name)
            .putExtra(
                McpBridgeService.EXTRA_LAN_ENABLED,
                scopeMode == McpAccessScope.LAN || scopeMode == McpAccessScope.REMOTE_PUBLIC,
            )
            .putExtra(McpBridgeService.EXTRA_PUBLIC_URL, host.mcpPublicEndpointUrl.value)
            .putExtra(McpBridgeService.EXTRA_RELAY_URL, host.mcpRelayUrl.value)
            .putExtra(McpBridgeService.EXTRA_PORT, host.mcpPort.value)
        if (enabled) {
            if (synchronized(startJobLock) { startJob?.isActive == true }) {
                return
            }
            // Fresh agent token per enable (Joe, Dec 18, 2026): a block
            // pasted from a previous session stops working, and toggling
            // MCP off revokes reachability until the next enable mints a
            // new token. Only on a stopped -> enabled transition, so
            // scope/URL/port restarts while running keep the live block
            // valid. Relay scope also mints a fresh room + app token
            // (below), so the relay's TOFU pin never locks the phone
            // out: a new room has no pin yet.
            val freshEnable = host.mcpStatus.value !is McpRuntimeStatus.Running &&
                host.mcpStatus.value !is McpRuntimeStatus.Starting
            if (freshEnable) {
                if (!shouldStartMcpForegroundService(
                        appInForeground = isAppInForeground(),
                        serviceRunning = isServiceRunning(),
                        sdkInt = sdkIntProvider(),
                    )
                ) {
                    host.prefs.mcpEnabled = false
                    McpRuntime.updateStatus(McpRuntimeStatus.Failed(MCP_BACKGROUND_START_MESSAGE))
                    return
                }
                val launched = synchronized(startJobLock) {
                    if (startJob?.isActive == true) {
                        return
                    }
                    host.prefs.mcpEnabled = true
                    McpRuntime.updateStatus(McpRuntimeStatus.Starting)
                    val generation = startGeneration.incrementAndGet()
                    val job = scope.launch(ioDispatcher) {
                        try {
                            host.mcpTokensMutex.withLock {
                                ensureActive()
                                if (startGeneration.get() != generation || !host.prefs.mcpEnabled) {
                                    return@withLock
                                }
                                host.mcpBearerToken.value = host.prefs.rotateMcpBearerToken()
                                if (scopeMode == McpAccessScope.INTERNET_RELAY) {
                                    // Shared relay spec: fresh room + app token
                                    // per enable too, so the old pasted block's
                                    // address dies with the old tokens. The
                                    // phone dials out to the relay; no PC, no
                                    // inbound port, reachable from anywhere.
                                    host.mcpRelayToken.value = host.prefs.rotateMcpRelayToken()
                                    val room = ByteArray(18).also {
                                        java.security.SecureRandom().nextBytes(it)
                                    }
                                    val roomId = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(room)
                                    val relayUrl =
                                        "wss://linkpoint-mcp-relay.kalaeon.workers.dev" +
                                            "/relay/$roomId?role=app"
                                    host.prefs.mcpRelayUrl = relayUrl
                                    host.mcpRelayUrl.value = relayUrl
                                    intent.putExtra(McpBridgeService.EXTRA_RELAY_URL, relayUrl)
                                }
                            }
                            withContext(mainDispatcher) {
                                if (!isActive || startGeneration.get() != generation || !host.prefs.mcpEnabled) {
                                    return@withContext
                                }
                                startMcpService(intent)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (startGeneration.get() == generation) {
                                host.prefs.mcpEnabled = false
                                McpRuntime.updateStatus(
                                    McpRuntimeStatus.Failed(
                                        e.message ?: "Could not start MCP foreground service",
                                    ),
                                )
                            }
                        } finally {
                            val selfJob = coroutineContext[Job]
                            synchronized(startJobLock) {
                                if (startJob === selfJob) {
                                    startJob = null
                                }
                            }
                        }
                    }
                    if (!job.isCompleted) {
                        startJob = job
                    }
                    job
                }
                val _ = launched
                host.ensureMcpTokensLoadedAsync()
            } else {
                host.prefs.mcpEnabled = true
                host.ensureMcpTokensLoadedAsync()
                startMcpService(intent)
            }
        } else {
            host.prefs.mcpEnabled = false
            startGeneration.incrementAndGet()
            val activeJob = synchronized(startJobLock) {
                val current = startJob
                startJob = null
                current
            }
            activeJob?.cancel()
            stopServiceAction(Intent(host.app, McpBridgeService::class.java))
            McpRuntime.updateStatus(McpRuntimeStatus.Stopped)
            McpRuntime.updateRelayState(McpRelayConnectionState())
        }
    }

    private fun startMcpService(intent: Intent) {
        startMcpForegroundService(
            appInForeground = isAppInForeground(),
            serviceRunning = isServiceRunning(),
            setMcpEnabled = { host.prefs.mcpEnabled = it },
            updateStatus = { McpRuntime.updateStatus(it) },
            startForegroundService = { startForegroundServiceAction(intent) },
            sdkInt = sdkIntProvider(),
        )
    }

    fun setMcpAccessScope(scopeMode: McpAccessScope) {
        host.prefs.mcpAccessScope = scopeMode
        host.mcpAccessScope.value = scopeMode
        host.mcpLanEnabled.value =
            scopeMode == McpAccessScope.LAN || scopeMode == McpAccessScope.REMOTE_PUBLIC
        if (host.mcpStatus.value is McpRuntimeStatus.Running) {
            setMcpServerEnabled(true)
        }
    }

    fun setMcpLanEnabled(lan: Boolean) {
        setMcpAccessScope(if (lan) McpAccessScope.LAN else McpAccessScope.LOOPBACK)
    }

    fun setMcpPublicEndpointUrl(url: String) {
        val cleaned = url.trim()
        host.prefs.mcpPublicEndpointUrl = cleaned
        host.mcpPublicEndpointUrl.value = host.prefs.mcpPublicEndpointUrl
        if (host.mcpStatus.value is McpRuntimeStatus.Running &&
            host.mcpAccessScope.value == McpAccessScope.REMOTE_PUBLIC
        ) {
            setMcpServerEnabled(true)
        }
    }

    fun setMcpRelayUrl(url: String) {
        val cleaned = url.trim()
        host.prefs.mcpRelayUrl = cleaned
        host.mcpRelayUrl.value = host.prefs.mcpRelayUrl
        if (host.mcpStatus.value is McpRuntimeStatus.Running &&
            host.mcpAccessScope.value == McpAccessScope.INTERNET_RELAY
        ) {
            setMcpServerEnabled(true)
        }
    }

    fun setMcpPort(port: Int) {
        val clamped = port.coerceIn(1024, 65535)
        host.prefs.mcpPort = clamped
        host.mcpPort.value = clamped
        if (host.mcpStatus.value is McpRuntimeStatus.Running) {
            setMcpServerEnabled(true)
        }
    }

    fun rotateMcpBearerToken() {
        val _ = host.scope.launch(Dispatchers.IO) {
            host.mcpTokensMutex.withLock {
                val next = host.prefs.rotateMcpBearerToken()
                host.mcpBearerToken.value = next
            }
            if (host.mcpStatus.value is McpRuntimeStatus.Running) {
                setMcpServerEnabled(true)
            }
        }
    }

    fun rotateMcpRelayToken() {
        val _ = host.scope.launch(Dispatchers.IO) {
            host.mcpTokensMutex.withLock {
                val next = host.prefs.rotateMcpRelayToken()
                host.mcpRelayToken.value = next
            }
            if (host.mcpStatus.value is McpRuntimeStatus.Running &&
                host.mcpAccessScope.value == McpAccessScope.INTERNET_RELAY
            ) {
                setMcpServerEnabled(true)
            }
        }
    }

    fun startAppFunctionsSync() {
        syncAppFunctions(forcePushAll = true)
        val _ = host.scope.launch {
            combine(
                host.mcpAppFunctionsEnabled,
                host.mcpPolicy.permissions,
                host.mcpPolicy.killSwitchEngaged,
            ) { masterEnabled, permissions, killEngaged ->
                Triple(masterEnabled, permissions, killEngaged)
            }.collect {
                syncAppFunctions()
            }
        }
    }

    fun setAppFunctionsEnabled(enabled: Boolean) {
        host.prefs.mcpAppFunctionsEnabled = enabled
        host.mcpAppFunctionsEnabled.value = enabled
        syncAppFunctions(forcePushAll = true)
    }

    fun setExternalRoutineIntentEnabled(enabled: Boolean) {
        host.prefs.externalRoutineIntentEnabled = enabled
        host.externalRoutineIntentEnabled.value = enabled
        if (enabled) {
            host.ensureMcpTokensLoadedAsync()
        }
    }

    fun rotateExternalRoutineTriggerToken() {
        val _ = host.scope.launch(Dispatchers.IO) {
            host.mcpTokensMutex.withLock {
                val next = host.prefs.rotateExternalRoutineTriggerToken()
                host.externalRoutineTriggerToken.value = next
            }
        }
    }

    fun syncAppFunctions(forcePushAll: Boolean = false) {
        val _ = host.appFunctionsSync.sync(
            masterEnabled = host.mcpAppFunctionsEnabled.value,
            permissions = host.mcpPolicy.permissions.value,
            killSwitchEngaged = host.mcpPolicy.killSwitchEngaged.value,
            forcePushAll = forcePushAll,
        )
    }

    fun setMcpToolPermission(toolName: String, perm: McpToolPermission) {
        host.mcpPolicy.setPermission(toolName, perm)
        host.prefs.saveMcpToolPermissions(host.mcpPolicy.exportPermissions())
        syncAppFunctions()
    }

    fun applyMcpPermissionProfile(profile: McpPermissionProfile) {
        host.mcpPolicy.applyPermissionProfile(profile)
        host.prefs.saveMcpToolPermissions(host.mcpPolicy.exportPermissions())
        syncAppFunctions()
    }

    fun resolveMcpApproval(requestId: String, choice: McpApprovalChoice) {
        val _ = host.mcpPolicy.resolveApproval(requestId, choice)
    }

    fun extendMcpApproval(requestId: String) {
        val _ = host.mcpPolicy.extendApproval(requestId)
    }

    fun setMcpApprovalTimeoutMs(timeoutMs: Long) {
        host.mcpPolicy.setApprovalTimeoutMs(timeoutMs)
        host.prefs.mcpApprovalTimeoutMs = host.mcpPolicy.approvalTimeoutMs.value
    }

    fun triggerMcpKillSwitch(source: String = "HUD") {
        host.automationRuleEngine.onKillSwitchTriggered()
        host.quickRoutineRunner.onKillSwitchTriggered()
        host.mcpPolicy.triggerKillSwitch(source) { host.mcpBridge.onKillSwitchTriggered() }
        syncAppFunctions()
    }

    suspend fun executeLocalMcpTool(
        toolName: String,
        arguments: JsonObject = buildJsonObject {},
        clientName: String = QuickRoutineRunner.DEFAULT_CLIENT_NAME,
    ): McpExecutionResult = host.mcpPolicy.authorizeAndExecuteTool(
        clientName = clientName,
        toolName = toolName,
        arguments = arguments,
        bridge = host.mcpBridge,
        userInitiated = true,
    )

    fun startQuickRoutine(routine: QuickRoutine) {
        val started = host.quickRoutineRunner.start(routine, host.scope)
        if (!started) {
            host.bugReporter.recordBreadcrumb(
                "mcp",
                "Ignored Quick Routine '${routine.id}' because another routine is active",
            )
        }
    }

    /**
     * Executes a saved routine triggered via NFC tag, `linkpoint://routine/<id>` URI, or a
     * pinned launcher shortcut. Enforces [McpPolicyController.killSwitchEngaged] and
     * [QuickRoutineRunner.isToolAllowedInRoutine] without auto-logging in or starting MCP server.
     */
    fun runRoutineFromTrigger(
        routineId: String,
        triggerSource: String,
        userInitiated: Boolean = false,
    ): Boolean {
        val cleanId = routineId.trim()
        if (cleanId.isEmpty()) return false
        if (host.mcpPolicy.killSwitchEngaged.value) {
            host.mcpPolicy.recordAuditEvent(
                clientName = triggerSource,
                action = "ROUTINE_TRIGGER",
                summary = "Blocked routine '$cleanId' while Emergency Kill Switch is engaged",
                decision = McpAuditDecision.KILLED,
                note = QuickRoutineRunner.KILL_SWITCH_REASON,
            )
            host.bugReporter.recordBreadcrumb(
                "routine",
                "Blocked routine '$cleanId' from $triggerSource: kill switch engaged",
            )
            return false
        }
        val matched = host.allRoutinesState.value.firstOrNull { it.id.equals(cleanId, ignoreCase = true) }
        if (matched == null) {
            host.mcpPolicy.recordAuditEvent(
                clientName = triggerSource,
                action = "ROUTINE_TRIGGER",
                summary = "Ignored unknown routine '$cleanId'",
                decision = McpAuditDecision.DENIED_BY_POLICY,
                note = "Routine not found",
            )
            host.bugReporter.recordBreadcrumb(
                "routine",
                "Ignored unknown routine '$cleanId' from $triggerSource",
            )
            return false
        }
        val disallowedStep = matched.steps.firstOrNull { !QuickRoutineRunner.isToolAllowedInRoutine(it.toolName) }
        if (disallowedStep != null) {
            host.mcpPolicy.recordAuditEvent(
                clientName = triggerSource,
                action = "ROUTINE_TRIGGER",
                summary = "Blocked disallowed tool '${disallowedStep.toolName}' in routine '${matched.name}'",
                decision = McpAuditDecision.DENIED_BY_POLICY,
                note = "Tool is not allowed in Quick Routines",
            )
            return false
        }
        val started = host.quickRoutineRunner.start(
            routine = matched,
            scope = host.scope,
            triggerSource = triggerSource,
            userInitiated = userInitiated,
        )
        if (!started) {
            host.bugReporter.recordBreadcrumb(
                "routine",
                "Ignored routine '${matched.id}' from $triggerSource because another routine is active",
            )
        }
        return started
    }

    fun stopQuickRoutine() {
        host.quickRoutineRunner.stop()
    }

    fun dismissQuickRoutineStatus() {
        host.quickRoutineRunner.dismissStatus()
    }

    fun resetMcpKillSwitch() {
        host.mcpPolicy.resetKillSwitch()
        syncAppFunctions()
    }

    fun clearMcpAuditLog() {
        host.mcpPolicy.clearAuditLog()
    }

    // ---- Custom Routines & Automation Rules CRUD ----

    fun saveCustomRoutine(routine: QuickRoutine) {
        val sanitized = AutomationStorageCodec.sanitizeRoutine(routine) ?: return
        val current = host.customRoutinesState.value
        val existingIdx = current.indexOfFirst { it.id == sanitized.id }
        val updated = if (existingIdx >= 0) {
            current.toMutableList().apply { this[existingIdx] = sanitized }
        } else {
            current + sanitized
        }
        host.customRoutinesState.value = updated
        host.allRoutinesState.value = BuiltInRoutines.ALL + updated
        host.prefs.saveCustomRoutines(updated)
    }

    fun deleteCustomRoutine(routineId: String) {
        val updatedRoutines = host.customRoutinesState.value.filterNot { it.id == routineId }
        host.customRoutinesState.value = updatedRoutines
        host.allRoutinesState.value = BuiltInRoutines.ALL + updatedRoutines
        host.prefs.saveCustomRoutines(updatedRoutines)

        // Also remove any rules bound exclusively to the deleted routine.
        val remainingRules = host.automationRulesState.value.filterNot { it.routineId == routineId }
        if (remainingRules.size != host.automationRulesState.value.size) {
            host.automationRulesState.value = remainingRules
            host.prefs.saveAutomationRules(remainingRules)
        }
    }

    fun moveCustomRoutine(routineId: String, delta: Int) {
        val current = host.customRoutinesState.value
        val index = current.indexOfFirst { it.id == routineId }
        if (index < 0) return
        val target = (index + delta).coerceIn(0, current.lastIndex)
        if (target == index) return
        val mutable = current.toMutableList()
        val item = mutable.removeAt(index)
        mutable.add(target, item)
        host.customRoutinesState.value = mutable
        host.allRoutinesState.value = BuiltInRoutines.ALL + mutable
        host.prefs.saveCustomRoutines(mutable)
    }

    fun saveAutomationRule(rule: AutomationRule) {
        val activeScope = host.prefs.activeGridCacheKey
        val scopedRule = if (rule.gridScope.isBlank()) rule.copy(gridScope = activeScope) else rule
        val sanitized = scopedRule.sanitized()
        if (sanitized.routineId.isEmpty()) return
        val current = host.automationRulesState.value
        val existingIdx = current.indexOfFirst { it.id == sanitized.id }
        val updated = if (existingIdx >= 0) {
            current.toMutableList().apply { this[existingIdx] = sanitized }
        } else {
            current + sanitized
        }
        host.automationRulesState.value = updated
        host.prefs.saveAutomationRules(updated, activeScope)
        if (!sanitized.enabled) {
            host.automationRuleEngine.cancelRule(sanitized.id)
        }
    }

    fun setAutomationRuleEnabled(ruleId: String, enabled: Boolean) {
        val updated = host.automationRulesState.value.map { rule ->
            if (rule.id == ruleId) rule.copy(enabled = enabled) else rule
        }
        host.automationRulesState.value = updated
        host.prefs.saveAutomationRules(updated)
        if (!enabled) {
            host.automationRuleEngine.cancelRule(ruleId)
        }
    }

    fun deleteAutomationRule(ruleId: String) {
        host.automationRuleEngine.cancelRule(ruleId)
        val updated = host.automationRulesState.value.filterNot { it.id == ruleId }
        host.automationRulesState.value = updated
        host.prefs.saveAutomationRules(updated)
    }

    fun onBeforeAutomaticRuleExecute(rule: AutomationRule, routine: QuickRoutine, reason: String) {
        val sky = host.phototoolsSkyState.value
        lastUndoSnapshot = AutomationUndoSnapshot(
            graphics = host.currentGraphicsSnapshot(),
            miniMapVisible = host.miniMapState.value.visible,
            presenceStatus = host.session.presenceConfig.value.status,
            aoEnabled = host.aoProfile.value.enabled,
            aoActiveSetId = host.aoProfile.value.activeSetId,
            skyPreset = sky.activePreset,
            skyAzimuthDeg = sky.sunAzimuthDeg,
            skyElevationDeg = sky.sunElevationDeg,
            skyActiveAssetId = sky.activeAssetId,
            weather = host.weatherSettings.value,
            cinematicLook = host.cinematicLook.value,
        )
        host.automationBannerStateFlow.value = AutomationBannerState(
            executionId = System.nanoTime(),
            ruleName = rule.name,
            routineName = routine.name,
            message = reason,
            canUndo = true,
            isRunning = true,
        )
    }

    fun onRoutineStatusUpdated(status: app.linkpoint.core.mcp.QuickRoutineStatus) {
        val banner = host.automationBannerStateFlow.value ?: return
        when (status) {
            is app.linkpoint.core.mcp.QuickRoutineStatus.Running -> {
                if (status.triggerSource != null && !banner.isRunning) {
                    host.automationBannerStateFlow.value = banner.copy(isRunning = true)
                }
            }

            is app.linkpoint.core.mcp.QuickRoutineStatus.Completed -> {
                if (banner.isRunning) {
                    host.automationBannerStateFlow.value = banner.copy(
                        isRunning = false,
                        message = status.triggerSource ?: banner.message,
                        canUndo = lastUndoSnapshot != null,
                    )
                }
            }

            is app.linkpoint.core.mcp.QuickRoutineStatus.Cancelled,
            is app.linkpoint.core.mcp.QuickRoutineStatus.Failed,
            -> {
                if (banner.isRunning) {
                    host.automationBannerStateFlow.value = banner.copy(
                        isRunning = false,
                        canUndo = lastUndoSnapshot != null,
                    )
                }
            }

            app.linkpoint.core.mcp.QuickRoutineStatus.Idle -> Unit
        }
    }

    fun undoLastAutomationExecution() {
        val snapshot = lastUndoSnapshot ?: return
        lastUndoSnapshot = null
        host.applyGraphicsSnapshot(snapshot.graphics)
        host.setMiniMapVisible(snapshot.miniMapVisible)
        host.setPresenceStatus(snapshot.presenceStatus)
        host.selectAoSet(snapshot.aoActiveSetId)
        host.setAoEnabled(snapshot.aoEnabled)
        if (snapshot.skyPreset.equals("Region", ignoreCase = true) && snapshot.skyActiveAssetId == null) {
            host.useSharedEnvironment()
        } else {
            host.setPhototoolsSkyPreset(
                preset = snapshot.skyPreset,
                azimuthDeg = snapshot.skyAzimuthDeg,
                elevationDeg = snapshot.skyElevationDeg,
                activeAssetId = snapshot.skyActiveAssetId,
            )
        }
        host.updateWeatherSettings(snapshot.weather)
        host.updateCinematicLook(snapshot.cinematicLook)
        host.automationBannerStateFlow.value = null
        host.bugReporter.recordBreadcrumb("mcp", "Undid last automatic routine execution")
    }

    fun dismissAutomationBanner() {
        host.automationBannerStateFlow.value = null
    }
}
