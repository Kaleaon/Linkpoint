package app.linkpoint.core.tools

import app.linkpoint.core.inventory.NotecardParser as InventoryNotecardParser

/**
 * Pure-Kotlin parser for Second Life Notecard assets (`AssetType = 7`).
 *
 * Official SL notecards use the `Linden text version 2` container framing
 * `LLEmbeddedItems version 1` and `Text length <N>` followed by `<N>` UTF-8 bytes
 * of body text. Also handles plain-text notecards from OpenSim grids gracefully.
 */
object NotecardParser {
    private val urlRegex = Regex("""(?:secondlife://[^\s<>"']+|hop://[^\s<>"']+|https?://maps\.secondlife\.com/secondlife/[^\s<>"']+)""", RegexOption.IGNORE_CASE)

    fun parseText(rawBytes: ByteArray): String =
        InventoryNotecardParser.extractBodyText(rawBytes)

    /** Extract distinct SLurl destinations embedded inside notecard body text. */
    fun extractSlurls(text: String): List<SlurlDestination> =
        urlRegex.findAll(text)
            .mapNotNull { SlurlParser.parseUrl(it.value.trimEnd('.', ',', ')', ']')) }
            .distinct()
            .toList()
}
