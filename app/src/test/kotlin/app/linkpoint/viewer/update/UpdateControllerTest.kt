package app.linkpoint.viewer.update

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class UpdateControllerTest {

    private lateinit var app: TestLinkpointApp
    private lateinit var prefs: Prefs
    private val fakeApkBytes = "fake-apk-payload".toByteArray(Charsets.UTF_8)

    private class RecordingNotificationPoster : UpdateNotificationPoster {
        val postedReleases = mutableListOf<ReleaseInfo>()
        var cancelCount = 0

        override fun postReadyToInstall(release: ReleaseInfo) {
            postedReleases += release
        }

        override fun cancel() {
            cancelCount++
        }
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        prefs = Prefs(app)
        prefs.updateLastCheckMs = 0L
        prefs.updateSkippedTag = ""
        val _ = File(app.cacheDir, "updates").deleteRecursively()
    }

    private fun sampleRelease(tag: String = "v2.0.0.250") = ReleaseInfo(
        tag = tag,
        name = "Linkpoint $tag",
        run = runFromVersion(tag),
        apk = ReleaseAsset(
            name = "Linkpoint-$tag.apk",
            downloadUrl = "https://example.invalid/Linkpoint-$tag.apk",
            sizeBytes = fakeApkBytes.size.toLong(),
            sha256 = UpdateSigner.sha256Hex(fakeApkBytes),
        ),
    )

    private fun fakeChecker(payload: ByteArray = fakeApkBytes): UpdateChecker {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/vnd.android.package-archive".toMediaType()))
                    .build()
            }
            .build()
        return UpdateChecker(
            client = client,
            latestUrl = "https://example.invalid/releases/latest",
            versionName = "2.0.0",
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private fun buildController(
        appInForeground: MutableStateFlow<Boolean>,
        poster: RecordingNotificationPoster = RecordingNotificationPoster(),
        signerValid: Boolean = true,
        canRequestInstall: () -> Boolean = { true },
        launchedApks: MutableList<File> = mutableListOf(),
        doNotDisturb: MutableStateFlow<Boolean> = MutableStateFlow(false),
        notifyAppUpdates: MutableStateFlow<Boolean> = MutableStateFlow(true),
    ): UpdateController = UpdateController(
        app = app,
        prefs = prefs,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        appInForeground = appInForeground,
        checker = fakeChecker(),
        notificationPoster = poster,
        ioDispatcher = Dispatchers.Unconfined,
        signerVerifier = { signerValid },
        canRequestInstall = canRequestInstall,
        launchInstaller = { launchedApks += it },
        doNotDisturb = doNotDisturb,
        notifyAppUpdates = notifyAppUpdates,
    )

    @Test
    fun `completing download in background transitions to ReadyToInstall skips launchInstall and posts notification`() {
        val foreground = MutableStateFlow(false)
        val poster = RecordingNotificationPoster()
        val launched = mutableListOf<File>()
        val controller = buildController(
            appInForeground = foreground,
            poster = poster,
            launchedApks = launched,
        )
        val release = sampleRelease()

        controller.downloadAndInstall(release)

        val state = controller.state.value
        assertTrue("Expected ReadyToInstall but was $state", state is UpdateUiState.ReadyToInstall)
        val ready = state as UpdateUiState.ReadyToInstall
        assertEquals(release, ready.release)
        assertTrue("Downloaded APK must exist", ready.apk.isFile)
        assertTrue("launchInstall must not run while backgrounded", launched.isEmpty())
        assertEquals(listOf(release), poster.postedReleases)
    }

    @Test
    fun `completing download in foreground launches installer immediately without posting notification`() {
        val foreground = MutableStateFlow(true)
        val poster = RecordingNotificationPoster()
        val launched = mutableListOf<File>()
        val controller = buildController(
            appInForeground = foreground,
            poster = poster,
            launchedApks = launched,
        )
        val release = sampleRelease()

        controller.downloadAndInstall(release)

        assertEquals(UpdateUiState.Idle, controller.state.value)
        assertEquals(1, launched.size)
        assertTrue(poster.postedReleases.isEmpty())
    }

    @Test
    fun `signer mismatch deletes APK and never enters ReadyToInstall or posts notification`() {
        val foreground = MutableStateFlow(false)
        val poster = RecordingNotificationPoster()
        val launched = mutableListOf<File>()
        val controller = buildController(
            appInForeground = foreground,
            poster = poster,
            signerValid = false,
            launchedApks = launched,
        )
        val release = sampleRelease()

        controller.downloadAndInstall(release)

        assertTrue(controller.state.value is UpdateUiState.Failed)
        assertTrue(launched.isEmpty())
        assertTrue(poster.postedReleases.isEmpty())
        val expectedFile = File(File(app.cacheDir, "updates"), release.apk!!.name)
        assertFalse("Unverified APK must be deleted", expectedFile.exists())
    }

    @Test
    fun `checkAuto preserves APK held by ReadyToInstall while dismiss deletes it and cancels notification`() {
        val foreground = MutableStateFlow(false)
        val poster = RecordingNotificationPoster()
        val controller = buildController(appInForeground = foreground, poster = poster)
        val release = sampleRelease()

        controller.downloadAndInstall(release)
        val ready = controller.state.value as UpdateUiState.ReadyToInstall
        val apk = ready.apk
        assertTrue(apk.isFile)

        // Trigger checkAuto with throttle expired; APK and state must remain intact.
        prefs.updateLastCheckMs = 0L
        controller.checkAuto(nowMs = UpdateController.AUTO_CHECK_INTERVAL_MS * 2)
        assertTrue("APK must not be pruned by checkAuto while ReadyToInstall", apk.isFile)
        assertEquals(ready, controller.state.value)

        val cancelsBeforeDismiss = poster.cancelCount
        controller.dismiss()
        assertEquals(UpdateUiState.Idle, controller.state.value)
        assertFalse("APK must be deleted on dismiss", apk.exists())
        assertTrue("Notification must be cancelled on dismiss", poster.cancelCount > cancelsBeforeDismiss)
    }

    @Test
    fun `skip deletes APK held by ReadyToInstall records skipped tag and cancels notification`() {
        val foreground = MutableStateFlow(false)
        val poster = RecordingNotificationPoster()
        val controller = buildController(appInForeground = foreground, poster = poster)
        val release = sampleRelease("v2.0.0.251")

        controller.downloadAndInstall(release)
        val apk = (controller.state.value as UpdateUiState.ReadyToInstall).apk
        assertTrue(apk.isFile)

        val cancelsBeforeSkip = poster.cancelCount
        controller.skip(release)
        assertEquals(UpdateUiState.Idle, controller.state.value)
        assertEquals("v2.0.0.251", prefs.updateSkippedTag)
        assertFalse("APK must be deleted on skip", apk.exists())
        assertTrue("Notification must be cancelled on skip", poster.cancelCount > cancelsBeforeSkip)
    }

    @Test
    fun `installReady in foreground launches installer and cancels notification`() {
        val foreground = MutableStateFlow(false)
        val poster = RecordingNotificationPoster()
        val launched = mutableListOf<File>()
        val controller = buildController(
            appInForeground = foreground,
            poster = poster,
            launchedApks = launched,
        )
        val release = sampleRelease()

        controller.downloadAndInstall(release)
        val ready = controller.state.value as UpdateUiState.ReadyToInstall

        foreground.value = true
        val cancelsBeforeInstall = poster.cancelCount
        controller.installReady()

        assertEquals(UpdateUiState.Idle, controller.state.value)
        assertEquals(listOf(ready.apk), launched)
        assertTrue(poster.cancelCount > cancelsBeforeInstall)
    }

    @Test
    fun `installReady in foreground transitions to NeedsInstallPermission when install grant missing`() {
        val foreground = MutableStateFlow(false)
        val poster = RecordingNotificationPoster()
        val launched = mutableListOf<File>()
        val controller = buildController(
            appInForeground = foreground,
            poster = poster,
            canRequestInstall = { false },
            launchedApks = launched,
        )
        val release = sampleRelease()

        controller.downloadAndInstall(release)
        val ready = controller.state.value as UpdateUiState.ReadyToInstall

        foreground.value = true
        val cancelsBeforeInstall = poster.cancelCount
        controller.installReady()

        assertEquals(UpdateUiState.NeedsInstallPermission(release, ready.apk), controller.state.value)
        assertTrue(launched.isEmpty())
        assertTrue(poster.cancelCount > cancelsBeforeInstall)
    }

    @Test
    fun `installReady fails cleanly when APK file was removed before launch`() {
        val foreground = MutableStateFlow(false)
        val poster = RecordingNotificationPoster()
        val launched = mutableListOf<File>()
        val controller = buildController(
            appInForeground = foreground,
            poster = poster,
            launchedApks = launched,
        )
        val release = sampleRelease()

        controller.downloadAndInstall(release)
        val ready = controller.state.value as UpdateUiState.ReadyToInstall
        assertTrue(ready.apk.delete())

        foreground.value = true
        controller.installReady()

        assertTrue(controller.state.value is UpdateUiState.Failed)
        assertTrue(launched.isEmpty())
    }

    @Test
    fun `tapping notification before onStart defers installer launch until onAppForegrounded`() {
        val foreground = MutableStateFlow(false)
        val poster = RecordingNotificationPoster()
        val launched = mutableListOf<File>()
        val controller = buildController(
            appInForeground = foreground,
            poster = poster,
            launchedApks = launched,
        )
        val release = sampleRelease()

        controller.downloadAndInstall(release)
        val ready = controller.state.value as UpdateUiState.ReadyToInstall

        // Notification tap arrives in onNewIntent/onCreate before onStart flips appInForeground.
        controller.onInstallNotificationTapped()
        assertTrue("Must not launch while appInForeground is still false", launched.isEmpty())

        // Activity.onStart flips appInForeground to true and notifies UpdateController.
        foreground.value = true
        controller.onAppForegrounded()

        assertEquals(listOf(ready.apk), launched)
        assertEquals(UpdateUiState.Idle, controller.state.value)
    }

    @Test
    fun `android notification poster posts on app_updates channel when permitted and skips silently when denied`() {
        val nm = app.getSystemService(NotificationManager::class.java)
        assertNotNull(nm)
        val shadowNm = shadowOf(nm)
        val poster = AndroidUpdateNotificationPoster(app)
        val release = sampleRelease("v2.0.0.255")

        // Denied: no crash, no notification posted.
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        poster.postReadyToInstall(release)
        assertNull(shadowNm.getNotification(UpdateNotifications.NOTIFICATION_ID))

        // Granted: versioned channel registered and notification posted with MainActivity install intent.
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        poster.postReadyToInstall(release)
        val posted = shadowNm.getNotification(UpdateNotifications.NOTIFICATION_ID)
        assertNotNull("Expected update-ready notification to be posted", posted)
        assertEquals(UpdateNotifications.channelId(), posted.channelId)
        val contentIntent = shadowOf(posted.contentIntent).savedIntent
        assertTrue(UpdateNotifications.isInstallReadyIntent(contentIntent))

        // Clearing intent removes the action/extra.
        val copy = Intent(contentIntent)
        UpdateNotifications.clearFromIntent(copy)
        assertFalse(UpdateNotifications.isInstallReadyIntent(copy))

        // Cancel removes posted notification.
        poster.cancel()
        assertNull(shadowNm.getNotification(UpdateNotifications.NOTIFICATION_ID))
    }

    @Test
    fun `background update download skips notification when Do Not Disturb is active but keeps ReadyToInstall`() {
        val foreground = MutableStateFlow(false)
        val dnd = MutableStateFlow(true)
        val poster = RecordingNotificationPoster()
        val launched = mutableListOf<File>()
        val controller = buildController(
            appInForeground = foreground,
            poster = poster,
            launchedApks = launched,
            doNotDisturb = dnd,
        )
        val release = sampleRelease()

        controller.downloadAndInstall(release)

        val state = controller.state.value
        assertTrue("Expected ReadyToInstall but was $state", state is UpdateUiState.ReadyToInstall)
        assertEquals(release, (state as UpdateUiState.ReadyToInstall).release)
        assertTrue(launched.isEmpty())
        assertTrue("DND must suppress background update notification", poster.postedReleases.isEmpty())
    }

    @Test
    fun `background update download skips notification when notifyAppUpdates is disabled but keeps ReadyToInstall`() {
        val foreground = MutableStateFlow(false)
        val notifyUpdates = MutableStateFlow(false)
        val poster = RecordingNotificationPoster()
        val launched = mutableListOf<File>()
        val controller = buildController(
            appInForeground = foreground,
            poster = poster,
            launchedApks = launched,
            notifyAppUpdates = notifyUpdates,
        )
        val release = sampleRelease()

        controller.downloadAndInstall(release)

        val state = controller.state.value
        assertTrue("Expected ReadyToInstall but was $state", state is UpdateUiState.ReadyToInstall)
        assertEquals(release, (state as UpdateUiState.ReadyToInstall).release)
        assertTrue(launched.isEmpty())
        assertTrue("Disabling notifyAppUpdates must suppress background update notification", poster.postedReleases.isEmpty())
    }
}
