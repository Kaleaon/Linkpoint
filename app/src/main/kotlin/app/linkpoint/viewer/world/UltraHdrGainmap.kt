package app.linkpoint.viewer.world

import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Scene-referred linear HDR frame read back asynchronously from an offscreen Filament `RGBA16F`
 * `RenderTarget` (`Texture.Format.RGBA`, `Texture.Type.HALF`, 8 bytes per pixel).
 *
 * @property halfFloatRgba Tightly packed IEEE 754 binary16 RGBA pixels (`width * height * 8` bytes).
 * @property width Frame width in pixels.
 * @property height Frame height in pixels.
 * @property exposureEv Additional Phototools exposure compensation in EV applied to linear HDR values.
 * @property isBottomUp True when row 0 corresponds to the bottom edge (Filament `readPixels` convention).
 */
class HdrLinearFrame(
    val halfFloatRgba: ByteArray,
    val width: Int,
    val height: Int,
    val exposureEv: Float = 0f,
    val isBottomUp: Boolean = true,
) {
    init {
        require(width > 0 && height > 0) { "HDR frame dimensions must be positive (${width}x$height)" }
        val expectedBytes = width * height * 8
        require(halfFloatRgba.size >= expectedBytes) {
            "HDR RGBA16F buffer too small: ${halfFloatRgba.size} < $expectedBytes"
        }
    }
}

/**
 * Pure-JVM output of per-pixel log2 luminance gainmap computation per Android Ultra HDR Image Format v1.1
 * (ISO 21496-1 single-channel luminance gainmap).
 */
class ComputedGainmapData(
    val width: Int,
    val height: Int,
    val alphaBytes: ByteArray,
    val ratioMin: Float,
    val ratioMax: Float,
    val gamma: Float,
    val epsilonSdr: Float,
    val epsilonHdr: Float,
    val minDisplayRatioForHdrTransition: Float,
    val displayRatioForFullHdr: Float,
    val hasHdrHeadroom: Boolean,
)

/**
 * Pure-Kotlin math for computing exact per-pixel log2 luminance Ultra HDR gainmaps from a
 * linear `RGBA16F` Filament render paired with its tone-mapped Display P3 or sRGB SDR bitmap.
 */
object UltraHdrGainmapMath {

    /** Shared offset epsilon (`1/64`) matching Ultra HDR v1.1 log2 ratio stabilization. */
    const val DEFAULT_EPSILON: Float = 1f / 64f
    const val DEFAULT_GAMMA: Float = 1.0f
    private const val MIN_LOG2_CLAMP = -4.0f
    private const val MAX_LOG2_CLAMP = 4.0f
    private const val MIN_RANGE_EPSILON = 1e-4f
    private const val HEADROOM_EPSILON = 1e-3f
    private val INV_LN_2: Float = (1.0 / ln(2.0)).toFloat()

    // Display P3 (D65) linear luminance weights.
    private const val P3_LUMA_R = 0.22897456f
    private const val P3_LUMA_G = 0.69173852f
    private const val P3_LUMA_B = 0.07928691f

    // Rec.709 / sRGB linear luminance weights (Filament linear working space).
    private const val SRGB_LUMA_R = 0.2126f
    private const val SRGB_LUMA_G = 0.7152f
    private const val SRGB_LUMA_B = 0.0722f

    // Precomputed 8-bit sRGB / Display P3 electro-optical transfer function LUT (identical curve).
    private val srgbToLinearLut: FloatArray = FloatArray(256) { idx ->
        val c = idx / 255.0
        val linear = if (c <= 0.04045) {
            c / 12.92
        } else {
            ((c + 0.055) / 1.055).pow(2.4)
        }
        linear.toFloat()
    }

    /** Decode an 8-bit sRGB or Display P3 channel (`0..255`) into linear light `[0, 1]`. */
    fun srgbToLinear(channel8Bit: Int): Float = srgbToLinearLut[channel8Bit.coerceIn(0, 255)]

