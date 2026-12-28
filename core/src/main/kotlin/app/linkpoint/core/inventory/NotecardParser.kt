package app.linkpoint.core.inventory

import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventorySaleType
import app.linkpoint.core.model.InventoryState
import java.util.Locale
import java.util.UUID

/**
 * Structured metadata for a single `inv_item` record inside a Second Life / OpenSim
 * notecard's `LLEmbeddedItems` block.
 */
data class NotecardEmbeddedItem(
    val extCharIndex: Int,
    val itemId: UUID,
    val name: String,
    val description: String = "",
    val assetType: Int = -1,
    val invType: Int = -1,
    val assetId: UUID? = null,
    val rawInvItemBlock: String? = null,
)

/**
 * Parsed representation of a Second Life / OpenSim notecard asset (`AT_NOTECARD = 7`),
 * preserving the raw `LLEmbeddedItems` block verbatim so text edits never drop embedded inventory items.
 */
data class ParsedNotecard(
    val bodyText: String,
    val embeddedItemsBlock: ByteArray? = null,
    val embeddedItemCount: Int = 0,
    val embeddedItems: List<NotecardEmbeddedItem> = emptyList(),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ParsedNotecard) return false
        if (bodyText != other.bodyText) return false
        if (embeddedItemCount != other.embeddedItemCount) return false
        if (embeddedItems != other.embeddedItems) return false
        if (embeddedItemsBlock != null) {
            if (other.embeddedItemsBlock == null) return false
            if (!embeddedItemsBlock.contentEquals(other.embeddedItemsBlock)) return false
        } else if (other.embeddedItemsBlock != null) {
            return false
        }
        return true
    }

    override fun hashCode(): Int {
        var result = bodyText.hashCode()
        result = 31 * result + (embeddedItemsBlock?.contentHashCode() ?: 0)
        result = 31 * result + embeddedItemCount
        result = 31 * result + embeddedItems.hashCode()
        return result
    }
}

/**
 * Decodes Second Life / OpenSim notecard assets (`AT_NOTECARD = 7`).
 *
 * Official `LLNotecard::importStream` wire format (`llnotecard.cpp`):
 * ```
 * Linden text version 2
 * {
 * LLEmbeddedItems version 1
 * {
 * count 0
 * }
 * Text length <byte_count>
 * <byte_count UTF-8 bytes>}
 * ```
 * Notice `Text length` specifies the UTF-8 **byte** length of the body, not UTF-16 code units.
 * If the asset is raw UTF-8 text without a `Linden text version` header (e.g. a custom OpenSim
 * text asset), the full UTF-8 string is returned directly.
 */
object NotecardParser {
    /** Second Life maximum UTF-8 byte length for a notecard body (`MAX_NOTECARD_TEXT_LENGTH` = 65,536). */
    const val MAX_NOTECARD_BODY_BYTES = 65_536

    private val HEADER_PREFIX = "Linden text version ".toByteArray(Charsets.US_ASCII)
    private val EMBEDDED_ITEMS_PREFIX = "LLEmbeddedItems ".toByteArray(Charsets.US_ASCII)
    private val COUNT_PREFIX = "count ".toByteArray(Charsets.US_ASCII)
    private val TEXT_LENGTH_MARKER = "Text length ".toByteArray(Charsets.US_ASCII)
    private val NAME_FIELD = "name".toByteArray(Charsets.US_ASCII)
    private val DESC_FIELD = "desc".toByteArray(Charsets.US_ASCII)

    private const val EMBEDDED_ITEM_CODEPOINT_BASE = 0x100000

    /** Returns the UTF-8 encoded byte length of [bodyText], matching Second Life's `Text length` field. */
    fun utf8ByteCount(bodyText: String): Int = bodyText.toByteArray(Charsets.UTF_8).size

    /**
     * Validates that [bodyText] fits within Second Life's [MAX_NOTECARD_BODY_BYTES] (65,536-byte)
     * UTF-8 body limit before uploading to the simulator.
     */
    fun requireValidBodyByteLength(bodyText: String) {
        val byteCount = utf8ByteCount(bodyText)
        if (byteCount > MAX_NOTECARD_BODY_BYTES) {
            throw IllegalArgumentException(
                "Notecard body is $byteCount bytes, exceeding the $MAX_NOTECARD_BODY_BYTES-byte Second Life limit.",
            )
        }
    }

    private val ASSET_TYPE_MAP = mapOf(
        "texture" to 0,
        "sound" to 1,
        "callcard" to 2,
        "landmark" to 3,
        "lndmrk" to 3,
        "script" to 4,
        "clothing" to 5,
        "object" to 6,
        "notecard" to 7,
        "category" to 8,
        "lsltext" to 10,
        "lslbyte" to 11,
        "txtr_tga" to 12,
        "bodypart" to 13,
        "snd_wav" to 17,
        "img_tga" to 18,
        "jpeg" to 19,
        "animatn" to 20,
        "animation" to 20,
        "gesture" to 21,
        "simstate" to 22,
        "link" to 24,
        "link_f" to 25,
        "mesh" to 49,
        "settings" to 56,
        "material" to 57,
    )

