package app.linkpoint.viewer.ui

import app.linkpoint.core.audio.OggInfo
import app.linkpoint.core.audio.TranscodedAudioResult
import app.linkpoint.core.audio.WavPcmParser
import app.linkpoint.core.diagnostics.MeshAssetDiagnosticReport
import app.linkpoint.core.diagnostics.MeshAssetDiagnostics
import app.linkpoint.core.diagnostics.MeshAssetSourceKind
import app.linkpoint.core.image.J2kEncodeOptions
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.model.PaymentValidationResult
import app.linkpoint.core.model.UploadQuoteExpiredException
import app.linkpoint.core.scene.BvhEncodeOptions
import app.linkpoint.core.scene.BvhToAnimEncoder
import app.linkpoint.core.scene.ColladaConversionResult
import app.linkpoint.core.scene.ColladaToGltfConverter
import app.linkpoint.core.scene.ColladaToGltfOptions
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.MeshUploadEncoder
import app.linkpoint.viewer.InboundShareParser
import app.linkpoint.viewer.ui.components.LocaleFormatters
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs

/** Categories supported by the Local Asset Upload Studio. */
enum class UploadAssetKind(
    val shortLabel: String,
    private val rawTitle: String,
    val extensionsLabel: String,
    val hint: String,
    val defaultFolderType: Int,
    val defaultFolderLabel: String,
    val usesDynamicFeeQuote: Boolean = false,
) {
    MESH(
        shortLabel = "3D Mesh",
        rawTitle = "3D Mesh (.dae %s glTF 2.0 / LLMesh)",
        extensionsLabel = ".dae, .glb, .gltf",
        hint = "Collada (.dae) models are converted to glTF 2.0 (.glb) and packaged with High/Medium/Low/Lowest LODs and a convex physics hull before requesting a server fee quote.",
        defaultFolderType = 6,
        defaultFolderLabel = "Objects",
        usesDynamicFeeQuote = true,
    ),
    IMAGE(
        shortLabel = "Image",
        rawTitle = "Texture / Image (.j2c)",
        extensionsLabel = ".png, .jpg, .webp, .j2c, .j2k",
        hint = "Select via zero-permission Android Photo Picker or Document Picker. Images are resized to power-of-two dimensions (≤ 1024 px) and encoded to JPEG2000 (.j2c) with lossless alpha.",
        defaultFolderType = 0,
        defaultFolderLabel = "Textures",
    ),
    ANIMATION(
        shortLabel = "Animation",
        rawTitle = "Avatar Animation (.anim / .bvh)",
        extensionsLabel = ".anim, .bvh",
        hint = "Biovision Hierarchy (.bvh) clips are serialized on-device to Second Life binary .anim v1.0 with configurable priority and looping (60s max).",
        defaultFolderType = 20,
        defaultFolderLabel = "Animations",
    ),
    SOUND(
        shortLabel = "Sound",
        rawTitle = "Audio Clip (.wav %s Vorbis)",
        extensionsLabel = ".wav, .ogg",
        hint = "PCM .wav clips are normalized to 44.1 kHz mono and transcoded to Ogg Vorbis on-device (30s max on Second Life / OpenSim).",
        defaultFolderType = 1,
        defaultFolderLabel = "Sounds",
    ),
    MATERIAL(
        shortLabel = "Material",
        rawTitle = "PBR Material (glTF)",
        extensionsLabel = ".gltf, .json",
        hint = "glTF 2.0 PBR Metallic-Roughness material JSON asset (AT_MATERIAL = 57) for prims and meshes.",
        defaultFolderType = 57,
        defaultFolderLabel = "Materials",
    ),
    TEXT(
        shortLabel = "Notecard / Script",
        rawTitle = "Notecard or Script (LSL / SLua)",
        extensionsLabel = ".txt, .lsl, .luau, .slua",
        hint = "Plain UTF-8 text uploaded as a Notecard (.txt), LSL script (.lsl), or SLua/Luau script (.luau, .slua).",
        defaultFolderType = 7,
        defaultFolderLabel = "Notecards / Scripts",
    ),
    ;

    val title: String
        get() = if ("%s" in rawTitle) rawTitle.replace("%s", LocaleFormatters.directionalArrow()) else rawTitle
}

/** Explicit stages of the Collada (.dae) -> glTF 2.0 -> Multi-LOD LLMesh pipeline. */
enum class MeshConversionStage {
    NO_FILE,
    COLLADA_LOADED_PENDING_CONVERSION,
    CONVERTING_COLLADA_TO_GLTF,
    GLTF_READY,
    DIRECT_GLTF_READY,
    CONVERSION_FAILED,
}

/** Typed validation warnings produced during local sound or animation pre-flight inspection. */
sealed interface UploadValidationIssue {
    data class SoundUnsupportedSampleRate(val sampleRateHz: Int) : UploadValidationIssue
    data object SoundZeroDuration : UploadValidationIssue
    data class SoundTooLong(val durationSec: Float) : UploadValidationIssue
    data class SoundInvalidOgg(val detail: String? = null) : UploadValidationIssue
    data class SoundNonPcmWav(val audioFormat: Int) : UploadValidationIssue
    data object SoundUnrecognizedHeader : UploadValidationIssue
    data class AnimationBvhEncodeFailed(val detail: String? = null) : UploadValidationIssue
    data object AnimationInvalidBinaryHeader : UploadValidationIssue
    data object AnimationTooSmall : UploadValidationIssue
    data class Custom(val detail: String) : UploadValidationIssue
}

/** Typed failure reasons for upload fee quoting and upload submission. */
sealed interface UploadQuoteFailureReason {
    data class QuoteFetchFailed(val detail: String? = null) : UploadQuoteFailureReason
    data class QuoteExpired(val detail: String? = null) : UploadQuoteFailureReason
    data class UploadFailed(val detail: String? = null) : UploadQuoteFailureReason
}

