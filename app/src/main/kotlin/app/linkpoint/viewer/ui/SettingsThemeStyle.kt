package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkpoint.core.ViewerIdentity
import app.linkpoint.viewer.AppVersion
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LayoutPack
import app.linkpoint.viewer.theme.LinkpointColors
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.PaletteDef
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.theme.family
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.logo.LinkpointLogo
import app.linkpoint.viewer.update.UpdateSettingsRow

/** Logical section roles on [SettingsScreen] so each theme + preset group assigns distinct semantic accents. */
enum class SettingsSectionRole {
    OVERVIEW,
    APPEARANCE,
    NOTIFICATIONS,
    CONNECTIVITY,
    GRAPHICS,
    CONTROLS,
    ADVANCED,
    STORAGE,
    DIAGNOSTICS,
}

/**
 * Pure, JVM-testable theme & preset-group styling contract for [SettingsScreen] and [AppearancePicker].
 * Adapts section accents, spacing, button/badge shapes, and preset-group labels to all 8 [LayoutPack]s
 * and all 4 [PaletteFamily] preset groups using only Material 3 [ColorScheme] and [LinkpointColors] tokens.
 */
object SettingsThemeStyle {
    fun presetGroupTagline(family: PaletteFamily): String = when (family) {
        PaletteFamily.ALL -> "All curated colour packs across every preset group"
        PaletteFamily.TERMINAL_NEON -> "High-contrast telemetry, phosphor & neon dark themes"
        PaletteFamily.CONSOLE_AMBER -> "LCARS, warm amber, crimson & tactical command palettes"
        PaletteFamily.METAL_JEWEL -> "Deep jewel tones paired with gold, silver, bronze & platinum"
        PaletteFamily.DAYLIGHT -> "High-legibility paper, aero, civic & glacial light themes"
    }

    fun formatTitle(
        raw: String,
        layout: LayoutPack,
    ): String = if (layout.uppercaseHeaders) raw.uppercase() else raw

    fun listSpacing(layout: LayoutPack): Dp = LookResolver.listSpacingFor(layout)

    fun buttonShape(layout: LayoutPack): Shape = LookResolver.buttonShapeFor(layout)

    fun badgeShape(layout: LayoutPack): Shape = LookResolver.badgeShapeFor(layout)

    /** Primary signature accent for a palette preset group (uses only active ColorScheme/LinkpointColors tokens). */
    fun presetGroupAccent(
        family: PaletteFamily,
        colorScheme: ColorScheme,
        extra: LinkpointColors,
    ): Color = when (family) {
        PaletteFamily.ALL -> colorScheme.primary
        PaletteFamily.TERMINAL_NEON -> extra.info
        PaletteFamily.CONSOLE_AMBER -> colorScheme.primary
        PaletteFamily.METAL_JEWEL -> colorScheme.tertiary
        PaletteFamily.DAYLIGHT -> colorScheme.secondary
    }

