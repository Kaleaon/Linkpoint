package app.linkpoint.core.scene

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.LlsdBinary
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.DynamicConcurrencyGate
import app.linkpoint.core.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Legacy Blinn-Phong diffuse alpha modes (`LLMaterial::eDiffuseAlphaMode` / LSL
 * `PRIM_ALPHA_MODE_*`), decoded from the `RenderMaterials` capability.
 */
enum class LegacyAlphaMode(val wireValue: Int) {
    /** `PRIM_ALPHA_MODE_NONE` (0): ignore diffuse texture alpha channel. */
    NONE(0),

    /** `PRIM_ALPHA_MODE_BLEND` (1): standard alpha blending from diffuse alpha channel. */
    BLEND(1),

    /** `PRIM_ALPHA_MODE_MASK` (2): binary alpha cutout using `AlphaMaskCutoff / 255`. */
    MASK(2),

    /** `PRIM_ALPHA_MODE_EMISSIVE` (3): diffuse alpha channel drives emissive mask, not transparency. */
    EMISSIVE(3),
    ;

    companion object {
        fun fromWire(value: Int): LegacyAlphaMode = entries.firstOrNull { it.wireValue == value } ?: NONE

        fun fromLlsd(value: Any?): LegacyAlphaMode? = when (value) {
            is Number -> fromWire(value.toInt())

            is String -> when (value.uppercase()) {
                "NONE", "PRIM_ALPHA_MODE_NONE" -> NONE
                "BLEND", "PRIM_ALPHA_MODE_BLEND" -> BLEND
                "MASK", "PRIM_ALPHA_MODE_MASK" -> MASK
                "EMISSIVE", "PRIM_ALPHA_MODE_EMISSIVE" -> EMISSIVE
                else -> value.toIntOrNull()?.let(::fromWire)
            }

            else -> null
        }
    }
}

/**
 * Legacy Blinn-Phong specular parameters carried through [ResolvedPbr] for Filament's lit shaders
 * when reusing the `uMetallicRoughnessMap` sampler slot for legacy `SpecMap` sampling.
 */
data class LegacySpecularParams(
    /** Specular map texture UUID from `SpecMap`, or null when absent / null UUID. */
    val specMap: UUID? = null,
    /** Specular map UV transform decoded from `SpecOffsetX/Y`, `SpecRepeatX/Y`, `SpecRotation`. */
    val specTransform: TextureTransform = TextureTransform(),
    /** Specular light tint RGB in `[0f, 1f]` decoded from `SpecColor`. */
    val specColorR: Float = 1f,
    val specColorG: Float = 1f,
    val specColorB: Float = 1f,
    /** Raw 0..255 Blinn-Phong specular exponent (`SpecExp`, Second Life default 51). */
    val specExp: Int = LegacyMaterial.DEFAULT_SPEC_EXP,
    /** Raw 0..255 environment reflection intensity (`EnvIntensity`, Second Life default 0). */
    val envIntensity: Int = LegacyMaterial.DEFAULT_ENV_INTENSITY,
) {
    /** Normalized specular exponent in `[0f, 1f]` (`specExp / 255f`). */
    val normalizedSpecExp: Float
        get() = specExp.coerceIn(0, 255) / 255f

    /** Normalized environment reflection intensity in `[0f, 1f]` (`envIntensity / 255f`). */
    val normalizedEnvIntensity: Float
        get() = envIntensity.coerceIn(0, 255) / 255f

    /** Specular tint RGB as a 3-element float array in `[0f, 1f]`. */
    val specColor: FloatArray
        get() = floatArrayOf(specColorR, specColorG, specColorB)
}

/**
 * Legacy Blinn-Phong material decoded from the simulator's `RenderMaterials` capability
 * (`LLMaterial`). Includes alpha routing (`DiffuseAlphaMode`, `AlphaMaskCutoff`), normal/specular
 * texture UUIDs and UV transforms, specular tint/exponent (`SpecColor`, `SpecExp`), and
 * environment reflection intensity (`EnvIntensity`).
 */
