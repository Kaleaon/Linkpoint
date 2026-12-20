package app.linkpoint.viewer.ui

import app.linkpoint.core.login.DestinationKind
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.LoginUi
import app.linkpoint.viewer.data.CachedFavoriteLandmark
import app.linkpoint.viewer.data.CachedImPeer
import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.data.OfflineOutboxStore
import app.linkpoint.viewer.data.OfflineOutfitEntry
import app.linkpoint.viewer.data.OutfitLookbookStore
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.SavedAccountProfile
import app.linkpoint.viewer.data.SnapshotJournalEntry
import app.linkpoint.viewer.data.SnapshotJournalStore
import app.linkpoint.viewer.search.AppSearchIndexManager
import app.linkpoint.viewer.search.LandmarkIndexEntry
import app.linkpoint.viewer.security.GateDecision
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Selectable account option inside the Offline Companion Hub, always scoped via
 * [Prefs.canonicalAccountScope] to guarantee strict multi-account and multi-grid isolation.
 */
internal data class OfflineHubAccountOption(
    val gridKey: String,
    val gridLabel: String,
    val residentName: String,
    val canonicalScope: String,
    val legacyAccountKey: String,
) {
    val displayLabel: String
        get() = "$residentName · $gridLabel"
}

/**
 * Read-only landmark or recent-teleport destination ready for SLURL copying and
 * `Connect & Teleport` handoff back to [LoginScreen].
 */
internal data class OfflineLandmarkItem(
    val title: String,
    val regionName: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val isFavorite: Boolean,
    val startLocationUri: String,
    val slurl: String,
    val destination: SlurlDestination,
) {
    val coordinatesLabel: String
        get() = "$regionName ($x, $y, $z)"
}

internal data class ResolvedOfflineImPeer(
    val peerId: UUID,
    val displayName: String,
)

internal data class OfflineJournalRegionGroup(
    val regionName: String?,
    val entries: List<SnapshotJournalEntry>,
)

/**
 * Pure-Kotlin account scoping, local data detection, landmark handoff URI generation, and
 * biometric/MFA login-gate evaluation for the Offline Companion Hub.
 */
internal object OfflineCompanionHubLogic {

    fun buildAccountOptions(
        savedAccounts: List<SavedAccountProfile>,
        currentGridKey: String,
        currentResidentName: String,
        customGrids: List<Grid>,
        canonicalScopeResolver: (gridKey: String, residentName: String) -> String,
    ): List<OfflineHubAccountOption> {
        val out = ArrayList<OfflineHubAccountOption>()
        val seenScopes = HashSet<String>()

        fun addCandidate(gridKey: String, residentName: String, fallbackGridLabel: String? = null) {
            val cleanGrid = gridKey.trim()
            val cleanName = residentName.trim()
            if (cleanGrid.isEmpty() || cleanName.isEmpty()) return
            val scope = canonicalScopeResolver(cleanGrid, cleanName)
            if (!seenScopes.add(scope)) return
            val resolvedLabel = Grid.byKey(cleanGrid, customGrids).label
                .ifBlank { fallbackGridLabel?.takeIf { it.isNotBlank() } ?: cleanGrid }
            out += OfflineHubAccountOption(
                gridKey = cleanGrid,
                gridLabel = resolvedLabel,
                residentName = cleanName,
                canonicalScope = scope,
                legacyAccountKey = ChatLogStore.sanitizeKey("${cleanGrid}_$cleanName"),
            )
        }

        for (profile in savedAccounts) {
            addCandidate(profile.gridKey, profile.residentName, profile.gridLabel)
        }
        addCandidate(currentGridKey, currentResidentName)
        return out
    }

    fun selectInitialAccount(
        options: List<OfflineHubAccountOption>,
        currentGridKey: String,
        currentResidentName: String,
        canonicalScopeResolver: (gridKey: String, residentName: String) -> String,
    ): OfflineHubAccountOption? {
        if (options.isEmpty()) return null
        val cleanGrid = currentGridKey.trim()
        val cleanName = currentResidentName.trim()
        if (cleanGrid.isNotEmpty() && cleanName.isNotEmpty()) {
            val currentScope = canonicalScopeResolver(cleanGrid, cleanName)
            options.firstOrNull { it.canonicalScope == currentScope }?.let { return it }
        }
        return options.first()
    }

