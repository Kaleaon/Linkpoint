package app.linkpoint.core.image

import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Configuration for [J2kEncoder].
 *
 * Second Life limits uploaded textures to 1024×1024 pixels and expects power-of-two dimensions.
 */
data class J2kEncodeOptions(
    val maxDimension: Int = J2kEncoder.SL_MAX_TEXTURE_DIMENSION,
    val resizeToPowerOfTwo: Boolean = true,
) {
    init {
        require(maxDimension in 4..J2kEncoder.SL_MAX_TEXTURE_DIMENSION) {
            "maxDimension ($maxDimension) must be between 4 and ${J2kEncoder.SL_MAX_TEXTURE_DIMENSION}"
        }
    }
}

/** Result of encoding an image to a JPEG 2000 (`.j2c`) codestream. */
data class J2kEncodeResult(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val components: Int,
    val resized: Boolean,
    val hasAlpha: Boolean,
)

/**
 * Pure-Kotlin ISO 15444-1 reversible 5/3 JPEG 2000 codestream encoder for Second Life / OpenSim
 * texture uploads.
 *
 * Produces a single-tile, single-layer, LRCP reversible 5/3 codestream (with Reversible Component
 * Transform for 3- and 4-component images) that round-trips losslessly through [J2kDecoder.decode]
 * and conforms to the grid's texture upload expectations.
 */
object J2kEncoder {
    const val SL_MAX_TEXTURE_DIMENSION = 1024
    private const val MIN_POT_DIMENSION = 4
    private const val CODE_BLOCK_LOG2 = 6 // 64x64 code-blocks
    private const val GUARD_BITS = 2
    private const val MAX_DWT_LEVELS = 5

    /**
     * Encode interleaved 8-bit [pixels] (`1 = grey`, `2 = grey+alpha`, `3 = RGB`, `4 = RGBA`,
     * top row first) into a raw ISO 15444-1 `.j2c` codestream with optional power-of-two resize.
     */
    fun encode(
        width: Int,
        height: Int,
        components: Int,
        pixels: ByteArray,
        options: J2kEncodeOptions = J2kEncodeOptions(),
    ): J2kEncodeResult {
        require(width > 0 && height > 0) { "Image dimensions must be positive (${width}x$height)" }
        require(components in 1..4) { "Unsupported component count: $components (expected 1..4)" }
        require(pixels.size >= width * height * components) {
            "Pixel buffer too small: ${pixels.size} < ${width * height * components}"
        }

        val maxDim = options.maxDimension.coerceAtMost(SL_MAX_TEXTURE_DIMENSION)
        val (targetW, targetH) = computeTargetDimensions(width, height, maxDim, options.resizeToPowerOfTwo)
        val resized = targetW != width || targetH != height
        val src = if (resized) {
            resizeBilinear(pixels, width, height, targetW, targetH, components)
        } else {
            pixels
        }

        val hasAlpha = (components == 2 || components == 4) && hasNonOpaqueAlpha(src, targetW * targetH, components)
        val encodedBytes = encodeCodestream(src, targetW, targetH, components)
        return J2kEncodeResult(
            bytes = encodedBytes,
            width = targetW,
            height = targetH,
            components = components,
            resized = resized,
            hasAlpha = hasAlpha,
        )
    }

    /** Compute power-of-two (or clamped) target dimensions within Second Life's 1024 px limit. */
    fun computeTargetDimensions(
        width: Int,
        height: Int,
        maxDimension: Int = SL_MAX_TEXTURE_DIMENSION,
        resizeToPowerOfTwo: Boolean = true,
    ): Pair<Int, Int> {
        val clampedMax = maxDimension.coerceIn(MIN_POT_DIMENSION, SL_MAX_TEXTURE_DIMENSION)
        if (!resizeToPowerOfTwo) {
            var w = width.coerceAtLeast(1)
            var h = height.coerceAtLeast(1)
            if (w > clampedMax || h > clampedMax) {
                val scale = clampedMax.toDouble() / max(w, h).toDouble()
                w = (w * scale).toInt().coerceIn(1, clampedMax)
                h = (h * scale).toInt().coerceIn(1, clampedMax)
            }
            return w to h
        }
        return nearestPowerOfTwoClamped(width, clampedMax) to nearestPowerOfTwoClamped(height, clampedMax)
    }

    private fun nearestPowerOfTwoClamped(v: Int, maxDim: Int): Int {
        val clamped = v.coerceIn(MIN_POT_DIMENSION, maxDim)
        var lo = MIN_POT_DIMENSION
        while ((lo shl 1) <= clamped && (lo shl 1) <= maxDim) {
            lo = lo shl 1
        }
        val hi = (lo shl 1).coerceAtMost(maxDim)
        return if (hi == lo || clamped - lo <= hi - clamped) lo else hi
    }

    private fun hasNonOpaqueAlpha(pixels: ByteArray, pixelCount: Int, components: Int): Boolean {
        val alphaIdx = components - 1
        for (i in 0 until pixelCount) {
            if ((pixels[i * components + alphaIdx].toInt() and 0xFF) < 255) return true
        }
        return false
    }

