package app.linkpoint.core.scene

import java.util.UUID

/** Shape parameters of a prim, already scaled to their natural units. */
data class PrimParams(
    /** 0x10 line, 0x20 circle, 0x30 alternating circle2, other values are treated as a line. */
    val pathCurve: Int = 0x10,
    /** Low nibble: 0 circle, 1 square, 2 isosceles triangle, 3 equilateral, 4 right triangle, 5 half circle. High nibble: hole shape. */
    val profileCurve: Int = 1,
    val pathBegin: Float = 0f,
    val pathEnd: Float = 1f,
    val pathScaleX: Float = 1f,
    val pathScaleY: Float = 1f,
    val shearX: Float = 0f,
    val shearY: Float = 0f,
    val twist: Float = 0f,
    val twistBegin: Float = 0f,
    val radiusOffset: Float = 0f,
    val taperX: Float = 0f,
    val taperY: Float = 0f,
    val revolutions: Float = 1f,
    val skew: Float = 0f,
    val profileBegin: Float = 0f,
    val profileEnd: Float = 1f,
    val profileHollow: Float = 0f,
)

enum class SculptKind { NONE, SCULPT, MESH }

data class SculptInfo(val assetId: UUID, val type: Int) {
    /** Sculpt type 5 marks a mesh asset; 1-4 are sculpt maps. */
    val kind: SculptKind get() = if ((type and 7) == 5) SculptKind.MESH else SculptKind.SCULPT
}

object PCode {
    const val PRIM = 9
    const val AVATAR = 47
    const val GRASS = 95
    const val NEW_TREE = 111
    const val PARTICLE_SYSTEM = 143
    const val TREE = 255

    fun isTree(pcode: Int): Boolean = pcode == TREE || pcode == NEW_TREE

    fun isGrass(pcode: Int): Boolean = pcode == GRASS

    fun isFoliage(pcode: Int): Boolean = isTree(pcode) || isGrass(pcode)
}

/** Values of the `ClickAction` byte sent in `ObjectUpdate` and `ObjectUpdateCompressed`. */
object ClickAction {
    const val TOUCH = 0
    const val SIT = 1
    const val BUY = 2
    const val PAY = 3
    const val OPEN = 4
    const val PLAY = 5
    const val OPEN_MEDIA = 6
    const val ZOOM = 7
    const val DISABLED = 8
    const val IGNORE = 9
}

/** Bits of the sound flags the simulator sends with an object's sound. */
object SoundFlags {
    const val LOOP = 0x01
    const val SYNC_MASTER = 0x02
    const val SYNC_SLAVE = 0x04
    const val SYNC_PENDING = 0x08
    const val QUEUE = 0x10
    const val STOP = 0x20
}

/** The sound an object plays ([radius] is the half-width of the cube, in metres, outside which it is silent; 0 means no limit). */
data class ObjectSound(val soundId: UUID, val gain: Float, val flags: Int, val radius: Float, val ownerId: UUID? = null) {
    val loops get() = flags and SoundFlags.LOOP != 0
    val stopped get() = flags and SoundFlags.STOP != 0
}

