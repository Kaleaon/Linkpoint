package app.linkpoint.core.image

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pluggable native JPEG 2000 decoder backend (backed by OpenJPEG `liblinkpoint_j2k.so` on Android).
 *
 * Implementations return the decoded [J2kImage] on success, or `null` to fall back transparently
 * to the pure-Kotlin decoder when the native library is unavailable or encounters an unsupported
 * codestream variant. Oversized codestreams exceeding [maxSourcePixels] must throw [J2kException]
 * immediately so callers reject them before allocating decode buffers.
 */
fun interface J2kNativeDecoder {
    fun decode(
        bytes: ByteArray,
        discardLevels: Int,
        maxSourcePixels: Long,
    ): J2kImage?
}

/**
 * A JPEG 2000 (ISO 15444-1) decoder for the codestreams Second Life uses for textures: raw
 * codestreams or JP2 files, any progression order, tiles, precincts, layers, 5/3 and 9/7 wavelets,
 * the multiple component transform and all code-block styles (bypass, reset, termination on each
 * pass, vertically causal, segmentation symbols). Region-of-interest, packed packet headers and
 * sub-sampled components are not supported and raise [J2kException].
 */
object J2kDecoder {
    /** Default maximum source image pixel count (16 megapixels = 4096×4096) for standard devices. */
    const val DEFAULT_MAX_SOURCE_PIXELS: Long = 16L * 1024 * 1024

    /** Reduced maximum source image pixel count (4 megapixels = 2048×2048) for constrained devices. */
    const val CONSTRAINED_MAX_SOURCE_PIXELS: Long = 4L * 1024 * 1024

    @Volatile
    private var nativeBackend: J2kNativeDecoder? = null

    /**
     * Install (or clear with `null`) the native JPEG 2000 decoder backend used by [decode].
     * Pure-JVM tests leave this unset so [decode] runs the pure-Kotlin decoder directly.
     */
    fun installNativeDecoder(decoder: J2kNativeDecoder?) {
        nativeBackend = decoder
    }

    /** Currently installed native JPEG 2000 decoder backend, or `null` when using pure Kotlin. */
    fun currentNativeDecoder(): J2kNativeDecoder? = nativeBackend

    /**
     * Probe the full-resolution `(width, height)` from the JPEG 2000 SIZ marker without decoding
     * tile packets or wavelet coefficients. Returns `null` if [bytes] does not contain a valid header.
     */
    fun probeDimensions(
        bytes: ByteArray,
        maxSourcePixels: Long = DEFAULT_MAX_SOURCE_PIXELS,
    ): Pair<Int, Int>? = runCatching {
        Codestream(bytes, maxSourcePixels).probeDimensions()
    }.getOrNull()

    /** Decode [bytes]. [discardLevels] drops that many of the highest resolution levels (each halves the size). */
    fun decode(
        bytes: ByteArray,
        discardLevels: Int = 0,
        maxSourcePixels: Long = DEFAULT_MAX_SOURCE_PIXELS,
    ): J2kImage {
        val safeDiscard = discardLevels.coerceAtLeast(0)
        val safeMaxPixels = maxSourcePixels.coerceAtLeast(1L)
        val backend = nativeBackend
        if (backend != null) {
            try {
                backend.decode(bytes, safeDiscard, safeMaxPixels)?.let { return it }
            } catch (e: J2kException) {
                throw e
            } catch (_: Throwable) {
                // Fall back to pure-Kotlin decoder on unexpected native bridge errors.
            }
        }
        return decodePureKotlin(bytes, safeDiscard, safeMaxPixels)
    }

    internal fun decodePureKotlin(
        bytes: ByteArray,
        discardLevels: Int = 0,
        maxSourcePixels: Long = DEFAULT_MAX_SOURCE_PIXELS,
    ): J2kImage = Codestream(bytes, maxSourcePixels.coerceAtLeast(1L)).decode(discardLevels.coerceAtLeast(0))
}

private fun ceilDiv(a: Int, b: Int): Int = (a + b - 1).floorDiv(b)
private fun floorDiv(a: Int, b: Int): Int = a.floorDiv(b)
private fun ceilDivPow2(a: Int, p: Int): Int = (a + (1 shl p) - 1) shr p

private class Siz(
    val xsiz: Int,
    val ysiz: Int,
    val xosiz: Int,
    val yosiz: Int,
    val xtsiz: Int,
    val ytsiz: Int,
    val xtosiz: Int,
    val ytosiz: Int,
    val precision: IntArray,
    val signed: BooleanArray,
    val xr: IntArray,
    val yr: IntArray,
) {
    val csiz get() = precision.size
}

private class Cod(
    val precincts: Boolean,
    val sop: Boolean,
    val eph: Boolean,
    val progression: Int,
    val layers: Int,
    val mct: Int,
    val levels: Int,
    val xcb: Int,
    val ycb: Int,
    val style: Int,
    val reversible: Boolean,
    val ppx: IntArray,
    val ppy: IntArray,
) {
    val bypass get() = style and 1 != 0
    val reset get() = style and 2 != 0
    val termAll get() = style and 4 != 0
    val vsc get() = style and 8 != 0
    val segSym get() = style and 32 != 0
}

private class Qcd(val style: Int, val guardBits: Int, val epsilon: IntArray, val mu: IntArray)

private class TileHeader {
    var cod: Cod? = null
    val coc = HashMap<Int, Cod>()
    var qcd: Qcd? = null
    val qcc = HashMap<Int, Qcd>()
}

// ---- tag trees (B.10.2) ------------------------------------------------------------------------

private class TagTree(w: Int, h: Int) {
    private class Node(var parent: Node? = null) {
        var value = 999
        var low = 0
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
            val cw = ceilDiv(w, 1 shl l)
            val pw = ceilDiv(w, 1 shl (l + 1))
            for ((n, node) in levels[l].withIndex()) node.parent = levels[l + 1][(n / cw / 2) * pw + (n % cw) / 2]
        }
        leaves = levels[0]
    }

    /** Decode until the leaf value is known to be below [threshold]; returns whether it is. */
    fun decode(x: Int, y: Int, threshold: Int, bits: BitReader): Boolean {
        val leaf = leaves[y * width + x]
        val stack = ArrayList<Node>()
        var node: Node? = leaf
        while (node?.parent != null) {
            stack += node
            node = node.parent
        }
        var low = 0
        var cur: Node = node!!
        while (true) {
            if (low > cur.low) cur.low = low else low = cur.low
            while (low < threshold && low < cur.value) {
                if (bits.bit() != 0) cur.value = low else low++
            }
            cur.low = low
            if (stack.isEmpty()) break
            cur = stack.removeAt(stack.size - 1)
        }
        return cur.value < threshold
    }

    fun value(x: Int, y: Int) = leaves[y * width + x].value
}

