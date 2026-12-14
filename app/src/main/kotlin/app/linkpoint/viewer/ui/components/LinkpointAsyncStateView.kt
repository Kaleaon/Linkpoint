package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpointLook

/**
 * Shared sizing, accessibility, and message resolution defaults for
 * [LinkpointAsyncStateContainer] and [LinkpointInlineStatusBanner].
 */
object LinkpointAsyncStateDefaults {
    val MIN_ACTION_TOUCH_TARGET: Dp = 48.dp
    val DEFAULT_LIVE_REGION: LiveRegionMode = LiveRegionMode.Polite

    fun resolveMessage(
        primary: String?,
        override: String?,
        fallback: String,
    ): String {
        val trimmedPrimary = primary?.trim().orEmpty()
        if (trimmedPrimary.isNotEmpty()) return trimmedPrimary
        val trimmedOverride = override?.trim().orEmpty()
        if (trimmedOverride.isNotEmpty()) return trimmedOverride
        return fallback
    }
}

/**
 * Reusable container for [AsyncLoadState] that wraps [LinkpointLoadingState] and [ThemedButton],
 * announces status updates politely to TalkBack via [linkpointPoliteStatus], and enforces a
 * 48.dp minimum touch target on recovery actions.
 */
@Composable
fun <T> LinkpointAsyncStateContainer(
    state: AsyncLoadState<T>,
    modifier: Modifier = Modifier,
    loadingLabel: String? = null,
    loadingLayout: LinkpointLoadingLayout = LinkpointLoadingLayout.Block,
    idleContent: (@Composable () -> Unit)? = null,
    emptyMessage: String? = null,
    emptyAction: (@Composable () -> Unit)? = null,
    timeoutMessage: String? = null,
    errorMessage: String? = null,
    retryLabel: String? = null,
    onRetry: (() -> Unit)? = null,
    testTagPrefix: String? = null,
    content: @Composable (T) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val defaultEmpty = stringResource(R.string.async_state_empty_default)
    val defaultTimeout = stringResource(R.string.async_state_timeout_default)
    val defaultError = stringResource(R.string.async_state_error_default)
    val resolvedRetryLabel = retryLabel ?: stringResource(R.string.action_retry)

    when (state) {
        is AsyncLoadState.Idle -> {
            idleContent?.invoke()
        }

        is AsyncLoadState.Loading -> {
            LinkpointLoadingState(
                modifier = modifier
                    .fillMaxWidth()
                    .then(
                        if (testTagPrefix != null) {
                            Modifier.testTag("${testTagPrefix}_loading")
                        } else {
                            Modifier
                        },
                    ),
                layout = loadingLayout,
                label = state.label ?: loadingLabel,
            )
        }

        is AsyncLoadState.Loaded -> {
            content(state.data)
        }

        is AsyncLoadState.Empty -> {
            val resolvedMessage = LinkpointAsyncStateDefaults.resolveMessage(
                primary = state.message,
                override = emptyMessage,
                fallback = defaultEmpty,
            )
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
                    .then(
                        if (testTagPrefix != null) {
                            Modifier.testTag("${testTagPrefix}_empty")
                        } else {
                            Modifier
                        },
                    ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = resolvedMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
                emptyAction?.invoke()
            }
        }

        is AsyncLoadState.TimedOut -> {
            val resolvedMessage = LinkpointAsyncStateDefaults.resolveMessage(
                primary = state.message,
                override = timeoutMessage,
                fallback = defaultTimeout,
            )
            AsyncFailureCard(
                message = resolvedMessage,
                isTimeout = true,
                retryLabel = resolvedRetryLabel,
                onRetry = onRetry,
                cardTag = testTagPrefix?.let { "${it}_timeout" },
                retryTag = testTagPrefix?.let { "${it}_retry" },
                modifier = modifier,
            )
        }

        is AsyncLoadState.Error -> {
            val resolvedMessage = LinkpointAsyncStateDefaults.resolveMessage(
                primary = state.message,
                override = errorMessage,
                fallback = defaultError,
            )
            AsyncFailureCard(
                message = resolvedMessage,
                isTimeout = false,
                retryLabel = resolvedRetryLabel,
                onRetry = onRetry,
                cardTag = testTagPrefix?.let { "${it}_error" },
                retryTag = testTagPrefix?.let { "${it}_retry" },
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun AsyncFailureCard(
    message: String,
    isTimeout: Boolean,
    retryLabel: String,
    onRetry: (() -> Unit)?,
    cardTag: String?,
    retryTag: String?,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val borderStroke = if (look.cardBorder != null) {
        BorderStroke(look.controlBorderWidth, cs.error.copy(alpha = 0.45f))
    } else {
        null
    }
    ThemedCard(
        containerColor = cs.errorContainer,
        contentColor = cs.onErrorContainer,
        border = borderStroke,
        useDefaultBorder = false,
        accentBarColor = cs.error,
        modifier = modifier
            .fillMaxWidth()
            .then(if (cardTag != null) Modifier.testTag(cardTag) else Modifier),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (isTimeout) Icons.Filled.Schedule else Icons.Filled.ErrorOutline,
                contentDescription = null,
                tint = cs.onErrorContainer,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onErrorContainer,
                modifier = Modifier
                    .weight(1f)
                    .linkpointPoliteStatus(),
            )
            if (onRetry != null) {
                ThemedButton(
                    onClick = onRetry,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(
                            minWidth = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                            minHeight = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                        )
                        .then(if (retryTag != null) Modifier.testTag(retryTag) else Modifier),
                ) {
                    Text(retryLabel)
                }
            }
        }
    }
}

/**
 * Reusable inline status banner for [AsyncActionFeedback].
 *
 * Announces status updates politely to TalkBack via [linkpointPoliteStatus] and enforces
 * 48.dp minimum touch targets on optional Retry and Dismiss actions.
 */
@Composable
fun LinkpointInlineStatusBanner(
    feedback: AsyncActionFeedback,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    retryLabel: String? = null,
    dismissLabel: String? = null,
    testTag: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    when (feedback) {
        is AsyncActionFeedback.Idle -> Unit

        is AsyncActionFeedback.Running -> {
            LinkpointLoadingState(
                modifier = modifier
                    .fillMaxWidth()
                    .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
                layout = LinkpointLoadingLayout.Inline,
                label = feedback.label ?: stringResource(R.string.loading_state_default),
            )
        }

        is AsyncActionFeedback.Success,
        is AsyncActionFeedback.Error,
        -> {
            val isError = feedback is AsyncActionFeedback.Error
            val message = when (feedback) {
                is AsyncActionFeedback.Error -> feedback.message
                is AsyncActionFeedback.Success -> feedback.message
            }
            val look = LocalLinkpointLook.current
            val containerColor = if (isError) cs.errorContainer else cs.primaryContainer
            val contentColor = if (isError) cs.onErrorContainer else cs.onPrimaryContainer
            val accentColor = if (isError) cs.error else cs.primary
            val borderStroke = if (look.cardBorder != null) {
                BorderStroke(look.controlBorderWidth, accentColor.copy(alpha = 0.45f))
            } else {
                null
            }
            val resolvedRetry = retryLabel ?: stringResource(R.string.action_retry)
            val resolvedDismiss = dismissLabel ?: stringResource(R.string.social_info_dismiss)

            ThemedCard(
                containerColor = containerColor,
                contentColor = contentColor,
                border = borderStroke,
                useDefaultBorder = false,
                accentBarColor = accentColor,
                modifier = modifier
                    .fillMaxWidth()
                    .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (isError) Icons.Filled.ErrorOutline else Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor,
                        modifier = Modifier
                            .weight(1f)
                            .linkpointPoliteStatus(),
                    )
                    if (isError && onRetry != null) {
                        ThemedButton(
                            onClick = onRetry,
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier.defaultMinSize(
                                minWidth = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                                minHeight = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                            ),
                        ) {
                            Text(resolvedRetry)
                        }
                    }
                    if (onDismiss != null) {
                        ThemedButton(
                            onClick = onDismiss,
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier.defaultMinSize(
                                minWidth = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                                minHeight = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                            ),
                        ) {
                            Text(resolvedDismiss)
                        }
                    }
                }
            }
        }
    }
}
