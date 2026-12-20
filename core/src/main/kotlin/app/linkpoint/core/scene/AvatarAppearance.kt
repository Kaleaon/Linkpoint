package app.linkpoint.core.scene

import app.linkpoint.core.model.WearableType
import java.util.UUID

/**
 * Second Life / OpenSim avatar appearance, Bakes on Mesh (BoM) texture resolution,
 * and built-in animation state classification.
 *
 * Face indices and sentinel UUIDs follow the official viewer's
 * `LLAvatarAppearanceDefines` (`llavatarappearancedefines.h`).
 */
object AvatarTextureSlots {
    // Official `EBakedTextureIndex` (0..10) used in `AgentCachedTexture` / `AgentSetAppearance.WearableData`.
    const val BAKED_HEAD = 0
    const val BAKED_UPPER = 1
    const val BAKED_LOWER = 2
    const val BAKED_EYES = 3
    const val BAKED_SKIRT = 4
    const val BAKED_HAIR = 5
    const val BAKED_LEFTARM = 6
    const val BAKED_LEFTLEG = 7
    const val BAKED_AUX1 = 8
    const val BAKED_AUX2 = 9
    const val BAKED_AUX3 = 10

    // Official `ETextureIndex` (0..44) constants from `LLAvatarAppearanceDefines`.
    const val HEAD_BODYPAINT = 0
    const val UPPER_SHIRT = 1
    const val LOWER_PANTS = 2
    const val EYES_IRIS = 3
    const val HAIR = 4
    const val UPPER_BODYPAINT = 5
    const val LOWER_BODYPAINT = 6
    const val LOWER_SHOES = 7
    const val HEAD_BAKED = 8
    const val UPPER_BAKED = 9
    const val LOWER_BAKED = 10
    const val EYES_BAKED = 11
    const val LOWER_SOCKS = 12
    const val UPPER_JACKET = 13
    const val LOWER_JACKET = 14
    const val UPPER_GLOVES = 15
    const val UPPER_UNDERSHIRT = 16
    const val LOWER_UNDERPANTS = 17
    const val SKIRT = 18
    const val SKIRT_BAKED = 19
    const val HAIR_BAKED = 20
    const val LOWER_ALPHA = 21
    const val UPPER_ALPHA = 22
    const val HEAD_ALPHA = 23
    const val EYES_ALPHA = 24
    const val HAIR_ALPHA = 25
    const val HEAD_TATTOO = 26
    const val UPPER_TATTOO = 27
    const val LOWER_TATTOO = 28
    const val HEAD_UNIVERSAL_TATTOO = 29
    const val UPPER_UNIVERSAL_TATTOO = 30
    const val LOWER_UNIVERSAL_TATTOO = 31
    const val SKIRT_UNIVERSAL_TATTOO = 32
    const val HAIR_UNIVERSAL_TATTOO = 33
    const val EYES_UNIVERSAL_TATTOO = 34
    const val LEFT_ARM_UNIVERSAL_TATTOO = 35
    const val LEFT_LEG_UNIVERSAL_TATTOO = 36
    const val AUX1_UNIVERSAL_TATTOO = 37
    const val AUX2_UNIVERSAL_TATTOO = 38
    const val AUX3_UNIVERSAL_TATTOO = 39
    const val LEFTARM_BAKED = 40
    const val LEFTLEG_BAKED = 41
    const val AUX1_BAKED = 42
    const val AUX2_BAKED = 43
    const val AUX3_BAKED = 44
    const val NUM_INDICES = 45

    /** Canonical metadata for one wearable texture slot in `LLAvatarAppearanceDefines::ETextureIndex`. */
    data class WearableSlotEntry(
        val teIndex: Int,
        val wearableType: WearableType,
        val bakedIndex: Int,
        val isAlphaMask: Boolean = false,
        val label: String,
    )

