package app.linkpoint.core

import app.linkpoint.core.ViewerSession.Companion.AT_LINK
import app.linkpoint.core.ViewerSession.Companion.FT_CURRENT_OUTFIT
import app.linkpoint.core.ViewerSession.Companion.FT_INBOX
import app.linkpoint.core.ViewerSession.Companion.INVENTORY_FETCH_BATCH_SIZE
import app.linkpoint.core.ViewerSession.Companion.INVENTORY_FETCH_CONCURRENCY
import app.linkpoint.core.ViewerSession.Companion.MAX_INVENTORY_CRAWL_ATTEMPTS
import app.linkpoint.core.ViewerSession.Companion.MAX_SUBTREE_PREFETCH_ITERATIONS
import app.linkpoint.core.inventory.AisClient
import app.linkpoint.core.inventory.AisHttpException
import app.linkpoint.core.inventory.HttpAisTransport
import app.linkpoint.core.inventory.InventoryFetchException
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.LlsdDate
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryCrawlProgress
import app.linkpoint.core.model.InventoryDeliveryEvent
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.HttpStatusException
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.util.PriorityQueue
import java.util.UUID

/**
 * Internal domain delegate for LLSD/AIS inventory parsing, item & folder fetching,
 * UDP inventory descendents handling, background inventory crawl, and live inventory merges
 * owned by [ViewerSession].
 */
