package app.linkpoint.viewer

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.linkpoint.core.mcp.QuickRoutine
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.viewer.data.SavedAccountProfile
import java.util.UUID

/** Custom intent actions and non-sensitive extras used by static and dynamic launcher shortcuts. */
object LauncherShortcutActions {
    const val ACTION_TELEPORT_HOME = "app.linkpoint.viewer.action.SHORTCUT_TELEPORT_HOME"
    const val ACTION_UPLOAD_TEXTURE = "app.linkpoint.viewer.action.SHORTCUT_UPLOAD_TEXTURE"
    const val ACTION_SWITCH_ACCOUNT = "app.linkpoint.viewer.action.SHORTCUT_SWITCH_ACCOUNT"
    const val ACTION_TELEPORT_LANDMARK = "app.linkpoint.viewer.action.SHORTCUT_TELEPORT_LANDMARK"
    const val ACTION_EQUIP_OUTFIT = "app.linkpoint.viewer.action.SHORTCUT_EQUIP_OUTFIT"
    const val ACTION_OPEN_FRIEND_IM = "app.linkpoint.viewer.action.SHORTCUT_OPEN_FRIEND_IM"
    const val ACTION_OPEN_FRIEND_PROFILE = "app.linkpoint.viewer.action.SHORTCUT_OPEN_FRIEND_PROFILE"
    const val ACTION_RUN_ROUTINE = "app.linkpoint.viewer.action.SHORTCUT_RUN_ROUTINE"

    /** Non-sensitive account lookup extras (never store passwords or MFA tokens here). */
    const val EXTRA_GRID_KEY = "app.linkpoint.extra.SHORTCUT_GRID_KEY"
    const val EXTRA_RESIDENT_NAME = "app.linkpoint.extra.SHORTCUT_RESIDENT_NAME"

    const val EXTRA_LANDMARK_ASSET_ID = "app.linkpoint.extra.SHORTCUT_LANDMARK_ASSET_ID"
    const val EXTRA_LANDMARK_NAME = "app.linkpoint.extra.SHORTCUT_LANDMARK_NAME"
    const val EXTRA_LANDMARK_REGION_NAME = "app.linkpoint.extra.SHORTCUT_LANDMARK_REGION_NAME"
    const val EXTRA_LANDMARK_X = "app.linkpoint.extra.SHORTCUT_LANDMARK_X"
    const val EXTRA_LANDMARK_Y = "app.linkpoint.extra.SHORTCUT_LANDMARK_Y"
    const val EXTRA_LANDMARK_Z = "app.linkpoint.extra.SHORTCUT_LANDMARK_Z"

    const val EXTRA_OUTFIT_FOLDER_ID = "app.linkpoint.extra.SHORTCUT_OUTFIT_FOLDER_ID"
    const val EXTRA_OUTFIT_NAME = "app.linkpoint.extra.SHORTCUT_OUTFIT_NAME"

    const val EXTRA_FRIEND_AGENT_ID = "app.linkpoint.extra.SHORTCUT_FRIEND_AGENT_ID"
    const val EXTRA_FRIEND_NAME = "app.linkpoint.extra.SHORTCUT_FRIEND_NAME"

    const val EXTRA_ROUTINE_ID = "app.linkpoint.extra.SHORTCUT_ROUTINE_ID"
    const val EXTRA_ROUTINE_NAME = "app.linkpoint.extra.SHORTCUT_ROUTINE_NAME"

    const val ID_STATIC_TELEPORT_HOME = "static_teleport_home"
    const val ID_STATIC_UPLOAD_TEXTURE = "static_upload_texture"
    const val ID_DYNAMIC_SAVED_ACCOUNT = "dynamic_saved_account"
    const val ID_DYNAMIC_FAVORITE_LANDMARK = "dynamic_favorite_landmark"
    const val ID_PINNED_ROUTINE_PREFIX = "pinned_routine_"
}

/** Parsed action from a tapped Android launcher shortcut or AppSearch result intent. */
sealed class LauncherShortcutAction {
    data object TeleportHome : LauncherShortcutAction()

    data object UploadTexture : LauncherShortcutAction()