    /**
     * Canonical registry of all 34 wearable texture slots across the 15 textured wearable types.
     * Together with the 11 baked slots in [BAKED_INDEX_TO_SLOT], this covers all 45 official
     * `ETextureIndex` slots (`0..44`) without gaps or collisions.
     */
    val WEARABLE_SLOTS: List<WearableSlotEntry> = listOf(
        WearableSlotEntry(HEAD_BODYPAINT, WearableType.SKIN, BAKED_HEAD, label = "Head Texture"),
        WearableSlotEntry(UPPER_BODYPAINT, WearableType.SKIN, BAKED_UPPER, label = "Upper Body Texture"),
        WearableSlotEntry(LOWER_BODYPAINT, WearableType.SKIN, BAKED_LOWER, label = "Lower Body Texture"),
        WearableSlotEntry(HAIR, WearableType.HAIR, BAKED_HAIR, label = "Hair Texture"),
        WearableSlotEntry(EYES_IRIS, WearableType.EYES, BAKED_EYES, label = "Iris Texture"),
        WearableSlotEntry(UPPER_SHIRT, WearableType.SHIRT, BAKED_UPPER, label = "Shirt Fabric"),
        WearableSlotEntry(LOWER_PANTS, WearableType.PANTS, BAKED_LOWER, label = "Pants Fabric"),
        WearableSlotEntry(LOWER_SHOES, WearableType.SHOES, BAKED_LOWER, label = "Shoes Fabric"),
        WearableSlotEntry(LOWER_SOCKS, WearableType.SOCKS, BAKED_LOWER, label = "Socks Fabric"),
        WearableSlotEntry(UPPER_JACKET, WearableType.JACKET, BAKED_UPPER, label = "Upper Jacket Fabric"),
        WearableSlotEntry(LOWER_JACKET, WearableType.JACKET, BAKED_LOWER, label = "Lower Jacket Fabric"),
        WearableSlotEntry(UPPER_GLOVES, WearableType.GLOVES, BAKED_UPPER, label = "Gloves Fabric"),
        WearableSlotEntry(UPPER_UNDERSHIRT, WearableType.UNDERSHIRT, BAKED_UPPER, label = "Undershirt Fabric"),
        WearableSlotEntry(LOWER_UNDERPANTS, WearableType.UNDERPANTS, BAKED_LOWER, label = "Underpants Fabric"),
        WearableSlotEntry(SKIRT, WearableType.SKIRT, BAKED_SKIRT, label = "Skirt Fabric"),
        WearableSlotEntry(HEAD_TATTOO, WearableType.TATTOO, BAKED_HEAD, label = "Head Tattoo"),
        WearableSlotEntry(UPPER_TATTOO, WearableType.TATTOO, BAKED_UPPER, label = "Upper Body Tattoo"),
        WearableSlotEntry(LOWER_TATTOO, WearableType.TATTOO, BAKED_LOWER, label = "Lower Body Tattoo"),
        WearableSlotEntry(HEAD_ALPHA, WearableType.ALPHA, BAKED_HEAD, isAlphaMask = true, label = "Head Alpha"),
        WearableSlotEntry(UPPER_ALPHA, WearableType.ALPHA, BAKED_UPPER, isAlphaMask = true, label = "Upper Body Alpha"),
        WearableSlotEntry(LOWER_ALPHA, WearableType.ALPHA, BAKED_LOWER, isAlphaMask = true, label = "Lower Body Alpha"),
        WearableSlotEntry(EYES_ALPHA, WearableType.ALPHA, BAKED_EYES, isAlphaMask = true, label = "Eye Alpha"),
        WearableSlotEntry(HAIR_ALPHA, WearableType.ALPHA, BAKED_HAIR, isAlphaMask = true, label = "Hair Alpha"),
        WearableSlotEntry(HEAD_UNIVERSAL_TATTOO, WearableType.UNIVERSAL, BAKED_HEAD, label = "Head Universal"),
        WearableSlotEntry(UPPER_UNIVERSAL_TATTOO, WearableType.UNIVERSAL, BAKED_UPPER, label = "Upper Body Universal"),
        WearableSlotEntry(LOWER_UNIVERSAL_TATTOO, WearableType.UNIVERSAL, BAKED_LOWER, label = "Lower Body Universal"),
        WearableSlotEntry(SKIRT_UNIVERSAL_TATTOO, WearableType.UNIVERSAL, BAKED_SKIRT, label = "Skirt Universal"),
        WearableSlotEntry(HAIR_UNIVERSAL_TATTOO, WearableType.UNIVERSAL, BAKED_HAIR, label = "Hair Universal"),
        WearableSlotEntry(EYES_UNIVERSAL_TATTOO, WearableType.UNIVERSAL, BAKED_EYES, label = "Eyes Universal"),
        WearableSlotEntry(LEFT_ARM_UNIVERSAL_TATTOO, WearableType.UNIVERSAL, BAKED_LEFTARM, label = "Left Arm Universal"),
        WearableSlotEntry(LEFT_LEG_UNIVERSAL_TATTOO, WearableType.UNIVERSAL, BAKED_LEFTLEG, label = "Left Leg Universal"),
        WearableSlotEntry(AUX1_UNIVERSAL_TATTOO, WearableType.UNIVERSAL, BAKED_AUX1, label = "Aux 1 Universal"),
        WearableSlotEntry(AUX2_UNIVERSAL_TATTOO, WearableType.UNIVERSAL, BAKED_AUX2, label = "Aux 2 Universal"),
        WearableSlotEntry(AUX3_UNIVERSAL_TATTOO, WearableType.UNIVERSAL, BAKED_AUX3, label = "Aux 3 Universal"),
    )

    private val WEARABLE_SLOTS_BY_INDEX: Map<Int, WearableSlotEntry> = WEARABLE_SLOTS.associateBy { it.teIndex }
    private val WEARABLE_SLOTS_BY_TYPE: Map<WearableType, List<WearableSlotEntry>> = WEARABLE_SLOTS.groupBy { it.wearableType }
    private val WEARABLE_SLOTS_BY_BAKED: Map<Int, List<WearableSlotEntry>> = WEARABLE_SLOTS.groupBy { it.bakedIndex }
    private val WEARABLE_SLOTS_BY_BAKED_AND_TYPE: Map<Pair<Int, WearableType>, List<WearableSlotEntry>> =
        WEARABLE_SLOTS.groupBy { it.bakedIndex to it.wearableType }

    /** Maps `EBakedTextureIndex` (0..10, used in `AgentCachedTexture` / `AgentSetAppearance.WearableData`) to `TextureEntry` face slot. */
    val BAKED_INDEX_TO_SLOT: IntArray = intArrayOf(
        HEAD_BAKED, // 0 = BAKED_HEAD
        UPPER_BAKED, // 1 = BAKED_UPPER
        LOWER_BAKED, // 2 = BAKED_LOWER
        EYES_BAKED, // 3 = BAKED_EYES
        SKIRT_BAKED, // 4 = BAKED_SKIRT
        HAIR_BAKED, // 5 = BAKED_HAIR
        LEFTARM_BAKED, // 6 = BAKED_LEFTARM
        LEFTLEG_BAKED, // 7 = BAKED_LEFTLEG
        AUX1_BAKED, // 8 = BAKED_AUX1
        AUX2_BAKED, // 9 = BAKED_AUX2
        AUX3_BAKED, // 10 = BAKED_AUX3
    )

    /** All 45 official `ETextureIndex` slot integers (`0..44`) across wearable and baked channels. */
    val ALL_TEXTURE_INDICES: Set<Int> = (WEARABLE_SLOTS.map { it.teIndex } + BAKED_INDEX_TO_SLOT.toList()).toSet()

