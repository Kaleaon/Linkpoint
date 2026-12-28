package app.linkpoint.viewer

import app.linkpoint.core.env.PrecipitationKind
import app.linkpoint.core.env.WeatherPreset
import app.linkpoint.core.login.Grid
import app.linkpoint.core.mcp.McpExecutionResult
import app.linkpoint.core.mcp.McpSessionBridge
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.PrimPreset
import app.linkpoint.core.model.TeleportHistoryFilter
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.core.scene.PhotoLookFilter
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.MobileMaterialCompiler
import app.linkpoint.viewer.world.RenderEngineBackend
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.UUID
import kotlin.io.encoding.Base64
import kotlin.math.sqrt

/**
 * Live bridge connecting [app.linkpoint.core.mcp.McpLocalServer] tools & resources to [ViewerHost],
 * [app.linkpoint.core.ViewerSession], full-app UI navigation, session lifecycle, graphics/settings,
 * dynamic weather, cinematic photography, avatar posing, and the live [McpAppTestRunner] QA harness.
 */
class McpSessionBridgeImpl(
    private val host: ViewerHost,
) : McpSessionBridge {

    override suspend fun executeTool(toolName: String, arguments: JsonObject): McpExecutionResult {
        val session = host.session
        return when (toolName) {
            "get_avatar_status" -> McpExecutionResult(text = buildSessionStatusJson())

            "get_nearby_avatars" -> McpExecutionResult(text = buildNearbyAvatarsJson())

            "search_scene_objects" -> searchSceneObjects(arguments)

            "get_recent_chat" -> {
                val limit = (arguments.argInt("limit") ?: 20).coerceIn(1, 50)
                McpExecutionResult(text = buildRecentChatJson(limit))
            }

            "get_inventory_summary" -> inventorySummary(arguments)

            "get_camera_and_weather" -> McpExecutionResult(text = buildWeatherAndLookJson())

            "get_app_state" -> McpExecutionResult(text = buildAppStateJson())

            "get_app_diagnostics" -> McpExecutionResult(
                text = buildAppDiagnosticsJson(
                    includeBreadcrumbs = arguments.argBoolean("includeBreadcrumbs") ?: true,
                    includeMeshScan = arguments.argBoolean("includeMeshScan") ?: false,
                ),
            )

            "list_saved_accounts" -> McpExecutionResult(text = buildSavedAccountsJson())

            // ---- Full App Control & Lifecycle ----
            "navigate_app" -> navigateApp(arguments)

            "manage_session" -> manageSession(arguments)

            "configure_viewer_settings" -> configureViewerSettings(arguments)

            // ---- App Testing & Verification ----
            "capture_viewport_and_scene" -> captureViewportAndScene(arguments)

            "run_app_test_suite" -> {
                val suite = arguments.argTrimmed("suite").ifEmpty { "all" }
                val includeNet = arguments.argBoolean("includeNetworkProbe") ?: false
                val restoreRoute = arguments.argBoolean("restoreOriginalRoute") ?: true
                val report = McpAppTestRunner.run(
                    host = host,
                    suite = suite,
                    includeNetworkProbe = includeNet,
                    restoreOriginalRoute = restoreRoute,
                )
                McpExecutionResult(isError = false, text = report.toJsonObject().toString())
            }

            "assert_app_state" -> assertAppState(arguments)

            // ---- Navigation & Locomotion ----
            "walk_to_position" -> {
                if (session.state.value != ConnectionState.CONNECTED) {
                    return McpExecutionResult(isError = true, text = "Not connected to a region.")
                }
                val x = arguments.argFloat("x")
                    ?: return McpExecutionResult(isError = true, text = "Missing numeric argument 'x'")
                val y = arguments.argFloat("y")
                    ?: return McpExecutionResult(isError = true, text = "Missing numeric argument 'y'")
                val z = arguments.argFloat("z")
                val label = arguments.argString("label")?.take(48)
                val ok = host.startWalkToWaypoint(x, y, z, label)
                if (ok) {
                    McpExecutionResult(text = "Autopilot walking to (${x.toInt()}, ${y.toInt()}${z?.let { ", ${it.toInt()}" } ?: ""}).")
                } else {
                    McpExecutionResult(isError = true, text = "Could not start autopilot.")
                }
            }

            "control_movement" -> controlMovement(arguments)

            "stop_movement" -> {
                host.stopWalkToWaypoint("Stopped by MCP agent")
                if (session.state.value == ConnectionState.CONNECTED) {
                    session.setMovement(0, 0, 0, fly = false, fromAutoPilot = false)
                }
                McpExecutionResult(text = "Avatar movement and autopilot stopped.")
            }

            "teleport_to_slurl" -> {
                if (session.state.value != ConnectionState.CONNECTED) {
                    return McpExecutionResult(isError = true, text = "Not connected to a region.")
                }
                val rawDest = arguments.argTrimmed("destination")
                if (rawDest.isEmpty()) {
                    return McpExecutionResult(isError = true, text = "Missing 'destination' argument.")
                }
                val parsed = SlurlParser.parse(rawDest)
                if (parsed != null) {
                    if (!session.rlva.canTeleportLandmark() && !session.rlva.canTeleportLocation()) {
                        return McpExecutionResult(isError = true, text = "Teleport blocked by active RLVa restriction.")
                    }
                    session.teleport(parsed.region, parsed.x.toFloat(), parsed.y.toFloat(), parsed.z.toFloat())
                    McpExecutionResult(text = "Teleport initiated to ${parsed.region} (${parsed.x}, ${parsed.y}, ${parsed.z}).")
                } else {
                    if (!session.rlva.canTeleportLocation()) {
                        return McpExecutionResult(isError = true, text = "Teleport blocked by active RLVa restriction.")
                    }
                    session.teleport(rawDest)
                    McpExecutionResult(text = "Teleport initiated to region '$rawDest'.")
                }
            }

            "teleport_history_action" -> teleportHistoryAction(arguments)

            "sit_or_stand" -> {
                if (session.state.value != ConnectionState.CONNECTED) {
                    return McpExecutionResult(isError = true, text = "Not connected to a region.")
                }
                val action = arguments.argLower("action")
                when (action) {
                    "stand" -> {
                        val ok = session.standUp()
                        if (ok) {
                            McpExecutionResult(text = "Stand-up requested.")
                        } else {
                            McpExecutionResult(isError = true, text = "Stand-up blocked (check RLVa @unsit lock).")
                        }
                    }

                    "sit" -> {
                        val rawUuid = arguments.argTrimmed("targetUuid")
                        val targetId = runCatching { UUID.fromString(rawUuid) }.getOrNull()
                            ?: return McpExecutionResult(isError = true, text = "Valid 'targetUuid' is required for action='sit'.")
                        val ok = session.sitOn(targetId)
                        if (ok) {
                            McpExecutionResult(text = "Sit requested on object $targetId.")
                        } else {
                            McpExecutionResult(isError = true, text = "Sit blocked (check RLVa @sit lock).")
                        }
                    }

                    else -> McpExecutionResult(isError = true, text = "Argument 'action' must be 'sit' or 'stand'.")
                }
            }

            "set_camera_preset" -> {
                val preset = arguments.argLower("preset")
                val valid = setOf("behind", "shoulder", "front", "left", "right", "overhead", "reset")
                if (preset !in valid) {
                    return McpExecutionResult(isError = true, text = "Unknown preset '$preset'. Use one of: ${valid.joinToString(", ")}")
                }
                host.requestCameraPreset(preset)
                McpExecutionResult(text = "Camera preset '$preset' applied.")
            }

            // ---- Social & Appearance ----
            "send_local_chat" -> {
                if (session.state.value != ConnectionState.CONNECTED) {
                    return McpExecutionResult(isError = true, text = "Not connected to a region.")
                }
                val rawMsg = arguments.argTrimmed("message")
                if (rawMsg.isEmpty()) {
                    return McpExecutionResult(isError = true, text = "Chat 'message' cannot be empty.")
                }
                val message = rawMsg.take(250)
                val channel = arguments.argInt("channel") ?: 0
                val range = arguments.argLowerOrNull("range") ?: "say"
                val chatType = when (range) {
                    "whisper" -> 0
                    "shout" -> 2
                    else -> 1
                }
                if (channel == 0 && !session.rlva.canSendChat(0)) {
                    return McpExecutionResult(isError = true, text = "Local chat is blocked by active RLVa @sendchat restriction.")
                }
                session.sendChat(message, chatType = chatType, channel = channel)
                McpExecutionResult(text = "Sent $range on channel $channel (${message.length} chars).")
            }

            "send_social_message" -> sendSocialMessage(arguments)

            "wear_or_detach_inventory" -> wearOrDetachInventory(arguments)

            "apply_avatar_pose" -> {
                val presetName = arguments.argLower("preset")
                if (presetName == "reset" || presetName == "off" || presetName == "clear") {
                    host.resetAvatarPose()
                    McpExecutionResult(text = "Avatar Poser reset and disabled.")
                } else {
                    val preset = AvatarPoser.BUILT_IN_PRESETS.firstOrNull {
                        it.id.equals(presetName, ignoreCase = true) || it.name.equals(presetName, ignoreCase = true)
                    } ?: return McpExecutionResult(
                        isError = true,
                        text = "Unknown pose preset '$presetName'. Try relaxed, wave, heroic, editorial, or reset.",
                    )
                    host.applyPosePreset(preset)
                    McpExecutionResult(text = "Applied Avatar Poser preset '${preset.name}'.")
                }
            }

            "select_ao_set" -> selectAoSetTool(arguments)

            // ---- Weather & Cinematic Photography ----
            "set_weather" -> {
                val presetKey = arguments.argTrimmed("preset")
                val preset = WeatherPreset.entries.firstOrNull {
                    it.name.equals(presetKey, ignoreCase = true) ||
                        it.label.replace(" ", "_").equals(presetKey, ignoreCase = true)
                } ?: return McpExecutionResult(
                    isError = true,
                    text = "Unknown weather preset '$presetKey'. Try clear, light_rain, thunderstorm, gentle_snow, blizzard, misty_fog, or northern_lights.",
                )
                val intensity = arguments.argFloat("intensity")
                var next = preset.toSettings()
                if (intensity != null) {
                    next = next.copy(intensity = intensity.coerceIn(0f, 1f))
                }
                host.updateWeatherSettings(next)
                McpExecutionResult(text = "Dynamic weather set to '${preset.label}' (intensity ${(next.intensity * 100).toInt()}%).")
            }

            "set_eep_environment" -> setEepEnvironmentTool(arguments)

            "set_cinematic_look" -> {
                var current = host.cinematicLook.value
                arguments.argNonBlank("filter")?.let { filterKey ->
                    val parsed = PhotoLookFilter.entries.firstOrNull {
                        it.name.equals(filterKey, ignoreCase = true) ||
                            it.label.replace(" ", "_").equals(filterKey, ignoreCase = true)
                    } ?: return McpExecutionResult(isError = true, text = "Unknown look filter '$filterKey'.")
                    current = current.copy(lookFilter = parsed)
                }
                arguments.argNonBlank("backdrop")?.let { bdKey ->
                    val parsed = StudioBackdropMode.entries.firstOrNull {
                        it.name.equals(bdKey, ignoreCase = true) ||
                            it.label.replace(" ", "_").equals(bdKey, ignoreCase = true)
                    } ?: return McpExecutionResult(isError = true, text = "Unknown studio backdrop '$bdKey'.")
                    current = current.copy(studioBackdrop = parsed)
                }
                arguments.argBoolean("dofEnabled")?.let { dof ->
                    current = current.copy(dofEnabled = dof)
                }
                arguments.argFloat("focusDistanceMeters")?.let { focus ->
                    current = current.copy(dofFocusDistanceMeters = focus.coerceIn(0.6f, 64f))
                }
                host.updateCinematicLook(current)
                McpExecutionResult(
                    text = "Cinematic look updated: filter=${current.lookFilter.label}, backdrop=${current.studioBackdrop.label}, dof=${current.dofEnabled}.",
                )
            }

            // ---- World Building ----
            "rez_prim" -> {
                if (session.state.value != ConnectionState.CONNECTED) {
                    return McpExecutionResult(isError = true, text = "Not connected to a region.")
                }
                val shape = arguments.argLower("shape")
                val preset = when (shape) {
                    "box", "cube" -> PrimPreset.BOX
                    "sphere", "ball" -> PrimPreset.SPHERE
                    "cylinder" -> PrimPreset.CYLINDER
                    "prism" -> PrimPreset.PRISM
                    "torus" -> PrimPreset.TORUS
                    else -> return McpExecutionResult(isError = true, text = "Unsupported shape '$shape'. Use box, sphere, cylinder, prism, or torus.")
                }
                session.rezPrim(preset)
                McpExecutionResult(text = "Rezzed ${preset.label} 2m ahead of avatar.")
            }

            "rename_object" -> {
                if (session.state.value != ConnectionState.CONNECTED) {
                    return McpExecutionResult(isError = true, text = "Not connected to a region.")
                }
                val localId = arguments.argLong("localId")
                    ?: return McpExecutionResult(isError = true, text = "Missing integer 'localId'.")
                val name = arguments.argTrimmedOrNull("name")?.take(63).orEmpty()
                if (name.isEmpty()) {
                    return McpExecutionResult(isError = true, text = "Missing non-empty 'name'.")
                }
                val desc = arguments.argTrimmedOrNull("description")?.take(127).orEmpty()
                session.renameObject(localId, name, desc)
                McpExecutionResult(text = "Renamed object #$localId to '$name'.")
            }

            else -> McpExecutionResult(isError = true, text = "Unhandled MCP tool: $toolName")
        }
    }

    override suspend fun readResource(uri: String): McpExecutionResult = when (uri) {
        "linkpoint://app/state" -> McpExecutionResult(text = buildAppStateJson())
        "linkpoint://app/diagnostics" -> McpExecutionResult(text = buildAppDiagnosticsJson(includeBreadcrumbs = true, includeMeshScan = false))
        "linkpoint://app/render-stats" -> McpExecutionResult(text = buildRenderStatsJson())
        "linkpoint://session/status" -> McpExecutionResult(text = buildSessionStatusJson())
        "linkpoint://region/current" -> McpExecutionResult(text = buildRegionJson())
        "linkpoint://scene/nearby-avatars" -> McpExecutionResult(text = buildNearbyAvatarsJson())
        "linkpoint://scene/nearby-objects" -> searchSceneObjects(buildJsonObject { put("limit", 25) })
        "linkpoint://chat/recent" -> McpExecutionResult(text = buildRecentChatJson(25))
        "linkpoint://rlva/restrictions" -> McpExecutionResult(text = buildRlvaJson())
        "linkpoint://weather/current" -> McpExecutionResult(text = buildWeatherAndLookJson())
        else -> McpExecutionResult(isError = true, text = "Unknown resource URI: $uri")
    }

    override fun onKillSwitchTriggered() {
        host.stopWalkToWaypoint("Halted by MCP Kill Switch")
        if (host.session.state.value == ConnectionState.CONNECTED) {
            host.session.setMovement(0, 0, 0, fly = false, fromAutoPilot = false)
        }
    }

    // ---- Full App Control Implementations ------------------------------------------------------

    private fun navigateApp(arguments: JsonObject): McpExecutionResult {
        val rawTab = arguments.argUpperOrNull("tab")
        val rawMore = arguments.argUpperOrNull("moreScreen")
        val rawTool = arguments.argUpperOrNull("worldTool")
        val zenMode = arguments.argBoolean("zenMode")
        val rawOverlay = arguments.argUpperOrNull("startupOverlay")

        val validTabs = setOf("CHAT", "PEOPLE", "RADAR", "MAP", "WORLD", "MORE")
        if (rawTab != null && rawTab !in validTabs) {
            return McpExecutionResult(isError = true, text = "Unknown tab '$rawTab'. Use one of: ${validTabs.joinToString(", ")}")
        }
        val validOverlays = setOf("NONE", "SETTINGS", "CONTROLS", "DEVELOPER_SETTINGS", "DIAGNOSTICS", "MCP_AGENT")
        if (rawOverlay != null && rawOverlay !in validOverlays) {
            return McpExecutionResult(isError = true, text = "Unknown startupOverlay '$rawOverlay'. Use one of: ${validOverlays.joinToString(", ")}")
        }

        val clearMore = rawMore == "NONE"
        val effectiveTab = if (!rawMore.isNullOrBlank() && rawTab == null) "MORE" else rawTab
        val effectiveMore = if (clearMore) null else rawMore
        host.requestAppNavigation(
            tab = effectiveTab,
            moreScreen = effectiveMore,
            clearMoreScreen = clearMore,
            worldTool = rawTool,
            zenMode = zenMode,
            startupOverlay = rawOverlay,
        )
        return McpExecutionResult(
            text = buildJsonObject {
                put("navigated", true)
                put("connectionState", host.session.state.value.name)
                put("activeTab", host.activeAppTab.value)
                put("activeMoreScreen", host.activeMoreSubscreen.value ?: "NONE")
                put("activeWorldTool", host.activeWorldToolName.value)
                put("zenMode", host.zenModeActive.value)
                put("startupOverlay", host.activeStartupOverlay.value)
            }.toString(),
        )
    }

    private suspend fun manageSession(arguments: JsonObject): McpExecutionResult {
        val action = arguments.argLower("action")
        val gridKeyArg = arguments.argTrimmedOrNull("gridKey")
        val residentNameArg = arguments.argTrimmedOrNull("residentName")
        val passwordArg = arguments.argString("password").orEmpty()
        val startLocationArg = arguments.argTrimmedOrNull("startLocation")
        val shareableArg = arguments.argBoolean("shareable") ?: false

        return when (action) {
            "start_local_grid" -> {
                host.startLocalGrid(shareable = shareableArg)
                repeat(15) {
                    val st = LocalGridRuntime.status.value
                    if (st is LocalGridStatus.Hosting || st is LocalGridStatus.Failed) return@repeat
                    delay(100L)
                }
                when (val st = LocalGridRuntime.status.value) {
                    is LocalGridStatus.Hosting -> McpExecutionResult(
                        text = buildJsonObject {
                            put("status", "Hosting")
                            put("loginUrl", st.loginUrl)
                            put("shareable", st.shareable)
                        }.toString(),
                    )

                    is LocalGridStatus.Failed -> McpExecutionResult(isError = true, text = "Local grid failed: ${st.message}")

                    else -> McpExecutionResult(text = "{\"status\":\"Starting\",\"shareable\":$shareableArg}")
                }
            }

            "stop_local_grid" -> {
                host.stopLocalGrid()
                McpExecutionResult(text = "Local region server stopped.")
            }

            "logout" -> {
                if (host.session.state.value == ConnectionState.DISCONNECTED) {
                    McpExecutionResult(text = "Already disconnected.")
                } else {
                    host.logout()
                    McpExecutionResult(text = "Logout initiated.")
                }
            }

            "switch_alt" -> {
                val accounts = host.savedAccounts.value
                val match = accounts.firstOrNull { acc ->
                    (residentNameArg == null || acc.residentName.equals(residentNameArg, ignoreCase = true)) &&
                        (gridKeyArg == null || acc.gridKey.equals(gridKeyArg, ignoreCase = true))
                } ?: return McpExecutionResult(isError = true, text = "No matching saved account profile found.")
                if (!host.prefs.tosAccepted(match.gridKey)) {
                    return McpExecutionResult(isError = true, text = "Terms of Service not yet accepted for grid '${match.gridKey}'.")
                }
                host.switchToSavedAccount(match)
                McpExecutionResult(text = "Switching session to saved account '${match.residentName}' on '${match.gridLabel}'.")
            }

            "login_saved" -> {
                if (host.session.state.value != ConnectionState.DISCONNECTED) {
                    return McpExecutionResult(isError = true, text = "Already connected or connecting; logout first or use switch_alt.")
                }
                val accounts = host.savedAccounts.value
                val match = accounts.firstOrNull { acc ->
                    (residentNameArg == null || acc.residentName.equals(residentNameArg, ignoreCase = true)) &&
                        (gridKeyArg == null || acc.gridKey.equals(gridKeyArg, ignoreCase = true))
                } ?: return McpExecutionResult(isError = true, text = "No saved account found matching criteria.")
                val storedPwd = host.prefs.savedPassword(match.gridKey, match.residentName)
                if (storedPwd.isEmpty()) {
                    return McpExecutionResult(isError = true, text = "No encrypted Keystore password saved for '${match.residentName}'.")
                }
                val targetGrid = Grid.byKey(match.gridKey, host.customGrids.value)
                if (!host.prefs.tosAccepted(targetGrid.key)) {
                    return McpExecutionResult(isError = true, text = "Terms of Service must be accepted on LoginScreen for '${targetGrid.label}'.")
                }
                host.login(
                    grid = targetGrid,
                    name = match.residentName,
                    password = storedPwd,
                    remember = true,
                    start = startLocationArg ?: match.startLocation,
                    mfaToken = "",
                    savePassword = true,
                    tosAccepted = true,
                )
                McpExecutionResult(text = "Login initiated with saved credentials for '${match.residentName}' on '${targetGrid.label}'.")
            }

            "login_credentials" -> {
                if (host.session.state.value != ConnectionState.DISCONNECTED) {
                    return McpExecutionResult(isError = true, text = "Already connected or connecting; logout first or use switch_alt.")
                }
                val resolvedName = residentNameArg?.takeIf { it.isNotBlank() }
                    ?: return McpExecutionResult(isError = true, text = "Missing 'residentName'.")
                if (passwordArg.isEmpty()) {
                    return McpExecutionResult(isError = true, text = "Missing 'password'.")
                }
                val targetGrid = Grid.byKey(gridKeyArg ?: host.prefs.gridKey, host.customGrids.value)
                if (!host.prefs.tosAccepted(targetGrid.key)) {
                    return McpExecutionResult(isError = true, text = "Terms of Service must be accepted on LoginScreen for '${targetGrid.label}'.")
                }
                host.login(
                    grid = targetGrid,
                    name = resolvedName,
                    password = passwordArg,
                    remember = true,
                    start = startLocationArg ?: host.prefs.startLocation,
                    mfaToken = "",
                    savePassword = false,
                    tosAccepted = true,
                )
                McpExecutionResult(text = "Login initiated for '$resolvedName' on '${targetGrid.label}'.")
            }

            else -> McpExecutionResult(
                isError = true,
                text = "Unsupported manage_session action '$action'. Use login_saved, login_credentials, switch_alt, logout, start_local_grid, or stop_local_grid.",
            )
        }
    }

    private fun configureViewerSettings(arguments: JsonObject): McpExecutionResult {
        val applied = ArrayList<String>()

        arguments.argNonBlank("renderBackend")?.let { raw ->
            val backend = when (raw.lowercase()) {
                "filament", "pbr" -> RenderEngineBackend.FILAMENT

                "gles", "opengl_es", "opengles", "lumiya" -> RenderEngineBackend.OPENGL_ES

                else -> RenderEngineBackend.entries.firstOrNull {
                    it.key.equals(raw, true) || it.name.equals(raw, true)
                } ?: return McpExecutionResult(isError = true, text = "Unknown renderBackend '$raw'. Use 'filament' or 'opengl_es'.")
            }
            host.setRenderEngineBackend(backend)
            applied += "renderBackend=${backend.shortLabel}"
        }

        arguments.argNonBlank("graphicsPreset")?.let { raw ->
            val preset = GraphicsPreset.entries.firstOrNull {
                it.key.equals(raw, true) || it.name.equals(raw, true) || it.label.equals(raw, true)
            } ?: return McpExecutionResult(isError = true, text = "Unknown graphicsPreset '$raw'. Use low, medium, high, ultra, or recommended.")
            host.applyGraphicsPreset(preset)
            applied += "graphicsPreset=${preset.label}"
        }

        arguments.argBoolean("showRenderStats")?.let { v ->
            host.setShowRenderStats(v)
            applied += "showRenderStats=$v"
        }
        arguments.argBoolean("developerMode")?.let { v ->
            host.setDeveloperModeEnabled(v)
            applied += "developerMode=$v"
        }
        arguments.argBoolean("performanceMonitor")?.let { v ->
            host.setPerformanceMonitorEnabled(v)
            applied += "performanceMonitor=$v"
        }
        arguments.argFloat("drawDistanceMeters")?.let { meters ->
            val clamped = meters.coerceIn(32f, 512f)
            host.setDrawDistanceMeters(clamped)
            applied += "drawDistanceMeters=${clamped.toInt()}"
        }
        arguments.argNonBlank("palette")?.let { key ->
            host.setPalette(key)
            applied += "palette=${host.palette.value}"
        }
        arguments.argNonBlank("layout")?.let { key ->
            host.setLayout(key)
            applied += "layout=${host.layout.value}"
        }
        arguments.argBoolean("rlvaEnabled")?.let { v ->
            host.setRlvaEnabled(v)
            applied += "rlvaEnabled=$v"
        }
        arguments.argBoolean("miniMapVisible")?.let { v ->
            host.setMiniMapVisible(v)
            applied += "miniMapVisible=$v"
        }
        arguments.argBoolean("aoEnabled")?.let { v ->
            host.setAoEnabled(v)
            applied += "aoEnabled=$v"
        }
        arguments.argFloat("localHoverHeight")?.let { z ->
            host.setLocalHoverHeight(z, syncImmediately = true)
            applied += "localHoverHeight=${host.localHoverHeight.value}"
        }
        arguments.argBoolean("privacyShieldEnabled")?.let { v ->
            host.setPrivacyShieldManualEnabled(v)
            applied += "privacyShieldEnabled=$v"
        }

        if (applied.isEmpty()) {
            return McpExecutionResult(isError = true, text = "No recognized setting fields were supplied.")
        }
        return McpExecutionResult(text = "Updated settings: ${applied.joinToString(", ")}")
    }

    private suspend fun captureViewportAndScene(arguments: JsonObject): McpExecutionResult {
        val includeScene = arguments.argBoolean("includeScene") ?: true
        val includeSnapshot = arguments.argBoolean("includeSnapshot") ?: true
        val resolveMissingNames = arguments.argBoolean("resolveMissingNames") ?: false

        val bundle = host.captureFullSceneForBugReport(
            includeScene = includeScene,
            includeSnapshot = includeSnapshot,
            resolveMissingNames = resolveMissingNames,
        )
        val snap = bundle.snapshot
        val b64 = if (includeSnapshot && snap != null && snap.jpegBytes.isNotEmpty()) {
            Base64.Default.encode(snap.jpegBytes)
        } else {
            null
        }
        val payload = buildJsonObject {
            put("sceneObjectCount", bundle.sceneObjectCount)
            put("sceneDrawnCount", bundle.sceneDrawnCount)
            put("hasViewportImage", b64 != null)
            put("imageWidthPx", snap?.width ?: 0)
            put("imageHeightPx", snap?.height ?: 0)
            put("activeBackend", host.renderBackendStatus.value.activeBackend.shortLabel)
            if (includeScene) {
                put("sceneMarkdown", bundle.sceneReportMarkdown.take(16_000))
            }
        }.toString()

        return McpExecutionResult(
            text = payload,
            imageBase64 = b64,
            imageMimeType = if (b64 != null) snap?.mimeType ?: "image/jpeg" else null,
        )
    }

    private fun assertAppState(arguments: JsonObject): McpExecutionResult {
        val failures = ArrayList<String>()
        val actualConn = host.session.state.value.name
        val actualTab = host.activeAppTab.value
        val actualMore = host.activeMoreSubscreen.value ?: "NONE"
        val actualRegion = host.session.region.value?.name ?: "—"
        val actualBackend = host.renderBackendStatus.value.activeBackend.shortLabel

        arguments.argNonBlank("expectedConnectionState")?.let { exp ->
            if (!actualConn.equals(exp, ignoreCase = true)) {
                failures += "Expected connectionState=$exp but was $actualConn"
            }
        }
        arguments.argNonBlank("expectedTab")?.let { exp ->
            if (!actualTab.equals(exp, ignoreCase = true)) {
                failures += "Expected activeTab=$exp but was $actualTab"
            }
        }
        arguments.argNonBlank("expectedMoreScreen")?.let { exp ->
            if (!actualMore.equals(exp, ignoreCase = true)) {
                failures += "Expected activeMoreScreen=$exp but was $actualMore"
            }
        }
        arguments.argNonBlank("expectedRegionContains")?.let { exp ->
            if (!actualRegion.contains(exp, ignoreCase = true)) {
                failures += "Expected regionName containing '$exp' but was '$actualRegion'"
            }
        }
        arguments.argNonBlank("expectedRenderBackend")?.let { exp ->
            val backendObj = host.renderBackendStatus.value.activeBackend
            val matches = backendObj.key.equals(exp, true) ||
                backendObj.shortLabel.equals(exp, true) ||
                backendObj.name.equals(exp, true)
            if (!matches) {
                failures += "Expected renderBackend=$exp but was $actualBackend"
            }
        }
        if (arguments.argBoolean("requireZeroShaderErrors") == true) {
            val failedShaders = MobileMaterialCompiler.records.value.filter { !it.error.isNullOrBlank() }
            if (failedShaders.isNotEmpty()) {
                failures += "Found ${failedShaders.size} failed shader(s): ${failedShaders.joinToString { it.name }}"
            }
        }
        if (arguments.argBoolean("requireNoActiveRecoveryError") == true) {
            host.errorRecoveryManager.activeError.value?.let { err ->
                failures += "Active recovery error [${err.code}]: ${err.message}"
            }
        }

        val passed = failures.isEmpty()
        val body = buildJsonObject {
            put("passed", passed)
            put(
                "actual",
                buildJsonObject {
                    put("connectionState", actualConn)
                    put("activeTab", actualTab)
                    put("activeMoreScreen", actualMore)
                    put("regionName", actualRegion)
                    put("renderBackend", actualBackend)
                },
            )
            put("failures", buildJsonArray { failures.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
        }.toString()
        return McpExecutionResult(isError = !passed, text = body)
    }

    private suspend fun controlMovement(arguments: JsonObject): McpExecutionResult = applyMcpMovement(
        session = host.session,
        arguments = arguments,
        onSetHoverHeight = { h -> host.setLocalHoverHeight(h, syncImmediately = true) },
        onStopWalkToWaypoint = { reason -> host.stopWalkToWaypoint(reason) },
    )

    companion object {
        internal suspend fun applyMcpMovement(
            session: app.linkpoint.core.ViewerSession,
            arguments: JsonObject,
            onSetHoverHeight: (Float) -> Unit = {},
            onStopWalkToWaypoint: (String) -> Unit = {},
        ): McpExecutionResult {
            if (session.state.value != ConnectionState.CONNECTED) {
                return McpExecutionResult(isError = true, text = "Not connected to a region.")
            }
            arguments.argFloat("hoverHeightMeters")?.let(onSetHoverHeight)
            val action = arguments.argLower("action")
            val flyRequested = arguments.argBoolean("fly") ?: session.isFlying.value
            val durationMs = arguments.argLong("durationMs")?.coerceIn(50L, 3000L)

            var forward = 0
            var strafe = 0
            var up = 0
            var turn = 0
            var fly = flyRequested

            when (action) {
                "forward" -> forward = 1

                "back", "backward" -> forward = -1

                "left", "strafe_left" -> strafe = 1

                "right", "strafe_right" -> strafe = -1

                "up", "ascend" -> {
                    up = 1
                    fly = true
                }

                "down", "descend" -> up = -1

                "turn_left" -> turn = 1

                "turn_right" -> turn = -1

                "fly_on" -> {
                    if (!session.rlva.canFly()) {
                        return McpExecutionResult(isError = true, text = "Flying is restricted by active RLVa @fly lock.")
                    }
                    session.setFlying(true)
                    return McpExecutionResult(text = "Applied locomotion 'fly_on' (fly=true).")
                }

                "fly_off" -> {
                    session.setFlying(false)
                    return McpExecutionResult(text = "Applied locomotion 'fly_off' (fly=false).")
                }

                "stop" -> {
                    onStopWalkToWaypoint("Stopped by MCP agent")
                    session.setMovement(0, 0, 0, fly = false, fromAutoPilot = false)
                    return McpExecutionResult(text = "Movement stopped.")
                }

                else -> return McpExecutionResult(
                    isError = true,
                    text = "Unsupported action '$action'. Use forward, back, left, right, up, down, turn_left, turn_right, fly_on, fly_off, or stop.",
                )
            }

            if (fly && !session.rlva.canFly()) {
                return McpExecutionResult(isError = true, text = "Flying is restricted by active RLVa @fly lock.")
            }

            session.setMovement(forward = forward, strafe = strafe, up = up, fly = fly, turn = turn, fromAutoPilot = false)
            if (durationMs != null && (forward != 0 || strafe != 0 || up != 0 || turn != 0)) {
                delay(durationMs)
                session.setMovement(0, 0, 0, fly = fly, turn = 0, fromAutoPilot = false)
                return McpExecutionResult(text = "Executed movement '$action' for ${durationMs}ms (fly=$fly).")
            }
            return McpExecutionResult(text = "Applied locomotion '$action' (fly=$fly).")
        }

        internal fun isTrashFolderOrDescendant(
            inv: InventoryState,
            folderId: UUID,
        ): Boolean {
            val trashId = inv.trashFolderId()
            return inv.folders[folderId]?.typeDefault == 14 ||
                folderId == trashId ||
                inv.isFolderInTrash(folderId) ||
                (trashId != null && inv.isInSubtree(folderId, trashId))
        }

        internal fun isCurrentOutfitFolderOrDescendant(
            inv: InventoryState,
            folderId: UUID,
        ): Boolean {
            val cofId = inv.currentOutfitFolderId()
            return folderId == cofId || inv.isCurrentOutfitFolder(folderId)
        }

        internal fun resolveOutfitFolderByQuery(
            inv: InventoryState,
            myOutfitsId: UUID?,
            query: String,
        ): InventoryFolder? {
            val trimmed = query.trim()
            if (myOutfitsId == null || trimmed.isEmpty()) return null
            val candidates = inv.folders.values.filter { folder ->
                folder.id != myOutfitsId &&
                    inv.isInSubtree(folder.id, myOutfitsId) &&
                    !isTrashFolderOrDescendant(inv, folder.id) &&
                    !isCurrentOutfitFolderOrDescendant(inv, folder.id) &&
                    !inv.isLibraryFolder(folder.id) &&
                    folder.name.contains(trimmed, ignoreCase = true)
            }
            if (candidates.isEmpty()) return null
            return candidates.minWith(
                compareBy<InventoryFolder>(
                    { if (it.name.trim().equals(trimmed, ignoreCase = true)) 0 else 1 },
                    { it.name.lowercase(Locale.ROOT) },
                    { it.name },
                    { it.id.toString() },
                ),
            )
        }

        internal fun resolvePersonalItemByQuery(
            inv: InventoryState,
            query: String,
            preferredWornItemIds: Set<UUID> = emptySet(),
        ): InventoryItem? {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return null
            val candidates = ArrayList<InventoryItem>()
            for ((folderId, folderItems) in inv.items) {
                if (inv.isLibraryFolder(folderId)) continue
                if (isTrashFolderOrDescendant(inv, folderId)) continue
                if (isCurrentOutfitFolderOrDescendant(inv, folderId)) continue
                for (item in folderItems) {
                    if (inv.isLibraryItem(item)) continue
                    if (inv.isItemOrTargetInTrash(item)) continue
                    if (inv.isItemInCurrentOutfit(item)) continue
                    if (item.name.contains(trimmed, ignoreCase = true)) {
                        candidates.add(item)
                    }
                }
            }
            if (candidates.isEmpty()) return null
            return candidates.minWith(
                compareBy<InventoryItem>(
                    { item ->
                        if (preferredWornItemIds.isEmpty()) {
                            0
                        } else {
                            val targetId = inv.linkTargetId(item)
                            if (item.id in preferredWornItemIds || targetId in preferredWornItemIds) 0 else 1
                        }
                    },
                    { if (it.name.trim().equals(trimmed, ignoreCase = true)) 0 else 1 },
                    { it.name.lowercase(Locale.ROOT) },
                    { it.name },
                    { it.id.toString() },
                ),
            )
        }

        internal suspend fun executeWearOrDetachInventory(
            arguments: JsonObject,
            isConnected: () -> Boolean,
            inventory: () -> InventoryState,
            myOutfitsFolderId: () -> UUID?,
            wornItemIds: () -> Set<UUID>,
            fetchFolder: suspend (UUID) -> Unit,
            wearOutfitFolder: suspend (UUID, Boolean) -> OutfitActionResult,
            attachItem: (InventoryItem) -> OutfitActionResult,
            takeOffOrDetachItem: (InventoryItem) -> OutfitActionResult,
            resolveAttachmentPointName: (UUID) -> String?,
            detachItemById: (UUID, String) -> OutfitActionResult,
        ): McpExecutionResult {
            if (!isConnected()) {
                return McpExecutionResult(isError = true, text = "Not connected to a region.")
            }
            val action = arguments.argLower("action")
            val itemUuid = arguments.argTrimmedOrNull("itemUuid")?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            val folderUuid = arguments.argTrimmedOrNull("folderUuid")?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            val query = arguments.argTrimmed("query")
            val replaceOutfit = arguments.argBoolean("replaceOutfit") ?: true

            return when (action) {
                "wear_item" -> {
                    val inv = inventory()
                    val item = itemUuid?.let { inv.findItem(it) }
                        ?: resolvePersonalItemByQuery(inv, query)
                        ?: return McpExecutionResult(isError = true, text = "Matching inventory item not found.")
                    val result = attachItem(item)
                    if (result.isSuccess) {
                        McpExecutionResult(text = "Applied '${item.name}' to avatar.")
                    } else {
                        McpExecutionResult(isError = true, text = result.toUserMessage())
                    }
                }

                "detach_item" -> {
                    val inv = inventory()
                    val item = itemUuid?.let { inv.findItem(it) }
                        ?: resolvePersonalItemByQuery(inv, query, preferredWornItemIds = wornItemIds())
                    val result = if (item != null) {
                        takeOffOrDetachItem(item)
                    } else if (itemUuid != null) {
                        val pointName = resolveAttachmentPointName(itemUuid).orEmpty()
                        detachItemById(itemUuid, pointName)
                    } else {
                        return McpExecutionResult(isError = true, text = "Matching inventory item not found.")
                    }
                    if (result.isSuccess) {
                        McpExecutionResult(text = "Removed/detached '${item?.name ?: itemUuid}'.")
                    } else {
                        McpExecutionResult(isError = true, text = result.toUserMessage())
                    }
                }

                "wear_outfit" -> {
                    var inv = inventory()
                    if (folderUuid != null) {
                        if (isCurrentOutfitFolderOrDescendant(inv, folderUuid)) {
                            return McpExecutionResult(isError = true, text = "Current Outfit cannot be worn as an outfit folder.")
                        }
                        if (isTrashFolderOrDescendant(inv, folderUuid)) {
                            return McpExecutionResult(isError = true, text = "Restore this folder from Trash before wearing it as an outfit.")
                        }
                        if (inv.folders[folderUuid] == null) {
                            val myOutfitsId = myOutfitsFolderId()
                            if (myOutfitsId != null && myOutfitsId !in inv.loaded) {
                                try {
                                    fetchFolder(myOutfitsId)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    // Best-effort prefetch of My Outfits; fall back to wearOutfitFolderResult(folderUuid).
                                }
                                inv = inventory()
                                if (isCurrentOutfitFolderOrDescendant(inv, folderUuid)) {
                                    return McpExecutionResult(isError = true, text = "Current Outfit cannot be worn as an outfit folder.")
                                }
                                if (isTrashFolderOrDescendant(inv, folderUuid)) {
                                    return McpExecutionResult(isError = true, text = "Restore this folder from Trash before wearing it as an outfit.")
                                }
                            }
                        }
                        val folderLabel = inv.folders[folderUuid]?.name?.takeIf { it.isNotBlank() }
                            ?: query.takeIf { it.isNotBlank() }
                            ?: folderUuid.toString()
                        val result = try {
                            wearOutfitFolder(folderUuid, replaceOutfit)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            return McpExecutionResult(
                                isError = true,
                                text = e.message?.takeIf { it.isNotBlank() } ?: "Could not wear outfit '$folderLabel'.",
                            )
                        }
                        return if (result.isSuccess) {
                            McpExecutionResult(text = "Wearing outfit folder '$folderLabel' (replace=$replaceOutfit).")
                        } else {
                            McpExecutionResult(isError = true, text = result.toUserMessage())
                        }
                    }

                    if (query.isEmpty()) {
                        return McpExecutionResult(isError = true, text = "Matching outfit folder not found.")
                    }

                    var fetchErrorMessage: String? = null
                    val myOutfitsIdBefore = myOutfitsFolderId()
                    if (myOutfitsIdBefore != null && myOutfitsIdBefore !in inv.loaded) {
                        try {
                            fetchFolder(myOutfitsIdBefore)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            fetchErrorMessage = e.message?.takeIf { it.isNotBlank() } ?: "Could not load My Outfits folder."
                        }
                        inv = inventory()
                    }

                    val folder = resolveOutfitFolderByQuery(inv, myOutfitsFolderId(), query)
                        ?: return McpExecutionResult(isError = true, text = fetchErrorMessage ?: "Matching outfit folder not found.")
                    val result = try {
                        wearOutfitFolder(folder.id, replaceOutfit)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        return McpExecutionResult(
                            isError = true,
                            text = e.message?.takeIf { it.isNotBlank() } ?: "Could not wear outfit '${folder.name}'.",
                        )
                    }
                    if (result.isSuccess) {
                        McpExecutionResult(text = "Wearing outfit folder '${folder.name}' (replace=$replaceOutfit).")
                    } else {
                        McpExecutionResult(isError = true, text = result.toUserMessage())
                    }
                }

                else -> McpExecutionResult(isError = true, text = "Unsupported action '$action'. Use wear_item, detach_item, or wear_outfit.")
            }
        }
    }

    private fun teleportHistoryAction(arguments: JsonObject): McpExecutionResult {
        val session = host.session
        val action = arguments.argLower("action")
        val recent = host.recentTeleportLocations.value

        return when (action) {
            "list" -> {
                val query = arguments.argString("query").orEmpty()
                val filtered = TeleportHistoryFilter.filter(recent, query)
                McpExecutionResult(
                    text = buildJsonObject {
                        put("count", filtered.size)
                        put(
                            "entries",
                            buildJsonArray {
                                filtered.forEachIndexed { idx, entry ->
                                    add(
                                        buildJsonObject {
                                            put("index", idx)
                                            put("regionName", entry.regionName)
                                            put("x", entry.x.toInt())
                                            put("y", entry.y.toInt())
                                            put("z", entry.z.toInt())
                                            put("timestampMs", entry.timestampMs)
                                        },
                                    )
                                }
                            },
                        )
                    }.toString(),
                )
            }

            "back" -> {
                if (session.state.value != ConnectionState.CONNECTED) {
                    return McpExecutionResult(isError = true, text = "Not connected to a region.")
                }
                if (!session.rlva.canTeleportLocation()) {
                    return McpExecutionResult(isError = true, text = "Teleport blocked by active RLVa restriction.")
                }
                if (session.teleportBack()) {
                    McpExecutionResult(text = "Teleport Back initiated.")
                } else {
                    McpExecutionResult(isError = true, text = "No earlier teleport history location available.")
                }
            }

            "forward" -> {
                if (session.state.value != ConnectionState.CONNECTED) {
                    return McpExecutionResult(isError = true, text = "Not connected to a region.")
                }
                if (!session.rlva.canTeleportLocation()) {
                    return McpExecutionResult(isError = true, text = "Teleport blocked by active RLVa restriction.")
                }
                if (session.teleportForward()) {
                    McpExecutionResult(text = "Teleport Forward initiated.")
                } else {
                    McpExecutionResult(isError = true, text = "No forward teleport history location available.")
                }
            }

            "home" -> {
                if (session.state.value != ConnectionState.CONNECTED) {
                    return McpExecutionResult(isError = true, text = "Not connected to a region.")
                }
                if (!session.rlva.canTeleportLandmark() && !session.rlva.canTeleportLocation()) {
                    return McpExecutionResult(isError = true, text = "Teleport Home blocked by active RLVa restriction.")
                }
                session.teleportHome()
                McpExecutionResult(text = "Teleport Home initiated.")
            }

            "teleport_recent" -> {
                if (session.state.value != ConnectionState.CONNECTED) {
                    return McpExecutionResult(isError = true, text = "Not connected to a region.")
                }
                if (!session.rlva.canTeleportLocation()) {
                    return McpExecutionResult(isError = true, text = "Teleport blocked by active RLVa restriction.")
                }
                val idx = arguments.argInt("index")
                val regionQuery = arguments.argTrimmedOrNull("regionName")
                    ?: arguments.argTrimmedOrNull("query")
                val target = when {
                    idx != null -> recent.getOrNull(idx)
                    !regionQuery.isNullOrBlank() -> TeleportHistoryFilter.filter(recent, regionQuery).firstOrNull()
                    else -> recent.firstOrNull()
                } ?: return McpExecutionResult(isError = true, text = "No matching recent teleport history entry found.")
                host.teleportToHistoryLocation(target)
                McpExecutionResult(text = "Teleporting to recent location ${target.displayLabel}.")
            }

            else -> McpExecutionResult(
                isError = true,
                text = "Unsupported teleport_history_action '$action'. Use list, back, forward, home, or teleport_recent.",
            )
        }
    }

    private fun sendSocialMessage(arguments: JsonObject): McpExecutionResult {
        val session = host.session
        val mode = arguments.argLower("mode")
        return when (mode) {
            "presence" -> {
                val pRaw = arguments.argTrimmed("presence")
                val status = PresenceStatus.entries.firstOrNull {
                    it.name.equals(pRaw, true) || it.label.equals(pRaw, true)
                } ?: return McpExecutionResult(isError = true, text = "Unknown presence '$pRaw'. Use online, away, or busy.")
                host.setPresenceStatus(status)
                McpExecutionResult(text = "Presence status updated to '${status.label}'.")
            }

            "im" -> {
                if (session.state.value != ConnectionState.CONNECTED) {
                    return McpExecutionResult(isError = true, text = "Not connected to a region.")
                }
                val msg = arguments.argTrimmedOrNull("message")?.take(1024).orEmpty()
                if (msg.isEmpty()) {
                    return McpExecutionResult(isError = true, text = "Message cannot be empty.")
                }
                val rawUuid = arguments.argTrimmedOrNull("targetUuid")
                val recipientName = arguments.argTrimmedOrNull("recipientName")
                val targetId = rawUuid?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                    ?: recipientName?.let { q ->
                        session.friends.value.firstOrNull { it.name?.contains(q, ignoreCase = true) == true }?.id
                            ?: session.nearby.value.firstOrNull { it.name?.contains(q, ignoreCase = true) == true }?.id
                    }
                    ?: return McpExecutionResult(isError = true, text = "Could not resolve resident targetUuid or recipientName.")
                if (!session.rlva.canSendIm(targetId)) {
                    return McpExecutionResult(isError = true, text = "Instant messaging is restricted by active RLVa @sendim lock.")
                }
                session.sendInstantMessage(targetId, msg)
                McpExecutionResult(text = "Sent IM to $targetId (${msg.length} chars).")
            }

            "group_chat" -> {
                if (session.state.value != ConnectionState.CONNECTED) {
                    return McpExecutionResult(isError = true, text = "Not connected to a region.")
                }
                val msg = arguments.argTrimmedOrNull("message")?.take(1024).orEmpty()
                if (msg.isEmpty()) {
                    return McpExecutionResult(isError = true, text = "Message cannot be empty.")
                }
                val rawUuid = arguments.argTrimmedOrNull("targetUuid")
                val groupName = arguments.argTrimmedOrNull("recipientName")
                val groupId = rawUuid?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                    ?: groupName?.let { q ->
                        session.groups.value.firstOrNull { it.name.contains(q, ignoreCase = true) }?.id
                    }
                    ?: return McpExecutionResult(isError = true, text = "Could not resolve group targetUuid or group name.")
                if (!session.rlva.canSendIm(groupId)) {
                    return McpExecutionResult(isError = true, text = "Group chat is restricted by active RLVa @sendim lock.")
                }
                session.sendGroupChat(groupId, msg)
                McpExecutionResult(text = "Sent group chat to $groupId (${msg.length} chars).")
            }

            else -> McpExecutionResult(isError = true, text = "Unsupported social mode '$mode'. Use im, group_chat, or presence.")
        }
    }

    private suspend fun wearOrDetachInventory(arguments: JsonObject): McpExecutionResult {
        val session = host.session
        return executeWearOrDetachInventory(
            arguments = arguments,
            isConnected = { session.state.value == ConnectionState.CONNECTED },
            inventory = { session.inventory.value },
            myOutfitsFolderId = { session.myOutfitsFolderId() },
            wornItemIds = {
                val ids = HashSet<UUID>(session.wornAttachmentIds.value)
                for (wearables in session.wornWearables.value.values) {
                    for (wearable in wearables) {
                        val _ = ids.add(wearable.itemId)
                    }
                }
                ids
            },
            fetchFolder = { folderId -> session.fetchInventoryFolder(folderId) },
            wearOutfitFolder = { folderId, replace -> session.wearOutfitFolderResult(folderId, replace = replace) },
            attachItem = { item -> session.attachInventoryItemResult(item) },
            takeOffOrDetachItem = { item -> session.takeOffOrDetachItemResult(item) },
            resolveAttachmentPointName = { itemId -> session.resolveAttachmentPointName(itemId) },
            detachItemById = { itemId, pointName -> session.detachInventoryItemResult(itemId, pointName) },
        )
    }

    private fun selectAoSetTool(arguments: JsonObject): McpExecutionResult {
        val setIdArg = arguments.argTrimmed("setId")
        val setNameArg = arguments.argTrimmed("setName")
        val enabledArg = arguments.argBoolean("enabled")

        val profile = host.aoProfile.value
        val matchedSet = when {
            setIdArg.isNotEmpty() -> profile.sets.firstOrNull { it.id == setIdArg }

            setNameArg.isNotEmpty() -> profile.sets.firstOrNull {
                it.name.equals(setNameArg, ignoreCase = true)
            } ?: profile.sets.firstOrNull {
                it.name.contains(setNameArg, ignoreCase = true)
            }

            else -> null
        }

        if ((setIdArg.isNotEmpty() || setNameArg.isNotEmpty()) && matchedSet == null) {
            return McpExecutionResult(
                isError = true,
                text = "AO set '${setNameArg.ifEmpty { setIdArg }}' not found.",
            )
        }

        if (matchedSet != null) {
            host.selectAoSet(matchedSet.id)
        }
        if (enabledArg != null) {
            host.setAoEnabled(enabledArg)
        }
        val activeName = host.aoProfile.value.activeSet().name
        val activeEnabled = host.aoProfile.value.enabled
        return McpExecutionResult(
            text = "AO set '$activeName' selected (enabled=$activeEnabled).",
        )
    }

    private suspend fun setEepEnvironmentTool(arguments: JsonObject): McpExecutionResult {
        val session = host.session
        if (!session.rlva.canSetEnvironment()) {
            return McpExecutionResult(
                isError = true,
                text = "EEP environment change blocked by active RLVa @setenv restriction.",
            )
        }

        val mode = arguments.argLower("mode")
            .ifEmpty { "preset" }
        val presetArg = arguments.argTrimmed("preset")
        val itemUuidArg = arguments.argTrimmed("itemUuid")

        return when (mode) {
            "shared", "region" -> {
                host.useSharedEnvironment()
                McpExecutionResult(text = "Reverted to shared parcel/region EEP environment.")
            }

            "inventory" -> {
                val tree = session.inventory.value
                val targetItem = if (itemUuidArg.isNotEmpty()) {
                    runCatching { UUID.fromString(itemUuidArg) }.getOrNull()?.let { tree.findItem(it) }
                } else if (presetArg.isNotEmpty()) {
                    tree.items.values.asSequence().flatten().firstOrNull { item ->
                        item.assetType == 56 &&
                            item.name.contains(presetArg, ignoreCase = true)
                    }
                } else {
                    null
                }
                if (targetItem == null) {
                    return McpExecutionResult(
                        isError = true,
                        text = "EEP settings item '${presetArg.ifEmpty { itemUuidArg }}' not found in loaded inventory.",
                    )
                }
                val parsed = runCatching { host.applyInventorySettingsLocally(targetItem) }.getOrNull()
                if (parsed != null) {
                    McpExecutionResult(text = "Applied inventory EEP environment '${targetItem.name}'.")
                } else {
                    McpExecutionResult(
                        isError = true,
                        text = "Could not apply inventory EEP settings '${targetItem.name}'.",
                    )
                }
            }

            else -> {
                val skyName = presetArg.ifEmpty { "Midday" }
                if (skyName.equals("region", ignoreCase = true) || skyName.equals("shared", ignoreCase = true)) {
                    host.useSharedEnvironment()
                    return McpExecutionResult(text = "Reverted to shared parcel/region EEP environment.")
                }
                val (azDeg, elDeg) = when (skyName.lowercase()) {
                    "sunrise" -> 90f to 8f
                    "midday", "noon" -> 180f to 62f
                    "sunset" -> 270f to 8f
                    "midnight", "night" -> 0f to -30f
                    else -> null to null
                }
                host.setPhototoolsSkyPreset(
                    preset = skyName,
                    azimuthDeg = azDeg,
                    elevationDeg = elDeg,
                    activeAssetId = null,
                )
                McpExecutionResult(text = "Applied local EEP sky preset '$skyName'.")
            }
        }
    }

    // ---- Resource & Status JSON Builders --------------------------------------------------------

    private fun buildAppStateJson(): String {
        val s = host.session
        val backend = host.renderBackendStatus.value
        val stats = host.latestWorldStats.value
        val relay = host.mcpRelayState.value
        val localGrid = LocalGridRuntime.status.value
        return buildJsonObject {
            put("connectionState", s.state.value.name)
            put("regionName", s.region.value?.name ?: "—")
            put("avatarName", s.selfName?.takeIf { it.isNotBlank() } ?: "—")
            put("activeTab", host.activeAppTab.value)
            put("activeMoreScreen", host.activeMoreSubscreen.value ?: "NONE")
            put("activeWorldTool", host.activeWorldToolName.value)
            put("zenMode", host.zenModeActive.value)
            put("startupOverlay", host.activeStartupOverlay.value)
            put("renderBackend", backend.activeBackend.shortLabel)
            put("renderBackendRequested", backend.requestedBackend.shortLabel)
            put("showRenderStats", host.showRenderStats.value)
            put("liveFps", stats.fps)
            put("drawnObjects", stats.drawn)
            put("objectsInRegion", stats.objectsInRegion)
            put("vramUsedMb", stats.vramUsedMb)
            put("recentTeleportCount", host.recentTeleportLocations.value.size)
            put("mcpAccessScope", host.mcpAccessScope.value.name)
            put("mcpRelayConnected", relay.connected)
            put("mcpRelayStatus", relay.statusText)
            put("localGridStatus", localGrid.wireName)
        }.toString()
    }

    private fun buildRenderStatsJson(): String {
        val stats = host.latestWorldStats.value
        val backend = host.renderBackendStatus.value
        return buildJsonObject {
            put("engineLabel", stats.engineLabel)
            put("activeBackend", backend.activeBackend.shortLabel)
            put("detectedGles", "${backend.detectedGlesMajor}.${backend.detectedGlesMinor}")
            put("fps", stats.fps)
            put("targetFps", stats.targetFps)
            put("frameTimeMs", stats.frameTimeMs.toDouble())
            put("objectsInRegion", stats.objectsInRegion)
            put("drawn", stats.drawn)
            put("culled", stats.culled)
            put("avatars", stats.avatars)
            put("jellyDolls", stats.jellyDolls)
            put("attachments", stats.attachments)
            put("particles", stats.particles)
            put("gpuSkinned", stats.gpuSkinned)
            put("waterPrims", stats.waterPrims)
            put("meshesPending", stats.meshesPending)
            put("meshesFailed", stats.meshesFailed)
            put("texturesPending", stats.texturesPending)
            put("vramUsedMb", stats.vramUsedMb)
            put("sunShadowsActive", stats.sunShadowsActive)
            put("dynamicSkyIbl", stats.dynamicSkyIbl)
            put("iblRebuilds", stats.iblRebuilds)
            put("reflectionsRebuilds", stats.reflectionsRebuilds)
            put("vsyncStatus", stats.vsyncStatus)
            put("maxRenderScalePercent", stats.maxRenderScalePercent)
        }.toString()
    }

    private fun buildAppDiagnosticsJson(includeBreadcrumbs: Boolean, includeMeshScan: Boolean): String {
        val records = MobileMaterialCompiler.records.value
        val failedShaders = records.filter { !it.error.isNullOrBlank() }
        val recoveryErr = host.errorRecoveryManager.activeError.value
        val telemetry = host.errorRecoveryManager.telemetryLogs.value
        val cacheOverview = host.caches.overview()
        return buildJsonObject {
            put("networkOnline", host.networkMonitor.isOnline.value)
            put("renderBackend", host.renderBackendStatus.value.activeBackend.shortLabel)
            put("shaderCount", records.size)
            put("shaderFailedCount", failedShaders.size)
            put(
                "shaders",
                buildJsonArray {
                    for (rec in records) {
                        add(
                            buildJsonObject {
                                put("name", rec.name)
                                put("source", rec.source)
                                put("sizeBytes", rec.sizeBytes)
                                put("compileMs", rec.compileMs)
                                rec.error?.let { put("error", it) }
                            },
                        )
                    }
                },
            )
            if (recoveryErr != null) {
                put(
                    "activeRecoveryError",
                    buildJsonObject {
                        put("code", recoveryErr.code)
                        put("category", recoveryErr.category)
                        put("message", recoveryErr.message)
                        put("attempts", recoveryErr.attempts)
                    },
                )
            }
            put("telemetryCount", telemetry.size)
            put(
                "telemetryRecent",
                buildJsonArray {
                    for (t in telemetry.take(15)) {
                        add(
                            buildJsonObject {
                                put("code", t.code)
                                put("category", t.category)
                                put("message", t.message)
                            },
                        )
                    }
                },
            )
            put("bugReportCount", host.bugReporter.reports.value.size)
            put("cacheBytes", cacheOverview.totalBytesUsed)
            put("cacheLimitMb", host.cacheTotalLimitMb.value)
            if (includeBreadcrumbs) {
                put(
                    "breadcrumbs",
                    buildJsonArray {
                        for (b in host.bugReporter.recentBreadcrumbs(25)) {
                            add(
                                buildJsonObject {
                                    put("timestampMs", b.timestampMs)
                                    put("category", b.category)
                                    put("message", b.message)
                                },
                            )
                        }
                    },
                )
            }
            if (includeMeshScan && host.session.state.value == ConnectionState.CONNECTED) {
                val scan = host.scanLoaded3DMeshes(includePrimsAndAvatar = true)
                put(
                    "meshScan",
                    buildJsonObject {
                        put("totalAssetsScanned", scan.totalAssetsScanned)
                        put("flaggedCount", scan.flaggedCount)
                        put("reversedNormalsCount", scan.reversedNormalsCount)
                        put("invertedUvsCount", scan.invertedUvsCount)
                        put("negativeScalingCount", scan.negativeScalingCount)
                    },
                )
            }
        }.toString()
    }

    private fun buildSavedAccountsJson(): String {
        val custom = host.customGrids.value
        val localStatus = LocalGridRuntime.status.value
        return buildJsonObject {
            put(
                "savedAccounts",
                buildJsonArray {
                    for (acc in host.savedAccounts.value) {
                        val hasPwd = host.prefs.savedPassword(acc.gridKey, acc.residentName).isNotEmpty()
                        add(
                            buildJsonObject {
                                put("gridKey", acc.gridKey)
                                put("gridLabel", acc.gridLabel)
                                put("residentName", acc.residentName)
                                put("startLocation", acc.startLocation)
                                put("lastLoginMs", acc.lastLoginMs)
                                put("hasSavedPassword", hasPwd)
                            },
                        )
                    }
                },
            )
            put(
                "grids",
                buildJsonArray {
                    for (g in Grid.ALL + custom) {
                        add(
                            buildJsonObject {
                                put("key", g.key)
                                put("label", g.label)
                                put("loginUrl", g.loginUrl)
                                put("tosAccepted", host.prefs.tosAccepted(g.key))
                            },
                        )
                    }
                },
            )
            put(
                "localGrid",
                buildJsonObject {
                    put("status", localStatus.wireName)
                    if (localStatus is LocalGridStatus.Hosting) {
                        put("loginUrl", localStatus.loginUrl)
                        put("shareable", localStatus.shareable)
                    }
                },
            )
        }.toString()
    }

    private fun buildSessionStatusJson(): String {
        val s = host.session
        val r = s.region.value
        val p = s.agentPosition.value
        val rlvaCount = s.rlvaRestrictions.value.size
        return buildJsonObject {
            put("connectionState", s.state.value.name)
            put("regionName", r?.name ?: "—")
            if (p != null) {
                put(
                    "position",
                    buildJsonObject {
                        put("x", p.x.toDouble())
                        put("y", p.y.toDouble())
                        put("z", p.z.toDouble())
                    },
                )
            }
            put("rlvaEnabled", s.rlva.enabled)
            put("rlvaRestrictionCount", rlvaCount)
            put("autopilotActive", s.autoPilot.value !is AutoPilotState.Idle)
            put("poserEnabled", host.avatarPoseState.value.enabled)
        }.toString()
    }

    private fun buildRegionJson(): String {
        val s = host.session
        val r = s.region.value
        val parcel = s.parcel.value
        return buildJsonObject {
            put("regionName", r?.name ?: "—")
            put("handle", r?.handle ?: 0L)
            put("waterHeight", (r?.waterHeight ?: 20f).toDouble())
            put("parcelName", parcel?.name ?: "—")
            put("parcelDescription", parcel?.description ?: "")
        }.toString()
    }

    private fun buildNearbyAvatarsJson(): String {
        val s = host.session
        val list = s.nearby.value
        val myZ = s.agentPosition.value?.z ?: 0f
        return buildJsonObject {
            put("count", list.size)
            put(
                "avatars",
                buildJsonArray {
                    for (av in list.take(40)) {
                        add(
                            buildJsonObject {
                                put("id", av.id.toString())
                                put("name", av.name ?: "Resident")
                                put("distanceMeters", av.distance ?: 0.0)
                                put("x", av.x.toDouble())
                                put("y", av.y.toDouble())
                                put("z", av.z.toDouble())
                                put("altitudeDelta", (av.z.toFloat() - myZ).toDouble())
                            },
                        )
                    }
                },
            )
        }.toString()
    }

    private fun searchSceneObjects(arguments: JsonObject): McpExecutionResult {
        val s = host.session
        val query = arguments.argTrimmed("query")
        val maxDist = (arguments.argDouble("maxDistanceMeters") ?: 64.0).coerceIn(1.0, 256.0)
        val limit = (arguments.argInt("limit") ?: 25).coerceIn(1, 50)
        val rp = s.agentPosition.value
        val myX = rp?.x ?: 128f
        val myY = rp?.y ?: 128f
        val myZ = rp?.z ?: 30f
        val propsMap = s.objectProperties.value

        val matches = s.scene.snapshot()
            .asSequence()
            .filter { !it.isAvatar && it.parentId == 0L }
            .mapNotNull { obj ->
                val wt = s.scene.worldTransform(obj)?.first ?: obj.position
                val dx = wt.x - myX
                val dy = wt.y - myY
                val dz = wt.z - myZ
                val dist = sqrt((dx * dx + dy * dy + dz * dz).toDouble())
                if (dist > maxDist) return@mapNotNull null
                val name = obj.fullId?.let { propsMap[it]?.name }
                    ?.takeIf { it.isNotBlank() }
                    ?: obj.text?.lineSequence()?.firstOrNull()?.trim()?.take(48)
                    ?: "Object #${obj.localId}"
                if (query.isNotEmpty() && !name.contains(query, ignoreCase = true)) return@mapNotNull null
                Triple(obj, name, Triple(wt, dist, obj.fullId?.toString().orEmpty()))
            }
            .sortedBy { it.third.second }
            .take(limit)
            .toList()

        val payload = buildJsonObject {
            put("count", matches.size)
            put(
                "objects",
                buildJsonArray {
                    for ((obj, name, info) in matches) {
                        val (wt, dist, uuidStr) = info
                        add(
                            buildJsonObject {
                                put("localId", obj.localId)
                                put("uuid", uuidStr)
                                put("name", name)
                                put("distanceMeters", dist)
                                put("x", wt.x.toDouble())
                                put("y", wt.y.toDouble())
                                put("z", wt.z.toDouble())
                            },
                        )
                    }
                },
            )
        }.toString()
        return McpExecutionResult(text = payload)
    }

    private fun buildRecentChatJson(limit: Int): String {
        val entries = host.session.chat.value.takeLast(limit)
        return buildJsonObject {
            put("count", entries.size)
            put(
                "messages",
                buildJsonArray {
                    for (c in entries) {
                        add(
                            buildJsonObject {
                                put("from", c.fromName)
                                put("text", c.text)
                                put("kind", c.kind.name)
                                put("timeMs", c.timestampMs)
                            },
                        )
                    }
                },
            )
        }.toString()
    }

    private fun inventorySummary(arguments: JsonObject): McpExecutionResult {
        val inv = host.session.inventory.value
        val query = arguments.argTrimmed("query")
        val limit = (arguments.argInt("limit") ?: 20).coerceIn(1, 30)
        val topFolders = inv.folders.values.filter { it.parentId == inv.rootId }.take(20)
        val allItems = inv.items.values.asSequence().flatten()
        val totalItemCount = inv.items.values.sumOf { it.size }
        val matchingItems = if (query.isNotEmpty()) {
            allItems.filter { it.name.contains(query, ignoreCase = true) }.take(limit).toList()
        } else {
            emptyList()
        }
        val payload = buildJsonObject {
            put("folderCount", inv.folders.size)
            put("itemCount", totalItemCount)
            put(
                "topFolders",
                buildJsonArray {
                    for (f in topFolders) {
                        add(
                            buildJsonObject {
                                put("id", f.id.toString())
                                put("name", f.name)
                            },
                        )
                    }
                },
            )
            if (query.isNotEmpty()) {
                put(
                    "matches",
                    buildJsonArray {
                        for (item in matchingItems) {
                            add(
                                buildJsonObject {
                                    put("id", item.id.toString())
                                    put("name", item.name)
                                    put("assetType", item.assetType)
                                },
                            )
                        }
                    },
                )
            }
        }.toString()
        return McpExecutionResult(text = payload)
    }

    private fun buildRlvaJson(): String {
        val s = host.session
        val list = s.rlvaRestrictions.value
        return buildJsonObject {
            put("enabled", s.rlva.enabled)
            put("canSendLocalChat", s.rlva.canSendChat(0))
            put("canFly", s.rlva.canFly())
            put("canShowMinimap", s.rlva.canShowMinimap())
            put("canShowNames", s.rlva.canShowNames())
            put("canShowLocation", s.rlva.canShowLocation())
            s.rlva.maxCameraDistanceMeters()?.let { put("maxCameraDistanceMeters", it.toDouble()) }
            put(
                "restrictions",
                buildJsonArray {
                    for (r in list) {
                        add(
                            buildJsonObject {
                                put("behaviour", r.behaviour)
                                put("option", r.option)
                                put("objectName", r.objectName)
                            },
                        )
                    }
                },
            )
        }.toString()
    }

    private fun buildWeatherAndLookJson(): String {
        val w = host.weatherSettings.value
        val look = host.cinematicLook.value
        return buildJsonObject {
            put("weatherEnabled", w.precipitationKind != PrecipitationKind.NONE && w.intensity > 0.01f)
            put("weatherPreset", w.preset.name)
            put("weatherKind", w.precipitationKind.name)
            put("weatherIntensity", w.intensity.toDouble())
            put("weatherLightning", w.lightningFrequency > 0.01f)
            put("lookFilter", look.lookFilter.name)
            put("studioBackdrop", look.studioBackdrop.name)
            put("isolateSelfOnly", look.isolateSelfOnly)
            put("dofEnabled", look.dofEnabled)
            put("dofFocusDistanceMeters", look.dofFocusDistanceMeters.toDouble())
            put("poserEnabled", host.avatarPoseState.value.enabled)
        }.toString()
    }
}

private fun JsonObject.argString(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull
private fun JsonObject.argTrimmedOrNull(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull?.trim()
private fun JsonObject.argTrimmed(key: String): String = argTrimmedOrNull(key).orEmpty()
private fun JsonObject.argNonBlank(key: String): String? = argTrimmedOrNull(key)?.ifEmpty { null }
private fun JsonObject.argLowerOrNull(key: String): String? = argTrimmedOrNull(key)?.lowercase()
private fun JsonObject.argLower(key: String): String = argLowerOrNull(key).orEmpty()
private fun JsonObject.argUpperOrNull(key: String): String? = argTrimmedOrNull(key)?.uppercase()
private fun JsonObject.argBoolean(key: String): Boolean? = this[key]?.jsonPrimitive?.booleanOrNull
private fun JsonObject.argInt(key: String): Int? = this[key]?.jsonPrimitive?.intOrNull
private fun JsonObject.argLong(key: String): Long? = this[key]?.jsonPrimitive?.longOrNull
private fun JsonObject.argDouble(key: String): Double? = this[key]?.jsonPrimitive?.doubleOrNull
private fun JsonObject.argFloat(key: String): Float? = this[key]?.jsonPrimitive?.doubleOrNull?.toFloat()
