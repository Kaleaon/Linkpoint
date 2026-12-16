package app.linkpoint.viewer.data

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.AccountKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.ContactSetState
import app.linkpoint.core.tools.ContactSets
import app.linkpoint.core.tools.Contacts
import app.linkpoint.core.tools.RlvaEngine
import app.linkpoint.core.tools.RlvaOwnerVerificationMode
import app.linkpoint.viewer.KeywordAlertConfig
import app.linkpoint.viewer.KeywordHighlightStyle
import app.linkpoint.viewer.LinkpointApp
import app.linkpoint.viewer.security.BiometricGatePolicy
import app.linkpoint.viewer.theme.DeviceHardwareTier
import app.linkpoint.viewer.theme.UiEffectsPolicy
import app.linkpoint.viewer.world.AntiAliasingMode
import app.linkpoint.viewer.world.SsaoQuality
import java.util.Locale
import java.util.UUID

/** Small on-device settings store. Saved passwords & MFA device hashes are encrypted via Android Keystore AES-GCM. */
class Prefs(
    internal val sp: SharedPreferences,
    deviceTierDefaults: DeviceTierDefaults = DeviceTierDefaults.STANDARD,
    hardwareTier: DeviceHardwareTier = if (deviceTierDefaults.tier == DeviceTier.CONSTRAINED) {
        DeviceHardwareTier.CONSTRAINED
    } else {
        DeviceHardwareTier.STANDARD
    },
    defaultKeepWorldSceneInBackground: Boolean = deviceTierDefaults.keepWorldSceneInBackground,
    internal val secrets: SecretStore = SecretStore(sp),
) {
    @Volatile
    var deviceTierDefaults: DeviceTierDefaults = deviceTierDefaults
        private set

    @Volatile
    var hardwareTier: DeviceHardwareTier = hardwareTier
        private set

    private val baseKeepWorldSceneInBackground: Boolean = defaultKeepWorldSceneInBackground

    constructor(
        sp: SharedPreferences,
        hardwareTier: DeviceHardwareTier,
    ) : this(
        sp = sp,
        deviceTierDefaults = if (hardwareTier == DeviceHardwareTier.CONSTRAINED) {
            DeviceTierDefaults.CONSTRAINED
        } else {
            DeviceTierDefaults.STANDARD
        },
        hardwareTier = hardwareTier,
    )

    constructor(
        context: Context,
        deviceTierDefaults: DeviceTierDefaults =
            ((context as? LinkpointApp) ?: (context.applicationContext as? LinkpointApp))?.deviceTierDefaults
                ?: DeviceTierDefaults.STANDARD,
        hardwareTier: DeviceHardwareTier = if (deviceTierDefaults.tier == DeviceTier.CONSTRAINED) {
            DeviceHardwareTier.CONSTRAINED
        } else {
            UiEffectsPolicy.detectHardwareTier(context)
        },
        defaultKeepWorldSceneInBackground: Boolean =
            deviceTierDefaults.keepWorldSceneInBackground && resolveDefaultKeepWorldSceneInBackground(context),
    ) : this(
        sp = context.getSharedPreferences("linkpoint", Context.MODE_PRIVATE),
        deviceTierDefaults = deviceTierDefaults,
        hardwareTier = hardwareTier,
        defaultKeepWorldSceneInBackground = defaultKeepWorldSceneInBackground,
    )

    private val defaultUiEffectsEnabled: Boolean
        get() = UiEffectsPolicy.defaultEffectsEnabled(hardwareTier)

    private val effectiveDefaultKeepWorldSceneInBackground: Boolean
        get() = deviceTierDefaults.keepWorldSceneInBackground && baseKeepWorldSceneInBackground

    internal fun updateDeviceTierDefaults(next: DeviceTierDefaults) {
        deviceTierDefaults = next
        if (next.tier == DeviceTier.CONSTRAINED) {
            hardwareTier = DeviceHardwareTier.CONSTRAINED
        }
    }

    internal fun hasPersistedKey(key: String): Boolean = sp.contains(key)

    var paletteKey: String
        get() = sp.getString("palette", "ink") ?: "ink"
        set(v) = sp.edit { putString("palette", v) }
    var layoutKey: String
        get() = sp.getString("layout", "polished") ?: "polished"
        set(v) = sp.edit { putString("layout", v) }

    /** Persisted version 1 custom theme JSON, or empty string when using a built-in palette directly. */
    var customThemeJson: String
        get() = sp.getString(KEY_CUSTOM_THEME_JSON, "") ?: ""
        set(v) = sp.edit {
            if (v.isBlank()) remove(KEY_CUSTOM_THEME_JSON) else putString(KEY_CUSTOM_THEME_JSON, v)
        }

    /** Persisted BCP-47 language tag, or empty string for System default. */
    var appLanguageTag: String
        get() = sp.getString(KEY_APP_LANGUAGE_TAG, "") ?: ""
        set(v) = sp.edit {
            putString(KEY_APP_LANGUAGE_TAG, v)
            remove(KEY_APP_LOCALE_TAGS)
        }

    /** Read-only legacy BCP-47 language tags key kept only for one-time migration and backup fallback. */
    val appLocaleTags: String
        get() = sp.getString(KEY_APP_LOCALE_TAGS, "") ?: ""

    /**
     * One-time sentinel recording whether any legacy stored language tag has already been
     * reconciled with platform [android.app.LocaleManager] on Android 13+ (API 33+).
     */
    var appLocaleMigratedToPlatform: Boolean
        get() = sp.getBoolean(KEY_APP_LOCALE_MIGRATED_TO_PLATFORM, false)
        set(v) = sp.edit { putBoolean(KEY_APP_LOCALE_MIGRATED_TO_PLATFORM, v) }

    /** Optional CRT scanline & subtle phosphor vignette overlay when Pip-Boy layout is active. */
    var crtEffectsEnabled: Boolean
        get() = sp.getBoolean("crt_effects_enabled", deviceTierDefaults.crtEffectsEnabled && defaultUiEffectsEnabled)
        set(v) = sp.edit { putBoolean("crt_effects_enabled", v) }

    /** Optional Liquid Glass AGSL refractive shader, frosted blur, and wave atmosphere effects. */
    var glassEffectsEnabled: Boolean
        get() = sp.getBoolean("glass_effects_enabled", deviceTierDefaults.glassEffectsEnabled && defaultUiEffectsEnabled)
        set(v) = sp.edit { putBoolean("glass_effects_enabled", v) }

    /** Semantic Large Type typography scale (18sp body / 14sp small labels across all layout packs). */
    var largeTypeEnabled: Boolean
        get() = sp.getBoolean("large_type_enabled", false)
        set(v) = sp.edit { putBoolean("large_type_enabled", v) }
    var gridKey: String
        get() {
            val stored = sp.getString("grid", "agni") ?: "agni"
            if (stored != Grid.LEGACY_MOCK_KEY) return stored
            sp.edit { putString("grid", Grid.LOCAL.key) }
            return Grid.LOCAL.key
        }
        set(v) = sp.edit { putString("grid", v) }

    /**
     * Active grid cache namespace key used to isolate per-grid and per-agent cached preferences
     * (mute lists, notification center history, avatar overrides, hover heights) across grids even
     * when two grids share the same agent UUID.
     */
    @Volatile
    var activeGridCacheKey: String = canonicalGridCacheKey(gridKey)
        set(value) {
            field = resolveGridScope(value)
        }

    /**
     * Resolves a grid key (preset key, legacy `"mock"`, custom grid key, [GridCacheKey.DEFAULT],
     * or an already-derived custom [GridCacheKey]) into its canonical [GridCacheKey] namespace,
     * preferring loaded custom grid definitions when available.
     */
    fun canonicalGridCacheKey(
        gridKey: String,
        customGrids: List<Grid> = loadCustomGrids(),
    ): String {
        val clean = gridKey.trim().lowercase(Locale.US)
        if (clean.isEmpty() || clean == GridCacheKey.DEFAULT) return GridCacheKey.DEFAULT
        val custom = customGrids.firstOrNull { it.key.trim().lowercase(Locale.US) == clean }
        if (custom != null) return GridCacheKey.fromGrid(custom)
        if (customGrids.any { GridCacheKey.fromGrid(it) == clean }) return clean
        return GridCacheKey.fromIdentity(clean)
    }

    /**
     * Resolves either a raw `Grid.key` (e.g. a custom grid key) or an already-derived
     * [GridCacheKey] into a canonical, safe grid namespace key.
     */
    fun resolveGridScope(
        gridScope: String,
        customGrids: List<Grid> = loadCustomGrids(),
    ): String {
        val clean = gridScope.trim().lowercase(Locale.US)
        if (clean.isEmpty()) return GridCacheKey.DEFAULT
        val customByKey = customGrids.firstOrNull { it.key.trim().lowercase(Locale.US) == clean }
        if (customByKey != null) return GridCacheKey.fromGrid(customByKey)
        return GridCacheKey.sanitize(clean)
    }

    /**
     * Builds a collision-free canonical account scope formatted as `<gridCacheKey>_<accountHash>`
     * using [canonicalGridCacheKey] and [AccountKey.of].
     */
    fun canonicalAccountScope(
        gridKey: String,
        residentName: String,
        customGrids: List<Grid> = loadCustomGrids(),
    ): String {
        val gridCacheKey = canonicalGridCacheKey(gridKey, customGrids)
        val cleanName = residentName.trim().ifBlank { "resident" }
        val accountHash = AccountKey.of(gridCacheKey, cleanName)
        return "${gridCacheKey}_$accountHash"
    }
    var rememberedName: String
        get() = sp.getString("name", "") ?: ""
        set(v) = sp.edit { putString("name", v) }
    var remember: Boolean
        get() = sp.getBoolean("remember", true)
        set(v) = sp.edit { putBoolean("remember", v) }
    var startLocation: String
        get() = sp.getString("start", "last") ?: "last"
        set(v) = sp.edit { putString("start", v) }
    var localGridEnabled: Boolean
        get() = sp.getBoolean("local_grid_enabled", false)
        set(v) = sp.edit { putBoolean("local_grid_enabled", v) }
    var localGridShareable: Boolean
        get() = sp.getBoolean("local_grid_shareable", false)
        set(v) = sp.edit { putBoolean("local_grid_shareable", v) }

    /** Last server-synced account maturity rating wire code (`PG`, `M`, `A`), or empty when unknown, scoped per grid. */
    var lastSyncedMaturityRating: String
        get() = loadLastSyncedMaturityRating()
        set(v) = saveLastSyncedMaturityRating(v)

    fun loadLastSyncedMaturityRating(gridScope: String = activeGridCacheKey): String {
        val scope = resolveGridScope(gridScope)
        val canonicalKey = "${KEY_ACCOUNT_MATURITY_RATING_V2_PREFIX}$scope"
        if (sp.contains(canonicalKey)) {
            return sp.getString(canonicalKey, "") ?: ""
        }
        if (sp.contains(KEY_ACCOUNT_MATURITY_RATING)) {
            val legacyValue = sp.getString(KEY_ACCOUNT_MATURITY_RATING, "") ?: ""
            sp.edit {
                if (legacyValue.isNotBlank()) {
                    putString(canonicalKey, legacyValue)
                }
                remove(KEY_ACCOUNT_MATURITY_RATING)
            }
            return legacyValue
        }
        return ""
    }

    fun saveLastSyncedMaturityRating(
        rating: String,
        gridScope: String = activeGridCacheKey,
    ) {
        val scope = resolveGridScope(gridScope)
        val canonicalKey = "${KEY_ACCOUNT_MATURITY_RATING_V2_PREFIX}$scope"
        sp.edit {
            putString(canonicalKey, rating)
            if (sp.contains(KEY_ACCOUNT_MATURITY_RATING)) {
                remove(KEY_ACCOUNT_MATURITY_RATING)
            }
        }
    }
    val localGridAccessCode: String
        get() {
            secrets.get(LOCAL_GRID_ACCESS_CODE).takeIf { it.isNotBlank() }?.let { return it }
            val generated = java.security.SecureRandom().nextInt(100_000_000).toString().padStart(8, '0')
            secrets.put(LOCAL_GRID_ACCESS_CODE, generated)
            return secrets.get(LOCAL_GRID_ACCESS_CODE).takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Secure storage is unavailable for the local region invite code")
        }

    // Sound, music, parcel media, and local UI feedback sounds.
    var masterMuted: Boolean
        get() = sp.getBoolean("master_muted", false)
        set(v) = sp.edit { putBoolean("master_muted", v) }
    var masterVolume: Float
        get() = sp.getFloat("master_volume", 1.0f).coerceIn(0f, 1f)
        set(v) = sp.edit { putFloat("master_volume", v.coerceIn(0f, 1f)) }
    var soundOn: Boolean
        get() = sp.getBoolean("sound_on", true)
        set(v) = sp.edit { putBoolean("sound_on", v) }
    var soundVolume: Float
        get() = sp.getFloat("sound_volume", 0.8f).coerceIn(0f, 1f)
        set(v) = sp.edit { putFloat("sound_volume", v.coerceIn(0f, 1f)) }
    var musicOn: Boolean
        get() = sp.getBoolean("music_on", true)
        set(v) = sp.edit { putBoolean("music_on", v) }
    var musicVolume: Float
        get() = sp.getFloat("music_volume", 0.6f).coerceIn(0f, 1f)
        set(v) = sp.edit { putFloat("music_volume", v.coerceIn(0f, 1f)) }
    var mediaOn: Boolean
        get() = sp.getBoolean("media_on", true)
        set(v) = sp.edit { putBoolean("media_on", v) }
    var mediaVolume: Float
        get() = sp.getFloat("media_volume", 0.75f).coerceIn(0f, 1f)
        set(v) = sp.edit { putFloat("media_volume", v.coerceIn(0f, 1f)) }
    var uiSoundsOn: Boolean
        get() = sp.getBoolean("ui_sounds_on", true)
        set(v) = sp.edit { putBoolean("ui_sounds_on", v) }
    var uiSoundsVolume: Float
        get() = sp.getFloat("ui_sounds_volume", 0.7f).coerceIn(0f, 1f)
        set(v) = sp.edit { putFloat("ui_sounds_volume", v.coerceIn(0f, 1f)) }
    var uiSoundsChatOn: Boolean
        get() = sp.getBoolean("ui_sounds_chat_on", true)
        set(v) = sp.edit { putBoolean("ui_sounds_chat_on", v) }
    var uiSoundsImAndGroupsOn: Boolean
        get() = sp.getBoolean("ui_sounds_im_groups_on", true)
        set(v) = sp.edit { putBoolean("ui_sounds_im_groups_on", v) }
    var uiSoundsInventoryAndCommerceOn: Boolean
        get() = sp.getBoolean("ui_sounds_inventory_commerce_on", true)
        set(v) = sp.edit { putBoolean("ui_sounds_inventory_commerce_on", v) }
    var uiSoundsWorldEventsOn: Boolean
        get() = sp.getBoolean("ui_sounds_world_events_on", true)
        set(v) = sp.edit { putBoolean("ui_sounds_world_events_on", v) }
    var uiSoundsCameraAndUiOn: Boolean
        get() = sp.getBoolean("ui_sounds_camera_ui_on", true)
        set(v) = sp.edit { putBoolean("ui_sounds_camera_ui_on", v) }
    var uiInteractionSoundsOn: Boolean
        get() = sp.getBoolean("ui_interaction_sounds_on", true)
        set(v) = sp.edit { putBoolean("ui_interaction_sounds_on", v) }
    var uiPackAudioThemeEnabled: Boolean
        get() = sp.getBoolean("ui_pack_audio_theme_enabled", true)
        set(v) = sp.edit { putBoolean("ui_pack_audio_theme_enabled", v) }
    var earsAtCamera: Boolean
        get() = sp.getBoolean("ears_at_camera", true)
        set(v) = sp.edit { putBoolean("ears_at_camera", v) }
    var headTrackedSpatialAudio: Boolean
        get() = sp.getBoolean("head_tracked_spatial_audio", true)
        set(v) = sp.edit { putBoolean("head_tracked_spatial_audio", v) }
    var voicePttEnabled: Boolean
        get() = sp.getBoolean("voice_ptt_enabled", false)
        set(v) = sp.edit { putBoolean("voice_ptt_enabled", v) }
    var voicePttToggleMode: Boolean
        get() = sp.getBoolean("voice_ptt_toggle_mode", false)
        set(v) = sp.edit { putBoolean("voice_ptt_toggle_mode", v) }
    var voiceLiveCaptionsEnabled: Boolean
        get() = sp.getBoolean("voice_live_captions_enabled", false)
        set(v) = sp.edit { putBoolean("voice_live_captions_enabled", v) }
    var voiceHandheldSpeakerDefault: Boolean
        get() = sp.getBoolean(KEY_VOICE_HANDHELD_SPEAKER_DEFAULT, false)
        set(v) = sp.edit { putBoolean(KEY_VOICE_HANDHELD_SPEAKER_DEFAULT, v) }
    var autoSendDictatedChat: Boolean
        get() = sp.getBoolean("auto_send_dictated_chat", false)
        set(v) = sp.edit { putBoolean("auto_send_dictated_chat", v) }
    var chatBarCommandLineEnabled: Boolean
        get() = sp.getBoolean("chat_bar_command_line_enabled", true)
        set(v) = sp.edit { putBoolean("chat_bar_command_line_enabled", v) }
    var customMusicUrl: String
        get() = sp.getString("custom_music_url", "") ?: ""
        set(v) = sp.edit { putString("custom_music_url", v.trim()) }

    // WebRTC voice audio processing settings (AEC, AGC, 5-level noise suppression).
    var voiceEchoCancellation: Boolean
        get() = sp.getBoolean(
            "voice_echo_cancellation",
            app.linkpoint.core.voice.VoiceProcessingSettings.DEFAULT.echoCancellation,
        )
        set(v) = sp.edit { putBoolean("voice_echo_cancellation", v) }
    var voiceAutomaticGainControl: Boolean
        get() = sp.getBoolean(
            "voice_automatic_gain_control",
            app.linkpoint.core.voice.VoiceProcessingSettings.DEFAULT.automaticGainControl,
        )
        set(v) = sp.edit { putBoolean("voice_automatic_gain_control", v) }
    var voiceNoiseSuppressionLevel: Int
        get() = sp.getInt(
            "voice_noise_suppression_level",
            app.linkpoint.core.voice.VoiceProcessingSettings.DEFAULT.noiseSuppressionLevel,
        ).coerceIn(
            app.linkpoint.core.voice.VoiceProcessingSettings.NS_NONE,
            app.linkpoint.core.voice.VoiceProcessingSettings.NS_VERY_HIGH,
        )
        set(v) = sp.edit {
            putInt(
                "voice_noise_suppression_level",
                v.coerceIn(
                    app.linkpoint.core.voice.VoiceProcessingSettings.NS_NONE,
                    app.linkpoint.core.voice.VoiceProcessingSettings.NS_VERY_HIGH,
                ),
            )
        }

    fun loadVoiceProcessingSettings(): app.linkpoint.core.voice.VoiceProcessingSettings = app.linkpoint.core.voice.VoiceProcessingSettings(
        echoCancellation = voiceEchoCancellation,
        automaticGainControl = voiceAutomaticGainControl,
        noiseSuppressionLevel = voiceNoiseSuppressionLevel,
    )

    fun saveVoiceProcessingSettings(settings: app.linkpoint.core.voice.VoiceProcessingSettings) {
        val clampedNs = settings.noiseSuppressionLevel.coerceIn(
            app.linkpoint.core.voice.VoiceProcessingSettings.NS_NONE,
            app.linkpoint.core.voice.VoiceProcessingSettings.NS_VERY_HIGH,
        )
        sp.edit {
            putBoolean("voice_echo_cancellation", settings.echoCancellation)
            putBoolean("voice_automatic_gain_control", settings.automaticGainControl)
            putInt("voice_noise_suppression_level", clampedNs)
        }
    }

    // Dynamic-sky IBL (Lumiya P3 s31 splice, design §6): the scene's IndirectLight +
    // reflections cubemap + skybox follow the resolved region sky. Default on; off
    // restores the flat-colour skybox and the legacy ambient/directional lighting.
    var dynamicSkyIbl: Boolean
        get() = sp.getBoolean("dynamic_sky_ibl", deviceTierDefaults.dynamicSkyIbl)
        set(v) = sp.edit { putBoolean("dynamic_sky_ibl", v) }

    // Shadow detail (design §6, E-3 spot shadows): the viewer's
    // RenderShadowDetail — 0 None, 1 Sun/Moon, 2 Sun/Moon + Projectors.
    // Default 2 (viewer default); spot shadows run iff >= 2. Level 1 is
    // currently a no-op in the trunk (sun shadows are a later gap).
    var shadowDetail: Int
        get() = sp.getInt("shadow_detail", deviceTierDefaults.shadowDetail)
        set(v) = sp.edit { putInt("shadow_detail", v.coerceIn(0, 2)) }

    // Glow / bloom (design §6, E-5): the viewer's RenderGlow — the bloom
    // post-processing effect. Default on (viewer default); off restores
    // the post-processing-off view (materials already output display-ready
    // colour, so nothing else changes).
    var glowOn: Boolean
        get() = sp.getBoolean("glow_on", deviceTierDefaults.glowOn)
        set(v) = sp.edit { putBoolean("glow_on", v) }

    /** Show projected in-world `llSetText` object hover text labels over the 3D viewport. */
    var showHoverText: Boolean
        get() = sp.getBoolean("show_hover_text", true)
        set(v) = sp.edit { putBoolean("show_hover_text", v) }

    /** Show projected nearby avatar nameplates over the 3D viewport (still gated by RLVa `shownames`). */
    var showAvatarNameplates: Boolean
        get() = sp.getBoolean("show_avatar_nameplates", true)
        set(v) = sp.edit { putBoolean("show_avatar_nameplates", v) }

    /** Persisted manual toggle for the unified Privacy Shield (recording auto-activation is never persisted). */
    var privacyShieldManualEnabled: Boolean
        get() = sp.getBoolean(KEY_PRIVACY_SHIELD_MANUAL_ENABLED, false)
        set(v) = sp.edit { putBoolean(KEY_PRIVACY_SHIELD_MANUAL_ENABLED, v) }

    var antiAliasingMode: AntiAliasingMode
        get() = AntiAliasingMode.byKey(sp.getString("anti_aliasing_mode", deviceTierDefaults.antiAliasingModeKey))
        set(v) = sp.edit { putString("anti_aliasing_mode", v.key) }

    var ssaoQuality: SsaoQuality
        get() = SsaoQuality.byKey(sp.getString("ssao_quality", deviceTierDefaults.ssaoQualityKey))
        set(v) = sp.edit { putString("ssao_quality", v.key) }

    var ssrEnabled: Boolean
        get() = sp.getBoolean("ssr_enabled", false)
        set(v) = sp.edit { putBoolean("ssr_enabled", v) }

    // Interior bounce light + adaptive exposure (Afterlight study,
    // core/scene/InteriorLight.kt): preset-driven, off at Mid and below.
    var bounceLightLevel: Int
        get() = sp.getInt("bounce_light_level", app.linkpoint.core.scene.BOUNCE_LIGHT_DEFAULT)
        set(v) = sp.edit { putInt("bounce_light_level", v.coerceIn(0, 2)) }

    var adaptiveExposure: Boolean
        get() = sp.getBoolean("adaptive_exposure", app.linkpoint.core.scene.ADAPTIVE_EXPOSURE_DEFAULT)
        set(v) = sp.edit { putBoolean("adaptive_exposure", v) }

    // Object-media auto-play (design §6, Phase 5 playback): the viewer's
    // ParcelMediaAutoPlayEnable (S32, default 1 — 0 no autoplay, 1 autoplay,
    // 2 ask; the trunk reads it as a boolean, on for 1 and 2) and
    // MediaTentativeAutoPlay (default 1). Playback starts only when the
    // entry's auto_play AND both of these are on (isAutoPlayable).
    var mediaAutoPlayEnable: Boolean
        get() = sp.getBoolean("media_auto_play_enable", true)
        set(v) = sp.edit { putBoolean("media_auto_play_enable", v) }
    var mediaTentativeAutoPlay: Boolean
        get() = sp.getBoolean("media_tentative_auto_play", true)
        set(v) = sp.edit { putBoolean("media_tentative_auto_play", v) }

    /** A random id for this install, hashed into the login's id0/mac fields. */
    val deviceId: String
        get() = sp.getString("device", null) ?: UUID.randomUUID().toString().also { sp.edit { putString("device", it) } }

    fun mfaHash(grid: String, name: String): String = secrets.get(AccountKey.mfaStorageKey(grid, name))
    fun saveMfaHash(grid: String, name: String, hash: String) = secrets.put(AccountKey.mfaStorageKey(grid, name), hash)
    fun clearMfaHash(grid: String, name: String) {
        if (grid.isBlank() || name.isBlank()) return
        secrets.remove(AccountKey.mfaStorageKey(grid, name))
    }

    /** Serialized custom camera snap angle (`yawOffset|pitch|distance|decouples`), or empty if unset. */
    var customCameraSnapRaw: String
        get() = sp.getString("custom_camera_snap", "").orEmpty()
        set(v) = sp.edit { putString("custom_camera_snap", v) }

    var savePasswordEnabled: Boolean
        get() = sp.getBoolean("save_password", false)
        set(v) = sp.edit { putBoolean("save_password", v) }

    /**
     * Per-grid Terms of Service acceptance (TPV compliance): true only after the user has
     * been shown that grid's ToS on the login screen and explicitly accepted it. Login may
     * assert `agree_to_tos` for a grid only while this is set for that grid.
     */
    fun tosAccepted(gridKey: String): Boolean = gridKey.isNotBlank() && sp.getBoolean("tos_accepted_$gridKey", false)

    fun setTosAccepted(gridKey: String, accepted: Boolean) {
        if (gridKey.isBlank()) return
        sp.edit { putBoolean("tos_accepted_$gridKey", accepted) }
    }

    fun hasSavedPassword(grid: String, name: String): Boolean {
        if (grid.isBlank() || name.isBlank()) return false
        return secrets.contains(AccountKey.passwordStorageKey(grid, name))
    }

    fun savedPassword(grid: String, name: String): String {
        if (grid.isBlank() || name.isBlank()) return ""
        return secrets.get(AccountKey.passwordStorageKey(grid, name))
    }

    fun savePassword(grid: String, name: String, password: String) {
        if (grid.isBlank() || name.isBlank()) return
        secrets.put(AccountKey.passwordStorageKey(grid, name), password)
    }

    fun clearSavedPassword(grid: String, name: String) {
        if (grid.isBlank() || name.isBlank()) return
        secrets.remove(AccountKey.passwordStorageKey(grid, name))
    }

    fun clearAllSavedPasswords() = secrets.removeWithPrefix(AccountKey.PASSWORD_KEY_PREFIX)

    fun savedPasswordCount(): Int = secrets.countWithPrefix(AccountKey.PASSWORD_KEY_PREFIX)

    /** Opt-in biometric/device credential confirmation before sending L$ payments. */
    var biometricPaymentConfirmEnabled: Boolean
        get() = sp.getBoolean(KEY_BIOMETRIC_PAYMENT_CONFIRM, false)
        set(v) = sp.edit { putBoolean(KEY_BIOMETRIC_PAYMENT_CONFIRM, v) }

    /** Minimum L$ transfer amount requiring biometric confirmation (0 = every L$ transfer). */
    var biometricPaymentThresholdLinden: Int
        get() = BiometricGatePolicy.clampThreshold(
            sp.getInt(KEY_BIOMETRIC_PAYMENT_THRESHOLD, BiometricGatePolicy.DEFAULT_PAYMENT_THRESHOLD_LINDEN),
        )
        set(v) = sp.edit {
            putInt(KEY_BIOMETRIC_PAYMENT_THRESHOLD, BiometricGatePolicy.clampThreshold(v))
        }

    /** Opt-in biometric/device credential unlock before auto-filling or signing into saved accounts. */
    var biometricSavedAccountUnlockEnabled: Boolean
        get() = sp.getBoolean(KEY_BIOMETRIC_SAVED_ACCOUNT_UNLOCK, false)
        set(v) = sp.edit { putBoolean(KEY_BIOMETRIC_SAVED_ACCOUNT_UNLOCK, v) }

    /** Loads per-account L$ spend guardrail configuration for [accountKey]. */
    fun loadLindenSpendGuardrails(accountKey: String): LindenSpendGuardrailConfig {
        val clean = accountKey.trim()
        if (clean.isEmpty()) return LindenSpendGuardrailConfig()
        return LindenSpendGuardrailConfig.fromJson(
            sp.getString("$KEY_LINDEN_SPEND_GUARDRAILS_V1_PREFIX$clean", null),
        )
    }

    /** Persists per-account L$ spend guardrail configuration for [accountKey]. */
    fun saveLindenSpendGuardrails(
        accountKey: String,
        config: LindenSpendGuardrailConfig,
    ) {
        val clean = accountKey.trim()
        if (clean.isEmpty()) return
        sp.edit {
            putString("$KEY_LINDEN_SPEND_GUARDRAILS_V1_PREFIX$clean", config.clamped().toJson())
        }
    }

    companion object {
        private const val LOCAL_GRID_ACCESS_CODE = "local_grid_access_code"
        internal const val MCP_BEARER_TOKEN = "mcp_bearer_token"
        internal const val MCP_RELAY_TOKEN = "mcp_relay_token"
        const val KEY_KEEP_WIFI_ON = "keep_wifi_on"
        const val KEY_CELLULAR_DATA_SAVER_MODE = "cellular_data_saver_mode"
        const val KEY_CELLULAR_DATA_SAVER_PRESET = "cellular_data_saver_preset"
        const val KEY_CELLULAR_DATA_BUDGET_MB = "cellular_data_budget_mb"
        const val KEY_VOICE_HANDHELD_SPEAKER_DEFAULT = "voice_handheld_speaker_default"
        const val KEY_GRAPHICS_AUTO_TIER_APPLIED = "graphics_auto_tier_applied_v1"
        const val KEY_ACCOUNT_MATURITY_RATING = "account_maturity_rating"
        const val KEY_ACCOUNT_MATURITY_RATING_V2_PREFIX = "account_maturity_rating_v2_"
        const val KEY_WORLD_MAP_SHOW_PEOPLE = "world_map_show_people"
        const val KEY_WORLD_MAP_SHOW_INFOHUBS = "world_map_show_infohubs"
        const val KEY_WORLD_MAP_SHOW_LAND_FOR_SALE = "world_map_show_land_for_sale"
        const val KEY_WORLD_MAP_SHOW_GENERAL_EVENTS = "world_map_show_general_events"
        const val KEY_WORLD_MAP_SHOW_MODERATE_EVENTS = "world_map_show_moderate_events"
        const val KEY_WORLD_MAP_SHOW_ADULT_EVENTS = "world_map_show_adult_events"
        internal const val KEY_CONTACTS_LEGACY = "contacts"
        const val KEY_CONTACTS_V2_PREFIX = "contacts_v2_"
        internal const val KEY_RLVA_TRUSTED_OWNERS_LEGACY = "rlva_trusted_owners"
        const val KEY_RLVA_TRUSTED_OWNERS_V2_PREFIX = "rlva_trusted_owners_v2_"
        internal const val KEY_LOVENSE_TRUSTED_OWNERS_LEGACY = "lovense_trusted_owners"
        const val KEY_LOVENSE_TRUSTED_OWNERS_V2_PREFIX = "lovense_trusted_owners_v2_"
        internal const val KEY_CHAT_TRANSLATION_AUTO_THREADS_LEGACY = "chat_translation_auto_threads"
        const val KEY_CHAT_TRANSLATION_AUTO_THREADS_V2_PREFIX = "chat_translation_auto_threads_v2_"
        const val KEY_GROUP_CHAT_MUTE_RULES_PREFIX = "group_chat_mute_rules_v1_"
        const val KEY_APP_LANGUAGE_TAG = "app_language_tag"
        const val KEY_CUSTOM_THEME_JSON = "custom_theme_v1"
        const val KEY_APP_LOCALE_TAGS = "app_locale_tags"
        const val KEY_APP_LOCALE_MIGRATED_TO_PLATFORM = "app_locale_migrated_to_platform"
        const val KEY_BIOMETRIC_PAYMENT_CONFIRM = "biometric_payment_confirm_enabled"
        const val KEY_BIOMETRIC_PAYMENT_THRESHOLD = "biometric_payment_threshold_linden"
        const val KEY_PRIVACY_SHIELD_MANUAL_ENABLED = "privacy_shield_manual_enabled"
        const val KEY_BIOMETRIC_SAVED_ACCOUNT_UNLOCK = "biometric_saved_account_unlock_enabled"
        const val KEY_LINDEN_SPEND_GUARDRAILS_V1_PREFIX = "linden_spend_guardrails_v1_"
        const val KEY_AUTOMATION_CUSTOM_ROUTINES = "automation_custom_routines_v1"
        const val KEY_AUTOMATION_RULES = "automation_rules_v1"
        internal const val KEY_NOTIFY_IM_GROUP_LEGACY = "notify_im_group"
        internal const val KEY_NOTIFY_IM_GROUP_MIGRATED = "notify_im_group_migrated"
        internal const val KEY_NOTIFY_RADAR_IMPORTANCE_MIGRATED = "notify_radar_importance_migrated"
        internal const val KEY_NOTIFY_PRIVATE_IM = "notify_private_im"
        internal const val KEY_NOTIFY_GROUP_CHAT = "notify_group_chat"
        internal const val KEY_NOTIFY_LOCAL_CHAT = "notify_local_chat"
        internal const val KEY_NOTIFY_INVENTORY_OFFERS = "notify_inventory_offers"
        internal const val KEY_NOTIFY_WORLD_ALERTS = "notify_world_alerts"
        internal const val KEY_NOTIFY_RADAR_ALERTS = "notify_radar_alerts"
        internal const val KEY_NOTIFY_MCP_APPROVALS = "notify_mcp_approvals"
        internal const val KEY_NOTIFY_INCOMING_VOICE_CALLS = "notify_incoming_voice_calls"
        internal const val KEY_NOTIFY_MISSED_VOICE_CALLS = "notify_missed_voice_calls"
        internal const val KEY_NOTIFY_APP_UPDATES = "notify_app_updates"
        internal const val KEY_RADAR_ALERT_CHAT_RANGE = "radar_alert_chat_range"
        internal const val KEY_RADAR_ALERT_DRAW_DISTANCE = "radar_alert_draw_distance"
        internal const val KEY_RADAR_ALERT_REGION = "radar_alert_region"
        internal const val KEY_RADAR_ALERT_LOCAL_CHAT = "radar_alert_local_chat"
        internal const val KEY_RADAR_ALERT_TOAST = "radar_alert_toast"
        internal const val KEY_RADAR_ALERT_SOUND = "radar_alert_sound"
        internal const val KEY_NOTIFY_TONE_PREFIX = "notify_tone_"
        internal const val KEY_NOTIFY_REVISION_PREFIX = "notify_channel_rev_"
        const val INCOMING_VOICE_CALL_TONE_CHANNEL_ID = "voice_incoming_call"
        const val DEFAULT_INCOMING_VOICE_CALL_CHANNEL_REVISION = 2
        const val MISSED_VOICE_CALL_TONE_CHANNEL_ID = "voice_missed_call"
        const val DEFAULT_MISSED_VOICE_CALL_CHANNEL_REVISION = 1
        const val APP_UPDATES_TONE_CHANNEL_ID = "app_updates"
        const val DEFAULT_APP_UPDATES_CHANNEL_REVISION = 1
        internal const val KEY_NOTIFY_CHAT_BUBBLES = "notify_chat_bubbles"
        internal const val KEY_KEYWORD_ALERTS_ENABLED = "keyword_alerts_enabled"
        internal const val KEY_KEYWORD_ALERTS_LIST = "keyword_alerts_list"
        internal const val KEY_KEYWORD_ALERTS_INCLUDE_AVATAR_NAME = "keyword_alerts_include_avatar_name"
        internal const val KEY_KEYWORD_ALERTS_WHOLE_WORDS = "keyword_alerts_whole_words"
        internal const val KEY_KEYWORD_ALERTS_WATCH_LOCAL = "keyword_alerts_watch_local"
        internal const val KEY_KEYWORD_ALERTS_WATCH_PRIVATE_IM = "keyword_alerts_watch_private_im"
        internal const val KEY_KEYWORD_ALERTS_WATCH_GROUP = "keyword_alerts_watch_group"
        internal const val KEY_KEYWORD_ALERTS_HIGHLIGHT_STYLE = "keyword_alerts_highlight_style"
        internal const val KEY_CACHED_GPU_RENDERER = "cached_gpu_renderer"
        internal const val KEY_CACHED_GPU_RENDERER_FINGERPRINT = "cached_gpu_renderer_fingerprint"
        internal const val KEY_RENDER_ATTEMPT_MARKER = "render_attempt_in_progress"
        internal const val KEY_OUTFIT_PINNED_PREFIX = "outfit_pinned_v1_"
        const val KEY_CONTACT_SETS_V1_PREFIX = "contact_sets_v1_"
        internal const val KEY_OUTFIT_METADATA_PREFIX = "outfit_metadata_v1_"

        /** Tri-state notification tone sentinel representing an explicitly silent channel. */
        const val NOTIFICATION_TONE_SILENT = "silent"

        /** Total RAM threshold (4 GiB) below which background 3D world retention defaults to off. */
        const val KEEP_WORLD_IN_BACKGROUND_MIN_RAM_BYTES: Long = 4L * 1024L * 1024L * 1024L

        /**
         * Pure-Kotlin memory-tier resolver for [keepWorldSceneInBackground].
         * Returns `false` on low-RAM devices or devices with under 4 GiB total RAM, otherwise `true`.
         */
        fun resolveDefaultKeepWorldSceneInBackground(
            isLowRamDevice: Boolean,
            totalMemBytes: Long,
        ): Boolean = !isLowRamDevice && (totalMemBytes <= 0L || totalMemBytes >= KEEP_WORLD_IN_BACKGROUND_MIN_RAM_BYTES)

        fun resolveDefaultKeepWorldSceneInBackground(context: Context): Boolean {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return true
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            return resolveDefaultKeepWorldSceneInBackground(
                isLowRamDevice = am.isLowRamDevice,
                totalMemBytes = memInfo.totalMem,
            )
        }

        /** Returns `true` when [uri] represents the explicit silent notification tone sentinel. */
        fun isSilentNotificationTone(uri: String?): Boolean = uri?.trim().equals(NOTIFICATION_TONE_SILENT, ignoreCase = true)

        /**
         * Normalizes a notification tone selection into its tri-state representation:
         * `null` for Default (absent/blank), [NOTIFICATION_TONE_SILENT] for Silent, or a trimmed custom URI.
         */
        fun normalizeNotificationToneUri(uri: String?): String? {
            val clean = uri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return if (clean.equals(NOTIFICATION_TONE_SILENT, ignoreCase = true)) {
                NOTIFICATION_TONE_SILENT
            } else {
                clean
            }
        }

        fun readAppLanguageTag(context: Context): String {
            val sp = context.getSharedPreferences("linkpoint", Context.MODE_PRIVATE)
            val canonical = sp.getString(KEY_APP_LANGUAGE_TAG, "").orEmpty()
            if (canonical.isNotBlank()) {
                return app.linkpoint.viewer.locale.AppLocaleController.normalizeStoredTag(canonical)
            }
            val legacy = sp.getString(KEY_APP_LOCALE_TAGS, "").orEmpty()
            return app.linkpoint.viewer.locale.AppLocaleController.normalizeStoredTag(legacy)
        }
    }

    fun loadCustomGrids(): List<Grid> = Grid.decodeCustomList(sp.getString("custom_grids", null))
    fun saveCustomGrids(list: List<Grid>) = sp.edit { putString("custom_grids", Grid.encodeCustomList(list)) }

    fun addCustomGrid(grid: Grid): List<Grid> {
        val normalizedUrl = runCatching { LoginClient.normalizeLoginUri(grid.loginUrl) }.getOrDefault(grid.loginUrl)
        val updated = loadCustomGrids().filterNot { it.key == grid.key || it.loginUrl == normalizedUrl } + grid
        saveCustomGrids(updated)
        return loadCustomGrids()
    }

    fun removeCustomGrid(key: String): List<Grid> {
        val rawTrimmed = key.trim()
        val cleanKey = rawTrimmed.lowercase(Locale.US)
        if (cleanKey.isEmpty()) return loadCustomGrids()
        val existing = loadCustomGrids()
        val removed = existing.firstOrNull { it.key.trim().lowercase(Locale.US) == cleanKey }
        val updated = existing.filterNot { it.key.trim().lowercase(Locale.US) == cleanKey }
        val gridScope = if (removed != null) GridCacheKey.fromGrid(removed) else GridCacheKey.fromIdentity(cleanKey)
        val scopes = buildSet {
            add(gridScope)
            add(GridCacheKey.fromIdentity(cleanKey))
            add(ChatLogStore.sanitizeKey(cleanKey))
        }
        val mfaPrefixes = buildSet {
            add(AccountKey.mfaCustomPrefix(cleanKey))
            add(AccountKey.mfaCustomPrefix(gridScope))
        }
        val pwdPrefixes = buildSet {
            add(AccountKey.passwordCustomPrefix(cleanKey))
            add(AccountKey.passwordCustomPrefix(gridScope))
        }
        val tosExactKeys = buildSet {
            add("tos_accepted_$cleanKey")
            add("tos_accepted_$gridScope")
            if (rawTrimmed.isNotEmpty()) add("tos_accepted_$rawTrimmed")
        }
        val matchingKeys = sp.all.keys.filter { storedKey ->
            mfaPrefixes.any { storedKey.startsWith(it) } ||
                pwdPrefixes.any { storedKey.startsWith(it) } ||
                tosExactKeys.any { storedKey.equals(it, ignoreCase = true) } ||
                matchesFixedSuffixScopedKey(storedKey, "mute_raw_", scopes) ||
                matchesFixedSuffixScopedKey(storedKey, "mute_crc_", scopes) ||
                matchesFixedSuffixScopedKey(storedKey, "notifications_", scopes) ||
                matchesFixedSuffixScopedKey(storedKey, "cached_favorites_", scopes) ||
                matchesFixedSuffixScopedKey(storedKey, "avatar_hover_z_", scopes) ||
                matchesAccountScopedKey(storedKey, "ao_profile_", scopes) ||
                matchesAccountScopedKey(storedKey, "asset_blacklist_v1_", scopes) ||
                matchesAccountScopedKey(storedKey, KEY_OUTFIT_PINNED_PREFIX, scopes) ||
                matchesAccountScopedKey(storedKey, KEY_CONTACT_SETS_V1_PREFIX, scopes) ||
                matchesAccountScopedKey(storedKey, KEY_OUTFIT_METADATA_PREFIX, scopes) ||
                matchesAccountScopedKey(storedKey, KEY_LINDEN_SPEND_GUARDRAILS_V1_PREFIX, scopes) ||
                scopes.any { scope ->
                    storedKey == "recent_teleports_$scope" ||
                        storedKey == "avatar_overrides_v2_$scope" ||
                        storedKey == "${KEY_CONTACTS_V2_PREFIX}$scope" ||
                        storedKey == "${KEY_RLVA_TRUSTED_OWNERS_V2_PREFIX}$scope" ||
                        storedKey == "${KEY_LOVENSE_TRUSTED_OWNERS_V2_PREFIX}$scope" ||
                        storedKey == "${KEY_CHAT_TRANSLATION_AUTO_THREADS_V2_PREFIX}$scope" ||
                        storedKey == "${KEY_GROUP_CHAT_MUTE_RULES_PREFIX}$scope" ||
                        storedKey == "${KEY_ACCOUNT_MATURITY_RATING_V2_PREFIX}$scope"
                }
        }
        val currentSavedAccounts = loadSavedAccounts()
        val filteredSavedAccounts = currentSavedAccounts.filterNot { profile ->
            val profileGrid = profile.gridKey.trim().lowercase(Locale.US)
            profileGrid == cleanKey || canonicalGridCacheKey(profileGrid, existing) == gridScope
        }
        val savedAccountsChanged = filteredSavedAccounts.size != currentSavedAccounts.size
        val resetGrid = gridKey.trim().lowercase(Locale.US) == cleanKey
        sp.edit {
            putString("custom_grids", Grid.encodeCustomList(updated))
            if (savedAccountsChanged) {
                putString("saved_account_profiles", SavedAccountCodec.encode(filteredSavedAccounts))
            }
            for (storedKey in matchingKeys) {
                remove(storedKey)
            }
            if (resetGrid) {
                putString("grid", Grid.AGNI.key)
            }
        }
        if (resetGrid || activeGridCacheKey == gridScope) {
            activeGridCacheKey = GridCacheKey.fromGrid(Grid.AGNI)
        }
        return updated
    }

    fun loadContacts(gridScope: String = activeGridCacheKey): List<Contact> {
        val scope = resolveGridScope(gridScope)
        val canonicalKey = "${KEY_CONTACTS_V2_PREFIX}$scope"
        if (sp.contains(canonicalKey)) {
            return Contacts.decode(sp.getString(canonicalKey, null))
        }
        if (sp.contains(KEY_CONTACTS_LEGACY)) {
            val decoded = Contacts.decode(sp.getString(KEY_CONTACTS_LEGACY, null))
            sp.edit {
                if (decoded.isNotEmpty()) {
                    putString(canonicalKey, Contacts.encode(decoded))
                }
                remove(KEY_CONTACTS_LEGACY)
            }
            return decoded
        }
        return emptyList()
    }

    fun saveContacts(
        list: List<Contact>,
        gridScope: String = activeGridCacheKey,
    ) {
        val scope = resolveGridScope(gridScope)
        val canonicalKey = "${KEY_CONTACTS_V2_PREFIX}$scope"
        sp.edit {
            putString(canonicalKey, Contacts.encode(list))
            if (sp.contains(KEY_CONTACTS_LEGACY)) {
                remove(KEY_CONTACTS_LEGACY)
            }
        }
    }

    /** Firestorm-compatible RLVa protocol support — strictly OFF by default. */
    var rlvaEnabled: Boolean
        get() = sp.getBoolean("rlva_enabled", false)
        set(v) = sp.edit { putBoolean("rlva_enabled", v) }

    /** Policy controlling which object owners may issue RLVa `@commands` (defaults to [RlvaOwnerVerificationMode.OWNER_ONLY]). */
    var rlvaOwnerVerificationMode: RlvaOwnerVerificationMode
        get() = RlvaOwnerVerificationMode.fromKey(sp.getString("rlva_owner_verification_mode", null))
        set(v) = sp.edit { putString("rlva_owner_verification_mode", v.name) }

    fun loadRlvaTrustedOwners(gridScope: String = activeGridCacheKey): Set<UUID> {
        val scope = resolveGridScope(gridScope)
        val canonicalKey = "${KEY_RLVA_TRUSTED_OWNERS_V2_PREFIX}$scope"
        if (sp.contains(canonicalKey)) {
            return decodeRlvaTrustedOwners(sp.getString(canonicalKey, null))
        }
        if (sp.contains(KEY_RLVA_TRUSTED_OWNERS_LEGACY)) {
            val decoded = decodeRlvaTrustedOwners(sp.getString(KEY_RLVA_TRUSTED_OWNERS_LEGACY, null))
            sp.edit {
                if (decoded.isNotEmpty()) {
                    putString(canonicalKey, encodeRlvaTrustedOwners(decoded))
                }
                remove(KEY_RLVA_TRUSTED_OWNERS_LEGACY)
            }
            return decoded
        }
        return emptySet()
    }

    fun saveRlvaTrustedOwners(
        owners: Set<UUID>,
        gridScope: String = activeGridCacheKey,
    ) {
        val scope = resolveGridScope(gridScope)
        val canonicalKey = "${KEY_RLVA_TRUSTED_OWNERS_V2_PREFIX}$scope"
        val encoded = encodeRlvaTrustedOwners(owners)
        sp.edit {
            putString(canonicalKey, encoded)
            if (sp.contains(KEY_RLVA_TRUSTED_OWNERS_LEGACY)) {
                remove(KEY_RLVA_TRUSTED_OWNERS_LEGACY)
            }
        }
    }

    private fun decodeRlvaTrustedOwners(raw: String?): Set<UUID> {
        val text = raw.orEmpty()
        if (text.isBlank()) return emptySet()
        return text.split(',')
            .mapNotNull { token -> runCatching { UUID.fromString(token.trim()) }.getOrNull() }
            .filterTo(LinkedHashSet()) { it != RlvaEngine.NULL_UUID }
    }

    private fun encodeRlvaTrustedOwners(owners: Set<UUID>): String = owners
        .filter { it != RlvaEngine.NULL_UUID }
        .map { it.toString() }
        .sorted()
        .joinToString(",")

    // ---- Lovense Standard API local bridge (delegated to PrefsLovense.kt) ----
    var lovenseEnabled: Boolean
        get() = readLovenseEnabled()
        set(v) = writeLovenseEnabled(v)

    var lovenseHost: String
        get() = readLovenseHost()
        set(v) = writeLovenseHost(v)

    var lovenseHttpPort: Int
        get() = readLovenseHttpPort()
        set(v) = writeLovenseHttpPort(v)

    var lovenseHttpsPort: Int
        get() = readLovenseHttpsPort()
        set(v) = writeLovenseHttpsPort(v)

    var lovenseUseHttps: Boolean
        get() = readLovenseUseHttps()
        set(v) = writeLovenseUseHttps(v)

    var lovenseIntensityCap: Int
        get() = readLovenseIntensityCap()
        set(v) = writeLovenseIntensityCap(v)

    fun loadLovenseTrustedOwners(gridScope: String = activeGridCacheKey): Set<UUID> = readLovenseTrustedOwners(gridScope)

    fun saveLovenseTrustedOwners(
        owners: Set<UUID>,
        gridScope: String = activeGridCacheKey,
    ) = writeLovenseTrustedOwners(owners, gridScope)

    fun loadLovenseConfig(gridScope: String = activeGridCacheKey): app.linkpoint.core.tools.LovenseConfig = readLovenseConfig(gridScope)

    /** Configurable GPU texture VRAM budget in megabytes (64..1024 MB, default 256 MB). */
    var vramBudgetMb: Int
        get() = sp.getInt("vram_budget_mb", deviceTierDefaults.vramBudgetMb).coerceIn(64, 1024)
        set(v) = sp.edit { putInt("vram_budget_mb", v.coerceIn(64, 1024)) }

    /** Maximum decoded texture dimension in pixels ({128, 256, 512, 1024}, tier-aware default). */
    var maxTextureDimension: Int
        get() = app.linkpoint.viewer.world.WorldRenderOptimization.clampMaxTextureDimension(
            sp.getInt(
                "max_texture_dimension",
                deviceTierDefaults.maxTextureDimension,
            ),
        )
        set(v) = sp.edit {
            putInt(
                "max_texture_dimension",
                app.linkpoint.viewer.world.WorldRenderOptimization.clampMaxTextureDimension(v),
            )
        }

    /** Max avatar render complexity (ARC) before JellyDoll fallback (20k..350k, default 120k). */
    var maxAvatarComplexity: Int
        get() = sp.getInt("max_avatar_complexity", deviceTierDefaults.maxAvatarComplexity)
            .coerceIn(20_000, 350_000)
        set(v) = sp.edit { putInt("max_avatar_complexity", v.coerceIn(20_000, 350_000)) }

    /** OpenXR-ready stereoscopic side-by-side preview toggle (off by default). */
    var stereoPreviewEnabled: Boolean
        get() = sp.getBoolean("stereo_preview_enabled", false)
        set(v) = sp.edit { putBoolean("stereo_preview_enabled", v) }

    /** Hardware GPU bone skinning via Filament's skinning variant of core prim materials (on by default). */
    var gpuSkinningEnabled: Boolean
        get() = sp.getBoolean("gpu_skinning_enabled", true)
        set(v) = sp.edit { putBoolean("gpu_skinning_enabled", v) }

    /** Directional Sun/Moon shadow map resolution multiplier (0.5x..1.5x, default 1.0x). */
    var shadowResolutionScale: Float
        get() = sp.getFloat("shadow_resolution_scale", deviceTierDefaults.shadowResolutionScale)
            .coerceIn(0.5f, 1.5f)
        set(v) = sp.edit { putFloat("shadow_resolution_scale", v.coerceIn(0.5f, 1.5f)) }

    /** 3D viewport draw distance in meters (64..256 m, default 160 m). */
    var drawDistanceMeters: Float
        get() = sp.getFloat(
            "draw_distance_meters",
            deviceTierDefaults.drawDistanceMeters,
        ).coerceIn(
            app.linkpoint.viewer.world.WorldRenderOptimization.MIN_DRAW_DISTANCE_METERS,
            app.linkpoint.viewer.world.WorldRenderOptimization.MAX_DRAW_DISTANCE_METERS,
        )
        set(v) = sp.edit {
            putFloat(
                "draw_distance_meters",
                app.linkpoint.viewer.world.WorldRenderOptimization.clampDrawDistance(v),
            )
        }

    /** Maximum rendered objects in the 3D scene (300..2000, default 1200). */
    var maxDrawnObjects: Int
        get() = sp.getInt(
            "max_drawn_objects",
            deviceTierDefaults.maxDrawnObjects,
        ).coerceIn(
            app.linkpoint.viewer.world.WorldRenderOptimization.MIN_DRAWN_OBJECTS,
            app.linkpoint.viewer.world.WorldRenderOptimization.MAX_DRAWN_OBJECTS,
        )
        set(v) = sp.edit {
            putInt(
                "max_drawn_objects",
                app.linkpoint.viewer.world.WorldRenderOptimization.clampMaxObjects(v),
            )
        }

    /** Mesh Level-of-Detail bias factor (`RenderVolumeLODFactor`, 0.5x..2.0x, default 1.0x). */
    var lodFactor: Float
        get() = sp.getFloat(
            "mesh_lod_factor",
            deviceTierDefaults.lodFactor,
        ).coerceIn(
            app.linkpoint.viewer.world.WorldRenderOptimization.MIN_LOD_FACTOR,
            app.linkpoint.viewer.world.WorldRenderOptimization.MAX_LOD_FACTOR,
        )
        set(v) = sp.edit {
            putFloat(
                "mesh_lod_factor",
                app.linkpoint.viewer.world.WorldRenderOptimization.clampLodFactor(v),
            )
        }

    /** Filament GPU-timed dynamic resolution scaling (on by default for smoother mobile framerates). */
    var dynamicResolutionEnabled: Boolean
        get() = sp.getBoolean("dynamic_resolution_enabled", true)
        set(v) = sp.edit { putBoolean("dynamic_resolution_enabled", v) }

    /** Battery Saver mode: reduces 3D render resolution (50%–72% scale) and caps framerate to 30 FPS. */
    var batterySaverEnabled: Boolean
        get() = sp.getBoolean("battery_saver_enabled", false)
        set(v) = sp.edit { putBoolean("battery_saver_enabled", v) }

    /** V-Sync & frame pacing policy (`adaptive`, `strict`, `low_latency`; default `adaptive`). */
    var vsyncModeKey: String
        get() = sp.getString("vsync_mode", app.linkpoint.viewer.world.VSyncMode.DEFAULT.key)
            ?: app.linkpoint.viewer.world.VSyncMode.DEFAULT.key
        set(v) = sp.edit { putString("vsync_mode", app.linkpoint.viewer.world.VSyncMode.byKey(v).key) }

    /** Decoupled user frame-rate cap (`auto`, `24`, `30`, `45`, `60`; default `auto`). */
    var frameRateCapKey: String
        get() = sp.getString("frame_rate_cap", deviceTierDefaults.frameRateCapKey)
            ?: deviceTierDefaults.frameRateCapKey
        set(v) = sp.edit { putString("frame_rate_cap", app.linkpoint.viewer.world.FrameRateCap.byKey(v).key) }

    /** Predictive frustum mipmap preloading: preloads low-res mipmaps before objects enter the viewport. */
    var predictiveTexturePreloading: Boolean
        get() = sp.getBoolean("predictive_texture_preloading", deviceTierDefaults.predictiveTexturePreloading)
        set(v) = sp.edit { putBoolean("predictive_texture_preloading", v) }

    /** One-time flag recording whether startup hardware-tier graphics defaults have been bootstrapped. */
    var graphicsAutoTierApplied: Boolean
        get() = sp.getBoolean("graphics_auto_tier_applied_v1", false)
        set(v) = sp.edit { putBoolean("graphics_auto_tier_applied_v1", v) }

    /** Persist all fields of [snapshot] into SharedPreferences in a single batched edit. */
    fun applyGraphicsSnapshot(snapshot: app.linkpoint.viewer.world.GraphicsQualitySnapshot) {
        val s = snapshot.clamped()
        sp.edit {
            putFloat("draw_distance_meters", s.drawDistanceMeters)
            putInt("max_drawn_objects", s.maxDrawnObjects)
            putFloat("mesh_lod_factor", s.lodFactor)
            putBoolean("dynamic_resolution_enabled", s.dynamicResolutionEnabled)
            putInt("shadow_detail", s.shadowDetail)
            putFloat("shadow_resolution_scale", s.shadowResolutionScale)
            putBoolean("glow_on", s.glowOn)
            putInt("bounce_light_level", s.bounceLightLevel)
            putBoolean("adaptive_exposure", s.adaptiveExposure)
            putBoolean("dynamic_sky_ibl", s.dynamicSkyIbl)
            putBoolean("gpu_skinning_enabled", s.gpuSkinningEnabled)
            putInt("vram_budget_mb", s.vramBudgetMb)
            putInt("max_texture_dimension", s.maxTextureDimension)
            putInt("max_avatar_complexity", s.maxAvatarComplexity)
            putString("anti_aliasing_mode", s.antiAliasingMode.key)
            putString("ssao_quality", s.ssaoQuality.key)
            putBoolean("ssr_enabled", s.ssrEnabled)
            putBoolean("keep_world_scene_in_background", s.keepWorldSceneInBackground)
            putBoolean("predictive_texture_preloading", s.predictiveTexturePreloading)
            putBoolean("aurora_god_rays_enabled", s.auroraGodRaysEnabled)
            putBoolean("aurora_sky_enabled", s.auroraSkyEnabled)
        }
    }

    /** User-saved named Second Life–style graphics presets (JSON). */
    fun loadSavedGraphicsPresets(): List<app.linkpoint.viewer.world.SavedGraphicsPreset> = app.linkpoint.viewer.world.SavedGraphicsPresetCodec.decode(sp.getString("saved_graphics_presets_v1", null))

    fun saveSavedGraphicsPresets(presets: List<app.linkpoint.viewer.world.SavedGraphicsPreset>) {
        sp.edit {
            putString("saved_graphics_presets_v1", app.linkpoint.viewer.world.SavedGraphicsPresetCodec.encode(presets))
        }
    }

    /** Saved Phototools camera bookmarks (versioned JSON, bounded to 50 entries). */
    fun loadCameraBookmarks(): List<app.linkpoint.core.scene.CameraBookmark> {
        val rawV1 = sp.getString("camera_bookmarks_v1", null)
        if (!rawV1.isNullOrBlank()) return CameraBookmarkCodec.decode(rawV1)
        return CameraBookmarkCodec.decode(sp.getString("phototools_camera_bookmarks_json", null))
    }

    fun saveCameraBookmarks(bookmarks: List<app.linkpoint.core.scene.CameraBookmark>) {
        sp.edit {
            putString("camera_bookmarks_v1", CameraBookmarkCodec.encode(bookmarks))
        }
    }

    /** Per-resident JellyDoll / Always-Render overrides (versioned LRU JSON, bounded to 500 entries), scoped per grid. */
    fun loadAvatarOverrides(gridScope: String = activeGridCacheKey): Map<UUID, app.linkpoint.core.scene.AvatarRenderOverride> {
        val scope = resolveGridScope(gridScope)
        val canonicalKey = "avatar_overrides_v2_$scope"
        if (sp.contains(canonicalKey)) {
            return AvatarOverrideCodec.decode(sp.getString(canonicalKey, null))
        }
        if (sp.contains("avatar_overrides_v1")) {
            val legacyRaw = sp.getString("avatar_overrides_v1", null)
            val decoded = AvatarOverrideCodec.decode(legacyRaw)
            sp.edit {
                if (decoded.isNotEmpty()) {
                    putString(canonicalKey, AvatarOverrideCodec.encode(decoded))
                }
                remove("avatar_overrides_v1")
            }
            return decoded
        }
        return emptyMap()
    }

    fun saveAvatarOverrides(
        overrides: Map<UUID, app.linkpoint.core.scene.AvatarRenderOverride>,
        gridScope: String = activeGridCacheKey,
    ) {
        val scope = resolveGridScope(gridScope)
        val canonicalKey = "avatar_overrides_v2_$scope"
        sp.edit {
            putString(canonicalKey, AvatarOverrideCodec.encode(overrides))
            if (sp.contains("avatar_overrides_v1")) {
                remove("avatar_overrides_v1")
            }
        }
    }

    /** Per-pack LpLayoutPackSwitcher namespaced panel/slot override map (versioned JSON). */
    var layoutPackOverrides: Map<String, String>
        get() = LayoutPackOverridesCodec.decode(sp.getString("layout_pack_overrides_v1", null))
        set(v) = sp.edit {
            putString("layout_pack_overrides_v1", LayoutPackOverridesCodec.encode(v))
        }

    /** OpenXR stereo Interpupillary Distance in millimeters (55..74 mm, default 64 mm). */
    var xrIpdMm: Float
        get() = sp.getFloat("xr_ipd_mm", 64f).coerceIn(55f, 74f)
        set(v) = sp.edit { putFloat("xr_ipd_mm", v.coerceIn(55f, 74f)) }

    /** Use hardware IMU rotation vector sensor for stereo/OpenXR head tracking. */
    var xrHeadTrackingEnabled: Boolean
        get() = sp.getBoolean("xr_head_tracking_enabled", true)
        set(v) = sp.edit { putBoolean("xr_head_tracking_enabled", v) }

    /** Use hardware rotation vector sensor for handheld mono camera look (default off). */
    var handheldGyroEnabled: Boolean
        get() = sp.getBoolean("handheld_gyro_enabled", false)
        set(v) = sp.edit { putBoolean("handheld_gyro_enabled", v) }

    /** Serialized editable keyboard & game controller InputConfig. */
    var inputConfigRaw: String?
        get() = sp.getString("input_config_v1", null)
        set(v) = sp.edit { putString("input_config_v1", v) }

    /** Automatic local crash, native-exit/ANR, and error capture (enabled by default). */
    var bugAutoCaptureEnabled: Boolean
        get() = sp.getBoolean("bug_auto_capture", true)
        set(v) = sp.edit { putBoolean("bug_auto_capture", v) }

    /** Automatic background HTTPS upload of sanitized bug reports to [bugUploadEndpoint] (enabled by default). */
    var bugAutoUploadEnabled: Boolean
        get() = sp.getBoolean("bug_auto_upload", true)
        set(v) = sp.edit { putBoolean("bug_auto_upload", v) }

    /** Automatically export sanitized Markdown bug reports to the Downloads/Linkpoint folder (Android 10+). */
    var bugAutoSaveDownloadsEnabled: Boolean
        get() = sp.getBoolean("bug_auto_save_downloads", false)
        set(v) = sp.edit { putBoolean("bug_auto_save_downloads", v) }

    /**
     * Bug collector endpoint URL. Defaults to [app.linkpoint.viewer.BuildConfig.BUG_REPORT_ENDPOINT]
     * when unset, while permitting explicit user overrides or clearing to disable upload.
     */
    var bugUploadEndpoint: String
        get() = if (!sp.contains("bug_upload_endpoint")) {
            app.linkpoint.viewer.BuildConfig.BUG_REPORT_ENDPOINT
        } else {
            sp.getString("bug_upload_endpoint", "") ?: ""
        }
        set(v) = sp.edit { putString("bug_upload_endpoint", v) }

    /** Tag of a GitHub release the user chose to skip ("" = none). A newer release has a different tag and still pops up. */
    var updateSkippedTag: String
        get() = sp.getString("update_skipped_tag", "") ?: ""
        set(v) = sp.edit { putString("update_skipped_tag", v) }

    /** When the last GitHub update check ran; automatic checks throttle to one per 6 h. */
    var updateLastCheckMs: Long
        get() = sp.getLong("update_last_check_ms", 0L)
        set(v) = sp.edit { putLong("update_last_check_ms", v) }

    /** Timestamp of the most recent Android ApplicationExitInfo already recorded. */
    var bugLastExitTimestampMs: Long
        get() = sp.getLong("bug_last_exit_ts", 0L)
        set(v) = sp.edit { putLong("bug_last_exit_ts", v) }

    /** Quick-touch mode: tapping an in-world object immediately sends face Touch without opening the context sheet first. */
    var quickTouchEnabled: Boolean
        get() = sp.getBoolean("quick_touch_enabled", false)
        set(v) = sp.edit { putBoolean("quick_touch_enabled", v) }

    /** Anchored 8-slice radial pie menu on in-world object/avatar picks (when false, opens WorldActionSheet directly). */
    var radialPieMenuEnabled: Boolean
        get() = sp.getBoolean("radial_pie_menu_enabled", true)
        set(v) = sp.edit { putBoolean("radial_pie_menu_enabled", v) }

    /** Tactile haptic feedback for 3D viewport interactions, HUD controls, and settings toggles. */
    var hapticFeedbackEnabled: Boolean
        get() = sp.getBoolean("haptic_feedback_enabled", true)
        set(v) = sp.edit { putBoolean("haptic_feedback_enabled", v) }

    /** Textured phone LRA waveforms for Second Life world events (collisions, teleports, payments, sit, landing). */
    var worldHapticsEnabled: Boolean
        get() = sp.getBoolean("world_haptics_enabled", true)
        set(v) = sp.edit { putBoolean("world_haptics_enabled", v) }

    /** Dual-motor Bluetooth gamepad rumble routed to the active controller on API 31+. */
    var gamepadRumbleEnabled: Boolean
        get() = sp.getBoolean("gamepad_rumble_enabled", true)
        set(v) = sp.edit { putBoolean("gamepad_rumble_enabled", v) }

    /** Intensity multiplier (`0.0f..1.0f`) for world event phone haptics and gamepad rumble. */
    var worldHapticsIntensity: Float
        get() = sp.getFloat("world_haptics_intensity", 0.8f).coerceIn(0f, 1f)
        set(v) = sp.edit { putFloat("world_haptics_intensity", v.coerceIn(0f, 1f)) }

    /** Quiet mode immediately suppresses world event vibrations without disabling UI touch haptics. */
    var worldHapticsQuietMode: Boolean
        get() = sp.getBoolean("world_haptics_quiet_mode", false)
        set(v) = sp.edit { putBoolean("world_haptics_quiet_mode", v) }

    /** In-app reduced motion toggle (supplements Android Settings.Global.ANIMATOR_DURATION_SCALE). */
    var reduceMotionEnabled: Boolean
        get() = sp.getBoolean("reduce_motion_enabled", false)
        set(v) = sp.edit { putBoolean("reduce_motion_enabled", v) }

    /** Developer Mode: reveals the floating 3D Scene Inspector & Self-Diagnostic Sweep on the World view. */
    var developerModeEnabled: Boolean
        get() = sp.getBoolean("developer_mode_enabled", false)
        set(v) = sp.edit { putBoolean("developer_mode_enabled", v) }

    /** Performance Monitor Overlay: shows expanded live FPS, frame time, draw, VRAM, and preloader metrics on WorldScreen. */
    var performanceMonitorEnabled: Boolean
        get() = sp.getBoolean("performance_monitor_enabled", false)
        set(v) = sp.edit { putBoolean("performance_monitor_enabled", v) }

    /** Compact render stats HUD strip (Filament/OpenGL ES FPS, avatars, meshes, VRAM) toggled from World Tools. */
    var showRenderStats: Boolean
        get() = sp.getBoolean("show_render_stats", false)
        set(v) = sp.edit { putBoolean("show_render_stats", v) }

    /** Hide own avatar and worn body attachments when camera is in Mouselook mode. */
    var hideSelfInMouselook: Boolean
        get() = sp.getBoolean("hide_self_in_mouselook", true)
        set(v) = sp.edit { putBoolean("hide_self_in_mouselook", v) }

    /**
     * ID of the latest unacknowledged fatal/native crash report awaiting user review on LoginScreen.
     * Written via [setUnacknowledgedCrashIdSync] (`commit = true`) inside `UncaughtExceptionHandler` so
     * it is guaranteed to flush before the OS terminates the crashing process.
     */
    val unacknowledgedCrashId: String?
        get() = sp.getString("bug_unacknowledged_crash_id", null)?.takeIf { it.isNotBlank() }

    /**
     * Async update using `apply()` for normal UI and background-worker paths.
     * Reserve [setUnacknowledgedCrashIdSync] (`commit = true`) strictly for the dying
     * `UncaughtExceptionHandler` path so the UI thread never blocks on disk flushes.
     */
    fun setUnacknowledgedCrashId(reportId: String?) {
        val normalized = reportId?.takeIf { it.isNotBlank() }
        if (normalized == unacknowledgedCrashId) return
        sp.edit {
            if (normalized == null) {
                remove("bug_unacknowledged_crash_id")
            } else {
                putString("bug_unacknowledged_crash_id", normalized)
            }
        }
    }

    @android.annotation.SuppressLint("ApplySharedPref")
    fun setUnacknowledgedCrashIdSync(reportId: String?) {
        sp.edit(commit = true) {
            if (reportId.isNullOrBlank()) {
                remove("bug_unacknowledged_crash_id")
            } else {
                putString("bug_unacknowledged_crash_id", reportId)
            }
        }
    }

    /** Load the cached pipe-delimited mute list and CRC for [agentId] on [gridScope], or null when uncached. */
    fun loadCachedMuteList(agentId: UUID, gridScope: String = activeGridCacheKey): app.linkpoint.core.model.CachedMuteList? {
        val scope = resolveGridScope(gridScope)
        val rawKey = "mute_raw_${scope}_$agentId"
        val crcKey = "mute_crc_${scope}_$agentId"
        if (!sp.contains(rawKey) && !sp.contains(crcKey)) return null
        val raw = sp.getString(rawKey, "") ?: ""
        val crc = sp.getLong(crcKey, app.linkpoint.core.model.MuteListCodec.crc32(raw)) and 0xFFFFFFFFL
        return app.linkpoint.core.model.CachedMuteList(raw, crc)
    }

    /** Persist the pipe-delimited mute list text and its `LLCRC` for [agentId] on [gridScope]. */
    fun saveCachedMuteList(agentId: UUID, rawText: String, crc: Long, gridScope: String = activeGridCacheKey) {
        val scope = resolveGridScope(gridScope)
        val u32 = crc and 0xFFFFFFFFL
        sp.edit {
            putString("mute_raw_${scope}_$agentId", rawText)
            putLong("mute_crc_${scope}_$agentId", u32)
            if (sp.contains("last_mute_crc")) {
                remove("last_mute_crc")
            }
        }
    }

    /** [app.linkpoint.core.model.MuteCacheStore] backed by SharedPreferences, isolated per active grid. */
    val muteCacheStore: app.linkpoint.core.model.MuteCacheStore = object : app.linkpoint.core.model.MuteCacheStore {
        override fun load(agentId: UUID) = loadCachedMuteList(agentId)
        override fun save(agentId: UUID, rawText: String, crc: Long) = saveCachedMuteList(agentId, rawText, crc)
    }

    /** Load persisted per-agent Notification Center items and Do Not Disturb state for [gridScope]. */
    fun loadNotifications(agentId: UUID, gridScope: String = activeGridCacheKey): app.linkpoint.core.model.PersistedNotifications? {
        val scope = resolveGridScope(gridScope)
        val raw = sp.getString("notifications_${scope}_$agentId", null) ?: return null
        return app.linkpoint.core.model.NotificationCodec.decode(raw)
    }

    /** Persist per-agent Notification Center items (capped at 200) and Do Not Disturb state for [gridScope]. */
    fun saveNotifications(agentId: UUID, state: app.linkpoint.core.model.PersistedNotifications, gridScope: String = activeGridCacheKey) {
        val scope = resolveGridScope(gridScope)
        val encoded = app.linkpoint.core.model.NotificationCodec.encode(state)
        sp.edit { putString("notifications_${scope}_$agentId", encoded) }
    }

    /** [app.linkpoint.core.model.NotificationStore] backed by SharedPreferences. */
    val notificationStore: app.linkpoint.core.model.NotificationStore = object : app.linkpoint.core.model.NotificationStore {
        override fun load(agentId: UUID) = loadNotifications(agentId)
        override fun save(agentId: UUID, state: app.linkpoint.core.model.PersistedNotifications) = saveNotifications(agentId, state)
    }

    /**
     * Purges ephemeral per-grid session caches (`mute_raw_*`, `mute_crc_*`, `last_mute_crc`,
     * `notifications_*`, `cached_favorites_*`, `recent_teleports_*`) for [gridCacheKey] only
     * (covering both canonical and legacy key variants) while preserving shared app preferences,
     * credentials, ToS flags, and user-authored settings.
     */
    fun clearGridSessionCaches(gridCacheKey: String) {
        val customGrids = loadCustomGrids()
        val canonicalScope = resolveGridScope(gridCacheKey, customGrids)
        val rawLower = gridCacheKey.trim().lowercase(Locale.US)
        val scopes = buildSet {
            add(canonicalScope)
            if (rawLower.isNotEmpty()) {
                add(ChatLogStore.sanitizeKey(rawLower))
            }
            if (canonicalScope == Grid.LOCAL.key) {
                add(Grid.LEGACY_MOCK_KEY)
            }
            for (g in customGrids) {
                val gKey = g.key.trim().lowercase(Locale.US)
                if (GridCacheKey.fromGrid(g) == canonicalScope || gKey == rawLower) {
                    add(ChatLogStore.sanitizeKey(gKey))
                    add(GridCacheKey.fromIdentity(gKey))
                }
            }
        }
        val keysToRemove = sp.all.keys.filter { storedKey ->
            storedKey == "last_mute_crc" ||
                matchesFixedSuffixScopedKey(storedKey, "mute_raw_", scopes) ||
                matchesFixedSuffixScopedKey(storedKey, "mute_crc_", scopes) ||
                matchesFixedSuffixScopedKey(storedKey, "notifications_", scopes) ||
                matchesFixedSuffixScopedKey(storedKey, "cached_favorites_", scopes) ||
                scopes.any { scope ->
                    storedKey == "recent_teleports_$scope" ||
                        storedKey == "${KEY_ACCOUNT_MATURITY_RATING_V2_PREFIX}$scope"
                }
        }
        if (keysToRemove.isEmpty()) return
        sp.edit {
            for (k in keysToRemove) {
                remove(k)
            }
        }
    }

    private fun matchesFixedSuffixScopedKey(
        storedKey: String,
        prefix: String,
        scopes: Set<String>,
    ): Boolean {
        if (!storedKey.startsWith(prefix)) return false
        val remainder = storedKey.substring(prefix.length)
        val sepIdx = remainder.lastIndexOf('_')
        if (sepIdx <= 0) return false
        val keyScope = remainder.substring(0, sepIdx)
        return keyScope in scopes
    }

    private fun matchesAccountScopedKey(
        storedKey: String,
        prefix: String,
        scopes: Set<String>,
    ): Boolean {
        if (!storedKey.startsWith(prefix)) return false
        val remainder = storedKey.substring(prefix.length)
        val canonical = ChatLogStore.parseCanonicalAccountScope(remainder)
        if (canonical != null) {
            return canonical.first in scopes
        }
        return scopes.any { scope -> remainder.startsWith("${scope}_") }
    }

    /**
     * Purges ephemeral session caches (`mute_raw_*`, `mute_crc_*`, `last_mute_crc`,
     * `notifications_*`, `cached_favorites_*`, `recent_teleports_*`) across ALL grids while
     * preserving shared app preferences, credentials, ToS flags, and user-authored settings.
     */
    fun clearAllGridSessionCaches() {
        val keysToRemove = sp.all.keys.filter { storedKey ->
            storedKey == "last_mute_crc" ||
                storedKey == KEY_ACCOUNT_MATURITY_RATING ||
                storedKey.startsWith(KEY_ACCOUNT_MATURITY_RATING_V2_PREFIX) ||
                storedKey.startsWith("mute_raw_") ||
                storedKey.startsWith("mute_crc_") ||
                storedKey.startsWith("notifications_") ||
                storedKey.startsWith("cached_favorites_") ||
                storedKey.startsWith("recent_teleports_")
        }
        if (keysToRemove.isEmpty()) return
        sp.edit {
            for (k in keysToRemove) {
                remove(k)
            }
        }
    }

    /** Total disk cache cap across sounds, streaming, textures, meshes/assets, & downloads (256 MB .. 100 GB). */
    var cacheTotalLimitMb: Int
        get() = sp.getInt("cache_total_limit_mb", deviceTierDefaults.cacheTotalLimitMb)
            .coerceIn(AssetCacheManager.MIN_TOTAL_CACHE_MB, AssetCacheManager.MAX_TOTAL_CACHE_MB)
        set(v) = sp.edit {
            putInt(
                "cache_total_limit_mb",
                v.coerceIn(AssetCacheManager.MIN_TOTAL_CACHE_MB, AssetCacheManager.MAX_TOTAL_CACHE_MB),
            )
        }

    /** Whether caches are stored in app-private external cache dir (`context.externalCacheDir`) instead of internal cache. */
    var cacheLocationExternal: Boolean
        get() = sp.getBoolean("cache_location_external", false)
        set(v) = sp.edit { putBoolean("cache_location_external", v) }

    fun isCacheBucketEnabled(bucket: CacheBucket): Boolean = sp.getBoolean("cache_bucket_${bucket.dirName}", true)

    fun setCacheBucketEnabled(bucket: CacheBucket, enabled: Boolean) {
        sp.edit { putBoolean("cache_bucket_${bucket.dirName}", enabled) }
    }

    /** Automatic background purging of older cached assets when disk thresholds are reached. */
    var cacheAutoPurgeEnabled: Boolean
        get() = sp.getBoolean("cache_auto_purge_enabled", true)
        set(v) = sp.edit { putBoolean("cache_auto_purge_enabled", v) }

    /** Minimum free disk space headroom (in MiB) preserved before auto-purging older cached assets. */
    var cacheMinFreeDiskMb: Int
        get() = sp.getInt("cache_min_free_disk_mb", app.linkpoint.core.cache.DiskSpacePolicy.DEFAULT_MIN_FREE_DISK_MB)
            .coerceIn(
                app.linkpoint.core.cache.DiskSpacePolicy.MIN_FREE_DISK_MB,
                app.linkpoint.core.cache.DiskSpacePolicy.MAX_FREE_DISK_MB,
            )
        set(v) = sp.edit {
            putInt(
                "cache_min_free_disk_mb",
                v.coerceIn(
                    app.linkpoint.core.cache.DiskSpacePolicy.MIN_FREE_DISK_MB,
                    app.linkpoint.core.cache.DiskSpacePolicy.MAX_FREE_DISK_MB,
                ),
            )
        }

    /** Lumiya-style recovery: silently re-login at last location after an unexpected disconnect. */
    var autoReconnect: Boolean
        get() = sp.getBoolean("auto_reconnect", true)
        set(v) = sp.edit { putBoolean("auto_reconnect", v) }

    /** Adaptive cellular data saver mode key (`off`, `auto_on_metered`, `always_on`). */
    var cellularDataSaverModeKey: String
        get() = sp.getString(KEY_CELLULAR_DATA_SAVER_MODE, app.linkpoint.viewer.net.CellularDataSaverMode.DEFAULT.key)
            ?: app.linkpoint.viewer.net.CellularDataSaverMode.DEFAULT.key
        set(v) = sp.edit { putString(KEY_CELLULAR_DATA_SAVER_MODE, app.linkpoint.viewer.net.CellularDataSaverMode.byKey(v).key) }

    /** Adaptive cellular data saver preset key (`balanced` = 512px, `strict` = 256px). */
    var cellularDataSaverPresetKey: String
        get() = sp.getString(KEY_CELLULAR_DATA_SAVER_PRESET, app.linkpoint.viewer.net.CellularDataSaverPreset.DEFAULT.key)
            ?: app.linkpoint.viewer.net.CellularDataSaverPreset.DEFAULT.key
        set(v) = sp.edit { putString(KEY_CELLULAR_DATA_SAVER_PRESET, app.linkpoint.viewer.net.CellularDataSaverPreset.byKey(v).key) }

    /** Optional per-session metered data warning threshold in MB (`0` disables budget warnings). */
    var cellularDataBudgetMb: Int
        get() = app.linkpoint.viewer.net.CellularDataSaverPolicy.clampBudgetMb(
            sp.getInt(KEY_CELLULAR_DATA_BUDGET_MB, 0),
        )
        set(v) = sp.edit {
            putInt(
                KEY_CELLULAR_DATA_BUDGET_MB,
                app.linkpoint.viewer.net.CellularDataSaverPolicy.clampBudgetMb(v),
            )
        }

    /** Post notifications for incoming private IMs and object IMs while backgrounded. */
    var notifyPrivateIm: Boolean
        get() {
            migrateLegacyNotificationPrefsIfNeeded()
            return sp.getBoolean(KEY_NOTIFY_PRIVATE_IM, true)
        }
        set(v) {
            migrateLegacyNotificationPrefsIfNeeded()
            sp.edit { putBoolean(KEY_NOTIFY_PRIVATE_IM, v) }
        }

    /** Post notifications for incoming group chat while backgrounded. */
    var notifyGroupChat: Boolean
        get() {
            migrateLegacyNotificationPrefsIfNeeded()
            return sp.getBoolean(KEY_NOTIFY_GROUP_CHAT, true)
        }
        set(v) {
            migrateLegacyNotificationPrefsIfNeeded()
            sp.edit { putBoolean(KEY_NOTIFY_GROUP_CHAT, v) }
        }

    /** Post notifications for nearby local chat while backgrounded (off: local chat is chatty). */
    var notifyLocalChat: Boolean
        get() = sp.getBoolean(KEY_NOTIFY_LOCAL_CHAT, false)
        set(v) = sp.edit { putBoolean(KEY_NOTIFY_LOCAL_CHAT, v) }

    /** Post notifications for incoming inventory offers while backgrounded. */
    var notifyInventoryOffers: Boolean
        get() = sp.getBoolean(KEY_NOTIFY_INVENTORY_OFFERS, true)
        set(v) = sp.edit { putBoolean(KEY_NOTIFY_INVENTORY_OFFERS, v) }

    /** Post notifications for world alerts (lures, friend requests, script dialogs, alerts) while backgrounded. */
    var notifyWorldAlerts: Boolean
        get() = sp.getBoolean(KEY_NOTIFY_WORLD_ALERTS, true)
        set(v) = sp.edit { putBoolean(KEY_NOTIFY_WORLD_ALERTS, v) }

    /** Post Android background notifications for radar presence transitions (off by default to reduce noise). */
    var notifyRadarAlerts: Boolean
        get() = sp.getBoolean(KEY_NOTIFY_RADAR_ALERTS, false)
        set(v) = sp.edit { putBoolean(KEY_NOTIFY_RADAR_ALERTS, v) }

    /** Play foreground chimes and post background/PiP notifications for pending MCP approvals. */
    var notifyMcpApprovals: Boolean
        get() = sp.getBoolean(KEY_NOTIFY_MCP_APPROVALS, true)
        set(v) = sp.edit { putBoolean(KEY_NOTIFY_MCP_APPROVALS, v) }

    /** Emit radar presence alerts when avatars enter or leave 20m Say chat range. */
    var radarAlertChatRange: Boolean
        get() = sp.getBoolean(KEY_RADAR_ALERT_CHAT_RANGE, true)
        set(v) = sp.edit { putBoolean(KEY_RADAR_ALERT_CHAT_RANGE, v) }

    /** Emit radar presence alerts when avatars enter or leave active draw distance. */
    var radarAlertDrawDistance: Boolean
        get() = sp.getBoolean(KEY_RADAR_ALERT_DRAW_DISTANCE, false)
        set(v) = sp.edit { putBoolean(KEY_RADAR_ALERT_DRAW_DISTANCE, v) }

    /** Emit radar presence alerts when avatars arrive in or depart from the current region. */
    var radarAlertRegion: Boolean
        get() = sp.getBoolean(KEY_RADAR_ALERT_REGION, true)
        set(v) = sp.edit { putBoolean(KEY_RADAR_ALERT_REGION, v) }

    /** Log radar presence alerts as system notices in Local Chat. */
    var radarAlertLocalChat: Boolean
        get() = sp.getBoolean(KEY_RADAR_ALERT_LOCAL_CHAT, true)
        set(v) = sp.edit { putBoolean(KEY_RADAR_ALERT_LOCAL_CHAT, v) }

    /** Show non-modal floating toasts for foreground radar presence alerts. */
    var radarAlertToast: Boolean
        get() = sp.getBoolean(KEY_RADAR_ALERT_TOAST, true)
        set(v) = sp.edit { putBoolean(KEY_RADAR_ALERT_TOAST, v) }

    /** Play a subtle foreground chime for radar presence alerts. */
    var radarAlertSound: Boolean
        get() = sp.getBoolean(KEY_RADAR_ALERT_SOUND, true)
        set(v) = sp.edit { putBoolean(KEY_RADAR_ALERT_SOUND, v) }

    /** Play looping ringtone in-app and post CallStyle alerts when backgrounded for incoming voice calls. */
    var notifyIncomingVoiceCalls: Boolean
        get() = sp.getBoolean(KEY_NOTIFY_INCOMING_VOICE_CALLS, true)
        set(v) = sp.edit { putBoolean(KEY_NOTIFY_INCOMING_VOICE_CALLS, v) }

    /** Post background missed voice call notifications with a Call Back action. */
    var notifyMissedVoiceCalls: Boolean
        get() = sp.getBoolean(KEY_NOTIFY_MISSED_VOICE_CALLS, true)
        set(v) = sp.edit { putBoolean(KEY_NOTIFY_MISSED_VOICE_CALLS, v) }

    /** Post background notifications when a downloaded app update is ready to install. */
    var notifyAppUpdates: Boolean
        get() = sp.getBoolean(KEY_NOTIFY_APP_UPDATES, true)
        set(v) = sp.edit { putBoolean(KEY_NOTIFY_APP_UPDATES, v) }

    /** Whether Android 13+ POST_NOTIFICATIONS runtime permission has already been requested once. */
    var notificationPermissionRequested: Boolean
        get() = sp.getBoolean("notification_permission_requested", false)
        set(v) = sp.edit { putBoolean("notification_permission_requested", v) }

    /** Whether Android RECORD_AUDIO runtime permission has already been requested once. */
    var microphonePermissionRequested: Boolean
        get() = sp.getBoolean("microphone_permission_requested", false)
        set(v) = sp.edit { putBoolean("microphone_permission_requested", v) }

    /**
     * Tri-state notification tone selection for [channelId]:
     * `null` for system default, [NOTIFICATION_TONE_SILENT] for silent, or a custom URI string.
     */
    fun notificationToneUri(channelId: String): String? = normalizeNotificationToneUri(sp.getString("$KEY_NOTIFY_TONE_PREFIX$channelId", null))

    /**
     * Persists a tri-state notification tone selection for [channelId]:
     * clears back to system default when `null`/blank, persists [NOTIFICATION_TONE_SILENT] for silent,
     * or stores a custom URI string.
     */
    fun setNotificationToneUri(channelId: String, uri: String?) {
        val clean = normalizeNotificationToneUri(uri)
        sp.edit {
            if (clean == null) {
                remove("$KEY_NOTIFY_TONE_PREFIX$channelId")
            } else {
                putString("$KEY_NOTIFY_TONE_PREFIX$channelId", clean)
            }
        }
    }

    /** Active Android NotificationChannel revision counter (>= 1) for [channelId], incremented on tone changes. */
    fun notificationChannelRevision(channelId: String): Int = sp.getInt("$KEY_NOTIFY_REVISION_PREFIX$channelId", 1).coerceAtLeast(1)

    /** Persists the active Android NotificationChannel revision counter (>= 1) for [channelId]. */
    fun setNotificationChannelRevision(channelId: String, revision: Int) {
        sp.edit { putInt("$KEY_NOTIFY_REVISION_PREFIX$channelId", revision.coerceAtLeast(1)) }
    }

    /** Whether the one-time legacy `RADAR_ALERTS` `IMPORTANCE_LOW` -> `IMPORTANCE_DEFAULT` migration has completed. */
    var notifyRadarImportanceMigrated: Boolean
        get() = sp.getBoolean(KEY_NOTIFY_RADAR_IMPORTANCE_MIGRATED, false)
        set(v) = sp.edit { putBoolean(KEY_NOTIFY_RADAR_IMPORTANCE_MIGRATED, v) }

    /**
     * Tri-state incoming voice call ringtone URI (`null` = system default `TYPE_RINGTONE`,
     * [NOTIFICATION_TONE_SILENT] = silent, or custom URI string).
     * Stored under `notify_tone_voice_incoming_call` so settings backup/restore covers it via
     * [KEY_NOTIFY_TONE_PREFIX].
     */
    var incomingVoiceCallRingtoneUri: String?
        get() = notificationToneUri(INCOMING_VOICE_CALL_TONE_CHANNEL_ID)
        set(v) = setNotificationToneUri(INCOMING_VOICE_CALL_TONE_CHANNEL_ID, v)

    /**
     * Device-local active Android `NotificationChannel` revision counter for incoming voice calls
     * (`voice_incoming_call_v<revision>`), defaulting to `2` to match `voice_incoming_call_v2`.
     * Stored under `notify_channel_rev_voice_incoming_call` and excluded from backup via
     * [KEY_NOTIFY_REVISION_PREFIX].
     */
    var incomingVoiceCallChannelRevision: Int
        get() = sp.getInt(
            "$KEY_NOTIFY_REVISION_PREFIX$INCOMING_VOICE_CALL_TONE_CHANNEL_ID",
            DEFAULT_INCOMING_VOICE_CALL_CHANNEL_REVISION,
        ).coerceAtLeast(DEFAULT_INCOMING_VOICE_CALL_CHANNEL_REVISION)
        set(v) {
            sp.edit {
                putInt(
                    "$KEY_NOTIFY_REVISION_PREFIX$INCOMING_VOICE_CALL_TONE_CHANNEL_ID",
                    v.coerceAtLeast(DEFAULT_INCOMING_VOICE_CALL_CHANNEL_REVISION),
                )
            }
        }

    /**
     * Tri-state missed voice call notification tone URI (`null` = system default `TYPE_NOTIFICATION`,
     * [NOTIFICATION_TONE_SILENT] = silent, or custom URI string).
     * Stored under `notify_tone_voice_missed_call` so settings backup/restore covers it via
     * [KEY_NOTIFY_TONE_PREFIX].
     */
    var missedVoiceCallToneUri: String?
        get() = notificationToneUri(MISSED_VOICE_CALL_TONE_CHANNEL_ID)
        set(v) = setNotificationToneUri(MISSED_VOICE_CALL_TONE_CHANNEL_ID, v)

    /**
     * Device-local active Android `NotificationChannel` revision counter for missed voice calls
     * (`voice_missed_call_v<revision>`), defaulting to `1`.
     * Stored under `notify_channel_rev_voice_missed_call` and excluded from backup via
     * [KEY_NOTIFY_REVISION_PREFIX].
     */
    var missedVoiceCallChannelRevision: Int
        get() = sp.getInt(
            "$KEY_NOTIFY_REVISION_PREFIX$MISSED_VOICE_CALL_TONE_CHANNEL_ID",
            DEFAULT_MISSED_VOICE_CALL_CHANNEL_REVISION,
        ).coerceAtLeast(DEFAULT_MISSED_VOICE_CALL_CHANNEL_REVISION)
        set(v) {
            sp.edit {
                putInt(
                    "$KEY_NOTIFY_REVISION_PREFIX$MISSED_VOICE_CALL_TONE_CHANNEL_ID",
                    v.coerceAtLeast(DEFAULT_MISSED_VOICE_CALL_CHANNEL_REVISION),
                )
            }
        }

    /**
     * Tri-state app update notification tone URI (`null` = system default `TYPE_NOTIFICATION`,
     * [NOTIFICATION_TONE_SILENT] = silent, or custom URI string).
     * Stored under `notify_tone_app_updates` so settings backup/restore covers it via
     * [KEY_NOTIFY_TONE_PREFIX].
     */
    var appUpdatesToneUri: String?
        get() = notificationToneUri(APP_UPDATES_TONE_CHANNEL_ID)
        set(v) = setNotificationToneUri(APP_UPDATES_TONE_CHANNEL_ID, v)

    /**
     * Device-local active Android `NotificationChannel` revision counter for app updates
     * (`app_updates_v<revision>`), defaulting to `1`.
     * Stored under `notify_channel_rev_app_updates` and excluded from backup via
     * [KEY_NOTIFY_REVISION_PREFIX].
     */
    var appUpdatesChannelRevision: Int
        get() = sp.getInt(
            "$KEY_NOTIFY_REVISION_PREFIX$APP_UPDATES_TONE_CHANNEL_ID",
            DEFAULT_APP_UPDATES_CHANNEL_REVISION,
        ).coerceAtLeast(DEFAULT_APP_UPDATES_CHANNEL_REVISION)
        set(v) {
            sp.edit {
                putInt(
                    "$KEY_NOTIFY_REVISION_PREFIX$APP_UPDATES_TONE_CHANNEL_ID",
                    v.coerceAtLeast(DEFAULT_APP_UPDATES_CHANNEL_REVISION),
                )
            }
        }

    /** Publish Android Conversation Shortcuts and BubbleMetadata for Private IM and Group Chat notifications (API 30+). */
    var notifyChatBubbles: Boolean
        get() = sp.getBoolean(KEY_NOTIFY_CHAT_BUBBLES, true)
        set(v) = sp.edit { putBoolean(KEY_NOTIFY_CHAT_BUBBLES, v) }

    /** Master toggle for custom chat keyword highlighting, chimes, and background bypass alerts. */
    var keywordAlertsEnabled: Boolean
        get() = sp.getBoolean(KEY_KEYWORD_ALERTS_ENABLED, false)
        set(v) = sp.edit { putBoolean(KEY_KEYWORD_ALERTS_ENABLED, v) }

    /** Comma- or newline-separated custom chat alert keywords. */
    var keywordAlertsList: String
        get() = sp.getString(KEY_KEYWORD_ALERTS_LIST, "").orEmpty()
        set(v) = sp.edit { putString(KEY_KEYWORD_ALERTS_LIST, v) }

    /** Automatically match the signed-in resident's avatar name in watched chat channels. */
    var keywordAlertsIncludeAvatarName: Boolean
        get() = sp.getBoolean(KEY_KEYWORD_ALERTS_INCLUDE_AVATAR_NAME, true)
        set(v) = sp.edit { putBoolean(KEY_KEYWORD_ALERTS_INCLUDE_AVATAR_NAME, v) }

    /** Restrict keyword matching to whole-word boundaries (punctuation-safe). */
    var keywordAlertsWholeWords: Boolean
        get() = sp.getBoolean(KEY_KEYWORD_ALERTS_WHOLE_WORDS, true)
        set(v) = sp.edit { putBoolean(KEY_KEYWORD_ALERTS_WHOLE_WORDS, v) }

    /** Match keywords in Local Chat (including background bypass when notifyLocalChat is off). */
    var keywordAlertsWatchLocal: Boolean
        get() = sp.getBoolean(KEY_KEYWORD_ALERTS_WATCH_LOCAL, true)
        set(v) = sp.edit { putBoolean(KEY_KEYWORD_ALERTS_WATCH_LOCAL, v) }

    /** Match keywords in Private IMs, Object IMs, and Conference chats. */
    var keywordAlertsWatchPrivateIm: Boolean
        get() = sp.getBoolean(KEY_KEYWORD_ALERTS_WATCH_PRIVATE_IM, true)
        set(v) = sp.edit { putBoolean(KEY_KEYWORD_ALERTS_WATCH_PRIVATE_IM, v) }

    /** Match keywords in Group Chat messages. */
    var keywordAlertsWatchGroup: Boolean
        get() = sp.getBoolean(KEY_KEYWORD_ALERTS_WATCH_GROUP, true)
        set(v) = sp.edit { putBoolean(KEY_KEYWORD_ALERTS_WATCH_GROUP, v) }

    /** Themed highlight accent token used for matched chat bubbles and inline keyword spans. */
    var keywordAlertsHighlightStyle: KeywordHighlightStyle
        get() = KeywordHighlightStyle.fromKey(sp.getString(KEY_KEYWORD_ALERTS_HIGHLIGHT_STYLE, null))
        set(v) = sp.edit { putString(KEY_KEYWORD_ALERTS_HIGHLIGHT_STYLE, v.key) }

    /** Loads the complete [KeywordAlertConfig] snapshot from preferences. */
    fun loadKeywordAlertConfig(): KeywordAlertConfig = KeywordAlertConfig(
        enabled = keywordAlertsEnabled,
        rawKeywords = keywordAlertsList,
        includeAvatarName = keywordAlertsIncludeAvatarName,
        wholeWordsOnly = keywordAlertsWholeWords,
        watchLocalChat = keywordAlertsWatchLocal,
        watchPrivateIm = keywordAlertsWatchPrivateIm,
        watchGroupChat = keywordAlertsWatchGroup,
        highlightStyle = keywordAlertsHighlightStyle,
    )

    private fun migrateLegacyNotificationPrefsIfNeeded() {
        migrateLegacyNotificationPrefs(
            contains = { key -> sp.contains(key) },
            getBoolean = { key, default -> sp.getBoolean(key, default) },
            writeAll = { updates ->
                sp.edit {
                    for ((k, v) in updates) {
                        putBoolean(k, v)
                    }
                }
            },
        )
    }

    /** Hold a WiFi lock while connected (Lumiya's keep_wifi_on, default on). */
    var keepWifiOn: Boolean
        get() = sp.getBoolean(KEY_KEEP_WIFI_ON, true)
        set(v) = sp.edit { putBoolean(KEY_KEEP_WIFI_ON, v) }

    /** World Map overlay: show people dots (nearby avatars & remote AGENT_LOCATIONS, default on). */
    var worldMapShowPeople: Boolean
        get() = sp.getBoolean(KEY_WORLD_MAP_SHOW_PEOPLE, true)
        set(v) = sp.edit { putBoolean(KEY_WORLD_MAP_SHOW_PEOPLE, v) }

    /** World Map overlay: show Infohubs and Telehubs (default on). */
    var worldMapShowInfohubs: Boolean
        get() = sp.getBoolean(KEY_WORLD_MAP_SHOW_INFOHUBS, true)
        set(v) = sp.edit { putBoolean(KEY_WORLD_MAP_SHOW_INFOHUBS, v) }

    /** World Map overlay: show Land for Sale parcels (default on). */
    var worldMapShowLandForSale: Boolean
        get() = sp.getBoolean(KEY_WORLD_MAP_SHOW_LAND_FOR_SALE, true)
        set(v) = sp.edit { putBoolean(KEY_WORLD_MAP_SHOW_LAND_FOR_SALE, v) }

    /** World Map overlay: show General (PG) Events (default on). */
    var worldMapShowGeneralEvents: Boolean
        get() = sp.getBoolean(KEY_WORLD_MAP_SHOW_GENERAL_EVENTS, true)
        set(v) = sp.edit { putBoolean(KEY_WORLD_MAP_SHOW_GENERAL_EVENTS, v) }

    /** World Map overlay: show Moderate Events (default on). */
    var worldMapShowModerateEvents: Boolean
        get() = sp.getBoolean(KEY_WORLD_MAP_SHOW_MODERATE_EVENTS, true)
        set(v) = sp.edit { putBoolean(KEY_WORLD_MAP_SHOW_MODERATE_EVENTS, v) }

    /** World Map overlay: show Adult Events (default off until resident opts in). */
    var worldMapShowAdultEvents: Boolean
        get() = sp.getBoolean(KEY_WORLD_MAP_SHOW_ADULT_EVENTS, false)
        set(v) = sp.edit { putBoolean(KEY_WORLD_MAP_SHOW_ADULT_EVENTS, v) }

    /** Keep the 3D Filament scene parked in memory when switching to Chat, Map, or other tabs. */
    var keepWorldSceneInBackground: Boolean
        get() = sp.getBoolean("keep_world_scene_in_background", effectiveDefaultKeepWorldSceneInBackground)
        set(v) = sp.edit { putBoolean("keep_world_scene_in_background", v) }

    /** Opt-in Android Picture-in-Picture mode when leaving the live 3D World viewport (default off). */
    var pictureInPictureEnabled: Boolean
        get() = sp.getBoolean("picture_in_picture_enabled", false)
        set(v) = sp.edit { putBoolean("picture_in_picture_enabled", v) }

    /** Show the collapsible Favorites bar below the top header across main viewer tabs. */
    var showFavoritesBar: Boolean
        get() = sp.getBoolean("show_favorites_bar", true)
        set(v) = sp.edit { putBoolean("show_favorites_bar", v) }

    /** Selected 3D rendering backend (`filament` or `opengl_es`; default `filament`). */
    var renderEngineBackendKey: String
        get() = sp.getString("render_engine_backend", app.linkpoint.viewer.world.RenderEngineBackend.DEFAULT.key)
            ?: app.linkpoint.viewer.world.RenderEngineBackend.DEFAULT.key
        set(v) = sp.edit {
            putString("render_engine_backend", app.linkpoint.viewer.world.RenderEngineBackend.byKey(v).key)
        }

    /** Selected Filament graphics API preference (`auto`, `vulkan`, or `opengl_es`; default `auto`). */
    var filamentGraphicsApiKey: String
        get() = sp.getString("filament_graphics_api", app.linkpoint.viewer.world.FilamentGraphicsApi.DEFAULT.key)
            ?: app.linkpoint.viewer.world.FilamentGraphicsApi.DEFAULT.key
        set(v) = sp.edit {
            putString("filament_graphics_api", app.linkpoint.viewer.world.FilamentGraphicsApi.byKey(v).key)
        }

    /**
     * Crash-recovery marker for an in-flight Filament engine attempt, encoded by
     * `RenderBackendProbe.encodeRenderAttemptMarker`. Written synchronously (commit)
     * before native engine creation and cleared once an engine is ready; if it is
     * still present at next process start, the previous attempt never completed
     * (native crash / process death) and the backend auto-reverts to Lumiya GLES
     * instead of crash-looping on the persisted Filament preference.
     */
    var renderAttemptMarker: String
        get() = sp.getString(KEY_RENDER_ATTEMPT_MARKER, "") ?: ""

        // Synchronous commit is the point: the marker must survive a native crash.
        @android.annotation.SuppressLint("ApplySharedPref")
        set(v) = sp.edit(commit = true) {
            if (v.isEmpty()) remove(KEY_RENDER_ATTEMPT_MARKER) else putString(KEY_RENDER_ATTEMPT_MARKER, v)
        }

    /** Cached EGL `GL_RENDERER` string probed on this device, invalidated when `Build.FINGERPRINT` changes. */
    var cachedGpuRenderer: String
        get() = sp.getString(KEY_CACHED_GPU_RENDERER, "") ?: ""
        set(v) = sp.edit { putString(KEY_CACHED_GPU_RENDERER, v) }

    /** `Build.FINGERPRINT` associated with [cachedGpuRenderer]. */
    var cachedGpuRendererFingerprint: String
        get() = sp.getString(KEY_CACHED_GPU_RENDERER_FINGERPRINT, "") ?: ""
        set(v) = sp.edit { putString(KEY_CACHED_GPU_RENDERER_FINGERPRINT, v) }

    /** Sun/moon radial god rays shader pass toggle. */
    var auroraGodRaysEnabled: Boolean
        get() = sp.getBoolean("aurora_god_rays_enabled", deviceTierDefaults.auroraGodRaysEnabled)
        set(v) = sp.edit { putBoolean("aurora_god_rays_enabled", v) }

    /** Crepuscular god-ray intensity multiplier in [0f, 1f]. */
    var auroraGodRaysIntensity: Float
        get() = sp.getFloat("aurora_god_rays_intensity", 0.65f).coerceIn(0f, 1f)
        set(v) = sp.edit { putFloat("aurora_god_rays_intensity", v.coerceIn(0f, 1f)) }

    /** Twilight/night northern lights sky dome aurora toggle. */
    var auroraSkyEnabled: Boolean
        get() = sp.getBoolean("aurora_sky_enabled", deviceTierDefaults.auroraSkyEnabled)
        set(v) = sp.edit { putBoolean("aurora_sky_enabled", v) }

    /** Northern lights sky curtain intensity multiplier in [0f, 1f]. */
    var auroraSkyIntensity: Float
        get() = sp.getFloat("aurora_sky_intensity", 0.55f).coerceIn(0f, 1f)
        set(v) = sp.edit { putFloat("aurora_sky_intensity", v.coerceIn(0f, 1f)) }

    /** Atmospheric height/inscatter fog density multiplier in [0f, 2f]. */
    var auroraFogDensityMultiplier: Float
        get() = sp.getFloat("aurora_fog_density_multiplier", 1.0f).coerceIn(0f, 2f)
        set(v) = sp.edit { putFloat("aurora_fog_density_multiplier", v.coerceIn(0f, 2f)) }

    /** Bloom glow strength multiplier in [0f, 1.5f]. */
    var auroraBloomStrength: Float
        get() = sp.getFloat("aurora_bloom_strength", 0.55f).coerceIn(0f, 1.5f)
        set(v) = sp.edit { putFloat("aurora_bloom_strength", v.coerceIn(0f, 1.5f)) }

    /** Progressive avatar/attachment streaming priority toggle. */
    var auroraProgressiveAvatarStreaming: Boolean
        get() = sp.getBoolean("aurora_progressive_avatar_streaming", true)
        set(v) = sp.edit { putBoolean("aurora_progressive_avatar_streaming", v) }

    /** Saved quick hover-height offset in meters (`-2.00..+2.00`) per avatar UUID, scoped per grid. */
    fun avatarHoverHeight(avatarId: UUID, gridScope: String = activeGridCacheKey): Float {
        val scope = resolveGridScope(gridScope)
        val canonicalKey = "avatar_hover_z_${scope}_$avatarId"
        if (sp.contains(canonicalKey)) {
            return sp.getFloat(canonicalKey, 0f).coerceIn(-2.0f, 2.0f)
        }
        val legacyKey = "avatar_hover_z_$avatarId"
        if (sp.contains(legacyKey)) {
            val migrated = sp.getFloat(legacyKey, 0f).coerceIn(-2.0f, 2.0f)
            sp.edit {
                putFloat(canonicalKey, migrated)
                remove(legacyKey)
            }
            return migrated
        }
        return 0f
    }

    fun setAvatarHoverHeight(avatarId: UUID, zMeters: Float, gridScope: String = activeGridCacheKey) {
        val scope = resolveGridScope(gridScope)
        val canonicalKey = "avatar_hover_z_${scope}_$avatarId"
        val legacyKey = "avatar_hover_z_$avatarId"
        val clamped = if (zMeters.isFinite()) zMeters.coerceIn(-2.0f, 2.0f) else 0f
        sp.edit {
            putFloat(canonicalKey, clamped)
            if (sp.contains(legacyKey)) {
                remove(legacyKey)
            }
        }
    }

    /** On-screen World movement pad mode (`DPAD` or `JOYSTICK`). */
    var movementControlStyle: MovementControlStyle
        get() = MovementControlStyle.fromKey(sp.getString("movement_control_style", null))
        set(v) = sp.edit { putString("movement_control_style", v.name) }

    /** Horizontal drag mapping for the on-screen touch joystick (`TURN` or `STRAFE`). */
    var joystickHorizontalMode: JoystickHorizontalMode
        get() = JoystickHorizontalMode.fromKey(sp.getString("joystick_horizontal_mode", null))
        set(v) = sp.edit { putString("joystick_horizontal_mode", v.name) }

    /** Bottom-corner placement for the movement pad (`LEFT`, `RIGHT`, or `AUTO_HIDE`). */
    var thumbstickPlacement: ThumbstickPlacement
        get() = ThumbstickPlacement.fromKey(sp.getString("thumbstick_placement", null))
        set(v) = sp.edit { putString("thumbstick_placement", v.name) }

    /** 3D viewport double-tap land action (`NONE`, `AUTO_PILOT_WALK`, or `LOCAL_TELEPORT`). */
    var doubleTapLandAction: DoubleTapLandAction
        get() = DoubleTapLandAction.fromKey(sp.getString("double_tap_land_action", null))
        set(v) = sp.edit { putString("double_tap_land_action", v.name) }

    /** Global HUD overlay scale (0.50..1.75) and viewport edge padding (0.00..0.30) settings. */
    var hudOverlayLayoutSettings: HudOverlayLayoutSettings
        get() = HudOverlayLayoutSettings(
            globalScale = sp.getFloat("hud_global_scale", HudOverlayLayoutSettings.DEFAULT_GLOBAL_SCALE),
            horizontalPadding = sp.getFloat("hud_padding_horizontal", HudOverlayLayoutSettings.DEFAULT_PADDING),
            topPadding = sp.getFloat("hud_padding_top", HudOverlayLayoutSettings.DEFAULT_PADDING),
            bottomPadding = sp.getFloat("hud_padding_bottom", HudOverlayLayoutSettings.DEFAULT_PADDING),
        ).normalized()
        set(v) {
            val normalized = v.normalized()
            sp.edit {
                putFloat("hud_global_scale", normalized.globalScale)
                putFloat("hud_padding_horizontal", normalized.horizontalPadding)
                putFloat("hud_padding_top", normalized.topPadding)
                putFloat("hud_padding_bottom", normalized.bottomPadding)
            }
        }

    /** Persist incoming/outgoing local chat, IMs, and group messages to app-private chat logs. */
    var chatLogsEnabled: Boolean
        get() = sp.getBoolean("chat_logs_enabled", true)
        set(v) = sp.edit { putBoolean("chat_logs_enabled", v) }

    /** Target BCP-47 language code for on-device chat translation (defaults to device locale or "en"). */
    var chatTranslationTargetLanguage: String
        get() {
            val stored = sp.getString("chat_translation_target_lang", null)
            return app.linkpoint.core.chat.SupportedTranslationLanguages.normalizeCode(stored)
                ?: app.linkpoint.core.chat.SupportedTranslationLanguages.normalizeCode(java.util.Locale.getDefault().language)
                ?: "en"
        }
        set(v) {
            val normalized = app.linkpoint.core.chat.SupportedTranslationLanguages.normalizeCode(v) ?: "en"
            sp.edit { putString("chat_translation_target_lang", normalized) }
        }

    /** Automatically translate incoming foreign-language local chat messages inline. */
    var chatTranslationLocalAuto: Boolean
        get() = sp.getBoolean("chat_translation_local_auto", false)
        set(v) = sp.edit { putBoolean("chat_translation_local_auto", v) }

    /** Comma-separated conversation IDs (e.g. `im:<uuid>`, `group:<uuid>`) with auto-translate enabled, scoped per grid. */
    var chatTranslationAutoThreadIds: Set<String>
        get() = loadChatTranslationAutoThreadIds()
        set(v) = saveChatTranslationAutoThreadIds(v)

    fun loadChatTranslationAutoThreadIds(gridScope: String = activeGridCacheKey): Set<String> {
        val scope = resolveGridScope(gridScope)
        val canonicalKey = "${KEY_CHAT_TRANSLATION_AUTO_THREADS_V2_PREFIX}$scope"
        if (sp.contains(canonicalKey)) {
            return decodeChatTranslationAutoThreadIds(sp.getString(canonicalKey, ""))
        }
        if (sp.contains(KEY_CHAT_TRANSLATION_AUTO_THREADS_LEGACY)) {
            val decoded = decodeChatTranslationAutoThreadIds(sp.getString(KEY_CHAT_TRANSLATION_AUTO_THREADS_LEGACY, ""))
            sp.edit {
                if (decoded.isNotEmpty()) {
                    putString(canonicalKey, encodeChatTranslationAutoThreadIds(decoded))
                }
                remove(KEY_CHAT_TRANSLATION_AUTO_THREADS_LEGACY)
            }
            return decoded
        }
        return emptySet()
    }

    fun saveChatTranslationAutoThreadIds(
        ids: Set<String>,
        gridScope: String = activeGridCacheKey,
    ) {
        val scope = resolveGridScope(gridScope)
        val canonicalKey = "${KEY_CHAT_TRANSLATION_AUTO_THREADS_V2_PREFIX}$scope"
        val serialized = encodeChatTranslationAutoThreadIds(ids)
        sp.edit {
            putString(canonicalKey, serialized)
            if (sp.contains(KEY_CHAT_TRANSLATION_AUTO_THREADS_LEGACY)) {
                remove(KEY_CHAT_TRANSLATION_AUTO_THREADS_LEGACY)
            }
        }
    }

    private fun decodeChatTranslationAutoThreadIds(raw: String?): Set<String> {
        val text = raw.orEmpty()
        if (text.isBlank()) return emptySet()
        return text.split(',').mapNotNull { it.trim().takeIf { id -> id.isNotEmpty() } }.toSet()
    }

    private fun encodeChatTranslationAutoThreadIds(ids: Set<String>): String = ids
        .mapNotNull { it.trim().takeIf { id -> id.isNotEmpty() } }
        .sorted()
        .joinToString(",")

    /**
     * Persisted per-group mute and timed snooze rules (indefinite or epoch-millisecond expiry),
     * scoped per grid. Until-relog snoozes are intentionally kept in memory only.
     */
    var groupChatMuteRules: Map<UUID, PersistedGroupSilence>
        get() = loadGroupChatMuteRules()
        set(v) = saveGroupChatMuteRules(v)

    fun loadGroupChatMuteRules(
        gridScope: String = activeGridCacheKey,
        nowMs: Long = System.currentTimeMillis(),
    ): Map<UUID, PersistedGroupSilence> {
        val scope = resolveGridScope(gridScope)
        val canonicalKey = "${KEY_GROUP_CHAT_MUTE_RULES_PREFIX}$scope"
        val raw = sp.getString(canonicalKey, null) ?: return emptyMap()
        val decoded = GroupChatSilenceCodec.decode(raw, nowMs = nowMs)
        val normalized = GroupChatSilenceCodec.encode(decoded, nowMs = nowMs)
        if (normalized != raw) {
            sp.edit {
                if (normalized.isEmpty()) {
                    remove(canonicalKey)
                } else {
                    putString(canonicalKey, normalized)
                }
            }
        }
        return decoded
    }

    fun saveGroupChatMuteRules(
        rules: Map<UUID, PersistedGroupSilence>,
        gridScope: String = activeGridCacheKey,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val scope = resolveGridScope(gridScope)
        val canonicalKey = "${KEY_GROUP_CHAT_MUTE_RULES_PREFIX}$scope"
        val serialized = GroupChatSilenceCodec.encode(rules, nowMs = nowMs)
        sp.edit {
            if (serialized.isEmpty()) {
                remove(canonicalKey)
            } else {
                putString(canonicalKey, serialized)
            }
        }
    }

    /** Require an unmetered Wi-Fi connection before automatically downloading ~30 MB ML Kit language packs. */
    var chatTranslationWifiOnly: Boolean
        get() = sp.getBoolean("chat_translation_wifi_only", true)
        set(v) = sp.edit { putBoolean("chat_translation_wifi_only", v) }

    /** Resident display name presentation format (`display_only`, `display_and_username`, `legacy_only`). */
    var displayNameFormat: app.linkpoint.core.model.DisplayNameFormat
        get() = app.linkpoint.core.model.DisplayNameFormat.fromKey(
            sp.getString("display_name_format", app.linkpoint.core.model.DisplayNameFormat.DEFAULT.key),
        )
        set(v) = sp.edit { putString("display_name_format", v.key) }

    /** Custom Away IM auto-response text. */
    var awayMessage: String
        get() = sp.getString("presence_away_message", app.linkpoint.core.tools.PresenceConfig.DEFAULT_AWAY_MESSAGE)
            ?: app.linkpoint.core.tools.PresenceConfig.DEFAULT_AWAY_MESSAGE
        set(v) = sp.edit { putString("presence_away_message", v.take(500)) }

    /** Custom Busy (Do Not Disturb) IM auto-response text. */
    var busyMessage: String
        get() = sp.getString("presence_busy_message", app.linkpoint.core.tools.PresenceConfig.DEFAULT_BUSY_MESSAGE)
            ?: app.linkpoint.core.tools.PresenceConfig.DEFAULT_BUSY_MESSAGE
        set(v) = sp.edit { putString("presence_busy_message", v.take(500)) }

    /** Automatically decline teleport offers while in Busy mode. */
    var busyAutoDeclineTp: Boolean
        get() = sp.getBoolean("presence_busy_auto_decline_tp", true)
        set(v) = sp.edit { putBoolean("presence_busy_auto_decline_tp", v) }

    /** Automatically decline live inventory offers while in Busy mode. */
    var busyAutoDeclineInventory: Boolean
        get() = sp.getBoolean("presence_busy_auto_decline_inventory", true)
        set(v) = sp.edit { putBoolean("presence_busy_auto_decline_inventory", v) }

    /** Inactivity timeout in seconds before automatically entering Away (0 disables auto-away). */
    var autoAwayTimeoutSeconds: Int
        get() = sp.getInt(
            "presence_auto_away_timeout_seconds",
            app.linkpoint.core.tools.PresenceConfig.DEFAULT_AUTO_AWAY_TIMEOUT_SECONDS,
        ).coerceIn(0, app.linkpoint.core.tools.PresenceConfig.MAX_AUTO_AWAY_TIMEOUT_SECONDS)
        set(v) = sp.edit {
            putInt(
                "presence_auto_away_timeout_seconds",
                v.coerceIn(0, app.linkpoint.core.tools.PresenceConfig.MAX_AUTO_AWAY_TIMEOUT_SECONDS),
            )
        }

    /** Automatically enter Away when the app moves to the background while Online. */
    var autoAwayOnBackground: Boolean
        get() = sp.getBoolean("presence_auto_away_on_background", false)
        set(v) = sp.edit { putBoolean("presence_auto_away_on_background", v) }

    /** Send standalone IM auto-responses while remaining Online. */
    var autoResponseEnabled: Boolean
        get() = sp.getBoolean("presence_auto_response_enabled", false)
        set(v) = sp.edit { putBoolean("presence_auto_response_enabled", v) }

    /** Custom standalone IM auto-response text. */
    var autoResponseMessage: String
        get() = sp.getString(
            "presence_auto_response_message",
            app.linkpoint.core.tools.PresenceConfig.DEFAULT_AUTO_RESPONSE_MESSAGE,
        ) ?: app.linkpoint.core.tools.PresenceConfig.DEFAULT_AUTO_RESPONSE_MESSAGE
        set(v) = sp.edit { putString("presence_auto_response_message", v.take(500)) }

    /** Send IM auto-responses to non-friends while Online. */
    var autoResponseNonFriendsEnabled: Boolean
        get() = sp.getBoolean("presence_auto_response_non_friends_enabled", false)
        set(v) = sp.edit { putBoolean("presence_auto_response_non_friends_enabled", v) }

    /** Custom non-friend IM auto-response text. */
    var autoResponseNonFriendsMessage: String
        get() = sp.getString(
            "presence_auto_response_non_friends_message",
            app.linkpoint.core.tools.PresenceConfig.DEFAULT_AUTO_RESPONSE_NON_FRIENDS_MESSAGE,
        ) ?: app.linkpoint.core.tools.PresenceConfig.DEFAULT_AUTO_RESPONSE_NON_FRIENDS_MESSAGE
        set(v) = sp.edit { putString("presence_auto_response_non_friends_message", v.take(500)) }

    /** Send IM auto-responses to muted residents while keeping their messages suppressed. */
    var autoResponseMutedEnabled: Boolean
        get() = sp.getBoolean("presence_auto_response_muted_enabled", false)
        set(v) = sp.edit { putBoolean("presence_auto_response_muted_enabled", v) }

    /** Custom muted resident IM auto-response text. */
    var autoResponseMutedMessage: String
        get() = sp.getString(
            "presence_auto_response_muted_message",
            app.linkpoint.core.tools.PresenceConfig.DEFAULT_AUTO_RESPONSE_MUTED_MESSAGE,
        ) ?: app.linkpoint.core.tools.PresenceConfig.DEFAULT_AUTO_RESPONSE_MUTED_MESSAGE
        set(v) = sp.edit { putString("presence_auto_response_muted_message", v.take(500)) }

    /** Per-account client-side Animation Overrider (AO) sets & toggle. */
    fun loadAoProfile(
        accountKey: String,
        legacyAccountKey: String? = null,
    ): app.linkpoint.core.tools.AoProfile {
        val canonicalKey = "ao_profile_${ChatLogStore.sanitizeKey(accountKey)}"
        if (sp.contains(canonicalKey)) {
            return app.linkpoint.core.tools.AoCodec.decode(sp.getString(canonicalKey, null))
        }
        if (!legacyAccountKey.isNullOrBlank()) {
            val legacyKey = "ao_profile_${ChatLogStore.sanitizeKey(legacyAccountKey)}"
            if (legacyKey != canonicalKey && sp.contains(legacyKey)) {
                val raw = sp.getString(legacyKey, null)
                sp.edit {
                    if (raw != null) putString(canonicalKey, raw)
                    remove(legacyKey)
                }
                return app.linkpoint.core.tools.AoCodec.decode(raw)
            }
        }
        return app.linkpoint.core.tools.AoCodec.decode(null)
    }

    fun saveAoProfile(
        accountKey: String,
        profile: app.linkpoint.core.tools.AoProfile,
        legacyAccountKey: String? = null,
    ) {
        val canonicalKey = "ao_profile_${ChatLogStore.sanitizeKey(accountKey)}"
        val legacyKey = legacyAccountKey?.takeIf { it.isNotBlank() }?.let { "ao_profile_${ChatLogStore.sanitizeKey(it)}" }
        sp.edit {
            putString(canonicalKey, app.linkpoint.core.tools.AoCodec.encode(profile))
            if (legacyKey != null && legacyKey != canonicalKey && sp.contains(legacyKey)) {
                remove(legacyKey)
            }
        }
    }

    /** Per-account/grid permanent Asset Blacklist entries (objects, avatars, textures, sounds). */
    fun loadAssetBlacklist(
        accountKey: String,
        legacyAccountKey: String? = null,
    ): List<app.linkpoint.core.scene.AssetBlacklistEntry> {
        val canonicalKey = "asset_blacklist_v1_${ChatLogStore.sanitizeKey(accountKey)}"
        if (sp.contains(canonicalKey)) {
            return app.linkpoint.core.scene.AssetBlacklistCodec.decode(sp.getString(canonicalKey, null))
        }
        if (!legacyAccountKey.isNullOrBlank()) {
            val legacyKey = "asset_blacklist_v1_${ChatLogStore.sanitizeKey(legacyAccountKey)}"
            if (legacyKey != canonicalKey && sp.contains(legacyKey)) {
                val raw = sp.getString(legacyKey, null)
                sp.edit {
                    if (raw != null) putString(canonicalKey, raw)
                    remove(legacyKey)
                }
                return app.linkpoint.core.scene.AssetBlacklistCodec.decode(raw)
            }
        }
        return emptyList()
    }

    fun saveAssetBlacklist(
        accountKey: String,
        entries: List<app.linkpoint.core.scene.AssetBlacklistEntry>,
        legacyAccountKey: String? = null,
    ) {
        val canonicalKey = "asset_blacklist_v1_${ChatLogStore.sanitizeKey(accountKey)}"
        val legacyKey = legacyAccountKey?.takeIf { it.isNotBlank() }?.let { "asset_blacklist_v1_${ChatLogStore.sanitizeKey(it)}" }
        sp.edit {
            putString(canonicalKey, app.linkpoint.core.scene.AssetBlacklistCodec.encode(entries))
            if (legacyKey != null && legacyKey != canonicalKey && sp.contains(legacyKey)) {
                remove(legacyKey)
            }
        }
    }

    /** Saved account metadata list for Linkpoint's one-tap Alt Switcher (passwords stay in SecretStore). */
    fun loadSavedAccounts(): List<SavedAccountProfile> = SavedAccountCodec.decode(sp.getString("saved_account_profiles", null))

    fun upsertSavedAccount(profile: SavedAccountProfile): List<SavedAccountProfile> {
        val id = profile.normalizedIdentity()
        val updated = (loadSavedAccounts().filterNot { it.normalizedIdentity() == id } + profile)
            .sortedByDescending { it.lastLoginMs }
            .take(16)
        sp.edit { putString("saved_account_profiles", SavedAccountCodec.encode(updated)) }
        return updated
    }

    fun removeSavedAccount(gridKey: String, residentName: String): List<SavedAccountProfile> {
        val targetId = SavedAccountProfile(gridKey, gridKey, residentName).normalizedIdentity()
        val updated = loadSavedAccounts().filterNot { it.normalizedIdentity() == targetId }
        val favKey = cachedFavoritesStorageKey(gridKey, residentName)
        val legacyFavKey = legacyCachedFavoritesStorageKey(gridKey, residentName)
        val pinnedOutfitsKey = pinnedOutfitsStorageKey(gridKey, residentName)
        val contactSetsKey = contactSetsStorageKey(gridKey, residentName)
        val outfitMetadataKey = outfitMetadataStorageKey(gridKey, residentName)
        val spendGuardrailsKey = lindenSpendGuardrailsStorageKey(gridKey, residentName)
        sp.edit {
            putString("saved_account_profiles", SavedAccountCodec.encode(updated))
            if (favKey != null) {
                remove(favKey)
            }
            if (legacyFavKey != null && legacyFavKey != favKey) {
                remove(legacyFavKey)
            }
            if (pinnedOutfitsKey != null) {
                remove(pinnedOutfitsKey)
            }
            if (contactSetsKey != null) {
                remove(contactSetsKey)
            }
            if (outfitMetadataKey != null) {
                remove(outfitMetadataKey)
            }
            if (spendGuardrailsKey != null) {
                remove(spendGuardrailsKey)
            }
        }
        return updated
    }

    private fun lindenSpendGuardrailsStorageKey(gridKey: String, residentName: String): String? {
        val cleanGrid = gridKey.trim().lowercase(Locale.ROOT)
        val cleanName = residentName.trim()
        if (cleanGrid.isEmpty() || cleanName.isEmpty()) return null
        val scope = canonicalAccountScope(cleanGrid, cleanName)
        return "$KEY_LINDEN_SPEND_GUARDRAILS_V1_PREFIX$scope"
    }

    private fun pinnedOutfitsStorageKey(gridKey: String, residentName: String): String? {
        val cleanGrid = gridKey.trim().lowercase(Locale.US)
        val cleanName = residentName.trim()
        if (cleanGrid.isEmpty() || cleanName.isEmpty()) return null
        val scope = canonicalAccountScope(cleanGrid, cleanName)
        return "$KEY_OUTFIT_PINNED_PREFIX${ChatLogStore.sanitizeKey(scope)}"
    }

    private fun outfitMetadataStorageKey(gridKey: String, residentName: String): String? {
        val cleanGrid = gridKey.trim().lowercase(Locale.US)
        val cleanName = residentName.trim()
        if (cleanGrid.isEmpty() || cleanName.isEmpty()) return null
        val scope = canonicalAccountScope(cleanGrid, cleanName)
        return "$KEY_OUTFIT_METADATA_PREFIX${ChatLogStore.sanitizeKey(scope)}"
    }

    /** Per-account pinned favorite outfit folder UUIDs. */
    fun loadPinnedOutfitIds(accountScope: String): Set<UUID> {
        val safeScope = ChatLogStore.sanitizeKey(accountScope)
        if (safeScope.isEmpty()) return emptySet()
        val raw = sp.getString("$KEY_OUTFIT_PINNED_PREFIX$safeScope", null).orEmpty()
        if (raw.isBlank()) return emptySet()
        return raw.split(',')
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { token -> runCatching { UUID.fromString(token) }.getOrNull() }
            .toCollection(LinkedHashSet())
    }

    fun savePinnedOutfitIds(
        accountScope: String,
        ids: Set<UUID>,
    ) {
        val safeScope = ChatLogStore.sanitizeKey(accountScope)
        if (safeScope.isEmpty()) return
        val key = "$KEY_OUTFIT_PINNED_PREFIX$safeScope"
        sp.edit {
            if (ids.isEmpty()) {
                remove(key)
            } else {
                putString(key, ids.joinToString(",") { it.toString() })
            }
        }
    }

    fun clearPinnedOutfitIds(accountScope: String) {
        val safeScope = ChatLogStore.sanitizeKey(accountScope)
        if (safeScope.isEmpty()) return
        sp.edit { remove("$KEY_OUTFIT_PINNED_PREFIX$safeScope") }
    }

    private fun contactSetsStorageKey(gridKey: String, residentName: String): String? {
        val cleanGrid = gridKey.trim().lowercase(Locale.US)
        val cleanName = residentName.trim()
        if (cleanGrid.isEmpty() || cleanName.isEmpty()) return null
        val scope = canonicalAccountScope(cleanGrid, cleanName)
        return "$KEY_CONTACT_SETS_V1_PREFIX${ChatLogStore.sanitizeKey(scope)}"
    }

    /** Per-account Contact Sets store (named sets, colors, presence alert flags, and private aliases). */
    fun loadContactSets(accountScope: String): ContactSetState {
        val safeScope = ChatLogStore.sanitizeKey(accountScope)
        if (safeScope.isEmpty()) return ContactSetState.EMPTY
        return ContactSets.decode(sp.getString("$KEY_CONTACT_SETS_V1_PREFIX$safeScope", null))
    }

    fun saveContactSets(
        accountScope: String,
        state: ContactSetState,
    ) {
        val safeScope = ChatLogStore.sanitizeKey(accountScope)
        if (safeScope.isEmpty()) return
        val key = "$KEY_CONTACT_SETS_V1_PREFIX$safeScope"
        sp.edit {
            if (state.sets.isEmpty() && state.aliases.isEmpty()) {
                remove(key)
            } else {
                putString(key, ContactSets.encode(state))
            }
        }
    }

    fun clearContactSets(accountScope: String) {
        val safeScope = ChatLogStore.sanitizeKey(accountScope)
        if (safeScope.isEmpty()) return
        sp.edit { remove("$KEY_CONTACT_SETS_V1_PREFIX$safeScope") }
    }

    /** Per-account cached outfit metadata index for offline lookbook browsing. */
    fun loadCachedOutfitMetadata(accountScope: String): List<CachedOutfitMetadata> {
        val safeScope = ChatLogStore.sanitizeKey(accountScope)
        if (safeScope.isEmpty()) return emptyList()
        return CachedOutfitMetadataCodec.decode(sp.getString("$KEY_OUTFIT_METADATA_PREFIX$safeScope", null))
    }

    fun saveCachedOutfitMetadata(
        accountScope: String,
        entries: List<CachedOutfitMetadata>,
    ) {
        val safeScope = ChatLogStore.sanitizeKey(accountScope)
        if (safeScope.isEmpty()) return
        val key = "$KEY_OUTFIT_METADATA_PREFIX$safeScope"
        val encoded = CachedOutfitMetadataCodec.encode(entries)
        sp.edit {
            if (encoded.isEmpty()) {
                remove(key)
            } else {
                putString(key, encoded)
            }
        }
    }

    fun clearCachedOutfitMetadata(accountScope: String) {
        val safeScope = ChatLogStore.sanitizeKey(accountScope)
        if (safeScope.isEmpty()) return
        sp.edit { remove("$KEY_OUTFIT_METADATA_PREFIX$safeScope") }
    }

    private fun cachedFavoritesStorageKey(gridKey: String, residentName: String): String? {
        val cleanGrid = gridKey.trim().lowercase(Locale.US)
        val cleanName = residentName.trim()
        if (cleanGrid.isEmpty() || cleanName.isEmpty()) return null
        val scope = canonicalAccountScope(cleanGrid, cleanName)
        return "cached_favorites_$scope"
    }

    private fun legacyCachedFavoritesStorageKey(gridKey: String, residentName: String): String? {
        val cleanGrid = gridKey.trim().lowercase(Locale.US)
        val cleanName = residentName.trim()
        if (cleanGrid.isEmpty() || cleanName.isEmpty()) return null
        val safeGrid = ChatLogStore.sanitizeKey(cleanGrid)
        val accountHash = AccountKey.of(cleanGrid, cleanName)
        return "cached_favorites_${safeGrid}_$accountHash"
    }

    /** Per-account cached favorite landmarks resolved during connected sessions for LoginScreen. */
    fun loadCachedFavoriteLandmarks(gridKey: String, residentName: String): List<CachedFavoriteLandmark> {
        val key = cachedFavoritesStorageKey(gridKey, residentName) ?: return emptyList()
        if (sp.contains(key)) {
            return CachedFavoriteLandmarkCodec.decode(sp.getString(key, null))
        }
        val legacyKey = legacyCachedFavoritesStorageKey(gridKey, residentName)
        if (legacyKey != null && legacyKey != key && sp.contains(legacyKey)) {
            val raw = sp.getString(legacyKey, null)
            sp.edit {
                if (raw != null) putString(key, raw)
                remove(legacyKey)
            }
            return CachedFavoriteLandmarkCodec.decode(raw)
        }
        return emptyList()
    }

    fun saveCachedFavoriteLandmarks(
        gridKey: String,
        residentName: String,
        landmarks: List<CachedFavoriteLandmark>,
    ) {
        val key = cachedFavoritesStorageKey(gridKey, residentName) ?: return
        val legacyKey = legacyCachedFavoritesStorageKey(gridKey, residentName)
        val encoded = CachedFavoriteLandmarkCodec.encode(landmarks)
        sp.edit {
            if (encoded.isEmpty()) {
                remove(key)
            } else {
                putString(key, encoded)
            }
            if (legacyKey != null && legacyKey != key && sp.contains(legacyKey)) {
                remove(legacyKey)
            }
        }
    }

    fun clearCachedFavoriteLandmarks(gridKey: String, residentName: String) {
        val key = cachedFavoritesStorageKey(gridKey, residentName) ?: return
        val legacyKey = legacyCachedFavoritesStorageKey(gridKey, residentName)
        sp.edit {
            remove(key)
            if (legacyKey != null && legacyKey != key) {
                remove(legacyKey)
            }
        }
    }

    // ---- Local MCP Server & Phase 1 Studio Preferences (delegated to PrefsMcpStudio.kt) ----
    var mcpEnabled: Boolean
        get() = readMcpEnabled()
        set(v) = writeMcpEnabled(v)

    var mcpLanEnabled: Boolean
        get() = readMcpLanEnabled()
        set(v) = writeMcpLanEnabled(v)

    var mcpAccessScope: app.linkpoint.core.mcp.McpAccessScope
        get() = readMcpAccessScope()
        set(v) = writeMcpAccessScope(v)

    var mcpPublicEndpointUrl: String
        get() = readMcpPublicEndpointUrl()
        set(v) = writeMcpPublicEndpointUrl(v)

    var mcpRelayUrl: String
        get() = readMcpRelayUrl()
        set(v) = writeMcpRelayUrl(v)

    var mcpPort: Int
        get() = readMcpPort()
        set(v) = writeMcpPort(v)

    var mcpApprovalTimeoutMs: Long
        get() = readMcpApprovalTimeoutMs()
        set(v) = writeMcpApprovalTimeoutMs(v)

    val mcpBearerToken: String
        get() = readOrGenerateMcpBearerToken()

    fun rotateMcpBearerToken(): String = rotateMcpBearerTokenInternal()

    /**
     * Dedicated registration/session token sent in the outbound `wss://` relay WebSocket handshake.
     * Kept strictly separate from [mcpBearerToken] so the relay server never receives the local MCP
     * client authorization secret.
     */
    val mcpRelayToken: String
        get() = readOrGenerateMcpRelayToken()

    fun rotateMcpRelayToken(): String = rotateMcpRelayTokenInternal()

    fun loadMcpToolPermissions(): Map<String, String> = readMcpToolPermissions()

    fun saveMcpToolPermissions(perms: Map<String, String>) = writeMcpToolPermissions(perms)

    fun loadCustomRoutines(): List<app.linkpoint.core.mcp.QuickRoutine> = app.linkpoint.core.mcp.AutomationStorageCodec.decodeCustomRoutines(readAutomationCustomRoutinesJson())

    fun saveCustomRoutines(routines: List<app.linkpoint.core.mcp.QuickRoutine>) = writeAutomationCustomRoutinesJson(
        app.linkpoint.core.mcp.AutomationStorageCodec.encodeCustomRoutines(routines),
    )

    fun loadAutomationRules(): List<app.linkpoint.core.mcp.AutomationRule>? = app.linkpoint.core.mcp.AutomationStorageCodec.decodeRules(readAutomationRulesJson())

    fun saveAutomationRules(rules: List<app.linkpoint.core.mcp.AutomationRule>) = writeAutomationRulesJson(
        app.linkpoint.core.mcp.AutomationStorageCodec.encodeRules(rules),
    )

    var weatherPresetKey: String
        get() = sp.getString("weather_preset_key", app.linkpoint.core.env.WeatherPreset.CLEAR.name)
            ?: app.linkpoint.core.env.WeatherPreset.CLEAR.name
        set(v) = sp.edit { putString("weather_preset_key", v) }

    var miniMapVisible: Boolean
        get() = sp.getBoolean("minimap_visible", false)
        set(v) = sp.edit { putBoolean("minimap_visible", v) }

    var miniMapAutoCenter: Boolean
        get() = sp.getBoolean("minimap_auto_center", true)
        set(v) = sp.edit { putBoolean("minimap_auto_center", v) }

    var miniMapShowChatRings: Boolean
        get() = sp.getBoolean("minimap_show_chat_rings", true)
        set(v) = sp.edit { putBoolean("minimap_show_chat_rings", v) }

    var miniMapShowWhisperRing: Boolean
        get() = sp.getBoolean("minimap_show_whisper_ring", true)
        set(v) = sp.edit { putBoolean("minimap_show_whisper_ring", v) }

    var miniMapShowChatRing: Boolean
        get() = sp.getBoolean("minimap_show_chat_ring", true)
        set(v) = sp.edit { putBoolean("minimap_show_chat_ring", v) }

    var miniMapShowShoutRing: Boolean
        get() = sp.getBoolean("minimap_show_shout_ring", true)
        set(v) = sp.edit { putBoolean("minimap_show_shout_ring", v) }

    var miniMapShowObjects: Boolean
        get() = sp.getBoolean("minimap_show_objects", false)
        set(v) = sp.edit { putBoolean("minimap_show_objects", v) }

    var miniMapShowPropertyLines: Boolean
        get() = sp.getBoolean("minimap_show_property_lines", true)
        set(v) = sp.edit { putBoolean("minimap_show_property_lines", v) }

    var miniMapShowParcelsForSale: Boolean
        get() = sp.getBoolean("minimap_show_parcels_for_sale", false)
        set(v) = sp.edit { putBoolean("minimap_show_parcels_for_sale", v) }

    var savedPosePresetsJson: String
        get() = sp.getString("avatar_pose_presets_json", "[]") ?: "[]"
        set(v) = sp.edit { putString("avatar_pose_presets_json", v) }

    var cameraBookmarksJson: String
        get() = sp.getString("phototools_camera_bookmarks_json", "[]") ?: "[]"
        set(v) = sp.edit { putString("phototools_camera_bookmarks_json", v) }

    var cinematicLookJson: String
        get() = sp.getString("phototools_cinematic_look_json", "") ?: ""
        set(v) = sp.edit { putString("phototools_cinematic_look_json", v) }

    var savedLookPresetsJson: String
        get() = sp.getString("phototools_saved_look_presets_json", "[]") ?: "[]"
        set(v) = sp.edit { putString("phototools_saved_look_presets_json", v) }

    fun loadCinematicLook(): app.linkpoint.core.scene.CinematicLookSettings = app.linkpoint.core.scene.CinematicLookCodec.decodeSettings(cinematicLookJson)

    fun saveCinematicLook(settings: app.linkpoint.core.scene.CinematicLookSettings) {
        cinematicLookJson = app.linkpoint.core.scene.CinematicLookCodec.encodeSettings(settings)
    }

    fun loadSavedLookPresets(): List<app.linkpoint.core.scene.SavedLookPreset> = app.linkpoint.core.scene.CinematicLookCodec.decodePresets(savedLookPresetsJson)

    fun saveSavedLookPresets(presets: List<app.linkpoint.core.scene.SavedLookPreset>) {
        savedLookPresetsJson = app.linkpoint.core.scene.CinematicLookCodec.encodePresets(presets)
    }

    /** Per-grid persisted recent teleport history for the searchable dropdown picker. */
    fun loadRecentTeleportLocations(gridKey: String): List<app.linkpoint.core.model.TeleportHistoryEntry> {
        val canonicalKey = "recent_teleports_${canonicalGridCacheKey(gridKey)}"
        if (sp.contains(canonicalKey)) {
            return RecentTeleportCodec.decode(sp.getString(canonicalKey, null))
        }
        val legacyKey = "recent_teleports_${ChatLogStore.sanitizeKey(gridKey.ifBlank { "default" })}"
        if (legacyKey != canonicalKey && sp.contains(legacyKey)) {
            val raw = sp.getString(legacyKey, null)
            sp.edit {
                if (raw != null) putString(canonicalKey, raw)
                remove(legacyKey)
            }
            return RecentTeleportCodec.decode(raw)
        }
        return emptyList()
    }

    fun saveRecentTeleportLocations(
        gridKey: String,
        entries: List<app.linkpoint.core.model.TeleportHistoryEntry>,
    ) {
        val canonicalKey = "recent_teleports_${canonicalGridCacheKey(gridKey)}"
        val legacyKey = "recent_teleports_${ChatLogStore.sanitizeKey(gridKey.ifBlank { "default" })}"
        val normalized = app.linkpoint.core.model.TeleportHistoryFilter.mergeRecent(entries, emptyList())
        sp.edit {
            putString(canonicalKey, RecentTeleportCodec.encode(normalized))
            if (legacyKey != canonicalKey && sp.contains(legacyKey)) {
                remove(legacyKey)
            }
        }
    }

    fun clearRecentTeleportLocations(gridKey: String) {
        val canonicalKey = "recent_teleports_${canonicalGridCacheKey(gridKey)}"
        val legacyKey = "recent_teleports_${ChatLogStore.sanitizeKey(gridKey.ifBlank { "default" })}"
        sp.edit {
            remove(canonicalKey)
            if (legacyKey != canonicalKey) {
                remove(legacyKey)
            }
        }
    }

    /**
     * Captures a read-only snapshot of all currently persisted, allowlisted preferences in
     * [categories]. Excluded keys (secrets, device ID, ToS flags, ephemeral caches) are never read.
     */
    fun captureSettingsSnapshot(
        categories: Set<SettingsCategory> = SettingsCategory.entries.toSet(),
    ): Map<SettingsCategory, Map<String, TypedPrefValue>> {
        val result = LinkedHashMap<SettingsCategory, LinkedHashMap<String, TypedPrefValue>>()
        for (cat in SettingsCategory.entries) {
            if (cat in categories) {
                result[cat] = LinkedHashMap()
            }
        }
        val allEntries = sp.all
        for ((key, rawValue) in allEntries) {
            val resolved = PrefsKeyRegistry.resolve(key) ?: continue
            if (resolved.category !in categories) continue
            val typed = TypedPrefValue.fromRaw(rawValue, resolved.valueType) ?: continue
            result[resolved.category]?.set(key, typed)
        }
        return result
    }

    /**
     * Builds a versioned [SettingsBackupDocument] containing only allowlisted non-secret keys
     * belonging to [categories].
     */
    fun exportSettingsBackup(
        appVersion: String,
        categories: Set<SettingsCategory> = SettingsCategory.entries.toSet(),
        now: java.time.Instant = java.time.Instant.now(),
    ): SettingsBackupDocument = SettingsBackupDocument(
        schemaVersion = SettingsBackupCodec.CURRENT_SCHEMA_VERSION,
        exportedAtUtc = now.toString(),
        appVersion = appVersion,
        categories = captureSettingsSnapshot(categories),
    )

    /**
     * Applies only [selectedCategories] from a validated [document], returning a
     * [SettingsImportResult] with an in-memory rollback snapshot for undo.
     *
     * Any key outside [PrefsKeyRegistry] or mismatched with its category/type is rejected
     * before any write occurs.
     */
    fun importSettingsBackup(
        document: SettingsBackupDocument,
        selectedCategories: Set<SettingsCategory>,
    ): SettingsImportResult {
        val validatedEntries = LinkedHashMap<String, TypedPrefValue>()
        val appliedCategories = LinkedHashSet<SettingsCategory>()
        for (category in SettingsCategory.entries) {
            if (category !in selectedCategories) continue
            val entries = document.categories[category] ?: continue
            appliedCategories += category
            for ((key, typed) in entries) {
                val resolved = PrefsKeyRegistry.resolve(key)
                    ?: throw IllegalArgumentException("Refusing to import non-allowlisted key '$key'")
                require(resolved.category == category) {
                    "Refusing to import key '$key' into wrong category '${category.wireKey}'"
                }
                require(typed.type == resolved.valueType) {
                    "Refusing to import key '$key' with mismatched type '${typed.type.wireName}'"
                }
                validatedEntries[key] = typed
            }
        }
        val rollback = SettingsRollbackSnapshot(
            categories = appliedCategories,
            previousValues = captureSettingsSnapshot(appliedCategories),
        )
        // Map legacy app_locale_tags backup entries into the canonical app_language_tag key
        // so old backups import cleanly without keeping dual locale keys in SharedPreferences.
        val legacyLocaleEntry = validatedEntries.remove(KEY_APP_LOCALE_TAGS) as? TypedPrefValue.StringVal
        var clearLegacyLocaleKey = legacyLocaleEntry != null
        if (legacyLocaleEntry != null) {
            val existingCanonical = (validatedEntries[KEY_APP_LANGUAGE_TAG] as? TypedPrefValue.StringVal)?.value
            if (existingCanonical.isNullOrBlank()) {
                val mappedTag = app.linkpoint.viewer.locale.AppLocaleController.normalizeStoredTag(legacyLocaleEntry.value)
                validatedEntries[KEY_APP_LANGUAGE_TAG] = TypedPrefValue.StringVal(mappedTag)
            }
        } else if (KEY_APP_LANGUAGE_TAG in validatedEntries) {
            val canonicalRaw = (validatedEntries[KEY_APP_LANGUAGE_TAG] as? TypedPrefValue.StringVal)?.value
            if (canonicalRaw != null) {
                validatedEntries[KEY_APP_LANGUAGE_TAG] = TypedPrefValue.StringVal(
                    app.linkpoint.viewer.locale.AppLocaleController.normalizeStoredTag(canonicalRaw),
                )
            }
            clearLegacyLocaleKey = true
        }
        if (validatedEntries.isNotEmpty() || clearLegacyLocaleKey) {
            sp.edit {
                for ((key, typed) in validatedEntries) {
                    writeTypedPref(key, typed)
                }
                if (clearLegacyLocaleKey) {
                    remove(KEY_APP_LOCALE_TAGS)
                }
            }
        }
        return SettingsImportResult(
            appliedCategories = appliedCategories,
            appliedEntryCount = validatedEntries.size,
            rollbackSnapshot = rollback,
        )
    }

    /**
     * Removes all allowlisted preference keys belonging to [categories] so getters fall back to
     * their built-in defaults. Returns an in-memory [SettingsRollbackSnapshot] for undo.
     *
     * Never removes Keystore secrets (`pwd:*`, `mfa:*`, `local_grid_access_code`,
     * `mcp_bearer_token`, `mcp_relay_token`), `device`, or `tos_accepted_*`.
     */
    fun resetSettingsCategories(
        categories: Set<SettingsCategory>,
    ): SettingsRollbackSnapshot {
        val rollback = SettingsRollbackSnapshot(
            categories = categories.toSet(),
            previousValues = captureSettingsSnapshot(categories),
        )
        val keysToRemove = LinkedHashSet<String>()
        for (cat in categories) {
            keysToRemove.addAll(PrefsKeyRegistry.exactKeysFor(cat))
        }
        for (storedKey in sp.all.keys) {
            val resolved = PrefsKeyRegistry.resolve(storedKey) ?: continue
            if (resolved.category in categories) {
                keysToRemove += storedKey
            }
        }
        if (keysToRemove.isNotEmpty()) {
            sp.edit {
                for (key in keysToRemove) {
                    if (!PrefsKeyRegistry.isExcludedKey(key)) {
                        remove(key)
                    }
                }
            }
        }
        return rollback
    }

    /**
     * Restores the exact allowlisted preference state captured in [snapshot], removing any keys
     * added to [SettingsRollbackSnapshot.categories] since the snapshot was taken and writing
     * back every previously stored key-value pair. Excluded keys are never touched.
     */
    fun restoreSettingsRollback(snapshot: SettingsRollbackSnapshot) {
        val keysToRemove = LinkedHashSet<String>()
        for (cat in snapshot.categories) {
            keysToRemove.addAll(PrefsKeyRegistry.exactKeysFor(cat))
        }
        for (storedKey in sp.all.keys) {
            val resolved = PrefsKeyRegistry.resolve(storedKey) ?: continue
            if (resolved.category in snapshot.categories) {
                keysToRemove += storedKey
            }
        }
        sp.edit {
            for (key in keysToRemove) {
                if (!PrefsKeyRegistry.isExcludedKey(key)) {
                    remove(key)
                }
            }
            for ((cat, entries) in snapshot.previousValues) {
                if (cat !in snapshot.categories) continue
                for ((key, typed) in entries) {
                    val resolved = PrefsKeyRegistry.resolve(key) ?: continue
                    if (resolved.category == cat && resolved.valueType == typed.type) {
                        writeTypedPref(key, typed)
                    }
                }
            }
        }
    }

    private fun SharedPreferences.Editor.writeTypedPref(key: String, typed: TypedPrefValue) {
        when (typed) {
            is TypedPrefValue.StringVal -> putString(key, typed.value)
            is TypedPrefValue.BooleanVal -> putBoolean(key, typed.value)
            is TypedPrefValue.IntVal -> putInt(key, typed.value)
            is TypedPrefValue.LongVal -> putLong(key, typed.value)
            is TypedPrefValue.FloatVal -> putFloat(key, typed.value)
        }
    }

    fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
        sp.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
        sp.unregisterOnSharedPreferenceChangeListener(listener)
    }
}