    /**
     * Decode a 16-bit IEEE 754 binary16 half-float (`0..0xFFFF`) into a finite 32-bit [Float].
     * Non-finite NaN values decode to `0f` and infinities clamp to `±65504f`.
     */
    fun halfToFloat(bits: Int): Float {
        val h = bits and 0xFFFF
        val sign = (h ushr 15) and 0x1
        val exp = (h ushr 10) and 0x1F
        val mant = h and 0x3FF

        val value = when (exp) {
            0 -> {
                if (mant == 0) {
                    0f
                } else {
                    // Subnormal: (-1)^sign * 2^-14 * (mant / 1024)
                    val m = mant / 1024.0f
                    m * (1.0f / 16384.0f)
                }
            }

            31 -> {
                if (mant == 0) {
                    65504.0f // Clamp +/-Inf to max finite half-float
                } else {
                    return 0f // NaN -> 0
                }
            }

            else -> {
                val fBits = (sign shl 31) or ((exp + 112) shl 23) or (mant shl 13)
                return Float.fromBits(fBits)
            }
        }
        return if (sign == 1) -value else value
    }

    /** Encode a finite 32-bit [Float] into an IEEE 754 binary16 half-float (`0..0xFFFF`). */
    fun floatToHalf(value: Float): Int {
        if (value.isNaN()) return 0
        val fBits = value.toBits()
        val sign = (fBits ushr 16) and 0x8000
        val exp = ((fBits ushr 23) and 0xFF) - 127
        val mant = fBits and 0x7FFFFF

        if (exp > 15) {
            // Clamp to max finite half-float (65504)
            return sign or 0x7BFF
        }
        if (exp < -14) {
            // Subnormal or underflow to zero
            if (exp < -24) return sign
            val subMant = (mant or 0x800000) ushr (-14 - exp + 13)
            return sign or (subMant and 0x3FF)
        }
        return sign or ((exp + 15) shl 10) or (mant ushr 13)
    }

    /**
     * Compute the quantized 8-bit gainmap value (`0..255`) corresponding to `1.0x` SDR luminance
     * (`log2(1.0) == 0.0`) within `[ratioMin, ratioMax]` and [gamma].
     */
    fun neutralGainByte(
        ratioMin: Float,
        ratioMax: Float,
        gamma: Float = DEFAULT_GAMMA,
    ): Int {
        val safeMin = ratioMin.coerceAtLeast(1e-4f)
        val safeMax = ratioMax.coerceAtLeast(safeMin)
        val minLog2 = ln(safeMin) * INV_LN_2
        val maxLog2 = ln(safeMax) * INV_LN_2
        val span = maxLog2 - minLog2
        if (span <= MIN_RANGE_EPSILON) return 0
        val normalized = ((0f - minLog2) / span).coerceIn(0f, 1f)
        val encoded = if (abs(gamma - 1f) <= 1e-4f) {
            normalized
        } else {
            normalized.pow(1f / gamma.coerceAtLeast(1e-3f))
        }
        return (encoded * 255f).roundToInt().coerceIn(0, 255)
    }

