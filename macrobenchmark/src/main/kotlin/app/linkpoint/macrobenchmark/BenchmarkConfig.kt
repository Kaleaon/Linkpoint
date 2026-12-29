package app.linkpoint.macrobenchmark

import android.content.Intent
import android.graphics.Point
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.io.ByteArrayOutputStream

internal enum class BenchmarkBackend(val argValue: String) {
    FILAMENT("filament"),
    OPENGL_ES("opengl_es"),
    ;

    companion object {
        fun parseOrNull(raw: String?): BenchmarkBackend? {
            val normalized = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.argValue == normalized }
        }
    }
}

internal enum class BenchmarkWorkload(val argValue: String) {
    LOCAL("local"),
    SPARSE_BASELINE("sparse-baseline"),
    DENSE_PBR("dense-pbr"),
    CROWDED_AVATARS("crowded-avatars"),
    TELEPORT_CHURN("teleport-churn"),
    ;

    companion object {
        fun parseOrNull(raw: String?): BenchmarkWorkload? {
            val normalized = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.argValue == normalized }
        }
    }
}

internal enum class BenchmarkSuiteTier(val argValue: String) {
    PR("pr"),
    FULL("full"),
    ;

    companion object {
        fun parse(raw: String?): BenchmarkSuiteTier = when (raw?.trim()?.lowercase()) {
            "pr" -> PR
            else -> FULL
        }
    }
}

internal object BenchmarkConfig {
    const val TARGET_PACKAGE = "app.linkpoint.viewer"
    const val TARGET_ACTIVITY = "app.linkpoint.viewer.MainActivity"

    const val TAG_LOGIN_SCROLL_CONTAINER = "login_scroll_container"
    const val TAG_LOGIN_GRID_SELECTOR = "login_grid_selector"
    const val TAG_LOGIN_PRESET_GRID_AGNI = "login_preset_grid_agni"
    const val TAG_LOGIN_PRESET_GRID_LOCAL = "login_preset_grid_local"
    const val TAG_LOGIN_ADD_CUSTOM_GRID = "login_add_custom_grid"
    const val TAG_LOGIN_NAME_INPUT = "login_name_input"
    const val TAG_LOGIN_PASSWORD_INPUT = "login_password_input"
    const val TAG_LOGIN_SUBMIT_BUTTON = "login_submit_button"
    const val TAG_LOGIN_SUBMIT_BLOCKER_REASON = "login_submit_blocker_reason"
    const val TAG_NAV_TAB_WORLD = "nav_tab_world"
    const val TAG_WORLD_SURFACE_VIEW = "world_surface_view"
    const val TAG_UPDATE_AVAILABLE_DIALOG = "update_available_dialog"
    const val TAG_UPDATE_LATER_BUTTON = "update_later_button"

    const val AGNI_GRID_LABEL = "Second Life"
    const val LOCAL_GRID_LABEL = "On-device Local Region"
    const val ADD_CUSTOM_GRID_LABEL = "Add custom grid"

    const val EXTRA_BENCHMARK_MODE = "benchmark_mode"
    const val EXTRA_BENCHMARK_BACKEND = "benchmark_backend"
    const val EXTRA_BENCHMARK_WORKLOAD = "benchmark_workload"
    const val EXTRA_BENCHMARK_TAB = "benchmark_tab"
    const val EXTRA_BENCHMARK_LOGIN_URL = "benchmark_login_url"
    const val EXTRA_BENCHMARK_AVATAR_NAME = "benchmark_avatar_name"
    const val EXTRA_BENCHMARK_AVATAR_PASSWORD = "benchmark_avatar_password"
    const val EXTRA_BENCHMARK_TELEPORT_REGION = "benchmark_teleport_region"

    private const val ARG_ITERATIONS = "linkpoint.benchmark.iterations"
    private const val ARG_AVATAR_NAME = "linkpoint.benchmark.avatarName"
    private const val ARG_AVATAR_PASSWORD = "linkpoint.benchmark.avatarPassword"
    private const val ARG_BACKEND = "linkpoint.benchmark.backend"
    private const val ARG_WORKLOAD = "linkpoint.benchmark.workload"
    private const val ARG_SUITE_TIER = "linkpoint.benchmark.suiteTier"

