package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.CheckboxControlStyle
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.RadioControlStyle
import app.linkpoint.viewer.theme.SliderThumbStyle
import app.linkpoint.viewer.theme.SliderTrackStyle
import app.linkpoint.viewer.theme.SwitchControlStyle

/**
 * Skin-native visual indicator for [ThemedSwitchRow].
 * Interactive semantics (`Role.Switch`, `toggleable`, >= 48dp hit target, and haptics) remain on
 * the parent [ThemedSwitchRow] so TalkBack and Switch Access behavior is strictly preserved across
 * all 17 Linkpoint Layout Packs.
 */
@Composable
fun SkinSwitchIndicator(
    checked: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val resolved = LocalLinkpointLook.current
    val profile = resolved.controlProfile
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val disabledAlpha = if (enabled) 1f else ThemedControlStateTokens.DISABLED_ALPHA

    when (profile.switchStyle) {
        SwitchControlStyle.TERMINAL_BRACKET -> {
            val fill = if (checked) cs.primary else cs.background
            val fg = if (checked) {
                ColorContrast.bestOnColor(fill, cs.onPrimary, cs.background, ColorContrast.WCAG_AA_TEXT)
            } else {
                cs.onSurfaceVariant
            }
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .clip(RoundedCornerShape(2.dp))
                    .background(fill)
                    .border(1.5.dp, if (checked) cs.primary else cs.primary.copy(alpha = 0.55f), RoundedCornerShape(2.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag("skin_switch_terminal"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(
                        if (checked) {
                            R.string.shell_skin_switch_terminal_on
                        } else {
                            R.string.shell_skin_switch_terminal_off
                        },
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = fg,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        SwitchControlStyle.METRO_BLOCK -> {
            // Authentic Windows Phone 7 / Metro 0dp rectangular toggle switch
            Row(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .testTag("skin_switch_metro"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(
                        if (checked) {
                            R.string.shell_skin_switch_metro_on
                        } else {
                            R.string.shell_skin_switch_metro_off
                        },
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (checked) cs.primary else cs.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(
                    modifier = Modifier
                        .size(width = 48.dp, height = 22.dp)
                        .border(2.dp, cs.onSurface, RectangleShape)
                        .padding(3.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(if (checked) cs.primary else Color.Transparent),
                    )
                    Box(
                        modifier = Modifier
                            .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                            .width(12.dp)
                            .fillMaxHeight()
                            .background(cs.onSurface),
                    )
                }
            }
        }

        SwitchControlStyle.LCARS_PILL -> {
            // LCARS pill ON/OFF toggle matching approved Stitch design
            val pillShape = RoundedCornerShape(999.dp)
            val trackBg = if (checked) cs.primary else cs.surfaceContainerHigh
            val trackFg = ColorContrast.bestOnColor(trackBg, cs.onPrimary, cs.onSurface, ColorContrast.WCAG_AA_TEXT)
            Row(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .defaultMinSize(minWidth = 64.dp, minHeight = 28.dp)
                    .clip(pillShape)
                    .background(trackBg)
                    .border(1.dp, if (checked) cs.primary else cs.outlineVariant, pillShape)
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            ) {
                if (checked) {
                    Text(
                        text = stringResource(R.string.shell_skin_switch_on),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = trackFg,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("skin_switch_lcars"),
                    )
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(trackFg),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(trackFg),
                    )
                    Text(
                        text = stringResource(R.string.shell_skin_switch_off),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = trackFg,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("skin_switch_lcars"),
                    )
                }
            }
        }

        SwitchControlStyle.STARGATE_CHAMFER -> {
            val shape = ChamferedCornerShape(4.dp)
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(width = 48.dp, height = 24.dp)
                    .clip(shape)
                    .background(if (checked) cs.primaryContainer else cs.surfaceContainerHigh)
                    .border(1.25.dp, if (checked) cs.primary else cs.outlineVariant, shape)
                    .padding(3.dp)
                    .testTag("skin_switch_stargate"),
            ) {
                Box(
                    modifier = Modifier
                        .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                        .size(width = 18.dp, height = 16.dp)
                        .clip(ChamferedCornerShape(3.dp))
                        .background(if (checked) cs.primary else cs.onSurfaceVariant),
                )
            }
        }

        SwitchControlStyle.WINAMP_LED -> {
            Row(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .bevel3DFrame(raised = !checked, thickness = 1.5.dp)
                    .background(if (checked) cs.surfaceContainerHighest else cs.surfaceContainer)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag("skin_switch_winamp"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (checked) cs.primary else cs.outlineVariant.copy(alpha = 0.5f)),
                )
                Text(
                    text = stringResource(
                        if (checked) R.string.shell_skin_switch_on else R.string.shell_skin_switch_off,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (checked) cs.primary else cs.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        SwitchControlStyle.WIN95_BEVEL -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .bevel3DFrame(raised = !checked, thickness = 1.5.dp)
                    .background(if (checked) cs.primaryContainer else cs.surfaceContainer)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .testTag("skin_switch_win95"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(
                        if (checked) R.string.shell_skin_switch_on else R.string.shell_skin_switch_off,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (checked) cs.onPrimaryContainer else cs.onSurface,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        SwitchControlStyle.AQUA_GEL -> {
            val pillShape = RoundedCornerShape(999.dp)
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(width = 48.dp, height = 26.dp)
                    .then(
                        if (checked) {
                            Modifier.macAquaGel(tint = cs.primary, cornerRadius = 13.dp)
                        } else {
                            Modifier
                                .clip(pillShape)
                                .background(cs.surfaceContainerHighest.copy(alpha = 0.78f))
                                .border(1.dp, cs.outlineVariant.copy(alpha = 0.65f), pillShape)
                        },
                    )
                    .padding(3.dp)
                    .testTag("skin_switch_glass"),
            ) {
                Box(
                    modifier = Modifier
                        .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    lp.specularHighlight,
                                    cs.surfaceContainerHigh,
                                ),
                            ),
                        )
                        .border(0.75.dp, lp.specularHighlight.copy(alpha = 0.7f), CircleShape),
                )
            }
        }

        SwitchControlStyle.XMB_LINE -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(width = 44.dp, height = 20.dp)
                    .testTag("skin_switch_xmb"),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(if (checked) cs.primary else cs.outlineVariant.copy(alpha = 0.6f)),
                )
                Box(
                    modifier = Modifier
                        .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(if (checked) cs.primary else cs.surfaceContainerHighest)
                        .border(1.5.dp, lp.specularHighlight.copy(alpha = if (checked) 0.9f else 0.45f), CircleShape),
                )
            }
        }

        SwitchControlStyle.SWISS_HAIRLINE -> {
            // International Typographic Style: 0dp hairline-bordered switch with rectangular thumb
            val trackBg = if (checked) resolved.controlTrackOn else resolved.controlTrackOff
            val thumbBg = if (checked) resolved.controlThumbOn else resolved.controlThumbOff
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(width = 46.dp, height = 24.dp)
                    .clip(resolved.controlTrackShape)
                    .background(trackBg)
                    .border(1.dp, if (checked) resolved.controlTrackOn else resolved.controlBorder, resolved.controlTrackShape)
                    .padding(3.dp)
                    .testTag("skin_switch_swiss"),
            ) {
                Box(
                    modifier = Modifier
                        .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                        .size(width = 16.dp, height = 16.dp)
                        .clip(resolved.controlThumbShape)
                        .background(thumbBg),
                )
            }
        }

        SwitchControlStyle.BRUTALIST_BLOCK -> {
            // Raw Brutalist 0dp hard-bordered rectangular switch matching approved Stitch design
            val trackBg = if (checked) resolved.controlTrackOn else resolved.controlTrackOff
            val thumbBg = if (checked) resolved.controlThumbOn else resolved.controlThumbOff
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(width = 46.dp, height = 24.dp)
                    .clip(resolved.controlTrackShape)
                    .background(trackBg)
                    .border(resolved.controlBorderWidth, resolved.controlBorder, resolved.controlTrackShape)
                    .padding(2.dp)
                    .testTag("skin_switch_brutalist"),
            ) {
                Box(
                    modifier = Modifier
                        .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                        .size(16.dp)
                        .clip(resolved.controlThumbShape)
                        .background(thumbBg)
                        .border(1.dp, resolved.controlBorder, resolved.controlThumbShape),
                )
            }
        }

        SwitchControlStyle.SKEUOMORPH_GROOVE -> {
            // Tactile rounded switch with recessed groove and raised circular thumb
            val trackBg = if (checked) resolved.controlTrackOn else resolved.controlTrackOff
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(width = 50.dp, height = 28.dp)
                    .clip(resolved.controlTrackShape)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                trackBg.copy(alpha = 0.85f),
                                trackBg,
                            ),
                        ),
                    )
                    .border(1.dp, if (checked) resolved.controlTrackOn else resolved.controlBorder, resolved.controlTrackShape)
                    .padding(3.dp)
                    .testTag("skin_switch_skeuomorph"),
            ) {
                Box(
                    modifier = Modifier
                        .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                        .size(20.dp)
                        .clip(resolved.controlThumbShape)
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    lp.specularHighlight,
                                    cs.surfaceContainerHigh,
                                ),
                            ),
                        )
                        .border(1.dp, resolved.controlBorder.copy(alpha = 0.7f), resolved.controlThumbShape),
                )
            }
        }

        SwitchControlStyle.CYBERPUNK_HUD -> {
            // Cyberpunk HUD chamfered wireframe switch
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(width = 48.dp, height = 24.dp)
                    .clip(resolved.controlTrackShape)
                    .background(if (checked) cs.primaryContainer else cs.surfaceContainerLowest)
                    .border(1.25.dp, if (checked) cs.primary else resolved.controlBorder, resolved.controlTrackShape)
                    .padding(3.dp)
                    .testTag("skin_switch_cyberpunk"),
            ) {
                Box(
                    modifier = Modifier
                        .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                        .size(width = 18.dp, height = 16.dp)
                        .clip(resolved.controlThumbShape)
                        .background(if (checked) cs.primary else cs.secondary),
                )
            }
        }

        SwitchControlStyle.ART_DECO_DIAMOND -> {
            // Art Deco architectural rule switch with rotated diamond thumb
            val trackBg = if (checked) resolved.controlTrackOn else resolved.controlTrackOff
            val thumbBg = if (checked) resolved.controlThumbOn else resolved.controlThumbOff
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(width = 48.dp, height = 24.dp)
                    .clip(resolved.controlTrackShape)
                    .background(trackBg)
                    .border(resolved.controlBorderWidth, if (checked) resolved.controlTrackOn else resolved.controlBorder, resolved.controlTrackShape)
                    .padding(horizontal = 4.dp, vertical = 3.dp)
                    .testTag("skin_switch_artdeco"),
            ) {
                Box(
                    modifier = Modifier
                        .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                        .size(14.dp)
                        .rotate(45f)
                        .clip(resolved.controlThumbShape)
                        .background(thumbBg),
                )
            }
        }

        SwitchControlStyle.EDITORIAL_RULE -> {
            // Press editorial switch with hairline rule framing and crisp square block thumb
            val trackBg = if (checked) resolved.controlTrackOn else resolved.controlTrackOff
            val thumbBg = if (checked) resolved.controlThumbOn else resolved.controlThumbOff
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(width = 46.dp, height = 24.dp)
                    .clip(resolved.controlTrackShape)
                    .background(trackBg)
                    .border(1.dp, if (checked) resolved.controlTrackOn else resolved.controlBorder, resolved.controlTrackShape)
                    .padding(3.dp)
                    .testTag("skin_switch_editorial"),
            ) {
                Box(
                    modifier = Modifier
                        .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                        .size(width = 16.dp, height = 16.dp)
                        .clip(resolved.controlThumbShape)
                        .background(thumbBg),
                )
            }
        }

        SwitchControlStyle.ORBITAL_BEACON -> {
            // Orbital HUD capsule canopy switch with illuminated beacon thumb
            val trackBg = if (checked) resolved.controlTrackOn else resolved.controlTrackOff
            val thumbBg = if (checked) resolved.controlThumbOn else resolved.controlThumbOff
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(width = 48.dp, height = 26.dp)
                    .clip(resolved.controlTrackShape)
                    .background(trackBg)
                    .border(1.25.dp, if (checked) cs.primary else resolved.controlBorder, resolved.controlTrackShape)
                    .padding(3.dp)
                    .testTag("skin_switch_orbital"),
            ) {
                Box(
                    modifier = Modifier
                        .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                        .size(18.dp)
                        .clip(resolved.controlThumbShape)
                        .background(thumbBg)
                        .border(1.dp, if (checked) lp.specularHighlight.copy(alpha = 0.75f) else Color.Transparent, resolved.controlThumbShape),
                )
            }
        }

        SwitchControlStyle.COMPACT_CAPSULE -> {
            // Ultra-slim compact dock switch conserving horizontal chrome
            val trackBg = if (checked) resolved.controlTrackOn else resolved.controlTrackOff
            val thumbBg = if (checked) resolved.controlThumbOn else resolved.controlThumbOff
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(width = 42.dp, height = 22.dp)
                    .clip(resolved.controlTrackShape)
                    .background(trackBg)
                    .border(1.dp, if (checked) resolved.controlTrackOn else resolved.controlBorder, resolved.controlTrackShape)
                    .padding(2.dp)
                    .testTag("skin_switch_compact"),
            ) {
                Box(
                    modifier = Modifier
                        .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                        .size(16.dp)
                        .clip(resolved.controlThumbShape)
                        .background(thumbBg),
                )
            }
        }

        SwitchControlStyle.M3_EXPRESSIVE_PILL -> {
            // Bold M3 Expressive pill switch with emphasized thumb scale contrast
            val trackBg = if (checked) resolved.controlTrackOn else resolved.controlTrackOff
            val thumbBg = if (checked) resolved.controlThumbOn else resolved.controlThumbOff
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(width = 52.dp, height = 28.dp)
                    .clip(resolved.controlTrackShape)
                    .background(trackBg)
                    .border(if (checked) 1.5.dp else resolved.controlBorderWidth, if (checked) resolved.controlTrackOn else resolved.controlBorder, resolved.controlTrackShape)
                    .padding(horizontal = 4.dp, vertical = 3.dp)
                    .testTag("skin_switch_m3_expressive"),
            ) {
                Box(
                    modifier = Modifier
                        .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                        .size(if (checked) 20.dp else 16.dp)
                        .clip(resolved.controlThumbShape)
                        .background(thumbBg),
                )
            }
        }

        SwitchControlStyle.DOCK_PILL -> {
            // Polished floating dock pill switch
            val trackBg = if (checked) resolved.controlTrackOn else resolved.controlTrackOff
            val thumbBg = if (checked) resolved.controlThumbOn else resolved.controlThumbOff
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(width = 48.dp, height = 26.dp)
                    .clip(resolved.controlTrackShape)
                    .background(trackBg)
                    .border(resolved.controlBorderWidth, if (checked) resolved.controlTrackOn else resolved.controlBorder, resolved.controlTrackShape)
                    .padding(3.dp)
                    .testTag("skin_switch_polished"),
            ) {
                Box(
                    modifier = Modifier
                        .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                        .size(18.dp)
                        .clip(resolved.controlThumbShape)
                        .background(thumbBg),
                )
            }
        }
    }
}

