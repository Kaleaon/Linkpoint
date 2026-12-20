package app.linkpoint.core.appearance

import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.image.J2kImage
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.TextureEntry
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.max

/**
 * Standard Second Life / OpenSim legacy baked texture channels (`EBakedTextureIndex`).
 *
 * Each layer maps an `AgentCachedTexture` / `WearableData` index (`0..10`) to its avatar
 * `TextureEntry` baked face slot and the ordered list of [WearableType]s that composite onto it.
 */
enum class BakedTextureLayer(
    val bakeIndex: Int,
    val textureEntrySlot: Int,
    val contributingWearables: List<WearableType>,
    val baseRgba: IntArray,
    val isBomOnly: Boolean = false,
) {
    HEAD(
        bakeIndex = AvatarTextureSlots.BAKED_HEAD,
        textureEntrySlot = AvatarTextureSlots.HEAD_BAKED,
        contributingWearables = listOf(
            WearableType.SKIN,
            WearableType.TATTOO,
            WearableType.UNIVERSAL,
            WearableType.ALPHA,
        ),
        baseRgba = intArrayOf(224, 184, 152, 255),
    ),
    UPPER(
        bakeIndex = AvatarTextureSlots.BAKED_UPPER,
        textureEntrySlot = AvatarTextureSlots.UPPER_BAKED,
        contributingWearables = listOf(
            WearableType.SKIN,
            WearableType.TATTOO,
            WearableType.UNIVERSAL,
            WearableType.UNDERSHIRT,
            WearableType.GLOVES,
            WearableType.SHIRT,
            WearableType.JACKET,
            WearableType.ALPHA,
        ),
        baseRgba = intArrayOf(224, 184, 152, 255),
    ),
    LOWER(
        bakeIndex = AvatarTextureSlots.BAKED_LOWER,
        textureEntrySlot = AvatarTextureSlots.LOWER_BAKED,
        contributingWearables = listOf(
            WearableType.SKIN,
            WearableType.TATTOO,
            WearableType.UNIVERSAL,
            WearableType.UNDERPANTS,
            WearableType.SOCKS,
            WearableType.SHOES,
            WearableType.PANTS,
            WearableType.JACKET,
            WearableType.ALPHA,
        ),
        baseRgba = intArrayOf(224, 184, 152, 255),
    ),
    EYES(
        bakeIndex = AvatarTextureSlots.BAKED_EYES,
        textureEntrySlot = AvatarTextureSlots.EYES_BAKED,
        contributingWearables = listOf(
            WearableType.EYES,
            WearableType.UNIVERSAL,
            WearableType.ALPHA,
        ),
        baseRgba = intArrayOf(120, 150, 180, 255),
    ),
    SKIRT(
        bakeIndex = AvatarTextureSlots.BAKED_SKIRT,
        textureEntrySlot = AvatarTextureSlots.SKIRT_BAKED,
        contributingWearables = listOf(
            WearableType.SKIRT,
            WearableType.UNIVERSAL,
        ),
        baseRgba = intArrayOf(0, 0, 0, 0),
    ),
    HAIR(
        bakeIndex = AvatarTextureSlots.BAKED_HAIR,
        textureEntrySlot = AvatarTextureSlots.HAIR_BAKED,
        contributingWearables = listOf(
            WearableType.HAIR,
            WearableType.UNIVERSAL,
            WearableType.ALPHA,
        ),
        baseRgba = intArrayOf(96, 72, 52, 255),
    ),
    LEFTARM(
        bakeIndex = AvatarTextureSlots.BAKED_LEFTARM,
        textureEntrySlot = AvatarTextureSlots.LEFTARM_BAKED,
        contributingWearables = listOf(WearableType.UNIVERSAL),
        baseRgba = intArrayOf(0, 0, 0, 0),
        isBomOnly = true,
    ),
    LEFTLEG(
        bakeIndex = AvatarTextureSlots.BAKED_LEFTLEG,
        textureEntrySlot = AvatarTextureSlots.LEFTLEG_BAKED,
        contributingWearables = listOf(WearableType.UNIVERSAL),
        baseRgba = intArrayOf(0, 0, 0, 0),
        isBomOnly = true,
    ),
    AUX1(
        bakeIndex = AvatarTextureSlots.BAKED_AUX1,
        textureEntrySlot = AvatarTextureSlots.AUX1_BAKED,
        contributingWearables = listOf(WearableType.UNIVERSAL),
        baseRgba = intArrayOf(0, 0, 0, 0),
        isBomOnly = true,
    ),
    AUX2(
        bakeIndex = AvatarTextureSlots.BAKED_AUX2,
        textureEntrySlot = AvatarTextureSlots.AUX2_BAKED,
        contributingWearables = listOf(WearableType.UNIVERSAL),
        baseRgba = intArrayOf(0, 0, 0, 0),
        isBomOnly = true,
    ),
    AUX3(
        bakeIndex = AvatarTextureSlots.BAKED_AUX3,
        textureEntrySlot = AvatarTextureSlots.AUX3_BAKED,
        contributingWearables = listOf(WearableType.UNIVERSAL),
        baseRgba = intArrayOf(0, 0, 0, 0),
        isBomOnly = true,
    ),
    ;

    /** Ordered `ETextureIndex` slots contributing to this baked channel, derived from [AvatarTextureSlots]. */
    val textureSlots: List<Int> = contributingWearables.flatMap { wType ->
        AvatarTextureSlots.wearableSlotsFor(bakeIndex, wType).map { it.teIndex }
    }

    /** Canonical slot entries belonging to both this baked channel and [wearableType]. */
    fun textureSlotsFor(wearableType: WearableType): List<AvatarTextureSlots.WearableSlotEntry> = AvatarTextureSlots.wearableSlotsFor(bakeIndex, wearableType)

    companion object {
        fun fromBakeIndex(index: Int): BakedTextureLayer? = entries.firstOrNull { it.bakeIndex == index }
    }
}

