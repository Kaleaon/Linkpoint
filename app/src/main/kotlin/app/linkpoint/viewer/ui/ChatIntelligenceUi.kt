package app.linkpoint.viewer.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.chat.ChatAiCapabilityStatus
import app.linkpoint.core.chat.ChatDigestTier
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.chat.ChatDigestUiState
import app.linkpoint.viewer.chat.ChatIntelligenceController
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedAlertDialog
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.audioClickable
import java.util.UUID

/**
 * Collapsible, dismissible catch-up digest card shown above a chat transcript when unread messages
 * meet or exceed the configured threshold, or above retained threads in `PostDisconnectChatSheet`.
 */
@Composable
internal fun ChatCatchUpDigestCard(
    state: ChatDigestUiState,
    onToggleExpanded: () -> Unit,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
    onOpenSlurl: ((String) -> Unit)? = null,
    testTagPrefix: String = "chat_digest_card",
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    val unreadCount = when (state) {
        is ChatDigestUiState.Loading -> state.unreadCount
        is ChatDigestUiState.Ready -> state.unreadCount
    }
    val expanded = (state as? ChatDigestUiState.Ready)?.expanded ?: true
    val tierLabel = when ((state as? ChatDigestUiState.Ready)?.digest?.tier) {
        ChatDigestTier.AICORE_GENAI -> stringResource(R.string.chat_ai_tier_aicore)
        ChatDigestTier.EXTRACTIVE_FALLBACK -> stringResource(R.string.chat_ai_tier_extractive)
        null -> stringResource(R.string.chat_ai_digest_loading)
    }

    ThemedCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = density.listSpacing, vertical = density.rowVerticalPadding / 2)
            .testTag(testTagPrefix),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing / 2),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(16.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.chat_ai_digest_header,
                            unreadCount,
                            unreadCount,
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = tierLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("${testTagPrefix}_tier"),
                    )
                }
                if (state is ChatDigestUiState.Ready) {
                    ThemedIconButton(
                        onClick = onToggleExpanded,
                        stateDescription = stringResource(
                            if (expanded) R.string.a11y_state_expanded else R.string.a11y_state_collapsed,
                        ),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("${testTagPrefix}_toggle"),
                    ) {
                        Icon(
                            imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            contentDescription = stringResource(
                                if (expanded) R.string.chat_ai_digest_collapse_cd else R.string.chat_ai_digest_expand_cd,
                            ),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                if (onDismiss != null) {
                    ThemedIconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("${testTagPrefix}_dismiss"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.chat_ai_digest_dismiss_cd),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            AnimatedVisibility(visible = state is ChatDigestUiState.Ready && expanded) {
                val ready = state as? ChatDigestUiState.Ready
                if (ready != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = density.rowVerticalPadding / 2)
                            .testTag("${testTagPrefix}_body"),
                        verticalArrangement = Arrangement.spacedBy(density.listSpacing / 2),
                    ) {
                        ready.digest.bullets.forEachIndexed { index, bullet ->
                            Text(
                                text = "• $bullet",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("${testTagPrefix}_bullet_$index"),
                            )
                        }
                        if (ready.digest.slurls.isNotEmpty() || ready.digest.mentions.isNotEmpty()) {
                            DigestInteractiveBadgesSection(
                                ready = ready,
                                cardExpanded = expanded,
                                onOpenSlurl = onOpenSlurl,
                                testTagPrefix = testTagPrefix,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DigestInteractiveBadgesSection(
    ready: ChatDigestUiState.Ready,
    cardExpanded: Boolean,
    onOpenSlurl: ((String) -> Unit)?,
    testTagPrefix: String,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    var showMentions by remember(ready.digest, cardExpanded) { mutableStateOf(false) }
    var showSlurls by remember(ready.digest, cardExpanded) { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(density.listSpacing),
    ) {
        ThemedFlowActionRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalSpacing = density.listSpacing,
            verticalSpacing = density.listSpacing,
        ) {
            if (ready.digest.mentions.isNotEmpty()) {
                ThemedChip(
                    selected = showMentions,
                    onClick = { showMentions = !showMentions },
                    label = {
                        Text(
                            text = pluralStringResource(
                                R.plurals.chat_ai_digest_mentions_badge,
                                ready.digest.mentions.size,
                                ready.digest.mentions.size,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("${testTagPrefix}_mentions_chip"),
                )
            }
            if (ready.digest.slurls.isNotEmpty()) {
                ThemedChip(
                    selected = showSlurls,
                    onClick = { showSlurls = !showSlurls },
                    label = {
                        Text(
                            text = pluralStringResource(
                                R.plurals.chat_ai_digest_slurls_badge,
                                ready.digest.slurls.size,
                                ready.digest.slurls.size,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("${testTagPrefix}_slurls_chip"),
                )
            }
        }

        if (showMentions && ready.digest.mentions.isNotEmpty()) {
            ThemedSurface(
                containerColor = cs.secondaryContainer,
                contentColor = cs.onSecondaryContainer,
                useDefaultBorder = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("${testTagPrefix}_mentions_panel"),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(density.listSpacing / 2),
                ) {
                    Text(
                        text = stringResource(R.string.chat_ai_digest_mentions_panel_title),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSecondaryContainer,
                    )
                    ready.digest.mentions.forEachIndexed { index, mention ->
                        Text(
                            text = mention,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSecondaryContainer,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("${testTagPrefix}_mention_$index"),
                        )
                    }
                }
            }
        }

        if (showSlurls && ready.digest.slurls.isNotEmpty()) {
            ThemedSurface(
                containerColor = cs.tertiaryContainer,
                contentColor = cs.onTertiaryContainer,
                useDefaultBorder = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("${testTagPrefix}_slurls_panel"),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(density.listSpacing / 2),
                ) {
                    Text(
                        text = stringResource(R.string.chat_ai_digest_slurls_panel_title),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onTertiaryContainer,
                    )
                    val openSlurlLabel = stringResource(R.string.chat_ai_digest_open_slurl_cd)
                    ready.digest.slurls.forEachIndexed { index, slurl ->
                        val rowModifier = if (onOpenSlurl != null) {
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .audioClickable(onClickLabel = openSlurlLabel) { onOpenSlurl(slurl) }
                                .padding(vertical = 6.dp)
                                .testTag("${testTagPrefix}_slurl_$index")
                        } else {
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .testTag("${testTagPrefix}_slurl_$index")
                        }
                        Row(
                            modifier = rowModifier,
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
                        ) {
                            Text(
                                text = slurl,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (onOpenSlurl != null) cs.primary else cs.onTertiaryContainer,
                                textDecoration = if (onOpenSlurl != null) TextDecoration.Underline else TextDecoration.None,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (onOpenSlurl != null) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                    contentDescription = openSlurlLabel,
                                    tint = cs.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Horizontal strip of up to 3 contextual smart-reply chips shown directly above `Composer`.
 */
@Composable
internal fun SmartReplyChipStrip(
    suggestions: List<String>,
    onSelectSuggestion: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (suggestions.isEmpty()) return
    ThemedFlowActionRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .testTag("chat_smart_reply_strip"),
        horizontalSpacing = 6.dp,
        verticalSpacing = 6.dp,
    ) {
        suggestions.take(3).forEachIndexed { index, suggestion ->
            ThemedChip(
                selected = false,
                onClick = { onSelectSuggestion(suggestion) },
                label = {
                    Text(
                        text = suggestion,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("chat_smart_reply_chip_$index"),
            )
        }
    }
}

/**
 * Chat Settings panel for on-device AI catch-up digests, smart replies, governance, and
 * per-thread opt-out management.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatIntelligenceSettingsPanel(
    host: ViewerHost,
    presetGroup: PaletteFamily,
    modifier: Modifier = Modifier,
    collapsible: Boolean = false,
    expanded: Boolean = true,
    onToggleExpanded: (() -> Unit)? = null,
    collapseToggleTestTag: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val density = LocalLinkpointLook.current.densityTokens
    val digestEnabled by host.chatAiDigestEnabled.collectAsState()
    val smartReplyEnabled by host.chatAiSmartReplyEnabled.collectAsState()
    val smartReplyAutoSend by host.chatAiSmartReplyAutoSend.collectAsState()
    val unreadThreshold by host.chatAiDigestUnreadThreshold.collectAsState()
    val wifiOnly by host.chatAiWifiOnly.collectAsState()
    val optedOutThreads by host.chatAiOptOutThreadIds.collectAsState()
    val groups by host.session.groups.collectAsState()
    val knownGroupNames by host.session.knownGroupNames.collectAsState()
    val friends by host.session.friends.collectAsState()
    val knownNames by host.session.knownNames.collectAsState()
    val capability by host.chatIntelligenceController.capabilityStatus.collectAsState()

    LaunchedEffect(Unit) {
        host.chatIntelligenceController.refreshCapabilityStatus()
    }

    val capabilityLabel = when (capability) {
        ChatAiCapabilityStatus.AVAILABLE -> stringResource(R.string.settings_chat_ai_capability_aicore)
        ChatAiCapabilityStatus.DOWNLOADABLE -> stringResource(R.string.settings_chat_ai_capability_downloadable)
        ChatAiCapabilityStatus.DOWNLOADING -> stringResource(R.string.settings_chat_ai_capability_downloading)
        ChatAiCapabilityStatus.UNAVAILABLE -> stringResource(R.string.settings_chat_ai_capability_extractive)
    }
    val panelAccent = SettingsThemeStyle.sectionAccent(SettingsSectionRole.NOTIFICATIONS, presetGroup, cs, lp)

    ThemedToolPanel(
        title = stringResource(R.string.settings_chat_ai_title),
        subtitle = capabilityLabel,
        accentColor = panelAccent,
        collapsible = collapsible,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        collapseToggleTestTag = collapseToggleTestTag,
        modifier = modifier.testTag("settings_chat_ai_panel"),
    ) {
        Text(
            text = stringResource(R.string.settings_chat_ai_privacy_note),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )

        ThemedSwitchRow(
            title = stringResource(R.string.settings_chat_ai_digest_title),
            summary = stringResource(R.string.settings_chat_ai_digest_summary),
            checked = digestEnabled,
            onCheckedChange = host::setChatAiDigestEnabled,
            modifier = Modifier.testTag("settings_chat_ai_digest_switch"),
        )

        if (digestEnabled) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                Text(
                    text = stringResource(R.string.settings_chat_ai_threshold_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
                    verticalArrangement = Arrangement.spacedBy(density.listSpacing),
                ) {
                    for (option in THRESHOLD_OPTIONS) {
                        ThemedChip(
                            selected = unreadThreshold == option,
                            onClick = { host.setChatAiDigestUnreadThreshold(option) },
                            label = {
                                Text(
                                    text = stringResource(R.string.settings_chat_ai_threshold_option, option),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("settings_chat_ai_threshold_$option"),
                        )
                    }
                }
            }
        }

        ThemedSwitchRow(
            title = stringResource(R.string.settings_chat_ai_smart_reply_title),
            summary = stringResource(R.string.settings_chat_ai_smart_reply_summary),
            checked = smartReplyEnabled,
            onCheckedChange = host::setChatAiSmartReplyEnabled,
            modifier = Modifier.testTag("settings_chat_ai_smart_reply_switch"),
        )

        if (smartReplyEnabled) {
            ThemedSwitchRow(
                title = stringResource(R.string.settings_chat_ai_smart_reply_autosend_title),
                summary = stringResource(R.string.settings_chat_ai_smart_reply_autosend_summary),
                checked = smartReplyAutoSend,
                onCheckedChange = host::setChatAiSmartReplyAutoSend,
                modifier = Modifier.testTag("settings_chat_ai_smart_reply_autosend_switch"),
            )
        }

        ThemedSwitchRow(
            title = stringResource(R.string.settings_chat_ai_wifi_only_title),
            summary = stringResource(R.string.settings_chat_ai_wifi_only_summary),
            checked = wifiOnly,
            onCheckedChange = host::setChatAiWifiOnly,
            modifier = Modifier.testTag("settings_chat_ai_wifi_only_switch"),
        )

        if (optedOutThreads.isNotEmpty()) {
            PausedAiThreadsSection(
                optedOutThreads = optedOutThreads,
                groups = groups,
                knownGroupNames = knownGroupNames,
                friends = friends,
                knownNames = knownNames,
                onResumeThread = { threadKey -> host.setChatAiThreadOptOut(threadKey, false) },
                onClearAllThreads = host::clearAllChatAiThreadOptOuts,
            )
        }
    }
}

@Composable
private fun PausedAiThreadsSection(
    optedOutThreads: Set<String>,
    groups: List<GroupInfo>,
    knownGroupNames: Map<UUID, String>,
    friends: List<Friend>,
    knownNames: Map<UUID, String>,
    onResumeThread: (String) -> Unit,
    onClearAllThreads: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var confirmClearAll by remember { mutableStateOf(false) }

    val labelComparator = LocaleFormatters.stringComparator()
    val resolvedRows = optedOutThreads.map { threadKey ->
        threadKey to resolvePausedAiThreadLabel(
            threadKey = threadKey,
            groups = groups,
            knownGroupNames = knownGroupNames,
            friends = friends,
            knownNames = knownNames,
        )
    }.sortedWith(
        compareBy<Pair<String, String>, String>(labelComparator) { it.second }
            .thenBy { it.first },
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_chat_ai_paused_threads_section"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_chat_ai_paused_threads_header),
            style = MaterialTheme.typography.labelMedium,
            color = cs.onSurfaceVariant,
            modifier = Modifier.testTag("settings_chat_ai_paused_threads_header"),
        )
        resolvedRows.forEach { (threadKey, label) ->
            ThemedSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_chat_ai_paused_thread_$threadKey"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_chat_ai_paused_thread_label_$threadKey"),
                    )
                    ThemedButton(
                        onClick = { onResumeThread(threadKey) },
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("settings_chat_ai_resume_thread_$threadKey"),
                    ) {
                        Text(text = stringResource(R.string.settings_chat_ai_resume_thread_action))
                    }
                }
            }
        }
        if (optedOutThreads.size > 1) {
            ThemedButton(
                onClick = { confirmClearAll = true },
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("settings_chat_ai_clear_optouts_button"),
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.settings_chat_ai_clear_optouts_action,
                        optedOutThreads.size,
                        optedOutThreads.size,
                    ),
                )
            }
        }
    }

    if (confirmClearAll && optedOutThreads.size > 1) {
        ThemedAlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = {
                Text(text = stringResource(R.string.settings_chat_ai_clear_optouts_dialog_title))
            },
            text = {
                Text(
                    text = pluralStringResource(
                        R.plurals.settings_chat_ai_clear_optouts_dialog_message,
                        optedOutThreads.size,
                        optedOutThreads.size,
                    ),
                )
            },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        confirmClearAll = false
                        onClearAllThreads()
                    },
                    variant = ThemedButtonVariant.PRIMARY,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("settings_chat_ai_clear_optouts_confirm"),
                ) {
                    Text(text = stringResource(R.string.settings_chat_ai_clear_optouts_confirm))
                }
            },
            dismissButton = {
                ThemedButton(
                    onClick = { confirmClearAll = false },
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("settings_chat_ai_clear_optouts_cancel"),
                ) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            },
            modifier = Modifier.testTag("settings_chat_ai_clear_optouts_dialog"),
        )
    }
}

@Composable
private fun resolvePausedAiThreadLabel(
    threadKey: String,
    groups: List<GroupInfo>,
    knownGroupNames: Map<UUID, String>,
    friends: List<Friend>,
    knownNames: Map<UUID, String>,
): String = when {
    threadKey == ChatIntelligenceController.localThreadKey() -> {
        stringResource(R.string.settings_chat_ai_thread_local)
    }

    threadKey.startsWith(GROUP_THREAD_PREFIX) -> {
        val rawId = threadKey.removePrefix(GROUP_THREAD_PREFIX)
        val groupId = runCatching { UUID.fromString(rawId) }.getOrNull()
        val cachedName = groupId?.let { id ->
            groups.firstOrNull { it.id == id }?.name?.takeIf { it.isNotBlank() }
                ?: knownGroupNames[id]?.takeIf { it.isNotBlank() }
        }
        cachedName ?: stringResource(
            R.string.settings_chat_ai_thread_group_fallback,
            shortThreadId(rawId),
        )
    }

    threadKey.startsWith(IM_THREAD_PREFIX) -> {
        val rawId = threadKey.removePrefix(IM_THREAD_PREFIX)
        val peerId = runCatching { UUID.fromString(rawId) }.getOrNull()
        val cachedName = peerId?.let { id ->
            friends.firstOrNull { it.id == id }?.name?.takeIf { it.isNotBlank() }
                ?: knownNames[id]?.takeIf { it.isNotBlank() }
        }
        cachedName ?: stringResource(
            R.string.settings_chat_ai_thread_im_fallback,
            shortThreadId(rawId),
        )
    }

    else -> {
        stringResource(
            R.string.settings_chat_ai_thread_unknown_fallback,
            shortThreadId(threadKey),
        )
    }
}

private fun shortThreadId(rawId: String): String {
    val trimmed = rawId.trim()
    return when {
        trimmed.isEmpty() -> "—"
        trimmed.length > 8 -> trimmed.take(8)
        else -> trimmed
    }
}

private const val GROUP_THREAD_PREFIX = "group_"
private const val IM_THREAD_PREFIX = "im_"

private val THRESHOLD_OPTIONS = listOf(3, 5, 10, 20)

/**
 * Helper composable for IM and Group threads in `ChatScreen` that renders the collapsible
 * catch-up digest card when a digest state is active for [threadKey], and cancels in-flight
 * thread jobs on dispose.
 */
@Composable
internal fun ChatThreadDigestHeader(
    host: ViewerHost,
    threadKey: String,
    modifier: Modifier = Modifier,
) {
    DisposableEffect(threadKey) {
        onDispose {
            host.chatIntelligenceController.cancelThreadJobs(threadKey, clearState = false)
        }
    }
    val digestStates by host.chatIntelligenceController.digestStates.collectAsState()
    val state = digestStates[threadKey] ?: return
    ChatCatchUpDigestCard(
        state = state,
        onToggleExpanded = { host.chatIntelligenceController.toggleDigestExpanded(threadKey) },
        onDismiss = { host.chatIntelligenceController.dismissDigest(threadKey) },
        onOpenSlurl = { uri ->
            val _ = host.handleViewerUri(uri, sourceLabel = null)
        },
        modifier = modifier,
    )
}

/**
 * Helper composable that requests contextual smart replies for [threadKey] and renders
 * [SmartReplyChipStrip] above `Composer`, honoring user preference for insert-draft vs auto-send.
 */
@Composable
internal fun ChatThreadSmartReplyStrip(
    host: ViewerHost,
    threadKey: String,
    messages: List<app.linkpoint.core.chat.ChatDigestMessage>,
    isPeerMuted: Boolean,
    onInsertDraft: (String) -> Unit,
    onAutoSend: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val smartRepliesMap by host.chatIntelligenceController.smartReplies.collectAsState()
    val smartReplyEnabled by host.chatAiSmartReplyEnabled.collectAsState()
    val autoSend by host.chatAiSmartReplyAutoSend.collectAsState()
    val optedOutThreads by host.chatAiOptOutThreadIds.collectAsState()
    val optedOut = threadKey in optedOutThreads

    LaunchedEffect(threadKey, messages, isPeerMuted, smartReplyEnabled, optedOut) {
        host.chatIntelligenceController.requestSmartReplies(
            threadKey = threadKey,
            recentMessages = messages,
            isPeerMuted = isPeerMuted,
        )
    }

    val suggestions = smartRepliesMap[threadKey].orEmpty()
    if (suggestions.isNotEmpty() && smartReplyEnabled && !isPeerMuted && !optedOut) {
        SmartReplyChipStrip(
            suggestions = suggestions,
            onSelectSuggestion = { reply ->
                if (autoSend) {
                    onAutoSend(reply)
                } else {
                    onInsertDraft(reply)
                }
            },
            modifier = modifier,
        )
    }
}

/**
 * Overflow menu item allowing residents to opt a sensitive IM or Group thread out of on-device
 * AI digests and smart replies.
 */
@Composable
internal fun ChatAiOptOutMenuItem(
    host: ViewerHost,
    threadKey: String,
    onAfterClick: () -> Unit,
    testTag: String,
) {
    val optedOutThreads by host.chatAiOptOutThreadIds.collectAsState()
    val isOptedOut = threadKey in optedOutThreads
    app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem(
        text = {
            Text(
                text = stringResource(
                    if (isOptedOut) R.string.chat_ai_thread_resume else R.string.chat_ai_thread_opt_out,
                ),
            )
        },
        leadingIcon = {
            Icon(
                imageVector = Icons.Filled.AutoAwesome,
                contentDescription = null,
            )
        },
        onClick = {
            onAfterClick()
            host.toggleChatAiThreadOptOut(threadKey)
        },
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag(testTag),
    )
}

@JvmName("chatEntriesToDigestMessages")
internal fun List<app.linkpoint.core.model.ChatEntry>.toDigestMessages(): List<app.linkpoint.core.chat.ChatDigestMessage> = map { entry ->
    app.linkpoint.core.chat.ChatDigestMessage(
        id = entry.id,
        senderName = entry.fromName,
        text = entry.text,
        timestampMs = entry.timestampMs,
        isOutgoing = entry.outgoing,
        isSystem = entry.kind == app.linkpoint.core.model.ChatKind.SYSTEM,
    )
}

@JvmName("groupChatEntriesToDigestMessages")
internal fun List<app.linkpoint.core.model.GroupChatEntry>.toDigestMessages(): List<app.linkpoint.core.chat.ChatDigestMessage> = map { entry ->
    app.linkpoint.core.chat.ChatDigestMessage(
        id = entry.id,
        senderName = entry.fromName,
        text = entry.text,
        timestampMs = entry.timestampMs,
        isOutgoing = entry.outgoing,
        isSystem = false,
    )
}

@Composable
internal fun ImUnreadCaptureEffect(
    host: ViewerHost,
    sessionId: java.util.UUID?,
    peerId: java.util.UUID,
    peerName: String,
    sessionUnread: Int,
    lines: List<app.linkpoint.core.model.ChatEntry>,
) {
    val threadKey = app.linkpoint.viewer.chat.ChatIntelligenceController.imThreadKey(peerId.toString())
    LaunchedEffect(sessionId, sessionUnread) {
        if (sessionId != null) {
            if (sessionUnread > 0) {
                val _ = host.chatIntelligenceController.captureAndSummarizeUnread(
                    threadKey = threadKey,
                    threadTitle = peerName,
                    messages = lines.toDigestMessages(),
                    unreadCount = sessionUnread,
                )
            }
            host.session.markImSessionRead(sessionId)
        }
    }
}

@Composable
internal fun ImSmartReplyBanner(
    host: ViewerHost,
    peerId: java.util.UUID,
    peerName: String,
    lines: List<app.linkpoint.core.model.ChatEntry>,
    isPeerMuted: Boolean,
    draftKey: app.linkpoint.viewer.ChatDraftKey,
    disconnectedMsg: String,
    onError: (String) -> Unit,
) {
    val threadKey = app.linkpoint.viewer.chat.ChatIntelligenceController.imThreadKey(peerId.toString())
    val digestMessages = androidx.compose.runtime.remember(lines) { lines.toDigestMessages() }
    val queueFullMsg = stringResource(R.string.chat_queue_full_error)
    ChatThreadSmartReplyStrip(
        host = host,
        threadKey = threadKey,
        messages = digestMessages,
        isPeerMuted = isPeerMuted,
        onInsertDraft = { host.chatDrafts.setDraft(draftKey, it) },
        onAutoSend = { reply ->
            host.session.setImTyping(peerId, false)
            if (host.canQueueOutboundChat()) {
                if (host.enqueuePrivateIm(peerId = peerId, text = reply, peerName = peerName) == null) {
                    onError(queueFullMsg)
                }
            } else {
                val _ = runConnectedSessionAction(host.session, disconnectedMsg, onError) {
                    host.session.sendInstantMessage(peerId, reply, peerName = peerName)
                }
            }
        },
    )
}

@Composable
internal fun GroupUnreadCaptureEffect(
    host: ViewerHost,
    groupId: java.util.UUID,
    groupName: String,
    unreadCount: Int,
    lines: List<app.linkpoint.core.model.GroupChatEntry>,
) {
    val threadKey = app.linkpoint.viewer.chat.ChatIntelligenceController.groupThreadKey(groupId.toString())
    LaunchedEffect(groupId, unreadCount) {
        if (unreadCount > 0) {
            val _ = host.chatIntelligenceController.captureAndSummarizeUnread(
                threadKey = threadKey,
                threadTitle = groupName,
                messages = lines.toDigestMessages(),
                unreadCount = unreadCount,
            )
        }
        host.session.markGroupChatRead(groupId)
    }
}

@Composable
internal fun GroupSmartReplyBanner(
    host: ViewerHost,
    groupId: java.util.UUID,
    groupName: String,
    lines: List<app.linkpoint.core.model.GroupChatEntry>,
    draftKey: app.linkpoint.viewer.ChatDraftKey,
    disconnectedMsg: String,
    onError: (String) -> Unit,
) {
    val threadKey = app.linkpoint.viewer.chat.ChatIntelligenceController.groupThreadKey(groupId.toString())
    val digestMessages = androidx.compose.runtime.remember(lines) { lines.toDigestMessages() }
    val queueFullMsg = stringResource(R.string.chat_queue_full_error)
    ChatThreadSmartReplyStrip(
        host = host,
        threadKey = threadKey,
        messages = digestMessages,
        isPeerMuted = false,
        onInsertDraft = { host.chatDrafts.setDraft(draftKey, it) },
        onAutoSend = { reply ->
            if (host.canQueueOutboundChat()) {
                if (host.enqueueGroupChat(groupId = groupId, text = reply, groupName = groupName) == null) {
                    onError(queueFullMsg)
                }
            } else {
                val _ = runConnectedSessionAction(host.session, disconnectedMsg, onError) {
                    host.session.sendGroupChat(groupId, reply)
                }
            }
        },
    )
}
