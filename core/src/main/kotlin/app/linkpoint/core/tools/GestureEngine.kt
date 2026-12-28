package app.linkpoint.core.tools

import java.util.UUID

/** One step inside a decoded Second Life gesture asset (`AssetType = 21`). */
sealed class GestureStep {
    data class Animation(val name: String, val assetId: UUID, val stop: Boolean = false) : GestureStep()
    data class Sound(val name: String, val assetId: UUID) : GestureStep()
    data class Chat(val text: String) : GestureStep()
    data class Wait(
        val waitSeconds: Float,
        val waitForAnimations: Boolean = false,
        val waitForTime: Boolean = waitSeconds > 0f,
    ) : GestureStep()
}

/** A decoded Second Life gesture asset. */
data class GestureAsset(
    val version: Int = 2,
    val key: Int = 0,
    val mask: Int = 0,
    val trigger: String = "",
    val replaceWith: String = "",
    val steps: List<GestureStep> = emptyList(),
)

/** An active gesture tracked by the session (from login `gestures` list or `ActivateGestures`). */
data class ActiveGesture(
    val itemId: UUID,
    val assetId: UUID,
    val name: String = "",
    val trigger: String = "",
    val replaceWith: String = "",
    val steps: List<GestureStep> = emptyList(),
    val loaded: Boolean = false,
    val key: Int = 0,
    val mask: Int = 0,
)

/** Result of matching all active chat gesture triggers in a single outgoing message. */
data class ChatTriggerMatch(
    val gestures: List<ActiveGesture>,
    val revisedText: String,
)

/**
 * Pure-Kotlin Second Life gesture parser, serializer, hotkey mapper/matcher, and chat trigger matcher.
 * Encodes and decodes the official LLMultiGesture text asset format (version 2).
 */
object GestureEngine {
    const val VERSION = 2
    const val MAX_STEPS = 64
    const val MAX_WAIT_SECONDS = 30f
    const val ANIM_FLAG_STOP = 0x01
    const val WAIT_FLAG_TIME = 0x01
    const val WAIT_FLAG_ALL_ANIM = 0x02

    // Second Life `indra/llcommon/indra_constants.h` KEY constants for LLMultiGesture v2.
    const val KEY_NONE = 0x00
    const val KEY_F2 = 0xA2
    const val KEY_F3 = 0xA3
    const val KEY_F4 = 0xA4
    const val KEY_F5 = 0xA5
    const val KEY_F6 = 0xA6
    const val KEY_F7 = 0xA7
    const val KEY_F8 = 0xA8
    const val KEY_F9 = 0xA9
    const val KEY_F10 = 0xAA
    const val KEY_F11 = 0xAB
    const val KEY_F12 = 0xAC

    // Second Life `indra/llcommon/indra_constants.h` MASK constants for LLMultiGesture v2.
    const val MASK_NONE = 0x0000
    const val MASK_CONTROL = 0x0001
    const val MASK_ALT = 0x0002
    const val MASK_SHIFT = 0x0004
    const val MASK_MODIFIERS = MASK_CONTROL or MASK_ALT or MASK_SHIFT

    // Android `android.view.KeyEvent` constants mirrored in pure Kotlin so `:core` stays JVM-only.
    const val ANDROID_KEYCODE_F2 = 132
    const val ANDROID_KEYCODE_F12 = 142
    const val ANDROID_META_SHIFT_ON = 0x00000001
    const val ANDROID_META_ALT_ON = 0x00000002
    const val ANDROID_META_CTRL_ON = 0x00001000

    /** Official Second Life gesture hotkey keys (`F2`..`F12`). */
    val SUPPORTED_HOTKEY_KEYS: List<Int> = (KEY_F2..KEY_F12).toList()

    private val NULL_UUID = UUID(0L, 0L)

    /** Returns `true` when [slKey] is a supported Second Life gesture hotkey (`KEY_F2`..`KEY_F12`). */
    fun isSupportedHotkeyKey(slKey: Int): Boolean = slKey in KEY_F2..KEY_F12

