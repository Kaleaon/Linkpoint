package app.linkpoint.viewer.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * CI source-scanning guardrail enforcing Linkpoint's one-design-truth contract across
 * `app/src/main/kotlin/app/linkpoint/viewer/ui/`:
 * - Screens must use `MaterialTheme.shapes` or `LayoutPack` shape helpers instead of
 *   unconditional `RoundedCornerShape(<literal>.dp)` literals (which break 0dp sharp
 *   layout packs such as Metro and Windows 95).
 * - UI files must use `MaterialTheme.colorScheme` and `LocalLinkpoint.current` semantic
 *   tokens (`overlayScrim`, `onOverlayScrim`, `specularHighlight`) instead of raw
 *   `Color.White` or `Color.Black` literals.
 */
class UiSemanticTokenGuardrailTest {

    private fun resolveUiDir(): File {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate viewer/ui directory from ${File(".").absolutePath}")
    }

    private fun listUiKotlinFiles(uiDir: File): List<Pair<String, File>> = uiDir.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .map { uiDir.toPath().relativize(it.toPath()).toString().replace('\\', '/') to it }
        .sortedBy { it.first }
        .toList()

    /**
     * Low-level procedural artwork/logo shaders and skin-primitive components that legitimately
     * define specular gradient cores or default bevel/gel parameters.
     */
    private val rawBlackWhiteExemptFiles = setOf(
        "crystal/CrystalLoader.kt",
        "crystal/LinkpointCrystal.kt",
        "crystal/TeleportCrystalHero.kt",
        "logo/LinkpointLogo.kt",
        "components/LiquidGlassShaders.kt",
        "components/ThemedToolChrome.kt",
    )

    /**
     * Pack-branched shell and chrome files whose `RoundedCornerShape(<literal>.dp)` usages
     * live inside explicit per-`NavChrome` shell or skin definitions.
     */
    private val packBranchedShapeExemptFiles = setOf(
        "ClassicAppShells.kt",
        "DesignPackShells.kt",
        "LoginScreen.kt",
        "MoreScreens.kt",
        "Root.kt",
        "SettingsThemeStyle.kt",
        "components/SkinNativeControls.kt",
        "components/ThemedBottomSheet.kt",
        "components/ThemedToolChrome.kt",
    )

    /**
     * All UI files have been migrated to [ThemedDialog] and [ThemedBottomSheet]; no legacy
     * unshaped raw modal exemptions remain.
     */
    private val legacyUnshapedModalExemptFiles = emptySet<String>()

    private val rawBlackWhiteRegex = Regex("""\bColor\.(White|Black)\b""")
    private val literalDpRegex = Regex("""\b\d+(\.\d+)?\.dp\b""")
    private val themedButtonCallRegex = Regex("""\bThemedButton\s*\(""")
    private val cornerLargeClampRegex = Regex("""\bcornerLarge\.coerceAtLeast\b""")
    private val roundedCornerShape50Regex = Regex("""\bRoundedCornerShape\(\s*50\s*\)""")
    private val modalCallRegex = Regex("""\b(ModalBottomSheet|AlertDialog)\s*\(""")
    private val topLevelShapeArgRegex = Regex("""\bshape\s*=""")

    private fun extractTopLevelCallArgs(
        lines: List<String>,
        startLine: Int,
        startCol: Int,
        maxLines: Int = 60,
    ): String {
        val topLevel = StringBuilder()
        var parenDepth = 0
        var braceDepth = 0
        var started = false
        var lineIdx = startLine
        var col = startCol
        loop@ while (lineIdx < lines.size && lineIdx < startLine + maxLines) {
            val cur = lines[lineIdx]
            while (col < cur.length) {
                val ch = cur[col]
                when (ch) {
                    '(' -> {
                        parenDepth++
                        started = true
                    }

                    ')' -> {
                        parenDepth--
                        if (started && parenDepth == 0) break@loop
                    }

                    '{' -> braceDepth++

                    '}' -> if (braceDepth > 0) braceDepth--

                    else -> {
                        if (started && parenDepth == 1 && braceDepth == 0) {
                            topLevel.append(ch)
                        }
                    }
                }
                col++
            }
            if (started && parenDepth == 1 && braceDepth == 0) {
                topLevel.append(' ')
            }
            lineIdx++
            col = 0
        }
        return topLevel.toString()
    }

