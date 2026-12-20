package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.AttachmentPoints
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.scene.AvatarAppearanceResolver
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.MaterialFetcher
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.opaqueContainerColors
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@Composable
internal fun SaveOutfitDialogHost(
    visible: Boolean,
    host: ViewerHost,
    candidateThumbnail: Bitmap?,
    scope: CoroutineScope,
    onDismiss: () -> Unit,
    onStatus: (OutfitStatusMessage) -> Unit,
) {
    if (!visible) return
    val context = LocalContext.current
    val pendingThumb = candidateThumbnail
    SaveOutfitDialog(
        host = host,
        candidateThumbnail = pendingThumb,
        onDismiss = onDismiss,
        onSave = { outfitName, saveThumb ->
            onDismiss()
            scope.launch {
                try {
                    val result = host.session.saveCurrentOutfitResult(outfitName)
                    val savedFolderId = extractSavedOutfitFolderId(result)
                    if (savedFolderId != null) {
                        withContext(Dispatchers.IO) {
                            if (saveThumb && pendingThumb != null) {
                                val _ = host.saveOutfitThumbnail(savedFolderId, pendingThumb)
                            }
                            val _ = host.captureOutfitAppearanceSnapshot(savedFolderId)
                        }
                    }
                    onStatus(
                        OutfitStatusMessage(
                            text = InventoryActionLogic.formatSaveOutfitResult(result).asString(context),
                            isError = !result.isSuccess,
                        ),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatus(
                        OutfitStatusMessage(
                            text = e.message?.takeIf { it.isNotBlank() }
                                ?: context.getString(R.string.settings_outfits_save_failed),
                            isError = true,
                        ),
                    )
                }
            }
        },
    )
}

@Composable
fun SaveOutfitDialog(
    host: ViewerHost,
    onDismiss: () -> Unit,
    onSave: (name: String, saveThumbnail: Boolean) -> Unit,
    candidateThumbnail: Bitmap? = null,
) {
    val cs = MaterialTheme.colorScheme
    var name by remember { mutableStateOf("") }
    var saveThumbnail by remember(candidateThumbnail != null) { mutableStateOf(candidateThumbnail != null) }
    val imageBitmap = remember(candidateThumbnail) {
        candidateThumbnail?.takeIf { !it.isRecycled }?.asImageBitmap()
    }
    ThemedDialog(
        title = stringResource(R.string.settings_outfit_bom_dialogs_save_current_outfit),
        onDismissRequest = onDismiss,
        confirmButton = {
            ThemedButton(
                enabled = name.trim().isNotEmpty(),
                onClick = { onSave(name.trim(), saveThumbnail && imageBitmap != null) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("save_outfit_confirm"),
            ) { Text(stringResource(R.string.settings_outfit_bom_dialogs_save_outfit)) }
        },
        dismissButton = {
            ThemedButton(onClick = onDismiss, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.settings_cache_settings_cancel)) }
        },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 160.dp)
                .aspectRatio(4f / 3f)
                .clip(MaterialTheme.shapes.medium)
                .background(cs.surfaceContainerHigh)
                .testTag("save_outfit_thumbnail_preview"),
            contentAlignment = Alignment.Center,
        ) {
            if (imageBitmap != null) {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = stringResource(R.string.outfits_save_thumbnail_preview_cd),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(12.dp).testTag("save_outfit_thumbnail_fallback"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Checkroom,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(28.dp),
                    )
                    Text(
                        text = stringResource(R.string.outfits_save_thumbnail_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
        }
        ThemedSwitchRow(
            title = stringResource(R.string.outfits_save_thumbnail_toggle),
            checked = saveThumbnail && imageBitmap != null,
            enabled = imageBitmap != null,
            onCheckedChange = { saveThumbnail = it },
            modifier = Modifier.testTag("save_outfit_thumbnail_toggle"),
        )
        Text(
            stringResource(R.string.settings_outfit_bom_dialogs_links_all_currently_worn_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ThemedTextField(
            value = name,
            onValueChange = { name = it.take(63) },
            label = { Text(stringResource(R.string.settings_outfit_bom_dialogs_outfit_name)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .worldTextInputFocus(host.worldInput)
                .testTag("save_outfit_name_input"),
        )
    }
}

@Composable
fun RenameOutfitDialog(
    host: ViewerHost,
    initialName: String,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
    confirmEnabled: Boolean = true,
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    ThemedDialog(
        title = stringResource(R.string.settings_outfit_bom_dialogs_rename_outfit),
        onDismissRequest = onDismiss,
        confirmButton = {
            ThemedButton(
                enabled = confirmEnabled && name.trim().isNotEmpty(),
                onClick = {
                    val trimmed = name.trim()
                    if (confirmEnabled && trimmed.isNotEmpty()) {
                        onRename(trimmed)
                    }
                },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("rename_outfit_confirm"),
            ) { Text(stringResource(R.string.settings_outfit_bom_dialogs_rename)) }
        },
        dismissButton = {
            ThemedButton(onClick = onDismiss, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.settings_cache_settings_cancel)) }
        },
    ) {
        ThemedTextField(
            value = name,
            onValueChange = { name = it.take(63) },
            label = { Text(stringResource(R.string.settings_outfit_bom_dialogs_outfit_name)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .worldTextInputFocus(host.worldInput)
                .testTag("rename_outfit_name_input"),
        )
    }
}

/**
 * Shared attachment-point picker dialog with an Add vs Replace mode toggle.
 * When Add is selected, encodes the attachment point with the `0x80` add flag (`ptId or 0x80`).
 */
@Composable
fun AttachmentPointPickerDialog(
    itemName: String,
    onDismiss: () -> Unit,
    onSelect: (encodedAttachmentPt: Int, pointName: String, add: Boolean) -> Unit,
) {
    var addMode by remember { mutableStateOf(true) }
    ThemedDialog(
        title = stringResource(R.string.social_outfit_attach_item_title, itemName),
        onDismissRequest = onDismiss,
        scrollableBody = false,
        confirmButton = {
            ThemedButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                variant = ThemedButtonVariant.TEXT,
            ) { Text(stringResource(R.string.settings_cache_settings_cancel)) }
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedHudChip(
                label = stringResource(R.string.world_outfit_lookbook_add),
                selected = addMode,
                role = Role.RadioButton,
                onClick = { addMode = true },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("attach_picker_mode_add"),
            )
            ThemedHudChip(
                label = stringResource(R.string.world_outfit_replace_chip),
                selected = !addMode,
                role = Role.RadioButton,
                onClick = { addMode = false },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("attach_picker_mode_replace"),
            )
        }
        Text(
            text = stringResource(
                if (addMode) {
                    R.string.settings_outfit_bom_adds_alongside
                } else {
                    R.string.settings_outfit_bom_replaces_existing
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LazyColumn(modifier = Modifier.height(300.dp)) {
            items(AttachmentPoints.ALL, key = { it.first }) { (ptId, ptName) ->
                SafeListItem(
                    headlineContent = { Text(ptName) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .audioClickable(role = Role.Button) {
                            val encoded = InventoryActionLogic.encodeAttachmentPoint(ptId, add = addMode)
                            onSelect(encoded, ptName, addMode)
                        }
                        .testTag("attach_picker_point_$ptId"),
                )
            }
        }
    }
}

@Composable
fun SaveShapeAsDialog(
    host: ViewerHost,
    initialName: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by remember(initialName) { mutableStateOf(initialName.take(63)) }
    ThemedDialog(
        title = stringResource(R.string.settings_outfit_bom_dialogs_save_shape_title),
        onDismissRequest = onDismiss,
        confirmButton = {
            ThemedButton(
                enabled = name.trim().isNotEmpty(),
                onClick = { onSave(name.trim()) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("save_shape_confirm"),
            ) { Text(stringResource(R.string.settings_outfit_bom_dialogs_save_and_wear_shape)) }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                variant = ThemedButtonVariant.TEXT,
            ) { Text(stringResource(R.string.settings_cache_settings_cancel)) }
        },
    ) {
        Text(
            stringResource(R.string.settings_outfit_bom_dialogs_save_shape_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ThemedTextField(
            value = name,
            onValueChange = { name = it.take(63) },
            label = { Text(stringResource(R.string.settings_outfit_bom_dialogs_shape_name)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .worldTextInputFocus(host.worldInput)
                .testTag("save_shape_name_input"),
        )
    }
}

internal data class WornWearableSummaryEntry(
    val itemId: UUID,
    val slot: WearableType?,
)

/**
 * Shared appearance sync / rebake status banner displayed inside `outfits_header` (always
 * visible even when diagnostics are collapsed) and optionally inside [BomWearablesStatusCard].
 */
@Composable
internal fun AppearanceSyncStatusBanner(
    syncState: AppearanceSyncState,
    onRebake: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    when (syncState) {
        is AppearanceSyncState.Idle -> Unit

        is AppearanceSyncState.Uploading, is AppearanceSyncState.Baking -> {
            val statusMessage = syncState.formatLocalized()
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.surfaceContainer,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
                modifier = modifier.fillMaxWidth().testTag("bom_rebake_progress_banner"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .linkpointPoliteStatus(statusMessage, mergeDescendants = true),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CrystalLoader(modifier = Modifier.size(16.dp), variant = CrystalLoaderVariant.Inline)
                    Text(
                        text = if (syncState is AppearanceSyncState.Uploading) {
                            stringResource(R.string.settings_outfits_appearance_shape_uploading)
                        } else {
                            stringResource(R.string.settings_outfits_appearance_shape_baking)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.primary,
                    )
                }
            }
        }

        is AppearanceSyncState.Succeeded -> {
            val successMessage = syncState.formatLocalized()
            Row(
                modifier = modifier
                    .fillMaxWidth()
                    .linkpointPoliteStatus(successMessage, mergeDescendants = true)
                    .testTag("bom_rebake_success_banner"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Filled.CloudDone, contentDescription = null, modifier = Modifier.size(16.dp), tint = cs.primary)
                Text(
                    text = successMessage,
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.primary,
                )
            }
        }

        is AppearanceSyncState.Failed -> {
            val failedMessage = syncState.formatLocalized()
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.opaqueContainerColors(ContainerTone.ERROR).container,
                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.55f)),
                modifier = modifier.fillMaxWidth().testTag("bom_rebake_error_banner"),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Filled.ErrorOutline, contentDescription = null, modifier = Modifier.size(18.dp), tint = cs.error)
                    Text(
                        text = failedMessage,
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onErrorContainer,
                        modifier = Modifier.weight(1f).linkpointPoliteStatus(),
                    )
                    ThemedButton(
                        onClick = onRebake,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfits_rebake_retry_button"),
                        variant = ThemedButtonVariant.TEXT,
                    ) {
                        Text(stringResource(R.string.settings_outfits_appearance_retry))
                    }
                }
            }
        }
    }
}

/**
 * Resolve hidden classic avatar slots for [attachments] using both legacy `TextureEntry` faces
 * and glTF PBR `BASE_COLOR` textures / material overrides (matching `SharedAvatarPoseCoordinator`).
 */
internal fun resolveBomHiddenClassicSlots(
    attachments: List<SimObject>,
    scene: SceneStore,
    peekBaseColorMaterial: (UUID) -> UUID?,
): Set<Int> = AvatarAppearanceResolver.hiddenClassicSlots(
    attachments = attachments,
    baseColorResolver = { obj, faceIndex ->
        val matOverride = scene.overridesFor(obj.localId)?.get(faceIndex)
        matOverride?.textures?.getOrNull(TextureSlot.BASE_COLOR.ordinal)
            ?: obj.materialIds.getOrNull(faceIndex)
                ?.takeUnless { it == FaceAppearance.NULL_ID }
                ?.let(peekBaseColorMaterial)
    },
    hasPbrOverrides = { obj -> !scene.overridesFor(obj.localId).isNullOrEmpty() },
)

internal fun resolveBomHiddenClassicSlots(
    attachments: List<SimObject>,
    scene: SceneStore,
    materials: MaterialFetcher,
): Set<Int> = resolveBomHiddenClassicSlots(
    attachments = attachments,
    scene = scene,
    peekBaseColorMaterial = { id -> materials.peek(id)?.textures?.get(TextureSlot.BASE_COLOR) },
)

@Composable
fun BomWearablesStatusCard(
    host: ViewerHost,
    wornItems: List<InventoryItem>,
    onRebake: () -> Unit,
    modifier: Modifier = Modifier,
    showSyncBanner: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val inv by host.session.inventory.collectAsState()
    val liveWearables by host.session.wornWearables.collectAsState()
    val syncState by host.session.appearanceSyncState.collectAsState()
    val isSyncActive = syncState.isActive

    val selfId = host.session.selfId
    val appearanceRevision by host.session.scene.appearanceRevision.collectAsState()
    val structuralRevision by host.session.scene.structuralRevision.collectAsState()
    val materialRevision by host.materials.completionRevision.collectAsState()
    val selfAttachments = remember(selfId, structuralRevision, appearanceRevision) {
        val me = selfId?.let { host.session.scene.findByFullId(it) } ?: return@remember emptyList()
        host.session.scene.bodyAttachmentsOf(me.localId)
    }
    val hiddenClassicSlots = remember(selfAttachments, structuralRevision, materialRevision) {
        resolveBomHiddenClassicSlots(
            attachments = selfAttachments,
            scene = host.session.scene,
            materials = host.materials,
        )
    }
    val wearableEntries = remember(wornItems, inv, liveWearables) {
        val entries = ArrayList<WornWearableSummaryEntry>()
        val seenIds = HashSet<UUID>()
        for (item in wornItems) {
            if (!host.session.isWearableItem(item, inv)) continue
            val targetId = inv.linkTargetId(item)
            seenIds.add(item.id)
            seenIds.add(targetId)
            val slot = host.session.resolveWearableSlot(item, inv)
            entries.add(WornWearableSummaryEntry(item.id, slot))
        }
        for ((slot, layers) in liveWearables.entries.sortedBy { it.key.code }) {
            for (worn in layers) {
                if (seenIds.add(worn.itemId)) {
                    entries.add(WornWearableSummaryEntry(worn.itemId, slot))
                }
            }
        }
        entries
    }
    val bomCount = remember(wearableEntries) { wearableEntries.count { it.slot?.isBomLayer == true } }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Filled.Layers, contentDescription = null, modifier = Modifier.size(18.dp), tint = cs.primary)
                        Text(stringResource(R.string.settings_outfit_bom_dialogs_wearables_bakes_on_mesh), style = MaterialTheme.typography.titleSmall)
                    }
                    Text(
                        stringResource(R.string.settings_outfit_bom_dialogs_wearables_bom_layers_classic_slot, wearableEntries.size, bomCount, hiddenClassicSlots.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                ThemedButton(
                    onClick = onRebake,
                    enabled = !isSyncActive,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfits_rebake_button"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    if (isSyncActive) {
                        CrystalLoader(modifier = Modifier.size(16.dp), variant = CrystalLoaderVariant.Inline)
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.settings_outfit_bom_dialogs_rebaking))
                    } else {
                        Icon(Icons.Filled.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.settings_outfit_bom_dialogs_rebake))
                    }
                }
            }

            if (showSyncBanner) {
                AppearanceSyncStatusBanner(
                    syncState = syncState,
                    onRebake = onRebake,
                )
            }
        }
    }
}