/** Deterministic cache hash computation for legacy `AgentCachedTexture` / `AgentSetAppearance.WearableData`. */
object LegacyBakeHasher {
    const val HASH_VERSION_PREFIX = "linkpoint-legacy-bake-v2"

    /**
     * Compute a deterministic 128-bit UUID cache hash for [layer] from the active [wearables]
     * and [visualParams]. Identical wearable sets produce identical cache hashes so legacy
     * simulators can return cache hits in `AgentCachedTextureResponse`.
     */
    fun computeCacheHash(
        layer: BakedTextureLayer,
        wearables: Map<WearableType, List<WornWearable>>,
        visualParams: ByteArray,
    ): UUID {
        val md = MessageDigest.getInstance("MD5")
        md.update(HASH_VERSION_PREFIX.toByteArray(Charsets.UTF_8))
        md.update(layer.bakeIndex.toByte())
        for (type in layer.contributingWearables) {
            for (worn in wearables[type].orEmpty()) {
                md.update(type.code.toByte())
                val effectiveId = if (worn.assetId != Messages.NULL_UUID) worn.assetId else worn.itemId
                val bb = ByteBuffer.allocate(16)
                bb.putLong(effectiveId.mostSignificantBits)
                bb.putLong(effectiveId.leastSignificantBits)
                md.update(bb.array())
            }
        }
        if (visualParams.isNotEmpty()) {
            md.update(visualParams)
        }
        val digest = md.digest()
        val buf = ByteBuffer.wrap(digest)
        return UUID(buf.long, buf.long)
    }

    /** Compute `(bakeIndex, cacheHash)` pairs for all active legacy baked layers. */
    fun computeAllHashes(
        wearables: Map<WearableType, List<WornWearable>>,
        visualParams: ByteArray,
    ): List<Pair<Int, UUID>> = BakedTextureLayer.entries.map { layer ->
        layer.bakeIndex to computeCacheHash(layer, wearables, visualParams)
    }
}

/**
 * Bounded-memory software compositor for legacy OpenSim avatar baking.
 *
 * Composites ordered wearable textures onto a fixed-size RGBA canvas (`<= 512x512`, default
 * `256x256` = 256 KB) and encodes the result as a valid lossless JPEG 2000 codestream.
 */
object AvatarLayerCompositor {
    const val DEFAULT_BAKE_SIZE = 256
    const val MAX_BAKE_SIZE = 512

    data class LayerInput(
        val image: J2kImage,
        val isAlphaMask: Boolean = false,
        val tintR: Float = 1f,
        val tintG: Float = 1f,
        val tintB: Float = 1f,
    )

