package app.linkpoint.viewer.ui

import android.content.ClipData
import android.content.ClipDescription
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddBox
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.mimeTypes
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ChatDraftKey
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpointLook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Indicates whether the current UI hierarchy is rendered inside the adaptive split cockpit
 * alongside the live 3D viewport, enabling cross-pane inventory drag-and-drop sources.
 */
val LocalCockpitDragEnabled = compositionLocalOf { false }

/**
 * Typed drag-and-drop payload carried across `AdaptiveSplitCockpit` panes between
 * `InventoryScreen`, `WorldScreen`, and `ChatScreen`.
 */
data class InventoryDragPayload(
    val itemId: UUID,
    val assetType: Int,
    val name: String,
) {
    /** Serialize into a versioned wire token suitable for [ClipData]. */
    fun encode(): String = "$PAYLOAD_PREFIX|$itemId|$assetType|$name"

    /** Build an Android [ClipData] using Linkpoint's typed inventory MIME type. */
    fun toClipData(): ClipData {
        val description = ClipDescription(name, arrayOf(MIME_TYPE_INVENTORY_ITEM))
        return ClipData(description, ClipData.Item(encode()))
    }

    /** Build a Compose [DragAndDropTransferData] carrying both [ClipData] and `localState` for live hover previews. */
    fun toTransferData(): DragAndDropTransferData = DragAndDropTransferData(
        clipData = toClipData(),
        localState = this,
        flags = 0,
    )

    companion object {
        const val MIME_TYPE_INVENTORY_ITEM: String = "application/vnd.linkpoint.inventory-item"
        private const val PAYLOAD_PREFIX: String = "linkpoint-inv-v1"

        fun fromItem(item: InventoryItem, inv: InventoryState): InventoryDragPayload = InventoryDragPayload(
            itemId = item.id,
            assetType = inv.effectiveAssetType(item),
            name = item.name,
        )

        fun decode(raw: String?): InventoryDragPayload? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split('|', limit = 4)
            if (parts.size != 4 || parts[0] != PAYLOAD_PREFIX) return null
            val id = runCatching { UUID.fromString(parts[1]) }.getOrNull() ?: return null
            val assetType = parts[2].toIntOrNull() ?: return null
            val name = parts[3]
            return InventoryDragPayload(itemId = id, assetType = assetType, name = name)
        }

        fun fromClipData(clipData: ClipData?): InventoryDragPayload? {
            if (clipData == null || clipData.itemCount <= 0) return null
            val text = clipData.getItemAt(0)?.text?.toString()
            return decode(text)
        }

        fun hasInventoryMimeType(event: DragAndDropEvent): Boolean = MIME_TYPE_INVENTORY_ITEM in event.mimeTypes()

        fun fromDragEvent(event: DragAndDropEvent): InventoryDragPayload? {
            val androidEvent = event.toAndroidDragEvent()
            val fromClip = fromClipData(androidEvent.clipData)
            if (fromClip != null) return fromClip
            return androidEvent.localState as? InventoryDragPayload
        }
    }
}

/** Resolved action when dragging or dropping an inventory item onto `WorldScreen`. */
sealed interface WorldDropAction {
    val label: UiText

    data class RezObject(
        val item: InventoryItem,
        override val label: UiText,
        val targetPosition: Vec3? = null,
        val rayTargetId: UUID? = null,
    ) : WorldDropAction

    data class ApplyTexture(
        val item: InventoryItem,
        val textureAssetId: UUID,
        val targetLocalId: Long,
        val targetName: UiText,
        val faceIndex: Int,
        override val label: UiText,
    ) : WorldDropAction

    data class WearItem(
        val item: InventoryItem,
        override val label: UiText,
    ) : WorldDropAction

    data class Rejected(
        val reason: UiText,
    ) : WorldDropAction {
        override val label: UiText get() = reason
    }
}

/** Resolved action when dragging or dropping an inventory item onto `ChatScreen` or the Chat tab. */
sealed interface ChatDropAction {
    val label: UiText

    data class InsertLandmarkSlurl(
        val item: InventoryItem,
        override val label: UiText,
    ) : ChatDropAction

    data class ShareItemWithImRecipient(
        val item: InventoryItem,
        val recipientId: UUID,
        val recipientName: String,
        val requiresNoCopyConfirm: Boolean,
        override val label: UiText,
    ) : ChatDropAction

    data class Rejected(
        val reason: UiText,
    ) : ChatDropAction {
        override val label: UiText get() = reason
    }
}

