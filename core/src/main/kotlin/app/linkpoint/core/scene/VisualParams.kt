package app.linkpoint.core.scene

import app.linkpoint.core.model.WearableType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Collections
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Decoded skeletal & collision-volume shape morphs produced from Second Life's
 * `AvatarAppearance` `VisualParam` byte array (`avatar_lad.xml`).
 *
 * Collision-volume scales (`PELVIS`, `CHEST`, `BELLY`, `BUTT`, `LEFT_PEC`, `RIGHT_PEC`,
 * `L_UPPER_LEG`, etc.) directly drive fitted-mesh clothing (Maitreya, Legacy, Belleza,
 * Signature, etc.), while bone length/offset multipliers shape both the system body,
 * rigged skeleton hierarchy, and Bento facial bones (`mFace*`).
 */
data class AvatarShapeMorph(
    /** Per-joint non-uniform scale multipliers relative to rest scale (default 1, 1, 1). */
    val jointScales: Map<String, Vec3> = emptyMap(),
    /** Per-joint local position offset deltas in meters. */
    val jointOffsets: Map<String, Vec3> = emptyMap(),
    /** Overall height scale multiplier when [hasVisualParams] is false (default 1.0). */
    val heightScale: Float = 1f,
    /** True when decoded from a non-empty `AvatarAppearance.visualParams` payload that drives height. */
    val hasVisualParams: Boolean = false,
    /** Decoded wearable Shape Hover offset in meters from `IDX_HOVER` (`id = 11001`, range `-2.0f..+2.0f`). */
    val shapeHoverZ: Float = 0f,
) {
    fun scaleFor(jointName: String): Vec3 = jointScales[jointName] ?: ONE
    fun offsetFor(jointName: String): Vec3 = jointOffsets[jointName] ?: Vec3.ZERO

    /**
     * Dense joint-indexed scale table (`AvatarRig.JOINTS.size * 3` floats, defaulting to `1f`),
     * or `null` when [jointScales] is empty. Built once per morph so `AvatarRig.computePoseInto`
     * avoids string-keyed map lookups across all 157 joints.
     */
    internal val indexedScales: FloatArray? = if (jointScales.isEmpty()) {
        null
    } else {
        FloatArray(AvatarRig.JOINTS.size * 3) { 1f }.also { out ->
            for ((name, s) in jointScales) {
                val idx = AvatarRig.JOINT_INDEX[name] ?: continue
                val i3 = idx * 3
                out[i3] = s.x
                out[i3 + 1] = s.y
                out[i3 + 2] = s.z
            }
        }
    }

    /**
     * Dense joint-indexed offset table (`AvatarRig.JOINTS.size * 3` floats, defaulting to `0f`),
     * or `null` when [jointOffsets] is empty.
     */
    internal val indexedOffsets: FloatArray? = if (jointOffsets.isEmpty()) {
        null
    } else {
        FloatArray(AvatarRig.JOINTS.size * 3).also { out ->
            for ((name, o) in jointOffsets) {
                val idx = AvatarRig.JOINT_INDEX[name] ?: continue
                val i3 = idx * 3
                out[i3] = o.x
                out[i3 + 1] = o.y
                out[i3 + 2] = o.z
            }
        }
    }

    companion object {
        val IDENTITY = AvatarShapeMorph()
        private val ONE = Vec3(1f, 1f, 1f)
    }
}

/** User-editable visual parameter slider definition for the Appearance editor UI. */
data class ShapeSliderSpec(
    /** Official Second Life `avatar_lad.xml` visual parameter ID serialized in `LLWearable` assets. */
    val id: Int,
    /** Transmitted byte index inside the standard 249-byte `AvatarAppearance.visualParams` payload. */
    val paramIndex: Int,
    val label: String,
    val category: String,
    val defaultNormalized: Float = 0.5f,
    val wearableType: WearableType = WearableType.SHAPE,
    val sex: String? = null,
    /** Official Second Life `avatar_lad.xml` parameter ID persisted in `LLWearable` v22 assets. */
    val wearableParamId: Int = id,
    /** Minimum float value in `avatar_lad.xml` for `LLWearable` serialization. */
    val valueMin: Float = 0f,
    /** Maximum float value in `avatar_lad.xml` for `LLWearable` serialization. */
    val valueMax: Float = 1f,
    /**
     * True when changing this slider visibly affects the local 3D avatar preview (via skeleton
     * morphs, volume morphs, driven parameters, or [VisualParams.PARAM_ID_HOVER]). Classic-morph-only
     * shape sliders set this to false while still persisting in `LLWearable` and wire params.
     */
    val hasLocalVisualEffect: Boolean = true,
)

/** Editable texture entry slot exposed for a wearable type in the Appearance editor. */
data class WearableTextureSlotSpec(
    /** TextureEntry index stored in the `textures` section of an `LLWearable` asset. */
    val teIndex: Int,
    val wearableType: WearableType,
    val label: String,
)

@Serializable
private data class ShapeParamsTableJson(
    val schemaVersion: Int = 1,
    val wireParamCount: Int = 249,
    val categories: List<String> = emptyList(),
    val wireParams: List<WireParamJson> = emptyList(),
    val sliders: List<SliderJson> = emptyList(),
    val drivers: List<DriverJson> = emptyList(),
    val skeletonMorphs: List<SkeletonMorphJson> = emptyList(),
    val volumeMorphs: List<VolumeMorphJson> = emptyList(),
)

@Serializable
private data class WireParamJson(
    val wireIndex: Int,
    val id: Int,
    val min: Float,
    val max: Float,
    val default: Float,
    val sex: String? = null,
    val wearable: String? = null,
)

@Serializable
private data class SliderJson(
    val id: Int,
    val wireIndex: Int,
    val label: String,
    val category: String,
    val editGroup: String = "",
    val defaultNormalized: Float = 0.5f,
    val sex: String? = null,
)

@Serializable
private data class DriverJson(
    val driverId: Int,
    val drivenId: Int,
    val min1: Float,
    val max1: Float,
    val max2: Float,
    val min2: Float,
    val drivenMin: Float,
    val drivenMax: Float,
    val drivenDefault: Float,
    val drivenSex: String? = null,
)

