package app.linkpoint.viewer

import android.content.Intent
import app.linkpoint.core.env.WeatherSettings
import app.linkpoint.core.mcp.AutomationRule
import app.linkpoint.core.mcp.AutomationStorageCodec
import app.linkpoint.core.mcp.BuiltInRoutines
import app.linkpoint.core.mcp.McpAccessScope
import app.linkpoint.core.mcp.McpApprovalChoice
import app.linkpoint.core.mcp.McpExecutionResult
import app.linkpoint.core.mcp.McpPermissionProfile
import app.linkpoint.core.mcp.McpToolPermission
import app.linkpoint.core.mcp.QuickRoutine
import app.linkpoint.core.mcp.QuickRoutineRunner
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.viewer.world.GraphicsQualitySnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import java.util.UUID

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
) {
    @Volatile
    private var lastUndoSnapshot: AutomationUndoSnapshot? = null

    fun setMcpServerEnabled(enabled: Boolean) {
        host.prefs.mcpEnabled = enabled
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
            host.ensureMcpTokensLoadedAsync()
            try {
                host.app.startForegroundService(intent)
            } catch (e: Exception) {
                host.prefs.mcpEnabled = false
                McpRuntime.updateStatus(
                    McpRuntimeStatus.Failed(e.message ?: "Could not start MCP foreground service"),
                )
            }
        } else {
            host.app.stopService(Intent(host.app, McpBridgeService::class.java))
            McpRuntime.updateStatus(McpRuntimeStatus.Stopped)
            McpRuntime.updateRelayState(McpRelayConnectionState())
        }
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

    fun setMcpToolPermission(toolName: String, perm: McpToolPermission) {
        host.mcpPolicy.setPermission(toolName, perm)
        host.prefs.saveMcpToolPermissions(host.mcpPolicy.exportPermissions())
    }

    fun applyMcpPermissionProfile(profile: McpPermissionProfile) {
        host.mcpPolicy.applyPermissionProfile(profile)
        host.prefs.saveMcpToolPermissions(host.mcpPolicy.exportPermissions())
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

    fun stopQuickRoutine() {
        host.quickRoutineRunner.stop()
    }

    fun dismissQuickRoutineStatus() {
        host.quickRoutineRunner.dismissStatus()
    }

    fun resetMcpKillSwitch() {
        host.mcpPolicy.resetKillSwitch()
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
        val sanitized = rule.sanitized()
        if (sanitized.routineId.isEmpty()) return
        val current = host.automationRulesState.value
        val existingIdx = current.indexOfFirst { it.id == sanitized.id }
        val updated = if (existingIdx >= 0) {
            current.toMutableList().apply { this[existingIdx] = sanitized }
        } else {
            current + sanitized
        }
        host.automationRulesState.value = updated
        host.prefs.saveAutomationRules(updated)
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
