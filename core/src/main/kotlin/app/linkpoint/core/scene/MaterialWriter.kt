package app.linkpoint.core.scene

import app.linkpoint.core.image.LocalTextureRegistry
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.net.Http
import java.util.UUID

/**
 * One queued ModifyMaterialParams update (design §6, step 7; pinned official viewer
 * cf58687, indra/newview/llgltfmateriallist.h:88-97 — "Request format for
 * ModifyMaterialParams: data = [ {object_id: LLUUID, side: S32, gltf_json:
 * std::string}, ... ] or [ {object_id: LLUUID, side: S32, asset_id: LLUUID},
 * ... ]"). Exactly one payload form per element, never both, and no
 * `material_id` key.
 */
sealed interface MaterialUpdate {
    val objectId: UUID
    val side: Int

    /** Full glTF JSON for the face — the override/modify form ([MaterialWriter.queueModify]). */
    data class Modify(override val objectId: UUID, override val side: Int, val gltfJson: String) : MaterialUpdate

    /**
     * Base material asset to apply ([MaterialWriter.queueApply]). A null UUID is
     * the viewer's blank form ("blank out most override data on the server",
     * llpanelface.cpp:4798) and is valid.
     */
    data class Apply(override val objectId: UUID, override val side: Int, val assetId: UUID) : MaterialUpdate
}

/**
 * Maximum outstanding material updates per POST (LLGLTFMaterialList::MAX_TASK_UPDATES
 * = 255 — "Maximum number of outstanding material updates we can send to server
 * at a time", llgltfmateriallist.cpp:57).
 */
const val MAX_MATERIAL_UPDATES = 255

/**
 * Outbound PBR material write path (design §6, step 7): queue → validate → build
 * the LLSD array → POST to the region's ModifyMaterialParams cap → parse the
 * reply's `success`/`message`. Mirrors LLGLTFMaterialList (pinned official
 * viewer cf58687, indra/newview/llgltfmateriallist.cpp):
 *
 * - The queue is drained and cleared on flush whether the send succeeds or
 *   not — no retry, no re-queue (modifyMaterialCoro :719-757 only logs a
 *   warning and folds the result into the callback holder's mSuccess).
 * - Reaching [MAX_MATERIAL_UPDATES] pending updates marks [flushNeeded] (the
 *   viewer launches the send coro at 255, :368-391). The trunk core has no
 *   per-frame idle hook (the viewer flushes from LLAppViewer::idle), so the
 *   session/shell drains it explicitly via [flush]; [onFlushNeeded] is the
 *   hook for a shell that wants to flush eagerly at the threshold.
 * - A missing cap means no send at all (modifyMaterialCoro returns early on
 *   an empty cap URL, :729-731) — the pending updates are dropped with the
 *   flush, exactly as the viewer drops the moved-out `data` array.
 */
class MaterialWriter(
    private val http: Http,
    private val capability: () -> String?,
    private val onFlushNeeded: () -> Unit = {},
) {
    private val pending = ArrayList<MaterialUpdate>()

    val pendingCount: Int get() = pending.size
    val flushNeeded: Boolean get() = pending.size >= MAX_MATERIAL_UPDATES

    /**
     * Mirror of LLGLTFMaterialList::is_valid_update (llgltfmateriallist.cpp:62-125):
     * a non-null object id, an integer side, and exactly one payload form
     * (a non-empty `gltf_json` string for Modify; any `asset_id` UUID — including
     * the null UUID blank form — for Apply). The trunk additionally rejects a
     * negative side: face indices are non-negative, and the viewer never sends one.
     */
    fun isValid(update: MaterialUpdate): Boolean {
        if (update.objectId == Llsd.NIL_UUID || update.side < 0) return false
        return when (update) {
            is MaterialUpdate.Modify -> update.gltfJson.isNotEmpty() &&
                !LocalTextureRegistry.containsSyntheticUuid(update.gltfJson)

            is MaterialUpdate.Apply -> !LocalTextureRegistry.isLocalTextureId(update.assetId)
        }
    }

    /** Queue a modification to an existing material on a face (queueModify, :325-338). False when the update is invalid — nothing is queued. */
    fun queueModify(objectId: UUID, side: Int, gltfJson: String): Boolean = queue(MaterialUpdate.Modify(objectId, side, gltfJson))

    /** Queue applying a base material asset to a face (queueApply, :340-391). False when the update is invalid — nothing is queued. */
    fun queueApply(objectId: UUID, side: Int, assetId: UUID): Boolean = queue(MaterialUpdate.Apply(objectId, side, assetId))

    /** Drop all queued updates without sending an HTTP request (e.g. on disconnect or grid switch). */
    fun clear() {
        pending.clear()
    }

    private fun queue(update: MaterialUpdate): Boolean {
        if (!isValid(update)) return false
        pending += update
        if (flushNeeded) onFlushNeeded()
        return true
    }

    /**
     * Build the request LLSD array for [updates]: one map per update with exactly
     * `object_id`/`side` plus `gltf_json` (modify, non-empty JSON) or `asset_id`
     * (apply) — never both (flushUpdatesOnce, llgltfmateriallist.cpp:435-466).
     */
    fun buildRequest(updates: List<MaterialUpdate>): String = Llsd.toXml(
        updates.map { u ->
            when (u) {
                is MaterialUpdate.Modify -> mapOf<String, Any?>("object_id" to u.objectId, "side" to u.side, "gltf_json" to u.gltfJson)
                is MaterialUpdate.Apply -> mapOf<String, Any?>("object_id" to u.objectId, "side" to u.side, "asset_id" to u.assetId)
            }
        },
    )

    /**
     * Flush everything pending: POST the LLSD array to the ModifyMaterialParams
     * cap and parse the reply's boolean `success`. Returns false when the cap is
     * absent, the transport fails, the reply is not an LLSD map, or `success` is
     * not true. The queue is cleared before the send either way — no retry, no
     * re-queue (the viewer's rule). True when there is nothing pending.
     */
    suspend fun flush(): Boolean {
        if (pending.isEmpty()) return true
        val data = pending.toList()
        pending.clear()
        val cap = capability() ?: return false
        val r = runCatching {
            http.post(
                cap,
                buildRequest(data).toByteArray(),
                "application/llsd+xml",
                mapOf("Accept" to "application/llsd+xml"),
                60_000,
                maxResponseBytes = 1 * 1024 * 1024,
            )
        }.getOrNull() ?: return false
        if (!r.ok) return false
        val reply = runCatching { Llsd.parseXml(r.body).asLlsdMap() }.getOrNull() ?: return false
        return reply["success"] as? Boolean ?: false
    }
}