data class LegacyMaterial(
    val diffuseAlphaMode: LegacyAlphaMode = LegacyAlphaMode.BLEND,
    /** Raw 0..255 cutoff from `AlphaMaskCutoff`. */
    val alphaMaskCutoff: Int = 0,
    /** Normal map texture UUID from `NormMap`, or null when absent / null UUID. */
    val normMap: UUID? = null,
    /** Normal map UV transform decoded from `NormOffsetX/Y`, `NormRepeatX/Y`, `NormRotation`. */
    val normTransform: TextureTransform = TextureTransform(),
    /** Specular map texture UUID from `SpecMap`, or null when absent / null UUID. */
    val specMap: UUID? = null,
    /** Specular map UV transform decoded from `SpecOffsetX/Y`, `SpecRepeatX/Y`, `SpecRotation`. */
    val specTransform: TextureTransform = TextureTransform(),
    /** Specular light tint RGBA in `[0f, 1f]` decoded from `SpecColor` (default opaque white). */
    val specColorR: Float = 1f,
    val specColorG: Float = 1f,
    val specColorB: Float = 1f,
    val specColorA: Float = 1f,
    /** Raw 0..255 Blinn-Phong specular exponent (`SpecExp`, Second Life default 51). */
    val specExp: Int = DEFAULT_SPEC_EXP,
    /** Raw 0..255 environment reflection intensity (`EnvIntensity`, Second Life default 0). */
    val envIntensity: Int = DEFAULT_ENV_INTENSITY,
) {
    /** Normalized alpha mask threshold in `[0f, 1f]` (`alphaMaskCutoff / 255f`). */
    val normalizedAlphaCutoff: Float
        get() = alphaMaskCutoff.coerceIn(0, 255) / 255f

    /** Specular tint as a 4-element RGBA float array in `[0f, 1f]`. */
    val specColor: FloatArray
        get() = floatArrayOf(specColorR, specColorG, specColorB, specColorA)

    /** True when the diffuse texture alpha channel drives emissive intensity (`PRIM_ALPHA_MODE_EMISSIVE`). */
    val isEmissiveMask: Boolean
        get() = diffuseAlphaMode == LegacyAlphaMode.EMISSIVE

    /**
     * Convert this legacy Blinn-Phong material into a dielectric [ResolvedPbr] representation
     * (`metallic = 0.0f`) for Filament's metallic-roughness PBR shaders when no glTF PBR material
     * or `0x4175` override is present.
     *
     * Routes [normMap] and [normTransform] into [TextureSlot.NORMAL], preserves [specMap],
     * [specTransform], [specColorR]/[specColorG]/[specColorB], [specExp], and [envIntensity]
     * via [ResolvedPbr.legacySpecular] for per-texel shader evaluation, and derives bounded
     * dielectric fallback roughness from [specExp], [envIntensity], and specular color peak.
     */
    fun toDielectricPbr(): ResolvedPbr {
        val roughness = deriveDielectricRoughness(
            specExp = specExp,
            envIntensity = envIntensity,
            specColorR = specColorR,
            specColorG = specColorG,
            specColorB = specColorB,
        )
        val alphaMode = when (diffuseAlphaMode) {
            LegacyAlphaMode.MASK -> AlphaMode.MASK
            LegacyAlphaMode.BLEND -> AlphaMode.BLEND
            LegacyAlphaMode.NONE, LegacyAlphaMode.EMISSIVE -> AlphaMode.OPAQUE
        }
        val textures = if (normMap != null) mapOf(TextureSlot.NORMAL to normMap) else emptyMap()
        val transforms = if (normMap != null) mapOf(TextureSlot.NORMAL to normTransform) else emptyMap()
        val legacySpecular = LegacySpecularParams(
            specMap = specMap,
            specTransform = specTransform,
            specColorR = specColorR.coerceIn(0f, 1f),
            specColorG = specColorG.coerceIn(0f, 1f),
            specColorB = specColorB.coerceIn(0f, 1f),
            specExp = specExp.coerceIn(0, 255),
            envIntensity = envIntensity.coerceIn(0, 255),
        )
        return ResolvedPbr(
            baseColor = floatArrayOf(1f, 1f, 1f, 1f),
            metallic = 0.0f,
            roughness = roughness,
            emissive = floatArrayOf(0f, 0f, 0f),
            alphaMode = alphaMode,
            alphaCutoff = if (alphaMode == AlphaMode.MASK) normalizedAlphaCutoff else 0.5f,
            doubleSided = false,
            textures = textures,
            transforms = transforms,
            legacySpecular = legacySpecular,
        )
    }

    /** Stable non-zero fingerprint across all decoded fields so renderers detect async material arrival. */
    fun fingerprint(): Int {
        var h = 17
        h = 31 * h + (diffuseAlphaMode.ordinal + 1)
        h = 31 * h + alphaMaskCutoff.coerceIn(0, 255)
        h = 31 * h + hashUuid(normMap)
        h = 31 * h + normTransform.hashCode()
        h = 31 * h + hashUuid(specMap)
        h = 31 * h + specTransform.hashCode()
        h = 31 * h + specColorR.toBits()
        h = 31 * h + specColorG.toBits()
        h = 31 * h + specColorB.toBits()
        h = 31 * h + specColorA.toBits()
        h = 31 * h + specExp.coerceIn(0, 255)
        h = 31 * h + envIntensity.coerceIn(0, 255)
        return if (h == 0) 1 else h
    }

    private fun hashUuid(id: UUID?): Int {
        if (id == null) return 0
        var h = 1
        h = 31 * h + id.mostSignificantBits.hashCode()
        h = 31 * h + id.leastSignificantBits.hashCode()
        return if (h == 0) 1 else h
    }

    companion object {
        /** `LLMaterial::DEFAULT_SPECULAR_LIGHT_EXPONENT` (51 / 255 ≈ 20% glossiness). */
        const val DEFAULT_SPEC_EXP: Int = 51

        /** `LLMaterial::DEFAULT_ENV_INTENSITY` (0 = no environment reflection boost). */
        const val DEFAULT_ENV_INTENSITY: Int = 0

        /** Lower roughness floor to keep Filament GGX specular highlights stable on mobile GPUs. */
        const val MIN_DIELECTRIC_ROUGHNESS: Float = 0.08f

        /**
         * Derive a bounded Filament dielectric roughness in `[MIN_DIELECTRIC_ROUGHNESS, 1.0f]`
         * from legacy Blinn-Phong `SpecExp` (0..255), `EnvIntensity` (0..255), and `SpecColor` RGB.
         */
        fun deriveDielectricRoughness(
            specExp: Int,
            envIntensity: Int,
            specColorR: Float = 1f,
            specColorG: Float = 1f,
            specColorB: Float = 1f,
        ): Float {
            val specPeak = maxOf(specColorR, specColorG, specColorB).coerceIn(0f, 1f)
            val gloss = (specExp.coerceIn(0, 255) / 255f) * specPeak
            val env = envIntensity.coerceIn(0, 255) / 255f
            val raw = (1f - gloss) * (1f - 0.5f * env)
            return raw.coerceIn(MIN_DIELECTRIC_ROUGHNESS, 1.0f)
        }
    }
}

