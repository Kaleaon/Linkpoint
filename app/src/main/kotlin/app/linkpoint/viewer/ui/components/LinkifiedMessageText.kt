package app.linkpoint.viewer.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.tools.DetectedInlineLink
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.core.tools.ViewerAgentVerb
import app.linkpoint.core.tools.ViewerGroupVerb
import app.linkpoint.core.tools.ViewerUriAction
import app.linkpoint.viewer.KeywordAlertMatcher
import app.linkpoint.viewer.KeywordAlertScope
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.KeywordAlertStyleResolver
import app.linkpoint.viewer.theme.ResolvedKeywordAlertStyle
import app.linkpoint.viewer.theme.searchHighlightColors
import java.util.UUID

internal data class CachedLinkifiedMessage(
    val annotatedString: AnnotatedString,
    val links: List<DetectedInlineLink>,
    val hasKeywordMatches: Boolean,
)

/**
 * Shared Compose text renderer that linkifies SLURLs, `secondlife:///app/` URIs, `hop://` links,
 * and `http(s)://` URLs inline using [AnnotatedString] and [LinkAnnotation.Clickable].
 *
 * Caches parsed spans with `remember(messageId, rawText, linkColor)` to avoid regex work during
 * `LazyColumn` scrolling and exposes a long-press / accessibility context menu for copying the
 * full message or individual detected links to the system clipboard.
 */
