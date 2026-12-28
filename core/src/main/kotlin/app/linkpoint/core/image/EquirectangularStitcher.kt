package app.linkpoint.core.image

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure-Kotlin **360° Equirectangular Panorama Stitcher** + Google Photo Sphere (`GPano`)
 * XMP metadata generator.
 *
 * Accepts 6 square RGBA cubemap faces in `+X, -X, +Y, -Y, +Z, -Z` order (matching
 * [app.linkpoint.core.scene.CameraRig.cubemapPoses]) and projects them via bilinear
 * sampling into a seamless 2:1 equirectangular RGBA image ready for JPEG/PNG export.
 */
object EquirectangularStitcher {
    const val FACE_POS_X = 0 // East / Front
    const val FACE_NEG_X = 1 // West / Back
    const val FACE_POS_Y = 2 // North / Left
    const val FACE_NEG_Y = 3 // South / Right
    const val FACE_POS_Z = 4 // Zenith / Up
    const val FACE_NEG_Z = 5 // Nadir / Down

    /**
     * Project 6 square RGBA cubemap faces of size `faceSize × faceSize` into an equirectangular
     * RGBA buffer of size `outWidth × outHeight` (typically 2:1, e.g. `2048 × 1024`).
     */
    fun stitch(
        faces: List<ByteArray>,
        faceSize: Int,
        outWidth: Int,
        outHeight: Int,
    ): ByteArray {
        validateInputs(faces, faceSize, outWidth, outHeight)
        val out = ByteArray(outWidth * outHeight * 4)
        stitchRowsArgb(faces, faceSize, outWidth, outHeight) { y, rowArgb ->
            var dst = y * outWidth * 4
            for (x in 0 until outWidth) {
                val argb = rowArgb[x]
                out[dst++] = ((argb ushr 16) and 0xFF).toByte()
                out[dst++] = ((argb ushr 8) and 0xFF).toByte()
                out[dst++] = (argb and 0xFF).toByte()
                out[dst++] = ((argb ushr 24) and 0xFF).toByte()
            }
        }
        return out
    }

    /**
     * Stream 6 square RGBA cubemap faces of size `faceSize × faceSize` into equirectangular ARGB
     * scanlines, reusing a single `IntArray(outWidth)` row buffer and invoking [onRowArgb] once
     * per row `y in 0 until outHeight`.
     *
     * Callers on Android can copy each scanline directly into a destination `Bitmap` via
     * `Bitmap.setPixels` without allocating full-frame intermediate RGBA or ARGB arrays.
     */
    fun stitchRowsArgb(
        faces: List<ByteArray>,
        faceSize: Int,
        outWidth: Int,
        outHeight: Int,
        onRowArgb: (y: Int, rowArgb: IntArray) -> Unit,
    ) {
        validateInputs(faces, faceSize, outWidth, outHeight)
        val rowArgb = IntArray(outWidth)
        val twoPi = (2.0 * PI).toFloat()
        val piF = PI.toFloat()

        for (y in 0 until outHeight) {
            // Pitch phi from +PI/2 (zenith, top row) to -PI/2 (nadir, bottom row)
            val vNorm = (y + 0.5f) / outHeight
            val phi = (0.5f - vNorm) * piF
            val cosPhi = cos(phi)
            val sinPhi = sin(phi)

            for (x in 0 until outWidth) {
                // Yaw theta from -PI to +PI centered on +X
                val uNorm = (x + 0.5f) / outWidth
                val theta = (uNorm - 0.5f) * twoPi
                val dx = cosPhi * cos(theta)
                val dy = -cosPhi * sin(theta)
                val dz = sinPhi

                val ax = abs(dx)
                val ay = abs(dy)
                val az = abs(dz)

                val faceIdx: Int
                val sc: Float
                val tc: Float
                val ma: Float
                if (ax >= ay && ax >= az) {
                    ma = ax
                    if (dx > 0f) {
                        faceIdx = FACE_POS_X
                        sc = -dy
                        tc = -dz
                    } else {
                        faceIdx = FACE_NEG_X
                        sc = dy
                        tc = -dz
                    }
                } else if (ay >= ax && ay >= az) {
                    ma = ay
                    if (dy > 0f) {
                        faceIdx = FACE_POS_Y
                        sc = dx
                        tc = -dz
                    } else {
                        faceIdx = FACE_NEG_Y
                        sc = -dx
                        tc = -dz
                    }
                } else {
                    ma = az
                    if (dz > 0f) {
                        faceIdx = FACE_POS_Z
                        sc = -dy
                        tc = dx
                    } else {
                        faceIdx = FACE_NEG_Z
                        sc = -dy
                        tc = -dx
                    }
                }

                val fu = ((sc / ma + 1f) * 0.5f).coerceIn(0f, 1f)
                val fv = ((tc / ma + 1f) * 0.5f).coerceIn(0f, 1f)
                rowArgb[x] = sampleBilinearArgb(faces[faceIdx], faceSize, fu, fv)
            }
            onRowArgb(y, rowArgb)
        }
    }

