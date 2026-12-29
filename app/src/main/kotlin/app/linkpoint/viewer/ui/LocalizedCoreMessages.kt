package app.linkpoint.viewer.ui

import android.content.Context
import android.util.Log
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.linkpoint.core.AvatarHealthActionResult
import app.linkpoint.core.AvatarHealthOutcome
import app.linkpoint.core.chat.AutoReplaceImportFailureReason
import app.linkpoint.core.inventory.InventoryFetchException
import app.linkpoint.core.inventory.LinkBulkFailureKind
import app.linkpoint.core.inventory.LinkBulkOperationError
import app.linkpoint.core.login.LoginFailureReason
import app.linkpoint.core.model.AppearanceBakeStage
import app.linkpoint.core.model.AppearanceSyncFailureReason
import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.AppearanceSyncSuccessReason
import app.linkpoint.core.model.AppearanceUploadStage
import app.linkpoint.core.model.BuyObjectResult
import app.linkpoint.core.model.CapabilityResourceResult
import app.linkpoint.core.model.CofSyncFailureKind
import app.linkpoint.core.model.CurrentOutfitItemAction
import app.linkpoint.core.model.DisconnectReason
import app.linkpoint.core.model.EditableInventoryItemIssue
import app.linkpoint.core.model.InvalidObjectSaleReason
import app.linkpoint.core.model.InventoryCreationKind
import app.linkpoint.core.model.InventoryMutationOp
import app.linkpoint.core.model.LibraryItemAction
import app.linkpoint.core.model.OutfitFolderAction
import app.linkpoint.core.model.SaveOutfitResult
import app.linkpoint.core.model.SessionNoticeReason
import app.linkpoint.core.model.TrashBlockedAction
import app.linkpoint.core.model.WorldObjectAction
import app.linkpoint.core.net.AutoReconnectState
import app.linkpoint.core.net.RecoveryErrorCode
import app.linkpoint.core.tools.LinkResult
import app.linkpoint.core.tools.LinkValidationError
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.LocaleFormatters
import kotlinx.coroutines.TimeoutCancellationException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLException

private sealed interface LocalizedMessageSpec

private data class LocalizedStringSpec(
    @param:StringRes val resId: Int,
    val args: List<Any> = emptyList(),
) : LocalizedMessageSpec

private data class LocalizedPluralSpec(
    @param:PluralsRes val resId: Int,
    val quantity: Int,
    val args: List<Any> = listOf(quantity),
) : LocalizedMessageSpec

private fun LocalizedMessageSpec.resolve(context: Context): String = when (this) {
    is LocalizedStringSpec ->
        if (args.isEmpty()) {
            context.getString(resId)
        } else {
            val resolved = args.map { arg -> if (arg is LocalizedMessageSpec) arg.resolve(context) else arg }
            context.getString(resId, *resolved.toTypedArray())
        }

    is LocalizedPluralSpec -> {
        val resolved = args.map { arg -> if (arg is LocalizedMessageSpec) arg.resolve(context) else arg }
        context.resources.getQuantityString(resId, quantity, *resolved.toTypedArray())
    }
}

@Composable
private fun LocalizedMessageSpec.resolveComposable(): String = when (this) {
    is LocalizedStringSpec ->
        if (args.isEmpty()) {
            stringResource(resId)
        } else {
            val resolved = args.map { arg -> if (arg is LocalizedMessageSpec) arg.resolveComposable() else arg }
            stringResource(resId, *resolved.toTypedArray())
        }

    is LocalizedPluralSpec -> {
        val resolved = args.map { arg -> if (arg is LocalizedMessageSpec) arg.resolveComposable() else arg }
        pluralStringResource(resId, quantity, *resolved.toTypedArray())
    }
}

private fun LocalizedMessageSpec.toUiText(): UiText = when (this) {
    is LocalizedStringSpec -> UiText.StringResource(
        resId = resId,
        args = args.map { arg -> if (arg is LocalizedMessageSpec) arg.toUiText() else arg },
    )

    is LocalizedPluralSpec -> UiText.PluralResource(
        resId = resId,
        quantity = quantity,
        args = args.map { arg -> if (arg is LocalizedMessageSpec) arg.toUiText() else arg },
    )
}

private fun LoginFailureReason.toSpec(locale: Locale = Locale.getDefault()): LocalizedStringSpec = when (this) {
    is LoginFailureReason.MfaChallenge -> {
        val detail = gridDetail?.trim()?.takeIf { it.isNotEmpty() }
        if (detail != null) {
            LocalizedStringSpec(R.string.core_login_mfa_challenge_detail, listOf(detail))
        } else {
            LocalizedStringSpec(R.string.core_login_mfa_challenge)
        }
    }

    LoginFailureReason.BadCredentials ->
        LocalizedStringSpec(R.string.core_login_bad_credentials)

    LoginFailureReason.AlreadyLoggedIn ->
        LocalizedStringSpec(R.string.core_login_already_logged_in)

    LoginFailureReason.TermsOfServiceRequired ->
        LocalizedStringSpec(R.string.core_login_tos_required)

    is LoginFailureReason.TermsOfServiceNotAccepted ->
        LocalizedStringSpec(R.string.core_login_tos_not_accepted, listOf(gridLabel))

    LoginFailureReason.UpdateRequired ->
        LocalizedStringSpec(R.string.core_login_update_required)

    is LoginFailureReason.CriticalMessage -> {
        val msg = gridMessage?.trim()?.takeIf { it.isNotEmpty() }
        if (msg != null) {
            LocalizedStringSpec(R.string.core_login_critical_message_detail, listOf(msg))
        } else {
            LocalizedStringSpec(R.string.core_login_critical_message)
        }
    }

    LoginFailureReason.AccountDisabled ->
        LocalizedStringSpec(R.string.core_login_account_disabled)

    is LoginFailureReason.MfaFailed -> {
        val detail = gridDetail?.trim()?.takeIf { it.isNotEmpty() }
        if (detail != null) {
            LocalizedStringSpec(R.string.core_login_mfa_failed_detail, listOf(detail))
        } else {
            LocalizedStringSpec(R.string.core_login_mfa_failed)
        }
    }

    is LoginFailureReason.XmlRpcFault ->
        LocalizedStringSpec(R.string.core_login_xmlrpc_fault, listOf(detail))

    LoginFailureReason.TooManyRedirects ->
        LocalizedStringSpec(R.string.core_login_too_many_redirects)

    is LoginFailureReason.GridRefused -> {
        val msg = gridMessage?.trim()?.takeIf { it.isNotEmpty() }
        if (msg != null) {
            LocalizedStringSpec(R.string.core_login_grid_refused_detail, listOf(msg))
        } else {
            LocalizedStringSpec(R.string.core_login_failed_generic)
        }
    }

    LoginFailureReason.MissingAvatarName ->
        LocalizedStringSpec(R.string.core_login_missing_avatar_name)

    LoginFailureReason.InvalidAvatarNameCharacters ->
        LocalizedStringSpec(R.string.core_login_invalid_avatar_name)

    LoginFailureReason.InvalidStartLocation ->
        LocalizedStringSpec(R.string.core_login_invalid_start_location)

    LoginFailureReason.MissingPassword ->
        LocalizedStringSpec(R.string.core_login_missing_password)

    LoginFailureReason.InvalidInput ->
        LocalizedStringSpec(R.string.core_login_invalid_input)

    LoginFailureReason.RedirectInvalidInitialUrl ->
        LocalizedStringSpec(R.string.core_login_redirect_invalid_initial_url)

    LoginFailureReason.RedirectInvalidTarget ->
        LocalizedStringSpec(R.string.core_login_redirect_invalid_target)

    LoginFailureReason.RedirectHttpsDowngrade ->
        LocalizedStringSpec(R.string.core_login_redirect_https_downgrade)

    is LoginFailureReason.RedirectCrossDomain ->
        LocalizedStringSpec(R.string.core_login_redirect_cross_domain, listOf(targetHost))

    is LoginFailureReason.RedirectDisallowedTarget ->
        LocalizedStringSpec(R.string.core_login_redirect_disallowed_target, listOf(targetHost))

    is LoginFailureReason.ResponseTooLarge ->
        LocalizedStringSpec(
            R.string.core_login_response_too_large,
            listOf(LocaleFormatters.formatByteSize(maxBytes, locale = locale)),
        )

    is LoginFailureReason.HttpStatus ->
        LocalizedStringSpec(R.string.core_login_http_status, listOf(statusCode))

    is LoginFailureReason.Timeout ->
        LocalizedStringSpec(R.string.core_login_timeout, listOf(timeoutSeconds))

    is LoginFailureReason.ConnectionError ->
        LocalizedStringSpec(R.string.core_login_connection_error, listOf(detail))

    is LoginFailureReason.LocalGridFailed ->
        LocalizedStringSpec(R.string.core_login_local_grid_failed, listOf(detail))
}