    private fun resizeBilinear(
        src: ByteArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int,
        components: Int,
    ): ByteArray {
        val dst = ByteArray(dstW * dstH * components)
        val scaleX = if (dstW > 1) (srcW - 1).toFloat() / (dstW - 1).toFloat() else 0f
        val scaleY = if (dstH > 1) (srcH - 1).toFloat() / (dstH - 1).toFloat() else 0f
        for (y in 0 until dstH) {
            val fy = y * scaleY
            val y0 = fy.toInt().coerceIn(0, srcH - 1)
            val y1 = (y0 + 1).coerceAtMost(srcH - 1)
            val wy = fy - y0
            val wy0 = 1f - wy
            for (x in 0 until dstW) {
                val fx = x * scaleX
                val x0 = fx.toInt().coerceIn(0, srcW - 1)
                val x1 = (x0 + 1).coerceAtMost(srcW - 1)
                val wx = fx - x0
                val wx0 = 1f - wx

                val i00 = (y0 * srcW + x0) * components
                val i10 = (y0 * srcW + x1) * components
                val i01 = (y1 * srcW + x0) * components
                val i11 = (y1 * srcW + x1) * components
                val outOff = (y * dstW + x) * components

                for (c in 0 until components) {
                    val v00 = src[i00 + c].toInt() and 0xFF
                    val v10 = src[i10 + c].toInt() and 0xFF
                    val v01 = src[i01 + c].toInt() and 0xFF
                    val v11 = src[i11 + c].toInt() and 0xFF
                    val top = v00 * wx0 + v10 * wx
                    val bot = v01 * wx0 + v11 * wx
                    dst[outOff + c] = (top * wy0 + bot * wy + 0.5f).toInt().coerceIn(0, 255).toByte()
                }
            }
        }
        return dst
    }

    /**
     * Encodes interleaved 8-bit unsigned samples ([components] in `1..4`, top row first) into a
     * lossless reversible 5/3 JPEG 2000 codestream.
     */
    fun encodeCodestream(
        pixels: ByteArray,
        width: Int,
        height: Int,
        components: Int,
        levels: Int = defaultLevels(width, height),
    ): ByteArray {
        require(width > 0 && height > 0) { "Invalid dimensions: $width x $height" }
        require(components in 1..4) { "Unsupported component count: $components" }
        require(pixels.size >= width * height * components) {
            "Pixel buffer too small: ${pixels.size} < ${width * height * components}"
        }
        val dwtLevels = levels.coerceIn(0, maxLevelsFor(width, height))
        val useMct = components >= 3
        val n = width * height

        // 1. De-interleave + DC level shift (-128) + optional forward RCT (ISO 15444-1 Annex G.2).
        val planes = Array(components) { IntArray(n) }
        if (useMct) {
            val p0 = planes[0]
            val p1 = planes[1]
            val p2 = planes[2]
            val p3 = if (components == 4) planes[3] else null
            var src = 0
            for (i in 0 until n) {
                val r = (pixels[src].toInt() and 0xFF) - 128
                val g = (pixels[src + 1].toInt() and 0xFF) - 128
                val b = (pixels[src + 2].toInt() and 0xFF) - 128
                p0[i] = (r + 2 * g + b) shr 2
                p1[i] = b - g
                p2[i] = r - g
                if (p3 != null) {
                    p3[i] = (pixels[src + 3].toInt() and 0xFF) - 128
                }
                src += components
            }
        } else {
            for (c in 0 until components) {
                val plane = planes[c]
                var src = c
                for (i in 0 until n) {
                    plane[i] = (pixels[src].toInt() and 0xFF) - 128
                    src += components
                }
            }
        }

        // 2. Forward 5/3 reversible DWT per component, extracting subbands in resolution order.
        val numSubbands = 1 + 3 * dwtLevels
        val compSubbands =
            Array(components) { c ->
                forwardDwt2d(planes[c], width, height, dwtLevels)
            }

        // 3. Determine QCD exponent (epsilon) per subband across all components so no coefficient overflows.
        val epsilons = IntArray(numSubbands)
        val bandNumbps = IntArray(numSubbands)
        for (b in 0 until numSubbands) {
            val orient = if (b == 0) 0 else ((b - 1) % 3) + 1
            val gain =
                when (orient) {
                    0 -> 0
                    3 -> 2
                    else -> 1
                }
            var maxMag = 0
            for (c in 0 until components) {
                val data = compSubbands[c][b].data
                for (v in data) {
                    val m = abs(v)
                    if (m > maxMag) maxMag = m
                }
            }
            val neededBits = if (maxMag == 0) 1 else 32 - maxMag.countLeadingZeroBits()
            val eps = max(8 + gain, neededBits - GUARD_BITS + 1).coerceIn(1, 31)
            epsilons[b] = eps
            bandNumbps[b] = GUARD_BITS + eps - 1
        }

        // 4. Tier-1 encode every code-block in each component & subband.
        val blockEncoder = BlockEncoder()
        val encodedBands =
            Array(components) { c ->
                Array(numSubbands) { b ->
                    val sb = compSubbands[c][b]
                    encodeSubbandBlocks(sb, bandNumbps[b], blockEncoder)
                }
            }

        // 5. Tier-2: serialize LRCP packets (layer 0, r = 0..dwtLevels, c = 0 until components).
        val tileBody = ByteArrayOutputStream()
        for (r in 0..dwtLevels) {
            val bandIndices =
                if (r ==
                    0
                ) {
                    intArrayOf(0)
                } else {
                    intArrayOf(1 + (r - 1) * 3, 2 + (r - 1) * 3, 3 + (r - 1) * 3)
                }
            for (c in 0 until components) {
                writePacket(tileBody, encodedBands[c], bandIndices)
            }
        }
        val tileBodyBytes = tileBody.toByteArray()

        // 6. Assemble ISO 15444-1 codestream markers: SOC, SIZ, COD, QCD, SOT, SOD, tile body, EOC.
        val out = ByteArrayOutputStream(256 + tileBodyBytes.size)

        fun u8(v: Int) = out.write(v and 0xFF)

        fun u16(v: Int) {
            u8(v ushr 8)
            u8(v)
        }

        fun u32(v: Int) {
            u16(v ushr 16)
            u16(v)
        }

        // SOC
        u16(0xFF4F)

        // SIZ
        u16(0xFF51)
        u16(38 + 3 * components)
        u16(0) // Rsiz
        u32(width)
        u32(height)
        u32(0) // XOsiz
        u32(0) // YOsiz
        u32(width) // XTsiz
        u32(height) // YTsiz
        u32(0) // XTOsiz
        u32(0) // YTOsiz
        u16(components)
        repeat(components) {
            u8(7) // 8-bit unsigned
            u8(1) // XRsiz
            u8(1) // YRsiz
        }

        // COD
        u16(0xFF52)
        u16(12)
        u8(0) // Scod: default precincts, no SOP/EPH
        u8(0) // SGcod progression: LRCP
        u16(1) // layers = 1
        u8(if (useMct) 1 else 0) // MCT
        u8(dwtLevels)
        u8(CODE_BLOCK_LOG2 - 2) // xcb - 2
        u8(CODE_BLOCK_LOG2 - 2) // ycb - 2
        u8(0) // code-block style = 0
        u8(1) // transformation = 5/3 reversible

        // QCD (reversible: style = 0, 1 byte per subband)
        u16(0xFF5C)
        u16(3 + numSubbands)
        u8(GUARD_BITS shl 5)
        for (b in 0 until numSubbands) {
            u8(epsilons[b] shl 3)
        }

        // SOT + SOD + tile-part body
        val psot = 12 + 2 + tileBodyBytes.size
        u16(0xFF90)
        u16(10)
        u16(0) // tile index 0
        u32(psot)
        u8(0) // TPsot
        u8(1) // TNsot
        u16(0xFF93) // SOD
        out.write(tileBodyBytes)

        // EOC
        u16(0xFFD9)
        return out.toByteArray()
    }

