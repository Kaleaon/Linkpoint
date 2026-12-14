package app.linkpoint.viewer

import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import app.linkpoint.core.BackgroundPowerProfile
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.TransportRecoveryTrigger
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.AvatarPrefetchHooks
import app.linkpoint.core.cache.BackgroundAssetCacheEngine
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.CacheOverview
import app.linkpoint.core.cache.CachingHttp
import app.linkpoint.core.cache.DiskSpacePolicy
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.cache.PurgeResult
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.core.diagnostics.DrawnFaceDiagnostics
import app.linkpoint.core.diagnostics.MeshAssetDiagnostics
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.diagnostics.SceneDiagnosticLabel
import app.linkpoint.core.diagnostics.SceneDiagnosticsAnalyzer
import app.linkpoint.core.diagnostics.SceneDiagnosticsFormatter
import app.linkpoint.core.diagnostics.SceneDiagnosticsSnapshot
import app.linkpoint.core.diagnostics.SceneMeshScanSummary
import app.linkpoint.core.diagnostics.SceneObjectCategory
import app.linkpoint.core.diagnostics.SceneObjectDiagnostics
import app.linkpoint.core.env.AuroraRenderSettings
import app.linkpoint.core.env.EnvironmentSerializer
import app.linkpoint.core.env.ParsedEnvironmentSettings
import app.linkpoint.core.env.WeatherPreset
import app.linkpoint.core.env.WeatherSettings
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TextureMemoryTier
import app.linkpoint.core.login.DestinationKind
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.GridInfoClient
import app.linkpoint.core.login.GridLiveInfo
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginFailure
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mcp.McpAccessScope
import app.linkpoint.core.mcp.McpApprovalChoice
import app.linkpoint.core.mcp.McpExecutionResult
import app.linkpoint.core.mcp.McpPermissionProfile
import app.linkpoint.core.mcp.McpPolicyController
import app.linkpoint.core.mcp.McpToolPermission
import app.linkpoint.core.mcp.QuickRoutine
import app.linkpoint.core.mcp.QuickRoutineRunner
import app.linkpoint.core.mcp.QuickRoutineStatus
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.LoadUrlValidationResult
import app.linkpoint.core.model.LoadUrlValidator
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.TaskInventoryItem
import app.linkpoint.core.model.TaskInventoryLoadState
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.model.TeleportHistoryFilter
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.AutoReconnectController
import app.linkpoint.core.net.AutoReconnectState
import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.ErrorRecoveryManager
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.NetworkMonitor
import app.linkpoint.core.net.ReconnectAttemptResult
import app.linkpoint.core.scene.AnimFetcher
import app.linkpoint.core.scene.AssetBlacklistEntry
import app.linkpoint.core.scene.AssetBlacklistSnapshot
import app.linkpoint.core.scene.AssetBlacklistStore
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.AvatarPoseState
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.core.scene.AvatarRenderOverride
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraSnapAngle
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.LegacyMaterialFetcher
import app.linkpoint.core.scene.MaterialFetcher
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.MiniMapState
import app.linkpoint.core.scene.PosePreset
import app.linkpoint.core.scene.PredictivePreloadTelemetry
import app.linkpoint.core.scene.PredictiveTexturePreloader
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SavedLookPreset
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaypointTarget
import app.linkpoint.core.scene.WorldBeacon
import app.linkpoint.core.tools.AoAnimEntry
import app.linkpoint.core.tools.AoProfile
import app.linkpoint.core.tools.AoRuntimeState
import app.linkpoint.core.tools.AoSet
import app.linkpoint.core.tools.AoSlot
import app.linkpoint.core.tools.ClientAoController
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.LovenseApiResult
import app.linkpoint.core.tools.LovenseConfig
import app.linkpoint.core.tools.LovenseStatusSnapshot
import app.linkpoint.core.tools.PresenceConfig
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.tools.RlvaEngine
import app.linkpoint.core.tools.RlvaOwnerVerificationMode
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.core.tools.ZhaoAoImportResult
import app.linkpoint.core.tools.ZhaoAoNotecardParser
import app.linkpoint.core.voice.VoiceProcessingSettings
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.core.worlds.LocalWorldSession
import app.linkpoint.core.worlds.PlanetParams
import app.linkpoint.core.worlds.WorldSession
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import app.linkpoint.viewer.audio.AudioSettings
import app.linkpoint.viewer.audio.LocalUiSounds
import app.linkpoint.viewer.audio.ParcelAudioPlayer
import app.linkpoint.viewer.audio.SoundController
import app.linkpoint.viewer.audio.UiSoundEffect
import app.linkpoint.viewer.audio.UiSoundPolicy
import app.linkpoint.viewer.data.AvatarOverrideCodec
import app.linkpoint.viewer.data.CachedFavoriteLandmark
import app.linkpoint.viewer.data.CameraBookmarkCodec
import app.linkpoint.viewer.data.ChatHistoryHydrator
import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.data.HudOverlayLayoutSettings
import app.linkpoint.viewer.data.HudOverlayPaddingPreset
import app.linkpoint.viewer.data.JoystickHorizontalMode
import app.linkpoint.viewer.data.MovementControlStyle
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.SavedAccountProfile
import app.linkpoint.viewer.data.SettingsBackupCodec
import app.linkpoint.viewer.data.SettingsBackupDocument
import app.linkpoint.viewer.data.SettingsCategory
import app.linkpoint.viewer.data.SettingsImportResult
import app.linkpoint.viewer.data.SettingsRollbackSnapshot
import app.linkpoint.viewer.data.StreamingCacheController
import app.linkpoint.viewer.data.ThumbstickPlacement
import app.linkpoint.viewer.diagnostics.AutoBugReporter
import app.linkpoint.viewer.input.InputConfig
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.layout.LayoutPackStateController
import app.linkpoint.viewer.layout.LpLayoutPackSwitcher
import app.linkpoint.viewer.layout.LpLayoutState
import app.linkpoint.viewer.locale.AppLanguages
import app.linkpoint.viewer.locale.AppLocaleController
import app.linkpoint.viewer.net.AndroidConnectivityObserver
import app.linkpoint.viewer.net.NetworkHandoverCoordinator
import app.linkpoint.viewer.net.OkHttpViewerHttp
import app.linkpoint.viewer.security.BiometricGatePolicy
import app.linkpoint.viewer.theme.LayoutPack
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.AppearanceDraftController
import app.linkpoint.viewer.ui.PaymentTarget
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.update.UpdateController
import app.linkpoint.viewer.voice.AndroidWebRtcVoiceEngine
import app.linkpoint.viewer.voice.IncomingCallRingtoneController
import app.linkpoint.viewer.voice.VoiceCallNotifications
import app.linkpoint.viewer.world.ActiveRenderEngineRegistry
import app.linkpoint.viewer.world.AntiAliasingMode
import app.linkpoint.viewer.world.CapturedSnapshot
import app.linkpoint.viewer.world.FilamentGraphicsApi
import app.linkpoint.viewer.world.FrameRateCap
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.GraphicsQualitySnapshot
import app.linkpoint.viewer.world.MobileMaterialCompiler
import app.linkpoint.viewer.world.RenderBackendProbe
import app.linkpoint.viewer.world.RenderBackendStatus
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.SavedGraphicsPreset
import app.linkpoint.viewer.world.SavedGraphicsPresetCodec
import app.linkpoint.viewer.world.SnapshotCapture
import app.linkpoint.viewer.world.SsaoQuality
import app.linkpoint.viewer.world.VSyncMode
import app.linkpoint.viewer.world.WorldRenderEngine
import app.linkpoint.viewer.world.WorldStats
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import java.util.UUID
import kotlin.random.Random

/**
 * Bounded exponential backoff with randomized jitter (3s base, doubling up to 60s, +/-20% jitter
 * across 10 attempts) and immediate wake on connectivity restoration or network handover.
 */
internal object ReconnectBackoff {
    const val MAX_ATTEMPTS = 10
    const val BASE_DELAY_MS = 3_000L
    const val MAX_DELAY_MS = 60_000L
    const val JITTER_FRACTION = 0.20

    fun computeDelayMs(attempt: Int, randomUnit: Double = Random.nextDouble()): Long {
        val safeAttempt = attempt.coerceIn(0, 20)
        val raw = BASE_DELAY_MS * (1L shl safeAttempt)
        val capped = raw.coerceAtMost(MAX_DELAY_MS)
        val clampedUnit = randomUnit.coerceIn(0.0, 1.0)
        val factor = (1.0 - JITTER_FRACTION) + (2.0 * JITTER_FRACTION * clampedUnit)
        return (capped * factor).toLong().coerceAtLeast(1L)
    }

    /**
     * Suspends for up to [delayMs], returning early if [wakeSignal] emits or
     * [networkMonitor.networkGeneration] advances while online.
     *
     * @return `true` if woken early by connectivity recovery/handover, `false` if the delay elapsed.
     */
    suspend fun awaitBackoffOrWake(
        delayMs: Long,
        networkMonitor: NetworkMonitor,
        wakeSignal: Flow<Unit>,
    ): Boolean {
        if (delayMs <= 0L) return false
        val startGen = networkMonitor.networkGeneration.value
        val woken = withTimeoutOrNull(delayMs) {
            merge(
                wakeSignal,
                networkMonitor.networkGeneration
                    .filter { it > startGen && networkMonitor.isOnline.value }
                    .map { Unit },
            ).first()
            true
        }
        return woken == true
    }
}

internal const val LOCAL_GRID_START_TIMEOUT_MS = 10_000L

internal suspend fun ensureLocalGridReady(
    statusFlow: StateFlow<LocalGridStatus> = LocalGridRuntime.status,
    timeoutMs: Long = LOCAL_GRID_START_TIMEOUT_MS,
    startLocalGrid: () -> Unit,
): LocalGridStatus {
    val current = statusFlow.value
    if (current is LocalGridStatus.Hosting) return current
    if (current is LocalGridStatus.Stopped || current is LocalGridStatus.Failed) {
        startLocalGrid()
    }
    return withTimeoutOrNull(timeoutMs) {
        statusFlow.first { it is LocalGridStatus.Hosting || it is LocalGridStatus.Failed }
    } ?: LocalGridStatus.Failed(
        "Local region simulator did not start within ${timeoutMs / 1000} seconds.",
    )
}

internal data class ResolvedLoginTarget(
    val grid: Grid,
    val password: String,
)

internal fun resolveLocalLoginTarget(
    grid: Grid,
    enteredPassword: String,
    readyStatus: LocalGridStatus?,
    activeSecret: String?,
): ResolvedLoginTarget {
    if (grid.key != Grid.LOCAL.key) {
        return ResolvedLoginTarget(grid = grid, password = enteredPassword)
    }
    val hosting = readyStatus as? LocalGridStatus.Hosting
    val effectiveGrid = if (hosting != null) grid.copy(loginUrl = hosting.loginUrl) else grid
    val effectivePassword = if (hosting != null) activeSecret ?: enteredPassword else enteredPassword
    return ResolvedLoginTarget(grid = effectiveGrid, password = effectivePassword)
}

/** What the login screen shows after an attempt. */
sealed class LoginUi {
    data object Idle : LoginUi()
    data object Working : LoginUi()
    data class NeedsMfa(val message: String, val rejectedCode: Boolean = false) : LoginUi()
    data class Failed(val message: String, val code: String = "login_failed") : LoginUi()
}

/**
 * Process-local in-memory login form credential draft preserved across Activity recreation
 * (such as runtime language changes) without writing plaintext passwords to Android
 * `savedInstanceState` bundles or `Prefs`.
 */
data class LoginFormDraft(
    val accountKey: String = "",
    val password: String = "",
    val passwordVisible: Boolean = false,
    val passwordEditedManually: Boolean = false,
    val unlockedAccountKey: String? = null,
) {
    fun matchesAccount(currentAccountKey: String): Boolean = accountKey.isNotEmpty() && accountKey == currentAccountKey

    fun hasRestorableState(): Boolean = password.isNotEmpty() || passwordVisible || passwordEditedManually || unlockedAccountKey != null
}

/** Persistent post-disconnect alert shown on [app.linkpoint.viewer.ui.LoginScreen] after an unexpected drop. */
data class DisconnectNotice(
    val reason: String,
    val regionName: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
) {
    fun formattedDetail(): String {
        val cleanReason = reason.trim().ifBlank { "The simulator stopped responding" }.trimEnd('.')
        val cleanRegion = regionName?.trim()?.takeIf { it.isNotBlank() }
        return if (cleanRegion != null && !cleanReason.contains(cleanRegion, ignoreCase = true)) {
            "$cleanReason in $cleanRegion."
        } else {
            "$cleanReason."
        }
    }
}

/** One sub-view entry inside a screen's CSUB sub-view list. */
data class SubViewEntry(
    val id: String,
    val label: String,
    val shortLabel: String = label,
    val code: String = "",
)

/**
 * Shared sub-view registry (`CSUB`) driving both indented LCARS spine sub-segments
 * and [app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar] across all
 * 17 [app.linkpoint.viewer.theme.NavChrome] layout packs without desynchronization.
 */
class ScreenSubViewRegistry(
    private val definitions: Map<String, List<SubViewEntry>> = CSUB,
) {
    private val _activeSubViews = MutableStateFlow(defaultSelections(definitions))
    val activeSubViews: StateFlow<Map<String, String>> = _activeSubViews.asStateFlow()

    fun entriesFor(screenKey: String): List<SubViewEntry> = definitions[screenKey.uppercase()].orEmpty()

    fun activeSubView(screenKey: String): String {
        val key = screenKey.uppercase()
        val entries = definitions[key].orEmpty()
        val current = _activeSubViews.value[key]
        if (current != null && (entries.isEmpty() || entries.any { it.id == current })) {
            return current
        }
        return entries.firstOrNull()?.id.orEmpty()
    }

    fun select(screenKey: String, subViewId: String) {
        val key = screenKey.uppercase()
        val entries = definitions[key]
        if (entries != null && entries.none { it.id == subViewId }) return
        _activeSubViews.update { current ->
            if (current[key] == subViewId) current else current + (key to subViewId)
        }
    }

    fun reset() {
        _activeSubViews.value = defaultSelections(definitions)
    }

    companion object {
        const val SCREEN_WORLD = "WORLD"
        const val SCREEN_CHAT = "CHAT"
        const val SCREEN_PEOPLE = "PEOPLE"
        const val SCREEN_RADAR = "RADAR"
        const val SCREEN_MAP = "MAP"
        const val SCREEN_INVENTORY = "INVENTORY"
        const val SCREEN_PROFILE = "PROFILE"
        const val SCREEN_GROUPS = "GROUPS"
        const val SCREEN_NOTICES = "NOTICES"
        const val SCREEN_TELEPORT = "TELEPORT"
        const val SCREEN_SETTINGS = "SETTINGS"
        const val SCREEN_CACHE = "CACHE"
        const val SCREEN_DIAGNOSTICS = "DIAGNOSTICS"
        const val SCREEN_OUTFITS = "OUTFITS"
        const val SCREEN_OBJECTS = "OBJECTS"
        const val SCREEN_PARCEL = "PARCEL"
        const val SCREEN_TRANSACTIONS = "TRANSACTIONS"
        const val SCREEN_MUTE_LIST = "MUTE_LIST"
        const val SCREEN_OFFLINE_GRID = "OFFLINE_GRID"
        const val SCREEN_GRID_CONSOLE = "GRID_CONSOLE"
        const val SCREEN_SEARCH = "SEARCH"
        const val SCREEN_BUILD = "BUILD"

        /** All 21 canonical screen keys matching `CSUB` in linkpoint-design `constants.js`. */
        val CANONICAL_SCREENS: Set<String> = linkedSetOf(
            SCREEN_WORLD,
            SCREEN_CHAT,
            SCREEN_PEOPLE,
            SCREEN_RADAR,
            SCREEN_MAP,
            SCREEN_INVENTORY,
            SCREEN_PROFILE,
            SCREEN_GROUPS,
            SCREEN_NOTICES,
            SCREEN_TELEPORT,
            SCREEN_SETTINGS,
            SCREEN_CACHE,
            SCREEN_DIAGNOSTICS,
            SCREEN_OUTFITS,
            SCREEN_OBJECTS,
            SCREEN_PARCEL,
            SCREEN_TRANSACTIONS,
            SCREEN_MUTE_LIST,
            SCREEN_OFFLINE_GRID,
            SCREEN_GRID_CONSOLE,
            SCREEN_SEARCH,
        )

        /**
         * Subset of [CSUB] keys whose active screens read `host.subViews.activeSubViews` and rely
         * on shell-hosted or split-cockpit-hosted sub-view navigation. Self-managed overlays and
         * non-shell-hosted keys (`WORLD`, `BUILD`, `PROFILE`, `NOTICES`, `CACHE`) are excluded.
         */
        val LIVE_SHELL_SCREENS: Set<String> = linkedSetOf(
            SCREEN_CHAT,
            SCREEN_PEOPLE,
            SCREEN_RADAR,
            SCREEN_GROUPS,
            SCREEN_MAP,
            SCREEN_INVENTORY,
            SCREEN_OUTFITS,
            SCREEN_OBJECTS,
            SCREEN_PARCEL,
            SCREEN_TRANSACTIONS,
            SCREEN_MUTE_LIST,
            SCREEN_SEARCH,
            SCREEN_TELEPORT,
            SCREEN_SETTINGS,
            SCREEN_DIAGNOSTICS,
            SCREEN_OFFLINE_GRID,
            SCREEN_GRID_CONSOLE,
        )

        /** Returns true when [screenKey] has an active screen consumer for shell/cockpit sub-views. */
        fun hasLiveShellConsumer(screenKey: String?): Boolean = screenKey != null && screenKey.uppercase() in LIVE_SHELL_SCREENS

        /** Canonical screen-to-sub-view table (`CSUB`) shared across all layout packs. */
        val CSUB: Map<String, List<SubViewEntry>> = linkedMapOf(
            SCREEN_WORLD to listOf(
                SubViewEntry(id = "cam", label = "Camera", shortLabel = "CAM", code = "01"),
                SubViewEntry(id = "gfx", label = "Graphics", shortLabel = "GFX", code = "02"),
            ),
            SCREEN_CHAT to listOf(
                SubViewEntry(id = "local", label = "Local", shortLabel = "LOC", code = "01"),
                SubViewEntry(id = "im", label = "Messages", shortLabel = "IM", code = "02"),
                SubViewEntry(id = "group", label = "Groups", shortLabel = "GRP", code = "03"),
            ),
            SCREEN_PEOPLE to listOf(
                SubViewEntry(id = "all", label = "All Friends", shortLabel = "ALL", code = "01"),
                SubViewEntry(id = "online", label = "Online", shortLabel = "ONL", code = "02"),
                SubViewEntry(id = "offline", label = "Offline", shortLabel = "OFF", code = "03"),
            ),
            SCREEN_RADAR to listOf(
                SubViewEntry(id = "avatar", label = "Avatar", shortLabel = "AVATAR", code = "01"),
                SubViewEntry(id = "object", label = "Object", shortLabel = "OBJECT", code = "02"),
            ),
            SCREEN_MAP to listOf(
                SubViewEntry(id = "world", label = "World", shortLabel = "WORLD", code = "01"),
                SubViewEntry(id = "mini", label = "Mini", shortLabel = "MINI", code = "02"),
            ),
            SCREEN_INVENTORY to listOf(
                SubViewEntry(id = "all", label = "All", shortLabel = "ALL", code = "01"),
                SubViewEntry(id = "recent", label = "Recent", shortLabel = "RECENT", code = "02"),
                SubViewEntry(id = "worn", label = "Worn", shortLabel = "WORN", code = "03"),
                SubViewEntry(id = "inbox", label = "Inbox", shortLabel = "INBOX", code = "04"),
            ),
            SCREEN_PROFILE to listOf(
                SubViewEntry(id = "2nd_life", label = "2nd Life", shortLabel = "2ND LIFE", code = "01"),
                SubViewEntry(id = "picks", label = "Picks", shortLabel = "PICKS", code = "02"),
            ),
            SCREEN_GROUPS to listOf(
                SubViewEntry(id = "groups", label = "Groups", shortLabel = "GROUPS", code = "01"),
                SubViewEntry(id = "roles", label = "Roles", shortLabel = "ROLES", code = "02"),
            ),
            SCREEN_NOTICES to listOf(
                SubViewEntry(id = "im", label = "IM", shortLabel = "IM", code = "01"),
                SubViewEntry(id = "system", label = "System", shortLabel = "SYSTEM", code = "02"),
            ),
            SCREEN_TELEPORT to listOf(
                SubViewEntry(id = "landmark", label = "Landmark", shortLabel = "LANDMARK", code = "01"),
                SubViewEntry(id = "history", label = "History", shortLabel = "HISTORY", code = "02"),
            ),
            SCREEN_SETTINGS to listOf(
                SubViewEntry(id = "prefs", label = "Prefs", shortLabel = "PREFS", code = "01"),
                SubViewEntry(id = "cache", label = "Cache", shortLabel = "CACHE", code = "02"),
            ),
            SCREEN_CACHE to listOf(
                SubViewEntry(id = "prefs", label = "Prefs", shortLabel = "PREFS", code = "01"),
                SubViewEntry(id = "cache", label = "Cache", shortLabel = "CACHE", code = "02"),
            ),
            SCREEN_DIAGNOSTICS to listOf(
                SubViewEntry(id = "agni", label = "Agni", shortLabel = "AGNI", code = "01"),
                SubViewEntry(id = "aditi", label = "Aditi", shortLabel = "ADITI", code = "02"),
            ),
            SCREEN_OUTFITS to listOf(
                SubViewEntry(id = "outfits", label = "Outfits", shortLabel = "WORN", code = "01"),
                SubViewEntry(id = "appearance", label = "Appearance", shortLabel = "APP", code = "02"),
            ),
            SCREEN_OBJECTS to listOf(
                SubViewEntry(id = "nearby", label = "Nearby", shortLabel = "NEARBY", code = "01"),
                SubViewEntry(id = "inspect", label = "Inspect", shortLabel = "INSPECT", code = "02"),
            ),
            SCREEN_PARCEL to listOf(
                SubViewEntry(id = "general", label = "General", shortLabel = "GEN", code = "01"),
                SubViewEntry(id = "permissions", label = "Permissions", shortLabel = "PERM", code = "02"),
                SubViewEntry(id = "objects", label = "Objects", shortLabel = "OBJ", code = "03"),
                SubViewEntry(id = "access", label = "Access", shortLabel = "ACC", code = "04"),
                SubViewEntry(id = "terraform", label = "Terraform", shortLabel = "LAND", code = "05"),
                SubViewEntry(id = "estate", label = "Estate", shortLabel = "EST", code = "06"),
            ),
            SCREEN_TRANSACTIONS to listOf(
                SubViewEntry(id = "all", label = "All", shortLabel = "ALL", code = "01"),
                SubViewEntry(id = "payments", label = "Payments", shortLabel = "PAYMENTS", code = "02"),
                SubViewEntry(id = "receipts", label = "Receipts", shortLabel = "RECEIPTS", code = "03"),
            ),
            SCREEN_MUTE_LIST to listOf(
                SubViewEntry(id = "all", label = "All", shortLabel = "ALL", code = "01"),
                SubViewEntry(id = "residents", label = "Residents", shortLabel = "RES", code = "02"),
                SubViewEntry(id = "objects", label = "Objects", shortLabel = "OBJ", code = "03"),
            ),
            SCREEN_OFFLINE_GRID to listOf(
                SubViewEntry(id = "status", label = "Status", shortLabel = "STATUS", code = "01"),
                SubViewEntry(id = "account", label = "Account", shortLabel = "ACCOUNT", code = "02"),
                SubViewEntry(id = "oar", label = "OAR", shortLabel = "OAR", code = "03"),
                SubViewEntry(id = "assets", label = "Assets", shortLabel = "ASSETS", code = "04"),
                SubViewEntry(id = "cache", label = "Cache", shortLabel = "CACHE", code = "05"),
            ),
            SCREEN_GRID_CONSOLE to listOf(
                SubViewEntry(id = "all", label = "All", shortLabel = "ALL", code = "01"),
                SubViewEntry(id = "errors", label = "Errors", shortLabel = "ERRORS", code = "02"),
            ),
            SCREEN_SEARCH to listOf(
                SubViewEntry(id = "places", label = "Places", shortLabel = "PLC", code = "01"),
                SubViewEntry(id = "land_sales", label = "Land Sales", shortLabel = "LAND", code = "02"),
                SubViewEntry(id = "events", label = "Events", shortLabel = "EVT", code = "03"),
                SubViewEntry(id = "groups", label = "Groups", shortLabel = "GRP", code = "04"),
                SubViewEntry(id = "people", label = "People", shortLabel = "PPL", code = "05"),
                SubViewEntry(id = "classifieds", label = "Classifieds", shortLabel = "ADS", code = "06"),
            ),
            SCREEN_BUILD to listOf(
                SubViewEntry(id = "create", label = "Create", shortLabel = "NEW", code = "01"),
                SubViewEntry(id = "object", label = "Object", shortLabel = "OBJ", code = "02"),
                SubViewEntry(id = "permissions", label = "Perms", shortLabel = "PRM", code = "03"),
                SubViewEntry(id = "shape", label = "Shape", shortLabel = "SHP", code = "04"),
                SubViewEntry(id = "texture", label = "Texture", shortLabel = "TEX", code = "05"),
                SubViewEntry(id = "contents", label = "Contents", shortLabel = "CNT", code = "06"),
            ),
        )

        private fun defaultSelections(
            definitions: Map<String, List<SubViewEntry>>,
        ): Map<String, String> = definitions.mapNotNull { (screen, entries) ->
            entries.firstOrNull()?.let { screen to it.id }
        }.toMap()
    }
}

/** Progress state for the Inventory boxed-object Quick Unpacker flow. */
sealed class UnpackProgressState {
    data object Idle : UnpackProgressState()
    data class Working(val itemName: String, val stepLabel: String) : UnpackProgressState()
    data class Done(val itemName: String, val summary: String) : UnpackProgressState()
    data class Unconfirmed(
        val itemName: String,
        val reason: String,
        val boxLocalId: Long,
        val hasNoCopyContents: Boolean = false,
    ) : UnpackProgressState()
    data class Error(val itemName: String, val reason: String) : UnpackProgressState()
}

/** Hoisted Phototools / Quick-Prefs EEP sky preset and sun orientation state. */
data class PhototoolsSkyState(
    val activePreset: String = "Region",
    val sunAzimuthDeg: Float = 45f,
    val sunElevationDeg: Float = 55f,
    val activeAssetId: UUID? = null,
)

/**
 * Application-scoped owner of the live session, so a rotation or a backgrounded activity does not
 * drop the connection. A foreground service keeps the process alive while logged in.
 */
