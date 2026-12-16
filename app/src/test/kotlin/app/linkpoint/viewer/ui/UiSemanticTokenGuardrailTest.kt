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
        "MoreScreens.kt",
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
    private val rawDialogCallRegex = Regex("""(?<![A-Za-z0-9_])Dialog\s*\(""")
    private val circleShapeRegex = Regex("""\bCircleShape\b""")
    private val roundedCornerShapeCallRegex = Regex("""\bRoundedCornerShape\s*\(""")
    private val smallShapeOverrideRegex = Regex("""\bshape\s*=\s*MaterialTheme\.shapes\.small\b""")
    private val navChromeRegex = Regex("""\bNavChrome\.""")

    private val rawDialogExemptFiles = setOf(
        "components/ThemedDialog.kt",
        "components/AccessibleControls.kt",
    )

    private val dockedSheetAndCanonicalShellFiles = listOf(
        "SystemDialogSheetHost.kt",
        "WorldScreen.kt",
        "CanonicalPackShells.kt",
    )

    private fun readSourceLines(file: File): List<String> = file.readLines()

    private fun extractFunctionLines(lines: List<String>, signaturePrefix: String): List<Pair<Int, String>> {
        val startIdx = lines.indexOfFirst { it.trimStart().startsWith(signaturePrefix) }
        if (startIdx < 0) return emptyList()
        val result = mutableListOf<Pair<Int, String>>()
        var braceDepth = 0
        var sawBodyStart = false
        for (i in startIdx until lines.size) {
            val line = lines[i]
            result += (i + 1) to line
            for (ch in line) {
                if (ch == '{') {
                    braceDepth++
                    sawBodyStart = true
                } else if (ch == '}') {
                    braceDepth--
                }
            }
            if (sawBodyStart && braceDepth == 0) break
        }
        return result
    }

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
            readSourceLines(file).forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (rawBlackWhiteRegex.find(line) != null) {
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
            val lines = readSourceLines(file)
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                val startCol = roundedCornerShapeCallRegex.find(line)?.range?.first ?: return@forEachIndexed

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

                if (literalDpRegex.find(snippet) != null) {
                    // WorldChatBar.kt has legitimate pack-branched NavChrome geometry; allow only
                    // expressions whose opening line directly branches on NavChrome.
                    if (relPath == "WorldChatBar.kt" && navChromeRegex.find(trimmed) != null) {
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
            val lines = readSourceLines(file)
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                val match = themedButtonCallRegex.find(line) ?: return@forEachIndexed
                val topLevelArgs = extractTopLevelCallArgs(lines, idx, match.range.first)
                if (smallShapeOverrideRegex.find(topLevelArgs) != null) {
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
            readSourceLines(file).forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (cornerLargeClampRegex.find(line) != null) {
                    violations += "$relPath:${idx + 1} (cornerLarge clamp): $trimmed"
                }
                if (roundedCornerShape50Regex.find(line) != null) {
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
            val lines = readSourceLines(file)
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                val match = modalCallRegex.find(line) ?: return@forEachIndexed
                val topLevelArgs = extractTopLevelCallArgs(lines, idx, match.range.first)
                if (topLevelShapeArgRegex.find(topLevelArgs) == null) {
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

    @Test
    fun noUiScreenCallsRawDialogOutsideSharedPrimitives() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            if (relPath in rawDialogExemptFiles) continue
            readSourceLines(file).forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (rawDialogCallRegex.find(line) != null) {
                    violations += "$relPath:${idx + 1}: $trimmed"
                }
            }
        }

        assertTrue(
            "Found forbidden raw Dialog( calls under viewer/ui/ outside ThemedDialog.kt and " +
                "AccessibleControls.kt (use ThemedDialog or AccessibleModalOverlayHost instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noSharedBadgeOrAudioMuteControlUsesCircleShape() {
        val uiDir = resolveUiDir()
        val controlsFile = File(uiDir, "components/AccessibleControls.kt")
        val lines = readSourceLines(controlsFile)
        val violations = mutableListOf<String>()

        for (fnName in listOf("fun MasterAudioMuteButton(", "fun ThemedStatusBadge(")) {
            val fnLines = extractFunctionLines(lines, fnName)
            assertTrue("Expected to locate $fnName in AccessibleControls.kt", fnLines.isNotEmpty())
            for ((lineNo, line) in fnLines) {
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) continue
                if (circleShapeRegex.find(line) != null) {
                    violations += "components/AccessibleControls.kt:$lineNo ($fnName): $trimmed"
                }
            }
        }

        assertTrue(
            "Found forbidden CircleShape inside MasterAudioMuteButton or ThemedStatusBadge " +
                "(use LocalLinkpointLook.current.buttonShape / badgeShape instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noIconButtonWrapperUsesCircleShape() {
        val uiDir = resolveUiDir()
        val controlsFile = File(uiDir, "components/ThemedControls.kt")
        val lines = readSourceLines(controlsFile)
        val violations = mutableListOf<String>()

        for (fnName in listOf("fun ThemedIconButton(", "fun ThemedFilledTonalIconButton(")) {
            val fnLines = extractFunctionLines(lines, fnName)
            assertTrue("Expected to locate $fnName in ThemedControls.kt", fnLines.isNotEmpty())
            for ((lineNo, line) in fnLines) {
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) continue
                if (circleShapeRegex.find(line) != null) {
                    violations += "components/ThemedControls.kt:$lineNo ($fnName): $trimmed"
                }
            }
        }

        assertTrue(
            "Found forbidden CircleShape inside ThemedIconButton or ThemedFilledTonalIconButton " +
                "(use LocalLinkpointLook.current.buttonShape instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noDockedSheetHostOrCanonicalShellUsesHardcodedRoundedCornerShape() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()

        for (relPath in dockedSheetAndCanonicalShellFiles) {
            val file = File(uiDir, relPath)
            readSourceLines(file).forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (roundedCornerShapeCallRegex.find(line) != null) {
                    violations += "$relPath:${idx + 1}: $trimmed"
                }
            }
        }

        assertTrue(
            "Found hardcoded RoundedCornerShape( in docked sheet hosts or CanonicalPackShells.kt " +
                "(use ThemedDockedSheetSurface, sheetTopShapeFor(pack), or LocalLinkpointLook.current.panelShape):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }
}
