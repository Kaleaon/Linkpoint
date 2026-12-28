package app.linkpoint.core.model

import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.scene.Vec3
import java.util.UUID

/**
 * Outcome wrapper for optional simulator capability resource requests (`GetObjectCost`,
 * `AttachmentResources`, `LandResources`) so UI surfaces can distinguish loaded data,
 * missing/unsupported simulator capabilities, and transient request errors.
 */
sealed class CapabilityResourceResult<out T> {
    data class Available<T>(val data: T) : CapabilityResourceResult<T>()

    data object CapabilityUnavailable : CapabilityResourceResult<Nothing>()

    data class Error(val message: String) : CapabilityResourceResult<Nothing>()
}

/**
 * Aggregated script memory (bytes/KB) and HTTP-in URL usage summary returned by
 * `AttachmentResources` and `LandResources` (`ScriptResourceSummary`).
 */
data class ScriptResourceSummary(
    val usedMemoryBytes: Long = 0L,
    val availableMemoryBytes: Long? = null,
    val usedUrls: Int = 0,
    val availableUrls: Int? = null,
) {
    val usedMemoryKb: Long get() = bytesToKb(usedMemoryBytes)
    val availableMemoryKb: Long? get() = availableMemoryBytes?.let(::bytesToKb)

    companion object {
        internal fun bytesToKb(bytes: Long): Long {
            if (bytes <= 0L) return 0L
            return if (bytes < 1024L) 1L else bytes / 1024L
        }

        fun parseFromSummaryList(summaryList: List<Any?>?): ScriptResourceSummary? {
            if (summaryList.isNullOrEmpty()) return null
            var usedMem: Long? = null
            var availMem: Long? = null
            var usedUrls: Int? = null
            var availUrls: Int? = null
            for (item in summaryList) {
                val m = item.asLlsdMap() ?: continue
                val type = (m["type"] as? String)?.trim()?.lowercase() ?: continue
                val amount = readLong(m, "amount", "used")
                val available = readLong(m, "available")
                when (type) {
                    "memory" -> {
                        if (amount != null) usedMem = amount.coerceAtLeast(0L)
                        if (available != null) availMem = available.coerceAtLeast(0L)
                    }

                    "urls" -> {
                        if (amount != null) usedUrls = amount.coerceAtLeast(0L).toInt()
                        if (available != null) availUrls = available.coerceAtLeast(0L).toInt()
                    }
                }
            }
            if (usedMem == null && availMem == null && usedUrls == null && availUrls == null) return null
            return ScriptResourceSummary(
                usedMemoryBytes = usedMem ?: 0L,
                availableMemoryBytes = availMem,
                usedUrls = usedUrls ?: 0,
                availableUrls = availUrls,
            )
        }
    }
}

/** Per-attachment script memory and URL usage returned by `AttachmentResources`. */
data class AttachmentScriptEntry(
    val objectId: UUID,
    val name: String,
    val attachmentPoint: String,
    val memoryBytes: Long,
    val urls: Int,
) {
    val memoryKb: Long get() = ScriptResourceSummary.bytesToKb(memoryBytes)
}