/**
 * Wire codec for the Second Life `RenderMaterials` capability (POST request of zlib-compressed
 * binary LLSD material IDs; response of LLSD XML or binary containing `"Zipped"` or an entry list).
 */
object LegacyMaterialCodec {
    private const val MAX_DECOMPRESSED_BYTES: Int = 4 * 1024 * 1024
    private const val FIXED_POINT_UV_SCALE: Float = 10_000f

    fun uuidToBytes(id: UUID): ByteArray {
        val out = ByteArray(16)
        val msb = id.mostSignificantBits
        val lsb = id.leastSignificantBits
        for (i in 0 until 8) out[i] = ((msb ushr (56 - i * 8)) and 0xFF).toByte()
        for (i in 0 until 8) out[8 + i] = ((lsb ushr (56 - i * 8)) and 0xFF).toByte()
        return out
    }

    fun bytesToUuid(bytes: ByteArray): UUID? {
        if (bytes.size != 16) return null
        var msb = 0L
        var lsb = 0L
        for (i in 0 until 8) msb = (msb shl 8) or (bytes[i].toLong() and 0xFF)
        for (i in 8 until 16) lsb = (lsb shl 8) or (bytes[i].toLong() and 0xFF)
        return UUID(msb, lsb)
    }

    /** Encode a `RenderMaterials` POST request body for the given legacy material IDs. */
    fun encodeRequest(ids: List<UUID>): ByteArray {
        val binaryIds = ids.map(::uuidToBytes)
        val zipped = zlibCompress(LlsdBinary.encode(binaryIds))
        return Llsd.toXml(mapOf("Zipped" to zipped)).toByteArray(Charsets.UTF_8)
    }

