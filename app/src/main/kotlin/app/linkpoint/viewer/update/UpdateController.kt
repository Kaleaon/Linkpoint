package app.linkpoint.viewer.update

import android.app.Application
import app.linkpoint.viewer.AppVersion
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** UI states for the self-update flow, observed by both the popup gate and the Settings row. */
sealed interface UpdateUiState {
    data object Idle : UpdateUiState

    data object Checking : UpdateUiState

    /** A manual check finished and the installed build is the latest one. */
    data class UpToDate(
        val versionName: String,
    ) : UpdateUiState

    data class Available(
        val release: ReleaseInfo,
        val currentVersionName: String,
    ) : UpdateUiState

    data class Downloading(
        val release: ReleaseInfo,
        val downloaded: Long,
        val total: Long,
    ) : UpdateUiState {
        val fraction: Float
            get() = if (total > 0) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
        val percent: Int get() = (fraction * 100).toInt()
    }

    /** The verified APK is downloaded and waiting for a foreground install trigger. */
    data class ReadyToInstall(
        val release: ReleaseInfo,
        val apk: File,
    ) : UpdateUiState

    /** The APK is downloaded but Android still needs this app's per-app install grant. */
    data class NeedsInstallPermission(
        val release: ReleaseInfo,
        val apk: File,
    ) : UpdateUiState

    data class Failed(
        val message: String,
        val release: ReleaseInfo? = null,
    ) : UpdateUiState
}

/**
 * Owns the GitHub-release update flow: throttled automatic checks at launch,
 * manual checks from Settings, APK download with progress, and the hand-off
 * to the system installer (via the per-app install-permission detour when
 * Android requires it). All network failures are silent for automatic checks
 * and plain-language [UpdateUiState.Failed] for user-visible ones.
 */