    private val INV_TYPE_MAP = mapOf(
        "texture" to 0,
        "sound" to 1,
        "callcard" to 2,
        "landmark" to 3,
        "lndmrk" to 3,
        "object" to 6,
        "notecard" to 7,
        "category" to 8,
        "root" to 9,
        "lsl" to 10,
        "script" to 10,
        "snapshot" to 15,
        "attach" to 17,
        "attachment" to 17,
        "wearable" to 18,
        "clothing" to 18,
        "bodypart" to 18,
        "animatn" to 19,
        "animation" to 19,
        "gesture" to 20,
        "mesh" to 22,
        "settings" to 25,
        "material" to 26,
    )

    fun parse(assetBytes: ByteArray): ParsedNotecard {
        if (assetBytes.isEmpty()) return ParsedNotecard(bodyText = "")
        val startOffset = skipUtf8Bom(assetBytes)
        val headerStart = skipHorizontalWhitespace(assetBytes, startOffset, assetBytes.size)
        if (!startsWithAt(assetBytes, headerStart, HEADER_PREFIX)) {
            return ParsedNotecard(
                bodyText = decodeCleanUtf8(assetBytes, startOffset, assetBytes.size - startOffset),
            )
        }

        // Scan line-by-line in raw bytes for the outer `LLEmbeddedItems` block and `Text length <N>`
        // header so multi-byte UTF-8 inside embedded item names or body text never skews byte offsets.
        var cursor = startOffset
        var braceDepth = 0
        var embeddedStart = -1
        var embeddedEnd = -1
        var embeddedCount = 0
        var inEmbeddedBlock = false
        var embeddedBlockOpened = false

        while (cursor < assetBytes.size) {
            val lineEnd = indexOfByte(assetBytes, '\n'.code.toByte(), cursor)
            val contentEnd = when {
                lineEnd == -1 -> assetBytes.size
                lineEnd > cursor && assetBytes[lineEnd - 1] == '\r'.code.toByte() -> lineEnd - 1
                else -> lineEnd
            }
            val trimmedStart = skipHorizontalWhitespace(assetBytes, cursor, contentEnd)
            val trimmedEnd = trimTrailingHorizontalWhitespace(assetBytes, trimmedStart, contentEnd)
            // Ignore pipe-terminated free-text `name` and `desc` lines inside `LLEmbeddedItems`
            // so arbitrary user text (braces, `count`, `Text length`, etc.) never affects block
            // boundary tracking.
            val isFreeTextField = inEmbeddedBlock &&
                isPipeTerminatedFreeTextLine(assetBytes, trimmedStart, trimmedEnd)
            if (!isFreeTextField) {
                // Outer notecard block is braceDepth == 1 (`Linden text version N` followed by `{`).
                // Embedded items live at braceDepth >= 2, so checking braceDepth <= 1 avoids mistaking
                // an embedded item's fields for the outer `Text length` header.
                if (braceDepth <= 1 && startsWithAt(assetBytes, trimmedStart, TEXT_LENGTH_MARKER, trimmedEnd)) {
                    val lengthStr = String(
                        assetBytes,
                        trimmedStart + TEXT_LENGTH_MARKER.size,
                        trimmedEnd - (trimmedStart + TEXT_LENGTH_MARKER.size),
                        Charsets.US_ASCII,
                    ).trim()
                    val byteLength = lengthStr.toIntOrNull()
                    if (byteLength != null && lineEnd != -1) {
                        val bodyStart = lineEnd + 1
                        val safeLen = byteLength.coerceAtLeast(0).coerceAtMost(assetBytes.size - bodyStart)
                        val embeddedBlock = if (embeddedStart >= 0 && embeddedEnd > embeddedStart) {
                            assetBytes.copyOfRange(embeddedStart, embeddedEnd)
                        } else {
                            null
                        }
                        val parsedEmbeddedItems = if (embeddedBlock != null) {
                            parseEmbeddedItems(embeddedBlock)
                        } else {
                            emptyList()
                        }
                        val effectiveEmbeddedCount = if (embeddedBlock != null) {
                            maxOf(embeddedCount, parsedEmbeddedItems.size)
                        } else {
                            0
                        }
                        return ParsedNotecard(
                            bodyText = decodeCleanUtf8(assetBytes, bodyStart, safeLen),
                            embeddedItemsBlock = embeddedBlock,
                            embeddedItemCount = effectiveEmbeddedCount,
                            embeddedItems = parsedEmbeddedItems,
                        )
                    }
                } else if (
                    braceDepth == 1 &&
                    !inEmbeddedBlock &&
                    embeddedStart == -1 &&
                    startsWithAt(assetBytes, trimmedStart, EMBEDDED_ITEMS_PREFIX, trimmedEnd)
                ) {
                    embeddedStart = trimmedStart
                    inEmbeddedBlock = true
                    embeddedBlockOpened = false
                } else if (
                    inEmbeddedBlock &&
                    embeddedBlockOpened &&
                    braceDepth == 2 &&
                    startsWithAt(assetBytes, trimmedStart, COUNT_PREFIX, trimmedEnd)
                ) {
                    val countStr = String(
                        assetBytes,
                        trimmedStart + COUNT_PREFIX.size,
                        trimmedEnd - (trimmedStart + COUNT_PREFIX.size),
                        Charsets.US_ASCII,
                    ).trim()
                    embeddedCount = countStr.toIntOrNull()?.coerceAtLeast(0) ?: 0
                }

                // Track `{` and `}` depth only on structural brace lines (lines whose trimmed
                // content is a single `{` or `}`), never on arbitrary bytes inside header fields.
                if (trimmedEnd - trimmedStart == 1) {
                    when (assetBytes[trimmedStart]) {
                        '{'.code.toByte() -> {
                            braceDepth++
                            if (inEmbeddedBlock && !embeddedBlockOpened && braceDepth == 2) {
                                embeddedBlockOpened = true
                            }
                        }

                        '}'.code.toByte() -> {
                            if (braceDepth > 0) braceDepth--
                            if (inEmbeddedBlock && embeddedBlockOpened && braceDepth == 1) {
                                embeddedEnd = trimmedStart + 1
                                inEmbeddedBlock = false
                            }
                        }
                    }
                }
            }
            if (lineEnd == -1) break
            cursor = lineEnd + 1
        }

        return ParsedNotecard(
            bodyText = decodeCleanUtf8(assetBytes, startOffset, assetBytes.size - startOffset),
        )
    }

