package app.linkpoint.viewer.chat

import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.chat.ChatAiCapabilityStatus

/**
 * Storage and metered-network governance for on-device AICore / ML Kit GenAI chat intelligence
 * models, modeled on [TranslationModelGovernance].
 *
 * Never transmits chat transcripts; governs only whether an optional on-device AICore model
 * download may proceed on the current network and disk budget.
 */
class ChatAiModelGovernance(
    private val wifiOnlyProvider: () -> Boolean = { true },
    private val isMeteredNetworkProvider: () -> Boolean = { false },
    private val freeDiskBytesProvider: () -> Long = { Long.MAX_VALUE },
    private val minFreeDiskBytesProvider: () -> Long = { DEFAULT_MIN_FREE_DISK_BYTES },
    private val nativeMlKitAllowedProvider: () -> Boolean = { true },
) {
    @Volatile
    private var cachedCapabilityStatus: ChatAiCapabilityStatus = ChatAiCapabilityStatus.UNAVAILABLE

    /** Returns true when native ML Kit chat AI execution is allowed for the active device tier. */
    fun isNativeMlKitAllowed(): Boolean = nativeMlKitAllowedProvider()

    /** Returns the last probed AICore summarization capability without blocking the UI thread. */
    fun cachedCapability(): ChatAiCapabilityStatus = if (!isNativeMlKitAllowed()) {
        ChatAiCapabilityStatus.UNAVAILABLE
    } else {
        cachedCapabilityStatus
    }

    internal fun updateCachedCapability(status: ChatAiCapabilityStatus) {
        cachedCapabilityStatus = status
    }

    /** Returns true when available free disk space meets or exceeds the configured safety floor. */
    fun hasSufficientFreeDisk(): Boolean {
        val minFree = minFreeDiskBytesProvider().coerceAtLeast(0L)
        if (minFree <= 0L) return true
        val freeDisk = freeDiskBytesProvider().coerceAtLeast(0L)
        return freeDisk >= minFree
    }

    /**
     * Returns true when an optional Tier 1 AICore model download is permitted under the active
     * device tier, user's Wi-Fi-only preference, current metered network state, and free disk
     * space floor.
     */
    fun canDownloadModel(allowMeteredOverride: Boolean = false): Boolean {
        if (!isNativeMlKitAllowed()) return false
        if (!hasSufficientFreeDisk()) return false
        if (allowMeteredOverride) return true
        val wifiOnly = wifiOnlyProvider()
        val metered = isMeteredNetworkProvider()
        return !wifiOnly || !metered
    }

    companion object {
        /** Conservative 512 MiB free-disk floor before requesting an AICore model download. */
        const val DEFAULT_MIN_FREE_DISK_BYTES: Long = 512L * AssetCacheManager.BYTES_PER_MIB
    }
}
