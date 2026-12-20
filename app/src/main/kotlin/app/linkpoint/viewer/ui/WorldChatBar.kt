package app.linkpoint.viewer.ui

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.chat.LocalChatCommandParser
import app.linkpoint.core.chat.SupportedTranslationLanguages
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.ChatDraftKey
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.chat.ChatTranslationController
import app.linkpoint.viewer.chat.MessageTranslationState
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.ChatAnnouncementCoalescer
import app.linkpoint.viewer.ui.components.ChatAnnouncementLabels
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LinkifiedMessageText
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.TranscriptJumpToBottomPill
import app.linkpoint.viewer.ui.components.TranscriptScrollItem
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.bevel3DFrame
import app.linkpoint.viewer.ui.components.chatAnnouncementLabels
import app.linkpoint.viewer.ui.components.frutigerAeroGloss
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.rememberHapticPerformer
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import app.linkpoint.viewer.ui.components.rememberTranscriptAutoScrollState
import app.linkpoint.viewer.ui.components.resolveAccessibleTimeoutMs
import app.linkpoint.viewer.ui.components.themedLiquidGlass
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.voice.AndroidSpeechRecognizerClient
import app.linkpoint.viewer.voice.ChatVoiceDictationController
import app.linkpoint.viewer.voice.DictationState
import app.linkpoint.viewer.world.WorldRenderOptimization
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/** Idle timeout after the last keystroke before sending `STOP_TYPING` / `ImDialog.TYPING_STOP`. */
internal const val TYPING_IDLE_TIMEOUT_MS = 5_000L

/** Second Life local chat transmission range modes (`ChatFromViewer` type byte). */
enum class LocalChatRange(
    val chatType: Int,
    val shortLabel: String,
    val placeholder: String,
    @param:StringRes val shortLabelRes: Int,
    @param:StringRes val placeholderRes: Int,
) {
    SAY(chatType = 1, shortLabel = "Say", placeholder = "Say in local chat…", shortLabelRes = R.string.enum_local_chat_range_say_short_label, placeholderRes = R.string.enum_local_chat_range_say_placeholder),
    SHOUT(chatType = 2, shortLabel = "Shout", placeholder = "Shout in local chat…", shortLabelRes = R.string.enum_local_chat_range_shout_short_label, placeholderRes = R.string.enum_local_chat_range_shout_placeholder),
    WHISPER(chatType = 0, shortLabel = "Whisper", placeholder = "Whisper in local chat…", shortLabelRes = R.string.enum_local_chat_range_whisper_short_label, placeholderRes = R.string.enum_local_chat_range_whisper_placeholder),
    ;

    fun next(): LocalChatRange = when (this) {
        SAY -> SHOUT
        SHOUT -> WHISPER
        WHISPER -> SAY
    }
}

/** Parsed local chat payload supporting optional `/channel message` prefix (e.g. `/1 dance`). */
data class ParsedLocalChatCommand(
    val message: String,
    val chatType: Int,
    val channel: Int,
)

/**
 * Parses a raw 3D local chat bar string into a simulator-ready message, chat type, and channel.
 * Standard SL `/<int> <text>` sends `<text>` on `<int>` (positive or negative channels).
 * Plain text or non-channel slash text (e.g. `/me waves`) remains on channel `0`.
 */
fun parseLocalChatCommand(
    raw: String,
    range: LocalChatRange = LocalChatRange.SAY,
): ParsedLocalChatCommand? {
    val parsed = LocalChatCommandParser.parse(raw, defaultChatType = range.chatType) ?: return null
    return ParsedLocalChatCommand(
        message = parsed.message,
        chatType = parsed.chatType,
        channel = parsed.channel,
    )
}

/** Client-side AO command modes accepted by `cao <on|off|toggle>`. */
enum class AoCommandMode {
    ON,
    OFF,
    TOGGLE,
}

/**
 * Structured Lumiya/Firestorm/Second Life local chat command action parsed from either the 3D
 * `WorldChatBar` or the full `ChatScreen` local chat composer.
 */
sealed class SlashCommandAction {
    data class TeleportLocalCoords(val x: Float, val y: Float, val z: Float?) : SlashCommandAction()
    data class TeleportToAltitude(val z: Float) : SlashCommandAction()
    data object TeleportToFloor : SlashCommandAction()
    data object TeleportToCamera : SlashCommandAction()
    data class TeleportToResident(val query: String) : SlashCommandAction()
    data class TeleportDestination(
        val regionName: String,
        val x: Float = 128f,
        val y: Float = 128f,
        val z: Float = 25f,
    ) : SlashCommandAction()
    data object TeleportHome : SlashCommandAction()
    data object SetHomeHere : SlashCommandAction()
    data class CreateLandmarkHere(val name: String?) : SlashCommandAction()
    data class FollowResident(val query: String) : SlashCommandAction()
    data object StopAutoPilot : SlashCommandAction()
    data class LookAtResident(val query: String) : SlashCommandAction()
    data class SetDrawDistance(val meters: Float) : SlashCommandAction()
    data class SetClientAo(val mode: AoCommandMode) : SlashCommandAction()
    data object ClearChat : SlashCommandAction()
    data class EvaluateMath(
        val expression: String,
        val result: Double,
        val formattedResult: String,
    ) : SlashCommandAction()
    data class SendChat(val message: String, val chatType: Int, val channel: Int) : SlashCommandAction()
}

private val FIRESTORM_COMMAND_TOKENS = setOf(
    "gth",
    "gtp",
    "flr",
    "tp2cam",
    "tp2",
    "tph",
    "mapto",
    "dd",
    "cao",
    "clrchat",
    "calc",
)

/**
 * Returns `true` when [raw] starts with a viewer slash command (`/…`) or—while
 * [commandLineEnabled] is `true`—a recognized bare Firestorm chat bar command token.
 * Used to suppress outgoing translation previews, outbound chat queuing, and typing indicators.
 */
internal fun isViewerChatBarCommandInput(
    raw: String,
    commandLineEnabled: Boolean = true,
): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return false
    if (trimmed.startsWith("/")) return true
    if (!commandLineEnabled) return false
    val spaceIdx = trimmed.indexOfFirst { it.isWhitespace() }
    val token = (if (spaceIdx < 0) trimmed else trimmed.substring(0, spaceIdx)).lowercase(Locale.ROOT)
    return token in FIRESTORM_COMMAND_TOKENS
}

internal sealed class MathEvalResult {
    data class Success(val value: Double, val formatted: String) : MathEvalResult()
    data class Error(val message: String) : MathEvalResult()
}

/**
 * Strict recursive-descent arithmetic evaluator for `calc <expression>`.
 * Supports numbers, parentheses, unary `+`/`-`, and binary `+`, `-`, `*`, `/`, `%`, `^`
 * without any dynamic code execution.
 */
internal object SafeMathExpressionEvaluator {
    private const val MAX_DEPTH = 64

    fun evaluate(
        expression: String,
    ): MathEvalResult {
        val parser = Parser(expression)
        val value = try {
            val result = parser.parseExpression(depth = 0)
            parser.skipWhitespace()
            if (!parser.isAtEnd()) {
                return MathEvalResult.Error("Unexpected character '${parser.peek()}'")
            }
            result
        } catch (e: EvalException) {
            return MathEvalResult.Error(e.reason)
        }
        if (!value.isFinite()) {
            return MathEvalResult.Error("Result is not finite")
        }
        val normalized = if (value == 0.0) 0.0 else value
        return MathEvalResult.Success(normalized, formatNumber(normalized))
    }

    internal fun formatNumber(value: Double): String {
        val normalized = if (value == 0.0) 0.0 else value
        if (abs(normalized) <= 9_000_000_000_000_000.0 && normalized == normalized.roundToLong().toDouble()) {
            return normalized.roundToLong().toString()
        }
        if (abs(normalized) >= 1e15 || (normalized != 0.0 && abs(normalized) < 1e-9)) {
            return String.format(Locale.ROOT, "%.8g", normalized)
        }
        return String.format(Locale.ROOT, "%.10f", normalized)
            .trimEnd('0')
            .trimEnd('.')
    }

    private class EvalException(val reason: String) : RuntimeException(reason)

    private class Parser(private val input: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= input.length

        fun peek(): Char = input[pos]

        fun skipWhitespace() {
            while (pos < input.length && input[pos].isWhitespace()) {
                pos++
            }
        }

        fun parseExpression(depth: Int): Double {
            if (depth > MAX_DEPTH) throw EvalException("Expression is too deeply nested")
            var left = parseTerm(depth)
            while (true) {
                skipWhitespace()
                if (isAtEnd()) break
                when (peek()) {
                    '+' -> {
                        pos++
                        left += parseTerm(depth)
                    }

                    '-' -> {
                        pos++
                        left -= parseTerm(depth)
                    }

                    else -> break
                }
            }
            return left
        }

        private fun parseTerm(depth: Int): Double {
            var left = parseUnary(depth)
            while (true) {
                skipWhitespace()
                if (isAtEnd()) break
                when (peek()) {
                    '*' -> {
                        pos++
                        left *= parseUnary(depth)
                    }

                    '/' -> {
                        pos++
                        val right = parseUnary(depth)
                        if (right == 0.0) throw EvalException("Division by zero")
                        left /= right
                    }

                    '%' -> {
                        pos++
                        val right = parseUnary(depth)
                        if (right == 0.0) throw EvalException("Division by zero")
                        left %= right
                    }

                    else -> break
                }
            }
            return left
        }

        private fun parseUnary(depth: Int): Double {
            if (depth > MAX_DEPTH) throw EvalException("Expression is too deeply nested")
            skipWhitespace()
            if (isAtEnd()) throw EvalException("Unexpected end of expression")
            return when (peek()) {
                '+' -> {
                    pos++
                    parseUnary(depth + 1)
                }

                '-' -> {
                    pos++
                    -parseUnary(depth + 1)
                }

                else -> parsePower(depth)
            }
        }

        private fun parsePower(depth: Int): Double {
            val base = parsePrimary(depth)
            skipWhitespace()
            if (!isAtEnd() && peek() == '^') {
                pos++
                val exponent = parseUnary(depth + 1)
                val result = base.pow(exponent)
                if (!result.isFinite()) throw EvalException("Result is not finite")
                return result
            }
            return base
        }

        private fun parsePrimary(depth: Int): Double {
            skipWhitespace()
            if (isAtEnd()) throw EvalException("Unexpected end of expression")
            if (peek() == '(') {
                pos++
                val inner = parseExpression(depth + 1)
                skipWhitespace()
                if (isAtEnd() || peek() != ')') {
                    throw EvalException("Missing closing parenthesis")
                }
                pos++
                return inner
            }
            return parseNumber()
        }

        private fun parseNumber(): Double {
            val start = pos
            var hasDigit = false
            var hasDot = false
            while (pos < input.length) {
                val ch = input[pos]
                when {
                    ch in '0'..'9' -> {
                        hasDigit = true
                        pos++
                    }

                    ch == '.' && !hasDot -> {
                        hasDot = true
                        pos++
                    }

                    else -> break
                }
            }
            if (!hasDigit) {
                throw EvalException("Expected a number")
            }
            return input.substring(start, pos).toDoubleOrNull()
                ?: throw EvalException("Invalid number")
        }
    }
}

