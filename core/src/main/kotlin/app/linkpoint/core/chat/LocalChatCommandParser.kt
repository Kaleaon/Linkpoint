package app.linkpoint.core.chat

/**
 * Simulator-ready local chat payload parsed from a typed chat line or gesture chat step.
 */
data class ParsedLocalChat(
    val message: String,
    val chatType: Int,
    val channel: Int,
)

/**
 * Shared Second Life local chat prefix parser for typed chat, gesture chat steps, and gesture
 * trigger replacements.
 *
 * Supported prefixes:
 * - `/<int> <text>` sends `<text>` on `<int>` (positive, negative, or zero channel) using [defaultChatType]
 * - `/shout <text>` sends `<text>` on channel `0` with [CHAT_TYPE_SHOUT] (`2`)
 * - `/whisper <text>` sends `<text>` on channel `0` with [CHAT_TYPE_WHISPER] (`0`)
 * - `/say <text>` sends `<text>` on channel `0` with [CHAT_TYPE_SAY] (`1`)
 *
 * Plain text, `/me` emotes, and unrecognized `/...` prefixes remain intact on channel `0`.
 * Blank inputs and bare prefixes with no message body (such as `/1` or `/shout`) return `null`.
 */
object LocalChatCommandParser {
    const val CHAT_TYPE_WHISPER = 0
    const val CHAT_TYPE_SAY = 1
    const val CHAT_TYPE_SHOUT = 2

    fun parse(
        raw: String,
        defaultChatType: Int = CHAT_TYPE_SAY,
    ): ParsedLocalChat? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        if (trimmed.startsWith("/")) {
            val spaceIdx = trimmed.indexOfFirst { it.isWhitespace() }
            val cmdToken = if (spaceIdx < 0) trimmed.substring(1) else trimmed.substring(1, spaceIdx)
            val body = if (spaceIdx < 0) "" else trimmed.substring(spaceIdx + 1).trim()

            if (cmdToken.isNotEmpty()) {
                val parsedChannel = cmdToken.toIntOrNull()
                if (parsedChannel != null) {
                    if (body.isEmpty()) return null
                    return ParsedLocalChat(
                        message = body,
                        chatType = defaultChatType,
                        channel = parsedChannel,
                    )
                }

                val overrideChatType = when (cmdToken.lowercase()) {
                    "shout" -> CHAT_TYPE_SHOUT
                    "whisper" -> CHAT_TYPE_WHISPER
                    "say" -> CHAT_TYPE_SAY
                    else -> null
                }
                if (overrideChatType != null) {
                    if (body.isEmpty()) return null
                    return ParsedLocalChat(
                        message = body,
                        chatType = overrideChatType,
                        channel = 0,
                    )
                }
            }
        }

        return ParsedLocalChat(
            message = trimmed,
            chatType = defaultChatType,
            channel = 0,
        )
    }
}