@Serializable
private data class BoneDeltaJson(
    val name: String,
    val scale: List<Float>? = null,
    val offset: List<Float>? = null,
)

@Serializable
private data class SkeletonMorphJson(
    val paramId: Int,
    val sex: String? = null,
    val bones: List<BoneDeltaJson> = emptyList(),
)

@Serializable
private data class VolumeDeltaJson(
    val name: String,
    val scale: List<Float>? = null,
    val pos: List<Float>? = null,
)

@Serializable
private data class VolumeMorphJson(
    val paramId: Int,
    val sex: String? = null,
    val volumes: List<VolumeDeltaJson> = emptyList(),
)

private class CompiledBoneDelta(
    val name: String,
    val sx: Float,
    val sy: Float,
    val sz: Float,
    val hasScale: Boolean,
    val ox: Float,
    val oy: Float,
    val oz: Float,
    val hasOffset: Boolean,
)

private class CompiledSkeletonMorph(
    val sex: String?,
    val bones: Array<CompiledBoneDelta>,
)

private class CompiledVolumeDelta(
    val name: String,
    val sx: Float,
    val sy: Float,
    val sz: Float,
    val hasScale: Boolean,
    val px: Float,
    val py: Float,
    val pz: Float,
    val hasPos: Boolean,
)

private class CompiledVolumeMorph(
    val sex: String?,
    val volumes: Array<CompiledVolumeDelta>,
)

private class CompiledActiveParam(
    val wire: WireParamJson,
    val directSkeleton: CompiledSkeletonMorph?,
    val directVolume: CompiledVolumeMorph?,
    val drivers: Array<DriverJson>,
)

private class CompiledShapeTable(
    val categories: List<String>,
    val sliders: List<ShapeSliderSpec>,
    val defaultBytes: ByteArray,
    val transmittedParamIds: IntArray,
    val wireIndexById: Map<Int, Int>,
    val wireParamById: Map<Int, WireParamJson>,
    val wireParamsByWearable: Map<WearableType, List<WireParamJson>>,
    val wireIndicesByWearable: Map<WearableType, Set<Int>>,
    val maleParam: WireParamJson?,
    val activeParams: Array<CompiledActiveParam>,
    val skeletonByParamId: Map<Int, CompiledSkeletonMorph>,
    val volumeByParamId: Map<Int, CompiledVolumeMorph>,
)

/**
 * Maps Second Life's standard `AvatarAppearance` visual parameters (0..255 bytes) into
 * skeletal bone length/offset deltas (including all 46 Bento `mFace*` joints) and
 * fitted-mesh collision-volume scales/offsets (all 24 driven collision volumes).
 *
 * Indices follow the official Second Life `avatar_lad.xml` ID-sorted `group="0"` wire
 * ordering (249 synced visual params, `0..248`).
 */
object VisualParams {
    const val STANDARD_PARAM_COUNT = 249

    /** Official `avatar_lad.xml` transmitted visual parameter IDs in wire order (`0..248`). */
    val TRANSMITTED_PARAM_IDS: IntArray get() = table.transmittedParamIds

    /** Return the wire byte index for an official `avatar_lad.xml` parameter [paramId], or -1 if absent. */
    fun wireIndexForParamId(paramId: Int): Int = table.wireIndexById[paramId] ?: -1

    // Exact ID-sorted group="0" wire indices from official avatar_lad.xml.
    const val IDX_HEIGHT = 25 // id=33
    const val IDX_BODY_THICKNESS = 26 // id=34
    const val IDX_SHOULDER_WIDTH = 28 // id=36
    const val IDX_HIP_WIDTH = 29 // id=37
    const val IDX_TORSO_LENGTH = 30 // id=38
    const val IDX_MALE = 31 // id=80
    const val IDX_BREAST_SIZE = 35 // id=105
    const val IDX_BELLY_SIZE = 60 // id=157
    const val IDX_BREAST_BUOYANCY = 80 // id=507
    const val IDX_FOOT_SIZE = 84 // id=515
    const val IDX_BODY_FAT = 100 // id=637
    const val IDX_EGG_HEAD = 102 // id=646
    const val IDX_HAND_SIZE = 116 // id=675
    const val IDX_LOVE_HANDLES = 117 // id=676
    const val IDX_HEAD_SIZE = 119 // id=682
    const val IDX_NECK_THICKNESS = 120 // id=683
    const val IDX_BREAST_CLEAVAGE = 121 // id=684
    const val IDX_PECTORALS = 122 // id=685
    const val IDX_LEG_LENGTH = 124 // id=692
    const val IDX_ARM_LENGTH = 125 // id=693
    const val IDX_SADDLEBAGS = 144 // id=753
    const val IDX_NECK_LENGTH = 147 // id=756
    const val IDX_BUTT_SIZE = 164 // id=795
    const val IDX_KNEE_ANGLE = 199 // id=841
    const val IDX_HIP_LENGTH = 200 // id=842
    const val IDX_WAIST_HEIGHT = IDX_HIP_LENGTH // id=842 (Hip Length / Waist Height)
    const val IDX_PACKAGE = 209 // id=879
    const val IDX_HOVER = 248 // id=11001
    const val PARAM_ID_HOVER = 11001

    private const val RESOURCE_PATH = "avatar/shape_params.json"
    private val JSON = Json { ignoreUnknownKeys = true }
    private val ONE = Vec3(1f, 1f, 1f)

    /** Default avatar bounding-box size (width, depth, height in meters) when height param is unavailable. */
    val DEFAULT_AVATAR_SIZE = Vec3(0.45f, 0.6f, 1.75f)

    private val table: CompiledShapeTable by lazy { loadTable() }

    private fun nonShapeSlider(
        id: Int,
        label: String,
        category: String,
        defaultNormalized: Float,
        wearableType: WearableType,
    ): ShapeSliderSpec {
        val wp = requireNotNull(table.wireParamById[id]) {
            "Non-shape slider '$label' (id=$id, wearable=$wearableType) is missing from shape_params.json wireParams"
        }
        require(wp.wearable == wearableType.rlvaName) {
            "Non-shape slider '$label' (id=$id) declares wearable=$wearableType, " +
                "but shape_params.json owns it under wearable=${wp.wearable}"
        }
        return ShapeSliderSpec(
            id = id,
            paramIndex = wp.wireIndex,
            label = label,
            category = category,
            defaultNormalized = defaultNormalized,
            wearableType = wearableType,
            sex = wp.sex,
            wearableParamId = id,
            valueMin = wp.min,
            valueMax = wp.max,
        )
    }

