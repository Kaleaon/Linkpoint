package app.linkpoint.core.scene

import app.linkpoint.core.llsd.LlsdBinary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.UUID

/**
 * PBR material assets and per-face overrides (design §6, Phase 4 PBR end-to-end,
 * step 2). Grounded in the official viewer at pinned commit cf58687
 * (cf5868712b8a6cad93f7bdca550206a318f6c7fa): indra/llprimitive/llgltfmaterial.cpp
 * (.h, _templates.h) and indra/newview/llgltfmateriallist.cpp (spec-captures
 * sessions 37 + 42). Pure Kotlin, JVM-testable.
 *
 * Two shapes, kept apart (the official viewer keeps them apart too):
 * - A material *asset*: LLSD envelope {version, type, data} fetched over the
 *   ViewerAsset cap (`/?material_id=<uuid>`, AT_MATERIAL = 57); `data` is a glTF
 *   JSON string, model index 0 only.
 * - A per-face *override*: one entry of the `od` array in a GenericStreamingMessage
 *   method 0x4175 payload, LLSD Notation {id, te, od}.
 */
enum class AlphaMode { OPAQUE, BLEND, MASK }

/**
 * Texture slots, in LLGLTFMaterial::TextureInfo order.
 * Ordinals 0..3 match Second Life 0x4175 override arrays; OCCLUSION is appended at ordinal 4.
 */
enum class TextureSlot { BASE_COLOR, NORMAL, METALLIC_ROUGHNESS, EMISSIVE, OCCLUSION }

/** UV transform for one texture slot (KHR_texture_transform; identity when absent). */
data class TextureTransform(
    val offsetU: Float = 0f,
    val offsetV: Float = 0f,
    val scaleU: Float = 1f,
    val scaleV: Float = 1f,
    val rotation: Float = 0f,
)

/**
 * Per-field override for a single slot's [TextureTransform] (`ti` entry in a 0x4175
 * override payload). Every field is nullable: null means "leave the base asset's
 * value untouched" when merged in [ResolvedPbr.resolve].
 */
data class TextureTransformOverride(
    val offsetU: Float? = null,
    val offsetV: Float? = null,
    val scaleU: Float? = null,
    val scaleV: Float? = null,
    val rotation: Float? = null,
) {
    val isEmpty: Boolean
        get() = offsetU == null && offsetV == null && scaleU == null && scaleV == null && rotation == null

    fun applyTo(base: TextureTransform): TextureTransform = TextureTransform(
        offsetU = offsetU ?: base.offsetU,
        offsetV = offsetV ?: base.offsetV,
        scaleU = scaleU ?: base.scaleU,
        scaleV = scaleV ?: base.scaleV,
        rotation = rotation ?: base.rotation,
    )

    companion object {
        fun from(transform: TextureTransform): TextureTransformOverride = TextureTransformOverride(
            offsetU = transform.offsetU,
            offsetV = transform.offsetV,
            scaleU = transform.scaleU,
            scaleV = transform.scaleV,
            rotation = transform.rotation,
        )
    }
}

/**
 * A parsed PBR material asset (LLGLTFMaterial). Factors default to the pinned
 * sDefault values (session 182): metallic/roughness 1.0, base colour (1,1,1,1),
 * emissive (0,0,0), alpha cutoff 0.5, OPAQUE, single-sided. A null texture id
 * means the slot has no texture (the official viewer leaves it the null UUID).
 */
