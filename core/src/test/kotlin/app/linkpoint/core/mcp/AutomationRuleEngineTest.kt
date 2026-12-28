package app.linkpoint.core.mcp

import app.linkpoint.core.net.NetworkTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

class AutomationRuleEngineTest {

    private class RecordingBridge : McpSessionBridge {
        val calls = CopyOnWriteArrayList<Pair<String, JsonObject>>()
        val killSwitchCalls = AtomicLong(0L)

        override suspend fun executeTool(toolName: String, arguments: JsonObject): McpExecutionResult {
            calls += toolName to arguments
            return McpExecutionResult(text = "{\"ok\":true,\"tool\":\"$toolName\"}")
        }

        override suspend fun readResource(uri: String): McpExecutionResult = McpExecutionResult(text = "{}")

        override fun onKillSwitchTriggered() {
            val _ = killSwitchCalls.incrementAndGet()
        }
    }

    private fun clubNightRoutine(): QuickRoutine = QuickRoutine(
        id = "club_night",
        name = "Club Night",
        summary = "Party outfit, dance AO, online presence, and medium graphics",
        icon = QuickRoutineIcon.MUSIC_NOTE,
        steps = listOf(
            AutomationStepBuilders.outfitStep("Midnight Neon"),
            AutomationStepBuilders.aoSetStep("Dance"),
            AutomationStepBuilders.eepEnvironmentStep(mode = "preset", preset = "Midnight"),
            AutomationStepBuilders.presenceStep("online"),
            AutomationStepBuilders.graphicsStep(graphicsPreset = "medium", drawDistanceMeters = 96),
        ),
        isBuiltIn = false,
    )

    @Test
    fun `versioned JSON codec round-trips custom routines and strips WORLD_BUILD tools`() {
        val safeRoutine = clubNightRoutine()
        val taintedRoutine = QuickRoutine(
            id = "tainted",
            name = "Tainted",
            summary = "Has forbidden world-build step",
            icon = QuickRoutineIcon.AUTO_AWESOME,
            steps = listOf(
                AutomationStepBuilders.presenceStep("away"),
                QuickRoutineStep("Rez Box", "rez_prim", buildJsonObject { put("shape", "box") }),
                QuickRoutineStep(
                    "Rename",
                    "rename_object",
                    buildJsonObject {
                        put("localId", 1)
                        put("name", "x")
                    },
                ),
            ),
            isBuiltIn = false,
        )

        val encoded = AutomationStorageCodec.encodeCustomRoutines(listOf(safeRoutine, taintedRoutine))
        val decoded = AutomationStorageCodec.decodeCustomRoutines(encoded)

        assertEquals(2, decoded.size)
        assertEquals("club_night", decoded[0].id)
        assertEquals(5, decoded[0].steps.size)
        assertEquals("select_ao_set", decoded[0].steps[1].toolName)
        assertEquals("set_eep_environment", decoded[0].steps[2].toolName)
        assertFalse(decoded[0].isBuiltIn)

        // Forbidden WORLD_BUILD steps were stripped on encode/decode.
        assertEquals(1, decoded[1].steps.size)
        assertEquals("send_social_message", decoded[1].steps[0].toolName)

        // Corrupt JSON fails closed.
        assertTrue(AutomationStorageCodec.decodeCustomRoutines("{not-json").isEmpty())
        assertTrue(AutomationStorageCodec.decodeCustomRoutines("""{"schemaVersion":99,"routines":[]}""").isEmpty())
    }

    @Test
    fun `versioned JSON codec round-trips automation rules and handles blank as null`() {
        assertNull(AutomationStorageCodec.decodeRules(null))
        assertNull(AutomationStorageCodec.decodeRules("   "))

        val rule = AutomationRule(
            id = "rule_club",
            name = "Club Night",
            routineId = "club_night",
            triggerType = AutomationTriggerType.REGION_ENTER,
            matchValue = "Neon District",
            enabled = true,
            debounceMs = 2_000L,
            cooldownMs = 30_000L,
        )
        val encoded = AutomationStorageCodec.encodeRules(listOf(rule))
        val decoded = AutomationStorageCodec.decodeRules(encoded)

        assertNotNull(decoded)
        assertEquals(1, decoded!!.size)
        assertEquals(rule, decoded[0])
    }

