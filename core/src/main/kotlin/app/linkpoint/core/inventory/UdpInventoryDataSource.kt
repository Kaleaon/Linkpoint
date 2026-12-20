package app.linkpoint.core.inventory

import app.linkpoint.core.model.InventoryItem
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Low-level sender that transmits real Second Life / OpenSim UDP inventory packets over an active circuit.
 */
interface UdpInventoryPacketSender {
    fun createFolder(
        folderId: UUID,
        parentId: UUID,
        name: String,
        folderType: Int,
    )

    fun updateFolder(
        folderId: UUID,
        parentId: UUID,
        name: String,
        folderType: Int,
    )

    fun moveFolder(
        folderId: UUID,
        targetFolderId: UUID,
    )

    fun removeFolder(folderId: UUID)

    fun purgeFolder(folderId: UUID)

    fun moveItem(
        itemId: UUID,
        targetFolderId: UUID,
        newName: String = "",
    )

    suspend fun copyItem(
        itemId: UUID,
        targetFolderId: UUID,
        newName: String = "",
        oldAgentId: UUID? = null,
    ): String? = null

    fun updateItem(item: InventoryItem) {}

    fun removeItem(itemId: UUID)

    suspend fun linkItem(
        folderId: UUID,
        targetId: UUID,
        assetType: Int,
        invType: Int,
        name: String,
        description: String = "",
    ): String? = null
}

open class UdpInventoryDataSource(
    private val packetSender: UdpInventoryPacketSender? = null,
    private val folderIdGenerator: () -> UUID = { UUID.randomUUID() },
) {
    val operationLog: MutableList<String> = CopyOnWriteArrayList()

    fun copyFolder(
        folderId: String,
        targetFolderId: String,
    ): String = throw AisCapabilityUnavailableException(
        501,
        "Cannot copy inventory folder $folderId to $targetFolderId over UDP; UDP only supports moving folders.",
    )

    fun moveFolder(
        folderId: String,
        targetFolderId: String,
    ): String {
        operationLog.add("UDP:MoveInventoryFolder(folderId=$folderId, targetFolderId=$targetFolderId, copy=false)")
        if (packetSender != null) {
            packetSender.moveFolder(parseUuid(folderId), parseUuid(targetFolderId))
        }
        return folderId
    }

    fun renameFolder(
        folderId: String,
        parentId: String,
        newName: String,
        folderType: Int = -1,
    ): String {
        operationLog.add(
            "UDP:UpdateInventoryFolder(folderId=$folderId, parentId=$parentId, name=$newName, type=$folderType)",
        )
        if (packetSender != null) {
            packetSender.updateFolder(parseUuid(folderId), parseUuid(parentId), newName, folderType)
        }
        return folderId
    }

    fun moveItem(
        itemId: String,
        targetFolderId: String,
        newName: String = "",
    ): String {
        val suffix = if (newName.isNotEmpty()) ", newName=$newName" else ""
        operationLog.add("UDP:MoveInventoryItem(itemId=$itemId, targetFolderId=$targetFolderId$suffix)")
        if (packetSender != null) {
            packetSender.moveItem(parseUuid(itemId), parseUuid(targetFolderId), newName)
        }
        return itemId
    }

    suspend fun copyItem(
        itemId: String,
        targetFolderId: String,
        newName: String = "",
        oldAgentId: UUID? = null,
    ): String? {
        val suffix = if (newName.isNotEmpty()) ", newName=$newName" else ""
        operationLog.add("UDP:CopyInventoryItem(itemId=$itemId, targetFolderId=$targetFolderId$suffix)")
        val sender = packetSender ?: return null
        return sender.copyItem(parseUuid(itemId), parseUuid(targetFolderId), newName, oldAgentId)?.takeIf {
            it.isNotBlank() &&
                !it.equals(itemId, ignoreCase = true) &&
                !it.equals(targetFolderId, ignoreCase = true)
        }
    }

    fun renameItem(
        itemId: String,
        currentFolderId: String,
        newName: String,
    ): String {
        operationLog.add("UDP:MoveInventoryItem(itemId=$itemId, targetFolderId=$currentFolderId, newName=$newName)")
        if (packetSender != null) {
            packetSender.moveItem(parseUuid(itemId), parseUuid(currentFolderId), newName)
        }
        return itemId
    }

    fun updateItemProperties(item: InventoryItem): String {
        operationLog.add(
            "UDP:UpdateInventoryItem(itemId=${item.id}, name=${item.name}, nextOwnerMask=${item.nextOwnerMask}, saleType=${item.saleType}, salePrice=${item.salePrice})",
        )
        packetSender?.updateItem(item)
        return item.id.toString()
    }

    fun createFolder(
        parentId: String,
        name: String,
        folderType: Int = -1,
        preferredFolderId: UUID? = null,
    ): String {
        operationLog.add("UDP:CreateInventoryFolder(parentId=$parentId, name=$name, type=$folderType)")
        if (packetSender != null) {
            val createdId = preferredFolderId ?: folderIdGenerator()
            packetSender.createFolder(createdId, parseUuid(parentId), name, folderType)
            return createdId.toString()
        }
        return "udp-folder-$name-$parentId"
    }

    open fun deleteFolder(folderId: String): Boolean {
        operationLog.add("UDP:PurgeInventoryDescendents(folderId=$folderId)")
        if (packetSender != null) {
            packetSender.purgeFolder(parseUuid(folderId))
        }
        operationLog.add("UDP:RemoveInventoryFolder(folderId=$folderId)")
        if (packetSender != null) {
            packetSender.removeFolder(parseUuid(folderId))
        }
        return true
    }

    fun purgeFolder(folderId: String): Boolean {
        operationLog.add("UDP:PurgeInventoryDescendents(folderId=$folderId)")
        if (packetSender != null) {
            packetSender.purgeFolder(parseUuid(folderId))
        }
        return true
    }

    fun deleteItem(itemId: String): Boolean {
        operationLog.add("UDP:RemoveInventoryItem(itemId=$itemId)")
        if (packetSender != null) {
            packetSender.removeItem(parseUuid(itemId))
        }
        return true
    }

    suspend fun linkItem(
        folderId: String,
        targetId: String,
        assetType: Int = 24,
        invType: Int = 18,
        name: String,
        description: String = "",
    ): String? {
        operationLog.add("UDP:LinkInventoryItem(folderId=$folderId, targetId=$targetId, assetType=$assetType, invType=$invType, name=$name)")
        val sender = packetSender ?: return null
        return sender.linkItem(
            folderId = parseUuid(folderId),
            targetId = parseUuid(targetId),
            assetType = assetType,
            invType = invType,
            name = name,
            description = description,
        )?.takeIf {
            it.isNotBlank() &&
                !it.equals(targetId, ignoreCase = true) &&
                !it.equals(folderId, ignoreCase = true)
        }
    }

    private fun parseUuid(raw: String): UUID = try {
        UUID.fromString(raw)
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("Invalid inventory UUID: $raw", e)
    }
}
