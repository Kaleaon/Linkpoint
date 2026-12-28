package app.linkpoint.viewer.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.ScriptLanguage
import app.linkpoint.core.model.ScriptTarget
import app.linkpoint.core.model.TaskInventoryItem
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LinkpointColors
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedFilledTonalIconButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.roundToInt

internal enum class LslEditorDismissAction {
    DISMISS,
    CONFIRM_DISCARD,
    BLOCK,
}

internal enum class LslScriptLoadMode {
    /** Explicitly created brand-new script item; seed with DEFAULT_LSL_SOURCE. */
    NEW_SCRIPT_TEMPLATE,

    /** Non-modifiable task script; do not fetch source or inject boilerplate. */
    TASK_RESTRICTED_READ_ONLY,

    /** Existing script with a concrete non-zero asset UUID; fetch via ViewerAsset. */
    VIEWER_ASSET,

    /** Existing modifiable task script with a masked asset UUID; fetch via UDP SIM_INV_ITEM transfer. */
    TASK_TRANSFER,

    /** Existing non-task script whose asset UUID is missing/masked; fail closed without boilerplate. */
    MISSING_ASSET_ERROR,
}

internal data class LslErrorLocation(
    val line: Int,
    val col: Int,
)

internal data class LslReplaceResult(
    val text: String,
    val cursorOffset: Int,
    val replacedCount: Int,
)

internal data class ScriptSnippet(
    val id: String,
    val label: String,
    val body: String,
)

/**
 * Bounded undo/redo history for cursor-aware [TextFieldValue] edits (typing, symbol insertion,
 * indentation, snippet insertion, and Find & Replace operations).
 */
internal class ScriptEditHistory(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val undoStack = ArrayDeque<TextFieldValue>()
    private val redoStack = ArrayDeque<TextFieldValue>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val undoDepth: Int get() = undoStack.size
    val redoDepth: Int get() = redoStack.size

    fun record(previous: TextFieldValue, next: TextFieldValue) {
        if (previous.text == next.text) return
        if (undoStack.size >= maxEntries) {
            undoStack.removeFirst()
        }
        undoStack.addLast(previous)
        redoStack.clear()
    }

    fun undo(current: TextFieldValue): TextFieldValue? {
        if (undoStack.isEmpty()) return null
        val restored = undoStack.removeLast()
        if (redoStack.size >= maxEntries) {
            redoStack.removeFirst()
        }
        redoStack.addLast(current)
        return restored
    }

    fun redo(current: TextFieldValue): TextFieldValue? {
        if (redoStack.isEmpty()) return null
        val restored = redoStack.removeLast()
        if (undoStack.size >= maxEntries) {
            undoStack.removeFirst()
        }
        undoStack.addLast(current)
        return restored
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 100
    }
}

internal object LslScriptEditorLogic {
    const val DEFAULT_LSL_SOURCE =
        "// New LSL Script\ndefault\n{\n    state_entry()\n    {\n        llSay(0, \"Hello, Avatar!\");\n    }\n}\n"

    const val DEFAULT_SLUA_SOURCE =
        "-- New SLua Script\nlocal function onTouch(detected)\n    ll.Say(0, \"Hello, \" .. ll.DetectedName(0) .. \"!\")\nend\n\nLLEvents.on(\"touch_start\", onTouch)\nll.Say(0, \"Hello, Avatar!\")\n"

    val SYMBOL_BAR_KEYS: List<String> = listOf(
        "{", "}", "(", ")", "[", "]", "\"", "'", ":", ";", "=", "==", "~=", "->", "--", "..",
    )

    val LSL_SNIPPETS: List<ScriptSnippet> = listOf(
        ScriptSnippet(
            id = "lsl_state_entry",
            label = "state_entry() { ... }",
            body = "state_entry()\n{\n    llSay(0, \"Ready\");\n}\n",
        ),
        ScriptSnippet(
            id = "lsl_touch_start",
            label = "touch_start(integer n)",
            body = "touch_start(integer total_number)\n{\n    llSay(0, \"Touched by \" + llDetectedName(0));\n}\n",
        ),
        ScriptSnippet(
            id = "lsl_listen",
            label = "listen(ch, name, id, msg)",
            body = "listen(integer channel, string name, key id, string message)\n{\n    llOwnerSay(name + \": \" + message);\n}\n",
        ),
        ScriptSnippet(
            id = "lsl_timer",
            label = "timer() { ... }",
            body = "timer()\n{\n    llSetTimerEvent(0.0);\n}\n",
        ),
        ScriptSnippet(
            id = "lsl_say",
            label = "llSay(0, \"...\");",
            body = "llSay(0, \"Hello\");",
        ),
        ScriptSnippet(
            id = "lsl_owner_say",
            label = "llOwnerSay(\"...\");",
            body = "llOwnerSay(\"Debug\");",
        ),
        ScriptSnippet(
            id = "lsl_listen_call",
            label = "llListen(0, \"\", NULL_KEY, \"\");",
            body = "llListen(0, \"\", NULL_KEY, \"\");",
        ),
    )

    val SLUA_SNIPPETS: List<ScriptSnippet> = listOf(
        ScriptSnippet(
            id = "slua_touch_start",
            label = "LLEvents.on(\"touch_start\", ...)",
            body = "LLEvents.on(\"touch_start\", function(detected)\n    ll.Say(0, \"Touched by \" .. ll.DetectedName(0))\nend)\n",
        ),
        ScriptSnippet(
            id = "slua_listen",
            label = "LLEvents.on(\"listen\", ...)",
            body = "LLEvents.on(\"listen\", function(channel, name, id, message)\n    ll.OwnerSay(name .. \": \" .. message)\nend)\n",
        ),
        ScriptSnippet(
            id = "slua_timer",
            label = "LLTimers.every(1.0, ...)",
            body = "LLTimers.every(1.0, function()\n    ll.OwnerSay(\"Tick\")\nend)\n",
        ),
        ScriptSnippet(
            id = "slua_local_fn",
            label = "local function name()",
            body = "local function handleEvent()\n    \nend\n",
        ),
        ScriptSnippet(
            id = "slua_say",
            label = "ll.Say(0, \"...\")",
            body = "ll.Say(0, \"Hello\")",
        ),
        ScriptSnippet(
            id = "slua_owner_say",
            label = "ll.OwnerSay(\"...\")",
            body = "ll.OwnerSay(\"Debug\")",
        ),
        ScriptSnippet(
            id = "slua_listen_call",
            label = "ll.Listen(0, \"\", NULL_KEY, \"\")",
            body = "ll.Listen(0, \"\", NULL_KEY, \"\")",
        ),
    )

    fun defaultSourceFor(target: ScriptTarget): String = when (target.language) {
        ScriptLanguage.SLUA -> DEFAULT_SLUA_SOURCE
        ScriptLanguage.LSL -> DEFAULT_LSL_SOURCE
    }

    fun isStarterTemplate(source: String): Boolean = source == DEFAULT_LSL_SOURCE || source == DEFAULT_SLUA_SOURCE

    fun snippetsFor(language: ScriptLanguage): List<ScriptSnippet> = when (language) {
        ScriptLanguage.SLUA -> SLUA_SNIPPETS
        ScriptLanguage.LSL -> LSL_SNIPPETS
    }

    /**
     * Infer the most likely [ScriptTarget] from filename extension or source syntax markers while
     * honoring [supportsSlua] and [fallback].
     */
    fun detectLikelyTarget(
        source: String,
        scriptName: String = "",
        supportsSlua: Boolean = false,
        fallback: ScriptTarget = ScriptTarget.MONO,
    ): ScriptTarget {
        val lowerName = scriptName.lowercase()
        val hasSluaExt = lowerName.endsWith(".luau") || lowerName.endsWith(".slua")
        val hasLslExt = lowerName.endsWith(".lsl")
        if (hasLslExt) return if (fallback.language == ScriptLanguage.LSL) fallback else ScriptTarget.MONO
        val looksLikeSlua = hasSluaExt || (
            !source.contains("state_entry") &&
                (
                    source.contains("ll.") ||
                        source.contains("LLEvents.") ||
                        source.contains("LLTimers.") ||
                        (source.contains("local ") && source.contains("end"))
                    )
            )
        if (looksLikeSlua && supportsSlua) return ScriptTarget.SLUA
        return if (!supportsSlua && fallback == ScriptTarget.SLUA) ScriptTarget.MONO else fallback
    }

    /** Insert [insertion] at the active cursor or replace the active selection in [current]. */
    fun insertAtCursor(current: TextFieldValue, insertion: String): TextFieldValue {
        val text = current.text
        val start = minOf(current.selection.start, current.selection.end).coerceIn(0, text.length)
        val end = maxOf(current.selection.start, current.selection.end).coerceIn(start, text.length)
        val updated = buildString(text.length - (end - start) + insertion.length) {
            append(text, 0, start)
            append(insertion)
            append(text, end, text.length)
        }
        val newCursor = start + insertion.length
        return TextFieldValue(text = updated, selection = TextRange(newCursor))
    }

    /** Indent the current line(s) covered by [current]'s selection by [spaces] spaces. */
    fun indentSelection(current: TextFieldValue, spaces: Int = 4): TextFieldValue {
        val pad = " ".repeat(spaces.coerceAtLeast(1))
        val text = current.text
        val start = minOf(current.selection.start, current.selection.end).coerceIn(0, text.length)
        val end = maxOf(current.selection.start, current.selection.end).coerceIn(start, text.length)
        if (start == end) {
            return insertAtCursor(current, pad)
        }
        val lineStart = text.lastIndexOf('\n', startIndex = (start - 1).coerceAtLeast(0)).let {
            if (it < 0) 0 else it + 1
        }
        val selectedBlock = text.substring(lineStart, end)
        val lines = selectedBlock.split('\n')
        val indented = lines.joinToString("\n") { "$pad$it" }
        val updated = buildString(text.length + lines.size * pad.length) {
            append(text, 0, lineStart)
            append(indented)
            append(text, end, text.length)
        }
        return TextFieldValue(
            text = updated,
            selection = TextRange(start + pad.length, end + lines.size * pad.length),
        )
    }