    /** Curated Skin wearable sliders (`avatar_lad.xml` Skin Pigment & Facial Detail params). */
    val SKIN_SLIDERS: List<ShapeSliderSpec> by lazy {
        listOf(
            nonShapeSlider(110, "Skin Color", "Skin Pigment", 0.42f, WearableType.SKIN),
            nonShapeSlider(111, "Pigment", "Skin Pigment", 0.50f, WearableType.SKIN),
            nonShapeSlider(108, "Skin Tone Hue", "Skin Pigment", 0.00f, WearableType.SKIN),
            nonShapeSlider(116, "Rosy Complexion", "Facial Detail", 0.00f, WearableType.SKIN),
            nonShapeSlider(117, "Lip Pinkness", "Facial Detail", 0.00f, WearableType.SKIN),
            nonShapeSlider(165, "Freckles", "Facial Detail", 0.00f, WearableType.SKIN),
            nonShapeSlider(775, "Body Freckles", "Skin Pigment", 0.00f, WearableType.SKIN),
            nonShapeSlider(701, "Lipstick", "Facial Detail", 0.00f, WearableType.SKIN),
            nonShapeSlider(702, "Lipgloss", "Facial Detail", 0.00f, WearableType.SKIN),
            nonShapeSlider(703, "Eyeliner", "Facial Detail", 0.00f, WearableType.SKIN),
            nonShapeSlider(704, "Blush", "Facial Detail", 0.00f, WearableType.SKIN),
        )
    }

    /** Curated Hair wearable sliders (`avatar_lad.xml` Hair Color & Style params). */
    val HAIR_SLIDERS: List<ShapeSliderSpec> by lazy {
        listOf(
            nonShapeSlider(113, "Red Hair", "Hair Color", 0.00f, WearableType.HAIR),
            nonShapeSlider(114, "Blonde Hair", "Hair Color", 0.50f, WearableType.HAIR),
            nonShapeSlider(115, "White Hair", "Hair Color", 0.00f, WearableType.HAIR),
            nonShapeSlider(763, "Hair Volume", "Hair Style", 0.55f, WearableType.HAIR),
            nonShapeSlider(130, "Front Fringe", "Hair Style", 0.45f, WearableType.HAIR),
            nonShapeSlider(131, "Side Fringe", "Hair Style", 0.50f, WearableType.HAIR),
            nonShapeSlider(132, "Back Fringe", "Hair Style", 0.39f, WearableType.HAIR),
            nonShapeSlider(133, "Hair Front", "Hair Style", 0.25f, WearableType.HAIR),
            nonShapeSlider(134, "Hair Sides", "Hair Style", 0.50f, WearableType.HAIR),
            nonShapeSlider(750, "Eyebrow Density", "Eyebrows", 0.70f, WearableType.HAIR),
        )
    }

    /** Curated Eyes wearable sliders (`avatar_lad.xml` Eye Color & Lightness params). */
    val EYES_SLIDERS: List<ShapeSliderSpec> by lazy {
        listOf(
            nonShapeSlider(98, "Eye Lightness", "Eye Pigment", 0.00f, WearableType.EYES),
            nonShapeSlider(99, "Eye Color", "Eye Pigment", 0.00f, WearableType.EYES),
        )
    }

