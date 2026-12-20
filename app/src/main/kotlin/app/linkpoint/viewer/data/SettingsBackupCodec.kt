package app.linkpoint.viewer.data

import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.viewer.diagnostics.AutoBugReporter
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Strongly-typed preference value carried in backup files and in-memory rollback snapshots. */
sealed class TypedPrefValue {
    abstract val type: PrefValueType

    data class StringVal(val value: String) : TypedPrefValue() {
        override val type: PrefValueType = PrefValueType.STRING
    }

    data class BooleanVal(val value: Boolean) : TypedPrefValue() {
        override val type: PrefValueType = PrefValueType.BOOLEAN
    }

    data class IntVal(val value: Int) : TypedPrefValue() {
        override val type: PrefValueType = PrefValueType.INT
    }

    data class LongVal(val value: Long) : TypedPrefValue() {
        override val type: PrefValueType = PrefValueType.LONG
    }

    data class FloatVal(val value: Float) : TypedPrefValue() {
        override val type: PrefValueType = PrefValueType.FLOAT
    }

    companion object {
        /** Converts a raw SharedPreferences entry value if it matches [expectedType]; returns null otherwise. */
        fun fromRaw(raw: Any?, expectedType: PrefValueType): TypedPrefValue? = when (expectedType) {
            PrefValueType.STRING -> (raw as? String)?.let { StringVal(it) }
            PrefValueType.BOOLEAN -> (raw as? Boolean)?.let { BooleanVal(it) }
            PrefValueType.INT -> (raw as? Int)?.let { IntVal(it) }
            PrefValueType.LONG -> (raw as? Long)?.let { LongVal(it) }
            PrefValueType.FLOAT -> (raw as? Float)?.takeIf { it.isFinite() }?.let { FloatVal(it) }
        }
    }
}

/** Parsed, validated representation of a versioned Linkpoint settings backup JSON document. */
data class SettingsBackupDocument(
    val schemaVersion: Int,
    val exportedAtUtc: String,
    val appVersion: String,
    val categories: Map<SettingsCategory, Map<String, TypedPrefValue>>,
) {
    /** Total number of allowlisted preference entries across all categories in this backup. */
    val totalEntryCount: Int
        get() = categories.values.sumOf { it.size }

    /** Entry count for a single [category]. */
    fun entryCountFor(category: SettingsCategory): Int = categories[category]?.size ?: 0

    /** Categories that have at least one entry in this backup. */
    fun nonEmptyCategories(): Set<SettingsCategory> = categories.filterValues { it.isNotEmpty() }.keys
}

/** Fail-closed error codes returned by [SettingsBackupCodec.decode]. */
enum class SettingsBackupError {
    MALFORMED_JSON,
    UNSUPPORTED_SCHEMA_VERSION,
    MISSING_CATEGORIES,
    UNKNOWN_CATEGORY,
    UNKNOWN_OR_FORBIDDEN_KEY,
    TYPE_MISMATCH,
}

/** Result of decoding and validating a settings backup JSON string. */
sealed class SettingsBackupParseResult {
    data class Success(val document: SettingsBackupDocument) : SettingsBackupParseResult()

    data class Failure(
        val error: SettingsBackupError,
        val detail: String,
    ) : SettingsBackupParseResult()
}

/** In-memory snapshot captured prior to a scoped/global reset or import for instant Undo rollback. */
data class SettingsRollbackSnapshot(
    val categories: Set<SettingsCategory>,
    val previousValues: Map<SettingsCategory, Map<String, TypedPrefValue>>,
) {
    val totalAffectedEntries: Int
        get() = previousValues.values.sumOf { it.size }
}

/** Summary returned after applying a validated [SettingsBackupDocument]. */
data class SettingsImportResult(
    val appliedCategories: Set<SettingsCategory>,
    val appliedEntryCount: Int,
    val rollbackSnapshot: SettingsRollbackSnapshot,
)