private fun parseFirestormCommand(
    cmdToken: String,
    argText: String,
    hasSlash: Boolean,
): SlashCommandAction? = when (cmdToken) {
    "gth" -> {
        if (argText.isEmpty()) {
            // Preserve Lumiya backward compatibility: bare `/gth` with no args teleports home.
            if (hasSlash) SlashCommandAction.TeleportHome else null
        } else {
            val altitude = argText.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }
            altitude?.let { SlashCommandAction.TeleportToAltitude(it) }
        }
    }

    "gtp" -> {
        if (argText.isEmpty()) {
            null
        } else {
            val tokens = argText.split(Regex("[\\s,/]+")).filter { it.isNotEmpty() }
            val values = tokens.mapNotNull { it.toFloatOrNull()?.takeIf(Float::isFinite) }
            if (tokens.size in 2..3 && values.size == tokens.size) {
                SlashCommandAction.TeleportLocalCoords(
                    x = values[0],
                    y = values[1],
                    z = values.getOrNull(2),
                )
            } else {
                null
            }
        }
    }

    "flr" -> if (argText.isEmpty()) SlashCommandAction.TeleportToFloor else null

    "tp2cam" -> if (argText.isEmpty()) SlashCommandAction.TeleportToCamera else null

    "tp2" -> if (argText.isEmpty()) null else SlashCommandAction.TeleportToResident(argText)

    "tph" -> if (argText.isEmpty()) SlashCommandAction.TeleportHome else null

    "mapto" -> if (argText.isEmpty()) null else parseMapToCommandArg(argText)

    "dd" -> {
        val meters = argText.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f }
        meters?.let { SlashCommandAction.SetDrawDistance(it) }
    }

    "cao" -> when (argText.lowercase(Locale.ROOT)) {
        "on" -> SlashCommandAction.SetClientAo(AoCommandMode.ON)
        "off" -> SlashCommandAction.SetClientAo(AoCommandMode.OFF)
        "toggle" -> SlashCommandAction.SetClientAo(AoCommandMode.TOGGLE)
        else -> null
    }

    "clrchat" -> if (argText.isEmpty()) SlashCommandAction.ClearChat else null

    "calc" -> {
        if (argText.isEmpty()) {
            null
        } else {
            when (val evaluated = SafeMathExpressionEvaluator.evaluate(argText)) {
                is MathEvalResult.Success -> SlashCommandAction.EvaluateMath(
                    expression = argText,
                    result = evaluated.value,
                    formattedResult = evaluated.formatted,
                )

                is MathEvalResult.Error -> null
            }
        }
    }

    else -> null
}

/**
 * Parses Lumiya & Second Life viewer slash commands (`/tp`, `/home`, `/gth`, `/sethome`,
 * `/landmark`, `/follow`, `/stop`, `/lookat`, `/shout`, `/whisper`, `/say`, `/me`, and `/<channel>`)
 * as well as standard Firestorm chat bar commands (`gth`, `gtp`, `flr`, `tp2cam`, `tp2`, `tph`,
 * `mapto`, `dd`, `cao`, `clrchat`, `calc`, with or without a leading `/` when [commandLineEnabled]
 * is `true`) into a [SlashCommandAction].
 */
fun parseViewerSlashCommand(
    raw: String,
    range: LocalChatRange = LocalChatRange.SAY,
    commandLineEnabled: Boolean = true,
): SlashCommandAction? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val hasSlash = trimmed.startsWith("/")
    val body = if (hasSlash) trimmed.substring(1) else trimmed
    val spaceIdx = body.indexOfFirst { it.isWhitespace() }
    val cmdToken = (if (spaceIdx < 0) body else body.substring(0, spaceIdx)).lowercase(Locale.ROOT)
    val argText = if (spaceIdx < 0) "" else body.substring(spaceIdx + 1).trim()

    if (!hasSlash) {
        if (!commandLineEnabled || cmdToken !in FIRESTORM_COMMAND_TOKENS) {
            return SlashCommandAction.SendChat(
                message = trimmed,
                chatType = range.chatType,
                channel = 0,
            )
        }
        return parseFirestormCommand(cmdToken, argText, hasSlash = false)
    }

    if (cmdToken in FIRESTORM_COMMAND_TOKENS) {
        return parseFirestormCommand(cmdToken, argText, hasSlash = true)
    }

    when (cmdToken) {
        "home" -> if (argText.isEmpty()) return SlashCommandAction.TeleportHome

        "sethome" -> if (argText.isEmpty()) return SlashCommandAction.SetHomeHere

        "stop" -> if (argText.isEmpty()) return SlashCommandAction.StopAutoPilot

        "landmark", "lm" -> {
            return SlashCommandAction.CreateLandmarkHere(argText.takeIf { it.isNotEmpty() })
        }

        "follow" -> {
            if (argText.isEmpty()) return null
            return SlashCommandAction.FollowResident(argText)
        }

        "lookat" -> {
            if (argText.isEmpty()) return null
            return SlashCommandAction.LookAtResident(argText)
        }

        "shout", "whisper", "say" -> {
            val parsed = LocalChatCommandParser.parse(trimmed, defaultChatType = range.chatType) ?: return null
            return SlashCommandAction.SendChat(
                message = parsed.message,
                chatType = parsed.chatType,
                channel = parsed.channel,
            )
        }

        "tp", "teleport" -> {
            if (argText.isEmpty()) return null
            return parseTeleportCommandArg(argText)
        }
    }

    val fallback = parseLocalChatCommand(trimmed, range) ?: return null
    return SlashCommandAction.SendChat(
        message = fallback.message,
        chatType = fallback.chatType,
        channel = fallback.channel,
    )
}

/**
 * Merges [dictatedText] onto [baseText] while keeping any existing text or optional
 * `/channel` (e.g. `/1`, `/-42`) or `/me` prefix intact.
 */
internal fun mergeDictatedText(
    baseText: String,
    dictatedText: String,
): String {
    val spoken = dictatedText.trim()
    if (spoken.isEmpty()) return baseText
    if (baseText.isBlank()) return spoken
    return "${baseText.trimEnd()} $spoken"
}

/**
 * Resolves the active chat channel number targeted by [raw] (e.g. `/1 dance` -> `1`,
 * `/-42 reset` -> `-42`, default local chat -> `0`).
 */
internal fun resolveActiveChatChannel(raw: String): Int {
    val trimmed = raw.trimStart()
    if (!trimmed.startsWith("/")) return 0
    val spaceIdx = trimmed.indexOf(' ')
    val token = if (spaceIdx < 0) trimmed.substring(1) else trimmed.substring(1, spaceIdx)
    return token.toIntOrNull() ?: 0
}

/**
 * Compact persistent channel label displayed beside [WorldChatBar]'s text input so sighted users
 * always see the active channel both before and during text entry (WCAG 2.2 SC 3.3.2).
 */
internal fun resolveWorldChatChannelLabel(
    raw: String,
    range: LocalChatRange = LocalChatRange.SAY,
): String {
    val channel = resolveActiveChatChannel(raw)
    if (channel != 0) return "Ch $channel"
    val trimmed = raw.trimStart()
    if (trimmed.startsWith("/")) {
        val spaceIdx = trimmed.indexOf(' ')
        val cmd = (if (spaceIdx < 0) trimmed.substring(1) else trimmed.substring(1, spaceIdx)).lowercase()
        when (cmd) {
            "shout" -> return "Ch 0"
            "whisper" -> return "Ch 0"
            "say" -> return "Ch 0"
        }
    }
    return "Ch 0"
}

/**
 * Persistent TalkBack `contentDescription` naming the active chat channel and transmission range
 * for [WorldChatBar]'s text input both before and during text entry (WCAG 2.2 SC 3.3.2 & 4.1.2).
 */
internal fun resolveWorldChatInputDescription(
    raw: String,
    range: LocalChatRange = LocalChatRange.SAY,
): String {
    val channel = resolveActiveChatChannel(raw)
    val trimmed = raw.trimStart()
    val effectiveRange = if (channel == 0 && trimmed.startsWith("/")) {
        val spaceIdx = trimmed.indexOf(' ')
        val cmd = (if (spaceIdx < 0) trimmed.substring(1) else trimmed.substring(1, spaceIdx)).lowercase()
        when (cmd) {
            "shout" -> LocalChatRange.SHOUT
            "whisper" -> LocalChatRange.WHISPER
            "say" -> LocalChatRange.SAY
            else -> range
        }
    } else {
        range
    }
    return "Local chat message on channel $channel (${effectiveRange.shortLabel})"
}

/**
 * Returns a human-readable validation error when [raw] is a malformed slash or chat bar command
 * rejected by [parseViewerSlashCommand], or `null` when [raw] is blank or valid (WCAG 2.2 SC 3.3.1).
 */
internal fun validateSlashCommandError(
    raw: String,
    range: LocalChatRange = LocalChatRange.SAY,
    commandLineEnabled: Boolean = true,
): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val hasSlash = trimmed.startsWith("/")
    if (!hasSlash && !commandLineEnabled) return null
    if (parseViewerSlashCommand(trimmed, range, commandLineEnabled) != null) return null

    val body = if (hasSlash) trimmed.substring(1) else trimmed
    val spaceIdx = body.indexOfFirst { it.isWhitespace() }
    val cmdToken = (if (spaceIdx < 0) body else body.substring(0, spaceIdx)).lowercase(Locale.ROOT)
    val argText = if (spaceIdx < 0) "" else body.substring(spaceIdx + 1).trim()
    if (!hasSlash && cmdToken !in FIRESTORM_COMMAND_TOKENS) return null

    val prefix = if (hasSlash) "/" else ""
    return when {
        cmdToken == "gth" ->
            "Usage: ${prefix}gth <altitude>"

        cmdToken == "gtp" ->
            "Usage: ${prefix}gtp <x> <y> [z]"

        cmdToken == "flr" ->
            "Usage: ${prefix}flr"

        cmdToken == "tp2cam" ->
            "Usage: ${prefix}tp2cam"

        cmdToken == "tp2" ->
            "Usage: ${prefix}tp2 <resident name>"

        cmdToken == "tph" ->
            "Usage: ${prefix}tph"

        cmdToken == "mapto" ->
            "Usage: ${prefix}mapto <region> [x y z]"

        cmdToken == "dd" ->
            "Usage: ${prefix}dd <meters>"

        cmdToken == "cao" ->
            "Usage: ${prefix}cao <on|off|toggle>"

        cmdToken == "clrchat" ->
            "Usage: ${prefix}clrchat"

        cmdToken == "calc" -> {
            if (argText.isEmpty()) {
                "Usage: ${prefix}calc <expression>"
            } else {
                val err = (SafeMathExpressionEvaluator.evaluate(argText) as? MathEvalResult.Error)?.message
                if (err != null) "Invalid expression: $err" else "Usage: ${prefix}calc <expression>"
            }
        }

        cmdToken == "tp" || cmdToken == "teleport" ->
            "Usage: /tp x y [z] or /tp Region/x/y/z"

        cmdToken == "follow" ->
            "Usage: /follow <resident name>"

        cmdToken == "lookat" ->
            "Usage: /lookat <resident name>"

        cmdToken == "shout" || cmdToken == "whisper" || cmdToken == "say" ->
            "Usage: /$cmdToken <message>"

        cmdToken.toIntOrNull() != null ->
            "Enter a message after /$cmdToken"

        else ->
            "Invalid slash command: $trimmed"
    }
}

