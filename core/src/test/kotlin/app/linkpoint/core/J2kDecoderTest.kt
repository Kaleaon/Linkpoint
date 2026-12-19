package app.linkpoint.core

import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.J2kException
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * Every .j2k under resources/j2k was written by OpenJPEG (see tools/j2k/make-fixtures.sh) next to
 * the PNM that OpenJPEG itself decodes it to. Our decoder must reproduce that output.
 */
class J2kDecoderTest {
    private val dir = File(javaClass.getResource("/j2k")!!.toURI())

    private class Pnm(val w: Int, val h: Int, val c: Int, val d: ByteArray)

    private fun readPnm(f: File): Pnm {
        val b = f.readBytes()
        var p = 0
        fun token(): String {
            while (b[p].toInt().toChar().isWhitespace()) p++
            val s = p
            while (!b[p].toInt().toChar().isWhitespace()) p++
            return String(b, s, p - s)
        }
        val magic = token()
        val w = token().toInt()
        val h = token().toInt()
        token()
        p++
        return Pnm(w, h, if (magic == "P6") 3 else 1, b.copyOfRange(p, b.size))
    }

    private fun reference(name: String, suffix: String = ""): File? = listOf("ppm", "pgm").map { File(dir, "$name$suffix.$it") }.firstOrNull { it.exists() }

    /** Max absolute and mean absolute difference between two same-size images. */
    private fun diff(a: ByteArray, b: ByteArray): Pair<Int, Double> {
        var max = 0
        var sum = 0L
        for (i in a.indices) {
            val d = Math.abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
            if (d > max) max = d
            sum += d
        }
        return max to sum.toDouble() / a.size
    }

    private val lossy = setOf("irrev5", "irrev_gray", "lvl1", "tiles_irrev", "mode_all_irrev", "layers_irrev", "offset_irrev", "tiny_irrev", "col")

    private fun check(name: String, suffix: String = "", discard: Int = 0) {
        val ref = readPnm(reference(name, suffix) ?: error("no reference for $name$suffix"))
        val img = J2kDecoder.decode(File(dir, "$name.j2k").readBytes(), discard)
        assertEquals("$name width", ref.w, img.width)
        assertEquals("$name height", ref.h, img.height)
        assertEquals("$name components", ref.c, img.components)
        val (max, mean) = diff(img.data, ref.d)
        println("J2K %-20s %3dx%-3d x%d  max diff %d  mean %.4f".format(name + suffix, img.width, img.height, img.components, max, mean))
        // Reversible streams must match exactly. Irreversible ones differ only by float rounding.
        if (name in lossy) {
            assertTrue("$name$suffix: max diff $max mean $mean", max <= 3 && mean < 0.5)
        } else if (suffix.isNotEmpty()) {
            assertTrue("$name$suffix: max diff $max mean $mean", max <= 3 && mean < 0.6)
        } else {
            assertEquals("$name$suffix: max diff $max mean $mean", 0, max)
        }
    }

