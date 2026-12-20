package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.R
import app.linkpoint.viewer.data.SnapshotJournalEntry
import app.linkpoint.viewer.data.SnapshotJournalStore
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.audioClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot

/**
 * Grouped World Map photo memory pin representing one or more geo-tagged snapshots in the same
 * region cell (`gridX`, `gridY`).
 */
@Immutable
internal data class WorldMapPhotoMemoryPin(
    val gridX: Int,
    val gridY: Int,
    val regionName: String,
    val representativeX: Int,
    val representativeY: Int,
    val representativeZ: Int,
    val entries: List<SnapshotJournalEntry>,
) {
    val regionHandle: Long
        get() = ((gridX.toLong() * 256L) shl 32) or ((gridY.toLong() * 256L) and 0xFFFFFFFFL)
}

internal object WorldMapPhotoMemoryLogic {
    /**
     * Groups geo-tagged [entries] by `(gridX, gridY)` into a single badge pin per region,
     * preserving newest-first ordering inside each group.
     */
    fun groupByRegion(entries: List<SnapshotJournalEntry>): List<WorldMapPhotoMemoryPin> {
        val grouped = LinkedHashMap<Pair<Int, Int>, MutableList<SnapshotJournalEntry>>()
        for (entry in entries) {
            val gx = entry.gridX ?: continue
            val gy = entry.gridY ?: continue
            if (entry.regionName.isNullOrBlank()) continue
            val list = grouped.getOrPut(gx to gy) { ArrayList() }
            list += entry
        }
        return grouped.map { (coords, items) ->
            val sorted = items.sortedByDescending { it.capturedAtEpochMs }
            val newest = sorted.first()
            WorldMapPhotoMemoryPin(
                gridX = coords.first,
                gridY = coords.second,
                regionName = newest.regionName.orEmpty(),
                representativeX = (newest.x ?: SlurlParser.DEFAULT_X).coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY),
                representativeY = (newest.y ?: SlurlParser.DEFAULT_Y).coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY),
                representativeZ = (newest.z ?: 25).coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z),
                entries = sorted,
            )
        }
    }

    /**
     * Returns the closest [WorldMapPhotoMemoryPin] within [hitRadiusPx] of `(tapX, tapY)`,
     * or `null` when no photo pin is hit.
     */
    fun hitTestPin(
        tapX: Float,
        tapY: Float,
        widthPx: Float,
        heightPx: Float,
        viewport: WorldMapViewport,
        pins: List<WorldMapPhotoMemoryPin>,
        hitRadiusPx: Float,
    ): WorldMapPhotoMemoryPin? {
        if (pins.isEmpty() || hitRadiusPx <= 0f) return null
        var bestPin: WorldMapPhotoMemoryPin? = null
        var bestDist = hitRadiusPx
        for (pin in pins) {
            val gx = pin.gridX + (pin.representativeX / 256f).coerceIn(0f, 1f)
            val gy = pin.gridY + (pin.representativeY / 256f).coerceIn(0f, 1f)
            val pt = viewport.gridToScreen(gx, gy, widthPx, heightPx)
            val dist = hypot(tapX - pt.x, tapY - pt.y)
            if (dist <= bestDist) {
                bestDist = dist
                bestPin = pin
            }
        }
        return bestPin
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorldMapPhotoMemorySheet(
    pin: WorldMapPhotoMemoryPin,
    accountScope: String,
    journalStore: SnapshotJournalStore,
    onTeleport: (SnapshotJournalEntry) -> Unit,
    onCopySlurl: (String) -> Unit,
    onRemoveEntry: (SnapshotJournalEntry) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val density = LocalLinkpointLook.current.densityTokens
    var selectedIndex by remember(pin) { mutableIntStateOf(0) }
    val activeEntry = pin.entries.getOrNull(selectedIndex) ?: pin.entries.firstOrNull() ?: return

    val thumbnailBitmap by produceState<Bitmap?>(
        initialValue = null,
        key1 = accountScope,
        key2 = activeEntry.id,
    ) {
        value = withContext(Dispatchers.IO) {
            journalStore.loadThumbnailBitmap(accountScope, activeEntry.id)
        }
    }
    val externalUriResolvable by produceState<Boolean?>(
        initialValue = null,
        key1 = activeEntry.contentUri,
    ) {
        value = withContext(Dispatchers.IO) {
            SnapshotJournalStore.isContentUriResolvable(context, activeEntry.contentUri)
        }
    }
    val imageBitmap = remember(thumbnailBitmap) {
        thumbnailBitmap?.takeIf { !it.isRecycled }?.asImageBitmap()
    }
    val formattedDate = remember(activeEntry.capturedAtEpochMs) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.getDefault())
            .format(Date(activeEntry.capturedAtEpochMs))
    }
    val coordLabel = remember(activeEntry, pin) {
        val cx = activeEntry.x ?: pin.representativeX
        val cy = activeEntry.y ?: pin.representativeY
        val cz = activeEntry.z ?: pin.representativeZ
        "${pin.regionName} ($cx, $cy, $cz)"
    }
    val sheetTitle = stringResource(R.string.world_map_photo_memory_title)

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        paneTitleText = sheetTitle,
        modifier = modifier.testTag("world_map_photo_memory_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = pin.regionName,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("world_map_photo_memory_region"),
                    )
                    Text(
                        text = coordLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (pin.entries.size > 1) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.world_map_photo_memory_count,
                            pin.entries.size,
                            pin.entries.size,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.secondary,
                        modifier = Modifier.testTag("world_map_photo_memory_count"),
                    )
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(MaterialTheme.shapes.medium)
                    .background(cs.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                if (imageBitmap != null) {
                    Image(
                        bitmap = imageBitmap,
                        contentDescription = pin.regionName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("world_map_photo_memory_thumbnail"),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.PhotoCamera,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier
                            .size(32.dp)
                            .testTag("world_map_photo_memory_fallback_icon"),
                    )
                }
            }

            Text(
                text = stringResource(R.string.world_map_photo_memory_captured_at, formattedDate),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.testTag("world_map_photo_memory_date"),
            )

            if (externalUriResolvable == false) {
                Text(
                    text = stringResource(R.string.world_map_photo_memory_file_missing),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.error,
                    modifier = Modifier.testTag("world_map_photo_memory_missing_notice"),
                )
            }

            if (pin.entries.size > 1) {
                ThemedFlowActionRow(
                    modifier = Modifier
                        .selectableGroup()
                        .testTag("world_map_photo_memory_selector"),
                    horizontalSpacing = 8.dp,
                ) {
                    pin.entries.forEachIndexed { idx, entry ->
                        ThemedHudChip(
                            label = stringResource(R.string.world_map_photo_memory_item_label, idx + 1),
                            selected = idx == selectedIndex,
                            role = Role.Tab,
                            onClick = { selectedIndex = idx },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("world_map_photo_memory_chip_${entry.id}"),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val slurl = activeEntry.slurl
                if (!slurl.isNullOrBlank()) {
                    ThemedButton(
                        onClick = { onCopySlurl(slurl) },
                        variant = ThemedButtonVariant.OUTLINED,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("world_map_photo_memory_copy_slurl"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.world_map_photo_memory_copy_slurl),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                ThemedButton(
                    onClick = { onTeleport(activeEntry) },
                    variant = ThemedButtonVariant.PRIMARY,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("world_map_photo_memory_teleport"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Bolt,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.world_map_photo_memory_teleport),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            ThemedButton(
                onClick = { onRemoveEntry(activeEntry) },
                variant = ThemedButtonVariant.OUTLINED,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("world_map_photo_memory_remove"),
            ) {
                Icon(
                    imageVector = Icons.Filled.DeleteOutline,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.world_map_photo_memory_remove))
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
internal fun WorldMapPhotoMemoryPinTargets(
    pins: List<WorldMapPhotoMemoryPin>,
    viewport: WorldMapViewport,
    canvasSize: IntSize,
    onSelectPin: (WorldMapPhotoMemoryPin) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val cw = canvasSize.width.toFloat().coerceAtLeast(1f)
    val ch = canvasSize.height.toFloat().coerceAtLeast(1f)
    val density = LocalDensity.current
    val hitHalfPx = with(density) { 24.dp.toPx() }

    for (pin in pins) {
        val gx = pin.gridX + (pin.representativeX / 256f).coerceIn(0f, 1f)
        val gy = pin.gridY + (pin.representativeY / 256f).coerceIn(0f, 1f)
        val pt = viewport.gridToScreen(gx, gy, cw, ch)
        if (pt.x < -hitHalfPx || pt.x > cw + hitHalfPx || pt.y < -hitHalfPx || pt.y > ch + hitHalfPx) {
            continue
        }
        val pinCd = pluralStringResource(
            R.plurals.world_map_photo_memory_pin_cd,
            pin.entries.size,
            pin.regionName,
            pin.entries.size,
        )
        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        (pt.x - hitHalfPx).toInt(),
                        (pt.y - hitHalfPx).toInt(),
                    )
                }
                .size(48.dp)
                .semantics {
                    contentDescription = pinCd
                }
                .audioClickable(
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.world_map_photo_memory_open_action),
                ) {
                    onSelectPin(pin)
                }
                .testTag("world_map_photo_pin_${pin.gridX}_${pin.gridY}"),
            contentAlignment = Alignment.TopEnd,
        ) {
            if (pin.entries.size > 1) {
                Box(
                    modifier = Modifier
                        .padding(top = 4.dp, end = 4.dp)
                        .clip(LocalLinkpointLook.current.badgeShape)
                        .background(cs.secondaryContainer)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                        .testTag("world_map_photo_pin_badge_${pin.gridX}_${pin.gridY}"),
                ) {
                    Text(
                        text = pin.entries.size.toString(),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = cs.onSecondaryContainer,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}