    /**
     * Decode a `RenderMaterials` LLSD response (XML or binary, with `"Zipped"` zlib payload or
     * direct uncompressed entry list) into a map of material hash [UUID] to [LegacyMaterial].
     */
    fun decodeResponse(bytes: ByteArray): Map<UUID, LegacyMaterial> {
        if (bytes.isEmpty()) return emptyMap()
        val root = parseLlsdAuto(bytes) ?: return emptyMap()
        val entries: List<*> = when (root) {
            is Map<*, *> -> {
                val zipped = root["Zipped"] as? ByteArray
                if (zipped != null) {
                    val inflated = zlibDecompress(zipped)
                    (parseLlsdAuto(inflated) as? List<*>) ?: emptyList<Any?>()
                } else if (root.containsKey("ID") && root.containsKey("Material")) {
                    listOf(root)
                } else {
                    emptyList<Any?>()
                }
            }

            is List<*> -> root

            else -> emptyList<Any?>()
        }
        val out = LinkedHashMap<UUID, LegacyMaterial>(entries.size)
        for (entry in entries) {
            val map = entry as? Map<*, *> ?: continue
            val id = parseId(map["ID"]) ?: continue
            val materialMap = map["Material"] as? Map<*, *> ?: continue
            out[id] = decodeMaterialMap(materialMap)
        }
        return out
    }

