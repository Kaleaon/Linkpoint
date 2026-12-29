package app.linkpoint.viewer.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.buildLinkpointColorScheme
import app.linkpoint.viewer.theme.buildLinkpointExtraColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM WCAG AA contrast verification for the LSL/SLua script editor syntax tokens
 * and search match highlights across all 64 canonical palettes in normal and void modes
 * (128 total theme modes).
 */
class LslScriptEditorContrastTest {

    @Test
    fun all128CanonicalThemeModesMeetWcagAaForSyntaxTokensAndSearchMatchPairs() {
        val normalLayout = LayoutPacks.DEFAULT
        val voidLayout = LayoutPacks.ALL.first { it.useVoidBackground }
        val modes = listOf("normal" to normalLayout, "void" to voidLayout)

        assertEquals(64, Palettes.ALL.size)
        assertEquals(128, Palettes.ALL.size * modes.size)

        val failures = mutableListOf<String>()

        for (palette in Palettes.ALL) {
            for ((modeName, layout) in modes) {
                val tag = "${palette.key} ($modeName)"
                val cs = buildLinkpointColorScheme(palette, layout)
                val lp = buildLinkpointExtraColors(palette, layout)
                val transform = LslSyntaxTransformation.fromTheme(
                    colorScheme = cs,
                    linkpointColors = lp,
                )
                val editorSurface = cs.surfaceContainerLowest

                val syntaxTokens = listOf(
                    "keywordColor (primary)" to transform.keywordColor,
                    "eventColor (secondary)" to transform.eventColor,
                    "builtinColor (tertiary)" to transform.builtinColor,
                    "stringColor (lp.ok)" to transform.stringColor,
                    "commentColor (lp.mutedOnSurface)" to transform.commentColor,
                )

                for ((tokenName, color) in syntaxTokens) {
                    if (color.alpha != 1f) {
                        failures += "$tag: $tokenName must be opaque, got alpha=${color.alpha}"
                    }
                    val ratio = ColorContrast.contrastRatio(color, editorSurface)
                    if (ratio < ColorContrast.WCAG_AA_TEXT) {
                        failures += "$tag: $tokenName on surfaceContainerLowest contrast=${"%.2f".format(ratio)} < ${ColorContrast.WCAG_AA_TEXT}"
                    }
                }

                // Active search match: onPrimary on primary
                if (transform.activeMatchHighlightColor.alpha != 1f || transform.activeMatchTextColor.alpha != 1f) {
                    failures += "$tag: active match colors must be opaque"
                }
                val activeRatio = ColorContrast.contrastRatio(
                    transform.activeMatchTextColor,
                    transform.activeMatchHighlightColor,
                )
                if (activeRatio < ColorContrast.WCAG_AA_TEXT) {
                    failures += "$tag: active match (onPrimary on primary) contrast=${"%.2f".format(activeRatio)} < ${ColorContrast.WCAG_AA_TEXT}"
                }

                // Inactive search match: onSecondaryContainer on secondaryContainer
                if (transform.matchHighlightColor.alpha != 1f || transform.matchTextColor.alpha != 1f) {
                    failures += "$tag: inactive match colors must be opaque"
                }
                val inactiveRatio = ColorContrast.contrastRatio(
                    transform.matchTextColor,
                    transform.matchHighlightColor,
                )
                if (inactiveRatio < ColorContrast.WCAG_AA_TEXT) {
                    failures += "$tag: inactive match (onSecondaryContainer on secondaryContainer) contrast=${"%.2f".format(inactiveRatio)} < ${ColorContrast.WCAG_AA_TEXT}"
                }
            }
        }

        assertTrue(
            "WCAG AA contrast failures across 128 modes (${failures.size}):\n${failures.joinToString("\n")}",
            failures.isEmpty(),
        )
    }

    @Test
    fun eventAndStringTokensUseDistinctThemeRoles() {
        val cs = buildLinkpointColorScheme(Palettes.byKey("ink"), LayoutPacks.DEFAULT)
        val lp = buildLinkpointExtraColors(Palettes.byKey("ink"), LayoutPacks.DEFAULT)
        val transform = LslSyntaxTransformation.fromTheme(colorScheme = cs, linkpointColors = lp)

        assertEquals(cs.secondary, transform.eventColor)
        assertEquals(lp.ok, transform.stringColor)
        assertEquals(lp.mutedOnSurface, transform.commentColor)
        assertEquals(cs.secondaryContainer, transform.matchHighlightColor)
        assertEquals(cs.onSecondaryContainer, transform.matchTextColor)
        assertEquals(cs.primary, transform.activeMatchHighlightColor)
        assertEquals(cs.onPrimary, transform.activeMatchTextColor)
        assertNotEquals(transform.eventColor, transform.stringColor)
    }