    private fun maxLevelsFor(
        width: Int,
        height: Int,
    ): Int {
        val m = min(width, height)
        if (m < 2) return 0
        return min(MAX_DWT_LEVELS, 31 - m.countLeadingZeroBits())
    }

    private fun defaultLevels(
        width: Int,
        height: Int,
    ): Int = maxLevelsFor(width, height)

    // ---- Forward 5/3 reversible DWT (Annex F.3.8) -----------------------------------------------

    private class SubbandData(
        val orient: Int,
        val width: Int,
        val height: Int,
        val data: IntArray,
    )

    private fun mirror(
        i: Int,
        n: Int,
    ): Int {
        if (n <= 1) return 0
        val period = 2 * (n - 1)
        var m = i.mod(period)
        if (m >= n) m = period - m
        return m
    }

    private fun forward1d53(
        src: IntArray,
        n: Int,
        low: IntArray,
        high: IntArray,
    ) {
        if (n == 1) {
            low[0] = src[0]
            return
        }
        val nLow = (n + 1) ushr 1
        val nHigh = n ushr 1
        // Step 1: predict odd samples
        for (k in 0 until nHigh) {
            val left = src[2 * k]
            val right = src[mirror(2 * k + 2, n)]
            high[k] = src[2 * k + 1] - ((left + right) shr 1)
        }
        // Step 2: update even samples
        for (k in 0 until nLow) {
            val hLeft = if (k == 0) high[0] else high[k - 1]
            val hRight = if (k < nHigh) high[k] else high[nHigh - 1]
            low[k] = src[2 * k] + ((hLeft + hRight + 2) shr 2)
        }
    }