    fun hasOfflineDataForAccount(
        account: OfflineHubAccountOption,
        prefs: Prefs,
        chatLogStore: ChatLogStore,
        outfitLookbookStore: OutfitLookbookStore,
        offlineOutboxStore: OfflineOutboxStore? = null,
        snapshotJournalStore: SnapshotJournalStore? = null,
    ): Boolean {
        if (chatLogStore.totalBytesOnDisk(account.canonicalScope) > 0L) return true
        if (account.legacyAccountKey != account.canonicalScope &&
            chatLogStore.totalBytesOnDisk(account.legacyAccountKey) > 0L
        ) {
            return true
        }
        if (prefs.loadCachedFavoriteLandmarks(account.gridKey, account.residentName).isNotEmpty()) return true
        if (prefs.loadRecentTeleportLocations(account.gridKey).isNotEmpty()) return true
        if (outfitLookbookStore.hasAnyOfflineOutfits(account.canonicalScope)) return true
        if (snapshotJournalStore?.hasAnyEntries(account.canonicalScope) == true) return true
        return offlineOutboxStore?.hasPendingItems(account.canonicalScope) == true
    }

    fun hasAnyOfflineData(
        accounts: List<OfflineHubAccountOption>,
        prefs: Prefs,
        chatLogStore: ChatLogStore,
        outfitLookbookStore: OutfitLookbookStore,
        offlineOutboxStore: OfflineOutboxStore? = null,
        snapshotJournalStore: SnapshotJournalStore? = null,
    ): Boolean = accounts.any { account ->
        hasOfflineDataForAccount(
            account = account,
            prefs = prefs,
            chatLogStore = chatLogStore,
            outfitLookbookStore = outfitLookbookStore,
            offlineOutboxStore = offlineOutboxStore,
            snapshotJournalStore = snapshotJournalStore,
        )
    }

    /**
     * Resolves a 1:1 IM target peer UUID for an offline chat log record from either the
     * per-account cached IM peer directory populated during live sessions or per-grid cached
     * contacts in [Prefs].
     */
    fun resolveImPeerForChatRecord(
        record: ChatLogRecord,
        cachedPeers: List<CachedImPeer>,
        cachedContacts: List<Contact>,
    ): ResolvedOfflineImPeer? {
        if (!record.channelKey.startsWith("im_")) return null

        val directPeer = cachedPeers.firstOrNull { it.channelKey == record.channelKey }
        directPeer?.peerUuidOrNull()?.let { uuid ->
            return ResolvedOfflineImPeer(
                peerId = uuid,
                displayName = directPeer.displayName.ifBlank { extractImPartnerName(record) },
            )
        }

        val candidateNames = buildList {
            val fromLabel = extractImPartnerName(record)
            if (fromLabel.isNotBlank()) add(fromLabel)
            if (!record.outgoing && record.senderName.isNotBlank()) add(record.senderName.trim())
        }.distinctBy { OfflineOutboxStore.normalizePeerName(it) }

        for (candidate in candidateNames) {
            val normalized = OfflineOutboxStore.normalizePeerName(candidate)
            val peerByName = cachedPeers.firstOrNull {
                OfflineOutboxStore.normalizePeerName(it.displayName) == normalized
            }
            peerByName?.peerUuidOrNull()?.let { uuid ->
                return ResolvedOfflineImPeer(
                    peerId = uuid,
                    displayName = peerByName.displayName.ifBlank { candidate },
                )
            }
            val contactByName = cachedContacts.firstOrNull {
                OfflineOutboxStore.normalizePeerName(it.name) == normalized
            }
            contactByName?.let { contact ->
                val uuid = runCatching { UUID.fromString(contact.id.trim()) }.getOrNull()
                if (uuid != null) {
                    return ResolvedOfflineImPeer(
                        peerId = uuid,
                        displayName = contact.name.ifBlank { candidate },
                    )
                }
            }
        }
        return null
    }

    fun extractImPartnerName(record: ChatLogRecord): String {
        val raw = record.channelLabel.trim()
        val stripped = when {
            raw.startsWith("IM · ") -> raw.removePrefix("IM · ")
            raw.startsWith("IM: ") -> raw.removePrefix("IM: ")
            raw.startsWith("IM ") -> raw.removePrefix("IM ")
            else -> raw
        }.trim()
        return stripped.ifBlank { if (!record.outgoing) record.senderName.trim() else "" }
    }