internal fun LoginFailureReason.formatLocalized(context: Context): String = toSpec().resolve(context)

@Composable
internal fun LoginFailureReason.formatLocalized(): String = toSpec().resolveComposable()

private fun RecoveryErrorCode.toSpec(): LocalizedStringSpec = when (this) {
    is RecoveryErrorCode.RetriesExhausted ->
        LocalizedStringSpec(R.string.core_recovery_retries_exhausted, listOf(maxRetries))

    is RecoveryErrorCode.Custom ->
        LocalizedStringSpec(R.string.core_recovery_custom_error, listOf(code, maxRetries))
}

internal fun RecoveryErrorCode.formatLocalized(context: Context): String = toSpec().resolve(context)

@Composable
internal fun RecoveryErrorCode.formatLocalized(): String = toSpec().resolveComposable()

private fun DisconnectReason.toBaseSpec(): LocalizedStringSpec = when (this) {
    DisconnectReason.SimulatorUnresponsive ->
        LocalizedStringSpec(R.string.core_disconnect_simulator_unresponsive)

    DisconnectReason.EventQueueExpired ->
        LocalizedStringSpec(R.string.core_disconnect_event_queue_expired)

    DisconnectReason.CapabilitiesExpired ->
        LocalizedStringSpec(R.string.core_disconnect_capabilities_expired)

    is DisconnectReason.CapabilitiesUnreachable -> {
        val clean = detail?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            LocalizedStringSpec(R.string.core_disconnect_capabilities_unreachable_detail, listOf(clean))
        } else {
            LocalizedStringSpec(R.string.core_disconnect_capabilities_unreachable)
        }
    }

    DisconnectReason.EventQueueUnresponsive ->
        LocalizedStringSpec(R.string.core_disconnect_event_queue_unresponsive)

    is DisconnectReason.KickedByGrid -> {
        val clean = gridMessage.trim()
        if (clean.isEmpty() || clean.equals("You were disconnected by the simulator", ignoreCase = true)) {
            LocalizedStringSpec(R.string.core_disconnect_kicked_generic)
        } else {
            LocalizedStringSpec(R.string.core_disconnect_kicked_detail, listOf(clean))
        }
    }

    is DisconnectReason.Other -> {
        val clean = detail.trim()
        if (clean.isEmpty()) {
            LocalizedStringSpec(R.string.core_disconnect_simulator_unresponsive)
        } else {
            LocalizedStringSpec(R.string.core_disconnect_other_detail, listOf(clean))
        }
    }
}

internal fun DisconnectReason.formatLocalized(
    context: Context,
    regionName: String? = null,
): String {
    val base = toBaseSpec().resolve(context).trimEnd('.')
    val cleanRegion = regionName?.trim()?.takeIf { it.isNotBlank() }
    return if (cleanRegion != null && !base.contains(cleanRegion, ignoreCase = true)) {
        context.getString(R.string.core_disconnect_in_region, base, cleanRegion)
    } else {
        context.getString(R.string.core_disconnect_sentence, base)
    }
}

@Composable
internal fun DisconnectReason.formatLocalized(regionName: String? = null): String {
    val base = toBaseSpec().resolveComposable().trimEnd('.')
    val cleanRegion = regionName?.trim()?.takeIf { it.isNotBlank() }
    return if (cleanRegion != null && !base.contains(cleanRegion, ignoreCase = true)) {
        stringResource(R.string.core_disconnect_in_region, base, cleanRegion)
    } else {
        stringResource(R.string.core_disconnect_sentence, base)
    }
}