    /**
     * Compute an exact per-pixel log2 luminance gainmap from [sdrArgbPixels] (`ARGB_8888`) and
     * [hdrFrame] (`RGBA16F`).
     *
     * Output gainmap dimensions match [hdrFrame] (`hdrFrame.width x hdrFrame.height`), which may
     * equal the SDR bitmap dimensions or be a capped resolution on mid-range hardware.
     */
    fun computeLuminanceGainmap(
        sdrArgbPixels: IntArray,
        sdrWidth: Int,
        sdrHeight: Int,
        sdrIsDisplayP3: Boolean,
        hdrFrame: HdrLinearFrame,
        epsilon: Float = DEFAULT_EPSILON,
    ): ComputedGainmapData {
        require(sdrWidth > 0 && sdrHeight > 0) { "SDR dimensions must be positive (${sdrWidth}x$sdrHeight)" }
        require(sdrArgbPixels.size >= sdrWidth * sdrHeight) {
            "SDR pixel buffer too small: ${sdrArgbPixels.size} < ${sdrWidth * sdrHeight}"
        }
        val gmW = hdrFrame.width
        val gmH = hdrFrame.height
        val count = gmW * gmH
        val log2Ratios = FloatArray(count)
        val hdrBytes = hdrFrame.halfFloatRgba
        val exposureScale = if (abs(hdrFrame.exposureEv) > 1e-5f) {
            2.0.pow(hdrFrame.exposureEv.toDouble()).toFloat()
        } else {
            1.0f
        }
        val sdrRWeight = if (sdrIsDisplayP3) P3_LUMA_R else SRGB_LUMA_R
        val sdrGWeight = if (sdrIsDisplayP3) P3_LUMA_G else SRGB_LUMA_G
        val sdrBWeight = if (sdrIsDisplayP3) P3_LUMA_B else SRGB_LUMA_B

        var measuredMinLog2 = 0f
        var measuredMaxLog2 = 0f

        for (y in 0 until gmH) {
            val hdrRow = if (hdrFrame.isBottomUp) (gmH - 1 - y) else y
            val hdrRowByteOffset = hdrRow * gmW * 8
            val sdrY = if (gmH == sdrHeight) y else ((y.toLong() * sdrHeight) / gmH).toInt().coerceIn(0, sdrHeight - 1)
            val sdrRowOffset = sdrY * sdrWidth
            val outRowOffset = y * gmW

            for (x in 0 until gmW) {
                val hOff = hdrRowByteOffset + (x shl 3)
                val rBits = (hdrBytes[hOff].toInt() and 0xFF) or ((hdrBytes[hOff + 1].toInt() and 0xFF) shl 8)
                val gBits = (hdrBytes[hOff + 2].toInt() and 0xFF) or ((hdrBytes[hOff + 3].toInt() and 0xFF) shl 8)
                val bBits = (hdrBytes[hOff + 4].toInt() and 0xFF) or ((hdrBytes[hOff + 5].toInt() and 0xFF) shl 8)

                val hdrR = (halfToFloat(rBits) * exposureScale).coerceAtLeast(0f)
                val hdrG = (halfToFloat(gBits) * exposureScale).coerceAtLeast(0f)
                val hdrB = (halfToFloat(bBits) * exposureScale).coerceAtLeast(0f)
                val hdrLuma = (SRGB_LUMA_R * hdrR) + (SRGB_LUMA_G * hdrG) + (SRGB_LUMA_B * hdrB)

                val sdrX = if (gmW == sdrWidth) x else ((x.toLong() * sdrWidth) / gmW).toInt().coerceIn(0, sdrWidth - 1)
                val px = sdrArgbPixels[sdrRowOffset + sdrX]
                val sdrR = srgbToLinear((px ushr 16) and 0xFF)
                val sdrG = srgbToLinear((px ushr 8) and 0xFF)
                val sdrB = srgbToLinear(px and 0xFF)
                val sdrLuma = (sdrRWeight * sdrR) + (sdrGWeight * sdrG) + (sdrBWeight * sdrB)

                val ratio = (hdrLuma + epsilon) / (sdrLuma + epsilon)
                val log2Ratio = (ln(ratio.coerceAtLeast(1e-4f)) * INV_LN_2)
                    .coerceIn(MIN_LOG2_CLAMP, MAX_LOG2_CLAMP)
                log2Ratios[outRowOffset + x] = log2Ratio
                if (log2Ratio < measuredMinLog2) measuredMinLog2 = log2Ratio
                if (log2Ratio > measuredMaxLog2) measuredMaxLog2 = log2Ratio
            }
        }

        val minLog2 = measuredMinLog2.coerceIn(MIN_LOG2_CLAMP, 0f)
        val maxLog2 = measuredMaxLog2.coerceIn(0f, MAX_LOG2_CLAMP)
        val span = maxLog2 - minLog2
        val alphaBytes = ByteArray(count)
        if (span > MIN_RANGE_EPSILON) {
            val invSpan = 1f / span
            for (i in 0 until count) {
                val normalized = ((log2Ratios[i] - minLog2) * invSpan).coerceIn(0f, 1f)
                alphaBytes[i] = (normalized * 255f).roundToInt().coerceIn(0, 255).toByte()
            }
        }

        val ratioMin = 2.0.pow(minLog2.toDouble()).toFloat()
        val ratioMax = 2.0.pow(maxLog2.toDouble()).toFloat()
        val hasHdrHeadroom = maxLog2 > HEADROOM_EPSILON && ratioMax > 1.0f + HEADROOM_EPSILON
        return ComputedGainmapData(
            width = gmW,
            height = gmH,
            alphaBytes = alphaBytes,
            ratioMin = ratioMin,
            ratioMax = ratioMax,
            gamma = DEFAULT_GAMMA,
            epsilonSdr = epsilon,
            epsilonHdr = epsilon,
            minDisplayRatioForHdrTransition = 1.0f,
            displayRatioForFullHdr = ratioMax.coerceAtLeast(1.0f),
            hasHdrHeadroom = hasHdrHeadroom,
        )
    }
}