    @Test fun everyFixtureMatchesOpenJpeg() {
        val names = dir.listFiles { f -> f.name.endsWith(".j2k") }!!.map { it.name.removeSuffix(".j2k") }.sorted()
        assertTrue("fixtures missing", names.size >= 30)
        val failures = ArrayList<String>()
        for (n in names) {
            try {
                check(n)
            } catch (e: Throwable) {
                failures += "$n: ${e.message ?: e::class.simpleName}"
            }
        }
        assertTrue("decoder disagrees with OpenJPEG:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun reducedResolutionMatchesOpenJpeg() {
        val failures = ArrayList<String>()
        for (n in listOf("rev5", "irrev5", "tiles", "prog_rpcl")) {
            for (d in 1..2) {
                try {
                    check(n, ".reduce$d", d)
                } catch (e: Throwable) {
                    failures += "$n reduce$d: ${e.message ?: e::class.simpleName}"
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun jp2WrapperIsAccepted() {
        val cs = File(dir, "rev5.j2k").readBytes()
        fun box(type: String, payload: ByteArray): ByteArray {
            val len = payload.size + 8
            return byteArrayOf((len ushr 24).toByte(), (len ushr 16).toByte(), (len ushr 8).toByte(), len.toByte()) + type.toByteArray() + payload
        }
        val jp2 = box("jP  ", byteArrayOf(0x0d, 0x0a, 0x87.toByte(), 0x0a)) + box("ftyp", "jp2 ".toByteArray() + ByteArray(8)) + box("jp2c", cs)
        val a = J2kDecoder.decode(jp2)
        val b = J2kDecoder.decode(cs)
        assertArrayEquals(b.data, a.data)
    }

    @Test fun damagedStreamsFailCleanly() {
        val good = File(dir, "rev5.j2k").readBytes()
        assertThrows(J2kException::class.java) { J2kDecoder.decode(ByteArray(3)) }
        assertThrows(J2kException::class.java) { J2kDecoder.decode(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9)) }
        // Truncation and random damage must never hang or throw anything but J2kException (or produce a partial image).
        for (cut in listOf(40, 100, good.size / 3, good.size / 2, good.size - 7)) {
            try {
                J2kDecoder.decode(good.copyOf(cut))
            } catch (_: J2kException) { }
        }
        val rnd = java.util.Random(5)
        repeat(60) {
            val bad = good.copyOf()
            repeat(4) { bad[100 + rnd.nextInt(bad.size - 100)] = rnd.nextInt(256).toByte() }
            try {
                J2kDecoder.decode(bad)
            } catch (_: J2kException) { }
        }
    }

    private fun buildMinimalCodestream(
        width: Int = 64,
        height: Int = 64,
        xtsiz: Int = width,
        ytsiz: Int = height,
        xosiz: Int = 0,
        yosiz: Int = 0,
        xtosiz: Int = 0,
        ytosiz: Int = 0,
        layers: Int = 1,
        levels: Int = 0,
        precincts: Boolean = false,
        precinctBytes: ByteArray = ByteArray(0),
        psot: Long = 14L,
        includeSod: Boolean = true,
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun u8(v: Int) = out.write(v and 0xFF)
        fun u16(v: Int) {
            u8(v ushr 8)
            u8(v)
        }
        fun u32(v: Long) {
            u16((v ushr 16).toInt())
            u16(v.toInt())
        }
        // SOC
        u16(0xFF4F)
        // SIZ (len = 38 + 3*1 = 41)
        u16(0xFF51)
        u16(41)
        u16(0)
        u32(width.toLong())
        u32(height.toLong())
        u32(xosiz.toLong())
        u32(yosiz.toLong())
        u32(xtsiz.toLong())
        u32(ytsiz.toLong())
        u32(xtosiz.toLong())
        u32(ytosiz.toLong())
        u16(1) // csiz = 1
        u8(7)
        u8(1)
        u8(1) // 8-bit unsigned, xr=1, yr=1
        // COD
        val codLen = 12 + if (precincts) precinctBytes.size else 0
        u16(0xFF52)
        u16(codLen)
        u8(if (precincts) 1 else 0) // scod
        u8(0) // progression = LRCP
        u16(layers)
        u8(0) // mct
        u8(levels)
        u8(4)
        u8(4) // 64x64 code-blocks
        u8(0) // style
        u8(1) // reversible 5/3
        if (precincts) out.write(precinctBytes)
        // QCD (reversible, 1 + 3*levels subbands)
        val numBands = 1 + 3 * levels
        u16(0xFF5C)
        u16(3 + numBands)
        u8(0x40) // guard=2, style=0
        repeat(numBands) { u8(8 shl 3) }
        // SOT
        u16(0xFF90)
        u16(10)
        u16(0)
        u32(psot)
        u8(0)
        u8(1)
        if (includeSod) u16(0xFF93)
        // EOC
        u16(0xFFD9)
        return out.toByteArray()
    }

    @Test(timeout = 5_000L)
    fun malformedJp2SotAndPrecinctBoundsFailFast() {
        val zeroStepBox = byteArrayOf(0, 0, 0, 1, 0x6A, 0x50, 0x20, 0x20, 0, 0, 0, 1, 0, 0, 0, 0)
        assertThrows(J2kException::class.java) { J2kDecoder.decode(zeroStepBox, 0) }

        val truncatedExtBox = byteArrayOf(0, 0, 0, 1, 0x6A, 0x50, 0x20, 0x20, 0, 0, 0, 0)
        assertThrows(J2kException::class.java) { J2kDecoder.decode(truncatedExtBox, 0) }

        val negPsotStream = buildMinimalCodestream(psot = 0xFFFFFFF0L)
        assertThrows(J2kException::class.java) { J2kDecoder.decode(negPsotStream, 0) }

        val tinyPsotStream = buildMinimalCodestream(psot = 12L)
        assertThrows(J2kException::class.java) { J2kDecoder.decode(tinyPsotStream, 0) }

        val hugePrecinctStream = buildMinimalCodestream(
            width = 1024,
            height = 1024,
            levels = 0,
            precincts = true,
            precinctBytes = byteArrayOf(0x00), // ppx=0, ppy=0 -> 1,048,576 precincts
        )
        assertThrows(J2kException::class.java) { J2kDecoder.decode(hugePrecinctStream, 3) }

        val zeroPrecinctHigherRes = buildMinimalCodestream(
            width = 64,
            height = 64,
            levels = 1,
            precincts = true,
            precinctBytes = byteArrayOf(0xFF.toByte(), 0x00), // r=1 has ppx=0, ppy=0
        )
        assertThrows(J2kException::class.java) { J2kDecoder.decode(zeroPrecinctHigherRes, 0) }

        assertThrows(J2kException::class.java) { J2kDecoder.decode(buildMinimalCodestream(layers = 0), 0) }
        assertThrows(J2kException::class.java) { J2kDecoder.decode(buildMinimalCodestream(layers = 65), 0) }
        assertThrows(J2kException::class.java) { J2kDecoder.decode(buildMinimalCodestream(xosiz = 32, xtosiz = 64), 0) }
        assertThrows(J2kException::class.java) { J2kDecoder.decode(buildMinimalCodestream(width = 4096, height = 4096, xtsiz = 16, ytsiz = 16), 0) }

        // SOT before SIZ must throw J2kException.
        val sotBeforeSiz = byteArrayOf(
            0xFF.toByte(), 0x4F,
            0xFF.toByte(), 0x90.toByte(), 0, 10, 0, 0, 0, 0, 0, 14, 0, 1,
            0xFF.toByte(), 0x93.toByte(),
            0xFF.toByte(), 0xD9.toByte(),
        )
        assertThrows(J2kException::class.java) { J2kDecoder.decode(sotBeforeSiz, 0) }

        // Marker with len < 2 must fail fast.
        val zeroLenMarker = byteArrayOf(
            0xFF.toByte(),
            0x4F,
            0xFF.toByte(),
            0x64,
            0,
            0,
            0xFF.toByte(),
            0xD9.toByte(),
        )
        assertThrows(J2kException::class.java) { J2kDecoder.decode(zeroLenMarker, 0) }

        // Valid JP2 with len == 0 on jp2c box and valid SOT with psot == 0 must continue to decode.
        val cs = File(dir, "rev5.j2k").readBytes()
        val jp2Sig = byteArrayOf(0, 0, 0, 12, 0x6A, 0x50, 0x20, 0x20, 0x0D, 0x0A, 0x87.toByte(), 0x0A)
        val jp2ZeroLen = jp2Sig + byteArrayOf(0, 0, 0, 0, 0x6A, 0x70, 0x32, 0x63) + cs
        assertArrayEquals(J2kDecoder.decode(cs).data, J2kDecoder.decode(jp2ZeroLen).data)

        // Locate SOT (0xFF90) in rev5.j2k and set psot to 0 to verify psot == 0 edge case.
        val psotZeroCs = cs.copyOf()
        var sotIdx = -1
        for (i in 0 until psotZeroCs.size - 12) {
            if ((psotZeroCs[i].toInt() and 0xFF) == 0xFF && (psotZeroCs[i + 1].toInt() and 0xFF) == 0x90) {
                sotIdx = i
                break
            }
        }
        assertTrue("rev5.j2k should contain SOT", sotIdx >= 0)
        for (k in 6..9) psotZeroCs[sotIdx + k] = 0
        assertArrayEquals(J2kDecoder.decode(cs).data, J2kDecoder.decode(psotZeroCs).data)
    }

    @Test(timeout = 5_000L)
    fun excessiveDecompositionLevelsAndLblockOverflowFailWithJ2kException() {
        // levels == 31 and 32 would wrap/overflow `1 shl n` in ceilDivPow2 / buildComponent.
        assertThrows(J2kException::class.java) {
            J2kDecoder.decode(buildMinimalCodestream(levels = 31), 0)
        }
        assertThrows(J2kException::class.java) {
            J2kDecoder.decode(buildMinimalCodestream(levels = 32), 0)
        }

        // Craft a minimal codestream with a packet header whose lblock unary run exceeds 30.
        // Bits: 1 (non-empty) 1 (included) 1 (zero bit-planes=0) 0 (1 pass) followed by 34 ones
        // (0xEF = 1110_1111, then 0xFF 0x7F repeated to account for J2K 0xFF bit-unstuffing).
        val base = buildMinimalCodestream(width = 16, height = 16, levels = 0, psot = 0L, includeSod = true)
        val packetBytes = byteArrayOf(
            0xEF.toByte(),
            0xFF.toByte(),
            0x7F,
            0xFF.toByte(),
            0x7F,
            0xFF.toByte(),
            0x7F,
        )
        // Insert packetBytes right before the trailing EOC marker (0xFF 0xD9).
        val overflowStream = base.copyOfRange(0, base.size - 2) + packetBytes + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        val err = assertThrows(J2kException::class.java) {
            J2kDecoder.decode(overflowStream, 0)
        }
        assertTrue(
            "Expected lblock overflow J2kException, got: ${err.message}",
            err.message?.contains("length indicator overflow", ignoreCase = true) == true,
        )
    }

    @Test
    fun pluggableNativeDecoderRoutesAndFallsBackCleanly() {
        val cs = File(dir, "rev5.j2k").readBytes()
        val expected = J2kDecoder.decode(cs, discardLevels = 0)
        val previous = J2kDecoder.currentNativeDecoder()
        try {
            // 1. Installed native backend short-circuits pure-Kotlin decoding.
            var nativeCalls = 0
            val sentinel = app.linkpoint.core.image.J2kImage(2, 2, 3, ByteArray(12) { 42 })
            J2kDecoder.installNativeDecoder { _, discard, maxPixels ->
                nativeCalls++
                assertEquals(1, discard)
                assertEquals(123_456L, maxPixels)
                sentinel
            }
            val routed = J2kDecoder.decode(cs, discardLevels = 1, maxSourcePixels = 123_456L)
            assertSame(sentinel, routed)
            assertEquals(1, nativeCalls)

            // 2. Returning null falls back transparently to pure Kotlin.
            J2kDecoder.installNativeDecoder { _, _, _ -> null }
            val fallbackNull = J2kDecoder.decode(cs, discardLevels = 0)
            assertEquals(expected.width, fallbackNull.width)
            assertEquals(expected.height, fallbackNull.height)
            assertArrayEquals(expected.data, fallbackNull.data)

            // 3. Unexpected non-J2kException runtime failure falls back to pure Kotlin.
            J2kDecoder.installNativeDecoder { _, _, _ -> throw UnsatisfiedLinkError("simulated missing .so") }
            val fallbackErr = J2kDecoder.decode(cs, discardLevels = 0)
            assertArrayEquals(expected.data, fallbackErr.data)

            // 4. J2kException (e.g. maxSourcePixels exceeded) propagates immediately without fallback.
            J2kDecoder.installNativeDecoder { _, _, _ -> throw J2kException("Image is too large") }
            val err = assertThrows(J2kException::class.java) {
                val _ = J2kDecoder.decode(cs, discardLevels = 0, maxSourcePixels = 16L)
            }
            assertTrue(err.message?.contains("too large", ignoreCase = true) == true)
        } finally {
            J2kDecoder.installNativeDecoder(previous)
        }
    }
}