    /**
     * Resolves a distinct, theme-harmonious accent color for each Settings section according to
     * both the section role and the active [PaletteFamily] preset group.
     */
    fun sectionAccent(
        role: SettingsSectionRole,
        family: PaletteFamily,
        colorScheme: ColorScheme,
        extra: LinkpointColors,
    ): Color = when (family) {
        PaletteFamily.TERMINAL_NEON -> {
            when (role) {
                SettingsSectionRole.OVERVIEW -> colorScheme.primary
                SettingsSectionRole.APPEARANCE -> colorScheme.tertiary
                SettingsSectionRole.NOTIFICATIONS -> extra.info
                SettingsSectionRole.CONNECTIVITY -> colorScheme.secondary
                SettingsSectionRole.GRAPHICS -> extra.ok
                SettingsSectionRole.CONTROLS -> extra.info
                SettingsSectionRole.ADVANCED -> extra.warn
                SettingsSectionRole.STORAGE -> colorScheme.secondary
                SettingsSectionRole.DIAGNOSTICS -> extra.badge
            }
        }

        PaletteFamily.CONSOLE_AMBER -> {
            when (role) {
                SettingsSectionRole.OVERVIEW -> colorScheme.primary
                SettingsSectionRole.APPEARANCE -> colorScheme.secondary
                SettingsSectionRole.NOTIFICATIONS -> extra.info
                SettingsSectionRole.CONNECTIVITY -> extra.ok
                SettingsSectionRole.GRAPHICS -> colorScheme.tertiary
                SettingsSectionRole.CONTROLS -> extra.warn
                SettingsSectionRole.ADVANCED -> colorScheme.secondary
                SettingsSectionRole.STORAGE -> extra.info
                SettingsSectionRole.DIAGNOSTICS -> colorScheme.primary
            }
        }

        PaletteFamily.METAL_JEWEL -> {
            when (role) {
                SettingsSectionRole.OVERVIEW -> colorScheme.primary
                SettingsSectionRole.APPEARANCE -> colorScheme.tertiary
                SettingsSectionRole.NOTIFICATIONS -> extra.info
                SettingsSectionRole.CONNECTIVITY -> colorScheme.secondary
                SettingsSectionRole.GRAPHICS -> colorScheme.primary
                SettingsSectionRole.CONTROLS -> extra.info
                SettingsSectionRole.ADVANCED -> extra.warn
                SettingsSectionRole.STORAGE -> colorScheme.secondary
                SettingsSectionRole.DIAGNOSTICS -> extra.badge
            }
        }

        PaletteFamily.DAYLIGHT, PaletteFamily.ALL -> {
            when (role) {
                SettingsSectionRole.OVERVIEW -> colorScheme.primary
                SettingsSectionRole.APPEARANCE -> colorScheme.secondary
                SettingsSectionRole.NOTIFICATIONS -> colorScheme.tertiary
                SettingsSectionRole.CONNECTIVITY -> extra.info
                SettingsSectionRole.GRAPHICS -> colorScheme.primary
                SettingsSectionRole.CONTROLS -> extra.info
                SettingsSectionRole.ADVANCED -> extra.warn
                SettingsSectionRole.STORAGE -> colorScheme.tertiary
                SettingsSectionRole.DIAGNOSTICS -> extra.ok
            }
        }
    }
}

/** Small themed status/category badge pill that adapts to the active [LayoutPack] geometry & WCAG contrast. */
@Composable
fun SettingsAccentBadge(
    text: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val layout = LocalLinkpointLayout.current
    val cs = MaterialTheme.colorScheme
    val shape = SettingsThemeStyle.badgeShape(layout)
    val bg = ColorContrast.blend(cs.surfaceContainerHigh, accent, 0.24f)
    val fg = ColorContrast.ensureMinContrast(accent, bg, ColorContrast.WCAG_AA_TEXT)
    val border = if (layout.navChrome == NavChrome.TOP_PIVOT) null else BorderStroke(1.dp, accent.copy(alpha = 0.55f))

    Surface(
        modifier = modifier,
        shape = shape,
        color = bg,
        border = border,
    ) {
        Text(
            text = SettingsThemeStyle.formatTitle(text, layout),
            style =
            MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = if (layout.uppercaseHeaders) 0.9.sp else 0.2.sp,
            ),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
        )
    }
}

