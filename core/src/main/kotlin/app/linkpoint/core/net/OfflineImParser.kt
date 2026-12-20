package app.linkpoint.core.net

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.LlsdDate
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.util.UUID

/**
 * Decodes `ReadOfflineMsgs` capability LLSD XML responses into [Incoming.InstantMessage] entries.
 *
 * Supports both the standard Second Life map wrapper (`{"msgs": [...]}`) and a root LLSD array (`[...]`).
 */
object OfflineImParser {
    fun parseXml(bytes: ByteArray): List<Incoming.InstantMessage> {
        if (bytes.isEmpty()) return emptyList()
        return parseLlsd(Llsd.parseXml(bytes))
    }

    fun parseLlsd(root: Any?): List<Incoming.InstantMessage> {
        val entries: List<Any?> = when (root) {
            is List<*> -> root
            is Map<*, *> -> root["msgs"].asLlsdList() ?: return emptyList()
            else -> return emptyList()
        }
        return entries.mapNotNull { entry ->
            val map = entry.asLlsdMap() ?: return@mapNotNull null
            parseEntry(map)
        }
    }

    private fun parseEntry(map: Map<String, Any?>): Incoming.InstantMessage {
        val fromAgentId = parseUuid(map["from_agent_id"])
        val toAgentId = parseUuid(map["to_agent_id"])
        val regionId = parseUuid(map["region_id"])
        val sessionId = parseUuid(map["id"])
        val fromGroup = parseBool(map["from_group"])
        val dialog = parseInt(map["dialog"], default = 0)
        // Messages returned by ReadOfflineMsgs are offline by definition; default to 1 if omitted.
        val offline = if (map.containsKey("offline")) parseOffline(map["offline"]) else 1
        val timestamp = parseTimestamp(map["timestamp"])
        val fromName = map["from_agent_name"]?.toString().orEmpty()
        val message = map["message"]?.toString().orEmpty()
        val position = parsePosition(map["position"])
        val binaryBucket = parseBinaryBucket(map["binary_bucket"])
        return Incoming.InstantMessage(
            fromGroup = fromGroup,
            fromAgentId = fromAgentId,
            toAgentId = toAgentId,
            regionId = regionId,
            position = position,
            offline = offline,
            dialog = dialog,
            sessionId = sessionId,
            timestamp = timestamp,
            fromName = fromName,
            message = message,
            binaryBucket = binaryBucket,
        )
    }

    private fun parseUuid(v: Any?): UUID = when (v) {
        is UUID -> v
        is String -> v.trim().takeIf { it.isNotEmpty() }?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: Messages.NULL_UUID
        else -> Messages.NULL_UUID
    }

    private fun parseBool(v: Any?): Boolean = when (v) {
        is Boolean -> v
        is Number -> v.toInt() != 0
        is String -> v.trim().let { it.equals("true", ignoreCase = true) || it == "1" }
        else -> false
    }

    private fun parseInt(v: Any?, default: Int): Int = when (v) {
        is Number -> v.toInt()
        is Boolean -> if (v) 1 else 0
        is String -> v.trim().toIntOrNull() ?: default
        else -> default
    }

    private fun parseOffline(v: Any?): Int = when (v) {
        is Boolean -> if (v) 1 else 0

        is Number -> v.toInt()

        is String -> v.trim().let {
            it.toIntOrNull() ?: if (it.equals("true", ignoreCase = true)) 1 else 0
        }

        else -> 1
    }

    private fun parseTimestamp(v: Any?): Long = when (v) {
        is Int -> v.toLong() and 0xFFFFFFFFL

        is Long -> v

        is Number -> v.toLong()

        is LlsdDate -> runCatching { Instant.parse(v.iso).epochSecond }.getOrDefault(0L)

        is String -> v.trim().let { s ->
            s.toLongOrNull() ?: runCatching { Instant.parse(s).epochSecond }.getOrDefault(0L)
        }

        else -> 0L
    }

    private fun parsePosition(v: Any?): FloatArray {
        when (v) {
            is List<*> -> if (v.size >= 3) {
                val x = (v[0] as? Number)?.toFloat() ?: 0f
                val y = (v[1] as? Number)?.toFloat() ?: 0f
                val z = (v[2] as? Number)?.toFloat() ?: 0f
                return floatArrayOf(x, y, z)
            }

            is Map<*, *> -> {
                val x = ((v["x"] ?: v["X"]) as? Number)?.toFloat() ?: 0f
                val y = ((v["y"] ?: v["Y"]) as? Number)?.toFloat() ?: 0f
                val z = ((v["z"] ?: v["Z"]) as? Number)?.toFloat() ?: 0f
                return floatArrayOf(x, y, z)
            }

            is ByteArray -> if (v.size >= 12) {
                val bb = ByteBuffer.wrap(v, 0, 12).order(ByteOrder.LITTLE_ENDIAN)
                return floatArrayOf(bb.float, bb.float, bb.float)
            }

            is String -> {
                val parts = v.trim().trim('(', ')', '<', '>', '[', ']').split(',')
                if (parts.size >= 3) {
                    val x = parts[0].trim().toFloatOrNull()
                    val y = parts[1].trim().toFloatOrNull()
                    val z = parts[2].trim().toFloatOrNull()
                    if (x != null && y != null && z != null) return floatArrayOf(x, y, z)
                }
            }
        }
        return floatArrayOf(0f, 0f, 0f)
    }

    private fun parseBinaryBucket(v: Any?): ByteArray = when (v) {
        is ByteArray -> v
        is String -> if (v.isEmpty()) ByteArray(0) else v.toByteArray(Charsets.UTF_8)
        else -> ByteArray(0)
    }
}
