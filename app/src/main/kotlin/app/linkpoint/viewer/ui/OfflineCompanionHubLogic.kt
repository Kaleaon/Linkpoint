package app.linkpoint.viewer.ui

import app.linkpoint.core.login.DestinationKind
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.LoginUi
import app.linkpoint.viewer.data.CachedFavoriteLandmark
import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.data.OutfitLookbookStore
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.SavedAccountProfile
import app.linkpoint.viewer.security.GateDecision
import java.util.Locale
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
    ): Boolean {
        if (chatLogStore.totalBytesOnDisk(account.canonicalScope) > 0L) return true
        if (account.legacyAccountKey != account.canonicalScope &&
            chatLogStore.totalBytesOnDisk(account.legacyAccountKey) > 0L
        ) {
            return true
        }
        if (prefs.loadCachedFavoriteLandmarks(account.gridKey, account.residentName).isNotEmpty()) return true
        if (prefs.loadRecentTeleportLocations(account.gridKey).isNotEmpty()) return true
        return outfitLookbookStore.hasAnyOfflineOutfits(account.canonicalScope)
    }

    fun hasAnyOfflineData(
        accounts: List<OfflineHubAccountOption>,
        prefs: Prefs,
        chatLogStore: ChatLogStore,
        outfitLookbookStore: OutfitLookbookStore,
    ): Boolean = accounts.any { account ->
        hasOfflineDataForAccount(account, prefs, chatLogStore, outfitLookbookStore)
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
        if (biometricDecision is GateDecision.RequirePrompt && !isAccountAlreadyUnlocked) return false
        val passwordOptional = LoginMfaUiLogic.isPasswordOptional(grid.key)
        return hasUsablePassword || passwordOptional
    }
}
