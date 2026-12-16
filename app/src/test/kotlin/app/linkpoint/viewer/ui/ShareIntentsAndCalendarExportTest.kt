package app.linkpoint.viewer.ui

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import app.linkpoint.core.tools.Ics
import app.linkpoint.viewer.TestLinkpointApp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ShareIntentsAndCalendarExportTest {

    @Before
    @After
    fun clearFileProviderPathStrategyCache() {
        val cacheField = FileProvider::class.java.getDeclaredField("sCache")
        cacheField.isAccessible = true
        (cacheField.get(null) as? MutableMap<*, *>)?.clear()
    }

    private fun createSharedFileUri(fileName: String, contents: String): Pair<File, Uri> {
        val ctx = RuntimeEnvironment.getApplication()
        val sharedDir = File(ctx.cacheDir, "shared").apply { val _ = mkdirs() }
        val file = File(sharedDir, fileName).apply { writeText(contents) }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        return file to uri
    }

    @Test
    fun buildChatLogShareIntentSetsChooserReadGrantClipDataAndConditionalNewTask() {
        val ctx = RuntimeEnvironment.getApplication()
        val (file, uri) = createSharedFileUri("chat_log_test_${System.nanoTime()}.txt", "hello world\n")
        try {
            val subject = "Linkpoint Chat Log — Resident Test"
            val chooser =
                buildChatLogShareIntent(
                    context = ctx,
                    uri = uri,
                    subject = subject,
                    addNewTaskFlag = true,
                )

            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            assertTrue((chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            assertTrue((chooser.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)

            val inner = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)
            assertNotNull("Chooser must wrap ACTION_SEND intent", inner)
            inner!!
            assertEquals(Intent.ACTION_SEND, inner.action)
            assertEquals("text/plain", inner.type)
            assertEquals(subject, inner.getStringExtra(Intent.EXTRA_SUBJECT))
            assertTrue((inner.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            assertEquals(uri, IntentCompat.getParcelableExtra(inner, Intent.EXTRA_STREAM, Uri::class.java))
            assertEquals(uri, inner.clipData?.getItemAt(0)?.uri)
            assertNull(inner.getStringExtra(Intent.EXTRA_TEXT))

            val activityChooser =
                buildChatLogShareIntent(
                    context = ctx,
                    uri = uri,
                    subject = subject,
                    addNewTaskFlag = false,
                )
            assertTrue((activityChooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            assertFalse((activityChooser.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        } finally {
            val _ = file.delete()
        }
    }

    @Test
    fun buildCalendarShareIntentSetsChooserReadGrantClipDataAndConditionalNewTask() {
        val ctx = RuntimeEnvironment.getApplication()
        val (file, uri) = createSharedFileUri("calendar_test_${System.nanoTime()}.ics", "BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n")
        try {
            val chooser =
                buildCalendarShareIntent(
                    ctx = ctx,
                    uri = uri,
                    addNewTaskFlag = true,
                )

            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            assertTrue((chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            assertTrue((chooser.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)

            val inner = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)
            assertNotNull("Chooser must wrap ACTION_SEND intent", inner)
            inner!!
            assertEquals(Intent.ACTION_SEND, inner.action)
            assertEquals("text/calendar", inner.type)
            assertTrue((inner.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            assertEquals(uri, IntentCompat.getParcelableExtra(inner, Intent.EXTRA_STREAM, Uri::class.java))
            assertEquals(uri, inner.clipData?.getItemAt(0)?.uri)

            val activityChooser =
                buildCalendarShareIntent(
                    ctx = ctx,
                    uri = uri,
                    addNewTaskFlag = false,
                )
            assertTrue((activityChooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            assertFalse((activityChooser.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        } finally {
            val _ = file.delete()
        }
    }

    @Test
    fun shareCalendarIcsWritesFileAndLaunchesValidChooserIntent() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val sharedDir = File(app.cacheDir, "shared")
        val stem = "event_ok_${System.nanoTime()}"
        val fileName = "$stem.ics"
        val icsBody = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nEND:VCALENDAR\r\n"
        var writtenFile: File? = null
        try {
            val result = shareCalendarIcs(app, fileName, icsBody)
            assertTrue("Expected shareCalendarIcs to succeed", result.isSuccess)

            val started = shadowOf(app).nextStartedActivity
            assertNotNull("Expected chooser activity to be started", started)
            assertEquals(Intent.ACTION_CHOOSER, started.action)
            assertTrue((started.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            assertTrue((started.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)

            val inner = IntentCompat.getParcelableExtra(started, Intent.EXTRA_INTENT, Intent::class.java)
            assertNotNull(inner)
            inner!!
            assertEquals(Intent.ACTION_SEND, inner.action)
            assertEquals("text/calendar", inner.type)
            assertTrue((inner.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            val streamUri = IntentCompat.getParcelableExtra(inner, Intent.EXTRA_STREAM, Uri::class.java)
            assertNotNull(streamUri)
            assertEquals(streamUri, inner.clipData?.getItemAt(0)?.uri)

            val exportedName = streamUri!!.lastPathSegment
            assertNotNull("Expected FileProvider URI to include exported file name", exportedName)
            exportedName!!
            assertTrue("Expected unique filename preserving stem", exportedName.startsWith("$stem-"))
            assertTrue("Expected .ics extension", exportedName.endsWith(".ics"))
            assertFalse("Expected unique per-export token in filename", exportedName == fileName)

            writtenFile = File(sharedDir, exportedName)
            assertEquals(sharedDir, writtenFile.parentFile)
            assertTrue("Expected .ics file to be written", writtenFile.isFile)
            assertEquals(icsBody, writtenFile.readText())
        } finally {
            val _ = writtenFile?.delete()
        }
    }

    @Test
    fun shareCalendarIcsIsolatesConcurrentExportsWithSameFileName() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val sharedDir = File(app.cacheDir, "shared")
        val sharedName = Ics.fileName("Weekly Club Night")
        val stem = sharedName.removeSuffix(".ics")
        val payloads =
            (1..4).map { idx ->
                "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nSUMMARY:Weekly Club Night #$idx\r\nEND:VCALENDAR\r\n"
            }
        val createdFiles = mutableListOf<File>()
        try {
            val results =
                payloads
                    .map { body ->
                        async {
                            shareCalendarIcs(app, sharedName, body)
                        }
                    }.awaitAll()
            results.forEach { result ->
                assertTrue("Expected concurrent shareCalendarIcs to succeed", result.isSuccess)
            }

            val shadowApp = shadowOf(app)
            val uris = mutableListOf<Uri>()
            val observedPayloads = mutableSetOf<String>()
            repeat(payloads.size) {
                val started = shadowApp.nextStartedActivity
                assertNotNull("Expected chooser activity for each concurrent export", started)
                val inner = IntentCompat.getParcelableExtra(started, Intent.EXTRA_INTENT, Intent::class.java)
                assertNotNull(inner)
                val streamUri = IntentCompat.getParcelableExtra(inner!!, Intent.EXTRA_STREAM, Uri::class.java)
                assertNotNull(streamUri)
                streamUri!!
                uris += streamUri

                val exportedName = streamUri.lastPathSegment
                assertNotNull(exportedName)
                exportedName!!
                assertTrue("Expected filename to preserve stem", exportedName.startsWith("$stem-"))
                assertTrue("Expected .ics extension", exportedName.endsWith(".ics"))

                val file = File(sharedDir, exportedName)
                createdFiles += file
                assertEquals(sharedDir, file.parentFile)
                assertTrue("Expected exported file to exist", file.isFile)
                observedPayloads += file.readText()
            }

            assertEquals("Expected distinct FileProvider URIs for concurrent exports", payloads.size, uris.toSet().size)
            assertEquals("Expected distinct file names for concurrent exports", payloads.size, createdFiles.map { it.name }.toSet().size)
            assertEquals("Expected all concurrent payloads to remain intact", payloads.toSet(), observedPayloads)
        } finally {
            createdFiles.forEach { file -> val _ = file.delete() }
        }
    }

    @Test
    fun shareCalendarIcsReturnsFailureWhenStartActivityThrowsActivityNotFound() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val sharedDir = File(app.cacheDir, "shared")
        val throwingContext =
            object : ContextWrapper(app) {
                override fun startActivity(intent: Intent?): Unit = throw ActivityNotFoundException("No calendar or share handler installed")
            }
        val stem = "event_missing_handler_${System.nanoTime()}"
        val fileName = "$stem.ics"
        try {
            val result = shareCalendarIcs(throwingContext, fileName, "BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n")
            assertTrue("Expected shareCalendarIcs to return failure Result", result.isFailure)
            assertTrue(
                "Expected ActivityNotFoundException as failure cause",
                result.exceptionOrNull() is ActivityNotFoundException,
            )
        } finally {
            sharedDir
                .listFiles()
                .orEmpty()
                .filter { it.isFile && it.name.startsWith("$stem-") && it.name.endsWith(".ics") }
                .forEach { file -> val _ = file.delete() }
        }
    }
}