@Composable
fun LinkifiedMessageText(
    messageId: Any,
    rawText: String,
    onLinkClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = Color.Unspecified,
    linkColor: Color = MaterialTheme.colorScheme.primary,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    resolveAgentName: ((UUID) -> String?)? = null,
    resolveGroupName: ((UUID) -> String?)? = null,
    keywordMatcher: KeywordAlertMatcher? = null,
    keywordScope: KeywordAlertScope? = null,
    keywordHighlightColor: Color = MaterialTheme.colorScheme.secondary,
    keywordAlertStyle: ResolvedKeywordAlertStyle? = null,
    ignoreKeywordScope: Boolean = false,
    searchQuery: String = "",
    activeSearchOccurrenceIndex: Int? = null,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val currentOnLinkClick by rememberUpdatedState(onLinkClick)
    var menuExpanded by remember { mutableStateOf(false) }

    val agentProfileFallback = stringResource(R.string.uri_label_resident_profile)
    val agentImFallback = stringResource(R.string.uri_label_message_resident)
    val groupInfoFallback = stringResource(R.string.uri_label_group_info)
    val groupChatFallback = stringResource(R.string.uri_label_group_chat)
    val parcelInfoFallback = stringResource(R.string.uri_label_parcel_info)
    val profileSuffix = stringResource(R.string.uri_label_profile_suffix)
    val groupSuffix = stringResource(R.string.uri_label_group_suffix)
    val copyMenuA11yLabel = stringResource(R.string.chat_link_open_copy_menu_a11y)
    val keywordAlertStateA11y = stringResource(R.string.chat_keyword_alert_state_a11y)
    val copyLinkLabel = stringResource(R.string.chat_link_copy_link)
    val copyMessageLabel = stringResource(R.string.chat_link_copy_message)
    val clipboardLabelMessage = stringResource(R.string.chat_link_clipboard_message_label)
    val clipboardLabelLink = stringResource(R.string.chat_link_clipboard_link_label)

    val effectiveKeywordStyle =
        remember(keywordAlertStyle, keywordHighlightColor, cs.surfaceContainer, cs.onSurface) {
            keywordAlertStyle ?: KeywordAlertStyleResolver.resolveFromAccent(
                rawAccent = keywordHighlightColor,
                baseSurface = cs.surfaceContainer,
                onSurface = cs.onSurface,
            )
        }
    val searchHighlight = remember(
        cs.secondary,
        cs.onSecondary,
        cs.secondaryContainer,
        cs.onSecondaryContainer,
        cs.surface,
        cs.surfaceContainerLow,
        cs.surfaceContainer,
        cs.surfaceContainerHigh,
        cs.onSurface,
        cs.onSurfaceVariant,
    ) {
        cs.searchHighlightColors()
    }

    val parsed =
        remember(
            messageId,
            rawText,
            linkColor,
            keywordMatcher,
            keywordScope,
            effectiveKeywordStyle,
            ignoreKeywordScope,
            searchQuery,
            activeSearchOccurrenceIndex,
            searchHighlight,
        ) {
            val detected = SlurlParser.extractInlineLinks(rawText)
            val keywordStyle = SpanStyle(
                color = effectiveKeywordStyle.spanForeground,
                fontWeight = FontWeight.Bold,
                textDecoration = TextDecoration.Underline,
                background = effectiveKeywordStyle.spanBackground,
            )
            val softSearchStyle = SpanStyle(
                background = searchHighlight.inactiveBackground,
                color = searchHighlight.inactiveForeground,
            )
            val activeSearchStyle = SpanStyle(
                background = searchHighlight.activeBackground,
                color = searchHighlight.activeForeground,
                fontWeight = FontWeight.SemiBold,
            )
            var hasKeywordMatches = false
            val annotated =
                buildAnnotatedString {
                    fun appendSegmentWithKeywords(segment: String) {
                        if (segment.isEmpty()) return
                        val matches = when {
                            keywordMatcher == null -> emptyList()
                            ignoreKeywordScope -> keywordMatcher.findMatchesForPreview(segment)
                            keywordScope != null -> keywordMatcher.findMatches(segment, keywordScope)
                            else -> emptyList()
                        }
                        if (matches.isNotEmpty()) {
                            hasKeywordMatches = true
                        }
                        val baseOffset = length
                        append(segment)
                        for (span in matches) {
                            addStyle(
                                style = keywordStyle,
                                start = baseOffset + span.start,
                                end = baseOffset + span.end,
                            )
                        }
                    }

                    if (detected.isEmpty()) {
                        appendSegmentWithKeywords(rawText)
                    } else {
                        var cursor = 0
                        detected.forEachIndexed { index, link ->
                            if (link.start > cursor) {
                                appendSegmentWithKeywords(rawText.substring(cursor, link.start))
                            }
                            val displayText =
                                formatInlineLinkLabel(
                                    link = link,
                                    resolveAgentName = resolveAgentName,
                                    resolveGroupName = resolveGroupName,
                                    agentProfileFallback = agentProfileFallback,
                                    agentImFallback = agentImFallback,
                                    groupInfoFallback = groupInfoFallback,
                                    groupChatFallback = groupChatFallback,
                                    parcelInfoFallback = parcelInfoFallback,
                                    profileSuffix = profileSuffix,
                                    groupSuffix = groupSuffix,
                                )
                            val spanStart = length
                            append(displayText)
                            val spanEnd = length
                            addLink(
                                clickable =
                                LinkAnnotation.Clickable(
                                    tag = "viewer_uri_$index",
                                    styles =
                                    TextLinkStyles(
                                        style =
                                        SpanStyle(
                                            color = linkColor,
                                            textDecoration = TextDecoration.Underline,
                                        ),
                                    ),
                                    linkInteractionListener = {
                                        currentOnLinkClick(link.rawUri)
                                    },
                                ),
                                start = spanStart,
                                end = spanEnd,
                            )
                            cursor = link.end
                        }
                        if (cursor < rawText.length) {
                            appendSegmentWithKeywords(rawText.substring(cursor))
                        }
                    }
                    if (searchQuery.isNotBlank()) {
                        val renderedText = toAnnotatedString().text
                        findCaseInsensitiveRanges(renderedText, searchQuery).forEachIndexed { occurrence, range ->
                            addStyle(
                                style = if (occurrence == activeSearchOccurrenceIndex) activeSearchStyle else softSearchStyle,
                                start = range.first,
                                end = range.last + 1,
                            )
                        }
                    }
                }
            CachedLinkifiedMessage(
                annotatedString = annotated,
                links = detected,
                hasKeywordMatches = hasKeywordMatches,
            )
        }

    Box(
        modifier =
        modifier
            .pointerInput(messageId, rawText) {
                detectTapGestures(
                    onLongPress = { menuExpanded = true },
                )
            }.semantics {
                if (parsed.hasKeywordMatches) {
                    stateDescription = keywordAlertStateA11y
                }
                customActions =
                    listOf(
                        CustomAccessibilityAction(label = copyMenuA11yLabel) {
                            menuExpanded = true
                            true
                        },
                    )
            },
    ) {
        Text(
            text = parsed.annotatedString,
            style = style,
            color = color,
            maxLines = maxLines,
            overflow = overflow,
        )

        ThemedDropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            modifier = Modifier.testTag("chat_link_copy_menu"),
        ) {
            if (parsed.links.size == 1) {
                val singleLink = parsed.links[0]
                ThemedDropdownMenuItem(
                    text = {
                        Text(
                            text = copyLinkLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurface,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Link,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    },
                    onClick = {
                        copyTextToClipboard(context, clipboardLabelLink, singleLink.rawUri)
                        menuExpanded = false
                    },
                    modifier =
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("chat_copy_link_action"),
                )
            } else if (parsed.links.size > 1) {
                parsed.links.forEachIndexed { idx, link ->
                    val shortTarget =
                        link.rawUri
                            .removePrefix("https://")
                            .removePrefix("http://")
                            .take(28)
                    val label = stringResource(R.string.chat_link_copy_specific_link, shortTarget)
                    ThemedDropdownMenuItem(
                        text = {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Link,
                                contentDescription = null,
                                tint = cs.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        },
                        onClick = {
                            copyTextToClipboard(context, clipboardLabelLink, link.rawUri)
                            menuExpanded = false
                        },
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("chat_copy_link_action_$idx"),
                    )
                }
            }
            ThemedDropdownMenuItem(
                text = {
                    Text(
                        text = copyMessageLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurface,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                },
                onClick = {
                    copyTextToClipboard(context, clipboardLabelMessage, rawText)
                    menuExpanded = false
                },
                modifier =
                Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("chat_copy_message_action"),
            )
        }
    }
}

private fun formatInlineLinkLabel(
    link: DetectedInlineLink,
    resolveAgentName: ((UUID) -> String?)?,
    resolveGroupName: ((UUID) -> String?)?,
    agentProfileFallback: String,
    agentImFallback: String,
    groupInfoFallback: String,
    groupChatFallback: String,
    parcelInfoFallback: String,
    profileSuffix: String,
    groupSuffix: String,
): String = when (val action = link.action) {
    is ViewerUriAction.Agent -> {
        val cachedName = resolveAgentName?.invoke(action.agentId)?.trim()?.takeIf { it.isNotEmpty() }
        if (cachedName != null) {
            "$cachedName ($profileSuffix)"
        } else {
            when (action.verb) {
                ViewerAgentVerb.IM -> agentImFallback
                ViewerAgentVerb.ABOUT, ViewerAgentVerb.INSPECT -> agentProfileFallback
            }
        }
    }

    is ViewerUriAction.Group -> {
        val cachedName = resolveGroupName?.invoke(action.groupId)?.trim()?.takeIf { it.isNotEmpty() }
        if (cachedName != null) {
            "$cachedName ($groupSuffix)"
        } else {
            when (action.verb) {
                ViewerGroupVerb.CHAT -> groupChatFallback
                ViewerGroupVerb.ABOUT, ViewerGroupVerb.INSPECT -> groupInfoFallback
            }
        }
    }

    is ViewerUriAction.Parcel -> {
        parcelInfoFallback
    }

    is ViewerUriAction.Teleport,
    is ViewerUriAction.WorldMap,
    is ViewerUriAction.Chat,
    is ViewerUriAction.WebUrl,
    -> {
        link.rawUri
    }
}

private fun copyTextToClipboard(
    context: Context,
    label: String,
    text: String,
) {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}