internal class ViewerSessionInventoryFetchHandler(
    private val session: ViewerSession,
) {
    fun cancelPendingUdpFolderFetches() {
        pendingUdpFolderFetches.values.forEach { it.deferred.cancel() }
        pendingUdpFolderFetches.clear()
    }

    private fun parseInventoryType(value: Any?, nameToType: (String) -> Int): Int = when (value) {
        is Number -> value.toInt()
        is String -> value.trim().let { it.toIntOrNull() ?: nameToType(it.lowercase()) }
        else -> -1
    }

    private fun inventoryAssetType(value: String): Int = when (value) {
        "texture" -> 0
        "sound" -> 1
        "callcard" -> 2
        "landmark" -> 3
        "clothing" -> 5
        "object" -> 6
        "notecard" -> 7
        "category" -> 8
        "lsltext" -> 10
        "lslbyte" -> 11
        "txtr_tga" -> 12
        "bodypart" -> 13
        "snapshot" -> 15
        "jpeg" -> 19
        "animatn", "animation" -> 20
        "gesture" -> 21
        "simstate" -> 22
        "link" -> 24
        "link_f" -> 25
        "mesh" -> 49
        "settings" -> 56
        "material" -> 57
        else -> -1
    }

    fun inventoryType(value: String): Int = when (value) {
        "texture" -> 0
        "sound" -> 1
        "callcard" -> 2
        "landmark" -> 3
        "object" -> 6
        "notecard" -> 7
        "category" -> 8
        "root" -> 9
        "script" -> 10
        "snapshot" -> 15
        "attach" -> 17
        "wearable" -> 18
        "animation" -> 19
        "gesture" -> 20
        "mesh" -> 22
        "settings" -> 25
        "material" -> 26
        else -> -1
    }

    private fun defaultInventoryType(assetType: Int): Int = when (assetType) {
        0, 12 -> 0
        1, 17 -> 1
        2, 3, 6, 7 -> assetType
        4, 10, 11 -> 10
        5, 13 -> 18
        in 8..16 -> 8
        20 -> 19
        21 -> 20
        40 -> 23
        45 -> 24
        49 -> 22
        56 -> 25
        57 -> 26
        58 -> 27
        59 -> 28
        else -> -1
    }

    private fun jsonElementToAny(element: JsonElement): Any? = when (element) {
        is JsonNull -> null

        is JsonPrimitive -> when {
            element.isString -> element.content
            element.booleanOrNull != null -> element.booleanOrNull
            element.longOrNull != null -> element.longOrNull
            element.doubleOrNull != null -> element.doubleOrNull
            else -> element.content
        }

        is JsonObject -> element.mapValues { (_, v) -> jsonElementToAny(v) }

        is JsonArray -> element.map { jsonElementToAny(it) }
    }

    private fun parseLlsdUuid(value: Any?): UUID? = when (value) {
        is UUID -> value

        is String -> value.trim().takeIf { it.isNotEmpty() }?.let { raw ->
            runCatching { UUID.fromString(raw) }.getOrNull()
        }

        else -> null
    }

    private fun firstPresentLlsdUuid(map: Map<String, Any?>, vararg keys: String): UUID? {
        for (key in keys) {
            val candidate = parseLlsdUuid(map[key])
            if (candidate != null) return candidate
        }
        return null
    }

    private fun firstNonNilLlsdUuid(map: Map<String, Any?>, vararg keys: String): UUID? {
        for (key in keys) {
            val candidate = parseLlsdUuid(map[key])?.takeUnless { it == Llsd.NIL_UUID }
            if (candidate != null) return candidate
        }
        return null
    }

    private enum class DispositionSeverity {
        BENIGN,
        REPAIRED,
        DROPPED,
    }

    private enum class RecordDisposition(
        val key: String,
        val severity: DispositionSeverity,
    ) {
        // Known-benign shapes handled quietly without data loss
        BENIGN_FOLDER_NIL_PLACEHOLDER("folder_nil_placeholder", DispositionSeverity.BENIGN),
        BENIGN_CATEGORY_NIL_PLACEHOLDER("category_nil_placeholder", DispositionSeverity.BENIGN),
        BENIGN_CATEGORY_SELF_ECHO("category_self_echo", DispositionSeverity.BENIGN),
        BENIGN_CATEGORY_ROOT_RECORD("category_root_record", DispositionSeverity.BENIGN),
        BENIGN_ITEM_NIL_PLACEHOLDER("item_nil_placeholder", DispositionSeverity.BENIGN),
        BENIGN_ITEM_OTHER_KNOWN_PARENT("item_other_known_parent", DispositionSeverity.BENIGN),

        // Real user records repaired and loaded into the inventory model
        REPAIRED_CATEGORY_NIL_PARENT("category_nil_parent_reparented", DispositionSeverity.REPAIRED),
        REPAIRED_CATEGORY_SELF_PARENT("category_self_parent_reparented", DispositionSeverity.REPAIRED),
        REPAIRED_CATEGORY_KNOWN_PARENT("category_known_parent_preserved", DispositionSeverity.REPAIRED),
        REPAIRED_CATEGORY_UNKNOWN_PARENT("category_unknown_parent_reparented", DispositionSeverity.REPAIRED),
        REPAIRED_ITEM_NIL_PARENT("item_nil_parent_reparented", DispositionSeverity.REPAIRED),

        // Malformed / unusable records dropped (potential data loss)
        DROPPED_FOLDER_NOT_MAP("folder_not_map", DispositionSeverity.DROPPED),
        DROPPED_FOLDER_MISSING_ID("folder_missing_id", DispositionSeverity.DROPPED),
        DROPPED_FOLDER_NIL_ID("folder_nil_id", DispositionSeverity.DROPPED),
        DROPPED_CATEGORY_NOT_MAP("category_not_map", DispositionSeverity.DROPPED),
        DROPPED_CATEGORY_MISSING_ID("category_missing_id", DispositionSeverity.DROPPED),
        DROPPED_CATEGORY_NIL_ID("category_nil_id", DispositionSeverity.DROPPED),
        DROPPED_ITEM_NOT_MAP("item_not_map", DispositionSeverity.DROPPED),
        DROPPED_ITEM_MISSING_ID("item_missing_id", DispositionSeverity.DROPPED),
        DROPPED_ITEM_NIL_ID("item_nil_id", DispositionSeverity.DROPPED),
        DROPPED_ITEM_PARENT_MISMATCH("item_parent_mismatch", DispositionSeverity.DROPPED),
    }

    internal fun inventoryAssetId(item: Map<String, Any?>): UUID? {
        firstNonNilLlsdUuid(item, "linked_id", "asset_id")?.let { return it }
        return firstNonNilLlsdUuid(item, "shadow_id")
            ?.let {
                val key = UUID.fromString("3c115e51-04f4-523c-9fa6-98aff1034730")
                UUID(it.mostSignificantBits xor key.mostSignificantBits, it.leastSignificantBits xor key.leastSignificantBits)
            }
            ?.takeUnless { it == Llsd.NIL_UUID }
    }

    private data class FetchedFolderMeta(
        val version: Int?,
        val descendents: Int?,
        val returnedCount: Int,
        val hasThumbnail: Boolean = false,
        val thumbnailId: UUID? = null,
    )

    internal fun parseLlsdInventoryItem(
        im: Map<String, Any?>,
        requiredParentId: UUID? = null,
        fallbackItemId: UUID? = null,
    ): InventoryItem? {
        return with(session) {
            val itemId = firstNonNilLlsdUuid(im, "item_id", "id")
                ?: fallbackItemId?.takeUnless { it == Llsd.NIL_UUID }
                ?: return null
            val itemParentId = parseLlsdUuid(im["parent_id"])?.takeUnless { it == Llsd.NIL_UUID }
                ?: requiredParentId
                ?: parseLlsdUuid(im["category_id"])?.takeUnless { it == Llsd.NIL_UUID }
                ?: _inventory.value.rootId
                ?: Messages.NULL_UUID
            if (requiredParentId != null && itemParentId != requiredParentId) {
                return null
            }
            val assetType = parseInventoryType(im["type"], ::inventoryAssetType)
            val inventoryType = parseInventoryType(im["inv_type"], ::inventoryType)
                .takeIf { it >= 0 } ?: defaultInventoryType(assetType)
            val perms = im["permissions"].asLlsdMap()
            val sale = im["sale_info"].asLlsdMap()
            val creatorId = parseLlsdUuid(perms?.get("creator_id")) ?: Messages.NULL_UUID
            val ownerId = parseLlsdUuid(perms?.get("owner_id"))
                ?: parseLlsdUuid(im["owner_id"])
                ?: if (requiredParentId != null && _inventory.value.isLibraryFolder(requiredParentId)) {
                    _inventory.value.libraryOwnerId ?: agentId
                } else {
                    agentId
                }
            val lastOwnerId = parseLlsdUuid(perms?.get("last_owner_id")) ?: Messages.NULL_UUID
            val groupId = parseLlsdUuid(perms?.get("group_id")) ?: Messages.NULL_UUID
            val groupOwned = (perms?.get("is_owner_group") as? Boolean) ?: false
            val baseMask = ((perms?.get("base_mask") as? Number)?.toLong() ?: 0x7FFFFFFFL) and 0xFFFFFFFFL
            val ownerMask = ((perms?.get("owner_mask") as? Number)?.toLong() ?: 0x7FFFFFFFL) and 0xFFFFFFFFL
            val groupMask = ((perms?.get("group_mask") as? Number)?.toLong() ?: 0L) and 0xFFFFFFFFL
            val everyoneMask = ((perms?.get("everyone_mask") as? Number)?.toLong() ?: 0L) and 0xFFFFFFFFL
            val nextOwnerMask = ((perms?.get("next_owner_mask") as? Number)?.toLong() ?: 0x7FFFFFFFL) and 0xFFFFFFFFL
            val saleType = parseSaleType(sale?.get("sale_type"))
            val salePrice = (sale?.get("sale_price") as? Number)?.toInt() ?: 0
            val creationDate = parseCreationDate(im["created_at"])
            val flags = (im["flags"] as? Number)?.toInt() ?: 0
            val assetId = inventoryAssetId(im)
            val parsedCrc = ((im["crc"] as? Number)?.toLong() ?: 0L) and 0xFFFFFFFFL
            val computedCrc = if (parsedCrc != 0L) {
                parsedCrc
            } else {
                InventoryItem.computeCrc32(
                    itemId = itemId,
                    parentId = itemParentId,
                    creatorId = creatorId,
                    ownerId = ownerId,
                    lastOwnerId = lastOwnerId,
                    groupId = groupId,
                    baseMask = baseMask,
                    ownerMask = ownerMask,
                    everyoneMask = everyoneMask,
                    groupMask = groupMask,
                    nextOwnerMask = nextOwnerMask,
                    assetId = assetId ?: Messages.NULL_UUID,
                    assetType = assetType,
                    invType = inventoryType,
                    flags = flags,
                    salePrice = salePrice,
                    saleType = saleType,
                    creationDate = creationDate,
                )
            }
            return InventoryItem(
                id = itemId,
                parentId = itemParentId,
                name = im["name"]?.toString() ?: "",
                assetType = assetType,
                invType = inventoryType,
                description = im["desc"]?.toString() ?: "",
                assetId = assetId,
                flags = flags,
                creatorId = creatorId,
                ownerId = ownerId,
                lastOwnerId = lastOwnerId,
                groupId = groupId,
                groupOwned = groupOwned,
                baseMask = baseMask,
                ownerMask = ownerMask,
                groupMask = groupMask,
                everyoneMask = everyoneMask,
                nextOwnerMask = nextOwnerMask,
                saleType = saleType,
                salePrice = salePrice,
                creationDate = creationDate,
                crc32 = computedCrc,
                thumbnailId = app.linkpoint.core.inventory.parseLlsdThumbnailId(im["thumbnail"]),
            )
        }
    }

    private fun parseAisItemResponse(body: String, requestedItemId: UUID): InventoryItem? {
        return with(session) {
            val trimmed = body.trimStart()
            if (trimmed.isEmpty()) return null
            val root: Map<String, Any?> = when {
                trimmed.startsWith("<") -> runCatching {
                    Llsd.parseXml(trimmed.toByteArray(Charsets.UTF_8)).asLlsdMap()
                }.getOrNull() ?: return null

                trimmed.startsWith("{") -> runCatching {
                    val parsed = Json.parseToJsonElement(trimmed)
                    (parsed as? JsonObject)?.let { jsonElementToAny(it).asLlsdMap() }
                }.getOrNull() ?: return null

                else -> return null
            }
            val candidateMaps = ArrayList<Map<String, Any?>>()
            if ("item_id" in root || "asset_id" in root || "type" in root) {
                candidateMaps += root
            }
            root["items"].asLlsdList()?.forEach { it.asLlsdMap()?.let(candidateMaps::add) }
            val embedded = root["_embedded"].asLlsdMap()
            when (val embeddedItems = embedded?.get("items")) {
                is List<*> -> embeddedItems.forEach { it.asLlsdMap()?.let(candidateMaps::add) }

                is Map<*, *> -> {
                    embeddedItems[requestedItemId.toString()].asLlsdMap()?.let(candidateMaps::add)
                    embeddedItems.values.forEach { it.asLlsdMap()?.let(candidateMaps::add) }
                }
            }
            val parsedItems = candidateMaps.mapNotNull {
                parseLlsdInventoryItem(it, requiredParentId = null, fallbackItemId = requestedItemId)
            }
            return parsedItems.firstOrNull { it.id == requestedItemId } ?: parsedItems.firstOrNull()
        }
    }

    /**
     * Fetch individual unloaded inventory items by ID through `FetchInventory2` (batched), falling
     * back to AISv3 `GET /item/{id}` when `FetchInventory2` is unavailable or leaves items unresolved.
     * Merges fetched items into [_inventory] without marking their parent folders as loaded.
     */
    suspend fun fetchInventoryItems(
        itemIds: Collection<UUID>,
        forceRefresh: Boolean = false,
    ): List<InventoryItem> {
        return with(session) {
            requireConnected()
            val inv = _inventory.value
            val missingIds = itemIds
                .asSequence()
                .filter { it != Messages.NULL_UUID && (forceRefresh || inv.findItem(it) == null) }
                .distinct()
                .toList()
            if (missingIds.isEmpty()) return emptyList()

            val remaining = LinkedHashSet<UUID>(missingIds)
            val queriedAuthoritatively = HashSet<UUID>()
            val fetched = ArrayList<InventoryItem>()

            suspend fun postItemFetchBatch(capUrl: String, batch: List<UUID>, ownerId: UUID): Pair<List<InventoryItem>, Boolean> {
                val request = Llsd.toXml(
                    mapOf(
                        "agent_id" to agentId,
                        "items" to batch.map { id ->
                            mapOf("item_id" to id, "owner_id" to ownerId)
                        },
                    ),
                )
                return try {
                    val r = http.post(
                        capUrl,
                        request.toByteArray(),
                        "application/llsd+xml",
                        mapOf("Accept" to "application/llsd+xml"),
                        60_000,
                    )
                    if (!r.ok) {
                        emptyList<InventoryItem>() to false
                    } else {
                        val response = Llsd.parseXml(r.body).asLlsdMap()
                        if (response == null) {
                            emptyList<InventoryItem>() to false
                        } else {
                            val items = response["items"].asLlsdList().orEmpty().mapNotNull { entry ->
                                entry.asLlsdMap()?.let { parseLlsdInventoryItem(it, requiredParentId = null) }
                            }
                            items to true
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList<InventoryItem>() to false
                }
            }

            val (knownLibraryIds, knownPersonalOrUnknownIds) = missingIds.partition { id ->
                inv.findItem(id)?.let { inv.isLibraryItem(it) } == true
            }
            val fetchCap = _capabilities.value["FetchInventory2"]?.takeIf { it.isNotBlank() }
            val fetchLibCap = _capabilities.value["FetchLib2"]?.takeIf { it.isNotBlank() }
            val libraryOwner = inv.libraryOwnerId
            val semaphore = Semaphore(INVENTORY_FETCH_CONCURRENCY)

            val initialBatches = buildList {
                if (knownLibraryIds.isNotEmpty() && libraryOwner != null) {
                    val libCap = fetchLibCap ?: fetchCap
                    if (libCap != null) {
                        for (batch in knownLibraryIds.chunked(50)) {
                            this += Triple(libCap, batch, libraryOwner)
                        }
                    }
                }
                if (fetchCap != null && knownPersonalOrUnknownIds.isNotEmpty()) {
                    for (batch in knownPersonalOrUnknownIds.chunked(50)) {
                        this += Triple(fetchCap, batch, agentId)
                    }
                }
            }
            if (initialBatches.isNotEmpty()) {
                val initialResults = coroutineScope {
                    initialBatches.map { (capUrl, batch, ownerId) ->
                        async {
                            semaphore.withPermit {
                                batch to postItemFetchBatch(capUrl, batch, ownerId)
                            }
                        }
                    }.awaitAll()
                }
                for ((batch, result) in initialResults) {
                    val (batchItems, succeeded) = result
                    if (succeeded) {
                        queriedAuthoritatively.addAll(batch)
                    }
                    for (item in batchItems) {
                        fetched += item
                        remaining.remove(item.id)
                    }
                }
            }

            if (remaining.isNotEmpty() && libraryOwner != null) {
                val libCap = fetchLibCap ?: fetchCap
                if (libCap != null) {
                    val retryResults = coroutineScope {
                        remaining.toList().chunked(50).map { batch ->
                            async {
                                semaphore.withPermit {
                                    batch to postItemFetchBatch(libCap, batch, libraryOwner)
                                }
                            }
                        }.awaitAll()
                    }
                    for ((batch, result) in retryResults) {
                        val (batchItems, succeeded) = result
                        if (succeeded) {
                            queriedAuthoritatively.addAll(batch)
                        }
                        for (item in batchItems) {
                            fetched += item
                            remaining.remove(item.id)
                        }
                    }
                }
            }

            if (remaining.isNotEmpty()) {
                val aisUrl = _capabilities.value["InventoryAPIv3"]?.takeIf { it.isNotBlank() }
                if (aisUrl != null) {
                    val aisClient = AisClient(HttpAisTransport(http), aisUrl)
                    val aisResults = coroutineScope {
                        remaining.toList().map { id ->
                            async {
                                semaphore.withPermit {
                                    try {
                                        val body = aisClient.getItem(id.toString())
                                        Triple(id, parseAisItemResponse(body, id), false)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: AisHttpException) {
                                        Triple(id, null, e.statusCode == 404 || e.statusCode == 410)
                                    } catch (_: Exception) {
                                        Triple(id, null, false)
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                    for ((id, parsed, authoritativeMissing) in aisResults) {
                        if (authoritativeMissing) {
                            queriedAuthoritatively.add(id)
                        }
                        if (parsed != null) {
                            fetched += parsed
                            remaining.remove(id)
                        }
                    }
                }
            }

            for (item in fetched) {
                confirmedMissingInventoryItemIds.remove(item.id)
            }
            for (id in remaining) {
                if (id in queriedAuthoritatively) {
                    confirmedMissingInventoryItemIds.add(id)
                }
            }

            if (fetched.isNotEmpty()) {
                updateInventoryState { st, index ->
                    val nextItems = LinkedHashMap<UUID, List<InventoryItem>>(st.items)
                    val updatedFolders = LinkedHashMap<UUID, List<InventoryItem>>()
                    for (item in fetched) {
                        if (item.id == Messages.NULL_UUID) continue
                        val priorFolder = index[item.id]
                        if (priorFolder != null && priorFolder != item.parentId) {
                            nextItems[priorFolder]?.let { priorList ->
                                val filtered = priorList.filterNot { it.id == item.id }
                                nextItems[priorFolder] = filtered
                                updatedFolders[priorFolder] = filtered
                            }
                        }
                        val existing = nextItems[item.parentId].orEmpty()
                        val updatedList = (existing.filterNot { it.id == item.id } + item)
                            .sortedBy { it.name.lowercase() }
                        nextItems[item.parentId] = updatedList
                        updatedFolders[item.parentId] = updatedList
                        index[item.id] = item.parentId
                    }
                    st.copyWithFolderItemsDelta(
                        items = nextItems,
                        updatedFolders = updatedFolders,
                    )
                }
                val fetchedIds = fetched.asSequence()
                    .map { it.id }
                    .filter { it != Messages.NULL_UUID }
                    .distinct()
                    .toList()
                if (fetchedIds.isNotEmpty()) {
                    recordKnownInventoryIds(fetchedIds)
                    trashPendingDeclinedOffers(fetchedIds, fromFetchedInventory = true)
                }
            }
            return fetched
        }
    }

    suspend fun ensureLinkTargetsLoaded(items: Collection<InventoryItem>) {
        with(session) {
            if (items.isEmpty() || !hasItemFetchCapability()) return
            val visited = HashSet<UUID>()
            var current = items.toList()
            repeat(3) {
                val inv = _inventory.value
                val missing = ArrayList<UUID>()
                for (item in current) {
                    if (item.assetType != AT_LINK) continue
                    val targetId = item.assetId ?: continue
                    if (targetId == Messages.NULL_UUID) continue
                    if (inv.findItem(targetId) == null && visited.add(targetId)) {
                        missing += targetId
                    }
                }
                if (missing.isEmpty()) return
                val fetched = fetchInventoryItems(missing)
                if (fetched.isEmpty()) return
                current = fetched
            }
        }
    }

    /** Summary of folders loaded and explicitly rejected in a `FetchInventoryDescendents2` batch fetch. */

    private data class UdpFolderFetchResult(
        val folders: List<InventoryFolder>,
        val items: List<InventoryItem>,
        val version: Int?,
        val descendents: Int?,
    )

    private class PendingUdpFolderFetch {
        val folders = LinkedHashMap<UUID, InventoryFolder>()
        val items = LinkedHashMap<UUID, InventoryItem>()
        var version: Int? = null
        var descendents: Int? = null
        val deferred = CompletableDeferred<UdpFolderFetchResult>()
    }

    private val pendingUdpFolderFetches = java.util.concurrent.ConcurrentHashMap<UUID, PendingUdpFolderFetch>()

    fun onInventoryDescendents(m: Incoming.InventoryDescendents) {
        with(session) {
            val pending = pendingUdpFolderFetches[m.folderId]
            if (pending != null) {
                val completed = synchronized(pending) {
                    for (folder in m.folders) {
                        if (folder.id != Messages.NULL_UUID) {
                            pending.folders[folder.id] = folder
                        }
                    }
                    for (item in m.items) {
                        if (item.id != Messages.NULL_UUID) {
                            pending.items[item.id] = item
                        }
                    }
                    pending.version = m.version
                    pending.descendents = m.descendents
                    val totalUnique = pending.folders.size + pending.items.size
                    if (m.descendents <= 0 || totalUnique >= m.descendents) {
                        UdpFolderFetchResult(
                            folders = pending.folders.values.toList(),
                            items = pending.items.values.toList(),
                            version = pending.version,
                            descendents = pending.descendents,
                        )
                    } else {
                        null
                    }
                }
                if (completed != null) {
                    pending.deferred.complete(completed)
                }
            } else if (m.folders.isNotEmpty() || m.items.isNotEmpty()) {
                mergeLiveInventoryUpdate(folders = m.folders, items = m.items)
                if (m.ownerId == agentId || m.ownerId == Messages.NULL_UUID) {
                    val deliveredIds = buildList(m.folders.size + m.items.size) {
                        for (folder in m.folders) {
                            if (folder.id != Messages.NULL_UUID) add(folder.id)
                        }
                        for (item in m.items) {
                            if (item.id != Messages.NULL_UUID) add(item.id)
                        }
                    }
                    trashPendingDeclinedOffers(deliveredIds, fromFetchedInventory = false)
                }
            }
        }
    }

    /** Fetch the contents of one inventory folder through `FetchInventoryDescendents2`, falling back to UDP `FetchInventoryDescendents`. */
    suspend fun fetchInventoryFolder(folderId: UUID, force: Boolean = false) {
        with(session) {
            requireConnected()
            synchronized(inventoryLock) {
                lastOpenedFolderId = folderId
                touchFolderAccessLocked(folderId)
            }
            while (true) {
                val deferred = CompletableDeferred<Unit>()
                val existing = inFlightFolderFetches.putIfAbsent(folderId, deferred)
                if (existing != null) {
                    if (!force) {
                        existing.await()
                        if (folderId in _inventory.value.loaded) return
                        continue
                    }
                    // A forced refresh waits for any in-flight fetch to settle before starting a fresh one.
                    try {
                        existing.await()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        // Ignore failure from the prior fetch; we are starting a fresh one.
                    }
                    continue
                }
                try {
                    fetchInventoryFolders(listOf(folderId))
                    clearPendingNoCopyRezzesForFolders(listOf(folderId), currentCoroutineContext()[Job])
                    deferred.complete(Unit)
                } catch (t: Throwable) {
                    deferred.completeExceptionally(t)
                    throw t
                } finally {
                    inFlightFolderFetches.remove(folderId, deferred)
                }
                return
            }
        }
    }

    private fun folderOwnerId(folderId: UUID, inv: InventoryState = session._inventory.value): UUID = with(session) {
        if (inv.isLibraryFolder(folderId)) {
            inv.libraryOwnerId ?: agentId
        } else {
            agentId
        }
    }

    private fun folderFetchCap(isLibrary: Boolean): String? = with(session) {
        if (isLibrary) {
            _capabilities.value["FetchLibDescendents2"]?.takeIf { it.isNotBlank() }
                ?: _capabilities.value["FetchInventoryDescendents2"]?.takeIf { it.isNotBlank() }
        } else {
            _capabilities.value["FetchInventoryDescendents2"]?.takeIf { it.isNotBlank() }
        }
    }

    private fun missingInventoryFetchCapMessage(isLibrary: Boolean): String = if (isLibrary) {
        "FetchLibDescendents2/FetchInventoryDescendents2 capability unavailable"
    } else {
        "FetchInventoryDescendents2 capability unavailable"
    }

    private fun isRetryableInventoryHttpStatus(status: Int): Boolean = status == 408 || status == 429 || status in 500..599

    /**
     * Wait briefly for an in-flight region capability fetch (`startCaps`) when [_capabilities] is
     * empty (for example immediately after login/reconnect or a region teleport) so folder fetches
     * use `FetchInventoryDescendents2` instead of prematurely falling back to UDP.
     */
    suspend fun awaitCapabilitiesIfPending(timeoutMs: Long = session.folderFetchCapWaitTimeoutMs) {
        with(session) {
            if (timeoutMs <= 0L || _capabilities.value.isNotEmpty()) return
            val _ = withTimeoutOrNull(timeoutMs) {
                while (_capabilities.value.isEmpty()) {
                    val activeCapsJob = synchronized(capsJobLock) { capsJob } ?: break
                    if (!activeCapsJob.isActive) break
                    val ready = CompletableDeferred<Unit>()
                    val completionHandle = activeCapsJob.invokeOnCompletion {
                        val _ = ready.complete(Unit)
                    }
                    val collectorJob = scope.launch(Dispatchers.Unconfined) {
                        val _ = _capabilities.first { it.isNotEmpty() }
                        val _ = ready.complete(Unit)
                    }
                    try {
                        ready.await()
                    } finally {
                        completionHandle.dispose()
                        collectorJob.cancel()
                    }
                    val currentCapsJob = synchronized(capsJobLock) { capsJob }
                    if (currentCapsJob === activeCapsJob) break
                }
            }
        }
    }

    /**
     * Fetch the contents of one or more inventory folders through the region's
     * `FetchInventoryDescendents2` (or `FetchLibDescendents2` for Library folders) capability,
     * batching up to [INVENTORY_FETCH_BATCH_SIZE] deduplicated folders per POST request.
     * If a simulator returns only a subset of requested folders in a batch response, omitted
     * folders are automatically retried individually before throwing an error.
     */
    suspend fun fetchInventoryFolders(folderIds: Collection<UUID>) {
        with(session) {
            val uniqueIds = folderIds.distinct()
            if (uniqueIds.isEmpty()) return
            requireConnected()
            val inv = _inventory.value
            val (libraryIds, personalIds) = uniqueIds.partition { inv.isLibraryFolder(it) }
            val groups = listOf(false to personalIds, true to libraryIds)
            val parsedBatches = ArrayList<ParsedFolderBatch>()
            try {
                val semaphore = Semaphore(INVENTORY_FETCH_CONCURRENCY)
                for ((isLibrary, groupIds) in groups) {
                    if (groupIds.isEmpty()) continue
                    if (folderFetchCap(isLibrary) == null) {
                        awaitCapabilitiesIfPending()
                    }
                    val cap = folderFetchCap(isLibrary)
                    if (cap == null) {
                        if (!_gridCapabilityProfile.value.supportsUdpInventoryFolderFetch) {
                            throw InventoryFetchException(
                                message = missingInventoryFetchCapMessage(isLibrary),
                                statusCode = null,
                                retryable = false,
                            )
                        }
                        for (folderId in groupIds) {
                            fetchInventoryFolderViaUdp(folderId)
                        }
                        continue
                    }
                    val chunks = groupIds.chunked(INVENTORY_FETCH_BATCH_SIZE)
                    val initialResults = coroutineScope {
                        chunks.map { chunk ->
                            async {
                                semaphore.withPermit {
                                    val chunkCap = folderFetchCap(isLibrary) ?: cap
                                    chunk to fetchAndParseInventoryFolderBatch(
                                        cap = chunkCap,
                                        requestedIds = chunk,
                                        throwOnSingleBadFolder = chunk.size == 1,
                                        isLibrary = isLibrary,
                                    )
                                }
                            }
                        }.awaitAll()
                    }
                    val retryIds = ArrayList<UUID>()
                    var missingSingleFolder = false
                    for ((chunk, resultPair) in initialResults) {
                        val (batchResult, parsedBatch) = resultPair
                        if (parsedBatch != null) {
                            parsedBatches += parsedBatch
                        }
                        val missingIds = chunk.filter { it !in batchResult.loadedIds }
                        if (missingIds.isNotEmpty()) {
                            if (chunk.size == 1) {
                                missingSingleFolder = true
                            } else {
                                retryIds.addAll(missingIds)
                            }
                        }
                    }
                    if (missingSingleFolder) {
                        throw java.io.IOException("Inventory service did not return the requested folder.")
                    }
                    if (retryIds.isNotEmpty()) {
                        val retryResults = coroutineScope {
                            retryIds.map { missingId ->
                                async {
                                    semaphore.withPermit {
                                        val retryCap = folderFetchCap(isLibrary) ?: cap
                                        missingId to fetchAndParseInventoryFolderBatch(
                                            cap = retryCap,
                                            requestedIds = listOf(missingId),
                                            throwOnSingleBadFolder = true,
                                            isLibrary = isLibrary,
                                        )
                                    }
                                }
                            }.awaitAll()
                        }
                        var anyStillMissing = false
                        for ((missingId, resultPair) in retryResults) {
                            val (retryResult, parsedBatch) = resultPair
                            if (parsedBatch != null) {
                                parsedBatches += parsedBatch
                            }
                            if (missingId !in retryResult.loadedIds) {
                                anyStillMissing = true
                            }
                        }
                        if (anyStillMissing) {
                            throw java.io.IOException("Inventory service did not return the requested folder.")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (parsedBatches.isNotEmpty()) {
                    val _ = applyFetchedInventoryFolderBatches(parsedBatches)
                }
                throw t
            }
            if (parsedBatches.isNotEmpty()) {
                val _ = applyFetchedInventoryFolderBatches(parsedBatches)
            }
        }
    }

    /**
     * Fetch one or more inventory folders through `FetchInventoryDescendents2` in bounded batches,
     * coordinating with [inFlightFolderFetches] so concurrent manual folder opens and background
     * crawl batches do not duplicate network requests for the same folder.
     * When [requireAllRequested] is true, retries omitted folders individually and throws if any
     * requested folder is still missing; when false, performs a best-effort batch fetch without
     * failing on omitted folders and returns the loaded and reported bad folder IDs.
     */
    suspend fun fetchInventoryFoldersBatch(
        folderIds: List<UUID>,
        requireAllRequested: Boolean = false,
    ): ViewerSession.InventoryBatchFetchResult {
        return with(session) {
            val uniqueIds = folderIds.distinct()
            if (uniqueIds.isEmpty()) return ViewerSession.InventoryBatchFetchResult()
            requireConnected()

            val ownedDeferreds = LinkedHashMap<UUID, CompletableDeferred<Unit>>()
            val awaitedExisting = LinkedHashMap<UUID, CompletableDeferred<Unit>>()
            for (folderId in uniqueIds) {
                val deferred = CompletableDeferred<Unit>()
                val existing = inFlightFolderFetches.putIfAbsent(folderId, deferred)
                if (existing != null) {
                    awaitedExisting[folderId] = existing
                } else {
                    ownedDeferreds[folderId] = deferred
                }
            }

            val loadedIds = LinkedHashSet<UUID>()
            val badFolderIds = LinkedHashSet<UUID>()
            val toFetch = ownedDeferreds.keys.toList()
            if (toFetch.isNotEmpty()) {
                try {
                    if (requireAllRequested) {
                        fetchInventoryFolders(toFetch)
                        loadedIds.addAll(toFetch)
                    } else {
                        val inv = _inventory.value
                        val (libraryIds, personalIds) = toFetch.partition { inv.isLibraryFolder(it) }
                        val parsedBatches = ArrayList<ParsedFolderBatch>()
                        try {
                            val semaphore = Semaphore(INVENTORY_FETCH_CONCURRENCY)
                            for ((isLibrary, groupIds) in listOf(false to personalIds, true to libraryIds)) {
                                if (groupIds.isEmpty()) continue
                                if (folderFetchCap(isLibrary) == null) {
                                    awaitCapabilitiesIfPending()
                                }
                                val cap = folderFetchCap(isLibrary)
                                if (cap == null) {
                                    if (!_gridCapabilityProfile.value.supportsUdpInventoryFolderFetch) {
                                        throw InventoryFetchException(
                                            message = missingInventoryFetchCapMessage(isLibrary),
                                            statusCode = null,
                                            retryable = false,
                                        )
                                    }
                                    for (folderId in groupIds) {
                                        fetchInventoryFolderViaUdp(folderId)
                                        loadedIds += folderId
                                    }
                                } else {
                                    val chunks = groupIds.chunked(INVENTORY_FETCH_BATCH_SIZE)
                                    val chunkResults = coroutineScope {
                                        chunks.map { chunk ->
                                            async {
                                                semaphore.withPermit {
                                                    val chunkCap = folderFetchCap(isLibrary) ?: cap
                                                    fetchAndParseInventoryFolderBatch(
                                                        cap = chunkCap,
                                                        requestedIds = chunk,
                                                        throwOnSingleBadFolder = false,
                                                        isLibrary = isLibrary,
                                                    )
                                                }
                                            }
                                        }.awaitAll()
                                    }
                                    for ((chunkResult, parsedBatch) in chunkResults) {
                                        loadedIds.addAll(chunkResult.loadedIds)
                                        badFolderIds.addAll(chunkResult.badFolderIds)
                                        if (parsedBatch != null) {
                                            parsedBatches += parsedBatch
                                        }
                                    }
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            if (parsedBatches.isNotEmpty()) {
                                val _ = applyFetchedInventoryFolderBatches(parsedBatches)
                            }
                            throw t
                        }
                        if (parsedBatches.isNotEmpty()) {
                            val _ = applyFetchedInventoryFolderBatches(parsedBatches)
                        }
                    }
                    for (deferred in ownedDeferreds.values) {
                        deferred.complete(Unit)
                    }
                } catch (t: Throwable) {
                    for (deferred in ownedDeferreds.values) {
                        deferred.completeExceptionally(t)
                    }
                    throw t
                } finally {
                    for ((folderId, deferred) in ownedDeferreds) {
                        inFlightFolderFetches.remove(folderId, deferred)
                    }
                }
            }

            for ((folderId, existing) in awaitedExisting) {
                try {
                    existing.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    if (requireAllRequested) throw t
                }
                if (folderId in _inventory.value.loaded) {
                    loadedIds += folderId
                } else if (requireAllRequested) {
                    fetchInventoryFolder(folderId)
                    loadedIds += folderId
                }
            }

            return ViewerSession.InventoryBatchFetchResult(
                loadedIds = loadedIds,
                badFolderIds = badFolderIds,
            )
        }
    }

    /**
     * Iteratively fetch every unloaded folder in the subtrees rooted at [folderIds] using
     * deduplicated [fetchInventoryFoldersBatch] calls until no known descendant folder remains
     * unloaded. Temporarily pins all discovered subtree folders against LRU eviction for the
     * duration of the prefetch, tracks visited folder IDs to avoid re-fetching, enforces a
     * deterministic upper bound of [MAX_SUBTREE_PREFETCH_ITERATIONS] iterations, and releases
     * temporary pins with a cleanup eviction pass on exit.
     */
    suspend fun fetchInventorySubtreesAsync(folderIds: Collection<UUID>) {
        with(session) {
            val roots = folderIds.distinct()
            if (roots.isEmpty()) return
            requireConnected()
            val scopePins = LinkedHashSet<UUID>()
            try {
                fetchInventorySubtreesInternal(roots, scopePins)
            } finally {
                releaseSubtreePrefetchPinsAndEvict(scopePins)
            }
        }
    }

    suspend fun fetchInventorySubtreesInternal(
        roots: List<UUID>,
        scopePins: MutableSet<UUID>,
    ) {
        with(session) {
            val visited = LinkedHashSet<UUID>()
            var iterations = 0
            while (true) {
                val (unloaded, previouslyVisitedStillUnloaded) = synchronized(inventoryLock) {
                    val state = _inventory.value
                    val discovered = LinkedHashSet<UUID>()
                    val toFetch = LinkedHashSet<UUID>()
                    val stalled = LinkedHashSet<UUID>()
                    for (rootId in roots) {
                        if (rootId !in state.folders) continue
                        for (fid in state.subtreeFolderIds(rootId)) {
                            val _ = discovered.add(fid)
                            if (fid !in state.loaded) {
                                if (fid in visited) {
                                    val _ = stalled.add(fid)
                                } else {
                                    val _ = toFetch.add(fid)
                                }
                            }
                        }
                    }
                    pinSubtreeFoldersForPrefetchLocked(scopePins, discovered)
                    toFetch to stalled
                }
                if (previouslyVisitedStillUnloaded.isNotEmpty()) {
                    throw java.io.IOException(
                        "Subtree prefetch stalled: ${previouslyVisitedStillUnloaded.size} previously fetched folder(s) were evicted or left unloaded.",
                    )
                }
                if (unloaded.isEmpty()) return
                if (iterations >= MAX_SUBTREE_PREFETCH_ITERATIONS) {
                    throw java.io.IOException(
                        "Subtree prefetch exceeded maximum of $MAX_SUBTREE_PREFETCH_ITERATIONS iterations with ${unloaded.size} folder(s) still unloaded.",
                    )
                }
                iterations++
                val batch = unloaded.toList()
                val _ = visited.addAll(batch)
                val _ = fetchInventoryFoldersBatch(batch, requireAllRequested = true)
                val afterState = _inventory.value
                val stillUnloaded = batch.filter { it !in afterState.loaded }
                if (stillUnloaded.isNotEmpty()) {
                    throw java.io.IOException(
                        "Could not load all subfolders (${stillUnloaded.size} remaining).",
                    )
                }
            }
        }
    }

    /** Convenience overload of [fetchInventorySubtreesAsync] for a single folder subtree. */
    suspend fun fetchInventorySubtreeAsync(folderId: UUID) {
        with(session) {
            fetchInventorySubtreesAsync(listOf(folderId))
        }
    }

    private data class ParsedFolderBatch(
        val folderUpdates: List<InventoryFolder>,
        val newItems: Map<UUID, List<InventoryItem>>,
        val fetchedFolderVersions: Map<UUID, Int> = emptyMap(),
        val childCategoriesWithVersion: Set<UUID> = emptySet(),
        val childCategoriesWithThumbnail: Set<UUID> = emptySet(),
        val fetchedFolderMeta: Map<UUID, FetchedFolderMeta> = emptyMap(),
        val skippedRecords: Int = 0,
        val refreshedParents: Set<UUID> = newItems.keys,
    )

    private data class ApplyFolderBatchResult(
        val addedFolders: List<InventoryFolder>,
        val skeletonStructureChanged: Boolean,
        val evictedFolderCount: Int = 0,
    )

    private data class CrawlQueueEntry(
        val id: UUID,
        val priority: Int,
        val name: String,
    )

    private val itemNameCaseInsensitiveComparator: Comparator<InventoryItem> =
        Comparator { a, b -> String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name) }

    private val crawlQueueComparator: Comparator<CrawlQueueEntry> =
        Comparator { a, b ->
            val byPriority = a.priority.compareTo(b.priority)
            if (byPriority != 0) byPriority else String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name)
        }

    private suspend fun fetchAndParseInventoryFolderBatch(
        cap: String,
        requestedIds: List<UUID>,
        throwOnSingleBadFolder: Boolean = false,
        isLibrary: Boolean = false,
        allowCapRefreshRetry: Boolean = true,
    ): Pair<ViewerSession.InventoryBatchFetchResult, ParsedFolderBatch?> {
        return with(session) {
            val inv = _inventory.value
            val folderRequests = requestedIds.map { folderId ->
                mapOf(
                    "folder_id" to folderId,
                    "owner_id" to folderOwnerId(folderId, inv),
                    "fetch_folders" to true,
                    "fetch_items" to true,
                    "sort_order" to 1,
                )
            }
            val request = Llsd.toXml(mapOf("folders" to folderRequests))
            val fallbackPersonalCap = if (isLibrary) {
                _capabilities.value["FetchInventoryDescendents2"]?.takeIf { it.isNotBlank() && it != cap }
            } else {
                null
            }
            val maxAttempts = inventoryHttpFetchMaxAttempts.coerceAtLeast(1)
            val baseDelayMs = inventoryHttpFetchRetryBaseDelayMs.coerceAtLeast(0L)
            var lastHttpResponse: HttpResponse? = null
            var lastIoError: java.io.IOException? = null
            var lastRetryable = true

            for (attempt in 1..maxAttempts) {
                lastHttpResponse = null
                lastIoError = null
                val responseAttempt = try {
                    http.post(cap, request.toByteArray(), "application/llsd+xml", mapOf("Accept" to "application/llsd+xml"), 60_000)
                } catch (e: java.io.IOException) {
                    lastIoError = e
                    lastRetryable = if (e is HttpStatusException) !e.isPermanentClientError else true
                    if (attempt < maxAttempts && lastRetryable) {
                        if (baseDelayMs > 0L) {
                            val backoffMs = (baseDelayMs * (1L shl (attempt - 1).coerceAtMost(3))).coerceAtMost(1_000L)
                            delay(backoffMs)
                        }
                        continue
                    }
                    break
                }
                lastHttpResponse = responseAttempt
                if (responseAttempt.ok) {
                    break
                }
                lastRetryable = isRetryableInventoryHttpStatus(responseAttempt.status)
                if (attempt < maxAttempts && lastRetryable) {
                    if (baseDelayMs > 0L) {
                        val backoffMs = (baseDelayMs * (1L shl (attempt - 1).coerceAtMost(3))).coerceAtMost(1_000L)
                        delay(backoffMs)
                    }
                    continue
                }
                break
            }

            val r = lastHttpResponse
            if (r == null || !r.ok) {
                if (fallbackPersonalCap != null) {
                    return fetchAndParseInventoryFolderBatch(
                        cap = fallbackPersonalCap,
                        requestedIds = requestedIds,
                        throwOnSingleBadFolder = throwOnSingleBadFolder,
                        isLibrary = false,
                        allowCapRefreshRetry = allowCapRefreshRetry,
                    )
                }
                if (allowCapRefreshRetry) {
                    awaitCapabilitiesIfPending()
                    val refreshedCap = folderFetchCap(isLibrary)
                    if (refreshedCap != null && refreshedCap != cap) {
                        return fetchAndParseInventoryFolderBatch(
                            cap = refreshedCap,
                            requestedIds = requestedIds,
                            throwOnSingleBadFolder = throwOnSingleBadFolder,
                            isLibrary = isLibrary,
                            allowCapRefreshRetry = false,
                        )
                    }
                }
                if (_gridCapabilityProfile.value.supportsUdpInventoryFolderFetch) {
                    for (folderId in requestedIds) {
                        fetchInventoryFolderViaUdp(folderId)
                    }
                    return ViewerSession.InventoryBatchFetchResult(loadedIds = requestedIds.toSet()) to null
                }
                val capName = if (isLibrary) "FetchLibDescendents2" else "FetchInventoryDescendents2"
                if (lastIoError != null) {
                    val statusCode = (lastIoError as? HttpStatusException)?.status
                    val detail = lastIoError.message?.takeIf { it.isNotBlank() } ?: lastIoError::class.java.simpleName
                    val message = if (statusCode != null) {
                        "$capName failed with HTTP $statusCode: $detail"
                    } else {
                        "$capName network error: $detail"
                    }
                    throw InventoryFetchException(
                        message = message,
                        statusCode = statusCode,
                        retryable = lastRetryable,
                        cause = lastIoError,
                    )
                }
                val statusCode = r?.status
                throw InventoryFetchException(
                    message = if (statusCode != null) {
                        "$capName failed with HTTP $statusCode"
                    } else {
                        "$capName failed"
                    },
                    statusCode = statusCode,
                    retryable = lastRetryable,
                )
            }
            val response = try {
                Llsd.parseXml(r.body).asLlsdMap()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw java.io.IOException("Inventory service returned an invalid response.", e)
            } ?: throw java.io.IOException("Inventory service returned an invalid response.")
            val badFolderErrors = LinkedHashMap<UUID, String>()
            val badFoldersRaw = response["bad_folders"].asLlsdList().orEmpty()
            for (entry in badFoldersRaw) {
                val bm = entry.asLlsdMap()
                val badId = if (bm != null) parseLlsdUuid(bm["folder_id"]) else parseLlsdUuid(entry)
                if (badId != null) {
                    badFolderErrors[badId] = bm?.get("error")?.toString()?.takeIf { it.isNotBlank() } ?: "bad folder"
                }
            }
            if (badFoldersRaw.isNotEmpty()) {
                errorRecoveryManager?.logTelemetry(
                    "inventory",
                    "INVENTORY_BAD_FOLDERS",
                    "FetchInventoryDescendents2 reported ${badFoldersRaw.size} bad folder(s): ${badFolderErrors.entries.joinToString { "${it.key}=${it.value}" }}",
                )
            }
            val folderRecords = response["folders"].asLlsdList()
                ?: run {
                    val badReason = requestedIds.firstNotNullOfOrNull { badFolderErrors[it] }
                    if (badReason != null) {
                        throw java.io.IOException("Inventory service reported bad folder: $badReason")
                    } else {
                        throw java.io.IOException("Inventory service returned no folder list.")
                    }
                }
            val folderUpdates = ArrayList<InventoryFolder>()
            val folderVersions = HashMap<UUID, Int>()
            val childCategoriesWithVersion = HashSet<UUID>()
            val childCategoriesWithThumbnail = HashSet<UUID>()
            val newItems = HashMap<UUID, List<InventoryItem>>()
            val fetchedFolderMeta = HashMap<UUID, FetchedFolderMeta>()
            // One malformed record must not kill the whole fetch (2.0.36 fatal, fingerprint
            // 5f65089e…: a single item without an ID threw out of the folder load). Classify every
            // non-standard record as benign, repaired, or dropped so known-benign shapes (self-echo,
            // root records, empty nil placeholders) do not trigger false-alarm skips, real records
            // with nil/stale parents are repaired into the inventory model, and genuine drops emit
            // a privacy-safe breakdown by reason/record type.
            val dispositionCounts = java.util.EnumMap<RecordDisposition, Int>(RecordDisposition::class.java)
            fun recordDisposition(disposition: RecordDisposition) {
                dispositionCounts[disposition] = (dispositionCounts[disposition] ?: 0) + 1
            }
            val batchFolderIds = HashSet<UUID>(folderRecords.size)
            for (record in folderRecords) {
                val candidateId = record.asLlsdMap()?.let { firstNonNilLlsdUuid(it, "folder_id", "category_id", "id") }
                if (candidateId != null && candidateId !in badFolderErrors) {
                    val _ = batchFolderIds.add(candidateId)
                }
            }
            val rootFolderIds = setOfNotNull(inv.rootId, inv.libraryRootId)
            for (record in folderRecords) {
                val fm = record.asLlsdMap()
                if (fm == null) {
                    recordDisposition(RecordDisposition.DROPPED_FOLDER_NOT_MAP)
                    continue
                }
                val fid = firstNonNilLlsdUuid(fm, "folder_id", "category_id", "id")
                if (fid == null) {
                    val rawId = firstPresentLlsdUuid(fm, "folder_id", "category_id", "id")
                    val hasChildRecords = fm["categories"].asLlsdList().orEmpty().isNotEmpty() ||
                        fm["items"].asLlsdList().orEmpty().isNotEmpty()
                    when {
                        rawId == Llsd.NIL_UUID && !hasChildRecords ->
                            recordDisposition(RecordDisposition.BENIGN_FOLDER_NIL_PLACEHOLDER)

                        rawId == Llsd.NIL_UUID ->
                            recordDisposition(RecordDisposition.DROPPED_FOLDER_NIL_ID)

                        else ->
                            recordDisposition(RecordDisposition.DROPPED_FOLDER_MISSING_ID)
                    }
                    continue
                }
                if (fid in badFolderErrors) continue
                (fm["version"] as? Number)?.toInt()?.let { ver ->
                    folderVersions[fid] = ver
                }
                val categories = fm["categories"].asLlsdList().orEmpty()
                val items = fm["items"].asLlsdList().orEmpty()
                var validCategoriesForFid = 0
                for (category in categories) {
                    val cm = category.asLlsdMap()
                    if (cm == null) {
                        recordDisposition(RecordDisposition.DROPPED_CATEGORY_NOT_MAP)
                        continue
                    }
                    val categoryId = firstNonNilLlsdUuid(cm, "category_id", "folder_id", "id")
                    if (categoryId == null) {
                        val rawId = firstPresentLlsdUuid(cm, "category_id", "folder_id", "id")
                        val hasName = cm["name"]?.toString()?.isNotBlank() == true
                        when {
                            rawId == Llsd.NIL_UUID && !hasName ->
                                recordDisposition(RecordDisposition.BENIGN_CATEGORY_NIL_PLACEHOLDER)

                            rawId == Llsd.NIL_UUID ->
                                recordDisposition(RecordDisposition.DROPPED_CATEGORY_NIL_ID)

                            else ->
                                recordDisposition(RecordDisposition.DROPPED_CATEGORY_MISSING_ID)
                        }
                        continue
                    }
                    if (categoryId == fid) {
                        recordDisposition(RecordDisposition.BENIGN_CATEGORY_SELF_ECHO)
                        continue
                    }
                    val rawParentId = parseLlsdUuid(cm["parent_id"])
                    if (categoryId in rootFolderIds && (rawParentId == null || rawParentId == Llsd.NIL_UUID)) {
                        recordDisposition(RecordDisposition.BENIGN_CATEGORY_ROOT_RECORD)
                        continue
                    }
                    val categoryParentId: UUID = when {
                        rawParentId == null -> fid

                        rawParentId == Llsd.NIL_UUID -> {
                            recordDisposition(RecordDisposition.REPAIRED_CATEGORY_NIL_PARENT)
                            fid
                        }

                        rawParentId == fid -> fid

                        rawParentId == categoryId -> {
                            recordDisposition(RecordDisposition.REPAIRED_CATEGORY_SELF_PARENT)
                            fid
                        }

                        rawParentId in inv.folders || rawParentId in batchFolderIds -> {
                            recordDisposition(RecordDisposition.REPAIRED_CATEGORY_KNOWN_PARENT)
                            rawParentId
                        }

                        else -> {
                            recordDisposition(RecordDisposition.REPAIRED_CATEGORY_UNKNOWN_PARENT)
                            fid
                        }
                    }
                    val typeValue = if ("type_default" in cm) cm["type_default"] else cm["preferred_type"]
                    val childVersion = (cm["version"] as? Number)?.toInt()
                    if (childVersion != null) {
                        childCategoriesWithVersion += categoryId
                    }
                    if ("thumbnail" in cm) {
                        childCategoriesWithThumbnail += categoryId
                    }
                    folderUpdates += InventoryFolder(
                        id = categoryId,
                        parentId = categoryParentId,
                        name = cm["name"]?.toString() ?: "",
                        typeDefault = parseInventoryType(typeValue, ::inventoryAssetType),
                        version = childVersion ?: 0,
                        descendents = (cm["descendents"] as? Number)?.toInt() ?: -1,
                        thumbnailId = app.linkpoint.core.inventory.parseLlsdThumbnailId(cm["thumbnail"]),
                    )
                    if (categoryParentId == fid) {
                        validCategoriesForFid++
                    }
                }
                val parsedItems = items.mapNotNull { item ->
                    val im = item.asLlsdMap()
                    if (im == null) {
                        recordDisposition(RecordDisposition.DROPPED_ITEM_NOT_MAP)
                        return@mapNotNull null
                    }
                    val itemId = firstNonNilLlsdUuid(im, "item_id", "id")
                    if (itemId == null) {
                        val rawId = firstPresentLlsdUuid(im, "item_id", "id")
                        val hasName = im["name"]?.toString()?.isNotBlank() == true
                        val hasAsset = inventoryAssetId(im) != null
                        when {
                            rawId == Llsd.NIL_UUID && !hasName && !hasAsset ->
                                recordDisposition(RecordDisposition.BENIGN_ITEM_NIL_PLACEHOLDER)

                            rawId == Llsd.NIL_UUID ->
                                recordDisposition(RecordDisposition.DROPPED_ITEM_NIL_ID)

                            else ->
                                recordDisposition(RecordDisposition.DROPPED_ITEM_MISSING_ID)
                        }
                        return@mapNotNull null
                    }
                    val rawParentId = parseLlsdUuid(im["parent_id"])
                    val parsed = parseLlsdInventoryItem(im, requiredParentId = fid)
                    if (parsed == null) {
                        if (rawParentId != null && (rawParentId in inv.folders || rawParentId in batchFolderIds)) {
                            recordDisposition(RecordDisposition.BENIGN_ITEM_OTHER_KNOWN_PARENT)
                        } else {
                            recordDisposition(RecordDisposition.DROPPED_ITEM_PARENT_MISMATCH)
                        }
                        return@mapNotNull null
                    }
                    if (rawParentId == Llsd.NIL_UUID) {
                        recordDisposition(RecordDisposition.REPAIRED_ITEM_NIL_PARENT)
                    }
                    parsed
                }.sortedWith(itemNameCaseInsensitiveComparator)
                newItems[fid] = parsedItems
                fetchedFolderMeta[fid] = FetchedFolderMeta(
                    version = (fm["version"] as? Number)?.toInt(),
                    descendents = (fm["descendents"] as? Number)?.toInt(),
                    returnedCount = validCategoriesForFid + parsedItems.size,
                    hasThumbnail = "thumbnail" in fm,
                    thumbnailId = app.linkpoint.core.inventory.parseLlsdThumbnailId(fm["thumbnail"]),
                )
            }
            val droppedTotal = dispositionCounts.entries
                .filter { it.key.severity == DispositionSeverity.DROPPED }
                .sumOf { it.value }
            val repairedTotal = dispositionCounts.entries
                .filter { it.key.severity == DispositionSeverity.REPAIRED }
                .sumOf { it.value }
            val benignTotal = dispositionCounts.entries
                .filter { it.key.severity == DispositionSeverity.BENIGN }
                .sumOf { it.value }
            fun formatBreakdown(severity: DispositionSeverity): String = dispositionCounts.entries
                .filter { it.key.severity == severity && it.value > 0 }
                .sortedBy { it.key.ordinal }
                .joinToString(", ") { "${it.key.key}=${it.value}" }
            fun buildDispositionDetails(): Map<String, Any?> = buildMap {
                put("dropped_total", droppedTotal)
                put("repaired_total", repairedTotal)
                put("benign_total", benignTotal)
                for ((disposition, count) in dispositionCounts.entries.sortedBy { it.key.ordinal }) {
                    if (count > 0) {
                        put("${disposition.severity.name.lowercase()}.${disposition.key}", count)
                    }
                }
            }
            if (droppedTotal > 0) {
                val parts = buildList {
                    add("dropped: ${formatBreakdown(DispositionSeverity.DROPPED)}")
                    if (repairedTotal > 0) add("repaired: $repairedTotal (${formatBreakdown(DispositionSeverity.REPAIRED)})")
                    if (benignTotal > 0) add("benign: $benignTotal (${formatBreakdown(DispositionSeverity.BENIGN)})")
                }
                errorRecoveryManager?.logTelemetry(
                    "inventory",
                    "INVENTORY_RECORD_SKIPPED",
                    "Skipped $droppedTotal malformed inventory record(s) [${parts.joinToString("; ")}]",
                    details = buildDispositionDetails(),
                )
            } else if (repairedTotal > 0) {
                val parts = buildList {
                    add("repaired: ${formatBreakdown(DispositionSeverity.REPAIRED)}")
                    if (benignTotal > 0) add("benign: $benignTotal (${formatBreakdown(DispositionSeverity.BENIGN)})")
                }
                errorRecoveryManager?.logTelemetry(
                    "inventory",
                    "INVENTORY_RECORD_REPAIRED",
                    "Repaired $repairedTotal inventory record(s) [${parts.joinToString("; ")}]",
                    details = buildDispositionDetails(),
                )
            }
            val skippedRecords = droppedTotal
            val returnedIds = newItems.keys.toSet()
            val badFolderIds = badFolderErrors.keys.toSet()
            if (requestedIds.none { it in returnedIds }) {
                if (throwOnSingleBadFolder && requestedIds.size == 1) {
                    val badReason = badFolderErrors[requestedIds[0]]
                    if (badReason != null) {
                        throw java.io.IOException("Inventory service reported bad folder: $badReason")
                    }
                }
                return ViewerSession.InventoryBatchFetchResult(loadedIds = emptySet(), badFolderIds = badFolderIds) to null
            }
            val parsedBatch = ParsedFolderBatch(
                folderUpdates = folderUpdates,
                newItems = newItems,
                fetchedFolderVersions = folderVersions,
                childCategoriesWithVersion = childCategoriesWithVersion,
                childCategoriesWithThumbnail = childCategoriesWithThumbnail,
                fetchedFolderMeta = fetchedFolderMeta,
                skippedRecords = skippedRecords,
                refreshedParents = returnedIds,
            )
            return ViewerSession.InventoryBatchFetchResult(loadedIds = returnedIds, badFolderIds = badFolderIds) to parsedBatch
        }
    }

    private suspend fun fetchInventoryFolderViaUdp(folderId: UUID) {
        with(session) {
            val activeCircuit = circuit ?: throw java.io.IOException("Not connected to simulator")
            val pending = PendingUdpFolderFetch()
            val existing = pendingUdpFolderFetches.putIfAbsent(folderId, pending)
            val activeFetch = existing ?: pending
            try {
                if (existing == null) {
                    activeCircuit.send(
                        Messages.fetchInventoryDescendents(
                            agentId = agentId,
                            sessionId = sessionId,
                            folderId = folderId,
                            ownerId = folderOwnerId(folderId),
                            sortOrder = 1,
                            fetchFolders = true,
                            fetchItems = true,
                        ),
                    )
                }
                val udpResult = withTimeoutOrNull(udpFolderFetchTimeoutMs) { activeFetch.deferred.await() }
                    ?: throw java.io.IOException("Timed out waiting for UDP InventoryDescendents for folder $folderId")
                val validFolders = udpResult.folders.filter { it.parentId == folderId }
                val validItems = udpResult.items.filter { it.parentId == folderId }.sortedBy { it.name.lowercase() }
                val fetchedVersions = udpResult.version?.let { mapOf(folderId to it) } ?: emptyMap()
                val fetchedMeta = mapOf(
                    folderId to FetchedFolderMeta(
                        version = udpResult.version,
                        descendents = udpResult.descendents,
                        returnedCount = validFolders.size + validItems.size,
                    ),
                )
                applyFetchedInventoryFolders(
                    folderUpdates = validFolders,
                    newItems = mapOf(folderId to validItems),
                    fetchedFolderVersions = fetchedVersions,
                    fetchedFolderMeta = fetchedMeta,
                    refreshedParents = setOf(folderId),
                )
            } finally {
                if (existing == null) {
                    pendingUdpFolderFetches.remove(folderId, pending)
                }
            }
        }
    }

    internal fun applyFetchedInventoryBatchForTest(
        folderUpdates: List<InventoryFolder>,
        newItems: Map<UUID, List<InventoryItem>>,
        refreshedParents: Set<UUID> = newItems.keys,
    ) {
        with(session) {
            applyFetchedInventoryFolders(
                folderUpdates = folderUpdates,
                newItems = newItems,
                refreshedParents = refreshedParents,
            )
        }
    }

    private fun applyFetchedInventoryFolders(
        folderUpdates: List<InventoryFolder>,
        newItems: Map<UUID, List<InventoryItem>>,
        fetchedFolderVersions: Map<UUID, Int> = emptyMap(),
        childCategoriesWithVersion: Set<UUID> = emptySet(),
        fetchedFolderMeta: Map<UUID, FetchedFolderMeta> = emptyMap(),
        skippedRecords: Int = 0,
        refreshedParents: Set<UUID> = newItems.keys,
    ) {
        with(session) {
            val ignored = applyFetchedInventoryFolderBatches(
                listOf(
                    ParsedFolderBatch(
                        folderUpdates = folderUpdates,
                        newItems = newItems,
                        fetchedFolderVersions = fetchedFolderVersions,
                        childCategoriesWithVersion = childCategoriesWithVersion,
                        fetchedFolderMeta = fetchedFolderMeta,
                        skippedRecords = skippedRecords,
                        refreshedParents = refreshedParents,
                    ),
                ),
            )
            if (ignored.skeletonStructureChanged) {
                // Skeleton version already updated under inventoryLock.
            }
        }
    }

    private fun applyFetchedInventoryFolderBatches(
        batches: List<ParsedFolderBatch>,
    ): ApplyFolderBatchResult {
        return with(session) {
            if (batches.isEmpty()) {
                return ApplyFolderBatchResult(addedFolders = emptyList(), skeletonStructureChanged = false)
            }
            val addedFolders = ArrayList<InventoryFolder>()
            var skeletonStructureChanged = false
            var evictedFolderCount = 0
            val allRefreshedParents = LinkedHashSet<UUID>()
            val allFetchedFolderVersions = HashMap<UUID, Int>()
            val allFolderUpdateIds = ArrayList<UUID>()
            val allNewItemIds = ArrayList<UUID>()

            updateInventoryState(folderIndexMaintained = true) { st, index ->
                ensureFolderChildrenIndexLocked(st.folders)

                val mergedFolders = LinkedHashMap<UUID, InventoryFolder>()
                val returnedChildren = HashMap<UUID, HashSet<UUID>>()
                val combinedNewItems = LinkedHashMap<UUID, List<InventoryItem>>()
                val combinedMeta = HashMap<UUID, FetchedFolderMeta>()
                val removedFolders = LinkedHashSet<UUID>()

                for (batch in batches) {
                    allRefreshedParents.addAll(batch.refreshedParents)
                    allFetchedFolderVersions.putAll(batch.fetchedFolderVersions)
                    combinedMeta.putAll(batch.fetchedFolderMeta)
                    for ((fid, list) in batch.newItems) {
                        combinedNewItems[fid] = list
                    }
                    for (fetched in batch.folderUpdates) {
                        val prior = mergedFolders[fetched.id] ?: st.folders[fetched.id]
                        val effectiveType = if (fetched.typeDefault != -1) fetched.typeDefault else (prior?.typeDefault ?: -1)
                        val effectiveVersion = if (fetched.id in batch.childCategoriesWithVersion) fetched.version else (prior?.version ?: fetched.version)
                        val effectiveDescendents = if (fetched.descendents >= 0) fetched.descendents else (prior?.descendents ?: -1)
                        val effectiveThumbnailId = if (fetched.id in batch.childCategoriesWithThumbnail) {
                            fetched.thumbnailId
                        } else {
                            fetched.thumbnailId ?: prior?.thumbnailId
                        }
                        mergedFolders[fetched.id] = fetched.copy(
                            typeDefault = effectiveType,
                            version = effectiveVersion,
                            descendents = effectiveDescendents,
                            thumbnailId = effectiveThumbnailId,
                        )
                        allFolderUpdateIds.add(fetched.id)
                    }
                }

                // Apply parent-child updates from the final post-merge mergedFolders map before
                // pruning missing children so reparented folders are already detached from their
                // old parents and each folder maps to one authoritative post-merge parent.
                var skeletonChanged = false
                for ((fid, updatedFolder) in mergedFolders) {
                    val prior = st.folders[fid]
                    val oldParent = folderParentIndex[fid]
                    val newParent = updatedFolder.parentId?.takeIf { it != fid }
                    if (newParent != null) {
                        val _ = returnedChildren.getOrPut(newParent) { HashSet() }.add(fid)
                    }
                    if (oldParent != newParent) {
                        if (oldParent != null) {
                            val _ = folderChildrenIndex[oldParent]?.remove(fid)
                        }
                        if (newParent != null) {
                            folderParentIndex[fid] = newParent
                            val _ = folderChildrenIndex.getOrPut(newParent) { LinkedHashSet() }.add(fid)
                        } else {
                            val _ = folderParentIndex.remove(fid)
                        }
                    }
                    if (prior == null) {
                        val _ = addedFolders.add(updatedFolder)
                        skeletonChanged = true
                    } else if (
                        prior.parentId != updatedFolder.parentId ||
                        prior.name != updatedFolder.name ||
                        prior.typeDefault != updatedFolder.typeDefault
                    ) {
                        skeletonChanged = true
                        skeletonStructureChanged = true
                    }
                }

                // Resolve removed direct children and their subtrees using the updated session-owned
                // folderChildrenIndex instead of triggering InventoryState.childrenByParent rebuilds.
                for (batch in batches) {
                    if (batch.skippedRecords > 0) continue
                    for (parentId in batch.refreshedParents) {
                        val meta = batch.fetchedFolderMeta[parentId]
                        val expected = meta?.descendents
                        if (expected != null && expected >= 0 && meta.returnedCount < expected) continue
                        val existingChildren = folderChildrenIndex[parentId] ?: continue
                        val returnedSet = returnedChildren[parentId]
                        for (childId in existingChildren) {
                            if (childId in allRefreshedParents) continue
                            if (returnedSet == null || childId !in returnedSet) {
                                collectSubtreeFolderIdsLocked(childId, removedFolders, allRefreshedParents)
                            }
                        }
                    }
                }

                for (fid in removedFolders) {
                    st.items[fid]?.forEach { item ->
                        if (index[item.id] == fid) {
                            val _ = index.remove(item.id)
                        }
                    }
                    val _ = folderAccessOrder.remove(fid)
                    val oldParent = folderParentIndex.remove(fid)
                    if (oldParent != null) {
                        val _ = folderChildrenIndex[oldParent]?.remove(fid)
                    }
                    val _ = folderChildrenIndex.remove(fid)
                }
                for (fid in combinedNewItems.keys) {
                    st.items[fid]?.forEach { item ->
                        if (index[item.id] == fid) {
                            val _ = index.remove(item.id)
                        }
                    }
                }
                for ((fid, list) in combinedNewItems) {
                    for (item in list) {
                        index[item.id] = fid
                        val _ = allNewItemIds.add(item.id)
                    }
                }

                if (removedFolders.isNotEmpty()) {
                    skeletonChanged = true
                    skeletonStructureChanged = true
                }
                if (skeletonChanged) {
                    folderSkeletonVersion++
                }

                val needsFolderCopy = removedFolders.isNotEmpty() ||
                    mergedFolders.isNotEmpty() ||
                    combinedMeta.any { (fid, meta) ->
                        val existing = st.folders[fid] ?: return@any false
                        val nextVer = meta.version ?: allFetchedFolderVersions[fid] ?: existing.version
                        val nextDesc = meta.descendents ?: existing.descendents
                        val nextThumb = if (meta.hasThumbnail) meta.thumbnailId else existing.thumbnailId
                        nextVer != existing.version || nextDesc != existing.descendents || nextThumb != existing.thumbnailId
                    } ||
                    allFetchedFolderVersions.any { (fid, ver) ->
                        fid !in combinedMeta && st.folders[fid]?.let { it.version != ver } == true
                    }

                val nextFolders = if (!needsFolderCopy) {
                    st.folders
                } else {
                    LinkedHashMap<UUID, InventoryFolder>(st.folders.size + mergedFolders.size).apply {
                        putAll(st.folders)
                        for (fid in removedFolders) remove(fid)
                        putAll(mergedFolders)
                        // Persist version and descendents metadata reported on the fetched parent folder record(s).
                        for ((fid, meta) in combinedMeta) {
                            val existing = this[fid] ?: continue
                            val nextVer = meta.version ?: allFetchedFolderVersions[fid] ?: existing.version
                            val nextDesc = meta.descendents ?: existing.descendents
                            val nextThumb = if (meta.hasThumbnail) meta.thumbnailId else existing.thumbnailId
                            if (nextVer != existing.version || nextDesc != existing.descendents || nextThumb != existing.thumbnailId) {
                                this[fid] = existing.copy(
                                    version = nextVer,
                                    descendents = nextDesc,
                                    thumbnailId = nextThumb,
                                )
                            }
                        }
                        for ((fid, ver) in allFetchedFolderVersions) {
                            if (fid in combinedMeta) continue
                            this[fid]?.let { existing ->
                                if (existing.version != ver) {
                                    this[fid] = existing.copy(version = ver)
                                }
                            }
                        }
                    }
                }

                val nextItems = if (removedFolders.isEmpty() && combinedNewItems.isEmpty()) {
                    st.items
                } else {
                    LinkedHashMap<UUID, List<InventoryItem>>(st.items.size + combinedNewItems.size).apply {
                        putAll(st.items)
                        for (fid in removedFolders) remove(fid)
                        putAll(combinedNewItems)
                    }
                }

                val nextLoaded = if (removedFolders.isEmpty() && allRefreshedParents.all { it in st.loaded }) {
                    st.loaded
                } else {
                    LinkedHashSet<UUID>(st.loaded.size + allRefreshedParents.size).apply {
                        addAll(st.loaded)
                        removeAll(removedFolders)
                        addAll(allRefreshedParents)
                    }
                }

                for (fid in allRefreshedParents) {
                    touchFolderAccessLocked(fid)
                }
                for (fid in combinedNewItems.keys) {
                    touchFolderAccessLocked(fid)
                }

                val updatedState = st.copyWithFolderItemsDelta(
                    folders = nextFolders,
                    items = nextItems,
                    loaded = nextLoaded,
                    removedFolderIds = removedFolders,
                    updatedFolders = combinedNewItems,
                )
                // Clear pending no-copy rez guards before publishing the refreshed folder state
                // so observers reacting to the reloaded folder can retry immediately without racing.
                clearPendingNoCopyRezzesForFolders(allRefreshedParents)
                if (index.size > inventoryMaxLoadedItems || nextLoaded.size > inventoryMaxLoadedFolders) {
                    val (evictedState, evicted) = evictColdFoldersLocked(
                        st = updatedState,
                        index = index,
                        targetMaxItems = inventoryMaxLoadedItems,
                        targetMaxFolders = inventoryMaxLoadedFolders,
                        extraProtectedIds = allRefreshedParents,
                    )
                    evictedFolderCount = evicted
                    evictedState
                } else {
                    updatedState
                }
            }
            val cofId = currentOutfitFolderId()
            if (cofId != null && cofId in allFetchedFolderVersions) {
                appearanceBakeCoordinator.markCofVersionFresh()
            }
            if (cofId != null && (cofId in allFetchedFolderVersions || cofId in allRefreshedParents)) {
                reconcileWornWearablesWithCof()
            }
            recordKnownInventoryIds(
                buildList(allRefreshedParents.size + allFetchedFolderVersions.size + allFolderUpdateIds.size + allNewItemIds.size) {
                    addAll(allRefreshedParents)
                    addAll(allFetchedFolderVersions.keys)
                    addAll(allFolderUpdateIds)
                    addAll(allNewItemIds)
                },
            )
            if (allFolderUpdateIds.isNotEmpty() || allNewItemIds.isNotEmpty()) {
                trashPendingDeclinedOffers(
                    candidateIds = buildList(allFolderUpdateIds.size + allNewItemIds.size) {
                        addAll(allFolderUpdateIds)
                        addAll(allNewItemIds)
                    },
                    fromFetchedInventory = true,
                )
            }
            return ApplyFolderBatchResult(
                addedFolders = addedFolders,
                skeletonStructureChanged = skeletonStructureChanged,
                evictedFolderCount = evictedFolderCount,
            )
        }
    }

    fun startInventoryCrawl(
        batchSize: Int = 8,
        maxConcurrentBatches: Int = 2,
        batchDelayMs: Long = 50L,
        essentialOnly: Boolean? = null,
    ) {
        with(session) {
            if (_state.value != ConnectionState.CONNECTED) return
            if (_capabilities.value["FetchInventoryDescendents2"].isNullOrBlank()) return
            if (inventoryCrawlJob?.isActive == true) return
            val effectiveBatchSize = batchSize.coerceIn(1, 8)
            val effectiveConcurrency = maxConcurrentBatches.coerceIn(1, 2)
            val waveLimit = effectiveBatchSize * effectiveConcurrency
            inventoryCrawlJob = scope.launch {
                val attemptCounts = HashMap<UUID, Int>()
                val badFolders = HashSet<UUID>()
                val queued = HashSet<UUID>()
                val queue = PriorityQueue<CrawlQueueEntry>(64, crawlQueueComparator)
                var observedSkeletonVersion = Long.MIN_VALUE
                var observedEssentialOnly: Boolean? = null

                fun resolveEssentialOnly(): Boolean = essentialOnly ?: !tierDefaults.inventoryAutoCrawlAllFolders

                fun hasReachedCrawlCeiling(snapshot: InventoryState): Boolean = currentIndexedItemCount(snapshot) >= inventoryMaxLoadedItems ||
                    snapshot.loaded.size >= inventoryMaxLoadedFolders

                fun isEligibleForCrawl(snapshot: InventoryState, folderId: UUID): Boolean {
                    if (snapshot.isLibraryFolder(folderId)) return false
                    if (folderId in snapshot.loaded || folderId in badFolders) return false
                    if ((attemptCounts[folderId] ?: 0) >= MAX_INVENTORY_CRAWL_ATTEMPTS) return false
                    val folder = snapshot.folders[folderId] ?: return false
                    if (resolveEssentialOnly() && !isEssentialPinnedFolder(folder)) return false
                    return true
                }

                fun crawlPriority(snapshot: InventoryState, folder: InventoryFolder): Int = when {
                    folder.typeDefault == FT_INBOX -> 0

                    // Received Items (Inbox) first
                    folder.typeDefault == FT_CURRENT_OUTFIT -> 1

                    // Current Outfit (Worn) second
                    snapshot.isFolderInTrash(folder.id) || folder.typeDefault == 14 -> 3

                    // Trash last
                    else -> 2
                }

                fun rebuildQueueFromSnapshot(snapshot: InventoryState) {
                    queue.clear()
                    queued.clear()
                    for (folder in snapshot.folders.values) {
                        if (isEligibleForCrawl(snapshot, folder.id)) {
                            queued.add(folder.id)
                            queue.add(CrawlQueueEntry(folder.id, crawlPriority(snapshot, folder), folder.name))
                        }
                    }
                }

                try {
                    while (isActive && _state.value == ConnectionState.CONNECTED) {
                        val snapshot = _inventory.value
                        if (hasReachedCrawlCeiling(snapshot)) break
                        val currentVersion = folderSkeletonVersion
                        val currentEssentialOnly = resolveEssentialOnly()
                        if (currentVersion != observedSkeletonVersion || currentEssentialOnly != observedEssentialOnly) {
                            rebuildQueueFromSnapshot(snapshot)
                            observedSkeletonVersion = currentVersion
                            observedEssentialOnly = currentEssentialOnly
                        }

                        val waveFolderIds = ArrayList<UUID>(waveLimit)
                        while (waveFolderIds.size < waveLimit && queue.isNotEmpty()) {
                            val next = queue.poll() ?: break
                            queued.remove(next.id)
                            if (!isEligibleForCrawl(snapshot, next.id) || next.id !in snapshot.folders) {
                                continue
                            }
                            waveFolderIds.add(next.id)
                        }

                        _inventoryCrawlProgress.value = InventoryCrawlProgress(
                            isCrawling = waveFolderIds.isNotEmpty(),
                            loadedFolders = snapshot.loadedPersonalFolderCount(),
                            totalFolders = snapshot.personalFolderCount(),
                            indexedItems = currentIndexedItemCount(snapshot),
                        )
                        if (waveFolderIds.isEmpty()) break

                        val cap = _capabilities.value["FetchInventoryDescendents2"]?.takeIf { it.isNotBlank() } ?: break
                        val ownedDeferreds = LinkedHashMap<UUID, CompletableDeferred<Unit>>()
                        val awaitedExisting = LinkedHashMap<UUID, CompletableDeferred<Unit>>()
                        for (folderId in waveFolderIds) {
                            val deferred = CompletableDeferred<Unit>()
                            val existing = inFlightFolderFetches.putIfAbsent(folderId, deferred)
                            if (existing != null) {
                                awaitedExisting[folderId] = existing
                            } else {
                                ownedDeferreds[folderId] = deferred
                            }
                        }

                        val toFetch = ownedDeferreds.keys.toList()
                        val waveBatches = toFetch.chunked(effectiveBatchSize)
                        var waveResults: List<Pair<List<UUID>, Pair<ViewerSession.InventoryBatchFetchResult, ParsedFolderBatch?>?>> = emptyList()
                        var waveTriggeredEviction = false
                        try {
                            waveResults = if (waveBatches.isEmpty()) {
                                emptyList()
                            } else {
                                coroutineScope {
                                    waveBatches.map { batch ->
                                        async {
                                            val fetched = try {
                                                fetchAndParseInventoryFolderBatch(
                                                    cap = cap,
                                                    requestedIds = batch,
                                                    throwOnSingleBadFolder = false,
                                                )
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                                // Best-effort background crawl: record failed attempt and continue.
                                                null
                                            }
                                            batch to fetched
                                        }
                                    }.awaitAll()
                                }
                            }

                            val parsedBatches = waveResults.mapNotNull { it.second?.second }
                            if (parsedBatches.isNotEmpty()) {
                                val applyResult = applyFetchedInventoryFolderBatches(parsedBatches)
                                waveTriggeredEviction = applyResult.evictedFolderCount > 0
                                val afterCommit = _inventory.value
                                if (!applyResult.skeletonStructureChanged) {
                                    // Only pure additions occurred during our own commit: enqueue newly discovered
                                    // subfolders incrementally in O(k log F) without rescanning the full tree.
                                    observedSkeletonVersion = folderSkeletonVersion
                                    for (added in applyResult.addedFolders) {
                                        if (isEligibleForCrawl(afterCommit, added.id) && queued.add(added.id)) {
                                            queue.add(CrawlQueueEntry(added.id, crawlPriority(afterCommit, added), added.name))
                                        }
                                    }
                                }
                            }
                            for (deferred in ownedDeferreds.values) {
                                deferred.complete(Unit)
                            }
                        } catch (t: Throwable) {
                            for (deferred in ownedDeferreds.values) {
                                deferred.completeExceptionally(t)
                            }
                            throw t
                        } finally {
                            for ((folderId, deferred) in ownedDeferreds) {
                                inFlightFolderFetches.remove(folderId, deferred)
                            }
                        }

                        for ((_, existing) in awaitedExisting) {
                            try {
                                existing.await()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Throwable) {
                                // Best-effort background crawl: retry on next wave if still unloaded.
                            }
                        }

                        val updated = _inventory.value
                        if (waveTriggeredEviction || hasReachedCrawlCeiling(updated)) {
                            break
                        }
                        for ((batch, fetched) in waveResults) {
                            val batchResult = fetched?.first
                            if (batchResult != null) {
                                badFolders.addAll(batchResult.badFolderIds)
                            }
                            for (folderId in batch) {
                                if (folderId in badFolders) continue
                                val loaded = folderId in updated.loaded || (batchResult != null && folderId in batchResult.loadedIds)
                                if (loaded) {
                                    attemptCounts.remove(folderId)
                                } else {
                                    val nextAttempts = (attemptCounts[folderId] ?: 0) + 1
                                    attemptCounts[folderId] = nextAttempts
                                    if (nextAttempts < MAX_INVENTORY_CRAWL_ATTEMPTS) {
                                        val folder = updated.folders[folderId]
                                        if (folder != null && queued.add(folderId)) {
                                            queue.add(CrawlQueueEntry(folderId, crawlPriority(updated, folder), folder.name))
                                        }
                                    }
                                }
                            }
                        }
                        for (folderId in awaitedExisting.keys) {
                            if (folderId in badFolders) continue
                            if (folderId in updated.loaded) {
                                attemptCounts.remove(folderId)
                            } else {
                                val nextAttempts = (attemptCounts[folderId] ?: 0) + 1
                                attemptCounts[folderId] = nextAttempts
                                if (nextAttempts < MAX_INVENTORY_CRAWL_ATTEMPTS) {
                                    val folder = updated.folders[folderId]
                                    if (folder != null && queued.add(folderId)) {
                                        queue.add(CrawlQueueEntry(folderId, crawlPriority(updated, folder), folder.name))
                                    }
                                }
                            }
                        }
                        _inventoryCrawlProgress.value = InventoryCrawlProgress(
                            isCrawling = true,
                            loadedFolders = updated.loadedPersonalFolderCount(),
                            totalFolders = updated.personalFolderCount(),
                            indexedItems = currentIndexedItemCount(updated),
                        )
                        if (batchDelayMs > 0L) delay(batchDelayMs)
                    }
                } finally {
                    val finalSnap = _inventory.value
                    _inventoryCrawlProgress.value = InventoryCrawlProgress(
                        isCrawling = false,
                        loadedFolders = finalSnap.loadedPersonalFolderCount(),
                        totalFolders = finalSnap.personalFolderCount(),
                        indexedItems = currentIndexedItemCount(finalSnap),
                    )
                }
            }
        }
    }

    /** Pause/cancel any active background inventory folder crawl. */
    fun stopInventoryCrawl() {
        with(session) {
            inventoryCrawlJob?.cancel()
            inventoryCrawlJob = null
            val snap = _inventory.value
            _inventoryCrawlProgress.value = InventoryCrawlProgress(
                isCrawling = false,
                loadedFolders = snap.loadedPersonalFolderCount(),
                totalFolders = snap.personalFolderCount(),
                indexedItems = currentIndexedItemCount(snap),
            )
        }
    }

    /**
     * Merge live simulator inventory updates (`UpdateCreateInventoryItem` Low 267 and
     * `BulkUpdateInventory` Low 281) into [_inventory] and broadcast an [InventoryDeliveryEvent].
     */
    internal fun mergeLiveInventoryUpdate(
        folders: List<InventoryFolder>,
        items: List<InventoryItem>,
        replaceItemIds: Set<UUID> = emptySet(),
    ) {
        with(session) {
            if (folders.isEmpty() && items.isEmpty()) return
            val touchedFolders = LinkedHashSet<UUID>()
            updateInventoryState { st, index ->
                val nextFolders = if (folders.isNotEmpty()) {
                    LinkedHashMap(st.folders).also { map ->
                        for (folder in folders) {
                            if (folder.id == Messages.NULL_UUID) continue
                            val prior = map[folder.id]
                            val effectiveType = if (folder.typeDefault != -1) folder.typeDefault else (prior?.typeDefault ?: -1)
                            val effectiveParent = folder.parentId ?: prior?.parentId
                            map[folder.id] = folder.copy(
                                parentId = effectiveParent,
                                name = folder.name.ifBlank { prior?.name ?: "" },
                                typeDefault = effectiveType,
                                version = if (folder.version != 0) folder.version else (prior?.version ?: 0),
                                descendents = if (folder.descendents >= 0) folder.descendents else (prior?.descendents ?: -1),
                            )
                            touchedFolders += folder.id
                            effectiveParent?.let { touchedFolders += it }
                        }
                    }
                } else {
                    st.folders
                }
                val mutableLists = HashMap<UUID, ArrayList<InventoryItem>>()
                val foldersToSort = LinkedHashSet<UUID>()
                if (replaceItemIds.isNotEmpty()) {
                    for (replaceId in replaceItemIds) {
                        val priorFolder = index.remove(replaceId) ?: continue
                        val prevList = mutableLists[priorFolder]
                            ?: st.items[priorFolder]?.let { ArrayList(it).also { copy -> mutableLists[priorFolder] = copy } }
                        if (prevList != null && prevList.removeAll { it.id == replaceId }) {
                            touchedFolders += priorFolder
                        }
                    }
                }
                for (raw in items) {
                    if (raw.id == Messages.NULL_UUID || raw.parentId == Messages.NULL_UUID) continue
                    val item = if (raw.crc32 != 0L) raw else raw.copy(crc32 = raw.computeCrc32())
                    // Remove from any previous folder if the item was moved, resolved in O(1) via itemParentIndex.
                    val priorFolder = index[item.id]
                    if (priorFolder != null && priorFolder != item.parentId) {
                        val prevList = mutableLists[priorFolder]
                            ?: st.items[priorFolder]?.let { ArrayList(it).also { copy -> mutableLists[priorFolder] = copy } }
                        prevList?.removeAll { it.id == item.id }
                    }
                    val destList = mutableLists.getOrPut(item.parentId) {
                        ArrayList(st.items[item.parentId].orEmpty())
                    }
                    if (priorFolder == item.parentId) {
                        val existingIdx = destList.indexOfFirst { it.id == item.id }
                        if (existingIdx >= 0) {
                            destList[existingIdx] = item
                        } else {
                            destList.add(item)
                        }
                    } else {
                        destList.add(item)
                    }
                    index[item.id] = item.parentId
                    foldersToSort += item.parentId
                    touchedFolders += item.parentId
                }
                val nextItems = if (mutableLists.isNotEmpty()) {
                    for (fid in foldersToSort) {
                        mutableLists[fid]?.sortBy { it.name.lowercase() }
                    }
                    LinkedHashMap<UUID, List<InventoryItem>>(st.items).apply {
                        putAll(mutableLists)
                    }
                } else {
                    st.items
                }
                st.copyWithFolderItemsDelta(
                    folders = nextFolders,
                    items = nextItems,
                    updatedFolders = mutableLists,
                )
            }
            _inventoryDeliveries.tryEmit(
                InventoryDeliveryEvent(
                    folderIds = touchedFolders,
                    folders = folders,
                    items = items,
                ),
            )
        }
    }

    private fun parseSaleType(raw: Any?): Int = when (raw) {
        is Number -> raw.toInt()

        is String -> when (raw.trim().lowercase()) {
            "not", "none", "0" -> 0
            "orig", "original", "1" -> 1
            "copy", "2" -> 2
            "cntn", "contents", "3" -> 3
            else -> raw.trim().toIntOrNull() ?: 0
        }

        else -> 0
    }

    private fun parseCreationDate(raw: Any?): Int = when (raw) {
        is Number -> raw.toInt()
        is Instant -> raw.epochSecond.toInt()
        is LlsdDate -> parseCreationDateString(raw.iso)
        is String -> parseCreationDateString(raw)
        else -> 0
    }

    private fun parseCreationDateString(raw: String): Int {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return 0
        val intValue = trimmed.toIntOrNull()
        if (intValue != null) return intValue
        val doubleValue = trimmed.toDoubleOrNull()
        if (doubleValue != null && doubleValue.isFinite()) return doubleValue.toLong().toInt()
        return runCatching { Instant.parse(trimmed).epochSecond.toInt() }.getOrDefault(0)
    }
}
