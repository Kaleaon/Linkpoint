package app.linkpoint.core.net

import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.ScriptTarget
import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * High-level simulator/grid platform family used to separate protocol quirks, capability sets,
 * and feature defaults across Second Life, OpenSimulator, and the on-device LocalGrid.
 */
enum class GridPlatform {
    SECOND_LIFE,
    OPENSIM,
    LOCAL,
    UNKNOWN,
    ;

    companion object {
        private val SECOND_LIFE_KEYS = setOf(Grid.AGNI.key, Grid.ADITI.key)
        private val OPENSIM_PRESET_KEYS = setOf(Grid.OSGRID.key, Grid.KITELY.key)
        private val LOCAL_KEYS = setOf(Grid.LOCAL.key, Grid.LEGACY_MOCK_KEY)

        /**
         * Detect the grid platform from [grid] identity, login URI, and optional `SimulatorFeatures`.
         * Explicit `OpenSimExtras` in `SimulatorFeatures` always identifies an OpenSim simulator
         * when not connecting to Second Life or LocalGrid.
         */
        fun detect(
            grid: Grid? = null,
            gridKey: String? = grid?.key,
            loginUrl: String? = grid?.loginUrl,
            simulatorFeatures: Map<String, Any?>? = null,
        ): GridPlatform {
            val cleanKey = gridKey?.trim()?.lowercase(Locale.US).orEmpty()
            if (cleanKey in LOCAL_KEYS) return LOCAL
            if (cleanKey in SECOND_LIFE_KEYS) return SECOND_LIFE
            if (cleanKey in OPENSIM_PRESET_KEYS) return OPENSIM

            val host = loginUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                runCatching { URI(raw).host?.lowercase(Locale.US) }.getOrNull()
            }.orEmpty()

            if (host == "127.0.0.1" || host == "localhost" || host == "::1") {
                return if (simulatorFeatures?.containsKey("OpenSimExtras") == true) OPENSIM else LOCAL
            }
            if (host == "lindenlab.com" || host.endsWith(".lindenlab.com") ||
                host == "secondlife.com" || host.endsWith(".secondlife.com")
            ) {
                return SECOND_LIFE
            }
            if (simulatorFeatures?.containsKey("OpenSimExtras") == true) return OPENSIM
            if (grid != null && (grid.gridInfoUrl.isNotBlank() || grid.isCustom)) return OPENSIM
            if (host.isNotEmpty()) return OPENSIM
            return UNKNOWN
        }

        /** True only for official Second Life grid keys (`agni`, `aditi`). */
        fun isSecondLifeKey(gridKey: String?): Boolean = gridKey?.trim()?.lowercase(Locale.US) in SECOND_LIFE_KEYS
    }
}

/**
 * Per-grid simulator limits parsed from `SimulatorFeatures`, `OpenSimExtras`, and login metadata.
 * Null fields indicate the simulator did not advertise an explicit limit.
 */
data class GridServerLimits(
    val maxAgentGroups: Int? = null,
    val maxInventoryItemsTransfer: Int? = null,
    val sayRange: Float? = null,
    val shoutRange: Float? = null,
    val whisperRange: Float? = null,
    val meshUploadEnabled: Boolean? = null,
)

/**
 * Immutable snapshot of a single grid's capability URLs, `SimulatorFeatures`, server limits,
 * and platform-separated feature flags. Never shared mutably across grids.
 */