class ViewerHost(
    private val app: Application,
    val prefs: Prefs = Prefs(app),
    val bugReporter: AutoBugReporter = AutoBugReporter(app, prefs),
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + bugReporter.coroutineExceptionHandler)
    val deviceTier: DeviceTier
        get() = prefs.deviceTierDefaults.tier
    val recommendedGraphicsPreset: GraphicsPreset
        get() = GraphicsPreset.byKey(prefs.deviceTierDefaults.recommendedGraphicsPresetKey)
    val networkMonitor = BasicNetworkMonitor()
    private val connectivityObserver = AndroidConnectivityObserver(app, networkMonitor)
    val errorRecoveryManager = ErrorRecoveryManager(networkMonitor, scope)

    /** GitHub-release self-updater: launch popup + the Settings manual check. */
    val updates: UpdateController by lazy { UpdateController(app, prefs, scope) }
    private val activeEndpointPolicy = java.util.concurrent.atomic.AtomicReference(EndpointPolicy.PUBLIC_ONLY)
    private val endpointPolicy = EndpointPolicy.dynamic { activeEndpointPolicy.get() }
    private val http: Http = OkHttpViewerHttp(endpointPolicy = endpointPolicy)

    internal fun endpointPolicyForGrid(grid: Grid): EndpointPolicy = if (grid.key == Grid.LOCAL.key || (grid.isCustom && EndpointPolicy.isExplicitLocalUrl(grid.loginUrl))) {
        EndpointPolicy.ALLOW_LOCAL
    } else {
        EndpointPolicy.PUBLIC_ONLY
    }
    val hasExternalCacheDir: Boolean get() = app.externalCacheDir != null
    private fun resolveCacheRoot(external: Boolean): File {
        val base = if (external) (app.externalCacheDir ?: app.cacheDir) else app.cacheDir
        return File(base, "linkpoint_cache").apply { mkdirs() }
    }

    private val initialGrid: Grid = Grid.byKey(prefs.gridKey, prefs.loadCustomGrids())
    private val initialGridCacheKey: String = GridCacheKey.fromGrid(initialGrid).also {
        prefs.activeGridCacheKey = it
    }

    private var streamingCacheRef: StreamingCacheController? = null
    private var parcelAudioRef: ParcelAudioPlayer? = null

    val caches: AssetCacheManager = AssetCacheManager(
        initialRootDir = resolveCacheRoot(prefs.cacheLocationExternal),
        initialTotalLimitBytes = prefs.cacheTotalLimitMb.toLong() * AssetCacheManager.BYTES_PER_MIB,
        initialPolicy = DiskSpacePolicy(
            minFreeDiskBytes = prefs.cacheMinFreeDiskMb.toLong() * AssetCacheManager.BYTES_PER_MIB,
            autoPurgeEnabled = prefs.cacheAutoPurgeEnabled,
        ),
        externalBytesProvider = { bucket ->
            val sc = streamingCacheRef
            if (sc == null) {
                0L
            } else {
                when (bucket) {
                    CacheBucket.STREAMING -> sc.streamingBytesUsed()
                    CacheBucket.DOWNLOADS -> sc.downloadsExtraBytesUsed()
                    else -> 0L
                }
            }
        },
        externalClearer = { bucket ->
            val sc = streamingCacheRef
            if (sc != null) {
                when (bucket) {
                    CacheBucket.STREAMING -> sc.clearStreamingCache()
                    CacheBucket.DOWNLOADS -> sc.clearDownloadsExtraCache()
                    else -> Unit
                }
            }
        },
        externalReclaimer = { bucket, bytesToFree ->
            val sc = streamingCacheRef
            if (sc == null || bytesToFree <= 0L) {
                PurgeResult()
            } else {
                when (bucket) {
                    CacheBucket.DOWNLOADS -> sc.reclaimDownloadsExtraBytes(bytesToFree)
                    CacheBucket.STREAMING -> sc.reclaimStreamingBytes(bytesToFree)
                    else -> PurgeResult()
                }
            }
        },
        freeSpaceProvider = { dir ->
            var target: File? = dir
            while (target != null && !target.exists()) target = target.parentFile
            val resolved = target ?: app.cacheDir
            runCatching {
                val sm = app.getSystemService(android.os.storage.StorageManager::class.java)
                if (sm != null) {
                    sm.getAllocatableBytes(sm.getUuidForPath(resolved))
                } else {
                    StatFs(resolved.absolutePath).availableBytes
                }
            }.getOrElse {
                runCatching { StatFs(resolved.absolutePath).availableBytes }.getOrDefault(0L)
            }
        },
        initialGridKey = initialGridCacheKey,
        initialBucketEnabled = CacheBucket.entries.associateWith { prefs.isCacheBucketEnabled(it) },
        eagerScan = false,
    )

    /** Active per-grid cache namespace key (`<cacheRoot>/grids/<key>`). */
    val activeGridCacheKey = MutableStateFlow(caches.activeGridKey())

    /** Display label of the grid whose cache namespace is currently active. */
    val activeGridDisplayLabel = MutableStateFlow(initialGrid.label)

    val streamingCache: StreamingCacheController = StreamingCacheController(
        context = app,
        initialRootDir = caches.rootDirectory(),
        initialStreamingLimitBytes = caches.bucketLimitBytes(CacheBucket.STREAMING),
        initialDownloadsLimitBytes = caches.bucketLimitBytes(CacheBucket.DOWNLOADS),
        initialStreamingEnabled = prefs.isCacheBucketEnabled(CacheBucket.STREAMING),
        initialDownloadsEnabled = prefs.isCacheBucketEnabled(CacheBucket.DOWNLOADS),
        isMediaSessionActive = { parcelAudioRef?.state?.value?.isAnyStreamActive == true },
    ).also { streamingCacheRef = it }

    /** Cached HTTP GET client for general asset/tile/download traffic. */
    val cachingHttp: Http = CachingHttp(http, caches.downloads)
    val cacheOverview = MutableStateFlow(caches.initialOverview())
    val cacheTotalLimitMb = MutableStateFlow(prefs.cacheTotalLimitMb)
    val cacheAutoPurgeEnabled = MutableStateFlow(prefs.cacheAutoPurgeEnabled)
    val cacheMinFreeDiskMb = MutableStateFlow(prefs.cacheMinFreeDiskMb)

    /** Background write-behind, disk-space auto-purge, glTF caching & avatar prefetch engine. */
    val backgroundCache = BackgroundAssetCacheEngine(
        cacheManager = caches,
        scope = scope,
        onOverviewChanged = { overview -> cacheOverview.value = overview },
    )
    val backgroundCacheTelemetry = backgroundCache.telemetry
    val savedPasswordCount = MutableStateFlow(prefs.savedPasswordCount())
    val biometricPaymentConfirmEnabled = MutableStateFlow(prefs.biometricPaymentConfirmEnabled)
    val biometricPaymentThresholdLinden = MutableStateFlow(prefs.biometricPaymentThresholdLinden)
    val biometricSavedAccountUnlockEnabled = MutableStateFlow(prefs.biometricSavedAccountUnlockEnabled)

    fun setBiometricPaymentConfirmEnabled(enabled: Boolean) {
        prefs.biometricPaymentConfirmEnabled = enabled
        biometricPaymentConfirmEnabled.value = enabled
    }

    fun setBiometricPaymentThresholdLinden(threshold: Int) {
        val clamped = BiometricGatePolicy.clampThreshold(threshold)
        prefs.biometricPaymentThresholdLinden = clamped
        biometricPaymentThresholdLinden.value = clamped
    }

    fun setBiometricSavedAccountUnlockEnabled(enabled: Boolean) {
        prefs.biometricSavedAccountUnlockEnabled = enabled
        biometricSavedAccountUnlockEnabled.value = enabled
    }
    val session = ViewerSession(
        http, scope,
        parcelMediaAutoPlayEnabled = { prefs.mediaAutoPlayEnable },
        tentativeAutoPlay = { prefs.mediaTentativeAutoPlay },
        muteCacheStore = prefs.muteCacheStore,
        notificationStore = prefs.notificationStore,
        assetDiskCache = caches.meshesAssets,
        textureDiskCache = caches.textures,
        networkMonitor = networkMonitor,
        errorRecoveryManager = errorRecoveryManager,
        monotonicClock = SystemClock::elapsedRealtime,
        endpointPolicy = endpointPolicy,
        initialDisplayNameFormat = prefs.displayNameFormat,
    )

    /** Shared appearance draft state hoisted across AppearanceEditorTab and BodyShapeStudioSheet. */
    internal val appearanceDraft = AppearanceDraftController(
        setSessionEditingDirty = session::setAppearanceEditingDirty,
        avatarAppearanceProvider = session.scene::avatarAppearance,
    )

    /** Controls the top-level slide-over Notification Center drawer across all shells and Zen mode. */
    val notificationDrawerOpen = MutableStateFlow(false)

    /** Controls the unified Places modal drawer (Favorites, Landmarks, History). */
    val placesDrawerOpen = MutableStateFlow(false)

    /** Pending region name to search and preview on the World Map (e.g. triggered from Places History). */
    val pendingMapRegionQuery = MutableStateFlow<String?>(null)

    /** Persistent toggle controlling whether the global Favorites bar is shown below the top header. */
    val showFavoritesBar = MutableStateFlow(prefs.showFavoritesBar)

    fun openNotificationDrawer() {
        notificationDrawerOpen.value = true
        backgroundNotifications.clearWorldAlerts()
    }

    fun closeNotificationDrawer() {
        closeNotificationDrawerIfOpen(notificationDrawerOpen, session::markAllNotificationsRead)
    }

    fun openPlacesDrawer() {
        placesDrawerOpen.value = true
        session.loadPlacesFolders()
    }

    fun closePlacesDrawer() {
        placesDrawerOpen.value = false
    }

    fun setShowFavoritesBar(enabled: Boolean) {
        prefs.showFavoritesBar = enabled
        showFavoritesBar.value = enabled
        if (enabled) {
            session.loadPlacesFolders()
        }
    }

    fun previewRegionOnMap(regionName: String) {
        val clean = regionName.trim()
        if (clean.isEmpty()) return
        placesDrawerOpen.value = false
        pendingMapRegionQuery.value = clean
    }

    fun consumePendingMapRegionQuery(): String? {
        val current = pendingMapRegionQuery.value
        if (current != null) {
            pendingMapRegionQuery.value = null
        }
        return current
    }
    val textureMemoryTier: TextureMemoryTier = RenderBackendProbe.detectTextureMemoryTier(app)
    val textures = TextureFetcher.forMemoryTier(
        tier = textureMemoryTier,
        http = http,
        scope = scope,
        capability = { session.capabilities.value["GetTexture"] },
        diskCache = caches.textures,
        generateCpuMipChain = false,
    )
    val sculpts = SculptFetcher(http, scope, { session.capabilities.value["GetTexture"] }, diskCache = caches.meshesAssets)
    val meshes = MeshFetcher(http, scope, { session.capabilities.value.let { it["GetMesh2"] ?: it["GetMesh"] } }, diskCache = caches.meshesAssets)

    /** PBR glTF 2.0 material assets (design §6, step 3b): cached in dedicated glTF disk bucket. */
    val materials = MaterialFetcher(http, scope, { session.capabilities.value["ViewerAsset"] }, diskCache = caches.gltfAssets)

    /** Legacy Blinn-Phong material alpha modes & cutoffs fetched from the RenderMaterials capability. */
    val legacyMaterials = LegacyMaterialFetcher(http, scope, { session.capabilities.value["RenderMaterials"] })

    /** Avatar & Animesh `.anim` keyframe animations fetched via ViewerAsset. */
    val animations = AnimFetcher(http, scope, { session.capabilities.value["ViewerAsset"] }, diskCache = caches.meshesAssets)

    /** Sound assets come from the region's ViewerAsset capability, backed by persistent disk cache. */
    val sounds = SoundFetcher(http, scope, { session.capabilities.value["ViewerAsset"] }, diskCache = caches.sounds)

    /** Persist and apply WebRTC voice audio processing settings (AEC, AGC, 5-level NS). */
    fun updateVoiceProcessingSettings(settings: VoiceProcessingSettings) {
        prefs.saveVoiceProcessingSettings(settings)
        session.updateVoiceProcessingSettings(settings)
    }

    /** Centralized Android audio focus arbitration between WebRTC voice and parcel audio streams. */
    val audioFocusCoordinator = AppAudioFocusCoordinator(app)

    /** Native Android WebRTC voice engine wired into `session.voice.engine`. */
    val voiceEngine = AndroidWebRtcVoiceEngine(app, audioFocusCoordinator)

    /** Unified hardware keyboard (SL defaults) + game controller input controller. */
    val worldInput = WorldInputController(
        initialConfig = InputConfig.parse(prefs.inputConfigRaw),
        expiryScope = scope,
    )
    val audioSettings = MutableStateFlow(AudioSettings.load(prefs))

    /** Places object sounds in 3D around the camera or avatar. */
    val soundController = SoundController(
        context = app,
        session = session,
        sounds = sounds,
        scope = scope,
        settings = audioSettings,
        soundStageDir = File(caches.rootDirectory(), "sound_stage"),
        powerProfile = session.powerProfile,
    )

    /** The parcel's music stream and audio-only media (Jetpack Media3). */
    val parcelAudio = ParcelAudioPlayer(
        context = app,
        session = session,
        prefs = prefs,
        scope = scope,
        settings = audioSettings,
        cacheController = streamingCache,
        audioFocusCoordinator = audioFocusCoordinator,
    ).also { parcelAudioRef = it }

    /** Local procedural UI & viewer feedback sounds (IM, chat, teleport, shutter). */
    val uiSounds = LocalUiSounds(
        context = app,
        scope = scope,
        settings = audioSettings,
        cacheDir = File(app.cacheDir, "ui_sounds"),
        isAppInForeground = { appInForeground.value },
        isVoiceActive = {
            val vs = session.voice.state.value
            vs == VoiceSessionState.CONNECTING || vs == VoiceSessionState.CONNECTED
        },
        notificationToneProvider = { channel -> notificationToneUris.value[channel] },
    )

    /** Category-routed sound policy enforcing category mutes, DND, muted senders, and cooldowns. */
    val uiSoundPolicy = UiSoundPolicy()

    /** Plays [effect] if allowed by [uiSoundPolicy] for the current audio settings and session state. */
    fun playUiSound(
        effect: UiSoundEffect,
        senderId: UUID? = null,
        respectDoNotDisturb: Boolean = true,
        channel: BackgroundNotificationChannel? = null,
    ) {
        val effectiveChannel = channel ?: LocalUiSounds.notificationChannelFor(effect)
        if (effectiveChannel != null && Prefs.isSilentNotificationTone(notificationToneUris.value[effectiveChannel])) {
            return
        }
        if (uiSoundPolicy.canPlay(
                effect = effect,
                settings = audioSettings.value,
                doNotDisturb = session.doNotDisturb.value,
                respectDoNotDisturb = respectDoNotDisturb,
                senderId = senderId,
                mutedIds = session.mutedIds.value,
            )
        ) {
            val played = if (channel != null) {
                uiSounds.play(effect, channel = channel)
            } else {
                uiSounds.play(effect)
            }
            if (played) {
                uiSoundPolicy.recordPlayed(effect.category)
            }
        }
    }

    /** Centralized pure-Kotlin foreground sound router for live session flows and presented alerts. */
    val foregroundAlertRouter = ForegroundAlertRouter(
        scope = scope,
        chat = session.chat,
        groupChat = session.groupChat,
        conferenceChat = session.conferenceChat,
        offers = session.offers,
        dialogs = session.dialogs,
        scriptPermissions = session.scriptPermissions,
        paymentNotices = session.paymentNotices,
        groupNotices = session.groupNotices,
        playSound = { effect, senderId, respectDoNotDisturb, channel ->
            playUiSound(
                effect = effect,
                senderId = senderId,
                respectDoNotDisturb = respectDoNotDisturb,
                channel = channel?.toNotificationChannel(),
            )
        },
    )

    /** Coordinates live simulator alert toasts, modal alert dialogs, and queued `LoadURL` modals. */
    val notificationPresentation = NotificationPresentationCoordinator(
        scope = scope,
        isDoNotDisturb = { session.doNotDisturb.value },
        onPlayAlertSound = { record -> foregroundAlertRouter.onNotificationPresented(record) },
        onMarkNotificationRead = { session.markNotificationRead(it) },
    )

    /** Active floating non-modal simulator alert toasts (capped at 2). */
    val activeAlertToasts = notificationPresentation.activeAlertToasts

    /** Queued modal simulator alerts (`modal = true` or `ImDialog.MESSAGE_BOX`). */
    val pendingModalAlerts = notificationPresentation.pendingModalAlerts

    /** Currently presented modal simulator alert awaiting explicit `OK` acknowledgment. */
    val activeModalAlert = notificationPresentation.activeModalAlert

    /** Pending `LoadURL` / `IM_GOTO_URL` notification awaiting user host confirmation in `LoadUrlCautionModal`. */
    val pendingWebLinkModal = notificationPresentation.pendingWebLinkModal

    fun dismissAlertToast(id: String, markRead: Boolean = true) {
        notificationPresentation.dismissAlertToast(id, markRead = markRead)
    }

    fun acknowledgeModalAlert(id: String) {
        notificationPresentation.acknowledgeModalAlert(id)
    }

    fun openWebLinkCaution(record: app.linkpoint.core.model.NotificationRecord) {
        notificationPresentation.openWebLinkCaution(record)
    }

    fun openWebLinkCaution(url: String, senderName: String? = null, body: String = "") {
        val validation = LoadUrlValidator.validate(url)
        val resolvedUrl = (validation as? LoadUrlValidationResult.Valid)?.url ?: url.trim()
        val resolvedHost = (validation as? LoadUrlValidationResult.Valid)?.host
        val cleanSender = senderName?.trim().orEmpty()
        openWebLinkCaution(
            NotificationRecord(
                id = "chat_link_${System.nanoTime()}",
                category = NotificationCategory.LINKS,
                kind = NotificationKind.WEB_LINK,
                title = "Web link in chat",
                subtitle = cleanSender,
                body = body,
                timestampMs = System.currentTimeMillis(),
                status = NotificationStatus.READ,
                requiresCaution = true,
                url = resolvedUrl,
                host = resolvedHost,
                senderName = cleanSender.takeIf { it.isNotEmpty() },
            ),
        )
    }

    fun dismissWebLinkCaution(markRead: Boolean = true) {
        notificationPresentation.dismissWebLinkCaution(markRead = markRead)
    }
    val loginUi = MutableStateFlow<LoginUi>(LoginUi.Idle)

    /**
     * In-memory login credential draft preserved across Activity recreation (e.g. locale changes).
     * Never persisted to `savedInstanceState` bundles or `Prefs`.
     */
    @Volatile
    private var loginFormDraft: LoginFormDraft? = null

    fun currentLoginFormDraft(accountKey: String): LoginFormDraft? = loginFormDraft?.takeIf { it.matchesAccount(accountKey) }

    fun updateLoginFormDraft(
        accountKey: String,
        password: String,
        passwordVisible: Boolean,
        passwordEditedManually: Boolean,
        unlockedAccountKey: String?,
    ) {
        val draft = LoginFormDraft(
            accountKey = accountKey,
            password = password,
            passwordVisible = passwordVisible,
            passwordEditedManually = passwordEditedManually,
            unlockedAccountKey = unlockedAccountKey,
        )
        loginFormDraft = draft.takeIf { it.hasRestorableState() }
    }

    fun clearLoginFormDraft() {
        loginFormDraft = null
    }

    /** Last unexpected disconnect reason preserved across the transition back to LoginScreen. */
    val lastDisconnectNotice = MutableStateFlow<DisconnectNotice?>(null)
    private var loginJob: kotlinx.coroutines.Job? = null

    @Volatile private var lastKnownRegionName: String? = null

    @Volatile private var activeSessionGridKey: String = prefs.gridKey

    @Volatile private var activeSessionResidentName: String = prefs.rememberedName

    /** Monotonic revision bumped whenever per-account cached favorites are updated or cleared. */
    val cachedFavoritesRevision = MutableStateFlow(0L)

    @Volatile private var userInitiatedLogout: Boolean = false

    /** Grid key whose critical login message has actually been shown to the user this session. */
    @Volatile private var criticalMessageSeenGridKey: String? = null
    val customGrids = MutableStateFlow(prefs.loadCustomGrids())

    /**
     * Active Linkpoint Worlds (Track B) session, beside the Linden [session].
     * Exactly one is active at a time. Worlds identity/cache stay segregated
     * from SL credentials/cache; entering a world reads no SL state.
     */
    val worldSession = MutableStateFlow<WorldSession?>(null)

    /** Enter an offline manifold world destination. No password, MFA or ToS — that is SL-only. */
    fun enterWorld(grid: Grid, displayName: String) {
        require(grid.kind == DestinationKind.LINKPOINT_WORLD) { "not a world destination" }
        prefs.gridKey = grid.key
        worldSession.value = LocalWorldSession(
            params = PlanetParams(seed = grid.worldSeed, name = grid.label.substringBefore(" (")),
            displayName = displayName.trim().ifEmpty { "Traveller" },
        )
    }

    fun leaveWorld() {
        worldSession.value?.leave()
        worldSession.value = null
    }
    val savedAccounts = MutableStateFlow(prefs.loadSavedAccounts())
    val contacts = MutableStateFlow(prefs.loadContacts())
    val movementControlStyle = MutableStateFlow(prefs.movementControlStyle)
    val joystickHorizontalMode = MutableStateFlow(prefs.joystickHorizontalMode)
    val thumbstickPlacement = MutableStateFlow(prefs.thumbstickPlacement)
    val hudOverlayLayoutSettings = MutableStateFlow(prefs.hudOverlayLayoutSettings)
    val chatLogsEnabled = MutableStateFlow(prefs.chatLogsEnabled)
    val chatLogStore = ChatLogStore(File(app.filesDir, "chat_logs"))
    private var chatHydrationJob: kotlinx.coroutines.Job? = null
    private val aoController = ClientAoController()
    val aoProfile = MutableStateFlow(AoProfile())
    val aoRuntime = MutableStateFlow(AoRuntimeState())
    val unpackProgress = MutableStateFlow<UnpackProgressState>(UnpackProgressState.Idle)
    val palette: MutableStateFlow<String> = MutableStateFlow(Palettes.byKey(prefs.paletteKey).key)
    val layout: MutableStateFlow<String> = MutableStateFlow(LayoutPacks.byKey(prefs.layoutKey).key)
    val appLanguageTag: MutableStateFlow<String> = MutableStateFlow(
        AppLocaleController.readInitialTag(app, prefs.appLanguageTag.ifBlank { prefs.appLocaleTags }),
    )

    /** Layout pack switcher backed by persisted per-pack panel/slot overrides in [Prefs]. */
    val layoutPackSwitcher: LpLayoutPackSwitcher = LpLayoutPackSwitcher
    private val layoutPackController = LayoutPackStateController(
        initialPackKey = layout.value,
        initialPaletteKey = palette.value,
        loadOverrides = { prefs.layoutPackOverrides },
        saveOverrides = { prefs.layoutPackOverrides = it },
        switcher = layoutPackSwitcher,
    )

    /** Active structural [LayoutPack] synchronized with [layout] and [layoutPackSwitcher]. */
    private val _activeLayoutPack = MutableStateFlow(LayoutPacks.byKey(layout.value))
    val activeLayoutPack: StateFlow<LayoutPack> = _activeLayoutPack.asStateFlow()

    /** Active per-pack [LpLayoutState] managed by [LpLayoutPackSwitcher] and persisted via `mergeSave`. */
    val layoutState: StateFlow<LpLayoutState> = layoutPackController.layoutState

    /** Dynamic-sky IBL flag (design §6): on by default; Settings → Graphics toggles it. */
    val dynamicSkyIbl = MutableStateFlow(prefs.dynamicSkyIbl)

    /** Shadow detail (design §6, E-3 spot shadows): 0 None, 1 Sun/Moon, 2 Sun/Moon + Projectors. */
    val shadowDetail = MutableStateFlow(prefs.shadowDetail)

    /** Glow / bloom (design §6, E-5): the viewer's RenderGlow, on by default. */
    val glowOn = MutableStateFlow(prefs.glowOn)

    /** Projected in-world `llSetText` object hover text overlay toggle (default on). */
    val showHoverText = MutableStateFlow(prefs.showHoverText)

    /** Projected nearby avatar nameplate overlay toggle (default on, gated by RLVa). */
    val showAvatarNameplates = MutableStateFlow(prefs.showAvatarNameplates)

    /** Filament anti-aliasing mode (`Off`, `FXAA`, `TAA`, `MSAA 4x`). */
    val antiAliasingMode = MutableStateFlow(prefs.antiAliasingMode)

    /** Filament Screen-Space Ambient Occlusion quality (`Off`, `Low`, `Medium`, `High`). */
    val ssaoQuality = MutableStateFlow(prefs.ssaoQuality)

    /** Filament Screen-Space Reflections toggle (active when Dynamic Sky IBL is also on). */
    val ssrEnabled = MutableStateFlow(prefs.ssrEnabled)

    /** Interior bounce-light level 0..2 (Afterlight study; preset-driven). */
    val bounceLightLevel = MutableStateFlow(prefs.bounceLightLevel)

    /** Adaptive exposure + filmic tonemap (Afterlight study; preset-driven). */
    val adaptiveExposure = MutableStateFlow(prefs.adaptiveExposure)

    /** Firestorm-compatible RLVa toggle — strictly OFF by default. */
    val rlvaEnabled = MutableStateFlow(prefs.rlvaEnabled)

    /** Opt-in Lovense Standard API local bridge configuration — strictly OFF by default. */
    val lovenseConfig = MutableStateFlow(prefs.loadLovenseConfig())
    val lovenseStatus: StateFlow<LovenseStatusSnapshot> get() = session.lovenseStatus

    /** Policy controlling which object owners may issue RLVa `@commands` — defaults to [RlvaOwnerVerificationMode.OWNER_ONLY]. */
    val rlvaOwnerVerificationMode = MutableStateFlow(prefs.rlvaOwnerVerificationMode)

    /** User-configured allowlist of trusted foreign owner UUIDs for [RlvaOwnerVerificationMode.TRUSTED_OWNERS]. */
    val rlvaTrustedOwners = MutableStateFlow(prefs.loadRlvaTrustedOwners())

    /** Configurable GPU texture VRAM budget in MB (default 256 MB). */
    val vramBudgetMb = MutableStateFlow(prefs.vramBudgetMb)

    /** Max Avatar Complexity (ARC) before JellyDoll silhouette fallback (default 120,000). */
    val maxAvatarComplexity = MutableStateFlow(prefs.maxAvatarComplexity)

    /** Per-avatar JellyDoll / Always-Render overrides (persisted in [Prefs], LRU-bounded to 500). */
    val avatarOverrides = MutableStateFlow<Map<UUID, AvatarRenderOverride>>(prefs.loadAvatarOverrides())

    /**
     * Client-side Asset Blacklist store tracking session-only temporary derenders and
     * per-account/grid persisted permanent blacklist entries.
     */
    val assetBlacklistStore = AssetBlacklistStore(initialPermanent = prefs.loadAssetBlacklist(activeAccountKey()))

    /** Reactive Asset Blacklist snapshot observed by Filament/GLES renderers and AssetBlacklistScreen. */
    val assetBlacklist: StateFlow<AssetBlacklistSnapshot> = assetBlacklistStore.state

    /** OpenXR-ready stereoscopic side-by-side preview toggle. */
    val stereoPreviewEnabled = MutableStateFlow(prefs.stereoPreviewEnabled)

    /** Hardware GPU bone skinning toggle (default on). */
    val gpuSkinningEnabled = MutableStateFlow(prefs.gpuSkinningEnabled)

    /** Sun/Moon shadow map resolution multiplier (0.5x..1.5x). */
    val shadowResolutionScale = MutableStateFlow(prefs.shadowResolutionScale)

    /** 3D viewport draw distance in meters (64..256m). */
    val drawDistanceMeters = MutableStateFlow(prefs.drawDistanceMeters)

    /** Maximum rendered objects in the 3D viewport (300..2000). */
    val maxDrawnObjects = MutableStateFlow(prefs.maxDrawnObjects)

    /** Mesh Level-of-Detail bias factor (0.5x..2.0x). */
    val lodFactor = MutableStateFlow(prefs.lodFactor)

    /** Filament GPU-timed dynamic resolution scaling toggle. */
    val dynamicResolutionEnabled = MutableStateFlow(prefs.dynamicResolutionEnabled)

    /** Battery Saver mode: reduces 3D render resolution and caps framerate to 30 FPS. */
    val batterySaverEnabled = MutableStateFlow(prefs.batterySaverEnabled)

    /** V-Sync & frame pacing mode (Adaptive, Strict, Low Latency). */
    val vsyncMode = MutableStateFlow(VSyncMode.byKey(prefs.vsyncModeKey))

    private val _frameRateCap = MutableStateFlow(FrameRateCap.byKey(prefs.frameRateCapKey))

    /** Decoupled user frame-rate cap (Auto, 24, 30, 45, 60 FPS). */
    val frameRateCap: StateFlow<FrameRateCap> = _frameRateCap.asStateFlow()

    /** Predictive frustum mipmap preloading toggle (preloads low-res mipmaps before viewport entry). */
    val predictiveTexturePreloading = MutableStateFlow(prefs.predictiveTexturePreloading)

    /** Keep the 3D World scene warm in background when swapping to Chat/IM/Map/More tabs. */
    val keepWorldSceneInBackground = MutableStateFlow(prefs.keepWorldSceneInBackground)

    /** Opt-in Android Picture-in-Picture toggle (Settings → Graphics, default off). */
    val pictureInPictureEnabled = MutableStateFlow(prefs.pictureInPictureEnabled)

    private val _isInPictureInPictureMode = MutableStateFlow(false)

    /** True while [MainActivity] is currently displayed in an Android Picture-in-Picture window. */
    val isInPictureInPictureMode: StateFlow<Boolean> = _isInPictureInPictureMode.asStateFlow()

    /** Lumiya-style auto-reconnect: re-login at last location after an unexpected disconnect. */
    val autoReconnect = MutableStateFlow(prefs.autoReconnect)
    val notifyPrivateIm = MutableStateFlow(prefs.notifyPrivateIm)
    val notifyGroupChat = MutableStateFlow(prefs.notifyGroupChat)
    val notifyLocalChat = MutableStateFlow(prefs.notifyLocalChat)
    val notifyInventoryOffers = MutableStateFlow(prefs.notifyInventoryOffers)
    val notifyWorldAlerts = MutableStateFlow(prefs.notifyWorldAlerts)
    val notifyIncomingVoiceCalls = MutableStateFlow(prefs.notifyIncomingVoiceCalls)
    val notifyChatBubbles = MutableStateFlow(prefs.notifyChatBubbles)

    /** Optional auto-send after voice dictation completes in WorldChatBar (default off). */
    val autoSendDictatedChat = MutableStateFlow(prefs.autoSendDictatedChat)

    /** Loops the user's device ringtone for foreground incoming voice calls while ducking parcel media. */
    val incomingCallRingtone = IncomingCallRingtoneController(app, scope, audioFocusCoordinator)

    /** True while the foreground incoming-call ringtone is actively playing. */
    val isIncomingCallRinging: StateFlow<Boolean> = incomingCallRingtone.isRinging

    private val silencedIncomingCallId = MutableStateFlow<String?>(null)

    val notificationToneUris = MutableStateFlow(
        BackgroundNotificationChannel.entries.associateWith { ch ->
            normalizeNotificationToneUri(prefs.notificationToneUri(ch.channelId))
        },
    )

    val notificationChannelRevisions = MutableStateFlow(
        BackgroundNotificationChannel.entries.associateWith { ch ->
            prefs.notificationChannelRevision(ch.channelId)
        },
    )

    private val _notificationPermissionVersion = MutableStateFlow(0)

    /** Increments whenever an in-app POST_NOTIFICATIONS prompt completes so Settings refreshes immediately. */
    val notificationPermissionVersion: StateFlow<Int> = _notificationPermissionVersion.asStateFlow()

    fun hasRequestedNotificationPermission(): Boolean = prefs.notificationPermissionRequested

    fun markNotificationPermissionRequested() {
        prefs.notificationPermissionRequested = true
    }

    fun onNotificationPermissionResult(granted: Boolean) {
        prefs.notificationPermissionRequested = true
        _notificationPermissionVersion.value += 1
        if (granted) {
            backgroundNotifications.ensureChannelsRegistered()
        }
    }

    /** Hold a Wi-Fi lock while connected (`keep_wifi_on`, default on). */
    val keepWifiOn = MutableStateFlow(prefs.keepWifiOn)

    /** Manages scoped Wi-Fi and bounded-timeout partial wake locks for session resilience. */
    val powerAndWifiLocks: PowerAndWifiLockManager = PowerAndWifiLockManager.create(app)

    /** Counted UI Activity tracker decoupling session persistence from Activity lifecycles. */
    val lifecycleTracker: SessionLifecycleTracker = SessionLifecycleTracker(
        onTransition = { visible -> onAppForegroundChanged(visible) },
    )
    val visibleActivityCount: StateFlow<Int> = lifecycleTracker.visibleActivityCount

    /** True while at least one UI Activity is started; message notifications post only when false. */
    val appInForeground: StateFlow<Boolean> = lifecycleTracker.appInForeground

    /** Channel-separated, InboxStyle background notification manager with deep-link routing. */
    val backgroundNotifications = BackgroundNotificationManager(
        context = app,
        session = session,
        scope = scope,
        appInForeground = appInForeground,
        notifyPrivateIm = notifyPrivateIm,
        notifyGroupChat = notifyGroupChat,
        notifyLocalChat = notifyLocalChat,
        notifyInventoryOffers = notifyInventoryOffers,
        notifyWorldAlerts = notifyWorldAlerts,
        channelConfigProvider = { channel ->
            BackgroundNotificationChannelConfig(
                revision = notificationChannelRevisions.value[channel] ?: prefs.notificationChannelRevision(channel.channelId),
                toneUri = notificationToneUris.value[channel],
            )
        },
        notifyChatBubbles = notifyChatBubbles,
    )

    /** Called from Activity.onStart() to keep foreground state and AgentPause/AgentResume in sync. */
    fun onActivityStarted() = lifecycleTracker.onActivityStarted()

    /** Called from Activity.onStop() to start the ~10s AgentPause debounce once no UI is visible. */
    fun onActivityStopped() = lifecycleTracker.onActivityStopped()

    /** Called from MainActivity.onPictureInPictureModeChanged() to sync PiP UI and AgentPause state. */
    fun setPictureInPictureMode(inPip: Boolean) {
        if (_isInPictureInPictureMode.value != inPip) {
            _isInPictureInPictureMode.value = inPip
            bugReporter.recordBreadcrumb(
                "lifecycle",
                if (inPip) "Entered Picture-in-Picture mode" else "Exited Picture-in-Picture mode",
            )
        }
        lifecycleTracker.setPictureInPicture(inPip)
    }

    private fun syncPowerWifiLock(
        state: ConnectionState = session.state.value,
        keepWifi: Boolean = keepWifiOn.value,
        agentPaused: Boolean = session.isAgentPaused.value,
    ) {
        val sessionActive = state == ConnectionState.CONNECTED ||
            state == ConnectionState.CONNECTING ||
            state == ConnectionState.RECONNECTING
        powerAndWifiLocks.syncWifiLock(
            keepWifiOn = keepWifi,
            sessionActive = sessionActive,
            agentPaused = agentPaused,
        )
    }

    private fun onAppForegroundChanged(inForeground: Boolean) {
        session.setAppForeground(inForeground)
        bugReporter.recordBreadcrumb("lifecycle", if (inForeground) "App entered foreground" else "App moved to background")
        session.setForeground(inForeground)
        syncPowerWifiLock()
        if (!inForeground) {
            uiSounds.onAppBackgrounded()
        }
        if (inForeground) {
            backgroundNotifications.onAppForegrounded()
            if (session.state.value != ConnectionState.DISCONNECTED) {
                connectivityObserver.refreshNow()
            }
            syncVoiceAndMediaForegroundService(foregroundEligible = true)
        }
    }

    private fun currentVoiceServiceSyncSnapshot(): VoiceServiceSyncSnapshot {
        val pa = parcelAudio.state.value
        return VoiceServiceSyncSnapshot(
            voiceState = session.voice.state.value,
            voiceContinuityActive = session.voice.voiceContinuityActive.value,
            microphoneMuted = session.voice.microphoneMuted.value,
            activeCallLabel = session.voice.activeCallLabel.value,
            musicName = pa.music.name,
            mediaActive = pa.isAnyStreamActive,
            nowPlayingBanner = pa.nowPlayingBanner,
            masterMuted = audioSettings.value.masterMuted,
        )
    }

    private fun syncVoiceAndMediaForegroundService(
        snapshot: VoiceServiceSyncSnapshot = currentVoiceServiceSyncSnapshot(),
        foregroundEligible: Boolean = appInForeground.value,
    ) {
        reconcileForegroundServiceOnForegroundReturn(
            connectionState = session.state.value,
            serviceRunning = ViewerService.isRunning,
            onStartService = if (foregroundEligible) {
                { statusText ->
                    syncForegroundService(
                        statusOverride = statusText,
                        foregroundEligible = true,
                    )
                }
            } else {
                null
            },
            onSync = { statusText ->
                val voiceActive = snapshot.voiceState == VoiceSessionState.CONNECTED ||
                    snapshot.voiceState == VoiceSessionState.CONNECTING ||
                    snapshot.voiceContinuityActive
                scope.launch(Dispatchers.Main.immediate) {
                    ViewerService.syncMediaAndVoice(
                        context = app,
                        statusText = statusText,
                        voiceActive = voiceActive,
                        voiceConnecting = snapshot.voiceState == VoiceSessionState.CONNECTING,
                        voiceMuted = snapshot.microphoneMuted,
                        voiceCallLabel = snapshot.activeCallLabel,
                        mediaActive = snapshot.mediaActive,
                        nowPlaying = snapshot.nowPlayingBanner,
                        foregroundEligible = foregroundEligible,
                        masterMuted = snapshot.masterMuted,
                    )
                }
            },
        )
    }

    private fun activeGridLabel(): String = (retainedGrid ?: Grid.byKey(prefs.gridKey, customGrids.value)).label

    private fun syncForegroundService(
        statusOverride: String? = null,
        foregroundEligible: Boolean = appInForeground.value,
    ) {
        val st = session.state.value
        val vs = session.voice.state.value
        val pa = parcelAudio.state.value
        val voiceActive = vs == VoiceSessionState.CONNECTED ||
            vs == VoiceSessionState.CONNECTING ||
            session.voice.voiceContinuityActive.value
        val mediaActive = pa.isAnyStreamActive
        val gridLabel = activeGridLabel()
        val regionName = session.region.value?.name?.takeIf { it.isNotBlank() } ?: lastKnownRegionName
        val resolvedStatus = statusOverride?.takeIf { it.isNotBlank() }
        val resolvedNowPlaying = pa.nowPlayingBanner?.takeIf { it.isNotBlank() }
        val resolvedVoiceCallLabel = session.voice.activeCallLabel.value?.takeIf { it.isNotBlank() }
        if (ViewerService.isRunning) {
            scope.launch(Dispatchers.Main) {
                ViewerService.updateNotification(
                    context = app,
                    statusText = resolvedStatus,
                    clearStatusText = resolvedStatus == null,
                    voiceActive = voiceActive,
                    mediaActive = mediaActive,
                    nowPlaying = resolvedNowPlaying,
                    clearNowPlaying = resolvedNowPlaying == null,
                    connectionState = st,
                    gridName = gridLabel,
                    regionName = regionName,
                    masterMuted = audioSettings.value.masterMuted,
                    voiceConnecting = vs == VoiceSessionState.CONNECTING,
                    voiceMuted = session.voice.microphoneMuted.value,
                    voiceCallLabel = resolvedVoiceCallLabel,
                    clearVoiceCallLabel = resolvedVoiceCallLabel == null,
                )
            }
            return
        }
        val intent = Intent(app, ViewerService::class.java)
            .putExtra(ViewerService.EXTRA_ACTIVE_SESSION, true)
            .putExtra(ViewerService.EXTRA_STATE, st.name)
            .putExtra(ViewerService.EXTRA_GRID_NAME, gridLabel)
            .putExtra(ViewerService.EXTRA_REGION_NAME, regionName)
            .putExtra(ViewerService.EXTRA_VOICE_ACTIVE, voiceActive)
            .putExtra(ViewerService.EXTRA_VOICE_CONNECTING, vs == VoiceSessionState.CONNECTING)
            .putExtra(ViewerService.EXTRA_VOICE_MUTED, session.voice.microphoneMuted.value)
            .putExtra(ViewerService.EXTRA_VOICE_CALL_LABEL, session.voice.activeCallLabel.value)
            .putExtra(ViewerService.EXTRA_MEDIA_ACTIVE, mediaActive)
            .putExtra(ViewerService.EXTRA_NOW_PLAYING, pa.nowPlayingBanner)
            .putExtra(ViewerService.EXTRA_FOREGROUND_ELIGIBLE, foregroundEligible)
            .putExtra(ViewerService.EXTRA_MASTER_MUTED, audioSettings.value.masterMuted)
            .apply {
                if (resolvedStatus != null) {
                    putExtra(ViewerService.EXTRA_STATUS, resolvedStatus)
                }
            }
        scope.launch(Dispatchers.Main) {
            runCatching { app.startForegroundService(intent) }
                .onFailure { t ->
                    bugReporter.recordBreadcrumb("service", "Foreground service sync skipped: ${t.message ?: t::class.simpleName}")
                }
        }
    }

    private fun stopSessionForegroundService() {
        stopViewerService()
    }

    // Retained for auto-relogin only (Lumiya keeps authParams in memory for the
    // process lifetime). Cleared on explicit logout / alt switch; never persisted
    // beyond the existing opt-in saved-password store.
    @Volatile private var userWantsConnected = false

    @Volatile private var retainedGrid: Grid? = null

    @Volatile private var retainedName: String = ""

    @Volatile private var retainedSecret: String = ""

    @Volatile private var retainedRemember: Boolean = false

    @Volatile private var wasConnected = false

    @Volatile private var lastDisconnectWasKick = false
    private val autoReconnectController = AutoReconnectController(
        scope = scope,
        networkMonitor = networkMonitor,
        maxAttempts = ReconnectBackoff.MAX_ATTEMPTS,
        baseDelayMs = ReconnectBackoff.BASE_DELAY_MS,
        maxDelayMs = ReconnectBackoff.MAX_DELAY_MS,
        delayCalculator = { attempt -> ReconnectBackoff.computeDelayMs(attempt - 1) },
    )

    /** Observable bounded exponential-backoff auto-reconnect state for UI banners and ViewerService. */
    val autoReconnectState: StateFlow<AutoReconnectState> = autoReconnectController.state

    /** Active 3D rendering backend (Filament PBR or Lumiya-inspired OpenGL ES 3.0/2.0). */
    val renderEngineBackend = MutableStateFlow(
        RenderEngineBackend.byKey(prefs.renderEngineBackendKey),
    )

    /** Selected Filament graphics API preference (Auto, Vulkan, or OpenGL ES). */
    val filamentGraphicsApi = MutableStateFlow(
        FilamentGraphicsApi.byKey(prefs.filamentGraphicsApiKey),
    )

    /** Live 3D render engine capability probe & Filament -> OpenGL ES auto-fallback state. */
    val renderBackendStatus = MutableStateFlow(
        RenderBackendProbe.detectDeviceGlEsVersion(app).let { (major, minor) ->
            RenderBackendProbe.evaluatePreFlight(
                requested = renderEngineBackend.value,
                glesMajor = major,
                glesMinor = minor,
                filamentApiPreference = filamentGraphicsApi.value,
                vulkanCapability = RenderBackendProbe.detectDeviceVulkanCapability(app, allowEglProbe = false),
            )
        },
    )

    /** One-shot request for MoreScreen to open Settings directly (e.g. from the fallback notice). */
    val openSettingsRequested = MutableStateFlow(false)

    /** Optional one-shot LazyColumn item key for [SettingsScreen] to scroll to on open. */
    val openSettingsTargetKey = MutableStateFlow<String?>(null)
    val openSoundTargetKey = MutableStateFlow<String?>(null)

    /** Developer Mode switch gating the floating 3D Render Diagnostics Inspector on WorldScreen. */
    val developerModeEnabled = MutableStateFlow(prefs.developerModeEnabled)

    /** Performance Monitor overlay toggle on WorldScreen. */
    val performanceMonitorEnabled = MutableStateFlow(prefs.performanceMonitorEnabled)

    /** Compact render stats HUD strip toggle on WorldScreen (Filament/GLES FPS, avatars, meshes). */
    val showRenderStats = MutableStateFlow(prefs.showRenderStats)

    /** Hide own avatar & worn body attachments automatically when camera is in Mouselook. */
    val hideSelfInMouselook = MutableStateFlow(prefs.hideSelfInMouselook)

    /** Shared predictive frustum texture preloader synced by WorldRenderer and observed in Settings. */
    val predictivePreloader = PredictiveTexturePreloader().apply {
        enabled = prefs.predictiveTexturePreloading
    }

    /** Session-scoped texture, geometry, and pre-packed vertex/index pool preserved across backend swaps. */
    val sharedRenderPool = SharedRenderResourcePool().apply {
        updateVramBudgetMb(prefs.vramBudgetMb)
    }

    /** Live predictive mipmap preloading telemetry for Settings and diagnostics. */
    val predictivePreloadTelemetry: StateFlow<PredictivePreloadTelemetry> get() = predictivePreloader.telemetry

    /** User-saved named Second Life–style graphics presets. */
    val savedGraphicsPresets = MutableStateFlow(prefs.loadSavedGraphicsPresets())

    /** OpenXR interpupillary distance in millimeters (55..74 mm). */
    val xrIpdMm = MutableStateFlow(prefs.xrIpdMm)

    /** Hardware IMU head tracking toggle for OpenXR / stereo mode. */
    val xrHeadTrackingEnabled = MutableStateFlow(prefs.xrHeadTrackingEnabled)

    private val _handheldGyroEnabled = MutableStateFlow(prefs.handheldGyroEnabled)

    /** Hardware rotation-vector gyroscope look toggle for handheld mono mode (default off). */
    val handheldGyroEnabled: StateFlow<Boolean> = _handheldGyroEnabled.asStateFlow()

    /** Active 3D in-world Area Search beacon, or null when cleared. */
    val activeBeacon = MutableStateFlow<WorldBeacon?>(null)

    /** Saved Phototools camera bookmarks (persisted in [Prefs], bounded to 50). */
    val cameraBookmarks = MutableStateFlow<List<CameraBookmark>>(prefs.loadCameraBookmarks())

    /** One-shot camera focus target requested by Area Search or WorldActionSheet. */
    val focusCameraTarget = MutableStateFlow<Vec3?>(null)

    /** Quick-touch mode toggle: short 3D taps send ObjectGrab/ObjectDeGrab directly instead of opening the sheet. */
    val quickTouchEnabled = MutableStateFlow(prefs.quickTouchEnabled)

    /** Tactile haptic feedback for 3D viewport interactions, HUD controls, and settings toggles. */
    val hapticFeedbackEnabled = MutableStateFlow(prefs.hapticFeedbackEnabled)

    /** In-app reduced motion preference that suppresses non-essential animations alongside system settings. */
    val reduceMotionEnabled = MutableStateFlow(prefs.reduceMotionEnabled)

    /** Optional CRT scanline & subtle phosphor vignette overlay when Pip-Boy layout is active. */
    val crtEffectsEnabled = MutableStateFlow(prefs.crtEffectsEnabled)

    /** Optional Liquid Glass AGSL refractive shaders, frosted backdrop blur, and silk wave atmosphere. */
    val glassEffectsEnabled = MutableStateFlow(prefs.glassEffectsEnabled)

    /** Debug builds only: a tab to switch to (set by an intent extra). */
    val debugTab = MutableStateFlow<String?>(null)

    /** Set when the resident picks someone to message; the chat screen opens that conversation. */
    val imTarget = MutableStateFlow<Pair<UUID, String>?>(null)

    /** Active resident or in-world object L$ payment modal target, or null when closed. */
    val paymentTarget = MutableStateFlow<PaymentTarget?>(null)

    /** Active resident profile modal target (self or another resident), or null when closed. */
    val profileTarget = MutableStateFlow<Pair<UUID, String>?>(null)

    /** Active Report Abuse modal target (resident, object, or general region report), or null when closed. */
    val abuseReportTarget = MutableStateFlow<AbuseReportTarget?>(null)

    /** Set when the resident opens a group chat from Groups; the chat screen switches to Groups and starts the session. */
    val groupTarget = MutableStateFlow<Pair<UUID, String>?>(null)

    /** Set when the resident starts or opens an ad-hoc conference; ChatScreen opens it in Messages. */
    val conferenceTarget = MutableStateFlow<Pair<UUID, String>?>(null)

    /** One-shot request to open ChatScreen on a specific sub-tab (`0` = Local, `1` = Messages, `2` = Groups). */
    val chatTabTarget = MutableStateFlow<Pair<Long, Int>?>(null)

    /** One-shot request to expand the notices panel for a group opened via a group notice notification. */
    val groupNoticeTarget = MutableStateFlow<UUID?>(null)
    private var chatNavSeq = 0L

    /** Optional target sub-tab inside PeopleHubScreen (e.g. legacy `debug_tab=RADAR` -> Nearby). */
    val peopleHubTab = MutableStateFlow<app.linkpoint.viewer.ui.PeopleHubTab?>(null)

    /** External SLurl destination waiting to prefill LoginScreen's start location when disconnected. */
    val pendingLoginDestination = MutableStateFlow<SlurlDestination?>(null)

    /** Inbound shared image/text or Upload Texture shortcut queued for AssetUploadScreen. */
    val pendingInboundUpload = MutableStateFlow<PendingInboundUpload?>(null)

    /** Disconnected launcher shortcut action (Teleport Home / Favorite Landmark) queued until login. */
    val pendingShortcutAction = MutableStateFlow<PendingShortcutAction?>(null)

    /** External SLurl destination awaiting explicit resident confirmation before teleporting in-session. */
    val pendingTeleportPrompt = MutableStateFlow<SlurlDestination?>(null)

    /** SLurl destination queued from chat or social cards to prefill and view on the World Map tab. */
    val pendingMapDestination = MutableStateFlow<SlurlDestination?>(null)

    /** Pending `secondlife:///app/chat/<channel>/<text>` command awaiting explicit user confirmation. */
    val pendingChatCommandPrompt = MutableStateFlow<PendingChatCommand?>(null)

    /** In-app group profile inspector opened via a `secondlife:///app/group/<uuid>/about` URI. */
    val groupInspectorState = MutableStateFlow<UriGroupInspectorState?>(null)

    /** In-app parcel info inspector opened via a `secondlife:///app/parcel/<uuid>/about` URI. */
    val parcelInspectorState = MutableStateFlow<UriParcelInspectorState?>(null)
    private var groupInspectorJob: kotlinx.coroutines.Job? = null
    private var parcelInspectorJob: kotlinx.coroutines.Job? = null

    /** Persisted + live recent teleport locations for the searchable dropdown picker (newest first). */
    val recentTeleportLocations = MutableStateFlow(prefs.loadRecentTeleportLocations(prefs.gridKey))

    /** Aurora-Viewer shader, god-rays, sky-aurora, fog, bloom, and progressive streaming config. */
    val auroraSettings = MutableStateFlow(
        AuroraRenderSettings(
            godRaysEnabled = prefs.auroraGodRaysEnabled,
            godRaysIntensity = prefs.auroraGodRaysIntensity,
            skyAuroraEnabled = prefs.auroraSkyEnabled,
            skyAuroraIntensity = prefs.auroraSkyIntensity,
            skyAuroraForcePreview = false,
            fogDensityMultiplier = prefs.auroraFogDensityMultiplier,
            bloomStrength = prefs.auroraBloomStrength,
            progressiveAvatarStreaming = prefs.auroraProgressiveAvatarStreaming,
        ).normalized(),
    )

    /** Live avatar quick hover-height offset in meters (`-2.00..+2.00`). */
    val localHoverHeight = MutableStateFlow(0f)
    private var hoverSyncJob: kotlinx.coroutines.Job? = null

    /** Aurora dynamic weather settings (persisted preset + live intensity/wind/lightning). */
    val weatherSettings = MutableStateFlow(WeatherPreset.fromKey(prefs.weatherPresetKey).toSettings())

    /** Hoisted Phototools & Quick-Prefs sky preset and sun orientation state. */
    val phototoolsSkyState = MutableStateFlow(PhototoolsSkyState())

    /** Filament cinematic color grading, look filters, Depth of Field, and Studio Backdrops. */
    val cinematicLook = MutableStateFlow(prefs.loadCinematicLook())
    val savedLookPresets = MutableStateFlow(prefs.loadSavedLookPresets())

    /** Black Dragon–inspired local Avatar Poser state and saved user presets. */
    val avatarPoseState = MutableStateFlow(AvatarPoseState.INACTIVE)
    val customPosePresets = MutableStateFlow(AvatarPoser.parsePresets(prefs.savedPosePresetsJson))

    /** Floating 3D Mini-Map HUD & active waypoint state. */
    val miniMapState = MutableStateFlow(MiniMapState(visible = prefs.miniMapVisible))

    /** One-shot camera preset request triggered by MCP agents (`requestId to presetKey`). */
    val pendingCameraPreset = MutableStateFlow<Pair<Long, String>?>(null)

    /** Local MCP Server governance, approval queue, audit trail, and Kill Switch. */
    val mcpPolicy = McpPolicyController(approvalTimeoutMs = prefs.mcpApprovalTimeoutMs).apply {
        applyPersistedPermissions(prefs.loadMcpToolPermissions())
    }
    private val mcpBridge = McpSessionBridgeImpl(this)
    val quickRoutineRunner = QuickRoutineRunner(policy = mcpPolicy, bridge = mcpBridge)
    val quickRoutineStatus: StateFlow<QuickRoutineStatus> = quickRoutineRunner.status
    val mcpStatus: StateFlow<McpRuntimeStatus> = McpRuntime.status
    val mcpRelayState: StateFlow<McpRelayConnectionState> = McpRuntime.relayState
    val mcpPermissions = mcpPolicy.permissions
    val mcpPendingApprovals = mcpPolicy.pendingApprovals
    val mcpAuditLog = mcpPolicy.auditLog
    val mcpKillSwitchEngaged = mcpPolicy.killSwitchEngaged
    val mcpApprovalTimeoutMs: StateFlow<Long> = mcpPolicy.approvalTimeoutMs
    val mcpAccessScope = MutableStateFlow(prefs.mcpAccessScope)
    val mcpLanEnabled = MutableStateFlow(
        prefs.mcpAccessScope == McpAccessScope.LAN || prefs.mcpAccessScope == McpAccessScope.REMOTE_PUBLIC,
    )
    val mcpPublicEndpointUrl = MutableStateFlow(prefs.mcpPublicEndpointUrl)
    val mcpRelayUrl = MutableStateFlow(prefs.mcpRelayUrl)
    val mcpPort = MutableStateFlow(prefs.mcpPort)
    val mcpBearerToken = MutableStateFlow(prefs.mcpBearerToken)
    val mcpRelayToken = MutableStateFlow(prefs.mcpRelayToken)

    /** Live UI navigation & overlay telemetry + remote automation triggers for MCP App Control. */
    val activeAppTab = MutableStateFlow("CHAT")
    private val chatScreenVisibleCount = java.util.concurrent.atomic.AtomicInteger(0)
    val chatScreenVisible = MutableStateFlow(false)
    fun setChatScreenVisible(visible: Boolean) {
        val next = if (visible) {
            chatScreenVisibleCount.incrementAndGet()
        } else {
            chatScreenVisibleCount.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
        }
        chatScreenVisible.value = next > 0
    }
    val subViews = ScreenSubViewRegistry()
    val activePeopleHubTab = MutableStateFlow<String?>(null)
    val pendingTabNavigation = MutableStateFlow<Pair<Long, String>?>(null)
    val activeMoreSubscreen = MutableStateFlow<String?>(null)
    val pendingMoreNavigation = MutableStateFlow<Pair<Long, String?>?>(null)
    val activeWorldToolName = MutableStateFlow("NONE")
    val pendingWorldToolNavigation = MutableStateFlow<Pair<Long, String>?>(null)
    val zenModeActive = MutableStateFlow(false)
    val pendingZenModeRequest = MutableStateFlow<Pair<Long, Boolean>?>(null)
    val activeStartupOverlay = MutableStateFlow("NONE")
    val pendingStartupOverlayNavigation = MutableStateFlow<Pair<Long, String>?>(null)
    val latestWorldStats = MutableStateFlow(WorldStats())

    init {
        val _ = scope.coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion {
            uiSounds.release()
        }
        McpRuntime.policyController = mcpPolicy
        McpRuntime.sessionBridge = mcpBridge
        McpRuntime.isSessionConnected = { session.state.value == ConnectionState.CONNECTED }
        session.setActiveGrid(initialGrid)
        session.voice.engine = voiceEngine
        session.voice.setPttEnabled(prefs.voicePttEnabled)
        session.voice.setPttToggleMode(prefs.voicePttToggleMode)
        session.updateVoiceProcessingSettings(prefs.loadVoiceProcessingSettings())
        session.setRlvaEnabled(prefs.rlvaEnabled)
        session.configureLovense(lovenseConfig.value)
        session.setRlvaOwnerVerificationMode(prefs.rlvaOwnerVerificationMode)
        session.setRlvaTrustedOwners(rlvaTrustedOwners.value)
        val avatarPrefetchEnabled = session.powerProfile
            .map { it.avatarPrefetchEnabled }
            .stateIn(scope, SharingStarted.Eagerly, session.powerProfile.value.avatarPrefetchEnabled)
        backgroundCache.start()
        backgroundCache.startAvatarPrefetcher(
            sceneProvider = { if (session.state.value == ConnectionState.CONNECTED) session.scene else null },
            selfIdProvider = { session.selfId },
            hooks = AvatarPrefetchHooks(
                requestMesh = { meshes.request(it, highPriority = auroraSettings.value.progressiveAvatarStreaming) },
                requestMaterial = { materials.request(it) },
                peekMaterial = { materials.peek(it) },
                // Warm raw J2K into disk cache + lightweight 128px preview instead of decoding
                // full 512px RGBA8 bitmaps into JVM heap for off-screen avatars.
                requestTexture = { textures.requestMip(it, TextureFetcher.AVATAR_PRELOAD_MIP_DIM) },
                requestSculpt = { sculpts.request(it) },
                requestAnim = { animations.request(it) },
            ),
            enabled = avatarPrefetchEnabled,
        )
        try {
            worldInput.refreshConnectedGamepads()
        } catch (t: Throwable) {
            val _ = bugReporter.captureException(
                throwable = t,
                title = "Gamepad input init failed",
            )
        }
        connectivityObserver.refreshNow()
        refreshRenderBackendCapabilityAsync()
        bugReporter.networkOnlineProvider = { networkMonitor.isOnline.value }
        bugReporter.contextProvider = {
            AutoBugReporter.SessionContextSnapshot(
                gridName = Grid.byKey(prefs.gridKey, customGrids.value).label,
                avatarName = session.selfName?.takeIf { it.isNotBlank() } ?: "—",
                regionName = session.region.value?.name ?: "—",
                connectionState = session.state.value.name,
                layoutPack = layout.value,
                palette = palette.value,
                telemetryLines = errorRecoveryManager.telemetryLogs.value.take(20).map {
                    "[${it.code}] ${it.category}: ${it.message}"
                },
            )
        }
        // Automatically capture breadcrumbs, flush on login & connectivity recovery, and rebind active UDP/Caps transport.
        scope.launch {
            var wasOnline = networkMonitor.isOnline.value
            networkMonitor.isOnline.collect { online ->
                if (online && !wasOnline) {
                    bugReporter.recordBreadcrumb("network", "Connectivity restored")
                    bugReporter.onConnectivityRestored()
                    val st = session.state.value
                    if (st == ConnectionState.CONNECTED || st == ConnectionState.RECONNECTING) {
                        session.voice.onNetworkHandover()
                    }
                } else if (!online && wasOnline) {
                    bugReporter.recordBreadcrumb("network", "Connectivity lost")
                }
                wasOnline = online
            }
        }
        NetworkHandoverCoordinator(
            scope = scope,
            networkMonitor = networkMonitor,
            connectionStateProvider = { session.state.value },
            onHandoverBreadcrumb = { gen, st ->
                if (st == ConnectionState.CONNECTED) {
                    bugReporter.recordBreadcrumb(
                        "network",
                        "Network handover (gen=$gen); probing active transport, voice, and parcel audio",
                    )
                } else if (st == ConnectionState.RECONNECTING) {
                    bugReporter.recordBreadcrumb(
                        "network",
                        "Network restored while reconnecting (gen=$gen); probing transport",
                    )
                }
            },
            withWakeLock = { reason, block ->
                powerAndWifiLocks.withWakeLock(reason) {
                    block()
                }
            },
            probeOrReconnect = { session.probeOrReconnectAfterHandover() },
            rebindTransport = { session.probeOrReconnectAfterHandover() },
            onVoiceHandover = { session.voice.onNetworkHandover() },
            onParcelAudioReconnect = {
                withContext(Dispatchers.Main) {
                    parcelAudio.reconnectActiveStreams()
                }
            },
        ).start()
        try {
            backgroundNotifications.start()
        } catch (t: Throwable) {
            val _ = bugReporter.captureException(
                throwable = t,
                title = "Background notification init failed",
            )
        }
        foregroundAlertRouter.start()
        startGroupNoticeChatLogging()
        bindForegroundLifecycle(scope, appInForeground, session)
        scope.launch {
            var lastRegionHandle: Long? = null
            session.region.collect { region ->
                val handle = region?.handle
                if (handle != null && lastRegionHandle != null && handle != lastRegionHandle) {
                    assetBlacklistStore.clearTemporary()
                }
                lastRegionHandle = handle
            }
        }
        scope.launch {
            session.isAgentPaused.collect { paused ->
                syncPowerWifiLock(agentPaused = paused)
            }
        }
        scope.launch {
            session.appearanceDraftResetRevision.drop(1).collect {
                val sid = session.selfId
                appearanceDraft.reset(selfId = sid, appearance = session.scene.avatarAppearance(sid))
            }
        }
        scope.launch {
            session.appearanceSyncState.collect { syncState ->
                appearanceDraft.onSyncStateChanged(syncState)
            }
        }
        scope.launch {
            session.scene.appearanceRevision.collect {
                val sid = session.selfId
                appearanceDraft.onAppearanceUpdate(sid, session.scene.avatarAppearance(sid))
            }
        }
        scope.launch {
            var reconnectWakeLockHeld = false
            session.state.collect { st ->
                bugReporter.recordBreadcrumb("session", "Connection state -> ${st.name}")
                syncPowerWifiLock(state = st)
                reconnectWakeLockHeld = syncReconnectWakeLockForState(
                    state = st,
                    currentlyHeld = reconnectWakeLockHeld,
                    locks = powerAndWifiLocks,
                )
                if (st == ConnectionState.CONNECTING) {
                    connectivityObserver.start()
                    syncForegroundService()
                }
                if (st == ConnectionState.RECONNECTING) {
                    connectivityObserver.start()
                    syncForegroundService(statusOverride = "Reconnecting…")
                }
                if (st == ConnectionState.CONNECTED) {
                    connectivityObserver.start()
                    wasConnected = true
                    userInitiatedLogout = false
                    lastDisconnectWasKick = false
                    autoReconnectController.cancel()
                    lastDisconnectNotice.value = null
                    bugReporter.onLoginCompleted()
                    val selfId = session.selfId
                    appearanceDraft.bindSelfId(selfId, session.scene.avatarAppearance(selfId))
                    if (selfId != null) {
                        val savedHover = prefs.avatarHoverHeight(selfId)
                        if (kotlin.math.abs(savedHover) > 0.005f) {
                            localHoverHeight.value = savedHover
                            session.setLocalHoverHeight(
                                zMeters = savedHover,
                                syncToGrid = true,
                            )
                        } else {
                            val serverHover = session.scene.avatarAppearance(selfId)?.hoverHeight?.z
                                ?.takeIf { it.isFinite() }
                                ?.coerceIn(ViewerSession.MIN_HOVER_HEIGHT, ViewerSession.MAX_HOVER_HEIGHT)
                                ?: 0f
                            localHoverHeight.value = if (kotlin.math.abs(serverHover) < 0.004f) 0f else serverHover
                        }
                    }
                    aoProfile.value = prefs.loadAoProfile(activeAccountKey())
                    assetBlacklistStore.loadPermanent(
                        entries = prefs.loadAssetBlacklist(activeAccountKey()),
                        clearTemporary = true,
                        selfAvatarId = session.selfId,
                    )
                    evaluateAoNow()
                    syncForegroundService()
                    flushPendingInboundActionsOnConnect()
                    chatHydrationJob?.cancel()
                    if (chatLogsEnabled.value && selfId != null) {
                        val accountKey = activeAccountKey()
                        chatHydrationJob = scope.launch(Dispatchers.IO) {
                            val recent = chatLogStore.loadRecentByChannel(accountKey)
                            if (recent.isEmpty()) return@launch
                            val hydrated = ChatHistoryHydrator.hydrate(
                                recordsByChannel = recent,
                                selfId = selfId,
                                knownNames = session.knownNames.value,
                                friends = session.friends.value,
                            )
                            if (session.state.value != ConnectionState.CONNECTED ||
                                session.selfId != selfId ||
                                activeAccountKey() != accountKey
                            ) {
                                return@launch
                            }
                            if (hydrated.chatEntries.isNotEmpty()) {
                                session.hydrateChatHistory(hydrated.chatEntries)
                            }
                            if (hydrated.groupEntries.isNotEmpty()) {
                                session.hydrateGroupChatHistory(hydrated.groupEntries)
                            }
                        }
                    }
                }
                if (st == ConnectionState.DISCONNECTED) {
                    chatHydrationJob?.cancel()
                    chatHydrationJob = null
                    session.clearHistoricalChat()
                    errorRecoveryManager.clearActiveError()
                    val reconnectAlreadyScheduled =
                        isAutoReconnectActive() &&
                            userWantsConnected &&
                            autoReconnect.value &&
                            !userInitiatedLogout &&
                            !lastDisconnectWasKick
                    val canStartAutoReconnect =
                        wasConnected &&
                            userWantsConnected &&
                            autoReconnect.value &&
                            !userInitiatedLogout &&
                            !lastDisconnectWasKick &&
                            canAutoReconnect()
                    val willAutoReconnect = reconnectAlreadyScheduled || canStartAutoReconnect
                    if (!willAutoReconnect) {
                        stopViewerService()
                    } else if (SessionLifecycleTracker.shouldStopService(st, willAutoReconnect, explicitDisconnect = userInitiatedLogout)) {
                        stopSessionForegroundService()
                    }
                    userInitiatedLogout = false
                    lastDisconnectWasKick = false
                    hoverSyncJob?.cancel()
                    localHoverHeight.value = 0f
                    appearanceDraft.reset(selfId = null, appearance = null)
                    pendingTeleportPrompt.value = null
                    pendingMapDestination.value = null
                    pendingChatCommandPrompt.value = null
                    groupInspectorJob?.cancel()
                    groupInspectorState.value = null
                    parcelInspectorJob?.cancel()
                    parcelInspectorState.value = null
                    paymentTarget.value = null
                    abuseReportTarget.value = null
                    groupTarget.value = null
                    conferenceTarget.value = null
                    groupNoticeTarget.value = null
                    peopleHubTab.value = null
                    notificationDrawerOpen.value = false
                    placesDrawerOpen.value = false
                    assetBlacklistStore.clearTemporary()
                    pendingMapRegionQuery.value = null
                    notificationPresentation.reset()
                    uiSoundPolicy.resetCooldowns()
                    backgroundNotifications.cancelAllBackgroundNotifications()
                    silencedIncomingCallId.value = null
                    incomingCallRingtone.stop()
                    VoiceCallNotifications.dismissIncomingCall(app)
                    subViews.reset()
                    unpackProgress.value = UnpackProgressState.Idle
                    miniMapState.update { it.copy(activeWaypoint = null) }
                    aoController.reset()
                    aoRuntime.value = AoRuntimeState(
                        enabled = aoProfile.value.enabled,
                        activeSetId = aoProfile.value.activeSet().id,
                        activeSetName = aoProfile.value.activeSet().name,
                    )
                    sharedRenderPool.clear()
                    if (canStartAutoReconnect) {
                        syncForegroundService(statusOverride = "Reconnecting…")
                        scheduleAutoReconnect()
                    }
                    wasConnected = false
                }
            }
        }
        // Synchronize UI hover sliders to authoritative server AvatarAppearance.hoverHeight.z
        // whenever no local hover override is pending.
        scope.launch {
            session.authoritativeSelfHoverHeight.collect { update ->
                val (_, serverHoverZ) = update ?: return@collect
                if (!session.hasPendingHoverHeightOverride) {
                    val clamped = serverHoverZ.coerceIn(ViewerSession.MIN_HOVER_HEIGHT, ViewerSession.MAX_HOVER_HEIGHT)
                    localHoverHeight.value = if (kotlin.math.abs(clamped) < 0.004f) 0f else clamped
                }
            }
        }
        // Clear any floating Mini-Map waypoint beacon whenever session autopilot returns to Idle
        // (arrival, manual movement, sit, teleport, disconnect, or /stop).
        scope.launch {
            session.autoPilot.collect { ap ->
                if (ap is AutoPilotState.Idle && miniMapState.value.activeWaypoint != null) {
                    miniMapState.update { it.copy(activeWaypoint = null) }
                }
            }
        }
        // Restore persisted Away/Busy auto-response messages into ViewerSession.
        session.updatePresenceConfig(
            PresenceConfig(
                status = PresenceStatus.ONLINE,
                awayMessage = prefs.awayMessage,
                busyMessage = prefs.busyMessage,
                busyAutoDeclineTp = prefs.busyAutoDeclineTp,
                busyAutoDeclineInventory = prefs.busyAutoDeclineInventory,
            ),
        )
        // Drive built-in client-side Animation Overrider whenever locomotion or AO profile changes.
        scope.launch {
            kotlinx.coroutines.flow.combine(
                session.state,
                session.locomotion,
                aoProfile,
            ) { st, _, _ -> st }.collect { st ->
                if (st == ConnectionState.CONNECTED) {
                    evaluateAoNow()
                }
            }
        }
        // Periodic 1s stand-cycling ticker for client-side AO when enabled & standing.
        scope.launch {
            runAoStandCycleLoop(
                powerProfile = session.powerProfile,
                intervalMs = 1_000L,
            ) {
                if (session.state.value == ConnectionState.CONNECTED && aoProfile.value.enabled) {
                    evaluateAoNow()
                }
            }
        }
        // Route live incoming simulator alerts and LoadURL records to toasts, modal dialogs, and sound cues.
        scope.launch {
            session.liveNotifications.collect { record ->
                notificationPresentation.onLiveNotification(record)
            }
        }
        // Play FRIEND_ONLINE chime when an unmuted friend comes online after initial roster load.
        scope.launch {
            var initialized = false
            var prevOnline = emptyMap<UUID, Boolean?>()
            session.friends.collect { friends ->
                if (friends.isEmpty()) {
                    if (session.state.value == ConnectionState.DISCONNECTED) {
                        initialized = false
                        prevOnline = emptyMap()
                    }
                    return@collect
                }
                if (!initialized) {
                    initialized = true
                    prevOnline = friends.associate { it.id to it.online }
                    return@collect
                }
                val muted = session.mutedIds.value
                val newlyOnlineFriend = friends.firstOrNull { f ->
                    f.online == true && prevOnline[f.id] != true && f.id !in muted
                }
                prevOnline = friends.associate { it.id to it.online }
                if (newlyOnlineFriend != null) {
                    playUiSound(UiSoundEffect.FRIEND_ONLINE, senderId = newlyOnlineFriend.id)
                }
            }
        }
        // Persist local chat & 1-to-1 IMs into per-account app-private transcripts.
        scope.launch(Dispatchers.IO) {
            var lastRecordedChatId = Long.MIN_VALUE
            session.chat.collect { entries ->
                if (!chatLogsEnabled.value) {
                    entries.filterNot { it.isHistorical }.lastOrNull()?.let {
                        lastRecordedChatId = maxOf(lastRecordedChatId, it.id)
                    }
                    return@collect
                }
                val account = activeAccountKey()
                for (e in entries) {
                    if (e.isHistorical) continue
                    if (e.id <= lastRecordedChatId) continue
                    lastRecordedChatId = e.id
                    if (e.kind == ChatKind.SYSTEM) continue
                    val (chKey, chLabel) = when (e.kind) {
                        ChatKind.IM -> {
                            val sid = e.sessionId?.toString() ?: e.fromId?.toString() ?: "im"
                            val partner = if (!e.outgoing) {
                                e.fromName.ifBlank { "IM" }
                            } else {
                                e.peerName?.takeIf { it.isNotBlank() }
                                    ?: e.fromId?.let { session.knownName(it) }
                                    ?: "IM"
                            }
                            "im_$sid" to "IM · $partner"
                        }

                        ChatKind.OBJECT_IM -> ChatLogStore.CHANNEL_LOCAL to "Local Chat"

                        ChatKind.LOCAL -> ChatLogStore.CHANNEL_LOCAL to "Local Chat"

                        ChatKind.SYSTEM -> continue
                    }
                    chatLogStore.append(
                        account,
                        ChatLogRecord(
                            timestampMs = e.timestampMs,
                            channelKey = chKey,
                            channelLabel = chLabel,
                            senderName = e.fromName.ifBlank { "Resident" },
                            message = e.text,
                            outgoing = e.outgoing,
                        ),
                    )
                }
            }
        }
        // Persist group chat transcripts into the same per-account app-private log store.
        scope.launch(Dispatchers.IO) {
            val lastRecordedGroupIds = HashMap<UUID, Long>()
            session.groupChat.collect { byGroup ->
                if (!chatLogsEnabled.value) {
                    for ((gid, list) in byGroup) {
                        list.filterNot { it.isHistorical }.maxOfOrNull { it.id }?.let { maxId ->
                            val prev = lastRecordedGroupIds[gid] ?: Long.MIN_VALUE
                            lastRecordedGroupIds[gid] = maxOf(prev, maxId)
                        }
                    }
                    return@collect
                }
                val account = activeAccountKey()
                for ((gid, list) in byGroup) {
                    val groupName = session.groups.value.firstOrNull { it.id == gid }?.name ?: "Group"
                    for (g in list) {
                        if (g.isHistorical) continue
                        val prev = lastRecordedGroupIds[gid] ?: Long.MIN_VALUE
                        if (g.id <= prev) continue
                        lastRecordedGroupIds[gid] = g.id
                        chatLogStore.append(
                            account,
                            ChatLogRecord(
                                timestampMs = g.timestampMs,
                                channelKey = "group_$gid",
                                channelLabel = "Group · $groupName",
                                senderName = g.fromName.ifBlank { "Resident" },
                                message = g.text,
                                outgoing = g.outgoing,
                            ),
                        )
                    }
                }
            }
        }
        scope.launch {
            // Breadcrumb only actual region changes: the region flow re-emits
            // on handshake/movement updates for the same region (issue #50).
            session.region
                .map { r -> r?.let { it.handle to it.name } }
                .distinctUntilChanged()
                .collect { r ->
                    r?.second?.takeIf { it.isNotBlank() }?.let { name ->
                        lastKnownRegionName = name
                        bugReporter.recordBreadcrumb("region", "Entered region $name")
                        if (session.state.value == ConnectionState.CONNECTED || session.state.value == ConnectionState.RECONNECTING) {
                            syncForegroundService()
                        }
                    }
                }
        }
        scope.launch {
            session.teleportHistory.collect { hist ->
                if (hist.recentLocations.isEmpty()) return@collect
                val activeGrid = prefs.gridKey
                val merged = TeleportHistoryFilter.mergeRecent(
                    incoming = hist.recentLocations,
                    existing = prefs.loadRecentTeleportLocations(activeGrid),
                )
                prefs.saveRecentTeleportLocations(activeGrid, merged)
                recentTeleportLocations.value = merged
            }
        }
        scope.launch {
            session.resolvedFavoriteLandmarks.collect { snapshot ->
                if (!snapshot.loaded) return@collect
                val gridKey = activeSessionGridKey.trim().ifEmpty { prefs.gridKey }
                val residentName = activeSessionResidentName.trim()
                    .ifEmpty { session.selfName?.trim().orEmpty() }
                    .ifEmpty { prefs.rememberedName.trim() }
                if (gridKey.isEmpty() || residentName.isEmpty()) return@collect
                val cached = snapshot.items.map { lm ->
                    CachedFavoriteLandmark(
                        name = lm.name,
                        regionName = lm.regionName,
                        x = lm.x,
                        y = lm.y,
                        z = lm.z,
                    )
                }
                prefs.saveCachedFavoriteLandmarks(gridKey, residentName, cached)
                cachedFavoritesRevision.value += 1L
            }
        }
        scope.launch {
            session.notices.collect { notice ->
                when (notice) {
                    is ViewerNotice.Error -> {
                        val isHandoverCircuitNoise = session.state.value == ConnectionState.RECONNECTING &&
                            notice.text == "The simulator did not answer the circuit request"
                        if (isHandoverCircuitNoise) {
                            bugReporter.recordBreadcrumb("session", "Suppressed transient rebind error: ${notice.text}")
                        } else if (!shouldReportSessionErrorNotice(session.state.value, notice)) {
                            playUiSound(UiSoundEffect.ALERT)
                            bugReporter.recordBreadcrumb(
                                "session",
                                "Expected session rejection (${notice.reasonCode ?: "notice"}): ${notice.text}",
                            )
                        } else {
                            playUiSound(UiSoundEffect.ALERT)
                            bugReporter.captureEvent(
                                severity = BugReportSeverity.NON_FATAL_ERROR,
                                title = "Session error: ${notice.text.take(80)}",
                                message = notice.text,
                            )
                        }
                    }

                    is ViewerNotice.Disconnected -> {
                        bugReporter.recordBreadcrumb("session", "Disconnected: ${notice.reason}")
                        if (notice.kicked) {
                            lastDisconnectWasKick = true
                            userWantsConnected = false
                            autoReconnectController.cancel()
                            stopViewerService()
                        }
                        if (!userInitiatedLogout) {
                            lastDisconnectNotice.value = DisconnectNotice(
                                reason = notice.reason,
                                regionName = session.region.value?.name ?: lastKnownRegionName,
                            )
                        }
                    }

                    is ViewerNotice.Teleport -> {
                        playUiSound(UiSoundEffect.TELEPORT, respectDoNotDisturb = false)
                        bugReporter.recordBreadcrumb("teleport", "Teleport notice: ${notice.text}")
                    }
                }
            }
        }
        scope.launch {
            errorRecoveryManager.activeError.collect { err ->
                if (err != null) {
                    val isExpectedHandoverRecovery =
                        !networkMonitor.isOnline.value ||
                            err.code == "CIRCUIT_TIMEOUT" ||
                            err.code == "TRANSPORT_REBIND"
                    if (isExpectedHandoverRecovery) {
                        bugReporter.recordBreadcrumb(
                            err.category,
                            "Transient recovery notice [${err.code}]: ${err.message} (attempts=${err.attempts})",
                        )
                    } else {
                        bugReporter.captureEvent(
                            severity = BugReportSeverity.NETWORK_ERROR,
                            // Title is code+category only (matching ErrorRecoveryComponents): the
                            // message suffix split one failure into two fingerprints/reports
                            // ("[CAPS_FETCH] caps" vs "[CAPS_FETCH] caps: Operation failed…").
                            title = "[${err.code}] ${err.category}",
                            message = err.message,
                            details = "attempts=${err.attempts}; details=${err.details ?: emptyMap<String, String>()}",
                        )
                    }
                }
            }
        }
        // Keep ViewerService foreground notification status synchronized with auto-reconnect state.
        scope.launch {
            autoReconnectState.collect { st ->
                when (st) {
                    is AutoReconnectState.WaitingForNetwork -> syncForegroundService(statusOverride = "Waiting for network…")

                    is AutoReconnectState.Scheduled -> syncForegroundService(statusOverride = "Reconnecting (${st.attempt}/${st.maxAttempts})…")

                    is AutoReconnectState.Attempting -> syncForegroundService(statusOverride = "Reconnecting (${st.attempt}/${st.maxAttempts})…")

                    is AutoReconnectState.Exhausted -> {
                        if (session.state.value == ConnectionState.DISCONNECTED) {
                            stopSessionForegroundService()
                        }
                    }

                    AutoReconnectState.Idle -> Unit
                }
            }
        }
        // Keep ViewerService notification, foreground type, active-call controls, and master mute
        // synchronized with live WebRTC voice (state, mute, call label), parcel media, and audio settings.
        scope.launch {
            val voiceSyncFlow = kotlinx.coroutines.flow.combine(
                session.voice.state,
                session.voice.voiceContinuityActive,
                session.voice.microphoneMuted,
                session.voice.activeCallLabel,
            ) { vs, continuityActive, muted, callLabel ->
                VoiceStateSync(
                    voiceState = vs,
                    voiceContinuityActive = continuityActive,
                    microphoneMuted = muted,
                    activeCallLabel = callLabel,
                )
            }
            kotlinx.coroutines.flow.combine(
                voiceSyncFlow,
                parcelAudio.state,
                audioSettings,
            ) { voice, pa, audio ->
                VoiceServiceSyncSnapshot(
                    voiceState = voice.voiceState,
                    voiceContinuityActive = voice.voiceContinuityActive,
                    microphoneMuted = voice.microphoneMuted,
                    activeCallLabel = voice.activeCallLabel,
                    musicName = pa.music.name,
                    mediaActive = pa.isAnyStreamActive,
                    nowPlayingBanner = pa.nowPlayingBanner,
                    masterMuted = audio.masterMuted,
                )
            }.collect { snap ->
                bugReporter.recordBreadcrumb(
                    "voice",
                    "Voice=${snap.voiceState.name} Continuity=${snap.voiceContinuityActive} Muted=${snap.microphoneMuted} Music=${snap.musicName} MasterMuted=${snap.masterMuted}",
                )
                val state = session.state.value
                if (state == ConnectionState.CONNECTED || state == ConnectionState.RECONNECTING) {
                    val voiceActive = snap.voiceState == VoiceSessionState.CONNECTED ||
                        snap.voiceState == VoiceSessionState.CONNECTING ||
                        snap.voiceContinuityActive
                    val statusText = if (state == ConnectionState.RECONNECTING) "Reconnecting…" else "Connected"
                    withContext(Dispatchers.Main) {
                        ViewerService.syncMediaAndVoice(
                            context = app,
                            statusText = statusText,
                            voiceActive = voiceActive,
                            voiceConnecting = snap.voiceState == VoiceSessionState.CONNECTING,
                            voiceMuted = snap.microphoneMuted,
                            voiceCallLabel = snap.activeCallLabel,
                            mediaActive = snap.mediaActive,
                            nowPlaying = snap.nowPlayingBanner,
                            foregroundEligible = appInForeground.value,
                            masterMuted = snap.masterMuted,
                        )
                    }
                }
            }
        }
        // Route incoming WebRTC voice call alerts respecting Do Not Disturb, the Incoming Voice Calls
        // toggle, foreground/background state, and foreground Silence actions.
        scope.launch {
            kotlinx.coroutines.flow.combine(
                session.voice.incomingCall,
                session.doNotDisturb,
                notifyIncomingVoiceCalls,
                appInForeground,
                silencedIncomingCallId,
            ) { incoming, dnd, notifyCalls, inForeground, silencedId ->
                IncomingCallAlertSnapshot(
                    incoming = incoming,
                    doNotDisturb = dnd,
                    notifyIncomingVoiceCalls = notifyCalls,
                    appInForeground = inForeground,
                    silencedCallId = silencedId,
                )
            }.collect { snap ->
                val incoming = snap.incoming
                if (incoming == null || (snap.silencedCallId != null && snap.silencedCallId != incoming.callId)) {
                    if (silencedIncomingCallId.value != null) {
                        silencedIncomingCallId.value = null
                    }
                }
                val mode = resolveIncomingCallAlertMode(
                    incoming = incoming,
                    doNotDisturb = snap.doNotDisturb,
                    notifyIncomingVoiceCalls = snap.notifyIncomingVoiceCalls,
                    appInForeground = snap.appInForeground,
                    silencedCallId = snap.silencedCallId,
                )
                withContext(Dispatchers.Main) {
                    when (mode) {
                        IncomingCallAlertMode.FOREGROUND_RINGTONE -> {
                            VoiceCallNotifications.dismissIncomingCall(app)
                            if (incoming != null) {
                                incomingCallRingtone.start(incoming.callId)
                            }
                        }

                        IncomingCallAlertMode.BACKGROUND_NOTIFICATION -> {
                            incomingCallRingtone.stop()
                            if (incoming != null) {
                                val _ = VoiceCallNotifications.showIncomingCall(app, incoming)
                            }
                        }

                        IncomingCallAlertMode.NONE -> {
                            incomingCallRingtone.stop()
                            VoiceCallNotifications.dismissIncomingCall(app)
                        }
                    }
                }
            }
        }
        // Collect voice lifecycle events even when VoiceUi is closed so timed-out incoming calls
        // are always persisted in Notification Center and surface a missed-call notification.
        scope.launch {
            session.voice.events.collect { event ->
                if (event is app.linkpoint.core.voice.VoiceEvent.IncomingCallTimedOut) {
                    handleIncomingVoiceCallTimedOut(event.call)
                }
            }
        }
        // Push throttled SessionPresenceSnapshot updates from ViewerService to the Glance widget
        // and Quick Settings tiles whenever region, online friends, unread IMs, voice, or away state changes.
        scope.launch {
            val corePresenceFlow = kotlinx.coroutines.flow.combine(
                session.state,
                session.region,
                session.friends,
                session.chatUnreadState,
            ) { state, region, friends, unread ->
                PresenceCoreState(
                    connectionState = state,
                    regionName = region?.name?.takeIf { it.isNotBlank() } ?: lastKnownRegionName,
                    onlineFriendsCount = friends.count { it.online == true },
                    unreadImCount = unread.messagesTotal,
                )
            }
            val controlsFlow = kotlinx.coroutines.flow.combine(
                session.voice.state,
                session.voice.voiceContinuityActive,
                session.voice.microphoneMuted,
                session.presenceConfig,
            ) { voiceState, voiceContinuityActive, micMuted, presenceCfg ->
                PresenceControlsState(
                    voiceActive = voiceState == VoiceSessionState.CONNECTED ||
                        voiceState == VoiceSessionState.CONNECTING ||
                        voiceContinuityActive,
                    voiceMuted = micMuted,
                    presenceStatus = presenceCfg.status,
                )
            }
            kotlinx.coroutines.flow.combine(corePresenceFlow, controlsFlow) { core, controls ->
                core to controls
            }.collect { (core, controls) ->
                val _ = ViewerService.publishPresenceSnapshot(
                    context = app,
                    connectionState = core.connectionState,
                    regionName = core.regionName,
                    onlineFriendsCount = core.onlineFriendsCount,
                    unreadImCount = core.unreadImCount,
                    voiceActive = controls.voiceActive,
                    voiceMuted = controls.voiceMuted,
                    presenceStatus = controls.presenceStatus,
                )
            }
        }
        // Keep Android dynamic launcher shortcuts (most recent saved account + top favorite landmark)
        // synchronized whenever savedAccounts, favoriteLandmarks, or appLanguageTag change.
        scope.launch {
            kotlinx.coroutines.flow.combine(
                savedAccounts,
                session.favoriteLandmarks,
                appLanguageTag,
            ) { accounts, landmarks, _ ->
                accounts to landmarks
            }.collect { (accounts, landmarks) ->
                try {
                    LauncherShortcutPublisher.publish(app, accounts, landmarks)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    val _ = bugReporter.captureException(
                        throwable = t,
                        title = "Launcher shortcut sync failed",
                    )
                }
            }
        }
    }

    private data class PresenceCoreState(
        val connectionState: ConnectionState,
        val regionName: String?,
        val onlineFriendsCount: Int,
        val unreadImCount: Int,
    )

    private data class PresenceControlsState(
        val voiceActive: Boolean,
        val voiceMuted: Boolean,
        val presenceStatus: PresenceStatus,
    )

    private data class VoiceStateSync(
        val voiceState: VoiceSessionState,
        val voiceContinuityActive: Boolean,
        val microphoneMuted: Boolean,
        val activeCallLabel: String?,
    )

    private data class VoiceServiceSyncSnapshot(
        val voiceState: VoiceSessionState,
        val voiceContinuityActive: Boolean,
        val microphoneMuted: Boolean,
        val activeCallLabel: String?,
        val musicName: String,
        val mediaActive: Boolean,
        val nowPlayingBanner: String?,
        val masterMuted: Boolean,
    )

    private data class IncomingCallAlertSnapshot(
        val incoming: app.linkpoint.core.voice.IncomingVoiceCall?,
        val doNotDisturb: Boolean,
        val notifyIncomingVoiceCalls: Boolean,
        val appInForeground: Boolean,
        val silencedCallId: String?,
    )

    fun silenceIncomingCallRingtone() {
        val currentCallId = session.voice.incomingCall.value?.callId
        if (currentCallId != null) {
            silencedIncomingCallId.value = currentCallId
        }
        incomingCallRingtone.stop()
        VoiceCallNotifications.dismissIncomingCall(app)
    }

    fun acceptIncomingVoiceCall(callId: String?) {
        val normalizedCallId = callId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val pending = session.voice.incomingCall.value
        if (pending == null) {
            incomingCallRingtone.stop()
            VoiceCallNotifications.dismissIncomingCall(app)
            return
        }
        if (!matchesIncomingCallForAccept(normalizedCallId, pending.callId)) {
            return
        }
        incomingCallRingtone.stop()
        VoiceCallNotifications.dismissIncomingCall(app)
        if (appInForeground.value) {
            syncVoiceAndMediaForegroundService(
                snapshot = currentVoiceServiceSyncSnapshot().copy(
                    voiceState = VoiceSessionState.CONNECTING,
                    activeCallLabel = pending.label,
                ),
                foregroundEligible = true,
            )
        }
        scope.launch {
            val _ = runCatching { session.acceptIncomingVoiceCall(normalizedCallId) }
        }
    }

    fun rejectIncomingVoiceCall(callId: String? = null) {
        incomingCallRingtone.stop()
        VoiceCallNotifications.dismissIncomingCall(app)
        session.rejectIncomingVoiceCall(callId)
    }

    fun toggleVoiceMute() {
        val current = session.voice.microphoneMuted.value
        session.voice.setMicrophoneMuted(!current)
    }

    fun hangUpVoiceCall() {
        scope.launch {
            val _ = runCatching { session.leaveVoice() }
        }
    }

    fun openVoiceCallUi() {
        requestAppNavigation(tab = "WORLD", worldTool = "VOICE_MIXER")
    }

    internal suspend fun handleIncomingVoiceCallTimedOut(call: app.linkpoint.core.voice.IncomingVoiceCall) {
        val _ = session.recordMissedVoiceCall(call)
        withContext(Dispatchers.Main) {
            VoiceCallNotifications.dismissIncomingCall(app)
            if (shouldPostMissedVoiceCallNotification(session.doNotDisturb.value)) {
                val _ = VoiceCallNotifications.showMissedCall(app, call)
            }
        }
    }

    /** Initiates a return P2P or group voice call from a missed-call card or notification. */
    fun callBackMissedVoiceCall(
        sessionId: UUID,
        label: String,
        isGroupCall: Boolean,
        targetAgentId: UUID? = null,
        notificationId: String? = null,
    ) {
        notificationId?.let { session.markNotificationRead(it) }
        VoiceCallNotifications.dismissMissedCall(app, sessionId.toString())
        openVoiceCallUi()
        scope.launch {
            val _ = runCatching {
                session.startVoiceCall(
                    sessionId = sessionId,
                    label = label,
                    isGroupCall = isGroupCall,
                    targetAgentId = targetAgentId,
                )
            }
        }
    }

    fun setVoicePttEnabled(enabled: Boolean) {
        prefs.voicePttEnabled = enabled
        session.voice.setPttEnabled(enabled)
    }

    fun setVoicePttToggleMode(toggle: Boolean) {
        prefs.voicePttToggleMode = toggle
        session.voice.setPttToggleMode(toggle)
    }

    fun login(
        grid: Grid,
        name: String,
        password: String,
        remember: Boolean,
        start: String,
        mfaToken: String,
        savePassword: Boolean = prefs.savePasswordEnabled,
        tosAccepted: Boolean = prefs.tosAccepted(grid.key),
    ) {
        if (loginUi.value is LoginUi.Working || session.state.value != ConnectionState.DISCONNECTED) return
        val isLocalGrid = grid.key == Grid.LOCAL.key
        // TPV compliance: never assert agree_to_tos on the user's behalf for external grids.
        // The login screen presents the grid's Terms of Service and collects explicit acceptance first.
        // The built-in On-device Local Region is hosted locally on this device and has no external ToS.
        if (!isLocalGrid && !tosAccepted) {
            loginUi.value = LoginUi.Failed(
                message = "Please read and accept ${grid.label}'s Terms of Service on the login screen before logging in.",
                code = "terms",
            )
            return
        }
        userWantsConnected = true
        lastDisconnectWasKick = false
        autoReconnectController.resetIfExhausted()
        retainedGrid = grid
        retainedName = name
        retainedSecret = if (isLocalGrid) "" else password
        retainedRemember = remember
        activeEndpointPolicy.set(endpointPolicyForGrid(grid))
        loginUi.value = LoginUi.Working
        lastDisconnectNotice.value = null
        userInitiatedLogout = false
        loginJob?.cancel()
        loginJob = scope.launch {
            val cleanToken = LoginClient.sanitizeMfaToken(mfaToken)
            val heldBackgroundWakeLock = !appInForeground.value
            if (heldBackgroundWakeLock) {
                powerAndWifiLocks.acquireHandshakeWakeLock("login_handshake")
            }
            connectivityObserver.start()
            try {
                var effectiveGrid = grid
                var effectivePassword = password
                if (isLocalGrid) {
                    val readyStatus = ensureLocalGridReady(
                        startLocalGrid = { startLocalGrid(prefs.localGridShareable) },
                    )
                    if (readyStatus is LocalGridStatus.Failed) {
                        loginUi.value = LoginUi.Failed(readyStatus.message)
                        if (session.state.value == ConnectionState.DISCONNECTED && !isAutoReconnectActive()) {
                            stopSessionForegroundService()
                        }
                        return@launch
                    }
                    val target = resolveLocalLoginTarget(
                        grid = grid,
                        enteredPassword = password,
                        readyStatus = readyStatus,
                        activeSecret = LocalGridRuntime.activeSecret(),
                    )
                    effectiveGrid = target.grid
                    effectivePassword = target.password
                }
                val req = LoginRequest(
                    grid = effectiveGrid,
                    username = name,
                    password = effectivePassword,
                    start = start,
                    mfaToken = cleanToken,
                    // Never send a stored trusted-device hash alongside a fresh TOTP code.
                    mfaHash = if (cleanToken.isNotEmpty()) "" else prefs.mfaHash(grid.key, name),
                    deviceId = prefs.deviceId,
                    platformVersion = "Android ${Build.VERSION.RELEASE}",
                    // The real CI-stamped build version, so the grid sees the actual build.
                    viewerVersion = AppVersion.read(app).versionName,
                    tosAccepted = true,
                    criticalRead = criticalMessageSeenGridKey == grid.key,
                )
                val result = LoginClient.login(http, req)
                if (remember) {
                    result.mfaHash?.let { prefs.saveMfaHash(grid.key, name, it) }
                } else {
                    prefs.clearMfaHash(grid.key, name)
                }
                prefs.gridKey = grid.key
                prefs.remember = remember
                prefs.savePasswordEnabled = savePassword
                prefs.startLocation = start
                prefs.rememberedName = if (remember) name else ""
                if (!isLocalGrid) {
                    if (savePassword && remember) {
                        prefs.savePassword(grid.key, name, password)
                    } else {
                        prefs.clearSavedPassword(grid.key, name)
                    }
                }
                if (remember && name.trim().isNotEmpty()) {
                    savedAccounts.value = prefs.upsertSavedAccount(
                        SavedAccountProfile(
                            gridKey = grid.key,
                            gridLabel = grid.label,
                            residentName = name.trim(),
                            startLocation = start.ifBlank { "last" },
                            lastLoginMs = System.currentTimeMillis(),
                        ),
                    )
                }
                savedPasswordCount.value = prefs.savedPasswordCount()
                activeSessionGridKey = grid.key
                activeSessionResidentName = name.trim().ifEmpty { "${result.firstName} ${result.lastName}".trim() }
                switchActiveGridCache(grid)
                recentTeleportLocations.value = prefs.loadRecentTeleportLocations(grid.key)
                session.connect(result, grid)
                clearLoginFormDraft()
                loginUi.value = LoginUi.Idle
            } catch (e: kotlinx.coroutines.CancellationException) {
                loginUi.value = LoginUi.Idle
                throw e
            } catch (e: LoginFailure) {
                // A critical-message refusal has now actually displayed the grid's message to
                // the user (LoginUi.Failed shows it), so the next attempt for this grid may
                // honestly assert read_critical.
                if (e.code == "critical_message") criticalMessageSeenGridKey = grid.key
                if (e.mfaRequired) {
                    // Purge any stale or expired trusted-device hash so retries submit cleanly.
                    prefs.clearMfaHash(grid.key, name)
                    stopViewerService()
                    loginUi.value = LoginUi.NeedsMfa(
                        message = e.message,
                        rejectedCode = e.code == "mfa_failed" || e.reason == "mfa_failure" || cleanToken.isNotEmpty(),
                    )
                } else {
                    loginUi.value = LoginUi.Failed(e.message, code = e.code)
                }
                if (session.state.value == ConnectionState.DISCONNECTED && !isAutoReconnectActive()) {
                    stopSessionForegroundService()
                }
            } catch (e: IllegalArgumentException) {
                loginUi.value = LoginUi.Failed(e.message ?: "Check the details you entered")
                if (session.state.value == ConnectionState.DISCONNECTED && !isAutoReconnectActive()) {
                    stopSessionForegroundService()
                }
            } catch (e: Exception) {
                loginUi.value = LoginUi.Failed("Could not connect: ${e.message ?: e::class.simpleName}")
                if (session.state.value == ConnectionState.DISCONNECTED && !isAutoReconnectActive()) {
                    stopSessionForegroundService()
                }
            } finally {
                if (heldBackgroundWakeLock) {
                    powerAndWifiLocks.releaseHandshakeWakeLock("login_handshake")
                }
                if (loginJob === kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]) {
                    loginJob = null
                }
            }
        }
    }

    /** Immediately cancels any in-flight login HTTP request, auto-reconnect loop, region handshake, or logout wait. */
    fun cancelLogin() {
        userWantsConnected = false
        autoReconnectController.cancel()
        loginJob?.cancel()
        loginJob = null
        loginUi.value = LoginUi.Idle
        if (session.state.value == ConnectionState.CONNECTING || session.state.value == ConnectionState.LOGGING_OUT) {
            userInitiatedLogout = true
            scope.launch {
                session.cancelConnection()
                stopViewerService()
            }
        } else if (session.state.value == ConnectionState.DISCONNECTED) {
            stopViewerService()
        }
    }

    fun dismissDisconnectNotice() {
        lastDisconnectNotice.value = null
    }

    /** Manually retries pending recovery tasks and requests coordinated transport recovery if active. */
    fun retryActiveRecovery() {
        scope.launch {
            errorRecoveryManager.clearActiveError()
            errorRecoveryManager.processRetryQueue()
            if (session.state.value == ConnectionState.RECONNECTING || session.state.value == ConnectionState.CONNECTED) {
                session.requestTransportRecovery(TransportRecoveryTrigger.MANUAL)
            }
        }
    }

    fun clearLoginPrompt() {
        if (loginUi.value is LoginUi.NeedsMfa || loginUi.value is LoginUi.Failed) {
            loginUi.value = LoginUi.Idle
        }
    }

    fun savedCustomCameraSnap(): CameraSnapAngle? = CameraSnapAngle.parse(prefs.customCameraSnapRaw)

    fun saveCustomCameraSnap(angle: CameraSnapAngle) {
        prefs.customCameraSnapRaw = angle.serialize()
    }

    fun clearCustomCameraSnap() {
        prefs.customCameraSnapRaw = ""
    }

    fun clearSavedPasswordFor(gridKey: String, name: String) {
        prefs.clearSavedPassword(gridKey, name)
        savedPasswordCount.value = prefs.savedPasswordCount()
    }

    fun clearAllSavedPasswords() {
        prefs.clearAllSavedPasswords()
        savedPasswordCount.value = prefs.savedPasswordCount()
    }

    fun refreshCacheOverview() {
        scope.launch(Dispatchers.IO) {
            cacheOverview.value = caches.overview()
        }
    }

    fun setCacheTotalLimitMb(limitMb: Int) {
        prefs.cacheTotalLimitMb = limitMb
        val applied = prefs.cacheTotalLimitMb
        cacheTotalLimitMb.value = applied
        scope.launch(Dispatchers.IO) {
            caches.setTotalLimitMb(applied)
            val needsStreamReset = streamingCache.streamingBytesUsed() > caches.bucketLimitBytes(CacheBucket.STREAMING)
            if (needsStreamReset) {
                withContext(Dispatchers.Main) { parcelAudio.releaseActivePlayersForCacheReset() }
            }
            streamingCache.reconfigure(
                newRootDir = caches.rootDirectory(),
                newStreamingLimitBytes = caches.bucketLimitBytes(CacheBucket.STREAMING),
                newDownloadsLimitBytes = caches.bucketLimitBytes(CacheBucket.DOWNLOADS),
                newStreamingEnabled = caches.isBucketEnabled(CacheBucket.STREAMING),
                newDownloadsEnabled = caches.isBucketEnabled(CacheBucket.DOWNLOADS),
            )
            caches.enforceGlobalBudget()
            cacheOverview.value = caches.overview()
            if (needsStreamReset) {
                withContext(Dispatchers.Main) { parcelAudio.reconnectActiveStreams() }
            }
        }
    }

    /**
     * Switch all disk and in-memory caches to [grid]'s isolated namespace before connecting to a
     * session on that grid, preventing cross-grid asset/UUID collisions and data leakage.
     */
    private suspend fun switchActiveGridCache(grid: Grid) {
        val targetKey = GridCacheKey.fromGrid(grid)
        prefs.activeGridCacheKey = targetKey
        activeGridDisplayLabel.value = grid.label
        session.setActiveGrid(grid)
        if (targetKey == caches.activeGridKey()) {
            activeGridCacheKey.value = targetKey
            return
        }
        withContext(Dispatchers.Main) { parcelAudio.releaseActivePlayersForCacheReset() }
        withContext(Dispatchers.IO) {
            backgroundCache.resetPendingWrites()
            clearInMemoryAssetCaches(clearStagedSoundFiles = false)
            caches.switchGrid(targetKey)
            val newGridRoot = caches.rootDirectory()
            soundController.switchCacheDirectory(File(newGridRoot, "sound_stage"))
            streamingCache.reconfigure(
                newRootDir = newGridRoot,
                newStreamingLimitBytes = caches.bucketLimitBytes(CacheBucket.STREAMING),
                newDownloadsLimitBytes = caches.bucketLimitBytes(CacheBucket.DOWNLOADS),
                newStreamingEnabled = caches.isBucketEnabled(CacheBucket.STREAMING),
                newDownloadsEnabled = caches.isBucketEnabled(CacheBucket.DOWNLOADS),
            )
            activeGridCacheKey.value = targetKey
            cacheOverview.value = caches.overview()
            backgroundCache.requestSweep(force = false)
        }
    }

    private fun clearInMemoryAssetCaches(clearStagedSoundFiles: Boolean) {
        textures.clear()
        sculpts.clear()
        meshes.clear()
        materials.clear()
        legacyMaterials.clear()
        animations.clear()
        sounds.clear()
        session.settingsAssets.clear()
        sharedRenderPool.clear()
        streamingCache.clearMemoryCache()
        if (clearStagedSoundFiles) {
            soundController.clearStagedSounds()
        }
    }

    fun setCacheLocationExternal(external: Boolean) {
        val effectiveExternal = external && hasExternalCacheDir
        prefs.cacheLocationExternal = effectiveExternal
        scope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { parcelAudio.releaseActivePlayersForCacheReset() }
            backgroundCache.resetPendingWrites()
            val newRoot = resolveCacheRoot(effectiveExternal)
            streamingCache.clearStreamingCache()
            streamingCache.clearDownloadsExtraCache()
            caches.configureLocation(newRoot, isExternal = effectiveExternal, clearOldLocation = true)
            val activeGridRoot = caches.rootDirectory()
            soundController.switchCacheDirectory(File(activeGridRoot, "sound_stage"))
            streamingCache.reconfigure(
                newRootDir = activeGridRoot,
                newStreamingLimitBytes = caches.bucketLimitBytes(CacheBucket.STREAMING),
                newDownloadsLimitBytes = caches.bucketLimitBytes(CacheBucket.DOWNLOADS),
                newStreamingEnabled = caches.isBucketEnabled(CacheBucket.STREAMING),
                newDownloadsEnabled = caches.isBucketEnabled(CacheBucket.DOWNLOADS),
            )
            cacheOverview.value = caches.overview()
            withContext(Dispatchers.Main) { parcelAudio.reconnectActiveStreams() }
        }
    }

    fun setCacheBucketEnabled(bucket: CacheBucket, enabled: Boolean) {
        prefs.setCacheBucketEnabled(bucket, enabled)
        scope.launch(Dispatchers.IO) {
            if (bucket == CacheBucket.STREAMING && !enabled) {
                withContext(Dispatchers.Main) { parcelAudio.releaseActivePlayersForCacheReset() }
            }
            caches.setBucketEnabled(bucket, enabled)
            streamingCache.reconfigure(
                newRootDir = caches.rootDirectory(),
                newStreamingLimitBytes = caches.bucketLimitBytes(CacheBucket.STREAMING),
                newDownloadsLimitBytes = caches.bucketLimitBytes(CacheBucket.DOWNLOADS),
                newStreamingEnabled = caches.isBucketEnabled(CacheBucket.STREAMING),
                newDownloadsEnabled = caches.isBucketEnabled(CacheBucket.DOWNLOADS),
            )
            caches.enforceGlobalBudget()
            cacheOverview.value = caches.overview()
            if (bucket == CacheBucket.STREAMING && !enabled) {
                withContext(Dispatchers.Main) { parcelAudio.reconnectActiveStreams() }
            }
        }
    }

    fun clearCacheBucket(bucket: CacheBucket) {
        scope.launch(Dispatchers.IO) {
            if (bucket == CacheBucket.STREAMING) {
                withContext(Dispatchers.Main) { parcelAudio.releaseActivePlayersForCacheReset() }
            }
            backgroundCache.resetPendingWrites()
            when (bucket) {
                CacheBucket.SOUNDS -> {
                    sounds.clear()
                    soundController.clearStagedSounds()
                }

                CacheBucket.TEXTURES -> {
                    textures.clear()
                    sharedRenderPool.clear()
                }

                CacheBucket.MESHES_ASSETS -> {
                    meshes.clear()
                    sculpts.clear()
                    animations.clear()
                    sharedRenderPool.clear()
                }

                CacheBucket.GLTF_ASSETS -> {
                    materials.clear()
                    legacyMaterials.clear()
                }

                CacheBucket.DOWNLOADS -> {
                    streamingCache.clearMemoryCache()
                }

                CacheBucket.STREAMING -> Unit
            }
            caches.clearBucket(bucket)
            cacheOverview.value = caches.overview()
            if (bucket == CacheBucket.STREAMING) {
                withContext(Dispatchers.Main) { parcelAudio.reconnectActiveStreams() }
            }
        }
    }

    /** Clear all cache buckets for the currently active grid only, leaving other grids intact. */
    fun clearAllCaches() {
        scope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { parcelAudio.releaseActivePlayersForCacheReset() }
            backgroundCache.resetPendingWrites()
            clearInMemoryAssetCaches(clearStagedSoundFiles = true)
            caches.clearAll()
            cacheOverview.value = caches.overview()
            withContext(Dispatchers.Main) { parcelAudio.reconnectActiveStreams() }
        }
    }

    /** Clear cached data across ALL grids (active + inactive grids + any legacy un-namespaced caches). */
    fun clearAllGridCaches() {
        scope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { parcelAudio.releaseActivePlayersForCacheReset() }
            backgroundCache.resetPendingWrites()
            clearInMemoryAssetCaches(clearStagedSoundFiles = true)
            caches.clearAllGrids()
            cacheOverview.value = caches.overview()
            withContext(Dispatchers.Main) { parcelAudio.reconnectActiveStreams() }
        }
    }

    fun setCacheAutoPurgeEnabled(enabled: Boolean) {
        prefs.cacheAutoPurgeEnabled = enabled
        cacheAutoPurgeEnabled.value = enabled
        scope.launch(Dispatchers.IO) {
            caches.setDiskSpacePolicy(
                caches.diskSpacePolicy().copy(autoPurgeEnabled = enabled),
            )
            if (enabled) {
                backgroundCache.runMaintenanceNow(forceSweep = false)
            } else {
                cacheOverview.value = caches.overview()
            }
        }
    }

    fun setCacheMinFreeDiskMb(minFreeMb: Int) {
        prefs.cacheMinFreeDiskMb = minFreeMb
        val applied = prefs.cacheMinFreeDiskMb
        cacheMinFreeDiskMb.value = applied
        scope.launch(Dispatchers.IO) {
            caches.setDiskSpacePolicy(
                caches.diskSpacePolicy().copy(
                    minFreeDiskBytes = applied.toLong() * AssetCacheManager.BYTES_PER_MIB,
                ),
            )
            backgroundCache.runMaintenanceNow(forceSweep = false)
        }
    }

    fun runBackgroundCacheMaintenanceNow() {
        scope.launch(Dispatchers.IO) {
            backgroundCache.runMaintenanceNow(forceSweep = true)
        }
    }

    private fun canAutoReconnect(): Boolean {
        val grid = retainedGrid ?: return false
        val secret = retainedSecret.ifEmpty { prefs.savedPassword(grid.key, retainedName) }
        val hasLocalSecret = grid.key == Grid.LOCAL.key && LocalGridRuntime.activeSecret() != null
        return canAutoReconnectCredentials(
            grid = grid,
            name = retainedName,
            secret = secret,
            hasLocalSecret = hasLocalSecret,
        )
    }

    private fun isAutoReconnectActive(): Boolean = autoReconnectState.value.let { it != AutoReconnectState.Idle && it !is AutoReconnectState.Exhausted }

    private fun updateForegroundServiceStatus(status: String) {
        syncForegroundService(statusOverride = status)
    }

    private fun stopViewerService() {
        connectivityObserver.stop()
        powerAndWifiLocks.releaseAll()
        val _ = runCatching { app.stopService(Intent(app, ViewerService::class.java)) }
    }

    private fun startOrUpdateViewerService(statusText: String = "Connected") {
        syncForegroundService(statusOverride = statusText)
    }

    /**
     * Lumiya Reconnect(): after an unexpected disconnect, re-login at "last"
     * with the retained credentials using bounded exponential backoff (up to 10 attempts).
     * Pauses while offline, wakes early on network handover, and stops on explicit
     * logout, MFA demand, or success while keeping [ViewerService] alive throughout.
     */
    private fun scheduleAutoReconnect() {
        val grid = retainedGrid ?: return
        val name = retainedName
        val secret = retainedSecret.ifEmpty { prefs.savedPassword(grid.key, name) }
        val remember = retainedRemember
        val hasLocalSecret = grid.key == Grid.LOCAL.key && LocalGridRuntime.activeSecret() != null
        if (!canAutoReconnectCredentials(grid, name, secret, hasLocalSecret)) return
        connectivityObserver.start()
        autoReconnectController.start(
            shouldContinue = {
                userWantsConnected &&
                    autoReconnect.value &&
                    session.state.value != ConnectionState.CONNECTED
            },
            onAttemptStarting = { attempt, maxAttempts ->
                bugReporter.recordBreadcrumb("session", "Auto-reconnect attempt $attempt/$maxAttempts")
            },
            attemptReconnect = {
                if (!userWantsConnected || session.state.value != ConnectionState.DISCONNECTED) {
                    return@start if (session.state.value == ConnectionState.CONNECTED) {
                        ReconnectAttemptResult.CONNECTED
                    } else {
                        ReconnectAttemptResult.ABORT
                    }
                }
                powerAndWifiLocks.withWakeLock("auto_reconnect_attempt") {
                    login(
                        grid = grid,
                        name = name,
                        password = secret,
                        remember = remember,
                        start = "last",
                        mfaToken = "",
                        savePassword = prefs.savePasswordEnabled,
                        tosAccepted = true,
                    )
                    awaitReconnectAttempt(
                        isUserWantingConnected = { userWantsConnected },
                        connectionState = { session.state.value },
                        loginUiState = { loginUi.value },
                        onNeedsMfa = { stopViewerService() },
                        onTimeoutCleanup = {
                            loginJob?.cancel()
                            loginJob = null
                            session.cancelConnection()
                            loginUi.value = LoginUi.Idle
                        },
                    )
                }
            },
            onExhausted = { attempts ->
                bugReporter.recordBreadcrumb("session", "Auto-reconnect gave up after $attempts attempts")
                if (session.state.value == ConnectionState.DISCONNECTED) {
                    stopViewerService()
                }
            },
        )
    }

    /** Routes a tapped background notification deep link to the target chat thread or drawer. */
    fun handleNotificationDeepLink(deepLink: NotificationDeepLink) {
        applyNotificationDeepLink(
            deepLink = deepLink,
            knownName = session::knownName,
            knownGroupName = { gid -> session.groups.value.firstOrNull { it.id == gid }?.name },
            knownConferenceName = { sid -> session.conferenceSessions.value[sid]?.title },
            openPrivateIm = { targetId, label ->
                imTarget.value = targetId to label
                backgroundNotifications.clearPrivateIm(targetId)
            },
            openConferenceChat = { sessionId, label ->
                conferenceTarget.value = sessionId to label
                backgroundNotifications.clearConferenceChat(sessionId)
            },
            openGroupChat = { groupId, label, showNotices ->
                if (showNotices) {
                    groupNoticeTarget.value = groupId
                }
                groupTarget.value = groupId to label
                backgroundNotifications.clearGroupChat(groupId)
            },
            openLocalChat = {
                chatTabTarget.value = (++chatNavSeq) to 0
                requestAppNavigation(tab = "CHAT")
                backgroundNotifications.clearLocalChat()
            },
            openChatTab = { tabMode ->
                chatTabTarget.value = (++chatNavSeq) to tabMode
                requestAppNavigation(tab = "CHAT")
            },
            openWorldAlerts = { openNotificationDrawer() },
        )
        if (deepLink.reconnect) {
            when (session.state.value) {
                ConnectionState.RECONNECTING -> retryActiveRecovery()

                ConnectionState.DISCONNECTED -> {
                    userWantsConnected = true
                    autoReconnectController.resetIfExhausted()
                    scheduleAutoReconnect()
                }

                else -> Unit
            }
        }
    }

    /**
     * Persists incoming group notices to the chat log store (always active when chat logging is
     * enabled, regardless of foreground or Do Not Disturb state) and forwards them to
     * [backgroundNotifications].
     */
    private fun startGroupNoticeChatLogging() {
        scope.launch {
            val seenNoticeIds = HashSet<UUID>()
            var firstEmission = true
            session.groupNotices.collect { notices ->
                if (notices.isEmpty()) {
                    seenNoticeIds.clear()
                    firstEmission = false
                    return@collect
                }
                if (firstEmission) {
                    firstEmission = false
                    for (n in notices) seenNoticeIds.add(n.id)
                    return@collect
                }
                val account = activeAccountKey()
                for (notice in notices) {
                    if (!seenNoticeIds.add(notice.id)) continue
                    if (chatLogsEnabled.value) {
                        val groupLabel = notice.groupName.takeIf { it.isNotBlank() && it != "—" } ?: "Group"
                        val logText = buildString {
                            if (notice.subject.isNotBlank()) append("[Notice] ").append(notice.subject.trim())
                            if (notice.body.isNotBlank()) {
                                if (isNotEmpty()) append(" — ")
                                append(notice.body.trim())
                            }
                        }
                        if (logText.isNotEmpty()) {
                            chatLogStore.append(
                                account,
                                ChatLogRecord(
                                    timestampMs = notice.timestampMs,
                                    channelKey = "group_${notice.groupId}",
                                    channelLabel = "Group · $groupLabel",
                                    senderName = notice.senderName.ifBlank { groupLabel },
                                    message = logText,
                                    outgoing = false,
                                ),
                            )
                        }
                    }
                    backgroundNotifications.onIncomingGroupNotice(notice)
                }
            }
        }
    }

    private fun clearSessionTransientState(userInitiated: Boolean) {
        if (userInitiated) {
            userInitiatedLogout = true
            lastDisconnectNotice.value = null
        }
        quickRoutineRunner.stop("Session ended")
        activeBeacon.value = null
        paymentTarget.value = null
        profileTarget.value = null
        abuseReportTarget.value = null
        groupTarget.value = null
        conferenceTarget.value = null
        groupNoticeTarget.value = null
        peopleHubTab.value = null
        pendingTeleportPrompt.value = null
        pendingMapDestination.value = null
        pendingChatCommandPrompt.value = null
        groupInspectorJob?.cancel()
        groupInspectorState.value = null
        parcelInspectorJob?.cancel()
        parcelInspectorState.value = null
        notificationDrawerOpen.value = false
        placesDrawerOpen.value = false
        assetBlacklistStore.clearTemporary()
        pendingMapRegionQuery.value = null
        notificationPresentation.reset()
        backgroundNotifications.cancelAllBackgroundNotifications()
        silencedIncomingCallId.value = null
        incomingCallRingtone.stop()
        VoiceCallNotifications.dismissIncomingCall(app)
        subViews.reset()
        appearanceDraft.reset(selfId = null, appearance = null)
    }

    fun logout() {
        userWantsConnected = false
        retainedSecret = ""
        retainedRemember = false
        autoReconnectController.cancel()
        clearSessionTransientState(userInitiated = true)
        scope.launch {
            session.logout()
            stopSessionForegroundService()
        }
    }

    fun openPaymentModal(target: PaymentTarget) {
        paymentTarget.value = target
    }

    fun dismissPaymentModal() {
        paymentTarget.value = null
    }

    /** Open the full tabbed resident profile dialog for [id]. */
    fun openProfile(id: UUID, name: String) {
        profileTarget.value = id to name.ifBlank { session.knownName(id) ?: "Resident" }
    }

    /** Open the signed-in resident's own editable profile dialog. */
    fun openOwnProfile() {
        val self = session.selfId ?: return
        val label = session.selfName?.takeIf { it.isNotBlank() } ?: session.knownName(self) ?: "My Profile"
        profileTarget.value = self to label
    }

    fun dismissProfile() {
        profileTarget.value = null
    }

    /** Pre-filled target context for [app.linkpoint.viewer.ui.ReportAbuseDialog]. */
    data class AbuseReportTarget(
        val abuserId: UUID? = null,
        val abuserName: String? = null,
        val objectId: UUID? = null,
        val objectName: String? = null,
        val position: Vec3? = null,
        val regionName: String? = null,
        val regionId: UUID? = null,
    )

    /** Open the Report Abuse dialog with optional pre-populated offender, object, and location metadata. */
    fun openAbuseReport(target: AbuseReportTarget = AbuseReportTarget()) {
        val currentRegion = session.region.value
        val resolvedPos = target.position ?: session.agentPosition.value
        val resolvedRegionName = target.regionName?.takeIf { it.isNotBlank() } ?: currentRegion?.name
        val resolvedRegionId = target.regionId ?: currentRegion?.regionId
        abuseReportTarget.value = target.copy(
            position = resolvedPos,
            regionName = resolvedRegionName,
            regionId = resolvedRegionId,
        )
    }

    fun dismissAbuseReport() {
        abuseReportTarget.value = null
    }

    /**
     * Capture the current 3D viewport (or reuse the latest cached viewport snapshot) and encode it
     * to JPEG2000 (`.j2c`) via [SnapshotCapture] and [app.linkpoint.core.image.J2kEncoder].
     */
    suspend fun captureAbuseReportScreenshotJ2k(maxDimension: Int = 512): ByteArray? {
        val bundle = captureFullSceneForBugReport(
            includeScene = false,
            includeSnapshot = true,
            resolveMissingNames = false,
        )
        val snap = bundle.snapshot ?: return null
        return SnapshotCapture.encodeJpegBytesToJ2c(snap.jpegBytes, maxDimension = maxDimension)?.bytes
    }

    /** Persist and apply the resident display name format preference immediately across the active session. */
    fun setDisplayNameFormat(format: app.linkpoint.core.model.DisplayNameFormat) {
        prefs.displayNameFormat = format
        session.setDisplayNameFormat(format)
    }

    /** Launch a teleport on [scope] so dismissing a modal (e.g. Picks / Classifieds) does not cancel it. */
    fun teleportToLocation(regionName: String, x: Float = 128f, y: Float = 128f, z: Float = 25f) {
        val target = regionName.trim()
        if (target.isEmpty()) return
        scope.launch {
            val _ = runCatching { session.teleport(target, x, y, z) }
        }
    }

    /** Launch a teleport to a saved recent location entry from the searchable dropdown. */
    fun teleportToHistoryLocation(entry: TeleportHistoryEntry) {
        if (session.state.value != ConnectionState.CONNECTED) return
        scope.launch {
            val _ = runCatching {
                if (!session.teleportToHistoryEntry(entry)) {
                    session.teleport(entry.regionName, entry.x, entry.y, entry.z)
                }
            }
        }
    }

    /** Clear persisted recent teleport locations for the active grid. */
    fun clearRecentTeleportLocations() {
        prefs.clearRecentTeleportLocations(prefs.gridKey)
        recentTeleportLocations.value = emptyList()
    }

    /** Switch to the Map tab and prefill [dest] so the resident can inspect or teleport from the map. */
    fun openLocationOnMap(dest: SlurlDestination) {
        pendingMapDestination.value = dest
        requestAppNavigation(tab = "MAP")
    }

    /** Query [friendId]'s live global position (`FindAgent`) and switch to the Map tab. */
    fun locateFriendOnMap(friendId: UUID) {
        try {
            session.findFriendOnMap(friendId)
        } catch (_: IllegalStateException) {
            // Session disconnected while tapping Locate on Map; still switch to Map tab.
        }
        requestAppNavigation(tab = "MAP")
    }

    fun consumePendingMapDestination() {
        pendingMapDestination.value = null
    }

    /** Save an explicit SLurl destination into persisted recent teleport locations for quick access. */
    fun saveLandmarkDestination(dest: SlurlDestination) {
        val activeGrid = prefs.gridKey
        val entry = TeleportHistoryEntry(
            regionName = dest.region,
            regionHandle = 0L,
            x = dest.x.toFloat(),
            y = dest.y.toFloat(),
            z = dest.z.toFloat(),
            timestampMs = System.currentTimeMillis(),
        )
        val merged = TeleportHistoryFilter.mergeRecent(
            incoming = listOf(entry),
            existing = prefs.loadRecentTeleportLocations(activeGrid),
        )
        prefs.saveRecentTeleportLocations(activeGrid, merged)
        recentTeleportLocations.value = merged
    }

    /** Central URI router shared by external `ACTION_VIEW` intents and inline chat/notice links. */
    val uriRouter: ViewerUriRouter = ViewerUriRouter(
        object : ViewerUriRouteTarget {
            override val isConnected: Boolean
                get() = when (session.state.value) {
                    ConnectionState.DISCONNECTED, ConnectionState.LOGGING_OUT -> false
                    ConnectionState.CONNECTING, ConnectionState.CONNECTED, ConnectionState.RECONNECTING -> true
                }

            override val customGrids: List<Grid>
                get() = this@ViewerHost.customGrids.value

            override fun onDisconnectedTeleport(destination: SlurlDestination, resolvedGridKey: String?) {
                resolvedGridKey?.let { prefs.gridKey = it }
                prefs.startLocation = destination.toStartLocationUri()
                pendingLoginDestination.value = destination
            }

            override fun onConfirmTeleport(destination: SlurlDestination) {
                pendingTeleportPrompt.value = destination
            }

            override fun onOpenProfile(agentId: UUID) {
                openProfile(agentId, session.knownName(agentId).orEmpty())
            }

            override fun onOpenIm(agentId: UUID) {
                val label = session.knownName(agentId)?.takeIf { it.isNotBlank() } ?: "Resident"
                imTarget.value = agentId to label
            }

            override fun onOpenGroupProfile(groupId: UUID) {
                openGroupInspector(groupId)
            }

            override fun onOpenGroupChat(groupId: UUID) {
                val label = session.groups.value.firstOrNull { it.id == groupId }?.name?.takeIf { it.isNotBlank() } ?: "Group"
                groupTarget.value = groupId to label
            }

            override fun onOpenParcelInfo(parcelId: UUID) {
                openParcelInspector(parcelId)
            }

            override fun onConfirmChatCommand(channel: Int, message: String) {
                pendingChatCommandPrompt.value = PendingChatCommand(channel = channel, message = message)
            }

            override fun onOpenWebUrlCaution(url: String, host: String, sourceLabel: String?) {
                val record = NotificationRecord(
                    id = "uri-web-${System.currentTimeMillis()}",
                    category = NotificationCategory.LINKS,
                    kind = NotificationKind.WEB_LINK,
                    title = "External Web Link",
                    subtitle = sourceLabel.orEmpty(),
                    body = "",
                    timestampMs = System.currentTimeMillis(),
                    requiresCaution = true,
                    modal = true,
                    url = url,
                    host = host,
                )
                openWebLinkCaution(record)
            }

            override fun onRecordBreadcrumb(category: String, message: String) {
                bugReporter.recordBreadcrumb(category, message)
            }
        },
    )

    /**
     * Handles an external `ACTION_VIEW` deep link (`secondlife://`, `sl://`, `hop://`,
     * `maps.secondlife.com/secondlife/`, or `secondlife:///app/...`).
     */
    fun handleExternalSlurl(rawUri: String): Boolean = uriRouter.route(rawUri, sourceLabel = null)

    /** Routes a staged inbound `ACTION_SEND` image to `AssetUploadScreen` (or queues until login). */
    fun handleInboundSharedImage(
        filePath: String,
        displayName: String,
        sourceAppLabel: String? = null,
    ) {
        bugReporter.recordBreadcrumb("share", "Inbound shared image queued: $displayName")
        pendingInboundUpload.value =
            PendingInboundUpload.StagedImage(
                filePath = filePath,
                displayName = displayName,
                sourceAppLabel = sourceAppLabel,
            )
        if (session.state.value == ConnectionState.CONNECTED) {
            requestAppNavigation(tab = "MORE", moreScreen = "ASSET_UPLOAD")
        }
    }

    /** Routes non-SLURL inbound `ACTION_SEND` text into `AssetUploadScreen` in Notecard mode. */
    fun handleInboundSharedText(
        text: String,
        subject: String? = null,
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        bugReporter.recordBreadcrumb("share", "Inbound shared text queued for Notecard upload")
        pendingInboundUpload.value =
            PendingInboundUpload.SharedText(
                text = clean,
                subject = subject,
            )
        if (session.state.value == ConnectionState.CONNECTED) {
            requestAppNavigation(tab = "MORE", moreScreen = "ASSET_UPLOAD")
        }
    }

    /** Handles static and dynamic Android launcher shortcut intents with safe disconnected queuing. */
    fun handleLauncherShortcut(action: LauncherShortcutAction) {
        when (action) {
            LauncherShortcutAction.TeleportHome -> {
                bugReporter.recordBreadcrumb("shortcut", "Launcher shortcut: Teleport Home")
                if (session.state.value == ConnectionState.CONNECTED) {
                    session.teleportHome()
                    requestAppNavigation(tab = "WORLD")
                } else {
                    prefs.startLocation = "home"
                    pendingShortcutAction.value = PendingShortcutAction.TeleportHome
                }
            }

            LauncherShortcutAction.UploadTexture -> {
                bugReporter.recordBreadcrumb("shortcut", "Launcher shortcut: Upload Texture")
                pendingInboundUpload.value = PendingInboundUpload.OpenTextureMode
                if (session.state.value == ConnectionState.CONNECTED) {
                    requestAppNavigation(tab = "MORE", moreScreen = "ASSET_UPLOAD")
                }
            }

            is LauncherShortcutAction.SwitchAccount -> {
                bugReporter.recordBreadcrumb("shortcut", "Launcher shortcut: Switch Account (${action.gridKey})")
                val matched =
                    savedAccounts.value.firstOrNull { profile ->
                        profile.gridKey.equals(action.gridKey, ignoreCase = true) &&
                            profile.residentName.equals(action.residentName, ignoreCase = true)
                    }
                if (matched != null) {
                    switchToSavedAccount(matched)
                }
            }

            is LauncherShortcutAction.TeleportLandmark -> {
                bugReporter.recordBreadcrumb("shortcut", "Launcher shortcut: Teleport Landmark (${action.landmarkName})")
                if (session.state.value == ConnectionState.CONNECTED) {
                    session.teleportToLandmark(action.assetId, action.landmarkName)
                    requestAppNavigation(tab = "WORLD")
                } else {
                    pendingShortcutAction.value =
                        PendingShortcutAction.TeleportLandmark(
                            assetId = action.assetId,
                            landmarkName = action.landmarkName,
                        )
                }
            }
        }
    }

    fun consumePendingInboundUpload(): PendingInboundUpload? {
        val current = pendingInboundUpload.value
        if (current != null) {
            pendingInboundUpload.value = null
        }
        return current
    }

    fun dismissPendingInboundActions() {
        val currentUpload = pendingInboundUpload.value
        if (currentUpload is PendingInboundUpload.StagedImage) {
            val _ = runCatching { java.io.File(currentUpload.filePath).delete() }
        }
        pendingInboundUpload.value = null
        pendingShortcutAction.value = null
    }

    private fun flushPendingInboundActionsOnConnect() {
        if (pendingInboundUpload.value != null) {
            requestAppNavigation(tab = "MORE", moreScreen = "ASSET_UPLOAD")
        }
        val shortcut = pendingShortcutAction.value ?: return
        pendingShortcutAction.value = null
        when (shortcut) {
            PendingShortcutAction.TeleportHome -> {
                // Login startLocation was already set to "home" when queued disconnected.
                requestAppNavigation(tab = "WORLD")
            }

            is PendingShortcutAction.TeleportLandmark -> {
                session.teleportToLandmark(shortcut.assetId, shortcut.landmarkName)
                requestAppNavigation(tab = "WORLD")
            }
        }
    }

    /** Routes an inline URI tapped in chat, the mini-feed, or a group notice through [uriRouter]. */
    fun handleViewerUri(rawUri: String, sourceLabel: String? = null): Boolean = uriRouter.route(rawUri, sourceLabel = sourceLabel)

    fun openGroupInspector(groupId: UUID) {
        groupInspectorJob?.cancel()
        groupInspectorState.value = UriGroupInspectorState.Loading(groupId)
        groupInspectorJob = scope.launch {
            val result = runCatching { session.requestGroupProfileAsync(groupId) }
            val failure = result.exceptionOrNull()
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            val profile = result.getOrNull()
            groupInspectorState.value = if (profile != null) {
                UriGroupInspectorState.Loaded(profile)
            } else {
                UriGroupInspectorState.Error(
                    groupId = groupId,
                    message = failure?.message?.takeIf { it.isNotBlank() } ?: "",
                )
            }
        }
    }

    fun dismissGroupInspector() {
        groupInspectorJob?.cancel()
        groupInspectorState.value = null
    }

    fun openParcelInspector(parcelId: UUID) {
        parcelInspectorJob?.cancel()
        parcelInspectorState.value = UriParcelInspectorState.Loading(parcelId)
        parcelInspectorJob = scope.launch {
            val result = runCatching { session.requestParcelInfo(parcelId) }
            val failure = result.exceptionOrNull()
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            val info = result.getOrNull()
            parcelInspectorState.value = if (info != null) {
                UriParcelInspectorState.Loaded(info)
            } else {
                UriParcelInspectorState.Error(
                    parcelId = parcelId,
                    message = failure?.message?.takeIf { it.isNotBlank() } ?: "",
                )
            }
        }
    }

    fun dismissParcelInspector() {
        parcelInspectorJob?.cancel()
        parcelInspectorState.value = null
    }

    fun dismissPendingChatCommand() {
        pendingChatCommandPrompt.value = null
    }

    fun confirmPendingChatCommand() {
        val pending = pendingChatCommandPrompt.value ?: return
        pendingChatCommandPrompt.value = null
        session.sendChat(pending.message, chatType = 1, channel = pending.channel)
    }

    fun consumePendingLoginDestination() {
        pendingLoginDestination.value = null
    }

    fun dismissPendingTeleport() {
        pendingTeleportPrompt.value = null
    }

    fun confirmPendingTeleport() {
        val dest = pendingTeleportPrompt.value ?: return
        pendingTeleportPrompt.value = null
        scope.launch {
            val _ = runCatching {
                session.teleport(dest.region, dest.x.toFloat(), dest.y.toFloat(), dest.z.toFloat())
            }
        }
    }

    fun toggleMasterMute() {
        setAudio { it.copy(masterMuted = !it.masterMuted) }
    }

    fun setAudio(change: (AudioSettings) -> AudioSettings) {
        val n = change(audioSettings.value)
        prefs.masterMuted = n.masterMuted
        prefs.masterVolume = n.masterVolume
        prefs.soundOn = n.soundOn
        prefs.soundVolume = n.soundVolume
        prefs.musicOn = n.musicOn
        prefs.musicVolume = n.musicVolume
        prefs.mediaOn = n.mediaOn
        prefs.mediaVolume = n.mediaVolume
        prefs.uiSoundsOn = n.uiSoundsOn
        prefs.uiSoundsVolume = n.uiSoundsVolume
        prefs.uiSoundsChatOn = n.chatSoundsOn
        prefs.uiSoundsImAndGroupsOn = n.imAndGroupSoundsOn
        prefs.uiSoundsInventoryAndCommerceOn = n.inventoryAndCommerceSoundsOn
        prefs.uiSoundsWorldEventsOn = n.worldEventSoundsOn
        prefs.uiSoundsCameraAndUiOn = n.cameraAndUiSoundsOn
        prefs.uiInteractionSoundsOn = n.uiInteractionSoundsOn
        prefs.uiPackAudioThemeEnabled = n.uiPackAudioThemeEnabled
        prefs.earsAtCamera = n.earsAtCamera
        prefs.headTrackedSpatialAudio = n.headTrackedSpatialAudio
        audioSettings.value = n
    }

    fun setPalette(key: String) {
        val resolved = Palettes.byKey(key).key
        prefs.paletteKey = resolved
        palette.value = resolved
        layoutPackController.updatePalette(resolved)
    }

    fun setLayout(key: String) {
        val pack = LayoutPacks.byKey(key)
        val changed = pack.key != layout.value
        layoutPackController.switchPack(pack.key, palette.value)
        prefs.layoutKey = pack.key
        layout.value = pack.key
        _activeLayoutPack.value = pack
        if (changed) {
            uiSounds.playInteraction(UiInteractionSound.LAYOUT_SWITCH, pack.navChrome)
        }
    }

    fun setLayoutPanelVisible(panelId: String, visible: Boolean) {
        layoutPackController.setPanelVisible(panelId, visible)
    }

    fun setCrtEffectsEnabled(enabled: Boolean) {
        prefs.crtEffectsEnabled = enabled
        crtEffectsEnabled.value = enabled
    }

    fun setGlassEffectsEnabled(enabled: Boolean) {
        prefs.glassEffectsEnabled = enabled
        glassEffectsEnabled.value = enabled
    }

    fun setAppLanguage(tag: String) {
        val normalized = AppLanguages.normalizeTag(tag)
        prefs.appLanguageTag = normalized
        prefs.appLocaleTags = normalized
        appLanguageTag.value = normalized
        AppLocaleController.applyAppLocale(app, normalized)
        LocaleRefreshCoordinator.refresh(app)
    }

    fun setDynamicSkyIbl(on: Boolean) {
        prefs.dynamicSkyIbl = on
        dynamicSkyIbl.value = on
    }
    fun setShadowDetail(v: Int) {
        prefs.shadowDetail = v
        shadowDetail.value = prefs.shadowDetail
    }
    fun setGlowOn(on: Boolean) {
        prefs.glowOn = on
        glowOn.value = on
    }
    fun setBounceLightLevel(v: Int) {
        prefs.bounceLightLevel = v
        bounceLightLevel.value = prefs.bounceLightLevel
    }
    fun setAdaptiveExposure(on: Boolean) {
        prefs.adaptiveExposure = on
        adaptiveExposure.value = on
    }

    fun setShowHoverText(enabled: Boolean) {
        prefs.showHoverText = enabled
        showHoverText.value = enabled
    }

    fun setShowAvatarNameplates(enabled: Boolean) {
        prefs.showAvatarNameplates = enabled
        showAvatarNameplates.value = enabled
    }

    fun setAntiAliasingMode(mode: AntiAliasingMode) {
        prefs.antiAliasingMode = mode
        antiAliasingMode.value = mode
    }

    fun setSsaoQuality(quality: SsaoQuality) {
        prefs.ssaoQuality = quality
        ssaoQuality.value = quality
    }

    fun setSsrEnabled(enabled: Boolean) {
        prefs.ssrEnabled = enabled
        ssrEnabled.value = enabled
    }

    fun setRlvaEnabled(on: Boolean) {
        prefs.rlvaEnabled = on
        rlvaEnabled.value = on
        session.setRlvaEnabled(on)
    }

    fun setLovenseEnabled(on: Boolean) {
        prefs.lovenseEnabled = on
        val updated = lovenseConfig.value.copy(enabled = on).normalized()
        lovenseConfig.value = updated
        session.configureLovense(updated)
    }

    fun updateLovenseEndpoint(
        host: String,
        httpPort: Int,
        httpsPort: Int,
        useHttps: Boolean,
    ) {
        val cleanHost = host.trim().ifBlank { LovenseConfig.DEFAULT_HOST }
        val cleanHttpPort = httpPort.coerceIn(1, 65535)
        val cleanHttpsPort = httpsPort.coerceIn(1, 65535)
        prefs.lovenseHost = cleanHost
        prefs.lovenseHttpPort = cleanHttpPort
        prefs.lovenseHttpsPort = cleanHttpsPort
        prefs.lovenseUseHttps = useHttps
        val updated = lovenseConfig.value.copy(
            host = cleanHost,
            httpPort = cleanHttpPort,
            httpsPort = cleanHttpsPort,
            useHttps = useHttps,
        ).normalized()
        lovenseConfig.value = updated
        session.configureLovense(updated)
    }

    fun setLovenseIntensityCap(cap: Int) {
        val clamped = cap.coerceIn(LovenseConfig.MIN_INTENSITY_CAP, LovenseConfig.MAX_INTENSITY_CAP)
        prefs.lovenseIntensityCap = clamped
        val updated = lovenseConfig.value.copy(intensityCap = clamped).normalized()
        lovenseConfig.value = updated
        session.configureLovense(updated)
    }

    suspend fun discoverLovenseToys(): LovenseApiResult = session.lovense.discoverToys()

    suspend fun sendLovenseTestPulse(): LovenseApiResult = session.lovense.sendTestPulse()

    fun panicStopLovense() = session.lovense.panicStop()

    fun resumeLovense() = session.lovense.resume()

    fun approveLovensePrompt(
        objectId: UUID,
        approveOwnerForSession: Boolean = false,
        trustOwnerPermanently: Boolean = false,
    ) {
        val updatedTrusted = session.lovense.approvePrompt(
            objectId = objectId,
            approveOwnerForSession = approveOwnerForSession,
            trustOwnerPermanently = trustOwnerPermanently,
        )
        if (trustOwnerPermanently) {
            prefs.saveLovenseTrustedOwners(updatedTrusted)
            lovenseConfig.value = lovenseConfig.value.copy(trustedOwners = updatedTrusted)
        }
    }

    fun denyLovensePrompt(objectId: UUID) = session.lovense.denyPrompt(objectId)

    fun revokeLovenseObject(objectId: UUID) = session.lovense.revokeObject(objectId)

    fun revokeLovenseOwner(ownerId: UUID) {
        val updatedTrusted = session.lovense.revokeOwner(ownerId)
        prefs.saveLovenseTrustedOwners(updatedTrusted)
        lovenseConfig.value = lovenseConfig.value.copy(trustedOwners = updatedTrusted)
    }

    fun setRlvaOwnerVerificationMode(mode: RlvaOwnerVerificationMode) {
        prefs.rlvaOwnerVerificationMode = mode
        rlvaOwnerVerificationMode.value = mode
        session.setRlvaOwnerVerificationMode(mode)
    }

    fun addRlvaTrustedOwner(ownerId: UUID): Boolean {
        if (ownerId == RlvaEngine.NULL_UUID) return false
        val updated = rlvaTrustedOwners.value + ownerId
        prefs.saveRlvaTrustedOwners(updated)
        rlvaTrustedOwners.value = updated
        session.setRlvaTrustedOwners(updated)
        return true
    }

    fun removeRlvaTrustedOwner(ownerId: UUID) {
        val updated = rlvaTrustedOwners.value - ownerId
        prefs.saveRlvaTrustedOwners(updated)
        rlvaTrustedOwners.value = updated
        session.setRlvaTrustedOwners(updated)
    }

    fun setVramBudgetMb(mb: Int) {
        prefs.vramBudgetMb = mb
        vramBudgetMb.value = prefs.vramBudgetMb
        sharedRenderPool.updateVramBudgetMb(prefs.vramBudgetMb)
    }

    fun setMaxAvatarComplexity(arc: Int) {
        prefs.maxAvatarComplexity = arc
        maxAvatarComplexity.value = prefs.maxAvatarComplexity
    }

    fun setAvatarOverride(avatarId: UUID, override: AvatarRenderOverride) {
        val updated = avatarOverrides.updateAndGet { map ->
            AvatarOverrideCodec.applyLruUpdate(map, avatarId, override)
        }
        prefs.saveAvatarOverrides(updated)
    }

    /** Temporarily derender an object, avatar, texture, or sound until logout or region change. */
    fun derenderTemporary(
        id: UUID,
        name: String,
        type: AssetBlacklistType = AssetBlacklistType.OBJECT,
    ): Boolean {
        val selfId = session.selfId
        if (!AssetBlacklistStore.isValidTarget(id, selfId)) return false
        val regionName = session.region.value?.name?.takeIf { it.isNotBlank() } ?: lastKnownRegionName ?: "—"
        return assetBlacklistStore.addTemporary(
            entry = AssetBlacklistEntry(
                id = id,
                name = name.trim(),
                type = type,
                regionName = regionName,
                timestampMs = System.currentTimeMillis(),
            ),
            selfAvatarId = selfId,
        )
    }

    /** Permanently blacklist an object, avatar, texture, or sound and persist it for the active account/grid. */
    fun derenderPermanent(
        id: UUID,
        name: String,
        type: AssetBlacklistType = AssetBlacklistType.OBJECT,
    ): Boolean {
        val selfId = session.selfId
        if (!AssetBlacklistStore.isValidTarget(id, selfId)) return false
        val regionName = session.region.value?.name?.takeIf { it.isNotBlank() } ?: lastKnownRegionName ?: "—"
        val added = assetBlacklistStore.addPermanent(
            entry = AssetBlacklistEntry(
                id = id,
                name = name.trim(),
                type = type,
                regionName = regionName,
                timestampMs = System.currentTimeMillis(),
            ),
            selfAvatarId = selfId,
        )
        if (added) {
            prefs.saveAssetBlacklist(activeAccountKey(), assetBlacklistStore.state.value.permanentEntries)
        }
        return added
    }

    /** Remove an entry from either temporary or permanent blacklist so it restores on the next render frame. */
    fun removeFromAssetBlacklist(id: UUID): Boolean {
        val removed = assetBlacklistStore.remove(id)
        if (removed) {
            prefs.saveAssetBlacklist(activeAccountKey(), assetBlacklistStore.state.value.permanentEntries)
        }
        return removed
    }

    /** Clear all temporary session-only derenders immediately. */
    fun clearTemporaryDerenders(): Boolean = assetBlacklistStore.clearTemporary()

    fun setStereoPreviewEnabled(on: Boolean) {
        prefs.stereoPreviewEnabled = on
        stereoPreviewEnabled.value = on
    }

    fun setGpuSkinningEnabled(on: Boolean) {
        prefs.gpuSkinningEnabled = on
        gpuSkinningEnabled.value = on
    }

    fun setShadowResolutionScale(scale: Float) {
        prefs.shadowResolutionScale = scale
        shadowResolutionScale.value = prefs.shadowResolutionScale
    }

    fun setDrawDistanceMeters(meters: Float) {
        prefs.drawDistanceMeters = meters
        drawDistanceMeters.value = prefs.drawDistanceMeters
    }

    fun setMaxDrawnObjects(count: Int) {
        prefs.maxDrawnObjects = count
        maxDrawnObjects.value = prefs.maxDrawnObjects
    }

    fun setLodFactor(factor: Float) {
        prefs.lodFactor = factor
        lodFactor.value = prefs.lodFactor
    }

    fun setDynamicResolutionEnabled(on: Boolean) {
        prefs.dynamicResolutionEnabled = on
        dynamicResolutionEnabled.value = on
    }

    fun setBatterySaverEnabled(on: Boolean) {
        prefs.batterySaverEnabled = on
        batterySaverEnabled.value = on
    }

    fun setVSyncMode(mode: VSyncMode) {
        prefs.vsyncModeKey = mode.key
        vsyncMode.value = mode
    }

    fun setFrameRateCap(cap: FrameRateCap) {
        prefs.frameRateCapKey = cap.key
        _frameRateCap.value = cap
    }

    fun setPredictiveTexturePreloading(enabled: Boolean) {
        prefs.predictiveTexturePreloading = enabled
        predictiveTexturePreloading.value = enabled
        predictivePreloader.enabled = enabled
    }

    fun setKeepWorldSceneInBackground(enabled: Boolean) {
        prefs.keepWorldSceneInBackground = enabled
        keepWorldSceneInBackground.value = enabled
    }

    fun setPictureInPictureEnabled(enabled: Boolean) {
        prefs.pictureInPictureEnabled = enabled
        pictureInPictureEnabled.value = enabled
    }

    fun setAutoReconnect(on: Boolean) {
        prefs.autoReconnect = on
        autoReconnect.value = on
        if (!on) {
            autoReconnectController.cancel()
            if (session.state.value == ConnectionState.DISCONNECTED) {
                stopSessionForegroundService()
            }
        }
    }

    fun setKeepWifiOn(on: Boolean) {
        prefs.keepWifiOn = on
        keepWifiOn.value = on
        syncPowerWifiLock(keepWifi = on)
    }
    fun setNotifyPrivateIm(on: Boolean) {
        prefs.notifyPrivateIm = on
        notifyPrivateIm.value = on
    }
    fun setNotifyGroupChat(on: Boolean) {
        prefs.notifyGroupChat = on
        notifyGroupChat.value = on
    }
    fun setNotifyLocalChat(on: Boolean) {
        prefs.notifyLocalChat = on
        notifyLocalChat.value = on
    }
    fun setNotifyInventoryOffers(on: Boolean) {
        prefs.notifyInventoryOffers = on
        notifyInventoryOffers.value = on
    }
    fun setNotifyWorldAlerts(on: Boolean) {
        prefs.notifyWorldAlerts = on
        notifyWorldAlerts.value = on
    }
    fun setNotifyIncomingVoiceCalls(on: Boolean) {
        prefs.notifyIncomingVoiceCalls = on
        notifyIncomingVoiceCalls.value = on
    }
    fun setNotifyChatBubbles(on: Boolean) {
        prefs.notifyChatBubbles = on
        notifyChatBubbles.value = on
    }
    fun setAutoSendDictatedChat(on: Boolean) {
        prefs.autoSendDictatedChat = on
        autoSendDictatedChat.value = on
    }

    /**
     * Persists [toneUri] for [channel], increments its Android notification channel revision
     * counter, creates the new versioned channel preserving OS customizations, and deletes the
     * prior channel ID so API 26+ devices immediately play the new tone. Returns early without
     * rotating when the normalized tone matches the currently active tone.
     */
    fun setNotificationTone(channel: BackgroundNotificationChannel, toneUri: String?) {
        val cleanUri = normalizeNotificationToneUri(toneUri)
        val currentRaw = if (notificationToneUris.value.containsKey(channel)) {
            notificationToneUris.value[channel]
        } else {
            prefs.notificationToneUri(channel.channelId)
        }
        val currentUri = normalizeNotificationToneUri(currentRaw)
        if (cleanUri == currentUri) return
        val previousRevision = (
            notificationChannelRevisions.value[channel]
                ?: prefs.notificationChannelRevision(channel.channelId)
            ).coerceAtLeast(1)
        val nextRevision = previousRevision + 1
        prefs.setNotificationToneUri(channel.channelId, cleanUri)
        prefs.setNotificationChannelRevision(channel.channelId, nextRevision)
        notificationToneUris.update { it + (channel to cleanUri) }
        notificationChannelRevisions.update { it + (channel to nextRevision) }
        backgroundNotifications.rotateChannelTone(
            channel = channel,
            previousRevision = previousRevision,
            newRevision = nextRevision,
            toneUri = cleanUri,
        )
    }

    fun setAuroraGodRaysEnabled(enabled: Boolean) {
        prefs.auroraGodRaysEnabled = enabled
        auroraSettings.update { it.copy(godRaysEnabled = enabled).normalized() }
    }

    fun setAuroraGodRaysIntensity(intensity: Float) {
        val clamped = intensity.coerceIn(0f, 1f)
        prefs.auroraGodRaysIntensity = clamped
        auroraSettings.update { it.copy(godRaysIntensity = clamped).normalized() }
    }

    fun setAuroraSkyEnabled(enabled: Boolean) {
        prefs.auroraSkyEnabled = enabled
        auroraSettings.update { it.copy(skyAuroraEnabled = enabled).normalized() }
    }

    fun setAuroraSkyIntensity(intensity: Float) {
        val clamped = intensity.coerceIn(0f, 1f)
        prefs.auroraSkyIntensity = clamped
        auroraSettings.update { it.copy(skyAuroraIntensity = clamped).normalized() }
    }

    // ---- Aurora Dynamic Weather & Cinematic Look Studio ----
    fun setWeatherPreset(preset: WeatherPreset) {
        prefs.weatherPresetKey = preset.name
        weatherSettings.value = preset.toSettings(shelterCullingEnabled = weatherSettings.value.shelterCullingEnabled)
    }

    fun updateWeatherSettings(next: WeatherSettings) {
        prefs.weatherPresetKey = next.preset.name
        weatherSettings.value = next
    }

    val pendingEepEditorSettingsItem = MutableStateFlow<InventoryItem?>(null)
    val pendingOpenEepEditor = MutableStateFlow(false)

    fun openEepEditorWithSettingsItem(item: InventoryItem) {
        if (!session.rlva.canSetEnvironment()) return
        pendingEepEditorSettingsItem.value = item
        pendingOpenEepEditor.value = true
    }

    fun consumePendingEepEditorSettingsItem(): InventoryItem? {
        val current = pendingEepEditorSettingsItem.value
        if (current != null) {
            pendingEepEditorSettingsItem.value = null
        }
        return current
    }

    fun consumePendingOpenEepEditor(): Boolean {
        val current = pendingOpenEepEditor.value
        if (current) {
            pendingOpenEepEditor.value = false
        }
        return current
    }

    fun setPhototoolsSkyPreset(
        preset: String,
        azimuthDeg: Float? = null,
        elevationDeg: Float? = null,
        activeAssetId: UUID? = null,
    ) {
        phototoolsSkyState.update { current ->
            current.copy(
                activePreset = preset,
                sunAzimuthDeg = azimuthDeg ?: current.sunAzimuthDeg,
                sunElevationDeg = elevationDeg ?: current.sunElevationDeg,
                activeAssetId = activeAssetId,
            )
        }
    }

    /**
     * Fetches and applies an inventory EEP Settings item locally, updating [phototoolsSkyState]
     * with the active preset name, sun orientation, and [activeAssetId] so Phototools and Quick
     * Prefs highlight the applied inventory environment.
     */
    suspend fun applyInventorySettingsLocally(item: InventoryItem): ParsedEnvironmentSettings? {
        val resolved = session.inventory.value.resolveItem(item)
        val assetId = resolved.assetId?.takeUnless { it.mostSignificantBits == 0L && it.leastSignificantBits == 0L }
            ?: throw IllegalArgumentException("This Settings item has no valid asset UUID.")
        val parsed = session.applySettingsAssetLocally(assetId) ?: return null
        val activeSample = session.environment.value.sample(System.currentTimeMillis() / 1000.0)
        val (azDeg, elDeg) = EnvironmentSerializer.quatToAzimuthAltitudeDeg(activeSample.sky.sunRotation)
        setPhototoolsSkyPreset(
            preset = item.name.ifBlank { parsed.name },
            azimuthDeg = azDeg,
            elevationDeg = elDeg,
            activeAssetId = assetId,
        )
        return parsed
    }

    /** Clears any local EEP override and resets [phototoolsSkyState] to `"Region"` when RLVa permits. */
    fun useSharedEnvironment() {
        session.clearFixedEnvironment()
        if (session.rlva.canSetEnvironment()) {
            setPhototoolsSkyPreset(preset = "Region", activeAssetId = null)
        }
    }

    fun updateCinematicLook(next: CinematicLookSettings) {
        val sanitized = next.sanitized()
        cinematicLook.value = sanitized
        prefs.saveCinematicLook(sanitized)
    }

    fun resetCinematicLook() {
        cinematicLook.value = CinematicLookSettings.DEFAULT
        prefs.saveCinematicLook(CinematicLookSettings.DEFAULT)
    }

    fun saveCurrentLookPreset(name: String) {
        val updated = upsertSavedLookPreset(
            existing = savedLookPresets.value,
            name = name,
            settings = cinematicLook.value,
        ) ?: return
        savedLookPresets.value = updated
        prefs.saveSavedLookPresets(updated)
    }

    fun applySavedLookPreset(preset: SavedLookPreset) {
        updateCinematicLook(preset.settings.sanitized())
    }

    fun deleteSavedLookPreset(id: String) {
        val updated = removeSavedLookPreset(savedLookPresets.value, id)
        if (updated == savedLookPresets.value) return
        savedLookPresets.value = updated
        prefs.saveSavedLookPresets(updated)
    }

    // ---- Lovense Local Bridge (Opt-In, strictly OFF by default) ----
    fun updateLovenseConfig(next: LovenseConfig) {
        val clamped = next.copy(
            host = next.host.trim().ifBlank { LovenseConfig.DEFAULT_HOST },
            httpPort = next.httpPort.coerceIn(1, 65535),
            httpsPort = next.httpsPort.coerceIn(1, 65535),
            intensityCap = next.intensityCap.coerceIn(LovenseConfig.MIN_INTENSITY_CAP, LovenseConfig.MAX_INTENSITY_CAP),
        ).normalized()
        prefs.lovenseEnabled = clamped.enabled
        prefs.lovenseHost = clamped.host
        prefs.lovenseHttpPort = clamped.httpPort
        prefs.lovenseHttpsPort = clamped.httpsPort
        prefs.lovenseUseHttps = clamped.useHttps
        prefs.lovenseIntensityCap = clamped.intensityCap
        prefs.saveLovenseTrustedOwners(clamped.trustedOwners)
        lovenseConfig.value = clamped
        session.configureLovense(clamped)
    }

    fun lovenseResume() = resumeLovense()

    // ---- Black Dragon–Inspired Avatar Poser Studio ----
    fun setAvatarPoserEnabled(enabled: Boolean) {
        avatarPoseState.update { it.copy(enabled = enabled) }
    }

    fun setAvatarPoserMirror(mirror: Boolean) {
        avatarPoseState.update { it.copy(mirrorSymmetry = mirror) }
    }

    fun setAvatarPoseBone(boneName: String, rotation: BoneRotationDeg) {
        avatarPoseState.update { AvatarPoser.withBoneRotation(it, boneName, rotation) }
    }

    fun resetAvatarPoseBone(boneName: String) {
        avatarPoseState.update { AvatarPoser.resetBone(it, boneName) }
    }

    fun applyPosePreset(preset: PosePreset) {
        avatarPoseState.value = AvatarPoser.applyPreset(preset, mirrorSymmetry = avatarPoseState.value.mirrorSymmetry)
    }

    fun resetAvatarPose() {
        avatarPoseState.value = AvatarPoseState.INACTIVE
    }

    fun restoreAvatarPose(state: AvatarPoseState) {
        avatarPoseState.value = state
    }

    fun saveCurrentPosePreset(name: String) {
        val clean = name.trim().take(32)
        val current = avatarPoseState.value
        if (clean.isEmpty() || current.rotations.isEmpty()) return
        val newPreset = PosePreset(
            id = UUID.randomUUID().toString().take(8),
            name = clean,
            rotations = current.rotations,
            builtIn = false,
        )
        val updated = (customPosePresets.value.filterNot { it.name.equals(clean, ignoreCase = true) } + newPreset).takeLast(16)
        customPosePresets.value = updated
        prefs.savedPosePresetsJson = AvatarPoser.serializePresets(updated)
    }

    fun deleteCustomPosePreset(id: String) {
        val updated = customPosePresets.value.filterNot { it.id == id }
        customPosePresets.value = updated
        prefs.savedPosePresetsJson = AvatarPoser.serializePresets(updated)
    }

    // ---- Floating 3D Mini-Map & Compass Waypoint Autopilot ----
    fun setMiniMapVisible(visible: Boolean) {
        prefs.miniMapVisible = visible
        miniMapState.update { it.copy(visible = visible) }
        layoutPackController.setPanelVisible("map", visible)
    }

    fun cycleMiniMapZoom() {
        miniMapState.update { it.copy(zoom = it.zoom.next()) }
    }

    fun toggleMiniMapRotation() {
        miniMapState.update { it.copy(rotateWithCamera = !it.rotateWithCamera) }
    }

    fun startWalkToWaypoint(x: Float, y: Float, z: Float? = null, label: String? = null): Boolean {
        val cx = x.coerceIn(1f, 255f)
        val cy = y.coerceIn(1f, 255f)
        val ok = session.startAutoPilotTo(cx, cy, z, label = label)
        if (ok && session.autoPilot.value !is AutoPilotState.Idle) {
            miniMapState.update { it.copy(activeWaypoint = WaypointTarget(cx, cy, z, label)) }
        } else {
            miniMapState.update { it.copy(activeWaypoint = null) }
        }
        return ok
    }

    fun stopWalkToWaypoint(reason: String = "Stopped") {
        session.stopAutoPilot(reason)
        miniMapState.update { it.copy(activeWaypoint = null) }
    }

    fun requestCameraPreset(presetKey: String) {
        pendingCameraPreset.value = System.nanoTime() to presetKey
    }

    fun consumeCameraPreset(requestId: Long) {
        if (pendingCameraPreset.value?.first == requestId) {
            pendingCameraPreset.value = null
        }
    }

    // ---- Local & Internet MCP Server Control & Safety ----
    fun setMcpServerEnabled(enabled: Boolean) {
        prefs.mcpEnabled = enabled
        val scopeMode = mcpAccessScope.value
        val intent = Intent(app, McpBridgeService::class.java)
            .putExtra(McpBridgeService.EXTRA_ENABLED, enabled)
            .putExtra(McpBridgeService.EXTRA_SCOPE, scopeMode.name)
            .putExtra(McpBridgeService.EXTRA_LAN_ENABLED, scopeMode == McpAccessScope.LAN || scopeMode == McpAccessScope.REMOTE_PUBLIC)
            .putExtra(McpBridgeService.EXTRA_PUBLIC_URL, mcpPublicEndpointUrl.value)
            .putExtra(McpBridgeService.EXTRA_RELAY_URL, mcpRelayUrl.value)
            .putExtra(McpBridgeService.EXTRA_PORT, mcpPort.value)
        if (enabled) {
            try {
                app.startForegroundService(intent)
            } catch (e: Exception) {
                prefs.mcpEnabled = false
                McpRuntime.updateStatus(
                    McpRuntimeStatus.Failed(e.message ?: "Could not start MCP foreground service"),
                )
            }
        } else {
            app.stopService(Intent(app, McpBridgeService::class.java))
            McpRuntime.updateStatus(McpRuntimeStatus.Stopped)
            McpRuntime.updateRelayState(McpRelayConnectionState())
        }
    }

    fun setMcpAccessScope(scopeMode: McpAccessScope) {
        prefs.mcpAccessScope = scopeMode
        mcpAccessScope.value = scopeMode
        mcpLanEnabled.value = scopeMode == McpAccessScope.LAN || scopeMode == McpAccessScope.REMOTE_PUBLIC
        if (mcpStatus.value is McpRuntimeStatus.Running) {
            setMcpServerEnabled(true)
        }
    }

    fun setMcpLanEnabled(lan: Boolean) {
        setMcpAccessScope(if (lan) McpAccessScope.LAN else McpAccessScope.LOOPBACK)
    }

    fun setMcpPublicEndpointUrl(url: String) {
        val cleaned = url.trim()
        prefs.mcpPublicEndpointUrl = cleaned
        mcpPublicEndpointUrl.value = prefs.mcpPublicEndpointUrl
        if (mcpStatus.value is McpRuntimeStatus.Running && mcpAccessScope.value == McpAccessScope.REMOTE_PUBLIC) {
            setMcpServerEnabled(true)
        }
    }

    fun setMcpRelayUrl(url: String) {
        val cleaned = url.trim()
        prefs.mcpRelayUrl = cleaned
        mcpRelayUrl.value = prefs.mcpRelayUrl
        if (mcpStatus.value is McpRuntimeStatus.Running && mcpAccessScope.value == McpAccessScope.INTERNET_RELAY) {
            setMcpServerEnabled(true)
        }
    }

    fun setMcpPort(port: Int) {
        val clamped = port.coerceIn(1024, 65535)
        prefs.mcpPort = clamped
        mcpPort.value = clamped
        if (mcpStatus.value is McpRuntimeStatus.Running) {
            setMcpServerEnabled(true)
        }
    }

    fun rotateMcpBearerToken() {
        val next = prefs.rotateMcpBearerToken()
        mcpBearerToken.value = next
        if (mcpStatus.value is McpRuntimeStatus.Running) {
            setMcpServerEnabled(true)
        }
    }

    fun rotateMcpRelayToken() {
        val next = prefs.rotateMcpRelayToken()
        mcpRelayToken.value = next
        if (mcpStatus.value is McpRuntimeStatus.Running && mcpAccessScope.value == McpAccessScope.INTERNET_RELAY) {
            setMcpServerEnabled(true)
        }
    }

    fun setMcpToolPermission(toolName: String, perm: McpToolPermission) {
        mcpPolicy.setPermission(toolName, perm)
        prefs.saveMcpToolPermissions(mcpPolicy.exportPermissions())
    }

    fun applyMcpPermissionProfile(profile: McpPermissionProfile) {
        mcpPolicy.applyPermissionProfile(profile)
        prefs.saveMcpToolPermissions(mcpPolicy.exportPermissions())
    }

    fun resolveMcpApproval(requestId: String, choice: McpApprovalChoice) {
        val _ = mcpPolicy.resolveApproval(requestId, choice)
    }

    fun extendMcpApproval(requestId: String) {
        val _ = mcpPolicy.extendApproval(requestId)
    }

    fun setMcpApprovalTimeoutMs(timeoutMs: Long) {
        mcpPolicy.setApprovalTimeoutMs(timeoutMs)
        prefs.mcpApprovalTimeoutMs = mcpPolicy.approvalTimeoutMs.value
    }

    fun triggerMcpKillSwitch(source: String = "HUD") {
        quickRoutineRunner.onKillSwitchTriggered()
        mcpPolicy.triggerKillSwitch(source) { mcpBridge.onKillSwitchTriggered() }
    }

    /**
     * Execute a single MCP tool entirely in-process through [mcpPolicy] and the live [mcpBridge]
     * without starting [McpBridgeService] or binding network sockets.
     */
    suspend fun executeLocalMcpTool(
        toolName: String,
        arguments: JsonObject = buildJsonObject {},
        clientName: String = QuickRoutineRunner.DEFAULT_CLIENT_NAME,
    ): McpExecutionResult = mcpPolicy.authorizeAndExecuteTool(
        clientName = clientName,
        toolName = toolName,
        arguments = arguments,
        bridge = mcpBridge,
        userInitiated = true,
    )

    fun startQuickRoutine(routine: QuickRoutine) {
        val started = quickRoutineRunner.start(routine, scope)
        if (!started) {
            bugReporter.recordBreadcrumb("mcp", "Ignored Quick Routine '${routine.id}' because another routine is active")
        }
    }

    fun stopQuickRoutine() {
        quickRoutineRunner.stop()
    }

    fun dismissQuickRoutineStatus() {
        quickRoutineRunner.dismissStatus()
    }

    fun resetMcpKillSwitch() {
        mcpPolicy.resetKillSwitch()
    }

    fun clearMcpAuditLog() {
        mcpPolicy.clearAuditLog()
    }

    fun requestAppNavigation(
        tab: String? = null,
        moreScreen: String? = null,
        clearMoreScreen: Boolean = false,
        worldTool: String? = null,
        zenMode: Boolean? = null,
        startupOverlay: String? = null,
    ) {
        val stamp = System.nanoTime()
        if (!tab.isNullOrBlank()) {
            val cleanTab = tab.trim().uppercase()
            activeAppTab.value = cleanTab
            pendingTabNavigation.value = stamp to cleanTab
        }
        if (clearMoreScreen) {
            activeMoreSubscreen.value = null
            pendingMoreNavigation.value = stamp to null
        } else if (!moreScreen.isNullOrBlank()) {
            val cleanMore = moreScreen.trim().uppercase()
            activeMoreSubscreen.value = cleanMore
            pendingMoreNavigation.value = stamp to cleanMore
        }
        if (!worldTool.isNullOrBlank()) {
            val cleanTool = worldTool.trim().uppercase()
            activeWorldToolName.value = cleanTool
            pendingWorldToolNavigation.value = stamp to cleanTool
        }
        if (zenMode != null) {
            zenModeActive.value = zenMode
            pendingZenModeRequest.value = stamp to zenMode
        }
        if (!startupOverlay.isNullOrBlank()) {
            val cleanOverlay = startupOverlay.trim().uppercase()
            activeStartupOverlay.value = cleanOverlay
            pendingStartupOverlayNavigation.value = stamp to cleanOverlay
        }
    }

    fun reportAppTab(tabName: String) {
        activeAppTab.value = tabName
    }

    fun consumeTabNavigation(requestId: Long) {
        if (pendingTabNavigation.value?.first == requestId) pendingTabNavigation.value = null
    }

    fun reportMoreSubscreen(screenName: String?) {
        activeMoreSubscreen.value = screenName
    }

    fun consumeMoreNavigation(requestId: Long) {
        if (pendingMoreNavigation.value?.first == requestId) pendingMoreNavigation.value = null
    }

    fun reportWorldTool(toolName: String) {
        activeWorldToolName.value = toolName
    }

    fun consumeWorldToolNavigation(requestId: Long) {
        if (pendingWorldToolNavigation.value?.first == requestId) pendingWorldToolNavigation.value = null
    }

    fun reportZenMode(enabled: Boolean) {
        zenModeActive.value = enabled
        layoutPackController.setZen(enabled)
    }

    fun consumeZenModeRequest(requestId: Long) {
        if (pendingZenModeRequest.value?.first == requestId) pendingZenModeRequest.value = null
    }

    fun reportStartupOverlay(overlayName: String) {
        activeStartupOverlay.value = overlayName
    }

    fun consumeStartupOverlayNavigation(requestId: Long) {
        if (pendingStartupOverlayNavigation.value?.first == requestId) pendingStartupOverlayNavigation.value = null
    }

    fun updateLatestWorldStats(stats: WorldStats) {
        latestWorldStats.value = stats
    }

    fun startLocalGrid(shareable: Boolean = false) {
        prefs.localGridEnabled = true
        prefs.localGridShareable = shareable
        if (LocalGridRuntime.status.value !is LocalGridStatus.Hosting) {
            LocalGridRuntime.update(LocalGridStatus.Starting)
        }
        val intent = Intent(app, LocalGridService::class.java)
            .putExtra(LocalGridService.EXTRA_ENABLED, true)
            .putExtra(LocalGridService.EXTRA_SHAREABLE, shareable)
        try {
            app.startForegroundService(intent)
        } catch (e: Exception) {
            prefs.localGridEnabled = false
            LocalGridRuntime.update(
                LocalGridStatus.Failed(e.message ?: "Could not start Local Region foreground service"),
            )
        }
    }

    fun stopLocalGrid() {
        prefs.localGridEnabled = false
        app.stopService(Intent(app, LocalGridService::class.java))
        LocalGridRuntime.update(LocalGridStatus.Stopped)
    }

    fun setAuroraSkyForcePreview(preview: Boolean) {
        auroraSettings.update { it.copy(skyAuroraForcePreview = preview).normalized() }
    }

    fun setAuroraFogDensityMultiplier(multiplier: Float) {
        val clamped = multiplier.coerceIn(0f, 2f)
        prefs.auroraFogDensityMultiplier = clamped
        auroraSettings.update { it.copy(fogDensityMultiplier = clamped).normalized() }
    }

    fun setAuroraBloomStrength(strength: Float) {
        val clamped = strength.coerceIn(0f, 1.5f)
        prefs.auroraBloomStrength = clamped
        auroraSettings.update { it.copy(bloomStrength = clamped).normalized() }
    }

    fun setAuroraProgressiveAvatarStreaming(enabled: Boolean) {
        prefs.auroraProgressiveAvatarStreaming = enabled
        auroraSettings.update { it.copy(progressiveAvatarStreaming = enabled).normalized() }
    }

    fun setLocalHoverHeight(zMeters: Float, syncImmediately: Boolean = false) {
        val raw = if (zMeters.isFinite()) zMeters.coerceIn(ViewerSession.MIN_HOVER_HEIGHT, ViewerSession.MAX_HOVER_HEIGHT) else 0f
        val clamped = if (kotlin.math.abs(raw) < 0.004f) 0f else raw
        localHoverHeight.value = clamped
        session.selfId?.let { prefs.setAvatarHoverHeight(it, clamped) }
        session.setLocalHoverHeight(clamped, syncToGrid = syncImmediately)
        hoverSyncJob?.cancel()
        if (!syncImmediately) {
            hoverSyncJob = scope.launch {
                kotlinx.coroutines.delay(220L)
                session.setLocalHoverHeight(clamped, syncToGrid = true)
            }
        }
    }

    fun setRenderEngineBackend(backend: RenderEngineBackend) {
        prefs.renderEngineBackendKey = backend.key
        renderEngineBackend.value = backend
        val cur = renderBackendStatus.value
        renderBackendStatus.value = RenderBackendProbe.evaluatePreFlight(
            requested = backend,
            glesMajor = cur.detectedGlesMajor,
            glesMinor = cur.detectedGlesMinor,
            filamentApiPreference = filamentGraphicsApi.value,
            vulkanCapability = cur.vulkanCapability,
        )
    }

    fun setFilamentGraphicsApi(api: FilamentGraphicsApi) {
        prefs.filamentGraphicsApiKey = api.key
        filamentGraphicsApi.value = api
        val cur = renderBackendStatus.value
        renderBackendStatus.value = RenderBackendProbe.evaluatePreFlight(
            requested = renderEngineBackend.value,
            glesMajor = cur.detectedGlesMajor,
            glesMinor = cur.detectedGlesMinor,
            filamentApiPreference = api,
            vulkanCapability = cur.vulkanCapability,
        )
    }

    fun updateRenderBackendStatus(status: RenderBackendStatus) {
        renderBackendStatus.value = status
    }

    private fun refreshRenderBackendCapabilityAsync() {
        val _ = scope.launch(Dispatchers.Default) {
            val (major, minor) = RenderBackendProbe.detectDeviceGlEsVersion(app)
            val vulkanCapability = RenderBackendProbe.detectDeviceVulkanCapability(app)
            renderBackendStatus.update { current ->
                if (current.vulkanCapability == vulkanCapability) {
                    current
                } else if (current.fallbackOccurred && current.vulkanCapability.gpuRenderer.isNotBlank()) {
                    current
                } else {
                    RenderBackendProbe.evaluatePreFlight(
                        requested = renderEngineBackend.value,
                        glesMajor = major,
                        glesMinor = minor,
                        filamentApiPreference = filamentGraphicsApi.value,
                        vulkanCapability = vulkanCapability,
                    ).copy(noticeDismissed = current.noticeDismissed)
                }
            }
        }
    }

    fun dismissRenderFallbackNotice() {
        val cur = renderBackendStatus.value
        if (!cur.noticeDismissed) {
            renderBackendStatus.value = cur.copy(noticeDismissed = true)
        }
    }

    fun currentGraphicsSnapshot(): GraphicsQualitySnapshot = GraphicsQualitySnapshot(
        drawDistanceMeters = drawDistanceMeters.value,
        maxDrawnObjects = maxDrawnObjects.value,
        lodFactor = lodFactor.value,
        dynamicResolutionEnabled = dynamicResolutionEnabled.value,
        shadowDetail = shadowDetail.value,
        shadowResolutionScale = shadowResolutionScale.value,
        glowOn = glowOn.value,
        bounceLightLevel = bounceLightLevel.value,
        adaptiveExposure = adaptiveExposure.value,
        dynamicSkyIbl = dynamicSkyIbl.value,
        gpuSkinningEnabled = gpuSkinningEnabled.value,
        vramBudgetMb = vramBudgetMb.value,
        maxAvatarComplexity = maxAvatarComplexity.value,
        antiAliasingMode = antiAliasingMode.value,
        ssaoQuality = ssaoQuality.value,
        ssrEnabled = ssrEnabled.value,
    )

    fun applyGraphicsSnapshot(snapshot: GraphicsQualitySnapshot) {
        val s = snapshot.clamped()
        setDrawDistanceMeters(s.drawDistanceMeters)
        setMaxDrawnObjects(s.maxDrawnObjects)
        setLodFactor(s.lodFactor)
        setDynamicResolutionEnabled(s.dynamicResolutionEnabled)
        setShadowDetail(s.shadowDetail)
        setShadowResolutionScale(s.shadowResolutionScale)
        setGlowOn(s.glowOn)
        setBounceLightLevel(s.bounceLightLevel)
        setAdaptiveExposure(s.adaptiveExposure)
        setDynamicSkyIbl(s.dynamicSkyIbl)
        setGpuSkinningEnabled(s.gpuSkinningEnabled)
        setVramBudgetMb(s.vramBudgetMb)
        setMaxAvatarComplexity(s.maxAvatarComplexity)
        setAntiAliasingMode(s.antiAliasingMode)
        setSsaoQuality(s.ssaoQuality)
        setSsrEnabled(s.ssrEnabled)
    }

    fun applyGraphicsPreset(preset: GraphicsPreset) {
        applyGraphicsSnapshot(preset.toSnapshot())
    }

    fun resetGraphicsToRecommended() {
        applyGraphicsPreset(recommendedGraphicsPreset)
    }

    fun saveGraphicsPreset(rawName: String): Boolean {
        val name = SavedGraphicsPresetCodec.sanitizeName(rawName)
        if (name.isEmpty()) return false
        val entry = SavedGraphicsPreset(name = name, snapshot = currentGraphicsSnapshot())
        val updated = (savedGraphicsPresets.value.filterNot { it.name.equals(name, ignoreCase = true) } + entry)
            .takeLast(SavedGraphicsPresetCodec.MAX_SAVED_PRESETS)
        prefs.saveSavedGraphicsPresets(updated)
        savedGraphicsPresets.value = updated
        return true
    }

    fun deleteSavedGraphicsPreset(name: String) {
        val updated = savedGraphicsPresets.value.filterNot { it.name.equals(name, ignoreCase = true) }
        prefs.saveSavedGraphicsPresets(updated)
        savedGraphicsPresets.value = updated
    }

    fun setXrIpdMm(mm: Float) {
        prefs.xrIpdMm = mm
        xrIpdMm.value = prefs.xrIpdMm
    }

    fun setXrHeadTrackingEnabled(on: Boolean) {
        prefs.xrHeadTrackingEnabled = on
        xrHeadTrackingEnabled.value = on
    }

    fun setHandheldGyroEnabled(on: Boolean) {
        prefs.handheldGyroEnabled = on
        _handheldGyroEnabled.value = on
    }

    suspend fun fetchGridLiveInfo(grid: Grid): GridLiveInfo = withContext(Dispatchers.IO) {
        val gridPolicy = endpointPolicyForGrid(grid)
        val gridHttp: Http = if (gridPolicy.allowsLocal) {
            OkHttpViewerHttp(endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        } else {
            OkHttpViewerHttp(endpointPolicy = EndpointPolicy.PUBLIC_ONLY)
        }
        GridInfoClient.fetchLiveInfo(gridHttp, grid)
    }

    suspend fun addCustomGrid(rawUri: String, customLabel: String = ""): Grid = withContext(Dispatchers.IO) {
        val normalized = LoginClient.normalizeLoginUri(rawUri)
        val probePolicy = if (EndpointPolicy.isExplicitLocalUrl(normalized)) {
            EndpointPolicy.ALLOW_LOCAL
        } else {
            EndpointPolicy.PUBLIC_ONLY
        }
        val probeHttp = OkHttpViewerHttp(endpointPolicy = probePolicy)
        val grid = LoginClient.resolveCustomGrid(probeHttp, rawUri, customLabel)
        val updated = prefs.addCustomGrid(grid)
        customGrids.value = updated
        prefs.gridKey = grid.key
        grid
    }

    fun deleteCustomGrid(key: String) {
        val removed = customGrids.value.firstOrNull { it.key == key.trim().lowercase() }
        val updated = prefs.removeCustomGrid(key)
        customGrids.value = updated
        savedPasswordCount.value = prefs.savedPasswordCount()
        val removedCacheKey = if (removed != null) GridCacheKey.fromGrid(removed) else GridCacheKey.fromIdentity(key)
        scope.launch(Dispatchers.IO) {
            caches.clearGrid(removedCacheKey)
            cacheOverview.value = caches.overview()
        }
    }

    fun setActiveBeacon(beacon: WorldBeacon?) {
        activeBeacon.value = beacon
    }

    fun setQuickTouchEnabled(enabled: Boolean) {
        prefs.quickTouchEnabled = enabled
        quickTouchEnabled.value = enabled
    }

    fun setHapticFeedbackEnabled(enabled: Boolean) {
        prefs.hapticFeedbackEnabled = enabled
        hapticFeedbackEnabled.value = enabled
    }

    fun setReduceMotionEnabled(enabled: Boolean) {
        prefs.reduceMotionEnabled = enabled
        reduceMotionEnabled.value = enabled
    }

    fun setDeveloperModeEnabled(enabled: Boolean) {
        prefs.developerModeEnabled = enabled
        developerModeEnabled.value = enabled
        bugReporter.recordBreadcrumb("settings", "3D diagnostic HUD ${if (enabled) "enabled" else "disabled"}")
    }

    fun setPerformanceMonitorEnabled(enabled: Boolean) {
        prefs.performanceMonitorEnabled = enabled
        performanceMonitorEnabled.value = enabled
        bugReporter.recordBreadcrumb("settings", "Performance monitor overlay ${if (enabled) "enabled" else "disabled"}")
    }

    fun setShowRenderStats(enabled: Boolean) {
        prefs.showRenderStats = enabled
        showRenderStats.value = enabled
        bugReporter.recordBreadcrumb("settings", "Render stats HUD ${if (enabled) "shown" else "hidden"}")
    }

    fun setHideSelfInMouselook(enabled: Boolean) {
        prefs.hideSelfInMouselook = enabled
        hideSelfInMouselook.value = enabled
    }

    /**
     * Batch-requests missing object properties and resident names for up to [maxRequests]
     * unnamed in-sight objects and briefly waits up to [timeoutMs] for replies so the
     * self-diagnostic export can label scene entities accurately.
     */
    suspend fun resolveNamesForObjects(
        requests: List<Pair<Long, UUID?>>,
        maxRequests: Int = 100,
        timeoutMs: Long = 1200L,
    ) {
        if (requests.isEmpty()) return
        val capped = requests.distinctBy { it.first }.take(maxRequests)
        val trackedObjects = ArrayList<Pair<Long, UUID?>>(capped.size)
        val trackedAgents = HashSet<UUID>()
        for ((localId, fullId) in capped) {
            val simObj = session.scene.get(localId)
            if (simObj?.isAvatar == true) {
                val avId = fullId ?: simObj.fullId
                if (avId != null && trackedAgents.add(avId)) {
                    session.requestAgentName(avId)
                }
            } else {
                session.requestObjectProperties(localId, fullId)
                trackedObjects += localId to (fullId ?: simObj?.fullId)
                val ownerId = simObj?.ownerId
                if (ownerId != null && (ownerId.mostSignificantBits != 0L || ownerId.leastSignificantBits != 0L)) {
                    if (trackedAgents.add(ownerId)) {
                        session.requestAgentName(ownerId)
                    }
                }
            }
        }
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(0L)
        while (System.currentTimeMillis() < deadline) {
            val allObjsResolved = trackedObjects.all { (id, uuid) ->
                val props = session.objectPropertiesFor(id, uuid)
                !props?.name.isNullOrBlank() || (uuid != null && !session.knownName(uuid).isNullOrBlank())
            }
            val allAgentsResolved = trackedAgents.all { !session.knownName(it).isNullOrBlank() }
            if (allObjsResolved && allAgentsResolved) break
            kotlinx.coroutines.delay(150L)
        }
    }

    fun addCameraBookmark(bookmark: CameraBookmark) {
        val updated = cameraBookmarks.updateAndGet { list ->
            CameraBookmarkCodec.addOrReplace(list, bookmark)
        }
        prefs.saveCameraBookmarks(updated)
    }

    fun removeCameraBookmark(name: String) {
        val updated = cameraBookmarks.updateAndGet { list ->
            list.filterNot { it.name == name }
        }
        prefs.saveCameraBookmarks(updated)
    }

    fun updateInputConfig(newConfig: InputConfig) {
        prefs.inputConfigRaw = newConfig.serialize()
        worldInput.updateConfig(newConfig)
    }

    // ---- Categorized Settings Backup, Restore & Scoped Reset -----------------------------------

    /**
     * Resyncs every [Prefs]-backed [MutableStateFlow], [WorldInputController], [AssetCacheManager],
     * [app.linkpoint.core.model.DisplayNameFormat], [LayoutPackStateController], [AutoBugReporter],
     * [McpPolicyController], and [AssetBlacklistStore] immediately after a settings restore or reset,
     * without requiring an app restart or touching Keystore secrets / disk caches.
     */
    fun reloadPreferencesFromStore() {
        // Appearance & UI
        val resolvedPalette = Palettes.byKey(prefs.paletteKey).key
        val resolvedPack = LayoutPacks.byKey(prefs.layoutKey)
        palette.value = resolvedPalette
        layout.value = resolvedPack.key
        _activeLayoutPack.value = resolvedPack
        val _ = layoutPackController.reloadFromStore(resolvedPack.key, resolvedPalette)
        crtEffectsEnabled.value = prefs.crtEffectsEnabled
        glassEffectsEnabled.value = prefs.glassEffectsEnabled
        reduceMotionEnabled.value = prefs.reduceMotionEnabled
        showFavoritesBar.value = prefs.showFavoritesBar
        miniMapState.value = miniMapState.value.copy(visible = prefs.miniMapVisible)
        session.setDisplayNameFormat(prefs.displayNameFormat)

        // Graphics & Phototools
        val nextBackend = RenderEngineBackend.byKey(prefs.renderEngineBackendKey)
        val nextFilamentApi = FilamentGraphicsApi.byKey(prefs.filamentGraphicsApiKey)
        renderEngineBackend.value = nextBackend
        filamentGraphicsApi.value = nextFilamentApi
        val cachedVulkanCapability = RenderBackendProbe.detectDeviceVulkanCapability(app, allowEglProbe = false)
        renderBackendStatus.value = RenderBackendProbe.detectDeviceGlEsVersion(app).let { (major, minor) ->
            RenderBackendProbe.evaluatePreFlight(
                requested = nextBackend,
                glesMajor = major,
                glesMinor = minor,
                filamentApiPreference = nextFilamentApi,
                vulkanCapability = cachedVulkanCapability,
            )
        }
        if (cachedVulkanCapability.gpuRenderer.isBlank()) {
            refreshRenderBackendCapabilityAsync()
        }
        dynamicSkyIbl.value = prefs.dynamicSkyIbl
        shadowDetail.value = prefs.shadowDetail
        shadowResolutionScale.value = prefs.shadowResolutionScale
        glowOn.value = prefs.glowOn
        showHoverText.value = prefs.showHoverText
        showAvatarNameplates.value = prefs.showAvatarNameplates
        antiAliasingMode.value = prefs.antiAliasingMode
        ssaoQuality.value = prefs.ssaoQuality
        ssrEnabled.value = prefs.ssrEnabled
        vramBudgetMb.value = prefs.vramBudgetMb
        sharedRenderPool.updateVramBudgetMb(prefs.vramBudgetMb)
        maxAvatarComplexity.value = prefs.maxAvatarComplexity
        avatarOverrides.value = prefs.loadAvatarOverrides()
        stereoPreviewEnabled.value = prefs.stereoPreviewEnabled
        gpuSkinningEnabled.value = prefs.gpuSkinningEnabled
        drawDistanceMeters.value = prefs.drawDistanceMeters
        maxDrawnObjects.value = prefs.maxDrawnObjects
        lodFactor.value = prefs.lodFactor
        dynamicResolutionEnabled.value = prefs.dynamicResolutionEnabled
        batterySaverEnabled.value = prefs.batterySaverEnabled
        vsyncMode.value = VSyncMode.byKey(prefs.vsyncModeKey)
        _frameRateCap.value = FrameRateCap.byKey(prefs.frameRateCapKey)
        predictiveTexturePreloading.value = prefs.predictiveTexturePreloading
        predictivePreloader.enabled = prefs.predictiveTexturePreloading
        keepWorldSceneInBackground.value = prefs.keepWorldSceneInBackground
        pictureInPictureEnabled.value = prefs.pictureInPictureEnabled
        showRenderStats.value = prefs.showRenderStats
        xrIpdMm.value = prefs.xrIpdMm
        xrHeadTrackingEnabled.value = prefs.xrHeadTrackingEnabled
        savedGraphicsPresets.value = prefs.loadSavedGraphicsPresets()
        cameraBookmarks.value = prefs.loadCameraBookmarks()
        auroraSettings.value = AuroraRenderSettings(
            godRaysEnabled = prefs.auroraGodRaysEnabled,
            godRaysIntensity = prefs.auroraGodRaysIntensity,
            skyAuroraEnabled = prefs.auroraSkyEnabled,
            skyAuroraIntensity = prefs.auroraSkyIntensity,
            skyAuroraForcePreview = auroraSettings.value.skyAuroraForcePreview,
            fogDensityMultiplier = prefs.auroraFogDensityMultiplier,
            bloomStrength = prefs.auroraBloomStrength,
            progressiveAvatarStreaming = prefs.auroraProgressiveAvatarStreaming,
        ).normalized()
        weatherSettings.value = WeatherPreset.fromKey(prefs.weatherPresetKey).toSettings()
        cinematicLook.value = prefs.loadCinematicLook()
        savedLookPresets.value = prefs.loadSavedLookPresets()
        customPosePresets.value = AvatarPoser.parsePresets(prefs.savedPosePresetsJson)

        // Controls & Audio
        worldInput.updateConfig(InputConfig.parse(prefs.inputConfigRaw))
        movementControlStyle.value = prefs.movementControlStyle
        joystickHorizontalMode.value = prefs.joystickHorizontalMode
        thumbstickPlacement.value = prefs.thumbstickPlacement
        hudOverlayLayoutSettings.value = prefs.hudOverlayLayoutSettings
        quickTouchEnabled.value = prefs.quickTouchEnabled
        hapticFeedbackEnabled.value = prefs.hapticFeedbackEnabled
        autoSendDictatedChat.value = prefs.autoSendDictatedChat
        hideSelfInMouselook.value = prefs.hideSelfInMouselook
        _handheldGyroEnabled.value = prefs.handheldGyroEnabled
        audioSettings.value = AudioSettings.load(prefs)
        session.updateVoiceProcessingSettings(prefs.loadVoiceProcessingSettings())

        // Grids & Navigation
        customGrids.value = prefs.loadCustomGrids()
        savedAccounts.value = prefs.loadSavedAccounts()
        autoReconnect.value = prefs.autoReconnect
        keepWifiOn.value = prefs.keepWifiOn
        recentTeleportLocations.value = prefs.loadRecentTeleportLocations(prefs.gridKey)

        // Social & AO
        contacts.value = prefs.loadContacts()
        chatLogsEnabled.value = prefs.chatLogsEnabled
        notifyPrivateIm.value = prefs.notifyPrivateIm
        notifyGroupChat.value = prefs.notifyGroupChat
        notifyLocalChat.value = prefs.notifyLocalChat
        notifyInventoryOffers.value = prefs.notifyInventoryOffers
        notifyWorldAlerts.value = prefs.notifyWorldAlerts
        notifyIncomingVoiceCalls.value = prefs.notifyIncomingVoiceCalls
        syncNotificationTonesFromPrefs()
        rlvaEnabled.value = prefs.rlvaEnabled
        rlvaOwnerVerificationMode.value = prefs.rlvaOwnerVerificationMode
        rlvaTrustedOwners.value = prefs.loadRlvaTrustedOwners()
        lovenseConfig.value = prefs.loadLovenseConfig()
        val accountKey = activeAccountKey()
        aoProfile.value = prefs.loadAoProfile(accountKey)
        assetBlacklistStore.loadPermanent(
            entries = prefs.loadAssetBlacklist(accountKey),
            clearTemporary = false,
            selfAvatarId = session.selfId,
        )
        session.updatePresenceConfig(
            session.presenceConfig.value.copy(
                awayMessage = prefs.awayMessage,
                busyMessage = prefs.busyMessage,
                busyAutoDeclineTp = prefs.busyAutoDeclineTp,
                busyAutoDeclineInventory = prefs.busyAutoDeclineInventory,
            ),
        )

        // Advanced & Storage (preserves disk caches and Keystore secrets)
        developerModeEnabled.value = prefs.developerModeEnabled
        performanceMonitorEnabled.value = prefs.performanceMonitorEnabled
        biometricPaymentConfirmEnabled.value = prefs.biometricPaymentConfirmEnabled
        biometricPaymentThresholdLinden.value = prefs.biometricPaymentThresholdLinden
        biometricSavedAccountUnlockEnabled.value = prefs.biometricSavedAccountUnlockEnabled
        bugReporter.reloadPreferences()
        val scopePref = prefs.mcpAccessScope
        mcpAccessScope.value = scopePref
        mcpLanEnabled.value =
            scopePref == McpAccessScope.LAN || scopePref == McpAccessScope.REMOTE_PUBLIC
        mcpPublicEndpointUrl.value = prefs.mcpPublicEndpointUrl
        mcpRelayUrl.value = prefs.mcpRelayUrl
        mcpPort.value = prefs.mcpPort
        mcpPolicy.reloadPersistedPermissions(prefs.loadMcpToolPermissions())

        val targetLimitMb = prefs.cacheTotalLimitMb
        val targetAutoPurge = prefs.cacheAutoPurgeEnabled
        val targetMinFreeMb = prefs.cacheMinFreeDiskMb
        val bucketStates = CacheBucket.entries.associateWith { prefs.isCacheBucketEnabled(it) }
        cacheTotalLimitMb.value = targetLimitMb
        cacheAutoPurgeEnabled.value = targetAutoPurge
        cacheMinFreeDiskMb.value = targetMinFreeMb
        scope.launch(Dispatchers.IO) {
            caches.setTotalLimitMb(targetLimitMb)
            caches.setDiskSpacePolicy(
                DiskSpacePolicy(
                    minFreeDiskBytes = targetMinFreeMb.toLong() * AssetCacheManager.BYTES_PER_MIB,
                    autoPurgeEnabled = targetAutoPurge,
                ),
            )
            for ((bucket, enabled) in bucketStates) {
                caches.setBucketEnabled(bucket, enabled)
            }
            streamingCache.reconfigure(
                newRootDir = caches.rootDirectory(),
                newStreamingLimitBytes = caches.bucketLimitBytes(CacheBucket.STREAMING),
                newDownloadsLimitBytes = caches.bucketLimitBytes(CacheBucket.DOWNLOADS),
                newStreamingEnabled = caches.isBucketEnabled(CacheBucket.STREAMING),
                newDownloadsEnabled = caches.isBucketEnabled(CacheBucket.DOWNLOADS),
            )
            cacheOverview.value = caches.overview()
        }
    }

    private fun syncNotificationTonesFromPrefs() {
        val previousTones = notificationToneUris.value
        val reloadedTones = BackgroundNotificationChannel.entries.associateWith { ch ->
            normalizeNotificationToneUri(prefs.notificationToneUri(ch.channelId))
        }
        notificationToneUris.value = reloadedTones
        for (channel in BackgroundNotificationChannel.entries) {
            val previousTone = normalizeNotificationToneUri(previousTones[channel])
            val nextTone = reloadedTones[channel]
            if (previousTone != nextTone) {
                val previousRevision = (
                    notificationChannelRevisions.value[channel]
                        ?: prefs.notificationChannelRevision(channel.channelId)
                    ).coerceAtLeast(1)
                val nextRevision = previousRevision + 1
                prefs.setNotificationChannelRevision(channel.channelId, nextRevision)
                notificationChannelRevisions.update { it + (channel to nextRevision) }
                backgroundNotifications.rotateChannelTone(
                    channel = channel,
                    previousRevision = previousRevision,
                    newRevision = nextRevision,
                    toneUri = nextTone,
                )
            }
        }
    }

    /** Serializes allowlisted non-secret settings for [categories] into a versioned JSON backup. */
    fun exportSettingsBackupJson(
        categories: Set<SettingsCategory> = SettingsCategory.entries.toSet(),
    ): String {
        val doc = prefs.exportSettingsBackup(
            appVersion = AppVersion.read(app).versionName,
            categories = categories,
        )
        return SettingsBackupCodec.encode(doc)
    }

    /**
     * Imports only [selectedCategories] from [document], resyncs all live flows immediately, and
     * returns a [SettingsImportResult] with an in-memory rollback snapshot.
     */
    fun importSettingsBackup(
        document: SettingsBackupDocument,
        selectedCategories: Set<SettingsCategory>,
    ): SettingsImportResult {
        val result = prefs.importSettingsBackup(document, selectedCategories)
        reloadPreferencesFromStore()
        bugReporter.recordBreadcrumb(
            "settings",
            "Restored ${result.appliedEntryCount} settings across ${result.appliedCategories.size} categories",
        )
        return result
    }

    /**
     * Resets all allowlisted settings in [categories] to defaults, resyncs live flows immediately,
     * and returns an in-memory [SettingsRollbackSnapshot] for Undo.
     */
    fun resetSettingsCategories(categories: Set<SettingsCategory>): SettingsRollbackSnapshot {
        val rollback = prefs.resetSettingsCategories(categories)
        reloadPreferencesFromStore()
        bugReporter.recordBreadcrumb(
            "settings",
            "Reset ${categories.size} settings categories (${rollback.totalAffectedEntries} stored entries)",
        )
        return rollback
    }

    /** Reverts a prior reset or import using [snapshot] and resyncs all live flows immediately. */
    fun restoreSettingsRollback(snapshot: SettingsRollbackSnapshot) {
        prefs.restoreSettingsRollback(snapshot)
        reloadPreferencesFromStore()
        bugReporter.recordBreadcrumb(
            "settings",
            "Undid settings change across ${snapshot.categories.size} categories",
        )
    }

    fun saveContact(c: Contact) {
        val list = contacts.value.filterNot { it.id == c.id } + c
        contacts.value = list
        prefs.saveContacts(list)
    }

    fun deleteContact(id: String) {
        val list = contacts.value.filterNot { it.id == id }
        contacts.value = list
        prefs.saveContacts(list)
    }

    /**
     * Scans all currently loaded 3D meshes, sculpts, and scene objects for reversed normals,
     * inverted UV coordinates, and negative scaling issues.
     */
    fun scanLoaded3DMeshes(
        includePrimsAndAvatar: Boolean = true,
    ): SceneMeshScanSummary {
        val propsByUuid = session.objectProperties.value
        val namesByLocalId = session.scene.snapshot().mapNotNull { obj ->
            val name = obj.fullId?.let { propsByUuid[it]?.name }?.takeIf { it.isNotBlank() }
            if (name != null) obj.localId to name else null
        }.toMap()
        val summary = MeshAssetDiagnostics.scanSceneAndLoadedAssets(
            scene = session.scene,
            meshFetcher = meshes,
            sculptFetcher = sculpts,
            objectNames = namesByLocalId,
            includePrimsAndAvatar = includePrimsAndAvatar,
        )
        bugReporter.recordBreadcrumb(
            "mesh_scan",
            "Scanned ${summary.totalAssetsScanned} 3D assets: ${summary.flaggedCount} flagged " +
                "(revNormals=${summary.reversedNormalsCount}, invUV=${summary.invertedUvsCount}, negScale=${summary.negativeScalingCount})",
        )
        return summary
    }

    data class CapturedWorldSceneBundle(
        val sceneReportMarkdown: String = "",
        val sceneObjectCount: Int = 0,
        val sceneDrawnCount: Int = 0,
        val snapshot: CapturedSnapshot? = null,
    )

    /** Live hook registered by [WorldScreen] while mounted to capture the active Filament scene + SurfaceView snapshot. */
    @Volatile
    var activeWorldCaptureHook: (suspend (includeScene: Boolean, includeSnapshot: Boolean, resolveMissingNames: Boolean) -> CapturedWorldSceneBundle?)? = null

    /** Most recently captured live viewport snapshot from Phototools or 3D Diagnostics, reusable across tabs. */
    val lastCapturedSnapshot = MutableStateFlow<CapturedSnapshot?>(null)

    fun updateCachedViewportSnapshot(snapshot: CapturedSnapshot?) {
        if (snapshot != null) {
            lastCapturedSnapshot.value = snapshot
        }
    }

    /**
     * Captures the full 3D scene report (every object/avatar/attachment/shader/filter in the active
     * region) and, if requested, the current 2D viewport snapshot for inclusion in a bug report.
     * Falls back gracefully to [session.scene] when called from `More -> Diagnostics` while logged in.
     */
    suspend fun captureFullSceneForBugReport(
        includeScene: Boolean = true,
        includeSnapshot: Boolean = true,
        resolveMissingNames: Boolean = true,
        snapshotOverride: CapturedSnapshot? = null,
    ): CapturedWorldSceneBundle {
        val needLiveSnapshot = includeSnapshot && snapshotOverride == null
        val liveBundle = runCatching {
            activeWorldCaptureHook?.invoke(includeScene, needLiveSnapshot, resolveMissingNames)
        }.getOrNull()
        if (liveBundle?.snapshot != null) {
            lastCapturedSnapshot.value = liveBundle.snapshot
        }
        if (liveBundle != null) {
            return liveBundle.copy(
                snapshot = when {
                    !includeSnapshot -> null
                    snapshotOverride != null -> snapshotOverride
                    else -> liveBundle.snapshot ?: lastCapturedSnapshot.value
                },
            )
        }

        val fallbackSnap = if (includeSnapshot) snapshotOverride ?: lastCapturedSnapshot.value else null
        if (!includeScene) {
            return CapturedWorldSceneBundle(snapshot = fallbackSnap)
        }

        val allObjects = session.scene.snapshot()
        if (allObjects.isEmpty()) {
            return CapturedWorldSceneBundle(snapshot = fallbackSnap)
        }

        if (resolveMissingNames) {
            val missing = allObjects.asSequence()
                .filter { obj ->
                    val name = session.objectPropertiesFor(obj.localId, obj.fullId)?.name
                        ?: obj.fullId?.let { session.knownName(it) }
                    name.isNullOrBlank() && !(obj.isAvatar && obj.fullId == null)
                }
                .map { it.localId to it.fullId }
                .distinctBy { it.first }
                .take(300)
                .toList()
            if (missing.isNotEmpty()) {
                val _ = runCatching { resolveNamesForObjects(missing, maxRequests = 300, timeoutMs = 1200L) }
            }
        }

        val byId = allObjects.associateBy { it.localId }
        val selfUuid = session.selfId
        val selfAv = selfUuid?.let { id -> allObjects.firstOrNull { it.isAvatar && it.fullId == id } }
        val selfAvPos = selfAv?.position ?: Vec3(128f, 128f, 25f)
        val eye = selfAvPos + Vec3(0f, -3f, 1.5f)
        val forward = Vec3(0f, 1f, 0f)
        var avatarsCount = 0
        var attachmentsCount = 0
        val diagObjects = allObjects.map { o ->
            val attachRoot = if (!o.isAvatar) session.scene.attachmentRoot(o) else null
            val ownerAv = attachRoot?.let { byId[it.parentId]?.takeIf { p -> p.isAvatar } }
            val isHud = attachRoot != null && AttachmentPoint.isHud(attachRoot.attachmentPoint)
            if (o.isAvatar) avatarsCount++
            if (attachRoot != null && !isHud) attachmentsCount++
            val wt = session.scene.worldTransform(o) ?: (o.position to o.rotation)
            val center = wt.first
            val rot = wt.second
            val scale = if (o.isAvatar) Vec3(1f, 1f, 1f) else o.scale
            val halfExtents = Vec3(
                kotlin.math.max(0.05f, kotlin.math.abs(scale.x) * 0.5f),
                kotlin.math.max(0.05f, kotlin.math.abs(scale.y) * 0.5f),
                kotlin.math.max(0.05f, kotlin.math.abs(scale.z) * 0.5f),
            )
            val radius = halfExtents.length().coerceAtLeast(0.05f)
            val coverage = SceneDiagnosticsAnalyzer.estimateScreenCoverage(
                eye = eye,
                forward = forward,
                fovYDegrees = 60f,
                center = center,
                radius = radius,
                halfExtents = halfExtents,
                worldRot = rot,
            )
            val isSelfAv = o.isAvatar && o.localId == selfAv?.localId
            val isSelfAtt = attachRoot != null && ownerAv?.localId == selfAv?.localId
            val category = when {
                o.isAvatar -> if (isSelfAv) SceneObjectCategory.SELF_AVATAR else SceneObjectCategory.OTHER_AVATAR
                attachRoot != null -> if (isSelfAtt || isHud) SceneObjectCategory.SELF_ATTACHMENT else SceneObjectCategory.OTHER_ATTACHMENT
                o.particles != null && o.sculpt == null -> SceneObjectCategory.PARTICLE_EMITTER
                o.sculpt?.kind == SculptKind.SCULPT -> SceneObjectCategory.WORLD_SCULPT
                o.sculpt?.kind == SculptKind.MESH -> SceneObjectCategory.WORLD_MESH
                else -> SceneObjectCategory.WORLD_PRIM
            }
            val attachmentPointName = attachRoot?.let { AttachmentPoint.of(it.attachmentPoint)?.name }
            val geomKind = when {
                o.isAvatar -> "AvatarBody"
                o.sculpt?.kind == SculptKind.MESH -> "LLMesh"
                o.sculpt != null -> "Sculpt"
                else -> "Prim"
            }
            val rawSimName = session.objectPropertiesFor(o.localId, o.fullId)?.name?.takeIf { it.isNotBlank() }
                ?: o.fullId?.let { session.knownName(it) }?.takeIf { it.isNotBlank() }
            val ownerName = ownerAv?.fullId?.let { session.knownName(it) }?.takeIf { it.isNotBlank() }
                ?: o.ownerId?.let { session.knownName(it) }?.takeIf { it.isNotBlank() }
            val displayName = SceneDiagnosticsAnalyzer.buildAutoDisplayName(
                localId = o.localId,
                rawSimName = rawSimName,
                hoverText = o.text,
                category = category,
                attachmentPointName = attachmentPointName,
                ownerName = ownerName,
                geometryKind = geomKind,
                params = o.params,
            )
            val facesDiag = o.textures?.let { te ->
                (listOf(0) + te.explicitFaces.sorted()).distinct().map { fi ->
                    val app = te.face(fi)
                    val rgba = app.color
                    DrawnFaceDiagnostics(
                        faceIndex = fi,
                        shaderPath = "scene_cache",
                        hidden = false,
                        colorR = rgba.getOrElse(0) { 1f },
                        colorG = rgba.getOrElse(1) { 1f },
                        colorB = rgba.getOrElse(2) { 1f },
                        alpha = rgba.getOrElse(3) { 1f },
                        fullbright = app.fullbright,
                        glow = app.glow,
                        repeatU = app.repeatU,
                        repeatV = app.repeatV,
                        textureId = if (app.hasTexture) app.textureId.toString() else null,
                        textureState = if (app.hasTexture) "cached" else "none",
                        isBom = false,
                        pbrAlphaMode = null,
                        isInvisibleTexUuid = false,
                    )
                }
            }.orEmpty()
            val renderState = if (isHud) "HUD_ATTACHMENT" else "SCENE_CACHE"
            val (labels, suspectScore) = SceneDiagnosticsAnalyzer.classifyLabels(
                category = category,
                renderState = renderState,
                scale = scale,
                boundingRadius = radius,
                coverage = coverage,
                rawSimName = rawSimName,
                skinningMode = if (o.isAvatar) "Avatar" else "Static",
                geometryKind = geomKind,
                meshAnomalySummary = null,
                faces = facesDiag,
                pcode = o.pcode,
            )
            SceneObjectDiagnostics(
                localId = o.localId,
                fullId = o.fullId?.toString(),
                displayName = displayName,
                rawSimName = rawSimName,
                hoverText = o.text,
                category = category,
                renderState = renderState,
                ownerAvatarId = ownerAv?.localId,
                ownerName = ownerName,
                attachmentPointName = attachmentPointName,
                worldPos = center,
                worldRot = rot,
                scale = scale,
                boundingRadius = radius,
                distanceMeters = coverage.distanceMeters,
                screenFillPercent = coverage.screenFillPercent,
                inFrustum = true,
                cameraInsideBounds = coverage.cameraInsideBounds,
                geometryKind = geomKind,
                assetId = o.sculpt?.assetId?.toString(),
                lod = null,
                skinningMode = if (o.isAvatar) "Avatar" else "Static",
                meshAnomalySummary = null,
                labels = labels,
                suspectScore = suspectScore,
                faces = facesDiag,
            )
        }.sortedWith(
            compareByDescending<SceneObjectDiagnostics> { it.suspectScore }
                .thenBy { it.distanceMeters },
        )

        val region = session.region.value
        val snapshotObj = SceneDiagnosticsSnapshot(
            timestampMs = System.currentTimeMillis(),
            regionName = region?.name ?: "Unknown Region",
            cameraEye = eye,
            cameraLookAt = selfAvPos,
            cameraMode = "Scene Cache",
            fovDegrees = 60f,
            drawDistanceMeters = drawDistanceMeters.value,
            waterHeight = region?.waterHeight ?: 20f,
            filter = RenderDebugFilter(hideSelfInMouselook = hideSelfInMouselook.value),
            drawnCount = 0,
            inSightTotalCount = diagObjects.size,
            regionObjectCount = allObjects.size,
            avatarsCount = avatarsCount,
            attachmentsCount = attachmentsCount,
            particlesCount = diagObjects.count { it.category == SceneObjectCategory.PARTICLE_EMITTER },
            lightsCount = 0,
            skyEnabled = true,
            cloudsActive = true,
            starsActive = true,
            terrainActive = true,
            waterActive = true,
            materialStatuses = runCatching { MobileMaterialCompiler.records.value }.getOrDefault(emptyList()),
            objects = diagObjects,
        )
        return CapturedWorldSceneBundle(
            sceneReportMarkdown = SceneDiagnosticsFormatter.toFullSceneMarkdown(snapshotObj),
            sceneObjectCount = allObjects.size,
            sceneDrawnCount = 0,
            snapshot = fallbackSnap,
        )
    }

    internal val activeRenderEngineRegistry = ActiveRenderEngineRegistry()

    fun registerActiveRenderEngine(engine: WorldRenderEngine) {
        activeRenderEngineRegistry.register(engine)
    }

    fun unregisterActiveRenderEngine(engine: WorldRenderEngine) {
        activeRenderEngineRegistry.unregister(engine)
    }

    /**
     * Release evictable decoded asset buffers from JVM heap under Android memory pressure.
     * Raw assets remain persisted in [caches] so visible assets reload without re-downloading.
     */
    fun trimMemory(aggressive: Boolean) {
        trimMemory(if (aggressive) MemoryTrimTier.AGGRESSIVE else MemoryTrimTier.NORMAL)
    }

    /**
     * Release evictable CPU and GPU caches according to [tier] without clearing disk caches.
     */
    fun trimMemory(tier: MemoryTrimTier) {
        val aggressive = tier.isAggressive
        streamingCache.clearMemoryCache()
        textures.trimMemory()
        sculpts.trimMemory()
        animations.trimMemory()
        sharedRenderPool.trimMemory(aggressive)
        soundController.trimMemory(aggressive)
        activeRenderEngineRegistry.dispatchTrimMemory(tier)
        if (aggressive) {
            meshes.trimMemory()
            materials.trimMemory()
            legacyMaterials.trimMemory()
            sounds.trimMemory()
            session.settingsAssets.trimMemory()
        }
    }

    // ---- Touch Joystick & Quick-Prefs ----------------------------------------------------------

    fun setMovementControlStyle(style: MovementControlStyle) {
        prefs.movementControlStyle = style
        movementControlStyle.value = style
    }

    fun setJoystickHorizontalMode(mode: JoystickHorizontalMode) {
        prefs.joystickHorizontalMode = mode
        joystickHorizontalMode.value = mode
    }

    fun setThumbstickPlacement(placement: ThumbstickPlacement) {
        prefs.thumbstickPlacement = placement
        thumbstickPlacement.value = placement
    }

    fun updateHudOverlayLayoutSettings(
        transform: (HudOverlayLayoutSettings) -> HudOverlayLayoutSettings,
    ) {
        val next = transform(hudOverlayLayoutSettings.value).normalized()
        if (next == hudOverlayLayoutSettings.value) return
        prefs.hudOverlayLayoutSettings = next
        hudOverlayLayoutSettings.value = next
    }

    fun setGlobalHudScale(scale: Float) {
        updateHudOverlayLayoutSettings { it.copy(globalScale = scale) }
    }

    fun setHudHorizontalPadding(padding: Float) {
        updateHudOverlayLayoutSettings { it.copy(horizontalPadding = padding) }
    }

    fun setHudTopPadding(padding: Float) {
        updateHudOverlayLayoutSettings { it.copy(topPadding = padding) }
    }

    fun setHudBottomPadding(padding: Float) {
        updateHudOverlayLayoutSettings { it.copy(bottomPadding = padding) }
    }

    fun applyHudPaddingPreset(preset: HudOverlayPaddingPreset) {
        updateHudOverlayLayoutSettings { it.withPreset(preset) }
    }

    fun resetHudOverlayLayoutSettings() {
        updateHudOverlayLayoutSettings { HudOverlayLayoutSettings.DEFAULT }
    }

    // ---- Presence (Online / Away / Busy & Auto-Response) ---------------------------------------

    fun setPresenceStatus(status: PresenceStatus) {
        session.setPresence(status)
    }

    fun updatePresenceSettings(
        awayMessage: String,
        busyMessage: String,
        busyAutoDeclineTp: Boolean,
        busyAutoDeclineInventory: Boolean = prefs.busyAutoDeclineInventory,
    ) {
        prefs.awayMessage = awayMessage
        prefs.busyMessage = busyMessage
        prefs.busyAutoDeclineTp = busyAutoDeclineTp
        prefs.busyAutoDeclineInventory = busyAutoDeclineInventory
        session.updatePresenceConfig(
            session.presenceConfig.value.copy(
                awayMessage = prefs.awayMessage,
                busyMessage = prefs.busyMessage,
                busyAutoDeclineTp = prefs.busyAutoDeclineTp,
                busyAutoDeclineInventory = prefs.busyAutoDeclineInventory,
            ),
        )
    }

    // ---- Per-Account Chat & IM Logs (Zero-Permission App-Private Storage) ----------------------

    fun activeAccountKey(): String {
        val grid = prefs.gridKey.ifBlank { "agni" }
        val name = session.selfName?.takeIf { it.isNotBlank() } ?: prefs.rememberedName.ifBlank { "resident" }
        return "${grid}_$name"
    }

    fun activeAccountLabel(): String = session.selfName?.takeIf { it.isNotBlank() } ?: prefs.rememberedName.ifBlank { "Resident" }

    fun setChatLogsEnabled(enabled: Boolean) {
        prefs.chatLogsEnabled = enabled
        chatLogsEnabled.value = enabled
    }

    suspend fun loadChatLogs(): List<ChatLogRecord> = withContext(Dispatchers.IO) {
        chatLogStore.loadAll(activeAccountKey())
    }

    suspend fun clearChatLogs() = withContext(Dispatchers.IO) {
        chatHydrationJob?.cancel()
        chatHydrationJob = null
        chatLogStore.clear(activeAccountKey())
        session.clearHistoricalChat()
    }

    // ---- Built-In Client-Side Animation Overrider (AO) -----------------------------------------

    private fun evaluateAoNow(forceNextStand: Boolean = false) {
        val (updates, runtime) = aoController.evaluate(
            profile = aoProfile.value,
            locomotion = session.locomotion.value,
            nowMs = System.currentTimeMillis(),
            forceNextStand = forceNextStand,
        )
        aoRuntime.value = runtime
        if (updates.isNotEmpty() && session.state.value == ConnectionState.CONNECTED) {
            session.sendAnimations(updates)
        }
    }

    private fun updateAoProfile(transform: (AoProfile) -> AoProfile) {
        val updated = transform(aoProfile.value)
        aoProfile.value = updated
        prefs.saveAoProfile(activeAccountKey(), updated)
        if (session.state.value == ConnectionState.CONNECTED) {
            evaluateAoNow()
        } else {
            aoRuntime.value = AoRuntimeState(
                enabled = updated.enabled,
                activeSetId = updated.activeSet().id,
                activeSetName = updated.activeSet().name,
            )
        }
    }

    fun setAoEnabled(enabled: Boolean) = updateAoProfile { it.copy(enabled = enabled) }

    // ---- Avatar Health Recovery ----------------------------------------------------------------

    /**
     * Stop all active animations on the self avatar via `AgentAnimation`, pausing client-side AO
     * first so it does not immediately restart animations during recovery.
     */
    fun stopAvatarAnimationsForRecovery(): app.linkpoint.core.AvatarHealthActionResult {
        if (aoProfile.value.enabled) {
            setAoEnabled(false)
        }
        return session.stopAvatarAnimations()
    }

    /**
     * Stop all active animations, pause client-side AO, revoke runtime permissions from animating
     * and session-granted script objects, and release script-captured controls.
     */
    fun stopAnimationsAndRevokeForRecovery(): app.linkpoint.core.AvatarHealthActionResult {
        if (aoProfile.value.enabled) {
            setAoEnabled(false)
        }
        return session.stopAnimationsAndRevokePermissions()
    }

    /** Resync worn mesh and scripted attachments with the region. */
    fun refreshAttachmentsForRecovery(): app.linkpoint.core.AvatarHealthActionResult = session.refreshWornAttachments()

    /** Force a full Bakes on Mesh and classic wearable appearance rebake. */
    fun forceAppearanceUpdateForRecovery(): app.linkpoint.core.AvatarHealthActionResult = session.forceAvatarAppearanceUpdate()

    /** Run full one-tap avatar recovery: pause AO, stop & revoke, reset skeleton, refresh attachments, and rebake. */
    fun fullAvatarResetForRecovery(onResetSkeleton: () -> Unit): app.linkpoint.core.AvatarHealthActionResult {
        if (aoProfile.value.enabled) {
            setAoEnabled(false)
        }
        return session.fullAvatarReset(onResetSkeleton = onResetSkeleton)
    }

    fun selectAoSet(setId: String) = updateAoProfile { profile ->
        if (profile.sets.any { it.id == setId }) profile.copy(activeSetId = setId) else profile
    }

    fun createAoSet(name: String) {
        val clean = name.trim().ifBlank { "AO Set ${aoProfile.value.sets.size + 1}" }.take(40)
        val newSet = AoSet(name = clean)
        updateAoProfile { it.copy(activeSetId = newSet.id, sets = it.sets + newSet) }
    }

    fun renameAoSet(setId: String, newName: String) {
        val clean = newName.trim().take(40)
        if (clean.isEmpty()) return
        updateAoProfile { profile ->
            profile.copy(sets = profile.sets.map { if (it.id == setId) it.copy(name = clean) else it })
        }
    }

    fun deleteAoSet(setId: String) = updateAoProfile { profile ->
        if (profile.sets.size <= 1) return@updateAoProfile profile
        val remaining = profile.sets.filterNot { it.id == setId }
        val nextActive = if (profile.activeSetId == setId) remaining.first().id else profile.activeSetId
        profile.copy(activeSetId = nextActive, sets = remaining)
    }

    fun updateAoSetOptions(
        setId: String,
        standCycleSeconds: Int? = null,
        randomizeStands: Boolean? = null,
        overrideSits: Boolean? = null,
    ) = updateAoProfile { profile ->
        profile.copy(
            sets = profile.sets.map { set ->
                if (set.id != setId) {
                    set
                } else {
                    set.copy(
                        standCycleSeconds = standCycleSeconds?.coerceIn(5, 600) ?: set.standCycleSeconds,
                        randomizeStands = randomizeStands ?: set.randomizeStands,
                        overrideSits = overrideSits ?: set.overrideSits,
                    )
                }
            },
        )
    }

    fun addAnimationToAo(slot: AoSlot, item: InventoryItem) {
        val assetId = item.assetId ?: item.id
        val entry = AoAnimEntry(itemId = item.id, assetId = assetId, name = item.name.ifBlank { "Animation" })
        updateAoProfile { profile ->
            val activeId = profile.activeSet().id
            profile.copy(
                sets = profile.sets.map { set ->
                    if (set.id == activeId) set.withAnimationAdded(slot, entry) else set
                },
            )
        }
    }

    fun removeAnimationFromAo(slot: AoSlot, assetId: UUID) = updateAoProfile { profile ->
        val activeId = profile.activeSet().id
        profile.copy(
            sets = profile.sets.map { set ->
                if (set.id == activeId) set.withAnimationRemoved(slot, assetId) else set
            },
        )
    }

    fun cycleAoStandNow() {
        if (session.state.value == ConnectionState.CONNECTED && aoProfile.value.enabled) {
            evaluateAoNow(forceNextStand = true)
        }
    }

    /**
     * Fetches a ZHAO-II / Firestorm AO configuration notecard from inventory, loads its parent
     * folder if unloaded, resolves referenced animation names against sibling folder items first
     * and loaded inventory animations second, and creates a new [AoSet] (or populates
     * [targetSetId] when provided).
     */
    suspend fun importZhaoAoNotecard(
        notecard: InventoryItem,
        targetSetId: String? = null,
    ): ZhaoAoImportResult {
        val text = session.fetchNotecardText(notecard)
        val parsed = ZhaoAoNotecardParser.parse(text)
        val parentFolderId = notecard.parentId
        if (parentFolderId !in session.inventory.value.loaded) {
            try {
                session.fetchInventoryFolder(parentFolderId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort sibling folder fetch; fall back to currently loaded inventory.
            }
        }
        val inv = session.inventory.value
        val siblings = inv.items[parentFolderId].orEmpty()
        val allLoaded = inv.items.values.flatten()
        val existingTarget = targetSetId?.let { id -> aoProfile.value.sets.firstOrNull { it.id == id } }
        val resolvedSetName = existingTarget?.name
            ?: notecard.name.trim().ifBlank { "AO Set ${aoProfile.value.sets.size + 1}" }.take(40)
        val resolution = ZhaoAoNotecardParser.resolve(
            parsed = parsed,
            preferredAnimations = siblings,
            fallbackAnimations = allLoaded,
            setName = resolvedSetName,
        )
        if (resolution.importedCount == 0) {
            return resolution
        }
        var resultSetId: String? = null
        updateAoProfile { profile ->
            val target = targetSetId?.let { id -> profile.sets.firstOrNull { it.id == id } }
            if (target != null) {
                var merged: AoSet = target
                for ((slot, entries) in resolution.resolvedSlots) {
                    for (entry in entries) {
                        merged = merged.withAnimationAdded(slot, entry)
                    }
                }
                resultSetId = merged.id
                profile.copy(
                    activeSetId = merged.id,
                    sets = profile.sets.map { if (it.id == merged.id) merged else it },
                )
            } else {
                val newSet = AoSet(
                    name = resolvedSetName,
                    slots = resolution.resolvedSlots,
                )
                resultSetId = newSet.id
                profile.copy(
                    activeSetId = newSet.id,
                    sets = profile.sets + newSet,
                )
            }
        }
        return resolution.copy(setId = resultSetId, setName = resolvedSetName)
    }

    // ---- Multi-Account Alt Switcher ------------------------------------------------------------

    fun removeSavedAccount(profile: SavedAccountProfile, alsoClearPassword: Boolean = true) {
        if (alsoClearPassword) {
            prefs.clearSavedPassword(profile.gridKey, profile.residentName)
            savedPasswordCount.value = prefs.savedPasswordCount()
        }
        savedAccounts.value = prefs.removeSavedAccount(profile.gridKey, profile.residentName)
        cachedFavoritesRevision.value += 1L
    }

    /**
     * Switch cleanly to a saved alt profile. If currently logged in, logs out first; if a saved
     * Keystore password exists and grid ToS is already accepted, signs right in automatically,
     * otherwise lands on LoginScreen pre-filled for that alt.
     */
    fun switchToSavedAccount(profile: SavedAccountProfile) {
        userWantsConnected = false
        retainedSecret = ""
        retainedRemember = false
        autoReconnectController.cancel()
        clearSessionTransientState(userInitiated = true)
        scope.launch {
            if (session.state.value != ConnectionState.DISCONNECTED) {
                session.logout()
                stopSessionForegroundService()
                repeat(40) {
                    if (session.state.value == ConnectionState.DISCONNECTED) return@repeat
                    delay(100L)
                }
            }
            prefs.gridKey = profile.gridKey
            prefs.rememberedName = profile.residentName
            prefs.startLocation = profile.startLocation
            prefs.remember = true
            val pwd = prefs.savedPassword(profile.gridKey, profile.residentName)
            val targetGrid = Grid.byKey(profile.gridKey, customGrids.value)
            if (pwd.isNotEmpty() && prefs.tosAccepted(targetGrid.key)) {
                login(
                    grid = targetGrid,
                    name = profile.residentName,
                    password = pwd,
                    remember = true,
                    start = profile.startLocation,
                    mfaToken = "",
                    savePassword = true,
                    tosAccepted = true,
                )
            }
        }
    }

    // ---- Shopping Tools: Guided Boxed-Object Quick Unpacker ------------------------------------

    fun dismissUnpackProgress() {
        unpackProgress.value = UnpackProgressState.Idle
    }

    /** Manual safe recovery invoked when the resident taps Take Box on the unconfirmed banner. */
    fun takeUnpackedBox(localId: Long) {
        if (session.state.value == ConnectionState.CONNECTED) {
            val _ = runCatching { session.takeObject(localId) }
        }
        unpackProgress.value = UnpackProgressState.Idle
    }

    /** Manual cleanup invoked only when the resident explicitly confirms box deletion. */
    fun deleteUnpackedBox(localId: Long) {
        if (session.state.value == ConnectionState.CONNECTED) {
            val _ = runCatching { session.deleteObject(localId) }
        }
        unpackProgress.value = UnpackProgressState.Idle
    }

    /**
     * Unpacks a boxed Inventory object (`assetType == 6`) by rezzing it briefly in front of the
     * avatar, matching only a newly rezzed object owned by the resident, fetching its task
     * inventory, copying all contents into a newly created matching folder, verifying delivery via
     * `fetchInventoryFolder`, and returning the box to Inventory via `takeObject`.
     * Never calls `deleteObject`.
     */
    fun unpackBoxItem(item: InventoryItem) {
        if (session.state.value != ConnectionState.CONNECTED) {
            unpackProgress.value = UnpackProgressState.Error(item.name, "Not connected to a region.")
            return
        }
        scope.launch {
            val boxName = item.name.ifBlank { "Unpacked Item" }
            try {
                unpackProgress.value = UnpackProgressState.Working(boxName, "Rezzing box in front of avatar…")
                val beforeLocalIds = session.scene.snapshot().map { it.localId }.toSet()
                val selfId = session.selfId
                val rezTarget = session.rezInventoryItem(item)

                var rezzedObj: SimObject? = null
                val inspectedLocalIds = HashSet<Long>()
                for (attempt in 0 until 16) {
                    delay(300L)
                    val candidates = session.scene.snapshot().filter { obj ->
                        obj.localId !in beforeLocalIds && !obj.isAvatar && obj.parentId == 0L
                    }
                    if (selfId != null) {
                        for (obj in candidates) {
                            val ownerMatchesOrUnknown = obj.ownerId == null || obj.ownerId == selfId
                            val needsProps = obj.fullId == null || !session.objectProperties.value.containsKey(obj.fullId)
                            if (ownerMatchesOrUnknown && needsProps && inspectedLocalIds.add(obj.localId)) {
                                val _ = runCatching { session.inspectObject(obj.localId) }
                            }
                        }
                    }
                    val matched = selectRezzedBoxCandidate(
                        candidates = candidates,
                        selfId = selfId,
                        boxName = boxName,
                        objectProperties = session.objectProperties.value,
                        rezTarget = rezTarget,
                    )
                    if (matched != null) {
                        rezzedObj = matched
                        break
                    }
                }

                val targetObj = rezzedObj
                if (targetObj == null) {
                    unpackProgress.value = UnpackProgressState.Error(
                        boxName,
                        "Box did not rez here. Check that this parcel allows building/rezzing, or move to a sandbox.",
                    )
                    return@launch
                }

                unpackProgress.value = UnpackProgressState.Working(boxName, "Reading contents inside box…")
                session.inspectObject(targetObj.localId)
                session.requestTaskInventory(targetObj.localId)

                val objId = targetObj.fullId
                var contents: List<TaskInventoryItem>? = null
                var loadFailure: String? = null
                for (attempt in 0 until 20) {
                    delay(350L)
                    if (objId != null) {
                        when (val st = session.taskInventoryStates.value[objId]) {
                            is TaskInventoryLoadState.Loaded -> {
                                contents = st.items
                                break
                            }

                            is TaskInventoryLoadState.Failed -> {
                                loadFailure = st.reason
                                break
                            }

                            TaskInventoryLoadState.Loading, null -> {
                                val fetched = session.taskInventories.value[objId]
                                if (!fetched.isNullOrEmpty()) {
                                    contents = fetched
                                    break
                                }
                            }
                        }
                    }
                }

                if (loadFailure != null) {
                    val _ = runCatching { session.takeObject(targetObj.localId) }
                    unpackProgress.value = UnpackProgressState.Error(
                        boxName,
                        "$loadFailure Box returned to Inventory.",
                    )
                    return@launch
                }

                val resolvedContents = contents
                if (resolvedContents == null) {
                    val _ = runCatching { session.takeObject(targetObj.localId) }
                    unpackProgress.value = UnpackProgressState.Error(
                        boxName,
                        "Timed out reading contents of \"$boxName\". Box returned to Inventory.",
                    )
                    return@launch
                }

                if (resolvedContents.isEmpty()) {
                    val _ = runCatching { session.takeObject(targetObj.localId) }
                    unpackProgress.value = UnpackProgressState.Error(
                        boxName,
                        "No copyable items were found inside \"$boxName\" (it may use a touch-to-unpack script — try wearing or touching it in-world). Box returned to Inventory.",
                    )
                    return@launch
                }

                unpackProgress.value = UnpackProgressState.Working(
                    boxName,
                    "Creating folder & copying ${resolvedContents.size} items…",
                )
                val parentId = item.parentId
                val destFolderId = runCatching {
                    session.createInventoryFolderAsync(parentId, boxName)
                }.getOrElse { err ->
                    if (err is kotlinx.coroutines.CancellationException) throw err
                    parentId
                }
                val existingItemIds = session.inventory.value.items[destFolderId].orEmpty().map { it.id }.toSet()
                val deliveredCounter = java.util.concurrent.atomic.AtomicInteger(0)
                val deliveryWatcher = launch {
                    session.inventoryDeliveries.collect { event ->
                        if (destFolderId in event.folderIds || parentId in event.folderIds) {
                            deliveredCounter.incrementAndGet()
                        }
                    }
                }
                try {
                    var copied = 0
                    for (entry in resolvedContents) {
                        session.copyTaskInventoryToFolder(targetObj.localId, destFolderId, entry.itemId)
                        copied++
                        delay(60L)
                    }

                    unpackProgress.value = UnpackProgressState.Working(boxName, "Verifying copied items in Inventory…")
                    var verified = false
                    for (attempt in 0 until 6) {
                        delay(500L)
                        runCatching { session.fetchInventoryFolder(destFolderId) }.onFailure { err ->
                            if (err is kotlinx.coroutines.CancellationException) throw err
                        }
                        val newItems = session.inventory.value.items[destFolderId].orEmpty().count { it.id !in existingItemIds }
                        if (newItems > 0 || deliveredCounter.get() > 0) {
                            verified = true
                            break
                        }
                    }
                    if (verified) {
                        unpackProgress.value = UnpackProgressState.Working(boxName, "Returning box to Inventory…")
                        val _ = runCatching { session.takeObject(targetObj.localId) }
                        unpackProgress.value = UnpackProgressState.Done(
                            boxName,
                            "Copied $copied item${if (copied == 1) "" else "s"} into \"$boxName\" and returned the box to Inventory.",
                        )
                        playUiSound(UiSoundEffect.INVENTORY_UNPACKED, respectDoNotDisturb = false)
                    } else {
                        val hasNoCopyContents = resolvedContents.any { (it.ownerMask and InventoryItem.PERM_COPY) == 0L }
                        unpackProgress.value = UnpackProgressState.Unconfirmed(
                            itemName = boxName,
                            reason = "Copied items have not appeared in \"$boxName\" yet, so the box stayed in-world.",
                            boxLocalId = targetObj.localId,
                            hasNoCopyContents = hasNoCopyContents,
                        )
                    }
                } finally {
                    deliveryWatcher.cancel()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                unpackProgress.value = UnpackProgressState.Error(
                    boxName,
                    e.message ?: "Unpacking failed.",
                )
            }
        }
    }

    /**
     * Non-destructive in-world unpack helper for already-rezzed boxes (`WorldActionSheet` and
     * `BuildStudioSheet`). Copies all contents into a newly created matching Inventory folder and
     * leaves the rezzed box completely intact in-world.
     */
    fun unpackRezzedObject(
        obj: SimObject,
        displayName: String? = null,
        alsoWear: Boolean = false,
    ) {
        if (session.state.value != ConnectionState.CONNECTED) {
            unpackProgress.value = UnpackProgressState.Error(displayName ?: "Object", "Not connected to a region.")
            return
        }
        scope.launch {
            val objId = obj.fullId
            val boxName = displayName?.takeIf { it.isNotBlank() }
                ?: objId?.let { session.objectProperties.value[it]?.name }?.takeIf { it.isNotBlank() }
                ?: "Unpacked Object"
            try {
                unpackProgress.value = UnpackProgressState.Working(boxName, "Reading contents inside \"$boxName\"…")
                var resolvedContents: List<TaskInventoryItem>? = objId?.let { id ->
                    (session.taskInventoryStates.value[id] as? TaskInventoryLoadState.Loaded)?.items
                        ?: session.taskInventories.value[id]?.takeIf { it.isNotEmpty() }
                }
                if (resolvedContents == null) {
                    session.requestTaskInventory(obj.localId)
                    var loadFailure: String? = null
                    for (attempt in 0 until 20) {
                        delay(350L)
                        if (objId != null) {
                            when (val st = session.taskInventoryStates.value[objId]) {
                                is TaskInventoryLoadState.Loaded -> {
                                    resolvedContents = st.items
                                    break
                                }

                                is TaskInventoryLoadState.Failed -> {
                                    loadFailure = st.reason
                                    break
                                }

                                TaskInventoryLoadState.Loading, null -> {
                                    val fetched = session.taskInventories.value[objId]
                                    if (!fetched.isNullOrEmpty()) {
                                        resolvedContents = fetched
                                        break
                                    }
                                }
                            }
                        }
                    }
                    if (loadFailure != null) {
                        unpackProgress.value = UnpackProgressState.Error(boxName, loadFailure)
                        return@launch
                    }
                }
                val contents = resolvedContents
                if (contents == null) {
                    unpackProgress.value = UnpackProgressState.Error(
                        boxName,
                        "Timed out reading contents of \"$boxName\".",
                    )
                    return@launch
                }
                if (contents.isEmpty()) {
                    unpackProgress.value = UnpackProgressState.Error(
                        boxName,
                        "No copyable items were found inside \"$boxName\" (it may use a touch-to-unpack script — try touching it in-world).",
                    )
                    return@launch
                }

                unpackProgress.value = UnpackProgressState.Working(
                    boxName,
                    "Copying ${contents.size} item${if (contents.size == 1) "" else "s"} to Inventory…",
                )
                val parentId = session.receivedItemsOrObjectsFolderId()
                val destFolderId = try {
                    session.createInventoryFolderAsync(parentId, boxName)
                } catch (err: kotlinx.coroutines.CancellationException) {
                    throw err
                } catch (_: Exception) {
                    unpackProgress.value = UnpackProgressState.Error(
                        boxName,
                        app.getString(R.string.world_build_studio_copy_folder_create_failed, boxName),
                    )
                    return@launch
                }
                for (entry in contents) {
                    session.copyTaskInventoryToFolder(obj.localId, destFolderId, entry.itemId)
                    delay(60L)
                }
                var folderFetchFailed = false
                for (attempt in 0 until 4) {
                    delay(400L)
                    try {
                        session.fetchInventoryFolder(destFolderId)
                        folderFetchFailed = false
                    } catch (err: kotlinx.coroutines.CancellationException) {
                        throw err
                    } catch (_: Exception) {
                        folderFetchFailed = true
                    }
                    if (session.inventory.value.items[destFolderId].orEmpty().isNotEmpty()) break
                }
                if (folderFetchFailed && session.inventory.value.items[destFolderId].orEmpty().isEmpty()) {
                    unpackProgress.value = UnpackProgressState.Error(
                        boxName,
                        app.getString(R.string.world_build_studio_copy_folder_refresh_failed, boxName),
                    )
                    return@launch
                }
                if (alsoWear) {
                    val worn = try {
                        session.wearFolderOutfitItems(destFolderId)
                    } catch (err: kotlinx.coroutines.CancellationException) {
                        throw err
                    } catch (_: Exception) {
                        unpackProgress.value = UnpackProgressState.Error(
                            boxName,
                            app.getString(R.string.world_build_studio_copy_wear_failed, boxName),
                        )
                        return@launch
                    }
                    unpackProgress.value = UnpackProgressState.Done(
                        boxName,
                        if (worn > 0) {
                            "Copied to \"$boxName\" and wearing $worn item${if (worn == 1) "" else "s"}."
                        } else {
                            "Copied ${contents.size} item${if (contents.size == 1) "" else "s"} into \"$boxName\"."
                        },
                    )
                } else {
                    unpackProgress.value = UnpackProgressState.Done(
                        boxName,
                        "Copied ${contents.size} item${if (contents.size == 1) "" else "s"} into \"$boxName\".",
                    )
                }
                playUiSound(UiSoundEffect.INVENTORY_UNPACKED, respectDoNotDisturb = false)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                unpackProgress.value = UnpackProgressState.Error(
                    boxName,
                    e.message ?: "Could not copy object contents.",
                )
            }
        }
    }

    /** Copy a single item from an in-world object's task inventory into the resident's Inventory. */
    suspend fun copyTaskItemToInventory(obj: SimObject, item: TaskInventoryItem) {
        check(session.state.value == ConnectionState.CONNECTED) {
            "Not connected to simulator"
        }
        val destFolderId = session.defaultFolderForAssetType(item.assetType)
        session.copyTaskInventoryToFolder(obj.localId, destFolderId, item.itemId)
        delay(350L)
        session.fetchInventoryFolder(destFolderId)
    }

    /**
     * Record an accepted inventory offer in the shopping-tools banner.
     * Delivery into inventory is not confirmed by the accept itself, so the
     * summary says exactly that instead of claiming the item arrived.
     */
    fun recordInventoryDelivery(
        itemName: String,
        source: String,
        itemCount: Int = 1,
        confirmed: Boolean = true,
    ) {
        val name = itemName.ifBlank { "Inventory item" }
        val from = source.ifBlank { "unknown sender" }
        unpackProgress.value = UnpackProgressState.Done(
            name,
            if (confirmed) {
                "Delivered from $from ($itemCount item(s))."
            } else {
                "Accepted from $from ($itemCount item(s)); delivery not yet confirmed — check your inventory."
            },
        )
        playUiSound(UiSoundEffect.INVENTORY_UNPACKED, respectDoNotDisturb = false)
        val status = if (confirmed) "confirmed" else "pending"
        bugReporter.recordBreadcrumb(
            "inventory",
            "Delivery ($status): $itemCount x $name from $from",
        )
    }
}

/**
 * Propagates [appInForeground] changes from [ViewerHost] into [ViewerSession.setForeground].
 * Extracted as an internal top-level helper so pure-JVM tests can verify the exact wiring.
 */
internal fun bindForegroundLifecycle(
    scope: CoroutineScope,
    appInForeground: StateFlow<Boolean>,
    session: ViewerSession,
): kotlinx.coroutines.Job = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
    appInForeground.collect { inForeground ->
        session.setForeground(inForeground)
    }
}

/**
 * Reconciles [ViewerService] on foreground return when the session is [ConnectionState.CONNECTING],
 * [ConnectionState.RECONNECTING], or [ConnectionState.CONNECTED]. If [ViewerService] is not yet
 * running, invokes [onStartService] before [onSync] so backgrounded sessions recover foreground
 * service protection immediately on foreground return.
 * Extracted as an internal top-level helper so pure-JVM tests can verify the exact gating.
 */
internal fun reconcileForegroundServiceOnForegroundReturn(
    connectionState: ConnectionState,
    serviceRunning: Boolean = ViewerService.isRunning,
    onStartService: ((statusText: String) -> Unit)? = null,
    onSync: (statusText: String) -> Unit,
): Boolean {
    val statusText = when (connectionState) {
        ConnectionState.CONNECTING -> "Connecting…"
        ConnectionState.RECONNECTING -> "Reconnecting…"
        ConnectionState.CONNECTED -> "Connected"
        ConnectionState.DISCONNECTED, ConnectionState.LOGGING_OUT -> return false
    }
    if (!serviceRunning) {
        onStartService?.invoke(statusText)
    }
    onSync(statusText)
    return true
}

/**
 * Transitions [drawerOpen] from `true` to `false` and invokes [onClosed] only on that transition,
 * ensuring repeated close calls when the drawer is already closed do not mark newly arrived alerts read.
 */
internal fun closeNotificationDrawerIfOpen(
    drawerOpen: MutableStateFlow<Boolean>,
    onClosed: () -> Unit,
): Boolean {
    if (!drawerOpen.compareAndSet(expect = true, update = false)) return false
    onClosed()
    return true
}

/**
 * Pure-Kotlin deep-link routing helper used by [ViewerHost.handleNotificationDeepLink], extracted
 * so JVM unit tests can verify exact target routing for Private IMs, Group Chat, Group Notices,
 * Local Chat, and World Alerts.
 */
internal fun applyNotificationDeepLink(
    deepLink: NotificationDeepLink,
    knownName: (UUID) -> String?,
    knownGroupName: (UUID) -> String?,
    openPrivateIm: (targetId: UUID, label: String) -> Unit,
    openGroupChat: (groupId: UUID, label: String, showNotices: Boolean) -> Unit,
    openLocalChat: () -> Unit,
    openChatTab: (tabMode: Int) -> Unit,
    openWorldAlerts: () -> Unit,
    knownConferenceName: (UUID) -> String? = { null },
    openConferenceChat: (sessionId: UUID, label: String) -> Unit = { _, _ -> openChatTab(1) },
) {
    when (deepLink.destination) {
        NotificationDestination.PRIVATE_IM -> {
            val targetId = deepLink.targetId
            if (targetId != null) {
                val label = deepLink.displayName?.takeIf { it.isNotBlank() }
                    ?: knownName(targetId)
                    ?: "Resident"
                openPrivateIm(targetId, label)
            } else {
                openChatTab(1)
            }
        }

        NotificationDestination.CONFERENCE_CHAT -> {
            val confId = deepLink.targetId
            if (confId != null) {
                val label = deepLink.displayName?.takeIf { it.isNotBlank() }
                    ?: knownConferenceName(confId)
                    ?: "Conference"
                openConferenceChat(confId, label)
            } else {
                openChatTab(1)
            }
        }

        NotificationDestination.GROUP_CHAT -> {
            val groupId = deepLink.targetId
            if (groupId != null) {
                val label = deepLink.displayName?.takeIf { it.isNotBlank() }
                    ?: knownGroupName(groupId)
                    ?: "Group"
                openGroupChat(groupId, label, deepLink.showNotices)
            } else {
                openChatTab(2)
            }
        }

        NotificationDestination.LOCAL_CHAT -> {
            openLocalChat()
        }

        NotificationDestination.WORLD_ALERTS -> {
            openWorldAlerts()
        }
    }
}

/**
 * Determines whether retained credentials are sufficient for background auto-reconnect,
 * including hosted on-device [Grid.LOCAL] sessions authenticated via an active local secret.
 */
internal fun canAutoReconnectCredentials(
    grid: Grid?,
    name: String,
    secret: String,
    hasLocalSecret: Boolean,
): Boolean {
    if (grid == null || name.isBlank()) return false
    return secret.isNotEmpty() || (grid.key == Grid.LOCAL.key && hasLocalSecret)
}

/**
 * Waits up to [timeoutMs] for an in-flight auto-reconnect login attempt to reach
 * [ConnectionState.CONNECTED], require MFA, fail cleanly, or time out.
 *
 * If the attempt times out (or user intent is revoked before connection completes), invokes
 * [onTimeoutCleanup] to cancel the stalled login job, abort the session connection, and reset
 * `loginUi` to [LoginUi.Idle] so the next retry starts cleanly from [ConnectionState.DISCONNECTED].
 */
internal suspend fun awaitReconnectAttempt(
    isUserWantingConnected: () -> Boolean,
    connectionState: () -> ConnectionState,
    loginUiState: () -> LoginUi,
    onNeedsMfa: () -> Unit,
    onTimeoutCleanup: suspend () -> Unit,
    timeoutMs: Long = 45_000L,
    pollIntervalMs: Long = 500L,
): ReconnectAttemptResult {
    var waitedMs = 0L
    while (waitedMs < timeoutMs && isUserWantingConnected()) {
        if (connectionState() == ConnectionState.CONNECTED) {
            return ReconnectAttemptResult.CONNECTED
        }
        val ui = loginUiState()
        if (ui is LoginUi.NeedsMfa) {
            onNeedsMfa()
            return ReconnectAttemptResult.ABORT
        }
        if (ui is LoginUi.Failed && connectionState() == ConnectionState.DISCONNECTED) {
            return ReconnectAttemptResult.RETRY
        }
        delay(pollIntervalMs)
        waitedMs += pollIntervalMs
    }
    if (connectionState() == ConnectionState.CONNECTED) {
        return ReconnectAttemptResult.CONNECTED
    }
    onTimeoutCleanup()
    return ReconnectAttemptResult.RETRY
}

internal enum class IncomingCallAlertMode {
    NONE,
    FOREGROUND_RINGTONE,
    BACKGROUND_NOTIFICATION,
}

/** Returns true only when an incoming voice call is ringing and Do Not Disturb is off. */
internal fun shouldShowIncomingVoiceCallNotification(
    incoming: app.linkpoint.core.voice.IncomingVoiceCall?,
    doNotDisturb: Boolean,
): Boolean = incoming != null && !doNotDisturb

/** Returns true when a missed voice call may post an Android notification (DND off). */
internal fun shouldPostMissedVoiceCallNotification(doNotDisturb: Boolean): Boolean = !doNotDisturb

/** Returns true only when [requestedCallId] is non-blank and matches the pending incoming [pendingCallId]. */
internal fun matchesIncomingCallForAccept(
    requestedCallId: String?,
    pendingCallId: String?,
): Boolean {
    val normalizedRequested = requestedCallId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val normalizedPending = pendingCallId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return normalizedRequested == normalizedPending
}

/**
 * Resolves how an incoming WebRTC voice call should alert the user based on in-app Do Not Disturb,
 * the Incoming Voice Calls preference, foreground/background state, and foreground Silence state.
 */
internal fun resolveIncomingCallAlertMode(
    incoming: app.linkpoint.core.voice.IncomingVoiceCall?,
    doNotDisturb: Boolean,
    notifyIncomingVoiceCalls: Boolean,
    appInForeground: Boolean,
    silencedCallId: String?,
): IncomingCallAlertMode {
    if (!shouldShowIncomingVoiceCallNotification(incoming, doNotDisturb) || !notifyIncomingVoiceCalls) {
        return IncomingCallAlertMode.NONE
    }
    if (silencedCallId != null && silencedCallId == incoming?.callId) return IncomingCallAlertMode.NONE
    return if (appInForeground) {
        IncomingCallAlertMode.FOREGROUND_RINGTONE
    } else {
        IncomingCallAlertMode.BACKGROUND_NOTIFICATION
    }
}

internal fun upsertSavedLookPreset(
    existing: List<SavedLookPreset>,
    name: String,
    settings: CinematicLookSettings,
    idFactory: () -> String = { UUID.randomUUID().toString().take(8) },
): List<SavedLookPreset>? {
    val clean = name.trim().take(SavedLookPreset.MAX_NAME_LENGTH)
    if (clean.isEmpty()) return null
    val newPreset = SavedLookPreset(
        id = idFactory(),
        name = clean,
        settings = settings.sanitized(),
    ).sanitized()
    return (existing.filterNot { it.name.equals(clean, ignoreCase = true) } + newPreset)
        .takeLast(SavedLookPreset.MAX_SAVED_LOOK_PRESETS)
}

internal fun removeSavedLookPreset(
    existing: List<SavedLookPreset>,
    id: String,
): List<SavedLookPreset> = existing.filterNot { it.id == id }

/**
 * Returns whether a [ViewerNotice.Error] emitted by [ViewerSession] should be filed as a
 * non-fatal auto-bug report. Expected server-side rejections (such as an offline landmark
 * destination returning `TeleportFailed: no_host`) and transient handover circuit noise are
 * recorded as breadcrumbs instead of creating spurious GitHub auto-reports.
 */
internal fun shouldReportSessionErrorNotice(
    state: ConnectionState,
    notice: ViewerNotice.Error,
): Boolean {
    val isHandoverCircuitNoise = state == ConnectionState.RECONNECTING &&
        notice.text == "The simulator did not answer the circuit request"
    return !isHandoverCircuitNoise && !notice.expectedUserError
}

/**
 * Power-aware ticker for client-side AO stand cycling.
 * Suspends with zero wakeups while [BackgroundPowerProfile.aoStandCycleEnabled] is `false`,
 * and resumes firing [onTick] every [intervalMs] once foreground resumes.
 */
internal suspend fun runAoStandCycleLoop(
    powerProfile: StateFlow<BackgroundPowerProfile>,
    intervalMs: Long = 1_000L,
    onTick: () -> Unit,
) {
    while (currentCoroutineContext().isActive) {
        if (!powerProfile.value.aoStandCycleEnabled) {
            val _ = powerProfile.first { it.aoStandCycleEnabled }
        }
        val pausedDuringWait = withTimeoutOrNull(intervalMs) {
            powerProfile.first { !it.aoStandCycleEnabled }
        } != null
        if (pausedDuringWait) continue
        onTick()
    }
}