    fun extractBodyText(assetBytes: ByteArray): String = parse(assetBytes).bodyText

    /** True when [assetBytes] already starts with a `Linden text version ` header (after optional BOM/whitespace). */
    fun isLindenNotecard(assetBytes: ByteArray): Boolean {
        if (assetBytes.isEmpty()) return false
        val startOffset = skipUtf8Bom(assetBytes)
        val headerStart = skipHorizontalWhitespace(assetBytes, startOffset, assetBytes.size)
        return startsWithAt(assetBytes, headerStart, HEADER_PREFIX)
    }

    /**
     * Ensures [assetBytes] is wrapped in `Linden text version 2` format before grid upload.
     * Already-wrapped Linden notecards are returned unchanged; plain UTF-8 text is encoded via
     * [encodeLindenNotecard].
     */
    fun ensureLindenNotecard(assetBytes: ByteArray): ByteArray {
        if (isLindenNotecard(assetBytes)) return assetBytes
        val startOffset = skipUtf8Bom(assetBytes)
        val plainText = decodeCleanUtf8(assetBytes, startOffset, assetBytes.size - startOffset)
        return encodeLindenNotecard(plainText)
    }

    /**
     * Encodes a plain UTF-8 string into a standard `Linden text version 2` notecard payload.
     * When [embeddedItemsBlock] is provided and non-empty, its raw bytes are written verbatim
     * before `Text length` instead of an empty `count 0` block.
     */
    fun encodeLindenNotecard(
        bodyText: String,
        embeddedItemsBlock: ByteArray? = null,
    ): ByteArray {
        val utf8Body = bodyText.toByteArray(Charsets.UTF_8)
        val prefix = "Linden text version 2\n{\n".toByteArray(Charsets.US_ASCII)
        val embedded = if (embeddedItemsBlock != null && embeddedItemsBlock.isNotEmpty()) {
            if (embeddedItemsBlock.last() == '\n'.code.toByte()) {
                embeddedItemsBlock
            } else {
                embeddedItemsBlock + byteArrayOf('\n'.code.toByte())
            }
        } else {
            "LLEmbeddedItems version 1\n{\ncount 0\n}\n".toByteArray(Charsets.US_ASCII)
        }
        val textLengthLine = "Text length ${utf8Body.size}\n".toByteArray(Charsets.US_ASCII)
        val trailer = "\n}\n".toByteArray(Charsets.US_ASCII)
        return prefix + embedded + textLengthLine + utf8Body + trailer
    }

