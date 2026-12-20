package app.linkpoint.core.inventory

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.model.InventoryItemPropertiesUpdate
import app.linkpoint.core.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicLong

open class AisHttpException(
    val statusCode: Int,
    message: String,
    cause: Throwable? = null,
    val headers: Map<String, String> = emptyMap(),
    val retryAfterMs: Long? = null,
) : Exception(message, cause) {
    /** Case-insensitive header lookup. */
    fun header(name: String): String? = headers[name]
        ?: headers[name.lowercase()]
        ?: headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

class AisCapabilityUnavailableException(
    statusCode: Int,
    message: String,
    cause: Throwable? = null,
    headers: Map<String, String> = emptyMap(),
) : AisHttpException(statusCode, message, cause, headers)

@Serializable
data class AisEmbeddedItem(
    val item_id: String? = null,
    val category_id: String? = null,
    val folder_id: String? = null,
    val id: String? = null,
    val asset_id: String? = null,
    val name: String? = null,
    val version: Int? = null,
)

@Serializable
data class AisEmbeddedLink(
    val item_id: String? = null,
    val id: String? = null,
    val target_id: String? = null,
    val linked_id: String? = null,
)

data class AisLinkRequest(
    val targetId: String,
    val assetType: Int = 24,
    val invType: Int = 18,
    val name: String,
    val description: String = "",
)

@Serializable
data class AisEmbeddedPayload(
    val items: List<AisEmbeddedItem>? = null,
    val links: List<AisEmbeddedLink>? = null,
    val categories: List<AisEmbeddedItem>? = null,
)

@Serializable
data class AisEmbeddedResponse(
    val _embedded: AisEmbeddedPayload? = null,
    val item_id: String? = null,
    val category_id: String? = null,
    val folder_id: String? = null,
    val id: String? = null,
    val version: Int? = null,
    val _updated_category_versions: Map<String, Int>? = null,
)

@Serializable
data class AisItemEmbeddedMap(
    val _embedded: Map<String, JsonElement>? = null,
)

/** Result of an inventory mutation carrying any AIS v3 folder version updates (`_categories_versions` / `_updated_category_versions`). */
data class AisMutationResult<T>(
    val value: T,
    val categoryVersions: Map<String, Int> = emptyMap(),
    val usedAis: Boolean = true,
) {
    /** Alias for [categoryVersions] matching AIS v3 `_updated_category_versions` terminology. */
    val updatedCategoryVersions: Map<String, Int>
        get() = categoryVersions
}

interface AisOperations {
    suspend fun copyCategory(
        folderId: String,
        targetFolderId: String,
    ): String

    suspend fun moveCategory(
        folderId: String,
        targetFolderId: String,
    ): String

    suspend fun createFolder(
        parentId: String,
        name: String,
        folderType: Int = -1,
    ): String

    suspend fun deleteFolder(folderId: String): Boolean

    suspend fun deleteItem(itemId: String): Boolean

    suspend fun postInventory(
        folderId: String,
        jsonPayload: String,
    ): String

    suspend fun renameFolder(
        folderId: String,
        newName: String,
    ): String = throw AisCapabilityUnavailableException(501, "renameFolder not implemented by ${this::class.simpleName}")

    suspend fun updateCategoryThumbnail(
        folderId: String,
        thumbnailId: UUID?,
    ): String = throw AisCapabilityUnavailableException(
        501,
        "updateCategoryThumbnail not implemented by ${this::class.simpleName}",
    )

    suspend fun updateCategoryThumbnailWithVersions(
        folderId: String,
        thumbnailId: UUID?,
    ): AisMutationResult<String> = AisMutationResult(
        value = updateCategoryThumbnail(folderId, thumbnailId),
        categoryVersions = emptyMap(),
        usedAis = true,
    )

    suspend fun renameItem(
        itemId: String,
        newName: String,
    ): String = throw AisCapabilityUnavailableException(501, "renameItem not implemented by ${this::class.simpleName}")

    suspend fun updateItemProperties(
        itemId: String,
        update: InventoryItemPropertiesUpdate,
    ): String = throw AisCapabilityUnavailableException(
        501,
        "updateItemProperties not implemented by ${this::class.simpleName}",
    )

    suspend fun updateItemPropertiesWithVersions(
        itemId: String,
        update: InventoryItemPropertiesUpdate,
    ): AisMutationResult<String> = AisMutationResult(
        value = updateItemProperties(itemId, update),
        categoryVersions = emptyMap(),
        usedAis = true,
    )

    suspend fun updateItemThumbnail(
        itemId: String,
        thumbnailId: UUID?,
    ): String = throw AisCapabilityUnavailableException(
        501,
        "updateItemThumbnail not implemented by ${this::class.simpleName}",
    )

    suspend fun updateItemThumbnailWithVersions(
        itemId: String,
        thumbnailId: UUID?,
    ): AisMutationResult<String> = AisMutationResult(
        value = updateItemThumbnail(itemId, thumbnailId),
        categoryVersions = emptyMap(),
        usedAis = true,
    )

    suspend fun moveItem(
        itemId: String,
        targetFolderId: String,
        newName: String = "",
    ): String = throw AisCapabilityUnavailableException(501, "moveItem not implemented by ${this::class.simpleName}")

    suspend fun copyItem(
        itemId: String,
        targetFolderId: String,
        newName: String = "",
    ): String? = throw AisCapabilityUnavailableException(501, "copyItem not implemented by ${this::class.simpleName}")

    suspend fun purgeFolder(folderId: String): Boolean = throw AisCapabilityUnavailableException(501, "purgeFolder not implemented by ${this::class.simpleName}")

    suspend fun createLink(
        folderId: String,
        targetId: String,
        assetType: Int = 24,
        invType: Int = 18,
        name: String,
        description: String = "",
    ): String? = throw AisCapabilityUnavailableException(501, "createLink not implemented by ${this::class.simpleName}")

    suspend fun createLinks(folderId: String, links: List<AisLinkRequest>): List<String?> = throw AisCapabilityUnavailableException(501, "createLinks not implemented by ${this::class.simpleName}")

    suspend fun createLinksWithVersions(
        folderId: String,
        links: List<AisLinkRequest>,
    ): AisMutationResult<List<String?>> = AisMutationResult(
        value = createLinks(folderId, links),
        categoryVersions = emptyMap(),
        usedAis = true,
    )

    suspend fun deleteItemWithVersions(itemId: String): AisMutationResult<Boolean> = AisMutationResult(value = deleteItem(itemId), categoryVersions = emptyMap(), usedAis = true)

    suspend fun getItem(itemId: String): String = throw AisCapabilityUnavailableException(501, "getItem not implemented by ${this::class.simpleName}")
    suspend fun createLinkWithVersions(
        folderId: String,
        targetId: String,
        assetType: Int = 24,
        invType: Int = 18,
        name: String,
        description: String = "",
    ): AisMutationResult<String?> = AisMutationResult(
        value = createLink(folderId, targetId, assetType, invType, name, description),
        categoryVersions = emptyMap(),
        usedAis = true,
    )
}

interface AisTransport {
    suspend fun execute(
        method: String,
        url: String,
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): AisHttpResponse
}

data class AisHttpResponse(
    val statusCode: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
) {
    /** Case-insensitive header lookup. */
    fun header(name: String): String? = headers[name]
        ?: headers[name.lowercase()]
        ?: headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

/** Bridges Linkpoint's coroutine [Http] interface into [AisTransport] for live `InventoryAPIv3` capabilities. */
class HttpAisTransport(
    private val http: Http,
    private val timeoutMs: Int = 30_000,
) : AisTransport {
    override suspend fun execute(
        method: String,
        url: String,
        body: String?,
        headers: Map<String, String>,
    ): AisHttpResponse {
        val contentType = headers.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value
        val extraHeaders = headers.filterKeys { !it.equals("Content-Type", ignoreCase = true) }
        val response =
            http.request(
                method = method,
                url = url,
                body = body?.toByteArray(Charsets.UTF_8),
                contentType = contentType,
                headers = extraHeaders,
                timeoutMs = timeoutMs,
            )
        if (response.status == 405 || response.status == 501) {
            throw AisCapabilityUnavailableException(
                statusCode = response.status,
                message = "WebDAV verb $method unavailable or blocked by grid endpoint: HTTP ${response.status}",
                headers = response.headers,
            )
        }
        if (!response.ok) {
            throw AisHttpException(
                statusCode = response.status,
                message = "AIS HTTP $method request failed with status code ${response.status}",
                headers = response.headers,
                retryAfterMs = AisClient.parseRetryAfterMs(response.headers, System.currentTimeMillis()),
            )
        }
        return AisHttpResponse(response.status, response.text, response.headers)
    }
}

class AisClient(
    private val transport: AisTransport,
    capabilityUrl: String,
    internal val maxLinksPerBatch: Int = MAX_LINKS_PER_BATCH,
    private val maxRetryAttempts: Int = DEFAULT_MAX_RETRY_ATTEMPTS,
    private val baseBackoffMs: Long = DEFAULT_BASE_BACKOFF_MS,
    private val maxRetryDelayMs: Long = DEFAULT_MAX_RETRY_DELAY_MS,
    private val maxTotalRetryDurationMs: Long = DEFAULT_MAX_TOTAL_RETRY_DURATION_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val jitterFraction: () -> Double = { ThreadLocalRandom.current().nextDouble() },
    private val onFolderVersionsUpdated: ((Map<String, Int>) -> Unit)? = null,
) : AisOperations {
    init {
        require(maxLinksPerBatch > 0) { "maxLinksPerBatch must be positive, got $maxLinksPerBatch" }
        require(maxRetryAttempts >= 0) { "maxRetryAttempts must be non-negative, got $maxRetryAttempts" }
        require(baseBackoffMs >= 0L) { "baseBackoffMs must be non-negative, got $baseBackoffMs" }
        require(maxRetryDelayMs >= 0L) { "maxRetryDelayMs must be non-negative, got $maxRetryDelayMs" }
        require(maxTotalRetryDurationMs >= 0L) { "maxTotalRetryDurationMs must be non-negative, got $maxTotalRetryDurationMs" }
    }
    private val baseUrl: String = capabilityUrl.trimEnd('/')
    private val throttleUntilMs = AtomicLong(0L)

    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

    private suspend fun executeWithRetry(
        method: String,
        url: String,
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
        treatRetry404AsSuccess: Boolean = false,
    ): AisHttpResponse {
        val startMs = clockMs()
        val budgetDeadlineMs = startMs + maxTotalRetryDurationMs
        var attempt = 0
        var sawTimeout = false
        var waitedThrottleUntilMs = 0L

        while (true) {
            currentCoroutineContext().ensureActive()
            waitedThrottleUntilMs = awaitSharedThrottle(budgetDeadlineMs, waitedThrottleUntilMs)
            try {
                return transport.execute(
                    method = method,
                    url = url,
                    body = body,
                    headers = headers,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: AisHttpException) {
                if (treatRetry404AsSuccess && sawTimeout && e.statusCode == 404) {
                    return AisHttpResponse(statusCode = 204, body = "")
                }
                val isRetryable = e.statusCode == 429 || e.statusCode == 408
                if (!isRetryable) {
                    throw e
                }
                if (e.statusCode == 408) {
                    sawTimeout = true
                }
                val now = clockMs()
                val parsedRetryAfter = parseRetryAfterMs(e.headers, now) ?: e.retryAfterMs
                val rawDelayMs = computeBackoffMs(
                    headers = e.headers,
                    attempt = attempt + 1,
                    nowMs = now,
                    retryAfterMsHint = parsedRetryAfter,
                )
                var throttleDeadline = 0L
                if (e.statusCode == 429) {
                    throttleDeadline = now + rawDelayMs
                    val _ = throttleUntilMs.accumulateAndGet(throttleDeadline) { current, candidate ->
                        maxOf(current, candidate)
                    }
                }
                if (attempt >= maxRetryAttempts) {
                    throw withParsedRetryAfter(e, parsedRetryAfter)
                }
                val elapsed = (now - startMs).coerceAtLeast(0L)
                val remainingBudget = maxTotalRetryDurationMs - elapsed
                if (remainingBudget <= 0L) {
                    throw withParsedRetryAfter(e, parsedRetryAfter)
                }
                val sleepMs = minOf(rawDelayMs, remainingBudget)
                currentCoroutineContext().ensureActive()
                if (sleepMs > 0L) {
                    delayFn(sleepMs)
                }
                if (throttleDeadline > 0L) {
                    waitedThrottleUntilMs = maxOf(waitedThrottleUntilMs, throttleDeadline)
                }
                attempt++
            }
        }
    }

    private suspend fun awaitSharedThrottle(
        budgetDeadlineMs: Long,
        initialWaitedUntilMs: Long,
    ): Long {
        var waitedUntil = initialWaitedUntilMs
        while (true) {
            currentCoroutineContext().ensureActive()
            val target = throttleUntilMs.get()
            if (target <= waitedUntil) return waitedUntil
            val now = clockMs()
            val remaining = target - now
            if (remaining <= 0L) return maxOf(waitedUntil, target)
            val remainingBudget = budgetDeadlineMs - now
            if (remainingBudget <= 0L) return waitedUntil
            val sleepMs = minOf(remaining, maxRetryDelayMs, remainingBudget)
            if (sleepMs <= 0L) return waitedUntil
            waitedUntil = target
            delayFn(sleepMs)
        }
    }

    private fun computeBackoffMs(
        headers: Map<String, String>,
        attempt: Int,
        nowMs: Long,
        retryAfterMsHint: Long? = null,
    ): Long {
        val retryAfterMs = retryAfterMsHint ?: parseRetryAfterMs(headers, nowMs)
        if (retryAfterMs != null) {
            val minDelay = minOf(baseBackoffMs, maxRetryDelayMs)
            return retryAfterMs.coerceIn(minDelay, maxRetryDelayMs)
        }
        val shift = (attempt - 1).coerceIn(0, 10)
        val exp = (baseBackoffMs shl shift).coerceAtMost(maxRetryDelayMs)
        val jitter = (exp * 0.25 * jitterFraction().coerceIn(0.0, 1.0)).toLong()
        return (exp + jitter).coerceAtMost(maxRetryDelayMs)
    }

    private fun withParsedRetryAfter(
        error: AisHttpException,
        parsedRetryAfterMs: Long?,
    ): AisHttpException {
        if (parsedRetryAfterMs == null || error.retryAfterMs == parsedRetryAfterMs) {
            return error
        }
        return AisHttpException(
            statusCode = error.statusCode,
            message = error.message ?: "AIS HTTP request failed with status code ${error.statusCode}",
            cause = error.cause,
            headers = error.headers,
            retryAfterMs = parsedRetryAfterMs,
        )
    }

    override suspend fun copyCategory(folderId: String, targetFolderId: String): String = throw AisCapabilityUnavailableException(
        501,
        "AISv3 does not support copying inventory categories ($folderId -> $targetFolderId).",
    )

    override suspend fun moveCategory(folderId: String, targetFolderId: String): String {
        val bodyPayload = Llsd.toXml(
            mapOf("parent_id" to parseUuidOrString(targetFolderId)),
        )
        val response = executeWithRetry(
            method = "PATCH",
            url = "$baseUrl/category/$folderId",
            body = bodyPayload,
            headers = mapOf("Content-Type" to CONTENT_TYPE_LLSD_XML),
        )
        notifyFolderVersions(response.body, targetFolderId)
        return extractIdFromResponse(response.body, folderId)
    }

    override suspend fun createFolder(parentId: String, name: String, folderType: Int): String {
        val tid = UUID.randomUUID().toString()
        val bodyPayload = Llsd.toXml(
            mapOf(
                "categories" to listOf(
                    mapOf(
                        "name" to name,
                        "folder_type" to folderType,
                        "type_default" to folderType,
                        "parent_id" to parseUuidOrString(parentId),
                    ),
                ),
            ),
        )
        val response = executeWithRetry(
            method = "POST",
            url = "$baseUrl/category/$parentId?tid=$tid",
            body = bodyPayload,
            headers = mapOf("Content-Type" to CONTENT_TYPE_LLSD_XML),
        )
        notifyFolderVersions(response.body, parentId)
        val createdId = extractIdFromResponse(response.body, "")
        if (createdId.isBlank() || createdId.equals(parentId, ignoreCase = true)) {
            throw AisHttpException(response.statusCode, "AIS folder creation response did not include a new folder ID")
        }
        return createdId
    }

    override suspend fun renameFolder(folderId: String, newName: String): String {
        val bodyPayload = Llsd.toXml(mapOf("name" to newName))
        val response = executeWithRetry(
            method = "PATCH",
            url = "$baseUrl/category/$folderId",
            body = bodyPayload,
            headers = mapOf("Content-Type" to CONTENT_TYPE_LLSD_XML),
        )
        notifyFolderVersions(response.body, folderId)
        return extractIdFromResponse(response.body, folderId)
    }

    override suspend fun updateCategoryThumbnail(folderId: String, thumbnailId: UUID?): String = updateCategoryThumbnailWithVersions(folderId, thumbnailId).value

    override suspend fun updateCategoryThumbnailWithVersions(
        folderId: String,
        thumbnailId: UUID?,
    ): AisMutationResult<String> {
        val effectiveThumbnail = thumbnailId?.takeUnless { it == Llsd.NIL_UUID }
        val thumbnailMap: Map<String, Any> = if (effectiveThumbnail != null) {
            mapOf("asset_id" to effectiveThumbnail)
        } else {
            emptyMap()
        }
        val bodyPayload = Llsd.toXml(mapOf("thumbnail" to thumbnailMap))
        val response = executeWithRetry(
            method = "PATCH",
            url = "$baseUrl/category/$folderId",
            body = bodyPayload,
            headers = mapOf("Content-Type" to CONTENT_TYPE_LLSD_XML),
        )
        val versions = extractCategoryVersions(response.body, defaultFolderId = folderId)
        if (versions.isNotEmpty()) {
            onFolderVersionsUpdated?.invoke(versions)
        }
        return AisMutationResult(
            value = extractIdFromResponse(response.body, folderId),
            categoryVersions = versions,
            usedAis = true,
        )
    }

    override suspend fun renameItem(itemId: String, newName: String): String {
        val bodyPayload = Llsd.toXml(mapOf("name" to newName))
        val response = executeWithRetry(
            method = "PATCH",
            url = "$baseUrl/item/$itemId",
            body = bodyPayload,
            headers = mapOf("Content-Type" to CONTENT_TYPE_LLSD_XML),
        )
        notifyFolderVersions(response.body)
        return extractIdFromResponse(response.body, itemId)
    }

    override suspend fun updateItemProperties(
        itemId: String,
        update: InventoryItemPropertiesUpdate,
    ): String = updateItemPropertiesWithVersions(itemId, update).value

    override suspend fun updateItemPropertiesWithVersions(
        itemId: String,
        update: InventoryItemPropertiesUpdate,
    ): AisMutationResult<String> {
        val fields = LinkedHashMap<String, Any>()
        update.name?.let { fields["name"] = it }
        update.description?.let { fields["desc"] = it }
        if (
            update.nextOwnerMask != null ||
            update.groupMask != null ||
            update.everyoneMask != null ||
            update.groupId != null ||
            update.groupOwned != null
        ) {
            val permissions = LinkedHashMap<String, Any>()
            update.nextOwnerMask?.let { permissions["next_owner_mask"] = it }
            update.groupMask?.let { permissions["group_mask"] = it }
            update.everyoneMask?.let { permissions["everyone_mask"] = it }
            update.groupId?.let { permissions["group_id"] = it }
            update.groupOwned?.let { permissions["is_owner_group"] = it }
            fields["permissions"] = permissions
        }
        if (update.saleType != null || update.salePrice != null) {
            val saleInfo = LinkedHashMap<String, Any>()
            update.saleType?.let { saleInfo["sale_type"] = it }
            update.salePrice?.let { saleInfo["sale_price"] = it }
            fields["sale_info"] = saleInfo
        }
        if (update.clearThumbnail) {
            fields["thumbnail"] = emptyMap<String, Any>()
        } else if (update.thumbnailId != null) {
            val effectiveThumbnail = update.thumbnailId.takeUnless { it == Llsd.NIL_UUID }
            fields["thumbnail"] = if (effectiveThumbnail != null) {
                mapOf("asset_id" to effectiveThumbnail)
            } else {
                emptyMap<String, Any>()
            }
        }
        val bodyPayload = Llsd.toXml(fields)
        val response =
            executeWithRetry(
                method = "PATCH",
                url = "$baseUrl/item/$itemId",
                body = bodyPayload,
                headers = mapOf("Content-Type" to CONTENT_TYPE_LLSD_XML),
            )
        val versions = extractCategoryVersions(response.body)
        if (versions.isNotEmpty()) {
            onFolderVersionsUpdated?.invoke(versions)
        }
        return AisMutationResult(
            value = extractIdFromResponse(response.body, itemId),
            categoryVersions = versions,
            usedAis = true,
        )
    }

    override suspend fun updateItemThumbnail(
        itemId: String,
        thumbnailId: UUID?,
    ): String = updateItemThumbnailWithVersions(itemId, thumbnailId).value

    override suspend fun updateItemThumbnailWithVersions(
        itemId: String,
        thumbnailId: UUID?,
    ): AisMutationResult<String> {
        val effectiveThumbnail = thumbnailId?.takeUnless { it == Llsd.NIL_UUID }
        val thumbnailMap: Map<String, Any> = if (effectiveThumbnail != null) {
            mapOf("asset_id" to effectiveThumbnail)
        } else {
            emptyMap()
        }
        val bodyPayload = Llsd.toXml(mapOf("thumbnail" to thumbnailMap))
        val response = executeWithRetry(
            method = "PATCH",
            url = "$baseUrl/item/$itemId",
            body = bodyPayload,
            headers = mapOf("Content-Type" to CONTENT_TYPE_LLSD_XML),
        )
        val versions = extractCategoryVersions(response.body)
        if (versions.isNotEmpty()) {
            onFolderVersionsUpdated?.invoke(versions)
        }
        return AisMutationResult(
            value = extractIdFromResponse(response.body, itemId),
            categoryVersions = versions,
            usedAis = true,
        )
    }

    override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String {
        val fields = LinkedHashMap<String, Any>().apply {
            this["parent_id"] = parseUuidOrString(targetFolderId)
            if (newName.isNotBlank()) {
                this["name"] = newName
            }
        }
        val bodyPayload = Llsd.toXml(fields)
        val response = executeWithRetry(
            method = "PATCH",
            url = "$baseUrl/item/$itemId",
            body = bodyPayload,
            headers = mapOf("Content-Type" to CONTENT_TYPE_LLSD_XML),
        )
        notifyFolderVersions(response.body, targetFolderId)
        return extractIdFromResponse(response.body, itemId)
    }

    override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String? = throw AisCapabilityUnavailableException(
        501,
        "AISv3 does not support copying inventory items ($itemId -> $targetFolderId).",
    )

    override suspend fun deleteFolder(folderId: String): Boolean {
        val response = executeWithRetry(
            method = "DELETE",
            url = "$baseUrl/category/$folderId",
        )
        notifyFolderVersions(response.body, folderId)
        return response.statusCode in 200..299
    }

    override suspend fun purgeFolder(folderId: String): Boolean {
        val response = executeWithRetry(
            method = "DELETE",
            url = "$baseUrl/category/$folderId/children",
        )
        notifyFolderVersions(response.body, folderId)
        return response.statusCode in 200..299
    }

    override suspend fun deleteItem(itemId: String): Boolean = deleteItemWithVersions(itemId).value

    override suspend fun deleteItemWithVersions(itemId: String): AisMutationResult<Boolean> {
        val response = executeWithRetry(
            method = "DELETE",
            url = "$baseUrl/item/$itemId",
            treatRetry404AsSuccess = true,
        )
        val ok = response.statusCode in 200..299
        val versions = if (ok) extractCategoryVersions(response.body) else emptyMap()
        if (versions.isNotEmpty()) {
            onFolderVersionsUpdated?.invoke(versions)
        }
        return AisMutationResult(value = ok, categoryVersions = versions, usedAis = true)
    }

    override suspend fun getItem(itemId: String): String {
        val response = executeWithRetry(
            method = "GET",
            url = "$baseUrl/item/$itemId",
            headers = mapOf("Accept" to "application/llsd+xml"),
        )
        return response.body
    }

    override suspend fun postInventory(folderId: String, jsonPayload: String): String {
        val tid = UUID.randomUUID().toString()
        val bodyPayload = normalizePayloadToLlsdXml(jsonPayload)
        val response = executeWithRetry(
            method = "POST",
            url = "$baseUrl/category/$folderId?tid=$tid",
            body = bodyPayload,
            headers = mapOf("Content-Type" to CONTENT_TYPE_LLSD_XML),
        )
        notifyFolderVersions(response.body, folderId)
        return extractIdFromResponse(response.body, folderId)
    }

    override suspend fun createLink(
        folderId: String,
        targetId: String,
        assetType: Int,
        invType: Int,
        name: String,
        description: String,
    ): String? = createLinkWithVersions(folderId, targetId, assetType, invType, name, description).value

    override suspend fun createLinkWithVersions(
        folderId: String,
        targetId: String,
        assetType: Int,
        invType: Int,
        name: String,
        description: String,
    ): AisMutationResult<String?> {
        val (statusCode, result) = postLinkChunk(
            folderId = folderId,
            chunk = listOf(
                AisLinkRequest(
                    targetId = targetId,
                    assetType = assetType,
                    invType = invType,
                    name = name,
                    description = description,
                ),
            ),
        )
        val linkId = result.value.firstOrNull()
        if (linkId.isNullOrBlank() ||
            linkId.equals(targetId, ignoreCase = true) ||
            linkId.equals(folderId, ignoreCase = true)
        ) {
            throw AisHttpException(statusCode, "AIS link creation response did not include a new link ID")
        }
        return AisMutationResult(value = linkId, categoryVersions = result.updatedCategoryVersions, usedAis = true)
    }

    override suspend fun createLinks(folderId: String, links: List<AisLinkRequest>): List<String?> = createLinksWithVersions(folderId, links).value

    override suspend fun createLinksWithVersions(
        folderId: String,
        links: List<AisLinkRequest>,
    ): AisMutationResult<List<String?>> {
        if (links.isEmpty()) return AisMutationResult(emptyList())
        val createdIds = ArrayList<String?>(links.size)
        val updatedVersions = LinkedHashMap<String, Int>()
        for (chunk in links.chunked(maxLinksPerBatch)) {
            val (_, chunkResult) = postLinkChunk(folderId, chunk)
            createdIds.addAll(chunkResult.value)
            for ((catId, ver) in chunkResult.updatedCategoryVersions) {
                val existing = updatedVersions[catId]
                if (existing == null || ver > existing) {
                    updatedVersions[catId] = ver
                }
            }
        }
        return AisMutationResult(createdIds, updatedVersions)
    }

    private suspend fun postLinkChunk(
        folderId: String,
        chunk: List<AisLinkRequest>,
    ): Pair<Int, AisMutationResult<List<String?>>> {
        val tid = UUID.randomUUID().toString()
        val bodyPayload = Llsd.toXml(
            mapOf(
                "links" to chunk.map { req ->
                    mapOf(
                        "linked_id" to parseUuidOrString(req.targetId),
                        "type" to req.assetType,
                        "inv_type" to req.invType,
                        "name" to req.name,
                        "desc" to req.description,
                    )
                },
            ),
        )
        val response = executeWithRetry(
            method = "POST",
            url = "$baseUrl/category/$folderId?tid=$tid",
            body = bodyPayload,
            headers = mapOf("Content-Type" to CONTENT_TYPE_LLSD_XML),
        )
        val ids = extractLinkIdsFromResponse(response.body, folderId, chunk)
        val versions = extractCategoryVersions(response.body, defaultFolderId = folderId)
        if (versions.isNotEmpty()) {
            onFolderVersionsUpdated?.invoke(versions)
        }
        return response.statusCode to AisMutationResult(value = ids, categoryVersions = versions, usedAis = true)
    }

    /**
     * Extract AIS v3 folder version updates (`_categories_versions` / `_updated_category_versions`
     * maps, top-level `version`, or `_embedded.categories` `version` fields) from an AIS JSON or
     * LLSD XML response body.
     */
    fun extractCategoryVersions(
        responseBody: String,
        defaultFolderId: String? = null,
    ): Map<String, Int> {
        if (responseBody.isBlank()) return emptyMap()
        val trimmed = responseBody.trimStart()
        if (trimmed.startsWith("<")) {
            return extractCategoryVersionsFromLlsdXml(trimmed, defaultFolderId)
        }
        return extractCategoryVersionsFromJson(trimmed, defaultFolderId)
    }

    /**
     * Extract folder UUID -> version mappings from an AISv3 JSON or LLSD XML response body.
     * Delegates to [extractCategoryVersions].
     */
    fun extractFolderVersions(responseBody: String, fallbackFolderId: String? = null): Map<String, Int> = extractCategoryVersions(responseBody, defaultFolderId = fallbackFolderId)

    private fun notifyFolderVersions(responseBody: String, fallbackFolderId: String? = null) {
        val cb = onFolderVersionsUpdated ?: return
        val versions = extractCategoryVersions(responseBody, defaultFolderId = fallbackFolderId)
        if (versions.isNotEmpty()) {
            cb(versions)
        }
    }

    private fun extractCategoryVersionsFromJson(
        body: String,
        defaultFolderId: String?,
    ): Map<String, Int> = runCatching {
        val root = json.parseToJsonElement(body) as? JsonObject ?: return emptyMap()
        val result = LinkedHashMap<String, Int>()
        for (mapKey in listOf("_categories_versions", "_updated_category_versions")) {
            (root[mapKey] as? JsonObject)?.forEach { (folderId, verEl) ->
                val ver = (verEl as? JsonPrimitive)?.intOrNull ?: (verEl as? JsonPrimitive)?.content?.toIntOrNull()
                if (folderId.isNotBlank() && ver != null) {
                    result[folderId] = ver
                }
            }
        }
        extractJsonCategoryVersion(root, defaultFolderId)?.let { (id, ver) ->
            if (id !in result) result[id] = ver
        }
        val embedded = root["_embedded"] as? JsonObject
        val categories = embedded?.get("categories")
        when (categories) {
            is JsonArray -> {
                for (entry in categories) {
                    val obj = entry as? JsonObject ?: continue
                    extractJsonCategoryVersion(obj, null)?.let { (id, ver) -> result[id] = ver }
                }
            }

            is JsonObject -> {
                for ((key, entry) in categories) {
                    val obj = entry as? JsonObject ?: continue
                    val id = obj["category_id"]?.let { (it as? JsonPrimitive)?.content }?.takeIf { it.isNotBlank() }
                        ?: obj["folder_id"]?.let { (it as? JsonPrimitive)?.content }?.takeIf { it.isNotBlank() }
                        ?: obj["id"]?.let { (it as? JsonPrimitive)?.content }?.takeIf { it.isNotBlank() }
                        ?: key.takeIf { it.isNotBlank() }
                    val ver = (obj["version"] as? JsonPrimitive)?.intOrNull
                        ?: (obj["version"] as? JsonPrimitive)?.content?.toIntOrNull()
                    if (id != null && ver != null) {
                        result[id] = ver
                    }
                }
            }

            else -> Unit
        }
        result
    }.getOrDefault(emptyMap())

    private fun extractJsonCategoryVersion(obj: JsonObject, defaultFolderId: String?): Pair<String, Int>? {
        val id = (obj["category_id"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            ?: (obj["folder_id"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            ?: (obj["id"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            ?: defaultFolderId?.takeIf { it.isNotBlank() }
            ?: return null
        val ver = (obj["version"] as? JsonPrimitive)?.intOrNull
            ?: (obj["version"] as? JsonPrimitive)?.content?.toIntOrNull()
            ?: return null
        return id to ver
    }

    private fun extractCategoryVersionsFromLlsdXml(
        xml: String,
        defaultFolderId: String?,
    ): Map<String, Int> = runCatching {
        val root = Llsd.parseXml(xml.toByteArray(Charsets.UTF_8)).asLlsdMap() ?: return emptyMap()
        val result = LinkedHashMap<String, Int>()
        for (mapKey in listOf("_categories_versions", "_updated_category_versions")) {
            root[mapKey].asLlsdMap()?.forEach { (folderId, verVal) ->
                val ver = (verVal as? Number)?.toInt() ?: verVal?.toString()?.toIntOrNull()
                if (folderId.isNotBlank() && ver != null) {
                    result[folderId] = ver
                }
            }
        }
        val embedded = root["_embedded"].asLlsdMap()
        val categories = embedded?.get("categories")
        when (categories) {
            is List<*> -> {
                for (entry in categories) {
                    val cm = entry.asLlsdMap() ?: continue
                    val id = (cm["category_id"] ?: cm["folder_id"] ?: cm["id"])?.toString()?.takeIf { it.isNotBlank() }
                    val ver = (cm["version"] as? Number)?.toInt() ?: cm["version"]?.toString()?.toIntOrNull()
                    if (id != null && ver != null) {
                        result[id] = ver
                    }
                }
            }

            is Map<*, *> -> {
                for ((key, entry) in categories) {
                    val cm = entry.asLlsdMap() ?: continue
                    val id = (cm["category_id"] ?: cm["folder_id"] ?: cm["id"] ?: key)?.toString()?.takeIf { it.isNotBlank() }
                    val ver = (cm["version"] as? Number)?.toInt() ?: cm["version"]?.toString()?.toIntOrNull()
                    if (id != null && ver != null) {
                        result[id] = ver
                    }
                }
            }
        }
        val rootVer = (root["version"] as? Number)?.toInt() ?: root["version"]?.toString()?.toIntOrNull()
        if (rootVer != null) {
            val rootId = (root["category_id"] ?: root["folder_id"])?.toString()?.takeIf { it.isNotBlank() }
                ?: defaultFolderId?.takeIf { it.isNotBlank() }
            if (rootId != null && rootId !in result) {
                result[rootId] = rootVer
            }
        }
        result
    }.getOrDefault(emptyMap())
    fun parseEmbeddedPayload(responseBody: String): AisEmbeddedResponse {
        if (responseBody.isBlank()) return AisEmbeddedResponse()
        return try {
            json.decodeFromString<AisEmbeddedResponse>(responseBody)
        } catch (e: Exception) {
            AisEmbeddedResponse()
        }
    }

    private fun extractIdFromResponse(
        responseBody: String,
        fallbackId: String,
    ): String {
        if (responseBody.isBlank()) return fallbackId
        val trimmed = responseBody.trimStart()
        if (trimmed.startsWith("<")) {
            extractIdFromLlsdXml(trimmed)?.let { return it }
        }
        val decoded = parseEmbeddedPayload(responseBody)
        decoded._embedded?.let { embedded ->
            embedded.categories?.forEach { cat ->
                cat.category_id?.takeIf { it.isNotEmpty() }?.let { return it }
                cat.id?.takeIf { it.isNotEmpty() }?.let { return it }
                cat.item_id?.takeIf { it.isNotEmpty() }?.let { return it }
            }
            embedded.links?.forEach { link ->
                link.item_id?.takeIf { it.isNotEmpty() }?.let { return it }
                link.id?.takeIf { it.isNotEmpty() }?.let { return it }
            }
            embedded.items?.forEach { item ->
                item.item_id?.takeIf { it.isNotEmpty() }?.let { return it }
                item.id?.takeIf { it.isNotEmpty() }?.let { return it }
            }
        }

        // Check map-based _embedded (e.g. UUID-keyed maps or custom vendor keys) before root IDs.
        try {
            val mapResponse = json.decodeFromString<AisItemEmbeddedMap>(responseBody)
            mapResponse._embedded?.let { map ->
                val orderedKeys = EMBEDDED_GROUP_KEYS.filter { it in map } +
                    map.keys.filter { it !in EMBEDDED_GROUP_KEYS }
                for (groupKey in orderedKeys) {
                    val element = map[groupKey] ?: continue
                    extractIdFromJsonElement(element)?.let { return it }
                }
            }
        } catch (_: Exception) {
            // Fall through to root-level ID extraction.
        }

        decoded.item_id?.takeIf { it.isNotEmpty() }?.let { return it }
        decoded.category_id?.takeIf { it.isNotEmpty() }?.let { return it }
        decoded.id?.takeIf { it.isNotEmpty() }?.let { return it }

        // Root-level fallback if typed AisEmbeddedResponse decode failed (e.g. map-shaped _embedded was empty).
        try {
            val rootObj = json.parseToJsonElement(responseBody).jsonObject
            for (key in ROOT_ID_KEYS) {
                val idVal = (rootObj[key] as? JsonPrimitive)?.content
                if (!idVal.isNullOrEmpty()) return idVal
            }
        } catch (_: Exception) {
            // Ignore non-JSON bodies.
        }

        return fallbackId
    }

    private fun extractIdFromJsonElement(element: JsonElement): String? {
        if (element is JsonArray) {
            for (item in element) {
                val obj = item as? JsonObject ?: continue
                val idVal = (obj["category_id"] as? JsonPrimitive)?.content
                    ?: (obj["item_id"] as? JsonPrimitive)?.content
                    ?: (obj["id"] as? JsonPrimitive)?.content
                    ?: (obj["asset_id"] as? JsonPrimitive)?.content
                if (!idVal.isNullOrEmpty()) return idVal
            }
        } else if (element is JsonObject) {
            for ((key, child) in element) {
                if (child is JsonObject) {
                    val idVal = (child["category_id"] as? JsonPrimitive)?.content
                        ?: (child["item_id"] as? JsonPrimitive)?.content
                        ?: (child["id"] as? JsonPrimitive)?.content
                        ?: key.takeIf { it.isNotEmpty() }
                    if (!idVal.isNullOrEmpty()) return idVal
                }
            }
        }
        return null
    }

    private fun extractIdFromLlsdXml(xml: String): String? = runCatching {
        val root = Llsd.parseXml(xml.toByteArray(Charsets.UTF_8)).asLlsdMap() ?: return null
        val embedded = root["_embedded"].asLlsdMap()
        if (embedded != null) {
            for (groupKey in EMBEDDED_GROUP_KEYS) {
                val group = embedded[groupKey]
                when (group) {
                    is List<*> -> {
                        for (entryVal in group) {
                            val entry = entryVal.asLlsdMap() ?: continue
                            for (key in ROOT_ID_KEYS) {
                                entry[key]?.toString()?.takeIf { it.isNotEmpty() }?.let { return it }
                            }
                        }
                    }

                    is Map<*, *> -> {
                        for ((mapKey, entryVal) in group) {
                            val entry = entryVal.asLlsdMap()
                            for (key in ROOT_ID_KEYS) {
                                entry?.get(key)?.toString()?.takeIf { it.isNotEmpty() }?.let { return it }
                            }
                            mapKey?.toString()?.takeIf { it.isNotEmpty() }?.let { return it }
                        }
                    }
                }
            }
        }
        for (key in ROOT_ID_KEYS) {
            root[key]?.toString()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        null
    }.getOrNull()

    private data class ParsedLinkEntry(
        val linkId: String,
        val targetId: String?,
    )

    private fun extractLinkIdsFromResponse(
        responseBody: String,
        folderId: String,
        requests: List<AisLinkRequest>,
    ): List<String?> {
        if (requests.isEmpty()) return emptyList()
        if (responseBody.isBlank()) return List(requests.size) { null }

        fun isValidLinkId(candidate: String?, targetId: String): Boolean = !candidate.isNullOrBlank() &&
            !candidate.equals(folderId, ignoreCase = true) &&
            !candidate.equals(targetId, ignoreCase = true)

        val trimmed = responseBody.trimStart()
        val parsed = if (trimmed.startsWith("<")) {
            extractLinksFromLlsdXml(trimmed)
        } else {
            extractLinksFromJson(responseBody)
        }

        if (parsed.isEmpty()) {
            return if (requests.size == 1) {
                val extracted = extractIdFromResponse(responseBody, "")
                listOf(extracted.takeIf { isValidLinkId(it, requests[0].targetId) })
            } else {
                List(requests.size) { null }
            }
        }

        val used = BooleanArray(parsed.size)
        val matched = arrayOfNulls<String>(requests.size)

        // Pass 1: match by target_id / linked_id (case-insensitive)
        for (i in requests.indices) {
            val wantedTarget = requests[i].targetId
            val matchIdx = parsed.indices.firstOrNull { idx ->
                !used[idx] && parsed[idx].targetId?.equals(wantedTarget, ignoreCase = true) == true
            }
            if (matchIdx != null) {
                used[matchIdx] = true
                matched[i] = parsed[matchIdx].linkId.takeIf { isValidLinkId(it, wantedTarget) }
            }
        }

        // Pass 2: positional fallback, then next unused entry; never fall back to request.targetId
        for (i in requests.indices) {
            if (matched[i] != null) continue
            val fallbackIdx = when {
                i < parsed.size && !used[i] -> i
                else -> parsed.indices.firstOrNull { !used[it] }
            }
            if (fallbackIdx != null) {
                used[fallbackIdx] = true
                matched[i] = parsed[fallbackIdx].linkId.takeIf { isValidLinkId(it, requests[i].targetId) }
            }
        }

        return matched.toList()
    }

    private fun extractLinksFromJson(responseBody: String): List<ParsedLinkEntry> {
        val entries = mutableListOf<ParsedLinkEntry>()
        val decoded = parseEmbeddedPayload(responseBody)
        decoded._embedded?.links?.forEach { link ->
            val linkId = link.item_id?.takeIf { it.isNotEmpty() }
                ?: link.id?.takeIf { it.isNotEmpty() }
                ?: return@forEach
            val targetId = link.target_id?.takeIf { it.isNotEmpty() }
                ?: link.linked_id?.takeIf { it.isNotEmpty() }
            entries += ParsedLinkEntry(linkId = linkId, targetId = targetId)
        }
        if (entries.isNotEmpty()) return entries

        // Handle _embedded.links represented as a UUID-keyed JSON object map (HAL/AISv3 format)
        try {
            val mapResponse = json.decodeFromString<AisItemEmbeddedMap>(responseBody)
            when (val linksElem = mapResponse._embedded?.get("links")) {
                is JsonArray -> {
                    for (item in linksElem) {
                        val obj = item as? JsonObject ?: continue
                        val linkId = obj["item_id"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }
                            ?: obj["id"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }
                            ?: continue
                        val targetId = obj["target_id"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }
                            ?: obj["linked_id"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }
                        entries += ParsedLinkEntry(linkId = linkId, targetId = targetId)
                    }
                }

                is JsonObject -> {
                    for ((key, child) in linksElem) {
                        val obj = child as? JsonObject ?: continue
                        val linkId = obj["item_id"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }
                            ?: obj["id"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }
                            ?: key.takeIf { it.isNotEmpty() }
                            ?: continue
                        val targetId = obj["target_id"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }
                            ?: obj["linked_id"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }
                        entries += ParsedLinkEntry(linkId = linkId, targetId = targetId)
                    }
                }

                else -> Unit
            }
        } catch (_: Exception) {
            // Fall through with any entries parsed above.
        }
        return entries
    }

    private fun extractLinksFromLlsdXml(xml: String): List<ParsedLinkEntry> = runCatching {
        val root = Llsd.parseXml(xml.toByteArray(Charsets.UTF_8)).asLlsdMap() ?: return emptyList()
        val embedded = root["_embedded"].asLlsdMap() ?: return emptyList()
        val linksGroup = embedded["links"] ?: return emptyList()
        val entries = mutableListOf<ParsedLinkEntry>()
        when (linksGroup) {
            is List<*> -> {
                for (elem in linksGroup) {
                    val map = elem.asLlsdMap() ?: continue
                    val linkId = map["item_id"]?.toString()?.takeIf { it.isNotEmpty() }
                        ?: map["id"]?.toString()?.takeIf { it.isNotEmpty() }
                        ?: continue
                    val targetId = map["target_id"]?.toString()?.takeIf { it.isNotEmpty() }
                        ?: map["linked_id"]?.toString()?.takeIf { it.isNotEmpty() }
                    entries += ParsedLinkEntry(linkId = linkId, targetId = targetId)
                }
            }

            is Map<*, *> -> {
                for ((mapKey, entryVal) in linksGroup) {
                    val map = entryVal.asLlsdMap()
                    val linkId = map?.get("item_id")?.toString()?.takeIf { it.isNotEmpty() }
                        ?: map?.get("id")?.toString()?.takeIf { it.isNotEmpty() }
                        ?: mapKey?.toString()?.takeIf { it.isNotEmpty() }
                        ?: continue
                    val targetId = map?.get("target_id")?.toString()?.takeIf { it.isNotEmpty() }
                        ?: map?.get("linked_id")?.toString()?.takeIf { it.isNotEmpty() }
                    entries += ParsedLinkEntry(linkId = linkId, targetId = targetId)
                }
            }
        }
        entries
    }.getOrDefault(emptyList())

    /** Alias for [extractCategoryVersions] supporting AIS v3 `_updated_category_versions` and `_categories_versions`. */
    fun extractUpdatedCategoryVersions(
        responseBody: String,
        defaultFolderId: String? = null,
    ): Map<String, Int> = extractCategoryVersions(responseBody, defaultFolderId)

    private fun parseUuidOrString(value: String): Any = runCatching { UUID.fromString(value) }.getOrDefault(value)

    private fun normalizePayloadToLlsdXml(payload: String): String {
        val trimmed = payload.trimStart()
        if (trimmed.startsWith("<")) return payload
        return runCatching {
            val element = json.parseToJsonElement(payload)
            Llsd.toXml(jsonElementToLlsd(element))
        }.getOrElse {
            Llsd.toXml(payload)
        }
    }

    private fun jsonElementToLlsd(element: JsonElement): Any? = when (element) {
        is JsonNull -> null

        is JsonPrimitive -> {
            if (element.isString) {
                element.content
            } else {
                element.booleanOrNull
                    ?: element.intOrNull
                    ?: element.longOrNull
                    ?: element.doubleOrNull
                    ?: element.content
            }
        }

        is JsonArray -> element.map { jsonElementToLlsd(it) }

        is JsonObject -> element.entries.associate { (k, v) -> k to jsonElementToLlsd(v) }
    }

    companion object {
        const val MAX_LINKS_PER_BATCH = 50
        const val CONTENT_TYPE_LLSD_XML = "application/llsd+xml"
        const val DEFAULT_MAX_RETRY_ATTEMPTS = 3
        const val DEFAULT_BASE_BACKOFF_MS = 250L
        const val DEFAULT_MAX_RETRY_DELAY_MS = 10_000L
        const val DEFAULT_MAX_TOTAL_RETRY_DURATION_MS = 20_000L
        private val EMBEDDED_GROUP_KEYS = listOf("categories", "links", "items")
        private val ROOT_ID_KEYS = listOf("category_id", "item_id", "folder_id", "id")

        /**
         * Parse an HTTP `Retry-After` header (delta seconds or RFC 1123 HTTP-date) into a
         * non-negative delay in milliseconds relative to [nowMs]. Returns `null` if absent or invalid.
         */
        fun parseRetryAfterMs(headers: Map<String, String>, nowMs: Long): Long? {
            val retryAfter = headers.entries.firstOrNull { it.key.equals("retry-after", ignoreCase = true) }?.value?.trim()
            if (retryAfter.isNullOrEmpty()) return null
            retryAfter.toLongOrNull()?.let { seconds ->
                return seconds.coerceAtLeast(0L) * 1_000L
            }
            val dateMs = runCatching {
                ZonedDateTime.parse(retryAfter, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            }.getOrNull()
            if (dateMs != null) {
                return (dateMs - nowMs).coerceAtLeast(0L)
            }
            return null
        }
    }
}