    /**
     * Extract normalized RGB tint multipliers (`0f..1f`) for [wearableType] from parsed `LLWearable`
     * [parameters], matching `VisualParams` clothing/tattoo/universal tint slider IDs.
     */
    fun extractWearableTint(wearableType: WearableType, parameters: Map<Int, Float>): Triple<Float, Float, Float> {
        val ids = when (wearableType) {
            WearableType.SHIRT -> Triple(803, 804, 805)
            WearableType.PANTS -> Triple(806, 807, 808)
            WearableType.SHOES -> Triple(812, 813, 817)
            WearableType.SOCKS -> Triple(818, 819, 820)
            WearableType.JACKET -> Triple(834, 835, 836)
            WearableType.GLOVES -> Triple(827, 829, 830)
            WearableType.UNDERSHIRT -> Triple(821, 822, 823)
            WearableType.UNDERPANTS -> Triple(824, 825, 826)
            WearableType.SKIRT -> Triple(921, 922, 923)
            WearableType.TATTOO -> Triple(1071, 1072, 1073)
            WearableType.UNIVERSAL -> Triple(1200, 1201, 1202)
            else -> return Triple(1f, 1f, 1f)
        }
        fun channel(id: Int): Float {
            val value = parameters[id] ?: return 1f
            return if (value.isFinite()) value.coerceIn(0f, 1f) else 1f
        }
        return Triple(channel(ids.first), channel(ids.second), channel(ids.third))
    }

    /**
     * Composite [inputs] in order onto a bounded `size x size` RGBA canvas for [layer]
     * and return the encoded JPEG 2000 codestream bytes.
     */
    fun compositeToJ2k(
        layer: BakedTextureLayer,
        inputs: List<LayerInput>,
        bakeSize: Int = DEFAULT_BAKE_SIZE,
    ): ByteArray {
        val size = bakeSize.coerceIn(16, MAX_BAKE_SIZE)
        val rgba = compositeToRgba(layer, inputs, size)
        return J2kEncoder.encode(
            width = size,
            height = size,
            components = 4,
            pixels = rgba,
            options = app.linkpoint.core.image.J2kEncodeOptions(resizeToPowerOfTwo = false),
        ).bytes
    }

    /** Composite [inputs] in order onto a bounded `size x size` top-row-first RGBA byte buffer. */
    fun compositeToRgba(
        layer: BakedTextureLayer,
        inputs: List<LayerInput>,
        bakeSize: Int = DEFAULT_BAKE_SIZE,
    ): ByteArray {
        val size = bakeSize.coerceIn(16, MAX_BAKE_SIZE)
        val canvas = ByteArray(size * size * 4)
        val br = layer.baseRgba[0].toByte()
        val bg = layer.baseRgba[1].toByte()
        val bb = layer.baseRgba[2].toByte()
        val ba = layer.baseRgba[3].toByte()
        var p = 0
        while (p < canvas.size) {
            canvas[p] = br
            canvas[p + 1] = bg
            canvas[p + 2] = bb
            canvas[p + 3] = ba
            p += 4
        }

        for (input in inputs) {
            val img = input.image
            if (img.width <= 0 || img.height <= 0 || img.components !in 1..4) continue
            blendImage(
                dst = canvas,
                dstSize = size,
                src = img,
                isAlphaMask = input.isAlphaMask,
                tintR = input.tintR,
                tintG = input.tintG,
                tintB = input.tintB,
            )
        }
        return canvas
    }

    /** Choose J2K discard levels from the SIZ header so decoded wearable textures stay near [targetSize] in a single decode pass. */
    fun decodeBounded(
        j2kBytes: ByteArray,
        targetSize: Int = DEFAULT_BAKE_SIZE,
        decoder: (ByteArray, Int) -> J2kImage = J2kDecoder::decode,
    ): J2kImage? = runCatching {
        val safeTarget = targetSize.coerceAtLeast(1)
        val dims = J2kDecoder.probeDimensions(j2kBytes)
        val discard = if (dims != null) {
            var d = 0
            var dim = max(dims.first, dims.second)
            while (dim > safeTarget * 2 && d < 4) {
                dim = (dim + 1) / 2
                d++
            }
            d
        } else {
            0
        }
        decoder(j2kBytes, discard)
    }.getOrNull()

