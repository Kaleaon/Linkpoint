package app.linkpoint.core

import java.io.File

/**
 * Static scanner preventing `:app` Compose UI screens from introducing unallowlisted
 * `.copy(alpha = ...)` attenuation on active semantic text or icon foreground tokens.
 *
 * Alpha-blended active foregrounds undermine the opaque contrast clamping enforced by
 * `buildLinkpointColorScheme` and drop below WCAG AA (4.5:1 text / 3.0:1 non-text icons)
 * across Linkpoint's 128 palette modes (64 canonical palettes × standard & OLED void).
 *
 * Legitimate disabled/inactive states, borders, dividers, surface tints, and canvas overlays
 * are permitted.
 */
object ActiveForegroundAlphaScanner {

    data class Violation(
        val filePath: String,
        val lineNumber: Int,
        val line: String,
    ) {
        override fun toString(): String = "$filePath:$lineNumber: unallowlisted alpha attenuation on active foreground token. " +
            "Use an opaque contrast-clamped MaterialTheme.colorScheme role instead -> ${line.trim()}"
    }

    /**
     * Ratcheted legacy allowlist for unrelated out-of-scope UI files that still have
     * pre-existing foreground alpha usages. Capped at exact current counts so no new
     * active foreground alpha can be introduced anywhere; zero allowance for any of the
     * audited contrast-fix files (except ChatScreen's unrelated historical body text).
     */
    val LEGACY_ALLOWLIST: Map<String, Int> = mapOf(
        "ChatScreen.kt" to 1,
        "ClassicAppShells.kt" to 1,
        "LslScriptEditorDialog.kt" to 1,
        "crystal/TeleportModalSheet.kt" to 1,
    )

    private val INLINE_EXEMPTION_REGEX = Regex("""//\s*guardrail-allow-foreground-alpha:\s*\S+""")

    private val FOREGROUND_TOKEN_ALPHA_REGEX = Regex(
        """\b(?:onPrimary|onPrimaryContainer|onSecondary|onSecondaryContainer|onTertiary|onTertiaryContainer|onSurface|onSurfaceVariant|onBackground|onError|onErrorContainer|inverseOnSurface|primary|secondary|tertiary|error)\.copy\s*\(\s*alpha\s*=\s*([0-9]+(?:\.[0-9]+)?)f?\s*\)""",
    )

    private val DIRECT_FOREGROUND_PARAM_REGEX = Regex(
        """\b(?:color|tint|contentColor)\s*=""",
    )

    private val WHEN_BRANCH_REGEX = Regex("""->""")

    private val FOREGROUND_VAR_WHEN_REGEX = Regex(
        """\bval\s+(?:senderColor|bodyColor|textColor|labelColor|titleColor|subtitleColor|iconTint|iconColor|contentColor|foregroundColor)\s*=\s*when\b""",
    )

    private val DISABLED_STATE_REGEX = Regex(
        """\bdisabled(?:Content|IconContent|LeadingIcon|TrailingIcon|Text)Color\s*=|\bif\s*\(\s*!?(?:enabled|isEnabled|can[A-Z]\w*|isConnected|actionable|state\.[A-Za-z0-9_.]+|isFailed)\b|![A-Za-z0-9_.]*enabled\b""",
    )

    private val NON_FOREGROUND_LINE_REGEX = Regex(
        """\b(?:HorizontalDivider|VerticalDivider|BorderStroke|drawRect|drawPath|drawCircle|drawLine|drawArc|drawRoundRect|containerColor|trackColor|indicatorColor|cursorColor|borderColor|glowColor|guideColor|cornerColor|chatRingColor|shoutRingColor|propertyLineColor|auctionFillColor|objectDotColor|selfColor|groupColor|otherColor)\b|\.(?:border|background)\s*\(""",
    )

    private val FOREGROUND_ENCLOSING_CALL_NAMES = setOf(
        "Text",
        "Icon",
        "BasicText",
        "ShellTitleHeading",
        "ThemedSectionTitle",
    )