private fun SessionNoticeReason.toSpec(locale: Locale = Locale.getDefault()): LocalizedMessageSpec = when (this) {
    SessionNoticeReason.NotConnected ->
        LocalizedStringSpec(R.string.core_notice_not_connected)

    SessionNoticeReason.RlvaEnvironmentRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_environment_restricted)

    SessionNoticeReason.RlvaPublicChatRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_public_chat_restricted)

    SessionNoticeReason.RlvaTeleportLocationRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_teleport_location_restricted)

    SessionNoticeReason.RlvaTeleportHomeRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_teleport_home_restricted)

    SessionNoticeReason.RlvaTeleportLandmarkRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_teleport_landmark_restricted)

    SessionNoticeReason.RlvaTeleportSeatedRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_teleport_seated_restricted)

    SessionNoticeReason.RlvaTeleportLureRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_teleport_lure_restricted)

    SessionNoticeReason.RlvaFlyingRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_flying_restricted)

    SessionNoticeReason.RlvaSittingRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_sitting_restricted)

    SessionNoticeReason.RlvaGroundSittingRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_ground_sitting_restricted)

    SessionNoticeReason.RlvaStandingUpRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_standing_up_restricted)

    SessionNoticeReason.RlvaAlwaysRunRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_always_run_restricted)

    SessionNoticeReason.RlvaOutfitRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_outfit_restricted)

    SessionNoticeReason.RlvaShapeRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_shape_restricted)

    is SessionNoticeReason.RlvaTouchDistanceExceeded ->
        LocalizedStringSpec(
            R.string.core_notice_rlva_touch_distance_exceeded,
            listOf(LocaleFormatters.formatMeters(maxMeters, locale = locale)),
        )

    is SessionNoticeReason.RlvaSitDistanceExceeded ->
        LocalizedStringSpec(
            R.string.core_notice_rlva_sit_distance_exceeded,
            listOf(LocaleFormatters.formatMeters(maxMeters, locale = locale)),
        )

    is SessionNoticeReason.RlvaRemoveWearableRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_remove_wearable_restricted, listOf(wearableType.label))

    is SessionNoticeReason.RlvaReorderWearableRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_reorder_wearable_restricted, listOf(wearableType.label))

    is SessionNoticeReason.RlvaAllClothingRestricted ->
        LocalizedPluralSpec(R.plurals.core_notice_rlva_all_clothing_restricted, lockedCount, listOf(lockedCount))

    is SessionNoticeReason.RlvaAllOutfitItemsRestricted ->
        LocalizedPluralSpec(
            R.plurals.core_notice_rlva_all_outfit_items_restricted,
            lockedCount,
            listOf(folderName, lockedCount),
        )

    is SessionNoticeReason.RlvaAllAttachmentsRestricted ->
        LocalizedPluralSpec(R.plurals.core_notice_rlva_all_attachments_restricted, lockedCount, listOf(lockedCount))

    SessionNoticeReason.RlvaAttachDefaultPointRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_attach_default_point_restricted)

    SessionNoticeReason.RlvaAttachObjectsRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_attach_objects_restricted)

    is SessionNoticeReason.RlvaAttachPointRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_attach_point_restricted, listOf(pointLabel))

    SessionNoticeReason.RlvaReplaceAttachmentsRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_replace_attachments_restricted)

    is SessionNoticeReason.RlvaReplaceAttachmentOnPointRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_replace_point_restricted, listOf(pointLabel))

    is SessionNoticeReason.RlvaReplaceLockedAttachmentOnPointRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_replace_locked_point_restricted, listOf(pointLabel))

    SessionNoticeReason.RlvaReplaceDefaultPointRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_replace_default_point_restricted)

    SessionNoticeReason.RlvaDetachRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_detach_restricted)

    SessionNoticeReason.RlvaDetachLockedAttachmentRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_detach_locked_restricted)

    is SessionNoticeReason.RlvaDetachPointRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_detach_point_restricted, listOf(pointLabel))

    is SessionNoticeReason.RlvaAttachSharedFolderRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_attach_shared_folder_restricted, listOf(folderPath))

    is SessionNoticeReason.RlvaDetachSharedFolderRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_detach_shared_folder_restricted, listOf(folderPath))

    SessionNoticeReason.RlvaRezRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_rez_restricted)

    SessionNoticeReason.RlvaShareRestricted ->
        LocalizedStringSpec(R.string.core_notice_rlva_share_restricted)

    SessionNoticeReason.TeleportTimedOut ->
        LocalizedStringSpec(R.string.core_notice_teleport_timed_out)

    is SessionNoticeReason.TeleportFailed -> {
        val clean = detail?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            LocalizedStringSpec(R.string.core_notice_teleport_failed_detail, listOf(clean))
        } else {
            LocalizedStringSpec(R.string.core_notice_teleport_failed)
        }
    }

    SessionNoticeReason.CircuitRequestUnanswered ->
        LocalizedStringSpec(R.string.core_notice_circuit_unanswered)

    SessionNoticeReason.EventQueueGone ->
        LocalizedStringSpec(R.string.core_notice_event_queue_gone)

    is SessionNoticeReason.EventQueueError ->
        LocalizedStringSpec(R.string.core_notice_event_queue_error, listOf(detail))

    SessionNoticeReason.CapabilitiesExpiredRestoring ->
        LocalizedStringSpec(R.string.core_notice_capabilities_expired_restoring)

    is SessionNoticeReason.CapabilitiesUnreachable -> {
        val clean = detail?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            LocalizedStringSpec(R.string.core_disconnect_capabilities_unreachable_detail, listOf(clean))
        } else {
            LocalizedStringSpec(R.string.core_disconnect_capabilities_unreachable)
        }
    }

    is SessionNoticeReason.RegionCrossingFailed -> {
        val clean = detail?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            LocalizedStringSpec(R.string.core_notice_region_crossing_failed_detail, listOf(clean))
        } else {
            LocalizedStringSpec(R.string.core_notice_region_crossing_failed)
        }
    }

    is SessionNoticeReason.RegionRestartCancelled -> {
        val cleanRegion = regionName?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanRegion != null) {
            LocalizedStringSpec(R.string.core_notice_region_restart_cancelled_region, listOf(cleanRegion))
        } else {
            LocalizedStringSpec(R.string.core_notice_region_restart_cancelled)
        }
    }

    SessionNoticeReason.StandUpBeforeFlying ->
        LocalizedStringSpec(R.string.core_notice_stand_up_before_flying)

    SessionNoticeReason.UnableToSitOnObject ->
        LocalizedStringSpec(R.string.core_notice_unable_to_sit)

    SessionNoticeReason.ResidentNotInRegion ->
        LocalizedStringSpec(R.string.core_notice_resident_not_in_region)

    SessionNoticeReason.ResidentNotNearbyToFollow ->
        LocalizedStringSpec(R.string.core_notice_resident_not_nearby)

    SessionNoticeReason.ParcelDetailsUnavailableForTeleport ->
        LocalizedStringSpec(R.string.core_notice_parcel_details_unavailable)

    is SessionNoticeReason.DestinationCoordinatesUnavailable ->
        LocalizedStringSpec(R.string.core_notice_destination_coords_unavailable, listOf(destinationName))

    SessionNoticeReason.GroupEjectFailed ->
        LocalizedStringSpec(R.string.core_notice_group_eject_failed)

    SessionNoticeReason.GroupJoinFailed ->
        LocalizedStringSpec(R.string.core_notice_group_join_failed)

    SessionNoticeReason.GroupLeaveFailed ->
        LocalizedStringSpec(R.string.core_notice_group_leave_failed)

    is SessionNoticeReason.GroupBanRequestHttpFailed ->
        LocalizedStringSpec(R.string.core_notice_group_ban_http_failed, listOf(statusCode))

    is SessionNoticeReason.GroupBanRequestFailed -> {
        val clean = detail?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            LocalizedStringSpec(R.string.core_notice_group_ban_failed_detail, listOf(clean))
        } else {
            LocalizedStringSpec(R.string.core_notice_group_ban_failed)
        }
    }

    is SessionNoticeReason.GroupServerMessage ->
        LocalizedStringSpec(R.string.core_notice_generic_detail, listOf(message))

    SessionNoticeReason.GroupLandContributionNegative ->
        LocalizedStringSpec(R.string.core_notice_group_land_contribution_negative)

    is SessionNoticeReason.PaymentFailed -> {
        val clean = serverDetail?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            LocalizedStringSpec(R.string.core_notice_payment_failed_detail, listOf(clean))
        } else {
            LocalizedStringSpec(R.string.core_notice_payment_failed)
        }
    }

    is SessionNoticeReason.InsufficientLindenBalance ->
        LocalizedPluralSpec(R.plurals.core_notice_insufficient_balance, requiredAmount, listOf(requiredAmount, currentBalance))

    is SessionNoticeReason.CannotTargetAvatar -> LocalizedStringSpec(
        when (action) {
            WorldObjectAction.DELETE -> R.string.core_notice_cannot_target_avatar_delete
            WorldObjectAction.TAKE -> R.string.core_notice_cannot_target_avatar_take
            WorldObjectAction.TAKE_COPY -> R.string.core_notice_cannot_target_avatar_take_copy
            WorldObjectAction.RETURN -> R.string.core_notice_cannot_target_avatar_return
            WorldObjectAction.TRASH -> R.string.core_notice_cannot_target_avatar_trash
            WorldObjectAction.ATTACH -> R.string.core_notice_cannot_target_avatar_attach
        },
    )

    is SessionNoticeReason.CannotTargetWornAttachment -> LocalizedStringSpec(
        when (action) {
            WorldObjectAction.DELETE -> R.string.core_notice_cannot_target_attachment_delete
            WorldObjectAction.TAKE -> R.string.core_notice_cannot_target_attachment_take
            WorldObjectAction.TAKE_COPY -> R.string.core_notice_cannot_target_attachment_take_copy
            WorldObjectAction.RETURN -> R.string.core_notice_cannot_target_attachment_return
            WorldObjectAction.TRASH -> R.string.core_notice_cannot_target_attachment_trash
            WorldObjectAction.ATTACH -> R.string.core_notice_cannot_target_attachment_attach
        },
    )

    SessionNoticeReason.NoModifyPermissionForObject ->
        LocalizedStringSpec(R.string.core_notice_no_modify_object)

    SessionNoticeReason.NoModifyPermissionForScript ->
        LocalizedStringSpec(R.string.core_notice_no_modify_script)

    is SessionNoticeReason.LibraryFolderReadOnly -> {
        val clean = folderName?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            LocalizedStringSpec(R.string.core_notice_library_folder_read_only_named, listOf(clean))
        } else {
            LocalizedStringSpec(R.string.core_notice_library_folder_read_only)
        }
    }

    is SessionNoticeReason.LibraryFolderCannotEmpty ->
        LocalizedStringSpec(R.string.core_notice_library_folder_cannot_empty, listOf(folderName))

    is SessionNoticeReason.SystemFolderProtected ->
        LocalizedStringSpec(R.string.core_notice_system_folder_protected, listOf(folderName))

    is SessionNoticeReason.SystemFolderCannotEmpty ->
        LocalizedStringSpec(R.string.core_notice_system_folder_cannot_empty, listOf(folderName))

    SessionNoticeReason.CurrentOutfitFoldersProtected ->
        LocalizedStringSpec(R.string.core_notice_cof_folders_protected)

    is SessionNoticeReason.CannotCreateInLibrary -> LocalizedStringSpec(
        when (kind) {
            InventoryCreationKind.FOLDER -> R.string.core_notice_cannot_create_in_library_folder
            InventoryCreationKind.NOTECARD -> R.string.core_notice_cannot_create_in_library_notecard
            InventoryCreationKind.SCRIPT -> R.string.core_notice_cannot_create_in_library_script
            InventoryCreationKind.WEARABLE -> R.string.core_notice_cannot_create_in_library_wearable
            InventoryCreationKind.GESTURE -> R.string.core_notice_cannot_create_in_library_gesture
            InventoryCreationKind.UPLOAD -> R.string.core_notice_cannot_create_in_library_upload
            InventoryCreationKind.LANDMARK -> R.string.core_notice_cannot_create_in_library_landmark
        },
    )

    SessionNoticeReason.CannotCreateInCurrentOutfit ->
        LocalizedStringSpec(R.string.core_notice_cannot_create_in_cof)

    is SessionNoticeReason.CannotCreateInTrash -> LocalizedStringSpec(
        when (kind) {
            InventoryCreationKind.SCRIPT -> R.string.core_notice_cannot_create_in_trash_script
            InventoryCreationKind.WEARABLE -> R.string.core_notice_cannot_create_in_trash_wearable
            else -> R.string.core_notice_cannot_create_in_trash_generic
        },
    )

    is SessionNoticeReason.LibraryItemReadOnly -> LocalizedStringSpec(
        when (action) {
            LibraryItemAction.MODIFY -> R.string.core_notice_library_item_modify
            LibraryItemAction.RENAME -> R.string.core_notice_library_item_rename
            LibraryItemAction.SHARE -> R.string.core_notice_library_item_share
            LibraryItemAction.MOVE -> R.string.core_notice_library_item_move
            LibraryItemAction.MOVE_TO_TRASH -> R.string.core_notice_library_item_move_trash
            LibraryItemAction.DELETE -> R.string.core_notice_library_item_delete
            LibraryItemAction.ADD_TO_OBJECT -> R.string.core_notice_library_item_add_object
        },
    )

    is SessionNoticeReason.CurrentOutfitItemProtected -> LocalizedStringSpec(
        when (action) {
            CurrentOutfitItemAction.RENAME -> R.string.core_notice_cof_item_rename
            CurrentOutfitItemAction.MOVE -> R.string.core_notice_cof_item_move
            CurrentOutfitItemAction.MOVE_TO_TRASH -> R.string.core_notice_cof_item_move_trash
            CurrentOutfitItemAction.COPY -> R.string.core_notice_cof_item_copy
            CurrentOutfitItemAction.CREATE_LINK -> R.string.core_notice_cof_item_create_link
            CurrentOutfitItemAction.DELETE -> R.string.core_notice_cof_item_delete
        },
    )

    is SessionNoticeReason.EditableInventoryItemError -> LocalizedStringSpec(
        when (issue) {
            EditableInventoryItemIssue.LINK_TARGET_NOT_LOADED -> R.string.core_notice_editable_link_not_loaded
            EditableInventoryItemIssue.LIBRARY_READ_ONLY -> R.string.core_notice_editable_library_read_only
            EditableInventoryItemIssue.IN_TRASH -> R.string.core_notice_editable_in_trash
            EditableInventoryItemIssue.NO_MODIFY -> R.string.core_notice_editable_no_modify
        },
    )

    SessionNoticeReason.DestinationFolderNotFound ->
        LocalizedStringSpec(R.string.core_notice_destination_folder_not_found)

    SessionNoticeReason.CannotPlaceInLibrary ->
        LocalizedStringSpec(R.string.core_notice_cannot_place_in_library)

    SessionNoticeReason.CannotPlaceInCurrentOutfit ->
        LocalizedStringSpec(R.string.core_notice_cannot_place_in_cof)

    SessionNoticeReason.UseMoveToTrashForTrash ->
        LocalizedStringSpec(R.string.core_notice_use_move_to_trash)

    is SessionNoticeReason.CannotMoveFolderIntoSelf -> {
        val clean = folderName?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            LocalizedStringSpec(R.string.core_notice_cannot_move_folder_into_self_named, listOf(clean))
        } else {
            LocalizedStringSpec(R.string.core_notice_cannot_move_folder_into_self)
        }
    }

    is SessionNoticeReason.ItemInTrashBeforeAction -> LocalizedStringSpec(
        when (action) {
            TrashBlockedAction.COPY -> R.string.core_notice_item_in_trash_copy
            TrashBlockedAction.CREATE_LINK -> R.string.core_notice_item_in_trash_link
            TrashBlockedAction.WEAR -> R.string.core_notice_item_in_trash_wear
            TrashBlockedAction.ATTACH -> R.string.core_notice_item_in_trash_attach
            TrashBlockedAction.REZ -> R.string.core_notice_item_in_trash_rez
            TrashBlockedAction.ACTIVATE_GESTURE -> R.string.core_notice_item_in_trash_activate_gesture
            TrashBlockedAction.PLAY_GESTURE -> R.string.core_notice_item_in_trash_play_gesture
        },
        listOf(itemName),
    )

    is SessionNoticeReason.CannotCopyInventoryLink ->
        LocalizedStringSpec(R.string.core_notice_cannot_copy_link, listOf(itemName))

    is SessionNoticeReason.NoCopyPermission ->
        LocalizedStringSpec(R.string.core_notice_no_copy_permission, listOf(itemName))

    is SessionNoticeReason.InventoryMutationFailed -> LocalizedStringSpec(
        when (operation) {
            InventoryMutationOp.PIN_FAVORITE -> R.string.core_notice_inv_pin_favorite_failed
            InventoryMutationOp.UNPIN_FAVORITE -> R.string.core_notice_inv_unpin_favorite_failed
            InventoryMutationOp.CREATE_FOLDER -> R.string.core_notice_inv_create_folder_failed
            InventoryMutationOp.RENAME_FOLDER -> R.string.core_notice_inv_rename_folder_failed
            InventoryMutationOp.MOVE_FOLDER -> R.string.core_notice_inv_move_folder_failed
            InventoryMutationOp.DELETE_FOLDER -> R.string.core_notice_inv_delete_folder_failed
            InventoryMutationOp.RENAME_ITEM -> R.string.core_notice_inv_rename_item_failed
            InventoryMutationOp.MOVE_ITEM -> R.string.core_notice_inv_move_item_failed
            InventoryMutationOp.COPY_ITEM -> R.string.core_notice_inv_copy_item_failed
            InventoryMutationOp.DELETE_ITEM -> R.string.core_notice_inv_delete_item_failed
            InventoryMutationOp.EMPTY_FOLDER -> R.string.core_notice_inv_empty_folder_failed
            InventoryMutationOp.REMOVE_OUTFIT_ITEM -> R.string.core_notice_inv_remove_outfit_item_failed
        },
    )

    SessionNoticeReason.PersonalInventoryNotReady ->
        LocalizedStringSpec(R.string.core_notice_personal_inventory_not_ready)

    SessionNoticeReason.InventoryRootUnavailable ->
        LocalizedStringSpec(R.string.core_notice_inventory_root_unavailable)

    is SessionNoticeReason.CopyToMyInventoryFailed ->
        LocalizedStringSpec(R.string.core_notice_copy_to_my_inventory_failed, listOf(itemName))

    is SessionNoticeReason.CopySkippedItems ->
        LocalizedPluralSpec(R.plurals.core_notice_copy_skipped_items, count, listOf(count, sourceName))

    is SessionNoticeReason.CreatePersonalFolderFailed ->
        LocalizedStringSpec(R.string.core_notice_create_personal_folder_failed, listOf(folderName))

    is SessionNoticeReason.ItemCannotBeRezzed ->
        LocalizedStringSpec(R.string.core_notice_item_cannot_be_rezzed, listOf(itemName))

    is SessionNoticeReason.RezLinkOpenOriginalFolderFirst ->
        LocalizedStringSpec(R.string.core_notice_rez_link_open_original, listOf(itemName))

    is SessionNoticeReason.ItemAlreadyBeingRezzed ->
        LocalizedStringSpec(R.string.core_notice_item_already_rezzing, listOf(itemName))

    SessionNoticeReason.OutfitOperationInProgress ->
        LocalizedStringSpec(R.string.core_notice_outfit_op_in_progress)

    is SessionNoticeReason.BrokenOutfitLinksSkipped ->
        LocalizedPluralSpec(R.plurals.core_notice_broken_outfit_links_skipped, count, listOf(count))

    is SessionNoticeReason.LinkedItemLoadFailed ->
        LocalizedStringSpec(R.string.core_notice_linked_item_load_failed, listOf(itemName))

    SessionNoticeReason.WearablesSyncingFromServer ->
        LocalizedStringSpec(R.string.core_notice_wearables_syncing)

    is SessionNoticeReason.MaxWornWearablesExceeded ->
        LocalizedStringSpec(R.string.core_notice_max_worn_wearables, listOf(maxWearables))

    is SessionNoticeReason.CannotRemoveRequiredBodyPart -> {
        val type = wearableType
        if (type != null) {
            LocalizedStringSpec(R.string.core_notice_cannot_remove_required_body_part_named, listOf(type.label))
        } else {
            LocalizedStringSpec(R.string.core_notice_cannot_remove_required_body_part)
        }
    }

    is SessionNoticeReason.CurrentOutfitFolderActionDisallowed -> LocalizedStringSpec(
        when (action) {
            OutfitFolderAction.WEAR -> R.string.core_notice_cof_folder_cannot_wear
            OutfitFolderAction.REMOVE -> R.string.core_notice_cof_folder_cannot_remove
            OutfitFolderAction.UPDATE -> R.string.core_notice_cof_folder_cannot_update
        },
    )

    is SessionNoticeReason.FolderInTrashBeforeOutfitAction -> LocalizedStringSpec(
        when (action) {
            OutfitFolderAction.WEAR -> R.string.core_notice_trash_folder_cannot_wear
            OutfitFolderAction.REMOVE -> R.string.core_notice_trash_folder_cannot_remove
            OutfitFolderAction.UPDATE -> R.string.core_notice_trash_folder_cannot_update
        },
    )

    is SessionNoticeReason.OutfitFolderLoadFailed ->
        LocalizedStringSpec(R.string.core_notice_outfit_folder_load_failed)

    SessionNoticeReason.CofLoadFailedBeforeSave ->
        LocalizedStringSpec(R.string.core_notice_cof_load_before_save_failed)

    SessionNoticeReason.CofLoadFailedBeforeUpdate ->
        LocalizedStringSpec(R.string.core_notice_cof_load_before_update_failed)

    is SessionNoticeReason.CreateOutfitFolderFailed ->
        LocalizedStringSpec(R.string.core_notice_create_outfit_folder_failed, listOf(outfitName))

    is SessionNoticeReason.SaveOutfitAllLinksFailed ->
        LocalizedPluralSpec(R.plurals.core_notice_save_outfit_all_links_failed, linkCount, listOf(outfitName, linkCount))

    is SessionNoticeReason.SaveOutfitPartiallySaved ->
        LocalizedPluralSpec(R.plurals.core_notice_save_outfit_partial, savedCount, listOf(outfitName, savedCount, failedCount))

    is SessionNoticeReason.UpdateOutfitPartiallyUpdated ->
        LocalizedPluralSpec(R.plurals.core_notice_update_outfit_partial, savedCount, listOf(savedCount, failedCount))

    is SessionNoticeReason.UpdateOutfitLinksFailed ->
        LocalizedStringSpec(R.string.core_notice_update_outfit_links_failed)

    is SessionNoticeReason.UpdateOutfitLayerOrderFailed ->
        LocalizedStringSpec(R.string.core_notice_update_outfit_layer_order_failed)

    is SessionNoticeReason.RemoveStaleOutfitLinksFailed ->
        LocalizedStringSpec(R.string.core_notice_remove_stale_outfit_links_failed)

    SessionNoticeReason.SomeStaleOutfitLinksNotRemoved ->
        LocalizedStringSpec(R.string.core_notice_some_stale_outfit_links_failed)

    is SessionNoticeReason.OutfitUpdatedRefreshFailed ->
        LocalizedStringSpec(R.string.core_notice_outfit_updated_refresh_failed, listOf(folderName))

    is SessionNoticeReason.SaveShapeFailed -> LocalizedStringSpec(
        if (isNewShape) R.string.core_notice_save_new_shape_failed else R.string.core_notice_save_shape_failed,
    )

    is SessionNoticeReason.CofSyncFailed -> LocalizedStringSpec(
        when (kind) {
            CofSyncFailureKind.SAVE_LINK -> R.string.core_notice_cof_sync_save_link_failed
            CofSyncFailureKind.REFRESH_AFTER_CREATE -> R.string.core_notice_cof_sync_refresh_failed
            CofSyncFailureKind.SAVE_LAYER_ORDER -> R.string.core_notice_cof_sync_layer_order_failed
            CofSyncFailureKind.LOAD_BEFORE_UPDATE -> R.string.core_notice_cof_sync_load_failed
            CofSyncFailureKind.DELETE_LINK -> R.string.core_notice_cof_sync_delete_link_failed
        },
    )

    SessionNoticeReason.GesturesDisabled ->
        LocalizedStringSpec(R.string.core_notice_gestures_disabled)

    is SessionNoticeReason.Generic ->
        LocalizedStringSpec(R.string.core_notice_generic_detail, listOf(detail))
}

