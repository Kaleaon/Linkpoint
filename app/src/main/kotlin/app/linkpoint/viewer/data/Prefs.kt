package app.linkpoint.viewer.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.AccountKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.Contacts
import app.linkpoint.core.tools.RlvaEngine
import app.linkpoint.core.tools.RlvaOwnerVerificationMode
import app.linkpoint.viewer.security.BiometricGatePolicy
import app.linkpoint.viewer.world.AntiAliasingMode
import app.linkpoint.viewer.world.SsaoQuality
import java.util.UUID

/** Small on-device settings store. Saved passwords & MFA device hashes are encrypted via Android Keystore AES-GCM. */
class Prefs(
    private val sp: SharedPreferences,
    val deviceTierDefaults: DeviceTierDefaults = DeviceTierDefaults.STANDARD,
) {
    constructor(
        context: Context,
        deviceTierDefaults: DeviceTierDefaults = DeviceTierDefaults.STANDARD,
    ) : this(context.getSharedPreferences("linkpoint", Context.MODE_PRIVATE), deviceTierDefaults)

    var paletteKey: String
        get() = sp.getString("palette", "ink") ?: "ink"
        set(v) = sp.edit { putString("palette", v) }
    var layoutKey: String
        get() = sp.getString("layout", "polished") ?: "polished"
        set(v) = sp.edit { putString("layout", v) }

    /** Persisted BCP-47 language tag, or empty string for System default. */
    var appLanguageTag: String
        get() = sp.getString(KEY_APP_LANGUAGE_TAG, "") ?: ""
        set(v) = sp.edit { putString(KEY_APP_LANGUAGE_TAG, v) }

    /** Persisted BCP-47 language tags for per-app locale wrapping on API 26–32 (empty = system default). */
    var appLocaleTags: String
        get() = sp.getString(KEY_APP_LOCALE_TAGS, "") ?: ""
        set(v) = sp.edit { putString(KEY_APP_LOCALE_TAGS, v) }

    /** Optional CRT scanline & subtle phosphor vignette overlay when Pip-Boy layout is active. */
    var crtEffectsEnabled: Boolean
        get() = sp.getBoolean("crt_effects_enabled", deviceTierDefaults.crtEffectsEnabled)
        set(v) = sp.edit { putBoolean("crt_effects_enabled", v) }

    /** Optional Liquid Glass AGSL refractive shader, frosted blur, and wave atmosphere effects. */
    var glassEffectsEnabled: Boolean
        get() = sp.getBoolean("glass_effects_enabled", deviceTierDefaults.glassEffectsEnabled)
        set(v) = sp.edit { putBoolean("glass_effects_enabled", v) }
    var gridKey: String
        get() {
            val stored = sp.getString("grid", "agni") ?: "agni"
            if (stored != Grid.LEGACY_MOCK_KEY) return stored
            sp.edit { putString("grid", Grid.LOCAL.key) }
            return Grid.LOCAL.key
        }
        set(v) = sp.edit { putString("grid", v) }

    /**
     * Active grid cache namespace key used to isolate per-agent cached preferences (mute lists,
     * notification center history) across grids even when two grids share the same agent UUID.
     */
    @Volatile
    var activeGridCacheKey: String = GridCacheKey.fromIdentity(gridKey)
        set(value) {
            field = GridCacheKey.sanitize(value)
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
    var autoSendDictatedChat: Boolean
        get() = sp.getBoolean("auto_send_dictated_chat", false)
        set(v) = sp.edit { putBoolean("auto_send_dictated_chat", v) }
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

    var antiAliasingMode: AntiAliasingMode
        get() = AntiAliasingMode.byKey(sp.getString("anti_aliasing_mode", AntiAliasingMode.DEFAULT.key))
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

    private val secrets = SecretStore(sp)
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

    companion object {
        private const val LOCAL_GRID_ACCESS_CODE = "local_grid_access_code"
        private const val MCP_BEARER_TOKEN = "mcp_bearer_token"
        private const val MCP_RELAY_TOKEN = "mcp_relay_token"
        const val KEY_KEEP_WIFI_ON = "keep_wifi_on"
        const val KEY_APP_LANGUAGE_TAG = "app_language_tag"
        const val KEY_APP_LOCALE_TAGS = "app_locale_tags"
        const val KEY_BIOMETRIC_PAYMENT_CONFIRM = "biometric_payment_confirm_enabled"
        const val KEY_BIOMETRIC_PAYMENT_THRESHOLD = "biometric_payment_threshold_linden"
        const val KEY_BIOMETRIC_SAVED_ACCOUNT_UNLOCK = "biometric_saved_account_unlock_enabled"
        internal const val KEY_NOTIFY_IM_GROUP_LEGACY = "notify_im_group"
        internal const val KEY_NOTIFY_IM_GROUP_MIGRATED = "notify_im_group_migrated"
        internal const val KEY_NOTIFY_PRIVATE_IM = "notify_private_im"
        internal const val KEY_NOTIFY_GROUP_CHAT = "notify_group_chat"
        internal const val KEY_NOTIFY_LOCAL_CHAT = "notify_local_chat"
        internal const val KEY_NOTIFY_INVENTORY_OFFERS = "notify_inventory_offers"
        internal const val KEY_NOTIFY_WORLD_ALERTS = "notify_world_alerts"
        internal const val KEY_NOTIFY_INCOMING_VOICE_CALLS = "notify_incoming_voice_calls"
        internal const val KEY_NOTIFY_TONE_PREFIX = "notify_tone_"
        internal const val KEY_NOTIFY_REVISION_PREFIX = "notify_channel_rev_"
        internal const val KEY_NOTIFY_CHAT_BUBBLES = "notify_chat_bubbles"
        internal const val KEY_CACHED_GPU_RENDERER = "cached_gpu_renderer"
        internal const val KEY_CACHED_GPU_RENDERER_FINGERPRINT = "cached_gpu_renderer_fingerprint"

        /** Tri-state notification tone sentinel representing an explicitly silent channel. */
        const val NOTIFICATION_TONE_SILENT = "silent"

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

        fun readAppLanguageTag(context: Context): String = context.getSharedPreferences("linkpoint", Context.MODE_PRIVATE)
            .getString(KEY_APP_LANGUAGE_TAG, "")
            .orEmpty()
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
        val cleanKey = key.trim().lowercase()
        val existing = loadCustomGrids()
        val removed = existing.firstOrNull { it.key == cleanKey }
        val updated = existing.filterNot { it.key == cleanKey }
        val mfaPrefix = AccountKey.mfaCustomPrefix(cleanKey)
        val pwdPrefix = AccountKey.passwordCustomPrefix(cleanKey)
        val gridScope = if (removed != null) GridCacheKey.fromGrid(removed) else GridCacheKey.fromIdentity(cleanKey)
        val muteRawPrefix = "mute_raw_${gridScope}_"
        val muteCrcPrefix = "mute_crc_${gridScope}_"
        val notifPrefix = "notifications_${gridScope}_"
        val safeTpKey = "recent_teleports_${cleanKey.replace(Regex("[^a-z0-9._-]"), "_").ifBlank { "default" }}"
        val cachedFavPrefix = "cached_favorites_${ChatLogStore.sanitizeKey(cleanKey)}_"
        val matchingKeys = sp.all.keys.filter { storedKey ->
            storedKey.startsWith(mfaPrefix) ||
                storedKey.startsWith(pwdPrefix) ||
                storedKey.startsWith(muteRawPrefix) ||
                storedKey.startsWith(muteCrcPrefix) ||
                storedKey.startsWith(notifPrefix) ||
                storedKey.startsWith(cachedFavPrefix) ||
                storedKey == safeTpKey
        }
        val resetGrid = gridKey == cleanKey
        sp.edit {
            putString("custom_grids", Grid.encodeCustomList(updated))
            for (storedKey in matchingKeys) {
                remove(storedKey)
            }
            if (resetGrid) {
                putString("grid", Grid.AGNI.key)
            }
        }
        return updated
    }

    fun loadContacts(): List<Contact> = Contacts.decode(sp.getString("contacts", null))
    fun saveContacts(list: List<Contact>) = sp.edit { putString("contacts", Contacts.encode(list)) }

    /** Firestorm-compatible RLVa protocol support — strictly OFF by default. */
    var rlvaEnabled: Boolean
        get() = sp.getBoolean("rlva_enabled", false)
        set(v) = sp.edit { putBoolean("rlva_enabled", v) }

    /** Policy controlling which object owners may issue RLVa `@commands` (defaults to [RlvaOwnerVerificationMode.OWNER_ONLY]). */
    var rlvaOwnerVerificationMode: RlvaOwnerVerificationMode
        get() = RlvaOwnerVerificationMode.fromKey(sp.getString("rlva_owner_verification_mode", null))
        set(v) = sp.edit { putString("rlva_owner_verification_mode", v.name) }

    fun loadRlvaTrustedOwners(): Set<UUID> {
        val raw = sp.getString("rlva_trusted_owners", null).orEmpty()
        if (raw.isBlank()) return emptySet()
        return raw.split(',')
            .mapNotNull { token -> runCatching { UUID.fromString(token.trim()) }.getOrNull() }
            .filterTo(LinkedHashSet()) { it != RlvaEngine.NULL_UUID }
    }

    fun saveRlvaTrustedOwners(owners: Set<UUID>) {
        val encoded = owners
            .filter { it != RlvaEngine.NULL_UUID }
            .map { it.toString() }
            .sorted()
            .joinToString(",")
        sp.edit { putString("rlva_trusted_owners", encoded) }
    }

    // ---- Lovense Standard API local bridge (strictly opt-in, OFF by default) ----
    var lovenseEnabled: Boolean
        get() = sp.getBoolean("lovense_enabled", false)
        set(v) = sp.edit { putBoolean("lovense_enabled", v) }

    var lovenseHost: String
        get() = sp.getString("lovense_host", app.linkpoint.core.tools.LovenseConfig.DEFAULT_HOST)
            ?.trim()
            ?.ifBlank { app.linkpoint.core.tools.LovenseConfig.DEFAULT_HOST }
            ?: app.linkpoint.core.tools.LovenseConfig.DEFAULT_HOST
        set(v) = sp.edit {
            putString("lovense_host", v.trim().ifBlank { app.linkpoint.core.tools.LovenseConfig.DEFAULT_HOST })
        }

    var lovenseHttpPort: Int
        get() = sp.getInt("lovense_http_port", app.linkpoint.core.tools.LovenseConfig.DEFAULT_HTTP_PORT)
            .coerceIn(1, 65535)
        set(v) = sp.edit { putInt("lovense_http_port", v.coerceIn(1, 65535)) }

    var lovenseHttpsPort: Int
        get() = sp.getInt("lovense_https_port", app.linkpoint.core.tools.LovenseConfig.DEFAULT_HTTPS_PORT)
            .coerceIn(1, 65535)
        set(v) = sp.edit { putInt("lovense_https_port", v.coerceIn(1, 65535)) }

    var lovenseUseHttps: Boolean
        get() = sp.getBoolean("lovense_use_https", false)
        set(v) = sp.edit { putBoolean("lovense_use_https", v) }

    var lovenseIntensityCap: Int
        get() = sp.getInt("lovense_intensity_cap", app.linkpoint.core.tools.LovenseConfig.DEFAULT_INTENSITY_CAP)
            .coerceIn(
                app.linkpoint.core.tools.LovenseConfig.MIN_INTENSITY_CAP,
                app.linkpoint.core.tools.LovenseConfig.MAX_INTENSITY_CAP,
            )
        set(v) = sp.edit {
            putInt(
                "lovense_intensity_cap",
                v.coerceIn(
                    app.linkpoint.core.tools.LovenseConfig.MIN_INTENSITY_CAP,
                    app.linkpoint.core.tools.LovenseConfig.MAX_INTENSITY_CAP,
                ),
            )
        }

    fun loadLovenseTrustedOwners(): Set<UUID> {
        val raw = sp.getString("lovense_trusted_owners", null).orEmpty()
        if (raw.isBlank()) return emptySet()
        return raw.split(',')
            .mapNotNull { token -> runCatching { UUID.fromString(token.trim()) }.getOrNull() }
            .toSet()
    }

    fun saveLovenseTrustedOwners(owners: Set<UUID>) {
        val encoded = owners.map { it.toString() }.sorted().joinToString(",")
        sp.edit { putString("lovense_trusted_owners", encoded) }
    }

    fun loadLovenseConfig(): app.linkpoint.core.tools.LovenseConfig = app.linkpoint.core.tools.LovenseConfig(
        enabled = lovenseEnabled,
        host = lovenseHost,
        httpPort = lovenseHttpPort,
        httpsPort = lovenseHttpsPort,
        useHttps = lovenseUseHttps,
        intensityCap = lovenseIntensityCap,
        trustedOwners = loadLovenseTrustedOwners(),
    ).normalized()

    /** Configurable GPU texture VRAM budget in megabytes (64..1024 MB, default 256 MB). */
    var vramBudgetMb: Int
        get() = sp.getInt("vram_budget_mb", deviceTierDefaults.vramBudgetMb).coerceIn(64, 1024)
        set(v) = sp.edit { putInt("vram_budget_mb", v.coerceIn(64, 1024)) }

    /** Max avatar render complexity (ARC) before JellyDoll fallback (20k..350k, default 120k). */
    var maxAvatarComplexity: Int
        get() = sp.getInt("max_avatar_complexity", app.linkpoint.core.scene.AvatarComplexity.DEFAULT_MAX_COMPLEXITY)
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
        get() = sp.getFloat("shadow_resolution_scale", 1.0f).coerceIn(0.5f, 1.5f)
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
            app.linkpoint.viewer.world.WorldRenderOptimization.DEFAULT_LOD_FACTOR,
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
        get() = sp.getString("frame_rate_cap", app.linkpoint.viewer.world.FrameRateCap.DEFAULT.key)
            ?: app.linkpoint.viewer.world.FrameRateCap.DEFAULT.key
        set(v) = sp.edit { putString("frame_rate_cap", app.linkpoint.viewer.world.FrameRateCap.byKey(v).key) }

    /** Predictive frustum mipmap preloading: preloads low-res mipmaps before objects enter the viewport. */
    var predictiveTexturePreloading: Boolean
        get() = sp.getBoolean("predictive_texture_preloading", deviceTierDefaults.predictiveTexturePreloading)
        set(v) = sp.edit { putBoolean("predictive_texture_preloading", v) }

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

    /** Per-resident JellyDoll / Always-Render overrides (versioned LRU JSON, bounded to 500 entries). */
    fun loadAvatarOverrides(): Map<UUID, app.linkpoint.core.scene.AvatarRenderOverride> = AvatarOverrideCodec.decode(sp.getString("avatar_overrides_v1", null))

    fun saveAvatarOverrides(overrides: Map<UUID, app.linkpoint.core.scene.AvatarRenderOverride>) {
        sp.edit {
            putString("avatar_overrides_v1", AvatarOverrideCodec.encode(overrides))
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

    /** Tactile haptic feedback for 3D viewport interactions, HUD controls, and settings toggles. */
    var hapticFeedbackEnabled: Boolean
        get() = sp.getBoolean("haptic_feedback_enabled", true)
        set(v) = sp.edit { putBoolean("haptic_feedback_enabled", v) }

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
        val scope = GridCacheKey.sanitize(gridScope)
        val rawKey = "mute_raw_${scope}_$agentId"
        val crcKey = "mute_crc_${scope}_$agentId"
        if (!sp.contains(rawKey) && !sp.contains(crcKey)) return null
        val raw = sp.getString(rawKey, "") ?: ""
        val crc = sp.getLong(crcKey, app.linkpoint.core.model.MuteListCodec.crc32(raw)) and 0xFFFFFFFFL
        return app.linkpoint.core.model.CachedMuteList(raw, crc)
    }

    /** Persist the pipe-delimited mute list text and its `LLCRC` for [agentId] on [gridScope]. */
    fun saveCachedMuteList(agentId: UUID, rawText: String, crc: Long, gridScope: String = activeGridCacheKey) {
        val scope = GridCacheKey.sanitize(gridScope)
        val u32 = crc and 0xFFFFFFFFL
        sp.edit {
            putString("mute_raw_${scope}_$agentId", rawText)
            putLong("mute_crc_${scope}_$agentId", u32)
            putLong("last_mute_crc", u32)
        }
    }

    /** [app.linkpoint.core.model.MuteCacheStore] backed by SharedPreferences, isolated per active grid. */
    val muteCacheStore: app.linkpoint.core.model.MuteCacheStore = object : app.linkpoint.core.model.MuteCacheStore {
        override fun load(agentId: UUID) = loadCachedMuteList(agentId)
        override fun save(agentId: UUID, rawText: String, crc: Long) = saveCachedMuteList(agentId, rawText, crc)
    }

    /** Load persisted per-agent Notification Center items and Do Not Disturb state for [gridScope]. */
    fun loadNotifications(agentId: UUID, gridScope: String = activeGridCacheKey): app.linkpoint.core.model.PersistedNotifications? {
        val scope = GridCacheKey.sanitize(gridScope)
        val raw = sp.getString("notifications_${scope}_$agentId", null) ?: return null
        return app.linkpoint.core.model.NotificationCodec.decode(raw)
    }

    /** Persist per-agent Notification Center items (capped at 200) and Do Not Disturb state for [gridScope]. */
    fun saveNotifications(agentId: UUID, state: app.linkpoint.core.model.PersistedNotifications, gridScope: String = activeGridCacheKey) {
        val scope = GridCacheKey.sanitize(gridScope)
        val encoded = app.linkpoint.core.model.NotificationCodec.encode(state)
        sp.edit { putString("notifications_${scope}_$agentId", encoded) }
    }

    /** [app.linkpoint.core.model.NotificationStore] backed by SharedPreferences. */
    val notificationStore: app.linkpoint.core.model.NotificationStore = object : app.linkpoint.core.model.NotificationStore {
        override fun load(agentId: UUID) = loadNotifications(agentId)
        override fun save(agentId: UUID, state: app.linkpoint.core.model.PersistedNotifications) = saveNotifications(agentId, state)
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

    /** Play looping ringtone in-app and post CallStyle alerts when backgrounded for incoming voice calls. */
    var notifyIncomingVoiceCalls: Boolean
        get() = sp.getBoolean(KEY_NOTIFY_INCOMING_VOICE_CALLS, true)
        set(v) = sp.edit { putBoolean(KEY_NOTIFY_INCOMING_VOICE_CALLS, v) }

    /** Whether Android 13+ POST_NOTIFICATIONS runtime permission has already been requested once. */
    var notificationPermissionRequested: Boolean
        get() = sp.getBoolean("notification_permission_requested", false)
        set(v) = sp.edit { putBoolean("notification_permission_requested", v) }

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

    /** Publish Android Conversation Shortcuts and BubbleMetadata for Private IM and Group Chat notifications (API 30+). */
    var notifyChatBubbles: Boolean
        get() = sp.getBoolean(KEY_NOTIFY_CHAT_BUBBLES, true)
        set(v) = sp.edit { putBoolean(KEY_NOTIFY_CHAT_BUBBLES, v) }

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

    /** Keep the 3D Filament scene warm in the background when switching to Chat, Map, or other tabs. */
    var keepWorldSceneInBackground: Boolean
        get() = sp.getBoolean("keep_world_scene_in_background", deviceTierDefaults.keepWorldSceneInBackground)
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
        get() = sp.getBoolean("aurora_god_rays_enabled", true)
        set(v) = sp.edit { putBoolean("aurora_god_rays_enabled", v) }

    /** Crepuscular god-ray intensity multiplier in [0f, 1f]. */
    var auroraGodRaysIntensity: Float
        get() = sp.getFloat("aurora_god_rays_intensity", 0.65f).coerceIn(0f, 1f)
        set(v) = sp.edit { putFloat("aurora_god_rays_intensity", v.coerceIn(0f, 1f)) }

    /** Twilight/night northern lights sky dome aurora toggle. */
    var auroraSkyEnabled: Boolean
        get() = sp.getBoolean("aurora_sky_enabled", true)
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

    /** Saved quick hover-height offset in meters (`-2.00..+2.00`) per avatar UUID. */
    fun avatarHoverHeight(avatarId: UUID): Float = sp.getFloat("avatar_hover_z_$avatarId", 0f).coerceIn(-2.0f, 2.0f)

    fun setAvatarHoverHeight(avatarId: UUID, zMeters: Float) {
        val clamped = if (zMeters.isFinite()) zMeters.coerceIn(-2.0f, 2.0f) else 0f
        sp.edit { putFloat("avatar_hover_z_$avatarId", clamped) }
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

    /** Per-account client-side Animation Overrider (AO) sets & toggle. */
    fun loadAoProfile(accountKey: String): app.linkpoint.core.tools.AoProfile {
        val safe = ChatLogStore.sanitizeKey(accountKey)
        return app.linkpoint.core.tools.AoCodec.decode(sp.getString("ao_profile_$safe", null))
    }

    fun saveAoProfile(accountKey: String, profile: app.linkpoint.core.tools.AoProfile) {
        val safe = ChatLogStore.sanitizeKey(accountKey)
        sp.edit { putString("ao_profile_$safe", app.linkpoint.core.tools.AoCodec.encode(profile)) }
    }

    /** Per-account/grid permanent Asset Blacklist entries (objects, avatars, textures, sounds). */
    fun loadAssetBlacklist(accountKey: String): List<app.linkpoint.core.scene.AssetBlacklistEntry> {
        val safe = ChatLogStore.sanitizeKey(accountKey)
        return app.linkpoint.core.scene.AssetBlacklistCodec.decode(sp.getString("asset_blacklist_v1_$safe", null))
    }

    fun saveAssetBlacklist(accountKey: String, entries: List<app.linkpoint.core.scene.AssetBlacklistEntry>) {
        val safe = ChatLogStore.sanitizeKey(accountKey)
        sp.edit { putString("asset_blacklist_v1_$safe", app.linkpoint.core.scene.AssetBlacklistCodec.encode(entries)) }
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
        sp.edit {
            putString("saved_account_profiles", SavedAccountCodec.encode(updated))
            if (favKey != null) {
                remove(favKey)
            }
        }
        return updated
    }

    private fun cachedFavoritesStorageKey(gridKey: String, residentName: String): String? {
        val cleanGrid = gridKey.trim().lowercase(java.util.Locale.US)
        val cleanName = residentName.trim()
        if (cleanGrid.isEmpty() || cleanName.isEmpty()) return null
        val safeGrid = ChatLogStore.sanitizeKey(cleanGrid)
        val accountHash = AccountKey.of(cleanGrid, cleanName)
        return "cached_favorites_${safeGrid}_$accountHash"
    }

    /** Per-account cached favorite landmarks resolved during connected sessions for LoginScreen. */
    fun loadCachedFavoriteLandmarks(gridKey: String, residentName: String): List<CachedFavoriteLandmark> {
        val key = cachedFavoritesStorageKey(gridKey, residentName) ?: return emptyList()
        return CachedFavoriteLandmarkCodec.decode(sp.getString(key, null))
    }

    fun saveCachedFavoriteLandmarks(
        gridKey: String,
        residentName: String,
        landmarks: List<CachedFavoriteLandmark>,
    ) {
        val key = cachedFavoritesStorageKey(gridKey, residentName) ?: return
        val encoded = CachedFavoriteLandmarkCodec.encode(landmarks)
        sp.edit {
            if (encoded.isEmpty()) {
                remove(key)
            } else {
                putString(key, encoded)
            }
        }
    }

    fun clearCachedFavoriteLandmarks(gridKey: String, residentName: String) {
        val key = cachedFavoritesStorageKey(gridKey, residentName) ?: return
        sp.edit { remove(key) }
    }

    // ---- Local MCP Server & Phase 1 Studio Preferences ----
    var mcpEnabled: Boolean
        get() = sp.getBoolean("mcp_enabled", false)
        set(v) = sp.edit { putBoolean("mcp_enabled", v) }

    var mcpLanEnabled: Boolean
        get() = sp.getBoolean("mcp_lan_enabled", false)
        set(v) = sp.edit { putBoolean("mcp_lan_enabled", v) }

    var mcpAccessScope: app.linkpoint.core.mcp.McpAccessScope
        get() {
            val saved = sp.getString("mcp_access_scope", null)
            val parsed = saved?.let { raw ->
                runCatching { app.linkpoint.core.mcp.McpAccessScope.valueOf(raw) }.getOrNull()
            }
            if (parsed != null) return parsed
            return if (mcpLanEnabled) {
                app.linkpoint.core.mcp.McpAccessScope.LAN
            } else {
                app.linkpoint.core.mcp.McpAccessScope.LOOPBACK
            }
        }
        set(v) = sp.edit {
            putString("mcp_access_scope", v.name)
            putBoolean("mcp_lan_enabled", v == app.linkpoint.core.mcp.McpAccessScope.LAN || v == app.linkpoint.core.mcp.McpAccessScope.REMOTE_PUBLIC)
        }

    var mcpPublicEndpointUrl: String
        get() = sp.getString("mcp_public_endpoint_url", "")?.trim().orEmpty()
        set(v) = sp.edit { putString("mcp_public_endpoint_url", v.trim().take(512)) }

    var mcpRelayUrl: String
        get() = sp.getString("mcp_relay_url", "")?.trim().orEmpty()
        set(v) = sp.edit { putString("mcp_relay_url", v.trim().take(512)) }

    var mcpPort: Int
        get() = sp.getInt("mcp_port", app.linkpoint.core.mcp.McpLocalServer.DEFAULT_PORT).coerceIn(1024, 65535)
        set(v) = sp.edit { putInt("mcp_port", v.coerceIn(1024, 65535)) }

    var mcpApprovalTimeoutMs: Long
        get() = sp.getLong(
            "mcp_approval_timeout_ms",
            app.linkpoint.core.mcp.McpPolicyController.DEFAULT_APPROVAL_TIMEOUT_MS,
        ).coerceIn(
            app.linkpoint.core.mcp.McpPolicyController.MIN_APPROVAL_TIMEOUT_MS,
            app.linkpoint.core.mcp.McpPolicyController.MAX_APPROVAL_TIMEOUT_MS,
        )
        set(v) = sp.edit {
            putLong(
                "mcp_approval_timeout_ms",
                v.coerceIn(
                    app.linkpoint.core.mcp.McpPolicyController.MIN_APPROVAL_TIMEOUT_MS,
                    app.linkpoint.core.mcp.McpPolicyController.MAX_APPROVAL_TIMEOUT_MS,
                ),
            )
        }

    val mcpBearerToken: String
        get() {
            secrets.get(MCP_BEARER_TOKEN).takeIf { it.length >= 16 }?.let { return it }
            val generated = app.linkpoint.core.mcp.McpLocalServer.generateBearerToken()
            secrets.put(MCP_BEARER_TOKEN, generated)
            return secrets.get(MCP_BEARER_TOKEN).takeIf { it.length >= 16 } ?: generated
        }

    fun rotateMcpBearerToken(): String {
        val generated = app.linkpoint.core.mcp.McpLocalServer.generateBearerToken()
        secrets.put(MCP_BEARER_TOKEN, generated)
        return secrets.get(MCP_BEARER_TOKEN).takeIf { it.length >= 16 } ?: generated
    }

    /**
     * Dedicated registration/session token sent in the outbound `wss://` relay WebSocket handshake.
     * Kept strictly separate from [mcpBearerToken] so the relay server never receives the local MCP
     * client authorization secret.
     */
    val mcpRelayToken: String
        get() {
            val existingBearer = secrets.get(MCP_BEARER_TOKEN)
            secrets.get(MCP_RELAY_TOKEN)
                .takeIf { it.length >= 16 && it != existingBearer }
                ?.let { return it }
            return rotateMcpRelayToken()
        }

    fun rotateMcpRelayToken(): String {
        val existingBearer = secrets.get(MCP_BEARER_TOKEN)
        var generated = app.linkpoint.core.mcp.McpLocalServer.generateBearerToken()
        while (generated == existingBearer) {
            generated = app.linkpoint.core.mcp.McpLocalServer.generateBearerToken()
        }
        secrets.put(MCP_RELAY_TOKEN, generated)
        return secrets.get(MCP_RELAY_TOKEN).takeIf { it.length >= 16 && it != existingBearer } ?: generated
    }

    fun loadMcpToolPermissions(): Map<String, String> {
        val raw = sp.getString("mcp_tool_permissions", null).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return raw.split(';').mapNotNull { entry ->
            val idx = entry.indexOf('=')
            if (idx > 0) entry.substring(0, idx) to entry.substring(idx + 1) else null
        }.toMap()
    }

    fun saveMcpToolPermissions(perms: Map<String, String>) {
        val encoded = perms.entries.joinToString(";") { "${it.key}=${it.value}" }
        sp.edit { putString("mcp_tool_permissions", encoded) }
    }

    var weatherPresetKey: String
        get() = sp.getString("weather_preset_key", app.linkpoint.core.env.WeatherPreset.CLEAR.name)
            ?: app.linkpoint.core.env.WeatherPreset.CLEAR.name
        set(v) = sp.edit { putString("weather_preset_key", v) }

    var miniMapVisible: Boolean
        get() = sp.getBoolean("minimap_visible", false)
        set(v) = sp.edit { putBoolean("minimap_visible", v) }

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
        val safe = ChatLogStore.sanitizeKey(gridKey.ifBlank { "default" })
        return RecentTeleportCodec.decode(sp.getString("recent_teleports_$safe", null))
    }

    fun saveRecentTeleportLocations(
        gridKey: String,
        entries: List<app.linkpoint.core.model.TeleportHistoryEntry>,
    ) {
        val safe = ChatLogStore.sanitizeKey(gridKey.ifBlank { "default" })
        val normalized = app.linkpoint.core.model.TeleportHistoryFilter.mergeRecent(entries, emptyList())
        sp.edit { putString("recent_teleports_$safe", RecentTeleportCodec.encode(normalized)) }
    }

    fun clearRecentTeleportLocations(gridKey: String) {
        val safe = ChatLogStore.sanitizeKey(gridKey.ifBlank { "default" })
        sp.edit { remove("recent_teleports_$safe") }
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
        if (validatedEntries.isNotEmpty()) {
            sp.edit {
                for ((key, typed) in validatedEntries) {
                    writeTypedPref(key, typed)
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

/**
 * Pure-Kotlin one-time migration from legacy `notify_im_group` into separate
 * `notify_private_im` and `notify_group_chat` preferences.
 *
 * Idempotent: once `notify_im_group_migrated` is written, subsequent calls are a no-op
 * and any explicit per-channel preference changes are preserved.
 */
internal fun migrateLegacyNotificationPrefs(
    contains: (String) -> Boolean,
    getBoolean: (String, Boolean) -> Boolean,
    writeAll: (Map<String, Boolean>) -> Unit,
): Boolean {
    if (contains(Prefs.KEY_NOTIFY_IM_GROUP_MIGRATED)) return false
    val updates = LinkedHashMap<String, Boolean>()
    if (contains(Prefs.KEY_NOTIFY_IM_GROUP_LEGACY)) {
        val legacyValue = getBoolean(Prefs.KEY_NOTIFY_IM_GROUP_LEGACY, true)
        if (!contains(Prefs.KEY_NOTIFY_PRIVATE_IM)) {
            updates[Prefs.KEY_NOTIFY_PRIVATE_IM] = legacyValue
        }
        if (!contains(Prefs.KEY_NOTIFY_GROUP_CHAT)) {
            updates[Prefs.KEY_NOTIFY_GROUP_CHAT] = legacyValue
        }
    }
    updates[Prefs.KEY_NOTIFY_IM_GROUP_MIGRATED] = true
    writeAll(updates)
    return true
}
