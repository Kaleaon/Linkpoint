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
)

/**
 * Pure-Kotlin Second Life gesture parser, serializer, and chat trigger matcher.
 * Encodes and decodes the official LLMultiGesture text asset format (version 2).
 */
object GestureEngine {
    const val VERSION = 2
    const val MAX_STEPS = 64
    const val MAX_WAIT_SECONDS = 30f
    const val ANIM_FLAG_STOP = 0x01
    const val WAIT_FLAG_TIME = 0x01
    const val WAIT_FLAG_ALL_ANIM = 0x02

    private val NULL_UUID = UUID(0L, 0L)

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

    /**
     * Find an active gesture whose trigger matches [outgoingChat] (case-insensitive exact match
     * or prefix trigger followed by whitespace) and return the matched gesture + optional replacement text.
     */
    fun matchChatTrigger(outgoingChat: String, activeGestures: List<ActiveGesture>): Pair<ActiveGesture, String>? {
        val trimmed = outgoingChat.trim()
        if (trimmed.isEmpty()) return null
        for (g in activeGestures) {
            val trig = g.trigger.trim()
            if (trig.isEmpty()) continue
            if (trimmed.equals(trig, ignoreCase = true)) {
                return g to g.replaceWith.trim()
            }
            if (trimmed.length > trig.length &&
                trimmed.startsWith(trig, ignoreCase = true) &&
                trimmed[trig.length].isWhitespace()
            ) {
                val tail = trimmed.substring(trig.length).trim()
                val replaced = if (g.replaceWith.isNotBlank()) "${g.replaceWith.trim()} $tail" else tail
                return g to replaced
            }
        }
        return null
    }
}