    const val DEFAULT_STARTUP_ITERATIONS = 5
    const val DEFAULT_FRAME_ITERATIONS = 3
    const val UI_WAIT_TIMEOUT_MS = 15_000L
    const val WORLD_READY_TIMEOUT_MS = 60_000L

    fun resolveIterations(defaultValue: Int): Int = InstrumentationRegistry.getArguments()
        .getString(ARG_ITERATIONS)
        ?.trim()
        ?.toIntOrNull()
        ?.coerceAtLeast(1)
        ?: defaultValue

    fun resolveAvatarName(): String = InstrumentationRegistry.getArguments()
        .getString(ARG_AVATAR_NAME)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: "Benchmark Resident"

    fun resolveAvatarPassword(): String = InstrumentationRegistry.getArguments()
        .getString(ARG_AVATAR_PASSWORD)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: "benchmark-pass"

    fun resolveBackendFilter(): BenchmarkBackend? = BenchmarkBackend.parseOrNull(
        InstrumentationRegistry.getArguments().getString(ARG_BACKEND),
    )

    fun resolveWorkloadFilter(): BenchmarkWorkload? = BenchmarkWorkload.parseOrNull(
        InstrumentationRegistry.getArguments().getString(ARG_WORKLOAD),
    )

    fun resolveSuiteTier(): BenchmarkSuiteTier = BenchmarkSuiteTier.parse(
        InstrumentationRegistry.getArguments().getString(ARG_SUITE_TIER),
    )

    /**
     * Determines whether a benchmark case should execute given the active
     * `linkpoint.benchmark.suiteTier`, `linkpoint.benchmark.backend`, and
     * `linkpoint.benchmark.workload` instrumentation arguments.
     */
    fun shouldRunCase(
        backend: BenchmarkBackend? = null,
        workload: BenchmarkWorkload? = null,
        tier: BenchmarkSuiteTier = BenchmarkSuiteTier.PR,
    ): Boolean {
        val activeTier = resolveSuiteTier()
        val backendFilter = resolveBackendFilter()
        val workloadFilter = resolveWorkloadFilter()
        if (backendFilter != null && backend != null && backend != backendFilter) {
            return false
        }
        if (workloadFilter != null && workload != null && workload != workloadFilter) {
            return false
        }
        // Explicit backend/workload filters override the PR tier cap so engineers can
        // run any specific case directly on hardware or emulator.
        if (backendFilter == null && workloadFilter == null && activeTier == BenchmarkSuiteTier.PR && tier == BenchmarkSuiteTier.FULL) {
            return false
        }
        return true
    }

    /**
     * Marks a launch intent as benchmark mode so `MainActivity.handleBenchmarkIntent`
     * suppresses automatic startup update checks/dialogs in the `benchmark` build type.
     */
    fun applyBenchmarkModeExtras(intent: Intent) {
        val _ = intent.putExtra(EXTRA_BENCHMARK_MODE, true)
    }

    /**
     * Attaches benchmark-only extras consumed by `MainActivity.handleBenchmarkIntent`
     * in the `benchmark` build type (ignored in `release` builds).
     */
    fun applyBenchmarkExtras(
        intent: Intent,
        backend: BenchmarkBackend,
        workload: BenchmarkWorkload,
        loginUrl: String? = null,
    ) {
        applyBenchmarkModeExtras(intent)
        val _ = intent.putExtra(EXTRA_BENCHMARK_BACKEND, backend.argValue)
        val _ = intent.putExtra(EXTRA_BENCHMARK_WORKLOAD, workload.argValue)
        val _ = intent.putExtra(EXTRA_BENCHMARK_TAB, "WORLD")
        if (!loginUrl.isNullOrBlank()) {
            val _ = intent.putExtra(EXTRA_BENCHMARK_LOGIN_URL, loginUrl)
            val _ = intent.putExtra(EXTRA_BENCHMARK_AVATAR_NAME, resolveAvatarName())
            val _ = intent.putExtra(EXTRA_BENCHMARK_AVATAR_PASSWORD, resolveAvatarPassword())
        }
    }