    /**
     * Decode legacy Blinn-Phong material channels from a single LLSD `Material` map:
     * `DiffuseAlphaMode`, `AlphaMaskCutoff`, `NormMap`, `SpecMap`, `SpecColor`, `SpecExp`,
     * `EnvIntensity`, and normal/specular UV transforms (`NormOffsetX/Y`, `NormRepeatX/Y`,
     * `NormRotation`, `SpecOffsetX/Y`, `SpecRepeatX/Y`, `SpecRotation`).
     */
    fun decodeMaterialMap(map: Map<*, *>): LegacyMaterial {
        val mode = LegacyAlphaMode.fromLlsd(map["DiffuseAlphaMode"]) ?: LegacyAlphaMode.BLEND
        val cutoff = ((map["AlphaMaskCutoff"] as? Number)?.toInt() ?: 0).coerceIn(0, 255)
        val normMap = parseId(map["NormMap"])?.takeUnless { it == FaceAppearance.NULL_ID }
        val normTransform = decodeUvTransform(
            offsetX = map["NormOffsetX"],
            offsetY = map["NormOffsetY"],
            repeatX = map["NormRepeatX"],
            repeatY = map["NormRepeatY"],
            rotation = map["NormRotation"],
        )
        val specMap = parseId(map["SpecMap"])?.takeUnless { it == FaceAppearance.NULL_ID }
        val specTransform = decodeUvTransform(
            offsetX = map["SpecOffsetX"],
            offsetY = map["SpecOffsetY"],
            repeatX = map["SpecRepeatX"],
            repeatY = map["SpecRepeatY"],
            rotation = map["SpecRotation"],
        )
        val specColor = decodeColor4(map["SpecColor"])
        val specExp = ((map["SpecExp"] as? Number)?.toInt() ?: LegacyMaterial.DEFAULT_SPEC_EXP).coerceIn(0, 255)
        val envIntensity = ((map["EnvIntensity"] as? Number)?.toInt() ?: LegacyMaterial.DEFAULT_ENV_INTENSITY).coerceIn(0, 255)
        return LegacyMaterial(
            diffuseAlphaMode = mode,
            alphaMaskCutoff = cutoff,
            normMap = normMap,
            normTransform = normTransform,
            specMap = specMap,
            specTransform = specTransform,
            specColorR = specColor[0],
            specColorG = specColor[1],
            specColorB = specColor[2],
            specColorA = specColor[3],
            specExp = specExp,
            envIntensity = envIntensity,
        )
    }

    private fun decodeUvTransform(
        offsetX: Any?,
        offsetY: Any?,
        repeatX: Any?,
        repeatY: Any?,
        rotation: Any?,
    ): TextureTransform = TextureTransform(
        offsetU = decodeUvScalar(offsetX, default = 0f),
        offsetV = decodeUvScalar(offsetY, default = 0f),
        scaleU = decodeUvScalar(repeatX, default = 1f),
        scaleV = decodeUvScalar(repeatY, default = 1f),
        rotation = decodeUvScalar(rotation, default = 0f),
    )

    /**
     * `LLMaterial::asLLSD()` stores UV offsets, repeats, and rotations as fixed-point integers
     * multiplied by 10,000; tolerate unscaled floating-point LLSD reals as well.
     */
    private fun decodeUvScalar(raw: Any?, default: Float): Float {
        val value = when (raw) {
            is Int -> raw / FIXED_POINT_UV_SCALE
            is Long -> raw / FIXED_POINT_UV_SCALE
            is Short -> raw / FIXED_POINT_UV_SCALE
            is Byte -> raw / FIXED_POINT_UV_SCALE
            is Float -> raw
            is Double -> raw.toFloat()
            else -> return default
        }
        return if (value.isFinite()) value else default
    }

    private fun decodeColor4(raw: Any?): FloatArray {
        val list = raw as? List<*> ?: return floatArrayOf(1f, 1f, 1f, 1f)
        if (list.size < 3) return floatArrayOf(1f, 1f, 1f, 1f)
        return floatArrayOf(
            decodeColorChannel(list.getOrNull(0), default = 1f),
            decodeColorChannel(list.getOrNull(1), default = 1f),
            decodeColorChannel(list.getOrNull(2), default = 1f),
            decodeColorChannel(list.getOrNull(3), default = 1f),
        )
    }

    private fun decodeColorChannel(raw: Any?, default: Float): Float = when (raw) {
        is Int -> raw.coerceIn(0, 255) / 255f
        is Long -> raw.coerceIn(0L, 255L).toFloat() / 255f
        is Short -> raw.toInt().coerceIn(0, 255) / 255f
        is Byte -> (raw.toInt() and 0xFF) / 255f
        is Float -> if (!raw.isFinite()) default else (if (raw > 1f) raw / 255f else raw).coerceIn(0f, 1f)
        is Double -> if (!raw.isFinite()) default else (if (raw > 1.0) (raw / 255.0).toFloat() else raw.toFloat()).coerceIn(0f, 1f)
        else -> default
    }