    /**
     * Replaces Second Life private-use embedded item marker characters (`U+100000` and above,
     * where `extCharIndex = codePoint - 0x100000`) in [bodyText] with readable item labels
     * such as `[Item Name]`.
     */
    fun formatBodyForDisplay(
        bodyText: String,
        embeddedItems: List<NotecardEmbeddedItem>,
        fallbackLabel: String = "Attachment",
    ): String {
        if (bodyText.isEmpty()) return bodyText
        var hasMarker = false
        var scan = 0
        while (scan < bodyText.length) {
            val cp = bodyText.codePointAt(scan)
            if (cp >= EMBEDDED_ITEM_CODEPOINT_BASE) {
                hasMarker = true
                break
            }
            scan += Character.charCount(cp)
        }
        if (!hasMarker) return bodyText

        val itemsByIndex = HashMap<Int, NotecardEmbeddedItem>(embeddedItems.size)
        for (item in embeddedItems) {
            itemsByIndex.putIfAbsent(item.extCharIndex, item)
        }
        val sb = StringBuilder(bodyText.length)
        var i = 0
        while (i < bodyText.length) {
            val cp = bodyText.codePointAt(i)
            val charCount = Character.charCount(cp)
            if (cp >= EMBEDDED_ITEM_CODEPOINT_BASE) {
                val extIndex = cp - EMBEDDED_ITEM_CODEPOINT_BASE
                val label = itemsByIndex[extIndex]?.name?.takeIf { it.isNotBlank() } ?: fallbackLabel
                sb.append('[').append(label).append(']')
            } else {
                sb.append(bodyText, i, i + charCount)
            }
            i += charCount
        }
        return sb.toString()
    }

    private val ASSET_TYPE_NAME_BY_ID = mapOf(
        0 to "texture",
        1 to "sound",
        2 to "callcard",
        3 to "landmark",
        4 to "script",
        5 to "clothing",
        6 to "object",
        7 to "notecard",
        8 to "category",
        10 to "lsltext",
        11 to "lslbyte",
        12 to "txtr_tga",
        13 to "bodypart",
        17 to "snd_wav",
        18 to "img_tga",
        19 to "jpeg",
        20 to "animatn",
        21 to "gesture",
        22 to "simstate",
        24 to "link",
        25 to "link_f",
        49 to "mesh",
        56 to "settings",
        57 to "material",
    )

    private val INV_TYPE_NAME_BY_ID = mapOf(
        0 to "texture",
        1 to "sound",
        2 to "callcard",
        3 to "landmark",
        6 to "object",
        7 to "notecard",
        8 to "category",
        9 to "root",
        10 to "lsl",
        15 to "snapshot",
        17 to "attach",
        18 to "wearable",
        19 to "animatn",
        20 to "gesture",
        22 to "mesh",
        25 to "settings",
        26 to "material",
    )

    private fun saleTypeName(saleType: Int): String = when (saleType) {
        InventorySaleType.ORIGINAL -> "orig"
        InventorySaleType.COPY -> "copy"
        InventorySaleType.CONTENTS -> "cntn"
        else -> "not"
    }

    /**
     * Returns the UTF-16 surrogate pair representing Second Life's private-use embedded item
     * marker (`U+100000 + extCharIndex`, e.g. `\uDBC0\uDC00` for index 0).
     */
    fun markerForIndex(extCharIndex: Int): String {
        require(extCharIndex >= 0) { "extCharIndex must be non-negative: $extCharIndex" }
        return String(Character.toChars(EMBEDDED_ITEM_CODEPOINT_BASE + extCharIndex))
    }

