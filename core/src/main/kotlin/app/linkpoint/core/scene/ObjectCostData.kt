package app.linkpoint.core.scene

import app.linkpoint.core.llsd.asLlsdMap
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * In-world object Land Impact and component weights returned by the Second Life
 * `GetObjectCost` simulator capability.
 *
 * Kept intentionally decoupled from pre-upload mesh fee quotes in `AssetUploadModels.kt`.
 */
data class ObjectCostData(
    /** Download / streaming weight (`streaming` / `streaming_cost` / `download_cost`). */
    val downloadWeight: Double = 0.0,
    /** Physics weight (`physics` / `physics_cost`). */
    val physicsWeight: Double = 0.0,
    /** Server / simulation weight (`simulation` / `simulation_cost` / `server_cost`). */
    val serverWeight: Double = 0.0,
    /** Overall resource cost reported for this object, if explicitly provided. */
    val resourceCost: Double? = null,
    /** Overall resource cost reported for the object's linkset, if explicitly provided. */
    val linkedSetResourceCost: Double? = null,
    /** Physics cost reported for the object's linkset, if explicitly provided. */
    val linkedSetPhysicsCost: Double? = null,
) {
    /** Effective floating-point weight used to derive Land Impact. */
    val effectiveWeight: Double
        get() {
            val linkset = linkedSetResourceCost?.takeIf { it.isFinite() && it > 0.0 }
            if (linkset != null) return linkset
            val explicit = resourceCost?.takeIf { it.isFinite() && it > 0.0 }
            if (explicit != null) return explicit
            return maxOf(
                downloadWeight.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                physicsWeight.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                serverWeight.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
            )
        }

    /** Integer Land Impact rounded to nearest whole prim (minimum 1 when any positive weight is present). */
    val landImpact: Int
        get() {
            val weight = effectiveWeight
            if (!weight.isFinite() || weight <= 0.0) return 0
            return max(1, weight.roundToInt())
        }

    companion object {
        /**
         * Parses all object cost entries from a `GetObjectCost` LLSD response map keyed by object UUID.
         */
        fun parseAllFromLlsdResponse(root: Any?): Map<UUID, ObjectCostData> {
            val map = root.asLlsdMap() ?: return emptyMap()
            val out = LinkedHashMap<UUID, ObjectCostData>()
            for ((rawKey, rawValue) in map) {
                val id = runCatching { UUID.fromString(rawKey.trim()) }.getOrNull() ?: continue
                val entryMap = rawValue.asLlsdMap() ?: continue
                val parsed = parseEntry(entryMap) ?: continue
                out[id] = parsed
            }
            return out
        }

        /**
         * Parses a single object's cost entry from a `GetObjectCost` LLSD response map.
         * Accepts either the top-level map keyed by object UUID (case-insensitive) or
         * an already-unwrapped entry map.
         */
        fun parseFromLlsdResponse(root: Any?, objectId: UUID): ObjectCostData? {
            val map = root.asLlsdMap() ?: return null
            val key = objectId.toString()
            val entry = (
                map[key]
                    ?: map.entries.firstOrNull { (k, _) -> k.equals(key, ignoreCase = true) }?.value
                ).asLlsdMap()
                ?: map.takeIf { hasCostKeys(it) }
                ?: return null
            return parseEntry(entry)
        }

        private fun hasCostKeys(map: Map<String, Any?>): Boolean = map.keys.any { key ->
            when (key.lowercase()) {
                "streaming", "streaming_cost", "download", "download_cost",
                "physics", "physics_cost",
                "simulation", "simulation_cost", "server", "server_cost",
                "resource", "resource_cost",
                "linked_set_resource", "linked_set_resource_cost",
                "linked_set_physics", "linked_set_physics_cost",
                -> true

                else -> false
            }
        }

        private fun parseEntry(entry: Map<String, Any?>): ObjectCostData? {
            val download = readDouble(entry, "streaming", "streaming_cost", "download_cost", "download", "StreamingCost", "DownloadCost")
            val physics = readDouble(entry, "physics", "physics_cost", "PhysicsCost")
            val server = readDouble(entry, "simulation", "simulation_cost", "server_cost", "server", "SimulationCost", "ServerCost")
            val resource = readDouble(entry, "resource", "resource_cost", "ResourceCost")
            val linkedResource = readDouble(entry, "linked_set_resource", "linked_set_resource_cost", "LinkedSetResourceCost")
            val linkedPhysics = readDouble(entry, "linked_set_physics", "linked_set_physics_cost", "LinkedSetPhysicsCost")

            if (download == null && physics == null && server == null && resource == null && linkedResource == null) {
                return null
            }

            return ObjectCostData(
                downloadWeight = (download ?: 0.0).coerceAtLeast(0.0),
                physicsWeight = (physics ?: 0.0).coerceAtLeast(0.0),
                serverWeight = (server ?: 0.0).coerceAtLeast(0.0),
                resourceCost = resource?.coerceAtLeast(0.0),
                linkedSetResourceCost = linkedResource?.coerceAtLeast(0.0),
                linkedSetPhysicsCost = linkedPhysics?.coerceAtLeast(0.0),
            )
        }

        private fun readDouble(map: Map<String, Any?>, vararg keys: String): Double? {
            for (k in keys) {
                val raw = map[k] ?: map.entries.firstOrNull { (ek, _) -> ek.equals(k, ignoreCase = true) }?.value
                when (raw) {
                    is Number -> raw.toDouble().takeIf { it.isFinite() }?.let { return it }
                    is String -> raw.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { return it }
                }
            }
            return null
        }
    }
}