internal fun SessionNoticeReason.formatLocalized(context: Context): String = toSpec().resolve(context)

@Composable
internal fun SessionNoticeReason.formatLocalized(): String = toSpec().resolveComposable()

private fun LinkBulkOperationError.toSpec(unknownFolderLabel: String): LocalizedStringSpec {
    val folderLabel = folderName?.trim()?.takeIf { it.isNotEmpty() }
        ?: folderId?.toString()
        ?: unknownFolderLabel
    return when (kind) {
        LinkBulkFailureKind.PARTIAL_CREATE ->
            LocalizedStringSpec(R.string.link_manager_error_partial_create, listOf(folderLabel))

        LinkBulkFailureKind.CREATE_FAILED ->
            LocalizedStringSpec(R.string.link_manager_error_create_failed, listOf(folderLabel))

        LinkBulkFailureKind.PARTIAL_DELETE ->
            LocalizedStringSpec(R.string.link_manager_error_partial_delete, listOf(folderLabel))

        LinkBulkFailureKind.REMOVE_OLD_FAILED ->
            LocalizedStringSpec(R.string.link_manager_error_remove_old_failed, listOf(folderLabel))

        LinkBulkFailureKind.DELETE_FAILED ->
            LocalizedStringSpec(R.string.link_manager_error_delete_failed, listOf(folderLabel))

        LinkBulkFailureKind.UNEXPECTED_DELETE_FAILED ->
            LocalizedStringSpec(R.string.link_manager_error_unexpected_delete)

        LinkBulkFailureKind.UNEXPECTED_REPLACE_FAILED ->
            LocalizedStringSpec(R.string.link_manager_error_unexpected_replace)
    }
}