    fun bakedIndexToSlot(bakedIndex: Int): Int? = if (bakedIndex in BAKED_INDEX_TO_SLOT.indices) BAKED_INDEX_TO_SLOT[bakedIndex] else null

    fun slotByIndex(teIndex: Int): WearableSlotEntry? = WEARABLE_SLOTS_BY_INDEX[teIndex]

    fun wearableSlotsFor(wearableType: WearableType): List<WearableSlotEntry> = WEARABLE_SLOTS_BY_TYPE[wearableType].orEmpty()

    fun wearableSlotsForBakedLayer(bakedIndex: Int): List<WearableSlotEntry> = WEARABLE_SLOTS_BY_BAKED[bakedIndex].orEmpty()

    fun wearableSlotsFor(bakedIndex: Int, wearableType: WearableType): List<WearableSlotEntry> = WEARABLE_SLOTS_BY_BAKED_AND_TYPE[bakedIndex to wearableType].orEmpty()

    /** Official `IMG_INVISIBLE`: fully hides the avatar/attachment face. */
    val IMG_INVISIBLE: UUID = UUID.fromString("38b86f85-2575-52a9-a531-23108d8da837")

    /** Official `TEXTURE_TRANSPARENT`: Second Life's built-in 100% transparent prim/attachment texture. */
    val IMG_TRANSPARENT: UUID = UUID.fromString("8dcd4a48-2d37-4909-9f78-f7a9eb4ef903")

    /** Official `IMG_DEFAULT_AVATAR`: default fallback avatar texture. */
    val IMG_DEFAULT_AVATAR: UUID = UUID.fromString("c228d1cf-4b5d-4ba8-84f4-899a0796aa97")

    /** Official Bakes on Mesh (`IMG_USE_BAKED_*`) sentinel UUIDs mapped to their avatar TE slot. */
    val BOM_HEAD: UUID = UUID.fromString("5a9f4a74-30f2-821c-b88d-70499d3e7a83")
    val BOM_UPPER: UUID = UUID.fromString("ae2de45c-d252-50b8-5c6e-19f39ce79317")
    val BOM_LOWER: UUID = UUID.fromString("24daea5f-0539-cfcf-047f-fbc40b2786ba")
    val BOM_EYES: UUID = UUID.fromString("52cc6bb6-2ee5-e632-d3ad-50197b1dcb8a")
    val BOM_SKIRT: UUID = UUID.fromString("43529ce8-7faa-ad92-165a-bc4078371687")
    val BOM_HAIR: UUID = UUID.fromString("09aac1fb-6bce-0bee-7d44-caac6dbb6c63")
    val BOM_LEFTARM: UUID = UUID.fromString("ff62763f-d60a-9855-890b-0c96f8f8cd98")
    val BOM_LEFTLEG: UUID = UUID.fromString("8e915e25-31d1-cc95-ae08-d58a47489fd0")
    val BOM_AUX1: UUID = UUID.fromString("9742065b-19b5-297c-858a-29711d539043")
    val BOM_AUX2: UUID = UUID.fromString("03642e83-2bd1-4eb9-34b4-4c47ed586d2d")
    val BOM_AUX3: UUID = UUID.fromString("edd51b77-fc10-ce7a-4b3d-011dfc349e4f")

    val BOM_UUID_TO_SLOT: Map<UUID, Int> = mapOf(
        BOM_HEAD to HEAD_BAKED,
        BOM_UPPER to UPPER_BAKED,
        BOM_LOWER to LOWER_BAKED,
        BOM_EYES to EYES_BAKED,
        BOM_SKIRT to SKIRT_BAKED,
        BOM_HAIR to HAIR_BAKED,
        BOM_LEFTARM to LEFTARM_BAKED,
        BOM_LEFTLEG to LEFTLEG_BAKED,
        BOM_AUX1 to AUX1_BAKED,
        BOM_AUX2 to AUX2_BAKED,
        BOM_AUX3 to AUX3_BAKED,
    )

    /** Classic fallback slot order when a baked slot has not landed yet on legacy sims. */
    val FALLBACK_SLOTS: Map<Int, List<Int>> = mapOf(
        HEAD_BAKED to listOf(HEAD_BODYPAINT),
        UPPER_BAKED to listOf(UPPER_SHIRT, UPPER_BODYPAINT),
        LOWER_BAKED to listOf(LOWER_PANTS, LOWER_BODYPAINT),
        EYES_BAKED to listOf(EYES_IRIS),
        HAIR_BAKED to listOf(HAIR),
        SKIRT_BAKED to listOf(SKIRT),
    )

    /** Metadata describing one of the 11 official Bakes on Mesh composite channels. */
    data class BomChannelSpec(
        val bakedSlot: Int,
        val label: String,
        val shortLabel: String,
        val sentinelUuid: UUID,
    )

    /** All 11 official Second Life / OpenSim Bakes on Mesh channels in canonical display order. */
    val BOM_CHANNELS: List<BomChannelSpec> = listOf(
        BomChannelSpec(HEAD_BAKED, "Head", "Head", BOM_HEAD),
        BomChannelSpec(UPPER_BAKED, "Upper Body", "Upper", BOM_UPPER),
        BomChannelSpec(LOWER_BAKED, "Lower Body", "Lower", BOM_LOWER),
        BomChannelSpec(EYES_BAKED, "Eyes", "Eyes", BOM_EYES),
        BomChannelSpec(SKIRT_BAKED, "Skirt", "Skirt", BOM_SKIRT),
        BomChannelSpec(HAIR_BAKED, "Hair", "Hair", BOM_HAIR),
        BomChannelSpec(LEFTARM_BAKED, "Left Arm", "L. Arm", BOM_LEFTARM),
        BomChannelSpec(LEFTLEG_BAKED, "Left Leg", "L. Leg", BOM_LEFTLEG),
        BomChannelSpec(AUX1_BAKED, "Aux 1", "Aux 1", BOM_AUX1),
        BomChannelSpec(AUX2_BAKED, "Aux 2", "Aux 2", BOM_AUX2),
        BomChannelSpec(AUX3_BAKED, "Aux 3", "Aux 3", BOM_AUX3),
    )