/**
 * Clean-room JSON codec for Linkpoint settings backup files using `kotlinx.serialization.json`.
 *
 * Enforces fail-closed validation: rejects malformed JSON, unsupported or future `schemaVersion`,
 * unknown categories, keys outside [PrefsKeyRegistry] (including all secret and device-bound keys),
 * keys placed under the wrong category, and primitive type mismatches.
 */
object SettingsBackupCodec {
    const val CURRENT_SCHEMA_VERSION: Int = 1
    const val MIME_TYPE_JSON: String = "application/json"

    /** Maximum settings backup document size accepted during SAF restore (2 MiB). */
    const val MAX_BACKUP_FILE_BYTES: Long = 2L * 1024L * 1024L

    private const val FIELD_SCHEMA_VERSION = "schemaVersion"
    private const val FIELD_EXPORTED_AT_UTC = "exportedAtUtc"
    private const val FIELD_APP_VERSION = "appVersion"
    private const val FIELD_CATEGORIES = "categories"
    private const val FIELD_TYPE = "type"
    private const val FIELD_VALUE = "value"

    @OptIn(ExperimentalSerializationApi::class)
    private val backupJson = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
        encodeDefaults = true
    }

    @Serializable
    private data class TypedPrefEntryDto(
        val type: String,
        val value: JsonPrimitive,
    )

    @Serializable
    private data class SettingsBackupEnvelopeDto(
        val schemaVersion: Int,
        val exportedAtUtc: String,
        val appVersion: String,
        val categories: Map<String, Map<String, TypedPrefEntryDto>>,
    )

    private val FILE_NAME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").withZone(ZoneOffset.UTC)

    /** Builds the default SAF export filename (`linkpoint-settings-YYYYMMDD-HHMM.json`, UTC). */
    fun defaultBackupFileName(now: Instant = Instant.now()): String = "linkpoint-settings-${FILE_NAME_FORMATTER.format(now)}.json"

    /**
     * Encodes [document] into pretty-printed JSON. Any key failing [PrefsKeyRegistry.resolve]
     * or mismatched with its category/type is rejected before serialization so secrets can never leak.
     */
    fun encode(document: SettingsBackupDocument): String {
        val categoriesMap = LinkedHashMap<String, Map<String, TypedPrefEntryDto>>()
        for (category in SettingsCategory.entries) {
            val entries = document.categories[category] ?: continue
            val catMap = LinkedHashMap<String, TypedPrefEntryDto>(entries.size)
            for (key in entries.keys.sorted()) {
                val resolved = PrefsKeyRegistry.resolve(key)
                    ?: throw IllegalArgumentException("Key '$key' is not allowlisted for settings export")
                require(resolved.category == category) {
                    "Key '$key' belongs to ${resolved.category.wireKey}, not ${category.wireKey}"
                }
                val typed = entries.getValue(key)
                require(typed.type == resolved.valueType) {
                    "Key '$key' expects ${resolved.valueType.wireName}, got ${typed.type.wireName}"
                }
                val primitive = when (typed) {
                    is TypedPrefValue.StringVal -> JsonPrimitive(typed.value)

                    is TypedPrefValue.BooleanVal -> JsonPrimitive(typed.value)

                    is TypedPrefValue.IntVal -> JsonPrimitive(typed.value)

                    is TypedPrefValue.LongVal -> JsonPrimitive(typed.value)

                    is TypedPrefValue.FloatVal -> {
                        require(typed.value.isFinite()) { "Key '$key' has non-finite float value" }
                        JsonPrimitive(typed.value.toDouble())
                    }
                }
                catMap[key] = TypedPrefEntryDto(type = typed.type.wireName, value = primitive)
            }
            categoriesMap[category.wireKey] = catMap
        }
        return backupJson.encodeToString(
            SettingsBackupEnvelopeDto.serializer(),
            SettingsBackupEnvelopeDto(
                schemaVersion = document.schemaVersion,
                exportedAtUtc = document.exportedAtUtc,
                appVersion = document.appVersion,
                categories = categoriesMap,
            ),
        )
    }

    /**
     * Parses and fail-closed validates a JSON backup string.
     */
    fun decode(rawJson: String): SettingsBackupParseResult {
        if (rawJson.isBlank()) {
            return SettingsBackupParseResult.Failure(
                error = SettingsBackupError.MALFORMED_JSON,
                detail = "Backup file is empty",
            )
        }
        val rootElement = try {
            backupJson.parseToJsonElement(rawJson)
        } catch (e: SerializationException) {
            return SettingsBackupParseResult.Failure(
                error = SettingsBackupError.MALFORMED_JSON,
                detail = e.message ?: "Invalid JSON syntax",
            )
        } catch (e: IllegalArgumentException) {
            return SettingsBackupParseResult.Failure(
                error = SettingsBackupError.MALFORMED_JSON,
                detail = e.message ?: "Invalid JSON syntax",
            )
        }
        val root = rootElement as? JsonObject
            ?: return SettingsBackupParseResult.Failure(
                error = SettingsBackupError.MALFORMED_JSON,
                detail = "Backup JSON root must be a JSON object",
            )

        val rawSchema = root[FIELD_SCHEMA_VERSION]
        val schemaVersion = parseStrictInt(rawSchema)
            ?: return SettingsBackupParseResult.Failure(
                error = SettingsBackupError.UNSUPPORTED_SCHEMA_VERSION,
                detail = "Missing or non-integer schemaVersion",
            )
        if (schemaVersion < 1 || schemaVersion > CURRENT_SCHEMA_VERSION) {
            return SettingsBackupParseResult.Failure(
                error = SettingsBackupError.UNSUPPORTED_SCHEMA_VERSION,
                detail = "Unsupported schemaVersion $schemaVersion (supported: 1..$CURRENT_SCHEMA_VERSION)",
            )
        }

        val exportedAtUtc = (root[FIELD_EXPORTED_AT_UTC] as? JsonPrimitive)
            ?.takeIf { it !is JsonNull }
            ?.content
            ?.trim()
            ?: ""
        val appVersion = (root[FIELD_APP_VERSION] as? JsonPrimitive)
            ?.takeIf { it !is JsonNull }
            ?.content
            ?.trim()
            ?: ""

        val categoriesObj = root[FIELD_CATEGORIES] as? JsonObject
            ?: return SettingsBackupParseResult.Failure(
                error = SettingsBackupError.MISSING_CATEGORIES,
                detail = "Backup JSON is missing the 'categories' object",
            )

        val parsedCategories = LinkedHashMap<SettingsCategory, Map<String, TypedPrefValue>>()
        for ((catKey, catElem) in categoriesObj) {
            val category = SettingsCategory.fromWireKey(catKey)
                ?: return SettingsBackupParseResult.Failure(
                    error = SettingsBackupError.UNKNOWN_CATEGORY,
                    detail = "Unknown settings category '$catKey'",
                )
            val catObj = catElem as? JsonObject
                ?: return SettingsBackupParseResult.Failure(
                    error = SettingsBackupError.MALFORMED_JSON,
                    detail = "Category '$catKey' must be a JSON object",
                )

            val entries = LinkedHashMap<String, TypedPrefValue>()
            for ((prefKey, entryElem) in catObj) {
                val resolved = PrefsKeyRegistry.resolve(prefKey)
                    ?: return SettingsBackupParseResult.Failure(
                        error = SettingsBackupError.UNKNOWN_OR_FORBIDDEN_KEY,
                        detail = "Key '$prefKey' is unknown or forbidden from settings backup",
                    )
                if (resolved.category != category) {
                    return SettingsBackupParseResult.Failure(
                        error = SettingsBackupError.UNKNOWN_OR_FORBIDDEN_KEY,
                        detail = "Key '$prefKey' is not allowed in category '${category.wireKey}'",
                    )
                }
                val entryObj = entryElem as? JsonObject
                    ?: return SettingsBackupParseResult.Failure(
                        error = SettingsBackupError.TYPE_MISMATCH,
                        detail = "Entry '$prefKey' must be a typed {type, value} object",
                    )
                val declaredTypeRaw = (entryObj[FIELD_TYPE] as? JsonPrimitive)
                    ?.takeIf { it !is JsonNull }
                    ?.content
                    ?: ""
                val declaredType = PrefValueType.fromWireName(declaredTypeRaw)
                if (declaredType != resolved.valueType) {
                    return SettingsBackupParseResult.Failure(
                        error = SettingsBackupError.TYPE_MISMATCH,
                        detail = "Key '$prefKey' expects type '${resolved.valueType.wireName}'",
                    )
                }
                val valueElem = entryObj[FIELD_VALUE]
                if (valueElem == null || valueElem is JsonNull) {
                    return SettingsBackupParseResult.Failure(
                        error = SettingsBackupError.TYPE_MISMATCH,
                        detail = "Key '$prefKey' is missing a non-null value",
                    )
                }
                val typedValue = decodeTypedValue(valueElem, resolved.valueType)
                    ?: return SettingsBackupParseResult.Failure(
                        error = SettingsBackupError.TYPE_MISMATCH,
                        detail = "Key '$prefKey' has an invalid ${resolved.valueType.wireName} value",
                    )
                if (prefKey == Prefs.KEY_BUG_UPLOAD_ENDPOINT) {
                    val rawEndpoint = (typedValue as TypedPrefValue.StringVal).value.trim()
                    if (rawEndpoint.isNotEmpty() &&
                        !AutoBugReporter.isValidEndpoint(rawEndpoint, EndpointPolicy.PUBLIC_ONLY)
                    ) {
                        return SettingsBackupParseResult.Failure(
                            error = SettingsBackupError.TYPE_MISMATCH,
                            detail = "Key '$prefKey' must be empty or a valid public HTTPS endpoint URL",
                        )
                    }
                }
                entries[prefKey] = typedValue
            }
            parsedCategories[category] = entries
        }

        return SettingsBackupParseResult.Success(
            SettingsBackupDocument(
                schemaVersion = schemaVersion,
                exportedAtUtc = exportedAtUtc,
                appVersion = appVersion,
                categories = parsedCategories,
            ),
        )
    }

    private fun decodeTypedValue(raw: JsonElement, expectedType: PrefValueType): TypedPrefValue? = when (expectedType) {
        PrefValueType.STRING -> (raw as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.let { TypedPrefValue.StringVal(it.content) }

        PrefValueType.BOOLEAN -> parseStrictBoolean(raw)?.let { TypedPrefValue.BooleanVal(it) }

        PrefValueType.INT -> parseStrictInt(raw)?.let { TypedPrefValue.IntVal(it) }

        PrefValueType.LONG -> parseStrictLong(raw)?.let { TypedPrefValue.LongVal(it) }

        PrefValueType.FLOAT -> parseFiniteFloat(raw)?.let { TypedPrefValue.FloatVal(it) }
    }

    private fun parseStrictBoolean(raw: JsonElement?): Boolean? {
        val primitive = raw as? JsonPrimitive ?: return null
        if (primitive.isString || primitive is JsonNull) return null
        return when (primitive.content) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }

    private fun parseStrictInt(raw: JsonElement?): Int? {
        val primitive = raw as? JsonPrimitive ?: return null
        if (primitive.isString || primitive is JsonNull) return null
        val longVal = primitive.content.toLongOrNull() ?: return null
        return if (longVal in Int.MIN_VALUE..Int.MAX_VALUE) longVal.toInt() else null
    }

    private fun parseStrictLong(raw: JsonElement?): Long? {
        val primitive = raw as? JsonPrimitive ?: return null
        if (primitive.isString || primitive is JsonNull) return null
        return primitive.content.toLongOrNull()
    }

    private fun parseFiniteFloat(raw: JsonElement?): Float? {
        val primitive = raw as? JsonPrimitive ?: return null
        if (primitive.isString || primitive is JsonNull) return null
        if (primitive.content == "true" || primitive.content == "false") return null
        val number = primitive.doubleOrNull ?: return null
        val f = number.toFloat()
        return if (f.isFinite()) f else null
    }
}