    fun favoriteToOfflineItem(landmark: CachedFavoriteLandmark): OfflineLandmarkItem? {
        val cleanName = landmark.name.trim()
        val cleanRegion = landmark.regionName.trim()
        if (cleanName.isEmpty() || cleanRegion.isEmpty()) return null
        val x = landmark.x.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val y = landmark.y.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val z = landmark.z.coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z)
        val normalized = CachedFavoriteLandmark(
            name = cleanName,
            regionName = cleanRegion,
            x = x,
            y = y,
            z = z,
        )
        val startUri = runCatching { normalized.toStartLocationUri() }.getOrNull() ?: return null
        val slurl = PairingPayloadCodec.encodeSlurl(cleanRegion, x, y, z) ?: return null
        return OfflineLandmarkItem(
            title = cleanName,
            regionName = cleanRegion,
            x = x,
            y = y,
            z = z,
            isFavorite = true,
            startLocationUri = startUri,
            slurl = slurl,
            destination = SlurlDestination(region = cleanRegion, x = x, y = y, z = z),
        )
    }

    fun recentToOfflineItem(entry: TeleportHistoryEntry): OfflineLandmarkItem? {
        val cleanRegion = entry.regionName.trim()
        if (cleanRegion.isEmpty()) return null
        val x = entry.x.roundToInt().coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val y = entry.y.roundToInt().coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val z = entry.z.roundToInt().coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z)
        val asCached = CachedFavoriteLandmark(
            name = cleanRegion,
            regionName = cleanRegion,
            x = x,
            y = y,
            z = z,
        )
        val startUri = runCatching { asCached.toStartLocationUri() }.getOrNull() ?: return null
        val slurl = PairingPayloadCodec.encodeSlurl(cleanRegion, x, y, z) ?: return null
        return OfflineLandmarkItem(
            title = cleanRegion,
            regionName = cleanRegion,
            x = x,
            y = y,
            z = z,
            isFavorite = false,
            startLocationUri = startUri,
            slurl = slurl,
            destination = SlurlDestination(region = cleanRegion, x = x, y = y, z = z),
        )
    }

    fun filterLandmarks(
        items: List<OfflineLandmarkItem>,
        query: String,
    ): List<OfflineLandmarkItem> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return items
        return items.filter { item ->
            item.title.lowercase(Locale.ROOT).contains(q) ||
                item.regionName.lowercase(Locale.ROOT).contains(q) ||
                item.coordinatesLabel.lowercase(Locale.ROOT).contains(q)
        }
    }

    fun filterOutfits(
        entries: List<OfflineOutfitEntry>,
        query: String,
        pinnedOnly: Boolean,
        fallbackTitle: String,
    ): List<OfflineOutfitEntry> {
        val q = query.trim().lowercase(Locale.ROOT)
        return entries.filter { entry ->
            if (pinnedOnly && !entry.isPinned) return@filter false
            if (q.isEmpty()) return@filter true
            val effectiveTitle = entry.name?.takeIf { it.isNotBlank() } ?: fallbackTitle
            effectiveTitle.lowercase(Locale.ROOT).contains(q)
        }
    }

    /**
     * Converts a geo-tagged [SnapshotJournalEntry] into an [OfflineLandmarkItem] ready for
     * `Connect & Teleport` handoff back to [LoginScreen]. Returns `null` for location-redacted entries.
     */
    fun journalEntryToOfflineLandmarkItem(entry: SnapshotJournalEntry): OfflineLandmarkItem? {
        val cleanRegion = entry.regionName?.trim().orEmpty()
        if (cleanRegion.isEmpty()) return null
        val x = (entry.x ?: SlurlParser.DEFAULT_X).coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val y = (entry.y ?: SlurlParser.DEFAULT_Y).coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val z = (entry.z ?: 25).coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z)
        val title = entry.parcelName?.trim()?.takeIf { it.isNotEmpty() } ?: cleanRegion
        val asCached = CachedFavoriteLandmark(
            name = title,
            regionName = cleanRegion,
            x = x,
            y = y,
            z = z,
        )
        val startUri = runCatching { asCached.toStartLocationUri() }.getOrNull() ?: return null
        val slurl = entry.slurl?.trim()?.takeIf { it.isNotEmpty() }
            ?: PairingPayloadCodec.encodeSlurl(cleanRegion, x, y, z)
            ?: return null
        return OfflineLandmarkItem(
            title = title,
            regionName = cleanRegion,
            x = x,
            y = y,
            z = z,
            isFavorite = false,
            startLocationUri = startUri,
            slurl = slurl,
            destination = SlurlDestination(region = cleanRegion, x = x, y = y, z = z),
        )
    }

    fun filterJournalEntries(
        entries: List<SnapshotJournalEntry>,
        query: String,
    ): List<SnapshotJournalEntry> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return entries
        return entries.filter { entry ->
            entry.regionName?.lowercase(Locale.ROOT)?.contains(q) == true ||
                entry.parcelName?.lowercase(Locale.ROOT)?.contains(q) == true ||
                entry.fileName.lowercase(Locale.ROOT).contains(q)
        }
    }

    fun groupJournalEntriesByRegion(
        entries: List<SnapshotJournalEntry>,
    ): List<OfflineJournalRegionGroup> {
        if (entries.isEmpty()) return emptyList()
        val grouped = LinkedHashMap<String?, MutableList<SnapshotJournalEntry>>()
        for (entry in entries.sortedByDescending { it.capturedAtEpochMs }) {
            val key = entry.regionName?.trim()?.takeIf { it.isNotEmpty() }
            val list = grouped.getOrPut(key) { ArrayList() }
            list += entry
        }
        return grouped.map { (region, items) ->
            OfflineJournalRegionGroup(regionName = region, entries = items)
        }
    }

    /**
     * Builds deduplicated [LandmarkIndexEntry] records for AppSearch from live favorite landmark
     * inventory items, cached favorite landmarks, and recent teleport locations.
     */
    fun buildIndexableLandmarks(
        favoriteItems: List<InventoryItem>,
        cachedFavorites: List<CachedFavoriteLandmark>,
        recentTeleports: List<TeleportHistoryEntry>,
        maxEntries: Int = app.linkpoint.core.DeviceTierDefaults.STANDARD_APPSEARCH_MAX_LANDMARKS,
    ): List<LandmarkIndexEntry> {
        val limit = maxEntries.coerceAtLeast(0)
        if (limit == 0) return emptyList()
        val out = ArrayList<LandmarkIndexEntry>(limit.coerceAtMost(favoriteItems.size + cachedFavorites.size + recentTeleports.size))
        val seenIds = HashSet<String>()
        val seenFavNames = HashSet<String>()

        for (item in favoriteItems) {
            if (out.size >= limit) return out
            val cleanName = item.name.trim()
            val assetId = item.assetId ?: continue
            if (cleanName.isEmpty()) continue
            val matchedCached = cachedFavorites.firstOrNull { it.name.trim().equals(cleanName, ignoreCase = true) }
            val offline = matchedCached?.let(::favoriteToOfflineItem)
            val id = AppSearchIndexManager.deterministicLandmarkId(
                assetId = assetId,
                name = cleanName,
                regionName = offline?.regionName.orEmpty(),
                x = offline?.x ?: 128,
                y = offline?.y ?: 128,
                z = offline?.z ?: 25,
            )
            if (seenIds.add(id)) {
                val _ = seenFavNames.add(cleanName.lowercase(Locale.ROOT))
                out += LandmarkIndexEntry(
                    id = id,
                    name = cleanName,
                    regionName = offline?.regionName.orEmpty(),
                    x = offline?.x ?: 128,
                    y = offline?.y ?: 128,
                    z = offline?.z ?: 25,
                    assetId = assetId,
                    startLocationUri = offline?.startLocationUri.orEmpty(),
                    isFavorite = true,
                )
            }
        }

        for (cached in cachedFavorites) {
            if (out.size >= limit) return out
            val offline = favoriteToOfflineItem(cached) ?: continue
            if (offline.title.lowercase(Locale.ROOT) in seenFavNames) continue
            val id = AppSearchIndexManager.deterministicLandmarkId(
                assetId = null,
                name = offline.title,
                regionName = offline.regionName,
                x = offline.x,
                y = offline.y,
                z = offline.z,
            )
            if (seenIds.add(id)) {
                val _ = seenFavNames.add(offline.title.lowercase(Locale.ROOT))
                out += LandmarkIndexEntry(
                    id = id,
                    name = offline.title,
                    regionName = offline.regionName,
                    x = offline.x,
                    y = offline.y,
                    z = offline.z,
                    assetId = null,
                    startLocationUri = offline.startLocationUri,
                    isFavorite = true,
                )
            }
        }

        for (recent in recentTeleports) {
            if (out.size >= limit) return out
            val offline = recentToOfflineItem(recent) ?: continue
            val id = AppSearchIndexManager.deterministicLandmarkId(
                assetId = null,
                name = offline.title,
                regionName = offline.regionName,
                x = offline.x,
                y = offline.y,
                z = offline.z,
            )
            if (seenIds.add(id)) {
                out += LandmarkIndexEntry(
                    id = id,
                    name = offline.title,
                    regionName = offline.regionName,
                    x = offline.x,
                    y = offline.y,
                    z = offline.z,
                    assetId = null,
                    startLocationUri = offline.startLocationUri,
                    isFavorite = false,
                )
            }
        }

        return out
    }

    /**
     * Evaluates whether tapping `Connect & Teleport` in the offline hub may immediately launch
     * login, or should instead stop at [LoginScreen] with the destination pre-filled.
     */
    fun canAutoStartLogin(
        isWorking: Boolean,
        grid: Grid,
        tosAccepted: Boolean,
        loginUi: LoginUi,
        biometricDecision: GateDecision,
        isAccountAlreadyUnlocked: Boolean,
        hasUsablePassword: Boolean,
    ): Boolean {
        if (isWorking) return false
        if (grid.kind == DestinationKind.LINKPOINT_WORLD) return false
        val requiresTos = LoginMfaUiLogic.requiresTermsAcceptance(grid.key)
        if (requiresTos && !tosAccepted) return false
        if (loginUi is LoginUi.NeedsMfa) return false
        if (biometricDecision.blocksCredentialRelease && !isAccountAlreadyUnlocked) return false
        val passwordOptional = LoginMfaUiLogic.isPasswordOptional(grid.key)
        return hasUsablePassword || passwordOptional
    }
}
