package app.linkpoint.core.mcp

import app.linkpoint.core.net.NetworkTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/** Event emitted by [AutomationRuleEngine] when an automatic rule fires or is blocked. */
sealed class AutomationRuleEvent {
    data class Fired(
        val rule: AutomationRule,
        val routine: QuickRoutine,
        val reason: String,
        val triggeredAtMs: Long,
    ) : AutomationRuleEvent()

    data class Blocked(
        val rule: AutomationRule,
        val reason: String,
        val timestampMs: Long,
    ) : AutomationRuleEvent()
}

/**
 * Pure-JVM event-driven automation engine that evaluates [AutomationRule] bindings against
 * debounced transitions from region, parcel, battery/thermal telemetry, and app foreground state.
 *
 * Guardrails enforced unconditionally:
 * 1. Edge-triggered transitions only (no spurious firing on cold start or unchanged snapshots).
 * 2. Per-rule debounce window: if the condition reverts before [AutomationRule.debounceMs]
 *    elapses, the pending trigger is cancelled.
 * 3. Per-rule cooldown timer: a rule cannot re-fire within [AutomationRule.cooldownMs].
 * 4. Infinite-teleport loop guard: rules bound to [AutomationTriggerType.REGION_ENTER] or
 *    [AutomationTriggerType.PARCEL_ENTER] are blocked from running any routine containing
 *    `teleport_to_slurl`.
 * 5. Non-destructive floor: routines containing [McpToolCategory.WORLD_BUILD] or
 *    [McpToolDefinition.requireConfirmationFloor] tools are always blocked.
 * 6. Emergency Kill Switch: engaging the kill switch cancels all pending debounced triggers
 *    immediately and suppresses automatic evaluation until cleared.
 * 7. Single-flight execution through [QuickRoutineRunner] and [McpPolicyController].
 */