    /**
     * Sanitizes pipe (`|`), newline (`\r`, `\n`), and NUL characters from `name` and `desc` fields
     * before emitting pipe-terminated `inv_item` lines.
     */
    fun sanitizeMetadataField(value: String): String {
        if (value.isEmpty()) return ""
        val sb = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            when (ch) {
                '|', '\u0000' -> sb.append(' ')

                '\r' -> {
                    sb.append(' ')
                    if (i + 1 < value.length && value[i + 1] == '\n') i++
                }

                '\n' -> sb.append(' ')

                else -> sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }

    /**
     * Enforces Second Life notecard embedding eligibility: allows only non-link, non-Library,
     * non-Trash items where `ownerMask` includes both `PERM_COPY` (`0x8000L`) and
     * `PERM_TRANSFER` (`0x2000L`). Returns `null` when eligible, or a human-readable reason.
     */
    fun embedEligibilityError(
        state: InventoryState,
        item: InventoryItem,
    ): String? = when {
        item.isLink -> "Inventory links cannot be embedded in notecards."
        state.isLibraryItem(item) -> "Library items cannot be embedded in notecards."
        state.isItemInTrash(item) -> "Items in Trash cannot be embedded in notecards."
        !item.canCopy && !item.canTransfer -> "Item requires Copy and Transfer permissions to embed."
        !item.canCopy -> "No-copy items cannot be embedded in notecards."
        !item.canTransfer -> "No-transfer items cannot be embedded in notecards."
        else -> null
    }

    /**
     * Serializes a single [InventoryItem] into Second Life's legacy `inv_item 0` block format
     * matching `LLInventoryItem::exportLegacyStream`.
     */
    fun serializeInvItem(item: InventoryItem): String {
        val assetId = item.assetId ?: UUID(0L, 0L)
        val typeName = ASSET_TYPE_NAME_BY_ID[item.assetType] ?: item.assetType.toString()
        val invTypeName = INV_TYPE_NAME_BY_ID[item.invType] ?: item.invType.toString()
        val safeName = sanitizeMetadataField(item.name)
        val safeDesc = sanitizeMetadataField(item.description)
        return buildString {
            append("\tinv_item\t0\n")
            append("\t{\n")
            append("\t\titem_id\t").append(item.id).append('\n')
            append("\t\tparent_id\t").append(item.parentId).append('\n')
            append("\tpermissions 0\n")
            append("\t{\n")
            append("\t\tbase_mask\t").append(formatHexMask(item.baseMask)).append('\n')
            append("\t\towner_mask\t").append(formatHexMask(item.ownerMask)).append('\n')
            append("\t\tgroup_mask\t").append(formatHexMask(item.groupMask)).append('\n')
            append("\t\teveryone_mask\t").append(formatHexMask(item.everyoneMask)).append('\n')
            append("\t\tnext_owner_mask\t").append(formatHexMask(item.nextOwnerMask)).append('\n')
            append("\t\tcreator_id\t").append(item.creatorId).append('\n')
            append("\t\towner_id\t").append(item.ownerId).append('\n')
            append("\t\tlast_owner_id\t").append(item.lastOwnerId).append('\n')
            append("\t\tgroup_id\t").append(item.groupId).append('\n')
            append("\t}\n")
            append("\t\tasset_id\t").append(assetId).append('\n')
            append("\t\ttype\t").append(typeName).append('\n')
            append("\t\tinv_type\t").append(invTypeName).append('\n')
            append("\t\tflags\t").append(formatHexMask(item.flags.toLong())).append('\n')
            append("\tsale_info\t0\n")
            append("\t{\n")
            append("\t\tsale_type\t").append(saleTypeName(item.saleType)).append('\n')
            append("\t\tsale_price\t").append(item.salePrice.coerceAtLeast(0)).append('\n')
            append("\t}\n")
            append("\t\tname\t").append(safeName).append("|\n")
            append("\t\tdesc\t").append(safeDesc).append("|\n")
            append("\t\tcreation_date\t").append(item.creationDate).append('\n')
            append("\t}")
        }
    }

    /** Creates a [NotecardEmbeddedItem] backed by a serialized `inv_item 0` block from [item]. */
    fun fromInventoryItem(
        item: InventoryItem,
        extCharIndex: Int,
    ): NotecardEmbeddedItem = NotecardEmbeddedItem(
        extCharIndex = extCharIndex,
        itemId = item.id,
        name = sanitizeMetadataField(item.name).ifBlank { "Unnamed Item" },
        description = sanitizeMetadataField(item.description),
        assetType = item.assetType,
        invType = item.invType,
        assetId = item.assetId,
        rawInvItemBlock = serializeInvItem(item),
    )

    /**
     * Serializes [items] into an `LLEmbeddedItems version 1` block matching
     * `LLNotecard::exportEmbeddedItemsStream`. Unmodified entries that carry a
     * [NotecardEmbeddedItem.rawInvItemBlock] are emitted verbatim so simulator-specific
     * metadata is never lost.
     */
    fun serializeEmbeddedItems(items: List<NotecardEmbeddedItem>): ByteArray {
        if (items.isEmpty()) {
            return "LLEmbeddedItems version 1\n{\ncount 0\n}".toByteArray(Charsets.US_ASCII)
        }
        val text = buildString {
            append("LLEmbeddedItems version 1\n{\ncount ")
            append(items.size)
            append('\n')
            for (item in items) {
                append("{\n")
                append("ext char index ").append(item.extCharIndex).append('\n')
                val rawBlock = item.rawInvItemBlock
                if (!rawBlock.isNullOrBlank()) {
                    append(rawBlock.trimEnd('\n', '\r'))
                } else {
                    append(serializeFallbackInvItem(item))
                }
                append("\n}\n")
            }
            append('}')
        }
        return text.toByteArray(Charsets.UTF_8)
    }

    /**
     * Appends [item] to [embeddedItems] and appends its private-use marker character
     * (`U+100000 + extCharIndex`) to [bodyText].
     */
    fun appendEmbeddedItem(
        bodyText: String,
        embeddedItems: List<NotecardEmbeddedItem>,
        item: InventoryItem,
    ): Pair<String, List<NotecardEmbeddedItem>> {
        // A body can carry a marker whose embedded entry is missing (a
        // partially parsed or hand-edited notecard). The new entry must
        // not claim that marker's index, or the orphan position would
        // silently resolve to the newly appended item.
        val maxBodyMarkerIndex = collectEmbeddedMarkers(bodyText)
            .maxOfOrNull { it - EMBEDDED_ITEM_CODEPOINT_BASE } ?: -1
        val nextIndex = maxOf(
            embeddedItems.size,
            (embeddedItems.maxOfOrNull { it.extCharIndex } ?: -1) + 1,
            maxBodyMarkerIndex + 1,
        )
        val entry = fromInventoryItem(item, extCharIndex = nextIndex)
        val updatedBody = bodyText + markerForIndex(nextIndex)
        return updatedBody to (embeddedItems + entry)
    }

    /**
     * Removes the embedded item at [removeIndex], removes its private-use marker character
     * from [bodyText], and sequentially re-indexes all remaining items and their markers to `0..n-1`.
     */
    fun removeEmbeddedItem(
        bodyText: String,
        embeddedItems: List<NotecardEmbeddedItem>,
        removeIndex: Int,
    ): Pair<String, List<NotecardEmbeddedItem>> {
        if (removeIndex !in embeddedItems.indices) {
            return bodyText to embeddedItems
        }
        val removedExtIndex = embeddedItems[removeIndex].extCharIndex
        val remaining = embeddedItems.filterIndexed { idx, _ -> idx != removeIndex }
        val oldToNew = HashMap<Int, Int>(remaining.size)
        val reindexed = remaining.mapIndexed { newIdx, item ->
            // Duplicate ext indices in a malformed block share one marker;
            // the first survivor keeps it rather than the last overwriting.
            oldToNew.putIfAbsent(item.extCharIndex, newIdx)
            item.copy(extCharIndex = newIdx)
        }
        if (bodyText.isEmpty()) {
            return bodyText to reindexed
        }
        val sb = StringBuilder(bodyText.length)
        var i = 0
        while (i < bodyText.length) {
            val cp = bodyText.codePointAt(i)
            val charCount = Character.charCount(cp)
            if (cp >= EMBEDDED_ITEM_CODEPOINT_BASE) {
                val extIdx = cp - EMBEDDED_ITEM_CODEPOINT_BASE
                when {
                    // A surviving entry can share the removed entry's ext
                    // index (duplicate indices in a malformed block); its
                    // marker must follow the survivor, not be deleted.
                    oldToNew.containsKey(extIdx) -> sb.append(markerForIndex(oldToNew.getValue(extIdx)))

                    extIdx == removedExtIndex -> Unit

                    else -> sb.append(bodyText, i, i + charCount)
                }
            } else {
                sb.append(bodyText, i, i + charCount)
            }
            i += charCount
        }
        return sb.toString() to reindexed
    }

    private fun serializeFallbackInvItem(item: NotecardEmbeddedItem): String {
        val synthetic = InventoryItem(
            id = item.itemId,
            parentId = UUID(0L, 0L),
            name = item.name,
            assetType = item.assetType,
            invType = if (item.invType >= 0) item.invType else item.assetType,
            description = item.description,
            assetId = item.assetId,
        )
        return serializeInvItem(synthetic)
    }

    private fun formatHexMask(value: Long): String = "%08x".format(Locale.ROOT, value and 0xFFFFFFFFL)

    /**
     * Replaces Second Life private-use embedded item marker characters (`U+100000` and above,
     * where `extCharIndex = codePoint - 0x100000`) in [bodyText] with readable, unambiguous
     * placeholder tokens (`[[Embedded #<index>: <name>]]`) safe for text-field editing.
     */
    fun encodeBodyForEditing(
        bodyText: String,
        embeddedItems: List<NotecardEmbeddedItem> = emptyList(),
        fallbackLabel: String = "Attachment",
    ): String {
        if (bodyText.isEmpty()) return bodyText
        if (!containsEmbeddedMarker(bodyText)) return bodyText

        val itemsByIndex = buildEmbeddedItemMap(embeddedItems)
        val sb = StringBuilder(bodyText.length)
        var i = 0
        while (i < bodyText.length) {
            val cp = bodyText.codePointAt(i)
            val charCount = Character.charCount(cp)
            if (cp >= EMBEDDED_ITEM_CODEPOINT_BASE) {
                val extIndex = cp - EMBEDDED_ITEM_CODEPOINT_BASE
                val label = itemsByIndex[extIndex]?.name?.takeIf { it.isNotBlank() } ?: fallbackLabel
                sb.append(formatEditableMarkerToken(extIndex, label))
            } else {
                sb.append(bodyText, i, i + charCount)
            }
            i += charCount
        }
        return sb.toString()
    }

    /**
     * Restores exact Second Life private-use embedded item marker code points (`U+100000+`) from
     * editable placeholder tokens produced by [encodeBodyForEditing].
     *
     * Any marker code point present in [originalBodyText] whose placeholder token was deleted or
     * altered during editing is re-appended so `LLEmbeddedItems` references never break.
     */
    fun restoreEmbeddedMarkers(
        editedText: String,
        originalBodyText: String,
        embeddedItems: List<NotecardEmbeddedItem> = emptyList(),
        fallbackLabel: String = "Attachment",
    ): String {
        val originalMarkers = collectEmbeddedMarkers(originalBodyText)
        if (originalMarkers.isEmpty()) return editedText

        val itemsByIndex = buildEmbeddedItemMap(embeddedItems)
        var restored = editedText
        for (cp in originalMarkers) {
            val extIndex = cp - EMBEDDED_ITEM_CODEPOINT_BASE
            val label = itemsByIndex[extIndex]?.name?.takeIf { it.isNotBlank() } ?: fallbackLabel
            val token = formatEditableMarkerToken(extIndex, label)
            val markerStr = String(Character.toChars(cp))
            if (token in restored) {
                restored = restored.replace(token, markerStr)
            }
        }

        val missingMarkers = ArrayList<Int>()
        for (cp in originalMarkers) {
            val markerStr = String(Character.toChars(cp))
            if (markerStr !in restored) {
                val _ = missingMarkers.add(cp)
            }
        }
        if (missingMarkers.isEmpty()) return restored

        val sb = StringBuilder(restored.length + missingMarkers.size * 2 + 1)
        sb.append(restored)
        if (sb.isNotEmpty() && sb[sb.length - 1] != '\n') {
            sb.append('\n')
        }
        for (cp in missingMarkers) {
            sb.append(Character.toChars(cp))
        }
        return sb.toString()
    }

    private fun containsEmbeddedMarker(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (cp >= EMBEDDED_ITEM_CODEPOINT_BASE) return true
            i += Character.charCount(cp)
        }
        return false
    }

