package app.linkpoint.core.inventory

import java.io.IOException

/**
 * Typed [IOException] thrown when HTTP inventory folder fetching (`FetchInventoryDescendents2` /
 * `FetchLibDescendents2`) fails and UDP fallback is disabled for the active grid platform.
 */
class InventoryFetchException(
    message: String,
    val statusCode: Int? = null,
    val retryable: Boolean = false,
    cause: Throwable? = null,
) : IOException(message, cause)