internal fun LinkBulkOperationError.formatLocalized(context: Context): String = toSpec(context.getString(R.string.link_manager_error_unknown_folder)).resolve(context)

@Composable
internal fun LinkBulkOperationError.formatLocalized(): String = toSpec(stringResource(R.string.link_manager_error_unknown_folder)).resolveComposable()

private fun AutoReplaceImportFailureReason.toSpec(): LocalizedStringSpec = when (this) {
    AutoReplaceImportFailureReason.EmptyInput ->
        LocalizedStringSpec(R.string.settings_auto_replace_import_empty)

    AutoReplaceImportFailureReason.MalformedXml ->
        LocalizedStringSpec(R.string.settings_auto_replace_import_malformed_generic)

    AutoReplaceImportFailureReason.RootElementNotMap,
    AutoReplaceImportFailureReason.MissingExpectedKeys,
    -> LocalizedStringSpec(R.string.settings_auto_replace_import_invalid_schema)

    AutoReplaceImportFailureReason.NoValidLists ->
        LocalizedStringSpec(R.string.settings_auto_replace_import_no_lists)
}

internal fun AutoReplaceImportFailureReason.formatLocalized(context: Context): String = toSpec().resolve(context)

@Composable
internal fun AutoReplaceImportFailureReason.formatLocalized(): String = toSpec().resolveComposable()

