package app.linkpoint.core.model

import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max

/**
 * Server-returned fee quote and Land Impact weights from step 1 of Second Life's
 * `NewFileAgentInventory` capability.
 *
 * No asset bytes have been transmitted and no L$ has been deducted until [uploaderUrl] is
 * confirmed via `ViewerSession.confirmAssetUpload`.
 */
data class AssetUploadQuote(
    val assetType: String,
    val inventoryType: String,
    val assetTypeCode: Int,
    val invTypeCode: Int,
    val folderId: UUID,
    val name: String,
    val description: String,
    val nextOwnerMask: Int,
    val uploaderUrl: String,
    val uploadPrice: Int,
    val state: String = "upload",
    /** Overall resource / Land Impact weight returned by the simulator for mesh uploads, if present. */
    val resourceCost: Double? = null,
    /** Download / streaming weight returned by the simulator for mesh uploads, if present. */
    val downloadCost: Double? = null,
    /** Physics weight returned by the simulator for mesh uploads, if present. */
    val physicsCost: Double? = null,
    /** Server / simulation weight returned by the simulator for mesh uploads, if present. */
    val serverCost: Double? = null,
) {
    /** Rounded integer Land Impact computed from server weights, or null if no weights were returned. */
    val landImpact: Int?
        get() {
            val maxWeight = listOfNotNull(resourceCost, downloadCost, physicsCost, serverCost).maxOrNull()
                ?: return null
            return max(1, ceil(maxWeight).toInt())
        }
}

/** Result of completing step 2 of `NewFileAgentInventory` after user fee confirmation. */
data class AssetUploadResult(
    val assetId: UUID,
    val inventoryItemId: UUID,
    val folderId: UUID,
    val uploadPrice: Int,
)

/** Validated result returned by the `NewFileAgentInventory` two-step asset upload pipeline. */
data class UploadedAssetResult(
    val assetId: UUID,
    val inventoryItemId: UUID,
    val folderId: UUID,
)
