package app.linkpoint.viewer.world

import android.app.Activity
import android.app.Presentation
import android.content.Context
import android.os.Bundle
import android.view.Display
import android.view.SurfaceView
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout

/**
 * Immutable UI and lifecycle state for dual-display Presentation Theater Mode.
 */
data class ExternalPresentationState(
    val availableDisplays: List<ExternalPresentationDisplay> = emptyList(),
    val theaterModeEnabled: Boolean = false,
    val activeDisplayId: Int? = null,
    val activeDisplayName: String? = null,
    val activeDisplayWidthPx: Int = 0,
    val activeDisplayHeightPx: Int = 0,
    val showWornHudsOnExternalDisplay: Boolean = false,
    val externalSurfaceReady: Boolean = false,
) {
    val hasExternalDisplay: Boolean
        get() = availableDisplays.isNotEmpty()

    val isPresentingExternally: Boolean
        get() = theaterModeEnabled && activeDisplayId != null

    val activeResolutionLabel: String
        get() = if (activeDisplayWidthPx > 0 && activeDisplayHeightPx > 0) {
            "$activeDisplayWidthPx×$activeDisplayHeightPx"
        } else {
            availableDisplays.firstOrNull { it.displayId == activeDisplayId }?.resolutionLabel.orEmpty()
        }
}

/**
 * Pure-Kotlin state reducer for [ExternalPresentationState] transitions across hot-plug events,
 * user toggles, and Activity lifecycle dismissal.
 */
internal object ExternalPresentationPolicy {
    fun onAvailableDisplaysChanged(
        current: ExternalPresentationState,
        displays: List<ExternalPresentationDisplay>,
    ): ExternalPresentationState {
        val activeId = current.activeDisplayId
        val matchingActive = activeId?.let { id -> displays.firstOrNull { it.displayId == id } }
        return if (current.theaterModeEnabled && matchingActive == null) {
            current.copy(
                availableDisplays = displays,
                theaterModeEnabled = false,
                activeDisplayId = null,
                activeDisplayName = null,
                activeDisplayWidthPx = 0,
                activeDisplayHeightPx = 0,
                externalSurfaceReady = false,
            )
        } else if (matchingActive != null) {
            current.copy(
                availableDisplays = displays,
                activeDisplayName = matchingActive.name,
                activeDisplayWidthPx = if (current.activeDisplayWidthPx > 0) current.activeDisplayWidthPx else matchingActive.widthPx,
                activeDisplayHeightPx = if (current.activeDisplayHeightPx > 0) current.activeDisplayHeightPx else matchingActive.heightPx,
            )
        } else {
            current.copy(availableDisplays = displays)
        }
    }

    fun setTheaterModeEnabled(
        current: ExternalPresentationState,
        enabled: Boolean,
        preferredDisplayId: Int? = null,
    ): ExternalPresentationState {
        if (!enabled) {
            return current.copy(
                theaterModeEnabled = false,
                activeDisplayId = null,
                activeDisplayName = null,
                activeDisplayWidthPx = 0,
                activeDisplayHeightPx = 0,
                externalSurfaceReady = false,
            )
        }
        val target = preferredDisplayId?.let { id -> current.availableDisplays.firstOrNull { it.displayId == id } }
            ?: current.activeDisplayId?.let { id -> current.availableDisplays.firstOrNull { it.displayId == id } }
            ?: current.availableDisplays.firstOrNull()
            ?: return current.copy(
                theaterModeEnabled = false,
                activeDisplayId = null,
                activeDisplayName = null,
                activeDisplayWidthPx = 0,
                activeDisplayHeightPx = 0,
                externalSurfaceReady = false,
            )
        val sameDisplay = current.theaterModeEnabled && current.activeDisplayId == target.displayId
        return current.copy(
            theaterModeEnabled = true,
            activeDisplayId = target.displayId,
            activeDisplayName = target.name,
            activeDisplayWidthPx = if (sameDisplay && current.activeDisplayWidthPx > 0) current.activeDisplayWidthPx else target.widthPx,
            activeDisplayHeightPx = if (sameDisplay && current.activeDisplayHeightPx > 0) current.activeDisplayHeightPx else target.heightPx,
            externalSurfaceReady = if (sameDisplay) current.externalSurfaceReady else false,
        )
    }

    fun onSurfaceReadyChanged(
        current: ExternalPresentationState,
        ready: Boolean,
        widthPx: Int,
        heightPx: Int,
    ): ExternalPresentationState {
        if (!current.theaterModeEnabled) {
            return current.copy(externalSurfaceReady = false)
        }
        return current.copy(
            externalSurfaceReady = ready,
            activeDisplayWidthPx = if (widthPx > 0) widthPx else current.activeDisplayWidthPx,
            activeDisplayHeightPx = if (heightPx > 0) heightPx else current.activeDisplayHeightPx,
        )
    }

    fun onPresentationDismissed(
        current: ExternalPresentationState,
        dismissedDisplayId: Int? = null,
    ): ExternalPresentationState {
        if (dismissedDisplayId != null && current.activeDisplayId != null && current.activeDisplayId != dismissedDisplayId) {
            return current
        }
        return setTheaterModeEnabled(current, enabled = false)
    }
}