class AutomationRuleEngine(
    private val runner: QuickRoutineRunner,
    private val policy: McpPolicyController,
    private val scope: CoroutineScope,
    private val rulesProvider: () -> List<AutomationRule>,
    private val routinesProvider: () -> List<QuickRoutine>,
    private val onBeforeExecute: ((AutomationRule, QuickRoutine, String) -> Unit)? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private var previousSnapshot: AutomationContextSnapshot? = null
    private val pendingJobs = LinkedHashMap<String, Job>()
    private val lastFiredAtMs = LinkedHashMap<String, Long>()

    private val _events = MutableSharedFlow<AutomationRuleEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<AutomationRuleEvent> = _events.asSharedFlow()

    /**
     * Feed a new [AutomationContextSnapshot]. The first snapshot establishes the baseline without
     * firing rules; subsequent transitions schedule debounced rule evaluations.
     */
    fun onContextChanged(next: AutomationContextSnapshot) {
        if (policy.killSwitchEngaged.value) {
            synchronized(lock) {
                cancelAllPendingLocked()
                previousSnapshot = next
            }
            return
        }

        val prev: AutomationContextSnapshot?
        val gridChanged: Boolean
        synchronized(lock) {
            prev = previousSnapshot
            gridChanged = prev != null &&
                !prev.gridScope.isNullOrBlank() &&
                !next.gridScope.isNullOrBlank() &&
                !prev.gridScope.equals(next.gridScope, ignoreCase = true)
            if (gridChanged) {
                cancelAllPendingLocked()
            }
            previousSnapshot = next
        }
        if (prev == null || gridChanged) return

        val rules = rulesProvider()
        for (rule in rules) {
            if (!rule.enabled) {
                cancelPending(rule.id)
                continue
            }

            // If a condition reverted while a debounce timer was pending, cancel it immediately.
            if (!isConditionActive(rule, next)) {
                cancelPending(rule.id)
                continue
            }

            val transitionReason = evaluateTransitionReason(rule, prev, next) ?: continue
            scheduleDebouncedExecution(rule, next, transitionReason)
        }
    }

    /** Immediately cancel all pending debounced triggers (e.g. when Kill Switch is engaged). */
    fun onKillSwitchTriggered() {
        synchronized(lock) {
            cancelAllPendingLocked()
        }
    }

    /**
     * Cancel all pending debounced triggers and reset baseline snapshot when the active grid
     * changes, preventing rules from the previous grid from firing on the new grid.
     */
    fun onGridSwitched() {
        synchronized(lock) {
            cancelAllPendingLocked()
            previousSnapshot = null
        }
    }

    /** Cancel any pending trigger for [ruleId] (e.g. when the user disables or deletes a rule). */
    fun cancelRule(ruleId: String) {
        cancelPending(ruleId)
    }

    /** Clear cooldown timestamps (primarily for testing or explicit user reset). */
    fun resetCooldowns() {
        synchronized(lock) {
            lastFiredAtMs.clear()
        }
    }

    private fun scheduleDebouncedExecution(
        rule: AutomationRule,
        expectedSnapshot: AutomationContextSnapshot,
        reason: String,
    ) {
        val nowMs = clockMs()
        synchronized(lock) {
            val lastFired = lastFiredAtMs[rule.id]
            if (lastFired != null && (nowMs - lastFired) < rule.cooldownMs) {
                return
            }
            pendingJobs.remove(rule.id)?.cancel()

            if (rule.debounceMs <= 0L) {
                executeRuleIfEligibleLocked(rule, expectedSnapshot, reason)
                return
            }

            val job = scope.launch {
                delay(rule.debounceMs)
                synchronized(lock) {
                    pendingJobs.remove(rule.id)
                    val current = previousSnapshot ?: return@launch
                    if (!isConditionActive(rule, current)) return@launch
                    // Verify rule is still enabled in the latest rules list.
                    val latestRule = rulesProvider().firstOrNull { it.id == rule.id } ?: return@launch
                    if (!latestRule.enabled) return@launch
                    executeRuleIfEligibleLocked(latestRule, current, reason)
                }
            }
            pendingJobs[rule.id] = job
        }
    }

    private fun executeRuleIfEligibleLocked(
        rule: AutomationRule,
        snapshot: AutomationContextSnapshot,
        reason: String,
    ) {
        val nowMs = clockMs()
        if (policy.killSwitchEngaged.value) {
            val _ = _events.tryEmit(
                AutomationRuleEvent.Blocked(
                    rule = rule,
                    reason = QuickRoutineRunner.KILL_SWITCH_REASON,
                    timestampMs = nowMs,
                ),
            )
            return
        }

        val lastFired = lastFiredAtMs[rule.id]
        if (lastFired != null && (nowMs - lastFired) < rule.cooldownMs) {
            return
        }

        val routine = routinesProvider().firstOrNull { it.id == rule.routineId } ?: return

        // Guardrail 1: Never run WORLD_BUILD or confirmation-floor tools in automated rules.
        val forbiddenStep = routine.steps.firstOrNull { !QuickRoutineRunner.isToolAllowedInRoutine(it.toolName) }
        if (forbiddenStep != null) {
            val blockMsg = "Blocked automatic rule '${rule.name}': tool '${forbiddenStep.toolName}' is not permitted."
            policy.recordAuditEvent(
                clientName = AUTOMATION_CLIENT_NAME,
                action = "RULE_BLOCKED",
                summary = blockMsg,
                decision = McpAuditDecision.DENIED_BY_POLICY,
                note = rule.triggerType.name,
            )
            val _ = _events.tryEmit(AutomationRuleEvent.Blocked(rule, blockMsg, nowMs))
            return
        }

        // Guardrail 2: Prevent infinite teleport loops on region/parcel arrival triggers.
        if (rule.triggerType.blocksTeleportSteps && AutomationStepBuilders.containsTeleportStep(routine)) {
            val blockMsg = "Blocked automatic rule '${rule.name}': teleport_to_slurl is disallowed on ${rule.triggerType.name} triggers."
            policy.recordAuditEvent(
                clientName = AUTOMATION_CLIENT_NAME,
                action = "RULE_LOOP_GUARD",
                summary = blockMsg,
                decision = McpAuditDecision.DENIED_BY_POLICY,
                note = "teleport_loop_guard",
            )
            val _ = _events.tryEmit(AutomationRuleEvent.Blocked(rule, blockMsg, nowMs))
            return
        }

        // Double-check condition still holds at execution time.
        if (!isConditionActive(rule, snapshot)) return

        onBeforeExecute?.invoke(rule, routine, reason)
        val started = runner.start(routine = routine, scope = scope, triggerSource = reason)
        if (started) {
            lastFiredAtMs[rule.id] = nowMs
            val _ = _events.tryEmit(
                AutomationRuleEvent.Fired(
                    rule = rule,
                    routine = routine,
                    reason = reason,
                    triggeredAtMs = nowMs,
                ),
            )
        }
    }

    private fun cancelPending(ruleId: String) {
        synchronized(lock) {
            pendingJobs.remove(ruleId)?.cancel()
        }
    }

    private fun cancelAllPendingLocked() {
        for (job in pendingJobs.values) {
            job.cancel()
        }
        pendingJobs.clear()
    }

    private fun isConditionActive(
        rule: AutomationRule,
        snapshot: AutomationContextSnapshot,
    ): Boolean {
        if (!matchesGridScope(rule, snapshot)) return false
        return when (rule.triggerType) {
            AutomationTriggerType.REGION_ENTER -> matchesLocation(rule.matchValue, snapshot.regionName)

            AutomationTriggerType.PARCEL_ENTER -> matchesLocation(rule.matchValue, snapshot.parcelName)

            AutomationTriggerType.BATTERY_SAVER -> snapshot.batterySaverActive

            AutomationTriggerType.THERMAL_THROTTLE -> snapshot.thermalThrottlingActive

            AutomationTriggerType.BATTERY_OR_THERMAL -> snapshot.batterySaverActive || snapshot.thermalThrottlingActive

            AutomationTriggerType.APP_BACKGROUND -> !snapshot.appInForeground

            AutomationTriggerType.BLUETOOTH_AUDIO_CONNECTED ->
                snapshot.bluetoothAudioConnected &&
                    matchesOptionalDeviceLabel(rule.matchValue, snapshot.bluetoothAudioDeviceLabel)

            AutomationTriggerType.BLUETOOTH_AUDIO_DISCONNECTED -> !snapshot.bluetoothAudioConnected

            AutomationTriggerType.NETWORK_WIFI -> snapshot.networkTransport == NetworkTransport.WIFI

            AutomationTriggerType.NETWORK_CELLULAR -> snapshot.networkTransport == NetworkTransport.CELLULAR
        }
    }

    private fun evaluateTransitionReason(
        rule: AutomationRule,
        prev: AutomationContextSnapshot,
        next: AutomationContextSnapshot,
    ): String? {
        if (!matchesGridScope(rule, next)) return null
        return when (rule.triggerType) {
            AutomationTriggerType.REGION_ENTER -> {
                val regionChanged = next.regionHandle != prev.regionHandle ||
                    !next.regionName.equals(prev.regionName, ignoreCase = true)
                if (regionChanged && matchesLocation(rule.matchValue, next.regionName)) {
                    "${rule.name} ran on arrival at ${next.regionName.orEmpty().ifBlank { "region" }}"
                } else {
                    null
                }
            }

            AutomationTriggerType.PARCEL_ENTER -> {
                val parcelChanged = next.parcelLocalId != prev.parcelLocalId ||
                    next.regionHandle != prev.regionHandle ||
                    !next.parcelName.equals(prev.parcelName, ignoreCase = true)
                if (parcelChanged && matchesLocation(rule.matchValue, next.parcelName)) {
                    "${rule.name} ran on entering ${next.parcelName.orEmpty().ifBlank { "parcel" }}"
                } else {
                    null
                }
            }

            AutomationTriggerType.BATTERY_SAVER -> {
                if (!prev.batterySaverActive && next.batterySaverActive) {
                    "${rule.name} ran when Battery Saver activated"
                } else {
                    null
                }
            }

            AutomationTriggerType.THERMAL_THROTTLE -> {
                if (!prev.thermalThrottlingActive && next.thermalThrottlingActive) {
                    "${rule.name} ran on thermal throttling"
                } else {
                    null
                }
            }

            AutomationTriggerType.BATTERY_OR_THERMAL -> {
                val prevActive = prev.batterySaverActive || prev.thermalThrottlingActive
                val nextActive = next.batterySaverActive || next.thermalThrottlingActive
                if (!prevActive && nextActive) {
                    val cause = if (next.thermalThrottlingActive) "thermal throttling" else "Battery Saver"
                    "${rule.name} ran on $cause"
                } else {
                    null
                }
            }

            AutomationTriggerType.APP_BACKGROUND -> {
                if (prev.appInForeground && !next.appInForeground) {
                    "${rule.name} ran when app moved to background"
                } else {
                    null
                }
            }

            AutomationTriggerType.BLUETOOTH_AUDIO_CONNECTED -> {
                val wasMatching = prev.bluetoothAudioConnected &&
                    matchesOptionalDeviceLabel(rule.matchValue, prev.bluetoothAudioDeviceLabel)
                val nowMatching = next.bluetoothAudioConnected &&
                    matchesOptionalDeviceLabel(rule.matchValue, next.bluetoothAudioDeviceLabel)
                if (!wasMatching && nowMatching) {
                    val label = next.bluetoothAudioDeviceLabel?.trim()?.takeIf { it.isNotEmpty() }
                    if (label != null) {
                        "${rule.name} ran when Bluetooth audio connected ($label)"
                    } else {
                        "${rule.name} ran when Bluetooth audio connected"
                    }
                } else {
                    null
                }
            }

            AutomationTriggerType.BLUETOOTH_AUDIO_DISCONNECTED -> {
                if (prev.bluetoothAudioConnected && !next.bluetoothAudioConnected) {
                    "${rule.name} ran when Bluetooth audio disconnected"
                } else {
                    null
                }
            }

            AutomationTriggerType.NETWORK_WIFI -> {
                if (prev.networkTransport != NetworkTransport.WIFI && next.networkTransport == NetworkTransport.WIFI) {
                    "${rule.name} ran when connected to Wi-Fi"
                } else {
                    null
                }
            }

            AutomationTriggerType.NETWORK_CELLULAR -> {
                if (prev.networkTransport != NetworkTransport.CELLULAR && next.networkTransport == NetworkTransport.CELLULAR) {
                    "${rule.name} ran when switched to cellular data"
                } else {
                    null
                }
            }
        }
    }

    private fun matchesGridScope(
        rule: AutomationRule,
        snapshot: AutomationContextSnapshot,
    ): Boolean {
        val ruleScope = rule.gridScope.trim()
        if (ruleScope.isEmpty()) return true
        val snapshotScope = snapshot.gridScope?.trim().orEmpty()
        if (snapshotScope.isEmpty()) return false
        return ruleScope.equals(snapshotScope, ignoreCase = true)
    }

    private fun matchesLocation(matchValue: String, actualName: String?): Boolean {
        val candidate = actualName?.trim().orEmpty()
        if (candidate.isEmpty()) return false
        val filter = matchValue.trim()
        if (filter.isEmpty()) return true
        return candidate.contains(filter, ignoreCase = true)
    }

    private fun matchesOptionalDeviceLabel(matchValue: String, deviceLabel: String?): Boolean {
        val filter = matchValue.trim()
        if (filter.isEmpty()) return true
        val candidate = deviceLabel?.trim().orEmpty()
        if (candidate.isEmpty()) return false
        return candidate.contains(filter, ignoreCase = true)
    }

    companion object {
        const val AUTOMATION_CLIENT_NAME = "Auto Rule"
    }
}
