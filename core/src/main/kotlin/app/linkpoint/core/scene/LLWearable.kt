package app.linkpoint.core.scene

import app.linkpoint.core.model.WearableType
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Permissions block inside an `LLWearable` version 22 asset (`LLPermissions::exportLegacyStream`).
 */
data class WearablePermissions(
    val version: Int = 0,
    val baseMask: Long = PERM_ALL,
    val ownerMask: Long = PERM_ALL,
    val groupMask: Long = 0L,
    val everyoneMask: Long = 0L,
    val nextOwnerMask: Long = PERM_DEFAULT_NEXT_OWNER,
    val creatorId: UUID = NULL_UUID,
    val ownerId: UUID = NULL_UUID,
    val lastOwnerId: UUID = NULL_UUID,
    val groupId: UUID = NULL_UUID,
) {
    /** True when the owner has modify rights (`PERM_MODIFY = 0x00004000`). */
    val isModifiable: Boolean
        get() = (ownerMask and PERM_MODIFY) != 0L && (baseMask and PERM_MODIFY) != 0L

    companion object {
        val NULL_UUID: UUID = UUID(0L, 0L)
        const val PERM_TRANSFER: Long = 0x00002000L
        const val PERM_MODIFY: Long = 0x00004000L
        const val PERM_COPY: Long = 0x00008000L
        const val PERM_MOVE: Long = 0x00080000L
        const val PERM_ALL: Long = 0x7FFFFFFFL
        const val PERM_DEFAULT_NEXT_OWNER: Long = 0x00082000L // MOVE | TRANSFER

        /** Permissions block for a newly created wearable copy owned and modifiable by [ownerId]. */
        fun forNewOwnedCopy(
            ownerId: UUID = NULL_UUID,
            nextOwnerMask: Long = PERM_DEFAULT_NEXT_OWNER,
        ): WearablePermissions = WearablePermissions(
            baseMask = PERM_ALL,
            ownerMask = PERM_ALL,
            groupMask = 0L,
            everyoneMask = 0L,
            nextOwnerMask = nextOwnerMask and 0xFFFFFFFFL,
            creatorId = ownerId,
            ownerId = ownerId,
            lastOwnerId = NULL_UUID,
            groupId = NULL_UUID,
        )
    }
}

/**
 * Sale info block inside an `LLWearable` version 22 asset (`LLSaleInfo::exportLegacyStream`).
 */
data class WearableSaleInfo(
    val version: Int = 0,
    val saleType: String = "not",
    val salePrice: Int = 10,
)

/**
 * Canonical, lossless Second Life / OpenSim `LLWearable` version 22 asset model, parser, and serializer
 * matching `LLWearable::importStream` / `LLWearable::exportStream` (`llwearable.cpp`).
 *
 * Preserves header fields, permissions, sale info, wearable type code, all parameter IDs
 * (including unrecognized desktop-authored visual params), and all texture entry indices/UUIDs
 * (including `NULL_UUID`) in deterministic insertion order across parse -> edit -> serialize round trips.
 */