data class GridCapabilityProfile(
    val gridCacheKey: String = GridCacheKey.DEFAULT,
    val platform: GridPlatform = GridPlatform.UNKNOWN,
    val seedCapabilityUrl: String = "",
    val capabilities: Map<String, String> = emptyMap(),
    val simulatorFeatures: Map<String, Any?> = emptyMap(),
    /** OpenSim-only `OpenSimExtras` key/value pairs; always empty on Second Life and LocalGrid. */
    val openSimExtras: Map<String, String> = emptyMap(),
    val serverLimits: GridServerLimits = GridServerLimits(),
) {
    /** Second Life seed capabilities are single-use (re-POSTing returns 404); OpenSim/LocalGrid are reusable. */
    val singleUseSeedCapability: Boolean get() = platform == GridPlatform.SECOND_LIFE

    /** Only Second Life grids should fall back to `*.secondlife.io` STUN defaults. */
    val supportsSlStunDefaults: Boolean get() = platform == GridPlatform.SECOND_LIFE

    /** AIS v3 (`InventoryAPIv3`) capability granted by this grid. */
    val supportsAis3: Boolean get() = hasCapability("InventoryAPIv3")

    /** HTTP inventory fetching via `FetchInventoryDescendents2` or `FetchInventory2`. */
    val supportsFetchInventory2: Boolean
        get() = hasCapability("FetchInventoryDescendents2") || hasCapability("FetchInventory2")

    /**
     * Legacy UDP `FetchInventoryDescendents` folder fetch fallback support.
     * Second Life simulators no longer answer UDP folder fetches, whereas OpenSimulator,
     * LocalGrid, and untagged test profiles still support UDP fallback.
     */
    val supportsUdpInventoryFolderFetch: Boolean
        get() = platform != GridPlatform.SECOND_LIFE

    /** Unified `ViewerAsset` capability (textures/materials/sounds/animations). */
    val supportsViewerAsset: Boolean get() = hasCapability("ViewerAsset")

    /** PBR glTF material fetching via `ViewerAsset` (disabled on LocalGrid or when server explicitly disables PBR). */
    val supportsPbrMaterials: Boolean
        get() = supportsViewerAsset && platform != GridPlatform.LOCAL &&
            (simulatorFeatures["PBRTerrainEnabled"] as? Boolean != false)

    /** Server-side appearance / Bakes on Mesh support. */
    val supportsBakesOnMesh: Boolean
        get() = hasCapability("UpdateAvatarAppearance") ||
            (simulatorFeatures["BakesOnMeshEnabled"] as? Boolean == true)

    /** WebRTC voice provisioning capability granted by this grid. */
    val supportsWebRtcVoice: Boolean get() = hasCapability("ProvisionVoiceAccountRequest")

    /** Asset upload capability (`NewFileAgentInventory`). */
    val supportsNewFileUpload: Boolean get() = hasCapability("NewFileAgentInventory")

    /** Extended Environment (EEP) capability (`ExtEnvironment`). */
    val supportsEnvironmentCap: Boolean get() = hasCapability("ExtEnvironment")

    /** HTTP offline message retrieval (`ReadOfflineMsgs`). */
    val supportsOfflineMsgsCap: Boolean get() = hasCapability("ReadOfflineMsgs")

    /** Second Life 26.5 server-side one-to-one direct message history capabilities. */
    val supportsServerChatHistoryCap: Boolean
        get() = hasCapability(Caps.CAP_PERSISTENT_CHAT_CONVERSATIONS) &&
            hasCapability(Caps.CAP_PERSISTENT_CHAT_HISTORY)

    /** World map layer capability (`MapLayer`). */
    val supportsMapLayerCap: Boolean get() = hasCapability("MapLayer")

    /** Server release notes capability (`ServerReleaseNotes`). */
    val supportsServerReleaseNotes: Boolean get() = hasCapability("ServerReleaseNotes")

    /** Legacy baked texture upload capability (`UploadBakedTexture`). */
    val supportsUploadBakedTexture: Boolean get() = hasCapability("UploadBakedTexture")

    /** OpenSim-only content export flag (`OpenSimExtras["export-supported"]`). */
    val supportsOpenSimExport: Boolean
        get() = platform == GridPlatform.OPENSIM &&
            openSimExtras["export-supported"]?.equals("true", ignoreCase = true) == true

    /**
     * Whether the active region advertises SLua (Luau) script compilation in `SimulatorFeatures`.
     *
     * Recognizes boolean/integer flags (`SLuaEnabled`, `LuauEnabled`, `SluaEnabled`) as well as
     * explicit target/language lists (`ScriptTargets`, `SupportedScriptTargets`, `ScriptLanguages`)
     * containing `"luau"` or `"slua"`. Regions that omit these flags (including OpenSim and
     * legacy Second Life regions) return `false`.
     */
    val supportsSlua: Boolean
        get() {
            if (isTruthyFeatureFlag(simulatorFeatures["SLuaEnabled"]) ||
                isTruthyFeatureFlag(simulatorFeatures["LuauEnabled"]) ||
                isTruthyFeatureFlag(simulatorFeatures["SluaEnabled"])
            ) {
                return true
            }
            val advertisedTargets = advertisedScriptTargets()
            return advertisedTargets.any { it == "luau" || it == "slua" }
        }

    /**
     * Exact wire `target` string expected by `UpdateScriptTask` / `UpdateScriptAgent` when
     * compiling SLua on this region (`"luau"` or `"slua"`), defaulting to `"luau"`.
     */
    val sluaTargetWireValue: String
        get() {
            val explicitTarget = (simulatorFeatures["SLuaTarget"] ?: simulatorFeatures["ScriptTargetSLua"])
                ?.toString()
                ?.trim()
                ?.lowercase(Locale.US)
                ?.takeIf { it.isNotEmpty() }
            if (explicitTarget != null) return explicitTarget

            val advertised = advertisedScriptTargets()
            if ("luau" in advertised) return "luau"
            if ("slua" in advertised) return "slua"
            if (isTruthyFeatureFlag(simulatorFeatures["LuauEnabled"])) return "luau"
            if (isTruthyFeatureFlag(simulatorFeatures["SLuaEnabled"]) ||
                isTruthyFeatureFlag(simulatorFeatures["SluaEnabled"])
            ) {
                return "luau"
            }
            return ScriptTarget.SLUA.wireValue
        }

    /** Script compiler targets supported on this region. */
    val supportedScriptTargets: List<ScriptTarget>
        get() = if (supportsSlua) {
            listOf(ScriptTarget.MONO, ScriptTarget.LSL2, ScriptTarget.SLUA)
        } else {
            listOf(ScriptTarget.MONO, ScriptTarget.LSL2)
        }

    private fun advertisedScriptTargets(): List<String> {
        val listKeys = listOf("ScriptTargets", "SupportedScriptTargets", "ScriptLanguages")
        return listKeys.flatMap { key ->
            simulatorFeatures[key].asLlsdList().orEmpty().mapNotNull { entry ->
                entry?.toString()?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
            }
        }
    }

    private fun isTruthyFeatureFlag(value: Any?): Boolean = when (value) {
        is Boolean -> value
        is Number -> value.toInt() != 0
        is String -> value.trim().equals("true", ignoreCase = true) || value.trim() == "1"
        else -> false
    }

    /** Returns the non-blank capability URL for [name], or null if not granted on this grid. */
    fun capability(name: String): String? = capabilities[name]?.takeIf { it.isNotBlank() }

    /** True when [name] is granted with a non-blank URL on this grid. */
    fun hasCapability(name: String): Boolean = capability(name) != null

    companion object {
        /** Clean baseline profile for [grid] before any simulator capabilities are fetched. */
        fun baselineFor(
            grid: Grid? = null,
            gridCacheKey: String = grid?.let { GridCacheKey.fromGrid(it) } ?: GridCacheKey.DEFAULT,
            platformOverride: GridPlatform? = null,
        ): GridCapabilityProfile {
            val safeKey = GridCacheKey.sanitize(gridCacheKey)
            val resolvedPlatform = platformOverride ?: GridPlatform.detect(grid = grid, gridKey = grid?.key ?: safeKey)
            return GridCapabilityProfile(
                gridCacheKey = safeKey,
                platform = resolvedPlatform,
            )
        }

        /**
         * Build an immutable [GridCapabilityProfile] from fetched capabilities, optional
         * `SimulatorFeatures`, and optional login response metadata, strictly separating
         * OpenSim-only and Second Life-only flags by [GridPlatform].
         */
        fun fromSessionData(
            grid: Grid? = null,
            gridCacheKey: String = grid?.let { GridCacheKey.fromGrid(it) } ?: GridCacheKey.DEFAULT,
            seedCapabilityUrl: String,
            capabilities: Map<String, String>,
            simulatorFeatures: Map<String, Any?>? = null,
            loginRaw: Map<String, Any?>? = null,
            platformOverride: GridPlatform? = null,
        ): GridCapabilityProfile {
            val safeKey = GridCacheKey.sanitize(gridCacheKey)
            val featuresSnapshot = simulatorFeatures?.toMap().orEmpty()
            val resolvedPlatform = platformOverride ?: GridPlatform.detect(
                grid = grid,
                gridKey = grid?.key ?: safeKey,
                loginUrl = grid?.loginUrl,
                simulatorFeatures = featuresSnapshot,
            )
            val cleanCaps = capabilities.entries
                .filter { (k, v) -> k.isNotBlank() && v.isNotBlank() }
                .associate { (k, v) -> k to v }

            // OpenSimExtras belong strictly to OpenSim grids and never bleed into SL/LocalGrid profiles.
            val extrasMap: Map<String, String> = if (resolvedPlatform == GridPlatform.OPENSIM) {
                featuresSnapshot["OpenSimExtras"].asLlsdMap()
                    ?.entries
                    ?.mapNotNull { (k, v) -> v?.toString()?.let { k to it } }
                    ?.toMap()
                    .orEmpty()
            } else {
                emptyMap()
            }

            val limits = GridServerLimits(
                maxAgentGroups = numberToInt(featuresSnapshot["MaxAgentGroups"])
                    ?: numberToInt(loginRaw?.get("max-agent-groups")),
                maxInventoryItemsTransfer = numberToInt(featuresSnapshot["MaxInventoryItemsTransfer"]),
                sayRange = numberToFloat(extrasMap["say-range"])
                    ?: numberToFloat(featuresSnapshot["SayRange"]),
                shoutRange = numberToFloat(extrasMap["shout-range"])
                    ?: numberToFloat(featuresSnapshot["ShoutRange"]),
                whisperRange = numberToFloat(extrasMap["whisper-range"])
                    ?: numberToFloat(featuresSnapshot["WhisperRange"]),
                meshUploadEnabled = (featuresSnapshot["MeshUploadEnabled"] as? Boolean)
                    ?: (featuresSnapshot["MeshRezEnabled"] as? Boolean),
            )

            return GridCapabilityProfile(
                gridCacheKey = safeKey,
                platform = resolvedPlatform,
                seedCapabilityUrl = seedCapabilityUrl.trim(),
                capabilities = cleanCaps,
                simulatorFeatures = featuresSnapshot,
                openSimExtras = extrasMap,
                serverLimits = limits,
            )
        }

        private fun numberToInt(value: Any?): Int? = when (value) {
            is Number -> value.toInt()
            is String -> value.trim().toIntOrNull()
            else -> null
        }

        private fun numberToFloat(value: Any?): Float? = when (value) {
            is Number -> value.toFloat()
            is String -> value.trim().toFloatOrNull()
            else -> null
        }
    }
}