/** Outcome of confirming a chat drag-and-drop inventory share action. */
internal data class ChatDropShareOutcome(
    val message: String,
    val isError: Boolean,
)

/**
 * Pure, JVM-testable drop-action router for cross-pane cockpit drag-and-drop.
 * Enforces RLVa restrictions, Second Life object modify permissions, and inventory share rules.
 */
internal object CockpitDropRouter {

    /** Bounded wait for simulator `ObjectProperties` when dropping a texture onto an uninspected prim. */
    const val OBJECT_PROPERTIES_DROP_WAIT_MS: Long = 2_500L

    /** Feedback shown when simulator `ObjectProperties` do not arrive before [OBJECT_PROPERTIES_DROP_WAIT_MS]. */
    const val OBJECT_PROPERTIES_TIMEOUT_REASON: String =
        "Timed out checking prim permissions. Try dropping again."

    /**
     * Returns cached [ObjectPropertiesInfo] for [targetId] if already present in [objectProperties],
     * otherwise invokes [requestProperties] and awaits [targetId] in [objectProperties] up to
     * [timeoutMs]. Returns `null` if [timeoutMs] elapses before properties arrive.
     */
    suspend fun awaitObjectPropertiesForDrop(
        targetId: UUID,
        objectProperties: StateFlow<Map<UUID, ObjectPropertiesInfo>>,
        requestProperties: () -> Unit,
        timeoutMs: Long = OBJECT_PROPERTIES_DROP_WAIT_MS,
    ): ObjectPropertiesInfo? {
        objectProperties.value[targetId]?.let { return it }
        requestProperties()
        objectProperties.value[targetId]?.let { return it }
        return withTimeoutOrNull(timeoutMs) {
            objectProperties.first { it.containsKey(targetId) }[targetId]
        }
    }

