package app.linkpoint.core

import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.scene.AvatarComplexity
import app.linkpoint.core.scene.GLOW_DEFAULT
import app.linkpoint.core.scene.SHADOW_DETAIL_DEFAULT
import java.util.Locale

/**
 * Coarse hardware capability tier used to select safe first-launch fallback defaults
 * without persisting hardware-specific choices into user preferences.
 */
enum class DeviceTier {
    /** Low-RAM, Android Go, <= 4 GiB RAM, <= 192 MiB memory class, <= 256 MiB heap cap, or weak/legacy GPU devices. */
    CONSTRAINED,

    /** Mid-range Android devices with standard memory, heap, and GPU headroom. */
    STANDARD,

    /** Flagship Android devices with >= 8 GiB RAM or Media Performance Class >= 33. */
    HIGH_END,
}

/**
 * Pure-JVM snapshot of Android memory, performance-class, and GPU/API signals probed once at startup.
 */
data class DeviceHardwareProfile(
    val isLowRamDevice: Boolean = false,
    val totalRamBytes: Long = 0L,
    val memoryClassMb: Int = 0,
    val largeMemoryClassMb: Int = 0,
    val maxHeapBytes: Long = 0L,
    val mediaPerformanceClass: Int = 0,
    val glesMajor: Int = 0,
    val glesMinor: Int = 0,
    val vulkanSupported: Boolean = false,
    val vulkanMajor: Int = 0,
    val vulkanMinor: Int = 0,
    val gpuRenderer: String = "",
)

/**
 * Tier-specific fallback defaults for unset preference keys.
 *
 * These values are consulted only when a key is absent from `SharedPreferences`;
 * they are never written to `SharedPreferences` automatically, preserving clean
 * cross-device settings backup and restore.
 */
