package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.core.diagnostics.BugReportStatus
import app.linkpoint.core.diagnostics.MeshAnomalyType
import app.linkpoint.core.diagnostics.MeshAssetSourceKind
import app.linkpoint.core.env.WeatherPreset
import app.linkpoint.core.mcp.McpAccessScope
import app.linkpoint.core.mcp.McpAuditDecision
import app.linkpoint.core.mcp.McpPermissionProfile
import app.linkpoint.core.mcp.McpToolCategory
import app.linkpoint.core.mcp.McpToolPermission
import app.linkpoint.core.model.AbuseReportCategory
import app.linkpoint.core.model.GridSearchLandType
import app.linkpoint.core.model.GridSearchPlaceCategory
import app.linkpoint.core.model.GridSearchSortOrder
import app.linkpoint.core.model.GridSearchTab
import app.linkpoint.core.model.MaturityRating
import app.linkpoint.core.model.MeanCollisionType
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.model.PrimPreset
import app.linkpoint.core.model.TerraformAction
import app.linkpoint.core.model.WearableCategory
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRailEasing
import app.linkpoint.core.scene.CameraSnapPreset
import app.linkpoint.core.scene.PhotoLookFilter
import app.linkpoint.core.scene.PoseBoneGroup
import app.linkpoint.core.scene.PoseJointSpec
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.core.scene.StudioLightPlacement
import app.linkpoint.core.scene.ToneMapperCurve
import app.linkpoint.core.tools.AoSitOverrideMode
import app.linkpoint.core.tools.AoSlot
import app.linkpoint.core.tools.LinkService
import app.linkpoint.viewer.R

/**
 * Exhaustive `:app` string-resource mappers for pure-JVM `:core` enums.
 *
 * `:core` remains Android-free; every mapper uses an exhaustive `when (this)` without `else`
 * so adding a new enum entry fails compilation until localized.
 */

@StringRes
fun AbuseReportCategory.labelRes(): Int = when (this) {
    AbuseReportCategory.AGE_PLAY -> R.string.enum_abuse_report_category_age_play
    AbuseReportCategory.AGE_ADULT_ON_TEEN -> R.string.enum_abuse_report_category_age_adult_on_teen
    AbuseReportCategory.ASSAULT_COMBAT_SANDBOX -> R.string.enum_abuse_report_category_assault_combat_sandbox
    AbuseReportCategory.ASSAULT_SAFE_AREA -> R.string.enum_abuse_report_category_assault_safe_area
    AbuseReportCategory.ASSAULT_SHOOTING_PUSHING -> R.string.enum_abuse_report_category_assault_shooting_pushing
    AbuseReportCategory.DISCLOSURE_REAL_WORLD_INFO -> R.string.enum_abuse_report_category_disclosure_real_world_info
    AbuseReportCategory.DISCLOSURE_MONITORING_CONVERSATIONS -> R.string.enum_abuse_report_category_disclosure_monitoring_conversations
    AbuseReportCategory.DISCLOSURE_POSTED_LOGS -> R.string.enum_abuse_report_category_disclosure_posted_logs
    AbuseReportCategory.DISTURBING_PEACE_REGION_RESOURCES -> R.string.enum_abuse_report_category_disturbing_peace_region_resources
    AbuseReportCategory.DISTURBING_PEACE_EXCESSIVE_SCRIPTS -> R.string.enum_abuse_report_category_disturbing_peace_excessive_scripts
    AbuseReportCategory.DISTURBING_PEACE_OBJECT_LITTERING -> R.string.enum_abuse_report_category_disturbing_peace_object_littering
    AbuseReportCategory.DISTURBING_PEACE_REPETITIVE_SPAM -> R.string.enum_abuse_report_category_disturbing_peace_repetitive_spam
    AbuseReportCategory.DISTURBING_PEACE_ADVERT_SPAM -> R.string.enum_abuse_report_category_disturbing_peace_advert_spam
    AbuseReportCategory.FRAUD_LINDEN_DOLLAR -> R.string.enum_abuse_report_category_fraud_linden_dollar
    AbuseReportCategory.FRAUD_LAND -> R.string.enum_abuse_report_category_fraud_land
    AbuseReportCategory.FRAUD_PYRAMID_SCHEME -> R.string.enum_abuse_report_category_fraud_pyramid_scheme
    AbuseReportCategory.FRAUD_US_DOLLAR -> R.string.enum_abuse_report_category_fraud_us_dollar
    AbuseReportCategory.HARASSMENT_AD_FARMS -> R.string.enum_abuse_report_category_harassment_ad_farms
    AbuseReportCategory.HARASSMENT_DEFAMATION -> R.string.enum_abuse_report_category_harassment_defamation
    AbuseReportCategory.HARASSMENT_IMPEDING_MOVEMENT -> R.string.enum_abuse_report_category_harassment_impeding_movement
    AbuseReportCategory.HARASSMENT_SEXUAL -> R.string.enum_abuse_report_category_harassment_sexual
    AbuseReportCategory.HARASSMENT_SOLICITATIONS -> R.string.enum_abuse_report_category_harassment_solicitations
    AbuseReportCategory.HARASSMENT_VERBAL_ABUSE -> R.string.enum_abuse_report_category_harassment_verbal_abuse
    AbuseReportCategory.INDECENCY_OFFENSIVE_CONTENT -> R.string.enum_abuse_report_category_indecency_offensive_content
    AbuseReportCategory.INDECENCY_AVATAR_NAME -> R.string.enum_abuse_report_category_indecency_avatar_name
    AbuseReportCategory.INDECENCY_MATURE_IN_PG -> R.string.enum_abuse_report_category_indecency_mature_in_pg
    AbuseReportCategory.INDECENCY_INAPPROPRIATE_IN_MATURE -> R.string.enum_abuse_report_category_indecency_inappropriate_in_mature
    AbuseReportCategory.IP_CONTENT_REMOVAL -> R.string.enum_abuse_report_category_ip_content_removal
    AbuseReportCategory.IP_COPYBOT -> R.string.enum_abuse_report_category_ip_copybot
    AbuseReportCategory.INTOLERANCE -> R.string.enum_abuse_report_category_intolerance
    AbuseReportCategory.LAND_ENCROACHMENT_OBJECTS -> R.string.enum_abuse_report_category_land_encroachment_objects
    AbuseReportCategory.LAND_ENCROACHMENT_PARTICLES -> R.string.enum_abuse_report_category_land_encroachment_particles
    AbuseReportCategory.LAND_ENCROACHMENT_TREES -> R.string.enum_abuse_report_category_land_encroachment_trees
    AbuseReportCategory.WAGERING_GAMBLING -> R.string.enum_abuse_report_category_wagering_gambling
    AbuseReportCategory.OTHER -> R.string.enum_abuse_report_category_other
}