    private fun validateInputs(
        faces: List<ByteArray>,
        faceSize: Int,
        outWidth: Int,
        outHeight: Int,
    ) {
        require(faces.size == 6) { "Expected 6 cubemap faces, got ${faces.size}" }
        require(faceSize > 0 && outWidth > 0 && outHeight > 0) { "Dimensions must be positive" }
        val expectedBytes = faceSize * faceSize * 4
        for (i in 0 until 6) {
            require(faces[i].size >= expectedBytes) { "Cubemap face $i too small (${faces[i].size} < $expectedBytes)" }
        }
    }

    private fun sampleBilinearArgb(
        face: ByteArray,
        size: Int,
        u: Float,
        v: Float,
    ): Int {
        val fx = u * (size - 1)
        val fy = v * (size - 1)
        val x0 = fx.toInt().coerceIn(0, size - 1)
        val y0 = fy.toInt().coerceIn(0, size - 1)
        val x1 = (x0 + 1).coerceAtMost(size - 1)
        val y1 = (y0 + 1).coerceAtMost(size - 1)
        val wx = fx - x0
        val wy = fy - y0

        val i00 = (y0 * size + x0) * 4
        val i10 = (y0 * size + x1) * 4
        val i01 = (y1 * size + x0) * 4
        val i11 = (y1 * size + x1) * 4

        val w00 = (1f - wx) * (1f - wy)
        val w10 = wx * (1f - wy)
        val w01 = (1f - wx) * wy
        val w11 = wx * wy

        val r = blendChannel(face, i00, i10, i01, i11, 0, w00, w10, w01, w11)
        val g = blendChannel(face, i00, i10, i01, i11, 1, w00, w10, w01, w11)
        val b = blendChannel(face, i00, i10, i01, i11, 2, w00, w10, w01, w11)
        val a = blendChannel(face, i00, i10, i01, i11, 3, w00, w10, w01, w11)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun blendChannel(
        face: ByteArray,
        i00: Int,
        i10: Int,
        i01: Int,
        i11: Int,
        channelOffset: Int,
        w00: Float,
        w10: Float,
        w01: Float,
        w11: Float,
    ): Int {
        val v00 = face[i00 + channelOffset].toInt() and 0xFF
        val v10 = face[i10 + channelOffset].toInt() and 0xFF
        val v01 = face[i01 + channelOffset].toInt() and 0xFF
        val v11 = face[i11 + channelOffset].toInt() and 0xFF
        return (v00 * w00 + v10 * w10 + v01 * w01 + v11 * w11 + 0.5f).toInt().coerceIn(0, 255)
    }

    /**
     * Build standard Google Photo Sphere (`GPano`) XMP XML packet so Google Photos, Flickr,
     * and VR viewers recognize the exported JPEG as an interactive 360° panorama.
     */
    fun buildGpanoXmp(width: Int, height: Int, headingDegrees: Float = 0f): String = """<x:xmpmeta xmlns:x="adobe:ns:meta/">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about="" xmlns:GPano="http://ns.google.com/photos/1.0/panorama/">
      <GPano:ProjectionType>equirectangular</GPano:ProjectionType>
      <GPano:UsePanoramaViewer>True</GPano:UsePanoramaViewer>
      <GPano:FullPanoWidthPixels>$width</GPano:FullPanoWidthPixels>
      <GPano:FullPanoHeightPixels>$height</GPano:FullPanoHeightPixels>
      <GPano:CroppedAreaImageWidthPixels>$width</GPano:CroppedAreaImageWidthPixels>
      <GPano:CroppedAreaImageHeightPixels>$height</GPano:CroppedAreaImageHeightPixels>
      <GPano:CroppedAreaLeftPixels>0</GPano:CroppedAreaLeftPixels>
      <GPano:CroppedAreaTopPixels>0</GPano:CroppedAreaTopPixels>
      <GPano:PoseHeadingDegrees>${String.format(Locale.ROOT, "%.1f", headingDegrees)}</GPano:PoseHeadingDegrees>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>"""

    /**
     * Inject an APP1 XMP segment carrying [xmpXml] immediately after the JPEG SOI (`0xFFD8`)
     * marker so standard photo apps detect the 360° panorama automatically.
     */
    fun injectXmpIntoJpeg(jpegBytes: ByteArray, xmpXml: String): ByteArray {
        if (jpegBytes.size < 2 || jpegBytes[0] != 0xFF.toByte() || jpegBytes[1] != 0xD8.toByte()) {
            return jpegBytes
        }
        val header = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.US_ASCII)
        val payload = xmpXml.toByteArray(Charsets.UTF_8)
        val segLen = 2 + header.size + payload.size
        if (segLen > 0xFFFF) return jpegBytes

        val out = ByteArray(jpegBytes.size + 2 + segLen)
        out[0] = jpegBytes[0]
        out[1] = jpegBytes[1]
        out[2] = 0xFF.toByte()
        out[3] = 0xE1.toByte() // APP1
        out[4] = ((segLen ushr 8) and 0xFF).toByte()
        out[5] = (segLen and 0xFF).toByte()
        header.copyInto(out, 6)
        payload.copyInto(out, 6 + header.size)
        jpegBytes.copyInto(out, 6 + header.size + payload.size, 2, jpegBytes.size)
        return out
    }
}