    /** Curated Clothing & Physics sliders grouped by wearable type (all verified `group="0"` wire params). */
    val CLOTHING_SLIDERS: List<ShapeSliderSpec> by lazy {
        listOf(
            // Shirt
            nonShapeSlider(800, "Sleeve Length", "Shirt Fit", 0.89f, WearableType.SHIRT),
            nonShapeSlider(801, "Bottom Length", "Shirt Fit", 1.00f, WearableType.SHIRT),
            nonShapeSlider(802, "Collar Front", "Shirt Fit", 0.78f, WearableType.SHIRT),
            nonShapeSlider(781, "Collar Back", "Shirt Fit", 0.78f, WearableType.SHIRT),
            nonShapeSlider(828, "Shirt Fit", "Shirt Fit", 0.00f, WearableType.SHIRT),
            nonShapeSlider(803, "Tint Red", "Color Tint", 1.00f, WearableType.SHIRT),
            nonShapeSlider(804, "Tint Green", "Color Tint", 1.00f, WearableType.SHIRT),
            nonShapeSlider(805, "Tint Blue", "Color Tint", 1.00f, WearableType.SHIRT),
            // Pants
            nonShapeSlider(815, "Pants Length", "Pants Fit", 0.80f, WearableType.PANTS),
            nonShapeSlider(814, "Waist Height", "Pants Fit", 1.00f, WearableType.PANTS),
            nonShapeSlider(816, "Pants Fit", "Pants Fit", 0.00f, WearableType.PANTS),
            nonShapeSlider(806, "Tint Red", "Color Tint", 1.00f, WearableType.PANTS),
            nonShapeSlider(807, "Tint Green", "Color Tint", 1.00f, WearableType.PANTS),
            nonShapeSlider(808, "Tint Blue", "Color Tint", 1.00f, WearableType.PANTS),
            // Shoes
            nonShapeSlider(654, "Toe Thickness", "Shoes Fit", 0.00f, WearableType.SHOES),
            nonShapeSlider(616, "Shoe Height", "Shoes Fit", 0.10f, WearableType.SHOES),
            nonShapeSlider(198, "Heel Height", "Shoes Fit", 0.00f, WearableType.SHOES),
            nonShapeSlider(503, "Platform Height", "Shoes Fit", 0.00f, WearableType.SHOES),
            // Jacket
            nonShapeSlider(606, "Sleeve Length", "Jacket Fit", 0.80f, WearableType.JACKET),
            nonShapeSlider(607, "Collar Front", "Jacket Fit", 0.80f, WearableType.JACKET),
            nonShapeSlider(608, "Jacket Length", "Jacket Fit", 0.80f, WearableType.JACKET),
            nonShapeSlider(609, "Open Front", "Jacket Fit", 0.20f, WearableType.JACKET),
            nonShapeSlider(780, "Collar Back", "Jacket Fit", 0.80f, WearableType.JACKET),
            // Gloves
            nonShapeSlider(93, "Glove Length", "Gloves Fit", 0.80f, WearableType.GLOVES),
            nonShapeSlider(844, "Finger Length", "Gloves Fit", 1.00f, WearableType.GLOVES),
            // Undershirt
            nonShapeSlider(603, "Sleeve Length", "Undershirt Fit", 0.40f, WearableType.UNDERSHIRT),
            nonShapeSlider(604, "Bottom Length", "Undershirt Fit", 0.85f, WearableType.UNDERSHIRT),
            nonShapeSlider(605, "Collar Front", "Undershirt Fit", 0.84f, WearableType.UNDERSHIRT),
            nonShapeSlider(779, "Collar Back", "Undershirt Fit", 0.84f, WearableType.UNDERSHIRT),
            // Underpants
            nonShapeSlider(619, "Underpants Length", "Underpants Fit", 0.30f, WearableType.UNDERPANTS),
            nonShapeSlider(624, "Waist Height", "Underpants Fit", 0.80f, WearableType.UNDERPANTS),
            // Skirt
            nonShapeSlider(858, "Skirt Length", "Skirt Fit", 0.40f, WearableType.SKIRT),
            nonShapeSlider(859, "Slit Front", "Skirt Fit", 1.00f, WearableType.SKIRT),
            nonShapeSlider(860, "Slit Back", "Skirt Fit", 1.00f, WearableType.SKIRT),
            nonShapeSlider(848, "Poofiness", "Skirt Fit", 0.10f, WearableType.SKIRT),
            nonShapeSlider(921, "Tint Red", "Skirt Tint", 1.00f, WearableType.SKIRT),
            nonShapeSlider(922, "Tint Green", "Skirt Tint", 1.00f, WearableType.SKIRT),
            nonShapeSlider(923, "Tint Blue", "Skirt Tint", 1.00f, WearableType.SKIRT),
            // Physics
            nonShapeSlider(10000, "Breast Mass", "Physics", 0.00f, WearableType.PHYSICS),
            nonShapeSlider(10001, "Breast Gravity", "Physics", 0.00f, WearableType.PHYSICS),
            nonShapeSlider(10002, "Breast Drag", "Physics", 0.10f, WearableType.PHYSICS),
            nonShapeSlider(10003, "Breast Bounce", "Physics", 0.00f, WearableType.PHYSICS),
            nonShapeSlider(10018, "Butt Mass", "Physics", 0.00f, WearableType.PHYSICS),
            nonShapeSlider(10021, "Butt Bounce", "Physics", 0.00f, WearableType.PHYSICS),
        )
    }

    /** Combined catalog of all curated sliders across every supported wearable type. */
    val ALL_SLIDERS: List<ShapeSliderSpec> by lazy {
        EDITABLE_SLIDERS + SKIN_SLIDERS + HAIR_SLIDERS + EYES_SLIDERS + CLOTHING_SLIDERS
    }

    /** Lookup table from `avatar_lad.xml` visual parameter ID to its [ShapeSliderSpec] (shape sliders take precedence on shared IDs). */
    val SLIDER_BY_ID: Map<Int, ShapeSliderSpec> by lazy {
        buildMap(ALL_SLIDERS.size) {
            for (spec in ALL_SLIDERS) {
                putIfAbsent(spec.id, spec)
            }
        }
    }

    private val SLIDERS_BY_WEARABLE: Map<WearableType, List<ShapeSliderSpec>> by lazy {
        ALL_SLIDERS.groupBy { it.wearableType }
    }

    private val SLIDERS_BY_WEARABLE_AND_ID: Map<WearableType, Map<Int, ShapeSliderSpec>> by lazy {
        SLIDERS_BY_WEARABLE.mapValues { (_, specs) -> specs.associateBy { it.id } }
    }

    /** Editable texture entry slots for each wearable type (`LLAvatarAppearanceDefines` TE indices). */
    val TEXTURE_SLOTS_BY_WEARABLE: Map<WearableType, List<WearableTextureSlotSpec>> =
        AvatarTextureSlots.WEARABLE_SLOTS
            .groupBy { it.wearableType }
            .mapValues { (_, entries) ->
                entries.map { WearableTextureSlotSpec(it.teIndex, it.wearableType, it.label) }
            }

    /** Return all curated sliders for [wearableType]. */
    fun slidersFor(wearableType: WearableType): List<ShapeSliderSpec> = SLIDERS_BY_WEARABLE[wearableType].orEmpty()

    /** Return the curated slider for [wearableType] matching [paramId], or null if absent. */
    fun sliderFor(wearableType: WearableType, paramId: Int): ShapeSliderSpec? = SLIDERS_BY_WEARABLE_AND_ID[wearableType]?.get(paramId)

    /**
     * Return all canonical `group="0"` wire byte indices owned by [wearableType] from
     * `shape_params.json` (all 83 for [WearableType.SHAPE], all 165 across the 13 non-shape
     * wearable types including 4 for [WearableType.SOCKS], and an empty set for BoM slots
     * and unowned parameters).
     */
    fun wireIndicesFor(wearableType: WearableType): Set<Int> = table.wireIndicesByWearable[wearableType].orEmpty()

    /**
     * Inverse of [projectWireParam]: decode all `group="0"` wire parameters owned by [wearableType]
     * from [visualParams] into their official `avatar_lad.xml` float values keyed by parameter ID.
     * Parameters whose wire index is out of bounds of [visualParams] are omitted.
     */
    fun extractWireParams(
        wearableType: WearableType,
        visualParams: ByteArray,
    ): Map<Int, Float> {
        val owned = table.wireParamsByWearable[wearableType] ?: return emptyMap()
        if (visualParams.isEmpty() || owned.isEmpty()) return emptyMap()
        val result = LinkedHashMap<Int, Float>(owned.size)
        for (wp in owned) {
            if (wp.wireIndex in visualParams.indices) {
                result[wp.id] = wireWeight(visualParams, wp)
            }
        }
        return result
    }