    @Test
    fun `fires region arrival rule after debounce and enforces cooldown window`() = runBlocking {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val nowMs = AtomicLong(100_000L)
        val routine = clubNightRoutine()
        val rule = AutomationRule(
            id = "rule_club",
            name = "Club Night",
            routineId = routine.id,
            triggerType = AutomationTriggerType.REGION_ENTER,
            matchValue = "Neon District",
            enabled = true,
            debounceMs = 40L,
            cooldownMs = 60_000L,
        )
        val firedReasons = CopyOnWriteArrayList<String>()

        val engine = AutomationRuleEngine(
            runner = runner,
            policy = policy,
            scope = scope,
            rulesProvider = { listOf(rule) },
            routinesProvider = { BuiltInRoutines.ALL + routine },
            onBeforeExecute = { _, _, reason -> firedReasons += reason },
            clockMs = { nowMs.get() },
        )

        // Cold start baseline does not fire even if already in Neon District.
        engine.onContextChanged(AutomationContextSnapshot(regionName = "Home", regionHandle = 1L))
        delay(80L)
        assertTrue(bridge.calls.isEmpty())

        // Transition into Neon District -> fires after debounce.
        engine.onContextChanged(AutomationContextSnapshot(regionName = "Neon District", regionHandle = 2L))
        delay(120L)
        assertEquals(1, firedReasons.size)
        assertTrue(firedReasons[0].contains("Neon District"))
        assertEquals(5, bridge.calls.size)

        // Leave and re-enter within cooldown -> suppressed.
        nowMs.addAndGet(10_000L)
        engine.onContextChanged(AutomationContextSnapshot(regionName = "Home", regionHandle = 1L))
        engine.onContextChanged(AutomationContextSnapshot(regionName = "Neon District", regionHandle = 2L))
        delay(120L)
        assertEquals(1, firedReasons.size)

        // Advance past cooldown -> fires again.
        nowMs.addAndGet(65_000L)
        engine.onContextChanged(AutomationContextSnapshot(regionName = "Home", regionHandle = 1L))
        engine.onContextChanged(AutomationContextSnapshot(regionName = "Neon District", regionHandle = 2L))
        delay(120L)
        assertEquals(2, firedReasons.size)

        scope.cancel()
    }

    @Test
    fun `cancels pending debounced trigger when parcel or thermal state oscillates back`() = runBlocking {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val rule = AutomationRule(
            id = "rule_thermal",
            name = "Thermal Guard",
            routineId = BuiltInRoutines.BATTERY_SAVER.id,
            triggerType = AutomationTriggerType.BATTERY_OR_THERMAL,
            enabled = true,
            debounceMs = 150L,
            cooldownMs = 30_000L,
        )

        val engine = AutomationRuleEngine(
            runner = runner,
            policy = policy,
            scope = scope,
            rulesProvider = { listOf(rule) },
            routinesProvider = { BuiltInRoutines.ALL },
        )

        engine.onContextChanged(AutomationContextSnapshot(thermalThrottlingActive = false))
        // Spike thermal throttling, then clear before debounce elapses.
        engine.onContextChanged(AutomationContextSnapshot(thermalThrottlingActive = true))
        delay(40L)
        engine.onContextChanged(AutomationContextSnapshot(thermalThrottlingActive = false))
        delay(200L)

        assertTrue("Oscillating thermal spike must not fire routine", bridge.calls.isEmpty())
        scope.cancel()
    }

    @Test
    fun `blocks teleport_to_slurl inside region and parcel arrival rules to prevent infinite loops`() = runBlocking {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)
        val scope = CoroutineScope(coroutineContext + SupervisorJob())

        val loopRoutine = QuickRoutine(
            id = "loop_tp",
            name = "Teleport Loop",
            summary = "Teleports away",
            icon = QuickRoutineIcon.PLACE,
            steps = listOf(AutomationStepBuilders.landmarkStep("secondlife://Ahern/128/128/25")),
            isBuiltIn = false,
        )
        val regionRule = AutomationRule(
            id = "rule_loop",
            name = "Loop Rule",
            routineId = loopRoutine.id,
            triggerType = AutomationTriggerType.PARCEL_ENTER,
            matchValue = "Sandbox",
            enabled = true,
            debounceMs = 0L,
        )