    /** Outdent the current line(s) covered by [current]'s selection by up to [spaces] leading spaces or a tab. */
    fun outdentSelection(current: TextFieldValue, spaces: Int = 4): TextFieldValue {
        val text = current.text
        val start = minOf(current.selection.start, current.selection.end).coerceIn(0, text.length)
        val end = maxOf(current.selection.start, current.selection.end).coerceIn(start, text.length)
        val lineStart = text.lastIndexOf('\n', startIndex = (start - 1).coerceAtLeast(0)).let {
            if (it < 0) 0 else it + 1
        }
        val blockEnd = if (start == end) {
            text.indexOf('\n', startIndex = start).let { if (it < 0) text.length else it }
        } else {
            end
        }
        val block = text.substring(lineStart, blockEnd)
        val lines = block.split('\n')
        var totalRemoved = 0
        var firstLineRemoved = 0
        val outdented = lines.mapIndexed { idx, line ->
            val removeCount = when {
                line.startsWith("\t") -> 1
                else -> line.take(spaces.coerceAtLeast(1)).takeWhile { it == ' ' }.length
            }
            if (idx == 0) firstLineRemoved = removeCount
            totalRemoved += removeCount
            line.drop(removeCount)
        }.joinToString("\n")
        if (totalRemoved == 0) return current
        val updated = buildString(text.length - totalRemoved) {
            append(text, 0, lineStart)
            append(outdented)
            append(text, blockEnd, text.length)
        }
        val newStart = (start - firstLineRemoved).coerceAtLeast(lineStart)
        val newEnd = if (start == end) {
            newStart
        } else {
            (end - totalRemoved).coerceAtLeast(newStart)
        }
        return TextFieldValue(text = updated, selection = TextRange(newStart, newEnd))
    }

    private val PAREN_LINE_COL_REGEX = Regex("""\(\s*(\d+)\s*,\s*(\d+)\s*\)""")
    private val WORD_LINE_COL_REGEX = Regex("""\bline\s+(\d+)\s*[:,]\s*(?:col(?:umn)?\s*)?(\d+)\b""", RegexOption.IGNORE_CASE)
    private val WORD_LINE_ONLY_REGEX = Regex("""\bline\s+(\d+)\b""", RegexOption.IGNORE_CASE)
    private val LUAU_CHUNK_LINE_COL_REGEX = Regex("""(?:\[string\s+"[^"]*"\]|[\w./-]+\.(?:luau|slua|lua)):(\d+)(?::(\d+))?:""")

    fun canSave(
        saving: Boolean,
        loading: Boolean,
        loadError: String?,
        hasLoadedSource: Boolean = true,
        readOnly: Boolean = false,
    ): Boolean = !readOnly && hasLoadedSource && !saving && !loading && loadError == null

    fun isDirty(
        hasLoadedSource: Boolean,
        loadError: String?,
        source: String,
        initialSource: String,
    ): Boolean = hasLoadedSource && loadError == null && source != initialSource

    fun dismissAction(saving: Boolean, isDirty: Boolean): LslEditorDismissAction = when {
        saving -> LslEditorDismissAction.BLOCK
        isDirty -> LslEditorDismissAction.CONFIRM_DISCARD
        else -> LslEditorDismissAction.DISMISS
    }

    fun shouldFetchSource(hasLoadedSource: Boolean, loadAttempt: Int): Boolean = !hasLoadedSource || loadAttempt > 0

    fun isMaskedOrMissingAssetId(assetId: UUID?): Boolean = assetId == null || (assetId.mostSignificantBits == 0L && assetId.leastSignificantBits == 0L)

    fun resolveLoadMode(
        isTaskScript: Boolean,
        assetId: UUID?,
        isNewScript: Boolean = false,
        readOnly: Boolean = false,
    ): LslScriptLoadMode = when {
        isNewScript && !readOnly -> LslScriptLoadMode.NEW_SCRIPT_TEMPLATE
        isTaskScript && readOnly -> LslScriptLoadMode.TASK_RESTRICTED_READ_ONLY
        !isMaskedOrMissingAssetId(assetId) -> LslScriptLoadMode.VIEWER_ASSET
        isTaskScript -> LslScriptLoadMode.TASK_TRANSFER
        else -> LslScriptLoadMode.MISSING_ASSET_ERROR
    }

    fun findMatches(source: String, query: String, matchCase: Boolean = false): List<IntRange> {
        if (query.isEmpty() || source.isEmpty()) return emptyList()
        val matches = mutableListOf<IntRange>()
        var startIndex = 0
        while (startIndex <= source.length - query.length) {
            val found = source.indexOf(query, startIndex = startIndex, ignoreCase = !matchCase)
            if (found < 0) break
            matches.add(found until (found + query.length))
            startIndex = found + query.length
        }
        return matches
    }

    fun stepMatchIndex(currentIndex: Int, matchCount: Int, delta: Int): Int {
        if (matchCount <= 0) return -1
        if (currentIndex !in 0 until matchCount) {
            return if (delta >= 0) 0 else matchCount - 1
        }
        return Math.floorMod(currentIndex + delta, matchCount)
    }

    fun formatMatchCounter(activeIndex: Int, matchCount: Int): String = if (matchCount <= 0 || activeIndex !in 0 until matchCount) {
        "0 / 0"
    } else {
        "${activeIndex + 1} / $matchCount"
    }

    fun replaceMatch(
        source: String,
        matches: List<IntRange>,
        activeIndex: Int,
        replacement: String,
    ): LslReplaceResult {
        if (activeIndex !in matches.indices) {
            return LslReplaceResult(text = source, cursorOffset = 0, replacedCount = 0)
        }
        val range = matches[activeIndex]
        if (range.first < 0 || range.last >= source.length || range.first > range.last) {
            return LslReplaceResult(text = source, cursorOffset = 0, replacedCount = 0)
        }
        val updated = buildString(source.length - (range.last - range.first + 1) + replacement.length) {
            append(source, 0, range.first)
            append(replacement)
            append(source, range.last + 1, source.length)
        }
        return LslReplaceResult(
            text = updated,
            cursorOffset = range.first + replacement.length,
            replacedCount = 1,
        )
    }

    fun replaceAll(
        source: String,
        query: String,
        replacement: String,
        matchCase: Boolean = false,
    ): LslReplaceResult {
        val matches = findMatches(source, query, matchCase)
        if (matches.isEmpty()) {
            return LslReplaceResult(text = source, cursorOffset = 0, replacedCount = 0)
        }
        val sb = StringBuilder(source.length)
        var cursor = 0
        var lastCursor = 0
        for (range in matches) {
            sb.append(source, cursor, range.first)
            sb.append(replacement)
            lastCursor = sb.length
            cursor = range.last + 1
        }
        sb.append(source, cursor, source.length)
        return LslReplaceResult(
            text = sb.toString(),
            cursorOffset = lastCursor,
            replacedCount = matches.size,
        )
    }

    fun lineCount(source: String): Int = maxOf(1, source.count { it == '\n' } + 1)

    fun lineColToOffset(source: String, line: Int, col: Int = 1): Int {
        if (source.isEmpty()) return 0
        val targetLine = line.coerceAtLeast(1)
        var currentLine = 1
        var lineStart = 0
        while (true) {
            val nlIndex = source.indexOf('\n', startIndex = lineStart)
            if (currentLine == targetLine || nlIndex < 0) {
                val rawLineEnd = if (nlIndex >= 0) nlIndex else source.length
                val effectiveEnd = if (rawLineEnd > lineStart && source[rawLineEnd - 1] == '\r') {
                    rawLineEnd - 1
                } else {
                    rawLineEnd
                }
                val lineLength = (effectiveEnd - lineStart).coerceAtLeast(0)
                val colOffset = (col - 1).coerceIn(0, lineLength)
                return lineStart + colOffset
            }
            lineStart = nlIndex + 1
            currentLine++
        }
    }

    fun lineIndexForOffset(source: String, offset: Int): Int {
        val clamped = offset.coerceIn(0, source.length)
        var lines = 0
        for (i in 0 until clamped) {
            if (source[i] == '\n') lines++
        }
        return lines
    }

    /**
     * Parses simulator compile error coordinates from Second Life and OpenSimulator diagnostics:
     * - `(0, 15) : ERROR : Syntax error` (0-indexed Second Life LSL compiler)
     * - `(12, 4) : Error CS1002: ; expected` (1-indexed OpenSim / SL compiler)
     * - `Line 12, Column 4: ...` / `line 12:4 ...`
     * - `Syntax error on line 12`
     *
     * Clamps line and column to at least `1` so 0-indexed coordinates land safely on valid 1-based bounds.
     */
    fun parseCompileErrorLocation(errorLine: String): LslErrorLocation? {
        PAREN_LINE_COL_REGEX.find(errorLine)?.let { match ->
            val rawLine = match.groupValues[1].toIntOrNull() ?: return null
            val rawCol = match.groupValues[2].toIntOrNull() ?: return null
            return LslErrorLocation(
                line = rawLine.coerceAtLeast(1),
                col = rawCol.coerceAtLeast(1),
            )
        }
        WORD_LINE_COL_REGEX.find(errorLine)?.let { match ->
            val rawLine = match.groupValues[1].toIntOrNull() ?: return null
            val rawCol = match.groupValues[2].toIntOrNull() ?: return null
            return LslErrorLocation(
                line = rawLine.coerceAtLeast(1),
                col = rawCol.coerceAtLeast(1),
            )
        }
        WORD_LINE_ONLY_REGEX.find(errorLine)?.let { match ->
            val rawLine = match.groupValues[1].toIntOrNull() ?: return null
            return LslErrorLocation(
                line = rawLine.coerceAtLeast(1),
                col = 1,
            )
        }
        LUAU_CHUNK_LINE_COL_REGEX.find(errorLine)?.let { match ->
            val rawLine = match.groupValues[1].toIntOrNull() ?: return null
            val rawCol = match.groupValues[2].toIntOrNull() ?: 1
            return LslErrorLocation(
                line = rawLine.coerceAtLeast(1),
                col = rawCol.coerceAtLeast(1),
            )
        }
        return null
    }
}

internal val LSL_FIND_ROW_STACK_THRESHOLD_DP = 480.dp
internal val LSL_REPLACE_ROW_STACK_THRESHOLD_DP = 400.dp
internal const val LSL_SEARCH_BAR_STACK_FONT_SCALE = 1.15f

internal fun shouldStackLslFindRow(innerWidth: Dp, fontScale: Float): Boolean = innerWidth < LSL_FIND_ROW_STACK_THRESHOLD_DP || fontScale > LSL_SEARCH_BAR_STACK_FONT_SCALE

internal fun shouldStackLslReplaceRow(innerWidth: Dp, fontScale: Float): Boolean = innerWidth < LSL_REPLACE_ROW_STACK_THRESHOLD_DP || fontScale > LSL_SEARCH_BAR_STACK_FONT_SCALE

/**
 * Full-screen/adaptive LSL Script Editor IDE modal for reading, editing, syntax-highlighting,
 * resetting, toggling Running state, and saving/compiling scripts inside an in-world object.
 */
