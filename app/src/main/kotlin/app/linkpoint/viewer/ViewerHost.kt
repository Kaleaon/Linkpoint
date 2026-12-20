package app.linkpoint.viewer

import android.annotation.SuppressLint
import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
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
import app.linkpoint.core.cache.CacheLocationChangeResult
import app.linkpoint.core.cache.CacheOverview
import app.linkpoint.core.cache.CachingHttp
import app.linkpoint.core.cache.DiskSpacePolicy
import app.linkpoint.core.cache.ExternalStorageClearLifecycle
import app.linkpoint.core.cache.ExternalStorageContributor
import app.linkpoint.core.cache.ExternalStorageSnapshot
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.cache.PurgeResult
import app.linkpoint.core.chat.AutoReplaceList
import app.linkpoint.core.chat.BoundedTranslationCache
import app.linkpoint.core.chat.SupportedTranslationLanguages
import app.linkpoint.core.chat.UnreadSliceCapture
import app.linkpoint.core.diagnostics.AssetPipelineTelemetry
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.core.diagnostics.DrawnFaceDiagnostics
import app.linkpoint.core.diagnostics.MeshAssetDiagnostics
import app.linkpoint.core.diagnostics.MouselookSelfVisibility
import app.linkpoint.core.diagnostics.NetworkTelemetry
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.diagnostics.SceneDiagnosticLabel
import app.linkpoint.core.diagnostics.SceneDiagnosticsAnalyzer
import app.linkpoint.core.diagnostics.SceneDiagnosticsFormatter
import app.linkpoint.core.diagnostics.SceneDiagnosticsSnapshot
import app.linkpoint.core.diagnostics.SceneMeshScanSummary
import app.linkpoint.core.diagnostics.SceneObjectCategory
import app.linkpoint.core.diagnostics.SceneObjectDiagnostics
import app.linkpoint.core.diagnostics.TextureStreamerTelemetry
import app.linkpoint.core.env.AuroraRenderSettings
import app.linkpoint.core.env.EnvironmentSerializer
import app.linkpoint.core.env.ParsedEnvironmentSettings
import app.linkpoint.core.env.WeatherPreset
import app.linkpoint.core.env.WeatherSettings
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TextureMemoryTier
import app.linkpoint.core.inventory.BrokenLinkScope
import app.linkpoint.core.isWeakOrSoftwareGpuRenderer
import app.linkpoint.core.login.DestinationKind
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.GridInfoClient
import app.linkpoint.core.login.GridLiveInfo
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginFailure
import app.linkpoint.core.login.LoginFailureReason
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.LoginRetryClassifier
import app.linkpoint.core.login.LoginTransportException
import app.linkpoint.core.login.LoginValidationException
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
import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.DisconnectReason
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.LoadUrlValidationResult
import app.linkpoint.core.model.LoadUrlValidator
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.SessionNoticeReason
import app.linkpoint.core.model.TaskInventoryItem
import app.linkpoint.core.model.TaskInventoryLoadState
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.model.TeleportHistoryFilter
import app.linkpoint.core.model.TeleportPhase
import app.linkpoint.core.model.UploadedAssetResult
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
import app.linkpoint.core.net.NetworkTransport
import app.linkpoint.core.net.ReconnectAttemptResult
import app.linkpoint.core.parcel.BanLineMode
import app.linkpoint.core.scene.AnimFetcher
import app.linkpoint.core.scene.AssetBlacklistEntry
import app.linkpoint.core.scene.AssetBlacklistSnapshot
import app.linkpoint.core.scene.AssetBlacklistStore
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.scene.AssetStreamingTier
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.AvatarComplexity
import app.linkpoint.core.scene.AvatarComplexityReport
import app.linkpoint.core.scene.AvatarPoseState
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.core.scene.AvatarRenderOverride
import app.linkpoint.core.scene.BeaconCategory
import app.linkpoint.core.scene.BodyLandmark3D
import app.linkpoint.core.scene.BodyLandmarkType
import app.linkpoint.core.scene.BonePositionOffset
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.core.scene.CameraRail
import app.linkpoint.core.scene.CameraSnapAngle
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.CompiledPoseAnim
import app.linkpoint.core.scene.FaceCaptureFrame
import app.linkpoint.core.scene.FaceRetargetOptions
import app.linkpoint.core.scene.FaceRetargetResult
import app.linkpoint.core.scene.GriefGuardCoordinator
import app.linkpoint.core.scene.GriefGuardIncident
import app.linkpoint.core.scene.GriefGuardState
import app.linkpoint.core.scene.LegacyMaterialFetcher
import app.linkpoint.core.scene.MaterialFetcher
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.MiniMapMarkColor
import app.linkpoint.core.scene.MiniMapState
import app.linkpoint.core.scene.PoseAnimExportOptions
import app.linkpoint.core.scene.PosePreset
import app.linkpoint.core.scene.PoseRetargetOptions
import app.linkpoint.core.scene.PoseRetargetResult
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
import app.linkpoint.core.tools.AoSitOverrideMode
import app.linkpoint.core.tools.AoSlot
import app.linkpoint.core.tools.AoSlotConfig
import app.linkpoint.core.tools.AoStepDirection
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
import app.linkpoint.viewer.appfunctions.AppFunctionsSyncController
import app.linkpoint.viewer.appfunctions.AppFunctionsSyncSnapshot
import app.linkpoint.viewer.appfunctions.PlatformAppFunctionStateBackend
import app.linkpoint.viewer.audio.AndroidHeadsetRouteDetector
import app.linkpoint.viewer.audio.AndroidSpokenReadoutTtsEngine
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import app.linkpoint.viewer.audio.AudioSettings
import app.linkpoint.viewer.audio.HeadTrackingHub
import app.linkpoint.viewer.audio.HeadTrackingStatus
import app.linkpoint.viewer.audio.InventorySoundPreviewController
import app.linkpoint.viewer.audio.LocalUiSounds
import app.linkpoint.viewer.audio.NotificationTonePreviewController
import app.linkpoint.viewer.audio.ParcelAudioPlayer
import app.linkpoint.viewer.audio.SoundController
import app.linkpoint.viewer.audio.SpokenReadoutCoordinator
import app.linkpoint.viewer.audio.SystemAudioPolicyGate
import app.linkpoint.viewer.audio.UiSoundCooldownBucket
import app.linkpoint.viewer.audio.UiSoundEffect
import app.linkpoint.viewer.audio.UiSoundPolicy
import app.linkpoint.viewer.calendar.EventReminderScheduler
import app.linkpoint.viewer.chat.ChatAiModelGovernance
import app.linkpoint.viewer.chat.ChatIntelligenceController
import app.linkpoint.viewer.chat.ChatTranslationController
import app.linkpoint.viewer.chat.ChatTranslationError
import app.linkpoint.viewer.chat.MlKitChatIntelligenceEngine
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
import app.linkpoint.viewer.data.NotecardDraftStore
import app.linkpoint.viewer.data.OfflineOutboxItem
import app.linkpoint.viewer.data.OfflineOutboxLoadResult
import app.linkpoint.viewer.data.OfflineOutboxResult
import app.linkpoint.viewer.data.OfflineOutboxStore
import app.linkpoint.viewer.data.OfflineOutboxSyncCoordinator
import app.linkpoint.viewer.data.OfflineOutboxSyncException
import app.linkpoint.viewer.data.OfflineOutboxSyncFailureCode
import app.linkpoint.viewer.data.OfflineOutboxSyncGateway
import app.linkpoint.viewer.data.OfflineOutboxSyncReport
import app.linkpoint.viewer.data.OutfitAppearanceSnapshot
import app.linkpoint.viewer.data.OutfitLookbookStore
import app.linkpoint.viewer.data.PersistedGroupSilence
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.SavedAccountProfile
import app.linkpoint.viewer.data.SettingsBackupCodec
import app.linkpoint.viewer.data.SettingsBackupDocument
import app.linkpoint.viewer.data.SettingsCategory
import app.linkpoint.viewer.data.SettingsImportResult
import app.linkpoint.viewer.data.SettingsRollbackSnapshot
import app.linkpoint.viewer.data.SnapshotJournalStore
import app.linkpoint.viewer.data.StreamingCacheController
import app.linkpoint.viewer.data.ThumbstickPlacement
import app.linkpoint.viewer.diagnostics.AutoBugReporter
import app.linkpoint.viewer.handoff.AndroidNsdHandoffAdvertiser
import app.linkpoint.viewer.handoff.AndroidNsdHandoffDiscoverer
import app.linkpoint.viewer.handoff.HandoffPayload
import app.linkpoint.viewer.handoff.LocalHandoffCoordinator
import app.linkpoint.viewer.handoff.LocalHandoffReleaseResult
import app.linkpoint.viewer.handoff.LocalHandoffSourceServer
import app.linkpoint.viewer.handoff.PendingHandoffSession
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
import app.linkpoint.viewer.search.AppSearchIndexManager
import app.linkpoint.viewer.search.AppSearchNamespaces
import app.linkpoint.viewer.search.FriendIndexEntry
import app.linkpoint.viewer.search.OutfitIndexEntry
import app.linkpoint.viewer.security.AndroidLoginCredentialGateway
import app.linkpoint.viewer.security.BiometricGatePolicy
import app.linkpoint.viewer.security.LoginCredentialCodec
import app.linkpoint.viewer.security.LoginCredentialGateway
import app.linkpoint.viewer.security.LoginCredentialPolicy
import app.linkpoint.viewer.security.PendingCredentialSave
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
import app.linkpoint.viewer.ui.BuildStudioTab
import app.linkpoint.viewer.ui.InventoryActionLogic
import app.linkpoint.viewer.ui.InventoryClipboardItem
import app.linkpoint.viewer.ui.LinkManagerLaunchRequest
import app.linkpoint.viewer.ui.LinkManagerTab
import app.linkpoint.viewer.ui.OfflineCompanionHubLogic
import app.linkpoint.viewer.ui.PaymentTarget
import app.linkpoint.viewer.ui.PlacesTab
import app.linkpoint.viewer.ui.PlacesUiLogic
import app.linkpoint.viewer.ui.UiText
import app.linkpoint.viewer.ui.VoiceActionCoordinator
import app.linkpoint.viewer.ui.components.AndroidWorldHapticBackend
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.WorldHapticEngine
import app.linkpoint.viewer.ui.components.WorldHapticSessionBridge
import app.linkpoint.viewer.ui.components.WorldHapticSettings
import app.linkpoint.viewer.ui.formatStatusLocalized
import app.linkpoint.viewer.update.UpdateController
import app.linkpoint.viewer.update.UpdateNotifications
import app.linkpoint.viewer.voice.AndroidWebRtcVoiceEngine
import app.linkpoint.viewer.voice.IncomingCallRingtoneController
import app.linkpoint.viewer.voice.VoiceAudioRoutingState
import app.linkpoint.viewer.voice.VoiceCallNotifications
import app.linkpoint.viewer.voice.VoiceLiveCaptionController
import app.linkpoint.viewer.voice.VoiceTelecomCoordinator
import app.linkpoint.viewer.wear.WearCompanionPublisher
import app.linkpoint.viewer.wear.WearCompanionSnapshotMapper
import app.linkpoint.viewer.world.ActiveRenderEngineRegistry
import app.linkpoint.viewer.world.AntiAliasingMode
import app.linkpoint.viewer.world.CapturedSnapshot
import app.linkpoint.viewer.world.DeviceCapabilityProbe
import app.linkpoint.viewer.world.DevicePowerDisplayMonitor
import app.linkpoint.viewer.world.ExternalPresentationPolicy
import app.linkpoint.viewer.world.ExternalPresentationState
import app.linkpoint.viewer.world.FilamentGraphicsApi
import app.linkpoint.viewer.world.FrameRateCap
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.GraphicsQualitySnapshot
import app.linkpoint.viewer.world.MobileMaterialCompiler
import app.linkpoint.viewer.world.MultiHudPersistenceController
import app.linkpoint.viewer.world.MultiHudState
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
import app.linkpoint.viewer.world.VideoAudioPcmTapProvider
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
 * should be recorded silently as a breadcrumb without alert sound or an auto-bug-report.
 */
internal fun isTransientSessionRecoveryNotice(
    notice: ViewerNotice.Error,
    connectionState: ConnectionState,
): Boolean = notice.transientRecovery ||
    (
        connectionState == ConnectionState.RECONNECTING &&
            (
                notice.typedReason is SessionNoticeReason.CircuitRequestUnanswered ||
                    notice.text == "The simulator did not answer the circuit request"
                )
        )

/**
 * Returns true when a [ViewerNotice.Error] represents expected in-progress transient recovery
 * or an expected Second Life platform limit (such as exceeding the 60-wearable cap) that
 * should be recorded as a breadcrumb rather than filing a `NON_FATAL_ERROR` auto-bug-report.
 */
internal fun shouldSuppressSessionErrorBugReport(
    notice: ViewerNotice.Error,
    connectionState: ConnectionState,
): Boolean = isTransientSessionRecoveryNotice(notice, connectionState) ||
    notice.typedReason is SessionNoticeReason.MaxWornWearablesExceeded