    fun resolveWorldDropAction(
        payload: InventoryDragPayload,
        inv: InventoryState,
        isConnected: Boolean,
        hit: PickHit?,
        hitTargetName: String?,
        hitInspectInfo: ObjectPropertiesInfo?,
        selfId: UUID?,
        activeGroupId: UUID?,
        rlvaEnabled: Boolean,
        rlvaAllowsRez: Boolean = true,
        rlvaAllowsEdit: Boolean = true,
        rlvaAllowsAddOutfit: Boolean = true,
        rlvaAllowsAddAttach: Boolean = true,
        terrainPoint: Vec3? = null,
    ): WorldDropAction {
        if (!isConnected) {
            return WorldDropAction.Rejected(UiText.StringResource(R.string.world_drop_err_reconnect_world))
        }
        val item = inv.findItem(payload.itemId)
            ?: return WorldDropAction.Rejected(UiText.StringResource(R.string.world_drop_err_item_missing, payload.name))
        val resolved = inv.resolveItem(item)
        if (inv.isItemInTrash(item) || inv.isItemInTrash(resolved)) {
            return WorldDropAction.Rejected(UiText.StringResource(R.string.world_drop_err_restore_from_trash, item.name))
        }

        val effectiveType = inv.effectiveAssetType(item)
        return when (effectiveType) {
            InventoryActionLogic.ASSET_CLOTHING,
            InventoryActionLogic.ASSET_BODY_PART,
            -> {
                if (rlvaEnabled && !rlvaAllowsAddOutfit) {
                    WorldDropAction.Rejected(UiText.StringResource(R.string.world_drop_err_rlva_outfit))
                } else {
                    WorldDropAction.WearItem(
                        item = item,
                        label = UiText.StringResource(R.string.world_drop_action_wear, item.name),
                    )
                }
            }

            InventoryActionLogic.ASSET_OBJECT,
            InventoryActionLogic.ASSET_MESH,
            -> {
                val droppedOnSelfAvatar = hit != null && hit.isAvatar &&
                    selfId != null && (hit.fullId == selfId || hit.obj.fullId == selfId)
                if (droppedOnSelfAvatar) {
                    if (rlvaEnabled && !rlvaAllowsAddAttach) {
                        WorldDropAction.Rejected(UiText.StringResource(R.string.world_drop_err_rlva_attach))
                    } else {
                        WorldDropAction.WearItem(
                            item = item,
                            label = UiText.StringResource(R.string.world_drop_action_attach, item.name),
                        )
                    }
                } else if (rlvaEnabled && !rlvaAllowsRez) {
                    WorldDropAction.Rejected(UiText.StringResource(R.string.world_drop_err_rlva_rez))
                } else {
                    val targetPosition = hit?.worldPoint ?: terrainPoint
                    val rayTargetId = if (hit != null && !hit.isAvatar) {
                        (hit.fullId ?: hit.obj.fullId)?.takeUnless { it == UUID(0L, 0L) }
                    } else {
                        null
                    }
                    WorldDropAction.RezObject(
                        item = item,
                        label = UiText.StringResource(R.string.world_drop_action_rez, item.name),
                        targetPosition = targetPosition,
                        rayTargetId = rayTargetId,
                    )
                }
            }

            InventoryActionLogic.ASSET_TEXTURE -> {
                if (rlvaEnabled && !rlvaAllowsEdit) {
                    return WorldDropAction.Rejected(UiText.StringResource(R.string.world_drop_err_rlva_edit))
                }
                if (hit == null || hit.isAvatar) {
                    return WorldDropAction.Rejected(UiText.StringResource(R.string.world_drop_err_drop_texture_prim))
                }
                if (hitInspectInfo == null) {
                    return WorldDropAction.Rejected(UiText.StringResource(R.string.world_drop_err_checking_permissions))
                }
                val canModify = BuildStudioFeaturesLogic.canModifyObject(
                    inspectInfo = hitInspectInfo,
                    agentId = selfId,
                    activeGroupId = activeGroupId,
                )
                if (!canModify) {
                    return WorldDropAction.Rejected(UiText.StringResource(R.string.world_drop_err_prim_not_modifiable))
                }
                val assetId = resolved.assetId ?: item.assetId
                if (assetId == null || assetId == UUID(0L, 0L)) {
                    return WorldDropAction.Rejected(UiText.StringResource(R.string.world_drop_err_texture_uuid_unavailable))
                }
                val targetName: UiText = hitTargetName?.takeIf { it.isNotBlank() }?.let { UiText.DynamicString(it) }
                    ?: UiText.StringResource(R.string.world_object_fallback_name, hit.obj.localId)
                val label = if (hit.faceIndex >= 0) {
                    UiText.StringResource(
                        R.string.world_drop_action_apply_texture_face,
                        item.name,
                        targetName,
                        hit.faceIndex,
                    )
                } else {
                    UiText.StringResource(
                        R.string.world_drop_action_apply_texture,
                        item.name,
                        targetName,
                    )
                }
                WorldDropAction.ApplyTexture(
                    item = item,
                    textureAssetId = assetId,
                    targetLocalId = hit.obj.localId,
                    targetName = targetName,
                    faceIndex = hit.faceIndex,
                    label = label,
                )
            }

            else -> WorldDropAction.Rejected(UiText.StringResource(R.string.world_drop_err_unsupported_type))
        }
    }

    /** Shared drop/confirm feedback when RLVa forbids inventory sharing. */
    val RLVA_SHARE_RESTRICTED_REASON: UiText = UiText.StringResource(R.string.world_drop_err_rlva_share)

    /**
     * RLVa gate for inventory sharing, consulted at chat-drop evaluation
     * and again when the share confirm dialog is accepted, so a `share`
     * restriction arriving while the dialog is up still blocks the send.
     * Disabled RLVa never blocks.
     */
    fun isShareBlockedByRlva(rlvaEnabled: Boolean, rlvaAllowsShare: Boolean): Boolean = rlvaEnabled && !rlvaAllowsShare