    /** Return the set of `*_BAKED` `ETextureIndex` slots affected by [wearableType]. */
    fun affectedBakedSlots(wearableType: WearableType): Set<Int> = WEARABLE_SLOTS_BY_TYPE[wearableType]
        .orEmpty()
        .mapNotNullTo(LinkedHashSet()) { bakedIndexToSlot(it.bakedIndex) }

    fun isUnsetTexture(id: UUID): Boolean = id == FaceAppearance.NULL_ID || id == IMG_DEFAULT_AVATAR

    /** True for built-in fully transparent textures (`IMG_INVISIBLE` and `IMG_TRANSPARENT`). */
    fun isInvisibleTexture(id: UUID?): Boolean = id == IMG_INVISIBLE || id == IMG_TRANSPARENT

    /** True for any of the 11 official Bakes on Mesh (`IMG_USE_BAKED_*`) sentinel UUIDs. */
    fun isBomSentinel(id: UUID?): Boolean = id != null && id in BOM_UUID_TO_SLOT
}

/**
 * Per-animation source pairing decoded from an `AvatarAnimation` (High 20) packet, preserving
 * the positional relationship between each playing animation UUID, its sequence ID, and its
 * optional source object UUID without deduplicating sources across animations.
 */
data class AvatarAnimationSourceEntry(
    val animationId: UUID,
    val sequenceId: Int,
    val sourceObjectId: UUID? = null,
)

/**
 * Latest appearance and animation state for one avatar in the current region,
 * populated from `AvatarAppearance` (Low 158), `AvatarAnimation` (High 20), and
 * avatar `ObjectUpdate` messages.
 */
data class AvatarAppearanceState(
    val avatarId: UUID,
    val textures: TextureEntry? = null,
    val textureEntryBytes: ByteArray = ByteArray(0),
    val visualParams: ByteArray = ByteArray(0),
    val appearanceVersion: Int = 0,
    val cofVersion: Int = 0,
    val hoverHeight: Vec3 = Vec3.ZERO,
    val animations: List<UUID> = emptyList(),
    val animationSources: List<UUID> = emptyList(),
    val attachments: List<Pair<UUID, Int>> = emptyList(),
    val revision: Long = 0,
    val serverVisualParamsReceived: Boolean = false,
    val authoritativeTexturesReceived: Boolean = false,
    val authoritativeAppearanceReceived: Boolean = false,
    val animationSequences: List<Pair<UUID, Int>> = animations.mapIndexed { index, id -> id to index },
    val animationEntries: List<AvatarAnimationSourceEntry> = emptyList(),
    val persistedVisualParams: ByteArray = visualParams,
) {
    override fun equals(other: Any?): Boolean = other is AvatarAppearanceState &&
        avatarId == other.avatarId &&
        revision == other.revision &&
        appearanceVersion == other.appearanceVersion &&
        cofVersion == other.cofVersion &&
        hoverHeight == other.hoverHeight &&
        animations == other.animations &&
        animationSources == other.animationSources &&
        attachments == other.attachments &&
        animationSequences == other.animationSequences &&
        animationEntries == other.animationEntries &&
        serverVisualParamsReceived == other.serverVisualParamsReceived &&
        authoritativeTexturesReceived == other.authoritativeTexturesReceived &&
        authoritativeAppearanceReceived == other.authoritativeAppearanceReceived &&
        textureEntryBytes.contentEquals(other.textureEntryBytes) &&
        visualParams.contentEquals(other.visualParams) &&
        persistedVisualParams.contentEquals(other.persistedVisualParams)

    override fun hashCode(): Int {
        var h = avatarId.hashCode()
        h = 31 * h + revision.hashCode()
        h = 31 * h + appearanceVersion
        h = 31 * h + cofVersion
        h = 31 * h + hoverHeight.hashCode()
        h = 31 * h + animations.hashCode()
        h = 31 * h + animationSources.hashCode()
        h = 31 * h + attachments.hashCode()
        h = 31 * h + animationSequences.hashCode()
        h = 31 * h + animationEntries.hashCode()
        h = 31 * h + serverVisualParamsReceived.hashCode()
        h = 31 * h + authoritativeTexturesReceived.hashCode()
        h = 31 * h + authoritativeAppearanceReceived.hashCode()
        h = 31 * h + textureEntryBytes.contentHashCode()
        h = 31 * h + visualParams.contentHashCode()
        h = 31 * h + persistedVisualParams.contentHashCode()
        return h
    }
}

/** Result of resolving a texture UUID against an owning avatar's baked appearance. */
data class ResolvedAvatarTexture(
    /** Concrete texture UUID to download, or null if none / blank / invisible. */
    val textureId: UUID?,
    /** True when the input UUID was a Bakes on Mesh (`IMG_USE_BAKED_*`) sentinel. */
    val isBom: Boolean,
    /** True when the face resolved to `IMG_INVISIBLE` and must be hidden. */
    val isInvisible: Boolean,
    /** The avatar baked slot index when [isBom] is true, else null. */
    val bomSlot: Int? = null,
)

