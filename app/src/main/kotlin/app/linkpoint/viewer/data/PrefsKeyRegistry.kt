package app.linkpoint.viewer.data

import androidx.annotation.StringRes
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.login.AccountKey
import app.linkpoint.viewer.R

/**
 * Six user-facing categories for Linkpoint settings backup, selective restore, and scoped reset.
 */
enum class SettingsCategory(
    val wireKey: String,
    @param:StringRes val titleRes: Int,
    @param:StringRes val summaryRes: Int,
) {
    APPEARANCE_UI(
        wireKey = "appearance_ui",
        titleRes = R.string.settings_backup_cat_appearance_ui,
        summaryRes = R.string.settings_backup_cat_appearance_ui_summary,
    ),
    GRAPHICS_PHOTOTOOLS(
        wireKey = "graphics_phototools",
        titleRes = R.string.settings_backup_cat_graphics_phototools,
        summaryRes = R.string.settings_backup_cat_graphics_phototools_summary,
    ),
    CONTROLS_AUDIO(
        wireKey = "controls_audio",
        titleRes = R.string.settings_backup_cat_controls_audio,
        summaryRes = R.string.settings_backup_cat_controls_audio_summary,
    ),
    GRIDS_NAVIGATION(
        wireKey = "grids_navigation",
        titleRes = R.string.settings_backup_cat_grids_navigation,
        summaryRes = R.string.settings_backup_cat_grids_navigation_summary,
    ),
    SOCIAL_AO(
        wireKey = "social_ao",
        titleRes = R.string.settings_backup_cat_social_ao,
        summaryRes = R.string.settings_backup_cat_social_ao_summary,
    ),
    ADVANCED_STORAGE(
        wireKey = "advanced_storage",
        titleRes = R.string.settings_backup_cat_advanced_storage,
        summaryRes = R.string.settings_backup_cat_advanced_storage_summary,
    ),
    ;

    companion object {
        private val byWireKeyMap = entries.associateBy { it.wireKey }

        fun fromWireKey(wireKey: String?): SettingsCategory? = wireKey?.let { byWireKeyMap[it] }
    }
}

/** SharedPreferences primitive value type enforced during backup encoding and fail-closed decoding. */
enum class PrefValueType(val wireName: String) {
    STRING("string"),
    BOOLEAN("boolean"),
    INT("int"),
    LONG("long"),
    FLOAT("float"),
    ;

    companion object {
        private val byWireNameMap = entries.associateBy { it.wireName }

        fun fromWireName(name: String?): PrefValueType? = name?.let { byWireNameMap[it] }
    }
}

/** Registry entry for a single fixed SharedPreferences key. */
data class ExactPrefKeySpec(
    val key: String,
    val category: SettingsCategory,
    val valueType: PrefValueType,
)

/** Registry entry for a dynamic per-account, per-grid, or per-avatar key prefix. */
data class PrefixPrefKeySpec(
    val prefix: String,
    val category: SettingsCategory,
    val valueType: PrefValueType,
)

/** Resolved allowlist match for a concrete SharedPreferences key. */
data class ResolvedPrefKey(
    val key: String,
    val category: SettingsCategory,
    val valueType: PrefValueType,
)

/**
 * Explicit allowlist mapping every non-secret preference key in [Prefs] to one of six
 * [SettingsCategory] buckets.
 *
 * Security & compliance invariant: Keystore-encrypted secrets (`pwd:*`, `mfa:*`,
 * `local_grid_access_code`, `mcp_bearer_token`, `mcp_relay_token`), device-bound identifiers
 * (`device`), TPV ToS acceptance flags (`tos_accepted_*`), security-critical trust/auth/remote
 * controls (RLVa, Lovense, biometric payment/unlock, Linden spend guardrails, MCP/AppFunctions,
 * and bug auto-upload/endpoints), crash/update bookkeeping (`bug_unacknowledged_crash_id`,
 * `bug_last_exit_ts`, `update_last_check_ms`, `update_skipped_tag`), and ephemeral server caches
 * (`mute_raw_*`, `mute_crc_*`, `last_mute_crc`, `notifications_*`) are strictly excluded and never
 * exported, overwritten, or reset.
 */