data class GltfMaterial(
    val baseColor: FloatArray = floatArrayOf(1f, 1f, 1f, 1f),
    val metallicFactor: Float = 1f,
    val roughnessFactor: Float = 1f,
    val emissive: FloatArray = floatArrayOf(0f, 0f, 0f),
    val alphaMode: AlphaMode = AlphaMode.OPAQUE,
    val alphaCutoff: Float = 0.5f,
    val doubleSided: Boolean = false,
    val textures: Map<TextureSlot, UUID> = emptyMap(),
    val transforms: Map<TextureSlot, TextureTransform> = emptyMap(),
    val normalScale: Float = 1f,
    val occlusionStrength: Float = if (TextureSlot.OCCLUSION in textures) 1f else 0f,
    val emissiveStrength: Float = 1f,
) {
    /**
     * Serialize this material as a glTF 2.0 JSON string with the material at index 0 —
     * the inverse of [parseGltf], and the `gltf_json` payload `queueModify` sends
     * (the official viewer's `LLGLTFMaterial::asJSON`, used by
     * `LLGLTFMaterialList::queueModify`, llgltfmateriallist.cpp:325-338). Texture
     * slots become `textures[]`/`images[]` entries with the UUID as the image URI
     * (the form [parseGltf] reads back); a non-identity transform is emitted as
     * `KHR_texture_transform` on that slot's texture info. Defaults that match
     * glTF's own defaults (OPAQUE, single-sided, cutoff 0.5) are omitted, so a
     * default material serializes as a bare material object — parseGltf restores
     * the same values either way.
     */
    fun toGltfJson(): String {
        val textureIndex = LinkedHashMap<TextureSlot, Int>()
        val images = ArrayList<java.util.UUID>()
        val texturesJson = buildJsonArray {
            var idx = 0
            for (slot in TextureSlot.entries) {
                val id = textures[slot] ?: continue
                if (slot == TextureSlot.OCCLUSION) {
                    val mrId = textures[TextureSlot.METALLIC_ROUGHNESS]
                    val mrIdx = textureIndex[TextureSlot.METALLIC_ROUGHNESS]
                    if (mrId != null && mrId == id && mrIdx != null) {
                        textureIndex[TextureSlot.OCCLUSION] = mrIdx
                        continue
                    }
                }
                textureIndex[slot] = idx++
                addJsonObject { put("source", JsonPrimitive(images.size)) }
                images += id
            }
        }
        fun JsonObjectBuilder.textureInfo(
            slot: TextureSlot,
            key: String,
            extra: (JsonObjectBuilder.() -> Unit)? = null,
        ) {
            val idx = textureIndex[slot] ?: return
            putJsonObject(key) {
                put("index", JsonPrimitive(idx))
                extra?.invoke(this)
                val xf = transforms[slot] ?: TextureTransform()
                if (xf != TextureTransform()) {
                    putJsonObject("extensions") {
                        putJsonObject("KHR_texture_transform") {
                            putJsonArray("offset") {
                                add(JsonPrimitive(xf.offsetU))
                                add(JsonPrimitive(xf.offsetV))
                            }
                            putJsonArray("scale") {
                                add(JsonPrimitive(xf.scaleU))
                                add(JsonPrimitive(xf.scaleV))
                            }
                            if (xf.rotation != 0f) put("rotation", JsonPrimitive(xf.rotation))
                        }
                    }
                }
            }
        }
        return buildJsonObject {
            putJsonObject("asset") {
                put("version", JsonPrimitive("2.0"))
                put("generator", JsonPrimitive("Linkpoint"))
            }
            putJsonArray("materials") {
                addJsonObject {
                    putJsonObject("pbrMetallicRoughness") {
                        putJsonArray("baseColorFactor") { for (f in baseColor) add(JsonPrimitive(f)) }
                        put("metallicFactor", JsonPrimitive(metallicFactor))
                        put("roughnessFactor", JsonPrimitive(roughnessFactor))
                        textureInfo(TextureSlot.BASE_COLOR, "baseColorTexture")
                        textureInfo(TextureSlot.METALLIC_ROUGHNESS, "metallicRoughnessTexture")
                    }
                    textureInfo(TextureSlot.NORMAL, "normalTexture") {
                        if (normalScale != 1f) put("scale", JsonPrimitive(normalScale))
                    }
                    if (TextureSlot.OCCLUSION in textures) {
                        textureInfo(TextureSlot.OCCLUSION, "occlusionTexture") {
                            if (occlusionStrength != 1f) put("strength", JsonPrimitive(occlusionStrength))
                        }
                    } else if (occlusionStrength > 0f) {
                        textureInfo(TextureSlot.METALLIC_ROUGHNESS, "occlusionTexture") {
                            if (occlusionStrength != 1f) put("strength", JsonPrimitive(occlusionStrength))
                        }
                    }
                    textureInfo(TextureSlot.EMISSIVE, "emissiveTexture")
                    putJsonArray("emissiveFactor") { for (f in emissive) add(JsonPrimitive(f)) }
                    if (alphaMode != AlphaMode.OPAQUE) put("alphaMode", JsonPrimitive(alphaMode.name))
                    if (alphaCutoff != 0.5f) put("alphaCutoff", JsonPrimitive(alphaCutoff))
                    if (doubleSided) put("doubleSided", JsonPrimitive(true))
                    if (emissiveStrength != 1f) {
                        putJsonObject("extensions") {
                            putJsonObject("KHR_materials_emissive_strength") {
                                put("emissiveStrength", JsonPrimitive(emissiveStrength))
                            }
                        }
                    }
                }
            }
            if (texturesJson.isNotEmpty()) put("textures", texturesJson)
            if (images.isNotEmpty()) {
                putJsonArray("images") {
                    for (id in images) addJsonObject { put("uri", JsonPrimitive(id.toString())) }
                }
            }
        }.toString()
    }

    companion object {
        const val ASSET_TYPE = "GLTF 2.0"
        val ACCEPTED_ASSET_VERSIONS = setOf("1.0", "1.1")

        /**
         * Parse one material asset's raw bytes: LLSD envelope, then the glTF JSON
         * in `data`, model index 0 only (LLGLTFMaterialList::onAssetLoadComplete
         * + LLGLTFMaterial::setFromModel(model, 0)). Throws IllegalArgumentException
         * on a bad envelope, a rejected version/type, or unparseable glTF JSON.
         * Image data inside the JSON is refused (the official viewer's fromJSON
         * image loader returns false) — images arrive as UUIDs in the URI.
         */
        fun parseAsset(bytes: ByteArray): GltfMaterial {
            val envelope = LlsdBinary.parse(bytes).value as? Map<*, *>
                ?: throw IllegalArgumentException("Material asset is not an LLSD map")
            val version = envelope["version"] as? String
                ?: throw IllegalArgumentException("Material asset has no version")
            require(version in ACCEPTED_ASSET_VERSIONS) { "Unaccepted material asset version '$version'" }
            val type = envelope["type"] as? String
                ?: throw IllegalArgumentException("Material asset has no type")
            require(type == ASSET_TYPE) { "Material asset type '$type' is not '$ASSET_TYPE'" }
            val data = envelope["data"] as? String
                ?: throw IllegalArgumentException("Material asset has no data string")
            return parseGltf(data)
        }

        /** Parse the glTF JSON string of a material asset (model index 0 only). */
        fun parseGltf(json: String): GltfMaterial {
            val root = Json.parseToJsonElement(json).jsonObject
            val materials = root["materials"]?.jsonArray
                ?: throw IllegalArgumentException("glTF JSON has no materials array")
            require(materials.isNotEmpty()) { "glTF JSON materials array is empty" }
            val mat = materials[0].jsonObject
            val textures = root["textures"]?.jsonArray
            val images = root["images"]?.jsonArray

            fun textureSlot(slot: TextureSlot, info: JsonObject?): Pair<UUID?, TextureTransform> {
                if (info == null) return null to TextureTransform()
                val index = info["index"]?.jsonPrimitive?.intOrNull ?: return null to TextureTransform()
                val uri = textures?.getOrNull(index)?.jsonObject
                    ?.get("source")?.jsonPrimitive?.intOrNull
                    ?.let { images?.getOrNull(it)?.jsonObject?.get("uri")?.jsonPrimitive?.content }
                val id = uri?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                val ext = info["extensions"]?.jsonObject?.get("KHR_texture_transform")?.jsonObject
                val transform = if (ext == null) {
                    TextureTransform()
                } else {
                    TextureTransform(
                        offsetU = ext["offset"]?.jsonArray?.floatAt(0) ?: 0f,
                        offsetV = ext["offset"]?.jsonArray?.floatAt(1) ?: 0f,
                        scaleU = ext["scale"]?.jsonArray?.floatAt(0) ?: 1f,
                        scaleV = ext["scale"]?.jsonArray?.floatAt(1) ?: 1f,
                        rotation = ext["rotation"]?.jsonPrimitive?.floatOrNull ?: 0f,
                    )
                }
                return id to transform
            }

            val pbr = mat["pbrMetallicRoughness"] as? JsonObject ?: JsonObject(emptyMap())
            val normalInfo = mat["normalTexture"] as? JsonObject
            val occlusionInfo = mat["occlusionTexture"] as? JsonObject
            val emissiveStrengthExt = (mat["extensions"] as? JsonObject)
                ?.get("KHR_materials_emissive_strength") as? JsonObject
            val (baseTex, baseXform) = textureSlot(TextureSlot.BASE_COLOR, pbr["baseColorTexture"] as? JsonObject)
            val (mrTex, mrXform) = textureSlot(TextureSlot.METALLIC_ROUGHNESS, pbr["metallicRoughnessTexture"] as? JsonObject)
            val (normalTex, normalXform) = textureSlot(TextureSlot.NORMAL, normalInfo)
            val (emissiveTex, emissiveXform) = textureSlot(TextureSlot.EMISSIVE, mat["emissiveTexture"] as? JsonObject)
            val (occlusionTex, occlusionXform) = textureSlot(TextureSlot.OCCLUSION, occlusionInfo)

            val normalScale = (normalInfo?.get("scale") as? JsonPrimitive)
                ?.floatOrNull
                ?.takeIf { it.isFinite() }
                ?: 1f
            val occlusionStrength = if (occlusionTex != null) {
                (occlusionInfo?.get("strength") as? JsonPrimitive)
                    ?.floatOrNull
                    ?.takeIf { it.isFinite() }
                    ?.coerceIn(0f, 1f)
                    ?: 1f
            } else {
                0f
            }
            val emissiveStrength = (emissiveStrengthExt?.get("emissiveStrength") as? JsonPrimitive)
                ?.floatOrNull
                ?.takeIf { it.isFinite() }
                ?.coerceAtLeast(0f)
                ?: 1f

            return GltfMaterial(
                baseColor = pbr["baseColorFactor"]?.jsonArray?.floatArray(4) ?: floatArrayOf(1f, 1f, 1f, 1f),
                metallicFactor = pbr["metallicFactor"]?.jsonPrimitive?.floatOrNull?.coerceIn(0f, 1f) ?: 1f,
                roughnessFactor = pbr["roughnessFactor"]?.jsonPrimitive?.floatOrNull?.coerceIn(0f, 1f) ?: 1f,
                emissive = mat["emissiveFactor"]?.jsonArray?.floatArray(3) ?: floatArrayOf(0f, 0f, 0f),
                alphaMode = when (mat["alphaMode"]?.jsonPrimitive?.content) {
                    "MASK" -> AlphaMode.MASK
                    "BLEND" -> AlphaMode.BLEND
                    else -> AlphaMode.OPAQUE
                },
                alphaCutoff = mat["alphaCutoff"]?.jsonPrimitive?.floatOrNull?.coerceIn(0f, 1f) ?: 0.5f,
                doubleSided = mat["doubleSided"]?.jsonPrimitive?.booleanOrNull ?: false,
                textures = mapOfNotNull(
                    TextureSlot.BASE_COLOR to baseTex,
                    TextureSlot.NORMAL to normalTex,
                    TextureSlot.METALLIC_ROUGHNESS to mrTex,
                    TextureSlot.EMISSIVE to emissiveTex,
                    TextureSlot.OCCLUSION to occlusionTex,
                ),
                transforms = mapOf(
                    TextureSlot.BASE_COLOR to baseXform,
                    TextureSlot.NORMAL to normalXform,
                    TextureSlot.METALLIC_ROUGHNESS to mrXform,
                    TextureSlot.EMISSIVE to emissiveXform,
                    TextureSlot.OCCLUSION to occlusionXform,
                ),
                normalScale = normalScale,
                occlusionStrength = occlusionStrength,
                emissiveStrength = emissiveStrength,
            )
        }

        private fun JsonArray.floatAt(i: Int): Float? = getOrNull(i)?.jsonPrimitive?.floatOrNull

        private fun JsonArray.floatArray(n: Int): FloatArray? {
            if (size < n) return null
            val out = FloatArray(n)
            for (i in 0 until n) out[i] = floatAt(i) ?: return null
            return out
        }

        private fun <K, V> mapOfNotNull(vararg pairs: Pair<K, V?>): Map<K, V> = pairs.mapNotNull { (k, v) -> if (v == null) null else k to v }.toMap()
    }
}

