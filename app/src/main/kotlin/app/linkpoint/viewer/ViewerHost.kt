package app.linkpoint.viewer

import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.content.Intent
import android.media.AudioDeviceInfo
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import androidx.compose.ui.graphics.ImageBitmap
import app.linkpoint.core.BackgroundPowerProfile
import app.linkpoint.core.ChatSessionScope
import app.linkpoint.core.DeviceHardwareProfile
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.OutboundChatFlushReport
import app.linkpoint.core.OutboundChatQueue
import app.linkpoint.core.OutboundChatTarget
import app.linkpoint.core.QueuedChatMessage
import app.linkpoint.core.QueuedChatStatus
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
import app.linkpoint.core.cache.ExternalStorageContributor
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.cache.PurgeResult
import app.linkpoint.core.chat.SupportedTranslationLanguages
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
import app.linkpoint.core.isWeakOrSoftwareGpuRenderer
import app.linkpoint.core.login.DestinationKind
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.GridInfoClient
import app.linkpoint.core.login.GridLiveInfo
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginFailure
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.LoginRetryClassifier
import app.linkpoint.core.mcp.AutomationContextSnapshot
import app.linkpoint.core.mcp.AutomationRule
import app.linkpoint.core.mcp.AutomationRuleEngine
import app.linkpoint.core.mcp.BuiltInRoutines
import app.linkpoint.core.mcp.DefaultAutomationRules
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
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.LoadUrlValidationResult
import app.linkpoint.core.model.LoadUrlValidator
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.model.TaskInventoryItem
import app.linkpoint.core.model.TaskInventoryLoadState
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.model.TeleportHistoryFilter
import app.linkpoint.core.model.TeleportPhase
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.AutoReconnectController
import app.linkpoint.core.net.AutoReconnectState
import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.ErrorRecoveryManager
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.NetworkMonitor
import app.linkpoint.core.net.ReconnectAttemptResult
import app.linkpoint.core.scene.AnimFetcher
import app.linkpoint.core.scene.AssetBlacklistEntry
import app.linkpoint.core.scene.AssetBlacklistSnapshot
import app.linkpoint.core.scene.AssetBlacklistStore
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.scene.AssetStreamingTier
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.AvatarPoseState
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.core.scene.AvatarRenderOverride
import app.linkpoint.core.scene.BeaconCategory
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraFocusTarget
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
import app.linkpoint.core.tools.AoLocomotionState
import app.linkpoint.core.tools.AoProfile
import app.linkpoint.core.tools.AoRuntimeState
import app.linkpoint.core.tools.AoSet
import app.linkpoint.core.tools.AoSlot
import app.linkpoint.core.tools.ClientAoController
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.ContactSetState
import app.linkpoint.core.tools.ContactSets
import app.linkpoint.core.tools.LovenseApiResult
import app.linkpoint.core.tools.LovenseConfig
import app.linkpoint.core.tools.LovenseStatusSnapshot
import app.linkpoint.core.tools.PresenceConfig
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.tools.ResolvedContactSetInfo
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
import app.linkpoint.viewer.audio.HeadTrackingHub
import app.linkpoint.viewer.audio.HeadTrackingStatus
import app.linkpoint.viewer.audio.InventorySoundPreviewController
import app.linkpoint.viewer.audio.LocalUiSounds
import app.linkpoint.viewer.audio.NotificationTonePreviewController
import app.linkpoint.viewer.audio.ParcelAudioPlayer
import app.linkpoint.viewer.audio.SoundController
import app.linkpoint.viewer.audio.SystemAudioPolicyGate
import app.linkpoint.viewer.audio.UiSoundCooldownBucket
import app.linkpoint.viewer.audio.UiSoundEffect
import app.linkpoint.viewer.audio.UiSoundPolicy
import app.linkpoint.viewer.chat.ChatTranslationController
import app.linkpoint.viewer.chat.MlKitChatTranslationEngine
import app.linkpoint.viewer.chat.SharedPreferencesTranslationModelLruStore
import app.linkpoint.viewer.chat.TranslationModelGovernance
import app.linkpoint.viewer.data.AvatarOverrideCodec
import app.linkpoint.viewer.data.CachedFavoriteLandmark
import app.linkpoint.viewer.data.CachedOutfitMetadata
import app.linkpoint.viewer.data.CameraBookmarkCodec
import app.linkpoint.viewer.data.ChatHistoryHydrator
import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.data.ChatLogWindow
import app.linkpoint.viewer.data.DoubleTapLandAction
import app.linkpoint.viewer.data.GridWebViewStorageManager
import app.linkpoint.viewer.data.GroupChatSilenceState
import app.linkpoint.viewer.data.GroupSilenceDuration
import app.linkpoint.viewer.data.GroupSilenceRule
import app.linkpoint.viewer.data.HudOverlayLayoutSettings
import app.linkpoint.viewer.data.HudOverlayPaddingPreset
import app.linkpoint.viewer.data.JoystickHorizontalMode
import app.linkpoint.viewer.data.LindenLedgerStore
import app.linkpoint.viewer.data.LindenSpendGuardrailConfig
import app.linkpoint.viewer.data.MovementControlStyle
import app.linkpoint.viewer.data.OutfitLookbookStore
import app.linkpoint.viewer.data.PersistedGroupSilence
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
import app.linkpoint.viewer.locale.AppLocaleController
import app.linkpoint.viewer.media.ActiveExoPlayerRegistry
import app.linkpoint.viewer.media.MediaPlayerFactory
import app.linkpoint.viewer.net.AndroidConnectivityObserver
import app.linkpoint.viewer.net.CellularDataSaverMode
import app.linkpoint.viewer.net.CellularDataSaverPolicy
import app.linkpoint.viewer.net.CellularDataSaverPreset
import app.linkpoint.viewer.net.MeteredSessionTrafficTracker
import app.linkpoint.viewer.net.NetworkHandoverCoordinator
import app.linkpoint.viewer.net.OkHttpViewerHttp
import app.linkpoint.viewer.security.BiometricGatePolicy
import app.linkpoint.viewer.theme.CustomTheme
import app.linkpoint.viewer.theme.CustomThemeCodec
import app.linkpoint.viewer.theme.DeviceHardwareTier
import app.linkpoint.viewer.theme.LayoutPack
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.ThemeValidationResult
import app.linkpoint.viewer.theme.UiEffectsPolicy
import app.linkpoint.viewer.theme.UiEffectsState
import app.linkpoint.viewer.tiles.requestQuickSettingsTilesRefresh
import app.linkpoint.viewer.ui.AppearanceDraftController
import app.linkpoint.viewer.ui.InventoryActionLogic
import app.linkpoint.viewer.ui.PaymentTarget
import app.linkpoint.viewer.ui.PlacesTab
import app.linkpoint.viewer.ui.components.AndroidWorldHapticBackend
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.WorldHapticEngine
import app.linkpoint.viewer.ui.components.WorldHapticSessionBridge
import app.linkpoint.viewer.ui.components.WorldHapticSettings
import app.linkpoint.viewer.update.UpdateController
import app.linkpoint.viewer.update.UpdateNotifications
import app.linkpoint.viewer.voice.AndroidWebRtcVoiceEngine
import app.linkpoint.viewer.voice.IncomingCallRingtoneController
import app.linkpoint.viewer.voice.VoiceAudioRoutingState
import app.linkpoint.viewer.voice.VoiceCallNotifications
import app.linkpoint.viewer.voice.VoiceLiveCaptionController
import app.linkpoint.viewer.world.ActiveRenderEngineRegistry
import app.linkpoint.viewer.world.AntiAliasingMode
import app.linkpoint.viewer.world.CapturedSnapshot
import app.linkpoint.viewer.world.DeviceCapabilityProbe
import app.linkpoint.viewer.world.DevicePowerDisplayMonitor
import app.linkpoint.viewer.world.FilamentGraphicsApi
import app.linkpoint.viewer.world.FrameRateCap
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.GraphicsQualitySnapshot
import app.linkpoint.viewer.world.MobileMaterialCompiler
import app.linkpoint.viewer.world.PlanetRenderSettings
import app.linkpoint.viewer.world.RenderBackendProbe
import app.linkpoint.viewer.world.RenderBackendStatus
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.RenderMemoryTrimmable
import app.linkpoint.viewer.world.SavedGraphicsPreset
import app.linkpoint.viewer.world.SavedGraphicsPresetCodec
import app.linkpoint.viewer.world.SnapshotCapture
import app.linkpoint.viewer.world.SsaoQuality
import app.linkpoint.viewer.world.VSyncMode
import app.linkpoint.viewer.world.ViewportVideoRecorder
import app.linkpoint.viewer.world.WorldRenderEngine
import app.linkpoint.viewer.world.WorldStats
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import java.util.Locale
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
internal const val LOCAL_GRID_BACKGROUND_START_MESSAGE =
    "Local Region cannot start while Linkpoint is in the background. Return to the app to resume."

/**
 * Returns true when a [ViewerNotice.Error] represents expected in-progress transient recovery
 * (such as capability restoration probing or a UDP circuit timeout during mobile rebind) that
 * should be recorded as a breadcrumb rather than filing a `NON_FATAL_ERROR` auto-bug-report.
 */
internal fun shouldSuppressSessionErrorBugReport(
    notice: ViewerNotice.Error,
    connectionState: ConnectionState,
): Boolean = notice.transientRecovery ||
    (
        connectionState == ConnectionState.RECONNECTING &&
            notice.text == "The simulator did not answer the circuit request"
        )

internal suspend fun ensureLocalGridReady(
    statusFlow: StateFlow<LocalGridStatus> = LocalGridRuntime.status,
    timeoutMs: Long = LOCAL_GRID_START_TIMEOUT_MS,
    canStartInForeground: Boolean = true,
    startLocalGrid: () -> Unit,
): LocalGridStatus {
    val current = statusFlow.value
    if (current is LocalGridStatus.Hosting) return current
    if (current is LocalGridStatus.Stopped || current is LocalGridStatus.Failed) {
        if (!canStartInForeground) {
            return LocalGridStatus.Failed(LOCAL_GRID_BACKGROUND_START_MESSAGE)
        }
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

internal fun hasRetainedLiveChat(
    chat: List<ChatEntry>,
    groupChat: Map<java.util.UUID, List<GroupChatEntry>>,
    conferenceChat: Map<java.util.UUID, List<ConferenceChatEntry>>,
): Boolean = chat.any { !it.isHistorical } ||
    groupChat.values.any { entries -> entries.any { !it.isHistorical } } ||
    conferenceChat.values.any { it.isNotEmpty() }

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
         * on shell-hosted or split-cockpit-hosted sub-view navigation. Self-managed 3D overlays
         * (`WORLD`, `BUILD`) are excluded.
         */
        val LIVE_SHELL_SCREENS: Set<String> = linkedSetOf(
            SCREEN_CHAT,
            SCREEN_PEOPLE,
            SCREEN_RADAR,
            SCREEN_PROFILE,
            SCREEN_GROUPS,
            SCREEN_NOTICES,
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
            SCREEN_CACHE,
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
                SubViewEntry(id = "library", label = "Library", shortLabel = "LIB", code = "05"),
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
                SubViewEntry(id = "media", label = "Media", shortLabel = "MEDIA", code = "02"),
                SubViewEntry(id = "permissions", label = "Permissions", shortLabel = "PERM", code = "03"),
                SubViewEntry(id = "objects", label = "Objects", shortLabel = "OBJ", code = "04"),
                SubViewEntry(id = "access", label = "Access", shortLabel = "ACC", code = "05"),
                SubViewEntry(id = "terraform", label = "Terraform", shortLabel = "LAND", code = "06"),
                SubViewEntry(id = "estate", label = "Estate", shortLabel = "EST", code = "07"),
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
                SubViewEntry(id = "features", label = "Features", shortLabel = "FTR", code = "07"),
            ),
        )

        private fun defaultSelections(
            definitions: Map<String, List<SubViewEntry>>,
        ): Map<String, String> = definitions.mapNotNull { (screen, entries) ->
            entries.firstOrNull()?.let { screen to it.id }
        }.toMap()
    }
}

/** Hoisted Phototools / Quick-Prefs EEP sky preset and sun orientation state. */
data class PhototoolsSkyState(
    val activePreset: String = "Region",
    val sunAzimuthDeg: Float = 45f,
    val sunElevationDeg: Float = 55f,
    val activeAssetId: UUID? = null,
)

/** Session-scoped clipboard for Build Studio transform copy/paste across prim selections. */
data class BuildTransformClipboard(
    val position: Vec3? = null,
    val size: Vec3? = null,
    val rotationDegrees: Vec3? = null,
)

/**
 * Application-scoped owner of the live session, so a rotation or a backgrounded activity does not
 * drop the connection. A foreground service keeps the process alive while logged in.
 */