    /**
     * Force-stops the target app process so connected viewport benchmark sessions
     * cannot leak into subsequent tests (such as `loginScreenFrameTiming` or
     * `StartupBenchmark.startupWarm`) when running under `StartupMode.WARM`.
     */
    fun forceStopTargetApp() {
        val _ = runCatching {
            val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
            device.executeShellCommand("am force-stop $TARGET_PACKAGE")
        }
    }

    /**
     * Dismisses the runtime notification permission prompt if Android displays it
     * on first launch (API 33+).
     */
    fun dismissPermissionDialogIfPresent(device: UiDevice) {
        val allowButton =
            device.findObject(By.res("com.android.permissioncontroller:id/permission_allow_button"))
                ?: device.findObject(By.text("Allow"))
        if (allowButton != null) {
            allowButton.click()
            device.waitForIdle()
        }
    }

    fun grantNotificationPermission(device: UiDevice) {
        val _ = runCatching {
            device.executeShellCommand(
                "pm grant $TARGET_PACKAGE android.permission.POST_NOTIFICATIONS",
            )
        }
    }

    /**
     * Defensively dismisses the in-app "Update available" modal dialog if it appears
     * over the login or world screen (e.g. when the benchmark APK version trails GitHub releases).
     */
    fun dismissUpdateDialogIfPresent(device: UiDevice) {
        val updateDialogVisible =
            device.hasObject(By.res(TAG_UPDATE_AVAILABLE_DIALOG)) ||
                device.hasObject(By.text("Update available"))
        if (!updateDialogVisible) return
        val laterButton =
            device.findObject(By.res(TAG_UPDATE_LATER_BUTTON))
                ?: device.findObject(By.text("Later"))
        if (laterButton != null) {
            laterButton.click()
            val _ = device.wait(Until.gone(By.text("Update available")), 2_000L)
            device.waitForIdle()
        }
    }

