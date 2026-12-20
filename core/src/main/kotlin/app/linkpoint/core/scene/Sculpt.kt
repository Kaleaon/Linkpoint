package app.linkpoint.core.scene

import app.linkpoint.core.image.J2kImage
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Geometry from a sculpt map, following the official viewer (LLVolume::sculptGenerateMapVertices):
 * each texel's R, G, B is a point's X, Y, Z in -0.5..0.5, rows run from the bottom of the image
 * upward and columns run around the shape. Types: 1 sphere, 2 torus, 3 plane, 4 cylinder. 0x40
 * inverts the shape and 0x80 mirrors it across X. Port of decodeSculpt in core/sl-asset-decoder.cjs.
 */
object Sculpt {
    const val DEFAULT_MAX_GRID = 32
    private const val SEAM_EPSILON = 0.02f

    /** [image] is top-row-first, as [J2kImage] delivers it. */
    fun build(image: J2kImage, sculptType: Int, maxGrid: Int = DEFAULT_MAX_GRID): MeshFace {
        val baseType = sculptType and 7
        val mirror = sculptType and 0x80 != 0
        val invert = sculptType and 0x40 != 0
        val reverse = mirror xor invert
        val w = image.width
        val h = image.height
        val ch = image.components
        val gridLimit = maxGrid.coerceIn(2, DEFAULT_MAX_GRID)
        val columns = maxOf(2, minOf(gridLimit, w))
        val rows = maxOf(2, minOf(gridLimit, h))
        val sampledPos = FloatArray(columns * rows * 3)
        for (y in 0 until rows) {
            val imageRow = h - 1 - (y * (h - 1).toFloat() / (rows - 1)).roundToInt()
            for (x in 0 until columns) {
                val col = (x * (w - 1).toFloat() / (columns - 1)).roundToInt()
                val p = (imageRow * w + col) * ch
                fun s(k: Int) = (image.data[p + minOf(k, ch - 1)].toInt() and 0xFF) / 255f - 0.5f
                val v = y * columns + x
                sampledPos[v * 3] = (if (mirror) -1f else 1f) * s(0)
                sampledPos[v * 3 + 1] = s(1)
                sampledPos[v * 3 + 2] = s(2)
            }
        }
        val wrapsX = baseType != 3
        val wrapsY = baseType == 2
        val seamX = wrapsX && sameColumnPosition(sampledPos, columns, rows)
        val seamY = wrapsY && sameRowPosition(sampledPos, columns, rows)
        val outCols = if (wrapsX && !seamX) columns + 1 else columns
        val outRows = if (wrapsY && !seamY) rows + 1 else rows
        val n = outCols * outRows
        val pos = FloatArray(n * 3)
        val uv = FloatArray(n * 2)
        for (y in 0 until outRows) {
            val srcY = if (y == rows) 0 else y
            for (x in 0 until outCols) {
                val srcX = if (x == columns) 0 else x
                val src = (srcY * columns + srcX) * 3
                val dst = y * outCols + x
                pos[dst * 3] = sampledPos[src]
                pos[dst * 3 + 1] = sampledPos[src + 1]
                pos[dst * 3 + 2] = sampledPos[src + 2]
                uv[dst * 2] = x / (outCols - 1f)
                uv[dst * 2 + 1] = y / (outRows - 1f)
            }
        }
        val quadColumns = outCols - 1
        val quadRows = outRows - 1
        val index = IntArray(quadRows * quadColumns * 6)
        var t = 0
        for (y in 0 until quadRows) {
            for (x in 0 until quadColumns) {
                val a = y * outCols + x
                val b = y * outCols + x + 1
                val c = (y + 1) * outCols + x
                val d = (y + 1) * outCols + x + 1
                if (reverse) {
                    index[t++] = a
                    index[t++] = c
                    index[t++] = b
                    index[t++] = b
                    index[t++] = c
                    index[t++] = d
                } else {
                    index[t++] = a
                    index[t++] = b
                    index[t++] = c
                    index[t++] = b
                    index[t++] = d
                    index[t++] = c
                }
            }
        }
        val normals = computeSmoothNormals(pos, index)
        fun average(list: List<Int>) {
            val sum = FloatArray(3)
            for (v in list) for (k in 0..2) sum[k] += normals[v * 3 + k]
            val len = sqrt(sum[0] * sum[0] + sum[1] * sum[1] + sum[2] * sum[2])
            if (len < 1e-9f) return
            for (v in list) for (k in 0..2) normals[v * 3 + k] = sum[k] / len
        }
        if (wrapsX) {
            for (y in 0 until outRows) {
                val left = y * outCols
                val right = left + outCols - 1
                if (sameVertexPosition(pos, left, right)) average(listOf(left, right))
            }
        }
        if (wrapsY) {
            val lastRow = (outRows - 1) * outCols
            for (x in 0 until outCols) {
                val bottom = x
                val top = lastRow + x
                if (sameVertexPosition(pos, bottom, top)) average(listOf(bottom, top))
            }
        }
        if (baseType == 1) {
            for (row in listOf(0, outRows - 1)) {
                val first = row * outCols
                var spread = 0f
                for (k in 0..2) {
                    var lo = Float.MAX_VALUE
                    var hi = -Float.MAX_VALUE
                    for (x in 0 until outCols) {
                        val v = pos[(first + x) * 3 + k]
                        if (v < lo) lo = v
                        if (v > hi) hi = v
                    }
                    spread = maxOf(spread, hi - lo)
                }
                if (spread < SEAM_EPSILON) average((0 until outCols).map { first + it })
            }
        }
        return MeshFace(0, pos, normals, uv, index)
    }

    private fun sameVertexPosition(pos: FloatArray, a: Int, b: Int): Boolean {
        val ia = a * 3
        val ib = b * 3
        val dx = pos[ia] - pos[ib]
        val dy = pos[ia + 1] - pos[ib + 1]
        val dz = pos[ia + 2] - pos[ib + 2]
        return sqrt(dx * dx + dy * dy + dz * dz) <= SEAM_EPSILON
    }

    private fun sameColumnPosition(pos: FloatArray, columns: Int, rows: Int): Boolean {
        for (y in 0 until rows) {
            if (!sameVertexPosition(pos, y * columns, y * columns + columns - 1)) return false
        }
        return true
    }

    private fun sameRowPosition(pos: FloatArray, columns: Int, rows: Int): Boolean {
        val lastRow = (rows - 1) * columns
        for (x in 0 until columns) {
            if (!sameVertexPosition(pos, x, lastRow + x)) return false
        }
        return true
    }
}
