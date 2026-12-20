package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.data.OutfitLookbookStore
import app.linkpoint.viewer.data.OutfitThumbnailProvenance
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Shared provenance-aware outfit thumbnail resolver used by [OutfitLookbookThumbnailBox] and
 * [ChangeThumbnailSheet].
 *
 * Resolution rules:
 * 1. When [remoteTextureId] is non-null (and non-nil):
 *    - If the sidecar marks a [OutfitThumbnailProvenance.LocalOverride] matching [remoteTextureId],
 *      returns the local WebP bitmap without triggering a remote texture fetch.
 *    - If the sidecar marks a [OutfitThumbnailProvenance.Synced] cache matching [remoteTextureId],
 *      returns the cached WebP bitmap without triggering a remote texture fetch.
 *    - Otherwise fetches [remoteTextureId] via [fetchRemoteTexture], saves it as
 *      [OutfitThumbnailProvenance.Synced], and returns it (falling back to any existing disk cache
 *      when offline / unavailable).
 * 2. When [remoteTextureId] is null (or nil):
 *    - If the sidecar marks a [OutfitThumbnailProvenance.Synced] cache, deletes the stale WebP and
 *      sidecar from disk and returns `null` so the fallback icon renders.
 *    - If the sidecar marks a [OutfitThumbnailProvenance.LocalOverride] or is absent (legacy
 *      sidecar-less local preview), loads and returns the local WebP bitmap.
 */
internal suspend fun resolveOutfitThumbnailBitmap(
    store: OutfitLookbookStore,
    accountScope: String,
    folderId: UUID,
    remoteTextureId: UUID?,
    fetchRemoteTexture: suspend (UUID) -> TextureData?,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    decodeDispatcher: CoroutineDispatcher = Dispatchers.Default,
): Bitmap? {
    val normalizedRemoteId = remoteTextureId?.takeUnless { it == Messages.NULL_UUID }
    val provenance = withContext(ioDispatcher) {
        store.loadThumbnailProvenance(accountScope, folderId)
    }

    if (normalizedRemoteId != null) {
        val useCachedDiskBitmap = when (provenance) {
            is OutfitThumbnailProvenance.LocalOverride ->
                provenance.overriddenRemoteAssetId == normalizedRemoteId

            is OutfitThumbnailProvenance.Synced ->
                provenance.assetId == normalizedRemoteId

            null -> false
        }
        if (useCachedDiskBitmap) {
            val cachedBitmap = withContext(ioDispatcher) {
                store.loadThumbnailBitmap(accountScope, folderId)
            }
            if (cachedBitmap != null && !cachedBitmap.isRecycled) {
                return cachedBitmap
            }
        }

        val decoded = fetchRemoteTexture(normalizedRemoteId)
        if (decoded != null) {
            val bounded = withContext(decodeDispatcher) {
                decoded.toBoundedThumbnailBitmap()
            }
            if (bounded != null && !bounded.isRecycled) {
                withContext(ioDispatcher) {
                    val _ = store.saveSyncedThumbnail(
                        accountScope = accountScope,
                        folderId = folderId,
                        assetId = normalizedRemoteId,
                        source = bounded,
                    )
                }
                return bounded
            }
        }

        return withContext(ioDispatcher) {
            store.loadThumbnailBitmap(accountScope, folderId)
        }
    }

    if (provenance is OutfitThumbnailProvenance.Synced) {
        withContext(ioDispatcher) {
            val _ = store.deleteThumbnail(accountScope, folderId)
        }
        return null
    }

    return withContext(ioDispatcher) {
        store.loadThumbnailBitmap(accountScope, folderId)
    }
}