        assertFalse(AutomationStepBuilders.isRoutineSafeForTrigger(loopRoutine, AutomationTriggerType.REGION_ENTER))
        assertFalse(AutomationStepBuilders.isRoutineSafeForTrigger(loopRoutine, AutomationTriggerType.PARCEL_ENTER))
        assertTrue(AutomationStepBuilders.isRoutineSafeForTrigger(loopRoutine, AutomationTriggerType.APP_BACKGROUND))

        val engine = AutomationRuleEngine(
            runner = runner,
            policy = policy,
            scope = scope,
            rulesProvider = { listOf(regionRule) },
            routinesProvider = { listOf(loopRoutine) },
        )

        engine.onContextChanged(AutomationContextSnapshot(parcelLocalId = 1, parcelName = "Home"))
        engine.onContextChanged(AutomationContextSnapshot(parcelLocalId = 2, parcelName = "Sandbox"))
        delay(80L)

        assertTrue("Teleport loop rule must never execute bridge tools", bridge.calls.isEmpty())
        assertTrue(
            "Loop guard denial must be recorded in audit log",
            policy.auditLog.value.any { it.action == "RULE_LOOP_GUARD" && it.decision == McpAuditDecision.DENIED_BY_POLICY },
        )
        scope.cancel()
    }

    @Test
    fun `outfitStep includes optional folderUuid and round-trips through storage codec`() {
        val folderId = "11111111-2222-3333-4444-555555555555"
        val pickedStep = AutomationStepBuilders.outfitStep("Club Neon", folderUuid = folderId)
        val manualStep = AutomationStepBuilders.outfitStep("Casual")

        assertEquals("wear_or_detach_inventory", pickedStep.toolName)
        assertEquals(folderId, with(AutomationStorageCodec) { pickedStep.stringArg("folderUuid") })
        assertEquals("Club Neon", with(AutomationStorageCodec) { pickedStep.stringArg("query") })
        assertEquals("", with(AutomationStorageCodec) { manualStep.stringArg("folderUuid") })
        assertEquals("Casual", with(AutomationStorageCodec) { manualStep.stringArg("query") })

        val routine = QuickRoutine(
            id = "outfit_roundtrip",
            name = "Outfit Roundtrip",
            summary = "Test",
            icon = QuickRoutineIcon.CHECKROOM,
            steps = listOf(pickedStep, manualStep),
            isBuiltIn = false,
        )
        val decoded = AutomationStorageCodec.decodeCustomRoutines(
            AutomationStorageCodec.encodeCustomRoutines(listOf(routine)),
        )
        assertEquals(1, decoded.size)
        assertEquals(folderId, with(AutomationStorageCodec) { decoded[0].steps[0].stringArg("folderUuid") })
        assertEquals("Club Neon", with(AutomationStorageCodec) { decoded[0].steps[0].stringArg("query") })
    }

    @Test
    fun `teleportHomeStep uses teleport_history_action home and is blocked by arrival loop guard`() = runBlocking {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)
        val scope = CoroutineScope(coroutineContext + SupervisorJob())

        val homeStep = AutomationStepBuilders.teleportHomeStep()
        assertEquals("teleport_history_action", homeStep.toolName)
        assertEquals("home", with(AutomationStorageCodec) { homeStep.stringArg("action") })
        assertTrue(AutomationStepBuilders.isTeleportHomeStep(homeStep))
        assertTrue(QuickRoutineRunner.isToolAllowedInRoutine(homeStep.toolName))

        val homeRoutine = QuickRoutine(
            id = "go_home",
            name = "Go Home",
            summary = "Teleport home",
            icon = QuickRoutineIcon.PLACE,
            steps = listOf(homeStep),
            isBuiltIn = false,
        )
        assertTrue(AutomationStepBuilders.containsTeleportStep(homeRoutine))
        assertFalse(AutomationStepBuilders.isRoutineSafeForTrigger(homeRoutine, AutomationTriggerType.REGION_ENTER))
        assertFalse(AutomationStepBuilders.isRoutineSafeForTrigger(homeRoutine, AutomationTriggerType.PARCEL_ENTER))
        assertTrue(AutomationStepBuilders.isRoutineSafeForTrigger(homeRoutine, AutomationTriggerType.APP_BACKGROUND))

        // Running manually succeeds and dispatches teleport_history_action(action="home").
        val status = runner.run(homeRoutine)
        assertTrue(status is QuickRoutineStatus.Completed)
        assertEquals(1, bridge.calls.size)
        assertEquals("teleport_history_action", bridge.calls[0].first)
        assertEquals("home", bridge.calls[0].second["action"]?.toString()?.trim('"'))

        // Binding to REGION_ENTER is blocked by loop guard.
        bridge.calls.clear()
        val regionRule = AutomationRule(
            id = "rule_home_loop",
            name = "Home Loop",
            routineId = homeRoutine.id,
            triggerType = AutomationTriggerType.REGION_ENTER,
            matchValue = "Ahern",
            enabled = true,
            debounceMs = 0L,
        )
        val engine = AutomationRuleEngine(
            runner = runner,
            policy = policy,
            scope = scope,
            rulesProvider = { listOf(regionRule) },
            routinesProvider = { listOf(homeRoutine) },
        )
        engine.onContextChanged(AutomationContextSnapshot(regionName = "Start", regionHandle = 1L))
        engine.onContextChanged(AutomationContextSnapshot(regionName = "Ahern", regionHandle = 2L))
        delay(80L)
        assertTrue("Home teleport routine must be blocked on REGION_ENTER", bridge.calls.isEmpty())
        scope.cancel()
    }

    @Test
    fun `emergency kill switch cancels pending debounced triggers and suppresses automatic rules until reset`() = runBlocking {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)
        val scope = CoroutineScope(coroutineContext + SupervisorJob())

        val bgRule = AutomationRule(
            id = "rule_bg",
            name = "Stealth Background",
            routineId = BuiltInRoutines.STEALTH_AWAY.id,
            triggerType = AutomationTriggerType.APP_BACKGROUND,
            enabled = true,
            debounceMs = 120L,
            cooldownMs = 10_000L,
        )
        val firedSignal = CompletableDeferred<Unit>()
        val engine = AutomationRuleEngine(
            runner = runner,
            policy = policy,
            scope = scope,
            rulesProvider = { listOf(bgRule) },
            routinesProvider = { BuiltInRoutines.ALL },
            onBeforeExecute = { _, _, _ -> val _ = firedSignal.complete(Unit) },
        )

        engine.onContextChanged(AutomationContextSnapshot(appInForeground = true))
        engine.onContextChanged(AutomationContextSnapshot(appInForeground = false))
        delay(30L)

        // Engage kill switch before debounce finishes.
        policy.triggerKillSwitch("Test") { bridge.onKillSwitchTriggered() }
        engine.onKillSwitchTriggered()
        delay(180L)

        assertTrue("Pending rule must be cancelled by kill switch", bridge.calls.isEmpty())
        assertFalse(firedSignal.isCompleted)

        // Further transitions while kill switch is engaged remain suppressed.
        engine.onContextChanged(AutomationContextSnapshot(appInForeground = true))
        engine.onContextChanged(AutomationContextSnapshot(appInForeground = false))
        delay(180L)
        assertTrue(bridge.calls.isEmpty())

        // Reset kill switch -> next transition fires normally.
        policy.resetKillSwitch()
        engine.onContextChanged(AutomationContextSnapshot(appInForeground = true))
        engine.onContextChanged(AutomationContextSnapshot(appInForeground = false))
        delay(200L)
        assertTrue("Rule should execute after kill switch reset", bridge.calls.isNotEmpty())
        scope.cancel()
    }

    @Test
    fun `versioned JSON codec round-trips automation rule gridScope`() {
        val rule = AutomationRule(
            id = "rule_scoped",
            name = "Agni Welcome",
            routineId = "club_night",
            triggerType = AutomationTriggerType.REGION_ENTER,
            matchValue = "Welcome",
            enabled = true,
            debounceMs = 1_000L,
            cooldownMs = 30_000L,
            gridScope = "Agni",
        )
        val encoded = AutomationStorageCodec.encodeRules(listOf(rule))
        val decoded = AutomationStorageCodec.decodeRules(encoded)

        assertNotNull(decoded)
        assertEquals(1, decoded!!.size)
        assertEquals("agni", decoded[0].gridScope)
        assertEquals(rule.sanitized(), decoded[0])
    }

    @Test
    fun `location triggers never fire rules from another grid when region or parcel names match`() = runBlocking {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val routine = clubNightRoutine()

        val agniRegionRule = AutomationRule(
            id = "rule_agni_welcome",
            name = "Agni Welcome",
            routineId = routine.id,
            triggerType = AutomationTriggerType.REGION_ENTER,
            matchValue = "Welcome",
            enabled = true,
            debounceMs = 0L,
            cooldownMs = 10_000L,
            gridScope = "agni",
        )
        val agniParcelRule = AutomationRule(
            id = "rule_agni_parcel",
            name = "Agni Plaza Parcel",
            routineId = routine.id,
            triggerType = AutomationTriggerType.PARCEL_ENTER,
            matchValue = "Main Plaza",
            enabled = true,
            debounceMs = 0L,
            cooldownMs = 10_000L,
            gridScope = "agni",
        )

        val engine = AutomationRuleEngine(
            runner = runner,
            policy = policy,
            scope = scope,
            rulesProvider = { listOf(agniRegionRule, agniParcelRule) },
            routinesProvider = { BuiltInRoutines.ALL + routine },
        )

        // Establish baseline on osgrid and enter a matching region + parcel name on osgrid.
        engine.onContextChanged(
            AutomationContextSnapshot(
                regionName = "Start",
                regionHandle = 1L,
                parcelLocalId = 1,
                parcelName = "Landing",
                gridScope = "osgrid",
            ),
        )
        engine.onContextChanged(
            AutomationContextSnapshot(
                regionName = "Welcome",
                regionHandle = 2L,
                parcelLocalId = 2,
                parcelName = "Main Plaza",
                gridScope = "osgrid",
            ),
        )
        delay(80L)
        assertTrue("Agni rules must never fire on osgrid", bridge.calls.isEmpty())

        // Switch to agni -> baseline only, then transition into Welcome on agni -> fires.
        engine.onContextChanged(
            AutomationContextSnapshot(
                regionName = "Home",
                regionHandle = 10L,
                parcelLocalId = 1,
                parcelName = "Home Parcel",
                gridScope = "agni",
            ),
        )
        engine.onContextChanged(
            AutomationContextSnapshot(
                regionName = "Welcome",
                regionHandle = 11L,
                parcelLocalId = 2,
                parcelName = "Main Plaza",
                gridScope = "agni",
            ),
        )
        delay(80L)
        assertTrue("Agni rule must fire when entering matching region on agni", bridge.calls.isNotEmpty())
        scope.cancel()
    }

    @Test
    fun `switching grids cancels pending debounced triggers from the previous grid`() = runBlocking {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val routine = clubNightRoutine()

        val agniRule = AutomationRule(
            id = "rule_agni_debounced",
            name = "Agni Debounced",
            routineId = routine.id,
            triggerType = AutomationTriggerType.REGION_ENTER,
            matchValue = "Welcome",
            enabled = true,
            debounceMs = 150L,
            cooldownMs = 10_000L,
            gridScope = "agni",
        )

        val engine = AutomationRuleEngine(
            runner = runner,
            policy = policy,
            scope = scope,
            rulesProvider = { listOf(agniRule) },
            routinesProvider = { BuiltInRoutines.ALL + routine },
        )

        engine.onContextChanged(
            AutomationContextSnapshot(regionName = "Home", regionHandle = 1L, gridScope = "agni"),
        )
        engine.onContextChanged(
            AutomationContextSnapshot(regionName = "Welcome", regionHandle = 2L, gridScope = "agni"),
        )
        delay(30L)

        // Switch to osgrid before debounce finishes -> must cancel pending job.
        engine.onContextChanged(
            AutomationContextSnapshot(regionName = "Welcome", regionHandle = 2L, gridScope = "osgrid"),
        )
        delay(200L)
        assertTrue("Pending agni trigger must be cancelled on grid switch", bridge.calls.isEmpty())

        // Also verify explicit onGridSwitched() cancels pending triggers.
        engine.onContextChanged(
            AutomationContextSnapshot(regionName = "Home", regionHandle = 1L, gridScope = "agni"),
        )
        engine.onContextChanged(
            AutomationContextSnapshot(regionName = "Welcome", regionHandle = 2L, gridScope = "agni"),
        )
        delay(30L)
        engine.onGridSwitched()
        delay(200L)
        assertTrue("Pending trigger must be cancelled by onGridSwitched()", bridge.calls.isEmpty())
        scope.cancel()
    }

    @Test
    fun `bluetooth audio connect and disconnect rules fire after debounce and respect device label and cooldown`() = runBlocking {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        var nowMs = 50_000L

        val btConnectRule = AutomationRule(
            id = "rule_bt_connect",
            name = "Headphones Social",
            routineId = BuiltInRoutines.PHOTO_STUDIO.id,
            triggerType = AutomationTriggerType.BLUETOOTH_AUDIO_CONNECTED,
            matchValue = "Pixel Buds",
            enabled = true,
            debounceMs = 60L,
            cooldownMs = 10_000L,
        )
        val btDisconnectRule = AutomationRule(
            id = "rule_bt_disconnect",
            name = "Headphones Off",
            routineId = BuiltInRoutines.STEALTH_AWAY.id,
            triggerType = AutomationTriggerType.BLUETOOTH_AUDIO_DISCONNECTED,
            enabled = true,
            debounceMs = 60L,
            cooldownMs = 10_000L,
        )

        val engine = AutomationRuleEngine(
            runner = runner,
            policy = policy,
            scope = scope,
            rulesProvider = { listOf(btConnectRule, btDisconnectRule) },
            routinesProvider = { BuiltInRoutines.ALL },
            clockMs = { nowMs },
        )

        // Baseline: disconnected.
        engine.onContextChanged(AutomationContextSnapshot(bluetoothAudioConnected = false))

        // Non-matching device label should not trigger btConnectRule.
        engine.onContextChanged(
            AutomationContextSnapshot(
                bluetoothAudioConnected = true,
                bluetoothAudioDeviceLabel = "Car Speaker",
            ),
        )
        delay(100L)
        assertTrue(bridge.calls.isEmpty())

        // Disconnect then connect matching device, then quickly disconnect before debounce -> cancelled.
        engine.onContextChanged(AutomationContextSnapshot(bluetoothAudioConnected = false))
        delay(20L)
        engine.onContextChanged(
            AutomationContextSnapshot(
                bluetoothAudioConnected = true,
                bluetoothAudioDeviceLabel = "Pixel Buds Pro",
            ),
        )
        delay(20L)
        engine.onContextChanged(AutomationContextSnapshot(bluetoothAudioConnected = false))
        delay(100L)
        // btDisconnectRule fires because it stayed disconnected past 60ms, while btConnectRule was cancelled.
        assertEquals(BuiltInRoutines.STEALTH_AWAY.steps.size, bridge.calls.size)
        bridge.calls.clear()

        // Connect matching device and stay connected past debounce -> fires btConnectRule.
        nowMs += 15_000L
        engine.onContextChanged(
            AutomationContextSnapshot(
                bluetoothAudioConnected = true,
                bluetoothAudioDeviceLabel = "Pixel Buds Pro",
            ),
        )
        delay(100L)
        assertTrue("Bluetooth connect rule should fire after debounce", bridge.calls.isNotEmpty())
        val callsAfterFirstConnect = bridge.calls.size

        // Reconnect within cooldown -> suppressed.
        nowMs += 1_000L
        engine.onContextChanged(AutomationContextSnapshot(bluetoothAudioConnected = false))
        delay(20L)
        engine.onContextChanged(
            AutomationContextSnapshot(
                bluetoothAudioConnected = true,
                bluetoothAudioDeviceLabel = "Pixel Buds Pro",
            ),
        )
        delay(100L)
        assertEquals(callsAfterFirstConnect, bridge.calls.size)
        scope.cancel()
    }

    @Test
    fun `wifi and cellular network transport rules fire on transitions with debounce and cooldown`() = runBlocking {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val runner = QuickRoutineRunner(policy = policy, bridge = bridge)
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        var nowMs = 100_000L

        val cellularRule = AutomationRule(
            id = "rule_net_cell",
            name = "Cellular Saver",
            routineId = BuiltInRoutines.BATTERY_SAVER.id,
            triggerType = AutomationTriggerType.NETWORK_CELLULAR,
            enabled = true,
            debounceMs = 60L,
            cooldownMs = 15_000L,
        )
        val wifiRule = AutomationRule(
            id = "rule_net_wifi",
            name = "Wi-Fi High",
            routineId = BuiltInRoutines.PHOTO_STUDIO.id,
            triggerType = AutomationTriggerType.NETWORK_WIFI,
            enabled = true,
            debounceMs = 60L,
            cooldownMs = 15_000L,
        )

        val engine = AutomationRuleEngine(
            runner = runner,
            policy = policy,
            scope = scope,
            rulesProvider = { listOf(cellularRule, wifiRule) },
            routinesProvider = { BuiltInRoutines.ALL },
            clockMs = { nowMs },
        )

        // Baseline on Wi-Fi does not fire.
        engine.onContextChanged(AutomationContextSnapshot(networkTransport = NetworkTransport.WIFI))
        delay(100L)
        assertTrue(bridge.calls.isEmpty())

        // Switch to cellular and stay -> fires cellularRule.
        engine.onContextChanged(AutomationContextSnapshot(networkTransport = NetworkTransport.CELLULAR))
        delay(100L)
        assertTrue("Cellular rule should fire after debounce", bridge.calls.isNotEmpty())
        val afterCellular = bridge.calls.size

        // Switch back to Wi-Fi and stay -> fires wifiRule.
        engine.onContextChanged(AutomationContextSnapshot(networkTransport = NetworkTransport.WIFI))
        delay(100L)
        assertTrue("Wi-Fi rule should fire after debounce", bridge.calls.size > afterCellular)
        scope.cancel()
    }

    @Test
    fun `storage codec round-trips new bluetooth and network trigger types with backward-compatible defaults`() {
        val rules = listOf(
            AutomationRule(
                id = "r_bt_on",
                name = "BT Connected",
                routineId = BuiltInRoutines.PHOTO_STUDIO.id,
                triggerType = AutomationTriggerType.BLUETOOTH_AUDIO_CONNECTED,
                matchValue = "Headset",
            ),
            AutomationRule(
                id = "r_bt_off",
                name = "BT Disconnected",
                routineId = BuiltInRoutines.STEALTH_AWAY.id,
                triggerType = AutomationTriggerType.BLUETOOTH_AUDIO_DISCONNECTED,
            ),
            AutomationRule(
                id = "r_wifi",
                name = "On Wi-Fi",
                routineId = BuiltInRoutines.PHOTO_STUDIO.id,
                triggerType = AutomationTriggerType.NETWORK_WIFI,
            ),
            AutomationRule(
                id = "r_cell",
                name = "On Cellular",
                routineId = BuiltInRoutines.BATTERY_SAVER.id,
                triggerType = AutomationTriggerType.NETWORK_CELLULAR,
            ),
        )

        val encoded = AutomationStorageCodec.encodeRules(rules)
        val decoded = AutomationStorageCodec.decodeRules(encoded)
        assertNotNull(decoded)
        assertEquals(rules.map { it.sanitized() }, decoded)

        // Missing debounceMs/cooldownMs and unknown future triggerType fail closed cleanly.
        val legacyJson = """
            {
              "schemaVersion": 1,
              "rules": [
                {
                  "id": "r_default_timers",
                  "name": "Default Network Timers",
                  "routineId": "battery_saver",
                  "triggerType": "NETWORK_CELLULAR"
                },
                {
                  "id": "r_unknown_future",
                  "name": "Future Trigger",
                  "routineId": "battery_saver",
                  "triggerType": "FUTURE_UNKNOWN_TRIGGER"
                }
              ]
            }
        """.trimIndent()
        val parsed = AutomationStorageCodec.decodeRules(legacyJson)
        assertNotNull(parsed)
        assertEquals(1, parsed!!.size)
        assertEquals(AutomationTriggerType.NETWORK_CELLULAR, parsed[0].triggerType)
        assertEquals(AutomationTriggerType.DEFAULT_NETWORK_DEBOUNCE_MS, parsed[0].debounceMs)
        assertEquals(AutomationTriggerType.DEFAULT_COOLDOWN_MS, parsed[0].cooldownMs)
    }
}