@Composable
fun LslScriptEditorDialog(
    host: ViewerHost,
    objectId: UUID,
    scriptItem: TaskInventoryItem,
    onDismiss: () -> Unit,
    canModify: Boolean = scriptItem.canModify,
    canControlScript: Boolean = canModify,
    isNewScript: Boolean = false,
) {
    LslScriptEditorDialogContent(
        host = host,
        objectId = objectId,
        itemId = scriptItem.itemId,
        assetId = scriptItem.assetId,
        ownerId = scriptItem.ownerId,
        scriptName = scriptItem.name,
        onDismiss = onDismiss,
        readOnly = !canModify,
        canControlScript = canControlScript,
        isNewScript = isNewScript,
    )
}

/**
 * Full-screen/adaptive LSL Script Editor IDE modal for reading, editing, syntax-highlighting,
 * and saving/compiling LSL scripts stored in the resident's Inventory via `UpdateScriptAgent`.
 */
@Composable
fun LslScriptEditorDialog(
    host: ViewerHost,
    inventoryItem: InventoryItem,
    onDismiss: () -> Unit,
    readOnly: Boolean = !inventoryItem.canOwnerModify || inventoryItem.isLink,
    isNewScript: Boolean = false,
) {
    LslScriptEditorDialogContent(
        host = host,
        objectId = null,
        itemId = inventoryItem.id,
        assetId = inventoryItem.assetId,
        ownerId = null,
        scriptName = inventoryItem.name,
        onDismiss = onDismiss,
        readOnly = readOnly,
        isNewScript = isNewScript,
    )
}