@StringRes
fun AoSlot.labelRes(): Int = when (this) {
    AoSlot.STAND -> R.string.enum_ao_slot_stand
    AoSlot.WALK -> R.string.enum_ao_slot_walk
    AoSlot.RUN -> R.string.enum_ao_slot_run
    AoSlot.FLY -> R.string.enum_ao_slot_fly
    AoSlot.FLY_SLOW -> R.string.enum_ao_slot_fly_slow
    AoSlot.HOVER -> R.string.enum_ao_slot_hover
    AoSlot.FLY_UP -> R.string.enum_ao_slot_fly_up
    AoSlot.FLY_DOWN -> R.string.enum_ao_slot_fly_down
    AoSlot.SIT -> R.string.enum_ao_slot_sit
    AoSlot.GROUND_SIT -> R.string.enum_ao_slot_ground_sit
    AoSlot.PRE_JUMP -> R.string.enum_ao_slot_pre_jump
    AoSlot.JUMP -> R.string.enum_ao_slot_jump
    AoSlot.FALL -> R.string.enum_ao_slot_fall
    AoSlot.LAND -> R.string.enum_ao_slot_land
    AoSlot.SOFT_LAND -> R.string.enum_ao_slot_soft_land
    AoSlot.CROUCH -> R.string.enum_ao_slot_crouch
    AoSlot.CROUCH_WALK -> R.string.enum_ao_slot_crouch_walk
    AoSlot.TURN_LEFT -> R.string.enum_ao_slot_turn_left
    AoSlot.TURN_RIGHT -> R.string.enum_ao_slot_turn_right
    AoSlot.SWIM_IDLE -> R.string.enum_ao_slot_swim_idle
    AoSlot.SWIM_FORWARD -> R.string.enum_ao_slot_swim_forward
    AoSlot.SWIM_UP -> R.string.enum_ao_slot_swim_up
    AoSlot.SWIM_DOWN -> R.string.enum_ao_slot_swim_down
    AoSlot.TYPING -> R.string.enum_ao_slot_typing
}