    private fun forwardDwt2d(
        plane: IntArray,
        width: Int,
        height: Int,
        levels: Int,
    ): Array<SubbandData> {
        val numSubbands = 1 + 3 * levels
        val out = arrayOfNulls<SubbandData>(numSubbands)
        var cur = plane
        var curW = width
        var curH = height

        val rowIn = IntArray(max(width, height))
        val rowLow = IntArray((max(width, height) + 1) ushr 1)
        val rowHigh = IntArray(max(width, height) ushr 1)

        for (lvl in levels downTo 1) {
            val lowW = (curW + 1) ushr 1
            val highW = curW ushr 1
            val lowH = (curH + 1) ushr 1
            val highH = curH ushr 1

            // Vertical pass first (exact inverse of J2kDecoder.synthesise which runs horizontal then vertical)
            val vLow = IntArray(curW * lowH)
            val vHigh = IntArray(curW * highH)
            for (x in 0 until curW) {
                for (y in 0 until curH) rowIn[y] = cur[y * curW + x]
                forward1d53(rowIn, curH, rowLow, rowHigh)
                for (y in 0 until lowH) vLow[y * curW + x] = rowLow[y]
                for (y in 0 until highH) vHigh[y * curW + x] = rowHigh[y]
            }

            // Horizontal pass on vLow -> LL and HL (orient 1)
            val ll = IntArray(lowW * lowH)
            val hl = IntArray(highW * lowH)
            for (y in 0 until lowH) {
                vLow.copyInto(rowIn, destinationOffset = 0, startIndex = y * curW, endIndex = y * curW + curW)
                forward1d53(rowIn, curW, rowLow, rowHigh)
                rowLow.copyInto(ll, destinationOffset = y * lowW, startIndex = 0, endIndex = lowW)
                if (highW > 0) rowHigh.copyInto(hl, destinationOffset = y * highW, startIndex = 0, endIndex = highW)
            }

            // Horizontal pass on vHigh -> LH (orient 2) and HH (orient 3)
            val lh = IntArray(lowW * highH)
            val hh = IntArray(highW * highH)
            for (y in 0 until highH) {
                vHigh.copyInto(rowIn, destinationOffset = 0, startIndex = y * curW, endIndex = y * curW + curW)
                forward1d53(rowIn, curW, rowLow, rowHigh)
                rowLow.copyInto(lh, destinationOffset = y * lowW, startIndex = 0, endIndex = lowW)
                if (highW > 0) rowHigh.copyInto(hh, destinationOffset = y * highW, startIndex = 0, endIndex = highW)
            }

            // Resolution index r = lvl (finest detail at r = levels, coarsest detail at r = 1)
            val base = 1 + (lvl - 1) * 3
            out[base] = SubbandData(orient = 1, width = highW, height = lowH, data = hl)
            out[base + 1] = SubbandData(orient = 2, width = lowW, height = highH, data = lh)
            out[base + 2] = SubbandData(orient = 3, width = highW, height = highH, data = hh)

            cur = ll
            curW = lowW
            curH = lowH
        }
        out[0] = SubbandData(orient = 0, width = curW, height = curH, data = cur)
        return Array(numSubbands) { out[it]!! }
    }

    // ---- Code-block partitioning & Tier-1 EBCOT encoding ----------------------------------------

    private class EncodedBlock(
        val included: Boolean,
        val zeroBitPlanes: Int,
        val numPasses: Int,
        val bytes: ByteArray,
    )

    private class EncodedSubband(
        val ncx: Int,
        val ncy: Int,
        val blocks: Array<EncodedBlock>,
    )

    private fun encodeSubbandBlocks(
        sb: SubbandData,
        numbps: Int,
        encoder: BlockEncoder,
    ): EncodedSubband {
        if (sb.width <= 0 || sb.height <= 0) {
            return EncodedSubband(0, 0, emptyArray())
        }
        val cbSize = 1 shl CODE_BLOCK_LOG2
        val ncx = (sb.width + cbSize - 1) ushr CODE_BLOCK_LOG2
        val ncy = (sb.height + cbSize - 1) ushr CODE_BLOCK_LOG2
        val blocks =
            Array(ncx * ncy) { idx ->
                val cx = idx % ncx
                val cy = idx / ncx
                val x0 = cx shl CODE_BLOCK_LOG2
                val y0 = cy shl CODE_BLOCK_LOG2
                val bw = min(cbSize, sb.width - x0)
                val bh = min(cbSize, sb.height - y0)
                encoder.encodeBlock(sb.data, sb.width, x0, y0, bw, bh, sb.orient, numbps)
            }
        return EncodedSubband(ncx, ncy, blocks)
    }

    // ---- Tier-2 Packet Header & Tag Tree Encoding (Annex B.10) ----------------------------------