@Composable
private fun LslScriptEditorDialogContent(
    host: ViewerHost,
    objectId: UUID?,
    itemId: UUID,
    assetId: UUID?,
    ownerId: UUID?,
    scriptName: String,
    onDismiss: () -> Unit,
    readOnly: Boolean = false,
    canControlScript: Boolean = !readOnly,
    isNewScript: Boolean = false,
) {
    val isTaskScript = objectId != null
    val loadMode = LslScriptEditorLogic.resolveLoadMode(
        isTaskScript = isTaskScript,
        assetId = assetId,
        isNewScript = isNewScript,
        readOnly = readOnly,
    )
    val isRestrictedTaskReadOnly = loadMode == LslScriptLoadMode.TASK_RESTRICTED_READ_ONLY
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val runningMap by host.session.scriptRunningStates.collectAsState()
    val runState = if (objectId != null) runningMap[objectId to itemId] else null
    val capabilityProfile by host.session.gridCapabilityProfile.collectAsState()
    val supportsSlua = capabilityProfile.supportsSlua

    var source by rememberSaveable(itemId) { mutableStateOf("") }
    var initialSource by rememberSaveable(itemId) { mutableStateOf("") }
    var hasLoadedSource by rememberSaveable(itemId) { mutableStateOf(false) }
    var scriptTarget by rememberSaveable(itemId) {
        mutableStateOf(
            when (val t = runState?.target) {
                ScriptTarget.SLUA -> if (supportsSlua) ScriptTarget.SLUA else ScriptTarget.MONO
                null -> ScriptTarget.MONO
                else -> t
            },
        )
    }
    var running by rememberSaveable(itemId) { mutableStateOf(runState?.running ?: true) }

    var editorValue by remember(itemId) { mutableStateOf(TextFieldValue(source)) }
    val editHistory = remember(itemId) { ScriptEditHistory() }
    var historyVersion by remember(itemId) { mutableIntStateOf(0) }
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    var textLayoutResult by remember(itemId) { mutableStateOf<TextLayoutResult?>(null) }

    var showSearchToolbar by rememberSaveable(itemId) { mutableStateOf(false) }
    var showReplaceRow by rememberSaveable(itemId) { mutableStateOf(false) }
    var searchQuery by rememberSaveable(itemId) { mutableStateOf("") }
    var replaceQuery by rememberSaveable(itemId) { mutableStateOf("") }
    var matchCase by rememberSaveable(itemId) { mutableStateOf(false) }
    var activeMatchIndex by rememberSaveable(itemId) { mutableIntStateOf(0) }
    var goToLineInput by rememberSaveable(itemId) { mutableStateOf("") }

    var loading by remember(itemId) { mutableStateOf(!hasLoadedSource && !isRestrictedTaskReadOnly) }
    var saving by remember(itemId) { mutableStateOf(false) }
    var loadError by remember(itemId) { mutableStateOf<String?>(null) }
    var loadAttempt by remember(itemId) { mutableIntStateOf(0) }
    var compileErrors by remember(itemId) { mutableStateOf<List<String>>(emptyList()) }
    var statusText by remember(itemId) { mutableStateOf<String?>(null) }
    var statusIsError by remember(itemId) { mutableStateOf(false) }
    var showDiscardConfirm by remember(itemId) { mutableStateOf(false) }

    LaunchedEffect(source) {
        if (editorValue.text != source) {
            val clampedStart = editorValue.selection.start.coerceIn(0, source.length)
            val clampedEnd = editorValue.selection.end.coerceIn(clampedStart, source.length)
            editorValue = TextFieldValue(text = source, selection = TextRange(clampedStart, clampedEnd))
        }
    }

    val lineCount = remember(source) { LslScriptEditorLogic.lineCount(source) }
    val searchMatches = remember(source, searchQuery, matchCase) {
        LslScriptEditorLogic.findMatches(source, searchQuery, matchCase)
    }
    val resolvedMatchIndex = if (searchMatches.isEmpty()) -1 else activeMatchIndex.coerceIn(0, searchMatches.lastIndex)
    val canShowEditorTools = hasLoadedSource && !isRestrictedTaskReadOnly && loadError == null && !loading

    val applyEditorEdit: (TextFieldValue) -> Unit = { next ->
        if (!readOnly) {
            if (next.text != editorValue.text) {
                editHistory.record(editorValue, next)
                historyVersion += 1
            }
            editorValue = next
            if (next.text != source) {
                source = next.text
            }
        }
    }

    val performUndo: () -> Unit = {
        if (!readOnly) {
            editHistory.undo(editorValue)?.let { restored ->
                editorValue = restored
                source = restored.text
                historyVersion += 1
            }
        }
    }

    val performRedo: () -> Unit = {
        if (!readOnly) {
            editHistory.redo(editorValue)?.let { restored ->
                editorValue = restored
                source = restored.text
                historyVersion += 1
            }
        }
    }

    val scrollToOffset: (Int, Int) -> Unit = { startOffset, endOffset ->
        val safeStart = startOffset.coerceIn(0, source.length)
        val safeEnd = endOffset.coerceIn(safeStart, source.length)
        editorValue = editorValue.copy(text = source, selection = TextRange(safeStart, safeEnd))
        val _ = scope.launch {
            val layout = textLayoutResult
            if (layout != null) {
                val layoutOffset = safeStart.coerceIn(0, layout.layoutInput.text.length)
                val targetLine = layout.getLineForOffset(layoutOffset)
                val lineTop = layout.getLineTop(targetLine)
                val cursorRect = layout.getCursorRect(layoutOffset)
                vScroll.animateScrollTo((lineTop - 48f).roundToInt().coerceIn(0, vScroll.maxValue))
                hScroll.animateScrollTo((cursorRect.left - 32f).roundToInt().coerceIn(0, hScroll.maxValue))
            } else if (vScroll.maxValue > 0 && lineCount > 1) {
                val targetLineIndex = LslScriptEditorLogic.lineIndexForOffset(source, safeStart)
                val fraction = targetLineIndex.toFloat() / (lineCount - 1).toFloat()
                vScroll.animateScrollTo((fraction * vScroll.maxValue).roundToInt().coerceIn(0, vScroll.maxValue))
            }
        }
    }

    val jumpToMatch: (Int) -> Unit = { targetIndex ->
        if (targetIndex in searchMatches.indices) {
            activeMatchIndex = targetIndex
            val range = searchMatches[targetIndex]
            scrollToOffset(range.first, range.last + 1)
        }
    }

    val performGoToLine: () -> Unit = {
        val requestedLine = goToLineInput.trim().toIntOrNull()
        if (requestedLine != null) {
            val offset = LslScriptEditorLogic.lineColToOffset(source, line = requestedLine, col = 1)
            scrollToOffset(offset, offset)
        }
    }

    val isDirty = !readOnly && LslScriptEditorLogic.isDirty(
        hasLoadedSource = hasLoadedSource,
        loadError = loadError,
        source = source,
        initialSource = initialSource,
    )
    val canSave = LslScriptEditorLogic.canSave(
        saving = saving,
        loading = loading,
        loadError = loadError,
        hasLoadedSource = hasLoadedSource,
        readOnly = readOnly,
    )
    val dismissAction = LslScriptEditorLogic.dismissAction(saving = saving, isDirty = isDirty)
    val requestDismiss = {
        when (dismissAction) {
            LslEditorDismissAction.BLOCK -> Unit
            LslEditorDismissAction.CONFIRM_DISCARD -> showDiscardConfirm = true
            LslEditorDismissAction.DISMISS -> onDismiss()
        }
    }

    LaunchedEffect(runState) {
        if (runState != null) {
            running = runState.running
            scriptTarget = if (runState.target == ScriptTarget.SLUA && !supportsSlua) {
                ScriptTarget.MONO
            } else {
                runState.target
            }
        }
    }

    LaunchedEffect(supportsSlua) {
        if (!supportsSlua && scriptTarget == ScriptTarget.SLUA) {
            scriptTarget = ScriptTarget.MONO
        }
    }

    LaunchedEffect(itemId, assetId, objectId, loadMode, loadAttempt) {
        if (objectId != null) {
            val _ = runConnectedSessionAction(host.session) {
                host.session.queryScriptRunning(objectId, itemId)
            }
        }
        if (loadMode == LslScriptLoadMode.TASK_RESTRICTED_READ_ONLY) {
            hasLoadedSource = false
            loadError = null
            statusText = null
            statusIsError = false
            loading = false
            return@LaunchedEffect
        }
        if (!LslScriptEditorLogic.shouldFetchSource(hasLoadedSource = hasLoadedSource, loadAttempt = loadAttempt)) {
            loading = false
            return@LaunchedEffect
        }
        when (loadMode) {
            LslScriptLoadMode.NEW_SCRIPT_TEMPLATE -> {
                val starter = LslScriptEditorLogic.defaultSourceFor(scriptTarget)
                source = starter
                initialSource = starter
                editorValue = TextFieldValue(starter)
                editHistory.clear()
                historyVersion += 1
                hasLoadedSource = true
                loadError = null
                statusText = null
                statusIsError = false
                loading = false
            }

            LslScriptLoadMode.MISSING_ASSET_ERROR -> {
                val detail = context.getString(R.string.world_lsl_script_editor_missing_asset_error)
                hasLoadedSource = false
                loadError = detail
                statusText = context.getString(R.string.world_lsl_script_editor_download_failed, detail)
                statusIsError = true
                loading = false
            }

            LslScriptLoadMode.VIEWER_ASSET,
            LslScriptLoadMode.TASK_TRANSFER,
            -> {
                loading = true
                loadError = null
                try {
                    val text = if (loadMode == LslScriptLoadMode.TASK_TRANSFER) {
                        host.session.fetchTaskAssetText(
                            taskId = requireNotNull(objectId),
                            itemId = itemId,
                            assetType = 10,
                            ownerId = ownerId,
                            assetId = assetId,
                        )
                    } else {
                        host.session.fetchAssetText(requireNotNull(assetId), assetType = 10)
                    }
                    source = text
                    initialSource = text
                    editorValue = TextFieldValue(text)
                    editHistory.clear()
                    historyVersion += 1
                    scriptTarget = LslScriptEditorLogic.detectLikelyTarget(
                        source = text,
                        scriptName = scriptName,
                        supportsSlua = supportsSlua,
                        fallback = scriptTarget,
                    )
                    hasLoadedSource = true
                    loadError = null
                    statusText = null
                    statusIsError = false
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Exception) {
                    val detail = err.message?.takeIf { it.isNotBlank() }
                        ?: context.getString(R.string.world_lsl_script_editor_load_error_fallback)
                    hasLoadedSource = false
                    loadError = detail
                    statusText = context.getString(R.string.world_lsl_script_editor_download_failed, detail)
                    statusIsError = true
                } finally {
                    loading = false
                }
            }

            LslScriptLoadMode.TASK_RESTRICTED_READ_ONLY -> {
                loading = false
            }
        }
    }

    val activeHighlightRanges = if (showSearchToolbar) searchMatches else emptyList()
    val syntaxCache = remember { LslSyntaxSpanCache() }
    val lslTransformation = remember(
        scriptTarget.language,
        cs.primary,
        cs.onPrimary,
        cs.secondary,
        cs.tertiary,
        cs.secondaryContainer,
        cs.onSecondaryContainer,
        lp.ok,
        lp.mutedOnSurface,
        activeHighlightRanges,
        resolvedMatchIndex,
        syntaxCache,
    ) {
        LslSyntaxTransformation.fromTheme(
            colorScheme = cs,
            linkpointColors = lp,
            language = scriptTarget.language,
            matchRanges = activeHighlightRanges,
            activeMatchIndex = resolvedMatchIndex,
            syntaxCache = syntaxCache,
        )
    }

    val vmLabel = when (scriptTarget) {
        ScriptTarget.MONO -> stringResource(R.string.world_lsl_script_editor_mono)
        ScriptTarget.LSL2 -> stringResource(R.string.world_lsl_script_editor_lsl2)
        ScriptTarget.SLUA -> stringResource(R.string.world_lsl_script_editor_slua)
    }
    val activeLanguageLabel = when (scriptTarget) {
        ScriptTarget.MONO -> stringResource(R.string.world_lsl_script_editor_lang_mono)
        ScriptTarget.LSL2 -> stringResource(R.string.world_lsl_script_editor_lang_lsl2)
        ScriptTarget.SLUA -> stringResource(R.string.world_lsl_script_editor_lang_slua)
    }
    val selectScriptTarget: (ScriptTarget) -> Unit = { nextTarget ->
        if (nextTarget != ScriptTarget.SLUA || supportsSlua) {
            val previousLanguage = scriptTarget.language
            scriptTarget = nextTarget
            if (previousLanguage != nextTarget.language &&
                !isDirty &&
                LslScriptEditorLogic.isStarterTemplate(source)
            ) {
                val starter = LslScriptEditorLogic.defaultSourceFor(nextTarget)
                source = starter
                initialSource = starter
                editorValue = TextFieldValue(starter)
                editHistory.clear()
                historyVersion += 1
            }
        }
    }
    val scriptStatusLabel = if (isTaskScript) {
        if (running) {
            stringResource(R.string.world_lsl_script_editor_status_running, vmLabel)
        } else {
            stringResource(R.string.world_lsl_script_editor_status_stopped, vmLabel)
        }
    } else {
        stringResource(R.string.world_lsl_script_editor_status_inventory, vmLabel)
    }

    ThemedDialog(
        title = scriptName,
        subtitle = scriptStatusLabel,
        onDismissRequest = requestDismiss,
        canDismiss = dismissAction == LslEditorDismissAction.DISMISS,
        onDismissBlocked = {
            if (dismissAction == LslEditorDismissAction.CONFIRM_DISCARD) {
                showDiscardConfirm = true
            }
        },
        accentColor = if (!isTaskScript || running) cs.primary else cs.error,
        widthFraction = 0.96f,
        maxWidth = 920.dp,
        maxHeight = Dp.Unspecified,
        fillMaxHeight = true,
        scrollableBody = false,
        closeTestTag = "lsl_close_button",
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
        headerActions = {
            if (readOnly) {
                Text(
                    text = stringResource(R.string.world_lsl_script_editor_read_only_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier.testTag("lsl_read_only_badge"),
                )
            }
            if (isDirty) {
                Text(
                    text = stringResource(R.string.world_lsl_script_editor_unsaved_changes),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.tertiary,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier.testTag("lsl_unsaved_indicator"),
                )
            }
            if (objectId != null) {
                ThemedChip(
                    selected = running,
                    enabled = isConnected && canControlScript,
                    onClick = {
                        if (!canControlScript) return@ThemedChip
                        val next = !running
                        try {
                            if (runConnectedSessionAction(
                                    session = host.session,
                                    disconnectedMessage = disconnectedMsg,
                                    onDisconnected = {
                                        statusText = it
                                        statusIsError = true
                                    },
                                ) {
                                    host.session.setScriptRunning(objectId, itemId, next)
                                }
                            ) {
                                running = next
                            }
                        } catch (e: IllegalArgumentException) {
                            statusText = e.message?.takeIf { it.isNotBlank() }
                                ?: context.getString(R.string.world_build_studio_features_read_only)
                            statusIsError = true
                        }
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (running) Icons.Filled.PlayArrow else Icons.Filled.Stop,
                            contentDescription = if (running) {
                                stringResource(R.string.world_lsl_script_editor_running)
                            } else {
                                stringResource(R.string.world_lsl_script_editor_stopped)
                            },
                        )
                    },
                    label = {
                        Text(
                            if (running) {
                                stringResource(R.string.world_lsl_script_editor_running)
                            } else {
                                stringResource(R.string.world_lsl_script_editor_stopped)
                            },
                        )
                    },
                    modifier = Modifier.testTag("lsl_running_toggle"),
                )
            }
            if (!readOnly) {
                ScriptTargetSelectorChip(
                    scriptTarget = scriptTarget,
                    vmLabel = vmLabel,
                    supportsSlua = supportsSlua,
                    onSelectTarget = selectScriptTarget,
                )
            }
        },
    ) {
        Column(Modifier.fillMaxSize().imePadding()) {
            if (!isConnected) {
                SimulatorReconnectingBanner(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    testTag = "lsl_reconnecting_banner",
                )
            }

            // Persistent language label strip (WCAG 2.2 SC 3.3.2) + Undo/Redo/Snippets/Find toolbar
            val canUndo = remember(historyVersion) { editHistory.canUndo }
            val canRedo = remember(historyVersion) { editHistory.canRedo }
            val availableSnippets = remember(scriptTarget.language) {
                LslScriptEditorLogic.snippetsFor(scriptTarget.language)
            }
            ScriptEditorToolbar(
                activeLanguageLabel = activeLanguageLabel,
                canShowEditorTools = canShowEditorTools,
                readOnly = readOnly,
                canUndo = canUndo,
                canRedo = canRedo,
                availableSnippets = availableSnippets,
                showSearchToolbar = showSearchToolbar,
                onUndo = performUndo,
                onRedo = performRedo,
                onInsertSnippet = { snippet ->
                    applyEditorEdit(LslScriptEditorLogic.insertAtCursor(editorValue, snippet.body))
                },
                onToggleSearch = { showSearchToolbar = !showSearchToolbar },
            )

            AnimatedVisibility(visible = showSearchToolbar && canShowEditorTools) {
                LslSearchAndReplaceToolbar(
                    host = host,
                    readOnly = readOnly,
                    searchQuery = searchQuery,
                    onSearchQueryChange = { next ->
                        searchQuery = next
                        activeMatchIndex = 0
                        val nextMatches = LslScriptEditorLogic.findMatches(source, next, matchCase)
                        if (nextMatches.isNotEmpty()) {
                            val first = nextMatches.first()
                            scrollToOffset(first.first, first.last + 1)
                        }
                    },
                    matchCase = matchCase,
                    onToggleMatchCase = {
                        matchCase = !matchCase
                        activeMatchIndex = 0
                    },
                    resolvedMatchIndex = resolvedMatchIndex,
                    matchCount = searchMatches.size,
                    onPrevMatch = {
                        val prevIdx = LslScriptEditorLogic.stepMatchIndex(
                            currentIndex = resolvedMatchIndex,
                            matchCount = searchMatches.size,
                            delta = -1,
                        )
                        jumpToMatch(prevIdx)
                    },
                    onNextMatch = {
                        val nextIdx = LslScriptEditorLogic.stepMatchIndex(
                            currentIndex = resolvedMatchIndex,
                            matchCount = searchMatches.size,
                            delta = 1,
                        )
                        jumpToMatch(nextIdx)
                    },
                    showReplaceRow = showReplaceRow,
                    onToggleReplaceRow = { showReplaceRow = !showReplaceRow },
                    onCloseSearch = { showSearchToolbar = false },
                    replaceQuery = replaceQuery,
                    onReplaceQueryChange = { replaceQuery = it },
                    onReplaceCurrent = {
                        val result = LslScriptEditorLogic.replaceMatch(
                            source = source,
                            matches = searchMatches,
                            activeIndex = resolvedMatchIndex,
                            replacement = replaceQuery,
                        )
                        if (result.replacedCount > 0) {
                            val remaining = LslScriptEditorLogic.findMatches(result.text, searchQuery, matchCase)
                            val nextIdx = if (remaining.isEmpty()) 0 else resolvedMatchIndex.coerceIn(0, remaining.lastIndex)
                            activeMatchIndex = nextIdx
                            applyEditorEdit(
                                TextFieldValue(
                                    text = result.text,
                                    selection = TextRange(result.cursorOffset.coerceIn(0, result.text.length)),
                                ),
                            )
                        }
                    },
                    onReplaceAll = {
                        val result = LslScriptEditorLogic.replaceAll(
                            source = source,
                            query = searchQuery,
                            replacement = replaceQuery,
                            matchCase = matchCase,
                        )
                        if (result.replacedCount > 0) {
                            activeMatchIndex = 0
                            applyEditorEdit(
                                TextFieldValue(
                                    text = result.text,
                                    selection = TextRange(result.cursorOffset.coerceIn(0, result.text.length)),
                                ),
                            )
                        }
                    },
                    goToLineInput = goToLineInput,
                    onGoToLineInputChange = { raw ->
                        goToLineInput = raw.filter(Char::isDigit).take(7)
                    },
                    onGoToLine = performGoToLine,
                )
            }

            // Code editor body with tabular line numbers or non-destructive load recovery
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(cs.surfaceContainerLowest),
            ) {
                val currentLoadError = loadError
                when {
                    isRestrictedTaskReadOnly -> {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .widthIn(max = 340.dp)
                                .padding(horizontal = 24.dp, vertical = 16.dp)
                                .testTag("lsl_read_only_state"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(LocalLinkpointLook.current.badgeShape)
                                    .background(cs.surfaceContainerHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Lock,
                                    contentDescription = null,
                                    tint = cs.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.height(16.dp))
                            Text(
                                text = stringResource(R.string.world_lsl_script_editor_read_only_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = cs.onSurface,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.world_lsl_script_editor_read_only_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }

                    loading -> {
                        LinkpointLoadingState(
                            label = stringResource(R.string.world_lsl_script_editor_loading),
                            layout = LinkpointLoadingLayout.Block,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }

                    currentLoadError != null -> {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .widthIn(max = 320.dp)
                                .padding(horizontal = 24.dp, vertical = 16.dp)
                                .testTag("lsl_load_error_state"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(LocalLinkpointLook.current.badgeShape)
                                    .background(cs.subtleContainerTint(ContainerTone.ERROR)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Warning,
                                    contentDescription = null,
                                    tint = cs.error,
                                )
                            }
                            Spacer(Modifier.height(16.dp))
                            Text(
                                text = stringResource(R.string.world_lsl_script_editor_load_error_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = cs.onSurface,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = stringResource(
                                    R.string.world_lsl_script_editor_load_error_body,
                                    currentLoadError.trimEnd('.'),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(20.dp))
                            ThemedButton(
                                onClick = {
                                    loadError = null
                                    statusText = null
                                    statusIsError = false
                                    loading = true
                                    loadAttempt += 1
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("lsl_retry_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 6.dp),
                                )
                                Text(stringResource(R.string.world_lsl_script_editor_retry))
                            }
                        }
                    }

                    else -> {
                        val lineNumbersText = remember(lineCount) {
                            (1..lineCount).joinToString("\n")
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(vScroll)
                                .padding(vertical = 8.dp),
                        ) {
                            Text(
                                text = lineNumbersText,
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    fontFeatureSettings = "tnum",
                                    color = lp.mutedOnSurface,
                                ),
                                modifier = Modifier
                                    .width(44.dp)
                                    .padding(horizontal = 8.dp),
                            )
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .fillMaxHeight()
                                    .background(cs.outlineVariant.copy(alpha = 0.4f)),
                            )
                            val lslSourceCd = stringResource(R.string.world_lsl_source_code_cd)
                            BasicTextField(
                                value = editorValue,
                                onValueChange = { next ->
                                    if (!readOnly) {
                                        applyEditorEdit(next)
                                    } else {
                                        editorValue = next.copy(text = source)
                                    }
                                },
                                readOnly = readOnly,
                                onTextLayout = { textLayoutResult = it },
                                textStyle = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    color = cs.onSurface,
                                ),
                                cursorBrush = SolidColor(cs.primary),
                                visualTransformation = lslTransformation,
                                modifier = Modifier
                                    .weight(1f)
                                    .horizontalScroll(hScroll)
                                    .padding(horizontal = 10.dp)
                                    .worldTextInputFocus(host.worldInput)
                                    .semantics {
                                        contentDescription = lslSourceCd
                                    }
                                    .testTag("lsl_source_input"),
                            )
                        }
                    }
                }
            }

            // IME-docked symbol & indentation accessory bar (non-focus-stealing quick taps)
            if (canShowEditorTools && !readOnly) {
                ScriptSymbolAccessoryBar(
                    onIndent = { applyEditorEdit(LslScriptEditorLogic.indentSelection(editorValue)) },
                    onOutdent = { applyEditorEdit(LslScriptEditorLogic.outdentSelection(editorValue)) },
                    onInsertSymbol = { symbol ->
                        applyEditorEdit(LslScriptEditorLogic.insertAtCursor(editorValue, symbol))
                    },
                )
            }

            if (compileErrors.isNotEmpty() || !statusText.isNullOrBlank()) {
                val hasErrorStatus = statusIsError || compileErrors.isNotEmpty()
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 160.dp)
                        .verticalScroll(rememberScrollState())
                        .background(
                            if (hasErrorStatus) cs.errorContainer.copy(alpha = 0.4f) else cs.surfaceContainerLow, // guardrail-allow-container-alpha: legacy LSL error banner verified by LslScriptEditorLogicTest
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .linkpointPoliteStatus()
                        .testTag("lsl_status_banner"),
                ) {
                    statusText?.let { status ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (hasErrorStatus) {
                                Icon(
                                    imageVector = Icons.Filled.ErrorOutline,
                                    contentDescription = null,
                                    tint = cs.error,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Text(
                                text = status,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (hasErrorStatus) cs.error else cs.primary,
                            )
                        }
                    }
                    compileErrors.forEachIndexed { index, err ->
                        val parsedLocation = remember(err) {
                            LslScriptEditorLogic.parseCompileErrorLocation(err)
                        }
                        if (parsedLocation != null) {
                            val jumpLabel = stringResource(
                                R.string.world_lsl_script_editor_jump_to_error_action,
                                parsedLocation.line,
                                parsedLocation.col,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(MaterialTheme.shapes.small)
                                    .audioClickable(
                                        role = Role.Button,
                                        onClickLabel = jumpLabel,
                                    ) {
                                        val offset = LslScriptEditorLogic.lineColToOffset(
                                            source = source,
                                            line = parsedLocation.line,
                                            col = parsedLocation.col,
                                        )
                                        scrollToOffset(offset, offset)
                                    }
                                    .padding(horizontal = 4.dp, vertical = 6.dp)
                                    .testTag("lsl_compile_error_row_$index"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = err,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = cs.error,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = null,
                                    tint = cs.error.copy(alpha = 0.8f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = cs.error,
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
            ThemedFlowActionRow(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                if (objectId != null) {
                    ThemedButton(
                        enabled = isConnected && canControlScript,
                        onClick = {
                            if (!canControlScript) return@ThemedButton
                            try {
                                if (runConnectedSessionAction(
                                        session = host.session,
                                        disconnectedMessage = disconnectedMsg,
                                        onDisconnected = {
                                            statusText = it
                                            statusIsError = true
                                        },
                                    ) {
                                        host.session.resetScript(objectId, itemId)
                                    }
                                ) {
                                    statusText = context.getString(R.string.world_lsl_script_editor_status_reset_sent)
                                    statusIsError = false
                                }
                            } catch (e: IllegalArgumentException) {
                                statusText = e.message?.takeIf { it.isNotBlank() }
                                    ?: context.getString(R.string.world_build_studio_features_read_only)
                                statusIsError = true
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("lsl_reset_button"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
                        Text(stringResource(R.string.world_lsl_script_editor_reset))
                    }
                }
                if (readOnly) {
                    ThemedButton(
                        onClick = requestDismiss,
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.world_lsl_script_editor_close))
                    }
                } else {
                    ThemedButton(
                        enabled = isConnected && canSave,
                        onClick = {
                            if (!host.session.isConnected()) {
                                statusText = disconnectedMsg
                                statusIsError = true
                                return@ThemedButton
                            }
                            saving = true
                            compileErrors = emptyList()
                            statusText = context.getString(R.string.world_lsl_script_editor_status_compiling)
                            statusIsError = false
                            scope.launch {
                                try {
                                    val res = if (objectId != null) {
                                        host.session.saveTaskScript(
                                            taskId = objectId,
                                            itemId = itemId,
                                            source = source,
                                            target = scriptTarget,
                                            running = running,
                                        )
                                    } else {
                                        host.session.saveAgentScript(
                                            itemId = itemId,
                                            source = source,
                                            target = scriptTarget,
                                        )
                                    }
                                    compileErrors = res.errors
                                    if (res.compiled) {
                                        initialSource = source
                                        statusIsError = false
                                        statusText = when {
                                            isTaskScript && res.running ->
                                                context.getString(R.string.world_lsl_script_editor_status_compiled_running)

                                            isTaskScript ->
                                                context.getString(R.string.world_lsl_script_editor_status_compiled_stopped)

                                            else ->
                                                context.getString(R.string.world_lsl_script_editor_status_compiled_inventory)
                                        }
                                    } else {
                                        statusIsError = true
                                        statusText = context.resources.getQuantityString(
                                            R.plurals.world_lsl_script_editor_status_compile_failed,
                                            res.errors.size,
                                            res.errors.size,
                                        )
                                    }
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (err: Exception) {
                                    statusIsError = true
                                    statusText = if (err is IllegalStateException) {
                                        disconnectedMsg
                                    } else {
                                        err.message?.takeIf { it.isNotBlank() }
                                            ?: context.getString(R.string.world_lsl_script_editor_status_save_failed)
                                    }
                                } finally {
                                    saving = false
                                }
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("lsl_save_compile_button"),
                    ) {
                        Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
                        Text(
                            if (saving) {
                                stringResource(R.string.world_lsl_script_editor_saving)
                            } else {
                                stringResource(R.string.world_lsl_script_editor_save_compile)
                            },
                        )
                    }
                }
            }
        }
    }

    if (showDiscardConfirm) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.world_lsl_script_editor_discard_title),
            message = stringResource(R.string.world_lsl_script_editor_discard_body, scriptName),
            confirmLabel = stringResource(R.string.world_lsl_script_editor_discard_confirm),
            dismissLabel = stringResource(R.string.world_lsl_script_editor_discard_keep),
            onConfirm = {
                showDiscardConfirm = false
                onDismiss()
            },
            onDismiss = { showDiscardConfirm = false },
            confirmTestTag = "lsl_discard_confirm",
            dismissTestTag = "lsl_discard_cancel",
        )
    }
}

@Composable
private fun ScriptTargetSelectorChip(
    scriptTarget: ScriptTarget,
    vmLabel: String,
    supportsSlua: Boolean,
    onSelectTarget: (ScriptTarget) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    val targetSelectorCd = stringResource(R.string.world_lsl_script_editor_target_selector_cd, vmLabel)
    Box {
        ThemedChip(
            selected = scriptTarget == ScriptTarget.SLUA || scriptTarget == ScriptTarget.MONO,
            onClick = { expanded = true },
            label = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(vmLabel)
                    Icon(
                        imageVector = Icons.Filled.ArrowDropDown,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
            },
            modifier = Modifier
                .semantics { contentDescription = targetSelectorCd }
                .testTag("lsl_target_selector"),
        )
        ThemedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.testTag("lsl_target_menu"),
        ) {
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.world_lsl_script_editor_target_mono)) },
                onClick = {
                    expanded = false
                    onSelectTarget(ScriptTarget.MONO)
                },
                selected = scriptTarget == ScriptTarget.MONO,
                modifier = Modifier.testTag("lsl_target_mono"),
            )
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.world_lsl_script_editor_target_lsl2)) },
                onClick = {
                    expanded = false
                    onSelectTarget(ScriptTarget.LSL2)
                },
                selected = scriptTarget == ScriptTarget.LSL2,
                modifier = Modifier.testTag("lsl_target_lsl2"),
            )
            ThemedDropdownMenuItem(
                text = {
                    Column {
                        Text(stringResource(R.string.world_lsl_script_editor_target_slua))
                        if (!supportsSlua) {
                            Text(
                                text = stringResource(R.string.world_lsl_script_editor_slua_unavailable),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.testTag("lsl_target_slua_unavailable"),
                            )
                        }
                    }
                },
                enabled = supportsSlua,
                selected = scriptTarget == ScriptTarget.SLUA,
                onClick = {
                    expanded = false
                    onSelectTarget(ScriptTarget.SLUA)
                },
                modifier = Modifier.testTag("lsl_target_slua"),
            )
        }
    }
}

@Composable
private fun LslSearchAndReplaceToolbar(
    host: ViewerHost,
    readOnly: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    matchCase: Boolean,
    onToggleMatchCase: () -> Unit,
    resolvedMatchIndex: Int,
    matchCount: Int,
    onPrevMatch: () -> Unit,
    onNextMatch: () -> Unit,
    showReplaceRow: Boolean,
    onToggleReplaceRow: () -> Unit,
    onCloseSearch: () -> Unit,
    replaceQuery: String,
    onReplaceQueryChange: (String) -> Unit,
    onReplaceCurrent: () -> Unit,
    onReplaceAll: () -> Unit,
    goToLineInput: String,
    onGoToLineInputChange: (String) -> Unit,
    onGoToLine: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .background(cs.surfaceContainerLow)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag("lsl_search_toolbar"),
    ) {
        val fontScale = LocalDensity.current.fontScale
        val stackFindRow = shouldStackLslFindRow(innerWidth = maxWidth, fontScale = fontScale)
        val stackReplaceRow = shouldStackLslReplaceRow(innerWidth = maxWidth, fontScale = fontScale)

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            LslFindSection(
                host = host,
                stackRow = stackFindRow,
                readOnly = readOnly,
                searchQuery = searchQuery,
                onSearchQueryChange = onSearchQueryChange,
                matchCase = matchCase,
                onToggleMatchCase = onToggleMatchCase,
                resolvedMatchIndex = resolvedMatchIndex,
                matchCount = matchCount,
                onPrevMatch = onPrevMatch,
                onNextMatch = onNextMatch,
                showReplaceRow = showReplaceRow,
                onToggleReplaceRow = onToggleReplaceRow,
                onCloseSearch = onCloseSearch,
            )

            AnimatedVisibility(visible = showReplaceRow && !readOnly) {
                LslReplaceSection(
                    host = host,
                    stackRow = stackReplaceRow,
                    replaceQuery = replaceQuery,
                    onReplaceQueryChange = onReplaceQueryChange,
                    hasMatches = matchCount > 0,
                    onReplaceCurrent = onReplaceCurrent,
                    onReplaceAll = onReplaceAll,
                )
            }

            // Go-to-Line row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ThemedTextField(
                    value = goToLineInput,
                    onValueChange = onGoToLineInputChange,
                    singleLine = true,
                    accessibilityLabel = stringResource(R.string.world_lsl_script_editor_goto_line_placeholder),
                    placeholder = {
                        Text(
                            text = stringResource(R.string.world_lsl_script_editor_goto_line_placeholder),
                            maxLines = 1,
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Go,
                    ),
                    keyboardActions = KeyboardActions(onGo = { onGoToLine() }),
                    modifier = Modifier
                        .widthIn(min = 104.dp, max = 148.dp)
                        .worldTextInputFocus(host.worldInput)
                        .testTag("lsl_goto_line_input"),
                )
                ThemedButton(
                    enabled = goToLineInput.isNotBlank(),
                    onClick = onGoToLine,
                    variant = ThemedButtonVariant.OUTLINED,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("lsl_goto_line_button"),
                ) {
                    Text(stringResource(R.string.world_lsl_script_editor_goto_action))
                }
            }
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LslFindSection(
    host: ViewerHost,
    stackRow: Boolean,
    readOnly: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    matchCase: Boolean,
    onToggleMatchCase: () -> Unit,
    resolvedMatchIndex: Int,
    matchCount: Int,
    onPrevMatch: () -> Unit,
    onNextMatch: () -> Unit,
    showReplaceRow: Boolean,
    onToggleReplaceRow: () -> Unit,
    onCloseSearch: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val hasMatches = matchCount > 0

    val findInput: @Composable (Modifier) -> Unit = { inputModifier ->
        ThemedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            singleLine = true,
            accessibilityLabel = stringResource(R.string.world_lsl_script_editor_find_placeholder),
            placeholder = {
                Text(
                    text = stringResource(R.string.world_lsl_script_editor_find_placeholder),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onNextMatch() }),
            modifier = inputModifier
                .worldTextInputFocus(host.worldInput)
                .testTag("lsl_find_input"),
        )
    }

    val findActions: @Composable () -> Unit = {
        ThemedChip(
            selected = matchCase,
            onClick = onToggleMatchCase,
            label = {
                Text(
                    text = stringResource(R.string.world_lsl_script_editor_match_case_short),
                    maxLines = 1,
                )
            },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .semantics {
                    contentDescription = context.getString(R.string.world_lsl_script_editor_match_case)
                }
                .testTag("lsl_match_case_toggle"),
        )
        Text(
            text = LslScriptEditorLogic.formatMatchCounter(resolvedMatchIndex, matchCount),
            style = MaterialTheme.typography.labelMedium.copy(
                fontFamily = FontFamily.Monospace,
                fontFeatureSettings = "tnum",
            ),
            color = cs.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .testTag("lsl_match_counter"),
        )
        ThemedIconButton(
            enabled = hasMatches,
            onClick = onPrevMatch,
            modifier = Modifier.testTag("lsl_find_prev_button"),
        ) {
            Icon(
                imageVector = Icons.Filled.KeyboardArrowUp,
                contentDescription = stringResource(R.string.world_lsl_script_editor_find_prev),
            )
        }
        ThemedIconButton(
            enabled = hasMatches,
            onClick = onNextMatch,
            modifier = Modifier.testTag("lsl_find_next_button"),
        ) {
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = stringResource(R.string.world_lsl_script_editor_find_next),
            )
        }
        if (!readOnly) {
            if (showReplaceRow) {
                ThemedFilledTonalIconButton(
                    onClick = onToggleReplaceRow,
                    modifier = Modifier.testTag("lsl_replace_toggle_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.FindReplace,
                        contentDescription = stringResource(R.string.world_lsl_script_editor_replace_toggle),
                    )
                }
            } else {
                ThemedIconButton(
                    onClick = onToggleReplaceRow,
                    modifier = Modifier.testTag("lsl_replace_toggle_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.FindReplace,
                        contentDescription = stringResource(R.string.world_lsl_script_editor_replace_toggle),
                    )
                }
            }
        }
        ThemedIconButton(
            onClick = onCloseSearch,
            modifier = Modifier.testTag("lsl_search_close_button"),
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(R.string.world_lsl_script_editor_close_search),
            )
        }
    }

    if (stackRow) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            findInput(Modifier.fillMaxWidth())
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                findActions()
            }
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            findInput(Modifier.weight(1f))
            findActions()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LslReplaceSection(
    host: ViewerHost,
    stackRow: Boolean,
    replaceQuery: String,
    onReplaceQueryChange: (String) -> Unit,
    hasMatches: Boolean,
    onReplaceCurrent: () -> Unit,
    onReplaceAll: () -> Unit,
) {
    val replaceInput: @Composable (Modifier) -> Unit = { inputModifier ->
        ThemedTextField(
            value = replaceQuery,
            onValueChange = onReplaceQueryChange,
            singleLine = true,
            accessibilityLabel = stringResource(R.string.world_lsl_script_editor_replace_placeholder),
            placeholder = {
                Text(
                    text = stringResource(R.string.world_lsl_script_editor_replace_placeholder),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            modifier = inputModifier
                .worldTextInputFocus(host.worldInput)
                .testTag("lsl_replace_input"),
        )
    }

    val replaceActions: @Composable () -> Unit = {
        ThemedButton(
            enabled = hasMatches,
            onClick = onReplaceCurrent,
            variant = ThemedButtonVariant.OUTLINED,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("lsl_replace_button"),
        ) {
            Text(stringResource(R.string.world_lsl_script_editor_replace_action))
        }
        ThemedButton(
            enabled = hasMatches,
            onClick = onReplaceAll,
            variant = ThemedButtonVariant.TONAL,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("lsl_replace_all_button"),
        ) {
            Text(stringResource(R.string.world_lsl_script_editor_replace_all_action))
        }
    }

    if (stackRow) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("lsl_replace_row"),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            replaceInput(Modifier.fillMaxWidth())
            ThemedFlowActionRow(
                horizontalSpacing = 6.dp,
                verticalSpacing = 6.dp,
            ) {
                replaceActions()
            }
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("lsl_replace_row"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            replaceInput(Modifier.weight(1f))
            replaceActions()
        }
    }
}

@Composable
private fun ScriptEditorToolbar(
    activeLanguageLabel: String,
    canShowEditorTools: Boolean,
    readOnly: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    availableSnippets: List<ScriptSnippet>,
    showSearchToolbar: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onInsertSnippet: (ScriptSnippet) -> Unit,
    onToggleSearch: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var showSnippetMenu by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(cs.surfaceContainerLow)
            .padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = activeLanguageLabel,
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier
                .padding(vertical = 4.dp)
                .testTag("lsl_source_label"),
        )
        if (canShowEditorTools) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (!readOnly) {
                    ThemedIconButton(
                        enabled = canUndo,
                        onClick = onUndo,
                        modifier = Modifier.testTag("lsl_undo_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Undo,
                            contentDescription = stringResource(R.string.world_lsl_script_editor_undo),
                        )
                    }
                    ThemedIconButton(
                        enabled = canRedo,
                        onClick = onRedo,
                        modifier = Modifier.testTag("lsl_redo_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Redo,
                            contentDescription = stringResource(R.string.world_lsl_script_editor_redo),
                        )
                    }
                    Box {
                        ThemedIconButton(
                            onClick = { showSnippetMenu = true },
                            modifier = Modifier.testTag("lsl_snippet_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Code,
                                contentDescription = stringResource(R.string.world_lsl_script_editor_snippets),
                            )
                        }
                        ThemedDropdownMenu(
                            expanded = showSnippetMenu,
                            onDismissRequest = { showSnippetMenu = false },
                            modifier = Modifier.testTag("lsl_snippet_menu"),
                        ) {
                            availableSnippets.forEach { snippet ->
                                ThemedDropdownMenuItem(
                                    text = {
                                        Text(
                                            text = snippet.label,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                            ),
                                        )
                                    },
                                    onClick = {
                                        showSnippetMenu = false
                                        onInsertSnippet(snippet)
                                    },
                                    modifier = Modifier.testTag("lsl_snippet_${snippet.id}"),
                                )
                            }
                        }
                    }
                }
                if (showSearchToolbar) {
                    ThemedFilledTonalIconButton(
                        onClick = onToggleSearch,
                        modifier = Modifier.testTag("lsl_search_toggle_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = stringResource(R.string.world_lsl_script_editor_find_toggle),
                        )
                    }
                } else {
                    ThemedIconButton(
                        onClick = onToggleSearch,
                        modifier = Modifier.testTag("lsl_search_toggle_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = stringResource(R.string.world_lsl_script_editor_find_toggle),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ScriptSymbolAccessoryBar(
    onIndent: () -> Unit,
    onOutdent: () -> Unit,
    onInsertSymbol: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
    val indentCd = stringResource(R.string.world_lsl_script_editor_indent)
    val outdentCd = stringResource(R.string.world_lsl_script_editor_outdent)
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .background(cs.surfaceContainerLow)
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .testTag("lsl_symbol_bar"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item(key = "indent") {
            SymbolAccessoryKey(
                label = "⇥",
                contentDesc = indentCd,
                testTag = "lsl_indent_button",
                onClick = onIndent,
            )
        }
        item(key = "outdent") {
            SymbolAccessoryKey(
                label = "⇤",
                contentDesc = outdentCd,
                testTag = "lsl_outdent_button",
                onClick = onOutdent,
            )
        }
        items(items = LslScriptEditorLogic.SYMBOL_BAR_KEYS, key = { it }) { symbol ->
            val insertCd = stringResource(R.string.world_lsl_script_editor_symbol_insert_cd, symbol)
            SymbolAccessoryKey(
                label = symbol,
                contentDesc = insertCd,
                testTag = "lsl_symbol_key_$symbol",
                onClick = { onInsertSymbol(symbol) },
            )
        }
    }
}

@Composable
private fun SymbolAccessoryKey(
    label: String,
    contentDesc: String,
    testTag: String,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        color = cs.surfaceContainerHigh,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .audioClickable(
                role = Role.Button,
                onClickLabel = contentDesc,
                onClick = onClick,
            )
            .semantics { contentDescription = contentDesc }
            .testTag(testTag),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = cs.onSurface,
                maxLines = 1,
            )
        }
    }
}