/**
 * Themed hero banner at the top of [SettingsScreen], reflecting the active Layout Pack chrome,
 * Colour Pack swatches, and Palette Preset Group identity.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsHeroBanner(
    host: ViewerHost,
    palette: PaletteDef,
    layout: LayoutPack,
    activeGraphicsLabel: String,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val group = palette.family()
    val accent = SettingsThemeStyle.sectionAccent(SettingsSectionRole.OVERVIEW, group, cs, lp)

    ThemedToolPanel(
        title = stringResource(R.string.settings_brand_header_title),
        subtitle = "${layout.name} · ${palette.name} · ${stringResource(group.labelRes)}",
        accentColor = accent,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LinkpointLogo(Modifier.size(64.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val context = LocalContext.current
                val appVersion = remember(context) { AppVersion.read(context) }
                Text(
                    text = SettingsThemeStyle.formatTitle(stringResource(R.string.shell_brand_linkpoint_viewer), layout),
                    style = MaterialTheme.typography.titleMedium,
                    color = cs.primary,
                )
                Text(
                    text =
                    stringResource(
                        R.string.settings_settings_theme_style_v,
                        ViewerIdentity.CHANNEL,
                        appVersion.versionName,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurface,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SettingsAccentBadge(
                        text = stringResource(group.labelRes),
                        accent = SettingsThemeStyle.presetGroupAccent(group, cs, lp),
                    )
                    SettingsAccentBadge(text = layout.name, accent = cs.secondary)
                    SettingsAccentBadge(text = "Graphics: $activeGraphicsLabel", accent = lp.ok)
                }
            }
        }
        // Live theme swatch strip showing current scheme's semantic tokens.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val swatches =
                listOf(cs.background, cs.surfaceContainerHigh, cs.primary, cs.secondary, cs.tertiary, lp.ok, lp.warn)
            for (sw in swatches) {
                Box(
                    modifier =
                    Modifier
                        .weight(1f)
                        .height(8.dp)
                        .clip(SettingsThemeStyle.badgeShape(layout))
                        .background(sw)
                        .border(0.5.dp, cs.outlineVariant, SettingsThemeStyle.badgeShape(layout)),
                )
            }
        }
        Text(
            text = stringResource(R.string.settings_settings_theme_style_linkpoint_is_an_open_source),
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
        )
        UpdateSettingsRow(host)
    }
}

/**
 * Themed header banner for each [PaletteFamily] preset group inside [AppearancePicker] & [SettingsScreen].
 * Displays the group label, descriptive tagline, preset count, optional active preset indicator,
 * representative colour swatches when minimized, and an expand/collapse indicator.
 */
@Composable
fun PresetGroupHeaderStrip(
    family: PaletteFamily,
    count: Int,
    modifier: Modifier = Modifier,
    expanded: Boolean? = null,
    activePresetName: String? = null,
    previewColors: List<Color> = emptyList(),
) {
    val layout = LocalLinkpointLayout.current
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val groupAccent = SettingsThemeStyle.presetGroupAccent(family, cs, lp)
    val shape = SettingsThemeStyle.badgeShape(layout)

    Row(
        modifier =
        modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { heading() }
            .padding(top = 6.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (layout.navChrome) {
            NavChrome.LCARS_SPLIT_FRAME -> {
                Box(
                    Modifier
                        .size(width = 22.dp, height = 10.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(groupAccent),
                )
            }

            NavChrome.BOTTOM_TERMINAL, NavChrome.PIP_BOY -> {
                Text(
                    text = if (layout.navChrome == NavChrome.PIP_BOY) "[::]" else "::",
                    style = MaterialTheme.typography.labelMedium,
                    color = groupAccent,
                )
            }

            NavChrome.STARGATE_COMMAND -> {
                Box(
                    Modifier
                        .size(width = 14.dp, height = 6.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(groupAccent),
                )
            }

            NavChrome.LEFT_RAIL, NavChrome.BOTTOM_EDITORIAL -> {
                Box(Modifier.size(width = 3.dp, height = 16.dp).background(groupAccent))
            }

            else -> {
                Box(
                    Modifier
                        .size(10.dp)
                        .clip(shape)
                        .background(groupAccent),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = SettingsThemeStyle.formatTitle(stringResource(family.labelRes), layout),
                    style =
                    MaterialTheme.typography.labelLarge.copy(
                        letterSpacing = layout.headerLetterSpacing.sp,
                    ),
                    color = groupAccent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!activePresetName.isNullOrBlank()) {
                    SettingsAccentBadge(text = activePresetName, accent = cs.primary)
                }
            }
            Text(
                text = SettingsThemeStyle.presetGroupTagline(family),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (expanded != true && previewColors.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 2.dp),
                ) {
                    for (sw in previewColors.take(6)) {
                        Box(
                            modifier =
                            Modifier
                                .size(width = 16.dp, height = 8.dp)
                                .clip(shape)
                                .background(sw)
                                .border(0.75.dp, cs.outlineVariant, shape),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.width(4.dp))
        SettingsAccentBadge(text = "$count presets", accent = groupAccent)
        if (expanded != null) {
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
                tint = groupAccent,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