    private class TagTreeEncoder(
        w: Int,
        h: Int,
    ) {
        private class Node(
            var parent: Node? = null,
        ) {
            var value = Int.MAX_VALUE
            var low = 0
            var known = false
        }

        private val leaves: Array<Node>
        private val width = w

        init {
            val levels = ArrayList<Array<Node>>()
            var lw = w
            var lh = h
            while (true) {
                levels += Array(lw * lh) { Node() }
                if (lw <= 1 && lh <= 1) break
                lw = (lw + 1) / 2
                lh = (lh + 1) / 2
            }
            for (l in 0 until levels.size - 1) {
                val cw = (w + (1 shl l) - 1) / (1 shl l)
                val pw = (w + (1 shl (l + 1)) - 1) / (1 shl (l + 1))
                for ((n, node) in levels[l].withIndex()) {
                    node.parent = levels[l + 1][(n / cw / 2) * pw + (n % cw) / 2]
                }
            }
            leaves = levels[0]
        }

        fun setValue(
            x: Int,
            y: Int,
            v: Int,
        ) {
            var node: Node? = leaves[y * width + x]
            while (node != null) {
                if (v < node.value) node.value = v
                node = node.parent
            }
        }

        fun encode(
            x: Int,
            y: Int,
            threshold: Int,
            out: PacketBitWriter,
        ) {
            val stack = ArrayList<Node>()
            var node: Node? = leaves[y * width + x]
            while (node?.parent != null) {
                stack += node
                node = node.parent
            }
            var low = 0
            var cur = node!!
            while (true) {
                if (low > cur.low) cur.low = low else low = cur.low
                while (low < threshold && !cur.known) {
                    if (low == cur.value) {
                        out.bit(1)
                        cur.known = true
                    } else {
                        out.bit(0)
                        low++
                    }
                }
                cur.low = low
                if (stack.isEmpty()) break
                cur = stack.removeAt(stack.size - 1)
            }
        }
    }

    /** Packet-header bit writer with the 0xFF bit-stuffing rule (Annex B.10.1). */
    private class PacketBitWriter {
        private val out = ByteArrayOutputStream()
        private var buf = 0
        private var count = 0
        private var prevFF = false

        fun bit(b: Int) {
            val capacity = if (prevFF) 7 else 8
            buf = (buf shl 1) or (b and 1)
            count++
            if (count == capacity) {
                flushByte()
            }
        }

        fun bits(
            value: Int,
            n: Int,
        ) {
            for (i in n - 1 downTo 0) {
                bit((value ushr i) and 1)
            }
        }

        private fun flushByte() {
            val byteVal = buf and 0xFF
            out.write(byteVal)
            prevFF = byteVal == 0xFF
            buf = 0
            count = 0
        }

        fun finish(): ByteArray {
            if (count > 0) {
                val capacity = if (prevFF) 7 else 8
                buf = buf shl (capacity - count)
                flushByte()
            }
            if (prevFF) {
                out.write(0)
                prevFF = false
            }
            return out.toByteArray()
        }
    }

    private fun writePasses(
        bw: PacketBitWriter,
        passes: Int,
    ) {
        when {
            passes == 1 -> {
                bw.bit(0)
            }

            passes == 2 -> {
                bw.bit(1)
                bw.bit(0)
            }

            passes in 3..5 -> {
                bw.bits(0b11, 2)
                bw.bits(passes - 3, 2)
            }

            passes in 6..36 -> {
                bw.bits(0b1111, 4)
                bw.bits(passes - 6, 5)
            }

            else -> {
                bw.bits(0b1111_11111, 9)
                bw.bits(passes - 37, 7)
            }
        }
    }

    private fun writePacket(
        out: ByteArrayOutputStream,
        bands: Array<EncodedSubband>,
        bandIndices: IntArray,
    ) {
        var anyIncluded = false
        for (bi in bandIndices) {
            if (bands[bi].blocks.any { it.included }) {
                anyIncluded = true
                break
            }
        }
        val bw = PacketBitWriter()
        if (!anyIncluded) {
            bw.bit(0)
            out.write(bw.finish())
            return
        }
        bw.bit(1)
        val bodies = ArrayList<ByteArray>()
        for (bi in bandIndices) {
            val esb = bands[bi]
            if (esb.blocks.isEmpty()) continue
            val incTree = TagTreeEncoder(esb.ncx, esb.ncy)
            val zbpTree = TagTreeEncoder(esb.ncx, esb.ncy)
            for (cy in 0 until esb.ncy) {
                for (cx in 0 until esb.ncx) {
                    val cb = esb.blocks[cy * esb.ncx + cx]
                    incTree.setValue(cx, cy, if (cb.included) 0 else 1)
                    if (cb.included) zbpTree.setValue(cx, cy, cb.zeroBitPlanes)
                }
            }
            for (cy in 0 until esb.ncy) {
                for (cx in 0 until esb.ncx) {
                    val cb = esb.blocks[cy * esb.ncx + cx]
                    incTree.encode(cx, cy, threshold = 1, out = bw)
                    if (!cb.included) continue
                    zbpTree.encode(cx, cy, threshold = cb.zeroBitPlanes + 1, out = bw)
                    writePasses(bw, cb.numPasses)
                    val len = cb.bytes.size
                    val log2Passes = 31 - cb.numPasses.countLeadingZeroBits()
                    val neededLenBits = if (len == 0) 1 else (32 - len.countLeadingZeroBits())
                    val lblock = max(3, neededLenBits - log2Passes)
                    repeat(lblock - 3) { bw.bit(1) }
                    bw.bit(0)
                    bw.bits(len, lblock + log2Passes)
                    bodies += cb.bytes
                }
            }
        }
        out.write(bw.finish())
        for (b in bodies) out.write(b)
    }

