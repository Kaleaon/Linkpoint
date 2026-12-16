package app.linkpoint.core.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Network transport scope for Linkpoint's MCP Server. */
enum class McpAccessScope(val label: String, val summary: String) {
    LOOPBACK(
        label = "Device Only (127.0.0.1)",
        summary = "Reachable only on this Android device or over ADB USB port forwarding.",
    ),
    LAN(
        label = "Private Wi-Fi / LAN",
        summary = "Binds strictly to your Wi-Fi IPv4 address over TLS (https://) with Bearer auth and SHA-256 certificate pinning.",
    ),
    REMOTE_PUBLIC(
        label = "Public / Tunnel Direct",
        summary = "Binds locally to 127.0.0.1 so external traffic must traverse your HTTPS tunnel, VPN, or reverse proxy.",
    ),
    INTERNET_RELAY(
        label = "Internet WSS Relay",
        summary = "Connects outbound over encrypted TLS WebSocket (wss://) so remote MCP clients work behind cellular CGNAT or firewalls.",
    ),
}

/** One-tap governance preset in the MCP Agent Control Center. */
enum class McpPermissionProfile(val label: String, val description: String) {
    SAFE_DEFAULT(
        label = "Safe Default",
        description = "Read-only inspection allowed; movement, social, app control, and tests ask first; world-building off.",
    ),
    INTERACTIVE_ASK(
        label = "Guided (Ask)",
        description = "Read-only & diagnostics allowed; all mutating and navigation tools require live tap confirmation.",
    ),
    FULL_APP_TEST(
        label = "Full App & Test Mode",
        description = "Allows MCP to drive UI navigation, graphics/settings, avatar controls, and full in-app test suites; world-building still asks.",
    ),
}

/** Risk category grouping MCP tools in the Agent Control Center and approval prompts. */
enum class McpToolCategory(val label: String) {
    READ_ONLY("Read-Only Inspection"),
    APP_CONTROL("App Control & Navigation"),
    TESTING("App Testing & QA"),
    NAVIGATION("Navigation & Camera"),
    SOCIAL("Social & Avatar"),
    CREATIVE("Weather & Photography"),
    WORLD_BUILD("World Building"),
}

/** Per-tool permission state configurable by the user. */
enum class McpToolPermission(val label: String) {
    OFF("Off"),
    ASK("Ask"),
    ALLOW("Allow"),
}

/** Metadata & JSON Schema definition for one exposed MCP tool. */
data class McpToolDefinition(
    val name: String,
    val title: String,
    val description: String,
    val category: McpToolCategory,
    val defaultPermission: McpToolPermission,
    val requireConfirmationFloor: Boolean = false,
    val inputSchema: JsonObject,
)

/** Read-only MCP resource URI advertised to external AI clients. */
data class McpResourceDefinition(
    val uri: String,
    val name: String,
    val description: String,
    val mimeType: String = "application/json",
)

/** Reusable prompt template advertised via MCP `prompts/list` & `prompts/get`. */
data class McpPromptDefinition(
    val name: String,
    val description: String,
    val templateText: String,
)

/**
 * Outcome returned by [McpSessionBridge] for a tool call or resource read.
 * Optional [imageBase64] + [imageMimeType] lets tools like `capture_viewport_and_scene`
 * return an actual MCP `image` content block alongside JSON telemetry.
 */
data class McpExecutionResult(
    val text: String,
    val isError: Boolean = false,
    val imageBase64: String? = null,
    val imageMimeType: String? = null,
)

/**
 * Platform-neutral bridge implemented by the Android host (`McpSessionBridgeImpl`) so `:core`'s
 * MCP server remains 100% pure JVM and unit-testable without Android dependencies.
 */
interface McpSessionBridge {
    suspend fun executeTool(toolName: String, arguments: JsonObject): McpExecutionResult
    suspend fun readResource(uri: String): McpExecutionResult
    fun onKillSwitchTriggered()
}

/**
 * Authoritative catalog of Linkpoint's Streamable HTTP (`2025-03-26`) MCP tools, resources, and prompts.
 */
