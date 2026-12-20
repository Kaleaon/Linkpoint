package app.linkpoint.viewer.ui

import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.chat.SupportedTranslationLanguages
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.core.diagnostics.BugReportStatus
import app.linkpoint.core.diagnostics.MeshAnomalyType
import app.linkpoint.core.diagnostics.MeshAssetSourceKind
import app.linkpoint.core.env.WeatherPreset
import app.linkpoint.core.mcp.BuiltInRoutines
import app.linkpoint.core.mcp.McpAccessScope
import app.linkpoint.core.mcp.McpAuditDecision
import app.linkpoint.core.mcp.McpPermissionProfile
import app.linkpoint.core.mcp.McpToolCategory
import app.linkpoint.core.mcp.McpToolPermission
import app.linkpoint.core.model.AbuseReportCategory
import app.linkpoint.core.model.GridSearchLandType
import app.linkpoint.core.model.GridSearchPlaceCategory
import app.linkpoint.core.model.GridSearchSortOrder
import app.linkpoint.core.model.GridSearchTab
import app.linkpoint.core.model.MaturityRating
import app.linkpoint.core.model.MeanCollisionType
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.model.PrimPreset
import app.linkpoint.core.model.TerraformAction
import app.linkpoint.core.model.WearableCategory
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRailEasing
import app.linkpoint.core.scene.CameraSnapPreset
import app.linkpoint.core.scene.PhotoLookFilter
import app.linkpoint.core.scene.PoseBoneGroup
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.core.scene.StudioLightPlacement
import app.linkpoint.core.scene.ToneMapperCurve
import app.linkpoint.core.tools.AoSlot
import app.linkpoint.core.tools.LinkService
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.util.LocaleCollation
import app.linkpoint.viewer.R
import app.linkpoint.viewer.data.DoubleTapLandAction
import app.linkpoint.viewer.data.JoystickHorizontalMode
import app.linkpoint.viewer.data.MovementControlStyle
import app.linkpoint.viewer.data.ThumbstickPlacement
import app.linkpoint.viewer.input.ActionCategory
import app.linkpoint.viewer.input.GamepadPreset
import app.linkpoint.viewer.input.LeftStickMode
import app.linkpoint.viewer.input.WorldAction
import app.linkpoint.viewer.locale.AppLanguages
import app.linkpoint.viewer.theme.CornerProfile
import app.linkpoint.viewer.theme.CustomThemeCodec
import app.linkpoint.viewer.theme.DensityProfile
import app.linkpoint.viewer.theme.EditableThemeToken
import app.linkpoint.viewer.theme.MotionProfile
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.theme.ShadowPolicy
import app.linkpoint.viewer.theme.ThemeContrastPair
import app.linkpoint.viewer.theme.ThemeContrastWarning
import app.linkpoint.viewer.theme.ThemeValidationError
import app.linkpoint.viewer.ui.components.UiAudioProfile
import app.linkpoint.viewer.world.AntiAliasingMode
import app.linkpoint.viewer.world.FilamentBackendApi
import app.linkpoint.viewer.world.FilamentGraphicsApi
import app.linkpoint.viewer.world.FrameRateCap
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotFramingMode
import app.linkpoint.viewer.world.SnapshotResolution
import app.linkpoint.viewer.world.SsaoQuality
import app.linkpoint.viewer.world.VSyncMode
import app.linkpoint.viewer.world.VideoResolution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.nio.file.Files
import javax.xml.parsers.DocumentBuilderFactory
import app.linkpoint.viewer.labelRes as presenceLabelRes
import app.linkpoint.viewer.shortLabelRes as presenceShortLabelRes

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

    private fun readUtf8(file: File): String = Files.readString(file.toPath())

    private val exemptExactTokens = setOf(
        "L$", "L$%s", "FPS", "HUD", "GLES", "PBR", "UUID", "SLURL", "MCP", "AO", "RLVa",
        "EEP", "BOM", "LSL", "LOD", "VRAM", "RGB", "XYZ", "X", "Y", "Z", "W",
        "2D", "3D", "360°", "UI", "IM", "ID", "IP", "URL", "HTTP", "HTTPS",
        "UDP", "TCP", "DNS", "API", "JSON", "GLSL", "GLB", "DAE", "PNG", "JPEG",
        "J2K", "WAV", "OGG", "BVH", "ANIM", "COLLADA", "glTF", "MFA", "TOTP",
        "1x", "2x", "4x", "MS", "KB", "MB", "GB", "Hz", "dB", "m", "km", "s",
        "A", "B", "C", "D", "L1", "L2", "R1", "R2", "LB", "RB", "LT", "RT",
        "D-Pad", "L3", "R3", "Start", "Select",
    )

    private val exemptUnits = setOf(
        "m", "s", "ms", "px", "dp", "KB", "MB", "GB", "FPS", "Hz", "dB", "kbps", "x", "X", "Y", "Z", "L",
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

    internal fun isNonExemptEnglishLiteral(rawKotlinString: String): Boolean {
        val (litText, hasInterp) = extractLiteralOnlyText(rawKotlinString)
        if (litText.isEmpty() || (!hasInterp && litText in exemptExactTokens)) return false
        val withoutFormatSpecs = formatPlaceholderStripRegex.replace(litText, "")
        val words = generateSequence(Regex("[A-Za-z]+").find(withoutFormatSpecs)) { it.next() }
            .map { it.value }
            .toList()
        if (words.isEmpty()) return false
        if (hasInterp && words.all { it in exemptUnits }) return false
        return true
    }

    private val localizedCallRegex = Regex("""\b(?:stringResource|pluralStringResource)\s*\(""")
    private val namedArgRegex = Regex("""^([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$""", RegexOption.DOT_MATCHES_ALL)
    private val directStringLiteralRegex = Regex("""^"((?:[^"\\]|\\.)*)"$""", RegexOption.DOT_MATCHES_ALL)

    private fun extractStringLiterals(expr: String): List<String> {
        val literals = mutableListOf<String>()
        var i = 0
        val n = expr.length
        while (i < n) {
            if (expr[i] == '"') {
                var j = i + 1
                while (j < n) {
                    if (expr[j] == '\\') {
                        j += 2
                        continue
                    }
                    if (expr[j] == '"') break
                    if (expr[j] == '$' && j + 1 < n && expr[j + 1] == '{') {
                        var depth = 1
                        var k = j + 2
                        var inStr = false
                        while (k < n && depth > 0) {
                            val c = expr[k]
                            if (inStr) {
                                if (c == '\\') {
                                    k += 2
                                    continue
                                }
                                if (c == '"') inStr = false
                            } else {
                                when (c) {
                                    '"' -> inStr = true
                                    '{' -> depth++
                                    '}' -> depth--
                                }
                            }
                            k++
                        }
                        if (depth == 0) {
                            literals += extractStringLiterals(expr.slice((j + 2) until (k - 1)))
                        }
                        j = k
                        continue
                    }
                    j++
                }
                if (j < n) {
                    literals += expr.slice((i + 1) until j)
                }
                i = j + 1
            } else {
                i++
            }
        }
        return literals
    }

    private fun extractTextArgExpression(argList: String): String? {
        val args = splitTopLevelArgs(argList)
        if (args.isEmpty()) return null
        for (arg in args) {
            val named = namedArgRegex.matchEntire(arg)
            if (named != null && named.groupValues[1] == "text") {
                return named.groupValues[2].trim()
            }
        }
        val firstNamed = namedArgRegex.matchEntire(args[0])
        return if (firstNamed == null) args[0].trim() else null
    }

    private fun findNonExemptTextLiterals(src: String): List<String> {
        val results = mutableListOf<String>()
        for (argList in extractCallArgs(src, "Text")) {
            val textExpr = extractTextArgExpression(argList) ?: continue
            for (lit in extractStringLiterals(textExpr)) {
                if (isNonExemptEnglishLiteral(lit)) {
                    results += lit
                }
            }
        }
        return results
    }

    private fun findNonExemptConditionalTextLiterals(src: String): List<String> {
        val results = mutableListOf<String>()
        for (argList in extractCallArgs(src, "Text")) {
            val textExpr = extractTextArgExpression(argList) ?: continue
            if (directStringLiteralRegex.matches(textExpr)) continue
            for (lit in extractStringLiterals(textExpr)) {
                if (isNonExemptEnglishLiteral(lit)) {
                    results += lit
                }
            }
        }
        return results
    }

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
        var conditionalHardcodedCount = 0
        val offenders = mutableListOf<String>()
        val conditionalOffenders = mutableListOf<String>()

        for (file in ktFiles) {
            val src = file.readText()
            localizedCount += localizedCallRegex.findAll(src).count()
            for (raw in findNonExemptTextLiterals(src)) {
                hardcodedEnglishCount++
                if (offenders.size < 15) {
                    offenders += "${file.name}: \"$raw\""
                }
            }
            for (raw in findNonExemptConditionalTextLiterals(src)) {
                conditionalHardcodedCount++
                if (conditionalOffenders.size < 15) {
                    conditionalOffenders += "${file.name}: \"$raw\""
                }
            }
        }

        val total = localizedCount + hardcodedEnglishCount
        assertTrue("Expected localized string calls across viewer files", total > 0)
        val coverage = localizedCount.toDouble() / total.toDouble()
        val maxAllowed = 0

        assertTrue(
            "Hardcoded English Text literals exceeded zero-literal guardrail of $maxAllowed " +
                "(coverage=${"%.2f".format(coverage * 100.0)}%, $localizedCount / $total; " +
                "$hardcodedEnglishCount hardcoded English Text literals; " +
                "$conditionalHardcodedCount conditional/dynamic Text literals). " +
                "Sample offenders: $offenders; conditional offenders: $conditionalOffenders",
            hardcodedEnglishCount <= maxAllowed && conditionalHardcodedCount == 0,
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
            "src/main/kotlin/app/linkpoint/viewer/ui/AreaSearchPanel.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/CustomThemeStudioSection.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/GestureEditorDialog.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/GesturesScreen.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/GridSearchScreen.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/GridSplashPanel.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/LindenPaymentModal.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/ObjectBuySheet.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/components/SkinNativeControls.kt",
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

    private data class WrapperSpec(
        val callName: String,
        val paramNames: Set<String>,
        val positionalIndices: Set<Int>,
    )

    private val monitoredWrapperSpecs = listOf(
        WrapperSpec("ThemedSwitchRow", setOf("title", "summary"), setOf(0)),
        WrapperSpec("ThemedRadioRow", setOf("title", "summary"), setOf(0)),
        WrapperSpec("ThemedSectionTitle", setOf("title"), setOf(0)),
        WrapperSpec("ThemedHudChip", setOf("label"), setOf(0)),
        WrapperSpec("showSnackbar", setOf("message", "actionLabel"), setOf(0)),
        WrapperSpec("ThemedLabeledSlider", setOf("label", "summary"), setOf(0)),
        WrapperSpec("ThemedToolPanel", setOf("title", "subtitle", "closeContentDescription"), setOf(0)),
        WrapperSpec("ThemedEntityIconButton", setOf("actionLabel", "fallbackEntity"), setOf(1)),
        WrapperSpec("ThemedEntityActionButton", setOf("actionLabel", "fallbackEntity"), setOf(0)),
        WrapperSpec("ThemedStatusBadge", setOf("label", "stateDescriptionText"), setOf(0)),
        WrapperSpec("ThemedDialog", setOf("title", "subtitle", "closeContentDescription", "paneTitleText"), setOf(0)),
        WrapperSpec("ThemedCommerceConfirmationDialog", setOf("title", "subtitle", "closeContentDescription", "paneTitleText"), setOf(0)),
        WrapperSpec("ThemedBottomSheet", setOf("title", "subtitle", "closeContentDescription", "paneTitleText"), setOf(1)),
        WrapperSpec("LinkpointAsyncStateContainer", setOf("loadingLabel", "emptyMessage", "timeoutMessage", "errorMessage", "retryLabel"), setOf(0)),
        WrapperSpec("LinkpointLoadingState", setOf("label", "contentDescription"), emptySet()),
        WrapperSpec("LinkpointStateBlock", setOf("message", "title", "actionLabel", "secondaryActionLabel"), setOf(0)),
        WrapperSpec("ConfirmDestructiveDialog", setOf("title", "message", "confirmLabel", "dismissLabel"), setOf(0, 1, 2)),
        WrapperSpec("ThemedInlineStatusBanner", setOf("message"), setOf(0)),
        WrapperSpec("TranscriptList", setOf("emptyMessage"), setOf(1)),
        WrapperSpec("CustomAccessibilityAction", setOf("label"), setOf(0)),
        WrapperSpec("onClick", setOf("label"), setOf(0)),
        WrapperSpec("DirectionalPadButton", setOf("label"), setOf(0)),
        WrapperSpec("FlagToggle", setOf("label"), setOf(0)),
        WrapperSpec("PipBoyTelemetryCell", setOf("label", "value"), setOf(0, 1)),
        WrapperSpec("EepSliderRow", setOf("label"), setOf(0)),
        WrapperSpec("SubViewEntry", setOf("label"), setOf(1)),
        WrapperSpec("ShapeSlider", setOf("label"), setOf(0)),
        WrapperSpec("AnalogStickCard", setOf("title", "subtitle"), setOf(0, 1)),
        WrapperSpec("PipelineStepPill", setOf("label"), setOf(0)),
        WrapperSpec("runConnectedSessionAction", setOf("disconnectedMessage"), emptySet()),
    )

    private val semanticsPropertyAssignRegex = Regex(
        """(?<![A-Za-z0-9_])(contentDescription|paneTitle|stateDescription|onClickLabel)\s*=\s*(?!=)""",
    )
    private val valVarDeclPrefixRegex = Regex("""\b(?:val|var)\s+$""")

    private fun extractAssignedExpression(src: String, startIndex: Int): String {
        val n = src.length
        var i = startIndex
        while (i < n && (src[i] == ' ' || src[i] == '\t')) i++
        if (i < n && src[i] == '\n') {
            i++
            while (i < n && (src[i] == ' ' || src[i] == '\t')) i++
        }
        val start = i
        var depthParen = 0
        var depthBracket = 0
        var depthBrace = 0
        var inStr = false
        while (i < n) {
            val c = src[i]
            if (inStr) {
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (c == '"') inStr = false
                i++
                continue
            }
            when (c) {
                '"' -> inStr = true

                '(' -> depthParen++

                ')' -> {
                    if (depthParen == 0) break
                    depthParen--
                }

                '[' -> depthBracket++

                ']' -> {
                    if (depthBracket == 0) break
                    depthBracket--
                }

                '{' -> depthBrace++

                '}' -> {
                    if (depthBrace == 0) break
                    depthBrace--
                }

                ',' -> if (depthParen == 0 && depthBracket == 0 && depthBrace == 0) break

                '\n' -> if (depthParen == 0 && depthBracket == 0 && depthBrace == 0) {
                    var nextNonWs = i + 1
                    while (nextNonWs < n && (src[nextNonWs] == ' ' || src[nextNonWs] == '\t')) nextNonWs++
                    val tail = if (nextNonWs < n) src.slice(nextNonWs until n) else ""
                    val prev = src.slice(start until i).trimEnd()
                    val continuesAfter = tail.startsWith("else") ||
                        tail.startsWith("?:") ||
                        tail.startsWith(".") ||
                        tail.startsWith("+") ||
                        tail.startsWith("&&") ||
                        tail.startsWith("||")
                    val continuesBefore = prev.endsWith("else") ||
                        prev.endsWith("->") ||
                        prev.endsWith("?") ||
                        prev.endsWith("+") ||
                        prev.endsWith("?:") ||
                        prev.endsWith("=") ||
                        prev.endsWith("&&") ||
                        prev.endsWith("||")
                    if (!continuesAfter && !continuesBefore) break
                }
            }
            i++
        }
        return if (i > start) src.slice(start until i).trim() else ""
    }

    internal fun findWrapperAndAccessibilityHardcodedLiterals(src: String): Map<String, List<String>> {
        val hits = linkedMapOf<String, MutableList<String>>()
        for (spec in monitoredWrapperSpecs) {
            for (argList in extractCallArgs(src, spec.callName)) {
                for ((index, arg) in splitTopLevelArgs(argList).withIndex()) {
                    val named = namedArgRegex.matchEntire(arg)
                    val expr = when {
                        named != null && named.groupValues[1] in spec.paramNames -> named.groupValues[2].trim()
                        named == null && index in spec.positionalIndices && !arg.startsWith("{") -> arg.trim()
                        else -> null
                    }
                    if (expr != null) {
                        val badLiterals = extractStringLiterals(expr).filter(::isNonExemptEnglishLiteral)
                        if (badLiterals.isNotEmpty()) {
                            hits.getOrPut(spec.callName) { mutableListOf() } += badLiterals.first()
                        }
                    }
                }
            }
        }
        for (match in generateSequence(semanticsPropertyAssignRegex.find(src)) { it.next() }) {
            val prefixStart = (match.range.first - 20).coerceAtLeast(0)
            val prefix = src.slice(prefixStart until match.range.first)
            if (valVarDeclPrefixRegex.find(prefix) != null) continue
            val prop = match.groupValues[1]
            val expr = extractAssignedExpression(src, match.range.last + 1)
            val badLiterals = extractStringLiterals(expr).filter(::isNonExemptEnglishLiteral)
            if (badLiterals.isNotEmpty()) {
                hits.getOrPut(prop) { mutableListOf() } += badLiterals.first()
            }
        }
        return hits
    }

    @Test
    fun wrapperAccessibilityAndSnackbarHardcodedLiteralsStayWithinRatchet() {
        val viewerDir = resolveAppFile("src/main/kotlin/app/linkpoint/viewer")
        assertTrue("Viewer directory must exist: ${viewerDir.path}", viewerDir.isDirectory)

        val ktFiles = viewerDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .toList()

        var totalHardcoded = 0
        val breakdown = linkedMapOf<String, Int>().apply {
            for (spec in monitoredWrapperSpecs) {
                put(spec.callName, 0)
            }
            put("contentDescription", 0)
            put("paneTitle", 0)
            put("stateDescription", 0)
            put("onClickLabel", 0)
        }
        val sampleOffenders = mutableListOf<String>()

        for (file in ktFiles) {
            val src = file.readText()
            val fileHits = findWrapperAndAccessibilityHardcodedLiterals(src)
            val isUiFile = file.path.replace('\\', '/').contains("/viewer/ui/")
            for ((category, literals) in fileHits) {
                if (category == "SubViewEntry" && !isUiFile) continue
                for (literal in literals) {
                    totalHardcoded++
                    breakdown[category] = breakdown.getValue(category) + 1
                    if (sampleOffenders.size < 20) {
                        sampleOffenders += "${file.name}/$category: $literal"
                    }
                }
            }
        }

        val maxAllowed = 0
        assertTrue(
            "Hardcoded English literals in wrapper composables, accessibility semantics, and showSnackbar " +
                "exceeded ratchet ceiling of $maxAllowed (found $totalHardcoded; breakdown=$breakdown; " +
                "samples=$sampleOffenders). " +
                "Extract new strings to values/strings_*.xml instead of adding hardcoded English literals.",
            totalHardcoded <= maxAllowed,
        )
    }

    @Test
    fun expandedGuardrailCatchesAllNewAccessibilityAndWrapperConstructs() {
        assertTrue(
            "Interpolated phrase starting with exempt token must be flagged as non-exempt English",
            isNonExemptEnglishLiteral("Select \$objName"),
        )
        assertFalse(
            "Standalone exempt token 'Select' must remain exempt",
            isNonExemptEnglishLiteral("Select"),
        )

        val syntheticCases = mapOf(
            "contentDescription" to """Icon(Icons.Filled.PlayArrow, contentDescription = if (playing) "Pause" else "Play")""",
            "paneTitle" to """Modifier.semantics { paneTitle = if (failed) "Teleport failed" else "Teleport progress" }""",
            "stateDescription" to """Modifier.semantics { stateDescription = if (expanded) "Expanded" else "Minimized" }""",
            "onClickLabel" to """Modifier.clickable(onClickLabel = "Switch to shout range") {}""",
            "CustomAccessibilityAction" to """CustomAccessibilityAction("Select ${'$'}objName") { true }""",
            "onClick" to """Modifier.semantics { onClick(label = "Map Left Trigger") { true } }""",
            "LinkpointLoadingState" to """LinkpointLoadingState(label = "Loading pick details…")""",
            "LinkpointStateBlock" to """LinkpointStateBlock(message = "Waiting for region data.")""",
            "ConfirmDestructiveDialog" to """ConfirmDestructiveDialog(title = "Delete item", message = "Are you sure?", confirmLabel = "Delete", onConfirm = {}, onDismiss = {})""",
            "ThemedInlineStatusBanner" to """ThemedInlineStatusBanner(message = "Connection lost.")""",
            "TranscriptList" to """TranscriptList(messages = emptyList(), emptyMessage = "Nothing yet.", clipboardLabel = "Chat", rowTestTagPrefix = "row_")""",
            "DirectionalPadButton" to """DirectionalPadButton("Forward", onPress = {}, onRelease = {})""",
            "FlagToggle" to """FlagToggle("Physical", checked = false, enabled = true, onToggle = {})""",
            "PipBoyTelemetryCell" to """PipBoyTelemetryCell("POWER", "ON")""",
            "EepSliderRow" to """EepSliderRow("Day Length", value = 4f, range = 1f..24f, onChange = {})""",
            "SubViewEntry" to """SubViewEntry("land", "Land & L${'$'}")""",
            "ShapeSlider" to """ShapeSlider("Height", value = 50, onChange = {})""",
            "runConnectedSessionAction" to """runConnectedSessionAction(host, disconnectedMessage = "Not connected to grid.") {}""",
        )

        for ((expectedCategory, snippet) in syntheticCases) {
            val hits = findWrapperAndAccessibilityHardcodedLiterals(snippet)
            assertTrue(
                "Expected synthetic hardcoded literal for '$expectedCategory' to be flagged, got $hits",
                hits[expectedCategory].orEmpty().isNotEmpty(),
            )
        }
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
    private val xmlCommentRegex = Regex("""<!--[\s\S]*?-->""")
    private val xmlStringElementRegex = Regex("""<string\b([^>]*)>([\s\S]*?)</string>""")
    private val xmlPluralsElementRegex = Regex("""<plurals\b([^>]*)>([\s\S]*?)</plurals>""")
    private val xmlItemElementRegex = Regex("""<item\b([^>]*)>([\s\S]*?)</item>""")
    private val xmlQuantityAttrRegex = Regex("""\bquantity\s*=\s*"([^"]+)"""")
    private val unescapedDoubleQuoteRegex = Regex("(?<!\\\\)(?:\\\\\\\\)*\"")
    private val combiningDiacriticsRegex = Regex("""\p{Mn}+""")
    private val latinScriptLocales = setOf("values-es", "values-fr", "values-pt-rBR", "values-de", "values-it")
    private val englishStatusPrefixRegex = Regex("""^(?:Off|Active|Enabled|Disabled)\s*[—–\-]""")

    // Technical unit plurals where Arabic intentionally keeps identical forms across all CLDR quantities.
    private val arabicIdenticalPluralAllowlist = setOf(
        "chat_ai_digest_slurls_badge",
    )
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
        """\b(?:Bakes on Mesh|Second Life\s*/\s*OpenSim|Second Life ModifyLand|Second Life Twin-Stick|AES-GCM Keystore|Lovense Standard API|Lovense Remote\s*/\s*Connect|Lovense Remote|Lovense Connect|Push-to-Talk|Wi-Fi\s*/\s*LAN|OpenGL ES|Filament PBR|Picture-in-Picture|SendUserReportWithScreenshot|Multi-LOD LLMesh|kHz Mono Ogg Vorbis|Mono Ogg Vorbis|Kaleaon/Linkpoint-Android)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val embeddedEnglishRunRegex = Regex("""\b[A-Za-z]{2,}(?:[\s\-/]+[A-Za-z]{2,}){2,}\b""")
    private val baseAsciiLetterRegex = Regex("""[A-Za-z]""")
    private val baseAsciiWordRegex = Regex("""[A-Za-z]{2,}""")
    private val anyUnicodeLetterRegex = Regex("""\p{L}""")
    private val time12HourRegex = Regex("""\b\d{1,2}:\d{2}\s*(?:AM|PM)\b""", RegexOption.IGNORE_CASE)
    private val time24HourRegex = Regex("""\b\d{1,2}:\d{2}\b""")
    private val xmlNameAttrRegex = Regex("""\bname\s*=\s*"([^"]+)"""")

    private fun hasUnescapedDoubleQuote(body: String): Boolean {
        val target = if (body.length >= 2 &&
            body.startsWith("\"") &&
            body.endsWith("\"") &&
            (body[1].isWhitespace() || body[body.length - 2].isWhitespace())
        ) {
            body.drop(1).dropLast(1)
        } else {
            body
        }
        return unescapedDoubleQuoteRegex.find(target) != null
    }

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
        val withoutComments = xmlCommentRegex.replace(rawXml, "")
        for (match in generateSequence(xmlStringElementRegex.find(withoutComments)) { it.next() }) {
            val attrs = match.groupValues[1]
            val body = match.groupValues[2]
            if (hasUnescapedDoubleQuote(body)) {
                val key = xmlNameAttrRegex.find(attrs)?.groupValues?.get(1) ?: "unknown"
                violations += "$localeDirName/$fileName:string:$key [unescaped_double_quote] (\"${body.trim()}\")"
            }
        }
        for (pluralMatch in generateSequence(xmlPluralsElementRegex.find(withoutComments)) { it.next() }) {
            val pluralAttrs = pluralMatch.groupValues[1]
            val pluralName = xmlNameAttrRegex.find(pluralAttrs)?.groupValues?.get(1) ?: "unknown"
            val pluralBody = pluralMatch.groupValues[2]
            for (itemMatch in generateSequence(xmlItemElementRegex.find(pluralBody)) { it.next() }) {
                val itemAttrs = itemMatch.groupValues[1]
                val itemBody = itemMatch.groupValues[2]
                if (hasUnescapedDoubleQuote(itemBody)) {
                    val quantity = xmlQuantityAttrRegex.find(itemAttrs)?.groupValues?.get(1) ?: "unknown"
                    violations += "$localeDirName/$fileName:plurals:$pluralName[$quantity] [unescaped_double_quote] (\"${itemBody.trim()}\")"
                }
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
        val cleaned = combiningDiacriticsRegex.replace(stripRepetitionExemptions(text), "")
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

        // 8. Arabic RTL directional arrow must flip LTR → / ASCII -> to RTL ←
        if (localeDirName == "values-ar" &&
            (("→" in baseText && "→" in localizedText) || "->" in localizedText)
        ) {
            violations += "$localeDirName/$fileName:$resourceLabel [unflipped_rtl_arrow] (\"$localizedText\")"
        }

        // 9. Untranslated English status prefixes (Off —, Active —, Enabled —, Disabled —) in Latin-script locales
        if (localeDirName in latinScriptLocales &&
            !isAllowlisted &&
            englishStatusPrefixRegex.find(localizedText.trim()) != null
        ) {
            violations += "$localeDirName/$fileName:$resourceLabel [english_status_prefix] (\"$localizedText\")"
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
            if (localeDirName == "values-ar" &&
                name !in arabicIdenticalPluralAllowlist &&
                "plurals:$name" !in allowed &&
                items.size >= 2 &&
                items.values.map { it.trim() }.toSet().size == 1
            ) {
                violations += "$localeDirName/$fileName:plurals:$name [collapsed_arabic_plural] (\"${items.values.first()}\")"
            }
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
        val passthroughViolations = mutableListOf<String>()
        val semanticViolations = mutableListOf<String>()

        for (fileName in xmlFiles) {
            val baseFile = File(baseDir, fileName)
            assertTrue("Expected base XML file: ${baseFile.path}", baseFile.isFile)
            semanticViolations += findRawXmlEntityViolations(
                localeDirName = "values",
                fileName = fileName,
                rawXml = readUtf8(baseFile),
            )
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

                val rawXml = readUtf8(localeFile)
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
    fun rawXmlAndSemanticQualityValidatorsCatchNewDefectClassesAndAllowValidExemptions() {
        // 1. Unescaped double quotes in base and localized <string> and <plurals><item>
        val rawQuoteXml = """
            <resources>
                <string name="bad_inner_quote">Return "%1${'$'}s" to owner?</string>
                <string name="bad_leading_quote">"%1${'$'}s" is locked.</string>
                <string name="good_escaped_quote">Return \"%1${'$'}s\" to owner?</string>
                <string name="good_whitespace_wrapper">" · Battery Saver (30 FPS)"</string>
                <string name="good_trailing_space_wrapper">"[OK] "</string>
                <plurals name="bad_plural_quote">
                    <item quantity="one">Uploaded "%1${'$'}s" (%2${'$'}d item)</item>
                    <item quantity="other">Uploaded \"%1${'$'}s\" (%2${'$'}d items)</item>
                </plurals>
                <plurals name="good_plural_whitespace_wrapper">
                    <item quantity="one">" · %1${'$'}d mip"</item>
                    <item quantity="other">" · %1${'$'}d mips"</item>
                </plurals>
            </resources>
        """.trimIndent()
        val quoteViolations = findRawXmlEntityViolations("values", "strings_commerce.xml", rawQuoteXml)
        assertEquals(3, quoteViolations.size)
        assertTrue(quoteViolations.all { "[unescaped_double_quote]" in it })
        assertTrue(quoteViolations.any { "string:bad_inner_quote" in it })
        assertTrue(quoteViolations.any { "string:bad_leading_quote" in it })
        assertTrue(quoteViolations.any { "plurals:bad_plural_quote[one]" in it })

        // 2. Untranslated English status prefixes in Latin-script locales vs valid localized / allowlisted strings
        val esPrefixViolations = findSemanticQualityViolations(
            localeDirName = "values-es",
            fileName = "strings_settings.xml",
            localizedStrings = mapOf(
                "bad_off" to "Off — una conexión perdida permanece desconectada",
                "bad_active" to "Active — mantiene un bloqueo Wi-Fi",
                "bad_enabled" to "Enabled - animaciones desactivadas",
                "good_off" to "Desactivado — una conexión perdida permanece desconectada",
                "allowlisted_prefix" to "Off — allowlisted token",
            ),
            localizedPlurals = emptyMap(),
            baseStrings = mapOf(
                "bad_off" to "Off — a dropped connection stays logged out",
                "bad_active" to "Active — holds a Wi-Fi lock",
                "bad_enabled" to "Enabled — animations disabled",
                "good_off" to "Off — a dropped connection stays logged out",
                "allowlisted_prefix" to "Off — allowlisted token",
            ),
            basePlurals = emptyMap(),
            allowlist = mapOf("values-es" to setOf("string:allowlisted_prefix")),
        )
        assertEquals(3, esPrefixViolations.size)
        assertTrue(esPrefixViolations.all { "[english_status_prefix]" in it })
        assertTrue(esPrefixViolations.any { "bad_off" in it })
        assertTrue(esPrefixViolations.any { "bad_active" in it })
        assertTrue(esPrefixViolations.any { "bad_enabled" in it })

        // 3. Collapsed Arabic plurals vs distinct Arabic CLDR forms and explicit technical-unit allowlist
        val arPluralViolations = findSemanticQualityViolations(
            localeDirName = "values-ar",
            fileName = "strings_social.xml",
            localizedStrings = emptyMap(),
            localizedPlurals = mapOf(
                "bad_collapsed" to mapOf(
                    "zero" to "%1\$d قيود نشطة",
                    "one" to "%1\$d قيود نشطة",
                    "two" to "%1\$d قيود نشطة",
                    "few" to "%1\$d قيود نشطة",
                    "many" to "%1\$d قيود نشطة",
                    "other" to "%1\$d قيود نشطة",
                ),
                "good_distinct" to mapOf(
                    "zero" to "لا توجد قيود نشطة (%1\$d)",
                    "one" to "قيد واحد نشط (%1\$d)",
                    "two" to "قيدان نشطان (%1\$d)",
                    "few" to "%1\$d قيود نشطة",
                    "many" to "%1\$d قيدًا نشطًا",
                    "other" to "%1\$d قيد نشط",
                ),
                "chat_ai_digest_slurls_badge" to mapOf(
                    "zero" to "%1\$d SLURL",
                    "one" to "%1\$d SLURL",
                    "two" to "%1\$d SLURL",
                    "few" to "%1\$d SLURL",
                    "many" to "%1\$d SLURL",
                    "other" to "%1\$d SLURL",
                ),
            ),
            baseStrings = emptyMap(),
            basePlurals = mapOf(
                "bad_collapsed" to "%1\$d active restrictions",
                "good_distinct" to "%1\$d active restrictions",
                "chat_ai_digest_slurls_badge" to "%1\$d SLURLs",
            ),
            allowlist = mapOf("global" to setOf("plurals:chat_ai_digest_slurls_badge")),
        )
        assertEquals(1, arPluralViolations.size)
        assertTrue("[collapsed_arabic_plural]" in arPluralViolations.first() && "bad_collapsed" in arPluralViolations.first())

        // 4. Diacritic-aware repetition-loop detection (catches vocalized Arabic loops, allows valid vocalization and Japanese dakuten)
        val arDiacriticViolations = findSemanticQualityViolations(
            localeDirName = "values-ar",
            fileName = "strings_social.xml",
            localizedStrings = mapOf(
                "vocalized_loop" to "مُديرة مُديرة أطفأت الميكروفون",
                "mixed_vocalization_loop" to "مُديرة مديرة أطفأت الميكروفون",
                "valid_vocalized_arabic" to "تَحديثُ الإعداداتِ بنجاحٍ",
            ),
            localizedPlurals = emptyMap(),
            baseStrings = mapOf(
                "vocalized_loop" to "A moderator muted your microphone",
                "mixed_vocalization_loop" to "A moderator muted your microphone",
                "valid_vocalized_arabic" to "Settings updated successfully",
            ),
            basePlurals = emptyMap(),
            allowlist = emptyMap(),
        )
        assertEquals(2, arDiacriticViolations.size)
        assertTrue(arDiacriticViolations.all { "[repetition_loop]" in it })
        assertTrue(arDiacriticViolations.any { "vocalized_loop" in it })
        assertTrue(arDiacriticViolations.any { "mixed_vocalization_loop" in it })

        val jaDakutenViolations = findSemanticQualityViolations(
            localeDirName = "values-ja",
            fileName = "strings_social.xml",
            localizedStrings = mapOf(
                "valid_dakuten" to "レーダータップ: テレポート",
            ),
            localizedPlurals = emptyMap(),
            baseStrings = mapOf(
                "valid_dakuten" to "Tap radar: Teleport",
            ),
            basePlurals = emptyMap(),
            allowlist = emptyMap(),
        )
        assertEquals(emptyList<String>(), jaDakutenViolations)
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

    private fun readKotlinSourceWithoutComments(file: File): String = stripKotlinCommentsPreservingLines(readUtf8(file))

    @Test
    fun viewerUiAndDataListSortersUseLocaleCollationWithoutRawCaseFolding() {
        val scanRoots = listOf(
            "viewer/ui" to resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui"),
            "viewer/data" to resolveAppFile("src/main/kotlin/app/linkpoint/viewer/data"),
        )
        val forbiddenPatterns = listOf(
            "String.CASE_INSENSITIVE_ORDER" to Regex("""\bString\.CASE_INSENSITIVE_ORDER\b"""),
            "compareCaseInsensitive" to Regex("""\bcompareCaseInsensitive\b"""),
            "lowercase_in_sorter" to Regex(
                """\b(?:sortedBy|sortedByDescending|thenBy|thenByDescending|compareBy|compareByDescending)\b[^{;\n]*\{[^{}]{0,240}\.lowercase\s*\(""",
            ),
            "lowercase_before_compareTo" to Regex("""\.lowercase\s*\([^)]*\)\s*\.compareTo\s*\("""),
            "lowercase_inside_compareTo" to Regex("""\.compareTo\s*\([^)]*\.lowercase\s*\("""),
        )
        val violations = mutableListOf<String>()

        for ((label, rootDir) in scanRoots) {
            assertTrue("Directory must exist: ${rootDir.path}", rootDir.isDirectory)
            val kotlinFiles = rootDir.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .sortedBy { it.path }
                .toList()
            for (file in kotlinFiles) {
                val relative = "$label/${file.relativeTo(rootDir).path.replace('\\', '/')}"
                val codeOnly = readKotlinSourceWithoutComments(file)
                for ((ruleName, regex) in forbiddenPatterns) {
                    var match = regex.find(codeOnly)
                    while (match != null) {
                        val offset = match.range.first
                        var lineNumber = 1
                        for (i in 0 until offset) {
                            if (codeOnly[i] == '\n') lineNumber++
                        }
                        val snippet = match.value.trim().replace('\n', ' ')
                        violations += "$relative:$lineNumber [$ruleName]: $snippet"
                        match = match.next()
                    }
                }
            }
        }

        assertTrue(
            "Found raw UTF-16 / lowercase list sorters in viewer/ui or viewer/data. " +
                "Use LocaleFormatters / LocaleCollation (Collator.SECONDARY) instead. " +
                "Violations:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun allLocalizedCoreAndAppEnumsBuiltInRoutinesAndAppFunctionsHaveValidStringResources() {
        val checkedIds = mutableListOf<Pair<String, Int>>()
        fun record(label: String, resId: Int) {
            assertTrue("Expected non-zero @StringRes for $label", resId != 0)
            checkedIds += label to resId
        }

        // Pure-JVM :core enum mappers in LocalizedCoreEnums.kt + PresenceLocalization.kt
        AbuseReportCategory.entries.forEach { record("AbuseReportCategory.${it.name}", it.labelRes()) }
        AoSlot.entries.forEach {
            record("AoSlot.${it.name}.label", it.labelRes())
            record("AoSlot.${it.name}.short", it.shortLabelRes())
        }
        AssetBlacklistType.entries.forEach { record("AssetBlacklistType.${it.name}", it.labelRes()) }
        BugReportSeverity.entries.forEach { record("BugReportSeverity.${it.name}", it.labelRes()) }
        BugReportStatus.entries.forEach { record("BugReportStatus.${it.name}", it.labelRes()) }
        CacheBucket.entries.forEach {
            record("CacheBucket.${it.name}.label", it.labelRes())
            record("CacheBucket.${it.name}.desc", it.descriptionRes())
        }
        CameraMode.entries.forEach { record("CameraMode.${it.name}", it.labelRes()) }
        CameraRailEasing.entries.forEach { record("CameraRailEasing.${it.name}", it.labelRes()) }
        assertEquals(
            "CameraRailEasing.labelRes() entries must be distinct",
            CameraRailEasing.entries.size,
            CameraRailEasing.entries.map { it.labelRes() }.toSet().size,
        )
        CameraSnapPreset.entries.forEach { record("CameraSnapPreset.${it.name}", it.labelRes()) }
        GridSearchLandType.entries.forEach { record("GridSearchLandType.${it.name}", it.labelRes()) }
        GridSearchPlaceCategory.entries.forEach { record("GridSearchPlaceCategory.${it.name}", it.labelRes()) }
        GridSearchSortOrder.entries.forEach { record("GridSearchSortOrder.${it.name}", it.labelRes()) }
        GridSearchTab.entries.forEach { record("GridSearchTab.${it.name}", it.labelRes()) }
        MaturityRating.entries.forEach { record("MaturityRating.${it.name}", it.labelRes()) }
        McpAccessScope.entries.forEach {
            record("McpAccessScope.${it.name}.label", it.labelRes())
            record("McpAccessScope.${it.name}.summary", it.summaryRes())
        }
        McpAuditDecision.entries.forEach { record("McpAuditDecision.${it.name}", it.labelRes()) }
        McpPermissionProfile.entries.forEach {
            record("McpPermissionProfile.${it.name}.label", it.labelRes())
            record("McpPermissionProfile.${it.name}.desc", it.descriptionRes())
        }
        McpToolCategory.entries.forEach { record("McpToolCategory.${it.name}", it.labelRes()) }
        McpToolPermission.entries.forEach { record("McpToolPermission.${it.name}", it.labelRes()) }
        MeanCollisionType.entries.forEach { record("MeanCollisionType.${it.name}", it.descriptionRes()) }
        MeshAnomalyType.entries.forEach { record("MeshAnomalyType.${it.name}", it.labelRes()) }
        MeshAssetSourceKind.entries.forEach { record("MeshAssetSourceKind.${it.name}", it.labelRes()) }
        MuteType.entries.forEach { record("MuteType.${it.name}", it.labelRes()) }
        PhotoLookFilter.entries.forEach { record("PhotoLookFilter.${it.name}", it.labelRes()) }
        PoseBoneGroup.entries.forEach { group ->
            record("PoseBoneGroup.${group.name}", group.labelRes())
            group.joints.forEach { joint ->
                record("PoseJointSpec.${joint.boneName}", joint.labelRes())
            }
        }
        LinkService.entries.forEach { record("LinkService.${it.name}", it.labelRes()) }
        assertEquals(
            "LinkService.labelRes() entries must be distinct",
            LinkService.entries.size,
            LinkService.entries.map { it.labelRes() }.toSet().size,
        )
        PresenceStatus.entries.forEach {
            record("PresenceStatus.${it.name}.label", it.presenceLabelRes())
            record("PresenceStatus.${it.name}.short", it.presenceShortLabelRes())
        }
        PrimPreset.entries.forEach { record("PrimPreset.${it.name}", it.labelRes()) }
        StudioBackdropMode.entries.forEach { record("StudioBackdropMode.${it.name}", it.labelRes()) }
        StudioLightPlacement.entries.forEach { record("StudioLightPlacement.${it.name}", it.labelRes()) }
        TerraformAction.entries.forEach { record("TerraformAction.${it.name}", it.labelRes()) }
        ToneMapperCurve.entries.forEach { record("ToneMapperCurve.${it.name}", it.labelRes()) }
        WearableCategory.entries.forEach { record("WearableCategory.${it.name}", it.labelRes()) }
        WearableType.entries.forEach { record("WearableType.${it.name}", it.labelRes()) }
        WeatherPreset.entries.forEach { record("WeatherPreset.${it.name}", it.labelRes()) }

        // :app enums with @StringRes properties
        MovementControlStyle.entries.forEach {
            record("MovementControlStyle.${it.name}.label", it.labelRes)
            record("MovementControlStyle.${it.name}.short", it.shortLabelRes)
        }
        JoystickHorizontalMode.entries.forEach { record("JoystickHorizontalMode.${it.name}", it.labelRes) }
        ThumbstickPlacement.entries.forEach {
            record("ThumbstickPlacement.${it.name}.label", it.labelRes)
            record("ThumbstickPlacement.${it.name}.short", it.shortLabelRes)
        }
        DoubleTapLandAction.entries.forEach {
            record("DoubleTapLandAction.${it.name}.label", it.labelRes)
            record("DoubleTapLandAction.${it.name}.short", it.shortLabelRes)
        }
        ActionCategory.entries.forEach { record("ActionCategory.${it.name}", it.labelRes) }
        WorldAction.entries.forEach { record("WorldAction.${it.name}", it.labelRes) }
        LeftStickMode.entries.forEach {
            record("LeftStickMode.${it.name}.label", it.labelRes)
            record("LeftStickMode.${it.name}.summary", it.summaryRes)
        }
        GamepadPreset.entries.forEach {
            record("GamepadPreset.${it.name}.label", it.labelRes)
            record("GamepadPreset.${it.name}.summary", it.summaryRes)
        }
        CornerProfile.entries.forEach { record("CornerProfile.${it.name}", it.labelRes) }
        DensityProfile.entries.forEach { record("DensityProfile.${it.name}", it.labelRes) }
        MotionProfile.entries.forEach { record("MotionProfile.${it.name}", it.labelRes) }
        ShadowPolicy.entries.forEach { record("ShadowPolicy.${it.name}", it.labelRes) }
        PaletteFamily.entries.forEach { record("PaletteFamily.${it.name}", it.labelRes) }
        AreaSearchBulkAction.entries.forEach { record("AreaSearchBulkAction.${it.name}", it.labelRes) }
        LayerManagerCategory.entries.forEach { record("LayerManagerCategory.${it.name}", it.labelRes) }
        BuildStudioTab.entries.forEach { record("BuildStudioTab.${it.name}", it.labelRes) }
        LegacyMappingOption.entries.forEach { record("LegacyMappingOption.${it.name}", it.labelRes) }
        LegacyShininessOption.entries.forEach { record("LegacyShininessOption.${it.name}", it.labelRes) }
        LegacyBumpinessOption.entries.forEach { record("LegacyBumpinessOption.${it.name}", it.labelRes) }
        GridSplashTab.entries.forEach { record("GridSplashTab.${it.name}", it.labelRes) }
        InventoryViewMode.entries.forEach { record("InventoryViewMode.${it.name}", it.labelRes) }
        RecentTimeWindow.entries.forEach { record("RecentTimeWindow.${it.name}", it.labelRes) }
        InventoryAssetFilter.entries.forEach { record("InventoryAssetFilter.${it.name}", it.labelRes) }
        NotificationFilterTab.entries.forEach { record("NotificationFilterTab.${it.name}", it.labelRes) }
        PhototoolsTab.entries.forEach { record("PhototoolsTab.${it.name}", it.labelRes) }
        ClassifiedCategory.entries.forEach { record("ClassifiedCategory.${it.name}", it.labelRes) }
        LocalChatRange.entries.forEach {
            record("LocalChatRange.${it.name}.short", it.shortLabelRes)
            record("LocalChatRange.${it.name}.placeholder", it.placeholderRes)
        }
        TouchCockpitTab.entries.forEach { record("TouchCockpitTab.${it.name}", it.labelRes) }
        UiAudioProfile.entries.forEach { record("UiAudioProfile.${it.name}", it.labelRes) }
        VSyncMode.entries.forEach {
            record("VSyncMode.${it.name}.label", it.labelRes)
            record("VSyncMode.${it.name}.short", it.shortLabelRes)
            record("VSyncMode.${it.name}.summary", it.summaryRes)
        }
        FrameRateCap.entries.forEach { record("FrameRateCap.${it.name}", it.labelRes()) }
        GraphicsPreset.entries.forEach {
            record("GraphicsPreset.${it.name}.label", it.labelRes)
            record("GraphicsPreset.${it.name}.short", it.shortLabelRes)
            record("GraphicsPreset.${it.name}.summary", it.summaryRes)
        }
        SnapshotFormat.entries.forEach { record("SnapshotFormat.${it.name}", it.labelRes) }
        SnapshotResolution.entries.forEach { record("SnapshotResolution.${it.name}", it.labelRes) }
        SnapshotFramingMode.entries.forEach { record("SnapshotFramingMode.${it.name}", it.labelRes) }
        VideoResolution.entries.forEach { record("VideoResolution.${it.name}", it.labelRes) }
        RenderEngineBackend.entries.forEach {
            record("RenderEngineBackend.${it.name}.display", it.displayNameRes)
            record("RenderEngineBackend.${it.name}.short", it.shortLabelRes)
        }
        FilamentGraphicsApi.entries.forEach {
            record("FilamentGraphicsApi.${it.name}.display", it.displayNameRes)
            record("FilamentGraphicsApi.${it.name}.short", it.shortLabelRes)
        }
        FilamentBackendApi.entries.forEach {
            record("FilamentBackendApi.${it.name}.label", it.labelRes)
            record("FilamentBackendApi.${it.name}.engine", it.engineLabelRes)
        }
        AntiAliasingMode.entries.forEach {
            record("AntiAliasingMode.${it.name}.label", it.labelRes)
            record("AntiAliasingMode.${it.name}.short", it.shortLabelRes)
        }
        SsaoQuality.entries.forEach {
            record("SsaoQuality.${it.name}.label", it.labelRes)
            record("SsaoQuality.${it.name}.short", it.shortLabelRes)
        }

        // All 6 built-in Quick Routines + all 17 built-in steps
        assertEquals(6, BuiltInRoutines.ALL.size)
        var totalBuiltInSteps = 0
        for (routine in BuiltInRoutines.ALL) {
            val nameRes = LocalizedQuickRoutines.nameResOrNull(routine.id)
            val summaryRes = LocalizedQuickRoutines.summaryResOrNull(routine.id)
            assertNotNull("Missing localized nameRes for built-in routine ${routine.id}", nameRes)
            assertNotNull("Missing localized summaryRes for built-in routine ${routine.id}", summaryRes)
            record("QuickRoutine.${routine.id}.name", nameRes!!)
            record("QuickRoutine.${routine.id}.summary", summaryRes!!)
            routine.steps.forEachIndexed { idx, step ->
                totalBuiltInSteps++
                val stepRes = LocalizedQuickRoutines.stepLabelResOrNull(routine.id, idx)
                assertNotNull("Missing localized stepLabelRes for ${routine.id}[$idx]", stepRes)
                record("QuickRoutine.${routine.id}.step[$idx]", stepRes!!)
                val byToolAndLabel = LocalizedQuickRoutines.builtInStepLabelResOrNull(step.toolName, step.label)
                assertNotNull("Missing builtInStepLabelResOrNull for ${step.toolName}/${step.label}", byToolAndLabel)
                assertTrue("Expected non-zero builtInStepLabelResOrNull", byToolAndLabel!! != 0)
            }
        }
        assertEquals(17, totalBuiltInSteps)
        assertNull(LocalizedQuickRoutines.nameResOrNull("custom_user_routine"))
        assertNull(LocalizedQuickRoutines.summaryResOrNull("custom_user_routine"))
        assertNull(LocalizedQuickRoutines.stepLabelResOrNull("custom_user_routine", 0))

        // All 12 AppFunctions error resources (11 strings + 1 plurals) + routine copy format string
        listOf(
            "app_functions_error_disabled" to R.string.app_functions_error_disabled,
            "app_functions_error_unknown_function" to R.string.app_functions_error_unknown_function,
            "app_functions_error_kill_switch_engaged" to R.string.app_functions_error_kill_switch_engaged,
            "app_functions_error_runner_uninitialized" to R.string.app_functions_error_runner_uninitialized,
            "app_functions_error_missing_routine_selector" to R.string.app_functions_error_missing_routine_selector,
            "app_functions_error_routine_not_found" to R.string.app_functions_error_routine_not_found,
            "app_functions_error_disallowed_routine_tool" to R.string.app_functions_error_disallowed_routine_tool,
            "app_functions_error_routine_cancelled" to R.plurals.app_functions_error_routine_cancelled,
            "app_functions_error_routine_failed" to R.string.app_functions_error_routine_failed,
            "app_functions_error_routine_already_running" to R.string.app_functions_error_routine_already_running,
            "app_functions_error_runtime_unavailable" to R.string.app_functions_error_runtime_unavailable,
            "app_functions_error_cancelled" to R.string.app_functions_error_cancelled,
            "app_functions_error_unexpected" to R.string.app_functions_error_unexpected,
            "automation_routine_copy_name" to R.string.automation_routine_copy_name,
        ).forEach { (k, id) -> record(k, id) }

        assertTrue("Expected hundreds of verified @StringRes mappings", checkedIds.size >= 400)
    }

    @Test
    fun viewerUiFormattingRoutesThroughLocaleFormattersWithoutUnlocalizedPatterns() {
        val uiDir = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui")
        val privacyShieldFile = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/PrivacyShield.kt")
        val sceneDiagnosticsFile = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/world/shared/SharedSceneDiagnostics.kt")
        assertTrue("Viewer UI directory must exist: ${uiDir.path}", uiDir.isDirectory)
        assertTrue("PrivacyShield.kt must exist: ${privacyShieldFile.path}", privacyShieldFile.isFile)
        assertTrue("SharedSceneDiagnostics.kt must exist: ${sceneDiagnosticsFile.path}", sceneDiagnosticsFile.isFile)

        val forbiddenPatterns = listOf(
            "direct_float_format" to Regex(""""[^"\n]*%[+-]?\d*\.\d+f[^"\n]*"\s*\.format\s*\("""),
            "locale_us" to Regex("""\bLocale\.US\b"""),
            "locale_root" to Regex("""\bLocale\.ROOT\b"""),
            "date_time_of_pattern" to Regex("""\bDateTimeFormatter\.ofPattern\b"""),
        )

        // Explicit technical allowlist for ASCII tokens, test tags, ISO codes, hex colors,
        // MIME/URL matching, slash-command parsing, and CSV filename timestamps.
        val technicalAllowlist: Map<String, Set<String>> = mapOf(
            "viewer/ui/AssetUploadLogic.kt" to setOf("locale_root"),
            "viewer/ui/ChatScreen.kt" to setOf("locale_root"),
            "viewer/ui/CustomThemeStudioSection.kt" to setOf("locale_root"),
            "viewer/ui/DestinationScreens.kt" to setOf("locale_root", "date_time_of_pattern"),
            "viewer/ui/GroupListSortFilter.kt" to setOf("locale_root"),
            "viewer/ui/InfoScreens.kt" to setOf("locale_root"),
            "viewer/ui/LslScriptEditorDialog.kt" to setOf("locale_root"),
            "viewer/ui/OfflineCompanionHubLogic.kt" to setOf("locale_root"),
            "viewer/ui/PeopleScreens.kt" to setOf("locale_root"),
            "viewer/ui/ProfileScreen.kt" to setOf("locale_root"),
            "viewer/ui/RecentPeopleScreen.kt" to setOf("locale_root"),
            "viewer/ui/SharedMediaSheet.kt" to setOf("locale_root"),
            "viewer/ui/WorldChatBar.kt" to setOf("locale_root"),
            "viewer/ui/WorldScreen.kt" to setOf("locale_root"),
        )

        val scanFiles = buildList {
            for (file in uiDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }) {
                add("viewer/ui/${file.relativeTo(uiDir).path.replace('\\', '/')}" to file)
            }
            add("viewer/PrivacyShield.kt" to privacyShieldFile)
            add("viewer/world/shared/SharedSceneDiagnostics.kt" to sceneDiagnosticsFile)
        }

        val violations = mutableListOf<String>()
        for ((relative, file) in scanFiles) {
            val allowedRules = technicalAllowlist[relative].orEmpty()
            val codeOnly = readKotlinSourceWithoutComments(file)
            for ((ruleName, regex) in forbiddenPatterns) {
                if (ruleName in allowedRules) continue
                var match = regex.find(codeOnly)
                while (match != null) {
                    val offset = match.range.first
                    var lineNumber = 1
                    for (i in 0 until offset) {
                        if (codeOnly[i] == '\n') lineNumber++
                    }
                    val snippet = match.value.trim().replace('\n', ' ')
                    violations += "$relative:$lineNumber [$ruleName]: $snippet"
                    match = match.next()
                }
            }
        }

        assertTrue(
            "Found unlocalized UI formatting calls bypassing LocaleFormatters. " +
                "Route user-facing decimals, currency, timestamps, and case-folding through LocaleFormatters / Locale.getDefault(). " +
                "Violations:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    private fun stripKotlinCommentsPreservingLines(rawSource: String): String {
        val blockCommentRegex = Regex("""/\*[\s\S]*?\*/""")
        val lineCommentRegex = Regex("""//[^\n]*""")
        val withoutBlock = blockCommentRegex.replace(rawSource) { match ->
            match.value.replace(Regex("""[^\n]"""), " ")
        }
        return lineCommentRegex.replace(withoutBlock) { match ->
            " ".repeat(match.value.length)
        }
    }

    internal fun findManualEnglishPluralViolations(
        relativePath: String,
        rawSource: String,
    ): List<String> {
        val codeOnly = stripKotlinCommentsPreservingLines(rawSource)
        val pluralRegex = Regex("""\bif\s*\([^)\n]*(?:==|!=)\s*1\b[^)\n]*\)\s*"[^"\n]*"""")
        val violations = mutableListOf<String>()
        var match = pluralRegex.find(codeOnly)
        while (match != null) {
            val offset = match.range.first
            var lineNumber = 1
            for (i in 0 until offset) {
                if (codeOnly[i] == '\n') lineNumber++
            }
            violations += "$relativePath:$lineNumber: ${match.value.trim()}"
            match = match.next()
        }
        return violations
    }

    @Test
    fun chatTranslationLanguagePickerLocalizesAndSortsWithLocaleCollation() {
        assertEquals(59, SupportedTranslationLanguages.all.size)

        val locales = listOf(
            java.util.Locale.ENGLISH,
            java.util.Locale.FRENCH,
            java.util.Locale.GERMAN,
        )
        for (locale in locales) {
            val sorted = filterAndSortTranslationLanguages(query = "", locale = locale)
            assertEquals("Expected all 59 languages for $locale", 59, sorted.size)
            val collator = LocaleCollation.stringComparator(locale)
            val expectedOrder = sorted.sortedWith(
                Comparator { a, b ->
                    val cmp = collator.compare(a.localizedDisplayName(locale), b.localizedDisplayName(locale))
                    if (cmp != 0) cmp else a.code.compareTo(b.code)
                },
            )
            assertEquals("Languages must be collated with LocaleCollation for $locale", expectedOrder, sorted)
        }

        // Verify display names actually localize across locales (not stuck on hardcoded English)
        val germanEn = SupportedTranslationLanguages.displayNameFor("de", java.util.Locale.ENGLISH)
        val germanFr = SupportedTranslationLanguages.displayNameFor("de", java.util.Locale.FRENCH)
        val germanDe = SupportedTranslationLanguages.displayNameFor("de", java.util.Locale.GERMAN)
        assertEquals("German", germanEn)
        assertTrue(
            "Expected French localized name for 'de' (got '$germanFr')",
            germanFr.equals("allemand", ignoreCase = true),
        )
        assertTrue(
            "Expected German localized name for 'de' (got '$germanDe')",
            germanDe.equals("Deutsch", ignoreCase = true),
        )

        // Verify filtering matches both localized display name and BCP-47 code
        val frMatchesByName = filterAndSortTranslationLanguages(query = "allemand", locale = java.util.Locale.FRENCH)
        assertTrue("Expected 'de' when searching 'allemand' in French", frMatchesByName.any { it.code == "de" })
        val frMatchesByCode = filterAndSortTranslationLanguages(query = "ja", locale = java.util.Locale.FRENCH)
        assertTrue("Expected 'ja' when searching code 'ja' in French", frMatchesByCode.any { it.code == "ja" })

        // Verify offline packs keep downloaded models first while collating within each partition
        val offlineFr = filterAndSortOfflineLanguagePacks(
            query = "",
            downloadedModels = setOf("ja", "de"),
            locale = java.util.Locale.FRENCH,
        )
        assertEquals(59, offlineFr.size)
        assertEquals(setOf("de", "ja"), offlineFr.take(2).map { it.code }.toSet())
        assertEquals("de", offlineFr[0].code) // "allemand" < "japonais" in French collation
        assertEquals("ja", offlineFr[1].code)
    }

    internal fun findHardcodedUiStateNoticeViolations(
        relativePath: String,
        rawSource: String,
    ): List<String> {
        val codeOnly = stripKotlinCommentsPreservingLines(rawSource)
        val stateNoticeRegex = Regex(
            """\b(?:statusMessage|statusText|errorMessage|errorText|actionStatus|bannerMessage|feedbackMessage|notecardError|contentsError|balanceError|exportStatus|uploadError|importError|saveError|loadError|onStatus|setStatus|adFeeError|startError|uuidError|searchError|captureStatus|openErrorMessage|fallbackMessage|crashOrErrorMessage|slImageUuidError|flImageUuidError|parseError|browserLaunchError|launchError|titleError|minutesError|destinationError|customAmountError|nameError|mfaError|customStartError|cautionTitle|cautionBody)\s*(?:=|\()\s*"[A-Za-z][^"\n]*"""",
        )
        val violations = mutableListOf<String>()
        var match = stateNoticeRegex.find(codeOnly)
        while (match != null) {
            val offset = match.range.first
            var lineNumber = 1
            for (i in 0 until offset) {
                if (codeOnly[i] == '\n') lineNumber++
            }
            violations += "$relativePath:$lineNumber: ${match.value.trim()}"
            match = match.next()
        }
        return violations
    }

    private val elvisStringLiteralRegex = Regex("""\?:\s*"([^"\n\\]*(?:\\.[^"\n\\]*)*)"""")
    private val technicalIdOrRouteRegex = Regex("""^[a-z0-9][a-z0-9_:/.-]*$""")
    private val hexColorLiteralRegex = Regex("""^#[0-9A-Fa-f]{3,8}$""")
    private val contextGetStringFallbackRegex = Regex(
        """\?\.(?:getString|resources\?\.getQuantityString)\s*\(|(?:context|ctx)\s*\?\.\s*let\s*\{""",
    )

    internal fun findHardcodedElvisFallbackViolations(
        relativePath: String,
        rawSource: String,
    ): List<String> {
        val codeOnly = stripKotlinCommentsPreservingLines(rawSource)
        val violations = mutableListOf<String>()
        var match = elvisStringLiteralRegex.find(codeOnly)
        while (match != null) {
            val literal = match.groupValues[1]
            val offset = match.range.first
            val prefixStart = (offset - 160).coerceAtLeast(0)
            val prefix = codeOnly.substring(prefixStart, offset)
            val isContextGetStringFallback = contextGetStringFallbackRegex.containsMatchIn(prefix)
            val isTechnicalToken = technicalIdOrRouteRegex.matches(literal.trim()) ||
                hexColorLiteralRegex.matches(literal.trim()) ||
                literal.startsWith("scene_") ||
                literal.startsWith("folder_") ||
                literal.startsWith("rule_") ||
                literal.startsWith("custom_") ||
                literal.startsWith("local:") ||
                literal.startsWith("application/") ||
                literal.startsWith("image/") ||
                literal.startsWith("text/") ||
                literal.startsWith("audio/") ||
                literal.startsWith("secondlife://") ||
                literal.startsWith("https://") ||
                literal.startsWith("http://")
            if (!isContextGetStringFallback && !isTechnicalToken && isNonExemptEnglishLiteral(literal)) {
                var lineNumber = 1
                for (i in 0 until offset) {
                    if (codeOnly[i] == '\n') lineNumber++
                }
                violations += "$relativePath:$lineNumber: ?: \"$literal\""
            }
            match = match.next()
        }
        return violations
    }

    @Test
    fun appKotlinSourcesDoNotUseManualEnglishPluralization() {
        val kotlinRoot = resolveAppFile("src/main/kotlin")
        assertTrue("App Kotlin source directory must exist: ${kotlinRoot.path}", kotlinRoot.isDirectory)

        val violations = mutableListOf<String>()
        val kotlinFiles = kotlinRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .toList()
        for (file in kotlinFiles) {
            val relative = file.relativeTo(kotlinRoot).path.replace('\\', '/')
            val source = readUtf8(file)
            violations += findManualEnglishPluralViolations(relative, source)
        }

        assertTrue(
            "Found manual English pluralization (`== 1` / `!= 1` string branches) in app/src/main/kotlin. " +
                "Use Android <plurals> resources with UiText.PluralResource, pluralStringResource, or getQuantityString instead.\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun viewerUiDoesNotAssignHardcodedEnglishStateNotices() {
        val uiDir = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui")
        assertTrue("Viewer UI directory must exist: ${uiDir.path}", uiDir.isDirectory)

        val stateViolations = mutableListOf<String>()
        val elvisViolations = mutableListOf<String>()
        val rawCoreResultFieldViolations = mutableListOf<String>()
        val kotlinFiles = uiDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && !it.name.startsWith("Mcp") }
            .sortedBy { it.path }
            .toList()
        for (file in kotlinFiles) {
            val relative = file.relativeTo(uiDir).path.replace('\\', '/')
            val source = readUtf8(file)
            stateViolations += findHardcodedUiStateNoticeViolations(relative, source)
            elvisViolations += findHardcodedElvisFallbackViolations(relative, source)
            rawCoreResultFieldViolations += findRawCoreResultFieldReads(relative, source)
        }

        assertTrue(
            "Found hardcoded English UI state/error/status notices in viewer/ui. " +
                "Move user-facing notices to strings_*.xml and use stringResource / getString / UiText.\n" +
                stateViolations.joinToString("\n"),
            stateViolations.isEmpty(),
        )
        assertTrue(
            "Found hardcoded English Elvis fallback literals (`?: \"...\"`) in viewer/ui. " +
                "Move user-facing fallbacks to strings_*.xml and use stringResource / getString / UiText.\n" +
                elvisViolations.joinToString("\n"),
            elvisViolations.isEmpty(),
        )
        assertTrue(
            "Found viewer/ui reads of raw .message/.reason on typed :core result models. " +
                "Use formatLocalized() / toUiText() from LocalizedCoreMessages.kt instead.\n" +
                rawCoreResultFieldViolations.joinToString("\n"),
            rawCoreResultFieldViolations.isEmpty(),
        )
    }

    @Test
    fun manualPluralAndStateNoticeDetectorsCatchViolations() {
        val badPluralSource = """
            fun label(count: Int): String {
                val suffix = if (count == 1) "" else "s"
                val alt = if (count != 1) "items" else "item"
                return "${'$'}count item${'$'}suffix ${'$'}alt"
            }
        """.trimIndent()
        val pluralViolations = findManualEnglishPluralViolations("BadSample.kt", badPluralSource)
        assertEquals(2, pluralViolations.size)

        val goodPluralSource = """
            // if (count == 1) "commented out"
            fun label(count: Int): UiText = UiText.PluralResource(R.plurals.world_map_resident_count, count, count)
        """.trimIndent()
        assertTrue(findManualEnglishPluralViolations("GoodSample.kt", goodPluralSource).isEmpty())

        val badStateSource = """
            fun onSave() {
                statusMessage = "Saved settings"
                onStatus("Applied region settings.")
                notecardError = "Object ID is unavailable."
                adFeeError = "Fee must be at least L${'$'}50."
                cautionTitle = "Script Debit Warning"
            }
        """.trimIndent()
        val stateViolations = findHardcodedUiStateNoticeViolations("BadUi.kt", badStateSource)
        assertEquals(5, stateViolations.size)

        val goodStateSource = """
            fun onSave(ctx: Context) {
                // statusMessage = "Commented out"
                statusMessage = ctx.getString(R.string.world_estate_status_applied_region_settings)
                onStatus(ctx.getString(R.string.world_estate_status_applied_estate_settings))
                notecardError = ""
            }
        """.trimIndent()
        assertTrue(findHardcodedUiStateNoticeViolations("GoodUi.kt", goodStateSource).isEmpty())

        val badElvisSource = """
            fun render(err: Throwable?) {
                val msg = err?.message ?: "Something went wrong."
                val label = name ?: "Unknown Resident"
            }
        """.trimIndent()
        val elvisViolations = findHardcodedElvisFallbackViolations("BadElvis.kt", badElvisSource)
        assertEquals(2, elvisViolations.size)

        val goodElvisSource = """
            fun render(context: Context?, err: Throwable?, tabs: Map<String, String>) {
                // val commented = err?.message ?: "Commented fallback"
                val localized = err?.message ?: context?.getString(R.string.common_error) ?: "Error"
                val route = tabs["chat"] ?: "local"
                val color = hex ?: "#FFFFFF"
            }
        """.trimIndent()
        assertTrue(findHardcodedElvisFallbackViolations("GoodElvis.kt", goodElvisSource).isEmpty())
    }

    private val arabicScriptCharRegex = Regex("""[\u0600-\u06FF]""")
    private val arabicCurrencyTokenRegex = Regex("""[+-]?L\$\s*(?:%\d+\$[sdfoxegac]|\d+)""")
    private val arabicSignedPlaceholderRegex = Regex("""(?<![A-Za-z0-9_$])[+-]%\d+\$[sdfoxegac]""")
    private val arabicSignedDigitTokenRegex = Regex("""(?<![A-Za-z0-9_$\d])[+-]\d+(?:\.\d+)?""")

    private fun isRangeEnclosedInLriPdi(text: String, range: IntRange): Boolean {
        var depth = 0
        var openAtStart = false
        for (i in text.indices) {
            when (text[i]) {
                '\u2066' -> depth++
                '\u2069' -> if (depth > 0) depth--
            }
            if (i == range.first) {
                openAtStart = depth > 0
            }
            if (i in range && depth <= 0) {
                return false
            }
        }
        return openAtStart && depth == 0
    }

    internal fun findArabicRtlBidiViolations(
        fileName: String,
        localizedStrings: Map<String, String>,
        localizedPlurals: Map<String, Map<String, String>>,
    ): List<String> {
        val violations = mutableListOf<String>()

        fun inspect(resourceLabel: String, text: String) {
            if ("->" in text || "→" in text) {
                violations += "values-ar/$fileName:$resourceLabel [unflipped_rtl_arrow] (\"$text\")"
            }
            for (match in generateSequence(arabicCurrencyTokenRegex.find(text)) { it.next() }) {
                if (!isRangeEnclosedInLriPdi(text, match.range)) {
                    violations += "values-ar/$fileName:$resourceLabel [unisolated_rtl_currency:${match.value}] (\"$text\")"
                }
            }
            for (match in generateSequence(arabicSignedPlaceholderRegex.find(text)) { it.next() }) {
                if (!isRangeEnclosedInLriPdi(text, match.range)) {
                    violations += "values-ar/$fileName:$resourceLabel [unisolated_rtl_signed_number:${match.value}] (\"$text\")"
                }
            }
            if (arabicScriptCharRegex.find(text) != null) {
                for (match in generateSequence(arabicSignedDigitTokenRegex.find(text)) { it.next() }) {
                    if (!isRangeEnclosedInLriPdi(text, match.range)) {
                        violations += "values-ar/$fileName:$resourceLabel [unisolated_rtl_signed_number:${match.value}] (\"$text\")"
                    }
                }
            }
        }

        for ((name, text) in localizedStrings) {
            inspect("string:$name", text)
        }
        for ((name, items) in localizedPlurals) {
            for ((quantity, text) in items) {
                inspect("plurals:$name[$quantity]", text)
            }
        }
        return violations
    }

    @Test
    fun arabicRtlCatalogsFlipArrowsAndIsolateEmbeddedLtrTokens() {
        val resDir = resolveAppFile("src/main/res")
        val arDir = File(resDir, "values-ar")
        assertTrue("Expected values-ar directory at ${arDir.path}", arDir.isDirectory)

        val xmlFiles = discoverBaseStringCatalogs(File(resDir, "values"))
        val factory = DocumentBuilderFactory.newInstance()
        val violations = mutableListOf<String>()

        for (fileName in xmlFiles) {
            val arFile = File(arDir, fileName)
            assertTrue("Expected Arabic catalog: ${arFile.path}", arFile.isFile)
            val doc = factory.newDocumentBuilder().parse(arFile)
            val strings = linkedMapOf<String, String>()
            val plurals = linkedMapOf<String, Map<String, String>>()
            val children = doc.documentElement.childNodes
            for (i in 0 until children.length) {
                val node = children.item(i) as? Element ?: continue
                val name = node.getAttribute("name")
                when (node.tagName) {
                    "string" -> strings[name] = node.textContent ?: ""

                    "plurals" -> {
                        val items = node.getElementsByTagName("item")
                        val quantities = linkedMapOf<String, String>()
                        for (j in 0 until items.length) {
                            val item = items.item(j) as Element
                            quantities[item.getAttribute("quantity")] = item.textContent ?: ""
                        }
                        plurals[name] = quantities
                    }
                }
            }
            violations += findArabicRtlBidiViolations(fileName, strings, plurals)
        }

        assertTrue(
            "Found ${violations.size} Arabic RTL arrow or BiDi isolate violation(s) in values-ar:\n" +
                violations.take(25).joinToString("\n"),
            violations.isEmpty(),
        )

        // Verify the detector catches every violation class and accepts isolated RTL strings.
        val syntheticBad = findArabicRtlBidiViolations(
            fileName = "strings_synthetic.xml",
            localizedStrings = mapOf(
                "ascii_arrow" to "ترجمة تلقائية: %1\$s -> %2\$s",
                "unicode_arrow" to "ترجمة تلقائية → %1\$s",
                "unisolated_linden" to "الرسوم: L\$%1\$d",
                "unisolated_signed_linden" to "تم بلوغ الحد اليومي (+L\$ %1\$d إضافي)",
                "unisolated_signed_placeholder" to "أعلى (+%1\$dم)",
                "unisolated_signed_digit" to "تمديد +45 ثانية",
            ),
            localizedPlurals = mapOf(
                "unisolated_plural" to mapOf("other" to "المطلوب L\$%1\$d"),
            ),
        )
        assertTrue(syntheticBad.any { "[unflipped_rtl_arrow]" in it && "ascii_arrow" in it })
        assertTrue(syntheticBad.any { "[unflipped_rtl_arrow]" in it && "unicode_arrow" in it })
        assertTrue(syntheticBad.any { "[unisolated_rtl_currency:L\$%1\$d]" in it && "unisolated_linden" in it })
        assertTrue(syntheticBad.any { "[unisolated_rtl_currency:+L\$ %1\$d]" in it && "unisolated_signed_linden" in it })
        assertTrue(syntheticBad.any { "[unisolated_rtl_signed_number:+%1\$d]" in it && "unisolated_signed_placeholder" in it })
        assertTrue(syntheticBad.any { "[unisolated_rtl_signed_number:+45]" in it && "unisolated_signed_digit" in it })
        assertTrue(syntheticBad.any { "[unisolated_rtl_currency:L\$%1\$d]" in it && "unisolated_plural[other]" in it })

        val syntheticGood = findArabicRtlBidiViolations(
            fileName = "strings_synthetic.xml",
            localizedStrings = mapOf(
                "flipped_arrow" to "ترجمة تلقائية: %1\$s ← %2\$s",
                "isolated_linden" to "الرسوم: \u2066L\$%1\$d\u2069",
                "isolated_signed_linden" to "تم بلوغ الحد اليومي (\u2066+L\$ %1\$d\u2069 إضافي)",
                "isolated_signed_placeholder" to "أعلى (\u2066+%1\$d\u2069م)",
                "isolated_signed_digit" to "تمديد \u2066+45\u2069 ثانية",
            ),
            localizedPlurals = mapOf(
                "isolated_plural" to mapOf("other" to "المطلوب \u2066L\$%1\$d\u2069"),
            ),
        )
        assertEquals(emptyList<String>(), syntheticGood)
    }

    private val rawCoreResultFieldRegex = Regex(
        """\b(?:AppearanceSyncState\.(?:Uploading|Baking|Succeeded|Failed)\s*\)\??\.message""" +
            """|AvatarHealthActionResult\s*\)\??\.message""" +
            """|LinkResult\.Error\s*\)\??\.message""" +
            """|SaveOutfitResult\.Failed\s*\)\??\.reason""" +
            """|BuyObjectResult\.InvalidSale\s*\)\??\.reason)\b""",
    )

    private fun findRawCoreResultFieldReads(relativePath: String, source: String): List<String> {
        val hits = mutableListOf<String>()
        val matches = generateSequence(rawCoreResultFieldRegex.find(source)) { it.next() }
        for (match in matches) {
            hits += "$relativePath: ${match.value}"
        }
        return hits
    }

    @Test
    fun typedCoreResultModelsExposeTypedReasonsAndAllLocaleKeysExist() {
        fun fieldNames(clazz: Class<*>): Set<String> = clazz.declaredFields.map { it.name }.toSet()

        // 1. AppearanceSyncState carries typed stages/outcomes/failureReason instead of raw message: String.
        assertTrue("stage" in fieldNames(app.linkpoint.core.model.AppearanceSyncState.Uploading::class.java))
        assertFalse("message" in fieldNames(app.linkpoint.core.model.AppearanceSyncState.Uploading::class.java))
        assertTrue("stage" in fieldNames(app.linkpoint.core.model.AppearanceSyncState.Baking::class.java))
        assertFalse("message" in fieldNames(app.linkpoint.core.model.AppearanceSyncState.Baking::class.java))
        assertTrue("outcome" in fieldNames(app.linkpoint.core.model.AppearanceSyncState.Succeeded::class.java))
        assertFalse("message" in fieldNames(app.linkpoint.core.model.AppearanceSyncState.Succeeded::class.java))
        assertTrue("failureReason" in fieldNames(app.linkpoint.core.model.AppearanceSyncState.Failed::class.java))
        assertFalse("message" in fieldNames(app.linkpoint.core.model.AppearanceSyncState.Failed::class.java))

        // 2. AvatarHealthActionResult carries typed AvatarHealthOutcome instead of raw message: String.
        assertTrue("outcome" in fieldNames(app.linkpoint.core.AvatarHealthActionResult::class.java))
        assertFalse("message" in fieldNames(app.linkpoint.core.AvatarHealthActionResult::class.java))

        // 3. LinkResult.Error carries typed LinkValidationError instead of raw message: String.
        assertTrue("error" in fieldNames(app.linkpoint.core.tools.LinkResult.Error::class.java))
        assertFalse("message" in fieldNames(app.linkpoint.core.tools.LinkResult.Error::class.java))

        // 4. SaveOutfitResult.Failed carries typed SessionNoticeReason instead of raw reason: String.
        assertTrue("failureReason" in fieldNames(app.linkpoint.core.model.SaveOutfitResult.Failed::class.java))
        assertFalse("reason" in fieldNames(app.linkpoint.core.model.SaveOutfitResult.Failed::class.java))

        // 5. BuyObjectResult.InvalidSale carries typed InvalidObjectSaleReason instead of raw reason: String.
        assertTrue("saleReason" in fieldNames(app.linkpoint.core.model.BuyObjectResult.InvalidSale::class.java))
        assertFalse("reason" in fieldNames(app.linkpoint.core.model.BuyObjectResult.InvalidSale::class.java))

        // 6. All required string & plural keys for the 5 typed result models exist in default + all 10 shipped locales.
        val requiredStrings = setOf(
            "core_appearance_upload_shape",
            "core_appearance_save_new_shape",
            "core_appearance_upload_wearable",
            "core_appearance_save_new_wearable",
            "core_appearance_bake_requesting",
            "core_appearance_bake_syncing_shape",
            "core_appearance_bake_in_progress",
            "core_appearance_success_synced_to_grid",
            "core_appearance_success_baked_on_grid",
            "core_appearance_success_synced_body_shape",
            "core_appearance_success_saved_and_synced_shape",
            "core_appearance_success_saved_new_shape_baked",
            "core_appearance_success_saved_new_shape_synced",
            "core_appearance_success_saved_body_shape",
            "core_appearance_success_saved_and_equipped_new_shape",
            "core_appearance_success_saved_wearable",
            "core_appearance_success_saved_wearable_copy_baked",
            "core_appearance_failed_not_connected",
            "core_appearance_failed_rlva_shape_restricted",
            "core_appearance_failed_worn_shape_metadata_unavailable",
            "core_appearance_failed_worn_shape_no_modify",
            "core_appearance_failed_shape_uploaded_bake_failed",
            "core_appearance_failed_wearable_uploaded_bake_failed",
            "core_appearance_failed_grid_bake_http",
            "core_appearance_failed_grid_bake_request",
            "core_appearance_failed_grid_bake_request_detail",
            "core_appearance_failed_legacy_bake",
            "core_appearance_failed_legacy_bake_detail",
            "core_appearance_failed_shape_sync",
            "core_appearance_failed_shape_sync_detail",
            "core_appearance_failed_save_shape",
            "core_appearance_failed_save_shape_detail",
            "core_appearance_failed_save_new_shape",
            "core_appearance_failed_save_new_shape_detail",
            "core_appearance_failed_save_wearable",
            "core_appearance_failed_save_wearable_detail",
            "core_appearance_failed_save_wearable_copy",
            "core_appearance_failed_save_wearable_copy_detail",
            "core_avatar_health_offline",
            "core_avatar_health_offline_local_reset",
            "core_avatar_health_no_animation_selected",
            "core_avatar_health_stopped_and_revoked",
            "core_avatar_health_stopped_single_animation",
            "core_avatar_health_stopped_single_animation_revoked",
            "core_avatar_health_requested_appearance_update",
            "core_avatar_health_full_reset_complete",
            "core_contact_link_error_empty_value",
            "core_contact_link_error_invalid_telegram",
            "core_contact_link_error_invalid_discord",
            "core_contact_link_error_invalid_web_address",
            "core_contact_link_error_unsupported_web_scheme",
            "core_contact_link_error_url_credentials_not_allowed",
            "core_buy_object_invalid_sale",
        )
        val requiredPlurals = setOf(
            "core_avatar_health_stopped_active_animations",
            "core_avatar_health_stopped_animations_clause",
            "core_avatar_health_revoked_objects_clause",
            "core_avatar_health_refreshed_attachments",
        )
        val resDir = resolveAppFile("src/main/res")
        val localeDirs = listOf("values") + listOf(
            "values-ar",
            "values-de",
            "values-es",
            "values-fr",
            "values-it",
            "values-ja",
            "values-ko",
            "values-pt-rBR",
            "values-ru",
            "values-zh-rCN",
        )
        val factory = DocumentBuilderFactory.newInstance()
        val missing = mutableListOf<String>()
        for (dirName in localeDirs) {
            val xmlFile = File(File(resDir, dirName), "strings.xml")
            assertTrue("Missing catalog ${xmlFile.path}", xmlFile.isFile)
            val doc = factory.newDocumentBuilder().parse(xmlFile)
            val stringKeys = mutableSetOf<String>()
            val pluralKeys = mutableSetOf<String>()
            val children = doc.documentElement.childNodes
            for (i in 0 until children.length) {
                val node = children.item(i) as? Element ?: continue
                when (node.tagName) {
                    "string" -> stringKeys += node.getAttribute("name")
                    "plurals" -> pluralKeys += node.getAttribute("name")
                }
            }
            for (key in requiredStrings - stringKeys) {
                missing += "$dirName/strings.xml missing <string name=\"$key\">"
            }
            for (key in requiredPlurals - pluralKeys) {
                missing += "$dirName/strings.xml missing <plurals name=\"$key\">"
            }
        }
        assertEquals("Missing localized keys for typed :core result models", emptyList<String>(), missing)
    }
}