/**
 * Thread-safe, generation-guarded per-grid capability separator.
 *
 * Isolates capability URL maps, seed capability URLs, `SimulatorFeatures`, and derived
 * [GridCapabilityProfile] flags per [GridCacheKey]. Switching grids or clearing the active
 * session bumps a monotonic generation counter so late async capability fetches from a previous
 * grid or region are rejected and can never overwrite the newly active grid's capability state.
 */
class GridCapabilitySeparator(
    initialGrid: Grid? = null,
    initialGridKey: String = initialGrid?.let { GridCacheKey.fromGrid(it) } ?: GridCacheKey.DEFAULT,
) {
    private val lock = Any()
    private val generation = AtomicLong(0L)
    private var activeGrid: Grid? = initialGrid
    private var activeKey: String = GridCacheKey.sanitize(initialGridKey)
    private val profiles = LinkedHashMap<String, GridCapabilityProfile>().apply {
        put(activeKey, GridCapabilityProfile.baselineFor(initialGrid, activeKey))
    }

    /** Active sanitized [GridCacheKey] namespace. */
    fun activeGridKey(): String = synchronized(lock) { activeKey }

    /** Monotonic generation counter incremented on every grid switch or capability reset. */
    fun activeGeneration(): Long = generation.get()

    /** Current active grid's immutable [GridCapabilityProfile]. */
    fun activeProfile(): GridCapabilityProfile = synchronized(lock) {
        profiles[activeKey] ?: GridCapabilityProfile.baselineFor(activeGrid, activeKey)
    }

    /** Current active grid's immutable capability URL map. */
    fun activeCapabilities(): Map<String, String> = activeProfile().capabilities

    /** Snapshot of a specific grid's stored profile, or null if not present. */
    fun profileFor(gridKey: String): GridCapabilityProfile? = synchronized(lock) {
        profiles[GridCacheKey.sanitize(gridKey)]
    }

    /**
     * Switch the active grid namespace to [grid].
     *
     * Bumps the generation counter so any in-flight capability fetches from the prior grid are
     * rejected. When [resetTargetSessionCaps] is true (default), resets the target grid's
     * session-bound capability URLs and seed cap to a clean baseline so stale URLs from an
     * earlier session are never reused.
     */
    fun switchGrid(
        grid: Grid?,
        resetTargetSessionCaps: Boolean = true,
    ): GridCapabilityProfile = synchronized(lock) {
        val targetKey = grid?.let { GridCacheKey.fromGrid(it) } ?: GridCacheKey.DEFAULT
        activeGrid = grid
        activeKey = targetKey
        generation.incrementAndGet()
        val nextProfile = if (resetTargetSessionCaps || !profiles.containsKey(targetKey)) {
            GridCapabilityProfile.baselineFor(grid, targetKey)
        } else {
            profiles.getValue(targetKey)
        }
        profiles[targetKey] = nextProfile
        nextProfile
    }

    /** Switch the active grid namespace by raw [gridKey] and optional [platformOverride]. */
    fun switchGridKey(
        gridKey: String,
        platformOverride: GridPlatform? = null,
        resetTargetSessionCaps: Boolean = true,
    ): GridCapabilityProfile = synchronized(lock) {
        val targetKey = GridCacheKey.sanitize(gridKey)
        activeGrid = null
        activeKey = targetKey
        generation.incrementAndGet()
        val nextProfile = if (resetTargetSessionCaps || !profiles.containsKey(targetKey)) {
            GridCapabilityProfile.baselineFor(
                grid = null,
                gridCacheKey = targetKey,
                platformOverride = platformOverride,
            )
        } else {
            profiles.getValue(targetKey)
        }
        profiles[targetKey] = nextProfile
        nextProfile
    }

    /**
     * Commit newly fetched capabilities and optional `SimulatorFeatures` for [expectedGridKey]
     * and [expectedGeneration].
     *
     * Returns the updated [GridCapabilityProfile], or `null` if the active grid or generation
     * changed while the HTTP request was in flight (preventing cross-grid capability bleed).
     */
    fun updateActiveCapabilities(
        expectedGridKey: String,
        expectedGeneration: Long,
        seedCapabilityUrl: String,
        capabilities: Map<String, String>,
        simulatorFeatures: Map<String, Any?>? = null,
        loginRaw: Map<String, Any?>? = null,
    ): GridCapabilityProfile? = synchronized(lock) {
        val cleanExpected = GridCacheKey.sanitize(expectedGridKey)
        if (activeKey != cleanExpected || generation.get() != expectedGeneration) {
            return null
        }
        val existing = profiles[activeKey]
        val mergedFeatures = simulatorFeatures ?: existing?.simulatorFeatures
        val updated = GridCapabilityProfile.fromSessionData(
            grid = activeGrid,
            gridCacheKey = activeKey,
            seedCapabilityUrl = seedCapabilityUrl,
            capabilities = capabilities,
            simulatorFeatures = mergedFeatures,
            loginRaw = loginRaw,
            platformOverride = if (activeGrid == null && existing != null && existing.platform != GridPlatform.UNKNOWN) {
                existing.platform
            } else {
                null
            },
        )
        profiles[activeKey] = updated
        updated
    }

    /**
     * Update only `SimulatorFeatures` for [expectedGridKey] and [expectedGeneration] (for example,
     * after a deferred `SimulatorFeatures` capability GET completes). Returns null if stale.
     */
    fun updateSimulatorFeatures(
        expectedGridKey: String,
        expectedGeneration: Long,
        simulatorFeatures: Map<String, Any?>,
        loginRaw: Map<String, Any?>? = null,
    ): GridCapabilityProfile? = synchronized(lock) {
        val cleanExpected = GridCacheKey.sanitize(expectedGridKey)
        if (activeKey != cleanExpected || generation.get() != expectedGeneration) {
            return null
        }
        val existing = profiles[activeKey] ?: GridCapabilityProfile.baselineFor(activeGrid, activeKey)
        val updated = GridCapabilityProfile.fromSessionData(
            grid = activeGrid,
            gridCacheKey = activeKey,
            seedCapabilityUrl = existing.seedCapabilityUrl,
            capabilities = existing.capabilities,
            simulatorFeatures = simulatorFeatures,
            loginRaw = loginRaw,
            platformOverride = if (activeGrid == null && existing.platform != GridPlatform.UNKNOWN) {
                existing.platform
            } else {
                null
            },
        )
        profiles[activeKey] = updated
        updated
    }

    /** Reset the active grid's session capabilities and bump generation (e.g. on region change or teardown). */
    fun clearActiveCapabilities(): GridCapabilityProfile = synchronized(lock) {
        generation.incrementAndGet()
        val existingPlatform = profiles[activeKey]?.platform
        val baseline = GridCapabilityProfile.baselineFor(
            grid = activeGrid,
            gridCacheKey = activeKey,
            platformOverride = if (activeGrid == null) existingPlatform else null,
        )
        profiles[activeKey] = baseline
        baseline
    }

    /** Remove stored capability state for a single [gridKey]. */
    fun clearGrid(gridKey: String) = synchronized(lock) {
        val clean = GridCacheKey.sanitize(gridKey)
        if (clean == activeKey) {
            generation.incrementAndGet()
            profiles[activeKey] = GridCapabilityProfile.baselineFor(activeGrid, activeKey)
        } else {
            profiles.remove(clean)
        }
    }

    /** Clear all per-grid capability profiles and reset the active grid to its clean baseline. */
    fun clearAll() = synchronized(lock) {
        generation.incrementAndGet()
        profiles.clear()
        profiles[activeKey] = GridCapabilityProfile.baselineFor(activeGrid, activeKey)
    }
}
