package app.linkpoint.viewer.appfunctions

import android.app.appfunctions.ExecuteAppFunctionResponse
import android.app.appsearch.GenericDocument
import android.os.Build
import androidx.annotation.RequiresApi
import app.linkpoint.core.mcp.McpExecutionResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Pure-Kotlin request/response parameter marshaler for Android 17 platform AppFunctions.
 *
 * Keeps all `JsonObject` coercion logic API-agnostic so it can run and be unit-tested safely
 * on `minSdk = 29` devices without loading `android.app.appfunctions.*` classes.
 */
internal object AppFunctionsMarshaler {

    /**
     * Converts a flat or nested parameter map (extracted from `GenericDocument` or tests)
     * into a typed [JsonObject] aligned with an MCP tool's JSON Schema.
     */
    fun mapToJsonObject(
        rawParams: Map<String, Any?>,
        inputSchema: JsonObject? = null,
    ): JsonObject {
        val schemaProps = (inputSchema?.get("properties") as? JsonObject).orEmpty()
        return buildJsonObject {
            for ((key, rawValue) in rawParams) {
                if (rawValue == null) continue
                val expectedType = runCatching {
                    schemaProps[key]?.jsonObject?.get("type")?.jsonPrimitive?.contentOrNull
                }.getOrNull()
                val element = coerceValue(rawValue, expectedType) ?: continue
                put(key, element)
            }
        }
    }

    private fun coerceValue(raw: Any, expectedType: String?): JsonElement? {
        val unwrapped = unwrapSingleElementArray(raw, expectedType) ?: return null
        return when (expectedType?.lowercase()) {
            "boolean" -> coerceBoolean(unwrapped)
            "integer" -> coerceInteger(unwrapped)
            "number" -> coerceNumber(unwrapped)
            "string" -> JsonPrimitive(unwrapped.toString())
            else -> coerceUntyped(unwrapped)
        }
    }

    private fun unwrapSingleElementArray(raw: Any, expectedType: String?): Any? {
        if (expectedType?.lowercase() == "array") return raw
        return when (raw) {
            is Array<*> -> when (raw.size) {
                0 -> null
                1 -> raw[0]
                else -> raw
            }

            is LongArray -> when (raw.size) {
                0 -> null
                1 -> raw[0]
                else -> raw
            }

            is IntArray -> when (raw.size) {
                0 -> null
                1 -> raw[0]
                else -> raw
            }

            is DoubleArray -> when (raw.size) {
                0 -> null
                1 -> raw[0]
                else -> raw
            }

            is FloatArray -> when (raw.size) {
                0 -> null
                1 -> raw[0]
                else -> raw
            }

            is BooleanArray -> when (raw.size) {
                0 -> null
                1 -> raw[0]
                else -> raw
            }

            is List<*> -> when (raw.size) {
                0 -> null
                1 -> raw[0]
                else -> raw
            }

            else -> raw
        }
    }

    private fun coerceBoolean(value: Any): JsonElement? = when (value) {
        is Boolean -> JsonPrimitive(value)

        is String -> value.trim().lowercase().let { lower ->
            when (lower) {
                "true", "1", "yes" -> JsonPrimitive(true)
                "false", "0", "no" -> JsonPrimitive(false)
                else -> JsonPrimitive(value)
            }
        }

        is Number -> JsonPrimitive(value.toInt() != 0)

        else -> null
    }

    private fun coerceInteger(value: Any): JsonElement? = when (value) {
        is Int -> JsonPrimitive(value)
        is Long -> JsonPrimitive(value)
        is Short -> JsonPrimitive(value.toInt())
        is Number -> JsonPrimitive(value.toLong())
        is String -> value.trim().toLongOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(value)
        else -> null
    }

    private fun coerceNumber(value: Any): JsonElement? = when (value) {
        is Double -> JsonPrimitive(value)
        is Float -> JsonPrimitive(value.toDouble())
        is Number -> JsonPrimitive(value.toDouble())
        is String -> value.trim().toDoubleOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(value)
        else -> null
    }

    private fun coerceUntyped(value: Any): JsonElement = when (value) {
        is Boolean -> JsonPrimitive(value)

        is Int -> JsonPrimitive(value)

        is Long -> JsonPrimitive(value)

        is Double -> JsonPrimitive(value)

        is Float -> JsonPrimitive(value.toDouble())

        is Number -> JsonPrimitive(value.toDouble())

        is String -> JsonPrimitive(value)

        is Map<*, *> -> buildJsonObject {
            for ((k, v) in value) {
                if (k != null && v != null) {
                    put(k.toString(), coerceUntyped(v))
                }
            }
        }

        is Array<*> -> JsonArray(value.map { item -> if (item == null) JsonNull else coerceUntyped(item) })

        is LongArray -> JsonArray(value.map { JsonPrimitive(it) })

        is IntArray -> JsonArray(value.map { JsonPrimitive(it) })

        is DoubleArray -> JsonArray(value.map { JsonPrimitive(it) })

        is FloatArray -> JsonArray(value.map { JsonPrimitive(it.toDouble()) })

        is BooleanArray -> JsonArray(value.map { JsonPrimitive(it) })

        is Iterable<*> -> JsonArray(value.map { item -> if (item == null) JsonNull else coerceUntyped(item) })

        else -> JsonPrimitive(value.toString())
    }
}

/**
 * API 36+ (Android 16/17) `GenericDocument` and `ExecuteAppFunctionResponse` marshaling bridge.
 * Isolated in a `@RequiresApi(Build.VERSION_CODES.BAKLAVA)` object so devices running
 * `minSdk = 29` never load `android.app.appfunctions.*` or `android.app.appsearch.*` classes.
 */
@RequiresApi(Build.VERSION_CODES.BAKLAVA)
internal object Api36AppFunctionsMarshaler {

    fun genericDocumentToJsonObject(
        document: GenericDocument,
        inputSchema: JsonObject? = null,
    ): JsonObject {
        val rawMap = LinkedHashMap<String, Any?>()
        for (name in document.propertyNames) {
            val rawProp = document.getProperty(name) ?: continue
            rawMap[name] = convertDocumentProperty(rawProp)
        }
        return AppFunctionsMarshaler.mapToJsonObject(rawMap, inputSchema)
    }

    private fun convertDocumentProperty(prop: Any): Any = when (prop) {
        is GenericDocument -> documentToMap(prop)

        is Array<*> -> prop.map { item ->
            when (item) {
                is GenericDocument -> documentToMap(item)
                else -> item
            }
        }

        else -> prop
    }

    private fun documentToMap(doc: GenericDocument): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        for (name in doc.propertyNames) {
            val prop = doc.getProperty(name) ?: continue
            map[name] = convertDocumentProperty(prop)
        }
        return map
    }

    fun encodeResponse(result: McpExecutionResult): ExecuteAppFunctionResponse {
        val builder = GenericDocument.Builder<GenericDocument.Builder<*>>("", "", "")
            .setPropertyString(ExecuteAppFunctionResponse.PROPERTY_RETURN_VALUE, result.text)
            .setPropertyBoolean("isError", result.isError)
        result.imageMimeType?.let { mime ->
            val _ = builder.setPropertyString("imageMimeType", mime)
        }
        return ExecuteAppFunctionResponse(builder.build())
    }
}