internal class LslSyntaxSpanCache {
    private var cachedLanguage: ScriptLanguage? = null
    private var cachedText: String? = null
    private var cachedKeywordColor: Color = Color.Unspecified
    private var cachedEventColor: Color = Color.Unspecified
    private var cachedBuiltinColor: Color = Color.Unspecified
    private var cachedStringColor: Color = Color.Unspecified
    private var cachedCommentColor: Color = Color.Unspecified
    private var cachedSpans: List<AnnotatedString.Range<SpanStyle>> = emptyList()

    internal var lexCount: Int = 0
        private set

    fun getOrLex(
        language: ScriptLanguage = ScriptLanguage.LSL,
        raw: String,
        keywordColor: Color,
        eventColor: Color,
        builtinColor: Color,
        stringColor: Color,
        commentColor: Color,
        keywordStyle: SpanStyle,
        eventStyle: SpanStyle,
        builtinStyle: SpanStyle,
        stringStyle: SpanStyle,
        commentStyle: SpanStyle,
    ): List<AnnotatedString.Range<SpanStyle>> {
        if (cachedLanguage == language &&
            cachedText == raw &&
            cachedKeywordColor == keywordColor &&
            cachedEventColor == eventColor &&
            cachedBuiltinColor == builtinColor &&
            cachedStringColor == stringColor &&
            cachedCommentColor == commentColor
        ) {
            return cachedSpans
        }
        lexCount++
        val spans = LslSyntaxTransformation.lexSyntaxSpans(
            language = language,
            raw = raw,
            keywordStyle = keywordStyle,
            eventStyle = eventStyle,
            builtinStyle = builtinStyle,
            stringStyle = stringStyle,
            commentStyle = commentStyle,
        )
        cachedLanguage = language
        cachedText = raw
        cachedKeywordColor = keywordColor
        cachedEventColor = eventColor
        cachedBuiltinColor = builtinColor
        cachedStringColor = stringColor
        cachedCommentColor = commentColor
        cachedSpans = spans
        return spans
    }
}