/**
 * One per-face override, as carried in the `od` array of a 0x4175 payload
 * (LLGLTFMaterial::applyOverrideLLSD, pinned cf58687). Every field is nullable:
 * absent means "this override does not touch the field" — the trunk tracks
 * presence, so it does not need the official viewer's epsilon-nudge hack for
 * default-valued overrides.
 */
data class MaterialOverride(
    val baseColor: FloatArray? = null,
    val emissive: FloatArray? = null,
    val metallicFactor: Float? = null,
    val roughnessFactor: Float? = null,
    val alphaMode: AlphaMode? = null,
    val alphaCutoff: Float? = null,
    val doubleSided: Boolean? = null,
    /** Texture UUIDs by slot index (GLTF_TEXTURE_INFO order); null entries are untouched. */
    val textures: List<UUID?> = emptyList(),
    val transforms: Map<TextureSlot, TextureTransformOverride> = emptyMap(),
) {
    companion object {
        /** Parse one per-face override map (an element of the 0x4175 `od` array). */
        fun parse(map: Map<*, *>): MaterialOverride {
            fun numbers(key: String, n: Int): FloatArray? {
                val list = map[key] as? List<*> ?: return null
                if (list.size < n) return null
                val out = FloatArray(n)
                for (i in 0 until n) out[i] = (list[i] as? Number)?.toFloat() ?: return null
                return out
            }
            fun real(key: String): Float? = (map[key] as? Number)?.toFloat()
            // "am" is an integer AlphaMode at the pinned commit (0 OPAQUE / 1 BLEND /
            // 2 MASK); the string form ("MASK"/"BLEND") is accepted too, for tolerance.
            val alphaMode = when (val am = map["am"]) {
                is Number -> when (am.toInt()) {
                    1 -> AlphaMode.BLEND
                    2 -> AlphaMode.MASK
                    else -> AlphaMode.OPAQUE
                }

                is String -> when (am) {
                    "MASK" -> AlphaMode.MASK
                    "BLEND" -> AlphaMode.BLEND
                    else -> AlphaMode.OPAQUE
                }

                else -> null
            }
            val texList = (map["tex"] as? List<*>)?.map { el ->
                when (el) {
                    is UUID -> el
                    is String -> runCatching { UUID.fromString(el) }.getOrNull()
                    else -> null
                }
            } ?: emptyList()
            val transforms = LinkedHashMap<TextureSlot, TextureTransformOverride>()
            val ti = map["ti"] as? List<*>
            if (ti != null) {
                for ((i, slot) in TextureSlot.entries.withIndex()) {
                    val entry = ti.getOrNull(i) as? Map<*, *> ?: continue
                    val oList = entry["o"] as? List<*>
                    val sList = entry["s"] as? List<*>
                    val overrideXform = TextureTransformOverride(
                        offsetU = (oList?.getOrNull(0) as? Number)?.toFloat(),
                        offsetV = (oList?.getOrNull(1) as? Number)?.toFloat(),
                        scaleU = (sList?.getOrNull(0) as? Number)?.toFloat(),
                        scaleV = (sList?.getOrNull(1) as? Number)?.toFloat(),
                        rotation = (entry["r"] as? Number)?.toFloat(),
                    )
                    if (!overrideXform.isEmpty) {
                        transforms[slot] = overrideXform
                    }
                }
            }
            return MaterialOverride(
                baseColor = numbers("bc", 4),
                emissive = numbers("ec", 3),
                metallicFactor = real("mf"),
                roughnessFactor = real("rf"),
                alphaMode = alphaMode,
                alphaCutoff = real("ac"),
                doubleSided = map["ds"] as? Boolean,
                textures = texList,
                transforms = transforms,
            )
        }
    }
}