object PrefsKeyRegistry {
    /** Exact keys that must NEVER be exported, overwritten, or reset. */
    val EXCLUDED_EXACT_KEYS: Set<String> = setOf(
        // Keystore-encrypted secrets
        "local_grid_access_code",
        "mcp_bearer_token",
        "mcp_relay_token",
        "external_routine_trigger_token",
        // Security-critical trust, authentication, remote-control, and diagnostic-upload controls
        "rlva_enabled",
        "rlva_owner_verification_mode",
        "rlva_trusted_owners",
        "lovense_enabled",
        "lovense_host",
        "lovense_http_port",
        "lovense_https_port",
        "lovense_use_https",
        "lovense_intensity_cap",
        "lovense_trusted_owners",
        Prefs.KEY_BIOMETRIC_PAYMENT_CONFIRM,
        Prefs.KEY_BIOMETRIC_PAYMENT_THRESHOLD,
        Prefs.KEY_BIOMETRIC_SAVED_ACCOUNT_UNLOCK,
        "mcp_enabled",
        "mcp_app_functions_enabled",
        "external_routine_intent_enabled",
        "mcp_lan_enabled",
        "mcp_access_scope",
        "mcp_public_endpoint_url",
        "mcp_relay_url",
        "mcp_port",
        "mcp_tool_permissions",
        "mcp_approval_timeout_ms",
        "bug_auto_upload",
        "bug_upload_endpoint",
        // Device & compliance / crash / update bookkeeping
        "device",
        Prefs.KEY_CACHED_GPU_RENDERER,
        Prefs.KEY_CACHED_GPU_RENDERER_FINGERPRINT,
        Prefs.KEY_VULKAN_AUTO_FALLBACK_FINGERPRINT,
        Prefs.KEY_RENDER_ATTEMPT_MARKER,
        Prefs.KEY_RENDER_CRASH_RECOVERY_NOTICE,
        "bug_unacknowledged_crash_id",
        "bug_last_exit_ts",
        "update_last_check_ms",
        "update_skipped_tag",
        "notification_permission_requested",
        "microphone_permission_requested",
        "camera_permission_requested",
        // Ephemeral server-side cache / legacy migration flags
        "last_mute_crc",
        Prefs.KEY_NOTIFY_IM_GROUP_LEGACY,
        Prefs.KEY_NOTIFY_IM_GROUP_MIGRATED,
        Prefs.KEY_NOTIFY_RADAR_IMPORTANCE_MIGRATED,
        Prefs.KEY_APP_LOCALE_MIGRATED_TO_PLATFORM,
    )

    /** Key prefixes that must NEVER be exported, overwritten, or reset. */
    val EXCLUDED_PREFIXES: Set<String> = setOf(
        AccountKey.PASSWORD_KEY_PREFIX,
        "mfa:",
        "tos_accepted_",
        "mute_raw_",
        "mute_crc_",
        "notifications_",
        "cached_favorites_",
        Prefs.KEY_OUTFIT_METADATA_PREFIX,
        Prefs.KEY_NOTIFY_REVISION_PREFIX,
        Prefs.KEY_RLVA_TRUSTED_OWNERS_V2_PREFIX,
        Prefs.KEY_LOVENSE_TRUSTED_OWNERS_V2_PREFIX,
        Prefs.KEY_LINDEN_SPEND_GUARDRAILS_V1_PREFIX,
    )