@StringRes
fun AoSlot.shortLabelRes(): Int = when (this) {
    AoSlot.STAND -> R.string.enum_ao_slot_stand_short_label
    AoSlot.WALK -> R.string.enum_ao_slot_walk_short_label
    AoSlot.RUN -> R.string.enum_ao_slot_run_short_label
    AoSlot.FLY -> R.string.enum_ao_slot_fly_short_label
    AoSlot.FLY_SLOW -> R.string.enum_ao_slot_fly_slow_short_label
    AoSlot.HOVER -> R.string.enum_ao_slot_hover_short_label
    AoSlot.FLY_UP -> R.string.enum_ao_slot_fly_up_short_label
    AoSlot.FLY_DOWN -> R.string.enum_ao_slot_fly_down_short_label
    AoSlot.SIT -> R.string.enum_ao_slot_sit_short_label
    AoSlot.GROUND_SIT -> R.string.enum_ao_slot_ground_sit_short_label
    AoSlot.PRE_JUMP -> R.string.enum_ao_slot_pre_jump_short_label
    AoSlot.JUMP -> R.string.enum_ao_slot_jump_short_label
    AoSlot.FALL -> R.string.enum_ao_slot_fall_short_label
    AoSlot.LAND -> R.string.enum_ao_slot_land_short_label
    AoSlot.SOFT_LAND -> R.string.enum_ao_slot_soft_land_short_label
    AoSlot.CROUCH -> R.string.enum_ao_slot_crouch_short_label
    AoSlot.CROUCH_WALK -> R.string.enum_ao_slot_crouch_walk_short_label
    AoSlot.TURN_LEFT -> R.string.enum_ao_slot_turn_left_short_label
    AoSlot.TURN_RIGHT -> R.string.enum_ao_slot_turn_right_short_label
    AoSlot.SWIM_IDLE -> R.string.enum_ao_slot_swim_idle_short_label
    AoSlot.SWIM_FORWARD -> R.string.enum_ao_slot_swim_forward_short_label
    AoSlot.SWIM_UP -> R.string.enum_ao_slot_swim_up_short_label
    AoSlot.SWIM_DOWN -> R.string.enum_ao_slot_swim_down_short_label
    AoSlot.TYPING -> R.string.enum_ao_slot_typing_short_label
}

@StringRes
fun AoSitOverrideMode.labelRes(): Int = when (this) {
    AoSitOverrideMode.OFF -> R.string.world_ao_sit_mode_off
    AoSitOverrideMode.SMART -> R.string.world_ao_sit_mode_smart
    AoSitOverrideMode.ALWAYS -> R.string.world_ao_sit_mode_always
}

@StringRes
fun AoSitOverrideMode.summaryRes(): Int = when (this) {
    AoSitOverrideMode.OFF -> R.string.world_ao_sit_mode_off_summary
    AoSitOverrideMode.SMART -> R.string.world_ao_sit_mode_smart_summary
    AoSitOverrideMode.ALWAYS -> R.string.world_ao_sit_mode_always_summary
}

@StringRes
fun AssetBlacklistType.labelRes(): Int = when (this) {
    AssetBlacklistType.OBJECT -> R.string.enum_asset_blacklist_type_object
    AssetBlacklistType.AVATAR -> R.string.enum_asset_blacklist_type_avatar
    AssetBlacklistType.TEXTURE -> R.string.enum_asset_blacklist_type_texture
    AssetBlacklistType.SOUND -> R.string.enum_asset_blacklist_type_sound
}

@StringRes
fun BugReportSeverity.labelRes(): Int = when (this) {
    BugReportSeverity.FATAL_CRASH -> R.string.enum_bug_report_severity_fatal_crash
    BugReportSeverity.NATIVE_OR_ANR -> R.string.enum_bug_report_severity_native_or_anr
    BugReportSeverity.RENDERER_ERROR -> R.string.enum_bug_report_severity_renderer_error
    BugReportSeverity.NETWORK_ERROR -> R.string.enum_bug_report_severity_network_error
    BugReportSeverity.NON_FATAL_ERROR -> R.string.enum_bug_report_severity_non_fatal_error
    BugReportSeverity.USER_FEEDBACK -> R.string.enum_bug_report_severity_user_feedback
}

@StringRes
fun BugReportStatus.labelRes(): Int = when (this) {
    BugReportStatus.PENDING -> R.string.enum_bug_report_status_pending
    BugReportStatus.SENT -> R.string.enum_bug_report_status_sent
    BugReportStatus.FAILED -> R.string.enum_bug_report_status_failed
    BugReportStatus.DISMISSED -> R.string.enum_bug_report_status_dismissed
}

@StringRes
fun CacheBucket.labelRes(): Int = when (this) {
    CacheBucket.SOUNDS -> R.string.enum_cache_bucket_sounds
    CacheBucket.STREAMING -> R.string.enum_cache_bucket_streaming
    CacheBucket.TEXTURES -> R.string.enum_cache_bucket_textures
    CacheBucket.MESHES_ASSETS -> R.string.enum_cache_bucket_meshes_assets
    CacheBucket.GLTF_ASSETS -> R.string.enum_cache_bucket_gltf_assets
    CacheBucket.DOWNLOADS -> R.string.enum_cache_bucket_downloads
}

