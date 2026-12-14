package app.linkpoint.viewer.update

import android.app.Application
import app.linkpoint.viewer.AppVersion
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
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
    private val checker: UpdateChecker = UpdateChecker(versionName = AppVersion.read(app).versionName),
) {
    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = _state

    companion object {
        /** Automatic checks hit the network at most once per 6 hours. */
        const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L
    }

    private fun currentVersion() = AppVersion.read(app)

    private fun currentRun(): Int {
        val version = currentVersion()
        return installedRun(version.versionName, version.versionCode)
    }

    private fun busy(): Boolean = _state.value is UpdateUiState.Checking || _state.value is UpdateUiState.Downloading

    /**
     * Once-per-launch automatic check. Throttled by [Prefs.updateLastCheckMs]
     * and fully silent: offline, rate-limited, or skipped releases change
     * nothing on screen.
     */
    fun checkAuto(nowMs: Long = System.currentTimeMillis()) {
        if (busy()) return
        if (nowMs - prefs.updateLastCheckMs < AUTO_CHECK_INTERVAL_MS) return
        prefs.updateLastCheckMs = nowMs
        scope.launch {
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
        val asset =
            release.apk ?: run {
                _state.value = UpdateUiState.Failed("That release has no APK to install.", release)
                return
            }
        _state.value = UpdateUiState.Downloading(release, 0L, asset.sizeBytes)
        scope.launch {
            val dest = File(File(app.cacheDir, "updates"), asset.name)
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
                    if (UpdateSigner.apkMatchesInstalledSigner(app, file)) {
                        installOrAskPermission(release, file)
                    } else {
                        file.delete()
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
        if (UpdateInstaller.canRequestInstall(app)) {
            runCatching { UpdateInstaller.launchInstall(app, apk) }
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

    /** Send the user to the per-app "Install unknown apps" settings screen. */
    fun openInstallSettings() {
        val _ = runCatching { app.startActivity(UpdateInstaller.unknownSourcesSettingsIntent(app)) }
    }

    /** After returning from Settings: install if the grant landed, otherwise keep explaining. */
    fun retryInstall() {
        val s = _state.value as? UpdateUiState.NeedsInstallPermission ?: return
        if (UpdateInstaller.canRequestInstall(app)) {
            installOrAskPermission(s.release, s.apk)
        }
    }

    /** "Skip this version": never pop this tag again (a newer tag still pops). */
    fun skip(release: ReleaseInfo) {
        prefs.updateSkippedTag = release.tag
        _state.value = UpdateUiState.Idle
    }

    /** "Later" / dismiss: close the popup without recording a skip. */
    fun dismiss() {
        if (_state.value !is UpdateUiState.Downloading) _state.value = UpdateUiState.Idle
    }

    /** Retry from a failure: re-download when the failure had a release, else re-check. */
    fun retry() {
        val s = _state.value as? UpdateUiState.Failed ?: return
        val release = s.release
        if (release != null) downloadAndInstall(release) else checkManual()
    }
}