/** Lifecycle state of server-side `NewFileAgentInventory` fee quoting & payment confirmation. */
sealed class UploadQuoteState {
    data object Idle : UploadQuoteState()
    data object Quoting : UploadQuoteState()
    data class Quoted(val quote: AssetUploadQuote) : UploadQuoteState()
    data class Confirming(val quote: AssetUploadQuote) : UploadQuoteState()
    data class Uploading(val quote: AssetUploadQuote) : UploadQuoteState()
    data class Expired(
        val message: String,
        val reason: UploadQuoteFailureReason = UploadQuoteFailureReason.QuoteExpired(message.takeIf { it.isNotBlank() }),
    ) : UploadQuoteState()

    data class Failed(
        val message: String,
        val reason: UploadQuoteFailureReason = UploadQuoteFailureReason.QuoteFetchFailed(message.takeIf { it.isNotBlank() }),
    ) : UploadQuoteState()
}

/** Format-specific pre-flight inspection metadata displayed before requesting a quote and confirming upload. */
sealed class AssetInspection {
    data class Mesh(
        val isColladaSource: Boolean,
        val conversionResult: ColladaConversionResult?,
        val parsedModel: MeshUploadEncoder.ParsedModel,
        val glbBytes: ByteArray?,
        val llMeshBytes: ByteArray,
        val lodPackage: MeshUploadEncoder.EncodedMeshPackage,
        val diagnostics: MeshAssetDiagnosticReport,
    ) : AssetInspection()

    data class Image(
        val formatLabel: String,
        val widthPx: Int,
        val heightPx: Int,
        val byteSize: Int,
        val isPowerOfTwo: Boolean,
        val encodedJ2cBytes: ByteArray? = null,
        val encodedWidthPx: Int = widthPx,
        val encodedHeightPx: Int = heightPx,
        val hasAlpha: Boolean = false,
        val wasResizedForPot: Boolean = false,
    ) : AssetInspection()

    data class Animation(
        val formatLabel: String,
        val jointCount: Int?,
        val frameCount: Int?,
        val durationSec: Float?,
        val priority: Int?,
        val warning: String?,
        val byteSize: Int,
        val isBvhSource: Boolean = false,
        val loop: Boolean = false,
        val encodedAnimBytes: ByteArray? = null,
        val warningIssue: UploadValidationIssue? = warning?.let { UploadValidationIssue.Custom(it) },
    ) : AssetInspection()

    data class Sound(
        val formatLabel: String,
        val channels: Int?,
        val sampleRateHz: Int?,
        val bitsPerSample: Int?,
        val durationSec: Float?,
        val warning: String?,
        val byteSize: Int,
        val encodedVorbisBytes: ByteArray? = null,
        val wasTranscoded: Boolean = false,
        val isGridUploadable: Boolean = encodedVorbisBytes?.isNotEmpty() == true && warning == null,
        val warningIssue: UploadValidationIssue? = warning?.let { UploadValidationIssue.Custom(it) },
    ) : AssetInspection()

    data class Material(
        val parsed: GltfMaterial,
        val byteSize: Int,
    ) : AssetInspection()

    data class Text(
        val isLslScript: Boolean,
        val isSluaScript: Boolean = false,
        val lineCount: Int,
        val charCount: Int,
        val previewSnippet: String,
        val byteSize: Int,
    ) : AssetInspection() {
        val isScript: Boolean get() = isLslScript || isSluaScript
    }
}

/** Result of reading a stream with a strict upper byte limit. */
sealed class BoundedReadResult {
    data class Success(val bytes: ByteArray) : BoundedReadResult()
    data class TooLarge(val maxBytes: Long) : BoundedReadResult()
    data object Empty : BoundedReadResult()
}

/** Thrown by [BoundedInputStream] when a stream exceeds its configured maximum byte limit. */
internal class AssetTooLargeStreamException(
    val maxBytes: Long,
) : IOException("File exceeds maximum allowed upload size of $maxBytes bytes.")

/**
 * [FilterInputStream] that enforces a strict [maxBytes] cap during streaming reads (such as
 * `BitmapFactory.decodeStream`), stopping immediately once the limit is exceeded so callers
 * never read unbounded streams when `OpenableColumns.SIZE` is unavailable (`-1` or `null`).
 */
internal class BoundedInputStream(
    delegate: InputStream,
    private val maxBytes: Long,
) : FilterInputStream(delegate) {
    init {
        require(maxBytes > 0L) { "maxBytes must be positive ($maxBytes)" }
    }

    var bytesRead: Long = 0L
        private set

    var exceeded: Boolean = false
        private set

    override fun read(): Int {
        if (exceeded) throw AssetTooLargeStreamException(maxBytes)
        val value = super.read()
        if (value >= 0) {
            bytesRead++
            if (bytesRead > maxBytes) {
                exceeded = true
                throw AssetTooLargeStreamException(maxBytes)
            }
        }
        return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (exceeded) throw AssetTooLargeStreamException(maxBytes)
        if (len == 0) return 0
        val remaining = maxBytes - bytesRead
        val toRead = if (remaining <= 0L) 1 else minOf(len.toLong(), remaining + 1L).toInt()
        val count = super.read(b, off, toRead)
        if (count > 0) {
            bytesRead += count
            if (bytesRead > maxBytes) {
                exceeded = true
                throw AssetTooLargeStreamException(maxBytes)
            }
        }
        return count
    }
}

/**
 * Pure, JVM-testable rules for local asset type detection, on-device asset encoding
 * (multi-LOD `LLMesh`, `.j2c`, BVH -> `.anim`, WAV -> Vorbis), SL permission bitmasks,
 * server fee quote gating, and balance formatting.
 */
object AssetUploadLogic {

    const val PERM_TRANSFER = 0x00002000
    const val PERM_MODIFY = 0x00004000
    const val PERM_COPY = 0x00008000
    const val PERM_MOVE = 0x00080000

    const val UNKNOWN_PLACEHOLDER = "—"

    const val MAX_IMAGE_INGESTION_BYTES: Long = InboundShareParser.MAX_SHARED_IMAGE_BYTES
    const val MAX_MESH_INGESTION_BYTES: Long = 50L * 1024L * 1024L
    const val MAX_ANIMATION_INGESTION_BYTES: Long = 10L * 1024L * 1024L
    const val MAX_SOUND_INGESTION_BYTES: Long = 20L * 1024L * 1024L
    const val MAX_MATERIAL_INGESTION_BYTES: Long = 2L * 1024L * 1024L
    const val MAX_TEXT_INGESTION_BYTES: Long = 2L * 1024L * 1024L
    const val MAX_ANY_INGESTION_BYTES: Long = MAX_MESH_INGESTION_BYTES