    /**
     * Waits until the Linkpoint login screen is rendered and ready for interaction.
     */
    fun waitForLoginScreen(device: UiDevice, timeoutMs: Long = UI_WAIT_TIMEOUT_MS): Boolean {
        // MainActivity auto-requests POST_NOTIFICATIONS on first launch
        // (Publish #671/#672 FrameTimingBenchmark never saw the login
        // screen). The app instrumentation suite grants it by rule; the
        // benchmark must do the same, and keep dismissing inside the same
        // wait budget in case the prompt lands after the first check.
        grantNotificationPermission(device)
        val deadlineMs = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadlineMs) {
            dismissPermissionDialogIfPresent(device)
            dismissUpdateDialogIfPresent(device)
            if (device.hasObject(By.res(TAG_LOGIN_GRID_SELECTOR)) ||
                device.hasObject(By.res(TAG_LOGIN_NAME_INPUT))
            ) {
                return true
            }
            val remainingMs = deadlineMs - System.currentTimeMillis()
            if (remainingMs <= 0L) break
            val _ = device.wait(
                Until.hasObject(By.res(TAG_LOGIN_GRID_SELECTOR)),
                minOf(1_000L, remainingMs),
            )
        }
        dismissPermissionDialogIfPresent(device)
        dismissUpdateDialogIfPresent(device)
        val found = device.hasObject(By.res(TAG_LOGIN_GRID_SELECTOR)) ||
            device.wait(Until.hasObject(By.res(TAG_LOGIN_NAME_INPUT)), 2_000L)
        if (!found) {
            logWindowHierarchy(device, "login screen not found")
        }
        return found
    }

    /**
     * Builds a concise, JUnit-XML-safe diagnostic summary of the active window
     * hierarchy so CI failures are immediately diagnosable from `TEST-*.xml`
     * without needing logcat.
     */
    fun captureDiagnosticSummary(device: UiDevice, extraContext: String? = null): String {
        val hierarchy = runCatching {
            val out = ByteArrayOutputStream()
            device.dumpWindowHierarchy(out)
            out.toString(Charsets.UTF_8.name())
        }.getOrDefault("")
        val resIds = Regex("""resource-id="([^"]+)"""")
            .findAll(hierarchy)
            .map { it.groupValues[1].substringAfterLast('/') }
            .filter { it.isNotBlank() }
            .distinct()
            .take(20)
            .toList()
        val texts = Regex("""text="([^"]+)"""")
            .findAll(hierarchy)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(15)
            .toList()
        return buildString {
            append("pkg=${device.currentPackageName}")
            if (!extraContext.isNullOrBlank()) {
                append("; ")
                append(extraContext)
            }
            append("; resIds=")
            append(resIds.joinToString(prefix = "[", postfix = "]"))
            append("; texts=")
            append(texts.joinToString(prefix = "[", postfix = "]"))
        }
    }

    private fun logWindowHierarchy(device: UiDevice, reason: String) {
        // Name what was actually on screen so the next failure is
        // diagnosable from CI logs instead of a bare assertion.
        val hierarchy = runCatching {
            val out = ByteArrayOutputStream()
            device.dumpWindowHierarchy(out)
            out.toString(Charsets.UTF_8.name())
        }.getOrDefault("<hierarchy dump failed>")
        Log.e(
            "BenchmarkConfig",
            "$reason; currentPackage=${device.currentPackageName} " +
                "hierarchy[0..4000]=${hierarchy.take(4000)}",
        )
    }

    /**
     * Finds the login screen's vertical scroll container and applies a proportional
     * gesture margin so flings/scrolls never invert bounds on compact viewports.
     */
    fun findLoginScrollContainer(device: UiDevice): UiObject2? {
        val container = device.findObject(By.res(TAG_LOGIN_SCROLL_CONTAINER))
            ?: device.findObject(By.scrollable(true))
        container?.setGestureMarginPercentage(0.15f)
        return container
    }

    /**
     * Returns true if the Android soft keyboard (IME) is currently shown on screen.
     */
    fun isImeVisible(device: UiDevice): Boolean = runCatching {
        device.executeShellCommand("dumpsys input_method")
            .contains("mInputShown=true")
    }.getOrDefault(false)

    /**
     * Returns true when `app.linkpoint.viewer` is currently in the foreground and showing
     * the login screen (`login_grid_selector` or `login_name_input`).
     */
    fun isLoginScreenReadyInForeground(device: UiDevice): Boolean = device.currentPackageName == TARGET_PACKAGE &&
        (
            device.hasObject(By.res(TAG_LOGIN_GRID_SELECTOR)) ||
                device.hasObject(By.res(TAG_LOGIN_NAME_INPUT))
            )

    /**
     * Returns true when `app.linkpoint.viewer` is currently in the foreground and showing
     * the 3D viewport (`world_surface_view`).
     */
    fun isViewportReadyInForeground(device: UiDevice): Boolean = device.currentPackageName == TARGET_PACKAGE &&
        device.hasObject(By.res(TAG_WORLD_SURFACE_VIEW))

    /**
     * Returns true when the login grid selector dropdown popup is currently open.
     * Checks top preset tags as well as `login_add_custom_grid` and text fallbacks.
     */
    fun isLoginGridMenuOpen(device: UiDevice): Boolean = device.hasObject(By.res(TAG_LOGIN_PRESET_GRID_AGNI)) ||
        device.hasObject(By.res(TAG_LOGIN_PRESET_GRID_LOCAL)) ||
        device.hasObject(By.res(TAG_LOGIN_ADD_CUSTOM_GRID)) ||
        device.hasObject(By.textContains(ADD_CUSTOM_GRID_LABEL))

    /**
     * Waits up to [timeoutMs] for the login grid selector dropdown popup to appear.
     */
    fun waitForLoginGridMenuOpen(device: UiDevice, timeoutMs: Long = 2_000L): Boolean {
        if (isLoginGridMenuOpen(device)) return true
        val deadlineMs = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadlineMs) {
            val remainingMs = deadlineMs - System.currentTimeMillis()
            if (remainingMs <= 0L) break
            val stepMs = minOf(500L, remainingMs)
            if (device.wait(Until.hasObject(By.res(TAG_LOGIN_PRESET_GRID_AGNI)), stepMs) ||
                isLoginGridMenuOpen(device)
            ) {
                return true
            }
        }
        return isLoginGridMenuOpen(device)
    }

    /**
     * Deterministically closes the login grid selector dropdown if it is open.
     * Prefers clicking an option inside the popup over `pressBack()` so a stray Back
     * press can never exit `MainActivity` to the launcher.
     */
    fun closeLoginGridMenuIfOpen(device: UiDevice) {
        if (!isLoginGridMenuOpen(device)) return
        val presetOption =
            device.findObject(By.res(TAG_LOGIN_PRESET_GRID_AGNI))
                ?: device.findObject(By.res(TAG_LOGIN_PRESET_GRID_LOCAL))
                ?: device.findObjects(By.textContains(AGNI_GRID_LABEL)).lastOrNull()
                ?: device.findObjects(By.textContains(LOCAL_GRID_LABEL)).lastOrNull()
        if (presetOption != null) {
            presetOption.click()
            val _ = device.wait(Until.gone(By.res(TAG_LOGIN_ADD_CUSTOM_GRID)), 2_000L)
            device.waitForIdle()
        }
        if (isLoginGridMenuOpen(device) && device.currentPackageName == TARGET_PACKAGE) {
            val _ = device.pressBack()
            val _ = device.wait(Until.gone(By.res(TAG_LOGIN_ADD_CUSTOM_GRID)), 2_000L)
            device.waitForIdle()
        }
    }

    /**
     * Scrolls the login form back to the top so `login_grid_selector` is visibly clickable
     * before a subsequent `startupMode = null` iteration starts.
     */
    fun ensureLoginTopVisible(device: UiDevice) {
        var gridSelector = device.findObject(By.res(TAG_LOGIN_GRID_SELECTOR))
        repeat(4) {
            if (gridSelector != null && isObjectVisiblyClickable(device, gridSelector)) {
                return
            }
            val scrollContainer = findLoginScrollContainer(device) ?: return
            val _ = scrollContainer.scroll(Direction.UP, 0.8f)
            device.waitForIdle()
            gridSelector = device.findObject(By.res(TAG_LOGIN_GRID_SELECTOR))
        }
    }

    /**
     * Dismisses the soft keyboard only when `app.linkpoint.viewer` is in the foreground
     * and `mInputShown=true`, avoiding an unguarded Back press that could exit `MainActivity`.
     */
    fun dismissImeIfOpen(device: UiDevice) {
        if (device.currentPackageName == TARGET_PACKAGE && isImeVisible(device)) {
            val _ = device.pressBack()
            device.waitForIdle()
        }
    }

    private fun isObjectVisiblyClickable(device: UiDevice, obj: UiObject2): Boolean {
        val bounds = obj.visibleBounds
        val containerBottom = findLoginScrollContainer(device)?.visibleBounds?.bottom
            ?: device.displayHeight
        return bounds.width() >= 48 &&
            bounds.height() >= 32 &&
            bounds.top >= 0 &&
            bounds.bottom <= containerBottom
    }

    /**
     * Clicks a Compose text input, waits for focus/IME relayout, re-queries the node
     * to avoid [androidx.test.uiautomator.StaleObjectException], and sets its text.
     */
    fun setTextSafely(device: UiDevice, resourceTag: String, value: String) {
        val target = device.findObject(By.res(resourceTag)) ?: return
        target.click()
        device.waitForIdle()
        val refreshed = device.findObject(By.res(resourceTag)) ?: return
        refreshed.text = value
        device.waitForIdle()
    }

    /**
     * Waits for the 3D viewport (`world_surface_view`) to appear while dismissing
     * any runtime permission dialog that may appear on first launch.
     */
    fun waitForViewport(device: UiDevice, timeoutMs: Long = WORLD_READY_TIMEOUT_MS): Boolean {
        grantNotificationPermission(device)
        val deadlineMs = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadlineMs) {
            dismissPermissionDialogIfPresent(device)
            dismissUpdateDialogIfPresent(device)
            if (device.hasObject(By.res(TAG_WORLD_SURFACE_VIEW))) {
                return true
            }
            // Main() opens on NavDestination.CHAT by default; if the shell is mounted
            // on another tab, switch to the 3D World tab so WorldScreen mounts.
            val worldTab = device.findObject(By.res(TAG_NAV_TAB_WORLD))
            if (worldTab != null && !worldTab.isSelected) {
                worldTab.click()
                device.waitForIdle()
                if (device.hasObject(By.res(TAG_WORLD_SURFACE_VIEW))) {
                    return true
                }
            }
            val remainingMs = deadlineMs - System.currentTimeMillis()
            if (remainingMs <= 0L) break
            val _ = device.wait(
                Until.hasObject(By.res(TAG_WORLD_SURFACE_VIEW)),
                minOf(1_000L, remainingMs),
            )
        }
        val found = device.hasObject(By.res(TAG_WORLD_SURFACE_VIEW))
        if (!found) {
            logWindowHierarchy(device, "world_surface_view not found")
        }
        return found
    }

    private fun ensureLocalGridSelected(device: UiDevice) {
        dismissUpdateDialogIfPresent(device)
        var gridSelector = device.findObject(By.res(TAG_LOGIN_GRID_SELECTOR))
        repeat(3) {
            if (gridSelector != null && isObjectVisiblyClickable(device, gridSelector)) {
                return@repeat
            }
            val scrollContainer = findLoginScrollContainer(device) ?: return@repeat
            val _ = scrollContainer.scroll(Direction.UP, 0.8f)
            device.waitForIdle()
            gridSelector = device.findObject(By.res(TAG_LOGIN_GRID_SELECTOR))
        }
        val selector = gridSelector ?: return
        val alreadyLocal =
            selector.text?.contains(LOCAL_GRID_LABEL, ignoreCase = true) == true ||
                selector.hasObject(By.textContains(LOCAL_GRID_LABEL))
        if (alreadyLocal) return

        selector.click()
        device.waitForIdle()
        val menuOpened = waitForLoginGridMenuOpen(device, timeoutMs = 3_000L)
        val localOption =
            device.findObject(By.res(TAG_LOGIN_PRESET_GRID_LOCAL))
                ?: device.findObjects(By.textContains(LOCAL_GRID_LABEL)).lastOrNull()
                ?: device.wait(Until.findObject(By.textContains(LOCAL_GRID_LABEL)), 2_000L)
        if (menuOpened && localOption != null) {
            localOption.click()
            val _ = device.wait(Until.gone(By.res(TAG_LOGIN_ADD_CUSTOM_GRID)), 2_000L)
            device.waitForIdle()
        } else {
            closeLoginGridMenuIfOpen(device)
        }
    }

    private fun scrollToSubmitButton(device: UiDevice): UiObject2? {
        var submitButton = device.findObject(By.res(TAG_LOGIN_SUBMIT_BUTTON))
        repeat(5) {
            if (submitButton != null && isObjectVisiblyClickable(device, submitButton)) {
                return submitButton
            }
            val scrollContainer = findLoginScrollContainer(device) ?: return@repeat
            val _ = scrollContainer.scroll(Direction.DOWN, 0.8f)
            device.waitForIdle()
            submitButton = device.findObject(By.res(TAG_LOGIN_SUBMIT_BUTTON))
        }
        return submitButton ?: device.wait(Until.findObject(By.res(TAG_LOGIN_SUBMIT_BUTTON)), 5_000L)
    }

    /**
     * Selects the Local / MockGrid preset, populates credentials, submits login,
     * and waits for the 3D viewport (`world_surface_view`) to appear.
     */
    fun loginToMockGridAndWaitForViewport(device: UiDevice): Boolean {
        if (device.hasObject(By.res(TAG_WORLD_SURFACE_VIEW))) {
            return true
        }
        if (!waitForLoginScreen(device)) {
            return false
        }

        ensureLocalGridSelected(device)
        setTextSafely(device, TAG_LOGIN_NAME_INPUT, resolveAvatarName())
        setTextSafely(device, TAG_LOGIN_PASSWORD_INPUT, resolveAvatarPassword())
        dismissImeIfOpen(device)
        dismissUpdateDialogIfPresent(device)

        var submitButton = scrollToSubmitButton(device)
        val hasBlocker = device.hasObject(By.res(TAG_LOGIN_SUBMIT_BLOCKER_REASON))
        if (hasBlocker || submitButton?.isEnabled == false) {
            Log.w("BenchmarkConfig", "Login submit blocked (hasBlocker=$hasBlocker); re-selecting local grid")
            ensureLocalGridSelected(device)
            submitButton = scrollToSubmitButton(device)
        }
        if (submitButton != null) {
            if (!submitButton.isEnabled || device.hasObject(By.res(TAG_LOGIN_SUBMIT_BLOCKER_REASON))) {
                Log.w("BenchmarkConfig", "login_submit_button is still disabled/blocked before click")
            }
            submitButton.click()
            device.waitForIdle()
        } else {
            Log.w("BenchmarkConfig", "login_submit_button not found after scrolling")
        }

        return waitForViewport(device)
    }

    /**
     * Delivers a single-top benchmark teleport intent to `MainActivity` so
     * `teleport-churn` workloads exercise cross-region asset/cache turnover.
     */
    fun triggerBenchmarkTeleport(device: UiDevice, regionName: String) {
        val escapedRegion = regionName.replace("\"", "\\\"")
        val _ = runCatching {
            device.executeShellCommand(
                "am start -n $TARGET_PACKAGE/$TARGET_ACTIVITY " +
                    "-f 0x20000000 " +
                    "--es $EXTRA_BENCHMARK_TELEPORT_REGION \"$escapedRegion\"",
            )
        }
        device.waitForIdle()
    }

    /**
     * Asserts that `app.linkpoint.viewer` is currently in the foreground so
     * `measureBlock` interactions can never silently execute against the Home launcher.
     */
    fun assertTargetAppInForeground(device: UiDevice, context: String) {
        val currentPkg = device.currentPackageName
        if (currentPkg != TARGET_PACKAGE) {
            val diagnostics = captureDiagnosticSummary(device, extraContext = context)
            throw AssertionError(
                "Expected $TARGET_PACKAGE in foreground during $context, " +
                    "but currentPackage=$currentPkg ($diagnostics)",
            )
        }
    }

    /**
     * Performs deterministic camera-pan gestures across the center of the 3D viewport
     * so `FrameTimingMetric` records frame durations under active camera motion.
     */
    fun performViewportCameraPan(device: UiDevice) {
        assertTargetAppInForeground(device, "performViewportCameraPan")
        val viewport =
            device.findObject(By.res(TAG_WORLD_SURFACE_VIEW))
                ?: device.wait(Until.findObject(By.res(TAG_WORLD_SURFACE_VIEW)), 3_000L)
        if (viewport == null) {
            val diagnostics = captureDiagnosticSummary(device, extraContext = "performViewportCameraPan")
            throw AssertionError(
                "Expected $TAG_WORLD_SURFACE_VIEW to be visible during camera pan ($diagnostics)",
            )
        }
        val bounds = viewport.visibleBounds
        val centerX = bounds.centerX()
        val centerY = bounds.centerY()
        val spanX = (bounds.width() * 0.30f).toInt().coerceAtLeast(80)
        val spanY = (bounds.height() * 0.20f).toInt().coerceAtLeast(60)

        val gestures = listOf(
            Point(centerX - spanX, centerY) to Point(centerX + spanX, centerY),
            Point(centerX + spanX, centerY) to Point(centerX - spanX, centerY),
            Point(centerX, centerY - spanY) to Point(centerX, centerY + spanY),
            Point(centerX, centerY + spanY) to Point(centerX, centerY - spanY),
        )
        for ((start, end) in gestures) {
            val _ = device.drag(start.x, start.y, end.x, end.y, 24)
            device.waitForIdle()
        }
    }
}
