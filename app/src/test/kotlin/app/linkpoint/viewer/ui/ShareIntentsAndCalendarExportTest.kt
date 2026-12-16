package app.linkpoint.viewer.ui

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import app.linkpoint.viewer.TestLinkpointApp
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
        val fileName = "event_ok_${System.nanoTime()}.ics"
        val icsBody = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nEND:VCALENDAR\r\n"
        val expectedFile = File(File(app.cacheDir, "shared"), fileName)
        try {
            val result = shareCalendarIcs(app, fileName, icsBody)
            assertTrue("Expected shareCalendarIcs to succeed", result.isSuccess)
            assertTrue("Expected .ics file to be written", expectedFile.isFile)
            assertEquals(icsBody, expectedFile.readText())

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
        } finally {
            val _ = expectedFile.delete()
        }
    }

    @Test
    fun shareCalendarIcsReturnsFailureWhenStartActivityThrowsActivityNotFound() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val throwingContext =
            object : ContextWrapper(app) {
                override fun startActivity(intent: Intent?): Unit = throw ActivityNotFoundException("No calendar or share handler installed")
            }
        val fileName = "event_missing_handler_${System.nanoTime()}.ics"
        val expectedFile = File(File(app.cacheDir, "shared"), fileName)
        try {
            val result = shareCalendarIcs(throwingContext, fileName, "BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n")
            assertTrue("Expected shareCalendarIcs to return failure Result", result.isFailure)
            assertTrue(
                "Expected ActivityNotFoundException as failure cause",
                result.exceptionOrNull() is ActivityNotFoundException,
            )
        } finally {
            val _ = expectedFile.delete()
        }
    }
}