    data class SwitchAccount(
        val gridKey: String,
        val residentName: String,
    ) : LauncherShortcutAction()

    data class TeleportLandmark(
        val assetId: UUID,
        val landmarkName: String,
    ) : LauncherShortcutAction()

    data class TeleportLocation(
        val regionName: String,
        val x: Int,
        val y: Int,
        val z: Int,
        val landmarkName: String,
    ) : LauncherShortcutAction()

    data class EquipOutfit(
        val folderId: UUID,
        val outfitName: String,
    ) : LauncherShortcutAction()

    data class OpenFriendIm(
        val agentId: UUID,
        val friendName: String,
    ) : LauncherShortcutAction()

    data class OpenFriendProfile(
        val agentId: UUID,
        val friendName: String,
    ) : LauncherShortcutAction()

    data class RunRoutine(
        val routineId: String,
        val routineName: String,
    ) : LauncherShortcutAction()
}

/** Pure JVM-testable descriptor for a dynamic launcher shortcut before Android framework wrapping. */
data class DynamicShortcutSpec(
    val id: String,
    val shortLabel: String,
    val longLabel: String,
    val action: String,
    val rank: Int,
    val extras: Map<String, String>,
    val iconKind: ShortcutIconKind,
)

enum class ShortcutIconKind {
    ACCOUNT,
    LANDMARK,
    ROUTINE,
}

/**
 * Pure JVM-testable planner for Linkpoint's launcher shortcuts.
 *
 * Publishes at most [MAX_TOTAL_SHORTCUTS] total shortcuts ([STATIC_SHORTCUT_COUNT] static in
 * `res/xml/shortcuts.xml` + up to [MAX_DYNAMIC_SHORTCUTS] dynamic):
 * 1. Most recently used saved account (passing only `gridKey` and `residentName`, never credentials).
 * 2. Top favorite landmark (passing `assetId` and `landmarkName`).
 */
object LauncherShortcutPlanner {
    const val MAX_TOTAL_SHORTCUTS: Int = 4
    const val STATIC_SHORTCUT_COUNT: Int = 2
    const val MAX_DYNAMIC_SHORTCUTS: Int = MAX_TOTAL_SHORTCUTS - STATIC_SHORTCUT_COUNT
    private const val MAX_SHORT_LABEL_CHARS = 24
    private const val MAX_LONG_LABEL_CHARS = 48

    fun planDynamicShortcuts(
        savedAccounts: List<SavedAccountProfile>,
        favoriteLandmarks: List<InventoryItem>,
        maxTotalShortcuts: Int = MAX_TOTAL_SHORTCUTS,
        formatSwitchAccountLongLabel: (resident: String, gridLabel: String) -> String =
            { resident, gridLabel -> "Switch to $resident ($gridLabel)" },
        formatTeleportLandmarkLongLabel: (landmarkName: String) -> String =
            { landmarkName -> "Teleport to $landmarkName" },
    ): List<DynamicShortcutSpec> {
        val effectiveTotalCap = maxTotalShortcuts.coerceIn(0, MAX_TOTAL_SHORTCUTS)
        val dynamicBudget = (effectiveTotalCap - STATIC_SHORTCUT_COUNT).coerceAtLeast(0)
        if (dynamicBudget == 0) return emptyList()

        val planned = ArrayList<DynamicShortcutSpec>(dynamicBudget)

        val recentAccount =
            savedAccounts
                .asSequence()
                .filter { it.gridKey.isNotBlank() && it.residentName.isNotBlank() }
                .maxByOrNull { it.lastLoginMs }
        if (recentAccount != null && planned.size < dynamicBudget) {
            val resident = recentAccount.residentName.trim()
            val gridLabel = recentAccount.gridLabel.trim().ifBlank { recentAccount.gridKey.trim() }
            planned +=
                DynamicShortcutSpec(
                    id = LauncherShortcutActions.ID_DYNAMIC_SAVED_ACCOUNT,
                    shortLabel = truncateLabel(resident, MAX_SHORT_LABEL_CHARS),
                    longLabel = truncateLabel(formatSwitchAccountLongLabel(resident, gridLabel), MAX_LONG_LABEL_CHARS),
                    action = LauncherShortcutActions.ACTION_SWITCH_ACCOUNT,
                    rank = planned.size,
                    extras =
                    mapOf(
                        LauncherShortcutActions.EXTRA_GRID_KEY to recentAccount.gridKey.trim(),
                        LauncherShortcutActions.EXTRA_RESIDENT_NAME to resident,
                    ),
                    iconKind = ShortcutIconKind.ACCOUNT,
                )
        }

        val topLandmark =
            favoriteLandmarks.firstOrNull { item ->
                item.name.isNotBlank() && item.assetId != null
            }
        if (topLandmark != null && planned.size < dynamicBudget) {
            val landmarkName = topLandmark.name.trim()
            val assetId = topLandmark.assetId!!
            planned +=
                DynamicShortcutSpec(
                    id = LauncherShortcutActions.ID_DYNAMIC_FAVORITE_LANDMARK,
                    shortLabel = truncateLabel(landmarkName, MAX_SHORT_LABEL_CHARS),
                    longLabel = truncateLabel(formatTeleportLandmarkLongLabel(landmarkName), MAX_LONG_LABEL_CHARS),
                    action = LauncherShortcutActions.ACTION_TELEPORT_LANDMARK,
                    rank = planned.size,
                    extras =
                    mapOf(
                        LauncherShortcutActions.EXTRA_LANDMARK_ASSET_ID to assetId.toString(),
                        LauncherShortcutActions.EXTRA_LANDMARK_NAME to landmarkName,
                    ),
                    iconKind = ShortcutIconKind.LANDMARK,
                )
        }

        return planned.take(dynamicBudget)
    }