/** One 0x4175 payload: the object's local id plus its per-face overrides. */
data class OverridePayload(val localId: Int, val faces: List<Pair<Int, MaterialOverride>>)

/** The 0x4175 wire ceiling: at most MAX_TES faces per message (llmin(tes.size(), MAX_TES)). */
const val MAX_TES = 45

/**
 * ExtraParams type for the per-face base glTF material UUIDs (design §6, step 3b;
 * pinned official viewer cf58687, indra/llprimitive/llprimitive.h:100–113,
 * anonymous enum in LLNetworkData). 0x50 is PARAMS_RESERVED (server-side), NOT
 * the render-material type — an earlier 0x50 guess was wrong and is withdrawn.
 */
const val PARAMS_RENDER_MATERIAL = 0x80

/**
 * Parse an LLRenderMaterialParams payload (the ParamData of a PARAMS_RENDER_MATERIAL
 * extra parameter in an ObjectUpdate): a U8 entry count followed by [count] entries
 * of (U8 te_idx, 16-byte UUID) (LLRenderMaterialParams::unpack, llprimitive.cpp:2350;
 * OpenSim PrimitiveBaseShape.ReadRenderMaterials). Returns a face-indexed list where
 * omitted faces have the null UUID. Throws IllegalArgumentException when the bytes
 * are empty or too short for the claimed count.
 */