    /**
     * Executes the confirmed chat drag-and-drop inventory share action inside a `try/catch`
     * so runtime failures from `ViewerSession.shareInventoryItem` (such as disconnect or
     * ineligible-item exceptions) surface actionable error feedback instead of crashing.
     *
     * Rethrows [CancellationException], preserves the defensive [Messages.NULL_UUID] check,
     * and falls back to [shareFailedMessage] when an exception has a null or blank message.
     */
    fun executeConfirmedShare(
        successMessage: String,
        shareFailedMessage: String,
        share: () -> UUID,
    ): ChatDropShareOutcome = try {
        val ok = share() != Messages.NULL_UUID
        ChatDropShareOutcome(
            message = if (ok) successMessage else shareFailedMessage,
            isError = !ok,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ChatDropShareOutcome(
            message = e.message?.takeIf { it.isNotBlank() } ?: shareFailedMessage,
            isError = true,
        )
    }

    fun resolveChatDropAction(
        payload: InventoryDragPayload,
        inv: InventoryState,
        isConnected: Boolean,
        activeImRecipient: Pair<UUID, String>?,
        selfId: UUID?,
        rlvaEnabled: Boolean,
        rlvaAllowsShare: Boolean,
        resolveShareBlockedReason: (InventoryShareBlockedReason) -> UiText = { UiText.StringResource(it.messageResId) },
    ): ChatDropAction {
        val item = inv.findItem(payload.itemId)
            ?: return ChatDropAction.Rejected(UiText.StringResource(R.string.world_drop_err_item_missing, payload.name))
        val effectiveType = inv.effectiveAssetType(item)
        if (effectiveType == InventoryActionLogic.ASSET_LANDMARK) {
            return ChatDropAction.InsertLandmarkSlurl(
                item = item,
                label = UiText.StringResource(R.string.world_drop_action_insert_slurl, item.name),
            )
        }
        if (!isConnected) {
            return ChatDropAction.Rejected(UiText.StringResource(R.string.world_drop_err_reconnect_share))
        }
        if (isShareBlockedByRlva(rlvaEnabled, rlvaAllowsShare)) {
            return ChatDropAction.Rejected(RLVA_SHARE_RESTRICTED_REASON)
        }
        val recipient = activeImRecipient
            ?: return ChatDropAction.Rejected(UiText.StringResource(R.string.world_drop_err_open_im_to_share, item.name))
        if (!InventorySharePickerLogic.canOpenForRecipient(isConnected = true, recipientId = recipient.first, selfId = selfId)) {
            return ChatDropAction.Rejected(UiText.StringResource(R.string.world_drop_err_select_other_resident, item.name))
        }
        val eval = InventorySharePickerLogic.evaluateItem(inv, item)
        if (!eval.canShare) {
            val reason = eval.blockedReason?.let(resolveShareBlockedReason)
                ?: UiText.StringResource(R.string.inventory_share_blocked_item_generic)
            return ChatDropAction.Rejected(reason)
        }
        val recipientName = recipient.second.ifBlank { "" }
        val recipientLabel: UiText = if (recipientName.isNotEmpty()) {
            UiText.DynamicString(recipientName)
        } else {
            UiText.StringResource(R.string.world_minimap_resident_fallback)
        }
        return ChatDropAction.ShareItemWithImRecipient(
            item = item,
            recipientId = recipient.first,
            recipientName = recipientName,
            requiresNoCopyConfirm = eval.requiresNoCopyConfirm,
            label = UiText.StringResource(R.string.world_drop_action_share_with, item.name, recipientLabel),
        )
    }

    /** Appends [slurl] to [existingDraft] with clean whitespace separation. */
    fun appendSlurlToDraft(existingDraft: String, slurl: String): String {
        val cleanSlurl = slurl.trim()
        if (cleanSlurl.isEmpty()) return existingDraft
        val trimmed = existingDraft.trimEnd()
        return if (trimmed.isEmpty()) {
            cleanSlurl
        } else {
            "$trimmed $cleanSlurl"
        }
    }

    /**
     * Resolves the active [ChatDraftKey] for the currently visible chat sub-view and open thread.
     * Falls back to [ChatDraftKey.Local] when no thread is open in the active sub-view.
     */
    fun resolveActiveChatDraftKey(
        activeSubView: String,
        openImRecipient: Pair<UUID, String>?,
        openConferenceId: UUID?,
        openGroupId: UUID?,
    ): ChatDraftKey = when (activeSubView) {
        "im" -> when {
            openConferenceId != null -> ChatDraftKey.Conference(openConferenceId)
            openImRecipient != null -> ChatDraftKey.Im(openImRecipient.first)
            else -> ChatDraftKey.Local
        }

        "group" -> if (openGroupId != null) ChatDraftKey.Group(openGroupId) else ChatDraftKey.Local

        else -> ChatDraftKey.Local
    }

    /**
     * Returns the active 1-to-1 IM recipient eligible for drag-and-drop inventory sharing,
     * scoped strictly to the `"im"` sub-view with no active conference session.
     */
    fun resolveActiveImRecipientForDrop(
        activeSubView: String,
        openImRecipient: Pair<UUID, String>?,
        openConferenceId: UUID?,
    ): Pair<UUID, String>? = if (activeSubView == "im" && openConferenceId == null) {
        openImRecipient
    } else {
        null
    }

    /**
     * Converts root-window `DragEvent` coordinates into viewport-local coordinates by subtracting
     * the viewport container's root origin recorded via `LayoutCoordinates.positionInRoot()`.
     */
    fun toViewportLocalCoordinates(
        rootX: Float,
        rootY: Float,
        viewportOriginX: Float,
        viewportOriginY: Float,
    ): Pair<Float, Float> = (rootX - viewportOriginX) to (rootY - viewportOriginY)

    /**
     * Resolves terrain occlusion between a picked scene object ([picked]) and a heightmap hit
     * ([terrainPoint]) along the same drop ray from [eyePosition].
     *
     * Matching `SharedViewportPickCoordinator.dispatchViewportDoubleTap`, ties favor the object
     * hit (`objectDist <= terrainDist`); when [terrainPoint] is strictly closer to [eyePosition]
     * than [picked], [picked] is discarded in favor of [terrainPoint].
     */
    fun resolveOccludedWorldDropTarget(
        picked: PickHit?,
        terrainPoint: Vec3?,
        eyePosition: Vec3,
    ): Pair<PickHit?, Vec3?> {
        if (picked == null || terrainPoint == null) {
            return picked to terrainPoint
        }
        val objPoint = picked.worldPoint
        if (!eyePosition.x.isFinite() || !eyePosition.y.isFinite() || !eyePosition.z.isFinite() ||
            !terrainPoint.x.isFinite() || !terrainPoint.y.isFinite() || !terrainPoint.z.isFinite() ||
            !objPoint.x.isFinite() || !objPoint.y.isFinite() || !objPoint.z.isFinite()
        ) {
            return picked to terrainPoint
        }
        val objDx = (objPoint.x - eyePosition.x).toDouble()
        val objDy = (objPoint.y - eyePosition.y).toDouble()
        val objDz = (objPoint.z - eyePosition.z).toDouble()
        val objDistSq = objDx * objDx + objDy * objDy + objDz * objDz

        val terDx = (terrainPoint.x - eyePosition.x).toDouble()
        val terDy = (terrainPoint.y - eyePosition.y).toDouble()
        val terDz = (terrainPoint.z - eyePosition.z).toDouble()
        val terDistSq = terDx * terDx + terDy * terDy + terDz * terDz

        return if (terDistSq < objDistSq) {
            null to terrainPoint
        } else {
            picked to terrainPoint
        }
    }
}

/**
 * Lightweight visual drop-zone feedback overlay rendered on `WorldScreen` and `ChatScreen`
 * during an active cross-pane inventory drag.
 */
@Composable
internal fun CockpitDropZoneOverlay(
    accepted: Boolean,
    label: String,
    icon: ImageVector,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val accentColor = if (accepted) cs.primary else cs.error
    val containerColor = if (accepted) {
        cs.primaryContainer.copy(alpha = 0.94f) // guardrail-allow-container-alpha: near-opaque HUD overlay chrome
    } else {
        cs.errorContainer.copy(alpha = 0.94f) // guardrail-allow-container-alpha: near-opaque HUD overlay chrome
    }
    val contentColor = if (accepted) cs.onPrimaryContainer else cs.onErrorContainer

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(accentColor.copy(alpha = if (accepted) 0.10f else 0.08f))
            .border(
                width = 2.dp,
                color = accentColor.copy(alpha = 0.85f),
                shape = look.panelShape,
            )
            .testTag(testTag),
        contentAlignment = Alignment.TopCenter,
    ) {
        Surface(
            shape = look.chipShape,
            color = containerColor,
            contentColor = contentColor,
            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.7f)),
            shadowElevation = 6.dp,
            modifier = Modifier
                .padding(top = 16.dp, start = 16.dp, end = 16.dp)
                .testTag("${testTag}_chip"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (accepted) icon else Icons.Filled.Block,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal fun WorldDropAction.overlayIcon(): ImageVector = when (this) {
    is WorldDropAction.RezObject -> Icons.Filled.AddBox
    is WorldDropAction.ApplyTexture -> Icons.Filled.Image
    is WorldDropAction.WearItem -> Icons.Filled.Checkroom
    is WorldDropAction.Rejected -> Icons.Filled.Block
}

internal fun ChatDropAction.overlayIcon(): ImageVector = when (this) {
    is ChatDropAction.InsertLandmarkSlurl -> Icons.Filled.Place
    is ChatDropAction.ShareItemWithImRecipient -> Icons.Filled.Share
    is ChatDropAction.Rejected -> Icons.Filled.Block
}