/** An object in the region as last described by the simulator. Fields the grid has not sent stay null. */
data class SimObject(
    val localId: Long,
    val fullId: UUID? = null,
    val parentId: Long = 0,
    /**
     * The attachment point this object is worn on, decoded from the ObjectUpdate
     * State byte ([AttachmentPoint.fromState]). Only meaningful when the object
     * is an attachment root (parented to an avatar); 0 = not attached / unknown.
     * HUD points are 31–38 ([AttachmentPoint.isHud]).
     */
    val attachmentPoint: Int = 0,
    /**
     * The inventory item UUID this attachment corresponds to, parsed from the
     * `ObjectUpdate` / `ObjectUpdateCompressed` `NameValue` `AttachItemID` field.
     * Null for non-attached objects or when the simulator omitted `AttachItemID`.
     */
    val attachItemId: UUID? = null,
    val pcode: Int = PCode.PRIM,
    /**
     * 1-byte species index decoded from `ObjectUpdate` `Data` or `ObjectUpdateCompressed`
     * species byte for [PCode.TREE], [PCode.NEW_TREE], and [PCode.GRASS] objects, or null
     * for non-foliage objects or when omitted by the simulator.
     */
    val treeSpecies: Int? = null,
    val clickAction: Int = ClickAction.TOUCH,
    val scale: Vec3 = Vec3(0.5f, 0.5f, 0.5f),
    /** Relative to the parent when [parentId] is non-zero, otherwise region-relative. */
    val position: Vec3 = Vec3.ZERO,
    val rotation: Quat = Quat.IDENTITY,
    val velocity: Vec3 = Vec3.ZERO,
    val acceleration: Vec3 = Vec3.ZERO,
    val angularVelocity: Vec3 = Vec3.ZERO,
    /** Simulator 4-float avatar foot collision plane `(nx, ny, nz, d)` where `n · p + d = 0`, or null for non-avatars. */
    val collisionPlane: Vec4? = null,
    /** Monotonic `System.nanoTime()` timestamp when the latest motion state was received by [SceneStore]. */
    val motionTimestampNanos: Long = 0L,
    val params: PrimParams = PrimParams(),
    val textures: TextureEntry? = null,
    /**
     * Per-face base glTF material UUIDs, in face order, from the ObjectUpdate
     * ExtraParams PARAMS_RENDER_MATERIAL (0x80) block (design §6, step 3b).
     * A null UUID (0,0) means that face has no material; faces past the end of
     * the list have none either. Empty when the simulator sent no such block.
     */
    val materialIds: List<UUID> = emptyList(),
    /**
     * Per-face media texture UUIDs, in face order (design §6, media rule; pinned
     * official viewer cf58687, llvovolume.cpp rebuildGeom :5851–5867 + registerFace
     * :5440–5446): the texture id of the media playing on that face, or the null
     * UUID (0,0) when the face has no media. Faces past the end of the list have
     * none either. Empty until the Phase 5 media subsystem (ObjectMedia) populates
     * it — the override rule in [effectiveBaseColorTexture] / [effectiveSlotTexture]
     * and the refreshTextures plumbing are built now; the producer is the gap.
     * How Phase 5 obtains the per-face media texture id (ObjectMedia data) is
     * that phase's design task, not settled here.
     */
    val mediaTextureIds: List<UUID> = emptyList(),
    /**
     * The per-face media entries from the last ObjectMedia cap response, in
     * face order (design §6, Phase 5 playback): the entry is what the
     * playback state machine reads (home/current URL, auto_play/auto_loop,
     * controls, width/height, whitelist, perms). Parallel to
     * [mediaTextureIds]; null where the face has no media. Empty until the
     * first fetch lands.
     */
    val mediaEntries: List<MediaEntry?> = emptyList(),
    /**
     * The media-version string from the ObjectUpdate `MediaURL` field
     * (design §6, Phase 5): `x-mv:<10-digit version>/<update uuid>`, or null
     * when the simulator sent none. It is NOT a playable URL — it is the
     * trigger for the ObjectMedia cap fetch, which returns the per-face media
     * entries. The version is compared with [ObjectMedia.isNewerVersion];
     * only a strictly newer version is fetched.
     */
    val mediaVersion: String? = null,
    /**
     * Light parameters from the ObjectUpdate ExtraParams PARAMS_LIGHT (0x20)
     * block (design §6, E-3). Null when the simulator sent no such block —
     * the object is not a light.
     */
    val light: LightParams? = null,
    /**
     * Spot/projection parameters from ExtraParams PARAMS_LIGHT_IMAGE (0x40)
     * (design §6, E-3). Null when absent; a light is a spot iff this is
     * present with a non-null texture.
     */
    val lightImage: LightImageParams? = null,
    /**
     * Reflection probe parameters from ExtraParams `PARAMS_REFLECTION_PROBE` (0x90).
     * Null when the simulator sent no such block — the object is not a reflection probe.
     */
    val reflectionProbe: ReflectionProbeParams? = null,
    val sculpt: SculptInfo? = null,
    val hasFlexible: Boolean = false,
    val flexible: FlexibleParams? = null,
    val textureAnim: TextureAnimParams? = null,
    val isAnimesh: Boolean = false,
    val ownerId: UUID? = null,
    val text: String? = null,
    /** Packed ARGB (`0xAARRGGBB`) hover-text color decoded from the 4-byte RGBA `TextColor` field. */
    val textColor: Int = DEFAULT_TEXT_COLOR,
    val particles: ParticleParams? = null,
    val updateFlags: Long = 0,
    val sound: ObjectSound? = null,
    val physicsData: ObjectPhysicsData? = null,
    val costData: ObjectCostData? = null,
    /** Unsigned 32-bit wire `CRC` from `ObjectUpdate` / `ObjectUpdateCompressed`. */
    val crc: Long = 0L,
) {
    val isAvatar get() = pcode == PCode.AVATAR

    val isTree: Boolean get() = PCode.isTree(pcode)

    val isGrass: Boolean get() = PCode.isGrass(pcode)

    val isFoliage: Boolean get() = PCode.isFoliage(pcode)

    /** True when the simulator flagged this object as temporary-on-rez (`FLAGS_TEMPORARY_ON_REZ`, e.g. `llAttachToAvatarTemp`). */
    val isTemporaryOnRez: Boolean get() = (updateFlags and FLAGS_TEMPORARY_ON_REZ) != 0L

    /** True when the object carries non-blank, non-water-marker hover text with non-zero alpha. */
    val hasVisibleHoverText: Boolean
        get() = !text.isNullOrBlank() &&
            (textColor ushr 24) != 0 &&
            !WaterPrim.isWaterMarker(text)

    /** True when the object carries PARAMS_LIGHT (design §6, E-3). */
    val isLight get() = light != null

    /** True when the light has a projection texture (design §6, E-3). */
    val isSpotlight get() = light != null && lightImage?.isSpotlight == true

    /** True when the object carries `PARAMS_REFLECTION_PROBE` (0x90). */
    val isReflectionProbe get() = reflectionProbe != null

    /**
     * Resolves the number of texture/material faces on this object:
     * - When [meshFaceCount] is provided and positive (from decoded [LlMesh] geometry), uses it.
     * - Sculpted prims always have 1 face.
     * - Mesh objects without decoded geometry fall back to the highest observed face index
     *   in [materialIds] / [textures], or [DEFAULT_MAX_FACES] (8) when unknown.
     * - Parametric prims derive their exact face count from [PrimVolume.build].
     */
    fun resolvedFaceCount(meshFaceCount: Int? = null): Int {
        if (meshFaceCount != null && meshFaceCount > 0) return meshFaceCount
        if (isTree) return FoliageMeshGenerator.TREE_FACE_COUNT
        if (isGrass) return FoliageMeshGenerator.GRASS_FACE_COUNT
        return when (sculpt?.kind) {
            SculptKind.SCULPT -> 1

            SculptKind.MESH -> {
                val explicitMax = textures?.explicitFaces?.maxOrNull()?.plus(1) ?: 0
                val inferred = maxOf(materialIds.size, explicitMax)
                if (inferred > 0) inferred else DEFAULT_MAX_FACES
            }

            else -> PrimVolume.build(params, detail = 4).faces.size.coerceAtLeast(1)
        }
    }

    /** True when linear velocity, acceleration, or angular velocity is non-negligible. */
    fun hasNonZeroKinematics(): Boolean = velocity.dot(velocity) > KINEMATICS_EPS_SQ ||
        acceleration.dot(acceleration) > KINEMATICS_EPS_SQ ||
        angularVelocity.dot(angularVelocity) > KINEMATICS_EPS_SQ

    companion object {
        const val FLAGS_TEMPORARY_ON_REZ: Long = 0x20000000L
        const val DEFAULT_MAX_FACES: Int = 8
        const val DEFAULT_TEXT_COLOR: Int = 0xFFFFFFFF.toInt()
        private const val KINEMATICS_EPS_SQ = 1e-6f
    }
}

/** One entry from an `ObjectUpdateCached` packet (`ID`, `CRC`, `UpdateFlags`). */
data class CachedObjectRef(
    val localId: Long,
    val crc: Long,
    val updateFlags: Long,
)

/** A change reported by a decoded update message. */
sealed class ObjectChange {
    data class Full(val obj: SimObject) : ObjectChange()

    /** Motion only (terse update); [textures] is set when the update carried a new texture entry. */
    data class Motion(
        val localId: Long,
        val position: Vec3,
        val rotation: Quat,
        val isAvatar: Boolean,
        val textures: TextureEntry?,
        val velocity: Vec3 = Vec3.ZERO,
        val acceleration: Vec3 = Vec3.ZERO,
        val angularVelocity: Vec3 = Vec3.ZERO,
        val collisionPlane: Vec4? = null,
        val motionTimestampNanos: Long = 0L,
        val attachmentPoint: Int = 0,
    ) : ObjectChange()
    data class Killed(val localId: Long) : ObjectChange()

    /** Objects announced by `ObjectUpdateCached`; each entry's CRC is checked against live scene state and, on a hit, its UpdateFlags are adopted. */
    data class NeedsFull(val entries: List<CachedObjectRef>) : ObjectChange()
}