private fun UploadValidationIssue.toSpec(locale: Locale = Locale.getDefault()): LocalizedStringSpec = when (this) {
    is UploadValidationIssue.SoundUnsupportedSampleRate ->
        LocalizedStringSpec(
            R.string.upload_validation_sound_sample_rate,
            listOf(LocaleFormatters.formatInteger(sampleRateHz, locale = locale)),
        )

    UploadValidationIssue.SoundZeroDuration ->
        LocalizedStringSpec(R.string.upload_validation_sound_zero_duration)

    is UploadValidationIssue.SoundTooLong ->
        LocalizedStringSpec(
            R.string.upload_validation_sound_too_long,
            listOf(LocaleFormatters.formatDurationSeconds(durationSec, decimals = 1, locale = locale)),
        )

    is UploadValidationIssue.SoundInvalidOgg -> {
        val clean = detail?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            LocalizedStringSpec(R.string.upload_validation_sound_invalid_ogg_detail, listOf(clean))
        } else {
            LocalizedStringSpec(R.string.upload_validation_sound_invalid_ogg)
        }
    }

    is UploadValidationIssue.SoundNonPcmWav ->
        LocalizedStringSpec(R.string.upload_validation_sound_non_pcm_wav, listOf(audioFormat))

    UploadValidationIssue.SoundUnrecognizedHeader ->
        LocalizedStringSpec(R.string.upload_validation_sound_unrecognized_header)

    is UploadValidationIssue.AnimationBvhEncodeFailed -> {
        val clean = detail?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            LocalizedStringSpec(R.string.upload_validation_anim_bvh_failed_detail, listOf(clean))
        } else {
            LocalizedStringSpec(R.string.upload_validation_anim_bvh_failed)
        }
    }

    UploadValidationIssue.AnimationInvalidBinaryHeader ->
        LocalizedStringSpec(R.string.upload_validation_anim_invalid_binary)

    UploadValidationIssue.AnimationTooSmall ->
        LocalizedStringSpec(R.string.upload_validation_anim_too_small)

    is UploadValidationIssue.Custom ->
        LocalizedStringSpec(R.string.core_notice_generic_detail, listOf(detail))
}

internal fun UploadValidationIssue.formatLocalized(context: Context): String = toSpec().resolve(context)

@Composable
internal fun UploadValidationIssue.formatLocalized(): String = toSpec().resolveComposable()

private fun UploadQuoteFailureReason.toSpec(): LocalizedStringSpec = when (this) {
    is UploadQuoteFailureReason.QuoteFetchFailed -> {
        val clean = detail?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            LocalizedStringSpec(R.string.upload_quote_fetch_failed_detail, listOf(clean))
        } else {
            LocalizedStringSpec(R.string.upload_quote_fetch_failed)
        }
    }

    is UploadQuoteFailureReason.QuoteExpired -> {
        val clean = detail?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            LocalizedStringSpec(R.string.upload_quote_expired_detail, listOf(clean))
        } else {
            LocalizedStringSpec(R.string.upload_quote_expired)
        }
    }

    is UploadQuoteFailureReason.UploadFailed -> {
        val clean = detail?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            LocalizedStringSpec(R.string.upload_failed_detail, listOf(clean))
        } else {
            LocalizedStringSpec(R.string.upload_failed_generic)
        }
    }
}

internal fun UploadQuoteFailureReason.formatLocalized(context: Context): String = toSpec().resolve(context)

@Composable
internal fun UploadQuoteFailureReason.formatLocalized(): String = toSpec().resolveComposable()

@StringRes
internal fun UploadAssetKind.shortLabelRes(): Int = when (this) {
    UploadAssetKind.MESH -> R.string.upload_kind_mesh_short
    UploadAssetKind.IMAGE -> R.string.upload_kind_image_short
    UploadAssetKind.ANIMATION -> R.string.upload_kind_animation_short
    UploadAssetKind.SOUND -> R.string.upload_kind_sound_short
    UploadAssetKind.MATERIAL -> R.string.upload_kind_material_short
    UploadAssetKind.TEXT -> R.string.upload_kind_text_short
}

@StringRes
internal fun UploadAssetKind.titleRes(): Int = when (this) {
    UploadAssetKind.MESH -> R.string.upload_kind_mesh_title
    UploadAssetKind.IMAGE -> R.string.upload_kind_image_title
    UploadAssetKind.ANIMATION -> R.string.upload_kind_animation_title
    UploadAssetKind.SOUND -> R.string.upload_kind_sound_title
    UploadAssetKind.MATERIAL -> R.string.upload_kind_material_title
    UploadAssetKind.TEXT -> R.string.upload_kind_text_title
}

@StringRes
internal fun UploadAssetKind.hintRes(): Int = when (this) {
    UploadAssetKind.MESH -> R.string.upload_kind_mesh_hint
    UploadAssetKind.IMAGE -> R.string.upload_kind_image_hint
    UploadAssetKind.ANIMATION -> R.string.upload_kind_animation_hint
    UploadAssetKind.SOUND -> R.string.upload_kind_sound_hint
    UploadAssetKind.MATERIAL -> R.string.upload_kind_material_hint
    UploadAssetKind.TEXT -> R.string.upload_kind_text_hint
}

@StringRes
internal fun UploadAssetKind.defaultFolderLabelRes(): Int = when (this) {
    UploadAssetKind.MESH -> R.string.upload_kind_mesh_folder
    UploadAssetKind.IMAGE -> R.string.upload_kind_image_folder
    UploadAssetKind.ANIMATION -> R.string.upload_kind_animation_folder
    UploadAssetKind.SOUND -> R.string.upload_kind_sound_folder
    UploadAssetKind.MATERIAL -> R.string.upload_kind_material_folder
    UploadAssetKind.TEXT -> R.string.upload_kind_text_folder
}

internal fun UploadAssetKind.shortLabelLocalized(context: Context): String = context.getString(shortLabelRes())

@Composable
internal fun UploadAssetKind.shortLabelLocalized(): String = stringResource(shortLabelRes())

internal fun UploadAssetKind.titleLocalized(context: Context): String = context.getString(titleRes())

@Composable
internal fun UploadAssetKind.titleLocalized(): String = stringResource(titleRes())

internal fun UploadAssetKind.hintLocalized(context: Context): String = context.getString(hintRes())

@Composable
internal fun UploadAssetKind.hintLocalized(): String = stringResource(hintRes())

internal fun UploadAssetKind.defaultFolderLabelLocalized(context: Context): String = context.getString(defaultFolderLabelRes())

@Composable
internal fun UploadAssetKind.defaultFolderLabelLocalized(): String = stringResource(defaultFolderLabelRes())

internal fun AutoReconnectState.formatStatusLocalized(context: Context): String? = when (this) {
    is AutoReconnectState.WaitingForNetwork ->
        context.getString(R.string.error_recovery_waiting_network)

    is AutoReconnectState.Scheduled ->
        context.getString(R.string.error_recovery_reconnecting_attempt, attempt, maxAttempts)

    is AutoReconnectState.Attempting ->
        context.getString(R.string.error_recovery_reconnecting_attempt, attempt, maxAttempts)

    AutoReconnectState.Idle, is AutoReconnectState.Exhausted -> null
}

private val HTTP_STATUS_ERROR_PATTERN = Regex("""\b(?:http|status)\s*[:=]?\s*[45]\d{2}\b""", RegexOption.IGNORE_CASE)

@StringRes
private fun classifyRawErrorMessageResId(
    rawMessage: String?,
    @StringRes fallbackResId: Int,
): Int {
    val msg = rawMessage?.trim()?.takeIf { it.isNotEmpty() } ?: return fallbackResId
    val lower = msg.lowercase(Locale.getDefault())
    return when {
        lower.contains("timed out") || lower.contains("timeout") ->
            R.string.core_error_timeout

        lower.contains("not connected") || lower.contains("disconnected") ->
            R.string.core_notice_not_connected

        lower.contains("no capability") ||
            (
                lower.contains("capability") && (
                    lower.contains("unavailable") ||
                        lower.contains("not available") ||
                        lower.contains("missing")
                    )
                ) ||
            lower.contains("missing scriptresourcesummary") ||
            lower.contains("scriptresourcedetails") ||
            lower.contains("fetchinventorydescendents2") ||
            lower.contains("fetchlibdescendents2") ->
            R.string.core_error_capability_unavailable

        HTTP_STATUS_ERROR_PATTERN.containsMatchIn(msg) ||
            lower.contains("byte limit") ||
            lower.contains("empty response") ||
            lower.contains("unrecognized") ->
            R.string.core_error_server_request_failed

        lower.contains("unable to resolve host") ||
            lower.contains("network is unreachable") ||
            lower.contains("connection refused") ||
            lower.contains("connection reset") ||
            lower.contains("no route to host") ->
            R.string.core_error_offline

        else -> fallbackResId
    }
}

