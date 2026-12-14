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
import app.linkpoint.viewer.ui.components.LocaleFormatters
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs

/** Categories supported by the Local Asset Upload Studio. */
enum class UploadAssetKind(
    val shortLabel: String,
    val title: String,
    val extensionsLabel: String,
    val hint: String,
    val defaultFolderType: Int,
    val defaultFolderLabel: String,
    val usesDynamicFeeQuote: Boolean = false,
) {
    MESH(
        shortLabel = "3D Mesh",
        title = "3D Mesh (.dae → glTF 2.0 / LLMesh)",
        extensionsLabel = ".dae, .glb, .gltf",
        hint = "Collada (.dae) models are converted to glTF 2.0 (.glb) and packaged with High/Medium/Low/Lowest LODs and a convex physics hull before requesting a server fee quote.",
        defaultFolderType = 6,
        defaultFolderLabel = "Objects",
        usesDynamicFeeQuote = true,
    ),
    IMAGE(
        shortLabel = "Image",
        title = "Texture / Image (.j2c)",
        extensionsLabel = ".png, .jpg, .webp, .j2c, .j2k",
        hint = "Select via zero-permission Android Photo Picker or Document Picker. Images are resized to power-of-two dimensions (≤ 1024 px) and encoded to JPEG2000 (.j2c) with lossless alpha.",
        defaultFolderType = 0,
        defaultFolderLabel = "Textures",
    ),
    ANIMATION(
        shortLabel = "Animation",
        title = "Avatar Animation (.anim / .bvh)",
        extensionsLabel = ".anim, .bvh",
        hint = "Biovision Hierarchy (.bvh) clips are serialized on-device to Second Life binary .anim v1.0 with configurable priority and looping (60s max).",
        defaultFolderType = 20,
        defaultFolderLabel = "Animations",
    ),
    SOUND(
        shortLabel = "Sound",
        title = "Audio Clip (.wav → Vorbis)",
        extensionsLabel = ".wav, .ogg",
        hint = "PCM .wav clips are normalized to 44.1 kHz mono and transcoded to Ogg Vorbis on-device (30s max on Second Life / OpenSim).",
        defaultFolderType = 1,
        defaultFolderLabel = "Sounds",
    ),
    MATERIAL(
        shortLabel = "Material",
        title = "PBR Material (glTF)",
        extensionsLabel = ".gltf, .json",
        hint = "glTF 2.0 PBR Metallic-Roughness material JSON asset (AT_MATERIAL = 57) for prims and meshes.",
        defaultFolderType = 57,
        defaultFolderLabel = "Materials",
    ),
    TEXT(
        shortLabel = "Notecard / LSL",
        title = "Notecard or LSL Script",
        extensionsLabel = ".txt, .lsl",
        hint = "Plain UTF-8 text uploaded as a Notecard (.txt) or Linden Scripting Language source (.lsl).",
        defaultFolderType = 7,
        defaultFolderLabel = "Notecards / Scripts",
    ),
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

/** Lifecycle state of server-side `NewFileAgentInventory` fee quoting & payment confirmation. */
sealed class UploadQuoteState {
    data object Idle : UploadQuoteState()
    data object Quoting : UploadQuoteState()
    data class Quoted(val quote: AssetUploadQuote) : UploadQuoteState()
    data class Confirming(val quote: AssetUploadQuote) : UploadQuoteState()
    data class Uploading(val quote: AssetUploadQuote) : UploadQuoteState()
    data class Expired(val message: String) : UploadQuoteState()
    data class Failed(val message: String) : UploadQuoteState()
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
    ) : AssetInspection()

    data class Material(
        val parsed: GltfMaterial,
        val byteSize: Int,
    ) : AssetInspection()

    data class Text(
        val isLslScript: Boolean,
        val lineCount: Int,
        val charCount: Int,
        val previewSnippet: String,
        val byteSize: Int,
    ) : AssetInspection()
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
        if (lower.endsWith(".lsl") || lower.endsWith(".txt")) return UploadAssetKind.TEXT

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
        val lower = fileName.lowercase(Locale.ROOT)
        val isRawJ2c = bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0x4F.toByte()
        val format = when {
            bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() -> "PNG"

            bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "JPEG"

            bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "WebP"

            isRawJ2c -> "JPEG 2000 (.j2c)"

            lower.endsWith(".tga") -> "TGA"

            lower.endsWith(".j2k") || lower.endsWith(".j2c") || lower.endsWith(".jp2") -> "JPEG 2000"

            else -> fileName.substringAfterLast('.', "IMAGE").uppercase(Locale.ROOT)
        }
        val isPot = widthPx > 0 && heightPx > 0 && isPowerOfTwo(widthPx) && isPowerOfTwo(heightPx)
        val finalJ2c = encodedJ2cBytes ?: if (isRawJ2c) bytes else null
        return AssetInspection.Image(
            formatLabel = format,
            widthPx = widthPx,
            heightPx = heightPx,
            byteSize = bytes.size,
            isPowerOfTwo = isPot,
            encodedJ2cBytes = finalJ2c,
            encodedWidthPx = encodedWidthPx,
            encodedHeightPx = encodedHeightPx,
            hasAlpha = hasAlpha,
            wasResizedForPot = wasResizedForPot,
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
    ): AssetInspection.Image {
        val encoded = J2kEncoder.encode(widthPx, heightPx, components, pixels, options)
        return inspectImage(
            bytes = sourceBytes,
            fileName = fileName,
            widthPx = widthPx,
            heightPx = heightPx,
            encodedJ2cBytes = encoded.bytes,
            encodedWidthPx = encoded.width,
            encodedHeightPx = encoded.height,
            hasAlpha = encoded.hasAlpha,
            wasResizedForPot = encoded.resized,
        )
    }

    /** Inspect `.wav` PCM or `.ogg` audio headers, optionally attaching a transcoded Ogg Vorbis payload. */
    fun inspectSound(
        bytes: ByteArray,
        fileName: String,
        transcoded: TranscodedAudioResult? = null,
    ): AssetInspection.Sound {
        if (WavPcmParser.isOggContainer(bytes) || fileName.lowercase(Locale.ROOT).endsWith(".ogg")) {
            return try {
                val info = OggInfo.parse(bytes)
                val warning = when {
                    info.sampleRate != 44_100 ->
                        "Sample rate is ${info.sampleRate} Hz; Second Life requires 44,100 Hz Ogg Vorbis (.ogg) audio."

                    info.totalSamples <= 0L ->
                        "Ogg Vorbis clip has zero duration."

                    info.durationSeconds > 30.05f ->
                        LocaleFormatters.format("Clip is %.1fs; Second Life limits sound uploads to 30 seconds.", info.durationSeconds)

                    else -> null
                }
                AssetInspection.Sound(
                    formatLabel = "Ogg Vorbis (.ogg)",
                    channels = info.channels,
                    sampleRateHz = info.sampleRate,
                    bitsPerSample = null,
                    durationSec = info.durationSeconds,
                    warning = warning,
                    byteSize = bytes.size,
                    encodedVorbisBytes = if (warning == null) transcoded?.oggVorbisBytes ?: bytes else null,
                    wasTranscoded = false,
                    isGridUploadable = warning == null,
                )
            } catch (e: IllegalArgumentException) {
                AssetInspection.Sound(
                    formatLabel = "Ogg Vorbis (.ogg)",
                    channels = transcoded?.channels,
                    sampleRateHz = transcoded?.sampleRateHz,
                    bitsPerSample = null,
                    durationSec = transcoded?.durationSec?.takeIf { it > 0f },
                    warning = "Invalid Ogg Vorbis file: ${e.message ?: "malformed header"}.",
                    byteSize = bytes.size,
                    encodedVorbisBytes = null,
                    wasTranscoded = false,
                    isGridUploadable = false,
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
            val warning = when {
                audioFormat != -1 && audioFormat != 1 -> "WAV audio format $audioFormat is not uncompressed PCM (format 1)."

                duration != null && duration > 30.05f ->
                    LocaleFormatters.format("Clip is %.1fs; Second Life limits sound uploads to 30 seconds.", duration)

                else -> null
            }
            return AssetInspection.Sound(
                formatLabel = if (transcoded != null) "RIFF WAVE → Ogg Vorbis" else "RIFF WAVE (.wav)",
                channels = channels,
                sampleRateHz = sampleRate,
                bitsPerSample = bitsPerSample,
                durationSec = duration,
                warning = warning,
                byteSize = bytes.size,
                encodedVorbisBytes = transcoded?.oggVorbisBytes,
                wasTranscoded = transcoded != null && !transcoded.wasAlreadyOgg,
                isGridUploadable = transcoded?.oggVorbisBytes?.isNotEmpty() == true && warning == null,
            )
        }
        return AssetInspection.Sound(
            formatLabel = fileName.substringAfterLast('.', "AUDIO").uppercase(Locale.ROOT),
            channels = null,
            sampleRateHz = null,
            bitsPerSample = null,
            durationSec = null,
            warning = "Unrecognized audio header; Second Life requires validated 44.1 kHz Ogg Vorbis (.ogg) audio.",
            byteSize = bytes.size,
            encodedVorbisBytes = null,
            wasTranscoded = false,
            isGridUploadable = false,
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
                    formatLabel = "BVH → SL Binary (.anim v1.0)",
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
            val errMsg = encoded.exceptionOrNull()?.message ?: "Failed to encode BVH to .anim v1.0."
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
                warning = errMsg,
                byteSize = bytes.size,
                isBvhSource = true,
                loop = bvhOptions.loop,
                encodedAnimBytes = null,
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
                warning = if (!plausible) "Binary header does not match standard SL .anim v1.0 format." else null,
                byteSize = bytes.size,
                isBvhSource = false,
                loop = false,
                encodedAnimBytes = if (plausible) bytes else null,
            )
        }
        return AssetInspection.Animation(
            formatLabel = "Animation",
            jointCount = null,
            frameCount = null,
            durationSec = null,
            priority = null,
            warning = "Animation file is too small to inspect.",
            byteSize = bytes.size,
            isBvhSource = false,
            loop = false,
            encodedAnimBytes = null,
        )
    }

    /** Inspect glTF 2.0 PBR Material JSON. */
    fun inspectMaterial(bytes: ByteArray): AssetInspection.Material {
        val text = bytes.toString(Charsets.UTF_8).trim()
        require(text.startsWith("{")) { "Not a valid glTF 2.0 PBR material JSON document." }
        val parsed = GltfMaterial.parseGltf(text)
        return AssetInspection.Material(parsed = parsed, byteSize = bytes.size)
    }

    /** Inspect plain text (.txt) or LSL script (.lsl). */
    fun inspectText(bytes: ByteArray, fileName: String): AssetInspection.Text {
        val text = bytes.toString(Charsets.UTF_8)
        val lines = text.lines()
        val isLsl = fileName.lowercase(Locale.ROOT).endsWith(".lsl") ||
            (text.contains("default") && text.contains("state_entry"))
        return AssetInspection.Text(
            isLslScript = isLsl,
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
                snd.encodedVorbisBytes?.isNotEmpty() == true && snd.warning == null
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
            UploadQuoteState.Failed(err.message ?: "Could not fetch upload fee quote.")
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
            return UploadQuoteState.Expired(
                expired.message ?: "Upload quote expired. Tap to request a fresh quote.",
            )
        }
        return UploadQuoteState.Failed(error.message ?: "Asset upload failed.")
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