/** Parsed response from the `AttachmentResources` capability. */
data class AttachmentResourcesReport(
    val summary: ScriptResourceSummary,
    val attachments: List<AttachmentScriptEntry>,
) {
    companion object {
        fun parseFromLlsdResponse(root: Any?): AttachmentResourcesReport? {
            val map = root.asLlsdMap() ?: return null
            val hasAttachmentsKey = map.containsKey("attachments") || map.containsKey("objects")
            val hasSummaryKey = map.containsKey("summary")
            if (!hasAttachmentsKey && !hasSummaryKey) return null

            val parsedEntries = mutableListOf<AttachmentScriptEntry>()
            val attachmentsList = map["attachments"].asLlsdList()
            if (attachmentsList != null) {
                for (bucketRaw in attachmentsList) {
                    val bucket = bucketRaw.asLlsdMap() ?: continue
                    val location = (bucket["location"] as? String)?.trim().orEmpty()
                    val objects = bucket["objects"].asLlsdList().orEmpty()
                    for (objRaw in objects) {
                        parseAttachmentObject(objRaw.asLlsdMap(), location)?.let(parsedEntries::add)
                    }
                }
            }
            // Fallback for flat top-level "objects" arrays if a grid returns them directly.
            if (parsedEntries.isEmpty()) {
                val flatObjects = map["objects"].asLlsdList().orEmpty()
                for (objRaw in flatObjects) {
                    val objMap = objRaw.asLlsdMap() ?: continue
                    val location = (objMap["location"] as? String)?.trim().orEmpty()
                    parseAttachmentObject(objMap, location)?.let(parsedEntries::add)
                }
            }

            val sorted = parsedEntries.sortedWith(
                compareByDescending<AttachmentScriptEntry> { it.memoryBytes }
                    .thenByDescending { it.urls }
                    .thenBy { it.name.lowercase() },
            )

            val parsedSummary = ScriptResourceSummary.parseFromSummaryList(map["summary"].asLlsdList())
            val summary = parsedSummary ?: ScriptResourceSummary(
                usedMemoryBytes = sorted.sumOf { it.memoryBytes },
                availableMemoryBytes = null,
                usedUrls = sorted.sumOf { it.urls },
                availableUrls = null,
            )

            return AttachmentResourcesReport(
                summary = summary,
                attachments = sorted,
            )
        }

        private fun parseAttachmentObject(obj: Map<String, Any?>?, location: String): AttachmentScriptEntry? {
            if (obj == null) return null
            val id = readUuid(obj["id"]) ?: UUID(0L, 0L)
            val name = (obj["name"] as? String)?.trim().orEmpty().ifBlank { "Unnamed Attachment" }
            val resources = obj["resources"].asLlsdMap()
            val memoryBytes = (readLong(resources, "memory") ?: readLong(obj, "memory") ?: 0L).coerceAtLeast(0L)
            val urls = (readLong(resources, "urls") ?: readLong(obj, "urls") ?: 0L).coerceAtLeast(0L).toInt()
            return AttachmentScriptEntry(
                objectId = id,
                name = name,
                attachmentPoint = location,
                memoryBytes = memoryBytes,
                urls = urls,
            )
        }
    }
}

/** Step-1 response from POSTing `parcel_id` to the `LandResources` capability. */
data class LandResourcesEndpoints(
    val summaryUrl: String?,
    val detailsUrl: String?,
) {
    companion object {
        fun parseFromLlsdResponse(root: Any?): LandResourcesEndpoints? {
            val map = root.asLlsdMap() ?: return null
            val summaryUrl = (map["ScriptResourceSummary"] as? String)?.trim()?.takeIf { it.isNotBlank() }
            val detailsUrl = (map["ScriptResourceDetails"] as? String)?.trim()?.takeIf { it.isNotBlank() }
            if (summaryUrl == null && detailsUrl == null) return null
            return LandResourcesEndpoints(
                summaryUrl = summaryUrl,
                detailsUrl = detailsUrl,
            )
        }
    }
}

/** Per-object script memory and URL usage returned by `LandResources` (`ScriptResourceDetails`). */
data class LandScriptObjectEntry(
    val objectId: UUID,
    val name: String,
    val ownerId: UUID? = null,
    val parcelId: UUID? = null,
    val parcelName: String = "",
    val location: Vec3? = null,
    val memoryBytes: Long = 0L,
    val urls: Int = 0,
) {
    val memoryKb: Long get() = ScriptResourceSummary.bytesToKb(memoryBytes)
}