    /** Pure JVM-testable parser for launcher shortcut and AppSearch deep-link intents. */
    fun parseShortcutAction(
        action: String?,
        gridKey: String? = null,
        residentName: String? = null,
        landmarkAssetId: String? = null,
        landmarkName: String? = null,
        landmarkRegionName: String? = null,
        landmarkX: Int? = null,
        landmarkY: Int? = null,
        landmarkZ: Int? = null,
        outfitFolderId: String? = null,
        outfitName: String? = null,
        friendAgentId: String? = null,
        friendName: String? = null,
        routineId: String? = null,
        routineName: String? = null,
    ): LauncherShortcutAction? = when (action) {
        LauncherShortcutActions.ACTION_TELEPORT_HOME -> LauncherShortcutAction.TeleportHome

        LauncherShortcutActions.ACTION_UPLOAD_TEXTURE -> LauncherShortcutAction.UploadTexture

        LauncherShortcutActions.ACTION_SWITCH_ACCOUNT -> {
            val cleanGrid = gridKey?.trim().orEmpty()
            val cleanResident = residentName?.trim().orEmpty()
            if (cleanGrid.isNotEmpty() && cleanResident.isNotEmpty()) {
                LauncherShortcutAction.SwitchAccount(
                    gridKey = cleanGrid,
                    residentName = cleanResident,
                )
            } else {
                null
            }
        }

        LauncherShortcutActions.ACTION_TELEPORT_LANDMARK -> {
            val parsedUuid = landmarkAssetId?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                runCatching { UUID.fromString(raw) }.getOrNull()
            }
            if (parsedUuid != null) {
                LauncherShortcutAction.TeleportLandmark(
                    assetId = parsedUuid,
                    landmarkName = landmarkName?.trim().orEmpty().ifBlank { "Favorite Landmark" },
                )
            } else {
                val cleanRegion = landmarkRegionName?.trim().orEmpty()
                if (cleanRegion.isNotEmpty()) {
                    LauncherShortcutAction.TeleportLocation(
                        regionName = cleanRegion,
                        x = (landmarkX ?: 128).coerceIn(0, 255),
                        y = (landmarkY ?: 128).coerceIn(0, 255),
                        z = (landmarkZ ?: 25).coerceIn(0, 4096),
                        landmarkName = landmarkName?.trim().orEmpty().ifBlank { cleanRegion },
                    )
                } else {
                    null
                }
            }
        }