    // ---- Annex C.2 MQ Arithmetic Encoder --------------------------------------------------------

    private class MqEncoder {
        private var buf = ByteArray(1024)
        private var bp = -1
        private var a = 0x8000
        private var c = 0
        private var ct = 12

        fun reset() {
            bp = -1
            a = 0x8000
            c = 0
            ct = 12
        }

        private fun ensureCapacity(index: Int) {
            if (index >= buf.size) {
                buf = buf.copyOf(buf.size * 2)
            }
        }

        private fun byteOut() {
            if (bp >= 0 && (buf[bp].toInt() and 0xFF) == 0xFF) {
                bp++
                ensureCapacity(bp)
                buf[bp] = (c ushr 20).toByte()
                c = c and 0xFFFFF
                ct = 7
            } else {
                if ((c and 0x8000000) != 0) {
                    if (bp >= 0) {
                        buf[bp] = ((buf[bp].toInt() and 0xFF) + 1).toByte()
                    }
                    if (bp >= 0 && (buf[bp].toInt() and 0xFF) == 0xFF) {
                        c = c and 0x7FFFFFF
                        bp++
                        ensureCapacity(bp)
                        buf[bp] = (c ushr 20).toByte()
                        c = c and 0xFFFFF
                        ct = 7
                        return
                    }
                }
                bp++
                ensureCapacity(bp)
                buf[bp] = (c ushr 19).toByte()
                c = c and 0x7FFFF
                ct = 8
            }
        }

        private fun renorm() {
            do {
                a = a shl 1
                c = c shl 1
                ct--
                if (ct == 0) byteOut()
            } while ((a and 0x8000) == 0)
        }

        fun encode(
            contexts: ByteArray,
            pos: Int,
            bit: Int,
        ) {
            var idx = (contexts[pos].toInt() and 0xFF) shr 1
            var mps = contexts[pos].toInt() and 1
            val qe = QE[idx]
            a -= qe
            if (bit == mps) {
                if ((a and 0x8000) == 0) {
                    if (a < qe) a = qe else c += qe
                    idx = NMPS[idx]
                    renorm()
                } else {
                    c += qe
                    return
                }
            } else {
                if (a < qe) c += qe else a = qe
                if (SWITCH[idx] == 1) mps = mps xor 1
                idx = NLPS[idx]
                renorm()
            }
            contexts[pos] = ((idx shl 1) or mps).toByte()
        }

        fun finish(): ByteArray {
            val tempC = c + a
            c = c or 0xFFFF
            if (c >= tempC) c -= 0x8000
            c = c shl ct
            byteOut()
            c = c shl ct
            byteOut()
            if (bp >= 0 && (buf[bp].toInt() and 0xFF) != 0xFF) bp++
            var len = bp.coerceAtLeast(0)
            while (len > 0 && (buf[len - 1].toInt() and 0xFF) == 0xFF) len--
            return buf.copyOf(len)
        }

        private companion object {
            val QE =
                intArrayOf(
                    0x5601,
                    0x3401,
                    0x1801,
                    0x0ac1,
                    0x0521,
                    0x0221,
                    0x5601,
                    0x5401,
                    0x4801,
                    0x3801,
                    0x3001,
                    0x2401,
                    0x1c01,
                    0x1601,
                    0x5601,
                    0x5401,
                    0x5101,
                    0x4801,
                    0x3801,
                    0x3401,
                    0x3001,
                    0x2801,
                    0x2401,
                    0x2201,
                    0x1c01,
                    0x1801,
                    0x1601,
                    0x1401,
                    0x1201,
                    0x1101,
                    0x0ac1,
                    0x09c1,
                    0x08a1,
                    0x0521,
                    0x0441,
                    0x02a1,
                    0x0221,
                    0x0141,
                    0x0111,
                    0x0085,
                    0x0049,
                    0x0025,
                    0x0015,
                    0x0009,
                    0x0005,
                    0x0001,
                    0x5601,
                )
            val NMPS =
                intArrayOf(
                    1,
                    2,
                    3,
                    4,
                    5,
                    38,
                    7,
                    8,
                    9,
                    10,
                    11,
                    12,
                    13,
                    29,
                    15,
                    16,
                    17,
                    18,
                    19,
                    20,
                    21,
                    22,
                    23,
                    24,
                    25,
                    26,
                    27,
                    28,
                    29,
                    30,
                    31,
                    32,
                    33,
                    34,
                    35,
                    36,
                    37,
                    38,
                    39,
                    40,
                    41,
                    42,
                    43,
                    44,
                    45,
                    45,
                    46,
                )
            val NLPS =
                intArrayOf(
                    1,
                    6,
                    9,
                    12,
                    29,
                    33,
                    6,
                    14,
                    14,
                    14,
                    17,
                    18,
                    20,
                    21,
                    14,
                    14,
                    15,
                    16,
                    17,
                    18,
                    19,
                    19,
                    20,
                    21,
                    22,
                    23,
                    24,
                    25,
                    26,
                    27,
                    28,
                    29,
                    30,
                    31,
                    32,
                    33,
                    34,
                    35,
                    36,
                    37,
                    38,
                    39,
                    40,
                    41,
                    42,
                    43,
                    46,
                )
            val SWITCH =
                intArrayOf(
                    1,
                    0,
                    0,
                    0,
                    0,
                    0,
                    1,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    1,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                )
        }
    }

