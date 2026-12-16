package app.linkpoint.viewer.world

import android.app.Activity
import android.content.ClipData
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.image.EquirectangularStitcher
import app.linkpoint.core.image.J2kEncodeOptions
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.core.util.XmlSupport
import app.linkpoint.viewer.ui.AssetUploadLogic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

enum class SnapshotFormat(val label: String, val mime: String, val ext: String) {
    JPEG("JPEG", "image/jpeg", "jpg"),
    PNG("PNG", "image/png", "png"),
}

enum class SnapshotResolution(val label: String, val width: Int, val height: Int) {
    NATIVE("Screen", 0, 0),
    HD_1080P("1080p", 1920, 1080),
    SQUARE_1080("1:1 Square", 1080, 1080),
    HI_RES_2K("Hi-Res 2K", 2048, 2048),
}

enum class SnapshotFramingMode(val label: String) {
    CROP("Crop"),
    FIT("Fit"),
}

data class CropRect(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
)

data class FitPlacement(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
)

data class SnapshotJ2kPayload(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val wasResizedForPot: Boolean,
)

data class CapturedSnapshot(
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int,
    val thumbnailDataUri: String,
    val mimeType: String = "image/jpeg",
    val sourceLabel: String = "3D Viewport Snapshot",
)

/**
 * Attribution and location metadata attached to an exported or shared snapshot.
 * Location and photographer fields are gated behind [includeLocation] and
 * [includePhotographer] so private parcels and resident names are never leaked unintentionally.
 */
data class SnapshotMetadata(
    val regionName: String? = null,
    val parcelName: String? = null,
    val x: Int? = null,
    val y: Int? = null,
    val z: Int? = null,
    val photographerName: String? = null,
    val description: String? = null,
    val includeLocation: Boolean = true,
    val includePhotographer: Boolean = false,
    val capturedAt: Instant = Instant.now(),
) {
    fun effectiveRegionName(): String? = if (includeLocation) regionName?.trim()?.takeIf { it.isNotEmpty() } else null

    fun effectiveParcelName(): String? = if (includeLocation) parcelName?.trim()?.takeIf { it.isNotEmpty() } else null

    fun effectivePhotographerName(): String? = if (includePhotographer) photographerName?.trim()?.takeIf { it.isNotEmpty() } else null

    fun effectiveDescription(): String? = description?.trim()?.takeIf { it.isNotEmpty() }

    fun effectiveSlurl(): String? = if (includeLocation) SnapshotCapture.buildSlurl(regionName, x, y, z) else null

    fun effectiveCoordinatesLabel(): String? {
        if (!includeLocation || effectiveRegionName() == null) return null
        val cx = (x ?: SlurlParser.DEFAULT_X).coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val cy = (y ?: SlurlParser.DEFAULT_Y).coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val cz = (z ?: SnapshotCapture.DEFAULT_SLURL_Z).coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z)
        return "$cx, $cy, $cz"
    }

    fun hasAnyAttribution(): Boolean = effectiveRegionName() != null ||
        effectiveParcelName() != null ||
        effectivePhotographerName() != null ||
        effectiveDescription() != null
}

/** Result of writing a rendered snapshot to the FileProvider `shared/` cache directory. */
data class PreparedShareSnapshot(
    val file: File,
    val uri: Uri,
    val mimeType: String,
    val caption: String?,
)

/**
 * Captures 2D snapshots and 360-degree equirectangular panoramic snapshots (with Google Photo Sphere
 * `GPano` XMP metadata) from the Filament [SurfaceView] and saves them cleanly via [MediaStore]
 * into `Pictures/Linkpoint` (zero storage permissions required on Android 10+).
 */
object SnapshotCapture {