/**
 * MPF-aware JPEG EXIF and XMP metadata injector supporting both standard SDR JPEGs and
 * Android Ultra HDR (ISO 21496-1 / CIPA DC-007 MPF + `GContainer` XMP) files.
 */
internal object JpegMpfAndXmpMerger {

    private val XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.US_ASCII)
    private val MPF_HEADER = byteArrayOf('M'.code.toByte(), 'P'.code.toByte(), 'F'.code.toByte(), 0)
    private const val TAG_MP_ENTRY = 0xB002
    private const val MP_ENTRY_SIZE_BYTES = 16

    private data class JpegSegment(
        val marker: Int,
        val start: Int,
        val end: Int,
    )

    /**
     * Merge [xmpDescriptionBlock] (or full [fullXmpXml] if no XMP packet exists) and optional
     * [exifSegment] into [jpegBytes], preserving any existing `GContainer` / `Container` / `hdrgm`
     * XMP packet and recalculating CIPA DC-007 `MPF` secondary-image byte offsets.
     *
     * When [containerDirectoryItemXml] is supplied and an existing `<Container:Directory>` exists
     * (e.g., Ultra HDR gainmap XMP), the item is appended inside the existing `<Container:Directory>`
     * `<rdf:Seq>` and [xmpDescriptionBlockWithoutDirectory] is merged instead of [xmpDescriptionBlock]
     * so no duplicate `Container:Directory` element is emitted.
     */
    fun inject(
        jpegBytes: ByteArray,
        exifSegment: ByteArray,
        fullXmpXml: String,
        xmpDescriptionBlock: String,
        containerDirectoryItemXml: String? = null,
        xmpDescriptionBlockWithoutDirectory: String? = null,
    ): ByteArray {
        if (jpegBytes.size < 2 || jpegBytes[0] != 0xFF.toByte() || jpegBytes[1] != 0xD8.toByte()) {
            return jpegBytes
        }

        val segments = mutableListOf<JpegSegment>()
        var cursor = 2
        var tailStart = jpegBytes.size
        var app0Index = -1
        var existingXmpIndex = -1
        var mpfIndex = -1

        while (cursor + 1 < jpegBytes.size) {
            if (jpegBytes[cursor] != 0xFF.toByte()) {
                tailStart = cursor
                break
            }
            // Skip any 0xFF fill bytes before marker code.
            var markerPos = cursor + 1
            while (markerPos < jpegBytes.size && jpegBytes[markerPos] == 0xFF.toByte()) {
                markerPos++
            }
            if (markerPos >= jpegBytes.size) {
                tailStart = cursor
                break
            }
            val marker = jpegBytes[markerPos].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) {
                // Start of Scan (SOS) or End of Image (EOI): stop parsing primary header segments.
                tailStart = cursor
                break
            }
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD8) {
                val end = markerPos + 1
                segments += JpegSegment(marker = marker, start = cursor, end = end)
                cursor = end
                continue
            }
            if (markerPos + 2 >= jpegBytes.size) {
                tailStart = cursor
                break
            }
            val segLen = ((jpegBytes[markerPos + 1].toInt() and 0xFF) shl 8) or
                (jpegBytes[markerPos + 2].toInt() and 0xFF)
            val segEnd = markerPos + 1 + segLen
            if (segLen < 2 || segEnd > jpegBytes.size) {
                tailStart = cursor
                break
            }
            val segIdx = segments.size
            val payloadStart = markerPos + 3
            if (marker == 0xE0 && app0Index < 0 && segIdx == 0) {
                app0Index = segIdx
            } else if (marker == 0xE1 && existingXmpIndex < 0 && matchesPrefix(jpegBytes, payloadStart, segEnd, XMP_HEADER)) {
                existingXmpIndex = segIdx
            } else if (marker == 0xE2 && mpfIndex < 0 && matchesPrefix(jpegBytes, payloadStart, segEnd, MPF_HEADER)) {
                mpfIndex = segIdx
            }
            segments += JpegSegment(marker = marker, start = cursor, end = segEnd)
            cursor = segEnd
        }

        val standaloneXmpSegment = if (existingXmpIndex < 0) {
            buildXmpApp1Segment(fullXmpXml)
        } else {
            ByteArray(0)
        }
        val mergedXmpSegment = if (existingXmpIndex >= 0) {
            val seg = segments[existingXmpIndex]
            val payloadStart = findSegmentPayloadStart(jpegBytes, seg.start)
            val existingXmlBytesStart = payloadStart + XMP_HEADER.size
            val existingXml = if (existingXmlBytesStart < seg.end) {
                String(jpegBytes, existingXmlBytesStart, seg.end - existingXmlBytesStart, Charsets.UTF_8)
            } else {
                ""
            }
            val mergedXml = mergeXmpDescription(
                existingXml = existingXml,
                descriptionBlock = xmpDescriptionBlock,
                fallbackFullXmp = fullXmpXml,
                containerDirectoryItemXml = containerDirectoryItemXml,
                descriptionBlockWithoutDirectory = xmpDescriptionBlockWithoutDirectory,
            )
            buildXmpApp1Segment(mergedXml).takeIf { it.isNotEmpty() }
                ?: jpegBytes.copyOfRange(seg.start, seg.end)
        } else {
            ByteArray(0)
        }

        val insertAfterIdx = app0Index
        val out = ByteArrayOutputStream(jpegBytes.size + exifSegment.size + standaloneXmpSegment.size + mergedXmpSegment.size)
        out.write(0xFF)
        out.write(0xD8)

        fun writeInsertedSegments() {
            if (exifSegment.isNotEmpty()) {
                out.write(exifSegment)
            }
            if (standaloneXmpSegment.isNotEmpty()) {
                out.write(standaloneXmpSegment)
            }
        }

        if (insertAfterIdx < 0) {
            writeInsertedSegments()
        }

        var origMpfHeaderOffset = -1
        var newMpfHeaderOffset = -1

        for (i in segments.indices) {
            val seg = segments[i]
            if (i == existingXmpIndex) {
                out.write(mergedXmpSegment)
            } else {
                if (i == mpfIndex) {
                    val origPayloadStart = findSegmentPayloadStart(jpegBytes, seg.start)
                    origMpfHeaderOffset = origPayloadStart + MPF_HEADER.size
                    val segHeaderBytes = origPayloadStart - seg.start
                    newMpfHeaderOffset = out.size() + segHeaderBytes + MPF_HEADER.size
                }
                out.write(jpegBytes, seg.start, seg.end - seg.start)
            }
            if (i == insertAfterIdx) {
                writeInsertedSegments()
            }
        }

        if (tailStart < jpegBytes.size) {
            out.write(jpegBytes, tailStart, jpegBytes.size - tailStart)
        }

        val result = out.toByteArray()
        if (origMpfHeaderOffset >= 0 && newMpfHeaderOffset >= 0) {
            val totalPrimaryDelta = result.size - jpegBytes.size
            val mpfHeaderShift = newMpfHeaderOffset - origMpfHeaderOffset
            patchMpfOffsets(
                jpeg = result,
                mpHeaderOffset = newMpfHeaderOffset,
                totalPrimaryDelta = totalPrimaryDelta,
                secondaryOffsetDelta = totalPrimaryDelta - mpfHeaderShift,
            )
        }
        return result
    }

    /**
     * Merge [descriptionBlock] (`<rdf:Description ...>...</rdf:Description>`) into [existingXml]
     * right before `</rdf:RDF>`, preserving all existing `GContainer`, `Container`, and `hdrgm`
     * XML elements untouched. If [containerDirectoryItemXml] is provided and [existingXml] already
     * contains a `<Container:Directory><rdf:Seq>...</rdf:Seq></Container:Directory>`, the item is
     * appended inside that `<rdf:Seq>` and [descriptionBlockWithoutDirectory] is used.
     */
    internal fun mergeXmpDescription(
        existingXml: String,
        descriptionBlock: String,
        fallbackFullXmp: String,
        containerDirectoryItemXml: String? = null,
        descriptionBlockWithoutDirectory: String? = null,
    ): String {
        var workingXml = existingXml
        var mergedDirectoryItem = false
        if (!containerDirectoryItemXml.isNullOrBlank()) {
            val dirStart = workingXml.indexOf("<Container:Directory")
            if (dirStart >= 0) {
                val seqClose = workingXml.indexOf("</rdf:Seq>", startIndex = dirStart)
                val dirClose = workingXml.indexOf("</Container:Directory>", startIndex = dirStart)
                if (seqClose in (dirStart + 1) until dirClose) {
                    workingXml = buildString(workingXml.length + containerDirectoryItemXml.length + 4) {
                        append(workingXml, 0, seqClose)
                        if (seqClose > 0 && workingXml[seqClose - 1] != '\n') {
                            append('\n')
                        }
                        append(containerDirectoryItemXml)
                        if (!containerDirectoryItemXml.endsWith("\n")) {
                            append('\n')
                        }
                        append(workingXml, seqClose, workingXml.length)
                    }
                    mergedDirectoryItem = true
                }
            }
        }
        val rdfCloseIdx = workingXml.lastIndexOf("</rdf:RDF>")
        if (rdfCloseIdx < 0) {
            return fallbackFullXmp
        }
        val blockToInsert = if (mergedDirectoryItem && descriptionBlockWithoutDirectory != null) {
            descriptionBlockWithoutDirectory
        } else {
            descriptionBlock
        }
        return buildString(workingXml.length + blockToInsert.length + 4) {
            append(workingXml, 0, rdfCloseIdx)
            if (rdfCloseIdx > 0 && workingXml[rdfCloseIdx - 1] != '\n') {
                append('\n')
            }
            append(blockToInsert)
            if (!blockToInsert.endsWith("\n")) {
                append('\n')
            }
            append(workingXml, rdfCloseIdx, workingXml.length)
        }
    }

    private fun buildXmpApp1Segment(xmpXml: String): ByteArray {
        val payload = xmpXml.toByteArray(Charsets.UTF_8)
        val segLen = 2 + XMP_HEADER.size + payload.size
        if (segLen > 0xFFFF) return ByteArray(0)
        return ByteArray(2 + segLen).apply {
            this[0] = 0xFF.toByte()
            this[1] = 0xE1.toByte()
            this[2] = ((segLen ushr 8) and 0xFF).toByte()
            this[3] = (segLen and 0xFF).toByte()
            XMP_HEADER.copyInto(this, 4)
            payload.copyInto(this, 4 + XMP_HEADER.size)
        }
    }

    private fun findSegmentPayloadStart(bytes: ByteArray, segStart: Int): Int {
        var markerPos = segStart + 1
        while (markerPos < bytes.size && bytes[markerPos] == 0xFF.toByte()) {
            markerPos++
        }
        return markerPos + 3
    }

    private fun matchesPrefix(bytes: ByteArray, start: Int, end: Int, prefix: ByteArray): Boolean {
        if (start + prefix.size > end) return false
        for (i in prefix.indices) {
            if (bytes[start + i] != prefix[i]) return false
        }
        return true
    }

    /**
     * Parse the CIPA DC-007 MP Index IFD at [mpHeaderOffset] and adjust:
     * - Primary image entry (`index == 0`): `imageSize += totalPrimaryDelta`
     * - Secondary image entries (`index >= 1`, non-zero offset): `imageDataOffset += secondaryOffsetDelta`
     */
    private fun patchMpfOffsets(
        jpeg: ByteArray,
        mpHeaderOffset: Int,
        totalPrimaryDelta: Int,
        secondaryOffsetDelta: Int,
    ) {
        if (totalPrimaryDelta == 0 && secondaryOffsetDelta == 0) return
        if (mpHeaderOffset < 0 || mpHeaderOffset + 8 > jpeg.size) return

        val b0 = jpeg[mpHeaderOffset].toInt() and 0xFF
        val b1 = jpeg[mpHeaderOffset + 1].toInt() and 0xFF
        val littleEndian = when {
            b0 == 'I'.code && b1 == 'I'.code -> true
            b0 == 'M'.code && b1 == 'M'.code -> false
            else -> return
        }

        fun readU16(pos: Int): Int = if (littleEndian) {
            (jpeg[pos].toInt() and 0xFF) or ((jpeg[pos + 1].toInt() and 0xFF) shl 8)
        } else {
            ((jpeg[pos].toInt() and 0xFF) shl 8) or (jpeg[pos + 1].toInt() and 0xFF)
        }

        fun readU32(pos: Int): Long = if (littleEndian) {
            (jpeg[pos].toLong() and 0xFF) or
                ((jpeg[pos + 1].toLong() and 0xFF) shl 8) or
                ((jpeg[pos + 2].toLong() and 0xFF) shl 16) or
                ((jpeg[pos + 3].toLong() and 0xFF) shl 24)
        } else {
            ((jpeg[pos].toLong() and 0xFF) shl 24) or
                ((jpeg[pos + 1].toLong() and 0xFF) shl 16) or
                ((jpeg[pos + 2].toLong() and 0xFF) shl 8) or
                (jpeg[pos + 3].toLong() and 0xFF)
        }

        fun writeU32(pos: Int, value: Long) {
            if (littleEndian) {
                jpeg[pos] = (value and 0xFF).toByte()
                jpeg[pos + 1] = ((value ushr 8) and 0xFF).toByte()
                jpeg[pos + 2] = ((value ushr 16) and 0xFF).toByte()
                jpeg[pos + 3] = ((value ushr 24) and 0xFF).toByte()
            } else {
                jpeg[pos] = ((value ushr 24) and 0xFF).toByte()
                jpeg[pos + 1] = ((value ushr 16) and 0xFF).toByte()
                jpeg[pos + 2] = ((value ushr 8) and 0xFF).toByte()
                jpeg[pos + 3] = (value and 0xFF).toByte()
            }
        }

        if (readU16(mpHeaderOffset + 2) != 42) return
        val firstIfdOffset = readU32(mpHeaderOffset + 4)
        val ifdPosLong = mpHeaderOffset.toLong() + firstIfdOffset
        if (ifdPosLong < 0 || ifdPosLong + 2 > jpeg.size) return
        val ifdPos = ifdPosLong.toInt()
        val entryCount = readU16(ifdPos)
        if (ifdPos + 2 + (entryCount * 12) > jpeg.size) return

        for (i in 0 until entryCount) {
            val tagPos = ifdPos + 2 + (i * 12)
            val tag = readU16(tagPos)
            if (tag == TAG_MP_ENTRY) {
                val byteCount = readU32(tagPos + 4)
                val valueOffset = readU32(tagPos + 8)
                val tablePosLong = mpHeaderOffset.toLong() + valueOffset
                if (tablePosLong < 0 || byteCount < MP_ENTRY_SIZE_BYTES || tablePosLong + byteCount > jpeg.size) {
                    return
                }
                val numImages = (byteCount / MP_ENTRY_SIZE_BYTES).toInt()
                val tablePos = tablePosLong.toInt()
                for (imgIdx in 0 until numImages) {
                    val entryPos = tablePos + (imgIdx * MP_ENTRY_SIZE_BYTES)
                    if (imgIdx == 0) {
                        val origSize = readU32(entryPos + 4)
                        val newSize = (origSize + totalPrimaryDelta).coerceAtLeast(0L)
                        writeU32(entryPos + 4, newSize)
                    } else {
                        val origOffset = readU32(entryPos + 8)
                        if (origOffset > 0L) {
                            val newOffset = (origOffset + secondaryOffsetDelta).coerceAtLeast(0L)
                            writeU32(entryPos + 8, newOffset)
                        }
                    }
                }
                return
            }
        }
    }
}