private fun parseMapToCommandArg(argText: String): SlashCommandAction.TeleportDestination? {
    val parsed = parseTeleportCommandArg(argText) ?: return null
    return parsed as? SlashCommandAction.TeleportDestination
}

private fun parseTeleportCommandArg(argText: String): SlashCommandAction? {
    // 1. Check full SLurl or hop:// URI first.
    if (argText.contains("://", ignoreCase = true)) {
        SlurlParser.parse(argText)?.let { dest ->
            return SlashCommandAction.TeleportDestination(
                regionName = dest.region,
                x = dest.x.toFloat(),
                y = dest.y.toFloat(),
                z = dest.z.toFloat(),
            )
        }
    }

    // 2. Check numeric local coordinates: "/tp 128 128 30", "/tp 128,128,30", "/tp 128/128/30", or "/tp 128 128"
    val numericTokens = argText
        .split(Regex("[\\s,/]+"))
        .filter { it.isNotEmpty() }
    if (numericTokens.size in 2..3 && numericTokens.all { it.toFloatOrNull() != null }) {
        val x = numericTokens[0].toFloat()
        val y = numericTokens[1].toFloat()
        val z = numericTokens.getOrNull(2)?.toFloat()
        return SlashCommandAction.TeleportLocalCoords(x = x, y = y, z = z)
    }

    // 3. Check "RegionName/x/y/z" or "RegionName/x/y"
    if ('/' in argText) {
        val slashParts = argText.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        if (slashParts.size >= 3) {
            val maybeX = slashParts.getOrNull(1)?.toFloatOrNull()
            val maybeY = slashParts.getOrNull(2)?.toFloatOrNull()
            val maybeZ = slashParts.getOrNull(3)?.toFloatOrNull() ?: 25f
            if (maybeX != null && maybeY != null) {
                return SlashCommandAction.TeleportDestination(
                    regionName = slashParts[0],
                    x = maybeX,
                    y = maybeY,
                    z = maybeZ,
                )
            }
        }
    }

    // 4. Check "RegionName x y [z]" where trailing 2 or 3 tokens are numeric
    val spaceTokens = argText.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (spaceTokens.size >= 3) {
        val last = spaceTokens.last().toFloatOrNull()
        val prev = spaceTokens[spaceTokens.size - 2].toFloatOrNull()
        val prev2 = if (spaceTokens.size >= 4) spaceTokens[spaceTokens.size - 3].toFloatOrNull() else null
        if (last != null && prev != null && prev2 != null) {
            val regionName = spaceTokens.subList(0, spaceTokens.size - 3).joinToString(" ")
            if (regionName.isNotBlank()) {
                return SlashCommandAction.TeleportDestination(
                    regionName = regionName,
                    x = prev2,
                    y = prev,
                    z = last,
                )
            }
        } else if (last != null && prev != null) {
            val regionName = spaceTokens.subList(0, spaceTokens.size - 2).joinToString(" ")
            if (regionName.isNotBlank()) {
                return SlashCommandAction.TeleportDestination(
                    regionName = regionName,
                    x = prev,
                    y = last,
                    z = 25f,
                )
            }
        }
    }

    // 5. Otherwise treat as a region name at default center (128, 128, 25)
    return SlashCommandAction.TeleportDestination(regionName = argText)
}

/**
 * Structured outcome returned by [dispatchChatOrSlashCommand] so callers can announce valid
 * slash-command confirmations politely (`LiveRegionMode.Polite`), announce unmatched resident
 * queries or errors assertively (`LiveRegionMode.Assertive`), and preserve input text on error.
 */
sealed class SlashCommandDispatchResult {
    abstract val clearInput: Boolean

    data object Ignored : SlashCommandDispatchResult() {
        override val clearInput: Boolean = false
    }

    data object ChatSent : SlashCommandDispatchResult() {
        override val clearInput: Boolean = true
    }

    data class Status(val message: String) : SlashCommandDispatchResult() {
        override val clearInput: Boolean = true
    }

    data class Error(
        val message: String,
        override val clearInput: Boolean = false,
    ) : SlashCommandDispatchResult()
}

/**
 * Executes a parsed [SlashCommandAction] against [host] and returns a structured
 * [SlashCommandDispatchResult] for polite/assertive TalkBack announcements and input clearing.
 */
fun dispatchChatOrSlashCommand(
    host: ViewerHost,
    raw: String,
    range: LocalChatRange = LocalChatRange.SAY,
    scope: CoroutineScope? = null,
    context: Context? = null,
): SlashCommandDispatchResult = dispatchChatOrSlashCommandResult(
    session = host.session,
    raw = raw,
    range = range,
    scope = scope,
    context = context,
    commandLineEnabled = host.chatBarCommandLineEnabled.value,
    onSendChat = { text, chatType, channel ->
        host.session.sendChat(text = text, chatType = chatType, channel = channel)
    },
    onFocusCameraTarget = { host.focusCameraTarget.value = CameraFocusTarget(fallbackPosition = it) },
    onStopAutoPilot = { reason -> host.stopWalkToWaypoint(reason) },
    cameraEyeProvider = { host.currentCameraEyePosition() },
    onSetDrawDistance = { requested ->
        val clamped = WorldRenderOptimization.clampDrawDistance(requested)
        host.setDrawDistanceMeters(clamped)
        clamped
    },
    onSetAoEnabled = { mode ->
        val next = when (mode) {
            AoCommandMode.ON -> true
            AoCommandMode.OFF -> false
            AoCommandMode.TOGGLE -> !host.aoProfile.value.enabled
        }
        host.setAoEnabled(next)
        next
    },
    onClearChat = {
        if (scope != null) {
            scope.launch {
                runCatching { host.clearChatLogs() }
                    .onFailure { err -> if (err is CancellationException) throw err }
            }
        } else {
            host.session.clearHistoricalChat()
        }
    },
)

internal fun dispatchChatOrSlashCommand(
    session: ViewerSession,
    raw: String,
    range: LocalChatRange = LocalChatRange.SAY,
    scope: CoroutineScope? = null,
    commandLineEnabled: Boolean = true,
    onSendChat: (text: String, chatType: Int, channel: Int) -> Unit = { text, chatType, channel ->
        session.sendChat(text = text, chatType = chatType, channel = channel)
    },
    onFocusCameraTarget: (Vec3) -> Unit = {},
    onStopAutoPilot: (reason: String) -> Unit = { reason -> session.stopAutoPilot(reason) },
    cameraEyeProvider: () -> Vec3? = { null },
    onSetDrawDistance: (Float) -> Float = { WorldRenderOptimization.clampDrawDistance(it) },
    onSetAoEnabled: (AoCommandMode) -> Boolean = { it == AoCommandMode.ON },
    onClearChat: () -> Unit = { session.clearHistoricalChat() },
): Boolean = dispatchChatOrSlashCommandResult(
    session = session,
    raw = raw,
    range = range,
    scope = scope,
    commandLineEnabled = commandLineEnabled,
    onSendChat = onSendChat,
    onFocusCameraTarget = onFocusCameraTarget,
    onStopAutoPilot = onStopAutoPilot,
    cameraEyeProvider = cameraEyeProvider,
    onSetDrawDistance = onSetDrawDistance,
    onSetAoEnabled = onSetAoEnabled,
    onClearChat = onClearChat,
).clearInput