/** Packet-header bit reader with the stuffing rule: the byte after 0xFF carries 7 bits. */
private class BitReader(val data: ByteArray, var pos: Int, val end: Int) {
    private var buf = 0
    private var left = 0
    private var prevFF = false

    fun bit(): Int {
        if (left == 0) {
            if (pos >= end) throw J2kException("Packet header runs past the end of the data")
            val b = data[pos++].toInt() and 0xFF
            left = if (prevFF) 7 else 8
            buf = b
            prevFF = b == 0xFF
        }
        left--
        return (buf shr left) and 1
    }

    fun bits(n: Int): Int {
        var v = 0
        repeat(n) { v = (v shl 1) or bit() }
        return v
    }

    fun align() {
        left = 0
        if (prevFF) {
            pos++
            prevFF = false
        }
    }
}

// ---- tile structure -----------------------------------------------------------------------------

private class PrecinctBand(val cbx0: Int, val cby0: Int, val ncx: Int, val ncy: Int) {
    val blocks = ArrayList<CodeBlock>() // raster order within the precinct
    val inclusion = TagTree(max(ncx, 1), max(ncy, 1))
    val zeroBitPlanes = TagTree(max(ncx, 1), max(ncy, 1))
}

private class Band(val orient: Int, val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
    var epsilon = 0
    var mu = 0
    var numbps = 0
    lateinit var precincts: Array<PrecinctBand?>
    val width get() = x1 - x0
    val height get() = y1 - y0
}

private class Resolution(val level: Int, val x0: Int, val y0: Int, val x1: Int, val y1: Int, val ppx: Int, val ppy: Int) {
    val bands = ArrayList<Band>()
    val pw: Int = if (x1 > x0) ceilDiv(x1, 1 shl ppx) - floorDiv(x0, 1 shl ppx) else 0
    val ph: Int = if (y1 > y0) ceilDiv(y1, 1 shl ppy) - floorDiv(y0, 1 shl ppy) else 0
    val precinctCountLong: Long = pw.toLong() * ph.toLong()
    val precinctCount: Int get() = precinctCountLong.toInt()
}

private class TileComponent(val x0: Int, val y0: Int, val x1: Int, val y1: Int, val cod: Cod, val qcd: Qcd) {
    val resolutions = ArrayList<Resolution>()
}

private class Tile(val index: Int, val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
    var header = TileHeader()
    val parts = ArrayList<IntArray>() // [start, end) of tile-part bodies
    lateinit var comps: Array<TileComponent>
}