@StringRes
private fun Throwable.classifyUserFacingErrorResId(
    @StringRes fallbackResId: Int = R.string.core_error_generic,
): Int {
    val visited = HashSet<Throwable>()
    var current: Throwable? = this
    var depth = 0
    while (current != null && depth < 6 && visited.add(current)) {
        when (current) {
            is SocketTimeoutException,
            is TimeoutCancellationException,
            is TimeoutException,
            -> return R.string.core_error_timeout

            is UnknownHostException,
            is ConnectException,
            is NoRouteToHostException,
            is SocketException,
            is SSLException,
            -> return R.string.core_error_offline

            is InventoryFetchException -> return when {
                current.statusCode != null -> R.string.core_error_server_request_failed

                else -> classifyRawErrorMessageResId(
                    rawMessage = current.message,
                    fallbackResId = R.string.core_error_capability_unavailable,
                )
            }

            is InterruptedIOException -> return R.string.core_error_timeout

            is IOException -> {
                val classified = classifyRawErrorMessageResId(current.message, fallbackResId)
                if (classified != fallbackResId) return classified
            }

            is IllegalStateException -> {
                val classified = classifyRawErrorMessageResId(current.message, fallbackResId)
                if (classified != fallbackResId) return classified
            }

            else -> {
                val classified = classifyRawErrorMessageResId(current.message, fallbackResId)
                if (classified != fallbackResId) return classified
            }
        }
        current = current.cause
        depth++
    }
    return fallbackResId
}

/**
 * Logs [this] exception internally with full diagnostic detail and maps it to a plain,
 * localized user-facing error message without leaking raw exception text, UUIDs, capability
 * names, or HTTP status codes.
 */
internal fun Throwable.toUserFacingError(
    context: Context,
    @StringRes fallbackResId: Int = R.string.core_error_generic,
    logTag: String = "LinkpointUiError",
): String {
    try {
        val _ = Log.w(logTag, "User-facing error (${this::class.java.simpleName}): ${message.orEmpty()}", this)
    } catch (_: Throwable) {
        // Non-Android unit tests without android.util.Log stubbing.
    }
    return context.getString(classifyUserFacingErrorResId(fallbackResId))
}

internal fun Throwable.toUserFacingError(
    context: Context,
    fallbackMessage: String,
    logTag: String = "LinkpointUiError",
): String {
    try {
        val _ = Log.w(logTag, "User-facing error (${this::class.java.simpleName}): ${message.orEmpty()}", this)
    } catch (_: Throwable) {
        // Non-Android unit tests without android.util.Log stubbing.
    }
    val classified = classifyUserFacingErrorResId(R.string.core_error_generic)
    return if (classified != R.string.core_error_generic) {
        context.getString(classified)
    } else {
        fallbackMessage.takeIf { it.isNotBlank() } ?: context.getString(R.string.core_error_generic)
    }
}

@Composable
internal fun Throwable.toUserFacingError(
    @StringRes fallbackResId: Int = R.string.core_error_generic,
): String = stringResource(classifyUserFacingErrorResId(fallbackResId))

internal fun CapabilityResourceResult.Error.toUserFacingError(
    context: Context,
    @StringRes fallbackResId: Int = R.string.core_error_generic,
    logTag: String = "LinkpointUiError",
): String {
    try {
        val _ = Log.w(logTag, "Capability resource error: $message")
    } catch (_: Throwable) {
        // Non-Android unit tests without android.util.Log stubbing.
    }
    return context.getString(classifyRawErrorMessageResId(message, fallbackResId))
}

private fun AppearanceUploadStage.toSpec(): LocalizedMessageSpec = when (this) {
    AppearanceUploadStage.UploadingShape ->
        LocalizedStringSpec(R.string.core_appearance_upload_shape)

    AppearanceUploadStage.SavingNewShape ->
        LocalizedStringSpec(R.string.core_appearance_save_new_shape)

    is AppearanceUploadStage.UploadingWearable ->
        LocalizedStringSpec(
            R.string.core_appearance_upload_wearable,
            listOf(LocalizedStringSpec(wearableType.labelRes())),
        )

    is AppearanceUploadStage.SavingNewWearable ->
        LocalizedStringSpec(
            R.string.core_appearance_save_new_wearable,
            listOf(LocalizedStringSpec(wearableType.labelRes())),
        )
}

private fun AppearanceBakeStage.toSpec(): LocalizedMessageSpec = when (this) {
    AppearanceBakeStage.REQUESTING_GRID_BAKE ->
        LocalizedStringSpec(R.string.core_appearance_bake_requesting)

    AppearanceBakeStage.SYNCING_BODY_SHAPE ->
        LocalizedStringSpec(R.string.core_appearance_bake_syncing_shape)

    AppearanceBakeStage.BAKING_APPEARANCE ->
        LocalizedStringSpec(R.string.core_appearance_bake_in_progress)
}

private fun AppearanceSyncSuccessReason.toSpec(): LocalizedMessageSpec = when (this) {
    AppearanceSyncSuccessReason.SyncedToGrid ->
        LocalizedStringSpec(R.string.core_appearance_success_synced_to_grid)

    AppearanceSyncSuccessReason.BakedOnGrid ->
        LocalizedStringSpec(R.string.core_appearance_success_baked_on_grid)

    AppearanceSyncSuccessReason.SyncedBodyShape ->
        LocalizedStringSpec(R.string.core_appearance_success_synced_body_shape)

    AppearanceSyncSuccessReason.SavedAndSyncedShape ->
        LocalizedStringSpec(R.string.core_appearance_success_saved_and_synced_shape)

    is AppearanceSyncSuccessReason.SavedNewShapeBaked ->
        LocalizedStringSpec(R.string.core_appearance_success_saved_new_shape_baked, listOf(shapeName))

    is AppearanceSyncSuccessReason.SavedNewShapeSynced ->
        LocalizedStringSpec(R.string.core_appearance_success_saved_new_shape_synced, listOf(shapeName))

    is AppearanceSyncSuccessReason.SavedBodyShape ->
        LocalizedStringSpec(R.string.core_appearance_success_saved_body_shape, listOf(shapeName))

    is AppearanceSyncSuccessReason.SavedAndEquippedNewShape ->
        LocalizedStringSpec(R.string.core_appearance_success_saved_and_equipped_new_shape, listOf(shapeName))

    is AppearanceSyncSuccessReason.SavedWearable ->
        LocalizedStringSpec(
            R.string.core_appearance_success_saved_wearable,
            listOf(LocalizedStringSpec(wearableType.labelRes()), wearableName),
        )

    is AppearanceSyncSuccessReason.SavedWearableCopyBaked ->
        LocalizedStringSpec(R.string.core_appearance_success_saved_wearable_copy_baked, listOf(wearableName))
}