    private fun parseId(raw: Any?): UUID? = when (raw) {
        is UUID -> raw
        is ByteArray -> bytesToUuid(raw)
        is String -> runCatching { UUID.fromString(raw) }.getOrNull()
        else -> null
    }

    private fun parseLlsdAuto(bytes: ByteArray): Any? {
        var i = 0
        while (i < bytes.size && (bytes[i] == ' '.code.toByte() || bytes[i] == '\n'.code.toByte() || bytes[i] == '\r'.code.toByte() || bytes[i] == '\t'.code.toByte())) {
            i++
        }
        if (i >= bytes.size) return null
        if (bytes[i] == '<'.code.toByte()) {
            val headLen = minOf(32, bytes.size - i)
            val head = String(bytes, i, headLen, Charsets.US_ASCII).lowercase()
            if (!head.contains("llsd/binary")) {
                return Llsd.parseXml(bytes)
            }
        }
        return LlsdBinary.parse(bytes, i).value
    }

    internal fun zlibCompress(input: ByteArray): ByteArray {
        val deflater = Deflater()
        return try {
            deflater.setInput(input)
            deflater.finish()
            val out = ByteArrayOutputStream(maxOf(64, input.size))
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    internal fun zlibDecompress(input: ByteArray): ByteArray {
        val inflater = Inflater()
        return try {
            inflater.setInput(input)
            val out = ByteArrayOutputStream(maxOf(64, input.size * 2))
            val buf = ByteArray(2048)
            var total = 0
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n > 0) {
                    total += n
                    require(total <= MAX_DECOMPRESSED_BYTES) { "RenderMaterials payload exceeds $MAX_DECOMPRESSED_BYTES bytes" }
                    out.write(buf, 0, n)
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    break
                }
            }
            out.toByteArray()
        } finally {
            inflater.end()
        }
    }
}

/**
 * Bounded, request-deduplicating fetcher for legacy Blinn-Phong materials over the simulator's
 * `RenderMaterials` capability. Coalesces concurrent per-frame face requests into batched POSTs
 * so avatar streaming never stalls on per-face HTTP round trips.
 */
