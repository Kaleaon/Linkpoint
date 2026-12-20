package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.rememberWindowWidthDp
import java.util.Locale

/**
 * Pure, JVM-testable contract helpers for [ThemedCommerceConfirmationDialog] matching the
 * canonical `commerce-confirmation-modal` archetype (`backdropTap: false`, `swipeDownOnPhone: false`,
 * `escapeKey: true`, `2.dp` warning top border, and responsive phone / `440.dp` tablet / `460.dp`
 * desktop widths).
 */
object CommerceConfirmationDialogDefaults {
    val PHONE_HORIZONTAL_MARGIN: Dp = 24.dp
    val MIN_PHONE_DIALOG_WIDTH: Dp = 280.dp
    val TABLET_MIN_WIDTH: Dp = 600.dp
    val DESKTOP_MIN_WIDTH: Dp = 840.dp
    val TABLET_MAX_WIDTH: Dp = 440.dp
    val DESKTOP_MAX_WIDTH: Dp = 460.dp
    val TOP_WARNING_BORDER_HEIGHT: Dp = 2.dp

    const val WARNING_BORDER_TEST_TAG: String = "commerce_dialog_warning_border"
    const val WARNING_ICON_TEST_TAG: String = "commerce_dialog_warning_icon"

    /**
     * Enforces explicit confirmation for irreversible Linden Dollar commerce flows:
     * backdrop taps never dismiss (`dismissOnClickOutside = false`), while system Back and
     * keyboard Escape remain enabled whenever [canDismiss] is true.
     */
    fun dialogProperties(canDismiss: Boolean = true): DialogProperties = DialogProperties(
        usePlatformDefaultWidth = false,
        dismissOnClickOutside = false,
        dismissOnBackPress = canDismiss,
        decorFitsSystemWindows = false,
    )

    /**
     * Computes adaptive dialog width from [windowWidthDp]:
     * - Phones (`< 600.dp`): full viewport width minus `24.dp` margin (clamped to >= `280.dp`).
     * - Tablets (`600.dp..839.dp`): centered dialog capped at `440.dp`.
     * - Desktops (`>= 840.dp`): centered dialog capped at `460.dp`.
     */
    fun adaptiveMaxWidth(windowWidthDp: Dp): Dp = when {
        windowWidthDp <= 0.dp -> TABLET_MAX_WIDTH
        windowWidthDp >= DESKTOP_MIN_WIDTH -> DESKTOP_MAX_WIDTH
        windowWidthDp >= TABLET_MIN_WIDTH -> TABLET_MAX_WIDTH
        else -> (windowWidthDp - PHONE_HORIZONTAL_MARGIN).coerceAtLeast(MIN_PHONE_DIALOG_WIDTH)
    }

    /** Formats a signed L$ integer using [formatNumber], preserving `-L$ X` for negative balances. */
    fun formatSignedLinden(
        amount: Int,
        locale: Locale = Locale.getDefault(),
        formatNumber: (Int) -> String = { LocaleFormatters.formatInteger(it, locale) },
    ): String {
        val raw = if (amount < 0) {
            "-L$ ${formatNumber(-amount)}"
        } else {
            "L$ ${formatNumber(amount)}"
        }
        return LocaleFormatters.isolateLtr(raw, locale)
    }
}

/**
 * Shared confirmation dialog shell for all four irreversible Linden Dollar commerce flows
 * (`BuyLandModal`, `SellLandModal`, `LindenPaymentModal`, and `ObjectBuySheet`).
 *
 * Wraps [ThemedDialog] with:
 * - `dismissOnClickOutside = false` and `dismissOnBackPress = canDismiss`
 * - `LocalLinkpoint.current.warn` accent chrome, a `2.dp` top warning border, and a
 *   warning-tinted header icon
 * - Adaptive width via [rememberWindowWidthDp] (full width minus `24.dp` on phones, `440.dp` on
 *   tablets, `460.dp` on desktops)
 */
