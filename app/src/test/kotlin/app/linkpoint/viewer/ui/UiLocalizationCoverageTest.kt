package app.linkpoint.viewer.ui

import app.linkpoint.viewer.locale.AppLanguages
import app.linkpoint.viewer.theme.CustomThemeCodec
import app.linkpoint.viewer.theme.EditableThemeToken
import app.linkpoint.viewer.theme.ThemeContrastPair
import app.linkpoint.viewer.theme.ThemeContrastWarning
import app.linkpoint.viewer.theme.ThemeValidationError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.nio.file.Files
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Automated localization regression guardrail enforced in `:app:testDebugUnitTest` and CI.
 *
 * Verifies:
 * 1. `ui-string-localization-coverage` across all Compose UI files stays >= 95%
 *    (keeping technical/debug tokens and non-alphabetic symbols explicitly exempt).
 * 2. Model-layer enums/status types (`RenderEngineBackend`, `RenderBackendProbe`) use
 *    `@StringRes` IDs and typed `RenderFallbackReason` instead of hardcoded English prose.
 * 3. Core surfaces (`Root`, `GraphicsSettingsSection`, and
 *    `render_fallback_banner` in `WorldScreen`) resolve labels via `stringResource` /
 *    `pluralStringResource` and debug builds enable `isPseudoLocalesEnabled = true` (`en-rXA`).
 * 4. Domain resource files (`strings_shell.xml`, `strings_world.xml`, `strings_settings.xml`,
 *    `strings_social.xml`, `strings_commerce.xml`) are well-formed, duplicate-free, use
 *    numbered positional format arguments (`%1$s`, `%1$d`), and define both `one` and `other`
 *    for every `<plurals>` entry.
 */
class UiLocalizationCoverageTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    private val exemptExactTokens = setOf(
        "L$", "FPS", "HUD", "GLES", "PBR", "UUID", "SLURL", "MCP", "AO", "RLVa",
        "EEP", "BOM", "LSL", "LOD", "VRAM", "RGB", "XYZ", "X", "Y", "Z", "W",
        "2D", "3D", "360°", "UI", "IM", "ID", "IP", "URL", "HTTP", "HTTPS",
        "UDP", "TCP", "DNS", "API", "JSON", "GLSL", "GLB", "DAE", "PNG", "JPEG",
        "J2K", "WAV", "OGG", "BVH", "ANIM", "COLLADA", "glTF", "MFA", "TOTP",
        "1x", "2x", "4x", "MS", "KB", "MB", "GB", "Hz", "dB", "m", "km", "s",
        "A", "B", "C", "D", "L1", "L2", "R1", "R2", "LB", "RB", "LT", "RT",
        "D-Pad", "L3", "R3", "Start", "Select",
    )

    private val exemptUnits = setOf(
        "m", "s", "ms", "px", "dp", "KB", "MB", "GB", "FPS", "Hz", "dB", "x", "X", "Y", "Z", "L",
    )

    private fun extractLiteralOnlyText(rawKotlinString: String): Pair<String, Boolean> {
        val sb = StringBuilder()
        var hasInterpolation = false
        var i = 0
        while (i < rawKotlinString.length) {
            val ch = rawKotlinString[i]
            if (ch == '\\' && i + 1 < rawKotlinString.length) {
                i += 2
                continue
            }
            if (ch == '$') {
                if (i + 1 < rawKotlinString.length && rawKotlinString[i + 1] == '{') {
                    hasInterpolation = true
                    var depth = 1
                    var j = i + 2
                    var inStr = false
                    while (j < rawKotlinString.length && depth > 0) {
                        val c = rawKotlinString[j]
                        if (inStr) {
                            if (c == '\\') {
                                j += 2
                                continue
                            }
                            if (c == '"') inStr = false
                        } else {
                            if (c == '"') {
                                inStr = true
                            } else if (c == '{') {
                                depth++
                            } else if (c == '}') {
                                depth--
                            }
                        }
                        j++
                    }
                    i = j
                    continue
                } else if (i + 1 < rawKotlinString.length && (rawKotlinString[i + 1].isLetter() || rawKotlinString[i + 1] == '_')) {
                    hasInterpolation = true
                    var j = i + 1
                    while (j < rawKotlinString.length && (rawKotlinString[j].isLetterOrDigit() || rawKotlinString[j] == '_')) {
                        j++
                    }
                    i = j
                    continue
                }
            }
            sb.append(ch)
            i++
        }
        return sb.toString().trim() to hasInterpolation
    }

    private fun isNonExemptEnglishLiteral(rawKotlinString: String): Boolean {
        val (litText, hasInterp) = extractLiteralOnlyText(rawKotlinString)
        if (litText.isEmpty() || litText in exemptExactTokens) return false
        val words = Regex("[A-Za-z]+").findAll(litText).map { it.value }.toList()
        if (words.isEmpty()) return false
        if (hasInterp && words.all { it in exemptUnits }) return false
        return true
    }

    private val textCallRegex = Regex("""(?<![A-Za-z0-9_])Text\s*\(\s*(?:text\s*=\s*)?"((?:[^"\\]|\\.)*)"""")
    private val localizedCallRegex = Regex("""\b(?:stringResource|pluralStringResource)\s*\(""")

    private fun findNonExemptTextLiterals(src: String): List<String> = textCallRegex.findAll(src)
        .map { it.groupValues[1] }
        .filter { isNonExemptEnglishLiteral(it) }
        .toList()

    private fun extractCallArgs(src: String, callName: String): List<String> {
        val results = mutableListOf<String>()
        val callRegex = Regex("""(?<![A-Za-z0-9_])$callName\s*\(""")
        val funDeclRegex = Regex("""\bfun\s+$""")
        for (match in callRegex.findAll(src)) {
            val prefix = src.substring((match.range.first - 10).coerceAtLeast(0), match.range.first)
            if (funDeclRegex.containsMatchIn(prefix)) continue
            var i = match.range.last + 1
            var depth = 1
            var inStr = false
            while (i < src.length && depth > 0) {
                val c = src[i]
                if (inStr) {
                    if (c == '\\') {
                        i += 2
                        continue
                    }
                    if (c == '"') inStr = false
                } else {
                    when (c) {
                        '"' -> inStr = true
                        '(' -> depth++
                        ')' -> depth--
                    }
                }
                i++
            }
            if (depth == 0) {
                results += src.substring(match.range.last + 1, i - 1)
            }
        }
        return results
    }

    private fun splitTopLevelArgs(argStr: String): List<String> {
        val args = mutableListOf<String>()
        var depthParen = 0
        var depthBracket = 0
        var depthBrace = 0
        var inStr = false
        var start = 0
        var i = 0
        while (i < argStr.length) {
            val c = argStr[i]
            if (inStr) {
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (c == '"') inStr = false
            } else {
                when (c) {
                    '"' -> inStr = true

                    '(' -> depthParen++

                    ')' -> depthParen--

                    '[' -> depthBracket++

                    ']' -> depthBracket--

                    '{' -> depthBrace++

                    '}' -> depthBrace--

                    ',' -> if (depthParen == 0 && depthBracket == 0 && depthBrace == 0) {
                        args += argStr.substring(start, i).trim()
                        start = i + 1
                    }
                }
            }
            i++
        }
        if (start < argStr.length) {
            val tail = argStr.substring(start).trim()
            if (tail.isNotEmpty()) args += tail
        }
        return args
    }

    @Test
    fun composeUiStringLocalizationCoverageMeetsTarget() {
        val viewerDir = resolveAppFile("src/main/kotlin/app/linkpoint/viewer")
        assertTrue("Viewer directory must exist: ${viewerDir.path}", viewerDir.isDirectory)

        val ktFiles = viewerDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .toList()
        assertTrue("Expected Kotlin files under ${viewerDir.path}", ktFiles.size >= 55)

        var localizedCount = 0
        var hardcodedEnglishCount = 0
        val offenders = mutableListOf<String>()

        for (file in ktFiles) {
            val src = file.readText()
            localizedCount += localizedCallRegex.findAll(src).count()
            for (raw in findNonExemptTextLiterals(src)) {
                hardcodedEnglishCount++
                if (offenders.size < 15) {
                    offenders += "${file.name}: \"$raw\""
                }
            }
        }

        val total = localizedCount + hardcodedEnglishCount
        assertTrue("Expected localized string calls across viewer files", total > 0)
        val coverage = localizedCount.toDouble() / total.toDouble()

        assertTrue(
            "UI string localization coverage dropped to ${"%.2f".format(coverage * 100.0)}% " +
                "($localizedCount / $total; $hardcodedEnglishCount hardcoded English Text literals). " +
                "Minimum required is 95.00%. Sample offenders: $offenders",
            coverage >= 0.95,
        )
    }

    @Test
    fun modelLayerUsesStringResAndSealedRenderFallbackReason() {
        val engineSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderEngine.kt").readText()
        assertTrue("RenderEngineBackend must expose @StringRes displayNameRes", engineSrc.contains("displayNameRes: Int"))
        assertTrue("RenderEngineBackend must expose @StringRes subtitleRes", engineSrc.contains("subtitleRes: Int"))
        assertTrue("WorldRenderEngine must annotate resource IDs with @StringRes", engineSrc.contains("StringRes"))
        assertFalse(
            "RenderEngineBackend must not embed raw English summary prose",
            engineSrc.contains("Physically based PBR materials"),
        )

        val probeSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/world/RenderBackendProbe.kt").readText()
        assertTrue("RenderBackendProbe must define sealed RenderFallbackReason", probeSrc.contains("sealed interface RenderFallbackReason"))
        assertTrue("RenderFallbackReason must include GlesVersionTooLow", probeSrc.contains("data class GlesVersionTooLow("))
        assertTrue("RenderFallbackReason must include FilamentInitFailed", probeSrc.contains("data class FilamentInitFailed("))
        assertFalse(
            "RenderBackendProbe must not embed raw English GLES fallback sentences",
            probeSrc.contains("This device reports OpenGL ES"),
        )
        assertFalse(
            "RenderBackendProbe must not embed raw English Filament init failure sentences",
            probeSrc.contains("Filament could not initialize on this GPU"),
        )

        // CustomTheme model layer uses @StringRes IDs and typed ThemeValidationError without Context.
        assertTrue(
            "EditableThemeToken must expose non-zero @StringRes labelRes",
            CustomThemeCodec.EDITABLE_THEME_TOKENS.isNotEmpty() &&
                CustomThemeCodec.EDITABLE_THEME_TOKENS.all { it.labelRes != 0 },
        )
        assertTrue(
            "ThemeContrastPair must expose non-zero @StringRes labelRes",
            CustomThemeCodec.CUSTOM_THEME_CONTRAST_PAIRS.isNotEmpty() &&
                CustomThemeCodec.CUSTOM_THEME_CONTRAST_PAIRS.all { it.labelRes != 0 },
        )
        assertEquals(
            Int::class.java,
            EditableThemeToken::class.java.getDeclaredField("labelRes").type,
        )
        assertEquals(
            Int::class.java,
            ThemeContrastPair::class.java.getDeclaredField("labelRes").type,
        )
        assertEquals(
            Int::class.java,
            ThemeContrastWarning::class.java.getDeclaredField("labelRes").type,
        )
        val validationErrors = CustomThemeCodec.validateThemeJson("").errors
        assertEquals(listOf(ThemeValidationError.EmptyInput), validationErrors)
        val validationErrorVariants = ThemeValidationError::class.java.declaredClasses
            .filter { ThemeValidationError::class.java.isAssignableFrom(it) }
        assertTrue(
            "ThemeValidationError must be an interface declaring all 9 error variants",
            ThemeValidationError::class.java.isInterface && validationErrorVariants.size == 9,
        )
    }

    @Test
    fun coreSurfacesUseStringResourcesAndDebugEnablesPseudoLocales() {
        val navModelSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/NavigationModel.kt").readText()
        val rootSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").readText()
        assertTrue("NavDestination enum must expose @StringRes labelRes", navModelSrc.contains("val labelRes: Int"))
        assertTrue("Root must resolve strings via stringResource", rootSrc.contains("stringResource("))

        val graphicsSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/GraphicsSettingsSection.kt").readText()
        assertTrue("GraphicsSettingsSection must resolve engine.displayNameRes", graphicsSrc.contains("stringResource(engine.displayNameRes)"))
        assertTrue("GraphicsSettingsSection must resolve engine.subtitleRes", graphicsSrc.contains("stringResource(engine.subtitleRes)"))
        assertTrue("GraphicsSettingsSection must format RenderFallbackReason via formatLocalized", graphicsSrc.contains("fallbackReason.formatLocalized()"))

        val worldSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt").readText()
        assertTrue("WorldScreen must define RenderFallbackReason.formatLocalized", worldSrc.contains("fun RenderFallbackReason.formatLocalized()"))
        assertTrue("WorldScreen fallback banner must format fallbackReason via stringResource", worldSrc.contains("R.string.render_fallback_running_gles"))
        assertFalse(
            "WorldScreen fallback banner must not hardcode raw English fallback sentence",
            worldSrc.contains("Running on OpenGL ES (\${renderBackendStatus.detectedGlesLabel})."),
        )

        for (surfacePath in listOf(
            "src/main/kotlin/app/linkpoint/viewer/ui/CustomThemeStudioSection.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/GridSplashPanel.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/ObjectBuySheet.kt",
            "src/main/kotlin/app/linkpoint/viewer/update/UpdateGate.kt",
        )) {
            val file = resolveAppFile(surfacePath)
            val src = file.readText()
            assertTrue("${file.name} must resolve UI strings via stringResource(", src.contains("stringResource("))
            val hardcoded = findNonExemptTextLiterals(src)
            assertTrue(
                "${file.name} must contain zero non-exempt hardcoded English Text literals (found ${hardcoded.size}: ${hardcoded.take(5)})",
                hardcoded.isEmpty(),
            )
        }

        val gradleSrc = resolveAppFile("build.gradle.kts").readText()
        assertTrue("Debug buildType must enable pseudolocales (en-rXA)", gradleSrc.contains("isPseudoLocalesEnabled = true"))
    }

    @Test
    fun wrapperAccessibilityAndSnackbarHardcodedLiteralsStayWithinRatchet() {
        val viewerDir = resolveAppFile("src/main/kotlin/app/linkpoint/viewer")
        assertTrue("Viewer directory must exist: ${viewerDir.path}", viewerDir.isDirectory)

        val ktFiles = viewerDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .toList()

        val stringLiteralRegex = Regex("""^"((?:[^"\\]|\\.)*)"$""")
        val namedStringArgRegex = Regex("""^([A-Za-z_][A-Za-z0-9_]*)\s*=\s*"((?:[^"\\]|\\.)*)"$""")
        val contentDescriptionRegex = Regex("""\bcontentDescription\s*=\s*"((?:[^"\\]|\\.)*)"""")

        val wrapperSpecs = listOf(
            "ThemedSwitchRow" to setOf("title", "summary"),
            "ThemedRadioRow" to setOf("title", "summary"),
            "ThemedSectionTitle" to setOf("title"),
            "ThemedHudChip" to setOf("label"),
            "showSnackbar" to setOf("message", "actionLabel"),
        )

        var totalHardcoded = 0
        val breakdown = linkedMapOf(
            "ThemedSwitchRow" to 0,
            "ThemedRadioRow" to 0,
            "ThemedSectionTitle" to 0,
            "ThemedHudChip" to 0,
            "contentDescription" to 0,
            "showSnackbar" to 0,
        )

        for (file in ktFiles) {
            val src = file.readText()
            for ((callName, paramNames) in wrapperSpecs) {
                for (argList in extractCallArgs(src, callName)) {
                    for ((index, arg) in splitTopLevelArgs(argList).withIndex()) {
                        val named = namedStringArgRegex.matchEntire(arg)
                        val rawLiteral = when {
                            named != null && named.groupValues[1] in paramNames -> named.groupValues[2]
                            index == 0 -> stringLiteralRegex.matchEntire(arg)?.groupValues?.get(1)
                            else -> null
                        }
                        if (rawLiteral != null && isNonExemptEnglishLiteral(rawLiteral)) {
                            totalHardcoded++
                            breakdown[callName] = breakdown.getValue(callName) + 1
                        }
                    }
                }
            }
            for (match in contentDescriptionRegex.findAll(src)) {
                if (isNonExemptEnglishLiteral(match.groupValues[1])) {
                    totalHardcoded++
                    breakdown["contentDescription"] = breakdown.getValue("contentDescription") + 1
                }
            }
        }

        val maxAllowed = 479
        assertTrue(
            "Hardcoded English literals in wrapper composables, contentDescription, and showSnackbar " +
                "exceeded ratchet ceiling of $maxAllowed (found $totalHardcoded; breakdown=$breakdown). " +
                "Extract new strings to values/strings_*.xml instead of adding hardcoded English literals.",
            totalHardcoded <= maxAllowed,
        )
    }

    internal fun discoverBaseStringCatalogs(valuesDir: File): List<String> {
        val discovered = valuesDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("strings") && it.name.endsWith(".xml") }
            ?.map { it.name }
            ?.sorted()
            .orEmpty()
        assertTrue("Expected strings.xml under ${valuesDir.path}", "strings.xml" in discovered)
        return discovered
    }

    internal fun findOutOfOrderKeys(entries: List<Pair<String, String>>): List<String> {
        val violations = mutableListOf<String>()
        for (i in 1 until entries.size) {
            val (prevName, prevTag) = entries[i - 1]
            val (currName, currTag) = entries[i]
            val cmp = compareValuesBy(currName to currTag, prevName to prevTag, { it.first }, { it.second })
            if (cmp < 0) {
                violations += "$currTag:$currName after $prevTag:$prevName"
            }
        }
        return violations
    }

    @Test
    fun domainStringResourcesAreValidPositionalAndCompletePlurals() {
        val valuesDir = resolveAppFile("src/main/res/values")
        val allXmlFiles = discoverBaseStringCatalogs(valuesDir)

        val factory = DocumentBuilderFactory.newInstance()
        val seenKeys = mutableMapOf<String, String>()
        val unnumberedFormatRegex = Regex("""(?<!%)%(?!%|\d+\$)[sdfoxegac]""")

        var totalStrings = 0
        var totalPlurals = 0

        for (fileName in allXmlFiles) {
            val xmlFile = File(valuesDir, fileName)
            assertTrue("Expected string resource file: ${xmlFile.path}", xmlFile.isFile)
            val doc = factory.newDocumentBuilder().parse(xmlFile)
            val children = doc.documentElement.childNodes
            val orderedEntries = mutableListOf<Pair<String, String>>()
            for (i in 0 until children.length) {
                val node = children.item(i) as? Element ?: continue
                val name = node.getAttribute("name")
                assertTrue("Resource in $fileName must have a name", name.isNotBlank())
                orderedEntries += name to node.tagName
                val keyId = "${node.tagName}:$name"
                val prev = seenKeys.put(keyId, fileName)
                assertTrue("Duplicate resource $keyId in $prev and $fileName", prev == null)

                when (node.tagName) {
                    "string" -> {
                        totalStrings++
                        val text = node.textContent ?: ""
                        if (node.getAttribute("formatted") != "false") {
                            assertFalse(
                                "Unnumbered format specifier in $fileName/$name: \"$text\"",
                                unnumberedFormatRegex.containsMatchIn(text),
                            )
                        }
                    }

                    "plurals" -> {
                        totalPlurals++
                        val items = node.getElementsByTagName("item")
                        val quantities = mutableSetOf<String>()
                        for (j in 0 until items.length) {
                            val item = items.item(j) as Element
                            quantities += item.getAttribute("quantity")
                            val text = item.textContent ?: ""
                            assertFalse(
                                "Unnumbered format specifier in plurals $fileName/$name: \"$text\"",
                                unnumberedFormatRegex.containsMatchIn(text),
                            )
                        }
                        assertTrue("Plurals $fileName/$name must define 'one' quantity", "one" in quantities)
                        assertTrue("Plurals $fileName/$name must define 'other' quantity", "other" in quantities)
                    }
                }
            }
            val outOfOrder = findOutOfOrderKeys(orderedEntries)
            assertTrue(
                "Keys in values/$fileName are not alphabetically sorted (${outOfOrder.take(5)}). " +
                    "Run: python3 tools/ci/sort_string_catalogs.py --fix",
                outOfOrder.isEmpty(),
            )
        }

        assertTrue("Expected >= 400 extracted strings across domain XML files (found $totalStrings)", totalStrings >= 400)
        assertTrue("Expected >= 5 plurals entries across XML files (found $totalPlurals)", totalPlurals >= 5)
    }

    private fun localeDirToBcp47Tag(localeDirName: String): String {
        val qualifier = localeDirName.removePrefix("values-")
        return qualifier.replace(Regex("-r([A-Z]{2})$"), "-$1")
    }

    private fun parseEnglishPassthroughAllowlist(file: File): Map<String, Set<String>> {
        val sections = linkedMapOf<String, MutableSet<String>>()
        var currentSection: String? = null
        file.readLines().forEachIndexed { idx, rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            if (line.startsWith("[") && line.endsWith("]")) {
                val sectionName = line.substring(1, line.length - 1).trim()
                currentSection = sectionName
                sections.putIfAbsent(sectionName, linkedSetOf())
            } else {
                val section = requireNotNull(currentSection) {
                    "Allowlist entry before section header at ${file.name}:${idx + 1}: $line"
                }
                sections.getValue(section).add(line)
            }
        }
        return sections
    }

    private val passthroughWhitespaceRegex = Regex("""[\s\u00A0]+""")
    private val passthroughPunctuationRegex = Regex("""[^\p{L}\p{N}\s%$]""")

    private fun normalizeForPassthroughComparison(text: String): String = text
        .lowercase(java.util.Locale.ROOT)
        .let { passthroughPunctuationRegex.replace(it, "") }
        .let { passthroughWhitespaceRegex.replace(it, " ") }
        .trim()

    internal fun findEnglishPassthroughViolations(
        localeDirName: String,
        fileName: String,
        localizedStrings: Map<String, String>,
        localizedPlurals: Map<String, Map<String, String>>,
        baseStrings: Map<String, String>,
        basePlurals: Map<String, Set<String>>,
        allowlist: Map<String, Set<String>>,
    ): List<String> {
        val allowed = (allowlist["global"].orEmpty()) + (allowlist[localeDirName].orEmpty())
        val violations = mutableListOf<String>()
        for ((name, text) in localizedStrings) {
            val baseText = baseStrings[name] ?: continue
            val baseWithoutPlaceholders = formatPlaceholderStripRegex.replace(baseText, "")
            val hasAsciiLetters = baseAsciiLetterRegex.find(baseWithoutPlaceholders) != null
            val isPassthrough = text.trim() == baseText.trim() ||
                (hasAsciiLetters && normalizeForPassthroughComparison(text) == normalizeForPassthroughComparison(baseText))
            if (isPassthrough && "string:$name" !in allowed) {
                violations += "$localeDirName/$fileName:string:$name (\"$text\")"
            }
        }
        for ((name, items) in localizedPlurals) {
            val baseTexts = basePlurals[name] ?: continue
            val normalizedBaseTexts = baseTexts.map(::normalizeForPassthroughComparison).toSet()
            for ((quantity, text) in items) {
                val isPassthrough = text.trim() in baseTexts ||
                    normalizeForPassthroughComparison(text) in normalizedBaseTexts
                if (isPassthrough &&
                    "plurals:$name" !in allowed &&
                    "plurals:$name[$quantity]" !in allowed
                ) {
                    violations += "$localeDirName/$fileName:plurals:$name[$quantity] (\"$text\")"
                }
            }
        }
        return violations
    }

    private val requiredProtocolSchemes = listOf(
        "secondlife://",
        "hop://",
        "wss://",
        "https://",
        "http://",
        "sl://",
        "mailto:",
    )

    private val targetScriptRegexByLocale = mapOf(
        "values-ar" to Regex("""[\u0600-\u06FF\u0750-\u077F\u08A0-\u08FF]"""),
        "values-ja" to Regex("""[\u3040-\u309F\u30A0-\u30FF\u4E00-\u9FFF]"""),
        "values-ko" to Regex("""[\uAC00-\uD7AF\u1100-\u11FF\u3130-\u318F]"""),
        "values-ru" to Regex("""[\u0400-\u04FF]"""),
        "values-zh-rCN" to Regex("""[\u4E00-\u9FFF]"""),
    )

    private val formatPlaceholderStripRegex = Regex(
        """%(?:\d+\$)?(?:[-+# 0,(]*(?:\d+)?(?:\.\d+)?)?[sdfoxegacSDX]|%%""",
    )
    private val hallucinatedSymbolRegex = Regex("""[♥ღ❤]""")
    private val asteriskOnlyRegex = Regex("""^[\s*]+$""")
    private val parenEchoRegex = Regex("""([A-Za-z]{3,})\s*\(\s*\1\s*\)""", RegexOption.IGNORE_CASE)
    private val doubleEscapedXmlEntityRegex = Regex("""&amp;(?:amp|lt|gt|quot|apos);""")
    private val repeatedWordRegex = Regex(
        """(?<![\p{L}\p{N}_])([\p{L}\p{N}_]{2,})(?:[\s・.,،\-]+\1){1,}(?![\p{L}\p{N}_])""",
        RegexOption.IGNORE_CASE,
    )
    private val repeatedNonLatinChunkRegex = Regex("""([\u3040-\u30FF\u4E00-\u9FFF\uAC00-\uD7AF]{2,8})(?:[\s・.,،]*\1){1,}""")
    private val repeatedSeparatedCharRegex = Regex(
        """(?<![\p{L}\p{N}_])([^\s\d.,:;!?()\[\]{}\-/\\])(?:[\s・.]+\1){1,}(?![\p{L}\p{N}_])""",
    )
    private val japaneseWholeDupRegex = Regex("""^([\u3040-\u30FF\u4E00-\u9FFF]{2,10})[\s・]*\1(?:[\s・]*\1)*$""")
    private val repetitionExemptPhrases = listOf(
        "Sie sie",
        "vous vous",
        "サインイン",
        "スターター",
        "アイデンティティ",
        "オーバーレイ レイアウト",
        "오버레이 레이아웃",
    )
    private val uriStripRegex = Regex("""(?:https?|wss?|secondlife|hop|sl)://\S+|mailto:\S+""", RegexOption.IGNORE_CASE)
    private val exemptEnglishPhrasesRegex = Regex(
        """\b(?:Bakes on Mesh|Second Life\s*/\s*OpenSim|Second Life ModifyLand|Second Life Twin-Stick|AES-GCM Keystore|Lovense Standard API|Lovense Remote\s*/\s*Connect|Lovense Remote|Lovense Connect|Push-to-Talk|Wi-Fi\s*/\s*LAN|OpenGL ES|Filament PBR|Picture-in-Picture|SendUserReportWithScreenshot)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val embeddedEnglishRunRegex = Regex("""\b[A-Za-z]{2,}(?:[\s\-/]+[A-Za-z]{2,}){2,}\b""")
    private val baseAsciiLetterRegex = Regex("""[A-Za-z]""")
    private val baseAsciiWordRegex = Regex("""[A-Za-z]{2,}""")
    private val anyUnicodeLetterRegex = Regex("""\p{L}""")
    private val time12HourRegex = Regex("""\b\d{1,2}:\d{2}\s*(?:AM|PM)\b""", RegexOption.IGNORE_CASE)
    private val time24HourRegex = Regex("""\b\d{1,2}:\d{2}\b""")
    private val xmlNameAttrRegex = Regex("""\bname\s*=\s*"([^"]+)"""")

    internal fun findRawXmlEntityViolations(
        localeDirName: String,
        fileName: String,
        rawXml: String,
    ): List<String> {
        val violations = mutableListOf<String>()
        rawXml.lineSequence().forEachIndexed { idx, line ->
            if (doubleEscapedXmlEntityRegex.find(line) != null) {
                val key = xmlNameAttrRegex.find(line)?.groupValues?.get(1) ?: "line:${idx + 1}"
                violations += "$localeDirName/$fileName:$key [double_escaped_entity] (\"${line.trim()}\")"
            }
        }
        return violations
    }

    private fun stripRepetitionExemptions(text: String): String {
        var cleaned = formatPlaceholderStripRegex.replace(text, " 0 ")
        for (phrase in repetitionExemptPhrases) {
            cleaned = cleaned.replace(phrase, " 0 ")
        }
        return cleaned
    }

    private fun hasRepetitionLoop(text: String, localeDirName: String): Boolean {
        val cleaned = stripRepetitionExemptions(text)
        if (repeatedWordRegex.find(cleaned) != null) return true
        if (repeatedNonLatinChunkRegex.find(cleaned) != null) return true
        if (repeatedSeparatedCharRegex.find(cleaned) != null) return true
        if (localeDirName == "values-ja" && japaneseWholeDupRegex.matches(cleaned.trim())) return true
        return false
    }

    private fun hasEmbeddedEnglishRun(text: String): Boolean {
        val withoutPlaceholders = formatPlaceholderStripRegex.replace(text, " ")
        val withoutUris = uriStripRegex.replace(withoutPlaceholders, " ")
        val withoutExempt = exemptEnglishPhrasesRegex.replace(withoutUris, " ")
        return embeddedEnglishRunRegex.find(withoutExempt) != null
    }

    private fun isValidTime12To24Conversion(baseText: String, localizedText: String): Boolean = time12HourRegex.find(baseText) != null && time24HourRegex.find(localizedText) != null

    private fun checkSemanticQualityForEntry(
        localeDirName: String,
        fileName: String,
        resourceLabel: String,
        allowlistKeys: List<String>,
        baseText: String,
        localizedText: String,
        allowed: Set<String>,
        violations: MutableList<String>,
    ) {
        val isAllowlisted = allowlistKeys.any { it in allowed }

        // 1. SentencePiece unknown token (U+2047 ⁇)
        if ("\u2047" in localizedText && "\u2047" !in baseText) {
            violations += "$localeDirName/$fileName:$resourceLabel [u2047_unk] (\"$localizedText\")"
        }

        // 2. NMT repetition loops, hallucinated symbols, asterisk-only garbage, parenthesized echo loops
        if (hallucinatedSymbolRegex.find(localizedText) != null && hallucinatedSymbolRegex.find(baseText) == null) {
            violations += "$localeDirName/$fileName:$resourceLabel [symbol_hallucination] (\"$localizedText\")"
        }
        if (asteriskOnlyRegex.matches(localizedText) && !asteriskOnlyRegex.matches(baseText)) {
            violations += "$localeDirName/$fileName:$resourceLabel [asterisk_only] (\"$localizedText\")"
        }
        if (parenEchoRegex.find(localizedText) != null && parenEchoRegex.find(baseText) == null) {
            violations += "$localeDirName/$fileName:$resourceLabel [paren_echo] (\"$localizedText\")"
        }
        if (hasRepetitionLoop(localizedText, localeDirName) && !hasRepetitionLoop(baseText, localeDirName)) {
            violations += "$localeDirName/$fileName:$resourceLabel [repetition_loop] (\"$localizedText\")"
        }

        // 3. Exact lowercase protocol scheme preservation
        for (scheme in requiredProtocolSchemes) {
            if (scheme in baseText && scheme !in localizedText) {
                violations += "$localeDirName/$fileName:$resourceLabel [uri_scheme:$scheme] (\"$localizedText\")"
            }
        }

        // 4. Ampersand-to-escaped-quote substitution (\" replacing base &)
        if ("&" in baseText && "&" !in localizedText && "\\\"" in localizedText && "\\\"" !in baseText) {
            violations += "$localeDirName/$fileName:$resourceLabel [amp_to_quote] (\"$localizedText\")"
        }

        val isTimeConversion = isValidTime12To24Conversion(baseText, localizedText)
        val baseWithoutPlaceholders = formatPlaceholderStripRegex.replace(baseText, "")
        val locWithoutPlaceholders = formatPlaceholderStripRegex.replace(localizedText, "")

        // 5. Target-script presence in non-Latin locales
        val scriptRegex = targetScriptRegexByLocale[localeDirName]
        if (scriptRegex != null &&
            !isAllowlisted &&
            !isTimeConversion &&
            baseAsciiLetterRegex.find(baseWithoutPlaceholders) != null &&
            scriptRegex.find(localizedText) == null
        ) {
            violations += "$localeDirName/$fileName:$resourceLabel [missing_target_script] (\"$localizedText\")"
        }

        // 6. Placeholder-only translation when base English contains non-placeholder prose words
        if (!isAllowlisted &&
            !isTimeConversion &&
            baseAsciiWordRegex.find(baseWithoutPlaceholders) != null &&
            anyUnicodeLetterRegex.find(locWithoutPlaceholders) == null
        ) {
            violations += "$localeDirName/$fileName:$resourceLabel [placeholder_only] (\"$localizedText\")"
        }

        // 7. Embedded English prose run (3+ consecutive ASCII words) in non-Latin locales
        if (scriptRegex != null &&
            !isAllowlisted &&
            hasEmbeddedEnglishRun(localizedText)
        ) {
            violations += "$localeDirName/$fileName:$resourceLabel [embedded_english] (\"$localizedText\")"
        }

        // 8. Arabic RTL directional arrow must flip LTR → to RTL ←
        if (localeDirName == "values-ar" &&
            "→" in baseText &&
            "→" in localizedText
        ) {
            violations += "$localeDirName/$fileName:$resourceLabel [unflipped_rtl_arrow] (\"$localizedText\")"
        }
    }

    internal fun findSemanticQualityViolations(
        localeDirName: String,
        fileName: String,
        localizedStrings: Map<String, String>,
        localizedPlurals: Map<String, Map<String, String>>,
        baseStrings: Map<String, String>,
        basePlurals: Map<String, String>,
        allowlist: Map<String, Set<String>>,
    ): List<String> {
        val allowed = (allowlist["global"].orEmpty()) + (allowlist[localeDirName].orEmpty())
        val violations = mutableListOf<String>()
        for ((name, text) in localizedStrings) {
            val baseText = baseStrings[name] ?: continue
            checkSemanticQualityForEntry(
                localeDirName = localeDirName,
                fileName = fileName,
                resourceLabel = "string:$name",
                allowlistKeys = listOf("string:$name"),
                baseText = baseText,
                localizedText = text,
                allowed = allowed,
                violations = violations,
            )
        }
        for ((name, items) in localizedPlurals) {
            val baseOther = basePlurals[name] ?: continue
            for ((quantity, text) in items) {
                checkSemanticQualityForEntry(
                    localeDirName = localeDirName,
                    fileName = fileName,
                    resourceLabel = "plurals:$name[$quantity]",
                    allowlistKeys = listOf("plurals:$name", "plurals:$name[$quantity]"),
                    baseText = baseOther,
                    localizedText = text,
                    allowed = allowed,
                    violations = violations,
                )
            }
        }
        return violations
    }

    @Test
    fun tier1LocalePacksHaveFullKeyPluralAndPlaceholderParity() {
        val gradleFile = resolveAppFile("build.gradle.kts")
        assertTrue("Expected app/build.gradle.kts at ${gradleFile.path}", gradleFile.isFile)
        val gradleText = gradleFile.readText()
        assertTrue(
            "app/build.gradle.kts must enable automatic per-app localeConfig generation (generateLocaleConfig = true)",
            Regex("""generateLocaleConfig\s*=\s*true""").containsMatchIn(gradleText),
        )

        val resDir = resolveAppFile("src/main/res")
        val resourcesProps = File(resDir, "resources.properties")
        assertTrue("Expected app/src/main/res/resources.properties", resourcesProps.isFile)
        assertTrue(
            "app/src/main/res/resources.properties must declare unqualifiedResLocale=en",
            resourcesProps.readLines().any { it.trim() == "unqualifiedResLocale=en" },
        )

        val baseDir = File(resDir, "values")
        val xmlFiles = discoverBaseStringCatalogs(baseDir)
        assertTier1CatalogParity(resDir, xmlFiles)
    }

    @Test
    fun settingsCatalogHasFullTier1ParityAndSemanticQuality() {
        val resDir = resolveAppFile("src/main/res")
        assertTier1CatalogParity(resDir, listOf("strings_settings.xml"))
    }

    private fun assertTier1CatalogParity(resDir: File, xmlFiles: List<String>) {
        val baseDir = File(resDir, "values")

        val tier1Locales = linkedMapOf(
            "values-es" to setOf("one", "many", "other"),
            "values-pt-rBR" to setOf("one", "many", "other"),
            "values-fr" to setOf("one", "many", "other"),
            "values-de" to setOf("one", "other"),
            "values-it" to setOf("one", "many", "other"),
            "values-ru" to setOf("one", "few", "many", "other"),
            "values-ja" to setOf("other"),
            "values-ko" to setOf("other"),
            "values-zh-rCN" to setOf("other"),
            "values-ar" to setOf("zero", "one", "two", "few", "many", "other"),
        )

        // Verify 1:1 directory-to-BCP-47-tag parity with AppLanguages.ALL and actual res/values-* directories.
        val expectedNonEnglishTags = AppLanguages.ALL
            .map { it.tag }
            .filter { it != "en" }
            .toSet()
        val configuredTags = tier1Locales.keys.map(::localeDirToBcp47Tag).toSet()
        assertEquals(
            "Expected tier1Locales directories to match non-English AppLanguages.ALL tags 1:1",
            expectedNonEnglishTags,
            configuredTags,
        )
        val actualLocaleDirs = resDir.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("values-") && File(it, "strings.xml").isFile }
            ?.map { it.name }
            ?.toSet()
            .orEmpty()
        assertEquals(
            "Expected res/values-* locale directories to match tier1Locales 1:1",
            tier1Locales.keys,
            actualLocaleDirs,
        )

        val allowlistFile = resolveAppFile("src/test/resources/localization/english_passthrough_allowlist.txt")
        assertTrue("Expected passthrough allowlist at ${allowlistFile.path}", allowlistFile.isFile)
        val passthroughAllowlist = parseEnglishPassthroughAllowlist(allowlistFile)
        val validAllowlistSections = setOf("global") + tier1Locales.keys
        val unknownSections = passthroughAllowlist.keys - validAllowlistSections
        assertTrue(
            "Unknown sections in ${allowlistFile.name}: $unknownSections",
            unknownSections.isEmpty(),
        )

        val unnumberedFormatRegex = Regex("""(?<!%)%(?!%|\d+\$)[sdfoxegacSDX]""")
        val positionalFormatRegex = Regex("""(?<!%)%(\d+)\$(?:[-+# 0,(]*(?:\d+)?(?:\.\d+)?)?([sdfoxegacSDX])""")

        fun extractPlaceholders(text: String): Map<Int, String> {
            val result = mutableMapOf<Int, String>()
            for (match in positionalFormatRegex.findAll(text)) {
                val index = match.groupValues[1].toInt()
                val type = match.groupValues[2].lowercase()
                result[index] = type
            }
            return result
        }

        val factory = DocumentBuilderFactory.newInstance()

        data class BaseStringEntry(
            val translatable: Boolean,
            val formatted: Boolean,
            val text: String,
            val placeholders: Map<Int, String>,
        )

        data class BasePluralEntry(
            val itemTexts: Set<String>,
            val otherText: String,
            val placeholders: Map<Int, String>,
        )

        val baseStringsByFile = mutableMapOf<String, Map<String, BaseStringEntry>>()
        val basePluralsByFile = mutableMapOf<String, Map<String, BasePluralEntry>>()

        for (fileName in xmlFiles) {
            val baseFile = File(baseDir, fileName)
            assertTrue("Expected base XML file: ${baseFile.path}", baseFile.isFile)
            val doc = factory.newDocumentBuilder().parse(baseFile)
            val strings = linkedMapOf<String, BaseStringEntry>()
            val plurals = linkedMapOf<String, BasePluralEntry>()
            val children = doc.documentElement.childNodes
            for (i in 0 until children.length) {
                val node = children.item(i) as? Element ?: continue
                val name = node.getAttribute("name")
                when (node.tagName) {
                    "string" -> {
                        val translatable = node.getAttribute("translatable") != "false"
                        val formatted = node.getAttribute("formatted") != "false"
                        val text = node.textContent ?: ""
                        strings[name] = BaseStringEntry(
                            translatable = translatable,
                            formatted = formatted,
                            text = text,
                            placeholders = if (formatted) extractPlaceholders(text) else emptyMap(),
                        )
                    }

                    "plurals" -> {
                        val items = node.getElementsByTagName("item")
                        var otherPlaceholders = emptyMap<Int, String>()
                        var otherText = ""
                        val itemTexts = mutableSetOf<String>()
                        for (j in 0 until items.length) {
                            val item = items.item(j) as Element
                            val itemText = item.textContent ?: ""
                            itemTexts += itemText.trim()
                            if (item.getAttribute("quantity") == "other") {
                                otherText = itemText
                                otherPlaceholders = extractPlaceholders(itemText)
                            }
                        }
                        plurals[name] = BasePluralEntry(
                            itemTexts = itemTexts,
                            otherText = otherText,
                            placeholders = otherPlaceholders,
                        )
                    }
                }
            }
            baseStringsByFile[fileName] = strings
            basePluralsByFile[fileName] = plurals
        }

        val passthroughViolations = mutableListOf<String>()
        val semanticViolations = mutableListOf<String>()

        for ((localeDirName, expectedQuantities) in tier1Locales) {
            val localeDir = File(resDir, localeDirName)
            assertTrue("Missing Tier-1 locale directory: ${localeDir.path}", localeDir.isDirectory)

            for (fileName in xmlFiles) {
                val localeFile = File(localeDir, fileName)
                assertTrue("Missing translated catalog: ${localeFile.path}", localeFile.isFile)
                val doc = factory.newDocumentBuilder().parse(localeFile)
                val baseStrings = baseStringsByFile.getValue(fileName)
                val basePlurals = basePluralsByFile.getValue(fileName)

                val expectedTranslatableStrings = baseStrings.filterValues { it.translatable }.keys
                val nonTranslatableStrings = baseStrings.filterValues { !it.translatable }.keys
                val foundStrings = mutableMapOf<String, String>()
                val foundPlurals = mutableMapOf<String, Map<String, String>>()
                val orderedEntries = mutableListOf<Pair<String, String>>()

                val children = doc.documentElement.childNodes
                for (i in 0 until children.length) {
                    val node = children.item(i) as? Element ?: continue
                    val name = node.getAttribute("name")
                    orderedEntries += name to node.tagName
                    when (node.tagName) {
                        "string" -> {
                            assertFalse(
                                "Non-translatable string $name must be omitted from $localeDirName/$fileName",
                                name in nonTranslatableStrings,
                            )
                            val base = baseStrings[name]
                            assertTrue(
                                "Extra string $name in $localeDirName/$fileName not present in values/$fileName",
                                base != null && base.translatable,
                            )
                            val text = node.textContent ?: ""
                            assertTrue(
                                "Duplicate string $name in $localeDirName/$fileName",
                                foundStrings.put(name, text) == null,
                            )
                            assertTrue(
                                "Blank translation for $name in $localeDirName/$fileName",
                                text.isNotBlank(),
                            )
                            if (base!!.formatted) {
                                assertFalse(
                                    "Unnumbered format specifier in $localeDirName/$fileName/$name: \"$text\"",
                                    unnumberedFormatRegex.containsMatchIn(text),
                                )
                                val actualPlaceholders = extractPlaceholders(text)
                                assertTrue(
                                    "Placeholder mismatch in $localeDirName/$fileName/$name: " +
                                        "expected=${base.placeholders} actual=$actualPlaceholders text=\"$text\"",
                                    actualPlaceholders == base.placeholders,
                                )
                            }
                        }

                        "plurals" -> {
                            val base = basePlurals[name]
                            assertTrue(
                                "Extra plurals $name in $localeDirName/$fileName not present in values/$fileName",
                                base != null,
                            )
                            val items = node.getElementsByTagName("item")
                            val actualQuantities = mutableMapOf<String, String>()
                            for (j in 0 until items.length) {
                                val item = items.item(j) as Element
                                val q = item.getAttribute("quantity")
                                val text = item.textContent ?: ""
                                assertTrue(
                                    "Duplicate quantity '$q' in $localeDirName/$fileName/$name",
                                    actualQuantities.put(q, text) == null,
                                )
                                assertTrue(
                                    "Blank plural '$q' for $name in $localeDirName/$fileName",
                                    text.isNotBlank(),
                                )
                                assertFalse(
                                    "Unnumbered format specifier in $localeDirName/$fileName/$name[$q]: \"$text\"",
                                    unnumberedFormatRegex.containsMatchIn(text),
                                )
                                val actualPlaceholders = extractPlaceholders(text)
                                assertTrue(
                                    "Placeholder mismatch in $localeDirName/$fileName/$name[$q]: " +
                                        "expected=${base!!.placeholders} actual=$actualPlaceholders text=\"$text\"",
                                    actualPlaceholders == base.placeholders,
                                )
                            }
                            assertTrue(
                                "Duplicate plurals $name in $localeDirName/$fileName",
                                foundPlurals.put(name, actualQuantities) == null,
                            )
                            assertTrue(
                                "CLDR plural quantity mismatch in $localeDirName/$fileName/$name: " +
                                    "expected=$expectedQuantities actual=${actualQuantities.keys}",
                                actualQuantities.keys == expectedQuantities,
                            )
                        }
                    }
                }

                val outOfOrder = findOutOfOrderKeys(orderedEntries)
                assertTrue(
                    "Keys in $localeDirName/$fileName are not alphabetically sorted (${outOfOrder.take(5)}). " +
                        "Run: python3 tools/ci/sort_string_catalogs.py --fix",
                    outOfOrder.isEmpty(),
                )

                val missingStrings = expectedTranslatableStrings - foundStrings.keys
                assertTrue(
                    "Missing strings in $localeDirName/$fileName (${missingStrings.size}): ${missingStrings.take(10)}",
                    missingStrings.isEmpty(),
                )
                val missingPlurals = basePlurals.keys - foundPlurals.keys
                assertTrue(
                    "Missing plurals in $localeDirName/$fileName (${missingPlurals.size}): ${missingPlurals.take(10)}",
                    missingPlurals.isEmpty(),
                )

                passthroughViolations += findEnglishPassthroughViolations(
                    localeDirName = localeDirName,
                    fileName = fileName,
                    localizedStrings = foundStrings,
                    localizedPlurals = foundPlurals,
                    baseStrings = baseStrings.mapValues { it.value.text },
                    basePlurals = basePlurals.mapValues { it.value.itemTexts },
                    allowlist = passthroughAllowlist,
                )

                val rawXml = Files.readString(localeFile.toPath())
                semanticViolations += findRawXmlEntityViolations(
                    localeDirName = localeDirName,
                    fileName = fileName,
                    rawXml = rawXml,
                )
                semanticViolations += findSemanticQualityViolations(
                    localeDirName = localeDirName,
                    fileName = fileName,
                    localizedStrings = foundStrings,
                    localizedPlurals = foundPlurals,
                    baseStrings = baseStrings.mapValues { it.value.text },
                    basePlurals = basePlurals.mapValues { it.value.otherText },
                    allowlist = passthroughAllowlist,
                )
            }
        }

        assertTrue(
            "Found ${passthroughViolations.size} untranslated English passthrough string(s)/plural(s) " +
                "not in ${allowlistFile.name}: ${passthroughViolations.take(20)}",
            passthroughViolations.isEmpty(),
        )
        assertTrue(
            "Found ${semanticViolations.size} localization semantic quality violation(s): " +
                "${semanticViolations.take(20)}",
            semanticViolations.isEmpty(),
        )
    }

    @Test
    fun antiEnglishPassthroughValidatorRejectsCopiedEnglishStringsAndPlurals() {
        val baseStrings = mapOf(
            "sample_greeting" to "Welcome to Second Life",
            "sample_brand" to "Second Life",
            "sample_case_punct" to "Close purchase preview",
            "sample_trailing_period" to "Beacon",
        )
        val basePlurals = mapOf(
            "sample_items" to setOf("%1\$d item", "%1\$d items"),
            "sample_cognate_plural" to setOf("%1\$d participant", "%1\$d participants"),
        )
        val allowlist = mapOf(
            "global" to setOf("string:sample_brand"),
            "values-fr" to setOf("plurals:sample_cognate_plural[one]"),
        )

        val violations = findEnglishPassthroughViolations(
            localeDirName = "values-fr",
            fileName = "strings.xml",
            localizedStrings = mapOf(
                "sample_greeting" to "Welcome to Second Life",
                "sample_brand" to "Second Life",
                "sample_case_punct" to "Close Purchase Preview",
                "sample_trailing_period" to "Beacon.",
            ),
            localizedPlurals = mapOf(
                "sample_items" to mapOf("one" to "%1\$d item", "other" to "%1\$d objets"),
                "sample_cognate_plural" to mapOf("one" to "%1\$d participant", "other" to "%1\$d participants"),
            ),
            baseStrings = baseStrings,
            basePlurals = basePlurals,
            allowlist = allowlist,
        )

        assertEquals(
            listOf(
                "values-fr/strings.xml:string:sample_greeting (\"Welcome to Second Life\")",
                "values-fr/strings.xml:string:sample_case_punct (\"Close Purchase Preview\")",
                "values-fr/strings.xml:string:sample_trailing_period (\"Beacon.\")",
                "values-fr/strings.xml:plurals:sample_items[one] (\"%1\$d item\")",
                "values-fr/strings.xml:plurals:sample_cognate_plural[other] (\"%1\$d participants\")",
            ),
            violations,
        )
    }

    @Test
    fun semanticQualityValidatorsRejectAllCorruptionClasses() {
        val rawXml = """
            <resources>
                <string name="bad_amp">Conexión &amp;amp; fondo</string>
                <string name="bad_gt">Sonidos &amp;gt; texto</string>
                <string name="bad_lt">A &amp;lt; B</string>
                <string name="bad_quot">&amp;quot;Hola&amp;quot;</string>
                <string name="bad_apos">l&amp;apos;état</string>
                <string name="good_entity">Conexión &amp; fondo</string>
            </resources>
        """.trimIndent()
        val entityViolations = findRawXmlEntityViolations("values-es", "strings_settings.xml", rawXml)
        assertEquals(5, entityViolations.size)
        assertTrue(entityViolations.all { "[double_escaped_entity]" in it })
        assertTrue(entityViolations.any { "bad_amp" in it })
        assertTrue(entityViolations.any { "bad_gt" in it })
        assertTrue(entityViolations.any { "bad_lt" in it })
        assertTrue(entityViolations.any { "bad_quot" in it })
        assertTrue(entityViolations.any { "bad_apos" in it })

        val esViolations = findSemanticQualityViolations(
            localeDirName = "values-es",
            fileName = "strings_settings.xml",
            localizedStrings = mapOf(
                "amp_quote" to "Conexión \\\" Antecedentes \\\"",
                "downgraded_wss" to "URL cifrada (ws://)",
                "placeholder_only" to "(%1\$s)",
            ),
            localizedPlurals = emptyMap(),
            baseStrings = mapOf(
                "amp_quote" to "Connection & Background",
                "downgraded_wss" to "Encrypted URL (wss://)",
                "placeholder_only" to "Allowed (%1\$s)",
            ),
            basePlurals = emptyMap(),
            allowlist = emptyMap(),
        )
        assertTrue(esViolations.any { "[amp_to_quote]" in it && "amp_quote" in it })
        assertTrue(esViolations.any { "[uri_scheme:wss://]" in it && "downgraded_wss" in it })
        assertTrue(esViolations.any { "[placeholder_only]" in it && "placeholder_only" in it })

        val deCaseViolations = findSemanticQualityViolations(
            localeDirName = "values-de",
            fileName = "strings_shell.xml",
            localizedStrings = mapOf(
                "scheme_case" to "Tippen Sie auf Secondlife:// oder Hop://",
            ),
            localizedPlurals = emptyMap(),
            baseStrings = mapOf(
                "scheme_case" to "Tap secondlife:// or hop://",
            ),
            basePlurals = emptyMap(),
            allowlist = emptyMap(),
        )
        assertTrue(deCaseViolations.any { "[uri_scheme:secondlife://]" in it })
        assertTrue(deCaseViolations.any { "[uri_scheme:hop://]" in it })

        val koViolations = findSemanticQualityViolations(
            localeDirName = "values-ko",
            fileName = "strings.xml",
            localizedStrings = mapOf(
                "unk_token" to "중간 ⁇",
                "hearts" to "ღ♥ღ❤️❤️❤️❤️ღ♥ღ",
                "asterisks" to "* * *",
                "word_loop" to "배터리 보호기가 활성화된 동안 일시적으로 일시적으로 일시적으로 중지됩니다.",
                "char_loop" to "의 의 의",
                "missing_script" to "Rebaking …",
                "mangled_wss" to "TLS (https:// 또는 wsss://)",
            ),
            localizedPlurals = emptyMap(),
            baseStrings = mapOf(
                "unk_token" to "Med",
                "hearts" to "Animations",
                "asterisks" to "Connection",
                "word_loop" to "Paused while Battery Saver is enabled.",
                "char_loop" to "Owner",
                "missing_script" to "Rebaking…",
                "mangled_wss" to "TLS (https:// or wss://)",
            ),
            basePlurals = emptyMap(),
            allowlist = emptyMap(),
        )
        assertTrue(koViolations.any { "[u2047_unk]" in it && "unk_token" in it })
        assertTrue(koViolations.any { "[symbol_hallucination]" in it && "hearts" in it })
        assertTrue(koViolations.any { "[asterisk_only]" in it && "asterisks" in it })
        assertTrue(koViolations.any { "[repetition_loop]" in it && "word_loop" in it })
        assertTrue(koViolations.any { "[repetition_loop]" in it && "char_loop" in it })
        assertTrue(koViolations.any { "[missing_target_script]" in it && "missing_script" in it })
        assertTrue(koViolations.any { "[uri_scheme:wss://]" in it && "mangled_wss" in it })

        val jaViolations = findSemanticQualityViolations(
            localeDirName = "values-ja",
            fileName = "strings_world.xml",
            localizedStrings = mapOf(
                "paren_echo" to "COPY(COPY) COPY(COPY)",
                "chunk_loop" to "カムカムカム",
                "sep_char_loop" to "ノ ン ン ン",
                "whole_dup" to "すべて すべて",
            ),
            localizedPlurals = emptyMap(),
            baseStrings = mapOf(
                "paren_echo" to "COPY",
                "chunk_loop" to "Cam",
                "sep_char_loop" to "N",
                "whole_dup" to "All",
            ),
            basePlurals = emptyMap(),
            allowlist = emptyMap(),
        )
        assertTrue(jaViolations.any { "[paren_echo]" in it && "paren_echo" in it })
        assertTrue(jaViolations.any { "[repetition_loop]" in it && "chunk_loop" in it })
        assertTrue(jaViolations.any { "[repetition_loop]" in it && "sep_char_loop" in it })
        assertTrue(jaViolations.any { "[repetition_loop]" in it && "whole_dup" in it })

        val zhViolations = findSemanticQualityViolations(
            localeDirName = "values-zh-rCN",
            fileName = "strings_settings.xml",
            localizedStrings = mapOf(
                "filament_loop" to "物理基底为PBR材料，相接相接相接相接",
                "cjk_2x_loop" to "神通神通",
                "embedded_en" to "加入%1\$s的会员费为L$%2\$s. Tap Virtuary Jong to go.",
            ),
            localizedPlurals = emptyMap(),
            baseStrings = mapOf(
                "filament_loop" to "Physically based PBR materials",
                "cjk_2x_loop" to "Avatars",
                "embedded_en" to "Joining %1\$s has a membership fee of L$%2\$s. Tap Confirm Join to proceed.",
            ),
            basePlurals = emptyMap(),
            allowlist = emptyMap(),
        )
        assertTrue(zhViolations.any { "[repetition_loop]" in it && "filament_loop" in it })
        assertTrue(zhViolations.any { "[repetition_loop]" in it && "cjk_2x_loop" in it })
        assertTrue(zhViolations.any { "[embedded_english]" in it && "embedded_en" in it })

        val ptAndArViolations = findSemanticQualityViolations(
            localeDirName = "values-pt-rBR",
            fileName = "strings_world.xml",
            localizedStrings = mapOf(
                "case_insensitive_2x" to "Vamos, vamos.",
            ),
            localizedPlurals = emptyMap(),
            baseStrings = mapOf(
                "case_insensitive_2x" to "Tap: Walk · Hold: TP",
            ),
            basePlurals = emptyMap(),
            allowlist = emptyMap(),
        )
        assertTrue(ptAndArViolations.any { "[repetition_loop]" in it && "case_insensitive_2x" in it })

        val arRtlArrowViolations = findSemanticQualityViolations(
            localeDirName = "values-ar",
            fileName = "strings_commerce.xml",
            localizedStrings = mapOf(
                "unflipped_arrow" to "الرسوم المقدّرة: %1\$s  →  المتبقي: %2\$s",
                "embedded_en_ar" to "المنطقة: %1\$s m2 · Not currently marked for sale",
            ),
            localizedPlurals = emptyMap(),
            baseStrings = mapOf(
                "unflipped_arrow" to "Quoted Fee: %1\$s  →  Remaining: %2\$s",
                "embedded_en_ar" to "Area: %1\$s m² · Not currently marked for sale",
            ),
            basePlurals = emptyMap(),
            allowlist = emptyMap(),
        )
        assertTrue(arRtlArrowViolations.any { "[unflipped_rtl_arrow]" in it && "unflipped_arrow" in it })
        assertTrue(arRtlArrowViolations.any { "[embedded_english]" in it && "embedded_en_ar" in it })
    }

    @Test
    fun semanticQualityValidatorsAllowValidArabicMorphologyAnd24HourTimeFormats() {
        val arViolations = findSemanticQualityViolations(
            localeDirName = "values-ar",
            fileName = "strings_settings.xml",
            localizedStrings = mapOf(
                "wearable_morphology" to "تحويم الشكل القابل للارتداء",
                "time_24h" to "14:30",
                "valid_schemes" to "اضغط على secondlife:// أو hop:// مع wss:// و https://",
                "allowlisted_token" to "L$ %1\$s",
                "flipped_arrow" to "الرسوم المقدّرة: %1\$s  ←  المتبقي: %2\$s",
                "exempt_brand" to "إعادة معالجة طبقات Bakes on Mesh والملابس الكلاسيكية",
            ),
            localizedPlurals = emptyMap(),
            baseStrings = mapOf(
                "wearable_morphology" to "Wearable shape hover",
                "time_24h" to "2:30 PM",
                "valid_schemes" to "Tap secondlife:// or hop:// with wss:// and https://",
                "allowlisted_token" to "L$ %1\$s",
                "flipped_arrow" to "Quoted Fee: %1\$s  →  Remaining: %2\$s",
                "exempt_brand" to "Rebake Bakes on Mesh layers and classic wearables",
            ),
            basePlurals = emptyMap(),
            allowlist = mapOf("global" to setOf("string:allowlisted_token")),
        )
        assertEquals(emptyList<String>(), arViolations)

        val grammarPairViolations = findSemanticQualityViolations(
            localeDirName = "values-de",
            fileName = "strings_settings.xml",
            localizedStrings = mapOf(
                "valid_sie_sie" to "Aktivieren Sie sie in Einstellungen.",
            ),
            localizedPlurals = emptyMap(),
            baseStrings = mapOf(
                "valid_sie_sie" to "Enable it in Settings.",
            ),
            basePlurals = emptyMap(),
            allowlist = emptyMap(),
        ) + findSemanticQualityViolations(
            localeDirName = "values-fr",
            fileName = "strings_settings.xml",
            localizedStrings = mapOf(
                "valid_vous_vous" to "La prochaine fois que vous vous connectez.",
            ),
            localizedPlurals = emptyMap(),
            baseStrings = mapOf(
                "valid_vous_vous" to "Next time you sign in.",
            ),
            basePlurals = emptyMap(),
            allowlist = emptyMap(),
        )
        assertEquals(emptyList<String>(), grammarPairViolations)

        val jaTimeViolations = findSemanticQualityViolations(
            localeDirName = "values-ja",
            fileName = "strings.xml",
            localizedStrings = mapOf(
                "quoted_only" to "「%1\$s」",
                "time_24h" to "09:15",
                "valid_sign_in" to "サインイン後に続行します。",
                "valid_starter" to "スターター在庫を備えています。",
            ),
            localizedPlurals = emptyMap(),
            baseStrings = mapOf(
                "quoted_only" to "“%1\$s”",
                "time_24h" to "9:15 AM",
                "valid_sign_in" to "Continue after sign-in.",
                "valid_starter" to "Includes a starter inventory.",
            ),
            basePlurals = emptyMap(),
            allowlist = emptyMap(),
        )
        assertEquals(emptyList<String>(), jaTimeViolations)
    }

    @Test
    fun canonicalKeyOrderAndDynamicCatalogDiscoveryWork() {
        val sorted = listOf(
            "a_first" to "string",
            "m_items" to "plurals",
            "z_last" to "string",
        )
        assertTrue(findOutOfOrderKeys(sorted).isEmpty())

        val unsorted = listOf(
            "z_last" to "string",
            "a_first" to "string",
        )
        assertEquals(listOf("string:a_first after string:z_last"), findOutOfOrderKeys(unsorted))

        val tmpDir = kotlin.io.path.createTempDirectory("linkpoint-l10n-discovery").toFile()
        try {
            File(tmpDir, "strings.xml").writeText("<resources/>")
            File(tmpDir, "strings_example.xml").writeText("<resources/>")
            File(tmpDir, "colors.xml").writeText("<resources/>")
            assertEquals(
                listOf("strings.xml", "strings_example.xml"),
                discoverBaseStringCatalogs(tmpDir),
            )
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun viewerUiDoesNotIntroduceHardcodedLocaleUsOutsideDiagnosticBlock() {
        val uiDir = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui")
        assertTrue("Viewer UI directory must exist: ${uiDir.path}", uiDir.isDirectory)

        val localeUsRegex = Regex("""\bLocale\.US\b""")
        val violations = mutableListOf<String>()

        for (file in uiDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }) {
            val relative = file.relativeTo(uiDir).path.replace('\\', '/')
            file.readLines().forEachIndexed { idx, line ->
                val lineNumber = idx + 1
                if (localeUsRegex.containsMatchIn(line)) {
                    violations += "$relative:$lineNumber: ${line.trim()}"
                }
            }
        }

        assertTrue(
            "Found hardcoded Locale.US in viewer/ui. " +
                "Use LocaleFormatters for user-facing text or Locale.ROOT for ASCII protocol/diagnostic formatting. " +
                "Violations: $violations",
            violations.isEmpty(),
        )
    }
}