internal fun dispatchChatOrSlashCommandResult(
    session: ViewerSession,
    raw: String,
    range: LocalChatRange = LocalChatRange.SAY,
    scope: CoroutineScope? = null,
    context: Context? = null,
    commandLineEnabled: Boolean = true,
    onSendChat: (text: String, chatType: Int, channel: Int) -> Unit = { text, chatType, channel ->
        session.sendChat(text = text, chatType = chatType, channel = channel)
    },
    onFocusCameraTarget: (Vec3) -> Unit = {},
    onStopAutoPilot: (reason: String) -> Unit = { reason -> session.stopAutoPilot(reason) },
    cameraEyeProvider: () -> Vec3? = { null },
    onSetDrawDistance: (Float) -> Float = { WorldRenderOptimization.clampDrawDistance(it) },
    onSetAoEnabled: (AoCommandMode) -> Boolean = { it == AoCommandMode.ON },
    onClearChat: () -> Unit = { session.clearHistoricalChat() },
): SlashCommandDispatchResult {
    val action = parseViewerSlashCommand(raw, range, commandLineEnabled = commandLineEnabled)
        ?: return SlashCommandDispatchResult.Ignored
    if (session.state.value != ConnectionState.CONNECTED) return SlashCommandDispatchResult.Ignored
    return runCatching {
        when (action) {
            is SlashCommandAction.SendChat -> {
                onSendChat(
                    action.message,
                    action.chatType,
                    action.channel,
                )
                SlashCommandDispatchResult.ChatSent
            }

            is SlashCommandAction.TeleportLocalCoords -> {
                val clampedX = action.x.coerceIn(0f, 256f)
                val clampedY = action.y.coerceIn(0f, 256f)
                val targetZ = (action.z ?: session.agentPosition.value?.z ?: 30f).coerceIn(0f, 4096f)
                val ok = session.teleportLocal(clampedX, clampedY, targetZ)
                if (ok) {
                    SlashCommandDispatchResult.Status(
                        context?.getString(R.string.world_chat_status_teleport_coords, clampedX.toInt(), clampedY.toInt(), targetZ.toInt())
                            ?: "Teleporting to ${clampedX.toInt()}, ${clampedY.toInt()}, ${targetZ.toInt()}",
                    )
                } else {
                    val msg = if (!session.rlva.canTeleportLocation()) {
                        context?.getString(R.string.world_chat_error_teleport_location_rlva) ?: "Teleporting by location is restricted by RLVa"
                    } else {
                        context?.getString(R.string.world_chat_error_teleport_local_not_started) ?: "Local teleport could not be started"
                    }
                    SlashCommandDispatchResult.Error(msg, clearInput = true)
                }
            }

            is SlashCommandAction.TeleportToAltitude -> {
                val cur = session.agentPosition.value
                val x = (cur?.x ?: 128f).coerceIn(0f, 256f)
                val y = (cur?.y ?: 128f).coerceIn(0f, 256f)
                val clampedZ = action.z.coerceIn(0f, 4096f)
                val ok = session.teleportLocal(x, y, clampedZ)
                if (ok) {
                    SlashCommandDispatchResult.Status(
                        context?.getString(R.string.world_chat_status_teleport_altitude, clampedZ.toInt())
                            ?: "Teleporting to altitude ${clampedZ.toInt()} m",
                    )
                } else {
                    val msg = if (!session.rlva.canTeleportLocation()) {
                        context?.getString(R.string.world_chat_error_teleport_location_rlva) ?: "Teleporting by location is restricted by RLVa"
                    } else {
                        context?.getString(R.string.world_chat_error_teleport_altitude_not_started) ?: "Altitude teleport could not be started"
                    }
                    SlashCommandDispatchResult.Error(msg, clearInput = true)
                }
            }

            SlashCommandAction.TeleportToFloor -> {
                val cur = session.agentPosition.value
                val x = (cur?.x ?: 128f).coerceIn(0f, 256f)
                val y = (cur?.y ?: 128f).coerceIn(0f, 256f)
                val groundZ = session.heightmap.at(x, y)
                if (groundZ == null) {
                    SlashCommandDispatchResult.Error(
                        message = context?.getString(R.string.world_chat_error_terrain_height_unloaded) ?: "Terrain height is not loaded yet",
                        clearInput = false,
                    )
                } else {
                    val clampedZ = groundZ.coerceIn(0f, 4096f)
                    val ok = session.teleportLocal(x, y, clampedZ)
                    if (ok) {
                        SlashCommandDispatchResult.Status(
                            context?.getString(R.string.world_chat_status_teleport_ground, clampedZ.toInt())
                                ?: "Teleporting to ground (${clampedZ.toInt()} m)",
                        )
                    } else {
                        val msg = if (!session.rlva.canTeleportLocation()) {
                            context?.getString(R.string.world_chat_error_teleport_location_rlva) ?: "Teleporting by location is restricted by RLVa"
                        } else {
                            context?.getString(R.string.world_chat_error_teleport_ground_not_started) ?: "Ground teleport could not be started"
                        }
                        SlashCommandDispatchResult.Error(msg, clearInput = true)
                    }
                }
            }

            SlashCommandAction.TeleportToCamera -> {
                val eye = cameraEyeProvider()
                if (eye == null || !eye.x.isFinite() || !eye.y.isFinite() || !eye.z.isFinite()) {
                    SlashCommandDispatchResult.Error(
                        message = context?.getString(R.string.world_chat_error_camera_position_unavailable) ?: "3D camera position is unavailable",
                        clearInput = false,
                    )
                } else {
                    val clampedX = eye.x.coerceIn(0f, 256f)
                    val clampedY = eye.y.coerceIn(0f, 256f)
                    val clampedZ = eye.z.coerceIn(0f, 4096f)
                    val ok = session.teleportLocal(clampedX, clampedY, clampedZ)
                    if (ok) {
                        SlashCommandDispatchResult.Status(
                            context?.getString(R.string.world_chat_status_teleport_camera, clampedX.toInt(), clampedY.toInt(), clampedZ.toInt())
                                ?: "Teleporting to camera (${clampedX.toInt()}, ${clampedY.toInt()}, ${clampedZ.toInt()})",
                        )
                    } else {
                        val msg = if (!session.rlva.canTeleportLocation()) {
                            context?.getString(R.string.world_chat_error_teleport_location_rlva) ?: "Teleporting by location is restricted by RLVa"
                        } else {
                            context?.getString(R.string.world_chat_error_teleport_camera_not_started) ?: "Camera teleport could not be started"
                        }
                        SlashCommandDispatchResult.Error(msg, clearInput = true)
                    }
                }
            }

            is SlashCommandAction.TeleportToResident -> {
                val match = session.nearby.value.firstOrNull {
                    it.id != session.selfId &&
                        it.name?.contains(action.query, ignoreCase = true) == true
                }
                if (match != null) {
                    val ok = session.teleportToAvatar(match.id)
                    if (ok) {
                        SlashCommandDispatchResult.Status(
                            context?.getString(R.string.world_chat_status_teleport_target, match.name ?: action.query)
                                ?: "Teleporting to ${match.name ?: action.query}",
                        )
                    } else {
                        val msg = if (!session.rlva.canTeleportLocation()) {
                            context?.getString(R.string.world_chat_error_teleport_location_rlva) ?: "Teleporting by location is restricted by RLVa"
                        } else {
                            context?.getString(R.string.world_chat_error_teleport_target_failed, match.name ?: action.query)
                                ?: "Could not teleport to ${match.name ?: action.query}"
                        }
                        SlashCommandDispatchResult.Error(msg, clearInput = false)
                    }
                } else {
                    SlashCommandDispatchResult.Error(
                        message = context?.getString(R.string.world_chat_error_no_nearby_resident, action.query) ?: "No nearby resident matching \"${action.query}\"",
                        clearInput = false,
                    )
                }
            }

            is SlashCommandAction.TeleportDestination -> {
                val clampedX = action.x.coerceIn(0f, 256f)
                val clampedY = action.y.coerceIn(0f, 256f)
                val clampedZ = action.z.coerceIn(0f, 4096f)
                if (scope != null) {
                    scope.launch {
                        runCatching {
                            session.teleport(
                                regionName = action.regionName,
                                x = clampedX,
                                y = clampedY,
                                z = clampedZ,
                            )
                        }.onFailure { err ->
                            if (err is CancellationException) throw err
                            val reason = context?.let { err.toUserFacingError(it, fallbackResId = R.string.world_chat_error_region_lookup_failed) } ?: "Region lookup failed"
                            session.appendSystemMessage(
                                context?.getString(R.string.world_chat_error_teleport_region_failed, action.regionName, reason)
                                    ?: "Teleport to \"${action.regionName}\" failed: $reason",
                            )
                        }
                    }
                    SlashCommandDispatchResult.Status(
                        context?.getString(R.string.world_chat_status_teleport_target, action.regionName)
                            ?: "Teleporting to ${action.regionName}",
                    )
                } else {
                    val curRegion = session.region.value?.name
                    if (curRegion != null && curRegion.equals(action.regionName, ignoreCase = true)) {
                        val _ = session.teleportLocal(clampedX, clampedY, clampedZ)
                        SlashCommandDispatchResult.Status(
                            context?.getString(R.string.world_chat_status_teleport_target, action.regionName)
                                ?: "Teleporting to ${action.regionName}",
                        )
                    } else {
                        val msg = context?.getString(R.string.world_chat_error_teleport_region_not_started, action.regionName)
                            ?: "Teleport to \"${action.regionName}\" could not be started"
                        session.appendSystemMessage(msg)
                        SlashCommandDispatchResult.Error(msg, clearInput = true)
                    }
                }
            }

            SlashCommandAction.TeleportHome -> {
                session.teleportHome()
                SlashCommandDispatchResult.Status(context?.getString(R.string.world_chat_status_teleport_home) ?: "Teleporting home")
            }

            SlashCommandAction.SetHomeHere -> {
                session.setHomeHere()
                SlashCommandDispatchResult.Status(context?.getString(R.string.world_chat_status_home_set) ?: "Home location set")
            }

            is SlashCommandAction.CreateLandmarkHere -> {
                session.createLandmarkHere(action.name)
                val label = action.name?.takeIf { it.isNotBlank() }
                SlashCommandDispatchResult.Status(
                    if (label != null) {
                        context?.getString(R.string.world_chat_status_landmark_created_named, label) ?: "Landmark \"$label\" created"
                    } else {
                        context?.getString(R.string.world_chat_status_landmark_created) ?: "Landmark created"
                    },
                )
            }

            SlashCommandAction.StopAutoPilot -> onStopAutoPilot("Auto-Pilot stopped").let {
                SlashCommandDispatchResult.Status(context?.getString(R.string.world_chat_status_autopilot_stopped) ?: "Auto-Pilot stopped")
            }

            is SlashCommandAction.FollowResident -> {
                val match = session.nearby.value.firstOrNull {
                    it.name?.contains(action.query, ignoreCase = true) == true
                }
                if (match != null) {
                    session.startFollowAvatar(match.id, match.name)
                    SlashCommandDispatchResult.Status(
                        context?.getString(R.string.world_chat_status_following, match.name ?: action.query)
                            ?: "Following ${match.name ?: action.query}",
                    )
                } else {
                    SlashCommandDispatchResult.Error(
                        message = context?.getString(R.string.world_chat_error_no_nearby_resident, action.query) ?: "No nearby resident matching \"${action.query}\"",
                        clearInput = false,
                    )
                }
            }

            is SlashCommandAction.LookAtResident -> {
                val match = session.nearby.value.firstOrNull {
                    it.name?.contains(action.query, ignoreCase = true) == true
                }
                if (match != null) {
                    val scenePos = session.scene.findByFullId(match.id)?.position
                    onFocusCameraTarget(
                        scenePos ?: Vec3(
                            match.x.toFloat(),
                            match.y.toFloat(),
                            match.z.toFloat(),
                        ),
                    )
                    SlashCommandDispatchResult.Status(
                        context?.getString(R.string.world_chat_status_looking_at, match.name ?: action.query)
                            ?: "Looking at ${match.name ?: action.query}",
                    )
                } else {
                    SlashCommandDispatchResult.Error(
                        message = context?.getString(R.string.world_chat_error_no_nearby_resident, action.query) ?: "No nearby resident matching \"${action.query}\"",
                        clearInput = false,
                    )
                }
            }

            is SlashCommandAction.SetDrawDistance -> {
                val clamped = onSetDrawDistance(WorldRenderOptimization.clampDrawDistance(action.meters))
                val msg = context?.getString(R.string.world_chat_status_draw_distance_set, clamped.toInt())
                    ?: "Draw distance set to ${clamped.toInt()} m"
                session.appendSystemMessage(msg)
                SlashCommandDispatchResult.Status(msg)
            }

            is SlashCommandAction.SetClientAo -> {
                val enabled = onSetAoEnabled(action.mode)
                val msg = if (enabled) {
                    context?.getString(R.string.world_chat_status_client_ao_enabled) ?: "Client AO enabled"
                } else {
                    context?.getString(R.string.world_chat_status_client_ao_disabled) ?: "Client AO disabled"
                }
                session.appendSystemMessage(msg)
                SlashCommandDispatchResult.Status(msg)
            }

            SlashCommandAction.ClearChat -> {
                onClearChat()
                SlashCommandDispatchResult.Status(context?.getString(R.string.world_chat_status_chat_cleared) ?: "Chat history cleared")
            }

            is SlashCommandAction.EvaluateMath -> {
                val msg = "${action.expression} = ${action.formattedResult}"
                session.appendSystemMessage(msg)
                SlashCommandDispatchResult.Status(msg)
            }
        }
    }.getOrElse { err ->
        if (err is CancellationException) throw err
        SlashCommandDispatchResult.Error(
            message = context?.let { err.toUserFacingError(it, fallbackResId = R.string.world_chat_error_command_failed) } ?: "Command failed",
            clearInput = false,
        )
    }
}