fun parseRenderMaterialParams(data: ByteArray): List<java.util.UUID> {
    if (data.isEmpty()) throw IllegalArgumentException("RenderMaterialParams: empty payload")
    val count = data[0].toInt() and 0xFF
    require(1 + count * 17 <= data.size) { "RenderMaterialParams: count $count exceeds payload" }
    if (count == 0) return emptyList()
    val entries = ArrayList<Pair<Int, java.util.UUID>>(count)
    var maxFace = -1
    var p = 1
    repeat(count) {
        val teIdx = data[p++].toInt() and 0xFF
        var msb = 0L
        var lsb = 0L
        for (i in 0 until 8) msb = (msb shl 8) or (data[p + i].toLong() and 0xFF)
        for (i in 8 until 16) lsb = (lsb shl 8) or (data[p + i].toLong() and 0xFF)
        p += 16
        entries += teIdx to java.util.UUID(msb, lsb)
        if (teIdx > maxFace) maxFace = teIdx
    }
    val out = MutableList(maxFace + 1) { java.util.UUID(0, 0) }
    for ((teIdx, id) in entries) out[teIdx] = id
    return out
}

/**
 * Encode an LLRenderMaterialParams payload: a U8 entry count followed by one
 * (U8 te_idx, 16-byte big-endian UUID) entry per face — the inverse of
 * [parseRenderMaterialParams] and the ParamData the viewer sends in
 * ObjectExtraParams for type 0x80 (LLRenderMaterialParams::pack / OpenSim
 * PrimitiveBaseShape.ReadRenderMaterials).
 */
