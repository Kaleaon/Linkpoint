package app.linkpoint.viewer.data

import org.json.JSONException
import org.json.JSONObject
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
 * Clean-room JSON codec for Linkpoint settings backup files using `org.json`.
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

    private val FILE_NAME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").withZone(ZoneOffset.UTC)

    /** Builds the default SAF export filename (`linkpoint-settings-YYYYMMDD-HHMM.json`, UTC). */
    fun defaultBackupFileName(now: Instant = Instant.now()): String = "linkpoint-settings-${FILE_NAME_FORMATTER.format(now)}.json"

    /**
     * Encodes [document] into pretty-printed JSON. Any key failing [PrefsKeyRegistry.resolve]
     * or mismatched with its category/type is rejected before serialization so secrets can never leak.
     */
    fun encode(document: SettingsBackupDocument): String {
        val root = JSONObject()
        val _ = root.put(FIELD_SCHEMA_VERSION, document.schemaVersion)
        val _ = root.put(FIELD_EXPORTED_AT_UTC, document.exportedAtUtc)
        val _ = root.put(FIELD_APP_VERSION, document.appVersion)

        val categoriesObj = JSONObject()
        for (category in SettingsCategory.entries) {
            val entries = document.categories[category] ?: continue
            val catObj = JSONObject()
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
                val valueObj = JSONObject()
                val _ = valueObj.put(FIELD_TYPE, typed.type.wireName)
                when (typed) {
                    is TypedPrefValue.StringVal -> {
                        val _ = valueObj.put(FIELD_VALUE, typed.value)
                    }

                    is TypedPrefValue.BooleanVal -> {
                        val _ = valueObj.put(FIELD_VALUE, typed.value)
                    }

                    is TypedPrefValue.IntVal -> {
                        val _ = valueObj.put(FIELD_VALUE, typed.value)
                    }

                    is TypedPrefValue.LongVal -> {
                        val _ = valueObj.put(FIELD_VALUE, typed.value)
                    }

                    is TypedPrefValue.FloatVal -> {
                        require(typed.value.isFinite()) { "Key '$key' has non-finite float value" }
                        val _ = valueObj.put(FIELD_VALUE, typed.value.toDouble())
                    }
                }
                val _ = catObj.put(key, valueObj)
            }
            val _ = categoriesObj.put(category.wireKey, catObj)
        }
        val _ = root.put(FIELD_CATEGORIES, categoriesObj)
        return root.toString(2)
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
        val root = try {
            JSONObject(rawJson)
        } catch (e: JSONException) {
            return SettingsBackupParseResult.Failure(
                error = SettingsBackupError.MALFORMED_JSON,
                detail = e.message ?: "Invalid JSON syntax",
            )
        }

        val rawSchema = root.opt(FIELD_SCHEMA_VERSION)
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

        val exportedAtUtc = root.optString(FIELD_EXPORTED_AT_UTC, "").trim()
        val appVersion = root.optString(FIELD_APP_VERSION, "").trim()

        val categoriesObj = root.optJSONObject(FIELD_CATEGORIES)
            ?: return SettingsBackupParseResult.Failure(
                error = SettingsBackupError.MISSING_CATEGORIES,
                detail = "Backup JSON is missing the 'categories' object",
            )

        val parsedCategories = LinkedHashMap<SettingsCategory, Map<String, TypedPrefValue>>()
        val catNames = categoriesObj.keys()
        while (catNames.hasNext()) {
            val catKey = catNames.next()
            val category = SettingsCategory.fromWireKey(catKey)
                ?: return SettingsBackupParseResult.Failure(
                    error = SettingsBackupError.UNKNOWN_CATEGORY,
                    detail = "Unknown settings category '$catKey'",
                )
            val catObj = categoriesObj.optJSONObject(catKey)
                ?: return SettingsBackupParseResult.Failure(
                    error = SettingsBackupError.MALFORMED_JSON,
                    detail = "Category '$catKey' must be a JSON object",
                )

            val entries = LinkedHashMap<String, TypedPrefValue>()
            val prefKeys = catObj.keys()
            while (prefKeys.hasNext()) {
                val prefKey = prefKeys.next()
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
                val entryObj = catObj.optJSONObject(prefKey)
                    ?: return SettingsBackupParseResult.Failure(
                        error = SettingsBackupError.TYPE_MISMATCH,
                        detail = "Entry '$prefKey' must be a typed {type, value} object",
                    )
                val declaredType = PrefValueType.fromWireName(entryObj.optString(FIELD_TYPE, ""))
                if (declaredType != resolved.valueType) {
                    return SettingsBackupParseResult.Failure(
                        error = SettingsBackupError.TYPE_MISMATCH,
                        detail = "Key '$prefKey' expects type '${resolved.valueType.wireName}'",
                    )
                }
                if (!entryObj.has(FIELD_VALUE) || entryObj.isNull(FIELD_VALUE)) {
                    return SettingsBackupParseResult.Failure(
                        error = SettingsBackupError.TYPE_MISMATCH,
                        detail = "Key '$prefKey' is missing a non-null value",
                    )
                }
                val typedValue = decodeTypedValue(entryObj.get(FIELD_VALUE), resolved.valueType)
                    ?: return SettingsBackupParseResult.Failure(
                        error = SettingsBackupError.TYPE_MISMATCH,
                        detail = "Key '$prefKey' has an invalid ${resolved.valueType.wireName} value",
                    )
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

    private fun decodeTypedValue(raw: Any, expectedType: PrefValueType): TypedPrefValue? = when (expectedType) {
        PrefValueType.STRING -> (raw as? String)?.let { TypedPrefValue.StringVal(it) }
        PrefValueType.BOOLEAN -> (raw as? Boolean)?.let { TypedPrefValue.BooleanVal(it) }
        PrefValueType.INT -> parseStrictInt(raw)?.let { TypedPrefValue.IntVal(it) }
        PrefValueType.LONG -> parseStrictLong(raw)?.let { TypedPrefValue.LongVal(it) }
        PrefValueType.FLOAT -> parseFiniteFloat(raw)?.let { TypedPrefValue.FloatVal(it) }
    }

    private fun parseStrictInt(raw: Any?): Int? = when (raw) {
        is Int -> raw
        is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) raw.toInt() else null
        else -> null
    }

    private fun parseStrictLong(raw: Any?): Long? = when (raw) {
        is Int -> raw.toLong()
        is Long -> raw
        else -> null
    }

    private fun parseFiniteFloat(raw: Any?): Float? {
        if (raw is Boolean) return null
        val number = raw as? Number ?: return null
        val f = number.toFloat()
        return if (f.isFinite()) f else null
    }
}