/**
 * Skin-native visual indicator for [ThemedCheckboxRow].
 */
@Composable
fun SkinCheckboxIndicator(
    checked: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val resolved = LocalLinkpointLook.current
    val profile = resolved.controlProfile
    val cs = MaterialTheme.colorScheme
    val disabledAlpha = if (enabled) 1f else ThemedControlStateTokens.DISABLED_ALPHA

    when (profile.checkboxStyle) {
        CheckboxControlStyle.TERMINAL_BOX -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (checked) cs.primary else cs.background)
                    .border(1.5.dp, cs.primary, RoundedCornerShape(2.dp))
                    .testTag("skin_checkbox_terminal"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    val fg = ColorContrast.bestOnColor(cs.primary, cs.onPrimary, cs.background, ColorContrast.WCAG_AA_TEXT)
                    Icon(Icons.Filled.Check, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
                }
            }
        }

        CheckboxControlStyle.METRO_SQUARE -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .background(if (checked) cs.primary else Color.Transparent, RectangleShape)
                    .border(2.dp, if (checked) cs.primary else cs.onSurface, RectangleShape)
                    .testTag("skin_checkbox_metro"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = cs.onPrimary, modifier = Modifier.size(14.dp))
                }
            }
        }

        CheckboxControlStyle.LCARS_PILL -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(width = 24.dp, height = 18.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (checked) cs.primary else cs.background)
                    .border(1.5.dp, cs.primary, RoundedCornerShape(999.dp))
                    .testTag("skin_checkbox_lcars"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = cs.onPrimary, modifier = Modifier.size(12.dp))
                }
            }
        }

        CheckboxControlStyle.STARGATE_CHAMFER -> {
            val shape = ChamferedCornerShape(4.dp)
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(shape)
                    .background(if (checked) cs.primary else cs.surfaceContainerLow)
                    .border(1.25.dp, if (checked) cs.primary else cs.outlineVariant, shape)
                    .testTag("skin_checkbox_stargate"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = cs.onPrimary, modifier = Modifier.size(13.dp))
                }
            }
        }

        CheckboxControlStyle.WIN95_INSET -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(18.dp)
                    .bevel3DFrame(raised = false, thickness = 1.5.dp)
                    .background(cs.surface)
                    .testTag("skin_checkbox_win95"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = cs.onSurface, modifier = Modifier.size(13.dp))
                }
            }
        }

        CheckboxControlStyle.WINAMP_LED -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(18.dp)
                    .bevel3DFrame(raised = false, thickness = 1.dp)
                    .background(cs.background)
                    .testTag("skin_checkbox_winamp"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .background(cs.primary),
                    )
                }
            }
        }

        CheckboxControlStyle.AQUA_GEL -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(21.dp)
                    .then(
                        if (checked) {
                            Modifier.macAquaGel(tint = cs.primary, cornerRadius = 6.dp)
                        } else {
                            Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(cs.surfaceContainerHighest.copy(alpha = 0.72f))
                                .border(1.dp, cs.outlineVariant, RoundedCornerShape(6.dp))
                        },
                    )
                    .testTag("skin_checkbox_glass"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = cs.onPrimary, modifier = Modifier.size(14.dp))
                }
            }
        }

        CheckboxControlStyle.ART_DECO_DIAMOND -> {
            // Art Deco geometric rotated diamond checkbox
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .testTag("skin_checkbox_artdeco"),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .rotate(45f)
                        .background(if (checked) cs.primary else Color.Transparent)
                        .border(1.5.dp, if (checked) cs.primary else cs.outlineVariant),
                )
            }
        }

        CheckboxControlStyle.XMB_GLOW -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (checked) cs.primary.copy(alpha = 0.25f) else Color.Transparent)
                    .border(1.5.dp, if (checked) cs.primary else cs.outlineVariant, RoundedCornerShape(5.dp))
                    .testTag("skin_checkbox_xmb"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = cs.primary, modifier = Modifier.size(14.dp))
                }
            }
        }

        CheckboxControlStyle.SWISS_HAIRLINE -> {
            // International Typographic Style crisp 0dp square with 1dp hairline border
            val borderColor = if (checked) resolved.controlTrackOn else resolved.controlBorder
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .background(if (checked) resolved.controlTrackOn else Color.Transparent, RectangleShape)
                    .border(1.dp, borderColor, RectangleShape)
                    .testTag("skin_checkbox_swiss"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = null,
                        tint = resolved.controlThumbOn,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }

        CheckboxControlStyle.BRUTALIST_BLOCK -> {
            // Raw brutalist 0dp block with heavy 2dp border
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .background(if (checked) resolved.controlTrackOn else Color.Transparent, RectangleShape)
                    .border(resolved.controlBorderWidth.coerceAtLeast(2.dp), resolved.controlBorder, RectangleShape)
                    .testTag("skin_checkbox_brutalist"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = null,
                        tint = resolved.controlThumbOn,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }

        CheckboxControlStyle.SKEUOMORPH_WELL -> {
            // Tactile rounded inset well with recessed vertical gradient & beveled rim
            val wellShape = resolved.checkboxShape
            val wellBrush = if (checked) {
                Brush.verticalGradient(
                    listOf(
                        resolved.controlTrackOn.copy(alpha = 0.88f),
                        resolved.controlTrackOn,
                    ),
                )
            } else {
                Brush.verticalGradient(
                    listOf(
                        cs.surfaceContainerHigh,
                        cs.surfaceContainerLowest,
                    ),
                )
            }
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(wellShape)
                    .background(wellBrush)
                    .border(1.5.dp, if (checked) resolved.controlTrackOn else resolved.controlBorder, wellShape)
                    .testTag("skin_checkbox_skeuomorph"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = null,
                        tint = resolved.controlThumbOn,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }

        CheckboxControlStyle.CYBERPUNK_HUD -> {
            // Chamfered HUD frame with high-contrast telemetry border
            val hudShape = resolved.checkboxShape
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(hudShape)
                    .background(if (checked) resolved.controlTrackOn else cs.surfaceContainerLowest)
                    .border(1.5.dp, if (checked) cs.primary else resolved.controlBorder, hudShape)
                    .testTag("skin_checkbox_cyberpunk"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = null,
                        tint = resolved.controlThumbOn,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }

        CheckboxControlStyle.EDITORIAL_RULE -> {
            val boxShape = resolved.checkboxShape
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(boxShape)
                    .background(if (checked) resolved.controlTrackOn else Color.Transparent)
                    .border(1.dp, if (checked) resolved.controlTrackOn else resolved.controlBorder, boxShape)
                    .testTag("skin_checkbox_editorial"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = resolved.controlThumbOn, modifier = Modifier.size(14.dp))
                }
            }
        }

        CheckboxControlStyle.ORBITAL_BEACON -> {
            val boxShape = resolved.checkboxShape
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(boxShape)
                    .background(if (checked) resolved.controlTrackOn else cs.surfaceContainerLow)
                    .border(1.5.dp, if (checked) cs.primary else resolved.controlBorder, boxShape)
                    .testTag("skin_checkbox_orbital"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = resolved.controlThumbOn, modifier = Modifier.size(14.dp))
                }
            }
        }

        CheckboxControlStyle.COMPACT_ROUNDED -> {
            val boxShape = resolved.checkboxShape
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(18.dp)
                    .clip(boxShape)
                    .background(if (checked) resolved.controlTrackOn else Color.Transparent)
                    .border(1.25.dp, if (checked) resolved.controlTrackOn else resolved.controlBorder, boxShape)
                    .testTag("skin_checkbox_compact"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = resolved.controlThumbOn, modifier = Modifier.size(12.dp))
                }
            }
        }

        CheckboxControlStyle.M3_EXPRESSIVE_BOX -> {
            val boxShape = resolved.checkboxShape
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(22.dp)
                    .clip(boxShape)
                    .background(if (checked) resolved.controlTrackOn else Color.Transparent)
                    .border(2.dp, if (checked) resolved.controlTrackOn else resolved.controlBorder, boxShape)
                    .testTag("skin_checkbox_m3_expressive"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = resolved.controlThumbOn, modifier = Modifier.size(15.dp))
                }
            }
        }

        CheckboxControlStyle.DOCK_ROUNDED -> {
            val boxShape = resolved.checkboxShape
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(boxShape)
                    .background(if (checked) resolved.controlTrackOn else Color.Transparent)
                    .border(1.5.dp, if (checked) resolved.controlTrackOn else resolved.controlBorder, boxShape)
                    .testTag("skin_checkbox_polished"),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = resolved.controlThumbOn, modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

/**
 * Skin-native visual indicator for [ThemedRadioRow].
 */
@Composable
fun SkinRadioIndicator(
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val resolved = LocalLinkpointLook.current
    val profile = resolved.controlProfile
    val cs = MaterialTheme.colorScheme
    val disabledAlpha = if (enabled) 1f else ThemedControlStateTokens.DISABLED_ALPHA

    when (profile.radioStyle) {
        RadioControlStyle.TERMINAL_RING -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, if (selected) cs.primary else cs.primary.copy(alpha = 0.55f), CircleShape)
                    .testTag("skin_radio_terminal"),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(cs.primary))
                }
            }
        }

        RadioControlStyle.METRO_RING -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(CircleShape)
                    .border(2.dp, if (selected) cs.primary else cs.onSurface, CircleShape)
                    .testTag("skin_radio_metro"),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(cs.primary))
                }
            }
        }

        RadioControlStyle.LCARS_PILL -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(width = 24.dp, height = 14.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (selected) cs.primary else cs.surfaceContainerHigh)
                    .border(1.dp, cs.primary, RoundedCornerShape(999.dp))
                    .testTag("skin_radio_lcars"),
            )
        }

        RadioControlStyle.STARGATE_CHAMFER -> {
            val shape = ChamferedCornerShape(5.dp)
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(shape)
                    .border(1.5.dp, if (selected) cs.primary else cs.outlineVariant, shape)
                    .testTag("skin_radio_stargate"),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(Modifier.size(9.dp).clip(ChamferedCornerShape(2.dp)).background(cs.primary))
                }
            }
        }

        RadioControlStyle.WIN95_INSET -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(cs.surface)
                    .border(1.5.dp, cs.outline, CircleShape)
                    .testTag("skin_radio_win95"),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(cs.onSurface))
                }
            }
        }

        RadioControlStyle.WINAMP_LED -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(cs.background)
                    .border(1.5.dp, cs.outlineVariant, CircleShape)
                    .testTag("skin_radio_winamp"),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(cs.primary))
                }
            }
        }

        RadioControlStyle.AQUA_GEL -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .then(
                        if (selected) {
                            Modifier.macAquaGel(tint = cs.primary, cornerRadius = 10.dp)
                        } else {
                            Modifier
                                .clip(CircleShape)
                                .background(cs.surfaceContainerHighest.copy(alpha = 0.75f))
                                .border(1.dp, cs.outlineVariant, CircleShape)
                        },
                    )
                    .testTag("skin_radio_glass"),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(cs.onPrimary))
                }
            }
        }

        RadioControlStyle.ART_DECO_DIAMOND -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .testTag("skin_radio_artdeco"),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .rotate(45f)
                        .border(1.5.dp, if (selected) cs.primary else cs.outlineVariant),
                )
                if (selected) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .rotate(45f)
                            .background(cs.primary),
                    )
                }
            }
        }

        RadioControlStyle.XMB_RING -> {
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, if (selected) cs.primary else cs.outlineVariant, CircleShape)
                    .testTag("skin_radio_xmb"),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(cs.primary))
                }
            }
        }

        RadioControlStyle.SWISS_SQUARE -> {
            // International Typographic Style 0dp square frame with crisp square inner pip
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .border(1.dp, resolved.controlBorder, RectangleShape)
                    .testTag("skin_radio_swiss"),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(resolved.controlTrackOn, RectangleShape),
                    )
                }
            }
        }

        RadioControlStyle.BRUTALIST_SQUARE -> {
            // Raw brutalist 0dp heavy-bordered square frame with solid inner block
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .border(resolved.controlBorderWidth.coerceAtLeast(2.dp), resolved.controlBorder, RectangleShape)
                    .testTag("skin_radio_brutalist"),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(resolved.controlTrackOn, RectangleShape),
                    )
                }
            }
        }

        RadioControlStyle.SKEUOMORPH_WELL -> {
            // Tactile recessed circular well with raised glossy inner pip
            val wellBrush = Brush.verticalGradient(
                listOf(
                    cs.surfaceContainerHigh,
                    cs.surfaceContainerLowest,
                ),
            )
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(wellBrush)
                    .border(1.5.dp, if (selected) resolved.controlTrackOn else resolved.controlBorder, CircleShape)
                    .testTag("skin_radio_skeuomorph"),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    val pipBrush = Brush.verticalGradient(
                        listOf(
                            ColorContrast.blend(resolved.controlTrackOn, resolved.controlThumbOn, 0.25f),
                            resolved.controlTrackOn,
                        ),
                    )
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(pipBrush),
                    )
                }
            }
        }

        RadioControlStyle.CYBERPUNK_HUD -> {
            // Chamfered HUD radio frame with matching chamfered inner pip
            val hudShape = resolved.radioShape
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(hudShape)
                    .background(cs.surfaceContainerLowest)
                    .border(1.5.dp, if (selected) cs.primary else resolved.controlBorder, hudShape)
                    .testTag("skin_radio_cyberpunk"),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(resolved.controlThumbShape)
                            .background(resolved.controlTrackOn),
                    )
                }
            }
        }

        RadioControlStyle.EDITORIAL_SQUARE -> {
            val ringShape = resolved.radioShape
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(ringShape)
                    .border(
                        width = if (selected) 1.5.dp else 1.dp,
                        color = if (selected) resolved.controlTrackOn else resolved.controlBorder,
                        shape = ringShape,
                    )
                    .testTag("skin_radio_editorial"),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(resolved.controlThumbShape)
                            .background(resolved.controlTrackOn),
                    )
                }
            }
        }

        RadioControlStyle.ORBITAL_BEACON -> {
            val ringShape = resolved.radioShape
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(ringShape)
                    .background(if (selected) cs.primary.copy(alpha = 0.14f) else Color.Transparent)
                    .border(
                        width = if (selected) 2.dp else 1.5.dp,
                        color = if (selected) cs.primary else resolved.controlBorder,
                        shape = ringShape,
                    )
                    .testTag("skin_radio_orbital"),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(resolved.controlThumbShape)
                            .background(resolved.controlTrackOn),
                    )
                }
            }
        }

        RadioControlStyle.COMPACT_RING -> {
            val ringShape = resolved.radioShape
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(18.dp)
                    .clip(ringShape)
                    .border(
                        width = if (selected) 1.75.dp else 1.25.dp,
                        color = if (selected) resolved.controlTrackOn else resolved.controlBorder,
                        shape = ringShape,
                    )
                    .testTag("skin_radio_compact"),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(resolved.controlThumbShape)
                            .background(resolved.controlTrackOn),
                    )
                }
            }
        }

        RadioControlStyle.M3_EXPRESSIVE_RING -> {
            val ringShape = resolved.radioShape
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(22.dp)
                    .clip(ringShape)
                    .border(
                        width = 2.dp,
                        color = if (selected) resolved.controlTrackOn else resolved.controlBorder,
                        shape = ringShape,
                    )
                    .testTag("skin_radio_m3_expressive"),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(
                        modifier = Modifier
                            .size(11.dp)
                            .clip(resolved.controlThumbShape)
                            .background(resolved.controlTrackOn),
                    )
                }
            }
        }

        RadioControlStyle.DOCK_RING -> {
            val ringShape = resolved.radioShape
            Box(
                modifier = modifier
                    .alpha(disabledAlpha)
                    .size(20.dp)
                    .clip(ringShape)
                    .border(
                        width = if (selected) 2.dp else 1.5.dp,
                        color = if (selected) resolved.controlTrackOn else resolved.controlBorder,
                        shape = ringShape,
                    )
                    .testTag("skin_radio_polished"),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(resolved.controlThumbShape)
                            .background(resolved.controlTrackOn),
                    )
                }
            }
        }
    }
}