fun renderMaterialPayload(ids: List<java.util.UUID>): ByteArray {
    require(ids.size <= 255) { "RenderMaterialParams: count ${ids.size} exceeds U8 max" }
    val out = ByteArray(1 + ids.size * 17)
    out[0] = ids.size.toByte()
    var p = 1
    ids.forEachIndexed { idx, id ->
        out[p++] = idx.toByte()
        for (s in 56 downTo 0 step 8) out[p++] = ((id.mostSignificantBits ushr s) and 0xFF).toByte()
        for (s in 56 downTo 0 step 8) out[p++] = ((id.leastSignificantBits ushr s) and 0xFF).toByte()
    }
    return out
}

/** GenericStreamingMessage method for GLTF material overrides (llgenericstreamingmessage.h L37–40). */
const val METHOD_GLTF_MATERIAL_OVERRIDE = 0x4175

/**
 * Parse a GenericStreamingMessage 0x4175 payload (LLSD Notation, keys `id`/`te`/`od`).
 * Faces beyond [MAX_TES] are dropped, matching the official viewer's llmin cap.
 * Faces not listed keep no override — the caller nulls any existing override for
 * them (LLGLTFMaterialList::applyOverrideMessage). The GenericStreamingMessage
 * codec arm that delivers this payload to this parser is a later chunk.
 */
fun parseOverridePayload(data: ByteArray): OverridePayload {
    val top = LlsdBinary.parse(data).value as? Map<*, *>
        ?: throw IllegalArgumentException("0x4175 payload is not an LLSD map")
    val localId = (top["id"] as? Number)?.toInt()
        ?: throw IllegalArgumentException("0x4175 payload has no id")
    val tes = (top["te"] as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }
        ?: throw IllegalArgumentException("0x4175 payload has no te array")
    val ods = (top["od"] as? List<*>) ?: emptyList<Any?>()
    val faces = tes.take(MAX_TES).mapIndexed { i, face ->
        face to ((ods.getOrNull(i) as? Map<*, *>)?.let { MaterialOverride.parse(it) } ?: MaterialOverride())
    }
    return OverridePayload(localId, faces)
}

/**
 * The effective PBR values for one face after asset + override resolution:
 * per field, override → base asset → sDefault. Factors clamp to [0,1]
 * (setFromModel clamps; applyOverrideLLSD does not, so resolve clamps).
 * The face colour × texture multiply happens in the renderer; [baseColor] here
 * is the material factor only.
 */