    /** Mask out non-modifier bits so comparisons only consider Ctrl, Alt, and Shift. */
    fun normalizeSlMask(slMask: Int): Int = slMask and MASK_MODIFIERS

    /** Translate a Second Life `LLMultiGesture` key code (`KEY_F2`..`KEY_F12`) to an Android `KeyEvent.KEYCODE_F*`. */
    fun slKeyToAndroidKeyCode(slKey: Int): Int? = if (slKey in KEY_F2..KEY_F12) {
        ANDROID_KEYCODE_F2 + (slKey - KEY_F2)
    } else {
        null
    }

    /** Translate an Android `KeyEvent.KEYCODE_F2`..`KEYCODE_F12` to a Second Life `KEY_F2`..`KEY_F12`. */
    fun androidKeyCodeToSlKey(androidKeyCode: Int): Int? = if (androidKeyCode in ANDROID_KEYCODE_F2..ANDROID_KEYCODE_F12) {
        KEY_F2 + (androidKeyCode - ANDROID_KEYCODE_F2)
    } else {
        null
    }

    /** Encode boolean hardware modifier flags into a Second Life `MASK_*` bitmask. */
    fun modifiersToSlMask(
        shift: Boolean = false,
        ctrl: Boolean = false,
        alt: Boolean = false,
    ): Int {
        var mask = MASK_NONE
        if (ctrl) mask = mask or MASK_CONTROL
        if (alt) mask = mask or MASK_ALT
        if (shift) mask = mask or MASK_SHIFT
        return mask
    }

    /** Translate Android `KeyEvent` meta-state flags (`META_CTRL_ON`, `META_ALT_ON`, `META_SHIFT_ON`) to a Second Life `MASK_*` bitmask. */
    fun androidMetaStateToSlMask(metaState: Int): Int = modifiersToSlMask(
        shift = (metaState and ANDROID_META_SHIFT_ON) != 0,
        ctrl = (metaState and ANDROID_META_CTRL_ON) != 0,
        alt = (metaState and ANDROID_META_ALT_ON) != 0,
    )

    /** Translate a Second Life `MASK_*` bitmask to Android `KeyEvent` meta-state flags. */
    fun slMaskToAndroidMetaState(slMask: Int): Int {
        val normalized = normalizeSlMask(slMask)
        var meta = 0
        if ((normalized and MASK_CONTROL) != 0) meta = meta or ANDROID_META_CTRL_ON
        if ((normalized and MASK_ALT) != 0) meta = meta or ANDROID_META_ALT_ON
        if ((normalized and MASK_SHIFT) != 0) meta = meta or ANDROID_META_SHIFT_ON
        return meta
    }

    /** Short display label (`"F2"`..`"F12"`) for a supported Second Life hotkey code, or `null` when unbound/unsupported. */
    fun slKeyLabel(slKey: Int): String? = if (slKey in KEY_F2..KEY_F12) {
        "F${2 + (slKey - KEY_F2)}"
    } else {
        null
    }

    /**
     * Format a human-readable shortcut label (e.g. `"Ctrl+F2"`, `"Shift+F5"`, `"F8"`) for a
     * Second Life `LLMultiGesture` [slKey] and [slMask], or `null` when unbound or unsupported.
     */
    fun formatHotkeyLabel(slKey: Int, slMask: Int): String? {
        val keyLabel = slKeyLabel(slKey) ?: return null
        val normalized = normalizeSlMask(slMask)
        val parts = ArrayList<String>(4)
        if ((normalized and MASK_CONTROL) != 0) {
            val _ = parts.add("Ctrl")
        }
        if ((normalized and MASK_ALT) != 0) {
            val _ = parts.add("Alt")
        }
        if ((normalized and MASK_SHIFT) != 0) {
            val _ = parts.add("Shift")
        }
        val _ = parts.add(keyLabel)
        return parts.joinToString("+")
    }