@StringRes
fun CacheBucket.descriptionRes(): Int = when (this) {
    CacheBucket.SOUNDS -> R.string.enum_cache_bucket_sounds_description
    CacheBucket.STREAMING -> R.string.enum_cache_bucket_streaming_description
    CacheBucket.TEXTURES -> R.string.enum_cache_bucket_textures_description
    CacheBucket.MESHES_ASSETS -> R.string.enum_cache_bucket_meshes_assets_description
    CacheBucket.GLTF_ASSETS -> R.string.enum_cache_bucket_gltf_assets_description
    CacheBucket.DOWNLOADS -> R.string.enum_cache_bucket_downloads_description
}

@StringRes
fun CameraMode.labelRes(): Int = when (this) {
    CameraMode.ORBIT -> R.string.enum_camera_mode_orbit
    CameraMode.MOUSELOOK -> R.string.enum_camera_mode_mouselook
    CameraMode.FOCUS -> R.string.enum_camera_mode_focus
    CameraMode.FREE_PAN -> R.string.enum_camera_mode_free_pan
}

@StringRes
fun CameraSnapPreset.labelRes(): Int = when (this) {
    CameraSnapPreset.BEHIND -> R.string.enum_camera_snap_preset_behind
    CameraSnapPreset.SHOULDER -> R.string.enum_camera_snap_preset_shoulder
    CameraSnapPreset.FRONT -> R.string.enum_camera_snap_preset_front
    CameraSnapPreset.LEFT -> R.string.enum_camera_snap_preset_left
    CameraSnapPreset.RIGHT -> R.string.enum_camera_snap_preset_right
    CameraSnapPreset.OVERHEAD -> R.string.enum_camera_snap_preset_overhead
}

@StringRes
fun GridSearchLandType.labelRes(): Int = when (this) {
    GridSearchLandType.ALL -> R.string.enum_grid_search_land_type_all
    GridSearchLandType.AUCTION -> R.string.enum_grid_search_land_type_auction
    GridSearchLandType.MAINLAND -> R.string.enum_grid_search_land_type_mainland
    GridSearchLandType.ESTATE -> R.string.enum_grid_search_land_type_estate
}

@StringRes
fun GridSearchPlaceCategory.labelRes(): Int = when (this) {
    GridSearchPlaceCategory.ANY -> R.string.enum_grid_search_place_category_any
    GridSearchPlaceCategory.LINDEN -> R.string.enum_grid_search_place_category_linden
    GridSearchPlaceCategory.ADULT -> R.string.enum_grid_search_place_category_adult
    GridSearchPlaceCategory.ARTS -> R.string.enum_grid_search_place_category_arts
    GridSearchPlaceCategory.BUSINESS -> R.string.enum_grid_search_place_category_business
    GridSearchPlaceCategory.EDUCATIONAL -> R.string.enum_grid_search_place_category_educational
    GridSearchPlaceCategory.GAMING -> R.string.enum_grid_search_place_category_gaming
    GridSearchPlaceCategory.HANGOUT -> R.string.enum_grid_search_place_category_hangout
    GridSearchPlaceCategory.NEWCOMER -> R.string.enum_grid_search_place_category_newcomer
    GridSearchPlaceCategory.PARK -> R.string.enum_grid_search_place_category_park
    GridSearchPlaceCategory.RESIDENTIAL -> R.string.enum_grid_search_place_category_residential
    GridSearchPlaceCategory.SHOPPING -> R.string.enum_grid_search_place_category_shopping
    GridSearchPlaceCategory.STAGE -> R.string.enum_grid_search_place_category_stage
    GridSearchPlaceCategory.OTHER -> R.string.enum_grid_search_place_category_other
    GridSearchPlaceCategory.RENTAL -> R.string.enum_grid_search_place_category_rental
}

@StringRes
fun GridSearchSortOrder.labelRes(): Int = when (this) {
    GridSearchSortOrder.DEFAULT -> R.string.enum_grid_search_sort_order_default
    GridSearchSortOrder.PRICE_ASC -> R.string.enum_grid_search_sort_order_price_asc
    GridSearchSortOrder.PRICE_DESC -> R.string.enum_grid_search_sort_order_price_desc
    GridSearchSortOrder.PER_METER_ASC -> R.string.enum_grid_search_sort_order_per_meter_asc
    GridSearchSortOrder.AREA_DESC -> R.string.enum_grid_search_sort_order_area_desc
    GridSearchSortOrder.NAME_ASC -> R.string.enum_grid_search_sort_order_name_asc
    GridSearchSortOrder.DWELL_DESC -> R.string.enum_grid_search_sort_order_dwell_desc
}

@StringRes
fun GridSearchTab.labelRes(): Int = when (this) {
    GridSearchTab.PLACES -> R.string.enum_grid_search_tab_places
    GridSearchTab.LAND_SALES -> R.string.enum_grid_search_tab_land_sales
    GridSearchTab.EVENTS -> R.string.enum_grid_search_tab_events
    GridSearchTab.GROUPS -> R.string.enum_grid_search_tab_groups
    GridSearchTab.PEOPLE -> R.string.enum_grid_search_tab_people
    GridSearchTab.CLASSIFIEDS -> R.string.enum_grid_search_tab_classifieds
}

