package app.linkpoint.viewer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.locale.AppLanguages
import app.linkpoint.viewer.locale.AppLocaleController
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.audioSelectable
import app.linkpoint.viewer.ui.components.effectiveResponsiveMaxWidth

/**
 * Reusable searchable language picker rendered inside a [ThemedBottomSheet], shared between
 * the `LoginScreen` top-bar globe pill and the `SettingsScreen` Language panel.
 *
 * Every supported language row renders its native autonym regardless of the active UI locale
 * so users can always recover from an unfamiliar language.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LanguagePickerSheet(
    host: ViewerHost,
    onDismiss: () -> Unit,
) {
    val activeLayout by host.activeLayoutPack.collectAsState()
    val selectedTag by host.appLanguageTag.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val systemLocale = remember(context, configuration) {
        AppLocaleController.resolveSystemLocale(context)
    }
    val systemDefaultLabel = stringResource(R.string.settings_language_system_default)
    val systemNativeName = remember(systemLocale) { AppLanguages.systemDefaultNativeName(systemLocale) }
    val (showSystemDefault, filteredLanguages) = remember(query, systemDefaultLabel, systemLocale) {
        AppLanguages.filter(
            query = query,
            systemDefaultLabel = systemDefaultLabel,
            systemLocale = systemLocale,
        )
    }

    val sheetTitle = SettingsThemeStyle.formatTitle(
        stringResource(R.string.settings_language_title),
        activeLayout,
    )

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        paneTitleText = sheetTitle,
    ) {
        val effectiveMaxWidth = effectiveResponsiveMaxWidth(640.dp, LocalLinkpointLook.current.measure)
        Column(
            modifier = Modifier
                .widthIn(max = effectiveMaxWidth)
                .fillMaxWidth()
                .fillMaxHeight(0.72f)
                .testTag("language_picker_sheet"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = sheetTitle,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                ThemedIconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("language_sheet_close"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.settings_language_close_cd),
                    )
                }
            }
            HorizontalDivider(color = cs.outlineVariant)
            ThemedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.settings_language_search_placeholder)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        ThemedIconButton(
                            onClick = { query = "" },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("language_sheet_search_clear"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.settings_language_clear_search_cd),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else {
                    null
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag("language_sheet_search"),
            )
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .selectableGroup(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (showSystemDefault) {
                    item(key = "language_option_system") {
                        LanguagePickerRow(
                            primaryLabel = systemDefaultLabel,
                            secondaryLabel = systemNativeName,
                            selected = selectedTag.isEmpty(),
                            onClick = {
                                host.setAppLanguage(AppLanguages.SYSTEM_DEFAULT_TAG)
                                onDismiss()
                            },
                            modifier = Modifier.testTag("language_option_system"),
                        )
                    }
                }
                items(
                    items = filteredLanguages,
                    key = { "language_option_${it.tag}" },
                ) { language ->
                    LanguagePickerRow(
                        primaryLabel = language.nativeName,
                        secondaryLabel = null,
                        selected = selectedTag.equals(language.tag, ignoreCase = true),
                        onClick = {
                            host.setAppLanguage(language.tag)
                            onDismiss()
                        },
                        modifier = Modifier.testTag("language_option_${language.tag}"),
                    )
                }
                if (!showSystemDefault && filteredLanguages.isEmpty()) {
                    item(key = "language_option_empty") {
                        Text(
                            text = stringResource(R.string.settings_language_no_results, query.trim()),
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 20.dp)
                                .testTag("language_sheet_empty"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LanguagePickerRow(
    primaryLabel: String,
    secondaryLabel: String?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val rowBg = if (selected) cs.secondary.copy(alpha = 0.10f) else Color.Transparent
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .background(rowBg)
            .audioSelectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = primaryLabel,
                style = MaterialTheme.typography.bodyLarge,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!secondaryLabel.isNullOrBlank()) {
                Text(
                    text = secondaryLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = stringResource(R.string.settings_language_selected_cd),
                tint = cs.secondary,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}