data class ResolvedPbr(
    val baseColor: FloatArray,
    val metallic: Float,
    val roughness: Float,
    val emissive: FloatArray,
    val alphaMode: AlphaMode,
    val alphaCutoff: Float,
    val doubleSided: Boolean,
    val textures: Map<TextureSlot, UUID>,
    val transforms: Map<TextureSlot, TextureTransform>,
    val normalScale: Float = 1f,
    val occlusionStrength: Float = if (TextureSlot.OCCLUSION in textures) 1f else 0f,
    val emissiveStrength: Float = 1f,
    val legacySpecular: LegacySpecularParams? = null,
) {
    companion object {
        fun resolve(base: GltfMaterial?, override: MaterialOverride?): ResolvedPbr {
            val o = override
            val textures = LinkedHashMap<TextureSlot, UUID>()
            textures.putAll(base?.textures ?: emptyMap())
            val baseMrId = base?.textures?.get(TextureSlot.METALLIC_ROUGHNESS)
            val baseOccId = base?.textures?.get(TextureSlot.OCCLUSION)
            val basePackedOrm = baseMrId != null && baseOccId != null && baseMrId == baseOccId
            val baseMrXform = base?.transforms?.get(TextureSlot.METALLIC_ROUGHNESS) ?: TextureTransform()
            val baseOccXform = base?.transforms?.get(TextureSlot.OCCLUSION) ?: TextureTransform()
            val basePackedOrmTransform = basePackedOrm && baseMrXform == baseOccXform

            o?.textures?.forEachIndexed { i, id ->
                val slot = TextureSlot.entries.getOrNull(i) ?: return@forEachIndexed
                if (id != null) textures[slot] = id
            }
            val overrideMrId = o?.textures?.getOrNull(TextureSlot.METALLIC_ROUGHNESS.ordinal)
            val overrideOccId = o?.textures?.getOrNull(TextureSlot.OCCLUSION.ordinal)
            if (basePackedOrm && overrideMrId != null && overrideOccId == null) {
                textures[TextureSlot.OCCLUSION] = overrideMrId
            }

            val transforms = LinkedHashMap<TextureSlot, TextureTransform>()
            transforms.putAll(base?.transforms ?: emptyMap())
            o?.transforms?.forEach { (slot, xformOverride) ->
                if (!xformOverride.isEmpty) {
                    val baseXform = transforms[slot] ?: TextureTransform()
                    transforms[slot] = xformOverride.applyTo(baseXform)
                }
            }
            val overrideMrXform = o?.transforms?.get(TextureSlot.METALLIC_ROUGHNESS)
            val overrideOccXform = o?.transforms?.get(TextureSlot.OCCLUSION)
            if (basePackedOrmTransform && overrideMrXform != null && !overrideMrXform.isEmpty &&
                (overrideOccXform == null || overrideOccXform.isEmpty)
            ) {
                transforms[TextureSlot.OCCLUSION] = overrideMrXform.applyTo(baseOccXform)
            }

            val hasOcclusion = textures[TextureSlot.OCCLUSION] != null
            val occlusionStrength = if (hasOcclusion) {
                (base?.occlusionStrength ?: 1f).takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
            } else {
                0f
            }
            return ResolvedPbr(
                baseColor = o?.baseColor ?: base?.baseColor ?: floatArrayOf(1f, 1f, 1f, 1f),
                metallic = (o?.metallicFactor ?: base?.metallicFactor ?: 1f).coerceIn(0f, 1f),
                roughness = (o?.roughnessFactor ?: base?.roughnessFactor ?: 1f).coerceIn(0f, 1f),
                emissive = o?.emissive ?: base?.emissive ?: floatArrayOf(0f, 0f, 0f),
                alphaMode = o?.alphaMode ?: base?.alphaMode ?: AlphaMode.OPAQUE,
                alphaCutoff = (o?.alphaCutoff ?: base?.alphaCutoff ?: 0.5f).coerceIn(0f, 1f),
                doubleSided = o?.doubleSided ?: base?.doubleSided ?: false,
                textures = textures,
                transforms = transforms,
                normalScale = (base?.normalScale ?: 1f).takeIf { it.isFinite() } ?: 1f,
                occlusionStrength = occlusionStrength,
                emissiveStrength = (base?.emissiveStrength ?: 1f).takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 1f,
            )
        }
    }

    /**
     * Stable fingerprint of the resolved values (design §6, step 4): the renderer
     * re-applies a face's material instance when this moves, so a material asset
     * that arrives after the face was built still lands its factors, texture and
     * transform. Null-pbr faces fingerprint as 0 (the sDefault resolve).
     */
    fun fingerprint(): Int {
        var h = 7
        h = 31 * h + baseColor.contentHashCode()
        h = 31 * h + metallic.hashCode()
        h = 31 * h + roughness.hashCode()
        h = 31 * h + emissive.contentHashCode()
        h = 31 * h + alphaMode.hashCode()
        h = 31 * h + alphaCutoff.hashCode()
        h = 31 * h + doubleSided.hashCode()
        h = 31 * h + textures.hashCode()
        h = 31 * h + transforms.hashCode()
        h = 31 * h + normalScale.hashCode()
        h = 31 * h + occlusionStrength.hashCode()
        h = 31 * h + emissiveStrength.hashCode()
        h = 31 * h + (legacySpecular?.hashCode() ?: 0)
        return h
    }
}