internal class LslSyntaxTransformation(
    private val language: ScriptLanguage = ScriptLanguage.LSL,
    internal val keywordColor: Color,
    internal val eventColor: Color,
    internal val builtinColor: Color,
    internal val stringColor: Color,
    internal val commentColor: Color,
    private val matchRanges: List<IntRange> = emptyList(),
    private val activeMatchIndex: Int = -1,
    internal val matchHighlightColor: Color = Color.Unspecified,
    internal val activeMatchHighlightColor: Color = Color.Unspecified,
    internal val matchTextColor: Color = Color.Unspecified,
    internal val activeMatchTextColor: Color = Color.Unspecified,
    private val syntaxCache: LslSyntaxSpanCache = LslSyntaxSpanCache(),
) : VisualTransformation {
    private val commentStyle = SpanStyle(color = commentColor)
    private val stringStyle = SpanStyle(color = stringColor)
    private val keywordStyle = SpanStyle(color = keywordColor, fontWeight = FontWeight.SemiBold)
    private val eventStyle = SpanStyle(color = eventColor, fontWeight = FontWeight.SemiBold)
    private val builtinStyle = SpanStyle(color = builtinColor)
    private val matchHighlightStyle = if (matchHighlightColor != Color.Unspecified) {
        SpanStyle(color = matchTextColor, background = matchHighlightColor)
    } else {
        null
    }
    private val activeMatchHighlightStyle = if (activeMatchHighlightColor != Color.Unspecified) {
        SpanStyle(color = activeMatchTextColor, background = activeMatchHighlightColor)
    } else {
        null
    }

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val baseSpans = syntaxCache.getOrLex(
            language = language,
            raw = raw,
            keywordColor = keywordColor,
            eventColor = eventColor,
            builtinColor = builtinColor,
            stringColor = stringColor,
            commentColor = commentColor,
            keywordStyle = keywordStyle,
            eventStyle = eventStyle,
            builtinStyle = builtinStyle,
            stringStyle = stringStyle,
            commentStyle = commentStyle,
        )
        if (matchRanges.isEmpty() || (matchHighlightStyle == null && activeMatchHighlightStyle == null)) {
            return TransformedText(
                AnnotatedString(text = raw, spanStyles = baseSpans),
                OffsetMapping.Identity,
            )
        }
        val allSpans = ArrayList<AnnotatedString.Range<SpanStyle>>(baseSpans.size + matchRanges.size)
        allSpans.addAll(baseSpans)
        matchRanges.forEachIndexed { index, range ->
            val start = range.first.coerceIn(0, raw.length)
            val end = (range.last + 1).coerceIn(start, raw.length)
            if (start < end) {
                val style = if (index == activeMatchIndex && activeMatchHighlightStyle != null) {
                    activeMatchHighlightStyle
                } else {
                    matchHighlightStyle
                }
                if (style != null) {
                    allSpans.add(AnnotatedString.Range(item = style, start = start, end = end))
                }
            }
        }
        return TransformedText(
            AnnotatedString(text = raw, spanStyles = allSpans),
            OffsetMapping.Identity,
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LslSyntaxTransformation) return false
        return language == other.language &&
            keywordColor == other.keywordColor &&
            eventColor == other.eventColor &&
            builtinColor == other.builtinColor &&
            stringColor == other.stringColor &&
            commentColor == other.commentColor &&
            matchRanges == other.matchRanges &&
            activeMatchIndex == other.activeMatchIndex &&
            matchHighlightColor == other.matchHighlightColor &&
            activeMatchHighlightColor == other.activeMatchHighlightColor &&
            matchTextColor == other.matchTextColor &&
            activeMatchTextColor == other.activeMatchTextColor
    }

    override fun hashCode(): Int {
        var result = language.hashCode()
        result = 31 * result + keywordColor.hashCode()
        result = 31 * result + eventColor.hashCode()
        result = 31 * result + builtinColor.hashCode()
        result = 31 * result + stringColor.hashCode()
        result = 31 * result + commentColor.hashCode()
        result = 31 * result + matchRanges.hashCode()
        result = 31 * result + activeMatchIndex
        result = 31 * result + matchHighlightColor.hashCode()
        result = 31 * result + activeMatchHighlightColor.hashCode()
        result = 31 * result + matchTextColor.hashCode()
        result = 31 * result + activeMatchTextColor.hashCode()
        return result
    }

    companion object {
        internal fun fromTheme(
            colorScheme: ColorScheme,
            linkpointColors: LinkpointColors,
            language: ScriptLanguage = ScriptLanguage.LSL,
            matchRanges: List<IntRange> = emptyList(),
            activeMatchIndex: Int = -1,
            syntaxCache: LslSyntaxSpanCache = LslSyntaxSpanCache(),
        ): LslSyntaxTransformation = LslSyntaxTransformation(
            language = language,
            keywordColor = colorScheme.primary,
            eventColor = colorScheme.secondary,
            builtinColor = colorScheme.tertiary,
            stringColor = linkpointColors.ok,
            commentColor = linkpointColors.mutedOnSurface,
            matchRanges = matchRanges,
            activeMatchIndex = activeMatchIndex,
            matchHighlightColor = colorScheme.secondaryContainer,
            activeMatchHighlightColor = colorScheme.primary,
            matchTextColor = colorScheme.onSecondaryContainer,
            activeMatchTextColor = colorScheme.onPrimary,
            syntaxCache = syntaxCache,
        )

        private const val MIN_KEYWORD_LEN = 2
        private const val MAX_KEYWORD_LEN = 8
        private const val MIN_EVENT_LEN = 5
        private const val MAX_EVENT_LEN = 20

        private val KEYWORDS: HashSet<String> = hashSetOf(
            "default",
            "state",
            "integer",
            "float",
            "string",
            "key",
            "vector",
            "rotation",
            "list",
            "if",
            "else",
            "for",
            "do",
            "while",
            "jump",
            "return",
            "TRUE",
            "FALSE",
            "NULL_KEY",
        )

        private val EVENTS: HashSet<String> = hashSetOf(
            "state_entry",
            "state_exit",
            "touch_start",
            "touch",
            "touch_end",
            "collision_start",
            "collision",
            "collision_end",
            "listen",
            "timer",
            "on_rez",
            "changed",
            "attach",
            "dataserver",
            "http_response",
            "link_message",
            "money",
            "run_time_permissions",
            "control",
            "sensor",
            "no_sensor",
            "moving_start",
            "moving_end",
            "object_rez",
        )

        private val SLUA_KEYWORDS: HashSet<String> = hashSetOf(
            "and",
            "break",
            "continue",
            "do",
            "else",
            "elseif",
            "end",
            "export",
            "false",
            "for",
            "function",
            "if",
            "in",
            "local",
            "nil",
            "not",
            "or",
            "repeat",
            "return",
            "then",
            "true",
            "type",
            "typeof",
            "until",
            "while",
        )

        private val SLUA_EVENTS: HashSet<String> = hashSetOf(
            "LLEvents",
            "LLTimers",
        )

        private val SLUA_BUILTINS: HashSet<String> = hashSetOf(
            "ll",
            "vector",
            "quaternion",
            "uuid",
            "number",
            "string",
            "boolean",
            "table",
            "any",
            "unknown",
            "never",
            "print",
            "pairs",
            "ipairs",
            "next",
            "pcall",
            "xpcall",
            "tostring",
            "tonumber",
            "math",
            "bit32",
            "utf8",
            "os",
            "coroutine",
            "NULL_KEY",
        )

        private fun isIdentifierStart(ch: Char): Boolean = (ch in 'A'..'Z') || (ch in 'a'..'z') || ch == '_'

        private fun isIdentifierPart(ch: Char): Boolean = (ch in 'A'..'Z') || (ch in 'a'..'z') || (ch in '0'..'9') || ch == '_'

        private fun scanLuauComment(raw: String, from: Int, len: Int): Int {
            if (from < len && raw[from] == '[') {
                val eqStart = from + 1
                var eqEnd = eqStart
                while (eqEnd < len && raw[eqEnd] == '=') eqEnd++
                if (eqEnd < len && raw[eqEnd] == '[') {
                    val closeSeq = "]" + "=".repeat(eqEnd - eqStart) + "]"
                    val closeIdx = raw.indexOf(closeSeq, startIndex = eqEnd + 1)
                    return if (closeIdx >= 0) closeIdx + closeSeq.length else len
                }
            }
            var j = from
            while (j < len && raw[j] != '\n') j++
            return j
        }

        private fun scanSluaQuotedString(
            raw: String,
            from: Int,
            len: Int,
            quote: Char,
            allowNewline: Boolean,
        ): Int {
            var j = from
            while (j < len) {
                val c = raw[j]
                when {
                    c == '\\' && j + 1 < len -> j += 2
                    c == quote -> return j + 1
                    c == '\n' && !allowNewline -> return j
                    else -> j++
                }
            }
            return j
        }

        internal fun lexSyntaxSpans(
            raw: String,
            keywordStyle: SpanStyle,
            eventStyle: SpanStyle,
            builtinStyle: SpanStyle,
            stringStyle: SpanStyle,
            commentStyle: SpanStyle,
            language: ScriptLanguage = ScriptLanguage.LSL,
        ): List<AnnotatedString.Range<SpanStyle>> = when (language) {
            ScriptLanguage.LSL -> lexLslSyntaxSpans(
                raw = raw,
                keywordStyle = keywordStyle,
                eventStyle = eventStyle,
                builtinStyle = builtinStyle,
                stringStyle = stringStyle,
                commentStyle = commentStyle,
            )

            ScriptLanguage.SLUA -> lexSluaSyntaxSpans(
                raw = raw,
                keywordStyle = keywordStyle,
                eventStyle = eventStyle,
                builtinStyle = builtinStyle,
                stringStyle = stringStyle,
                commentStyle = commentStyle,
            )
        }

        private fun lexLslSyntaxSpans(
            raw: String,
            keywordStyle: SpanStyle,
            eventStyle: SpanStyle,
            builtinStyle: SpanStyle,
            stringStyle: SpanStyle,
            commentStyle: SpanStyle,
        ): List<AnnotatedString.Range<SpanStyle>> {
            val len = raw.length
            if (len == 0) return emptyList()
            val spans = ArrayList<AnnotatedString.Range<SpanStyle>>()
            var i = 0
            while (i < len) {
                val ch = raw[i]
                when {
                    ch == '/' && i + 1 < len && raw[i + 1] == '/' -> {
                        var j = i + 2
                        while (j < len && raw[j] != '\n') {
                            j++
                        }
                        spans.add(AnnotatedString.Range(item = commentStyle, start = i, end = j))
                        i = j
                    }

                    ch == '/' && i + 1 < len && raw[i + 1] == '*' -> {
                        var j = i + 2
                        while (j + 1 < len && !(raw[j] == '*' && raw[j + 1] == '/')) {
                            j++
                        }
                        val end = if (j + 1 < len) j + 2 else len
                        spans.add(AnnotatedString.Range(item = commentStyle, start = i, end = end))
                        i = end
                    }

                    ch == '"' -> {
                        var j = i + 1
                        while (j < len) {
                            val c = raw[j]
                            if (c == '\\') {
                                j += 2
                            } else if (c == '"') {
                                j++
                                break
                            } else {
                                j++
                            }
                        }
                        val end = minOf(j, len)
                        spans.add(AnnotatedString.Range(item = stringStyle, start = i, end = end))
                        i = end
                    }

                    ch in '0'..'9' -> {
                        var j = i + 1
                        while (j < len && isIdentifierPart(raw[j])) {
                            j++
                        }
                        i = j
                    }

                    isIdentifierStart(ch) -> {
                        var j = i + 1
                        while (j < len && isIdentifierPart(raw[j])) {
                            j++
                        }
                        val tokenLen = j - i
                        val style = when {
                            tokenLen >= 3 &&
                                ((ch == 'l' && raw[i + 1] == 'l') || (ch == 'o' && raw[i + 1] == 's')) &&
                                raw[i + 2] in 'A'..'Z' -> builtinStyle

                            tokenLen in MIN_KEYWORD_LEN..MAX_EVENT_LEN -> {
                                val word = raw.substring(i, j)
                                when {
                                    tokenLen <= MAX_KEYWORD_LEN && word in KEYWORDS -> keywordStyle
                                    tokenLen >= MIN_EVENT_LEN && word in EVENTS -> eventStyle
                                    else -> null
                                }
                            }

                            else -> null
                        }
                        if (style != null) {
                            spans.add(AnnotatedString.Range(item = style, start = i, end = j))
                        }
                        i = j
                    }

                    else -> i++
                }
            }
            return spans
        }

        private fun lexSluaSyntaxSpans(
            raw: String,
            keywordStyle: SpanStyle,
            eventStyle: SpanStyle,
            builtinStyle: SpanStyle,
            stringStyle: SpanStyle,
            commentStyle: SpanStyle,
        ): List<AnnotatedString.Range<SpanStyle>> {
            val len = raw.length
            if (len == 0) return emptyList()
            val spans = ArrayList<AnnotatedString.Range<SpanStyle>>()
            var i = 0
            while (i < len) {
                val ch = raw[i]
                when {
                    ch == '-' && i + 1 < len && raw[i + 1] == '-' -> {
                        val end = scanLuauComment(raw, i + 2, len)
                        spans.add(AnnotatedString.Range(item = commentStyle, start = i, end = end))
                        i = end
                    }

                    ch == '"' || ch == '\'' || ch == '`' -> {
                        val end = scanSluaQuotedString(raw, i + 1, len, ch, allowNewline = ch == '`')
                        spans.add(AnnotatedString.Range(item = stringStyle, start = i, end = end))
                        i = end
                    }

                    ch in '0'..'9' -> {
                        var j = i + 1
                        while (j < len && isIdentifierPart(raw[j])) {
                            j++
                        }
                        i = j
                    }

                    isIdentifierStart(ch) -> {
                        var wordEnd = i + 1
                        while (wordEnd < len && isIdentifierPart(raw[wordEnd])) {
                            wordEnd++
                        }
                        val word = raw.substring(i, wordEnd)
                        if ((word == "ll" || word == "LLEvents" || word == "LLTimers") &&
                            wordEnd + 1 < len && raw[wordEnd] == '.' && isIdentifierStart(raw[wordEnd + 1])
                        ) {
                            var memberEnd = wordEnd + 2
                            while (memberEnd < len && isIdentifierPart(raw[memberEnd])) {
                                memberEnd++
                            }
                            val style = if (word == "ll") builtinStyle else eventStyle
                            spans.add(AnnotatedString.Range(item = style, start = i, end = memberEnd))
                            i = memberEnd
                        } else {
                            val style = when {
                                word in SLUA_KEYWORDS -> keywordStyle
                                word in SLUA_EVENTS -> eventStyle
                                word in SLUA_BUILTINS -> builtinStyle
                                else -> null
                            }
                            if (style != null) {
                                spans.add(AnnotatedString.Range(item = style, start = i, end = wordEnd))
                            }
                            i = wordEnd
                        }
                    }

                    else -> i++
                }
            }
            return spans
        }
    }
}