class LegacyMaterialFetcher(
    private val http: Http,
    private val scope: CoroutineScope,
    private val capability: () -> String?,
    maxEntries: Int = DEFAULT_MAX_CACHE_ENTRIES,
    maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    private val batchDelayMs: Long = 16L,
    maxBatchSize: Int = DEFAULT_MAX_BATCH_SIZE,
    private val dispatcher: CoroutineContext = EmptyCoroutineContext,
    maxResponseBytes: Int = Caps.MAX_CAPABILITY_RESPONSE_BYTES,
) {
    private data class CacheSlot(val material: LegacyMaterial?)

    private val gate = DynamicConcurrencyGate(maxConcurrent)

    @Volatile
    private var _maxEntries: Int = maxEntries.coerceAtLeast(0)

    @Volatile
    private var _maxBatchSize: Int = maxBatchSize.coerceAtLeast(1)

    @Volatile
    private var _maxResponseBytes: Int = maxResponseBytes.coerceAtLeast(1)

    val maxEntries: Int
        get() = _maxEntries

    val maxConcurrent: Int
        get() = gate.maxPermits

    val maxBatchSize: Int
        get() = _maxBatchSize

    val maxResponseBytes: Int
        get() = _maxResponseBytes
    private val lock = Any()
    private val generation = java.util.concurrent.atomic.AtomicLong(0L)
    private val _completionVersion = MutableStateFlow(0L)
    private val lru = LinkedHashMap<UUID, CacheSlot>(128, 0.75f, true)
    private val inFlight = HashSet<UUID>()
    private val pendingQueue = LinkedHashSet<UUID>()
    private var flushScheduled = false
    private var drainJob: kotlinx.coroutines.Job? = null

    /** Return the cached [LegacyMaterial] if available, or null if pending, absent, or unknown. */
    fun peek(id: UUID): LegacyMaterial? {
        if (id == FaceAppearance.NULL_ID) return null
        return synchronized(lock) { lru[id]?.material }
    }

    /** True while [id] is queued or actively being fetched from `RenderMaterials`. */
    fun isPending(id: UUID): Boolean {
        if (id == FaceAppearance.NULL_ID) return false
        return synchronized(lock) { id in inFlight }
    }

    /** Reactive stream of [completionVersion] for event-driven observers and tests. */
    val completionVersionFlow: StateFlow<Long> = _completionVersion.asStateFlow()

    /** Monotonic version incremented whenever a material batch completes or the cache is cleared. */
    val completionVersion: Long
        get() = _completionVersion.value

    /** Number of legacy material fetches currently queued or in flight. */
    val pending: Int
        get() = synchronized(lock) { inFlight.size }

    /** Number of entries currently retained in the bounded LRU cache. */
    val cachedCount: Int
        get() = synchronized(lock) { lru.size }

    /**
     * Request [id] from `RenderMaterials` if not already cached or in-flight. Safe to call every
     * frame from render loops; duplicate requests are O(1) no-ops.
     */
    fun request(id: UUID) {
        if (id == FaceAppearance.NULL_ID) return
        if (capability() == null) return
        val shouldSchedule: Boolean
        val batchGen: Long
        synchronized(lock) {
            if (lru.containsKey(id) || id in inFlight) return
            batchGen = generation.get()
            inFlight.add(id)
            pendingQueue.add(id)
            if (!flushScheduled) {
                flushScheduled = true
                shouldSchedule = true
            } else {
                shouldSchedule = false
            }
        }
        if (shouldSchedule) {
            val job = scope.launch(dispatcher) {
                if (batchDelayMs > 0L) delay(batchDelayMs)
                drainBatches(batchGen)
            }
            synchronized(lock) {
                if (generation.get() == batchGen) {
                    drainJob = job
                } else {
                    job.cancel()
                }
            }
        }
    }

    private suspend fun drainBatches(batchGen: Long) {
        while (generation.get() == batchGen) {
            val workerCount = synchronized(lock) {
                if (generation.get() != batchGen || pendingQueue.isEmpty()) {
                    if (generation.get() == batchGen) flushScheduled = false
                    return
                }
                val batchSize = maxBatchSize.coerceAtLeast(1)
                val pendingBatches = (pendingQueue.size + batchSize - 1) / batchSize
                minOf(maxConcurrent, pendingBatches)
            }
            coroutineScope {
                repeat(workerCount) {
                    launch {
                        while (generation.get() == batchGen) {
                            val batch = dequeueBatch(batchGen) ?: break
                            fetchAndStoreBatch(batch, batchGen)
                        }
                    }
                }
            }
        }
    }

    private fun dequeueBatch(batchGen: Long): List<UUID>? = synchronized(lock) {
        if (generation.get() != batchGen || pendingQueue.isEmpty()) return null
        val batchSize = maxBatchSize.coerceAtLeast(1)
        val chunk = ArrayList<UUID>(minOf(pendingQueue.size, batchSize))
        val it = pendingQueue.iterator()
        while (it.hasNext() && chunk.size < batchSize) {
            chunk.add(it.next())
            it.remove()
        }
        chunk
    }

    private suspend fun fetchAndStoreBatch(batch: List<UUID>, batchGen: Long) {
        val capUrl = capability()
        if (capUrl == null) {
            synchronized(lock) {
                if (generation.get() == batchGen) {
                    inFlight.removeAll(batch.toSet())
                }
            }
            return
        }
        val decoded = gate.withPermit {
            if (generation.get() != batchGen) return
            runCatching {
                val body = LegacyMaterialCodec.encodeRequest(batch)
                val resp = http.post(
                    capUrl,
                    body,
                    "application/llsd+xml",
                    mapOf("Accept" to "application/llsd+xml"),
                    30_000,
                    maxResponseBytes = maxResponseBytes,
                )
                if (!resp.ok) throw java.io.IOException("RenderMaterials HTTP ${resp.status}")
                LegacyMaterialCodec.decodeResponse(resp.body)
            }.onFailure { err ->
                if (err is CancellationException) throw err
            }.getOrNull()
        }
        synchronized(lock) {
            if (generation.get() != batchGen) return
            for (id in batch) {
                inFlight.remove(id)
                if (decoded != null) {
                    putBoundedLocked(id, CacheSlot(decoded[id]))
                } else {
                    // Negative-cache failed requests for the session to avoid retry storms.
                    putBoundedLocked(id, CacheSlot(null))
                }
            }
            if (batch.isNotEmpty()) {
                _completionVersion.update { it + 1L }
            }
        }
    }

    private fun putBoundedLocked(id: UUID, slot: CacheSlot) {
        val cap = maxEntries
        if (cap <= 0) return
        lru[id] = slot
        while (lru.size > cap) {
            val oldestKey = lru.keys.firstOrNull() ?: break
            val _ = lru.remove(oldestKey)
        }
    }

    /**
     * Update batch concurrency, batch size, and HTTP response byte limits live after runtime
     * device-tier reclassification without cancelling in-flight RenderMaterials requests.
     */
    fun updateTierLimits(tier: AssetStreamingTier) {
        gate.updateLimit(tier.legacyMaterialMaxConcurrent)
        _maxBatchSize = tier.legacyMaterialMaxBatchSize.coerceAtLeast(1)
        _maxResponseBytes = tier.legacyMaterialMaxResponseBytes.coerceAtLeast(1)
    }

    /** Update the bounded LRU entry cap in place and immediately evict oldest entries over the new limit. */
    fun updateCacheLimits(maxEntries: Int) {
        val clamped = maxEntries.coerceAtLeast(0)
        synchronized(lock) {
            _maxEntries = clamped
            if (clamped == 0) {
                lru.clear()
            } else {
                while (lru.size > clamped) {
                    val oldestKey = lru.keys.firstOrNull() ?: break
                    val _ = lru.remove(oldestKey)
                }
            }
        }
    }

    fun trimMemory() {
        synchronized(lock) {
            lru.clear()
        }
    }

    fun clear() {
        generation.incrementAndGet()
        val jobToCancel: kotlinx.coroutines.Job?
        synchronized(lock) {
            jobToCancel = drainJob
            drainJob = null
            lru.clear()
            inFlight.clear()
            pendingQueue.clear()
            flushScheduled = false
            _completionVersion.update { it + 1L }
        }
        jobToCancel?.cancel()
    }

    companion object {
        const val DEFAULT_MAX_CACHE_ENTRIES: Int = 2048
        const val DEFAULT_MAX_CONCURRENT: Int = 2
        const val DEFAULT_MAX_BATCH_SIZE: Int = 64

        /** Construct a [LegacyMaterialFetcher] configured with the limits of [tier]. */
        fun forStreamingTier(
            tier: AssetStreamingTier,
            http: Http,
            scope: CoroutineScope,
            capability: () -> String?,
            maxEntries: Int = DEFAULT_MAX_CACHE_ENTRIES,
            batchDelayMs: Long = 16L,
            dispatcher: CoroutineContext = EmptyCoroutineContext,
        ): LegacyMaterialFetcher = LegacyMaterialFetcher(
            http = http,
            scope = scope,
            capability = capability,
            maxEntries = maxEntries,
            maxConcurrent = tier.legacyMaterialMaxConcurrent,
            batchDelayMs = batchDelayMs,
            maxBatchSize = tier.legacyMaterialMaxBatchSize,
            dispatcher = dispatcher,
            maxResponseBytes = tier.legacyMaterialMaxResponseBytes,
        )
    }
}
