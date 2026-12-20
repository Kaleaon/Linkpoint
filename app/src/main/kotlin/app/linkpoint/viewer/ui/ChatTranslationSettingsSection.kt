package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.chat.ChatTranslationLanguage
import app.linkpoint.core.chat.LanguagePackDownloadState
import app.linkpoint.core.chat.SupportedTranslationLanguages
import app.linkpoint.core.util.LocaleCollation
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import java.util.Locale

internal fun filterAndSortTranslationLanguages(
    query: String,
    locale: Locale = Locale.getDefault(),
): List<ChatTranslationLanguage> {
    val q = query.trim().lowercase(locale)
    val matching = if (q.isEmpty()) {
        SupportedTranslationLanguages.all
    } else {
        SupportedTranslationLanguages.all.filter { lang ->
            lang.localizedDisplayName(locale).lowercase(locale).contains(q) ||
                lang.code.lowercase(locale).contains(q)
        }
    }
    val collator = LocaleCollation.stringComparator(locale)
    return matching.sortedWith(
        Comparator { a, b ->
            val cmp = collator.compare(a.localizedDisplayName(locale), b.localizedDisplayName(locale))
            if (cmp != 0) cmp else a.code.compareTo(b.code)
        },
    )
}

internal fun filterAndSortOfflineLanguagePacks(
    query: String,
    downloadedModels: Set<String>,
    locale: Locale = Locale.getDefault(),
): List<ChatTranslationLanguage> {
    val q = query.trim().lowercase(locale)
    val matching = if (q.isEmpty()) {
        SupportedTranslationLanguages.all
    } else {
        SupportedTranslationLanguages.all.filter { lang ->
            lang.localizedDisplayName(locale).lowercase(locale).contains(q) ||
                lang.code.lowercase(locale).contains(q)
        }
    }
    val collator = LocaleCollation.stringComparator(locale)
    return matching.sortedWith(
        compareByDescending<ChatTranslationLanguage> { it.code in downloadedModels }
            .thenComparator { a, b ->
                val cmp = collator.compare(a.localizedDisplayName(locale), b.localizedDisplayName(locale))
                if (cmp != 0) cmp else a.code.compareTo(b.code)
            },
    )
}