@StringRes
fun MaturityRating.labelRes(): Int = when (this) {
    MaturityRating.GENERAL -> R.string.enum_maturity_rating_general
    MaturityRating.MODERATE -> R.string.enum_maturity_rating_moderate
    MaturityRating.ADULT -> R.string.enum_maturity_rating_adult
}

@StringRes
fun McpAccessScope.labelRes(): Int = when (this) {
    McpAccessScope.LOOPBACK -> R.string.enum_mcp_access_scope_loopback
    McpAccessScope.LAN -> R.string.enum_mcp_access_scope_lan
    McpAccessScope.REMOTE_PUBLIC -> R.string.enum_mcp_access_scope_remote_public
    McpAccessScope.INTERNET_RELAY -> R.string.enum_mcp_access_scope_internet_relay
}

@StringRes
fun McpAccessScope.summaryRes(): Int = when (this) {
    McpAccessScope.LOOPBACK -> R.string.enum_mcp_access_scope_loopback_summary
    McpAccessScope.LAN -> R.string.enum_mcp_access_scope_lan_summary
    McpAccessScope.REMOTE_PUBLIC -> R.string.enum_mcp_access_scope_remote_public_summary
    McpAccessScope.INTERNET_RELAY -> R.string.enum_mcp_access_scope_internet_relay_summary
}

@StringRes
fun McpAuditDecision.labelRes(): Int = when (this) {
    McpAuditDecision.ALLOWED -> R.string.enum_mcp_audit_decision_allowed
    McpAuditDecision.APPROVED_ONCE -> R.string.enum_mcp_audit_decision_approved_once
    McpAuditDecision.APPROVED_SESSION -> R.string.enum_mcp_audit_decision_approved_session
    McpAuditDecision.DENIED_BY_POLICY -> R.string.enum_mcp_audit_decision_denied_by_policy
    McpAuditDecision.DENIED_BY_USER -> R.string.enum_mcp_audit_decision_denied_by_user
    McpAuditDecision.TIMED_OUT -> R.string.enum_mcp_audit_decision_timed_out
    McpAuditDecision.KILLED -> R.string.enum_mcp_audit_decision_killed
    McpAuditDecision.ERROR -> R.string.enum_mcp_audit_decision_error
}

@StringRes
fun McpPermissionProfile.labelRes(): Int = when (this) {
    McpPermissionProfile.SAFE_DEFAULT -> R.string.enum_mcp_permission_profile_safe_default
    McpPermissionProfile.INTERACTIVE_ASK -> R.string.enum_mcp_permission_profile_interactive_ask
    McpPermissionProfile.FULL_APP_TEST -> R.string.enum_mcp_permission_profile_full_app_test
}

@StringRes
fun McpPermissionProfile.descriptionRes(): Int = when (this) {
    McpPermissionProfile.SAFE_DEFAULT -> R.string.enum_mcp_permission_profile_safe_default_description
    McpPermissionProfile.INTERACTIVE_ASK -> R.string.enum_mcp_permission_profile_interactive_ask_description
    McpPermissionProfile.FULL_APP_TEST -> R.string.enum_mcp_permission_profile_full_app_test_description
}

@StringRes
fun McpToolCategory.labelRes(): Int = when (this) {
    McpToolCategory.READ_ONLY -> R.string.enum_mcp_tool_category_read_only
    McpToolCategory.APP_CONTROL -> R.string.enum_mcp_tool_category_app_control
    McpToolCategory.TESTING -> R.string.enum_mcp_tool_category_testing
    McpToolCategory.NAVIGATION -> R.string.enum_mcp_tool_category_navigation
    McpToolCategory.SOCIAL -> R.string.enum_mcp_tool_category_social
    McpToolCategory.CREATIVE -> R.string.enum_mcp_tool_category_creative
    McpToolCategory.WORLD_BUILD -> R.string.enum_mcp_tool_category_world_build
}

@StringRes
fun McpToolPermission.labelRes(): Int = when (this) {
    McpToolPermission.OFF -> R.string.enum_mcp_tool_permission_off
    McpToolPermission.ASK -> R.string.enum_mcp_tool_permission_ask
    McpToolPermission.ALLOW -> R.string.enum_mcp_tool_permission_allow
}

@StringRes
fun MeanCollisionType.descriptionRes(): Int = when (this) {
    MeanCollisionType.NONE -> R.string.enum_mean_collision_type_none_description
    MeanCollisionType.BUMP -> R.string.enum_mean_collision_type_bump_description
    MeanCollisionType.PUSH_OBJECT -> R.string.enum_mean_collision_type_push_object_description
    MeanCollisionType.SELECTED_OBJECT -> R.string.enum_mean_collision_type_selected_object_description
    MeanCollisionType.SCRIPTED_OBJECT -> R.string.enum_mean_collision_type_scripted_object_description
    MeanCollisionType.PHYSICAL_OBJECT -> R.string.enum_mean_collision_type_physical_object_description
    MeanCollisionType.UNKNOWN -> R.string.enum_mean_collision_type_unknown_description
}

