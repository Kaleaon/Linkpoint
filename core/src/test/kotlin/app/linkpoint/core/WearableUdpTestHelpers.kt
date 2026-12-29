package app.linkpoint.core

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import java.util.UUID

internal data class ParsedCreateInventoryItem(
    val agentId: UUID,
    val sessionId: UUID,
    val callbackId: Long,
    val folderId: UUID,
    val transactionId: UUID,
    val nextOwnerMask: Long,
    val assetType: Int,
    val invType: Int,
    val wearableType: Int,
    val name: String,
    val description: String,
)

internal data class ParsedUpdateInventoryItem(
    val agentId: UUID,
    val sessionId: UUID,
    val headerTransactionId: UUID,
    val itemId: UUID,
    val parentId: UUID,
    val callbackId: Long,
    val creatorId: UUID,
    val ownerId: UUID,
    val groupId: UUID,
    val baseMask: Long,
    val ownerMask: Long,
    val groupMask: Long,
    val everyoneMask: Long,
    val nextOwnerMask: Long,
    val groupOwned: Boolean,
    val itemTransactionId: UUID,
    val assetType: Int,
    val invType: Int,
    val flags: Int,
    val saleType: Int,
    val salePrice: Int,
    val name: String,
    val description: String,
    val creationDate: Int,
    val crc: Long,
) {
    val transactionId: UUID
        get() = headerTransactionId
}

internal fun parseCreateInventoryItem(body: ByteArray): ParsedCreateInventoryItem {
    val r = WireReader(body)
    return ParsedCreateInventoryItem(
        agentId = r.uuid(),
        sessionId = r.uuid(),
        callbackId = r.u32(),
        folderId = r.uuid(),
        transactionId = r.uuid(),
        nextOwnerMask = r.u32(),
        assetType = r.u8(),
        invType = r.u8(),
        wearableType = r.u8(),
        name = r.str1(),
        description = r.str1(),
    )
}

internal fun parseUpdateInventoryItem(body: ByteArray): ParsedUpdateInventoryItem {
    val r = WireReader(body)
    val agentId = r.uuid()
    val sessionId = r.uuid()
    val headerTxId = r.uuid()
    r.u8() // count = 1
    val itemId = r.uuid()
    val parentId = r.uuid()
    val callbackId = r.u32()
    val creatorId = r.uuid()
    val ownerId = r.uuid()
    val groupId = r.uuid()
    val baseMask = r.u32()
    val ownerMask = r.u32()
    val groupMask = r.u32()
    val everyoneMask = r.u32()
    val nextOwnerMask = r.u32()
    val groupOwned = r.bool()
    val itemTxId = r.uuid()
    val assetType = r.u8()
    val invType = r.u8()
    val flags = r.u32().toInt()
    val saleType = r.u8()
    val salePrice = r.s32()
    val name = r.str1()
    val description = r.str1()
    val creationDate = r.s32()
    val crc = r.u32()
    return ParsedUpdateInventoryItem(
        agentId = agentId,
        sessionId = sessionId,
        headerTransactionId = headerTxId,
        itemId = itemId,
        parentId = parentId,
        callbackId = callbackId,
        creatorId = creatorId,
        ownerId = ownerId,
        groupId = groupId,
        baseMask = baseMask,
        ownerMask = ownerMask,
        groupMask = groupMask,
        everyoneMask = everyoneMask,
        nextOwnerMask = nextOwnerMask,
        groupOwned = groupOwned,
        itemTransactionId = itemTxId,
        assetType = assetType,
        invType = invType,
        flags = flags,
        saleType = saleType,
        salePrice = salePrice,
        name = name,
        description = description,
        creationDate = creationDate,
        crc = crc,
    )
}

internal fun encodeUpdateCreateInventoryItem(
    agentId: UUID,
    transactionId: UUID,
    item: InventoryItem,
    callbackId: Long = 0L,
    simApproved: Boolean = true,
): Outgoing {
    val w = WireWriter()
        .uuid(agentId)
        .bool(simApproved)
        .uuid(transactionId)
        .u8(1)
        .uuid(item.id)
        .uuid(item.parentId)
        .u32(callbackId)
        .uuid(item.creatorId)
        .uuid(item.ownerId)
        .uuid(item.groupId)
        .u32(item.baseMask)
        .u32(item.ownerMask)
        .u32(item.groupMask)
        .u32(item.everyoneMask)
        .u32(item.nextOwnerMask)
        .bool(item.groupOwned)
        .uuid(item.assetId ?: Messages.NULL_UUID)
        .u8(item.assetType and 0xFF)
        .u8(item.invType and 0xFF)
        .u32(item.flags.toLong() and 0xFFFFFFFFL)
        .u8(item.saleType and 0xFF)
        .s32(item.salePrice)
        .str1(item.name)
        .str1(item.description)
        .s32(item.creationDate)
        .u32(item.computeCrc32())
    return Outgoing(Msg.UpdateCreateInventoryItem, w.toByteArray(), true)
}

internal fun encodeBulkUpdateInventory(
    agentId: UUID,
    transactionId: UUID,
    items: List<InventoryItem>,
    callbackIds: List<Long> = List(items.size) { 0L },
    folders: List<InventoryFolder> = emptyList(),
): Outgoing {
    val w = WireWriter()
        .uuid(agentId)
        .uuid(transactionId)
        .u8(folders.size)
    for (folder in folders) {
        w.uuid(folder.id)
            .uuid(folder.parentId ?: Messages.NULL_UUID)
            .u8(folder.typeDefault and 0xFF)
            .str1(folder.name)
    }
    w.u8(items.size)
    for ((index, item) in items.withIndex()) {
        val cbId = callbackIds.getOrNull(index) ?: 0L
        w.uuid(item.id)
            .u32(cbId) // CallbackID precedes FolderID in BulkUpdateInventory.ItemData
            .uuid(item.parentId)
            .uuid(item.creatorId)
            .uuid(item.ownerId)
            .uuid(item.groupId)
            .u32(item.baseMask)
            .u32(item.ownerMask)
            .u32(item.groupMask)
            .u32(item.everyoneMask)
            .u32(item.nextOwnerMask)
            .bool(item.groupOwned)
            .uuid(item.assetId ?: Messages.NULL_UUID)
            .u8(item.assetType and 0xFF)
            .u8(item.invType and 0xFF)
            .u32(item.flags.toLong() and 0xFFFFFFFFL)
            .u8(item.saleType and 0xFF)
            .s32(item.salePrice)
            .str1(item.name)
            .str1(item.description)
            .s32(item.creationDate)
            .u32(item.computeCrc32())
    }
    return Outgoing(Msg.BulkUpdateInventory, w.toByteArray(), true)
}
