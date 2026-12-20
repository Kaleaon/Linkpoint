package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContactPage
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.inventory.NotecardEmbeddedItem
import app.linkpoint.core.inventory.NotecardParser
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AdaptiveSheetArchetype
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID
import app.linkpoint.core.tools.NotecardParser as ToolsNotecardParser

/** Per-attachment copy progress state in [NotecardReaderBottomSheet]. */
internal sealed interface NotecardAttachmentCopyState {
    data object Idle : NotecardAttachmentCopyState
    data object Copying : NotecardAttachmentCopyState
    data object Copied : NotecardAttachmentCopyState
    data class Failed(val message: String? = null) : NotecardAttachmentCopyState
}

/** Pure helper logic for mapping notecard embedded asset types to icons and localized labels. */
internal object NotecardReaderLogic {
    internal enum class DirectActionKind {
        TELEPORT,
        PREVIEW_TEXTURE,
        PREVIEW_SOUND,
        OPEN_NOTECARD,
    }

    /**
     * Resolves the direct action available for [item], or `null` when `assetId` is absent /
     * [Messages.NULL_UUID] or the asset type has no inline reader action.
     */
    fun directActionFor(item: NotecardEmbeddedItem): DirectActionKind? {
        val assetId = item.assetId ?: return null
        if (assetId == Messages.NULL_UUID) return null
        return when (item.assetType) {
            3 -> DirectActionKind.TELEPORT
            0 -> DirectActionKind.PREVIEW_TEXTURE
            1 -> DirectActionKind.PREVIEW_SOUND
            7 -> DirectActionKind.OPEN_NOTECARD
            else -> null
        }
    }

    @StringRes
    fun directActionLabelRes(kind: DirectActionKind): Int = when (kind) {
        DirectActionKind.TELEPORT -> R.string.notecard_action_teleport
        DirectActionKind.PREVIEW_TEXTURE -> R.string.notecard_action_preview
        DirectActionKind.PREVIEW_SOUND -> R.string.notecard_action_preview
        DirectActionKind.OPEN_NOTECARD -> R.string.notecard_action_open
    }

    fun iconForAssetType(assetType: Int): ImageVector = when (assetType) {
        0 -> Icons.Filled.Image
        1 -> Icons.Filled.MusicNote
        2 -> Icons.Filled.ContactPage
        3 -> Icons.Filled.Place
        5, 13 -> Icons.Filled.Checkroom
        6, 49 -> Icons.Filled.Inventory2
        7 -> Icons.Filled.Description
        8 -> Icons.Filled.Folder
        10, 11 -> Icons.Filled.Code
        20 -> Icons.Filled.Animation
        21 -> Icons.Filled.RecordVoiceOver
        56 -> Icons.Filled.WbSunny
        57 -> Icons.Filled.Palette
        else -> Icons.Filled.Inventory2
    }

    @StringRes
    fun typeLabelResForAssetType(assetType: Int): Int = when (assetType) {
        0 -> R.string.notecard_asset_type_texture
        1 -> R.string.notecard_asset_type_sound
        2 -> R.string.notecard_asset_type_calling_card
        3 -> R.string.notecard_asset_type_landmark
        5 -> R.string.notecard_asset_type_clothing
        6 -> R.string.notecard_asset_type_object
        7 -> R.string.notecard_asset_type_notecard
        8 -> R.string.notecard_asset_type_folder
        10, 11 -> R.string.notecard_asset_type_script
        13 -> R.string.notecard_asset_type_body_part
        20 -> R.string.notecard_asset_type_animation
        21 -> R.string.notecard_asset_type_gesture
        49 -> R.string.notecard_asset_type_mesh
        56 -> R.string.notecard_asset_type_settings
        57 -> R.string.notecard_asset_type_material
        else -> R.string.notecard_asset_type_item
    }
}