@StringRes
fun MeshAnomalyType.labelRes(): Int = when (this) {
    MeshAnomalyType.REVERSED_NORMALS -> R.string.enum_mesh_anomaly_type_reversed_normals
    MeshAnomalyType.DEGENERATE_NORMALS -> R.string.enum_mesh_anomaly_type_degenerate_normals
    MeshAnomalyType.INVERTED_UV_COORDS -> R.string.enum_mesh_anomaly_type_inverted_uv_coords
    MeshAnomalyType.OUT_OF_RANGE_UVS -> R.string.enum_mesh_anomaly_type_out_of_range_uvs
    MeshAnomalyType.NEGATIVE_OBJECT_SCALE -> R.string.enum_mesh_anomaly_type_negative_object_scale
    MeshAnomalyType.NEGATIVE_BIND_SHAPE_DETERMINANT -> R.string.enum_mesh_anomaly_type_negative_bind_shape_determinant
    MeshAnomalyType.NEGATIVE_INVERSE_BIND_DETERMINANT -> R.string.enum_mesh_anomaly_type_negative_inverse_bind_determinant
    MeshAnomalyType.NEGATIVE_TEXTURE_ENTRY_REPEATS -> R.string.enum_mesh_anomaly_type_negative_texture_entry_repeats
}

@StringRes
fun MeshAssetSourceKind.labelRes(): Int = when (this) {
    MeshAssetSourceKind.LLMESH -> R.string.enum_mesh_asset_source_kind_llmesh
    MeshAssetSourceKind.SCULPT -> R.string.enum_mesh_asset_source_kind_sculpt
    MeshAssetSourceKind.PRIM_VOLUME -> R.string.enum_mesh_asset_source_kind_prim_volume
    MeshAssetSourceKind.AVATAR_BODY -> R.string.enum_mesh_asset_source_kind_avatar_body
}

@StringRes
fun MuteType.labelRes(): Int = when (this) {
    MuteType.BY_NAME -> R.string.enum_mute_type_by_name
    MuteType.AGENT -> R.string.enum_mute_type_agent
    MuteType.OBJECT -> R.string.enum_mute_type_object
    MuteType.GROUP -> R.string.enum_mute_type_group
    MuteType.EXTERNAL -> R.string.enum_mute_type_external
}

@StringRes
fun PhotoLookFilter.labelRes(): Int = when (this) {
    PhotoLookFilter.NEUTRAL -> R.string.enum_photo_look_filter_neutral
    PhotoLookFilter.GOLDEN_FILM -> R.string.enum_photo_look_filter_golden_film
    PhotoLookFilter.NOIR -> R.string.enum_photo_look_filter_noir
    PhotoLookFilter.CYBER_NEON -> R.string.enum_photo_look_filter_cyber_neon
    PhotoLookFilter.PASTEL_DREAM -> R.string.enum_photo_look_filter_pastel_dream
    PhotoLookFilter.ARCTIC_FROST -> R.string.enum_photo_look_filter_arctic_frost
}

@StringRes
fun PoseBoneGroup.labelRes(): Int = when (this) {
    PoseBoneGroup.HEAD_SPINE -> R.string.enum_pose_bone_group_head_spine
    PoseBoneGroup.FACE -> R.string.enum_pose_bone_group_face
    PoseBoneGroup.LEFT_ARM -> R.string.enum_pose_bone_group_left_arm
    PoseBoneGroup.RIGHT_ARM -> R.string.enum_pose_bone_group_right_arm
    PoseBoneGroup.LEGS -> R.string.enum_pose_bone_group_legs
    PoseBoneGroup.HANDS -> R.string.enum_pose_bone_group_hands
}

@StringRes
fun CameraRailEasing.labelRes(): Int = when (this) {
    CameraRailEasing.LINEAR -> R.string.enum_camera_rail_easing_linear
    CameraRailEasing.EASE_IN_OUT -> R.string.enum_camera_rail_easing_ease_in_out
    CameraRailEasing.EASE_IN -> R.string.enum_camera_rail_easing_ease_in
    CameraRailEasing.EASE_OUT -> R.string.enum_camera_rail_easing_ease_out
}

@StringRes
fun LinkService.labelRes(): Int = when (this) {
    LinkService.TELEGRAM -> R.string.enum_link_service_telegram
    LinkService.DISCORD -> R.string.enum_link_service_discord
    LinkService.WEB -> R.string.enum_link_service_web
}