    /**
     * Resolve a verified `group="0"` wire parameter owned by [wearableType] to its
     * `(wireIndex, normalized)` pair using `shape_params.json` `min`/`max` bounds,
     * or `null` if [paramId] is absent from `wireParams` or owned by another wearable type.
     */
    internal fun projectWireParam(
        wearableType: WearableType,
        paramId: Int,
        rawValue: Float,
    ): Pair<Int, Float>? {
        val wp = table.wireParamById[paramId] ?: return null
        if (wp.wearable != wearableType.rlvaName) return null
        val span = wp.max - wp.min
        val normalized = when {
            span > 0f && rawValue.isFinite() -> ((rawValue - wp.min) / span).coerceIn(0f, 1f)
            span > 0f -> ((wp.default - wp.min) / span).coerceIn(0f, 1f)
            else -> 0.5f
        }
        return wp.wireIndex to normalized
    }

    /** Return all curated sliders for [wearableType], grouped by display category in declaration order. */
    fun slidersByCategory(wearableType: WearableType): Map<String, List<ShapeSliderSpec>> = slidersFor(wearableType).groupBy { it.category }

    /** Return all editable texture entry slots for [wearableType]. */
    fun textureSlotsFor(wearableType: WearableType): List<WearableTextureSlotSpec> = TEXTURE_SLOTS_BY_WEARABLE[wearableType].orEmpty()

    /** Ordered shape editor categories (`Body`, `Torso`, `Legs`, `Head`, `Eyes`, `Ears`, `Nose`, `Mouth`, `Chin`). */
    val SHAPE_CATEGORIES: List<String> get() = table.categories

    /** Alias for [SHAPE_CATEGORIES] for appearance editor callers. */
    val SLIDER_CATEGORIES: List<String> get() = SHAPE_CATEGORIES

    /** All 83 `wearable="shape"` slider specs from `avatar_lad.xml` for the Appearance Shape editor. */
    val EDITABLE_SLIDERS: List<ShapeSliderSpec> get() = table.sliders

    /** Return all editable sliders belonging to [category]. */
    fun slidersForCategory(category: String): List<ShapeSliderSpec> = EDITABLE_SLIDERS.filter { it.category == category }

    /** Convert a normalized `0f..1f` slider position to its `avatar_lad.xml` float value. */
    fun normalizedToWearableFloat(spec: ShapeSliderSpec, normalized: Float): Float {
        val clamped = normalized.coerceIn(0f, 1f)
        return spec.valueMin + clamped * (spec.valueMax - spec.valueMin)
    }

    /** Convert an `avatar_lad.xml` float value to a normalized `0f..1f` slider position. */
    fun wearableFloatToNormalized(spec: ShapeSliderSpec, value: Float): Float {
        val span = spec.valueMax - spec.valueMin
        if (span <= 0f || !value.isFinite()) return spec.defaultNormalized
        return ((value - spec.valueMin) / span).coerceIn(0f, 1f)
    }

    /** Build a neutral 249-byte visual-param array initialized to `avatar_lad.xml` default values. */
    fun defaultParams(): ByteArray = table.defaultBytes.copyOf()

    /**
     * Estimate avatar bounding-box `Size` (width, depth, height in meters) for `AgentSetAppearance`
     * from [IDX_HEIGHT] (0..255 mapped to 1.10m..2.40m, neutral 0.50 -> 1.75m), falling back to
     * [DEFAULT_AVATAR_SIZE] when [IDX_HEIGHT] is absent.
     */
    fun estimateAvatarSize(visualParams: ByteArray): Vec3 {
        if (IDX_HEIGHT !in visualParams.indices) return DEFAULT_AVATAR_SIZE
        val normalized = (visualParams[IDX_HEIGHT].toInt() and 0xFF) / 255f
        val heightMeters = 1.10f + normalized * 1.30f
        return Vec3(DEFAULT_AVATAR_SIZE.x, DEFAULT_AVATAR_SIZE.y, heightMeters)
    }

    /** Return true when [visualParams] indicates a male avatar (`IDX_MALE`, id=80 >= 0.5). */
    fun isMaleAvatar(visualParams: ByteArray): Boolean {
        val maleParam = table.maleParam
        val maleWeight = if (maleParam != null) wireWeight(visualParams, maleParam) else 0f
        return maleWeight >= 0.5f
    }

    /** Return true when [spec] applies to an avatar with sex [isMale]. */
    fun matchesAvatarSex(spec: ShapeSliderSpec, isMale: Boolean): Boolean = matchesSex(spec.sex, isMale)

    /** Filter [sliders] to those applicable to an avatar with sex [isMale]. */
    fun filterSlidersForSex(sliders: List<ShapeSliderSpec>, isMale: Boolean): List<ShapeSliderSpec> = sliders.filter { matchesSex(it.sex, isMale) }

    /** Filter [sliders] to those applicable to the avatar sex encoded in [visualParams]. */
    fun filterSlidersForParams(sliders: List<ShapeSliderSpec>, visualParams: ByteArray): List<ShapeSliderSpec> = filterSlidersForSex(sliders, isMaleAvatar(visualParams))

    /**
     * Compute the avatar hover-height Z offset in meters from the `Hover` visual parameter
     * ([IDX_HOVER], `id = 11001`, range `-2.0f..+2.0f`, neutral `0.0f`).
     * Returns `0f` when [IDX_HOVER] is absent or at the neutral midpoint (`127`/`128`).
     */
    fun hoverHeightZ(visualParams: ByteArray): Float {
        if (IDX_HOVER !in visualParams.indices) return 0f
        val rawByte = visualParams[IDX_HOVER].toInt() and 0xFF
        if (rawByte == 127 || rawByte == 128) return 0f
        val normalized = rawByte / 255f
        return (-2.0f + normalized * 4.0f).coerceIn(-2.0f, 2.0f)
    }

    /**
     * Combine Grid Hover (`AvatarAppearance.hoverHeight.z`) and wearable Shape Hover
     * (`visualParams[IDX_HOVER]`), treating non-finite inputs as `0f` and clamping the
     * resulting sum to `-2.0f..+2.0f`.
     */
    fun effectiveHoverHeightZ(gridHoverZ: Float, shapeHoverZ: Float): Float {
        val safeGrid = if (gridHoverZ.isFinite()) gridHoverZ else 0f
        val safeShape = if (shapeHoverZ.isFinite()) shapeHoverZ else 0f
        return (safeGrid + safeShape).coerceIn(-2.0f, 2.0f)
    }

