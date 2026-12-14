package app.linkpoint.viewer.ui

import app.linkpoint.viewer.locale.AppLanguages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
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
    }

    @Test
    fun coreSurfacesUseStringResourcesAndDebugEnablesPseudoLocales() {
        val rootSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").readText()
        assertTrue("Root Tab enum must expose @StringRes labelRes", rootSrc.contains("val labelRes: Int"))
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

        val maxAllowed = 488
        assertTrue(
            "Hardcoded English literals in wrapper composables, contentDescription, and showSnackbar " +
                "exceeded ratchet ceiling of $maxAllowed (found $totalHardcoded; breakdown=$breakdown). " +
                "Extract new strings to values/strings_*.xml instead of adding hardcoded English literals.",
            totalHardcoded <= maxAllowed,
        )
    }

    @Test
    fun domainStringResourcesAreValidPositionalAndCompletePlurals() {
        val valuesDir = resolveAppFile("src/main/res/values")
        val domainFiles = listOf(
            "strings_shell.xml",
            "strings_world.xml",
            "strings_settings.xml",
            "strings_social.xml",
            "strings_commerce.xml",
        )
        val allXmlFiles = listOf("strings.xml") + domainFiles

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
            for (i in 0 until children.length) {
                val node = children.item(i) as? Element ?: continue
                val name = node.getAttribute("name")
                assertTrue("Resource in $fileName must have a name", name.isNotBlank())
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
            if (text.trim() == baseText.trim() && "string:$name" !in allowed) {
                violations += "$localeDirName/$fileName:string:$name (\"$text\")"
            }
        }
        for ((name, items) in localizedPlurals) {
            val baseTexts = basePlurals[name] ?: continue
            for ((quantity, text) in items) {
                if (text.trim() in baseTexts &&
                    "plurals:$name" !in allowed &&
                    "plurals:$name[$quantity]" !in allowed
                ) {
                    violations += "$localeDirName/$fileName:plurals:$name[$quantity] (\"$text\")"
                }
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

        val xmlFiles = listOf(
            "strings.xml",
            "strings_shell.xml",
            "strings_world.xml",
            "strings_social.xml",
            "strings_settings.xml",
            "strings_commerce.xml",
        )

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
        val baseDir = File(resDir, "values")

        data class BaseStringEntry(
            val translatable: Boolean,
            val formatted: Boolean,
            val text: String,
            val placeholders: Map<Int, String>,
        )

        data class BasePluralEntry(
            val itemTexts: Set<String>,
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
                        val itemTexts = mutableSetOf<String>()
                        for (j in 0 until items.length) {
                            val item = items.item(j) as Element
                            val itemText = item.textContent ?: ""
                            itemTexts += itemText.trim()
                            if (item.getAttribute("quantity") == "other") {
                                otherPlaceholders = extractPlaceholders(itemText)
                            }
                        }
                        plurals[name] = BasePluralEntry(
                            itemTexts = itemTexts,
                            placeholders = otherPlaceholders,
                        )
                    }
                }
            }
            baseStringsByFile[fileName] = strings
            basePluralsByFile[fileName] = plurals
        }

        val passthroughViolations = mutableListOf<String>()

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

                val children = doc.documentElement.childNodes
                for (i in 0 until children.length) {
                    val node = children.item(i) as? Element ?: continue
                    val name = node.getAttribute("name")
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
            }
        }

        assertTrue(
            "Found ${passthroughViolations.size} untranslated English passthrough string(s)/plural(s) " +
                "not in ${allowlistFile.name}: ${passthroughViolations.take(20)}",
            passthroughViolations.isEmpty(),
        )
    }

    @Test
    fun antiEnglishPassthroughValidatorRejectsCopiedEnglishStringsAndPlurals() {
        val baseStrings = mapOf(
            "sample_greeting" to "Welcome to Second Life",
            "sample_brand" to "Second Life",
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
                "values-fr/strings.xml:plurals:sample_items[one] (\"%1\$d item\")",
                "values-fr/strings.xml:plurals:sample_cognate_plural[other] (\"%1\$d participants\")",
            ),
            violations,
        )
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