@StringRes
fun PoseJointSpec.labelRes(): Int = when (boneName) {
    "mHead" -> R.string.enum_pose_joint_head
    "mNeck" -> R.string.enum_pose_joint_neck
    "mChest" -> R.string.enum_pose_joint_chest
    "mTorso" -> R.string.enum_pose_joint_torso
    "mPelvis" -> R.string.enum_pose_joint_pelvis
    "mFaceJaw" -> R.string.enum_pose_joint_face_jaw
    "mFaceLipCornerLeft" -> R.string.enum_pose_joint_face_lip_corner_left
    "mFaceLipCornerRight" -> R.string.enum_pose_joint_face_lip_corner_right
    "mFaceLipUpperCenter" -> R.string.enum_pose_joint_face_lip_upper_center
    "mFaceLipLowerCenter" -> R.string.enum_pose_joint_face_lip_lower_center
    "mFaceEyeLidUpperLeft" -> R.string.enum_pose_joint_face_eyelid_upper_left
    "mFaceEyeLidUpperRight" -> R.string.enum_pose_joint_face_eyelid_upper_right
    "mFaceEyeLidLowerLeft" -> R.string.enum_pose_joint_face_eyelid_lower_left
    "mFaceEyeLidLowerRight" -> R.string.enum_pose_joint_face_eyelid_lower_right
    "mFaceEyebrowInnerLeft" -> R.string.enum_pose_joint_face_eyebrow_inner_left
    "mFaceEyebrowInnerRight" -> R.string.enum_pose_joint_face_eyebrow_inner_right
    "mFaceEyebrowCenterLeft" -> R.string.enum_pose_joint_face_eyebrow_center_left
    "mFaceEyebrowCenterRight" -> R.string.enum_pose_joint_face_eyebrow_center_right
    "mFaceEyebrowOuterLeft" -> R.string.enum_pose_joint_face_eyebrow_outer_left
    "mFaceEyebrowOuterRight" -> R.string.enum_pose_joint_face_eyebrow_outer_right
    "mFaceCheekUpperLeft" -> R.string.enum_pose_joint_face_cheek_upper_left
    "mFaceCheekUpperRight" -> R.string.enum_pose_joint_face_cheek_upper_right
    "mFaceCheekLowerLeft" -> R.string.enum_pose_joint_face_cheek_lower_left
    "mFaceCheekLowerRight" -> R.string.enum_pose_joint_face_cheek_lower_right
    "mCollarLeft" -> R.string.enum_pose_joint_collar_left
    "mShoulderLeft" -> R.string.enum_pose_joint_shoulder_left
    "mElbowLeft" -> R.string.enum_pose_joint_elbow_left
    "mWristLeft" -> R.string.enum_pose_joint_wrist_left
    "mCollarRight" -> R.string.enum_pose_joint_collar_right
    "mShoulderRight" -> R.string.enum_pose_joint_shoulder_right
    "mElbowRight" -> R.string.enum_pose_joint_elbow_right
    "mWristRight" -> R.string.enum_pose_joint_wrist_right
    "mHipLeft" -> R.string.enum_pose_joint_hip_left
    "mKneeLeft" -> R.string.enum_pose_joint_knee_left
    "mAnkleLeft" -> R.string.enum_pose_joint_ankle_left
    "mHipRight" -> R.string.enum_pose_joint_hip_right
    "mKneeRight" -> R.string.enum_pose_joint_knee_right
    "mAnkleRight" -> R.string.enum_pose_joint_ankle_right
    "mHandIndex1Left" -> R.string.enum_pose_joint_hand_index_left
    "mHandThumb1Left" -> R.string.enum_pose_joint_hand_thumb_left
    "mHandIndex1Right" -> R.string.enum_pose_joint_hand_index_right
    "mHandThumb1Right" -> R.string.enum_pose_joint_hand_thumb_right
    else -> R.string.enum_pose_joint_head
}

@StringRes
fun PrimPreset.labelRes(): Int = when (this) {
    PrimPreset.BOX -> R.string.enum_prim_preset_box
    PrimPreset.CYLINDER -> R.string.enum_prim_preset_cylinder
    PrimPreset.PRISM -> R.string.enum_prim_preset_prism
    PrimPreset.SPHERE -> R.string.enum_prim_preset_sphere
    PrimPreset.TORUS -> R.string.enum_prim_preset_torus
    PrimPreset.TUBE -> R.string.enum_prim_preset_tube
    PrimPreset.RING -> R.string.enum_prim_preset_ring
}