/**
 * Skin-native styled Material 3 [Slider] keeping identical touch drag, steps, haptics, and
 * TalkBack range semantics while rendering theme-authentic tracks and fader handles across all 17 skins.
 */
internal fun resolveSkinSliderAlpha(enabled: Boolean): Float = if (enabled) 1f else ThemedControlStateTokens.DISABLED_ALPHA

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SkinSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val resolved = LocalLinkpointLook.current
    val profile = resolved.controlProfile
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current

    val sliderRipple = remember { ripple() }
    CompositionLocalProvider(LocalIndication provides sliderRipple) {
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            onValueChangeFinished = onValueChangeFinished,
            enabled = enabled,
            interactionSource = interactionSource,
            modifier = modifier,
            thumb = {
                Box(modifier = Modifier.themedEnabledState(enabled)) {
                    when (profile.sliderThumbStyle) {
                        SliderThumbStyle.TERMINAL_BLOCK -> {
                            val shape = RoundedCornerShape(1.dp)
                            Box(
                                modifier = Modifier
                                    .size(width = 12.dp, height = 20.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = shape)
                                    .background(cs.primary, shape)
                                    .border(1.dp, cs.onPrimary.copy(alpha = 0.7f), shape),
                            )
                        }

                        SliderThumbStyle.METRO_BAR -> {
                            Box(
                                modifier = Modifier
                                    .size(width = 10.dp, height = 22.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = RectangleShape)
                                    .background(cs.onSurface, RectangleShape),
                            )
                        }

                        SliderThumbStyle.LCARS_PILL -> {
                            val shape = RoundedCornerShape(999.dp)
                            Box(
                                modifier = Modifier
                                    .size(width = 16.dp, height = 20.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = shape)
                                    .clip(shape)
                                    .background(cs.primary)
                                    .border(1.5.dp, cs.background, shape),
                            )
                        }

                        SliderThumbStyle.STARGATE_CHAMFER -> {
                            val shape = ChamferedCornerShape(3.dp)
                            Box(
                                modifier = Modifier
                                    .size(width = 14.dp, height = 20.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = shape)
                                    .clip(shape)
                                    .background(cs.primary)
                                    .border(1.dp, cs.onPrimary.copy(alpha = 0.65f), shape),
                            )
                        }

                        SliderThumbStyle.WINAMP_FADER -> {
                            // Beveled horizontal EQ fader knob with center grip line
                            Box(
                                modifier = Modifier
                                    .size(width = 14.dp, height = 22.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = RectangleShape)
                                    .bevel3DFrame(raised = true, thickness = 1.5.dp)
                                    .background(cs.surfaceContainerHighest),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(2.dp)
                                        .height(10.dp)
                                        .background(cs.primary),
                                )
                            }
                        }

                        SliderThumbStyle.WIN95_BEVEL -> {
                            Box(
                                modifier = Modifier
                                    .size(width = 12.dp, height = 22.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = RectangleShape)
                                    .bevel3DFrame(raised = true, thickness = 1.5.dp)
                                    .background(cs.surfaceContainer),
                            )
                        }

                        SliderThumbStyle.AQUA_ORB -> {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = CircleShape)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(lp.specularHighlight, cs.primaryContainer),
                                        ),
                                    )
                                    .border(1.dp, cs.primary.copy(alpha = 0.85f), CircleShape),
                            )
                        }

                        SliderThumbStyle.XMB_ORB -> {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = CircleShape)
                                    .clip(CircleShape)
                                    .background(cs.primary)
                                    .border(1.5.dp, lp.specularHighlight.copy(alpha = 0.9f), CircleShape),
                            )
                        }

                        SliderThumbStyle.ART_DECO_DIAMOND -> {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .rotate(45f)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = RectangleShape)
                                    .background(resolved.controlTrackOn)
                                    .border(1.5.dp, resolved.controlThumbOn),
                            )
                        }

                        SliderThumbStyle.EDITORIAL_MARKER -> {
                            val shape = RoundedCornerShape(2.dp)
                            Box(
                                modifier = Modifier
                                    .size(width = 12.dp, height = 20.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = shape)
                                    .clip(shape)
                                    .background(cs.onSurface)
                                    .border(1.dp, cs.surface, shape),
                            )
                        }

                        SliderThumbStyle.M3_EXPRESSIVE_BAR -> {
                            val shape = RoundedCornerShape(999.dp)
                            Box(
                                modifier = Modifier
                                    .size(width = 8.dp, height = 26.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = shape)
                                    .clip(shape)
                                    .background(resolved.controlTrackOn)
                                    .border(1.5.dp, cs.surface, shape),
                            )
                        }

                        SliderThumbStyle.SWISS_BAR -> {
                            Box(
                                modifier = Modifier
                                    .size(width = 10.dp, height = 20.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = resolved.controlThumbShape)
                                    .clip(resolved.controlThumbShape)
                                    .background(resolved.controlTrackOn)
                                    .border(1.dp, resolved.controlBorder, resolved.controlThumbShape),
                            )
                        }

                        SliderThumbStyle.BRUTALIST_BLOCK -> {
                            Box(
                                modifier = Modifier
                                    .size(width = 12.dp, height = 22.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = resolved.controlThumbShape)
                                    .clip(resolved.controlThumbShape)
                                    .background(resolved.controlTrackOn)
                                    .border(resolved.controlBorderWidth, resolved.controlBorder, resolved.controlThumbShape),
                            )
                        }

                        SliderThumbStyle.SKEUOMORPH_KNOB -> {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = resolved.controlThumbShape)
                                    .clip(resolved.controlThumbShape)
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(lp.specularHighlight, cs.surfaceContainerHigh),
                                        ),
                                    )
                                    .border(1.25.dp, resolved.controlTrackOn, resolved.controlThumbShape),
                            )
                        }

                        SliderThumbStyle.CYBERPUNK_HUD -> {
                            Box(
                                modifier = Modifier
                                    .size(width = 14.dp, height = 20.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = resolved.controlThumbShape)
                                    .clip(resolved.controlThumbShape)
                                    .background(cs.primary)
                                    .border(1.dp, cs.onPrimary.copy(alpha = 0.7f), resolved.controlThumbShape),
                            )
                        }

                        SliderThumbStyle.ORBITAL_BEACON -> {
                            Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = resolved.controlThumbShape)
                                    .clip(resolved.controlThumbShape)
                                    .background(resolved.controlTrackOn)
                                    .border(1.5.dp, lp.specularHighlight.copy(alpha = 0.85f), resolved.controlThumbShape),
                            )
                        }

                        SliderThumbStyle.COMPACT_DOT -> {
                            Box(
                                modifier = Modifier
                                    .size(15.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = resolved.controlThumbShape)
                                    .clip(resolved.controlThumbShape)
                                    .background(resolved.controlTrackOn)
                                    .border(1.25.dp, resolved.controlThumbOn, resolved.controlThumbShape),
                            )
                        }

                        SliderThumbStyle.DOCK_ORB -> {
                            Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .linkpointFocusRing(interactionSource = interactionSource, shape = resolved.controlThumbShape)
                                    .clip(resolved.controlThumbShape)
                                    .background(resolved.controlTrackOn)
                                    .border(1.5.dp, resolved.controlThumbOn, resolved.controlThumbShape),
                            )
                        }
                    }
                }
            },
            track = { state ->
                val span = state.valueRange.endInclusive - state.valueRange.start
                val frac = if (span > 0f) ((state.value - state.valueRange.start) / span).coerceIn(0f, 1f) else 0f
                Canvas(
                    modifier = Modifier
                        .themedEnabledState(enabled)
                        .fillMaxWidth()
                        .height(14.dp),
                ) {
                    val centerY = size.height / 2f
                    val strokePx = 1.dp.toPx()
                    when (resolved.sliderTrackStyle) {
                        SliderTrackStyle.SEGMENTED_BLOCKS -> {
                            val blocks = 12
                            val gap = 3.dp.toPx()
                            val blockW = ((size.width - gap * (blocks - 1)) / blocks).coerceAtLeast(2f)
                            val blockH = 8.dp.toPx()
                            val filled = (frac * blocks).toInt().coerceIn(0, blocks)
                            for (i in 0 until blocks) {
                                val x = i * (blockW + gap)
                                val topLeft = Offset(x, centerY - blockH / 2f)
                                val blockSize = Size(blockW, blockH)
                                drawRect(
                                    color = if (i < filled) cs.primary else lp.trackFill,
                                    topLeft = topLeft,
                                    size = blockSize,
                                )
                                drawRect(
                                    color = if (i < filled) cs.primary else lp.trackOutline,
                                    topLeft = topLeft,
                                    size = blockSize,
                                    style = Stroke(width = strokePx),
                                )
                            }
                        }

                        SliderTrackStyle.SEGMENTED_PILLS -> {
                            // 10 discrete pill-shaped fader segments matching the approved Stitch LCARS design
                            val segments = 10
                            val gap = 4.dp.toPx()
                            val segW = ((size.width - gap * (segments - 1)) / segments).coerceAtLeast(3f)
                            val segH = 12.dp.toPx()
                            val r = CornerRadius(segH / 2f, segH / 2f)
                            val filled = (frac * segments).toInt().coerceIn(0, segments)
                            for (i in 0 until segments) {
                                val x = i * (segW + gap)
                                drawRoundRect(
                                    color = if (i < filled) cs.primary else lp.trackFill,
                                    topLeft = Offset(x, centerY - segH / 2f),
                                    size = Size(segW, segH),
                                    cornerRadius = r,
                                )
                                drawRoundRect(
                                    color = lp.trackOutline,
                                    topLeft = Offset(x + strokePx / 2f, centerY - segH / 2f + strokePx / 2f),
                                    size = Size((segW - strokePx).coerceAtLeast(1f), (segH - strokePx).coerceAtLeast(1f)),
                                    cornerRadius = r,
                                    style = Stroke(width = strokePx),
                                )
                            }
                        }

                        SliderTrackStyle.HAIRLINE -> {
                            val h = 2.dp.toPx()
                            drawRect(
                                color = lp.trackOutline,
                                topLeft = Offset(0f, centerY - h / 2f),
                                size = Size(size.width, h),
                            )
                            drawRect(
                                color = cs.primary,
                                topLeft = Offset(0f, centerY - h / 2f),
                                size = Size(size.width * frac, h),
                            )
                            // Swiss end-rule ticks
                            val tickH = 8.dp.toPx()
                            drawLine(
                                color = lp.trackOutline,
                                start = Offset(strokePx / 2f, centerY - tickH / 2f),
                                end = Offset(strokePx / 2f, centerY + tickH / 2f),
                                strokeWidth = strokePx,
                            )
                            drawLine(
                                color = lp.trackOutline,
                                start = Offset(size.width - strokePx / 2f, centerY - tickH / 2f),
                                end = Offset(size.width - strokePx / 2f, centerY + tickH / 2f),
                                strokeWidth = strokePx,
                            )
                        }

                        SliderTrackStyle.SHARP -> {
                            val h = if (profile.sliderThumbStyle == SliderThumbStyle.BRUTALIST_BLOCK) {
                                8.dp.toPx()
                            } else if (profile.sliderThumbStyle == SliderThumbStyle.XMB_ORB) {
                                5.dp.toPx()
                            } else {
                                6.dp.toPx()
                            }
                            val insetFill = profile.sliderThumbStyle == SliderThumbStyle.WINAMP_FADER ||
                                profile.sliderThumbStyle == SliderThumbStyle.WIN95_BEVEL
                            drawRect(
                                color = lp.trackFill,
                                topLeft = Offset(0f, centerY - h / 2f),
                                size = Size(size.width, h),
                            )
                            drawRect(
                                color = cs.primary,
                                topLeft = Offset(0f, centerY - h / 2f + if (insetFill) 1f else 0f),
                                size = Size(size.width * frac, (h - if (insetFill) 2f else 0f).coerceAtLeast(1f)),
                            )
                            drawRect(
                                color = if (profile.sliderThumbStyle == SliderThumbStyle.BRUTALIST_BLOCK) {
                                    resolved.controlBorder
                                } else {
                                    lp.trackOutline
                                },
                                topLeft = Offset(strokePx / 2f, centerY - h / 2f + strokePx / 2f),
                                size = Size((size.width - strokePx).coerceAtLeast(1f), (h - strokePx).coerceAtLeast(1f)),
                                style = Stroke(width = strokePx),
                            )
                        }

                        SliderTrackStyle.TACTILE_GROOVE -> {
                            val h = 9.dp.toPx()
                            val r = CornerRadius(h / 2f, h / 2f)
                            drawRoundRect(
                                color = lp.trackFill,
                                topLeft = Offset(0f, centerY - h / 2f),
                                size = Size(size.width, h),
                                cornerRadius = r,
                            )
                            drawRoundRect(
                                color = cs.primary,
                                topLeft = Offset(0f, centerY - h / 2f),
                                size = Size((size.width * frac).coerceAtLeast(0f), h),
                                cornerRadius = r,
                            )
                            // Soft top inner highlight rim for tactile depth
                            drawLine(
                                color = lp.specularHighlight.copy(alpha = 0.25f),
                                start = Offset(h / 2f, centerY - h / 2f + strokePx),
                                end = Offset((size.width - h / 2f).coerceAtLeast(h / 2f), centerY - h / 2f + strokePx),
                                strokeWidth = strokePx,
                            )
                            drawRoundRect(
                                color = lp.trackOutline,
                                topLeft = Offset(strokePx / 2f, centerY - h / 2f + strokePx / 2f),
                                size = Size((size.width - strokePx).coerceAtLeast(1f), (h - strokePx).coerceAtLeast(1f)),
                                cornerRadius = r,
                                style = Stroke(width = strokePx),
                            )
                        }

                        SliderTrackStyle.CHAMFERED -> {
                            val segments = 10
                            val gap = 3.dp.toPx()
                            val segW = ((size.width - gap * (segments - 1)) / segments).coerceAtLeast(3f)
                            val segH = 7.dp.toPx()
                            val cut = 2.dp.toPx().coerceAtMost(minOf(segW, segH) / 2f).coerceAtLeast(0f)
                            val filled = (frac * segments).toInt().coerceIn(0, segments)
                            val top = centerY - segH / 2f
                            val bottom = top + segH
                            for (i in 0 until segments) {
                                val left = i * (segW + gap)
                                val right = left + segW
                                val path = Path().apply {
                                    moveTo(left + cut, top)
                                    lineTo(right - cut, top)
                                    lineTo(right, top + cut)
                                    lineTo(right, bottom - cut)
                                    lineTo(right - cut, bottom)
                                    lineTo(left + cut, bottom)
                                    lineTo(left, bottom - cut)
                                    lineTo(left, top + cut)
                                    close()
                                }
                                drawPath(
                                    path = path,
                                    color = if (i < filled) cs.primary else lp.trackFill,
                                )
                                drawPath(
                                    path = path,
                                    color = if (i < filled) cs.primary else cs.secondary.copy(alpha = 0.55f),
                                    style = Stroke(width = strokePx),
                                )
                            }
                        }

                        SliderTrackStyle.ROUNDED -> {
                            val h = 8.dp.toPx()
                            val r = CornerRadius(h / 2f, h / 2f)
                            drawRoundRect(
                                color = lp.trackFill,
                                topLeft = Offset(0f, centerY - h / 2f),
                                size = Size(size.width, h),
                                cornerRadius = r,
                            )
                            drawRoundRect(
                                color = cs.primary,
                                topLeft = Offset(0f, centerY - h / 2f),
                                size = Size((size.width * frac).coerceAtLeast(0f), h),
                                cornerRadius = r,
                            )
                            drawRoundRect(
                                color = lp.trackOutline,
                                topLeft = Offset(strokePx / 2f, centerY - h / 2f + strokePx / 2f),
                                size = Size((size.width - strokePx).coerceAtLeast(1f), (h - strokePx).coerceAtLeast(1f)),
                                cornerRadius = r,
                                style = Stroke(width = strokePx),
                            )
                        }
                    }
                }
            },
        )
    }
}