    /** Exhaustive allowlist of fixed non-secret keys in [Prefs]. */
    val EXACT_KEYS: List<ExactPrefKeySpec> = buildList {
        // ---- Appearance & UI ----
        add(ExactPrefKeySpec("palette", SettingsCategory.APPEARANCE_UI, PrefValueType.STRING))
        add(ExactPrefKeySpec(Prefs.KEY_CUSTOM_THEME_JSON, SettingsCategory.APPEARANCE_UI, PrefValueType.STRING))
        add(ExactPrefKeySpec("layout", SettingsCategory.APPEARANCE_UI, PrefValueType.STRING))
        add(ExactPrefKeySpec(Prefs.KEY_INVENTORY_LAYOUT_MODE, SettingsCategory.APPEARANCE_UI, PrefValueType.STRING))
        add(ExactPrefKeySpec(Prefs.KEY_INVENTORY_RECENTS_STRIP_COLLAPSED, SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("layout_pack_overrides_v1", SettingsCategory.APPEARANCE_UI, PrefValueType.STRING))
        add(ExactPrefKeySpec("crt_effects_enabled", SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("glass_effects_enabled", SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("large_type_enabled", SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_GESTURES_ENABLED, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("reduce_motion_enabled", SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("show_favorites_bar", SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("minimap_visible", SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("minimap_auto_center", SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("minimap_show_chat_rings", SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("minimap_show_whisper_ring", SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("minimap_show_chat_ring", SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("minimap_show_shout_ring", SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("minimap_show_objects", SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("minimap_show_property_lines", SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("minimap_show_parcels_for_sale", SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("display_name_format", SettingsCategory.APPEARANCE_UI, PrefValueType.STRING))
        add(ExactPrefKeySpec(Prefs.KEY_APP_LANGUAGE_TAG, SettingsCategory.APPEARANCE_UI, PrefValueType.STRING))
        add(ExactPrefKeySpec(Prefs.KEY_APP_LOCALE_TAGS, SettingsCategory.APPEARANCE_UI, PrefValueType.STRING))
        add(ExactPrefKeySpec(Prefs.KEY_PRIVACY_SHIELD_MANUAL_ENABLED, SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_SYSTEM_SEARCH_INDEXING_ENABLED, SettingsCategory.ADVANCED_STORAGE, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_AUTO_BACKUP_SETTINGS_ENABLED, SettingsCategory.ADVANCED_STORAGE, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("hud_global_scale", SettingsCategory.CONTROLS_AUDIO, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("hud_padding_horizontal", SettingsCategory.CONTROLS_AUDIO, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("hud_padding_top", SettingsCategory.CONTROLS_AUDIO, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("hud_padding_bottom", SettingsCategory.CONTROLS_AUDIO, PrefValueType.FLOAT))
        add(ExactPrefKeySpec(Prefs.KEY_BUILD_GRID_FRAME, SettingsCategory.APPEARANCE_UI, PrefValueType.STRING))
        add(ExactPrefKeySpec(Prefs.KEY_BUILD_GRID_SNAP_ENABLED, SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_BUILD_GRID_UNIT_METERS, SettingsCategory.APPEARANCE_UI, PrefValueType.FLOAT))
        add(ExactPrefKeySpec(Prefs.KEY_BUILD_GRID_SNAP_SUB_UNITS, SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_BUILD_GRID_ROTATION_STEP_DEG, SettingsCategory.APPEARANCE_UI, PrefValueType.FLOAT))
        add(ExactPrefKeySpec(Prefs.KEY_BUILD_GRID_DECIMAL_PRECISION, SettingsCategory.APPEARANCE_UI, PrefValueType.INT))
        add(ExactPrefKeySpec(Prefs.KEY_BUILD_STRETCH_BOTH_SIDES, SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_BUILD_STRETCH_TEXTURES, SettingsCategory.APPEARANCE_UI, PrefValueType.BOOLEAN))

        // ---- Graphics & Phototools ----
        add(ExactPrefKeySpec("render_engine_backend", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("filament_graphics_api", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("pbr_materials_enabled", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("dynamic_sky_ibl", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("shadow_detail", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.INT))
        add(ExactPrefKeySpec("shadow_resolution_scale", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("glow_on", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("show_hover_text", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("show_avatar_nameplates", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("show_property_lines", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("show_land_owners", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("ban_line_mode", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("anti_aliasing_mode", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("ssao_quality", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("ssr_enabled", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("bounce_light_level", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.INT))
        add(ExactPrefKeySpec("adaptive_exposure", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("vram_budget_mb", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.INT))
        add(ExactPrefKeySpec("max_texture_dimension", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.INT))
        add(ExactPrefKeySpec("max_avatar_complexity", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.INT))
        add(ExactPrefKeySpec("avatar_overrides_v1", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("stereo_preview_enabled", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("gpu_skinning_enabled", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("draw_distance_meters", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("max_drawn_objects", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.INT))
        add(ExactPrefKeySpec("mesh_lod_factor", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("dynamic_resolution_enabled", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("battery_saver_enabled", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("vsync_mode", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("frame_rate_cap", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("predictive_texture_preloading", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("keep_world_scene_in_background", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("picture_in_picture_enabled", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("show_render_stats", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("show_lag_meter", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("xr_ipd_mm", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("xr_head_tracking_enabled", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("aurora_god_rays_enabled", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("aurora_god_rays_intensity", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("aurora_sky_enabled", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("aurora_sky_intensity", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("aurora_fog_density_multiplier", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("aurora_bloom_strength", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("aurora_progressive_avatar_streaming", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("aurora_avatar_loading_silhouette_mode", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("weather_preset_key", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("saved_graphics_presets_v1", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("graphics_auto_tier_applied_v1", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("camera_bookmarks_v1", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("camera_rails_v1", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("phototools_camera_bookmarks_json", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("phototools_cinematic_look_json", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("phototools_saved_look_presets_json", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("avatar_pose_presets_json", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))
        add(ExactPrefKeySpec("custom_camera_snap", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING))

        // ---- Controls & Audio ----
        add(ExactPrefKeySpec("input_config_v1", SettingsCategory.CONTROLS_AUDIO, PrefValueType.STRING))
        add(ExactPrefKeySpec("movement_control_style", SettingsCategory.CONTROLS_AUDIO, PrefValueType.STRING))
        add(ExactPrefKeySpec("joystick_horizontal_mode", SettingsCategory.CONTROLS_AUDIO, PrefValueType.STRING))
        add(ExactPrefKeySpec("thumbstick_placement", SettingsCategory.CONTROLS_AUDIO, PrefValueType.STRING))
        add(ExactPrefKeySpec("double_tap_land_action", SettingsCategory.CONTROLS_AUDIO, PrefValueType.STRING))
        add(ExactPrefKeySpec("quick_touch_enabled", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("radial_pie_menu_enabled", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("haptic_feedback_enabled", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("world_haptics_enabled", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("gamepad_rumble_enabled", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("world_haptics_intensity", SettingsCategory.CONTROLS_AUDIO, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("world_haptics_quiet_mode", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("auto_send_dictated_chat", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("chat_bar_command_line_enabled", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_CHAT_AUTO_REPLACE_ENABLED, SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_CHAT_AUTO_REPLACE_LISTS_XML, SettingsCategory.CONTROLS_AUDIO, PrefValueType.STRING))
        add(ExactPrefKeySpec("hide_self_in_mouselook", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("mouselook_self_visibility", SettingsCategory.CONTROLS_AUDIO, PrefValueType.STRING))
        add(ExactPrefKeySpec("handheld_gyro_enabled", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("disable_camera_constraints", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("master_muted", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("master_volume", SettingsCategory.CONTROLS_AUDIO, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("sound_on", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("sound_volume", SettingsCategory.CONTROLS_AUDIO, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("music_on", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("music_volume", SettingsCategory.CONTROLS_AUDIO, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("media_on", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("media_volume", SettingsCategory.CONTROLS_AUDIO, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("ui_sounds_on", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("ui_sounds_volume", SettingsCategory.CONTROLS_AUDIO, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("ui_interaction_sounds_on", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("ui_pack_audio_theme_enabled", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("ui_sounds_chat_on", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("ui_sounds_im_groups_on", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("ui_sounds_inventory_commerce_on", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("ui_sounds_world_events_on", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("ui_sounds_camera_ui_on", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("ears_at_camera", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("head_tracked_spatial_audio", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("sound_radar_mode", SettingsCategory.CONTROLS_AUDIO, PrefValueType.STRING))
        add(ExactPrefKeySpec("voice_ptt_enabled", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("voice_ptt_toggle_mode", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("voice_live_captions_enabled", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("spoken_readout_enabled", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("spoken_readout_volume", SettingsCategory.CONTROLS_AUDIO, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("spoken_readout_rate", SettingsCategory.CONTROLS_AUDIO, PrefValueType.FLOAT))
        add(ExactPrefKeySpec("spoken_readout_headset_only", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("spoken_readout_local_chat", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("spoken_readout_private_im", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("spoken_readout_group_chat", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("spoken_readout_radar_alerts", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("spoken_readout_script_dialogs", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_VOICE_HANDHELD_SPEAKER_DEFAULT, SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("custom_music_url", SettingsCategory.CONTROLS_AUDIO, PrefValueType.STRING))
        add(ExactPrefKeySpec("voice_echo_cancellation", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("voice_automatic_gain_control", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("voice_noise_suppression_level", SettingsCategory.CONTROLS_AUDIO, PrefValueType.INT))
        add(ExactPrefKeySpec("media_auto_play_enable", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("media_tentative_auto_play", SettingsCategory.CONTROLS_AUDIO, PrefValueType.BOOLEAN))

        // ---- Grids & Navigation ----
        add(ExactPrefKeySpec("grid", SettingsCategory.GRIDS_NAVIGATION, PrefValueType.STRING))
        add(ExactPrefKeySpec("name", SettingsCategory.GRIDS_NAVIGATION, PrefValueType.STRING))
        add(ExactPrefKeySpec("remember", SettingsCategory.GRIDS_NAVIGATION, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("save_password", SettingsCategory.GRIDS_NAVIGATION, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("start", SettingsCategory.GRIDS_NAVIGATION, PrefValueType.STRING))
        add(ExactPrefKeySpec("custom_grids", SettingsCategory.GRIDS_NAVIGATION, PrefValueType.STRING))
        add(ExactPrefKeySpec("saved_account_profiles", SettingsCategory.GRIDS_NAVIGATION, PrefValueType.STRING))
        add(ExactPrefKeySpec("auto_reconnect", SettingsCategory.GRIDS_NAVIGATION, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_KEEP_WIFI_ON, SettingsCategory.GRIDS_NAVIGATION, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_ANDROID_HANDOFF_ENABLED, SettingsCategory.GRIDS_NAVIGATION, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_LOCAL_HANDOFF_RELEASE_ENABLED, SettingsCategory.GRIDS_NAVIGATION, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_CELLULAR_DATA_SAVER_MODE, SettingsCategory.GRIDS_NAVIGATION, PrefValueType.STRING))
        add(ExactPrefKeySpec(Prefs.KEY_CELLULAR_DATA_SAVER_PRESET, SettingsCategory.GRIDS_NAVIGATION, PrefValueType.STRING))
        add(ExactPrefKeySpec(Prefs.KEY_CELLULAR_DATA_BUDGET_MB, SettingsCategory.GRIDS_NAVIGATION, PrefValueType.INT))
        add(ExactPrefKeySpec("local_grid_enabled", SettingsCategory.GRIDS_NAVIGATION, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("local_grid_shareable", SettingsCategory.GRIDS_NAVIGATION, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_ACCOUNT_MATURITY_RATING, SettingsCategory.GRIDS_NAVIGATION, PrefValueType.STRING))
        add(ExactPrefKeySpec(Prefs.KEY_WORLD_MAP_SHOW_PEOPLE, SettingsCategory.GRIDS_NAVIGATION, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_WORLD_MAP_SHOW_INFOHUBS, SettingsCategory.GRIDS_NAVIGATION, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_WORLD_MAP_SHOW_LAND_FOR_SALE, SettingsCategory.GRIDS_NAVIGATION, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_WORLD_MAP_SHOW_GENERAL_EVENTS, SettingsCategory.GRIDS_NAVIGATION, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_WORLD_MAP_SHOW_MODERATE_EVENTS, SettingsCategory.GRIDS_NAVIGATION, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_WORLD_MAP_SHOW_ADULT_EVENTS, SettingsCategory.GRIDS_NAVIGATION, PrefValueType.BOOLEAN))

        // ---- Social & AO ----
        add(ExactPrefKeySpec("contacts", SettingsCategory.SOCIAL_AO, PrefValueType.STRING))
        add(ExactPrefKeySpec("chat_logs_enabled", SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_SERVER_DM_HISTORY_SYNC_ENABLED, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("chat_translation_target_lang", SettingsCategory.SOCIAL_AO, PrefValueType.STRING))
        add(ExactPrefKeySpec("chat_translation_local_auto", SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("chat_translation_auto_threads", SettingsCategory.SOCIAL_AO, PrefValueType.STRING))
        add(ExactPrefKeySpec("chat_translation_wifi_only", SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_CHAT_AI_DIGEST_ENABLED, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_CHAT_AI_SMART_REPLY_ENABLED, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_CHAT_AI_SMART_REPLY_AUTO_SEND, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_CHAT_AI_DIGEST_UNREAD_THRESHOLD, SettingsCategory.SOCIAL_AO, PrefValueType.INT))
        add(ExactPrefKeySpec(Prefs.KEY_CHAT_AI_WIFI_ONLY, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_NOTIFY_PRIVATE_IM, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_NOTIFY_GROUP_CHAT, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_NOTIFY_LOCAL_CHAT, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_SCRIPT_DEBUG_MIRROR_LOCAL_CHAT, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_SCRIPT_DEBUG_CLEAR_ON_CLOSE, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_NOTIFY_INVENTORY_OFFERS, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_NOTIFY_WORLD_ALERTS, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_NOTIFY_RADAR_ALERTS, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_NOTIFY_MCP_APPROVALS, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_NOTIFY_EVENT_REMINDERS, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_NOTIFY_INCOMING_VOICE_CALLS, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_NOTIFY_MISSED_VOICE_CALLS, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_NOTIFY_APP_UPDATES, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_RADAR_ALERT_CHAT_RANGE, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_RADAR_ALERT_DRAW_DISTANCE, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_RADAR_ALERT_REGION, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_RADAR_ALERT_LOCAL_CHAT, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_RADAR_ALERT_TOAST, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_RADAR_ALERT_SOUND, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_KEYWORD_ALERTS_ENABLED, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_KEYWORD_ALERTS_LIST, SettingsCategory.SOCIAL_AO, PrefValueType.STRING))
        add(ExactPrefKeySpec(Prefs.KEY_KEYWORD_ALERTS_INCLUDE_AVATAR_NAME, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_KEYWORD_ALERTS_WHOLE_WORDS, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_KEYWORD_ALERTS_WATCH_LOCAL, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_KEYWORD_ALERTS_WATCH_PRIVATE_IM, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_KEYWORD_ALERTS_WATCH_GROUP, SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec(Prefs.KEY_KEYWORD_ALERTS_HIGHLIGHT_STYLE, SettingsCategory.SOCIAL_AO, PrefValueType.STRING))
        add(ExactPrefKeySpec("presence_away_message", SettingsCategory.SOCIAL_AO, PrefValueType.STRING))
        add(ExactPrefKeySpec("presence_busy_message", SettingsCategory.SOCIAL_AO, PrefValueType.STRING))
        add(ExactPrefKeySpec("presence_busy_auto_decline_tp", SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("presence_auto_accept_friend_tp", SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("presence_busy_exempt_friends_tp_decline", SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("presence_busy_auto_decline_inventory", SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("presence_auto_away_timeout_seconds", SettingsCategory.SOCIAL_AO, PrefValueType.INT))
        add(ExactPrefKeySpec("presence_auto_away_on_background", SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("presence_auto_response_enabled", SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("presence_auto_response_message", SettingsCategory.SOCIAL_AO, PrefValueType.STRING))
        add(ExactPrefKeySpec("presence_auto_response_non_friends_enabled", SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("presence_auto_response_non_friends_message", SettingsCategory.SOCIAL_AO, PrefValueType.STRING))
        add(ExactPrefKeySpec("presence_auto_response_muted_enabled", SettingsCategory.SOCIAL_AO, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("presence_auto_response_muted_message", SettingsCategory.SOCIAL_AO, PrefValueType.STRING))
        add(ExactPrefKeySpec(Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES, SettingsCategory.SOCIAL_AO, PrefValueType.STRING))
        add(ExactPrefKeySpec(Prefs.KEY_AUTOMATION_RULES, SettingsCategory.SOCIAL_AO, PrefValueType.STRING))

        // ---- Advanced & Storage ----
        add(ExactPrefKeySpec("cache_total_limit_mb", SettingsCategory.ADVANCED_STORAGE, PrefValueType.INT))
        add(ExactPrefKeySpec("cache_location_external", SettingsCategory.ADVANCED_STORAGE, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("cache_auto_purge_enabled", SettingsCategory.ADVANCED_STORAGE, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("cache_min_free_disk_mb", SettingsCategory.ADVANCED_STORAGE, PrefValueType.INT))
        for (bucket in CacheBucket.entries) {
            add(ExactPrefKeySpec("cache_bucket_${bucket.dirName}", SettingsCategory.ADVANCED_STORAGE, PrefValueType.BOOLEAN))
        }
        add(ExactPrefKeySpec("developer_mode_enabled", SettingsCategory.ADVANCED_STORAGE, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("performance_monitor_enabled", SettingsCategory.ADVANCED_STORAGE, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("bug_auto_capture", SettingsCategory.ADVANCED_STORAGE, PrefValueType.BOOLEAN))
        add(ExactPrefKeySpec("bug_auto_save_downloads", SettingsCategory.ADVANCED_STORAGE, PrefValueType.BOOLEAN))
    }

    /** Allowlisted dynamic prefixes for per-grid, per-account, or per-avatar preference keys. */
    val PREFIX_KEYS: List<PrefixPrefKeySpec> = listOf(
        PrefixPrefKeySpec("avatar_overrides_v2_", SettingsCategory.GRAPHICS_PHOTOTOOLS, PrefValueType.STRING),
        PrefixPrefKeySpec(Prefs.KEY_MULTI_HUD_STATE_PREFIX, SettingsCategory.CONTROLS_AUDIO, PrefValueType.STRING),
        PrefixPrefKeySpec("recent_teleports_", SettingsCategory.GRIDS_NAVIGATION, PrefValueType.STRING),
        PrefixPrefKeySpec(Prefs.KEY_FAVORITES_ORDER_V1_PREFIX, SettingsCategory.GRIDS_NAVIGATION, PrefValueType.STRING),
        PrefixPrefKeySpec(Prefs.KEY_ACCOUNT_MATURITY_RATING_V2_PREFIX, SettingsCategory.GRIDS_NAVIGATION, PrefValueType.STRING),
        PrefixPrefKeySpec(Prefs.KEY_CONTACTS_V2_PREFIX, SettingsCategory.SOCIAL_AO, PrefValueType.STRING),
        PrefixPrefKeySpec(Prefs.KEY_CHAT_TRANSLATION_AUTO_THREADS_V2_PREFIX, SettingsCategory.SOCIAL_AO, PrefValueType.STRING),
        PrefixPrefKeySpec(Prefs.KEY_CHAT_AI_OPTOUT_THREADS_V1_PREFIX, SettingsCategory.SOCIAL_AO, PrefValueType.STRING),
        PrefixPrefKeySpec(Prefs.KEY_GROUP_CHAT_MUTE_RULES_PREFIX, SettingsCategory.SOCIAL_AO, PrefValueType.STRING),
        PrefixPrefKeySpec(Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES_V2_PREFIX, SettingsCategory.SOCIAL_AO, PrefValueType.STRING),
        PrefixPrefKeySpec(Prefs.KEY_AUTOMATION_RULES_V2_PREFIX, SettingsCategory.SOCIAL_AO, PrefValueType.STRING),
        PrefixPrefKeySpec("ao_profile_", SettingsCategory.SOCIAL_AO, PrefValueType.STRING),
        PrefixPrefKeySpec("asset_blacklist_v1_", SettingsCategory.SOCIAL_AO, PrefValueType.STRING),
        PrefixPrefKeySpec(Prefs.KEY_OUTFIT_PINNED_PREFIX, SettingsCategory.SOCIAL_AO, PrefValueType.STRING),
        PrefixPrefKeySpec(Prefs.KEY_CONTACT_SETS_V1_PREFIX, SettingsCategory.SOCIAL_AO, PrefValueType.STRING),
        PrefixPrefKeySpec(Prefs.KEY_RECENT_PEOPLE_V1_PREFIX, SettingsCategory.SOCIAL_AO, PrefValueType.STRING),
        PrefixPrefKeySpec("avatar_hover_z_", SettingsCategory.SOCIAL_AO, PrefValueType.FLOAT),
        PrefixPrefKeySpec(Prefs.KEY_NOTIFY_TONE_PREFIX, SettingsCategory.SOCIAL_AO, PrefValueType.STRING),
    )

    private val exactByKey: Map<String, ExactPrefKeySpec> = EXACT_KEYS.associateBy { it.key }

    /** Returns true if [key] is explicitly forbidden from export, import, or reset. */
    fun isExcludedKey(key: String): Boolean {
        if (key.isBlank()) return true
        if (key in EXCLUDED_EXACT_KEYS) return true
        return EXCLUDED_PREFIXES.any { prefix -> key.startsWith(prefix) }
    }

    /**
     * Resolves [key] against the explicit allowlist. Returns `null` if [key] is excluded or
     * unknown, enforcing fail-closed secret and device isolation.
     */
    fun resolve(key: String): ResolvedPrefKey? {
        if (isExcludedKey(key)) return null
        exactByKey[key]?.let { spec ->
            return ResolvedPrefKey(key = key, category = spec.category, valueType = spec.valueType)
        }
        for (spec in PREFIX_KEYS) {
            if (key.startsWith(spec.prefix) && key.length > spec.prefix.length) {
                return ResolvedPrefKey(key = key, category = spec.category, valueType = spec.valueType)
            }
        }
        return null
    }

    /** All fixed keys belonging to [category]. */
    fun exactKeysFor(category: SettingsCategory): Set<String> = EXACT_KEYS.filter { it.category == category }.mapTo(LinkedHashSet()) { it.key }
}