object AvatarAppearanceResolver {
    /** Look up the concrete texture UUID for one avatar baked slot, checking both [state] and [avatarObjectTextures]. */
    fun bakedTextureFor(
        slot: Int,
        state: AvatarAppearanceState?,
        avatarObjectTextures: TextureEntry?,
    ): UUID? {
        fun lookup(te: TextureEntry?, faceIndex: Int): UUID? {
            if (te == null) return null
            val id = te.face(faceIndex).textureId
            return if (AvatarTextureSlots.isUnsetTexture(id) || id == FaceAppearance.BLANK_ID) null else id
        }

        val fallbackObjectTextures = if (state?.authoritativeTexturesReceived == true) null else avatarObjectTextures

        // 1. Primary baked slot from AvatarAppearance, then avatar ObjectUpdate TE (pre-appearance only).
        lookup(state?.textures, slot)?.let { return it }
        lookup(fallbackObjectTextures, slot)?.let { return it }

        // 2. Fallback to classic layer slots (e.g., OpenSim grids sending unbaked wearables).
        for (fallback in AvatarTextureSlots.FALLBACK_SLOTS[slot].orEmpty()) {
            lookup(state?.textures, fallback)?.let { return it }
            lookup(fallbackObjectTextures, fallback)?.let { return it }
        }
        return null
    }

    /**
     * Resolve any texture UUID on an avatar or body attachment, substituting Bakes on Mesh
     * sentinels (`IMG_USE_BAKED_*`) with the owning avatar's real baked texture UUID and
     * flagging `IMG_INVISIBLE`.
     */
    fun resolveTexture(
        id: UUID?,
        state: AvatarAppearanceState?,
        avatarObjectTextures: TextureEntry?,
    ): ResolvedAvatarTexture {
        if (id == null || id == FaceAppearance.NULL_ID || id == FaceAppearance.BLANK_ID) {
            return ResolvedAvatarTexture(null, isBom = false, isInvisible = false)
        }
        if (AvatarTextureSlots.isInvisibleTexture(id)) {
            return ResolvedAvatarTexture(null, isBom = false, isInvisible = true)
        }
        val slot = AvatarTextureSlots.BOM_UUID_TO_SLOT[id]
            ?: return ResolvedAvatarTexture(id, isBom = false, isInvisible = false)

        val baked = bakedTextureFor(slot, state, avatarObjectTextures)
        if (AvatarTextureSlots.isInvisibleTexture(baked)) {
            return ResolvedAvatarTexture(null, isBom = true, isInvisible = true, bomSlot = slot)
        }
        val usable = baked?.takeUnless { it == FaceAppearance.BLANK_ID || AvatarTextureSlots.isUnsetTexture(it) }
        return ResolvedAvatarTexture(usable, isBom = true, isInvisible = false, bomSlot = slot)
    }

    /**
     * Unified face base-color texture resolution for both avatar-owned attachments
     * ([hasOwnerAvatar] = `true`) and unowned world objects or HUDs ([hasOwnerAvatar] = `false`).
     *
     * - When [hasOwnerAvatar] is `true`, delegates to [resolveTexture] so `IMG_USE_BAKED_*`
     *   sentinels map to the owning avatar's baked texture with `isBom = true`.
     * - When [hasOwnerAvatar] is `false`, `IMG_INVISIBLE` and `IMG_TRANSPARENT` resolve to
     *   `textureId = null, isBom = false, isInvisible = true`, and any `IMG_USE_BAKED_*`
     *   sentinel resolves to `textureId = null, isBom = false, isInvisible = false` so raw
     *   BoM sentinels never leak into `TextureFetcher` or renderer queues while preserving
     *   standard non-BoM alpha hiding and material selection.
     * - Regular texture UUIDs and synthetic media UUIDs pass through unchanged.
     */
    fun resolveFaceTexture(
        id: UUID?,
        hasOwnerAvatar: Boolean = false,
        state: AvatarAppearanceState? = null,
        avatarObjectTextures: TextureEntry? = null,
    ): ResolvedAvatarTexture {
        if (hasOwnerAvatar) {
            return resolveTexture(id, state, avatarObjectTextures)
        }
        if (id == null || id == FaceAppearance.NULL_ID || id == FaceAppearance.BLANK_ID) {
            return ResolvedAvatarTexture(null, isBom = false, isInvisible = false)
        }
        if (AvatarTextureSlots.isInvisibleTexture(id)) {
            return ResolvedAvatarTexture(null, isBom = false, isInvisible = true)
        }
        if (AvatarTextureSlots.isBomSentinel(id)) {
            return ResolvedAvatarTexture(null, isBom = false, isInvisible = false)
        }
        return ResolvedAvatarTexture(id, isBom = false, isInvisible = false)
    }

    /**
     * Unified secondary material texture slot resolution (normal, metallic-roughness, specular,
     * occlusion, emissive) for both avatar-owned attachments and unowned world objects.
     *
     * Resolves `IMG_USE_BAKED_*` sentinels to the owning avatar's baked texture when
     * [hasOwnerAvatar] is `true`, and filters unowned BoM sentinels, invisible textures, and
     * unset/blank UUIDs to `null` when [hasOwnerAvatar] is `false`.
     */
    fun resolveSecondaryTexture(
        id: UUID?,
        hasOwnerAvatar: Boolean = false,
        state: AvatarAppearanceState? = null,
        avatarObjectTextures: TextureEntry? = null,
    ): UUID? = resolveFaceTexture(
        id = id,
        hasOwnerAvatar = hasOwnerAvatar,
        state = state,
        avatarObjectTextures = avatarObjectTextures,
    ).textureId