class ViewerHost(
    internal val app: Application,
    val prefs: Prefs = Prefs(app),
    val bugReporter: AutoBugReporter = AutoBugReporter(app, prefs),
    private val httpOverride: Http? = null,
    initialEndpointPolicy: EndpointPolicy = EndpointPolicy.PUBLIC_ONLY,
    scopeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    companion object {
        /** Default background teardown grace period aligned with `AgentPause` background throttling (~10s). */
        const val DEFAULT_BACKGROUND_WORLD_TEARDOWN_GRACE_MS: Long = 10_000L
    }

    private val auroraWeatherController by lazy { ViewerHostAuroraWeatherController(this) }
    private val avatarPoserController by lazy { ViewerHostAvatarPoserController(this) }
    private val mcpController by lazy { ViewerHostMcpController(this) }
    private val settingsBackupController by lazy { ViewerHostSettingsBackupController(this) }
    val scope = CoroutineScope(SupervisorJob() + scopeDispatcher + bugReporter.coroutineExceptionHandler)
    internal val _deviceHardwareProfile = MutableStateFlow(
        (app as? LinkpointApp)?.deviceHardwareProfile ?: DeviceCapabilityProbe.probeHardwareProfile(app),
    )

    /** Startup hardware profile (updated asynchronously with cached `GL_RENDERER` off the main thread). */
    val deviceHardwareProfile: StateFlow<DeviceHardwareProfile> = _deviceHardwareProfile.asStateFlow()

    internal val _deviceTier = MutableStateFlow(prefs.deviceTierDefaults.tier)

    /** Canonical runtime hardware tier observed by Graphics Settings and renderer policies. */
    val deviceTierState: StateFlow<DeviceTier> = _deviceTier.asStateFlow()

    val deviceTier: DeviceTier
        get() = _deviceTier.value
    val recommendedGraphicsPreset: GraphicsPreset
        get() = GraphicsPreset.byKey(DeviceTierDefaults.forTier(_deviceTier.value).recommendedGraphicsPresetKey)

    @Volatile
    internal var renderBackendProbeJob: kotlinx.coroutines.Job? = null
        private set
    val networkMonitor = BasicNetworkMonitor()
    private val connectivityObserver = AndroidConnectivityObserver(app, networkMonitor)
    val errorRecoveryManager = ErrorRecoveryManager(networkMonitor, scope)

    /** Reactive metered-network state populated by [AndroidConnectivityObserver]. */
    val isMeteredNetwork: StateFlow<Boolean> = networkMonitor.isMetered

    /** User-selected Cellular Data Saver activation policy (`OFF`, `AUTO_ON_METERED`, `ALWAYS_ON`). */
    val cellularDataSaverMode = MutableStateFlow(CellularDataSaverMode.byKey(prefs.cellularDataSaverModeKey))

    /** User-selected Cellular Data Saver texture cap preset (`BALANCED` = 512 px, `STRICT` = 256 px). */
    val cellularDataSaverPreset = MutableStateFlow(CellularDataSaverPreset.byKey(prefs.cellularDataSaverPresetKey))

    /** Optional per-session metered MB budget warning threshold (`0` disables budget warnings). */
    val cellularDataBudgetMb = MutableStateFlow(prefs.cellularDataBudgetMb)

    private val _cellularDataSaverActive = MutableStateFlow(
        CellularDataSaverPolicy.isActive(
            mode = cellularDataSaverMode.value,
            isMeteredNetwork = networkMonitor.isMetered.value,
        ),
    )

    /** True while Cellular Data Saver throttling is actively engaged (either auto-metered or always-on). */
    val cellularDataSaverActive: StateFlow<Boolean> = _cellularDataSaverActive.asStateFlow()

    internal val meteredTrafficTracker = MeteredSessionTrafficTracker()

    /** Cumulative bytes transferred by this app UID while on a metered network during this session. */
    val meteredSessionBytes: StateFlow<Long> = meteredTrafficTracker.meteredSessionBytes

    private val _cellularBudgetWarningActive = MutableStateFlow(false)

    /** True when [meteredSessionBytes] meets or exceeds the configured [cellularDataBudgetMb] limit. */
    val cellularBudgetWarningActive: StateFlow<Boolean> = _cellularBudgetWarningActive.asStateFlow()

    /** Session-scoped, in-memory FIFO outbox for text chat and IMs composed while reconnecting. */
    val outboundChatQueue = OutboundChatQueue()

    private val updatesDelegate = lazy {
        UpdateController(
            app = app,
            prefs = prefs,
            scope = scope,
            appInForeground = appInForeground,
            doNotDisturb = session.doNotDisturb,
            notifyAppUpdates = notifyAppUpdates,
        )
    }

    /** GitHub-release self-updater: launch popup + the Settings manual check. */
    val updates: UpdateController by updatesDelegate
    private val activeEndpointPolicy = java.util.concurrent.atomic.AtomicReference(initialEndpointPolicy)
    private val endpointPolicy = EndpointPolicy.dynamic { activeEndpointPolicy.get() }
    private val http: Http = httpOverride ?: OkHttpViewerHttp(endpointPolicy = endpointPolicy)

    internal fun endpointPolicyForGrid(grid: Grid): EndpointPolicy = if (grid.key == Grid.LOCAL.key || (grid.isCustom && EndpointPolicy.isExplicitLocalUrl(grid.loginUrl))) {
        EndpointPolicy.ALLOW_LOCAL
    } else {
        EndpointPolicy.PUBLIC_ONLY
    }
    val hasExternalCacheDir: Boolean get() = app.externalCacheDir != null
    private fun resolveCacheRootPath(external: Boolean): File {
        val base = if (external) (app.externalCacheDir ?: app.cacheDir) else app.cacheDir
        return File(base, "linkpoint_cache")
    }
    private fun resolveCacheRoot(external: Boolean): File = resolveCacheRootPath(external).apply { mkdirs() }

    private val initialGrid: Grid = Grid.byKey(prefs.gridKey, prefs.loadCustomGrids())
    private val initialGridCacheKey: String = GridCacheKey.fromGrid(initialGrid).also {
        prefs.activeGridCacheKey = it
    }

    private var streamingCacheRef: StreamingCacheController? = null
    private var soundControllerRef: SoundController? = null
    private var parcelAudioRef: ParcelAudioPlayer? = null
    private var backgroundCacheRef: BackgroundAssetCacheEngine? = null
    private var webViewStorageRef: GridWebViewStorageManager? = null
    private var chatTranslationControllerRef: ChatTranslationController? = null

    private fun queryFreeDiskBytesFor(dir: File): Long {
        var target: File? = dir
        while (target != null && !target.exists()) target = target.parentFile
        val resolved = target ?: app.cacheDir
        val androidReported = runCatching {
            val sm = app.getSystemService(android.os.storage.StorageManager::class.java)
            if (sm != null) {
                sm.getAllocatableBytes(sm.getUuidForPath(resolved))
            } else {
                StatFs(resolved.absolutePath).availableBytes
            }
        }.getOrElse {
            runCatching { StatFs(resolved.absolutePath).availableBytes }.getOrDefault(0L)
        }
        return if (androidReported > 0L) androidReported else resolved.usableSpace.coerceAtLeast(0L)
    }

    private val effectiveInitialExternal: Boolean = prefs.cacheLocationExternal && hasExternalCacheDir

    val caches: AssetCacheManager = AssetCacheManager(
        initialRootDir = resolveCacheRoot(effectiveInitialExternal),
        initialTotalLimitBytes = prefs.cacheTotalLimitMb.toLong() * AssetCacheManager.BYTES_PER_MIB,
        initialPolicy = DiskSpacePolicy(
            minFreeDiskBytes = prefs.cacheMinFreeDiskMb.toLong() * AssetCacheManager.BYTES_PER_MIB,
            autoPurgeEnabled = prefs.cacheAutoPurgeEnabled,
        ),
        externalBytesProvider = { bucket ->
            when (bucket) {
                CacheBucket.STREAMING -> streamingCacheRef?.streamingBytesUsed() ?: 0L
                CacheBucket.DOWNLOADS -> streamingCacheRef?.downloadsExtraBytesUsed() ?: 0L
                CacheBucket.SOUNDS -> soundControllerRef?.stagedBytesUsed() ?: 0L
                else -> 0L
            }
        },
        externalClearer = { bucket ->
            when (bucket) {
                CacheBucket.STREAMING -> streamingCacheRef?.clearStreamingCache()
                CacheBucket.DOWNLOADS -> streamingCacheRef?.clearDownloadsExtraCache()
                CacheBucket.SOUNDS -> soundControllerRef?.clearStagedSounds()
                else -> Unit
            }
        },
        externalReclaimer = { bucket, bytesToFree ->
            if (bytesToFree <= 0L) {
                PurgeResult()
            } else {
                when (bucket) {
                    CacheBucket.DOWNLOADS -> streamingCacheRef?.reclaimDownloadsExtraBytes(bytesToFree) ?: PurgeResult()
                    CacheBucket.SOUNDS -> soundControllerRef?.reclaimStagedBytes(bytesToFree) ?: PurgeResult()
                    CacheBucket.STREAMING -> streamingCacheRef?.reclaimStreamingBytes(bytesToFree) ?: PurgeResult()
                    else -> PurgeResult()
                }
            }
        },
        freeSpaceProvider = ::queryFreeDiskBytesFor,
        initialGridKey = initialGridCacheKey,
        initialBucketEnabled = CacheBucket.entries.associateWith { prefs.isCacheBucketEnabled(it) },
        eagerScan = false,
        externalStorageContributors = listOf(
            ExternalStorageContributor(
                id = AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES,
                purgePriority = 0,
                bytesUsedProvider = { webViewStorageRef?.cachedSharedStorageBytes() ?: 0L },
                perGridBytesProvider = { webViewStorageRef?.cachedPerGridStorageBytes() ?: emptyMap() },
                reclaimer = { bytesToFree ->
                    webViewStorageRef?.reclaimInactiveProfiles(bytesToFree) ?: PurgeResult()
                },
            ),
            ExternalStorageContributor(
                id = AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS,
                purgePriority = 1,
                bytesUsedProvider = { chatTranslationControllerRef?.cachedStorageBytes() ?: 0L },
                reclaimer = { bytesToFree ->
                    chatTranslationControllerRef?.reclaimUnusedLanguagePacksBlocking(bytesToFree) ?: PurgeResult()
                },
            ),
        ),
        onStreamingDirDeleted = { dir -> streamingCacheRef?.deleteStreamingDirectory(dir) },
        initialExternalLocation = effectiveInitialExternal,
    )

    /** Active per-grid cache namespace key (`<cacheRoot>/grids/<key>`). */
    val activeGridCacheKey = MutableStateFlow(caches.activeGridKey())

    /** Display label of the grid whose cache namespace is currently active. */
    val activeGridDisplayLabel = MutableStateFlow(initialGrid.label)

    /** Centralized startup and live-VRAM memory budget profile scaled to JVM heap, device RAM, and VRAM budget. */
    @Volatile
    var memoryBudgetProfile: MemoryBudgetProfile = MemoryBudgetProfile.forAndroidContext(
        context = app,
        vramBudgetMb = prefs.vramBudgetMb,
    )
        private set

    internal val activeExoPlayerRegistry = ActiveExoPlayerRegistry()

    /** Centralized tier-aware Media3 ExoPlayer factory with bounded buffers and trim hooks. */
    val mediaPlayerFactory: MediaPlayerFactory = MediaPlayerFactory(
        deviceTierProvider = { deviceTier },
        memoryBudgetProvider = { memoryBudgetProfile },
        registry = activeExoPlayerRegistry,
    )

    /** Serializes per-grid cache switches, clears, reconfigurations, custom-grid deletions, and world-entry cache transitions. */
    private val gridCacheMutex = Mutex()

    /** Per-grid AndroidX WebKit profile manager isolating WebView cookies, DOM storage, and HTTP cache. */
    val webViewStorage: GridWebViewStorageManager = GridWebViewStorageManager(
        initialGridKey = initialGridCacheKey,
        maxProfiles = prefs.deviceTierDefaults.maxWebViewProfiles,
        context = app,
    ).also { webViewStorageRef = it }

    val streamingCache: StreamingCacheController = StreamingCacheController(
        context = app,
        initialRootDir = caches.rootDirectory(),
        initialStreamingLimitBytes = caches.bucketLimitBytes(CacheBucket.STREAMING),
        initialDownloadsLimitBytes = caches.bucketLimitBytes(CacheBucket.DOWNLOADS),
        initialStreamingEnabled = prefs.isCacheBucketEnabled(CacheBucket.STREAMING),
        initialDownloadsEnabled = prefs.isCacheBucketEnabled(CacheBucket.DOWNLOADS),
        initialMemoryCacheBytes = memoryBudgetProfile.coilMemoryCacheBytes,
        isMediaSessionActive = { parcelAudioRef?.state?.value?.isAnyStreamActive == true },
        isDiskPressureActive = caches::isDiskPressureActive,
        onExternalBytesWritten = { bytes -> backgroundCacheRef?.recordExternalBytesWritten(bytes) },
    ).also { streamingCacheRef = it }

    /** Cached HTTP GET client for general asset/tile/download traffic. */
    val cachingHttp: Http = CachingHttp(http, caches.downloads)
    val cacheOverview = MutableStateFlow(caches.initialOverview())
    internal val cacheOperationCoordinator = CacheOperationCoordinator(scope = scope)
    val cacheOperationState: StateFlow<CacheOperationState> = cacheOperationCoordinator.state
    val cacheTotalLimitMb = MutableStateFlow(prefs.cacheTotalLimitMb)
    val cacheAutoPurgeEnabled = MutableStateFlow(prefs.cacheAutoPurgeEnabled)
    val cacheMinFreeDiskMb = MutableStateFlow(prefs.cacheMinFreeDiskMb)

    /** Background write-behind, disk-space auto-purge, glTF caching & avatar prefetch engine. */
    val backgroundCache = BackgroundAssetCacheEngine(
        cacheManager = caches,
        scope = scope,
        maxPendingWriteBytes = memoryBudgetProfile.backgroundPendingWriteBytes,
        onOverviewChanged = { overview -> cacheOverview.value = overview },
        sweepMutex = gridCacheMutex,
    ).also { backgroundCacheRef = it }
    val backgroundCacheTelemetry = backgroundCache.telemetry
    val savedPasswordCount = MutableStateFlow(0)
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
    private val groupChatSilenceLock = Any()
    private val _groupChatSilence = MutableStateFlow(
        GroupChatSilenceState(persisted = prefs.loadGroupChatMuteRules()),
    )

    /** Single reactive source of truth for per-group chat mute and timed snooze rules. */
    val groupChatSilence: StateFlow<GroupChatSilenceState> = _groupChatSilence.asStateFlow()

    /** Evaluates whether [groupId] is silenced at [nowMs], lazily pruning expired timed snoozes. */
    fun isGroupMuted(
        groupId: UUID,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = groupSilenceRule(groupId, nowMs) != null

    /** Returns the active [GroupSilenceRule] for [groupId] at [nowMs], lazily pruning expired timed snoozes. */
    fun groupSilenceRule(
        groupId: UUID,
        nowMs: Long = System.currentTimeMillis(),
    ): GroupSilenceRule? {
        val snapshot = _groupChatSilence.value
        if (!snapshot.hasExpiredPersisted(nowMs)) {
            return snapshot.activeRuleFor(groupId, nowMs)
        }
        val pruned = synchronized(groupChatSilenceLock) {
            val current = _groupChatSilence.value
            if (!current.hasExpiredPersisted(nowMs)) {
                current
            } else {
                val next = current.pruneExpired(nowMs)
                prefs.saveGroupChatMuteRules(next.persisted, nowMs = nowMs)
                _groupChatSilence.value = next
                next
            }
        }
        return pruned.activeRuleFor(groupId, nowMs)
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
        isGroupMuted = { isGroupMuted(it) },
        endpointPolicy = endpointPolicy,
        initialDisplayNameFormat = prefs.displayNameFormat,
        deviceTier = deviceTier,
        maxChatEntries = prefs.deviceTierDefaults.maxChatEntries,
        maxGroupChatPerSession = prefs.deviceTierDefaults.maxGroupChatEntriesPerSession,
        maxRetainedGroupChatSessions = prefs.deviceTierDefaults.maxRetainedGroupChatSessions,
        maxRetainedConferenceChatSessions = prefs.deviceTierDefaults.maxRetainedConferenceChatSessions,
        maxTotalGroupAndConferenceChatEntries = prefs.deviceTierDefaults.maxTotalGroupAndConferenceChatEntries,
    )

    private val _mapTileCacheTrimSignal = MutableStateFlow(0L)

    /** Monotonic signal incremented on `trimMemory` and cache clears so active [MapScreen] instances clear their tile bitmap cache. */
    internal val mapTileCacheTrimSignal: StateFlow<Long> = _mapTileCacheTrimSignal.asStateFlow()

    private val terrainTilePipeline = TerrainTileBitmapPipeline(
        regionFlow = session.region,
        terrainVersionFlow = session.terrainVersion,
        heightmap = session.heightmap,
        scope = scope,
    )

    /** Shared background-rasterized 128x128 procedural terrain tile bitmap for minimap, world map, and radar. */
    val terrainTileBitmap: StateFlow<ImageBitmap?> = terrainTilePipeline.terrainTileBitmap

    /** Shared appearance draft state hoisted across AppearanceEditorTab and BodyShapeStudioSheet. */
    internal val appearanceDraft = AppearanceDraftController(
        setSessionEditingDirty = session::setAppearanceEditingDirty,
        setSessionDirtySlots = session::setDirtyAppearanceSlots,
        getSessionDirtySlots = { session.dirtyAppearanceSlots.value },
        avatarAppearanceProvider = session.scene::avatarAppearance,
    )

    /** Controls the top-level slide-over Notification Center drawer across all shells and Zen mode. */
    val notificationDrawerOpen = MutableStateFlow(false)

    /** Controls the unified Places modal drawer (Favorites, Landmarks, History, Destinations). */
    val placesDrawerOpen = MutableStateFlow(false)

    /** Active tab requested when opening [PlacesDrawer]. */
    val placesDrawerTab = MutableStateFlow(PlacesTab.FAVORITES)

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

    fun openPlacesDrawer(initialTab: PlacesTab = PlacesTab.FAVORITES) {
        placesDrawerTab.value = initialTab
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
    val textureMemoryTier: TextureMemoryTier
        get() = TextureMemoryTier.fromDeviceTier(deviceTier)
    val assetStreamingTier: AssetStreamingTier
        get() = AssetStreamingTier.fromDeviceTier(deviceTier)
    val textures = TextureFetcher.forMemoryTier(
        tier = textureMemoryTier,
        http = http,
        scope = scope,
        capability = { session.capabilities.value["GetTexture"] },
        maxDimension = prefs.maxTextureDimension,
        diskCache = caches.textures,
        maxDecodedCacheBytes = minOf(
            memoryBudgetProfile.textureDecodedCacheBytes,
            textureMemoryTier.maxDecodedCacheBytes,
        ),
        maxMipCacheBytes = minOf(
            memoryBudgetProfile.textureMipCacheBytes,
            textureMemoryTier.maxMipCacheBytes,
        ),
        generateCpuMipChain = false,
        maxStagedRawBytes = memoryBudgetProfile.textureStagedRawBytes,
    )
    val sculpts = SculptFetcher.forStreamingTier(
        tier = assetStreamingTier,
        http = http,
        scope = scope,
        capability = { session.capabilities.value["GetTexture"] },
        diskCache = caches.meshesAssets,
        maxCachedBytes = memoryBudgetProfile.sculptCacheBytes,
    )
    val meshes = MeshFetcher.forStreamingTier(
        tier = assetStreamingTier,
        http = http,
        scope = scope,
        capability = { session.capabilities.value.let { it["GetMesh2"] ?: it["GetMesh"] } },
        diskCache = caches.meshesAssets,
        maxRawCacheBytes = memoryBudgetProfile.meshRawCacheBytes,
        maxDecodedEntries = memoryBudgetProfile.meshDecodedCacheEntries,
        maxDecodedCacheBytes = memoryBudgetProfile.meshDecodedCacheBytes,
    )

    /** PBR glTF 2.0 material assets (design §6, step 3b): cached in dedicated glTF disk bucket. */
    val materials = MaterialFetcher.forStreamingTier(
        tier = assetStreamingTier,
        http = http,
        scope = scope,
        capability = { session.capabilities.value["ViewerAsset"] },
        diskCache = caches.gltfAssets,
        maxCachedBytes = memoryBudgetProfile.materialCacheBytes,
    )

    /** Legacy Blinn-Phong material alpha modes & cutoffs fetched from the RenderMaterials capability. */
    val legacyMaterials = LegacyMaterialFetcher.forStreamingTier(
        tier = assetStreamingTier,
        http = http,
        scope = scope,
        capability = { session.capabilities.value["RenderMaterials"] },
        maxEntries = memoryBudgetProfile.legacyMaterialCacheEntries,
    )

    /** Avatar & Animesh `.anim` keyframe animations fetched via ViewerAsset. */
    val animations = AnimFetcher.forStreamingTier(
        tier = assetStreamingTier,
        http = http,
        scope = scope,
        capability = { session.capabilities.value["ViewerAsset"] },
        diskCache = caches.meshesAssets,
        maxCachedBytes = memoryBudgetProfile.animCacheBytes,
    )

    /** Sound assets come from the region's ViewerAsset capability, backed by persistent disk cache. */
    val sounds = SoundFetcher.forStreamingTier(
        tier = assetStreamingTier,
        http = http,
        scope = scope,
        capability = { session.capabilities.value["ViewerAsset"] },
        maxCacheBytes = memoryBudgetProfile.soundRawCacheBytes,
        diskCache = caches.sounds,
    )

    /** Persist and apply WebRTC voice audio processing settings (AEC, AGC, 5-level NS). */
    fun updateVoiceProcessingSettings(settings: VoiceProcessingSettings) {
        prefs.saveVoiceProcessingSettings(settings)
        session.updateVoiceProcessingSettings(settings)
    }

    /** Shared Android OS audio policy gate (audio mode, ringer mode, DND, sound effects). */
    val systemAudioPolicyGate = SystemAudioPolicyGate(app)

    /** Centralized Android audio focus arbitration across voice, ringtone, previews, UI chimes, and parcel media. */
    val audioFocusCoordinator = AppAudioFocusCoordinator(app)

    /** Shared Android 13+ head-tracking hub feeding both 3D binaural SFX and WebRTC spatial voice. */
    val headTrackingHub = HeadTrackingHub(app)

    /** Live status of the shared Android 13+ head-tracking hub. */
    val headTrackingStatus: StateFlow<HeadTrackingStatus>
        get() = headTrackingHub.status

    /** Native Android WebRTC voice engine wired into `session.voice.engine`. */
    val voiceEngine = AndroidWebRtcVoiceEngine(
        context = app,
        audioFocusCoordinator = audioFocusCoordinator,
        onAudioModeChanged = { systemAudioPolicyGate.warmUpAsync() },
        defaultHandheldSpeaker = prefs.voiceHandheldSpeakerDefault,
    )

    /** Opt-in API 33+ on-device live captions and transcript controller for incoming WebRTC voice. */
    val voiceLiveCaptions = VoiceLiveCaptionController(
        context = app,
        voiceEngine = voiceEngine,
        resolveSpeakerName = { session.knownName(it) },
        localAgentIdProvider = { session.selfId },
        initialEnabled = prefs.voiceLiveCaptionsEnabled,
    )

    /** Live available and active voice communication audio routes. */
    val voiceAudioRoutingState: StateFlow<VoiceAudioRoutingState>
        get() = voiceEngine.audioRoutingState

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
        maxPcmCacheBytes = memoryBudgetProfile.soundPcmCacheBytes,
        headTrackingHub = headTrackingHub,
        voiceAudioRoutingState = voiceEngine.audioRoutingState,
    ).also { soundControllerRef = it }

    /** The parcel's music stream and audio-only media (Jetpack Media3). */
    val parcelAudio = ParcelAudioPlayer(
        context = app,
        session = session,
        prefs = prefs,
        scope = scope,
        settings = audioSettings,
        cacheController = streamingCache,
        audioFocusCoordinator = audioFocusCoordinator,
        dataSaverActive = cellularDataSaverActive,
        mediaPlayerFactory = mediaPlayerFactory,
    ).also { parcelAudioRef = it }

    /** Local procedural UI & viewer feedback sounds (IM, chat, teleport, shutter). */
    val uiSounds = LocalUiSounds(
        context = app,
        scope = scope,
        settings = audioSettings,
        cacheDir = File(app.cacheDir, "ui_sounds"),
        isAppInForeground = { appInForeground.value },
        isVoiceActive = ::isVoiceOrRingingActive,
        policyGate = systemAudioPolicyGate,
        audioFocusCoordinator = audioFocusCoordinator,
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
        cooldownBucket: UiSoundCooldownBucket = UiSoundCooldownBucket.defaultFor(effect),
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
                cooldownBucket = cooldownBucket,
            )
        ) {
            val played = if (channel != null) {
                uiSounds.play(effect, channel = channel)
            } else {
                uiSounds.play(effect)
            }
            if (played) {
                uiSoundPolicy.recordPlayed(cooldownBucket)
            }
        }
    }

    /** Local MCP Server governance, approval queue, audit trail, and Kill Switch. */
    val mcpPolicy = McpPolicyController(approvalTimeoutMs = prefs.mcpApprovalTimeoutMs).apply {
        applyPersistedPermissions(prefs.loadMcpToolPermissions())
    }

    /** Centralized unified Privacy Shield state (manual toggle + automatic recording protection). */
    private val privacyShieldController = PrivacyShieldController(
        initialManualEnabled = prefs.privacyShieldManualEnabled,
        persistManualEnabled = { enabled -> prefs.privacyShieldManualEnabled = enabled },
        onStateChanged = { requestQuickSettingsTilesRefresh(app) },
    )

    val privacyShieldState: StateFlow<PrivacyShieldState> = privacyShieldController.state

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
        playSound = { effect, senderId, respectDoNotDisturb, channel, cooldownBucket ->
            playUiSound(
                effect = effect,
                senderId = senderId,
                respectDoNotDisturb = respectDoNotDisturb,
                channel = channel?.toNotificationChannel(),
                cooldownBucket = cooldownBucket,
            )
        },
        radarPresenceEvents = session.radarPresenceEvents,
        shouldPlayRadarPresenceSound = { event ->
            radarAlertSound.value && !RadarAlertFormatter.shouldSuppress(
                event = event,
                mutedIds = session.mutedIds.value,
                chatRangeEnabled = radarAlertChatRange.value,
                drawDistanceEnabled = radarAlertDrawDistance.value,
                regionEnabled = radarAlertRegion.value,
            )
        },
        keywordMatcherProvider = ::currentKeywordMatcher,
        scriptTeleportRequests = session.scriptTeleportRequests,
        isGroupMuted = { isGroupMuted(it) },
        mcpPendingApprovals = mcpPolicy.pendingApprovals,
        isMcpApprovalsEnabled = { notifyMcpApprovals.value },
        isPrivacyShieldActive = { privacyShieldState.value.isActive },
        experiencePermissions = session.experiencePermissions,
    )

    /** Coordinates live simulator alert toasts, modal alert dialogs, and queued `LoadURL` modals. */
    val notificationPresentation = NotificationPresentationCoordinator(
        scope = scope,
        isDoNotDisturb = { session.doNotDisturb.value },
        onPlayAlertSound = { record -> foregroundAlertRouter.onNotificationPresented(record) },
        onMarkNotificationRead = { session.markNotificationRead(it) },
        isPrivacyShieldActive = { privacyShieldState.value.isActive },
        redactToast = { record ->
            val localized = LocalizedContextProvider.wrap(app)
            PrivacyShieldPolicy.redactNotificationToast(
                record = record,
                redactedTitle = localized.getString(R.string.privacy_shield_redacted_notification_title),
                redactedBody = localized.getString(R.string.privacy_shield_redacted_notification_body),
            )
        },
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

    /** True when an unexpected disconnect notice is active and live session chat remains in memory. */
    val hasRetainedDisconnectChat: kotlinx.coroutines.flow.StateFlow<Boolean> =
        kotlinx.coroutines.flow.combine(
            lastDisconnectNotice,
            session.chat,
            session.groupChat,
            session.conferenceChat,
        ) { notice, chat, groupChat, conferenceChat ->
            notice != null && hasRetainedLiveChat(chat, groupChat, conferenceChat)
        }.stateIn(scope, SharingStarted.Eagerly, false)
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
        autoReconnectController.cancel()
        retainedGrid = null
        outboundChatQueue.clear()
        clearSessionNotifications()
        prefs.gridKey = grid.key
        refreshActiveGrid()
        worldSession.value = LocalWorldSession(
            params = PlanetParams(seed = grid.worldSeed, name = grid.label.substringBefore(" (")),
            displayName = displayName.trim().ifEmpty { "Traveller" },
        )
        scope.launch {
            switchActiveGridCache(grid, updateLindenSession = false)
        }
    }

    fun leaveWorld() {
        worldSession.value?.leave()
        worldSession.value = null
    }
    val savedAccounts = MutableStateFlow(prefs.loadSavedAccounts())
    val contacts = MutableStateFlow(prefs.loadContacts())
    val lastSyncedMaturityRating = MutableStateFlow(prefs.loadLastSyncedMaturityRating())
    val movementControlStyle = MutableStateFlow(prefs.movementControlStyle)
    val joystickHorizontalMode = MutableStateFlow(prefs.joystickHorizontalMode)
    val thumbstickPlacement = MutableStateFlow(prefs.thumbstickPlacement)
    val doubleTapLandAction = MutableStateFlow(prefs.doubleTapLandAction)
    val hudOverlayLayoutSettings = MutableStateFlow(prefs.hudOverlayLayoutSettings)
    val chatLogsEnabled = MutableStateFlow(prefs.chatLogsEnabled)
    val chatTranslationTargetLanguage = MutableStateFlow(prefs.chatTranslationTargetLanguage)
    val chatTranslationLocalAuto = MutableStateFlow(prefs.chatTranslationLocalAuto)
    val chatTranslationAutoThreadIds = MutableStateFlow(prefs.chatTranslationAutoThreadIds)
    val chatTranslationWifiOnly = MutableStateFlow(prefs.chatTranslationWifiOnly)
    private val translationModelGovernance = TranslationModelGovernance(
        targetLanguageProvider = { chatTranslationTargetLanguage.value },
        maxModelsProvider = { prefs.deviceTierDefaults.maxTranslationModels },
        freeDiskBytesProvider = { queryFreeDiskBytesFor(app.filesDir) },
        minFreeDiskBytesProvider = {
            maxOf(
                caches.diskSpacePolicy().minFreeDiskBytes,
                prefs.deviceTierDefaults.minFreeDiskForModelDownloadMb.toLong() * AssetCacheManager.BYTES_PER_MIB,
            )
        },
        lruStore = SharedPreferencesTranslationModelLruStore.fromContext(app),
        modelDirectoriesProvider = { TranslationModelGovernance.defaultModelDirectories(app) },
    )
    val chatTranslationController = ChatTranslationController(
        engine = MlKitChatTranslationEngine(governance = translationModelGovernance),
        scope = scope,
        targetLanguageProvider = { chatTranslationTargetLanguage.value },
        wifiOnlyProvider = { chatTranslationWifiOnly.value },
        isMeteredNetworkProvider = { networkMonitor.isMetered.value },
        governance = translationModelGovernance,
    ).also { chatTranslationControllerRef = it }
    val chatLogStore = ChatLogStore(
        rootDir = File(app.filesDir, "chat_logs"),
        maxLogBytes = prefs.deviceTierDefaults.chatLogMaxBytes,
    )
    val lindenLedgerStore = LindenLedgerStore(
        rootDir = File(app.filesDir, "linden_ledger"),
    )
    val lindenLedger = LindenLedgerController(
        store = lindenLedgerStore,
        prefs = prefs,
        scope = scope,
    )
    val outfitLookbookStore = OutfitLookbookStore(
        rootDir = File(app.filesDir, "outfit_lookbook"),
        prefs = prefs,
    )
    val pinnedOutfitIds = MutableStateFlow<Set<UUID>>(emptySet())
    val contactSetState = MutableStateFlow(prefs.loadContactSets(activeAccountKey()))
    private var batchTeleportJob: Job? = null
    val outfitThumbnailRevision = MutableStateFlow(0L)
    private var chatHydrationJob: kotlinx.coroutines.Job? = null
    private val aoController = ClientAoController()
    val aoProfile = MutableStateFlow(AoProfile())
    val aoRuntime = MutableStateFlow(AoRuntimeState())
    private val boxUnpackCoordinator = BoxUnpackCoordinator(
        scope = scope,
        gateway = object : BoxUnpackGateway {
            override fun isConnected(): Boolean = session.state.value == ConnectionState.CONNECTED
            override fun selfId(): UUID? = session.selfId
            override fun sceneSnapshot(): List<SimObject> = session.scene.snapshot()
            override fun objectProperties(): Map<UUID, ObjectPropertiesInfo> = session.objectProperties.value
            override fun taskInventoryStates(): Map<UUID, TaskInventoryLoadState> = session.taskInventoryStates.value
            override fun taskInventories(): Map<UUID, List<TaskInventoryItem>> = session.taskInventories.value
            override val inventoryDeliveries get() = session.inventoryDeliveries
            override fun folderItemIds(folderId: UUID): Set<UUID> = session.inventory.value.items[folderId].orEmpty().mapTo(HashSet()) { it.id }
            override fun resolveInventoryItem(item: InventoryItem): InventoryItem = session.inventory.value.resolveItem(item)
            override fun isWritableUnpackParent(item: InventoryItem): Boolean = isWritableUnpackParentFolder(session.inventory.value, item)
            override fun receivedItemsOrObjectsFolderId(): UUID = resolvePersonalUnpackFallbackFolderId(
                session.inventory.value,
                session.receivedItemsOrObjectsFolderId(),
            )
            override fun rezInventoryItem(item: InventoryItem): Vec3 = session.rezInventoryItem(item)
            override fun inspectObject(localId: Long) = session.inspectObject(localId)
            override fun requestTaskInventory(localId: Long) = session.requestTaskInventory(localId)
            override suspend fun createInventoryFolderAsync(parentId: UUID, name: String): UUID = session.createInventoryFolderAsync(parentId, name)
            override fun copyTaskInventoryToFolder(localId: Long, folderId: UUID, itemId: UUID) = session.copyTaskInventoryToFolder(localId, folderId, itemId)
            override suspend fun fetchInventoryFolder(folderId: UUID, force: Boolean) = session.fetchInventoryFolder(folderId, force = force)
            override fun takeObject(localId: Long) = session.takeObject(localId)
            override fun wearFolderOutfitItems(folderId: UUID): Int = session.wearFolderOutfitItems(folderId)
        },
        messages = BoxUnpackMessages(
            folderCreateFailed = { boxName ->
                app.getString(R.string.world_build_studio_copy_folder_create_failed, boxName)
            },
            folderRefreshFailed = { boxName ->
                app.getString(R.string.world_build_studio_copy_folder_refresh_failed, boxName)
            },
            wearFailed = { boxName ->
                app.getString(R.string.world_build_studio_copy_wear_failed, boxName)
            },
        ),
        onUnpackSucceeded = {
            playUiSound(UiSoundEffect.INVENTORY_UNPACKED, respectDoNotDisturb = false)
        },
    )
    val unpackProgress: StateFlow<UnpackProgressState> = boxUnpackCoordinator.unpackProgress
    val palette: MutableStateFlow<String> = MutableStateFlow(Palettes.byKey(prefs.paletteKey).key)
    val customTheme: MutableStateFlow<CustomTheme?> = MutableStateFlow(
        CustomThemeCodec.parsePersistedOrNull(prefs.customThemeJson),
    )
    val layout: MutableStateFlow<String> = MutableStateFlow(LayoutPacks.byKey(prefs.layoutKey).key)
    val appLanguageTag: MutableStateFlow<String> = MutableStateFlow(
        AppLocaleController.readInitialTag(app, prefs),
    )

    /** Layout pack switcher backed by persisted per-pack panel/slot overrides in [Prefs]. */
    val layoutPackSwitcher: LpLayoutPackSwitcher = LpLayoutPackSwitcher
    internal val layoutPackController = LayoutPackStateController(
        initialPackKey = layout.value,
        initialPaletteKey = palette.value,
        loadOverrides = { prefs.layoutPackOverrides },
        saveOverrides = { prefs.layoutPackOverrides = it },
        switcher = layoutPackSwitcher,
    )

    /** Active structural [LayoutPack] synchronized with [layout] and [layoutPackSwitcher]. */
    internal val _activeLayoutPack = MutableStateFlow(LayoutPacks.byKey(layout.value))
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

    /** Maximum decoded texture dimension in pixels ({128, 256, 512, 1024}, capped by memory tier). */
    val maxTextureDimension = MutableStateFlow(textures.maxDimension)

    /** Max Avatar Complexity (ARC) before JellyDoll silhouette fallback (default 120,000). */
    val maxAvatarComplexity = MutableStateFlow(prefs.maxAvatarComplexity)

    /** Per-avatar JellyDoll / Always-Render overrides (persisted in [Prefs], LRU-bounded to 500). */
    val avatarOverrides = MutableStateFlow<Map<UUID, AvatarRenderOverride>>(prefs.loadAvatarOverrides())

    /**
     * Client-side Asset Blacklist store tracking session-only temporary derenders and
     * per-account/grid persisted permanent blacklist entries.
     */
    val assetBlacklistStore = AssetBlacklistStore(
        initialPermanent = prefs.loadAssetBlacklist(activeAccountKey(), legacyActiveAccountKey()),
    )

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

    internal val _frameRateCap = MutableStateFlow(FrameRateCap.byKey(prefs.frameRateCapKey))

    /** Decoupled user frame-rate cap (Auto, 24, 30, 45, 60 FPS). */
    val frameRateCap: StateFlow<FrameRateCap> = _frameRateCap.asStateFlow()

    /** Build a snapshot of current graphics, power, V-Sync, and backend preferences for Linkpoint Worlds. */
    fun currentPlanetRenderSettings(): PlanetRenderSettings = PlanetRenderSettings(
        drawDistanceMeters = drawDistanceMeters.value,
        maxDrawnObjects = maxDrawnObjects.value,
        lodFactor = lodFactor.value,
        dynamicResolutionEnabled = dynamicResolutionEnabled.value,
        antiAliasingMode = antiAliasingMode.value,
        batterySaverEnabled = batterySaverEnabled.value,
        vsyncMode = vsyncMode.value,
        frameRateCap = frameRateCap.value,
        renderEngineBackend = renderEngineBackend.value,
        filamentGraphicsApi = filamentGraphicsApi.value,
    )

    /** Predictive frustum mipmap preloading toggle (preloads low-res mipmaps before viewport entry). */
    val predictiveTexturePreloading = MutableStateFlow(prefs.predictiveTexturePreloading)

    /** Keep the 3D World scene warm in background when swapping to Chat/IM/Map/More tabs. */
    val keepWorldSceneInBackground = MutableStateFlow(prefs.keepWorldSceneInBackground)

    private val _worldTabActive = MutableStateFlow(false)

    /** True while the user is actively viewing the 3D World tab (including Split Cockpit). */
    val worldTabActive: StateFlow<Boolean> = _worldTabActive.asStateFlow()

    fun setWorldTabActive(active: Boolean) {
        _worldTabActive.value = active
    }

    private val _releaseParkedWorldSignal = MutableStateFlow(0L)

    /** Monotonic signal incremented when aggressive memory pressure should unmount a parked World viewport. */
    val releaseParkedWorldSignal: StateFlow<Long> = _releaseParkedWorldSignal.asStateFlow()

    /**
     * Configurable grace period before unmounting the 3D viewport and running constrained aggressive trim
     * after the app enters the background. Defaults to 10s, aligned with `AgentPause` background throttling.
     */
    internal var backgroundWorldTeardownGraceMs: Long = DEFAULT_BACKGROUND_WORLD_TEARDOWN_GRACE_MS

    private val backgroundWorldTeardownLock = Any()
    private var backgroundWorldTeardownJob: Job? = null

    private val _backgroundWorldTeardownActive = MutableStateFlow(false)

    /**
     * True once the app has remained in the background past [backgroundWorldTeardownGraceMs] with
     * [keepWorldSceneInBackground] disabled, signaling `Root` to unmount `worldViewport`.
     */
    val backgroundWorldTeardownActive: StateFlow<Boolean> = _backgroundWorldTeardownActive.asStateFlow()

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
    val notifyRadarAlerts = MutableStateFlow(prefs.notifyRadarAlerts)
    val notifyMcpApprovals = MutableStateFlow(prefs.notifyMcpApprovals)
    val radarAlertChatRange = MutableStateFlow(prefs.radarAlertChatRange)
    val radarAlertDrawDistance = MutableStateFlow(prefs.radarAlertDrawDistance)
    val radarAlertRegion = MutableStateFlow(prefs.radarAlertRegion)
    val radarAlertLocalChat = MutableStateFlow(prefs.radarAlertLocalChat)
    val radarAlertToast = MutableStateFlow(prefs.radarAlertToast)
    val radarAlertSound = MutableStateFlow(prefs.radarAlertSound)
    val notifyIncomingVoiceCalls = MutableStateFlow(prefs.notifyIncomingVoiceCalls)
    val notifyMissedVoiceCalls = MutableStateFlow(prefs.notifyMissedVoiceCalls)
    val notifyAppUpdates = MutableStateFlow(prefs.notifyAppUpdates)
    val notifyChatBubbles = MutableStateFlow(prefs.notifyChatBubbles)
    val keywordAlertConfig = MutableStateFlow(prefs.loadKeywordAlertConfig())

    @Volatile
    private var cachedKeywordMatcherKey: Pair<KeywordAlertConfig, String?>? = null

    @Volatile
    private var cachedKeywordMatcher: KeywordAlertMatcher? = null

    /** Returns a cached, precompiled [KeywordAlertMatcher] for the active config and avatar name. */
    fun currentKeywordMatcher(): KeywordAlertMatcher {
        val cfg = keywordAlertConfig.value
        val avatarName = session.selfName
        val key = cfg to avatarName
        val existing = cachedKeywordMatcher
        if (existing != null && cachedKeywordMatcherKey == key) {
            return existing
        }
        val compiled = KeywordAlertMatcher.compile(cfg, avatarName)
        cachedKeywordMatcherKey = key
        cachedKeywordMatcher = compiled
        return compiled
    }

    /** Optional auto-send after voice dictation completes in WorldChatBar (default off). */
    val autoSendDictatedChat = MutableStateFlow(prefs.autoSendDictatedChat)

    /** Firestorm-compatible bare chat bar command line toggle (default on). */
    val chatBarCommandLineEnabled = MutableStateFlow(prefs.chatBarCommandLineEnabled)

    val incomingVoiceCallRingtoneUri = MutableStateFlow(
        normalizeNotificationToneUri(
            toneUri = prefs.incomingVoiceCallRingtoneUri,
            systemDefaultUri = runCatching {
                android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_RINGTONE)?.toString()
            }.getOrNull(),
        ),
    )

    val incomingVoiceCallChannelRevision = MutableStateFlow(prefs.incomingVoiceCallChannelRevision)

    val missedVoiceCallToneUri = MutableStateFlow(
        normalizeNotificationToneUri(prefs.missedVoiceCallToneUri),
    )

    val missedVoiceCallChannelRevision = MutableStateFlow(prefs.missedVoiceCallChannelRevision)

    val appUpdatesToneUri = MutableStateFlow(
        normalizeNotificationToneUri(prefs.appUpdatesToneUri),
    )

    val appUpdatesChannelRevision = MutableStateFlow(prefs.appUpdatesChannelRevision)

    /** Loops the user's configured ringtone for foreground incoming voice calls while ducking parcel media. */
    val incomingCallRingtone = IncomingCallRingtoneController(
        context = app,
        audioFocusCoordinator = audioFocusCoordinator,
        policyGate = systemAudioPolicyGate,
        ringtoneUriProvider = { incomingVoiceCallRingtoneUri.value },
    )

    /** True while the foreground incoming-call ringtone is actively playing. */
    val isIncomingCallRinging: StateFlow<Boolean> = incomingCallRingtone.isRinging

    /** True when WebRTC voice is connecting/connected or an incoming call ringtone/focus is active. */
    internal fun isVoiceOrRingingActive(): Boolean {
        val vs = session.voice.state.value
        return vs == VoiceSessionState.CONNECTING ||
            vs == VoiceSessionState.CONNECTED ||
            incomingCallRingtone.isRinging.value ||
            audioFocusCoordinator.isRingtoneFocusActive
    }

    /** Host-owned notification tone preview controller enforcing OS policy, voice/ringing suppression, and audio focus. */
    val notificationTonePreview = NotificationTonePreviewController(
        context = app,
        scope = scope,
        policyGate = systemAudioPolicyGate,
        audioFocusCoordinator = audioFocusCoordinator,
        isAppInForeground = { appInForeground.value },
        isVoiceOrRingingActive = ::isVoiceOrRingingActive,
    )

    /** Previews the configured notification tone for [channel] under OS policy and focus arbitration. */
    fun previewNotificationTone(channel: BackgroundNotificationChannel): Boolean = notificationTonePreview.preview(notificationToneUris.value[channel])

    /** Previews the configured incoming voice call ringtone under OS policy and focus arbitration. */
    fun previewIncomingVoiceCallRingtone(): Boolean = notificationTonePreview.preview(
        uriString = incomingVoiceCallRingtoneUri.value,
        ringtoneType = android.media.RingtoneManager.TYPE_RINGTONE,
    )

    /** Previews the configured missed voice call notification tone under OS policy and focus arbitration. */
    fun previewMissedVoiceCallTone(): Boolean = notificationTonePreview.preview(missedVoiceCallToneUri.value)

    /** Previews the configured app updates notification tone under OS policy and focus arbitration. */
    fun previewAppUpdatesTone(): Boolean = notificationTonePreview.preview(appUpdatesToneUri.value)

    /** Stops any active notification tone preview and releases its transient focus lease. */
    fun stopNotificationTonePreview() = notificationTonePreview.stop()

    /** Host-owned local inventory sound preview controller enforcing OS policy, voice/ringing suppression, and audio focus. */
    val inventorySoundPreview = InventorySoundPreviewController(
        sounds = sounds,
        stagedDirProvider = { soundController.currentCacheDirectory() },
        scope = scope,
        settings = audioSettings,
        policyGate = systemAudioPolicyGate,
        audioFocusCoordinator = audioFocusCoordinator,
        isAppInForeground = { appInForeground.value },
        isVoiceOrRingingActive = ::isVoiceOrRingingActive,
    )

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
    private val parcelAudioLocaleRefresh = MutableStateFlow(0)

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

    fun hasRequestedMicrophonePermission(): Boolean = prefs.microphonePermissionRequested

    fun markMicrophonePermissionRequested() {
        prefs.microphonePermissionRequested = true
    }

    /** Hold a Wi-Fi lock while connected (`keep_wifi_on`, default on). */
    val keepWifiOn = MutableStateFlow(prefs.keepWifiOn)

    /** Manages scoped Wi-Fi and bounded-timeout partial wake locks for session resilience. */
    val powerAndWifiLocks: PowerAndWifiLockManager = PowerAndWifiLockManager.create(app)

    /** Shared host-managed monitor for display refresh rate, OS Battery Saver, and thermal throttling. */
    val displayPowerMonitor: DevicePowerDisplayMonitor = DevicePowerDisplayMonitor(app).apply {
        updateAppBatterySaver(prefs.batterySaverEnabled)
    }

    /** Counted UI Activity tracker decoupling session persistence from Activity lifecycles. */
    val lifecycleTracker: SessionLifecycleTracker = SessionLifecycleTracker(
        onTransition = { visible -> onAppForegroundChanged(visible) },
    )
    val visibleActivityCount: StateFlow<Int> = lifecycleTracker.visibleActivityCount

    /** True while at least one UI Activity is started; message notifications post only when false. */
    val appInForeground: StateFlow<Boolean> = lifecycleTracker.appInForeground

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
        notifyRadarAlerts = notifyRadarAlerts,
        keywordMatcherProvider = ::currentKeywordMatcher,
        sessionScopeProvider = ::activeDirectReplySessionScope,
        isRadarImportanceMigrated = { prefs.notifyRadarImportanceMigrated },
        markRadarImportanceMigrated = { prefs.notifyRadarImportanceMigrated = true },
        onChannelRevisionUpdated = { channel, nextRevision ->
            prefs.setNotificationChannelRevision(channel.channelId, nextRevision)
            notificationChannelRevisions.update { it + (channel to nextRevision) }
        },
        isGroupMuted = { isGroupMuted(it) },
    )

    /** Called from Activity.onStart() to keep foreground state and AgentPause/AgentResume in sync. */
    fun onActivityStarted() = lifecycleTracker.onActivityStarted()

    /** Called from Activity.onStop() to start the ~10s AgentPause debounce once no UI is visible. */
    fun onActivityStopped() {
        worldHaptics.cancelAll()
        lifecycleTracker.onActivityStopped()
    }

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
        displayPowerMonitor.updatePictureInPictureMode(inPip)
    }

    internal fun effectiveConnectionState(): ConnectionState = resolveForegroundServiceConnectionState(
        connectionState = session.state.value,
        loginInProgress = loginUi.value is LoginUi.Working,
        autoReconnectActive = isAutoReconnectActive(),
    )

    private fun syncPowerWifiLock(
        state: ConnectionState = session.state.value,
        keepWifi: Boolean = keepWifiOn.value,
        agentPaused: Boolean = session.isAgentPaused.value,
        voiceContinuityActive: Boolean = session.voice.voiceContinuityActive.value,
        loginInProgress: Boolean = loginUi.value is LoginUi.Working,
        autoReconnectActive: Boolean = isAutoReconnectActive(),
    ) {
        val sessionActive = isEffectiveSessionActive(
            connectionState = state,
            loginInProgress = loginInProgress,
            autoReconnectActive = autoReconnectActive,
        )
        powerAndWifiLocks.syncWifiLock(
            keepWifiOn = keepWifi,
            sessionActive = sessionActive,
            agentPaused = agentPaused,
            voiceContinuityActive = voiceContinuityActive,
        )
    }

    private fun cancelBackgroundWorldTeardown() {
        synchronized(backgroundWorldTeardownLock) {
            backgroundWorldTeardownJob?.cancel()
            backgroundWorldTeardownJob = null
            _backgroundWorldTeardownActive.value = false
        }
    }

    private fun scheduleBackgroundWorldTeardown() {
        synchronized(backgroundWorldTeardownLock) {
            backgroundWorldTeardownJob?.cancel()
            backgroundWorldTeardownJob = null
            if (appInForeground.value || keepWorldSceneInBackground.value) {
                _backgroundWorldTeardownActive.value = false
                return
            }
            val graceMs = backgroundWorldTeardownGraceMs.coerceAtLeast(0L)
            backgroundWorldTeardownJob = scope.launch {
                if (graceMs > 0L) {
                    delay(graceMs)
                }
                val shouldTrimConstrained = synchronized(backgroundWorldTeardownLock) {
                    if (!appInForeground.value && !keepWorldSceneInBackground.value) {
                        _backgroundWorldTeardownActive.value = true
                        deviceTier == DeviceTier.CONSTRAINED
                    } else {
                        false
                    }
                }
                if (shouldTrimConstrained) {
                    trimMemory(MemoryTrimTier.AGGRESSIVE)
                }
            }
        }
    }

    private fun onAppForegroundChanged(inForeground: Boolean) {
        session.setAppForeground(inForeground)
        bugReporter.recordBreadcrumb("lifecycle", if (inForeground) "App entered foreground" else "App moved to background")
        session.setForeground(inForeground)
        syncPowerWifiLock()
        if (!inForeground) {
            systemAudioPolicyGate.stopObserving()
            uiSounds.onAppBackgrounded()
            displayPowerMonitor.stop()
            notificationTonePreview.stop()
            inventorySoundPreview.stop()
            scheduleBackgroundWorldTeardown()
        }
        if (inForeground) {
            cancelBackgroundWorldTeardown()
            systemAudioPolicyGate.startObserving()
            systemAudioPolicyGate.warmUpAsync()
            displayPowerMonitor.start()
            backgroundNotifications.onAppForegrounded()
            if (updatesDelegate.isInitialized()) {
                updates.onAppForegrounded()
            }
            resumeConnectivityAndReconnectOnForegroundReturn(
                connectionState = session.state.value,
                autoReconnectActive = autoReconnectController.isActive,
                refreshConnectivity = { connectivityObserver.refreshNow() },
                wakeScheduledBackoff = { autoReconnectController.wakeScheduledBackoff() },
            )
            syncVoiceAndMediaForegroundService(foregroundEligible = true)
        }
    }

    private fun currentVoiceServiceSyncSnapshot(): VoiceServiceSyncSnapshot {
        val pa = parcelAudio.state.value
        return VoiceServiceSyncSnapshot(
            voiceState = session.voice.state.value,
            voiceContinuityActive = session.voice.voiceContinuityActive.value,
            microphoneMuted = session.voice.microphoneMuted.value,
            voiceSpeakerOn = voiceEngine.audioRoutingState.value.isSpeakerActive,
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
        startIfNotRunning: Boolean = true,
    ) {
        reconcileForegroundServiceOnForegroundReturn(
            connectionState = session.state.value,
            serviceRunning = ViewerService.isRunning,
            loginInProgress = loginUi.value is LoginUi.Working,
            autoReconnectState = autoReconnectState.value,
            autoReconnectActive = isAutoReconnectActive(),
            onStartService = if (startIfNotRunning && foregroundEligible) {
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
                        voiceSpeakerOn = snapshot.voiceSpeakerOn,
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

    private fun isLindenSessionActiveOrReconnecting(): Boolean = isEffectiveSessionActive(
        connectionState = session.state.value,
        loginInProgress = loginUi.value is LoginUi.Working,
        autoReconnectActive = isAutoReconnectActive(),
    )

    private fun resolveActiveGrid(): Grid = resolveActiveGridState(
        retainedGrid = retainedGrid,
        lindenSessionActiveOrReconnecting = isLindenSessionActiveOrReconnecting(),
        selectedGridKey = prefs.gridKey,
        customGrids = customGrids.value,
    )

    internal fun refreshActiveGrid() {
        _activeGrid.value = resolveActiveGrid()
    }

    private fun activeGridLabel(): String = activeGrid.value.label

    private fun syncForegroundService(
        statusOverride: String? = null,
        foregroundEligible: Boolean = appInForeground.value,
        autoReconnectActive: Boolean = isAutoReconnectActive(),
    ) {
        val st = resolveForegroundServiceConnectionState(
            connectionState = session.state.value,
            loginInProgress = loginUi.value is LoginUi.Working,
            autoReconnectState = autoReconnectState.value,
            autoReconnectActive = autoReconnectActive,
        )
        val vs = session.voice.state.value
        val pa = parcelAudio.state.value
        val voiceActive = vs == VoiceSessionState.CONNECTED ||
            vs == VoiceSessionState.CONNECTING ||
            session.voice.voiceContinuityActive.value
        val mediaActive = pa.isAnyStreamActive
        val gridLabel = activeGridLabel()
        val regionName = session.region.value?.name?.takeIf { it.isNotBlank() } ?: lastKnownRegionName
        val resolvedStatus = statusOverride?.takeIf { it.isNotBlank() }
            ?: if (st == ConnectionState.RECONNECTING) formatAutoReconnectStatusText(autoReconnectState.value) else null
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
                    voiceSpeakerOn = voiceEngine.audioRoutingState.value.isSpeakerActive,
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
            .putExtra(ViewerService.EXTRA_VOICE_SPEAKER_ON, voiceEngine.audioRoutingState.value.isSpeakerActive)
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
        scope.launch(Dispatchers.Main.immediate) {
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
    private val _userWantsConnected = MutableStateFlow(false)
    private var userWantsConnected: Boolean
        get() = _userWantsConnected.value
        set(value) {
            _userWantsConnected.value = value
        }

    @Volatile private var retainedGrid: Grid? = null

    private val _activeGrid = MutableStateFlow(Grid.byKey(prefs.gridKey, customGrids.value))

    /** Read-only active grid for the current session (or selected login grid when disconnected). */
    val activeGrid: StateFlow<Grid> = _activeGrid.asStateFlow()

    @Volatile private var retainedName: String = ""

    @Volatile private var retainedSecret: String = ""

    @Volatile private var retainedRemember: Boolean = false

    @Volatile private var wasConnected = false

    @Volatile private var lastDisconnectWasKick = false

    /**
     * Non-null when a previous process died mid-Filament-attempt (leftover
     * render-attempt marker): the persisted backend is reverted to Lumiya GLES
     * below so a native Filament crash cannot crash-loop every launch. The user
     * can re-select Filament manually; a successful start clears the marker.
     */
    private val interruptedRenderAttemptDetail: String? =
        RenderBackendProbe.interruptedRenderAttemptDetail(
            marker = prefs.renderAttemptMarker,
            persistedBackend = RenderEngineBackend.byKey(prefs.renderEngineBackendKey),
        ).also { detail ->
            if (detail != null) {
                prefs.renderEngineBackendKey = RenderEngineBackend.OPENGL_ES.key
            }
            if (prefs.renderAttemptMarker.isNotEmpty()) {
                prefs.renderAttemptMarker = ""
            }
        }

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
            val capability = RenderBackendProbe.detectDeviceVulkanCapability(app, allowEglProbe = false)
            val detail = interruptedRenderAttemptDetail
            if (detail != null) {
                RenderBackendProbe.buildInitFailureFallback(
                    requested = RenderEngineBackend.FILAMENT,
                    glesMajor = major,
                    glesMinor = minor,
                    error = IllegalStateException(detail),
                    filamentApiPreference = filamentGraphicsApi.value,
                    vulkanCapability = capability,
                )
            } else {
                RenderBackendProbe.evaluatePreFlight(
                    requested = renderEngineBackend.value,
                    glesMajor = major,
                    glesMinor = minor,
                    filamentApiPreference = filamentGraphicsApi.value,
                    vulkanCapability = capability,
                )
            }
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
    val sharedRenderPool = SharedRenderResourcePool().also { pool ->
        pool.configureDeviceMemory(
            totalMemBytes = _deviceHardwareProfile.value.totalRamBytes,
            isLowRamDevice = _deviceHardwareProfile.value.isLowRamDevice,
        )
        pool.applyBudgetProfile(memoryBudgetProfile)
        meshes.updateCacheLimits(
            maxRawCacheBytes = memoryBudgetProfile.meshRawCacheBytes,
            maxDecodedEntries = memoryBudgetProfile.meshDecodedCacheEntries,
            maxDecodedCacheBytes = memoryBudgetProfile.meshDecodedCacheBytes,
        )
        materials.updateCacheLimits(memoryBudgetProfile.materialCacheBytes)
        sculpts.updateCacheLimits(memoryBudgetProfile.sculptCacheBytes)
    }

    /** Registry of active 3D render engines; initialized before `init` so async GPU reclassification can dispatch cache invalidation safely. */
    internal val activeRenderEngineRegistry = ActiveRenderEngineRegistry()

    /** Live predictive mipmap preloading telemetry for Settings and diagnostics. */
    val predictivePreloadTelemetry: StateFlow<PredictivePreloadTelemetry> get() = predictivePreloader.telemetry

    /** User-saved named Second Life–style graphics presets. */
    val savedGraphicsPresets = MutableStateFlow(prefs.loadSavedGraphicsPresets())

    /** OpenXR interpupillary distance in millimeters (55..74 mm). */
    val xrIpdMm = MutableStateFlow(prefs.xrIpdMm)

    /** Hardware IMU head tracking toggle for OpenXR / stereo mode. */
    val xrHeadTrackingEnabled = MutableStateFlow(prefs.xrHeadTrackingEnabled)

    internal val _handheldGyroEnabled = MutableStateFlow(prefs.handheldGyroEnabled)

    /** Hardware rotation-vector gyroscope look toggle for handheld mono mode (default off). */
    val handheldGyroEnabled: StateFlow<Boolean> = _handheldGyroEnabled.asStateFlow()

    /** Active 3D in-world Area Search beacon, or null when cleared. */
    val activeBeacon = MutableStateFlow<WorldBeacon?>(null)

    /** Live non-destructive 3D diagnostic filter (category beacons, Highlight Transparent, and visibility overrides). */
    val renderDebugFilter = MutableStateFlow(RenderDebugFilter(hideSelfInMouselook = prefs.hideSelfInMouselook))

    /** Saved Phototools camera bookmarks (persisted in [Prefs], bounded to 50). */
    val cameraBookmarks = MutableStateFlow<List<CameraBookmark>>(prefs.loadCameraBookmarks())

    /** One-shot camera focus target requested by Area Search or WorldActionSheet. */
    val focusCameraTarget = MutableStateFlow<CameraFocusTarget?>(null)

    /** Quick-touch mode toggle: short 3D taps send ObjectGrab/ObjectDeGrab directly instead of opening the sheet. */
    val quickTouchEnabled = MutableStateFlow(prefs.quickTouchEnabled)

    /** Anchored 8-slice radial pie menu toggle for in-world object/avatar picks. */
    val radialPieMenuEnabled = MutableStateFlow(prefs.radialPieMenuEnabled)

    /** Tactile haptic feedback for 3D viewport interactions, HUD controls, and settings toggles. */
    val hapticFeedbackEnabled = MutableStateFlow(prefs.hapticFeedbackEnabled)

    /** Textured phone LRA waveforms for Second Life world events (collisions, teleports, payments, sit, landing). */
    val worldHapticsEnabled = MutableStateFlow(prefs.worldHapticsEnabled)

    /** Dual-motor Bluetooth gamepad rumble routed to the active physical controller on API 31+. */
    val gamepadRumbleEnabled = MutableStateFlow(prefs.gamepadRumbleEnabled)

    /** Intensity multiplier (`0.0f..1.0f`) for world event phone haptics and gamepad rumble. */
    val worldHapticsIntensity = MutableStateFlow(prefs.worldHapticsIntensity)

    /** Quiet mode immediately silences world event vibrations without disabling UI touch haptics. */
    val worldHapticsQuietMode = MutableStateFlow(prefs.worldHapticsQuietMode)

    /** Unified world-event haptic engine (phone LRA composition/waveform + dual-motor gamepad rumble). */
    val worldHaptics: WorldHapticEngine = WorldHapticEngine(
        backend = AndroidWorldHapticBackend(app),
        settingsProvider = {
            WorldHapticSettings(
                masterHapticsEnabled = hapticFeedbackEnabled.value,
                worldHapticsEnabled = worldHapticsEnabled.value,
                gamepadRumbleEnabled = gamepadRumbleEnabled.value,
                intensityScale = worldHapticsIntensity.value,
                quietMode = worldHapticsQuietMode.value,
            )
        },
        doNotDisturbProvider = { session.doNotDisturb.value },
        activeGamepadIdProvider = { worldInput.activeGamepadIdForHaptics() },
        isAppInForeground = { appInForeground.value },
    )

    private val worldHapticSessionBridge = WorldHapticSessionBridge(
        scope = scope,
        engine = worldHaptics,
        connectionState = session.state,
        meanCollisions = session.meanCollisions,
        teleportSession = session.teleportSession,
        paymentNotices = session.paymentNotices,
        isSeated = session.isSeated,
        isFlying = session.isFlying,
        doNotDisturb = session.doNotDisturb,
    )

    /** In-app reduced motion preference that suppresses non-essential animations alongside system settings. */
    val reduceMotionEnabled = MutableStateFlow(prefs.reduceMotionEnabled)

    /** Optional CRT scanline & subtle phosphor vignette overlay when Pip-Boy layout is active. */
    val crtEffectsEnabled = MutableStateFlow(prefs.crtEffectsEnabled)

    /** Optional Liquid Glass AGSL refractive shaders, frosted backdrop blur, and silk wave atmosphere. */
    val glassEffectsEnabled = MutableStateFlow(prefs.glassEffectsEnabled)

    /**
     * Live effective UI effects policy combining user preferences, live [deviceTierState],
     * live power/thermal telemetry from [displayPowerMonitor], and reduced-motion preference.
     */
    val uiEffectsState: StateFlow<UiEffectsState> = combine(
        combine(crtEffectsEnabled, glassEffectsEnabled, layout) { crtPref, glassPref, layoutKey ->
            Triple(crtPref, glassPref, layoutKey)
        },
        deviceTierState,
        displayPowerMonitor.telemetry,
        reduceMotionEnabled,
    ) { (crtPref, glassPref, layoutKey), tier, telemetry, reduceMotion ->
        val effectiveHardwareTier = if (tier == DeviceTier.CONSTRAINED) {
            DeviceHardwareTier.CONSTRAINED
        } else {
            prefs.hardwareTier
        }
        UiEffectsPolicy.resolve(
            crtPreference = crtPref,
            glassPreference = glassPref,
            hardwareTier = effectiveHardwareTier,
            powerState = telemetry.powerState,
            reducedMotion = reduceMotion,
            motionProfile = LayoutPacks.byKey(layoutKey).motionProfile,
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = UiEffectsPolicy.resolve(
            crtPreference = prefs.crtEffectsEnabled,
            glassPreference = prefs.glassEffectsEnabled,
            hardwareTier = if (_deviceTier.value == DeviceTier.CONSTRAINED) {
                DeviceHardwareTier.CONSTRAINED
            } else {
                prefs.hardwareTier
            },
            powerState = displayPowerMonitor.telemetry.value.powerState,
            reducedMotion = prefs.reduceMotionEnabled,
            motionProfile = LayoutPacks.byKey(prefs.layoutKey).motionProfile,
        ),
    )

    /** Semantic Large Type typography scale across all layout packs. */
    val largeTypeEnabled = MutableStateFlow(prefs.largeTypeEnabled)

    /** Debug builds only: a tab to switch to (set by an intent extra). */
    val debugTab = MutableStateFlow<String?>(null)

    /** Set when the resident picks someone to message; the chat screen opens that conversation. */
    val imTarget = MutableStateFlow<Pair<UUID, String>?>(null)

    /** Active resident or in-world object L$ payment modal target, or null when closed. */
    val paymentTarget = MutableStateFlow<PaymentTarget?>(null)

    /** Active resident profile modal target (self or another resident), or null when closed. */
    val profileTarget = MutableStateFlow<Pair<UUID, String>?>(null)

    /** Active inventory share picker modal target (recipient resident), or null when closed. */
    val inventoryShareTarget = MutableStateFlow<InventoryShareTarget?>(null)

    /** Latest inventory share outcome reported to the originating social surface. */
    val inventoryShareFeedback = MutableStateFlow<InventoryShareFeedback?>(null)
    private var inventoryShareFeedbackSeq = 0L

    /** Active Report Abuse modal target (resident, object, or general region report), or null when closed. */
    val abuseReportTarget = MutableStateFlow<AbuseReportTarget?>(null)

    /** Set when the resident opens a group chat from Groups; the chat screen switches to Groups and starts the session. */
    val groupTarget = MutableStateFlow<Pair<UUID, String>?>(null)

    /** Set when the resident starts or opens an ad-hoc conference; ChatScreen opens it in Messages. */
    val conferenceTarget = MutableStateFlow<Pair<UUID, String>?>(null)

    /** In-memory per-thread chat drafts preserved across tabs, threads, rotations, and reconnects. */
    val chatDrafts = ChatDraftStore()

    /** In-memory session-scoped map of dismissed 1-to-1 IM peers to dismissal timestamps. */
    val dismissedImThreads = ImDismissedThreadStore()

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

    /** Inbound shared plain text awaiting in-app destination selection or Direct Share routing. */
    val pendingInboundTextShare = MutableStateFlow<PendingInboundTextShare?>(null)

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
    val miniMapState = MutableStateFlow(
        MiniMapState(
            visible = prefs.miniMapVisible,
            autoCenter = prefs.miniMapAutoCenter,
            showChatRings = prefs.miniMapShowChatRings,
            showWhisperRing = prefs.miniMapShowWhisperRing,
            showChatRing = prefs.miniMapShowChatRing,
            showShoutRing = prefs.miniMapShowShoutRing,
            showObjects = prefs.miniMapShowObjects,
            showPropertyLines = prefs.miniMapShowPropertyLines,
            showParcelsForSale = prefs.miniMapShowParcelsForSale,
        ),
    )

    private var miniMapTrackingBeaconOwned: Boolean = false

    /** One-shot camera preset request triggered by MCP agents (`requestId to presetKey`). */
    val pendingCameraPreset = MutableStateFlow<Pair<Long, String>?>(null)

    internal val mcpBridge = McpSessionBridgeImpl(this)
    val quickRoutineRunner = QuickRoutineRunner(policy = mcpPolicy, bridge = mcpBridge)
    val quickRoutineStatus: StateFlow<QuickRoutineStatus> = quickRoutineRunner.status
    internal val customRoutinesState = MutableStateFlow(prefs.loadCustomRoutines())
    val customRoutines: StateFlow<List<QuickRoutine>> = customRoutinesState.asStateFlow()
    internal val allRoutinesState = MutableStateFlow(
        BuiltInRoutines.ALL + customRoutinesState.value,
    )
    val allRoutines: StateFlow<List<QuickRoutine>> = allRoutinesState.asStateFlow()
    internal val automationRulesState = MutableStateFlow(
        prefs.loadAutomationRules() ?: DefaultAutomationRules.STARTER_RULES,
    )
    val automationRules: StateFlow<List<AutomationRule>> = automationRulesState.asStateFlow()
    internal val automationBannerStateFlow = MutableStateFlow<AutomationBannerState?>(null)
    val automationBannerState: StateFlow<AutomationBannerState?> = automationBannerStateFlow.asStateFlow()
    val automationRuleEngine = AutomationRuleEngine(
        runner = quickRoutineRunner,
        policy = mcpPolicy,
        scope = scope,
        rulesProvider = { automationRulesState.value },
        routinesProvider = { allRoutinesState.value },
        onBeforeExecute = { rule, routine, reason ->
            mcpController.onBeforeAutomaticRuleExecute(rule, routine, reason)
        },
    )
    val mcpStatus: StateFlow<McpRuntimeStatus> = McpRuntime.status
    val mcpRelayState: StateFlow<McpRelayConnectionState> = McpRuntime.relayState
    val mcpPermissions = mcpPolicy.permissions
    val mcpPendingApprovals = mcpPolicy.pendingApprovals
    internal val mcpApprovalNotifications = McpApprovalNotificationController(
        scope = scope,
        pendingApprovals = mcpPolicy.pendingApprovals,
        appInForeground = appInForeground,
        isInPictureInPictureMode = isInPictureInPictureMode,
        poster = AndroidMcpApprovalNotificationPoster(
            context = app,
            ensureChannels = { backgroundNotifications.ensureChannelsRegistered() },
            channelConfigProvider = { channel ->
                BackgroundNotificationChannelConfig(
                    revision = notificationChannelRevisions.value[channel] ?: prefs.notificationChannelRevision(channel.channelId),
                    toneUri = notificationToneUris.value[channel],
                )
            },
        ),
        doNotDisturb = session.doNotDisturb,
        notifyMcpApprovals = notifyMcpApprovals,
    )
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
    internal val mcpTokensMutex = Mutex()
    val mcpBearerToken = MutableStateFlow("")
    val mcpRelayToken = MutableStateFlow("")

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
    val buildTransformClipboard = MutableStateFlow(BuildTransformClipboard())
    val activePeopleHubTab = MutableStateFlow<String?>(null)
    val pendingTabNavigation = MutableStateFlow<Pair<Long, String>?>(null)
    val pendingInventoryReveal = MutableStateFlow<PendingInventoryRevealRequest?>(null)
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
            systemAudioPolicyGate.stopObserving()
            uiSounds.release()
            notificationTonePreview.release()
            inventorySoundPreview.release()
        }
        val _ = scope.launch {
            session.region
                .map { it?.handle }
                .distinctUntilChanged()
                .collect { inventorySoundPreview.stop() }
        }
        val _ = scope.launch {
            session.state.collect { state ->
                if (state != ConnectionState.CONNECTED) {
                    inventorySoundPreview.stop()
                }
            }
        }
        systemAudioPolicyGate.startObserving()
        systemAudioPolicyGate.warmUpAsync()
        val _ = scope.launch(Dispatchers.IO) {
            savedPasswordCount.value = prefs.savedPasswordCount()
        }
        if (prefs.mcpEnabled) {
            ensureMcpTokensLoadedAsync()
        }
        val _ = scope.launch(Dispatchers.IO) {
            val activeUpload = pendingInboundUpload.value
            val activeStagedPath = (activeUpload as? PendingInboundUpload.StagedImage)?.filePath
            val activeBatchDir = (activeUpload as? PendingInboundUpload.StagedImageBatch)?.batchDirPath
            val _ = InboundShareStager.cleanupStaleFiles(
                cacheDir = app.cacheDir,
                keepFilePath = activeStagedPath,
                keepDirPath = activeBatchDir,
            )
            val _ = ViewportVideoRecorder.cleanupOrphanClips(cacheDir = app.cacheDir)
        }
        McpRuntime.policyController = mcpPolicy
        McpRuntime.sessionBridge = mcpBridge
        McpRuntime.isSessionConnected = { session.state.value == ConnectionState.CONNECTED }
        session.setActiveGrid(initialGrid)
        session.voice.engine = voiceEngine
        session.voice.setPttEnabled(prefs.voicePttEnabled)
        session.voice.setPttToggleMode(prefs.voicePttToggleMode)
        voiceLiveCaptions.startObserving(scope, session.voice)
        session.updateVoiceProcessingSettings(prefs.loadVoiceProcessingSettings())
        session.setRlvaEnabled(prefs.rlvaEnabled)
        session.configureLovense(lovenseConfig.value)
        session.setRlvaOwnerVerificationMode(prefs.rlvaOwnerVerificationMode)
        session.setRlvaTrustedOwners(rlvaTrustedOwners.value)
        val avatarPrefetchEnabled = combine(
            session.powerProfile,
            _worldTabActive,
            predictiveTexturePreloading,
        ) { profile, worldActive, predictivePreload ->
            profile.avatarPrefetchEnabled && worldActive && predictivePreload
        }.stateIn(
            scope,
            SharingStarted.Eagerly,
            session.powerProfile.value.avatarPrefetchEnabled &&
                _worldTabActive.value &&
                predictiveTexturePreloading.value,
        )
        val avatarPrefetchMaxAvatars = if (deviceTier == DeviceTier.CONSTRAINED) {
            BackgroundAssetCacheEngine.CONSTRAINED_PREFETCH_MAX_AVATARS
        } else {
            BackgroundAssetCacheEngine.DEFAULT_PREFETCH_MAX_AVATARS
        }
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
            maxAvatars = avatarPrefetchMaxAvatars,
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
        renderBackendProbeJob = refreshRenderBackendCapabilityAsync()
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
                } else if (!online && wasOnline) {
                    bugReporter.recordBreadcrumb("network", "Connectivity lost")
                }
                wasOnline = online
            }
        }
        val dozeExitCoordinator = DozeExitRecoveryCoordinator(
            scope = scope,
            connectionStateProvider = { session.state.value },
            wakeAutoReconnect = { autoReconnectController.wakeScheduledBackoff() },
            withWakeLock = { reason, timeoutMs, block ->
                powerAndWifiLocks.withWakeLock(reason, timeoutMs) {
                    block()
                }
            },
            probeSession = { session.probeOrReconnectAfterHandover() },
            onDozeExitBreadcrumb = { st ->
                bugReporter.recordBreadcrumb(
                    "power",
                    "Doze exit detected (state=${st.name}); waking reconnect and probing circuit",
                )
            },
        )
        connectivityObserver.onDozeExit = { dozeExitCoordinator.onDozeExited() }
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
            onEvictHttpConnections = { http.evictIdleConnections() },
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
            mcpApprovalNotifications.start()
        } catch (t: Throwable) {
            val _ = bugReporter.captureException(
                throwable = t,
                title = "Background notification init failed",
            )
        }
        foregroundAlertRouter.start()
        startGroupNoticeChatLogging()
        startRadarPresenceAlertRouting()
        bindForegroundLifecycle(scope, appInForeground, session)
        scope.launch {
            kotlinx.coroutines.flow.combine(
                networkMonitor.isMetered,
                cellularDataSaverMode,
                cellularDataSaverPreset,
            ) { metered, mode, preset ->
                Triple(metered, mode, preset)
            }.collect { (metered, _, _) ->
                syncCellularDataSaverRuntime()
                val bytes = meteredTrafficTracker.sample(isMeteredNow = metered)
                _cellularBudgetWarningActive.value = CellularDataSaverPolicy.isBudgetExceeded(
                    meteredSessionBytes = bytes,
                    budgetMb = cellularDataBudgetMb.value,
                )
            }
        }
        scope.launch {
            runMeteredTrafficPollingScheduler(
                isMetered = networkMonitor.isMetered,
                connectionState = session.state,
                appInForeground = appInForeground,
                budgetMb = cellularDataBudgetMb,
                foregroundIntervalMs = METERED_TRAFFIC_FOREGROUND_POLL_INTERVAL_MS,
                backgroundIntervalMs = METERED_TRAFFIC_BACKGROUND_POLL_INTERVAL_MS,
            ) {
                val bytes = meteredTrafficTracker.sample(isMeteredNow = true)
                _cellularBudgetWarningActive.value = CellularDataSaverPolicy.isBudgetExceeded(
                    meteredSessionBytes = bytes,
                    budgetMb = cellularDataBudgetMb.value,
                )
            }
        }
        scope.launch {
            kotlinx.coroutines.flow.combine(
                session.state,
                session.teleportSession,
            ) { connState, tp ->
                val teleportLoading = tp != null &&
                    tp.active &&
                    (
                        tp.phase == TeleportPhase.INITIATING ||
                            tp.phase == TeleportPhase.CONTACTING ||
                            tp.phase == TeleportPhase.PREPARING ||
                            tp.phase == TeleportPhase.ARRIVING
                        )
                val isLoading = connState == ConnectionState.CONNECTING ||
                    connState == ConnectionState.RECONNECTING ||
                    teleportLoading
                val interactive = connState == ConnectionState.CONNECTED && !isLoading
                isLoading to interactive
            }.collect { (isLoading, interactive) ->
                displayPowerMonitor.reportGameState(
                    isLoading = isLoading,
                    interactive = interactive,
                )
            }
        }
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
            kotlinx.coroutines.flow.combine(
                session.region,
                session.parcel,
                displayPowerMonitor.telemetry,
                appInForeground,
            ) { region, parcel, telemetry, inForeground ->
                AutomationContextSnapshot(
                    regionName = region?.name,
                    regionHandle = region?.handle,
                    parcelLocalId = parcel?.localId,
                    parcelName = parcel?.name,
                    batterySaverActive = telemetry.powerState.osPowerSaveMode || telemetry.powerState.appBatterySaver,
                    thermalThrottlingActive = telemetry.powerState.isThermalProtectionActive,
                    appInForeground = inForeground,
                )
            }.collect { snapshot ->
                automationRuleEngine.onContextChanged(snapshot)
            }
        }
        scope.launch {
            quickRoutineStatus.collect { status ->
                mcpController.onRoutineStatusUpdated(status)
            }
        }
        scope.launch {
            session.isAgentPaused.collect { paused ->
                syncPowerWifiLock(agentPaused = paused)
            }
        }
        scope.launch {
            session.voice.voiceContinuityActive.collect { active ->
                syncPowerWifiLock(voiceContinuityActive = active)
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
                val currentShapeItemId = session.wornWearables.value[WearableType.SHAPE]?.lastOrNull()?.itemId
                appearanceDraft.onSyncStateChanged(syncState, shapeItemId = currentShapeItemId)
            }
        }
        scope.launch {
            session.scene.appearanceRevision.collect {
                val sid = session.selfId
                appearanceDraft.onAppearanceUpdate(sid, session.scene.avatarAppearance(sid))
            }
        }
        scope.launch {
            session.capabilitiesSettled.collect { settled ->
                if (settled && session.state.value == ConnectionState.CONNECTED) {
                    val _ = flushOutboundChatQueueOnConnect()
                }
            }
        }
        scope.launch {
            var reconnectWakeLockHeld = false
            combine(session.state, networkMonitor.isOnline) { state, isOnline ->
                state to isOnline
            }.distinctUntilChanged().collect { (state, isOnline) ->
                reconnectWakeLockHeld = syncReconnectWakeLockForState(
                    state = state,
                    isOnline = isOnline,
                    currentlyHeld = reconnectWakeLockHeld,
                    locks = powerAndWifiLocks,
                )
            }
        }
        scope.launch {
            var seenNonDisconnectedState = false
            session.state.collect { st ->
                if (st != ConnectionState.DISCONNECTED) {
                    seenNonDisconnectedState = true
                }
                bugReporter.recordBreadcrumb("session", "Connection state -> ${st.name}")
                if (st != ConnectionState.DISCONNECTED) {
                    syncPowerWifiLock(state = st)
                }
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
                    val accountKey = activeAccountKey()
                    val legacyAccount = legacyActiveAccountKey()
                    chatDrafts.bindAccount(accountKey)
                    dismissedImThreads.bindAccount(accountKey)
                    lindenLedger.bindAccount(accountKey)
                    pinnedOutfitIds.value = outfitLookbookStore.loadPinnedIds(accountKey)
                    contactSetState.value = prefs.loadContactSets(accountKey)
                    aoProfile.value = prefs.loadAoProfile(accountKey, legacyAccount)
                    assetBlacklistStore.loadPermanent(
                        entries = prefs.loadAssetBlacklist(accountKey, legacyAccount),
                        clearTemporary = true,
                        selfAvatarId = session.selfId,
                    )
                    evaluateAoNow()
                    syncForegroundService()
                    flushPendingInboundActionsOnConnect()
                    val _ = flushOutboundChatQueueOnConnect()
                    chatHydrationJob?.cancel()
                    if (chatLogsEnabled.value && selfId != null) {
                        chatHydrationJob = scope.launch(Dispatchers.IO) {
                            chatLogStore.migrateLegacyAccountIfNeeded(accountKey, legacyAccount)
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
                    parcelAudio.resetMeteredAudioOverride()
                    if (seenNonDisconnectedState) {
                        clearUntilRelogGroupSnoozes()
                    }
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
                    syncPowerWifiLock(
                        state = st,
                        autoReconnectActive = willAutoReconnect,
                    )
                    val drainedQueuedIds = if (!willAutoReconnect) {
                        val drained = if (userInitiatedLogout) {
                            outboundChatQueue.clear()
                            emptyList()
                        } else if (seenNonDisconnectedState) {
                            outboundChatQueue.drainAll().map { it.clientId }
                        } else {
                            emptyList()
                        }
                        stopViewerService()
                        drained
                    } else {
                        if (SessionLifecycleTracker.shouldStopService(st, willAutoReconnect, explicitDisconnect = userInitiatedLogout)) {
                            stopSessionForegroundService()
                        }
                        emptyList()
                    }
                    val wasUserInitiatedLogout = userInitiatedLogout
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
                    inventoryShareTarget.value = null
                    inventoryShareFeedback.value = null
                    abuseReportTarget.value = null
                    groupTarget.value = null
                    conferenceTarget.value = null
                    groupNoticeTarget.value = null
                    peopleHubTab.value = null
                    notificationDrawerOpen.value = false
                    placesDrawerOpen.value = false
                    pendingMapRegionQuery.value = null
                    if (seenNonDisconnectedState) {
                        mcpPolicy.resetSessionState(
                            reason = if (willAutoReconnect) "disconnect_reconnecting" else "disconnect",
                            clearAuditLog = !willAutoReconnect,
                        )
                        mcpApprovalNotifications.cancelForSessionReset()
                    }
                    if (!willAutoReconnect) {
                        chatTranslationController.resetSessionState()
                        if (wasUserInitiatedLogout) {
                            clearSessionNotifications()
                        } else {
                            backgroundNotifications.failTrackedDirectRepliesAfter(drainedQueuedIds) {
                                clearSessionNotifications()
                            }
                        }
                    }
                    uiSoundPolicy.resetCooldowns()
                    silencedIncomingCallId.value = null
                    incomingCallRingtone.stop()
                    VoiceCallNotifications.dismissIncomingCall(app)
                    subViews.reset()
                    boxUnpackCoordinator.reset()
                    miniMapState.update {
                        it.copy(
                            activeWaypoint = null,
                            panOffsetX = 0f,
                            panOffsetY = 0f,
                            trackedAvatarId = null,
                        )
                    }
                    if (miniMapTrackingBeaconOwned) {
                        miniMapTrackingBeaconOwned = false
                        activeBeacon.value = null
                    }
                    clearAccountScopedState()
                    if (seenNonDisconnectedState) {
                        sharedRenderPool.clear()
                    }
                    if (canStartAutoReconnect) {
                        scheduleAutoReconnect()
                        syncForegroundService(
                            statusOverride = "Reconnecting…",
                            autoReconnectActive = willAutoReconnect,
                        )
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
        // Restore persisted Away/Busy, auto-away, and granular auto-response settings into ViewerSession.
        session.updatePresenceConfig(
            PresenceConfig(
                status = PresenceStatus.ONLINE,
                awayMessage = prefs.awayMessage,
                busyMessage = prefs.busyMessage,
                busyAutoDeclineTp = prefs.busyAutoDeclineTp,
                busyAutoDeclineInventory = prefs.busyAutoDeclineInventory,
                autoAwayTimeoutSeconds = prefs.autoAwayTimeoutSeconds,
                autoAwayOnBackground = prefs.autoAwayOnBackground,
                autoResponseEnabled = prefs.autoResponseEnabled,
                autoResponseMessage = prefs.autoResponseMessage,
                autoResponseNonFriendsEnabled = prefs.autoResponseNonFriendsEnabled,
                autoResponseNonFriendsMessage = prefs.autoResponseNonFriendsMessage,
                autoResponseMutedEnabled = prefs.autoResponseMutedEnabled,
                autoResponseMutedMessage = prefs.autoResponseMutedMessage,
            ),
        )
        // Delegate local chat typing animation to client AO TYPING slot when enabled and active.
        session.typingAnimationOverrideProvider = {
            val profile = aoProfile.value
            if (profile.enabled && !aoRuntime.value.yieldedToHudAo) {
                profile.activeSet().animationsFor(AoSlot.TYPING).firstOrNull()?.assetId
            } else {
                null
            }
        }
        // Drive built-in client-side Animation Overrider whenever locomotion, region, HUD animation
        // sources, or AO profile changes. On simulator handoffs (teleport / region crossing),
        // invalidate stale simulator playback tracking without sending a stop packet to the old sim.
        scope.launch {
            var lastRegionHandle: Long? = null
            combine(
                session.state,
                session.locomotion,
                aoProfile,
                session.region,
                session.selfAnimationSources,
            ) { st, _, _, region, _ -> st to region?.handle }.collect { (st, regionHandle) ->
                if (st == ConnectionState.CONNECTED) {
                    if (regionHandle != null && regionHandle != 0L && lastRegionHandle != null && regionHandle != lastRegionHandle) {
                        aoController.invalidateSimulatorState()
                    }
                    if (regionHandle != null && regionHandle != 0L) {
                        lastRegionHandle = regionHandle
                    }
                    evaluateAoNow()
                } else if (st == ConnectionState.DISCONNECTED) {
                    lastRegionHandle = null
                }
            }
        }
        // Event-driven stand-cycling scheduler: wakes only when connected, foregrounded, enabled,
        // standing, not yielded to a HUD AO, and configured with at least two stand animations.
        scope.launch {
            runAoStandCycleScheduler(
                connectionState = session.state,
                powerProfile = session.powerProfile,
                aoProfile = aoProfile,
                locomotion = session.locomotion,
                aoRuntime = aoRuntime,
                remainingDelayMs = {
                    aoController.remainingStandCycleMs(aoProfile.value.activeSet(), System.currentTimeMillis())
                },
            ) {
                if (session.state.value == ConnectionState.CONNECTED && aoProfile.value.enabled && !aoRuntime.value.yieldedToHudAo) {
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
        // Emit floating friend presence toasts and play FRIEND_ONLINE chime after initial roster load.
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
                val activeContactSets = contactSetState.value
                val newlyOnline = friends.filter { f ->
                    f.online == true &&
                        prevOnline[f.id] != true &&
                        f.id !in muted &&
                        ContactSets.shouldNotifyPresence(activeContactSets, f.id)
                }
                val newlyOffline = friends.filter { f ->
                    f.online == false &&
                        prevOnline[f.id] == true &&
                        f.id !in muted &&
                        ContactSets.shouldNotifyPresence(activeContactSets, f.id)
                }
                prevOnline = friends.associate { it.id to it.online }
                if (newlyOnline.isEmpty() && newlyOffline.isEmpty()) return@collect

                val now = System.currentTimeMillis()
                val onlineBody = app.getString(R.string.friend_presence_online)
                val offlineBody = app.getString(R.string.friend_presence_offline)
                val fallbackName = app.getString(R.string.notif_fallback_resident)
                fun emitPresenceToast(friend: app.linkpoint.core.model.Friend, online: Boolean) {
                    val alias = ContactSets.aliasFor(activeContactSets, friend.id)
                    val displayName = alias
                        ?: friend.name?.trim()?.takeIf { it.isNotEmpty() }
                        ?: session.knownName(friend.id)?.trim()?.takeIf { it.isNotEmpty() }
                        ?: fallbackName
                    val statusTag = if (online) {
                        NotificationRecord.FRIEND_PRESENCE_ONLINE
                    } else {
                        NotificationRecord.FRIEND_PRESENCE_OFFLINE
                    }
                    notificationPresentation.onLiveNotification(
                        NotificationRecord(
                            id = "friend_presence_${friend.id}_${statusTag}_$now",
                            category = NotificationCategory.ALERTS,
                            kind = NotificationKind.FRIEND_PRESENCE,
                            title = displayName,
                            body = if (online) onlineBody else offlineBody,
                            timestampMs = now,
                            status = NotificationStatus.UNREAD,
                            senderId = friend.id.toString(),
                            senderName = displayName,
                            referenceId = statusTag,
                        ),
                    )
                }

                for (friend in newlyOnline) {
                    emitPresenceToast(friend, online = true)
                }
                for (friend in newlyOffline) {
                    emitPresenceToast(friend, online = false)
                }
                val newlyOnlineFriend = newlyOnline.firstOrNull()
                if (newlyOnlineFriend != null && !session.doNotDisturb.value) {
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
                val legacyAccount = legacyActiveAccountKey()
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
                        legacyAccountKey = legacyAccount,
                    )
                }
            }
        }
        // Persist group chat transcripts into the same per-account app-private log store.
        lindenLedger.bindAccount(activeAccountKey())
        scope.launch {
            session.paymentNotices.collect { notices ->
                lindenLedger.onSessionNoticesChanged(activeAccountKey(), notices)
            }
        }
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
                val legacyAccount = legacyActiveAccountKey()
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
                            legacyAccountKey = legacyAccount,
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
            session.inventory
                .map { inv ->
                    val myOutfitsId = session.myOutfitsFolderId() ?: return@map null
                    if (myOutfitsId !in inv.loaded) return@map null
                    inv.children(myOutfitsId).map { folder ->
                        val itemCount = if (folder.id in inv.loaded) {
                            inv.items[folder.id]
                                .orEmpty()
                                .count { it.assetType != InventoryActionLogic.ASSET_LINK_FOLDER }
                        } else {
                            null
                        }
                        CachedOutfitMetadata(
                            folderId = folder.id,
                            name = folder.name,
                            itemCount = itemCount,
                        )
                    }
                }
                .distinctUntilChanged()
                .collect { entries ->
                    if (entries == null) return@collect
                    val gridKey = activeSessionGridKey.trim().ifEmpty { prefs.gridKey }
                    val residentName = activeSessionResidentName.trim()
                        .ifEmpty { session.selfName?.trim().orEmpty() }
                        .ifEmpty { prefs.rememberedName.trim() }
                    if (gridKey.isEmpty() || residentName.isEmpty()) return@collect
                    val accountScope = prefs.canonicalAccountScope(gridKey, residentName)
                    withContext(Dispatchers.IO) {
                        outfitLookbookStore.saveOutfitMetadata(accountScope, entries)
                    }
                    outfitThumbnailRevision.value += 1L
                }
        }
        scope.launch {
            session.scriptTeleportRequests.collect { request ->
                handleScriptTeleportRequest(request)
            }
        }
        scope.launch {
            session.notices.collect { notice ->
                when (notice) {
                    is ViewerNotice.Error -> {
                        if (shouldSuppressSessionErrorBugReport(notice, session.state.value)) {
                            bugReporter.recordBreadcrumb("session", "Suppressed transient recovery notice: ${notice.text}")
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
                            val drainedIds = outboundChatQueue.drainAll().map { it.clientId }
                            stopViewerService()
                            backgroundNotifications.failTrackedDirectRepliesAfter(drainedIds) {
                                clearSessionNotifications()
                            }
                            session.clearReconnectSnapshot()
                            chatTranslationController.resetSessionState()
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
                syncPowerWifiLock(autoReconnectActive = isAutoReconnectStateActive(st))
                when (st) {
                    is AutoReconnectState.WaitingForNetwork -> syncForegroundService(statusOverride = "Waiting for network…")

                    is AutoReconnectState.Scheduled -> syncForegroundService(statusOverride = "Reconnecting (${st.attempt}/${st.maxAttempts})…")

                    is AutoReconnectState.Attempting -> syncForegroundService(statusOverride = "Reconnecting (${st.attempt}/${st.maxAttempts})…")

                    is AutoReconnectState.Exhausted -> {
                        refreshActiveGrid()
                        if (session.state.value == ConnectionState.DISCONNECTED) {
                            val drainedIds = outboundChatQueue.drainAll().map { it.clientId }
                            if (drainedIds.isNotEmpty()) {
                                backgroundNotifications.failTrackedDirectRepliesAfter(drainedIds) {
                                    clearSessionNotifications()
                                }
                            }
                            stopSessionForegroundService()
                        }
                    }

                    AutoReconnectState.Idle -> refreshActiveGrid()
                }
            }
        }
        // Prune expired outboundChatQueue entries on a schedule so expired inline replies alert
        // the user immediately without waiting for reconnect.
        scope.launch {
            outboundChatQueue.pendingMessages.collectLatest { pending ->
                val oldestPending = pending
                    .filter { it.status == QueuedChatStatus.PENDING }
                    .minByOrNull { it.enqueuedAtMs }
                    ?: return@collectLatest
                val delayMs = (outboundChatQueue.ttlMs - (System.currentTimeMillis() - oldestPending.enqueuedAtMs) + 1L)
                    .coerceAtLeast(1L)
                delay(delayMs)
                val _ = pruneExpiredOutboundChat()
            }
        }
        // Subscribe WorldHapticEngine to live Second Life world event streams.
        worldHapticSessionBridge.start()
        // Keep ViewerService Live Updates teleport progress chip synchronized with cross-region teleports.
        scope.launch {
            session.teleportSession.collect { tp ->
                if (ViewerService.isRunning) {
                    withContext(Dispatchers.Main) {
                        val _ = ViewerService.syncTeleportState(app, tp)
                    }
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
                voiceEngine.audioRoutingState,
            ) { vs, continuityActive, muted, callLabel, routing ->
                VoiceStateSync(
                    voiceState = vs,
                    voiceContinuityActive = continuityActive,
                    microphoneMuted = muted,
                    voiceSpeakerOn = routing.isSpeakerActive,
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
                    voiceSpeakerOn = voice.voiceSpeakerOn,
                    activeCallLabel = voice.activeCallLabel,
                    musicName = pa.music.name,
                    mediaActive = pa.isAnyStreamActive,
                    nowPlayingBanner = pa.nowPlayingBanner,
                    masterMuted = audio.masterMuted,
                )
            }.collect { snap ->
                bugReporter.recordBreadcrumb(
                    "voice",
                    "Voice=${snap.voiceState.name} Continuity=${snap.voiceContinuityActive} Muted=${snap.microphoneMuted} Speaker=${snap.voiceSpeakerOn} Music=${snap.musicName} MasterMuted=${snap.masterMuted}",
                )
                if (snap.voiceState == VoiceSessionState.CONNECTING || snap.voiceState == VoiceSessionState.CONNECTED) {
                    notificationTonePreview.stop()
                    inventorySoundPreview.stop()
                }
                syncVoiceAndMediaForegroundService(
                    snapshot = snap,
                    foregroundEligible = appInForeground.value,
                    startIfNotRunning = false,
                )
            }
        }
        // Keep the lock-screen / Quick Settings MediaStyle notification synced with ParcelAudioPlayer.
        scope.launch {
            kotlinx.coroutines.flow.combine(
                parcelAudio.mediaNotificationState,
                audioSettings,
                parcelAudioLocaleRefresh,
            ) { mediaState, audio, _ ->
                mediaState to audio.masterMuted
            }.collect { (mediaState, masterMuted) ->
                withContext(Dispatchers.Main) {
                    ViewerService.syncMediaNotification(
                        context = app,
                        mediaSession = if (mediaState.active) mediaState.mediaSession else null,
                        metadata = mediaState.metadata,
                        isPlaying = mediaState.isPlaying,
                        masterMuted = masterMuted,
                    )
                }
            }
        }
        // Route incoming WebRTC voice call alerts respecting Do Not Disturb, the Incoming Voice Calls
        // toggle, foreground/background state, OS audio policy readiness/updates, and foreground
        // Silence actions.
        scope.launch {
            incomingCallAlertSnapshots(
                incomingCall = session.voice.incomingCall,
                doNotDisturb = session.doNotDisturb,
                notifyIncomingVoiceCalls = notifyIncomingVoiceCalls,
                appInForeground = appInForeground,
                silencedIncomingCallId = silencedIncomingCallId,
                audioPolicyState = systemAudioPolicyGate.policyState,
            ).collect { snap ->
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
                    audioPolicyWarm = snap.audioPolicyState.isCacheWarm,
                )
                withContext(Dispatchers.Main) {
                    when (mode) {
                        IncomingCallAlertMode.FOREGROUND_RINGTONE -> {
                            VoiceCallNotifications.dismissIncomingCall(app)
                            if (incoming != null) {
                                notificationTonePreview.stop()
                                inventorySoundPreview.stop()
                                incomingCallRingtone.start(incoming.callId)
                            }
                        }

                        IncomingCallAlertMode.PENDING_POLICY_WARMUP -> {
                            incomingCallRingtone.stop()
                        }

                        IncomingCallAlertMode.BACKGROUND_NOTIFICATION -> {
                            incomingCallRingtone.stop()
                            if (incoming != null) {
                                val posted = VoiceCallNotifications.showIncomingCall(
                                    context = app,
                                    call = incoming,
                                    channelRevision = incomingVoiceCallChannelRevision.value,
                                    toneUri = incomingVoiceCallRingtoneUri.value,
                                )
                                if (!posted) {
                                    bugReporter.recordBreadcrumb(
                                        "voice",
                                        "Failed to post incoming call notification for callId=${incoming.callId}",
                                    )
                                    val _ = runCatching {
                                        android.util.Log.w(
                                            "ViewerHost",
                                            "Failed to post incoming call notification for callId=${incoming.callId}",
                                        )
                                    }
                                }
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
        val voiceSpeakerOn: Boolean,
        val activeCallLabel: String?,
    )

    private data class VoiceServiceSyncSnapshot(
        val voiceState: VoiceSessionState,
        val voiceContinuityActive: Boolean,
        val microphoneMuted: Boolean,
        val voiceSpeakerOn: Boolean,
        val activeCallLabel: String?,
        val musicName: String,
        val mediaActive: Boolean,
        val nowPlayingBanner: String?,
        val masterMuted: Boolean,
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

    /** Routes WebRTC voice output to [deviceType] and remembers Speaker vs Earpiece handheld preference. */
    fun selectVoiceAudioRoute(deviceType: Int): Boolean {
        val applied = voiceEngine.selectAudioRoute(deviceType)
        if (applied && (deviceType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || deviceType == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)) {
            val preferSpeaker = deviceType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            prefs.voiceHandheldSpeakerDefault = preferSpeaker
            voiceEngine.setDefaultHandheldSpeaker(preferSpeaker)
        }
        return applied
    }

    /** Toggles WebRTC voice output between built-in Speakerphone and Earpiece. */
    fun toggleVoiceSpeakerphone(): Boolean {
        val applied = voiceEngine.toggleSpeakerphone()
        val activeType = voiceEngine.audioRoutingState.value.activeRoute?.deviceType
        if (applied && (activeType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || activeType == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)) {
            val preferSpeaker = activeType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            prefs.voiceHandheldSpeakerDefault = preferSpeaker
            voiceEngine.setDefaultHandheldSpeaker(preferSpeaker)
        }
        return applied
    }

    /** Refreshes the list of available voice audio routes for the route picker UI. */
    fun refreshVoiceAudioRoutes() {
        voiceEngine.refreshAudioRoutes()
    }

    /** Re-zeros the shared Android 13+ head tracker orientation to face forward. */
    fun recenterHeadTracking() {
        headTrackingHub.recenter()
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
            if (
                shouldPostMissedVoiceCallNotification(
                    doNotDisturb = session.doNotDisturb.value,
                    notifyMissedVoiceCalls = notifyMissedVoiceCalls.value,
                    appInForeground = appInForeground.value,
                )
            ) {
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

    fun setVoiceLiveCaptionsEnabled(enabled: Boolean) {
        prefs.voiceLiveCaptionsEnabled = enabled
        voiceLiveCaptions.setEnabled(enabled)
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
        isAutoReconnect: Boolean = false,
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
        val previousGridKey = retainedGrid?.key ?: activeSessionGridKey
        val previousResident = retainedName.takeIf { it.isNotBlank() } ?: activeSessionResidentName
        if (shouldClearSessionStateOnLogin(
                isAutoReconnect = isAutoReconnect,
                previousGridKey = previousGridKey,
                targetGridKey = grid.key,
                previousResidentName = previousResident,
                targetResidentName = name,
            )
        ) {
            autoReconnectController.cancel()
            outboundChatQueue.clear()
            clearSessionNotifications()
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
        refreshActiveGrid()
        syncPowerWifiLock(loginInProgress = true)
        lastDisconnectNotice.value = null
        userInitiatedLogout = false
        if (shouldSyncForegroundServiceAtLoginStart(
                appInForeground = appInForeground.value,
                serviceRunning = ViewerService.isRunning,
            )
        ) {
            syncForegroundService()
        }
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
                        canStartInForeground = shouldStartLocalGridForegroundService(
                            appInForeground = appInForeground.value,
                            serviceRunning = LocalGridService.activeInstance != null,
                        ),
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
                    criticalRead = resolveCriticalReadFlag(
                        isAutoReconnect = isAutoReconnect,
                        criticalMessageSeenGridKey = criticalMessageSeenGridKey,
                        gridKey = grid.key,
                    ),
                )
                val result = LoginClient.login(http, req)
                if (remember) {
                    result.mfaHash?.let { prefs.saveMfaHash(grid.key, name, it) }
                } else {
                    prefs.clearMfaHash(grid.key, name)
                }
                prefs.gridKey = grid.key
                refreshActiveGrid()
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
                val priorSessionGridKey = OutboundChatQueue.normalizeGridKey(activeSessionGridKey)
                val nextSessionGridKey = OutboundChatQueue.normalizeGridKey(grid.key)
                val priorSelfId = session.selfId
                val nextSelfId = runCatching { UUID.fromString(result.agentId) }.getOrNull()
                if ((priorSessionGridKey != null && nextSessionGridKey != null && priorSessionGridKey != nextSessionGridKey) ||
                    (priorSelfId != null && nextSelfId != null && priorSelfId != nextSelfId)
                ) {
                    outboundChatQueue.clear()
                    clearSessionNotifications()
                }
                activeSessionGridKey = grid.key
                activeSessionResidentName = name.trim().ifEmpty { "${result.firstName} ${result.lastName}".trim() }
                switchActiveGridCache(grid)
                session.connect(result, grid)
                session.accountMaturity.value.current?.let { confirmed ->
                    prefs.lastSyncedMaturityRating = confirmed.code
                    lastSyncedMaturityRating.value = confirmed.code
                }
                clearLoginFormDraft()
                loginUi.value = LoginUi.Idle
            } catch (e: kotlinx.coroutines.CancellationException) {
                val replacedByNewerLogin = loginJob != null &&
                    loginJob !== kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
                if (!replacedByNewerLogin) {
                    loginUi.value = LoginUi.Idle
                }
                if (shouldStopForegroundServiceOnLoginAbort(
                        connectionState = session.state.value,
                        autoReconnectActive = isAutoReconnectActive(),
                        replacedByNewerLogin = replacedByNewerLogin,
                    )
                ) {
                    stopSessionForegroundService()
                }
                throw e
            } catch (e: LoginFailure) {
                // A critical-message refusal has now actually displayed the grid's message to
                // the user (LoginUi.Failed shows it) on an interactive login, so the next
                // interactive attempt for this grid may honestly assert read_critical.
                if (shouldRecordCriticalMessageSeen(isAutoReconnect = isAutoReconnect, failureCode = e.code)) {
                    criticalMessageSeenGridKey = grid.key
                }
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
                if (loginUi.value !is LoginUi.NeedsMfa) {
                    syncPowerWifiLock()
                }
                refreshActiveGrid()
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
        refreshActiveGrid()
        outboundChatQueue.clear()
        clearSessionNotifications()
        session.clearReconnectSnapshot()
        chatTranslationController.resetSessionState()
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

    fun clearRetainedChat() {
        session.clearRetainedChat()
    }

    fun dismissDisconnectNotice() {
        lastDisconnectNotice.value = null
        session.clearRetainedChat()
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
            val _ = webViewStorage.refreshStorageSnapshot()
            val _ = chatTranslationController.refreshStorageSnapshot()
            cacheOverview.value = caches.overview()
        }
    }

    @Volatile
    internal var lastCacheLimitReconfigureJob: kotlinx.coroutines.Job? = null

    internal fun applyCacheTotalLimitMbAsync(limitMb: Int): kotlinx.coroutines.Job = scope.launch(Dispatchers.IO) {
        gridCacheMutex.withLock {
            caches.setTotalLimitMb(limitMb)
            val needsStreamReset = streamingCache.streamingBytesUsed() > caches.bucketLimitBytes(CacheBucket.STREAMING)
            if (needsStreamReset) {
                withContext(Dispatchers.Main) { parcelAudio.releaseActivePlayersForCacheReset() }
            }
            try {
                streamingCache.reconfigure(
                    newRootDir = caches.rootDirectory(),
                    newStreamingLimitBytes = caches.bucketLimitBytes(CacheBucket.STREAMING),
                    newDownloadsLimitBytes = caches.bucketLimitBytes(CacheBucket.DOWNLOADS),
                    newStreamingEnabled = caches.isBucketEnabled(CacheBucket.STREAMING),
                    newDownloadsEnabled = caches.isBucketEnabled(CacheBucket.DOWNLOADS),
                )
                caches.enforceGlobalBudget()
                cacheOverview.value = caches.overview()
            } finally {
                if (needsStreamReset) {
                    withContext(Dispatchers.Main + NonCancellable) { parcelAudio.reconnectActiveStreams() }
                }
            }
        }
    }.also { lastCacheLimitReconfigureJob = it }

    fun setCacheTotalLimitMb(limitMb: Int) {
        prefs.cacheTotalLimitMb = limitMb
        val applied = prefs.cacheTotalLimitMb
        cacheTotalLimitMb.value = applied
        val _ = applyCacheTotalLimitMbAsync(applied)
    }

    /** Runs [action] while holding [gridCacheMutex] to serialize cache configuration and transitions. */
    internal suspend fun <T> withGridCacheLock(action: suspend () -> T): T = gridCacheMutex.withLock { action() }

    /** Suspends until any in-flight serialized grid cache operation releases [gridCacheMutex]. */
    internal suspend fun awaitGridCacheIdle() {
        gridCacheMutex.withLock {}
    }

    /**
     * Switch all disk and in-memory caches to [grid]'s isolated namespace before connecting to a
     * session on that grid, preventing cross-grid asset/UUID collisions and data leakage.
     */
    internal suspend fun switchActiveGridCache(
        grid: Grid,
        updateLindenSession: Boolean = grid.kind != DestinationKind.LINKPOINT_WORLD,
    ) {
        gridCacheMutex.withLock {
            switchActiveGridCacheLocked(grid, updateLindenSession = updateLindenSession)
        }
    }

    private fun reloadGridScopedPrefs(targetKey: String, gridKey: String) {
        avatarOverrides.value = prefs.loadAvatarOverrides(targetKey)
        contacts.value = prefs.loadContacts(targetKey)
        chatTranslationAutoThreadIds.value = prefs.loadChatTranslationAutoThreadIds(targetKey)
        reloadPersistedGroupChatSilence(targetKey, clearUntilRelog = true)
        val reloadedRlvaOwners = prefs.loadRlvaTrustedOwners(targetKey)
        rlvaTrustedOwners.value = reloadedRlvaOwners
        val reloadedLovenseConfig = prefs.loadLovenseConfig(targetKey)
        lovenseConfig.value = reloadedLovenseConfig
        lastSyncedMaturityRating.value = prefs.loadLastSyncedMaturityRating(targetKey)
        recentTeleportLocations.value = prefs.loadRecentTeleportLocations(gridKey)
        session.setRlvaTrustedOwners(reloadedRlvaOwners)
        session.configureLovense(reloadedLovenseConfig)
    }

    private fun clearAccountScopedState() {
        pinnedOutfitIds.value = emptySet()
        contactSetState.value = ContactSetState.EMPTY
        batchTeleportJob?.cancel()
        batchTeleportJob = null
        aoProfile.value = AoProfile()
        aoController.reset()
        aoRuntime.value = AoRuntimeState()
        assetBlacklistStore.clearAll()
        lindenLedger.reset()
    }

    private suspend fun switchActiveGridCacheLocked(
        grid: Grid,
        updateLindenSession: Boolean = grid.kind != DestinationKind.LINKPOINT_WORLD,
    ) {
        val targetKey = GridCacheKey.fromGrid(grid)
        prefs.activeGridCacheKey = targetKey
        reloadGridScopedPrefs(targetKey, grid.key)
        activeGridDisplayLabel.value = grid.label
        if (updateLindenSession) {
            session.setActiveGrid(grid)
        }
        if (!updateLindenSession) {
            clearAccountScopedState()
        }
        if (targetKey == caches.activeGridKey()) {
            activeGridCacheKey.value = targetKey
            return
        }
        outboundChatQueue.clear()
        clearSessionNotifications()
        if (updateLindenSession) {
            clearAccountScopedState()
        }
        chatTranslationController.resetSessionState()
        mcpPolicy.resetSessionState(reason = "grid_switch", clearAuditLog = true)
        mcpApprovalNotifications.cancelForSessionReset()
        withContext(Dispatchers.Main) {
            parcelAudio.release()
            webViewStorage.onGridSwitched(targetKey)
        }
        withContext(Dispatchers.IO) {
            backgroundCache.resetPendingWrites()
            clearInMemoryAssetCaches(clearStagedSoundFiles = false)
            caches.switchGrid(targetKey)
            backgroundCache.resetPendingWrites()
            val newGridRoot = caches.rootDirectory()
            inventorySoundPreview.stop()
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
        session.clearLandmarkAssetCache()
        sharedRenderPool.clear()
        activeRenderEngineRegistry.dispatchInvalidateGpuCaches(flushTextures = true, flushGeometry = true)
        streamingCache.clearMemoryCache()
        _mapTileCacheTrimSignal.value += 1L
        if (clearStagedSoundFiles) {
            inventorySoundPreview.stop()
            soundController.clearStagedSounds()
        }
    }

    fun setCacheLocationExternal(external: Boolean) {
        val effectiveExternal = external && hasExternalCacheDir
        val runningLabel =
            if (effectiveExternal) {
                "Moving cache to external storage..."
            } else {
                "Moving cache to internal storage..."
            }
        val successMessage =
            if (effectiveExternal) {
                "Moved cache to external storage."
            } else {
                "Moved cache to internal storage."
            }
        val alreadyActiveMessage =
            if (effectiveExternal) {
                "Cache is already using external storage."
            } else {
                "Cache is already using internal storage."
            }
        val _ = cacheOperationCoordinator.launchGuarded(
            runningLabel = runningLabel,
            failureFallback = "Could not move cache storage location.",
        ) {
            gridCacheMutex.withLock {
                val newRoot = resolveCacheRootPath(effectiveExternal)
                if (newRoot.absolutePath == caches.baseRootDirectory().absolutePath) {
                    val _ = caches.configureLocation(newRoot, isExternal = effectiveExternal, clearOldLocation = false)
                    prefs.cacheLocationExternal = effectiveExternal
                    val _ = runCatching { cacheOverview.value = caches.overview() }
                    return@withLock alreadyActiveMessage
                }
                withContext(Dispatchers.Main) { parcelAudio.releaseActivePlayersForCacheReset() }
                try {
                    backgroundCache.resetPendingWrites()
                    val result = caches.configureLocation(
                        newRootDir = newRoot,
                        isExternal = effectiveExternal,
                        clearOldLocation = true,
                        onTargetPrepared = {
                            streamingCache.clearStreamingCache()
                            streamingCache.clearDownloadsExtraCache()
                        },
                    )
                    prefs.cacheLocationExternal = effectiveExternal
                    val activeGridRoot = caches.rootDirectory()
                    inventorySoundPreview.stop()
                    soundController.switchCacheDirectory(File(activeGridRoot, "sound_stage"))
                    streamingCache.reconfigure(
                        newRootDir = activeGridRoot,
                        newStreamingLimitBytes = caches.bucketLimitBytes(CacheBucket.STREAMING),
                        newDownloadsLimitBytes = caches.bucketLimitBytes(CacheBucket.DOWNLOADS),
                        newStreamingEnabled = caches.isBucketEnabled(CacheBucket.STREAMING),
                        newDownloadsEnabled = caches.isBucketEnabled(CacheBucket.DOWNLOADS),
                    )
                    if (result.cleanupWarnings.isEmpty()) {
                        successMessage
                    } else {
                        "$successMessage (${result.cleanupWarnings.joinToString("; ")})"
                    }
                } finally {
                    val _ = runCatching { cacheOverview.value = caches.overview() }
                    withContext(Dispatchers.Main + NonCancellable) { parcelAudio.reconnectActiveStreams() }
                }
            }
        }
    }

    fun setCacheBucketEnabled(bucket: CacheBucket, enabled: Boolean) {
        prefs.setCacheBucketEnabled(bucket, enabled)
        scope.launch(Dispatchers.IO) {
            gridCacheMutex.withLock {
                val needsStreamReset = bucket == CacheBucket.STREAMING && !enabled
                if (needsStreamReset) {
                    withContext(Dispatchers.Main) { parcelAudio.releaseActivePlayersForCacheReset() }
                }
                try {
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
                } finally {
                    if (needsStreamReset) {
                        withContext(Dispatchers.Main + NonCancellable) { parcelAudio.reconnectActiveStreams() }
                    }
                }
            }
        }
    }

    fun clearCacheBucket(bucket: CacheBucket) {
        val targetKey = activeGridCacheKey.value
        val _ = cacheOperationCoordinator.launchGuarded(
            runningLabel = "Clearing ${bucket.label} cache...",
            failureFallback = "Could not clear ${bucket.label} cache.",
        ) {
            gridCacheMutex.withLock {
                if (targetKey != caches.activeGridKey()) {
                    return@withLock "Skipped ${bucket.label} cache clear (active grid changed)."
                }
                val needsStreamReset = bucket == CacheBucket.STREAMING
                if (needsStreamReset) {
                    withContext(Dispatchers.Main) { parcelAudio.releaseActivePlayersForCacheReset() }
                }
                try {
                    backgroundCache.resetPendingWrites()
                    when (bucket) {
                        CacheBucket.SOUNDS -> {
                            inventorySoundPreview.stop()
                            sounds.clear()
                            soundController.clearStagedSounds()
                        }

                        CacheBucket.TEXTURES -> {
                            textures.clear()
                            sharedRenderPool.clear()
                            activeRenderEngineRegistry.dispatchInvalidateGpuCaches(flushTextures = true, flushGeometry = false)
                        }

                        CacheBucket.MESHES_ASSETS -> {
                            meshes.clear()
                            sculpts.clear()
                            animations.clear()
                            session.settingsAssets.clear()
                            session.clearLandmarkAssetCache()
                            sharedRenderPool.clear()
                            activeRenderEngineRegistry.dispatchInvalidateGpuCaches(flushTextures = false, flushGeometry = true)
                        }

                        CacheBucket.GLTF_ASSETS -> {
                            materials.clear()
                            legacyMaterials.clear()
                        }

                        CacheBucket.DOWNLOADS -> {
                            streamingCache.clearMemoryCache()
                            _mapTileCacheTrimSignal.value += 1L
                        }

                        CacheBucket.STREAMING -> Unit
                    }
                    caches.clearBucket(bucket)
                    "Cleared ${bucket.label} cache."
                } finally {
                    val _ = runCatching { cacheOverview.value = caches.overview() }
                    if (needsStreamReset) {
                        withContext(Dispatchers.Main + NonCancellable) { parcelAudio.reconnectActiveStreams() }
                    }
                }
            }
        }
    }

    /** Clear all cache buckets and ephemeral session caches for the currently active grid only, leaving other grids intact. */
    fun clearAllCaches() {
        val targetKey = activeGridCacheKey.value
        val gridLabel = activeGridDisplayLabel.value
        val _ = cacheOperationCoordinator.launchGuarded(
            runningLabel = "Clearing $gridLabel cache...",
            failureFallback = "Could not clear $gridLabel cache.",
        ) {
            gridCacheMutex.withLock {
                clearGridCacheLocked(targetKey)
            }
            "Cleared $gridLabel cache."
        }
    }

    private suspend fun clearActiveGridCachesLocked() {
        val activeKey = caches.activeGridKey()
        withContext(Dispatchers.Main) {
            parcelAudio.releaseActivePlayersForCacheReset()
        }
        try {
            withContext(Dispatchers.Main) {
                webViewStorage.clearGridStorage(activeKey)
            }
            backgroundCache.resetPendingWrites()
            clearInMemoryAssetCaches(clearStagedSoundFiles = true)
            chatTranslationController.resetSessionState()
            caches.clearAll()
            prefs.clearGridSessionCaches(activeKey)
            recentTeleportLocations.value = prefs.loadRecentTeleportLocations(prefs.gridKey)
            lastSyncedMaturityRating.value = prefs.loadLastSyncedMaturityRating(activeKey)
            cachedFavoritesRevision.value += 1L
        } finally {
            val _ = runCatching { val _ = webViewStorage.refreshStorageSnapshot() }
            val _ = runCatching { cacheOverview.value = caches.overview() }
            withContext(Dispatchers.Main + NonCancellable) { parcelAudio.reconnectActiveStreams() }
        }
    }

    /** Clear cached data and ephemeral session caches across ALL grids (active + inactive grids + any legacy un-namespaced caches). */
    fun clearAllGridCaches() {
        val _ = cacheOperationCoordinator.launchGuarded(
            runningLabel = "Clearing all grid caches...",
            failureFallback = "Could not clear all grid caches.",
        ) {
            gridCacheMutex.withLock {
                withContext(Dispatchers.Main) {
                    parcelAudio.releaseActivePlayersForCacheReset()
                }
                try {
                    withContext(Dispatchers.Main) {
                        webViewStorage.clearAllGridsStorage()
                    }
                    backgroundCache.resetPendingWrites()
                    clearInMemoryAssetCaches(clearStagedSoundFiles = true)
                    chatTranslationController.resetSessionState()
                    caches.clearAllGrids()
                    prefs.clearAllGridSessionCaches()
                    val _ = chatTranslationController.clearNonTargetLanguagePacks()
                    recentTeleportLocations.value = emptyList()
                    lastSyncedMaturityRating.value = ""
                    cachedFavoritesRevision.value += 1L
                    "Cleared all grid caches."
                } finally {
                    val _ = runCatching { val _ = webViewStorage.refreshStorageSnapshot() }
                    val _ = runCatching { cacheOverview.value = caches.overview() }
                    withContext(Dispatchers.Main + NonCancellable) { parcelAudio.reconnectActiveStreams() }
                }
            }
        }
    }

    /**
     * Clear cached data and ephemeral session caches for a single grid identified by [gridKey].
     * Evaluates [AssetCacheManager.activeGridKey] inside [Dispatchers.IO] under [gridCacheMutex]
     * so UI callers never block on `AssetCacheManager.lock` and active-grid checks never race with
     * concurrent grid switches: clears the active grid via [clearActiveGridCachesLocked] when
     * [gridKey] matches the active grid, or deletes only the inactive grid directory, its WebView
     * profile, and its session caches without disturbing active caches or media otherwise.
     */
    fun clearGridCache(gridKey: String) {
        val targetKey = GridCacheKey.sanitize(gridKey)
        val gridLabel = resolveGridDisplayLabel(targetKey)
        if (!cacheOperationCoordinator.tryBegin("Clearing $gridLabel cache...")) return
        val job = scope.launch(Dispatchers.IO) {
            cacheOperationCoordinator.runAcquired(failureFallback = "Could not clear $gridLabel cache.") {
                gridCacheMutex.withLock {
                    clearGridCacheLocked(targetKey)
                }
                "Cleared $gridLabel cache."
            }
        }
        cacheOperationCoordinator.bindCompletion(job)
    }

    private suspend fun clearGridCacheLocked(targetKey: String) {
        if (targetKey == caches.activeGridKey()) {
            clearActiveGridCachesLocked()
            return
        }
        try {
            withContext(Dispatchers.Main) {
                webViewStorage.clearGridStorage(targetKey)
            }
            caches.clearGrid(targetKey)
            prefs.clearGridSessionCaches(targetKey)
        } finally {
            val _ = runCatching { val _ = webViewStorage.refreshStorageSnapshot() }
            val _ = runCatching { cacheOverview.value = caches.overview() }
        }
    }

    /**
     * Resolve a human-readable display label for a per-grid cache directory key, matching built-in
     * presets and saved [customGrids] before falling back to [gridKey].
     */
    fun resolveGridDisplayLabel(gridKey: String): String = resolveGridCacheDisplayLabel(gridKey, customGrids.value)

    fun setCacheAutoPurgeEnabled(enabled: Boolean) {
        prefs.cacheAutoPurgeEnabled = enabled
        cacheAutoPurgeEnabled.value = enabled
        scope.launch(Dispatchers.IO) {
            gridCacheMutex.withLock {
                caches.setDiskSpacePolicy(
                    caches.diskSpacePolicy().copy(autoPurgeEnabled = enabled),
                )
                if (enabled) {
                    val _ = backgroundCache.runMaintenanceNowLocked(forceSweep = false)
                } else {
                    cacheOverview.value = caches.overview()
                }
            }
        }
    }

    fun setCacheMinFreeDiskMb(minFreeMb: Int) {
        prefs.cacheMinFreeDiskMb = minFreeMb
        val applied = prefs.cacheMinFreeDiskMb
        cacheMinFreeDiskMb.value = applied
        scope.launch(Dispatchers.IO) {
            gridCacheMutex.withLock {
                caches.setDiskSpacePolicy(
                    caches.diskSpacePolicy().copy(
                        minFreeDiskBytes = applied.toLong() * AssetCacheManager.BYTES_PER_MIB,
                    ),
                )
                val _ = backgroundCache.runMaintenanceNowLocked(forceSweep = false)
            }
        }
    }

    fun runBackgroundCacheMaintenanceNow() {
        val _ = cacheOperationCoordinator.launchGuarded(
            runningLabel = "Purging older cached assets...",
            failureFallback = "Could not purge older cached assets.",
        ) {
            gridCacheMutex.withLock {
                try {
                    val summary = backgroundCache.runMaintenanceNowLocked(forceSweep = true)
                    if (summary.filesRemoved > 0) {
                        "Purged ${summary.filesRemoved} older cached file(s) (${AssetCacheManager.formatBytes(summary.bytesFreed)})."
                    } else {
                        "Cache maintenance complete."
                    }
                } finally {
                    val _ = runCatching { cacheOverview.value = caches.overview() }
                }
            }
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

    private fun isAutoReconnectActive(): Boolean = isAutoReconnectStateActive(autoReconnectState.value)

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
                        isAutoReconnect = true,
                    )
                    awaitReconnectAttempt(
                        userWantsConnected = _userWantsConnected,
                        connectionState = session.state,
                        loginUiState = loginUi,
                        onNeedsMfa = {
                            val drainedIds = outboundChatQueue.drainAll().map { it.clientId }
                            stopViewerService()
                            backgroundNotifications.failTrackedDirectRepliesAfter(drainedIds) {
                                clearSessionNotifications()
                            }
                            session.clearReconnectSnapshot()
                            chatTranslationController.resetSessionState()
                        },
                        onPermanentFailure = {
                            val drainedIds = outboundChatQueue.drainAll().map { it.clientId }
                            stopViewerService()
                            backgroundNotifications.failTrackedDirectRepliesAfter(drainedIds) {
                                clearSessionNotifications()
                            }
                            session.clearReconnectSnapshot()
                            chatTranslationController.resetSessionState()
                        },
                        onTimeoutCleanup = {
                            loginJob?.cancel()
                            loginJob = null
                            session.cancelConnection(preserveReconnectState = true)
                            loginUi.value = LoginUi.Idle
                        },
                    )
                }
            },
            onExhausted = { attempts ->
                bugReporter.recordBreadcrumb("session", "Auto-reconnect gave up after $attempts attempts")
                val drainedIds = outboundChatQueue.drainAll().map { it.clientId }
                if (session.state.value == ConnectionState.DISCONNECTED) {
                    stopViewerService()
                }
                backgroundNotifications.failTrackedDirectRepliesAfter(drainedIds) {
                    clearSessionNotifications()
                }
                session.clearReconnectSnapshot()
                chatTranslationController.resetSessionState()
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
            openMcpControlCenter = {
                if (session.state.value == ConnectionState.DISCONNECTED) {
                    requestAppNavigation(startupOverlay = "MCP_AGENT")
                } else {
                    requestAppNavigation(tab = "MORE", moreScreen = "MCP_AGENT")
                }
            },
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
        scope.launch(Dispatchers.IO) {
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
                val legacyAccount = legacyActiveAccountKey()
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
                                legacyAccountKey = legacyAccount,
                            )
                        }
                    }
                    backgroundNotifications.onIncomingGroupNotice(notice)
                }
            }
        }
    }

    /**
     * Routes live [app.linkpoint.core.model.RadarPresenceEvent] transitions into Local Chat system
     * notices, non-modal floating toasts, and optional background notifications while enforcing
     * zone toggles, mute lists, RLVa `canShowNames()`/`canShowLocation()`, and Do Not Disturb.
     */
    private fun startRadarPresenceAlertRouting() {
        val _ = scope.launch {
            session.radarPresenceEvents.collect { event ->
                if (RadarAlertFormatter.shouldSuppress(
                        event = event,
                        mutedIds = session.mutedIds.value,
                        chatRangeEnabled = radarAlertChatRange.value,
                        drawDistanceEnabled = radarAlertDrawDistance.value,
                        regionEnabled = radarAlertRegion.value,
                    )
                ) {
                    return@collect
                }
                val rlvaActive = rlvaEnabled.value
                val canShowNames = !rlvaActive || session.rlva.canShowNames()
                val canShowLocation = !rlvaActive || session.rlva.canShowLocation()
                val strings = RadarAlertStrings.fromContext(app)
                val message = RadarAlertFormatter.formatMessage(
                    event = event,
                    canShowNames = canShowNames,
                    canShowLocation = canShowLocation,
                    strings = strings,
                )
                if (radarAlertLocalChat.value) {
                    session.appendSystemMessage(message)
                }
                if (radarAlertToast.value && appInForeground.value && !session.doNotDisturb.value) {
                    notificationPresentation.enqueueRadarAlertToast(
                        NotificationRecord(
                            id = "radar_${event.avatarId}_${event.zone}_${event.transition}_${event.timestampMs}",
                            category = NotificationCategory.ALERTS,
                            kind = NotificationKind.SIMULATOR_ALERT,
                            title = strings.title,
                            body = message,
                            timestampMs = event.timestampMs,
                            modal = false,
                            senderId = event.avatarId.toString(),
                        ),
                    )
                }
                if (notifyRadarAlerts.value && !appInForeground.value && !session.doNotDisturb.value) {
                    val alertKey = "radar:${event.avatarId}:${event.zone}:${event.transition}:${event.timestampMs}"
                    backgroundNotifications.onRadarPresenceAlert(
                        alertKey = alertKey,
                        summaryLine = message,
                        timestampMs = event.timestampMs,
                    )
                }
            }
        }
    }

    private fun clearSessionTransientState(userInitiated: Boolean) {
        if (userInitiated) {
            userInitiatedLogout = true
            lastDisconnectNotice.value = null
            chatDrafts.clearAll()
            dismissedImThreads.clearAll()
            pendingInboundTextShare.value = null
        }
        quickRoutineRunner.stop("Session ended")
        mcpPolicy.resetSessionState(
            reason = if (userInitiated) "session_logout_or_switch" else "session_reset",
            clearAuditLog = true,
        )
        mcpApprovalNotifications.cancelForSessionReset()
        outboundChatQueue.clear()
        activeBeacon.value = null
        focusCameraTarget.value = null
        clearDiagnosticOverlays()
        paymentTarget.value = null
        profileTarget.value = null
        imTarget.value = null
        inventoryShareTarget.value = null
        inventoryShareFeedback.value = null
        pendingInventoryReveal.value = null
        abuseReportTarget.value = null
        groupTarget.value = null
        conferenceTarget.value = null
        groupNoticeTarget.value = null
        peopleHubTab.value = null
        pendingTeleportPrompt.value = null
        pendingMapDestination.value = null
        pendingChatCommandPrompt.value = null
        pendingEepEditorSettingsItem.value = null
        pendingOpenEepEditor.value = false
        lastCapturedSnapshot.value = null
        groupInspectorJob?.cancel()
        groupInspectorState.value = null
        parcelInspectorJob?.cancel()
        parcelInspectorState.value = null
        notificationDrawerOpen.value = false
        placesDrawerOpen.value = false
        clearAccountScopedState()
        clearUntilRelogGroupSnoozes()
        pendingMapRegionQuery.value = null
        clearSessionNotifications()
        privacyShieldController.resetTransientNotices()
        chatTranslationController.resetSessionState()
        silencedIncomingCallId.value = null
        incomingCallRingtone.stop()
        VoiceCallNotifications.dismissIncomingCall(app)
        subViews.reset()
        buildTransformClipboard.value = BuildTransformClipboard()
        appearanceDraft.reset(selfId = null, appearance = null)
    }

    private fun clearSessionNotifications() {
        notificationPresentation.reset()
        backgroundNotifications.cancelAllBackgroundNotifications()
    }

    fun logout() {
        userWantsConnected = false
        retainedGrid = null
        retainedSecret = ""
        retainedRemember = false
        autoReconnectController.cancel()
        loginJob?.cancel()
        loginJob = null
        loginUi.value = LoginUi.Idle
        refreshActiveGrid()
        session.clearRetainedChat()
        clearSessionTransientState(userInitiated = true)
        voiceLiveCaptions.resetForDisconnect()
        scope.launch {
            withContext(Dispatchers.Main) {
                parcelAudio.releaseMediaSession()
                ViewerService.syncMediaNotification(
                    context = app,
                    mediaSession = null,
                    metadata = null,
                    isPlaying = false,
                    masterMuted = false,
                )
            }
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

    /** Target resident for [app.linkpoint.viewer.ui.InventorySharePickerSheet]. */
    data class InventoryShareTarget(
        val recipientId: UUID,
        val recipientName: String,
    )

    /** Status feedback emitted after an inventory share attempt completes. */
    data class InventoryShareFeedback(
        val recipientId: UUID,
        val message: String,
        val isError: Boolean = false,
        val seq: Long = 0L,
    )

    /**
     * Open the shared inventory share picker sheet targeting [recipientId] when connected to a
     * simulator and targeting another resident (never self or `NULL_UUID`).
     */
    fun openInventorySharePicker(recipientId: UUID, recipientName: String) {
        if (session.state.value != ConnectionState.CONNECTED) return
        if (recipientId == Messages.NULL_UUID || recipientId == session.selfId) return
        val resolvedName = recipientName.ifBlank { session.knownName(recipientId) ?: "Resident" }
        inventoryShareTarget.value = InventoryShareTarget(
            recipientId = recipientId,
            recipientName = resolvedName,
        )
    }

    fun dismissInventorySharePicker() {
        inventoryShareTarget.value = null
    }

    fun reportInventoryShareFeedback(
        recipientId: UUID,
        message: String,
        isError: Boolean = false,
    ) {
        inventoryShareFeedbackSeq += 1L
        inventoryShareFeedback.value = InventoryShareFeedback(
            recipientId = recipientId,
            message = message,
            isError = isError,
            seq = inventoryShareFeedbackSeq,
        )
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

    /**
     * Sync a new account maturity rating with the connected grid and persist the confirmed
     * server value in [Prefs] for non-authoritative offline display.
     */
    suspend fun updateAccountMaturity(
        target: app.linkpoint.core.model.MaturityRating,
    ): Result<app.linkpoint.core.model.MaturityRating> = session.updateAccountMaturity(target).onSuccess { confirmed ->
        prefs.lastSyncedMaturityRating = confirmed.code
        lastSyncedMaturityRating.value = confirmed.code
    }

    /**
     * Raise the account's maturity rating to its server-permitted maximum and automatically
     * retry the blocked teleport once the simulator confirms the update.
     */
    fun raiseAccountMaturityAndRetryTeleport() {
        val state = session.accountMaturity.value
        val target = state.maxAllowed ?: return
        if (!state.canRaise) return
        scope.launch {
            val result = updateAccountMaturity(target)
            if (result.isSuccess) {
                session.retryTeleport()
            }
        }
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

    /** Resolve [parcelId] via `ParcelInfoRequest` and teleport to it on [scope] when connected. */
    fun teleportToParcel(parcelId: UUID) {
        if (session.state.value != ConnectionState.CONNECTED) return
        scope.launch {
            try {
                val _ = session.teleportToParcel(parcelId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Session notices report teleport failures to the user.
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

    /** Route a decoded `ScriptTeleportRequest` (`Low 195`) event to the World Map without auto-teleporting. */
    internal fun handleScriptTeleportRequest(request: app.linkpoint.core.model.ScriptTeleportRequestEvent) {
        openLocationOnMap(request.toSlurlDestination())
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
                retainedGrid = null
                resolvedGridKey?.let {
                    prefs.gridKey = it
                }
                refreshActiveGrid()
                prefs.startLocation = destination.toStartLocationUri()
                pendingLoginDestination.value = destination
            }

            override fun onConfirmTeleport(destination: SlurlDestination) {
                pendingTeleportPrompt.value = destination
            }

            override fun onOpenWorldMap(destination: SlurlDestination) {
                openLocationOnMap(destination)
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

    private fun cleanupStagedPendingUpload(upload: PendingInboundUpload?) {
        when (upload) {
            is PendingInboundUpload.StagedImage -> {
                val _ = runCatching { java.io.File(upload.filePath).delete() }
            }

            is PendingInboundUpload.StagedImageBatch -> {
                val _ = InboundShareStager.deleteBatchDirectory(upload.batchDirPath)
            }

            else -> Unit
        }
    }

    /** Routes a staged inbound `ACTION_SEND` image to `AssetUploadScreen` (or queues until login). */
    fun handleInboundSharedImage(
        filePath: String,
        displayName: String,
        sourceAppLabel: String? = null,
    ) {
        bugReporter.recordBreadcrumb("share", "Inbound shared image queued: $displayName")
        cleanupStagedPendingUpload(pendingInboundUpload.value)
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

    /** Routes a staged inbound `ACTION_SEND_MULTIPLE` image batch to `AssetUploadScreen` (or queues until login). */
    fun handleInboundSharedImageBatch(
        batchDirPath: String,
        items: List<PendingInboundUpload.StagedImageItem>,
        sourceAppLabel: String? = null,
    ) {
        if (items.isEmpty()) return
        bugReporter.recordBreadcrumb("share", "Inbound shared image batch queued: ${items.size} items")
        cleanupStagedPendingUpload(pendingInboundUpload.value)
        pendingInboundUpload.value =
            PendingInboundUpload.StagedImageBatch(
                batchDirPath = batchDirPath,
                items = items,
                sourceAppLabel = sourceAppLabel,
            )
        if (session.state.value == ConnectionState.CONNECTED) {
            requestAppNavigation(tab = "MORE", moreScreen = "ASSET_UPLOAD")
        }
    }

    /**
     * Queues non-SLURL inbound `ACTION_SEND` plain text for the in-app destination sheet
     * (or holds it until sign-in when disconnected).
     */
    fun handleInboundSharedText(
        text: String,
        subject: String? = null,
        sourceAppLabel: String? = null,
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        bugReporter.recordBreadcrumb("share", "Inbound shared text queued for destination sheet")
        pendingInboundTextShare.value =
            PendingInboundTextShare(
                text = clean,
                subject = subject,
                sourceAppLabel = sourceAppLabel,
                directShareTarget = null,
            )
    }

    /**
     * Routes Direct Share plain text directly into the target IM or Group Chat composer via
     * [ChatDraftStore] (pre-filling without auto-sending), or queues until sign-in.
     */
    fun handleDirectShareText(
        target: DirectShareTarget,
        text: String,
        subject: String? = null,
        sourceAppLabel: String? = null,
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        bugReporter.recordBreadcrumb("share", "Direct Share text routed to $target")
        if (session.state.value == ConnectionState.CONNECTED) {
            applyDirectShareText(target = target, text = clean)
        } else {
            pendingInboundTextShare.value =
                PendingInboundTextShare(
                    text = clean,
                    subject = subject,
                    sourceAppLabel = sourceAppLabel,
                    directShareTarget = target,
                )
        }
    }

    private fun applyDirectShareText(
        target: DirectShareTarget,
        text: String,
    ) {
        when (target) {
            is DirectShareTarget.PrivateIm -> {
                val label = session.knownName(target.peerId)?.takeIf { it.isNotBlank() } ?: "Resident"
                chatDrafts.setDraft(ChatDraftKey.Im(target.peerId), text)
                imTarget.value = target.peerId to label
                requestAppNavigation(tab = "CHAT")
            }

            is DirectShareTarget.GroupChat -> {
                val label = session.groups.value.firstOrNull { it.id == target.groupId }?.name?.takeIf { it.isNotBlank() }
                    ?: "Group"
                chatDrafts.setDraft(ChatDraftKey.Group(target.groupId), text)
                groupTarget.value = target.groupId to label
                requestAppNavigation(tab = "CHAT")
            }
        }
    }

    fun routePendingShareToLocalChat() {
        val share = pendingInboundTextShare.value ?: return
        pendingInboundTextShare.value = null
        chatDrafts.setDraft(ChatDraftKey.Local, share.text)
        chatTabTarget.value = (++chatNavSeq) to 0
        requestAppNavigation(tab = "CHAT")
    }

    fun routePendingShareToIm(
        peerId: UUID,
        displayName: String,
    ) {
        val share = pendingInboundTextShare.value ?: return
        pendingInboundTextShare.value = null
        chatDrafts.setDraft(ChatDraftKey.Im(peerId), share.text)
        imTarget.value = peerId to displayName
        requestAppNavigation(tab = "CHAT")
    }

    fun routePendingShareToGroup(
        groupId: UUID,
        groupName: String,
    ) {
        val share = pendingInboundTextShare.value ?: return
        pendingInboundTextShare.value = null
        chatDrafts.setDraft(ChatDraftKey.Group(groupId), share.text)
        groupTarget.value = groupId to groupName
        requestAppNavigation(tab = "CHAT")
    }

    fun routePendingShareToNotecard() {
        val share = pendingInboundTextShare.value ?: return
        pendingInboundTextShare.value = null
        cleanupStagedPendingUpload(pendingInboundUpload.value)
        pendingInboundUpload.value =
            PendingInboundUpload.SharedText(
                text = share.text,
                subject = share.subject,
            )
        if (session.state.value == ConnectionState.CONNECTED) {
            requestAppNavigation(tab = "MORE", moreScreen = "ASSET_UPLOAD")
        }
    }

    fun dismissPendingInboundTextShare() {
        pendingInboundTextShare.value = null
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
        cleanupStagedPendingUpload(pendingInboundUpload.value)
        pendingInboundUpload.value = null
        pendingInboundTextShare.value = null
        pendingShortcutAction.value = null
    }

    private fun flushPendingInboundActionsOnConnect() {
        val pendingText = pendingInboundTextShare.value
        val directTarget = pendingText?.directShareTarget
        if (pendingText != null && directTarget != null) {
            pendingInboundTextShare.value = null
            applyDirectShareText(target = directTarget, text = pendingText.text)
        }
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

    /**
     * Returns `true` when the session is actively reconnecting (transient UDP circuit recovery or
     * auto-reconnect handover) so outbound text chat and IMs should be queued instead of rejected.
     */
    fun canQueueOutboundChat(): Boolean {
        val state = session.state.value
        if (state == ConnectionState.RECONNECTING || state == ConnectionState.CONNECTING) return true
        return state != ConnectionState.CONNECTED &&
            state != ConnectionState.LOGGING_OUT &&
            isAutoReconnectActive()
    }

    internal fun activeChatSessionGridKey(): String? = OutboundChatQueue.normalizeGridKey(
        activeSessionGridKey.takeIf { it.isNotBlank() } ?: retainedGrid?.key ?: prefs.gridKey,
    )

    internal fun activeDirectReplySessionScope(): ChatSessionScope? {
        val state = session.state.value
        val sessionLiveOrReconnecting = state == ConnectionState.CONNECTED || canQueueOutboundChat()
        if (!sessionLiveOrReconnecting) return null
        return ChatSessionScope.ofOrNull(
            gridKey = activeChatSessionGridKey(),
            accountId = session.selfId,
        )
    }

    /** Enqueues a 1:1 IM into [outboundChatQueue] while reconnecting. */
    fun enqueuePrivateIm(
        peerId: UUID,
        text: String,
        peerName: String? = null,
        sessionId: UUID? = null,
    ): QueuedChatMessage? {
        val gridKey = activeChatSessionGridKey() ?: return null
        val accountId = session.selfId ?: return null
        return outboundChatQueue.enqueue(
            target = OutboundChatTarget.PrivateIm(
                peerId = peerId,
                peerName = peerName?.takeIf { it.isNotBlank() },
                sessionId = sessionId,
            ),
            text = text,
            gridKey = gridKey,
            accountId = accountId,
        )
    }

    /** Enqueues a group chat message into [outboundChatQueue] while reconnecting. */
    fun enqueueGroupChat(
        groupId: UUID,
        text: String,
        groupName: String? = null,
    ): QueuedChatMessage? {
        val gridKey = activeChatSessionGridKey() ?: return null
        val accountId = session.selfId ?: return null
        return outboundChatQueue.enqueue(
            target = OutboundChatTarget.GroupChat(
                groupId = groupId,
                groupName = groupName?.takeIf { it.isNotBlank() },
            ),
            text = text,
            gridKey = gridKey,
            accountId = accountId,
        )
    }

    /** Enqueues a local chat message tagged with the current/last-known region name. */
    fun enqueueLocalChat(
        text: String,
        chatType: Int = 1,
        channel: Int = 0,
    ): QueuedChatMessage? {
        val gridKey = activeChatSessionGridKey() ?: return null
        val accountId = session.selfId ?: return null
        return outboundChatQueue.enqueue(
            target = OutboundChatTarget.LocalChat(
                chatType = chatType,
                channel = channel,
                regionName = session.region.value?.name?.takeIf { it.isNotBlank() } ?: lastKnownRegionName,
            ),
            text = text,
            gridKey = gridKey,
            accountId = accountId,
        )
    }

    /** Cancels a pending or failed queued chat message by [clientId] before delivery. */
    fun cancelQueuedChatMessage(clientId: String): Boolean {
        val removed = outboundChatQueue.cancel(clientId)
        if (removed) {
            backgroundNotifications.onQueuedDirectReplyCancelled(clientId)
        }
        return removed
    }

    /** Prunes expired queued messages and alerts the user for any expired inline direct replies. */
    internal fun pruneExpiredOutboundChat(): List<QueuedChatMessage> {
        val expired = outboundChatQueue.pruneExpired()
        if (expired.isNotEmpty()) {
            backgroundNotifications.onQueuedDirectRepliesExpired(expired.map { it.clientId })
        }
        return expired
    }

    /** Flushes queued outbound chat and IM messages once in strict FIFO order on reconnect. */
    internal fun flushOutboundChatQueueOnConnect(): OutboundChatFlushReport {
        val currentRegionName = session.region.value?.name?.takeIf { it.isNotBlank() }
        val currentGridKey = activeChatSessionGridKey()
        val currentAccountId = session.selfId
        val report = outboundChatQueue.flush(
            currentRegionName = currentRegionName,
            currentGridKey = currentGridKey,
            currentAccountId = currentAccountId,
            isStillConnected = { session.state.value == ConnectionState.CONNECTED },
            isItemReady = { queued ->
                queued.target !is OutboundChatTarget.GroupChat || session.capabilitiesSettled.value
            },
        ) { queued ->
            when (val target = queued.target) {
                is OutboundChatTarget.PrivateIm -> {
                    session.sendInstantMessage(
                        toId = target.peerId,
                        text = queued.text,
                        peerName = target.peerName,
                    )
                }

                is OutboundChatTarget.GroupChat -> {
                    session.sendGroupChat(
                        groupId = target.groupId,
                        text = queued.text,
                    )
                }

                is OutboundChatTarget.LocalChat -> {
                    session.sendChat(
                        text = queued.text,
                        chatType = target.chatType,
                        channel = target.channel,
                    )
                }
            }
        }
        backgroundNotifications.onOutboundChatFlushed(report)
        return report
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
        if (session.state.value != ConnectionState.CONNECTED) return
        if (rlvaEnabled.value && !session.rlva.canTeleportLocation()) return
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
        if (customTheme.value != null || prefs.customThemeJson.isNotBlank()) {
            prefs.customThemeJson = ""
            customTheme.value = null
        }
        layoutPackController.updatePalette(resolved)
    }

    /** Updates the in-memory custom theme immediately for live preview across the app. */
    fun setCustomThemePreview(theme: CustomTheme?) {
        customTheme.value = theme?.copy(
            version = CustomThemeCodec.SCHEMA_VERSION,
            active = true,
            name = theme.name.take(CustomThemeCodec.MAX_THEME_NAME_LENGTH),
        )
    }

    /** Reverts any unsaved in-memory custom theme preview back to the last persisted theme. */
    fun discardCustomThemePreview() {
        customTheme.value = CustomThemeCodec.parsePersistedOrNull(prefs.customThemeJson)
    }

    /** Persists [theme] to [Prefs] as version 1 JSON and activates it immediately. */
    fun saveCustomTheme(theme: CustomTheme) {
        val normalized = theme.copy(
            version = CustomThemeCodec.SCHEMA_VERSION,
            active = true,
            name = CustomThemeCodec.normalizeThemeName(theme.name),
        )
        prefs.customThemeJson = CustomThemeCodec.toJsonString(normalized, pretty = false)
        customTheme.value = normalized
    }

    /**
     * Validates and imports a version 1 custom theme JSON string.
     * Fails closed on invalid/oversized/unsupported payloads, leaving the active theme intact.
     */
    fun importCustomThemeJson(json: String): ThemeValidationResult {
        val validation = CustomThemeCodec.validateThemeJson(json)
        if (validation.valid && validation.theme != null) {
            saveCustomTheme(validation.theme)
        }
        return validation
    }

    /** Clears any active custom theme override and restores the selected base palette. */
    fun resetCustomTheme() {
        prefs.customThemeJson = ""
        customTheme.value = null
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

    fun setLargeTypeEnabled(enabled: Boolean) {
        prefs.largeTypeEnabled = enabled
        largeTypeEnabled.value = enabled
    }

    fun setAppLanguage(tag: String) {
        val normalized = AppLocaleController.writeStoredTag(prefs, tag)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            prefs.appLocaleMigratedToPlatform = true
        }
        appLanguageTag.value = normalized
        AppLocaleController.applyAppLocaleAndRefresh(app, normalized)
    }

    internal fun syncAppLanguageTagFromPlatform(tag: String) {
        appLanguageTag.value = AppLocaleController.normalizeStoredTag(tag)
    }

    fun refreshParcelAudioLocale() {
        parcelAudio.refreshLocale()
        parcelAudioLocaleRefresh.value += 1
    }

    fun refreshVoiceLiveCaptionsLocale() {
        voiceLiveCaptions.refreshLocale()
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

    fun setPrivacyShieldManualEnabled(enabled: Boolean) {
        privacyShieldController.setManualEnabled(enabled)
    }

    fun togglePrivacyShieldManual(): Boolean = privacyShieldController.toggleManualEnabled()

    fun onScreenRecordingStateChanged(recordingVisible: Boolean) {
        privacyShieldController.onScreenRecordingStateChanged(recordingVisible)
    }

    fun onScreenCaptured() {
        privacyShieldController.onScreenCaptured()
    }

    fun dismissPrivacyShieldScreenshotNotice() {
        privacyShieldController.dismissScreenshotNotice()
    }

    internal fun syncPrivacyShieldFromPrefs() {
        privacyShieldController.syncFromPersistedManualEnabled(prefs.privacyShieldManualEnabled)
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

    internal fun applyRenderMemoryBudget(requestedVramMb: Int) {
        val profile = MemoryBudgetProfile.forAndroidContext(
            context = app,
            vramBudgetMb = requestedVramMb,
        )
        memoryBudgetProfile = profile
        sharedRenderPool.applyBudgetProfile(profile)
        meshes.updateCacheLimits(
            maxRawCacheBytes = profile.meshRawCacheBytes,
            maxDecodedEntries = profile.meshDecodedCacheEntries,
            maxDecodedCacheBytes = profile.meshDecodedCacheBytes,
        )
        materials.updateCacheLimits(profile.materialCacheBytes)
        sculpts.updateCacheLimits(profile.sculptCacheBytes)
        textures.updateCacheLimits(
            maxDecodedCacheBytes = minOf(
                profile.textureDecodedCacheBytes,
                textureMemoryTier.maxDecodedCacheBytes,
            ),
            maxMipCacheBytes = minOf(
                profile.textureMipCacheBytes,
                textureMemoryTier.maxMipCacheBytes,
            ),
            maxStagedRawBytes = profile.textureStagedRawBytes,
        )
        legacyMaterials.updateCacheLimits(profile.legacyMaterialCacheEntries)
        animations.updateCacheLimits(profile.animCacheBytes)
        sounds.updateCacheLimits(profile.soundRawCacheBytes)
        soundController.updateCacheLimits(profile.soundPcmCacheBytes)
        backgroundCache.updateCacheLimits(profile.backgroundPendingWriteBytes)
        streamingCache.updateCacheLimits(profile.coilMemoryCacheBytes)
    }

    fun setVramBudgetMb(mb: Int) {
        prefs.vramBudgetMb = mb
        vramBudgetMb.value = prefs.vramBudgetMb
        applyRenderMemoryBudget(prefs.vramBudgetMb)
    }

    internal fun applyRuntimeMaxTextureDimension(dimension: Int) {
        val prev = textures.maxDimension
        textures.updateMaxDimension(dimension)
        val current = textures.maxDimension
        val _ = sharedRenderPool.onMaxTextureDimensionChanged(prev, current)
        if (prev != current) {
            val _ = activeRenderEngineRegistry.dispatchInvalidateGpuCaches(
                flushTextures = true,
                flushGeometry = false,
            )
        }
    }

    internal fun applyMaxTextureDimension(dimension: Int) {
        val ceiling = minOf(
            TextureFetcher.MAX_SUPPORTED_DIMENSION,
            textures.tierMaxDimension,
            textures.hardwareMaxDimension,
        )
        maxTextureDimension.value = dimension.coerceIn(
            TextureFetcher.MIN_PRELOAD_MIP_DIM.coerceAtMost(ceiling),
            ceiling,
        )
        syncCellularDataSaverRuntime()
    }

    /**
     * Re-evaluates runtime texture resolution caps and predictive preloader state from the active
     * [cellularDataSaverMode], [cellularDataSaverPreset], and [isMeteredNetwork] without ever
     * mutating saved user Wi-Fi preferences (`prefs.maxTextureDimension` or
     * `prefs.predictiveTexturePreloading`).
     */
    internal fun syncCellularDataSaverRuntime() {
        val saverActive = CellularDataSaverPolicy.isActive(
            mode = cellularDataSaverMode.value,
            isMeteredNetwork = networkMonitor.isMetered.value,
        )
        _cellularDataSaverActive.value = saverActive
        val targetDimension = CellularDataSaverPolicy.effectiveMaxTextureDimension(
            savedDimension = prefs.maxTextureDimension,
            saverActive = saverActive,
            preset = cellularDataSaverPreset.value,
        )
        applyRuntimeMaxTextureDimension(targetDimension)
        predictivePreloader.enabled = CellularDataSaverPolicy.effectivePredictivePreloading(
            savedEnabled = prefs.predictiveTexturePreloading,
            saverActive = saverActive,
        )
    }

    fun setMaxTextureDimension(dimension: Int) {
        prefs.maxTextureDimension = dimension
        applyMaxTextureDimension(prefs.maxTextureDimension)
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
            prefs.saveAssetBlacklist(
                activeAccountKey(),
                assetBlacklistStore.state.value.permanentEntries,
                legacyActiveAccountKey(),
            )
        }
        return added
    }

    /** Remove an entry from either temporary or permanent blacklist so it restores on the next render frame. */
    fun removeFromAssetBlacklist(id: UUID): Boolean {
        val removed = assetBlacklistStore.remove(id)
        if (removed) {
            prefs.saveAssetBlacklist(
                activeAccountKey(),
                assetBlacklistStore.state.value.permanentEntries,
                legacyActiveAccountKey(),
            )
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
        displayPowerMonitor.updateAppBatterySaver(on)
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
        syncCellularDataSaverRuntime()
    }

    fun setKeepWorldSceneInBackground(enabled: Boolean) {
        prefs.keepWorldSceneInBackground = enabled
        keepWorldSceneInBackground.value = enabled
        if (enabled) {
            cancelBackgroundWorldTeardown()
        } else if (!appInForeground.value) {
            scheduleBackgroundWorldTeardown()
        }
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
                chatTranslationController.resetSessionState()
                stopSessionForegroundService()
            }
        }
    }

    fun setKeepWifiOn(on: Boolean) {
        prefs.keepWifiOn = on
        keepWifiOn.value = on
        syncPowerWifiLock(keepWifi = on)
    }

    fun setCellularDataSaverMode(mode: CellularDataSaverMode) {
        prefs.cellularDataSaverModeKey = mode.key
        cellularDataSaverMode.value = mode
        syncCellularDataSaverRuntime()
    }

    fun setCellularDataSaverPreset(preset: CellularDataSaverPreset) {
        prefs.cellularDataSaverPresetKey = preset.key
        cellularDataSaverPreset.value = preset
        syncCellularDataSaverRuntime()
    }

    fun setCellularDataBudgetMb(budgetMb: Int) {
        val clamped = CellularDataSaverPolicy.clampBudgetMb(budgetMb)
        prefs.cellularDataBudgetMb = clamped
        cellularDataBudgetMb.value = clamped
        _cellularBudgetWarningActive.value = CellularDataSaverPolicy.isBudgetExceeded(
            meteredSessionBytes = meteredTrafficTracker.meteredSessionBytes.value,
            budgetMb = clamped,
        )
    }

    /** Samples Android UID [TrafficStats] counters on demand (e.g. when Settings opens). */
    fun refreshMeteredTrafficSample() {
        val bytes = meteredTrafficTracker.sample(isMeteredNow = networkMonitor.isMetered.value)
        _cellularBudgetWarningActive.value = CellularDataSaverPolicy.isBudgetExceeded(
            meteredSessionBytes = bytes,
            budgetMb = cellularDataBudgetMb.value,
        )
    }

    /** Resets the per-session metered MB counter and clears any active budget warning. */
    fun resetMeteredSessionTraffic() {
        meteredTrafficTracker.resetSession(isMeteredNow = networkMonitor.isMetered.value)
        _cellularBudgetWarningActive.value = false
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
    fun setNotifyRadarAlerts(on: Boolean) {
        prefs.notifyRadarAlerts = on
        notifyRadarAlerts.value = on
    }
    fun setNotifyMcpApprovals(on: Boolean) {
        prefs.notifyMcpApprovals = on
        notifyMcpApprovals.value = on
    }
    fun setRadarAlertChatRange(on: Boolean) {
        prefs.radarAlertChatRange = on
        radarAlertChatRange.value = on
    }
    fun setRadarAlertDrawDistance(on: Boolean) {
        prefs.radarAlertDrawDistance = on
        radarAlertDrawDistance.value = on
    }
    fun setRadarAlertRegion(on: Boolean) {
        prefs.radarAlertRegion = on
        radarAlertRegion.value = on
    }
    fun setRadarAlertLocalChat(on: Boolean) {
        prefs.radarAlertLocalChat = on
        radarAlertLocalChat.value = on
    }
    fun setRadarAlertToast(on: Boolean) {
        prefs.radarAlertToast = on
        radarAlertToast.value = on
    }
    fun setRadarAlertSound(on: Boolean) {
        prefs.radarAlertSound = on
        radarAlertSound.value = on
    }
    fun setNotifyIncomingVoiceCalls(on: Boolean) {
        prefs.notifyIncomingVoiceCalls = on
        notifyIncomingVoiceCalls.value = on
    }
    fun setNotifyMissedVoiceCalls(on: Boolean) {
        prefs.notifyMissedVoiceCalls = on
        notifyMissedVoiceCalls.value = on
    }
    fun setNotifyAppUpdates(on: Boolean) {
        prefs.notifyAppUpdates = on
        notifyAppUpdates.value = on
    }
    fun setNotifyChatBubbles(on: Boolean) {
        prefs.notifyChatBubbles = on
        notifyChatBubbles.value = on
    }
    fun setKeywordAlertsEnabled(enabled: Boolean) {
        prefs.keywordAlertsEnabled = enabled
        keywordAlertConfig.update { it.copy(enabled = enabled) }
    }
    fun setKeywordAlertsList(rawKeywords: String) {
        prefs.keywordAlertsList = rawKeywords
        keywordAlertConfig.update { it.copy(rawKeywords = rawKeywords) }
    }
    fun setKeywordAlertsIncludeAvatarName(include: Boolean) {
        prefs.keywordAlertsIncludeAvatarName = include
        keywordAlertConfig.update { it.copy(includeAvatarName = include) }
    }
    fun setKeywordAlertsWholeWords(wholeWords: Boolean) {
        prefs.keywordAlertsWholeWords = wholeWords
        keywordAlertConfig.update { it.copy(wholeWordsOnly = wholeWords) }
    }
    fun setKeywordAlertsWatchLocal(watch: Boolean) {
        prefs.keywordAlertsWatchLocal = watch
        keywordAlertConfig.update { it.copy(watchLocalChat = watch) }
    }
    fun setKeywordAlertsWatchPrivateIm(watch: Boolean) {
        prefs.keywordAlertsWatchPrivateIm = watch
        keywordAlertConfig.update { it.copy(watchPrivateIm = watch) }
    }
    fun setKeywordAlertsWatchGroup(watch: Boolean) {
        prefs.keywordAlertsWatchGroup = watch
        keywordAlertConfig.update { it.copy(watchGroupChat = watch) }
    }
    fun setKeywordAlertsHighlightStyle(style: KeywordHighlightStyle) {
        prefs.keywordAlertsHighlightStyle = style
        keywordAlertConfig.update { it.copy(highlightStyle = style) }
    }
    fun setAutoSendDictatedChat(on: Boolean) {
        prefs.autoSendDictatedChat = on
        autoSendDictatedChat.value = on
    }

    fun setChatBarCommandLineEnabled(on: Boolean) {
        prefs.chatBarCommandLineEnabled = on
        chatBarCommandLineEnabled.value = on
    }

    /**
     * Persists [toneUri] for [channel], increments its Android notification channel revision
     * counter, creates the new versioned channel preserving OS customizations, and deletes the
     * prior channel ID so API 26+ devices immediately play the new tone. Returns early without
     * rotating when the normalized tone matches the currently active tone and the OS channel
     * sound has not been overridden.
     */
    fun setNotificationTone(channel: BackgroundNotificationChannel, toneUri: String?) {
        val cleanUri = normalizeNotificationToneUri(toneUri)
        val currentRaw = if (notificationToneUris.value.containsKey(channel)) {
            notificationToneUris.value[channel]
        } else {
            prefs.notificationToneUri(channel.channelId)
        }
        val currentUri = normalizeNotificationToneUri(currentRaw)
        val previousRevision = (
            notificationChannelRevisions.value[channel]
                ?: prefs.notificationChannelRevision(channel.channelId)
            ).coerceAtLeast(1)
        if (
            cleanUri == currentUri &&
            backgroundNotifications.currentChannelSoundMatches(
                channel = channel,
                revision = previousRevision,
                expectedToneUri = cleanUri,
            )
        ) {
            return
        }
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

    /**
     * Persists [toneUri] for incoming voice calls, increments the device-local incoming call
     * channel revision counter, creates the new `voice_incoming_call_v<revision>` channel with
     * `USAGE_NOTIFICATION_RINGTONE`, and deletes the superseded channel ID.
     */
    fun setIncomingVoiceCallRingtone(toneUri: String?) {
        val defaultRingtoneUri = runCatching {
            android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_RINGTONE)?.toString()
        }.getOrNull()
        val cleanUri = normalizeNotificationToneUri(toneUri, systemDefaultUri = defaultRingtoneUri)
        val currentUri = normalizeNotificationToneUri(
            toneUri = incomingVoiceCallRingtoneUri.value,
            systemDefaultUri = defaultRingtoneUri,
        )
        val previousRevision = incomingVoiceCallChannelRevision.value
            .coerceAtLeast(VoiceCallNotifications.DEFAULT_INCOMING_CALL_CHANNEL_REVISION)
        if (
            cleanUri == currentUri &&
            VoiceCallNotifications.currentIncomingCallChannelSoundMatches(
                context = app,
                revision = previousRevision,
                expectedToneUri = cleanUri,
            )
        ) {
            return
        }
        val nextRevision = previousRevision + 1
        prefs.incomingVoiceCallRingtoneUri = cleanUri
        prefs.incomingVoiceCallChannelRevision = nextRevision
        incomingVoiceCallRingtoneUri.value = cleanUri
        incomingVoiceCallChannelRevision.value = nextRevision
        val _ = VoiceCallNotifications.rotateIncomingCallChannel(
            context = app,
            previousRevision = previousRevision,
            newRevision = nextRevision,
            toneUri = cleanUri,
        )
    }

    /**
     * Persists [toneUri] for missed voice calls, increments the device-local missed call
     * channel revision counter, creates the new `voice_missed_call_v<revision>` channel with
     * `USAGE_NOTIFICATION`, and deletes the superseded channel ID.
     */
    fun setMissedVoiceCallTone(toneUri: String?) {
        val cleanUri = normalizeNotificationToneUri(toneUri)
        val currentUri = normalizeNotificationToneUri(missedVoiceCallToneUri.value)
        val previousRevision = missedVoiceCallChannelRevision.value
            .coerceAtLeast(VoiceCallNotifications.DEFAULT_MISSED_CALL_CHANNEL_REVISION)
        if (
            cleanUri == currentUri &&
            VoiceCallNotifications.currentMissedCallChannelSoundMatches(
                context = app,
                revision = previousRevision,
                expectedToneUri = cleanUri,
            )
        ) {
            return
        }
        val nextRevision = previousRevision + 1
        prefs.missedVoiceCallToneUri = cleanUri
        prefs.missedVoiceCallChannelRevision = nextRevision
        missedVoiceCallToneUri.value = cleanUri
        missedVoiceCallChannelRevision.value = nextRevision
        val _ = VoiceCallNotifications.rotateMissedCallChannel(
            context = app,
            previousRevision = previousRevision,
            newRevision = nextRevision,
            toneUri = cleanUri,
        )
    }

    /**
     * Persists [toneUri] for app updates, increments the device-local app updates channel
     * revision counter, creates the new `app_updates_v<revision>` channel with
     * `USAGE_NOTIFICATION`, and deletes the superseded channel ID.
     */
    fun setAppUpdatesTone(toneUri: String?) {
        val cleanUri = normalizeNotificationToneUri(toneUri)
        val currentUri = normalizeNotificationToneUri(appUpdatesToneUri.value)
        val previousRevision = appUpdatesChannelRevision.value
            .coerceAtLeast(UpdateNotifications.DEFAULT_CHANNEL_REVISION)
        if (
            cleanUri == currentUri &&
            UpdateNotifications.currentChannelSoundMatches(
                context = app,
                revision = previousRevision,
                expectedToneUri = cleanUri,
            )
        ) {
            return
        }
        val nextRevision = previousRevision + 1
        prefs.appUpdatesToneUri = cleanUri
        prefs.appUpdatesChannelRevision = nextRevision
        appUpdatesToneUri.value = cleanUri
        appUpdatesChannelRevision.value = nextRevision
        val _ = UpdateNotifications.rotateChannel(
            context = app,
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

    fun setAuroraSkyEnabled(enabled: Boolean) = auroraWeatherController.setAuroraSkyEnabled(enabled)

    fun setAuroraSkyIntensity(intensity: Float) = auroraWeatherController.setAuroraSkyIntensity(intensity)

    // ---- Aurora Dynamic Weather & Cinematic Look Studio (delegated to ViewerHostAuroraWeatherController) ----
    fun setWeatherPreset(preset: WeatherPreset) = auroraWeatherController.setWeatherPreset(preset)

    fun updateWeatherSettings(next: WeatherSettings) = auroraWeatherController.updateWeatherSettings(next)

    val pendingEepEditorSettingsItem = MutableStateFlow<InventoryItem?>(null)
    val pendingOpenEepEditor = MutableStateFlow(false)

    fun openEepEditorWithSettingsItem(item: InventoryItem) = auroraWeatherController.openEepEditorWithSettingsItem(item)

    fun consumePendingEepEditorSettingsItem(): InventoryItem? = auroraWeatherController.consumePendingEepEditorSettingsItem()

    fun consumePendingOpenEepEditor(): Boolean = auroraWeatherController.consumePendingOpenEepEditor()

    fun setPhototoolsSkyPreset(
        preset: String,
        azimuthDeg: Float? = null,
        elevationDeg: Float? = null,
        activeAssetId: UUID? = null,
    ) = auroraWeatherController.setPhototoolsSkyPreset(
        preset = preset,
        azimuthDeg = azimuthDeg,
        elevationDeg = elevationDeg,
        activeAssetId = activeAssetId,
    )

    /**
     * Fetches and applies an inventory EEP Settings item locally, updating [phototoolsSkyState]
     * with the active preset name, sun orientation, and [activeAssetId] so Phototools and Quick
     * Prefs highlight the applied inventory environment.
     */
    suspend fun applyInventorySettingsLocally(item: InventoryItem): ParsedEnvironmentSettings? = auroraWeatherController.applyInventorySettingsLocally(item)

    /** Clears any local EEP override and resets [phototoolsSkyState] to `"Region"` when RLVa permits. */
    fun useSharedEnvironment() = auroraWeatherController.useSharedEnvironment()

    fun updateCinematicLook(next: CinematicLookSettings) = auroraWeatherController.updateCinematicLook(next)

    fun resetCinematicLook() = auroraWeatherController.resetCinematicLook()

    fun saveCurrentLookPreset(name: String) = auroraWeatherController.saveCurrentLookPreset(name)

    fun applySavedLookPreset(preset: SavedLookPreset) = auroraWeatherController.applySavedLookPreset(preset)

    fun deleteSavedLookPreset(id: String) = auroraWeatherController.deleteSavedLookPreset(id)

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

    // ---- Black Dragon–Inspired Avatar Poser Studio (delegated to ViewerHostAvatarPoserController) ----
    val canUndoAvatarPose: StateFlow<Boolean>
        get() = avatarPoserController.canUndo

    val canRedoAvatarPose: StateFlow<Boolean>
        get() = avatarPoserController.canRedo

    fun setAvatarPoserEnabled(enabled: Boolean) = avatarPoserController.setAvatarPoserEnabled(enabled)

    fun setAvatarPoserMirror(mirror: Boolean) = avatarPoserController.setAvatarPoserMirror(mirror)

    fun setAvatarPoseBone(boneName: String, rotation: BoneRotationDeg) = avatarPoserController.setAvatarPoseBone(boneName, rotation)

    fun commitAvatarPoseEdit() = avatarPoserController.commitAvatarPoseEdit()

    fun resetAvatarPoseBone(boneName: String) = avatarPoserController.resetAvatarPoseBone(boneName)

    fun applyPosePreset(preset: PosePreset) = avatarPoserController.applyPosePreset(preset)

    fun resetAvatarPose() = avatarPoserController.resetAvatarPose()

    fun restoreAvatarPose(state: AvatarPoseState) = avatarPoserController.restoreAvatarPose(state)

    fun undoAvatarPose(): Boolean = avatarPoserController.undoAvatarPose()

    fun redoAvatarPose(): Boolean = avatarPoserController.redoAvatarPose()

    fun saveCurrentPosePreset(name: String) = avatarPoserController.saveCurrentPosePreset(name)

    fun deleteCustomPosePreset(id: String) = avatarPoserController.deleteCustomPosePreset(id)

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

    fun panMiniMap(panOffsetX: Float, panOffsetY: Float) {
        if (!panOffsetX.isFinite() || !panOffsetY.isFinite()) return
        miniMapState.update { it.copy(panOffsetX = panOffsetX, panOffsetY = panOffsetY) }
    }

    fun recenterMiniMap() {
        miniMapState.update { it.copy(panOffsetX = 0f, panOffsetY = 0f) }
    }

    fun setMiniMapAutoCenter(enabled: Boolean) {
        prefs.miniMapAutoCenter = enabled
        miniMapState.update {
            if (enabled) {
                it.copy(autoCenter = true, panOffsetX = 0f, panOffsetY = 0f)
            } else {
                it.copy(autoCenter = false)
            }
        }
    }

    fun setMiniMapShowChatRings(enabled: Boolean) {
        prefs.miniMapShowChatRings = enabled
        miniMapState.update { it.copy(showChatRings = enabled) }
    }

    fun setMiniMapShowWhisperRing(enabled: Boolean) {
        prefs.miniMapShowWhisperRing = enabled
        miniMapState.update { it.copy(showWhisperRing = enabled) }
    }

    fun setMiniMapShowChatRing(enabled: Boolean) {
        prefs.miniMapShowChatRing = enabled
        miniMapState.update { it.copy(showChatRing = enabled) }
    }

    fun setMiniMapShowShoutRing(enabled: Boolean) {
        prefs.miniMapShowShoutRing = enabled
        miniMapState.update { it.copy(showShoutRing = enabled) }
    }

    fun setMiniMapShowObjects(enabled: Boolean) {
        prefs.miniMapShowObjects = enabled
        miniMapState.update { it.copy(showObjects = enabled) }
    }

    fun setMiniMapShowPropertyLines(enabled: Boolean) {
        prefs.miniMapShowPropertyLines = enabled
        miniMapState.update { it.copy(showPropertyLines = enabled) }
    }

    fun setMiniMapShowParcelsForSale(enabled: Boolean) {
        prefs.miniMapShowParcelsForSale = enabled
        miniMapState.update { it.copy(showParcelsForSale = enabled) }
    }

    fun startTrackingMiniMapAvatar(
        avatarId: UUID,
        displayLabel: String,
        position: Vec3,
    ) {
        miniMapState.update { it.copy(trackedAvatarId = avatarId) }
        val sceneObj = session.scene.findByFullId(avatarId)
        miniMapTrackingBeaconOwned = true
        setActiveBeacon(
            WorldBeacon(
                label = displayLabel.ifBlank { "Resident" },
                position = position,
                localId = sceneObj?.localId,
            ),
        )
    }

    fun syncTrackedMiniMapAvatarBeacon(
        avatarId: UUID,
        displayLabel: String,
        position: Vec3,
    ) {
        if (miniMapState.value.trackedAvatarId != avatarId) return
        val sceneObj = session.scene.findByFullId(avatarId)
        miniMapTrackingBeaconOwned = true
        setActiveBeacon(
            WorldBeacon(
                label = displayLabel.ifBlank { "Resident" },
                position = position,
                localId = sceneObj?.localId,
            ),
        )
    }

    fun stopTrackingMiniMapAvatar() {
        miniMapState.update { it.copy(trackedAvatarId = null) }
        if (miniMapTrackingBeaconOwned) {
            miniMapTrackingBeaconOwned = false
            setActiveBeacon(null)
        }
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

    // ---- Local & Internet MCP Server Control & Safety (delegated to ViewerHostMcpController) ----
    suspend fun ensureMcpTokensLoaded() {
        if (mcpBearerToken.value.isNotEmpty() && mcpRelayToken.value.isNotEmpty()) return
        withContext(Dispatchers.IO) {
            mcpTokensMutex.withLock {
                if (mcpBearerToken.value.isEmpty()) {
                    mcpBearerToken.value = prefs.mcpBearerToken
                }
                if (mcpRelayToken.value.isEmpty()) {
                    mcpRelayToken.value = prefs.mcpRelayToken
                }
            }
        }
    }

    fun ensureMcpTokensLoadedAsync() {
        if (mcpBearerToken.value.isNotEmpty() && mcpRelayToken.value.isNotEmpty()) return
        val _ = scope.launch(Dispatchers.IO) {
            ensureMcpTokensLoaded()
        }
    }

    fun setMcpServerEnabled(enabled: Boolean) = mcpController.setMcpServerEnabled(enabled)

    fun setMcpAccessScope(scopeMode: McpAccessScope) = mcpController.setMcpAccessScope(scopeMode)

    fun setMcpLanEnabled(lan: Boolean) = mcpController.setMcpLanEnabled(lan)

    fun setMcpPublicEndpointUrl(url: String) = mcpController.setMcpPublicEndpointUrl(url)

    fun setMcpRelayUrl(url: String) = mcpController.setMcpRelayUrl(url)

    fun setMcpPort(port: Int) = mcpController.setMcpPort(port)

    fun rotateMcpBearerToken() = mcpController.rotateMcpBearerToken()

    fun rotateMcpRelayToken() = mcpController.rotateMcpRelayToken()

    fun setMcpToolPermission(toolName: String, perm: McpToolPermission) = mcpController.setMcpToolPermission(toolName, perm)

    fun applyMcpPermissionProfile(profile: McpPermissionProfile) = mcpController.applyMcpPermissionProfile(profile)

    fun resolveMcpApproval(requestId: String, choice: McpApprovalChoice) = mcpController.resolveMcpApproval(requestId, choice)

    fun extendMcpApproval(requestId: String) = mcpController.extendMcpApproval(requestId)

    fun setMcpApprovalTimeoutMs(timeoutMs: Long) = mcpController.setMcpApprovalTimeoutMs(timeoutMs)

    fun triggerMcpKillSwitch(source: String = "HUD") = mcpController.triggerMcpKillSwitch(source)

    /**
     * Execute a single MCP tool entirely in-process through [mcpPolicy] and the live [mcpBridge]
     * without starting [McpBridgeService] or binding network sockets.
     */
    suspend fun executeLocalMcpTool(
        toolName: String,
        arguments: JsonObject = buildJsonObject {},
        clientName: String = QuickRoutineRunner.DEFAULT_CLIENT_NAME,
    ): McpExecutionResult = mcpController.executeLocalMcpTool(toolName, arguments, clientName)

    fun startQuickRoutine(routine: QuickRoutine) = mcpController.startQuickRoutine(routine)

    fun stopQuickRoutine() = mcpController.stopQuickRoutine()

    fun dismissQuickRoutineStatus() = mcpController.dismissQuickRoutineStatus()

    fun saveCustomRoutine(routine: QuickRoutine) = mcpController.saveCustomRoutine(routine)

    fun deleteCustomRoutine(routineId: String) = mcpController.deleteCustomRoutine(routineId)

    fun moveCustomRoutine(routineId: String, delta: Int) = mcpController.moveCustomRoutine(routineId, delta)

    fun saveAutomationRule(rule: app.linkpoint.core.mcp.AutomationRule) = mcpController.saveAutomationRule(rule)

    fun setAutomationRuleEnabled(ruleId: String, enabled: Boolean) = mcpController.setAutomationRuleEnabled(ruleId, enabled)

    fun deleteAutomationRule(ruleId: String) = mcpController.deleteAutomationRule(ruleId)

    fun undoLastAutomationExecution() = mcpController.undoLastAutomationExecution()

    fun dismissAutomationBanner() = mcpController.dismissAutomationBanner()

    fun resetMcpKillSwitch() = mcpController.resetMcpKillSwitch()

    fun clearMcpAuditLog() = mcpController.clearMcpAuditLog()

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

    /**
     * Queues a one-shot request to reveal [itemId] in `InventoryScreen` (resolving links to their
     * original item) and switches the app destination to `INVENTORY`.
     */
    fun requestInventoryReveal(itemId: UUID, fallbackName: String? = null) {
        val stamp = System.nanoTime()
        pendingInventoryReveal.value = PendingInventoryRevealRequest(
            requestId = stamp,
            itemId = itemId,
            fallbackName = fallbackName,
        )
        requestAppNavigation(tab = "INVENTORY", clearMoreScreen = true)
    }

    fun consumeInventoryReveal(requestId: Long) {
        if (pendingInventoryReveal.value?.requestId == requestId) pendingInventoryReveal.value = null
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
        val intent = Intent(app, LocalGridService::class.java)
            .putExtra(LocalGridService.EXTRA_ENABLED, true)
            .putExtra(LocalGridService.EXTRA_SHAREABLE, shareable)
        startLocalGridForegroundService(
            appInForeground = appInForeground.value,
            serviceRunning = LocalGridService.activeInstance != null,
            currentStatus = LocalGridRuntime.status.value,
            currentLocalGridEnabled = prefs.localGridEnabled,
            setLocalGridEnabled = { prefs.localGridEnabled = it },
            setLocalGridShareable = { prefs.localGridShareable = shareable },
            updateStatus = { LocalGridRuntime.update(it) },
            startForegroundService = { app.startForegroundService(intent) },
        )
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

    /**
     * Record that a Filament engine attempt is starting, synchronously, so a
     * native crash during engine creation is detected at next launch and the
     * backend auto-reverts to Lumiya GLES (see [interruptedRenderAttemptDetail]).
     */
    fun beginRenderAttempt() {
        if (renderEngineBackend.value == RenderEngineBackend.FILAMENT) {
            prefs.renderAttemptMarker =
                RenderBackendProbe.encodeRenderAttemptMarker(filamentGraphicsApi.value)
        }
    }

    /** Clear the render-attempt marker once any engine is ready (success or fallback). */
    fun completeRenderAttempt() {
        if (prefs.renderAttemptMarker.isNotEmpty()) {
            prefs.renderAttemptMarker = ""
        }
    }

    fun setRenderEngineBackend(backend: RenderEngineBackend) {
        if (backend != RenderEngineBackend.FILAMENT) {
            completeRenderAttempt()
        }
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
        renderBackendStatus.update { current ->
            RenderBackendProbe.mergeRenderBackendStatus(
                current = current,
                incoming = status,
            )
        }
    }

    internal fun refreshRenderBackendCapabilityAsync(): kotlinx.coroutines.Job = scope.launch(Dispatchers.Default) {
        val (major, minor) = RenderBackendProbe.detectDeviceGlEsVersion(app)
        val vulkanCapability = RenderBackendProbe.detectDeviceVulkanCapability(
            context = app,
            allowEglProbe = true,
            prefs = prefs,
        )
        renderBackendStatus.update { current ->
            RenderBackendProbe.mergeAsyncCapabilityRefresh(
                current = current,
                requestedBackend = renderEngineBackend.value,
                filamentApiPreference = filamentGraphicsApi.value,
                glesMajor = major,
                glesMinor = minor,
                vulkanCapability = vulkanCapability,
            )
        }
        val probedRenderer = vulkanCapability.gpuRenderer.trim()
        val updatedProfile = _deviceHardwareProfile.updateAndGet { current ->
            current.copy(
                glesMajor = if (major > 0) major else current.glesMajor,
                glesMinor = if (major > 0) minor else current.glesMinor,
                vulkanSupported = vulkanCapability.supported || current.vulkanSupported,
                vulkanMajor = if (vulkanCapability.major > 0) vulkanCapability.major else current.vulkanMajor,
                vulkanMinor = if (vulkanCapability.minor > 0) vulkanCapability.minor else current.vulkanMinor,
                gpuRenderer = probedRenderer.ifBlank { current.gpuRenderer },
            )
        }
        if (probedRenderer.isNotBlank() && isWeakOrSoftwareGpuRenderer(probedRenderer) && deviceTier != DeviceTier.CONSTRAINED) {
            applyRuntimeDeviceTierReclassification(DeviceTier.CONSTRAINED, updatedProfile)
        }
    }

    internal fun applyRuntimeDeviceTierReclassification(
        newTier: DeviceTier,
        profile: DeviceHardwareProfile = _deviceHardwareProfile.value,
    ) {
        val nextDefaults = DeviceTierDefaults.forTier(newTier)
        prefs.updateDeviceTierDefaults(nextDefaults)
        (app as? LinkpointApp)?.updateRuntimeDeviceTier(profile, newTier)
        _deviceHardwareProfile.value = profile
        _deviceTier.value = newTier
        webViewStorage.updateMaxProfiles(nextDefaults.maxWebViewProfiles)
        chatLogStore.updateMaxLogBytes(nextDefaults.chatLogMaxBytes)
        session.applyDeviceTier(newTier)
        val _ = activeRenderEngineRegistry.dispatchDeviceTier(newTier)

        if (!prefs.hasPersistedKey("shadow_detail")) {
            shadowDetail.value = prefs.shadowDetail
        }
        if (!prefs.hasPersistedKey("ssao_quality")) {
            ssaoQuality.value = prefs.ssaoQuality
        }
        if (!prefs.hasPersistedKey("glow_on")) {
            glowOn.value = prefs.glowOn
        }
        if (!prefs.hasPersistedKey("dynamic_sky_ibl")) {
            dynamicSkyIbl.value = prefs.dynamicSkyIbl
        }
        if (!prefs.hasPersistedKey("draw_distance_meters")) {
            drawDistanceMeters.value = prefs.drawDistanceMeters
        }
        if (!prefs.hasPersistedKey("max_drawn_objects")) {
            maxDrawnObjects.value = prefs.maxDrawnObjects
        }
        if (!prefs.hasPersistedKey("vram_budget_mb")) {
            val resolvedVramMb = prefs.vramBudgetMb
            vramBudgetMb.value = resolvedVramMb
            applyRenderMemoryBudget(resolvedVramMb)
        }
        val prevTextureMaxDim = textures.maxDimension
        textures.updateTierLimits(TextureMemoryTier.fromDeviceTier(newTier))
        if (!prefs.hasPersistedKey("max_texture_dimension")) {
            textures.updateMaxDimension(prefs.maxTextureDimension)
        }
        val currentTextureMaxDim = textures.maxDimension
        maxTextureDimension.value = currentTextureMaxDim
        val _ = sharedRenderPool.onMaxTextureDimensionChanged(prevTextureMaxDim, currentTextureMaxDim)
        if (currentTextureMaxDim < prevTextureMaxDim) {
            val _ = activeRenderEngineRegistry.dispatchInvalidateGpuCaches(
                flushTextures = true,
                flushGeometry = false,
            )
        }
        if (!prefs.hasPersistedKey("mesh_lod_factor")) {
            lodFactor.value = prefs.lodFactor
        }
        if (!prefs.hasPersistedKey("max_avatar_complexity")) {
            maxAvatarComplexity.value = prefs.maxAvatarComplexity
        }
        if (!prefs.hasPersistedKey("shadow_resolution_scale")) {
            shadowResolutionScale.value = prefs.shadowResolutionScale
        }
        if (!prefs.hasPersistedKey("anti_aliasing_mode")) {
            antiAliasingMode.value = prefs.antiAliasingMode
        }
        if (!prefs.hasPersistedKey("frame_rate_cap")) {
            _frameRateCap.value = FrameRateCap.byKey(prefs.frameRateCapKey)
        }
        if (!prefs.hasPersistedKey("predictive_texture_preloading")) {
            val enabled = prefs.predictiveTexturePreloading
            predictiveTexturePreloading.value = enabled
            syncCellularDataSaverRuntime()
        }
        if (!prefs.hasPersistedKey("keep_world_scene_in_background")) {
            keepWorldSceneInBackground.value = prefs.keepWorldSceneInBackground
        }
        if (!prefs.hasPersistedKey("crt_effects_enabled")) {
            crtEffectsEnabled.value = prefs.crtEffectsEnabled
        }
        if (!prefs.hasPersistedKey("glass_effects_enabled")) {
            glassEffectsEnabled.value = prefs.glassEffectsEnabled
        }
        if (!prefs.hasPersistedKey("cache_total_limit_mb")) {
            val resolvedLimitMb = prefs.cacheTotalLimitMb
            cacheTotalLimitMb.value = resolvedLimitMb
            val _ = applyCacheTotalLimitMbAsync(resolvedLimitMb)
        }
        val updateGodRays = !prefs.hasPersistedKey("aurora_god_rays_enabled")
        val updateSkyAurora = !prefs.hasPersistedKey("aurora_sky_enabled")
        if (updateGodRays || updateSkyAurora) {
            auroraSettings.update { current ->
                current.copy(
                    godRaysEnabled = if (updateGodRays) prefs.auroraGodRaysEnabled else current.godRaysEnabled,
                    skyAuroraEnabled = if (updateSkyAurora) prefs.auroraSkyEnabled else current.skyAuroraEnabled,
                ).normalized()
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
        maxTextureDimension = maxTextureDimension.value,
        maxAvatarComplexity = maxAvatarComplexity.value,
        antiAliasingMode = antiAliasingMode.value,
        ssaoQuality = ssaoQuality.value,
        ssrEnabled = ssrEnabled.value,
        keepWorldSceneInBackground = keepWorldSceneInBackground.value,
        predictiveTexturePreloading = predictiveTexturePreloading.value,
        auroraGodRaysEnabled = auroraSettings.value.godRaysEnabled,
        auroraSkyEnabled = auroraSettings.value.skyAuroraEnabled,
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
        setMaxTextureDimension(s.maxTextureDimension)
        setMaxAvatarComplexity(s.maxAvatarComplexity)
        setAntiAliasingMode(s.antiAliasingMode)
        setSsaoQuality(s.ssaoQuality)
        setSsrEnabled(s.ssrEnabled)
        setKeepWorldSceneInBackground(s.keepWorldSceneInBackground)
        setPredictiveTexturePreloading(s.predictiveTexturePreloading)
        setAuroraGodRaysEnabled(s.auroraGodRaysEnabled)
        setAuroraSkyEnabled(s.auroraSkyEnabled)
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
        if (!isLindenSessionActiveOrReconnecting()) {
            retainedGrid = null
        }
        refreshActiveGrid()
        grid
    }

    fun deleteCustomGrid(key: String) {
        val cleanKey = key.trim().lowercase(Locale.US)
        if (cleanKey.isEmpty()) return
        val removed = customGrids.value.firstOrNull { it.key.trim().lowercase(Locale.US) == cleanKey }
        val removedCacheKey = if (removed != null) GridCacheKey.fromGrid(removed) else GridCacheKey.fromIdentity(cleanKey)
        val currentRetained = retainedGrid
        val retainedMatchesDeleted = currentRetained != null && (
            currentRetained.key.trim().lowercase(Locale.ROOT) == cleanKey ||
                GridCacheKey.fromGrid(currentRetained) == removedCacheKey
            )
        val wasActiveGrid = prefs.gridKey.trim().lowercase(Locale.US) == cleanKey ||
            activeGridCacheKey.value == removedCacheKey ||
            prefs.activeGridCacheKey == removedCacheKey ||
            retainedMatchesDeleted
        if (retainedMatchesDeleted) {
            retainedGrid = null
        }
        val updated = prefs.removeCustomGrid(key)
        customGrids.value = updated
        savedAccounts.value = prefs.loadSavedAccounts()
        refreshActiveGrid()
        savedPasswordCount.value = prefs.savedPasswordCount()
        cachedFavoritesRevision.value += 1L
        if (wasActiveGrid) {
            reloadGridScopedPrefs(prefs.activeGridCacheKey, prefs.gridKey)
        }
        scope.launch(Dispatchers.IO) {
            gridCacheMutex.withLock {
                val isActiveCache = wasActiveGrid ||
                    removedCacheKey == caches.activeGridKey() ||
                    removedCacheKey == activeGridCacheKey.value ||
                    removedCacheKey == prefs.activeGridCacheKey
                if (isActiveCache) {
                    switchActiveGridCacheLocked(Grid.AGNI)
                }
                withContext(Dispatchers.Main) {
                    webViewStorage.deleteGridStorage(removedCacheKey)
                }
                val _ = runCatching { caches.clearGrid(removedCacheKey) }
                val _ = outfitLookbookStore.clearGrid(removedCacheKey)
                refreshOutfitLookbookState()
                chatLogStore.clearGrid(removedCacheKey, legacyGridKey = cleanKey)
                lindenLedger.clearGrid(removedCacheKey)
                val _ = runCatching { val _ = webViewStorage.refreshStorageSnapshot() }
                cacheOverview.value = caches.overview()
            }
        }
    }

    fun setActiveBeacon(beacon: WorldBeacon?) {
        activeBeacon.value = beacon
    }

    fun updateRenderDebugFilter(transform: (RenderDebugFilter) -> RenderDebugFilter) {
        renderDebugFilter.value = transform(renderDebugFilter.value)
    }

    fun setBeaconCategoryEnabled(category: BeaconCategory, enabled: Boolean) {
        renderDebugFilter.value = renderDebugFilter.value.withBeaconCategory(category, enabled)
    }

    fun setHighlightTransparent(enabled: Boolean) {
        renderDebugFilter.value = renderDebugFilter.value.copy(highlightTransparent = enabled)
    }

    fun setBeaconRangeMeters(rangeMeters: Float) {
        val clamped = rangeMeters.coerceIn(
            RenderDebugFilter.MIN_BEACON_RANGE_METERS,
            RenderDebugFilter.MAX_BEACON_RANGE_METERS,
        )
        renderDebugFilter.value = renderDebugFilter.value.copy(beaconRangeMeters = clamped)
    }

    fun setBeaconWidthMeters(widthMeters: Float) {
        val clamped = widthMeters.coerceIn(
            RenderDebugFilter.MIN_BEACON_WIDTH_METERS,
            RenderDebugFilter.MAX_BEACON_WIDTH_METERS,
        )
        renderDebugFilter.value = renderDebugFilter.value.copy(beaconWidthMeters = clamped)
    }

    fun clearDiagnosticOverlays() {
        renderDebugFilter.value = renderDebugFilter.value.clearDiagnosticOverlays()
    }

    fun setQuickTouchEnabled(enabled: Boolean) {
        prefs.quickTouchEnabled = enabled
        quickTouchEnabled.value = enabled
    }

    fun setRadialPieMenuEnabled(enabled: Boolean) {
        prefs.radialPieMenuEnabled = enabled
        radialPieMenuEnabled.value = enabled
    }

    fun setHapticFeedbackEnabled(enabled: Boolean) {
        prefs.hapticFeedbackEnabled = enabled
        hapticFeedbackEnabled.value = enabled
        if (!enabled) worldHaptics.cancelAll()
    }

    fun setWorldHapticsEnabled(enabled: Boolean) {
        prefs.worldHapticsEnabled = enabled
        worldHapticsEnabled.value = enabled
        if (!enabled) worldHaptics.cancelAll()
    }

    fun setGamepadRumbleEnabled(enabled: Boolean) {
        prefs.gamepadRumbleEnabled = enabled
        gamepadRumbleEnabled.value = enabled
        if (!enabled) worldHaptics.cancelAll()
    }

    fun setWorldHapticsIntensity(intensity: Float) {
        val clamped = intensity.coerceIn(0f, 1f)
        prefs.worldHapticsIntensity = clamped
        worldHapticsIntensity.value = clamped
        if (clamped <= 0f) worldHaptics.cancelAll()
    }

    fun setWorldHapticsQuietMode(enabled: Boolean) {
        prefs.worldHapticsQuietMode = enabled
        worldHapticsQuietMode.value = enabled
        if (enabled) worldHaptics.cancelAll()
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
        renderDebugFilter.value = renderDebugFilter.value.copy(hideSelfInMouselook = enabled)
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

    // ---- Categorized Settings Backup, Restore & Scoped Reset (delegated to ViewerHostSettingsBackupController) ----

    /**
     * Resyncs every [Prefs]-backed [MutableStateFlow], [WorldInputController], [AssetCacheManager],
     * [app.linkpoint.core.model.DisplayNameFormat], [LayoutPackStateController], [AutoBugReporter],
     * [McpPolicyController], and [AssetBlacklistStore] immediately after a settings restore or reset,
     * without requiring an app restart or touching Keystore secrets / disk caches.
     */
    fun reloadPreferencesFromStore() = settingsBackupController.reloadPreferencesFromStore()

    /** Serializes allowlisted non-secret settings for [categories] into a versioned JSON backup. */
    fun exportSettingsBackupJson(
        categories: Set<SettingsCategory> = SettingsCategory.entries.toSet(),
    ): String = settingsBackupController.exportSettingsBackupJson(categories)

    /**
     * Imports only [selectedCategories] from [document], resyncs all live flows immediately, and
     * returns a [SettingsImportResult] with an in-memory rollback snapshot.
     */
    fun importSettingsBackup(
        document: SettingsBackupDocument,
        selectedCategories: Set<SettingsCategory>,
    ): SettingsImportResult = settingsBackupController.importSettingsBackup(document, selectedCategories)

    /**
     * Resets all allowlisted settings in [categories] to defaults, resyncs live flows immediately,
     * and returns an in-memory [SettingsRollbackSnapshot] for Undo.
     */
    fun resetSettingsCategories(categories: Set<SettingsCategory>): SettingsRollbackSnapshot = settingsBackupController.resetSettingsCategories(categories)

    /** Reverts a prior reset or import using [snapshot] and resyncs all live flows immediately. */
    fun restoreSettingsRollback(snapshot: SettingsRollbackSnapshot) = settingsBackupController.restoreSettingsRollback(snapshot)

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

    fun registerActiveRenderEngine(engine: WorldRenderEngine) {
        activeRenderEngineRegistry.register(engine)
    }

    fun registerActiveRenderEngine(engine: RenderMemoryTrimmable) {
        activeRenderEngineRegistry.register(engine)
    }

    fun unregisterActiveRenderEngine(engine: WorldRenderEngine) {
        activeRenderEngineRegistry.unregister(engine)
    }

    fun unregisterActiveRenderEngine(engine: RenderMemoryTrimmable) {
        activeRenderEngineRegistry.unregister(engine)
    }

    /** Returns the active 3D renderer's current camera eye position in region coordinates, or `null` if unavailable. */
    fun currentCameraEyePosition(): Vec3? = activeRenderEngineRegistry.currentCameraEyePosition()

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
        if (aggressive && (!_worldTabActive.value || !appInForeground.value)) {
            _releaseParkedWorldSignal.value += 1L
        }
        streamingCache.clearMemoryCache()
        textures.trimMemory()
        sculpts.trimMemory()
        animations.trimMemory()
        sharedRenderPool.trimMemory(aggressive)
        soundController.trimMemory(aggressive)
        backgroundCache.trimMemory(aggressive)
        activeRenderEngineRegistry.dispatchTrimMemory(tier)
        activeExoPlayerRegistry.dispatchTrimMemory(tier)
        _mapTileCacheTrimSignal.value += 1L
        session.trimNavigationCaches(tier)
        val _ = session.trimInventoryMemory(aggressive = aggressive)
        if (aggressive) {
            terrainTilePipeline.clear()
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

    fun setDoubleTapLandAction(action: DoubleTapLandAction) {
        prefs.doubleTapLandAction = action
        doubleTapLandAction.value = action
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

    fun recordUserActivity() {
        session.recordUserActivity()
    }

    fun setAutoResponseEnabled(enabled: Boolean) {
        prefs.autoResponseEnabled = enabled
        session.updatePresenceConfig(
            session.presenceConfig.value.copy(
                autoResponseEnabled = prefs.autoResponseEnabled,
            ),
        )
    }

    fun updatePresenceSettings(
        awayMessage: String,
        busyMessage: String,
        busyAutoDeclineTp: Boolean,
        busyAutoDeclineInventory: Boolean = prefs.busyAutoDeclineInventory,
        autoAwayTimeoutSeconds: Int = prefs.autoAwayTimeoutSeconds,
        autoAwayOnBackground: Boolean = prefs.autoAwayOnBackground,
        autoResponseEnabled: Boolean = prefs.autoResponseEnabled,
        autoResponseMessage: String = prefs.autoResponseMessage,
        autoResponseNonFriendsEnabled: Boolean = prefs.autoResponseNonFriendsEnabled,
        autoResponseNonFriendsMessage: String = prefs.autoResponseNonFriendsMessage,
        autoResponseMutedEnabled: Boolean = prefs.autoResponseMutedEnabled,
        autoResponseMutedMessage: String = prefs.autoResponseMutedMessage,
    ) {
        prefs.awayMessage = awayMessage
        prefs.busyMessage = busyMessage
        prefs.busyAutoDeclineTp = busyAutoDeclineTp
        prefs.busyAutoDeclineInventory = busyAutoDeclineInventory
        prefs.autoAwayTimeoutSeconds = autoAwayTimeoutSeconds
        prefs.autoAwayOnBackground = autoAwayOnBackground
        prefs.autoResponseEnabled = autoResponseEnabled
        prefs.autoResponseMessage = autoResponseMessage
        prefs.autoResponseNonFriendsEnabled = autoResponseNonFriendsEnabled
        prefs.autoResponseNonFriendsMessage = autoResponseNonFriendsMessage
        prefs.autoResponseMutedEnabled = autoResponseMutedEnabled
        prefs.autoResponseMutedMessage = autoResponseMutedMessage
        session.updatePresenceConfig(
            session.presenceConfig.value.copy(
                awayMessage = prefs.awayMessage,
                busyMessage = prefs.busyMessage,
                busyAutoDeclineTp = prefs.busyAutoDeclineTp,
                busyAutoDeclineInventory = prefs.busyAutoDeclineInventory,
                autoAwayTimeoutSeconds = prefs.autoAwayTimeoutSeconds,
                autoAwayOnBackground = prefs.autoAwayOnBackground,
                autoResponseEnabled = prefs.autoResponseEnabled,
                autoResponseMessage = prefs.autoResponseMessage,
                autoResponseNonFriendsEnabled = prefs.autoResponseNonFriendsEnabled,
                autoResponseNonFriendsMessage = prefs.autoResponseNonFriendsMessage,
                autoResponseMutedEnabled = prefs.autoResponseMutedEnabled,
                autoResponseMutedMessage = prefs.autoResponseMutedMessage,
            ),
        )
    }

    // ---- Per-Account Chat & IM Logs (Zero-Permission App-Private Storage) ----------------------

    private fun connectedSelfName(): String? = if (session.state.value == ConnectionState.CONNECTED) {
        session.selfName?.takeIf { it.isNotBlank() }
    } else {
        null
    }

    private fun activeGridAndResident(): Pair<String, String> {
        val connectedOrConnecting = session.state.value != ConnectionState.DISCONNECTED
        val grid = if (connectedOrConnecting && activeSessionGridKey.isNotBlank()) {
            activeSessionGridKey.trim()
        } else {
            prefs.gridKey.ifBlank { Grid.AGNI.key }
        }
        val name = connectedSelfName()
            ?: (if (connectedOrConnecting) activeSessionResidentName.trim().takeIf { it.isNotEmpty() } else null)
            ?: prefs.rememberedName.ifBlank { "resident" }
        return grid to name
    }

    fun activeAccountKey(): String {
        val (grid, name) = activeGridAndResident()
        return prefs.canonicalAccountScope(grid, name)
    }

    fun refreshOutfitLookbookState() {
        pinnedOutfitIds.value = outfitLookbookStore.loadPinnedIds(activeAccountKey())
        outfitThumbnailRevision.value += 1L
    }

    fun togglePinnedOutfit(folderId: UUID): Boolean {
        val updated = outfitLookbookStore.togglePinned(activeAccountKey(), folderId)
        pinnedOutfitIds.value = updated
        return folderId in updated
    }

    fun saveOutfitThumbnail(
        folderId: UUID,
        bitmap: android.graphics.Bitmap,
    ): Boolean {
        val ok = outfitLookbookStore.saveThumbnail(activeAccountKey(), folderId, bitmap)
        if (ok) {
            outfitThumbnailRevision.value += 1L
        }
        return ok
    }

    fun loadOutfitThumbnailBitmap(folderId: UUID): android.graphics.Bitmap? = outfitLookbookStore.loadThumbnailBitmap(activeAccountKey(), folderId)

    fun deleteOutfitLookbookEntry(folderId: UUID) {
        pinnedOutfitIds.value = outfitLookbookStore.deleteOutfit(activeAccountKey(), folderId)
        outfitThumbnailRevision.value += 1L
    }

    fun reloadContactSets() {
        contactSetState.value = prefs.loadContactSets(activeAccountKey())
    }

    /** Shared cross-surface resolver for Contact Set colors, badges, aliases, and presence alert rules. */
    fun resolveContactSet(
        residentId: UUID?,
        isBlocked: Boolean = false,
    ): ResolvedContactSetInfo = ContactSets.resolve(
        state = contactSetState.value,
        residentId = residentId,
        isBlocked = isBlocked,
    )

    private fun updateContactSetsState(transform: (ContactSetState) -> ContactSetState) {
        val current = contactSetState.value
        val updated = transform(current)
        if (updated == current) return
        contactSetState.value = updated
        prefs.saveContactSets(activeAccountKey(), updated)
    }

    fun createContactSet(
        name: String,
        colorArgb: Long = ContactSets.DEFAULT_COLOR_ARGB,
        notifyPresence: Boolean = true,
        sortByOnline: Boolean = true,
        memberIds: Collection<UUID> = emptyList(),
    ) {
        updateContactSetsState { state ->
            ContactSets.createSet(
                state = state,
                name = name,
                colorArgb = colorArgb,
                notifyPresence = notifyPresence,
                sortByOnline = sortByOnline,
                memberIds = memberIds,
            )
        }
    }

    fun updateContactSet(
        setId: String,
        name: String,
        colorArgb: Long,
        notifyPresence: Boolean,
        sortByOnline: Boolean,
    ) {
        updateContactSetsState { state ->
            ContactSets.updateSet(
                state = state,
                setId = setId,
                name = name,
                colorArgb = colorArgb,
                notifyPresence = notifyPresence,
                sortByOnline = sortByOnline,
            )
        }
    }

    fun deleteContactSet(setId: String) {
        updateContactSetsState { state -> ContactSets.deleteSet(state, setId) }
    }

    fun setContactSetMembership(
        setId: String,
        residentId: UUID,
        isMember: Boolean,
    ) {
        updateContactSetsState { state ->
            ContactSets.setMembership(state, setId, residentId, isMember)
        }
    }

    fun setContactSetMembers(
        setId: String,
        memberIds: Collection<UUID>,
    ) {
        updateContactSetsState { state ->
            ContactSets.setMembers(state, setId, memberIds)
        }
    }

    fun setContactAlias(
        residentId: UUID,
        alias: String?,
    ) {
        updateContactSetsState { state ->
            ContactSets.setAlias(state, residentId, alias)
        }
    }

    /**
     * Rate-limited batch teleport offer sender for Contact Sets.
     * Enforces connection checks, self/null filtering, a recipient cap, and a safe inter-offer delay
     * to prevent accidental grid spam.
     */
    fun offerBatchTeleport(
        recipientIds: Collection<UUID>,
        message: String = "Join me",
        onComplete: ((sentCount: Int) -> Unit)? = null,
    ) {
        val selfId = session.selfId
        val targets = recipientIds
            .asSequence()
            .filter { it != Messages.NULL_UUID && it != selfId }
            .distinct()
            .take(ContactSets.MAX_BATCH_TELEPORT_RECIPIENTS)
            .toList()
        if (targets.isEmpty() || session.state.value != ConnectionState.CONNECTED) {
            onComplete?.invoke(0)
            return
        }
        val cleanMessage = message.trim().ifEmpty { "Join me" }
        batchTeleportJob?.cancel()
        batchTeleportJob = scope.launch {
            var sent = 0
            for ((index, targetId) in targets.withIndex()) {
                if (session.state.value != ConnectionState.CONNECTED) break
                val ok = runCatching {
                    session.offerTeleport(targetId, cleanMessage)
                }.isSuccess
                if (ok) sent++
                if (index + 1 < targets.size) {
                    delay(ContactSets.BATCH_TELEPORT_INTERVAL_MS)
                }
            }
            onComplete?.invoke(sent)
        }
    }

    /**
     * Captures a downscaled (`<= 256x320`) candidate outfit thumbnail bitmap from the live 3D
     * viewport hook if active, falling back to [lastCapturedSnapshot].
     */
    suspend fun captureOutfitCandidateBitmap(): android.graphics.Bitmap? {
        val liveSnap = runCatching {
            activeWorldCaptureHook?.invoke(false, true, false)?.snapshot
        }.getOrNull()
        if (liveSnap != null) {
            lastCapturedSnapshot.value = liveSnap
        }
        val snapshot = liveSnap ?: lastCapturedSnapshot.value ?: return null
        return withContext(Dispatchers.Default) {
            val decoded = runCatching {
                android.graphics.BitmapFactory.decodeByteArray(snapshot.jpegBytes, 0, snapshot.jpegBytes.size)
            }.getOrNull() ?: return@withContext null
            val scaled = OutfitLookbookStore.downscaleThumbnail(decoded)
            if (scaled !== decoded && !decoded.isRecycled) {
                decoded.recycle()
            }
            scaled
        }
    }

    internal fun legacyActiveAccountKey(): String {
        val (grid, name) = activeGridAndResident()
        return "${grid}_$name"
    }

    fun activeAccountLabel(): String = connectedSelfName() ?: prefs.rememberedName.ifBlank { "Resident" }

    fun setChatLogsEnabled(enabled: Boolean) {
        prefs.chatLogsEnabled = enabled
        chatLogsEnabled.value = enabled
    }

    // ---- On-Device ML Kit Chat Translation -----------------------------------------------------

    fun setChatTranslationTargetLanguage(languageCode: String) {
        val normalized = SupportedTranslationLanguages.normalizeCode(languageCode) ?: "en"
        prefs.chatTranslationTargetLanguage = normalized
        chatTranslationTargetLanguage.value = normalized
    }

    fun setChatTranslationLocalAuto(enabled: Boolean) {
        prefs.chatTranslationLocalAuto = enabled
        chatTranslationLocalAuto.value = enabled
    }

    fun setChatTranslationThreadAuto(
        threadId: String,
        enabled: Boolean,
    ) {
        val updated = if (enabled) {
            chatTranslationAutoThreadIds.value + threadId
        } else {
            chatTranslationAutoThreadIds.value - threadId
        }
        prefs.chatTranslationAutoThreadIds = updated
        chatTranslationAutoThreadIds.value = updated
    }

    fun toggleChatTranslationThreadAuto(threadId: String) {
        setChatTranslationThreadAuto(threadId, threadId !in chatTranslationAutoThreadIds.value)
    }

    /** Silence group chat alerts, notifications, and unread badges for [groupId] with [duration]. */
    fun silenceGroup(
        groupId: UUID,
        duration: GroupSilenceDuration,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        synchronized(groupChatSilenceLock) {
            val pruned = _groupChatSilence.value.pruneExpired(nowMs)
            val next = when (duration) {
                GroupSilenceDuration.UNTIL_RELOG -> {
                    val nextPersisted = pruned.persisted - groupId
                    prefs.saveGroupChatMuteRules(nextPersisted, nowMs = nowMs)
                    GroupChatSilenceState(
                        persisted = nextPersisted,
                        untilRelog = pruned.untilRelog + groupId,
                    )
                }

                GroupSilenceDuration.INDEFINITE -> {
                    val nextPersisted = pruned.persisted + (groupId to PersistedGroupSilence.Indefinite)
                    prefs.saveGroupChatMuteRules(nextPersisted, nowMs = nowMs)
                    GroupChatSilenceState(
                        persisted = nextPersisted,
                        untilRelog = pruned.untilRelog - groupId,
                    )
                }

                GroupSilenceDuration.FIFTEEN_MINUTES,
                GroupSilenceDuration.ONE_HOUR,
                -> {
                    val durationMs = duration.durationMs ?: 0L
                    val nextPersisted = pruned.persisted + (groupId to PersistedGroupSilence.SnoozedUntil(nowMs + durationMs))
                    prefs.saveGroupChatMuteRules(nextPersisted, nowMs = nowMs)
                    GroupChatSilenceState(
                        persisted = nextPersisted,
                        untilRelog = pruned.untilRelog - groupId,
                    )
                }
            }
            _groupChatSilence.value = next
        }
        backgroundNotifications.clearGroupChat(groupId)
        session.refreshChatUnreadState()
    }

    /** Immediately restore foreground sounds, background notifications, and unread badges for [groupId]. */
    fun unmuteGroup(
        groupId: UUID,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        synchronized(groupChatSilenceLock) {
            val pruned = _groupChatSilence.value.pruneExpired(nowMs)
            val nextPersisted = pruned.persisted - groupId
            prefs.saveGroupChatMuteRules(nextPersisted, nowMs = nowMs)
            _groupChatSilence.value = GroupChatSilenceState(
                persisted = nextPersisted,
                untilRelog = pruned.untilRelog - groupId,
            )
        }
        session.refreshChatUnreadState()
    }

    internal fun clearUntilRelogGroupSnoozes() {
        val cleared = synchronized(groupChatSilenceLock) {
            val current = _groupChatSilence.value
            if (current.untilRelog.isEmpty()) {
                false
            } else {
                _groupChatSilence.value = current.copy(untilRelog = emptySet())
                true
            }
        }
        if (cleared) {
            session.refreshChatUnreadState()
        }
    }

    internal fun reloadPersistedGroupChatSilence(
        gridScope: String,
        clearUntilRelog: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        synchronized(groupChatSilenceLock) {
            val reloaded = prefs.loadGroupChatMuteRules(gridScope = gridScope, nowMs = nowMs)
            val currentUntilRelog = if (clearUntilRelog) emptySet() else _groupChatSilence.value.untilRelog
            _groupChatSilence.value = GroupChatSilenceState(
                persisted = reloaded,
                untilRelog = currentUntilRelog,
            )
        }
        session.refreshChatUnreadState()
    }

    fun setChatTranslationWifiOnly(wifiOnly: Boolean) {
        prefs.chatTranslationWifiOnly = wifiOnly
        chatTranslationWifiOnly.value = wifiOnly
    }

    fun defaultChatLogDisplayWindow(): Int = if (deviceTier == DeviceTier.CONSTRAINED) {
        ChatLogStore.CONSTRAINED_DISPLAY_WINDOW
    } else {
        ChatLogStore.DEFAULT_DISPLAY_WINDOW
    }

    suspend fun loadChatLogs(): List<ChatLogRecord> = withContext(Dispatchers.IO) {
        chatLogStore.loadAll(activeAccountKey(), legacyActiveAccountKey())
    }

    suspend fun loadChatLogWindow(
        query: String = "",
        channelKey: String = ChatLogStore.CHANNEL_ALL,
        limit: Int = defaultChatLogDisplayWindow(),
    ): ChatLogWindow = withContext(Dispatchers.IO) {
        chatLogStore.loadWindow(
            accountKey = activeAccountKey(),
            query = query,
            channelKey = channelKey,
            limit = limit,
            legacyAccountKey = legacyActiveAccountKey(),
        )
    }

    suspend fun exportChatLogsToStream(
        output: java.io.OutputStream,
        query: String = "",
        channelKey: String = ChatLogStore.CHANNEL_ALL,
        channelLabel: String = "All Channels",
    ): Int = withContext(Dispatchers.IO) {
        chatLogStore.exportPlainText(
            accountKey = activeAccountKey(),
            output = output,
            accountLabel = activeAccountLabel(),
            query = query,
            channelKey = channelKey,
            channelLabel = channelLabel,
            legacyAccountKey = legacyActiveAccountKey(),
        )
    }

    suspend fun clearChatLogs() = withContext(Dispatchers.IO) {
        chatHydrationJob?.cancel()
        chatHydrationJob = null
        chatLogStore.clear(activeAccountKey(), legacyActiveAccountKey())
        session.clearHistoricalChat()
    }

    fun updateLindenSpendGuardrails(config: LindenSpendGuardrailConfig) {
        lindenLedger.updateSpendGuardrails(activeAccountKey(), config)
    }

    suspend fun clearLindenLedger() {
        lindenLedger.clearHistory(activeAccountKey())
    }

    // ---- Built-In Client-Side Animation Overrider (AO) -----------------------------------------

    private fun evaluateAoNow(forceNextStand: Boolean = false) {
        val hudSources = session.scene.activeHudAnimationSources(session.selfId)
        val hudConflict = hudSources.isNotEmpty()
        val hudSourceName = hudSources.firstOrNull()?.let { hud ->
            hud.attachItemId
                ?.let { session.inventory.value.findItem(it)?.name }
                ?.takeIf { it.isNotBlank() }
                ?: "HUD AO"
        }
        val (updates, runtime) = aoController.evaluate(
            profile = aoProfile.value,
            locomotion = session.locomotion.value,
            nowMs = System.currentTimeMillis(),
            forceNextStand = forceNextStand,
            hudAoConflictDetected = hudConflict,
            hudAoConflictSourceName = hudSourceName,
        )
        aoRuntime.value = runtime
        if (updates.isNotEmpty() && session.state.value == ConnectionState.CONNECTED) {
            session.sendAnimations(updates)
        }
    }

    private fun updateAoProfile(transform: (AoProfile) -> AoProfile) {
        val updated = transform(aoProfile.value)
        aoProfile.value = updated
        prefs.saveAoProfile(activeAccountKey(), updated, legacyActiveAccountKey())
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
        yieldToHudAo: Boolean? = null,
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
                        yieldToHudAo = yieldToHudAo ?: set.yieldToHudAo,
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
        val removedScope = prefs.canonicalAccountScope(profile.gridKey, profile.residentName)
        val _ = outfitLookbookStore.clearAccount(removedScope)
        lindenLedger.clearAccount(removedScope)
        savedAccounts.value = prefs.removeSavedAccount(profile.gridKey, profile.residentName)
        cachedFavoritesRevision.value += 1L
        refreshOutfitLookbookState()
    }

    /**
     * Switch cleanly to a saved alt profile. If currently logged in, logs out first; if a saved
     * Keystore password exists and grid ToS is already accepted, signs right in automatically,
     * otherwise lands on LoginScreen pre-filled for that alt.
     */
    fun switchToSavedAccount(profile: SavedAccountProfile) {
        userWantsConnected = false
        retainedGrid = null
        retainedSecret = ""
        retainedRemember = false
        autoReconnectController.cancel()
        refreshActiveGrid()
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
            retainedGrid = null
            prefs.gridKey = profile.gridKey
            refreshActiveGrid()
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

    // ---- Shopping Tools: Guided Boxed-Object Quick Unpacker ----

    fun dismissUnpackProgress() {
        boxUnpackCoordinator.dismiss()
    }

    /** Manual safe recovery invoked when the resident taps Take Box on the unconfirmed banner. */
    fun takeUnpackedBox(localId: Long) {
        if (session.state.value == ConnectionState.CONNECTED) {
            val _ = runCatching { session.takeObject(localId) }
        }
        boxUnpackCoordinator.dismiss()
    }

    /** Manual cleanup invoked only when the resident explicitly confirms box deletion. */
    fun deleteUnpackedBox(localId: Long) {
        if (session.state.value == ConnectionState.CONNECTED) {
            val _ = runCatching { session.deleteObject(localId) }
        }
        boxUnpackCoordinator.dismiss()
    }

    /**
     * Unpacks a boxed Inventory object (`assetType == 6`) via [BoxUnpackCoordinator].
     * Never calls `deleteObject`.
     */
    fun unpackBoxItem(item: InventoryItem) {
        boxUnpackCoordinator.unpackBoxItem(item)
    }

    /**
     * Non-destructive in-world unpack helper for already-rezzed boxes (`WorldActionSheet` and
     * `BuildStudioSheet`) via [BoxUnpackCoordinator].
     */
    fun unpackRezzedObject(
        obj: SimObject,
        displayName: String? = null,
        alsoWear: Boolean = false,
    ) {
        boxUnpackCoordinator.unpackRezzedObject(obj, displayName, alsoWear)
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
        boxUnpackCoordinator.recordDelivery(
            itemName = name,
            summary = if (confirmed) {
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
 * Returns true when [ViewerHost.login] may eagerly sync [ViewerService] at login start:
 * either the app is in the foreground (safe to call `startForegroundService` on Android 12+)
 * or [ViewerService] is already running (safe to update in place during background auto-reconnect).
 */
internal fun shouldSyncForegroundServiceAtLoginStart(
    appInForeground: Boolean,
    serviceRunning: Boolean,
): Boolean = appInForeground || serviceRunning

/**
 * Returns true when starting or updating [LocalGridService] via `startForegroundService` is safe:
 * either the app is in the foreground (allowed on Android 12+) or [LocalGridService] is already
 * running (safe to update in place while the app is in the background).
 */
internal fun shouldStartLocalGridForegroundService(
    appInForeground: Boolean,
    serviceRunning: Boolean,
): Boolean = appInForeground || serviceRunning

/**
 * Guards [LocalGridService] foreground startup against Android 12+ background start restrictions,
 * keeping `prefs.localGridEnabled` unchanged and publishing [LOCAL_GRID_BACKGROUND_START_MESSAGE]
 * when denied from the background.
 */
internal fun startLocalGridForegroundService(
    appInForeground: Boolean,
    serviceRunning: Boolean,
    currentStatus: LocalGridStatus,
    currentLocalGridEnabled: Boolean,
    setLocalGridEnabled: (Boolean) -> Unit,
    setLocalGridShareable: () -> Unit,
    updateStatus: (LocalGridStatus) -> Unit,
    startForegroundService: () -> Unit,
) {
    if (!shouldStartLocalGridForegroundService(
            appInForeground = appInForeground,
            serviceRunning = serviceRunning,
        )
    ) {
        updateStatus(LocalGridStatus.Failed(LOCAL_GRID_BACKGROUND_START_MESSAGE))
        return
    }
    setLocalGridEnabled(true)
    setLocalGridShareable()
    if (currentStatus !is LocalGridStatus.Hosting) {
        updateStatus(LocalGridStatus.Starting)
    }
    try {
        startForegroundService()
    } catch (e: Exception) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
            setLocalGridEnabled(currentLocalGridEnabled)
            updateStatus(LocalGridStatus.Failed(LOCAL_GRID_BACKGROUND_START_MESSAGE))
        } else {
            setLocalGridEnabled(false)
            updateStatus(
                LocalGridStatus.Failed(e.message ?: "Could not start Local Region foreground service"),
            )
        }
    }
}

/**
 * Polls live connectivity and wakes any scheduled auto-reconnect backoff when the app returns to
 * the foreground. [refreshConnectivity] runs before [wakeScheduledBackoff] so `NetworkMonitor`
 * reflects live capabilities before the wake signal fires.
 */
internal fun resumeConnectivityAndReconnectOnForegroundReturn(
    connectionState: ConnectionState,
    autoReconnectActive: Boolean,
    refreshConnectivity: () -> Unit,
    wakeScheduledBackoff: () -> Unit,
) {
    if (connectionState != ConnectionState.DISCONNECTED || autoReconnectActive) {
        refreshConnectivity()
    }
    if (autoReconnectActive) {
        wakeScheduledBackoff()
    }
}

/**
 * Formats the [ViewerService] foreground notification status text for active [AutoReconnectState]
 * phases, matching the `autoReconnectState` collector in [ViewerHost].
 */
internal fun formatAutoReconnectStatusText(state: AutoReconnectState): String? = when (state) {
    is AutoReconnectState.WaitingForNetwork -> "Waiting for network…"
    is AutoReconnectState.Scheduled -> "Reconnecting (${state.attempt}/${state.maxAttempts})…"
    is AutoReconnectState.Attempting -> "Reconnecting (${state.attempt}/${state.maxAttempts})…"
    AutoReconnectState.Idle, is AutoReconnectState.Exhausted -> null
}

/**
 * Returns `true` when [state] represents an active auto-reconnect lifecycle (`WaitingForNetwork`,
 * `Scheduled`, or `Attempting`), and `false` for terminal/inactive states (`Idle`, `Exhausted`).
 */
internal fun isAutoReconnectStateActive(state: AutoReconnectState): Boolean = state.isActive

/**
 * Resolves the effective [ConnectionState] for [ViewerService] notifications, Wi-Fi lock policy,
 * and reconciliation. While auto-reconnect is active (`autoReconnectActive == true`, defaulting to
 * `autoReconnectState.isActive`) and the live transport is `DISCONNECTED`, treats `DISCONNECTED`
 * as `RECONNECTING` so foreground service protection, Wi-Fi locks, and reconnecting titles remain
 * intact across waits, backoffs, and reconnect login attempts. Otherwise, while
 * `LoginClient.login()` is in flight (`loginInProgress == true`), treats `DISCONNECTED` as
 * `CONNECTING` so the foreground notification shows connecting status without publishing online
 * presence.
 */
internal fun resolveForegroundServiceConnectionState(
    connectionState: ConnectionState,
    loginInProgress: Boolean = false,
    autoReconnectState: AutoReconnectState = AutoReconnectState.Idle,
    autoReconnectActive: Boolean = autoReconnectState.isActive,
): ConnectionState = when {
    connectionState == ConnectionState.DISCONNECTED && autoReconnectActive -> ConnectionState.RECONNECTING
    connectionState == ConnectionState.DISCONNECTED && loginInProgress -> ConnectionState.CONNECTING
    else -> connectionState
}

/**
 * Returns `true` when the resolved effective connection state should keep session power/Wi-Fi
 * locks active (`CONNECTED`, `CONNECTING`, or `RECONNECTING`).
 */
internal fun isEffectiveSessionActive(
    connectionState: ConnectionState,
    loginInProgress: Boolean = false,
    autoReconnectActive: Boolean = false,
): Boolean {
    val effectiveState = resolveForegroundServiceConnectionState(
        connectionState = connectionState,
        loginInProgress = loginInProgress,
        autoReconnectActive = autoReconnectActive,
    )
    return effectiveState == ConnectionState.CONNECTED ||
        effectiveState == ConnectionState.CONNECTING ||
        effectiveState == ConnectionState.RECONNECTING
}

/**
 * Resolves the active [Grid] for [ViewerHost.activeGrid]. Returns [retainedGrid] only when a
 * Linden session is active or auto-reconnecting and the retained grid still exists in built-in
 * grids or [customGrids]; otherwise falls back to [Grid.byKey] for [selectedGridKey].
 */
internal fun resolveActiveGridState(
    retainedGrid: Grid?,
    lindenSessionActiveOrReconnecting: Boolean,
    selectedGridKey: String,
    customGrids: List<Grid>,
): Grid {
    if (retainedGrid != null && lindenSessionActiveOrReconnecting) {
        val retainedKey = retainedGrid.key.trim().lowercase(Locale.ROOT)
        val exists = Grid.ALL.any { it.key.trim().lowercase(Locale.ROOT) == retainedKey } ||
            customGrids.any { it.key.trim().lowercase(Locale.ROOT) == retainedKey }
        if (exists) return retainedGrid
    }
    return Grid.byKey(selectedGridKey, customGrids)
}

/**
 * Returns true when a cancelled or failed login attempt should stop [ViewerService]:
 * the session is still disconnected, auto-reconnect is not active, and no newer `loginJob`
 * has replaced the aborted login attempt.
 */
internal fun shouldStopForegroundServiceOnLoginAbort(
    connectionState: ConnectionState,
    autoReconnectActive: Boolean,
    replacedByNewerLogin: Boolean = false,
): Boolean = connectionState == ConnectionState.DISCONNECTED && !autoReconnectActive && !replacedByNewerLogin

/**
 * Reconciles [ViewerService] on foreground return when the session is [ConnectionState.CONNECTING],
 * [ConnectionState.RECONNECTING], or [ConnectionState.CONNECTED] (or when auto-reconnect or a
 * login request is active while [connectionState] is still [ConnectionState.DISCONNECTED]).
 * If [ViewerService] is not yet running, invokes [onStartService] before [onSync] so backgrounded
 * sessions recover foreground service protection immediately on foreground return.
 * Extracted as an internal top-level helper so pure-JVM tests can verify the exact gating.
 */
internal fun reconcileForegroundServiceOnForegroundReturn(
    connectionState: ConnectionState,
    serviceRunning: Boolean = ViewerService.isRunning,
    loginInProgress: Boolean = false,
    autoReconnectState: AutoReconnectState = AutoReconnectState.Idle,
    autoReconnectActive: Boolean = autoReconnectState.isActive,
    onStartService: ((statusText: String) -> Unit)? = null,
    onSync: (statusText: String) -> Unit,
): Boolean {
    val effectiveState = resolveForegroundServiceConnectionState(
        connectionState = connectionState,
        loginInProgress = loginInProgress,
        autoReconnectState = autoReconnectState,
        autoReconnectActive = autoReconnectActive,
    )
    val statusText = when (effectiveState) {
        ConnectionState.CONNECTING -> "Connecting…"
        ConnectionState.RECONNECTING -> formatAutoReconnectStatusText(autoReconnectState) ?: "Reconnecting…"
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
    openMcpControlCenter: () -> Unit = {},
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

        NotificationDestination.MCP_CONTROL_CENTER -> {
            openMcpControlCenter()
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
internal fun resolveCriticalReadFlag(
    isAutoReconnect: Boolean,
    criticalMessageSeenGridKey: String?,
    gridKey: String,
): Boolean = !isAutoReconnect && criticalMessageSeenGridKey == gridKey

internal fun shouldRecordCriticalMessageSeen(
    isAutoReconnect: Boolean,
    failureCode: String?,
): Boolean = !isAutoReconnect && failureCode == "critical_message"

private sealed class ReconnectAttemptOutcome {
    data object Connected : ReconnectAttemptOutcome()
    data object NeedsMfa : ReconnectAttemptOutcome()
    data class PermanentFailure(val code: String?) : ReconnectAttemptOutcome()
    data object Retry : ReconnectAttemptOutcome()
    data object UserAborted : ReconnectAttemptOutcome()
}

internal suspend fun awaitReconnectAttempt(
    userWantsConnected: StateFlow<Boolean>,
    connectionState: StateFlow<ConnectionState>,
    loginUiState: StateFlow<LoginUi>,
    onNeedsMfa: () -> Unit,
    onPermanentFailure: (code: String?) -> Unit = { _ -> onNeedsMfa() },
    onTimeoutCleanup: suspend () -> Unit,
    timeoutMs: Long = 45_000L,
): ReconnectAttemptResult {
    var seenAttemptActivity = false
    val outcome = withTimeoutOrNull(timeoutMs) {
        combine(
            userWantsConnected,
            connectionState,
            loginUiState,
        ) { wantsConnected, state, ui ->
            Triple(wantsConnected, state, ui)
        }.mapNotNull { (wantsConnected, state, ui) ->
            when {
                !wantsConnected -> ReconnectAttemptOutcome.UserAborted

                state == ConnectionState.CONNECTED -> ReconnectAttemptOutcome.Connected

                ui is LoginUi.NeedsMfa -> ReconnectAttemptOutcome.NeedsMfa

                ui is LoginUi.Failed && state == ConnectionState.DISCONNECTED -> {
                    if (LoginRetryClassifier.classify(ui.code) == ReconnectAttemptResult.ABORT) {
                        ReconnectAttemptOutcome.PermanentFailure(ui.code)
                    } else {
                        ReconnectAttemptOutcome.Retry
                    }
                }

                state == ConnectionState.CONNECTING || ui is LoginUi.Working -> {
                    seenAttemptActivity = true
                    null
                }

                seenAttemptActivity && state == ConnectionState.DISCONNECTED && ui is LoginUi.Idle -> {
                    ReconnectAttemptOutcome.Retry
                }

                else -> null
            }
        }.first()
    }

    return when (outcome) {
        ReconnectAttemptOutcome.Connected -> ReconnectAttemptResult.CONNECTED

        ReconnectAttemptOutcome.NeedsMfa -> {
            onNeedsMfa()
            ReconnectAttemptResult.ABORT
        }

        is ReconnectAttemptOutcome.PermanentFailure -> {
            onPermanentFailure(outcome.code)
            ReconnectAttemptResult.ABORT
        }

        ReconnectAttemptOutcome.Retry -> ReconnectAttemptResult.RETRY

        ReconnectAttemptOutcome.UserAborted -> {
            onTimeoutCleanup()
            ReconnectAttemptResult.ABORT
        }

        null -> {
            if (!userWantsConnected.value) {
                onTimeoutCleanup()
                ReconnectAttemptResult.ABORT
            } else if (connectionState.value == ConnectionState.CONNECTED) {
                ReconnectAttemptResult.CONNECTED
            } else {
                onTimeoutCleanup()
                ReconnectAttemptResult.RETRY
            }
        }
    }
}

internal enum class IncomingCallAlertMode {
    NONE,
    FOREGROUND_RINGTONE,
    PENDING_POLICY_WARMUP,
    BACKGROUND_NOTIFICATION,
}

internal data class IncomingCallAlertSnapshot(
    val incoming: app.linkpoint.core.voice.IncomingVoiceCall?,
    val doNotDisturb: Boolean,
    val notifyIncomingVoiceCalls: Boolean,
    val appInForeground: Boolean,
    val silencedCallId: String?,
    val audioPolicyState: SystemAudioPolicyGate.PolicyState = SystemAudioPolicyGate.PolicyState(
        isCacheWarm = true,
        revision = 0L,
    ),
)

internal fun incomingCallAlertSnapshots(
    incomingCall: kotlinx.coroutines.flow.Flow<app.linkpoint.core.voice.IncomingVoiceCall?>,
    doNotDisturb: kotlinx.coroutines.flow.Flow<Boolean>,
    notifyIncomingVoiceCalls: kotlinx.coroutines.flow.Flow<Boolean>,
    appInForeground: kotlinx.coroutines.flow.Flow<Boolean>,
    silencedIncomingCallId: kotlinx.coroutines.flow.Flow<String?>,
    audioPolicyState: kotlinx.coroutines.flow.Flow<SystemAudioPolicyGate.PolicyState>,
): kotlinx.coroutines.flow.Flow<IncomingCallAlertSnapshot> {
    val base = kotlinx.coroutines.flow.combine(
        incomingCall,
        doNotDisturb,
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
    }
    return kotlinx.coroutines.flow.combine(base, audioPolicyState) { snap, policyState ->
        snap.copy(audioPolicyState = policyState)
    }
}

/** Returns true only when an incoming voice call is ringing and Do Not Disturb is off. */
internal fun shouldShowIncomingVoiceCallNotification(
    incoming: app.linkpoint.core.voice.IncomingVoiceCall?,
    doNotDisturb: Boolean,
): Boolean = incoming != null && !doNotDisturb

/**
 * Returns true when a missed voice call may post an Android notification:
 * Do Not Disturb is off, missed voice call alerts are enabled, and the app is backgrounded.
 */
internal fun shouldPostMissedVoiceCallNotification(
    doNotDisturb: Boolean,
    notifyMissedVoiceCalls: Boolean,
    appInForeground: Boolean,
): Boolean = !doNotDisturb && notifyMissedVoiceCalls && !appInForeground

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
 * the Incoming Voice Calls preference, foreground/background state, OS audio policy readiness, and
 * foreground Silence state.
 */
internal fun resolveIncomingCallAlertMode(
    incoming: app.linkpoint.core.voice.IncomingVoiceCall?,
    doNotDisturb: Boolean,
    notifyIncomingVoiceCalls: Boolean,
    appInForeground: Boolean,
    silencedCallId: String?,
    audioPolicyWarm: Boolean = true,
): IncomingCallAlertMode {
    if (!shouldShowIncomingVoiceCallNotification(incoming, doNotDisturb) || !notifyIncomingVoiceCalls) {
        return IncomingCallAlertMode.NONE
    }
    if (silencedCallId != null && silencedCallId == incoming?.callId) return IncomingCallAlertMode.NONE
    return if (appInForeground) {
        if (audioPolicyWarm) {
            IncomingCallAlertMode.FOREGROUND_RINGTONE
        } else {
            IncomingCallAlertMode.PENDING_POLICY_WARMUP
        }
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
): Boolean = !shouldSuppressSessionErrorBugReport(notice, state) && !notice.expectedUserError

internal data class AoStandCycleScheduleState(
    val connected: Boolean,
    val foregroundCycleEnabled: Boolean,
    val aoEnabled: Boolean,
    val isStanding: Boolean,
    val yieldedToHudAo: Boolean = false,
    val standCount: Int,
    val standCycleSeconds: Int,
) {
    val shouldCycle: Boolean
        get() = connected && foregroundCycleEnabled && aoEnabled && isStanding && !yieldedToHudAo && standCount >= 2

    val cycleIntervalMs: Long
        get() = standCycleSeconds.coerceIn(5, 600) * 1_000L
}

/**
 * Event-driven scheduler for client-side AO stand cycling.
 * Suspends with zero wakeups whenever disconnected, backgrounded, AO-disabled, not standing,
 * yielded to a worn HUD AO, or configured with fewer than two stand animations. When all
 * conditions hold, sleeps for the exact remaining `standCycleSeconds` duration before invoking [onCycle].
 */
internal suspend fun runAoStandCycleScheduler(
    connectionState: StateFlow<ConnectionState>,
    powerProfile: StateFlow<BackgroundPowerProfile>,
    aoProfile: StateFlow<AoProfile>,
    locomotion: StateFlow<AoLocomotionState>,
    aoRuntime: StateFlow<AoRuntimeState> = MutableStateFlow(AoRuntimeState()),
    remainingDelayMs: (cycleIntervalMs: Long) -> Long = { it },
    onCycle: () -> Unit,
) {
    combine(
        connectionState,
        powerProfile,
        aoProfile,
        locomotion,
        aoRuntime,
    ) { conn, power, profile, loco, runtime ->
        val activeSet = profile.activeSet()
        AoStandCycleScheduleState(
            connected = conn == ConnectionState.CONNECTED,
            foregroundCycleEnabled = power.aoStandCycleEnabled,
            aoEnabled = profile.enabled,
            isStanding = loco.detectSlot() == AoSlot.STAND,
            yieldedToHudAo = runtime.yieldedToHudAo,
            standCount = activeSet.animationsFor(AoSlot.STAND).size,
            standCycleSeconds = activeSet.standCycleSeconds,
        )
    }
        .distinctUntilChanged()
        .collectLatest { schedule ->
            if (!schedule.shouldCycle) return@collectLatest
            val intervalMs = schedule.cycleIntervalMs
            while (currentCoroutineContext().isActive) {
                val waitMs = remainingDelayMs(intervalMs).coerceIn(1L, intervalMs)
                delay(waitMs)
                onCycle()
            }
        }
}

/**
 * Returns `true` when starting a login should immediately clear queued outbound chat and session
 * notifications because the target grid or resident differs from the previous session.
 * Same-grid, same-account auto-reconnect returns `false` so queued messages survive transient drops.
 */
internal fun shouldClearSessionStateOnLogin(
    isAutoReconnect: Boolean,
    previousGridKey: String?,
    targetGridKey: String?,
    previousResidentName: String?,
    targetResidentName: String?,
): Boolean {
    if (isAutoReconnect) return false
    val prevGrid = OutboundChatQueue.normalizeGridKey(previousGridKey)
    val nextGrid = OutboundChatQueue.normalizeGridKey(targetGridKey)
    if (prevGrid != null && nextGrid != null && prevGrid != nextGrid) {
        return true
    }
    val prevName = previousResidentName?.trim().orEmpty()
    val nextName = targetResidentName?.trim().orEmpty()
    return prevName.isNotEmpty() && nextName.isNotEmpty() && !prevName.equals(nextName, ignoreCase = true)
}

/**
 * Resolves a human-readable display label for a per-grid cache directory key by matching built-in
 * grid presets (`AGNI`, `ADITI`, `OSGRID`, `KITELY`, `LOCAL`, etc.) and saved [customGrids] via
 * [GridCacheKey.fromGrid], falling back to the raw [gridKey] for orphaned or unknown directories.
 */
internal fun resolveGridCacheDisplayLabel(
    gridKey: String,
    customGrids: Iterable<Grid>,
): String {
    val normalized = GridCacheKey.sanitize(gridKey)
    Grid.ALL.firstOrNull { GridCacheKey.fromGrid(it) == normalized }?.let { return it.label }
    customGrids.firstOrNull { GridCacheKey.fromGrid(it) == normalized }?.let { return it.label }
    return gridKey
}

internal const val METERED_TRAFFIC_FOREGROUND_POLL_INTERVAL_MS =
    CellularDataSaverPolicy.DEFAULT_FOREGROUND_POLL_INTERVAL_MS
internal const val METERED_TRAFFIC_BACKGROUND_POLL_INTERVAL_MS =
    CellularDataSaverPolicy.DEFAULT_BACKGROUND_POLL_INTERVAL_MS

private data class MeteredTrafficPollState(
    val isMetered: Boolean,
    val isSessionActive: Boolean,
    val isForeground: Boolean,
    val pollIntervalMs: Long?,
)

/**
 * Event-driven scheduler for periodic metered [MeteredSessionTrafficTracker] sampling.
 * Suspends with zero wakeups when unmetered, disconnected, or backgrounded without a cellular
 * data budget. Samples once on every metered state transition so cumulative byte deltas stay
 * accurate when entering background, returning to foreground, or disconnecting.
 */
internal suspend fun runMeteredTrafficPollingScheduler(
    isMetered: StateFlow<Boolean>,
    connectionState: StateFlow<ConnectionState>,
    appInForeground: StateFlow<Boolean>,
    budgetMb: StateFlow<Int>,
    foregroundIntervalMs: Long = METERED_TRAFFIC_FOREGROUND_POLL_INTERVAL_MS,
    backgroundIntervalMs: Long = METERED_TRAFFIC_BACKGROUND_POLL_INTERVAL_MS,
    onSample: () -> Unit,
) {
    combine(
        isMetered,
        connectionState,
        appInForeground,
        budgetMb,
    ) { metered, connState, foreground, budget ->
        val sessionActive = isEffectiveSessionActive(connState)
        MeteredTrafficPollState(
            isMetered = metered,
            isSessionActive = sessionActive,
            isForeground = foreground,
            pollIntervalMs = CellularDataSaverPolicy.resolveTrafficPollIntervalMs(
                isMetered = metered,
                isSessionActive = sessionActive,
                isForeground = foreground,
                budgetMb = budget,
                foregroundIntervalMs = foregroundIntervalMs,
                backgroundIntervalMs = backgroundIntervalMs,
            ),
        )
    }
        .distinctUntilChanged()
        .collectLatest { state ->
            if (!state.isMetered) return@collectLatest
            onSample()
            val intervalMs = state.pollIntervalMs ?: return@collectLatest
            while (currentCoroutineContext().isActive) {
                delay(intervalMs)
                onSample()
            }
        }
}

/**
 * One-shot cross-screen request to switch to Inventory, resolve [itemId] to its original item
 * (following links), open its parent folder, scroll to it, and briefly highlight it.
 */
data class PendingInventoryRevealRequest(
    val requestId: Long,
    val itemId: UUID,
    val fallbackName: String? = null,
)