@Composable
fun ThemedCommerceConfirmationDialog(
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    showCloseButton: Boolean = true,
    closeTestTag: String? = null,
    closeContentDescription: String? = null,
    headerActions: (@Composable () -> Unit)? = null,
    scrollableBody: Boolean = true,
    equalWidthButtons: Boolean = false,
    maxHeight: Dp = 680.dp,
    paneTitleText: String = title,
    playTransitionSound: Boolean = true,
    canDismiss: Boolean = true,
    dismissOnBackPress: Boolean = canDismiss,
    onDismissBlocked: (() -> Unit)? = null,
    headerFocusRequester: FocusRequester = remember { FocusRequester() },
    restoreFocusRequester: FocusRequester? = null,
    focusKey: Any? = Unit,
    dismissButton: (@Composable RowScope.() -> Unit)? = null,
    confirmButton: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val lp = LocalLinkpoint.current
    val cs = MaterialTheme.colorScheme
    val windowWidthDp = rememberWindowWidthDp()
    val adaptiveMaxWidth = CommerceConfirmationDialogDefaults.adaptiveMaxWidth(windowWidthDp)
    val properties = CommerceConfirmationDialogDefaults.dialogProperties(canDismiss = dismissOnBackPress)

    ThemedDialog(
        title = title,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        subtitle = subtitle,
        accentColor = lp.warn,
        showCloseButton = showCloseButton,
        closeTestTag = closeTestTag,
        closeContentDescription = closeContentDescription,
        headerActions = headerActions,
        scrollableBody = scrollableBody,
        equalWidthButtons = equalWidthButtons,
        maxWidth = adaptiveMaxWidth,
        maxHeight = maxHeight,
        widthFraction = 1f,
        paneTitleText = paneTitleText,
        properties = properties,
        playTransitionSound = playTransitionSound,
        canDismiss = canDismiss,
        onDismissBlocked = onDismissBlocked,
        headerFocusRequester = headerFocusRequester,
        restoreFocusRequester = restoreFocusRequester,
        focusKey = focusKey,
        topAccentBarHeight = CommerceConfirmationDialogDefaults.TOP_WARNING_BORDER_HEIGHT,
        topAccentBarTestTag = CommerceConfirmationDialogDefaults.WARNING_BORDER_TEST_TAG,
        leadingHeaderContent = {
            val badgeLook = LocalLinkpointLook.current
            ThemedSurface(
                role = ThemedSurfaceRole.BADGE,
                containerColor = cs.surfaceContainerHigh,
                border = BorderStroke(badgeLook.controlBorderWidth.coerceAtLeast(1.dp), lp.warn.copy(alpha = 0.5f)),
                modifier = Modifier
                    .size(30.dp)
                    .testTag(CommerceConfirmationDialogDefaults.WARNING_ICON_TEST_TAG),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.WarningAmber,
                        contentDescription = null,
                        tint = lp.warn,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        },
        dismissButton = dismissButton,
        confirmButton = confirmButton,
        content = content,
    )
}

/**
 * Shared itemized ledger breakdown card rendered inside [ThemedCommerceConfirmationDialog]
 * showing Amount, Current Balance, and Projected Balance rows plus an optional warning callout.
 */
@Composable
fun CommerceLedgerBreakdownCard(
    amountValue: String,
    currentBalanceValue: String,
    projectedBalanceValue: String,
    modifier: Modifier = Modifier,
    amountLabel: String = stringResource(R.string.commerce_ledger_amount),
    currentBalanceLabel: String = stringResource(R.string.commerce_linden_payment_modal_current_balance),
    projectedBalanceLabel: String = stringResource(R.string.commerce_ledger_projected_balance),
    amountTestTag: String? = null,
    currentBalanceTestTag: String? = null,
    projectedBalanceTestTag: String? = null,
    amountIsError: Boolean = false,
    currentBalanceIsError: Boolean = false,
    projectedBalanceIsError: Boolean = false,
    currentBalanceTrailingAction: (@Composable () -> Unit)? = null,
    warningCallout: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    ThemedSurface(
        role = ThemedSurfaceRole.CARD,
        containerColor = cs.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = amountLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = amountValue,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (amountIsError) cs.error else cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (amountTestTag != null) Modifier.testTag(amountTestTag) else Modifier,
                )
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (currentBalanceTrailingAction != null) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = currentBalanceLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                        )
                        Text(
                            text = currentBalanceValue,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            color = if (currentBalanceIsError) cs.error else cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = if (currentBalanceTestTag != null) {
                                Modifier.testTag(currentBalanceTestTag)
                            } else {
                                Modifier
                            },
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    currentBalanceTrailingAction()
                } else {
                    Text(
                        text = currentBalanceLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = currentBalanceValue,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        color = if (currentBalanceIsError) cs.error else cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (currentBalanceTestTag != null) {
                            Modifier.testTag(currentBalanceTestTag)
                        } else {
                            Modifier
                        },
                    )
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = projectedBalanceLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = projectedBalanceValue,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (projectedBalanceIsError) cs.error else cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (projectedBalanceTestTag != null) {
                        Modifier.testTag(projectedBalanceTestTag)
                    } else {
                        Modifier
                    },
                )
            }

            if (warningCallout != null) {
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                warningCallout()
            }
        }
    }
}