    private val PASCAL_CALL_REGEX = Regex("""(?<![A-Za-z0-9_.])([A-Z][A-Za-z0-9_]*)\s*\(""")

    fun resolveAppUiRoot(): File {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src/main/kotlin/app/linkpoint/viewer/ui from ${File(".").absolutePath}")
    }

    fun scanDirectory(
        uiRoot: File,
        allowlist: Map<String, Int> = LEGACY_ALLOWLIST,
    ): List<Violation> {
        val violations = mutableListOf<Violation>()
        uiRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .forEach { file ->
                val relativePath = file.relativeTo(uiRoot).path.replace('\\', '/')
                val found = scanSource(relativePath, file.readText())
                val allowedCount = allowlist[relativePath] ?: 0
                if (found.size > allowedCount) {
                    violations += found
                }
            }
        return violations
    }

    fun scanSource(
        filePath: String,
        source: String,
    ): List<Violation> {
        val rawLines = source.lines()
        val violations = mutableListOf<Violation>()
        var inBlockComment = false

        rawLines.forEachIndexed { idx, rawLine ->
            val trimmed = rawLine.trim()
            if (inBlockComment) {
                if (trimmed.contains("*/")) {
                    inBlockComment = false
                }
                return@forEachIndexed
            }
            if (trimmed.startsWith("/*")) {
                if (!trimmed.contains("*/")) {
                    inBlockComment = true
                }
                return@forEachIndexed
            }
            if (trimmed.startsWith("//") || trimmed.startsWith("*")) {
                return@forEachIndexed
            }
            if (INLINE_EXEMPTION_REGEX.containsMatchIn(rawLine)) {
                return@forEachIndexed
            }

            val codeLine = rawLine.substringBefore("//")
            val match = FOREGROUND_TOKEN_ALPHA_REGEX.find(codeLine) ?: return@forEachIndexed
            val alphaValue = match.groupValues[1].toFloatOrNull() ?: return@forEachIndexed
            if (alphaValue >= 1.0f) {
                return@forEachIndexed
            }
            if (DISABLED_STATE_REGEX.containsMatchIn(codeLine)) {
                return@forEachIndexed
            }
            if (NON_FOREGROUND_LINE_REGEX.containsMatchIn(codeLine)) {
                return@forEachIndexed
            }

            val isActiveForeground = when {
                DIRECT_FOREGROUND_PARAM_REGEX.containsMatchIn(codeLine) -> isInsideForegroundComposableCall(rawLines, idx)
                WHEN_BRANCH_REGEX.containsMatchIn(codeLine) -> isInsideForegroundWhenBlock(rawLines, idx)
                else -> false
            }
            if (!isActiveForeground) {
                return@forEachIndexed
            }

            violations += Violation(
                filePath = filePath,
                lineNumber = idx + 1,
                line = rawLine,
            )
        }
        return violations
    }

    private fun isInsideForegroundComposableCall(lines: List<String>, lineIdx: Int): Boolean {
        val start = (lineIdx - 16).coerceAtLeast(0)
        for (i in lineIdx downTo start) {
            val code = lines[i].substringBefore("//")
            val calls = PASCAL_CALL_REGEX.findAll(code).toList()
            if (calls.isNotEmpty()) {
                val callName = calls.first().groupValues[1]
                return callName in FOREGROUND_ENCLOSING_CALL_NAMES
            }
        }
        return false
    }

    private fun isInsideForegroundWhenBlock(lines: List<String>, lineIdx: Int): Boolean {
        val start = (lineIdx - 20).coerceAtLeast(0)
        for (i in lineIdx downTo start) {
            val code = lines[i].substringBefore("//")
            if (FOREGROUND_VAR_WHEN_REGEX.containsMatchIn(code)) {
                return true
            }
            if (code.trimStart().startsWith("val ") && code.contains("= when")) {
                return false
            }
        }
        return false
    }
}