private fun AppearanceSyncFailureReason.toSpec(): LocalizedMessageSpec = when (this) {
    AppearanceSyncFailureReason.NotConnected ->
        LocalizedStringSpec(R.string.core_appearance_failed_not_connected)

    AppearanceSyncFailureReason.RlvaShapeRestricted ->
        LocalizedStringSpec(R.string.core_appearance_failed_rlva_shape_restricted)

    AppearanceSyncFailureReason.WornShapeMetadataUnavailable ->
        LocalizedStringSpec(R.string.core_appearance_failed_worn_shape_metadata_unavailable)

    AppearanceSyncFailureReason.WornShapeNoModify ->
        LocalizedStringSpec(R.string.core_appearance_failed_worn_shape_no_modify)

    AppearanceSyncFailureReason.ShapeUploadedBakeFailed ->
        LocalizedStringSpec(R.string.core_appearance_failed_shape_uploaded_bake_failed)

    AppearanceSyncFailureReason.WearableUploadedBakeFailed ->
        LocalizedStringSpec(R.string.core_appearance_failed_wearable_uploaded_bake_failed)

    is AppearanceSyncFailureReason.GridBakeHttpError ->
        LocalizedStringSpec(R.string.core_appearance_failed_grid_bake_http, listOf(statusCode))

    is AppearanceSyncFailureReason.GridBakeRequestFailed -> {
        val clean = detail?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            LocalizedStringSpec(R.string.core_appearance_failed_grid_bake_request_detail, listOf(clean))
        } else {
            LocalizedStringSpec(R.string.core_appearance_failed_grid_bake_request)
        }
    }

    is AppearanceSyncFailureReason.LegacyBakeFailed -> {
        val clean = detail?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            LocalizedStringSpec(R.string.core_appearance_failed_legacy_bake_detail, listOf(clean))
        } else {
            LocalizedStringSpec(R.string.core_appearance_failed_legacy_bake)
        }
    }

    is AppearanceSyncFailureReason.ShapeSyncFailed -> {
        val clean = detail?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            LocalizedStringSpec(R.string.core_appearance_failed_shape_sync_detail, listOf(clean))
        } else {
            LocalizedStringSpec(R.string.core_appearance_failed_shape_sync)
        }
    }

    is AppearanceSyncFailureReason.SaveShapeFailed -> {
        val clean = detail?.trim()?.takeIf { it.isNotEmpty() }
        when {
            isNewShape && clean != null ->
                LocalizedStringSpec(R.string.core_appearance_failed_save_new_shape_detail, listOf(clean))

            isNewShape ->
                LocalizedStringSpec(R.string.core_appearance_failed_save_new_shape)

            clean != null ->
                LocalizedStringSpec(R.string.core_appearance_failed_save_shape_detail, listOf(clean))

            else ->
                LocalizedStringSpec(R.string.core_appearance_failed_save_shape)
        }
    }

    is AppearanceSyncFailureReason.SaveWearableFailed -> {
        val clean = detail?.trim()?.takeIf { it.isNotEmpty() }
        when {
            isCopy && clean != null ->
                LocalizedStringSpec(R.string.core_appearance_failed_save_wearable_copy_detail, listOf(clean))

            isCopy ->
                LocalizedStringSpec(R.string.core_appearance_failed_save_wearable_copy)

            clean != null ->
                LocalizedStringSpec(R.string.core_appearance_failed_save_wearable_detail, listOf(clean))

            else ->
                LocalizedStringSpec(R.string.core_appearance_failed_save_wearable)
        }
    }
}

private fun AppearanceSyncState.toSpec(): LocalizedMessageSpec? = when (this) {
    AppearanceSyncState.Idle -> null
    is AppearanceSyncState.Uploading -> stage.toSpec()
    is AppearanceSyncState.Baking -> stage.toSpec()
    is AppearanceSyncState.Succeeded -> outcome.toSpec()
    is AppearanceSyncState.Failed -> failureReason.toSpec()
}

internal fun AppearanceSyncState.formatLocalized(context: Context): String = toSpec()?.resolve(context).orEmpty()

@Composable
internal fun AppearanceSyncState.formatLocalized(): String = toSpec()?.resolveComposable().orEmpty()

private fun AvatarHealthOutcome.toSpec(): LocalizedMessageSpec = when (this) {
    AvatarHealthOutcome.Offline ->
        LocalizedStringSpec(R.string.core_avatar_health_offline)

    AvatarHealthOutcome.OfflineLocalSkeletonReset ->
        LocalizedStringSpec(R.string.core_avatar_health_offline_local_reset)

    AvatarHealthOutcome.NoAnimationSelected ->
        LocalizedStringSpec(R.string.core_avatar_health_no_animation_selected)

    is AvatarHealthOutcome.StoppedActiveAnimations ->
        LocalizedPluralSpec(R.plurals.core_avatar_health_stopped_active_animations, count)

    is AvatarHealthOutcome.StoppedAnimationsAndRevokedObjects ->
        LocalizedStringSpec(
            R.string.core_avatar_health_stopped_and_revoked,
            listOf(
                LocalizedPluralSpec(R.plurals.core_avatar_health_stopped_animations_clause, stoppedAnimations),
                LocalizedPluralSpec(R.plurals.core_avatar_health_revoked_objects_clause, revokedObjects),
            ),
        )

    AvatarHealthOutcome.StoppedSingleAnimation ->
        LocalizedStringSpec(R.string.core_avatar_health_stopped_single_animation)

    is AvatarHealthOutcome.StoppedSingleAnimationAndRevokedSource ->
        if (revokedSource) {
            LocalizedStringSpec(R.string.core_avatar_health_stopped_single_animation_revoked)
        } else {
            LocalizedStringSpec(R.string.core_avatar_health_stopped_single_animation)
        }

    is AvatarHealthOutcome.RefreshedAttachments ->
        LocalizedPluralSpec(R.plurals.core_avatar_health_refreshed_attachments, count)

    AvatarHealthOutcome.RequestedAppearanceUpdate ->
        LocalizedStringSpec(R.string.core_avatar_health_requested_appearance_update)

    AvatarHealthOutcome.FullAvatarResetComplete ->
        LocalizedStringSpec(R.string.core_avatar_health_full_reset_complete)
}

internal fun AvatarHealthOutcome.formatLocalized(context: Context): String = toSpec().resolve(context)

@Composable
internal fun AvatarHealthOutcome.formatLocalized(): String = toSpec().resolveComposable()

internal fun AvatarHealthActionResult.formatLocalized(context: Context): String = outcome.formatLocalized(context)

@Composable
internal fun AvatarHealthActionResult.formatLocalized(): String = outcome.formatLocalized()

private fun LinkValidationError.toSpec(): LocalizedStringSpec = when (this) {
    LinkValidationError.EMPTY_VALUE ->
        LocalizedStringSpec(R.string.core_contact_link_error_empty_value)

    LinkValidationError.INVALID_TELEGRAM_USERNAME ->
        LocalizedStringSpec(R.string.core_contact_link_error_invalid_telegram)

    LinkValidationError.INVALID_DISCORD_IDENTIFIER ->
        LocalizedStringSpec(R.string.core_contact_link_error_invalid_discord)

    LinkValidationError.INVALID_WEB_ADDRESS ->
        LocalizedStringSpec(R.string.core_contact_link_error_invalid_web_address)

    LinkValidationError.UNSUPPORTED_WEB_SCHEME ->
        LocalizedStringSpec(R.string.core_contact_link_error_unsupported_web_scheme)

    LinkValidationError.URL_CREDENTIALS_NOT_ALLOWED ->
        LocalizedStringSpec(R.string.core_contact_link_error_url_credentials_not_allowed)
}

internal fun LinkValidationError.formatLocalized(context: Context): String = toSpec().resolve(context)

@Composable
internal fun LinkValidationError.formatLocalized(): String = toSpec().resolveComposable()

internal fun LinkResult.Error.formatLocalized(context: Context): String = error.formatLocalized(context)

@Composable
internal fun LinkResult.Error.formatLocalized(): String = error.formatLocalized()

internal fun SaveOutfitResult.Failed.formatLocalized(context: Context): String = failureReason.formatLocalized(context)

@Composable
internal fun SaveOutfitResult.Failed.formatLocalized(): String = failureReason.formatLocalized()

internal fun SaveOutfitResult.Failed.toUiText(): UiText = failureReason.toSpec().toUiText()

private fun InvalidObjectSaleReason.toSpec(): LocalizedStringSpec = when (this) {
    InvalidObjectSaleReason.NOT_VALIDLY_LISTED_FOR_SALE ->
        LocalizedStringSpec(R.string.core_buy_object_invalid_sale)
}

internal fun InvalidObjectSaleReason.formatLocalized(context: Context): String = toSpec().resolve(context)

@Composable
internal fun InvalidObjectSaleReason.formatLocalized(): String = toSpec().resolveComposable()

internal fun BuyObjectResult.InvalidSale.formatLocalized(context: Context): String = saleReason.formatLocalized(context)

@Composable
internal fun BuyObjectResult.InvalidSale.formatLocalized(): String = saleReason.formatLocalized()