/**
 * A single auto-fading nearby local chat line queued for the collapsed `WorldChatBar` overlay.
 */
internal data class NearbyChatToastItem(
    val entry: ChatEntry,
    val expiresAtMs: Long,
)

/**
 * Pure, JVM-testable queue for transient nearby local chat overlay pills above the collapsed
 * [WorldChatBar]. Suppresses pre-existing scrollback loaded before mount, filters outgoing
 * and muted lines, caps visible items to [maxVisible] (default 3), and auto-expires each line
 * after [timeoutMs] (default 8 seconds).
 */
internal class NearbyChatToastQueue(
    val maxVisible: Int = DEFAULT_MAX_VISIBLE,
    timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    var timeoutMs: Long = timeoutMs.coerceAtLeast(0L)
        private set

    private var initialized = false
    private var lastSeenId: Long = Long.MIN_VALUE
    private val active = ArrayList<NearbyChatToastItem>()

    /** Updates the timeout applied to newly ingested toasts without resetting [lastSeenId]. */
    fun updateTimeoutMs(newTimeoutMs: Long) {
        timeoutMs = newTimeoutMs.coerceAtLeast(0L)
    }

    private fun computeExpiresAtMs(nowMs: Long): Long = if (timeoutMs == Long.MAX_VALUE || nowMs > Long.MAX_VALUE - timeoutMs) {
        Long.MAX_VALUE
    } else {
        nowMs + timeoutMs
    }

    /** Returns a snapshot of currently active toast items from oldest to newest. */
    fun activeItems(): List<NearbyChatToastItem> = active.toList()

    /** Clears active toast items without resetting the high-water mark. */
    fun clear(): List<NearbyChatToastItem> {
        active.clear()
        return emptyList()
    }

    /**
     * Ingests a snapshot of chat entries at [nowMs]. On the first call, records the high-water
     * mark so pre-existing scrollback never triggers fading toasts. When [suppress] is `true`,
     * advances the high-water mark and clears any active toasts so messages read while the
     * mini-feed or full Chat tab is open never replay later.
     */
    fun ingest(
        entries: List<ChatEntry>,
        mutedIds: Set<UUID> = emptySet(),
        nowMs: Long,
        suppress: Boolean = false,
    ): List<NearbyChatToastItem> {
        if (!initialized) {
            initialized = true
            lastSeenId = entries.maxOfOrNull { it.id } ?: Long.MIN_VALUE
            active.clear()
            return emptyList()
        }

        active.removeAll { item ->
            (item.expiresAtMs < Long.MAX_VALUE && item.expiresAtMs <= nowMs) ||
                (item.entry.fromId != null && item.entry.fromId in mutedIds)
        }

        for (entry in entries) {
            if (entry.id <= lastSeenId) continue
            lastSeenId = entry.id
            if (suppress) continue
            if (entry.kind != ChatKind.LOCAL && entry.kind != ChatKind.OBJECT_IM && entry.kind != ChatKind.SYSTEM) {
                continue
            }
            if (entry.outgoing) continue
            if (entry.fromId != null && entry.fromId in mutedIds) continue
            if (entry.text.isBlank()) continue
            active += NearbyChatToastItem(entry = entry, expiresAtMs = computeExpiresAtMs(nowMs))
        }

        if (suppress) {
            active.clear()
            return emptyList()
        }

        while (active.size > maxVisible) {
            active.removeAt(0)
        }
        return active.toList()
    }

    /** Removes all toast items whose expiry timestamp is `<= nowMs` and returns remaining items. */
    fun pruneExpired(nowMs: Long): List<NearbyChatToastItem> {
        active.removeAll { it.expiresAtMs < Long.MAX_VALUE && it.expiresAtMs <= nowMs }
        return active.toList()
    }

    /** Returns milliseconds until the earliest expiring active toast, or `null` when none expire. */
    fun nextExpiryDelayMs(nowMs: Long): Long? {
        val earliest = active.asSequence()
            .map { it.expiresAtMs }
            .filter { it < Long.MAX_VALUE }
            .minOrNull() ?: return null
        return (earliest - nowMs).coerceAtLeast(0L)
    }

    companion object {
        const val DEFAULT_MAX_VISIBLE = 3
        const val DEFAULT_TIMEOUT_MS = 8_000L
    }
}

/**
 * Formats the unread badge label for `world_chat_history_toggle` (`"1"`..`"99"`, `"99+"`),
 * returning `null` when [showFeed] is `true` or [localUnreadCount] is `<= 0`.
 */
internal fun worldChatUnreadBadgeLabel(
    localUnreadCount: Int,
    showFeed: Boolean,
): String? = if (showFeed) null else formatShellBadgeCount(localUnreadCount)

/**
 * Pure visibility gate for the auto-fading nearby chat overlay strip.
 * Hides immediately when the mini-feed is open, a command error banner is visible, or no toasts remain.
 */
internal fun shouldShowNearbyChatOverlay(
    showFeed: Boolean,
    commandError: String?,
    activeToasts: List<NearbyChatToastItem>,
): Boolean = !showFeed && commandError == null && activeToasts.isNotEmpty()

internal fun resolveNearbyChatOverlayEnterTransition(reducedMotion: Boolean): EnterTransition = if (reducedMotion) EnterTransition.None else fadeIn() + expandVertically(expandFrom = Alignment.Bottom)

internal fun resolveNearbyChatOverlayExitTransition(reducedMotion: Boolean): ExitTransition = if (reducedMotion) ExitTransition.None else fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom)

@Composable
private fun rememberWorldChatDictationController(host: ViewerHost): ChatVoiceDictationController {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val controller = remember(
        context,
        host.session.voice,
        host.spokenReadout,
        host.audioFocusCoordinator,
        host.systemAudioPolicyGate,
    ) {
        ChatVoiceDictationController(
            context = context,
            voiceController = host.session.voice,
            onListeningStateChanged = host.spokenReadout::onDictationStateChanged,
            audioFocusCoordinator = host.audioFocusCoordinator,
            systemAudioPolicyGate = host.systemAudioPolicyGate,
        )
    }
    DisposableEffect(lifecycleOwner, controller) {
        lifecycleOwner.lifecycle.addObserver(controller)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(controller)
            controller.release()
        }
    }
    return controller
}

/**
 * Persistent bottom local-chat dock for the 3D `WorldScreen`.
 * Lets residents speak in local chat (`Say`, `Shout`, `Whisper`, or `/channel`), view recent
 * nearby lines in a compact collapsible feed, and always stays flush above the soft keyboard
 * via the host shell's edge-to-edge IME insets.
 */
