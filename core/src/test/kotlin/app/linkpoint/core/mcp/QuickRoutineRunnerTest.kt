package app.linkpoint.core.mcp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class QuickRoutineRunnerTest {

    private class RecordingBridge(
        private val onExecute: (suspend (String, JsonObject) -> McpExecutionResult)? = null,
    ) : McpSessionBridge {
        val calls = CopyOnWriteArrayList<Pair<String, JsonObject>>()
        val killSwitchCalls = AtomicInteger(0)

        override suspend fun executeTool(toolName: String, arguments: JsonObject): McpExecutionResult {
            calls += toolName to arguments
            return onExecute?.invoke(toolName, arguments)
                ?: McpExecutionResult(text = "{\"ok\":true,\"tool\":\"$toolName\"}")
        }

        override suspend fun readResource(uri: String): McpExecutionResult = McpExecutionResult(text = "{\"uri\":\"$uri\"}")

        override fun onKillSwitchTriggered() {
            killSwitchCalls.incrementAndGet()
        }
    }

    @Test
    fun `built-in catalog contains all six curated routines and never uses WORLD_BUILD tools`() {
        assertEquals(6, BuiltInRoutines.ALL.size)
        val names = BuiltInRoutines.ALL.map { it.name }.toSet()
        assertEquals(
            setOf("Photo Studio", "Club Arrival", "Battery Saver", "Stealth Away", "Safety Check", "Privacy Shield"),
            names,
        )

        for (routine in BuiltInRoutines.ALL) {
            assertTrue("Routine '${routine.name}' must have at least one step", routine.steps.isNotEmpty())
            for (step in routine.steps) {
                val def = McpCatalog.TOOLS_BY_NAME[step.toolName]
                assertNotNull("Tool '${step.toolName}' in '${routine.name}' must exist in McpCatalog", def)
                assertFalse(
                    "Routine '${routine.name}' must never call WORLD_BUILD tool '${step.toolName}'",
                    def!!.category == McpToolCategory.WORLD_BUILD,
                )
                assertFalse(
                    "Routine '${routine.name}' must never call confirmation-floor tool '${step.toolName}'",
                    def.requireConfirmationFloor,
                )
            }
        }
    }

    @Test
    fun `executes all steps in order and logs every step in mcpAuditLog with Quick Routine client name`() = runTest {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)

        val result = runner.run(BuiltInRoutines.PHOTO_STUDIO)

        assertTrue("Expected Completed, got $result", result is QuickRoutineStatus.Completed)
        val completed = result as QuickRoutineStatus.Completed
        assertEquals("photo_studio", completed.routineId)
        assertEquals(4, completed.stepsExecuted)

        val expectedTools = listOf(
            "set_camera_preset",
            "set_cinematic_look",
            "apply_avatar_pose",
            "set_weather",
        )
        assertEquals(expectedTools, bridge.calls.map { it.first })

        // Audit log is newest-first; verify all 4 steps were recorded with clientName = "Quick Routine".
        val audit = policy.auditLog.value
        assertEquals(4, audit.size)
        assertTrue(audit.all { it.clientName == "Quick Routine" })
        assertEquals(expectedTools.reversed(), audit.map { it.action })
        assertTrue(audit.all { it.decision == McpAuditDecision.APPROVED_ONCE || it.decision == McpAuditDecision.ALLOWED })
    }

    @Test
    fun `stops safely on step error and names failed step without running remaining steps`() = runTest {
        val policy = McpPolicyController()
        val bridge = RecordingBridge { toolName, _ ->
            if (toolName == "send_social_message") {
                McpExecutionResult(isError = true, text = "Blocked by active RLVa restriction.")
            } else {
                McpExecutionResult(text = "ok")
            }
        }
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)

        val result = runner.run(BuiltInRoutines.STEALTH_AWAY)

        assertTrue("Expected Failed, got $result", result is QuickRoutineStatus.Failed)
        val failed = result as QuickRoutineStatus.Failed
        assertEquals("stealth_away", failed.routineId)
        assertEquals(2, failed.failedStepIndex)
        assertEquals("Away Presence", failed.failedStepLabel)
        assertEquals("send_social_message", failed.failedToolName)
        assertTrue(failed.errorMessage.contains("RLVa"))

        // Step 3 (apply_avatar_pose) must NOT have executed.
        assertEquals(listOf("stop_movement", "send_social_message"), bridge.calls.map { it.first })
        // Both attempted steps appear in audit log (with ERROR on the failed step).
        val audit = policy.auditLog.value
        assertEquals(2, audit.size)
        assertEquals(McpAuditDecision.ERROR, audit.first().decision)
        assertEquals("send_social_message", audit.first().action)
    }

    @Test
    fun `blocks execution immediately when Emergency Kill Switch is already engaged`() = runTest {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        policy.triggerKillSwitch("Test") { bridge.onKillSwitchTriggered() }
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)

        val result = runner.run(BuiltInRoutines.BATTERY_SAVER)

        assertTrue("Expected Cancelled, got $result", result is QuickRoutineStatus.Cancelled)
        val cancelled = result as QuickRoutineStatus.Cancelled
        assertEquals(0, cancelled.completedSteps)
        assertTrue(cancelled.reason.contains("Kill Switch"))
        assertTrue("No tool calls should reach bridge while Kill Switch is engaged", bridge.calls.isEmpty())
        assertTrue(
            policy.auditLog.value.any {
                it.clientName == "Quick Routine" && it.decision == McpAuditDecision.KILLED
            },
        )
    }

    @Test
    fun `halts active routine within one step boundary when Emergency Kill Switch triggers mid-run`() = runTest {
        val policy = McpPolicyController()
        lateinit var bridge: RecordingBridge
        bridge = RecordingBridge { toolName, _ ->
            if (toolName == "set_camera_preset") {
                policy.triggerKillSwitch("HUD") { bridge.onKillSwitchTriggered() }
            }
            McpExecutionResult(text = "ok")
        }
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)

        val result = runner.run(BuiltInRoutines.PHOTO_STUDIO)

        assertTrue("Expected Cancelled, got $result", result is QuickRoutineStatus.Cancelled)
        val cancelled = result as QuickRoutineStatus.Cancelled
        assertTrue(cancelled.reason.contains("Kill Switch"))
        assertEquals(listOf("set_camera_preset"), bridge.calls.map { it.first })
        assertEquals(1, bridge.killSwitchCalls.get())
    }

    @Test
    fun `user stop cancels remaining steps, stops avatar movement, and logs cancellation`() = runTest {
        val policy = McpPolicyController()
        val step1Entered = CompletableDeferred<Unit>()
        val allowStep1Finish = CompletableDeferred<Unit>()
        val bridge = RecordingBridge { toolName, _ ->
            if (toolName == "configure_viewer_settings") {
                step1Entered.complete(Unit)
                allowStep1Finish.await()
            }
            McpExecutionResult(text = "ok")
        }
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)

        val job = async { runner.run(BuiltInRoutines.BATTERY_SAVER) }
        step1Entered.await()
        runner.stop("Stopped by user")
        allowStep1Finish.complete(Unit)

        val result = job.await()
        assertTrue("Expected Cancelled, got $result", result is QuickRoutineStatus.Cancelled)
        assertEquals(1, bridge.calls.size)
        assertEquals(1, bridge.killSwitchCalls.get())
        assertTrue(
            policy.auditLog.value.any {
                it.clientName == "Quick Routine" && it.action == "ROUTINE_CANCELLED"
            },
        )
    }

    @Test
    fun `rejects WORLD_BUILD tool even if supplied in a custom routine`() = runTest {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)
        val unsafe = QuickRoutine(
            id = "unsafe",
            name = "Unsafe",
            summary = "Should be blocked",
            icon = QuickRoutineIcon.SHIELD,
            steps = listOf(
                QuickRoutineStep(
                    label = "Rez Box",
                    toolName = "rez_prim",
                    arguments = buildJsonObject { put("shape", "box") },
                ),
            ),
        )

        val result = runner.run(unsafe)
        assertTrue("Expected Failed for WORLD_BUILD tool, got $result", result is QuickRoutineStatus.Failed)
        assertTrue(bridge.calls.isEmpty())
    }

    @Test
    fun `enforces single active routine at a time`() = runTest {
        val policy = McpPolicyController()
        val gate = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val bridge = RecordingBridge { _, _ ->
            entered.complete(Unit)
            gate.await()
            McpExecutionResult(text = "ok")
        }
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)

        val startedFirst = runner.start(BuiltInRoutines.SAFETY_CHECK, this)
        assertTrue(startedFirst)
        entered.await()

        val startedSecond = runner.start(BuiltInRoutines.BATTERY_SAVER, this)
        assertFalse("Second routine must not start while first is active", startedSecond)

        assertTrue(gate.complete(Unit))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `start with userInitiated false queues approval for ASK tools instead of auto-approving`() = runTest {
        val policy = McpPolicyController(clock = { testScheduler.currentTime })
        policy.setPermission("set_camera_preset", McpToolPermission.ASK)
        val bridge = RecordingBridge()
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)
        val routine = QuickRoutine(
            id = "ask_test_routine",
            name = "Ask Test",
            summary = "Single ASK step",
            icon = QuickRoutineIcon.PHOTO_CAMERA,
            steps = listOf(
                QuickRoutineStep(
                    label = "Front Camera",
                    toolName = "set_camera_preset",
                ),
            ),
        )

        val started = runner.start(
            routine = routine,
            scope = this,
            triggerSource = "External",
            userInitiated = false,
        )
        assertTrue(started)
        testScheduler.runCurrent()

        assertTrue(
            "Unconfirmed external trigger must not auto-execute ASK tools",
            bridge.calls.isEmpty(),
        )
        assertEquals(1, policy.pendingApprovals.value.size)
        val pendingApproval = policy.pendingApprovals.value.first()
        assertEquals("set_camera_preset", pendingApproval.toolName)

        assertTrue(policy.resolveApproval(pendingApproval.id, McpApprovalChoice.DENY))
        testScheduler.advanceUntilIdle()
        assertTrue(bridge.calls.isEmpty())
        assertTrue(runner.status.value is QuickRoutineStatus.Failed)
    }
}