    private fun blendImage(
        dst: ByteArray,
        dstSize: Int,
        src: J2kImage,
        isAlphaMask: Boolean,
        tintR: Float,
        tintG: Float,
        tintB: Float,
    ) {
        val sw = src.width
        val sh = src.height
        val sc = src.components
        val sData = src.data
        val tr = if (tintR.isFinite()) tintR.coerceIn(0f, 1f) else 1f
        val tg = if (tintG.isFinite()) tintG.coerceIn(0f, 1f) else 1f
        val tb = if (tintB.isFinite()) tintB.coerceIn(0f, 1f) else 1f
        val applyTint = !isAlphaMask && (tr != 1f || tg != 1f || tb != 1f)
        for (y in 0 until dstSize) {
            val sy = (y * sh) / dstSize
            val dstRow = y * dstSize * 4
            val srcRow = sy * sw
            for (x in 0 until dstSize) {
                val sx = (x * sw) / dstSize
                val sIdx = (srcRow + sx) * sc
                var sr: Int
                var sg: Int
                var sb: Int
                val sa: Int
                when (sc) {
                    1 -> {
                        val g = sData[sIdx].toInt() and 0xFF
                        sr = g
                        sg = g
                        sb = g
                        sa = if (isAlphaMask) g else 255
                    }

                    2 -> {
                        val g = sData[sIdx].toInt() and 0xFF
                        sr = g
                        sg = g
                        sb = g
                        sa = sData[sIdx + 1].toInt() and 0xFF
                    }

                    3 -> {
                        sr = sData[sIdx].toInt() and 0xFF
                        sg = sData[sIdx + 1].toInt() and 0xFF
                        sb = sData[sIdx + 2].toInt() and 0xFF
                        sa = if (isAlphaMask) {
                            ((77 * sr + 150 * sg + 29 * sb + 128) ushr 8).coerceIn(0, 255)
                        } else {
                            255
                        }
                    }

                    else -> {
                        sr = sData[sIdx].toInt() and 0xFF
                        sg = sData[sIdx + 1].toInt() and 0xFF
                        sb = sData[sIdx + 2].toInt() and 0xFF
                        sa = sData[sIdx + 3].toInt() and 0xFF
                    }
                }
                if (applyTint) {
                    sr = (sr * tr + 0.5f).toInt().coerceIn(0, 255)
                    sg = (sg * tg + 0.5f).toInt().coerceIn(0, 255)
                    sb = (sb * tb + 0.5f).toInt().coerceIn(0, 255)
                }
                val dIdx = dstRow + x * 4
                if (isAlphaMask) {
                    val da = dst[dIdx + 3].toInt() and 0xFF
                    dst[dIdx + 3] = ((da * sa + 127) / 255).coerceIn(0, 255).toByte()
                } else if (sa == 255) {
                    dst[dIdx] = sr.toByte()
                    dst[dIdx + 1] = sg.toByte()
                    dst[dIdx + 2] = sb.toByte()
                    dst[dIdx + 3] = (-1).toByte()
                } else if (sa > 0) {
                    val dr = dst[dIdx].toInt() and 0xFF
                    val dg = dst[dIdx + 1].toInt() and 0xFF
                    val db = dst[dIdx + 2].toInt() and 0xFF
                    val da = dst[dIdx + 3].toInt() and 0xFF
                    val invA = 255 - sa
                    val outA = sa + (da * invA + 127) / 255
                    if (outA > 0) {
                        val outR = (sr * sa + dr * da * invA / 255) / outA
                        val outG = (sg * sa + dg * da * invA / 255) / outA
                        val outB = (sb * sa + db * da * invA / 255) / outA
                        dst[dIdx] = outR.coerceIn(0, 255).toByte()
                        dst[dIdx + 1] = outG.coerceIn(0, 255).toByte()
                        dst[dIdx + 2] = outB.coerceIn(0, 255).toByte()
                        dst[dIdx + 3] = outA.coerceIn(0, 255).toByte()
                    }
                }
            }
        }
    }

    /** Build a serialized avatar [TextureEntry] populating all baked texture slots. */
    fun buildBakedTextureEntry(bakedByIndex: Map<Int, UUID>, hasSkirt: Boolean): TextureEntry {
        val defaultFace = FaceAppearance(
            textureId = AvatarTextureSlots.IMG_DEFAULT_AVATAR,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
        )
        val faces = LinkedHashMap<Int, FaceAppearance>()
        for (layer in BakedTextureLayer.entries) {
            val texId = bakedByIndex[layer.bakeIndex]
                ?: if ((layer == BakedTextureLayer.SKIRT && !hasSkirt) || layer.isBomOnly) AvatarTextureSlots.IMG_INVISIBLE else null
            if (texId != null && texId != Messages.NULL_UUID) {
                faces[layer.textureEntrySlot] = defaultFace.copy(textureId = texId)
            }
        }
        return TextureEntry(default = defaultFace, faces = faces)
    }
}