/**
 * Full-screen, HUD-free Android [Presentation] hosting a dedicated [SurfaceView] for Linkpoint's
 * secondary Filament `SwapChain` on an external monitor or wired display glasses.
 *
 * Lifecycle is strictly bound to [MainActivity] so no `SYSTEM_ALERT_WINDOW` permission is required.
 */
private class WorldExternalPresentation(
    outerContext: Context,
    display: Display,
) : Presentation(outerContext, display) {
    val surfaceView: SurfaceView = SurfaceView(context).apply {
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        keepScreenOn = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = FrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            addView(surfaceView)
        }
        setContentView(container)
    }
}

/**
 * Activity-scoped controller that owns the [android.app.Presentation] window for external display
 * Theater Mode and binds its [SurfaceView] to the active [WorldRenderEngine].
 */
class WorldPresentationController(
    private val activity: Activity,
    private val resolveDisplay: (displayId: Int) -> Display?,
    private val onSurfaceReadyChanged: (ready: Boolean, widthPx: Int, heightPx: Int) -> Unit,
    private val onPresentationDismissed: (displayId: Int?) -> Unit,
) {
    private var activePresentation: WorldExternalPresentation? = null
    private var activeDisplayId: Int? = null
    private var boundEngine: WorldRenderEngine? = null
    private var activityStarted: Boolean = false
    private var destroyed: Boolean = false

    val isShowing: Boolean
        get() = activePresentation?.isShowing == true

    fun onActivityStarted() {
        activityStarted = true
    }

    fun onActivityStopped() {
        activityStarted = false
        dismiss(notifyHost = true)
    }

    fun destroy() {
        destroyed = true
        activityStarted = false
        dismiss(notifyHost = false)
    }

    /**
     * Synchronizes the [Presentation] window and secondary Filament `SwapChain` binding with the
     * latest [ExternalPresentationState] and active [WorldRenderEngine].
     */
    fun sync(
        state: ExternalPresentationState,
        engine: WorldRenderEngine?,
    ) {
        if (destroyed || activity.isFinishing || activity.isDestroyed) {
            dismiss(notifyHost = false)
            return
        }
        val targetDisplayId = state.activeDisplayId
        val shouldShow = activityStarted &&
            state.theaterModeEnabled &&
            targetDisplayId != null &&
            engine != null &&
            engine.supportsExternalPresentationDisplay

        if (!shouldShow) {
            if (activePresentation != null || boundEngine != null) {
                dismiss(notifyHost = false)
            }
            return
        }

        val display = resolveDisplay(targetDisplayId)
        if (display == null || !display.isValid) {
            dismiss(notifyHost = true)
            return
        }

        val currentPresentation = activePresentation
        if (currentPresentation != null && activeDisplayId == targetDisplayId && currentPresentation.isShowing) {
            if (boundEngine !== engine) {
                boundEngine?.detachExternalDisplay()
                boundEngine = engine
                engine.attachExternalDisplay(
                    surfaceView = currentPresentation.surfaceView,
                    display = display,
                    onSurfaceReadyChanged = onSurfaceReadyChanged,
                )
            }
            return
        }

        // Switching displays or opening a fresh Presentation window.
        dismiss(notifyHost = false)

        val presentation = WorldExternalPresentation(activity, display)
        presentation.setOnDismissListener {
            if (activePresentation === presentation) {
                val dismissedId = activeDisplayId
                activePresentation = null
                activeDisplayId = null
                boundEngine?.detachExternalDisplay()
                boundEngine = null
                onSurfaceReadyChanged(false, 0, 0)
                onPresentationDismissed(dismissedId)
            }
        }
        val shown = runCatching {
            presentation.show()
            true
        }.getOrElse { ex ->
            if (ex is WindowManager.InvalidDisplayException || ex is IllegalStateException || ex is IllegalArgumentException) {
                false
            } else {
                false
            }
        }
        if (!shown) {
            onSurfaceReadyChanged(false, 0, 0)
            onPresentationDismissed(targetDisplayId)
            return
        }

        activePresentation = presentation
        activeDisplayId = targetDisplayId
        boundEngine = engine
        engine.attachExternalDisplay(
            surfaceView = presentation.surfaceView,
            display = display,
            onSurfaceReadyChanged = onSurfaceReadyChanged,
        )
    }

    fun dismiss(notifyHost: Boolean = true) {
        val presentation = activePresentation
        val dismissedId = activeDisplayId
        val engine = boundEngine
        activePresentation = null
        activeDisplayId = null
        boundEngine = null

        engine?.detachExternalDisplay()
        if (presentation != null) {
            presentation.setOnDismissListener(null)
            val _ = runCatching {
                if (presentation.isShowing) {
                    presentation.dismiss()
                }
            }
        }
        onSurfaceReadyChanged(false, 0, 0)
        if (notifyHost && dismissedId != null) {
            onPresentationDismissed(dismissedId)
        }
    }
}
