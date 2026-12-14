package app.linkpoint.core.model

import java.util.UUID

/** Validated result returned by the `NewFileAgentInventory` two-step asset upload pipeline. */
data class UploadedAssetResult(
    val assetId: UUID,
    val inventoryItemId: UUID,
    val folderId: UUID,
)