/**
 * Zero-allocation lookup of the resolved `BASE_COLOR` texture UUID from a base [GltfMaterial]
 * and optional [MaterialOverride], matching `ResolvedPbr.resolve(base, override).textures[TextureSlot.BASE_COLOR]`.
 */
fun resolveBaseColorTexture(base: GltfMaterial?, override: MaterialOverride?): UUID? = override?.textures?.getOrNull(TextureSlot.BASE_COLOR.ordinal)
    ?: base?.textures?.get(TextureSlot.BASE_COLOR)

/**
 * The texture id a face actually samples (design §6, step 4; pinned official viewer
 * cf58687, llvovolume.cpp rebuildGeom + llfetchedgltfmaterial.cpp bind): the resolved
 * material's BASE_COLOR texture replaces the face (TextureEntry) texture for
 * rendering — the TE texture stays stored in the TE, the material texture goes in the
 * BASECOLOR_MAP channel. A media texture wins over both (`bind`, :84–86:
 * `baseColorTex = media_tex ? media_tex : render_texture(BASE_COLOR, ...)`):
 * with a material it is swapped in by bind; without one the media texture already
 * sits on the face's DIFFUSE_MAP slot (rebuildGeom :5851–5867 skips the whole block
 * when there is no material, so DIFFUSE_MAP is left untouched) and the legacy path
 * samples it as the diffuse texture — either way the sampled base colour is the
 * media texture. [faceTextureId] is null when the face has no texture
 * (null/blank id); the result is null when neither supplies one.
 */
fun effectiveBaseColorTexture(
    pbr: ResolvedPbr?,
    faceTextureId: java.util.UUID?,
    mediaTextureId: java.util.UUID? = null,
): java.util.UUID? {
    if (mediaTextureId != null) return mediaTextureId
    pbr?.textures?.get(TextureSlot.BASE_COLOR)?.let { return it }
    if (pbr?.alphaMode == AlphaMode.OPAQUE && AvatarTextureSlots.isInvisibleTexture(faceTextureId)) {
        return null
    }
    return faceTextureId
}

/**
 * The texture id a face samples for one of the other three PBR channels (design §6,
 * step 5; pinned official viewer cf58687, llfetchedgltfmaterial.cpp bind): the
 * resolved material's texture for [slot], or null. There is NO face-texture fallback
 * for these slots — the TE texture feeds base colour only, and rebuildGeom nulls the
 * legacy NORMAL/SPECULAR channels when a material is present, so a face with no
 * material texture for the slot samples nothing there (the renderer binds white and
 * skips sampling, which is the viewer's always-bound fallback reduced to the factors
 * alone — see the design). A media texture replaces the EMISSIVE texture only
 * (`bind`, :84–86: `emissiveTex = media_tex ? media_tex : render_texture(EMISSIVE,
 * ...)`), and only inside bind — which runs solely on a bound material — so with no
 * material there is no emissive slot for media to take, and the result stays null.
 * NORMAL and METALLIC_ROUGHNESS are never overridden by media (bind :81–82 resolve
 * them from the material alone, with no media branch); [mediaTextureId] is ignored
 * for those slots.
 */
fun effectiveSlotTexture(pbr: ResolvedPbr?, slot: TextureSlot, mediaTextureId: java.util.UUID? = null): java.util.UUID? = if (slot == TextureSlot.EMISSIVE && pbr != null) mediaTextureId ?: pbr.textures[slot] else pbr?.textures?.get(slot)