data class DeviceTierDefaults(
    val tier: DeviceTier,
    val shadowDetail: Int,
    val ssaoQualityKey: String,
    val glowOn: Boolean,
    val dynamicSkyIbl: Boolean,
    val drawDistanceMeters: Float,
    val maxDrawnObjects: Int,
    val vramBudgetMb: Int,
    val maxTextureDimension: Int = DEFAULT_MAX_TEXTURE_DIMENSION,
    val lodFactor: Float,
    val maxAvatarComplexity: Int,
    val antiAliasingModeKey: String = ANTI_ALIASING_FXAA_KEY,
    val shadowResolutionScale: Float,
    val frameRateCapKey: String,
    val predictiveTexturePreloading: Boolean,
    val keepWorldSceneInBackground: Boolean,
    val auroraGodRaysEnabled: Boolean = true,
    val auroraSkyEnabled: Boolean = true,
    val pbrMaterialsEnabled: Boolean = true,
    val crtEffectsEnabled: Boolean,
    val glassEffectsEnabled: Boolean,
    val cacheTotalLimitMb: Int,
    val recommendedGraphicsPresetKey: String,
    val chatLogMaxBytes: Long = DEFAULT_CHAT_LOG_MAX_BYTES,
    val maxChatEntries: Int = DEFAULT_MAX_CHAT_ENTRIES,
    val maxGroupChatEntriesPerSession: Int = DEFAULT_MAX_GROUP_CHAT_ENTRIES_PER_SESSION,
    val maxRetainedGroupChatSessions: Int = DEFAULT_MAX_RETAINED_GROUP_CHAT_SESSIONS,
    val maxRetainedConferenceChatSessions: Int = DEFAULT_MAX_RETAINED_CONFERENCE_CHAT_SESSIONS,
    val maxTotalGroupAndConferenceChatEntries: Int = DEFAULT_MAX_TOTAL_GROUP_AND_CONFERENCE_CHAT_ENTRIES,
    val serverDmInitialPrefetchThreads: Int = STANDARD_SERVER_DM_INITIAL_PREFETCH_THREADS,
    val serverDmPageLimit: Int = STANDARD_SERVER_DM_PAGE_LIMIT,
    val serverDmMaxRetainedPeers: Int = STANDARD_SERVER_DM_MAX_RETAINED_PEERS,
    val serverDmMaxMessagesPerPeer: Int = STANDARD_SERVER_DM_MAX_MESSAGES_PER_PEER,
    val serverDmMaxTotalMessages: Int = STANDARD_SERVER_DM_MAX_TOTAL_MESSAGES,
    val inventoryAutoCrawlAllFolders: Boolean,
    val inventoryMaxLoadedItems: Int,
    val inventoryMaxLoadedFolders: Int,
    val inventoryMaxKnownIds: Int,
    val maxFilamentLocalLights: Int = DEFAULT_STANDARD_FILAMENT_LOCAL_LIGHTS,
    val maxGlesLocalLights: Int = DEFAULT_STANDARD_GLES_LOCAL_LIGHTS,
    val maxParticles: Int = DEFAULT_STANDARD_MAX_PARTICLES,
    val maxWeatherDrops: Int = DEFAULT_STANDARD_MAX_WEATHER_DROPS,
    val mapBlocksCacheCap: Int = DEFAULT_MAP_BLOCKS_CACHE_CAP,
    val mapItemsCacheCap: Int = DEFAULT_MAP_ITEMS_CACHE_CAP,
    val taskInventoryCacheCap: Int = DEFAULT_TASK_INVENTORY_CACHE_CAP,
    val groupRosterCacheGroupsCap: Int = DEFAULT_GROUP_ROSTER_CACHE_GROUPS_CAP,
    val groupRosterMaxMembersPerGroup: Int = DEFAULT_GROUP_ROSTER_MAX_MEMBERS_PER_GROUP,
    val groupRosterInitialNameLookupCap: Int = DEFAULT_GROUP_ROSTER_INITIAL_NAME_LOOKUP_CAP,
    val groupSessionRosterGroupsCap: Int = DEFAULT_GROUP_SESSION_ROSTER_GROUPS_CAP,
    val groupSessionRosterMaxParticipantsPerGroup: Int = DEFAULT_GROUP_SESSION_ROSTER_MAX_PARTICIPANTS_PER_GROUP,
    val groupLandAccountingCacheGroupsCap: Int = DEFAULT_GROUP_LAND_ACCOUNTING_CACHE_GROUPS_CAP,
    val avatarGroupsCacheCap: Int = DEFAULT_AVATAR_GROUPS_CACHE_CAP,
    val experienceSummaryCacheCap: Int = DEFAULT_EXPERIENCE_SUMMARY_CACHE_CAP,
    val groupProfilesCacheCap: Int = DEFAULT_GROUP_PROFILES_CACHE_CAP,
    val groupTitlesCacheCap: Int = DEFAULT_GROUP_TITLES_CACHE_CAP,
    val groupNoticeSummariesCacheCap: Int = DEFAULT_GROUP_NOTICE_SUMMARIES_CACHE_CAP,
    val scriptRunningStatesCacheCap: Int = DEFAULT_SCRIPT_RUNNING_STATES_CACHE_CAP,
    val areaSearchPrefetchMaxRequests: Int = DEFAULT_AREA_SEARCH_PREFETCH_MAX_REQUESTS,
    val worldMapTileBitmapCacheEntries: Int = DEFAULT_WORLD_MAP_TILE_BITMAP_CACHE_ENTRIES,
    val worldMapRenderHalfSpan: Int = DEFAULT_WORLD_MAP_RENDER_HALF_SPAN,
    val maxWebViewProfiles: Int = STANDARD_MAX_WEBVIEW_PROFILES,
    val maxTranslationModels: Int = STANDARD_MAX_TRANSLATION_MODELS,
    val minFreeDiskForModelDownloadMb: Int = STANDARD_MIN_FREE_DISK_FOR_MODEL_DOWNLOAD_MB,
    val maxLiveTranslators: Int = STANDARD_MAX_LIVE_TRANSLATORS,
    val translationCacheMaxEntries: Int = STANDARD_TRANSLATION_CACHE_MAX_ENTRIES,
    val maxTranslationMessageStates: Int = DEFAULT_MAX_TRANSLATION_MESSAGE_STATES,
    val allowHiRes2kSnapshot: Boolean = true,
    val panoramaFaceSizePx: Int = DEFAULT_PANORAMA_FACE_SIZE_PX,
    val panoramaOutputWidth: Int = DEFAULT_PANORAMA_OUTPUT_WIDTH,
    val panoramaOutputHeight: Int = DEFAULT_PANORAMA_OUTPUT_HEIGHT,
    val maxVideoPresetKey: String = DEFAULT_MAX_VIDEO_PRESET_KEY,
    val videoMaxFps: Int = DEFAULT_VIDEO_MAX_FPS,
    val videoMaxDurationMs: Long = STANDARD_VIDEO_MAX_DURATION_MS,
    val videoMaxTempFileBytes: Long = STANDARD_VIDEO_MAX_TEMP_FILE_BYTES,
    val videoMinFreeDiskMb: Int = DEFAULT_VIDEO_MIN_FREE_DISK_MB,
    val maxMediaTextureDimension: Int = STANDARD_MAX_MEDIA_TEXTURE_DIMENSION,
    val mediaFrameQueueMaxBytes: Long = STANDARD_MEDIA_FRAME_QUEUE_MAX_BYTES,
    val bugReportsMaxBytes: Long = DEFAULT_BUG_REPORTS_MAX_BYTES,
    val inboundShareBatchMaxBytes: Long = DEFAULT_INBOUND_SHARE_BATCH_MAX_BYTES,
    val filamatCacheMaxBytes: Long = DEFAULT_FILAMAT_CACHE_MAX_BYTES,
    val outfitLookbookMaxBytes: Long = DEFAULT_OUTFIT_LOOKBOOK_MAX_BYTES,
    val outfitLookbookMaxFilesPerAccount: Int = DEFAULT_OUTFIT_LOOKBOOK_MAX_FILES_PER_ACCOUNT,
    val chatLogGlobalMaxBytes: Long = DEFAULT_CHAT_LOG_GLOBAL_MAX_BYTES,
    val systemSearchIndexingEnabled: Boolean = true,
    val appSearchMaxLandmarks: Int = STANDARD_APPSEARCH_MAX_LANDMARKS,
    val appSearchMaxFriends: Int = STANDARD_APPSEARCH_MAX_FRIENDS,
    val chatAiNativeMlKitEnabled: Boolean = true,
    val chatAiMaxTrackedThreads: Int = STANDARD_CHAT_AI_MAX_TRACKED_THREADS,
) {
    companion object {
        private const val SSAO_OFF_KEY = "off"
        private const val SSAO_MEDIUM_KEY = "medium"
        private const val ANTI_ALIASING_NONE_KEY = "none"
        private const val ANTI_ALIASING_FXAA_KEY = "fxaa"
        private const val DEFAULT_DRAW_DISTANCE_METERS = 128f
        private const val DEFAULT_DRAWN_OBJECTS = 1000
        private const val DEFAULT_VRAM_BUDGET_MB = 256
        private const val DEFAULT_MAX_TEXTURE_DIMENSION = 512
        private const val CONSTRAINED_MAX_TEXTURE_DIMENSION = 256
        private const val DEFAULT_LOD_FACTOR = 1.25f
        private const val DEFAULT_SHADOW_RESOLUTION_SCALE = 1.0f
        private const val FRAME_RATE_CAP_30_KEY = "30"
        private const val FRAME_RATE_CAP_AUTO_KEY = "auto"
        private const val DEFAULT_CONSTRAINED_FILAMENT_LOCAL_LIGHTS = 6
        private const val DEFAULT_CONSTRAINED_GLES_LOCAL_LIGHTS = 2
        private const val DEFAULT_CONSTRAINED_MAX_PARTICLES = 256
        private const val DEFAULT_CONSTRAINED_MAX_WEATHER_DROPS = 256
        private const val DEFAULT_STANDARD_FILAMENT_LOCAL_LIGHTS = 16
        private const val DEFAULT_STANDARD_GLES_LOCAL_LIGHTS = 6
        private const val DEFAULT_STANDARD_MAX_PARTICLES = 1024
        private const val DEFAULT_STANDARD_MAX_WEATHER_DROPS = 640
        private const val DEFAULT_HIGH_END_FILAMENT_LOCAL_LIGHTS = 24
        private const val DEFAULT_HIGH_END_GLES_LOCAL_LIGHTS = 8
        private const val DEFAULT_HIGH_END_MAX_PARTICLES = 1536
        private const val DEFAULT_HIGH_END_MAX_WEATHER_DROPS = 1024
        const val DEFAULT_MAP_BLOCKS_CACHE_CAP = 512
        const val DEFAULT_MAP_ITEMS_CACHE_CAP = 128
        const val DEFAULT_TASK_INVENTORY_CACHE_CAP = 64
        const val CONSTRAINED_GROUP_ROSTER_CACHE_GROUPS_CAP = 2
        const val DEFAULT_GROUP_ROSTER_CACHE_GROUPS_CAP = 4
        const val HIGH_END_GROUP_ROSTER_CACHE_GROUPS_CAP = 8
        const val CONSTRAINED_GROUP_ROSTER_MAX_MEMBERS_PER_GROUP = 1_000
        const val DEFAULT_GROUP_ROSTER_MAX_MEMBERS_PER_GROUP = 2_500
        const val HIGH_END_GROUP_ROSTER_MAX_MEMBERS_PER_GROUP = 5_000
        const val DEFAULT_GROUP_ROSTER_INITIAL_NAME_LOOKUP_CAP = 50
        const val CONSTRAINED_GROUP_SESSION_ROSTER_GROUPS_CAP = 4
        const val DEFAULT_GROUP_SESSION_ROSTER_GROUPS_CAP = 8
        const val HIGH_END_GROUP_SESSION_ROSTER_GROUPS_CAP = 16
        const val CONSTRAINED_GROUP_SESSION_ROSTER_MAX_PARTICIPANTS_PER_GROUP = 250
        const val DEFAULT_GROUP_SESSION_ROSTER_MAX_PARTICIPANTS_PER_GROUP = 500
        const val HIGH_END_GROUP_SESSION_ROSTER_MAX_PARTICIPANTS_PER_GROUP = 1_000
        const val CONSTRAINED_GROUP_LAND_ACCOUNTING_CACHE_GROUPS_CAP = 2
        const val DEFAULT_GROUP_LAND_ACCOUNTING_CACHE_GROUPS_CAP = 4
        const val HIGH_END_GROUP_LAND_ACCOUNTING_CACHE_GROUPS_CAP = 8
        const val CONSTRAINED_AVATAR_GROUPS_CACHE_CAP = 32
        const val DEFAULT_AVATAR_GROUPS_CACHE_CAP = 64
        const val HIGH_END_AVATAR_GROUPS_CACHE_CAP = 128
        const val CONSTRAINED_EXPERIENCE_SUMMARY_CACHE_CAP = 32
        const val DEFAULT_EXPERIENCE_SUMMARY_CACHE_CAP = 64
        const val HIGH_END_EXPERIENCE_SUMMARY_CACHE_CAP = 128
        const val CONSTRAINED_GROUP_PROFILES_CACHE_CAP = 16
        const val DEFAULT_GROUP_PROFILES_CACHE_CAP = 32
        const val HIGH_END_GROUP_PROFILES_CACHE_CAP = 64
        const val CONSTRAINED_GROUP_TITLES_CACHE_CAP = 16
        const val DEFAULT_GROUP_TITLES_CACHE_CAP = 32
        const val HIGH_END_GROUP_TITLES_CACHE_CAP = 64
        const val CONSTRAINED_GROUP_NOTICE_SUMMARIES_CACHE_CAP = 8
        const val DEFAULT_GROUP_NOTICE_SUMMARIES_CACHE_CAP = 16
        const val HIGH_END_GROUP_NOTICE_SUMMARIES_CACHE_CAP = 32
        const val CONSTRAINED_SCRIPT_RUNNING_STATES_CACHE_CAP = 64
        const val DEFAULT_SCRIPT_RUNNING_STATES_CACHE_CAP = 128
        const val HIGH_END_SCRIPT_RUNNING_STATES_CACHE_CAP = 256
        const val DEFAULT_AREA_SEARCH_PREFETCH_MAX_REQUESTS = 160
        const val DEFAULT_WORLD_MAP_TILE_BITMAP_CACHE_ENTRIES = 64
        const val DEFAULT_WORLD_MAP_RENDER_HALF_SPAN = 12
        const val CONSTRAINED_CHAT_LOG_MAX_BYTES: Long = 1L * 1024L * 1024L
        const val DEFAULT_CHAT_LOG_MAX_BYTES: Long = 4L * 1024L * 1024L
        const val CONSTRAINED_CHAT_LOG_GLOBAL_MAX_BYTES: Long = 4L * 1024L * 1024L
        const val DEFAULT_CHAT_LOG_GLOBAL_MAX_BYTES: Long = 16L * 1024L * 1024L
        const val CONSTRAINED_BUG_REPORTS_MAX_BYTES: Long = 4L * 1024L * 1024L
        const val DEFAULT_BUG_REPORTS_MAX_BYTES: Long = 20L * 1024L * 1024L
        const val CONSTRAINED_INBOUND_SHARE_BATCH_MAX_BYTES: Long = 40L * 1024L * 1024L
        const val DEFAULT_INBOUND_SHARE_BATCH_MAX_BYTES: Long = 100L * 1024L * 1024L
        const val CONSTRAINED_FILAMAT_CACHE_MAX_BYTES: Long = 6L * 1024L * 1024L
        const val DEFAULT_FILAMAT_CACHE_MAX_BYTES: Long = 16L * 1024L * 1024L
        const val CONSTRAINED_OUTFIT_LOOKBOOK_MAX_BYTES: Long = 4L * 1024L * 1024L
        const val DEFAULT_OUTFIT_LOOKBOOK_MAX_BYTES: Long = 16L * 1024L * 1024L
        const val CONSTRAINED_OUTFIT_LOOKBOOK_MAX_FILES_PER_ACCOUNT: Int = 64
        const val DEFAULT_OUTFIT_LOOKBOOK_MAX_FILES_PER_ACCOUNT: Int = 128
        const val CONSTRAINED_MAX_CHAT_ENTRIES: Int = 300
        const val DEFAULT_MAX_CHAT_ENTRIES: Int = 1_000
        const val CONSTRAINED_MAX_GROUP_CHAT_ENTRIES_PER_SESSION: Int = 150
        const val DEFAULT_MAX_GROUP_CHAT_ENTRIES_PER_SESSION: Int = 500
        const val CONSTRAINED_MAX_RETAINED_GROUP_CHAT_SESSIONS: Int = 8
        const val DEFAULT_MAX_RETAINED_GROUP_CHAT_SESSIONS: Int = 16
        const val CONSTRAINED_MAX_RETAINED_CONFERENCE_CHAT_SESSIONS: Int = 4
        const val DEFAULT_MAX_RETAINED_CONFERENCE_CHAT_SESSIONS: Int = 8
        const val CONSTRAINED_MAX_TOTAL_GROUP_AND_CONFERENCE_CHAT_ENTRIES: Int = 1_000
        const val DEFAULT_MAX_TOTAL_GROUP_AND_CONFERENCE_CHAT_ENTRIES: Int = 4_000
        const val CONSTRAINED_SERVER_DM_INITIAL_PREFETCH_THREADS: Int = 4
        const val STANDARD_SERVER_DM_INITIAL_PREFETCH_THREADS: Int = 20
        const val HIGH_END_SERVER_DM_INITIAL_PREFETCH_THREADS: Int = 20
        const val CONSTRAINED_SERVER_DM_PAGE_LIMIT: Int = 30
        const val STANDARD_SERVER_DM_PAGE_LIMIT: Int = 100
        const val HIGH_END_SERVER_DM_PAGE_LIMIT: Int = 100
        const val CONSTRAINED_SERVER_DM_MAX_RETAINED_PEERS: Int = 8
        const val STANDARD_SERVER_DM_MAX_RETAINED_PEERS: Int = 24
        const val HIGH_END_SERVER_DM_MAX_RETAINED_PEERS: Int = 48
        const val CONSTRAINED_SERVER_DM_MAX_MESSAGES_PER_PEER: Int = 60
        const val STANDARD_SERVER_DM_MAX_MESSAGES_PER_PEER: Int = 200
        const val HIGH_END_SERVER_DM_MAX_MESSAGES_PER_PEER: Int = 400
        const val CONSTRAINED_SERVER_DM_MAX_TOTAL_MESSAGES: Int = 300
        const val STANDARD_SERVER_DM_MAX_TOTAL_MESSAGES: Int = 2_000
        const val HIGH_END_SERVER_DM_MAX_TOTAL_MESSAGES: Int = 4_000
        const val CONSTRAINED_INVENTORY_MAX_LOADED_ITEMS = 5_000
        const val CONSTRAINED_INVENTORY_MAX_LOADED_FOLDERS = 128
        const val CONSTRAINED_INVENTORY_MAX_KNOWN_IDS = 4_096
        const val STANDARD_INVENTORY_MAX_LOADED_ITEMS = 75_000
        const val STANDARD_INVENTORY_MAX_LOADED_FOLDERS = 10_000
        const val STANDARD_INVENTORY_MAX_KNOWN_IDS = 32_768
        const val HIGH_END_INVENTORY_MAX_LOADED_ITEMS = 200_000
        const val HIGH_END_INVENTORY_MAX_LOADED_FOLDERS = 25_000
        const val HIGH_END_INVENTORY_MAX_KNOWN_IDS = 65_536
        const val CONSTRAINED_MAX_WEBVIEW_PROFILES = 2
        const val STANDARD_MAX_WEBVIEW_PROFILES = 4
        const val HIGH_END_MAX_WEBVIEW_PROFILES = 8
        const val CONSTRAINED_MAX_TRANSLATION_MODELS = 3
        const val STANDARD_MAX_TRANSLATION_MODELS = 8
        const val HIGH_END_MAX_TRANSLATION_MODELS = 16
        const val CONSTRAINED_MIN_FREE_DISK_FOR_MODEL_DOWNLOAD_MB = 512
        const val STANDARD_MIN_FREE_DISK_FOR_MODEL_DOWNLOAD_MB = 256
        const val HIGH_END_MIN_FREE_DISK_FOR_MODEL_DOWNLOAD_MB = 128
        const val CONSTRAINED_MAX_LIVE_TRANSLATORS = 2
        const val STANDARD_MAX_LIVE_TRANSLATORS = 4
        const val HIGH_END_MAX_LIVE_TRANSLATORS = 6
        const val CONSTRAINED_TRANSLATION_CACHE_MAX_ENTRIES = 64
        const val STANDARD_TRANSLATION_CACHE_MAX_ENTRIES = 128
        const val HIGH_END_TRANSLATION_CACHE_MAX_ENTRIES = 256
        const val CONSTRAINED_MAX_TRANSLATION_MESSAGE_STATES = CONSTRAINED_MAX_CHAT_ENTRIES
        const val DEFAULT_MAX_TRANSLATION_MESSAGE_STATES = DEFAULT_MAX_CHAT_ENTRIES
        const val CONSTRAINED_PANORAMA_FACE_SIZE_PX = 256
        const val DEFAULT_PANORAMA_FACE_SIZE_PX = 512
        const val CONSTRAINED_PANORAMA_OUTPUT_WIDTH = 1024
        const val CONSTRAINED_PANORAMA_OUTPUT_HEIGHT = 512
        const val DEFAULT_PANORAMA_OUTPUT_WIDTH = 2048
        const val DEFAULT_PANORAMA_OUTPUT_HEIGHT = 1024
        const val CONSTRAINED_MAX_VIDEO_PRESET_KEY = "480p"
        const val DEFAULT_MAX_VIDEO_PRESET_KEY = "1080p"
        const val CONSTRAINED_VIDEO_MAX_FPS = 24
        const val DEFAULT_VIDEO_MAX_FPS = 30
        const val CONSTRAINED_VIDEO_MAX_DURATION_MS: Long = 60_000L
        const val STANDARD_VIDEO_MAX_DURATION_MS: Long = 180_000L
        const val HIGH_END_VIDEO_MAX_DURATION_MS: Long = 300_000L
        const val CONSTRAINED_VIDEO_MAX_TEMP_FILE_BYTES: Long = 64L * 1024L * 1024L
        const val STANDARD_VIDEO_MAX_TEMP_FILE_BYTES: Long = 256L * 1024L * 1024L
        const val HIGH_END_VIDEO_MAX_TEMP_FILE_BYTES: Long = 512L * 1024L * 1024L
        const val DEFAULT_VIDEO_MIN_FREE_DISK_MB = 256
        const val STANDARD_MAX_MEDIA_TEXTURE_DIMENSION = 1024
        const val HIGH_END_MAX_MEDIA_TEXTURE_DIMENSION = 2048
        const val CONSTRAINED_MEDIA_FRAME_QUEUE_MAX_BYTES: Long = 4L * 1024L * 1024L
        const val STANDARD_MEDIA_FRAME_QUEUE_MAX_BYTES: Long = 16L * 1024L * 1024L
        const val HIGH_END_MEDIA_FRAME_QUEUE_MAX_BYTES: Long = 32L * 1024L * 1024L
        const val CONSTRAINED_APPSEARCH_MAX_LANDMARKS: Int = 64
        const val STANDARD_APPSEARCH_MAX_LANDMARKS: Int = 128
        const val HIGH_END_APPSEARCH_MAX_LANDMARKS: Int = 256
        const val CONSTRAINED_APPSEARCH_MAX_FRIENDS: Int = 64
        const val STANDARD_APPSEARCH_MAX_FRIENDS: Int = 256
        const val HIGH_END_APPSEARCH_MAX_FRIENDS: Int = 512
        const val CONSTRAINED_CHAT_AI_MAX_TRACKED_THREADS: Int = 8
        const val STANDARD_CHAT_AI_MAX_TRACKED_THREADS: Int = 24
        const val HIGH_END_CHAT_AI_MAX_TRACKED_THREADS: Int = 48

        val CONSTRAINED: DeviceTierDefaults = DeviceTierDefaults(
            tier = DeviceTier.CONSTRAINED,
            shadowDetail = 0,
            ssaoQualityKey = SSAO_OFF_KEY,
            glowOn = false,
            dynamicSkyIbl = false,
            drawDistanceMeters = 64f,
            maxDrawnObjects = 350,
            vramBudgetMb = 64,
            maxTextureDimension = CONSTRAINED_MAX_TEXTURE_DIMENSION,
            lodFactor = 0.75f,
            maxAvatarComplexity = 35_000,
            antiAliasingModeKey = ANTI_ALIASING_NONE_KEY,
            shadowResolutionScale = 0.5f,
            frameRateCapKey = FRAME_RATE_CAP_30_KEY,
            predictiveTexturePreloading = false,
            keepWorldSceneInBackground = false,
            auroraGodRaysEnabled = false,
            auroraSkyEnabled = false,
            pbrMaterialsEnabled = false,
            crtEffectsEnabled = false,
            glassEffectsEnabled = false,
            cacheTotalLimitMb = 512,
            recommendedGraphicsPresetKey = "low",
            chatLogMaxBytes = CONSTRAINED_CHAT_LOG_MAX_BYTES,
            maxChatEntries = CONSTRAINED_MAX_CHAT_ENTRIES,
            maxGroupChatEntriesPerSession = CONSTRAINED_MAX_GROUP_CHAT_ENTRIES_PER_SESSION,
            maxRetainedGroupChatSessions = CONSTRAINED_MAX_RETAINED_GROUP_CHAT_SESSIONS,
            maxRetainedConferenceChatSessions = CONSTRAINED_MAX_RETAINED_CONFERENCE_CHAT_SESSIONS,
            maxTotalGroupAndConferenceChatEntries = CONSTRAINED_MAX_TOTAL_GROUP_AND_CONFERENCE_CHAT_ENTRIES,
            serverDmInitialPrefetchThreads = CONSTRAINED_SERVER_DM_INITIAL_PREFETCH_THREADS,
            serverDmPageLimit = CONSTRAINED_SERVER_DM_PAGE_LIMIT,
            serverDmMaxRetainedPeers = CONSTRAINED_SERVER_DM_MAX_RETAINED_PEERS,
            serverDmMaxMessagesPerPeer = CONSTRAINED_SERVER_DM_MAX_MESSAGES_PER_PEER,
            serverDmMaxTotalMessages = CONSTRAINED_SERVER_DM_MAX_TOTAL_MESSAGES,
            inventoryAutoCrawlAllFolders = false,
            inventoryMaxLoadedItems = CONSTRAINED_INVENTORY_MAX_LOADED_ITEMS,
            inventoryMaxLoadedFolders = CONSTRAINED_INVENTORY_MAX_LOADED_FOLDERS,
            inventoryMaxKnownIds = CONSTRAINED_INVENTORY_MAX_KNOWN_IDS,
            maxFilamentLocalLights = DEFAULT_CONSTRAINED_FILAMENT_LOCAL_LIGHTS,
            maxGlesLocalLights = DEFAULT_CONSTRAINED_GLES_LOCAL_LIGHTS,
            maxParticles = DEFAULT_CONSTRAINED_MAX_PARTICLES,
            maxWeatherDrops = DEFAULT_CONSTRAINED_MAX_WEATHER_DROPS,
            mapBlocksCacheCap = 128,
            mapItemsCacheCap = 32,
            taskInventoryCacheCap = 16,
            groupRosterCacheGroupsCap = CONSTRAINED_GROUP_ROSTER_CACHE_GROUPS_CAP,
            groupRosterMaxMembersPerGroup = CONSTRAINED_GROUP_ROSTER_MAX_MEMBERS_PER_GROUP,
            groupRosterInitialNameLookupCap = DEFAULT_GROUP_ROSTER_INITIAL_NAME_LOOKUP_CAP,
            groupSessionRosterGroupsCap = CONSTRAINED_GROUP_SESSION_ROSTER_GROUPS_CAP,
            groupSessionRosterMaxParticipantsPerGroup = CONSTRAINED_GROUP_SESSION_ROSTER_MAX_PARTICIPANTS_PER_GROUP,
            groupLandAccountingCacheGroupsCap = CONSTRAINED_GROUP_LAND_ACCOUNTING_CACHE_GROUPS_CAP,
            avatarGroupsCacheCap = CONSTRAINED_AVATAR_GROUPS_CACHE_CAP,
            experienceSummaryCacheCap = CONSTRAINED_EXPERIENCE_SUMMARY_CACHE_CAP,
            groupProfilesCacheCap = CONSTRAINED_GROUP_PROFILES_CACHE_CAP,
            groupTitlesCacheCap = CONSTRAINED_GROUP_TITLES_CACHE_CAP,
            groupNoticeSummariesCacheCap = CONSTRAINED_GROUP_NOTICE_SUMMARIES_CACHE_CAP,
            scriptRunningStatesCacheCap = CONSTRAINED_SCRIPT_RUNNING_STATES_CACHE_CAP,
            areaSearchPrefetchMaxRequests = 48,
            worldMapTileBitmapCacheEntries = 24,
            worldMapRenderHalfSpan = 6,
            maxWebViewProfiles = CONSTRAINED_MAX_WEBVIEW_PROFILES,
            maxTranslationModels = CONSTRAINED_MAX_TRANSLATION_MODELS,
            minFreeDiskForModelDownloadMb = CONSTRAINED_MIN_FREE_DISK_FOR_MODEL_DOWNLOAD_MB,
            maxLiveTranslators = CONSTRAINED_MAX_LIVE_TRANSLATORS,
            translationCacheMaxEntries = CONSTRAINED_TRANSLATION_CACHE_MAX_ENTRIES,
            maxTranslationMessageStates = CONSTRAINED_MAX_TRANSLATION_MESSAGE_STATES,
            allowHiRes2kSnapshot = false,
            panoramaFaceSizePx = CONSTRAINED_PANORAMA_FACE_SIZE_PX,
            panoramaOutputWidth = CONSTRAINED_PANORAMA_OUTPUT_WIDTH,
            panoramaOutputHeight = CONSTRAINED_PANORAMA_OUTPUT_HEIGHT,
            maxVideoPresetKey = CONSTRAINED_MAX_VIDEO_PRESET_KEY,
            videoMaxFps = CONSTRAINED_VIDEO_MAX_FPS,
            videoMaxDurationMs = CONSTRAINED_VIDEO_MAX_DURATION_MS,
            videoMaxTempFileBytes = CONSTRAINED_VIDEO_MAX_TEMP_FILE_BYTES,
            videoMinFreeDiskMb = DEFAULT_VIDEO_MIN_FREE_DISK_MB,
            maxMediaTextureDimension = CONSTRAINED_MAX_TEXTURE_DIMENSION,
            mediaFrameQueueMaxBytes = CONSTRAINED_MEDIA_FRAME_QUEUE_MAX_BYTES,
            bugReportsMaxBytes = CONSTRAINED_BUG_REPORTS_MAX_BYTES,
            inboundShareBatchMaxBytes = CONSTRAINED_INBOUND_SHARE_BATCH_MAX_BYTES,
            filamatCacheMaxBytes = CONSTRAINED_FILAMAT_CACHE_MAX_BYTES,
            outfitLookbookMaxBytes = CONSTRAINED_OUTFIT_LOOKBOOK_MAX_BYTES,
            outfitLookbookMaxFilesPerAccount = CONSTRAINED_OUTFIT_LOOKBOOK_MAX_FILES_PER_ACCOUNT,
            chatLogGlobalMaxBytes = CONSTRAINED_CHAT_LOG_GLOBAL_MAX_BYTES,
            systemSearchIndexingEnabled = false,
            appSearchMaxLandmarks = CONSTRAINED_APPSEARCH_MAX_LANDMARKS,
            appSearchMaxFriends = CONSTRAINED_APPSEARCH_MAX_FRIENDS,
            chatAiNativeMlKitEnabled = false,
            chatAiMaxTrackedThreads = CONSTRAINED_CHAT_AI_MAX_TRACKED_THREADS,
        )

        val STANDARD: DeviceTierDefaults = DeviceTierDefaults(
            tier = DeviceTier.STANDARD,
            shadowDetail = 1,
            ssaoQualityKey = SSAO_MEDIUM_KEY,
            glowOn = GLOW_DEFAULT,
            dynamicSkyIbl = true,
            drawDistanceMeters = DEFAULT_DRAW_DISTANCE_METERS,
            maxDrawnObjects = DEFAULT_DRAWN_OBJECTS,
            vramBudgetMb = DEFAULT_VRAM_BUDGET_MB,
            maxTextureDimension = DEFAULT_MAX_TEXTURE_DIMENSION,
            lodFactor = DEFAULT_LOD_FACTOR,
            maxAvatarComplexity = AvatarComplexity.DEFAULT_MAX_COMPLEXITY,
            shadowResolutionScale = 0.75f,
            frameRateCapKey = FRAME_RATE_CAP_AUTO_KEY,
            predictiveTexturePreloading = true,
            keepWorldSceneInBackground = true,
            pbrMaterialsEnabled = true,
            crtEffectsEnabled = true,
            glassEffectsEnabled = true,
            cacheTotalLimitMb = AssetCacheManager.DEFAULT_TOTAL_CACHE_MB,
            recommendedGraphicsPresetKey = "mid",
            chatLogMaxBytes = DEFAULT_CHAT_LOG_MAX_BYTES,
            maxChatEntries = DEFAULT_MAX_CHAT_ENTRIES,
            maxGroupChatEntriesPerSession = DEFAULT_MAX_GROUP_CHAT_ENTRIES_PER_SESSION,
            maxRetainedGroupChatSessions = DEFAULT_MAX_RETAINED_GROUP_CHAT_SESSIONS,
            maxRetainedConferenceChatSessions = DEFAULT_MAX_RETAINED_CONFERENCE_CHAT_SESSIONS,
            maxTotalGroupAndConferenceChatEntries = DEFAULT_MAX_TOTAL_GROUP_AND_CONFERENCE_CHAT_ENTRIES,
            serverDmInitialPrefetchThreads = STANDARD_SERVER_DM_INITIAL_PREFETCH_THREADS,
            serverDmPageLimit = STANDARD_SERVER_DM_PAGE_LIMIT,
            serverDmMaxRetainedPeers = STANDARD_SERVER_DM_MAX_RETAINED_PEERS,
            serverDmMaxMessagesPerPeer = STANDARD_SERVER_DM_MAX_MESSAGES_PER_PEER,
            serverDmMaxTotalMessages = STANDARD_SERVER_DM_MAX_TOTAL_MESSAGES,
            inventoryAutoCrawlAllFolders = true,
            inventoryMaxLoadedItems = STANDARD_INVENTORY_MAX_LOADED_ITEMS,
            inventoryMaxLoadedFolders = STANDARD_INVENTORY_MAX_LOADED_FOLDERS,
            inventoryMaxKnownIds = STANDARD_INVENTORY_MAX_KNOWN_IDS,
            maxFilamentLocalLights = DEFAULT_STANDARD_FILAMENT_LOCAL_LIGHTS,
            maxGlesLocalLights = DEFAULT_STANDARD_GLES_LOCAL_LIGHTS,
            maxParticles = DEFAULT_STANDARD_MAX_PARTICLES,
            maxWeatherDrops = DEFAULT_STANDARD_MAX_WEATHER_DROPS,
            mapBlocksCacheCap = DEFAULT_MAP_BLOCKS_CACHE_CAP,
            mapItemsCacheCap = DEFAULT_MAP_ITEMS_CACHE_CAP,
            taskInventoryCacheCap = DEFAULT_TASK_INVENTORY_CACHE_CAP,
            groupRosterCacheGroupsCap = DEFAULT_GROUP_ROSTER_CACHE_GROUPS_CAP,
            groupRosterMaxMembersPerGroup = DEFAULT_GROUP_ROSTER_MAX_MEMBERS_PER_GROUP,
            groupRosterInitialNameLookupCap = DEFAULT_GROUP_ROSTER_INITIAL_NAME_LOOKUP_CAP,
            groupSessionRosterGroupsCap = DEFAULT_GROUP_SESSION_ROSTER_GROUPS_CAP,
            groupSessionRosterMaxParticipantsPerGroup = DEFAULT_GROUP_SESSION_ROSTER_MAX_PARTICIPANTS_PER_GROUP,
            groupLandAccountingCacheGroupsCap = DEFAULT_GROUP_LAND_ACCOUNTING_CACHE_GROUPS_CAP,
            avatarGroupsCacheCap = DEFAULT_AVATAR_GROUPS_CACHE_CAP,
            experienceSummaryCacheCap = DEFAULT_EXPERIENCE_SUMMARY_CACHE_CAP,
            groupProfilesCacheCap = DEFAULT_GROUP_PROFILES_CACHE_CAP,
            groupTitlesCacheCap = DEFAULT_GROUP_TITLES_CACHE_CAP,
            groupNoticeSummariesCacheCap = DEFAULT_GROUP_NOTICE_SUMMARIES_CACHE_CAP,
            scriptRunningStatesCacheCap = DEFAULT_SCRIPT_RUNNING_STATES_CACHE_CAP,
            areaSearchPrefetchMaxRequests = DEFAULT_AREA_SEARCH_PREFETCH_MAX_REQUESTS,
            worldMapTileBitmapCacheEntries = DEFAULT_WORLD_MAP_TILE_BITMAP_CACHE_ENTRIES,
            worldMapRenderHalfSpan = DEFAULT_WORLD_MAP_RENDER_HALF_SPAN,
            maxWebViewProfiles = STANDARD_MAX_WEBVIEW_PROFILES,
            maxTranslationModels = STANDARD_MAX_TRANSLATION_MODELS,
            minFreeDiskForModelDownloadMb = STANDARD_MIN_FREE_DISK_FOR_MODEL_DOWNLOAD_MB,
            maxLiveTranslators = STANDARD_MAX_LIVE_TRANSLATORS,
            translationCacheMaxEntries = STANDARD_TRANSLATION_CACHE_MAX_ENTRIES,
            maxTranslationMessageStates = DEFAULT_MAX_TRANSLATION_MESSAGE_STATES,
            allowHiRes2kSnapshot = true,
            panoramaFaceSizePx = DEFAULT_PANORAMA_FACE_SIZE_PX,
            panoramaOutputWidth = DEFAULT_PANORAMA_OUTPUT_WIDTH,
            panoramaOutputHeight = DEFAULT_PANORAMA_OUTPUT_HEIGHT,
            maxVideoPresetKey = DEFAULT_MAX_VIDEO_PRESET_KEY,
            videoMaxFps = DEFAULT_VIDEO_MAX_FPS,
            videoMaxDurationMs = STANDARD_VIDEO_MAX_DURATION_MS,
            videoMaxTempFileBytes = STANDARD_VIDEO_MAX_TEMP_FILE_BYTES,
            videoMinFreeDiskMb = DEFAULT_VIDEO_MIN_FREE_DISK_MB,
            maxMediaTextureDimension = STANDARD_MAX_MEDIA_TEXTURE_DIMENSION,
            mediaFrameQueueMaxBytes = STANDARD_MEDIA_FRAME_QUEUE_MAX_BYTES,
            bugReportsMaxBytes = DEFAULT_BUG_REPORTS_MAX_BYTES,
            inboundShareBatchMaxBytes = DEFAULT_INBOUND_SHARE_BATCH_MAX_BYTES,
            filamatCacheMaxBytes = DEFAULT_FILAMAT_CACHE_MAX_BYTES,
            outfitLookbookMaxBytes = DEFAULT_OUTFIT_LOOKBOOK_MAX_BYTES,
            outfitLookbookMaxFilesPerAccount = DEFAULT_OUTFIT_LOOKBOOK_MAX_FILES_PER_ACCOUNT,
            chatLogGlobalMaxBytes = DEFAULT_CHAT_LOG_GLOBAL_MAX_BYTES,
            systemSearchIndexingEnabled = true,
            appSearchMaxLandmarks = STANDARD_APPSEARCH_MAX_LANDMARKS,
            appSearchMaxFriends = STANDARD_APPSEARCH_MAX_FRIENDS,
            chatAiNativeMlKitEnabled = true,
            chatAiMaxTrackedThreads = STANDARD_CHAT_AI_MAX_TRACKED_THREADS,
        )

        val HIGH_END: DeviceTierDefaults = DeviceTierDefaults(
            tier = DeviceTier.HIGH_END,
            shadowDetail = SHADOW_DETAIL_DEFAULT,
            ssaoQualityKey = SSAO_MEDIUM_KEY,
            glowOn = GLOW_DEFAULT,
            dynamicSkyIbl = true,
            drawDistanceMeters = DEFAULT_DRAW_DISTANCE_METERS,
            maxDrawnObjects = DEFAULT_DRAWN_OBJECTS,
            vramBudgetMb = DEFAULT_VRAM_BUDGET_MB,
            maxTextureDimension = DEFAULT_MAX_TEXTURE_DIMENSION,
            lodFactor = DEFAULT_LOD_FACTOR,
            maxAvatarComplexity = AvatarComplexity.DEFAULT_MAX_COMPLEXITY,
            shadowResolutionScale = DEFAULT_SHADOW_RESOLUTION_SCALE,
            frameRateCapKey = FRAME_RATE_CAP_AUTO_KEY,
            predictiveTexturePreloading = true,
            keepWorldSceneInBackground = true,
            pbrMaterialsEnabled = true,
            crtEffectsEnabled = true,
            glassEffectsEnabled = true,
            cacheTotalLimitMb = AssetCacheManager.DEFAULT_TOTAL_CACHE_MB,
            recommendedGraphicsPresetKey = "high",
            chatLogMaxBytes = DEFAULT_CHAT_LOG_MAX_BYTES,
            maxChatEntries = DEFAULT_MAX_CHAT_ENTRIES,
            maxGroupChatEntriesPerSession = DEFAULT_MAX_GROUP_CHAT_ENTRIES_PER_SESSION,
            maxRetainedGroupChatSessions = DEFAULT_MAX_RETAINED_GROUP_CHAT_SESSIONS,
            maxRetainedConferenceChatSessions = DEFAULT_MAX_RETAINED_CONFERENCE_CHAT_SESSIONS,
            maxTotalGroupAndConferenceChatEntries = DEFAULT_MAX_TOTAL_GROUP_AND_CONFERENCE_CHAT_ENTRIES,
            serverDmInitialPrefetchThreads = HIGH_END_SERVER_DM_INITIAL_PREFETCH_THREADS,
            serverDmPageLimit = HIGH_END_SERVER_DM_PAGE_LIMIT,
            serverDmMaxRetainedPeers = HIGH_END_SERVER_DM_MAX_RETAINED_PEERS,
            serverDmMaxMessagesPerPeer = HIGH_END_SERVER_DM_MAX_MESSAGES_PER_PEER,
            serverDmMaxTotalMessages = HIGH_END_SERVER_DM_MAX_TOTAL_MESSAGES,
            inventoryAutoCrawlAllFolders = true,
            inventoryMaxLoadedItems = HIGH_END_INVENTORY_MAX_LOADED_ITEMS,
            inventoryMaxLoadedFolders = HIGH_END_INVENTORY_MAX_LOADED_FOLDERS,
            inventoryMaxKnownIds = HIGH_END_INVENTORY_MAX_KNOWN_IDS,
            maxFilamentLocalLights = DEFAULT_HIGH_END_FILAMENT_LOCAL_LIGHTS,
            maxGlesLocalLights = DEFAULT_HIGH_END_GLES_LOCAL_LIGHTS,
            maxParticles = DEFAULT_HIGH_END_MAX_PARTICLES,
            maxWeatherDrops = DEFAULT_HIGH_END_MAX_WEATHER_DROPS,
            mapBlocksCacheCap = 1024,
            mapItemsCacheCap = 256,
            taskInventoryCacheCap = 128,
            groupRosterCacheGroupsCap = HIGH_END_GROUP_ROSTER_CACHE_GROUPS_CAP,
            groupRosterMaxMembersPerGroup = HIGH_END_GROUP_ROSTER_MAX_MEMBERS_PER_GROUP,
            groupRosterInitialNameLookupCap = DEFAULT_GROUP_ROSTER_INITIAL_NAME_LOOKUP_CAP,
            groupSessionRosterGroupsCap = HIGH_END_GROUP_SESSION_ROSTER_GROUPS_CAP,
            groupSessionRosterMaxParticipantsPerGroup = HIGH_END_GROUP_SESSION_ROSTER_MAX_PARTICIPANTS_PER_GROUP,
            groupLandAccountingCacheGroupsCap = HIGH_END_GROUP_LAND_ACCOUNTING_CACHE_GROUPS_CAP,
            avatarGroupsCacheCap = HIGH_END_AVATAR_GROUPS_CACHE_CAP,
            experienceSummaryCacheCap = HIGH_END_EXPERIENCE_SUMMARY_CACHE_CAP,
            groupProfilesCacheCap = HIGH_END_GROUP_PROFILES_CACHE_CAP,
            groupTitlesCacheCap = HIGH_END_GROUP_TITLES_CACHE_CAP,
            groupNoticeSummariesCacheCap = HIGH_END_GROUP_NOTICE_SUMMARIES_CACHE_CAP,
            scriptRunningStatesCacheCap = HIGH_END_SCRIPT_RUNNING_STATES_CACHE_CAP,
            areaSearchPrefetchMaxRequests = 320,
            worldMapTileBitmapCacheEntries = DEFAULT_WORLD_MAP_TILE_BITMAP_CACHE_ENTRIES,
            worldMapRenderHalfSpan = DEFAULT_WORLD_MAP_RENDER_HALF_SPAN,
            maxWebViewProfiles = HIGH_END_MAX_WEBVIEW_PROFILES,
            maxTranslationModels = HIGH_END_MAX_TRANSLATION_MODELS,
            minFreeDiskForModelDownloadMb = HIGH_END_MIN_FREE_DISK_FOR_MODEL_DOWNLOAD_MB,
            maxLiveTranslators = HIGH_END_MAX_LIVE_TRANSLATORS,
            translationCacheMaxEntries = HIGH_END_TRANSLATION_CACHE_MAX_ENTRIES,
            maxTranslationMessageStates = DEFAULT_MAX_TRANSLATION_MESSAGE_STATES,
            allowHiRes2kSnapshot = true,
            panoramaFaceSizePx = DEFAULT_PANORAMA_FACE_SIZE_PX,
            panoramaOutputWidth = DEFAULT_PANORAMA_OUTPUT_WIDTH,
            panoramaOutputHeight = DEFAULT_PANORAMA_OUTPUT_HEIGHT,
            maxVideoPresetKey = DEFAULT_MAX_VIDEO_PRESET_KEY,
            videoMaxFps = DEFAULT_VIDEO_MAX_FPS,
            videoMaxDurationMs = HIGH_END_VIDEO_MAX_DURATION_MS,
            videoMaxTempFileBytes = HIGH_END_VIDEO_MAX_TEMP_FILE_BYTES,
            videoMinFreeDiskMb = DEFAULT_VIDEO_MIN_FREE_DISK_MB,
            maxMediaTextureDimension = HIGH_END_MAX_MEDIA_TEXTURE_DIMENSION,
            mediaFrameQueueMaxBytes = HIGH_END_MEDIA_FRAME_QUEUE_MAX_BYTES,
            bugReportsMaxBytes = DEFAULT_BUG_REPORTS_MAX_BYTES,
            inboundShareBatchMaxBytes = DEFAULT_INBOUND_SHARE_BATCH_MAX_BYTES,
            filamatCacheMaxBytes = DEFAULT_FILAMAT_CACHE_MAX_BYTES,
            outfitLookbookMaxBytes = DEFAULT_OUTFIT_LOOKBOOK_MAX_BYTES,
            outfitLookbookMaxFilesPerAccount = DEFAULT_OUTFIT_LOOKBOOK_MAX_FILES_PER_ACCOUNT,
            chatLogGlobalMaxBytes = DEFAULT_CHAT_LOG_GLOBAL_MAX_BYTES,
            systemSearchIndexingEnabled = true,
            appSearchMaxLandmarks = HIGH_END_APPSEARCH_MAX_LANDMARKS,
            appSearchMaxFriends = HIGH_END_APPSEARCH_MAX_FRIENDS,
            chatAiNativeMlKitEnabled = true,
            chatAiMaxTrackedThreads = HIGH_END_CHAT_AI_MAX_TRACKED_THREADS,
        )

        fun forTier(tier: DeviceTier): DeviceTierDefaults = when (tier) {
            DeviceTier.CONSTRAINED -> CONSTRAINED
            DeviceTier.STANDARD -> STANDARD
            DeviceTier.HIGH_END -> HIGH_END
        }
    }
}