internal suspend fun ensureLocalGridReady(
    statusFlow: StateFlow<LocalGridStatus> = LocalGridRuntime.status,
    timeoutMs: Long = LOCAL_GRID_START_TIMEOUT_MS,
    canStartInForeground: Boolean = true,
    backgroundStartMessage: String = LOCAL_GRID_BACKGROUND_START_MESSAGE,
    startTimeoutMessage: (Long) -> String = { seconds ->
        "Local region simulator did not start within $seconds seconds."
    },
    startLocalGrid: () -> Unit,
): LocalGridStatus {
    val current = statusFlow.value
    if (current is LocalGridStatus.Hosting) return current
    if (current is LocalGridStatus.Stopped || current is LocalGridStatus.Failed) {
        if (!canStartInForeground) {
            return LocalGridStatus.Failed(backgroundStartMessage)
        }
        startLocalGrid()
    }
    return withTimeoutOrNull(timeoutMs) {
        statusFlow.first { it is LocalGridStatus.Hosting || it is LocalGridStatus.Failed }
    } ?: LocalGridStatus.Failed(startTimeoutMessage(timeoutMs / 1000))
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
    data class NeedsMfa(
        val message: String,
        val rejectedCode: Boolean = false,
        val typedReason: LoginFailureReason? = null,
    ) : LoginUi()

    data class Failed(
        val message: String,
        val code: String = "login_failed",
        val typedReason: LoginFailureReason? = null,
    ) : LoginUi()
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
    val kicked: Boolean = false,
    val typedReason: DisconnectReason = DisconnectReason.fromLegacyReason(reason, kicked),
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

/**
 * Controls the login disconnect banner may offer. A kick is
 * acknowledge-only: auto-reconnect is already cancelled and the
 * session must not be resumed from the banner, so neither
 * Reconnect, the dismiss X, nor retained chat is offered — the
 * single Acknowledge control returns to the login form.
 */
internal data class DisconnectBannerActions(
    val showReconnect: Boolean,
    val showDismiss: Boolean,
    val showAcknowledge: Boolean,
    val showViewChat: Boolean,
)

internal fun disconnectBannerActions(
    kicked: Boolean,
    hasRetainedChat: Boolean,
): DisconnectBannerActions = if (kicked) {
    DisconnectBannerActions(
        showReconnect = false,
        showDismiss = false,
        showAcknowledge = true,
        showViewChat = false,
    )
} else {
    DisconnectBannerActions(
        showReconnect = true,
        showDismiss = true,
        showAcknowledge = false,
        showViewChat = hasRetainedChat,
    )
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
                SubViewEntry(id = "outfits", label = "Worn", shortLabel = "WORN", code = "01"),
                SubViewEntry(id = "saved", label = "Saved", shortLabel = "SAVED", code = "02"),
                SubViewEntry(id = "appearance", label = "Appearance", shortLabel = "APP", code = "03"),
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
                SubViewEntry(id = "experiences", label = "Experiences", shortLabel = "EXP", code = "08"),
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
                SubViewEntry(id = "align", label = "Align", shortLabel = "ALN", code = "08"),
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
    private val renderBackendProbeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    credentialGatewayOverride: LoginCredentialGateway? = null,
    networkMonitorOverride: NetworkMonitor? = null,
) {
    companion object {
        /** Default background teardown grace period aligned with `AgentPause` background throttling (~10s). */
        const val DEFAULT_BACKGROUND_WORLD_TEARDOWN_GRACE_MS: Long = 10_000L

        /** Debounce window coalescing rapid `session.friends` presence emissions before AppSearch sync. */
        const val DEFAULT_APPSEARCH_FRIENDS_SYNC_DEBOUNCE_MS: Long = 1_000L

        private const val CHANNEL_REGISTRATION_QUEUE_KEY = "__channel_registration__"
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

    /**
     * Failure thrown by the async render-backend probe / tier reclassification, if any.
     * The probe runs under a [SupervisorJob], so without this record a mid-propagation
     * failure would leave later StateFlows stale with no observable cause.
     */
    @Volatile
    internal var renderBackendProbeFailure: Throwable? = null
        private set

    /**
     * Connectivity state owner. Production uses a [BasicNetworkMonitor] driven by
     * [AndroidConnectivityObserver]; when [networkMonitorOverride] is supplied (tests)
     * the Android observer is not created at all, so online/offline transitions are
     * solely owner-driven and cannot be flipped by the platform connectivity
     * callbacks (e.g. Robolectric, which has no validated network).
     */
    val networkMonitor: NetworkMonitor = networkMonitorOverride ?: BasicNetworkMonitor()
    private val connectivityObserver: AndroidConnectivityObserver? =
        if (networkMonitorOverride == null) AndroidConnectivityObserver(app, networkMonitor) else null
    internal val bluetoothAudioMonitor: BluetoothAudioMonitor = BluetoothAudioMonitor(app)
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

    @Volatile
    private var assetBlacklistStoreRef: AssetBlacklistStore? = null

    @Volatile
    private var griefPanicShieldControllerRef: GriefPanicShieldController? = null
    private var parcelAudioRef: ParcelAudioPlayer? = null
    private var backgroundCacheRef: BackgroundAssetCacheEngine? = null
    private var webViewStorageRef: GridWebViewStorageManager? = null
    private var chatTranslationControllerRef: ChatTranslationController? = null
    private var chatLogStoreRef: ChatLogStore? = null
    private var outfitLookbookStoreRef: OutfitLookbookStore? = null
    private var notecardDraftStoreRef: NotecardDraftStore? = null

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
                snapshotProvider = {
                    val snapshot = webViewStorageRef?.cachedStorageSnapshot()
                    if (snapshot == null) {
                        ExternalStorageSnapshot()
                    } else {
                        ExternalStorageSnapshot(
                            sharedBytes = snapshot.sharedBytes,
                            perGridBytes = snapshot.perGridBytes,
                        )
                    }
                },
                reclaimer = { bytesToFree ->
                    webViewStorageRef?.reclaimInactiveProfiles(bytesToFree) ?: PurgeResult()
                },
                clearLifecycle = ExternalStorageClearLifecycle.CLEARED_ON_GRID_CLEAR,
            ),
            ExternalStorageContributor(
                id = AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS,
                purgePriority = 1,
                bytesUsedProvider = { chatTranslationControllerRef?.cachedStorageBytes() ?: 0L },
                reclaimer = { bytesToFree ->
                    chatTranslationControllerRef?.reclaimUnusedLanguagePacksBlocking(bytesToFree) ?: PurgeResult()
                },
                clearLifecycle = ExternalStorageClearLifecycle.CLEARED_ON_ALL_GRIDS_CLEAR,
            ),
            ExternalStorageContributor(
                id = AssetCacheManager.CONTRIBUTOR_FILAMAT_CACHE,
                purgePriority = 2,
                bytesUsedProvider = { MobileMaterialCompiler.cacheSizeBytes(app) },
                reclaimer = { bytesToFree ->
                    MobileMaterialCompiler.reclaimCacheBytes(app, bytesToFree)
                },
                clearLifecycle = ExternalStorageClearLifecycle.PRESERVED_ON_MANUAL_CLEAR,
            ),
            ExternalStorageContributor(
                id = AssetCacheManager.CONTRIBUTOR_OUTFIT_LOOKBOOK,
                purgePriority = 3,
                perGridBytesProvider = { outfitLookbookStoreRef?.perGridBytesOnDisk() ?: emptyMap() },
                reclaimer = { bytesToFree ->
                    outfitLookbookStoreRef?.reclaimBytes(bytesToFree) ?: PurgeResult()
                },
                clearLifecycle = ExternalStorageClearLifecycle.CLEARED_ON_GRID_CLEAR,
            ),
            ExternalStorageContributor(
                id = AssetCacheManager.CONTRIBUTOR_BUG_REPORTS,
                purgePriority = 4,
                bytesUsedProvider = { bugReporter.totalReportsDirBytes() },
                reclaimer = { bytesToFree ->
                    bugReporter.reclaimBytes(bytesToFree)
                },
                clearLifecycle = ExternalStorageClearLifecycle.PRESERVED_ON_MANUAL_CLEAR,
            ),
            ExternalStorageContributor(
                id = AssetCacheManager.CONTRIBUTOR_CHAT_LOGS,
                purgePriority = 5,
                bytesUsedProvider = { chatLogStoreRef?.sharedLegacyBytesOnDisk() ?: 0L },
                perGridBytesProvider = { chatLogStoreRef?.perGridBytesOnDisk() ?: emptyMap() },
                reclaimer = { bytesToFree ->
                    chatLogStoreRef?.reclaimBytes(bytesToFree) ?: PurgeResult()
                },
                clearLifecycle = ExternalStorageClearLifecycle.PRESERVED_ON_MANUAL_CLEAR,
            ),
            ExternalStorageContributor(
                id = AssetCacheManager.CONTRIBUTOR_APPSEARCH_INDEX,
                purgePriority = 6,
                bytesUsedProvider = { AppSearchIndexManager.legacyLocalStorageBytes(app) },
                reclaimer = { bytesToFree ->
                    AppSearchIndexManager.reclaimLegacyLocalStorageBytes(app, bytesToFree)
                },
                clearLifecycle = ExternalStorageClearLifecycle.PRESERVED_ON_MANUAL_CLEAR,
            ),
            ExternalStorageContributor(
                id = AssetCacheManager.CONTRIBUTOR_NOTECARD_DRAFTS,
                purgePriority = 7,
                bytesUsedProvider = { notecardDraftStoreRef?.sharedLegacyBytesOnDisk() ?: 0L },
                perGridBytesProvider = { notecardDraftStoreRef?.perGridBytesOnDisk() ?: emptyMap() },
                clearLifecycle = ExternalStorageClearLifecycle.PRESERVED_ON_MANUAL_CLEAR,
            ),
        ),
        onStreamingDirDeleted = { dir -> streamingCacheRef?.deleteStreamingDirectory(dir) },
        initialExternalLocation = effectiveInitialExternal,
    )

    /** Active per-grid cache namespace key (`<cacheRoot>/grids/<key>`). */
    val activeGridCacheKey = MutableStateFlow(caches.activeGridKey())

    private val _streamingCacheGeneration = MutableStateFlow(0L)

    /**
     * Monotonic generation incremented after every streaming [androidx.media3.datasource.cache.SimpleCache]
     * reset so mounted video overlays recreate their `ExoPlayer` against the new cache instance.
     */
    val streamingCacheGeneration: StateFlow<Long> = _streamingCacheGeneration.asStateFlow()

    /** Display label of the grid whose cache namespace is currently active. */
    val activeGridDisplayLabel = MutableStateFlow(initialGrid.label)

    /** Centralized startup and live-VRAM memory budget profile scaled to JVM heap, device RAM, and VRAM budget. */
    @Volatile
    var memoryBudgetProfile: MemoryBudgetProfile = MemoryBudgetProfile.forAndroidContext(
        context = app,
        vramBudgetMb = prefs.vramBudgetMb,
        deviceTier = deviceTier,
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

    /** Localized cache-operation status message shown in cache settings. */
    private fun cacheOperationMessage(resId: Int, vararg args: Any): String = LocalizedContextProvider.wrap(app).getString(resId, *args)

    /** Quantity-aware variant of [cacheOperationMessage] for `<plurals>` cache messages. */
    private fun cacheOperationQuantityMessage(resId: Int, quantity: Int, vararg args: Any): String = LocalizedContextProvider.wrap(app).resources.getQuantityString(resId, quantity, *args)

    /** Localized login-failure message shown on the login screen. */
    private fun loginFailureMessage(resId: Int, vararg args: Any): String = LocalizedContextProvider.wrap(app).getString(resId, *args)

    /** Localized local-region start failure message. */
    private fun localRegionStartMessage(resId: Int, vararg args: Any): String = LocalizedContextProvider.wrap(app).getString(resId, *args)

    /** Quantity-aware variant of [localRegionStartMessage] for `<plurals>` local-region messages. */
    private fun localRegionStartQuantityMessage(resId: Int, quantity: Int, vararg args: Any): String = LocalizedContextProvider.wrap(app).resources.getQuantityString(resId, quantity, *args)

    /** Localized host-level label (notification titles, fallback names). */
    private fun localizedHostString(resId: Int): String = LocalizedContextProvider.wrap(app).getString(resId)

    /** Localized cache-bucket name for cache-operation messages. */
    private fun cacheBucketLabel(bucket: CacheBucket): String = cacheOperationMessage(
        when (bucket) {
            CacheBucket.SOUNDS -> R.string.enum_cache_bucket_sounds
            CacheBucket.TEXTURES -> R.string.enum_cache_bucket_textures
            CacheBucket.MESHES_ASSETS -> R.string.enum_cache_bucket_meshes_assets
            CacheBucket.GLTF_ASSETS -> R.string.enum_cache_bucket_gltf_assets
            CacheBucket.DOWNLOADS -> R.string.enum_cache_bucket_downloads
            CacheBucket.STREAMING -> R.string.enum_cache_bucket_streaming
        },
    )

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
    val systemSearchIndexingEnabled = MutableStateFlow(prefs.systemSearchIndexingEnabled)
    val autoBackupSettingsEnabled = MutableStateFlow(prefs.autoBackupSettingsEnabled)
    val gesturesEnabled = MutableStateFlow(prefs.gesturesEnabled)

    fun setAutoBackupSettingsEnabled(enabled: Boolean) {
        prefs.autoBackupSettingsEnabled = enabled
        autoBackupSettingsEnabled.value = enabled
    }

    fun setGesturesEnabled(enabled: Boolean) {
        prefs.gesturesEnabled = enabled
        gesturesEnabled.value = enabled
    }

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

    fun setSystemSearchIndexingEnabled(enabled: Boolean) {
        prefs.systemSearchIndexingEnabled = enabled
        systemSearchIndexingEnabled.value = enabled
        if (!enabled) {
            cancelAppSearchFriendsSync(resetCache = true)
            scope.launch(Dispatchers.IO) {
                val _ = appSearchIndexManager.clearAll()
                appSearchIndexManager.close()
            }
        } else {
            scheduleAppSearchFullAccountSync()
        }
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
        mirrorScriptDebugToLocalChat = { prefs.scriptDebugMirrorToLocalChat },
        gesturesEnabled = { prefs.gesturesEnabled },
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
        presenceNoticeFormatter = AndroidPresenceNoticeFormatter(app),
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

    /** Persistent toggle controlling whether `CHAT_TYPE_DEBUG_MSG` messages also mirror into local chat. */
    val scriptDebugMirrorToLocalChat = MutableStateFlow(prefs.scriptDebugMirrorToLocalChat)

    /** Persistent toggle controlling whether closing the Script Debug console clears stored entries. */
    val scriptDebugClearOnClose = MutableStateFlow(prefs.scriptDebugClearOnClose)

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

    fun setScriptDebugMirrorToLocalChat(enabled: Boolean) {
        prefs.scriptDebugMirrorToLocalChat = enabled
        scriptDebugMirrorToLocalChat.value = enabled
    }

    fun setScriptDebugClearOnClose(enabled: Boolean) {
        prefs.scriptDebugClearOnClose = enabled
        scriptDebugClearOnClose.value = enabled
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
        localTextureResolver = session.localTextures::resolveTextureData,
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

    /** Jetpack Core-Telecom coordinator for incoming/outgoing calls, spatial voice, hold/resume, and endpoints. */
    val voiceTelecomCoordinator = VoiceTelecomCoordinator(
        context = app,
        scope = scope,
        onTelecomAnswerIncoming = { callId ->
            acceptIncomingVoiceCall(callId, fromTelecomAnswer = true)
        },
        onTelecomRejectIncoming = { callId ->
            rejectIncomingVoiceCall(callId)
        },
        onTelecomHangUp = {
            hangUpVoiceCall()
        },
        onTelecomMuteChanged = { muted ->
            if (session.voice.microphoneMuted.value != muted) {
                session.voice.setMicrophoneMuted(muted)
            }
        },
        onTelecomHoldChanged = { held ->
            voiceEngine.onTelecomHoldChanged(held)
        },
        onTelecomOwnershipChanged = { owned ->
            voiceEngine.setTelecomManaged(owned)
        },
        onTelecomRoutingChanged = { availableRoutes, activeRoute ->
            voiceEngine.updateTelecomRoutingState(availableRoutes, activeRoute)
        },
    )

    /** Opt-in API 33+ on-device live captions and transcript controller for incoming WebRTC voice. */
    val voiceLiveCaptions = VoiceLiveCaptionController(
        context = app,
        voiceEngine = voiceEngine,
        resolveSpeakerName = { session.knownName(it) },
        localAgentIdProvider = { session.selfId },
        initialEnabled = prefs.voiceLiveCaptionsEnabled,
    )

    /** Shared coordinator tracking busy state and inline failure feedback for all voice UI controls. */
    val voiceActionCoordinator = VoiceActionCoordinator()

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
        blacklistedSoundIds = { assetBlacklistStoreRef?.state?.value?.soundIds ?: emptySet() },
        quarantinedObjectAndOwnerIds = { assetBlacklistStoreRef?.state?.value?.objectAndAvatarIds ?: emptySet() },
        muteNonHud3dSounds = { griefPanicShieldControllerRef?.state?.value?.effectiveMuteNonHud3dSounds == true },
        policyGate = systemAudioPolicyGate,
        audioFocusCoordinator = audioFocusCoordinator,
        isAppInForeground = { appInForeground.value },
        isVoiceOrRingingActive = ::isVoiceOrRingingActive,
    ).also { soundControllerRef = it }

    /** Non-blocking in-process 44.1 kHz stereo PCM tap provider for Phototools video recording. */
    val worldAudioPcmTapProvider: VideoAudioPcmTapProvider = VideoAudioPcmTapProvider {
        soundController.openWorldAudioPcmTap()
    }

    private val parcelAudioHideLocation = MutableStateFlow(prefs.privacyShieldManualEnabled)
    private val parcelAudioAutoReconnectActive = MutableStateFlow(false)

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
        hideLocation = parcelAudioHideLocation,
        autoReconnectActive = parcelAudioAutoReconnectActive,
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
            val played = uiSounds.play(
                effect = effect,
                channel = channel,
                cooldownBucket = cooldownBucket,
            )
            if (played) {
                uiSoundPolicy.recordPlayed(cooldownBucket)
            }
        }
    }

    /** Plays the foreground chime for a firing scheduled event reminder via [LocalUiSounds]. */
    fun playEventReminderForegroundChime() {
        playUiSound(
            effect = UiSoundEffect.ALERT,
            respectDoNotDisturb = true,
            channel = BackgroundNotificationChannel.EVENT_REMINDERS,
            cooldownBucket = UiSoundCooldownBucket.EVENT_REMINDER,
        )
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

    /** Strictly in-memory one-tap Grief Panic Shield controller (never persisted to Prefs). */
    private val griefPanicShieldController = GriefPanicShieldController().also {
        griefPanicShieldControllerRef = it
    }

    val griefPanicShieldState: StateFlow<GriefPanicShieldState> = griefPanicShieldController.state

    /** Commute spoken readout coordinator with priority queueing, audio focus, and locale routing. */
    val spokenReadout = SpokenReadoutCoordinator(
        engine = AndroidSpokenReadoutTtsEngine(appContext = app, scope = scope),
        audioFocusCoordinator = audioFocusCoordinator,
        settingsProvider = { audioSettings.value },
        isVoiceOrRingingActive = ::isVoiceOrRingingActive,
        isDoNotDisturb = { session.doNotDisturb.value },
        mutedIdsProvider = { session.mutedIds.value },
        isPrivacyShieldActive = { privacyShieldState.value.isActive },
        isHeadsetConnected = {
            AndroidHeadsetRouteDetector.isHeadsetOutputConnected(app, voiceEngine.audioRoutingState)
        },
        translationStatesProvider = { chatTranslationControllerRef?.messageStates?.value ?: emptyMap() },
        detectedLanguagesProvider = { chatTranslationControllerRef?.conversationDetectedLanguages?.value ?: emptyMap() },
        radarStringsProvider = { RadarAlertStrings.fromContext(LocalizedContextProvider.wrap(app)) },
        redactedSpokenStringsProvider = { PrivacyShieldRedactedSpokenStrings.fromContext(app) },
        canShowRadarNames = { !rlvaEnabled.value || session.rlva.canShowNames() },
        canShowRadarLocation = { !rlvaEnabled.value || session.rlva.canShowLocation() },
    )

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
        isInPictureInPictureMode = { isInPictureInPictureMode.value },
        isPrivacyShieldActive = { privacyShieldState.value.isActive },
        experiencePermissions = session.experiencePermissions,
        onSpokenAlert = spokenReadout::onAlertEvent,
        shouldSpeakRadarPresence = { event ->
            !RadarAlertFormatter.shouldSuppress(
                event = event,
                mutedIds = session.mutedIds.value,
                chatRangeEnabled = radarAlertChatRange.value,
                drawDistanceEnabled = radarAlertDrawDistance.value,
                regionEnabled = radarAlertRegion.value,
            )
        },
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
                title = localizedHostString(R.string.notification_web_link_in_chat),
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

    /** Testable Jetpack Credential Manager gateway; overridable in JVM/Robolectric tests. */
    @Volatile
    var credentialGateway: LoginCredentialGateway = credentialGatewayOverride ?: AndroidLoginCredentialGateway()

    @Volatile
    internal var credentialAutoPromptAttemptedThisSession: Boolean = false
        private set

    @Volatile
    internal var credentialPromptDismissedThisSession: Boolean = false
        private set

    internal fun markCredentialAutoPromptAttempted() {
        credentialAutoPromptAttemptedThisSession = true
    }

    internal fun markCredentialPromptDismissed() {
        credentialAutoPromptAttemptedThisSession = true
        credentialPromptDismissedThisSession = true
    }

    private val _pendingCredentialSave = MutableStateFlow<PendingCredentialSave?>(null)

    /** One-shot request emitted after a successful remote login with a manually entered/edited password. */
    val pendingCredentialSave: StateFlow<PendingCredentialSave?> = _pendingCredentialSave.asStateFlow()

    fun consumePendingCredentialSave(id: String? = null) {
        if (id == null || _pendingCredentialSave.value?.id == id) {
            _pendingCredentialSave.value = null
        }
    }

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

    @Volatile private var loginJob: kotlinx.coroutines.Job? = null

    @Volatile
    internal var logoutJob: kotlinx.coroutines.Job? = null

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

    @Volatile
    private var activeWorldGrid: Grid? = null

    /** Enter an offline manifold world destination. No password, MFA or ToS — that is SL-only. */
    fun enterWorld(grid: Grid, displayName: String) {
        require(grid.kind == DestinationKind.LINKPOINT_WORLD) { "not a world destination" }
        abortInFlightLindenLoginAndConnection(markUserInitiatedLogout = true)
        retainedGrid = null
        outboundChatQueue.clear()
        clearSessionNotifications()
        session.clearRetainedChat()
        clearSessionTransientState(userInitiated = false)
        activeWorldGrid = grid
        prefs.gridKey = grid.key
        refreshActiveGrid()
        worldSession.value = LocalWorldSession(
            params = PlanetParams(seed = grid.worldSeed, name = grid.label.substringBefore(" (")),
            displayName = displayName.trim().ifEmpty {
                localizedHostString(R.string.world_traveller_fallback_name)
            },
        )
        scope.launch {
            switchActiveGridCache(grid, updateLindenSession = false)
        }
    }

    fun leaveWorld() {
        worldSession.value?.leave()
        worldSession.value = null
        activeWorldGrid = null
        syncActiveGridSelection()
    }
    val savedAccounts = MutableStateFlow(prefs.loadSavedAccounts())
    val contacts = MutableStateFlow(prefs.loadContacts())
    val lastSyncedMaturityRating = MutableStateFlow(prefs.loadLastSyncedMaturityRating())
    val movementControlStyle = MutableStateFlow(prefs.movementControlStyle)
    val joystickHorizontalMode = MutableStateFlow(prefs.joystickHorizontalMode)
    val thumbstickPlacement = MutableStateFlow(prefs.thumbstickPlacement)
    val doubleTapLandAction = MutableStateFlow(prefs.doubleTapLandAction)
    val hudOverlayLayoutSettings = MutableStateFlow(prefs.hudOverlayLayoutSettings)
    val multiHudState = MultiHudState().apply {
        val initial = hudOverlayLayoutSettings.value
        val _ = setGlobalLayout(
            globalScale = initial.globalScale,
            paddingH = initial.horizontalPadding,
            paddingTop = initial.topPadding,
            paddingBottom = initial.bottomPadding,
        )
    }
    private val multiHudPersistence = MultiHudPersistenceController(
        multiHudState = multiHudState,
        loadPersisted = { avatarId, gridScope -> prefs.loadMultiHudState(avatarId, gridScope) },
        savePersisted = { avatarId, entries, gridScope -> prefs.saveMultiHudState(avatarId, entries, gridScope) },
        scope = scope,
    )
    val chatLogsEnabled = MutableStateFlow(prefs.chatLogsEnabled)
    val serverDmHistorySyncEnabled = MutableStateFlow(prefs.serverDmHistorySyncEnabled).also {
        session.setServerDmSyncEnabled(it.value)
    }
    val chatTranslationTargetLanguage = MutableStateFlow(prefs.chatTranslationTargetLanguage)
    val chatTranslationLocalAuto = MutableStateFlow(prefs.chatTranslationLocalAuto)
    val chatTranslationAutoThreadIds = MutableStateFlow(prefs.chatTranslationAutoThreadIds)
    val chatTranslationWifiOnly = MutableStateFlow(prefs.chatTranslationWifiOnly)
    private val chatTranslationErrorMessage: (ChatTranslationError) -> String = { error ->
        LocalizedContextProvider.wrap(app).getString(
            when (error) {
                ChatTranslationError.TRANSLATION_FAILED ->
                    R.string.social_chat_translation_error_translation_failed

                ChatTranslationError.DOWNLOAD_FAILED ->
                    R.string.social_chat_translation_error_download_failed

                ChatTranslationError.DELETE_FAILED ->
                    R.string.social_chat_translation_error_delete_failed

                ChatTranslationError.INSUFFICIENT_STORAGE ->
                    R.string.social_chat_translation_error_insufficient_storage

                ChatTranslationError.INSUFFICIENT_STORAGE_DOWNLOAD ->
                    R.string.social_chat_translation_error_insufficient_storage_download

                ChatTranslationError.OFFLINE_PACK_REQUIRED ->
                    R.string.social_chat_translation_error_offline_pack_required
            },
        )
    }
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
        engine = MlKitChatTranslationEngine(
            cache = BoundedTranslationCache(maxEntries = prefs.deviceTierDefaults.translationCacheMaxEntries),
            governance = translationModelGovernance,
            maxCachedTranslators = prefs.deviceTierDefaults.maxLiveTranslators,
            errorMessageProvider = chatTranslationErrorMessage,
        ),
        scope = scope,
        targetLanguageProvider = { chatTranslationTargetLanguage.value },
        wifiOnlyProvider = { chatTranslationWifiOnly.value },
        isMeteredNetworkProvider = { networkMonitor.isMetered.value },
        governance = translationModelGovernance,
        errorMessageProvider = chatTranslationErrorMessage,
        maxMessageStates = prefs.deviceTierDefaults.maxTranslationMessageStates,
    ).also { chatTranslationControllerRef = it }
    val chatAiDigestEnabled = MutableStateFlow(prefs.chatAiDigestEnabled)
    val chatAiSmartReplyEnabled = MutableStateFlow(prefs.chatAiSmartReplyEnabled)
    val chatAiSmartReplyAutoSend = MutableStateFlow(prefs.chatAiSmartReplyAutoSend)
    val chatAiDigestUnreadThreshold = MutableStateFlow(prefs.chatAiDigestUnreadThreshold)
    val chatAiWifiOnly = MutableStateFlow(prefs.chatAiWifiOnly)
    val chatAiOptOutThreadIds = MutableStateFlow(prefs.chatAiOptOutThreadIds)
    val chatAiModelGovernance = ChatAiModelGovernance(
        wifiOnlyProvider = { chatAiWifiOnly.value },
        isMeteredNetworkProvider = { networkMonitor.isMetered.value },
        freeDiskBytesProvider = { queryFreeDiskBytesFor(app.filesDir) },
        minFreeDiskBytesProvider = {
            maxOf(
                caches.diskSpacePolicy().minFreeDiskBytes,
                prefs.deviceTierDefaults.minFreeDiskForModelDownloadMb.toLong() * AssetCacheManager.BYTES_PER_MIB,
            )
        },
        nativeMlKitAllowedProvider = { prefs.deviceTierDefaults.chatAiNativeMlKitEnabled },
    )
    val chatIntelligenceController = ChatIntelligenceController(
        engine = MlKitChatIntelligenceEngine(
            context = app,
            governance = chatAiModelGovernance,
            nativeMlKitAllowedProvider = { prefs.deviceTierDefaults.chatAiNativeMlKitEnabled },
        ),
        scope = scope,
        digestEnabledProvider = { chatAiDigestEnabled.value },
        smartReplyEnabledProvider = { chatAiSmartReplyEnabled.value },
        unreadThresholdProvider = { chatAiDigestUnreadThreshold.value },
        optedOutThreadsProvider = { chatAiOptOutThreadIds.value },
        selfDisplayNameProvider = { session.selfName },
        governance = chatAiModelGovernance,
        maxTrackedThreads = prefs.deviceTierDefaults.chatAiMaxTrackedThreads,
    )
    val chatLogStore = ChatLogStore(
        rootDir = File(app.filesDir, "chat_logs"),
        maxLogBytes = prefs.deviceTierDefaults.chatLogMaxBytes,
        maxGlobalLogBytes = prefs.deviceTierDefaults.chatLogGlobalMaxBytes,
    ).also {
        chatLogStoreRef = it
        MobileMaterialCompiler.updateMaxCacheBytes(prefs.deviceTierDefaults.filamatCacheMaxBytes)
    }

    /** Account-scoped persistent drafts for unsaved notecard edits (title/body only). */
    val notecardDraftStore = NotecardDraftStore(
        rootDir = File(app.filesDir, "notecard_drafts"),
    ).also { notecardDraftStoreRef = it }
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
        maxTotalBytes = prefs.deviceTierDefaults.outfitLookbookMaxBytes,
        maxFilesPerAccount = prefs.deviceTierDefaults.outfitLookbookMaxFilesPerAccount,
    ).also { outfitLookbookStoreRef = it }
    val snapshotJournalStore = SnapshotJournalStore(
        rootDir = File(app.filesDir, "snapshot_journal"),
    )
    var offlineOutboxStore = OfflineOutboxStore(
        rootDir = File(app.filesDir, "offline_outbox"),
    )
        internal set
    internal var offlineOutboxGatewayOverride: OfflineOutboxSyncGateway? = null
    val pendingOutboxItems = MutableStateFlow<List<OfflineOutboxItem>>(emptyList())
    val outboxReviewBannerVisible = MutableStateFlow(false)
    val outboxReviewSheetOpen = MutableStateFlow(false)
    val outboxSyncing = MutableStateFlow(false)
    val outboxSyncNotice = MutableStateFlow<String?>(null)
    private var outboxLoadJob: Job? = null
    private var outboxSyncJob: Job? = null
    var appSearchIndexManager = AppSearchIndexManager(
        context = app,
        initialMaxLandmarks = prefs.deviceTierDefaults.appSearchMaxLandmarks,
        initialMaxFriends = prefs.deviceTierDefaults.appSearchMaxFriends,
    )
        internal set
    private val appSearchFriendsSyncLock = Any()
    private var appSearchFriendsSyncJob: Job? = null
    private var appSearchFriendsSyncScope: String? = null
    private var appSearchLandmarksSyncJob: Job? = null
    private var appSearchLandmarksSyncScope: String? = null
    private var appSearchOutfitsSyncJob: Job? = null
    private var appSearchOutfitsSyncScope: String? = null
    private var lastSyncedAppSearchFriends: Pair<String, List<FriendIndexEntry>>? = null
    internal var appSearchFriendsSyncDebounceMs: Long = DEFAULT_APPSEARCH_FRIENDS_SYNC_DEBOUNCE_MS
    val pinnedOutfitIds = MutableStateFlow<Set<UUID>>(emptySet())
    val contactSetState = MutableStateFlow(prefs.loadContactSets(activeAccountKey()))
    val avatarMarkColors = MutableStateFlow<Map<UUID, MiniMapMarkColor>>(emptyMap())
    private val recentPeoplePersistenceLock = Any()
    private var lastPersistedRecentAccountScope: String? = null
    private var lastPersistedRecentPeople: List<app.linkpoint.core.RecentPerson>? = null
    private var batchTeleportJob: Job? = null
    val outfitThumbnailRevision = MutableStateFlow(0L)
    private var chatHydrationJob: kotlinx.coroutines.Job? = null
    private val groupChatHydratedForSession = java.util.concurrent.atomic.AtomicBoolean(false)
    private val aoLock = Any()
    private val aoController = ClientAoController()
    private val _aoMouselookActive = MutableStateFlow(false)
    val aoProfile = MutableStateFlow(AoProfile())
    val aoRuntime = MutableStateFlow(AoRuntimeState())
    private val boxUnpackCoordinator = BoxUnpackCoordinator(
        scope = scope,
        gateway = object : BoxUnpackGateway {
            override fun isConnected(): Boolean = session.state.value == ConnectionState.CONNECTED
            override fun selfId(): UUID? = session.selfId
            override fun activeGroupId(): UUID? = session.activeGroupId.value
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
            override fun canRez(): Boolean = !rlvaEnabled.value || session.rlva.canRez()
            override fun rezInventoryItem(item: InventoryItem): Vec3 = session.rezInventoryItem(item)
            override fun inspectObject(localId: Long) = session.inspectObject(localId)
            override fun requestTaskInventory(localId: Long) = session.requestTaskInventory(localId)
            override suspend fun createInventoryFolderAsync(parentId: UUID, name: String): UUID = session.createInventoryFolderAsync(parentId, name)
            override fun copyTaskInventoryToFolder(localId: Long, folderId: UUID, itemId: UUID) = session.copyTaskInventoryToFolder(localId, folderId, itemId)
            override suspend fun fetchInventoryFolder(folderId: UUID, force: Boolean) = session.fetchInventoryFolder(folderId, force = force)
            override fun takeObject(localId: Long) = session.takeObject(localId)
            override suspend fun wearFolderOutfitItemsResult(folderId: UUID): OutfitActionResult = session.wearFolderOutfitItemsResult(folderId)
        },
        messages = BoxUnpackMessages(),
        onUnpackSucceeded = {
            playUiSound(UiSoundEffect.INVENTORY_UNPACKED, respectDoNotDisturb = false)
        },
    )
    val unpackProgress: StateFlow<UnpackProgressState> = boxUnpackCoordinator.unpackProgress
    private val _activeAssetUpload = MutableStateFlow<BackgroundTaskLiveUpdateState.AssetUpload?>(null)
    internal val activeAssetUpload: StateFlow<BackgroundTaskLiveUpdateState.AssetUpload?> = _activeAssetUpload.asStateFlow()

    internal fun reportAssetUploadQuoteState(
        quoteState: app.linkpoint.viewer.ui.UploadQuoteState,
        stage: AssetUploadLiveUpdateStage = AssetUploadLiveUpdateStage.UPLOADING,
    ) {
        _activeAssetUpload.value = BackgroundTaskLiveUpdateState.fromUploadQuoteState(quoteState, stage)
    }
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

    /** 3D and minimap parcel property lines overlay toggle (default off). */
    val showPropertyLines = MutableStateFlow(prefs.showPropertyLines)

    /** 3D and minimap land ownership tint overlay toggle (default off). */
    val showLandOwners = MutableStateFlow(prefs.showLandOwners)

    /** 3D parcel ban-line fence visibility mode (default hidden). */
    val banLineMode = MutableStateFlow(prefs.banLineMode)

    /** Filament anti-aliasing mode (`Off`, `FXAA`, `TAA`, `MSAA 4x`). */
    val antiAliasingMode = MutableStateFlow(prefs.antiAliasingMode)

    /** Filament Screen-Space Ambient Occlusion quality (`Off`, `Low`, `Medium`, `High`). */
    val ssaoQuality = MutableStateFlow(prefs.ssaoQuality)

    /** Filament Screen-Space Reflections toggle (active when Dynamic Sky IBL is also on). */
    val ssrEnabled = MutableStateFlow(prefs.ssrEnabled)

    /** User preference for glTF 2.0 PBR materials and PBR terrain (auto-disabled on Vulkan < 1.2). */
    val pbrMaterialsEnabled = MutableStateFlow(prefs.pbrMaterialsEnabled)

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
    ).also { assetBlacklistStoreRef = it }

    /** Reactive Asset Blacklist snapshot observed by Filament/GLES renderers and AssetBlacklistScreen. */
    val assetBlacklist: StateFlow<AssetBlacklistSnapshot> = assetBlacklistStore.state

    /** Unified rolling-window GriefGuard anomaly detector writing session-only temporary quarantines. */
    val griefGuard = GriefGuardCoordinator(
        blacklistStore = assetBlacklistStore,
        selfAvatarIdProvider = { session.selfId },
        regionNameProvider = { session.region.value?.name?.takeIf { it.isNotBlank() } ?: lastKnownRegionName ?: "—" },
        regionIdProvider = { session.region.value?.regionId },
        nameResolver = { session.knownName(it) },
    ).also { soundControllerRef?.setGriefGuard(it) }

    /** Reactive GriefGuard incident and quarantine state observed by WorldScreen overlays and tray. */
    val griefGuardState: StateFlow<GriefGuardState> = griefGuard.state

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
    val notifyEventReminders = MutableStateFlow(prefs.notifyEventReminders)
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

    /** Firestorm-compatible live chat auto-replace toggle (default off). */
    val chatAutoReplaceEnabled = MutableStateFlow(prefs.chatAutoReplaceEnabled)

    /** Priority-ordered chat auto-replace lists (index 0 has highest priority). */
    val chatAutoReplaceLists = MutableStateFlow(prefs.loadChatAutoReplaceLists())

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

    internal fun syncNotificationChannelRevision(
        channel: BackgroundNotificationChannel,
        revision: Int,
    ) {
        val normalized = revision.coerceAtLeast(1)
        notificationChannelRevisions.update { current ->
            if (current[channel] == normalized) current else current + (channel to normalized)
        }
    }

    internal fun syncIncomingVoiceCallChannelRevision(revision: Int) {
        incomingVoiceCallChannelRevision.value = revision.coerceAtLeast(
            VoiceCallNotifications.DEFAULT_INCOMING_CALL_CHANNEL_REVISION,
        )
    }

    internal fun syncMissedVoiceCallChannelRevision(revision: Int) {
        missedVoiceCallChannelRevision.value = revision.coerceAtLeast(
            VoiceCallNotifications.DEFAULT_MISSED_CALL_CHANNEL_REVISION,
        )
    }

    internal fun syncAppUpdatesChannelRevision(revision: Int) {
        appUpdatesChannelRevision.value = revision.coerceAtLeast(
            UpdateNotifications.DEFAULT_CHANNEL_REVISION,
        )
    }

    /** Loops the user's configured ringtone for foreground incoming voice calls while ducking parcel media. */
    val incomingCallRingtone = IncomingCallRingtoneController(
        context = app,
        audioFocusCoordinator = audioFocusCoordinator,
        policyGate = systemAudioPolicyGate,
        ringtoneUriProvider = { incomingVoiceCallRingtoneUri.value },
        scope = scope,
    )

    /** True while the foreground incoming-call ringtone is actively playing. */
    val isIncomingCallRinging: StateFlow<Boolean> = incomingCallRingtone.isRinging

    /** True when WebRTC voice is connecting/connected, Telecom voice is active, or an incoming call ringtone/focus is active. */
    internal fun isVoiceOrRingingActive(): Boolean {
        val vs = session.voice.state.value
        return vs == VoiceSessionState.CONNECTING ||
            vs == VoiceSessionState.CONNECTED ||
            voiceTelecomCoordinator.hasActiveTelecomCall.value ||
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

    /**
     * True from a background Telecom `onAnswer` until the answered call connects
     * or ends. While set, voice/media syncs keep requesting background microphone
     * promotion instead of demoting it on stale IDLE snapshots taken while
     * credential resolution is still in flight.
     */
    @Volatile
    private var backgroundTelecomPromotionPending = false

    /** True once the Telecom-answer accept attempt has finished (see above). */
    @Volatile
    private var backgroundTelecomPromotionAcceptCompleted = false

    @Volatile
    private var backgroundTelecomPromotionLabel: String? = null

    private fun clearBackgroundTelecomPromotion() {
        backgroundTelecomPromotionPending = false
        backgroundTelecomPromotionAcceptCompleted = false
        backgroundTelecomPromotionLabel = null
    }

    private fun isLiveVoiceSession(
        voiceState: VoiceSessionState,
        voiceContinuityActive: Boolean,
    ): Boolean = voiceState == VoiceSessionState.CONNECTING ||
        voiceState == VoiceSessionState.CONNECTED ||
        voiceContinuityActive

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
            enqueueToneRotation(CHANNEL_REGISTRATION_QUEUE_KEY) {
                backgroundNotifications.ensureChannelsRegistered()
            }
        }
    }

    fun hasRequestedMicrophonePermission(): Boolean = prefs.microphonePermissionRequested

    fun markMicrophonePermissionRequested() {
        prefs.microphonePermissionRequested = true
    }

    fun hasRequestedCameraPermission(): Boolean = prefs.cameraPermissionRequested

    fun markCameraPermissionRequested() {
        prefs.cameraPermissionRequested = true
    }

    /** Hold a Wi-Fi lock while connected (`keep_wifi_on`, default on). */
    val keepWifiOn = MutableStateFlow(prefs.keepWifiOn)

    /** Android 17 Handoff (Continue On) toggle (`android_handoff_enabled`, default on). */
    val androidHandoffEnabled = MutableStateFlow(prefs.androidHandoffEnabled)

    /** Opt-in local-network session release during Android 17 Handoff (default off). */
    val localHandoffReleaseEnabled = MutableStateFlow(prefs.localHandoffReleaseEnabled)

    private val _pendingHandoffSession = MutableStateFlow<PendingHandoffSession?>(null)

    /** Incoming Android 17 Handoff context awaiting login completion on the receiving device. */
    val pendingHandoffSession: StateFlow<PendingHandoffSession?> = _pendingHandoffSession.asStateFlow()

    private val handoffServerLock = Any()
    private var activeLocalHandoffServer: LocalHandoffSourceServer? = null
    private val localHandoffCoordinator: LocalHandoffCoordinator by lazy {
        LocalHandoffCoordinator(discoverer = AndroidNsdHandoffDiscoverer(app))
    }

    /** Manages scoped Wi-Fi and bounded-timeout partial wake locks for session resilience. */
    val powerAndWifiLocks: PowerAndWifiLockManager = PowerAndWifiLockManager.create(app)

    /** Shared host-managed monitor for display refresh rate, OS Battery Saver, and thermal throttling. */
    val displayPowerMonitor: DevicePowerDisplayMonitor = DevicePowerDisplayMonitor(app).apply {
        updateAppBatterySaver(prefs.batterySaverEnabled)
    }

    private val _externalPresentationState = MutableStateFlow(
        ExternalPresentationState(availableDisplays = displayPowerMonitor.externalDisplays.value),
    )

    /** Live dual-display Presentation Theater Mode state observed by MainActivity and WorldScreen. */
    val externalPresentationState: StateFlow<ExternalPresentationState> = _externalPresentationState.asStateFlow()

    private val _activeWorldRenderEngine = MutableStateFlow<WorldRenderEngine?>(null)

    /** Active 3D [WorldRenderEngine] currently mounted by WorldScreen, or null when unmounted. */
    val activeWorldRenderEngine: StateFlow<WorldRenderEngine?> = _activeWorldRenderEngine.asStateFlow()

    private val _selfAvatarComplexity = MutableStateFlow<AvatarComplexityReport?>(null)

    /**
     * Live evaluated Avatar Rendering Cost (ARC) report for the local resident published by the
     * active 3D renderer (Filament or GLES), or null when no renderer is actively publishing.
     */
    val selfAvatarComplexity: StateFlow<AvatarComplexityReport?> = _selfAvatarComplexity.asStateFlow()

    internal fun updateSelfAvatarComplexity(report: AvatarComplexityReport?) {
        _selfAvatarComplexity.value = report
    }

    /**
     * Resolves the local resident's [AvatarComplexityReport], preferring the live renderer report
     * when it matches the current scene's body attachments and falling back to evaluating
     * [AvatarComplexity.evaluate] directly against `session.scene` (using any cached decoded mesh
     * triangle counts from [meshes]) when no 3D renderer is actively publishing or when attachments
     * changed while the 3D view was paused.
     */
    fun resolveSelfAvatarComplexity(
        rendererReport: AvatarComplexityReport? = _selfAvatarComplexity.value,
    ): AvatarComplexityReport? {
        val selfId = session.selfId
        val selfAvatar = selfId?.let { session.scene.findByFullId(it) }
        if (selfAvatar == null) {
            return rendererReport
        }
        val bodyAttachments = session.scene.bodyAttachmentsOf(selfAvatar.localId)
        if (rendererReport != null &&
            rendererReport.localId == selfAvatar.localId &&
            rendererReport.attachmentCount == bodyAttachments.size
        ) {
            return rendererReport
        }
        return AvatarComplexity.evaluate(
            avatar = selfAvatar,
            bodyAttachments = bodyAttachments,
            triangleLookup = { obj ->
                val sculpt = obj.sculpt
                if (sculpt != null && sculpt.kind == SculptKind.MESH) {
                    meshes.peekTriangleCount(sculpt.assetId) ?: AvatarComplexity.defaultTriangleEstimate(obj)
                } else {
                    AvatarComplexity.defaultTriangleEstimate(obj)
                }
            },
            maxComplexity = maxAvatarComplexity.value,
            isSelf = true,
            nameLookup = { obj -> session.objectPropertiesFor(obj.localId, obj.fullId)?.name },
        )
    }

    internal fun registerActiveWorldRenderEngine(engine: WorldRenderEngine?) {
        val previous = _activeWorldRenderEngine.value
        if (previous != null && previous !== engine) {
            previous.onSelfComplexityUpdated = null
        }
        _activeWorldRenderEngine.value = engine
        if (engine != null) {
            engine.onSelfComplexityUpdated = ::updateSelfAvatarComplexity
            _selfAvatarComplexity.value = engine.selfComplexityReport()
        } else {
            _selfAvatarComplexity.value = null
        }
        if (engine == null || !engine.supportsExternalPresentationDisplay) {
            _externalPresentationState.update { current ->
                if (current.theaterModeEnabled) {
                    ExternalPresentationPolicy.setTheaterModeEnabled(current, enabled = false)
                } else {
                    current
                }
            }
        }
    }

    internal fun unregisterActiveWorldRenderEngine(engine: WorldRenderEngine) {
        if (_activeWorldRenderEngine.value === engine) {
            registerActiveWorldRenderEngine(null)
        }
    }

    fun setTheaterModeEnabled(
        enabled: Boolean,
        displayId: Int? = null,
    ) {
        if (enabled) {
            val fresh = displayPowerMonitor.refreshExternalDisplays()
            _externalPresentationState.update { current ->
                val synced = ExternalPresentationPolicy.onAvailableDisplaysChanged(current, fresh)
                ExternalPresentationPolicy.setTheaterModeEnabled(synced, enabled = true, preferredDisplayId = displayId)
            }
        } else {
            _externalPresentationState.update { current ->
                ExternalPresentationPolicy.setTheaterModeEnabled(current, enabled = false)
            }
        }
    }

    fun toggleTheaterMode() {
        val current = _externalPresentationState.value
        setTheaterModeEnabled(enabled = !current.theaterModeEnabled)
    }

    fun setExternalDisplayShowWornHuds(show: Boolean) {
        _externalPresentationState.update { current ->
            if (current.showWornHudsOnExternalDisplay == show) {
                current
            } else {
                current.copy(showWornHudsOnExternalDisplay = show)
            }
        }
    }

    fun toggleExternalDisplayShowWornHuds() {
        setExternalDisplayShowWornHuds(!_externalPresentationState.value.showWornHudsOnExternalDisplay)
    }

    fun selectExternalPresentationDisplay(displayId: Int) {
        setTheaterModeEnabled(enabled = true, displayId = displayId)
    }

    internal fun updateExternalPresentationSurfaceReady(
        ready: Boolean,
        widthPx: Int = 0,
        heightPx: Int = 0,
    ) {
        _externalPresentationState.update { current ->
            ExternalPresentationPolicy.onSurfaceReadyChanged(current, ready, widthPx, heightPx)
        }
    }

    internal fun onExternalPresentationDismissed(displayId: Int? = null) {
        _externalPresentationState.update { current ->
            ExternalPresentationPolicy.onPresentationDismissed(current, displayId)
        }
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
        isPrivacyShieldActive = { privacyShieldState.value.isActive },
        canShowNames = { !rlvaEnabled.value || session.rlva.canShowNames() },
        canSendIm = { targetId -> !rlvaEnabled.value || session.rlva.canSendIm(targetId) },
        canShowLocation = { !rlvaEnabled.value || session.rlva.canShowLocation() },
    )

    /** In-memory per-thread chat drafts preserved across tabs, threads, rotations, and reconnects. */
    val chatDrafts = ChatDraftStore()

    /** Foreground quick-reply toasts for live IM/group/conference arrivals. */
    val quickReplyToasts = QuickReplyToastController(draftStore = chatDrafts)

    /**
     * Conversation key (`im:`/`group:`/`conference:`) of the thread open
     * in ChatScreen, reported by the chat surface; arrivals for it never
     * pop a quick-reply toast over the thread being read.
     */
    val quickReplyOpenConversationKey = MutableStateFlow<String?>(null)

    private val quickReplyWiring = QuickReplyToastWiring(
        scope = scope,
        controller = quickReplyToasts,
        chat = session.chat,
        groupChat = session.groupChat,
        conferenceChat = session.conferenceChat,
        connectionState = session.state,
        fallbacksProvider = {
            val localized = LocalizedContextProvider.wrap(app)
            QuickReplyToastFallbacks(
                resident = localized.getString(R.string.notif_fallback_resident),
                group = localized.getString(R.string.notif_fallback_group),
                conference = localized.getString(R.string.notif_fallback_conference),
                member = localized.getString(R.string.notif_fallback_member),
            )
        },
        selfIdProvider = { session.selfId },
        appInForeground = { appInForeground.value },
        doNotDisturb = { session.doNotDisturb.value },
        notificationsEnabled = { kind ->
            when (kind) {
                QuickReplyToastKind.GROUP_IM -> notifyGroupChat.value

                QuickReplyToastKind.PRIVATE_IM,
                QuickReplyToastKind.CONFERENCE_IM,
                -> notifyPrivateIm.value
            }
        },
        mutedIds = { session.mutedIds.value },
        isGroupMuted = { isGroupMuted(it) },
        openConversationKey = { quickReplyOpenConversationKey.value },
        openBubbleConversationKeys = { backgroundNotifications.openBubbleConversationKeys() },
        isPrivacyShieldActive = { privacyShieldState.value.isActive },
        canShowNames = { !rlvaEnabled.value || session.rlva.canShowNames() },
        groupNameProvider = { gid ->
            session.groups.value.firstOrNull { it.id == gid }?.name.orEmpty()
        },
        conferenceTitleProvider = { sid ->
            session.conferenceSessions.value[sid]?.title.orEmpty()
        },
        draftStore = chatDrafts,
    ).also { it.start() }

    /** ChatScreen reports its open thread here; null when none is open. */
    fun setQuickReplyOpenConversation(conversationKey: String?) {
        quickReplyOpenConversationKey.value = conversationKey
    }

    /**
     * Sends a quick reply from a toast, checking target presence, connection state,
     * and active RLVa `@sendim` restrictions. Clears the shared [chatDrafts] entry
     * only when the reply is handed to the session.
     */
    fun sendQuickReply(item: QuickReplyToastItem, text: String): QuickReplySendResult {
        val result = evaluateQuickReplySend(
            item = item,
            text = text,
            connectionState = session.state.value,
            rlvaEnabled = rlvaEnabled.value,
            canSendIm = { targetId -> session.rlva.canSendIm(targetId) },
            dispatch = { kind, targetId, cleanText, peerName ->
                when (kind) {
                    QuickReplyToastKind.PRIVATE_IM -> session.sendInstantMessage(
                        toId = targetId,
                        text = cleanText,
                        peerName = peerName,
                    )

                    QuickReplyToastKind.GROUP_IM -> session.sendGroupChat(
                        groupId = targetId,
                        text = cleanText,
                    )

                    QuickReplyToastKind.CONFERENCE_IM -> session.sendConferenceChat(
                        targetId,
                        cleanText,
                    )
                }
            },
        )
        if (result == QuickReplySendResult.Sent) {
            item.draftKey()?.let(chatDrafts::clear)
        }
        return result
    }

    /** Opens the full conversation behind a toast and dismisses it while keeping any draft in [chatDrafts]. */
    fun openQuickReply(item: QuickReplyToastItem) {
        val targetId = item.replyTargetId ?: return
        if (item.draft.isNotBlank()) {
            item.draftKey()?.let { key -> chatDrafts.setDraft(key, item.draft) }
        }
        when (item.kind) {
            QuickReplyToastKind.PRIVATE_IM -> {
                imTarget.value = targetId to item.title
                backgroundNotifications.clearPrivateIm(targetId)
            }

            QuickReplyToastKind.GROUP_IM -> {
                groupTarget.value = targetId to item.title
                backgroundNotifications.clearGroupChat(targetId)
            }

            QuickReplyToastKind.CONFERENCE_IM -> {
                conferenceTarget.value = targetId to item.title
                backgroundNotifications.clearConferenceChat(targetId)
            }
        }
        val _ = quickReplyToasts.dismiss(item.coalesceKey)
    }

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

    internal fun isReconnectOrLoginActive(): Boolean {
        val state = session.state.value
        return state == ConnectionState.CONNECTING ||
            state == ConnectionState.RECONNECTING ||
            loginUi.value is LoginUi.Working ||
            isAutoReconnectActive()
    }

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
        val reconnectActive = state == ConnectionState.CONNECTING ||
            state == ConnectionState.RECONNECTING ||
            loginInProgress ||
            autoReconnectActive
        powerAndWifiLocks.syncWifiLock(
            keepWifiOn = keepWifi,
            sessionActive = sessionActive,
            agentPaused = agentPaused,
            voiceContinuityActive = voiceContinuityActive,
            reconnectActive = reconnectActive,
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
            multiHudPersistence.flushPending()
            val _ = scope.launch(Dispatchers.IO) {
                val _ = offlineOutboxStore.flushPendingPeers()
            }
            systemAudioPolicyGate.stopObserving()
            uiSounds.onAppBackgrounded()
            displayPowerMonitor.stop()
            soundController.cancelStereoPanTest()
            notificationTonePreview.stop()
            inventorySoundPreview.stop()
            scheduleBackgroundWorldTeardown()
        }
        if (inForeground) {
            clearForegroundServiceTimeoutState()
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
                refreshConnectivity = { connectivityObserver?.refreshNow() },
                wakeScheduledBackoff = { autoReconnectController.wakeScheduledBackoff() },
            )
            val _ = syncVoiceAndMediaForegroundService(foregroundEligible = true)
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
            mediaContinuityActive = pa.mediaContinuityActive,
            nowPlayingBanner = pa.nowPlayingBanner,
            masterMuted = audioSettings.value.masterMuted,
        )
    }

    private fun syncVoiceAndMediaForegroundService(
        snapshot: VoiceServiceSyncSnapshot = currentVoiceServiceSyncSnapshot(),
        foregroundEligible: Boolean = appInForeground.value,
        allowBackgroundMicrophonePromotion: Boolean = false,
        startIfNotRunning: Boolean = true,
    ): Job? {
        var syncJob: Job? = null
        val _ = reconcileForegroundServiceOnForegroundReturn(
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
                val mediaActive = resolveForegroundServiceMediaActive(
                    mediaActive = snapshot.mediaActive,
                    mediaContinuityActive = snapshot.mediaContinuityActive,
                )
                syncJob = scope.launch(Dispatchers.Main.immediate) {
                    val _ = ViewerService.syncMediaAndVoice(
                        context = app,
                        statusText = statusText,
                        voiceActive = voiceActive,
                        voiceConnecting = snapshot.voiceState == VoiceSessionState.CONNECTING,
                        voiceMuted = snapshot.microphoneMuted,
                        voiceSpeakerOn = snapshot.voiceSpeakerOn,
                        voiceCallLabel = snapshot.activeCallLabel,
                        mediaActive = mediaActive,
                        nowPlaying = snapshot.nowPlayingBanner,
                        foregroundEligible = foregroundEligible,
                        allowBackgroundMicrophonePromotion = allowBackgroundMicrophonePromotion,
                        masterMuted = snapshot.masterMuted,
                    )
                }
            },
        )
        return syncJob
    }

    private fun isLindenSessionActiveOrReconnecting(): Boolean = isEffectiveSessionActive(
        connectionState = session.state.value,
        loginInProgress = loginUi.value is LoginUi.Working,
        autoReconnectActive = isAutoReconnectActive(),
    )

    internal fun isAnySessionActiveOrReconnecting(): Boolean = isLindenSessionActiveOrReconnecting() || worldSession.value != null

    private fun resolveActiveGrid(): Grid {
        if (worldSession.value != null) {
            activeWorldGrid?.let { return it }
        }
        return resolveActiveGridState(
            retainedGrid = retainedGrid,
            lindenSessionActiveOrReconnecting = isLindenSessionActiveOrReconnecting(),
            selectedGridKey = prefs.gridKey,
            customGrids = customGrids.value,
        )
    }
    private fun refreshActiveGrid() {
        _activeGrid.value = resolveActiveGrid()
    }

    /**
     * Centralized grid-activation coordinator. Persists [gridKey] to [prefs], resolves the
     * effective active grid via [resolveActiveGrid] (preserving `retainedGrid` or an active
     * local world session while connected), refreshes [_activeGrid] and grid-scoped preferences,
     * and switches disk/in-memory/WebView/sound caches under [gridCacheMutex] when disconnected.
     */
    fun selectActiveGrid(
        gridKey: String,
        clearUntilRelogGroupSnoozes: Boolean = false,
    ) {
        prefs.gridKey = gridKey
        syncActiveGridSelection(clearUntilRelogGroupSnoozes = clearUntilRelogGroupSnoozes)
    }

    /**
     * Synchronizes [_activeGrid], [Prefs.activeGridCacheKey], grid-scoped preferences, and
     * (asynchronously under [gridCacheMutex]) disk caches to the current [resolveActiveGrid]
     * when disconnected.
     */
    internal fun syncActiveGridSelection(
        clearUntilRelogGroupSnoozes: Boolean = false,
    ) {
        val _ = syncActiveGridStateInMemory(
            clearUntilRelogGroupSnoozes = clearUntilRelogGroupSnoozes,
        )
        if (isAnySessionActiveOrReconnecting()) return
        trackGridCacheJob(
            scope.launch(Dispatchers.IO) {
                switchActiveGridCacheToResolvedLocked(
                    clearUntilRelogGroupSnoozes = clearUntilRelogGroupSnoozes,
                )
            },
        )
    }

    /**
     * Suspend variant of [selectActiveGrid] for coroutine callers that await completion of the
     * cache transition under [gridCacheMutex].
     */
    internal suspend fun activateGrid(
        gridKey: String? = null,
        clearUntilRelogGroupSnoozes: Boolean = false,
    ) {
        if (gridKey != null) {
            prefs.gridKey = gridKey
        }
        val _ = syncActiveGridStateInMemory(
            clearUntilRelogGroupSnoozes = clearUntilRelogGroupSnoozes,
        )
        switchActiveGridCacheToResolvedLocked(
            clearUntilRelogGroupSnoozes = clearUntilRelogGroupSnoozes,
        )
    }

    /**
     * Synchronously resolves the effective active grid via [resolveActiveGrid], updates
     * [_activeGrid], and when disconnected updates [Prefs.activeGridCacheKey],
     * [activeGridDisplayLabel], and reloads grid-scoped preferences. When a Linden or local world
     * session is active or reconnecting, preserves the session's active cache namespace.
     */
    internal fun syncActiveGridStateInMemory(
        clearUntilRelogGroupSnoozes: Boolean = false,
    ): Grid {
        val sessionActive = isAnySessionActiveOrReconnecting()
        val effectiveGrid = resolveActiveGrid()
        _activeGrid.value = effectiveGrid
        if (sessionActive) {
            return effectiveGrid
        }
        val targetKey = GridCacheKey.fromGrid(effectiveGrid)
        prefs.activeGridCacheKey = targetKey
        activeGridDisplayLabel.value = effectiveGrid.label
        val effectiveClearUntilRelog = clearUntilRelogGroupSnoozes || targetKey != caches.activeGridKey()
        reloadGridScopedPrefs(
            targetKey = targetKey,
            gridKey = effectiveGrid.key,
            clearUntilRelogGroupSnoozes = effectiveClearUntilRelog,
        )
        return effectiveGrid
    }

    private suspend fun switchActiveGridCacheToResolvedLocked(
        clearUntilRelogGroupSnoozes: Boolean = false,
    ) {
        gridCacheMutex.withLock {
            val _ = switchActiveGridCacheForResolvedGridLocked(
                clearUntilRelogGroupSnoozes = clearUntilRelogGroupSnoozes,
            )
        }
    }

    /**
     * Switches active grid caches to [resolveActiveGrid] while the caller already holds
     * [gridCacheMutex]. Returns `true` if the active disk cache namespace changed.
     */
    internal suspend fun switchActiveGridCacheForResolvedGridLocked(
        clearUntilRelogGroupSnoozes: Boolean = false,
    ): Boolean {
        if (isAnySessionActiveOrReconnecting()) return false
        val effectiveGrid = resolveActiveGrid()
        _activeGrid.value = effectiveGrid
        val previousCacheKey = caches.activeGridKey()
        switchActiveGridCacheLocked(
            grid = effectiveGrid,
            updateLindenSession = effectiveGrid.kind != DestinationKind.LINKPOINT_WORLD,
            clearUntilRelogGroupSnoozes = clearUntilRelogGroupSnoozes,
        )
        return caches.activeGridKey() != previousCacheKey
    }

    internal fun reloadAccountScopedPreferencesFromStore() {
        val accountKey = activeAccountKey()
        val legacyAccount = legacyActiveAccountKey()
        refreshOutfitLookbookState()
        reloadContactSets()
        reloadRecentPeople()
        aoProfile.value = prefs.loadAoProfile(accountKey, legacyAccount)
        assetBlacklistStore.loadPermanent(
            entries = prefs.loadAssetBlacklist(accountKey, legacyAccount),
            clearTemporary = false,
            selfAvatarId = session.selfId,
        )
        lindenLedger.reloadGuardrails(accountKey)
    }

    private fun activeGridLabel(): String = activeGrid.value.label

    @Volatile
    internal var foregroundServiceTimedOut: Boolean = false
        private set

    @Volatile
    internal var timedOutForegroundServiceTypes: Int = 0
        private set

    internal fun onForegroundServiceTimeout(
        timedOutFgsTypes: Int,
        serviceStopped: Boolean,
    ) {
        bugReporter.recordBreadcrumb(
            "service",
            "Foreground service timeout: types=$timedOutFgsTypes stopped=$serviceStopped",
        )
        timedOutForegroundServiceTypes = timedOutForegroundServiceTypes or timedOutFgsTypes
        val actions = resolveForegroundServiceTimeoutActions(
            timedOutFgsTypes = timedOutFgsTypes,
            serviceStopped = serviceStopped,
        )
        if (actions.markServiceTimedOut) {
            foregroundServiceTimedOut = true
        }
        if (actions.stopVoice) {
            hangUpVoiceCall()
        }
        if (actions.stopMedia) {
            parcelAudio.stopFromMediaControls()
            val nm = app.getSystemService(NotificationManager::class.java)
            val _ = runCatching { nm?.cancel(ViewerService.MEDIA_NOTIFICATION_ID) }
        }
    }

    internal fun clearForegroundServiceTimeoutState() {
        foregroundServiceTimedOut = false
        timedOutForegroundServiceTypes = 0
        ViewerService.clearTimedOutTypes()
    }

    internal fun syncForegroundService(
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
        val mediaActive = resolveForegroundServiceMediaActive(
            mediaActive = pa.isAnyStreamActive,
            mediaContinuityActive = pa.mediaContinuityActive,
        )
        val gridLabel = activeGridLabel()
        val regionName = session.region.value?.name?.takeIf { it.isNotBlank() } ?: lastKnownRegionName
        val resolvedStatus = statusOverride?.takeIf { it.isNotBlank() }
            ?: if (st == ConnectionState.RECONNECTING) autoReconnectState.value.formatStatusLocalized(app) else null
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
        if (!shouldStartForegroundServiceInSync(serviceRunning = false, foregroundEligible = foregroundEligible)) {
            bugReporter.recordBreadcrumb(
                "service",
                "Foreground service start skipped while backgrounded (timedOut=$foregroundServiceTimedOut)",
            )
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
    private val _observedConnected = MutableStateFlow(false)
    internal val observedConnectedForTesting: StateFlow<Boolean> = _observedConnected.asStateFlow()

    @Volatile private var lastDisconnectWasKick = false

    /**
     * Non-null when a previous process died mid-Filament-attempt (leftover
     * render-attempt marker): the persisted backend is reverted to Lumiya GLES
     * below so a native Filament crash cannot crash-loop every launch, and a
     * persistent crash-recovery notice is recorded in [Prefs.renderCrashRecoveryNotice]
     * so the explanation survives subsequent restarts and device reboots until
     * dismissed or retried.
     */
    private val interruptedRenderAttemptApi: FilamentGraphicsApi? =
        RenderBackendProbe.interruptedRenderAttemptApi(
            marker = prefs.renderAttemptMarker,
            persistedBackend = RenderEngineBackend.byKey(prefs.renderEngineBackendKey),
        ).also { attemptedApi ->
            if (attemptedApi != null) {
                prefs.renderEngineBackendKey = RenderEngineBackend.OPENGL_ES.key
                prefs.renderCrashRecoveryNotice = RenderBackendProbe.encodeCrashRecoveryNotice(attemptedApi)
            }
            if (prefs.renderAttemptMarker.isNotEmpty()) {
                prefs.renderAttemptMarker = ""
            }
        }

    /** Active 3D rendering backend (Filament PBR or Lumiya-inspired OpenGL ES 3.0/2.0). */
    val renderEngineBackend = MutableStateFlow(
        RenderEngineBackend.byKey(prefs.renderEngineBackendKey).also { backend ->
            if (backend == RenderEngineBackend.FILAMENT && prefs.renderCrashRecoveryNotice.isNotEmpty()) {
                prefs.renderCrashRecoveryNotice = ""
            }
        },
    )

    /** Selected Filament graphics API preference (Auto, Vulkan, or OpenGL ES). */
    val filamentGraphicsApi = MutableStateFlow(
        FilamentGraphicsApi.byKey(prefs.filamentGraphicsApiKey),
    )

    /** Monotonic nonce incremented when the user explicitly retries Filament/Vulkan after a latch or revert. */
    val renderEngineRetryNonce = MutableStateFlow(0)

    /** Live 3D render engine capability probe & Filament -> OpenGL ES auto-fallback state. */
    val renderBackendStatus = MutableStateFlow(
        RenderBackendProbe.detectDeviceGlEsVersion(app).let { (major, minor) ->
            val capability = RenderBackendProbe.detectDeviceVulkanCapability(app, allowEglProbe = false)
            val recoveredApi = interruptedRenderAttemptApi ?: if (renderEngineBackend.value == RenderEngineBackend.OPENGL_ES) {
                RenderBackendProbe.decodeCrashRecoveryNotice(prefs.renderCrashRecoveryNotice)
            } else {
                null
            }
            if (recoveredApi != null) {
                RenderBackendProbe.buildCrashRecoveryFallback(
                    apiPreference = recoveredApi,
                    glesMajor = major,
                    glesMinor = minor,
                    vulkanCapability = capability,
                )
            } else {
                RenderBackendProbe.evaluatePreFlight(
                    requested = renderEngineBackend.value,
                    glesMajor = major,
                    glesMinor = minor,
                    filamentApiPreference = filamentGraphicsApi.value,
                    vulkanCapability = capability,
                    vulkanRuntimeFallbackActive = RenderBackendProbe.isVulkanAutoFallbackActive(
                        prefs.vulkanAutoFallbackFingerprint,
                    ),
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

    /** Unified in-world Lag Meter pill and expandable Statistics HUD toggle on WorldScreen. */
    val showLagMeter = MutableStateFlow(prefs.showLagMeter)

    /** Controls self avatar & attachment visibility while camera is in Mouselook. */
    val mouselookSelfVisibility = MutableStateFlow(prefs.mouselookSelfVisibility)

    /** Backward-compatible boolean flow; prefer [mouselookSelfVisibility]. */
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

    internal val _disableCameraConstraints = MutableStateFlow(prefs.disableCameraConstraints)

    /** Expand camera zoom limit to 496m and bypass simulator constraint planes while preserving RLVa limits (default off). */
    val disableCameraConstraints: StateFlow<Boolean> = _disableCameraConstraints.asStateFlow()

    /** Active 3D in-world Area Search beacon, or null when cleared. */
    val activeBeacon = MutableStateFlow<WorldBeacon?>(null)

    /** Live non-destructive 3D diagnostic filter (category beacons, Highlight Transparent, and visibility overrides). */
    val renderDebugFilter = MutableStateFlow(
        RenderDebugFilter(
            mouselookSelfVisibility = prefs.mouselookSelfVisibility,
            showPropertyLines = prefs.showPropertyLines,
            showLandOwners = prefs.showLandOwners,
            banLineMode = prefs.banLineMode,
        ),
    )

    /** Saved Phototools camera bookmarks (persisted in [Prefs], bounded to 50). */
    val cameraBookmarks = MutableStateFlow<List<CameraBookmark>>(prefs.loadCameraBookmarks())
    val cameraRails = MutableStateFlow<List<app.linkpoint.core.scene.CameraRail>>(prefs.loadCameraRails())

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

    /** Pending inventory drag payload dropped onto the Chat tab selector to be handled by ChatScreen. */
    val pendingChatDropPayload = MutableStateFlow<app.linkpoint.viewer.ui.InventoryDragPayload?>(null)

    /** Latest inventory share outcome reported to the originating social surface. */
    val inventoryShareFeedback = MutableStateFlow<InventoryShareFeedback?>(null)
    private var inventoryShareFeedbackSeq = 0L

    /** Active Report Abuse modal target (resident, object, or general region report), or null when closed. */
    val abuseReportTarget = MutableStateFlow<AbuseReportTarget?>(null)

    /** Set when the resident opens a group chat from Groups; the chat screen switches to Groups and starts the session. */
    val groupTarget = MutableStateFlow<Pair<UUID, String>?>(null)

    /** Set when the resident starts or opens an ad-hoc conference; ChatScreen opens it in Messages. */
    val conferenceTarget = MutableStateFlow<Pair<UUID, String>?>(null)

    /** In-memory per-thread sent-message history buffers cleared on account switch or logout. */
    val chatSentHistory = ChatSentHistoryStore()

    /** In-memory session-scoped map of dismissed 1-to-1 IM peers to dismissal timestamps. */
    val dismissedImThreads = ImDismissedThreadStore()

    /** In-memory session-scoped chat thread selection, filters, transcript search, and scroll anchors. */
    val chatNavigationState = ChatNavigationStateStore()

    /** One-shot request to open ChatScreen on a specific sub-tab (`0` = Local, `1` = Messages, `2` = Groups). */
    val chatTabTarget = MutableStateFlow<Pair<Long, Int>?>(null)

    /** One-shot request to expand the notices panel for a group opened via a group notice notification. */
    val groupNoticeTarget = MutableStateFlow<UUID?>(null)
    private var chatNavSeq = 0L

    /** Optional target sub-tab inside PeopleHubScreen (e.g. legacy `debug_tab=RADAR` -> Nearby). */
    val peopleHubTab = MutableStateFlow<app.linkpoint.viewer.ui.PeopleHubTab?>(null)

    /** External SLurl destination waiting to prefill LoginScreen's start location when disconnected. */
    val pendingLoginDestination = MutableStateFlow<SlurlDestination?>(null)

    /** Inbound `linkpoint://pair/local-region?...` invite (e.g. via NFC tap) awaiting confirmation. */
    val pendingLocalRegionPairing = MutableStateFlow<app.linkpoint.core.tools.PairingPayload.LocalRegion?>(null)

    /** Inbound shared image/text or Upload Texture shortcut queued for AssetUploadScreen. */
    val pendingInboundUpload = MutableStateFlow<PendingInboundUpload?>(null)

    /** Inbound shared plain text awaiting in-app destination selection or Direct Share routing. */
    val pendingInboundTextShare = MutableStateFlow<PendingInboundTextShare?>(null)

    /** Disconnected launcher shortcut action (Teleport Home / Favorite Landmark) queued until login. */
    val pendingShortcutAction = MutableStateFlow<PendingShortcutAction?>(null)

    /** External SLurl destination awaiting explicit resident confirmation before teleporting in-session. */
    val pendingTeleportPrompt = MutableStateFlow<SlurlDestination?>(null)

    /** Event reminder SLURL targeting a different grid than the active grid, awaiting explicit user confirmation. */
    data class CrossGridReminderTeleportPrompt(
        val slurl: String,
        val reminderGridScope: String,
        val activeGridScope: String,
    )

    val pendingCrossGridReminderTeleport = MutableStateFlow<CrossGridReminderTeleportPrompt?>(null)

    /** SLurl destination queued from chat or social cards to prefill and view on the World Map tab. */
    val pendingMapDestination = MutableStateFlow<SlurlDestination?>(null)

    /** Pending `secondlife:///app/chat/<channel>/<text>` command awaiting explicit user confirmation. */
    val pendingChatCommandPrompt = MutableStateFlow<PendingChatCommand?>(null)

    /** Pending `linkpoint://routine/<id>` trigger awaiting explicit user confirmation. */
    val pendingRoutineTrigger = MutableStateFlow<PendingRoutineTrigger?>(null)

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
            avatarLoadingSilhouetteMode = prefs.auroraAvatarLoadingSilhouetteMode,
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

    /** One-shot avatar skeleton reset request observed by WorldScreen to invoke `renderer.resetAvatarSkeleton`. */
    val pendingSkeletonReset = MutableStateFlow<Long?>(null)

    internal val mcpBridge = McpSessionBridgeImpl(this)
    val quickRoutineRunner = QuickRoutineRunner(policy = mcpPolicy, bridge = mcpBridge)
    val quickRoutineStatus: StateFlow<QuickRoutineStatus> = quickRoutineRunner.status
    internal val customRoutinesState = MutableStateFlow(prefs.loadCustomRoutines(prefs.activeGridCacheKey))
    val customRoutines: StateFlow<List<QuickRoutine>> = customRoutinesState.asStateFlow()
    internal val allRoutinesState = MutableStateFlow(
        BuiltInRoutines.ALL + customRoutinesState.value,
    )
    val allRoutines: StateFlow<List<QuickRoutine>> = allRoutinesState.asStateFlow()
    internal val automationRulesState = MutableStateFlow(
        (prefs.loadAutomationRules(prefs.activeGridCacheKey) ?: DefaultAutomationRules.STARTER_RULES).map { rule ->
            if (rule.gridScope.isBlank()) rule.copy(gridScope = prefs.activeGridCacheKey) else rule
        },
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
            ensureChannelsWithContext = { backgroundNotifications.ensureChannelsRegistered(it) },
            channelConfigProvider = { channel ->
                BackgroundNotificationChannelConfig(
                    revision = notificationChannelRevisions.value[channel] ?: prefs.notificationChannelRevision(channel.channelId),
                    toneUri = notificationToneUris.value[channel],
                )
            },
        ),
        doNotDisturb = session.doNotDisturb,
        notifyMcpApprovals = notifyMcpApprovals,
        channelRegistrationContextProvider = { toneRotationDispatcher },
    )
    val mcpAuditLog = mcpPolicy.auditLog
    val mcpKillSwitchEngaged = mcpPolicy.killSwitchEngaged
    val mcpApprovalTimeoutMs: StateFlow<Long> = mcpPolicy.approvalTimeoutMs
    val mcpAppFunctionsEnabled = MutableStateFlow(prefs.mcpAppFunctionsEnabled)
    val externalRoutineIntentEnabled = MutableStateFlow(prefs.externalRoutineIntentEnabled)
    internal val appFunctionsSync = AppFunctionsSyncController(
        backend = PlatformAppFunctionStateBackend(app),
        initialMasterEnabled = prefs.mcpAppFunctionsEnabled,
    )
    val appFunctionsSyncState: StateFlow<AppFunctionsSyncSnapshot> =
        appFunctionsSync.state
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
    val externalRoutineTriggerToken = MutableStateFlow("")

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
    val buildGridSettings = MutableStateFlow(prefs.loadBuildGridSettings())

    fun updateBuildGridSettings(
        transform: (app.linkpoint.core.scene.BuildGridSettings) -> app.linkpoint.core.scene.BuildGridSettings,
    ) {
        val next = transform(buildGridSettings.value).sanitized()
        if (next == buildGridSettings.value) return
        prefs.saveBuildGridSettings(next)
        buildGridSettings.value = next
    }

    /**
     * Session-scoped inventory clipboard (Copy/Paste/Paste as Link): the
     * entries from the last Copy, single item or multi-selection; empty
     * when nothing is copied. Never persisted.
     */
    val inventoryClipboard = MutableStateFlow<List<InventoryClipboardItem>>(emptyList())
    val activePeopleHubTab = MutableStateFlow<String?>(null)
    val pendingTabNavigation = MutableStateFlow<Pair<Long, String>?>(null)
    val pendingInventoryReveal = MutableStateFlow<PendingInventoryRevealRequest?>(null)
    val pendingWearableEdit = MutableStateFlow<PendingWearableEditRequest?>(null)
    val pendingBuildStudioEdit = MutableStateFlow<PendingBuildStudioEditRequest?>(null)
    val activeMoreSubscreen = MutableStateFlow<String?>(null)
    val pendingMoreNavigation = MutableStateFlow<Pair<Long, String?>?>(null)
    val activeWorldToolName = MutableStateFlow("NONE")
    val pendingWorldToolNavigation = MutableStateFlow<Pair<Long, String>?>(null)
    val zenModeActive = MutableStateFlow(false)
    val pendingZenModeRequest = MutableStateFlow<Pair<Long, Boolean>?>(null)
    val activeStartupOverlay = MutableStateFlow("NONE")
    val pendingStartupOverlayNavigation = MutableStateFlow<Pair<Long, String>?>(null)
    val latestWorldStats = MutableStateFlow(WorldStats())

    private val resourcesReleased = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun releaseResources() {
        if (!resourcesReleased.compareAndSet(false, true)) return
        val _ = runCatching { bluetoothAudioMonitor.stop() }
        val _ = runCatching { systemAudioPolicyGate.stopObserving() }
        val _ = runCatching { soundController.release() }
        val _ = runCatching { uiSounds.release() }
        val _ = runCatching { spokenReadout.release() }
        val _ = runCatching { notificationTonePreview.release() }
        val _ = runCatching { inventorySoundPreview.release() }
        val _ = runCatching { incomingCallRingtone.release() }
        val _ = runCatching { voiceTelecomCoordinator.close() }
        val _ = runCatching { audioFocusCoordinator.release() }
        val _ = runCatching { sharedRenderPool.shutdown() }
    }

    /**
     * Cancels [scope] and synchronously releases audio, voice, policy, and render-pool resources.
     * Safe to call multiple times and under Robolectric's paused main looper where
     * `Job.invokeOnCompletion` may not fire while child coroutines are suspended on `Dispatchers.Main`.
     */
    fun close() {
        val _ = runCatching { scope.coroutineContext[kotlinx.coroutines.Job]?.cancel() }
        releaseResources()
    }

    init {
        val _ = scope.coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion {
            releaseResources()
        }
        val _ = scope.launch {
            session.region
                .map { it?.handle }
                .distinctUntilChanged()
                .collect { inventorySoundPreview.stop() }
        }
        val _ = scope.launch {
            session.state.collect { state ->
                if (state == ConnectionState.CONNECTED) {
                    syncFavoriteLandmarkOrderFromPrefs()
                } else {
                    inventorySoundPreview.stop()
                    spokenReadout.clearQueue()
                }
            }
        }
        val _ = scope.launch {
            kotlinx.coroutines.flow.combine(
                audioSettings.map { it.spokenReadoutEnabled }.distinctUntilChanged(),
                spokenReadout.state.map { it.isMuted }.distinctUntilChanged(),
            ) { enabled, muted ->
                enabled to muted
            }.collect { (enabled, muted) ->
                withContext(Dispatchers.Main) {
                    val _ = ViewerService.syncSpokenReadout(
                        context = app,
                        active = enabled,
                        muted = muted,
                    )
                }
            }
        }
        bluetoothAudioMonitor.start()
        systemAudioPolicyGate.startObserving()
        systemAudioPolicyGate.warmUpAsync()
        val _ = scope.launch(Dispatchers.IO) {
            savedPasswordCount.value = prefs.savedPasswordCount()
        }
        if (prefs.mcpEnabled || prefs.externalRoutineIntentEnabled) {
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
        McpRuntime.quickRoutineRunner = quickRoutineRunner
        McpRuntime.routinesProvider = { allRoutinesState.value }
        McpRuntime.appFunctionsEnabledProvider = { mcpAppFunctionsEnabled.value }
        McpRuntime.externalRoutineIntentEnabledProvider = { externalRoutineIntentEnabled.value }
        McpRuntime.externalRoutineTriggerTokenProvider = {
            externalRoutineTriggerToken.value.ifEmpty { prefs.externalRoutineTriggerToken }
        }
        McpRuntime.isSessionConnected = { session.state.value == ConnectionState.CONNECTED }
        McpRuntime.policyController = mcpPolicy
        McpRuntime.sessionBridge = mcpBridge
        mcpController.startAppFunctionsSync()
        session.setActiveGrid(initialGrid)
        syncFavoriteLandmarkOrderFromPrefs()
        session.voice.engine = voiceEngine
        voiceEngine.setTelecomRouteSelector { deviceType ->
            voiceTelecomCoordinator.requestEndpointChange(deviceType)
        }
        voiceEngine.setTelecomResumeRequester {
            voiceTelecomCoordinator.requestResumeCall()
        }
        val _ = voiceTelecomCoordinator.registerAppOnStartup()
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
        connectivityObserver?.refreshNow()
        renderBackendProbeJob = refreshRenderBackendCapabilityAsync()
        bugReporter.networkOnlineProvider = { networkMonitor.isOnline.value }
        bugReporter.contextProvider = {
            AutoBugReporter.SessionContextSnapshot(
                gridName = Grid.byKey(prefs.gridKey, customGrids.value).label,
                avatarName = session.selfName?.takeIf { it.isNotBlank() } ?: "—",
                regionName = session.region.value?.name ?: "—",
                connectionState = session.state.value.name,
                currentScreen = activeMoreSubscreen.value ?: activeAppTab.value,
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
                    "Doze exit detected (state=${st.name}); waking reconnect and recovering circuit, voice, and parcel audio",
                )
            },
            isOnlineProvider = { networkMonitor.isOnline.value },
            onEvictHttpConnections = { http.evictIdleConnections() },
            onVoiceHandover = { session.voice.onNetworkHandover() },
            onParcelAudioReconnect = {
                withContext(Dispatchers.Main) {
                    parcelAudio.reconnectActiveStreams()
                }
            },
        )
        connectivityObserver?.onDozeExit = { dozeExitCoordinator.onDozeExited() }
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
            val _ = NotificationChannelSoundReconciler.reconcileVoiceAndUpdateChannels(
                context = app,
                prefs = prefs,
                onIncomingVoiceRevisionUpdated = ::syncIncomingVoiceCallChannelRevision,
                onMissedVoiceRevisionUpdated = ::syncMissedVoiceCallChannelRevision,
                onAppUpdatesRevisionUpdated = ::syncAppUpdatesChannelRevision,
            )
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
                    val _ = assetBlacklistStore.clearTemporary()
                    griefGuard.onSessionOrRegionReset()
                }
                lastRegionHandle = handle
            }
        }
        scope.launch {
            val networkTransportFlow = networkMonitor.networkTransport
                ?: MutableStateFlow(NetworkTransport.NONE)
            val deviceContextFlow = kotlinx.coroutines.flow.combine(
                bluetoothAudioMonitor.state,
                networkMonitor.isOnline,
                networkMonitor.isMetered,
                networkMonitor.networkGeneration,
                networkTransportFlow,
            ) { btState, isOnline, isMetered, _, transport ->
                val effectiveTransport = when {
                    !isOnline -> NetworkTransport.NONE
                    transport != NetworkTransport.NONE -> transport
                    isMetered -> NetworkTransport.CELLULAR
                    else -> NetworkTransport.WIFI
                }
                btState to effectiveTransport
            }
            val sessionContextFlow = kotlinx.coroutines.flow.combine(
                session.region,
                session.parcel,
                displayPowerMonitor.telemetry,
                appInForeground,
                activeGridCacheKey,
            ) { region, parcel, telemetry, inForeground, gridScope ->
                AutomationContextSnapshot(
                    regionName = region?.name,
                    regionHandle = region?.handle,
                    parcelLocalId = parcel?.localId,
                    parcelName = parcel?.name,
                    batterySaverActive = telemetry.powerState.osPowerSaveMode || telemetry.powerState.appBatterySaver,
                    thermalThrottlingActive = telemetry.powerState.isThermalProtectionActive,
                    appInForeground = inForeground,
                    gridScope = gridScope,
                )
            }
            kotlinx.coroutines.flow.combine(sessionContextFlow, deviceContextFlow) { base, (btState, transport) ->
                base.copy(
                    bluetoothAudioConnected = btState.connected,
                    bluetoothAudioDeviceLabel = btState.deviceLabel,
                    networkTransport = transport,
                )
            }.collect { snapshot ->
                automationRuleEngine.onContextChanged(snapshot)
            }
        }
        scope.launch {
            displayPowerMonitor.externalDisplays.collect { displays ->
                _externalPresentationState.update { current ->
                    ExternalPresentationPolicy.onAvailableDisplaysChanged(current, displays)
                }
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
            var previousSyncState: AppearanceSyncState = session.appearanceSyncState.value
            session.appearanceSyncState.collect { syncState ->
                val wasActive = previousSyncState.isActive
                previousSyncState = syncState
                if (syncState is AppearanceSyncState.Idle && !wasActive) {
                    return@collect
                }
                val wornShape = session.wornWearables.value[WearableType.SHAPE]?.lastOrNull()
                appearanceDraft.onSyncStateChanged(
                    syncState = syncState,
                    shapeItemId = wornShape?.itemId,
                    shapeName = wornShape?.name,
                    ownerId = session.selfId,
                )
            }
        }
        scope.launch {
            session.scene.appearanceRevision.collect {
                val sid = session.selfId
                appearanceDraft.onAppearanceUpdate(sid, session.scene.avatarAppearance(sid))
            }
        }
        scope.launch {
            // Level-triggered, not edge-triggered: re-evaluate the flush on every
            // input that can make a queued entry ready (capabilities settling or
            // arriving, connection state, queue contents, connectivity return).
            // The previous capabilitiesSettled-only collector dropped its one
            // emission whenever the CONNECTED gate was closed at that instant,
            // caps landed after the settled flag, or a flush attempt failed --
            // stranding queued group chat with no further trigger to launch its
            // ChatSessionRequest on reconnect (Publish #615).
            combine(
                session.capabilitiesSettled,
                session.state,
                session.capabilities,
                outboundChatQueue.pendingMessages,
                networkMonitor.isOnline,
            ) { settled, state, _capabilities, pending, _online ->
                settled && state == ConnectionState.CONNECTED && pending.isNotEmpty()
            }.collect { shouldFlush ->
                if (shouldFlush) {
                    try {
                        val _ = flushOutboundChatQueueOnConnect()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        // A failed flush must not kill this collector: the next
                        // input change re-triggers the flush.
                        bugReporter.recordBreadcrumb(
                            "chat",
                            "Outbound chat flush failed: ${t.javaClass.simpleName}",
                        )
                    }
                }
            }
        }
        scope.launch {
            session.readyGroupSessions.collect { readyGroups ->
                if (readyGroups.isNotEmpty() && session.capabilitiesSettled.value && session.state.value == ConnectionState.CONNECTED) {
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
                try {
                    if (st != ConnectionState.DISCONNECTED) {
                        seenNonDisconnectedState = true
                    }
                    bugReporter.recordBreadcrumb("session", "Connection state -> ${st.name}")
                    if (st != ConnectionState.DISCONNECTED) {
                        syncPowerWifiLock(state = st)
                    }
                    if (st == ConnectionState.CONNECTING) {
                        groupChatHydratedForSession.set(false)
                        connectivityObserver?.start()
                        syncForegroundService()
                    }
                    if (st == ConnectionState.RECONNECTING) {
                        connectivityObserver?.start()
                        syncForegroundService(statusOverride = "Reconnecting…")
                    }
                    if (st == ConnectionState.CONNECTED) {
                        connectivityObserver?.start()
                        wasConnected = true
                        userInitiatedLogout = false
                        lastDisconnectWasKick = false
                        autoReconnectController.cancel()
                        _observedConnected.value = true
                        lastDisconnectNotice.value = null
                        bugReporter.onLoginCompleted()
                        val selfId = session.selfId
                        appearanceDraft.bindSelfId(selfId, session.scene.avatarAppearance(selfId))
                        if (selfId != null) {
                            multiHudPersistence.bindAndHydrate(
                                avatarId = selfId,
                                gridScope = prefs.activeGridCacheKey,
                            )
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
                        chatSentHistory.bindAccount(accountKey)
                        dismissedImThreads.bindAccount(accountKey)
                        chatNavigationState.bindAccount(accountKey)
                        lindenLedger.bindAccount(accountKey)
                        pinnedOutfitIds.value = outfitLookbookStore.loadPinnedIds(accountKey)
                        contactSetState.value = prefs.loadContactSets(accountKey)
                        hydrateRecentPeopleForAccount(accountKey)
                        aoProfile.value = prefs.loadAoProfile(accountKey, legacyAccount)
                        assetBlacklistStore.loadPermanent(
                            entries = prefs.loadAssetBlacklist(accountKey, legacyAccount),
                            clearTemporary = true,
                            selfAvatarId = session.selfId,
                        )
                        griefGuard.onSessionOrRegionReset()
                        griefPanicShieldController.reset()
                        syncForegroundService()
                        flushPendingInboundActionsOnConnect()
                        val _ = flushOutboundChatQueueOnConnect()
                        loadPendingOutboxOnConnect(accountKey)
                        chatHydrationJob?.cancel()
                        session.setServerDmSyncEnabled(serverDmHistorySyncEnabled.value)
                        if (chatLogsEnabled.value && selfId != null) {
                            launchLocalChatHistoryHydration(
                                accountKey = accountKey,
                                legacyAccount = legacyAccount,
                                selfId = selfId,
                                includeGroupChat = !groupChatHydratedForSession.get(),
                            )
                        }
                    }
                    if (st == ConnectionState.DISCONNECTED) {
                        clearConnectedOutboxUiState()
                        chatHydrationJob?.cancel()
                        chatHydrationJob = null
                        groupChatHydratedForSession.set(false)
                        session.clearHistoricalChat()
                        errorRecoveryManager.clearActiveError()
                        // This collector can lag a fast disconnect/reconnect: if a
                        // new session is already connecting/connected, this
                        // DISCONNECTED emission is superseded and must not drain
                        // the queue the new session is about to flush, nor start
                        // a competing auto-reconnect.
                        val kickedDisconnect = isKickDisconnect(
                            hostLastDisconnectWasKick = lastDisconnectWasKick,
                            sessionLastDisconnectWasKick = session.lastDisconnectWasKick,
                        )
                        val supersededByReconnect = session.state.value != ConnectionState.DISCONNECTED
                        val reconnectAlreadyScheduled =
                            !supersededByReconnect &&
                                isAutoReconnectActive() &&
                                userWantsConnected &&
                                autoReconnect.value &&
                                !userInitiatedLogout &&
                                !kickedDisconnect
                        val canStartAutoReconnect =
                            !supersededByReconnect &&
                                wasConnected &&
                                userWantsConnected &&
                                autoReconnect.value &&
                                !userInitiatedLogout &&
                                !kickedDisconnect &&
                                canAutoReconnect()
                        val willAutoReconnect =
                            supersededByReconnect || reconnectAlreadyScheduled || canStartAutoReconnect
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
                            if (seenNonDisconnectedState || ViewerService.isRunning) {
                                stopViewerService()
                            }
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
                        // Recheck supersession here, not only at handler entry: this
                        // collector can lag a fast disconnect/reconnect, and clearing
                        // transient/account state after the new session is already
                        // connecting/connected would wipe state the CONNECTED handler
                        // just loaded (e.g. aoProfile -> default disabled AO) with no
                        // later reload to restore it. If the reconnect fails, the next
                        // DISCONNECTED emission runs this cleanup then.
                        if (seenNonDisconnectedState && session.state.value == ConnectionState.DISCONNECTED) {
                            hoverSyncJob?.cancel()
                            localHoverHeight.value = 0f
                            appearanceDraft.reset(selfId = null, appearance = null)
                            pendingTeleportPrompt.value = null
                            pendingCrossGridReminderTeleport.value = null
                            pendingMapDestination.value = null
                            pendingChatCommandPrompt.value = null
                            pendingRoutineTrigger.value = null
                            groupInspectorJob?.cancel()
                            groupInspectorState.value = null
                            parcelInspectorJob?.cancel()
                            parcelInspectorState.value = null
                            paymentTarget.value = null
                            inventoryShareTarget.value = null
                            pendingChatDropPayload.value = null
                            inventoryShareFeedback.value = null
                            abuseReportTarget.value = null
                            groupTarget.value = null
                            conferenceTarget.value = null
                            groupNoticeTarget.value = null
                            peopleHubTab.value = null
                            notificationDrawerOpen.value = false
                            placesDrawerOpen.value = false
                            pendingMapRegionQuery.value = null
                            mcpPolicy.resetSessionState(
                                reason = if (willAutoReconnect) "disconnect_reconnecting" else "disconnect",
                                clearAuditLog = !willAutoReconnect,
                            )
                            mcpApprovalNotifications.cancelForSessionReset()
                        }
                        if (!willAutoReconnect) {
                            session.clearVoiceContinuity()
                            parcelAudio.clearReconnectMediaContinuity()
                            if (wasUserInitiatedLogout) {
                                if (seenNonDisconnectedState) {
                                    clearSessionTransientState(userInitiated = false)
                                } else {
                                    clearSessionNotifications()
                                }
                            } else {
                                backgroundNotifications.failTrackedDirectRepliesAfter(drainedQueuedIds) {
                                    if (seenNonDisconnectedState) {
                                        clearSessionTransientState(userInitiated = false)
                                    } else {
                                        clearSessionNotifications()
                                    }
                                }
                            }
                        }
                        uiSoundPolicy.resetCooldowns()
                        silencedIncomingCallId.value = null
                        incomingCallRingtone.stop()
                        VoiceCallNotifications.dismissIncomingCall(app)
                        if (seenNonDisconnectedState && session.state.value == ConnectionState.DISCONNECTED) {
                            subViews.reset()
                            boxUnpackCoordinator.reset()
                            _activeAssetUpload.value = null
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
                            sharedRenderPool.clear()
                        }
                        if (canStartAutoReconnect) {
                            scheduleAutoReconnect()
                            syncForegroundService(
                                statusOverride = "Reconnecting…",
                                autoReconnectActive = willAutoReconnect,
                            )
                        } else if (!willAutoReconnect && seenNonDisconnectedState) {
                            syncActiveGridSelection()
                        }
                        wasConnected = false
                        _observedConnected.value = false
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    bugReporter.recordBreadcrumb(
                        "session",
                        "Connection state handler failed for ${st.name}: ${t.javaClass.simpleName}",
                    )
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
                autoAcceptFriendTp = prefs.autoAcceptFriendTp,
                busyExemptFriendsFromTpDecline = prefs.busyExemptFriendsFromTpDecline,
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
        // Drive built-in client-side Animation Overrider whenever locomotion, region, simulator
        // animation epoch, HUD animation sources, or AO profile changes. On disconnects, local
        // teleports, or simulator handoffs, invalidate stale simulator playback tracking without
        // sending a stop packet to the old or disconnected simulator.
        scope.launch {
            var lastRegionHandle: Long? = null
            var lastAnimationEpoch: Long? = null
            val connectionAndSimulatorFlow = combine(
                session.state,
                session.region,
                session.simulatorAnimationEpoch,
            ) { st, region, animationEpoch -> Triple(st, region?.handle, animationEpoch) }
            val aoInputsFlow = combine(
                session.locomotion,
                _aoMouselookActive,
                aoProfile,
                session.selfAnimationSources,
            ) { locomotion, mouselook, profile, sources ->
                val effectiveLocomotion = if (mouselook && !locomotion.isMouselook) {
                    locomotion.copy(isMouselook = true)
                } else {
                    locomotion
                }
                Triple(effectiveLocomotion, profile, sources)
            }
            combine(connectionAndSimulatorFlow, aoInputsFlow) { simState, _ -> simState }
                .collect { (st, regionHandle, animationEpoch) ->
                    if (st == ConnectionState.CONNECTED) {
                        val regionChanged =
                            regionHandle != null && regionHandle != 0L && lastRegionHandle != null && regionHandle != lastRegionHandle
                        val epochAdvanced = lastAnimationEpoch != null && animationEpoch != lastAnimationEpoch
                        if (regionChanged || epochAdvanced) {
                            synchronized(aoLock) {
                                aoController.invalidateSimulatorState()
                            }
                        }
                        if (regionChanged) {
                            clearAllLocalTextures()
                        }
                        if (regionHandle != null && regionHandle != 0L) {
                            lastRegionHandle = regionHandle
                        }
                        lastAnimationEpoch = animationEpoch
                        evaluateAoNow()
                    } else {
                        lastRegionHandle = null
                        lastAnimationEpoch = null
                        synchronized(aoLock) {
                            aoController.invalidateSimulatorState()
                            if (aoRuntime.value.playingAssetId != null || aoRuntime.value.playingName != null) {
                                aoRuntime.value = aoRuntime.value.copy(
                                    playingAssetId = null,
                                    playingName = null,
                                )
                            }
                        }
                    }
                }
        }
        // Event-driven per-slot cycling scheduler: wakes only when connected, foregrounded, enabled,
        // not yielded/suppressed, and the active slot has cycling enabled with at least two animations.
        scope.launch {
            runAoSlotCycleScheduler(
                connectionState = session.state,
                powerProfile = session.powerProfile,
                aoProfile = aoProfile,
                locomotion = session.locomotion,
                aoRuntime = aoRuntime,
                mouselookActive = _aoMouselookActive,
                remainingDelayMs = { slot, _ ->
                    synchronized(aoLock) {
                        aoController.remainingSlotCycleMs(aoProfile.value.activeSet(), slot, System.currentTimeMillis())
                    }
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
                if (session.state.value == ConnectionState.CONNECTED) {
                    scheduleAppSearchFriendsSync(friends = friends)
                }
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
                            val imChannelKey = "im_$sid"
                            val selfId = session.selfId
                            val peerId = when {
                                e.fromId != null && e.fromId != selfId -> e.fromId

                                e.sessionId != null && selfId != null -> UUID(
                                    e.sessionId!!.mostSignificantBits xor selfId.mostSignificantBits,
                                    e.sessionId!!.leastSignificantBits xor selfId.leastSignificantBits,
                                )

                                else -> null
                            }
                            if (peerId != null) {
                                val _ = offlineOutboxStore.recordImPeer(account, imChannelKey, peerId, partner)
                            }
                            imChannelKey to "IM · $partner"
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
        hydrateRecentPeopleForAccount(activeAccountKey())
        scope.launch {
            session.recentPeople.drop(1).collect { entries ->
                persistRecentPeopleIfChanged(activeAccountKey(), entries)
            }
        }
        scope.launch {
            session.paymentNotices.drop(1).collect { notices ->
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
                        if (session.state.value == ConnectionState.CONNECTED) {
                            val _ = flushOutboundChatQueueOnConnect()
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
                scheduleAppSearchLandmarksSync()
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
                scheduleAppSearchLandmarksSync(
                    accountScope = prefs.canonicalAccountScope(gridKey, residentName),
                    gridKey = gridKey,
                    residentName = residentName,
                )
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
                    scheduleAppSearchOutfitsSync(accountScope)
                }
        }
        scope.launch {
            combine(
                session.state,
                session.inventory,
                session.scene.appearanceRevision,
                session.scene.structuralRevision,
            ) { st, inv, appRev, structRev ->
                if (st != ConnectionState.CONNECTED) return@combine null
                val cofId = session.currentOutfitFolderId() ?: return@combine null
                val myOutfitsId = session.myOutfitsFolderId() ?: return@combine null
                val outfitFolderIds = inv.children(myOutfitsId).mapTo(HashSet()) { it.id }
                val baseOutfitId = inv.items[cofId]
                    .orEmpty()
                    .firstOrNull { item ->
                        item.assetType == InventoryActionLogic.ASSET_LINK_FOLDER &&
                            item.assetId in outfitFolderIds
                    }
                    ?.assetId
                    ?: return@combine null
                Triple(baseOutfitId, appRev, structRev)
            }
                .distinctUntilChanged()
                .collectLatest { trigger ->
                    val folderId = trigger?.first ?: return@collectLatest
                    delay(750L)
                    withContext(Dispatchers.IO) {
                        val _ = captureOutfitAppearanceSnapshot(folderId)
                    }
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
                        if (isTransientSessionRecoveryNotice(notice, session.state.value)) {
                            bugReporter.recordBreadcrumb("session", "Suppressed transient recovery notice: ${notice.text}")
                        } else if (!shouldReportSessionErrorNotice(session.state.value, notice)) {
                            playUiSound(UiSoundEffect.ALERT)
                            bugReporter.recordBreadcrumb(
                                "session",
                                "Expected session rejection (${notice.reasonCode ?: notice.typedReason::class.simpleName ?: "notice"}): ${notice.text}",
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
                            loginJob?.cancel()
                            loginJob = null
                            loginUi.value = LoginUi.Idle
                            refreshActiveGrid()
                            val drainedIds = outboundChatQueue.drainAll().map { it.clientId }
                            if (session.state.value == ConnectionState.CONNECTING || session.state.value == ConnectionState.LOGGING_OUT) {
                                scope.launch {
                                    session.cancelConnection()
                                    stopViewerService()
                                }
                            } else {
                                stopViewerService()
                            }
                            backgroundNotifications.failTrackedDirectRepliesAfter(drainedIds) {
                                clearSessionNotifications()
                            }
                            session.clearReconnectSnapshot()
                            session.clearVoiceContinuity()
                            chatTranslationController.resetSessionState()
                            voiceLiveCaptions.resetForDisconnect()
                            parcelAudio.resetMeteredAudioOverride()
                            parcelAudio.clearReconnectMediaContinuity()
                            clearUntilRelogGroupSnoozes()
                        }
                        if (!userInitiatedLogout) {
                            lastDisconnectNotice.value = DisconnectNotice(
                                reason = notice.reason,
                                regionName = session.region.value?.name ?: lastKnownRegionName,
                                kicked = notice.kicked,
                                typedReason = notice.typedReason,
                            )
                        }
                    }

                    is ViewerNotice.Teleport -> {
                        playUiSound(UiSoundEffect.TELEPORT, respectDoNotDisturb = false)
                        bugReporter.recordBreadcrumb("teleport", "Teleport notice: ${notice.text}")
                    }

                    is ViewerNotice.Info -> {
                        bugReporter.recordBreadcrumb("notice", notice.text)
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
                            "Transient recovery notice [${err.code}]: ${err.debugMessage} (attempts=${err.attempts})",
                        )
                    } else {
                        bugReporter.captureEvent(
                            severity = BugReportSeverity.NETWORK_ERROR,
                            // Title is code+category only (matching ErrorRecoveryComponents): the
                            // message suffix split one failure into two fingerprints/reports
                            // ("[CAPS_FETCH] caps" vs "[CAPS_FETCH] caps: Operation failed…").
                            title = "[${err.code}] ${err.category}",
                            message = err.debugMessage,
                            details = "attempts=${err.attempts}; details=${err.details ?: emptyMap<String, String>()}",
                        )
                    }
                }
            }
        }
        // Keep ViewerService foreground notification status synchronized with auto-reconnect state.
        scope.launch {
            autoReconnectState.collect { st ->
                val reconnectActive = isAutoReconnectStateActive(st)
                parcelAudioAutoReconnectActive.value = reconnectActive
                syncPowerWifiLock(autoReconnectActive = reconnectActive)
                when (st) {
                    is AutoReconnectState.WaitingForNetwork -> syncForegroundService(statusOverride = st.formatStatusLocalized(app))

                    is AutoReconnectState.Scheduled -> syncForegroundService(statusOverride = st.formatStatusLocalized(app))

                    is AutoReconnectState.Attempting -> syncForegroundService(statusOverride = st.formatStatusLocalized(app))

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
                            voiceLiveCaptions.resetForDisconnect()
                            syncActiveGridSelection()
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
        // Keep ViewerService Live Updates region restart countdown synchronized with simulator alerts.
        scope.launch {
            session.regionRestartState.collect { restartState ->
                if (ViewerService.isRunning) {
                    withContext(Dispatchers.Main) {
                        val _ = ViewerService.syncRegionRestartState(app, restartState)
                    }
                }
            }
        }
        // Keep ViewerService Live Updates background task progress synchronized with box unpacks and asset uploads.
        scope.launch {
            kotlinx.coroutines.flow.combine(
                boxUnpackCoordinator.unpackProgress,
                _activeAssetUpload,
            ) { unpack, upload ->
                BackgroundTaskLiveUpdateState.fromUnpackState(unpack) ?: upload
            }.collect { taskState ->
                if (ViewerService.isRunning) {
                    withContext(Dispatchers.Main) {
                        val _ = ViewerService.syncBackgroundTaskProgress(app, taskState)
                    }
                }
            }
        }
        // Synchronize incoming/outgoing calls, spatial voice sessions, and region teleports with
        // Jetpack Core-Telecom while keeping incoming call notifications aligned with Telecom state.
        scope.launch {
            val voiceCoreFlow = kotlinx.coroutines.flow.combine(
                session.voice.state,
                session.voice.voiceContinuityActive,
                session.voice.isSpatialChannel,
                session.voice.activeCallLabel,
            ) { vs, continuityActive, isSpatial, callLabel ->
                TelecomVoiceCoreSnapshot(
                    voiceState = vs,
                    voiceContinuityActive = continuityActive,
                    isSpatialChannel = isSpatial,
                    activeCallLabel = callLabel,
                )
            }
            val telecomIncomingFlow = kotlinx.coroutines.flow.combine(
                session.voice.incomingCall,
                session.doNotDisturb,
                notifyIncomingVoiceCalls,
                silencedIncomingCallId,
            ) { incoming, dnd, notifyCalls, silencedId ->
                resolveTelecomIncomingCall(
                    incoming = incoming,
                    doNotDisturb = dnd,
                    notifyIncomingVoiceCalls = notifyCalls,
                    silencedCallId = silencedId,
                )
            }
            kotlinx.coroutines.flow.combine(
                voiceCoreFlow,
                session.region,
                telecomIncomingFlow,
            ) { core, region, telecomIncoming ->
                Triple(core, region?.name, telecomIncoming)
            }.collect { (core, regionName, telecomIncoming) ->
                voiceTelecomCoordinator.syncVoiceSession(
                    voiceState = core.voiceState,
                    voiceContinuityActive = core.voiceContinuityActive,
                    isSpatialChannel = core.isSpatialChannel,
                    activeCallLabel = core.activeCallLabel,
                    regionName = regionName,
                    incomingCall = telecomIncoming,
                )
                if (telecomIncoming == null && voiceTelecomCoordinator.hasActiveTelecomCall.value) {
                    withContext(Dispatchers.Main) {
                        VoiceCallNotifications.syncWithTelecomState(
                            context = app,
                            telecomCallActive = true,
                            incomingCallPending = false,
                        )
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
                    mediaContinuityActive = pa.mediaContinuityActive,
                    nowPlayingBanner = pa.nowPlayingBanner,
                    masterMuted = audio.masterMuted,
                )
            }.collect { snap ->
                bugReporter.recordBreadcrumb(
                    "voice",
                    "Voice=${snap.voiceState.name} Continuity=${snap.voiceContinuityActive} Muted=${snap.microphoneMuted} Speaker=${snap.voiceSpeakerOn} Music=${snap.musicName} MasterMuted=${snap.masterMuted}",
                )
                if (snap.voiceState == VoiceSessionState.CONNECTING || snap.voiceState == VoiceSessionState.CONNECTED) {
                    soundController.cancelStereoPanTest()
                    uiSounds.stop()
                    notificationTonePreview.stop()
                    inventorySoundPreview.stop()
                    spokenReadout.onVoiceOrRingtoneBecameActive()
                }
                val telecomPromotionPending = backgroundTelecomPromotionPending
                val isVoiceLive = isLiveVoiceSession(
                    voiceState = snap.voiceState,
                    voiceContinuityActive = snap.voiceContinuityActive,
                )
                val voiceEndedAfterTelecomAccept = telecomPromotionPending &&
                    backgroundTelecomPromotionAcceptCompleted &&
                    !isVoiceLive
                if (voiceEndedAfterTelecomAccept) {
                    clearBackgroundTelecomPromotion()
                }
                val effectiveSnap =
                    if (
                        telecomPromotionPending &&
                        !voiceEndedAfterTelecomAccept &&
                        !isVoiceLive
                    ) {
                        snap.copy(
                            voiceState = VoiceSessionState.CONNECTING,
                            activeCallLabel = snap.activeCallLabel ?: backgroundTelecomPromotionLabel,
                        )
                    } else {
                        snap
                    }
                val _ = syncVoiceAndMediaForegroundService(
                    snapshot = effectiveSnap,
                    foregroundEligible = appInForeground.value,
                    allowBackgroundMicrophonePromotion = telecomPromotionPending &&
                        !voiceEndedAfterTelecomAccept &&
                        !appInForeground.value,
                    startIfNotRunning = false,
                )
                if (snap.voiceState == VoiceSessionState.CONNECTED) {
                    clearBackgroundTelecomPromotion()
                }
            }
        }
        // Keep parcel audio metadata location hiding synced with Privacy Shield and RLVa @showloc.
        val _ = scope.launch {
            kotlinx.coroutines.flow.combine(
                privacyShieldState,
                rlvaEnabled,
                session.rlvaRestrictions,
            ) { shield, rlvaOn, _ ->
                shield.effectiveHideLocation(
                    rlvaHidesLocation = rlvaOn && !session.rlva.canShowLocation(),
                )
            }.collect { hideLoc ->
                parcelAudioHideLocation.value = hideLoc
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
                when (mode) {
                    IncomingCallAlertMode.FOREGROUND_RINGTONE -> {
                        withContext(Dispatchers.IO) {
                            VoiceCallNotifications.dismissIncomingCall(app)
                        }
                        if (incoming != null) {
                            withContext(Dispatchers.Main) {
                                soundController.cancelStereoPanTest()
                                uiSounds.stop()
                                notificationTonePreview.stop()
                                inventorySoundPreview.stop()
                                spokenReadout.onVoiceOrRingtoneBecameActive()
                                incomingCallRingtone.start(incoming.callId)
                            }
                        }
                    }

                    IncomingCallAlertMode.PENDING_POLICY_WARMUP -> {
                        withContext(Dispatchers.Main) {
                            incomingCallRingtone.stop()
                        }
                    }

                    IncomingCallAlertMode.BACKGROUND_NOTIFICATION -> {
                        withContext(Dispatchers.Main) {
                            incomingCallRingtone.stop()
                        }
                        if (incoming != null) {
                            val revision = incomingVoiceCallChannelRevision.value
                            val toneUri = incomingVoiceCallRingtoneUri.value
                            val posted = withContext(Dispatchers.IO) {
                                VoiceCallNotifications.showIncomingCall(
                                    context = app,
                                    call = incoming,
                                    channelRevision = revision,
                                    toneUri = toneUri,
                                )
                            }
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
                        withContext(Dispatchers.Main) {
                            incomingCallRingtone.stop()
                        }
                        withContext(Dispatchers.IO) {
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
        scope.launch {
            kotlinx.coroutines.flow.combine(
                session.state,
                session.chat,
                session.unreadImCounts,
            ) { state, chat, unreadCounts ->
                WearCompanionSnapshotMapper.mapUnreadIms(
                    connectionState = state,
                    chatEntries = chat,
                    unreadImCounts = unreadCounts,
                    knownNameLookup = { id -> session.knownName(id) },
                )
            }.collect { snapshot ->
                val _ = WearCompanionPublisher.publishUnreadIms(app, snapshot)
            }
        }
        scope.launch {
            kotlinx.coroutines.flow.combine(
                session.state,
                session.nearby,
            ) { state, nearby ->
                WearCompanionSnapshotMapper.mapNearbyRadar(
                    connectionState = state,
                    nearby = nearby,
                    knownNameLookup = { id -> session.knownName(id) },
                )
            }.collect { snapshot ->
                val _ = WearCompanionPublisher.publishNearbyRadar(app, snapshot)
            }
        }
        scope.launch {
            kotlinx.coroutines.flow.combine(
                session.state,
                allRoutines,
                quickRoutineStatus,
            ) { state, routines, status ->
                WearCompanionSnapshotMapper.mapRoutines(
                    connectionState = state,
                    routines = routines,
                    status = status,
                )
            }.collect { snapshot ->
                val _ = WearCompanionPublisher.publishRoutinesState(app, snapshot)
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
                if (accounts.isNotEmpty() || landmarks.isNotEmpty()) {
                    scheduleAppSearchLandmarksSync()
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

    private data class TelecomVoiceCoreSnapshot(
        val voiceState: VoiceSessionState,
        val voiceContinuityActive: Boolean,
        val isSpatialChannel: Boolean,
        val activeCallLabel: String?,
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
        val mediaContinuityActive: Boolean,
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

    fun acceptIncomingVoiceCall(
        callId: String?,
        fromTelecomAnswer: Boolean = false,
    ) {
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
        voiceTelecomCoordinator.onLocalCallAnswered(normalizedCallId)
        val allowForegroundPromotion = appInForeground.value
        if (fromTelecomAnswer && !allowForegroundPromotion) {
            backgroundTelecomPromotionPending = true
            backgroundTelecomPromotionAcceptCompleted = false
            backgroundTelecomPromotionLabel = pending.label
        }
        val promoteSyncJob = if (allowForegroundPromotion || fromTelecomAnswer) {
            syncVoiceAndMediaForegroundService(
                snapshot = currentVoiceServiceSyncSnapshot().copy(
                    voiceState = VoiceSessionState.CONNECTING,
                    activeCallLabel = pending.label,
                ),
                foregroundEligible = allowForegroundPromotion,
                allowBackgroundMicrophonePromotion = fromTelecomAnswer && !allowForegroundPromotion,
                startIfNotRunning = allowForegroundPromotion,
            )
        } else {
            null
        }
        scope.launch {
            promoteSyncJob?.join()
            val accepted = runCatching { session.acceptIncomingVoiceCall(normalizedCallId) }
                .getOrDefault(false)
            if (!accepted) {
                voiceTelecomCoordinator.onIncomingCallAcceptFailed(normalizedCallId)
                if (voiceTelecomCoordinator.isCallOnHold.value) {
                    val _ = voiceTelecomCoordinator.requestResumeCall()
                }
            }
            if (backgroundTelecomPromotionPending) {
                val isVoiceLive = isLiveVoiceSession(
                    voiceState = session.voice.state.value,
                    voiceContinuityActive = session.voice.voiceContinuityActive.value,
                )
                if (!accepted && !isVoiceLive) {
                    // The answered call never connected: drop the promotion hold
                    // and demote the microphone type again.
                    clearBackgroundTelecomPromotion()
                    val _ = syncVoiceAndMediaForegroundService(
                        foregroundEligible = appInForeground.value,
                        startIfNotRunning = false,
                    )
                } else {
                    backgroundTelecomPromotionAcceptCompleted = true
                }
            }
        }
    }

    fun rejectIncomingVoiceCall(callId: String? = null) {
        clearBackgroundTelecomPromotion()
        incomingCallRingtone.stop()
        VoiceCallNotifications.dismissIncomingCall(app)
        voiceTelecomCoordinator.onIncomingCallRejectedLocally(callId)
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
        clearBackgroundTelecomPromotion()
        voiceTelecomCoordinator.onLocalHangUp()
        scope.launch {
            val _ = runCatching { session.leaveVoice() }
        }
    }

    fun openVoiceCallUi() {
        requestAppNavigation(tab = "WORLD", worldTool = "VOICE_MIXER")
    }

    fun openRegionRestartEvacuationUi() {
        requestAppNavigation(tab = "WORLD")
        openNotificationDrawer()
    }

    internal suspend fun handleIncomingVoiceCallTimedOut(call: app.linkpoint.core.voice.IncomingVoiceCall) {
        voiceTelecomCoordinator.onIncomingCallTimedOut(call.callId)
        val _ = session.recordMissedVoiceCall(call)
        val shouldPostMissed = shouldPostMissedVoiceCallNotification(
            doNotDisturb = session.doNotDisturb.value,
            notifyMissedVoiceCalls = notifyMissedVoiceCalls.value,
            appInForeground = appInForeground.value,
        )
        withContext(Dispatchers.IO) {
            VoiceCallNotifications.dismissIncomingCall(app)
            if (shouldPostMissed) {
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
        passwordEditedManually: Boolean = false,
    ) {
        if (loginUi.value is LoginUi.Working || session.state.value != ConnectionState.DISCONNECTED) return
        val isLocalGrid = grid.key == Grid.LOCAL.key
        // TPV compliance: never assert agree_to_tos on the user's behalf for external grids.
        // The login screen presents the grid's Terms of Service and collects explicit acceptance first.
        // The built-in On-device Local Region is hosted locally on this device and has no external ToS.
        if (!isLocalGrid && !tosAccepted) {
            loginUi.value = LoginUi.Failed(
                message = loginFailureMessage(R.string.login_failed_tos_required, grid.label),
                code = "terms",
                typedReason = LoginFailureReason.TermsOfServiceNotAccepted(grid.label),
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
            parcelAudio.resetMeteredAudioOverride()
            clearUntilRelogGroupSnoozes()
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
            connectivityObserver?.start()
            try {
                var effectiveGrid = grid
                var effectivePassword = password
                if (isLocalGrid) {
                    val readyStatus = ensureLocalGridReady(
                        canStartInForeground = shouldStartLocalGridForegroundService(
                            appInForeground = appInForeground.value,
                            serviceRunning = LocalGridService.activeInstance != null,
                        ),
                        backgroundStartMessage =
                        localRegionStartMessage(R.string.login_local_region_background_start),
                        startTimeoutMessage = { seconds ->
                            localRegionStartQuantityMessage(
                                R.plurals.login_local_region_start_timeout,
                                seconds.toInt(),
                                seconds,
                            )
                        },
                        startLocalGrid = { startLocalGrid(prefs.localGridShareable) },
                    )
                    if (readyStatus is LocalGridStatus.Failed) {
                        loginUi.value = LoginUi.Failed(
                            message = readyStatus.message,
                            typedReason = LoginFailureReason.LocalGridFailed(readyStatus.message),
                        )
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
                val handoff = _pendingHandoffSession.value
                if (!isLocalGrid &&
                    !isAutoReconnect &&
                    handoff != null &&
                    handoff.hasLocalReleaseToken &&
                    localHandoffReleaseEnabled.value
                ) {
                    val releaseResult = localHandoffCoordinator.requestSessionRelease(
                        serviceId = handoff.localServiceId,
                        nonce = handoff.localNonce,
                    )
                    val releasedCleanly = releaseResult is LocalHandoffReleaseResult.Released
                    bugReporter.recordBreadcrumb(
                        "handoff",
                        "Local session release result: ${releaseResult::class.simpleName}",
                    )
                    _pendingHandoffSession.value = handoff.copy(
                        localServiceId = null,
                        localNonce = null,
                        guidedFallbackActive = !releasedCleanly,
                    )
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
                    if (LoginCredentialPolicy.shouldOfferSave(
                            gridKey = grid.key,
                            residentName = name,
                            password = password,
                            passwordEditedManually = passwordEditedManually,
                            isAutoReconnect = isAutoReconnect,
                        )
                    ) {
                        val trimmedName = name.trim()
                        _pendingCredentialSave.value = PendingCredentialSave(
                            id = LoginCredentialCodec.formatIdentifier(trimmedName, grid.key),
                            gridKey = LoginCredentialCodec.normalizeGridKey(grid.key),
                            residentName = trimmedName,
                            password = password,
                        )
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
                val priorSelfId = session.selfId ?: session.retainedReconnectAgentId
                val nextSelfId = runCatching { UUID.fromString(result.agentId) }.getOrNull()
                val sessionChanged =
                    (priorSessionGridKey != null && nextSessionGridKey != null && priorSessionGridKey != nextSessionGridKey) ||
                        (priorSelfId != null && nextSelfId != null && priorSelfId != nextSelfId)
                if (sessionChanged) {
                    clearSessionTransientState(userInitiated = false)
                }
                val clearTransientForRelog = shouldClearSessionAudioAndSnoozesOnLogin(
                    isAutoReconnect = isAutoReconnect,
                    sessionChanged = sessionChanged,
                )
                if (clearTransientForRelog) {
                    parcelAudio.resetMeteredAudioOverride()
                }
                activeSessionGridKey = grid.key
                activeSessionResidentName = name.trim().ifEmpty { "${result.firstName} ${result.lastName}".trim() }
                switchActiveGridCache(
                    grid = grid,
                    clearUntilRelogGroupSnoozes = clearTransientForRelog,
                )
                session.connect(result, grid)
                _pendingHandoffSession.value?.let { pending ->
                    requestAppNavigation(
                        tab = pending.tab,
                        moreScreen = pending.moreScreen,
                        clearMoreScreen = pending.moreScreen == null,
                    )
                    _pendingHandoffSession.value = null
                }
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
                        message = e.debugMessage,
                        rejectedCode = e.code == "mfa_failed" || e.reason == "mfa_failure" || cleanToken.isNotEmpty(),
                        typedReason = e.typedReason,
                    )
                } else {
                    loginUi.value = LoginUi.Failed(
                        message = e.debugMessage,
                        code = e.code,
                        typedReason = e.typedReason,
                    )
                }
                if (session.state.value == ConnectionState.DISCONNECTED && !isAutoReconnectActive()) {
                    stopSessionForegroundService()
                }
            } catch (e: LoginValidationException) {
                loginUi.value = LoginUi.Failed(
                    message = e.debugMessage,
                    typedReason = e.typedReason,
                )
                if (session.state.value == ConnectionState.DISCONNECTED && !isAutoReconnectActive()) {
                    stopSessionForegroundService()
                }
            } catch (e: IllegalArgumentException) {
                loginUi.value = LoginUi.Failed(
                    message = e.message ?: loginFailureMessage(R.string.login_failed_check_details),
                    typedReason = LoginFailureReason.InvalidInput,
                )
                if (session.state.value == ConnectionState.DISCONNECTED && !isAutoReconnectActive()) {
                    stopSessionForegroundService()
                }
            } catch (e: LoginTransportException) {
                loginUi.value = LoginUi.Failed(
                    message = e.debugMessage,
                    typedReason = e.typedReason,
                )
                if (session.state.value == ConnectionState.DISCONNECTED && !isAutoReconnectActive()) {
                    stopSessionForegroundService()
                }
            } catch (e: Exception) {
                val detail =
                    e.message ?: e::class.simpleName
                        ?: loginFailureMessage(R.string.login_failed_unknown_error)
                loginUi.value = LoginUi.Failed(
                    message = loginFailureMessage(R.string.login_failed_could_not_connect, detail),
                    typedReason = LoginFailureReason.ConnectionError(detail),
                )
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

    private fun abortInFlightLindenLoginAndConnection(markUserInitiatedLogout: Boolean = false) {
        userWantsConnected = false
        autoReconnectController.cancel()
        loginJob?.cancel()
        loginJob = null
        loginUi.value = LoginUi.Idle
        session.clearReconnectSnapshot()
        session.clearVoiceContinuity()
        parcelAudio.clearReconnectMediaContinuity()
        if (session.state.value != ConnectionState.DISCONNECTED) {
            if (markUserInitiatedLogout) {
                userInitiatedLogout = true
            }
            scope.launch {
                session.cancelConnection()
                stopViewerService()
            }
        } else {
            stopViewerService()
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
        session.clearVoiceContinuity()
        chatTranslationController.resetSessionState()
        chatIntelligenceController.resetSessionState()
        voiceLiveCaptions.resetForDisconnect()
        parcelAudio.resetMeteredAudioOverride()
        parcelAudio.clearReconnectMediaContinuity()
        clearUntilRelogGroupSnoozes()
        if (session.state.value == ConnectionState.CONNECTING || session.state.value == ConnectionState.LOGGING_OUT) {
            userInitiatedLogout = true
            scope.launch {
                session.cancelConnection()
                stopViewerService()
                syncActiveGridSelection()
            }
        } else if (session.state.value == ConnectionState.DISCONNECTED) {
            stopViewerService()
            syncActiveGridSelection()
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

    private val cacheOverviewRefreshGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile
    internal var lastCacheOverviewRefreshJob: kotlinx.coroutines.Job? = null

    internal fun setCacheOverviewForTest(overview: CacheOverview) {
        cacheOverviewRefreshGeneration.incrementAndGet()
        lastCacheOverviewRefreshJob?.cancel()
        cacheOverview.value = overview
    }

    fun refreshCacheOverview() {
        val generation = cacheOverviewRefreshGeneration.incrementAndGet()
        lastCacheOverviewRefreshJob?.cancel()
        val job = scope.launch(Dispatchers.IO) {
            gridCacheMutex.withLock {
                val _ = webViewStorage.refreshStorageSnapshot()
                val _ = chatTranslationController.refreshStorageSnapshot()
                val snapshot = caches.overview()
                if (cacheOverviewRefreshGeneration.get() == generation) {
                    cacheOverview.value = snapshot
                }
            }
        }
        lastCacheOverviewRefreshJob = job
        trackGridCacheJob(job)
    }

    @Volatile
    internal var lastCacheLimitReconfigureJob: kotlinx.coroutines.Job? = null

    internal enum class StreamingCacheResetAudioMode {
        /** Releases active parcel audio players before reset and reconnects them in `finally`. */
        RELEASE_AND_RECONNECT,

        /** Permanently releases parcel audio and resets metered override before reset without reconnecting. */
        FULL_RELEASE,
    }

    /**
     * Coordinates main-thread teardown of active parcel audio and `VIDEO_OVERLAY` ExoPlayers
     * before a streaming [androidx.media3.datasource.cache.SimpleCache] reset under [gridCacheMutex],
     * then increments [streamingCacheGeneration] and (when applicable) reconnects parcel audio in `finally`.
     */
    internal suspend fun <T> withStreamingCacheResetLocked(
        resetStreamingCache: Boolean,
        audioMode: StreamingCacheResetAudioMode = StreamingCacheResetAudioMode.RELEASE_AND_RECONNECT,
        afterMainTeardown: () -> Unit = {},
        block: suspend () -> T,
    ): T {
        if (!resetStreamingCache) {
            return block()
        }
        withContext(Dispatchers.Main) {
            when (audioMode) {
                StreamingCacheResetAudioMode.RELEASE_AND_RECONNECT -> parcelAudio.releaseActivePlayersForCacheReset()

                StreamingCacheResetAudioMode.FULL_RELEASE -> {
                    parcelAudio.resetMeteredAudioOverride()
                    parcelAudio.release()
                }
            }
            activeExoPlayerRegistry.releaseVideoOverlaysForCacheReset()
            afterMainTeardown()
        }
        return try {
            block()
        } finally {
            _streamingCacheGeneration.update { it + 1L }
            if (audioMode == StreamingCacheResetAudioMode.RELEASE_AND_RECONNECT) {
                withContext(Dispatchers.Main + NonCancellable) {
                    parcelAudio.reconnectActiveStreams()
                }
            }
        }
    }

    internal fun applyCacheTotalLimitMbAsync(limitMb: Int): kotlinx.coroutines.Job = scope.launch(Dispatchers.IO) {
        gridCacheMutex.withLock {
            caches.setTotalLimitMb(limitMb)
            val newRoot = caches.rootDirectory()
            val newStreamingLimit = caches.bucketLimitBytes(CacheBucket.STREAMING)
            val newStreamingEnabled = caches.isBucketEnabled(CacheBucket.STREAMING)
            val needsStreamReset = streamingCache.willResetStreamingCache(
                newRootDir = newRoot,
                newStreamingLimitBytes = newStreamingLimit,
                newStreamingEnabled = newStreamingEnabled,
            )
            withStreamingCacheResetLocked(resetStreamingCache = needsStreamReset) {
                streamingCache.reconfigure(
                    newRootDir = newRoot,
                    newStreamingLimitBytes = newStreamingLimit,
                    newDownloadsLimitBytes = caches.bucketLimitBytes(CacheBucket.DOWNLOADS),
                    newStreamingEnabled = newStreamingEnabled,
                    newDownloadsEnabled = caches.isBucketEnabled(CacheBucket.DOWNLOADS),
                )
                caches.enforceGlobalBudget()
                cacheOverview.value = caches.overview()
            }
        }
    }.also {
        lastCacheLimitReconfigureJob = it
        trackGridCacheJob(it)
    }

    fun setCacheTotalLimitMb(limitMb: Int) {
        prefs.cacheTotalLimitMb = limitMb
        val applied = prefs.cacheTotalLimitMb
        cacheTotalLimitMb.value = applied
        val _ = applyCacheTotalLimitMbAsync(applied)
    }

    /** Runs [action] while holding [gridCacheMutex] to serialize cache configuration and transitions. */
    internal suspend fun <T> withGridCacheLock(action: suspend () -> T): T = gridCacheMutex.withLock { action() }

    /** Suspends until any in-flight serialized grid cache operation releases [gridCacheMutex]. */
    private val pendingGridCacheJobs = java.util.concurrent.CopyOnWriteArrayList<Job>()

    internal fun trackGridCacheJob(job: Job) {
        val _ = pendingGridCacheJobs.add(job)
        val _ = job.invokeOnCompletion { val _ = pendingGridCacheJobs.remove(job) }
    }

    internal suspend fun awaitGridCacheIdle() {
        while (true) {
            val jobs = pendingGridCacheJobs.toList()
            if (jobs.isEmpty()) break
            jobs.forEach { it.join() }
        }
        gridCacheMutex.withLock {}
    }

    /**
     * Switch all disk and in-memory caches to [grid]'s isolated namespace before connecting to a
     * session on that grid, preventing cross-grid asset/UUID collisions and data leakage.
     */
    internal suspend fun switchActiveGridCache(
        grid: Grid,
        updateLindenSession: Boolean = grid.kind != DestinationKind.LINKPOINT_WORLD,
        clearUntilRelogGroupSnoozes: Boolean = true,
    ) {
        gridCacheMutex.withLock {
            switchActiveGridCacheLocked(
                grid = grid,
                updateLindenSession = updateLindenSession,
                clearUntilRelogGroupSnoozes = clearUntilRelogGroupSnoozes,
            )
        }
    }

    internal fun reloadAutomationPrefs(
        gridScope: String,
        cancelPendingTriggers: Boolean = false,
    ) {
        val canonicalScope = prefs.resolveGridScope(gridScope)
        if (cancelPendingTriggers) {
            automationRuleEngine.onGridSwitched()
        }
        val reloadedRoutines = prefs.loadCustomRoutines(canonicalScope)
        customRoutinesState.value = reloadedRoutines
        allRoutinesState.value = BuiltInRoutines.ALL + reloadedRoutines
        val reloadedRules = (prefs.loadAutomationRules(canonicalScope) ?: DefaultAutomationRules.STARTER_RULES)
            .map { rule -> if (rule.gridScope.isBlank()) rule.copy(gridScope = canonicalScope) else rule }
        automationRulesState.value = reloadedRules
    }

    private fun reloadGridScopedPrefs(
        targetKey: String,
        gridKey: String,
        clearUntilRelogGroupSnoozes: Boolean = true,
    ) {
        avatarOverrides.value = prefs.loadAvatarOverrides(targetKey)
        contacts.value = prefs.loadContacts(targetKey)
        chatTranslationAutoThreadIds.value = prefs.loadChatTranslationAutoThreadIds(targetKey)
        chatAiOptOutThreadIds.value = prefs.loadChatAiOptOutThreadIds(targetKey)
        reloadPersistedGroupChatSilence(targetKey, clearUntilRelog = clearUntilRelogGroupSnoozes)
        val reloadedRlvaOwners = prefs.loadRlvaTrustedOwners(targetKey)
        rlvaTrustedOwners.value = reloadedRlvaOwners
        val reloadedLovenseConfig = prefs.loadLovenseConfig(targetKey)
        lovenseConfig.value = reloadedLovenseConfig
        lastSyncedMaturityRating.value = prefs.loadLastSyncedMaturityRating(targetKey)
        recentTeleportLocations.value = prefs.loadRecentTeleportLocations(gridKey)
        syncFavoriteLandmarkOrderFromPrefs()
        session.setRlvaTrustedOwners(reloadedRlvaOwners)
        session.configureLovense(reloadedLovenseConfig)
        reloadAutomationPrefs(targetKey, cancelPendingTriggers = true)
    }

    private fun clearAccountScopedState() {
        multiHudPersistence.onSessionDisconnected(clearOverrides = true)
        val _ = scope.launch(Dispatchers.IO) {
            val _ = offlineOutboxStore.flushPendingPeers()
        }
        pinnedOutfitIds.value = emptySet()
        contactSetState.value = ContactSetState.EMPTY
        avatarMarkColors.value = emptyMap()
        batchTeleportJob?.cancel()
        batchTeleportJob = null
        aoProfile.value = AoProfile()
        _aoMouselookActive.value = false
        synchronized(aoLock) {
            aoController.reset()
            aoRuntime.value = AoRuntimeState()
        }
        assetBlacklistStore.clearAll()
        lindenLedger.reset()
    }

    private suspend fun switchActiveGridCacheLocked(
        grid: Grid,
        updateLindenSession: Boolean = grid.kind != DestinationKind.LINKPOINT_WORLD,
        clearUntilRelogGroupSnoozes: Boolean = true,
    ) {
        val targetKey = GridCacheKey.fromGrid(grid)
        val effectiveClearUntilRelog = clearUntilRelogGroupSnoozes || targetKey != caches.activeGridKey()
        prefs.activeGridCacheKey = targetKey
        reloadGridScopedPrefs(
            targetKey = targetKey,
            gridKey = grid.key,
            clearUntilRelogGroupSnoozes = effectiveClearUntilRelog,
        )
        activeGridDisplayLabel.value = grid.label
        if (updateLindenSession) {
            session.setActiveGrid(grid)
        }
        if (!updateLindenSession) {
            // A grid-switch job launched while disconnected can land after a fast
            // reconnect; never wipe account state (AO profile, pinned outfits,
            // contacts, blacklist, ledger) out from under a CONNECTED session,
            // whose CONNECTED handler already reloaded it. Pre-connect switches
            // (login, enterWorld) are not CONNECTED, so their clear still runs.
            if (session.state.value != ConnectionState.CONNECTED) {
                clearAccountScopedState()
            }
        }
        if (targetKey == caches.activeGridKey()) {
            activeGridCacheKey.value = targetKey
            return
        }
        outboundChatQueue.clear()
        clearSessionNotifications()
        if (updateLindenSession && session.state.value != ConnectionState.CONNECTED) {
            clearAccountScopedState()
        }
        chatTranslationController.resetSessionState()
        chatIntelligenceController.resetSessionState()
        voiceLiveCaptions.resetForDisconnect()
        mcpPolicy.resetSessionState(reason = "grid_switch", clearAuditLog = true)
        mcpApprovalNotifications.cancelForSessionReset()
        withStreamingCacheResetLocked(
            resetStreamingCache = true,
            audioMode = StreamingCacheResetAudioMode.FULL_RELEASE,
            afterMainTeardown = {
                clearSessionTransientState(userInitiated = false)
                webViewStorage.onGridSwitched(targetKey)
            },
        ) {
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
        activeRenderEngineRegistry.dispatchInvalidateGpuCaches(
            flushTextures = true,
            flushGeometry = true,
            flushMedia = true,
        )
        streamingCache.clearMemoryCache()
        _mapTileCacheTrimSignal.value += 1L
        if (clearStagedSoundFiles) {
            inventorySoundPreview.stop()
        }
    }

    fun setCacheLocationExternal(external: Boolean) {
        val effectiveExternal = external && hasExternalCacheDir
        val runningLabel =
            if (effectiveExternal) {
                cacheOperationMessage(R.string.settings_cache_operation_move_running_external)
            } else {
                cacheOperationMessage(R.string.settings_cache_operation_move_running_internal)
            }
        val successMessage =
            if (effectiveExternal) {
                cacheOperationMessage(R.string.settings_cache_operation_moved_external)
            } else {
                cacheOperationMessage(R.string.settings_cache_operation_moved_internal)
            }
        val alreadyActiveMessage =
            if (effectiveExternal) {
                cacheOperationMessage(R.string.settings_cache_operation_already_external)
            } else {
                cacheOperationMessage(R.string.settings_cache_operation_already_internal)
            }
        val _ = cacheOperationCoordinator.launchGuarded(
            runningLabel = runningLabel,
            failureFallback = cacheOperationMessage(R.string.settings_cache_operation_move_failed),
        ) {
            gridCacheMutex.withLock {
                val result = applyCacheLocationLocked(effectiveExternal)
                if (!result.changed) {
                    alreadyActiveMessage
                } else if (result.cleanupWarnings.isEmpty()) {
                    successMessage
                } else {
                    "$successMessage (${result.cleanupWarnings.joinToString("; ")})"
                }
            }
        }
    }

    internal suspend fun applyCacheLocationLocked(
        requestedExternal: Boolean,
        updateOverview: Boolean = true,
    ): CacheLocationChangeResult {
        val effectiveExternal = requestedExternal && hasExternalCacheDir
        val newRoot = resolveCacheRootPath(effectiveExternal)
        if (newRoot.absolutePath == caches.baseRootDirectory().absolutePath) {
            val result = caches.configureLocation(
                newRootDir = newRoot,
                isExternal = effectiveExternal,
                clearOldLocation = false,
            )
            prefs.cacheLocationExternal = effectiveExternal
            if (updateOverview) {
                val _ = runCatching { cacheOverview.value = caches.overview() }
            }
            return result
        }
        return withStreamingCacheResetLocked(resetStreamingCache = true) {
            try {
                backgroundCache.resetPendingWrites()
                val streamingLimitBytes = caches.bucketLimitBytes(CacheBucket.STREAMING)
                val downloadsLimitBytes = caches.bucketLimitBytes(CacheBucket.DOWNLOADS)
                val streamingEnabled = caches.isBucketEnabled(CacheBucket.STREAMING)
                val downloadsEnabled = caches.isBucketEnabled(CacheBucket.DOWNLOADS)
                val result = caches.configureLocation(
                    newRootDir = newRoot,
                    isExternal = effectiveExternal,
                    clearOldLocation = true,
                    onBeforeDeleteOldRoot = { nextGridRoot ->
                        inventorySoundPreview.stop()
                        soundController.switchCacheDirectory(File(nextGridRoot, "sound_stage"))
                        streamingCache.reconfigure(
                            newRootDir = nextGridRoot,
                            newStreamingLimitBytes = streamingLimitBytes,
                            newDownloadsLimitBytes = downloadsLimitBytes,
                            newStreamingEnabled = streamingEnabled,
                            newDownloadsEnabled = downloadsEnabled,
                        )
                    },
                )
                prefs.cacheLocationExternal = effectiveExternal
                result
            } finally {
                if (updateOverview) {
                    val _ = runCatching { cacheOverview.value = caches.overview() }
                }
            }
        }
    }

    fun setCacheBucketEnabled(bucket: CacheBucket, enabled: Boolean) {
        prefs.setCacheBucketEnabled(bucket, enabled)
        trackGridCacheJob(
            scope.launch(Dispatchers.IO) {
                gridCacheMutex.withLock {
                    caches.setBucketEnabled(bucket, enabled)
                    val newRoot = caches.rootDirectory()
                    val newStreamingLimit = caches.bucketLimitBytes(CacheBucket.STREAMING)
                    val newStreamingEnabled = caches.isBucketEnabled(CacheBucket.STREAMING)
                    val needsStreamReset = streamingCache.willResetStreamingCache(
                        newRootDir = newRoot,
                        newStreamingLimitBytes = newStreamingLimit,
                        newStreamingEnabled = newStreamingEnabled,
                    )
                    withStreamingCacheResetLocked(resetStreamingCache = needsStreamReset) {
                        streamingCache.reconfigure(
                            newRootDir = newRoot,
                            newStreamingLimitBytes = newStreamingLimit,
                            newDownloadsLimitBytes = caches.bucketLimitBytes(CacheBucket.DOWNLOADS),
                            newStreamingEnabled = newStreamingEnabled,
                            newDownloadsEnabled = caches.isBucketEnabled(CacheBucket.DOWNLOADS),
                        )
                        caches.enforceGlobalBudget()
                        cacheOverview.value = caches.overview()
                    }
                }
            },
        )
    }

    fun clearCacheBucket(bucket: CacheBucket) {
        val targetKey = activeGridCacheKey.value
        val _ = cacheOperationCoordinator.launchGuarded(
            runningLabel =
            cacheOperationMessage(
                R.string.settings_cache_operation_clear_running,
                cacheBucketLabel(bucket),
            ),
            failureFallback =
            cacheOperationMessage(
                R.string.settings_cache_operation_clear_failed,
                cacheBucketLabel(bucket),
            ),
        ) {
            gridCacheMutex.withLock {
                if (targetKey != caches.activeGridKey()) {
                    return@withLock cacheOperationMessage(
                        R.string.settings_cache_operation_clear_skipped,
                        cacheBucketLabel(bucket),
                    )
                }
                val needsStreamReset = bucket == CacheBucket.STREAMING
                withStreamingCacheResetLocked(resetStreamingCache = needsStreamReset) {
                    try {
                        backgroundCache.resetPendingWrites()
                        when (bucket) {
                            CacheBucket.SOUNDS -> {
                                inventorySoundPreview.stop()
                                sounds.clear()
                            }

                            CacheBucket.TEXTURES -> {
                                textures.clear()
                                sharedRenderPool.clear()
                                activeRenderEngineRegistry.dispatchInvalidateGpuCaches(
                                    flushTextures = true,
                                    flushGeometry = false,
                                    flushMedia = true,
                                )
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
                                activeRenderEngineRegistry.dispatchInvalidateGpuCaches(flushTextures = true, flushGeometry = false)
                            }

                            CacheBucket.DOWNLOADS -> {
                                streamingCache.clearMemoryCache()
                                _mapTileCacheTrimSignal.value += 1L
                            }

                            CacheBucket.STREAMING -> Unit
                        }
                        caches.clearBucket(bucket)
                        cacheOperationMessage(
                            R.string.settings_cache_operation_clear_success,
                            cacheBucketLabel(bucket),
                        )
                    } finally {
                        val _ = runCatching { cacheOverview.value = caches.overview() }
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
            runningLabel = cacheOperationMessage(R.string.settings_cache_operation_clear_running, gridLabel),
            failureFallback = cacheOperationMessage(R.string.settings_cache_operation_clear_failed, gridLabel),
        ) {
            gridCacheMutex.withLock {
                clearGridCacheLocked(targetKey)
            }
            cacheOperationMessage(R.string.settings_cache_operation_clear_success, gridLabel)
        }
    }

    private suspend fun clearActiveGridCachesLocked() {
        val activeKey = caches.activeGridKey()
        cancelPendingAppSearchSyncsForGrid(activeKey)
        withStreamingCacheResetLocked(resetStreamingCache = true) {
            try {
                withContext(Dispatchers.Main) {
                    webViewStorage.clearGridStorage(activeKey)
                }
                backgroundCache.resetPendingWrites()
                clearInMemoryAssetCaches(clearStagedSoundFiles = true)
                chatTranslationController.resetSessionState()
                chatIntelligenceController.resetSessionState()
                caches.clearAll()
                val _ = outfitLookbookStore.clearGrid(activeKey)
                val _ = snapshotJournalStore.clearGrid(activeKey)
                prefs.clearGridSessionCaches(activeKey)
                val _ = appSearchIndexManager.clearGrid(activeKey)
                recentTeleportLocations.value = prefs.loadRecentTeleportLocations(prefs.gridKey)
                lastSyncedMaturityRating.value = prefs.loadLastSyncedMaturityRating(activeKey)
                cachedFavoritesRevision.value += 1L
                refreshOutfitLookbookState(syncAppSearch = false)
            } finally {
                val _ = runCatching { val _ = webViewStorage.refreshStorageSnapshot() }
                val _ = runCatching { cacheOverview.value = caches.overview() }
            }
        }
    }

    /** Clear cached data and ephemeral session caches across ALL grids (active + inactive grids + any legacy un-namespaced caches). */
    fun clearAllGridCaches() {
        val _ = cacheOperationCoordinator.launchGuarded(
            runningLabel = cacheOperationMessage(R.string.settings_cache_operation_clear_all_running),
            failureFallback = cacheOperationMessage(R.string.settings_cache_operation_clear_all_failed),
        ) {
            gridCacheMutex.withLock {
                cancelAllPendingAppSearchSyncsAndJoin()
                withStreamingCacheResetLocked(resetStreamingCache = true) {
                    try {
                        withContext(Dispatchers.Main) {
                            webViewStorage.clearAllGridsStorage()
                        }
                        backgroundCache.resetPendingWrites()
                        clearInMemoryAssetCaches(clearStagedSoundFiles = true)
                        chatTranslationController.resetSessionState()
                        chatIntelligenceController.resetSessionState()
                        caches.clearAllGrids()
                        val _ = outfitLookbookStore.clearAllGrids()
                        val _ = snapshotJournalStore.clearAllGrids()
                        prefs.clearAllGridSessionCaches()
                        val _ = appSearchIndexManager.clearAll()
                        val _ = chatTranslationController.clearNonTargetLanguagePacks()
                        recentTeleportLocations.value = emptyList()
                        lastSyncedMaturityRating.value = ""
                        cachedFavoritesRevision.value += 1L
                        refreshOutfitLookbookState(syncAppSearch = false)
                        cacheOperationMessage(R.string.settings_cache_operation_clear_all_success)
                    } finally {
                        val _ = runCatching { val _ = webViewStorage.refreshStorageSnapshot() }
                        val _ = runCatching { cacheOverview.value = caches.overview() }
                    }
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
        val clearingLabel = cacheOperationMessage(R.string.settings_cache_operation_clear_running, gridLabel)
        if (!cacheOperationCoordinator.tryBegin(clearingLabel)) return
        val job = scope.launch(Dispatchers.IO) {
            cacheOperationCoordinator.runAcquired(
                failureFallback = cacheOperationMessage(R.string.settings_cache_operation_clear_failed, gridLabel),
            ) {
                gridCacheMutex.withLock {
                    clearGridCacheLocked(targetKey)
                }
                cacheOperationMessage(R.string.settings_cache_operation_clear_success, gridLabel)
            }
        }
        cacheOperationCoordinator.bindCompletion(job)
    }

    private suspend fun clearGridCacheLocked(targetKey: String) {
        if (targetKey == caches.activeGridKey()) {
            clearActiveGridCachesLocked()
            return
        }
        cancelPendingAppSearchSyncsForGrid(targetKey)
        try {
            withContext(Dispatchers.Main) {
                webViewStorage.clearGridStorage(targetKey)
            }
            caches.clearGrid(targetKey)
            val _ = outfitLookbookStore.clearGrid(targetKey)
            val _ = snapshotJournalStore.clearGrid(targetKey)
            prefs.clearGridSessionCaches(targetKey)
            val _ = appSearchIndexManager.clearGrid(targetKey)
            refreshOutfitLookbookState(syncAppSearch = false)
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
            runningLabel = cacheOperationMessage(R.string.settings_cache_operation_purge_running),
            failureFallback = cacheOperationMessage(R.string.settings_cache_operation_purge_failed),
        ) {
            gridCacheMutex.withLock {
                try {
                    val summary = backgroundCache.runMaintenanceNowLocked(forceSweep = true)
                    if (summary.filesRemoved > 0) {
                        cacheOperationQuantityMessage(
                            R.plurals.settings_cache_operation_purged,
                            summary.filesRemoved,
                            summary.filesRemoved,
                            AssetCacheManager.formatBytes(summary.bytesFreed),
                        )
                    } else {
                        cacheOperationMessage(R.string.settings_cache_operation_maintenance_complete)
                    }
                } finally {
                    val _ = runCatching { cacheOverview.value = caches.overview() }
                }
            }
        }
    }

    internal fun configureAutoReconnectContextForTesting(grid: Grid, name: String, secret: String) {
        retainedGrid = grid
        retainedName = name
        retainedSecret = secret
        userWantsConnected = true
        prefs.autoReconnect = true
        autoReconnect.value = true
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
        clearForegroundServiceTimeoutState()
        connectivityObserver?.stop()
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
        connectivityObserver?.start()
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
                    val previousLoginJob = loginJob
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
                    val attemptLoginJob = loginJob?.takeIf { it !== previousLoginJob }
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
                            session.clearVoiceContinuity()
                            chatTranslationController.resetSessionState()
                            chatIntelligenceController.resetSessionState()
                            parcelAudio.resetMeteredAudioOverride()
                            parcelAudio.clearReconnectMediaContinuity()
                            clearUntilRelogGroupSnoozes()
                        },
                        onPermanentFailure = {
                            val drainedIds = outboundChatQueue.drainAll().map { it.clientId }
                            stopViewerService()
                            backgroundNotifications.failTrackedDirectRepliesAfter(drainedIds) {
                                clearSessionNotifications()
                            }
                            session.clearReconnectSnapshot()
                            session.clearVoiceContinuity()
                            chatTranslationController.resetSessionState()
                            chatIntelligenceController.resetSessionState()
                            parcelAudio.resetMeteredAudioOverride()
                            parcelAudio.clearReconnectMediaContinuity()
                            clearUntilRelogGroupSnoozes()
                        },
                        onTimeoutCleanup = {
                            val _ = cleanupCancelledReconnectAttempt(
                                attemptLoginJob = attemptLoginJob,
                                currentLoginJob = { loginJob },
                                clearLoginJobIfSame = { target ->
                                    if (loginJob === target) {
                                        loginJob = null
                                    }
                                },
                                connectionState = { session.state.value },
                                cancelSessionConnection = {
                                    session.cancelConnection(preserveReconnectState = true)
                                },
                                resetLoginUi = {
                                    loginUi.value = LoginUi.Idle
                                },
                            )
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
                session.clearVoiceContinuity()
                chatTranslationController.resetSessionState()
                chatIntelligenceController.resetSessionState()
                parcelAudio.resetMeteredAudioOverride()
                parcelAudio.clearReconnectMediaContinuity()
                clearUntilRelogGroupSnoozes()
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
            chatSentHistory.clearAll()
            dismissedImThreads.clearAll()
            chatNavigationState.clearAll()
            pendingInboundTextShare.value = null
        }
        quickRoutineRunner.stop("Session ended")
        shutdownLocalHandoffSourceServer()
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
        pendingChatDropPayload.value = null
        inventoryShareFeedback.value = null
        pendingInventoryReveal.value = null
        pendingBuildStudioEdit.value = null
        abuseReportTarget.value = null
        groupTarget.value = null
        conferenceTarget.value = null
        groupNoticeTarget.value = null
        peopleHubTab.value = null
        pendingTeleportPrompt.value = null
        pendingCrossGridReminderTeleport.value = null
        pendingMapDestination.value = null
        pendingChatCommandPrompt.value = null
        pendingRoutineTrigger.value = null
        pendingEepEditorSettingsItem.value = null
        pendingOpenEepEditor.value = false
        pendingOpenLinkManager.value = null
        lastCapturedSnapshot.value = null
        groupInspectorJob?.cancel()
        groupInspectorState.value = null
        parcelInspectorJob?.cancel()
        parcelInspectorState.value = null
        notificationDrawerOpen.value = false
        placesDrawerOpen.value = false
        clearAccountScopedState()
        parcelAudio.resetMeteredAudioOverride()
        parcelAudio.clearReconnectMediaContinuity()
        clearUntilRelogGroupSnoozes()
        pendingMapRegionQuery.value = null
        clearSessionNotifications()
        privacyShieldController.resetTransientNotices()
        chatTranslationController.resetSessionState()
        chatIntelligenceController.resetSessionState()
        voiceLiveCaptions.resetForDisconnect()
        silencedIncomingCallId.value = null
        incomingCallRingtone.stop()
        VoiceCallNotifications.dismissIncomingCall(app)
        subViews.reset()
        buildTransformClipboard.value = BuildTransformClipboard()
        inventoryClipboard.value = emptyList()
        appearanceDraft.reset(selfId = null, appearance = null)
        clearAllLocalTextures()
    }

    private fun clearSessionNotifications() {
        notificationPresentation.reset()
        backgroundNotifications.cancelAllBackgroundNotifications()
    }

    fun logout() {
        val signedOutScope = activeAccountKey()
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
        parcelAudio.clearReconnectMediaContinuity()
        clearSessionTransientState(userInitiated = true)
        scheduleAppSearchClearAccount(signedOutScope)
        logoutJob = scope.launch {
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
            val resolvedCacheKey = GridCacheKey.fromGrid(resolveActiveGrid())
            if (resolvedCacheKey != caches.activeGridKey() || resolvedCacheKey != prefs.activeGridCacheKey) {
                activateGrid()
            }
        }
    }

    /**
     * Triggers graceful [logout] for an authenticated local-network handoff release request and
     * suspends until [ViewerSession.logout] finishes (awaiting `Incoming.LogoutReply`) or
     * [timeoutMs] elapses.
     */
    suspend fun logoutForHandoff(timeoutMs: Long = 4_500L): Boolean {
        if (session.state.value == ConnectionState.DISCONNECTED) return true
        bugReporter.recordBreadcrumb("handoff", "Graceful logout requested by local handoff peer")
        val existingJob = logoutJob
        val job = when {
            existingJob?.isActive == true -> existingJob

            session.state.value == ConnectionState.LOGGING_OUT -> null

            else -> {
                logout()
                logoutJob
            }
        }
        val completed = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            if (job != null) {
                job.join()
            } else {
                val _ = session.state.first { it == ConnectionState.DISCONNECTED }
            }
            true
        } ?: false
        return completed && session.state.value == ConnectionState.DISCONNECTED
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
        if (rlvaEnabled.value && !session.rlva.canShare(recipientId)) {
            reportInventoryShareFeedback(
                recipientId = recipientId,
                message = app.getString(R.string.core_notice_rlva_share_restricted),
                isError = true,
            )
            return
        }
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

    /**
     * Clear persisted recent teleport locations for the active grid and return the captured
     * `(gridKey, snapshot)` pair so callers can restore them via [restoreRecentTeleportLocations].
     */
    fun clearRecentTeleportLocationsWithSnapshot(): Pair<String, List<TeleportHistoryEntry>> {
        val activeGrid = prefs.gridKey
        val snapshot = recentTeleportLocations.value.ifEmpty {
            prefs.loadRecentTeleportLocations(activeGrid)
        }
        prefs.clearRecentTeleportLocations(activeGrid)
        recentTeleportLocations.value = emptyList()
        return activeGrid to snapshot
    }

    /**
     * Restore a previously cleared teleport history [snapshot] for [gridKey], merging with any
     * newer teleports recorded in the meantime via [TeleportHistoryFilter.mergeRecent].
     * Updates [recentTeleportLocations] only when [gridKey] is still the active grid.
     */
    fun restoreRecentTeleportLocations(
        gridKey: String,
        snapshot: List<TeleportHistoryEntry>,
    ) {
        if (snapshot.isEmpty()) return
        val currentForGrid = if (prefs.gridKey == gridKey) {
            TeleportHistoryFilter.mergeRecent(
                incoming = recentTeleportLocations.value,
                existing = prefs.loadRecentTeleportLocations(gridKey),
            )
        } else {
            prefs.loadRecentTeleportLocations(gridKey)
        }
        val merged = TeleportHistoryFilter.mergeRecent(
            incoming = currentForGrid,
            existing = snapshot,
        )
        prefs.saveRecentTeleportLocations(gridKey, merged)
        if (prefs.gridKey == gridKey) {
            recentTeleportLocations.value = merged
        }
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
                if (resolvedGridKey != null) {
                    selectActiveGrid(resolvedGridKey)
                } else {
                    syncActiveGridSelection()
                }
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

            override fun onLocalRegionPairing(payload: app.linkpoint.core.tools.PairingPayload.LocalRegion) {
                pendingLocalRegionPairing.value = payload
            }

            override fun onRunRoutineTrigger(
                payload: app.linkpoint.core.tools.PairingPayload.RoutineTrigger,
                sourceLabel: String?,
            ) {
                val cleanId = payload.routineId.trim()
                val matched = allRoutinesState.value.firstOrNull { it.id.equals(cleanId, ignoreCase = true) }
                val resolvedSource = sourceLabel?.takeIf { it.isNotBlank() } ?: "URI"
                pendingRoutineTrigger.value = PendingRoutineTrigger(
                    routineId = cleanId,
                    sourceLabel = resolvedSource,
                    routineName = matched?.name,
                    routineSummary = matched?.summary,
                    stepSummaries = matched?.steps?.map { it.label }.orEmpty(),
                )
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

    /**
     * Handles an incoming `ACTION_NDEF_DISCOVERED` NFC intent containing a `PairingPayloadCodec`
     * URI record (`linkpoint://pair/...` or SLURL) via [ViewerUriRouter].
     */
    fun handleNdefIntent(intent: Intent): Boolean = uriRouter.routeNdefIntent(intent, sourceLabel = null)

    fun dismissLocalRegionPairing() {
        pendingLocalRegionPairing.value = null
    }

    /**
     * Routes a teleport SLURL originating from a scheduled event reminder. If [reminderGridScope]
     * is non-blank and does not match the active grid scope, queues an explicit cross-grid
     * confirmation prompt instead of routing onto the wrong grid.
     */
    fun handleReminderSlurl(rawUri: String, reminderGridScope: String): Boolean {
        val trimmedUri = rawUri.trim()
        if (trimmedUri.isEmpty()) return false
        val normalizedReminderScope = reminderGridScope.trim().takeIf { it.isNotEmpty() }?.let(prefs::resolveGridScope).orEmpty()
        val currentScope = prefs.resolveGridScope(activeGridCacheKey.value)
        if (normalizedReminderScope.isNotEmpty() && !normalizedReminderScope.equals(currentScope, ignoreCase = true)) {
            pendingCrossGridReminderTeleport.value = CrossGridReminderTeleportPrompt(
                slurl = trimmedUri,
                reminderGridScope = normalizedReminderScope,
                activeGridScope = currentScope,
            )
            return true
        }
        return handleExternalSlurl(trimmedUri)
    }

    fun confirmCrossGridReminderTeleport() {
        val prompt = pendingCrossGridReminderTeleport.value ?: return
        pendingCrossGridReminderTeleport.value = null
        val _ = handleExternalSlurl(prompt.slurl)
    }

    fun dismissCrossGridReminderTeleport() {
        pendingCrossGridReminderTeleport.value = null
    }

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
     * Route an active session Local Texture into Upload Studio (`AssetUploadScreen`) pre-filled
     * for two-step L$ fee quoting and confirmed grid upload.
     */
    fun promoteLocalTextureToUpload(localTextureId: UUID): Boolean {
        val entry = session.localTextures.get(localTextureId) ?: return false
        cleanupStagedPendingUpload(pendingInboundUpload.value)
        pendingInboundUpload.value = PendingInboundUpload.LocalTexturePromotion(
            localTextureId = entry.id,
            displayName = entry.displayName,
        )
        requestAppNavigation(tab = "MORE", moreScreen = "ASSET_UPLOAD")
        return true
    }

    /**
     * Complete promotion of [localTextureId] after Upload Studio receives a confirmed [serverAssetId],
     * replacing all bound prim face overrides with [serverAssetId] and evicting the synthetic GPU texture.
     */
    fun completeLocalTexturePromotion(
        localTextureId: UUID,
        serverAssetId: UUID,
    ): Int {
        val updatedCount = session.promoteLocalTextureToServerAsset(localTextureId, serverAssetId)
        evictLocalTextureIds(listOf(localTextureId))
        return updatedCount
    }

    /** Remove a session Local Texture, restore affected prim faces locally, and evict its GPU allocation. */
    fun removeLocalTexture(localTextureId: UUID) {
        session.removeLocalTexture(localTextureId)
        evictLocalTextureIds(listOf(localTextureId))
    }

    /** Evict specific synthetic Local Texture UUIDs from both the shared pool and active GPU renderer. */
    fun evictLocalTextureIds(ids: Collection<UUID>) {
        if (ids.isEmpty()) return
        for (id in ids) {
            val _ = sharedRenderPool.removeTexture(id)
        }
        val _ = activeRenderEngineRegistry.dispatchEvictTextures(ids)
    }

    /** Clear all session-scoped Local Textures and evict their GPU allocations cleanly. */
    fun clearAllLocalTextures() {
        val cleared = session.clearLocalTextures()
        for (id in cleared) {
            val _ = sharedRenderPool.removeTexture(id)
        }
        val _ = activeRenderEngineRegistry.dispatchEvictLocalTextures()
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

            is LauncherShortcutAction.TeleportLocation -> {
                bugReporter.recordBreadcrumb("shortcut", "Launcher shortcut: Teleport Location (${action.landmarkName})")
                if (session.state.value == ConnectionState.CONNECTED) {
                    scope.launch {
                        session.teleport(
                            regionName = action.regionName,
                            x = action.x.toFloat(),
                            y = action.y.toFloat(),
                            z = action.z.toFloat(),
                        )
                    }
                    requestAppNavigation(tab = "WORLD")
                } else {
                    runCatching {
                        CachedFavoriteLandmark(
                            name = action.landmarkName,
                            regionName = action.regionName,
                            x = action.x,
                            y = action.y,
                            z = action.z,
                        ).toStartLocationUri()
                    }.getOrNull()?.let { uri ->
                        prefs.startLocation = uri
                    }
                    pendingShortcutAction.value =
                        PendingShortcutAction.TeleportLocation(
                            regionName = action.regionName,
                            x = action.x,
                            y = action.y,
                            z = action.z,
                            landmarkName = action.landmarkName,
                        )
                }
            }

            is LauncherShortcutAction.EquipOutfit -> {
                bugReporter.recordBreadcrumb("shortcut", "Launcher shortcut: Equip Outfit (${action.outfitName})")
                if (session.state.value == ConnectionState.CONNECTED) {
                    scope.launch {
                        val _ = session.wearOutfitFolderResult(action.folderId, replace = true)
                    }
                    requestAppNavigation(tab = "WORLD")
                } else {
                    pendingShortcutAction.value =
                        PendingShortcutAction.EquipOutfit(
                            folderId = action.folderId,
                            outfitName = action.outfitName,
                        )
                }
            }

            is LauncherShortcutAction.OpenFriendIm -> {
                bugReporter.recordBreadcrumb("shortcut", "Launcher shortcut: Open Friend IM (${action.friendName})")
                if (session.state.value == ConnectionState.CONNECTED) {
                    val label = action.friendName.ifBlank { session.knownName(action.agentId) ?: "Resident" }
                    imTarget.value = action.agentId to label
                    requestAppNavigation(tab = "CHAT")
                } else {
                    pendingShortcutAction.value =
                        PendingShortcutAction.OpenFriendIm(
                            agentId = action.agentId,
                            friendName = action.friendName,
                        )
                }
            }

            is LauncherShortcutAction.OpenFriendProfile -> {
                bugReporter.recordBreadcrumb("shortcut", "Launcher shortcut: Open Friend Profile (${action.friendName})")
                if (session.state.value == ConnectionState.CONNECTED) {
                    openProfile(action.agentId, action.friendName)
                    requestAppNavigation(tab = "PEOPLE")
                } else {
                    pendingShortcutAction.value =
                        PendingShortcutAction.OpenFriendProfile(
                            agentId = action.agentId,
                            friendName = action.friendName,
                        )
                }
            }

            is LauncherShortcutAction.RunRoutine -> {
                bugReporter.recordBreadcrumb("shortcut", "Launcher shortcut: Run Routine (${action.routineId})")
                val _ = runRoutineFromTrigger(action.routineId, triggerSource = "Launcher Shortcut")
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

            is PendingShortcutAction.TeleportLocation -> {
                scope.launch {
                    session.teleport(
                        regionName = shortcut.regionName,
                        x = shortcut.x.toFloat(),
                        y = shortcut.y.toFloat(),
                        z = shortcut.z.toFloat(),
                    )
                }
                requestAppNavigation(tab = "WORLD")
            }

            is PendingShortcutAction.EquipOutfit -> {
                scope.launch {
                    val _ = session.wearOutfitFolderResult(shortcut.folderId, replace = true)
                }
                requestAppNavigation(tab = "WORLD")
            }

            is PendingShortcutAction.OpenFriendIm -> {
                val label = shortcut.friendName.ifBlank { session.knownName(shortcut.agentId) ?: "Resident" }
                imTarget.value = shortcut.agentId to label
                requestAppNavigation(tab = "CHAT")
            }

            is PendingShortcutAction.OpenFriendProfile -> {
                openProfile(shortcut.agentId, shortcut.friendName)
                requestAppNavigation(tab = "PEOPLE")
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

    internal fun activeChatSessionAccountId(): UUID? = session.selfId ?: session.retainedReconnectAgentId.takeIf { canQueueOutboundChat() }

    internal fun activeDirectReplySessionScope(): ChatSessionScope? {
        val state = session.state.value
        val sessionLiveOrReconnecting = state == ConnectionState.CONNECTED || canQueueOutboundChat()
        if (!sessionLiveOrReconnecting) return null
        return ChatSessionScope.ofOrNull(
            gridKey = activeChatSessionGridKey(),
            accountId = activeChatSessionAccountId(),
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
        val accountId = activeChatSessionAccountId() ?: return null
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
        val accountId = activeChatSessionAccountId() ?: return null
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

    /** Enqueues an ad-hoc conference chat message into [outboundChatQueue] while reconnecting. */
    fun enqueueConferenceChat(
        sessionId: UUID,
        text: String,
        conferenceTitle: String? = null,
    ): QueuedChatMessage? {
        val gridKey = activeChatSessionGridKey() ?: return null
        val accountId = activeChatSessionAccountId() ?: return null
        return outboundChatQueue.enqueue(
            target = OutboundChatTarget.ConferenceChat(
                sessionId = sessionId,
                conferenceTitle = conferenceTitle?.takeIf { it.isNotBlank() },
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
        val accountId = activeChatSessionAccountId() ?: return null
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
        // Callers trigger from flow collectors, whose emissions can be stale by
        // the time they run (a disconnect/reconnect raced ahead of them). A
        // flush that is no longer on a connected session must defer, never
        // discard: teardown has already cleared the session identity the
        // queue scope check needs, and the next CONNECTED flush re-triggers.
        if (session.state.value != ConnectionState.CONNECTED) {
            return OutboundChatFlushReport(
                deferredCount = outboundChatQueue.pendingMessages.value.count {
                    it.status == QueuedChatStatus.PENDING
                },
            )
        }
        val currentRegionName = session.region.value?.name?.takeIf { it.isNotBlank() }
        val currentGridKey = activeChatSessionGridKey()
        val currentAccountId = session.selfId
        val report = outboundChatQueue.flush(
            currentRegionName = currentRegionName,
            currentGridKey = currentGridKey,
            currentAccountId = currentAccountId,
            isStillConnected = { session.state.value == ConnectionState.CONNECTED },
            isItemReady = { queued ->
                when (val target = queued.target) {
                    is OutboundChatTarget.GroupChat -> {
                        if (!session.capabilitiesSettled.value) {
                            false
                        } else if (session.isGroupSessionReady(target.groupId)) {
                            true
                        } else {
                            try {
                                session.startGroupSession(target.groupId)
                                session.isGroupSessionReady(target.groupId)
                            } catch (_: IllegalStateException) {
                                false
                            }
                        }
                    }

                    is OutboundChatTarget.LocalChat -> target.regionName.isNullOrBlank() || currentRegionName != null

                    is OutboundChatTarget.PrivateIm,
                    is OutboundChatTarget.ConferenceChat,
                    -> true
                }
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

                is OutboundChatTarget.ConferenceChat -> {
                    if (target.sessionId !in session.conferenceSessions.value) {
                        throw NoSuchElementException("Conference session ${target.sessionId} is no longer active")
                    }
                    session.sendConferenceChat(
                        conferenceSessionId = target.sessionId,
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

    fun dismissPendingRoutineTrigger() {
        pendingRoutineTrigger.value = null
    }

    fun confirmPendingRoutineTrigger() {
        val pending = pendingRoutineTrigger.value ?: return
        pendingRoutineTrigger.value = null
        val _ = runRoutineFromTrigger(
            routineId = pending.routineId,
            triggerSource = pending.sourceLabel,
            userInitiated = true,
        )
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
        prefs.soundRadarMode = n.soundRadarMode
        prefs.spokenReadoutEnabled = n.spokenReadoutEnabled
        prefs.spokenReadoutVolume = n.spokenReadoutVolume
        prefs.spokenReadoutRate = n.spokenReadoutRate
        prefs.spokenReadoutHeadsetOnly = n.spokenReadoutHeadsetOnly
        prefs.spokenReadoutLocalChat = n.spokenReadoutLocalChat
        prefs.spokenReadoutPrivateIm = n.spokenReadoutPrivateIm
        prefs.spokenReadoutGroupChat = n.spokenReadoutGroupChat
        prefs.spokenReadoutRadarAlerts = n.spokenReadoutRadarAlerts
        prefs.spokenReadoutScriptDialogs = n.spokenReadoutScriptDialogs
        audioSettings.value = n
        spokenReadout.onSettingsChanged(n)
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

    fun refreshParcelAudioLocale(refreshContext: Context = app) {
        parcelAudio.refreshLocale(refreshContext)
        parcelAudioLocaleRefresh.value += 1
    }

    fun refreshVoiceLiveCaptionsLocale(refreshContext: Context = app) {
        voiceLiveCaptions.refreshLocale(refreshContext)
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

    fun setShowPropertyLines(enabled: Boolean) {
        prefs.showPropertyLines = enabled
        showPropertyLines.value = enabled
        renderDebugFilter.value = renderDebugFilter.value.copy(showPropertyLines = enabled)
    }

    fun setShowLandOwners(enabled: Boolean) {
        prefs.showLandOwners = enabled
        showLandOwners.value = enabled
        renderDebugFilter.value = renderDebugFilter.value.copy(showLandOwners = enabled)
    }

    fun setBanLineMode(mode: BanLineMode) {
        prefs.banLineMode = mode
        banLineMode.value = mode
        renderDebugFilter.value = renderDebugFilter.value.copy(banLineMode = mode)
    }

    fun setPrivacyShieldManualEnabled(enabled: Boolean) {
        privacyShieldController.setManualEnabled(enabled)
    }

    fun togglePrivacyShieldManual(): Boolean = privacyShieldController.toggleManualEnabled()

    fun onScreenRecordingStateChanged(
        sourceToken: Any,
        recordingVisible: Boolean,
    ) {
        privacyShieldController.onScreenRecordingStateChanged(sourceToken, recordingVisible)
    }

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

    fun setPbrMaterialsEnabled(enabled: Boolean) {
        prefs.pbrMaterialsEnabled = enabled
        pbrMaterialsEnabled.value = enabled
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
            deviceTier = deviceTier,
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
            textureMemoryTier.maxAllowedDimension,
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
            griefGuard.markSessionExempt(id)
            prefs.saveAssetBlacklist(
                activeAccountKey(),
                assetBlacklistStore.state.value.permanentEntries,
                legacyActiveAccountKey(),
            )
        }
        return removed
    }

    /** Clear all temporary session-only derenders immediately. */
    fun clearTemporaryDerenders(): Boolean {
        val cleared = assetBlacklistStore.clearTemporary()
        griefGuard.onSessionOrRegionReset()
        return cleared
    }

    /** Toggle the strictly in-memory Grief Panic Shield without mutating saved user preferences. */
    fun setGriefPanicShieldActive(active: Boolean) {
        griefPanicShieldController.setActive(active)
    }

    /** Toggle the one-tap Grief Panic Shield and return the new active state. */
    fun toggleGriefPanicShield(): Boolean = griefPanicShieldController.toggle()

    /**
     * Restore a GriefGuard-quarantined UUID immediately and exempt it for the remainder of this
     * session so legitimate emitters or sound systems are not re-quarantined.
     */
    fun restoreGriefGuardIncident(targetId: UUID): Boolean = griefGuard.restoreIncident(targetId) { removeFromAssetBlacklist(it) }

    /** Promote a staged GriefGuard temporary quarantine incident to the permanent Asset Blacklist. */
    fun promoteGriefGuardIncidentPermanent(incident: GriefGuardIncident): Boolean {
        val label = incident.objectName?.takeIf { it.isNotBlank() }
            ?: incident.offenderName?.takeIf { it.isNotBlank() }
            ?: incident.targetId.toString().take(8)
        val added = derenderPermanent(
            id = incident.targetId,
            name = label,
            type = incident.targetType,
        )
        if (added) {
            griefGuard.markPromotedPermanent(incident.targetId)
        }
        return added
    }

    /**
     * Launch `ReportAbuseDialog` pre-populated with offender, object, and region coordinate
     * metadata from a staged [GriefGuardIncident]. Never submits automatically.
     */
    fun openAbuseReportForIncident(incident: GriefGuardIncident) {
        openAbuseReport(
            AbuseReportTarget(
                abuserId = incident.offenderId,
                abuserName = incident.offenderName,
                objectId = incident.objectId,
                objectName = incident.objectName,
                position = incident.position,
                regionName = incident.regionName.takeIf { it.isNotBlank() && it != "—" },
                regionId = incident.regionId,
            ),
        )
    }

    /** Dismiss the active HUD quarantine toast/banner without restoring the quarantined source. */
    fun dismissGriefGuardBanner() {
        griefGuard.dismissLatestBanner()
    }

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
            val wasAutoReconnectActive = autoReconnectController.isActive
            if (wasAutoReconnectActive && session.state.value != ConnectionState.CONNECTED) {
                userWantsConnected = false
                autoReconnectController.cancel()
                loginJob?.cancel()
                loginJob = null
                loginUi.value = LoginUi.Idle
                refreshActiveGrid()
                val drainedIds = outboundChatQueue.drainAll().map { it.clientId }
                session.clearReconnectSnapshot()
                session.clearVoiceContinuity()
                chatTranslationController.resetSessionState()
                chatIntelligenceController.resetSessionState()
                voiceLiveCaptions.resetForDisconnect()
                parcelAudio.resetMeteredAudioOverride()
                parcelAudio.clearReconnectMediaContinuity()
                clearUntilRelogGroupSnoozes()
                if (session.state.value != ConnectionState.DISCONNECTED) {
                    scope.launch {
                        session.cancelConnection()
                        stopViewerService()
                    }
                } else {
                    stopViewerService()
                }
                backgroundNotifications.failTrackedDirectRepliesAfter(drainedIds) {
                    clearSessionNotifications()
                }
            } else {
                autoReconnectController.cancel()
                if (session.state.value == ConnectionState.DISCONNECTED) {
                    session.clearVoiceContinuity()
                    chatTranslationController.resetSessionState()
                    chatIntelligenceController.resetSessionState()
                    stopSessionForegroundService()
                }
            }
        }
    }

    fun setKeepWifiOn(on: Boolean) {
        prefs.keepWifiOn = on
        keepWifiOn.value = on
        syncPowerWifiLock(keepWifi = on)
    }

    fun setAndroidHandoffEnabled(on: Boolean) {
        prefs.androidHandoffEnabled = on
        androidHandoffEnabled.value = on
        if (!on) {
            shutdownLocalHandoffSourceServer()
        }
    }

    fun setLocalHandoffReleaseEnabled(on: Boolean) {
        prefs.localHandoffReleaseEnabled = on
        localHandoffReleaseEnabled.value = on
        if (!on) {
            shutdownLocalHandoffSourceServer()
        }
    }

    fun shutdownLocalHandoffSourceServer() {
        val toClose = synchronized(handoffServerLock) {
            val current = activeLocalHandoffServer
            activeLocalHandoffServer = null
            current
        }
        toClose?.shutdown()
    }

    /**
     * Builds the non-PII [HandoffPayload] snapshot for Android 17 `onHandoffActivityDataRequested`.
     * When [includeLocalRelease] and [localHandoffReleaseEnabled] are both true and a session is
     * currently connected, starts (or reuses) a short-lived 60-second [LocalHandoffSourceServer]
     * advertising a single-use release nonce over NsdManager.
     */
    fun buildHandoffPayload(includeLocalRelease: Boolean = true): HandoffPayload? {
        if (!androidHandoffEnabled.value) return null
        val regionName = session.region.value?.name?.takeIf { it.isNotBlank() }
            ?: lastKnownRegionName?.takeIf { it.isNotBlank() }
        val pos = session.agentPosition.value
        val x = kotlin.math.round(pos?.x ?: 128f).toInt().coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val y = kotlin.math.round(pos?.y ?: 128f).toInt().coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val z = kotlin.math.round(pos?.z ?: 25f).toInt().coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z)
        val gridKey = activeSessionGridKey.takeIf { it.isNotBlank() }
            ?: retainedGrid?.key
            ?: prefs.gridKey.takeIf { it.isNotBlank() }
        val token = if (includeLocalRelease &&
            localHandoffReleaseEnabled.value &&
            session.state.value == ConnectionState.CONNECTED
        ) {
            ensureLocalHandoffToken()
        } else {
            null
        }
        return HandoffPayload(
            tab = activeAppTab.value,
            moreScreen = activeMoreSubscreen.value,
            gridKey = gridKey,
            regionName = regionName,
            x = x,
            y = y,
            z = z,
            localServiceId = token?.serviceId,
            localNonce = token?.nonce,
        )
    }

    private fun ensureLocalHandoffToken() = synchronized(handoffServerLock) {
        val existing = activeLocalHandoffServer?.activeToken(minRemainingMs = 15_000L)
        if (existing != null) {
            existing
        } else {
            activeLocalHandoffServer?.shutdown()
            val server = LocalHandoffSourceServer(
                advertiser = AndroidNsdHandoffAdvertiser(app),
                onReleaseRequested = { logoutForHandoff() },
            )
            activeLocalHandoffServer = server
            runCatching { server.start() }.getOrElse {
                server.shutdown()
                if (activeLocalHandoffServer === server) {
                    activeLocalHandoffServer = null
                }
                null
            }
        }
    }

    /**
     * Restores navigation state and preloads login destination / local release token received from
     * an Android 17 Handoff launch intent.
     */
    fun handleIncomingHandoff(payload: HandoffPayload) {
        bugReporter.recordBreadcrumb(
            "handoff",
            "Received handoff intent (tab=${payload.tab}, hasRegion=${payload.regionName != null}, hasLocalToken=${payload.hasLocalReleaseToken})",
        )
        requestAppNavigation(
            tab = payload.tab,
            moreScreen = payload.moreScreen,
            clearMoreScreen = payload.moreScreen == null,
        )
        val destination = payload.toSlurlDestination()
        val connected = session.state.value != ConnectionState.DISCONNECTED
        if (!connected) {
            val matchedGrid = payload.gridKey?.takeIf { it.isNotBlank() }?.let { key ->
                val known = Grid.ALL.any { it.key == key } || customGrids.value.any { it.key == key }
                if (known) key else null
            }
            if (matchedGrid != null) {
                retainedGrid = null
                selectActiveGrid(matchedGrid)
            }
            if (destination != null) {
                prefs.startLocation = destination.toStartLocationUri()
                pendingLoginDestination.value = destination
            }
            _pendingHandoffSession.value = PendingHandoffSession(
                tab = payload.tab,
                moreScreen = payload.moreScreen,
                gridKey = matchedGrid ?: payload.gridKey,
                regionName = destination?.region,
                localServiceId = payload.localServiceId,
                localNonce = payload.localNonce,
            )
        } else if (destination != null) {
            val currentRegion = session.region.value?.name
            if (currentRegion == null || !currentRegion.equals(destination.region, ignoreCase = true)) {
                pendingTeleportPrompt.value = destination
            }
        }
    }

    fun clearPendingHandoffSession() {
        _pendingHandoffSession.value = null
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
    fun setNotifyEventReminders(on: Boolean) {
        prefs.notifyEventReminders = on
        notifyEventReminders.value = on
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

    fun setChatAutoReplaceEnabled(on: Boolean) {
        prefs.chatAutoReplaceEnabled = on
        chatAutoReplaceEnabled.value = on
    }

    fun setChatAutoReplaceLists(lists: List<AutoReplaceList>) {
        prefs.saveChatAutoReplaceLists(lists)
        chatAutoReplaceLists.value = lists
    }

    fun addAutoReplaceList(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        val current = chatAutoReplaceLists.value
        if (current.any { it.name.equals(trimmed, ignoreCase = true) }) return false
        setChatAutoReplaceLists(current + AutoReplaceList(name = trimmed, entries = emptyMap()))
        return true
    }

    fun deleteAutoReplaceList(name: String) {
        val updated = chatAutoReplaceLists.value.filterNot { it.name == name }
        setChatAutoReplaceLists(updated)
    }

    fun moveAutoReplaceList(index: Int, delta: Int) {
        val current = chatAutoReplaceLists.value
        val target = index + delta
        if (index !in current.indices || target !in current.indices || index == target) return
        val mutable = current.toMutableList()
        val item = mutable.removeAt(index)
        mutable.add(target, item)
        setChatAutoReplaceLists(mutable)
    }

    fun upsertAutoReplaceEntry(
        listName: String,
        originalKeyword: String?,
        keyword: String,
        replacement: String,
    ) {
        val cleanKeyword = keyword.trim()
        if (cleanKeyword.isEmpty()) return
        val updated = chatAutoReplaceLists.value.map { list ->
            if (list.name != listName) {
                list
            } else {
                val mutable = LinkedHashMap<String, String>(list.entries.size + 1)
                var replacedInPlace = false
                for ((k, v) in list.entries) {
                    if (originalKeyword != null && k == originalKeyword) {
                        mutable[cleanKeyword] = replacement
                        replacedInPlace = true
                    } else if (k != cleanKeyword) {
                        mutable[k] = v
                    }
                }
                if (!replacedInPlace) {
                    mutable[cleanKeyword] = replacement
                }
                list.copy(entries = mutable)
            }
        }
        setChatAutoReplaceLists(updated)
    }

    fun deleteAutoReplaceEntry(listName: String, keyword: String) {
        val updated = chatAutoReplaceLists.value.map { list ->
            if (list.name != listName) {
                list
            } else {
                val mutable = LinkedHashMap(list.entries)
                val _ = mutable.remove(keyword)
                list.copy(entries = mutable)
            }
        }
        setChatAutoReplaceLists(updated)
    }

    fun importAutoReplaceLists(imported: List<AutoReplaceList>) {
        if (imported.isEmpty()) return
        val merged = chatAutoReplaceLists.value.toMutableList()
        for (incoming in imported) {
            val existingIdx = merged.indexOfFirst { it.name.equals(incoming.name, ignoreCase = true) }
            if (existingIdx >= 0) {
                val existing = merged[existingIdx]
                val combinedEntries = LinkedHashMap(existing.entries)
                combinedEntries.putAll(incoming.entries)
                merged[existingIdx] = existing.copy(entries = combinedEntries)
            } else {
                merged.add(incoming)
            }
        }
        setChatAutoReplaceLists(merged)
    }

    internal var toneRotationDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO
    private val toneRotationLock = Any()
    private val toneRotationJobs = HashMap<String, kotlinx.coroutines.Job>()
    private val toneRequestSeq = HashMap<String, Long>()

    internal fun nextToneRequestSeq(channelKey: String): Long = synchronized(toneRotationLock) {
        val next = (toneRequestSeq[channelKey] ?: 0L) + 1L
        val _ = toneRequestSeq.put(channelKey, next)
        next
    }

    internal fun isLatestToneRequest(channelKey: String, seq: Long): Boolean = synchronized(toneRotationLock) {
        toneRequestSeq[channelKey] == seq
    }

    internal fun advanceAllToneRequestSeqs() {
        synchronized(toneRotationLock) {
            for (channel in BackgroundNotificationChannel.entries) {
                val key = channel.channelId
                val _ = toneRequestSeq.put(key, (toneRequestSeq[key] ?: 0L) + 1L)
            }
            for (
            key in listOf(
                Prefs.INCOMING_VOICE_CALL_TONE_CHANNEL_ID,
                Prefs.MISSED_VOICE_CALL_TONE_CHANNEL_ID,
                Prefs.APP_UPDATES_TONE_CHANNEL_ID,
            )
            ) {
                val _ = toneRequestSeq.put(key, (toneRequestSeq[key] ?: 0L) + 1L)
            }
        }
    }

    internal fun <T> withToneRotationLock(block: () -> T): T = synchronized(toneRotationLock, block)

    internal fun enqueueToneRotation(
        channelKey: String,
        block: suspend () -> Unit,
    ) {
        val _ = synchronized(toneRotationLock) {
            val previous = toneRotationJobs[channelKey]
            val job = scope.launch(toneRotationDispatcher) {
                previous?.join()
                block()
            }
            val _ = toneRotationJobs.put(channelKey, job)
            val _ = job.invokeOnCompletion {
                synchronized(toneRotationLock) {
                    if (toneRotationJobs[channelKey] === job) {
                        val _ = toneRotationJobs.remove(channelKey)
                    }
                }
            }
            job
        }
    }

    internal suspend fun awaitPendingToneRotations() {
        while (true) {
            val snapshot = synchronized(toneRotationLock) { toneRotationJobs.values.toList() }
            if (snapshot.isEmpty()) return
            for (job in snapshot) {
                job.join()
            }
        }
    }

    /**
     * Updates UI state immediately for [channel] and asynchronously persists [toneUri], increments
     * its Android notification channel revision counter, creates the new versioned channel
     * preserving OS customizations, and deletes the prior channel ID on [Dispatchers.IO] in strict
     * per-channel order. Returns early without rotating when the normalized tone matches the
     * currently active tone and the OS channel sound has not been overridden.
     */
    fun setNotificationTone(channel: BackgroundNotificationChannel, toneUri: String?) {
        val channelKey = channel.channelId
        val seq = nextToneRequestSeq(channelKey)
        val optimisticUri = normalizeNotificationToneUri(
            toneUri = toneUri,
            systemDefaultUri = android.provider.Settings.System.DEFAULT_NOTIFICATION_URI?.toString(),
        )
        notificationToneUris.update { it + (channel to optimisticUri) }
        enqueueToneRotation(channelKey) {
            val defaultNotificationUri = runCatching {
                android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION)?.toString()
            }.getOrNull()
            val cleanUri = normalizeNotificationToneUri(
                toneUri = toneUri,
                systemDefaultUri = defaultNotificationUri,
            )
            val currentUri = normalizeNotificationToneUri(
                toneUri = prefs.notificationToneUri(channel.channelId),
                systemDefaultUri = defaultNotificationUri,
            )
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
                if (isLatestToneRequest(channelKey, seq)) {
                    notificationToneUris.update { it + (channel to cleanUri) }
                }
                return@enqueueToneRotation
            }
            val nextRevision = previousRevision + 1
            synchronized(toneRotationLock) {
                if (toneRequestSeq[channelKey] == seq) {
                    prefs.setNotificationToneUri(channel.channelId, cleanUri)
                    notificationToneUris.update { it + (channel to cleanUri) }
                }
            }
            prefs.setNotificationChannelRevision(channel.channelId, nextRevision)
            notificationChannelRevisions.update { it + (channel to nextRevision) }
            backgroundNotifications.rotateChannelTone(
                channel = channel,
                previousRevision = previousRevision,
                newRevision = nextRevision,
                toneUri = cleanUri,
            )
        }
    }

    /**
     * Updates incoming voice call ringtone UI state immediately and asynchronously persists
     * [toneUri], increments the device-local incoming call channel revision counter, creates the
     * new `voice_incoming_call_v<revision>` channel with `USAGE_NOTIFICATION_RINGTONE`, and
     * deletes the superseded channel ID on [Dispatchers.IO] in strict revision order.
     */
    fun setIncomingVoiceCallRingtone(toneUri: String?) {
        val channelKey = Prefs.INCOMING_VOICE_CALL_TONE_CHANNEL_ID
        val seq = nextToneRequestSeq(channelKey)
        val optimisticUri = normalizeNotificationToneUri(
            toneUri = toneUri,
            systemDefaultUri = android.provider.Settings.System.DEFAULT_RINGTONE_URI?.toString(),
        )
        incomingVoiceCallRingtoneUri.value = optimisticUri
        enqueueToneRotation(channelKey) {
            val defaultRingtoneUri = runCatching {
                android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_RINGTONE)?.toString()
            }.getOrNull()
            val cleanUri = normalizeNotificationToneUri(
                toneUri = toneUri,
                systemDefaultUri = defaultRingtoneUri,
            )
            val currentUri = normalizeNotificationToneUri(
                toneUri = prefs.incomingVoiceCallRingtoneUri,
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
                if (isLatestToneRequest(channelKey, seq)) {
                    incomingVoiceCallRingtoneUri.value = cleanUri
                }
                return@enqueueToneRotation
            }
            val nextRevision = previousRevision + 1
            synchronized(toneRotationLock) {
                if (toneRequestSeq[channelKey] == seq) {
                    prefs.incomingVoiceCallRingtoneUri = cleanUri
                    incomingVoiceCallRingtoneUri.value = cleanUri
                }
            }
            prefs.incomingVoiceCallChannelRevision = nextRevision
            incomingVoiceCallChannelRevision.value = nextRevision
            val _ = VoiceCallNotifications.rotateIncomingCallChannel(
                context = app,
                previousRevision = previousRevision,
                newRevision = nextRevision,
                toneUri = cleanUri,
            )
        }
    }

    /**
     * Updates missed voice call tone UI state immediately and asynchronously persists [toneUri],
     * increments the device-local missed call channel revision counter, creates the new
     * `voice_missed_call_v<revision>` channel with `USAGE_NOTIFICATION`, and deletes the
     * superseded channel ID on [Dispatchers.IO] in strict revision order.
     */
    fun setMissedVoiceCallTone(toneUri: String?) {
        val channelKey = Prefs.MISSED_VOICE_CALL_TONE_CHANNEL_ID
        val seq = nextToneRequestSeq(channelKey)
        val optimisticUri = normalizeNotificationToneUri(
            toneUri = toneUri,
            systemDefaultUri = android.provider.Settings.System.DEFAULT_NOTIFICATION_URI?.toString(),
        )
        missedVoiceCallToneUri.value = optimisticUri
        enqueueToneRotation(channelKey) {
            val defaultNotificationUri = runCatching {
                android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION)?.toString()
            }.getOrNull()
            val cleanUri = normalizeNotificationToneUri(
                toneUri = toneUri,
                systemDefaultUri = defaultNotificationUri,
            )
            val currentUri = normalizeNotificationToneUri(
                toneUri = prefs.missedVoiceCallToneUri,
                systemDefaultUri = defaultNotificationUri,
            )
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
                if (isLatestToneRequest(channelKey, seq)) {
                    missedVoiceCallToneUri.value = cleanUri
                }
                return@enqueueToneRotation
            }
            val nextRevision = previousRevision + 1
            synchronized(toneRotationLock) {
                if (toneRequestSeq[channelKey] == seq) {
                    prefs.missedVoiceCallToneUri = cleanUri
                    missedVoiceCallToneUri.value = cleanUri
                }
            }
            prefs.missedVoiceCallChannelRevision = nextRevision
            missedVoiceCallChannelRevision.value = nextRevision
            val _ = VoiceCallNotifications.rotateMissedCallChannel(
                context = app,
                previousRevision = previousRevision,
                newRevision = nextRevision,
                toneUri = cleanUri,
            )
        }
    }

    /**
     * Updates app updates tone UI state immediately and asynchronously persists [toneUri],
     * increments the device-local app updates channel revision counter, creates the new
     * `app_updates_v<revision>` channel with `USAGE_NOTIFICATION`, and deletes the superseded
     * channel ID on [Dispatchers.IO] in strict revision order.
     */
    fun setAppUpdatesTone(toneUri: String?) {
        val channelKey = Prefs.APP_UPDATES_TONE_CHANNEL_ID
        val seq = nextToneRequestSeq(channelKey)
        val optimisticUri = normalizeNotificationToneUri(
            toneUri = toneUri,
            systemDefaultUri = android.provider.Settings.System.DEFAULT_NOTIFICATION_URI?.toString(),
        )
        appUpdatesToneUri.value = optimisticUri
        enqueueToneRotation(channelKey) {
            val defaultNotificationUri = runCatching {
                android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION)?.toString()
            }.getOrNull()
            val cleanUri = normalizeNotificationToneUri(
                toneUri = toneUri,
                systemDefaultUri = defaultNotificationUri,
            )
            val currentUri = normalizeNotificationToneUri(
                toneUri = prefs.appUpdatesToneUri,
                systemDefaultUri = defaultNotificationUri,
            )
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
                if (isLatestToneRequest(channelKey, seq)) {
                    appUpdatesToneUri.value = cleanUri
                }
                return@enqueueToneRotation
            }
            val nextRevision = previousRevision + 1
            synchronized(toneRotationLock) {
                if (toneRequestSeq[channelKey] == seq) {
                    prefs.appUpdatesToneUri = cleanUri
                    appUpdatesToneUri.value = cleanUri
                }
            }
            prefs.appUpdatesChannelRevision = nextRevision
            appUpdatesChannelRevision.value = nextRevision
            val _ = UpdateNotifications.rotateChannel(
                context = app,
                previousRevision = previousRevision,
                newRevision = nextRevision,
                toneUri = cleanUri,
            )
        }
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
    val pendingOpenLinkManager = MutableStateFlow<LinkManagerLaunchRequest?>(null)

    fun openLinkManagerBrokenLinks(scope: BrokenLinkScope = BrokenLinkScope.MY_OUTFITS) {
        pendingOpenLinkManager.value = LinkManagerLaunchRequest(
            initialTab = LinkManagerTab.BROKEN_LINKS,
            source = null,
            initialBrokenScope = scope,
        )
    }

    fun consumePendingOpenLinkManager(): LinkManagerLaunchRequest? {
        val current = pendingOpenLinkManager.value
        if (current != null) {
            pendingOpenLinkManager.value = null
        }
        return current
    }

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

    fun setAvatarPoseBonePosition(boneName: String, offset: app.linkpoint.core.scene.BonePositionOffset) = avatarPoserController.setAvatarPoseBonePosition(boneName, offset)

    fun commitAvatarPoseEdit() = avatarPoserController.commitAvatarPoseEdit()

    fun resetAvatarPoseBone(boneName: String) = avatarPoserController.resetAvatarPoseBone(boneName)

    fun applyPosePreset(preset: PosePreset) = avatarPoserController.applyPosePreset(preset)

    fun resetAvatarPose() = avatarPoserController.resetAvatarPose()

    fun restoreAvatarPose(state: AvatarPoseState) = avatarPoserController.restoreAvatarPose(state)

    fun undoAvatarPose(): Boolean = avatarPoserController.undoAvatarPose()

    fun redoAvatarPose(): Boolean = avatarPoserController.redoAvatarPose()

    fun saveCurrentPosePreset(name: String) = avatarPoserController.saveCurrentPosePreset(name)

    fun deleteCustomPosePreset(id: String) = avatarPoserController.deleteCustomPosePreset(id)

    fun compileCurrentPoseAnim(
        options: PoseAnimExportOptions = PoseAnimExportOptions(),
    ): CompiledPoseAnim = avatarPoserController.compileCurrentPoseAnim(options)

    fun applyCapturedPoseLandmarks(
        landmarks: Map<BodyLandmarkType, BodyLandmark3D>,
        options: PoseRetargetOptions = PoseRetargetOptions(),
    ): PoseRetargetResult = avatarPoserController.applyCapturedPoseLandmarks(landmarks, options)

    fun applyCapturedFaceFrame(
        frame: FaceCaptureFrame,
        options: FaceRetargetOptions = FaceRetargetOptions(),
    ): FaceRetargetResult = avatarPoserController.applyCapturedFaceFrame(frame, options)

    suspend fun requestPoseAnimationUploadQuote(
        name: String,
        description: String = "Created in Linkpoint Poser Studio",
    ): AssetUploadQuote = session.requestAnimationUploadQuote(
        name = name,
        description = description,
    )

    suspend fun uploadPoseAnimationAsset(
        name: String,
        animBytes: ByteArray,
        description: String = "Created in Linkpoint Poser Studio",
        quote: AssetUploadQuote,
    ): UploadedAssetResult = session.uploadAnimationAsset(
        name = name,
        animBytes = animBytes,
        description = description,
        quote = quote,
    )

    fun finishPublishedPoseUpload(
        assetId: UUID,
        playInWorld: Boolean,
    ) = avatarPoserController.completePublishedPoseUpload(
        assetId = assetId,
        playInWorld = playInWorld,
        onPlayAnimation = { id -> session.sendAnimations(listOf(id to true)) },
    )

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

    /**
     * Resets avatar pose offsets and dispatches a one-shot skeleton reset request observed by
     * `WorldScreen` to invoke `renderer.resetAvatarSkeleton(session.selfId)`.
     */
    fun requestAvatarSkeletonReset() {
        resetAvatarPose()
        val nextId = maxOf(System.nanoTime(), (pendingSkeletonReset.value ?: 0L) + 1L)
        pendingSkeletonReset.value = nextId
    }

    fun consumeAvatarSkeletonReset(requestId: Long) {
        if (pendingSkeletonReset.value == requestId) {
            pendingSkeletonReset.value = null
        }
    }

    // ---- Local & Internet MCP Server Control & Safety (delegated to ViewerHostMcpController) ----
    suspend fun ensureMcpTokensLoaded() {
        if (mcpBearerToken.value.isNotEmpty() &&
            mcpRelayToken.value.isNotEmpty() &&
            externalRoutineTriggerToken.value.isNotEmpty()
        ) {
            return
        }
        withContext(Dispatchers.IO) {
            mcpTokensMutex.withLock {
                if (mcpBearerToken.value.isEmpty()) {
                    mcpBearerToken.value = prefs.mcpBearerToken
                }
                if (mcpRelayToken.value.isEmpty()) {
                    mcpRelayToken.value = prefs.mcpRelayToken
                }
                if (externalRoutineTriggerToken.value.isEmpty()) {
                    externalRoutineTriggerToken.value = prefs.externalRoutineTriggerToken
                }
            }
        }
    }

    fun ensureMcpTokensLoadedAsync() {
        if (mcpBearerToken.value.isNotEmpty() &&
            mcpRelayToken.value.isNotEmpty() &&
            externalRoutineTriggerToken.value.isNotEmpty()
        ) {
            return
        }
        val _ = scope.launch(Dispatchers.IO) {
            ensureMcpTokensLoaded()
        }
    }

    fun setMcpServerEnabled(enabled: Boolean) = mcpController.setMcpServerEnabled(enabled)

    fun setAppFunctionsEnabled(enabled: Boolean) = mcpController.setAppFunctionsEnabled(enabled)

    fun setExternalRoutineIntentEnabled(enabled: Boolean) = mcpController.setExternalRoutineIntentEnabled(enabled)

    fun rotateExternalRoutineTriggerToken() = mcpController.rotateExternalRoutineTriggerToken()

    fun runRoutineFromTrigger(
        routineId: String,
        triggerSource: String,
        userInitiated: Boolean = false,
    ): Boolean = mcpController.runRoutineFromTrigger(
        routineId = routineId,
        triggerSource = triggerSource,
        userInitiated = userInitiated,
    )

    internal fun syncAppFunctions(forcePushAll: Boolean = false) = mcpController.syncAppFunctions(forcePushAll)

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
        bugReporter.noteCurrentScreen(tabName)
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

    /**
     * Queues a one-shot request to focus [wearableType] (and optional layer [itemId]) in
     * `AppearanceEditorTab`, selects the `appearance` sub-view on `OUTFITS`, and switches the app
     * destination to `OUTFITS`.
     */
    fun requestWearableEdit(wearableType: WearableType, itemId: UUID? = null) {
        val stamp = System.nanoTime()
        pendingWearableEdit.value = PendingWearableEditRequest(
            requestId = stamp,
            wearableType = wearableType,
            itemId = itemId,
        )
        subViews.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "appearance")
        requestAppNavigation(tab = "OUTFITS", clearMoreScreen = true)
    }

    fun consumeWearableEdit(requestId: Long) {
        if (pendingWearableEdit.value?.requestId == requestId) pendingWearableEdit.value = null
    }

    /**
     * Queues a one-shot request to select the live scene object [localId] in `BuildStudioSheet`
     * on [initialTab] and switches the app destination to `WORLD`.
     */
    fun requestBuildStudioEdit(
        localId: Long,
        initialTab: BuildStudioTab = BuildStudioTab.OBJECT,
    ) {
        val stamp = System.nanoTime()
        pendingBuildStudioEdit.value = PendingBuildStudioEditRequest(
            requestId = stamp,
            localId = localId,
            initialTab = initialTab,
        )
        requestAppNavigation(tab = "WORLD", clearMoreScreen = true)
    }

    fun consumeBuildStudioEdit(requestId: Long) {
        if (pendingBuildStudioEdit.value?.requestId == requestId) pendingBuildStudioEdit.value = null
    }

    fun reportMoreSubscreen(screenName: String?) {
        activeMoreSubscreen.value = screenName
        if (screenName != null) bugReporter.noteCurrentScreen(screenName)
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
            backgroundStartMessage =
            localRegionStartMessage(R.string.login_local_region_background_start),
            foregroundServiceFailureMessage =
            localRegionStartMessage(R.string.login_local_region_foreground_service_failed),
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

    fun setAuroraAvatarLoadingSilhouetteMode(mode: app.linkpoint.core.env.AvatarLoadingSilhouetteMode) {
        prefs.auroraAvatarLoadingSilhouetteMode = mode
        auroraSettings.update { it.copy(avatarLoadingSilhouetteMode = mode).normalized() }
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
     * backend auto-reverts to Lumiya GLES (see [interruptedRenderAttemptApi]).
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
        if (prefs.renderCrashRecoveryNotice.isNotEmpty()) {
            prefs.renderCrashRecoveryNotice = ""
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
            vulkanRuntimeFallbackActive = RenderBackendProbe.isVulkanAutoFallbackActive(
                prefs.vulkanAutoFallbackFingerprint,
            ),
        )
    }

    fun setFilamentGraphicsApi(api: FilamentGraphicsApi) {
        if (prefs.renderCrashRecoveryNotice.isNotEmpty()) {
            prefs.renderCrashRecoveryNotice = ""
        }
        prefs.filamentGraphicsApiKey = api.key
        filamentGraphicsApi.value = api
        val cur = renderBackendStatus.value
        renderBackendStatus.value = RenderBackendProbe.evaluatePreFlight(
            requested = renderEngineBackend.value,
            glesMajor = cur.detectedGlesMajor,
            glesMinor = cur.detectedGlesMinor,
            filamentApiPreference = api,
            vulkanCapability = cur.vulkanCapability,
            vulkanRuntimeFallbackActive = RenderBackendProbe.isVulkanAutoFallbackActive(
                prefs.vulkanAutoFallbackFingerprint,
            ),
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

    internal fun refreshRenderBackendCapabilityAsync(): kotlinx.coroutines.Job = scope.launch(
        renderBackendProbeDispatcher,
    ) {
        try {
            refreshRenderBackendCapability()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            renderBackendProbeFailure = t
            throw t
        }
    }

    private fun refreshRenderBackendCapability() {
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
                vulkanRuntimeFallbackActive = RenderBackendProbe.isVulkanAutoFallbackActive(
                    prefs.vulkanAutoFallbackFingerprint,
                ),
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
        chatLogStore.updateMaxLogBytes(
            newMaxLogBytes = nextDefaults.chatLogMaxBytes,
            newMaxGlobalLogBytes = nextDefaults.chatLogGlobalMaxBytes,
        )
        outfitLookbookStore.updateLimits(
            maxTotalBytes = nextDefaults.outfitLookbookMaxBytes,
            maxFilesPerAccount = nextDefaults.outfitLookbookMaxFilesPerAccount,
        )
        bugReporter.updateMaxReportsDirBytes(nextDefaults.bugReportsMaxBytes)
        MobileMaterialCompiler.updateMaxCacheBytes(nextDefaults.filamatCacheMaxBytes, app)
        appSearchIndexManager.updateLimits(
            maxLandmarks = nextDefaults.appSearchMaxLandmarks,
            maxFriends = nextDefaults.appSearchMaxFriends,
        )
        chatIntelligenceController.updateMaxTrackedThreads(nextDefaults.chatAiMaxTrackedThreads)
        if (!nextDefaults.chatAiNativeMlKitEnabled) {
            chatIntelligenceController.onNativeMlKitDisabled()
        }
        synchronized(appSearchFriendsSyncLock) {
            lastSyncedAppSearchFriends = null
        }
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
        val resolvedVramMb = prefs.vramBudgetMb
        if (!prefs.hasPersistedKey("vram_budget_mb")) {
            vramBudgetMb.value = resolvedVramMb
        }
        applyRenderMemoryBudget(resolvedVramMb)
        val streamingTier = AssetStreamingTier.fromDeviceTier(newTier)
        sculpts.updateTierLimits(streamingTier)
        meshes.updateTierLimits(streamingTier)
        materials.updateTierLimits(streamingTier)
        legacyMaterials.updateTierLimits(streamingTier)
        animations.updateTierLimits(streamingTier)
        sounds.updateTierLimits(streamingTier)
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
        // Aurora propagation stays with the other unset-key StateFlow updates, ahead of the
        // cellular/cache side effects below, so a failure there cannot leave it stale.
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
        // Every unset-key StateFlow update lands before the cellular/cache side
        // effects below, so a failure there cannot leave trailing flows stale.
        val updatePredictivePreloading = !prefs.hasPersistedKey("predictive_texture_preloading")
        if (updatePredictivePreloading) {
            predictiveTexturePreloading.value = prefs.predictiveTexturePreloading
        }
        if (!prefs.hasPersistedKey("keep_world_scene_in_background")) {
            keepWorldSceneInBackground.value = prefs.keepWorldSceneInBackground
        }
        if (!prefs.hasPersistedKey("pbr_materials_enabled")) {
            pbrMaterialsEnabled.value = prefs.pbrMaterialsEnabled
        }
        if (!prefs.hasPersistedKey("crt_effects_enabled")) {
            crtEffectsEnabled.value = prefs.crtEffectsEnabled
        }
        if (!prefs.hasPersistedKey("glass_effects_enabled")) {
            glassEffectsEnabled.value = prefs.glassEffectsEnabled
        }
        val previousSystemSearchEnabled = systemSearchIndexingEnabled.value
        if (!prefs.hasPersistedKey(Prefs.KEY_SYSTEM_SEARCH_INDEXING_ENABLED)) {
            systemSearchIndexingEnabled.value = prefs.systemSearchIndexingEnabled
        }
        if (previousSystemSearchEnabled && !systemSearchIndexingEnabled.value) {
            cancelAppSearchFriendsSync(resetCache = true)
            scope.launch(Dispatchers.IO) {
                val _ = appSearchIndexManager.clearAll()
                appSearchIndexManager.close()
            }
        }
        val resolvedCacheLimitMb = if (!prefs.hasPersistedKey("cache_total_limit_mb")) {
            prefs.cacheTotalLimitMb.also { cacheTotalLimitMb.value = it }
        } else {
            null
        }
        if (updatePredictivePreloading) {
            runCatching { syncCellularDataSaverRuntime() }
                .onFailure { t ->
                    val _ = bugReporter.captureException(
                        throwable = t,
                        title = "Cellular data saver sync failed during tier reclassification",
                    )
                }
        }
        if (resolvedCacheLimitMb != null) {
            runCatching { applyCacheTotalLimitMbAsync(resolvedCacheLimitMb) }
                .onFailure { t ->
                    val _ = bugReporter.captureException(
                        throwable = t,
                        title = "Cache limit reconfigure failed during tier reclassification",
                    )
                }
        }
    }

    fun dismissRenderFallbackNotice() {
        val cur = renderBackendStatus.value
        if (!cur.noticeDismissed) {
            renderBackendStatus.value = cur.copy(noticeDismissed = true)
        }
    }

    /**
     * Dismiss the fallback or crash-recovery notice from Graphics Settings, clearing any
     * persisted crash-recovery revert notice so it does not reappear after restart/reboot.
     */
    fun dismissPersistedRenderFallbackNotice() {
        if (prefs.renderCrashRecoveryNotice.isNotEmpty()) {
            prefs.renderCrashRecoveryNotice = ""
        }
        val cur = renderBackendStatus.value
        if (cur.crashRecoveryReverted) {
            renderBackendStatus.value = RenderBackendProbe.evaluatePreFlight(
                requested = renderEngineBackend.value,
                glesMajor = cur.detectedGlesMajor,
                glesMinor = cur.detectedGlesMinor,
                filamentApiPreference = filamentGraphicsApi.value,
                vulkanCapability = cur.vulkanCapability,
                vulkanRuntimeFallbackActive = RenderBackendProbe.isVulkanAutoFallbackActive(
                    prefs.vulkanAutoFallbackFingerprint,
                ),
            ).copy(noticeDismissed = true)
        } else if (!cur.noticeDismissed) {
            renderBackendStatus.value = cur.copy(noticeDismissed = true)
        }
    }

    /**
     * Explicitly retry Filament / Vulkan from Graphics Settings: clears any persisted
     * crash-recovery revert notice and any per-fingerprint Vulkan Auto-mode crash latch,
     * restores Filament (and the interrupted API preference when recovering from crash-revert),
     * re-evaluates pre-flight status, and increments [renderEngineRetryNonce].
     */
    fun retryFilamentOrVulkanRenderer() {
        val cur = renderBackendStatus.value
        if (prefs.renderCrashRecoveryNotice.isNotEmpty()) {
            prefs.renderCrashRecoveryNotice = ""
        }
        RenderBackendProbe.clearVulkanAutoFallback(prefs)
        val targetApi = if (cur.crashRecoveryReverted) {
            cur.requestedFilamentApi
        } else {
            filamentGraphicsApi.value
        }
        prefs.renderEngineBackendKey = RenderEngineBackend.FILAMENT.key
        renderEngineBackend.value = RenderEngineBackend.FILAMENT
        prefs.filamentGraphicsApiKey = targetApi.key
        filamentGraphicsApi.value = targetApi
        renderBackendStatus.value = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = cur.detectedGlesMajor,
            glesMinor = cur.detectedGlesMinor,
            filamentApiPreference = targetApi,
            vulkanCapability = cur.vulkanCapability,
            vulkanRuntimeFallbackActive = false,
        )
        renderEngineRetryNonce.update { it + 1 }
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
        pbrMaterialsEnabled = pbrMaterialsEnabled.value,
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
        setPbrMaterialsEnabled(s.pbrMaterialsEnabled)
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

    fun setDisableCameraConstraints(on: Boolean) {
        prefs.disableCameraConstraints = on
        _disableCameraConstraints.value = on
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
        if (!isLindenSessionActiveOrReconnecting()) {
            retainedGrid = null
        }
        selectActiveGrid(grid.key)
        grid
    }

    fun deleteCustomGrid(key: String) {
        val cleanKey = key.trim().lowercase(Locale.US)
        if (cleanKey.isEmpty()) return
        val existingCustomGrids = prefs.loadCustomGrids()
        val removed = existingCustomGrids.firstOrNull { it.key.trim().lowercase(Locale.US) == cleanKey }
            ?: customGrids.value.firstOrNull { it.key.trim().lowercase(Locale.US) == cleanKey }
        val removedCacheKey = if (removed != null) GridCacheKey.fromGrid(removed) else GridCacheKey.fromIdentity(cleanKey)
        val gridLabel = removed?.label?.takeIf { it.isNotBlank() } ?: resolveGridDisplayLabel(removedCacheKey)
        val removingLabel = cacheOperationMessage(R.string.settings_cache_operation_remove_running, gridLabel)
        if (!cacheOperationCoordinator.tryBegin(removingLabel)) return

        try {
            val existingSavedAccounts = prefs.loadSavedAccounts()
            val wasSelectedGrid = prefs.gridKey.trim().lowercase(Locale.US) == cleanKey
            val currentRetained = retainedGrid
            val retainedMatchesKey = currentRetained != null &&
                currentRetained.key.trim().lowercase(Locale.ROOT) == cleanKey
            val retainedMatchesDeleted = currentRetained != null && (
                retainedMatchesKey ||
                    GridCacheKey.fromGrid(currentRetained) == removedCacheKey
                )
            val wasActiveGrid = wasSelectedGrid ||
                activeGridCacheKey.value == removedCacheKey ||
                prefs.activeGridCacheKey == removedCacheKey ||
                retainedMatchesDeleted
            val updated = prefs.removeCustomGrid(key)
            val remainingSavedAccounts = prefs.loadSavedAccounts()
            val removedCacheKeyInUse = updated.any { GridCacheKey.fromGrid(it) == removedCacheKey } ||
                Grid.ALL.any { GridCacheKey.fromGrid(it) == removedCacheKey }
            val affectedScopes = LinkedHashSet<String>()
            for (profile in existingSavedAccounts) {
                val profileGrid = profile.gridKey.trim().lowercase(Locale.US)
                val removedProfile = if (removedCacheKeyInUse) {
                    profileGrid == cleanKey && cleanKey != removedCacheKey
                } else {
                    profileGrid == cleanKey || prefs.canonicalGridCacheKey(profileGrid, existingCustomGrids) == removedCacheKey
                }
                if (removedProfile) {
                    val _ = affectedScopes.add(
                        prefs.canonicalAccountScope(profile.gridKey, profile.residentName, existingCustomGrids),
                    )
                }
            }
            val survivingScopes = remainingSavedAccounts.mapTo(LinkedHashSet()) { profile ->
                prefs.canonicalAccountScope(profile.gridKey, profile.residentName, updated)
            }
            val exclusiveScopesToPurge = if (removedCacheKeyInUse) {
                affectedScopes - survivingScopes
            } else {
                affectedScopes
            }
            if (retainedMatchesKey || (!removedCacheKeyInUse && retainedMatchesDeleted)) {
                retainedGrid = null
            }
            if (!removedCacheKeyInUse) {
                val _ = EventReminderScheduler.cancelRemindersForGrid(
                    context = app,
                    gridScope = removedCacheKey,
                    additionalScopes = setOf(cleanKey, GridCacheKey.fromIdentity(cleanKey)),
                )
            } else {
                val aliasScopes = buildSet {
                    if (cleanKey != removedCacheKey) add(cleanKey)
                    val keyScope = GridCacheKey.fromIdentity(cleanKey)
                    if (keyScope != removedCacheKey) add(keyScope)
                }
                if (aliasScopes.isNotEmpty()) {
                    val _ = EventReminderScheduler.cancelRemindersForGrid(
                        context = app,
                        gridScope = aliasScopes.first(),
                        additionalScopes = aliasScopes.drop(1).toSet(),
                    )
                }
            }
            customGrids.value = updated
            savedAccounts.value = remainingSavedAccounts
            refreshActiveGrid()
            savedPasswordCount.value = prefs.savedPasswordCount()
            cachedFavoritesRevision.value += 1L
            if (wasSelectedGrid || (!removedCacheKeyInUse && wasActiveGrid)) {
                reloadGridScopedPrefs(prefs.activeGridCacheKey, prefs.gridKey)
            }

            // Tracked (Publish #665): awaitGridCacheIdle must not return
            // before this job even starts -- an untracked launch left the
            // mutex free, so idle waiters raced the profile deletion.
            val job = scope.launch(Dispatchers.IO) {
                cacheOperationCoordinator.runAcquired(
                    failureFallback =
                    cacheOperationMessage(R.string.settings_cache_operation_remove_failed, gridLabel),
                ) {
                    if (removedCacheKeyInUse) {
                        if (exclusiveScopesToPurge.isNotEmpty()) {
                            gridCacheMutex.withLock {
                                for (accountScope in exclusiveScopesToPurge) {
                                    cancelPendingAppSearchSyncsForAccount(accountScope)
                                    val _ = appSearchIndexManager.clearAccount(accountScope)
                                }
                            }
                        }
                    } else {
                        gridCacheMutex.withLock {
                            cancelPendingAppSearchSyncsForGrid(removedCacheKey)
                            for (accountScope in exclusiveScopesToPurge) {
                                if (!AppSearchNamespaces.matchesGridCacheKey(accountScope, removedCacheKey)) {
                                    cancelPendingAppSearchSyncsForAccount(accountScope)
                                }
                            }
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
                            val _ = appSearchIndexManager.clearGrid(removedCacheKey)
                            for (accountScope in exclusiveScopesToPurge) {
                                if (!AppSearchNamespaces.matchesGridCacheKey(accountScope, removedCacheKey)) {
                                    val _ = appSearchIndexManager.clearAccount(accountScope)
                                }
                            }
                            val _ = outfitLookbookStore.clearGrid(removedCacheKey)
                            val _ = snapshotJournalStore.clearGrid(removedCacheKey)
                            val _ = offlineOutboxStore.clearGrid(removedCacheKey)
                            refreshOutfitLookbookState()
                            chatLogStore.clearGrid(removedCacheKey, legacyGridKey = cleanKey)
                            lindenLedger.clearGrid(removedCacheKey)
                            notecardDraftStore.clearGrid(removedCacheKey)
                            val _ = runCatching { val _ = webViewStorage.refreshStorageSnapshot() }
                            cacheOverview.value = caches.overview()
                        }
                    }
                    "Removed $gridLabel."
                }
            }
            cacheOperationCoordinator.bindCompletion(job)
            trackGridCacheJob(job)
        } catch (t: Throwable) {
            cacheOperationCoordinator.abortBegin()
            throw t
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

    fun setShowLagMeter(enabled: Boolean) {
        prefs.showLagMeter = enabled
        showLagMeter.value = enabled
        bugReporter.recordBreadcrumb("settings", "Lag Meter HUD ${if (enabled) "shown" else "hidden"}")
    }

    fun setMouselookSelfVisibility(mode: MouselookSelfVisibility) {
        prefs.mouselookSelfVisibility = mode
        mouselookSelfVisibility.value = mode
        hideSelfInMouselook.value = mode != MouselookSelfVisibility.SHOW_ALL
        renderDebugFilter.value = renderDebugFilter.value.copy(mouselookSelfVisibility = mode)
    }

    fun setHideSelfInMouselook(enabled: Boolean) {
        setMouselookSelfVisibility(
            if (enabled) MouselookSelfVisibility.HIDE_ALL else MouselookSelfVisibility.SHOW_ALL,
        )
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

    fun addCameraRail(rail: CameraRail) {
        if (!rail.isValid) return
        val updated = cameraRails.updateAndGet { list ->
            val filtered = list.filterNot { it.id == rail.id || it.name.equals(rail.name, ignoreCase = true) }
            (filtered + rail).takeLast(CameraRail.MAX_SAVED_RAILS)
        }
        prefs.saveCameraRails(updated)
    }

    fun removeCameraRail(id: String) {
        val updated = cameraRails.updateAndGet { list ->
            list.filterNot { it.id == id }
        }
        prefs.saveCameraRails(updated)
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

    internal fun hasActiveWorldViewport(): Boolean = appInForeground.value && activeWorldCaptureHook != null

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
            filter = RenderDebugFilter(mouselookSelfVisibility = mouselookSelfVisibility.value),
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
            assetTelemetry = assetPipelineTelemetrySnapshot(),
            networkTelemetry = networkTelemetrySnapshot(),
            streamerStats = textureStreamerTelemetrySnapshot(),
            simTelemetry = session.simTelemetry.value.takeIf { it.hasLiveSample },
        )
        return CapturedWorldSceneBundle(
            sceneReportMarkdown = SceneDiagnosticsFormatter.toFullSceneMarkdown(snapshotObj),
            sceneObjectCount = allObjects.size,
            sceneDrawnCount = 0,
            snapshot = fallbackSnap,
        )
    }

    /** Compute an on-demand snapshot of texture, mesh, and material cache/HTTP/decode telemetry. */
    fun assetPipelineTelemetrySnapshot(): AssetPipelineTelemetry = AssetPipelineTelemetry(
        textures = textures.telemetrySnapshot(),
        meshes = meshes.telemetrySnapshot(),
        materials = materials.telemetrySnapshot(),
        texturePreloadPending = textures.preloadPending,
    )

    /** Compute an on-demand snapshot of shared texture streamer queue depth and GPU staging counts. */
    fun textureStreamerTelemetrySnapshot(): TextureStreamerTelemetry = sharedRenderPool.stats().let { st ->
        TextureStreamerTelemetry(
            queuedCount = st.streamingQueued,
            activeCount = st.streamingActive,
            readyForGpuCount = st.readyForGpuCount,
            readyForGpuBytes = st.readyForGpuBytes,
            asyncStreamsCompleted = st.asyncStreamsCompleted,
            asyncPrefetchesCompleted = st.asyncPrefetchesCompleted,
            failedStreams = st.failedStreams,
        )
    }

    /** Compute an on-demand snapshot of UDP circuit bandwidth, loss, and EventQueue poll latency. */
    fun networkTelemetrySnapshot(): NetworkTelemetry? = session.networkTelemetrySnapshot()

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
        lastCapturedSnapshot.value = null
        backgroundCache.trimMemory(aggressive)
        activeRenderEngineRegistry.dispatchTrimMemory(tier)
        activeExoPlayerRegistry.dispatchTrimMemory(tier)
        _mapTileCacheTrimSignal.value += 1L
        session.trimNavigationCaches(tier)
        val _ = session.trimInventoryMemory(aggressive = aggressive)
        val evictedLocalTextures = session.trimLocalTextures(aggressive = aggressive)
        if (evictedLocalTextures.isNotEmpty()) {
            evictLocalTextureIds(evictedLocalTextures)
        }
        chatTranslationController.trimMemory(tier)
        chatIntelligenceController.trimMemory(tier)
        val _ = scope.launch(Dispatchers.IO) {
            val activeUpload = pendingInboundUpload.value
            val activeStagedPath = (activeUpload as? PendingInboundUpload.StagedImage)?.filePath
            val activeBatchDir = (activeUpload as? PendingInboundUpload.StagedImageBatch)?.batchDirPath
            val _ = InboundShareStager.cleanupStaleFiles(
                cacheDir = app.cacheDir,
                keepFilePath = activeStagedPath,
                keepDirPath = activeBatchDir,
            )
        }
        if (aggressive) {
            terrainTilePipeline.clear()
            meshes.trimMemory()
            materials.trimMemory()
            legacyMaterials.trimMemory()
            sounds.trimMemory()
            session.settingsAssets.trimMemory()
            session.scene.trimRecentAvatarAnimations()
            cancelAppSearchFriendsSync(resetCache = false)
            scope.launch(Dispatchers.IO) {
                appSearchIndexManager.close()
            }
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

    fun onMultiHudStateMutated(immediate: Boolean) {
        multiHudPersistence.onMutation(immediate)
    }

    fun updateHudOverlayLayoutSettings(
        transform: (HudOverlayLayoutSettings) -> HudOverlayLayoutSettings,
    ) {
        val next = transform(hudOverlayLayoutSettings.value).normalized()
        if (next == hudOverlayLayoutSettings.value) return
        prefs.hudOverlayLayoutSettings = next
        hudOverlayLayoutSettings.value = next
        val _ = multiHudState.setGlobalLayout(
            globalScale = next.globalScale,
            paddingH = next.horizontalPadding,
            paddingTop = next.topPadding,
            paddingBottom = next.bottomPadding,
        )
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

    /** Re-reads presence auto-reply defaults from [prefs] after an in-app or system locale change. */
    fun refreshPresenceConfigForLocale(refreshContext: Context = app) {
        session.updatePresenceConfig(
            session.presenceConfig.value.copy(
                awayMessage = prefs.awayMessage(refreshContext),
                busyMessage = prefs.busyMessage(refreshContext),
                autoResponseMessage = prefs.autoResponseMessage(refreshContext),
                autoResponseNonFriendsMessage = prefs.autoResponseNonFriendsMessage(refreshContext),
                autoResponseMutedMessage = prefs.autoResponseMutedMessage(refreshContext),
            ),
        )
    }

    fun setAutoResponseEnabled(enabled: Boolean) {
        prefs.autoResponseEnabled = enabled
        session.updatePresenceConfig(
            session.presenceConfig.value.copy(
                autoResponseEnabled = prefs.autoResponseEnabled,
            ),
        )
    }

    fun updateFriendTeleportPolicy(
        autoAcceptFriendTp: Boolean = prefs.autoAcceptFriendTp,
        busyExemptFriendsFromTpDecline: Boolean = prefs.busyExemptFriendsFromTpDecline,
    ) {
        prefs.autoAcceptFriendTp = autoAcceptFriendTp
        prefs.busyExemptFriendsFromTpDecline = busyExemptFriendsFromTpDecline
        session.updatePresenceConfig(
            session.presenceConfig.value.copy(
                autoAcceptFriendTp = prefs.autoAcceptFriendTp,
                busyExemptFriendsFromTpDecline = prefs.busyExemptFriendsFromTpDecline,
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
        autoAcceptFriendTp: Boolean = prefs.autoAcceptFriendTp,
        busyExemptFriendsFromTpDecline: Boolean = prefs.busyExemptFriendsFromTpDecline,
    ) {
        prefs.awayMessage = awayMessage
        prefs.busyMessage = busyMessage
        prefs.busyAutoDeclineTp = busyAutoDeclineTp
        prefs.autoAcceptFriendTp = autoAcceptFriendTp
        prefs.busyExemptFriendsFromTpDecline = busyExemptFriendsFromTpDecline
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
                autoAcceptFriendTp = prefs.autoAcceptFriendTp,
                busyExemptFriendsFromTpDecline = prefs.busyExemptFriendsFromTpDecline,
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

    /** Load and apply the persisted custom Favorites order for the active avatar and grid. */
    fun syncFavoriteLandmarkOrderFromPrefs() {
        val (grid, name) = activeGridAndResident()
        val persisted = prefs.loadFavoriteLandmarkOrder(grid, name)
        session.setFavoriteLandmarkOrder(persisted)
    }

    /** Persist and apply a custom ordered list of Favorite landmark item UUIDs. */
    fun saveFavoriteLandmarkOrder(orderedIds: List<UUID>) {
        val (grid, name) = activeGridAndResident()
        val normalized = orderedIds.distinct()
        prefs.saveFavoriteLandmarkOrder(grid, name, normalized)
        session.setFavoriteLandmarkOrder(normalized)
    }

    /**
     * Move a favorite landmark up (`delta < 0`) or down (`delta > 0`) in the active resident's
     * Favorites order, persisting immediately and updating [ViewerSession.favoriteLandmarks]
     * (and therefore `FavoritesBar`) in real time.
     */
    fun moveFavoriteLandmark(itemId: UUID, delta: Int): Boolean {
        val currentIds = session.favoriteLandmarks.value.map { it.id }
        val updated = PlacesUiLogic.reorderFavoriteIds(currentIds, itemId, delta)
        if (updated == currentIds) return false
        saveFavoriteLandmarkOrder(updated)
        return true
    }

    fun refreshOutfitLookbookState(syncAppSearch: Boolean = true) {
        val accountScope = activeAccountKey()
        pinnedOutfitIds.value = outfitLookbookStore.loadPinnedIds(accountScope)
        outfitThumbnailRevision.value += 1L
        if (syncAppSearch) {
            scheduleAppSearchOutfitsSync(accountScope)
        }
    }

    fun togglePinnedOutfit(folderId: UUID): Boolean {
        val accountScope = activeAccountKey()
        val updated = outfitLookbookStore.togglePinned(accountScope, folderId)
        pinnedOutfitIds.value = updated
        scheduleAppSearchOutfitsSync(accountScope)
        return folderId in updated
    }

    fun saveOutfitThumbnail(
        folderId: UUID,
        bitmap: android.graphics.Bitmap,
        overriddenRemoteAssetId: UUID? = null,
    ): Boolean {
        val ok = outfitLookbookStore.saveThumbnail(
            accountScope = activeAccountKey(),
            folderId = folderId,
            source = bitmap,
            overriddenRemoteAssetId = overriddenRemoteAssetId,
        )
        if (ok) {
            outfitThumbnailRevision.value += 1L
        }
        return ok
    }

    fun saveSyncedOutfitThumbnail(
        folderId: UUID,
        assetId: UUID,
        bitmap: android.graphics.Bitmap,
    ): Boolean {
        val ok = outfitLookbookStore.saveSyncedThumbnail(activeAccountKey(), folderId, assetId, bitmap)
        if (ok) {
            outfitThumbnailRevision.value += 1L
        }
        return ok
    }

    fun deleteOutfitThumbnail(folderId: UUID): Boolean {
        val deleted = outfitLookbookStore.deleteThumbnail(activeAccountKey(), folderId)
        outfitThumbnailRevision.value += 1L
        return deleted
    }

    /**
     * Captures the local avatar's current shape parameters, Bakes on Mesh textures, and worn
     * non-HUD attachments from [session.scene] and persists them for [folderId] under the active
     * canonical account scope so the offline 3D dressing room can reconstruct this outfit later.
     */
    fun captureOutfitAppearanceSnapshot(folderId: UUID): Boolean {
        val selfId = session.selfId ?: return false
        val selfAvatar = session.scene.findByFullId(selfId) ?: return false
        val appearance = session.scene.avatarAppearance(selfId)
        val gridKey = activeSessionGridKey.trim().ifEmpty { prefs.gridKey }
        val residentName = activeSessionResidentName.trim()
            .ifEmpty { session.selfName?.trim().orEmpty() }
            .ifEmpty { prefs.rememberedName.trim() }
        if (gridKey.isEmpty() || residentName.isEmpty()) return false
        val accountScope = prefs.canonicalAccountScope(gridKey, residentName)
        val snapshot = OutfitAppearanceSnapshot.captureFromScene(
            folderId = folderId,
            gridKey = gridKey,
            selfAvatar = selfAvatar,
            appearance = appearance,
            scene = session.scene,
        ) ?: return false
        val ok = outfitLookbookStore.saveAppearanceSnapshot(accountScope, snapshot)
        if (ok) {
            outfitThumbnailRevision.value += 1L
        }
        return ok
    }

    fun loadOutfitThumbnailBitmap(folderId: UUID): android.graphics.Bitmap? = outfitLookbookStore.loadThumbnailBitmap(activeAccountKey(), folderId)

    fun deleteOutfitLookbookEntry(folderId: UUID) {
        val accountScope = activeAccountKey()
        pinnedOutfitIds.value = outfitLookbookStore.deleteOutfit(accountScope, folderId)
        outfitThumbnailRevision.value += 1L
        scheduleAppSearchOutfitsSync(accountScope)
    }

    private fun scheduleAppSearchFullAccountSync() {
        val (gridKey, residentName) = activeGridAndResident()
        val accountScope = prefs.canonicalAccountScope(gridKey, residentName)
        scheduleAppSearchLandmarksSync(accountScope, gridKey, residentName)
        scheduleAppSearchOutfitsSync(accountScope)
        if (session.state.value == ConnectionState.CONNECTED) {
            scheduleAppSearchFriendsSync(accountScope, session.friends.value)
        }
    }

    private fun scheduleAppSearchLandmarksSync(
        accountScope: String = activeAccountKey(),
        gridKey: String = activeGridAndResident().first,
        residentName: String = activeGridAndResident().second,
    ) {
        if (!systemSearchIndexingEnabled.value) return
        if (accountScope.isBlank() || gridKey.isBlank() || residentName.isBlank()) return
        val favoriteItems = session.favoriteLandmarks.value
        val maxLandmarks = appSearchIndexManager.maxLandmarks
        val generation = appSearchIndexManager.currentCloseGeneration
        synchronized(appSearchFriendsSyncLock) {
            appSearchLandmarksSyncJob?.cancel()
            appSearchLandmarksSyncScope = accountScope
            appSearchLandmarksSyncJob = scope.launch(Dispatchers.IO) {
                val cachedFavorites = prefs.loadCachedFavoriteLandmarks(gridKey, residentName)
                val recentTeleports = prefs.loadRecentTeleportLocations(gridKey)
                val entries = OfflineCompanionHubLogic.buildIndexableLandmarks(
                    favoriteItems = favoriteItems,
                    cachedFavorites = cachedFavorites,
                    recentTeleports = recentTeleports,
                    maxEntries = maxLandmarks,
                )
                val _ = appSearchIndexManager.syncLandmarks(accountScope, entries, generation)
            }
        }
    }

    private fun scheduleAppSearchOutfitsSync(accountScope: String = activeAccountKey()) {
        if (!systemSearchIndexingEnabled.value) return
        if (accountScope.isBlank()) return
        val generation = appSearchIndexManager.currentCloseGeneration
        synchronized(appSearchFriendsSyncLock) {
            appSearchOutfitsSyncJob?.cancel()
            appSearchOutfitsSyncScope = accountScope
            appSearchOutfitsSyncJob = scope.launch(Dispatchers.IO) {
                val cached = outfitLookbookStore.loadOutfitMetadata(accountScope)
                val pinned = outfitLookbookStore.loadPinnedIds(accountScope)
                val entries = cached.take(AppSearchIndexManager.MAX_INDEXED_OUTFITS).map { meta ->
                    OutfitIndexEntry(
                        folderId = meta.folderId,
                        name = meta.name,
                        itemCount = meta.itemCount,
                        pinned = meta.folderId in pinned,
                    )
                }
                val _ = appSearchIndexManager.syncOutfits(accountScope, entries, generation)
            }
        }
    }

    private fun cancelAppSearchFriendsSync(resetCache: Boolean) {
        synchronized(appSearchFriendsSyncLock) {
            appSearchFriendsSyncJob?.cancel()
            appSearchFriendsSyncJob = null
            appSearchFriendsSyncScope = null
            appSearchLandmarksSyncJob?.cancel()
            appSearchLandmarksSyncJob = null
            appSearchLandmarksSyncScope = null
            appSearchOutfitsSyncJob?.cancel()
            appSearchOutfitsSyncJob = null
            appSearchOutfitsSyncScope = null
            if (resetCache) {
                lastSyncedAppSearchFriends = null
            }
        }
    }

    private suspend fun cancelAllPendingAppSearchSyncsAndJoin() {
        val jobs = ArrayList<Job>(3)
        synchronized(appSearchFriendsSyncLock) {
            appSearchFriendsSyncJob?.let {
                it.cancel()
                val _ = jobs.add(it)
            }
            appSearchFriendsSyncJob = null
            appSearchFriendsSyncScope = null
            appSearchLandmarksSyncJob?.let {
                it.cancel()
                val _ = jobs.add(it)
            }
            appSearchLandmarksSyncJob = null
            appSearchLandmarksSyncScope = null
            appSearchOutfitsSyncJob?.let {
                it.cancel()
                val _ = jobs.add(it)
            }
            appSearchOutfitsSyncJob = null
            appSearchOutfitsSyncScope = null
            lastSyncedAppSearchFriends = null
        }
        for (job in jobs) {
            job.join()
        }
    }

    private suspend fun cancelPendingAppSearchSyncsForGrid(gridCacheKey: String) {
        if (gridCacheKey.isBlank()) return
        val jobs = ArrayList<Job>(3)
        synchronized(appSearchFriendsSyncLock) {
            if (appSearchFriendsSyncScope?.let { AppSearchNamespaces.matchesGridCacheKey(it, gridCacheKey) } == true) {
                appSearchFriendsSyncJob?.let {
                    it.cancel()
                    val _ = jobs.add(it)
                }
                appSearchFriendsSyncJob = null
                appSearchFriendsSyncScope = null
            }
            if (appSearchLandmarksSyncScope?.let { AppSearchNamespaces.matchesGridCacheKey(it, gridCacheKey) } == true) {
                appSearchLandmarksSyncJob?.let {
                    it.cancel()
                    val _ = jobs.add(it)
                }
                appSearchLandmarksSyncJob = null
                appSearchLandmarksSyncScope = null
            }
            if (appSearchOutfitsSyncScope?.let { AppSearchNamespaces.matchesGridCacheKey(it, gridCacheKey) } == true) {
                appSearchOutfitsSyncJob?.let {
                    it.cancel()
                    val _ = jobs.add(it)
                }
                appSearchOutfitsSyncJob = null
                appSearchOutfitsSyncScope = null
            }
            if (lastSyncedAppSearchFriends?.first?.let { AppSearchNamespaces.matchesGridCacheKey(it, gridCacheKey) } == true) {
                lastSyncedAppSearchFriends = null
            }
        }
        for (job in jobs) {
            job.join()
        }
    }

    private suspend fun cancelPendingAppSearchSyncsForAccount(accountScope: String) {
        if (accountScope.isBlank()) return
        val targetScope = AppSearchNamespaces.sanitizeScope(accountScope)
        val jobs = ArrayList<Job>(3)
        synchronized(appSearchFriendsSyncLock) {
            if (appSearchFriendsSyncScope?.let { AppSearchNamespaces.sanitizeScope(it) == targetScope } == true) {
                appSearchFriendsSyncJob?.let {
                    it.cancel()
                    val _ = jobs.add(it)
                }
                appSearchFriendsSyncJob = null
                appSearchFriendsSyncScope = null
            }
            if (appSearchLandmarksSyncScope?.let { AppSearchNamespaces.sanitizeScope(it) == targetScope } == true) {
                appSearchLandmarksSyncJob?.let {
                    it.cancel()
                    val _ = jobs.add(it)
                }
                appSearchLandmarksSyncJob = null
                appSearchLandmarksSyncScope = null
            }
            if (appSearchOutfitsSyncScope?.let { AppSearchNamespaces.sanitizeScope(it) == targetScope } == true) {
                appSearchOutfitsSyncJob?.let {
                    it.cancel()
                    val _ = jobs.add(it)
                }
                appSearchOutfitsSyncJob = null
                appSearchOutfitsSyncScope = null
            }
            if (lastSyncedAppSearchFriends?.first?.let { AppSearchNamespaces.sanitizeScope(it) == targetScope } == true) {
                lastSyncedAppSearchFriends = null
            }
        }
        for (job in jobs) {
            job.join()
        }
    }

    internal fun scheduleAppSearchFriendsSync(
        accountScope: String = activeAccountKey(),
        friends: List<app.linkpoint.core.model.Friend> = session.friends.value,
    ) {
        if (!systemSearchIndexingEnabled.value) return
        if (accountScope.isBlank()) return
        val activeContactSets = contactSetState.value
        val entries = friends.mapNotNull { friend ->
            val alias = ContactSets.aliasFor(activeContactSets, friend.id)
            val displayName = alias
                ?: friend.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: session.knownName(friend.id)?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            FriendIndexEntry(
                agentId = friend.id,
                displayName = displayName,
                online = friend.online == true,
                hasAlias = alias != null,
            )
        }
        val projected = AppSearchIndexManager.selectFriendEntries(
            entries = entries,
            maxDocuments = appSearchIndexManager.maxFriends,
        )
        val snapshotKey = accountScope to projected
        val generation = appSearchIndexManager.currentCloseGeneration
        val debounceMs = appSearchFriendsSyncDebounceMs.coerceAtLeast(0L)
        synchronized(appSearchFriendsSyncLock) {
            appSearchFriendsSyncJob?.cancel()
            appSearchFriendsSyncJob = null
            appSearchFriendsSyncScope = null
            if (lastSyncedAppSearchFriends == snapshotKey) return
            appSearchFriendsSyncScope = accountScope
            appSearchFriendsSyncJob = scope.launch(Dispatchers.IO) {
                if (debounceMs > 0L) {
                    delay(debounceMs)
                }
                if (!systemSearchIndexingEnabled.value) return@launch
                val alreadySynced = synchronized(appSearchFriendsSyncLock) {
                    lastSyncedAppSearchFriends == snapshotKey
                }
                if (alreadySynced) return@launch
                val synced = appSearchIndexManager.syncFriends(accountScope, projected, generation)
                if (synced) {
                    synchronized(appSearchFriendsSyncLock) {
                        lastSyncedAppSearchFriends = snapshotKey
                    }
                }
            }
        }
    }

    private fun scheduleAppSearchClearAccount(accountScope: String) {
        if (accountScope.isBlank()) return
        cancelAppSearchFriendsSync(resetCache = true)
        val generation = appSearchIndexManager.currentCloseGeneration
        scope.launch(Dispatchers.IO) {
            val _ = appSearchIndexManager.clearAccount(accountScope, generation)
        }
    }

    fun reloadContactSets() {
        contactSetState.value = prefs.loadContactSets(activeAccountKey())
    }

    fun setAvatarMarkColor(avatarId: UUID, color: MiniMapMarkColor) {
        avatarMarkColors.value = avatarMarkColors.value + (avatarId to color)
    }

    fun clearAvatarMarkColor(avatarId: UUID) {
        if (avatarId !in avatarMarkColors.value) return
        avatarMarkColors.value = avatarMarkColors.value - avatarId
    }

    fun clearAllAvatarMarkColors() {
        if (avatarMarkColors.value.isEmpty()) return
        avatarMarkColors.value = emptyMap()
    }

    fun reloadRecentPeople() {
        hydrateRecentPeopleForAccount(activeAccountKey())
    }

    private fun hydrateRecentPeopleForAccount(accountScope: String) {
        val loaded = prefs.loadRecentPeople(accountScope)
        synchronized(recentPeoplePersistenceLock) {
            lastPersistedRecentAccountScope = accountScope
            lastPersistedRecentPeople = loaded
        }
        session.hydrateRecentPeople(loaded)
    }

    private fun persistRecentPeopleIfChanged(
        accountScope: String,
        entries: List<app.linkpoint.core.RecentPerson>,
    ) {
        val shouldPersist = synchronized(recentPeoplePersistenceLock) {
            if (lastPersistedRecentAccountScope == accountScope && lastPersistedRecentPeople == entries) {
                false
            } else {
                lastPersistedRecentAccountScope = accountScope
                lastPersistedRecentPeople = entries
                true
            }
        }
        if (shouldPersist) {
            prefs.saveRecentPeople(accountScope, entries)
        }
    }

    /** Clears all recently encountered residents from both session state and per-account storage. */
    fun clearRecentPeople() {
        val accountScope = activeAccountKey()
        synchronized(recentPeoplePersistenceLock) {
            lastPersistedRecentAccountScope = accountScope
            lastPersistedRecentPeople = emptyList()
        }
        session.clearRecentPeople()
        prefs.clearRecentPeople(accountScope)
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
            val decoded = BoundedBitmapDecoder.decodeByteArray(
                bytes = snapshot.jpegBytes,
                maxWidthPx = OutfitLookbookStore.MAX_THUMB_WIDTH,
                maxHeightPx = OutfitLookbookStore.MAX_THUMB_HEIGHT,
                preserveMinimumResolution = true,
            ) ?: return@withContext null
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

    private fun launchLocalChatHistoryHydration(
        accountKey: String,
        legacyAccount: String?,
        selfId: UUID,
        includeGroupChat: Boolean = true,
    ) {
        chatHydrationJob?.cancel()
        chatHydrationJob = scope.launch(Dispatchers.IO) {
            chatLogStore.migrateLegacyAccountIfNeeded(accountKey, legacyAccount)
            val recent = chatLogStore.loadRecentByChannel(accountKey)
            if (session.state.value != ConnectionState.CONNECTED ||
                session.selfId != selfId ||
                activeAccountKey() != accountKey
            ) {
                return@launch
            }
            if (recent.isEmpty()) {
                if (includeGroupChat) {
                    groupChatHydratedForSession.set(true)
                }
                return@launch
            }
            // Pass liveEntries = emptyList() here so session.hydrateChatHistory performs the single
            // atomic one-for-one live deduplication pass inside _chat.update (avoiding double
            // consumption of repeated historical IMs within the 120s window).
            val hydrated = ChatHistoryHydrator.hydrate(
                recordsByChannel = recent,
                selfId = selfId,
                knownNames = session.knownNames.value,
                friends = session.friends.value,
                serverDmByPeer = emptyMap(),
                liveEntries = emptyList(),
            )
            if (coroutineContext[Job]?.isActive != true ||
                session.state.value != ConnectionState.CONNECTED ||
                session.selfId != selfId ||
                activeAccountKey() != accountKey
            ) {
                return@launch
            }
            if (hydrated.chatEntries.isNotEmpty()) {
                session.hydrateChatHistory(hydrated.chatEntries)
            }
            if (includeGroupChat && groupChatHydratedForSession.compareAndSet(false, true)) {
                if (hydrated.groupEntries.isNotEmpty()) {
                    session.hydrateGroupChatHistory(hydrated.groupEntries)
                }
            }
        }
    }

    fun setServerDmHistorySyncEnabled(enabled: Boolean) {
        prefs.serverDmHistorySyncEnabled = enabled
        serverDmHistorySyncEnabled.value = enabled
        session.setServerDmSyncEnabled(enabled)
        if (!enabled && chatLogsEnabled.value && session.state.value == ConnectionState.CONNECTED) {
            val selfId = session.selfId
            if (selfId != null) {
                launchLocalChatHistoryHydration(
                    accountKey = activeAccountKey(),
                    legacyAccount = legacyActiveAccountKey(),
                    selfId = selfId,
                    includeGroupChat = !groupChatHydratedForSession.get(),
                )
            }
        }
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

    // ---- On-Device AI Catch-Up Digests & Smart Replies -----------------------------------------

    fun setChatAiDigestEnabled(enabled: Boolean) {
        prefs.chatAiDigestEnabled = enabled
        chatAiDigestEnabled.value = enabled
        if (!enabled) {
            chatIntelligenceController.resetSessionState()
        }
    }

    fun setChatAiSmartReplyEnabled(enabled: Boolean) {
        prefs.chatAiSmartReplyEnabled = enabled
        chatAiSmartReplyEnabled.value = enabled
    }

    fun setChatAiSmartReplyAutoSend(autoSend: Boolean) {
        prefs.chatAiSmartReplyAutoSend = autoSend
        chatAiSmartReplyAutoSend.value = autoSend
    }

    fun setChatAiDigestUnreadThreshold(threshold: Int) {
        val clamped = threshold.coerceIn(
            UnreadSliceCapture.MIN_UNREAD_THRESHOLD,
            UnreadSliceCapture.MAX_UNREAD_THRESHOLD,
        )
        prefs.chatAiDigestUnreadThreshold = clamped
        chatAiDigestUnreadThreshold.value = clamped
    }

    fun setChatAiWifiOnly(wifiOnly: Boolean) {
        prefs.chatAiWifiOnly = wifiOnly
        chatAiWifiOnly.value = wifiOnly
    }

    fun setChatAiThreadOptOut(threadKey: String, optedOut: Boolean) {
        val updated = if (optedOut) {
            chatAiOptOutThreadIds.value + threadKey
        } else {
            chatAiOptOutThreadIds.value - threadKey
        }
        prefs.chatAiOptOutThreadIds = updated
        chatAiOptOutThreadIds.value = updated
        if (optedOut) {
            chatIntelligenceController.cancelThreadJobs(threadKey, clearState = true)
        }
    }

    fun toggleChatAiThreadOptOut(threadKey: String) {
        setChatAiThreadOptOut(threadKey, threadKey !in chatAiOptOutThreadIds.value)
    }

    fun clearAllChatAiThreadOptOuts() {
        prefs.chatAiOptOutThreadIds = emptySet()
        chatAiOptOutThreadIds.value = emptySet()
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
        groupChatHydratedForSession.set(false)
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

    private fun resolveWorldAnimationSourceName(
        src: app.linkpoint.core.scene.SceneStore.WorldAnimationSource,
    ): String? {
        val obj = src.simObject
        if (obj != null) {
            session.objectPropertiesFor(obj.localId, obj.fullId ?: src.sourceId)
                ?.name
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
            var cur: app.linkpoint.core.scene.SimObject = obj
            var hops = 0
            while (cur.parentId != 0L && hops++ < 8) {
                val parent = session.scene.get(cur.parentId) ?: break
                if (parent.isAvatar) break
                cur = parent
            }
            if (cur.localId != obj.localId) {
                session.objectPropertiesFor(cur.localId, cur.fullId)
                    ?.name
                    ?.takeIf { it.isNotBlank() }
                    ?.let { return it }
            }
        }
        return session.objectProperties.value[src.sourceId]?.name?.takeIf { it.isNotBlank() }
    }

    fun setMouselookActive(active: Boolean) {
        if (_aoMouselookActive.value != active) {
            _aoMouselookActive.value = active
        }
    }

    private fun currentAoLocomotion(): AoLocomotionState {
        val loco = session.locomotion.value
        val mouselook = loco.isMouselook || _aoMouselookActive.value
        return if (loco.isMouselook == mouselook) loco else loco.copy(isMouselook = mouselook)
    }

    private fun evaluateAoNow(forceNextStand: Boolean = false) {
        evaluateAoNowInternal(forceNextStand = forceNextStand)
    }

    private fun evaluateAoNowInternal(
        forceNextStand: Boolean = false,
        forceStepDirection: AoStepDirection? = null,
        selectSlot: AoSlot? = null,
        selectAssetId: UUID? = null,
    ) {
        if (session.state.value != ConnectionState.CONNECTED) return
        val hudSources = session.scene.activeHudAnimationSources(session.selfId)
        val hudConflict = hudSources.isNotEmpty()
        val hudSourceName = hudSources.firstOrNull()?.let { hud ->
            hud.attachItemId
                ?.let { session.inventory.value.findItem(it)?.name }
                ?.takeIf { it.isNotBlank() }
                ?: "HUD AO"
        }
        val worldSources = session.scene.activeWorldAnimationSources(session.selfId)
        val worldSourceActive = worldSources.isNotEmpty()
        val worldSourceName = worldSources.firstOrNull()?.let { resolveWorldAnimationSourceName(it) }
        val updates = synchronized(aoLock) {
            if (session.state.value != ConnectionState.CONNECTED) return
            val (pendingUpdates, runtime) = aoController.evaluate(
                profile = aoProfile.value,
                locomotion = currentAoLocomotion(),
                nowMs = System.currentTimeMillis(),
                forceNextStand = forceNextStand,
                hudAoConflictDetected = hudConflict,
                hudAoConflictSourceName = hudSourceName,
                worldAnimationSourceActive = worldSourceActive,
                worldAnimationSourceName = worldSourceName,
                forceStepDirection = forceStepDirection,
                selectSlot = selectSlot,
                selectAssetId = selectAssetId,
            )
            aoRuntime.value = runtime
            pendingUpdates
        }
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
            synchronized(aoLock) {
                aoRuntime.value = AoRuntimeState(
                    enabled = updated.enabled,
                    activeSetId = updated.activeSet().id,
                    activeSetName = updated.activeSet().name,
                )
            }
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

    // ---- Animation Explorer --------------------------------------------------------------------

    private fun clearAoPlayingAssetIfMatched(animationId: UUID) {
        synchronized(aoLock) {
            if (aoController.clearPlayingAsset(animationId)) {
                aoRuntime.value = aoRuntime.value.copy(
                    playingAssetId = null,
                    playingName = null,
                )
            }
        }
    }

    /**
     * Stop a single animation on the self avatar without pausing the client-side AO so unrelated
     * Bento/AO animations and worn attachments keep running.
     */
    fun stopSingleAnimationForExplorer(animationId: UUID): app.linkpoint.core.AvatarHealthActionResult {
        val result = session.stopSingleAnimation(animationId)
        if (result.success) {
            clearAoPlayingAssetIfMatched(animationId)
        }
        return result
    }

    /**
     * Stop a single animation and revoke permissions only for its paired [sourceObjectId], without
     * pausing the client-side AO.
     */
    fun stopAndRevokeAnimationSourceForExplorer(
        animationId: UUID,
        sourceObjectId: UUID?,
    ): app.linkpoint.core.AvatarHealthActionResult {
        val result = session.stopAndRevokeAnimationSource(animationId, sourceObjectId)
        if (result.success) {
            clearAoPlayingAssetIfMatched(animationId)
        }
        return result
    }

    /**
     * Permanently blacklist an offending animation source object (or avatar) in [AssetBlacklistStore].
     */
    fun blacklistAnimationSource(
        sourceObjectId: UUID,
        sourceName: String,
        type: AssetBlacklistType = AssetBlacklistType.OBJECT,
    ): Boolean = derenderPermanent(sourceObjectId, sourceName, type)

    /**
     * Toggle a local-only animation preview on the self avatar using [SceneStore.setLocalPreviewAnimation].
     * Returns `true` if [animationId] is now actively previewing, or `false` if preview was cleared.
     */
    fun toggleLocalPreviewAnimation(animationId: UUID): Boolean {
        val selfId = session.selfId ?: return false
        if (selfId == Messages.NULL_UUID || animationId == Messages.NULL_UUID) {
            return false
        }
        val current = session.scene.localPreviewAnimation(selfId)
        return if (current == animationId) {
            session.scene.clearLocalPreviewAnimation(selfId)
            false
        } else {
            session.scene.setLocalPreviewAnimation(selfId, animationId)
            true
        }
    }

    /** Clear any active local-only animation preview overlay on the self avatar. */
    fun clearLocalPreviewAnimationForSelf() {
        val selfId = session.selfId ?: return
        if (selfId != Messages.NULL_UUID) {
            session.scene.clearLocalPreviewAnimation(selfId)
        }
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
        sitOverrideMode: AoSitOverrideMode? = null,
        yieldToHudAo: Boolean? = null,
        mouselookStandDisable: Boolean? = null,
    ) = updateAoProfile { profile ->
        profile.copy(
            sets = profile.sets.map { set ->
                if (set.id != setId) {
                    set
                } else {
                    var updated = set.copy(
                        sitOverrideMode = sitOverrideMode ?: set.sitOverrideMode,
                        yieldToHudAo = yieldToHudAo ?: set.yieldToHudAo,
                        mouselookStandDisable = mouselookStandDisable ?: set.mouselookStandDisable,
                    )
                    if (standCycleSeconds != null || randomizeStands != null) {
                        val currentStand = updated.slotConfigFor(AoSlot.STAND)
                        updated = updated.withSlotConfig(
                            AoSlot.STAND,
                            currentStand.copy(
                                cycleSeconds = (standCycleSeconds ?: currentStand.cycleSeconds)
                                    .coerceIn(AoSlotConfig.MIN_CYCLE_SECONDS, AoSlotConfig.MAX_CYCLE_SECONDS),
                                randomize = randomizeStands ?: currentStand.randomize,
                            ),
                        )
                    }
                    updated
                }
            },
        )
    }

    fun updateAoSlotConfig(
        setId: String,
        slot: AoSlot,
        cycleEnabled: Boolean? = null,
        randomize: Boolean? = null,
        cycleSeconds: Int? = null,
    ) = updateAoProfile { profile ->
        profile.copy(
            sets = profile.sets.map { set ->
                if (set.id != setId) {
                    set
                } else {
                    val current = set.slotConfigFor(slot)
                    set.withSlotConfig(
                        slot,
                        current.copy(
                            cycleEnabled = cycleEnabled ?: current.cycleEnabled,
                            randomize = randomize ?: current.randomize,
                            cycleSeconds = (cycleSeconds ?: current.cycleSeconds)
                                .coerceIn(AoSlotConfig.MIN_CYCLE_SECONDS, AoSlotConfig.MAX_CYCLE_SECONDS),
                        ),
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

    fun moveAoAnimation(slot: AoSlot, fromIndex: Int, toIndex: Int) = updateAoProfile { profile ->
        val activeId = profile.activeSet().id
        profile.copy(
            sets = profile.sets.map { set ->
                if (set.id == activeId) set.withAnimationMoved(slot, fromIndex, toIndex) else set
            },
        )
    }

    fun stepAoSlotNow(direction: AoStepDirection) {
        if (session.state.value == ConnectionState.CONNECTED && aoProfile.value.enabled) {
            evaluateAoNowInternal(forceStepDirection = direction)
        }
    }

    fun selectAoSlotAnimation(slot: AoSlot, assetId: UUID) {
        val selected = synchronized(aoLock) {
            aoController.selectSlotIndex(aoProfile.value.activeSet(), slot, assetId, System.currentTimeMillis())
        }
        if (selected && session.state.value == ConnectionState.CONNECTED && aoProfile.value.enabled) {
            evaluateAoNowInternal(selectSlot = slot, selectAssetId = assetId)
        }
    }

    internal fun selectedAoIndexForSlot(slot: AoSlot): Int = synchronized(aoLock) {
        aoController.selectedIndexForSlot(slot)
    }

    fun cycleAoStandNow() = stepAoSlotNow(AoStepDirection.NEXT)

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

    @Volatile
    internal var lastAccountCleanupJob: Job? = null

    fun removeSavedAccount(profile: SavedAccountProfile, alsoClearPassword: Boolean = true) {
        if (alsoClearPassword) {
            prefs.clearSavedPassword(profile.gridKey, profile.residentName)
            savedPasswordCount.value = prefs.savedPasswordCount()
        }
        prefs.clearMfaHash(profile.gridKey, profile.residentName)
        val removedScope = prefs.canonicalAccountScope(profile.gridKey, profile.residentName)
        val cleanGrid = profile.gridKey.trim()
        val cleanName = profile.residentName.trim()
        val legacyAccountKey = if (cleanGrid.isNotEmpty() && cleanName.isNotEmpty()) {
            "${cleanGrid}_$cleanName"
        } else {
            null
        }
        val _ = outfitLookbookStore.clearAccount(removedScope)
        val _ = snapshotJournalStore.clearAccount(removedScope)
        val _ = offlineOutboxStore.clearAccount(removedScope)
        lindenLedger.clearAccount(removedScope)
        notecardDraftStore.clearAccount(removedScope)
        scheduleAppSearchClearAccount(removedScope)
        savedAccounts.value = prefs.removeSavedAccount(profile.gridKey, profile.residentName)
        cachedFavoritesRevision.value += 1L
        lastAccountCleanupJob = scope.launch(Dispatchers.IO) {
            chatLogStore.clear(removedScope, legacyAccountKey)
        }
        refreshOutfitLookbookState()
        if (removedScope == activeAccountKey()) {
            clearConnectedOutboxUiState()
            contactSetState.value = ContactSetState.EMPTY
            avatarMarkColors.value = emptyMap()
            aoProfile.value = AoProfile()
            synchronized(aoLock) {
                aoController.reset()
                aoRuntime.value = AoRuntimeState()
            }
            assetBlacklistStore.loadPermanent(
                entries = emptyList(),
                clearTemporary = false,
                selfAvatarId = session.selfId,
            )
        }
    }

    fun clearConnectedOutboxUiState() {
        outboxLoadJob?.cancel()
        outboxLoadJob = null
        outboxSyncJob?.cancel()
        outboxSyncJob = null
        pendingOutboxItems.value = emptyList()
        outboxReviewBannerVisible.value = false
        outboxReviewSheetOpen.value = false
        outboxSyncing.value = false
        outboxSyncNotice.value = null
    }

    internal fun loadPendingOutboxOnConnect(accountScope: String) {
        outboxLoadJob?.cancel()
        outboxLoadJob = scope.launch(Dispatchers.IO) {
            val loaded = when (val result = offlineOutboxStore.recoverInterruptedSyncingItems(accountScope)) {
                is OfflineOutboxLoadResult.Ok -> result.items
                OfflineOutboxLoadResult.EncryptionUnavailable -> emptyList()
            }
            if (session.state.value != ConnectionState.CONNECTED || activeAccountKey() != accountScope) {
                return@launch
            }
            pendingOutboxItems.value = loaded
            outboxReviewBannerVisible.value = loaded.isNotEmpty()
            if (loaded.isEmpty()) {
                outboxReviewSheetOpen.value = false
            }
        }
    }

    fun openOutboxReviewSheet() {
        outboxSyncNotice.value = null
        outboxReviewSheetOpen.value = true
    }

    fun dismissOutboxReviewBanner() {
        outboxReviewBannerVisible.value = false
    }

    fun dismissOutboxReviewSheet() {
        outboxReviewSheetOpen.value = false
    }

    fun clearOutboxSyncNotice() {
        outboxSyncNotice.value = null
    }

    fun discardPendingOutboxItem(itemId: String) {
        val accountScope = activeAccountKey()
        scope.launch(Dispatchers.IO) {
            val _ = offlineOutboxStore.removeItem(accountScope, itemId)
            val remaining = offlineOutboxStore.loadItems(accountScope)
            if (activeAccountKey() == accountScope) {
                pendingOutboxItems.value = remaining
                if (remaining.isEmpty()) {
                    outboxReviewBannerVisible.value = false
                    outboxReviewSheetOpen.value = false
                }
            }
        }
    }

    fun restorePendingOutboxItem(item: OfflineOutboxItem) {
        val accountScope = activeAccountKey()
        if (OfflineOutboxStore.sanitizeScope(item.accountScope) != OfflineOutboxStore.sanitizeScope(accountScope)) {
            return
        }
        scope.launch(Dispatchers.IO) {
            val result = offlineOutboxStore.restoreItem(accountScope, item)
            if (result is OfflineOutboxResult.Ok) {
                val remaining = offlineOutboxStore.loadItems(accountScope)
                if (activeAccountKey() == accountScope) {
                    pendingOutboxItems.value = remaining
                }
            }
        }
    }

    fun updatePendingOutboxImReply(itemId: String, newBody: String): OfflineOutboxResult<OfflineOutboxItem> {
        val accountScope = activeAccountKey()
        val result = offlineOutboxStore.updateImReply(accountScope, itemId, newBody)
        if (result is OfflineOutboxResult.Ok) {
            pendingOutboxItems.value = offlineOutboxStore.loadItems(accountScope)
        }
        return result
    }

    fun updatePendingOutboxNotecard(
        itemId: String,
        title: String,
        description: String,
        bodyText: String,
    ): OfflineOutboxResult<OfflineOutboxItem> {
        val accountScope = activeAccountKey()
        val result = offlineOutboxStore.updateNotecardDraft(accountScope, itemId, title, description, bodyText)
        if (result is OfflineOutboxResult.Ok) {
            pendingOutboxItems.value = offlineOutboxStore.loadItems(accountScope)
        }
        return result
    }

    fun updatePendingOutboxOutfitMode(itemId: String, replace: Boolean): OfflineOutboxResult<OfflineOutboxItem> {
        val accountScope = activeAccountKey()
        val result = offlineOutboxStore.updateOutfitEquipMode(accountScope, itemId, replace)
        if (result is OfflineOutboxResult.Ok) {
            pendingOutboxItems.value = offlineOutboxStore.loadItems(accountScope)
        }
        return result
    }

    fun syncApprovedOutboxItems(
        approvedIds: Set<String>,
        onComplete: ((OfflineOutboxSyncReport) -> Unit)? = null,
    ) {
        if (outboxSyncing.value || approvedIds.isEmpty()) return
        val accountScope = activeAccountKey()
        val gateway = offlineOutboxGatewayOverride ?: createLiveOutboxSyncGateway()
        if (!gateway.isConnected()) return
        outboxSyncJob?.cancel()
        outboxSyncJob = scope.launch(Dispatchers.IO) {
            outboxSyncing.value = true
            outboxSyncNotice.value = null
            try {
                val coordinator = OfflineOutboxSyncCoordinator(
                    store = offlineOutboxStore,
                    gateway = gateway,
                )
                val report = coordinator.syncApproved(
                    accountScope = accountScope,
                    approvedIds = approvedIds,
                    onProgress = { remaining ->
                        if (activeAccountKey() == accountScope) {
                            pendingOutboxItems.value = remaining
                        }
                    },
                )
                val remaining = offlineOutboxStore.loadItems(accountScope)
                if (activeAccountKey() == accountScope) {
                    pendingOutboxItems.value = remaining
                    if (remaining.isEmpty()) {
                        outboxReviewBannerVisible.value = false
                        outboxReviewSheetOpen.value = false
                    }
                    outboxSyncNotice.value = when {
                        report.failedCount > 0 && report.succeededCount > 0 -> {
                            val syncedPart = app.resources.getQuantityString(
                                R.plurals.offline_outbox_sync_notice_partial_synced,
                                report.succeededCount,
                                report.succeededCount,
                            )
                            val failedPart = app.resources.getQuantityString(
                                R.plurals.offline_outbox_sync_notice_partial_failed,
                                report.failedCount,
                                report.failedCount,
                            )
                            app.getString(R.string.offline_outbox_sync_notice_partial, syncedPart, failedPart)
                        }

                        report.failedCount > 0 -> app.resources.getQuantityString(
                            R.plurals.offline_outbox_sync_notice_failed,
                            report.failedCount,
                            report.failedCount,
                        )

                        report.succeededCount > 0 -> app.resources.getQuantityString(
                            R.plurals.offline_outbox_sync_notice_succeeded,
                            report.succeededCount,
                            report.succeededCount,
                        )

                        else -> null
                    }
                }
                onComplete?.invoke(report)
            } finally {
                outboxSyncing.value = false
            }
        }
    }

    private fun createLiveOutboxSyncGateway(): OfflineOutboxSyncGateway = object : OfflineOutboxSyncGateway {
        override fun isConnected(): Boolean = session.state.value == ConnectionState.CONNECTED

        override fun currentAccountScope(): String = activeAccountKey()

        override suspend fun sendInstantMessage(peerId: UUID, messageBody: String, peerDisplayName: String) {
            session.sendInstantMessage(
                toId = peerId,
                text = messageBody,
                peerName = peerDisplayName,
            )
        }

        override suspend fun createNotecard(title: String, description: String, bodyText: String) {
            val inv = session.inventory.value
            val folderId = inv.personalSystemFolderId(7)
                ?: inv.rootId
                ?: throw OfflineOutboxSyncException(OfflineOutboxSyncFailureCode.INVENTORY_NOT_READY)
            val _ = session.createNotecardAsync(
                folderId = folderId,
                name = title,
                bodyText = bodyText,
                description = description,
            )
        }

        override suspend fun wearOutfitFolder(folderId: UUID, replace: Boolean): OutfitActionResult = session.wearOutfitFolderResult(folderId = folderId, replace = replace)
    }

    /**
     * Switch cleanly to a saved alt profile. If currently logged in, logs out first; if a saved
     * Keystore password exists and grid ToS is already accepted, signs right in automatically,
     * otherwise lands on LoginScreen pre-filled for that alt.
     */
    fun switchToSavedAccount(profile: SavedAccountProfile) {
        val previousScope = activeAccountKey()
        val targetScope = prefs.canonicalAccountScope(profile.gridKey, profile.residentName)
        if (previousScope != targetScope) {
            scheduleAppSearchClearAccount(previousScope)
        }
        userWantsConnected = false
        retainedGrid = null
        retainedSecret = ""
        retainedRemember = false
        autoReconnectController.cancel()
        loginJob?.cancel()
        loginJob = null
        loginUi.value = LoginUi.Idle
        if (worldSession.value != null) {
            worldSession.value?.leave()
            worldSession.value = null
            activeWorldGrid = null
        }
        clearSessionTransientState(userInitiated = true)
        if (session.state.value == ConnectionState.DISCONNECTED) {
            retainedGrid = null
            prefs.rememberedName = profile.residentName
            prefs.startLocation = profile.startLocation
            prefs.remember = true
            prefs.gridKey = profile.gridKey
            val pwd = prefs.savedPassword(profile.gridKey, profile.residentName)
            val targetGrid = Grid.byKey(profile.gridKey, customGrids.value)
            if (pwd.isNotEmpty() && prefs.tosAccepted(targetGrid.key)) {
                val _ = syncActiveGridStateInMemory()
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
            } else {
                selectActiveGrid(profile.gridKey)
            }
            return
        }
        // Reflect the target grid immediately, even while the old session is
        // still logging out in the coroutine below; otherwise activeGrid
        // keeps resolving to the previous prefs.gridKey until activateGrid.
        prefs.gridKey = profile.gridKey
        val _ = syncActiveGridStateInMemory()
        scope.launch {
            session.logout()
            stopSessionForegroundService()
            repeat(40) {
                if (session.state.value == ConnectionState.DISCONNECTED) return@repeat
                delay(100L)
            }
            retainedGrid = null
            prefs.gridKey = profile.gridKey
            prefs.rememberedName = profile.residentName
            prefs.startLocation = profile.startLocation
            prefs.remember = true
            val pwd = prefs.savedPassword(profile.gridKey, profile.residentName)
            val targetGrid = Grid.byKey(profile.gridKey, customGrids.value)
            if (pwd.isNotEmpty() && prefs.tosAccepted(targetGrid.key)) {
                val _ = syncActiveGridStateInMemory()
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
            } else {
                activateGrid(profile.gridKey)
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
    suspend fun copyTaskItemToInventory(
        obj: SimObject,
        item: TaskInventoryItem,
    ): TaskItemCopyResult {
        check(session.state.value == ConnectionState.CONNECTED) {
            "Not connected to simulator"
        }
        val destFolderId = session.defaultFolderForAssetType(item.assetType)
        return boxUnpackCoordinator.copySingleTaskItem(
            obj = obj,
            item = item,
            destFolderId = destFolderId,
        )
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
                UiText.PluralResource(R.plurals.unpack_delivered_from, itemCount, from, itemCount)
            } else {
                UiText.PluralResource(R.plurals.unpack_accepted_unconfirmed_from, itemCount, from, itemCount)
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
 * Pure teardown decision for [ViewerHost.onForegroundServiceTimeout], extracted so JVM unit tests
 * can verify partial microphone/media timeouts and full-service stop handling deterministically.
 */
internal data class ForegroundServiceTimeoutActions(
    val stopVoice: Boolean,
    val stopMedia: Boolean,
    val markServiceTimedOut: Boolean,
)

@SuppressLint("InlinedApi")
internal fun resolveForegroundServiceTimeoutActions(
    timedOutFgsTypes: Int,
    serviceStopped: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
): ForegroundServiceTimeoutActions {
    if (serviceStopped) {
        return ForegroundServiceTimeoutActions(
            stopVoice = true,
            stopMedia = true,
            markServiceTimedOut = true,
        )
    }
    val micTimedOut = sdkInt >= Build.VERSION_CODES.R &&
        (timedOutFgsTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0
    val mediaTimedOut = (timedOutFgsTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) != 0
    return ForegroundServiceTimeoutActions(
        stopVoice = micTimedOut,
        stopMedia = mediaTimedOut,
        markServiceTimedOut = false,
    )
}

/**
 * Returns true when [ViewerHost.syncForegroundService] may invoke `app.startForegroundService`:
 * only when [ViewerService] is not already running and the app is [foregroundEligible].
 * Prevents background `ForegroundServiceStartNotAllowedException` restart loops after an OS timeout.
 */
internal fun shouldStartForegroundServiceInSync(
    serviceRunning: Boolean,
    foregroundEligible: Boolean,
): Boolean = !serviceRunning && foregroundEligible

/**
 * Returns true when starting or updating [LocalGridService] via `startForegroundService` is safe:
 * below Android 12 (API 31) background foreground-service starts are allowed, and on Android 12+
 * either the app is in the foreground or [LocalGridService] is already running (safe to update in
 * place while the app is in the background).
 */
internal fun shouldStartLocalGridForegroundService(
    appInForeground: Boolean,
    serviceRunning: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean = sdkInt < Build.VERSION_CODES.S || appInForeground || serviceRunning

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
    sdkInt: Int = Build.VERSION.SDK_INT,
    backgroundStartMessage: String = LOCAL_GRID_BACKGROUND_START_MESSAGE,
    foregroundServiceFailureMessage: String = "Could not start Local Region foreground service",
) {
    if (!shouldStartLocalGridForegroundService(
            appInForeground = appInForeground,
            serviceRunning = serviceRunning,
            sdkInt = sdkInt,
        )
    ) {
        updateStatus(LocalGridStatus.Failed(backgroundStartMessage))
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
        if (sdkInt >= Build.VERSION_CODES.S &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            e is ForegroundServiceStartNotAllowedException
        ) {
            setLocalGridEnabled(currentLocalGridEnabled)
            updateStatus(LocalGridStatus.Failed(backgroundStartMessage))
        } else {
            setLocalGridEnabled(false)
            updateStatus(
                LocalGridStatus.Failed(e.message ?: foregroundServiceFailureMessage),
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
 * Resolves whether [ViewerService] should retain `FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK`,
 * preserving foreground-service continuity across transient background pauses and stream reconnects
 * while [mediaContinuityActive] remains true.
 */
internal fun resolveForegroundServiceMediaActive(
    mediaActive: Boolean,
    mediaContinuityActive: Boolean,
): Boolean = mediaActive || mediaContinuityActive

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

internal fun isKickDisconnect(
    hostLastDisconnectWasKick: Boolean,
    sessionLastDisconnectWasKick: Boolean,
): Boolean = hostLastDisconnectWasKick || sessionLastDisconnectWasKick

internal suspend fun cleanupCancelledReconnectAttempt(
    attemptLoginJob: Job?,
    currentLoginJob: () -> Job?,
    clearLoginJobIfSame: (Job?) -> Unit,
    connectionState: () -> ConnectionState,
    cancelSessionConnection: suspend () -> Unit,
    resetLoginUi: () -> Unit,
): Boolean {
    attemptLoginJob?.cancel()
    val activeLoginJob = currentLoginJob()
    val replacedByNewerLogin = activeLoginJob != null && activeLoginJob !== attemptLoginJob
    if (replacedByNewerLogin || connectionState() == ConnectionState.CONNECTED) {
        return false
    }
    clearLoginJobIfSame(attemptLoginJob)
    cancelSessionConnection()
    resetLoginUi()
    return true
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
    val outcome = try {
        withTimeoutOrNull(timeoutMs) {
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
    } catch (e: CancellationException) {
        if (connectionState.value != ConnectionState.CONNECTED) {
            withContext(NonCancellable) {
                onTimeoutCleanup()
            }
        }
        throw e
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

/**
 * Filters [incoming] before syncing with [VoiceTelecomCoordinator]: returns `null` when
 * Do Not Disturb is active, Incoming Voice Calls alerts are disabled, or [silencedCallId]
 * matches [incoming.callId], so Android Telecom does not ring or cancels an unanswered invite.
 */
internal fun resolveTelecomIncomingCall(
    incoming: app.linkpoint.core.voice.IncomingVoiceCall?,
    doNotDisturb: Boolean,
    notifyIncomingVoiceCalls: Boolean,
    silencedCallId: String?,
): app.linkpoint.core.voice.IncomingVoiceCall? {
    if (!shouldShowIncomingVoiceCallNotification(incoming, doNotDisturb) || !notifyIncomingVoiceCalls) {
        return null
    }
    if (silencedCallId != null && silencedCallId == incoming?.callId) return null
    return incoming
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

internal data class AoSlotCycleScheduleState(
    val connected: Boolean,
    val foregroundCycleEnabled: Boolean,
    val aoEnabled: Boolean,
    val activeSlot: AoSlot,
    val yieldedToHudAo: Boolean = false,
    val mouselookSuppressed: Boolean = false,
    val sitSuppressed: Boolean = false,
    val cycleEnabled: Boolean,
    val slotAnimationCount: Int,
    val cycleSeconds: Int,
) {
    val shouldCycle: Boolean
        get() = connected &&
            foregroundCycleEnabled &&
            aoEnabled &&
            !yieldedToHudAo &&
            !mouselookSuppressed &&
            !sitSuppressed &&
            cycleEnabled &&
            slotAnimationCount >= 2

    val cycleIntervalMs: Long
        get() = cycleSeconds.coerceIn(AoSlotConfig.MIN_CYCLE_SECONDS, AoSlotConfig.MAX_CYCLE_SECONDS) * 1_000L
}

/**
 * Event-driven scheduler for client-side AO per-slot cycling.
 * Suspends with zero wakeups whenever disconnected, backgrounded, AO-disabled, yielded to a worn
 * HUD AO, suppressed in Mouselook, yielded on Sit, or in a slot with cycling disabled or fewer
 * than two animations. When all conditions hold, sleeps for the exact remaining slot cycle
 * duration before invoking [onCycle].
 */
internal suspend fun runAoSlotCycleScheduler(
    connectionState: StateFlow<ConnectionState>,
    powerProfile: StateFlow<BackgroundPowerProfile>,
    aoProfile: StateFlow<AoProfile>,
    locomotion: StateFlow<AoLocomotionState>,
    aoRuntime: StateFlow<AoRuntimeState> = MutableStateFlow(AoRuntimeState()),
    mouselookActive: StateFlow<Boolean> = MutableStateFlow(false),
    remainingDelayMs: (slot: AoSlot, cycleIntervalMs: Long) -> Long = { _, intervalMs -> intervalMs },
    onCycle: () -> Unit,
) {
    val effectiveLocomotion = combine(locomotion, mouselookActive) { loco, mouselook ->
        if (mouselook && !loco.isMouselook) loco.copy(isMouselook = true) else loco
    }
    combine(
        connectionState,
        powerProfile,
        aoProfile,
        effectiveLocomotion,
        aoRuntime,
    ) { conn, power, profile, loco, runtime ->
        val activeSet = profile.activeSet()
        val detectedSlot = loco.detectSlot()
        val (resolvedSlot, candidates) = ClientAoController.resolveFallbackSlotAndCandidates(activeSet, detectedSlot)
        val slotConfig = activeSet.slotConfigFor(resolvedSlot)
        val mouselookSuppressed = detectedSlot == AoSlot.STAND && loco.isMouselook && activeSet.mouselookStandDisable
        val sitMode = activeSet.resolvedSitOverrideMode()
        val sitSuppressed = detectedSlot == AoSlot.SIT && (
            sitMode == AoSitOverrideMode.OFF ||
                (sitMode == AoSitOverrideMode.SMART && runtime.yieldedToFurnitureSit)
            )
        AoSlotCycleScheduleState(
            connected = conn == ConnectionState.CONNECTED,
            foregroundCycleEnabled = power.aoStandCycleEnabled,
            aoEnabled = profile.enabled,
            activeSlot = resolvedSlot,
            yieldedToHudAo = runtime.yieldedToHudAo,
            mouselookSuppressed = mouselookSuppressed,
            sitSuppressed = sitSuppressed,
            cycleEnabled = slotConfig.cycleEnabled,
            slotAnimationCount = candidates.size,
            cycleSeconds = slotConfig.cycleSeconds,
        )
    }
        .distinctUntilChanged()
        .collectLatest { schedule ->
            if (!schedule.shouldCycle) return@collectLatest
            val intervalMs = schedule.cycleIntervalMs
            while (currentCoroutineContext().isActive) {
                val waitMs = remainingDelayMs(schedule.activeSlot, intervalMs).coerceIn(1L, intervalMs)
                delay(waitMs)
                onCycle()
            }
        }
}

/**
 * Backward-compatible delegate to [runAoSlotCycleScheduler].
 */
internal suspend fun runAoStandCycleScheduler(
    connectionState: StateFlow<ConnectionState>,
    powerProfile: StateFlow<BackgroundPowerProfile>,
    aoProfile: StateFlow<AoProfile>,
    locomotion: StateFlow<AoLocomotionState>,
    aoRuntime: StateFlow<AoRuntimeState> = MutableStateFlow(AoRuntimeState()),
    remainingDelayMs: (cycleIntervalMs: Long) -> Long = { it },
    onCycle: () -> Unit,
) = runAoSlotCycleScheduler(
    connectionState = connectionState,
    powerProfile = powerProfile,
    aoProfile = aoProfile,
    locomotion = locomotion,
    aoRuntime = aoRuntime,
    remainingDelayMs = { _, intervalMs -> remainingDelayMs(intervalMs) },
    onCycle = onCycle,
)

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

internal fun shouldClearSessionAudioAndSnoozesOnLogin(
    isAutoReconnect: Boolean,
    sessionChanged: Boolean,
): Boolean = !isAutoReconnect || sessionChanged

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

/**
 * One-shot cross-screen request to switch to the Outfits -> Appearance editor, focus
 * [wearableType], and select layer [itemId] when present.
 */
data class PendingWearableEditRequest(
    val requestId: Long,
    val wearableType: WearableType,
    val itemId: UUID? = null,
)

/**
 * One-shot cross-screen request to switch to the World tab, select the live scene object with
 * [localId] in `BuildStudioSheet`, and open it on [initialTab].
 */
data class PendingBuildStudioEditRequest(
    val requestId: Long,
    val localId: Long,
    val initialTab: BuildStudioTab = BuildStudioTab.OBJECT,
)