    @Test
    fun searchMatchSpansOverrideForegroundAndBackgroundWhilePreservingSyntaxSpansAndIdentityMapping() {
        val cs = buildLinkpointColorScheme(Palettes.byKey("solarpunk"), LayoutPacks.DEFAULT)
        val lp = buildLinkpointExtraColors(Palettes.byKey("solarpunk"), LayoutPacks.DEFAULT)
        val code = "// note\ndefault {\n    state_entry() {\n        llSay(0, \"note\");\n    }\n}"
        val matches = LslScriptEditorLogic.findMatches(code, "note", matchCase = true)
        assertEquals(2, matches.size)

        val transform = LslSyntaxTransformation.fromTheme(
            colorScheme = cs,
            linkpointColors = lp,
            matchRanges = matches,
            activeMatchIndex = 1,
        )
        val transformed = transform.filter(AnnotatedString(code))

        assertEquals(code, transformed.text.text)
        assertEquals(OffsetMapping.Identity, transformed.offsetMapping)

        val spans = transformed.text.spanStyles
        val matchSpans = spans.filter { it.item.background != Color.Unspecified }
        assertEquals(2, matchSpans.size)

        // Inactive match (index 0, inside comment) overrides both fg and bg
        assertEquals(matches[0].first, matchSpans[0].start)
        assertEquals(matches[0].last + 1, matchSpans[0].end)
        assertEquals(cs.secondaryContainer, matchSpans[0].item.background)
        assertEquals(cs.onSecondaryContainer, matchSpans[0].item.color)

        // Active match (index 1, inside string) overrides both fg and bg
        assertEquals(matches[1].first, matchSpans[1].start)
        assertEquals(matches[1].last + 1, matchSpans[1].end)
        assertEquals(cs.primary, matchSpans[1].item.background)
        assertEquals(cs.onPrimary, matchSpans[1].item.color)

        // Match spans appear after syntax spans so their foreground overrides underlying syntax tokens
        val lastSyntaxSpanIndex = spans.indexOfLast { it.item.background == Color.Unspecified }
        val firstMatchSpanIndex = spans.indexOfFirst { it.item.background != Color.Unspecified }
        assertTrue(firstMatchSpanIndex > lastSyntaxSpanIndex)

        // Syntax tokens outside matched ranges remain intact
        assertTrue(spans.any { it.item.color == cs.primary && code.substring(it.start, it.end) == "default" })
        assertTrue(spans.any { it.item.color == cs.secondary && code.substring(it.start, it.end) == "state_entry" })
        assertTrue(spans.any { it.item.color == cs.tertiary && code.substring(it.start, it.end) == "llSay" })
        assertTrue(spans.any { it.item.color == lp.ok && code.substring(it.start, it.end) == "\"note\"" })
        assertTrue(spans.any { it.item.color == lp.mutedOnSurface && code.substring(it.start, it.end) == "// note" })
    }

    @Test
    fun syntaxTransformationEqualsAndHashCodeIncludeMatchTextColors() {
        val base = LslSyntaxTransformation(
            keywordColor = Color.Blue,
            eventColor = Color.Cyan,
            builtinColor = Color.Magenta,
            stringColor = Color.Green,
            commentColor = Color.Gray,
            matchRanges = listOf(0..3),
            activeMatchIndex = 0,
            matchHighlightColor = Color.Yellow,
            activeMatchHighlightColor = Color.Red,
            matchTextColor = Color.Black,
            activeMatchTextColor = Color.White,
        )
        val same = LslSyntaxTransformation(
            keywordColor = Color.Blue,
            eventColor = Color.Cyan,
            builtinColor = Color.Magenta,
            stringColor = Color.Green,
            commentColor = Color.Gray,
            matchRanges = listOf(0..3),
            activeMatchIndex = 0,
            matchHighlightColor = Color.Yellow,
            activeMatchHighlightColor = Color.Red,
            matchTextColor = Color.Black,
            activeMatchTextColor = Color.White,
        )
        val differentMatchText = LslSyntaxTransformation(
            keywordColor = Color.Blue,
            eventColor = Color.Cyan,
            builtinColor = Color.Magenta,
            stringColor = Color.Green,
            commentColor = Color.Gray,
            matchRanges = listOf(0..3),
            activeMatchIndex = 0,
            matchHighlightColor = Color.Yellow,
            activeMatchHighlightColor = Color.Red,
            matchTextColor = Color.DarkGray,
            activeMatchTextColor = Color.White,
        )
        val differentActiveMatchText = LslSyntaxTransformation(
            keywordColor = Color.Blue,
            eventColor = Color.Cyan,
            builtinColor = Color.Magenta,
            stringColor = Color.Green,
            commentColor = Color.Gray,
            matchRanges = listOf(0..3),
            activeMatchIndex = 0,
            matchHighlightColor = Color.Yellow,
            activeMatchHighlightColor = Color.Red,
            matchTextColor = Color.Black,
            activeMatchTextColor = Color.LightGray,
        )

        assertEquals(base, same)
        assertEquals(base.hashCode(), same.hashCode())
        assertNotEquals(base, differentMatchText)
        assertNotEquals(base, differentActiveMatchText)
    }
}