@StringRes
fun StudioBackdropMode.labelRes(): Int = when (this) {
    StudioBackdropMode.WORLD -> R.string.enum_studio_backdrop_mode_world
    StudioBackdropMode.STUDIO_BLACK -> R.string.enum_studio_backdrop_mode_studio_black
    StudioBackdropMode.STUDIO_WHITE -> R.string.enum_studio_backdrop_mode_studio_white
    StudioBackdropMode.CHROMA_GREEN -> R.string.enum_studio_backdrop_mode_chroma_green
    StudioBackdropMode.SOFT_SLATE -> R.string.enum_studio_backdrop_mode_soft_slate
    StudioBackdropMode.CAMERA_PASSTHROUGH -> R.string.enum_studio_backdrop_mode_camera_passthrough
}

@StringRes
fun StudioLightPlacement.labelRes(): Int = when (this) {
    StudioLightPlacement.KEY -> R.string.enum_studio_light_placement_key
    StudioLightPlacement.FILL -> R.string.enum_studio_light_placement_fill
    StudioLightPlacement.FRONT -> R.string.enum_studio_light_placement_front
    StudioLightPlacement.OVERHEAD -> R.string.enum_studio_light_placement_overhead
}

@StringRes
fun TerraformAction.labelRes(): Int = when (this) {
    TerraformAction.FLATTEN -> R.string.enum_terraform_action_flatten
    TerraformAction.RAISE -> R.string.enum_terraform_action_raise
    TerraformAction.LOWER -> R.string.enum_terraform_action_lower
    TerraformAction.SMOOTH -> R.string.enum_terraform_action_smooth
    TerraformAction.NOISE -> R.string.enum_terraform_action_noise
    TerraformAction.REVERT -> R.string.enum_terraform_action_revert
}

@StringRes
fun ToneMapperCurve.labelRes(): Int = when (this) {
    ToneMapperCurve.NEUTRAL -> R.string.enum_tone_mapper_curve_neutral
    ToneMapperCurve.ACES -> R.string.enum_tone_mapper_curve_aces
    ToneMapperCurve.FILMIC -> R.string.enum_tone_mapper_curve_filmic
    ToneMapperCurve.AGX -> R.string.enum_tone_mapper_curve_agx
    ToneMapperCurve.AGX_PUNCHY -> R.string.enum_tone_mapper_curve_agx_punchy
    ToneMapperCurve.AGX_GOLDEN -> R.string.enum_tone_mapper_curve_agx_golden
    ToneMapperCurve.PBR_NEUTRAL -> R.string.enum_tone_mapper_curve_pbr_neutral
    ToneMapperCurve.LINEAR -> R.string.enum_tone_mapper_curve_linear
}

@StringRes
fun WearableCategory.labelRes(): Int = when (this) {
    WearableCategory.BODY_PART -> R.string.enum_wearable_category_body_part
    WearableCategory.CLOTHING -> R.string.enum_wearable_category_clothing
    WearableCategory.BOM_COMPOSITE -> R.string.enum_wearable_category_bom_composite
}

@StringRes
fun WearableType.labelRes(): Int = when (this) {
    WearableType.SHAPE -> R.string.enum_wearable_type_shape
    WearableType.SKIN -> R.string.enum_wearable_type_skin
    WearableType.HAIR -> R.string.enum_wearable_type_hair
    WearableType.EYES -> R.string.enum_wearable_type_eyes
    WearableType.SHIRT -> R.string.enum_wearable_type_shirt
    WearableType.PANTS -> R.string.enum_wearable_type_pants
    WearableType.SHOES -> R.string.enum_wearable_type_shoes
    WearableType.SOCKS -> R.string.enum_wearable_type_socks
    WearableType.JACKET -> R.string.enum_wearable_type_jacket
    WearableType.GLOVES -> R.string.enum_wearable_type_gloves
    WearableType.UNDERSHIRT -> R.string.enum_wearable_type_undershirt
    WearableType.UNDERPANTS -> R.string.enum_wearable_type_underpants
    WearableType.SKIRT -> R.string.enum_wearable_type_skirt
    WearableType.ALPHA -> R.string.enum_wearable_type_alpha
    WearableType.TATTOO -> R.string.enum_wearable_type_tattoo
    WearableType.PHYSICS -> R.string.enum_wearable_type_physics
    WearableType.UNIVERSAL -> R.string.enum_wearable_type_universal
}

@StringRes
fun WeatherPreset.labelRes(): Int = when (this) {
    WeatherPreset.CLEAR -> R.string.enum_weather_preset_clear
    WeatherPreset.LIGHT_RAIN -> R.string.enum_weather_preset_light_rain
    WeatherPreset.THUNDERSTORM -> R.string.enum_weather_preset_thunderstorm
    WeatherPreset.GENTLE_SNOW -> R.string.enum_weather_preset_gentle_snow
    WeatherPreset.BLIZZARD -> R.string.enum_weather_preset_blizzard
    WeatherPreset.MISTY_FOG -> R.string.enum_weather_preset_misty_fog
    WeatherPreset.NORTHERN_LIGHTS -> R.string.enum_weather_preset_northern_lights
}
