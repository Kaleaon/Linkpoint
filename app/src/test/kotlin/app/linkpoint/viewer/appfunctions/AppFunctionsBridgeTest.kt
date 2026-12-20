package app.linkpoint.viewer.appfunctions

import android.content.ComponentName
import android.content.pm.PackageManager
import app.linkpoint.core.mcp.BuiltInRoutines
import app.linkpoint.core.mcp.McpAppFunctionsSchema
import app.linkpoint.core.mcp.McpApprovalChoice
import app.linkpoint.core.mcp.McpAuditDecision
import app.linkpoint.core.mcp.McpCatalog
import app.linkpoint.core.mcp.McpExecutionResult
import app.linkpoint.core.mcp.McpPolicyController
import app.linkpoint.core.mcp.McpSessionBridge
import app.linkpoint.core.mcp.McpToolPermission
import app.linkpoint.core.mcp.QuickRoutine
import app.linkpoint.core.mcp.QuickRoutineIcon
import app.linkpoint.core.mcp.QuickRoutineRunner
import app.linkpoint.core.mcp.QuickRoutineStep
import app.linkpoint.viewer.LinkpointApp
import app.linkpoint.viewer.McpRuntime
import app.linkpoint.viewer.McpRuntimeStatus
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class AppFunctionsBridgeTest {

    private class RecordingBridge(
        private val handler: (String, JsonObject) -> McpExecutionResult = { tool, args ->
            McpExecutionResult(text = """{"tool":"$tool","args":$args}""")
        },
    ) : McpSessionBridge {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        var killSwitchCalls = 0

        override suspend fun executeTool(toolName: String, arguments: JsonObject): McpExecutionResult {
            calls += toolName to arguments
            return handler(toolName, arguments)
        }

        override suspend fun readResource(uri: String): McpExecutionResult = McpExecutionResult(text = """{"uri":"$uri"}""")

        override fun onKillSwitchTriggered() {
            killSwitchCalls += 1
        }
    }

    private class FakeBackend(
        override val isSupported: Boolean = true,
    ) : AppFunctionStateBackend {
        val states = LinkedHashMap<String, Boolean>()
        var updateCalls = 0

        override fun setFunctionEnabled(functionId: String, enabled: Boolean) {
            states[functionId] = enabled
            updateCalls += 1
        }
    }

    @Test
    fun generatedAppFunctionsXmlAssetIsPackagedAndValid() {
        val app = RuntimeEnvironment.getApplication()
        val xmlBytes = app.assets.open(McpAppFunctionsSchema.ASSET_FILE_NAME).use { it.readBytes() }
        val xml = xmlBytes.toString(Charsets.UTF_8)
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(xmlBytes.inputStream())
        doc.documentElement.normalize()

        assertEquals("appfunctions", doc.documentElement.tagName)
        val nodes = doc.getElementsByTagName("appfunction")
        val ids = (0 until nodes.length).map { idx ->
            (nodes.item(idx) as Element).getElementsByTagName("id").item(0).textContent
        }

        assertEquals(McpAppFunctionsSchema.allFunctionIds().size, ids.size)
        assertTrue(McpAppFunctionsSchema.functionIdForTool("get_avatar_status") in ids)
        assertTrue(McpAppFunctionsSchema.RUN_QUICK_ROUTINE_FUNCTION_ID in ids)
        assertFalse(xml.contains("rez_prim"))
        assertFalse(xml.contains("rename_object"))
        assertFalse(xml.contains("run_app_test_suite"))
    }

    @Test
    fun marshalerCoercesTypedParametersAndUnwrapsSingleElementArrays() {
        val weatherSchema = McpCatalog.TOOLS_BY_NAME.getValue("set_weather").inputSchema
        val weatherJson = AppFunctionsMarshaler.mapToJsonObject(
            rawParams = mapOf(
                "preset" to arrayOf("light_rain"),
                "intensity" to doubleArrayOf(0.75),
            ),
            inputSchema = weatherSchema,
        )
        assertEquals("light_rain", weatherJson["preset"]?.jsonPrimitive?.content)
        assertEquals(0.75, weatherJson["intensity"]?.jsonPrimitive?.doubleOrNull ?: 0.0, 0.0001)

        val chatSchema = McpCatalog.TOOLS_BY_NAME.getValue("get_recent_chat").inputSchema
        val chatJson = AppFunctionsMarshaler.mapToJsonObject(
            rawParams = mapOf("limit" to "15"),
            inputSchema = chatSchema,
        )
        assertEquals(15, chatJson["limit"]?.jsonPrimitive?.intOrNull)

        val diagSchema = McpCatalog.TOOLS_BY_NAME.getValue("get_app_diagnostics").inputSchema
        val diagJson = AppFunctionsMarshaler.mapToJsonObject(
            rawParams = mapOf(
                "includeBreadcrumbs" to "true",
                "includeMeshScan" to booleanArrayOf(false),
            ),
            inputSchema = diagSchema,
        )
        assertEquals(true, diagJson["includeBreadcrumbs"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(false, diagJson["includeMeshScan"]?.jsonPrimitive?.booleanOrNull)
    }

    @Test
    fun safeToolExecutesThroughPolicyAndBridgeWhileMcpBridgeServiceStaysStopped() = runTest {
        McpRuntime.updateStatus(McpRuntimeStatus.Stopped)
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val execContext = AppFunctionsExecutionContext(
            policyController = policy,
            sessionBridge = bridge,
            quickRoutineRunner = QuickRoutineRunner(policy, bridge),
            routinesProvider = { BuiltInRoutines.ALL },
            isAppFunctionsEnabled = { true },
        )

        val result = AppFunctionsDispatcher.dispatch(
            functionIdentifier = McpAppFunctionsSchema.functionIdForTool("get_avatar_status"),
            arguments = buildJsonObject {},
            callingPackage = "com.google.android.googlequicksearchbox",
            execContext = execContext,
        )

        assertTrue(result is AppFunctionDispatchResult.Success)
        assertEquals(listOf("get_avatar_status"), bridge.calls.map { it.first })
        assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
        val audit = policy.auditLog.value.firstOrNull()
        assertNotNull(audit)
        assertEquals(McpAuditDecision.ALLOWED, audit?.decision)
        assertEquals("AppFunctions (com.google.android.googlequicksearchbox)", audit?.clientName)
    }

    @Test
    fun offToolAndKillSwitchUpdateSyncBackendAndReturnPolicyDenied() = runTest {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val backend = FakeBackend(isSupported = true)
        val syncController = AppFunctionsSyncController(backend = backend, initialMasterEnabled = true)

        val initial = syncController.sync(
            masterEnabled = true,
            permissions = policy.permissions.value,
            killSwitchEngaged = false,
            forcePushAll = true,
        )
        assertEquals(McpAppFunctionsSchema.allFunctionIds().size, initial.enabledFunctionCount)

        // Setting a tool to OFF updates AppFunctionManager enabled state to disabled
        policy.setPermission("get_recent_chat", McpToolPermission.OFF)
        val afterOff = syncController.sync(
            masterEnabled = true,
            permissions = policy.permissions.value,
            killSwitchEngaged = false,
        )
        assertEquals(initial.enabledFunctionCount - 1, afterOff.enabledFunctionCount)
        assertEquals(false, backend.states[McpAppFunctionsSchema.functionIdForTool("get_recent_chat")])

        val execContext = AppFunctionsExecutionContext(
            policyController = policy,
            sessionBridge = bridge,
            quickRoutineRunner = QuickRoutineRunner(policy, bridge),
            routinesProvider = { BuiltInRoutines.ALL },
            isAppFunctionsEnabled = { true },
        )

        val offResult = AppFunctionsDispatcher.dispatch(
            functionIdentifier = McpAppFunctionsSchema.functionIdForTool("get_recent_chat"),
            arguments = buildJsonObject {},
            callingPackage = "com.android.agent",
            execContext = execContext,
        )
        assertTrue(offResult is AppFunctionDispatchResult.Error)
        assertEquals(AppFunctionErrorKind.DENIED, (offResult as AppFunctionDispatchResult.Error).kind)
        assertTrue(bridge.calls.isEmpty())

        // Engaging Kill Switch disables ALL functions and blocks invocations
        policy.triggerKillSwitch("Test") { bridge.onKillSwitchTriggered() }
        val afterKill = syncController.sync(
            masterEnabled = true,
            permissions = policy.permissions.value,
            killSwitchEngaged = policy.killSwitchEngaged.value,
        )
        assertEquals(0, afterKill.enabledFunctionCount)
        assertTrue(backend.states.values.all { !it })

        val killResult = AppFunctionsDispatcher.dispatch(
            functionIdentifier = McpAppFunctionsSchema.functionIdForTool("get_avatar_status"),
            arguments = buildJsonObject {},
            callingPackage = "com.android.agent",
            execContext = execContext,
        )
        assertTrue(killResult is AppFunctionDispatchResult.Error)
        assertEquals(AppFunctionErrorKind.DENIED, (killResult as AppFunctionDispatchResult.Error).kind)
        assertTrue(bridge.calls.isEmpty())
    }

    @Test
    fun masterToggleDisabledBlocksAllInvocationsAndExcludedToolsAreRejected() = runTest {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()

        val disabledContext = AppFunctionsExecutionContext(
            policyController = policy,
            sessionBridge = bridge,
            quickRoutineRunner = QuickRoutineRunner(policy, bridge),
            routinesProvider = { BuiltInRoutines.ALL },
            isAppFunctionsEnabled = { false },
        )
        val disabledResult = AppFunctionsDispatcher.dispatch(
            functionIdentifier = McpAppFunctionsSchema.functionIdForTool("get_avatar_status"),
            arguments = buildJsonObject {},
            callingPackage = "com.android.agent",
            execContext = disabledContext,
        )
        assertTrue(disabledResult is AppFunctionDispatchResult.Error)
        assertEquals(AppFunctionErrorKind.DISABLED, (disabledResult as AppFunctionDispatchResult.Error).kind)

        val enabledContext = disabledContext.copy(isAppFunctionsEnabled = { true })
        for (forbidden in listOf("rez_prim", "rename_object", "run_app_test_suite")) {
            val res = AppFunctionsDispatcher.dispatch(
                functionIdentifier = McpAppFunctionsSchema.functionIdForTool(forbidden),
                arguments = buildJsonObject {},
                callingPackage = "com.android.agent",
                execContext = enabledContext,
            )
            assertTrue("Expected error for forbidden tool $forbidden", res is AppFunctionDispatchResult.Error)
            assertEquals(
                AppFunctionErrorKind.FUNCTION_NOT_FOUND,
                (res as AppFunctionDispatchResult.Error).kind,
            )
        }
        assertTrue(bridge.calls.isEmpty())
    }

    @Test
    fun runQuickRoutineExecutesSavedRoutineByNameThroughQuickRoutineRunner() = runTest {
        val policy = McpPolicyController()
        policy.setPermission("set_weather", McpToolPermission.ALLOW)
        val bridge = RecordingBridge()
        val runner = QuickRoutineRunner(policy, bridge)
        val customRoutine = QuickRoutine(
            id = "sunset_photo",
            name = "Sunset Photo",
            summary = "Set clear weather and check status",
            icon = QuickRoutineIcon.PHOTO_CAMERA,
            steps = listOf(
                QuickRoutineStep(
                    label = "Clear Weather",
                    toolName = "set_weather",
                    arguments = buildJsonObject { put("preset", "clear") },
                ),
                QuickRoutineStep(
                    label = "Avatar Status",
                    toolName = "get_avatar_status",
                ),
            ),
            isBuiltIn = false,
        )
        val execContext = AppFunctionsExecutionContext(
            policyController = policy,
            sessionBridge = bridge,
            quickRoutineRunner = runner,
            routinesProvider = { BuiltInRoutines.ALL + customRoutine },
            isAppFunctionsEnabled = { true },
        )

        val result = AppFunctionsDispatcher.dispatch(
            functionIdentifier = McpAppFunctionsSchema.RUN_QUICK_ROUTINE_FUNCTION_ID,
            arguments = buildJsonObject { put("routineName", "sunset photo") },
            callingPackage = "com.android.agent",
            execContext = execContext,
        )

        assertTrue(result is AppFunctionDispatchResult.Success)
        assertEquals(listOf("set_weather", "get_avatar_status"), bridge.calls.map { it.first })
        val payload = Json.parseToJsonElement((result as AppFunctionDispatchResult.Success).executionResult.text).jsonObject
        assertEquals("completed", payload["status"]?.jsonPrimitive?.content)
        assertEquals("sunset_photo", payload["routineId"]?.jsonPrimitive?.content)
        assertEquals(2, payload["stepsExecuted"]?.jsonPrimitive?.intOrNull)
        assertTrue(
            "Expected audit log to record calling AppFunctions clientName",
            policy.auditLog.value.any { it.clientName == "AppFunctions (com.android.agent)" && it.action == "set_weather" },
        )
    }

    @Test
    fun runQuickRoutineRejectsDisallowedStepToolsAndEnforcesAskApprovalPrompts() = runTest {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val runner = QuickRoutineRunner(policy, bridge)

        val routineWithTestSuite = QuickRoutine(
            id = "bad_suite",
            name = "Bad Suite",
            summary = "Contains excluded run_app_test_suite step",
            icon = QuickRoutineIcon.TUNE,
            steps = listOf(
                QuickRoutineStep(label = "Status", toolName = "get_avatar_status"),
                QuickRoutineStep(label = "Suite", toolName = "run_app_test_suite"),
            ),
            isBuiltIn = false,
        )
        val routineWithAskStep = QuickRoutine(
            id = "ask_weather",
            name = "Ask Weather",
            summary = "Invokes ASK-permission set_weather",
            icon = QuickRoutineIcon.WB_SUNNY,
            steps = listOf(
                QuickRoutineStep(
                    label = "Clear Weather",
                    toolName = "set_weather",
                    arguments = buildJsonObject { put("preset", "clear") },
                ),
            ),
            isBuiltIn = false,
        )
        val execContext = AppFunctionsExecutionContext(
            policyController = policy,
            sessionBridge = bridge,
            quickRoutineRunner = runner,
            routinesProvider = { listOf(routineWithTestSuite, routineWithAskStep) },
            isAppFunctionsEnabled = { true },
        )

        // 1. Custom routine containing run_app_test_suite must be rejected with DENIED before any step runs.
        val blocked = AppFunctionsDispatcher.dispatch(
            functionIdentifier = McpAppFunctionsSchema.RUN_QUICK_ROUTINE_FUNCTION_ID,
            arguments = buildJsonObject { put("routineId", "bad_suite") },
            callingPackage = "com.android.agent",
            execContext = execContext,
        )
        assertTrue(blocked is AppFunctionDispatchResult.Error)
        assertEquals(AppFunctionErrorKind.DENIED, (blocked as AppFunctionDispatchResult.Error).kind)
        assertTrue("No step should execute when routine contains a disallowed tool", bridge.calls.isEmpty())

        // 2. ASK step must prompt for approval (userInitiated = false) with AppFunctions clientName;
        // approving once allows completion.
        val approveDeferred = async {
            AppFunctionsDispatcher.dispatch(
                functionIdentifier = McpAppFunctionsSchema.RUN_QUICK_ROUTINE_FUNCTION_ID,
                arguments = buildJsonObject { put("routineId", "ask_weather") },
                callingPackage = "com.google.android.googlequicksearchbox",
                execContext = execContext,
            )
        }
        val pendingApprove = policy.pendingApprovals.first { it.isNotEmpty() }.first()
        assertEquals("set_weather", pendingApprove.toolName)
        assertEquals("AppFunctions (com.google.android.googlequicksearchbox)", pendingApprove.clientName)
        assertTrue(policy.resolveApproval(pendingApprove.id, McpApprovalChoice.APPROVE_ONCE))
        val approvedResult = approveDeferred.await()
        assertTrue("Expected routine to succeed after approval, got $approvedResult", approvedResult is AppFunctionDispatchResult.Success)
        assertEquals(listOf("set_weather"), bridge.calls.map { it.first })

        // 3. Denying an ASK step inside a routine must map to AppFunctionErrorKind.DENIED.
        val denyDeferred = async {
            AppFunctionsDispatcher.dispatch(
                functionIdentifier = McpAppFunctionsSchema.RUN_QUICK_ROUTINE_FUNCTION_ID,
                arguments = buildJsonObject { put("routineId", "ask_weather") },
                callingPackage = "com.android.agent",
                execContext = execContext,
            )
        }
        val pendingDeny = policy.pendingApprovals.first { it.isNotEmpty() }.first()
        assertTrue(policy.resolveApproval(pendingDeny.id, McpApprovalChoice.DENY))
        val deniedResult = denyDeferred.await()
        assertTrue(deniedResult is AppFunctionDispatchResult.Error)
        assertEquals(AppFunctionErrorKind.DENIED, (deniedResult as AppFunctionDispatchResult.Error).kind)
    }

    @Test
    fun userDeniedAndTimedOutApprovalsMapToDeniedErrorKind() = runTest {
        var fakeNow = 10_000L
        val policy = McpPolicyController(
            approvalTimeoutMs = 15_000L,
            clock = { fakeNow },
        )
        val bridge = RecordingBridge()
        val execContext = AppFunctionsExecutionContext(
            policyController = policy,
            sessionBridge = bridge,
            quickRoutineRunner = QuickRoutineRunner(policy, bridge),
            routinesProvider = { BuiltInRoutines.ALL },
            isAppFunctionsEnabled = { true },
        )

        // Direct tool call denied by user -> DENIED
        val denyDeferred = async {
            AppFunctionsDispatcher.dispatch(
                functionIdentifier = McpAppFunctionsSchema.functionIdForTool("set_weather"),
                arguments = buildJsonObject { put("preset", "clear") },
                callingPackage = "com.android.agent",
                execContext = execContext,
            )
        }
        val pendingDeny = policy.pendingApprovals.first { it.isNotEmpty() }.first()
        assertTrue(policy.resolveApproval(pendingDeny.id, McpApprovalChoice.DENY))
        val denyResult = denyDeferred.await()
        assertTrue(denyResult is AppFunctionDispatchResult.Error)
        assertEquals(AppFunctionErrorKind.DENIED, (denyResult as AppFunctionDispatchResult.Error).kind)

        // Direct tool call approval timed out -> DENIED
        val timeoutDeferred = async {
            AppFunctionsDispatcher.dispatch(
                functionIdentifier = McpAppFunctionsSchema.functionIdForTool("set_weather"),
                arguments = buildJsonObject { put("preset", "clear") },
                callingPackage = "com.android.agent",
                execContext = execContext,
            )
        }
        val _ = policy.pendingApprovals.first { it.isNotEmpty() }
        fakeNow += 20_000L
        val timeoutResult = timeoutDeferred.await()
        assertTrue(timeoutResult is AppFunctionDispatchResult.Error)
        assertEquals(AppFunctionErrorKind.DENIED, (timeoutResult as AppFunctionDispatchResult.Error).kind)
        assertTrue(bridge.calls.isEmpty())
    }

    @Test
    fun marshalerOmitsEmptyArraysAndListsForNonArrayParameters() {
        val weatherSchema = McpCatalog.TOOLS_BY_NAME.getValue("set_weather").inputSchema
        val weatherJson = AppFunctionsMarshaler.mapToJsonObject(
            rawParams = mapOf(
                "preset" to emptyArray<String>(),
                "intensity" to doubleArrayOf(),
            ),
            inputSchema = weatherSchema,
        )
        assertTrue("Empty arrays for scalar fields must be omitted, got $weatherJson", weatherJson.isEmpty())

        val untypedJson = AppFunctionsMarshaler.mapToJsonObject(
            rawParams = mapOf(
                "routineId" to emptyList<String>(),
                "routineName" to arrayOf<String>(),
                "count" to intArrayOf(),
                "flags" to booleanArrayOf(),
                "longs" to longArrayOf(),
                "floats" to floatArrayOf(),
            ),
            inputSchema = null,
        )
        assertTrue("Empty arrays/lists for non-array fields must be omitted, got $untypedJson", untypedJson.isEmpty())

        // Explicit array schema property preserves empty arrays.
        val arraySchema = buildJsonObject {
            put(
                "properties",
                buildJsonObject {
                    put("tags", buildJsonObject { put("type", "array") })
                },
            )
        }
        val arrayJson = AppFunctionsMarshaler.mapToJsonObject(
            rawParams = mapOf("tags" to emptyList<String>()),
            inputSchema = arraySchema,
        )
        assertEquals(JsonArray(emptyList()), arrayJson["tags"])
    }

    @Test
    fun runQuickRoutineReturnsInvalidArgumentForNonPrimitiveRoutineIds() = runTest {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val execContext = AppFunctionsExecutionContext(
            policyController = policy,
            sessionBridge = bridge,
            quickRoutineRunner = QuickRoutineRunner(policy, bridge),
            routinesProvider = { BuiltInRoutines.ALL },
            isAppFunctionsEnabled = { true },
        )

        val result = AppFunctionsDispatcher.dispatch(
            functionIdentifier = McpAppFunctionsSchema.RUN_QUICK_ROUTINE_FUNCTION_ID,
            arguments = buildJsonObject {
                put("routineId", buildJsonArray {})
                put("routineName", buildJsonObject { put("nested", "photo_studio") })
            },
            callingPackage = "com.android.agent",
            execContext = execContext,
        )

        assertTrue(result is AppFunctionDispatchResult.Error)
        assertEquals(AppFunctionErrorKind.INVALID_ARGUMENT, (result as AppFunctionDispatchResult.Error).kind)
        assertTrue(bridge.calls.isEmpty())
    }

    @Test
    fun manifestServiceIsDisabledBelowApi36ViaBoolResource() {
        val app = RuntimeEnvironment.getApplication()
        assertFalse(
            "enable_app_functions_service must be false on API < 36",
            app.resources.getBoolean(R.bool.enable_app_functions_service),
        )
        val serviceInfo = app.packageManager.getServiceInfo(
            ComponentName(app, LinkpointAppFunctionService::class.java),
            PackageManager.MATCH_DISABLED_COMPONENTS,
        )
        assertFalse(
            "LinkpointAppFunctionService must be disabled in manifest on API < 36",
            serviceInfo.enabled,
        )
    }

    @Test
    fun syncControllerSerializesStateUpdatesInsideLockUnderConcurrency() {
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val states = LinkedHashMap<String, Boolean>()
        val backend = object : AppFunctionStateBackend {
            override val isSupported: Boolean = true
            override fun setFunctionEnabled(functionId: String, enabled: Boolean) {
                if (firstEntered.count > 0) {
                    firstEntered.countDown()
                    val _ = releaseFirst.await(5, TimeUnit.SECONDS)
                }
                states[functionId] = enabled
            }
        }
        val controller = AppFunctionsSyncController(backend = backend, initialMasterEnabled = true)
        val policy = McpPolicyController()

        val firstThread = Thread {
            val _ = controller.sync(
                masterEnabled = true,
                permissions = policy.permissions.value,
                killSwitchEngaged = false,
                forcePushAll = true,
            )
        }
        firstThread.start()
        assertTrue(firstEntered.await(5, TimeUnit.SECONDS))

        val secondThread = Thread {
            val _ = controller.sync(
                masterEnabled = false,
                permissions = policy.permissions.value,
                killSwitchEngaged = false,
                forcePushAll = true,
            )
        }
        secondThread.start()
        releaseFirst.countDown()
        firstThread.join(5_000)
        secondThread.join(5_000)

        assertFalse("Final snapshot must reflect second (disabled) sync, never stale first snapshot", controller.state.value.masterEnabled)
        assertEquals(0, controller.state.value.enabledFunctionCount)
        assertTrue("Backend must match final disabled state", states.values.all { !it })
    }

    @Test
    fun settingsBackupReloadUpdatesAppFunctionsMasterToggleAndSyncState() {
        val app = RuntimeEnvironment.getApplication() as LinkpointApp
        val host = app.host
        host.setAppFunctionsEnabled(true)
        assertTrue(host.mcpAppFunctionsEnabled.value)
        assertTrue(host.appFunctionsSyncState.value.masterEnabled)

        // Simulate settings backup import/reset mutating prefs directly before reloadPreferencesFromStore().
        host.prefs.mcpAppFunctionsEnabled = false
        host.reloadPreferencesFromStore()

        assertFalse(host.mcpAppFunctionsEnabled.value)
        assertFalse(host.appFunctionsSyncState.value.masterEnabled)
        assertEquals(0, host.appFunctionsSyncState.value.enabledFunctionCount)

        // Restore default for subsequent tests.
        host.setAppFunctionsEnabled(true)
    }

    @Test
    fun coldStartDisconnectedInvocationReturnsClearStatusWithoutStartingMcpBridgeService() = runTest {
        val app = RuntimeEnvironment.getApplication() as LinkpointApp
        McpRuntime.policyController = null
        McpRuntime.sessionBridge = null
        McpRuntime.appFunctionsEnabledProvider = { true }
        McpRuntime.updateStatus(McpRuntimeStatus.Stopped)

        assertNull("Expected fresh cold process without ViewerHost", app.hostOrNull)

        val functionId = McpAppFunctionsSchema.functionIdForTool("get_avatar_status")
        assertNull(AppFunctionsDispatcher.preflightValidate(app, functionId))
        assertNull(
            "Cold resolveExecutionContext must not initialize ViewerHost",
            AppFunctionsDispatcher.resolveExecutionContext(app),
        )
        assertNull("resolveExecutionContext must leave hostOrNull null on cold start", app.hostOrNull)

        val result = AppFunctionsDispatcher.dispatchCold(
            context = app,
            functionIdentifier = functionId,
        )

        assertNull("Cold get_avatar_status must not initialize ViewerHost", app.hostOrNull)
        assertTrue("Expected disconnected status response, got $result", result is AppFunctionDispatchResult.Success)
        val payload = Json.parseToJsonElement((result as AppFunctionDispatchResult.Success).executionResult.text).jsonObject
        assertEquals("DISCONNECTED", payload["connectionState"]?.jsonPrimitive?.content)
        assertEquals("—", payload["regionName"]?.jsonPrimitive?.content)
        assertEquals(false, payload["rlvaEnabled"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(0, payload["rlvaRestrictionCount"]?.jsonPrimitive?.intOrNull)
        assertEquals(false, payload["autopilotActive"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(false, payload["poserEnabled"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
    }

    @Test
    fun coldStartDisabledPreflightRejectsWithoutInitializingViewerHost() {
        val app = RuntimeEnvironment.getApplication() as LinkpointApp
        McpRuntime.policyController = null
        McpRuntime.sessionBridge = null
        McpRuntime.appFunctionsEnabledProvider = { true }
        val prefs = Prefs(app)
        prefs.mcpAppFunctionsEnabled = false

        val functionId = McpAppFunctionsSchema.functionIdForTool("get_avatar_status")
        val preflightError = AppFunctionsDispatcher.preflightValidate(app, functionId)
        assertNotNull(preflightError)
        assertEquals(AppFunctionErrorKind.DISABLED, preflightError?.kind)
        assertEquals(AppFunctionErrorReason.Disabled, preflightError?.reason)

        val coldResult = AppFunctionsDispatcher.dispatchCold(app, functionId)
        assertTrue(coldResult is AppFunctionDispatchResult.Error)
        assertEquals(AppFunctionErrorKind.DISABLED, (coldResult as AppFunctionDispatchResult.Error).kind)
        assertNull("Disabled cold AppFunctions call must not initialize ViewerHost", app.hostOrNull)
    }

    @Test
    fun coldStartUnknownAndExcludedFunctionsFailPreflightWithoutInitializingViewerHost() {
        val app = RuntimeEnvironment.getApplication() as LinkpointApp
        McpRuntime.policyController = null
        McpRuntime.sessionBridge = null
        McpRuntime.appFunctionsEnabledProvider = { true }

        val invalidIds = listOf(
            "app.linkpoint.viewer.mcp.nonexistent_tool",
            McpAppFunctionsSchema.functionIdForTool("rez_prim"),
            McpAppFunctionsSchema.functionIdForTool("run_app_test_suite"),
        )
        for (functionId in invalidIds) {
            val preflightError = AppFunctionsDispatcher.preflightValidate(app, functionId)
            assertNotNull("Expected preflight error for $functionId", preflightError)
            assertEquals(AppFunctionErrorKind.FUNCTION_NOT_FOUND, preflightError?.kind)

            val coldResult = AppFunctionsDispatcher.dispatchCold(app, functionId)
            assertTrue("Expected error for $functionId", coldResult is AppFunctionDispatchResult.Error)
            assertEquals(AppFunctionErrorKind.FUNCTION_NOT_FOUND, (coldResult as AppFunctionDispatchResult.Error).kind)
        }
        assertNull("Unknown/excluded cold AppFunctions calls must not initialize ViewerHost", app.hostOrNull)
    }

    @Test
    fun coldStartGetAvatarStatusHonorsPersistedOffAndAskPermissionsWithoutInitializingViewerHost() {
        val app = RuntimeEnvironment.getApplication() as LinkpointApp
        McpRuntime.policyController = null
        McpRuntime.sessionBridge = null
        McpRuntime.appFunctionsEnabledProvider = { true }
        val prefs = Prefs(app)
        val functionId = McpAppFunctionsSchema.functionIdForTool("get_avatar_status")

        prefs.saveMcpToolPermissions(mapOf("get_avatar_status" to McpToolPermission.OFF.name))
        val offResult = AppFunctionsDispatcher.dispatchCold(app, functionId)
        assertTrue("Expected error when get_avatar_status is OFF, got $offResult", offResult is AppFunctionDispatchResult.Error)
        assertEquals(AppFunctionErrorKind.DENIED, (offResult as AppFunctionDispatchResult.Error).kind)
        assertNull("OFF cold get_avatar_status must not initialize ViewerHost", app.hostOrNull)

        prefs.saveMcpToolPermissions(mapOf("get_avatar_status" to McpToolPermission.ASK.name))
        val askResult = AppFunctionsDispatcher.dispatchCold(app, functionId)
        assertTrue("Expected error when get_avatar_status is ASK, got $askResult", askResult is AppFunctionDispatchResult.Error)
        val askError = askResult as AppFunctionDispatchResult.Error
        assertEquals(AppFunctionErrorKind.SYSTEM_ERROR, askError.kind)
        assertEquals(AppFunctionErrorReason.RuntimeUnavailable, askError.reason)
        assertNull("ASK cold get_avatar_status must not initialize ViewerHost", app.hostOrNull)
    }

    @Test
    fun coldStartNonStatusToolsFailClosedWithoutInitializingViewerHost() {
        val app = RuntimeEnvironment.getApplication() as LinkpointApp
        McpRuntime.policyController = null
        McpRuntime.sessionBridge = null
        McpRuntime.appFunctionsEnabledProvider = { true }

        val nonStatusIds = listOf(
            McpAppFunctionsSchema.functionIdForTool("get_nearby_avatars"),
            McpAppFunctionsSchema.functionIdForTool("set_weather"),
            McpAppFunctionsSchema.RUN_QUICK_ROUTINE_FUNCTION_ID,
        )
        for (functionId in nonStatusIds) {
            assertNull("Valid tool $functionId should pass preflight", AppFunctionsDispatcher.preflightValidate(app, functionId))
            val result = AppFunctionsDispatcher.dispatchCold(app, functionId)
            assertTrue("Expected RuntimeUnavailable for $functionId, got $result", result is AppFunctionDispatchResult.Error)
            val err = result as AppFunctionDispatchResult.Error
            assertEquals(AppFunctionErrorKind.SYSTEM_ERROR, err.kind)
            assertEquals(AppFunctionErrorReason.RuntimeUnavailable, err.reason)
        }
        assertNull("Session-dependent cold AppFunctions calls must not initialize ViewerHost", app.hostOrNull)
    }

    @Test
    fun resolveExecutionContextHonorsInjectedMcpRuntimeWithoutViewerHost() {
        val app = RuntimeEnvironment.getApplication() as LinkpointApp
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        McpRuntime.policyController = policy
        McpRuntime.sessionBridge = bridge
        McpRuntime.appFunctionsEnabledProvider = { true }
        try {
            val execContext = AppFunctionsDispatcher.resolveExecutionContext(app)
            assertNotNull("Injected McpRuntime must resolve without ViewerHost", execContext)
            assertEquals(policy, execContext?.policyController)
            assertEquals(bridge, execContext?.sessionBridge)
            assertNull("Resolving injected McpRuntime must not initialize ViewerHost", app.hostOrNull)
        } finally {
            McpRuntime.policyController = null
            McpRuntime.sessionBridge = null
            McpRuntime.appFunctionsEnabledProvider = { true }
        }
    }

    @Test
    fun platformBackendIsSafeNoOpBelowApi36() {
        val app = RuntimeEnvironment.getApplication()
        val backend = PlatformAppFunctionStateBackend(app)
        assertFalse("Robolectric SDK 35 must report platform AppFunctions unsupported", backend.isSupported)
        // Must not throw NoClassDefFoundError or VerifyError on pre-API-36 devices.
        backend.setFunctionEnabled(McpAppFunctionsSchema.functionIdForTool("get_avatar_status"), true)
        backend.setFunctionEnabled(McpAppFunctionsSchema.RUN_QUICK_ROUTINE_FUNCTION_ID, false)
    }

    @Test
    fun allAppFunctionErrorReasonsFormatLocalizedMessages() {
        val app = RuntimeEnvironment.getApplication()
        val reasons = listOf(
            AppFunctionErrorReason.Disabled,
            AppFunctionErrorReason.UnknownFunction("app.linkpoint.viewer.unknown"),
            AppFunctionErrorReason.KillSwitchEngaged,
            AppFunctionErrorReason.RunnerUninitialized,
            AppFunctionErrorReason.MissingRoutineSelector("photo_studio, club_arrival"),
            AppFunctionErrorReason.RoutineNotFound("bad_id", "Bad Routine", "photo_studio"),
            AppFunctionErrorReason.DisallowedRoutineTool("Photo Studio", "rez_prim"),
            AppFunctionErrorReason.RoutineCancelled("Photo Studio", 1, 4, "cancelled"),
            AppFunctionErrorReason.RoutineFailed("Photo Studio", 2, 4, "set_weather", "timeout"),
            AppFunctionErrorReason.RoutineAlreadyRunning("Photo Studio"),
            AppFunctionErrorReason.RawToolError("tool error"),
            AppFunctionErrorReason.RuntimeUnavailable,
            AppFunctionErrorReason.Cancelled,
            AppFunctionErrorReason.Unexpected(null),
            AppFunctionErrorReason.Unexpected("custom detail"),
        )
        for (reason in reasons) {
            val formatted = reason.formatLocalized(app)
            assertTrue("Expected non-blank localized message for $reason", formatted.isNotBlank())
            val dispatchError = AppFunctionDispatchResult.Error(AppFunctionErrorKind.APP_ERROR, reason)
            assertEquals(formatted, dispatchError.formatMessage(app))
        }
        assertEquals("custom detail", AppFunctionErrorReason.Unexpected("custom detail").formatLocalized(app))
        assertTrue(AppFunctionErrorReason.UnknownFunction("fn.x").formatLocalized(app).contains("fn.x"))
        assertTrue(AppFunctionErrorReason.RoutineAlreadyRunning("Photo Studio").formatLocalized(app).contains("Photo Studio"))
    }

    @Test
    fun externalRoutineIntentIsDisabledByDefaultAndRequiresValidEncryptedTriggerToken() = runTest {
        val app = RuntimeEnvironment.getApplication()
        val policy = McpPolicyController()
        policy.setPermission("set_weather", McpToolPermission.ALLOW)
        val bridge = RecordingBridge()
        val runner = QuickRoutineRunner(policy, bridge)
        val secretToken = "tok_0123456789abcdef_secret_install_token"

        val customRoutine = QuickRoutine(
            id = "desk_mode",
            name = "Desk Mode",
            summary = "Set clear weather",
            icon = QuickRoutineIcon.WB_SUNNY,
            steps = listOf(
                QuickRoutineStep(
                    label = "Clear Weather",
                    toolName = "set_weather",
                    arguments = buildJsonObject { put("preset", "clear") },
                ),
            ),
            isBuiltIn = false,
        )

        var optInEnabled = false
        val execContext = AppFunctionsExecutionContext(
            policyController = policy,
            sessionBridge = bridge,
            quickRoutineRunner = runner,
            routinesProvider = { BuiltInRoutines.ALL + customRoutine },
            isAppFunctionsEnabled = { true },
            isExternalRoutineIntentEnabled = { optInEnabled },
            externalRoutineTriggerToken = { secretToken },
        )

        val validIntent = android.content.Intent(ExternalRoutineTriggerReceiver.ACTION_RUN_ROUTINE).apply {
            putExtra(ExternalRoutineTriggerReceiver.EXTRA_ROUTINE_ID, "desk_mode")
            putExtra(ExternalRoutineTriggerReceiver.EXTRA_TRIGGER_TOKEN, secretToken)
            putExtra(ExternalRoutineTriggerReceiver.EXTRA_CALLER_LABEL, "Tasker")
        }

        // 1. Disabled by default -> returns DISABLED and logs audit event without running any tool.
        val disabledRes = ExternalRoutineTriggerReceiver.handleIntent(app, validIntent, execContext)
        assertTrue(disabledRes is AppFunctionDispatchResult.Error)
        assertEquals(AppFunctionErrorKind.DISABLED, (disabledRes as AppFunctionDispatchResult.Error).kind)
        assertEquals(AppFunctionErrorReason.ExternalIntentDisabled, disabledRes.reason)
        assertTrue(bridge.calls.isEmpty())

        // 2. Opt-in enabled, but missing/wrong token -> DENIED.
        optInEnabled = true
        val wrongTokenIntent = android.content.Intent(ExternalRoutineTriggerReceiver.ACTION_RUN_ROUTINE).apply {
            putExtra(ExternalRoutineTriggerReceiver.EXTRA_ROUTINE_ID, "desk_mode")
            putExtra(ExternalRoutineTriggerReceiver.EXTRA_TRIGGER_TOKEN, "wrong_token_value")
            putExtra(ExternalRoutineTriggerReceiver.EXTRA_CALLER_LABEL, "Tasker")
        }
        val deniedRes = ExternalRoutineTriggerReceiver.handleIntent(app, wrongTokenIntent, execContext)
        assertTrue(deniedRes is AppFunctionDispatchResult.Error)
        assertEquals(AppFunctionErrorKind.DENIED, (deniedRes as AppFunctionDispatchResult.Error).kind)
        assertEquals(AppFunctionErrorReason.InvalidTriggerToken, deniedRes.reason)
        assertTrue(bridge.calls.isEmpty())

        // 3. Opt-in enabled + valid token -> executes routine and does NOT start McpBridgeService.
        val successRes = ExternalRoutineTriggerReceiver.handleIntent(app, validIntent, execContext)
        assertTrue("Expected Success, got $successRes", successRes is AppFunctionDispatchResult.Success)
        assertEquals(listOf("set_weather"), bridge.calls.map { it.first })
        assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)

        // 4. Kill switch engaged -> DENIED even with valid token.
        policy.triggerKillSwitch("test") {}
        val killedRes = ExternalRoutineTriggerReceiver.handleIntent(app, validIntent, execContext)
        assertTrue(killedRes is AppFunctionDispatchResult.Error)
        assertEquals(AppFunctionErrorKind.DENIED, (killedRes as AppFunctionDispatchResult.Error).kind)
        assertEquals(AppFunctionErrorReason.KillSwitchEngaged, killedRes.reason)
    }

    @Test
    fun externalRoutineErrorReasonsFormatLocalizedMessages() {
        val app = RuntimeEnvironment.getApplication()
        assertTrue(AppFunctionErrorReason.ExternalIntentDisabled.formatLocalized(app).isNotBlank())
        assertTrue(AppFunctionErrorReason.InvalidTriggerToken.formatLocalized(app).isNotBlank())
    }
}