object DeviceTierThresholds {
    const val BYTES_PER_MIB: Long = 1024L * 1024L
    const val BYTES_PER_GIB: Long = 1024L * 1024L * 1024L
    const val CONSTRAINED_MAX_RAM_BYTES: Long = 4L * BYTES_PER_GIB
    const val CONSTRAINED_MAX_MEMORY_CLASS_MB: Int = 192
    const val CONSTRAINED_MAX_HEAP_BYTES: Long = 256L * BYTES_PER_MIB
    const val CONSTRAINED_MAX_GLES_MAJOR: Int = 2
    const val HIGH_END_MIN_RAM_BYTES: Long = 8L * BYTES_PER_GIB
    const val HIGH_END_MIN_MEDIA_PERFORMANCE_CLASS: Int = 33

    /**
     * Lowercase substrings identifying weak/legacy mobile GPUs and software renderers.
     * Shared with `RenderBackendProbe.VULKAN_DRIVER_DENYLIST` so device-tier classification
     * and Vulkan Auto-mode driver denylisting remain aligned.
     */
    val WEAK_OR_SOFTWARE_GPU_TOKENS: List<String> = listOf(
        "swiftshader",
        "llvmpipe",
        "lavapipe",
        "android emulator",
        "goldfish",
        "ranchu",
        "powervr",
        "rogue",
        "ge8",
        "mali-t7",
        "mali-t8",
        "mali-g31",
        "mali-g51",
        "mali-g52",
        "mali-g71",
        "mali-g72",
        "adreno (tm) 3",
        "adreno (tm) 4",
        "adreno (tm) 5",
        "adreno (tm) 610",
        "adreno 3",
        "adreno 4",
        "adreno 5",
        "adreno 610",
    )
}

