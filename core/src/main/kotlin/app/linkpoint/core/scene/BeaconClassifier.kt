package app.linkpoint.core.scene

import java.util.EnumSet

/**
 * Diagnostic 3D beacon categories matching Firestorm Viewer and the Official Second Life Viewer
 * (`World > Show > Beacons`).
 */
enum class BeaconCategory(
    val r: Float,
    val g: Float,
    val b: Float,
    val a: Float,
) {
    /** Touch-interactive scripted objects (`FLAGS_HANDLE_TOUCH`, `0x80`). */
    TOUCH_SCRIPTED(1.0f, 0.58f, 0.12f, 0.78f),

    /** Scripted objects (`FLAGS_SCRIPTED`, `0x04`). */
    SCRIPTED(1.0f, 0.22f, 0.22f, 0.78f),

    /** Physical objects (`FLAGS_USE_PHYSICS`, `0x01`). */
    PHYSICAL(0.20f, 0.92f, 0.35f, 0.78f),

    /** Active sound emitters (`sound != null && !sound.stopped`). */
    SOUND(0.98f, 0.90f, 0.18f, 0.78f),

    /** Particle emitters (`particles != null`). */
    PARTICLE(0.25f, 0.68f, 1.0f, 0.78f),

    /** Media-on-a-Prim / shared media objects. */
    MEDIA(0.88f, 0.30f, 0.98f, 0.78f),
}

/** A single world-space category beacon emitted by [BeaconClassifier.collectCategoryBeacons]. */
data class CategoryBeacon(
    val localId: Long,
    val category: BeaconCategory,
    val position: Vec3,
    val distanceSq: Float,
)

/**
 * Pure client-side classifier for Second Life diagnostic 3D beacons.
 *
 * Uses only already-replicated [SimObject] fields (`updateFlags`, `sound`, `particles`,
 * `mediaTextureIds`, `mediaEntries`, `mediaVersion`) without issuing extra network requests.
 */
object BeaconClassifier {
    /** Bit `0x00000001` in ObjectUpdate `UpdateFlags` (`FLAGS_USE_PHYSICS`). */
    const val FLAG_PHYSICAL: Long = 0x00000001L

    /** Bit `0x00000004` in ObjectUpdate `UpdateFlags` (`FLAGS_SCRIPTED`). */
    const val FLAG_SCRIPTED: Long = 0x00000004L

    /** Bit `0x00000080` in ObjectUpdate `UpdateFlags` (`FLAGS_HANDLE_TOUCH`). */
    const val FLAG_HANDLE_TOUCH: Long = 0x00000080L

    /** Bounded pool cap so crowded regions stay within mobile GPU budgets. */
    const val DEFAULT_MAX_BEACONS: Int = 64

    /** Deterministic priority order when an object matches multiple enabled categories. */
    private val PRIORITY_ORDER: List<BeaconCategory> = listOf(
        BeaconCategory.SOUND,
        BeaconCategory.PARTICLE,
        BeaconCategory.MEDIA,
        BeaconCategory.PHYSICAL,
        BeaconCategory.TOUCH_SCRIPTED,
        BeaconCategory.SCRIPTED,
    )

    /** Returns all [BeaconCategory] values matched by [obj]. */
    fun classify(obj: SimObject): Set<BeaconCategory> {
        val categories = EnumSet.noneOf(BeaconCategory::class.java)
        if ((obj.updateFlags and FLAG_SCRIPTED) != 0L) {
            categories.add(BeaconCategory.SCRIPTED)
        }
        if ((obj.updateFlags and FLAG_HANDLE_TOUCH) != 0L) {
            categories.add(BeaconCategory.TOUCH_SCRIPTED)
        }
        if ((obj.updateFlags and FLAG_PHYSICAL) != 0L) {
            categories.add(BeaconCategory.PHYSICAL)
        }
        val sound = obj.sound
        if (sound != null && !sound.stopped) {
            categories.add(BeaconCategory.SOUND)
        }
        if (obj.particles != null) {
            categories.add(BeaconCategory.PARTICLE)
        }
        if (hasMedia(obj)) {
            categories.add(BeaconCategory.MEDIA)
        }
        return categories
    }