    /**
     * Official Bakes on Mesh auto-hide rule: if any worn non-HUD attachment on an avatar
     * references a `IMG_USE_BAKED_*` sentinel on any face (either via its legacy `TextureEntry`
     * or via a glTF PBR `BASE_COLOR` texture / material override), the corresponding classic
     * system body mesh slot is hidden so the mesh body/head renders cleanly without poke-through.
     *
     * When [readyAttachmentIds] is supplied, only attachments whose geometry has finished
     * loading (`obj.localId in readyAttachmentIds`) hide classic body slots — preventing
     * headless or invisible avatars while mesh bodies/heads are still streaming in.
     *
     * When [baseColorResolver] is supplied, each face's PBR `BASE_COLOR` texture is looked up
     * directly without allocating a [ResolvedPbr]. Otherwise, when [pbrResolver] is supplied, each
     * face's resolved glTF PBR material is inspected via [effectiveBaseColorTexture] in addition
     * to the attachment's `TextureEntry`.
     *
     * When [hasPbrOverrides] is supplied and returns `false` for an attachment that also has an
     * empty `materialIds` list, the 8-face PBR scan is skipped and only `TextureEntry.explicitFaces`
     * are inspected.
     */
    fun hiddenClassicSlots(
        attachments: List<SimObject>,
        readyAttachmentIds: Set<Long>? = null,
        pbrResolver: ((SimObject, Int) -> ResolvedPbr?)? = null,
        baseColorResolver: ((SimObject, Int) -> UUID?)? = null,
        hasPbrOverrides: ((SimObject) -> Boolean)? = null,
    ): Set<Int> {
        if (attachments.isEmpty()) return emptySet()
        val usePbr = baseColorResolver != null || pbrResolver != null
        val hidden = HashSet<Int>()
        for (obj in attachments) {
            if (AttachmentPoint.isHud(obj.attachmentPoint)) continue
            if (readyAttachmentIds != null && obj.localId !in readyAttachmentIds) continue
            val te = obj.textures
            if (te != null) {
                AvatarTextureSlots.BOM_UUID_TO_SLOT[te.default.textureId]?.let { hidden += it }
            }
            val needsPbrScan = usePbr && (obj.materialIds.isNotEmpty() || (hasPbrOverrides?.invoke(obj) ?: true))
            if (!needsPbrScan) {
                if (te == null) continue
                for (faceIdx in te.explicitFaces) {
                    AvatarTextureSlots.BOM_UUID_TO_SLOT[te.face(faceIdx).textureId]?.let { hidden += it }
                }
            } else {
                val maxExplicit = te?.explicitFaces?.maxOrNull() ?: -1
                val faceCount = maxOf(8, obj.materialIds.size, maxExplicit + 1)
                for (faceIdx in 0 until faceCount) {
                    val faceTexId = te?.face(faceIdx)?.let { if (it.hasTexture) it.textureId else null }
                    val effectiveId = if (baseColorResolver != null) {
                        baseColorResolver(obj, faceIdx) ?: faceTexId
                    } else {
                        val pbr = pbrResolver!!.invoke(obj, faceIdx)
                        effectiveBaseColorTexture(pbr, faceTexId)
                    }
                    AvatarTextureSlots.BOM_UUID_TO_SLOT[effectiveId]?.let { hidden += it }
                }
            }
        }
        return hidden
    }

    /**
     * Merge an [incoming] avatar `TextureEntry` onto [previous].
     *
     * When [authoritative] is true (`AvatarAppearance` Low 158), [incoming] is the simulator's
     * complete baked-appearance snapshot and replaces [previous] directly so omitted slots and
     * slots reset to `NULL_ID` or `IMG_DEFAULT_AVATAR` immediately clear stale textures and
     * removed alpha masks.
     *
     * When [authoritative] is false (`ObjectUpdate` / `ImprovedTerseObjectUpdate`), defensive
     * merging preserves existing concrete slots from [previous] so terse motion updates or
     * mid-rebake packets carrying unset placeholders never wipe known baked textures.
     */
    fun mergeTextureEntries(
        previous: TextureEntry?,
        incoming: TextureEntry?,
        authoritative: Boolean,
    ): TextureEntry? {
        if (incoming == null) return previous
        if (authoritative || previous == null) return incoming
        val mergedDefault = when {
            !AvatarTextureSlots.isUnsetTexture(incoming.default.textureId) &&
                AvatarTextureSlots.isUnsetTexture(previous.default.textureId) -> incoming.default

            else -> previous.default
        }
        val mergedFaces = HashMap<Int, FaceAppearance>()
        for (slot in previous.explicitFaces) {
            mergedFaces[slot] = previous.face(slot)
        }
        for (slot in incoming.explicitFaces) {
            val nextFace = incoming.face(slot)
            val prevFace = mergedFaces[slot]
            val prevConcrete = prevFace != null && !AvatarTextureSlots.isUnsetTexture(prevFace.textureId)
            if (!prevConcrete) {
                mergedFaces[slot] = nextFace
            }
        }
        return TextureEntry(mergedDefault, mergedFaces)
    }
}

/** High-level locomotive / posture state derived from `AvatarAnimation` UUIDs and motion. */
enum class AvatarMotionPose {
    STAND,
    WALK,
    RUN,
    SIT,
    SIT_GROUND,
    FLY,
    HOVER,
    CROUCH,
    FALL,
    JUMP,
}

/**
 * Standard Second Life built-in animation UUIDs (`llcharacter/llanimationstates.cpp`).
 * Used to drive matching skeletal posture when the simulator reports active animations.
 */
object AvatarAnimations {
    /** Standard Second Life built-in typing animation UUID (`ANIM_AGENT_TYPE`). */
    val TYPE_ANIM_ID: UUID = UUID.fromString("c541c47f-e0c0-058b-ad1a-d6ae3a4584d9")

    /** Standard Second Life built-in standing animation UUID (`ANIM_AGENT_STAND`). */
    val STAND_ID: UUID = UUID.fromString("2408fe9e-df1d-1d7d-f4ff-1384fa7b350f")

    /** Standard Second Life built-in walking animation UUID (`ANIM_AGENT_WALK`). */
    val WALK_ID: UUID = UUID.fromString("6ed24bd8-91aa-4b12-ccc7-c97c857ab4e0")