        LauncherShortcutActions.ACTION_EQUIP_OUTFIT -> {
            val parsedFolderId = outfitFolderId?.trim()?.let { raw ->
                runCatching { UUID.fromString(raw) }.getOrNull()
            }
            if (parsedFolderId != null) {
                LauncherShortcutAction.EquipOutfit(
                    folderId = parsedFolderId,
                    outfitName = outfitName?.trim().orEmpty().ifBlank { "Outfit" },
                )
            } else {
                null
            }
        }

        LauncherShortcutActions.ACTION_OPEN_FRIEND_IM -> {
            val parsedAgentId = friendAgentId?.trim()?.let { raw ->
                runCatching { UUID.fromString(raw) }.getOrNull()
            }
            if (parsedAgentId != null) {
                LauncherShortcutAction.OpenFriendIm(
                    agentId = parsedAgentId,
                    friendName = friendName?.trim().orEmpty().ifBlank { "Resident" },
                )
            } else {
                null
            }
        }

        LauncherShortcutActions.ACTION_OPEN_FRIEND_PROFILE -> {
            val parsedAgentId = friendAgentId?.trim()?.let { raw ->
                runCatching { UUID.fromString(raw) }.getOrNull()
            }
            if (parsedAgentId != null) {
                LauncherShortcutAction.OpenFriendProfile(
                    agentId = parsedAgentId,
                    friendName = friendName?.trim().orEmpty().ifBlank { "Resident" },
                )
            } else {
                null
            }
        }

        LauncherShortcutActions.ACTION_RUN_ROUTINE -> {
            val cleanRoutineId = routineId?.trim().orEmpty()
            if (PairingPayloadCodec.isValidRoutineId(cleanRoutineId)) {
                LauncherShortcutAction.RunRoutine(
                    routineId = cleanRoutineId,
                    routineName = routineName?.trim().orEmpty().ifBlank { cleanRoutineId },
                )
            } else {
                null
            }
        }