class UpdateController(
    private val app: Application,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
    private val appInForeground: StateFlow<Boolean> = MutableStateFlow(true),
    private val checker: UpdateChecker = UpdateChecker(versionName = AppVersion.read(app).versionName),
    private val notificationPoster: UpdateNotificationPoster = AndroidUpdateNotificationPoster(app),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val signerVerifier: (File) -> Boolean = { UpdateSigner.apkMatchesInstalledSigner(app, it) },
    private val canRequestInstall: () -> Boolean = { UpdateInstaller.canRequestInstall(app) },
    private val launchInstaller: (File) -> Unit = { UpdateInstaller.launchInstall(app, it) },
    private val doNotDisturb: StateFlow<Boolean> = MutableStateFlow(false),
    private val notifyAppUpdates: StateFlow<Boolean> = MutableStateFlow(true),
) {
    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = _state

    @Volatile
    private var pendingInstallFromNotification = false

    companion object {
        /** Automatic checks hit the network at most once per 6 hours. */
        const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L

        /**
         * Delete stale downloaded APKs (and partial files) in [updatesDir], optionally
         * preserving [keepFile] when an install-permission flow still references it.
         */
        internal fun pruneUpdateApks(
            updatesDir: File,
            keepFile: File? = null,
        ): Int {
            if (!updatesDir.isDirectory) return 0
            val keepPath =
                keepFile?.let { f ->
                    runCatching { f.canonicalPath }.getOrElse { f.absolutePath }
                }
            var deleted = 0
            for (file in updatesDir.listFiles().orEmpty()) {
                if (!file.isFile) continue
                val path = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
                if (keepPath != null && path == keepPath) continue
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    deleted++
                }
            }
            return deleted
        }
    }

    private fun updatesDir(): File = File(app.cacheDir, "updates")

    private fun currentVersion() = AppVersion.read(app)

    private fun currentRun(): Int {
        val version = currentVersion()
        return installedRun(version.versionName, version.versionCode)
    }

    private fun busy(): Boolean = _state.value is UpdateUiState.Checking || _state.value is UpdateUiState.Downloading

    private fun clearNotificationState() {
        pendingInstallFromNotification = false
        notificationPoster.cancel()
    }

    internal fun setStateForTest(state: UpdateUiState) {
        _state.value = state
    }

    /**
     * Once-per-launch automatic check. Throttled by [Prefs.updateLastCheckMs]
     * and fully silent: offline, rate-limited, or skipped releases change
     * nothing on screen.
     */
    fun checkAuto(nowMs: Long = System.currentTimeMillis()) {
        if (busy()) return
        val current = _state.value
        if (current is UpdateUiState.NeedsInstallPermission || current is UpdateUiState.ReadyToInstall) {
            return
        }
        val dir = updatesDir()
        val _ = scope.launch(ioDispatcher) {
            val _ = pruneUpdateApks(dir)
        }
        if (nowMs - prefs.updateLastCheckMs < AUTO_CHECK_INTERVAL_MS) return
        prefs.updateLastCheckMs = nowMs
        val _ = scope.launch {
            val release = checker.fetchLatest() ?: return@launch
            if (isUpdateAvailable(release, currentRun(), prefs.updateSkippedTag)) {
                _state.value = UpdateUiState.Available(release, currentVersion().versionName)
            }
        }
    }

    /**
     * Manual check from Settings: ignores the throttle and the skip list (the
     * user explicitly asked), and reports "up to date" as a state so the
     * Settings row can say so.
     */
    fun checkManual() {
        if (busy()) return
        prefs.updateLastCheckMs = System.currentTimeMillis()
        _state.value = UpdateUiState.Checking
        scope.launch {
            val release = checker.fetchLatest()
            _state.value =
                when {
                    release == null -> {
                        UpdateUiState.Failed(
                            "Couldn't check for updates — GitHub didn't answer. Check your connection and try again.",
                        )
                    }

                    isUpdateAvailable(release, currentRun(), skippedTag = null) -> {
                        UpdateUiState.Available(release, currentVersion().versionName)
                    }

                    else -> {
                        UpdateUiState.UpToDate(currentVersion().versionName)
                    }
                }
        }
    }

    /** Download the release APK, then hand it to the installer (or the permission detour). */
    fun downloadAndInstall(release: ReleaseInfo) {
        clearNotificationState()
        val asset =
            release.apk ?: run {
                _state.value = UpdateUiState.Failed("That release has no APK to install.", release)
                return
            }
        _state.value = UpdateUiState.Downloading(release, 0L, asset.sizeBytes)
        val _ = scope.launch {
            val dir = updatesDir()
            withContext(ioDispatcher) {
                val _ = pruneUpdateApks(dir)
            }
            val dest = File(dir, asset.name)
            var lastPercent = -1
            val result =
                checker.download(asset, dest) { downloaded, total ->
                    val pct = if (total > 0) (downloaded * 100 / total).toInt() else 0
                    if (pct != lastPercent) {
                        lastPercent = pct
                        _state.value = UpdateUiState.Downloading(release, downloaded, total)
                    }
                }
            result.fold(
                onSuccess = { file ->
                    // Signer gate (TeleFlip parity): the downloaded APK must
                    // carry the installed app's signing key before the system
                    // installer ever sees it. A mismatch deletes the file.
                    if (signerVerifier(file)) {
                        installOrAskPermission(release, file)
                    } else {
                        val _ = runCatching { file.delete() }
                        _state.value =
                            UpdateUiState.Failed(
                                "The downloaded update isn't signed with Linkpoint's key, " +
                                    "so it wasn't installed.",
                                release,
                            )
                    }
                },
                onFailure = { e ->
                    _state.value =
                        UpdateUiState.Failed(
                            e.message ?: "The update download failed.",
                            release,
                        )
                },
            )
        }
    }

    private fun installOrAskPermission(
        release: ReleaseInfo,
        apk: File,
    ) {
        if (!apk.isFile) {
            clearNotificationState()
            _state.value =
                UpdateUiState.Failed(
                    "The downloaded update file is no longer available. Please download it again.",
                    release,
                )
            return
        }
        if (!appInForeground.value) {
            _state.value = UpdateUiState.ReadyToInstall(release, apk)
            if (!doNotDisturb.value && notifyAppUpdates.value) {
                notificationPoster.postReadyToInstall(release)
            }
            return
        }
        clearNotificationState()
        if (canRequestInstall()) {
            val _ = runCatching { launchInstaller(apk) }
                .onSuccess { _state.value = UpdateUiState.Idle }
                .onFailure { e ->
                    _state.value =
                        UpdateUiState.Failed(
                            "Couldn't open the installer: ${e.message ?: "unknown error"}",
                            release,
                        )
                }
        } else {
            _state.value = UpdateUiState.NeedsInstallPermission(release, apk)
        }
    }

    /** Launch the system installer for a verified APK waiting in [UpdateUiState.ReadyToInstall]. */
    fun installReady() {
        val s = _state.value as? UpdateUiState.ReadyToInstall ?: return
        installOrAskPermission(s.release, s.apk)
    }

    /**
     * Triggered when the user taps the update-ready notification. Launches immediately if the app
     * is already in the foreground; otherwise defers until [onAppForegrounded] runs after
     * `MainActivity.onStart()`.
     */
    fun onInstallNotificationTapped() {
        notificationPoster.cancel()
        if (_state.value !is UpdateUiState.ReadyToInstall) {
            pendingInstallFromNotification = false
            return
        }
        if (appInForeground.value) {
            pendingInstallFromNotification = false
            installReady()
        } else {
            pendingInstallFromNotification = true
        }
    }

    /** Called when the app enters the foreground so a tapped notification can launch immediately. */
    fun onAppForegrounded() {
        if (!pendingInstallFromNotification) return
        pendingInstallFromNotification = false
        if (appInForeground.value && _state.value is UpdateUiState.ReadyToInstall) {
            installReady()
        }
    }

    /** Send the user to the per-app "Install unknown apps" settings screen. */
    fun openInstallSettings() {
        val _ = runCatching { app.startActivity(UpdateInstaller.unknownSourcesSettingsIntent(app)) }
    }

    /** After returning from Settings: install if the grant landed, otherwise keep explaining. */
    fun retryInstall() {
        val s = _state.value as? UpdateUiState.NeedsInstallPermission ?: return
        if (canRequestInstall()) {
            installOrAskPermission(s.release, s.apk)
        }
    }

    /** "Skip this version": never pop this tag again (a newer tag still pops). */
    fun skip(release: ReleaseInfo) {
        val pendingApk =
            when (val current = _state.value) {
                is UpdateUiState.NeedsInstallPermission -> current.apk
                is UpdateUiState.ReadyToInstall -> current.apk
                else -> null
            }
        clearNotificationState()
        prefs.updateSkippedTag = release.tag
        _state.value = UpdateUiState.Idle
        if (pendingApk != null) {
            val _ = runCatching { pendingApk.delete() }
        }
    }

    /** "Later" / dismiss: close the popup without recording a skip. */
    fun dismiss() {
        val current = _state.value
        if (current !is UpdateUiState.Downloading) {
            clearNotificationState()
            _state.value = UpdateUiState.Idle
            val pendingApk =
                when (current) {
                    is UpdateUiState.NeedsInstallPermission -> current.apk
                    is UpdateUiState.ReadyToInstall -> current.apk
                    else -> null
                }
            if (pendingApk != null) {
                val _ = runCatching { pendingApk.delete() }
            }
        }
    }

    /** Retry from a failure: re-download when the failure had a release, else re-check. */
    fun retry() {
        val s = _state.value as? UpdateUiState.Failed ?: return
        val release = s.release
        if (release != null) downloadAndInstall(release) else checkManual()
    }
}