object McpCatalog {
    const val PROTOCOL_VERSION = "2025-03-26"
    const val SERVER_NAME = "linkpoint-android"
    const val SERVER_VERSION = "1.1.0"

    val TOOLS: List<McpToolDefinition> = listOf(
        // ---- Read-Only Inspection (Default: ALLOW) ----
        McpToolDefinition(
            name = "get_avatar_status",
            title = "Avatar & Session Status",
            description = "Read connection state, current region, avatar coordinates, active autopilot, poser, and RLVa summary.",
            category = McpToolCategory.READ_ONLY,
            defaultPermission = McpToolPermission.ALLOW,
            inputSchema = emptyObjectSchema(),
        ),
        McpToolDefinition(
            name = "get_nearby_avatars",
            title = "Nearby Avatars Radar",
            description = "List nearby avatars with name, distance in meters, coordinates, and altitude delta.",
            category = McpToolCategory.READ_ONLY,
            defaultPermission = McpToolPermission.ALLOW,
            inputSchema = emptyObjectSchema(),
        ),
        McpToolDefinition(
            name = "search_scene_objects",
            title = "Search Scene Objects",
            description = "Search loaded region root objects by name substring and distance radius.",
            category = McpToolCategory.READ_ONLY,
            defaultPermission = McpToolPermission.ALLOW,
            inputSchema = objectSchema(
                "query" to prop("string"),
                "maxDistanceMeters" to prop("number"),
                "limit" to prop("integer"),
            ),
        ),
        McpToolDefinition(
            name = "get_recent_chat",
            title = "Recent Local & IM Chat",
            description = "Read the latest chat entries from the live viewer scrollback.",
            category = McpToolCategory.READ_ONLY,
            defaultPermission = McpToolPermission.ALLOW,
            inputSchema = objectSchema("limit" to prop("integer")),
        ),
        McpToolDefinition(
            name = "get_inventory_summary",
            title = "Inventory Summary",
            description = "Inspect top-level inventory folders or search loaded items by name.",
            category = McpToolCategory.READ_ONLY,
            defaultPermission = McpToolPermission.ALLOW,
            inputSchema = objectSchema(
                "query" to prop("string"),
                "limit" to prop("integer"),
            ),
        ),
        McpToolDefinition(
            name = "get_camera_and_weather",
            title = "Weather, Look & Poser State",
            description = "Read active Aurora dynamic weather preset, cinematic look filter, studio backdrop, DoF, and poser state.",
            category = McpToolCategory.READ_ONLY,
            defaultPermission = McpToolPermission.ALLOW,
            inputSchema = emptyObjectSchema(),
        ),
        McpToolDefinition(
            name = "get_app_state",
            title = "Full App & UI State",
            description = "Read complete viewer UI route (login/main/tab/subscreen/world tool/zen mode), active render backend, live FPS/stats, MCP access mode, and recent teleport count.",
            category = McpToolCategory.READ_ONLY,
            defaultPermission = McpToolPermission.ALLOW,
            inputSchema = emptyObjectSchema(),
        ),
        McpToolDefinition(
            name = "get_app_diagnostics",
            title = "App Diagnostics & Shader Health",
            description = "Inspect .filamat mobile shader compilation results, error recovery telemetry, recent breadcrumbs, bug report counts, cache quotas, and network state.",
            category = McpToolCategory.READ_ONLY,
            defaultPermission = McpToolPermission.ALLOW,
            inputSchema = objectSchema(
                "includeBreadcrumbs" to prop("boolean"),
                "includeMeshScan" to prop("boolean"),
            ),
        ),
        McpToolDefinition(
            name = "list_saved_accounts",
            title = "Saved Accounts & Grids",
            description = "List saved account profiles (metadata only; passwords never leave Android Keystore), configured grids, and built-in local region server status.",
            category = McpToolCategory.READ_ONLY,
            defaultPermission = McpToolPermission.ALLOW,
            inputSchema = emptyObjectSchema(),
        ),

        // ---- App Control & Lifecycle (Default: ASK) ----
        McpToolDefinition(
            name = "navigate_app",
            title = "Navigate App Screens & Tabs",
            description = "Switch main tabs (CHAT, PEOPLE, RADAR, MAP, WORLD, MORE), open More subscreens (SETTINGS, DEVELOPER_SETTINGS, DIAGNOSTICS, OUTFITS, INVENTORY, MCP_AGENT, etc.), toggle World tools or Zen mode, or open LoginScreen overlays.",
            category = McpToolCategory.APP_CONTROL,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "tab" to prop("string"),
                "moreScreen" to prop("string"),
                "worldTool" to prop("string"),
                "zenMode" to prop("boolean"),
                "startupOverlay" to prop("string"),
            ),
        ),
        McpToolDefinition(
            name = "manage_session",
            title = "Session Login, Logout & Local Grid",
            description = "Control session lifecycle: login_saved (uses Android Keystore saved credentials without exposing them), login_credentials, switch_alt, logout, start_local_grid, or stop_local_grid.",
            category = McpToolCategory.APP_CONTROL,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "action" to prop("string"),
                "gridKey" to prop("string"),
                "residentName" to prop("string"),
                "password" to prop("string"),
                "startLocation" to prop("string"),
                "shareable" to prop("boolean"),
                required = listOf("action"),
            ),
        ),
        McpToolDefinition(
            name = "configure_viewer_settings",
            title = "Configure Viewer & Render Settings",
            description = "Update renderBackend (filament/gles), graphicsPreset (low/medium/high/ultra/recommended), showRenderStats, developerMode, performanceMonitor, drawDistanceMeters, palette, layout, rlvaEnabled, miniMapVisible, aoEnabled, localHoverHeight, or privacyShieldEnabled.",
            category = McpToolCategory.APP_CONTROL,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "renderBackend" to prop("string"),
                "graphicsPreset" to prop("string"),
                "showRenderStats" to prop("boolean"),
                "developerMode" to prop("boolean"),
                "performanceMonitor" to prop("boolean"),
                "drawDistanceMeters" to prop("number"),
                "palette" to prop("string"),
                "layout" to prop("string"),
                "rlvaEnabled" to prop("boolean"),
                "miniMapVisible" to prop("boolean"),
                "aoEnabled" to prop("boolean"),
                "localHoverHeight" to prop("number"),
                "privacyShieldEnabled" to prop("boolean"),
            ),
        ),

        // ---- App Testing & QA (Default: ALLOW for inspection/assertions, ASK for active suite runs) ----
        McpToolDefinition(
            name = "capture_viewport_and_scene",
            title = "Capture Viewport & 3D Scene Report",
            description = "Capture live 3D scene diagnostics markdown, mesh/avatar counts, and optional compressed viewport JPEG image for visual inspection.",
            category = McpToolCategory.TESTING,
            defaultPermission = McpToolPermission.ALLOW,
            inputSchema = objectSchema(
                "includeScene" to prop("boolean"),
                "includeSnapshot" to prop("boolean"),
                "resolveMissingNames" to prop("boolean"),
            ),
        ),
        McpToolDefinition(
            name = "run_app_test_suite",
            title = "Run In-App End-to-End Test Suite",
            description = "Execute automated live verification checks inside Linkpoint ('all', 'navigation', 'renderer', 'session', 'storage', 'security', 'networking', 'teleport_history') and return structured pass/fail/skip telemetry.",
            category = McpToolCategory.TESTING,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "suite" to prop("string"),
                "includeNetworkProbe" to prop("boolean"),
                "restoreOriginalRoute" to prop("boolean"),
            ),
        ),
        McpToolDefinition(
            name = "assert_app_state",
            title = "Assert App State Invariants",
            description = "Evaluate deterministic test assertions against live viewer state (connectionState, activeTab, activeMoreScreen, regionContains, renderBackend, requireZeroShaderErrors, requireNoActiveRecoveryError).",
            category = McpToolCategory.TESTING,
            defaultPermission = McpToolPermission.ALLOW,
            inputSchema = objectSchema(
                "expectedConnectionState" to prop("string"),
                "expectedTab" to prop("string"),
                "expectedMoreScreen" to prop("string"),
                "expectedRegionContains" to prop("string"),
                "expectedRenderBackend" to prop("string"),
                "requireZeroShaderErrors" to prop("boolean"),
                "requireNoActiveRecoveryError" to prop("boolean"),
            ),
        ),

        // ---- Navigation & Camera (Default: ASK except stop_movement) ----
        McpToolDefinition(
            name = "walk_to_position",
            title = "Walk / Autopilot To Position",
            description = "Start autopilot walking/flying to a local region coordinate (x, y, optional z).",
            category = McpToolCategory.NAVIGATION,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "x" to prop("number"),
                "y" to prop("number"),
                "z" to prop("number"),
                "label" to prop("string"),
                required = listOf("x", "y"),
            ),
        ),
        McpToolDefinition(
            name = "control_movement",
            title = "Manual Avatar Locomotion",
            description = "Trigger directional movement ('forward', 'back', 'left', 'right', 'up', 'down', 'fly_on', 'fly_off', 'stop') for optional durationMs (50..3000ms) or adjust hoverHeightMeters.",
            category = McpToolCategory.NAVIGATION,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "action" to prop("string"),
                "durationMs" to prop("integer"),
                "fly" to prop("boolean"),
                "hoverHeightMeters" to prop("number"),
                required = listOf("action"),
            ),
        ),
        McpToolDefinition(
            name = "stop_movement",
            title = "Stop Movement",
            description = "Immediately stop avatar autopilot and locomotion.",
            category = McpToolCategory.NAVIGATION,
            defaultPermission = McpToolPermission.ALLOW,
            inputSchema = emptyObjectSchema(),
        ),
        McpToolDefinition(
            name = "teleport_to_slurl",
            title = "Teleport To SLURL / Region",
            description = "Request a teleport to a region name or secondlife:// / hop:// SLURL (respects active RLVa locks).",
            category = McpToolCategory.NAVIGATION,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "destination" to prop("string"),
                required = listOf("destination"),
            ),
        ),
        McpToolDefinition(
            name = "teleport_history_action",
            title = "Teleport History Navigation",
            description = "List/search recent teleport history ('list' with optional 'query'), navigate 'back', 'forward', 'home', or 'teleport_recent' by regionName or index.",
            category = McpToolCategory.NAVIGATION,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "action" to prop("string"),
                "query" to prop("string"),
                "regionName" to prop("string"),
                "index" to prop("integer"),
                required = listOf("action"),
            ),
        ),
        McpToolDefinition(
            name = "sit_or_stand",
            title = "Sit Or Stand",
            description = "Sit on a target object UUID or stand up (respects active RLVa @sit / @unsit locks).",
            category = McpToolCategory.NAVIGATION,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "action" to prop("string"),
                "targetUuid" to prop("string"),
                required = listOf("action"),
            ),
        ),
        McpToolDefinition(
            name = "set_camera_preset",
            title = "Snap Camera Preset",
            description = "Snap the 3D camera rig to behind, shoulder, front, left, right, overhead, or reset.",
            category = McpToolCategory.NAVIGATION,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "preset" to prop("string"),
                required = listOf("preset"),
            ),
        ),

        // ---- Social & Avatar (Default: ASK) ----
        McpToolDefinition(
            name = "send_local_chat",
            title = "Send Local Chat",
            description = "Say, whisper, or shout a message in local chat (capped at 250 chars; respects RLVa @sendchat).",
            category = McpToolCategory.SOCIAL,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "message" to prop("string"),
                "channel" to prop("integer"),
                "range" to prop("string"),
                required = listOf("message"),
            ),
        ),
        McpToolDefinition(
            name = "send_social_message",
            title = "Send IM, Group Chat, or Presence",
            description = "Send a 1-on-1 instant message ('im' with targetUuid or recipientName), 'group_chat' (groupUuid or groupName), or update presence ('presence': online/away/busy).",
            category = McpToolCategory.SOCIAL,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "mode" to prop("string"),
                "targetUuid" to prop("string"),
                "recipientName" to prop("string"),
                "message" to prop("string"),
                "presence" to prop("string"),
                required = listOf("mode"),
            ),
        ),
        McpToolDefinition(
            name = "wear_or_detach_inventory",
            title = "Wear or Detach Inventory / Outfits",
            description = "Wear or detach loaded inventory items or outfit folders ('wear_item', 'detach_item', 'wear_outfit') matched by itemUuid/folderUuid or query substring.",
            category = McpToolCategory.SOCIAL,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "action" to prop("string"),
                "itemUuid" to prop("string"),
                "folderUuid" to prop("string"),
                "query" to prop("string"),
                "replaceOutfit" to prop("boolean"),
                required = listOf("action"),
            ),
        ),
        McpToolDefinition(
            name = "apply_avatar_pose",
            title = "Apply Avatar Pose Preset",
            description = "Apply a local Black Dragon-inspired pose preset (relaxed, wave, heroic, editorial) or 'reset'.",
            category = McpToolCategory.SOCIAL,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "preset" to prop("string"),
                required = listOf("preset"),
            ),
        ),
        McpToolDefinition(
            name = "select_ao_set",
            title = "Select AO Set",
            description = "Switch the active client-side Animation Overrider (AO) set by setId or setName and optionally enable or disable the AO.",
            category = McpToolCategory.SOCIAL,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "setId" to prop("string"),
                "setName" to prop("string"),
                "enabled" to prop("boolean"),
            ),
        ),

        // ---- Weather & Photography (Default: ASK) ----
        McpToolDefinition(
            name = "set_weather",
            title = "Set Dynamic Weather",
            description = "Switch Aurora dynamic weather shader preset (clear, light_rain, thunderstorm, gentle_snow, blizzard, misty_fog, northern_lights) and optional intensity.",
            category = McpToolCategory.CREATIVE,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "preset" to prop("string"),
                "intensity" to prop("number"),
                required = listOf("preset"),
            ),
        ),
        McpToolDefinition(
            name = "set_eep_environment",
            title = "Set EEP Environment",
            description = "Apply a local EEP sky preset ('preset' mode), revert to shared parcel/region environment ('shared' mode), or apply an inventory EEP Settings item ('inventory' mode).",
            category = McpToolCategory.CREATIVE,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "mode" to prop("string"),
                "preset" to prop("string"),
                "itemUuid" to prop("string"),
            ),
        ),
        McpToolDefinition(
            name = "set_cinematic_look",
            title = "Set Cinematic Look & Studio",
            description = "Adjust Filament look filter, studio portrait backdrop, and Depth of Field focus distance.",
            category = McpToolCategory.CREATIVE,
            defaultPermission = McpToolPermission.ASK,
            inputSchema = objectSchema(
                "filter" to prop("string"),
                "backdrop" to prop("string"),
                "dofEnabled" to prop("boolean"),
                "focusDistanceMeters" to prop("number"),
            ),
        ),

        // ---- World Building (Default: OFF, Non-overridable confirmation floor) ----
        McpToolDefinition(
            name = "rez_prim",
            title = "Rez Basic Prim",
            description = "Rez a box, sphere, cylinder, prism, or torus 2m in front of the avatar. Always requires explicit confirmation.",
            category = McpToolCategory.WORLD_BUILD,
            defaultPermission = McpToolPermission.OFF,
            requireConfirmationFloor = true,
            inputSchema = objectSchema(
                "shape" to prop("string"),
                required = listOf("shape"),
            ),
        ),
        McpToolDefinition(
            name = "rename_object",
            title = "Rename Scene Object",
            description = "Rename an owned in-world object by localId. Always requires explicit confirmation.",
            category = McpToolCategory.WORLD_BUILD,
            defaultPermission = McpToolPermission.OFF,
            requireConfirmationFloor = true,
            inputSchema = objectSchema(
                "localId" to prop("integer"),
                "name" to prop("string"),
                "description" to prop("string"),
                required = listOf("localId", "name"),
            ),
        ),
    )

    val TOOLS_BY_NAME: Map<String, McpToolDefinition> = TOOLS.associateBy { it.name }

    val RESOURCES: List<McpResourceDefinition> = listOf(
        McpResourceDefinition("linkpoint://session/status", "Session Status", "Connection, region, coordinates, autopilot, and RLVa overview."),
        McpResourceDefinition("linkpoint://region/current", "Current Region & Parcel", "Region name, handle, water height, and parcel details."),
        McpResourceDefinition("linkpoint://scene/nearby-avatars", "Nearby Avatars", "Coarse radar list of avatars in the region."),
        McpResourceDefinition("linkpoint://scene/nearby-objects", "Nearby Scene Objects", "Closest 25 loaded root objects around the avatar."),
        McpResourceDefinition("linkpoint://chat/recent", "Recent Chat", "Latest 25 local/IM chat messages."),
        McpResourceDefinition("linkpoint://rlva/restrictions", "Active RLVa Restrictions", "Current RLVa 3.4+ locks and issuing objects."),
        McpResourceDefinition("linkpoint://weather/current", "Weather & Cinematic Studio", "Active precipitation preset, look filter, backdrop, DoF, and poser state."),
        McpResourceDefinition("linkpoint://app/state", "Full App & Navigation State", "Active UI screen/tab/tool, render backend, accounts, and MCP access configuration."),
        McpResourceDefinition("linkpoint://app/diagnostics", "Diagnostics & Shader Status", "Shader compiler status, breadcrumbs, error recovery logs, bug reports, and cache quotas."),
        McpResourceDefinition("linkpoint://app/render-stats", "Live Render Stats", "Live FPS, frame time, drawn/culled counts, avatars, attachments, GPU skinning, and VRAM."),
    )

    val PROMPTS: List<McpPromptDefinition> = listOf(
        McpPromptDefinition(
            name = "tour_guide",
            description = "Inspect the current region, nearby avatars, and landmarks to summarize where the user is.",
            templateText = "Read linkpoint://session/status, linkpoint://region/current, and linkpoint://scene/nearby-objects, then give a concise spatial overview and suggest interesting nearby spots.",
        ),
        McpPromptDefinition(
            name = "photo_director",
            description = "Stage a portrait shot by coordinating camera preset, weather, cinematic look filter, and avatar pose.",
            templateText = "Check linkpoint://weather/current and linkpoint://session/status, then propose and apply a cohesive camera preset, weather mood, cinematic look filter, and avatar pose.",
        ),
        McpPromptDefinition(
            name = "safety_check",
            description = "Audit active RLVa locks and nearby avatars.",
            templateText = "Read linkpoint://rlva/restrictions and linkpoint://scene/nearby-avatars and report any active locks or nearby residents.",
        ),
        McpPromptDefinition(
            name = "run_full_app_qa",
            description = "Drive the full Linkpoint app end-to-end and run automated health, navigation, shader, and render tests.",
            templateText = "Read linkpoint://app/state, linkpoint://app/diagnostics, and linkpoint://app/render-stats. Run run_app_test_suite with suite='all', navigate across tabs via navigate_app, capture_viewport_and_scene on WORLD, and report any shader errors, mesh anomalies, or failing assertions.",
        ),
    )

    private fun emptyObjectSchema(): JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {})
    }

    private fun prop(type: String): JsonObject = buildJsonObject {
        put("type", type)
    }

    private fun objectSchema(
        vararg props: Pair<String, JsonObject>,
        required: List<String> = emptyList(),
    ): JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                for ((k, v) in props) put(k, v)
            },
        )
        if (required.isNotEmpty()) {
            put("required", JsonArray(required.map { JsonPrimitive(it) }))
        }
    }
}