        else -> null
    }

    fun parseFromIntent(intent: Intent?): LauncherShortcutAction? {
        if (intent == null) return null
        val hasX = intent.hasExtra(LauncherShortcutActions.EXTRA_LANDMARK_X)
        val hasY = intent.hasExtra(LauncherShortcutActions.EXTRA_LANDMARK_Y)
        val hasZ = intent.hasExtra(LauncherShortcutActions.EXTRA_LANDMARK_Z)
        return parseShortcutAction(
            action = intent.action,
            gridKey = intent.getStringExtra(LauncherShortcutActions.EXTRA_GRID_KEY),
            residentName = intent.getStringExtra(LauncherShortcutActions.EXTRA_RESIDENT_NAME),
            landmarkAssetId = intent.getStringExtra(LauncherShortcutActions.EXTRA_LANDMARK_ASSET_ID),
            landmarkName = intent.getStringExtra(LauncherShortcutActions.EXTRA_LANDMARK_NAME),
            landmarkRegionName = intent.getStringExtra(LauncherShortcutActions.EXTRA_LANDMARK_REGION_NAME),
            landmarkX = if (hasX) intent.getIntExtra(LauncherShortcutActions.EXTRA_LANDMARK_X, 128) else null,
            landmarkY = if (hasY) intent.getIntExtra(LauncherShortcutActions.EXTRA_LANDMARK_Y, 128) else null,
            landmarkZ = if (hasZ) intent.getIntExtra(LauncherShortcutActions.EXTRA_LANDMARK_Z, 25) else null,
            outfitFolderId = intent.getStringExtra(LauncherShortcutActions.EXTRA_OUTFIT_FOLDER_ID),
            outfitName = intent.getStringExtra(LauncherShortcutActions.EXTRA_OUTFIT_NAME),
            friendAgentId = intent.getStringExtra(LauncherShortcutActions.EXTRA_FRIEND_AGENT_ID),
            friendName = intent.getStringExtra(LauncherShortcutActions.EXTRA_FRIEND_NAME),
            routineId = intent.getStringExtra(LauncherShortcutActions.EXTRA_ROUTINE_ID),
            routineName = intent.getStringExtra(LauncherShortcutActions.EXTRA_ROUTINE_NAME),
        )
    }

    fun clearFromIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            LauncherShortcutActions.ACTION_TELEPORT_HOME,
            LauncherShortcutActions.ACTION_UPLOAD_TEXTURE,
            LauncherShortcutActions.ACTION_SWITCH_ACCOUNT,
            LauncherShortcutActions.ACTION_TELEPORT_LANDMARK,
            LauncherShortcutActions.ACTION_EQUIP_OUTFIT,
            LauncherShortcutActions.ACTION_OPEN_FRIEND_IM,
            LauncherShortcutActions.ACTION_OPEN_FRIEND_PROFILE,
            LauncherShortcutActions.ACTION_RUN_ROUTINE,
            -> {
                intent.action = null
                intent.removeExtra(LauncherShortcutActions.EXTRA_GRID_KEY)
                intent.removeExtra(LauncherShortcutActions.EXTRA_RESIDENT_NAME)
                intent.removeExtra(LauncherShortcutActions.EXTRA_LANDMARK_ASSET_ID)
                intent.removeExtra(LauncherShortcutActions.EXTRA_LANDMARK_NAME)
                intent.removeExtra(LauncherShortcutActions.EXTRA_LANDMARK_REGION_NAME)
                intent.removeExtra(LauncherShortcutActions.EXTRA_LANDMARK_X)
                intent.removeExtra(LauncherShortcutActions.EXTRA_LANDMARK_Y)
                intent.removeExtra(LauncherShortcutActions.EXTRA_LANDMARK_Z)
                intent.removeExtra(LauncherShortcutActions.EXTRA_OUTFIT_FOLDER_ID)
                intent.removeExtra(LauncherShortcutActions.EXTRA_OUTFIT_NAME)
                intent.removeExtra(LauncherShortcutActions.EXTRA_FRIEND_AGENT_ID)
                intent.removeExtra(LauncherShortcutActions.EXTRA_FRIEND_NAME)
                intent.removeExtra(LauncherShortcutActions.EXTRA_ROUTINE_ID)
                intent.removeExtra(LauncherShortcutActions.EXTRA_ROUTINE_NAME)
            }
        }
    }

    fun pinnedRoutineShortcutId(routineId: String): String = "${LauncherShortcutActions.ID_PINNED_ROUTINE_PREFIX}${routineId.trim()}"

    fun planPinnedRoutineShortcut(
        routine: QuickRoutine,
        formatLongLabel: (routineName: String) -> String = { name -> "Run routine: $name" },
    ): DynamicShortcutSpec? {
        val cleanId = routine.id.trim()
        if (!PairingPayloadCodec.isValidRoutineId(cleanId)) return null
        val displayName = routine.name.trim().ifBlank { cleanId }
        return DynamicShortcutSpec(
            id = pinnedRoutineShortcutId(cleanId),
            shortLabel = truncateLabel(displayName, MAX_SHORT_LABEL_CHARS),
            longLabel = truncateLabel(formatLongLabel(displayName), MAX_LONG_LABEL_CHARS),
            action = LauncherShortcutActions.ACTION_RUN_ROUTINE,
            rank = 0,
            extras = mapOf(
                LauncherShortcutActions.EXTRA_ROUTINE_ID to cleanId,
                LauncherShortcutActions.EXTRA_ROUTINE_NAME to displayName,
            ),
            iconKind = ShortcutIconKind.ROUTINE,
        )
    }

    fun buildRunRoutineIntent(
        context: Context,
        routineId: String,
        routineName: String,
    ): Intent = Intent(context, LauncherShortcutActivity::class.java).apply {
        action = LauncherShortcutActions.ACTION_RUN_ROUTINE
        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        putExtra(LauncherShortcutActions.EXTRA_ROUTINE_ID, routineId.trim())
        putExtra(LauncherShortcutActions.EXTRA_ROUTINE_NAME, routineName.trim())
    }

    fun buildEquipOutfitIntent(
        context: Context,
        folderId: UUID,
        outfitName: String,
    ): Intent = Intent(context, LauncherShortcutActivity::class.java).apply {
        action = LauncherShortcutActions.ACTION_EQUIP_OUTFIT
        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        putExtra(LauncherShortcutActions.EXTRA_OUTFIT_FOLDER_ID, folderId.toString())
        putExtra(LauncherShortcutActions.EXTRA_OUTFIT_NAME, outfitName.trim())
    }

    fun buildOpenFriendImIntent(
        context: Context,
        agentId: UUID,
        friendName: String,
    ): Intent = Intent(context, LauncherShortcutActivity::class.java).apply {
        action = LauncherShortcutActions.ACTION_OPEN_FRIEND_IM
        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        putExtra(LauncherShortcutActions.EXTRA_FRIEND_AGENT_ID, agentId.toString())
        putExtra(LauncherShortcutActions.EXTRA_FRIEND_NAME, friendName.trim())
    }

    fun buildOpenFriendProfileIntent(
        context: Context,
        agentId: UUID,
        friendName: String,
    ): Intent = Intent(context, LauncherShortcutActivity::class.java).apply {
        action = LauncherShortcutActions.ACTION_OPEN_FRIEND_PROFILE
        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        putExtra(LauncherShortcutActions.EXTRA_FRIEND_AGENT_ID, agentId.toString())
        putExtra(LauncherShortcutActions.EXTRA_FRIEND_NAME, friendName.trim())
    }

    fun buildTeleportLocationIntent(
        context: Context,
        regionName: String,
        x: Int,
        y: Int,
        z: Int,
        landmarkName: String,
    ): Intent = Intent(context, LauncherShortcutActivity::class.java).apply {
        action = LauncherShortcutActions.ACTION_TELEPORT_LANDMARK
        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        putExtra(LauncherShortcutActions.EXTRA_LANDMARK_REGION_NAME, regionName.trim())
        putExtra(LauncherShortcutActions.EXTRA_LANDMARK_X, x)
        putExtra(LauncherShortcutActions.EXTRA_LANDMARK_Y, y)
        putExtra(LauncherShortcutActions.EXTRA_LANDMARK_Z, z)
        putExtra(LauncherShortcutActions.EXTRA_LANDMARK_NAME, landmarkName.trim())
    }

    private fun truncateLabel(raw: String, maxChars: Int): String {
        val clean = raw.trim()
        return if (clean.length <= maxChars) clean else clean.take(maxChars - 1).trimEnd() + "…"
    }
}