fun isWeakOrSoftwareGpuRenderer(gpuRenderer: String): Boolean {
    val normalized = gpuRenderer.trim().lowercase(Locale.ROOT)
    if (normalized.isEmpty()) return false
    return DeviceTierThresholds.WEAK_OR_SOFTWARE_GPU_TOKENS.any { token -> normalized.contains(token) }
}

/**
 * Deterministic pure-JVM classifier mapping a [DeviceHardwareProfile] to a [DeviceTier].
 *
 * Precedence:
 * 1. Hard constrained signals (`isLowRamDevice`, positive `totalRamBytes <= 4 GiB`, positive
 *    `memoryClassMb <= 192`, positive `maxHeapBytes <= 256 MiB`, `glesMajor in 1..2`, or a
 *    `gpuRenderer` matching [DeviceTierThresholds.WEAK_OR_SOFTWARE_GPU_TOKENS]) always win so
 *    heap-capped, Android Go, 4 GiB, or weak/legacy GPU devices never get promoted to higher tiers.
 * 2. High-end signals (`totalRamBytes >= 8 GiB` or `mediaPerformanceClass >= 33`) classify
 *    non-constrained devices as [DeviceTier.HIGH_END].
 * 3. Non-high-end devices with probed GLES telemetry (`glesMajor > 0`) and no Vulkan support
 *    (`!vulkanSupported`) classify as [DeviceTier.CONSTRAINED].
 * 4. Everything else (including unknown/zero metrics) classifies as [DeviceTier.STANDARD].
 */