    // ---- Annex D Bit-Plane Code-Block Encoder ---------------------------------------------------

    private class BlockEncoder {
        private val mq = MqEncoder()
        private val ctx = ByteArray(19)
        private var st = ByteArray(0)
        private var mag = IntArray(0)
        private var neg = BooleanArray(0)
        private var w = 0
        private var h = 0
        private var stride = 0
        private var orient = 0

        private fun at(
            x: Int,
            y: Int,
        ) = (y + 1) * stride + x + 1

        private fun sig(i: Int) = st[i].toInt() and SIG

        private fun zcContext(i: Int): Int {
            val hh = sig(i - 1) + sig(i + 1)
            val vv = sig(i - stride) + sig(i + stride)
            val dd = sig(i - stride - 1) + sig(i - stride + 1) + sig(i + stride - 1) + sig(i + stride + 1)
            var hx = hh
            var vx = vv
            if (orient == 1) {
                hx = vv
                vx = hh
            }
            if (orient == 3) {
                val hv = hh + vv
                return when {
                    dd >= 3 -> {
                        8
                    }

                    dd == 2 -> {
                        if (hv >= 1) 7 else 6
                    }

                    dd == 1 -> {
                        if (hv >= 2) {
                            5
                        } else if (hv == 1) {
                            4
                        } else {
                            3
                        }
                    }

                    else -> {
                        if (hv >= 2) 2 else hv
                    }
                }
            }
            return when {
                hx == 2 -> {
                    8
                }

                hx == 1 -> {
                    if (vx >= 1) {
                        7
                    } else if (dd >= 1) {
                        6
                    } else {
                        5
                    }
                }

                else -> {
                    if (vx == 2) {
                        4
                    } else if (vx == 1) {
                        3
                    } else if (dd >= 2) {
                        2
                    } else {
                        dd
                    }
                }
            }
        }

        private fun zcContextAny(i: Int): Boolean = (
            sig(i - 1) + sig(i + 1) + sig(i - stride) + sig(i - stride - 1) + sig(i - stride + 1) +
                sig(i + stride) + sig(i + stride - 1) + sig(i + stride + 1)
            ) != 0

        private fun signContribution(
            a: Int,
            aNeg: Boolean,
            b: Int,
            bNeg: Boolean,
        ): Int {
            val x = (if (a != 0) (if (aNeg) -1 else 1) else 0) + (if (b != 0) (if (bNeg) -1 else 1) else 0)
            return x.coerceIn(-1, 1)
        }

        private fun encodeSign(
            i: Int,
            isNeg: Boolean,
        ) {
            val l = st[i - 1].toInt()
            val r = st[i + 1].toInt()
            val n = st[i - stride].toInt()
            val s = st[i + stride].toInt()
            val hc = signContribution(l and SIG, l and NEG != 0, r and SIG, r and NEG != 0)
            val vc = signContribution(n and SIG, n and NEG != 0, s and SIG, s and NEG != 0)
            val packed = SIGN_LUT[(hc + 1) * 3 + (vc + 1)]
            val sym = (if (isNeg) 1 else 0) xor (packed and 1)
            mq.encode(ctx, packed shr 1, sym)
        }

        private fun markSignificant(
            i: Int,
            isNeg: Boolean,
        ) {
            st[i] = (st[i].toInt() or SIG or (if (isNeg) NEG else 0)).toByte()
        }

        fun encodeBlock(
            subband: IntArray,
            subbandStride: Int,
            x0: Int,
            y0: Int,
            bw: Int,
            bh: Int,
            orient: Int,
            numbps: Int,
        ): EncodedBlock {
            this.w = bw
            this.h = bh
            this.orient = orient
            this.stride = bw + 2
            val count = bw * bh
            val stLen = (bw + 2) * (bh + 2)
            if (st.size < stLen) st = ByteArray(stLen) else st.fill(0, 0, stLen)
            if (mag.size < count) mag = IntArray(count)
            if (neg.size < count) neg = BooleanArray(count)

            var maxMag = 0
            for (y in 0 until bh) {
                val srcRow = (y0 + y) * subbandStride + x0
                val dstRow = y * bw
                for (x in 0 until bw) {
                    val v = subband[srcRow + x]
                    val m = abs(v)
                    mag[dstRow + x] = m
                    neg[dstRow + x] = v < 0
                    if (m > maxMag) maxMag = m
                }
            }
            if (maxMag == 0) {
                return EncodedBlock(included = false, zeroBitPlanes = 0, numPasses = 0, bytes = EMPTY)
            }

            val activePlanes = 32 - maxMag.countLeadingZeroBits()
            val zeroBitPlanes = (numbps - activePlanes).coerceAtLeast(0)
            val numPasses = 1 + 3 * (activePlanes - 1)

            ctx.fill(0)
            ctx[0] = (4 shl 1).toByte()
            ctx[17] = (46 shl 1).toByte()
            ctx[18] = (3 shl 1).toByte()
            mq.reset()

            // First active bit-plane: cleanup pass only
            cleanupPass(activePlanes - 1, stLen)

            // Remaining bit-planes: significance propagation, magnitude refinement, cleanup
            for (bp in (activePlanes - 2) downTo 0) {
                significancePropagationPass(bp)
                magnitudeRefinementPass(bp)
                cleanupPass(bp, stLen)
            }

            return EncodedBlock(
                included = true,
                zeroBitPlanes = zeroBitPlanes,
                numPasses = numPasses,
                bytes = mq.finish(),
            )
        }