    /**
     * Combine Grid Hover (`appearance.hoverHeight.z`) and wearable Shape Hover
     * (`appearance.visualParams[IDX_HOVER]`), returning `0f` when [appearance] is `null`.
     */
    fun effectiveHoverHeightZ(appearance: AvatarAppearanceState?): Float {
        if (appearance == null) return 0f
        return effectiveHoverHeightZ(appearance.hoverHeight.z, hoverHeightZ(appearance.visualParams))
    }

    /**
     * Resolve the live preview Grid Hover (`SceneStore.hoverHeight`) vector after a slider edit or reset.
     *
     * Wearable Shape Hover (`IDX_HOVER` / `PARAM_ID_HOVER`) is rendered directly from
     * `visualParams[IDX_HOVER]` via [decode] and [effectiveHoverHeightZ], so live shape preview
     * must always preserve Grid Hover ([activeGridHoverZ] when finite and non-zero, otherwise
     * [previousHoverHeight]) without writing Shape Hover into `SceneStore.hoverHeight`.
     */
    fun resolvePreviewHoverHeight(
        editedSpec: ShapeSliderSpec?,
        visualParams: ByteArray,
        previousHoverHeight: Vec3 = Vec3.ZERO,
        activeGridHoverZ: Float? = null,
    ): Vec3 {
        val activeGridHover = activeGridHoverZ
            ?.takeIf { it.isFinite() && abs(it) > 0.005f }
            ?.coerceIn(-2.0f, 2.0f)
        if (activeGridHover != null) {
            return Vec3(previousHoverHeight.x, previousHoverHeight.y, activeGridHover)
        }
        return previousHoverHeight
    }

    /** Decode a [visualParams] byte array of any length into an [AvatarShapeMorph]. */
    fun decode(visualParams: ByteArray): AvatarShapeMorph {
        if (visualParams.isEmpty()) return AvatarShapeMorph.IDENTITY

        val tbl = table
        val isMale = isMaleAvatar(visualParams)

        val scaleDeltas = HashMap<String, FloatArray>(64)
        val offsetDeltas = HashMap<String, FloatArray>(64)

        fun addScale(name: String, dx: Float, dy: Float, dz: Float) {
            val acc = scaleDeltas.getOrPut(name) { FloatArray(3) }
            acc[0] += dx
            acc[1] += dy
            acc[2] += dz
        }

        fun addOffset(name: String, dx: Float, dy: Float, dz: Float) {
            val acc = offsetDeltas.getOrPut(name) { FloatArray(3) }
            acc[0] += dx
            acc[1] += dy
            acc[2] += dz
        }

        fun applySkeleton(morph: CompiledSkeletonMorph?, weight: Float, fallbackWeight: Float) {
            if (morph == null) return
            val w = if (matchesSex(morph.sex, isMale)) weight else fallbackWeight
            if (abs(w) <= 1e-6f) return
            for (b in morph.bones) {
                if (b.hasScale) addScale(b.name, b.sx * w, b.sy * w, b.sz * w)
                if (b.hasOffset) addOffset(b.name, b.ox * w, b.oy * w, b.oz * w)
            }
        }

        fun applyVolume(morph: CompiledVolumeMorph?, weight: Float, fallbackWeight: Float) {
            if (morph == null) return
            val w = if (matchesSex(morph.sex, isMale)) weight else fallbackWeight
            if (abs(w) <= 1e-6f) return
            for (v in morph.volumes) {
                if (v.hasScale) addScale(v.name, v.sx * w, v.sy * w, v.sz * w)
                if (v.hasPos) addOffset(v.name, v.px * w, v.py * w, v.pz * w)
            }
        }

        for (ap in tbl.activeParams) {
            val wire = ap.wire
            val rawW = wireWeight(visualParams, wire)
            val effW = if (matchesSex(wire.sex, isMale)) rawW else wire.default

            applySkeleton(ap.directSkeleton, effW, wire.default)
            applyVolume(ap.directVolume, effW, wire.default)

            for (drv in ap.drivers) {
                val drivenW = if (matchesSex(drv.drivenSex, isMale)) {
                    evalDrivenWeight(drv, wire.min, wire.max, effW)
                } else {
                    drv.drivenDefault
                }
                applySkeleton(tbl.skeletonByParamId[drv.drivenId], drivenW, drv.drivenDefault)
                applyVolume(tbl.volumeByParamId[drv.drivenId], drivenW, drv.drivenDefault)
            }
        }

        // Second Life's `avatar_lad.xml` specifies non-hierarchical per-joint scales (`LLJoint::mScale`),
        // whereas `AvatarRig.computePose()` propagates `worldScale[child] = worldScale[parent] * scaleFor(child)`
        // for standard/Bento joints (and keeps collision volumes unpropagated). Converting standard/Bento
        // target scales to `target[joint] / target[parent]` guarantees `worldScale[joint] == target[joint]`
        // so e.g. `Head Size` does not multiply across `mHead -> mFaceRoot -> mFace*` and `Height` spine
        // Z-scales do not leak into `mCollar*` or `mFace*`.
        val targetScales = HashMap<String, Vec3>(scaleDeltas.size)
        for ((jointName, d) in scaleDeltas) {
            val baseScale = AvatarRig.JOINT_INDEX[jointName]?.let { AvatarRig.JOINTS[it].scale } ?: ONE
            val bx = if (abs(baseScale.x) > 1e-5f) baseScale.x else 1f
            val by = if (abs(baseScale.y) > 1e-5f) baseScale.y else 1f
            val bz = if (abs(baseScale.z) > 1e-5f) baseScale.z else 1f
            val sx = (1f + d[0] / bx).coerceIn(0.20f, 3.0f)
            val sy = (1f + d[1] / by).coerceIn(0.20f, 3.0f)
            val sz = (1f + d[2] / bz).coerceIn(0.20f, 3.0f)
            if (abs(sx - 1f) > 1e-5f || abs(sy - 1f) > 1e-5f || abs(sz - 1f) > 1e-5f) {
                targetScales[jointName] = Vec3(sx, sy, sz)
            }
        }

        val scales = HashMap<String, Vec3>(targetScales.size * 2)
        if (targetScales.isNotEmpty()) {
            for (j in AvatarRig.JOINTS) {
                val isCollisionVolume = j.scale.x != 1f || j.scale.y != 1f || j.scale.z != 1f
                val selfTarget = targetScales[j.name]
                if (isCollisionVolume || j.parent == null) {
                    if (selfTarget != null) scales[j.name] = selfTarget
                } else {
                    val parentTarget = targetScales[j.parent]
                    if (selfTarget != null || parentTarget != null) {
                        val s = selfTarget ?: ONE
                        val p = parentTarget ?: ONE
                        val lx = s.x / p.x
                        val ly = s.y / p.y
                        val lz = s.z / p.z
                        if (abs(lx - 1f) > 1e-5f || abs(ly - 1f) > 1e-5f || abs(lz - 1f) > 1e-5f) {
                            scales[j.name] = Vec3(lx, ly, lz)
                        }
                    }
                }
            }
            for ((jointName, target) in targetScales) {
                if (jointName !in AvatarRig.JOINT_INDEX) {
                    scales[jointName] = target
                }
            }
        }

        val offsets = HashMap<String, Vec3>(offsetDeltas.size)
        for ((jointName, d) in offsetDeltas) {
            if (abs(d[0]) > 1e-6f || abs(d[1]) > 1e-6f || abs(d[2]) > 1e-6f) {
                offsets[jointName] = Vec3(d[0], d[1], d[2])
            }
        }

        val heightSigned = if (IDX_HEIGHT in visualParams.indices) {
            ((visualParams[IDX_HEIGHT].toInt() and 0xFF) / 255f - 0.5f) * 2f
        } else {
            0f
        }
        val heightScale = if (abs(heightSigned) < 0.005f) {
            1f
        } else {
            (1f + heightSigned * 0.25f).coerceIn(0.75f, 1.25f)
        }

        return AvatarShapeMorph(
            jointScales = scales,
            jointOffsets = offsets,
            heightScale = heightScale,
            hasVisualParams = true,
            shapeHoverZ = hoverHeightZ(visualParams),
        )
    }

