package app.linkpoint.viewer.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.world.SnapshotCapture
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotFramingMode
import app.linkpoint.viewer.world.SnapshotMetadata
import app.linkpoint.viewer.world.SnapshotResolution
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SnapshotShareAndMetadataTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File(relativePath),
            File("app/$relativePath"),
        )
        return candidates.first { it.isFile }.readText()
    }

    private fun createSolidBitmap(width: Int, height: Int, color: Int = Color.rgb(180, 200, 220)): Bitmap {
        val bmp = createBitmap(width, height)
        bmp.eraseColor(color)
        return bmp
    }

    private fun encodeSampleJpeg(width: Int = 64, height: Int = 36): ByteArray {
        val bmp = createSolidBitmap(width, height)
        return try {
            ByteArrayOutputStream().use { baos ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG, 90, baos))
                baos.toByteArray()
            }
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun buildSlurlEncodesRegionAndRoundTripsWithSlurlParser() {
        val slurl = SnapshotCapture.buildSlurl("Bay City - Morton", 128, 64, 25)
        assertEquals("https://maps.secondlife.com/secondlife/Bay%20City%20-%20Morton/128/64/25", slurl)

        val parsed = SlurlParser.parseUrl(slurl!!)
        assertNotNull("Formatted SLURL must parse back via SlurlParser", parsed)
        assertEquals("Bay City - Morton", parsed!!.region)
        assertEquals(128, parsed.x)
        assertEquals(64, parsed.y)
        assertEquals(25, parsed.z)

        // Coordinate clamping and defaults
        assertEquals(
            "https://maps.secondlife.com/secondlife/Ahern/128/128/25",
            SnapshotCapture.buildSlurl("Ahern"),
        )
        assertEquals(
            "https://maps.secondlife.com/secondlife/Ahern/0/255/4095",
            SnapshotCapture.buildSlurl("Ahern", -10, 999, 9999),
        )

        // Blank or null region returns null
        assertNull(SnapshotCapture.buildSlurl(null))
        assertNull(SnapshotCapture.buildSlurl("   "))
    }

    @Test
    fun buildShareCaptionRespectsPrivacyToggle() {
        val withLocation = SnapshotMetadata(
            regionName = "Da Boom",
            parcelName = "Sunset Pier",
            x = 100,
            y = 140,
            z = 26,
            includeLocation = true,
        )
        val caption = SnapshotCapture.buildShareCaption(withLocation)
        assertNotNull(caption)
        assertTrue(caption!!.contains("Sunset Pier — Da Boom"))
        assertTrue(caption.contains("https://maps.secondlife.com/secondlife/Da%20Boom/100/140/26"))

        val privateParcel = withLocation.copy(includeLocation = false)
        assertNull("Location caption must be omitted when includeLocation is false", SnapshotCapture.buildShareCaption(privateParcel))
    }

    @Test
    fun injectJpegMetadataWritesVerifiableExifAndXmpAndRespectsPrivacy() {
        val rawJpeg = encodeSampleJpeg()
        val metadata = SnapshotMetadata(
            regionName = "Bay City - Morton",
            parcelName = "Harbor Gallery & Cafe",
            x = 84,
            y = 192,
            z = 28,
            photographerName = "Aria Linden",
            description = "Golden hour reflection",
            includeLocation = true,
            includePhotographer = true,
            capturedAt = Instant.parse("2026-06-15T18:30:00Z"),
        )

        val tagged = SnapshotCapture.injectJpegMetadata(rawJpeg, metadata)
        assertTrue("Tagged JPEG must be larger than raw JPEG", tagged.size > rawJpeg.size)
        assertEquals(0xFF.toByte(), tagged[0])
        assertEquals(0xD8.toByte(), tagged[1])

        // Decodable as a valid JPEG image
        val decoded = BitmapFactory.decodeByteArray(tagged, 0, tagged.size)
        assertNotNull("Tagged JPEG must remain decodable", decoded)
        decoded.recycle()

        // Verify EXIF tags via Android ExifInterface
        val exif = ExifInterface(ByteArrayInputStream(tagged))
        val imageDesc = exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION)
        assertNotNull("EXIF ImageDescription must be present", imageDesc)
        assertTrue(imageDesc!!.contains("Harbor Gallery & Cafe"))
        assertTrue(imageDesc.contains("Bay City - Morton"))
        assertTrue(imageDesc.contains("https://maps.secondlife.com/secondlife/Bay%20City%20-%20Morton/84/192/28"))
        assertEquals("Linkpoint", exif.getAttribute(ExifInterface.TAG_SOFTWARE))
        assertEquals("Aria Linden", exif.getAttribute(ExifInterface.TAG_ARTIST))
        assertNotNull(exif.getAttribute(ExifInterface.TAG_DATETIME))
        val userComment = exif.getAttribute(ExifInterface.TAG_USER_COMMENT)
        assertNotNull("EXIF UserComment must be present", userComment)
        assertTrue(userComment!!.contains("SLURL: https://maps.secondlife.com/secondlife/Bay%20City%20-%20Morton/84/192/28"))

        // Verify XMP packet with XML escaping
        val xmpString = String(tagged, Charsets.UTF_8)
        assertTrue(xmpString.contains("<sl:Region>Bay City - Morton</sl:Region>"))
        assertTrue(xmpString.contains("<sl:Parcel>Harbor Gallery &amp; Cafe</sl:Parcel>"))
        assertTrue(xmpString.contains("<sl:Slurl>https://maps.secondlife.com/secondlife/Bay%20City%20-%20Morton/84/192/28</sl:Slurl>"))
        assertTrue(xmpString.contains("<rdf:li>Aria Linden</rdf:li>"))

        // Verify buildSnapshotXmp escapes all five XML special characters (&, <, >, ", ')
        val escapedXmp = SnapshotCapture.buildSnapshotXmp(
            SnapshotMetadata(
                regionName = "A & B",
                parcelName = """<Cafe> "Pier" 'West'""",
                x = 128,
                y = 64,
                z = 25,
                photographerName = """O'Neill "Sky" <Photo> & Co""",
                description = """Sun & <Sea> "Gold" 'Hour'""",
                includeLocation = true,
                includePhotographer = true,
            ),
        )
        val expectedEscapedXmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description rdf:about="" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:xmp="http://ns.adobe.com/xap/1.0/" xmlns:sl="http://secondlife.com/ns/snapshot/1.0/">
                  <xmp:CreatorTool>Linkpoint</xmp:CreatorTool>
                  <dc:description><rdf:Alt><rdf:li xml:lang="x-default">Sun &amp; &lt;Sea&gt; &quot;Gold&quot; &apos;Hour&apos; | &lt;Cafe&gt; &quot;Pier&quot; &apos;West&apos; — A &amp; B | https://maps.secondlife.com/secondlife/A%20%26%20B/128/64/25</rdf:li></rdf:Alt></dc:description>
                  <dc:creator><rdf:Seq><rdf:li>O&apos;Neill &quot;Sky&quot; &lt;Photo&gt; &amp; Co</rdf:li></rdf:Seq></dc:creator>
                  <sl:Region>A &amp; B</sl:Region>
                  <sl:Parcel>&lt;Cafe&gt; &quot;Pier&quot; &apos;West&apos;</sl:Parcel>
                  <sl:Slurl>https://maps.secondlife.com/secondlife/A%20%26%20B/128/64/25</sl:Slurl>
                  <sl:Coordinates>128, 64, 25</sl:Coordinates>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()
        assertEquals(expectedEscapedXmp, escapedXmp)

        // Privacy mode: location and photographer disabled -> no SLURL/region/artist embedded
        val privateMetadata = metadata.copy(
            description = "",
            includeLocation = false,
            includePhotographer = false,
        )
        val stripped = SnapshotCapture.injectJpegMetadata(rawJpeg, privateMetadata)
        assertEquals(rawJpeg.size, stripped.size)
        val strippedText = String(stripped, Charsets.UTF_8)
        assertFalse(strippedText.contains("Bay City"))
        assertFalse(strippedText.contains("maps.secondlife.com"))
        assertFalse(strippedText.contains("Aria Linden"))
    }

    @Test
    fun injectJpegMetadataSupports360GpanoCoexistingWithSlurl() {
        val rawJpeg = encodeSampleJpeg(width = 128, height = 64)
        val metadata = SnapshotMetadata(
            regionName = "Ahern",
            parcelName = "Welcome Hub",
            x = 128,
            y = 128,
            z = 25,
            includeLocation = true,
            includePhotographer = false,
        )
        val tagged = SnapshotCapture.injectJpegMetadata(
            jpegBytes = rawJpeg,
            metadata = metadata,
            gpanoWidth = 2048,
            gpanoHeight = 1024,
        )
        val text = String(tagged, Charsets.UTF_8)
        assertTrue(text.contains("<GPano:ProjectionType>equirectangular</GPano:ProjectionType>"))
        assertTrue(text.contains("<GPano:FullPanoWidthPixels>2048</GPano:FullPanoWidthPixels>"))
        assertTrue(text.contains("<sl:Region>Ahern</sl:Region>"))
        assertTrue(text.contains("<sl:Slurl>https://maps.secondlife.com/secondlife/Ahern/128/128/25</sl:Slurl>"))
    }

    @Test
    fun prepareShareSnapshotFileCreatesFileProviderUriAndValidShareIntent() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val bmp = createSolidBitmap(320, 180)
        val metadata = SnapshotMetadata(
            regionName = "Sandbox Cordova",
            parcelName = "Main Deck",
            x = 120,
            y = 130,
            z = 24,
            includeLocation = true,
            includePhotographer = false,
        )
        try {
            val prepared = SnapshotCapture.prepareShareSnapshotFile(
                context = ctx,
                bitmap = bmp,
                format = SnapshotFormat.JPEG,
                resolution = SnapshotResolution.NATIVE,
                framingMode = SnapshotFramingMode.CROP,
                fileNamePrefix = "My Shot",
                metadata = metadata,
                includePostcardBadge = true,
            )
            assertNotNull(prepared)
            prepared!!
            assertTrue("Shared file must exist", prepared.file.isFile)
            assertEquals(SnapshotCapture.SHARED_SNAPSHOT_DIR_NAME, prepared.file.parentFile?.name)
            assertTrue(prepared.file.name.startsWith(SnapshotCapture.SHARED_SNAPSHOT_FILE_PREFIX))
            assertEquals("content", prepared.uri.scheme)
            assertEquals("${ctx.packageName}.files", prepared.uri.authority)
            assertTrue(prepared.uri.path.orEmpty().contains("/shared/"))
            assertEquals("image/jpeg", prepared.mimeType)
            assertNotNull(prepared.caption)
            assertTrue(prepared.caption!!.contains("https://maps.secondlife.com/secondlife/Sandbox%20Cordova/120/130/24"))

            // Verify EXIF metadata in the written share file
            val exif = ExifInterface(prepared.file.absolutePath)
            assertTrue(
                exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION).orEmpty()
                    .contains("https://maps.secondlife.com/secondlife/Sandbox%20Cordova/120/130/24"),
            )

            // Verify Intent.createChooser wraps ACTION_SEND with read grant and EXTRA_TEXT
            val chooser = SnapshotCapture.buildShareIntent(
                uri = prepared.uri,
                mimeType = prepared.mimeType,
                caption = prepared.caption,
                chooserTitle = "Share snapshot",
                addNewTaskFlag = true,
            )
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            assertTrue((chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            assertTrue((chooser.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)

            val inner = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)
            assertNotNull("Chooser must wrap ACTION_SEND intent", inner)
            inner!!
            assertEquals(Intent.ACTION_SEND, inner.action)
            assertEquals("image/jpeg", inner.type)
            assertTrue((inner.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            assertEquals(prepared.uri, IntentCompat.getParcelableExtra(inner, Intent.EXTRA_STREAM, Uri::class.java))
            assertEquals(prepared.caption, inner.getStringExtra(Intent.EXTRA_TEXT))
            assertEquals(prepared.uri, inner.clipData?.getItemAt(0)?.uri)

            // Verify private share omits EXTRA_TEXT
            val privateChooser = SnapshotCapture.buildShareIntent(
                uri = prepared.uri,
                mimeType = prepared.mimeType,
                caption = null,
                chooserTitle = "Share snapshot",
            )
            val privateInner = IntentCompat.getParcelableExtra(privateChooser, Intent.EXTRA_INTENT, Intent::class.java)!!
            assertNull(privateInner.getStringExtra(Intent.EXTRA_TEXT))
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun pruneSharedSnapshotCacheRemovesExpiredAndExcessFilesWhilePreservingUnrelatedFiles() {
        val tempRoot = File(RuntimeEnvironment.getApplication().cacheDir, "prune_test_${System.nanoTime()}")
        val sharedDir = File(tempRoot, SnapshotCapture.SHARED_SNAPSHOT_DIR_NAME).apply { mkdirs() }
        try {
            val now = 1_700_000_000_000L
            // Unrelated calendar export must never be deleted
            val unrelated = File(sharedDir, "event.ics").apply {
                writeText("BEGIN:VCALENDAR")
                setLastModified(now - 10L * 24L * 60L * 60L * 1000L)
            }
            // Expired snapshot file (> 24h old)
            val expired = File(sharedDir, "${SnapshotCapture.SHARED_SNAPSHOT_FILE_PREFIX}old.jpg").apply {
                writeBytes(byteArrayOf(1, 2, 3))
                setLastModified(now - 2L * SnapshotCapture.DEFAULT_MAX_SHARED_SNAPSHOT_AGE_MS)
            }
            // 5 recent snapshot files with increasing timestamps
            val recent = (1..5).map { idx ->
                File(sharedDir, "${SnapshotCapture.SHARED_SNAPSHOT_FILE_PREFIX}recent_$idx.jpg").apply {
                    writeBytes(byteArrayOf(idx.toByte()))
                    setLastModified(now - (6 - idx) * 1000L)
                }
            }

            val deleted = SnapshotCapture.pruneSharedSnapshotCache(
                cacheDir = tempRoot,
                maxFiles = 3,
                maxAgeMs = SnapshotCapture.DEFAULT_MAX_SHARED_SNAPSHOT_AGE_MS,
                nowMs = now,
            )

            assertEquals("Expected 1 expired + 2 excess files deleted", 3, deleted)
            assertTrue("Unrelated .ics file must be preserved", unrelated.exists())
            assertFalse("Expired snapshot must be deleted", expired.exists())
            assertFalse("Oldest recent snapshot 1 must be pruned", recent[0].exists())
            assertFalse("Oldest recent snapshot 2 must be pruned", recent[1].exists())
            assertTrue("Newest 3 snapshots must remain", recent[2].exists() && recent[3].exists() && recent[4].exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun applyPostcardBadgeRendersFooterWithoutMutatingSourceBitmap() {
        val baseColor = Color.rgb(210, 220, 230)
        val source = createSolidBitmap(640, 360, baseColor)
        val metadata = SnapshotMetadata(
            regionName = "Bay City - Morton",
            parcelName = "Very Long Waterfront Boardwalk & Sunset Observation Deck",
            x = 128,
            y = 128,
            z = 25,
            photographerName = "Aria Linden",
            includeLocation = true,
            includePhotographer = true,
        )
        val badged = SnapshotCapture.applyPostcardBadge(source, metadata)
        try {
            assertEquals(source.width, badged.width)
            assertEquals(source.height, badged.height)
            assertTrue("applyPostcardBadge must allocate a new bitmap", badged !== source)
            // Source bitmap remains untouched
            assertEquals(baseColor, source[10, 10])
            assertEquals(baseColor, source[320, 350])
            // Top region of badged bitmap stays untouched
            assertEquals(baseColor, badged[10, 10])
            // Bottom footer band is darkened by the postcard scrim
            assertNotEquals("Bottom footer band must be composited over source pixels", baseColor, badged[320, 355])
            val footerPixel = badged[320, 355]
            assertTrue(
                "Footer scrim should darken bright background pixels",
                Color.red(footerPixel) < Color.red(baseColor),
            )
        } finally {
            if (badged !== source && !badged.isRecycled) badged.recycle()
            source.recycle()
        }
    }

    @Test
    fun snapshotPreviewSheetWiresSharePostcardAndPrivacyControlsWithGuardrails() {
        val sheetSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/SnapshotPreviewSheet.kt")
        assertTrue(sheetSrc.contains("snapshot_preview_share"))
        assertTrue(sheetSrc.contains("snapshot_preview_postcard_toggle"))
        assertTrue(sheetSrc.contains("snapshot_preview_include_location_toggle"))
        assertTrue(sheetSrc.contains("snapshot_preview_include_photographer_toggle"))
        assertTrue(sheetSrc.contains("prepareShareSnapshotFile("))
        assertTrue(sheetSrc.contains("launchShareIntent("))
        assertTrue(sheetSrc.contains("applyPostcardBadge("))
        assertFalse(
            "SnapshotPreviewSheet must not use raw Material Switch",
            Regex("""(?<![A-Za-z0-9_])Switch\s*\(""").containsMatchIn(sheetSrc),
        )
        assertFalse(
            "SnapshotPreviewSheet in viewer/ui must not reference Locale.US",
            sheetSrc.contains("Locale.US"),
        )
    }
}