    /** Returns true when [obj] carries shared media textures, entries, or a media version marker. */
    fun hasMedia(obj: SimObject): Boolean = obj.mediaTextureIds.any { it != FaceAppearance.NULL_ID } ||
        obj.mediaEntries.any { it != null } ||
        !obj.mediaVersion.isNullOrBlank()

    /**
     * Returns the highest-priority [BeaconCategory] matched by [obj] that is present in
     * [enabledCategories], or null if [obj] does not match any enabled category.
     */
    fun primaryCategory(obj: SimObject, enabledCategories: Set<BeaconCategory>): BeaconCategory? {
        if (enabledCategories.isEmpty()) return null
        for (cat in PRIORITY_ORDER) {
            if (cat !in enabledCategories) continue
            val matches = when (cat) {
                BeaconCategory.SCRIPTED -> (obj.updateFlags and FLAG_SCRIPTED) != 0L
                BeaconCategory.TOUCH_SCRIPTED -> (obj.updateFlags and FLAG_HANDLE_TOUCH) != 0L
                BeaconCategory.PHYSICAL -> (obj.updateFlags and FLAG_PHYSICAL) != 0L
                BeaconCategory.SOUND -> obj.sound?.let { !it.stopped } == true
                BeaconCategory.PARTICLE -> obj.particles != null
                BeaconCategory.MEDIA -> hasMedia(obj)
            }
            if (matches) return cat
        }
        return null
    }

    /** Returns true when [obj] is worn on a HUD attachment point (either root or child prim). */
    fun isHudAttachment(scene: SceneStore, obj: SimObject): Boolean {
        if (AttachmentPoint.isHud(obj.attachmentPoint)) return true
        val attachRoot = scene.attachmentRoot(obj) ?: return false
        return AttachmentPoint.isHud(attachRoot.attachmentPoint)
    }

    /**
     * Collects up to [maxBeacons] nearest world objects matching [enabledCategories], sorted by
     * ascending squared distance from [cameraPos]. Excludes avatars and worn HUD attachments.
     */
    fun collectCategoryBeacons(
        scene: SceneStore,
        cameraPos: Vec3,
        enabledCategories: Set<BeaconCategory>,
        maxRangeMeters: Float = Float.POSITIVE_INFINITY,
        maxBeacons: Int = DEFAULT_MAX_BEACONS,
    ): List<CategoryBeacon> {
        if (enabledCategories.isEmpty() || maxBeacons <= 0) return emptyList()
        val useRange = maxRangeMeters.isFinite() && maxRangeMeters > 0f
        val maxDistSq = if (useRange) maxRangeMeters * maxRangeMeters else Float.POSITIVE_INFINITY
        val matches = ArrayList<CategoryBeacon>()

        scene.forEachObject { obj ->
            if (obj.isAvatar) return@forEachObject
            if (isHudAttachment(scene, obj)) return@forEachObject
            val category = primaryCategory(obj, enabledCategories) ?: return@forEachObject
            val worldPos = scene.worldTransform(obj)?.first ?: return@forEachObject
            val dx = worldPos.x - cameraPos.x
            val dy = worldPos.y - cameraPos.y
            val dz = worldPos.z - cameraPos.z
            val distSq = dx * dx + dy * dy + dz * dz
            if (distSq > maxDistSq) return@forEachObject
            matches.add(
                CategoryBeacon(
                    localId = obj.localId,
                    category = category,
                    position = worldPos,
                    distanceSq = distSq,
                ),
            )
        }

        if (matches.size <= 1) return matches
        matches.sortBy { it.distanceSq }
        return if (matches.size > maxBeacons) matches.subList(0, maxBeacons).toList() else matches
    }
}