    /** Extract a normalized `0f..1f` value for one slider from [visualParams]. */
    fun readSlider(visualParams: ByteArray, spec: ShapeSliderSpec): Float = if (spec.paramIndex in visualParams.indices) {
        (visualParams[spec.paramIndex].toInt() and 0xFF) / 255f
    } else {
        spec.defaultNormalized
    }

    /** Return a copy of [visualParams] with [spec] updated to [normalized] (`0f..1f`). */
    fun writeSlider(visualParams: ByteArray, spec: ShapeSliderSpec, normalized: Float): ByteArray {
        val base = if (visualParams.size >= STANDARD_PARAM_COUNT) {
            visualParams.copyOf()
        } else {
            defaultParams().also {
                visualParams.copyInto(it, endIndex = minOf(visualParams.size, it.size))
            }
        }
        if (spec.paramIndex in base.indices) {
            base[spec.paramIndex] = (normalized.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255).toByte()
        }
        return base
    }

    /**
     * Compute the avatar bounding-box size (`Size` LLVector3 in `AgentSetAppearance`)
     * from synced visual shape parameters instead of using a static hardcoded size.
     */
    fun computeAvatarSize(visualParams: ByteArray): Vec3 {
        if (visualParams.isEmpty()) return Vec3(0.45f, 0.60f, 1.75f)
        fun normalized(index: Int, defaultValue: Float): Float = if (index in visualParams.indices) (visualParams[index].toInt() and 0xFF) / 255f else defaultValue
        fun signed(index: Int, neutral: Float = 0.5f): Float = (normalized(index, neutral) - neutral) * 2f

        val heightNorm = normalized(IDX_HEIGHT, 0.50f)
        val legLen = signed(IDX_LEG_LENGTH)
        val torsoLen = signed(IDX_TORSO_LENGTH)
        val neckLen = signed(IDX_NECK_LENGTH)
        val headSize = signed(IDX_HEAD_SIZE)
        val thickness = signed(IDX_BODY_THICKNESS, 0.45f)
        val fat = signed(IDX_BODY_FAT, 0.25f)
        val shoulders = signed(IDX_SHOULDER_WIDTH)

        val girth = thickness * 0.5f + fat * 0.5f
        val sizeX = (0.45f + girth * 0.08f).coerceIn(0.30f, 0.85f)
        val sizeY = (0.60f + shoulders * 0.10f + girth * 0.06f).coerceIn(0.35f, 1.00f)
        val sizeZ = (1.35f + heightNorm * 0.80f + legLen * 0.14f + torsoLen * 0.10f + neckLen * 0.04f + headSize * 0.04f)
            .coerceIn(0.90f, 2.60f)
        return Vec3(sizeX, sizeY, sizeZ)
    }

    private fun wireWeight(visualParams: ByteArray, wp: WireParamJson): Float {
        if (wp.wireIndex !in visualParams.indices) return wp.default
        val u = (visualParams[wp.wireIndex].toInt() and 0xFF) / 255f
        return wp.min + u * (wp.max - wp.min)
    }

    private fun matchesSex(sex: String?, isMale: Boolean): Boolean = when (sex) {
        "male" -> isMale
        "female" -> !isMale
        else -> true
    }

    /** Exact port of Second Life's `LLDriverParam::getDrivenWeight()`. */
    private fun evalDrivenWeight(
        d: DriverJson,
        driverMin: Float,
        driverMax: Float,
        inputWeight: Float,
    ): Float = when {
        inputWeight <= d.min1 -> {
            if (d.min1 == d.max1 && d.min1 <= driverMin) d.drivenMax else d.drivenMin
        }

        inputWeight <= d.max1 -> {
            val span = d.max1 - d.min1
            val t = if (span > 1e-6f) (inputWeight - d.min1) / span else 1f
            d.drivenMin + t * (d.drivenMax - d.drivenMin)
        }

        inputWeight <= d.max2 -> d.drivenMax

        inputWeight <= d.min2 -> {
            val span = d.min2 - d.max2
            val t = if (span > 1e-6f) (inputWeight - d.max2) / span else 1f
            d.drivenMax + t * (d.drivenMin - d.drivenMax)
        }

        else -> {
            if (d.max2 >= driverMax) d.drivenMax else d.drivenMin
        }
    }