/**
 * Settings panel for on-device ML Kit chat translation preferences and offline language pack
 * management (target language, local auto-translate, Wi-Fi-only downloads, download/delete packs).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ChatTranslationSettingsPanel(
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
    val targetLang by host.chatTranslationTargetLanguage.collectAsState()
    val localAuto by host.chatTranslationLocalAuto.collectAsState()
    val wifiOnly by host.chatTranslationWifiOnly.collectAsState()
    val downloadedModels by host.chatTranslationController.downloadedModels.collectAsState()
    val packStates by host.chatTranslationController.packDownloadStates.collectAsState()
    var showLanguagePicker by rememberSaveable { mutableStateOf(false) }
    var showPackManager by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        host.chatTranslationController.refreshDownloadedModels()
    }

    val targetDisplayName = SupportedTranslationLanguages.displayNameFor(targetLang)
    val panelAccent = SettingsThemeStyle.sectionAccent(SettingsSectionRole.NOTIFICATIONS, presetGroup, cs, lp)

    ThemedToolPanel(
        title = stringResource(R.string.settings_chat_translation_title),
        subtitle = pluralStringResource(
            R.plurals.settings_chat_translation_subtitle,
            downloadedModels.size,
            targetDisplayName,
            downloadedModels.size,
        ),
        accentColor = panelAccent,
        collapsible = collapsible,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        collapseToggleTestTag = collapseToggleTestTag,
        modifier = modifier.testTag("settings_chat_translation_panel"),
    ) {
        ThemedButton(
            onClick = { showLanguagePicker = true },
            variant = ThemedButtonVariant.TONAL,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("settings_chat_translation_target_button"),
        ) {
            Icon(
                imageVector = Icons.Filled.Translate,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.settings_chat_translation_target_action, targetDisplayName))
        }

        ThemedSwitchRow(
            title = stringResource(R.string.settings_chat_translation_local_auto_title),
            summary = stringResource(R.string.settings_chat_translation_local_auto_summary),
            checked = localAuto,
            onCheckedChange = { host.setChatTranslationLocalAuto(it) },
            modifier = Modifier.testTag("settings_chat_translation_local_auto_switch"),
        )

        ThemedSwitchRow(
            title = stringResource(R.string.settings_chat_translation_wifi_only_title),
            summary = stringResource(R.string.settings_chat_translation_wifi_only_summary),
            checked = wifiOnly,
            onCheckedChange = { host.setChatTranslationWifiOnly(it) },
            modifier = Modifier.testTag("settings_chat_translation_wifi_only_switch"),
        )

        if (downloadedModels.isNotEmpty()) {
            ThemedCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(0.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_chat_translation_downloaded_packs_header),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (code in downloadedModels.sorted()) {
                            ThemedChip(
                                onClick = { showPackManager = true },
                                label = { Text(SupportedTranslationLanguages.displayNameFor(code)) },
                                selected = true,
                                modifier = Modifier.testTag("settings_downloaded_pack_chip_$code"),
                            )
                        }
                    }
                }
            }
        }

        ThemedButton(
            onClick = {
                host.chatTranslationController.refreshDownloadedModels()
                showPackManager = true
            },
            variant = ThemedButtonVariant.OUTLINED,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("settings_chat_translation_manage_packs_button"),
        ) {
            Icon(
                imageVector = Icons.Filled.Download,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.settings_chat_translation_manage_packs_action))
        }
    }

    if (showLanguagePicker) {
        TranslationTargetLanguageSheet(
            selectedCode = targetLang,
            onSelect = { code ->
                host.setChatTranslationTargetLanguage(code)
                showLanguagePicker = false
            },
            onDismiss = { showLanguagePicker = false },
        )
    }

    if (showPackManager) {
        OfflineLanguagePacksSheet(
            downloadedModels = downloadedModels,
            packStates = packStates,
            onDownload = { code -> host.chatTranslationController.downloadLanguagePack(code) },
            onDelete = { code -> host.chatTranslationController.deleteLanguagePack(code) },
            onDismiss = { showPackManager = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranslationTargetLanguageSheet(
    selectedCode: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    title: String? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val activeLocale = LocalConfiguration.current.locales.get(0) ?: Locale.getDefault()
    var query by remember { mutableStateOf("") }
    val filtered = remember(query, activeLocale) {
        filterAndSortTranslationLanguages(query = query, locale = activeLocale)
    }
    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        title = title ?: stringResource(R.string.settings_chat_translation_picker_title),
        subtitle = stringResource(R.string.settings_chat_translation_picker_subtitle),
        onClose = onDismiss,
        modifier = Modifier.testTag("translation_language_picker_sheet"),
    ) {
        ThemedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(stringResource(R.string.settings_chat_translation_search_hint)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("translation_language_search_input"),
        )
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(filtered, key = { it.code }) { lang ->
                val isSelected = lang.code == selectedCode
                ThemedButton(
                    onClick = { onSelect(lang.code) },
                    variant = if (isSelected) ThemedButtonVariant.TONAL else ThemedButtonVariant.TEXT,
                    selected = isSelected,
                    semanticsRole = Role.RadioButton,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("translation_lang_option_${lang.code}"),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = lang.localizedDisplayName(activeLocale),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = lang.code.uppercase(activeLocale),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OfflineLanguagePacksSheet(
    downloadedModels: Set<String>,
    packStates: Map<String, LanguagePackDownloadState>,
    onDownload: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val activeLocale = LocalConfiguration.current.locales.get(0) ?: Locale.getDefault()
    var query by remember { mutableStateOf("") }
    val orderedLanguages = remember(query, downloadedModels, activeLocale) {
        filterAndSortOfflineLanguagePacks(
            query = query,
            downloadedModels = downloadedModels,
            locale = activeLocale,
        )
    }

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        title = stringResource(R.string.settings_chat_translation_packs_title),
        subtitle = stringResource(R.string.settings_chat_translation_packs_subtitle),
        onClose = onDismiss,
        modifier = Modifier.testTag("offline_language_packs_sheet"),
    ) {
        ThemedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(stringResource(R.string.settings_chat_translation_search_hint)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("offline_packs_search_input"),
        )
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 380.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(orderedLanguages, key = { it.code }) { lang ->
                val isDownloaded = lang.code in downloadedModels
                val state = packStates[lang.code]
                val isDownloading = state is LanguagePackDownloadState.Downloading
                val failureMessage = (state as? LanguagePackDownloadState.Failed)?.message

                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${lang.localizedDisplayName(activeLocale)} (${lang.code.uppercase(activeLocale)})",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isDownloaded) FontWeight.SemiBold else FontWeight.Normal,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val statusText = when {
                                isDownloading -> stringResource(R.string.settings_chat_translation_pack_downloading)
                                failureMessage != null -> failureMessage
                                isDownloaded -> stringResource(R.string.settings_chat_translation_pack_downloaded)
                                else -> stringResource(R.string.settings_chat_translation_pack_size_hint)
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (failureMessage != null) cs.error else cs.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        when {
                            isDownloading -> {
                                LinkpointLoadingState(
                                    layout = LinkpointLoadingLayout.Inline,
                                    size = 20.dp,
                                    contentDescription = stringResource(
                                        R.string.settings_chat_translation_pack_downloading,
                                    ),
                                    contentPadding = PaddingValues(0.dp),
                                    modifier = Modifier.testTag("offline_pack_progress_${lang.code}"),
                                )
                            }

                            isDownloaded -> {
                                ThemedButton(
                                    onClick = { onDelete(lang.code) },
                                    variant = ThemedButtonVariant.OUTLINED,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("offline_pack_delete_${lang.code}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.settings_chat_translation_pack_delete))
                                }
                            }

                            else -> {
                                ThemedButton(
                                    onClick = { onDownload(lang.code) },
                                    variant = ThemedButtonVariant.TONAL,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("offline_pack_download_${lang.code}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.settings_chat_translation_pack_download))
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                }
            }
        }
    }
}