    @Test
    fun noUiScreenIntroducesRawColorWhiteOrColorBlackLiterals() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            if (relPath in rawBlackWhiteExemptFiles) continue
            file.readLines().forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (rawBlackWhiteRegex.containsMatchIn(line)) {
                    violations += "$relPath:${idx + 1}: $trimmed"
                }
            }
        }

        assertTrue(
            "Found forbidden raw Color.White / Color.Black literals under viewer/ui/ " +
                "(use MaterialTheme.colorScheme or LocalLinkpoint.current tokens instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noUiScreenIntroducesUnconditionalRoundedCornerShapeDpLiterals() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            if (relPath in packBranchedShapeExemptFiles) continue
            val lines = file.readLines()
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                val startCol = line.indexOf("RoundedCornerShape(")
                if (startCol < 0) return@forEachIndexed

                // Collect the full argument list across lines up to the matching closing paren.
                val snippet = StringBuilder()
                var depth = 0
                var started = false
                var lineIdx = idx
                var col = startCol
                loop@ while (lineIdx < lines.size && lineIdx < idx + 12) {
                    val cur = lines[lineIdx]
                    while (col < cur.length) {
                        val ch = cur[col]
                        if (ch == '(') {
                            depth++
                            started = true
                        } else if (ch == ')') {
                            depth--
                            snippet.append(ch)
                            if (started && depth == 0) break@loop
                            col++
                            continue
                        }
                        if (started) snippet.append(ch)
                        col++
                    }
                    snippet.append(' ')
                    lineIdx++
                    col = 0
                }

                if (literalDpRegex.containsMatchIn(snippet)) {
                    // WorldChatBar.kt has legitimate pack-branched NavChrome geometry; allow only
                    // expressions whose opening line directly branches on NavChrome.
                    if (relPath == "WorldChatBar.kt" && trimmed.contains("NavChrome.")) {
                        return@forEachIndexed
                    }
                    violations += "$relPath:${idx + 1}: $trimmed"
                }
            }
        }

        assertTrue(
            "Found forbidden unconditional RoundedCornerShape(<literal>.dp) literals under viewer/ui/ " +
                "(use MaterialTheme.shapes or LocalLinkpointLayout.current shape helpers instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noThemedButtonOverridesLookButtonShapeWithMaterialSmall() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            val lines = file.readLines()
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                val match = themedButtonCallRegex.find(line) ?: return@forEachIndexed
                val topLevelArgs = extractTopLevelCallArgs(lines, idx, match.range.first)
                if (Regex("""\bshape\s*=\s*MaterialTheme\.shapes\.small\b""").containsMatchIn(topLevelArgs)) {
                    violations += "$relPath:${idx + 1}: $trimmed"
                }
            }
        }

        assertTrue(
            "Found ThemedButton calls overriding look.buttonShape with MaterialTheme.shapes.small " +
                "(omit shape so ThemedButton uses LocalLinkpointLook.current.buttonShape):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noUiFileClampsCornerLargeOrUsesRoundedCornerShape50() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            file.readLines().forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (cornerLargeClampRegex.containsMatchIn(line)) {
                    violations += "$relPath:${idx + 1} (cornerLarge clamp): $trimmed"
                }
                if (roundedCornerShape50Regex.containsMatchIn(line)) {
                    violations += "$relPath:${idx + 1} (RoundedCornerShape(50)): $trimmed"
                }
            }
        }

        assertTrue(
            "Found forbidden cornerLarge.coerceAtLeast clamps or RoundedCornerShape(50) literals " +
                "(use layout.cornerLarge directly and LocalLinkpointLook.current.badgeShape instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noAuditedModalBottomSheetOrAlertDialogOmitsShape() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            if (relPath in legacyUnshapedModalExemptFiles) continue
            val lines = file.readLines()
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                val match = modalCallRegex.find(line) ?: return@forEachIndexed
                val topLevelArgs = extractTopLevelCallArgs(lines, idx, match.range.first)
                if (!topLevelShapeArgRegex.containsMatchIn(topLevelArgs)) {
                    violations += "$relPath:${idx + 1} (${match.groupValues[1]}): $trimmed"
                }
            }
        }

        assertTrue(
            "Found ModalBottomSheet or AlertDialog calls omitting an explicit shape argument " +
                "(pass RoundedCornerShape(topStart = layout.cornerLarge, topEnd = layout.cornerLarge) " +
                "or LocalLinkpointLook.current.panelShape):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }
}