@Composable
fun WorldChatBar(
    host: ViewerHost,
    focusRequester: FocusRequester,
    onOpenFullChat: () -> Unit,
    modifier: Modifier = Modifier,
    onMessageSent: () -> Unit = {},
    onDismissed: () -> Unit = {},
    compactLayout: Boolean = false,
    feedExpanded: Boolean? = null,
    onFeedExpandedChange: ((Boolean) -> Unit)? = null,
    onInputBarHeightChanged: ((Int) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val pack = LocalLinkpointLayout.current
    val look = LocalLinkpointLook.current
    val context = LocalContext.current
    val performHaptic = rememberHapticPerformer()
    val focusManager = LocalFocusManager.current
    val reducedMotion = rememberReducedMotionEnabled()

    val allChat by host.session.chat.collectAsState()
    val mutedIds by host.session.mutedIds.collectAsState()
    val connState by host.session.state.collectAsState()
    val chatScreenVisible by host.chatScreenVisible.collectAsState()
    val chatUnread by host.session.chatUnreadState.collectAsState()
    val autoSendDictatedChat by host.autoSendDictatedChat.collectAsState()
    val chatBarCommandLineEnabled by host.chatBarCommandLineEnabled.collectAsState()
    val localAutoTranslate by host.chatTranslationLocalAuto.collectAsState()
    val targetLanguage by host.chatTranslationTargetLanguage.collectAsState()
    val translationStates by host.chatTranslationController.messageStates.collectAsState()
    val detectedLanguages by host.chatTranslationController.conversationDetectedLanguages.collectAsState()
    val pendingDownloadPrompt by host.chatTranslationController.pendingDownloadPrompt.collectAsState()

    val speechRecognitionAvailable = remember(context) {
        AndroidSpeechRecognizerClient.isRecognitionAvailable(context)
    }
    val dictationController = rememberWorldChatDictationController(host)
    val dictationState by dictationController.state.collectAsState()

    val localLines = remember(allChat, mutedIds) {
        allChat
            .asSequence()
            .filter { it.kind == ChatKind.LOCAL || it.kind == ChatKind.OBJECT_IM || it.kind == ChatKind.SYSTEM }
            .filter { entry -> entry.fromId == null || entry.fromId !in mutedIds }
            .toList()
    }
    val recentLocalLines = remember(localLines) { localLines.takeLast(12) }

    LaunchedEffect(localAutoTranslate, targetLanguage, recentLocalLines) {
        if (localAutoTranslate) {
            recentLocalLines.forEach { entry ->
                if (!entry.outgoing && entry.kind != ChatKind.SYSTEM) {
                    host.chatTranslationController.autoTranslateIncoming(
                        conversationId = ChatTranslationController.LOCAL_CONVERSATION_ID,
                        messageId = entry.id,
                        rawText = entry.text,
                        isOutgoing = false,
                        isSystemMessage = false,
                    )
                }
            }
        }
    }

    var text by rememberSaveable { mutableStateOf("") }
    var range by rememberSaveable { mutableStateOf(LocalChatRange.SAY) }
    val detectedLocalLanguage = detectedLanguages[ChatTranslationController.LOCAL_CONVERSATION_ID]
    var replyTranslateEnabled by rememberSaveable { mutableStateOf(false) }
    var selectedReplyLanguage by rememberSaveable { mutableStateOf<String?>(null) }
    var showReplyLanguagePicker by remember { mutableStateOf(false) }
    val effectiveReplyLanguage = selectedReplyLanguage
        ?: detectedLocalLanguage?.takeIf { it != targetLanguage }
        ?: if (targetLanguage == "en") "es" else "en"
    val outgoingPreview = rememberOutgoingTranslationPreview(
        host = host,
        enabled = replyTranslateEnabled,
        draftText = text,
        replyLanguageCode = effectiveReplyLanguage,
        isLocalChat = true,
    )
    var internalShowFeed by rememberSaveable { mutableStateOf(false) }
    val showFeed = feedExpanded ?: internalShowFeed
    fun setShowFeed(expanded: Boolean) {
        internalShowFeed = expanded
        onFeedExpandedChange?.invoke(expanded)
    }
    var inputFocused by remember { mutableStateOf(false) }
    var commandError by rememberSaveable { mutableStateOf<String?>(null) }
    var dictationBaseText by rememberSaveable { mutableStateOf("") }
    var lastHandledDictationSeq by remember(dictationController) { mutableLongStateOf(0L) }

    LaunchedEffect(text, inputFocused, connState, chatBarCommandLineEnabled) {
        val shouldType = connState == ConnectionState.CONNECTED &&
            inputFocused &&
            text.isNotBlank() &&
            !text.trimStart().startsWith("/") &&
            !isViewerChatBarCommandInput(text, chatBarCommandLineEnabled)
        if (shouldType) {
            host.session.setLocalChatTyping(true)
            delay(TYPING_IDLE_TIMEOUT_MS)
            host.session.setLocalChatTyping(false)
        } else {
            host.session.setLocalChatTyping(false)
        }
    }
    DisposableEffect(host) {
        onDispose {
            host.session.setLocalChatTyping(false)
        }
    }

    val chatAnnounceLabels = chatAnnouncementLabels()
    val coalescer = remember(chatAnnounceLabels) { ChatAnnouncementCoalescer(labels = chatAnnounceLabels) }
    var liveChatAnnouncement by remember { mutableStateOf("") }
    var pendingVersion by remember { mutableIntStateOf(0) }
    var slashStatusAnnouncement by remember { mutableStateOf("") }
    var slashErrorAnnouncement by remember { mutableStateOf("") }
    val suppressChatSpeech = inputFocused || chatScreenVisible

    val accessibilityManager = LocalAccessibilityManager.current
    val toastTimeoutMs = resolveAccessibleTimeoutMs(
        baseTimeoutMs = NearbyChatToastQueue.DEFAULT_TIMEOUT_MS,
        accessibilityManager = accessibilityManager,
        containsText = true,
        containsControls = true,
    )
    val toastQueue = remember(host.session) { NearbyChatToastQueue(timeoutMs = toastTimeoutMs) }
    SideEffect {
        toastQueue.updateTimeoutMs(toastTimeoutMs)
    }
    var activeToasts by remember(host.session) { mutableStateOf<List<NearbyChatToastItem>>(emptyList()) }
    val privacyShield by host.privacyShieldState.collectAsState()

    fun openMiniFeed() {
        setShowFeed(true)
        activeToasts = toastQueue.clear()
        host.session.markLocalChatRead()
    }

    LaunchedEffect(localLines, mutedIds, showFeed, chatScreenVisible) {
        activeToasts = toastQueue.ingest(
            entries = localLines,
            mutedIds = mutedIds,
            nowMs = System.currentTimeMillis(),
            suppress = showFeed || chatScreenVisible,
        )
    }

    LaunchedEffect(activeToasts) {
        while (true) {
            val waitMs = toastQueue.nextExpiryDelayMs(System.currentTimeMillis()) ?: break
            if (waitMs > 0L) {
                delay(waitMs)
            }
            val pruned = toastQueue.pruneExpired(System.currentTimeMillis())
            if (pruned != activeToasts) {
                activeToasts = pruned
                break
            }
            delay(16L)
        }
    }

    LaunchedEffect(showFeed, localLines) {
        if (showFeed) {
            host.session.markLocalChatRead()
        }
    }

    LaunchedEffect(localLines, mutedIds, suppressChatSpeech) {
        if (coalescer.ingest(localLines, mutedIds, suppress = suppressChatSpeech)) {
            val now = System.currentTimeMillis()
            val immediate = coalescer.flush(now)
            if (immediate != null) {
                liveChatAnnouncement = immediate
            } else {
                pendingVersion++
            }
        }
    }

    LaunchedEffect(pendingVersion, suppressChatSpeech) {
        if (suppressChatSpeech) {
            coalescer.discardPending()
        } else if (coalescer.hasPending) {
            val waitMs = coalescer.remainingDelayMs(System.currentTimeMillis())
            if (waitMs > 0L) delay(waitMs)
            if (!inputFocused && !chatScreenVisible) {
                coalescer.flush(System.currentTimeMillis(), force = true)?.let {
                    liveChatAnnouncement = it
                }
            }
        }
    }

    val shape: Shape = look.inputShape
    val feedShape: Shape = look.feedShape
    val containerColor = look.panelSurface.copy(alpha = 0.90f)
    val border: BorderStroke = if (
        pack.navChrome == NavChrome.WINAMP_CLASSIC || pack.navChrome == NavChrome.WIN95_CLASSIC
    ) {
        BorderStroke(0.5.dp, Color.Transparent)
    } else {
        BorderStroke(
            width = look.controlBorderWidth,
            color = if (inputFocused) look.inputFocusedBorder else look.inputUnfocusedBorder,
        )
    }

    val scope = rememberCoroutineScope()
    val canSend = connState == ConnectionState.CONNECTED && text.isNotBlank()
    val autoReplace = rememberChatAutoReplaceController(
        host = host,
        text = text,
        onTextChange = {
            text = it
            commandError = null
        },
        isLocalChat = true,
    )
    val composerAssist = rememberChatComposerAssistController(host, ChatDraftKey.Local, autoReplace)

    fun sendCurrentMessage(overrideText: String = text) {
        if (dictationState is DictationState.Listening) {
            dictationController.cancel()
        }
        if (connState != ConnectionState.CONNECTED) return
        host.session.setLocalChatTyping(false)
        val expandedText = autoReplace.expandForSend(overrideText)
        val payloadText = if (
            replyTranslateEnabled &&
            overrideText == text &&
            !isViewerChatBarCommandInput(expandedText, chatBarCommandLineEnabled) &&
            !outgoingPreview.isExcluded &&
            !outgoingPreview.translatedText.isNullOrBlank()
        ) {
            outgoingPreview.translatedText
        } else {
            expandedText
        }
        fun finishSentInput() {
            composerAssist.recordSent(expandedText)
            text = ""
            autoReplace.resetTransientState()
            focusManager.clearFocus()
            onMessageSent()
        }
        when (val result = dispatchChatOrSlashCommand(host, payloadText, range, scope, context = context)) {
            SlashCommandDispatchResult.Ignored -> {
                commandError = validateSlashCommandError(
                    raw = payloadText,
                    range = range,
                    commandLineEnabled = chatBarCommandLineEnabled,
                )
            }

            SlashCommandDispatchResult.ChatSent -> {
                slashErrorAnnouncement = ""
                commandError = null
                performHaptic(HapticEffect.CONFIRM)
                finishSentInput()
            }

            is SlashCommandDispatchResult.Status -> {
                slashErrorAnnouncement = ""
                slashStatusAnnouncement = result.message
                commandError = null
                performHaptic(HapticEffect.CONFIRM)
                finishSentInput()
            }

            is SlashCommandDispatchResult.Error -> {
                slashErrorAnnouncement = result.message
                commandError = result.message
                if (result.clearInput) finishSentInput()
            }
        }
    }

    val micPermissionDeniedMsg = stringResource(R.string.world_world_chat_bar_dictate_permission_denied)
    fun startDictation() {
        dictationBaseText = text
        commandError = null
        slashErrorAnnouncement = ""
        performHaptic(HapticEffect.TOGGLE_ON)
        dictationController.startListening()
    }

    val dictateMicRequester = rememberMicrophonePermissionRequester(
        host = host,
        reason = MicrophonePermissionReason.DICTATION,
    )

    LaunchedEffect(dictationState) {
        when (val ds = dictationState) {
            is DictationState.Listening -> {
                if (ds.partialText.isNotEmpty()) {
                    text = mergeDictatedText(dictationBaseText, ds.partialText)
                    commandError = null
                }
            }

            is DictationState.Result -> {
                if (ds.sequence != lastHandledDictationSeq) {
                    lastHandledDictationSeq = ds.sequence
                    val merged = mergeDictatedText(dictationBaseText, ds.finalText)
                    text = merged
                    commandError = null
                    dictationController.acknowledgeOutcome()
                    if (autoSendDictatedChat && connState == ConnectionState.CONNECTED && merged.isNotBlank()) {
                        sendCurrentMessage(overrideText = merged)
                    } else {
                        performHaptic(HapticEffect.CONFIRM)
                    }
                }
            }

            is DictationState.Error -> {
                if (ds.sequence != lastHandledDictationSeq) {
                    lastHandledDictationSeq = ds.sequence
                    performHaptic(HapticEffect.REJECT)
                    val dictationError = ds.message.asString(context)
                    commandError = dictationError
                    slashErrorAnnouncement = dictationError
                    dictationController.acknowledgeOutcome()
                }
            }

            DictationState.Idle -> Unit
        }
    }

    if (!chatScreenVisible) {
        pendingDownloadPrompt?.let { prompt ->
            ModelDownloadConfirmationDialog(
                prompt = prompt,
                onConfirm = { host.chatTranslationController.confirmPendingModelDownload(allowMetered = true) },
                onDismiss = { host.chatTranslationController.dismissPendingModelDownload() },
            )
        }
    }

    if (showReplyLanguagePicker) {
        TranslationTargetLanguageSheet(
            selectedCode = effectiveReplyLanguage,
            onSelect = { code ->
                selectedReplyLanguage = code
                showReplyLanguagePicker = false
            },
            onDismiss = { showReplyLanguagePicker = false },
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("world_chat_bar"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (liveChatAnnouncement.isNotBlank()) {
            Box(
                modifier = Modifier
                    .size(1.dp)
                    .linkpointPoliteStatus(liveChatAnnouncement)
                    .testTag("world_chat_live_region"),
            )
        }
        if (slashStatusAnnouncement.isNotBlank()) {
            Box(
                modifier = Modifier
                    .size(1.dp)
                    .linkpointPoliteStatus(slashStatusAnnouncement)
                    .testTag("world_chat_slash_status"),
            )
        }
        if (slashErrorAnnouncement.isNotBlank()) {
            Box(
                modifier = Modifier
                    .size(1.dp)
                    .linkpointAssertiveAlert(slashErrorAnnouncement)
                    .testTag("world_chat_slash_error"),
            )
        }
        // Auto-fading nearby local chat overlay strip above the collapsed 3D chat bar.
        // Never attaches a live region; TalkBack relies exclusively on world_chat_live_region.
        val overlayEnter = resolveNearbyChatOverlayEnterTransition(reducedMotion)
        val overlayExit = resolveNearbyChatOverlayExitTransition(reducedMotion)
        AnimatedVisibility(
            visible = shouldShowNearbyChatOverlay(
                showFeed = showFeed,
                commandError = commandError,
                activeToasts = activeToasts,
            ),
            enter = overlayEnter,
            exit = overlayExit,
        ) {
            NearbyChatOverlayStrip(
                toasts = activeToasts,
                translationStates = translationStates,
                privacyShieldActive = privacyShield.isActive,
                shape = feedShape,
                onTapToast = {
                    performHaptic(HapticEffect.CHIP_TAP)
                    openMiniFeed()
                },
            )
        }

        // Collapsible compact recent local chat overlay directly above the 3D chat bar.
        AnimatedVisibility(
            visible = showFeed,
            enter = overlayEnter,
            exit = overlayExit,
        ) {
            WorldChatMiniFeed(
                lines = recentLocalLines,
                translationStates = translationStates,
                containerColor = containerColor,
                border = border,
                shape = feedShape,
                onOpenFullChat = {
                    focusManager.clearFocus()
                    onOpenFullChat()
                },
                onLinkClick = { uri, sender ->
                    focusManager.clearFocus()
                    host.handleViewerUri(uri, sourceLabel = sender)
                },
            )
        }

        val listeningState = dictationState as? DictationState.Listening
        if (listeningState != null) {
            val listeningLabel = if (listeningState.voiceMicTemporarilyMuted) {
                stringResource(R.string.world_world_chat_bar_dictate_listening_voice_muted)
            } else {
                stringResource(R.string.world_world_chat_bar_dictate_listening)
            }
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.primaryContainer,
                contentColor = cs.onPrimaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("world_chat_dictate_status")
                    .linkpointPoliteStatus(listeningLabel),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = listeningLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        WorldChatBarBanners(
            commandError = commandError,
            autoReplace = autoReplace,
            composerAssist = composerAssist,
            replyTranslateEnabled = replyTranslateEnabled,
            effectiveReplyLanguage = effectiveReplyLanguage,
            outgoingPreview = outgoingPreview,
            onPickLanguage = { showReplyLanguagePicker = true },
            onCloseReplyTranslate = { replyTranslateEnabled = false },
        )

        val chatBarModifier = when (pack.navChrome) {
            NavChrome.LIQUID_GLASS ->
                Modifier
                    .fillMaxWidth()
                    .themedLiquidGlass(cornerRadius = 999.dp, alpha = 0.80f, refractionStrength = 0.9f)

            NavChrome.WINAMP_CLASSIC, NavChrome.WIN95_CLASSIC ->
                Modifier
                    .fillMaxWidth()
                    .bevel3DFrame(raised = true, thickness = 1.5.dp)

            NavChrome.FRUTIGER_AERO ->
                Modifier
                    .fillMaxWidth()
                    .frutigerAeroGloss(cornerRadius = 28.dp, tint = cs.surfaceContainerHigh)

            else -> Modifier.fillMaxWidth()
        }

        Surface(
            shape = shape,
            color = if (pack.navChrome == NavChrome.LIQUID_GLASS) Color.Transparent else containerColor,
            contentColor = cs.onSurface,
            border = if (pack.navChrome == NavChrome.LIQUID_GLASS) null else border,
            tonalElevation = if (pack.navChrome == NavChrome.BOTTOM_DOCK || pack.navChrome == NavChrome.ORBITAL_HUD) 4.dp else 0.dp,
            modifier = chatBarModifier.then(
                if (onInputBarHeightChanged != null) {
                    Modifier.onSizeChanged { onInputBarHeightChanged(it.height) }
                } else {
                    Modifier
                },
            ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // Toggle recent local chat mini-feed overlay with unread local badge
                val unreadLocalCount = chatUnread.localCount
                val unreadBadgeLabel = worldChatUnreadBadgeLabel(
                    localUnreadCount = unreadLocalCount,
                    showFeed = showFeed,
                )
                val historyToggleDescription = when {
                    showFeed -> stringResource(R.string.world_chat_history_hide_cd)

                    unreadLocalCount > 0 -> pluralStringResource(
                        R.plurals.world_chat_history_show_unread_cd,
                        unreadLocalCount,
                        unreadLocalCount,
                    )

                    else -> stringResource(R.string.world_chat_history_show_cd)
                }
                ThemedIconButton(
                    onClick = {
                        performHaptic(HapticEffect.CHIP_TAP)
                        if (showFeed) {
                            setShowFeed(false)
                        } else {
                            openMiniFeed()
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("world_chat_history_toggle"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Chat,
                            contentDescription = historyToggleDescription,
                            tint = if (showFeed) cs.primary else cs.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                        if (unreadBadgeLabel != null) {
                            Surface(
                                shape = look.badgeShape,
                                color = cs.primaryContainer,
                                contentColor = cs.onPrimaryContainer,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 8.dp, y = (-6).dp)
                                    .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                                    .clearAndSetSemantics {}
                                    .testTag("world_chat_history_unread_badge"),
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                ) {
                                    Text(
                                        text = unreadBadgeLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }

                val activeChannelLabel = resolveWorldChatChannelLabel(text, range)
                val activeInputDescription = resolveWorldChatInputDescription(text, range)

                // Cycle Say / Shout / Whisper local range (stacked with active channel on narrow phones < 420dp)
                val rangeAccent = when (range) {
                    LocalChatRange.SAY -> cs.primaryContainer
                    LocalChatRange.SHOUT -> cs.tertiaryContainer
                    LocalChatRange.WHISPER -> cs.secondaryContainer
                }
                val rangeOnAccent = when (range) {
                    LocalChatRange.SAY -> cs.onPrimaryContainer
                    LocalChatRange.SHOUT -> cs.onTertiaryContainer
                    LocalChatRange.WHISPER -> cs.onSecondaryContainer
                }
                val rangeShortLabel = stringResource(range.shortLabelRes)
                val rangeLabel = if (pack.uppercaseHeaders) rangeShortLabel.uppercase() else rangeShortLabel
                if (compactLayout) {
                    val rangeChannelCd = stringResource(R.string.social_world_chat_range_channel_cd, rangeShortLabel, activeChannelLabel)
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .audioClickable(role = Role.Button) {
                                performHaptic(HapticEffect.CHIP_TAP)
                                range = range.next()
                            }
                            .semantics { contentDescription = rangeChannelCd }
                            .padding(vertical = 4.dp)
                            .testTag("world_chat_range_toggle"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = rangeAccent,
                            contentColor = rangeOnAccent,
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    text = rangeLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = activeChannelLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = rangeOnAccent.copy(alpha = 0.85f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("world_chat_channel_label"),
                                )
                            }
                        }
                    }
                } else {
                    val rangeOnlyCd = stringResource(R.string.social_world_chat_range_cd, rangeShortLabel)
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .audioClickable(role = Role.Button) {
                                performHaptic(HapticEffect.CHIP_TAP)
                                range = range.next()
                            }
                            .semantics {
                                contentDescription = rangeOnlyCd
                            }
                            .padding(horizontal = 2.dp, vertical = 8.dp)
                            .testTag("world_chat_range_toggle"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = rangeAccent,
                            contentColor = rangeOnAccent,
                        ) {
                            Text(
                                text = rangeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            )
                        }
                    }
                }

                // Local chat text field with persistent compact channel label
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .padding(horizontal = if (compactLayout) 2.dp else 4.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (!compactLayout) {
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = cs.surfaceContainerHighest.copy(alpha = 0.72f),
                            contentColor = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("world_chat_channel_label"),
                        ) {
                            Text(
                                text = activeChannelLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (text.isEmpty()) {
                            Text(
                                text = stringResource(range.placeholderRes),
                                style = MaterialTheme.typography.bodyMedium,
                                color = lp.mutedOnSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = autoReplace.fieldValue,
                            onValueChange = {
                                if (dictationState is DictationState.Listening) {
                                    dictationController.cancel()
                                }
                                composerAssist.onFieldValueChange(it)
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = cs.onSurface),
                            cursorBrush = SolidColor(cs.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = {
                                    if (canSend) sendCurrentMessage()
                                },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester)
                                .worldTextInputFocus(host.worldInput)
                                .onPreviewKeyEvent { keyEvent ->
                                    if (keyEvent.type == KeyEventType.KeyDown && keyEvent.key == Key.Escape) {
                                        focusManager.clearFocus()
                                        onDismissed()
                                        true
                                    } else {
                                        composerAssist.handlePreviewKeyEvent(keyEvent)
                                    }
                                }
                                .onFocusChanged { focusState ->
                                    val wasFocused = inputFocused
                                    inputFocused = focusState.isFocused
                                    if (wasFocused && !focusState.isFocused) {
                                        onDismissed()
                                    }
                                }
                                .semantics {
                                    contentDescription = activeInputDescription
                                    commandError?.let { error(it) }
                                }
                                .testTag("world_chat_input"),
                        )
                    }
                }

                val isListening = dictationState is DictationState.Listening
                val dictateStateLabel = if (isListening) {
                    stringResource(R.string.world_world_chat_bar_dictate_state_listening)
                } else {
                    stringResource(R.string.world_world_chat_bar_dictate_state_idle)
                }
                val dictateActionLabel = if (isListening) {
                    stringResource(R.string.world_world_chat_bar_dictate_stop)
                } else {
                    stringResource(R.string.world_world_chat_bar_dictate_start)
                }
                val translateActionLabel = stringResource(R.string.social_chat_reply_translate_toggle_cd)
                val onDictateClick: () -> Unit = {
                    if (isListening) {
                        performHaptic(HapticEffect.TOGGLE_OFF)
                        dictationController.stopListening()
                    } else {
                        dictateMicRequester.request(
                            onGranted = { startDictation() },
                            onDenied = {
                                performHaptic(HapticEffect.REJECT)
                                commandError = micPermissionDeniedMsg
                                slashErrorAnnouncement = micPermissionDeniedMsg
                            },
                        )
                    }
                }
                val onTranslateToggleClick: () -> Unit = {
                    performHaptic(HapticEffect.CHIP_TAP)
                    replyTranslateEnabled = !replyTranslateEnabled
                }

                if (compactLayout) {
                    // Compact phones (< 420dp): keep primary row at 3 x 48dp buttons (history,
                    // stacked range+channel, and a single trailing send/overflow slot) so the text
                    // field retains >= 180dp on 360dp phones.
                    var compactOverflowExpanded by remember { mutableStateOf(false) }
                    if (text.isNotBlank() && !isListening) {
                        ThemedIconButton(
                            onClick = { sendCurrentMessage() },
                            enabled = canSend,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("world_chat_send"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = stringResource(R.string.social_world_chat_send_local_cd),
                                tint = if (canSend) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.45f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    } else {
                        Box {
                            ThemedIconButton(
                                onClick = {
                                    performHaptic(HapticEffect.CHIP_TAP)
                                    compactOverflowExpanded = true
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("world_chat_overflow_toggle"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.MoreVert,
                                    contentDescription = stringResource(R.string.inventory_preview_more_actions),
                                    tint = when {
                                        isListening -> cs.error
                                        replyTranslateEnabled -> cs.primary
                                        else -> cs.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            ThemedDropdownMenu(
                                expanded = compactOverflowExpanded,
                                onDismissRequest = { compactOverflowExpanded = false },
                                modifier = Modifier.testTag("world_chat_overflow_menu"),
                            ) {
                                if (speechRecognitionAvailable) {
                                    ThemedDropdownMenuItem(
                                        text = { Text(dictateActionLabel) },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = if (isListening) Icons.Filled.Stop else Icons.Filled.Mic,
                                                contentDescription = null,
                                                tint = if (isListening) cs.error else cs.onSurfaceVariant,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        },
                                        onClick = {
                                            compactOverflowExpanded = false
                                            onDictateClick()
                                        },
                                        playInteractionSound = false,
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .semantics { stateDescription = dictateStateLabel }
                                            .testTag("world_chat_dictate"),
                                    )
                                }
                                ThemedDropdownMenuItem(
                                    text = { Text(translateActionLabel) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.Translate,
                                            contentDescription = null,
                                            tint = if (replyTranslateEnabled) cs.primary else cs.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    },
                                    selected = replyTranslateEnabled,
                                    onClick = {
                                        compactOverflowExpanded = false
                                        onTranslateToggleClick()
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("world_chat_translate_toggle"),
                                )
                            }
                        }
                    }
                } else {
                    // Push-to-dictate microphone button (hidden when SpeechRecognizer is unavailable)
                    if (speechRecognitionAvailable) {
                        ThemedIconButton(
                            onClick = onDictateClick,
                            playInteractionSound = false,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics { stateDescription = dictateStateLabel }
                                .testTag("world_chat_dictate"),
                        ) {
                            Icon(
                                imageVector = if (isListening) Icons.Filled.Stop else Icons.Filled.Mic,
                                contentDescription = dictateActionLabel,
                                tint = if (isListening) cs.error else cs.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    // Outgoing reply translation toggle
                    ThemedIconButton(
                        onClick = onTranslateToggleClick,
                        checked = replyTranslateEnabled,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("world_chat_translate_toggle"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Translate,
                            contentDescription = translateActionLabel,
                            tint = if (replyTranslateEnabled) cs.primary else cs.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    // Send button
                    ThemedIconButton(
                        onClick = { sendCurrentMessage() },
                        enabled = canSend,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("world_chat_send"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = stringResource(R.string.social_world_chat_send_local_cd),
                            tint = if (canSend) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

internal fun formatNearbyChatToastPreview(
    entry: ChatEntry,
    translatedBody: String?,
    privacyShieldActive: Boolean,
    redactedSender: String,
    redactedBody: String,
    labels: ChatAnnouncementLabels = ChatAnnouncementLabels(),
): Pair<String, String> = if (privacyShieldActive) {
    redactedSender to redactedBody
} else {
    val sender = AccessibleControlsDefaults.formatChatSenderHeader(entry, labels)
    val body = translatedBody ?: AccessibleControlsDefaults.formatChatBodyText(entry, labels)
    sender to body
}

@Composable
private fun NearbyChatOverlayStrip(
    toasts: List<NearbyChatToastItem>,
    translationStates: Map<Long, MessageTranslationState>,
    privacyShieldActive: Boolean,
    shape: Shape,
    onTapToast: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val pack = LocalLinkpointLayout.current
    val look = LocalLinkpointLook.current
    val chatAnnounceLabels = chatAnnouncementLabels()
    val openHistoryActionLabel = stringResource(R.string.world_chat_toast_open_history_action)
    val redactedSender = stringResource(R.string.privacy_shield_redacted_chat_sender)
    val redactedBody = stringResource(R.string.privacy_shield_redacted_chat_body)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("world_chat_fading_overlay"),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val count = toasts.size
        toasts.forEachIndexed { index, toast ->
            val ageFromNewest = (count - 1 - index).coerceAtLeast(0)
            val surfaceAlpha = when (ageFromNewest) {
                0 -> 0.88f
                1 -> 0.80f
                else -> 0.72f
            }
            val borderAlpha = when (ageFromNewest) {
                0 -> 0.55f
                1 -> 0.45f
                else -> 0.35f
            }
            val translationState = translationStates[toast.entry.id]
            val translatedBody = if (
                translationState is MessageTranslationState.Translated &&
                !translationState.showingOriginal
            ) {
                translationState.translatedText
            } else {
                null
            }
            val (sender, body) = formatNearbyChatToastPreview(
                entry = toast.entry,
                translatedBody = translatedBody,
                privacyShieldActive = privacyShieldActive,
                redactedSender = redactedSender,
                redactedBody = redactedBody,
                labels = chatAnnounceLabels,
            )
            val pillBorder: BorderStroke = if (
                pack.navChrome == NavChrome.WINAMP_CLASSIC || pack.navChrome == NavChrome.WIN95_CLASSIC
            ) {
                BorderStroke(0.5.dp, Color.Transparent)
            } else {
                BorderStroke(
                    width = look.controlBorderWidth,
                    color = look.inputUnfocusedBorder.copy(alpha = borderAlpha),
                )
            }
            val pillChromeModifier = when (pack.navChrome) {
                NavChrome.WINAMP_CLASSIC, NavChrome.WIN95_CLASSIC ->
                    Modifier.bevel3DFrame(raised = true, thickness = 1.dp)

                else -> Modifier
            }

            Surface(
                shape = shape,
                color = look.panelSurface.copy(alpha = surfaceAlpha),
                contentColor = cs.onSurface,
                border = pillBorder,
                modifier = Modifier
                    .padding(end = 24.dp)
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .then(pillChromeModifier)
                    .clip(shape)
                    .audioClickable(
                        role = Role.Button,
                        onClickLabel = openHistoryActionLabel,
                        onClick = onTapToast,
                    )
                    .semantics(mergeDescendants = true) {}
                    .testTag("world_chat_toast_item_${toast.entry.id}"),
            ) {
                val formattedLine = buildAnnotatedString {
                    withStyle(
                        SpanStyle(
                            color = cs.secondary,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    ) {
                        append("$sender: ")
                    }
                    append(body)
                }
                Box(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = formattedLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun WorldChatMiniFeed(
    lines: List<ChatEntry>,
    translationStates: Map<Long, MessageTranslationState>,
    containerColor: Color,
    border: BorderStroke,
    shape: Shape,
    onOpenFullChat: () -> Unit,
    onLinkClick: (uri: String, sender: String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val chatAnnounceLabels = chatAnnouncementLabels()
    val listState = rememberLazyListState()
    val scrollItems = remember(lines) {
        lines.map { TranscriptScrollItem(id = it.id, isOutgoing = it.outgoing) }
    }
    val autoScroll = rememberTranscriptAutoScrollState(
        listState = listState,
        items = scrollItems,
        animateScroll = false,
    )
    Surface(
        shape = shape,
        color = containerColor,
        contentColor = cs.onSurface,
        border = border,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("world_chat_feed"),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(cs.surfaceContainerHighest.copy(alpha = 0.35f))
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.world_world_chat_bar_local_chat),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.primary,
                )
                ThemedButton(
                    onClick = onOpenFullChat,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("world_chat_open_full"),
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(stringResource(R.string.world_world_chat_bar_full_chat), style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            if (lines.isEmpty()) {
                Text(
                    text = stringResource(R.string.world_world_chat_bar_no_nearby_chat_yet),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
            } else {
                Box(Modifier.fillMaxWidth()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 144.dp)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(lines, key = { it.id }) { entry ->
                            val sender = AccessibleControlsDefaults.formatChatSenderHeader(
                                entry,
                                chatAnnounceLabels,
                            )
                            val body = AccessibleControlsDefaults.formatChatBodyText(
                                entry,
                                chatAnnounceLabels,
                            )
                            val translationState = translationStates[entry.id]
                            val translatedActive = translationState is MessageTranslationState.Translated &&
                                !translationState.showingOriginal
                            val displayBody = if (translatedActive) {
                                translationState.translatedText
                            } else {
                                body
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics(mergeDescendants = true) {},
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "$sender:",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (entry.outgoing) cs.primary else cs.tertiary,
                                    maxLines = 1,
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    LinkifiedMessageText(
                                        messageId = entry.id,
                                        rawText = displayBody,
                                        onLinkClick = { uri -> onLinkClick(uri, sender) },
                                        modifier = Modifier.fillMaxWidth(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurface,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (translatedActive) {
                                        Text(
                                            text = stringResource(
                                                R.string.social_chat_translated_from,
                                                SupportedTranslationLanguages.displayNameFor(translationState.sourceLanguage),
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.testTag("world_chat_feed_translated_${entry.id}"),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    TranscriptJumpToBottomPill(
                        visible = autoScroll.showJumpPill,
                        unreadBelowCount = autoScroll.unreadBelowCount,
                        onClick = autoScroll.jumpToBottom,
                        compact = true,
                        testTag = "world_chat_jump_to_bottom_pill",
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 8.dp, bottom = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun WorldChatBarBanners(
    commandError: String?,
    autoReplace: ChatAutoReplaceController,
    composerAssist: ChatComposerAssistController,
    replyTranslateEnabled: Boolean,
    effectiveReplyLanguage: String,
    outgoingPreview: OutgoingTranslationPreviewState,
    onPickLanguage: () -> Unit,
    onCloseReplyTranslate: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    commandError?.let { err ->
        Surface(
            shape = MaterialTheme.shapes.small,
            color = cs.errorContainer,
            contentColor = cs.onErrorContainer,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("world_chat_error")
                .linkpointAssertiveAlert(),
        ) {
            Text(
                text = err,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }

    ChatAutoReplaceUndoBanner(
        edit = autoReplace.pendingUndo,
        onUndo = autoReplace.onUndo,
    )

    if (replyTranslateEnabled) {
        OutgoingTranslationPreviewStrip(
            replyLanguageCode = effectiveReplyLanguage,
            previewState = outgoingPreview,
            onPickLanguage = onPickLanguage,
            onClose = onCloseReplyTranslate,
        )
    }

    ChatComposerAssistStrip(
        controller = composerAssist,
    )
}