    private fun loadTable(): CompiledShapeTable {
        val stream = VisualParams::class.java.classLoader?.getResourceAsStream(RESOURCE_PATH)
            ?: VisualParams::class.java.getResourceAsStream("/$RESOURCE_PATH")
            ?: error("Missing bundled avatar shape parameter resource: $RESOURCE_PATH")
        val raw = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val parsed = JSON.decodeFromString<ShapeParamsTableJson>(raw)

        val defaultBytes = ByteArray(STANDARD_PARAM_COUNT) { 128.toByte() }
        val transmittedParamIds = IntArray(parsed.wireParams.size)
        val wireIndexById = HashMap<Int, Int>(parsed.wireParams.size)
        var maleParam: WireParamJson? = null
        for ((idx, wp) in parsed.wireParams.withIndex()) {
            transmittedParamIds[idx] = wp.id
            wireIndexById[wp.id] = wp.wireIndex
            if (wp.wireIndex in defaultBytes.indices) {
                val span = wp.max - wp.min
                val norm = if (span > 1e-6f) ((wp.default - wp.min) / span).coerceIn(0f, 1f) else 0.5f
                defaultBytes[wp.wireIndex] = (norm * 255f).roundToInt().coerceIn(0, 255).toByte()
            }
            if (wp.wireIndex == IDX_MALE) {
                maleParam = wp
            }
        }

        val wireById = parsed.wireParams.associateBy { it.id }
        val wearableByRlvaName = WearableType.entries.associateBy { it.rlvaName }
        val wireParamsByWearable = HashMap<WearableType, MutableList<WireParamJson>>()
        for (wp in parsed.wireParams) {
            val wearableType = wp.wearable?.let(wearableByRlvaName::get) ?: continue
            wireParamsByWearable.getOrPut(wearableType) { ArrayList() }.add(wp)
        }
        val immutableWireParamsByWearable = wireParamsByWearable.mapValues { (_, list) -> list.toList() }
        val wireIndicesByWearable = immutableWireParamsByWearable.mapValues { (_, list) ->
            val indices = LinkedHashSet<Int>(list.size)
            for (wp in list) {
                if (wp.wireIndex >= 0) {
                    indices.add(wp.wireIndex)
                }
            }
            Collections.unmodifiableSet(indices)
        }

        val skelMap = HashMap<Int, CompiledSkeletonMorph>(parsed.skeletonMorphs.size)
        for (sm in parsed.skeletonMorphs) {
            val bones = sm.bones.map { b ->
                val sc = b.scale
                val off = b.offset
                CompiledBoneDelta(
                    name = b.name,
                    sx = sc?.getOrNull(0) ?: 0f,
                    sy = sc?.getOrNull(1) ?: 0f,
                    sz = sc?.getOrNull(2) ?: 0f,
                    hasScale = sc != null && sc.size == 3,
                    ox = off?.getOrNull(0) ?: 0f,
                    oy = off?.getOrNull(1) ?: 0f,
                    oz = off?.getOrNull(2) ?: 0f,
                    hasOffset = off != null && off.size == 3,
                )
            }.toTypedArray()
            skelMap[sm.paramId] = CompiledSkeletonMorph(sm.sex, bones)
        }

        val volMap = HashMap<Int, CompiledVolumeMorph>(parsed.volumeMorphs.size)
        for (vm in parsed.volumeMorphs) {
            val vols = vm.volumes.map { v ->
                val sc = v.scale
                val pos = v.pos
                CompiledVolumeDelta(
                    name = v.name,
                    sx = sc?.getOrNull(0) ?: 0f,
                    sy = sc?.getOrNull(1) ?: 0f,
                    sz = sc?.getOrNull(2) ?: 0f,
                    hasScale = sc != null && sc.size == 3,
                    px = pos?.getOrNull(0) ?: 0f,
                    py = pos?.getOrNull(1) ?: 0f,
                    pz = pos?.getOrNull(2) ?: 0f,
                    hasPos = pos != null && pos.size == 3,
                )
            }.toTypedArray()
            volMap[vm.paramId] = CompiledVolumeMorph(vm.sex, vols)
        }

        val driversByDriverId = parsed.drivers.groupBy { it.driverId }
        val activeList = ArrayList<CompiledActiveParam>(96)
        for (wp in parsed.wireParams) {
            val directSkel = skelMap[wp.id]
            val directVol = volMap[wp.id]
            val drvs = driversByDriverId[wp.id].orEmpty()
            if (directSkel != null || directVol != null || drvs.isNotEmpty()) {
                activeList += CompiledActiveParam(
                    wire = wp,
                    directSkeleton = directSkel,
                    directVolume = directVol,
                    drivers = drvs.toTypedArray(),
                )
            }
        }

        val activeParamIds = activeList.mapTo(HashSet(activeList.size)) { it.wire.id }
        val sliders = parsed.sliders.map { s ->
            val wp = wireById[s.id]
            ShapeSliderSpec(
                id = s.id,
                paramIndex = s.wireIndex,
                label = s.label,
                category = s.category,
                defaultNormalized = s.defaultNormalized,
                sex = s.sex,
                wearableParamId = s.id,
                valueMin = wp?.min ?: 0f,
                valueMax = wp?.max ?: 1f,
                hasLocalVisualEffect = s.id in activeParamIds || s.id == PARAM_ID_HOVER,
            )
        }

        return CompiledShapeTable(
            categories = parsed.categories,
            sliders = sliders,
            defaultBytes = defaultBytes,
            transmittedParamIds = transmittedParamIds,
            wireIndexById = wireIndexById,
            wireParamById = wireById,
            wireParamsByWearable = immutableWireParamsByWearable,
            wireIndicesByWearable = wireIndicesByWearable,
            maleParam = maleParam,
            activeParams = activeList.toTypedArray(),
            skeletonByParamId = skelMap,
            volumeByParamId = volMap,
        )
    }
}