    private fun collectEmbeddedMarkers(text: String): List<Int> {
        if (text.isEmpty()) return emptyList()
        val seen = LinkedHashSet<Int>()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (cp >= EMBEDDED_ITEM_CODEPOINT_BASE) {
                val _ = seen.add(cp)
            }
            i += Character.charCount(cp)
        }
        return seen.toList()
    }

    private fun buildEmbeddedItemMap(
        embeddedItems: List<NotecardEmbeddedItem>,
    ): Map<Int, NotecardEmbeddedItem> {
        val itemsByIndex = HashMap<Int, NotecardEmbeddedItem>(embeddedItems.size)
        for (item in embeddedItems) {
            val _ = itemsByIndex.putIfAbsent(item.extCharIndex, item)
        }
        return itemsByIndex
    }

    private fun formatEditableMarkerToken(extIndex: Int, label: String): String {
        val sanitizedLabel = label
            .replace("\r\n", " ")
            .replace('\r', ' ')
            .replace('\n', ' ')
            .replace("]]", "]")
            .trim()
            .ifEmpty { "Attachment" }
        return "[[Embedded #$extIndex: $sanitizedLabel]]"
    }

    /**
     * Parses structured [NotecardEmbeddedItem] entries from a raw `LLEmbeddedItems` block.
     * Brace depth is tracked inside each `inv_item` record so nested `permissions` and
     * `sale_info` sub-blocks cannot overwrite top-level item fields.
     */
    internal fun parseEmbeddedItems(embeddedItemsBlock: ByteArray): List<NotecardEmbeddedItem> {
        if (embeddedItemsBlock.isEmpty()) return emptyList()
        val text = String(embeddedItemsBlock, Charsets.UTF_8).replace("\r\n", "\n")
        val items = ArrayList<NotecardEmbeddedItem>()

        var blockDepth = 0
        var inInvItem = false
        var invItemDepth = 0
        var pendingExtCharIndex = -1
        var fallbackExtCharIndex = 0

        var itemId: UUID? = null
        var assetId: UUID? = null
        var name = ""
        var description = ""
        var assetType = -1
        var invType = -1
        var rawInvItemLines = ArrayList<String>()

        fun resetItemFields() {
            itemId = null
            assetId = null
            name = ""
            description = ""
            assetType = -1
            invType = -1
            rawInvItemLines = ArrayList()
        }

        fun flushItem() {
            val resolvedId = itemId
            if (resolvedId != null) {
                val extIndex = if (pendingExtCharIndex >= 0) pendingExtCharIndex else fallbackExtCharIndex
                val rawBlock = if (rawInvItemLines.isNotEmpty()) rawInvItemLines.joinToString("\n") else null
                items += NotecardEmbeddedItem(
                    extCharIndex = extIndex,
                    itemId = resolvedId,
                    name = name.ifBlank { "Unnamed Item" },
                    description = description,
                    assetType = assetType,
                    invType = invType,
                    assetId = assetId,
                    rawInvItemBlock = rawBlock,
                )
                fallbackExtCharIndex = maxOf(fallbackExtCharIndex + 1, extIndex + 1)
            }
            resetItemFields()
            pendingExtCharIndex = -1
        }

        for (rawLine in text.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) {
                if (inInvItem) rawInvItemLines += rawLine
                continue
            }

            if (!inInvItem) {
                if (blockDepth == 2 && trimmed.startsWith("ext char index ")) {
                    pendingExtCharIndex = trimmed.removePrefix("ext char index ").trim().toIntOrNull() ?: -1
                } else if (blockDepth == 2 && trimmed.startsWith("inv_item")) {
                    resetItemFields()
                    inInvItem = true
                    invItemDepth = 0
                    rawInvItemLines += rawLine
                    for (ch in trimmed) {
                        if (ch == '{') {
                            blockDepth++
                            invItemDepth++
                        } else if (ch == '}') {
                            if (blockDepth > 0) blockDepth--
                            if (invItemDepth > 0) invItemDepth--
                        }
                    }
                    continue
                }

                for (ch in trimmed) {
                    if (ch == '{') {
                        blockDepth++
                    } else if (ch == '}') {
                        if (blockDepth > 0) blockDepth--
                        if (blockDepth < 2) {
                            pendingExtCharIndex = -1
                        }
                    }
                }
            } else {
                rawInvItemLines += rawLine
                if (trimmed == "{") {
                    blockDepth++
                    invItemDepth++
                    continue
                }
                if (trimmed == "}") {
                    if (blockDepth > 0) blockDepth--
                    if (invItemDepth > 0) invItemDepth--
                    if (invItemDepth == 0) {
                        flushItem()
                        inInvItem = false
                    }
                    continue
                }

                if (invItemDepth == 1) {
                    val sep = trimmed.indexOfFirst { it == ' ' || it == '\t' }
                    if (sep > 0) {
                        val key = trimmed.substring(0, sep).trim()
                        val value = trimmed.substring(sep + 1).trim()
                        when (key) {
                            "item_id" -> itemId = runCatching { UUID.fromString(value) }.getOrNull()
                            "asset_id" -> assetId = runCatching { UUID.fromString(value) }.getOrNull()
                            "name" -> name = value.removeSuffix("|")
                            "desc" -> description = value.removeSuffix("|")
                            "type" -> assetType = value.toIntOrNull() ?: (ASSET_TYPE_MAP[value.lowercase(Locale.ROOT)] ?: -1)
                            "inv_type" -> invType = value.toIntOrNull() ?: (INV_TYPE_MAP[value.lowercase(Locale.ROOT)] ?: -1)
                        }
                    }
                }

                // Only count structural braces on non-text lines (ignore braces inside name/desc values).
                val isTextValueLine = invItemDepth == 1 && (trimmed.startsWith("name") || trimmed.startsWith("desc"))
                if (!isTextValueLine) {
                    for (ch in trimmed) {
                        if (ch == '{') {
                            blockDepth++
                            invItemDepth++
                        } else if (ch == '}') {
                            if (blockDepth > 0) blockDepth--
                            if (invItemDepth > 0) invItemDepth--
                            if (invItemDepth == 0) {
                                flushItem()
                                inInvItem = false
                                break
                            }
                        }
                    }
                }
            }
        }
        if (inInvItem) {
            flushItem()
        }
        return items
    }

    private fun decodeCleanUtf8(bytes: ByteArray, offset: Int, length: Int): String {
        if (length <= 0) return ""
        // Strip trailing NUL terminator if present in legacy assets.
        var actualLen = length
        while (actualLen > 0 && bytes[offset + actualLen - 1] == 0.toByte()) {
            actualLen--
        }
        return String(bytes, offset, actualLen, Charsets.UTF_8).replace("\r\n", "\n")
    }

    private fun skipUtf8Bom(bytes: ByteArray): Int = if (bytes.size >= 3 &&
        bytes[0] == 0xEF.toByte() &&
        bytes[1] == 0xBB.toByte() &&
        bytes[2] == 0xBF.toByte()
    ) {
        3
    } else {
        0
    }

    private fun skipHorizontalWhitespace(bytes: ByteArray, from: Int, to: Int): Int {
        var i = from
        while (i < to && (bytes[i] == ' '.code.toByte() || bytes[i] == '\t'.code.toByte())) i++
        return i
    }

    private fun trimTrailingHorizontalWhitespace(bytes: ByteArray, from: Int, to: Int): Int {
        var i = to
        while (i > from && (bytes[i - 1] == ' '.code.toByte() || bytes[i - 1] == '\t'.code.toByte())) i--
        return i
    }

    private fun isPipeTerminatedFreeTextLine(bytes: ByteArray, start: Int, end: Int): Boolean {
        if (end <= start || bytes[end - 1] != '|'.code.toByte()) return false
        return startsWithFreeTextField(bytes, start, end, NAME_FIELD) ||
            startsWithFreeTextField(bytes, start, end, DESC_FIELD)
    }

    private fun startsWithFreeTextField(bytes: ByteArray, start: Int, end: Int, field: ByteArray): Boolean {
        if (!startsWithAt(bytes, start, field, end)) return false
        val afterField = start + field.size
        if (afterField >= end) return false
        val sep = bytes[afterField]
        return sep == ' '.code.toByte() || sep == '\t'.code.toByte() || sep == '|'.code.toByte()
    }

    private fun indexOfByte(bytes: ByteArray, target: Byte, from: Int): Int {
        for (i in from until bytes.size) {
            if (bytes[i] == target) return i
        }
        return -1
    }

    private fun startsWithAt(bytes: ByteArray, offset: Int, prefix: ByteArray, limit: Int = bytes.size): Boolean {
        if (offset < 0 || offset + prefix.size > limit) return false
        for (i in prefix.indices) {
            if (bytes[offset + i] != prefix[i]) return false
        }
        return true
    }
}