/**
 * Publishes up to two dynamic Android launcher shortcuts via [ShortcutManagerCompat] whenever
 * `ViewerHost.savedAccounts` or `host.session.favoriteLandmarks` change.
 */
object LauncherShortcutPublisher {
    internal val MANAGED_DYNAMIC_SHORTCUT_IDS: Set<String> = setOf(
        LauncherShortcutActions.ID_DYNAMIC_SAVED_ACCOUNT,
        LauncherShortcutActions.ID_DYNAMIC_FAVORITE_LANDMARK,
    )

    internal fun <T> applyManagedDynamicShortcutUpdate(
        desiredIds: Set<String>,
        shortcuts: List<T>,
        removeDynamicShortcuts: (List<String>) -> Unit,
        addDynamicShortcuts: (List<T>) -> Unit,
    ) {
        val idsToRemove = MANAGED_DYNAMIC_SHORTCUT_IDS.filter { it !in desiredIds }
        if (idsToRemove.isNotEmpty()) {
            removeDynamicShortcuts(idsToRemove)
        }
        if (shortcuts.isNotEmpty()) {
            addDynamicShortcuts(shortcuts)
        }
    }

    fun publish(
        context: Context,
        savedAccounts: List<SavedAccountProfile>,
        favoriteLandmarks: List<InventoryItem>,
    ) {
        val launcherCap = runCatching {
            ShortcutManagerCompat.getMaxShortcutCountPerActivity(context)
        }.getOrDefault(LauncherShortcutPlanner.MAX_TOTAL_SHORTCUTS)
        val effectiveCap = if (launcherCap > 0) launcherCap else LauncherShortcutPlanner.MAX_TOTAL_SHORTCUTS
        val localized = LocalizedContextProvider.wrap(context)
        val specs = LauncherShortcutPlanner.planDynamicShortcuts(
            savedAccounts = savedAccounts,
            favoriteLandmarks = favoriteLandmarks,
            maxTotalShortcuts = effectiveCap,
            formatSwitchAccountLongLabel = { resident, gridLabel ->
                localized.getString(R.string.shortcut_switch_account_long, resident, gridLabel)
            },
            formatTeleportLandmarkLongLabel = { landmarkName ->
                localized.getString(R.string.shortcut_teleport_landmark_long, landmarkName)
            },
        )
        val shortcuts = specs.map { spec ->
            val launchIntent = Intent(context, LauncherShortcutActivity::class.java).apply {
                action = spec.action
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                for ((key, value) in spec.extras) {
                    putExtra(key, value)
                }
            }
            val iconRes = when (spec.iconKind) {
                ShortcutIconKind.ACCOUNT -> R.drawable.ic_shortcut_account
                ShortcutIconKind.LANDMARK -> R.drawable.ic_shortcut_landmark
                ShortcutIconKind.ROUTINE -> R.drawable.ic_shortcut_routine
            }
            ShortcutInfoCompat.Builder(context, spec.id)
                .setShortLabel(spec.shortLabel)
                .setLongLabel(spec.longLabel)
                .setRank(spec.rank)
                .setIcon(IconCompat.createWithResource(context, iconRes))
                .setIntent(launchIntent)
                .build()
        }
        val _ = runCatching {
            applyManagedDynamicShortcutUpdate(
                desiredIds = specs.mapTo(LinkedHashSet()) { it.id },
                shortcuts = shortcuts,
                removeDynamicShortcuts = { ids -> ShortcutManagerCompat.removeDynamicShortcuts(context, ids) },
                addDynamicShortcuts = { items ->
                    val _ = ShortcutManagerCompat.addDynamicShortcuts(context, items)
                },
            )
        }
    }