        private fun significancePropagationPass(bp: Int) {
            val mask = 1 shl bp
            for (y0 in 0 until h step 4) {
                val yEnd = min(y0 + 4, h)
                for (x in 0 until w) {
                    for (y in y0 until yEnd) {
                        val i = at(x, y)
                        if (sig(i) != 0) continue
                        val zc = zcContext(i)
                        if (zc == 0) continue
                        val idx = y * w + x
                        val bit = if ((mag[idx] and mask) != 0) 1 else 0
                        mq.encode(ctx, zc, bit)
                        if (bit != 0) {
                            encodeSign(i, neg[idx])
                            markSignificant(i, neg[idx])
                        }
                        st[i] = (st[i].toInt() or VISITED).toByte()
                    }
                }
            }
        }

        private fun magnitudeRefinementPass(bp: Int) {
            val mask = 1 shl bp
            for (y0 in 0 until h step 4) {
                val yEnd = min(y0 + 4, h)
                for (x in 0 until w) {
                    for (y in y0 until yEnd) {
                        val i = at(x, y)
                        val s = st[i].toInt()
                        if ((s and SIG) == 0 || (s and VISITED) != 0) continue
                        val context =
                            if ((s and REFINED) != 0) {
                                16
                            } else if (zcContextAny(i)) {
                                15
                            } else {
                                14
                            }
                        val bit = if ((mag[y * w + x] and mask) != 0) 1 else 0
                        mq.encode(ctx, context, bit)
                        st[i] = (s or REFINED).toByte()
                    }
                }
            }
        }

        private fun cleanupPass(
            bp: Int,
            stLen: Int,
        ) {
            val mask = 1 shl bp
            for (y0 in 0 until h step 4) {
                val yEnd = min(y0 + 4, h)
                for (x in 0 until w) {
                    var y = y0
                    if (y0 + 4 <= h) {
                        var allClear = true
                        for (k in 0 until 4) {
                            val i = at(x, y0 + k)
                            if ((st[i].toInt() and (SIG or VISITED)) != 0 || zcContext(i) != 0) {
                                allClear = false
                                break
                            }
                        }
                        if (allClear) {
                            var firstSig = -1
                            for (k in 0 until 4) {
                                if ((mag[(y0 + k) * w + x] and mask) != 0) {
                                    firstSig = k
                                    break
                                }
                            }
                            if (firstSig == -1) {
                                mq.encode(ctx, 18, 0)
                                continue
                            }
                            mq.encode(ctx, 18, 1)
                            mq.encode(ctx, 17, firstSig ushr 1)
                            mq.encode(ctx, 17, firstSig and 1)
                            val yy = y0 + firstSig
                            val i = at(x, yy)
                            val idx = yy * w + x
                            encodeSign(i, neg[idx])
                            markSignificant(i, neg[idx])
                            y = yy + 1
                        }
                    }
                    while (y < yEnd) {
                        val i = at(x, y)
                        if ((st[i].toInt() and (SIG or VISITED)) == 0) {
                            val idx = y * w + x
                            val bit = if ((mag[idx] and mask) != 0) 1 else 0
                            mq.encode(ctx, zcContext(i), bit)
                            if (bit != 0) {
                                encodeSign(i, neg[idx])
                                markSignificant(i, neg[idx])
                            }
                        }
                        y++
                    }
                }
            }
            for (k in 0 until stLen) {
                st[k] = (st[k].toInt() and VISITED.inv()).toByte()
            }
        }

        private companion object {
            const val SIG = 1
            const val REFINED = 2
            const val VISITED = 4
            const val NEG = 8
            val EMPTY = ByteArray(0)
            val SIGN_LUT =
                intArrayOf(
                    (13 shl 1) or 1,
                    (12 shl 1) or 1,
                    (11 shl 1) or 1,
                    (10 shl 1) or 1,
                    (9 shl 1) or 0,
                    (10 shl 1) or 0,
                    (11 shl 1) or 0,
                    (12 shl 1) or 0,
                    (13 shl 1) or 0,
                )
        }
    }
}