    /**
     * Find the first active gesture whose Second Life hotkey matches the given Android [androidKeyCode]
     * and modifier flags ([shift], [ctrl], [alt]).
     */
    fun matchHotkey(
        androidKeyCode: Int,
        shift: Boolean,
        ctrl: Boolean,
        alt: Boolean,
        activeGestures: List<ActiveGesture>,
    ): ActiveGesture? {
        val slKey = androidKeyCodeToSlKey(androidKeyCode) ?: return null
        val slMask = modifiersToSlMask(shift = shift, ctrl = ctrl, alt = alt)
        return activeGestures.firstOrNull { gesture ->
            gesture.key == slKey && normalizeSlMask(gesture.mask) == slMask
        }
    }

    /**
     * Find the first active gesture whose Second Life hotkey matches the given Android [androidKeyCode]
     * and `KeyEvent` [metaState] bitmask.
     */
    fun matchHotkeyMetaState(
        androidKeyCode: Int,
        metaState: Int,
        activeGestures: List<ActiveGesture>,
    ): ActiveGesture? = matchHotkey(
        androidKeyCode = androidKeyCode,
        shift = (metaState and ANDROID_META_SHIFT_ON) != 0,
        ctrl = (metaState and ANDROID_META_CTRL_ON) != 0,
        alt = (metaState and ANDROID_META_ALT_ON) != 0,
        activeGestures = activeGestures,
    )

    /**
     * Merge freshly loaded gestures into the active list.
     *
     * A loaded gesture replaces an active entry only when BOTH itemId and
     * assetId still match: a gesture deactivated or replaced (same item,
     * new asset) while its fetch was in flight must not be resurrected or
     * overwritten by the stale load. Returns [existing] itself when nothing
     * changed, so callers do not emit a spurious state update.
     */
    fun mergeLoadedActiveGestures(
        existing: List<ActiveGesture>,
        loaded: Collection<ActiveGesture>,
    ): List<ActiveGesture> {
        if (existing.isEmpty() || loaded.isEmpty()) return existing
        val loadedByItemId = loaded.associateBy { it.itemId }
        var changed = false
        val next = existing.map { entry ->
            val replacement = loadedByItemId[entry.itemId]
            if (replacement != null && replacement.assetId == entry.assetId) {
                changed = true
                replacement
            } else {
                entry
            }
        }
        return if (changed) next else existing
    }

    /**
     * Sanitize single-line header and step text fields so embedded CR/LF characters
     * cannot corrupt the line-delimited `LLMultiGesture` v2 format.
     */
    fun sanitizeSingleLine(value: String): String = value.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ').trim()