    /** Standard Second Life built-in running animation UUID (`ANIM_AGENT_RUN`). */
    val RUN_ID: UUID = UUID.fromString("05ddbff8-aaa9-92a1-2b74-8fe77a29b445")

    /** Standard Second Life built-in crouching animation UUID (`ANIM_AGENT_CROUCH`). */
    val CROUCH_ID: UUID = UUID.fromString("201f3fdf-cb1f-dbec-201f-7333e328ae7c")

    /** Standard Second Life built-in crouch-walking animation UUID (`ANIM_AGENT_CROUCHWALK`). */
    val CROUCH_WALK_ID: UUID = UUID.fromString("47f5f6fb-22e5-ae44-f871-73aaaf4a6022")

    /** Standard Second Life built-in jumping animation UUID (`ANIM_AGENT_JUMP`). */
    val JUMP_ID: UUID = UUID.fromString("2305bd75-1ca9-b03b-1faa-b176b8a8c49e")

    /** Standard Second Life built-in falling animation UUID (`ANIM_AGENT_FALLDOWN`). */
    val FALL_ID: UUID = UUID.fromString("666307d9-a860-572d-6fd4-c3ab8865c094")

    /** Standard Second Life built-in flying animation UUID (`ANIM_AGENT_FLY`). */
    val FLY_ID: UUID = UUID.fromString("aec4610c-757f-bc4e-c092-c6e9caf18daf")

    /** Standard Second Life built-in hovering animation UUID (`ANIM_AGENT_HOVER`). */
    val HOVER_ID: UUID = UUID.fromString("4ae8016b-31b9-03bb-c401-b1ea941db41d")

    /** Standard Second Life built-in ascending hover animation UUID (`ANIM_AGENT_HOVER_UP`). */
    val HOVER_UP_ID: UUID = UUID.fromString("62c5de58-cb33-5743-3d07-9e4cd4352864")

    /** Standard Second Life built-in descending hover animation UUID (`ANIM_AGENT_HOVER_DOWN`). */
    val HOVER_DOWN_ID: UUID = UUID.fromString("20f063ea-8306-2562-0b07-5c853b37b31e")

    private val STAND_IDS = setOf(
        STAND_ID, // ANIM_AGENT_STAND
        UUID.fromString("15468e00-3400-bb66-cecc-646d7c14458e"), // ANIM_AGENT_STAND_1
        UUID.fromString("370f3a20-6ca6-9971-848c-9a01bc42ed3c"), // ANIM_AGENT_STAND_2
        UUID.fromString("42b46214-4b44-79ae-deb8-0df61424ff4b"), // ANIM_AGENT_STAND_3
        UUID.fromString("f22fed8b-a5ed-2c93-64d5-bdd8b93c889f"), // ANIM_AGENT_STAND_4
        UUID.fromString("3da1d753-028a-5446-24f3-9c9b856d9422"), // ANIM_AGENT_STANDUP
    )
    private val LAND_IDS = setOf(
        UUID.fromString("7a17b059-12b2-41b1-570a-186368b6aa6f"), // ANIM_AGENT_LAND
    )
    private val SOFT_LAND_IDS = setOf(
        UUID.fromString("f4f00d6e-b9fe-9292-f4cb-0ae06ea58d57"), // ANIM_AGENT_MEDIUM_LAND
    )
    private val WALK_IDS = setOf(
        WALK_ID, // ANIM_AGENT_WALK
        UUID.fromString("f5fc7433-043d-e819-8298-f519a119b688"), // ANIM_AGENT_FEMALE_WALK
        UUID.fromString("3147d815-6338-b932-f011-16b56d9ac18b"), // ANIM_AGENT_WALK_ADJUST
    )
    private val RUN_IDS = setOf(
        RUN_ID, // ANIM_AGENT_RUN
        UUID.fromString("33339176-7ddc-9397-94a4-bf3403cbc8f5"), // ANIM_AGENT_FEMALE_RUN_NEW
    )

    /** Standard Second Life built-in prim sit animation UUID (`ANIM_AGENT_SIT`). */
    val PRIM_SIT_ID: UUID = UUID.fromString("1a5fe8ac-a804-8a5d-7cbd-56bd83184568")

    private val SIT_IDS = setOf(
        PRIM_SIT_ID, // ANIM_AGENT_SIT
        UUID.fromString("b1709c8d-ecd3-54a1-4f28-d55ac0840782"), // ANIM_AGENT_SIT_FEMALE
        UUID.fromString("245f3c54-f1c0-bf2e-811f-4d8eed254016"), // ANIM_AGENT_SIT_GENERIC
    )
    val SIT_GROUND_IDS = setOf(
        UUID.fromString("1c7600d6-661f-b87b-efe2-d7421eb93c86"), // ANIM_AGENT_SIT_GROUND
        UUID.fromString("a2e76fcd-9360-4f6d-a924-000000000003"), // ANIM_AGENT_SIT_GROUND_CONSTRAINED
    )

    /** True when [activeAnimations] includes any simulator ground-sit animation. */
    fun isGroundSitting(activeAnimations: Collection<UUID>): Boolean = activeAnimations.any { it in SIT_GROUND_IDS }
    private val FLY_IDS = setOf(
        FLY_ID, // ANIM_AGENT_FLY
    )
    private val FLY_SLOW_IDS = setOf(
        UUID.fromString("2b5a38b2-5e00-3a97-a495-4c826bc443e6"), // ANIM_AGENT_FLYSLOW
    )
    private val HOVER_IDS = setOf(
        HOVER_ID, // ANIM_AGENT_HOVER
        HOVER_UP_ID, // ANIM_AGENT_HOVER_UP
        HOVER_DOWN_ID, // ANIM_AGENT_HOVER_DOWN
    )
    private val CROUCH_IDS = setOf(
        CROUCH_ID, // ANIM_AGENT_CROUCH
    )
    private val CROUCH_WALK_IDS = setOf(
        CROUCH_WALK_ID, // ANIM_AGENT_CROUCHWALK
    )
    private val FALL_IDS = setOf(
        FALL_ID, // ANIM_AGENT_FALLDOWN
    )
    private val PRE_JUMP_IDS = setOf(
        UUID.fromString("7a4e87fe-de39-6fcb-6223-024b00893244"), // ANIM_AGENT_PRE_JUMP
    )
    private val JUMP_IDS = setOf(
        JUMP_ID, // ANIM_AGENT_JUMP
    )
    private val TYPE_IDS = setOf(TYPE_ANIM_ID)