data class LLWearable(
    val version: Int = FORMAT_VERSION,
    val name: String = "",
    val description: String = "",
    val permissions: WearablePermissions = WearablePermissions(),
    val saleInfo: WearableSaleInfo = WearableSaleInfo(),
    val typeCode: Int = WearableType.SHAPE.code,
    val parameters: Map<Int, Float> = emptyMap(),
    val textures: Map<Int, UUID> = emptyMap(),
) {
    /** Resolved [WearableType] for [typeCode], or null for unrecognized future wearable codes. */
    val wearableType: WearableType?
        get() = WearableType.fromCode(typeCode)

    /** Return a copy with [paramId] set to [value], preserving all other parameters and order. */
    fun withParameter(paramId: Int, value: Float): LLWearable {
        val next = LinkedHashMap(parameters)
        next[paramId] = value
        return copy(parameters = next)
    }

    /** Return a copy with [teIndex] set to [textureId], preserving all other texture entries and order. */
    fun withTexture(teIndex: Int, textureId: UUID): LLWearable {
        val next = LinkedHashMap(textures)
        next[teIndex] = textureId
        return copy(textures = next)
    }

    /**
     * Read the normalized `0f..1f` slider value for [spec] from [parameters], or `null` when
     * [ShapeSliderSpec.wearableParamId] is absent from this wearable.
     */
    fun readSliderNormalizedOrNull(spec: ShapeSliderSpec): Float? {
        val raw = parameters[spec.wearableParamId] ?: return null
        return VisualParams.wearableFloatToNormalized(spec, raw)
    }

    /** Read the normalized `0f..1f` slider value for [spec] from [parameters], falling back to [ShapeSliderSpec.defaultNormalized]. */
    fun readSliderNormalized(spec: ShapeSliderSpec): Float = readSliderNormalizedOrNull(spec) ?: spec.defaultNormalized

    /** Return a copy with [spec] updated from a normalized `0f..1f` slider value using official `avatar_lad.xml` bounds. */
    fun withSliderNormalized(spec: ShapeSliderSpec, normalized: Float): LLWearable = withParameter(spec.wearableParamId, VisualParams.normalizedToWearableFloat(spec, normalized))

    /**
     * Return a copy representing a newly saved owned wearable copy with full-modify permissions,
     * clean sale info, and [newName] (keeping [name] when [newName] is null or blank).
     */
    fun asOwnedEditableCopy(
        newName: String? = null,
        ownerId: UUID = WearablePermissions.NULL_UUID,
        nextOwnerMask: Long = WearablePermissions.PERM_DEFAULT_NEXT_OWNER,
    ): LLWearable {
        val resolvedName = newName?.trim()?.takeIf { it.isNotEmpty() }?.take(63) ?: name
        return copy(
            version = FORMAT_VERSION,
            name = resolvedName,
            permissions = WearablePermissions.forNewOwnedCopy(
                ownerId = ownerId,
                nextOwnerMask = nextOwnerMask,
            ),
            saleInfo = WearableSaleInfo(),
        )
    }

    /**
     * Apply the slider values encoded in [visualParams] onto this wearable using official
     * `avatar_lad.xml` ranges, preserving all unedited parameters, permissions, sale info,
     * description, and textures.
     */
    fun withVisualParams(
        visualParams: ByteArray,
        specs: List<ShapeSliderSpec> = VisualParams.EDITABLE_SLIDERS,
    ): LLWearable {
        val merged = LinkedHashMap<Int, Float>(parameters)
        for (spec in specs) {
            if (spec.paramIndex in visualParams.indices) {
                val normalized = VisualParams.readSlider(visualParams, spec)
                merged[spec.wearableParamId] = VisualParams.normalizedToWearableFloat(spec, normalized)
            }
        }
        return copy(version = FORMAT_VERSION, parameters = merged)
    }

    /**
     * Apply all canonical `group="0"` wire parameters owned by [slot] encoded in [visualParams]
     * onto this wearable using official `avatar_lad.xml` ranges (covering both curated sliders
     * and uncurated wearable parameters), preserving all other parameters, permissions, sale info,
     * description, and textures.
     */
    fun withSlotVisualParams(
        visualParams: ByteArray,
        slot: WearableType? = wearableType,
    ): LLWearable {
        val targetSlot = slot ?: return this
        val extracted = VisualParams.extractWireParams(targetSlot, visualParams)
        if (extracted.isEmpty()) return this
        val merged = LinkedHashMap<Int, Float>(parameters)
        merged.putAll(extracted)
        return copy(version = FORMAT_VERSION, parameters = merged)
    }

    /**
     * Apply all `group="0"` parameters owned by this wearable (both curated sliders and uncurated
     * `shape_params.json` wire parameters) onto a 249-byte `AvatarAppearance.visualParams` array
     * for live local preview and `AgentSetAppearance` sync.
     */
    fun applyToVisualParams(base: ByteArray): ByteArray {
        val out = ensureStandardParamArray(base)
        val type = wearableType ?: return out
        for ((paramId, rawValue) in parameters) {
            val spec = VisualParams.sliderFor(type, paramId)
            val wireIndex: Int
            val normalized: Float
            if (spec != null) {
                wireIndex = spec.paramIndex
                normalized = VisualParams.wearableFloatToNormalized(spec, rawValue)
            } else {
                val projected = VisualParams.projectWireParam(type, paramId, rawValue) ?: continue
                wireIndex = projected.first
                normalized = projected.second
            }
            if (wireIndex in out.indices) {
                out[wireIndex] = (normalized * 255f).roundToInt().coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    /**
     * Project the specified [specs] from this wearable's parameter table onto a 249-byte
     * `AvatarAppearance.visualParams` array.
     */
    fun applyToVisualParams(
        base: ByteArray,
        specs: List<ShapeSliderSpec>,
    ): ByteArray {
        var out = ensureStandardParamArray(base)
        for (spec in specs) {
            val rawFloat = parameters[spec.wearableParamId] ?: continue
            val normalized = VisualParams.wearableFloatToNormalized(spec, rawFloat)
            out = VisualParams.writeSlider(out, spec, normalized)
        }
        return out
    }

    internal fun formatPermissionsBlock(): String = buildString {
        append("\tpermissions ").append(permissions.version).append('\n')
        append("\t{\n")
        append("\t\tbase_mask\t").append(formatMask(permissions.baseMask)).append('\n')
        append("\t\towner_mask\t").append(formatMask(permissions.ownerMask)).append('\n')
        append("\t\tgroup_mask\t").append(formatMask(permissions.groupMask)).append('\n')
        append("\t\teveryone_mask\t").append(formatMask(permissions.everyoneMask)).append('\n')
        append("\t\tnext_owner_mask\t").append(formatMask(permissions.nextOwnerMask)).append('\n')
        append("\t\tcreator_id\t").append(permissions.creatorId).append('\n')
        append("\t\towner_id\t").append(permissions.ownerId).append('\n')
        append("\t\tlast_owner_id\t").append(permissions.lastOwnerId).append('\n')
        append("\t\tgroup_id\t").append(permissions.groupId).append('\n')
        append("\t}")
    }

    internal fun formatSaleInfoBlock(): String = buildString {
        append("\tsale_info\t").append(saleInfo.version).append('\n')
        append("\t{\n")
        append("\t\tsale_type\t").append(saleInfo.saleType.ifBlank { "not" }).append('\n')
        append("\t\tsale_price\t").append(saleInfo.salePrice).append('\n')
        append("\t}")
    }

    /** Serialize to canonical `LLWearable version 22` text format (`LLWearable::exportStream`). */
    fun serialize(): String = buildString(1024) {
        append("LLWearable version ").append(FORMAT_VERSION).append('\n')
        append(sanitizeSingleLine(name)).append('\n')
        append(sanitizeSingleLine(description)).append('\n')
        append(formatPermissionsBlock()).append('\n')
        append(formatSaleInfoBlock()).append('\n')
        append("type ").append(typeCode).append('\n')
        append("parameters ").append(parameters.size).append('\n')
        for ((paramId, value) in parameters) {
            append(paramId).append(' ').append(formatParamFloat(value)).append('\n')
        }
        append("textures ").append(textures.size).append('\n')
        for ((teIndex, textureId) in textures) {
            append(teIndex).append(' ').append(textureId).append('\n')
        }
    }

    /** Serialize to UTF-8 bytes suitable for `UpdateWearableAgentInventory` / `UpdateAgentInventory` / `NewFileAgentInventory` upload. */
    fun serializeBytes(): ByteArray = serialize().toByteArray(Charsets.UTF_8)

    companion object {
        const val FORMAT_VERSION: Int = 22
        const val MIN_SUPPORTED_VERSION: Int = 16
        private const val HEADER_PREFIX = "LLWearable version "

        /** Build a default wearable populated with curated default sliders for [wearableType]. */
        fun createDefault(
            wearableType: WearableType,
            name: String = "New ${wearableType.label}",
            description: String = "",
            creatorId: UUID = WearablePermissions.NULL_UUID,
            ownerId: UUID = WearablePermissions.NULL_UUID,
            seedVisualParams: ByteArray? = null,
        ): LLWearable {
            val params = LinkedHashMap<Int, Float>()
            for (spec in VisualParams.slidersFor(wearableType)) {
                val normalized = if (seedVisualParams != null && seedVisualParams.isNotEmpty()) {
                    VisualParams.readSlider(seedVisualParams, spec)
                } else {
                    spec.defaultNormalized
                }
                params[spec.wearableParamId] = VisualParams.normalizedToWearableFloat(spec, normalized)
            }
            return LLWearable(
                version = FORMAT_VERSION,
                name = name,
                description = description,
                permissions = WearablePermissions(
                    creatorId = creatorId,
                    ownerId = ownerId,
                    lastOwnerId = ownerId,
                ),
                saleInfo = WearableSaleInfo(),
                typeCode = wearableType.code,
                parameters = params,
                textures = emptyMap(),
            )
        }

        /** Parse an `LLWearable` asset from raw UTF-8/ASCII bytes (stripping optional UTF-8 BOM and trailing NUL bytes). */
        fun parse(bytes: ByteArray): LLWearable {
            if (bytes.isEmpty()) {
                throw IllegalArgumentException("Wearable asset payload is empty.")
            }
            var start = 0
            if (bytes.size >= 3 &&
                bytes[0] == 0xEF.toByte() &&
                bytes[1] == 0xBB.toByte() &&
                bytes[2] == 0xBF.toByte()
            ) {
                start = 3
            }
            var end = bytes.size
            while (end > start && bytes[end - 1] == 0.toByte()) {
                end--
            }
            return parse(String(bytes, start, end - start, Charsets.UTF_8))
        }

        /** Parse an `LLWearable` version 16..22 asset text. */
        fun parse(text: String): LLWearable {
            val cleaned = text.removePrefix("\uFEFF").trimEnd('\u0000')
            val lines = cleaned.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            var idx = 0
            while (idx < lines.size && lines[idx].isBlank()) idx++
            if (idx >= lines.size) {
                throw IllegalArgumentException("Wearable asset is blank.")
            }
            val headerLine = lines[idx].trim()
            if (!headerLine.startsWith(HEADER_PREFIX)) {
                throw IllegalArgumentException("Invalid LLWearable header: '$headerLine'")
            }
            val version = headerLine.removePrefix(HEADER_PREFIX).trim().toIntOrNull()
                ?: throw IllegalArgumentException("Invalid LLWearable version in header: '$headerLine'")
            if (version !in MIN_SUPPORTED_VERSION..FORMAT_VERSION) {
                throw IllegalArgumentException("Unsupported LLWearable version: $version")
            }
            idx++

            val name = if (idx < lines.size) {
                lines[idx++].trimEnd()
            } else {
                ""
            }

            // Optional description line before the `permissions` block (v22 writes a line even when empty).
            val description = if (idx < lines.size && !isStrictSectionStart(lines, idx)) {
                lines[idx++].trimEnd()
            } else {
                ""
            }

            var permissions = WearablePermissions()
            var saleInfo = WearableSaleInfo()
            var typeCode = WearableType.SHAPE.code
            val parameters = LinkedHashMap<Int, Float>()
            val textures = LinkedHashMap<Int, UUID>()

            while (idx < lines.size) {
                val trimmed = lines[idx].trim()
                idx++
                if (trimmed.isEmpty()) continue

                when {
                    trimmed.startsWith("permissions") -> {
                        val permVer = trimmed.substringAfter("permissions").trim().toIntOrNull() ?: 0
                        val (block, nextIdx) = readBracedBlock(lines, idx)
                        idx = nextIdx
                        permissions = parsePermissions(permVer, block)
                    }

                    trimmed.startsWith("sale_info") -> {
                        val saleVer = trimmed.substringAfter("sale_info").trim().toIntOrNull() ?: 0
                        val (block, nextIdx) = readBracedBlock(lines, idx)
                        idx = nextIdx
                        saleInfo = parseSaleInfo(saleVer, block)
                    }

                    trimmed.startsWith("type ") || trimmed.startsWith("type\t") -> {
                        typeCode = trimmed.substringAfter("type").trim().toIntOrNull()
                            ?: throw IllegalArgumentException("Invalid LLWearable type line: '$trimmed'")
                    }

                    trimmed.startsWith("parameters") -> {
                        val declaredCount = trimmed.substringAfter("parameters").trim().toIntOrNull() ?: 0
                        var read = 0
                        while (idx < lines.size && read < declaredCount) {
                            val paramLine = lines[idx].trim()
                            if (paramLine.isEmpty()) {
                                idx++
                                continue
                            }
                            if (paramLine.startsWith("textures")) break
                            val tokens = paramLine.split(WHITESPACE_REGEX)
                            if (tokens.size >= 2) {
                                val paramId = tokens[0].toIntOrNull()
                                val value = tokens[1].toFloatOrNull()
                                if (paramId != null && value != null && value.isFinite()) {
                                    parameters[paramId] = value
                                }
                            }
                            idx++
                            read++
                        }
                    }

                    trimmed.startsWith("textures") -> {
                        val declaredCount = trimmed.substringAfter("textures").trim().toIntOrNull() ?: 0
                        var read = 0
                        while (idx < lines.size && read < declaredCount) {
                            val texLine = lines[idx].trim()
                            if (texLine.isEmpty()) {
                                idx++
                                continue
                            }
                            val tokens = texLine.split(WHITESPACE_REGEX)
                            if (tokens.size >= 2) {
                                val teIndex = tokens[0].toIntOrNull()
                                val uuid = parseUuidOrNull(tokens[1])
                                if (teIndex != null && uuid != null) {
                                    textures[teIndex] = uuid
                                }
                            }
                            idx++
                            read++
                        }
                    }
                }
            }

            return LLWearable(
                version = version,
                name = name,
                description = description,
                permissions = permissions,
                saleInfo = saleInfo,
                typeCode = typeCode,
                parameters = parameters,
                textures = textures,
            )
        }

        private val WHITESPACE_REGEX = Regex("\\s+")

        private fun isBracedSectionHeader(lines: List<String>, idx: Int): Boolean {
            val trimmed = lines[idx].trim()
            if (trimmed.isEmpty()) return false
            val tokens = trimmed.split(WHITESPACE_REGEX)
            if (tokens[0] != "permissions" && tokens[0] != "sale_info") return false
            val validHeader = tokens.size == 1 || (tokens.size == 2 && tokens[1].toIntOrNull() != null)
            if (!validHeader) return false
            var next = idx + 1
            while (next < lines.size && lines[next].trim().isEmpty()) next++
            return next < lines.size && lines[next].trim() == "{"
        }

        private fun isStrictSectionStart(lines: List<String>, idx: Int): Boolean {
            val trimmed = lines[idx].trim()
            if (trimmed.isEmpty()) return false
            val tokens = trimmed.split(WHITESPACE_REGEX)
            return when (tokens[0]) {
                "permissions", "sale_info" -> isBracedSectionHeader(lines, idx)

                "type", "parameters", "textures" ->
                    tokens.size == 2 &&
                        tokens[1].toIntOrNull() != null &&
                        ((idx + 1) until lines.size).none { isBracedSectionHeader(lines, it) }

                else -> false
            }
        }

        private fun ensureStandardParamArray(base: ByteArray): ByteArray = if (base.size >= VisualParams.STANDARD_PARAM_COUNT) {
            base.copyOf()
        } else {
            VisualParams.defaultParams().also { dst ->
                base.copyInto(dst, endIndex = minOf(base.size, dst.size))
            }
        }

        private fun readBracedBlock(lines: List<String>, startIdx: Int): Pair<List<String>, Int> {
            var idx = startIdx
            while (idx < lines.size && lines[idx].trim().isEmpty()) idx++
            if (idx < lines.size && lines[idx].trim() == "{") {
                idx++
            }
            val content = ArrayList<String>()
            while (idx < lines.size) {
                val t = lines[idx].trim()
                idx++
                if (t == "}") break
                if (t.isNotEmpty()) content += t
            }
            return content to idx
        }

        private fun parsePermissions(version: Int, blockLines: List<String>): WearablePermissions {
            var baseMask = WearablePermissions.PERM_ALL
            var ownerMask = WearablePermissions.PERM_ALL
            var groupMask = 0L
            var everyoneMask = 0L
            var nextOwnerMask = WearablePermissions.PERM_DEFAULT_NEXT_OWNER
            var creatorId = WearablePermissions.NULL_UUID
            var ownerId = WearablePermissions.NULL_UUID
            var lastOwnerId = WearablePermissions.NULL_UUID
            var groupId = WearablePermissions.NULL_UUID

            for (line in blockLines) {
                val tokens = line.split(WHITESPACE_REGEX, limit = 2)
                if (tokens.size < 2) continue
                val key = tokens[0]
                val rawVal = tokens[1].trim()
                when (key) {
                    "base_mask" -> rawVal.toLongOrNull(16)?.let { baseMask = it and 0xFFFFFFFFL }
                    "owner_mask" -> rawVal.toLongOrNull(16)?.let { ownerMask = it and 0xFFFFFFFFL }
                    "group_mask" -> rawVal.toLongOrNull(16)?.let { groupMask = it and 0xFFFFFFFFL }
                    "everyone_mask" -> rawVal.toLongOrNull(16)?.let { everyoneMask = it and 0xFFFFFFFFL }
                    "next_owner_mask" -> rawVal.toLongOrNull(16)?.let { nextOwnerMask = it and 0xFFFFFFFFL }
                    "creator_id" -> parseUuidOrNull(rawVal)?.let { creatorId = it }
                    "owner_id" -> parseUuidOrNull(rawVal)?.let { ownerId = it }
                    "last_owner_id" -> parseUuidOrNull(rawVal)?.let { lastOwnerId = it }
                    "group_id" -> parseUuidOrNull(rawVal)?.let { groupId = it }
                }
            }
            return WearablePermissions(
                version = version,
                baseMask = baseMask,
                ownerMask = ownerMask,
                groupMask = groupMask,
                everyoneMask = everyoneMask,
                nextOwnerMask = nextOwnerMask,
                creatorId = creatorId,
                ownerId = ownerId,
                lastOwnerId = lastOwnerId,
                groupId = groupId,
            )
        }

        private fun parseSaleInfo(version: Int, blockLines: List<String>): WearableSaleInfo {
            var saleType = "not"
            var salePrice = 10
            for (line in blockLines) {
                val tokens = line.split(WHITESPACE_REGEX, limit = 2)
                if (tokens.size < 2) continue
                when (tokens[0]) {
                    "sale_type" -> saleType = tokens[1].trim()
                    "sale_price" -> tokens[1].trim().toIntOrNull()?.let { salePrice = it }
                }
            }
            return WearableSaleInfo(version = version, saleType = saleType, salePrice = salePrice)
        }

        private fun parseUuidOrNull(raw: String): UUID? = try {
            UUID.fromString(raw)
        } catch (_: IllegalArgumentException) {
            null
        }

        private fun formatMask(mask: Long): String = String.format(Locale.US, "%08x", mask and 0xFFFFFFFFL)

        private fun formatParamFloat(value: Float): String {
            if (!value.isFinite() || value == 0f) return "0"
            if (abs(value) < 1e-6f) return value.toString()
            val formatted = String.format(Locale.US, "%.6f", value)
                .trimEnd('0')
                .trimEnd('.')
            return if (formatted == "-0" || formatted.isEmpty()) "0" else formatted
        }

        private fun sanitizeSingleLine(raw: String): String = raw.replace('\r', ' ').replace('\n', ' ')
    }
}