private class Codestream(
    private val data: ByteArray,
    private val maxSourcePixels: Long = J2kDecoder.DEFAULT_MAX_SOURCE_PIXELS,
) {
    private lateinit var siz: Siz
    private var mainCod: Cod? = null
    private val mainCoc = HashMap<Int, Cod>()
    private var mainQcd: Qcd? = null
    private val mainQcc = HashMap<Int, Qcd>()
    private val tiles = HashMap<Int, Tile>()
    private var numXTiles = 0
    private var numYTiles = 0
    private var totalPrecincts = 0L
    private var totalCodeBlocks = 0L
    private val blockDecoder = BlockDecoder()
    private var segBuf = ByteArray(0)
    private var dwtBuf = FloatArray(0)

    private fun u8(p: Int) = data[p].toInt() and 0xFF
    private fun u16(p: Int) = (u8(p) shl 8) or u8(p + 1)
    private fun u32(p: Int): Int = (u16(p) shl 16) or u16(p + 2)
    private fun u32Long(p: Int): Long = u32(p).toLong() and 0xFFFFFFFFL

    private fun readMarkerLength(p: Int, limit: Int): Int {
        if (p + 2 > limit) throw J2kException("Truncated marker segment")
        val len = u16(p)
        if (len < 2 || len > limit - p) throw J2kException("Invalid marker length $len")
        return len
    }

    fun probeDimensions(): Pair<Int, Int> {
        try {
            val (start, end) = locateCodestream()
            var p = start
            while (p + 2 <= end) {
                val marker = u16(p)
                p += 2
                when (marker) {
                    0xFF4F -> {}

                    0xFF51 -> {
                        val len = readMarkerLength(p, end)
                        parseSiz(p + 2, len - 2)
                        return (siz.xsiz - siz.xosiz) to (siz.ysiz - siz.yosiz)
                    }

                    0xFFD9, 0xFF90 -> break

                    else -> {
                        val len = readMarkerLength(p, end)
                        p += len
                    }
                }
            }
            throw J2kException("Missing SIZ marker")
        } catch (e: J2kException) {
            throw e
        } catch (e: RuntimeException) {
            throw J2kException("Damaged JPEG 2000 stream (${e::class.simpleName})")
        }
    }

    fun decode(discard: Int): J2kImage {
        try {
            val (start, end) = locateCodestream()
            parseMarkers(start, end)
            return render(discard)
        } catch (e: J2kException) {
            throw e
        } catch (e: RuntimeException) {
            // Index, arithmetic and allocation errors from a damaged stream all mean "cannot decode".
            throw J2kException("Damaged JPEG 2000 stream (${e::class.simpleName})")
        } catch (e: OutOfMemoryError) {
            throw J2kException("Damaged JPEG 2000 stream (${e::class.simpleName})")
        }
    }

    /** Find the codestream in a raw stream or a JP2 file. */
    private fun locateCodestream(): Pair<Int, Int> {
        if (data.size < 4) throw J2kException("Not a JPEG 2000 stream")
        if (u16(0) == 0xFF4F) return 0 to data.size
        var pos = 0
        while (pos + 8 <= data.size) {
            val remaining = (data.size - pos).toLong()
            var len = u32Long(pos)
            val type = u32(pos + 4)
            var header = 8
            if (len == 1L) {
                if (pos + 16 > data.size) throw J2kException("Truncated JP2 extended box")
                len = (u32Long(pos + 8) shl 32) or u32Long(pos + 12)
                header = 16
            } else if (len == 0L) {
                len = remaining
            }
            if (len < header) throw J2kException("Invalid JP2 box")
            if (type == 0x6A703263) { // 'jp2c'
                val boxEnd = pos + min(len, remaining).toInt()
                return (pos + header) to boxEnd
            }
            if (len > remaining) throw J2kException("JP2 box extends past end of data")
            pos += len.toInt()
        }
        throw J2kException("No codestream found")
    }

    private fun parseMarkers(start: Int, end: Int) {
        var p = start
        var current: Tile? = null
        var inMain = true
        var tilePartCount = 0
        while (p + 2 <= end) {
            val marker = u16(p)
            p += 2
            when (marker) {
                0xFF4F -> {}

                0xFFD9 -> break

                0xFF51 -> {
                    val len = readMarkerLength(p, end)
                    parseSiz(p + 2, len - 2)
                    p += len
                }

                0xFF52 -> {
                    val len = readMarkerLength(p, end)
                    val c = parseCod(p + 2, p + len)
                    if (inMain) {
                        mainCod = c
                    } else {
                        current!!.header.cod = c
                        current.header.coc.clear()
                    }
                    p += len
                }

                0xFF53 -> {
                    val len = readMarkerLength(p, end)
                    if (!::siz.isInitialized) throw J2kException("COC before SIZ")
                    val baseCod = if (inMain) mainCod else current?.header?.cod
                    if (baseCod == null) throw J2kException("COC before COD")
                    var q = p + 2
                    val comp = if (siz.csiz < 257) {
                        if (q >= p + len) throw J2kException("Truncated COC")
                        u8(q++)
                    } else {
                        if (q + 2 > p + len) throw J2kException("Truncated COC")
                        val v = u16(q)
                        q += 2
                        v
                    }
                    val c = parseCoc(q, p + len, comp, baseCod)
                    if (inMain) mainCoc[comp] = c else current!!.header.coc[comp] = c
                    p += len
                }

                0xFF5C -> {
                    val len = readMarkerLength(p, end)
                    val q = parseQcd(p + 2, p + len)
                    if (inMain) {
                        mainQcd = q
                    } else {
                        current!!.header.qcd = q
                        current.header.qcc.clear()
                    }
                    p += len
                }

                0xFF5D -> {
                    val len = readMarkerLength(p, end)
                    if (!::siz.isInitialized) throw J2kException("QCC before SIZ")
                    var q = p + 2
                    val comp = if (siz.csiz < 257) {
                        if (q >= p + len) throw J2kException("Truncated QCC")
                        u8(q++)
                    } else {
                        if (q + 2 > p + len) throw J2kException("Truncated QCC")
                        val v = u16(q)
                        q += 2
                        v
                    }
                    val qq = parseQcd(q, p + len)
                    if (inMain) mainQcc[comp] = qq else current!!.header.qcc[comp] = qq
                    p += len
                }

                0xFF90 -> { // SOT
                    if (!::siz.isInitialized) throw J2kException("SOT before SIZ")
                    val len = readMarkerLength(p, end)
                    if (len != 10) throw J2kException("Invalid SOT marker length $len")
                    val index = u16(p + 2)
                    if (index >= numXTiles * numYTiles) throw J2kException("Invalid tile index $index")
                    val psot = u32Long(p + 4)
                    if (psot in 1L..13L) throw J2kException("Invalid SOT tile-part length $psot")
                    val tpIndex = u8(p + 8)
                    if (++tilePartCount > MAX_TILE_PARTS) throw J2kException("Too many tile-parts")
                    val headerEnd = (p + len).toLong()
                    val partEndLong = if (psot == 0L) {
                        (end - 2).toLong()
                    } else {
                        val declaredEnd = (p - 2).toLong() + psot
                        if (declaredEnd > end.toLong()) throw J2kException("SOT tile-part extends past end of stream")
                        declaredEnd
                    }
                    if (partEndLong < headerEnd) throw J2kException("Invalid SOT tile-part bounds")
                    val partEnd = partEndLong.toInt()
                    val tile = tiles.getOrPut(index) { newTile(index) }
                    if (tpIndex == 0) {
                        tile.header = TileHeader().also {
                            it.cod = mainCod
                            it.qcd = mainQcd
                            it.coc.putAll(mainCoc)
                            it.qcc.putAll(mainQcc)
                        }
                    }
                    current = tile
                    inMain = false
                    p += len
                    // Tile-part header markers up to SOD.
                    var sawSod = false
                    while (p + 2 <= partEnd) {
                        val m = u16(p)
                        if (m == 0xFF93) {
                            p += 2
                            sawSod = true
                            break
                        }
                        p += 2
                        val l = readMarkerLength(p, partEnd)
                        when (m) {
                            0xFF52 -> tile.header.cod = parseCod(p + 2, p + l).also { tile.header.coc.clear() }

                            0xFF53 -> {
                                val baseCod = tile.header.cod ?: throw J2kException("COC before COD")
                                var q = p + 2
                                val comp = if (siz.csiz < 257) {
                                    if (q >= p + l) throw J2kException("Truncated COC")
                                    u8(q++)
                                } else {
                                    if (q + 2 > p + l) throw J2kException("Truncated COC")
                                    val v = u16(q)
                                    q += 2
                                    v
                                }
                                tile.header.coc[comp] = parseCoc(q, p + l, comp, baseCod)
                            }

                            0xFF5C -> tile.header.qcd = parseQcd(p + 2, p + l).also { tile.header.qcc.clear() }

                            0xFF5D -> {
                                var q = p + 2
                                val comp = if (siz.csiz < 257) {
                                    if (q >= p + l) throw J2kException("Truncated QCC")
                                    u8(q++)
                                } else {
                                    if (q + 2 > p + l) throw J2kException("Truncated QCC")
                                    val v = u16(q)
                                    q += 2
                                    v
                                }
                                tile.header.qcc[comp] = parseQcd(q, p + l)
                            }

                            0xFF5F -> throw J2kException("Progression order changes (POC) are not supported")

                            0xFF5E -> throw J2kException("Region of interest coding is not supported")

                            0xFF61, 0xFF60 -> throw J2kException("Packed packet headers are not supported")

                            else -> {} // PLT, COM, POC-less markers: skipped
                        }
                        p += l
                    }
                    if (!sawSod) throw J2kException("Missing SOD marker")
                    tile.parts += intArrayOf(p, partEnd)
                    p = partEnd
                }

                0xFF5F -> throw J2kException("Progression order changes (POC) are not supported")

                0xFF5E -> throw J2kException("Region of interest coding is not supported")

                0xFF60, 0xFF61 -> throw J2kException("Packed packet headers are not supported")

                else -> { // TLM, PLM, PLT, CRG, COM and others carry a length
                    val len = readMarkerLength(p, end)
                    p += len
                }
            }
        }
        if (!::siz.isInitialized) throw J2kException("Missing SIZ marker")
    }

    private fun newTile(index: Int): Tile {
        val tx = index % numXTiles
        val ty = index / numXTiles
        return Tile(
            index,
            max(siz.xtosiz + tx * siz.xtsiz, siz.xosiz),
            max(siz.ytosiz + ty * siz.ytsiz, siz.yosiz),
            min(siz.xtosiz + (tx + 1) * siz.xtsiz, siz.xsiz),
            min(siz.ytosiz + (ty + 1) * siz.ytsiz, siz.ysiz),
        )
    }

    private fun parseSiz(p: Int, len: Int, maxPixels: Long = maxSourcePixels) {
        if (len < 36) throw J2kException("Truncated SIZ marker")
        val csiz = u16(p + 34)
        if (csiz !in 1..4) throw J2kException("Unsupported component count $csiz")
        if (len < 36 + csiz * 3) throw J2kException("Truncated SIZ component table")
        val prec = IntArray(csiz)
        val sgn = BooleanArray(csiz)
        val xr = IntArray(csiz)
        val yr = IntArray(csiz)
        for (i in 0 until csiz) {
            val q = p + 36 + i * 3
            prec[i] = (u8(q) and 0x7F) + 1
            sgn[i] = u8(q) and 0x80 != 0
            xr[i] = u8(q + 1)
            yr[i] = u8(q + 2)
            if (xr[i] != 1 || yr[i] != 1) throw J2kException("Sub-sampled components are not supported")
            if (prec[i] > 16) throw J2kException("Precision above 16 bits is not supported")
        }
        val xsiz = u32(p + 2)
        val ysiz = u32(p + 6)
        val xosiz = u32(p + 10)
        val yosiz = u32(p + 14)
        val xtsiz = u32(p + 18)
        val ytsiz = u32(p + 22)
        val xtosiz = u32(p + 26)
        val ytosiz = u32(p + 30)
        if (xsiz < 0 || ysiz < 0 || xosiz < 0 || yosiz < 0 || xtsiz <= 0 || ytsiz <= 0 || xtosiz < 0 || ytosiz < 0) {
            throw J2kException("Invalid image size")
        }
        if (xtosiz > xosiz || xosiz >= xsiz || ytosiz > yosiz || yosiz >= ysiz) {
            throw J2kException("Invalid image offsets")
        }
        if (xosiz.toLong() >= xtosiz.toLong() + xtsiz.toLong() || yosiz.toLong() >= ytosiz.toLong() + ytsiz.toLong()) {
            throw J2kException("Invalid tile origin")
        }
        siz = Siz(xsiz, ysiz, xosiz, yosiz, xtsiz, ytsiz, xtosiz, ytosiz, prec, sgn, xr, yr)
        val pixelLimit = maxPixels.coerceAtLeast(1L)
        if ((siz.xsiz - siz.xosiz).toLong() * (siz.ysiz - siz.yosiz).toLong() > pixelLimit) {
            throw J2kException("Image is too large")
        }
        val nx = ((siz.xsiz.toLong() - siz.xtosiz.toLong()) + siz.xtsiz.toLong() - 1L) / siz.xtsiz.toLong()
        val ny = ((siz.ysiz.toLong() - siz.ytosiz.toLong()) + siz.ytsiz.toLong() - 1L) / siz.ytsiz.toLong()
        if (nx !in 1L..MAX_TILES.toLong() || ny !in 1L..MAX_TILES.toLong() || nx * ny > MAX_TILES.toLong()) {
            throw J2kException("Too many tiles")
        }
        numXTiles = nx.toInt()
        numYTiles = ny.toInt()
    }

    private fun parseCod(p: Int, end: Int): Cod {
        if (p + 5 > end) throw J2kException("Truncated COD marker")
        val scod = u8(p)
        val progression = u8(p + 1)
        val layers = u16(p + 2)
        val mct = u8(p + 4)
        return parseSp(p + 5, end, scod and 1 != 0, scod and 2 != 0, scod and 4 != 0, progression, layers, mct)
    }

    private fun parseCoc(p: Int, end: Int, comp: Int, base: Cod): Cod {
        if (p + 1 > end) throw J2kException("Truncated COC marker")
        val scoc = u8(p)
        return parseSp(p + 1, end, scoc and 1 != 0, base.sop, base.eph, base.progression, base.layers, base.mct)
    }

    private fun parseSp(p: Int, end: Int, precincts: Boolean, sop: Boolean, eph: Boolean, prog: Int, layers: Int, mct: Int): Cod {
        if (p + 5 > end) throw J2kException("Truncated coding style parameters")
        if (layers !in 1..MAX_LAYERS) throw J2kException("Invalid layer count $layers")
        val levels = u8(p)
        if (levels > 30) throw J2kException("Too many decomposition levels")
        val xcb = (u8(p + 1) and 0xF) + 2
        val ycb = (u8(p + 2) and 0xF) + 2
        if (xcb > 10 || ycb > 10 || xcb + ycb > 12) throw J2kException("Invalid code-block size")
        val style = u8(p + 3)
        val reversible = u8(p + 4) == 1
        val ppx = IntArray(levels + 1) { 15 }
        val ppy = IntArray(levels + 1) { 15 }
        if (precincts) {
            for (r in 0..levels) {
                if (p + 5 + r < end) {
                    val b = u8(p + 5 + r)
                    ppx[r] = b and 0xF
                    ppy[r] = b shr 4
                }
                if (r > 0 && (ppx[r] == 0 || ppy[r] == 0)) throw J2kException("Invalid precinct size at resolution $r")
            }
        }
        return Cod(precincts, sop, eph, prog, layers, mct, levels, xcb, ycb, style, reversible, ppx, ppy)
    }

    private fun parseQcd(p: Int, end: Int): Qcd {
        if (p >= end) throw J2kException("Truncated QCD marker")
        val sq = u8(p)
        val style = sq and 0x1F
        val guard = sq shr 5
        val eps = ArrayList<Int>()
        val mu = ArrayList<Int>()
        var q = p + 1
        when (style) {
            0 -> while (q < end) {
                eps += u8(q) shr 3
                mu += 0
                q++
            }

            1, 2 -> while (q + 1 < end) {
                val v = u16(q)
                eps += v shr 11
                mu += v and 0x7FF
                q += 2
            }

            else -> throw J2kException("Invalid quantisation style $style")
        }
        return Qcd(style, guard, eps.toIntArray(), mu.toIntArray())
    }

    // ---- building tile structures ---------------------------------------------------------------

    private fun buildTile(tile: Tile) {
        val hdr = tile.header
        tile.comps = Array(siz.csiz) { c ->
            val cod = hdr.coc[c] ?: hdr.cod ?: throw J2kException("Missing COD")
            val qcd = hdr.qcc[c] ?: hdr.qcd ?: throw J2kException("Missing QCD")
            val tc = TileComponent(ceilDiv(tile.x0, siz.xr[c]), ceilDiv(tile.y0, siz.yr[c]), ceilDiv(tile.x1, siz.xr[c]), ceilDiv(tile.y1, siz.yr[c]), cod, qcd)
            buildComponent(tc, c)
            tc
        }
    }

    private fun buildComponent(tc: TileComponent, c: Int) {
        val cod = tc.cod
        val nl = cod.levels
        var bandIndex = 0
        for (r in 0..nl) {
            val sc = nl - r
            val res = Resolution(r, ceilDivPow2(tc.x0, sc), ceilDivPow2(tc.y0, sc), ceilDivPow2(tc.x1, sc), ceilDivPow2(tc.y1, sc), cod.ppx[r], cod.ppy[r])
            val specs = if (r == 0) listOf(0) else listOf(1, 2, 3) // 0 LL; 1 HL, 2 LH, 3 HH
            for (orient in specs) {
                val band = if (r == 0) {
                    Band(0, res.x0, res.y0, res.x1, res.y1)
                } else {
                    val n = nl - r + 1 // decomposition level of these subbands
                    val xo = if (orient == 1 || orient == 3) 1 else 0
                    val yo = if (orient == 2 || orient == 3) 1 else 0
                    fun f(v: Int, o: Int) = (v - (1 shl (n - 1)) * o + (1 shl n) - 1).floorDiv(1 shl n)
                    Band(orient, f(tc.x0, xo), f(tc.y0, yo), f(tc.x1, xo), f(tc.y1, yo))
                }
                // Quantisation parameters for this subband.
                val q = tc.qcd
                if (q.style == 1) {
                    if (q.epsilon.isEmpty()) throw J2kException("Missing quantisation parameters")
                    band.epsilon = q.epsilon[0] + (if (r > 0) 1 - r else 0)
                    band.mu = q.mu[0]
                } else {
                    if (bandIndex >= q.epsilon.size) throw J2kException("Missing quantisation parameters")
                    band.epsilon = q.epsilon[bandIndex]
                    band.mu = q.mu[bandIndex]
                }
                bandIndex++
                band.numbps = q.guardBits + band.epsilon - 1
                buildPrecincts(res, band, cod)
                res.bands += band
            }
            tc.resolutions += res
        }
    }

    private fun buildPrecincts(res: Resolution, band: Band, cod: Cod) {
        val r = res.level
        if (res.precinctCountLong < 0L || res.precinctCountLong > MAX_TOTAL_PRECINCTS - totalPrecincts) {
            throw J2kException("Too many precincts")
        }
        totalPrecincts += res.precinctCountLong
        val xcb = min(cod.xcb, if (r > 0) res.ppx - 1 else res.ppx)
        val ycb = min(cod.ycb, if (r > 0) res.ppy - 1 else res.ppy)
        val pwBand = 1 shl (res.ppx - (if (r > 0) 1 else 0))
        val phBand = 1 shl (res.ppy - (if (r > 0) 1 else 0))
        val bandPrecinctX0 = floorDiv(band.x0, pwBand)
        val bandPrecinctY0 = floorDiv(band.y0, phBand)
        band.precincts = arrayOfNulls(res.precinctCount)
        if (band.width <= 0 || band.height <= 0) return
        val cx0 = band.x0 shr xcb
        val cy0 = band.y0 shr ycb
        val cx1 = ceilDivPow2(band.x1, xcb)
        val cy1 = ceilDivPow2(band.y1, ycb)
        val bandBlocks = (cx1 - cx0).toLong() * (cy1 - cy0).toLong()
        if (bandBlocks < 0L || bandBlocks > MAX_TOTAL_CODE_BLOCKS - totalCodeBlocks) {
            throw J2kException("Too many code-blocks")
        }
        totalCodeBlocks += bandBlocks
        // First collect blocks per precinct to learn their grid extents.
        val perPrecinct = HashMap<Int, ArrayList<IntArray>>()
        for (cy in cy0 until cy1) {
            for (cx in cx0 until cx1) {
                val px = floorDiv(cx shl xcb, pwBand) - bandPrecinctX0
                val py = floorDiv(cy shl ycb, phBand) - bandPrecinctY0
                if (px < 0 || py < 0 || px >= res.pw || py >= res.ph) continue
                perPrecinct.getOrPut(py * res.pw + px) { ArrayList() }.add(intArrayOf(cx, cy))
            }
        }
        for ((pi, cells) in perPrecinct) {
            val minX = cells.minOf { it[0] }
            val maxX = cells.maxOf { it[0] }
            val minY = cells.minOf { it[1] }
            val maxY = cells.maxOf { it[1] }
            val pb = PrecinctBand(minX, minY, maxX - minX + 1, maxY - minY + 1)
            for (cy in minY..maxY) {
                for (cx in minX..maxX) {
                    val x0 = max(band.x0, cx shl xcb)
                    val y0 = max(band.y0, cy shl ycb)
                    val x1 = min(band.x1, (cx + 1) shl xcb)
                    val y1 = min(band.y1, (cy + 1) shl ycb)
                    pb.blocks += CodeBlock(x0, y0, x1, y1)
                }
            }
            band.precincts[pi] = pb
        }
    }

    // ---- packet sequencing ------------------------------------------------------------------------

    private class Packet(val comp: Int, val res: Int, val precinct: Int, val layer: Int)

    private fun packetOrder(tile: Tile): Sequence<Packet> {
        val cod = tile.header.cod!!
        val layers = cod.layers
        val maxRes = tile.comps.maxOf { it.cod.levels }
        val comps = tile.comps
        return sequence {
            when (cod.progression) {
                0 -> for (l in 0 until layers) {
                    for (r in 0..maxRes) {
                        for (c in comps.indices) {
                            if (r > comps[c].cod.levels) continue
                            for (p in 0 until comps[c].resolutions[r].precinctCount) yield(Packet(c, r, p, l))
                        }
                    }
                }

                1 -> for (r in 0..maxRes) {
                    for (l in 0 until layers) {
                        for (c in comps.indices) {
                            if (r > comps[c].cod.levels) continue
                            for (p in 0 until comps[c].resolutions[r].precinctCount) yield(Packet(c, r, p, l))
                        }
                    }
                }

                2 -> for (r in 0..maxRes) {
                    val (dx, dy) = minPrecinctStep(tile)
                    var y = tile.y0
                    while (y < tile.y1) {
                        var x = tile.x0
                        while (x < tile.x1) {
                            for (c in comps.indices) {
                                if (r > comps[c].cod.levels) continue
                                val k = precinctAt(tile, c, r, x, y) ?: continue
                                for (l in 0 until layers) yield(Packet(c, r, k, l))
                            }
                            x += dx - (x % dx)
                        }
                        y += dy - (y % dy)
                    }
                }

                3 -> {
                    val (dx, dy) = minPrecinctStep(tile)
                    var y = tile.y0
                    while (y < tile.y1) {
                        var x = tile.x0
                        while (x < tile.x1) {
                            for (c in comps.indices) {
                                for (r in 0..comps[c].cod.levels) {
                                    val k = precinctAt(tile, c, r, x, y) ?: continue
                                    for (l in 0 until layers) yield(Packet(c, r, k, l))
                                }
                            }
                            x += dx - (x % dx)
                        }
                        y += dy - (y % dy)
                    }
                }

                4 -> for (c in comps.indices) {
                    val (dx, dy) = minPrecinctStep(tile, c)
                    var y = tile.y0
                    while (y < tile.y1) {
                        var x = tile.x0
                        while (x < tile.x1) {
                            for (r in 0..comps[c].cod.levels) {
                                val k = precinctAt(tile, c, r, x, y) ?: continue
                                for (l in 0 until layers) yield(Packet(c, r, k, l))
                            }
                            x += dx - (x % dx)
                        }
                        y += dy - (y % dy)
                    }
                }

                else -> throw J2kException("Unsupported progression order ${cod.progression}")
            }
        }
    }

    private fun minPrecinctStep(tile: Tile, only: Int = -1): Pair<Int, Int> {
        var dx = Int.MAX_VALUE
        var dy = Int.MAX_VALUE
        for ((c, tc) in tile.comps.withIndex()) {
            if (only >= 0 && c != only) continue
            for (r in 0..tc.cod.levels) {
                val res = tc.resolutions[r]
                val sx = tc.cod.levels - r
                val a = siz.xr[c].toLong() * (1L shl (res.ppx + sx))
                val b = siz.yr[c].toLong() * (1L shl (res.ppy + sx))
                dx = min(dx.toLong(), a).toInt()
                dy = min(dy.toLong(), b).toInt()
            }
        }
        return dx to dy
    }

    /** Index of the precinct that starts at image position (x, y) for this component and resolution, or null. */
    private fun precinctAt(tile: Tile, c: Int, r: Int, x: Int, y: Int): Int? {
        val tc = tile.comps[c]
        val res = tc.resolutions[r]
        if (res.precinctCount == 0) return null
        val sx = tc.cod.levels - r
        val xr = siz.xr[c]
        val yr = siz.yr[c]
        val stepX = xr.toLong() shl (res.ppx + sx)
        val stepY = yr.toLong() shl (res.ppy + sx)
        val okY = (y.toLong() % stepY == 0L) || (y == tile.y0 && ((res.y0.toLong() shl sx) % (1L shl (res.ppy + sx)) != 0L))
        val okX = (x.toLong() % stepX == 0L) || (x == tile.x0 && ((res.x0.toLong() shl sx) % (1L shl (res.ppx + sx)) != 0L))
        if (!okX || !okY) return null
        val prcx = floorDiv(ceilDiv(x, xr shl sx), 1 shl res.ppx) - floorDiv(res.x0, 1 shl res.ppx)
        val prcy = floorDiv(ceilDiv(y, yr shl sx), 1 shl res.ppy) - floorDiv(res.y0, 1 shl res.ppy)
        if (prcx < 0 || prcy < 0 || prcx >= res.pw || prcy >= res.ph) return null
        return prcx + prcy * res.pw
    }

    // ---- packet parsing -----------------------------------------------------------------------------

    private fun readPasses(b: BitReader): Int {
        if (b.bit() == 0) return 1
        if (b.bit() == 0) return 2
        var v = b.bits(2)
        if (v < 3) return v + 3
        v = b.bits(5)
        if (v < 31) return v + 6
        return b.bits(7) + 37
    }

    private fun floorLog2(n: Int): Int = 31 - n.countLeadingZeroBits()

    private fun newSegment(cod: Cod, index: Int, previous: Segment?): Segment {
        if (cod.termAll) return Segment(1)
        if (cod.bypass) {
            return if (index == 0) {
                Segment(10)
            } else if (previous!!.maxPasses == 1 || previous.maxPasses == 10) {
                Segment(2)
            } else {
                Segment(1)
            }
        }
        return Segment(109)
    }

    /** Parse the packets of a tile out of its concatenated tile-parts. */
    private fun parsePackets(tile: Tile, body: ByteArray) {
        val cod = tile.header.cod!!
        var pos = 0
        val end = body.size
        for (pk in packetOrder(tile)) {
            if (pos >= end) break
            val tc = tile.comps[pk.comp]
            val res = tc.resolutions[pk.res]
            if (cod.sop && pos + 6 <= end && (body[pos].toInt() and 0xFF) == 0xFF && (body[pos + 1].toInt() and 0xFF) == 0x91) pos += 6
            val br = BitReader(body, pos, end)
            val items = ArrayList<Triple<CodeBlock, Segment, Int>>() // block, segment, byte length
            if (br.bit() != 0) {
                for (band in res.bands) {
                    val pb = band.precincts.getOrNull(pk.precinct) ?: continue
                    for ((n, cb) in pb.blocks.withIndex()) {
                        val cx = n % pb.ncx
                        val cy = n / pb.ncx
                        val included: Boolean
                        if (!cb.included) {
                            included = pb.inclusion.decode(cx, cy, pk.layer + 1, br)
                        } else {
                            included = br.bit() != 0
                        }
                        if (!included) continue
                        if (!cb.included) {
                            cb.included = true
                            var i = 1
                            while (!pb.zeroBitPlanes.decode(cx, cy, i, br)) {
                                i++
                                if (i > 64) throw J2kException("Bad zero bit-plane count")
                            }
                            cb.zeroBitPlanes = i - 1
                            cb.lblock = 3
                        }
                        var newPasses = readPasses(br)
                        while (br.bit() != 0) {
                            cb.lblock++
                            if (cb.lblock > 30) throw J2kException("Code-block length indicator overflow")
                        }
                        // Distribute the new passes over code segments.
                        var seg = cb.segments.lastOrNull()
                        if (seg == null || seg.passes >= seg.maxPasses) {
                            seg = newSegment(cod, cb.segments.size, cb.segments.lastOrNull())
                            cb.segments += seg
                        }
                        while (newPasses > 0) {
                            val n2 = min(seg!!.maxPasses - seg.passes, newPasses)
                            val bitsForLen = cb.lblock + floorLog2(n2)
                            if (bitsForLen > 30) throw J2kException("Code-block length bits overflow")
                            val len = br.bits(bitsForLen)
                            if (len < 0) throw J2kException("Negative code-block length")
                            seg.passes += n2
                            items += Triple(cb, seg, len)
                            newPasses -= n2
                            if (newPasses > 0) {
                                seg = newSegment(cod, cb.segments.size, seg)
                                cb.segments += seg
                            }
                        }
                    }
                }
            }
            br.align()
            pos = br.pos
            if (cod.eph && pos + 2 <= end && (body[pos].toInt() and 0xFF) == 0xFF && (body[pos + 1].toInt() and 0xFF) == 0x92) pos += 2
            for ((_, seg, len) in items) {
                if (len < 0 || pos > end - len) throw J2kException("Packet body runs past the end of the data")
                seg.chunks += intArrayOf(pos, pos + len)
                seg.length += len
                pos += len
            }
        }
    }

    // ---- block decoding and inverse transforms -------------------------------------------------------

    private fun decodeBlock(
        cb: CodeBlock,
        band: Band,
        cod: Cod,
        body: ByteArray,
        precision: Int,
        out: FloatArray,
        baseOffset: Int,
        rowStep: Int,
        colStep: Int,
    ) {
        if (cb.segments.isEmpty()) return
        val bw = cb.x1 - cb.x0
        val bh = cb.y1 - cb.y0
        val dec = blockDecoder
        dec.reset(bw, bh, band.orient, cod.vsc, cod.reset, cod.segSym, cb.zeroBitPlanes)
        var passIndex = 0 // 0 is the first (cleanup) pass
        for (seg in cb.segments) {
            if (seg.passes == 0) continue
            val isRaw = cod.bypass && passIndex >= 10 && ((passIndex + 2) % 3) != 2
            val chunks = seg.chunks
            if (chunks.size == 1) {
                val ch = chunks[0]
                if (isRaw) dec.initRaw(body, ch[0], ch[1]) else dec.initMq(body, ch[0], ch[1])
            } else {
                val len = seg.length
                if (segBuf.size < len) segBuf = ByteArray(len)
                var o = 0
                for (i in 0 until chunks.size) {
                    val ch = chunks[i]
                    val clen = ch[1] - ch[0]
                    body.copyInto(segBuf, destinationOffset = o, startIndex = ch[0], endIndex = ch[0] + clen)
                    o += clen
                }
                if (isRaw) dec.initRaw(segBuf, 0, len) else dec.initMq(segBuf, 0, len)
            }
            for (k in 0 until seg.passes) {
                val type = (passIndex + 2) % 3 // pass 0 -> 2 (cleanup), then 0, 1, 2, ...
                dec.runPass(type)
                passIndex++
            }
        }
        val mb = band.numbps
        val reversible = cod.reversible
        val delta = if (reversible) {
            1.0
        } else {
            2.0.pow(
                precision + (
                    when (band.orient) {
                        0 -> 0
                        3 -> 2
                        else -> 1
                    }
                    ) - band.epsilon,
            ) * (1.0 + band.mu / 2048.0)
        }
        val mag = dec.mag
        val bitsDecoded = dec.bitsDecoded
        for (y in 0 until bh) {
            val rowIdx = y * bw
            var dst = baseOffset + y * rowStep
            for (x in 0 until bw) {
                val m = mag[rowIdx + x]
                if (m != 0) {
                    val nb = bitsDecoded[rowIdx + x].toInt()
                    val corr = if (reversible && nb >= mb) 0.0 else 0.5
                    var v = (m + corr) * delta
                    if (nb < mb) v *= (1 shl (mb - nb)).toDouble()
                    if (dec.isNegative(x, y)) v = -v
                    out[dst] = v.toFloat()
                }
                dst += colStep
            }
        }
    }

    private fun render(discard: Int): J2kImage {
        val csiz = siz.csiz
        val cod0 = mainCod ?: throw J2kException("Missing COD")
        val d = min(discard, cod0.levels)
        val outW = ceilDivPow2(siz.xsiz, d) - ceilDivPow2(siz.xosiz, d)
        val outH = ceilDivPow2(siz.ysiz, d) - ceilDivPow2(siz.yosiz, d)
        val ox0 = ceilDivPow2(siz.xosiz, d)
        val oy0 = ceilDivPow2(siz.yosiz, d)
        val out = ByteArray(outW * outH * csiz)
        if (tiles.isEmpty()) throw J2kException("The stream contains no tiles")

        for (tile in tiles.values) {
            buildTile(tile)
            var totalLong = 0L
            for (p in tile.parts) {
                val partLen = p[1] - p[0]
                if (partLen < 0 || p[0] < 0 || p[1] > data.size) throw J2kException("Invalid tile-part range")
                totalLong += partLen
                if (totalLong > data.size.toLong()) throw J2kException("Tile-part data exceeds stream size")
            }
            val body = ByteArray(totalLong.toInt())
            var o = 0
            for (p in tile.parts) {
                val partLen = p[1] - p[0]
                data.copyInto(body, destinationOffset = o, startIndex = p[0], endIndex = p[0] + partLen)
                o += partLen
            }
            try {
                parsePackets(tile, body)
            } catch (e: J2kException) {
                if (tile.comps.all { c -> c.resolutions.all { r -> r.bands.all { b -> b.precincts.all { it == null || it.blocks.none { cb -> cb.segments.any { s -> s.chunks.isNotEmpty() } } } } } }) {
                    // nothing decoded: fail
                    throw e
                }
            }

            val planes = Array(csiz) { c -> reconstructComponent(tile, c, body, d) }
            writeTile(tile, planes, d, out, outW, ox0, oy0)
        }
        return J2kImage(outW, outH, csiz, out)
    }

    private class Plane(val x0: Int, val y0: Int, val w: Int, val h: Int, val v: FloatArray)

    private fun reconstructComponent(tile: Tile, c: Int, body: ByteArray, discard: Int): Plane {
        val tc = tile.comps[c]
        val nl = tc.cod.levels
        val top = nl - min(discard, nl)
        var ll: FloatArray? = null
        var llW = 0
        var llH = 0
        for (r in 0..top) {
            val res = tc.resolutions[r]
            val w = res.x1 - res.x0
            val h = res.y1 - res.y0
            val cur = FloatArray(max(w * h, 0))
            if (r == 0) {
                for (band in res.bands) decodeBand(tc, band, res, body, siz.precision[c], cur, w, 0, 0)
                ll = cur
                llW = w
                llH = h
            } else {
                for (band in res.bands) {
                    val xo = if (band.orient == 1 || band.orient == 3) 1 else 0
                    val yo = if (band.orient == 2 || band.orient == 3) 1 else 0
                    decodeBand(tc, band, res, body, siz.precision[c], cur, w, xo, yo, interleaveX0 = res.x0, interleaveY0 = res.y0)
                }
                // Interleave the lower resolution into its positions, then synthesise.
                val px = res.x0 and 1
                val py = res.y0 and 1
                val prev = tc.resolutions[r - 1]
                for (y in 0 until llH) {
                    for (x in 0 until llW) {
                        val gx = 2 * (prev.x0 + x)
                        val gy = 2 * (prev.y0 + y)
                        cur[(gy - res.y0) * w + (gx - res.x0)] = ll!![y * llW + x]
                    }
                }
                synthesise(cur, w, h, res.x0, res.y0, tc.cod.reversible)
                ll = cur
                llW = w
                llH = h
                if (px < 0 || py < 0) throw IllegalStateException()
            }
        }
        val res = tc.resolutions[top]
        return Plane(res.x0, res.y0, res.x1 - res.x0, res.y1 - res.y0, ll!!)
    }

    private fun decodeBand(tc: TileComponent, band: Band, res: Resolution, body: ByteArray, precision: Int, out: FloatArray, stride: Int, xo: Int, yo: Int, interleaveX0: Int = 0, interleaveY0: Int = 0) {
        val level0 = res.level == 0
        val rowStep = if (level0) stride else stride shl 1
        val colStep = if (level0) 1 else 2
        for (pb in band.precincts) {
            if (pb == null) continue
            for (cb in pb.blocks) {
                if (!cb.included) continue
                val baseOffset = if (level0) {
                    (cb.y0 - band.y0) * stride + (cb.x0 - band.x0)
                } else {
                    // Position inside the resolution: subband sample (u, v) lands at 2u + xo, 2v + yo in global coordinates.
                    (2 * cb.y0 + yo - interleaveY0) * stride + (2 * cb.x0 + xo - interleaveX0)
                }
                decodeBlock(cb, band, tc.cod, body, precision, out, baseOffset, rowStep, colStep)
            }
        }
    }

    // ---- inverse DWT (Annex F), operating on interleaved samples with global-parity awareness ---------

    private fun mirror(i: Int, n: Int): Int {
        if (n == 1) return 0
        val period = 2 * (n - 1)
        var m = i.mod(period)
        if (m >= n) m = period - m
        return m
    }

    private fun ensureDwtBuf(size: Int): FloatArray {
        if (dwtBuf.size < size) dwtBuf = FloatArray(size)
        return dwtBuf
    }

    private fun synthesise(a: FloatArray, w: Int, h: Int, u0: Int, v0: Int, reversible: Boolean) {
        if (w <= 0 || h <= 0) return
        val rowBuf = ensureDwtBuf(w + 16)
        for (y in 0 until h) {
            val rowOff = y * w
            a.copyInto(rowBuf, destinationOffset = 8, startIndex = rowOff, endIndex = rowOff + w)
            filter1d(rowBuf, 8, w, u0, reversible)
            rowBuf.copyInto(a, destinationOffset = rowOff, startIndex = 8, endIndex = 8 + w)
        }
        val strip = 16
        val colStride = h + 16
        val colBuf = ensureDwtBuf(min(strip, w) * colStride)
        var x0 = 0
        while (x0 < w) {
            val cols = min(strip, w - x0)
            for (y in 0 until h) {
                val srcRow = y * w + x0
                val dstBase = 8 + y
                for (k in 0 until cols) {
                    colBuf[k * colStride + dstBase] = a[srcRow + k]
                }
            }
            for (k in 0 until cols) {
                filter1d(colBuf, k * colStride + 8, h, v0, reversible)
            }
            for (y in 0 until h) {
                val dstRow = y * w + x0
                val srcBase = 8 + y
                for (k in 0 until cols) {
                    a[dstRow + k] = colBuf[k * colStride + srcBase]
                }
            }
            x0 += strip
        }
    }

    private fun filter1d(x: FloatArray, off: Int, n: Int, i0: Int, reversible: Boolean) {
        if (n == 1) {
            if (i0 and 1 != 0) x[off] = if (reversible) (x[off].toInt() shr 1).toFloat() else x[off] / 2f
            return
        }
        // Symmetric extension by 4 on each side.
        for (k in 1..4) {
            x[off - k] = x[off + mirror(-k, n)]
            x[off + n - 1 + k] = x[off + mirror(n - 1 + k, n)]
        }
        val even = i0 and 1 // local index of the first even-global sample
        val odd = 1 - even
        if (reversible) {
            var i = off - even
            val endEven = off + n
            while (i <= endEven) {
                x[i] -= ((x[i - 1] + x[i + 1] + 2f).toInt() shr 2).toFloat()
                i += 2
            }
            i = off + odd
            val endOdd = off + n
            while (i < endOdd) {
                x[i] += ((x[i - 1] + x[i + 1]).toInt() shr 1).toFloat()
                i += 2
            }
        } else {
            val alpha = -1.586134342059924f
            val beta = -0.052980118572961f
            val gamma = 0.882911075530934f
            val delta = 0.443506852043971f
            val kk = 1.230174104914001f
            val ik = 1f / kk
            val startLo3 = off - 2 - even
            val endLo3 = off + n + 3
            val startHi2 = off - 2 + odd
            val endHi2 = off + n + 2
            var i = startLo3
            while (i < endLo3) {
                x[i] *= kk
                i += 2
            }
            i = startHi2
            while (i < endHi2) {
                x[i] *= ik
                i += 2
            }
            i = startLo3
            while (i < endLo3) {
                x[i] -= delta * (x[i - 1] + x[i + 1])
                i += 2
            }
            i = startHi2
            while (i < endHi2) {
                x[i] -= gamma * (x[i - 1] + x[i + 1])
                i += 2
            }
            i = off - even
            val endLo1 = off + n + 1
            while (i < endLo1) {
                x[i] -= beta * (x[i - 1] + x[i + 1])
                i += 2
            }
            i = off + odd
            val endHi0 = off + n
            while (i < endHi0) {
                x[i] -= alpha * (x[i - 1] + x[i + 1])
                i += 2
            }
        }
    }

    // ---- component transform, level shift, output ----------------------------------------------------

    private fun writeTile(tile: Tile, planes: Array<Plane>, d: Int, out: ByteArray, outW: Int, ox0: Int, oy0: Int) {
        val csiz = siz.csiz
        val p0 = planes[0]
        val w = p0.w
        val h = p0.h
        val mct = tile.header.cod!!.mct != 0 && csiz >= 3
        val reversible = tile.comps[0].cod.reversible
        val n = w * h
        if (mct) {
            val y0 = planes[0].v
            val y1 = planes[1].v
            val y2 = planes[2].v
            for (i in 0 until n) {
                val a = y0[i]
                val b = y1[i]
                val c = y2[i]
                if (reversible) {
                    val g = a - ((c + b).toInt() shr 2).toFloat()
                    y0[i] = c + g
                    y1[i] = g
                    y2[i] = b + g
                } else {
                    y0[i] = a + 1.402f * c
                    y1[i] = a - 0.34413f * b - 0.71414f * c
                    y2[i] = a + 1.772f * b
                }
            }
        }
        for (c in 0 until csiz) {
            val pl = planes[c]
            val prec = siz.precision[c]
            val shift = (1 shl (prec - 1)).toFloat()
            val scale = if (prec > 8) 1f / (1 shl (prec - 8)) else 1f
            val up = if (prec < 8) 255f / ((1 shl prec) - 1) else 1f
            val dx = pl.x0 - ox0
            val dy = pl.y0 - oy0
            for (y in 0 until pl.h) {
                val oyy = y + dy
                if (oyy < 0) continue
                for (x in 0 until pl.w) {
                    val oxx = x + dx
                    if (oxx < 0 || oxx >= outW) continue
                    var v = (pl.v[y * pl.w + x] + (if (siz.signed[c]) 0f else shift)) * scale * up
                    if (siz.signed[c]) v += 128f
                    val iv = (if (v.isNaN()) 0 else v.roundToInt()).coerceIn(0, 255)
                    out[(oyy * outW + oxx) * csiz + c] = iv.toByte()
                }
            }
        }
    }

    companion object {
        private const val MAX_TILES = 4_096
        private const val MAX_TILE_PARTS = 16_384
        private const val MAX_LAYERS = 64
        private const val MAX_TOTAL_PRECINCTS = 65_536L
        private const val MAX_TOTAL_CODE_BLOCKS = 131_072L
    }
}