    /**
     * Simulator-reported airborne, landing, flight-speed, crouch, and typing posture flags
     * inferred from built-in locomotion animation UUIDs in an `AvatarAnimation` packet.
     */
    data class InferredPostureState(
        val isFalling: Boolean = false,
        val isJumping: Boolean = false,
        val isCrouching: Boolean = false,
        val isCrouchWalking: Boolean = false,
        val isPreJumping: Boolean = false,
        val isLanding: Boolean = false,
        val isSoftLanding: Boolean = false,
        val isFlyingSlow: Boolean = false,
        val isTyping: Boolean = false,
    )

    /**
     * Infers simulator-authoritative flight state from built-in animation UUIDs in an
     * `AvatarAnimation` packet, or returns `null` if no built-in flight or grounded locomotion
     * animation is present (e.g. custom gestures or AO-only animations).
     */
    fun inferFlightState(activeAnimations: List<UUID>): Boolean? {
        if (activeAnimations.isEmpty()) return null
        val active = activeAnimations.toHashSet()
        if (active.any { it in FLY_IDS || it in FLY_SLOW_IDS || it in HOVER_IDS }) return true
        if (active.any {
                it in STAND_IDS ||
                    it in LAND_IDS ||
                    it in SOFT_LAND_IDS ||
                    it in WALK_IDS ||
                    it in RUN_IDS ||
                    it in SIT_IDS ||
                    it in SIT_GROUND_IDS ||
                    it in CROUCH_IDS ||
                    it in CROUCH_WALK_IDS ||
                    it in FALL_IDS
            }
        ) {
            return false
        }
        return null
    }

    /**
     * Infers simulator-authoritative falling, pre-jumping, jumping, landing, soft-landing,
     * slow-flying, crouching, crouch-walking, and typing flags from built-in locomotion UUIDs
     * in an `AvatarAnimation` packet.
     *
     * Returns `null` when [activeAnimations] is empty or contains only custom non-locomotion UUIDs
     * (such as gestures or AO overrides) so existing reconciled posture state is preserved.
     */
    fun inferPostureState(activeAnimations: List<UUID>): InferredPostureState? {
        if (activeAnimations.isEmpty()) return null
        val active = activeAnimations.toHashSet()
        val typing = active.any { it in TYPE_IDS }
        if (active.any { it in FLY_SLOW_IDS }) {
            return InferredPostureState(isFlyingSlow = true, isTyping = typing)
        }
        if (active.any { it in SIT_GROUND_IDS || it in SIT_IDS || it in FLY_IDS || it in HOVER_IDS }) {
            return InferredPostureState(isTyping = typing)
        }
        val falling = active.any { it in FALL_IDS }
        val preJumping = active.any { it in PRE_JUMP_IDS }
        val jumping = active.any { it in JUMP_IDS }
        val landing = active.any { it in LAND_IDS }
        val softLanding = active.any { it in SOFT_LAND_IDS }
        val crouching = active.any { it in CROUCH_IDS }
        val crouchWalking = active.any { it in CROUCH_WALK_IDS }
        if (falling || preJumping || jumping || landing || softLanding || crouching || crouchWalking || typing) {
            return InferredPostureState(
                isFalling = falling,
                isJumping = jumping,
                isCrouching = crouching,
                isCrouchWalking = crouchWalking,
                isPreJumping = preJumping,
                isLanding = landing,
                isSoftLanding = softLanding,
                isTyping = typing,
            )
        }
        if (active.any { it in STAND_IDS || it in WALK_IDS || it in RUN_IDS }) {
            return InferredPostureState()
        }
        return null
    }

    /** Classify the dominant posture from active simulator animations plus observed horizontal speed. */
    fun classify(activeAnimations: List<UUID>, horizontalSpeedMps: Float): AvatarMotionPose {
        if (activeAnimations.isNotEmpty()) {
            val active = activeAnimations.toHashSet()
            if (active.any { it in SIT_GROUND_IDS }) return AvatarMotionPose.SIT_GROUND
            if (active.any { it in SIT_IDS }) return AvatarMotionPose.SIT
            if (active.any { it in FLY_IDS || it in FLY_SLOW_IDS }) return AvatarMotionPose.FLY
            if (active.any { it in HOVER_IDS }) return AvatarMotionPose.HOVER
            if (active.any { it in FALL_IDS }) return AvatarMotionPose.FALL
            if (active.any { it in JUMP_IDS || it in PRE_JUMP_IDS }) return AvatarMotionPose.JUMP
            if (active.any { it in CROUCH_IDS || it in CROUCH_WALK_IDS }) return AvatarMotionPose.CROUCH
            if (active.any { it in RUN_IDS }) return AvatarMotionPose.RUN
            if (active.any { it in WALK_IDS }) return AvatarMotionPose.WALK
        }
        return when {
            horizontalSpeedMps > 3.6f -> AvatarMotionPose.RUN
            horizontalSpeedMps > 0.25f -> AvatarMotionPose.WALK
            else -> AvatarMotionPose.STAND
        }
    }
}