    /**
     * Serialize a [GestureAsset] into the official Second Life `LLMultiGesture` v2 UTF-8 text
     * payload, enforcing the 64-step cap, `0f..30f` wait-second clamping, and single-line text
     * sanitization while preserving [GestureAsset.key] and [GestureAsset.mask].
     */
    fun serializeAsset(asset: GestureAsset): ByteArray {
        val normalizedSteps = asset.steps
            .filterNot { it is GestureStep.Chat && sanitizeSingleLine(it.text).isEmpty() }
            .take(MAX_STEPS)
        val sb = StringBuilder(256)
        val _ = sb.append(VERSION).append('\n')
        val _ = sb.append(asset.key).append('\n')
        val _ = sb.append(asset.mask).append('\n')
        val _ = sb.append(sanitizeSingleLine(asset.trigger)).append('\n')
        val _ = sb.append(sanitizeSingleLine(asset.replaceWith)).append('\n')
        val _ = sb.append(normalizedSteps.size).append('\n')
        for (step in normalizedSteps) {
            when (step) {
                is GestureStep.Animation -> {
                    val flags = if (step.stop) ANIM_FLAG_STOP else 0
                    val _ = sb.append(0).append('\n')
                    val _ = sb.append(sanitizeSingleLine(step.name)).append('\n')
                    val _ = sb.append(step.assetId).append('\n')
                    val _ = sb.append(flags).append('\n')
                }

                is GestureStep.Sound -> {
                    val _ = sb.append(1).append('\n')
                    val _ = sb.append(sanitizeSingleLine(step.name)).append('\n')
                    val _ = sb.append(step.assetId).append('\n')
                    val _ = sb.append(0).append('\n')
                }

                is GestureStep.Chat -> {
                    val _ = sb.append(2).append('\n')
                    val _ = sb.append(sanitizeSingleLine(step.text)).append('\n')
                    val _ = sb.append(0).append('\n')
                }

                is GestureStep.Wait -> {
                    val rawSeconds = if (step.waitSeconds.isFinite()) step.waitSeconds else 0f
                    val clampedSeconds = rawSeconds.coerceIn(0f, MAX_WAIT_SECONDS)
                    val flags = (if (step.waitForTime) WAIT_FLAG_TIME else 0) or
                        (if (step.waitForAnimations) WAIT_FLAG_ALL_ANIM else 0)
                    val encodedSeconds = if (flags == 0) 0f else clampedSeconds
                    val _ = sb.append(3).append('\n')
                    val _ = sb.append(encodedSeconds).append('\n')
                    val _ = sb.append(flags).append('\n')
                }
            }
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    fun parseAsset(rawBytes: ByteArray): GestureAsset? {
        val text = rawBytes.toString(Charsets.UTF_8)
        val lines = text.replace("\r\n", "\n").split('\n')
        if (lines.size < 6) return null
        val version = lines[0].trim().toIntOrNull() ?: return null
        val key = lines[1].trim().toIntOrNull() ?: 0
        val mask = lines[2].trim().toIntOrNull() ?: 0
        val trigger = lines[3].trim()
        val replaceWith = lines[4].trim()
        val count = lines[5].trim().toIntOrNull()?.coerceIn(0, 64) ?: 0
        var idx = 6
        val steps = ArrayList<GestureStep>(count)
        for (i in 0 until count) {
            if (idx >= lines.size) break
            val stepType = lines[idx++].trim().toIntOrNull() ?: break
            when (stepType) {
                0 -> { // ANIMATION
                    if (idx + 2 >= lines.size) break
                    val animName = lines[idx++].trim()
                    val animId = runCatching { UUID.fromString(lines[idx++].trim()) }.getOrDefault(NULL_UUID)
                    val flags = lines[idx++].trim().toIntOrNull() ?: 0
                    steps += GestureStep.Animation(animName, animId, stop = (flags and 1) != 0)
                }

                1 -> { // SOUND
                    if (idx + 2 >= lines.size) break
                    val sndName = lines[idx++].trim()
                    val sndId = runCatching { UUID.fromString(lines[idx++].trim()) }.getOrDefault(NULL_UUID)
                    idx++ // flags
                    steps += GestureStep.Sound(sndName, sndId)
                }

                2 -> { // CHAT
                    if (idx + 1 >= lines.size) break
                    val chatText = lines[idx++].trim()
                    idx++ // flags
                    if (chatText.isNotEmpty()) steps += GestureStep.Chat(chatText)
                }

                3 -> { // WAIT
                    if (idx + 1 >= lines.size) break
                    val waitSec = lines[idx++].trim().toFloatOrNull()?.coerceIn(0f, 30f) ?: 0f
                    val flags = lines[idx++].trim().toIntOrNull() ?: 0
                    val waitForAnimations = (flags and WAIT_FLAG_ALL_ANIM) != 0
                    val waitForTime = (flags and WAIT_FLAG_TIME) != 0 || (flags == 0 && waitSec > 0f)
                    steps += GestureStep.Wait(
                        waitSeconds = waitSec,
                        waitForAnimations = waitForAnimations,
                        waitForTime = waitForTime,
                    )
                }

                else -> break
            }
        }
        return GestureAsset(version, key, mask, trigger, replaceWith, steps)
    }

    private data class TriggerEdit(
        val start: Int,
        val end: Int,
        val replaceWith: String,
    )

    /**
     * Find all active gestures whose trigger matches [outgoingChat] (case-insensitive word-boundary
     * match anywhere in the original trimmed message) and return every matched gesture together
     * with the cumulatively revised outgoing chat text.
     *
     * Matching runs once against the original trimmed text so replacement text from one gesture
     * cannot cascade into triggering another gesture. Non-overlapping text edits (non-blank
     * [ActiveGesture.replaceWith] substitutions and blank slash-trigger removals) are applied from
     * right to left so earlier character indices remain valid. When multiple active gestures match
     * overlapping spans, all matched gestures are returned while the first claimed edit wins.
     */
    fun matchChatTriggers(outgoingChat: String, activeGestures: List<ActiveGesture>): ChatTriggerMatch? {
        val trimmed = outgoingChat.trim()
        if (trimmed.isEmpty()) return null
        val matchedGestures = ArrayList<ActiveGesture>()
        val edits = ArrayList<TriggerEdit>()
        for (g in activeGestures) {
            val trig = g.trigger.trim()
            if (trig.isEmpty()) continue
            val matchStart = findTriggerMatchStart(trimmed, trig) ?: continue
            val matchEnd = matchStart + trig.length
            matchedGestures += g
            val replace = g.replaceWith.trim()
            val needsEdit = replace.isNotEmpty() || trig.startsWith("/")
            if (needsEdit && edits.none { it.start < matchEnd && matchStart < it.end }) {
                edits += TriggerEdit(matchStart, matchEnd, replace)
            }
        }
        if (matchedGestures.isEmpty()) return null
        var revised = trimmed
        for (edit in edits.sortedByDescending { it.start }) {
            revised = if (edit.replaceWith.isNotEmpty()) {
                revised.replaceRange(edit.start, edit.end, edit.replaceWith)
            } else {
                stripSlashTrigger(revised, edit.start, edit.end)
            }
        }
        return ChatTriggerMatch(matchedGestures, revised)
    }

    /**
     * Find an active gesture whose trigger matches [outgoingChat] (case-insensitive word-boundary
     * match anywhere in the message) and return the first matched gesture + revised outgoing chat
     * text.
     *
     * Delegates to [matchChatTriggers] for backward compatibility.
     */
    fun matchChatTrigger(outgoingChat: String, activeGestures: List<ActiveGesture>): Pair<ActiveGesture, String>? {
        val matched = matchChatTriggers(outgoingChat, activeGestures) ?: return null
        return matched.gestures.first() to matched.revisedText
    }

    private fun Char.isTriggerWordChar(): Boolean = isLetterOrDigit() || this == '_'

    private fun findTriggerMatchStart(text: String, trigger: String): Int? {
        val isSlashTrigger = trigger.startsWith("/")
        var searchFrom = 0
        while (searchFrom <= text.length - trigger.length) {
            val idx = text.indexOf(trigger, startIndex = searchFrom, ignoreCase = true)
            if (idx < 0) return null
            val end = idx + trigger.length
            val startOk = idx == 0 ||
                (!text[idx - 1].isTriggerWordChar() && !(isSlashTrigger && text[idx - 1] == '/'))
            val endOk = end == text.length || !text[end].isTriggerWordChar()
            if (startOk && endOk) return idx
            searchFrom = idx + 1
        }
        return null
    }

    private fun stripSlashTrigger(text: String, start: Int, end: Int): String {
        val before = text.substring(0, start)
        val after = text.substring(end)
        return when {
            before.isEmpty() -> after.trimStart()

            after.isEmpty() -> before.trimEnd()

            before.last().isWhitespace() && after.first().isWhitespace() ->
                "${before.trimEnd()} ${after.trimStart()}"

            else -> (before + after).trim()
        }
    }
}
