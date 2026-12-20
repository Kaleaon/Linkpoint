package app.linkpoint.viewer.world.shared

import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.HudLayout
import app.linkpoint.core.scene.HudPrimPlacement
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.viewer.world.HudOption
import app.linkpoint.viewer.world.MultiHudState
import app.linkpoint.viewer.world.WornHudIdentity
import java.util.UUID

/** Shared worn-HUD discovery and auto-display/detach tracker for Filament and OpenGL ES. */
class SharedWornHudTracker(
    private val scene: SceneStore,
    private val knownName: (UUID) -> String?,
) {
    private var lastWornHudIds: Set<Long> = emptySet()
    private var lastOwnLocalId: Long? = null

    fun discoverWornHuds(ownLocalId: Long): List<HudOption> = scene.wornHudCandidates(ownLocalId).mapNotNull { o ->
        val point = AttachmentPoint.of(o.attachmentPoint) ?: return@mapNotNull null
        val name = o.fullId?.let(knownName)
        if (name != null && name.startsWith("#")) return@mapNotNull null
        val placements = scene.members(o).mapNotNull { member ->
            val rel = scene.relativeTransform(member, o) ?: return@mapNotNull null
            HudPrimPlacement(member, rel.first, rel.second)
        }
        val extents = HudLayout.extents(placements)
        val widthMeters = extents?.sizeY?.takeIf { it.isFinite() && it > 0f }
            ?: o.scale.y.takeIf { it.isFinite() && it > 0f }
        val heightMeters = extents?.sizeZ?.takeIf { it.isFinite() && it > 0f }
            ?: o.scale.z.takeIf { it.isFinite() && it > 0f }
        HudOption(
            localId = o.localId,
            pointId = o.attachmentPoint,
            label = name ?: "HUD · ${point.name}",
            pointName = point.name,
            attachItemId = o.attachItemId,
            fullId = o.fullId,
            widthMeters = widthMeters,
            heightMeters = heightMeters,
        )
    }

    fun update(
        ownLocalId: Long?,
        currentDisplayedHudId: Long?,
        onWornHudsChanged: (List<HudOption>) -> Unit,
        onSelectHud: (Long?) -> Unit,
    ) {
        if (ownLocalId == null) {
            onWornHudsChanged(emptyList())
            lastWornHudIds = emptySet()
            return
        }
        val list = discoverWornHuds(ownLocalId)
        onWornHudsChanged(list)
        val ids = list.map { it.localId }.toSet()
        if (currentDisplayedHudId != null && currentDisplayedHudId !in ids) {
            onSelectHud(null)
        } else if (currentDisplayedHudId == null && lastWornHudIds.isEmpty() && ids.size == 1) {
            onSelectHud(ids.first())
        }
        lastWornHudIds = ids
    }

    fun updateMultiHud(
        ownLocalId: Long?,
        multiHudState: MultiHudState,
        onWornHudsChanged: (List<HudOption>) -> Unit,
        onVisibilityChanged: () -> Unit,
    ) {
        if (ownLocalId == null) {
            lastOwnLocalId = null
            onWornHudsChanged(emptyList())
            val cleared = multiHudState.clearWornTracking()
            lastWornHudIds = emptySet()
            if (cleared) {
                onVisibilityChanged()
            }
            return
        }
        var visibilityChanged = false
        if (lastOwnLocalId != null && lastOwnLocalId != ownLocalId) {
            if (multiHudState.clearWornTracking()) {
                visibilityChanged = true
            }
            lastWornHudIds = emptySet()
        }
        lastOwnLocalId = ownLocalId
        val list = discoverWornHuds(ownLocalId)
        onWornHudsChanged(list)
        val identities = list.map {
            WornHudIdentity(
                localId = it.localId,
                attachItemId = it.attachItemId,
                fullId = it.fullId,
            )
        }
        lastWornHudIds = list.map { it.localId }.toSet()
        if (multiHudState.reconcileWornHuds(identities) || visibilityChanged) {
            onVisibilityChanged()
        }
    }
}