    fun isPinShortcutSupported(context: Context): Boolean = runCatching {
        ShortcutManagerCompat.isRequestPinShortcutSupported(context)
    }.getOrDefault(false)

    fun requestPinRoutineShortcut(
        context: Context,
        routine: QuickRoutine,
    ): Boolean {
        if (!isPinShortcutSupported(context)) return false
        val localized = LocalizedContextProvider.wrap(context)
        val spec = LauncherShortcutPlanner.planPinnedRoutineShortcut(
            routine = routine,
            formatLongLabel = { routineName ->
                localized.getString(R.string.shortcut_run_routine_long, routineName)
            },
        ) ?: return false
        val launchIntent = LauncherShortcutPlanner.buildRunRoutineIntent(
            context = context,
            routineId = routine.id,
            routineName = routine.name,
        )
        val shortcutInfo = ShortcutInfoCompat.Builder(context, spec.id)
            .setShortLabel(spec.shortLabel)
            .setLongLabel(spec.longLabel)
            .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_routine))
            .setIntent(launchIntent)
            .build()
        return runCatching {
            ShortcutManagerCompat.requestPinShortcut(context, shortcutInfo, null)
        }.getOrDefault(false)
    }

    fun reportUsed(
        context: Context,
        action: LauncherShortcutAction,
    ) {
        val shortcutId = when (action) {
            LauncherShortcutAction.TeleportHome -> LauncherShortcutActions.ID_STATIC_TELEPORT_HOME

            LauncherShortcutAction.UploadTexture -> LauncherShortcutActions.ID_STATIC_UPLOAD_TEXTURE

            is LauncherShortcutAction.SwitchAccount -> LauncherShortcutActions.ID_DYNAMIC_SAVED_ACCOUNT

            is LauncherShortcutAction.TeleportLandmark -> LauncherShortcutActions.ID_DYNAMIC_FAVORITE_LANDMARK

            is LauncherShortcutAction.RunRoutine -> LauncherShortcutPlanner.pinnedRoutineShortcutId(action.routineId)

            is LauncherShortcutAction.TeleportLocation,
            is LauncherShortcutAction.EquipOutfit,
            is LauncherShortcutAction.OpenFriendIm,
            is LauncherShortcutAction.OpenFriendProfile,
            -> return
        }
        val _ = runCatching {
            ShortcutManagerCompat.reportShortcutUsed(context, shortcutId)
        }
    }
}
