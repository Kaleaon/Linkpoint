package app.linkpoint.viewer.ui

import androidx.compose.ui.res.stringResource
import app.linkpoint.viewer.R

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedToolPanel

/**
 * Theme-matched Gestures Manager: lists active gestures (trigger, replacement, step count,
 * 1-tap Play & Deactivate) alongside Gesture assets (`assetType == 21`) loaded in inventory.
 */
@Composable
fun GesturesScreen(host: ViewerHost) {
    val activeGestures by host.session.activeGestures.collectAsState()
    val inv by host.session.inventory.collectAsState()
    val activeIds = remember(activeGestures) { activeGestures.map { it.itemId }.toSet() }

    // Fetch the Gestures system folder (typeDefault == 21) automatically when opened.
    LaunchedEffect(inv.folders.size) {
        val gestureFolder = inv.folders.values.firstOrNull { it.typeDefault == 21 }?.id
        if (gestureFolder != null && gestureFolder !in inv.loaded) {
            try {
                host.session.fetchInventoryFolder(gestureFolder)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort folder load; existing gestures remain usable.
            }
        }
    }

    val inventoryGestures: List<InventoryItem> = remember(inv.items) {
        inv.items.values.flatten()
            .filter { it.assetType == 21 }
            .distinctBy { it.id }
            .sortedBy { it.name.lowercase() }
    }

    Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.TopCenter) {
        ThemedToolPanel(
            title = "Gestures",
            subtitle = "${activeGestures.size} active · chat triggers fire automatically in local chat",
            modifier = Modifier.fillMaxSize().widthIn(max = 720.dp).testTag("gestures_screen"),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "sec_active") {
                    ThemedSectionTitle("Active Gestures (${activeGestures.size})")
                }
                if (activeGestures.isEmpty()) {
                    item(key = "empty_active") {
                        Text(
                            stringResource(R.string.world_gestures_no_active_gestures_yet_activate),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    items(activeGestures, key = { "active_${it.itemId}" }) { g ->
                        val gestureName = g.name.ifBlank { g.trigger.ifBlank { "Gesture ${g.itemId.toString().take(8)}" } }
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = gestureName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val triggerInfo = buildString {
                                        if (g.trigger.isNotBlank()) append("Trigger: ${g.trigger}")
                                        if (g.replaceWith.isNotBlank()) {
                                            if (isNotEmpty()) append(" → ")
                                            append(g.replaceWith)
                                        }
                                        if (g.loaded) {
                                            if (isNotEmpty()) append(" · ")
                                            append("${g.steps.size} steps")
                                        } else {
                                            if (isNotEmpty()) append(" · ")
                                            append("loading asset…")
                                        }
                                    }
                                    Text(
                                        text = triggerInfo.ifBlank { "—" },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                FilledTonalIconButton(
                                    onClick = { host.session.playGesture(g) },
                                    modifier = Modifier.testTag("gesture_play_${g.itemId}").minimumInteractiveComponentSize(),
                                ) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = "Play $gestureName")
                                }
                                IconButton(
                                    onClick = { host.session.deactivateGesture(g.itemId) },
                                    modifier = Modifier.testTag("gesture_deactivate_${g.itemId}").minimumInteractiveComponentSize(),
                                ) {
                                    Icon(Icons.Filled.Close, contentDescription = "Deactivate $gestureName")
                                }
                            }
                        }
                    }
                }

                item(key = "sec_inv") {
                    Spacer(Modifier.height(4.dp))
                    ThemedSectionTitle("Inventory Gestures (${inventoryGestures.size})")
                }
                if (inventoryGestures.isEmpty()) {
                    item(key = "empty_inv") {
                        Text(
                            stringResource(R.string.world_gestures_open_your_gestures_folder_in),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    items(inventoryGestures, key = { "inv_${it.id}" }) { item ->
                        val isActive = item.id in activeIds
                        val itemName = item.name.ifBlank { "Gesture ${item.id.toString().take(8)}" }
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(itemName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        if (isActive) "Active" else item.description.ifBlank { "Inactive gesture" },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(
                                    onClick = { host.session.playGestureItem(item) },
                                    modifier = Modifier.minimumInteractiveComponentSize(),
                                ) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = "Play $itemName")
                                }
                                IconButton(
                                    onClick = {
                                        if (isActive) host.session.deactivateGesture(item.id)
                                        else host.session.activateGesture(item)
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize(),
                                ) {
                                    Icon(
                                        Icons.Filled.PowerSettingsNew,
                                        contentDescription = if (isActive) "Deactivate $itemName" else "Activate $itemName",
                                        tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