fun classifyDeviceTier(profile: DeviceHardwareProfile): DeviceTier {
    val isConstrainedRam =
        profile.totalRamBytes in 1L..DeviceTierThresholds.CONSTRAINED_MAX_RAM_BYTES
    val isConstrainedMemoryClass =
        profile.memoryClassMb in 1..DeviceTierThresholds.CONSTRAINED_MAX_MEMORY_CLASS_MB
    val isConstrainedHeap =
        profile.maxHeapBytes in 1L..DeviceTierThresholds.CONSTRAINED_MAX_HEAP_BYTES
    val isConstrainedGles =
        profile.glesMajor in 1..DeviceTierThresholds.CONSTRAINED_MAX_GLES_MAJOR
    val isWeakGpu = isWeakOrSoftwareGpuRenderer(profile.gpuRenderer)
    if (
        profile.isLowRamDevice ||
        isConstrainedRam ||
        isConstrainedMemoryClass ||
        isConstrainedHeap ||
        isConstrainedGles ||
        isWeakGpu
    ) {
        return DeviceTier.CONSTRAINED
    }
    val isHighEndRam = profile.totalRamBytes >= DeviceTierThresholds.HIGH_END_MIN_RAM_BYTES
    val isHighEndPerformanceClass =
        profile.mediaPerformanceClass >= DeviceTierThresholds.HIGH_END_MIN_MEDIA_PERFORMANCE_CLASS
    if (isHighEndRam || isHighEndPerformanceClass) {
        return DeviceTier.HIGH_END
    }
    val hasGlesTelemetry = profile.glesMajor > 0
    if (hasGlesTelemetry && !profile.vulkanSupported) {
        return DeviceTier.CONSTRAINED
    }
    return DeviceTier.STANDARD
}