    private const val MAX_ENDPOINT_THUMBNAIL_RAW_BYTES = 28 * 1024
    private const val ASPECT_EPSILON = 1e-3
    internal const val DEFAULT_SLURL_Z = 25
    internal const val SHARED_SNAPSHOT_DIR_NAME = "shared"
    internal const val SHARED_SNAPSHOT_FILE_PREFIX = "snapshot_share_"
    internal const val DEFAULT_MAX_SHARED_SNAPSHOT_FILES = 10
    internal const val DEFAULT_MAX_SHARED_SNAPSHOT_AGE_MS = 24L * 60L * 60L * 1000L
    private const val EXIF_SOFTWARE_NAME = "Linkpoint"
    private val snapshotTimestampFmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)
    private val exifDateTimeFmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US)

    /**
     * Format a canonical web SLURL (`https://maps.secondlife.com/secondlife/<Region>/<x>/<y>/<z>`)
     * using RFC 3986 percent-encoding for the region path segment. Returns null if [regionName] is blank.
     */
    fun buildSlurl(
        regionName: String?,
        x: Int? = null,
        y: Int? = null,
        z: Int? = null,
    ): String? {
        val cleanRegion = regionName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val encodedRegion = encodeSlurlPathSegment(cleanRegion)
        val cx = (x ?: SlurlParser.DEFAULT_X).coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val cy = (y ?: SlurlParser.DEFAULT_Y).coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val cz = (z ?: DEFAULT_SLURL_Z).coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z)
        return "https://maps.secondlife.com/secondlife/$encodedRegion/$cx/$cy/$cz"
    }

    private fun encodeSlurlPathSegment(segment: String): String {
        val bytes = segment.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            val isUnreserved = (v in 'A'.code..'Z'.code) ||
                (v in 'a'.code..'z'.code) ||
                (v in '0'.code..'9'.code) ||
                v == '-'.code || v == '.'.code || v == '_'.code || v == '~'.code
            if (isUnreserved) {
                sb.append(v.toChar())
            } else {
                sb.append('%')
                sb.append(HEX_DIGITS[v ushr 4])
                sb.append(HEX_DIGITS[v and 0x0F])
            }
        }
        return sb.toString()
    }

    private val HEX_DIGITS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'A', 'B', 'C', 'D', 'E', 'F',
    )

    /**
     * Build an optional share caption (`Intent.EXTRA_TEXT`) containing the parcel/region and SLURL.
     * Returns null when [metadata] is null or location sharing is disabled.
     */
    fun buildShareCaption(metadata: SnapshotMetadata?): String? {
        if (metadata == null || !metadata.includeLocation) return null
        val slurl = metadata.effectiveSlurl() ?: return null
        val region = metadata.effectiveRegionName()
        val parcel = metadata.effectiveParcelName()
        val locationHeader = when {
            parcel != null && region != null && !parcel.equals(region, ignoreCase = true) -> "$parcel — $region"
            region != null -> region
            parcel != null -> parcel
            else -> null
        }
        return if (locationHeader != null) "$locationHeader\n$slurl" else slurl
    }

    /**
     * Build an XMP XML packet carrying Second Life region, parcel, SLURL, optional photographer
     * attribution, and optional Google Photo Sphere (`GPano`) tags for 360° panoramas.
     */
    fun buildSnapshotXmp(
        metadata: SnapshotMetadata?,
        gpanoWidth: Int? = null,
        gpanoHeight: Int? = null,
        headingDegrees: Float = 0f,
    ): String {
        val region = metadata?.effectiveRegionName()
        val parcel = metadata?.effectiveParcelName()
        val slurl = metadata?.effectiveSlurl()
        val coords = metadata?.effectiveCoordinatesLabel()
        val photographer = metadata?.effectivePhotographerName()
        val desc = buildMetadataSummary(metadata)
        val hasGpano = gpanoWidth != null && gpanoHeight != null && gpanoWidth > 0 && gpanoHeight > 0

        return buildString {
            appendLine("""<x:xmpmeta xmlns:x="adobe:ns:meta/">""")
            appendLine("""  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">""")
            append("""    <rdf:Description rdf:about="" """)
            append("""xmlns:dc="http://purl.org/dc/elements/1.1/" """)
            append("""xmlns:xmp="http://ns.adobe.com/xap/1.0/" """)
            append("""xmlns:sl="http://secondlife.com/ns/snapshot/1.0/"""")
            if (hasGpano) {
                append(""" xmlns:GPano="http://ns.google.com/photos/1.0/panorama/"""")
            }
            appendLine(">")
            appendLine("""      <xmp:CreatorTool>$EXIF_SOFTWARE_NAME</xmp:CreatorTool>""")
            if (desc != null) {
                appendLine("""      <dc:description><rdf:Alt><rdf:li xml:lang="x-default">${XmlSupport.escapeXml(desc, escapeQuotes = true)}</rdf:li></rdf:Alt></dc:description>""")
            }
            if (photographer != null) {
                appendLine("""      <dc:creator><rdf:Seq><rdf:li>${XmlSupport.escapeXml(photographer, escapeQuotes = true)}</rdf:li></rdf:Seq></dc:creator>""")
            }
            if (region != null) {
                appendLine("""      <sl:Region>${XmlSupport.escapeXml(region, escapeQuotes = true)}</sl:Region>""")
            }
            if (parcel != null) {
                appendLine("""      <sl:Parcel>${XmlSupport.escapeXml(parcel, escapeQuotes = true)}</sl:Parcel>""")
            }
            if (slurl != null) {
                appendLine("""      <sl:Slurl>${XmlSupport.escapeXml(slurl, escapeQuotes = true)}</sl:Slurl>""")
            }
            if (coords != null) {
                appendLine("""      <sl:Coordinates>${XmlSupport.escapeXml(coords, escapeQuotes = true)}</sl:Coordinates>""")
            }
            if (hasGpano) {
                appendLine("""      <GPano:ProjectionType>equirectangular</GPano:ProjectionType>""")
                appendLine("""      <GPano:UsePanoramaViewer>True</GPano:UsePanoramaViewer>""")
                appendLine("""      <GPano:FullPanoWidthPixels>$gpanoWidth</GPano:FullPanoWidthPixels>""")
                appendLine("""      <GPano:FullPanoHeightPixels>$gpanoHeight</GPano:FullPanoHeightPixels>""")
                appendLine("""      <GPano:CroppedAreaImageWidthPixels>$gpanoWidth</GPano:CroppedAreaImageWidthPixels>""")
                appendLine("""      <GPano:CroppedAreaImageHeightPixels>$gpanoHeight</GPano:CroppedAreaImageHeightPixels>""")
                appendLine("""      <GPano:CroppedAreaLeftPixels>0</GPano:CroppedAreaLeftPixels>""")
                appendLine("""      <GPano:CroppedAreaTopPixels>0</GPano:CroppedAreaTopPixels>""")
                appendLine("""      <GPano:PoseHeadingDegrees>${String.format(Locale.US, "%.1f", headingDegrees)}</GPano:PoseHeadingDegrees>""")
            }
            appendLine("    </rdf:Description>")
            appendLine("  </rdf:RDF>")
            append("</x:xmpmeta>")
        }
    }

    private fun buildMetadataSummary(metadata: SnapshotMetadata?): String? {
        if (metadata == null) return null
        val parts = mutableListOf<String>()
        metadata.effectiveDescription()?.let { parts += it }
        val parcel = metadata.effectiveParcelName()
        val region = metadata.effectiveRegionName()
        when {
            parcel != null && region != null && !parcel.equals(region, ignoreCase = true) -> parts += "$parcel — $region"
            region != null -> parts += region
            parcel != null -> parts += parcel
        }
        metadata.effectiveSlurl()?.let { parts += it }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" | ")
    }

    private fun buildExifUserCommentText(metadata: SnapshotMetadata): String? {
        val parts = mutableListOf<String>()
        metadata.effectiveRegionName()?.let { parts += "Region: $it" }
        metadata.effectiveParcelName()?.let { parts += "Parcel: $it" }
        metadata.effectiveSlurl()?.let { parts += "SLURL: $it" }
        metadata.effectivePhotographerName()?.let { parts += "Photographer: $it" }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    /**
     * Build a standards-compliant EXIF 2.32 APP1 segment (`0xFFE1` + `"Exif\0\0"` + little-endian TIFF)
     * carrying `ImageDescription`, `Software`, `DateTime`, optional `Artist`, and ExifIFD `UserComment`.
     */
    internal fun buildExifApp1Segment(metadata: SnapshotMetadata): ByteArray {
        val dateTimeStr = metadata.capturedAt.atZone(ZoneId.systemDefault()).format(exifDateTimeFmt)
        val imageDescription = buildMetadataSummary(metadata)
        val artist = metadata.effectivePhotographerName()
        val userComment = buildExifUserCommentText(metadata)

        // Collect IFD0 entries in strict ascending TIFF tag order.
        data class IfdEntry(val tag: Int, val type: Int, val count: Int, val data: ByteArray)

        val ifd0Entries = mutableListOf<IfdEntry>()
        if (imageDescription != null) {
            val bytes = (imageDescription + "\u0000").toByteArray(Charsets.UTF_8)
            ifd0Entries += IfdEntry(tag = 0x010E, type = 2, count = bytes.size, data = bytes)
        }
        run {
            val bytes = (EXIF_SOFTWARE_NAME + "\u0000").toByteArray(Charsets.US_ASCII)
            ifd0Entries += IfdEntry(tag = 0x0131, type = 2, count = bytes.size, data = bytes)
        }
        run {
            val bytes = (dateTimeStr + "\u0000").toByteArray(Charsets.US_ASCII)
            ifd0Entries += IfdEntry(tag = 0x0132, type = 2, count = bytes.size, data = bytes)
        }
        if (artist != null) {
            val bytes = (artist + "\u0000").toByteArray(Charsets.UTF_8)
            ifd0Entries += IfdEntry(tag = 0x013B, type = 2, count = bytes.size, data = bytes)
        }

        val hasExifSubIfd = userComment != null
        val ifd0Count = ifd0Entries.size + if (hasExifSubIfd) 1 else 0
        // TIFF header (8) + count (2) + entries (12 * n) + nextIFD (4)
        val ifd0DataStart = 8 + 2 + (ifd0Count * 12) + 4
        var cursor = ifd0DataStart
        val ifd0Offsets = IntArray(ifd0Entries.size)
        for (i in ifd0Entries.indices) {
            val size = ifd0Entries[i].data.size
            if (size > 4) {
                ifd0Offsets[i] = cursor
                cursor += size
                if (cursor % 2 != 0) cursor++
            }
        }
        val exifIfdOffset = cursor

        val tiff = ByteArrayOutputStream()
        fun writeU16Le(v: Int) {
            tiff.write(v and 0xFF)
            tiff.write((v ushr 8) and 0xFF)
        }
        fun writeU32Le(v: Int) {
            tiff.write(v and 0xFF)
            tiff.write((v ushr 8) and 0xFF)
            tiff.write((v ushr 16) and 0xFF)
            tiff.write((v ushr 24) and 0xFF)
        }

        // Little-endian TIFF header ("II", 42, IFD0 offset = 8)
        tiff.write('I'.code)
        tiff.write('I'.code)
        writeU16Le(42)
        writeU32Le(8)

        // IFD0
        writeU16Le(ifd0Count)
        for (i in ifd0Entries.indices) {
            val entry = ifd0Entries[i]
            writeU16Le(entry.tag)
            writeU16Le(entry.type)
            writeU32Le(entry.count)
            if (entry.data.size <= 4) {
                tiff.write(entry.data)
                repeat(4 - entry.data.size) { tiff.write(0) }
            } else {
                writeU32Le(ifd0Offsets[i])
            }
        }
        if (hasExifSubIfd) {
            writeU16Le(0x8769) // ExifIFDPointer
            writeU16Le(4) // LONG
            writeU32Le(1)
            writeU32Le(exifIfdOffset)
        }
        writeU32Le(0) // Next IFD = none

        // IFD0 out-of-line data
        for (entry in ifd0Entries) {
            if (entry.data.size > 4) {
                tiff.write(entry.data)
                if (entry.data.size % 2 != 0) tiff.write(0)
            }
        }

        // Exif Sub-IFD (UserComment)
        if (userComment != null) {
            val prefix = byteArrayOf('A'.code.toByte(), 'S'.code.toByte(), 'C'.code.toByte(), 'I'.code.toByte(), 'I'.code.toByte(), 0, 0, 0)
            val commentBytes = prefix + userComment.toByteArray(Charsets.UTF_8)
            val commentDataOffset = exifIfdOffset + 2 + 12 + 4
            writeU16Le(1) // 1 entry
            writeU16Le(0x9286) // UserComment
            writeU16Le(7) // UNDEFINED
            writeU32Le(commentBytes.size)
            writeU32Le(commentDataOffset)
            writeU32Le(0) // Next IFD
            tiff.write(commentBytes)
        }

        val tiffBytes = tiff.toByteArray()
        val exifHeader = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII)
        val segLen = 2 + exifHeader.size + tiffBytes.size
        if (segLen > 0xFFFF) return ByteArray(0)

        val segment = ByteArray(2 + segLen)
        segment[0] = 0xFF.toByte()
        segment[1] = 0xE1.toByte()
        segment[2] = ((segLen ushr 8) and 0xFF).toByte()
        segment[3] = (segLen and 0xFF).toByte()
        exifHeader.copyInto(segment, 4)
        tiffBytes.copyInto(segment, 4 + exifHeader.size)
        return segment
    }

    /**
     * Inject EXIF APP1 and XMP APP1 metadata segments into a JPEG byte array.
     * Preserves any leading JFIF APP0 segment (`0xFFE0`) and returns [jpegBytes] unchanged
     * if it is not a valid JPEG or no metadata/GPano tags are requested.
     */
    fun injectJpegMetadata(
        jpegBytes: ByteArray,
        metadata: SnapshotMetadata?,
        gpanoWidth: Int? = null,
        gpanoHeight: Int? = null,
        headingDegrees: Float = 0f,
    ): ByteArray {
        if (jpegBytes.size < 2 || jpegBytes[0] != 0xFF.toByte() || jpegBytes[1] != 0xD8.toByte()) {
            return jpegBytes
        }
        val hasGpano = gpanoWidth != null && gpanoHeight != null && gpanoWidth > 0 && gpanoHeight > 0
        val hasAttribution = metadata != null && metadata.hasAnyAttribution()
        if (!hasGpano && !hasAttribution) {
            return jpegBytes
        }

        // Insert right after an existing JFIF APP0 segment if present, otherwise right after SOI.
        var insertOffset = 2
        if (jpegBytes.size >= 6 &&
            jpegBytes[2] == 0xFF.toByte() &&
            jpegBytes[3] == 0xE0.toByte()
        ) {
            val app0Len = ((jpegBytes[4].toInt() and 0xFF) shl 8) or (jpegBytes[5].toInt() and 0xFF)
            if (app0Len >= 2 && 4 + app0Len <= jpegBytes.size) {
                insertOffset = 4 + app0Len
            }
        }

        val exifSeg = if (hasAttribution) buildExifApp1Segment(metadata) else ByteArray(0)
        val xmpXml = buildSnapshotXmp(metadata, gpanoWidth, gpanoHeight, headingDegrees)
        val xmpHeader = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.US_ASCII)
        val xmpPayload = xmpXml.toByteArray(Charsets.UTF_8)
        val xmpSegLen = 2 + xmpHeader.size + xmpPayload.size
        val xmpSeg = if (xmpSegLen <= 0xFFFF) {
            ByteArray(2 + xmpSegLen).apply {
                this[0] = 0xFF.toByte()
                this[1] = 0xE1.toByte()
                this[2] = ((xmpSegLen ushr 8) and 0xFF).toByte()
                this[3] = (xmpSegLen and 0xFF).toByte()
                xmpHeader.copyInto(this, 4)
                xmpPayload.copyInto(this, 4 + xmpHeader.size)
            }
        } else {
            ByteArray(0)
        }

        val out = ByteArray(jpegBytes.size + exifSeg.size + xmpSeg.size)
        jpegBytes.copyInto(out, 0, 0, insertOffset)
        var pos = insertOffset
        if (exifSeg.isNotEmpty()) {
            exifSeg.copyInto(out, pos)
            pos += exifSeg.size
        }
        if (xmpSeg.isNotEmpty()) {
            xmpSeg.copyInto(out, pos)
            pos += xmpSeg.size
        }
        jpegBytes.copyInto(out, pos, insertOffset, jpegBytes.size)
        return out
    }

    /**
     * Composite a subtle postcard attribution footer (region, parcel, SLURL, and optional
     * photographer credit) onto a copy of [source]. Never mutates [source]; callers must recycle
     * the returned bitmap if `result !== source`.
     */
    fun applyPostcardBadge(
        source: Bitmap,
        metadata: SnapshotMetadata?,
    ): Bitmap {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return source
        val width = source.width
        val height = source.height
        val out = createBitmap(width, height)
        val canvas = Canvas(out)
        canvas.drawBitmap(source, 0f, 0f, null)

        val region = metadata?.effectiveRegionName()
        val parcel = metadata?.effectiveParcelName()
        val slurl = metadata?.effectiveSlurl()
        val photographer = metadata?.effectivePhotographerName()

        val primaryText = when {
            parcel != null && region != null && !parcel.equals(region, ignoreCase = true) -> "$parcel · $region"
            region != null -> region
            parcel != null -> parcel
            photographer != null -> photographer
            else -> EXIF_SOFTWARE_NAME
        }
        val secondaryText = buildString {
            if (slurl != null) {
                append(slurl.removePrefix("https://"))
            }
            if (photographer != null && (region != null || parcel != null)) {
                if (isNotEmpty()) append("  ·  ")
                append(photographer)
            }
        }

        val barHeight = (height * 0.14f).coerceIn(36f, 168f).coerceAtMost(height * 0.35f)
        val barTop = height - barHeight
        val padH = (width * 0.028f).coerceIn(12f, 44f)
        val padBottom = (barHeight * 0.16f).coerceIn(6f, 24f)

        // Smooth translucent dark gradient backdrop for legibility on bright or dark scenes
        val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                barTop,
                0f,
                height.toFloat(),
                intArrayOf(0x000B1018, 0xB80B1018.toInt(), 0xE60B1018.toInt()),
                floatArrayOf(0f, 0.35f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, barTop, width.toFloat(), height.toFloat(), scrimPaint)

        // Subtle hairline accent at top of footer
        val hairlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x33FFFFFF
            strokeWidth = (height / 720f).coerceIn(1f, 2.5f)
        }
        canvas.drawLine(padH, barTop + (barHeight * 0.18f), width - padH, barTop + (barHeight * 0.18f), hairlinePaint)

        val titleSize = (barHeight * 0.29f).coerceIn(11f, 38f)
        val subtitleSize = (barHeight * 0.20f).coerceIn(9f, 24f)
        val brandSize = (barHeight * 0.19f).coerceIn(9f, 22f)

        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xB3E2E8F0.toInt()
            textSize = brandSize
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            letterSpacing = 0.08f
            textAlign = Paint.Align.RIGHT
        }
        val brandText = "LINKPOINT"
        val brandWidth = brandPaint.measureText(brandText)
        val maxTextWidth = (width - padH * 2f - brandWidth - padH * 0.75f).coerceAtLeast(width * 0.45f)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF8FAFC.toInt()
            textSize = titleSize
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setShadowLayer(2f, 0f, 1f, 0x80000000.toInt())
        }
        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xD9CBD5E1.toInt()
            textSize = subtitleSize
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            setShadowLayer(2f, 0f, 1f, 0x80000000.toInt())
        }

        val clippedTitle = ellipsizeToWidth(primaryText, titlePaint, maxTextWidth)
        val clippedSubtitle = if (secondaryText.isNotEmpty()) {
            ellipsizeToWidth(secondaryText, subtitlePaint, maxTextWidth)
        } else {
            ""
        }

        if (clippedSubtitle.isNotEmpty()) {
            val subBaseline = height - padBottom
            val titleBaseline = subBaseline - subtitleSize * 1.38f
            canvas.drawText(clippedTitle, padH, titleBaseline, titlePaint)
            canvas.drawText(clippedSubtitle, padH, subBaseline, subtitlePaint)
            canvas.drawText(brandText, width - padH, subBaseline, brandPaint)
        } else {
            val titleBaseline = height - padBottom - (barHeight * 0.10f)
            canvas.drawText(clippedTitle, padH, titleBaseline, titlePaint)
            canvas.drawText(brandText, width - padH, titleBaseline, brandPaint)
        }
        return out
    }

    private fun ellipsizeToWidth(text: String, paint: Paint, maxWidth: Float): String {
        if (maxWidth <= 0f || paint.measureText(text) <= maxWidth) return text
        val ellipsis = "…"
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + ellipsis) > maxWidth) {
            end--
        }
        return text.substring(0, end).trimEnd() + ellipsis
    }

    /**
     * Prune expired or excess temporary snapshot share files (`snapshot_share_*`) inside
     * `cacheDir/shared/` so repeated shares do not accumulate unbounded cache storage.
     * Unrelated files in `cacheDir/shared/` (such as calendar `.ics` exports) are preserved.
     */
    fun pruneSharedSnapshotCache(
        cacheDir: File,
        maxFiles: Int = DEFAULT_MAX_SHARED_SNAPSHOT_FILES,
        maxAgeMs: Long = DEFAULT_MAX_SHARED_SNAPSHOT_AGE_MS,
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        val sharedDir = File(cacheDir, SHARED_SNAPSHOT_DIR_NAME)
        if (!sharedDir.isDirectory) return 0
        val candidates = sharedDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith(SHARED_SNAPSHOT_FILE_PREFIX) }
            ?: return 0
        if (candidates.isEmpty()) return 0

        var deleted = 0
        val cutoff = nowMs - maxAgeMs.coerceAtLeast(0L)
        val remaining = mutableListOf<File>()
        for (file in candidates) {
            if (maxAgeMs >= 0L && file.lastModified() < cutoff) {
                if (file.delete()) deleted++
            } else {
                remaining += file
            }
        }
        val limit = maxFiles.coerceAtLeast(0)
        if (remaining.size > limit) {
            // Delete oldest files first
            remaining.sortBy { it.lastModified() }
            val excess = remaining.size - limit
            for (i in 0 until excess) {
                if (remaining[i].delete()) deleted++
            }
        }
        return deleted
    }

    /**
     * Render [bitmap] into encoded JPEG/PNG bytes with optional aspect-safe framing, postcard
     * attribution footer, and EXIF/XMP SLURL (or 360° GPano) metadata. Does NOT recycle [bitmap].
     */
    suspend fun renderSnapshotBytes(
        bitmap: Bitmap,
        format: SnapshotFormat = SnapshotFormat.JPEG,
        resolution: SnapshotResolution = SnapshotResolution.NATIVE,
        framingMode: SnapshotFramingMode = SnapshotFramingMode.CROP,
        metadata: SnapshotMetadata? = null,
        includePostcardBadge: Boolean = false,
        is360Panorama: Boolean = false,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): ByteArray? {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
        val effectiveResolution = clampResolutionForTier(resolution, deviceTier)
        return withContext(Dispatchers.Default) {
            val framed = if (is360Panorama) bitmap else frameBitmap(bitmap, effectiveResolution, framingMode, deviceTier)
            val rendered = if (includePostcardBadge && !is360Panorama) {
                applyPostcardBadge(framed, metadata)
            } else {
                framed
            }
            try {
                val baos = ByteArrayOutputStream()
                val compressFormat = when (format) {
                    SnapshotFormat.JPEG -> Bitmap.CompressFormat.JPEG
                    SnapshotFormat.PNG -> Bitmap.CompressFormat.PNG
                }
                rendered.compress(compressFormat, if (is360Panorama) 92 else 95, baos)
                val rawBytes = baos.toByteArray()
                if (format == SnapshotFormat.JPEG) {
                    injectJpegMetadata(
                        jpegBytes = rawBytes,
                        metadata = metadata,
                        gpanoWidth = if (is360Panorama) rendered.width else null,
                        gpanoHeight = if (is360Panorama) rendered.height else null,
                    )
                } else {
                    rawBytes
                }
            } finally {
                if (rendered !== framed && rendered !== bitmap && !rendered.isRecycled) {
                    rendered.recycle()
                }
                if (framed !== bitmap && !framed.isRecycled) {
                    framed.recycle()
                }
            }
        }
    }

    /**
     * Render and write a snapshot into the FileProvider `shared/` cache directory, prune old
     * cached share files, and return the [PreparedShareSnapshot] ready for [buildShareIntent].
     */
    suspend fun prepareShareSnapshotFile(
        context: Context,
        bitmap: Bitmap,
        format: SnapshotFormat = SnapshotFormat.JPEG,
        resolution: SnapshotResolution = SnapshotResolution.NATIVE,
        framingMode: SnapshotFramingMode = SnapshotFramingMode.CROP,
        fileNamePrefix: String? = null,
        metadata: SnapshotMetadata? = null,
        includePostcardBadge: Boolean = false,
        is360Panorama: Boolean = false,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): PreparedShareSnapshot? {
        val effectiveFormat = if (is360Panorama) SnapshotFormat.JPEG else format
        val bytes = renderSnapshotBytes(
            bitmap = bitmap,
            format = effectiveFormat,
            resolution = resolution,
            framingMode = framingMode,
            metadata = metadata,
            includePostcardBadge = includePostcardBadge,
            is360Panorama = is360Panorama,
            deviceTier = deviceTier,
        ) ?: return null

        val safePrefix = sanitizeFileNamePrefix(fileNamePrefix)
        val fileName = "${SHARED_SNAPSHOT_FILE_PREFIX}${safePrefix}_${timestamp()}.${effectiveFormat.ext}"
        val outFile = withContext(Dispatchers.IO) {
            val sharedDir = File(context.cacheDir, SHARED_SNAPSHOT_DIR_NAME)
            if (!sharedDir.exists()) {
                val created = sharedDir.mkdirs()
                if (!created && !sharedDir.isDirectory) return@withContext null
            }
            val file = File(sharedDir, fileName)
            file.writeBytes(bytes)
            val prunedCount = pruneSharedSnapshotCache(context.cacheDir)
            if (prunedCount < 0) return@withContext null
            file
        } ?: return null

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", outFile)
        val caption = buildShareCaption(metadata)
        return PreparedShareSnapshot(
            file = outFile,
            uri = uri,
            mimeType = effectiveFormat.mime,
            caption = caption,
        )
    }

    /**
     * Build a native Android share chooser (`Intent.createChooser` wrapping `Intent.ACTION_SEND`)
     * with `FLAG_GRANT_READ_URI_PERMISSION`, `ClipData` thumbnail URI, and optional `EXTRA_TEXT`.
     */
    fun buildShareIntent(
        uri: Uri,
        mimeType: String,
        caption: String?,
        chooserTitle: CharSequence,
        addNewTaskFlag: Boolean = false,
    ): Intent {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(null, uri)
            if (!caption.isNullOrBlank()) {
                putExtra(Intent.EXTRA_TEXT, caption)
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (addNewTaskFlag) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    /** Launch the native Android share sheet for a [PreparedShareSnapshot]. */
    fun launchShareIntent(
        context: Context,
        prepared: PreparedShareSnapshot,
        chooserTitle: CharSequence,
    ) {
        val chooser = buildShareIntent(
            uri = prepared.uri,
            mimeType = prepared.mimeType,
            caption = prepared.caption,
            chooserTitle = chooserTitle,
            addNewTaskFlag = context !is Activity,
        )
        context.startActivity(chooser)
    }

    /** Default inventory/file name for a newly captured snapshot (`Linkpoint Snapshot yyyyMMdd_HHmmss`). */
    fun defaultSnapshotName(now: Instant = Instant.now()): String = "Linkpoint Snapshot ${now.atZone(ZoneId.systemDefault()).format(snapshotTimestampFmt)}"

    /** Returns the snapshot resolution presets allowed for [deviceTier]. */
    fun allowedResolutions(deviceTier: DeviceTier): List<SnapshotResolution> = if (DeviceTierDefaults.forTier(deviceTier).allowHiRes2kSnapshot) {
        SnapshotResolution.entries
    } else {
        SnapshotResolution.entries.filter { it != SnapshotResolution.HI_RES_2K }
    }

    /** Defensively clamps [SnapshotResolution.HI_RES_2K] to [SnapshotResolution.HD_1080P] on constrained devices. */
    fun clampResolutionForTier(
        resolution: SnapshotResolution,
        deviceTier: DeviceTier,
    ): SnapshotResolution = if (!DeviceTierDefaults.forTier(deviceTier).allowHiRes2kSnapshot && resolution == SnapshotResolution.HI_RES_2K) {
        SnapshotResolution.HD_1080P
    } else {
        resolution
    }

    /** Resolve the pixel dimensions for [resolution] given a source viewport size. */
    fun computeTargetDimensions(
        srcWidth: Int,
        srcHeight: Int,
        resolution: SnapshotResolution,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): Pair<Int, Int> {
        val safeW = srcWidth.coerceAtLeast(1)
        val safeH = srcHeight.coerceAtLeast(1)
        val effectiveResolution = clampResolutionForTier(resolution, deviceTier)
        return if (effectiveResolution == SnapshotResolution.NATIVE || effectiveResolution.width <= 0 || effectiveResolution.height <= 0) {
            safeW to safeH
        } else {
            effectiveResolution.width to effectiveResolution.height
        }
    }

    /**
     * Compute the power-of-two `.j2c` dimensions that Second Life will receive for a snapshot at
     * [resolution], clamping proportionally to [maxDimension] before snapping to power-of-two so
     * wide or tall presets retain their aspect ratio.
     */
    fun computeJ2kUploadDimensions(
        srcWidth: Int,
        srcHeight: Int,
        resolution: SnapshotResolution,
        maxDimension: Int = J2kEncoder.SL_MAX_TEXTURE_DIMENSION,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): Pair<Int, Int> {
        val (targetW, targetH) = computeTargetDimensions(srcWidth, srcHeight, resolution, deviceTier)
        val clampedMax = maxDimension.coerceIn(4, J2kEncoder.SL_MAX_TEXTURE_DIMENSION)
        val longest = max(targetW, targetH)
        val (scaledW, scaledH) = if (longest > clampedMax) {
            val scale = clampedMax.toDouble() / longest.toDouble()
            (targetW * scale).roundToInt().coerceIn(1, clampedMax) to
                (targetH * scale).roundToInt().coerceIn(1, clampedMax)
        } else {
            targetW to targetH
        }
        return J2kEncoder.computeTargetDimensions(
            width = scaledW,
            height = scaledH,
            maxDimension = clampedMax,
            resizeToPowerOfTwo = true,
        )
    }

    /**
     * Compute the largest centered crop rectangle inside `[srcWidth] x [srcHeight]` whose aspect
     * ratio matches `[targetWidth] x [targetHeight]` without stretching.
     */
    fun computeCenterCropRect(
        srcWidth: Int,
        srcHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): CropRect {
        require(srcWidth > 0 && srcHeight > 0) { "Source dimensions must be positive (${srcWidth}x$srcHeight)" }
        require(targetWidth > 0 && targetHeight > 0) { "Target dimensions must be positive (${targetWidth}x$targetHeight)" }
        val srcRatio = srcWidth.toDouble() / srcHeight.toDouble()
        val targetRatio = targetWidth.toDouble() / targetHeight.toDouble()
        if (abs(srcRatio - targetRatio) <= ASPECT_EPSILON) {
            return CropRect(left = 0, top = 0, width = srcWidth, height = srcHeight)
        }
        return if (srcRatio > targetRatio) {
            val cropW = (srcHeight * targetRatio).roundToInt().coerceIn(1, srcWidth)
            val left = ((srcWidth - cropW) / 2).coerceAtLeast(0)
            CropRect(left = left, top = 0, width = cropW, height = srcHeight)
        } else {
            val cropH = (srcWidth / targetRatio).roundToInt().coerceIn(1, srcHeight)
            val top = ((srcHeight - cropH) / 2).coerceAtLeast(0)
            CropRect(left = 0, top = top, width = srcWidth, height = cropH)
        }
    }

    /**
     * Compute the centered aspect-preserving placement for fitting `[srcWidth] x [srcHeight]`
     * inside `[targetWidth] x [targetHeight]` with letterboxing/pillarboxing.
     */
    fun computeFitPlacement(
        srcWidth: Int,
        srcHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): FitPlacement {
        require(srcWidth > 0 && srcHeight > 0) { "Source dimensions must be positive (${srcWidth}x$srcHeight)" }
        require(targetWidth > 0 && targetHeight > 0) { "Target dimensions must be positive (${targetWidth}x$targetHeight)" }
        val srcRatio = srcWidth.toDouble() / srcHeight.toDouble()
        val targetRatio = targetWidth.toDouble() / targetHeight.toDouble()
        val (fitW, fitH) = if (srcRatio > targetRatio) {
            targetWidth to (targetWidth / srcRatio).roundToInt().coerceIn(1, targetHeight)
        } else {
            (targetHeight * srcRatio).roundToInt().coerceIn(1, targetWidth) to targetHeight
        }
        val left = ((targetWidth - fitW) / 2).coerceAtLeast(0)
        val top = ((targetHeight - fitH) / 2).coerceAtLeast(0)
        return FitPlacement(left = left, top = top, width = fitW, height = fitH)
    }

    /**
     * Frame [source] into [resolution] using aspect-preserving [framingMode] (`Crop` or `Fit`).
     * Returns [source] directly when dimensions already match; callers must only recycle the
     * returned bitmap if `result !== source`.
     */
    fun frameBitmap(
        source: Bitmap,
        resolution: SnapshotResolution,
        framingMode: SnapshotFramingMode = SnapshotFramingMode.CROP,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): Bitmap {
        val (targetW, targetH) = computeTargetDimensions(source.width, source.height, resolution, deviceTier)
        return frameBitmapToDimensions(source, targetW, targetH, framingMode)
    }

    /**
     * Frame [source] to `[targetWidth] x [targetHeight]` using aspect-preserving [framingMode].
     * Recycles any intermediate cropped/scaled bitmap it allocates.
     */
    fun frameBitmapToDimensions(
        source: Bitmap,
        targetWidth: Int,
        targetHeight: Int,
        framingMode: SnapshotFramingMode = SnapshotFramingMode.CROP,
    ): Bitmap {
        val srcW = source.width
        val srcH = source.height
        if (targetWidth <= 0 || targetHeight <= 0 || (targetWidth == srcW && targetHeight == srcH)) {
            return source
        }
        return when (framingMode) {
            SnapshotFramingMode.CROP -> {
                val crop = computeCenterCropRect(srcW, srcH, targetWidth, targetHeight)
                val cropped = if (crop.left == 0 && crop.top == 0 && crop.width == srcW && crop.height == srcH) {
                    source
                } else {
                    Bitmap.createBitmap(source, crop.left, crop.top, crop.width, crop.height)
                }
                val scaled = if (cropped.width == targetWidth && cropped.height == targetHeight) {
                    cropped
                } else {
                    cropped.scale(targetWidth, targetHeight)
                }
                if (cropped !== source && cropped !== scaled && !cropped.isRecycled) {
                    cropped.recycle()
                }
                scaled
            }

            SnapshotFramingMode.FIT -> {
                val fit = computeFitPlacement(srcW, srcH, targetWidth, targetHeight)
                val scaled = if (srcW == fit.width && srcH == fit.height) {
                    source
                } else {
                    source.scale(fit.width, fit.height)
                }
                val out = createBitmap(targetWidth, targetHeight)
                val canvas = Canvas(out)
                canvas.drawColor(Color.BLACK)
                canvas.drawBitmap(scaled, fit.left.toFloat(), fit.top.toFloat(), null)
                if (scaled !== source && !scaled.isRecycled) {
                    scaled.recycle()
                }
                out
            }
        }
    }

    /**
     * Pure-JVM helper that encodes ARGB [pixels] into a power-of-two ISO 15444-1 JPEG2000 (`.j2c`)
     * codestream via [AssetUploadLogic.encodeImagePixelsToJ2c] and [J2kEncoder.encode].
     */
    fun encodeArgbPixelsToJ2c(
        pixels: IntArray,
        width: Int,
        height: Int,
        maxDimension: Int = J2kEncoder.SL_MAX_TEXTURE_DIMENSION,
    ): SnapshotJ2kPayload {
        require(width > 0 && height > 0) { "Dimensions must be positive (${width}x$height)" }
        require(pixels.size >= width * height) { "Pixel array too small: ${pixels.size} < ${width * height}" }
        val rgb = ByteArray(width * height * 3)
        var dst = 0
        val count = width * height
        for (i in 0 until count) {
            val px = pixels[i]
            rgb[dst++] = ((px ushr 16) and 0xFF).toByte()
            rgb[dst++] = ((px ushr 8) and 0xFF).toByte()
            rgb[dst++] = (px and 0xFF).toByte()
        }
        val inspection = AssetUploadLogic.encodeImagePixelsToJ2c(
            sourceBytes = rgb,
            fileName = "snapshot.j2c",
            widthPx = width,
            heightPx = height,
            components = 3,
            pixels = rgb,
            options = J2kEncodeOptions(
                maxDimension = maxDimension.coerceIn(4, J2kEncoder.SL_MAX_TEXTURE_DIMENSION),
                resizeToPowerOfTwo = true,
            ),
        )
        val encodedBytes = inspection.encodedJ2cBytes
            ?: error("JPEG2000 encoder did not produce a .j2c codestream")
        return SnapshotJ2kPayload(
            bytes = encodedBytes,
            width = inspection.encodedWidthPx,
            height = inspection.encodedHeightPx,
            wasResizedForPot = inspection.wasResizedForPot,
        )
    }

    /**
     * Frame [bitmap] with [resolution] and [framingMode], clamp proportionally within
     * [maxDimension], and encode into a power-of-two `.j2c` codestream on [Dispatchers.Default].
     */
    suspend fun encodeBitmapToJ2c(
        bitmap: Bitmap,
        resolution: SnapshotResolution,
        framingMode: SnapshotFramingMode = SnapshotFramingMode.CROP,
        maxDimension: Int = J2kEncoder.SL_MAX_TEXTURE_DIMENSION,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): SnapshotJ2kPayload = withContext(Dispatchers.Default) {
        require(!bitmap.isRecycled) { "Snapshot bitmap has already been recycled" }
        val (targetW, targetH) = computeTargetDimensions(bitmap.width, bitmap.height, resolution, deviceTier)
        val clampedMax = maxDimension.coerceIn(4, J2kEncoder.SL_MAX_TEXTURE_DIMENSION)
        val longest = max(targetW, targetH)
        val (uploadFrameW, uploadFrameH) = if (longest > clampedMax) {
            val scale = clampedMax.toDouble() / longest.toDouble()
            (targetW * scale).roundToInt().coerceIn(1, clampedMax) to
                (targetH * scale).roundToInt().coerceIn(1, clampedMax)
        } else {
            targetW to targetH
        }
        val framed = frameBitmapToDimensions(bitmap, uploadFrameW, uploadFrameH, framingMode)
        try {
            val w = framed.width
            val h = framed.height
            val pixels = IntArray(w * h)
            framed.getPixels(pixels, 0, w, 0, 0, w, h)
            encodeArgbPixelsToJ2c(pixels = pixels, width = w, height = h, maxDimension = clampedMax)
        } finally {
            if (framed !== bitmap && !framed.isRecycled) {
                framed.recycle()
            }
        }
    }

    /**
     * Decode an existing [CapturedSnapshot.jpegBytes] buffer and encode it into a power-of-two
     * `.j2c` codestream via [encodeBitmapToJ2c] and [J2kEncoder], reusing the canonical snapshot
     * encoding pipeline without introducing a duplicate capture path.
     */
    suspend fun encodeJpegBytesToJ2c(
        jpegBytes: ByteArray,
        maxDimension: Int = 512,
    ): SnapshotJ2kPayload? = withContext(Dispatchers.Default) {
        if (jpegBytes.isEmpty()) return@withContext null
        val bmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size) ?: return@withContext null
        try {
            encodeBitmapToJ2c(
                bitmap = bmp,
                resolution = SnapshotResolution.NATIVE,
                framingMode = SnapshotFramingMode.FIT,
                maxDimension = maxDimension,
            )
        } finally {
            if (!bmp.isRecycled) {
                bmp.recycle()
            }
        }
    }

    /**
     * Save a frozen [bitmap] to `Pictures/Linkpoint` via [MediaStore] at full selected [resolution]
     * using aspect-preserving [framingMode], optional postcard badge, and EXIF/XMP SLURL metadata.
     * Does NOT recycle [bitmap].
     */
    suspend fun saveBitmapToDevice(
        context: Context,
        bitmap: Bitmap,
        format: SnapshotFormat = SnapshotFormat.JPEG,
        resolution: SnapshotResolution = SnapshotResolution.NATIVE,
        framingMode: SnapshotFramingMode = SnapshotFramingMode.CROP,
        fileNamePrefix: String? = null,
        metadata: SnapshotMetadata? = null,
        includePostcardBadge: Boolean = false,
        is360Panorama: Boolean = false,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): String? {
        val effectiveFormat = if (is360Panorama) SnapshotFormat.JPEG else format
        val bytes = renderSnapshotBytes(
            bitmap = bitmap,
            format = effectiveFormat,
            resolution = resolution,
            framingMode = framingMode,
            metadata = metadata,
            includePostcardBadge = includePostcardBadge,
            is360Panorama = is360Panorama,
            deviceTier = deviceTier,
        ) ?: return null
        val safePrefix = sanitizeFileNamePrefix(fileNamePrefix)
        return withContext(Dispatchers.IO) {
            saveImageToMediaStore(
                context = context,
                imageBytes = bytes,
                fileName = "$safePrefix.${effectiveFormat.ext}",
                mimeType = effectiveFormat.mime,
            )
        }
    }

    internal fun sanitizeFileNamePrefix(rawName: String?): String {
        val cleaned = rawName.orEmpty()
            .trim()
            .replace(Regex("""[^A-Za-z0-9._ -]+"""), "_")
            .replace(Regex("""\s+"""), "_")
            .trim('_', '.')
            .take(63)
        return cleaned.ifBlank { "Linkpoint_${timestamp()}" }
    }

    /** Capture one RGBA bitmap from [surfaceView] using PixelCopy, with aspect-preserving framing off the main thread. */
    suspend fun captureSurfaceBitmap(
        surfaceView: SurfaceView,
        targetWidth: Int = 0,
        targetHeight: Int = 0,
        framingMode: SnapshotFramingMode = SnapshotFramingMode.CROP,
    ): Bitmap? {
        val srcW = surfaceView.width
        val srcH = surfaceView.height
        if (srcW <= 0 || srcH <= 0 || !surfaceView.holder.surface.isValid) return null
        val bmp = createBitmap(srcW, srcH)
        val ok = suspendCancellableCoroutine<Boolean> { cont ->
            try {
                PixelCopy.request(
                    surfaceView,
                    bmp,
                    { code -> cont.resume(code == PixelCopy.SUCCESS) },
                    Handler(Looper.getMainLooper()),
                )
            } catch (_: Exception) {
                cont.resume(false)
            }
        }
        if (!ok) {
            bmp.recycle()
            return null
        }
        if (targetWidth > 0 && targetHeight > 0 && (targetWidth != srcW || targetHeight != srcH)) {
            return withContext(Dispatchers.Default) {
                val framed = frameBitmapToDimensions(bmp, targetWidth, targetHeight, framingMode)
                if (framed !== bmp && !bmp.isRecycled) {
                    bmp.recycle()
                }
                framed
            }
        }
        return bmp
    }

    /** Capture a 2D snapshot as encoded image bytes ([SnapshotFormat.JPEG] or [SnapshotFormat.PNG]). */
    suspend fun capture2dBytes(
        surfaceView: SurfaceView,
        format: SnapshotFormat = SnapshotFormat.JPEG,
        resolution: SnapshotResolution = SnapshotResolution.NATIVE,
        framingMode: SnapshotFramingMode = SnapshotFramingMode.CROP,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): ByteArray? {
        val effectiveResolution = clampResolutionForTier(resolution, deviceTier)
        val bmp = captureSurfaceBitmap(surfaceView, effectiveResolution.width, effectiveResolution.height, framingMode) ?: return null
        return withContext(Dispatchers.Default) {
            try {
                val baos = ByteArrayOutputStream()
                val compressFormat = when (format) {
                    SnapshotFormat.JPEG -> Bitmap.CompressFormat.JPEG
                    SnapshotFormat.PNG -> Bitmap.CompressFormat.PNG
                }
                bmp.compress(compressFormat, 95, baos)
                baos.toByteArray()
            } finally {
                bmp.recycle()
            }
        }
    }

    /**
     * Capture the live 3D viewport as both a high-resolution shareable JPEG (`<= 1280px` edge)
     * and a compact inline JPEG thumbnail data URI (`<= 28 KB` raw) suitable for bug reports.
     */
    suspend fun captureBugReportSnapshot(
        surfaceView: SurfaceView,
        maxEdgePx: Int = 1280,
        quality: Int = 82,
        thumbnailMaxEdgePx: Int = 320,
        thumbnailQuality: Int = 58,
    ): CapturedSnapshot? {
        val bmp = captureSurfaceBitmap(surfaceView) ?: return null
        return prepareSnapshotFromBitmap(
            bitmap = bmp,
            recycleSource = true,
            maxEdgePx = maxEdgePx,
            quality = quality,
            thumbnailMaxEdgePx = thumbnailMaxEdgePx,
            thumbnailQuality = thumbnailQuality,
            sourceLabel = "Live 3D Viewport",
        )
    }

    private inline fun <T> withUriInputStream(
        context: Context,
        uri: Uri,
        block: (InputStream) -> T,
    ): T? = try {
        context.contentResolver.openInputStream(uri)?.use(block)
    } catch (e: CancellationException) {
        throw e
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /**
     * Decode a user-selected Photo Picker (`PickVisualMedia`) URI into a shareable JPEG + compact
     * endpoint thumbnail without requiring broad storage permissions.
     */
    suspend fun loadSnapshotFromUri(
        context: Context,
        uri: Uri,
        maxEdgePx: Int = 1280,
        quality: Int = 82,
    ): CapturedSnapshot? = withContext(Dispatchers.IO) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsRead = withUriInputStream(context, uri) { input ->
            val _ = BitmapFactory.decodeStream(input, null, bounds)
            true
        }
        if (boundsRead != true) return@withContext null
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return@withContext null
        var sampleSize = 1
        while (maxOf(srcW / sampleSize, srcH / sampleSize) > maxEdgePx * 2) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = withUriInputStream(context, uri) { input ->
            BitmapFactory.decodeStream(input, null, opts)
        } ?: return@withContext null
        prepareSnapshotFromBitmap(
            bitmap = decoded,
            recycleSource = true,
            maxEdgePx = maxEdgePx,
            quality = quality,
            sourceLabel = "Attached Image",
        )
    }

    suspend fun prepareSnapshotFromBitmap(
        bitmap: Bitmap,
        recycleSource: Boolean = false,
        maxEdgePx: Int = 1280,
        quality: Int = 82,
        thumbnailMaxEdgePx: Int = 320,
        thumbnailQuality: Int = 58,
        sourceLabel: String = "3D Viewport Snapshot",
    ): CapturedSnapshot? = withContext(Dispatchers.Default) {
        var displayBmp: Bitmap? = null
        var thumbBmp: Bitmap? = null
        try {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return@withContext null
            displayBmp = scaleDownPreservingAspect(bitmap, maxEdgePx)
            val fullBytes = compressJpeg(displayBmp, quality)

            var edge = thumbnailMaxEdgePx
            var q = thumbnailQuality
            var thumbBytes = ByteArray(0)
            while (edge >= 120) {
                val candidate = scaleDownPreservingAspect(displayBmp, edge)
                if (thumbBmp !== candidate && thumbBmp != null && thumbBmp !== displayBmp && thumbBmp !== bitmap) {
                    thumbBmp.recycle()
                }
                thumbBmp = candidate
                thumbBytes = compressJpeg(candidate, q)
                if (thumbBytes.size <= MAX_ENDPOINT_THUMBNAIL_RAW_BYTES) break
                if (q > 42) {
                    q -= 10
                } else {
                    edge = (edge * 3) / 4
                }
            }
            val thumbDataUri = if (thumbBytes.isNotEmpty()) {
                "data:image/jpeg;base64," + Base64.encodeToString(thumbBytes, Base64.NO_WRAP)
            } else {
                ""
            }
            CapturedSnapshot(
                jpegBytes = fullBytes,
                width = displayBmp.width,
                height = displayBmp.height,
                thumbnailDataUri = thumbDataUri,
                mimeType = "image/jpeg",
                sourceLabel = sourceLabel,
            )
        } finally {
            if (thumbBmp != null && thumbBmp !== displayBmp && thumbBmp !== bitmap && !thumbBmp.isRecycled) {
                thumbBmp.recycle()
            }
            if (displayBmp != null && displayBmp !== bitmap && !displayBmp.isRecycled) {
                displayBmp.recycle()
            }
            if (recycleSource && !bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private fun scaleDownPreservingAspect(src: Bitmap, maxEdgePx: Int): Bitmap {
        val w = src.width
        val h = src.height
        val longest = maxOf(w, h)
        if (maxEdgePx <= 0 || longest <= maxEdgePx) return src
        val ratio = maxEdgePx.toFloat() / longest.toFloat()
        val dstW = (w * ratio).roundToInt().coerceAtLeast(1)
        val dstH = (h * ratio).roundToInt().coerceAtLeast(1)
        return src.scale(dstW, dstH)
    }

    private fun compressJpeg(bmp: Bitmap, quality: Int): ByteArray {
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(25, 100), baos)
        return baos.toByteArray()
    }

    /** Save an already-encoded JPEG snapshot into `Pictures/Linkpoint` via MediaStore. */
    suspend fun saveJpegBytesToPictures(
        context: Context,
        jpegBytes: ByteArray,
        fileName: String = "Linkpoint_${timestamp()}.jpg",
    ): String? = saveSnapshotBytesToPictures(
        context = context,
        imageBytes = jpegBytes,
        format = SnapshotFormat.JPEG,
        fileName = fileName,
    )

    /** Save already-encoded 2D snapshot bytes ([SnapshotFormat.JPEG] or [SnapshotFormat.PNG]) into `Pictures/Linkpoint`. */
    suspend fun saveSnapshotBytesToPictures(
        context: Context,
        imageBytes: ByteArray,
        format: SnapshotFormat,
        fileName: String = "Linkpoint_${timestamp()}.${format.ext}",
    ): String? = withContext(Dispatchers.IO) {
        saveImageToMediaStore(
            context = context,
            imageBytes = imageBytes,
            fileName = fileName,
            mimeType = format.mime,
        )
    }

    /** Save a 2D JPEG or PNG snapshot to `Pictures/Linkpoint` via MediaStore. Returns display filename or null. */
    suspend fun save2dSnapshot(
        context: Context,
        surfaceView: SurfaceView,
        format: SnapshotFormat = SnapshotFormat.JPEG,
        resolution: SnapshotResolution = SnapshotResolution.NATIVE,
        metadata: SnapshotMetadata? = null,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): String? {
        val rawBytes = capture2dBytes(surfaceView, format, resolution, deviceTier = deviceTier) ?: return null
        val bytes = if (format == SnapshotFormat.JPEG && metadata != null) {
            withContext(Dispatchers.Default) {
                injectJpegMetadata(rawBytes, metadata)
            }
        } else {
            rawBytes
        }
        return withContext(Dispatchers.IO) {
            saveImageToMediaStore(
                context = context,
                imageBytes = bytes,
                fileName = "Linkpoint_${timestamp()}.${format.ext}",
                mimeType = format.mime,
            )
        }
    }

    /**
     * Stitch 6 captured square cubemap bitmaps (`+X, -X, +Y, -Y, +Z, -Z`) into a 2:1
     * equirectangular [Bitmap], recycling each input face bitmap immediately after extracting
     * its pixels and streaming stitched rows directly into the destination bitmap.
     */
    suspend fun stitch360PanoramaBitmap(
        faces: Array<Bitmap>,
        outWidth: Int = DeviceTierDefaults.DEFAULT_PANORAMA_OUTPUT_WIDTH,
        outHeight: Int = DeviceTierDefaults.DEFAULT_PANORAMA_OUTPUT_HEIGHT,
    ): Bitmap? = withContext(Dispatchers.Default) {
        if (faces.size != 6 || outWidth <= 0 || outHeight <= 0 || faces.any { it.isRecycled }) {
            return@withContext null
        }
        var outBmp: Bitmap? = null
        try {
            val faceSize = faces.minOf { minOf(it.width, it.height) }.coerceAtLeast(16)
            val scratchPixels = IntArray(faceSize * faceSize)
            val rgbaFaces = ArrayList<ByteArray>(6)
            for (idx in 0 until 6) {
                val face = faces[idx]
                val rgba = bitmapCenterSquareToRgba(face, faceSize, scratchPixels)
                if (!face.isRecycled) {
                    face.recycle()
                }
                val _ = rgbaFaces.add(rgba)
            }
            val destination = createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
            outBmp = destination
            EquirectangularStitcher.stitchRowsArgb(rgbaFaces, faceSize, outWidth, outHeight) { y, rowArgb ->
                destination.setPixels(rowArgb, 0, outWidth, 0, y, outWidth, 1)
            }
            destination
        } catch (t: Throwable) {
            outBmp?.let { bmp -> if (!bmp.isRecycled) bmp.recycle() }
            throw t
        } finally {
            for (f in faces) {
                if (!f.isRecycled) f.recycle()
            }
        }
    }

    /**
     * Stitch 6 captured square cubemap bitmaps (`+X, -X, +Y, -Y, +Z, -Z`) into a 2:1
     * equirectangular JPEG with Google Photo Sphere (`GPano`) and optional SLURL EXIF/XMP metadata
     * and save via MediaStore.
     */
    suspend fun stitchAndSave360Panorama(
        context: Context,
        faces: Array<Bitmap>,
        outWidth: Int = DeviceTierDefaults.DEFAULT_PANORAMA_OUTPUT_WIDTH,
        outHeight: Int = DeviceTierDefaults.DEFAULT_PANORAMA_OUTPUT_HEIGHT,
        metadata: SnapshotMetadata? = null,
    ): String? {
        val eqBmp = stitch360PanoramaBitmap(faces, outWidth, outHeight) ?: return null
        return try {
            saveBitmapToDevice(
                context = context,
                bitmap = eqBmp,
                format = SnapshotFormat.JPEG,
                resolution = SnapshotResolution.NATIVE,
                fileNamePrefix = "Linkpoint_360_${timestamp()}",
                metadata = metadata,
                includePostcardBadge = false,
                is360Panorama = true,
            )
        } finally {
            if (!eqBmp.isRecycled) eqBmp.recycle()
        }
    }

    private fun bitmapCenterSquareToRgba(
        bmp: Bitmap,
        size: Int,
        scratchPixels: IntArray,
    ): ByteArray {
        val x0 = ((bmp.width - size) / 2).coerceAtLeast(0)
        val y0 = ((bmp.height - size) / 2).coerceAtLeast(0)
        bmp.getPixels(scratchPixels, 0, size, x0, y0, size, size)
        val out = ByteArray(size * size * 4)
        var dst = 0
        for (i in 0 until size * size) {
            val px = scratchPixels[i]
            out[dst++] = ((px ushr 16) and 0xFF).toByte()
            out[dst++] = ((px ushr 8) and 0xFF).toByte()
            out[dst++] = (px and 0xFF).toByte()
            out[dst++] = ((px ushr 24) and 0xFF).toByte()
        }
        return out
    }

    internal fun saveImageToMediaStore(
        context: Context,
        imageBytes: ByteArray,
        fileName: String,
        mimeType: String,
    ): String? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Linkpoint")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            val outputStream = resolver.openOutputStream(uri)
            if (outputStream == null) {
                deleteMediaStoreUriQuietly(resolver, uri)
                return null
            }
            outputStream.use { it.write(imageBytes) }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return fileName
        } catch (_: Exception) {
            deleteMediaStoreUriQuietly(resolver, uri)
            return null
        }
    }

    private fun deleteMediaStoreUriQuietly(
        resolver: ContentResolver,
        uri: Uri,
    ) {
        try {
            resolver.delete(uri, null, null)
        } catch (_: Exception) {
            // Best-effort cleanup so no IS_PENDING = 1 MediaStore row is orphaned.
        }
    }

    private fun timestamp(): String = Instant.now().atZone(ZoneId.systemDefault()).format(snapshotTimestampFmt)
}