    internal const val HEADER_SNIFF_MAX_BYTES: Int = 4096
    private const val STREAM_READ_BUFFER_SIZE: Int = 16 * 1024

    /** Maximum permitted raw file byte size for on-device ingestion of [kind]. */
    fun maxIngestionBytes(kind: UploadAssetKind): Long = when (kind) {
        UploadAssetKind.MESH -> MAX_MESH_INGESTION_BYTES
        UploadAssetKind.IMAGE -> MAX_IMAGE_INGESTION_BYTES
        UploadAssetKind.ANIMATION -> MAX_ANIMATION_INGESTION_BYTES
        UploadAssetKind.SOUND -> MAX_SOUND_INGESTION_BYTES
        UploadAssetKind.MATERIAL -> MAX_MATERIAL_INGESTION_BYTES
        UploadAssetKind.TEXT -> MAX_TEXT_INGESTION_BYTES
    }

    /** Format a clear user-facing error message when a picked file exceeds [maxBytes]. */
    fun formatTooLargeError(
        kind: UploadAssetKind,
        maxBytes: Long,
        locale: Locale = Locale.getDefault(),
    ): String {
        val limitLabel = formatByteSize(maxBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), locale = locale)
        return "${kind.shortLabel} file exceeds the $limitLabel upload limit."
    }

    /**
     * Read at most [maxHeaderBytes] leading bytes from [input] for format sniffing without
     * loading the full payload into heap memory.
     */
    fun readHeaderBytes(
        input: InputStream,
        maxHeaderBytes: Int = HEADER_SNIFF_MAX_BYTES,
    ): ByteArray {
        require(maxHeaderBytes > 0) { "maxHeaderBytes must be positive ($maxHeaderBytes)" }
        val out = ByteArrayOutputStream(minOf(maxHeaderBytes, 256))
        val buffer = ByteArray(minOf(maxHeaderBytes, 1024))
        var remaining = maxHeaderBytes
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read <= 0) break
            out.write(buffer, 0, read)
            remaining -= read
        }
        return out.toByteArray()
    }

    /**
     * Read [input] in chunks while enforcing a strict [maxBytes] upper bound.
     * Stops immediately once total bytes exceed [maxBytes] without reading the rest of the stream.
     */
    fun readStreamBounded(
        input: InputStream,
        maxBytes: Long,
        prefix: ByteArray = ByteArray(0),
    ): BoundedReadResult {
        require(maxBytes > 0L) { "maxBytes must be positive ($maxBytes)" }
        if (prefix.size.toLong() > maxBytes) {
            return BoundedReadResult.TooLarge(maxBytes = maxBytes)
        }
        val out = ByteArrayOutputStream(prefix.size.coerceAtLeast(1024))
        var totalBytes = 0L
        if (prefix.isNotEmpty()) {
            out.write(prefix)
            totalBytes = prefix.size.toLong()
        }
        val buffer = ByteArray(STREAM_READ_BUFFER_SIZE)
        while (true) {
            val remaining = maxBytes - totalBytes
            val toRead = if (remaining <= 0L) 1 else minOf(buffer.size.toLong(), remaining + 1L).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read <= 0) break
            totalBytes += read
            if (totalBytes > maxBytes) {
                return BoundedReadResult.TooLarge(maxBytes = maxBytes)
            }
            out.write(buffer, 0, read)
        }
        if (totalBytes <= 0L) return BoundedReadResult.Empty
        return BoundedReadResult.Success(out.toByteArray())
    }

    /**
     * Compute a power-of-two `BitmapFactory.Options.inSampleSize` so that both decoded dimensions
     * stay at or below [maxDimension] (defaulting to [J2kEncoder.SL_MAX_TEXTURE_DIMENSION] = 1024 px).
     */
    fun computeDecodeSampleSize(
        widthPx: Int,
        heightPx: Int,
        maxDimension: Int = J2kEncoder.SL_MAX_TEXTURE_DIMENSION,
    ): Int {
        if (widthPx <= 0 || heightPx <= 0 || maxDimension <= 0) return 1
        var sampleSize = 1
        while (widthPx / sampleSize > maxDimension || heightPx / sampleSize > maxDimension) {
            sampleSize *= 2
        }
        return sampleSize
    }

    /** True when [headerBytes] begins with the raw ISO 15444-1 JPEG2000 codestream SOC marker (`0xFF 0x4F`). */
    fun isRawJ2cHeader(headerBytes: ByteArray): Boolean = headerBytes.size >= 2 && headerBytes[0] == 0xFF.toByte() && headerBytes[1] == 0x4F.toByte()

    /** Detect a display format label from leading [headerBytes] (at least 12 bytes) and [fileName]. */
    fun detectImageFormatLabel(headerBytes: ByteArray, fileName: String): String {
        val lower = fileName.lowercase(Locale.ROOT)
        return when {
            headerBytes.size >= 4 && headerBytes[0] == 0x89.toByte() && headerBytes[1] == 0x50.toByte() -> "PNG"

            headerBytes.size >= 3 && headerBytes[0] == 0xFF.toByte() && headerBytes[1] == 0xD8.toByte() -> "JPEG"

            headerBytes.size >= 12 && String(headerBytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(headerBytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "WebP"

            isRawJ2cHeader(headerBytes) -> "JPEG 2000 (.j2c)"

            lower.endsWith(".tga") -> "TGA"

            lower.endsWith(".j2k") || lower.endsWith(".j2c") || lower.endsWith(".jp2") -> "JPEG 2000"

            else -> fileName.substringAfterLast('.', "IMAGE").uppercase(Locale.ROOT)
        }
    }

    /** Format a Linden Dollar amount, rendering unknown/unquoted amounts as `—` (never synthetic L$10). */
    fun formatLindenOrPlaceholder(
        amount: Int?,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (amount == null) return UNKNOWN_PLACEHOLDER
        return LocaleFormatters.formatLinden(amount, locale = locale)
    }

    /** Compute remaining L$ balance after a quoted upload, or null when either value is unknown. */
    fun remainingBalance(balanceLinden: Int?, quote: AssetUploadQuote?): Int? {
        if (balanceLinden == null || quote == null) return null
        return balanceLinden - quote.uploadPrice
    }

    /** Compute L$ shortfall when the quoted fee exceeds the live balance, or 0 otherwise. */
    fun balanceShortfall(balanceLinden: Int?, quote: AssetUploadQuote?): Int {
        if (balanceLinden == null || quote == null) return 0
        return (quote.uploadPrice - balanceLinden).coerceAtLeast(0)
    }

    /** Compute standard Second Life `next_owner_mask` from Modify / Copy / Transfer toggles. */
    fun nextOwnerPermissionsMask(
        modify: Boolean,
        copy: Boolean,
        transfer: Boolean,
    ): Int {
        // SL enforces at least Copy OR Transfer on next-owner permissions; fall back to Transfer if both off.
        val effectiveCopy = copy
        val effectiveTransfer = if (!copy && !transfer) true else transfer
        var mask = PERM_MOVE
        if (modify) mask = mask or PERM_MODIFY
        if (effectiveCopy) mask = mask or PERM_COPY
        if (effectiveTransfer) mask = mask or PERM_TRANSFER
        return mask
    }

    /** True when the file is a Collada `.dae` source (by extension or XML `<COLLADA` tag). */
    fun isColladaSource(fileName: String, bytes: ByteArray): Boolean {
        val lower = fileName.lowercase(Locale.ROOT)
        if (lower.endsWith(".dae")) return true
        if (bytes.size < 16) return false
        val head = bytes.copyOfRange(0, minOf(bytes.size, 512)).toString(Charsets.UTF_8)
        return head.contains("<COLLADA", ignoreCase = true)
    }

    /** Auto-detect the best [UploadAssetKind] from file name and leading magic bytes. */
    fun detectKind(fileName: String, bytes: ByteArray, fallback: UploadAssetKind): UploadAssetKind {
        val lower = fileName.lowercase(Locale.ROOT)
        if (isColladaSource(fileName, bytes)) return UploadAssetKind.MESH
        if (lower.endsWith(".glb")) return UploadAssetKind.MESH
        if (bytes.size >= 4 &&
            bytes[0] == 0x67.toByte() && bytes[1] == 0x6C.toByte() &&
            bytes[2] == 0x54.toByte() && bytes[3] == 0x46.toByte()
        ) {
            return UploadAssetKind.MESH
        }
        if (lower.endsWith(".gltf")) {
            val head = bytes.copyOfRange(0, minOf(bytes.size, 4096)).toString(Charsets.UTF_8)
            return if (head.contains("\"meshes\"")) UploadAssetKind.MESH else UploadAssetKind.MATERIAL
        }
        if (lower.endsWith(".json")) {
            val head = bytes.copyOfRange(0, minOf(bytes.size, 2048)).toString(Charsets.UTF_8)
            if (head.contains("pbrMetallicRoughness") || head.contains("\"materials\"")) {
                return UploadAssetKind.MATERIAL
            }
        }
        if (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
            lower.endsWith(".webp") || lower.endsWith(".tga") || lower.endsWith(".j2k") ||
            lower.endsWith(".j2c") || lower.endsWith(".jp2") || lower.endsWith(".bmp")
        ) {
            return UploadAssetKind.IMAGE
        }
        if (lower.endsWith(".anim") || lower.endsWith(".bvh")) return UploadAssetKind.ANIMATION
        if (lower.endsWith(".wav") || lower.endsWith(".ogg")) return UploadAssetKind.SOUND
        if (lower.endsWith(".lsl") || lower.endsWith(".luau") || lower.endsWith(".slua") || lower.endsWith(".txt")) {
            return UploadAssetKind.TEXT
        }

        // Magic-byte fallback
        if (bytes.size >= 4) {
            if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) {
                return UploadAssetKind.IMAGE
            }
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
                return UploadAssetKind.IMAGE
            }
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0x4F.toByte()) {
                return UploadAssetKind.IMAGE
            }
            val fourCc = String(bytes, 0, 4, Charsets.US_ASCII)
            if (fourCc == "RIFF" && bytes.size >= 12 && String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP") {
                return UploadAssetKind.IMAGE
            }
            if (fourCc == "RIFF" || fourCc == "OggS") return UploadAssetKind.SOUND
        }
        if (bytes.size >= 9) {
            val head = bytes.copyOfRange(0, minOf(bytes.size, 64)).toString(Charsets.UTF_8).trimStart()
            if (head.startsWith("HIERARCHY")) return UploadAssetKind.ANIMATION
        }
        return fallback
    }

    /**
     * Execute the full Collada (`.dae`) -> glTF 2.0 (`.glb`) -> multi-LOD `LLMesh` preparation pipeline.
     * Generates `high_lod`, `medium_lod`, `low_lod`, `lowest_lod`, `physics_convex`, and `asset_resources`.
     */
    fun convertColladaToGltfAndPrepareMesh(
        daeBytes: ByteArray,
        fileName: String,
        options: ColladaToGltfOptions = ColladaToGltfOptions(),
        gltfCache: app.linkpoint.core.cache.DiskByteCache? = null,
    ): AssetInspection.Mesh {
        val converted = ColladaToGltfConverter.convert(daeBytes, fileName, options)
        val cacheKey = if (gltfCache != null) {
            "gltf_conv_" + app.linkpoint.core.cache.BackgroundAssetCacheEngine.contentHashKey(
                daeBytes,
                salt = options.toString(),
            )
        } else {
            null
        }
        val glbBytes = if (cacheKey != null) {
            gltfCache?.get(cacheKey) ?: converted.glbBytes.also { gltfCache?.put(cacheKey, it) }
        } else {
            converted.glbBytes
        }
        val verifiedModel = MeshUploadEncoder.parseGlb(glbBytes, "${converted.modelName}.glb")
        val lodPackage = MeshUploadEncoder.encodeMultiLodPackage(verifiedModel)
        return AssetInspection.Mesh(
            isColladaSource = true,
            conversionResult = converted,
            parsedModel = verifiedModel,
            glbBytes = glbBytes,
            llMeshBytes = lodPackage.llMeshBytes,
            lodPackage = lodPackage,
            diagnostics = converted.diagnostics,
        )
    }

    /** Prepare a direct `.glb` or embedded `.gltf` 3D mesh with multi-LOD + convex physics packaging. */
    fun prepareDirectGltfMesh(
        bytes: ByteArray,
        fileName: String,
    ): AssetInspection.Mesh {
        val parsed = MeshUploadEncoder.parseModel(bytes, fileName)
        val lodPackage = MeshUploadEncoder.encodeMultiLodPackage(parsed)
        val diagFaces = parsed.submeshes.mapIndexed { idx, sm ->
            MeshFace(
                faceIndex = idx,
                positions = sm.positions,
                normals = sm.normals,
                uvs = sm.uvs,
                indices = sm.indices,
            )
        }
        val diagnostics = MeshAssetDiagnostics.analyzeAsset(
            assetId = "local:$fileName",
            name = parsed.name,
            sourceKind = MeshAssetSourceKind.LLMESH,
            lod = "HIGH",
            faces = diagFaces,
        )
        val isGlb = bytes.size >= 4 &&
            bytes[0] == 0x67.toByte() && bytes[1] == 0x6C.toByte() &&
            bytes[2] == 0x54.toByte() && bytes[3] == 0x46.toByte()
        return AssetInspection.Mesh(
            isColladaSource = false,
            conversionResult = null,
            parsedModel = parsed,
            glbBytes = if (isGlb) bytes else null,
            llMeshBytes = lodPackage.llMeshBytes,
            lodPackage = lodPackage,
            diagnostics = diagnostics,
        )
    }

    /**
     * Inspect image format and original dimensions from leading [headerBytes] and [sourceByteSize]
     * without requiring the full source `ByteArray`, optionally attaching an encoded `.j2c` payload.
     */
    fun inspectImage(
        headerBytes: ByteArray,
        sourceByteSize: Int,
        fileName: String,
        widthPx: Int,
        heightPx: Int,
        encodedJ2cBytes: ByteArray? = null,
        encodedWidthPx: Int = widthPx,
        encodedHeightPx: Int = heightPx,
        hasAlpha: Boolean = false,
        wasResizedForPot: Boolean = false,
    ): AssetInspection.Image {
        val format = detectImageFormatLabel(headerBytes, fileName)
        val isPot = widthPx > 0 && heightPx > 0 && isPowerOfTwo(widthPx) && isPowerOfTwo(heightPx)
        return AssetInspection.Image(
            formatLabel = format,
            widthPx = widthPx,
            heightPx = heightPx,
            byteSize = sourceByteSize.coerceAtLeast(0),
            isPowerOfTwo = isPot,
            encodedJ2cBytes = encodedJ2cBytes,
            encodedWidthPx = encodedWidthPx,
            encodedHeightPx = encodedHeightPx,
            hasAlpha = hasAlpha,
            wasResizedForPot = wasResizedForPot,
        )
    }

    /** Inspect image format and dimensions, optionally attaching an already-encoded `.j2c` payload. */
    fun inspectImage(
        bytes: ByteArray,
        fileName: String,
        widthPx: Int,
        heightPx: Int,
        encodedJ2cBytes: ByteArray? = null,
        encodedWidthPx: Int = widthPx,
        encodedHeightPx: Int = heightPx,
        hasAlpha: Boolean = false,
        wasResizedForPot: Boolean = false,
    ): AssetInspection.Image {
        val finalJ2c = encodedJ2cBytes ?: if (isRawJ2cHeader(bytes)) bytes else null
        return inspectImage(
            headerBytes = bytes,
            sourceByteSize = bytes.size,
            fileName = fileName,
            widthPx = widthPx,
            heightPx = heightPx,
            encodedJ2cBytes = finalJ2c,
            encodedWidthPx = encodedWidthPx,
            encodedHeightPx = encodedHeightPx,
            hasAlpha = hasAlpha,
            wasResizedForPot = wasResizedForPot,
        )
    }

    /**
     * Encode decoded interleaved RGB (3-channel) or RGBA (4-channel) pixels into a Second Life
     * JPEG2000 `.j2c` codestream (power-of-two `<= 1024 px`, lossless alpha) without requiring
     * the full compressed source `ByteArray`. [sourceWidthPx] and [sourceHeightPx] preserve the
     * original image dimensions in [AssetInspection.Image] when the caller pre-subsampled/scaled
     * the input pixels to [widthPx] × [heightPx].
     */
    fun encodeImagePixelsToJ2c(
        headerBytes: ByteArray,
        sourceByteSize: Int,
        fileName: String,
        widthPx: Int,
        heightPx: Int,
        components: Int,
        pixels: ByteArray,
        options: J2kEncodeOptions = J2kEncodeOptions(),
        sourceWidthPx: Int = widthPx,
        sourceHeightPx: Int = heightPx,
    ): AssetInspection.Image {
        val encoded = J2kEncoder.encode(widthPx, heightPx, components, pixels, options)
        return inspectImage(
            headerBytes = headerBytes,
            sourceByteSize = sourceByteSize,
            fileName = fileName,
            widthPx = sourceWidthPx,
            heightPx = sourceHeightPx,
            encodedJ2cBytes = encoded.bytes,
            encodedWidthPx = encoded.width,
            encodedHeightPx = encoded.height,
            hasAlpha = encoded.hasAlpha,
            wasResizedForPot = encoded.resized || encoded.width != sourceWidthPx || encoded.height != sourceHeightPx,
        )
    }

    /**
     * Encode decoded interleaved RGB (3-channel) or RGBA (4-channel) pixels into a Second Life
     * JPEG2000 `.j2c` codestream (power-of-two `<= 1024 px`, lossless alpha).
     */
    fun encodeImagePixelsToJ2c(
        sourceBytes: ByteArray,
        fileName: String,
        widthPx: Int,
        heightPx: Int,
        components: Int,
        pixels: ByteArray,
        options: J2kEncodeOptions = J2kEncodeOptions(),
    ): AssetInspection.Image = encodeImagePixelsToJ2c(
        headerBytes = sourceBytes,
        sourceByteSize = sourceBytes.size,
        fileName = fileName,
        widthPx = widthPx,
        heightPx = heightPx,
        components = components,
        pixels = pixels,
        options = options,
        sourceWidthPx = widthPx,
        sourceHeightPx = heightPx,
    )

    /** Inspect `.wav` PCM or `.ogg` audio headers, optionally attaching a transcoded Ogg Vorbis payload. */
    fun inspectSound(
        bytes: ByteArray,
        fileName: String,
        transcoded: TranscodedAudioResult? = null,
    ): AssetInspection.Sound {
        if (WavPcmParser.isOggContainer(bytes) || fileName.lowercase(Locale.ROOT).endsWith(".ogg")) {
            return try {
                val info = OggInfo.parse(bytes)
                val warningIssue = when {
                    info.sampleRate != 44_100 ->
                        UploadValidationIssue.SoundUnsupportedSampleRate(info.sampleRate)

                    info.totalSamples <= 0L ->
                        UploadValidationIssue.SoundZeroDuration

                    info.durationSeconds > 30.05f ->
                        UploadValidationIssue.SoundTooLong(info.durationSeconds)

                    else -> null
                }
                AssetInspection.Sound(
                    formatLabel = "Ogg Vorbis (.ogg)",
                    channels = info.channels,
                    sampleRateHz = info.sampleRate,
                    bitsPerSample = null,
                    durationSec = info.durationSeconds,
                    warning = null,
                    byteSize = bytes.size,
                    encodedVorbisBytes = if (warningIssue == null) transcoded?.oggVorbisBytes ?: bytes else null,
                    wasTranscoded = false,
                    isGridUploadable = warningIssue == null,
                    warningIssue = warningIssue,
                )
            } catch (e: IllegalArgumentException) {
                AssetInspection.Sound(
                    formatLabel = "Ogg Vorbis (.ogg)",
                    channels = transcoded?.channels,
                    sampleRateHz = transcoded?.sampleRateHz,
                    bitsPerSample = null,
                    durationSec = transcoded?.durationSec?.takeIf { it > 0f },
                    warning = null,
                    byteSize = bytes.size,
                    encodedVorbisBytes = null,
                    wasTranscoded = false,
                    isGridUploadable = false,
                    warningIssue = UploadValidationIssue.SoundInvalidOgg(e.message),
                )
            }
        }
        if (bytes.size >= 44 &&
            String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE"
        ) {
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var pos = 12
            var audioFormat = -1
            var channels: Int? = null
            var sampleRate: Int? = null
            var byteRate = 0
            var bitsPerSample: Int? = null
            var dataBytes = 0
            while (pos + 8 <= bytes.size) {
                val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
                val chunkSize = bb.getInt(pos + 4)
                val dataStart = pos + 8
                if (chunkSize < 0 || dataStart > bytes.size) break
                if (chunkId == "fmt " && chunkSize >= 16 && dataStart + 16 <= bytes.size) {
                    audioFormat = bb.getShort(dataStart).toInt() and 0xFFFF
                    channels = bb.getShort(dataStart + 2).toInt() and 0xFFFF
                    sampleRate = bb.getInt(dataStart + 4)
                    byteRate = bb.getInt(dataStart + 8)
                    bitsPerSample = bb.getShort(dataStart + 14).toInt() and 0xFFFF
                } else if (chunkId == "data") {
                    dataBytes = minOf(chunkSize, bytes.size - dataStart)
                }
                pos = dataStart + chunkSize + (chunkSize and 1)
            }
            val duration = if (byteRate > 0 && dataBytes > 0) dataBytes.toFloat() / byteRate.toFloat() else null
            val warningIssue = when {
                audioFormat != -1 && audioFormat != 1 ->
                    UploadValidationIssue.SoundNonPcmWav(audioFormat)

                duration != null && duration > 30.05f ->
                    UploadValidationIssue.SoundTooLong(duration)

                else -> null
            }
            return AssetInspection.Sound(
                formatLabel = if (transcoded != null) "RIFF WAVE ${LocaleFormatters.directionalArrow()} Ogg Vorbis" else "RIFF WAVE (.wav)",
                channels = channels,
                sampleRateHz = sampleRate,
                bitsPerSample = bitsPerSample,
                durationSec = duration,
                warning = null,
                byteSize = bytes.size,
                encodedVorbisBytes = transcoded?.oggVorbisBytes,
                wasTranscoded = transcoded != null && !transcoded.wasAlreadyOgg,
                isGridUploadable = transcoded?.oggVorbisBytes?.isNotEmpty() == true && warningIssue == null,
                warningIssue = warningIssue,
            )
        }
        return AssetInspection.Sound(
            formatLabel = fileName.substringAfterLast('.', "AUDIO").uppercase(Locale.ROOT),
            channels = null,
            sampleRateHz = null,
            bitsPerSample = null,
            durationSec = null,
            warning = null,
            byteSize = bytes.size,
            encodedVorbisBytes = null,
            wasTranscoded = false,
            isGridUploadable = false,
            warningIssue = UploadValidationIssue.SoundUnrecognizedHeader,
        )
    }

    /**
     * Inspect Second Life `.anim` binary or `.bvh` text animation headers.
     * When the input is `.bvh`, automatically encodes it to `.anim` v1.0 using [bvhOptions].
     */
    fun inspectAnimation(
        bytes: ByteArray,
        fileName: String,
        bvhOptions: BvhEncodeOptions = BvhEncodeOptions(),
    ): AssetInspection.Animation {
        val lower = fileName.lowercase(Locale.ROOT)
        val headText = bytes.copyOfRange(0, minOf(bytes.size, 4096)).toString(Charsets.UTF_8)
        val isBvh = lower.endsWith(".bvh") || headText.trimStart().startsWith("HIERARCHY")
        if (isBvh) {
            val fullText = bytes.toString(Charsets.UTF_8)
            val encoded = runCatching { BvhToAnimEncoder.encodeBvh(bytes, bvhOptions) }
            if (encoded.isSuccess) {
                val anim = encoded.getOrThrow()
                return AssetInspection.Animation(
                    formatLabel = "BVH ${LocaleFormatters.directionalArrow()} SL Binary (.anim v1.0)",
                    jointCount = anim.jointCount,
                    frameCount = anim.frameCount,
                    durationSec = anim.durationSec,
                    priority = bvhOptions.priority,
                    warning = null,
                    byteSize = bytes.size,
                    isBvhSource = true,
                    loop = bvhOptions.loop,
                    encodedAnimBytes = anim.animBytes,
                )
            }
            val rawErrMsg = encoded.exceptionOrNull()?.message
            val joints = Regex("\\b(ROOT|JOINT)\\b").findAll(fullText).count()
            val frames = Regex("Frames:\\s*(\\d+)", RegexOption.IGNORE_CASE)
                .find(fullText)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val frameTime = Regex("Frame Time:\\s*([0-9.eE+-]+)", RegexOption.IGNORE_CASE)
                .find(fullText)?.groupValues?.getOrNull(1)?.toFloatOrNull()
            val duration = if (frames != null && frameTime != null && frameTime > 0f) frames * frameTime else null
            return AssetInspection.Animation(
                formatLabel = "Biovision Hierarchy (.bvh)",
                jointCount = joints.takeIf { it > 0 },
                frameCount = frames,
                durationSec = duration,
                priority = bvhOptions.priority,
                warning = null,
                byteSize = bytes.size,
                isBvhSource = true,
                loop = bvhOptions.loop,
                encodedAnimBytes = null,
                warningIssue = UploadValidationIssue.AnimationBvhEncodeFailed(rawErrMsg),
            )
        }

        // SL binary .anim header: version(u16), subVersion(u16), basePriority(i32), duration(f32)
        if (bytes.size >= 12) {
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val version = bb.getShort(0).toInt() and 0xFFFF
            val subVersion = bb.getShort(2).toInt() and 0xFFFF
            val priority = bb.getInt(4)
            val duration = bb.getFloat(8)
            val plausible = version == 1 && subVersion == 0 && priority in -1..6 && duration.isFinite() && duration >= 0f && duration <= 600f
            return AssetInspection.Animation(
                formatLabel = if (plausible) "Second Life Binary (.anim v$version.$subVersion)" else "Animation Binary",
                jointCount = null,
                frameCount = null,
                durationSec = duration.takeIf { plausible },
                priority = priority.takeIf { plausible },
                warning = null,
                byteSize = bytes.size,
                isBvhSource = false,
                loop = false,
                encodedAnimBytes = if (plausible) bytes else null,
                warningIssue = if (!plausible) UploadValidationIssue.AnimationInvalidBinaryHeader else null,
            )
        }
        return AssetInspection.Animation(
            formatLabel = "Animation",
            jointCount = null,
            frameCount = null,
            durationSec = null,
            priority = null,
            warning = null,
            byteSize = bytes.size,
            isBvhSource = false,
            loop = false,
            encodedAnimBytes = null,
            warningIssue = UploadValidationIssue.AnimationTooSmall,
        )
    }

    /** Inspect glTF 2.0 PBR Material JSON. */
    fun inspectMaterial(bytes: ByteArray): AssetInspection.Material {
        val text = bytes.toString(Charsets.UTF_8).trim()
        require(text.startsWith("{")) { "Not a valid glTF 2.0 PBR material JSON document." }
        val parsed = GltfMaterial.parseGltf(text)
        return AssetInspection.Material(parsed = parsed, byteSize = bytes.size)
    }

    /** Inspect plain text (.txt), LSL script (.lsl), or SLua/Luau script (.luau, .slua). */
    fun inspectText(bytes: ByteArray, fileName: String): AssetInspection.Text {
        val text = bytes.toString(Charsets.UTF_8)
        val lines = text.lines()
        val lowerName = fileName.lowercase(Locale.ROOT)
        val hasSluaExtension = lowerName.endsWith(".luau") || lowerName.endsWith(".slua")
        val hasLslExtension = lowerName.endsWith(".lsl")
        val hasLslMarkers = text.contains("default") && text.contains("state_entry")
        val hasSluaMarkers = text.contains("ll.") &&
            (
                text.contains("local ") ||
                    text.contains("function") ||
                    text.contains("LLEvents.") ||
                    text.contains("LLTimers.")
                )
        val isSlua = hasSluaExtension || (!hasLslExtension && !hasLslMarkers && hasSluaMarkers)
        val isLsl = !isSlua && (hasLslExtension || hasLslMarkers)
        return AssetInspection.Text(
            isLslScript = isLsl,
            isSluaScript = isSlua,
            lineCount = lines.size,
            charCount = text.length,
            previewSnippet = lines.take(8).joinToString("\n").take(420),
            byteSize = bytes.size,
        )
    }

    /**
     * Gate Step 1 (requesting a server fee quote):
     * All on-device transcoding (Collada -> glTF -> multi-LOD LLMesh, image -> `.j2c`,
     * BVH -> `.anim`, WAV -> Ogg Vorbis) MUST have completed cleanly with a non-empty encoded payload.
     */
    fun isPayloadReadyForQuote(
        kind: UploadAssetKind,
        meshStage: MeshConversionStage,
        inspection: AssetInspection?,
        rawBytes: ByteArray?,
        parseError: String?,
    ): Boolean {
        if (parseError != null) return false
        return when (kind) {
            UploadAssetKind.MESH -> {
                val mesh = inspection as? AssetInspection.Mesh ?: return false
                val stageOk = if (mesh.isColladaSource) {
                    meshStage == MeshConversionStage.GLTF_READY && mesh.glbBytes != null
                } else {
                    meshStage == MeshConversionStage.DIRECT_GLTF_READY
                }
                stageOk && mesh.llMeshBytes.isNotEmpty()
            }

            UploadAssetKind.IMAGE -> {
                val img = inspection as? AssetInspection.Image ?: return false
                img.encodedJ2cBytes?.isNotEmpty() == true
            }

            UploadAssetKind.ANIMATION -> {
                val anim = inspection as? AssetInspection.Animation ?: return false
                anim.encodedAnimBytes?.isNotEmpty() == true
            }

            UploadAssetKind.SOUND -> {
                val snd = inspection as? AssetInspection.Sound ?: return false
                snd.encodedVorbisBytes?.isNotEmpty() == true && snd.warningIssue == null && snd.warning == null
            }

            UploadAssetKind.MATERIAL -> inspection is AssetInspection.Material && rawBytes?.isNotEmpty() == true

            UploadAssetKind.TEXT -> inspection is AssetInspection.Text && rawBytes?.isNotEmpty() == true
        }
    }

    /**
     * Gate Step 2 (confirming payment and uploading the binary payload):
     * Requires BOTH completed on-device transcoding ([isPayloadReadyForQuote]) AND an active
     * server [UploadQuoteState.Quoted] with sufficient L$ balance when `uploadPrice > 0`.
     */
    fun isReadyForGridUpload(
        kind: UploadAssetKind,
        meshStage: MeshConversionStage,
        inspection: AssetInspection?,
        rawBytes: ByteArray?,
        parseError: String?,
        quoteState: UploadQuoteState = UploadQuoteState.Idle,
        balanceLinden: Int? = null,
    ): Boolean {
        if (!isPayloadReadyForQuote(kind, meshStage, inspection, rawBytes, parseError)) return false
        val quote = (quoteState as? UploadQuoteState.Quoted)?.quote ?: return false
        if (quote.uploaderUrl.isBlank()) return false
        if (quote.uploadPrice > 0) {
            if (balanceLinden == null || balanceLinden < quote.uploadPrice) return false
        }
        return true
    }

    fun formatByteSize(
        bytes: Int,
        locale: Locale = Locale.getDefault(),
    ): String = LocaleFormatters.formatByteSize(bytes, locale = locale)

    /**
     * Resolve the fee to display for an asset upload:
     * - If a simulator quote is active (`Quoted`, `Confirming`, `Uploading`), return `quote.uploadPrice`
     *   (including `0` on free OpenSimulator grids).
     * - Otherwise return `null` so the UI renders a placeholder / prompts for a server fee quote
     *   rather than displaying a synthetic L$10 estimate.
     */
    fun quoteFeeForDisplay(kind: UploadAssetKind, quoteState: UploadQuoteState): Int? = when (quoteState) {
        is UploadQuoteState.Quoted -> quoteState.quote.uploadPrice

        is UploadQuoteState.Confirming -> quoteState.quote.uploadPrice

        is UploadQuoteState.Uploading -> quoteState.quote.uploadPrice

        UploadQuoteState.Idle,
        UploadQuoteState.Quoting,
        is UploadQuoteState.Expired,
        is UploadQuoteState.Failed,
        -> null
    }

    /** Transition after receiving a simulator upload fee quote result. */
    fun transitionAfterQuoteResult(result: Result<AssetUploadQuote>): UploadQuoteState = result.fold(
        onSuccess = { UploadQuoteState.Confirming(it) },
        onFailure = { err ->
            val detail = err.message?.takeIf { it.isNotBlank() }
            UploadQuoteState.Failed(
                message = detail.orEmpty(),
                reason = UploadQuoteFailureReason.QuoteFetchFailed(detail),
            )
        },
    )

    /** Transition when the user cancels or dismisses the payment confirmation modal. */
    fun transitionAfterCancel(current: UploadQuoteState): UploadQuoteState = when (current) {
        is UploadQuoteState.Confirming -> UploadQuoteState.Quoted(current.quote)
        else -> current
    }

    /**
     * Transition after an upload attempt fails. Traverses the cause chain so coroutine stacktrace
     * recovery cloning [UploadQuoteExpiredException] still routes to [UploadQuoteState.Expired].
     */
    fun transitionAfterUploadFailure(error: Throwable): UploadQuoteState {
        val expired = generateSequence<Throwable>(error) { it.cause }
            .firstOrNull { it is UploadQuoteExpiredException }
        if (expired != null) {
            val detail = expired.message?.takeIf { it.isNotBlank() }
            return UploadQuoteState.Expired(
                message = detail.orEmpty(),
                reason = UploadQuoteFailureReason.QuoteExpired(detail),
            )
        }
        val detail = error.message?.takeIf { it.isNotBlank() }
        return UploadQuoteState.Failed(
            message = detail.orEmpty(),
            reason = UploadQuoteFailureReason.UploadFailed(detail),
        )
    }

    /**
     * Returns true when `upload_error_text` should attach a polite live region. When [quoteState]
     * is already displaying the exact same failure or expiry message through the live-region
     * `quote_error_text` node, suppress the duplicate live region so TalkBack announces it once.
     */
    fun shouldAnnounceUploadErrorLiveRegion(
        uploadError: String?,
        quoteState: UploadQuoteState,
    ): Boolean {
        if (uploadError.isNullOrBlank()) return false
        val quoteTrayMessage = when (quoteState) {
            is UploadQuoteState.Failed -> quoteState.message
            is UploadQuoteState.Expired -> quoteState.message
            else -> null
        }
        return quoteTrayMessage != uploadError
    }

    /** Validate whether the current session L$ balance can cover [quotedFeeLinden]. */
    fun validateUploadFeeBalance(
        quotedFeeLinden: Int,
        currentBalance: Int?,
    ): PaymentValidationResult = LindenPaymentModalDefaults.evaluateAssetUploadFee(quotedFeeLinden, currentBalance)

    private fun isPowerOfTwo(v: Int): Boolean = v > 0 && (v and (v - 1)) == 0

    fun formatDuration(
        sec: Float?,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (sec == null || !sec.isFinite() || abs(sec) > 86400f) return UNKNOWN_PLACEHOLDER
        return LocaleFormatters.formatDurationSeconds(sec, decimals = 2, locale = locale)
    }
}