/** Merged result from `ScriptResourceSummary` and `ScriptResourceDetails` in the `LandResources` flow. */
data class LandResourcesReport(
    val summary: ScriptResourceSummary,
    val objects: List<LandScriptObjectEntry>,
) {
    companion object {
        fun parseSummaryAndDetails(
            summaryRoot: Any?,
            detailsRoot: Any?,
        ): LandResourcesReport {
            val summaryMap = summaryRoot.asLlsdMap()
            val detailsMap = detailsRoot.asLlsdMap()

            val parsedObjects = mutableListOf<LandScriptObjectEntry>()
            val parcelsList = detailsMap?.get("parcels").asLlsdList()
            if (parcelsList != null) {
                for (parcelRaw in parcelsList) {
                    val parcelMap = parcelRaw.asLlsdMap() ?: continue
                    val parcelId = readUuid(parcelMap["id"])
                    val parcelName = (parcelMap["name"] as? String)?.trim().orEmpty()
                    val objects = parcelMap["objects"].asLlsdList().orEmpty()
                    for (objRaw in objects) {
                        parseLandObject(objRaw.asLlsdMap(), parcelId, parcelName)?.let(parsedObjects::add)
                    }
                }
            }
            if (parsedObjects.isEmpty()) {
                val flatObjects = detailsMap?.get("objects").asLlsdList().orEmpty()
                for (objRaw in flatObjects) {
                    parseLandObject(objRaw.asLlsdMap(), null, "")?.let(parsedObjects::add)
                }
            }

            val sortedObjects = parsedObjects.sortedWith(
                compareByDescending<LandScriptObjectEntry> { it.memoryBytes }
                    .thenByDescending { it.urls }
                    .thenBy { it.name.lowercase() },
            )

            val parsedSummary = ScriptResourceSummary.parseFromSummaryList(
                summaryMap?.get("summary").asLlsdList() ?: detailsMap?.get("summary").asLlsdList(),
            )
            val summary = parsedSummary ?: ScriptResourceSummary(
                usedMemoryBytes = sortedObjects.sumOf { it.memoryBytes },
                availableMemoryBytes = null,
                usedUrls = sortedObjects.sumOf { it.urls },
                availableUrls = null,
            )

            return LandResourcesReport(
                summary = summary,
                objects = sortedObjects,
            )
        }

        private fun parseLandObject(
            obj: Map<String, Any?>?,
            parcelId: UUID?,
            parcelName: String,
        ): LandScriptObjectEntry? {
            if (obj == null) return null
            val id = readUuid(obj["id"]) ?: UUID(0L, 0L)
            val name = (obj["name"] as? String)?.trim().orEmpty().ifBlank { "Unnamed Object" }
            val ownerId = readUuid(obj["owner"])?.takeIf { it.mostSignificantBits != 0L || it.leastSignificantBits != 0L }
            val location = parseVec3(obj["location"])
            val resources = obj["resources"].asLlsdMap()
            val memoryBytes = (readLong(resources, "memory") ?: readLong(obj, "memory") ?: 0L).coerceAtLeast(0L)
            val urls = (readLong(resources, "urls") ?: readLong(obj, "urls") ?: 0L).coerceAtLeast(0L).toInt()
            return LandScriptObjectEntry(
                objectId = id,
                name = name,
                ownerId = ownerId,
                parcelId = parcelId,
                parcelName = parcelName,
                location = location,
                memoryBytes = memoryBytes,
                urls = urls,
            )
        }
    }
}

private fun readLong(map: Map<String, Any?>?, vararg keys: String): Long? {
    if (map == null) return null
    for (k in keys) {
        when (val v = map[k]) {
            is Number -> return v.toLong()
            is String -> v.toLongOrNull()?.let { return it }
        }
    }
    return null
}

private fun readUuid(raw: Any?): UUID? = when (raw) {
    is UUID -> raw
    is String -> runCatching { UUID.fromString(raw.trim()) }.getOrNull()
    else -> null
}

private fun parseVec3(raw: Any?): Vec3? {
    val list = raw.asLlsdList() ?: return null
    if (list.size < 3) return null
    val x = (list[0] as? Number)?.toFloat() ?: return null
    val y = (list[1] as? Number)?.toFloat() ?: return null
    val z = (list[2] as? Number)?.toFloat() ?: return null
    if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return null
    return Vec3(x, y, z)
}