/**
 * Themed bottom sheet for reading a notecard's UTF-8 body text, inspecting and copying its
 * embedded inventory attachments, and launching embedded SLURL teleports.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NotecardReaderBottomSheet(
    notecardKey: Any,
    title: String,
    loading: Boolean,
    error: String?,
    body: String?,
    embeddedItems: List<NotecardEmbeddedItem>,
    canEdit: Boolean,
    onDismiss: () -> Unit,
    onRetryLoad: () -> Unit,
    onEdit: () -> Unit,
    onTeleportSlurl: (SlurlDestination) -> Unit,
    onCopyItem: suspend (NotecardEmbeddedItem) -> Unit,
    onTeleportLandmark: ((NotecardEmbeddedItem) -> Unit)? = null,
    onPreviewTexture: ((NotecardEmbeddedItem) -> Unit)? = null,
    onPreviewSound: ((NotecardEmbeddedItem) -> Unit)? = null,
    onOpenNotecard: ((NotecardEmbeddedItem) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val itemCopyStates = remember(notecardKey) {
        mutableStateMapOf<UUID, NotecardAttachmentCopyState>()
    }
    var copyingAll by remember(notecardKey) { mutableStateOf(false) }
    var statusMessage by remember(notecardKey) { mutableStateOf<String?>(null) }
    var statusIsError by remember(notecardKey) { mutableStateOf(false) }

    val allCopied = embeddedItems.isNotEmpty() && embeddedItems.all {
        itemCopyStates[it.itemId] is NotecardAttachmentCopyState.Copied
    }

    fun copySingle(item: NotecardEmbeddedItem) {
        val current = itemCopyStates[item.itemId]
        if (current is NotecardAttachmentCopyState.Copying || current is NotecardAttachmentCopyState.Copied) return
        scope.launch {
            itemCopyStates[item.itemId] = NotecardAttachmentCopyState.Copying
            statusIsError = false
            statusMessage = context.getString(R.string.notecard_copying_item)
            try {
                onCopyItem(item)
                itemCopyStates[item.itemId] = NotecardAttachmentCopyState.Copied
                statusIsError = false
                statusMessage = context.getString(R.string.notecard_copy_item_success, item.name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = e.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.notecard_copy_unknown_error)
                itemCopyStates[item.itemId] = NotecardAttachmentCopyState.Failed(reason)
                statusIsError = true
                statusMessage = context.getString(R.string.notecard_copy_item_failed, item.name, reason)
            }
        }
    }

    fun copyAllItems() {
        if (copyingAll || embeddedItems.isEmpty()) return
        scope.launch {
            copyingAll = true
            statusIsError = false
            statusMessage = context.getString(R.string.notecard_copy_all_copying)
            var succeeded = 0
            var failed = 0
            val pending = embeddedItems.filter { itemCopyStates[it.itemId] !is NotecardAttachmentCopyState.Copied }
            try {
                for (item in pending) {
                    itemCopyStates[item.itemId] = NotecardAttachmentCopyState.Copying
                    try {
                        onCopyItem(item)
                        itemCopyStates[item.itemId] = NotecardAttachmentCopyState.Copied
                        succeeded++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val reason = e.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.notecard_copy_unknown_error)
                        itemCopyStates[item.itemId] = NotecardAttachmentCopyState.Failed(reason)
                        failed++
                    }
                }
                when {
                    failed == 0 && succeeded > 0 -> {
                        statusIsError = false
                        statusMessage = context.resources.getQuantityString(
                            R.plurals.notecard_copy_all_success,
                            succeeded,
                            succeeded,
                        )
                    }

                    succeeded > 0 && failed > 0 -> {
                        statusIsError = true
                        statusMessage = context.resources.getQuantityString(
                            R.plurals.notecard_copy_all_partial,
                            pending.size,
                            succeeded,
                            pending.size,
                            failed,
                        )
                    }

                    failed > 0 -> {
                        statusIsError = true
                        statusMessage = context.getString(R.string.notecard_copy_all_failed)
                    }
                }
            } finally {
                copyingAll = false
            }
        }
    }

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        title = title,
        onClose = onDismiss,
        closeTestTag = "inventory_notecard_close_icon_button",
        closeContentDescription = stringResource(R.string.notecard_close_cd),
        scrollableBody = false,
        archetype = AdaptiveSheetArchetype.CONTENT_READER,
        modifier = Modifier.testTag("inventory_notecard_reader_modal"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 180.dp, max = 560.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
            ) {
                when {
                    loading -> {
                        LinkpointLoadingState(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            layout = LinkpointLoadingLayout.Block,
                            label = stringResource(R.string.notecard_loading),
                        )
                    }

                    error != null -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = error,
                                color = cs.error,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }

                    else -> {
                        val rawBody = body.orEmpty()
                        val attachmentFallbackLabel = stringResource(R.string.notecard_asset_type_item)
                        val displayBody = remember(rawBody, embeddedItems, attachmentFallbackLabel) {
                            NotecardParser.formatBodyForDisplay(rawBody, embeddedItems, attachmentFallbackLabel)
                        }
                        val embeddedSlurls = remember(rawBody) { ToolsNotecardParser.extractSlurls(rawBody) }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = displayBody.ifEmpty { stringResource(R.string.notecard_empty_body) },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (displayBody.isEmpty()) cs.onSurfaceVariant else cs.onSurface,
                                    modifier = Modifier.testTag("notecard_reader_body_text"),
                                )
                            }

                            if (embeddedItems.isNotEmpty()) {
                                HorizontalDivider(color = cs.outlineVariant)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = stringResource(R.string.notecard_embedded_items_header, embeddedItems.size),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = cs.onSurface,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("notecard_embedded_items_header"),
                                    )
                                    if (embeddedItems.size >= 2) {
                                        ThemedButton(
                                            onClick = { copyAllItems() },
                                            enabled = !copyingAll && !allCopied,
                                            variant = ThemedButtonVariant.OUTLINED,
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .testTag("notecard_copy_all_button"),
                                        ) {
                                            Text(
                                                text = stringResource(
                                                    if (copyingAll) {
                                                        R.string.notecard_copy_all_copying
                                                    } else {
                                                        R.string.notecard_copy_all
                                                    },
                                                ),
                                            )
                                        }
                                    }
                                }

                                statusMessage?.let { feedback ->
                                    Text(
                                        text = feedback,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (statusIsError) cs.error else cs.onSurfaceVariant,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .semantics { liveRegion = LiveRegionMode.Polite }
                                            .testTag("notecard_copy_status_banner"),
                                    )
                                }

                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    embeddedItems.forEachIndexed { index, item ->
                                        val copyState = itemCopyStates[item.itemId] ?: NotecardAttachmentCopyState.Idle
                                        val directAction = NotecardReaderLogic.directActionFor(item)
                                        val directHandler: (() -> Unit)? = when (directAction) {
                                            NotecardReaderLogic.DirectActionKind.TELEPORT ->
                                                onTeleportLandmark?.let { cb -> { cb(item) } }

                                            NotecardReaderLogic.DirectActionKind.PREVIEW_TEXTURE ->
                                                onPreviewTexture?.let { cb -> { cb(item) } }

                                            NotecardReaderLogic.DirectActionKind.PREVIEW_SOUND ->
                                                onPreviewSound?.let { cb -> { cb(item) } }

                                            NotecardReaderLogic.DirectActionKind.OPEN_NOTECARD ->
                                                onOpenNotecard?.let { cb -> { cb(item) } }

                                            null -> null
                                        }
                                        Surface(
                                            shape = look.cardShape,
                                            color = cs.surfaceContainerLow,
                                            border = BorderStroke(1.dp, cs.outlineVariant),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("notecard_attachment_row_$index"),
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(12.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Surface(
                                                        shape = look.cardShape,
                                                        color = cs.surfaceContainerHigh,
                                                        modifier = Modifier.size(40.dp),
                                                    ) {
                                                        Box(contentAlignment = Alignment.Center) {
                                                            Icon(
                                                                imageVector = NotecardReaderLogic.iconForAssetType(item.assetType),
                                                                contentDescription = null,
                                                                tint = cs.onSurfaceVariant,
                                                            )
                                                        }
                                                    }
                                                    Column(
                                                        modifier = Modifier.weight(1f),
                                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                                    ) {
                                                        Text(
                                                            text = item.name,
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            fontWeight = FontWeight.Medium,
                                                            color = cs.onSurface,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                        Text(
                                                            text = stringResource(NotecardReaderLogic.typeLabelResForAssetType(item.assetType)),
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = cs.onSurfaceVariant,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                    }
                                                }
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    if (directAction != null && directHandler != null) {
                                                        ThemedButton(
                                                            onClick = directHandler,
                                                            variant = ThemedButtonVariant.OUTLINED,
                                                            modifier = Modifier
                                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                                .testTag("notecard_attachment_direct_action_button_$index"),
                                                        ) {
                                                            Text(stringResource(NotecardReaderLogic.directActionLabelRes(directAction)))
                                                        }
                                                    }
                                                    when (copyState) {
                                                        NotecardAttachmentCopyState.Idle -> {
                                                            ThemedButton(
                                                                onClick = { copySingle(item) },
                                                                enabled = !copyingAll,
                                                                colors = ButtonDefaults.buttonColors(
                                                                    containerColor = cs.primaryContainer,
                                                                    contentColor = cs.onPrimaryContainer,
                                                                ),
                                                                modifier = Modifier
                                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                                    .testTag("notecard_attachment_copy_button_$index"),
                                                            ) {
                                                                Text(stringResource(R.string.notecard_copy_item))
                                                            }
                                                        }

                                                        NotecardAttachmentCopyState.Copying -> {
                                                            ThemedButton(
                                                                onClick = {},
                                                                enabled = false,
                                                                variant = ThemedButtonVariant.TONAL,
                                                                modifier = Modifier
                                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                                    .testTag("notecard_attachment_copy_button_$index"),
                                                            ) {
                                                                LinkpointLoadingState(
                                                                    layout = LinkpointLoadingLayout.Inline,
                                                                    size = 16.dp,
                                                                    label = stringResource(R.string.notecard_copying_item),
                                                                )
                                                                Spacer(Modifier.width(6.dp))
                                                                Text(stringResource(R.string.notecard_copying_item))
                                                            }
                                                        }

                                                        NotecardAttachmentCopyState.Copied -> {
                                                            ThemedButton(
                                                                onClick = {},
                                                                enabled = false,
                                                                colors = ButtonDefaults.buttonColors(
                                                                    containerColor = cs.secondaryContainer,
                                                                    contentColor = cs.onSecondaryContainer,
                                                                    disabledContainerColor = cs.secondaryContainer,
                                                                    disabledContentColor = cs.onSecondaryContainer,
                                                                ),
                                                                modifier = Modifier
                                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                                    .testTag("notecard_attachment_copy_button_$index"),
                                                            ) {
                                                                Icon(
                                                                    imageVector = Icons.Filled.Check,
                                                                    contentDescription = null,
                                                                    modifier = Modifier.size(18.dp),
                                                                )
                                                                Spacer(Modifier.width(6.dp))
                                                                Text(stringResource(R.string.notecard_copied_item))
                                                            }
                                                        }

                                                        is NotecardAttachmentCopyState.Failed -> {
                                                            ThemedButton(
                                                                onClick = { copySingle(item) },
                                                                enabled = !copyingAll,
                                                                colors = ButtonDefaults.buttonColors(
                                                                    containerColor = cs.errorContainer,
                                                                    contentColor = cs.onErrorContainer,
                                                                ),
                                                                modifier = Modifier
                                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                                    .testTag("notecard_attachment_copy_button_$index"),
                                                            ) {
                                                                Text(stringResource(R.string.notecard_copy_retry))
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (embeddedSlurls.isNotEmpty()) {
                                HorizontalDivider(color = cs.outlineVariant)
                                ThemedSectionTitle(stringResource(R.string.notecard_embedded_slurls_header))
                                for (dest in embeddedSlurls) {
                                    ThemedHudChip(
                                        label = stringResource(R.string.world_notecard_tp_chip, dest.toDisplayLabel()),
                                        icon = Icons.Filled.TravelExplore,
                                        active = true,
                                        onClick = { onTeleportSlurl(dest) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = cs.outlineVariant)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedButton(
                    onClick = onDismiss,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("inventory_notecard_close_button"),
                ) {
                    Text(stringResource(R.string.commerce_inventory_shopping_too_close))
                }
                if (error != null && !loading) {
                    ThemedButton(
                        onClick = onRetryLoad,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("inventory_notecard_retry_button"),
                    ) {
                        Text(stringResource(R.string.action_retry))
                    }
                } else if (!loading && body != null && canEdit) {
                    ThemedButton(
                        onClick = onEdit,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("inventory_notecard_edit_button"),
                    ) {
                        Icon(Icons.Filled.EditNote, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.social_info_edit))
                    }
                }
            }
        }
    }
}
